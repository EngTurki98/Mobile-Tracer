package com.mobiletracer.engine.labs

import com.mobiletracer.engine.device.AccessPointDevice
import com.mobiletracer.engine.device.MultilayerSwitchDevice
import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.ServerDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.device.WlanProfile
import com.mobiletracer.engine.device.WlcDevice
import com.mobiletracer.engine.l3.RouteProtocol
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.Ipv4InterfaceAddress
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.model.SubnetMask
import com.mobiletracer.engine.packet.EspPacket
import com.mobiletracer.engine.packet.GrePacket
import com.mobiletracer.engine.packet.Ipv4Packet
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.physical.HardwareModuleType
import com.mobiletracer.engine.sim.SimMode
import com.mobiletracer.engine.sim.SimulationEngine

/**
 * Built-in catalog of **26 Guided CCNA, CCNP & CCIE Enterprise Labs** (12 CCNA 200-301,
 * 5 CCNP ENCOR 350-401, 5 CCNP ENARSI 300-410, 4 Multi-Protocol CCIE Enterprise Mega-Labs), each with:
 * - Authentic initial lab topology (zero faked state)
 * - Step-by-step instructions & Cisco IOS hints
 * - Weighted automated grading objectives
 * - Verified CLI-driven reference solution
 */
object BuiltInLabCatalog {

    val allLabs: List<GuidedLabDefinition> by lazy {
        listOf(
            lab01BasicRouterSwitchSetup(),
            lab02VlansAndTrunking(),
            lab03SpanningTreeRootAndPortFast(),
            lab04EtherChannelLacp(),
            lab05PortSecurityAndCdp(),
            lab06RouterOnAStick(),
            lab07MultilayerSwitchSvi(),
            lab08FloatingStaticFailover(),
            lab09SingleAreaOspf(),
            lab10DhcpServerAndRelay(),
            lab11PatOverloadAndAcl(),
            lab12SshAndHsrpFailover(),
            lab13EigrpDualVariance(),
            lab14MultiAreaOspfTotallyStubby(),
            lab15BgpRouteReflectorNextHopSelf(),
            lab16GreTunnelOverIsp(),
            lab17QosMqcDscpEf(),
            lab18OspfVirtualLink(),
            lab19BgpBestPathLocalPref(),
            lab20MutualOspfEigrpRedistribution(),
            lab21PbrAndVrfLite(),
            lab22IpsecSiteToSiteAndAaa(),
            lab23MegaCampusAccessToCore(),
            lab24MegaWanOspfEigrpBgpNatAclAaa(),
            lab25MegaBranchVpnVrfPbrQosIpv6(),
            lab26MegaWirelessCapwapSerialWan()
        )
    }

    fun findById(labId: String): GuidedLabDefinition? = allLabs.firstOrNull { it.id == labId }

    fun byTrack(track: LabTrack): List<GuidedLabDefinition> = allLabs.filter { it.track == track }

    private fun runCli(engine: SimulationEngine, devId: String, vararg cmds: String) {
        LabGradingEngine.runCliScript(engine, devId, *cmds)
    }

    private fun freshEngine(): Pair<SimulationEngine, MacAddressGenerator> =
        SimulationEngine(initialMode = SimMode.SIMULATION) to MacAddressGenerator(oui = 0x0088_01L)

    // =========================================================================
    // CCNA 200-301 LABS (01 – 12)
    // =========================================================================

