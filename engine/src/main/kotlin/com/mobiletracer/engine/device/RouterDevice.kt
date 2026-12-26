package com.mobiletracer.engine.device

import com.mobiletracer.engine.l3.AaaEngine
import com.mobiletracer.engine.l3.AclEngine
import com.mobiletracer.engine.l3.ArpEntry
import com.mobiletracer.engine.l3.ArpProcess
import com.mobiletracer.engine.l3.BgpEngine
import com.mobiletracer.engine.l3.BgpLocRibPath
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
import com.mobiletracer.engine.l3.PolicyEngine
import com.mobiletracer.engine.l3.QosEngine
import com.mobiletracer.engine.l3.RouteProtocol
import com.mobiletracer.engine.l3.RoutingTable
import com.mobiletracer.engine.l3.TunnelAndIpsecEngine
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.DeviceType
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.InterfaceType
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddress
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.packet.AaaPayload
import com.mobiletracer.engine.packet.ArpOperation
import com.mobiletracer.engine.packet.ArpPacket
import com.mobiletracer.engine.packet.BgpOrigin
import com.mobiletracer.engine.packet.BgpPacket
import com.mobiletracer.engine.packet.CdpPacket
import com.mobiletracer.engine.packet.DhcpMessageType
import com.mobiletracer.engine.packet.DhcpPayload
import com.mobiletracer.engine.packet.Dot1QTag
import com.mobiletracer.engine.packet.EigrpPacket
import com.mobiletracer.engine.packet.EigrpRouteEntry
import com.mobiletracer.engine.packet.EspPacket
import com.mobiletracer.engine.packet.EthernetFrame
import com.mobiletracer.engine.packet.GrePacket
import com.mobiletracer.engine.packet.HsrpPayload
import com.mobiletracer.engine.packet.IcmpPacket
import com.mobiletracer.engine.packet.IcmpType
import com.mobiletracer.engine.packet.Ipv4Packet
import com.mobiletracer.engine.packet.L3Payload
import com.mobiletracer.engine.packet.LldpPacket
import com.mobiletracer.engine.packet.OsiLayer
import com.mobiletracer.engine.packet.OspfLinkAdvertisement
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

data class RedistributionRule(
    val targetProtocol: String, // "ospf", "eigrp", "bgp"
    val sourceProtocol: String, // "ospf", "eigrp", "bgp", "static", "connected"
    val seedMetric: Long? = null,
    val metricType: Int = 2, // OSPF E1=1, E2=2
    val seedBandwidthKbps: Long = 100_000L,
    val seedDelayTensUsec: Long = 10L,
    val routeMapName: String? = null,
    val tag: Int = 0
)

