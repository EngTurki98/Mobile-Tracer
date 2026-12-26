package com.mobiletracer.engine.l3

import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddress
import com.mobiletracer.engine.packet.HsrpPayload
import com.mobiletracer.engine.packet.VrrpPacket
import com.mobiletracer.engine.physical.NetworkInterface
import kotlinx.serialization.Serializable

@Serializable
enum class HsrpState { INITIAL, SPEAK, STANDBY, ACTIVE }

@Serializable
enum class VrrpState { INIT, BACKUP, MASTER }

data class HsrpGroupConfig(
    val interfaceName: InterfaceName,
    val groupId: Int,
    var version: Int = 1,
    var virtualIp: Ipv4Address? = null,
    var configuredPriority: Int = 100,
    var preempt: Boolean = false,
    val trackedInterfaces: MutableMap<InterfaceName, Int> = linkedMapOf(),
    var state: HsrpState = HsrpState.ACTIVE,
    var activeRouterIp: Ipv4Address? = null,
    var standbyRouterIp: Ipv4Address? = null,
    var peerPriority: Int = -1,
    var peerIp: Ipv4Address? = null
) {
    /**
     * Exact Cisco HSRP Virtual MAC:
     * - HSRPv1: `0000.0c07.acXX`
     * - HSRPv2: `0000.0c9f.fXXX`
     */
    val virtualMac: MacAddress
        get() = if (version == 2) {
            MacAddress(0x0000_0C9F_F000L or (groupId.toLong() and 0xFFFL))
        } else {
            MacAddress(0x0000_0C07_AC00L or (groupId.toLong() and 0xFFL))
        }

    fun effectivePriority(interfaces: Map<InterfaceName, NetworkInterface>): Int {
        var eff = configuredPriority
        for ((tracked, dec) in trackedInterfaces) {
            if (interfaces[tracked]?.isUpUp != true) {
                eff -= dec
            }
        }
        return eff.coerceAtLeast(0)
    }
}

data class VrrpGroupConfig(
    val interfaceName: InterfaceName,
    val groupId: Int,
    var virtualIp: Ipv4Address? = null,
    var configuredPriority: Int = 100,
    var preempt: Boolean = true,
    var state: VrrpState = VrrpState.MASTER,
    var masterIp: Ipv4Address? = null,
    var peerPriority: Int = -1,
    var peerIp: Ipv4Address? = null
) {
    /**
     * Exact RFC 5798 VRRP Virtual MAC: `0000.5e00.01XX`.
     */
    val virtualMac: MacAddress
        get() = MacAddress(0x0000_5E00_0100L or (groupId.toLong() and 0xFFL))
}

/**
 * Genuine First-Hop Redundancy Protocol engine supporting HSRP v1/v2 (with preemption and
 * interface tracking priority decrement) and VRRP.
 */
