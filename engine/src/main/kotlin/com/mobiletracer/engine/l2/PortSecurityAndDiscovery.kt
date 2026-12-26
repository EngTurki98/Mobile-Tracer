package com.mobiletracer.engine.l2

import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddress
import com.mobiletracer.engine.packet.CdpPacket
import com.mobiletracer.engine.packet.LldpPacket
import kotlinx.serialization.Serializable

@Serializable
enum class PortSecurityViolationMode(val cliKeyword: String) {
    PROTECT("protect"),
    RESTRICT("restrict"),
    SHUTDOWN("shutdown")
}

data class PortSecurityConfig(
    var enabled: Boolean = false,
    var maxMacAddresses: Int = 1,
    var violationMode: PortSecurityViolationMode = PortSecurityViolationMode.SHUTDOWN,
    var stickyEnabled: Boolean = false,
    val staticMacs: MutableSet<MacAddress> = linkedSetOf(),
    val stickyMacs: MutableSet<MacAddress> = linkedSetOf(),
    val dynamicMacs: MutableSet<MacAddress> = linkedSetOf(),
    var violationCount: Long = 0L,
    var lastSourceMac: MacAddress? = null
) {
    val allSecureMacs: Set<MacAddress>
        get() = staticMacs + stickyMacs + dynamicMacs
}

enum class PortSecurityDecision {
    PERMIT,
    DROP_PROTECT,
    DROP_RESTRICT,
    ERR_DISABLE_SHUTDOWN
}

/**
 * Layer 2 Switch Port Security enforcement engine supporting static/sticky MACs,
 * `maximum` limits, and `protect` / `restrict` / `shutdown` (`err-disabled`) violations.
 */
class PortSecurityEngine {
    val configs: MutableMap<InterfaceName, PortSecurityConfig> = linkedMapOf()

    fun configFor(port: InterfaceName): PortSecurityConfig =
        configs.getOrPut(port) { PortSecurityConfig() }

    /**
     * Evaluates an ingress frame's source MAC against [port]'s port-security policy.
     */
    fun evaluateIngress(port: InterfaceName, srcMac: MacAddress): PortSecurityDecision {
        val cfg = configs[port] ?: return PortSecurityDecision.PERMIT
        if (!cfg.enabled) return PortSecurityDecision.PERMIT
        if (!srcMac.isUnicast || srcMac.isZero) return PortSecurityDecision.PERMIT

        cfg.lastSourceMac = srcMac
        if (srcMac in cfg.allSecureMacs) {
            return PortSecurityDecision.PERMIT
        }

        // Check if there is room to dynamically/stickily learn this new MAC
        if (cfg.allSecureMacs.size < cfg.maxMacAddresses) {
            if (cfg.stickyEnabled) {
                cfg.stickyMacs.add(srcMac)
            } else {
                cfg.dynamicMacs.add(srcMac)
            }
            return PortSecurityDecision.PERMIT
        }

        // Violation!
        return when (cfg.violationMode) {
            PortSecurityViolationMode.PROTECT -> PortSecurityDecision.DROP_PROTECT
            PortSecurityViolationMode.RESTRICT -> {
                cfg.violationCount++
                PortSecurityDecision.DROP_RESTRICT
            }
            PortSecurityViolationMode.SHUTDOWN -> {
                cfg.violationCount++
                PortSecurityDecision.ERR_DISABLE_SHUTDOWN
            }
        }
    }

    fun clearDynamicOnLinkDown(port: InterfaceName) {
        configs[port]?.dynamicMacs?.clear()
    }

    fun reset() {
        configs.clear()
    }

    fun formatShowPortSecurity(portFilter: InterfaceName? = null): String = buildString {
        if (portFilter != null) {
            val cfg = configs[portFilter] ?: PortSecurityConfig()
            appendLine("Port Security              : ${if (cfg.enabled) "Enabled" else "Disabled"}")
            appendLine("Violation Mode             : ${cfg.violationMode.cliKeyword.replaceFirstChar { it.uppercase() }}")
            appendLine("Maximum MAC Addresses      : ${cfg.maxMacAddresses}")
            appendLine("Total MAC Addresses        : ${cfg.allSecureMacs.size}")
            appendLine("Configured MAC Addresses   : ${cfg.staticMacs.size}")
            appendLine("Sticky MAC Addresses       : ${cfg.stickyMacs.size}")
            appendLine("Last Source Address        : ${cfg.lastSourceMac?.toCiscoString() ?: "0000.0000.0000"}")
            appendLine("Security Violation Count   : ${cfg.violationCount}")
        } else {
            appendLine("Secure Port  MaxSecureAddr  CurrentAddr  SecurityViolation  Security Action")
            appendLine("                (Count)       (Count)          (Count)")
            appendLine("---------------------------------------------------------------------------")
            for ((port, cfg) in configs.entries.sortedBy { it.key }) {
                if (!cfg.enabled) continue
                appendLine(
                    "${port.shortName.padEnd(12)} ${cfg.maxMacAddresses.toString().padStart(11)} ${cfg.allSecureMacs.size.toString().padStart(13)} ${cfg.violationCount.toString().padStart(18)}  ${cfg.violationMode.cliKeyword}"
                )
            }
        }
    }.trimEnd()
}

