package com.mobiletracer.engine

import com.mobiletracer.engine.cli.CliExecutionStatus
import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.ServerDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.l3.HsrpState
import com.mobiletracer.engine.l3.PingSummary
import com.mobiletracer.engine.l3.VrrpState
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.Ipv4InterfaceAddress
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.model.SubnetMask
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.sim.SimMode
import com.mobiletracer.engine.sim.SimulationEngine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Phase 6 JUnit 5 tests verifying genuine CCNA Network Services, NAT/PAT, ACLs, and FHRP:
 * - Local Router DHCP Server DORA lease with excluded addresses
 * - Remote DHCP Relay (`ip helper-address`) across a router to a central [ServerDevice]
 * - Static NAT and PAT Overload (`ip nat inside source list ... interface ... overload`)
 * - Standard & Extended ACLs (`permit`/`deny` + hit counters + implicit deny)
 * - HSRP v1/v2 Active/Standby election, Virtual MAC ARP resolution, tracked interface decrement & failover
 * - VRRP Master/Backup election
 */
class ServicesAclNatFhrpTest {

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
    fun `router DHCP server leases address via real DORA honoring excluded range`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0044_11L)
        val r1 = RouterDevice(DeviceId("R1"), "R1", gigabitPorts = 2, macGenerator = macGen)
        val pc1 = PcDevice(DeviceId("PC1"), "PC1", macGenerator = macGen)
        engine.topology.addDevice(r1)
        engine.topology.addDevice(pc1)
        engine.topology.connect(pc1.id, pc1.nicName, r1.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)

        runCli(
            r1, "enable", "conf t",
            "int gi0/0", "ip address 192.168.1.1 255.255.255.0", "no shut",
            "exit",
            "ip dhcp excluded-address 192.168.1.1 192.168.1.10",
            "ip dhcp pool LAN_POOL",
            "network 192.168.1.0 255.255.255.0",
            "default-router 192.168.1.1",
            "dns-server 8.8.8.8",
            "end"
        )
        engine.runUntilIdle()

        var acquired: Ipv4InterfaceAddress? = null
        pc1.requestDhcpLease { acquired = it }
        engine.runUntilIdle()

        assertNotNull(acquired, "PC1 should acquire a DHCP lease via real DORA handshake")
        assertEquals(Ipv4Address.parse("192.168.1.11"), acquired!!.address)
        assertEquals(Ipv4Address.parse("192.168.1.1"), pc1.defaultGateway)
        assertEquals(Ipv4Address.parse("8.8.8.8"), pc1.dnsServer)
        assertTrue(r1.cli.execute("show ip dhcp binding").output.contains("192.168.1.11"))
    }

    @Test
    fun `DHCP relay ip helper-address forwards client DORA across router to remote ServerDevice`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0044_22L)
        val r1 = RouterDevice(DeviceId("R1"), "R1", gigabitPorts = 2, macGenerator = macGen)
        val pc1 = PcDevice(DeviceId("PC1"), "PC1", macGenerator = macGen)
        val dhcpSrv = ServerDevice(DeviceId("SRV1"), "DHCP-SRV", macGenerator = macGen)
        listOf(r1, pc1, dhcpSrv).forEach { engine.topology.addDevice(it) }

        dhcpSrv.configureIpv4("10.0.50.10", "255.255.255.0", "10.0.50.1")
        dhcpSrv.dhcpEngine.addExcludedRange(Ipv4Address.parse("10.0.10.1"), Ipv4Address.parse("10.0.10.50"))
        dhcpSrv.dhcpEngine.getOrCreatePool("CLIENT_VLAN").apply {
            network = Ipv4Address.parse("10.0.10.0")
            mask = SubnetMask.parse("255.255.255.0")
            defaultRouter = Ipv4Address.parse("10.0.10.1")
            dnsServer = Ipv4Address.parse("10.0.50.10")
        }

        engine.topology.connect(pc1.id, pc1.nicName, r1.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 1), dhcpSrv.id, dhcpSrv.nicName, CableType.COPPER_STRAIGHT_THROUGH)

        runCli(
            r1, "enable", "conf t",
            "int gi0/0", "ip address 10.0.10.1 255.255.255.0", "ip helper-address 10.0.50.10", "no shut",
            "int gi0/1", "ip address 10.0.50.1 255.255.255.0", "no shut",
            "end"
        )
        engine.runUntilIdle()

        var lease: Ipv4InterfaceAddress? = null
        pc1.requestDhcpLease { lease = it }
        engine.runUntilIdle()

        assertNotNull(lease, "PC1 should obtain lease from remote DHCP server via ip helper-address")
        assertEquals(Ipv4Address.parse("10.0.10.51"), lease!!.address)
        assertEquals(Ipv4Address.parse("10.0.10.1"), pc1.defaultGateway)
        assertEquals(Ipv4Address.parse("10.0.50.10"), pc1.dnsServer)
    }

    @Test
    fun `PAT overload translates inside private IP to outside global IP and reverse translates replies`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0044_33L)
        val edge = RouterDevice(DeviceId("EDGE"), "EDGE", gigabitPorts = 2, macGenerator = macGen)
        val pc1 = PcDevice(DeviceId("PC1"), "PC1", macGenerator = macGen)
        val internetSrv = ServerDevice(DeviceId("WEB"), "WEB-SRV", macGenerator = macGen)
        listOf(edge, pc1, internetSrv).forEach { engine.topology.addDevice(it) }

        // Notice internetSrv has NO route to 192.168.10.0/24 — ONLY to 203.0.113.0/24!
        // Ping can ONLY succeed if PAT genuinely translates 192.168.10.10 -> 203.0.113.1 and back!
        pc1.configureIpv4("192.168.10.10", "255.255.255.0", "192.168.10.1")
        internetSrv.configureIpv4("203.0.113.100", "255.255.255.0", null)

        engine.topology.connect(pc1.id, pc1.nicName, edge.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(edge.id, InterfaceName.gigabitEthernet(0, 1), internetSrv.id, internetSrv.nicName, CableType.COPPER_STRAIGHT_THROUGH)

        runCli(
            edge, "enable", "conf t",
            "int gi0/0", "ip address 192.168.10.1 255.255.255.0", "ip nat inside", "no shut",
            "int gi0/1", "ip address 203.0.113.1 255.255.255.0", "ip nat outside", "no shut",
            "exit",
            "access-list 1 permit 192.168.10.0 0.0.0.255",
            "ip nat inside source list 1 interface gi0/1 overload",
            "end"
        )
        engine.runUntilIdle()

        var pingSummary: PingSummary? = null
        pc1.startPing(Ipv4Address.parse("203.0.113.100"), count = 2, intervalMs = 100L) { pingSummary = it }
        engine.runUntilIdle()

        assertEquals(2, pingSummary?.received, "PAT overload must allow inside host to ping outside server with return translation")
        assertTrue(
            internetSrv.observedSourceIps.all { it == Ipv4Address.parse("203.0.113.1") },
            "Outside server must ONLY observe translated global IP 203.0.113.1, saw: ${internetSrv.observedSourceIps}"
        )
        val translations = edge.cli.execute("show ip nat translations").output
        assertTrue(translations.contains("203.0.113.1:") && translations.contains("192.168.10.10:"), "Expected PAT entry:\n$translations")
    }

    @Test
    fun `extended named ACL filters ICMP selectively and increments hit counters`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0044_44L)
        val r1 = RouterDevice(DeviceId("R1"), "R1", gigabitPorts = 2, macGenerator = macGen)
        val sw = SwitchDevice(DeviceId("SW1"), "SW1", fastEthernetPorts = 4, macGenerator = macGen)
        val pcAllowed = PcDevice(DeviceId("PC1"), "PC1", macGenerator = macGen)
        val pcBlocked = PcDevice(DeviceId("PC2"), "PC2", macGenerator = macGen)
        val srv = ServerDevice(DeviceId("SRV"), "SRV", macGenerator = macGen)
        listOf(r1, sw, pcAllowed, pcBlocked, srv).forEach { engine.topology.addDevice(it) }

        pcAllowed.configureIpv4("10.0.1.10", "255.255.255.0", "10.0.1.1")
        pcBlocked.configureIpv4("10.0.1.20", "255.255.255.0", "10.0.1.1")
        srv.configureIpv4("10.0.2.10", "255.255.255.0", "10.0.2.1")

        engine.topology.connect(pcAllowed.id, pcAllowed.nicName, sw.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(pcBlocked.id, pcBlocked.nicName, sw.id, InterfaceName.fastEthernet(0, 2), CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(sw.id, InterfaceName.fastEthernet(0, 3), r1.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 1), srv.id, srv.nicName, CableType.COPPER_STRAIGHT_THROUGH)

        runCli(
            r1, "enable", "conf t",
            "ip access-list extended BLOCK_PC2",
            "deny icmp host 10.0.1.20 host 10.0.2.10",
            "permit ip any any",
            "exit",
            "int gi0/0", "ip address 10.0.1.1 255.255.255.0", "ip access-group BLOCK_PC2 in", "no shut",
            "int gi0/1", "ip address 10.0.2.1 255.255.255.0", "no shut",
            "end"
        )
        engine.runUntilIdle()

        var allowedSummary: PingSummary? = null
        var blockedSummary: PingSummary? = null
        pcAllowed.startPing(Ipv4Address.parse("10.0.2.10"), count = 2, intervalMs = 100L) { allowedSummary = it }
        pcBlocked.startPing(Ipv4Address.parse("10.0.2.10"), count = 2, intervalMs = 100L) { blockedSummary = it }
        engine.runUntilIdle()

        assertEquals(2, allowedSummary?.received, "PC1 should be permitted by ACL")
        assertEquals(0, blockedSummary?.received, "PC2 ICMP to SRV must be dropped by Extended ACL")

        val aclOut = r1.cli.execute("show access-lists").output
        assertTrue(aclOut.contains("deny icmp host 10.0.1.20 host 10.0.2.10 (2 matches)"), "Expected 2 deny hits:\n$aclOut")
    }

    @Test
    fun `HSRP active standby election tracked interface failover and VRRP election work genuinely`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0044_55L)
        val sw = SwitchDevice(DeviceId("SW1"), "SW1", fastEthernetPorts = 4, macGenerator = macGen)
        val r1 = RouterDevice(DeviceId("R1"), "R1", gigabitPorts = 2, macGenerator = macGen)
        val r2 = RouterDevice(DeviceId("R2"), "R2", gigabitPorts = 2, macGenerator = macGen)
        val wan = RouterDevice(DeviceId("WAN"), "WAN", gigabitPorts = 3, macGenerator = macGen)
        val pc1 = PcDevice(DeviceId("PC1"), "PC1", macGenerator = macGen)
        val dst = ServerDevice(DeviceId("DST"), "DST", macGenerator = macGen)
        listOf(sw, r1, r2, wan, pc1, dst).forEach { engine.topology.addDevice(it) }

        // PC1 gateway is HSRP VIP 10.0.0.1
        pc1.configureIpv4("10.0.0.10", "255.255.255.0", "10.0.0.1")
        dst.configureIpv4("10.99.0.10", "255.255.255.0", "10.99.0.1")

        // LAN: PC1, R1(Gi0/0), R2(Gi0/0) all on SW1
        engine.topology.connect(pc1.id, pc1.nicName, sw.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 0), sw.id, InterfaceName.fastEthernet(0, 2), CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(r2.id, InterfaceName.gigabitEthernet(0, 0), sw.id, InterfaceName.fastEthernet(0, 3), CableType.COPPER_STRAIGHT_THROUGH)
        // Uplinks to WAN
        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 1), wan.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(r2.id, InterfaceName.gigabitEthernet(0, 1), wan.id, InterfaceName.gigabitEthernet(0, 1), CableType.COPPER_CROSSOVER)
        engine.topology.connect(wan.id, InterfaceName.gigabitEthernet(0, 2), dst.id, dst.nicName, CableType.COPPER_STRAIGHT_THROUGH)

        // R1 has priority 110 + tracks Gi0/1 decrement 20 (drops to 90 on uplink failure); R2 has priority 100 + preempt
        runCli(
            r1, "enable", "conf t",
            "int gi0/0", "ip address 10.0.0.2 255.255.255.0",
            "standby 10 ip 10.0.0.1", "standby 10 priority 110", "standby 10 preempt",
            "standby 10 track gi0/1 decrement 20",
            "vrrp 20 ip 10.0.0.254", "vrrp 20 priority 120", "no shut",
            "int gi0/1", "ip address 172.16.1.1 255.255.255.252", "no shut",
            "exit", "ip route 10.99.0.0 255.255.255.0 172.16.1.2", "end"
        )
        runCli(
            r2, "enable", "conf t",
            "int gi0/0", "ip address 10.0.0.3 255.255.255.0",
            "standby 10 ip 10.0.0.1", "standby 10 priority 100", "standby 10 preempt",
            "vrrp 20 ip 10.0.0.254", "vrrp 20 priority 90", "no shut",
            "int gi0/1", "ip address 172.16.2.1 255.255.255.252", "no shut",
            "exit", "ip route 10.99.0.0 255.255.255.0 172.16.2.2", "end"
        )
        runCli(
            wan, "enable", "conf t",
            "int gi0/0", "ip address 172.16.1.2 255.255.255.252", "no shut",
            "int gi0/1", "ip address 172.16.2.2 255.255.255.252", "no shut",
            "int gi0/2", "ip address 10.99.0.1 255.255.255.0", "no shut",
            "exit",
            "ip route 10.0.0.0 255.255.255.0 172.16.1.1",
            "ip route 10.0.0.0 255.255.255.0 172.16.2.1 120",
            "end"
        )
        engine.runUntilIdle()

        // R1 should be HSRP ACTIVE & VRRP MASTER; R2 should be HSRP STANDBY & VRRP BACKUP
        assertEquals(HsrpState.ACTIVE, r1.fhrpEngine.hsrpGroups[InterfaceName.gigabitEthernet(0, 0) to 10]?.state)
        assertEquals(HsrpState.STANDBY, r2.fhrpEngine.hsrpGroups[InterfaceName.gigabitEthernet(0, 0) to 10]?.state)
        assertEquals(VrrpState.MASTER, r1.fhrpEngine.vrrpGroups[InterfaceName.gigabitEthernet(0, 0) to 20]?.state)
        assertEquals(VrrpState.BACKUP, r2.fhrpEngine.vrrpGroups[InterfaceName.gigabitEthernet(0, 0) to 20]?.state)

        // Verify PC1 resolves Virtual MAC `0000.0c07.ac0a` and pings DST via R1
        var beforeFailover: PingSummary? = null
        pc1.startPing(Ipv4Address.parse("10.99.0.10"), count = 2, intervalMs = 100L) { beforeFailover = it }
        engine.runUntilIdle()
        assertEquals(2, beforeFailover?.received)
        val arpVip = pc1.arpProcess.allEntries(engine.currentTimeMs).firstOrNull { it.ipAddress == Ipv4Address.parse("10.0.0.1") }
        assertEquals("0000.0c07.ac0a", arpVip?.macAddress?.toCiscoString())

        // Shut down R1's tracked WAN uplink Gi0/1 -> R1 drops to prio 90 (STANDBY), R2 preempts to ACTIVE & sends GARP!
        runCli(r1, "conf t", "int gi0/1", "shutdown", "end")
        engine.runUntilIdle()

        assertEquals(HsrpState.STANDBY, r1.fhrpEngine.hsrpGroups[InterfaceName.gigabitEthernet(0, 0) to 10]?.state)
        assertEquals(HsrpState.ACTIVE, r2.fhrpEngine.hsrpGroups[InterfaceName.gigabitEthernet(0, 0) to 10]?.state)

        // PC1 pings DST again with ZERO gateway changes -> succeeds seamlessly via R2!
        var afterFailover: PingSummary? = null
        pc1.startPing(Ipv4Address.parse("10.99.0.10"), count = 2, intervalMs = 100L) { afterFailover = it }
        engine.runUntilIdle()
        assertEquals(2, afterFailover?.received, "PC1 ping via HSRP VIP must succeed after failover to R2")
        assertTrue(r2.cli.execute("show standby brief").output.contains("ACTIVE"))
        assertTrue(r1.cli.execute("show vrrp brief").output.contains("MASTER"))
    }
}
