package com.mobiletracer.engine.l3

import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.SubnetMask
import com.mobiletracer.engine.packet.IcmpPacket
import com.mobiletracer.engine.packet.IpProtocol
import com.mobiletracer.engine.packet.Ipv4Packet
import com.mobiletracer.engine.packet.TcpPacket
import com.mobiletracer.engine.packet.UdpPacket
import kotlinx.serialization.Serializable

@Serializable
enum class AclAction { PERMIT, DENY }

@Serializable
enum class AclType { STANDARD, EXTENDED }

@Serializable
enum class PortOperator { EQ, NEQ, GT, LT }

@Serializable
data class AclEntry(
    val sequence: Int,
    val action: AclAction,
    val protocol: String = "ip", // ip, icmp, tcp, udp
    val srcIp: Ipv4Address = Ipv4Address.UNSPECIFIED,
    val srcWildcard: Ipv4Address = Ipv4Address.LIMITED_BROADCAST, // 255.255.255.255 == any
    val dstIp: Ipv4Address = Ipv4Address.UNSPECIFIED,
    val dstWildcard: Ipv4Address = Ipv4Address.LIMITED_BROADCAST,
    val dstPortOp: PortOperator? = null,
    val dstPort: Int? = null,
    var hitCount: Long = 0L
) {
    fun matchesAddress(ip: Ipv4Address, network: Ipv4Address, wildcard: Ipv4Address): Boolean {
        val careBits = wildcard.rawValue.inv() and 0xFFFF_FFFFL
        return (ip.rawValue and careBits) == (network.rawValue and careBits)
    }

    fun matchesPacket(packet: Ipv4Packet): Boolean {
        val protoOk = when (protocol.lowercase()) {
            "ip" -> true
            "icmp" -> packet.payload.ipProtocol == IpProtocol.ICMP
            "tcp" -> packet.payload.ipProtocol == IpProtocol.TCP
            "udp" -> packet.payload.ipProtocol == IpProtocol.UDP
            else -> false
        }
        if (!protoOk) return false
        if (!matchesAddress(packet.srcIp, srcIp, srcWildcard)) return false
        if (!matchesAddress(packet.dstIp, dstIp, dstWildcard)) return false

        if (dstPortOp != null && dstPort != null) {
            val actualPort = when (val p = packet.payload) {
                is TcpPacket -> p.dstPort
                is UdpPacket -> p.dstPort
                else -> return false
            }
            val portOk = when (dstPortOp) {
                PortOperator.EQ -> actualPort == dstPort
                PortOperator.NEQ -> actualPort != dstPort
                PortOperator.GT -> actualPort > dstPort
                PortOperator.LT -> actualPort < dstPort
            }
            if (!portOk) return false
        }
        return true
    }

    fun formatCiscoLine(isStandard: Boolean): String {
        val act = action.name.lowercase()
        val srcStr = formatAddr(srcIp, srcWildcard)
        val matchSuffix = if (hitCount > 0) " ($hitCount matches)" else ""
        if (isStandard) {
            return "    $sequence $act $srcStr$matchSuffix"
        }
        val dstStr = formatAddr(dstIp, dstWildcard)
        val portStr = if (dstPortOp != null && dstPort != null) " ${dstPortOp.name.lowercase()} $dstPort" else ""
        return "    $sequence $act $protocol $srcStr $dstStr$portStr$matchSuffix"
    }

    /** Clean Cisco IOS `show running-config` ACL statement without sequence numbers or match counters. */
    fun formatConfigLine(isStandard: Boolean): String {
        val act = action.name.lowercase()
        val srcStr = formatAddr(srcIp, srcWildcard)
        if (isStandard) {
            return "$act $srcStr"
        }
        val dstStr = formatAddr(dstIp, dstWildcard)
        val portStr = if (dstPortOp != null && dstPort != null) " ${dstPortOp.name.lowercase()} $dstPort" else ""
        return "$act $protocol $srcStr $dstStr$portStr"
    }

    private fun formatAddr(ip: Ipv4Address, wc: Ipv4Address): String = when {
        wc.rawValue == 0xFFFF_FFFFL -> "any"
        wc.rawValue == 0L -> "host $ip"
        else -> "$ip $wc"
    }
}