data class CdpNeighborEntry(
    val localInterface: InterfaceName,
    val remoteDeviceId: String,
    val remoteInterface: String,
    val platform: String,
    val capabilities: String,
    val managementIp: Ipv4Address?,
    val nativeVlan: Int,
    val holdTimeSec: Int,
    val lastHeardMs: Long
)

data class LldpNeighborEntry(
    val localInterface: InterfaceName,
    val remoteSystemName: String,
    val remoteChassisMac: MacAddress,
    val remotePortId: String,
    val capabilities: String,
    val ttlSec: Int,
    val lastHeardMs: Long
)

/**
 * Live CDP (Cisco Discovery Protocol) and LLDP (IEEE 802.1AB) neighbor tables.
 */
class NeighborDiscoveryTable {
    var cdpEnabled: Boolean = true
    var lldpEnabled: Boolean = false

    val cdpNeighbors: MutableMap<InterfaceName, CdpNeighborEntry> = linkedMapOf()
    val lldpNeighbors: MutableMap<InterfaceName, LldpNeighborEntry> = linkedMapOf()

    fun recordCdp(localPort: InterfaceName, packet: CdpPacket, nowMs: Long) {
        if (!cdpEnabled) return
        cdpNeighbors[localPort] = CdpNeighborEntry(
            localInterface = localPort,
            remoteDeviceId = packet.deviceHostname,
            remoteInterface = packet.localPortName,
            platform = packet.platform,
            capabilities = packet.capabilities,
            managementIp = packet.managementIp,
            nativeVlan = packet.nativeVlan,
            holdTimeSec = packet.holdTimeSec,
            lastHeardMs = nowMs
        )
    }

    fun recordLldp(localPort: InterfaceName, packet: LldpPacket, nowMs: Long) {
        if (!lldpEnabled) return
        lldpNeighbors[localPort] = LldpNeighborEntry(
            localInterface = localPort,
            remoteSystemName = packet.systemName,
            remoteChassisMac = packet.chassisMac,
            remotePortId = packet.portId,
            capabilities = packet.capabilities,
            ttlSec = packet.ttlSec,
            lastHeardMs = nowMs
        )
    }

    fun removeInterface(port: InterfaceName) {
        cdpNeighbors.remove(port)
        lldpNeighbors.remove(port)
    }

    fun clear() {
        cdpNeighbors.clear()
        lldpNeighbors.clear()
    }

    fun formatShowCdpNeighbors(detail: Boolean = false, nowMs: Long = 0L): String {
        if (!cdpEnabled) return "% CDP is not enabled"
        if (!detail) {
            return buildString {
                appendLine("Capability Codes: R - Router, T - Trans Bridge, B - Source Route Bridge")
                appendLine("                  S - Switch, H - Host, I - IGMP, r - Repeater")
                appendLine()
                appendLine("Device ID        Local Intrfce     Holdtme    Capability  Platform       Port ID")
                for (n in cdpNeighbors.values.sortedBy { it.localInterface }) {
                    val elapsedSec = ((nowMs - n.lastHeardMs) / 1000L).coerceAtLeast(0L)
                    val remaining = (n.holdTimeSec - elapsedSec).coerceAtLeast(0L)
                    appendLine(
                        "${n.remoteDeviceId.padEnd(16)} ${n.localInterface.shortName.padEnd(17)} ${remaining.toString().padEnd(10)} ${n.capabilities.padEnd(11)} ${n.platform.take(14).padEnd(14)} ${n.remoteInterface}"
                    )
                }
            }.trimEnd()
        }
        return buildString {
            for (n in cdpNeighbors.values.sortedBy { it.localInterface }) {
                appendLine("-------------------------")
                appendLine("Device ID: ${n.remoteDeviceId}")
                if (n.managementIp != null) {
                    appendLine("Entry address(es):")
                    appendLine("  IP address: ${n.managementIp}")
                }
                appendLine("Platform: ${n.platform},  Capabilities: ${n.capabilities}")
                appendLine("Interface: ${n.localInterface.canonical},  Port ID (outgoing port): ${n.remoteInterface}")
                appendLine("Holdtime : ${n.holdTimeSec} sec")
                appendLine("Native VLAN: ${n.nativeVlan}")
            }
        }.trimEnd()
    }

    fun formatShowLldpNeighbors(nowMs: Long = 0L): String {
        if (!lldpEnabled) return "% LLDP is not enabled"
        return buildString {
            appendLine("Device ID           Local Intf     Hold-time  Capability      Port ID")
            for (n in lldpNeighbors.values.sortedBy { it.localInterface }) {
                val elapsedSec = ((nowMs - n.lastHeardMs) / 1000L).coerceAtLeast(0L)
                val remaining = (n.ttlSec - elapsedSec).coerceAtLeast(0L)
                appendLine(
                    "${n.remoteSystemName.padEnd(19)} ${n.localInterface.shortName.padEnd(14)} ${remaining.toString().padEnd(10)} ${n.capabilities.padEnd(15)} ${n.remotePortId}"
                )
            }
            appendLine()
            append("Total entries displayed: ${lldpNeighbors.size}")
        }
    }
}
