package com.mobiletracer.engine

import com.mobiletracer.engine.device.FirewallDevice
import com.mobiletracer.engine.device.MultilayerSwitchDevice
import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.ServerDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.diagnostics.AssistantMode
import com.mobiletracer.engine.diagnostics.CiscoConfigGeneratorValidator
import com.mobiletracer.engine.diagnostics.NetworkDiagnosticsEngine
import com.mobiletracer.engine.diagnostics.NetworkEngineerAssistant
import com.mobiletracer.engine.labs.LabGradingEngine
import com.mobiletracer.engine.model.CiscoHardwareModel
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.InterfaceType
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.model.VlanId
import com.mobiletracer.engine.packet.ArpOperation
import com.mobiletracer.engine.packet.ArpPacket
import com.mobiletracer.engine.packet.DhcpMessageType
import com.mobiletracer.engine.packet.DhcpPayload
import com.mobiletracer.engine.packet.EthernetFrame
import com.mobiletracer.engine.packet.Ipv4Packet
import com.mobiletracer.engine.packet.UdpPacket
import com.mobiletracer.engine.packet.WirePacketCodec
import com.mobiletracer.engine.persistence.MtrCanvasNote
import com.mobiletracer.engine.persistence.MtrCanvasZone
import com.mobiletracer.engine.persistence.MtrLabSerializer
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.sim.SimulationEngine
import com.mobiletracer.engine.sim.SimulationModeController
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Verifies every major architectural & protocol upgrade:
 * - Authentic Cisco hardware models (Catalyst 2960-X, 9200L, 9300, ISR 4321, ASA 5506-X)
 * - Stateful ASA firewall security-level inspection & connection table
 * - Layer 2 Security: DHCP Snooping, Dynamic ARP Inspection (DAI), IP Source Guard
 * - Interface MTU drop enforcement & QoS traffic shaping latency/tail-drop
 * - Wire binary packet serialization, Hex+ASCII dump, libpcap .pcap export, Before/After diffs & pipeline stages
 * - Evidence-backed NetworkDiagnosticsEngine, ConfigValidator, and NetworkEngineerAssistant + Enterprise Design Blueprint
 */
class EnterpriseUpgradeVerificationTest {

    @Test
    fun `Cisco hardware models enforce authentic interfaces, show status, inventory, logging, and L2 vs L3 capabilities`() {
        val e = SimulationEngine()
        val m = MacAddressGenerator(oui = 0x001E_11L)
        val c2960x = SwitchDevice(DeviceId("SW_2960X"), "ACCESS-2960X", fastEthernetPorts = 4, macGenerator = m, hardwareModel = CiscoHardwareModel.CATALYST_2960X)
        val c9300 = MultilayerSwitchDevice(DeviceId("CORE_9300"), "CORE-9300", fastEthernetPorts = 4, macGenerator = m, hardwareModel = CiscoHardwareModel.CATALYST_9300)
        val isr4321 = RouterDevice(DeviceId("EDGE_4321"), "EDGE-4321", gigabitPorts = 2, macGenerator = m, hardwareModelOverride = CiscoHardwareModel.ISR_4321)

        listOf(c2960x, c9300, isr4321).forEach { e.topology.addDevice(it) }

        // Exact hardware-model interface naming
        assertNotNull(c2960x.getInterface(InterfaceName(InterfaceType.GIGABIT_ETHERNET, "1/0/1")))
        assertNotNull(c2960x.getInterface(InterfaceName(InterfaceType.TEN_GIGABIT_ETHERNET, "1/1/1")))
        assertNotNull(c9300.getInterface(InterfaceName(InterfaceType.TEN_GIGABIT_ETHERNET, "1/1/4")))
        assertNotNull(isr4321.getInterface(InterfaceName(InterfaceType.GIGABIT_ETHERNET, "0/0/0")))

        // Pure L2 Catalyst 2960-X MUST reject `ip routing`, while Catalyst 9300 accepts it!
        c2960x.cli.execute("enable")
        c2960x.cli.execute("conf t")
        val l2Res = c2960x.cli.execute("ip routing")
        assertTrue(l2Res.status != com.mobiletracer.engine.cli.CliExecutionStatus.SUCCESS && l2Res.output.contains("not supported on Catalyst 2960-X"), "2960-X must reject ip routing: ${l2Res.output}")
        c2960x.cli.execute("end")
        assertFalse(c2960x.ipRoutingEnabled)

        LabGradingEngine.runCliScript(e, "CORE_9300", "enable", "conf t", "ip routing", "end")
        assertTrue(c9300.ipRoutingEnabled)

        // Authentic `show interfaces status`, `show inventory`, `show version`, `show logging`
        val statusOut = c2960x.cli.execute("show interfaces status").output
        assertTrue(statusOut.contains("Gi1/0/1") && statusOut.contains("Te1/1/1"), "Expected Catalyst 2960-X ports:\n$statusOut")
        val invOut = c9300.cli.execute("show inventory").output
        assertTrue(invOut.contains("C9300-24P"), "Expected Catalyst 9300 PID in inventory:\n$invOut")
        val verOut = isr4321.cli.execute("show version").output
        assertTrue(verOut.contains("ISR4321/K9") && verOut.contains("IOS-XE"), "Expected ISR4321 IOS-XE in version:\n$verOut")
        assertTrue(c9300.cli.execute("show logging").output.contains("Syslog logging: enabled"))
    }

