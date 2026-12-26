package com.mobiletracer.engine.device

import com.mobiletracer.engine.l2.MacAddressTable
import com.mobiletracer.engine.l2.MacLearnOutcome
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.DeviceType
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.model.VlanId
import com.mobiletracer.engine.packet.EthernetFrame
import com.mobiletracer.engine.packet.OsiLayer
import com.mobiletracer.engine.physical.AdminState
import com.mobiletracer.engine.physical.LinkSpeed
import com.mobiletracer.engine.physical.MediaRole
import com.mobiletracer.engine.physical.NetworkInterface
import com.mobiletracer.engine.sim.EventHandle
import com.mobiletracer.engine.sim.PacketTraceAction
import com.mobiletracer.engine.sim.SimulationEngine

/**
 * Cisco Catalyst 2960-24TT-style Layer 2 Ethernet Switch.
 *
 * Implements genuine IEEE 802.1D transparent bridging:
 * 1. Ingress MAC address learning into per-VLAN [MacAddressTable].
 * 2. Dynamic aging eviction scheduled on the [SimulationEngine].
 * 3. Broadcast/Multicast and Unknown Unicast flooding (excluding ingress port).
 * 4. Known Unicast selective forwarding strictly out the learned egress port.
 * 5. Same-port filtering when destination MAC resides on the ingress port.
 */
