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
    var peerIp: Ipv4Address? = null,
    var peerLastSeenMs: Long = -1L,
    val holdTimeMs: Long = 10_000L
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
    var peerIp: Ipv4Address? = null,
    var peerLastSeenMs: Long = -1L,
    val masterDownMs: Long = 3_600L
) {
    /**
     * Exact RFC 5798 VRRP Virtual MAC: `0000.5e00.01XX`.
     */
    val virtualMac: MacAddress
        get() = MacAddress(0x0000_5E00_0100L or (groupId.toLong() and 0xFFL))
}

/**
 * Genuine First-Hop Redundancy Protocol engine supporting HSRP v1/v2 (with preemption,
 * interface tracking priority decrement, and 10s holdtime failover) and VRRP (3.6s master-down failover).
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

    fun broadcastAllHellos(interfaces: Map<InterfaceName, NetworkInterface>, nowMs: Long = 0L) {
        for (grp in hsrpGroups.values) {
            val iface = interfaces[grp.interfaceName] ?: continue
            val localIp = iface.ipAddress?.address ?: continue
            val vip = grp.virtualIp ?: continue
            if (!iface.isUpUp) {
                grp.state = HsrpState.INITIAL
                continue
            }
            val prevState = grp.state
            if (grp.peerIp != null && grp.peerLastSeenMs >= 0L && nowMs > grp.peerLastSeenMs &&
                (nowMs - grp.peerLastSeenMs) >= grp.holdTimeMs
            ) {
                // RFC 2281 Holdtime expired -> dead peer purged, standby promotes to ACTIVE!
                grp.peerIp = null
                grp.peerPriority = -1
                grp.peerLastSeenMs = -1L
                grp.standbyRouterIp = null
            }
            evaluateHsrpElection(grp, localIp, interfaces)
            if (grp.state == HsrpState.ACTIVE && prevState != HsrpState.ACTIVE) {
                onBecameActive(grp.interfaceName, vip, grp.virtualMac)
            }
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
            if (!iface.isUpUp) {
                grp.state = VrrpState.INIT
                continue
            }
            val prevState = grp.state
            if (grp.peerIp != null && grp.peerLastSeenMs >= 0L && nowMs > grp.peerLastSeenMs &&
                (nowMs - grp.peerLastSeenMs) >= grp.masterDownMs
            ) {
                grp.peerIp = null
                grp.peerPriority = -1
                grp.peerLastSeenMs = -1L
            }
            evaluateVrrpElection(grp, localIp)
            if (grp.state == VrrpState.MASTER && prevState != VrrpState.MASTER) {
                onBecameActive(grp.interfaceName, vip, grp.virtualMac)
            }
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
        allInterfaces: Map<InterfaceName, NetworkInterface>,
        nowMs: Long = 0L
    ) {
        val localIp = iface.ipAddress?.address ?: return
        if (payload.senderIp == localIp) return
        val grp = hsrpGroups[iface.name to payload.groupId] ?: return
        val prevState = grp.state
        val prevPeerPrio = grp.peerPriority

        if (payload.state.equals("RESIGN", ignoreCase = true) || payload.priority == 0) {
            // RFC 2281 Section 5.3.2: Active router resigned -> purge peer and immediately take over!
            grp.peerPriority = -1
            grp.peerIp = null
            grp.peerLastSeenMs = -1L
            grp.standbyRouterIp = null
        } else {
            grp.peerPriority = payload.priority
            grp.peerIp = payload.senderIp
            grp.peerLastSeenMs = nowMs
        }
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

    fun handleIncomingVrrp(iface: NetworkInterface, packet: VrrpPacket, nowMs: Long = 0L) {
        val localIp = iface.ipAddress?.address ?: return
        if (packet.senderIp == localIp) return
        val grp = vrrpGroups[iface.name to packet.groupId] ?: return
        val prevState = grp.state
        if (packet.priority == 0) {
            // RFC 5798 Section 6.4.2: Master priority-0 advertisement -> Backup immediately takes over!
            grp.peerPriority = -1
            grp.peerIp = null
            grp.peerLastSeenMs = -1L
        } else {
            grp.peerPriority = packet.priority
            grp.peerIp = packet.senderIp
            grp.peerLastSeenMs = nowMs
        }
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

    /**
     * Transmits RFC 2281 HSRP Resign and RFC 5798 VRRP Priority-0 advertisements right before
     * an active/master interface is administratively shut down.
     */
    fun sendResignForInterface(ifaceName: InterfaceName, allInterfaces: Map<InterfaceName, NetworkInterface>): Boolean {
        val iface = allInterfaces[ifaceName] ?: return false
        val localIp = iface.ipAddress?.address ?: return false
        if (!iface.isUpUp) return false
        var sent = false
        for (grp in hsrpGroups.values.filter { it.interfaceName == ifaceName && it.state == HsrpState.ACTIVE }) {
            val vip = grp.virtualIp ?: continue
            val mcast = if (grp.version == 2) HSRPV2_MCAST else HSRPV1_MCAST
            sendHsrpHello(
                ifaceName,
                mcast,
                HsrpPayload(
                    version = grp.version,
                    groupId = grp.groupId,
                    priority = 0,
                    state = "RESIGN",
                    virtualIp = vip,
                    senderIp = localIp,
                    preempt = grp.preempt
                )
            )
            sent = true
        }
        for (grp in vrrpGroups.values.filter { it.interfaceName == ifaceName && it.state == VrrpState.MASTER }) {
            val vip = grp.virtualIp ?: continue
            sendVrrpAdv(
                ifaceName,
                VRRP_MCAST,
                VrrpPacket(grp.groupId, priority = 0, virtualIp = vip, senderIp = localIp)
            )
            sent = true
        }
        return sent
    }

    fun onInterfaceDown(ifaceName: InterfaceName, allInterfaces: Map<InterfaceName, NetworkInterface>, nowMs: Long = 0L) {
        for (grp in hsrpGroups.values.filter { it.interfaceName == ifaceName }) {
            grp.state = HsrpState.INITIAL
            grp.peerIp = null
            grp.peerPriority = -1
            grp.peerLastSeenMs = -1L
            grp.activeRouterIp = null
            grp.standbyRouterIp = null
        }
        for (grp in vrrpGroups.values.filter { it.interfaceName == ifaceName }) {
            grp.state = VrrpState.INIT
            grp.peerIp = null
            grp.peerPriority = -1
            grp.peerLastSeenMs = -1L
            grp.masterIp = null
        }
        broadcastAllHellos(allInterfaces, nowMs)
    }

    fun onTrackedInterfaceStateChanged(allInterfaces: Map<InterfaceName, NetworkInterface>, nowMs: Long = 0L) {
        broadcastAllHellos(allInterfaces, nowMs)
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