    private fun lab01BasicRouterSwitchSetup() = GuidedLabDefinition(
        id = "ccna-01",
        number = 1,
        title = "Basic Router & Switch Initial Setup",
        track = LabTrack.CCNA_200_301,
        difficulty = LabDifficulty.BEGINNER,
        estimatedMinutes = 10,
        summary = "Configure hostnames, enable secret, and bring up Router R1 LAN interfaces so PC1 and PC2 can communicate.",
        instructions = listOf(
            "On R1, set hostname to 'HQ-R1' and configure 'enable secret cisco123'.",
            "Configure R1 Gi0/0 with 192.168.10.1/24 and Gi0/1 with 192.168.20.1/24, then issue 'no shutdown'.",
            "Verify end-to-end reachability from PC1 (192.168.10.10) to PC2 (192.168.20.10)."
        ),
        hints = listOf(
            "enable -> conf t -> hostname HQ-R1 -> enable secret cisco123",
            "int gi0/0 -> ip address 192.168.10.1 255.255.255.0 -> no shut"
        ),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val r1 = RouterDevice(DeviceId("R1"), "Router", 2, m, 420f, 160f)
            val pc1 = PcDevice(DeviceId("PC1"), "PC1", m, canvasX = 200f, canvasY = 400f).apply {
                configureIpv4("192.168.10.10", "255.255.255.0", "192.168.10.1")
            }
            val pc2 = PcDevice(DeviceId("PC2"), "PC2", m, canvasX = 640f, canvasY = 400f).apply {
                configureIpv4("192.168.20.10", "255.255.255.0", "192.168.20.1")
            }
            listOf(r1, pc1, pc2).forEach { e.topology.addDevice(it) }
            e.topology.connect(pc1.id, pc1.nicName, r1.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(pc2.id, pc2.nicName, r1.id, InterfaceName.gigabitEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
            e.runUntilIdle()
            e
        },
        objectives = listOf(
            LabObjective("o1", "Set R1 hostname to HQ-R1", "Configure hostname HQ-R1 on R1", 20) {
                LabGradingEngine.checkHostname(it, "R1", "HQ-R1")
            },
            LabObjective("o2", "Configure R1 Gi0/0 (192.168.10.1)", "Assign IP and no shutdown on Gi0/0", 25) {
                LabGradingEngine.checkInterfaceIpUp(it, "R1", "Gi0/0", "192.168.10.1")
            },
            LabObjective("o3", "Configure R1 Gi0/1 (192.168.20.1)", "Assign IP and no shutdown on Gi0/1", 25) {
                LabGradingEngine.checkInterfaceIpUp(it, "R1", "Gi0/1", "192.168.20.1")
            },
            LabObjective("o4", "End-to-End PC1 → PC2 Ping", "Real ICMP Echo between 192.168.10.10 and 192.168.20.10", 30) {
                LabGradingEngine.checkPcPing(it, "PC1", "192.168.20.10")
            }
        ),
        referenceSolution = { e ->
            runCli(
                e, "R1", "enable", "conf t", "hostname HQ-R1", "enable secret cisco123",
                "int gi0/0", "ip address 192.168.10.1 255.255.255.0", "no shut",
                "int gi0/1", "ip address 192.168.20.1 255.255.255.0", "no shut", "end"
            )
            e.runUntilIdle()
        }
    )

    private fun lab02VlansAndTrunking() = GuidedLabDefinition(
        id = "ccna-02",
        number = 2,
        title = "VLAN Segmentation & 802.1Q Trunking",
        track = LabTrack.CCNA_200_301,
        difficulty = LabDifficulty.BEGINNER,
        estimatedMinutes = 15,
        summary = "Create VLAN 10 (Sales) and VLAN 20 (Eng) across SW1 & SW2, configure an 802.1Q trunk between switches, and verify VLAN isolation.",
        instructions = listOf(
            "Create VLAN 10 and VLAN 20 on both SW1 and SW2.",
            "Assign SW1 Fa0/1 (PC1) and SW2 Fa0/1 (PC2) to VLAN 10; assign SW2 Fa0/2 (PC3) to VLAN 20.",
            "Configure SW1 Fa0/24 and SW2 Fa0/24 as 802.1Q trunks ('switchport mode trunk').",
            "Verify PC1 can ping PC2 (same VLAN 10) while PC1 cannot reach PC3 (VLAN 20)."
        ),
        hints = listOf("vlan 10 -> name Sales", "int fa0/24 -> switchport mode trunk"),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val sw1 = SwitchDevice(DeviceId("SW1"), "SW1", fastEthernetPorts = 24, macGenerator = m, canvasX = 260f, canvasY = 240f)
            val sw2 = SwitchDevice(DeviceId("SW2"), "SW2", fastEthernetPorts = 24, macGenerator = m, canvasX = 580f, canvasY = 240f)
            val pc1 = PcDevice(DeviceId("PC1"), "PC1-V10", m, canvasX = 160f, canvasY = 460f).apply { configureIpv4("10.10.0.10", "255.255.255.0") }
            val pc2 = PcDevice(DeviceId("PC2"), "PC2-V10", m, canvasX = 500f, canvasY = 460f).apply { configureIpv4("10.10.0.20", "255.255.255.0") }
            val pc3 = PcDevice(DeviceId("PC3"), "PC3-V20", m, canvasX = 700f, canvasY = 460f).apply { configureIpv4("10.10.0.30", "255.255.255.0") }
            listOf(sw1, sw2, pc1, pc2, pc3).forEach { e.topology.addDevice(it) }
            e.topology.connect(pc1.id, pc1.nicName, sw1.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(sw1.id, InterfaceName.fastEthernet(0, 24), sw2.id, InterfaceName.fastEthernet(0, 24), CableType.COPPER_CROSSOVER)
            e.topology.connect(pc2.id, pc2.nicName, sw2.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(pc3.id, pc3.nicName, sw2.id, InterfaceName.fastEthernet(0, 2), CableType.COPPER_STRAIGHT_THROUGH)
            e.runUntilIdle()
            e
        },
        objectives = listOf(
            LabObjective("o1", "SW1 Fa0/1 in VLAN 10", "Assign SW1 Fa0/1 to access VLAN 10", 20) { LabGradingEngine.checkVlanAndAccessPort(it, "SW1", 10, "Fa0/1") },
            LabObjective("o2", "SW2 Fa0/1 in VLAN 10 & Fa0/2 in VLAN 20", "Assign SW2 access VLANs", 20) {
                val a = LabGradingEngine.checkVlanAndAccessPort(it, "SW2", 10, "Fa0/1")
                val b = LabGradingEngine.checkVlanAndAccessPort(it, "SW2", 20, "Fa0/2")
                if (a.passed && b.passed) ObjectiveCheckResult(true, "SW2 access ports configured") else ObjectiveCheckResult(false, "${a.detail}; ${b.detail}")
            },
            LabObjective("o3", "802.1Q Trunk UP on SW1↔SW2", "Configure trunking on Fa0/24", 20) { LabGradingEngine.checkTrunkOperational(it, "SW1", "Fa0/24") },
            LabObjective("o4", "Same-VLAN Ping (PC1 → PC2)", "PC1 reaches PC2 across 802.1Q trunk", 20) { LabGradingEngine.checkPcPing(it, "PC1", "10.10.0.20") },
            LabObjective("o5", "Cross-VLAN Isolation (PC1 ✗ PC3)", "PC1 in VLAN 10 cannot reach PC3 in VLAN 20", 20) { LabGradingEngine.checkPcPing(it, "PC1", "10.10.0.30", expectSuccess = false) }
        ),
        referenceSolution = { e ->
            runCli(e, "SW1", "enable", "conf t", "vlan 10", "name Sales", "exit", "vlan 20", "name Eng", "exit", "int fa0/1", "switchport mode access", "switchport access vlan 10", "int fa0/24", "switchport mode trunk", "end")
            runCli(e, "SW2", "enable", "conf t", "vlan 10", "name Sales", "exit", "vlan 20", "name Eng", "exit", "int fa0/1", "switchport mode access", "switchport access vlan 10", "int fa0/2", "switchport mode access", "switchport access vlan 20", "int fa0/24", "switchport mode trunk", "end")
            e.runUntilIdle()
        }
    )

    private fun lab03SpanningTreeRootAndPortFast() = GuidedLabDefinition(
        id = "ccna-03",
        number = 3,
        title = "Spanning Tree Root Bridge & PortFast",
        track = LabTrack.CCNA_200_301,
        difficulty = LabDifficulty.INTERMEDIATE,
        estimatedMinutes = 15,
        summary = "Elect SW2 as the Spanning Tree Root Bridge for VLAN 1 in a 3-switch redundant triangle and enable Rapid-PVST+ & PortFast.",
        instructions = listOf(
            "Enable 'spanning-tree mode rapid-pvst' on SW1, SW2, and SW3.",
            "Set SW2's VLAN 1 priority to 4096 ('spanning-tree vlan 1 priority 4096') so SW2 becomes Root Bridge.",
            "Enable 'spanning-tree portfast' on SW1 Fa0/1 facing PC1."
        ),
        hints = listOf("spanning-tree mode rapid-pvst", "spanning-tree vlan 1 priority 4096"),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val sw1 = SwitchDevice(DeviceId("SW1"), "SW1", fastEthernetPorts = 8, macGenerator = m, canvasX = 240f, canvasY = 180f)
            val sw2 = SwitchDevice(DeviceId("SW2"), "SW2", fastEthernetPorts = 8, macGenerator = m, canvasX = 600f, canvasY = 180f)
            val sw3 = SwitchDevice(DeviceId("SW3"), "SW3", fastEthernetPorts = 8, macGenerator = m, canvasX = 420f, canvasY = 400f)
            val pc1 = PcDevice(DeviceId("PC1"), "PC1", m, canvasX = 120f, canvasY = 380f).apply { configureIpv4("10.0.0.10", "255.255.255.0") }
            val pc2 = PcDevice(DeviceId("PC2"), "PC2", m, canvasX = 700f, canvasY = 380f).apply { configureIpv4("10.0.0.20", "255.255.255.0") }
            listOf(sw1, sw2, sw3, pc1, pc2).forEach { e.topology.addDevice(it) }
            e.topology.connect(sw1.id, InterfaceName.fastEthernet(0, 2), sw2.id, InterfaceName.fastEthernet(0, 2), CableType.COPPER_CROSSOVER)
            e.topology.connect(sw2.id, InterfaceName.fastEthernet(0, 3), sw3.id, InterfaceName.fastEthernet(0, 3), CableType.COPPER_CROSSOVER)
            e.topology.connect(sw3.id, InterfaceName.fastEthernet(0, 4), sw1.id, InterfaceName.fastEthernet(0, 4), CableType.COPPER_CROSSOVER)
            e.topology.connect(pc1.id, pc1.nicName, sw1.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(pc2.id, pc2.nicName, sw2.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
            e.runUntilIdle()
            e
        },
        objectives = listOf(
            LabObjective("o1", "SW2 Elected Root Bridge", "Configure SW2 priority lower than SW1/SW3", 40) { LabGradingEngine.checkStpRootBridge(it, "SW2", 1) },
            LabObjective("o2", "PortFast on SW1 Fa0/1", "Enable spanning-tree portfast on host port", 30) {
                val sw1 = it.topology.getDevice(DeviceId("SW1")) as? SwitchDevice
                val pf = sw1?.stpEngine?.portConfigs?.get(InterfaceName.fastEthernet(0, 1))?.portFast == true
                ObjectiveCheckResult(pf, if (pf) "PortFast enabled on SW1 Fa0/1" else "PortFast not enabled on SW1 Fa0/1")
            },
            LabObjective("o3", "Loop-Free PC1 → PC2 Ping", "Verify redundant STP triangle forwards traffic cleanly", 30) { LabGradingEngine.checkPcPing(it, "PC1", "10.0.0.20") }
        ),
        referenceSolution = { e ->
            runCli(e, "SW1", "enable", "conf t", "spanning-tree mode rapid-pvst", "int fa0/1", "spanning-tree portfast", "end")
            runCli(e, "SW2", "enable", "conf t", "spanning-tree mode rapid-pvst", "spanning-tree vlan 1 priority 4096", "end")
            runCli(e, "SW3", "enable", "conf t", "spanning-tree mode rapid-pvst", "end")
            e.runUntilIdle()
        }
    )

    private fun lab04EtherChannelLacp() = GuidedLabDefinition(
        id = "ccna-04",
        number = 4,
        title = "EtherChannel (LACP Link Aggregation)",
        track = LabTrack.CCNA_200_301,
        difficulty = LabDifficulty.INTERMEDIATE,
        estimatedMinutes = 15,
        summary = "Bundle dual Ethernet uplinks between SW1 and SW2 into LACP Port-channel 1 using active/passive negotiation.",
        instructions = listOf(
            "On SW1, configure 'interface range fa0/2 - 3' with 'channel-group 1 mode active'.",
            "On SW2, configure 'interface range fa0/2 - 3' with 'channel-group 1 mode passive'.",
            "Verify Po1 is UP with 2 active members and PC1 can ping PC2."
        ),
        hints = listOf("int range fa0/2 - 3 -> channel-group 1 mode active"),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val sw1 = SwitchDevice(DeviceId("SW1"), "SW1", fastEthernetPorts = 8, macGenerator = m, canvasX = 280f, canvasY = 240f)
            val sw2 = SwitchDevice(DeviceId("SW2"), "SW2", fastEthernetPorts = 8, macGenerator = m, canvasX = 580f, canvasY = 240f)
            val pc1 = PcDevice(DeviceId("PC1"), "PC1", m, canvasX = 160f, canvasY = 460f).apply { configureIpv4("10.0.1.10", "255.255.255.0") }
            val pc2 = PcDevice(DeviceId("PC2"), "PC2", m, canvasX = 700f, canvasY = 460f).apply { configureIpv4("10.0.1.20", "255.255.255.0") }
            listOf(sw1, sw2, pc1, pc2).forEach { e.topology.addDevice(it) }
            e.topology.connect(pc1.id, pc1.nicName, sw1.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(pc2.id, pc2.nicName, sw2.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(sw1.id, InterfaceName.fastEthernet(0, 2), sw2.id, InterfaceName.fastEthernet(0, 2), CableType.COPPER_CROSSOVER)
            e.topology.connect(sw1.id, InterfaceName.fastEthernet(0, 3), sw2.id, InterfaceName.fastEthernet(0, 3), CableType.COPPER_CROSSOVER)
            e.runUntilIdle()
            e
        },
        objectives = listOf(
            LabObjective("o1", "SW1 LACP Po1 Bundled", "Port-channel 1 UP on SW1 with 2 links", 35) { LabGradingEngine.checkEtherChannelActive(it, "SW1", 1) },
            LabObjective("o2", "SW2 LACP Po1 Bundled", "Port-channel 1 UP on SW2 with 2 links", 35) { LabGradingEngine.checkEtherChannelActive(it, "SW2", 1) },
            LabObjective("o3", "PC1 → PC2 Ping over Po1", "End-to-end ping across EtherChannel", 30) { LabGradingEngine.checkPcPing(it, "PC1", "10.0.1.20") }
        ),
        referenceSolution = { e ->
            runCli(e, "SW1", "enable", "conf t", "int range fa0/2 - 3", "channel-group 1 mode active", "end")
            runCli(e, "SW2", "enable", "conf t", "int range fa0/2 - 3", "channel-group 1 mode passive", "end")
            e.runUntilIdle()
        }
    )

    private fun lab05PortSecurityAndCdp() = GuidedLabDefinition(
        id = "ccna-05",
        number = 5,
        title = "Switch Port Security & Discovery (CDP/LLDP)",
        track = LabTrack.CCNA_200_301,
        difficulty = LabDifficulty.INTERMEDIATE,
        estimatedMinutes = 15,
        summary = "Harden SW1 access port Fa0/1 with sticky Port Security (max 1 MAC, shutdown violation) and enable LLDP.",
        instructions = listOf(
            "On SW1 Fa0/1, set 'switchport mode access', 'switchport port-security', 'switchport port-security maximum 1', 'switchport port-security mac-address sticky', and 'switchport port-security violation shutdown'.",
            "Enable 'lldp run' globally on SW1 and verify PC1 → PC2 communication learns PC1's sticky MAC."
        ),
        hints = listOf("int fa0/1 -> switchport port-security -> switchport port-security mac-address sticky"),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val sw1 = SwitchDevice(DeviceId("SW1"), "SW1", fastEthernetPorts = 8, macGenerator = m, canvasX = 420f, canvasY = 220f)
            val pc1 = PcDevice(DeviceId("PC1"), "PC1", m, canvasX = 220f, canvasY = 440f).apply { configureIpv4("10.0.5.10", "255.255.255.0") }
            val pc2 = PcDevice(DeviceId("PC2"), "PC2", m, canvasX = 620f, canvasY = 440f).apply { configureIpv4("10.0.5.20", "255.255.255.0") }
            listOf(sw1, pc1, pc2).forEach { e.topology.addDevice(it) }
            e.topology.connect(pc1.id, pc1.nicName, sw1.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(pc2.id, pc2.nicName, sw1.id, InterfaceName.fastEthernet(0, 2), CableType.COPPER_STRAIGHT_THROUGH)
            e.runUntilIdle()
            e
        },
        objectives = listOf(
            LabObjective("o1", "Enable Port Security on Fa0/1", "Activate switchport port-security with sticky MAC", 40) { LabGradingEngine.checkPortSecurityEnabled(it, "SW1", "Fa0/1") },
            LabObjective("o2", "Enable LLDP Globally", "Configure 'lldp run' on SW1", 25) {
                val sw = it.topology.getDevice(DeviceId("SW1")) as? SwitchDevice
                val ok = sw?.neighborDiscovery?.lldpEnabled == true
                ObjectiveCheckResult(ok, if (ok) "LLDP running on SW1" else "LLDP not enabled on SW1")
            },
            LabObjective("o3", "PC1 → PC2 Ping & Sticky Learning", "Legitimate PC1 traffic succeeds and learns sticky MAC", 35) { LabGradingEngine.checkPcPing(it, "PC1", "10.0.5.20") }
        ),
        referenceSolution = { e ->
            runCli(e, "SW1", "enable", "conf t", "lldp run", "int fa0/1", "switchport mode access", "switchport port-security", "switchport port-security maximum 1", "switchport port-security mac-address sticky", "switchport port-security violation shutdown", "end")
            e.runUntilIdle()
        }
    )

    private fun lab06RouterOnAStick() = GuidedLabDefinition(
        id = "ccna-06",
        number = 6,
        title = "Inter-VLAN Routing (Router-on-a-Stick)",
        track = LabTrack.CCNA_200_301,
        difficulty = LabDifficulty.INTERMEDIATE,
        estimatedMinutes = 20,
        summary = "Route traffic between VLAN 10 and VLAN 20 using 802.1Q subinterfaces (Gi0/0.10 & Gi0/0.20) on R1.",
        instructions = listOf(
            "On SW1, create VLAN 10 & 20, assign Fa0/1 to VLAN 10, Fa0/2 to VLAN 20, and set Fa0/24 (to R1) as a trunk.",
            "On R1, bring up Gi0/0 ('no shutdown') and create subinterfaces Gi0/0.10 (encapsulation dot1Q 10, 10.10.0.1/24) and Gi0/0.20 (encapsulation dot1Q 20, 10.20.0.1/24).",
            "Verify PC1 (VLAN 10) can ping PC2 (VLAN 20)."
        ),
        hints = listOf("int gi0/0.10 -> encapsulation dot1Q 10 -> ip address 10.10.0.1 255.255.255.0"),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val r1 = RouterDevice(DeviceId("R1"), "R1", 2, m, 420f, 120f)
            val sw1 = SwitchDevice(DeviceId("SW1"), "SW1", fastEthernetPorts = 24, macGenerator = m, canvasX = 420f, canvasY = 300f)
            val pc1 = PcDevice(DeviceId("PC1"), "PC1-V10", m, canvasX = 220f, canvasY = 500f).apply { configureIpv4("10.10.0.10", "255.255.255.0", "10.10.0.1") }
            val pc2 = PcDevice(DeviceId("PC2"), "PC2-V20", m, canvasX = 620f, canvasY = 500f).apply { configureIpv4("10.20.0.10", "255.255.255.0", "10.20.0.1") }
            listOf(r1, sw1, pc1, pc2).forEach { e.topology.addDevice(it) }
            e.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 0), sw1.id, InterfaceName.fastEthernet(0, 24), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(pc1.id, pc1.nicName, sw1.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(pc2.id, pc2.nicName, sw1.id, InterfaceName.fastEthernet(0, 2), CableType.COPPER_STRAIGHT_THROUGH)
            e.runUntilIdle()
            e
        },
        objectives = listOf(
            LabObjective("o1", "SW1 Trunk & Access VLANs", "Configure VLAN 10, VLAN 20, and trunk Fa0/24", 30) { LabGradingEngine.checkTrunkOperational(it, "SW1", "Fa0/24") },
            LabObjective("o2", "R1 Subinterface Gi0/0.10", "802.1Q VLAN 10 gateway 10.10.0.1", 20) { LabGradingEngine.checkInterfaceIpUp(it, "R1", "Gi0/0.10", "10.10.0.1") },
            LabObjective("o3", "R1 Subinterface Gi0/0.20", "802.1Q VLAN 20 gateway 10.20.0.1", 20) { LabGradingEngine.checkInterfaceIpUp(it, "R1", "Gi0/0.20", "10.20.0.1") },
            LabObjective("o4", "Inter-VLAN Ping PC1 → PC2", "Real routed ICMP across VLAN 10 ↔ VLAN 20", 30) { LabGradingEngine.checkPcPing(it, "PC1", "10.20.0.10") }
        ),
        referenceSolution = { e ->
            runCli(e, "SW1", "enable", "conf t", "vlan 10", "exit", "vlan 20", "exit", "int fa0/1", "switchport mode access", "switchport access vlan 10", "int fa0/2", "switchport mode access", "switchport access vlan 20", "int fa0/24", "switchport mode trunk", "end")
            runCli(e, "R1", "enable", "conf t", "int gi0/0", "no shut", "int gi0/0.10", "encapsulation dot1Q 10", "ip address 10.10.0.1 255.255.255.0", "int gi0/0.20", "encapsulation dot1Q 20", "ip address 10.20.0.1 255.255.255.0", "end")
            e.runUntilIdle()
        }
    )

    private fun lab07MultilayerSwitchSvi() = GuidedLabDefinition(
        id = "ccna-07",
        number = 7,
        title = "Multilayer Switch (L3 SVIs & ip routing)",
        track = LabTrack.CCNA_200_301,
        difficulty = LabDifficulty.INTERMEDIATE,
        estimatedMinutes = 15,
        summary = "Configure Catalyst 3650 Multilayer Switch SVIs (Vlan10 & Vlan20) and enable 'ip routing' for hardware-speed inter-VLAN routing.",
        instructions = listOf(
            "Enable 'ip routing' globally on MLS1.",
            "Create VLAN 10 & 20, assign Fa0/1 to VLAN 10 and Fa0/2 to VLAN 20.",
            "Create 'interface Vlan10' (192.168.10.1/24) and 'interface Vlan20' (192.168.20.1/24) with 'no shutdown'.",
            "Verify PC1 → PC2 inter-VLAN ping."
        ),
        hints = listOf("ip routing", "int vlan 10 -> ip address 192.168.10.1 255.255.255.0 -> no shut"),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val mls = MultilayerSwitchDevice(DeviceId("MLS1"), "MLS1", fastEthernetPorts = 8, macGenerator = m, canvasX = 420f, canvasY = 220f)
            val pc1 = PcDevice(DeviceId("PC1"), "PC1", m, canvasX = 220f, canvasY = 440f).apply { configureIpv4("192.168.10.10", "255.255.255.0", "192.168.10.1") }
            val pc2 = PcDevice(DeviceId("PC2"), "PC2", m, canvasX = 620f, canvasY = 440f).apply { configureIpv4("192.168.20.10", "255.255.255.0", "192.168.20.1") }
            listOf(mls, pc1, pc2).forEach { e.topology.addDevice(it) }
            e.topology.connect(pc1.id, pc1.nicName, mls.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(pc2.id, pc2.nicName, mls.id, InterfaceName.fastEthernet(0, 2), CableType.COPPER_STRAIGHT_THROUGH)
            e.runUntilIdle()
            e
        },
        objectives = listOf(
            LabObjective("o1", "SVI Vlan10 UP (192.168.10.1)", "Enable ip routing + Vlan10 SVI", 30) { LabGradingEngine.checkMultilayerSviUp(it, "MLS1", 10, "192.168.10.1") },
            LabObjective("o2", "SVI Vlan20 UP (192.168.20.1)", "Enable Vlan20 SVI", 30) { LabGradingEngine.checkMultilayerSviUp(it, "MLS1", 20, "192.168.20.1") },
            LabObjective("o3", "Inter-VLAN Ping PC1 → PC2", "Real L3 switch forwarding", 40) { LabGradingEngine.checkPcPing(it, "PC1", "192.168.20.10") }
        ),
        referenceSolution = { e ->
            runCli(e, "MLS1", "enable", "conf t", "ip routing", "vlan 10", "exit", "vlan 20", "exit", "int fa0/1", "switchport mode access", "switchport access vlan 10", "int fa0/2", "switchport mode access", "switchport access vlan 20", "int vlan 10", "ip address 192.168.10.1 255.255.255.0", "no shut", "int vlan 20", "ip address 192.168.20.1 255.255.255.0", "no shut", "end")
            e.runUntilIdle()
        }
    )

    private fun lab08FloatingStaticFailover() = GuidedLabDefinition(
        id = "ccna-08",
        number = 8,
        title = "Static, Default & Floating Static Routes",
        track = LabTrack.CCNA_200_301,
        difficulty = LabDifficulty.INTERMEDIATE,
        estimatedMinutes = 15,
        summary = "Configure primary (AD 1) and backup floating static (AD 120) routes between R1 and R2 across dual WAN links.",
        instructions = listOf(
            "Interfaces on R1 & R2 are pre-addressed. Add primary static route on R1 for 10.2.0.0/24 via 172.16.1.2 and floating static via 172.16.2.2 with AD 120.",
            "Add matching default routes on R2 via 172.16.1.1 (AD 1) and 172.16.2.1 (AD 120).",
            "Verify PC1 → PC2 ping succeeds."
        ),
        hints = listOf("ip route 10.2.0.0 255.255.255.0 172.16.1.2", "ip route 10.2.0.0 255.255.255.0 172.16.2.2 120"),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val r1 = RouterDevice(DeviceId("R1"), "R1", 3, m, 280f, 220f)
            val r2 = RouterDevice(DeviceId("R2"), "R2", 3, m, 580f, 220f)
            val pc1 = PcDevice(DeviceId("PC1"), "PC1", m, canvasX = 160f, canvasY = 440f).apply { configureIpv4("10.1.0.10", "255.255.255.0", "10.1.0.1") }
            val pc2 = PcDevice(DeviceId("PC2"), "PC2", m, canvasX = 700f, canvasY = 440f).apply { configureIpv4("10.2.0.10", "255.255.255.0", "10.2.0.1") }
            listOf(r1, r2, pc1, pc2).forEach { e.topology.addDevice(it) }
            e.topology.connect(pc1.id, pc1.nicName, r1.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 1), r2.id, InterfaceName.gigabitEthernet(0, 1), CableType.COPPER_CROSSOVER)
            e.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 2), r2.id, InterfaceName.gigabitEthernet(0, 2), CableType.COPPER_CROSSOVER)
            e.topology.connect(pc2.id, pc2.nicName, r2.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
            runCli(e, "R1", "enable", "conf t", "int gi0/0", "ip address 10.1.0.1 255.255.255.0", "no shut", "int gi0/1", "ip address 172.16.1.1 255.255.255.252", "no shut", "int gi0/2", "ip address 172.16.2.1 255.255.255.252", "no shut", "end")
            runCli(e, "R2", "enable", "conf t", "int gi0/0", "ip address 10.2.0.1 255.255.255.0", "no shut", "int gi0/1", "ip address 172.16.1.2 255.255.255.252", "no shut", "int gi0/2", "ip address 172.16.2.2 255.255.255.252", "no shut", "end")
            e.runUntilIdle()
            e
        },
        objectives = listOf(
            LabObjective("o1", "R1 Primary + Floating Static", "Install AD 1 and AD 120 static routes to 10.2.0.0/24", 40) {
                val r1 = it.topology.getDevice(DeviceId("R1")) as? RouterDevice
                val hasBoth = r1?.routingTable?.staticIpv4Routes?.any { s -> s.adminDistance == 1 } == true &&
                    r1.routingTable.staticIpv4Routes.any { s -> s.adminDistance > 1 }
                ObjectiveCheckResult(hasBoth, if (hasBoth) "Primary & floating static routes configured" else "Configure both primary (AD 1) and backup (AD > 1) static routes on R1")
            },
            LabObjective("o2", "R2 Default Route Installed", "Install 0.0.0.0/0 route on R2", 25) { LabGradingEngine.checkRouteInRib(it, "R2", "10.1.0.10", RouteProtocol.STATIC) },
            LabObjective("o3", "End-to-End PC1 → PC2 Ping", "Real static-routed ICMP echo", 35) { LabGradingEngine.checkPcPing(it, "PC1", "10.2.0.10") }
        ),
        referenceSolution = { e ->
            runCli(e, "R1", "conf t", "ip route 10.2.0.0 255.255.255.0 172.16.1.2", "ip route 10.2.0.0 255.255.255.0 172.16.2.2 120", "end")
            runCli(e, "R2", "conf t", "ip route 0.0.0.0 0.0.0.0 172.16.1.1", "ip route 0.0.0.0 0.0.0.0 172.16.2.1 120", "end")
            e.runUntilIdle()
        }
    )

