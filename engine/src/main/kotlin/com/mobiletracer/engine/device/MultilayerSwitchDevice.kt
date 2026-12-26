package com.mobiletracer.engine.device

import com.mobiletracer.engine.l3.ArpEntry
import com.mobiletracer.engine.l3.ArpProcess
import com.mobiletracer.engine.l3.Ipv4RouteEntry
import com.mobiletracer.engine.l3.PingProbeResult
import com.mobiletracer.engine.l3.PingReplyStatus
import com.mobiletracer.engine.l3.PingSession
import com.mobiletracer.engine.l3.PingSummary
import com.mobiletracer.engine.l3.RouteProtocol
import com.mobiletracer.engine.l3.RoutingTable
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.DeviceType
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.InterfaceType
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.model.VlanId
import com.mobiletracer.engine.packet.ArpPacket
import com.mobiletracer.engine.packet.EthernetFrame
import com.mobiletracer.engine.packet.IcmpPacket
import com.mobiletracer.engine.packet.IcmpType
import com.mobiletracer.engine.packet.Ipv4Packet
import com.mobiletracer.engine.packet.OsiLayer
import com.mobiletracer.engine.physical.AdminState
import com.mobiletracer.engine.physical.LineStatus
import com.mobiletracer.engine.physical.LinkSpeed
import com.mobiletracer.engine.physical.MediaRole
import com.mobiletracer.engine.physical.NetworkInterface
import com.mobiletracer.engine.physical.ProtocolStatus
import com.mobiletracer.engine.sim.PacketTraceAction
import com.mobiletracer.engine.sim.SimulationEngine
import java.util.concurrent.atomic.AtomicInteger

/**
 * Cisco Catalyst 3650-24PS Layer 3 Multilayer Switch.
 *
 * Combines full Catalyst L2 switching (VLANs, Trunks, DTP, VTP, STP/RSTP/MST, EtherChannel,
 * Port Security) with genuine Layer 3 inter-VLAN routing via:
 * - **SVIs (`interface Vlan <1-4094>`)**: automatically `up/up` when VLAN exists, is active,
 *   and has at least one `up/up` forwarding port in that VLAN.
 * - **Routed Ports (`no switchport`)**: dedicated L3 physical ports with their own IPv4 subnet.
 * - **`ip routing` & `ip route`**: real connected, static, default, and floating-static IPv4
 *   routing with TTL decrement, ARP per VLAN, ICMP Echo Reply, Time Exceeded, and Unreachable.
 */