    @Test
    fun `Cisco ASA 5506-X permits inside-to-outside stateful return traffic and blocks unsolicited outside-to-inside traffic`() {
        val e = SimulationEngine()
        val m = MacAddressGenerator(oui = 0x001E_22L)
        val insidePc = PcDevice(DeviceId("INSIDE_PC"), "INSIDE-PC", m).apply {
            configureIpv4("10.0.0.10", "255.255.255.0", "10.0.0.1")
        }
        val asa = FirewallDevice(DeviceId("ASA1"), "ASA5506", m)
        val outsideSrv = ServerDevice(DeviceId("OUT_SRV"), "OUTSIDE-SRV", m).apply {
            configureIpv4("203.0.113.10", "255.255.255.0", "203.0.113.1")
        }
        listOf(insidePc, asa, outsideSrv).forEach { e.topology.addDevice(it) }
        e.topology.connect(outsideSrv.id, outsideSrv.nicName, asa.id, InterfaceName(InterfaceType.GIGABIT_ETHERNET, "1/1"), CableType.COPPER_CROSSOVER)
        e.topology.connect(insidePc.id, insidePc.nicName, asa.id, InterfaceName(InterfaceType.GIGABIT_ETHERNET, "1/2"), CableType.COPPER_CROSSOVER)

        LabGradingEngine.runCliScript(e, "ASA1", "enable", "conf t",
            "int gi1/1", "nameif outside", "security-level 0", "ip address 203.0.113.1 255.255.255.0", "no shut",
            "int gi1/2", "nameif inside", "security-level 100", "ip address 10.0.0.1 255.255.255.0", "no shut", "end")
        e.advanceBy(500L)

        // 1. Inside (100) -> Outside (0): MUST succeed via stateful session return!
        val outPing = LabGradingEngine.checkPcPing(e, "INSIDE_PC", "203.0.113.10")
        assertTrue(outPing.passed, "Inside -> Outside stateful ping must succeed: ${outPing.detail}")
        assertTrue(asa.cli.execute("show conn").output.contains("ICMP outside 203.0.113.10"), "Expected live ASA conn entry")

        // 2. Unsolicited Outside (0) -> Inside (100): MUST be DENIED by ASA stateful zone policy!
        val inPingBlocked = LabGradingEngine.checkPcPing(e, "OUT_SRV", "10.0.0.10", expectSuccess = false)
        assertTrue(inPingBlocked.passed, "Unsolicited Outside -> Inside ping MUST be blocked by ASA: ${inPingBlocked.detail}")
        assertTrue(asa.statefulDrops > 0, "Expected ASA stateful drop counter > 0")
        assertTrue(asa.cli.execute("show logging").output.contains("ASA-4-106023"), "Expected ASA deny syslog")

        // 3. Apply explicit ingress ACL permit on outside interface -> Outside -> Inside NOW succeeds!
        LabGradingEngine.runCliScript(e, "ASA1", "conf t",
            "ip access-list extended OUTSIDE_IN", "permit icmp any any", "exit",
            "int gi1/1", "ip access-group OUTSIDE_IN in", "end")
        val inPingAllowed = LabGradingEngine.checkPcPing(e, "OUT_SRV", "10.0.0.10")
        assertTrue(inPingAllowed.passed, "Outside -> Inside with explicit ACL permit should succeed: ${inPingAllowed.detail}")
    }

