package com.mobiletracer.engine.l2

import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.InterfaceType
import com.mobiletracer.engine.model.MacAddress
import com.mobiletracer.engine.packet.EthernetFrame
import com.mobiletracer.engine.packet.LacpPacket
import com.mobiletracer.engine.packet.PagpPacket
import kotlinx.serialization.Serializable

@Serializable
enum class ChannelProtocol(val displayName: String) {
    LACP("LACP"),
    PAGP("PAgP"),
    STATIC("NONE")
}

@Serializable
enum class ChannelMode(val cliKeyword: String, val protocol: ChannelProtocol) {
    ACTIVE("active", ChannelProtocol.LACP),
    PASSIVE("passive", ChannelProtocol.LACP),
    DESIRABLE("desirable", ChannelProtocol.PAGP),
    AUTO("auto", ChannelProtocol.PAGP),
    ON("on", ChannelProtocol.STATIC)
}

data class EtherChannelGroup(
    val groupId: Int,
    val protocol: ChannelProtocol,
    val memberModes: MutableMap<InterfaceName, ChannelMode> = linkedMapOf(),
    val bundledMembers: MutableSet<InterfaceName> = linkedSetOf()
) {
    val portChannelName: InterfaceName get() = InterfaceName(InterfaceType.PORT_CHANNEL, groupId.toString())
    val isUp: Boolean get() = bundledMembers.isNotEmpty()
}

/**
 * Genuine LACP (802.3ad), PAgP, and Static (`on`) EtherChannel manager.
 *
 * Exchanges real [LacpPacket] / [PagpPacket] frames to negotiate port bundling,
 * maps bundled member ports onto their single logical `Port-channel<N>` interface,
 * and distributes egress traffic across active bundled members using src/dst MAC XOR hashing.
 */
