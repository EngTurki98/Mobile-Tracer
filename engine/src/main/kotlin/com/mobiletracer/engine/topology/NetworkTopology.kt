package com.mobiletracer.engine.topology

import com.mobiletracer.engine.device.NetworkDevice
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.LinkId
import com.mobiletracer.engine.packet.EthernetFrame
import com.mobiletracer.engine.packet.OsiLayer
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.physical.LineStatus
import com.mobiletracer.engine.physical.NetworkInterface
import com.mobiletracer.engine.physical.ProtocolStatus
import com.mobiletracer.engine.physical.VirtualLink
import com.mobiletracer.engine.sim.PacketTraceAction
import com.mobiletracer.engine.sim.SimEvent
import com.mobiletracer.engine.sim.SimulationEngine
import java.util.concurrent.atomic.AtomicInteger

/**
 * Authoritative graph of simulated [NetworkDevice]s and [VirtualLink]s.
 *
 * Manages physical cabling, automatic IEEE 802.3 Layer 1 link state negotiation,
 * and scheduling wire propagation onto the attached [SimulationEngine].
 */
class NetworkTopology {
    private val _devices = LinkedHashMap<DeviceId, NetworkDevice>()
    private val _links = LinkedHashMap<LinkId, VirtualLink>()
    private val linkIdCounter = AtomicInteger(1)

    internal var engine: SimulationEngine? = null
        private set

    val devices: Map<DeviceId, NetworkDevice> get() = _devices
    val links: Map<LinkId, VirtualLink> get() = _links

    internal fun attachEngine(simulationEngine: SimulationEngine) {
        engine = simulationEngine
    }

    fun addDevice(device: NetworkDevice): NetworkDevice {
        require(!_devices.containsKey(device.id)) {
            "Device with id '${device.id.value}' already exists in topology"
        }
        device.topology = this
        _devices[device.id] = device
        return device
    }

    fun removeDevice(deviceId: DeviceId): Boolean {
        val device = _devices.remove(deviceId) ?: return false
        val attachedLinks = _links.values
            .filter { it.endpointADeviceId == deviceId || it.endpointBDeviceId == deviceId }
            .map { it.id }
        attachedLinks.forEach { disconnect(it) }
        device.topology = null
        return true
    }

    fun getDevice(deviceId: DeviceId): NetworkDevice? = _devices[deviceId]

    /**
     * Connects two device interfaces with a [VirtualLink] and immediately executes Layer 1 negotiation.
     */
    fun connect(
        deviceAId: DeviceId,
        interfaceA: InterfaceName,
        deviceBId: DeviceId,
        interfaceB: InterfaceName,
        cableType: CableType = CableType.AUTO,
        propagationDelayMs: Long = 1L,
        customLinkId: LinkId? = null
    ): VirtualLink {
        val deviceA = requireNotNull(_devices[deviceAId]) { "Device '${deviceAId.value}' not in topology" }
        val deviceB = requireNotNull(_devices[deviceBId]) { "Device '${deviceBId.value}' not in topology" }
        val ifaceA = requireNotNull(deviceA.getInterface(interfaceA)) {
            "Interface '${interfaceA.canonical}' not found on '${deviceAId.value}'"
        }
        val ifaceB = requireNotNull(deviceB.getInterface(interfaceB)) {
            "Interface '${interfaceB.canonical}' not found on '${deviceBId.value}'"
        }
        require(ifaceA.connectedLinkId == null) {
            "Interface ${deviceAId.value}:${interfaceA.shortName} is already connected to ${ifaceA.connectedLinkId}"
        }
        require(ifaceB.connectedLinkId == null) {
            "Interface ${deviceBId.value}:${interfaceB.shortName} is already connected to ${ifaceB.connectedLinkId}"
        }

        val linkId = customLinkId ?: LinkId("link-${linkIdCounter.getAndIncrement()}")
        require(!_links.containsKey(linkId)) { "Link with id '${linkId.value}' already exists" }

        val link = VirtualLink(
            id = linkId,
            endpointADeviceId = deviceAId,
            endpointAInterface = interfaceA,
            endpointBDeviceId = deviceBId,
            endpointBInterface = interfaceB,
            cableType = cableType,
            propagationDelayMs = propagationDelayMs
        )
        _links[linkId] = link
        ifaceA.connectedLinkId = linkId
        ifaceB.connectedLinkId = linkId

        negotiateLink(link)
        return link
    }

    fun disconnect(linkId: LinkId): Boolean {
        val link = _links.remove(linkId) ?: return false
        val deviceA = _devices[link.endpointADeviceId]
        val deviceB = _devices[link.endpointBDeviceId]
        val ifaceA = deviceA?.getInterface(link.endpointAInterface)
        val ifaceB = deviceB?.getInterface(link.endpointBInterface)

        link.isUp = false
        if (ifaceA != null) {
            val wasUp = ifaceA.isUpUp
            ifaceA.connectedLinkId = null
            ifaceA.lineStatus = LineStatus.DOWN
            ifaceA.protocolStatus = ProtocolStatus.DOWN
            if (wasUp) deviceA.onInterfaceLinkStateChanged(ifaceA.name, isNowUp = false)
        }
        if (ifaceB != null) {
            val wasUp = ifaceB.isUpUp
            ifaceB.connectedLinkId = null
            ifaceB.lineStatus = LineStatus.DOWN
            ifaceB.protocolStatus = ProtocolStatus.DOWN
            if (wasUp) deviceB.onInterfaceLinkStateChanged(ifaceB.name, isNowUp = false)
        }
        return true
    }