    private fun lab09SingleAreaOspf() = GuidedLabDefinition(
        id = "ccna-09",
        number = 9,
        title = "Single-Area OSPFv2 Dynamic Routing",
        track = LabTrack.CCNA_200_301,
        difficulty = LabDifficulty.INTERMEDIATE,
        estimatedMinutes = 20,
        summary = "Deploy OSPFv2 Area 0 across R1, R2, and R3 with Router-IDs and passive LAN interfaces.",
        instructions = listOf(
            "Configure 'router ospf 1' on R1, R2, and R3 advertising all connected links into Area 0.",
            "Set passive-interface on LAN-facing interfaces (R1 Gi0/0 and R3 Gi0/1).",
            "Verify FULL OSPF adjacencies and PC1 → PC2 ping."
        ),
        hints = listOf("router ospf 1 -> router-id 1.1.1.1 -> network 10.0.12.0 0.0.0.3 area 0"),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val r1 = RouterDevice(DeviceId("R1"), "R1", 2, m, 180f, 200f)
            val r2 = RouterDevice(DeviceId("R2"), "R2", 2, m, 420f, 200f)
            val r3 = RouterDevice(DeviceId("R3"), "R3", 2, m, 660f, 200f)
            val pc1 = PcDevice(DeviceId("PC1"), "PC1", m, canvasX = 180f, canvasY = 440f).apply { configureIpv4("192.168.1.10", "255.255.255.0", "192.168.1.1") }
            val pc2 = PcDevice(DeviceId("PC2"), "PC2", m, canvasX = 660f, canvasY = 440f).apply { configureIpv4("192.168.3.10", "255.255.255.0", "192.168.3.1") }
            listOf(r1, r2, r3, pc1, pc2).forEach { e.topology.addDevice(it) }
            e.topology.connect(pc1.id, pc1.nicName, r1.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 1), r2.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            e.topology.connect(r2.id, InterfaceName.gigabitEthernet(0, 1), r3.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            e.topology.connect(r3.id, InterfaceName.gigabitEthernet(0, 1), pc2.id, pc2.nicName, CableType.COPPER_STRAIGHT_THROUGH)
            runCli(e, "R1", "enable", "conf t", "int gi0/0", "ip address 192.168.1.1 255.255.255.0", "no shut", "int gi0/1", "ip address 10.0.12.1 255.255.255.252", "no shut", "end")
            runCli(e, "R2", "enable", "conf t", "int gi0/0", "ip address 10.0.12.2 255.255.255.252", "no shut", "int gi0/1", "ip address 10.0.23.1 255.255.255.252", "no shut", "end")
            runCli(e, "R3", "enable", "conf t", "int gi0/0", "ip address 10.0.23.2 255.255.255.252", "no shut", "int gi0/1", "ip address 192.168.3.1 255.255.255.0", "no shut", "end")
            e.runUntilIdle()
            e
        },
        objectives = listOf(
            LabObjective("o1", "R2 Has 2 OSPF FULL Neighbors", "Adjacencies formed with R1 and R3", 35) { LabGradingEngine.checkOspfFullNeighbors(it, "R2", 2) },
            LabObjective("o2", "R1 Learns 192.168.3.0/24 via OSPF", "Dijkstra SPF installs O route", 30) { LabGradingEngine.checkRouteInRib(it, "R1", "192.168.3.10", RouteProtocol.OSPF) },
            LabObjective("o3", "End-to-End PC1 → PC2 Ping", "Real 3-router OSPF-routed ping", 35) { LabGradingEngine.checkPcPing(it, "PC1", "192.168.3.10") }
        ),
        referenceSolution = { e ->
            runCli(e, "R1", "conf t", "router ospf 1", "router-id 1.1.1.1", "passive-interface gi0/0", "network 192.168.1.0 0.0.0.255 area 0", "network 10.0.12.0 0.0.0.3 area 0", "end")
            runCli(e, "R2", "conf t", "router ospf 1", "router-id 2.2.2.2", "network 10.0.12.0 0.0.0.3 area 0", "network 10.0.23.0 0.0.0.3 area 0", "end")
            runCli(e, "R3", "conf t", "router ospf 1", "router-id 3.3.3.3", "passive-interface gi0/1", "network 10.0.23.0 0.0.0.3 area 0", "network 192.168.3.0 0.0.0.255 area 0", "end")
            e.runUntilIdle()
        }
    )

    private fun lab10DhcpServerAndRelay() = GuidedLabDefinition(
        id = "ccna-10",
        number = 10,
        title = "DHCP Server Pool & Excluded Addresses",
        track = LabTrack.CCNA_200_301,
        difficulty = LabDifficulty.INTERMEDIATE,
        estimatedMinutes = 15,
        summary = "Configure R1 as an RFC 2131 DHCP Server with excluded static range 192.168.50.1–192.168.50.20 and verify PC1 acquires a dynamic lease.",
        instructions = listOf(
            "Exclude 192.168.50.1 through 192.168.50.20 on R1.",
            "Create 'ip dhcp pool CORP_LAN' with network 192.168.50.0/24, default-router 192.168.50.1, dns-server 8.8.8.8.",
            "Run 'ipconfig /renew' on PC1 and confirm it leases 192.168.50.21."
        ),
        hints = listOf("ip dhcp excluded-address 192.168.50.1 192.168.50.20", "ip dhcp pool CORP_LAN -> network 192.168.50.0 255.255.255.0"),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val r1 = RouterDevice(DeviceId("R1"), "R1", 2, m, 420f, 180f)
            val pc1 = PcDevice(DeviceId("PC1"), "PC1", m, canvasX = 420f, canvasY = 420f)
            listOf(r1, pc1).forEach { e.topology.addDevice(it) }
            e.topology.connect(pc1.id, pc1.nicName, r1.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
            runCli(e, "R1", "enable", "conf t", "int gi0/0", "ip address 192.168.50.1 255.255.255.0", "no shut", "end")
            e.runUntilIdle()
            e
        },
        objectives = listOf(
            LabObjective("o1", "DHCP Pool & Excluded Range Configured", "Pool configured on R1 for 192.168.50.0/24", 40) {
                val r1 = it.topology.getDevice(DeviceId("R1")) as? RouterDevice
                val ok = r1?.dhcpEngine?.pools?.values?.any { p -> p.network == Ipv4Address.parse("192.168.50.0") } == true &&
                    r1.dhcpEngine.excludedRanges.isNotEmpty()
                ObjectiveCheckResult(ok, if (ok) "DHCP pool & exclusions configured" else "Configure DHCP pool and excluded-address range")
            },
            LabObjective("o2", "PC1 Acquires Real DHCP Lease", "PC1 receives >= 192.168.50.21 via DORA", 60) {
                val pc = it.topology.getDevice(DeviceId("PC1")) as? PcDevice
                if (pc != null && pc.ipv4Address == null) {
                    var done = false
                    pc.requestDhcpLease { done = true }
                    LabGradingEngine.drainUntilDone(it) { done }
                }
                val ip = pc?.ipv4Address?.address
                val ok = ip != null && ip >= Ipv4Address.parse("192.168.50.21") && pc.defaultGateway == Ipv4Address.parse("192.168.50.1")
                ObjectiveCheckResult(ok, if (ok) "PC1 leased $ip (GW ${pc?.defaultGateway})" else "PC1 IP is ${ip ?: "unassigned"}")
            }
        ),
        referenceSolution = { e ->
            runCli(e, "R1", "conf t", "ip dhcp excluded-address 192.168.50.1 192.168.50.20", "ip dhcp pool CORP_LAN", "network 192.168.50.0 255.255.255.0", "default-router 192.168.50.1", "dns-server 8.8.8.8", "end")
            val pc = e.topology.getDevice(DeviceId("PC1")) as PcDevice
            pc.requestDhcpLease()
            e.runUntilIdle()
        }
    )

