package com.mobiletracer.engine.l2

import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddress
import com.mobiletracer.engine.model.VlanId
import com.mobiletracer.engine.packet.ArpPacket
import com.mobiletracer.engine.packet.DhcpMessageType
import com.mobiletracer.engine.packet.DhcpPayload
import com.mobiletracer.engine.packet.EthernetFrame
import com.mobiletracer.engine.packet.Ipv4Packet

data class DhcpSnoopingBinding(
    val macAddress: MacAddress,
    val ipAddress: Ipv4Address,
    val vlanId: VlanId,
    val interfaceName: InterfaceName,
    val leaseSeconds: Int = 86_400,
    val learnedAtMs: Long = 0L
)

data class L2SecurityCheckResult(
    val permitted: Boolean,
    val feature: String = "",
    val reason: String? = null
)

/**
 * Genuine Catalyst Layer 2 Security Engine:
 * - **DHCP Snooping**: drops rogue DHCP Offer/Ack/Nak on untrusted switchports and builds a real
 *   `(MAC, IP, VLAN, Interface)` binding database from legitimate DHCP ACKs on trusted ports.
 * - **Dynamic ARP Inspection (DAI)**: validates ARP sender MAC + IP on untrusted ports in
 *   DAI-enabled VLANs against the DHCP Snooping binding table, blocking ARP spoofing/poisoning.
 * - **IP Source Guard (`ip verify source`)**: validates ingress IPv4 source IP + MAC on enabled
 *   ports against the DHCP Snooping binding table.
 */
class L2SecurityEngine {
    var dhcpSnoopingEnabled: Boolean = false
    val dhcpSnoopingVlans: MutableSet<VlanId> = linkedSetOf()
    val dhcpSnoopingTrustedPorts: MutableSet<InterfaceName> = linkedSetOf()
    val snoopingBindings: MutableMap<Pair<MacAddress, VlanId>, DhcpSnoopingBinding> = linkedMapOf()
    var dhcpSnoopingDrops: Long = 0L

    val daiEnabledVlans: MutableSet<VlanId> = linkedSetOf()
    val daiTrustedPorts: MutableSet<InterfaceName> = linkedSetOf()
    var daiDrops: Long = 0L

    val ipSourceGuardPorts: MutableSet<InterfaceName> = linkedSetOf()
    var ipSourceGuardDrops: Long = 0L

    fun evaluateDhcpPacket(
        ingressPort: InterfaceName,
        vlanId: VlanId,
        dhcp: DhcpPayload,
        nowMs: Long
    ): L2SecurityCheckResult {
        if (!dhcpSnoopingEnabled || vlanId !in dhcpSnoopingVlans) {
            return L2SecurityCheckResult(permitted = true)
        }
        val isTrusted = ingressPort in dhcpSnoopingTrustedPorts
        val isServerMessage = dhcp.messageType == DhcpMessageType.OFFER ||
            dhcp.messageType == DhcpMessageType.ACK ||
            dhcp.messageType == DhcpMessageType.NAK

        if (isServerMessage && !isTrusted) {
            dhcpSnoopingDrops++
            return L2SecurityCheckResult(
                permitted = false,
                feature = "DHCP Snooping",
                reason = "Untrusted port ${ingressPort.shortName} (VLAN ${vlanId.value}) received rogue DHCP ${dhcp.messageType.name}"
            )
        }
        return L2SecurityCheckResult(permitted = true)
    }

    /**
     * Records a legitimate DHCP binding when a trusted DHCP server's ACK is forwarded out
     * toward the requesting client's access port.
     */
    fun recordBindingFromAck(
        clientPort: InterfaceName,
        vlanId: VlanId,
        dhcp: DhcpPayload,
        nowMs: Long
    ) {
        if (!dhcpSnoopingEnabled || vlanId !in dhcpSnoopingVlans) return
        if (dhcp.messageType != DhcpMessageType.ACK) return
        val ip = dhcp.offeredOrRequestedIp
        if (ip.isUnspecified) return
        snoopingBindings[dhcp.clientMac to vlanId] = DhcpSnoopingBinding(
            macAddress = dhcp.clientMac,
            ipAddress = ip,
            vlanId = vlanId,
            interfaceName = clientPort,
            leaseSeconds = 86_400,
            learnedAtMs = nowMs
        )
    }

