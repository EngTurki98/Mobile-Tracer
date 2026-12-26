package com.mobiletracer.engine.device

import com.mobiletracer.engine.l2.ChannelMode
import com.mobiletracer.engine.l2.DtpNegotiator
import com.mobiletracer.engine.l2.EtherChannelEngine
import com.mobiletracer.engine.l2.MacAddressTable
import com.mobiletracer.engine.l2.MacEntryType
import com.mobiletracer.engine.l2.MacLearnOutcome
import com.mobiletracer.engine.l2.PortSecurityDecision
import com.mobiletracer.engine.l2.PortSecurityEngine
import com.mobiletracer.engine.l2.SpanningTreeEngine
import com.mobiletracer.engine.l2.StpMode
import com.mobiletracer.engine.l2.VlanListParser
import com.mobiletracer.engine.l2.VtpEngine
import com.mobiletracer.engine.l2.VtpMode
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.DeviceType
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.InterfaceType
import com.mobiletracer.engine.model.MacAddress
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.model.VlanId
import com.mobiletracer.engine.packet.BpduPacket
import com.mobiletracer.engine.packet.CdpPacket
import com.mobiletracer.engine.packet.Dot1QTag
import com.mobiletracer.engine.packet.DtpPacket
import com.mobiletracer.engine.packet.EthernetFrame
import com.mobiletracer.engine.packet.LacpPacket
import com.mobiletracer.engine.packet.LldpPacket
import com.mobiletracer.engine.packet.OsiLayer
import com.mobiletracer.engine.packet.PagpPacket
import com.mobiletracer.engine.packet.VtpPacket
import com.mobiletracer.engine.physical.AdminState
import com.mobiletracer.engine.physical.ErrDisableReason
import com.mobiletracer.engine.physical.LinkSpeed
import com.mobiletracer.engine.physical.MediaRole
import com.mobiletracer.engine.physical.NetworkInterface
import com.mobiletracer.engine.physical.SwitchportMode
import com.mobiletracer.engine.sim.EventHandle
import com.mobiletracer.engine.sim.PacketTraceAction
import com.mobiletracer.engine.sim.SimulationEngine

/**
 * Cisco Catalyst 2960-24TT-style Layer 2 Managed Switch (also base class for L3 Catalyst 3650).
 *
 * Implements genuine CCNA/CCNP Layer 2 protocols:
 * - Dynamic CAM MAC learning, station move detection, static MACs, 300s aging
 * - VLANs (1–4094), Access ports, Voice VLAN, 802.1Q Trunks, Native VLAN, Allowed VLAN lists
 * - DTP trunk negotiation & VTP (v1/v2/v3 Server/Client/Transparent) synchronization
 * - Spanning Tree: PVST+, Rapid-PVST+ (802.1w), MST (802.1s), PortFast, BPDU Guard, Root Guard
 * - EtherChannel: LACP (active/passive), PAgP (desirable/auto), Static (on), MAC XOR load balancing
 * - Port Security (static/sticky, protect/restrict/shutdown + err-disable recovery)
 * - CDP & LLDP discovery
 */