data class AccessList(
    val name: String,
    val type: AclType,
    val entries: MutableList<AclEntry> = mutableListOf()
) {
    fun nextSequence(): Int = ((entries.maxOfOrNull { it.sequence } ?: 0) / 10 + 1) * 10

    fun evaluate(packet: Ipv4Packet): AclAction {
        for (entry in entries.sortedBy { it.sequence }) {
            if (entry.matchesPacket(packet)) {
                entry.hitCount++
                return entry.action
            }
        }
        return AclAction.DENY // Implicit deny any at end of every Cisco ACL
    }

    fun matchesSourceIp(ip: Ipv4Address): Boolean {
        for (entry in entries.sortedBy { it.sequence }) {
            if (entry.matchesAddress(ip, entry.srcIp, entry.srcWildcard)) {
                entry.hitCount++
                return entry.action == AclAction.PERMIT
            }
        }
        return false
    }
}

/**
 * Standard & Extended ACL engine supporting numbered (1-99 / 100-199) and named ACLs
 * with interface inbound/outbound filtering (`ip access-group <name> in|out`).
 */
class AclEngine {
    val accessLists: MutableMap<String, AccessList> = linkedMapOf()
    val inboundGroups: MutableMap<InterfaceName, String> = linkedMapOf()
    val outboundGroups: MutableMap<InterfaceName, String> = linkedMapOf()

    fun getOrCreate(name: String, type: AclType): AccessList =
        accessLists.getOrPut(name) { AccessList(name, type) }

    fun permitInbound(iface: InterfaceName, packet: Ipv4Packet): Boolean {
        val aclName = inboundGroups[iface] ?: return true
        val acl = accessLists[aclName] ?: return true
        return acl.evaluate(packet) == AclAction.PERMIT
    }

    fun permitOutbound(iface: InterfaceName, packet: Ipv4Packet): Boolean {
        val aclName = outboundGroups[iface] ?: return true
        val acl = accessLists[aclName] ?: return true
        return acl.evaluate(packet) == AclAction.PERMIT
    }

    fun formatShowAccessLists(): String = buildString {
        for (acl in accessLists.values) {
            val headerType = if (acl.type == AclType.STANDARD) "Standard" else "Extended"
            appendLine("$headerType IP access list ${acl.name}")
            for (e in acl.entries.sortedBy { it.sequence }) {
                appendLine(e.formatCiscoLine(acl.type == AclType.STANDARD))
            }
        }
    }.trimEnd()

    fun clear() {
        accessLists.clear()
        inboundGroups.clear()
        outboundGroups.clear()
    }
}

@Serializable
enum class NatRole { NONE, INSIDE, OUTSIDE }

@Serializable
data class StaticNatRule(
    val insideLocal: Ipv4Address,
    val insideGlobal: Ipv4Address
)

@Serializable
data class NatPool(
    val name: String,
    val startIp: Ipv4Address,
    val endIp: Ipv4Address,
    val netmask: SubnetMask
) {
    fun allAddresses(): List<Ipv4Address> {
        val result = mutableListOf<Ipv4Address>()
        var cur = startIp.rawValue
        while (cur <= endIp.rawValue && result.size < 256) {
            result.add(Ipv4Address(cur))
            cur++
        }
        return result
    }
}

@Serializable
data class DynamicNatRule(
    val aclName: String,
    val poolName: String? = null,
    val outsideInterface: InterfaceName? = null,
    val overload: Boolean = false
)

@Serializable
data class NatTranslationEntry(
    val protocol: String,
    val insideGlobal: Ipv4Address,
    val insideGlobalPort: Int,
    val insideLocal: Ipv4Address,
    val insideLocalPort: Int,
    val outsideLocal: Ipv4Address,
    val outsideGlobal: Ipv4Address,
    val isStatic: Boolean = false
)

/**
 * Authentic Cisco IOS NAT / PAT engine supporting Static NAT, Dynamic NAT Pools,
 * and PAT Overload (`ip nat inside source list <acl> interface <out> overload`).
 */
