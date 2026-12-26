package com.mobiletracer.engine.l3

import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.packet.IpProtocol
import com.mobiletracer.engine.packet.Ipv4Packet
import com.mobiletracer.engine.packet.TcpPacket
import com.mobiletracer.engine.packet.UdpPacket

data class QosClassMap(
    val name: String,
    var matchAll: Boolean = true,
    val matchAclNames: MutableList<String> = mutableListOf(),
    val matchDscpValues: MutableList<Int> = mutableListOf(),
    val matchProtocols: MutableList<String> = mutableListOf()
) {
    fun matches(packet: Ipv4Packet, aclEngine: AclEngine): Boolean {
        val checks = mutableListOf<Boolean>()
        for (aclName in matchAclNames) {
            val acl = aclEngine.accessLists[aclName]
            checks.add(acl != null && acl.evaluate(packet) == AclAction.PERMIT)
        }
        for (dscp in matchDscpValues) {
            checks.add(packet.dscp == dscp)
        }
        for (proto in matchProtocols) {
            val hit = when (proto.lowercase()) {
                "icmp" -> packet.payload.ipProtocol == IpProtocol.ICMP
                "tcp" -> packet.payload.ipProtocol == IpProtocol.TCP
                "udp" -> packet.payload.ipProtocol == IpProtocol.UDP
                "http" -> (packet.payload as? TcpPacket)?.let { it.dstPort == 80 || it.srcPort == 80 } == true
                "ssh" -> (packet.payload as? TcpPacket)?.let { it.dstPort == 22 || it.srcPort == 22 } == true
                "rtp", "voip" -> (packet.payload as? UdpPacket)?.let { it.dstPort in 16384..32767 } == true
                else -> false
            }
            checks.add(hit)
        }
        if (checks.isEmpty()) return false
        return if (matchAll) checks.all { it } else checks.any { it }
    }
}

data class QosPolicyClassEntry(
    val className: String,
    var setDscp: Int? = null,
    var priorityKbps: Int? = null, // LLQ Strict Priority
    var bandwidthKbps: Int? = null, // CBWFQ Guaranteed Bandwidth
    var policeBps: Long? = null, // Rate-limit policing (drops excess packets!)
    var shapeAverageBps: Long? = null,
    var queueLimitPackets: Int = 16,
    var matchedPackets: Long = 0L,
    var matchedBytes: Long = 0L,
    var conformedPackets: Long = 0L,
    var exceededDroppedPackets: Long = 0L,
    var shapedDelayedPackets: Long = 0L,
    var tailDroppedPackets: Long = 0L,
    var currentWindowStartMs: Long = -1L,
    var currentWindowBits: Long = 0L,
    var shapeNextFreeAtMs: Long = 0L
)

data class QosPolicyMap(
    val name: String,
    val classes: MutableMap<String, QosPolicyClassEntry> = linkedMapOf()
) {
    fun getOrCreateClass(className: String): QosPolicyClassEntry =
        classes.getOrPut(className) { QosPolicyClassEntry(className) }
}

data class QosEvalResult(
    val packet: Ipv4Packet?, // null if dropped by `police` or congestion tail-drop
    val matchedClassName: String?,
    val droppedByPolice: Boolean = false,
    val droppedByCongestion: Boolean = false,
    val queueDelayMs: Long = 0L
)

/**
 * Authentic Cisco MQC QoS engine (`class-map` -> `policy-map` -> `service-policy input|output`):
 * - Classifies live IPv4 packets by ACL, DSCP, or protocol
 * - Rewrites real [Ipv4Packet.dscp] bits on the wire (`set ip dscp ef|af41|cs3|<0-63>`)
 * - Enforces token-window `police <bps>` dropping excess traffic
 * - Simulates real `shape average <bps>` egress queuing latency & tail-drop under congestion,
 *   while `priority <kbps>` LLQ traffic gets strict 0ms low-latency scheduling
 * - Tracks per-class LLQ/CBWFQ/policer/shaper/tail-drop statistics for `show policy-map interface`
 */
