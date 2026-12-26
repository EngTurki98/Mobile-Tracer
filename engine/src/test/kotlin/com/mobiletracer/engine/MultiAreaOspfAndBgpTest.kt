package com.mobiletracer.engine

import com.mobiletracer.engine.cli.CliExecutionStatus
import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.l3.BgpFsmState
import com.mobiletracer.engine.l3.PingSummary
import com.mobiletracer.engine.l3.RouteProtocol
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.sim.SimMode
import com.mobiletracer.engine.sim.SimulationEngine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Phase 7 CCNP Enterprise tests covering:
 * - Multi-Area OSPF Totally Stubby Area (`area <id> stub no-summary`)
 * - Multi-Area OSPF Virtual Link bridging discontiguous Area 2 across Transit Area 1 to Area 0
 * - iBGP & eBGP FSM (`Established`), Route Reflector (`route-reflector-client`), `next-hop-self`, Peer Groups
 * - BGP Best-Path Selection tuning (`local-preference`, `as-path prepend`, `weight`, `MED`) via Route-Maps
 */
class MultiAreaOspfAndBgpTest {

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
    fun `multi-area OSPF totally stubby area injects default route and filters inter-area prefixes`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0071_11L)
        val r0 = RouterDevice(DeviceId("R0"), "Backbone", gigabitPorts = 2, macGenerator = macGen)
        val abr = RouterDevice(DeviceId("ABR"), "ABR", gigabitPorts = 2, macGenerator = macGen)
        val stubR = RouterDevice(DeviceId("STUB"), "StubR", gigabitPorts = 2, macGenerator = macGen)
        listOf(r0, abr, stubR).forEach { engine.topology.addDevice(it) }

        engine.topology.connect(r0.id, InterfaceName.gigabitEthernet(0, 0), abr.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(abr.id, InterfaceName.gigabitEthernet(0, 1), stubR.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)

        runCli(
            r0, "enable", "conf t",
            "int lo0", "ip address 172.31.0.1 255.255.255.0",
            "int gi0/0", "ip address 10.0.0.1 255.255.255.252", "no shut",
            "router ospf 1", "router-id 1.1.1.1",
            "network 10.0.0.0 0.0.0.3 area 0",
            "network 172.31.0.0 0.0.0.255 area 0",
            "end"
        )
        runCli(
            abr, "enable", "conf t",
            "int gi0/0", "ip address 10.0.0.2 255.255.255.252", "no shut",
            "int gi0/1", "ip address 10.1.0.1 255.255.255.252", "no shut",
            "router ospf 1", "router-id 2.2.2.2",
            "network 10.0.0.0 0.0.0.3 area 0",
            "network 10.1.0.0 0.0.0.3 area 1",
            "area 1 stub no-summary",
            "end"
        )
        runCli(
            stubR, "enable", "conf t",
            "int gi0/0", "ip address 10.1.0.2 255.255.255.252", "no shut",
            "router ospf 1", "router-id 3.3.3.3",
            "network 10.1.0.0 0.0.0.3 area 1",
            "area 1 stub",
            "end"
        )
        engine.runUntilIdle()

        val rib = stubR.routingTable.buildActiveIpv4Rib(stubR.connectedIpv4Routes())
        assertTrue(rib.any { it.isDefaultRoute && it.protocol == RouteProtocol.OSPF_IA }, "Totally Stubby ABR must inject O*IA 0.0.0.0/0")
        assertTrue(rib.none { it.network == Ipv4Address.parse("172.31.0.0") }, "Totally Stubby area must block specific inter-area 172.31.0.0/24 LSA")

        // Still reaches 172.31.0.1 via the injected default route!
        val route = stubR.routingTable.lookupIpv4(Ipv4Address.parse("172.31.0.1"), stubR.connectedIpv4Routes())
        assertNotNull(route)
        assertTrue(route!!.isDefaultRoute)
    }

    @Test
    fun `OSPF virtual-link bridges discontiguous Area 2 across transit Area 1 to Area 0`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0071_22L)
        // R1 (Area 0) -- R2 (Area 0 + Area 1) -- R3 (Area 1 + Area 2) -- R4 (Area 2)
        val r1 = RouterDevice(DeviceId("R1"), "R1", gigabitPorts = 2, macGenerator = macGen)
        val r2 = RouterDevice(DeviceId("R2"), "R2", gigabitPorts = 2, macGenerator = macGen)
        val r3 = RouterDevice(DeviceId("R3"), "R3", gigabitPorts = 2, macGenerator = macGen)
        val r4 = RouterDevice(DeviceId("R4"), "R4", gigabitPorts = 2, macGenerator = macGen)
        listOf(r1, r2, r3, r4).forEach { engine.topology.addDevice(it) }

        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 0), r2.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(r2.id, InterfaceName.gigabitEthernet(0, 1), r3.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(r3.id, InterfaceName.gigabitEthernet(0, 1), r4.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)

        runCli(
            r1, "enable", "conf t",
            "int lo0", "ip address 10.0.1.1 255.255.255.0",
            "int gi0/0", "ip address 10.0.12.1 255.255.255.252", "no shut",
            "router ospf 1", "router-id 1.1.1.1",
            "network 10.0.1.0 0.0.0.255 area 0",
            "network 10.0.12.0 0.0.0.3 area 0", "end"
        )
        runCli(
            r2, "enable", "conf t",
            "int gi0/0", "ip address 10.0.12.2 255.255.255.252", "no shut",
            "int gi0/1", "ip address 10.1.23.1 255.255.255.252", "no shut",
            "router ospf 1", "router-id 2.2.2.2",
            "network 10.0.12.0 0.0.0.3 area 0",
            "network 10.1.23.0 0.0.0.3 area 1", "end"
        )
        runCli(
            r3, "enable", "conf t",
            "int gi0/0", "ip address 10.1.23.2 255.255.255.252", "no shut",
            "int gi0/1", "ip address 10.2.34.1 255.255.255.252", "no shut",
            "router ospf 1", "router-id 3.3.3.3",
            "network 10.1.23.0 0.0.0.3 area 1",
            "network 10.2.34.0 0.0.0.3 area 2", "end"
        )
        runCli(
            r4, "enable", "conf t",
            "int lo0", "ip address 10.2.4.1 255.255.255.0",
            "int gi0/0", "ip address 10.2.34.2 255.255.255.252", "no shut",
            "router ospf 1", "router-id 4.4.4.4",
            "network 10.2.34.0 0.0.0.3 area 2",
            "network 10.2.4.0 0.0.0.255 area 2", "end"
        )
        engine.runUntilIdle()

        // Without virtual-link, R3 is NOT connected to Area 0, so Area 2 prefix 10.2.4.0/24 MUST NOT reach R1!
        assertNull(
            r1.routingTable.lookupIpv4(Ipv4Address.parse("10.2.4.1"), r1.connectedIpv4Routes()),
            "Discontiguous Area 2 must NOT reach Area 0 without a Virtual Link"
        )

        // Configure Virtual Link across Transit Area 1 between R2 (2.2.2.2) and R3 (3.3.3.3)
        runCli(r2, "conf t", "router ospf 1", "area 1 virtual-link 3.3.3.3", "end")
        runCli(r3, "conf t", "router ospf 1", "area 1 virtual-link 2.2.2.2", "end")
        engine.runUntilIdle()

        // Now R1 learns 10.2.4.0/24 via OSPF IA and end-to-end ping R1 -> R4 Loopback0 succeeds!
        val learned = r1.routingTable.lookupIpv4(Ipv4Address.parse("10.2.4.1"), r1.connectedIpv4Routes())
        assertNotNull(learned, "Area 2 prefix 10.2.4.0/24 must reach R1 once Virtual Link is active")
        assertEquals(RouteProtocol.OSPF_IA, learned!!.protocol)

        var pingSummary: PingSummary? = null
        r1.startPing(Ipv4Address.parse("10.2.4.1"), count = 2, intervalMs = 100L) { pingSummary = it }
        engine.runUntilIdle()
        assertEquals(2, pingSummary?.received)
    }

    @Test
    fun `BGP eBGP plus iBGP Route Reflector with next-hop-self and Peer Group delivers end to end traffic`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0071_33L)
        // AS 65001: R1 (Edge) -- R2 (Route Reflector) -- R3 (iBGP RR Client)
        // AS 65002: ISP connected to R1 via eBGP, hosting 203.0.113.0/24
        val isp = RouterDevice(DeviceId("ISP"), "ISP", gigabitPorts = 2, macGenerator = macGen)
        val r1 = RouterDevice(DeviceId("R1"), "R1", gigabitPorts = 2, macGenerator = macGen)
        val r2 = RouterDevice(DeviceId("R2"), "RR", gigabitPorts = 2, macGenerator = macGen)
        val r3 = RouterDevice(DeviceId("R3"), "R3", gigabitPorts = 2, macGenerator = macGen)
        val pc3 = PcDevice(DeviceId("PC3"), "PC3", macGenerator = macGen)
        listOf(isp, r1, r2, r3, pc3).forEach { engine.topology.addDevice(it) }

        pc3.configureIpv4("10.3.0.10", "255.255.255.0", "10.3.0.1")

        engine.topology.connect(isp.id, InterfaceName.gigabitEthernet(0, 0), r1.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 1), r2.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(r2.id, InterfaceName.gigabitEthernet(0, 1), r3.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(r3.id, InterfaceName.gigabitEthernet(0, 1), pc3.id, pc3.nicName, CableType.COPPER_STRAIGHT_THROUGH)

        // IGP (OSPF) inside AS 65001 so R1, R2, R3 have reachability to each other
        runCli(
            isp, "enable", "conf t",
            "int lo0", "ip address 203.0.113.1 255.255.255.0",
            "int gi0/0", "ip address 198.51.100.1 255.255.255.252", "no shut",
            "router bgp 65002", "bgp router-id 9.9.9.9",
            "network 203.0.113.0 mask 255.255.255.0",
            "neighbor 198.51.100.2 remote-as 65001", "end"
        )
        runCli(
            r1, "enable", "conf t",
            "int gi0/0", "ip address 198.51.100.2 255.255.255.252", "no shut",
            "int gi0/1", "ip address 10.0.12.1 255.255.255.252", "no shut",
            "router ospf 1", "network 10.0.12.0 0.0.0.3 area 0", "exit",
            "router bgp 65001", "bgp router-id 1.1.1.1",
            "neighbor 198.51.100.1 remote-as 65002",
            "neighbor 10.0.12.2 remote-as 65001",
            "neighbor 10.0.12.2 next-hop-self", "end"
        )
        runCli(
            r2, "enable", "conf t",
            "int gi0/0", "ip address 10.0.12.2 255.255.255.252", "no shut",
            "int gi0/1", "ip address 10.0.23.1 255.255.255.252", "no shut",
            "router ospf 1", "network 10.0.12.0 0.0.0.3 area 0", "network 10.0.23.0 0.0.0.3 area 0", "exit",
            "router bgp 65001", "bgp router-id 2.2.2.2",
            "neighbor IBGP_CLIENTS peer-group",
            "neighbor IBGP_CLIENTS remote-as 65001",
            "neighbor IBGP_CLIENTS route-reflector-client",
            "neighbor 10.0.12.1 peer-group IBGP_CLIENTS",
            "neighbor 10.0.23.2 peer-group IBGP_CLIENTS", "end"
        )
        runCli(
            r3, "enable", "conf t",
            "int gi0/0", "ip address 10.0.23.2 255.255.255.252", "no shut",
            "int gi0/1", "ip address 10.3.0.1 255.255.255.0", "no shut",
            "router ospf 1", "network 10.0.23.0 0.0.0.3 area 0", "exit",
            "router bgp 65001", "bgp router-id 3.3.3.3",
            "network 10.3.0.0 mask 255.255.255.0",
            "neighbor 10.0.23.1 remote-as 65001", "end"
        )
        engine.runUntilIdle()
        // Trigger BGP sessions now that OSPF IGP converged
        listOf(isp, r1, r2, r3).forEach { it.triggerRoutingConvergence() }
        engine.runUntilIdle()

        // All BGP sessions must be ESTABLISHED
        assertEquals(BgpFsmState.ESTABLISHED, r1.bgpEngine.neighbors[Ipv4Address.parse("198.51.100.1")]?.state)
        assertEquals(BgpFsmState.ESTABLISHED, r3.bgpEngine.neighbors[Ipv4Address.parse("10.0.23.1")]?.state)

        // R2 reflected 203.0.113.0/24 from R1 (client) to R3 (client) with R1's next-hop-self (10.0.12.1)!
        val r3Route = r3.routingTable.lookupIpv4(Ipv4Address.parse("203.0.113.1"), r3.connectedIpv4Routes())
        assertNotNull(r3Route, "R3 must learn 203.0.113.0/24 via iBGP Route Reflector R2")
        assertEquals(RouteProtocol.IBGP, r3Route!!.protocol)

        // ISP learned 10.3.0.0/24 via eBGP with AS_PATH [65001]
        val ispBgpOut = isp.cli.execute("show ip bgp").output
        assertTrue(ispBgpOut.contains("10.3.0.0/24") && ispBgpOut.contains("65001 i"), "Expected eBGP path on ISP:\n$ispBgpOut")

        // Real end-to-end ping PC3 -> R3 -> R2 -> R1 -> ISP Loopback0 (203.0.113.1)!
        var summary: PingSummary? = null
        pc3.startPing(Ipv4Address.parse("203.0.113.1"), count = 2, intervalMs = 100L) { summary = it }
        engine.runUntilIdle()
        assertEquals(2, summary?.received, "PC3 -> ISP ping over iBGP RR + eBGP must succeed 100%")
    }

    @Test
    fun `BGP best-path selection honors Local Preference and AS_PATH prepending via route-maps`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0071_44L)
        // Dual-homed enterprise router R1 peered with ISP_A (AS 65100) and ISP_B (AS 65200), both advertising 198.18.0.0/24
        val r1 = RouterDevice(DeviceId("R1"), "R1", gigabitPorts = 2, macGenerator = macGen)
        val ispA = RouterDevice(DeviceId("ISPA"), "ISP-A", gigabitPorts = 1, macGenerator = macGen)
        val ispB = RouterDevice(DeviceId("ISPB"), "ISP-B", gigabitPorts = 1, macGenerator = macGen)
        listOf(r1, ispA, ispB).forEach { engine.topology.addDevice(it) }

        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 0), ispA.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 1), ispB.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)

        // ISP-A prepends its own AS 65100 twice outbound -> AS_PATH length 3; ISP-B has AS_PATH length 1
        // Then R1 sets Local Preference 250 inbound from ISP-A -> Local Preference beats shorter AS_PATH!
        runCli(
            ispA, "enable", "conf t",
            "int lo0", "ip address 198.18.0.1 255.255.255.0",
            "int gi0/0", "ip address 10.1.0.2 255.255.255.252", "no shut",
            "exit",
            "route-map PREPEND_OUT permit 10",
            "set as-path prepend 65100 65100",
            "exit",
            "router bgp 65100", "bgp router-id 10.10.10.10",
            "network 198.18.0.0 mask 255.255.255.0",
            "neighbor 10.1.0.1 remote-as 65001",
            "neighbor 10.1.0.1 route-map PREPEND_OUT out", "end"
        )
        runCli(
            ispB, "enable", "conf t",
            "int lo0", "ip address 198.18.0.1 255.255.255.0",
            "int gi0/0", "ip address 10.2.0.2 255.255.255.252", "no shut",
            "router bgp 65200", "bgp router-id 20.20.20.20",
            "network 198.18.0.0 mask 255.255.255.0",
            "neighbor 10.2.0.1 remote-as 65001", "end"
        )
        runCli(
            r1, "enable", "conf t",
            "int gi0/0", "ip address 10.1.0.1 255.255.255.252", "no shut",
            "int gi0/1", "ip address 10.2.0.1 255.255.255.252", "no shut",
            "router bgp 65001", "bgp router-id 1.1.1.1",
            "neighbor 10.1.0.2 remote-as 65100",
            "neighbor 10.2.0.2 remote-as 65200", "end"
        )
        engine.runUntilIdle()

        // Step 1: With equal LP (100), shorter AS_PATH via ISP-B (len 1 vs len 3) MUST WIN!
        val beforeLp = r1.bgpEngine.bestPaths[Ipv4Address.parse("198.18.0.0") to 24]
        assertNotNull(beforeLp)
        assertEquals(Ipv4Address.parse("10.2.0.2"), beforeLp!!.nextHop, "Shorter AS_PATH (ISP-B) must beat prepended ISP-A")

        // Step 2: Apply inbound route-map setting local-preference 250 on ISP-A -> LP 250 MUST BEAT shorter AS_PATH!
        runCli(
            r1, "conf t",
            "route-map PREFER_ISPA permit 10",
            "set local-preference 250",
            "exit",
            "router bgp 65001",
            "neighbor 10.1.0.2 route-map PREFER_ISPA in", "end"
        )
        ispA.triggerRoutingConvergence()
        engine.runUntilIdle()

        val afterLp = r1.bgpEngine.bestPaths[Ipv4Address.parse("198.18.0.0") to 24]
        assertNotNull(afterLp)
        assertEquals(Ipv4Address.parse("10.1.0.2"), afterLp!!.nextHop, "Higher Local Preference (250) must override AS_PATH length")
        assertEquals(250, afterLp.localPreference)
        assertEquals(listOf(65100, 65100, 65100), afterLp.asPath)
        assertTrue(r1.cli.execute("show ip bgp summary").output.contains("10.1.0.2"))
    }
}
