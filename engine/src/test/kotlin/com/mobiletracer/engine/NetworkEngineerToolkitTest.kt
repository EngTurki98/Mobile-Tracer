package com.mobiletracer.engine

import com.mobiletracer.engine.device.MultilayerSwitchDevice
import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.ServerDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.diagnostics.NetworkEngineerAssistant
import com.mobiletracer.engine.labs.LabGradingEngine
import com.mobiletracer.engine.model.CiscoHardwareModel
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.sim.SimulationEngine
import com.mobiletracer.engine.toolkit.DiagnosticsAndProtocolToolkit
import com.mobiletracer.engine.toolkit.IeeePoeStandard
import com.mobiletracer.engine.toolkit.IpAddressingToolkit
import com.mobiletracer.engine.toolkit.IpPlanEntry
import com.mobiletracer.engine.toolkit.PoeDeviceLoad
import com.mobiletracer.engine.toolkit.PortConfigRequest
import com.mobiletracer.engine.toolkit.PortConfigRole
import com.mobiletracer.engine.toolkit.TrunkEndpointInput
import com.mobiletracer.engine.toolkit.VlanAndCiscoConfigToolkit
import com.mobiletracer.engine.toolkit.VlsmRequirement
import com.mobiletracer.engine.toolkit.WirelessFiberCapacityToolkit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class NetworkEngineerToolkitTest {

    @Test
    fun `IPv4 subnet calculator handles standard CIDRs and special edge cases slash 0, 30, 31 RFC3021, and 32`() {
        val s24 = IpAddressingToolkit.calculateIpv4Subnet("192.168.10.45/24").getOrThrow()
        assertEquals("192.168.10.0", s24.networkAddress)
        assertEquals("192.168.10.255", s24.broadcastAddress)
        assertEquals("255.255.255.0", s24.subnetMask)
        assertEquals("0.0.0.255", s24.wildcardMask)
        assertEquals("192.168.10.1", s24.firstUsableHost)
        assertEquals("192.168.10.254", s24.lastUsableHost)
        assertEquals(254L, s24.usableHosts)
        assertTrue(s24.addressScope.contains("RFC 1918"))

        // /31 RFC 3021 point-to-point: 2 usable hosts, both network and broadcast addresses usable
        val s31 = IpAddressingToolkit.calculateIpv4Subnet("10.0.0.1/31").getOrThrow()
        assertEquals("10.0.0.0", s31.firstUsableHost)
        assertEquals("10.0.0.1", s31.lastUsableHost)
        assertEquals(2L, s31.usableHosts)
        assertEquals(2L, s31.totalAddresses)

        // /32 host route: 1 usable host
        val s32 = IpAddressingToolkit.calculateIpv4Subnet("172.16.1.1", "255.255.255.255").getOrThrow()
        assertEquals(1L, s32.usableHosts)
        assertEquals("172.16.1.1", s32.firstUsableHost)
        assertEquals("0.0.0.0", s32.wildcardMask)

        // /30 classic transit
        val s30 = IpAddressingToolkit.calculateIpv4Subnet("10.1.1.5/30").getOrThrow()
        assertEquals("10.1.1.4", s30.networkAddress)
        assertEquals("10.1.1.5", s30.firstUsableHost)
        assertEquals("10.1.1.6", s30.lastUsableHost)
        assertEquals("10.1.1.7", s30.broadcastAddress)
        assertEquals(2L, s30.usableHosts)

        // /0 default route supernet
        val s0 = IpAddressingToolkit.calculateIpv4Subnet("0.0.0.0/0").getOrThrow()
        assertEquals(4_294_967_296L, s0.totalAddresses)
        assertEquals("255.255.255.255", s0.wildcardMask)
    }

    @Test
    fun `IPv6 calculator, VLSM allocator, CIDR summarizer, IP converter, and IP Planner work with exact math`() {
        val v6 = IpAddressingToolkit.calculateIpv6Subnet("2001:0db8:0000:0000:0000:0000:0000:0010/48").getOrThrow()
        assertEquals("2001:0db8:0000:0000:0000:0000:0000:0010", v6.expandedAddress)
        assertEquals("2001:db8::10", v6.compressedAddress)
        assertEquals("2001:db8::/48", v6.networkPrefix)
        assertEquals("65536", v6.subnet64Count)
        assertTrue(v6.classification.contains("Documentation"))

        val ll = IpAddressingToolkit.calculateIpv6Subnet("fe80::1/64").getOrThrow()
        assertTrue(ll.classification.contains("Link-Local"))

        // VLSM zero-overlap test
        val vlsm = IpAddressingToolkit.calculateVlsm(
            baseCidr = "10.10.0.0/22",
            requirements = listOf(
                VlsmRequirement("Staff", 200),
                VlsmRequirement("CCTV", 100),
                VlsmRequirement("Voice", 50),
                VlsmRequirement("WAN-P2P", 2)
            )
        ).getOrThrow()
        assertTrue(vlsm.succeeded)
        assertEquals(4, vlsm.allocations.size)
        assertEquals("10.10.0.0/24", vlsm.allocations[0].allocatedNetwork)
        assertEquals("10.10.1.0/25", vlsm.allocations[1].allocatedNetwork)
        assertEquals("10.10.1.128/26", vlsm.allocations[2].allocatedNetwork)
        assertEquals("10.10.1.192/30", vlsm.allocations[3].allocatedNetwork)

        // CIDR Summarization exact fit vs gap detection
        val exactSum = IpAddressingToolkit.summarizeCidrRoutes(listOf("192.168.0.0/24", "192.168.1.0/24", "192.168.2.0/24", "192.168.3.0/24")).getOrThrow()
        assertEquals("192.168.0.0/22", exactSum.summaryNetwork)
        assertTrue(exactSum.exactContiguousFit)

        val gapSum = IpAddressingToolkit.summarizeCidrRoutes(listOf("192.168.0.0/24", "192.168.2.0/24")).getOrThrow()
        assertEquals("192.168.0.0/22", gapSum.summaryNetwork)
        assertFalse(gapSum.exactContiguousFit)

        // IP Converter
        val conv = IpAddressingToolkit.convertIpAddress("192.168.1.1/24").getOrThrow()
        assertEquals("0xC0A80101", conv.hexRepresentation)
        assertEquals(3232235777L, conv.unsignedDecimal)
        assertEquals("255.255.255.0", conv.subnetMask)

        // IP & VLAN Planner detects overlaps and duplicate VLANs
        val audit = IpAddressingToolkit.auditAndExportIpPlan(
            listOf(
                IpPlanEntry("1", 10, "Staff", "IT", "FL1", "10.0.0.0/24", "10.0.0.1", "10.0.0.50-200", 50),
                IpPlanEntry("2", 10, "Guest", "Wi-Fi", "FL1", "10.0.0.128/25", "10.0.0.129", "10.0.0.150-250", 200)
            )
        )
        assertTrue(audit.errors.any { it.contains("Duplicate VLAN ID 10") })
        assertTrue(audit.errors.any { it.contains("Overlapping subnets") })
        assertTrue(audit.errors.any { it.contains("Insufficient capacity") })
        assertTrue(audit.csvExport.contains("VLAN_ID,Name"))
    }

    @Test
    fun `VLAN Trunk Analyzer, Model-Aware Port Generator, Interface Range, Config Analyzer, Diff, and Show Analyzer work accurately`() {
        val trunk = VlanAndCiscoConfigToolkit.analyzeTrunk(
            local = TrunkEndpointInput("CORE1", "Te1/1/1", true, nativeVlan = 1, allowedVlansExpr = "10,20,30", vlanDatabaseExpr = "1,10,20,30"),
            remote = TrunkEndpointInput("IDF1", "Te1/1/1", true, nativeVlan = 99, allowedVlansExpr = "10,20", vlanDatabaseExpr = "1,10,20")
        )
        assertFalse(trunk.healthy)
        assertTrue(trunk.findings.any { it.contains("Native VLAN mismatch") })
        assertTrue(trunk.findings.any { it.contains("MISSING on IDF1: 30") })

        // Pure L2 Catalyst 2960-X rejects routed port generation with unsupported warning
        val routedOn2960x = VlanAndCiscoConfigToolkit.generatePortConfig(
            PortConfigRequest(CiscoHardwareModel.CATALYST_2960X, "GigabitEthernet1/0/1", PortConfigRole.ROUTED)
        )
        assertTrue(routedOn2960x.unsupportedNotes.isNotEmpty())

        // Interface Range collapser + device validation
        val sw = SwitchDevice(DeviceId("SW1"), "IDF1", fastEthernetPorts = 8, hardwareModel = CiscoHardwareModel.CATALYST_2960X)
        val range = VlanAndCiscoConfigToolkit.generateInterfaceRange(listOf("Gi1/0/1", "Gi1/0/2", "Gi1/0/3", "Gi1/0/5", "Te1/1/1"), sw).getOrThrow()
        assertEquals("interface range GigabitEthernet1/0/1 - 3 , GigabitEthernet1/0/5 , TenGigabitEthernet1/1/1", range.command)
        assertTrue(range.missingInterfaces.isEmpty())

        // Config Analyzer detects Telnet, missing BPDU Guard, and platform mismatch
        val cfg = """
            ip routing
            interface GigabitEthernet1/0/1
             switchport mode access
             spanning-tree portfast
            line vty 0 4
             transport input telnet
        """.trimIndent()
        val analysis = VlanAndCiscoConfigToolkit.analyzeRunningConfig(cfg, CiscoHardwareModel.CATALYST_2960X)
        assertTrue(analysis.findings.any { it.category == "Platform Incompatibility" })
        assertTrue(analysis.findings.any { it.category == "STP Security" })
        assertTrue(analysis.findings.any { it.category == "Management Security" })

        // Config Diff detects disruptive shutdown
        val diff = VlanAndCiscoConfigToolkit.diffConfigurations(
            "interface Gi0/0\n no shutdown",
            "interface Gi0/0\n shutdown"
        )
        assertEquals(1, diff.addedCount)
        assertEquals(1, diff.removedCount)
        assertTrue(diff.disruptiveCount >= 1)

        // Show output analyzer detects non-FULL OSPF neighbor
        val showOut = VlanAndCiscoConfigToolkit.analyzeShowOutput(
            "Neighbor ID     Pri   State           Dead Time   Address         Interface\n" +
                "2.2.2.2           1   EXSTART/DR      00:00:35    10.0.0.2        Gi0/0"
        )
        assertEquals("show ip ospf neighbor", showOut.detectedCommand)
        assertTrue(showOut.anomalies.isNotEmpty())
    }

    @Test
    fun `Live Simulator Diagnostics (Ping, Traceroute, ARP, MAC Locator, Port Checker), MTU, Bandwidth, TCP BDP, and QoS verify accurately`() {
        val e = NetworkEngineerAssistant.buildEnterpriseBlueprintTopology()
        val ping = DiagnosticsAndProtocolToolkit.runSimulatedPing(e, DeviceId("STAFF1"), "10.10.40.10", count = 2).getOrThrow()
        assertEquals(2, ping.received)
        assertEquals(0.0, ping.lossPercent, 0.01)

        val trace = DiagnosticsAndProtocolToolkit.runSimulatedTraceroute(e, DeviceId("STAFF1"), "198.51.100.10").getOrThrow()
        assertTrue(trace.reachedDestination, "Expected trace to reach ISP_SRV: ${trace.hops}")
        assertTrue(trace.hops.size >= 3)

        val arpRows = DiagnosticsAndProtocolToolkit.lookupArpAcrossTopology(e)
        assertTrue(arpRows.isNotEmpty(), "Expected live ARP table entries after ping/traceroute")

        val macRows = DiagnosticsAndProtocolToolkit.locateMacAcrossSwitches(e)
        assertTrue(macRows.isNotEmpty(), "Expected live CAM MAC entries on switches")

        // Port checker distinguishes OPEN DNS/53 vs CLOSED TCP/80 vs FILTERED unsolicited outside->inside
        val dnsOpen = DiagnosticsAndProtocolToolkit.checkSimulatedPort(e, DeviceId("STAFF1"), DeviceId("ISP_SRV"), "UDP", 53).getOrThrow()
        assertEquals("OPEN", dnsOpen.state)
        val httpClosed = DiagnosticsAndProtocolToolkit.checkSimulatedPort(e, DeviceId("STAFF1"), DeviceId("ISP_SRV"), "TCP", 80).getOrThrow()
        assertEquals("CLOSED", httpClosed.state)
        val filtered = DiagnosticsAndProtocolToolkit.checkSimulatedPort(e, DeviceId("ISP_SRV"), DeviceId("STAFF1"), "TCP", 22).getOrThrow()
        assertEquals("FILTERED", filtered.state)

        // MTU fragmentation & MSS math
        val mtu = DiagnosticsAndProtocolToolkit.calculateMtu(linkMtuBytes = 1500, isIpv6 = false, isTcp = true, tunnelType = "GRE", requestedPayloadBytes = 1460).getOrThrow()
        assertEquals(1436, mtu.tcpMssBytes)
        assertTrue(mtu.willFragment)
        assertEquals(2, mtu.fragmentCount)

        // Bandwidth bits vs bytes: 1000 Mbps = 125 MB/s; 1000 MB takes 8.0 s
        val bw = DiagnosticsAndProtocolToolkit.calculateBandwidth(1000.0, 1000.0, currentTrafficMbps = 250.0).getOrThrow()
        assertEquals(125.0, bw.throughputMBps, 0.01)
        assertEquals(8.0, bw.transferTimeSeconds, 0.01)
        assertEquals(25.0, bw.linkUtilizationPercent!!, 0.01)

        // TCP BDP: 100 Mbps * 100 ms = 10,000,000 bits = 1,250,000 bytes
        val bdp = DiagnosticsAndProtocolToolkit.calculateTcpBdp(100.0, 100.0, 65_535L).getOrThrow()
        assertEquals(1_250_000L, bdp.bdpBytes)
        assertTrue(bdp.maxSingleFlowThroughputMbps < 6.0)

        // QoS LLQ > 33% warning & Tc = Bc / CIR
        val qos = DiagnosticsAndProtocolToolkit.calculateQosShapingAndLlq(100.0, 50.0, tcMs = 10.0, llqAllocationMbps = 40.0).getOrThrow()
        assertEquals(500_000L, qos.bcBits)
        assertNotNull(qos.warning)
    }

    @Test
    fun `Wireless RF, Fiber Link Budget, Cable Drums, IEEE PoE PSE vs PD, Availability, Live SPOF, and Rack Power math verify against standards`() {
        // RF Power: 20 dBm = 100 mW = 0.1 W = -10 dBW
        val pwr = WirelessFiberCapacityToolkit.convertPower(20.0, "dBm").getOrThrow()
        assertEquals(100.0, pwr.milliwatts, 0.01)
        assertEquals(0.1, pwr.watts, 0.0001)
        assertEquals(-10.0, pwr.dbw, 0.01)

        // Antenna gain: 0 dBd = 2.15 dBi
        val gain = WirelessFiberCapacityToolkit.convertRfGainUnits(0.0, "dBd").getOrThrow()
        assertEquals(2.15, gain.dbi, 0.01)

        // FSPL at 2412 MHz, 1 km = 20*log10(1) + 20*log10(2412) + 32.45 ≈ 100.09 dB
        val fspl = WirelessFiberCapacityToolkit.calculateFspl(2412.0, 1.0).getOrThrow()
        assertTrue(abs(fspl.fsplDb - 100.09) < 0.1, "Unexpected FSPL: ${fspl.fsplDb}")

        // Wireless Link Budget
        val wlb = WirelessFiberCapacityToolkit.calculateWirelessLinkBudget(
            txPowerDbm = 20.0, txAntennaGainDbi = 14.0, txCableAndConnLossDb = 2.0,
            frequencyMhz = 5180.0, distanceKm = 1.0,
            rxAntennaGainDbi = 14.0, rxCableAndConnLossDb = 2.0, rxSensitivityDbm = -82.0
        ).getOrThrow()
        assertTrue(wlb.fadeMarginDb > 10.0)

        // Fiber Link Budget: 2 km * 0.35 + 4 * 0.5 + 2 * 0.1 + 3.0 safety = 5.9 dB
        val fiber = WirelessFiberCapacityToolkit.calculateFiberLinkBudget(
            lengthKm = 2.0, attenuationDbPerKm = 0.35, connectorCount = 4, lossPerConnectorDb = 0.5,
            spliceCount = 2, lossPerSpliceDb = 0.1, safetyMarginDb = 3.0, txPowerDbm = -5.0, rxSensitivityDbm = -20.0
        ).getOrThrow()
        assertEquals(5.9, fiber.totalLinkLossDb, 0.01)
        assertEquals(-10.9, fiber.estimatedRxPowerDbm, 0.01)
        assertTrue(fiber.passed)

        // IEEE PoE: 10x 802.3at = 300 W PSE draw, 255 W delivered to PDs, 45 W cable dissipation
        val poe = WirelessFiberCapacityToolkit.calculatePoeBudget(
            switchBudgetWatts = 370.0,
            loads = listOf(PoeDeviceLoad("Wi-Fi 6 APs", IeeePoeStandard.AT_802_3AT, 10))
        ).getOrThrow()
        assertEquals(300.0, poe.totalPseDrawWatts, 0.01)
        assertEquals(255.0, poe.totalPdDeliveredWatts, 0.01)
        assertEquals(45.0, poe.cableDissipationWatts, 0.01)
        assertTrue(poe.withinBudget)

        // Five Nines availability (99.999%) ≈ 315.58 sec/year (~5m 15s)
        val avail = WirelessFiberCapacityToolkit.calculateAvailability(99.999).getOrThrow()
        assertTrue(avail.downtimeSecondsPerYear in 314.0..317.0)

        // Live Topology SPOF analyzer detects CORE1/ASA1 in single-core blueprint
        val blueprint = NetworkEngineerAssistant.buildEnterpriseBlueprintTopology()
        val spof = WirelessFiberCapacityToolkit.analyzeTopologyResilience(blueprint)
        assertTrue(spof.singlePointsOfFailure.isNotEmpty(), "Expected SPOF detection on single-core topology")
        assertTrue(spof.singleLinkBridges.isNotEmpty())

        // Rack & Power: 1000 W = 3412.14 BTU/hr
        val rack = WirelessFiberCapacityToolkit.calculateRackAndPower(
            rackCapacityU = 42,
            equipmentList = listOf(Triple("C9300 Core", 2, 1000.0)),
            circuitLimitWatts = 3000.0
        ).getOrThrow()
        assertEquals(40, rack.freeU)
        assertEquals(3412.14, rack.btuPerHour, 0.5)
    }
}
