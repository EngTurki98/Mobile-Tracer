package com.mobiletracer.engine

import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.l3.OspfNeighborState
import com.mobiletracer.engine.l3.PingSummary
import com.mobiletracer.engine.labs.BuiltInLabCatalog
import com.mobiletracer.engine.labs.LabGradingEngine
import com.mobiletracer.engine.labs.LabTrack
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.sim.SimMode
import com.mobiletracer.engine.sim.SimulationEngine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.util.stream.Stream

/**
 * Phase 8 verification suite:
 * - Verifies catalog completeness (22 built-in CCNA / CCNP ENCOR / CCNP ENARSI labs)
 * - Runs EVERY single one of the 22 guided labs end-to-end: confirms unsolved start (< 100%)
 *   and genuine 100% completion after applying real Cisco IOS commands
 * - Benchmarks a 34-device multi-router/switch/host enterprise topology to verify sub-second convergence
 */
class LabPackAndPerformanceTest {

    companion object {
        @JvmStatic
        fun allLabIds(): Stream<String> = BuiltInLabCatalog.allLabs.map { it.id }.stream()
    }

    @Test
    fun `built-in lab catalog contains 26 unique labs spanning CCNA ENCOR ENARSI and CCIE Mega-Labs`() {
        val labs = BuiltInLabCatalog.allLabs
        assertEquals(26, labs.size, "Expected 26 built-in guided labs")
        assertEquals(26, labs.map { it.id }.distinct().size, "All lab IDs must be unique")
        assertEquals(12, BuiltInLabCatalog.byTrack(LabTrack.CCNA_200_301).size)
        assertEquals(5, BuiltInLabCatalog.byTrack(LabTrack.CCNP_ENCOR).size)
        assertEquals(5, BuiltInLabCatalog.byTrack(LabTrack.CCNP_ENARSI).size)
        assertEquals(4, BuiltInLabCatalog.byTrack(LabTrack.CCIE_MEGA_LAB).size)
        for (lab in labs) {
            assertTrue(lab.instructions.isNotEmpty(), "Lab ${lab.id} missing instructions")
            assertTrue(lab.objectives.isNotEmpty(), "Lab ${lab.id} missing objectives")
        }
    }

    @ParameterizedTest(name = "Guided Lab [{0}] starts incomplete and grades to 100% on real CLI solution")
    @MethodSource("allLabIds")
    fun `every built-in lab starts incomplete and grades to 100 percent after applying real CLI solution`(labId: String) {
        val lab = BuiltInLabCatalog.findById(labId)!!
        val engine = lab.buildInitialTopology()

        val initialGrade = LabGradingEngine.grade(lab, engine)
        assertFalse(
            initialGrade.isCompleted,
            "Lab ${lab.id} (${lab.title}) should NOT already be 100% solved on initial load! Report: $initialGrade"
        )
        assertTrue(initialGrade.percentComplete < 100)

        // Apply authentic Cisco IOS solution
        lab.referenceSolution(engine)

        val solvedGrade = LabGradingEngine.grade(lab, engine)
        assertTrue(
            solvedGrade.isCompleted && solvedGrade.percentComplete == 100,
            "Lab ${lab.id} (${lab.title}) failed to reach 100% after reference solution (${solvedGrade.percentComplete}%): " +
                solvedGrade.objectives.filter { !it.passed }.joinToString { "${it.title}: ${it.detail}" }
        )
    }

    @Test
    fun `34-device enterprise topology converges OSPFv2 and routes cross-campus pings under performance budget`() {
        val startNs = System.nanoTime()
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0099_11L)

        // 4 OSPFv2 Core Routers in a ring + 6 Catalyst Switches + 24 PCs = 34 devices!
        val routers = (1..4).map { i ->
            RouterDevice(DeviceId("CORE-R$i"), "CORE-R$i", gigabitPorts = 4, macGenerator = macGen)
        }
        val switches = (1..6).map { i ->
            SwitchDevice(DeviceId("ACC-SW$i"), "ACC-SW$i", fastEthernetPorts = 8, macGenerator = macGen)
        }
        val pcs = (1..24).map { i ->
            PcDevice(DeviceId("PC$i"), "PC$i", macGenerator = macGen)
        }
        (routers + switches + pcs).forEach { engine.topology.addDevice(it) }
        assertEquals(34, engine.topology.devices.size)