class QosEngine {
    val classMaps: MutableMap<String, QosClassMap> = linkedMapOf()
    val policyMaps: MutableMap<String, QosPolicyMap> = linkedMapOf()
    val inputPolicies: MutableMap<InterfaceName, String> = linkedMapOf()
    val outputPolicies: MutableMap<InterfaceName, String> = linkedMapOf()

    fun getOrCreateClassMap(name: String, matchAll: Boolean = true): QosClassMap =
        classMaps.getOrPut(name) { QosClassMap(name, matchAll) }

    fun getOrCreatePolicyMap(name: String): QosPolicyMap =
        policyMaps.getOrPut(name) { QosPolicyMap(name) }

    fun applyInputPolicy(iface: InterfaceName, packet: Ipv4Packet, nowMs: Long, aclEngine: AclEngine): QosEvalResult =
        applyPolicy(inputPolicies[iface], packet, nowMs, aclEngine)

    fun applyOutputPolicy(iface: InterfaceName, packet: Ipv4Packet, nowMs: Long, aclEngine: AclEngine): QosEvalResult =
        applyPolicy(outputPolicies[iface], packet, nowMs, aclEngine)

    private fun applyPolicy(
        policyName: String?,
        packet: Ipv4Packet,
        nowMs: Long,
        aclEngine: AclEngine
    ): QosEvalResult {
        val pmap = policyName?.let { policyMaps[it] } ?: return QosEvalResult(packet, null)
        var matchedEntry: QosPolicyClassEntry? = null
        for ((cname, entry) in pmap.classes) {
            if (cname.equals("class-default", ignoreCase = true)) continue
            val cmap = classMaps[cname] ?: continue
            if (cmap.matches(packet, aclEngine)) {
                matchedEntry = entry
                break
            }
        }
        if (matchedEntry == null) {
            matchedEntry = pmap.classes["class-default"]
        }
        if (matchedEntry == null) return QosEvalResult(packet, null)

        matchedEntry.matchedPackets++
        matchedEntry.matchedBytes += packet.sizeBytes

        // 1. Enforce rate-limiting `police <bps>` over a 1-second sliding window
        val limitBps = matchedEntry.policeBps
        if (limitBps != null) {
            if (matchedEntry.currentWindowStartMs < 0L || (nowMs - matchedEntry.currentWindowStartMs) >= 1_000L) {
                matchedEntry.currentWindowStartMs = nowMs
                matchedEntry.currentWindowBits = 0L
            }
            val pktBits = packet.sizeBytes.toLong() * 8L
            if (matchedEntry.currentWindowBits + pktBits > limitBps) {
                matchedEntry.exceededDroppedPackets++
                return QosEvalResult(packet = null, matchedClassName = matchedEntry.className, droppedByPolice = true)
            }
            matchedEntry.currentWindowBits += pktBits
            matchedEntry.conformedPackets++
        }

        // 2. Simulate real Traffic Shaping (`shape average <bps>`) queuing delay + tail-drop congestion
        //    (LLQ strict `priority` classes bypass shaping backlog!)
        var queueDelayMs = 0L
        val shapeBps = matchedEntry.shapeAverageBps
        if (shapeBps != null && shapeBps > 0L && matchedEntry.priorityKbps == null) {
            val serializationMs = ((packet.sizeBytes.toLong() * 8_000L) / shapeBps).coerceAtLeast(1L)
            val backlogMs = (matchedEntry.shapeNextFreeAtMs - nowMs).coerceAtLeast(0L)
            val estQueuedPackets = (backlogMs / serializationMs).toInt()
            if (estQueuedPackets >= matchedEntry.queueLimitPackets) {
                matchedEntry.tailDroppedPackets++
                return QosEvalResult(
                    packet = null,
                    matchedClassName = matchedEntry.className,
                    droppedByCongestion = true
                )
            }
            queueDelayMs = backlogMs
            if (queueDelayMs > 0L) matchedEntry.shapedDelayedPackets++
            matchedEntry.shapeNextFreeAtMs = maxOf(nowMs, matchedEntry.shapeNextFreeAtMs) + serializationMs
        }

        val outPkt = matchedEntry.setDscp?.let { packet.copy(dscp = it) } ?: packet
        return QosEvalResult(
            packet = outPkt,
            matchedClassName = matchedEntry.className,
            queueDelayMs = queueDelayMs
        )
    }