open class SwitchDevice(
    id: DeviceId,
    hostname: String = id.value,
    deviceType: DeviceType = DeviceType.SWITCH_L2,
    fastEthernetPorts: Int = 24,
    gigabitEthernetPorts: Int = 2,
    macGenerator: MacAddressGenerator = MacAddressGenerator(oui = 0x000C_29L),
    agingTimeMs: Long = MacAddressTable.DEFAULT_AGING_TIME_MS,
    canvasX: Float = 0f,
    canvasY: Float = 0f,
    hardwareModel: com.mobiletracer.engine.model.CiscoHardwareModel = com.mobiletracer.engine.model.CiscoHardwareModel.defaultFor(deviceType)
) : CiscoIosDevice(
    id = id,
    hostname = hostname,
    deviceType = deviceType,
    defaultHostname = "Switch",
    defaultInterfaceAdminState = AdminState.UP,
    hardwareModel = hardwareModel,
    iosVersion = hardwareModel.iosVersion,
    canvasX = canvasX,
    canvasY = canvasY
) {
    val baseMac: MacAddress = macGenerator.next()

    val macTable: MacAddressTable = MacAddressTable(agingTimeMs = agingTimeMs)
    val vtpEngine: VtpEngine = VtpEngine()
    val portSecurity: PortSecurityEngine = PortSecurityEngine()
    val l2Security: com.mobiletracer.engine.l2.L2SecurityEngine = com.mobiletracer.engine.l2.L2SecurityEngine()

    val etherChannel: EtherChannelEngine = EtherChannelEngine(
        baseMac = baseMac,
        sendControlFrame = { port, frame ->
            transmitFrame(port, frame, "${frame.protocolTag} control frame out ${port.shortName}")
        }
    )

    val stpEngine: SpanningTreeEngine = SpanningTreeEngine(
        deviceId = id,
        baseMac = baseMac,
        sendBpdu = { logicalPort, frame ->
            val phys = etherChannel.resolveEgressPhysicalPort(logicalPort, frame.srcMac, frame.dstMac)
                ?: return@SpanningTreeEngine
            transmitFrame(phys, frame, "STP BPDU out ${phys.shortName}")
        },
        onBpduGuardTriggered = { logicalPort ->
            val targetPorts = physicalPortsForLogical(logicalPort)
            for (p in targetPorts) {
                logSyslog(
                    "SPANTREE", 2, "BLOCK_BPDUGUARD",
                    "Received BPDU on port ${p.canonical} with BPDU Guard enabled. Disabling port.",
                    com.mobiletracer.engine.model.NetworkEventCategory.STP, p
                )
                triggerErrDisable(p, ErrDisableReason.BPDU_GUARD)
            }
        },
        onPortStateChanged = { logicalPort ->
            updatePortStpLedState(logicalPort)
            onStpTopologyUpdated()
        }
    )

    private var agingTimerHandle: EventHandle? = null

    private val moduleMacGenerator = macGenerator

    override fun nextModuleMacAddress() = moduleMacGenerator.next()
    override fun defaultModuleAdminState(): AdminState = AdminState.UP
    override fun defaultModuleMediaRole(): MediaRole = MediaRole.MDIX
    override fun defaultModuleIsSwitchport(): Boolean = true

    init {
        val isModernCatalystStack = hardwareModel == com.mobiletracer.engine.model.CiscoHardwareModel.CATALYST_2960X ||
            hardwareModel == com.mobiletracer.engine.model.CiscoHardwareModel.CATALYST_9200L ||
            hardwareModel == com.mobiletracer.engine.model.CiscoHardwareModel.CATALYST_9300

        if (isModernCatalystStack) {
            val accessCount = fastEthernetPorts.coerceAtLeast(1)
            for (port in 1..accessCount) {
                registerInterface(
                    NetworkInterface(
                        deviceId = id,
                        name = InterfaceName(InterfaceType.GIGABIT_ETHERNET, "1/0/$port"),
                        macAddress = macGenerator.next(),
                        maxSpeed = LinkSpeed.MBPS_1000,
                        mediaRole = MediaRole.MDIX,
                        initialAdminState = AdminState.UP,
                        autoMdixEnabled = true,
                        isSwitchport = true
                    )
                )
            }
            val uplinkType = if (hardwareModel == com.mobiletracer.engine.model.CiscoHardwareModel.CATALYST_9200L) {
                InterfaceType.GIGABIT_ETHERNET
            } else {
                InterfaceType.TEN_GIGABIT_ETHERNET
            }
            val uplinkCount = if (hardwareModel == com.mobiletracer.engine.model.CiscoHardwareModel.CATALYST_2960X) 2 else 4
            for (port in 1..uplinkCount) {
                registerInterface(
                    NetworkInterface(
                        deviceId = id,
                        name = InterfaceName(uplinkType, "1/1/$port"),
                        macAddress = macGenerator.next(),
                        maxSpeed = LinkSpeed.MBPS_1000,
                        mediaRole = MediaRole.MDIX,
                        initialAdminState = AdminState.UP,
                        autoMdixEnabled = true,
                        isSwitchport = true
                    )
                )
            }
        } else {
            for (port in 1..fastEthernetPorts) {
                registerInterface(
                    NetworkInterface(
                        deviceId = id,
                        name = InterfaceName.fastEthernet(0, port),
                        macAddress = macGenerator.next(),
                        maxSpeed = LinkSpeed.MBPS_100,
                        mediaRole = MediaRole.MDIX,
                        initialAdminState = AdminState.UP,
                        autoMdixEnabled = true,
                        isSwitchport = true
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
                        autoMdixEnabled = true,
                        isSwitchport = true
                    )
                )
            }
        }
        registerHardwareSlot(
            com.mobiletracer.engine.physical.HardwareSlot(
                slotIndex = 0,
                label = "SFP Uplink Bay 1",
                acceptedModules = setOf(com.mobiletracer.engine.physical.HardwareModuleType.GLC_LH_SMD)
            )
        )
        registerHardwareSlot(
            com.mobiletracer.engine.physical.HardwareSlot(
                slotIndex = 1,
                label = "SFP Uplink Bay 2",
                acceptedModules = setOf(com.mobiletracer.engine.physical.HardwareModuleType.GLC_LH_SMD)
            )
        )
    }

    fun setMacAgingTimeMs(newAgingTimeMs: Long) {
        macTable.agingTimeMs = newAgingTimeMs
        engine?.let { rescheduleAgingTimer(it) }
    }

    fun setSwitchportMode(port: InterfaceName, mode: SwitchportMode) {
        val iface = _interfaces[port] ?: return
        iface.isSwitchport = true
        iface.switchportMode = mode
        iface.operationalTrunk = when (mode) {
            SwitchportMode.TRUNK -> true
            SwitchportMode.ACCESS -> false
            SwitchportMode.DYNAMIC_AUTO, SwitchportMode.DYNAMIC_DESIRABLE -> iface.operationalTrunk
        }
        if (iface.isUpUp && !iface.dtpNonegotiate) {
            sendDtpOnPort(iface)
        }
        syncSpanningTree()
        onStpTopologyUpdated()
    }

    fun configureChannelGroup(port: InterfaceName, groupId: Int, mode: ChannelMode): String? {
        val iface = _interfaces[port] ?: return "% Interface not found"
        val err = etherChannel.assignMember(port, groupId, mode)
        if (err != null) return err
        iface.channelGroupId = groupId
        if (iface.isUpUp) {
            etherChannel.onMemberLinkChanged(port, isUp = true)
        }
        syncSpanningTree()
        return null
    }

    fun removeChannelGroup(port: InterfaceName) {
        val iface = _interfaces[port] ?: return
        etherChannel.removeMember(port)
        iface.channelGroupId = null
        syncSpanningTree()
    }

    fun notifyVlanDatabaseChanged() {
        if (vtpEngine.mode == VtpMode.SERVER) {
            vtpEngine.incrementRevisionOnLocalChange()
            broadcastVtpAdvertisement(excludePort = null)
        }
        syncSpanningTree()
        onStpTopologyUpdated()
    }

    fun syncSpanningTree() {
        val activeVlans = vlans.values.filter { it.active }.map { it.id }.toSet()
        stpEngine.syncActivePorts(
            engine = engine,
            activeVlans = activeVlans,
            portVlansProvider = { buildActiveLogicalPortsForStp() }
        )
        for (iface in _interfaces.values) {
            updatePortStpLedState(etherChannel.logicalInterfaceFor(iface.name))
        }
    }

    /**
     * Triggers an immediate round of control-plane convergence packets (DTP, LACP/PAgP, VTP, STP, CDP/LLDP)
     * across all currently UP links.
     */
    fun triggerControlPlaneConvergence() {
        for (iface in _interfaces.values) {
            if (!iface.isUpUp || iface.connectedLinkId == null) continue
            if (iface.isSwitchport && !iface.dtpNonegotiate) {
                sendDtpOnPort(iface)
            }
            sendDiscoveryOnInterface(iface.name)
        }
        etherChannel.sendNegotiationForAllActiveMembers { p -> _interfaces[p]?.isUpUp == true }
        broadcastVtpAdvertisement(excludePort = null)
        syncSpanningTree()
    }

    private fun sendDtpOnPort(iface: NetworkInterface) {
        if (!poweredOn || !iface.isUpUp || iface.dtpNonegotiate || !iface.isSwitchport) return
        val frame = DtpNegotiator.buildDtpFrame(iface, vtpEngine.domainName)
        transmitFrame(iface.name, frame, "DTP ${iface.switchportMode.cliLabel} out ${iface.name.shortName}")
    }

    private fun broadcastVtpAdvertisement(excludePort: InterfaceName?) {
        if (!poweredOn || vtpEngine.mode == VtpMode.OFF || vtpEngine.domainName.isEmpty()) return
        val frame = vtpEngine.buildAdvertisement(baseMac, vlans)
        for (iface in _interfaces.values) {
            if (iface.name == excludePort) continue
            if (iface.isSwitchport && iface.isUpUp && iface.operationalTrunk) {
                transmitFrame(iface.name, frame, "VTP v${vtpEngine.version} rev=${vtpEngine.revisionNumber} out ${iface.name.shortName}")
            }
        }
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

        // Routed port (`no switchport` on L3 Catalyst 3650) bypasses L2 switching
        if (!ingress.isSwitchport) {
            receiveRoutedPortFrame(ingress, frame, engine)
            return
        }

        // Control plane frames handled directly by L2 protocol engines
        when (val payload = frame.payload) {
            is CdpPacket -> {
                neighborDiscovery.recordCdp(ingressInterface, payload, engine.currentTimeMs)
                return
            }
            is LldpPacket -> {
                neighborDiscovery.recordLldp(ingressInterface, payload, engine.currentTimeMs)
                return
            }
            is DtpPacket -> {
                handleIncomingDtp(ingress, payload)
                return
            }
            is LacpPacket -> {
                if (etherChannel.handleIncomingLacp(ingressInterface, payload)) {
                    syncSpanningTree()
                }
                return
            }
            is PagpPacket -> {
                if (etherChannel.handleIncomingPagp(ingressInterface, payload)) {
                    syncSpanningTree()
                }
                return
            }
            is VtpPacket -> {
                handleIncomingVtp(ingress, payload, frame)
                return
            }
            is BpduPacket -> {
                val logicalPort = etherChannel.logicalInterfaceFor(ingressInterface)
                val activeVlans = vlans.values.filter { it.active }.map { it.id }.toSet()
                stpEngine.handleIncomingBpdu(
                    engine = engine,
                    ingressPort = logicalPort,
                    bpdu = payload,
                    activeVlans = activeVlans,
                    portVlansProvider = { buildActiveLogicalPortsForStp() }
                )
                return
            }
            else -> Unit
        }

        // Port Security check on data frames
        when (portSecurity.evaluateIngress(ingressInterface, frame.srcMac)) {
            PortSecurityDecision.PERMIT -> Unit
            PortSecurityDecision.DROP_PROTECT -> {
                ingress.counters.rxDrops++
                engine.recordTrace(
                    deviceId = id,
                    interfaceName = ingressInterface,
                    linkId = ingress.connectedLinkId,
                    action = PacketTraceAction.DROPPED,
                    layer = OsiLayer.LAYER_2_DATA_LINK,
                    summary = "Port Security (protect) dropped unauthorized MAC ${frame.srcMac.toCiscoString()}",
                    frame = frame
                )
                return
            }
            PortSecurityDecision.DROP_RESTRICT -> {
                ingress.counters.rxDrops++
                engine.recordTrace(
                    deviceId = id,
                    interfaceName = ingressInterface,
                    linkId = ingress.connectedLinkId,
                    action = PacketTraceAction.DROPPED,
                    layer = OsiLayer.LAYER_2_DATA_LINK,
                    summary = "Port Security (restrict) violation by ${frame.srcMac.toCiscoString()}",
                    frame = frame
                )
                return
            }
            PortSecurityDecision.ERR_DISABLE_SHUTDOWN -> {
                ingress.counters.rxDrops++
                engine.recordTrace(
                    deviceId = id,
                    interfaceName = ingressInterface,
                    linkId = ingress.connectedLinkId,
                    action = PacketTraceAction.DROPPED,
                    layer = OsiLayer.LAYER_2_DATA_LINK,
                    summary = "Port Security (shutdown) err-disabled ${ingressInterface.shortName} on ${frame.srcMac.toCiscoString()}",
                    frame = frame
                )
                triggerErrDisable(ingressInterface, ErrDisableReason.PORT_SECURITY)
                return
            }
        }

        // Unbundled EtherChannel member drops data until negotiation completes
        if (etherChannel.isUnbundledChannelMember(ingressInterface)) {
            ingress.counters.rxDrops++
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingressInterface,
                linkId = ingress.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_2_DATA_LINK,
                summary = "Dropped on ${ingressInterface.shortName}: EtherChannel not yet bundled",
                frame = frame
            )
            return
        }

        // Ingress 802.1Q VLAN classification
        val vlanId = classifyIngressVlan(ingress, frame)
        if (vlanId == null || vlans[vlanId]?.active != true) {
            ingress.counters.rxDrops++
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingressInterface,
                linkId = ingress.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_2_DATA_LINK,
                summary = "Dropped on ${ingressInterface.shortName}: VLAN ${vlanId?.value ?: "unknown"} disallowed or inactive",
                frame = frame
            )
            return
        }

        val logicalIngress = etherChannel.logicalInterfaceFor(ingressInterface)

        // STP ingress forwarding state enforcement (breaks physical loops!)
        if (!stpEngine.isPortForwarding(logicalIngress, vlanId)) {
            ingress.counters.rxDrops++
            engine.recordTrace(
                deviceId = id,
                interfaceName = ingressInterface,
                linkId = ingress.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_2_DATA_LINK,
                summary = "Dropped on ${ingressInterface.shortName}: STP blocking/non-forwarding for VLAN ${vlanId.value}",
                frame = frame
            )
            return
        }

        // Layer 2 Security: DHCP Snooping, Dynamic ARP Inspection (DAI), and IP Source Guard
        when (val l3Payload = frame.payload) {
            is com.mobiletracer.engine.packet.ArpPacket -> {
                val daiRes = l2Security.evaluateDai(ingressInterface, vlanId, l3Payload)
                if (!daiRes.permitted) {
                    ingress.counters.rxDrops++
                    logSyslog(
                        "SW_DAI", 4, "DHCP_SNOOPING_DENY",
                        daiRes.reason ?: "ARP denied by DAI",
                        com.mobiletracer.engine.model.NetworkEventCategory.SECURITY, ingressInterface
                    )
                    engine.recordTrace(
                        deviceId = id,
                        interfaceName = ingressInterface,
                        linkId = ingress.connectedLinkId,
                        action = PacketTraceAction.DROPPED,
                        layer = OsiLayer.LAYER_2_DATA_LINK,
                        summary = "${daiRes.feature}: ${daiRes.reason}",
                        frame = frame
                    )
                    return
                }
            }
            is com.mobiletracer.engine.packet.Ipv4Packet -> {
                val udp = l3Payload.payload as? com.mobiletracer.engine.packet.UdpPacket
                val dhcp = udp?.appPayload as? com.mobiletracer.engine.packet.DhcpPayload
                if (dhcp != null) {
                    val snoopRes = l2Security.evaluateDhcpPacket(ingressInterface, vlanId, dhcp, engine.currentTimeMs)
                    if (!snoopRes.permitted) {
                        ingress.counters.rxDrops++
                        logSyslog(
                            "DHCP_SNOOPING", 5, "DROP",
                            snoopRes.reason ?: "DHCP server packet dropped on untrusted port",
                            com.mobiletracer.engine.model.NetworkEventCategory.SECURITY, ingressInterface
                        )
                        engine.recordTrace(
                            deviceId = id,
                            interfaceName = ingressInterface,
                            linkId = ingress.connectedLinkId,
                            action = PacketTraceAction.DROPPED,
                            layer = OsiLayer.LAYER_2_DATA_LINK,
                            summary = "${snoopRes.feature}: ${snoopRes.reason}",
                            frame = frame
                        )
                        return
                    }
                    // Legitimate DHCP ACK from trusted port -> learn snooping binding on client's MAC port!
                    if (dhcp.messageType == com.mobiletracer.engine.packet.DhcpMessageType.ACK) {
                        val clientPort = macTable.lookup(vlanId, dhcp.clientMac)?.port
                        if (clientPort != null) {
                            l2Security.recordBindingFromAck(clientPort, vlanId, dhcp, engine.currentTimeMs)
                        }
                    }
                } else {
                    val ipsgRes = l2Security.evaluateIpSourceGuard(ingressInterface, vlanId, frame, l3Payload)
                    if (!ipsgRes.permitted) {
                        ingress.counters.rxDrops++
                        logSyslog(
                            "IP_SOURCE_GUARD", 4, "DROP",
                            ipsgRes.reason ?: "IP Source Guard violation",
                            com.mobiletracer.engine.model.NetworkEventCategory.SECURITY, ingressInterface
                        )
                        engine.recordTrace(
                            deviceId = id,
                            interfaceName = ingressInterface,
                            linkId = ingress.connectedLinkId,
                            action = PacketTraceAction.DROPPED,
                            layer = OsiLayer.LAYER_2_DATA_LINK,
                            summary = "${ipsgRes.feature}: ${ipsgRes.reason}",
                            frame = frame
                        )
                        return
                    }
                }
            }
            else -> Unit
        }

        // Evict aged CAM entries & learn source MAC on logical ingress port
        macTable.evictAgedEntries(engine.currentTimeMs)
        val learnOutcome = macTable.learn(
            vlanId = vlanId,
            macAddress = frame.srcMac,
            port = logicalIngress,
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

        // Allow L3 Multilayer Switch SVI to intercept frames addressed to SVI MAC / broadcast ARP
        val consumedBySvi = handleSviIngress(vlanId, logicalIngress, frame, engine)
        if (consumedBySvi) return

        // L2 forwarding decision
        forwardInVlan(
            vlanId = vlanId,
            logicalIngress = logicalIngress,
            frame = frame,
            engine = engine
        )
    }

    protected open fun receiveRoutedPortFrame(
        ingress: NetworkInterface,
        frame: EthernetFrame,
        engine: SimulationEngine
    ) {
        ingress.counters.rxDrops++
    }

    protected open fun handleSviIngress(
        vlanId: VlanId,
        logicalIngress: InterfaceName,
        frame: EthernetFrame,
        engine: SimulationEngine
    ): Boolean = false

    protected open fun onStpTopologyUpdated() {}

    protected fun forwardInVlan(
        vlanId: VlanId,
        logicalIngress: InterfaceName?,
        frame: EthernetFrame,
        engine: SimulationEngine
    ) {
        if (frame.dstMac.isBroadcast || frame.dstMac.isMulticast) {
            floodFrame(
                logicalIngress = logicalIngress,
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
                logicalIngress = logicalIngress,
                vlanId = vlanId,
                frame = frame,
                engine = engine,
                reason = "Unknown unicast flood (${frame.dstMac.toCiscoString()})"
            )
            return
        }

        if (entry.port == logicalIngress) {
            engine.recordTrace(
                deviceId = id,
                interfaceName = logicalIngress,
                linkId = _interfaces[logicalIngress]?.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_2_DATA_LINK,
                summary = "Filtered frame: dst MAC ${frame.dstMac.toCiscoString()} resides on ingress port ${logicalIngress?.shortName}",
                frame = frame
            )
            return
        }

        if (!stpEngine.isPortForwarding(entry.port, vlanId)) {
            engine.recordTrace(
                deviceId = id,
                interfaceName = entry.port,
                linkId = null,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_2_DATA_LINK,
                summary = "Dropped unicast forward: STP non-forwarding on ${entry.port.shortName} VLAN ${vlanId.value}",
                frame = frame
            )
            return
        }

        val physPort = etherChannel.resolveEgressPhysicalPort(entry.port, frame.srcMac, frame.dstMac)
        val egress = physPort?.let { _interfaces[it] }
        if (egress == null || !egress.isUpUp || !egress.isSwitchport || !portCarriesVlan(egress, vlanId)) {
            engine.recordTrace(
                deviceId = id,
                interfaceName = entry.port,
                linkId = egress?.connectedLinkId,
                action = PacketTraceAction.DROPPED,
                layer = OsiLayer.LAYER_2_DATA_LINK,
                summary = "Dropped unicast forward: egress ${entry.port.shortName} down or VLAN ${vlanId.value} disallowed",
                frame = frame
            )
            return
        }

        val egressFrame = prepareEgressFrame(egress, vlanId, frame)
        engine.recordTrace(
            deviceId = id,
            interfaceName = egress.name,
            linkId = egress.connectedLinkId,
            action = PacketTraceAction.FORWARDED,
            layer = OsiLayer.LAYER_2_DATA_LINK,
            summary = "Forwarded unicast ${frame.dstMac.toCiscoString()} out ${egress.name.shortName} (VLAN ${vlanId.value})",
            frame = egressFrame
        )
        transmitFrame(
            egressInterface = egress.name,
            frame = egressFrame,
            traceSummary = "Switch forward out ${egress.name.shortName} (VLAN ${vlanId.value})"
        )
    }

    private fun floodFrame(
        logicalIngress: InterfaceName?,
        vlanId: VlanId,
        frame: EthernetFrame,
        engine: SimulationEngine,
        reason: String
    ) {
        val visitedLogical = mutableSetOf<InterfaceName>()
        if (logicalIngress != null) visitedLogical.add(logicalIngress)

        for (candidate in _interfaces.values) {
            if (!candidate.isSwitchport || !candidate.isUpUp) continue
            if (etherChannel.isUnbundledChannelMember(candidate.name)) continue
            val logicalPort = etherChannel.logicalInterfaceFor(candidate.name)
            if (!visitedLogical.add(logicalPort)) continue
            if (!stpEngine.isPortForwarding(logicalPort, vlanId)) continue

            val physPort = etherChannel.resolveEgressPhysicalPort(logicalPort, frame.srcMac, frame.dstMac)
                ?: continue
            val egress = _interfaces[physPort] ?: continue
            if (!egress.isUpUp || !portCarriesVlan(egress, vlanId)) continue

            val egressFrame = prepareEgressFrame(egress, vlanId, frame)
            engine.recordTrace(
                deviceId = id,
                interfaceName = egress.name,
                linkId = egress.connectedLinkId,
                action = PacketTraceAction.FLOODED,
                layer = OsiLayer.LAYER_2_DATA_LINK,
                summary = "$reason out ${egress.name.shortName} (VLAN ${vlanId.value})",
                frame = egressFrame
            )
            transmitFrame(
                egressInterface = egress.name,
                frame = egressFrame,
                traceSummary = "$reason out ${egress.name.shortName} (VLAN ${vlanId.value})"
            )
        }
    }

    private fun classifyIngressVlan(ingress: NetworkInterface, frame: EthernetFrame): VlanId? {
        return if (ingress.operationalTrunk) {
            val vlan = frame.dot1qTag?.vlanId ?: ingress.trunkNativeVlan
            if (ingress.isVlanAllowedOnTrunk(vlan)) vlan else null
        } else {
            val tag = frame.dot1qTag
            when {
                tag == null -> ingress.accessVlan
                ingress.voiceVlan != null && tag.vlanId == ingress.voiceVlan -> ingress.voiceVlan
                else -> null
            }
        }
    }

    private fun portCarriesVlan(port: NetworkInterface, vlanId: VlanId): Boolean =
        if (port.operationalTrunk) {
            port.isVlanAllowedOnTrunk(vlanId)
        } else {
            port.accessVlan == vlanId || port.voiceVlan == vlanId
        }

    private fun prepareEgressFrame(egress: NetworkInterface, vlanId: VlanId, original: EthernetFrame): EthernetFrame {
        return if (egress.operationalTrunk) {
            if (vlanId == egress.trunkNativeVlan) {
                original.copy(dot1qTag = null)
            } else {
                original.copy(dot1qTag = Dot1QTag(vlanId = vlanId))
            }
        } else {
            original.copy(dot1qTag = null)
        }
    }

    private fun handleIncomingDtp(ingress: NetworkInterface, dtp: DtpPacket) {
        if (ingress.dtpNonegotiate) return
        val peerMode = DtpNegotiator.parsePeerMode(dtp.adminMode) ?: return
        val newTrunk = DtpNegotiator.shouldOperateAsTrunk(ingress.switchportMode, peerMode)
        val changed = ingress.operationalTrunk != newTrunk
        ingress.operationalTrunk = newTrunk
        if (changed) {
            sendDtpOnPort(ingress)
            syncSpanningTree()
            onStpTopologyUpdated()
        }
    }

    private fun handleIncomingVtp(ingress: NetworkInterface, vtp: VtpPacket, originalFrame: EthernetFrame) {
        if (!ingress.operationalTrunk) return
        val (shouldForward, updated) = vtpEngine.processIncoming(vtp, vlans)
        if (shouldForward) {
            if (vtpEngine.mode == VtpMode.TRANSPARENT) {
                for (other in _interfaces.values) {
                    if (other.name != ingress.name && other.isSwitchport && other.isUpUp && other.operationalTrunk) {
                        transmitFrame(other.name, originalFrame, "VTP transparent relay out ${other.name.shortName}")
                    }
                }
            } else if (updated) {
                broadcastVtpAdvertisement(excludePort = ingress.name)
                syncSpanningTree()
                onStpTopologyUpdated()
            }
        }
    }

    private fun buildActiveLogicalPortsForStp(): Map<InterfaceName, Pair<Set<VlanId>, LinkSpeed>> {
        val result = linkedMapOf<InterfaceName, Pair<Set<VlanId>, LinkSpeed>>()
        val activeVlans = vlans.values.filter { it.active }.map { it.id }.toSet()

        for (iface in _interfaces.values) {
            if (!iface.isSwitchport || !iface.isUpUp || iface.connectedLinkId == null) continue
            if (etherChannel.isUnbundledChannelMember(iface.name)) continue
            val logical = etherChannel.logicalInterfaceFor(iface.name)
            val carriedVlans = if (iface.operationalTrunk) {
                activeVlans.filter { iface.isVlanAllowedOnTrunk(it) }.toSet()
            } else {
                setOfNotNull(iface.accessVlan.takeIf { it in activeVlans }, iface.voiceVlan?.takeIf { it in activeVlans })
            }
            if (carriedVlans.isEmpty()) continue

            val existing = result[logical]
            if (existing == null) {
                // Bundled Port-channel with 2+ 100Mbps links achieves aggregate Gigabit cost (4 instead of 19)
                val speed = if (logical.type == InterfaceType.PORT_CHANNEL) {
                    val members = etherChannel.groupForPort(iface.name)?.bundledMembers?.size ?: 1
                    if (members >= 2 && iface.operationalSpeed == LinkSpeed.MBPS_100) LinkSpeed.MBPS_1000 else iface.operationalSpeed
                } else {
                    iface.operationalSpeed
                }
                result[logical] = carriedVlans to speed
            } else {
                result[logical] = (existing.first + carriedVlans) to maxOf(existing.second, iface.operationalSpeed, compareBy { it.mbps })
            }
        }
        return result
    }

    private fun physicalPortsForLogical(logicalPort: InterfaceName): List<InterfaceName> {
        if (logicalPort.type != InterfaceType.PORT_CHANNEL) return listOf(logicalPort)
        val grpId = logicalPort.slotPort.toIntOrNull() ?: return emptyList()
        return etherChannel.groups[grpId]?.memberModes?.keys?.toList().orEmpty()
    }

    private fun updatePortStpLedState(logicalPort: InterfaceName) {
        val blocking = stpEngine.isPortBlockingOrTransitioningAnyVlan(logicalPort)
        for (phys in physicalPortsForLogical(logicalPort)) {
            _interfaces[phys]?.stpBlockingOrTransitioning = blocking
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
        val iface = _interfaces[interfaceName] ?: return
        etherChannel.onMemberLinkChanged(interfaceName, isNowUp)
        if (!isNowUp) {
            macTable.clearDynamicForInterface(interfaceName)
            portSecurity.clearDynamicOnLinkDown(interfaceName)
            neighborDiscovery.removeInterface(interfaceName)
            if (iface.switchportMode == SwitchportMode.DYNAMIC_AUTO ||
                iface.switchportMode == SwitchportMode.DYNAMIC_DESIRABLE
            ) {
                iface.operationalTrunk = false
            }
            iface.stpBlockingOrTransitioning = false
        } else {
            if (iface.switchportMode == SwitchportMode.TRUNK) {
                iface.operationalTrunk = true
            }
            if (iface.isSwitchport && !iface.dtpNonegotiate) {
                sendDtpOnPort(iface)
            }
            sendDiscoveryOnInterface(interfaceName)
            if (iface.operationalTrunk) {
                broadcastVtpAdvertisement(excludePort = null)
            }
        }
        syncSpanningTree()
        onStpTopologyUpdated()
    }

    override fun onPowerOff() {
        agingTimerHandle?.cancel()
        agingTimerHandle = null
        stpEngine.stopAllTimers()
        macTable.clearDynamic()
        neighborDiscovery.clear()
    }

    fun formatShowInterfacesTrunk(): String = buildString {
        val trunks = _interfaces.values
            .filter { it.isSwitchport && it.operationalTrunk && it.isUpUp }
            .sortedBy { it.name }
        if (trunks.isEmpty()) {
            appendLine("No active trunk ports.")
            return@buildString
        }
        appendLine("Port        Mode             Encapsulation  Status        Native vlan")
        for (t in trunks) {
            val modeStr = when (t.switchportMode) {
                SwitchportMode.TRUNK -> "on"
                SwitchportMode.DYNAMIC_DESIRABLE -> "desirable"
                SwitchportMode.DYNAMIC_AUTO -> "auto"
                SwitchportMode.ACCESS -> "off"
            }
            appendLine("${t.name.shortName.padEnd(11)} ${modeStr.padEnd(16)} 802.1q         trunking      ${t.trunkNativeVlan.value}")
        }
        appendLine()
        appendLine("Port        Vlans allowed on trunk")
        for (t in trunks) {
            appendLine("${t.name.shortName.padEnd(11)} ${VlanListParser.formatCompact(t.allowedTrunkVlans)}")
        }
    }.trimEnd()

    override fun appendDeviceSpecificGlobalConfig(builder: StringBuilder) {
        if (stpEngine.mode != StpMode.RAPID_PVST) {
            builder.appendLine("spanning-tree mode ${stpEngine.mode.cliKeyword}")
        } else {
            builder.appendLine("spanning-tree mode rapid-pvst")
        }
        for ((vid, prio) in stpEngine.configuredPriorities.entries.sortedBy { it.key }) {
            builder.appendLine("spanning-tree vlan $vid priority $prio")
        }
        if (vtpEngine.domainName.isNotEmpty()) {
            builder.appendLine("vtp domain ${vtpEngine.domainName}")
        }
        if (vtpEngine.mode != VtpMode.SERVER) {
            builder.appendLine("vtp mode ${vtpEngine.mode.displayName.lowercase()}")
        }
        if (vtpEngine.version != 2) {
            builder.appendLine("vtp version ${vtpEngine.version}")
        }
        if (macTable.agingTimeMs != MacAddressTable.DEFAULT_AGING_TIME_MS) {
            builder.appendLine("mac address-table aging-time ${macTable.agingTimeMs / 1000L}")
        }
        val staticMacs = macTable.allEntries().filter { it.type == MacEntryType.STATIC }
        for (entry in staticMacs) {
            builder.appendLine(
                "mac address-table static ${entry.macAddress.toCiscoString()} vlan ${entry.vlanId.value} interface ${entry.port.canonical}"
            )
        }
        if (l2Security.dhcpSnoopingEnabled) {
            builder.appendLine("ip dhcp snooping")
        }
        if (l2Security.dhcpSnoopingVlans.isNotEmpty()) {
            builder.appendLine("ip dhcp snooping vlan ${l2Security.dhcpSnoopingVlans.sortedBy { it.value }.joinToString(",") { it.value.toString() }}")
        }
        if (l2Security.daiEnabledVlans.isNotEmpty()) {
            builder.appendLine("ip arp inspection vlan ${l2Security.daiEnabledVlans.sortedBy { it.value }.joinToString(",") { it.value.toString() }}")
        }
    }

    override fun appendDeviceSpecificInterfaceConfig(builder: StringBuilder, iface: NetworkInterface) {
        if (iface.name in l2Security.dhcpSnoopingTrustedPorts) builder.appendLine(" ip dhcp snooping trust")
        if (iface.name in l2Security.daiTrustedPorts) builder.appendLine(" ip arp inspection trust")
        if (iface.name in l2Security.ipSourceGuardPorts) builder.appendLine(" ip verify source")
        val stpCfg = stpEngine.portConfigs[iface.name]
        if (stpCfg != null) {
            if (stpCfg.portFast) builder.appendLine(" spanning-tree portfast")
            if (stpCfg.bpduGuard) builder.appendLine(" spanning-tree bpduguard enable")
            if (stpCfg.rootGuard) builder.appendLine(" spanning-tree guard root")
            if (stpCfg.customCost != null) builder.appendLine(" spanning-tree cost ${stpCfg.customCost}")
        }
        val grp = etherChannel.groupForPort(iface.name)
        val chMode = grp?.memberModes?.get(iface.name)
        if (grp != null && chMode != null) {
            builder.appendLine(" channel-group ${grp.groupId} mode ${chMode.cliKeyword}")
        }
        val ps = portSecurity.configs[iface.name]
        if (ps != null && ps.enabled) {
            builder.appendLine(" switchport port-security")
            if (ps.maxMacAddresses != 1) {
                builder.appendLine(" switchport port-security maximum ${ps.maxMacAddresses}")
            }
            if (ps.violationMode != com.mobiletracer.engine.l2.PortSecurityViolationMode.SHUTDOWN) {
                builder.appendLine(" switchport port-security violation ${ps.violationMode.cliKeyword}")
            }
            if (ps.stickyEnabled) {
                builder.appendLine(" switchport port-security mac-address sticky")
            }
            for (mac in ps.staticMacs) {
                builder.appendLine(" switchport port-security mac-address ${mac.toCiscoString()}")
            }
            for (mac in ps.stickyMacs) {
                builder.appendLine(" switchport port-security mac-address sticky ${mac.toCiscoString()}")
            }
        }
    }

    override fun resetRunningStateToDefaults() {
        agingTimerHandle?.cancel()
        agingTimerHandle = null
        macTable.clearAll()
        macTable.agingTimeMs = MacAddressTable.DEFAULT_AGING_TIME_MS
        stpEngine.reset()
        etherChannel.reset()
        portSecurity.reset()
        l2Security.clear()
        vtpEngine.mode = VtpMode.SERVER
        vtpEngine.version = 2
        vtpEngine.setDomain("")
        vtpEngine.password = null
        neighborDiscovery.clear()
        neighborDiscovery.cdpEnabled = true
        neighborDiscovery.lldpEnabled = false
        errDisableRecoveryCauses.clear()
        errDisableRecoveryIntervalMs = 300_000L
        for (iface in _interfaces.values) {
            iface.isSwitchport = iface.name.type != InterfaceType.VLAN
            iface.switchportMode = SwitchportMode.DYNAMIC_AUTO
            iface.operationalTrunk = false
            iface.trunkNativeVlan = VlanId.DEFAULT
            iface.voiceVlan = null
            iface.dtpNonegotiate = false
            iface.allowedTrunkVlans = null
            iface.channelGroupId = null
            iface.errDisableReason = null
            iface.stpBlockingOrTransitioning = false
        }
        super.resetRunningStateToDefaults()
    }
}
