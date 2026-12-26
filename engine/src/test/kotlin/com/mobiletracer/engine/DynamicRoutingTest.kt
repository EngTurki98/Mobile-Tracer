package com.mobiletracer.engine

import com.mobiletracer.engine.cli.CliExecutionStatus
import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.l3.OspfNeighborState
import com.mobiletracer.engine.l3.PingSummary
import com.mobiletracer.engine.l3.RouteProtocol
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.Ipv6Address
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.sim.SimMode
import com.mobiletracer.engine.sim.SimulationEngine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Phase 6 JUnit 5 tests verifying genuine L3 dynamic and static routing protocols:
 * - Static, Default, and Floating Static Route failover (AD 1 vs AD 120)
 * - 3-router OSPFv2 (`R1 <-> R2 <-> R3`) Neighbor FSM (`FULL`), DR/BDR election, Dijkstra SPF,
 *   passive-interface, auth-key mismatch rejection, and end-to-end PC1 -> PC2 ping
 * - EIGRP Classic & Named DUAL FD/RD, Feasible Successor, `variance 2` unequal-cost load balancing
 * - IPv6 addressing, `ipv6 unicast-routing`, and `ipv6 route` RIB lookup
 */
class DynamicRoutingTest {

    private fun runCli(router: RouterDevice, vararg commands: String) {
        for (cmd in commands) {
            val res = router.cli.execute(cmd)
            assertEquals(
                CliExecutionStatus.SUCCESS,
                res.status,
                "CLI '$cmd' on ${router.hostname} failed: ${res.output}"
            )
        }
    }

