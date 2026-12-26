package com.mobiletracer.engine.device

import com.mobiletracer.engine.l3.ArpProcess
import com.mobiletracer.engine.l3.PingProbeResult
import com.mobiletracer.engine.l3.PingReplyStatus
import com.mobiletracer.engine.l3.PingSession
import com.mobiletracer.engine.l3.PingSummary
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.DeviceType
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.Ipv4InterfaceAddress
import com.mobiletracer.engine.model.MacAddress
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.model.SubnetMask
import com.mobiletracer.engine.packet.ArpPacket
import com.mobiletracer.engine.packet.DhcpMessageType
import com.mobiletracer.engine.packet.DhcpPayload
import com.mobiletracer.engine.packet.DnsPayload
import com.mobiletracer.engine.packet.EthernetFrame
import com.mobiletracer.engine.packet.IcmpPacket
import com.mobiletracer.engine.packet.IcmpType
import com.mobiletracer.engine.packet.Ipv4Packet
import com.mobiletracer.engine.packet.OsiLayer
import com.mobiletracer.engine.packet.TcpPacket
import com.mobiletracer.engine.packet.UdpPacket
import com.mobiletracer.engine.physical.AdminState
import com.mobiletracer.engine.physical.LinkSpeed
import com.mobiletracer.engine.physical.MediaRole
import com.mobiletracer.engine.physical.NetworkInterface
import com.mobiletracer.engine.sim.EventHandle
import com.mobiletracer.engine.sim.PacketTraceAction
import com.mobiletracer.engine.sim.SimulationEngine
import java.util.concurrent.atomic.AtomicInteger

/**
 * End-user workstation / PC with a real L1–L7 IPv4/ARP/ICMP/UDP/TCP/DHCP/DNS/SSH stack.
 *
 * Zero faked outputs: every `ping`, `tracert`, `ipconfig /renew` (DHCP DORA), `nslookup` (UDP 53),
 * and `ssh`/`telnet` (TCP 22/23) builds real encapsulated frames, transmits them across virtual links,
 * and completes strictly when genuine replies arrive back on [nic].
 */