class NatEngine {
    val interfaceRoles: MutableMap<InterfaceName, NatRole> = linkedMapOf()
    val staticRules: MutableList<StaticNatRule> = mutableListOf()
    val pools: MutableMap<String, NatPool> = linkedMapOf()
    val dynamicRules: MutableList<DynamicNatRule> = mutableListOf()
    val translations: MutableList<NatTranslationEntry> = mutableListOf()

    private var nextPatPort: Int = 1024
    private var totalHits: Long = 0L
    private var totalMisses: Long = 0L

    fun roleOf(iface: InterfaceName): NatRole = interfaceRoles[iface] ?: NatRole.NONE

    /**
     * Translates an outbound packet going from an `inside` interface to an `outside` interface.
     */
    fun translateInsideToOutside(
        packet: Ipv4Packet,
        outsideInterface: InterfaceName,
        outsideInterfaceIp: Ipv4Address?,
        aclEngine: AclEngine
    ): Ipv4Packet {
        // 1. Static 1:1 NAT
        val staticRule = staticRules.firstOrNull { it.insideLocal == packet.srcIp }
        if (staticRule != null) {
            totalHits++
            ensureStaticTranslationLogged(staticRule)
            return packet.copy(srcIp = staticRule.insideGlobal)
        }

        // 2. Dynamic NAT / PAT Overload
        for (rule in dynamicRules) {
            val acl = aclEngine.accessLists[rule.aclName] ?: continue
            if (!acl.matchesSourceIp(packet.srcIp)) continue

            val (protoName, localPort) = extractFlowPort(packet)

            // Reuse existing translation for this inside flow if present
            val existing = translations.firstOrNull {
                !it.isStatic && it.insideLocal == packet.srcIp &&
                    (if (rule.overload) it.insideLocalPort == localPort && it.protocol == protoName else true)
            }
            if (existing != null) {
                totalHits++
                return rewriteSource(packet, existing.insideGlobal, existing.insideGlobalPort, rule.overload)
            }

            // Allocate global IP from pool or outside interface
            val globalIp: Ipv4Address? = when {
                rule.outsideInterface != null -> if (rule.outsideInterface == outsideInterface) outsideInterfaceIp else null
                rule.poolName != null -> {
                    val pool = pools[rule.poolName]
                    if (pool == null) {
                        null
                    } else if (rule.overload) {
                        pool.allAddresses().firstOrNull()
                    } else {
                        val inUse = translations.filter { !it.isStatic }.map { it.insideGlobal }.toSet()
                        pool.allAddresses().firstOrNull { it !in inUse }
                    }
                }
                else -> null
            }

            if (globalIp == null) {
                totalMisses++
                return packet
            }

            val globalPort = if (rule.overload) nextPatPort++ else localPort
            translations.add(
                NatTranslationEntry(
                    protocol = protoName,
                    insideGlobal = globalIp,
                    insideGlobalPort = globalPort,
                    insideLocal = packet.srcIp,
                    insideLocalPort = localPort,
                    outsideLocal = packet.dstIp,
                    outsideGlobal = packet.dstIp,
                    isStatic = false
                )
            )
            totalHits++
            return rewriteSource(packet, globalIp, globalPort, rule.overload)
        }

        return packet
    }

    /**
     * Reverse-translates a returning packet arriving on an `outside` interface.
     */
    fun translateOutsideToInside(packet: Ipv4Packet): Ipv4Packet {
        // 1. Static NAT reverse match
        val staticRule = staticRules.firstOrNull { it.insideGlobal == packet.dstIp }
        if (staticRule != null) {
            totalHits++
            return packet.copy(dstIp = staticRule.insideLocal)
        }

        // 2. Dynamic / PAT reverse translation table match
        val (protoName, dstPortOrId) = extractReturnPort(packet)
        val entry = translations.firstOrNull {
            !it.isStatic &&
                it.insideGlobal == packet.dstIp &&
                it.protocol == protoName &&
                it.insideGlobalPort == dstPortOrId
        } ?: translations.firstOrNull {
            !it.isStatic && it.insideGlobal == packet.dstIp
        }

        if (entry != null) {
            totalHits++
            return rewriteDestination(packet, entry.insideLocal, entry.insideLocalPort)
        }
        return packet
    }

