package com.mobiletracer.engine.device

import com.mobiletracer.engine.l3.AclAction
import com.mobiletracer.engine.model.CiscoHardwareModel
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.DeviceType
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.InterfaceType
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.model.NetworkEventCategory
import com.mobiletracer.engine.packet.IcmpPacket
import com.mobiletracer.engine.packet.IcmpType
import com.mobiletracer.engine.packet.Ipv4Packet
import com.mobiletracer.engine.packet.OsiLayer
import com.mobiletracer.engine.packet.TcpPacket
import com.mobiletracer.engine.packet.UdpPacket
import com.mobiletracer.engine.physical.AdminState
import com.mobiletracer.engine.physical.LinkSpeed
import com.mobiletracer.engine.physical.MediaRole
import com.mobiletracer.engine.physical.NetworkInterface
import com.mobiletracer.engine.sim.PacketTraceAction
import com.mobiletracer.engine.sim.SimulationEngine

data class FirewallSessionKey(
    val protocol: String,
    val initiatorIp: Ipv4Address,
    val responderIp: Ipv4Address,
    val initiatorPort: Int,
    val responderPort: Int
)

data class FirewallSessionEntry(
    val key: FirewallSessionKey,
    val ingressZone: String,
    val egressZone: String,
    val createdAtMs: Long,
    var lastSeenMs: Long,
    var packetCount: Long = 1L
)

/**
 * Genuine Stateful **Cisco ASA 5506-X** Security Appliance:
 * - Interface security zones (`nameif inside|outside|dmz`, `security-level 0..100`)
 * - Authentic ASA stateful inspection engine:
 *   - Higher security-level → Lower security-level traffic permitted by default (unless denied by ACL),
 *     creating a live stateful session entry (`show conn`) so return traffic is automatically permitted!
 *   - Lower security-level → Higher security-level traffic DENIED by default unless matching an active
 *     stateful return session OR explicitly permitted by an ingress ACL!
 * - Supports IPv4 routing, static/PAT NAT, standard/extended ACLs, and full ASA syslog auditing.
 */