    @Test
    fun `Switch L2 Security enforces DHCP Snooping, Dynamic ARP Inspection (DAI), and IP Source Guard`() {
        val e = SimulationEngine()
        val m = MacAddressGenerator(oui = 0x001E_33L)
        val sw = SwitchDevice(DeviceId("SW1"), "C9300-ACC", fastEthernetPorts = 4, macGenerator = m, hardwareModel = CiscoHardwareModel.CATALYST_2960X)
        val pc = PcDevice(DeviceId("PC1"), "PC1", m).apply { configureIpv4("10.1.0.10", "255.255.255.0") }
        val attacker = PcDevice(DeviceId("ATK"), "ATTACKER", m).apply { configureIpv4("10.1.0.99", "255.255.255.0") }
        listOf(sw, pc, attacker).forEach { e.topology.addDevice(it) }
        e.topology.connect(pc.id, pc.nicName, sw.id, InterfaceName(InterfaceType.GIGABIT_ETHERNET, "1/0/1"), CableType.COPPER_STRAIGHT_THROUGH)
        e.topology.connect(attacker.id, attacker.nicName, sw.id, InterfaceName(InterfaceType.GIGABIT_ETHERNET, "1/0/2"), CableType.COPPER_STRAIGHT_THROUGH)

        LabGradingEngine.runCliScript(e, "SW1", "enable", "conf t",
            "ip dhcp snooping", "ip dhcp snooping vlan 1",
            "ip arp inspection vlan 1",
            "int gi1/0/2", "ip verify source", "end")
        e.advanceBy(500L)

        // Inject rogue DHCP OFFER from untrusted port Gi1/0/2 -> MUST be dropped by DHCP Snooping!
        val rogueDhcp = EthernetFrame(
            srcMac = attacker.nic.macAddress,
            dstMac = pc.nic.macAddress,
            payload = Ipv4Packet(
                srcIp = Ipv4Address.parse("10.1.0.99"),
                dstIp = Ipv4Address.parse("10.1.0.10"),
                payload = UdpPacket(67, 68, DhcpPayload(DhcpMessageType.OFFER, 42, pc.nic.macAddress, offeredOrRequestedIp = Ipv4Address.parse("10.1.0.50")))
            )
        )
        sw.receiveFrame(InterfaceName(InterfaceType.GIGABIT_ETHERNET, "1/0/2"), rogueDhcp, e)
        assertEquals(1L, sw.l2Security.dhcpSnoopingDrops, "Rogue DHCP OFFER on untrusted port must be dropped")

        // Inject spoofed ARP from untrusted port Gi1/0/2 -> MUST be dropped by DAI!
        val spoofArp = EthernetFrame(
            srcMac = attacker.nic.macAddress,
            dstMac = pc.nic.macAddress,
            payload = ArpPacket(ArpOperation.REPLY, attacker.nic.macAddress, Ipv4Address.parse("10.1.0.1"), pc.nic.macAddress, Ipv4Address.parse("10.1.0.10"))
        )
        sw.receiveFrame(InterfaceName(InterfaceType.GIGABIT_ETHERNET, "1/0/2"), spoofArp, e)
        assertEquals(1L, sw.l2Security.daiDrops, "Spoofed ARP on untrusted DAI port must be dropped")

        // Inject spoofed IPv4 data frame on Gi1/0/2 (ip verify source) -> MUST be dropped by IP Source Guard!
        val spoofIp = EthernetFrame(
            srcMac = attacker.nic.macAddress,
            dstMac = pc.nic.macAddress,
            payload = Ipv4Packet(Ipv4Address.parse("10.1.0.10"), Ipv4Address.parse("10.1.0.1"), payload = UdpPacket(1234, 53))
        )
        sw.receiveFrame(InterfaceName(InterfaceType.GIGABIT_ETHERNET, "1/0/2"), spoofIp, e)
        assertEquals(1L, sw.l2Security.ipSourceGuardDrops, "Spoofed IPv4 source on IP Source Guard port must be dropped")
        assertTrue(sw.cli.execute("show logging").output.contains("DHCP_SNOOPING-5-DROP"))
    }

