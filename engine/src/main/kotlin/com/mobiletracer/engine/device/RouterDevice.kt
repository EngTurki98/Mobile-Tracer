package com.mobiletracer.engine.device

import com.mobiletracer.engine.l3.ArpEntry
import com.mobiletracer.engine.l3.ArpProcess
import com.mobiletracer.engine.l3.PingProbeResult
import com.mobiletracer.engine.l3.PingReplyStatus
import com.mobiletracer.engine.l3.PingSession
import com.mobiletracer.engine.l3.PingSummary
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.DeviceType
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.packet.ArpPacket
import com.mobiletracer.engine.packet.CdpPacket
import com.mobiletracer.engine.packet.Dot1QTag
import com.mobiletracer.engine.packet.EthernetFrame
import com.mobiletracer.engine.packet.IcmpPacket
import com.mobiletracer.engine.packet.IcmpType
import com.mobiletracer.engine.packet.Ipv4Packet
import com.mobiletracer.engine.packet.LldpPacket
import com.mobiletracer.engine.packet.OsiLayer
import com.mobiletracer.engine.physical.AdminState
import com.mobiletracer.engine.physical.LinkSpeed
import com.mobiletracer.engine.physical.MediaRole
import com.mobiletracer.engine.physical.NetworkInterface
import com.mobiletracer.engine.sim.PacketTraceAction
import com.mobiletracer.engine.sim.SimulationEngine
import java.util.concurrent.atomic.AtomicInteger

/**
 * Cisco 2911 ISR-style Layer 3 Router.
 *
 * Interfaces default to `administratively down` (`shutdown`) just like authentic Cisco routers.
 * Performs real RFC 826 ARP resolution, Router-on-a-Stick 802.1Q subinterface tagging/untagging,
 * connected-subnet IPv4 forwarding, TTL decrement, ICMP Time Exceeded / Destination Unreachable,
 * ICMP Echo Request/Reply, and CDP/LLDP neighbor discovery.
 */