    @Test
    fun `static default and floating static route failover on primary link shutdown`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0011_22L)
        val r1 = RouterDevice(DeviceId("R1"), "R1", gigabitPorts = 3, macGenerator = macGen)
        val r2 = RouterDevice(DeviceId("R2"), "R2", gigabitPorts = 3, macGenerator = macGen)
        val pc1 = PcDevice(DeviceId("PC1"), "PC1", macGenerator = macGen)
        val pc2 = PcDevice(DeviceId("PC2"), "PC2", macGenerator = macGen)
        listOf(r1, r2, pc1, pc2).forEach { engine.topology.addDevice(it) }

        pc1.configureIpv4("10.1.0.10", "255.255.255.0", "10.1.0.1")
        pc2.configureIpv4("10.2.0.10", "255.255.255.0", "10.2.0.1")

        // PC1 -- R1 ==(primary Gi0/1 172.16.1.0/30 & backup Gi0/2 172.16.2.0/30)== R2 -- PC2
        engine.topology.connect(pc1.id, pc1.nicName, r1.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 1), r2.id, InterfaceName.gigabitEthernet(0, 1), CableType.COPPER_CROSSOVER)
        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 2), r2.id, InterfaceName.gigabitEthernet(0, 2), CableType.COPPER_CROSSOVER)
        engine.topology.connect(r2.id, InterfaceName.gigabitEthernet(0, 0), pc2.id, pc2.nicName, CableType.COPPER_STRAIGHT_THROUGH)

        runCli(
            r1, "enable", "conf t",
            "int gi0/0", "ip address 10.1.0.1 255.255.255.0", "no shut",
            "int gi0/1", "ip address 172.16.1.1 255.255.255.252", "no shut",
            "int gi0/2", "ip address 172.16.2.1 255.255.255.252", "no shut",
            "exit",
            "ip route 10.2.0.0 255.255.255.0 172.16.1.2",
            "ip route 10.2.0.0 255.255.255.0 172.16.2.2 120",
            "end"
        )
        runCli(
            r2, "enable", "conf t",
            "int gi0/0", "ip address 10.2.0.1 255.255.255.0", "no shut",
            "int gi0/1", "ip address 172.16.1.2 255.255.255.252", "no shut",
            "int gi0/2", "ip address 172.16.2.2 255.255.255.252", "no shut",
            "exit",
            "ip route 0.0.0.0 0.0.0.0 172.16.1.1",
            "ip route 0.0.0.0 0.0.0.0 172.16.2.1 120",
            "end"
        )
        engine.runUntilIdle()

        // Verify primary AD 1 route is active via Gi0/1
        val primaryRoute = r1.routingTable.lookupIpv4(Ipv4Address.parse("10.2.0.10"), r1.connectedIpv4Routes())
        assertNotNull(primaryRoute)
        assertEquals(Ipv4Address.parse("172.16.1.2"), primaryRoute!!.nextHopIp)
        assertEquals(1, primaryRoute.adminDistance)

        var ping1: PingSummary? = null
        pc1.startPing(Ipv4Address.parse("10.2.0.10"), count = 2, intervalMs = 100L) { ping1 = it }
        engine.runUntilIdle()
        assertEquals(2, ping1?.received)

        // Shut down primary WAN link Gi0/1 -> Floating Static Route (AD 120 via 172.16.2.2) takes over!
        runCli(r1, "conf t", "int gi0/1", "shutdown", "end")
        engine.runUntilIdle()

        val backupRoute = r1.routingTable.lookupIpv4(Ipv4Address.parse("10.2.0.10"), r1.connectedIpv4Routes())
        assertNotNull(backupRoute)
        assertEquals(Ipv4Address.parse("172.16.2.2"), backupRoute!!.nextHopIp)
        assertEquals(120, backupRoute.adminDistance)

        val showRoute = r1.cli.execute("show ip route").output
        assertTrue(showRoute.contains("[120/0] via 172.16.2.2"), "Expected floating static in show ip route:\n$showRoute")

        var ping2: PingSummary? = null
        pc1.startPing(Ipv4Address.parse("10.2.0.10"), count = 2, intervalMs = 100L) { ping2 = it }
        engine.runUntilIdle()
        assertEquals(2, ping2?.received, "End-to-end ping should fail over seamlessly over backup floating static route")
    }

    @Test
    fun `three router OSPFv2 reaches FULL adjacency runs Dijkstra SPF and routes end to end`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0022_33L)
        val r1 = RouterDevice(DeviceId("R1"), "R1", gigabitPorts = 3, macGenerator = macGen)
        val r2 = RouterDevice(DeviceId("R2"), "R2", gigabitPorts = 3, macGenerator = macGen)
        val r3 = RouterDevice(DeviceId("R3"), "R3", gigabitPorts = 3, macGenerator = macGen)
        val pc1 = PcDevice(DeviceId("PC1"), "PC1", macGenerator = macGen)
        val pc2 = PcDevice(DeviceId("PC2"), "PC2", macGenerator = macGen)
        listOf(r1, r2, r3, pc1, pc2).forEach { engine.topology.addDevice(it) }

        pc1.configureIpv4("192.168.10.10", "255.255.255.0", "192.168.10.1")
        pc2.configureIpv4("192.168.30.10", "255.255.255.0", "192.168.30.1")

        // PC1 -- R1 --(10.0.12.0/30)-- R2 --(10.0.23.0/30)-- R3 -- PC2
        engine.topology.connect(pc1.id, pc1.nicName, r1.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 1), r2.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(r2.id, InterfaceName.gigabitEthernet(0, 1), r3.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(r3.id, InterfaceName.gigabitEthernet(0, 1), pc2.id, pc2.nicName, CableType.COPPER_STRAIGHT_THROUGH)

        runCli(
            r1, "enable", "conf t",
            "int lo0", "ip address 1.1.1.1 255.255.255.255",
            "int gi0/0", "ip address 192.168.10.1 255.255.255.0", "no shut",
            "int gi0/1", "ip address 10.0.12.1 255.255.255.252", "ip ospf priority 100", "no shut",
            "router ospf 1",
            "router-id 1.1.1.1",
            "passive-interface gi0/0",
            "network 192.168.10.0 0.0.0.255 area 0",
            "network 10.0.12.0 0.0.0.3 area 0",
            "end"
        )
        runCli(
            r2, "enable", "conf t",
            "int gi0/0", "ip address 10.0.12.2 255.255.255.252", "no shut",
            "int gi0/1", "ip address 10.0.23.1 255.255.255.252", "no shut",
            "router ospf 1",
            "router-id 2.2.2.2",
            "network 10.0.12.0 0.0.0.3 area 0",
            "network 10.0.23.0 0.0.0.3 area 0",
            "end"
        )
        runCli(
            r3, "enable", "conf t",
            "int gi0/0", "ip address 10.0.23.2 255.255.255.252", "no shut",
            "int gi0/1", "ip address 192.168.30.1 255.255.255.0", "no shut",
            "router ospf 1",
            "router-id 3.3.3.3",
            "passive-interface gi0/1",
            "network 10.0.23.0 0.0.0.3 area 0",
            "network 192.168.30.0 0.0.0.255 area 0",
            "end"
        )
        engine.runUntilIdle()

        // Verify FULL neighbor state across all three routers
        assertTrue(r1.ospfEngine.neighbors.values.any { it.routerId == Ipv4Address.parse("2.2.2.2") && it.state == OspfNeighborState.FULL })
        assertTrue(r2.ospfEngine.neighbors.values.count { it.state == OspfNeighborState.FULL } == 2)
        assertTrue(r3.ospfEngine.neighbors.values.any { it.routerId == Ipv4Address.parse("2.2.2.2") && it.state == OspfNeighborState.FULL })

        // Verify R1 learned 192.168.30.0/24 via OSPF (AD 110) through R2 (10.0.12.2)
        val r1ToLan3 = r1.routingTable.lookupIpv4(Ipv4Address.parse("192.168.30.10"), r1.connectedIpv4Routes())
        assertNotNull(r1ToLan3)
        assertEquals(RouteProtocol.OSPF, r1ToLan3!!.protocol)
        assertEquals(Ipv4Address.parse("10.0.12.2"), r1ToLan3.nextHopIp)

        // Verify `show ip ospf neighbor` and `show ip ospf database`
        assertTrue(r2.cli.execute("show ip ospf neighbor").output.contains("FULL/DR"))
        assertTrue(r1.cli.execute("show ip ospf database").output.contains("3.3.3.3"))

        // Real end-to-end ping PC1 -> R1 -> R2 -> R3 -> PC2
        var summary: PingSummary? = null
        pc1.startPing(Ipv4Address.parse("192.168.30.10"), count = 3, intervalMs = 100L) { summary = it }
        engine.runUntilIdle()
        assertEquals(3, summary?.received, "PC1 -> PC2 ping across 3 OSPF routers must succeed 100%")
    }

    @Test
    fun `OSPF authentication key mismatch prevents adjacency formation`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0022_44L)
        val r1 = RouterDevice(DeviceId("R1"), "R1", gigabitPorts = 2, macGenerator = macGen)
        val r2 = RouterDevice(DeviceId("R2"), "R2", gigabitPorts = 2, macGenerator = macGen)
        engine.topology.addDevice(r1)
        engine.topology.addDevice(r2)
        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 0), r2.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)

        runCli(
            r1, "enable", "conf t",
            "int gi0/0", "ip address 10.0.0.1 255.255.255.252", "ip ospf authentication-key SecretA", "no shut",
            "router ospf 1", "network 10.0.0.0 0.0.0.3 area 0", "end"
        )
        runCli(
            r2, "enable", "conf t",
            "int gi0/0", "ip address 10.0.0.2 255.255.255.252", "ip ospf authentication-key WrongKey", "no shut",
            "router ospf 1", "network 10.0.0.0 0.0.0.3 area 0", "end"
        )
        engine.runUntilIdle()

        assertTrue(r1.ospfEngine.neighbors.isEmpty(), "Mismatched OSPF auth key must reject Hellos")
        assertTrue(r2.ospfEngine.neighbors.isEmpty(), "Mismatched OSPF auth key must reject Hellos")

        // Fix auth key on R2 -> adjacency immediately converges to FULL!
        runCli(r2, "conf t", "int gi0/0", "ip ospf authentication-key SecretA", "end")
        r2.triggerRoutingConvergence()
        engine.runUntilIdle()

        assertTrue(r1.ospfEngine.neighbors.values.any { it.state == OspfNeighborState.FULL })
    }

    @Test
    fun `EIGRP DUAL computes feasible successor and installs unequal cost paths with variance`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0033_44L)
        val r1 = RouterDevice(DeviceId("R1"), "R1", gigabitPorts = 3, macGenerator = macGen)
        val r2 = RouterDevice(DeviceId("R2"), "R2", gigabitPorts = 3, macGenerator = macGen)
        val r3 = RouterDevice(DeviceId("R3"), "R3", gigabitPorts = 3, macGenerator = macGen)
        listOf(r1, r2, r3).forEach { engine.topology.addDevice(it) }

        // Triangle: R1--R3 (fast Gi0/0), R1--R2--R3 (higher delay via R2), R3 has Loopback0 10.99.99.0/24
        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 0), r3.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 1), r2.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(r2.id, InterfaceName.gigabitEthernet(0, 1), r3.id, InterfaceName.gigabitEthernet(0, 1), CableType.COPPER_CROSSOVER)

        // Make R1->R2 link slightly slower delay so FD via R2 > FD via R3, while RD from R2 < R1's best FD (Wait: ensure Feasibility Condition RD < bestFD holds!)
        r1.eigrpEngine.interfaceDelaysTensUsec[InterfaceName.gigabitEthernet(0, 0)] = 20L
        r1.eigrpEngine.interfaceDelaysTensUsec[InterfaceName.gigabitEthernet(0, 1)] = 30L
        r2.eigrpEngine.interfaceDelaysTensUsec[InterfaceName.gigabitEthernet(0, 1)] = 5L
        r3.eigrpEngine.interfaceDelaysTensUsec[InterfaceName.gigabitEthernet(0, 0)] = 20L
        r3.eigrpEngine.interfaceDelaysTensUsec[InterfaceName.gigabitEthernet(0, 1)] = 5L

        runCli(
            r1, "enable", "conf t",
            "int gi0/0", "ip address 10.0.13.1 255.255.255.252", "no shut",
            "int gi0/1", "ip address 10.0.12.1 255.255.255.252", "no shut",
            "router eigrp 100", "no auto-summary",
            "network 10.0.0.0 0.255.255.255", "end"
        )
        runCli(
            r2, "enable", "conf t",
            "int gi0/0", "ip address 10.0.12.2 255.255.255.252", "no shut",
            "int gi0/1", "ip address 10.0.23.1 255.255.255.252", "no shut",
            "router eigrp 100", "no auto-summary",
            "network 10.0.0.0 0.255.255.255", "end"
        )
        runCli(
            r3, "enable", "conf t",
            "int lo0", "ip address 10.99.99.1 255.255.255.0",
            "int gi0/0", "ip address 10.0.13.2 255.255.255.252", "no shut",
            "int gi0/1", "ip address 10.0.23.2 255.255.255.252", "no shut",
            "router eigrp 100", "no auto-summary",
            "network 10.0.0.0 0.255.255.255", "end"
        )
        engine.runUntilIdle()

        // Verify R1 has both neighbors and sees a Feasible Successor for 10.99.99.0/24
        assertEquals(2, r1.eigrpEngine.neighbors.size)
        val fs = r1.eigrpEngine.feasibleSuccessorsFor(Ipv4Address.parse("10.99.99.0"), 24)
        assertTrue(fs.isNotEmpty(), "Expected Feasible Successor in EIGRP topology:\n${r1.eigrpEngine.formatShowTopology()}")

        // With default variance = 1, only the single best Successor is in the active RIB
        val ribVar1 = r1.routingTable.buildActiveIpv4Rib(r1.connectedIpv4Routes())
            .filter { it.network == Ipv4Address.parse("10.99.99.0") }
        assertEquals(1, ribVar1.size)

        // Enable `variance 2` -> DUAL installs BOTH Successor and Feasible Successor for unequal-cost load balancing!
        runCli(r1, "conf t", "router eigrp 100", "variance 2", "end")
        val ribVar2 = r1.routingTable.buildActiveIpv4Rib(r1.connectedIpv4Routes())
            .filter { it.network == Ipv4Address.parse("10.99.99.0") }
        assertEquals(2, ribVar2.size, "Expected 2 unequal-cost EIGRP routes with variance 2")
        assertTrue(r1.cli.execute("show ip eigrp topology").output.contains("[Feasible Successor]"))
    }

    @Test
    fun `IPv6 addressing unicast routing and static IPv6 route lookup work via Cisco CLI`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val r1 = RouterDevice(DeviceId("R1"), "R1", gigabitPorts = 2)
        engine.topology.addDevice(r1)

        runCli(
            r1, "enable", "conf t",
            "ipv6 unicast-routing",
            "int lo0", "ipv6 address 2001:db8:1::1/64",
            "exit",
            "ipv6 route 2001:db8:2::/64 2001:db8:1::2",
            "end"
        )

        assertTrue(r1.ipv6UnicastRouting)
        val route = r1.routingTable.lookupIpv6(Ipv6Address.parse("2001:db8:2::42"), r1.connectedIpv6Routes())
        assertNotNull(route)
        assertEquals(RouteProtocol.STATIC, route!!.protocol)
        assertEquals(Ipv6Address.parse("2001:db8:1::2"), route.nextHop)

        val brief = r1.cli.execute("show ipv6 interface brief").output
        assertTrue(brief.contains("2001:db8:1::1/64"), "Expected IPv6 address in brief:\n$brief")
        assertTrue(brief.contains("fe80::"), "Expected auto-generated EUI-64 link-local address:\n$brief")
        val v6RouteOut = r1.cli.execute("show ipv6 route").output
        assertTrue(v6RouteOut.contains("2001:db8:2::/64"), "Expected static IPv6 route:\n$v6RouteOut")
        assertFalse(r1.generateRunningConfig().isBlank())
    }
}