    private fun ensureStaticTranslationLogged(rule: StaticNatRule) {
        if (translations.none { it.isStatic && it.insideLocal == rule.insideLocal && it.insideGlobal == rule.insideGlobal }) {
            translations.add(
                NatTranslationEntry(
                    protocol = "---",
                    insideGlobal = rule.insideGlobal,
                    insideGlobalPort = 0,
                    insideLocal = rule.insideLocal,
                    insideLocalPort = 0,
                    outsideLocal = Ipv4Address.UNSPECIFIED,
                    outsideGlobal = Ipv4Address.UNSPECIFIED,
                    isStatic = true
                )
            )
        }
    }

    private fun extractFlowPort(packet: Ipv4Packet): Pair<String, Int> = when (val p = packet.payload) {
        is IcmpPacket -> "icmp" to p.identifier
        is TcpPacket -> "tcp" to p.srcPort
        is UdpPacket -> "udp" to p.srcPort
        else -> "ip" to 0
    }

    private fun extractReturnPort(packet: Ipv4Packet): Pair<String, Int> = when (val p = packet.payload) {
        is IcmpPacket -> "icmp" to p.identifier
        is TcpPacket -> "tcp" to p.dstPort
        is UdpPacket -> "udp" to p.dstPort
        else -> "ip" to 0
    }

    private fun rewriteSource(packet: Ipv4Packet, newSrcIp: Ipv4Address, newPort: Int, rewritePort: Boolean): Ipv4Packet {
        if (!rewritePort) return packet.copy(srcIp = newSrcIp)
        val newPayload = when (val p = packet.payload) {
            is IcmpPacket -> p.copy(identifier = newPort)
            is TcpPacket -> p.copy(srcPort = newPort)
            is UdpPacket -> p.copy(srcPort = newPort)
            else -> p
        }
        return packet.copy(srcIp = newSrcIp, payload = newPayload)
    }

    private fun rewriteDestination(packet: Ipv4Packet, newDstIp: Ipv4Address, origPort: Int): Ipv4Packet {
        val newPayload = when (val p = packet.payload) {
            is IcmpPacket -> if (origPort > 0) p.copy(identifier = origPort) else p
            is TcpPacket -> if (origPort > 0) p.copy(dstPort = origPort) else p
            is UdpPacket -> if (origPort > 0) p.copy(dstPort = origPort) else p
            else -> p
        }
        return packet.copy(dstIp = newDstIp, payload = newPayload)
    }

    fun clearDynamicTranslations() {
        translations.removeIf { !it.isStatic }
    }

    fun formatShowTranslations(): String = buildString {
        appendLine("Pro  Inside global         Inside local          Outside local         Outside global")
        for (t in translations) {
            val ig = if (t.insideGlobalPort > 0) "${t.insideGlobal}:${t.insideGlobalPort}" else "${t.insideGlobal}"
            val il = if (t.insideLocalPort > 0) "${t.insideLocal}:${t.insideLocalPort}" else "${t.insideLocal}"
            val ol = if (t.outsideLocal.isUnspecified) "---" else "${t.outsideLocal}"
            val og = if (t.outsideGlobal.isUnspecified) "---" else "${t.outsideGlobal}"
            appendLine("${t.protocol.padEnd(4)} ${ig.padEnd(21)} ${il.padEnd(21)} ${ol.padEnd(21)} $og")
        }
    }.trimEnd()

    fun formatShowStatistics(): String = buildString {
        appendLine("Total active translations: ${translations.size} (${translations.count { it.isStatic }} static, ${translations.count { !it.isStatic }} dynamic)")
        appendLine("Outside interfaces: ${interfaceRoles.filterValues { it == NatRole.OUTSIDE }.keys.joinToString { it.shortName }}")
        appendLine("Inside interfaces: ${interfaceRoles.filterValues { it == NatRole.INSIDE }.keys.joinToString { it.shortName }}")
        appendLine("Hits: $totalHits  Misses: $totalMisses")
    }.trimEnd()

    fun clearAll() {
        interfaceRoles.clear()
        staticRules.clear()
        pools.clear()
        dynamicRules.clear()
        translations.clear()
        totalHits = 0L
        totalMisses = 0L
    }
}