class MultilayerSwitchDevice(
    id: DeviceId,
    hostname: String = id.value,
    fastEthernetPorts: Int = 24,
    gigabitEthernetPorts: Int = 2,
    macGenerator: MacAddressGenerator = MacAddressGenerator(oui = 0x001D_A1L),
    canvasX: Float = 0f,
    canvasY: Float = 0f,
    hardwareModel: com.mobiletracer.engine.model.CiscoHardwareModel = com.mobiletracer.engine.model.CiscoHardwareModel.CATALYST_3650
) : SwitchDevice(
    id = id,
    hostname = hostname,
    deviceType = DeviceType.SWITCH_L3,
    fastEthernetPorts = fastEthernetPorts,
    gigabitEthernetPorts = gigabitEthernetPorts,
    macGenerator = macGenerator,
    canvasX = canvasX,
    canvasY = canvasY,
    hardwareModel = hardwareModel
) {
    private val ipIdCounter = AtomicInteger(1)
    private val pingIdCounter = AtomicInteger(800)
    private val activePings = LinkedHashMap<Int, PingSession>()

    val routingTable: RoutingTable = RoutingTable()

    val arpProcess: ArpProcess = ArpProcess(
        deviceId = id,
        transmitFrame = { egressIface, frame, summary ->
            transmitFromL3Interface(egressIface, frame, summary)
        }
    )

    fun connectedIpv4Routes(): List<Ipv4RouteEntry> =
        _interfaces.values
            .filter { !it.isSwitchport && it.isUpUp && it.ipAddress != null }
            .map { iface ->
                val cfg = iface.ipAddress!!
                Ipv4RouteEntry(
                    network = cfg.networkAddress,
                    mask = cfg.mask,
                    protocol = RouteProtocol.CONNECTED,
                    adminDistance = 0,
                    metric = 0L,
                    egressInterface = iface.name
                )
            }

    fun getOrCreateSvi(vlanId: VlanId): NetworkInterface {
        val sviName = InterfaceName(InterfaceType.VLAN, vlanId.value.toString())
        val existing = _interfaces[sviName]
        if (existing != null) {
            refreshAllSviStates()
            return existing
        }
        val svi = NetworkInterface(
            deviceId = id,
            name = sviName,
            macAddress = baseMac,
            maxSpeed = LinkSpeed.MBPS_1000,
            mediaRole = MediaRole.MDI,
            initialAdminState = AdminState.ADMIN_DOWN,
            autoMdixEnabled = true,
            accessVlan = vlanId,
            isSwitchport = false
        )
        registerInterface(svi)
        refreshAllSviStates()
        return svi
    }

    fun setRoutedPortMode(port: InterfaceName, routed: Boolean) {
        val iface = _interfaces[port] ?: return
        if (iface.name.type == InterfaceType.VLAN) return
        iface.isSwitchport = !routed
        if (routed) {
            iface.operationalTrunk = false
            iface.stpBlockingOrTransitioning = false
            macTable.clearDynamicForInterface(port)
        } else {
            iface.ipAddress = null
        }
        syncSpanningTree()
        refreshAllSviStates()
    }

    /**
     * Evaluates authentic Cisco SVI line/protocol state:
     * An SVI `interface Vlan<N>` is `up/up` iff:
     * 1. Device is powered on and SVI is `no shutdown`.
     * 2. VLAN `<N>` exists and is active.
     * 3. At least one `up/up` switchport carries VLAN `<N>` in STP Forwarding state.
     */
    fun refreshAllSviStates() {
        for (iface in _interfaces.values) {
            if (iface.name.type != InterfaceType.VLAN) continue
            val vlanId = iface.name.slotPort.toIntOrNull()?.let { VlanId(it) } ?: continue
            val vlanActive = vlans[vlanId]?.active == true
            val hasForwardingPort = _interfaces.values.any { port ->
                port.isSwitchport &&
                    port.isUpUp &&
                    port.connectedLinkId != null &&
                    ((port.operationalTrunk && port.isVlanAllowedOnTrunk(vlanId)) ||
                        (!port.operationalTrunk && (port.accessVlan == vlanId || port.voiceVlan == vlanId))) &&
                    stpEngine.isPortForwarding(etherChannel.logicalInterfaceFor(port.name), vlanId)
            }
            val shouldBeUp = poweredOn && iface.adminState == AdminState.UP && vlanActive && hasForwardingPort
            iface.lineStatus = if (shouldBeUp) LineStatus.UP else LineStatus.DOWN
            iface.protocolStatus = if (shouldBeUp) ProtocolStatus.UP else ProtocolStatus.DOWN
        }
    }

    override fun onStpTopologyUpdated() {
        refreshAllSviStates()
    }

    override fun currentArpEntries(nowMs: Long): List<ArpEntry> = arpProcess.allEntries(nowMs)

    override fun clearArpCache() {
        arpProcess.clearDynamic()
    }

    private fun transmitFromL3Interface(
        egressIface: InterfaceName,
        frame: EthernetFrame,
        summary: String
    ): Boolean {
        val iface = _interfaces[egressIface] ?: return false
        if (!iface.isUpUp) return false
        if (iface.name.type == InterfaceType.VLAN) {
            val sim = engine ?: return false
            val vlanId = iface.name.slotPort.toIntOrNull()?.let { VlanId(it) } ?: return false
            forwardInVlan(vlanId = vlanId, logicalIngress = null, frame = frame, engine = sim)
            return true
        }
        return transmitFrame(egressIface, frame, summary)
    }

    override fun receiveRoutedPortFrame(
        ingress: NetworkInterface,
        frame: EthernetFrame,
        engine: SimulationEngine
    ) {
        val accepted = frame.dstMac == ingress.macAddress || frame.dstMac.isBroadcast || frame.dstMac.isMulticast
        if (!accepted) {
            ingress.counters.rxDrops++
            return
        }
        when (val payload = frame.payload) {
            is ArpPacket -> {
                arpProcess.handleIncomingArp(
                    engine = engine,
                    ingressInterface = ingress.name,
                    localIp = ingress.ipAddress?.address,
                    localMac = ingress.macAddress,
                    arp = payload
                )
            }
            is Ipv4Packet -> handleL3Ipv4(engine, ingress, frame, payload)
            else -> Unit
        }
    }

    override fun handleSviIngress(
        vlanId: VlanId,
        logicalIngress: InterfaceName,
        frame: EthernetFrame,
        engine: SimulationEngine
    ): Boolean {
        val svi = _interfaces[InterfaceName(InterfaceType.VLAN, vlanId.value.toString())] ?: return false
        if (!svi.isUpUp || svi.ipAddress == null) return false

        when (val payload = frame.payload) {
            is ArpPacket -> {
                if (payload.targetIp == svi.ipAddress!!.address || frame.dstMac == svi.macAddress) {
                    arpProcess.handleIncomingArp(
                        engine = engine,
                        ingressInterface = svi.name,
                        localIp = svi.ipAddress!!.address,
                        localMac = svi.macAddress,
                        arp = payload
                    )
                    // Unicast ARP reply directly to SVI is consumed; broadcast ARP request still floods L2 if needed
                    if (frame.dstMac == svi.macAddress) return true
                }
                return false
            }
            is Ipv4Packet -> {
                if (frame.dstMac == svi.macAddress) {
                    handleL3Ipv4(engine, svi, frame, payload)
                    return true
                }
                return false
            }
            else -> return false
        }
    }

    private fun handleL3Ipv4(
        engine: SimulationEngine,
        ingressL3: NetworkInterface,
        frame: EthernetFrame,
        packet: Ipv4Packet
    ) {
        val localMatch = _interfaces.values.firstOrNull {
            !it.isSwitchport && it.isUpUp && it.ipAddress?.address == packet.dstIp
        }
        if (localMatch != null) {
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingressL3.name,
                linkId = ingressL3.connectedLinkId,
                action = PacketTraceAction.DELIVERED_LOCAL,
                layer = OsiLayer.LAYER_3_NETWORK,
                summary = "Delivered ${packet.payload.protocolTag} to L3 switch ${localMatch.name.shortName}",
                frame = frame
            )
            if (packet.payload is IcmpPacket) {
                handleLocalIcmp(engine, ingressL3, localMatch, packet, packet.payload)
            }
            return
        }

        if (!ipRoutingEnabled) {
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingressL3.name,
                linkId = ingressL3.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_3_NETWORK,
                summary = "Dropped L3 packet on ${ingressL3.name.shortName}: 'ip routing' not enabled",
                frame = frame
            )
            return
        }

        val decremented = packet.decrementTtl()
        if (decremented.ttl <= 0) {
            val ingressIp = ingressL3.ipAddress?.address ?: return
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
            arpProcess.sendIpv4Packet(engine, ingressL3.name, ingressIp, ingressL3.macAddress, packet.srcIp, timeExceeded)
            return
        }

        val route = routingTable.lookupIpv4(decremented.dstIp, connectedIpv4Routes())
        val egress = route?.egressInterface?.let { _interfaces[it] }
        if (route == null || egress == null || !egress.isUpUp || egress.ipAddress == null) {
            val ingressIp = ingressL3.ipAddress?.address ?: return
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
            val errRoute = routingTable.lookupIpv4(packet.srcIp, connectedIpv4Routes())
            val errEgress = errRoute?.egressInterface?.let { _interfaces[it] } ?: ingressL3
            val errNextHop = errRoute?.nextHopIp ?: packet.srcIp
            arpProcess.sendIpv4Packet(engine, errEgress.name, errEgress.ipAddress?.address ?: ingressIp, errEgress.macAddress, errNextHop, unreach)
            return
        }

        val nextHop = route.nextHopIp ?: decremented.dstIp
        engine.recordTrace(
            deviceId = id,
            interfaceName = egress.name,
            linkId = egress.connectedLinkId,
            action = PacketTraceAction.FORWARDED,
            layer = OsiLayer.LAYER_3_NETWORK,
            summary = "L3 Switch routed ${decremented.srcIp} -> ${decremented.dstIp} via ${egress.name.shortName} (${route.protocol.code}, TTL=${decremented.ttl})",
            frame = frame
        )
        arpProcess.sendIpv4Packet(
            engine = engine,
            egressInterface = egress.name,
            senderIp = egress.ipAddress!!.address,
            senderMac = egress.macAddress,
            nextHopIp = nextHop,
            ipv4Packet = decremented
        )
    }

    private fun handleLocalIcmp(
        engine: SimulationEngine,
        ingressL3: NetworkInterface,
        targetLocal: NetworkInterface,
        ipv4: Ipv4Packet,
        icmp: IcmpPacket
    ) {
        when (icmp.type) {
            IcmpType.ECHO_REQUEST -> {
                val route = routingTable.lookupIpv4(ipv4.srcIp, connectedIpv4Routes())
                val egress = route?.egressInterface?.let { _interfaces[it] } ?: ingressL3
                val nextHop = route?.nextHopIp ?: ipv4.srcIp
                val replySrc = targetLocal.ipAddress?.address ?: egress.ipAddress?.address ?: return
                val reply = Ipv4Packet(
                    srcIp = replySrc,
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
                    senderIp = egress.ipAddress?.address ?: replySrc,
                    senderMac = egress.macAddress,
                    nextHopIp = nextHop,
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

    fun startPing(
        targetIp: Ipv4Address,
        count: Int = 5,
        payloadBytes: Int = 72,
        timeoutMs: Long = 2_000L,
        intervalMs: Long = 200L,
        onProbeComplete: (PingProbeResult) -> Unit = {},
        onSessionComplete: (PingSummary) -> Unit = {}
    ): PingSession {
        val sim = requireNotNull(engine) { "L3 Switch ${id.value} not attached to SimulationEngine" }
        val sessionId = pingIdCounter.getAndIncrement()
        val session = PingSession(
            identifier = sessionId,
            targetIp = targetIp,
            totalCount = count,
            payloadBytes = payloadBytes,
            timeoutMs = timeoutMs,
            intervalMs = intervalMs,
            onProbeComplete = onProbeComplete,
            onSessionComplete = {
                activePings.remove(sessionId)
                onSessionComplete(it)
            }
        )
        activePings[sessionId] = session
        for (seq in 1..count) {
            sim.scheduleTimer(id, "l3sw-ping-$sessionId-$seq", (seq - 1).toLong() * intervalMs) {
                if (!poweredOn || session.isFinished) return@scheduleTimer
                session.sentCount++
                val localMatch = _interfaces.values.firstOrNull { !it.isSwitchport && it.isUpUp && it.ipAddress?.address == targetIp }
                if (localMatch != null) {
                    session.recordProbeResult(PingProbeResult(seq, PingReplyStatus.SUCCESS, targetIp, payloadBytes, 0L, 255))
                    return@scheduleTimer
                }
                val route = routingTable.lookupIpv4(targetIp, connectedIpv4Routes())
                val egress = route?.egressInterface?.let { _interfaces[it] }
                if (route == null || egress == null || !egress.isUpUp || egress.ipAddress == null) {
                    session.recordProbeResult(PingProbeResult(seq, PingReplyStatus.DESTINATION_UNREACHABLE))
                    return@scheduleTimer
                }
                val inFlight = PingSession.InFlightProbe(seq, sim.currentTimeMs)
                inFlight.timeoutHandle = sim.scheduleTimer(id, "l3sw-ping-$sessionId-to-$seq", timeoutMs) {
                    session.recordProbeResult(PingProbeResult(seq, PingReplyStatus.REQUEST_TIMED_OUT))
                }
                session.inFlight[seq] = inFlight
                val ipv4 = Ipv4Packet(
                    srcIp = egress.ipAddress!!.address,
                    dstIp = targetIp,
                    ttl = 255,
                    identification = ipIdCounter.getAndIncrement(),
                    payload = IcmpPacket(IcmpType.ECHO_REQUEST, identifier = sessionId, sequence = seq, payloadBytes = payloadBytes)
                )
                arpProcess.sendIpv4Packet(sim, egress.name, egress.ipAddress!!.address, egress.macAddress, route.nextHopIp ?: targetIp, ipv4)
            }
        }
        return session
    }

    override fun appendDeviceSpecificGlobalConfig(builder: StringBuilder) {
        super.appendDeviceSpecificGlobalConfig(builder)
        for (st in routingTable.staticIpv4Routes) {
            val nh = st.nextHopIp?.toDottedDecimal() ?: st.egressInterface?.canonical ?: ""
            val adSuffix = if (st.adminDistance != 1) " ${st.adminDistance}" else ""
            builder.appendLine("ip route ${st.network} ${st.mask} $nh$adSuffix")
        }
    }

    override fun onPowerOff() {
        arpProcess.clearDynamic()
        activePings.clear()
        refreshAllSviStates()
        super.onPowerOff()
    }

    override fun resetRunningStateToDefaults() {
        arpProcess.clearDynamic()
        activePings.clear()
        routingTable.clear()
        val sviKeys = _interfaces.keys.filter { it.type == InterfaceType.VLAN }
        sviKeys.forEach { _interfaces.remove(it) }
        super.resetRunningStateToDefaults()
    }
}