    fun formatShowPolicyMapInterface(iface: InterfaceName): String = buildString {
        appendLine(iface.canonical)
        inputPolicies[iface]?.let { appendPolicyBlock("input", it) }
        outputPolicies[iface]?.let { appendPolicyBlock("output", it) }
    }.trimEnd()

    private fun StringBuilder.appendPolicyBlock(dir: String, pmapName: String) {
        val pmap = policyMaps[pmapName] ?: return
        appendLine("  Service-policy $dir: ${pmap.name}")
        for (c in pmap.classes.values) {
            appendLine("    Class-map: ${c.className}")
            appendLine("      ${c.matchedPackets} packets, ${c.matchedBytes} bytes")
            c.setDscp?.let { appendLine("      QoS Set dscp $it") }
            c.priorityKbps?.let { appendLine("      Priority: $it kbps (LLQ)") }
            c.bandwidthKbps?.let { appendLine("      Bandwidth: $it kbps (CBWFQ)") }
            c.policeBps?.let {
                appendLine("      police: cir $it bps, conformed ${c.conformedPackets} packets, exceeded/dropped ${c.exceededDroppedPackets} packets")
            }
            c.shapeAverageBps?.let {
                appendLine("      Traffic Shaping: average $it bps, delayed ${c.shapedDelayedPackets} pkts, tail-dropped ${c.tailDroppedPackets} pkts")
            }
        }
    }

    fun clear() {
        classMaps.clear()
        policyMaps.clear()
        inputPolicies.clear()
        outputPolicies.clear()
    }

    companion object {
        fun parseDscpValue(token: String): Int? = token.toIntOrNull()?.takeIf { it in 0..63 } ?: when (token.lowercase()) {
            "default", "be", "cs0" -> 0
            "cs1" -> 8
            "af11" -> 10
            "af12" -> 12
            "af13" -> 14
            "cs2" -> 16
            "af21" -> 18
            "af22" -> 20
            "af23" -> 22
            "cs3" -> 24
            "af31" -> 26
            "af32" -> 28
            "af33" -> 30
            "cs4" -> 32
            "af41" -> 34
            "af42" -> 36
            "af43" -> 38
            "cs5" -> 40
            "ef" -> 46
            "cs6" -> 48
            "cs7" -> 56
            else -> null
        }
    }
}

data class AaaServerHost(
    val protocol: String, // "tacacs+" or "radius"
    val hostIp: Ipv4Address,
    val sharedSecret: String,
    val port: Int = if (protocol == "tacacs+") 49 else 1812
)

/**
 * Cisco AAA (`aaa new-model`) engine supporting TACACS+ and RADIUS external servers
 * with authentic fallback to `local` ONLY when external AAA servers are unreachable.
 */
class AaaEngine {
    var newModelEnabled: Boolean = false
    val servers: MutableList<AaaServerHost> = mutableListOf()
    val loginMethodList: MutableList<String> = mutableListOf() // e.g. ["tacacs+", "local"] or ["radius", "local"]

    fun addServer(protocol: String, hostIp: Ipv4Address, secret: String) {
        val norm = protocol.lowercase()
        servers.removeIf { it.protocol == norm && it.hostIp == hostIp }
        servers.add(AaaServerHost(norm, hostIp, secret))
    }

    fun clear() {
        newModelEnabled = false
        servers.clear()
        loginMethodList.clear()
    }
}
