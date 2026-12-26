package com.mobiletracer.engine.device

import com.mobiletracer.engine.l3.AclEngine
import com.mobiletracer.engine.l3.ArpEntry
import com.mobiletracer.engine.l3.ArpProcess
import com.mobiletracer.engine.l3.DhcpServerEngine
import com.mobiletracer.engine.l3.EigrpEngine
import com.mobiletracer.engine.l3.FhrpEngine
import com.mobiletracer.engine.l3.Ipv4RouteEntry
import com.mobiletracer.engine.l3.Ipv6RouteEntry
import com.mobiletracer.engine.l3.NatEngine
import com.mobiletracer.engine.l3.NatRole
import com.mobiletracer.engine.l3.OspfEngine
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
import com.mobiletracer.engine.model.MacAddress
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.packet.ArpOperation
import com.mobiletracer.engine.packet.ArpPacket
import com.mobiletracer.engine.packet.CdpPacket
import com.mobiletracer.engine.packet.DhcpMessageType
import com.mobiletracer.engine.packet.DhcpPayload
import com.mobiletracer.engine.packet.Dot1QTag
import com.mobiletracer.engine.packet.EigrpPacket
import com.mobiletracer.engine.packet.EthernetFrame
import com.mobiletracer.engine.packet.HsrpPayload
import com.mobiletracer.engine.packet.IcmpPacket
import com.mobiletracer.engine.packet.IcmpType
import com.mobiletracer.engine.packet.Ipv4Packet
import com.mobiletracer.engine.packet.LldpPacket
import com.mobiletracer.engine.packet.OsiLayer
import com.mobiletracer.engine.packet.OspfPacket
import com.mobiletracer.engine.packet.TcpPacket
import com.mobiletracer.engine.packet.UdpPacket
import com.mobiletracer.engine.packet.VrrpPacket
import com.mobiletracer.engine.physical.AdminState
import com.mobiletracer.engine.physical.HardwareModuleType
import com.mobiletracer.engine.physical.HardwareSlot
import com.mobiletracer.engine.physical.LinkSpeed
import com.mobiletracer.engine.physical.MediaRole
import com.mobiletracer.engine.physical.NetworkInterface
import com.mobiletracer.engine.sim.PacketTraceAction
import com.mobiletracer.engine.sim.SimulationEngine
import java.util.concurrent.atomic.AtomicInteger

/**
 * Cisco 2911 ISR-style Layer 3 Router with full CCNA routing & services stack:
 * - Static, Default, Floating Static, Connected IPv4 & IPv6 RIB/FIB ([RoutingTable])
 * - Router-on-a-Stick 802.1Q subinterfaces
 * - OSPFv2 ([OspfEngine]) & EIGRP Classic/Named ([EigrpEngine])
 * - Standard & Extended ACLs ([AclEngine]) & Static/Dynamic/PAT NAT ([NatEngine])
 * - DHCP Server & Relay `ip helper-address` ([DhcpServerEngine])
 * - HSRP v1/v2 & VRRP ([FhrpEngine]) with Virtual MACs, Preemption & Interface Tracking
 * - SSHv2 / Telnet VTY authentication, CDP/LLDP, Loopback interfaces, and Modular HWIC/SFP slots
 */