    internal fun renegotiateLinksForDevice(deviceId: DeviceId) {
        _links.values
            .filter { it.endpointADeviceId == deviceId || it.endpointBDeviceId == deviceId }
            .forEach { negotiateLink(it) }
    }

    internal fun renegotiateLinksForInterface(deviceId: DeviceId, interfaceName: InterfaceName) {
        val link = _links.values.firstOrNull { it.connects(deviceId, interfaceName) } ?: return
        negotiateLink(link)
    }

    private fun negotiateLink(link: VirtualLink) {
        val deviceA = _devices[link.endpointADeviceId] ?: return
        val deviceB = _devices[link.endpointBDeviceId] ?: return
        val ifaceA = deviceA.getInterface(link.endpointAInterface) ?: return
        val ifaceB = deviceB.getInterface(link.endpointBInterface) ?: return

        val wasUpA = ifaceA.lineStatus == LineStatus.UP && ifaceA.protocolStatus == ProtocolStatus.UP
        val wasUpB = ifaceB.lineStatus == LineStatus.UP && ifaceB.protocolStatus == ProtocolStatus.UP

        val result = VirtualLink.negotiate(
            poweredA = deviceA.poweredOn,
            ifaceA = ifaceA,
            poweredB = deviceB.poweredOn,
            ifaceB = ifaceB,
            cableType = link.cableType
        )

        link.isUp = result.isPhysicalUp
        link.lastFailureReason = result.failureReason

        if (result.isPhysicalUp) {
            link.negotiatedSpeed = result.negotiatedSpeed
            applyUpState(ifaceA, result.negotiatedSpeed, result.negotiatedDuplexA)
            applyUpState(ifaceB, result.negotiatedSpeed, result.negotiatedDuplexB)
        } else {
            applyDownState(ifaceA)
            applyDownState(ifaceB)
        }

        val nowUpA = ifaceA.isUpUp
        val nowUpB = ifaceB.isUpUp
        if (wasUpA != nowUpA) {
            deviceA.onInterfaceLinkStateChanged(ifaceA.name, isNowUp = nowUpA)
        }
        if (wasUpB != nowUpB) {
            deviceB.onInterfaceLinkStateChanged(ifaceB.name, isNowUp = nowUpB)
        }
    }

    private fun applyUpState(
        iface: NetworkInterface,
        speed: com.mobiletracer.engine.physical.LinkSpeed,
        duplex: com.mobiletracer.engine.physical.DuplexMode
    ) {
        iface.operationalSpeed = speed
        iface.operationalDuplex = duplex
        iface.lineStatus = LineStatus.UP
        iface.protocolStatus = ProtocolStatus.UP
    }

    private fun applyDownState(iface: NetworkInterface) {
        iface.lineStatus = LineStatus.DOWN
        iface.protocolStatus = ProtocolStatus.DOWN
    }

    internal fun transmitFrame(
        sourceDeviceId: DeviceId,
        sourceInterface: InterfaceName,
        frame: EthernetFrame,
        traceSummary: String
    ): Boolean {
        val sim = engine ?: return false
        val sourceDevice = _devices[sourceDeviceId] ?: return false
        val sourceIface = sourceDevice.getInterface(sourceInterface) ?: return false
        val linkId = sourceIface.connectedLinkId ?: return false
        val link = _links[linkId] ?: return false
        if (!link.isUp) return false

        val (targetDeviceId, targetInterface) = link.remoteEndpoint(sourceDeviceId, sourceInterface)
        val delayMs = link.computeTransmissionDelayMs(frame.wireSizeBytes)

        sim.recordTrace(
            deviceId = sourceDeviceId,
            interfaceName = sourceInterface,
            linkId = link.id,
            action = PacketTraceAction.TRANSMITTED,
            layer = OsiLayer.LAYER_1_PHYSICAL,
            summary = traceSummary,
            frame = frame
        )

        sim.scheduleAfter(
            delayMs = delayMs,
            event = SimEvent.FrameDelivery(
                linkId = link.id,
                sourceDeviceId = sourceDeviceId,
                sourceInterface = sourceInterface,
                targetDeviceId = targetDeviceId,
                ingressInterface = targetInterface,
                frame = frame,
                sentAtMs = sim.currentTimeMs
            )
        )
        return true
    }

    internal fun deliverFrame(event: SimEvent.FrameDelivery) {
        val sim = engine ?: return
        val link = _links[event.linkId]
        val targetDevice = _devices[event.targetDeviceId] ?: return
        if (link == null || !link.isUp) {
            sim.recordTrace(
                deviceId = event.targetDeviceId,
                interfaceName = event.ingressInterface,
                linkId = event.linkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_1_PHYSICAL,
                summary = "Frame lost in transit: link ${event.linkId.value} went down",
                frame = event.frame
            )
            return
        }
        targetDevice.receiveFrame(
            ingressInterface = event.ingressInterface,
            frame = event.frame,
            engine = sim
        )
    }
}