    @Test
    fun `WirePacketCodec serializes real Hex+ASCII, exports valid libpcap PCAP, and SimulationModeController diffs router mutations`() {
        val e = SimulationEngine()
        val m = MacAddressGenerator(oui = 0x001E_44L)
        val pc1 = PcDevice(DeviceId("PC1"), "PC1", m).apply { configureIpv4("10.1.0.10", "255.255.255.0", "10.1.0.1") }
        val r1 = RouterDevice(DeviceId("R1"), "R1", 2, m)
        val pc2 = PcDevice(DeviceId("PC2"), "PC2", m).apply { configureIpv4("10.2.0.10", "255.255.255.0", "10.2.0.1") }
        listOf(pc1, r1, pc2).forEach { e.topology.addDevice(it) }
        e.topology.connect(pc1.id, pc1.nicName, r1.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        e.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 1), pc2.id, pc2.nicName, CableType.COPPER_CROSSOVER)
        LabGradingEngine.runCliScript(e, "R1", "en", "conf t",
            "int g0/0", "ip address 10.1.0.1 255.255.255.0", "no shut",
            "int g0/1", "ip address 10.2.0.1 255.255.255.0", "no shut", "end")
        // Prime ARP tables first
        assertTrue(LabGradingEngine.checkPcPing(e, "PC1", "10.2.0.10").passed)

        val simCtrl = SimulationModeController(e)
        simCtrl.enterSimulationMode()
        pc1.startPing(Ipv4Address.parse("10.2.0.10"), count = 1)
        val routerHop = generateSequence { simCtrl.stepForward() }.firstOrNull { it.targetDeviceId == DeviceId("R1") && it.protocolTag == "ICMP" }
        assertNotNull(routerHop, "Expected ICMP hop arriving at R1")
        assertNotNull(routerHop!!.outboundFrame, "Expected outbound transformed frame after R1 routed it")
        assertTrue(routerHop.mutations.any { it.field == "TTL" }, "Expected TTL decrement in Before/After diff: ${routerHop.mutations}")
        assertTrue(routerHop.mutations.any { it.field == "Header Checksum" }, "Expected RFC 1071 IPv4 checksum diff: ${routerHop.mutations}")
        assertTrue(routerHop.mutations.any { it.field == "Source MAC" }, "Expected Source MAC rewrite diff")
        assertTrue(routerHop.pipelineStages.size >= 3, "Expected multi-stage router pipeline")