open class RouterDevice(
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
    private val moduleMacGenerator = macGenerator

    val routingTable: RoutingTable = RoutingTable()
    val aclEngine: AclEngine = AclEngine()
    val natEngine: NatEngine = NatEngine()
    val dhcpEngine: DhcpServerEngine = DhcpServerEngine()

    val arpProcess: ArpProcess = ArpProcess(
        deviceId = id,
        transmitFrame = { logicalIface, frame, summary ->
            transmitViaLogicalOrPhysical(logicalIface, frame, summary)
        }
    )

    val ospfEngine: OspfEngine = OspfEngine(
        deviceId = id,
        sendOspfPacket = { egressIface, dstIp, ospfPkt ->
            sendControlIpv4(egressIface, dstIp, ospfPkt, ttl = 1)
        },
        onRoutesRecomputed = { ospfRoutes ->
            routingTable.replaceDynamicRoutesFor(
                protocolFilter = {
                    it == RouteProtocol.OSPF || it == RouteProtocol.OSPF_IA ||
                        it == RouteProtocol.OSPF_E1 || it == RouteProtocol.OSPF_E2 ||
                        it == RouteProtocol.OSPF_N1 || it == RouteProtocol.OSPF_N2
                },
                newRoutes = ospfRoutes
            )
            onDynamicRoutesUpdated()
        }
    )

    val eigrpEngine: EigrpEngine = EigrpEngine(
        sendEigrpPacket = { egressIface, dstIp, eigrpPkt ->
            sendControlIpv4(egressIface, dstIp, eigrpPkt, ttl = 1)
        },
        onRoutesRecomputed = { eigrpRoutes ->
            routingTable.replaceDynamicRoutesFor(
                protocolFilter = { it == RouteProtocol.EIGRP || it == RouteProtocol.EIGRP_EX },
                newRoutes = eigrpRoutes
            )
            onDynamicRoutesUpdated()
        }
    )

    val fhrpEngine: FhrpEngine = FhrpEngine(
        sendHsrpHello = { egressIface, dstIp, hsrp ->
            sendControlIpv4(
                egressIface = egressIface,
                dstIp = dstIp,
                payload = UdpPacket(srcPort = 1985, dstPort = 1985, appPayload = hsrp),
                ttl = 1
            )
        },
        sendVrrpAdv = { egressIface, dstIp, vrrp ->
            sendControlIpv4(egressIface, dstIp, vrrp, ttl = 255)
        },
        onBecameActive = { egressIface, vip, vmac ->
            val garp = ArpPacket(
                operation = ArpOperation.REPLY,
                senderMac = vmac,
                senderIp = vip,
                targetMac = MacAddress.BROADCAST,
                targetIp = vip
            )
            val frame = EthernetFrame(srcMac = vmac, dstMac = MacAddress.BROADCAST, payload = garp)
            transmitViaLogicalOrPhysical(egressIface, frame, "FHRP Gratuitous ARP: $vip at ${vmac.toCiscoString()}")
        }
    )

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
            HardwareSlot(
                slotIndex = 0,
                label = "HWIC / NIM Slot 0",
                acceptedModules = setOf(HardwareModuleType.HWIC_2T, HardwareModuleType.NIM_2T, HardwareModuleType.HWIC_4ESW)
            )
        )
        registerHardwareSlot(
            HardwareSlot(
                slotIndex = 1,
                label = "HWIC / NIM Slot 1",
                acceptedModules = setOf(HardwareModuleType.HWIC_2T, HardwareModuleType.NIM_2T, HardwareModuleType.HWIC_4ESW)
            )
        )
        registerHardwareSlot(
            HardwareSlot(
                slotIndex = 2,
                label = "SFP Optical Bay",
                acceptedModules = setOf(HardwareModuleType.GLC_LH_SMD)
            )
        )
    }

    protected open fun onDynamicRoutesUpdated() {}

    fun connectedIpv4Routes(): List<Ipv4RouteEntry> =
        _interfaces.values
            .filter { it.isUpUp && it.ipAddress != null }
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

    fun connectedIpv6Routes(): List<Ipv6RouteEntry> =
        _interfaces.values
            .filter { it.isUpUp && it.ipv6Address != null }
            .map { iface ->
                Ipv6RouteEntry(
                    prefix = iface.ipv6Address!!,
                    protocol = RouteProtocol.CONNECTED,
                    adminDistance = 0,
                    metric = 0L,
                    egressInterface = iface.name
                )
            }

    fun triggerRoutingConvergence() {
        if (!poweredOn) return
        ospfEngine.originateHellosAndRefreshLsa(_interfaces.values)
        eigrpEngine.originateHellosAndUpdates(_interfaces.values)
        fhrpEngine.broadcastAllHellos(_interfaces)
    }

    protected fun sendControlIpv4(
        egressIface: InterfaceName,
        dstIp: Ipv4Address,
        payload: com.mobiletracer.engine.packet.L3Payload,
        ttl: Int
    ) {
        val iface = _interfaces[egressIface] ?: return
        val srcIp = iface.ipAddress?.address ?: return
        if (!poweredOn || !iface.isUpUp) return
        val sim = engine ?: return

        val ipv4 = Ipv4Packet(
            srcIp = srcIp,
            dstIp = dstIp,
            ttl = ttl,
            identification = ipIdCounter.getAndIncrement(),
            payload = payload
        )
        if (dstIp.isMulticast || dstIp.isLimitedBroadcast) {
            val dstMac = if (dstIp.isLimitedBroadcast) {
                MacAddress.BROADCAST
            } else {
                // RFC 1112 IPv4 multicast MAC 01:00:5e:xx:xx:xx
                MacAddress(0x0100_5E00_0000L or (dstIp.rawValue and 0x7F_FFFFL))
            }
            val frame = EthernetFrame(srcMac = iface.macAddress, dstMac = dstMac, payload = ipv4)
            transmitViaLogicalOrPhysical(egressIface, frame, "${payload.protocolTag} multicast -> $dstIp")
        } else {
            arpProcess.sendIpv4Packet(sim, egressIface, srcIp, iface.macAddress, dstIp, ipv4)
        }
    }

    protected fun transmitViaLogicalOrPhysical(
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
            triggerRoutingConvergence()
        } else {
            neighborDiscovery.removeInterface(interfaceName)
            ospfEngine.onInterfaceDown(interfaceName, _interfaces.values)
            eigrpEngine.onInterfaceDown(interfaceName, _interfaces.values)
            fhrpEngine.onTrackedInterfaceStateChanged(_interfaces)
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
                PingProbeResult(sequence, PingReplyStatus.SUCCESS, session.targetIp, session.payloadBytes, 0L, 255)
            )
            return
        }

        val route = routingTable.lookupIpv4(session.targetIp, connectedIpv4Routes())
        val egress = route?.egressInterface?.let { _interfaces[it] }
        if (route == null || egress == null || !egress.isUpUp || egress.ipAddress == null) {
            session.recordProbeResult(
                PingProbeResult(sequence, PingReplyStatus.DESTINATION_UNREACHABLE, detail = "No route to ${session.targetIp}")
            )
            return
        }

        val inFlight = PingSession.InFlightProbe(sequence = sequence, sentAtMs = engine.currentTimeMs)
        inFlight.timeoutHandle = engine.scheduleTimer(id, "rping-${session.identifier}-to-$sequence", session.timeoutMs) {
            session.recordProbeResult(PingProbeResult(sequence, PingReplyStatus.REQUEST_TIMED_OUT))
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
        val nextHop = route.nextHopIp ?: session.targetIp
        arpProcess.sendIpv4Packet(engine, egress.name, egress.ipAddress!!.address, egress.macAddress, nextHop, ipv4)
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

        val logicalIface = resolveIngressLogicalInterface(physIface, frame) ?: run {
            physIface.counters.rxDrops++
            return
        }
        if (!logicalIface.isUpUp) {
            logicalIface.counters.rxDrops++
            return
        }

        val accepted = frame.dstMac == logicalIface.macAddress ||
            frame.dstMac == physIface.macAddress ||
            frame.dstMac.isBroadcast ||
            frame.dstMac.isMulticast ||
            fhrpEngine.isActiveVirtualMac(logicalIface.name, frame.dstMac)
        if (!accepted) {
            physIface.counters.rxDrops++
            return
        }

        physIface.counters.rxFrames++
        physIface.counters.rxBytes += frame.wireSizeBytes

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
            is ArpPacket -> handleIncomingArp(engine, logicalIface, payload)
            is Ipv4Packet -> handleIpv4(engine, logicalIface, frame, payload)
            else -> Unit
        }
    }

    private fun handleIncomingArp(engine: SimulationEngine, logicalIface: NetworkInterface, arp: ArpPacket) {
        // Answer ARP Request for active HSRP / VRRP Virtual IP with the exact Virtual MAC!
        if (arp.operation == ArpOperation.REQUEST) {
            val vmac = fhrpEngine.activeVirtualIpMatch(logicalIface.name, arp.targetIp)
            if (vmac != null) {
                val reply = ArpPacket(
                    operation = ArpOperation.REPLY,
                    senderMac = vmac,
                    senderIp = arp.targetIp,
                    targetMac = arp.senderMac,
                    targetIp = arp.senderIp
                )
                val frame = EthernetFrame(srcMac = vmac, dstMac = arp.senderMac, payload = reply)
                transmitViaLogicalOrPhysical(logicalIface.name, frame, "FHRP ARP Reply: ${arp.targetIp} is at ${vmac.toCiscoString()}")
                return
            }
            // Proxy ARP for Static NAT global IP on outside interface
            if (natEngine.roleOf(logicalIface.name) == NatRole.OUTSIDE &&
                natEngine.staticRules.any { it.insideGlobal == arp.targetIp }
            ) {
                val reply = ArpPacket(
                    operation = ArpOperation.REPLY,
                    senderMac = logicalIface.macAddress,
                    senderIp = arp.targetIp,
                    targetMac = arp.senderMac,
                    targetIp = arp.senderIp
                )
                val frame = EthernetFrame(srcMac = logicalIface.macAddress, dstMac = arp.senderMac, payload = reply)
                transmitViaLogicalOrPhysical(logicalIface.name, frame, "NAT Proxy ARP Reply: ${arp.targetIp}")
                return
            }
        }
        arpProcess.handleIncomingArp(
            engine = engine,
            ingressInterface = logicalIface.name,
            localIp = logicalIface.ipAddress?.address,
            localMac = logicalIface.macAddress,
            arp = arp
        )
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
            return subinterfaces.firstOrNull { it.dot1qEncapsulationVlan == tag.vlanId && !it.isDot1qNative }
        }
        return subinterfaces.firstOrNull { it.isDot1qNative } ?: physIface
    }

    protected open fun handleIpv4(
        engine: SimulationEngine,
        ingress: NetworkInterface,
        frame: EthernetFrame,
        incomingPacket: Ipv4Packet
    ) {
        // 1. Control-plane IPv4 protocols (OSPF, EIGRP, VRRP, HSRP, DHCP)
        when (val p = incomingPacket.payload) {
            is OspfPacket -> {
                ospfEngine.handleIncomingPacket(ingress, incomingPacket.srcIp, p, engine.currentTimeMs, _interfaces.values)
                return
            }
            is EigrpPacket -> {
                eigrpEngine.handleIncomingPacket(ingress, incomingPacket.srcIp, p, engine.currentTimeMs, _interfaces.values)
                return
            }
            is VrrpPacket -> {
                fhrpEngine.handleIncomingVrrp(ingress, p)
                return
            }
            is UdpPacket -> {
                when (val app = p.appPayload) {
                    is HsrpPayload -> {
                        fhrpEngine.handleIncomingHsrp(ingress, app, _interfaces)
                        return
                    }
                    is DhcpPayload -> {
                        if (handleDhcpPacket(engine, ingress, incomingPacket, app)) return
                    }
                    else -> Unit
                }
            }
            else -> Unit
        }

        // 2. Inbound ACL check
        if (!aclEngine.permitInbound(ingress.name, incomingPacket)) {
            ingress.counters.rxDrops++
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingress.name,
                linkId = ingress.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_3_NETWORK,
                summary = "Dropped by inbound ACL '${aclEngine.inboundGroups[ingress.name]}' on ${ingress.name.shortName}",
                frame = frame
            )
            return
        }

        // 3. Outside -> Inside NAT reverse translation (before routing lookup!)
        val packet = if (natEngine.roleOf(ingress.name) == NatRole.OUTSIDE) {
            natEngine.translateOutsideToInside(incomingPacket)
        } else {
            incomingPacket
        }

        // 4. Local delivery check (own interface IP OR active HSRP/VRRP VIP)
        val localIface = _interfaces.values.firstOrNull {
            it.isUpUp && it.ipAddress?.address == packet.dstIp
        }
        val isLocalVip = fhrpEngine.activeVirtualIpMatch(ingress.name, packet.dstIp) != null
        if (localIface != null || isLocalVip) {
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingress.name,
                linkId = ingress.connectedLinkId,
                action = PacketTraceAction.DELIVERED_LOCAL,
                layer = OsiLayer.LAYER_3_NETWORK,
                summary = "Delivered ${packet.payload.protocolTag} to router (${packet.dstIp})",
                frame = frame
            )
            when (val l3p = packet.payload) {
                is IcmpPacket -> handleLocalIcmp(engine, ingress, localIface ?: ingress, packet, l3p)
                is TcpPacket -> handleLocalTcp(engine, ingress, packet, l3p)
                else -> Unit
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

        // 5. Decrement TTL & send ICMP Time Exceeded if TTL reaches 0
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
            sendIcmpError(engine, ingress, packet, IcmpType.TIME_EXCEEDED, code = 0)
            return
        }

        // 6. RIB / FIB Longest-Prefix Match Lookup
        val route = routingTable.lookupIpv4(decremented.dstIp, connectedIpv4Routes())
        val egress = route?.egressInterface?.let { _interfaces[it] }
        if (route == null || egress == null || !egress.isUpUp || egress.ipAddress == null) {
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingress.name,
                linkId = ingress.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_3_NETWORK,
                summary = "No route to ${decremented.dstIp} (sent ICMP Destination Unreachable)",
                frame = frame
            )
            sendIcmpError(engine, ingress, packet, IcmpType.DESTINATION_UNREACHABLE, code = 0)
            return
        }

        // 7. Inside -> Outside NAT/PAT translation
        val outboundPacket = if (natEngine.roleOf(ingress.name) == NatRole.INSIDE &&
            natEngine.roleOf(egress.name) == NatRole.OUTSIDE
        ) {
            natEngine.translateInsideToOutside(decremented, egress.name, egress.ipAddress?.address, aclEngine)
        } else {
            decremented
        }

        // 8. Outbound ACL check
        if (!aclEngine.permitOutbound(egress.name, outboundPacket)) {
            egress.counters.txDrops++
            engine.recordTrace(
                deviceId = id,
                interfaceName = egress.name,
                linkId = egress.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_3_NETWORK,
                summary = "Dropped by outbound ACL '${aclEngine.outboundGroups[egress.name]}' on ${egress.name.shortName}",
                frame = frame
            )
            return
        }

        // 9. Transmit to next-hop via real ARP
        val nextHop = route.nextHopIp ?: outboundPacket.dstIp
        engine.recordTrace(
            deviceId = id,
            interfaceName = egress.name,
            linkId = egress.connectedLinkId,
            action = PacketTraceAction.FORWARDED,
            layer = OsiLayer.LAYER_3_NETWORK,
            summary = "Routed ${outboundPacket.srcIp} -> ${outboundPacket.dstIp} via ${egress.name.shortName} (${route.protocol.code}, TTL=${outboundPacket.ttl})",
            frame = frame
        )
        arpProcess.sendIpv4Packet(
            engine = engine,
            egressInterface = egress.name,
            senderIp = egress.ipAddress!!.address,
            senderMac = egress.macAddress,
            nextHopIp = nextHop,
            ipv4Packet = outboundPacket
        )
    }

    private fun handleDhcpPacket(
        engine: SimulationEngine,
        ingress: NetworkInterface,
        ipv4: Ipv4Packet,
        dhcp: DhcpPayload
    ): Boolean {
        val localIp = ingress.ipAddress?.address ?: return false
        val isForServer = dhcp.messageType == DhcpMessageType.DISCOVER || dhcp.messageType == DhcpMessageType.REQUEST

        // Case A: Local DHCP Server pool matches this subnet (or relayed giaddr)
        if (isForServer && dhcpEngine.pools.isNotEmpty()) {
            val reply = dhcpEngine.handleServerMessage(dhcp, localIp, engine.currentTimeMs)
            if (reply != null) {
                val replyUdp = UdpPacket(srcPort = 67, dstPort = 68, appPayload = reply)
                if (!dhcp.relayAgentIp.isUnspecified) {
                    // Unicast reply back to relay agent (`giaddr`) via RIB
                    val route = routingTable.lookupIpv4(dhcp.relayAgentIp, connectedIpv4Routes())
                    val egress = route?.egressInterface?.let { _interfaces[it] } ?: ingress
                    val egressIp = egress.ipAddress?.address ?: localIp
                    val nextHop = route?.nextHopIp ?: dhcp.relayAgentIp
                    val replyIpv4 = Ipv4Packet(egressIp, dhcp.relayAgentIp, 64, ipIdCounter.getAndIncrement(), payload = replyUdp)
                    arpProcess.sendIpv4Packet(engine, egress.name, egressIp, egress.macAddress, nextHop, replyIpv4)
                } else {
                    // Broadcast OFFER/ACK directly on client's local LAN segment
                    val replyIpv4 = Ipv4Packet(localIp, Ipv4Address.LIMITED_BROADCAST, 64, ipIdCounter.getAndIncrement(), payload = replyUdp)
                    val frame = EthernetFrame(ingress.macAddress, MacAddress.BROADCAST, replyIpv4)
                    transmitViaLogicalOrPhysical(ingress.name, frame, "DHCP ${reply.messageType} -> ${reply.offeredOrRequestedIp}")
                }
                return true
            }
        }

        // Case B: DHCP Relay (`ip helper-address`) forwarding client broadcast to remote DHCP Server
        if (isForServer) {
            val helpers = dhcpEngine.helperAddresses[ingress.name].orEmpty()
            if (helpers.isNotEmpty()) {
                val relayed = dhcp.copy(relayAgentIp = localIp)
                val relayedUdp = UdpPacket(srcPort = 67, dstPort = 67, appPayload = relayed)
                for (helperIp in helpers) {
                    val route = routingTable.lookupIpv4(helperIp, connectedIpv4Routes()) ?: continue
                    val egress = route.egressInterface?.let { _interfaces[it] } ?: continue
                    val egressIp = egress.ipAddress?.address ?: continue
                    val nextHop = route.nextHopIp ?: helperIp
                    val pkt = Ipv4Packet(egressIp, helperIp, 64, ipIdCounter.getAndIncrement(), payload = relayedUdp)
                    arpProcess.sendIpv4Packet(engine, egress.name, egressIp, egress.macAddress, nextHop, pkt)
                }
                return true
            }
        }

        // Case C: Returning relayed OFFER / ACK addressed to our relay interface `giaddr`
        if ((dhcp.messageType == DhcpMessageType.OFFER || dhcp.messageType == DhcpMessageType.ACK) &&
            !dhcp.relayAgentIp.isUnspecified
        ) {
            val clientLanIface = _interfaces.values.firstOrNull { it.isUpUp && it.ipAddress?.address == dhcp.relayAgentIp }
            if (clientLanIface != null) {
                val udp = UdpPacket(srcPort = 67, dstPort = 68, appPayload = dhcp)
                val bcastIpv4 = Ipv4Packet(dhcp.relayAgentIp, Ipv4Address.LIMITED_BROADCAST, 64, ipIdCounter.getAndIncrement(), payload = udp)
                val frame = EthernetFrame(clientLanIface.macAddress, MacAddress.BROADCAST, bcastIpv4)
                transmitViaLogicalOrPhysical(clientLanIface.name, frame, "DHCP Relay ${dhcp.messageType} -> client ${dhcp.clientMac}")
                return true
            }
        }
        return false
    }

    private fun handleLocalTcp(
        engine: SimulationEngine,
        ingress: NetworkInterface,
        ipv4: Ipv4Packet,
        tcp: TcpPacket
    ) {
        if (!tcp.syn || tcp.ack) return
        val localIp = ingress.ipAddress?.address ?: return
        val portOpen = when (tcp.dstPort) {
            22 -> isSshV2Enabled
            23 -> true
            else -> false
        }
        val replyTcp = if (portOpen) {
            TcpPacket(
                srcPort = tcp.dstPort,
                dstPort = tcp.srcPort,
                seqNum = 100L,
                ackNum = tcp.seqNum + 1,
                syn = true,
                ack = true,
                appProtocol = if (tcp.dstPort == 22) "SSH" else "TELNET",
                appSummary = "SYN-ACK"
            )
        } else {
            TcpPacket(
                srcPort = tcp.dstPort,
                dstPort = tcp.srcPort,
                ackNum = tcp.seqNum + 1,
                rst = true,
                ack = true,
                appProtocol = "TCP",
                appSummary = "RST"
            )
        }
        val route = routingTable.lookupIpv4(ipv4.srcIp, connectedIpv4Routes())
        val egress = route?.egressInterface?.let { _interfaces[it] } ?: ingress
        val nextHop = route?.nextHopIp ?: ipv4.srcIp
        val replyIpv4 = Ipv4Packet(ipv4.dstIp, ipv4.srcIp, 255, ipIdCounter.getAndIncrement(), payload = replyTcp)
        arpProcess.sendIpv4Packet(engine, egress.name, egress.ipAddress?.address ?: localIp, egress.macAddress, nextHop, replyIpv4)
    }

    private fun sendIcmpError(
        engine: SimulationEngine,
        ingress: NetworkInterface,
        original: Ipv4Packet,
        type: IcmpType,
        code: Int
    ) {
        val ingressIp = ingress.ipAddress?.address ?: return
        val route = routingTable.lookupIpv4(original.srcIp, connectedIpv4Routes())
        val egress = route?.egressInterface?.let { _interfaces[it] } ?: ingress
        val nextHop = route?.nextHopIp ?: original.srcIp
        val errPkt = Ipv4Packet(
            srcIp = ingressIp,
            dstIp = original.srcIp,
            ttl = 255,
            identification = ipIdCounter.getAndIncrement(),
            payload = IcmpPacket(type = type, code = code, embeddedHeader = original.toHeaderSummary())
        )
        arpProcess.sendIpv4Packet(engine, egress.name, egress.ipAddress?.address ?: ingressIp, egress.macAddress, nextHop, errPkt)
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
                val route = routingTable.lookupIpv4(ipv4.srcIp, connectedIpv4Routes())
                val egress = route?.egressInterface?.let { _interfaces[it] } ?: ingress
                val nextHop = route?.nextHopIp ?: ipv4.srcIp
                val replySrcIp = ipv4.dstIp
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
                    nextHopIp = nextHop,
                    ipv4Packet = reply
                )
            }
            IcmpType.ECHO_REPLY -> {
                val session = activePings[icmp.identifier] ?: return
                val inFlight = session.inFlight[icmp.sequence] ?: return
                val rtt = (engine.currentTimeMs - inFlight.sentAtMs).coerceAtLeast(0L)
                session.recordProbeResult(
                    PingProbeResult(icmp.sequence, PingReplyStatus.SUCCESS, ipv4.srcIp, icmp.payloadBytes, rtt, ipv4.ttl)
                )
            }
            else -> Unit
        }
    }

    override fun appendDeviceSpecificGlobalConfig(builder: StringBuilder) {
        if (ipv6UnicastRouting) builder.appendLine("ipv6 unicast-routing")
        for (ex in dhcpEngine.excludedRanges) {
            if (ex.startIp == ex.endIp) {
                builder.appendLine("ip dhcp excluded-address ${ex.startIp}")
            } else {
                builder.appendLine("ip dhcp excluded-address ${ex.startIp} ${ex.endIp}")
            }
        }
        for (pool in dhcpEngine.pools.values) {
            builder.appendLine("ip dhcp pool ${pool.name}")
            if (pool.network != null && pool.mask != null) builder.appendLine(" network ${pool.network} ${pool.mask}")
            if (pool.defaultRouter != null) builder.appendLine(" default-router ${pool.defaultRouter}")
            if (pool.dnsServer != null) builder.appendLine(" dns-server ${pool.dnsServer}")
        }
        for (st in routingTable.staticIpv4Routes) {
            val nh = st.nextHopIp?.toDottedDecimal() ?: st.egressInterface?.canonical ?: ""
            val adSuffix = if (st.adminDistance != 1) " ${st.adminDistance}" else ""
            builder.appendLine("ip route ${st.network} ${st.mask} $nh$adSuffix")
        }
        if (ospfEngine.enabled) {
            builder.appendLine("!")
            builder.appendLine("router ospf ${ospfEngine.processId}")
            ospfEngine.configuredRouterId?.let { builder.appendLine(" router-id $it") }
            for (p in ospfEngine.passiveInterfaces) builder.appendLine(" passive-interface ${p.canonical}")
            for (n in ospfEngine.networks) builder.appendLine(" network ${n.network} ${n.wildcard} area ${n.areaId}")
        }
        if (eigrpEngine.enabled) {
            builder.appendLine("!")
            builder.appendLine("router eigrp ${eigrpEngine.asn}")
            if (eigrpEngine.variance > 1) builder.appendLine(" variance ${eigrpEngine.variance}")
            for (p in eigrpEngine.passiveInterfaces) builder.appendLine(" passive-interface ${p.canonical}")
            for (n in eigrpEngine.networks) builder.appendLine(" network ${n.network} ${n.wildcard}")
        }
        for (s in natEngine.staticRules) {
            builder.appendLine("ip nat inside source static ${s.insideLocal} ${s.insideGlobal}")
        }
        for (pool in natEngine.pools.values) {
            builder.appendLine("ip nat pool ${pool.name} ${pool.startIp} ${pool.endIp} netmask ${pool.netmask}")
        }
        for (d in natEngine.dynamicRules) {
            val ov = if (d.overload) " overload" else ""
            if (d.outsideInterface != null) {
                builder.appendLine("ip nat inside source list ${d.aclName} interface ${d.outsideInterface.canonical}$ov")
            } else if (d.poolName != null) {
                builder.appendLine("ip nat inside source list ${d.aclName} pool ${d.poolName}$ov")
            }
        }
        for (acl in aclEngine.accessLists.values) {
            val kind = if (acl.type == com.mobiletracer.engine.l3.AclType.STANDARD) "standard" else "extended"
            builder.appendLine("ip access-list $kind ${acl.name}")
            for (e in acl.entries.sortedBy { it.sequence }) {
                builder.appendLine(" ${e.formatCiscoLine(acl.type == com.mobiletracer.engine.l3.AclType.STANDARD).trim()}")
            }
        }
    }

    override fun appendDeviceSpecificInterfaceConfig(builder: StringBuilder, iface: NetworkInterface) {
        if (iface.ipv6Address != null) builder.appendLine(" ipv6 address ${iface.ipv6Address}")
        when (natEngine.roleOf(iface.name)) {
            NatRole.INSIDE -> builder.appendLine(" ip nat inside")
            NatRole.OUTSIDE -> builder.appendLine(" ip nat outside")
            NatRole.NONE -> Unit
        }
        aclEngine.inboundGroups[iface.name]?.let { builder.appendLine(" ip access-group $it in") }
        aclEngine.outboundGroups[iface.name]?.let { builder.appendLine(" ip access-group $it out") }
        dhcpEngine.helperAddresses[iface.name]?.forEach { builder.appendLine(" ip helper-address $it") }
        ospfEngine.interfaceConfigs[iface.name]?.let { cfg ->
            if (cfg.customCost != null) builder.appendLine(" ip ospf cost ${cfg.customCost}")
            if (cfg.priority != 1) builder.appendLine(" ip ospf priority ${cfg.priority}")
            if (cfg.authKey != null) builder.appendLine(" ip ospf authentication-key ${cfg.authKey}")
        }
        for (h in fhrpEngine.hsrpGroups.values.filter { it.interfaceName == iface.name }) {
            if (h.version == 2) builder.appendLine(" standby version 2")
            h.virtualIp?.let { builder.appendLine(" standby ${h.groupId} ip $it") }
            if (h.configuredPriority != 100) builder.appendLine(" standby ${h.groupId} priority ${h.configuredPriority}")
            if (h.preempt) builder.appendLine(" standby ${h.groupId} preempt")
            for ((tr, dec) in h.trackedInterfaces) {
                builder.appendLine(" standby ${h.groupId} track ${tr.canonical} decrement $dec")
            }
        }
        for (v in fhrpEngine.vrrpGroups.values.filter { it.interfaceName == iface.name }) {
            v.virtualIp?.let { builder.appendLine(" vrrp ${v.groupId} ip $it") }
            if (v.configuredPriority != 100) builder.appendLine(" vrrp ${v.groupId} priority ${v.configuredPriority}")
        }
    }

    override fun onPowerOff() {
        arpProcess.clearDynamic()
        activePings.clear()
        neighborDiscovery.clear()
    }

    override fun resetRunningStateToDefaults() {
        routingTable.clear()
        aclEngine.clear()
        natEngine.clearAll()
        ospfEngine.reset()
        eigrpEngine.reset()
        dhcpEngine.clear()
        fhrpEngine.clear()
        ipv6UnicastRouting = false
        rsaKeyModulusBits = null
        val loopbacks = _interfaces.keys.filter { it.type == InterfaceType.LOOPBACK }
        loopbacks.forEach { _interfaces.remove(it) }
        super.resetRunningStateToDefaults()
    }
}