class FhrpEngine(
    private val sendHsrpHello: (InterfaceName, Ipv4Address, HsrpPayload) -> Unit,
    private val sendVrrpAdv: (InterfaceName, Ipv4Address, VrrpPacket) -> Unit,
    private val onBecameActive: (InterfaceName, Ipv4Address, MacAddress) -> Unit = { _, _, _ -> }
) {
    val hsrpGroups: MutableMap<Pair<InterfaceName, Int>, HsrpGroupConfig> = linkedMapOf()
    val vrrpGroups: MutableMap<Pair<InterfaceName, Int>, VrrpGroupConfig> = linkedMapOf()

    fun getOrCreateHsrp(iface: InterfaceName, groupId: Int): HsrpGroupConfig =
        hsrpGroups.getOrPut(iface to groupId) { HsrpGroupConfig(iface, groupId) }

    fun getOrCreateVrrp(iface: InterfaceName, groupId: Int): VrrpGroupConfig =
        vrrpGroups.getOrPut(iface to groupId) { VrrpGroupConfig(iface, groupId) }

    fun activeVirtualIpMatch(iface: InterfaceName, targetIp: Ipv4Address): MacAddress? {
        hsrpGroups.values.firstOrNull {
            it.interfaceName == iface && it.state == HsrpState.ACTIVE && it.virtualIp == targetIp
        }?.let { return it.virtualMac }

        vrrpGroups.values.firstOrNull {
            it.interfaceName == iface && it.state == VrrpState.MASTER && it.virtualIp == targetIp
        }?.let { return it.virtualMac }

        return null
    }

    fun isActiveVirtualMac(iface: InterfaceName, dstMac: MacAddress): Boolean {
        if (hsrpGroups.values.any { it.interfaceName == iface && it.state == HsrpState.ACTIVE && it.virtualMac == dstMac }) {
            return true
        }
        if (vrrpGroups.values.any { it.interfaceName == iface && it.state == VrrpState.MASTER && it.virtualMac == dstMac }) {
            return true
        }
        return false
    }

    fun broadcastAllHellos(interfaces: Map<InterfaceName, NetworkInterface>) {
        for (grp in hsrpGroups.values) {
            val iface = interfaces[grp.interfaceName] ?: continue
            val localIp = iface.ipAddress?.address ?: continue
            val vip = grp.virtualIp ?: continue
            if (!iface.isUpUp) continue
            evaluateHsrpElection(grp, localIp, interfaces)
            val mcast = if (grp.version == 2) HSRPV2_MCAST else HSRPV1_MCAST
            sendHsrpHello(
                grp.interfaceName,
                mcast,
                HsrpPayload(
                    version = grp.version,
                    groupId = grp.groupId,
                    priority = grp.effectivePriority(interfaces),
                    state = grp.state.name,
                    virtualIp = vip,
                    senderIp = localIp,
                    preempt = grp.preempt
                )
            )
        }
        for (grp in vrrpGroups.values) {
            val iface = interfaces[grp.interfaceName] ?: continue
            val localIp = iface.ipAddress?.address ?: continue
            val vip = grp.virtualIp ?: continue
            if (!iface.isUpUp) continue
            evaluateVrrpElection(grp, localIp)
            sendVrrpAdv(
                grp.interfaceName,
                VRRP_MCAST,
                VrrpPacket(
                    groupId = grp.groupId,
                    priority = grp.configuredPriority,
                    virtualIp = vip,
                    senderIp = localIp
                )
            )
        }
    }

    fun handleIncomingHsrp(
        iface: NetworkInterface,
        payload: HsrpPayload,
        allInterfaces: Map<InterfaceName, NetworkInterface>
    ) {
        val localIp = iface.ipAddress?.address ?: return
        if (payload.senderIp == localIp) return
        val grp = hsrpGroups[iface.name to payload.groupId] ?: return
        val prevState = grp.state
        val prevPeerPrio = grp.peerPriority

        grp.peerPriority = payload.priority
        grp.peerIp = payload.senderIp
        evaluateHsrpElection(grp, localIp, allInterfaces)

        if (grp.state != prevState || prevPeerPrio != payload.priority) {
            val vip = grp.virtualIp ?: return
            if (grp.state == HsrpState.ACTIVE && prevState != HsrpState.ACTIVE) {
                onBecameActive(iface.name, vip, grp.virtualMac)
            }
            val mcast = if (grp.version == 2) HSRPV2_MCAST else HSRPV1_MCAST
            sendHsrpHello(
                iface.name,
                mcast,
                HsrpPayload(
                    version = grp.version,
                    groupId = grp.groupId,
                    priority = grp.effectivePriority(allInterfaces),
                    state = grp.state.name,
                    virtualIp = vip,
                    senderIp = localIp,
                    preempt = grp.preempt
                )
            )
        }
    }

    fun handleIncomingVrrp(iface: NetworkInterface, packet: VrrpPacket) {
        val localIp = iface.ipAddress?.address ?: return
        if (packet.senderIp == localIp) return
        val grp = vrrpGroups[iface.name to packet.groupId] ?: return
        val prevState = grp.state
        grp.peerPriority = packet.priority
        grp.peerIp = packet.senderIp
        evaluateVrrpElection(grp, localIp)
        if (grp.state != prevState) {
            val vip = grp.virtualIp ?: return
            if (grp.state == VrrpState.MASTER && prevState != VrrpState.MASTER) {
                onBecameActive(iface.name, vip, grp.virtualMac)
            }
            sendVrrpAdv(
                iface.name,
                VRRP_MCAST,
                VrrpPacket(grp.groupId, grp.configuredPriority, vip, localIp)
            )
        }
    }

    fun onTrackedInterfaceStateChanged(allInterfaces: Map<InterfaceName, NetworkInterface>) {
        broadcastAllHellos(allInterfaces)
    }

    private fun evaluateHsrpElection(
        grp: HsrpGroupConfig,
        localIp: Ipv4Address,
        interfaces: Map<InterfaceName, NetworkInterface>
    ) {
        val localPrio = grp.effectivePriority(interfaces)
        val peerIp = grp.peerIp
        if (peerIp == null || grp.peerPriority < 0) {
            grp.state = HsrpState.ACTIVE
            grp.activeRouterIp = localIp
            grp.standbyRouterIp = null
            return
        }
        val localWins = when {
            localPrio > grp.peerPriority -> true
            localPrio < grp.peerPriority -> false
            else -> localIp > peerIp
        }
        if (localWins) {
            if (grp.state == HsrpState.ACTIVE || grp.preempt) {
                grp.state = HsrpState.ACTIVE
                grp.activeRouterIp = localIp
                grp.standbyRouterIp = peerIp
            }
        } else {
            grp.state = HsrpState.STANDBY
            grp.activeRouterIp = peerIp
            grp.standbyRouterIp = localIp
        }
    }

    private fun evaluateVrrpElection(grp: VrrpGroupConfig, localIp: Ipv4Address) {
        val peerIp = grp.peerIp
        if (peerIp == null || grp.peerPriority < 0) {
            grp.state = VrrpState.MASTER
            grp.masterIp = localIp
            return
        }
        val localWins = grp.configuredPriority > grp.peerPriority ||
            (grp.configuredPriority == grp.peerPriority && localIp > peerIp)
        if (localWins && (grp.state == VrrpState.MASTER || grp.preempt)) {
            grp.state = VrrpState.MASTER
            grp.masterIp = localIp
        } else if (!localWins) {
            grp.state = VrrpState.BACKUP
            grp.masterIp = peerIp
        }
    }

    fun formatShowStandbyBrief(interfaces: Map<InterfaceName, NetworkInterface>): String = buildString {
        appendLine("Interface   Grp  Pri P State   Active          Standby         Virtual IP")
        for (g in hsrpGroups.values.sortedBy { it.groupId }) {
            val eff = g.effectivePriority(interfaces)
            val pFlag = if (g.preempt) "P" else " "
            val act = if (g.state == HsrpState.ACTIVE) "local" else (g.activeRouterIp?.toDottedDecimal() ?: "unknown")
            val stb = if (g.state == HsrpState.STANDBY) "local" else (g.standbyRouterIp?.toDottedDecimal() ?: "unknown")
            appendLine(
                "${g.interfaceName.shortName.padEnd(11)} ${g.groupId.toString().padEnd(4)} ${eff.toString().padEnd(3)} $pFlag ${g.state.name.padEnd(7)} ${act.padEnd(15)} ${stb.padEnd(15)} ${g.virtualIp ?: "0.0.0.0"}"
            )
        }
    }.trimEnd()

    fun formatShowVrrpBrief(): String = buildString {
        appendLine("Interface          Grp Pri Time  Own Pre State   Master addr     Group addr")
        for (g in vrrpGroups.values.sortedBy { it.groupId }) {
            val pre = if (g.preempt) "Y" else "N"
            appendLine(
                "${g.interfaceName.shortName.padEnd(18)} ${g.groupId.toString().padEnd(3)} ${g.configuredPriority.toString().padEnd(3)} 3609   -   $pre   ${g.state.name.padEnd(7)} ${(g.masterIp?.toDottedDecimal() ?: "local").padEnd(15)} ${g.virtualIp ?: "0.0.0.0"}"
            )
        }
    }.trimEnd()

    fun clear() {
        hsrpGroups.clear()
        vrrpGroups.clear()
    }

    companion object {
        val HSRPV1_MCAST: Ipv4Address = Ipv4Address.parse("224.0.0.2")
        val HSRPV2_MCAST: Ipv4Address = Ipv4Address.parse("224.0.0.102")
        val VRRP_MCAST: Ipv4Address = Ipv4Address.parse("224.0.0.18")
    }
}