class EtherChannelEngine(
    private val baseMac: MacAddress,
    private val sendControlFrame: (InterfaceName, EthernetFrame) -> Unit
) {
    val groups: MutableMap<Int, EtherChannelGroup> = linkedMapOf()
    private val portToGroup: MutableMap<InterfaceName, Int> = linkedMapOf()

    fun assignMember(port: InterfaceName, groupId: Int, mode: ChannelMode): String? {
        require(groupId in 1..48) { "Channel-group ID must be 1..48" }
        val existingGroup = groups[groupId]
        if (existingGroup != null && existingGroup.protocol != mode.protocol) {
            return "% Command rejected: Port-channel$groupId already uses ${existingGroup.protocol.displayName}, cannot mix with ${mode.protocol.displayName}"
        }
        removeMember(port)
        val group = groups.getOrPut(groupId) { EtherChannelGroup(groupId, mode.protocol) }
        group.memberModes[port] = mode
        portToGroup[port] = groupId
        if (mode == ChannelMode.ON) {
            group.bundledMembers.add(port)
        }
        return null
    }

    fun removeMember(port: InterfaceName) {
        val oldId = portToGroup.remove(port) ?: return
        val group = groups[oldId] ?: return
        group.memberModes.remove(port)
        group.bundledMembers.remove(port)
        if (group.memberModes.isEmpty()) {
            groups.remove(oldId)
        }
    }

    fun groupForPort(port: InterfaceName): EtherChannelGroup? =
        portToGroup[port]?.let { groups[it] }

    /**
     * Returns `Port-channel<N>` if [port] is actively bundled, otherwise returns [port] unchanged.
     */
    fun logicalInterfaceFor(port: InterfaceName): InterfaceName {
        val grp = groupForPort(port) ?: return port
        return if (port in grp.bundledMembers) grp.portChannelName else port
    }

    /**
     * Returns true if [port] is configured in an EtherChannel group that has NOT yet negotiated a bundle
     * (so LACP passive/passive or PAgP auto/auto does not pass bundled data).
     */
    fun isUnbundledChannelMember(port: InterfaceName): Boolean {
        val grp = groupForPort(port) ?: return false
        return port !in grp.bundledMembers
    }

    /**
     * Selects a single active physical egress port for [logicalPort] using Cisco default src-dst-mac XOR hash.
     */
    fun resolveEgressPhysicalPort(
        logicalPort: InterfaceName,
        srcMac: MacAddress,
        dstMac: MacAddress
    ): InterfaceName? {
        if (logicalPort.type != InterfaceType.PORT_CHANNEL) return logicalPort
        val groupId = logicalPort.slotPort.toIntOrNull() ?: return null
        val group = groups[groupId] ?: return null
        val active = group.bundledMembers.sorted()
        if (active.isEmpty()) return null
        val hash = ((srcMac.rawValue xor dstMac.rawValue) and 0xFFFF_FFFFL).toInt()
        val index = Math.floorMod(hash, active.size)
        return active[index]
    }

    fun onMemberLinkChanged(port: InterfaceName, isUp: Boolean) {
        val grp = groupForPort(port) ?: return
        val mode = grp.memberModes[port] ?: return
        if (!isUp) {
            grp.bundledMembers.remove(port)
            return
        }
        when (mode) {
            ChannelMode.ON -> grp.bundledMembers.add(port)
            ChannelMode.ACTIVE, ChannelMode.PASSIVE -> sendLacp(port, grp.groupId, active = mode == ChannelMode.ACTIVE)
            ChannelMode.DESIRABLE, ChannelMode.AUTO -> sendPagp(port, grp.groupId, desirable = mode == ChannelMode.DESIRABLE)
        }
    }

    fun sendNegotiationForAllActiveMembers(isPortUp: (InterfaceName) -> Boolean) {
        for (grp in groups.values) {
            for ((port, mode) in grp.memberModes) {
                if (!isPortUp(port)) {
                    grp.bundledMembers.remove(port)
                    continue
                }
                when (mode) {
                    ChannelMode.ON -> grp.bundledMembers.add(port)
                    ChannelMode.ACTIVE -> sendLacp(port, grp.groupId, active = true)
                    ChannelMode.DESIRABLE -> sendPagp(port, grp.groupId, desirable = true)
                    ChannelMode.PASSIVE, ChannelMode.AUTO -> Unit // Passive/Auto only reply to Active/Desirable
                }
            }
        }
    }

    fun handleIncomingLacp(ingressPort: InterfaceName, lacp: LacpPacket): Boolean {
        val grp = groupForPort(ingressPort) ?: return false
        val localMode = grp.memberModes[ingressPort] ?: return false
        if (localMode.protocol != ChannelProtocol.LACP) return false

        val localActive = localMode == ChannelMode.ACTIVE
        // LACP requires at least one side to be ACTIVE
        if (!localActive && !lacp.activeMode) return false

        val newlyBundled = grp.bundledMembers.add(ingressPort)
        // Reply with our LACPDU so peer also brings its side into bundled (P) state
        if (newlyBundled || !localActive) {
            sendLacp(ingressPort, grp.groupId, active = localActive)
        }
        return newlyBundled
    }

    fun handleIncomingPagp(ingressPort: InterfaceName, pagp: PagpPacket): Boolean {
        val grp = groupForPort(ingressPort) ?: return false
        val localMode = grp.memberModes[ingressPort] ?: return false
        if (localMode.protocol != ChannelProtocol.PAGP) return false

        val localDesirable = localMode == ChannelMode.DESIRABLE
        // PAgP requires at least one side to be DESIRABLE
        if (!localDesirable && !pagp.desirableMode) return false

        val newlyBundled = grp.bundledMembers.add(ingressPort)
        if (newlyBundled || !localDesirable) {
            sendPagp(ingressPort, grp.groupId, desirable = localDesirable)
        }
        return newlyBundled
    }

    private fun sendLacp(port: InterfaceName, groupId: Int, active: Boolean) {
        val frame = EthernetFrame(
            srcMac = baseMac,
            dstMac = MacAddress.LACP_MULTICAST,
            payload = LacpPacket(
                systemPriority = 32768,
                systemMac = baseMac,
                actorKey = groupId,
                actorPortNumber = port.slotPort.substringAfterLast('/').toIntOrNull() ?: 1,
                activeMode = active
            )
        )
        sendControlFrame(port, frame)
    }

    private fun sendPagp(port: InterfaceName, groupId: Int, desirable: Boolean) {
        val frame = EthernetFrame(
            srcMac = baseMac,
            dstMac = MacAddress.CISCO_CONTROL_MULTICAST,
            payload = PagpPacket(
                deviceMac = baseMac,
                groupKey = groupId,
                desirableMode = desirable
            )
        )
        sendControlFrame(port, frame)
    }

    fun reset() {
        groups.clear()
        portToGroup.clear()
    }

    fun formatShowEtherChannelSummary(): String = buildString {
        appendLine("Flags:  D - down        P - in port-channel")
        appendLine("        I - stand-alone s - suspended")
        appendLine("        R - Layer3      S - Layer2")
        appendLine("        U - in use")
        appendLine()
        appendLine("Group  Port-channel  Protocol    Ports")
        appendLine("------+-------------+-----------+-----------------------------------------------")
        for (grp in groups.values.sortedBy { it.groupId }) {
            val statusFlag = if (grp.isUp) "SU" else "SD"
            val poLabel = "Po${grp.groupId}($statusFlag)".padEnd(13)
            val protoLabel = grp.protocol.displayName.padEnd(11)
            val membersStr = grp.memberModes.keys.sorted().joinToString(" ") { m ->
                val flag = if (m in grp.bundledMembers) "P" else "I"
                "${m.shortName}($flag)"
            }
            appendLine("${grp.groupId.toString().padEnd(6)} $poLabel $protoLabel $membersStr")
        }
    }.trimEnd()
}