class FirewallDevice(
    id: DeviceId,
    hostname: String = id.value,
    macGenerator: MacAddressGenerator = MacAddressGenerator(oui = 0x001D_A2L),
    canvasX: Float = 0f,
    canvasY: Float = 0f
) : RouterDevice(
    id = id,
    hostname = hostname,
    gigabitPorts = 0,
    macGenerator = macGenerator,
    canvasX = canvasX,
    canvasY = canvasY,
    deviceTypeOverride = DeviceType.FIREWALL,
    hardwareModelOverride = CiscoHardwareModel.ASA_5506X
) {
    val sessions: MutableMap<FirewallSessionKey, FirewallSessionEntry> = linkedMapOf()
    var statefulDrops: Long = 0L

    init {
        for (port in 1..4) {
            registerInterface(
                NetworkInterface(
                    deviceId = id,
                    name = InterfaceName(InterfaceType.GIGABIT_ETHERNET, "1/$port"),
                    macAddress = macGenerator.next(),
                    maxSpeed = LinkSpeed.MBPS_1000,
                    mediaRole = MediaRole.MDI,
                    initialAdminState = AdminState.ADMIN_DOWN,
                    autoMdixEnabled = true,
                    isSwitchport = false
                )
            )
        }
        // Default Cisco ASA 5506-X convention: Gi1/1 = outside (0), Gi1/2 = inside (100)
        _interfaces[InterfaceName(InterfaceType.GIGABIT_ETHERNET, "1/1")]?.apply {
            zoneName = "outside"
            securityLevel = 0
        }
        _interfaces[InterfaceName(InterfaceType.GIGABIT_ETHERNET, "1/2")]?.apply {
            zoneName = "inside"
            securityLevel = 100
        }
    }

    override fun evaluateFirewallPolicy(
        ingress: NetworkInterface,
        egress: NetworkInterface,
        packet: Ipv4Packet,
        engine: SimulationEngine
    ): Boolean {
        val inZone = ingress.zoneName ?: ingress.name.shortName
        val outZone = egress.zoneName ?: egress.name.shortName
        val inLevel = ingress.securityLevel
        val outLevel = egress.securityLevel
        val nowMs = engine.currentTimeMs

        val (proto, srcPort, dstPort) = extractFiveTuple(packet)

        // 1. Check if this packet is valid stateful RETURN traffic for an established session!
        // Real Cisco ASA ICMP inspection only permits Echo Reply / ICMP error messages in the reverse
        // direction; an unsolicited Echo Request from outside->inside is a NEW session and must NOT match!
        val isEligibleReturn = when (val p = packet.payload) {
            is IcmpPacket -> p.type != IcmpType.ECHO_REQUEST
            else -> true
        }
        val reverseKey = FirewallSessionKey(
            protocol = proto,
            initiatorIp = packet.dstIp,
            responderIp = packet.srcIp,
            initiatorPort = dstPort,
            responderPort = srcPort
        )
        val existingReturn = if (isEligibleReturn) sessions[reverseKey] else null
        if (existingReturn != null) {
            existingReturn.lastSeenMs = nowMs
            existingReturn.packetCount++
            engine.recordTrace(
                deviceId = id,
                interfaceName = egress.name,
                linkId = egress.connectedLinkId,
                action = PacketTraceAction.FORWARDED,
                layer = OsiLayer.LAYER_4_TRANSPORT,
                summary = "ASA Stateful Session Match ($inZone[$inLevel] -> $outZone[$outLevel]): $proto return flow permitted",
                frame = com.mobiletracer.engine.packet.EthernetFrame(ingress.macAddress, egress.macAddress, payload = packet)
            )
            return true
        }

        // 2. Check explicit ingress ACL (if bound) — can explicitly PERMIT lower->higher or DENY higher->lower
        val inAclName = aclEngine.inboundGroups[ingress.name]
        val explicitAclAction = inAclName?.let { aclEngine.accessLists[it]?.evaluate(packet) }
        if (explicitAclAction == AclAction.DENY) {
            statefulDrops++
            logSyslog(
                "ASA", 4, "106023",
                "Deny $proto src $inZone:${packet.srcIp}/$srcPort dst $outZone:${packet.dstIp}/$dstPort by access-group \"$inAclName\"",
                NetworkEventCategory.FIREWALL, ingress.name
            )
            return false
        }

        // 3. ASA Security-Level rule: higher -> lower allowed by default; lower/equal -> higher requires explicit ACL permit!
        val permittedByZone = (inLevel > outLevel) || (explicitAclAction == AclAction.PERMIT)
        if (!permittedByZone) {
            statefulDrops++
            logSyslog(
                "ASA", 4, "106023",
                "Deny $proto src $inZone($inLevel):${packet.srcIp}/$srcPort dst $outZone($outLevel):${packet.dstIp}/$dstPort (lower-to-higher security level without ACL permit)",
                NetworkEventCategory.FIREWALL, ingress.name
            )
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingress.name,
                linkId = ingress.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_4_TRANSPORT,
                summary = "ASA Firewall DENIED $inZone(sec=$inLevel) -> $outZone(sec=$outLevel) $proto ${packet.srcIp} -> ${packet.dstIp} (no stateful session or ACL permit)",
                frame = com.mobiletracer.engine.packet.EthernetFrame(ingress.macAddress, egress.macAddress, payload = packet)
            )
            return false
        }

        // 4. Permitted new flow -> install stateful connection entry so return packets pass!
        val forwardKey = FirewallSessionKey(proto, packet.srcIp, packet.dstIp, srcPort, dstPort)
        sessions[forwardKey] = FirewallSessionEntry(
            key = forwardKey,
            ingressZone = inZone,
            egressZone = outZone,
            createdAtMs = nowMs,
            lastSeenMs = nowMs
        )
        logSyslog(
            "ASA", 6, "302013",
            "Built outbound $proto connection from $inZone:${packet.srcIp}/$srcPort to $outZone:${packet.dstIp}/$dstPort",
            NetworkEventCategory.FIREWALL, egress.name
        )
        return true
    }

    private fun extractFiveTuple(packet: Ipv4Packet): Triple<String, Int, Int> = when (val l4 = packet.payload) {
        is TcpPacket -> Triple("TCP", l4.srcPort, l4.dstPort)
        is UdpPacket -> Triple("UDP", l4.srcPort, l4.dstPort)
        is IcmpPacket -> {
            val id = l4.identifier
            // Echo Request & Reply share the same ICMP identifier for stateful return matching
            Triple("ICMP", id, id)
        }
        else -> Triple(l4.protocolTag, 0, 0)
    }

    fun formatShowNameif(): String = buildString {
        appendLine("Interface                Name                     Security")
        for (iface in _interfaces.values.sortedBy { it.name }) {
            val z = iface.zoneName ?: "-"
            appendLine("${iface.name.canonical.padEnd(25)}${z.padEnd(25)}${iface.securityLevel}")
        }
    }.trimEnd()

    fun formatShowConn(): String = buildString {
        appendLine("${sessions.size} in use, ${sessions.size} most used (stateful drops: $statefulDrops)")
        for (s in sessions.values) {
            appendLine("${s.key.protocol} ${s.egressZone} ${s.key.responderIp}:${s.key.responderPort} ${s.ingressZone} ${s.key.initiatorIp}:${s.key.initiatorPort}, packets ${s.packetCount}")
        }
    }.trimEnd()

    override fun appendDeviceSpecificInterfaceConfig(builder: StringBuilder, iface: NetworkInterface) {
        iface.zoneName?.let { builder.appendLine(" nameif $it") }
        if (iface.zoneName != null) {
            builder.appendLine(" security-level ${iface.securityLevel}")
        }
        super.appendDeviceSpecificInterfaceConfig(builder, iface)
    }
}