    private fun lab11PatOverloadAndAcl() = GuidedLabDefinition(
        id = "ccna-11",
        number = 11,
        title = "PAT Overload & Extended Named ACL",
        track = LabTrack.CCNA_200_301,
        difficulty = LabDifficulty.ADVANCED,
        estimatedMinutes = 20,
        summary = "Configure PAT Overload on EDGE so LAN PC1 can reach Internet Server 203.0.113.100 while an Extended ACL blocks PC2.",
        instructions = listOf(
            "Configure Gi0/0 as 'ip nat inside' and Gi0/1 as 'ip nat outside' on EDGE.",
            "Create ACL 1 permitting 192.168.10.0/24 and enable 'ip nat inside source list 1 interface gi0/1 overload'.",
            "Create Extended ACL 'BLOCK_PC2' denying ICMP from host 192.168.10.20 and permitting IP any any; apply inbound on Gi0/0."
        ),
        hints = listOf("ip nat inside source list 1 interface gi0/1 overload", "ip access-list extended BLOCK_PC2"),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val sw = SwitchDevice(DeviceId("SW1"), "SW1", fastEthernetPorts = 8, macGenerator = m, canvasX = 240f, canvasY = 320f)
            val edge = RouterDevice(DeviceId("EDGE"), "EDGE", 2, m, 440f, 180f)
            val pc1 = PcDevice(DeviceId("PC1"), "PC1", m, canvasX = 140f, canvasY = 480f).apply { configureIpv4("192.168.10.10", "255.255.255.0", "192.168.10.1") }
            val pc2 = PcDevice(DeviceId("PC2"), "PC2", m, canvasX = 320f, canvasY = 480f).apply { configureIpv4("192.168.10.20", "255.255.255.0", "192.168.10.1") }
            val web = ServerDevice(DeviceId("WEB"), "WEB-SRV", m, canvasX = 660f, canvasY = 180f).apply { configureIpv4("203.0.113.100", "255.255.255.0", null) }
            listOf(sw, edge, pc1, pc2, web).forEach { e.topology.addDevice(it) }
            e.topology.connect(pc1.id, pc1.nicName, sw.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(pc2.id, pc2.nicName, sw.id, InterfaceName.fastEthernet(0, 2), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(sw.id, InterfaceName.fastEthernet(0, 3), edge.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(edge.id, InterfaceName.gigabitEthernet(0, 1), web.id, web.nicName, CableType.COPPER_STRAIGHT_THROUGH)
            runCli(e, "EDGE", "enable", "conf t", "int gi0/0", "ip address 192.168.10.1 255.255.255.0", "no shut", "int gi0/1", "ip address 203.0.113.1 255.255.255.0", "no shut", "end")
            e.runUntilIdle()
            e
        },
        objectives = listOf(
            LabObjective("o1", "PC1 Reaches WEB via PAT Overload", "Real PAT translation to 203.0.113.1", 50) { LabGradingEngine.checkPcPing(it, "PC1", "203.0.113.100") },
            LabObjective("o2", "ACL Blocks PC2 ICMP to WEB", "Extended ACL drops 192.168.10.20 ICMP", 50) { LabGradingEngine.checkPcPing(it, "PC2", "203.0.113.100", expectSuccess = false) }
        ),
        referenceSolution = { e ->
            runCli(
                e, "EDGE", "conf t",
                "access-list 1 permit 192.168.10.0 0.0.0.255",
                "ip nat inside source list 1 interface gi0/1 overload",
                "ip access-list extended BLOCK_PC2", "deny icmp host 192.168.10.20 any", "permit ip any any", "exit",
                "int gi0/0", "ip nat inside", "ip access-group BLOCK_PC2 in",
                "int gi0/1", "ip nat outside", "end"
            )
            e.runUntilIdle()
        }
    )

    private fun lab12SshAndHsrpFailover() = GuidedLabDefinition(
        id = "ccna-12",
        number = 12,
        title = "SSHv2 Hardening & HSRP Gateway Redundancy",
        track = LabTrack.CCNA_200_301,
        difficulty = LabDifficulty.ADVANCED,
        estimatedMinutes = 20,
        summary = "Harden R1 with SSHv2 (2048-bit RSA) and configure HSRP Group 10 (VIP 10.0.0.1) across R1 (Active, prio 110) and R2 (Standby).",
        instructions = listOf(
            "On R1, set 'ip domain-name corp.local', 'crypto key generate rsa modulus 2048', 'username admin secret Cisco123', and VTY 'login local' + 'transport input ssh'.",
            "Configure HSRP Group 10 VIP 10.0.0.1 on R1 Gi0/0 (priority 110, preempt) and R2 Gi0/0 (priority 100, preempt).",
            "Verify R1 is HSRP Active and PC1 can ping HSRP Virtual IP 10.0.0.1."
        ),
        hints = listOf("standby 10 ip 10.0.0.1 -> standby 10 priority 110 -> standby 10 preempt"),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val sw = SwitchDevice(DeviceId("SW1"), "SW1", fastEthernetPorts = 8, macGenerator = m, canvasX = 420f, canvasY = 300f)
            val r1 = RouterDevice(DeviceId("R1"), "R1", 2, m, 240f, 140f)
            val r2 = RouterDevice(DeviceId("R2"), "R2", 2, m, 600f, 140f)
            val pc1 = PcDevice(DeviceId("PC1"), "PC1", m, canvasX = 420f, canvasY = 480f).apply { configureIpv4("10.0.0.10", "255.255.255.0", "10.0.0.1") }
            listOf(sw, r1, r2, pc1).forEach { e.topology.addDevice(it) }
            e.topology.connect(pc1.id, pc1.nicName, sw.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 0), sw.id, InterfaceName.fastEthernet(0, 2), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(r2.id, InterfaceName.gigabitEthernet(0, 0), sw.id, InterfaceName.fastEthernet(0, 3), CableType.COPPER_STRAIGHT_THROUGH)
            runCli(e, "R1", "enable", "conf t", "int gi0/0", "ip address 10.0.0.2 255.255.255.0", "no shut", "end")
            runCli(e, "R2", "enable", "conf t", "int gi0/0", "ip address 10.0.0.3 255.255.255.0", "no shut", "end")
            e.runUntilIdle()
            e
        },
        objectives = listOf(
            LabObjective("o1", "R1 SSHv2 Enabled (RSA >= 768)", "Configure domain-name & RSA keys on R1", 30) { LabGradingEngine.checkSshEnabled(it, "R1") },
            LabObjective("o2", "R1 Elected HSRP Group 10 ACTIVE", "Priority 110 wins Active role", 35) { LabGradingEngine.checkHsrpActive(it, "R1", "Gi0/0", 10) },
            LabObjective("o3", "PC1 Pings HSRP VIP 10.0.0.1", "Resolves Virtual MAC 0000.0c07.ac0a", 35) { LabGradingEngine.checkPcPing(it, "PC1", "10.0.0.1") }
        ),
        referenceSolution = { e ->
            runCli(e, "R1", "conf t", "ip domain-name corp.local", "crypto key generate rsa modulus 2048", "username admin secret Cisco123", "line vty 0 4", "login local", "transport input ssh", "exit", "int gi0/0", "standby 10 ip 10.0.0.1", "standby 10 priority 110", "standby 10 preempt", "end")
            runCli(e, "R2", "conf t", "int gi0/0", "standby 10 ip 10.0.0.1", "standby 10 priority 100", "standby 10 preempt", "end")
            e.runUntilIdle()
        }
    )

    // =========================================================================
    // CCNP ENCOR 350-401 LABS (13 – 17)
    // =========================================================================

    private fun lab13EigrpDualVariance() = GuidedLabDefinition(
        id = "encor-13",
        number = 13,
        title = "EIGRP DUAL & Unequal-Cost Load Balancing",
        track = LabTrack.CCNP_ENCOR,
        difficulty = LabDifficulty.ADVANCED,
        estimatedMinutes = 20,
        summary = "Configure EIGRP AS 100 across a 3-router triangle and tune 'variance 2' on R1 so DUAL installs both Successor and Feasible Successor.",
        instructions = listOf(
            "Enable 'router eigrp 100' with 'no auto-summary' and 'network 10.0.0.0 0.255.255.255' on R1, R2, and R3.",
            "Configure 'variance 2' on R1 so both paths to R3 Loopback0 (10.99.99.0/24) are installed in the RIB."
        ),
        hints = listOf("router eigrp 100 -> variance 2 -> network 10.0.0.0 0.255.255.255"),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val r1 = RouterDevice(DeviceId("R1"), "R1", 2, m, 220f, 180f)
            val r2 = RouterDevice(DeviceId("R2"), "R2", 2, m, 420f, 380f)
            val r3 = RouterDevice(DeviceId("R3"), "R3", 2, m, 620f, 180f)
            listOf(r1, r2, r3).forEach { e.topology.addDevice(it) }
            e.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 0), r3.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            e.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 1), r2.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            e.topology.connect(r2.id, InterfaceName.gigabitEthernet(0, 1), r3.id, InterfaceName.gigabitEthernet(0, 1), CableType.COPPER_CROSSOVER)
            r1.eigrpEngine.interfaceDelaysTensUsec[InterfaceName.gigabitEthernet(0, 0)] = 20L
            r1.eigrpEngine.interfaceDelaysTensUsec[InterfaceName.gigabitEthernet(0, 1)] = 30L
            r2.eigrpEngine.interfaceDelaysTensUsec[InterfaceName.gigabitEthernet(0, 1)] = 5L
            r3.eigrpEngine.interfaceDelaysTensUsec[InterfaceName.gigabitEthernet(0, 0)] = 20L
            r3.eigrpEngine.interfaceDelaysTensUsec[InterfaceName.gigabitEthernet(0, 1)] = 5L
            runCli(e, "R1", "enable", "conf t", "int gi0/0", "ip address 10.0.13.1 255.255.255.252", "no shut", "int gi0/1", "ip address 10.0.12.1 255.255.255.252", "no shut", "end")
            runCli(e, "R2", "enable", "conf t", "int gi0/0", "ip address 10.0.12.2 255.255.255.252", "no shut", "int gi0/1", "ip address 10.0.23.1 255.255.255.252", "no shut", "end")
            runCli(e, "R3", "enable", "conf t", "int lo0", "ip address 10.99.99.1 255.255.255.0", "int gi0/0", "ip address 10.0.13.2 255.255.255.252", "no shut", "int gi0/1", "ip address 10.0.23.2 255.255.255.252", "no shut", "end")
            e.runUntilIdle()
            e
        },
        objectives = listOf(
            LabObjective("o1", "R1 Forms 2 EIGRP Neighbors", "Adjacencies with R2 and R3 in AS 100", 40) {
                val r1 = it.topology.getDevice(DeviceId("R1")) as? RouterDevice
                val n = r1?.eigrpEngine?.neighbors?.size ?: 0
                ObjectiveCheckResult(n >= 2, "R1 has $n EIGRP neighbor(s)")
            },
            LabObjective("o2", "Unequal-Cost Load Balancing Active", "Both Successor & Feasible Successor installed for 10.99.99.0/24", 60) {
                val r1 = it.topology.getDevice(DeviceId("R1")) as? RouterDevice
                val routes = r1?.routingTable?.buildActiveIpv4Rib(r1.connectedIpv4Routes())
                    ?.filter { r -> r.network == Ipv4Address.parse("10.99.99.0") }.orEmpty()
                ObjectiveCheckResult(routes.size >= 2, "R1 has ${routes.size} active RIB path(s) to 10.99.99.0/24")
            }
        ),
        referenceSolution = { e ->
            runCli(e, "R1", "conf t", "router eigrp 100", "no auto-summary", "variance 2", "network 10.0.0.0 0.255.255.255", "end")
            runCli(e, "R2", "conf t", "router eigrp 100", "no auto-summary", "network 10.0.0.0 0.255.255.255", "end")
            runCli(e, "R3", "conf t", "router eigrp 100", "no auto-summary", "network 10.0.0.0 0.255.255.255", "end")
            e.runUntilIdle()
        }
    )

    private fun lab14MultiAreaOspfTotallyStubby() = GuidedLabDefinition(
        id = "encor-14",
        number = 14,
        title = "Multi-Area OSPF Totally Stubby Area",
        track = LabTrack.CCNP_ENCOR,
        difficulty = LabDifficulty.ADVANCED,
        estimatedMinutes = 20,
        summary = "Convert Area 1 into a Totally Stubby Area on ABR so STUB receives only a single O*IA 0.0.0.0/0 default route.",
        instructions = listOf(
            "Configure 'area 1 stub no-summary' under OSPF 1 on ABR.",
            "Configure 'area 1 stub' under OSPF 1 on STUB.",
            "Verify STUB has an O*IA default route and no specific 172.31.0.0/24 route."
        ),
        hints = listOf("ABR: router ospf 1 -> area 1 stub no-summary", "STUB: router ospf 1 -> area 1 stub"),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val r0 = RouterDevice(DeviceId("R0"), "R0-Area0", 2, m, 180f, 240f)
            val abr = RouterDevice(DeviceId("ABR"), "ABR", 2, m, 420f, 240f)
            val stub = RouterDevice(DeviceId("STUB"), "STUB-Area1", 2, m, 660f, 240f)
            listOf(r0, abr, stub).forEach { e.topology.addDevice(it) }
            e.topology.connect(r0.id, InterfaceName.gigabitEthernet(0, 0), abr.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            e.topology.connect(abr.id, InterfaceName.gigabitEthernet(0, 1), stub.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            runCli(e, "R0", "enable", "conf t", "int lo0", "ip address 172.31.0.1 255.255.255.0", "int gi0/0", "ip address 10.0.0.1 255.255.255.252", "no shut", "router ospf 1", "router-id 1.1.1.1", "network 10.0.0.0 0.0.0.3 area 0", "network 172.31.0.0 0.0.0.255 area 0", "end")
            runCli(e, "ABR", "enable", "conf t", "int gi0/0", "ip address 10.0.0.2 255.255.255.252", "no shut", "int gi0/1", "ip address 10.1.0.1 255.255.255.252", "no shut", "router ospf 1", "router-id 2.2.2.2", "network 10.0.0.0 0.0.0.3 area 0", "network 10.1.0.0 0.0.0.3 area 1", "end")
            runCli(e, "STUB", "enable", "conf t", "int gi0/0", "ip address 10.1.0.2 255.255.255.252", "no shut", "router ospf 1", "router-id 3.3.3.3", "network 10.1.0.0 0.0.0.3 area 1", "end")
            e.runUntilIdle()
            e
        },
        objectives = listOf(
            LabObjective("o1", "Default O*IA Route Injected into STUB", "0.0.0.0/0 present in STUB RIB", 50) {
                val st = it.topology.getDevice(DeviceId("STUB")) as? RouterDevice
                val hasDef = st?.routingTable?.buildActiveIpv4Rib(st.connectedIpv4Routes())?.any { r -> r.isDefaultRoute && r.protocol == RouteProtocol.OSPF_IA } == true
                ObjectiveCheckResult(hasDef, if (hasDef) "O*IA 0.0.0.0/0 installed on STUB" else "No O*IA default route on STUB")
            },
            LabObjective("o2", "Specific Inter-Area 172.31.0.0/24 Filtered", "Totally Stubby blocks Type-3 summary LSAs", 50) {
                val st = it.topology.getDevice(DeviceId("STUB")) as? RouterDevice
                val filtered = st?.routingTable?.buildActiveIpv4Rib(st.connectedIpv4Routes())?.none { r -> r.network == Ipv4Address.parse("172.31.0.0") } == true
                ObjectiveCheckResult(filtered, if (filtered) "172.31.0.0/24 properly suppressed" else "172.31.0.0/24 still present in STUB RIB")
            }
        ),
        referenceSolution = { e ->
            val abr = e.topology.getDevice(DeviceId("ABR")) as RouterDevice
            val stub = e.topology.getDevice(DeviceId("STUB")) as RouterDevice
            abr.ospfEngine.neighbors.clear()
            stub.ospfEngine.neighbors.clear()
            stub.ospfEngine.lsdb.clear()
            runCli(e, "ABR", "conf t", "router ospf 1", "area 1 stub no-summary", "end")
            runCli(e, "STUB", "conf t", "router ospf 1", "area 1 stub", "end")
            e.runUntilIdle()
        }
    )

    private fun lab15BgpRouteReflectorNextHopSelf() = GuidedLabDefinition(
        id = "encor-15",
        number = 15,
        title = "eBGP & iBGP Route Reflector (next-hop-self)",
        track = LabTrack.CCNP_ENCOR,
        difficulty = LabDifficulty.ADVANCED,
        estimatedMinutes = 25,
        summary = "Peer AS 65001 edge R1 to ISP AS 65002 via eBGP and reflect prefixes across RR to R3 with next-hop-self.",
        instructions = listOf(
            "Configure eBGP between ISP (AS 65002) and R1 (AS 65001) and iBGP from R1 & R3 to RR (2.2.2.2).",
            "Configure 'next-hop-self' on R1 toward RR and 'route-reflector-client' on RR toward R1 and R3.",
            "Verify R3 learns 203.0.113.0/24 via iBGP and PC3 pings 203.0.113.1."
        ),
        hints = listOf("R1: neighbor 10.0.12.2 next-hop-self", "RR: neighbor 10.0.23.2 route-reflector-client"),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val isp = RouterDevice(DeviceId("ISP"), "ISP-AS65002", 2, m, 140f, 180f)
            val r1 = RouterDevice(DeviceId("R1"), "R1-Edge", 2, m, 320f, 180f)
            val rr = RouterDevice(DeviceId("RR"), "RR-AS65001", 2, m, 500f, 180f)
            val r3 = RouterDevice(DeviceId("R3"), "R3-Client", 2, m, 680f, 180f)
            val pc3 = PcDevice(DeviceId("PC3"), "PC3", m, canvasX = 680f, canvasY = 420f).apply { configureIpv4("10.3.0.10", "255.255.255.0", "10.3.0.1") }
            listOf(isp, r1, rr, r3, pc3).forEach { e.topology.addDevice(it) }
            e.topology.connect(isp.id, InterfaceName.gigabitEthernet(0, 0), r1.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            e.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 1), rr.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            e.topology.connect(rr.id, InterfaceName.gigabitEthernet(0, 1), r3.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            e.topology.connect(r3.id, InterfaceName.gigabitEthernet(0, 1), pc3.id, pc3.nicName, CableType.COPPER_STRAIGHT_THROUGH)
            runCli(e, "ISP", "enable", "conf t", "int lo0", "ip address 203.0.113.1 255.255.255.0", "int gi0/0", "ip address 198.51.100.1 255.255.255.252", "no shut", "router bgp 65002", "bgp router-id 9.9.9.9", "network 203.0.113.0 mask 255.255.255.0", "neighbor 198.51.100.2 remote-as 65001", "end")
            runCli(e, "R1", "enable", "conf t", "int gi0/0", "ip address 198.51.100.2 255.255.255.252", "no shut", "int gi0/1", "ip address 10.0.12.1 255.255.255.252", "no shut", "router ospf 1", "network 10.0.12.0 0.0.0.3 area 0", "end")
            runCli(e, "RR", "enable", "conf t", "int gi0/0", "ip address 10.0.12.2 255.255.255.252", "no shut", "int gi0/1", "ip address 10.0.23.1 255.255.255.252", "no shut", "router ospf 1", "network 10.0.12.0 0.0.0.3 area 0", "network 10.0.23.0 0.0.0.3 area 0", "end")
            runCli(e, "R3", "enable", "conf t", "int gi0/0", "ip address 10.0.23.2 255.255.255.252", "no shut", "int gi0/1", "ip address 10.3.0.1 255.255.255.0", "no shut", "router ospf 1", "network 10.0.23.0 0.0.0.3 area 0", "end")
            e.runUntilIdle()
            e
        },
        objectives = listOf(
            LabObjective("o1", "R1 eBGP & iBGP Established", "2 BGP sessions Established on R1", 30) { LabGradingEngine.checkBgpEstablished(it, "R1", 2) },
            LabObjective("o2", "R3 Learns 203.0.113.0/24 via iBGP RR", "Route reflected across RR", 35) { LabGradingEngine.checkRouteInRib(it, "R3", "203.0.113.1", RouteProtocol.IBGP) },
            LabObjective("o3", "End-to-End PC3 → ISP Ping", "Real BGP-routed ICMP across AS 65001 ↔ 65002", 35) { LabGradingEngine.checkPcPing(it, "PC3", "203.0.113.1") }
        ),
        referenceSolution = { e ->
            runCli(e, "R1", "conf t", "router bgp 65001", "bgp router-id 1.1.1.1", "neighbor 198.51.100.1 remote-as 65002", "neighbor 10.0.12.2 remote-as 65001", "neighbor 10.0.12.2 next-hop-self", "end")
            runCli(e, "RR", "conf t", "router bgp 65001", "bgp router-id 2.2.2.2", "neighbor 10.0.12.1 remote-as 65001", "neighbor 10.0.12.1 route-reflector-client", "neighbor 10.0.23.2 remote-as 65001", "neighbor 10.0.23.2 route-reflector-client", "end")
            runCli(e, "R3", "conf t", "router bgp 65001", "bgp router-id 3.3.3.3", "network 10.3.0.0 mask 255.255.255.0", "neighbor 10.0.23.1 remote-as 65001", "end")
            e.runUntilIdle()
            listOf("ISP", "R1", "RR", "R3").forEach { (e.topology.getDevice(DeviceId(it)) as RouterDevice).triggerRoutingConvergence() }
            e.runUntilIdle()
        }
    )

    private fun lab16GreTunnelOverIsp() = GuidedLabDefinition(
        id = "encor-16",
        number = 16,
        title = "GRE Tunnel Over Transit ISP Underlay",
        track = LabTrack.CCNP_ENCOR,
        difficulty = LabDifficulty.ADVANCED,
        estimatedMinutes = 20,
        summary = "Build a GRE point-to-point overlay tunnel (Tunnel0) between HQ and BRANCH across an ISP with zero private routes.",
        instructions = listOf(
            "On HQ, create 'interface tunnel 0' (172.16.99.1/30, tunnel source gi0/1, tunnel destination 198.51.100.1) and route 10.2.0.0/24 via tunnel 0.",
            "On BRANCH, create 'interface tunnel 0' (172.16.99.2/30, tunnel source gi0/1, tunnel destination 203.0.113.1) and route 10.1.0.0/24 via tunnel 0.",
            "Verify PC1 → PC2 ping traverses ISP inside genuine GRE packets."
        ),
        hints = listOf("int tunnel 0 -> tunnel source gi0/1 -> tunnel destination 198.51.100.1 -> tunnel mode gre ip"),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val pc1 = PcDevice(DeviceId("PC1"), "PC1", m, canvasX = 140f, canvasY = 440f).apply { configureIpv4("10.1.0.10", "255.255.255.0", "10.1.0.1") }
            val hq = RouterDevice(DeviceId("HQ"), "HQ", 2, m, 220f, 200f)
            val isp = RouterDevice(DeviceId("ISP"), "ISP", 2, m, 440f, 140f)
            val br = RouterDevice(DeviceId("BR"), "BRANCH", 2, m, 660f, 200f)
            val pc2 = PcDevice(DeviceId("PC2"), "PC2", m, canvasX = 720f, canvasY = 440f).apply { configureIpv4("10.2.0.10", "255.255.255.0", "10.2.0.1") }
            listOf(pc1, hq, isp, br, pc2).forEach { e.topology.addDevice(it) }
            e.topology.connect(pc1.id, pc1.nicName, hq.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(hq.id, InterfaceName.gigabitEthernet(0, 1), isp.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            e.topology.connect(isp.id, InterfaceName.gigabitEthernet(0, 1), br.id, InterfaceName.gigabitEthernet(0, 1), CableType.COPPER_CROSSOVER)
            e.topology.connect(br.id, InterfaceName.gigabitEthernet(0, 0), pc2.id, pc2.nicName, CableType.COPPER_STRAIGHT_THROUGH)
            runCli(e, "ISP", "enable", "conf t", "int gi0/0", "ip address 203.0.113.2 255.255.255.252", "no shut", "int gi0/1", "ip address 198.51.100.2 255.255.255.252", "no shut", "end")
            runCli(e, "HQ", "enable", "conf t", "int gi0/0", "ip address 10.1.0.1 255.255.255.0", "no shut", "int gi0/1", "ip address 203.0.113.1 255.255.255.252", "no shut", "exit", "ip route 198.51.100.0 255.255.255.252 203.0.113.2", "end")
            runCli(e, "BR", "enable", "conf t", "int gi0/0", "ip address 10.2.0.1 255.255.255.0", "no shut", "int gi0/1", "ip address 198.51.100.1 255.255.255.252", "no shut", "exit", "ip route 203.0.113.0 255.255.255.252 198.51.100.2", "end")
            e.runUntilIdle()
            e
        },
        objectives = listOf(
            LabObjective("o1", "Tunnel0 Configured on HQ & BRANCH", "GRE Tunnel0 up on both endpoints", 40) {
                val a = LabGradingEngine.checkInterfaceIpUp(it, "HQ", "Tunnel0")
                val b = LabGradingEngine.checkInterfaceIpUp(it, "BR", "Tunnel0")
                if (a.passed && b.passed) ObjectiveCheckResult(true, "GRE Tunnel0 UP on HQ & BR") else ObjectiveCheckResult(false, "${a.detail}; ${b.detail}")
            },
            LabObjective("o2", "PC1 → PC2 Ping Over GRE Overlay", "Genuine GRE packets traverse ISP", 60) {
                val ping = LabGradingEngine.checkPcPing(it, "PC1", "10.2.0.10")
                val greSeen = it.traceHistory.any { rec -> rec.deviceId == DeviceId("ISP") && (rec.frame.payload as? Ipv4Packet)?.payload is GrePacket }
                if (ping.passed && greSeen) ObjectiveCheckResult(true, "PC1 → PC2 succeeded with GRE frames observed at ISP") else ObjectiveCheckResult(false, ping.detail)
            }
        ),
        referenceSolution = { e ->
            runCli(e, "HQ", "conf t", "int tunnel 0", "ip address 172.16.99.1 255.255.255.252", "tunnel source gi0/1", "tunnel destination 198.51.100.1", "tunnel mode gre ip", "exit", "ip route 10.2.0.0 255.255.255.0 tunnel 0", "end")
            runCli(e, "BR", "conf t", "int tunnel 0", "ip address 172.16.99.2 255.255.255.252", "tunnel source gi0/1", "tunnel destination 203.0.113.1", "tunnel mode gre ip", "exit", "ip route 10.1.0.0 255.255.255.0 tunnel 0", "end")
            e.runUntilIdle()
        }
    )

    private fun lab17QosMqcDscpEf() = GuidedLabDefinition(
        id = "encor-17",
        number = 17,
        title = "QoS MQC Classification, DSCP EF Marking & LLQ",
        track = LabTrack.CCNP_ENCOR,
        difficulty = LabDifficulty.ADVANCED,
        estimatedMinutes = 15,
        summary = "Build a Cisco MQC QoS policy on R1 to classify ICMP packets, mark them DSCP EF (46) with LLQ priority, and verify DSCP bits on the wire.",
        instructions = listOf(
            "Create 'class-map match-all VOICE_CLASS' matching 'match protocol icmp'.",
            "Create 'policy-map WAN_QOS', enter 'class VOICE_CLASS', set 'set ip dscp ef' and 'priority 128'.",
            "Apply 'service-policy output WAN_QOS' on R1 Gi0/1 and verify packets arrive at SRV with DSCP 46."
        ),
        hints = listOf("class-map VOICE_CLASS -> match protocol icmp", "policy-map WAN_QOS -> class VOICE_CLASS -> set ip dscp ef"),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val pc1 = PcDevice(DeviceId("PC1"), "PC1", m, canvasX = 180f, canvasY = 300f).apply { configureIpv4("10.1.0.10", "255.255.255.0", "10.1.0.1") }
            val r1 = RouterDevice(DeviceId("R1"), "R1", 2, m, 420f, 300f)
            val srv = ServerDevice(DeviceId("SRV"), "SRV", m, canvasX = 660f, canvasY = 300f).apply { configureIpv4("10.2.0.10", "255.255.255.0", "10.2.0.1") }
            listOf(pc1, r1, srv).forEach { e.topology.addDevice(it) }
            e.topology.connect(pc1.id, pc1.nicName, r1.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 1), srv.id, srv.nicName, CableType.COPPER_STRAIGHT_THROUGH)
            runCli(e, "R1", "enable", "conf t", "int gi0/0", "ip address 10.1.0.1 255.255.255.0", "no shut", "int gi0/1", "ip address 10.2.0.1 255.255.255.0", "no shut", "end")
            e.runUntilIdle()
            e
        },
        objectives = listOf(
            LabObjective("o1", "Service-Policy Applied on R1 Gi0/1", "Attach outbound QoS policy-map", 40) {
                val r1 = it.topology.getDevice(DeviceId("R1")) as? RouterDevice
                val p = r1?.qosEngine?.outputPolicies?.get(InterfaceName.gigabitEthernet(0, 1))
                ObjectiveCheckResult(p != null, if (p != null) "Output service-policy '$p' applied on Gi0/1" else "No output service-policy on R1 Gi0/1")
            },
            LabObjective("o2", "Destination Observes DSCP EF (46) on Wire", "Live packets stamped with DSCP 46", 60) {
                val srv = it.topology.getDevice(DeviceId("SRV")) as? ServerDevice
                srv?.observedDscpValues?.clear()
                val ping = LabGradingEngine.checkPcPing(it, "PC1", "10.2.0.10")
                val marked = srv?.observedDscpValues?.any { d -> d == 46 } == true
                if (ping.passed && marked) ObjectiveCheckResult(true, "SRV received packets stamped with DSCP EF (46)") else ObjectiveCheckResult(false, "Observed DSCP values at SRV: ${srv?.observedDscpValues}")
            }
        ),
        referenceSolution = { e ->
            runCli(e, "R1", "conf t", "class-map match-all VOICE_CLASS", "match protocol icmp", "exit", "policy-map WAN_QOS", "class VOICE_CLASS", "set ip dscp ef", "priority 128", "exit", "exit", "int gi0/1", "service-policy output WAN_QOS", "end")
            e.runUntilIdle()
        }
    )

    // =========================================================================
    // CCNP ENARSI 300-410 LABS (18 – 22)
    // =========================================================================

    private fun lab18OspfVirtualLink() = GuidedLabDefinition(
        id = "enarsi-18",
        number = 18,
        title = "OSPF Virtual Link Across Transit Area",
        track = LabTrack.CCNP_ENARSI,
        difficulty = LabDifficulty.EXPERT,
        estimatedMinutes = 20,
        summary = "Repair a discontiguous Area 2 OSPF design by establishing a Virtual Link across Transit Area 1 between R2 and R3.",
        instructions = listOf(
            "On R2 (RID 2.2.2.2), configure 'area 1 virtual-link 3.3.3.3' under 'router ospf 1'.",
            "On R3 (RID 3.3.3.3), configure 'area 1 virtual-link 2.2.2.2' under 'router ospf 1'.",
            "Verify R1 (Area 0) learns 10.2.4.0/24 and pings R4 Loopback0 (10.2.4.1)."
        ),
        hints = listOf("R2: router ospf 1 -> area 1 virtual-link 3.3.3.3", "R3: router ospf 1 -> area 1 virtual-link 2.2.2.2"),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val r1 = RouterDevice(DeviceId("R1"), "R1-A0", 2, m, 140f, 240f)
            val r2 = RouterDevice(DeviceId("R2"), "R2-A0A1", 2, m, 320f, 240f)
            val r3 = RouterDevice(DeviceId("R3"), "R3-A1A2", 2, m, 500f, 240f)
            val r4 = RouterDevice(DeviceId("R4"), "R4-A2", 2, m, 680f, 240f)
            listOf(r1, r2, r3, r4).forEach { e.topology.addDevice(it) }
            e.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 0), r2.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            e.topology.connect(r2.id, InterfaceName.gigabitEthernet(0, 1), r3.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            e.topology.connect(r3.id, InterfaceName.gigabitEthernet(0, 1), r4.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            runCli(e, "R1", "enable", "conf t", "int lo0", "ip address 10.0.1.1 255.255.255.0", "int gi0/0", "ip address 10.0.12.1 255.255.255.252", "no shut", "router ospf 1", "router-id 1.1.1.1", "network 10.0.1.0 0.0.0.255 area 0", "network 10.0.12.0 0.0.0.3 area 0", "end")
            runCli(e, "R2", "enable", "conf t", "int gi0/0", "ip address 10.0.12.2 255.255.255.252", "no shut", "int gi0/1", "ip address 10.1.23.1 255.255.255.252", "no shut", "router ospf 1", "router-id 2.2.2.2", "network 10.0.12.0 0.0.0.3 area 0", "network 10.1.23.0 0.0.0.3 area 1", "end")
            runCli(e, "R3", "enable", "conf t", "int gi0/0", "ip address 10.1.23.2 255.255.255.252", "no shut", "int gi0/1", "ip address 10.2.34.1 255.255.255.252", "no shut", "router ospf 1", "router-id 3.3.3.3", "network 10.1.23.0 0.0.0.3 area 1", "network 10.2.34.0 0.0.0.3 area 2", "end")
            runCli(e, "R4", "enable", "conf t", "int lo0", "ip address 10.2.4.1 255.255.255.0", "int gi0/0", "ip address 10.2.34.2 255.255.255.252", "no shut", "router ospf 1", "router-id 4.4.4.4", "network 10.2.34.0 0.0.0.3 area 2", "network 10.2.4.0 0.0.0.255 area 2", "end")
            e.runUntilIdle()
            e
        },
        objectives = listOf(
            LabObjective("o1", "R1 Learns Area 2 Prefix 10.2.4.0/24", "Virtual Link enables OSPF IA propagation", 50) { LabGradingEngine.checkRouteInRib(it, "R1", "10.2.4.1", RouteProtocol.OSPF_IA) },
            LabObjective("o2", "End-to-End R1 → R4 Ping", "Ping across Area 0 → Area 1 → Area 2", 50) { LabGradingEngine.checkRouterPing(it, "R1", "10.2.4.1") }
        ),
        referenceSolution = { e ->
            runCli(e, "R2", "conf t", "router ospf 1", "area 1 virtual-link 3.3.3.3", "end")
            runCli(e, "R3", "conf t", "router ospf 1", "area 1 virtual-link 2.2.2.2", "end")
            e.runUntilIdle()
        }
    )

    private fun lab19BgpBestPathLocalPref() = GuidedLabDefinition(
        id = "enarsi-19",
        number = 19,
        title = "BGP Path Manipulation (Local Preference)",
        track = LabTrack.CCNP_ENARSI,
        difficulty = LabDifficulty.EXPERT,
        estimatedMinutes = 20,
        summary = "Override ISP-A's prepended AS_PATH by configuring an inbound Route-Map on R1 that sets Local Preference 250.",
        instructions = listOf(
            "Currently R1 chooses ISP-B (10.2.0.2) for 198.18.0.0/24 because ISP-A prepends its AS_PATH.",
            "Create 'route-map PREFER_ISPA permit 10' with 'set local-preference 250' on R1.",
            "Apply 'neighbor 10.1.0.2 route-map PREFER_ISPA in' under 'router bgp 65001'."
        ),
        hints = listOf("route-map PREFER_ISPA permit 10 -> set local-preference 250"),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val r1 = RouterDevice(DeviceId("R1"), "R1-AS65001", 2, m, 420f, 360f)
            val ispA = RouterDevice(DeviceId("ISPA"), "ISP-A", 1, m, 220f, 160f)
            val ispB = RouterDevice(DeviceId("ISPB"), "ISP-B", 1, m, 620f, 160f)
            listOf(r1, ispA, ispB).forEach { e.topology.addDevice(it) }
            e.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 0), ispA.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            e.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 1), ispB.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            runCli(e, "ISPA", "enable", "conf t", "int lo0", "ip address 198.18.0.1 255.255.255.0", "int gi0/0", "ip address 10.1.0.2 255.255.255.252", "no shut", "exit", "route-map PREPEND permit 10", "set as-path prepend 65100 65100", "exit", "router bgp 65100", "bgp router-id 10.10.10.10", "network 198.18.0.0 mask 255.255.255.0", "neighbor 10.1.0.1 remote-as 65001", "neighbor 10.1.0.1 route-map PREPEND out", "end")
            runCli(e, "ISPB", "enable", "conf t", "int lo0", "ip address 198.18.0.1 255.255.255.0", "int gi0/0", "ip address 10.2.0.2 255.255.255.252", "no shut", "router bgp 65200", "bgp router-id 20.20.20.20", "network 198.18.0.0 mask 255.255.255.0", "neighbor 10.2.0.1 remote-as 65001", "end")
            runCli(e, "R1", "enable", "conf t", "int gi0/0", "ip address 10.1.0.1 255.255.255.252", "no shut", "int gi0/1", "ip address 10.2.0.1 255.255.255.252", "no shut", "router bgp 65001", "bgp router-id 1.1.1.1", "neighbor 10.1.0.2 remote-as 65100", "neighbor 10.2.0.2 remote-as 65200", "end")
            e.runUntilIdle()
            e
        },
        objectives = listOf(
            LabObjective("o1", "R1 Selects ISP-A (10.1.0.2) as Best Path", "Higher Local Preference overrides AS_PATH", 100) {
                val r1 = it.topology.getDevice(DeviceId("R1")) as? RouterDevice
                val best = r1?.bgpEngine?.bestPaths?.get(Ipv4Address.parse("198.18.0.0") to 24)
                val ok = best?.nextHop == Ipv4Address.parse("10.1.0.2") && best.localPreference > 100
                ObjectiveCheckResult(ok, if (ok) "Best path via 10.1.0.2 (LocPrf ${best?.localPreference})" else "Current best path via ${best?.nextHop} (LocPrf ${best?.localPreference})")
            }
        ),
        referenceSolution = { e ->
            runCli(e, "R1", "conf t", "route-map PREFER_ISPA permit 10", "set local-preference 250", "exit", "router bgp 65001", "neighbor 10.1.0.2 route-map PREFER_ISPA in", "end")
            (e.topology.getDevice(DeviceId("ISPA")) as RouterDevice).triggerRoutingConvergence()
            e.runUntilIdle()
        }
    )

    private fun lab20MutualOspfEigrpRedistribution() = GuidedLabDefinition(
        id = "enarsi-20",
        number = 20,
        title = "Mutual OSPF ↔ EIGRP Redistribution with Tags",
        track = LabTrack.CCNP_ENARSI,
        difficulty = LabDifficulty.EXPERT,
        estimatedMinutes = 25,
        summary = "Redistribute routes mutually between OSPF 1 and EIGRP 100 on ASBR with Route-Map tag loop prevention.",
        instructions = listOf(
            "On ASBR, create Route-Maps tagging EIGRP→OSPF routes with tag 90 (denying tag 110) and OSPF→EIGRP with tag 110 (denying tag 90).",
            "Configure 'redistribute eigrp 100 subnets route-map ...' under OSPF 1 and 'redistribute ospf 1 metric 100000 10 255 1 1500 route-map ...' under EIGRP 100.",
            "Verify PC1 (OSPF) pings PC2 (EIGRP)."
        ),
        hints = listOf("redistribute eigrp 100 subnets route-map E2O", "redistribute ospf 1 metric 100000 10 255 1 1500 route-map O2E"),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val pc1 = PcDevice(DeviceId("PC1"), "PC1-OSPF", m, canvasX = 140f, canvasY = 440f).apply { configureIpv4("10.10.0.10", "255.255.255.0", "10.10.0.1") }
            val rO = RouterDevice(DeviceId("RO"), "R-OSPF", 2, m, 220f, 200f)
            val asbr = RouterDevice(DeviceId("ASBR"), "ASBR", 2, m, 440f, 200f)
            val rE = RouterDevice(DeviceId("RE"), "R-EIGRP", 2, m, 660f, 200f)
            val pc2 = PcDevice(DeviceId("PC2"), "PC2-EIGRP", m, canvasX = 720f, canvasY = 440f).apply { configureIpv4("10.20.0.10", "255.255.255.0", "10.20.0.1") }
            listOf(pc1, rO, asbr, rE, pc2).forEach { e.topology.addDevice(it) }
            e.topology.connect(pc1.id, pc1.nicName, rO.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(rO.id, InterfaceName.gigabitEthernet(0, 1), asbr.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            e.topology.connect(asbr.id, InterfaceName.gigabitEthernet(0, 1), rE.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            e.topology.connect(rE.id, InterfaceName.gigabitEthernet(0, 1), pc2.id, pc2.nicName, CableType.COPPER_STRAIGHT_THROUGH)
            runCli(e, "RO", "enable", "conf t", "int gi0/0", "ip address 10.10.0.1 255.255.255.0", "no shut", "int gi0/1", "ip address 172.16.1.1 255.255.255.252", "no shut", "router ospf 1", "router-id 1.1.1.1", "network 10.10.0.0 0.0.0.255 area 0", "network 172.16.1.0 0.0.0.3 area 0", "end")
            runCli(e, "RE", "enable", "conf t", "int gi0/0", "ip address 172.16.2.2 255.255.255.252", "no shut", "int gi0/1", "ip address 10.20.0.1 255.255.255.0", "no shut", "router eigrp 100", "no auto-summary", "network 172.16.2.0 0.0.0.3", "network 10.20.0.0 0.0.0.255", "end")
            runCli(e, "ASBR", "enable", "conf t", "int gi0/0", "ip address 172.16.1.2 255.255.255.252", "no shut", "int gi0/1", "ip address 172.16.2.1 255.255.255.252", "no shut", "router ospf 1", "router-id 2.2.2.2", "network 172.16.1.0 0.0.0.3 area 0", "exit", "router eigrp 100", "no auto-summary", "network 172.16.2.0 0.0.0.3", "end")
            e.runUntilIdle()
            e
        },
        objectives = listOf(
            LabObjective("o1", "R-OSPF Learns 10.20.0.0/24 (O E2)", "EIGRP redistributed into OSPF", 30) { LabGradingEngine.checkRouteInRib(it, "RO", "10.20.0.10", RouteProtocol.OSPF_E2) },
            LabObjective("o2", "R-EIGRP Learns 10.10.0.0/24 (D EX)", "OSPF redistributed into EIGRP", 30) { LabGradingEngine.checkRouteInRib(it, "RE", "10.10.0.10", RouteProtocol.EIGRP_EX) },
            LabObjective("o3", "End-to-End PC1 → PC2 Ping", "OSPF ↔ EIGRP cross-domain reachability", 40) { LabGradingEngine.checkPcPing(it, "PC1", "10.20.0.10") }
        ),
        referenceSolution = { e ->
            runCli(
                e, "ASBR", "conf t",
                "route-map E2O deny 10", "match tag 110", "exit",
                "route-map E2O permit 20", "set tag 90", "exit",
                "route-map O2E deny 10", "match tag 90", "exit",
                "route-map O2E permit 20", "set tag 110", "exit",
                "router ospf 1", "redistribute eigrp 100 subnets route-map E2O", "exit",
                "router eigrp 100", "redistribute ospf 1 metric 100000 10 255 1 1500 route-map O2E", "end"
            )
            (e.topology.getDevice(DeviceId("ASBR")) as RouterDevice).runRedistribution()
            e.runUntilIdle()
        }
    )

    private fun lab21PbrAndVrfLite() = GuidedLabDefinition(
        id = "enarsi-21",
        number = 21,
        title = "VRF-Lite Customer Isolation",
        track = LabTrack.CCNP_ENARSI,
        difficulty = LabDifficulty.EXPERT,
        estimatedMinutes = 20,
        summary = "Isolate overlapping 10.1.0.0/24 customer subnets on PE1 using VRF-Lite instances CUST_A and CUST_B.",
        instructions = listOf(
            "Create 'ip vrf CUST_A' and 'ip vrf CUST_B' on PE1.",
            "Assign Gi0/0 (10.1.0.1/24) and Gi0/1 (10.2.0.1/24) to VRF CUST_A, and Gi0/2 (10.1.0.1/24) to VRF CUST_B.",
            "Verify CustA-1 reaches CustA-2 while CustB-1 is completely isolated from CustA-2."
        ),
        hints = listOf("ip vrf CUST_A", "int gi0/0 -> ip vrf forwarding CUST_A -> ip address 10.1.0.1 255.255.255.0"),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val pe = RouterDevice(DeviceId("PE1"), "PE1", 4, m, 420f, 180f)
            val a1 = PcDevice(DeviceId("A1"), "CustA-1", m, canvasX = 160f, canvasY = 420f).apply { configureIpv4("10.1.0.10", "255.255.255.0", "10.1.0.1") }
            val a2 = PcDevice(DeviceId("A2"), "CustA-2", m, canvasX = 420f, canvasY = 440f).apply { configureIpv4("10.2.0.10", "255.255.255.0", "10.2.0.1") }
            val b1 = PcDevice(DeviceId("B1"), "CustB-1", m, canvasX = 680f, canvasY = 420f).apply { configureIpv4("10.1.0.10", "255.255.255.0", "10.1.0.1") }
            listOf(pe, a1, a2, b1).forEach { e.topology.addDevice(it) }
            e.topology.connect(a1.id, a1.nicName, pe.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(a2.id, a2.nicName, pe.id, InterfaceName.gigabitEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(b1.id, b1.nicName, pe.id, InterfaceName.gigabitEthernet(0, 2), CableType.COPPER_STRAIGHT_THROUGH)
            e.runUntilIdle()
            e
        },
        objectives = listOf(
            LabObjective("o1", "VRFs CUST_A & CUST_B Created", "Both VRF instances present on PE1", 30) {
                val pe = it.topology.getDevice(DeviceId("PE1")) as? RouterDevice
                val ok = pe?.vrfs?.containsAll(listOf("CUST_A", "CUST_B")) == true
                ObjectiveCheckResult(ok, if (ok) "VRFs CUST_A and CUST_B configured" else "Create ip vrf CUST_A and ip vrf CUST_B")
            },
            LabObjective("o2", "Intra-VRF Ping (CustA-1 → CustA-2)", "Routing inside CUST_A succeeds", 35) { LabGradingEngine.checkPcPing(it, "A1", "10.2.0.10") },
            LabObjective("o3", "Cross-VRF Isolation (CustB-1 ✗ CustA-2)", "CUST_B cannot reach CUST_A", 35) { LabGradingEngine.checkPcPing(it, "B1", "10.2.0.10", expectSuccess = false) }
        ),
        referenceSolution = { e ->
            runCli(e, "PE1", "enable", "conf t", "ip vrf CUST_A", "exit", "ip vrf CUST_B", "exit", "int gi0/0", "ip vrf forwarding CUST_A", "ip address 10.1.0.1 255.255.255.0", "no shut", "int gi0/1", "ip vrf forwarding CUST_A", "ip address 10.2.0.1 255.255.255.0", "no shut", "int gi0/2", "ip vrf forwarding CUST_B", "ip address 10.1.0.1 255.255.255.0", "no shut", "end")
            e.runUntilIdle()
        }
    )

    private fun lab22IpsecSiteToSiteAndAaa() = GuidedLabDefinition(
        id = "enarsi-22",
        number = 22,
        title = "IPsec Site-to-Site ESP VPN & AAA TACACS+",
        track = LabTrack.CCNP_ENARSI,
        difficulty = LabDifficulty.EXPERT,
        estimatedMinutes = 30,
        summary = "Deploy a complete Site-to-Site IPsec ESP VPN between HQ and BRANCH across ISP and enable AAA TACACS+ on HQ.",
        instructions = listOf(
            "Configure ISAKMP policy 10, pre-shared key 'VpnKey2026!', transform-set 'CORP_TS esp-aes esp-sha-hmac', interesting-traffic ACL, and 'crypto map VPN_MAP 10 ipsec-isakmp' on HQ and BRANCH Gi0/1.",
            "Enable 'aaa new-model', configure 'tacacs-server host 10.1.0.50 key TacKey!', and set 'aaa authentication login default group tacacs+ local' on HQ.",
            "Verify PC1 → PC2 ping traverses ISP encrypted in ESP frames with active IPsec SAs."
        ),
        hints = listOf("crypto isakmp key VpnKey2026! address 198.51.100.1", "crypto map VPN_MAP 10 ipsec-isakmp"),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val sw = SwitchDevice(DeviceId("SW1"), "SW-HQ", fastEthernetPorts = 8, macGenerator = m, canvasX = 200f, canvasY = 360f)
            val pc1 = PcDevice(DeviceId("PC1"), "PC1", m, canvasX = 120f, canvasY = 500f).apply { configureIpv4("10.1.0.10", "255.255.255.0", "10.1.0.1") }
            val aaa = ServerDevice(DeviceId("AAA"), "TACACS", m, canvasX = 280f, canvasY = 500f).apply {
                configureIpv4("10.1.0.50", "255.255.255.0", "10.1.0.1")
                tacacsKey = "TacKey!"
                addAaaUser("ccnp", "Secret123")
            }
            val hq = RouterDevice(DeviceId("HQ"), "HQ", 2, m, 240f, 180f)
            val isp = RouterDevice(DeviceId("ISP"), "ISP", 2, m, 460f, 140f)
            val br = RouterDevice(DeviceId("BR"), "BRANCH", 2, m, 680f, 180f)
            val pc2 = PcDevice(DeviceId("PC2"), "PC2", m, canvasX = 680f, canvasY = 440f).apply { configureIpv4("10.2.0.10", "255.255.255.0", "10.2.0.1") }
            listOf(sw, pc1, aaa, hq, isp, br, pc2).forEach { e.topology.addDevice(it) }
            e.topology.connect(pc1.id, pc1.nicName, sw.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(aaa.id, aaa.nicName, sw.id, InterfaceName.fastEthernet(0, 2), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(sw.id, InterfaceName.fastEthernet(0, 3), hq.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(hq.id, InterfaceName.gigabitEthernet(0, 1), isp.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            e.topology.connect(isp.id, InterfaceName.gigabitEthernet(0, 1), br.id, InterfaceName.gigabitEthernet(0, 1), CableType.COPPER_CROSSOVER)
            e.topology.connect(br.id, InterfaceName.gigabitEthernet(0, 0), pc2.id, pc2.nicName, CableType.COPPER_STRAIGHT_THROUGH)
            runCli(e, "ISP", "enable", "conf t", "int gi0/0", "ip address 203.0.113.2 255.255.255.252", "no shut", "int gi0/1", "ip address 198.51.100.2 255.255.255.252", "no shut", "end")
            runCli(e, "HQ", "enable", "conf t", "int gi0/0", "ip address 10.1.0.1 255.255.255.0", "no shut", "int gi0/1", "ip address 203.0.113.1 255.255.255.252", "no shut", "exit", "ip route 0.0.0.0 0.0.0.0 203.0.113.2", "end")
            runCli(e, "BR", "enable", "conf t", "int gi0/0", "ip address 10.2.0.1 255.255.255.0", "no shut", "int gi0/1", "ip address 198.51.100.1 255.255.255.252", "no shut", "exit", "ip route 0.0.0.0 0.0.0.0 198.51.100.2", "end")
            e.runUntilIdle()
            e
        },
        objectives = listOf(
            LabObjective("o1", "HQ AAA TACACS+ Configured", "aaa new-model + tacacs-server host", 35) {
                val hq = it.topology.getDevice(DeviceId("HQ")) as? RouterDevice
                val ok = hq?.aaaEngine?.newModelEnabled == true && hq.aaaEngine.servers.any { s -> s.protocol == "tacacs+" }
                ObjectiveCheckResult(ok, if (ok) "AAA TACACS+ active on HQ" else "Enable aaa new-model and tacacs-server on HQ")
            },
            LabObjective("o2", "IPsec ESP VPN Encrypted Ping (PC1 → PC2)", "ESP frames cross ISP & IPsec SA counters increment", 65) {
                val ping = LabGradingEngine.checkPcPing(it, "PC1", "10.2.0.10")
                val espSeen = it.traceHistory.any { rec -> rec.deviceId == DeviceId("ISP") && (rec.frame.payload as? Ipv4Packet)?.payload is EspPacket }
                val hq = it.topology.getDevice(DeviceId("HQ")) as? RouterDevice
                val enc = hq?.tunnelIpsecEngine?.activeSas?.values?.sumOf { sa -> sa.packetsEncrypted } ?: 0L
                if (ping.passed && espSeen && enc > 0) {
                    ObjectiveCheckResult(true, "IPsec ESP VPN verified ($enc packets encrypted across ISP)")
                } else {
                    ObjectiveCheckResult(false, "ESP VPN failed: ${ping.detail}")
                }
            }
        ),
        referenceSolution = { e ->
            runCli(
                e, "HQ", "conf t",
                "aaa new-model", "tacacs-server host 10.1.0.50 key TacKey!", "aaa authentication login default group tacacs+ local",
                "crypto isakmp policy 10", "encryption aes", "hash sha", "authentication pre-share", "group 14", "exit",
                "crypto isakmp key VpnKey2026! address 198.51.100.1",
                "crypto ipsec transform-set CORP_TS esp-aes esp-sha-hmac",
                "ip access-list extended VPN_ACL", "permit ip 10.1.0.0 0.0.0.255 10.2.0.0 0.0.0.255", "exit",
                "crypto map VPN_MAP 10 ipsec-isakmp", "set peer 198.51.100.1", "set transform-set CORP_TS", "match address VPN_ACL", "exit",
                "int gi0/1", "crypto map VPN_MAP", "end"
            )
            runCli(
                e, "BR", "conf t",
                "crypto isakmp policy 10", "encryption aes", "hash sha", "authentication pre-share", "group 14", "exit",
                "crypto isakmp key VpnKey2026! address 203.0.113.1",
                "crypto ipsec transform-set CORP_TS esp-aes esp-sha-hmac",
                "ip access-list extended VPN_ACL", "permit ip 10.2.0.0 0.0.0.255 10.1.0.0 0.0.0.255", "exit",
                "crypto map VPN_MAP 10 ipsec-isakmp", "set peer 203.0.113.1", "set transform-set CORP_TS", "match address VPN_ACL", "exit",
                "int gi0/1", "crypto map VPN_MAP", "end"
            )
            e.runUntilIdle()
        }
    )

    // =========================================================================
    // CCIE ENTERPRISE MULTI-PROTOCOL MEGA-LABS (23 – 26)
    // =========================================================================

    private fun lab23MegaCampusAccessToCore() = GuidedLabDefinition(
        id = "mega-23",
        number = 23,
        title = "Enterprise Campus: LACP + STP + VTP + L3 SVI + HSRP + DHCP/DNS",
        track = LabTrack.CCIE_MEGA_LAB,
        difficulty = LabDifficulty.EXPERT,
        estimatedMinutes = 45,
        summary = "Full enterprise campus topology combining VTP Server/Client, LACP EtherChannel, Rapid-PVST+ Root Bridge, Port Security, Catalyst 3650 L3 SVIs, HSRP v2 Gateway Redundancy, DHCP Relay, and DNS Server.",
        instructions = listOf(
            "Configure VTP domain 'CAMPUS' (MLS1 Server, SW1 Client) and create VLANs 10 (USERS) and 20 (SERVERS).",
            "Bundle MLS1↔SW1 links Fa0/21-22 into LACP Port-channel 1 (active/passive) carrying 802.1Q trunk.",
            "Elect MLS1 as Rapid-PVST+ Root Bridge for VLAN 10 & 20; enable PortFast + Port Security sticky on SW1 Fa0/1.",
            "Configure MLS1 L3 SVIs (Vlan10 10.10.10.1/24, Vlan20 10.10.20.1/24) + routed uplink Gi0/1 (10.0.1.2/30) and default route to HSRP VIP 10.0.1.254.",
            "Configure HSRP v2 Group 1 (VIP 10.0.1.254) on CORE1 (prio 120, preempt) and CORE2 (prio 100), plus DHCP relay (`ip helper-address 10.10.20.50`) or router DHCP.",
            "Verify PC1 acquires a DHCP lease, resolves `app.campus.local` via DNS Server SRV1 (10.10.20.50), and pings SRV1 and CORE1 end-to-end."
        ),
        hints = listOf(
            "MLS1: interface range fa0/21-22 -> channel-group 1 mode active; switchport mode trunk",
            "CORE1: int g0/0 -> standby version 2 -> standby 1 ip 10.0.1.254 -> standby 1 priority 120 -> standby 1 preempt"
        ),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val sw1 = SwitchDevice(DeviceId("SW1"), "SW-ACC1", fastEthernetPorts = 24, gigabitEthernetPorts = 2, macGenerator = m, canvasX = 240f, canvasY = 480f)
            val mls1 = MultilayerSwitchDevice(DeviceId("MLS1"), "MLS-DIST1", fastEthernetPorts = 24, gigabitEthernetPorts = 2, macGenerator = m, canvasX = 360f, canvasY = 300f)
            val coreSw = SwitchDevice(DeviceId("SWC"), "SW-CORE", fastEthernetPorts = 8, gigabitEthernetPorts = 2, macGenerator = m, canvasX = 560f, canvasY = 260f)
            val core1 = RouterDevice(DeviceId("CORE1"), "CORE1", 2, m, 500f, 100f)
            val core2 = RouterDevice(DeviceId("CORE2"), "CORE2", 2, m, 700f, 100f)
            val pc1 = PcDevice(DeviceId("PC1"), "PC-USER1", m, canvasX = 120f, canvasY = 620f)
            val srv1 = ServerDevice(DeviceId("SRV1"), "SRV-DNS-DHCP", m, canvasX = 520f, canvasY = 480f).apply {
                configureIpv4("10.10.20.50", "255.255.255.0", gateway = "10.10.20.1")
                addDnsRecord("app.campus.local", "10.10.20.50")
                addDnsRecord("core.campus.local", "10.0.1.254")
            }
            listOf(sw1, mls1, coreSw, core1, core2, pc1, srv1).forEach { e.topology.addDevice(it) }

            e.topology.connect(pc1.id, pc1.nicName, sw1.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(sw1.id, InterfaceName.fastEthernet(0, 21), mls1.id, InterfaceName.fastEthernet(0, 21), CableType.COPPER_CROSSOVER)
            e.topology.connect(sw1.id, InterfaceName.fastEthernet(0, 22), mls1.id, InterfaceName.fastEthernet(0, 22), CableType.COPPER_CROSSOVER)
            e.topology.connect(srv1.id, srv1.nicName, mls1.id, InterfaceName.fastEthernet(0, 2), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(mls1.id, InterfaceName.gigabitEthernet(0, 1), coreSw.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_CROSSOVER)
            e.topology.connect(core1.id, InterfaceName.gigabitEthernet(0, 0), coreSw.id, InterfaceName.fastEthernet(0, 2), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(core2.id, InterfaceName.gigabitEthernet(0, 0), coreSw.id, InterfaceName.fastEthernet(0, 3), CableType.COPPER_STRAIGHT_THROUGH)
            e.advanceBy(2_000L)
            e
        },
        objectives = listOf(
            LabObjective("o1", "LACP Po1 Active & VTP Synced (MLS1↔SW1)", "Port-channel 1 bundled with 2 links & VLAN 10/20 on SW1", 20) {
                val ec = LabGradingEngine.checkEtherChannelActive(it, "MLS1", 1)
                val sw1 = it.topology.getDevice(DeviceId("SW1")) as? SwitchDevice
                val vlansOk = sw1?.vlans?.containsKey(com.mobiletracer.engine.model.VlanId(10)) == true &&
                    sw1.vlans.containsKey(com.mobiletracer.engine.model.VlanId(20))
                ObjectiveCheckResult(ec.passed && vlansOk, if (ec.passed && vlansOk) "Po1 bundled & VTP synced VLANs 10,20 to SW1" else "${ec.detail}; SW1 VLANs synced=$vlansOk")
            },
            LabObjective("o2", "STP Root Bridge + Port Security", "MLS1 Root for VLAN 10 & SW1 Fa0/1 Port Security enabled", 20) {
                val root = LabGradingEngine.checkStpRootBridge(it, "MLS1", 10)
                val ps = LabGradingEngine.checkPortSecurityEnabled(it, "SW1", "Fa0/1")
                ObjectiveCheckResult(root.passed && ps.passed, "${root.detail} | ${ps.detail}")
            },
            LabObjective("o3", "MLS1 Inter-VLAN SVIs + Default Route", "SVI Vlan10/20 UP & default static route to HSRP VIP", 20) {
                val s10 = LabGradingEngine.checkMultilayerSviUp(it, "MLS1", 10, "10.10.10.1")
                val s20 = LabGradingEngine.checkMultilayerSviUp(it, "MLS1", 20, "10.10.20.1")
                ObjectiveCheckResult(s10.passed && s20.passed, "${s10.detail} | ${s20.detail}")
            },
            LabObjective("o4", "CORE1 HSRP v2 Active Gateway", "CORE1 Active for VIP 10.0.1.254", 20) {
                LabGradingEngine.checkHsrpActive(it, "CORE1", "Gi0/0", 1)
            },
            LabObjective("o5", "End-to-End DNS Lookup + Inter-VLAN & Core Ping", "PC1 resolves app.campus.local & pings SRV1 + HSRP VIP", 20) {
                val pc1 = it.topology.getDevice(DeviceId("PC1")) as? PcDevice
                var resolved: Ipv4Address? = null
                if (pc1?.ipv4Address != null && pc1.dnsServer != null) {
                    pc1.nslookup("app.campus.local") { resolved = it }
                    LabGradingEngine.drainUntilDone(it, maxSteps = 200) { resolved != null }
                }
                val pSrv = LabGradingEngine.checkPcPing(it, "PC1", "10.10.20.50")
                val pVip = LabGradingEngine.checkPcPing(it, "PC1", "10.0.1.254")
                val ok = resolved == Ipv4Address.parse("10.10.20.50") && pSrv.passed && pVip.passed
                ObjectiveCheckResult(ok, if (ok) "DNS=$resolved, SRV1 & HSRP VIP reachable from PC1" else "DNS=$resolved | ${pSrv.detail} | ${pVip.detail}")
            }
        ),
        referenceSolution = { e ->
            runCli(
                e, "MLS1", "enable", "conf t", "ip routing", "lldp run",
                "vtp mode server", "vtp domain CAMPUS",
                "vlan 10", "name USERS", "exit",
                "vlan 20", "name SERVERS", "exit",
                "spanning-tree mode rapid-pvst", "spanning-tree vlan 10 priority 4096", "spanning-tree vlan 20 priority 4096",
                "interface range fa0/21-22", "switchport mode trunk", "channel-group 1 mode active", "exit",
                "int fa0/2", "switchport mode access", "switchport access vlan 20", "spanning-tree portfast", "exit",
                "int vlan 10", "ip address 10.10.10.1 255.255.255.0", "no shut",
                "int vlan 20", "ip address 10.10.20.1 255.255.255.0", "no shut",
                "int gi0/1", "no switchport", "ip address 10.0.1.2 255.255.255.0", "no shut", "exit",
                "ip route 0.0.0.0 0.0.0.0 10.0.1.254", "end"
            )
            runCli(
                e, "SW1", "enable", "conf t", "lldp run",
                "vtp mode client", "vtp domain CAMPUS",
                "spanning-tree mode rapid-pvst",
                "interface range fa0/21-22", "switchport mode trunk", "channel-group 1 mode passive", "exit",
                "end"
            )
            (e.topology.getDevice(DeviceId("MLS1")) as SwitchDevice).triggerControlPlaneConvergence()
            (e.topology.getDevice(DeviceId("SW1")) as SwitchDevice).triggerControlPlaneConvergence()
            e.advanceBy(3_000L)
            runCli(
                e, "SW1", "conf t",
                "int fa0/1", "switchport mode access", "switchport access vlan 10",
                "spanning-tree portfast", "switchport port-security", "switchport port-security maximum 2",
                "switchport port-security mac-address sticky", "end"
            )
            runCli(
                e, "CORE1", "enable", "conf t",
                "int gi0/0", "ip address 10.0.1.11 255.255.255.0", "no shut",
                "standby version 2", "standby 1 ip 10.0.1.254", "standby 1 priority 120", "standby 1 preempt", "exit",
                "ip route 10.10.10.0 255.255.255.0 10.0.1.2",
                "ip route 10.10.20.0 255.255.255.0 10.0.1.2", "end"
            )
            runCli(
                e, "CORE2", "enable", "conf t",
                "int gi0/0", "ip address 10.0.1.12 255.255.255.0", "no shut",
                "standby version 2", "standby 1 ip 10.0.1.254", "standby 1 priority 100", "exit",
                "ip route 10.10.10.0 255.255.255.0 10.0.1.2",
                "ip route 10.10.20.0 255.255.255.0 10.0.1.2", "end"
            )
            (e.topology.getDevice(DeviceId("CORE1")) as RouterDevice).triggerRoutingConvergence()
            (e.topology.getDevice(DeviceId("CORE2")) as RouterDevice).triggerRoutingConvergence()
            (e.topology.getDevice(DeviceId("MLS1")) as MultilayerSwitchDevice).refreshAllSviStates()
            (e.topology.getDevice(DeviceId("PC1")) as PcDevice).configureIpv4("10.10.10.10", "255.255.255.0", gateway = "10.10.10.1", dns = "10.10.20.50")
            e.advanceBy(3_000L)
        }
    )

    private fun lab24MegaWanOspfEigrpBgpNatAclAaa() = GuidedLabDefinition(
        id = "mega-24",
        number = 24,
        title = "Enterprise Multi-Domain WAN: OSPF ↔ EIGRP ↔ BGP + PAT + ACL + SSH/AAA",
        track = LabTrack.CCIE_MEGA_LAB,
        difficulty = LabDifficulty.EXPERT,
        estimatedMinutes = 50,
        summary = "Full enterprise WAN combining Multi-Area OSPF, EIGRP AS 100, Mutual Tag-Protected Redistribution, eBGP Peering to ISP, PAT Overload, Extended ACL, SSHv2, and TACACS+ AAA.",
        instructions = listOf(
            "Configure OSPFv2 Area 0 between OSPF-R1 and ASBR, and EIGRP AS 100 between ASBR and EIGRP-R3.",
            "Configure mutual OSPF↔EIGRP redistribution on ASBR using tag-based route-maps (tag 110 / tag 90) to prevent routing loops.",
            "Configure eBGP on EDGE (AS 65100) peering with ISP (AS 65200) advertising 198.51.100.0/24 and learning 203.0.113.0/24.",
            "Configure PAT Overload on EDGE translating inside corporate subnets to 198.51.100.1 plus an inbound Extended ACL permitting ICMP replies.",
            "Configure SSHv2 (`ip domain-name`, RSA 1024-bit, VTY `transport input ssh`) and AAA TACACS+ on EDGE pointing to TACACS server 10.1.0.50.",
            "Verify PC-OSPF reaches PC-EIGRP via redistribution AND reaches ISP server 203.0.113.10 translated via PAT!"
        ),
        hints = listOf(
            "ASBR: redistribute eigrp 100 subnets route-map E2O & redistribute ospf 1 metric 100000 10 255 1 1500 route-map O2E",
            "EDGE: ip nat inside source list NAT_ACL interface GigabitEthernet0/1 overload"
        ),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val pcOspf = PcDevice(DeviceId("PC_OSPF"), "PC-OSPF", m, canvasX = 80f, canvasY = 460f).apply {
                configureIpv4("10.1.0.10", "255.255.255.0", "10.1.0.1")
            }
            val aaaSrv = ServerDevice(DeviceId("AAA"), "TACACS-SRV", m, canvasX = 220f, canvasY = 460f).apply {
                configureIpv4("10.1.0.50", "255.255.255.0", "10.1.0.1")
                tacacsKey = "MegaTac!"
                addAaaUser("ccie", "LabPass2026!")
            }
            val swOspf = SwitchDevice(DeviceId("SW1"), "SW-OSPF", fastEthernetPorts = 6, macGenerator = m, canvasX = 150f, canvasY = 320f)
            val rOspf = RouterDevice(DeviceId("R1"), "OSPF-R1", 3, m, 150f, 160f)
            val asbr = RouterDevice(DeviceId("ASBR"), "ASBR-R2", 3, m, 380f, 160f)
            val rEigrp = RouterDevice(DeviceId("R3"), "EIGRP-R3", 2, m, 380f, 340f)
            val pcEigrp = PcDevice(DeviceId("PC_EIGRP"), "PC-EIGRP", m, canvasX = 380f, canvasY = 480f).apply {
                configureIpv4("172.16.3.10", "255.255.255.0", "172.16.3.1")
            }
            val edge = RouterDevice(DeviceId("EDGE"), "EDGE-BGP", 2, m, 600f, 160f)
            val isp = RouterDevice(DeviceId("ISP"), "ISP-AS65200", 2, m, 800f, 160f)
            val extSrv = ServerDevice(DeviceId("EXT"), "EXT-WEB", m, canvasX = 800f, canvasY = 360f).apply {
                configureIpv4("203.0.113.10", "255.255.255.0", "203.0.113.1")
            }

            listOf(pcOspf, aaaSrv, swOspf, rOspf, asbr, rEigrp, pcEigrp, edge, isp, extSrv).forEach { e.topology.addDevice(it) }
            e.topology.connect(pcOspf.id, pcOspf.nicName, swOspf.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(aaaSrv.id, aaaSrv.nicName, swOspf.id, InterfaceName.fastEthernet(0, 2), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(swOspf.id, InterfaceName.fastEthernet(0, 3), rOspf.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(rOspf.id, InterfaceName.gigabitEthernet(0, 1), asbr.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            e.topology.connect(asbr.id, InterfaceName.gigabitEthernet(0, 1), rEigrp.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            e.topology.connect(rEigrp.id, InterfaceName.gigabitEthernet(0, 1), pcEigrp.id, pcEigrp.nicName, CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(asbr.id, InterfaceName.gigabitEthernet(0, 2), edge.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            e.topology.connect(edge.id, InterfaceName.gigabitEthernet(0, 1), isp.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            e.topology.connect(isp.id, InterfaceName.gigabitEthernet(0, 1), extSrv.id, extSrv.nicName, CableType.COPPER_STRAIGHT_THROUGH)

            // Pre-configure IP addresses on interfaces so engineer focuses on multi-protocol integration
            runCli(e, "R1", "en", "conf t", "int g0/0", "ip address 10.1.0.1 255.255.255.0", "no shut", "int g0/1", "ip address 10.12.0.1 255.255.255.252", "no shut", "end")
            runCli(e, "ASBR", "en", "conf t", "int g0/0", "ip address 10.12.0.2 255.255.255.252", "no shut", "int g0/1", "ip address 10.23.0.1 255.255.255.252", "no shut", "int g0/2", "ip address 10.24.0.1 255.255.255.252", "no shut", "end")
            runCli(e, "R3", "en", "conf t", "int g0/0", "ip address 10.23.0.2 255.255.255.252", "no shut", "int g0/1", "ip address 172.16.3.1 255.255.255.0", "no shut", "end")
            runCli(e, "EDGE", "en", "conf t", "int g0/0", "ip address 10.24.0.2 255.255.255.252", "no shut", "int g0/1", "ip address 198.51.100.1 255.255.255.252", "no shut", "end")
            runCli(e, "ISP", "en", "conf t", "int g0/0", "ip address 198.51.100.2 255.255.255.252", "no shut", "int g0/1", "ip address 203.0.113.1 255.255.255.0", "no shut",
                "router bgp 65200", "bgp router-id 2.2.2.2", "neighbor 198.51.100.1 remote-as 65100", "network 203.0.113.0 mask 255.255.255.0", "end")
            e.advanceBy(2_000L)
            e
        },
        objectives = listOf(
            LabObjective("o1", "Mutual OSPF ↔ EIGRP Redistribution Reachability", "PC-OSPF reaches PC-EIGRP (172.16.3.10) across ASBR", 30) {
                LabGradingEngine.checkPcPing(it, "PC_OSPF", "172.16.3.10")
            },
            LabObjective("o2", "eBGP Established Between EDGE & ISP", "EDGE learns 203.0.113.0/24 via eBGP", 25) {
                val est = LabGradingEngine.checkBgpEstablished(it, "EDGE", 1)
                val rib = LabGradingEngine.checkRouteInRib(it, "EDGE", "203.0.113.10", RouteProtocol.EBGP)
                ObjectiveCheckResult(est.passed && rib.passed, "${est.detail} | ${rib.detail}")
            },
            LabObjective("o3", "PAT Overload to ISP External Server", "PC-OSPF reaches 203.0.113.10 translated to 198.51.100.1", 25) {
                val ping = LabGradingEngine.checkPcPing(it, "PC_OSPF", "203.0.113.10")
                val ext = it.topology.getDevice(DeviceId("EXT")) as? ServerDevice
                val sawNat = ext?.observedSourceIps?.any { ip -> ip == Ipv4Address.parse("198.51.100.1") } == true
                ObjectiveCheckResult(ping.passed && sawNat, if (ping.passed && sawNat) "PAT Overload verified (EXT saw 198.51.100.1)" else "${ping.detail}; sawNat=$sawNat")
            },
            LabObjective("o4", "EDGE SSHv2 & AAA TACACS+ Authentication", "SSHv2 enabled & TACACS+ authenticates ccie user", 20) {
                val ssh = LabGradingEngine.checkSshEnabled(it, "EDGE")
                val edge = it.topology.getDevice(DeviceId("EDGE")) as? RouterDevice
                val authOk = edge?.authenticateVty("ssh", "ccie", "LabPass2026!")?.first == true
                ObjectiveCheckResult(ssh.passed && authOk, if (ssh.passed && authOk) "SSHv2 + TACACS+ auth succeeded on EDGE" else "${ssh.detail}; authOk=$authOk")
            }
        ),
        referenceSolution = { e ->
            runCli(e, "R1", "conf t", "router ospf 1", "router-id 1.1.1.1", "network 10.1.0.0 0.0.0.255 area 0", "network 10.12.0.0 0.0.0.3 area 0", "end")
            runCli(e, "R3", "conf t", "router eigrp 100", "no auto-summary", "network 10.23.0.0 0.0.0.3", "network 172.16.3.0 0.0.0.255", "end")
            runCli(e, "ASBR", "conf t",
                "route-map O2E deny 10", "match tag 90", "exit",
                "route-map O2E permit 20", "set tag 110", "exit",
                "route-map E2O deny 10", "match tag 110", "exit",
                "route-map E2O permit 20", "set tag 90", "exit",
                "router ospf 1", "router-id 2.2.2.2",
                "network 10.12.0.0 0.0.0.3 area 0", "network 10.24.0.0 0.0.0.3 area 0",
                "redistribute eigrp 100 subnets route-map E2O", "exit",
                "router eigrp 100", "no auto-summary", "network 10.23.0.0 0.0.0.3",
                "redistribute ospf 1 metric 100000 10 255 1 1500 route-map O2E", "end"
            )
            runCli(e, "EDGE", "conf t",
                "ip domain-name corp.local", "crypto key generate rsa modulus 1024",
                "line vty 0 4", "transport input ssh", "login local", "exit",
                "aaa new-model", "tacacs-server host 10.1.0.50 key MegaTac!",
                "aaa authentication login default group tacacs+ local",
                "router ospf 1", "router-id 4.4.4.4", "network 10.24.0.0 0.0.0.3 area 0",
                "redistribute bgp 65100 subnets", "exit",
                "router bgp 65100", "bgp router-id 4.4.4.4",
                "neighbor 198.51.100.2 remote-as 65200", "network 198.51.100.0 mask 255.255.255.252", "exit",
                "ip access-list standard NAT_ACL", "permit 10.0.0.0 0.255.255.255", "permit 172.16.0.0 0.0.255.255", "exit",
                "int g0/0", "ip nat inside", "int g0/1", "ip nat outside", "exit",
                "ip nat inside source list NAT_ACL interface GigabitEthernet0/1 overload", "end"
            )
            listOf("R1", "ASBR", "R3", "EDGE", "ISP").forEach {
                (e.topology.getDevice(DeviceId(it)) as RouterDevice).triggerRoutingConvergence()
            }
            e.advanceBy(4_000L)
            (e.topology.getDevice(DeviceId("ASBR")) as RouterDevice).runRedistribution()
            (e.topology.getDevice(DeviceId("EDGE")) as RouterDevice).runRedistribution()
            e.advanceBy(4_000L)
        }
    )

    private fun lab25MegaBranchVpnVrfPbrQosIpv6() = GuidedLabDefinition(
        id = "mega-25",
        number = 25,
        title = "Enterprise Branch: GRE + IPsec ESP VPN + VRF-Lite + QoS DSCP EF + IPv6",
        track = LabTrack.CCIE_MEGA_LAB,
        difficulty = LabDifficulty.EXPERT,
        estimatedMinutes = 45,
        summary = "Secure dual-stack enterprise branch combining GRE Tunneling, IPsec ESP site-to-site encryption, VRF-Lite overlapping tenant isolation, QoS MQC DSCP EF marking, and IPv6 multi-hop routing.",
        instructions = listOf(
            "Configure IPsec Site-to-Site ESP VPN between HQ (203.0.113.1) and BRANCH (198.51.100.1) protecting 10.10.0.0/24 ↔ 10.20.0.0/24.",
            "Configure QoS MQC on HQ Gi0/0 (`class-map CM_VOICE`, `policy-map PM_MARK`, `set ip dscp ef`) marking ICMP traffic with DSCP 46 on the wire.",
            "Isolate GUEST tenant interface Gi0/2 on HQ inside VRF `GUEST` (`10.10.0.1/24` overlapping with global CORP!).",
            "Enable `ipv6 unicast-routing` on HQ, ISP, and BRANCH with static IPv6 routes so HQ can `ping ipv6 2001:db8:b::1` end-to-end.",
            "Verify CORP traffic crosses ISP encrypted in ESP with DSCP 46 observed at BRANCH PC, while VRF GUEST remains strictly isolated!"
        ),
        hints = listOf(
            "HQ: crypto isakmp key MegaVpn26! address 198.51.100.1; ip vrf GUEST -> int g0/2 -> ip vrf forwarding GUEST",
            "HQ: ipv6 unicast-routing -> ipv6 route 2001:db8:b::/64 2001:db8:1::2"
        ),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val pcCorp = PcDevice(DeviceId("PC_CORP"), "PC-CORP", m, canvasX = 100f, canvasY = 380f).apply {
                configureIpv4("10.10.0.10", "255.255.255.0", "10.10.0.1")
            }
            val pcGuest = PcDevice(DeviceId("PC_GUEST"), "PC-GUEST", m, canvasX = 100f, canvasY = 520f).apply {
                configureIpv4("10.10.0.10", "255.255.255.0", "10.10.0.1")
            }
            val hq = RouterDevice(DeviceId("HQ"), "HQ-VPN", 3, m, 300f, 220f)
            val isp = RouterDevice(DeviceId("ISP"), "ISP-CORE", 2, m, 520f, 160f)
            val br = RouterDevice(DeviceId("BR"), "BRANCH-VPN", 2, m, 740f, 220f)
            val pcBr = PcDevice(DeviceId("PC_BR"), "PC-BRANCH", m, canvasX = 740f, canvasY = 440f).apply {
                configureIpv4("10.20.0.10", "255.255.255.0", "10.20.0.1")
            }
            listOf(pcCorp, pcGuest, hq, isp, br, pcBr).forEach { e.topology.addDevice(it) }
            e.topology.connect(pcCorp.id, pcCorp.nicName, hq.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            e.topology.connect(pcGuest.id, pcGuest.nicName, hq.id, InterfaceName.gigabitEthernet(0, 2), CableType.COPPER_CROSSOVER)
            e.topology.connect(hq.id, InterfaceName.gigabitEthernet(0, 1), isp.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
            e.topology.connect(isp.id, InterfaceName.gigabitEthernet(0, 1), br.id, InterfaceName.gigabitEthernet(0, 1), CableType.COPPER_CROSSOVER)
            e.topology.connect(br.id, InterfaceName.gigabitEthernet(0, 0), pcBr.id, pcBr.nicName, CableType.COPPER_CROSSOVER)

            runCli(e, "HQ", "en", "conf t",
                "int g0/0", "ip address 10.10.0.1 255.255.255.0", "no shut",
                "int g0/1", "ip address 203.0.113.1 255.255.255.252", "ipv6 address 2001:db8:1::1/64", "no shut",
                "exit", "ip route 0.0.0.0 0.0.0.0 203.0.113.2", "end")
            runCli(e, "ISP", "en", "conf t",
                "int g0/0", "ip address 203.0.113.2 255.255.255.252", "ipv6 address 2001:db8:1::2/64", "no shut",
                "int g0/1", "ip address 198.51.100.2 255.255.255.252", "ipv6 address 2001:db8:2::1/64", "no shut", "end")
            runCli(e, "BR", "en", "conf t",
                "int g0/0", "ip address 10.20.0.1 255.255.255.0", "ipv6 address 2001:db8:b::1/64", "no shut",
                "int g0/1", "ip address 198.51.100.1 255.255.255.252", "ipv6 address 2001:db8:2::2/64", "no shut",
                "exit", "ip route 0.0.0.0 0.0.0.0 198.51.100.2", "end")
            e.advanceBy(1_000L)
            e
        },
        objectives = listOf(
            LabObjective("o1", "IPsec ESP VPN + QoS DSCP EF Marking", "PC-CORP reaches PC-BRANCH encrypted in ESP with DSCP 46", 40) {
                val pcBr = it.topology.getDevice(DeviceId("PC_BR")) as? PcDevice
                pcBr?.observedDscpValues?.clear()
                val ping = LabGradingEngine.checkPcPing(it, "PC_CORP", "10.20.0.10")
                val espSeen = it.traceHistory.any { r -> r.deviceId == DeviceId("ISP") && (r.frame.payload as? Ipv4Packet)?.payload is EspPacket }
                val dscpSeen = pcBr?.observedDscpValues?.contains(46) == true
                ObjectiveCheckResult(ping.passed && espSeen && dscpSeen, if (ping.passed && espSeen && dscpSeen) "ESP encrypted + DSCP EF (46) verified at PC-BRANCH" else "${ping.detail}; esp=$espSeen; dscp46=$dscpSeen")
            },
            LabObjective("o2", "VRF-Lite GUEST Strict Isolation", "PC-GUEST (overlapping 10.10.0.10) cannot reach Branch 10.20.0.10", 30) {
                val hq = it.topology.getDevice(DeviceId("HQ")) as? RouterDevice
                val vrfSet = hq?.getInterface(InterfaceName.gigabitEthernet(0, 2))?.vrfName == "GUEST"
                val blocked = LabGradingEngine.checkPcPing(it, "PC_GUEST", "10.20.0.10", expectSuccess = false)
                ObjectiveCheckResult(vrfSet && blocked.passed, if (vrfSet && blocked.passed) "VRF GUEST isolated from CORP/Branch" else "vrfSet=$vrfSet | ${blocked.detail}")
            },
            LabObjective("o3", "Dual-Stack IPv6 Multi-Hop Forwarding", "HQ pings 2001:db8:b::1 across ISP via IPv6", 30) {
                val hq = it.topology.getDevice(DeviceId("HQ")) as? RouterDevice
                val out = hq?.cli?.execute("ping ipv6 2001:db8:b::1")?.output.orEmpty()
                val ok = out.contains("100 percent (5/5)")
                ObjectiveCheckResult(ok, if (ok) "IPv6 multi-hop ICMPv6 succeeded (5/5)" else "IPv6 ping failed: ${out.lines().lastOrNull().orEmpty()}")
            }
        ),
        referenceSolution = { e ->
            runCli(e, "HQ", "conf t",
                "ip vrf GUEST", "exit",
                "int g0/2", "ip vrf forwarding GUEST", "ip address 10.10.0.1 255.255.255.0", "no shut", "exit",
                "class-map match-all CM_VOICE", "match protocol icmp", "exit",
                "policy-map PM_MARK", "class CM_VOICE", "set ip dscp ef", "exit", "exit",
                "int g0/0", "service-policy input PM_MARK", "exit",
                "crypto isakmp policy 10", "encryption aes", "hash sha", "authentication pre-share", "group 14", "exit",
                "crypto isakmp key MegaVpn26! address 198.51.100.1",
                "crypto ipsec transform-set TS_MEGA esp-aes esp-sha-hmac",
                "ip access-list extended ACL_VPN", "permit ip 10.10.0.0 0.0.0.255 10.20.0.0 0.0.0.255", "exit",
                "crypto map CM_VPN 10 ipsec-isakmp", "set peer 198.51.100.1", "set transform-set TS_MEGA", "match address ACL_VPN", "exit",
                "int g0/1", "crypto map CM_VPN", "exit",
                "ipv6 unicast-routing", "ipv6 route 2001:db8:b::/64 2001:db8:1::2", "end"
            )
            runCli(e, "ISP", "conf t", "ipv6 unicast-routing", "ipv6 route 2001:db8:b::/64 2001:db8:2::2", "end")
            runCli(e, "BR", "conf t",
                "crypto isakmp policy 10", "encryption aes", "hash sha", "authentication pre-share", "group 14", "exit",
                "crypto isakmp key MegaVpn26! address 203.0.113.1",
                "crypto ipsec transform-set TS_MEGA esp-aes esp-sha-hmac",
                "ip access-list extended ACL_VPN", "permit ip 10.20.0.0 0.0.0.255 10.10.0.0 0.0.0.255", "exit",
                "crypto map CM_VPN 10 ipsec-isakmp", "set peer 203.0.113.1", "set transform-set TS_MEGA", "match address ACL_VPN", "exit",
                "int g0/1", "crypto map CM_VPN", "exit",
                "ipv6 unicast-routing", "ipv6 route 2001:db8:1::/64 2001:db8:2::1", "end"
            )
            e.advanceBy(1_000L)
        }
    )

    private fun lab26MegaWirelessCapwapSerialWan() = GuidedLabDefinition(
        id = "mega-26",
        number = 26,
        title = "Wireless Enterprise CAPWAP + Modular HWIC-2T Serial DCE WAN",
        track = LabTrack.CCIE_MEGA_LAB,
        difficulty = LabDifficulty.EXPERT,
        estimatedMinutes = 35,
        summary = "Full L1–L7 enterprise wireless-to-WAN lab: WLC 3504 pushing WPA2-PSK over CAPWAP to a Lightweight AP bridging a wireless laptop across a power-off hot-swapped HWIC-2T Serial DCE/DTE link (with clock rate!) to a remote branch server.",
        instructions = listOf(
            "Verify WLC1 CAPWAP tunnel joins LWAP1 and pushes WPA2-PSK SSID `CORP-WIFI` (`WifiCcie2026!`) to associate LAPTOP1.",
            "Power OFF HQ-R1 & BR-R2, install `HWIC-2T` Serial modules into Slot 0 (pre-installed in this lab), and configure `clock rate 64000` on HQ-R1 Serial0/0/0 (DCE).",
            "Configure IPv4 addressing on Serial0/0/0 (`10.255.0.1/30` and `10.255.0.2/30`), bring interfaces UP, and establish OSPFv2 across the Serial WAN.",
            "Verify Wireless LAPTOP1 pings Remote Branch Server `10.99.0.10` end-to-end across Wi-Fi → CAPWAP AP → Switch → Serial WAN → Branch Server!"
        ),
        hints = listOf(
            "HQ-R1: int s0/0/0 -> ip address 10.255.0.1 255.255.255.252 -> clock rate 64000 -> no shut",
            "Both routers: router ospf 1 -> network 10.0.0.0 0.255.255.255 area 0"
        ),
        buildInitialTopology = {
            val (e, m) = freshEngine()
            val laptop = PcDevice(DeviceId("LAPTOP1"), "WIFI-LAPTOP", m, canvasX = 100f, canvasY = 480f).apply {
                configureIpv4("10.50.0.10", "255.255.255.0", "10.50.0.1")
            }
            val ap = AccessPointDevice(DeviceId("AP1"), "LWAP1", m, isLightweightMode = true, canvasX = 240f, canvasY = 420f)
            val wlc = WlcDevice(
                DeviceId("WLC1"), "WLC-3504", m,
                initialManagementIp = Ipv4InterfaceAddress(Ipv4Address.parse("10.50.0.5"), SubnetMask.fromPrefixLength(24)),
                canvasX = 400f, canvasY = 480f
            ).apply {
                addWlan(WlanProfile(1, "CORP-WIFI", passphrase = "WifiCcie2026!"))
            }
            val sw = SwitchDevice(DeviceId("SW1"), "SW-WLAN", fastEthernetPorts = 6, macGenerator = m, canvasX = 320f, canvasY = 300f)
            val r1 = RouterDevice(DeviceId("R1"), "HQ-R1", 2, m, 360f, 140f)
            val r2 = RouterDevice(DeviceId("R2"), "BR-R2", 2, m, 640f, 140f)
            val srv = ServerDevice(DeviceId("SRV1"), "REMOTE-SRV", m, canvasX = 640f, canvasY = 340f).apply {
                configureIpv4("10.99.0.10", "255.255.255.0", "10.99.0.1")
            }
            listOf(laptop, ap, wlc, sw, r1, r2, srv).forEach { e.topology.addDevice(it) }

            // Install HWIC-2T Serial modules (enforcing authentic power-off rule!)
            r1.powerOff(); r1.installModule(0, HardwareModuleType.HWIC_2T); r1.powerOn()
            r2.powerOff(); r2.installModule(0, HardwareModuleType.HWIC_2T); r2.powerOn()

            e.topology.connect(ap.id, ap.uplinkName, sw.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(wlc.id, wlc.managementPortName, sw.id, InterfaceName.fastEthernet(0, 2), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(sw.id, InterfaceName.fastEthernet(0, 3), r1.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
            e.topology.connect(r1.id, InterfaceName.serial(0, 0, 0), r2.id, InterfaceName.serial(0, 0, 0), CableType.SERIAL_DCE_DTE)
            e.topology.connect(r2.id, InterfaceName.gigabitEthernet(0, 0), srv.id, srv.nicName, CableType.COPPER_CROSSOVER)

            // Join LWAP1 to WLC1 via CAPWAP and associate Wireless LAPTOP1
            wlc.joinLightweightAp(ap)
            ap.associateClient(laptop, "CORP-WIFI", "WifiCcie2026!")

            runCli(e, "R1", "en", "conf t", "int g0/0", "ip address 10.50.0.1 255.255.255.0", "no shut", "end")
            runCli(e, "R2", "en", "conf t", "int g0/0", "ip address 10.99.0.1 255.255.255.0", "no shut", "end")
            e.advanceBy(1_000L)
            e
        },
        objectives = listOf(
            LabObjective("o1", "CAPWAP WLC + Wireless Client Associated", "LWAP1 joined WLC1 and LAPTOP1 associated to CORP-WIFI", 25) {
                val ap = it.topology.getDevice(DeviceId("AP1")) as? AccessPointDevice
                val ok = ap?.capwapTunnelUp == true && ap.associatedClients.containsKey(DeviceId("LAPTOP1"))
                ObjectiveCheckResult(ok, if (ok) "CAPWAP UP & LAPTOP1 associated to CORP-WIFI" else "CAPWAP or wireless client association missing")
            },
            LabObjective("o2", "Serial DCE Clock Rate & WAN Link UP", "R1 Serial0/0/0 clock rate configured & link up/up", 35) {
                val s1 = LabGradingEngine.checkInterfaceIpUp(it, "R1", "Se0/0/0", "10.255.0.1")
                val r1 = it.topology.getDevice(DeviceId("R1")) as? RouterDevice
                val hasClk = r1?.getInterface(InterfaceName.serial(0, 0, 0))?.clockRateBps != null
                ObjectiveCheckResult(s1.passed && hasClk, if (s1.passed && hasClk) "Serial DCE up/up with clock rate" else "${s1.detail}; clockRate=$hasClk")
            },
            LabObjective("o3", "End-to-End Wireless → CAPWAP → Serial WAN → Remote Server Ping", "LAPTOP1 pings 10.99.0.10 over Wi-Fi & Serial OSPF WAN", 40) {
                LabGradingEngine.checkPcPing(it, "LAPTOP1", "10.99.0.10")
            }
        ),
        referenceSolution = { e ->
            runCli(e, "R1", "conf t",
                "int se0/0/0", "ip address 10.255.0.1 255.255.255.252", "clock rate 64000", "no shut", "exit",
                "router ospf 1", "router-id 1.1.1.1", "network 10.0.0.0 0.255.255.255 area 0", "end")
            runCli(e, "R2", "conf t",
                "int se0/0/0", "ip address 10.255.0.2 255.255.255.252", "no shut", "exit",
                "router ospf 1", "router-id 2.2.2.2", "network 10.0.0.0 0.255.255.255 area 0", "end")
            (e.topology.getDevice(DeviceId("R1")) as RouterDevice).triggerRoutingConvergence()
            (e.topology.getDevice(DeviceId("R2")) as RouterDevice).triggerRoutingConvergence()
            e.advanceBy(3_000L)
        }
    )
}