    fun addStaticBinding(mac: MacAddress, ip: Ipv4Address, vlanId: VlanId, port: InterfaceName, nowMs: Long = 0L) {
        snoopingBindings[mac to vlanId] = DhcpSnoopingBinding(mac, ip, vlanId, port, leaseSeconds = 0, learnedAtMs = nowMs)
    }

    fun evaluateDai(
        ingressPort: InterfaceName,
        vlanId: VlanId,
        arp: ArpPacket
    ): L2SecurityCheckResult {
        if (vlanId !in daiEnabledVlans) return L2SecurityCheckResult(permitted = true)
        if (ingressPort in daiTrustedPorts) return L2SecurityCheckResult(permitted = true)

        val binding = snoopingBindings[arp.senderMac to vlanId]
        val valid = binding != null &&
            binding.ipAddress == arp.senderIp &&
            binding.interfaceName == ingressPort

        if (!valid) {
            daiDrops++
            return L2SecurityCheckResult(
                permitted = false,
                feature = "Dynamic ARP Inspection (DAI)",
                reason = "ARP packet from ${arp.senderMac.toCiscoString()} / ${arp.senderIp} on untrusted ${ingressPort.shortName} (VLAN ${vlanId.value}) failed DHCP Snooping binding check"
            )
        }
        return L2SecurityCheckResult(permitted = true)
    }

    fun evaluateIpSourceGuard(
        ingressPort: InterfaceName,
        vlanId: VlanId,
        frame: EthernetFrame,
        ipv4: Ipv4Packet
    ): L2SecurityCheckResult {
        if (ingressPort !in ipSourceGuardPorts) return L2SecurityCheckResult(permitted = true)
        if (ipv4.srcIp == Ipv4Address.UNSPECIFIED) return L2SecurityCheckResult(permitted = true) // Allow DHCP Discover/Request
        val binding = snoopingBindings[frame.srcMac to vlanId]
        val valid = binding != null &&
            binding.ipAddress == ipv4.srcIp &&
            binding.interfaceName == ingressPort
        if (!valid) {
            ipSourceGuardDrops++
            return L2SecurityCheckResult(
                permitted = false,
                feature = "IP Source Guard",
                reason = "Spoofed IPv4 source ${ipv4.srcIp} (${frame.srcMac.toCiscoString()}) on ${ingressPort.shortName} has no matching DHCP snooping binding"
            )
        }
        return L2SecurityCheckResult(permitted = true)
    }

    fun formatShowDhcpSnoopingBindings(): String = buildString {
        appendLine("MacAddress          IpAddress        Lease(sec)  Type           VLAN  Interface")
        appendLine("------------------  ---------------  ----------  -------------  ----  --------------------")
        for (b in snoopingBindings.values) {
            val typeStr = if (b.leaseSeconds == 0) "static" else "dhcp-snooping"
            appendLine(
                "${b.macAddress.toColonString().padEnd(18)}  " +
                    "${b.ipAddress.toDottedDecimal().padEnd(15)}  " +
                    "${b.leaseSeconds.toString().padEnd(10)}  " +
                    "${typeStr.padEnd(13)}  " +
                    "${b.vlanId.value.toString().padEnd(4)}  " +
                    b.interfaceName.canonical
            )
        }
        appendLine("Total number of bindings: ${snoopingBindings.size}")
    }.trimEnd()

    fun formatShowDaiSummary(): String = buildString {
        appendLine("Dynamic ARP Inspection VLANs: ${daiEnabledVlans.sortedBy { it.value }.joinToString(",") { it.value.toString() }.ifEmpty { "none" }}")
        appendLine("Trusted Interfaces: ${daiTrustedPorts.sorted().joinToString(", ") { it.shortName }.ifEmpty { "none" }}")
        appendLine("Total DAI Dropped Packets: $daiDrops")
    }.trimEnd()

    fun clear() {
        dhcpSnoopingEnabled = false
        dhcpSnoopingVlans.clear()
        dhcpSnoopingTrustedPorts.clear()
        snoopingBindings.clear()
        dhcpSnoopingDrops = 0L
        daiEnabledVlans.clear()
        daiTrustedPorts.clear()
        daiDrops = 0L
        ipSourceGuardPorts.clear()
        ipSourceGuardDrops = 0L
    }
}
