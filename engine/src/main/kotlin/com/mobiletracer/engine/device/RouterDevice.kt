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
import com.mobiletracer.engine.packet.EthernetFrame
import com.mobiletracer.engine.packet.IcmpPacket
import com.mobiletracer.engine.packet.IcmpType
import com.mobiletracer.engine.packet.Ipv4Packet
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
 * Performs real RFC 826 ARP resolution, IPv4 connected-subnet forwarding, TTL decrement,
 * ICMP Time Exceeded generation, and ICMP Echo Request/Reply processing.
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
        transmitFrame = { iface, frame, summary -> transmitFrame(iface, frame, summary) }
    )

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
                    autoMdixEnabled = true
                )
            )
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

        // Local interface match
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
        val iface = _interfaces[ingressInterface] ?: return
        if (!poweredOn || !iface.isUpUp) {
            iface.counters.rxDrops++
            return
        }
        if (!frame.fcsValid) {
            iface.counters.crcErrors++
            iface.counters.rxDrops++
            return
        }
        val accepted = frame.dstMac == iface.macAddress || frame.dstMac.isBroadcast || frame.dstMac.isMulticast
        if (!accepted) {
            iface.counters.rxDrops++
            return
        }
        iface.counters.rxFrames++
        iface.counters.rxBytes += frame.wireSizeBytes

        engine.recordTrace(
            deviceId = id,
            interfaceName = ingressInterface,
            linkId = iface.connectedLinkId,
            action = PacketTraceAction.RECEIVED,
            layer = OsiLayer.LAYER_2_DATA_LINK,
            summary = "Router received ${frame.protocolTag} on ${ingressInterface.shortName}",
            frame = frame
        )

        when (val payload = frame.payload) {
            is ArpPacket -> {
                arpProcess.handleIncomingArp(
                    engine = engine,
                    ingressInterface = ingressInterface,
                    localIp = iface.ipAddress?.address,
                    localMac = iface.macAddress,
                    arp = payload
                )
            }
            is Ipv4Packet -> handleIpv4(engine, iface, frame, payload)
            else -> Unit
        }
    }

    private fun handleIpv4(
        engine: SimulationEngine,
        ingress: NetworkInterface,
        frame: EthernetFrame,
        packet: Ipv4Packet
    ) {
        // Check if destination IP belongs to any local up/up interface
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

        // Decrement TTL and send ICMP Time Exceeded if TTL expires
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

        // Connected-subnet forwarding lookup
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
    }
}
