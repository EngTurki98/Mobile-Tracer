package com.mobiletracer.engine

import com.mobiletracer.engine.cli.CliExecutionStatus
import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.ServerDevice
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
 * - Mutual Route Redistribution (OSPF <-> EIGRP) with seed metrics & Route-Map tag loop prevention
 * - Prefix-Lists (`ge`/`le`) & Distribute-List route filtering
 * - Policy-Based Routing (PBR) overriding destination-based RIB next-hop per source host
 * - VRF-Lite strict customer isolation with overlapping IPv4 address spaces
 */
class RedistributionPbrVrfTest {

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
    fun `mutual OSPF and EIGRP redistribution with route-map tag loop prevention connects both domains`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0072_11L)
        // PC1 -- R_OSPF --(OSPF Area 0)-- R_ASBR --(EIGRP 100)-- R_EIGRP -- PC2
        val pc1 = PcDevice(DeviceId("PC1"), "PC1", macGenerator = macGen)
        val rOspf = RouterDevice(DeviceId("RO"), "R-OSPF", gigabitPorts = 2, macGenerator = macGen)
        val rAsbr = RouterDevice(DeviceId("ASBR"), "ASBR", gigabitPorts = 2, macGenerator = macGen)
        val rEigrp = RouterDevice(DeviceId("RE"), "R-EIGRP", gigabitPorts = 2, macGenerator = macGen)
        val pc2 = PcDevice(DeviceId("PC2"), "PC2", macGenerator = macGen)
        listOf(pc1, rOspf, rAsbr, rEigrp, pc2).forEach { engine.topology.addDevice(it) }

        pc1.configureIpv4("10.10.0.10", "255.255.255.0", "10.10.0.1")
        pc2.configureIpv4("10.20.0.10", "255.255.255.0", "10.20.0.1")

        engine.topology.connect(pc1.id, pc1.nicName, rOspf.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(rOspf.id, InterfaceName.gigabitEthernet(0, 1), rAsbr.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(rAsbr.id, InterfaceName.gigabitEthernet(0, 1), rEigrp.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(rEigrp.id, InterfaceName.gigabitEthernet(0, 1), pc2.id, pc2.nicName, CableType.COPPER_STRAIGHT_THROUGH)

        runCli(
            rOspf, "enable", "conf t",
            "int gi0/0", "ip address 10.10.0.1 255.255.255.0", "no shut",
            "int gi0/1", "ip address 172.16.1.1 255.255.255.252", "no shut",
            "router ospf 1", "router-id 1.1.1.1",
            "network 10.10.0.0 0.0.0.255 area 0",
            "network 172.16.1.0 0.0.0.3 area 0", "end"
        )
        runCli(
            rEigrp, "enable", "conf t",
            "int gi0/0", "ip address 172.16.2.2 255.255.255.252", "no shut",
            "int gi0/1", "ip address 10.20.0.1 255.255.255.0", "no shut",
            "router eigrp 100", "no auto-summary",
            "network 172.16.2.0 0.0.0.3",
            "network 10.20.0.0 0.0.0.255", "end"
        )
        runCli(
            rAsbr, "enable", "conf t",
            "int gi0/0", "ip address 172.16.1.2 255.255.255.252", "no shut",
            "int gi0/1", "ip address 172.16.2.1 255.255.255.252", "no shut",
            "exit",
            // Tag-based loop prevention route-maps
            "route-map EIGRP_TO_OSPF deny 10", "match tag 110", "exit",
            "route-map EIGRP_TO_OSPF permit 20", "set tag 90", "set metric 50", "exit",
            "route-map OSPF_TO_EIGRP deny 10", "match tag 90", "exit",
            "route-map OSPF_TO_EIGRP permit 20", "set tag 110", "exit",
            "router ospf 1", "router-id 2.2.2.2",
            "network 172.16.1.0 0.0.0.3 area 0",
            "redistribute eigrp 100 subnets route-map EIGRP_TO_OSPF", "exit",
            "router eigrp 100", "no auto-summary",
            "network 172.16.2.0 0.0.0.3",
            "redistribute ospf 1 metric 100000 10 255 1 1500 route-map OSPF_TO_EIGRP", "end"
        )
        engine.runUntilIdle()
        rAsbr.runRedistribution()
        engine.runUntilIdle()

        // R-OSPF learns 10.20.0.0/24 as OSPF External Type 2 (O E2) with tag 90 and metric 50
        val ospfExt = rOspf.routingTable.lookupIpv4(Ipv4Address.parse("10.20.0.10"), rOspf.connectedIpv4Routes())
        assertNotNull(ospfExt, "R-OSPF must learn 10.20.0.0/24 via redistribution")
        assertEquals(RouteProtocol.OSPF_E2, ospfExt!!.protocol)
        assertEquals(90, ospfExt.tag)
        assertEquals(50L, ospfExt.metric)

        // R-EIGRP learns 10.10.0.0/24 as EIGRP External (D EX, AD 170) with tag 110
        val eigrpExt = rEigrp.routingTable.lookupIpv4(Ipv4Address.parse("10.10.0.10"), rEigrp.connectedIpv4Routes())
        assertNotNull(eigrpExt, "R-EIGRP must learn 10.10.0.0/24 via redistribution")
        assertEquals(RouteProtocol.EIGRP_EX, eigrpExt!!.protocol)
        assertEquals(110, eigrpExt.tag)

        // Real end-to-end ping PC1 (OSPF) -> R-OSPF -> ASBR -> R-EIGRP -> PC2 (EIGRP)!
        var summary: PingSummary? = null
        pc1.startPing(Ipv4Address.parse("10.20.0.10"), count = 3, intervalMs = 100L) { summary = it }
        engine.runUntilIdle()
        assertEquals(3, summary?.received)
    }

    @Test
    fun `prefix-list and distribute-list selectively filter OSPF routes`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0072_22L)
        val r1 = RouterDevice(DeviceId("R1"), "R1", gigabitPorts = 2, macGenerator = macGen)
        val r2 = RouterDevice(DeviceId("R2"), "R2", gigabitPorts = 2, macGenerator = macGen)
        engine.topology.addDevice(r1)
        engine.topology.addDevice(r2)
        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 0), r2.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)

        runCli(
            r2, "enable", "conf t",
            "int lo0", "ip address 192.168.10.1 255.255.255.0",
            "int lo1", "ip address 192.168.20.1 255.255.255.0",
            "int gi0/0", "ip address 10.0.0.2 255.255.255.252", "no shut",
            "router ospf 1", "router-id 2.2.2.2",
            "network 10.0.0.0 0.0.0.3 area 0",
            "network 192.168.10.0 0.0.0.255 area 0",
            "network 192.168.20.0 0.0.0.255 area 0", "end"
        )
        runCli(
            r1, "enable", "conf t",
            "ip prefix-list ALLOW_10 seq 10 permit 192.168.10.0/24",
            "ip prefix-list ALLOW_10 seq 20 deny 0.0.0.0/0 le 32",
            "int gi0/0", "ip address 10.0.0.1 255.255.255.252", "no shut",
            "router ospf 1", "router-id 1.1.1.1",
            "network 10.0.0.0 0.0.0.3 area 0",
            "distribute-list prefix ALLOW_10 in", "end"
        )
        engine.runUntilIdle()

        assertNotNull(r1.routingTable.lookupIpv4(Ipv4Address.parse("192.168.10.1"), r1.connectedIpv4Routes()))
        assertNull(
            r1.routingTable.lookupIpv4(Ipv4Address.parse("192.168.20.1"), r1.connectedIpv4Routes()),
            "192.168.20.0/24 must be filtered out by distribute-list prefix ALLOW_10 in"
        )
        assertTrue(r1.cli.execute("show ip prefix-list").output.contains("ALLOW_10"))
    }

    @Test
    fun `Policy-Based Routing redirects matching source traffic away from default RIB path`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0072_33L)
        // PC1 (10.0.0.10) & PC2 (10.0.0.20) -> R1 -> ISP_DEFAULT (normal RIB) or ISP_PBR (PBR override for PC1!)
        val sw = com.mobiletracer.engine.device.SwitchDevice(DeviceId("SW1"), "SW1", fastEthernetPorts = 4, macGenerator = macGen)
        val pcPbr = PcDevice(DeviceId("PC1"), "PC-PBR", macGenerator = macGen)
        val pcNormal = PcDevice(DeviceId("PC2"), "PC-NORM", macGenerator = macGen)
        val r1 = RouterDevice(DeviceId("R1"), "R1", gigabitPorts = 3, macGenerator = macGen)
        val ispDef = RouterDevice(DeviceId("ISP1"), "ISP-DEFAULT", gigabitPorts = 2, macGenerator = macGen)
        val ispPbr = RouterDevice(DeviceId("ISP2"), "ISP-PBR", gigabitPorts = 2, macGenerator = macGen)
        val srvDef = ServerDevice(DeviceId("S1"), "SRV-DEF", macGenerator = macGen)
        val srvPbr = ServerDevice(DeviceId("S2"), "SRV-PBR", macGenerator = macGen)
        listOf(sw, pcPbr, pcNormal, r1, ispDef, ispPbr, srvDef, srvPbr).forEach { engine.topology.addDevice(it) }

        pcPbr.configureIpv4("10.0.0.10", "255.255.255.0", "10.0.0.1")
        pcNormal.configureIpv4("10.0.0.20", "255.255.255.0", "10.0.0.1")
        // Both ISPs host the same anycast destination 198.51.100.50 so we can observe which ISP server actually received the packet!
        srvDef.configureIpv4("198.51.100.50", "255.255.255.0", "198.51.100.1")
        srvPbr.configureIpv4("198.51.100.50", "255.255.255.0", "198.51.100.1")

        engine.topology.connect(pcPbr.id, pcPbr.nicName, sw.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(pcNormal.id, pcNormal.nicName, sw.id, InterfaceName.fastEthernet(0, 2), CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(sw.id, InterfaceName.fastEthernet(0, 3), r1.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 1), ispDef.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 2), ispPbr.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(ispDef.id, InterfaceName.gigabitEthernet(0, 1), srvDef.id, srvDef.nicName, CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(ispPbr.id, InterfaceName.gigabitEthernet(0, 1), srvPbr.id, srvPbr.nicName, CableType.COPPER_STRAIGHT_THROUGH)

        runCli(
            r1, "enable", "conf t",
            "access-list 10 permit host 10.0.0.10",
            "route-map PBR_VIP permit 10",
            "match ip address 10",
            "set ip next-hop 172.16.2.2",
            "exit",
            "int gi0/0", "ip address 10.0.0.1 255.255.255.0", "ip policy route-map PBR_VIP", "no shut",
            "int gi0/1", "ip address 172.16.1.1 255.255.255.252", "no shut",
            "int gi0/2", "ip address 172.16.2.1 255.255.255.252", "no shut",
            "exit",
            // Normal RIB points 198.51.100.0/24 ONLY to ISP-DEFAULT (172.16.1.2)
            "ip route 198.51.100.0 255.255.255.0 172.16.1.2", "end"
        )
        runCli(
            ispDef, "enable", "conf t",
            "int gi0/0", "ip address 172.16.1.2 255.255.255.252", "no shut",
            "int gi0/1", "ip address 198.51.100.1 255.255.255.0", "no shut",
            "exit", "ip route 10.0.0.0 255.255.255.0 172.16.1.1", "end"
        )
        runCli(
            ispPbr, "enable", "conf t",
            "int gi0/0", "ip address 172.16.2.2 255.255.255.252", "no shut",
            "int gi0/1", "ip address 198.51.100.1 255.255.255.0", "no shut",
            "exit", "ip route 10.0.0.0 255.255.255.0 172.16.2.1", "end"
        )
        engine.runUntilIdle()

        var vipPing: PingSummary? = null
        var normPing: PingSummary? = null
        pcPbr.startPing(Ipv4Address.parse("198.51.100.50"), count = 2, intervalMs = 100L) { vipPing = it }
        pcNormal.startPing(Ipv4Address.parse("198.51.100.50"), count = 2, intervalMs = 100L) { normPing = it }
        engine.runUntilIdle()

        assertEquals(2, vipPing?.received)
        assertEquals(2, normPing?.received)
        // Verify PBR genuinely sent PC1 (10.0.0.10) ONLY to SRV-PBR, and PC2 (10.0.0.20) ONLY to SRV-DEF!
        assertTrue(Ipv4Address.parse("10.0.0.10") in srvPbr.observedSourceIps)
        assertTrue(Ipv4Address.parse("10.0.0.10") !in srvDef.observedSourceIps)
        assertTrue(Ipv4Address.parse("10.0.0.20") in srvDef.observedSourceIps)
        assertTrue(Ipv4Address.parse("10.0.0.20") !in srvPbr.observedSourceIps)
        assertTrue(r1.cli.execute("show route-map").output.contains("Policy routing matches: 2 packets"))
    }

    @Test
    fun `VRF-Lite isolates overlapping customer subnets strictly across separate routing tables`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0072_44L)
        val pe = RouterDevice(DeviceId("PE1"), "PE1", gigabitPorts = 4, macGenerator = macGen)
        val custA1 = PcDevice(DeviceId("A1"), "CustA-1", macGenerator = macGen)
        val custA2 = PcDevice(DeviceId("A2"), "CustA-2", macGenerator = macGen)
        val custB1 = PcDevice(DeviceId("B1"), "CustB-1", macGenerator = macGen)
        listOf(pe, custA1, custA2, custB1).forEach { engine.topology.addDevice(it) }

        // Overlapping subnets: CustA-1 (10.1.0.10) & CustB-1 (10.1.0.10) share IDENTICAL IPs in separate VRFs!
        custA1.configureIpv4("10.1.0.10", "255.255.255.0", "10.1.0.1")
        custA2.configureIpv4("10.2.0.10", "255.255.255.0", "10.2.0.1")
        custB1.configureIpv4("10.1.0.10", "255.255.255.0", "10.1.0.1")

        engine.topology.connect(custA1.id, custA1.nicName, pe.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(custA2.id, custA2.nicName, pe.id, InterfaceName.gigabitEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(custB1.id, custB1.nicName, pe.id, InterfaceName.gigabitEthernet(0, 2), CableType.COPPER_STRAIGHT_THROUGH)

        runCli(
            pe, "enable", "conf t",
            "ip vrf CUST_A", "exit",
            "ip vrf CUST_B", "exit",
            "int gi0/0", "ip vrf forwarding CUST_A", "ip address 10.1.0.1 255.255.255.0", "no shut",
            "int gi0/1", "ip vrf forwarding CUST_A", "ip address 10.2.0.1 255.255.255.0", "no shut",
            "int gi0/2", "ip vrf forwarding CUST_B", "ip address 10.1.0.1 255.255.255.0", "no shut",
            "end"
        )
        engine.runUntilIdle()

        // Intra-VRF ping (CustA-1 -> CustA-2 in CUST_A) succeeds 100%
        var intraVrf: PingSummary? = null
        custA1.startPing(Ipv4Address.parse("10.2.0.10"), count = 2, intervalMs = 100L) { intraVrf = it }
        engine.runUntilIdle()
        assertEquals(2, intraVrf?.received, "Intra-VRF routing inside CUST_A must succeed")

        // Cross-VRF ping (CustB-1 in CUST_B -> CustA-2 in CUST_A) MUST FAIL (strict VRF isolation!)
        var crossVrf: PingSummary? = null
        custB1.startPing(Ipv4Address.parse("10.2.0.10"), count = 2, intervalMs = 100L) { crossVrf = it }
        engine.runUntilIdle()
        assertEquals(0, crossVrf?.received, "CUST_B must NEVER reach CUST_A networks across VRF boundary")

        assertTrue(pe.cli.execute("show ip vrf").output.contains("CUST_A"))
        assertTrue(pe.cli.execute("show ip route vrf CUST_A").output.contains("10.2.0.0/24"))
        assertTrue(!pe.cli.execute("show ip route vrf CUST_B").output.contains("10.2.0.0/24"))
    }
}