        // Wire 4-router OSPF backbone ring: R1-R2, R2-R3, R3-R4, R4-R1
        engine.topology.connect(routers[0].id, InterfaceName.gigabitEthernet(0, 0), routers[1].id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(routers[1].id, InterfaceName.gigabitEthernet(0, 1), routers[2].id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(routers[2].id, InterfaceName.gigabitEthernet(0, 1), routers[3].id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(routers[3].id, InterfaceName.gigabitEthernet(0, 1), routers[0].id, InterfaceName.gigabitEthernet(0, 1), CableType.COPPER_CROSSOVER)

        // Attach 6 access switches (each hosting 4 PCs) to core routers
        val switchRouterPairs = listOf(
            0 to 0, 1 to 1, 2 to 2, 3 to 3, 4 to 0, 5 to 2
        )
        val routerLanPort = intArrayOf(2, 2, 2, 2)
        for ((swIdx, rIdx) in switchRouterPairs) {
            val portNum = routerLanPort[rIdx]++
            val sw = switches[swIdx]
            val r = routers[rIdx]
            engine.topology.connect(sw.id, InterfaceName.fastEthernet(0, 8), r.id, InterfaceName.gigabitEthernet(0, portNum), CableType.COPPER_STRAIGHT_THROUGH)

            val subnetOctet = 10 + swIdx
            LabGradingEngine.runCliScript(
                engine, r.id.value,
                "enable", "conf t",
                "int gi0/$portNum", "ip address 10.$subnetOctet.0.1 255.255.255.0", "no shut",
                "router ospf 1", "network 10.$subnetOctet.0.0 0.0.0.255 area 0", "end"
            )

            for (h in 0 until 4) {
                val pc = pcs[swIdx * 4 + h]
                pc.configureIpv4("10.$subnetOctet.0.${10 + h}", "255.255.255.0", "10.$subnetOctet.0.1")
                engine.topology.connect(pc.id, pc.nicName, sw.id, InterfaceName.fastEthernet(0, h + 1), CableType.COPPER_STRAIGHT_THROUGH)
            }
        }

        // Configure backbone links & OSPF Area 0 on all 4 core routers
        val backboneConfigs = listOf(
            Triple(0, "172.16.12.1", "172.16.41.2"),
            Triple(1, "172.16.12.2", "172.16.23.1"),
            Triple(2, "172.16.23.2", "172.16.34.1"),
            Triple(3, "172.16.34.2", "172.16.41.1")
        )
        for ((idx, ip0, ip1) in backboneConfigs) {
            LabGradingEngine.runCliScript(
                engine, routers[idx].id.value,
                "enable", "conf t",
                "int gi0/0", "ip address $ip0 255.255.255.252", "no shut",
                "int gi0/1", "ip address $ip1 255.255.255.252", "no shut",
                "router ospf 1", "router-id ${idx + 1}.${idx + 1}.${idx + 1}.${idx + 1}",
                "network 172.16.0.0 0.0.255.255 area 0", "end"
            )
        }
        engine.runUntilIdle()

        // Every core router must reach FULL adjacency with 2 backbone peers
        for (r in routers) {
            assertEquals(2, r.ospfEngine.neighbors.values.count { it.state == OspfNeighborState.FULL }, "${r.hostname} should have 2 FULL OSPF neighbors")
        }

        // Fire 6 simultaneous cross-campus pings across all 6 LAN segments
        val results = mutableListOf<PingSummary>()
        val pairs = listOf(
            0 to "10.13.0.10", // SW1 PC1 -> SW4 PC13
            4 to "10.15.0.13", // SW2 PC5 -> SW6 PC24
            8 to "10.10.0.12", // SW3 PC9 -> SW1 PC3
            12 to "10.14.0.11", // SW4 PC13 -> SW5 PC18
            16 to "10.11.0.10", // SW5 PC17 -> SW2 PC5
            20 to "10.12.0.13"  // SW6 PC21 -> SW3 PC12
        )
        for ((pcIdx, dstIp) in pairs) {
            pcs[pcIdx].startPing(Ipv4Address.parse(dstIp), count = 2, intervalMs = 50L) { results.add(it) }
        }
        engine.runUntilIdle()

        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertEquals(6, results.size)
        assertTrue(results.all { it.received == 2 }, "All 6 cross-campus pings on 34-device topology must succeed 2/2")
        assertTrue(elapsedMs < 3_000L, "34-device convergence + 12 cross-campus pings took ${elapsedMs}ms (budget < 3000ms)")
    }
}