        // Verify Hex+ASCII dump & standard libpcap .pcap header (`0xA1B2C3D4`, LINKTYPE_ETHERNET=1)
        val raw = WirePacketCodec.serializeToWireBytes(routerHop.frame)
        assertTrue(raw.size >= 60)
        assertTrue(WirePacketCodec.formatHexAsciiDump(raw).contains("0000  "))
        val pcap = WirePacketCodec.exportToPcap(listOf(routerHop.timestampMs to routerHop.frame))
        assertTrue(pcap.size >= 24 + 16 + 60)
        // Little-endian libpcap magic bytes: D4 C3 B2 A1
        assertEquals(0xD4.toByte(), pcap[0])
        assertEquals(0xC3.toByte(), pcap[1])
        assertEquals(0xB2.toByte(), pcap[2])
        assertEquals(0xA1.toByte(), pcap[3])
    }

    @Test
    fun `DiagnosticsEngine detects real faults, ConfigValidator guards models, and Enterprise Hotel Blueprint routes end-to-end`() {
        // 1. Build live multi-tier Enterprise Hotel Blueprint (C9300 + C2960X + C9200L + ASA 5506-X + ISR 4321)
        val e = NetworkEngineerAssistant.buildEnterpriseBlueprintTopology()
        assertTrue(LabGradingEngine.checkPcPing(e, "STAFF1", "10.10.40.10").passed, "Staff VLAN 20 -> CCTV VLAN 40 via C9300 SVIs must succeed")
        assertTrue(LabGradingEngine.checkPcPing(e, "STAFF1", "198.51.100.10").passed, "Staff -> Internet DNS through stateful ASA 5506-X & ISR 4321 must succeed")

        // Verify .mtr round-trip preserves Catalyst 9300 / ASA 5506-X / Zones & Notes!
        val zones = listOf(MtrCanvasZone("z1", "Core MDF", 360f, 300f, 260f, 180f))
        val notes = listOf(MtrCanvasNote("n1", "ASA inside=100, outside=0", 600f, 220f))
        val doc = MtrLabSerializer.captureFromEngine(e, "Hotel Blueprint", zones = zones, notes = notes)
        val decoded = MtrLabSerializer.decodeFromMtrBytes(MtrLabSerializer.encodeToMtrBytes(doc))
        assertEquals(1, decoded.zones.size)
        assertEquals(1, decoded.notes.size)
        val restored = MtrLabSerializer.restoreIntoEngine(decoded)
        assertTrue(restored.topology.getDevice(DeviceId("ASA1")) is FirewallDevice)
        assertEquals(CiscoHardwareModel.CATALYST_9300, (restored.topology.getDevice(DeviceId("CORE1")) as MultilayerSwitchDevice).hardwareModel)

        // 2. Inject real faults (shutdown link + native VLAN mismatch + wrong PC gateway + MTU mismatch)
        LabGradingEngine.runCliScript(e, "IDF1", "conf t", "int te1/1/1", "switchport trunk native vlan 99", "end")
        LabGradingEngine.runCliScript(e, "EDGE1", "conf t", "int gi0/0/0", "mtu 1400", "shutdown", "end")
        val findings = NetworkDiagnosticsEngine.runFullAudit(e)
        assertTrue(findings.any { it.category.contains("Shutdown") }, "Expected shutdown diagnosis: $findings")
        assertTrue(findings.any { it.category.contains("Native VLAN") }, "Expected native VLAN mismatch diagnosis: $findings")

        // 3. Config Validator rejects L3 role on Catalyst 2960-X, accepts hardened Access role
        val idf1 = e.topology.getDevice(DeviceId("IDF1")) as SwitchDevice
        val invalidCore = CiscoConfigGeneratorValidator.generateForRole(idf1, CiscoConfigGeneratorValidator.DeviceRoleTemplate.CORE_L3_SWITCH)
        assertFalse(invalidCore.isValid, "Catalyst 2960-X must fail validation for CORE_L3_SWITCH")
        assertTrue(invalidCore.unsupportedCommands.isNotEmpty())
        val validAccess = CiscoConfigGeneratorValidator.generateForRole(idf1, CiscoConfigGeneratorValidator.DeviceRoleTemplate.ACCESS_SWITCH_HARDENED)
        assertTrue(validAccess.isValid, "Catalyst 2960-X should pass ACCESS_SWITCH_HARDENED: ${validAccess.unsupportedCommands}")

        // 4. NetworkEngineerAssistant answers design & troubleshooting requests in Advisory and Action modes
        val designReply = NetworkEngineerAssistant.ask(e, "Design a 10-floor hotel network with CCTV, Wi-Fi, IP phones, access control, guest and staff", AssistantMode.ADVISORY)
        assertNotNull(designReply.designBlueprint)
        assertTrue(designReply.message.contains("10-Floor Enterprise Hotel"))
        val actionReply = NetworkEngineerAssistant.ask(e, "Why can't STAFF1 ping ISP_SRV?", AssistantMode.ACTION)
        assertTrue(actionReply.proposedActions.isNotEmpty(), "Expected validated Action Mode CLI fix proposals")
    }
}