/**
 * Cisco 2911 / 4321 ISR-style Layer 3 Enterprise Router with complete CCNA & CCNP Enterprise stack:
 * - Static, Default, Floating Static, Connected IPv4 & IPv6 RIB/FIB ([RoutingTable]) + VRF-Lite
 * - Router-on-a-Stick 802.1Q subinterfaces
 * - Multi-Area OSPFv2 (Stub, Totally Stubby, NSSA, Virtual Links) ([OspfEngine])
 * - EIGRP Classic/Named DUAL ([EigrpEngine])
 * - iBGP & eBGP with 8-step Cisco Best-Path, Route Reflectors, Next-Hop-Self, Peer Groups ([BgpEngine])
 * - Mutual Route Redistribution, Prefix-Lists, Distribute-Lists, Route-Maps & Policy-Based Routing ([PolicyEngine])
 * - GRE Tunnels & IPsec Site-to-Site ESP VPN ([TunnelAndIpsecEngine])
 * - QoS MQC (`class-map`, `policy-map`, `service-policy`, DSCP marking, policing) ([QosEngine])
 * - AAA TACACS+/RADIUS with authentic fallback ([AaaEngine])
 * - Standard & Extended ACLs, Static/Dynamic/PAT NAT, DHCP Server & Relay, HSRP v1/v2 & VRRP, SSHv2/Telnet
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
    val policyEngine: PolicyEngine = PolicyEngine()
    val tunnelIpsecEngine: TunnelAndIpsecEngine = TunnelAndIpsecEngine()
    val qosEngine: QosEngine = QosEngine()
    val aaaEngine: AaaEngine = AaaEngine()

    /**
     * Configured VRF-Lite instances (e.g. `CUST_A`, `CUST_B`). Default global table is `"default"`.
     */
    val vrfs: MutableSet<String> = linkedSetOf()
    val redistributionRules: MutableList<RedistributionRule> = mutableListOf()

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
    ).apply {
        incomingRouteFilter = { net, len ->
            policyEngine.permitsViaDistributeList("ospf", "in", net, len, aclEngine)
        }
    }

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
    ).apply {
        incomingRouteFilter = { net, len ->
            policyEngine.permitsViaDistributeList("eigrp", "in", net, len, aclEngine)
        }
    }

    val bgpEngine: BgpEngine = BgpEngine(
        sendBgpPacket = { dstPeerIp, srcOverrideIp, bgpPkt ->
            sendUnicastControlIpv4(dstPeerIp, srcOverrideIp, bgpPkt, ttl = 64)
        },
        resolveNextHopEgress = { nextHopIp ->
            val route = routingTable.lookupIpv4(nextHopIp, connectedIpv4Routes())
            if (route != null && route.egressInterface != null) {
                (route.nextHopIp ?: nextHopIp) to route.egressInterface
            } else {
                null to null
            }
        },
        onRoutesRecomputed = { bgpRoutes ->
            routingTable.replaceDynamicRoutesFor(
                protocolFilter = { it == RouteProtocol.EBGP || it == RouteProtocol.IBGP },
                newRoutes = bgpRoutes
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

    private var insideRedistribution = false
    private var insideBgpRecompute = false

    protected open fun onDynamicRoutesUpdated() {
        if (insideRedistribution) return
        if (redistributionRules.isNotEmpty()) {
            runRedistribution()
        }
        if (bgpEngine.enabled && !insideBgpRecompute) {
            insideBgpRecompute = true
            try {
                bgpEngine.recomputeBestPathsAndInstall(_interfaces)
            } finally {
                insideBgpRecompute = false
            }
        }
    }

    /**
     * Evaluates all configured CCNP mutual route redistribution statements (e.g. OSPF <-> EIGRP,
     * static/connected -> OSPF/EIGRP/BGP), applying route-maps & tags to prevent routing loops!
     */
    fun runRedistribution() {
        if (!poweredOn || redistributionRules.isEmpty() || insideRedistribution) return
        insideRedistribution = true
        try {
            val activeRib = routingTable.buildActiveIpv4Rib(connectedIpv4Routes(), vrfName = "default")

            val newOspfExt = mutableListOf<OspfLinkAdvertisement>()
            val newEigrpExt = mutableListOf<EigrpRouteEntry>()
            val newBgpRedist = mutableListOf<BgpLocRibPath>()
            val bgpRid = bgpEngine.effectiveRouterId(_interfaces.values)

            for (rule in redistributionRules) {
                val matchingRoutes = activeRib.filter { route ->
                    when (rule.sourceProtocol.lowercase()) {
                        "ospf" -> route.protocol.name.startsWith("OSPF")
                        "eigrp" -> route.protocol == RouteProtocol.EIGRP || route.protocol == RouteProtocol.EIGRP_EX
                        "bgp" -> route.protocol == RouteProtocol.EBGP || route.protocol == RouteProtocol.IBGP
                        "static" -> route.protocol == RouteProtocol.STATIC
                        "connected" -> route.protocol == RouteProtocol.CONNECTED
                        else -> false
                    }
                }
                for (r in matchingRoutes) {
                    var finalTag = rule.tag
                    var finalMetric = rule.seedMetric
                    var finalMetricType = rule.metricType

                    if (rule.routeMapName != null) {
                        val decision = policyEngine.evaluateRouteMapForPrefix(
                            mapName = rule.routeMapName,
                            network = r.network,
                            prefixLength = r.prefixLength,
                            routeTag = r.tag,
                            aclEngine = aclEngine
                        )
                        if (!decision.permitted) continue
                        decision.setTag?.let { finalTag = it }
                        decision.setMetric?.let { finalMetric = it }
                        decision.setMetricType?.let { finalMetricType = it }
                    }

                    when (rule.targetProtocol.lowercase()) {
                        "ospf" -> {
                            newOspfExt.add(
                                OspfLinkAdvertisement(
                                    networkIp = r.network,
                                    prefixLength = r.prefixLength,
                                    metricCost = (finalMetric ?: 20L).toInt(),
                                    isExternal = true,
                                    externalMetricType = finalMetricType,
                                    areaId = 0,
                                    routeTag = finalTag
                                )
                            )
                        }
                        "eigrp" -> {
                            val bw = rule.seedBandwidthKbps.coerceAtLeast(1L)
                            val dly = rule.seedDelayTensUsec.coerceAtLeast(1L)
                            val metric = finalMetric ?: eigrpEngine.computeCompositeMetric(bw, dly)
                            newEigrpExt.add(
                                EigrpRouteEntry(
                                    network = r.network,
                                    prefixLength = r.prefixLength,
                                    reportedDistance = metric,
                                    minBandwidthKbps = bw,
                                    totalDelayTensUsec = dly,
                                    isExternal = true,
                                    routeTag = finalTag
                                )
                            )
                        }
                        "bgp" -> {
                            newBgpRedist.add(
                                BgpLocRibPath(
                                    network = r.network,
                                    prefixLength = r.prefixLength,
                                    nextHop = Ipv4Address.UNSPECIFIED,
                                    learnedFromPeerIp = null,
                                    neighborRouterId = bgpRid,
                                    isEbgp = false,
                                    isLocallyOriginated = true,
                                    weight = 32768,
                                    localPreference = 100,
                                    origin = BgpOrigin.INCOMPLETE,
                                    med = finalMetric ?: 0L,
                                    routeTag = finalTag
                                )
                            )
                        }
                    }
                }
            }

            if (ospfEngine.enabled && ospfEngine.redistributedExternalRoutes != newOspfExt) {
                ospfEngine.redistributedExternalRoutes.clear()
                ospfEngine.redistributedExternalRoutes.addAll(newOspfExt)
                ospfEngine.floodUpdatedLsdb(_interfaces.values)
            }
            if (eigrpEngine.enabled && eigrpEngine.redistributedExternalRoutes != newEigrpExt) {
                eigrpEngine.redistributedExternalRoutes.clear()
                eigrpEngine.redistributedExternalRoutes.addAll(newEigrpExt)
                eigrpEngine.originateHellosAndUpdates(_interfaces.values)
            }
            if (bgpEngine.enabled && bgpEngine.redistributedPaths != newBgpRedist) {
                bgpEngine.redistributedPaths.clear()
                bgpEngine.redistributedPaths.addAll(newBgpRedist)
                bgpEngine.initiateSessionsAndAdvertise(_interfaces, policyEngine, aclEngine)
            }
        } finally {
            insideRedistribution = false
        }
    }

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
                    egressInterface = iface.name,
                    vrfName = iface.vrfName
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
        if (redistributionRules.isNotEmpty()) {
            runRedistribution()
        }
        bgpEngine.initiateSessionsAndAdvertise(_interfaces, policyEngine, aclEngine)
    }

    override fun authenticateVty(protocol: String, username: String, password: String): Pair<Boolean, String> {
        if (!aaaEngine.newModelEnabled || aaaEngine.loginMethodList.isEmpty()) {
            return super.authenticateVty(protocol, username, password)
        }
        val vty = lines.values.firstOrNull { it.key.type == LineType.VTY }
            ?: return false to "No VTY lines configured"
        val protoLower = protocol.lowercase()
        if (protoLower == "ssh" && !isSshV2Enabled) {
            return false to "SSHv2 not enabled"
        }
        val allowed = vty.transportInput
        val transportOk = when {
            allowed.isEmpty() -> true
            "none" in allowed -> false
            "all" in allowed -> true
            else -> protoLower in allowed
        }
        if (!transportOk) {
            return false to "Connection refused by VTY transport input"
        }

        // Authentic Cisco AAA Method List evaluation:
        // Only fall back to the next method (e.g. `local`) if the external AAA server is UNREACHABLE!
        for (method in aaaEngine.loginMethodList) {
            when (method.lowercase()) {
                "tacacs+", "radius" -> {
                    val serversForProto = aaaEngine.servers.filter { it.protocol == method.lowercase() }
                    for (host in serversForProto) {
                        val route = routingTable.lookupIpv4(host.hostIp, connectedIpv4Routes())
                        val serverDev = topology?.devices?.values
                            ?.filterIsInstance<ServerDevice>()
                            ?.firstOrNull { it.poweredOn && it.nic.isUpUp && it.ipv4Address?.address == host.hostIp }
                        if (route != null && serverDev != null) {
                            // Emit genuine AAA audit packet toward the AAA server on the wire
                            val egress = route.egressInterface?.let { _interfaces[it] }
                            if (egress != null && egress.ipAddress != null) {
                                val aaaPkt = UdpPacket(
                                    srcPort = 51000,
                                    dstPort = host.port,
                                    appPayload = AaaPayload(
                                        protocol = method.uppercase(),
                                        requestId = ipIdCounter.getAndIncrement(),
                                        isResponse = false,
                                        username = username,
                                        sharedSecret = host.sharedSecret
                                    )
                                )
                                sendUnicastControlIpv4(host.hostIp, egress.ipAddress!!.address, aaaPkt, ttl = 64)
                            }
                            // Server IS reachable -> its Accept/Reject decision is authoritative (NO fallback to local!)
                            return serverDev.verifyAaaCredentials(method, host.sharedSecret, username, password)
                        }
                    }
                    // All servers for this AAA group were unreachable -> fall through to next method!
                }
                "local" -> {
                    val user = localUsers[username]
                    val ok = when {
                        user == null -> false
                        user.secret != null -> verifySecret(password, user.secret)
                        user.password != null -> password == user.password
                        else -> false
                    }
                    return if (ok) true to "Authenticated via AAA local fallback as $username" else false to "AAA local authentication failed"
                }
            }
        }
        return false to "AAA authentication failed (no reachable methods)"
    }

    protected fun sendControlIpv4(
        egressIface: InterfaceName,
        dstIp: Ipv4Address,
        payload: L3Payload,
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
                MacAddress(0x0100_5E00_0000L or (dstIp.rawValue and 0x7F_FFFFL))
            }
            val frame = EthernetFrame(srcMac = iface.macAddress, dstMac = dstMac, payload = ipv4)
            transmitViaLogicalOrPhysical(egressIface, frame, "${payload.protocolTag} multicast -> $dstIp")
        } else {
            arpProcess.sendIpv4Packet(sim, egressIface, srcIp, iface.macAddress, dstIp, ipv4)
        }
    }

    protected fun sendUnicastControlIpv4(
        dstIp: Ipv4Address,
        srcOverrideIp: Ipv4Address?,
        payload: L3Payload,
        ttl: Int
    ) {
        if (!poweredOn) return
        val sim = engine ?: return
        val route = routingTable.lookupIpv4(dstIp, connectedIpv4Routes()) ?: return
        val egress = route.egressInterface?.let { _interfaces[it] } ?: return
        if (!egress.isUpUp) return
        val srcIp = srcOverrideIp ?: egress.ipAddress?.address ?: return
        val nextHop = route.nextHopIp ?: dstIp
        val ipv4 = Ipv4Packet(
            srcIp = srcIp,
            dstIp = dstIp,
            ttl = ttl,
            identification = ipIdCounter.getAndIncrement(),
            payload = payload
        )
        arpProcess.sendIpv4Packet(sim, egress.name, egress.ipAddress?.address ?: srcIp, egress.macAddress, nextHop, ipv4)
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
        vrfName: String = "default",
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
                sendPingProbe(sim, session, seq, vrfName)
            }
        }
        return session
    }

    private fun sendPingProbe(engine: SimulationEngine, session: PingSession, sequence: Int, vrfName: String) {
        if (!poweredOn || session.isFinished) return
        session.sentCount++

        val localMatch = _interfaces.values.firstOrNull {
            it.isUpUp && it.vrfName == vrfName && it.ipAddress?.address == session.targetIp
        }
        if (localMatch != null) {
            session.recordProbeResult(
                PingProbeResult(sequence, PingReplyStatus.SUCCESS, session.targetIp, session.payloadBytes, 0L, 255)
            )
            return
        }

        val route = routingTable.lookupIpv4(session.targetIp, connectedIpv4Routes(), vrfName = vrfName)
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
        forwardOutResolvedEgress(engine, egress, route.nextHopIp ?: session.targetIp, ipv4, vrfName, null)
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
        val vrf = ingress.vrfName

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

        // 2b. Inbound QoS MQC Policy (`service-policy input`)
        val inQos = qosEngine.applyInputPolicy(ingress.name, incomingPacket, engine.currentTimeMs, aclEngine)
        if (inQos.packet == null) {
            ingress.counters.rxDrops++
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingress.name,
                linkId = ingress.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_3_NETWORK,
                summary = "Dropped by inbound QoS policer (class '${inQos.matchedClassName}') on ${ingress.name.shortName}",
                frame = frame
            )
            return
        }
        val qosMarkedPacket = inQos.packet

        // 3. Outside -> Inside NAT reverse translation
        val packet = if (natEngine.roleOf(ingress.name) == NatRole.OUTSIDE) {
            natEngine.translateOutsideToInside(qosMarkedPacket)
        } else {
            qosMarkedPacket
        }

        // 4. Local delivery check (ONLY interfaces in the SAME VRF!)
        val localIface = _interfaces.values.firstOrNull {
            it.isUpUp && it.vrfName == vrf && it.ipAddress?.address == packet.dstIp
        }
        val isLocalVip = fhrpEngine.activeVirtualIpMatch(ingress.name, packet.dstIp) != null
        if (localIface != null || isLocalVip) {
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingress.name,
                linkId = ingress.connectedLinkId,
                action = PacketTraceAction.DELIVERED_LOCAL,
                layer = OsiLayer.LAYER_3_NETWORK,
                summary = "Delivered ${packet.payload.protocolTag} to router (${packet.dstIp}, vrf=$vrf)",
                frame = frame
            )
            when (val l3p = packet.payload) {
                is BgpPacket -> bgpEngine.handleIncomingPacket(packet.srcIp, l3p, _interfaces, policyEngine, aclEngine)
                is EspPacket -> {
                    val decrypted = tunnelIpsecEngine.decryptInboundEsp(ingress.name, packet.dstIp, packet, l3p)
                    if (decrypted == null) {
                        ingress.counters.rxDrops++
                        engine.recordTrace(
                            deviceId = id,
                            interfaceName = ingress.name,
                            linkId = ingress.connectedLinkId,
                            action = PacketTraceAction.DROPPED,
                            layer = OsiLayer.LAYER_3_NETWORK,
                            summary = "IPsec ESP verification failed (PSK/Transform mismatch) from ${packet.srcIp}",
                            frame = frame
                        )
                    } else {
                        handleIpv4(engine, ingress, frame.copy(payload = decrypted), decrypted)
                    }
                }
                is GrePacket -> {
                    val decap = tunnelIpsecEngine.decapsulateGre(packet, l3p, _interfaces)
                    if (decap != null) {
                        val (tunIfaceName, innerPkt) = decap
                        val tunIface = _interfaces[tunIfaceName]
                        if (tunIface != null && tunIface.isUpUp) {
                            handleIpv4(engine, tunIface, frame.copy(payload = innerPkt), innerPkt)
                        }
                    }
                }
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

        // 6. Policy-Based Routing (PBR) check BEFORE destination-based RIB lookup!
        val connected = connectedIpv4Routes()
        val pbrNextHop = policyEngine.evaluatePbr(ingress.name, decremented, aclEngine)
        val (egress, nextHop, routeTagLabel) = if (pbrNextHop != null) {
            val nhRoute = routingTable.lookupIpv4(pbrNextHop, connected, vrfName = vrf)
            val pbrEgress = nhRoute?.egressInterface?.let { _interfaces[it] }
            if (pbrEgress != null && pbrEgress.isUpUp) {
                Triple(pbrEgress, pbrNextHop, "PBR")
            } else {
                val fallback = routingTable.lookupIpv4(decremented.dstIp, connected, vrfName = vrf)
                Triple(fallback?.egressInterface?.let { _interfaces[it] }, fallback?.nextHopIp ?: decremented.dstIp, fallback?.protocol?.code ?: "NONE")
            }
        } else {
            val route = routingTable.lookupIpv4(decremented.dstIp, connected, vrfName = vrf)
            Triple(route?.egressInterface?.let { _interfaces[it] }, route?.nextHopIp ?: decremented.dstIp, route?.protocol?.code ?: "NONE")
        }

        if (egress == null || !egress.isUpUp || egress.ipAddress == null) {
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingress.name,
                linkId = ingress.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_3_NETWORK,
                summary = "No route in VRF '$vrf' to ${decremented.dstIp} (sent ICMP Destination Unreachable)",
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

        // 9. Forward out egress (handling GRE Tunnel encap, IPsec ESP encap, and Outbound QoS MQC!)
        engine.recordTrace(
            deviceId = id,
            interfaceName = egress.name,
            linkId = egress.connectedLinkId,
            action = PacketTraceAction.FORWARDED,
            layer = OsiLayer.LAYER_3_NETWORK,
            summary = "Routed ${outboundPacket.srcIp} -> ${outboundPacket.dstIp} via ${egress.name.shortName} ($routeTagLabel, vrf=$vrf, TTL=${outboundPacket.ttl})",
            frame = frame
        )
        forwardOutResolvedEgress(engine, egress, nextHop, outboundPacket, vrf, frame)
    }

    private fun forwardOutResolvedEgress(
        engine: SimulationEngine,
        egress: NetworkInterface,
        nextHop: Ipv4Address,
        packet: Ipv4Packet,
        vrf: String,
        originalFrame: EthernetFrame?
    ) {
        // Case A: Logical GRE Tunnel interface -> encapsulate into outer IPv4+GRE and route via underlay!
        if (egress.name.type == InterfaceType.TUNNEL) {
            val outerGre = tunnelIpsecEngine.encapsulateGre(egress.name, packet, _interfaces, ipIdCounter.getAndIncrement()) ?: return
            val underlayRoute = routingTable.lookupIpv4(outerGre.dstIp, connectedIpv4Routes(), vrfName = "default") ?: return
            val physEgress = underlayRoute.egressInterface?.let { _interfaces[it] } ?: return
            if (!physEgress.isUpUp || physEgress.ipAddress == null) return
            val underlayNextHop = underlayRoute.nextHopIp ?: outerGre.dstIp
            forwardOutResolvedEgress(engine, physEgress, underlayNextHop, outerGre, "default", originalFrame)
            return
        }

        // Case B: Outbound IPsec Site-to-Site Crypto Map -> encrypt into outer IPv4+ESP!
        val ipsecOuter = if (packet.payload !is EspPacket && egress.ipAddress != null) {
            tunnelIpsecEngine.encryptOutboundIfMatched(
                egressInterface = egress.name,
                egressIp = egress.ipAddress!!.address,
                innerPacket = packet,
                aclEngine = aclEngine,
                nextIpId = ipIdCounter.getAndIncrement()
            )
        } else {
            null
        }
        val finalPktBeforeQos = ipsecOuter ?: packet
        val finalNextHop = if (ipsecOuter != null) {
            routingTable.lookupIpv4(ipsecOuter.dstIp, connectedIpv4Routes(), vrfName = vrf)?.nextHopIp ?: nextHop
        } else {
            nextHop
        }

        // Case C: Outbound QoS MQC Policy (`service-policy output`)
        val outQos = qosEngine.applyOutputPolicy(egress.name, finalPktBeforeQos, engine.currentTimeMs, aclEngine)
        if (outQos.packet == null) {
            egress.counters.txDrops++
            if (originalFrame != null) {
                engine.recordTrace(
                    deviceId = id,
                    interfaceName = egress.name,
                    linkId = egress.connectedLinkId,
                    action = PacketTraceAction.DROPPED,
                    layer = OsiLayer.LAYER_3_NETWORK,
                    summary = "Dropped by outbound QoS policer (class '${outQos.matchedClassName}') on ${egress.name.shortName}",
                    frame = originalFrame
                )
            }
            return
        }

        arpProcess.sendIpv4Packet(
            engine = engine,
            egressInterface = egress.name,
            senderIp = egress.ipAddress!!.address,
            senderMac = egress.macAddress,
            nextHopIp = finalNextHop,
            ipv4Packet = outQos.packet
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

        if (isForServer && dhcpEngine.pools.isNotEmpty()) {
            val reply = dhcpEngine.handleServerMessage(dhcp, localIp, engine.currentTimeMs)
            if (reply != null) {
                val replyUdp = UdpPacket(srcPort = 67, dstPort = 68, appPayload = reply)
                if (!dhcp.relayAgentIp.isUnspecified) {
                    val route = routingTable.lookupIpv4(dhcp.relayAgentIp, connectedIpv4Routes())
                    val egress = route?.egressInterface?.let { _interfaces[it] } ?: ingress
                    val egressIp = egress.ipAddress?.address ?: localIp
                    val nextHop = route?.nextHopIp ?: dhcp.relayAgentIp
                    val replyIpv4 = Ipv4Packet(egressIp, dhcp.relayAgentIp, 64, ipIdCounter.getAndIncrement(), payload = replyUdp)
                    arpProcess.sendIpv4Packet(engine, egress.name, egressIp, egress.macAddress, nextHop, replyIpv4)
                } else {
                    val replyIpv4 = Ipv4Packet(localIp, Ipv4Address.LIMITED_BROADCAST, 64, ipIdCounter.getAndIncrement(), payload = replyUdp)
                    val frame = EthernetFrame(ingress.macAddress, MacAddress.BROADCAST, replyIpv4)
                    transmitViaLogicalOrPhysical(ingress.name, frame, "DHCP ${reply.messageType} -> ${reply.offeredOrRequestedIp}")
                }
                return true
            }
        }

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
        val route = routingTable.lookupIpv4(ipv4.srcIp, connectedIpv4Routes(), vrfName = ingress.vrfName)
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
        val route = routingTable.lookupIpv4(original.srcIp, connectedIpv4Routes(), vrfName = ingress.vrfName)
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
                val route = routingTable.lookupIpv4(ipv4.srcIp, connectedIpv4Routes(), vrfName = ingress.vrfName)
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
                forwardOutResolvedEgress(engine, egress, nextHop, reply, ingress.vrfName, null)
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

    fun formatShowIpVrf(): String = buildString {
        appendLine("  Name                             Default RD          Interfaces")
        for (vrf in vrfs.sorted()) {
            val members = _interfaces.values.filter { it.vrfName == vrf }.joinToString(", ") { it.name.shortName }
            appendLine("  ${vrf.padEnd(32)} <not set>           $members")
        }
    }.trimEnd()

    override fun appendDeviceSpecificGlobalConfig(builder: StringBuilder) {
        if (aaaEngine.newModelEnabled) {
            builder.appendLine("aaa new-model")
            if (aaaEngine.loginMethodList.isNotEmpty()) {
                val methods = aaaEngine.loginMethodList.joinToString(" ") {
                    if (it == "tacacs+" || it == "radius") "group $it" else it
                }
                builder.appendLine("aaa authentication login default $methods")
            }
            for (srv in aaaEngine.servers) {
                if (srv.protocol == "tacacs+") {
                    builder.appendLine("tacacs-server host ${srv.hostIp} key ${srv.sharedSecret}")
                } else {
                    builder.appendLine("radius-server host ${srv.hostIp} key ${srv.sharedSecret}")
                }
            }
        }
        for (vrf in vrfs.sorted()) {
            builder.appendLine("ip vrf $vrf")
        }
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
            val vrfStr = if (st.vrfName != "default") "vrf ${st.vrfName} " else ""
            val nh = st.nextHopIp?.toDottedDecimal() ?: st.egressInterface?.canonical ?: ""
            val adSuffix = if (st.adminDistance != 1) " ${st.adminDistance}" else ""
            builder.appendLine("ip route $vrfStr${st.network} ${st.mask} $nh$adSuffix")
        }
        if (ospfEngine.enabled) {
            builder.appendLine("!")
            builder.appendLine("router ospf ${ospfEngine.processId}")
            ospfEngine.configuredRouterId?.let { builder.appendLine(" router-id $it") }
            for (p in ospfEngine.passiveInterfaces) builder.appendLine(" passive-interface ${p.canonical}")
            for (n in ospfEngine.networks) builder.appendLine(" network ${n.network} ${n.wildcard} area ${n.areaId}")
            for ((areaId, peers) in ospfEngine.virtualLinkPeers) {
                for (peer in peers) builder.appendLine(" area $areaId virtual-link $peer")
            }
        }
        if (eigrpEngine.enabled) {
            builder.appendLine("!")
            builder.appendLine("router eigrp ${eigrpEngine.asn}")
            if (eigrpEngine.variance > 1) builder.appendLine(" variance ${eigrpEngine.variance}")
            for (p in eigrpEngine.passiveInterfaces) builder.appendLine(" passive-interface ${p.canonical}")
            for (n in eigrpEngine.networks) builder.appendLine(" network ${n.network} ${n.wildcard}")
        }
        if (bgpEngine.enabled) {
            builder.appendLine("!")
            builder.appendLine("router bgp ${bgpEngine.localAsn}")
            bgpEngine.configuredRouterId?.let { builder.appendLine(" bgp router-id $it") }
            for ((net, mask) in bgpEngine.originatedNetworks) {
                builder.appendLine(" network $net mask $mask")
            }
            for (n in bgpEngine.neighbors.values) {
                if (n.remoteAs > 0) builder.appendLine(" neighbor ${n.peerIp} remote-as ${n.remoteAs}")
                if (n.nextHopSelf) builder.appendLine(" neighbor ${n.peerIp} next-hop-self")
                if (n.routeReflectorClient) builder.appendLine(" neighbor ${n.peerIp} route-reflector-client")
            }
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
        if (iface.vrfName != "default") builder.appendLine(" ip vrf forwarding ${iface.vrfName}")
        if (iface.ipv6Address != null) builder.appendLine(" ipv6 address ${iface.ipv6Address}")
        tunnelIpsecEngine.greTunnels[iface.name]?.let { tun ->
            tun.sourceInterface?.let { builder.appendLine(" tunnel source ${it.canonical}") }
                ?: tun.sourceIp?.let { builder.appendLine(" tunnel source $it") }
            tun.destinationIp?.let { builder.appendLine(" tunnel destination $it") }
            builder.appendLine(" tunnel mode ${tun.mode}")
        }
        policyEngine.interfacePbrMaps[iface.name]?.let { builder.appendLine(" ip policy route-map $it") }
        tunnelIpsecEngine.interfaceCryptoMaps[iface.name]?.let { builder.appendLine(" crypto map $it") }
        qosEngine.inputPolicies[iface.name]?.let { builder.appendLine(" service-policy input $it") }
        qosEngine.outputPolicies[iface.name]?.let { builder.appendLine(" service-policy output $it") }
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
        bgpEngine.reset()
        dhcpEngine.clear()
        fhrpEngine.clear()
        policyEngine.clear()
        tunnelIpsecEngine.clear()
        qosEngine.clear()
        aaaEngine.clear()
        vrfs.clear()
        redistributionRules.clear()
        ipv6UnicastRouting = false
        rsaKeyModulusBits = null
        val virtuals = _interfaces.keys.filter { it.type == InterfaceType.LOOPBACK || it.type == InterfaceType.TUNNEL }
        virtuals.forEach { _interfaces.remove(it) }
        super.resetRunningStateToDefaults()
    }
}
