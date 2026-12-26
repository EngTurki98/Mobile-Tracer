package com.mobiletracer.engine.l2

import com.mobiletracer.engine.device.VlanConfig
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.MacAddress
import com.mobiletracer.engine.model.VlanId
import com.mobiletracer.engine.packet.DtpPacket
import com.mobiletracer.engine.packet.EthernetFrame
import com.mobiletracer.engine.packet.VtpPacket
import com.mobiletracer.engine.physical.NetworkInterface
import com.mobiletracer.engine.physical.SwitchportMode
import kotlinx.serialization.Serializable

/**
 * Parses and formats Cisco IOS VLAN lists (e.g. `1,10,20-25,100`).
 */
object VlanListParser {
    fun parse(spec: String): Set<VlanId>? {
        val trimmed = spec.trim()
        if (trimmed.isEmpty()) return null
        val result = linkedSetOf<VlanId>()
        for (part in trimmed.split(',')) {
            val token = part.trim()
            if (token.isEmpty()) return null
            val dash = token.indexOf('-')
            if (dash < 0) {
                val id = token.toIntOrNull() ?: return null
                if (id !in 1..4094) return null
                result.add(VlanId(id))
            } else {
                val start = token.substring(0, dash).trim().toIntOrNull() ?: return null
                val end = token.substring(dash + 1).trim().toIntOrNull() ?: return null
                if (start !in 1..4094 || end !in 1..4094 || end < start) return null
                for (v in start..end) result.add(VlanId(v))
            }
        }
        return result
    }

    fun formatCompact(vlans: Collection<VlanId>?): String {
        if (vlans == null) return "1-4094"
        if (vlans.isEmpty()) return "none"
        val sorted = vlans.map { it.value }.distinct().sorted()
        val parts = mutableListOf<String>()
        var rangeStart = sorted[0]
        var prev = sorted[0]
        for (i in 1 until sorted.size) {
            val curr = sorted[i]
            if (curr == prev + 1) {
                prev = curr
            } else {
                parts.add(if (rangeStart == prev) "$rangeStart" else "$rangeStart-$prev")
                rangeStart = curr
                prev = curr
            }
        }
        parts.add(if (rangeStart == prev) "$rangeStart" else "$rangeStart-$prev")
        return parts.joinToString(",")
    }
}

/**
 * Cisco Dynamic Trunking Protocol (DTP) negotiation matrix & state handler.
 */
object DtpNegotiator {

    /**
     * Evaluates authentic Cisco DTP trunk formation given local and peer [SwitchportMode]s.
     */
    fun shouldOperateAsTrunk(localMode: SwitchportMode, peerMode: SwitchportMode?): Boolean =
        when (localMode) {
            SwitchportMode.TRUNK -> true
            SwitchportMode.ACCESS -> false
            SwitchportMode.DYNAMIC_DESIRABLE ->
                peerMode == SwitchportMode.TRUNK ||
                    peerMode == SwitchportMode.DYNAMIC_DESIRABLE ||
                    peerMode == SwitchportMode.DYNAMIC_AUTO
            SwitchportMode.DYNAMIC_AUTO ->
                peerMode == SwitchportMode.TRUNK ||
                    peerMode == SwitchportMode.DYNAMIC_DESIRABLE
        }

    fun parsePeerMode(name: String): SwitchportMode? =
        SwitchportMode.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }

    fun buildDtpFrame(
        iface: NetworkInterface,
        vtpDomain: String
    ): EthernetFrame = EthernetFrame(
        srcMac = iface.macAddress,
        dstMac = MacAddress.CISCO_CONTROL_MULTICAST,
        payload = DtpPacket(
            domainName = vtpDomain,
            adminMode = iface.switchportMode.name,
            operationalTrunk = iface.operationalTrunk
        )
    )
}

@Serializable
enum class VtpMode(val displayName: String) {
    SERVER("Server"),
    CLIENT("Client"),
    TRANSPARENT("Transparent"),
    OFF("Off")
}

/**
 * Cisco VTP (v1/v2/v3) state engine synchronizing VLAN databases across active 802.1Q trunks.
 */
class VtpEngine(
    var mode: VtpMode = VtpMode.SERVER,
    var version: Int = 2,
    var domainName: String = "",
    var password: String? = null
) {
    var revisionNumber: Int = 0
        private set

    fun setDomain(newDomain: String) {
        if (domainName != newDomain) {
            domainName = newDomain
            revisionNumber = 0
        }
    }

    fun incrementRevisionOnLocalChange() {
        if (mode == VtpMode.SERVER) {
            revisionNumber++
        }
    }

    fun buildAdvertisement(srcMac: MacAddress, vlans: Map<VlanId, VlanConfig>): EthernetFrame {
        val map = vlans.entries.associate { (k, v) -> k.value to v.name }
        return EthernetFrame(
            srcMac = srcMac,
            dstMac = MacAddress.CISCO_CONTROL_MULTICAST,
            payload = VtpPacket(
                version = version,
                domainName = domainName,
                revisionNumber = revisionNumber,
                passwordHash = password,
                vlans = map
            )
        )
    }

    /**
     * Processes an incoming [VtpPacket] arriving on an active trunk port.
     * Returns:
     * - `shouldForwardToOtherTrunks`: true if Transparent mode (same domain or null) or after sync.
     * - `updatedVlans`: true if local VLAN database was synchronized from a higher revision.
     */
    fun processIncoming(
        packet: VtpPacket,
        localVlans: MutableMap<VlanId, VlanConfig>
    ): Pair<Boolean, Boolean> {
        if (mode == VtpMode.OFF) return false to false
        if (packet.domainName.isEmpty()) return false to false

        if (mode == VtpMode.TRANSPARENT) {
            // Transparent mode does NOT modify local VLAN DB, but forwards VTP packets in v2/v3 (or matching domain in v1)
            val forward = version >= 2 || domainName.isEmpty() || domainName == packet.domainName
            return forward to false
        }

        // Auto-learn domain if unset (standard Cisco VTP null-domain behavior)
        if (domainName.isEmpty()) {
            domainName = packet.domainName
        } else if (domainName != packet.domainName) {
            return false to false
        }

        if (password != packet.passwordHash) {
            return false to false
        }

        if (packet.revisionNumber <= revisionNumber) {
            return false to false
        }

        // Synchronize VLAN database from higher revision advertisement
        revisionNumber = packet.revisionNumber
        val defaultVlan = localVlans[VlanId.DEFAULT] ?: VlanConfig(VlanId.DEFAULT, "default", true)
        localVlans.clear()
        localVlans[VlanId.DEFAULT] = defaultVlan
        for ((vid, vname) in packet.vlans) {
            if (vid in 1..4094) {
                localVlans[VlanId(vid)] = VlanConfig(VlanId(vid), vname, active = true)
            }
        }
        return true to true
    }

    fun formatShowVtpStatus(vlanCount: Int): String = buildString {
        appendLine("VTP Version capable             : 1 to 3")
        appendLine("VTP version running             : $version")
        appendLine("VTP Domain Name                 : $domainName")
        appendLine("VTP Pruning Mode                : Disabled")
        appendLine("VTP Traps Generation            : Disabled")
        appendLine("Configuration Revision          : $revisionNumber")
        appendLine("Maximum VLANs supported locally : 1005")
        appendLine("Number of existing VLANs        : $vlanCount")
        appendLine("VTP Operating Mode              : ${mode.displayName}")
    }
}