class SwitchDevice(
    id: DeviceId,
    hostname: String = id.value,
    fastEthernetPorts: Int = 24,
    gigabitEthernetPorts: Int = 2,
    macGenerator: MacAddressGenerator = MacAddressGenerator(oui = 0x000C_29L),
    agingTimeMs: Long = MacAddressTable.DEFAULT_AGING_TIME_MS,
    canvasX: Float = 0f,
    canvasY: Float = 0f
) : CiscoIosDevice(
    id = id,
    hostname = hostname,
    deviceType = DeviceType.SWITCH_L2,
    defaultHostname = "Switch",
    defaultInterfaceAdminState = AdminState.UP,
    iosVersion = "15.0(2)SE4",
    canvasX = canvasX,
    canvasY = canvasY
) {
    val macTable: MacAddressTable = MacAddressTable(agingTimeMs = agingTimeMs)

    private var agingTimerHandle: EventHandle? = null

    init {
        for (port in 1..fastEthernetPorts) {
            registerInterface(
                NetworkInterface(
                    deviceId = id,
                    name = InterfaceName.fastEthernet(0, port),
                    macAddress = macGenerator.next(),
                    maxSpeed = LinkSpeed.MBPS_100,
                    mediaRole = MediaRole.MDIX,
                    initialAdminState = AdminState.UP,
                    autoMdixEnabled = true
                )
            )
        }
        for (port in 1..gigabitEthernetPorts) {
            registerInterface(
                NetworkInterface(
                    deviceId = id,
                    name = InterfaceName.gigabitEthernet(0, port),
                    macAddress = macGenerator.next(),
                    maxSpeed = LinkSpeed.MBPS_1000,
                    mediaRole = MediaRole.MDIX,
                    initialAdminState = AdminState.UP,
                    autoMdixEnabled = true
                )
            )
        }
    }

    fun setMacAgingTimeMs(newAgingTimeMs: Long) {
        macTable.agingTimeMs = newAgingTimeMs
        engine?.let { rescheduleAgingTimer(it) }
    }

    override fun receiveFrame(
        ingressInterface: InterfaceName,
        frame: EthernetFrame,
        engine: SimulationEngine
    ) {
        val ingress = _interfaces[ingressInterface] ?: return
        if (!poweredOn || !ingress.isUpUp) {
            ingress.counters.rxDrops++
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingressInterface,
                linkId = ingress.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_1_PHYSICAL,
                summary = "Dropped on ${ingressInterface.shortName}: device off or interface down",
                frame = frame
            )
            return
        }

        if (!frame.fcsValid) {
            ingress.counters.crcErrors++
            ingress.counters.rxDrops++
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingressInterface,
                linkId = ingress.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_2_DATA_LINK,
                summary = "Dropped on ${ingressInterface.shortName}: invalid Ethernet FCS/CRC",
                frame = frame
            )
            return
        }

        ingress.counters.rxFrames++
        ingress.counters.rxBytes += frame.wireSizeBytes

        val vlanId: VlanId = frame.dot1qTag?.vlanId ?: ingress.accessVlan

        // Step 1: Evict any entries already past aging time before lookup/learning
        macTable.evictAgedEntries(engine.currentTimeMs)

        // Step 2: Learn source MAC on ingress interface
        val learnOutcome = macTable.learn(
            vlanId = vlanId,
            macAddress = frame.srcMac,
            port = ingressInterface,
            nowMs = engine.currentTimeMs
        )
        if (learnOutcome == MacLearnOutcome.LEARNED_NEW ||
            learnOutcome == MacLearnOutcome.MOVED_PORT ||
            learnOutcome == MacLearnOutcome.REFRESHED
        ) {
            rescheduleAgingTimer(engine)
        }

        engine.recordTrace(
            deviceId = id,
            interfaceName = ingressInterface,
            linkId = ingress.connectedLinkId,
            action = PacketTraceAction.RECEIVED,
            layer = OsiLayer.LAYER_2_DATA_LINK,
            summary = "Received on ${ingressInterface.shortName} (VLAN ${vlanId.value}, learn=$learnOutcome)",
            frame = frame
        )

        // Step 3: Forwarding decision based on Destination MAC
        if (frame.dstMac.isBroadcast || frame.dstMac.isMulticast) {
            floodFrame(
                ingressInterface = ingressInterface,
                vlanId = vlanId,
                frame = frame,
                engine = engine,
                reason = if (frame.dstMac.isBroadcast) "Broadcast flood" else "Multicast flood"
            )
            return
        }

        val entry = macTable.lookup(vlanId, frame.dstMac)
        if (entry == null) {
            floodFrame(
                ingressInterface = ingressInterface,
                vlanId = vlanId,
                frame = frame,
                engine = engine,
                reason = "Unknown unicast flood (${frame.dstMac.toCiscoString()})"
            )
            return
        }

        // Same-segment filtering: destination MAC is learned on the same port it arrived on
        if (entry.port == ingressInterface) {
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingressInterface,
                linkId = ingress.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_2_DATA_LINK,
                summary = "Filtered frame: dst MAC ${frame.dstMac.toCiscoString()} resides on ingress port ${ingressInterface.shortName}",
                frame = frame
            )
            return
        }

        val egress = _interfaces[entry.port]
        if (egress == null || !egress.isUpUp || egress.accessVlan != vlanId) {
            engine.recordTrace(
                deviceId = id,
                interfaceName = entry.port,
                linkId = egress?.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_2_DATA_LINK,
                summary = "Dropped unicast forward: egress ${entry.port.shortName} down or VLAN mismatch",
                frame = frame
            )
            return
        }

        engine.recordTrace(
            deviceId = id,
            interfaceName = entry.port,
            linkId = egress.connectedLinkId,
            action = PacketTraceAction.FORWARDED,
            layer = OsiLayer.LAYER_2_DATA_LINK,
            summary = "Forwarded unicast ${frame.dstMac.toCiscoString()} out ${entry.port.shortName}",
            frame = frame
        )
        transmitFrame(
            egressInterface = entry.port,
            frame = frame,
            traceSummary = "Switch forward out ${entry.port.shortName}"
        )
    }

    private fun floodFrame(
        ingressInterface: InterfaceName,
        vlanId: VlanId,
        frame: EthernetFrame,
        engine: SimulationEngine,
        reason: String
    ) {
        val eligiblePorts = _interfaces.values.filter { candidate ->
            candidate.name != ingressInterface &&
                candidate.isUpUp &&
                candidate.accessVlan == vlanId
        }
        for (egress in eligiblePorts) {
            engine.recordTrace(
                deviceId = id,
                interfaceName = egress.name,
                linkId = egress.connectedLinkId,
                action = PacketTraceAction.FLOODED,
                layer = OsiLayer.LAYER_2_DATA_LINK,
                summary = "$reason out ${egress.name.shortName}",
                frame = frame
            )
            transmitFrame(
                egressInterface = egress.name,
                frame = frame,
                traceSummary = "$reason out ${egress.name.shortName}"
            )
        }
    }

    private fun rescheduleAgingTimer(engine: SimulationEngine) {
        agingTimerHandle?.cancel()
        agingTimerHandle = null
        val nextExpiry = macTable.nextExpirationTimeMs() ?: return
        val delay = (nextExpiry - engine.currentTimeMs).coerceAtLeast(1L)
        agingTimerHandle = engine.scheduleTimer(
            deviceId = id,
            timerKey = "mac-aging",
            delayMs = delay
        ) {
            macTable.evictAgedEntries(engine.currentTimeMs)
            rescheduleAgingTimer(engine)
        }
    }

    override fun onInterfaceLinkStateChanged(interfaceName: InterfaceName, isNowUp: Boolean) {
        if (!isNowUp) {
            macTable.clearDynamicForInterface(interfaceName)
        }
    }

    override fun onPowerOff() {
        agingTimerHandle?.cancel()
        agingTimerHandle = null
        macTable.clearDynamic()
    }

    override fun appendDeviceSpecificGlobalConfig(builder: StringBuilder) {
        if (macTable.agingTimeMs != MacAddressTable.DEFAULT_AGING_TIME_MS) {
            builder.appendLine("mac address-table aging-time ${macTable.agingTimeMs / 1000L}")
        }
        val staticMacs = macTable.allEntries()
            .filter { it.type == com.mobiletracer.engine.l2.MacEntryType.STATIC }
        for (entry in staticMacs) {
            builder.appendLine(
                "mac address-table static ${entry.macAddress.toCiscoString()} vlan ${entry.vlanId.value} interface ${entry.port.canonical}"
            )
        }
    }

    override fun resetRunningStateToDefaults() {
        agingTimerHandle?.cancel()
        agingTimerHandle = null
        macTable.clearAll()
        macTable.agingTimeMs = MacAddressTable.DEFAULT_AGING_TIME_MS
        super.resetRunningStateToDefaults()
    }
}