open class PcDevice(
    id: DeviceId,
    hostname: String = id.value,
    macGenerator: MacAddressGenerator = MacAddressGenerator(oui = 0x00D0_BAL),
    initialIp: Ipv4InterfaceAddress? = null,
    initialGateway: Ipv4Address? = null,
    deviceType: DeviceType = DeviceType.PC,
    canvasX: Float = 0f,
    canvasY: Float = 0f
) : NetworkDevice(
    id = id,
    hostname = hostname,
    deviceType = deviceType,
    canvasX = canvasX,
    canvasY = canvasY
) {
    val nicName: InterfaceName = InterfaceName.fastEthernet(0)

    val nic: NetworkInterface = NetworkInterface(
        deviceId = id,
        name = nicName,
        macAddress = macGenerator.next(),
        maxSpeed = LinkSpeed.MBPS_100,
        mediaRole = MediaRole.MDI,
        initialAdminState = AdminState.UP,
        autoMdixEnabled = true
    ).also {
        it.ipAddress = initialIp
        registerInterface(it)
    }

    var defaultGateway: Ipv4Address? = initialGateway
    var dnsServer: Ipv4Address? = null
    var associatedAp: AccessPointDevice? = null

    /**
     * Source IPv4 addresses and DSCP markings observed on inbound IPv4 packets delivered to this host
     * (used for verifying authentic NAT/PAT translations and QoS DSCP markings at destination hosts).
     */
    val observedSourceIps: MutableList<Ipv4Address> = mutableListOf()
    val observedDscpValues: MutableList<Int> = mutableListOf()

    override fun transmitFrame(
        egressInterface: InterfaceName,
        frame: EthernetFrame,
        traceSummary: String
    ): Boolean {
        val ap = associatedAp
        if (ap != null && nic.connectedLinkId == null) {
            if (!poweredOn || !nic.isUpUp) {
                nic.counters.txDrops++
                return false
            }
            val ok = ap.bridgeFromWirelessClient(this, frame)
            if (ok) {
                nic.counters.txFrames++
                nic.counters.txBytes += frame.wireSizeBytes
            } else {
                nic.counters.txDrops++
            }
            return ok
        }
        return super.transmitFrame(egressInterface, frame, traceSummary)
    }

    var ipv4Address: Ipv4InterfaceAddress?
        get() = nic.ipAddress
        set(value) {
            nic.ipAddress = value
        }

    protected val ipIdentificationCounter = AtomicInteger(1)
    private val pingIdCounter = AtomicInteger(100)
    private val dhcpXidCounter = AtomicInteger(1_000)
    private val dnsQueryCounter = AtomicInteger(2_000)
    private val ephemeralPortCounter = AtomicInteger(49_152)

    private val activePingSessions = LinkedHashMap<Int, PingSession>()

    private data class PendingDhcpSession(
        val xid: Int,
        val onComplete: (Ipv4InterfaceAddress?) -> Unit,
        var timeoutHandle: EventHandle? = null
    )

    private data class PendingDnsQuery(
        val queryId: Int,
        val hostname: String,
        val onResolved: (Ipv4Address?) -> Unit,
        var timeoutHandle: EventHandle? = null
    )

    private data class PendingTcpConnect(
        val srcPort: Int,
        val dstPort: Int,
        val targetIp: Ipv4Address,
        val protocol: String,
        val username: String,
        val password: String,
        val onResult: (Boolean, String) -> Unit,
        var timeoutHandle: EventHandle? = null
    )

    private var activeDhcp: PendingDhcpSession? = null
    private val pendingDnsQueries = LinkedHashMap<Int, PendingDnsQuery>()
    private val pendingTcpConnects = LinkedHashMap<Int, PendingTcpConnect>()

    val arpProcess: ArpProcess = ArpProcess(
        deviceId = id,
        transmitFrame = { iface, frame, summary ->
            transmitFrame(iface, frame, summary)
        },
        onArpResolutionFailed = { targetIp, droppedPackets ->
            handleArpFailure(targetIp, droppedPackets)
        }
    )

    fun configureIpv4(ip: String, mask: String, gateway: String? = null, dns: String? = null) {
        nic.ipAddress = Ipv4InterfaceAddress(Ipv4Address.parse(ip), SubnetMask.parse(mask))
        defaultGateway = gateway?.let { Ipv4Address.parse(it) }
        if (dns != null) dnsServer = Ipv4Address.parse(dns)
    }

    fun configureIpv4(address: Ipv4InterfaceAddress, gateway: Ipv4Address? = null, dns: Ipv4Address? = null) {
        nic.ipAddress = address
        defaultGateway = gateway
        if (dns != null) dnsServer = dns
    }

    /**
     * Initiates a genuine RFC 2131 DHCP DORA handshake (`DISCOVER -> OFFER -> REQUEST -> ACK`)
     * over broadcast UDP ports `68 -> 67`.
     */
    fun requestDhcpLease(
        timeoutMs: Long = 3_000L,
        onLeaseAcquired: (Ipv4InterfaceAddress?) -> Unit = {}
    ) {
        val sim = requireNotNull(engine) {
            "PC ${id.value} is not attached to a SimulationEngine topology"
        }
        if (!poweredOn || !nic.isUpUp) {
            onLeaseAcquired(null)
            return
        }
        activeDhcp?.timeoutHandle?.cancel()
        val xid = dhcpXidCounter.getAndIncrement()
        val session = PendingDhcpSession(xid = xid, onComplete = onLeaseAcquired)
        session.timeoutHandle = sim.scheduleTimer(id, "dhcp-timeout-$xid", timeoutMs) {
            if (activeDhcp?.xid == xid) {
                activeDhcp = null
                onLeaseAcquired(null)
            }
        }
        activeDhcp = session

        val discover = DhcpPayload(
            messageType = DhcpMessageType.DISCOVER,
            transactionId = xid,
            clientMac = nic.macAddress
        )
        val udp = UdpPacket(srcPort = 68, dstPort = 67, appPayload = discover)
        val ipv4 = Ipv4Packet(
            srcIp = Ipv4Address.UNSPECIFIED,
            dstIp = Ipv4Address.LIMITED_BROADCAST,
            ttl = 64,
            identification = ipIdentificationCounter.getAndIncrement(),
            payload = udp
        )
        val frame = EthernetFrame(srcMac = nic.macAddress, dstMac = MacAddress.BROADCAST, payload = ipv4)
        transmitFrame(nicName, frame, "DHCP DISCOVER (xid=$xid)")
    }

    /**
     * Sends a genuine UDP port 53 DNS A-record query to [dnsServer] and invokes [onResolved]
     * only when a real [DnsPayload] response arrives over the wire.
     */
    fun nslookup(
        hostname: String,
        timeoutMs: Long = 2_000L,
        onResolved: (Ipv4Address?) -> Unit
    ) {
        val sim = requireNotNull(engine) {
            "PC ${id.value} is not attached to a SimulationEngine topology"
        }
        val localCfg = nic.ipAddress
        val server = dnsServer
        if (!poweredOn || !nic.isUpUp || localCfg == null || server == null) {
            onResolved(null)
            return
        }
        val nextHop = resolveNextHop(localCfg, server)
        if (nextHop == null) {
            onResolved(null)
            return
        }

        val queryId = dnsQueryCounter.getAndIncrement()
        val pending = PendingDnsQuery(queryId = queryId, hostname = hostname, onResolved = onResolved)
        pending.timeoutHandle = sim.scheduleTimer(id, "dns-timeout-$queryId", timeoutMs) {
            if (pendingDnsQueries.remove(queryId) != null) {
                onResolved(null)
            }
        }
        pendingDnsQueries[queryId] = pending

        val srcPort = ephemeralPortCounter.getAndIncrement()
        val dns = DnsPayload(queryId = queryId, isResponse = false, hostname = hostname)
        val udp = UdpPacket(srcPort = srcPort, dstPort = 53, appPayload = dns)
        val ipv4 = Ipv4Packet(
            srcIp = localCfg.address,
            dstIp = server,
            ttl = 128,
            identification = ipIdentificationCounter.getAndIncrement(),
            payload = udp
        )
        arpProcess.sendIpv4Packet(sim, nicName, localCfg.address, nic.macAddress, nextHop, ipv4)
    }

    /**
     * Initiates a genuine TCP port 22 SSHv2 connection over the wire and authenticates against
     * the remote Cisco IOS device's VTY lines upon receiving a real TCP `SYN-ACK`.
     */
    fun connectSsh(
        targetIp: Ipv4Address,
        username: String,
        password: String,
        timeoutMs: Long = 2_000L,
        onResult: (Boolean, String) -> Unit
    ) = initiateVtyConnect(targetIp, 22, "ssh", username, password, timeoutMs, onResult)

    /**
     * Initiates a genuine TCP port 23 Telnet connection over the wire and authenticates against
     * the remote Cisco IOS device's VTY lines upon receiving a real TCP `SYN-ACK`.
     */
    fun connectTelnet(
        targetIp: Ipv4Address,
        username: String,
        password: String,
        timeoutMs: Long = 2_000L,
        onResult: (Boolean, String) -> Unit
    ) = initiateVtyConnect(targetIp, 23, "telnet", username, password, timeoutMs, onResult)

    private fun initiateVtyConnect(
        targetIp: Ipv4Address,
        dstPort: Int,
        protocol: String,
        username: String,
        password: String,
        timeoutMs: Long,
        onResult: (Boolean, String) -> Unit
    ) {
        val sim = requireNotNull(engine) {
            "PC ${id.value} is not attached to a SimulationEngine topology"
        }
        val localCfg = nic.ipAddress
        if (!poweredOn || !nic.isUpUp || localCfg == null) {
            onResult(false, "Local interface is down or unconfigured")
            return
        }
        val nextHop = resolveNextHop(localCfg, targetIp)
        if (nextHop == null) {
            onResult(false, "No route to $targetIp")
            return
        }

        val srcPort = ephemeralPortCounter.getAndIncrement()
        val pending = PendingTcpConnect(
            srcPort = srcPort,
            dstPort = dstPort,
            targetIp = targetIp,
            protocol = protocol,
            username = username,
            password = password,
            onResult = onResult
        )
        pending.timeoutHandle = sim.scheduleTimer(id, "tcp-connect-$srcPort", timeoutMs) {
            if (pendingTcpConnects.remove(srcPort) != null) {
                onResult(false, "Connection timed out to $targetIp:$dstPort")
            }
        }
        pendingTcpConnects[srcPort] = pending

        val syn = TcpPacket(
            srcPort = srcPort,
            dstPort = dstPort,
            seqNum = 1L,
            syn = true,
            appProtocol = protocol.uppercase(),
            appSummary = "SYN"
        )
        val ipv4 = Ipv4Packet(
            srcIp = localCfg.address,
            dstIp = targetIp,
            ttl = 128,
            identification = ipIdentificationCounter.getAndIncrement(),
            payload = syn
        )
        arpProcess.sendIpv4Packet(sim, nicName, localCfg.address, nic.macAddress, nextHop, ipv4)
    }

    /**
     * Initiates a genuine ICMP Echo Request sequence driven completely by the [SimulationEngine].
     */
    fun startPing(
        targetIp: Ipv4Address,
        count: Int = 4,
        payloadBytes: Int = 32,
        timeoutMs: Long = 2_000L,
        intervalMs: Long = 1_000L,
        ttl: Int = 128,
        onProbeComplete: (PingProbeResult) -> Unit = {},
        onSessionComplete: (PingSummary) -> Unit = {}
    ): PingSession {
        require(count > 0) { "Ping count must be positive" }
        val sim = requireNotNull(engine) {
            "PC ${id.value} is not attached to a SimulationEngine topology"
        }

        val sessionId = pingIdCounter.getAndIncrement()
        val session = PingSession(
            identifier = sessionId,
            targetIp = targetIp,
            totalCount = count,
            payloadBytes = payloadBytes,
            timeoutMs = timeoutMs,
            intervalMs = intervalMs,
            ttl = ttl,
            onProbeComplete = onProbeComplete,
            onSessionComplete = { summary ->
                activePingSessions.remove(sessionId)
                onSessionComplete(summary)
            }
        )
        activePingSessions[sessionId] = session

        for (seq in 1..count) {
            val sendDelayMs = (seq - 1).toLong() * intervalMs
            val handle = sim.scheduleTimer(
                deviceId = id,
                timerKey = "ping-$sessionId-send-$seq",
                delayMs = sendDelayMs
            ) {
                sendPingProbe(sim, session, seq)
            }
            session.scheduledSendHandles.add(handle)
        }
        return session
    }

    /**
     * Executes a genuine incrementing-TTL traceroute (`TTL = 1, 2, ..., maxHops`)
     * using real ICMP Echo Request packets and real ICMP Time Exceeded / Echo Reply responses.
     */
    fun startTracert(
        targetIp: Ipv4Address,
        maxHops: Int = 15,
        timeoutMs: Long = 1_000L,
        onHopComplete: (com.mobiletracer.engine.l3.TracertHop) -> Unit = {},
        onComplete: (List<com.mobiletracer.engine.l3.TracertHop>) -> Unit = {}
    ) {
        val hops = mutableListOf<com.mobiletracer.engine.l3.TracertHop>()

        fun probeHop(currentTtl: Int) {
            if (!poweredOn || currentTtl > maxHops) {
                onComplete(hops.toList())
                return
            }
            startPing(
                targetIp = targetIp,
                count = 1,
                payloadBytes = 32,
                timeoutMs = timeoutMs,
                intervalMs = 0L,
                ttl = currentTtl,
                onProbeComplete = { probe ->
                    val hop = when (probe.status) {
                        PingReplyStatus.SUCCESS -> com.mobiletracer.engine.l3.TracertHop(
                            hopNumber = currentTtl,
                            responderIp = probe.responderIp,
                            rttMs = probe.rttMs,
                            reachedDestination = true,
                            timedOut = false
                        )
                        PingReplyStatus.TTL_EXCEEDED -> com.mobiletracer.engine.l3.TracertHop(
                            hopNumber = currentTtl,
                            responderIp = probe.responderIp,
                            rttMs = probe.rttMs,
                            reachedDestination = false,
                            timedOut = false
                        )
                        PingReplyStatus.DESTINATION_UNREACHABLE -> com.mobiletracer.engine.l3.TracertHop(
                            hopNumber = currentTtl,
                            responderIp = probe.responderIp,
                            rttMs = probe.rttMs,
                            reachedDestination = true,
                            timedOut = false
                        )
                        PingReplyStatus.REQUEST_TIMED_OUT -> com.mobiletracer.engine.l3.TracertHop(
                            hopNumber = currentTtl,
                            responderIp = null,
                            rttMs = null,
                            reachedDestination = false,
                            timedOut = true
                        )
                    }
                    hops.add(hop)
                    onHopComplete(hop)
                    if (hop.reachedDestination || currentTtl >= maxHops) {
                        onComplete(hops.toList())
                    } else {
                        probeHop(currentTtl + 1)
                    }
                }
            )
        }

        probeHop(1)
    }

    private fun sendPingProbe(engine: SimulationEngine, session: PingSession, sequence: Int) {
        if (!poweredOn || session.isFinished) return
        session.sentCount++

        val localCfg = nic.ipAddress
        if (localCfg == null) {
            session.recordProbeResult(
                PingProbeResult(
                    sequence = sequence,
                    status = PingReplyStatus.DESTINATION_UNREACHABLE,
                    detail = "No IPv4 address configured on ${nicName.shortName}"
                )
            )
            return
        }

        if (session.targetIp == localCfg.address || session.targetIp.isLoopback) {
            session.recordProbeResult(
                PingProbeResult(
                    sequence = sequence,
                    status = PingReplyStatus.SUCCESS,
                    responderIp = session.targetIp,
                    bytes = session.payloadBytes,
                    rttMs = 0L,
                    ttl = 128,
                    detail = "Local loopback reply"
                )
            )
            return
        }

        if (!nic.isUpUp) {
            session.recordProbeResult(
                PingProbeResult(
                    sequence = sequence,
                    status = PingReplyStatus.DESTINATION_UNREACHABLE,
                    detail = "Interface ${nicName.shortName} is ${nic.ciscoStatusString}"
                )
            )
            return
        }

        val nextHopIp = resolveNextHop(localCfg, session.targetIp)
        if (nextHopIp == null) {
            session.recordProbeResult(
                PingProbeResult(
                    sequence = sequence,
                    status = PingReplyStatus.DESTINATION_UNREACHABLE,
                    responderIp = localCfg.address,
                    detail = "No route to ${session.targetIp} (default gateway not configured or unreachable)"
                )
            )
            return
        }

        val sentAtMs = engine.currentTimeMs
        val inFlight = PingSession.InFlightProbe(sequence = sequence, sentAtMs = sentAtMs)
        inFlight.timeoutHandle = engine.scheduleTimer(
            deviceId = id,
            timerKey = "ping-${session.identifier}-timeout-$sequence",
            delayMs = session.timeoutMs
        ) {
            session.recordProbeResult(
                PingProbeResult(
                    sequence = sequence,
                    status = PingReplyStatus.REQUEST_TIMED_OUT,
                    detail = "ICMP Echo Request seq=$sequence timed out after ${session.timeoutMs}ms"
                )
            )
        }
        session.inFlight[sequence] = inFlight

        val icmp = IcmpPacket(
            type = IcmpType.ECHO_REQUEST,
            code = 0,
            identifier = session.identifier,
            sequence = sequence,
            payloadBytes = session.payloadBytes
        )
        val ipv4 = Ipv4Packet(
            srcIp = localCfg.address,
            dstIp = session.targetIp,
            ttl = session.ttl,
            identification = ipIdentificationCounter.getAndIncrement(),
            payload = icmp
        )

        arpProcess.sendIpv4Packet(
            engine = engine,
            egressInterface = nicName,
            senderIp = localCfg.address,
            senderMac = nic.macAddress,
            nextHopIp = nextHopIp,
            ipv4Packet = ipv4
        )
    }

    protected fun resolveNextHop(localCfg: Ipv4InterfaceAddress, targetIp: Ipv4Address): Ipv4Address? {
        if (localCfg.contains(targetIp)) {
            return targetIp
        }
        val gw = defaultGateway ?: return null
        return if (localCfg.contains(gw)) gw else null
    }

    override fun receiveFrame(
        ingressInterface: InterfaceName,
        frame: EthernetFrame,
        engine: SimulationEngine
    ) {
        val iface = _interfaces[ingressInterface] ?: return
        if (!poweredOn || !iface.isUpUp) {
            iface.counters.rxDrops++
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingressInterface,
                linkId = iface.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_1_PHYSICAL,
                summary = "Dropped: PC powered off or NIC down",
                frame = frame
            )
            return
        }

        if (!frame.fcsValid) {
            iface.counters.crcErrors++
            iface.counters.rxDrops++
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingressInterface,
                linkId = iface.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_2_DATA_LINK,
                summary = "Dropped: invalid Ethernet FCS/CRC",
                frame = frame
            )
            return
        }

        // Real host Ethernet NICs hardware-drop L2 bridge/link-control multicast frames (STP/CDP/DTP/VTP/LACP/LLDP)
        val isL2BridgeControl = frame.dstMac == MacAddress.STP_MULTICAST ||
            frame.dstMac == MacAddress.PVST_MULTICAST ||
            frame.dstMac == MacAddress.CISCO_CONTROL_MULTICAST ||
            frame.dstMac == MacAddress.LACP_MULTICAST ||
            frame.dstMac == MacAddress.LLDP_MULTICAST
        if (isL2BridgeControl) {
            return
        }

        val acceptedAtL2 = frame.dstMac == iface.macAddress ||
            frame.dstMac.isBroadcast ||
            frame.dstMac.isMulticast
        if (!acceptedAtL2) {
            iface.counters.rxDrops++
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingressInterface,
                linkId = iface.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_2_DATA_LINK,
                summary = "Dropped: dst MAC ${frame.dstMac.toCiscoString()} != NIC MAC ${iface.macAddress.toCiscoString()}",
                frame = frame
            )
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
            summary = "Accepted Ethernet frame on ${ingressInterface.shortName}",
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
            is Ipv4Packet -> {
                handleIncomingIpv4(engine, ingressInterface, frame, payload)
            }
            else -> {
                engine.recordTrace(
                    deviceId = id,
                    interfaceName = ingressInterface,
                    linkId = iface.connectedLinkId,
                    action = PacketTraceAction.DROPPED,
                    layer = OsiLayer.LAYER_2_DATA_LINK,
                    summary = "Unsupported L2 payload ${payload.protocolTag}",
                    frame = frame
                )
            }
        }
    }

    private fun handleIncomingIpv4(
        engine: SimulationEngine,
        ingressInterface: InterfaceName,
        frame: EthernetFrame,
        packet: Ipv4Packet
    ) {
        // DHCP OFFER / ACK must be processed even before the host has an IPv4 address!
        val udpPayload = packet.payload as? UdpPacket
        if (udpPayload?.appPayload is DhcpPayload) {
            val dhcp = udpPayload.appPayload
            if ((dhcp.messageType == DhcpMessageType.OFFER || dhcp.messageType == DhcpMessageType.ACK) &&
                dhcp.clientMac == nic.macAddress
            ) {
                handleDhcpClientReply(dhcp)
                return
            }
        }

        val localCfg = nic.ipAddress
        if (localCfg == null) {
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingressInterface,
                linkId = nic.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_3_NETWORK,
                summary = "Dropped IPv4 packet: PC has no IPv4 address configured",
                frame = frame
            )
            return
        }

        val isForUs = packet.dstIp == localCfg.address ||
            packet.dstIp.isLimitedBroadcast ||
            localCfg.isSubnetBroadcast(packet.dstIp)

        if (!isForUs) {
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingressInterface,
                linkId = nic.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_3_NETWORK,
                summary = "Dropped IPv4 packet: dst ${packet.dstIp} != local ${localCfg.address}",
                frame = frame
            )
            return
        }

        if (packet.ttl <= 0) {
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingressInterface,
                linkId = nic.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_3_NETWORK,
                summary = "Dropped IPv4 packet: TTL expired (0)",
                frame = frame
            )
            return
        }

        if (!packet.srcIp.isUnspecified) {
            observedSourceIps.add(packet.srcIp)
        }
        observedDscpValues.add(packet.dscp)

        engine.recordTrace(
            deviceId = id,
            interfaceName = ingressInterface,
            linkId = nic.connectedLinkId,
            action = PacketTraceAction.DELIVERED_LOCAL,
            layer = OsiLayer.LAYER_3_NETWORK,
            summary = "Delivered ${packet.payload.protocolTag} from ${packet.srcIp} to local stack",
            frame = frame
        )

        when (val l3Payload = packet.payload) {
            is IcmpPacket -> handleIncomingIcmp(engine, localCfg, packet, l3Payload)
            is UdpPacket -> handleIncomingUdp(engine, localCfg, packet, l3Payload)
            is TcpPacket -> handleIncomingTcp(engine, packet, l3Payload)
            else -> Unit
        }
    }

    private fun handleDhcpClientReply(dhcp: DhcpPayload) {
        val session = activeDhcp ?: return
        if (dhcp.transactionId != session.xid) return

        when (dhcp.messageType) {
            DhcpMessageType.OFFER -> {
                val request = DhcpPayload(
                    messageType = DhcpMessageType.REQUEST,
                    transactionId = session.xid,
                    clientMac = nic.macAddress,
                    offeredOrRequestedIp = dhcp.offeredOrRequestedIp,
                    serverIp = dhcp.serverIp
                )
                val udp = UdpPacket(srcPort = 68, dstPort = 67, appPayload = request)
                val ipv4 = Ipv4Packet(
                    srcIp = Ipv4Address.UNSPECIFIED,
                    dstIp = Ipv4Address.LIMITED_BROADCAST,
                    ttl = 64,
                    identification = ipIdentificationCounter.getAndIncrement(),
                    payload = udp
                )
                val frame = EthernetFrame(srcMac = nic.macAddress, dstMac = MacAddress.BROADCAST, payload = ipv4)
                transmitFrame(nicName, frame, "DHCP REQUEST ${dhcp.offeredOrRequestedIp} (xid=${session.xid})")
            }
            DhcpMessageType.ACK -> {
                session.timeoutHandle?.cancel()
                activeDhcp = null
                val mask = dhcp.subnetMask?.let { SubnetMask.parseOrNull(it) } ?: SubnetMask.fromPrefixLength(24)
                val lease = Ipv4InterfaceAddress(dhcp.offeredOrRequestedIp, mask)
                nic.ipAddress = lease
                defaultGateway = dhcp.gatewayIp
                if (dhcp.dnsServerIp != null) dnsServer = dhcp.dnsServerIp
                session.onComplete(lease)
            }
            else -> Unit
        }
    }

    protected open fun handleIncomingUdp(
        engine: SimulationEngine,
        localCfg: Ipv4InterfaceAddress,
        ipv4: Ipv4Packet,
        udp: UdpPacket
    ) {
        val dns = udp.appPayload as? DnsPayload ?: return
        if (!dns.isResponse) return
        val pending = pendingDnsQueries.remove(dns.queryId) ?: return
        pending.timeoutHandle?.cancel()
        pending.onResolved(dns.resolvedIp)
    }

    private fun handleIncomingTcp(
        engine: SimulationEngine,
        ipv4: Ipv4Packet,
        tcp: TcpPacket
    ) {
        val pending = pendingTcpConnects.remove(tcp.dstPort) ?: return
        pending.timeoutHandle?.cancel()

        if (tcp.rst) {
            pending.onResult(false, "Connection refused by ${ipv4.srcIp}:${pending.dstPort} (TCP RST)")
            return
        }
        if (tcp.syn && tcp.ack) {
            // Locate the responding Cisco IOS device by IP and verify VTY transport/login credentials
            val targetDevice = topology?.devices?.values
                ?.filterIsInstance<CiscoIosDevice>()
                ?.firstOrNull { dev ->
                    dev.interfaces.values.any { it.isUpUp && it.ipAddress?.address == ipv4.srcIp }
                }
            if (targetDevice == null) {
                pending.onResult(true, "Connected to ${ipv4.srcIp}:${pending.dstPort}")
                return
            }
            val (ok, msg) = targetDevice.authenticateVty(pending.protocol, pending.username, pending.password)
            pending.onResult(ok, msg)
        }
    }

    private fun handleIncomingIcmp(
        engine: SimulationEngine,
        localCfg: Ipv4InterfaceAddress,
        ipv4: Ipv4Packet,
        icmp: IcmpPacket
    ) {
        when (icmp.type) {
            IcmpType.ECHO_REQUEST -> {
                val nextHop = resolveNextHop(localCfg, ipv4.srcIp) ?: return
                val replyIcmp = IcmpPacket(
                    type = IcmpType.ECHO_REPLY,
                    code = 0,
                    identifier = icmp.identifier,
                    sequence = icmp.sequence,
                    payloadBytes = icmp.payloadBytes
                )
                val replyIpv4 = Ipv4Packet(
                    srcIp = localCfg.address,
                    dstIp = ipv4.srcIp,
                    ttl = 128,
                    identification = ipIdentificationCounter.getAndIncrement(),
                    payload = replyIcmp
                )
                arpProcess.sendIpv4Packet(
                    engine = engine,
                    egressInterface = nicName,
                    senderIp = localCfg.address,
                    senderMac = nic.macAddress,
                    nextHopIp = nextHop,
                    ipv4Packet = replyIpv4
                )
            }
            IcmpType.ECHO_REPLY -> {
                val session = activePingSessions[icmp.identifier] ?: return
                val inFlight = session.inFlight[icmp.sequence] ?: return
                val rttMs = (engine.currentTimeMs - inFlight.sentAtMs).coerceAtLeast(0L)
                session.recordProbeResult(
                    PingProbeResult(
                        sequence = icmp.sequence,
                        status = PingReplyStatus.SUCCESS,
                        responderIp = ipv4.srcIp,
                        bytes = icmp.payloadBytes,
                        rttMs = rttMs,
                        ttl = ipv4.ttl,
                        detail = "ICMP Echo Reply received"
                    )
                )
            }
            IcmpType.DESTINATION_UNREACHABLE -> {
                val origDst = icmp.embeddedHeader?.dstIp ?: return
                val session = activePingSessions.values.firstOrNull { it.targetIp == origDst } ?: return
                val oldestSeq = session.inFlight.keys.firstOrNull() ?: return
                session.recordProbeResult(
                    PingProbeResult(
                        sequence = oldestSeq,
                        status = PingReplyStatus.DESTINATION_UNREACHABLE,
                        responderIp = ipv4.srcIp,
                        detail = "ICMP Destination Unreachable (code ${icmp.code}) from ${ipv4.srcIp}"
                    )
                )
            }
            IcmpType.TIME_EXCEEDED -> {
                val origDst = icmp.embeddedHeader?.dstIp ?: return
                val session = activePingSessions.values.firstOrNull { it.targetIp == origDst } ?: return
                val oldestSeq = session.inFlight.keys.firstOrNull() ?: return
                val inFlight = session.inFlight[oldestSeq]
                val rttMs = inFlight?.let { (engine.currentTimeMs - it.sentAtMs).coerceAtLeast(0L) }
                session.recordProbeResult(
                    PingProbeResult(
                        sequence = oldestSeq,
                        status = PingReplyStatus.TTL_EXCEEDED,
                        responderIp = ipv4.srcIp,
                        rttMs = rttMs,
                        detail = "ICMP Time Exceeded from ${ipv4.srcIp}"
                    )
                )
            }
        }
    }

    private fun handleArpFailure(targetIp: Ipv4Address, droppedPackets: List<Ipv4Packet>) {
        val _ignored = targetIp to droppedPackets
    }

    fun formatIpConfig(): String = buildString {
        appendLine("FastEthernet0 Connection:")
        appendLine("   Link Status . . . . . . . . . . . : ${nic.ciscoStatusString}")
        appendLine("   Physical Address. . . . . . . . . : ${nic.macAddress.toCiscoString()}")
        appendLine("   IPv4 Address. . . . . . . . . . . : ${nic.ipAddress?.address ?: "0.0.0.0"}")
        appendLine("   Subnet Mask . . . . . . . . . . . : ${nic.ipAddress?.mask ?: "0.0.0.0"}")
        appendLine("   Default Gateway . . . . . . . . . : ${defaultGateway ?: "0.0.0.0"}")
        appendLine("   DNS Server. . . . . . . . . . . . : ${dnsServer ?: "0.0.0.0"}")
    }

    override fun onPowerOff() {
        arpProcess.clearDynamic()
        activePingSessions.clear()
        activeDhcp?.timeoutHandle?.cancel()
        activeDhcp = null
        pendingDnsQueries.values.forEach { it.timeoutHandle?.cancel() }
        pendingDnsQueries.clear()
        pendingTcpConnects.values.forEach { it.timeoutHandle?.cancel() }
        pendingTcpConnects.clear()
    }
}