class RouterDevice(
    id: DeviceId,
    hostname: String = "Router",
    gigabitPorts: Int = 3,
    macGenerator: MacAddressGenerator = MacAddressGenerator(oui = 0x001B_D5L),
    canvasX: Float = 0f,
    canvasY: Float = 0f
) : CiscoIosDevice(
    id = id,
    hostname = hostname,
    deviceType = DeviceType.ROUTER,
    defaultHostname = "Router",
    defaultInterfaceAdminState = AdminState.ADMIN_DOWN,
    iosVersion = "15.7(3)M2",
    canvasX = canvasX,
    canvasY = canvasY
) {
    private val ipIdCounter = AtomicInteger(1)
    private val pingIdCounter = AtomicInteger(500)
    private val activePings = LinkedHashMap<Int, PingSession>()

    val arpProcess: ArpProcess = ArpProcess(
        deviceId = id,
        transmitFrame = { logicalIface, frame, summary ->
            transmitViaLogicalOrPhysical(logicalIface, frame, summary)
        }
    )

    private val moduleMacGenerator = macGenerator

    override fun nextModuleMacAddress() = moduleMacGenerator.next()
    override fun defaultModuleAdminState(): AdminState = AdminState.ADMIN_DOWN
    override fun defaultModuleMediaRole(): MediaRole = MediaRole.MDI
    override fun defaultModuleIsSwitchport(): Boolean = false

    init {
        for (port in 0 until gigabitPorts) {
            registerInterface(
                NetworkInterface(
                    deviceId = id,
                    name = InterfaceName.gigabitEthernet(0, port),
                    macAddress = macGenerator.next(),
                    maxSpeed = LinkSpeed.MBPS_1000,
                    mediaRole = MediaRole.MDI,
                    initialAdminState = AdminState.ADMIN_DOWN,
                    autoMdixEnabled = true,
                    isSwitchport = false
                )
            )
        }
        registerHardwareSlot(
            com.mobiletracer.engine.physical.HardwareSlot(
                slotIndex = 0,
                label = "HWIC / NIM Slot 0",
                acceptedModules = setOf(
                    com.mobiletracer.engine.physical.HardwareModuleType.HWIC_2T,
                    com.mobiletracer.engine.physical.HardwareModuleType.NIM_2T,
                    com.mobiletracer.engine.physical.HardwareModuleType.HWIC_4ESW
                )
            )
        )
        registerHardwareSlot(
            com.mobiletracer.engine.physical.HardwareSlot(
                slotIndex = 1,
                label = "HWIC / NIM Slot 1",
                acceptedModules = setOf(
                    com.mobiletracer.engine.physical.HardwareModuleType.HWIC_2T,
                    com.mobiletracer.engine.physical.HardwareModuleType.NIM_2T,
                    com.mobiletracer.engine.physical.HardwareModuleType.HWIC_4ESW
                )
            )
        )
        registerHardwareSlot(
            com.mobiletracer.engine.physical.HardwareSlot(
                slotIndex = 2,
                label = "SFP Optical Bay",
                acceptedModules = setOf(com.mobiletracer.engine.physical.HardwareModuleType.GLC_LH_SMD)
            )
        )
    }

    /**
     * Transmits an [EthernetFrame] out either a physical interface or an 802.1Q subinterface
     * (attaching the `Dot1QTag` automatically unless marked `native`, then sending out its parent physical port).
     */
    private fun transmitViaLogicalOrPhysical(
        logicalIface: InterfaceName,
        frame: EthernetFrame,
        summary: String
    ): Boolean {
        val iface = _interfaces[logicalIface] ?: return false
        if (!logicalIface.slotPort.contains('.')) {
            return transmitFrame(logicalIface, frame, summary)
        }
        if (!iface.isUpUp) return false
        val parentName = parentInterfaceNameOf(logicalIface) ?: return false
        val dot1qVlan = iface.dot1qEncapsulationVlan ?: return false
        val taggedFrame = if (iface.isDot1qNative) {
            frame.copy(dot1qTag = null)
        } else {
            frame.copy(dot1qTag = Dot1QTag(vlanId = dot1qVlan))
        }
        return transmitFrame(parentName, taggedFrame, "$summary [dot1Q ${dot1qVlan.value}]")
    }

    private fun parentInterfaceNameOf(subinterface: InterfaceName): InterfaceName? {
        if (!subinterface.slotPort.contains('.')) return null
        return InterfaceName(subinterface.type, subinterface.slotPort.substringBefore('.'))
    }

    override fun onInterfaceLinkStateChanged(interfaceName: InterfaceName, isNowUp: Boolean) {
        // Propagate parent physical interface up/down state to all child 802.1Q subinterfaces
        val parent = _interfaces[interfaceName] ?: return
        val prefix = "${interfaceName.slotPort}."
        for (sub in _interfaces.values) {
            if (sub.name.type == interfaceName.type && sub.name.slotPort.startsWith(prefix)) {
                sub.lineStatus = parent.lineStatus
                sub.protocolStatus = parent.protocolStatus
            }
        }
        if (isNowUp) {
            sendDiscoveryOnInterface(interfaceName)
        } else {
            neighborDiscovery.removeInterface(interfaceName)
        }
    }

    override fun currentArpEntries(nowMs: Long): List<ArpEntry> = arpProcess.allEntries(nowMs)

    override fun clearArpCache() {
        arpProcess.clearDynamic()
    }

    fun startPing(
        targetIp: Ipv4Address,
        count: Int = 5,
        payloadBytes: Int = 72,
        timeoutMs: Long = 2_000L,
        intervalMs: Long = 200L,
        onProbeComplete: (PingProbeResult) -> Unit = {},
        onSessionComplete: (PingSummary) -> Unit = {}
    ): PingSession {
        val sim = requireNotNull(engine) { "Router ${id.value} is not attached to a SimulationEngine" }
        val sessionId = pingIdCounter.getAndIncrement()
        val session = PingSession(
            identifier = sessionId,
            targetIp = targetIp,
            totalCount = count,
            payloadBytes = payloadBytes,
            timeoutMs = timeoutMs,
            intervalMs = intervalMs,
            onProbeComplete = onProbeComplete,
            onSessionComplete = { summary ->
                activePings.remove(sessionId)
                onSessionComplete(summary)
            }
        )
        activePings[sessionId] = session

        for (seq in 1..count) {
            sim.scheduleTimer(id, "rping-$sessionId-$seq", (seq - 1).toLong() * intervalMs) {
                sendPingProbe(sim, session, seq)
            }
        }
        return session
    }

    private fun sendPingProbe(engine: SimulationEngine, session: PingSession, sequence: Int) {
        if (!poweredOn || session.isFinished) return
        session.sentCount++

        val localMatch = _interfaces.values.firstOrNull { it.isUpUp && it.ipAddress?.address == session.targetIp }
        if (localMatch != null) {
            session.recordProbeResult(
                PingProbeResult(
                    sequence = sequence,
                    status = PingReplyStatus.SUCCESS,
                    responderIp = session.targetIp,
                    bytes = session.payloadBytes,
                    rttMs = 0L,
                    ttl = 255
                )
            )
            return
        }

        val egress = findConnectedInterface(session.targetIp)
        if (egress == null || egress.ipAddress == null) {
            session.recordProbeResult(
                PingProbeResult(
                    sequence = sequence,
                    status = PingReplyStatus.DESTINATION_UNREACHABLE,
                    detail = "No route to ${session.targetIp}"
                )
            )
            return
        }

        val inFlight = PingSession.InFlightProbe(sequence = sequence, sentAtMs = engine.currentTimeMs)
        inFlight.timeoutHandle = engine.scheduleTimer(id, "rping-${session.identifier}-to-$sequence", session.timeoutMs) {
            session.recordProbeResult(
                PingProbeResult(sequence = sequence, status = PingReplyStatus.REQUEST_TIMED_OUT)
            )
        }
        session.inFlight[sequence] = inFlight

        val icmp = IcmpPacket(
            type = IcmpType.ECHO_REQUEST,
            identifier = session.identifier,
            sequence = sequence,
            payloadBytes = session.payloadBytes
        )
        val ipv4 = Ipv4Packet(
            srcIp = egress.ipAddress!!.address,
            dstIp = session.targetIp,
            ttl = 255,
            identification = ipIdCounter.getAndIncrement(),
            payload = icmp
        )
        arpProcess.sendIpv4Packet(
            engine = engine,
            egressInterface = egress.name,
            senderIp = egress.ipAddress!!.address,
            senderMac = egress.macAddress,
            nextHopIp = session.targetIp,
            ipv4Packet = ipv4
        )
    }

    override fun receiveFrame(
        ingressInterface: InterfaceName,
        frame: EthernetFrame,
        engine: SimulationEngine
    ) {
        val physIface = _interfaces[ingressInterface] ?: return
        if (!poweredOn || !physIface.isUpUp) {
            physIface.counters.rxDrops++
            return
        }
        if (!frame.fcsValid) {
            physIface.counters.crcErrors++
            physIface.counters.rxDrops++
            return
        }

        // CDP / LLDP neighbor discovery on physical link
        when (val p = frame.payload) {
            is CdpPacket -> {
                neighborDiscovery.recordCdp(ingressInterface, p, engine.currentTimeMs)
                return
            }
            is LldpPacket -> {
                neighborDiscovery.recordLldp(ingressInterface, p, engine.currentTimeMs)
                return
            }
            else -> Unit
        }

        val accepted = frame.dstMac == physIface.macAddress || frame.dstMac.isBroadcast || frame.dstMac.isMulticast
        if (!accepted) {
            physIface.counters.rxDrops++
            return
        }

        physIface.counters.rxFrames++
        physIface.counters.rxBytes += frame.wireSizeBytes

        // Resolve logical ingress interface (physical or matching 802.1Q subinterface for Router-on-a-Stick)
        val logicalIface = resolveIngressLogicalInterface(physIface, frame) ?: run {
            physIface.counters.rxDrops++
            return
        }
        if (!logicalIface.isUpUp) {
            logicalIface.counters.rxDrops++
            return
        }

        engine.recordTrace(
            deviceId = id,
            interfaceName = logicalIface.name,
            linkId = physIface.connectedLinkId,
            action = PacketTraceAction.RECEIVED,
            layer = OsiLayer.LAYER_2_DATA_LINK,
            summary = "Router received ${frame.protocolTag} on ${logicalIface.name.shortName}",
            frame = frame
        )

        when (val payload = frame.payload) {
            is ArpPacket -> {
                arpProcess.handleIncomingArp(
                    engine = engine,
                    ingressInterface = logicalIface.name,
                    localIp = logicalIface.ipAddress?.address,
                    localMac = logicalIface.macAddress,
                    arp = payload
                )
            }
            is Ipv4Packet -> handleIpv4(engine, logicalIface, frame, payload)
            else -> Unit
        }
    }

    private fun resolveIngressLogicalInterface(
        physIface: NetworkInterface,
        frame: EthernetFrame
    ): NetworkInterface? {
        val prefix = "${physIface.name.slotPort}."
        val subinterfaces = _interfaces.values.filter {
            it.name.type == physIface.name.type && it.name.slotPort.startsWith(prefix)
        }
        val tag = frame.dot1qTag
        if (tag != null) {
            return subinterfaces.firstOrNull {
                it.dot1qEncapsulationVlan == tag.vlanId && !it.isDot1qNative
            }
        }
        // Untagged frame: prefer a `native` subinterface if configured, otherwise the physical interface
        return subinterfaces.firstOrNull { it.isDot1qNative } ?: physIface
    }

    private fun handleIpv4(
        engine: SimulationEngine,
        ingress: NetworkInterface,
        frame: EthernetFrame,
        packet: Ipv4Packet
    ) {
        val localIface = _interfaces.values.firstOrNull {
            it.isUpUp && it.ipAddress?.address == packet.dstIp
        }
        if (localIface != null) {
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingress.name,
                linkId = ingress.connectedLinkId,
                action = PacketTraceAction.DELIVERED_LOCAL,
                layer = OsiLayer.LAYER_3_NETWORK,
                summary = "Delivered ${packet.payload.protocolTag} to router interface ${localIface.name.shortName}",
                frame = frame
            )
            if (packet.payload is IcmpPacket) {
                handleLocalIcmp(engine, ingress, localIface, packet, packet.payload)
            }
            return
        }

        if (!ipRoutingEnabled) {
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingress.name,
                linkId = ingress.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_3_NETWORK,
                summary = "Dropped IPv4 packet: ip routing is disabled",
                frame = frame
            )
            return
        }

        val decremented = packet.decrementTtl()
        if (decremented.ttl <= 0) {
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingress.name,
                linkId = ingress.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_3_NETWORK,
                summary = "Dropped IPv4 packet: TTL expired (sent ICMP Time Exceeded)",
                frame = frame
            )
            val ingressIp = ingress.ipAddress?.address ?: return
            val timeExceeded = Ipv4Packet(
                srcIp = ingressIp,
                dstIp = packet.srcIp,
                ttl = 255,
                identification = ipIdCounter.getAndIncrement(),
                payload = IcmpPacket(
                    type = IcmpType.TIME_EXCEEDED,
                    code = 0,
                    embeddedHeader = packet.toHeaderSummary()
                )
            )
            arpProcess.sendIpv4Packet(engine, ingress.name, ingressIp, ingress.macAddress, packet.srcIp, timeExceeded)
            return
        }

        val egress = findConnectedInterface(decremented.dstIp)
        if (egress == null || egress.ipAddress == null) {
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingress.name,
                linkId = ingress.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_3_NETWORK,
                summary = "No route to ${decremented.dstIp} (sent ICMP Destination Unreachable)",
                frame = frame
            )
            val ingressIp = ingress.ipAddress?.address ?: return
            val unreach = Ipv4Packet(
                srcIp = ingressIp,
                dstIp = packet.srcIp,
                ttl = 255,
                identification = ipIdCounter.getAndIncrement(),
                payload = IcmpPacket(
                    type = IcmpType.DESTINATION_UNREACHABLE,
                    code = 0,
                    embeddedHeader = packet.toHeaderSummary()
                )
            )
            arpProcess.sendIpv4Packet(engine, ingress.name, ingressIp, ingress.macAddress, packet.srcIp, unreach)
            return
        }

        engine.recordTrace(
            deviceId = id,
            interfaceName = egress.name,
            linkId = egress.connectedLinkId,
            action = PacketTraceAction.FORWARDED,
            layer = OsiLayer.LAYER_3_NETWORK,
            summary = "Routed ${decremented.srcIp} -> ${decremented.dstIp} out ${egress.name.shortName} (TTL=${decremented.ttl})",
            frame = frame
        )
        arpProcess.sendIpv4Packet(
            engine = engine,
            egressInterface = egress.name,
            senderIp = egress.ipAddress!!.address,
            senderMac = egress.macAddress,
            nextHopIp = decremented.dstIp,
            ipv4Packet = decremented
        )
    }

    private fun handleLocalIcmp(
        engine: SimulationEngine,
        ingress: NetworkInterface,
        targetLocalIface: NetworkInterface,
        ipv4: Ipv4Packet,
        icmp: IcmpPacket
    ) {
        when (icmp.type) {
            IcmpType.ECHO_REQUEST -> {
                val egress = findConnectedInterface(ipv4.srcIp) ?: ingress
                val replySrcIp = targetLocalIface.ipAddress?.address ?: egress.ipAddress?.address ?: return
                val reply = Ipv4Packet(
                    srcIp = replySrcIp,
                    dstIp = ipv4.srcIp,
                    ttl = 255,
                    identification = ipIdCounter.getAndIncrement(),
                    payload = IcmpPacket(
                        type = IcmpType.ECHO_REPLY,
                        identifier = icmp.identifier,
                        sequence = icmp.sequence,
                        payloadBytes = icmp.payloadBytes
                    )
                )
                arpProcess.sendIpv4Packet(
                    engine = engine,
                    egressInterface = egress.name,
                    senderIp = egress.ipAddress?.address ?: replySrcIp,
                    senderMac = egress.macAddress,
                    nextHopIp = ipv4.srcIp,
                    ipv4Packet = reply
                )
            }
            IcmpType.ECHO_REPLY -> {
                val session = activePings[icmp.identifier] ?: return
                val inFlight = session.inFlight[icmp.sequence] ?: return
                val rtt = (engine.currentTimeMs - inFlight.sentAtMs).coerceAtLeast(0L)
                session.recordProbeResult(
                    PingProbeResult(
                        sequence = icmp.sequence,
                        status = PingReplyStatus.SUCCESS,
                        responderIp = ipv4.srcIp,
                        bytes = icmp.payloadBytes,
                        rttMs = rtt,
                        ttl = ipv4.ttl
                    )
                )
            }
            else -> Unit
        }
    }

    private fun findConnectedInterface(dstIp: Ipv4Address): NetworkInterface? =
        _interfaces.values.firstOrNull { iface ->
            iface.isUpUp && iface.ipAddress?.contains(dstIp) == true
        }

    override fun onPowerOff() {
        arpProcess.clearDynamic()
        activePings.clear()
        neighborDiscovery.clear()
    }
}
