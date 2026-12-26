package com.mobiletracer.engine

import com.mobiletracer.engine.cli.CliExecutionStatus
import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.ServerDevice
import com.mobiletracer.engine.l3.PingSummary
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.packet.EspPacket
import com.mobiletracer.engine.packet.GrePacket
import com.mobiletracer.engine.packet.Ipv4Packet
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.sim.SimMode
import com.mobiletracer.engine.sim.SimulationEngine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Phase 7 CCNP Enterprise tests covering:
 * - GRE Tunnels (`interface Tunnel0`) encapsulating private traffic across an underlay ISP router
 * - IPsec Site-to-Site VPN (`crypto isakmp`, `crypto ipsec transform-set`, `crypto map`) with real ESP frames & PSK validation
 * - QoS MQC (`class-map`, `policy-map`, `service-policy`) DSCP EF (46) wire marking and rate-limiting `police` drops
 * - AAA (`aaa new-model`, TACACS+/RADIUS) authentication & authentic fallback to `local` ONLY on server outage
 */
class GreIpsecQosAaaTest {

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
    fun `GRE tunnel encapsulates private LAN traffic across an ISP underlay with zero private routes`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0073_11L)
        // PC1 (10.1.0.10) -- HQ -- ISP (knows ONLY 203.0.113.0/30 & 198.51.100.0/30) -- BRANCH -- PC2 (10.2.0.10)
        val pc1 = PcDevice(DeviceId("PC1"), "PC1", macGenerator = macGen)
        val hq = RouterDevice(DeviceId("HQ"), "HQ", gigabitPorts = 2, macGenerator = macGen)
        val isp = RouterDevice(DeviceId("ISP"), "ISP", gigabitPorts = 2, macGenerator = macGen)
        val branch = RouterDevice(DeviceId("BR"), "BRANCH", gigabitPorts = 2, macGenerator = macGen)
        val pc2 = PcDevice(DeviceId("PC2"), "PC2", macGenerator = macGen)
        listOf(pc1, hq, isp, branch, pc2).forEach { engine.topology.addDevice(it) }

        pc1.configureIpv4("10.1.0.10", "255.255.255.0", "10.1.0.1")
        pc2.configureIpv4("10.2.0.10", "255.255.255.0", "10.2.0.1")

        engine.topology.connect(pc1.id, pc1.nicName, hq.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(hq.id, InterfaceName.gigabitEthernet(0, 1), isp.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(isp.id, InterfaceName.gigabitEthernet(0, 1), branch.id, InterfaceName.gigabitEthernet(0, 1), CableType.COPPER_CROSSOVER)
        engine.topology.connect(branch.id, InterfaceName.gigabitEthernet(0, 0), pc2.id, pc2.nicName, CableType.COPPER_STRAIGHT_THROUGH)

        runCli(
            isp, "enable", "conf t",
            "int gi0/0", "ip address 203.0.113.2 255.255.255.252", "no shut",
            "int gi0/1", "ip address 198.51.100.2 255.255.255.252", "no shut", "end"
        )
        runCli(
            hq, "enable", "conf t",
            "int gi0/0", "ip address 10.1.0.1 255.255.255.0", "no shut",
            "int gi0/1", "ip address 203.0.113.1 255.255.255.252", "no shut",
            "int tunnel 0",
            "ip address 172.16.99.1 255.255.255.252",
            "tunnel source gi0/1",
            "tunnel destination 198.51.100.1",
            "tunnel mode gre ip",
            "exit",
            "ip route 198.51.100.0 255.255.255.252 203.0.113.2",
            "ip route 10.2.0.0 255.255.255.0 tunnel 0", "end"
        )
        runCli(
            branch, "enable", "conf t",
            "int gi0/0", "ip address 10.2.0.1 255.255.255.0", "no shut",
            "int gi0/1", "ip address 198.51.100.1 255.255.255.252", "no shut",
            "int tunnel 0",
            "ip address 172.16.99.2 255.255.255.252",
            "tunnel source gi0/1",
            "tunnel destination 203.0.113.1",
            "tunnel mode gre ip",
            "exit",
            "ip route 203.0.113.0 255.255.255.252 198.51.100.2",
            "ip route 10.1.0.0 255.255.255.0 tunnel 0", "end"
        )
        engine.runUntilIdle()

        var summary: PingSummary? = null
        pc1.startPing(Ipv4Address.parse("10.2.0.10"), count = 3, intervalMs = 100L) { summary = it }
        engine.runUntilIdle()

        assertEquals(3, summary?.received, "PC1 -> PC2 ping must traverse GRE tunnel across ISP")
        // Verify genuine GrePacket frames crossed ISP on the wire!
        val greAtIsp = engine.traceHistory.count { rec ->
            rec.deviceId == isp.id && (rec.frame.payload as? Ipv4Packet)?.payload is GrePacket
        }
        assertTrue(greAtIsp >= 6, "Expected genuine GRE-encapsulated packets forwarded across ISP, got $greAtIsp")
    }

    @Test
    fun `IPsec site-to-site VPN encrypts traffic into ESP frames verifies PSK and drops mismatched keys`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0073_22L)
        val pc1 = PcDevice(DeviceId("PC1"), "PC1", macGenerator = macGen)
        val hq = RouterDevice(DeviceId("HQ"), "HQ", gigabitPorts = 2, macGenerator = macGen)
        val isp = RouterDevice(DeviceId("ISP"), "ISP", gigabitPorts = 2, macGenerator = macGen)
        val branch = RouterDevice(DeviceId("BR"), "BRANCH", gigabitPorts = 2, macGenerator = macGen)
        val pc2 = PcDevice(DeviceId("PC2"), "PC2", macGenerator = macGen)
        listOf(pc1, hq, isp, branch, pc2).forEach { engine.topology.addDevice(it) }

        pc1.configureIpv4("10.1.0.10", "255.255.255.0", "10.1.0.1")
        pc2.configureIpv4("10.2.0.10", "255.255.255.0", "10.2.0.1")

        engine.topology.connect(pc1.id, pc1.nicName, hq.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(hq.id, InterfaceName.gigabitEthernet(0, 1), isp.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(isp.id, InterfaceName.gigabitEthernet(0, 1), branch.id, InterfaceName.gigabitEthernet(0, 1), CableType.COPPER_CROSSOVER)
        engine.topology.connect(branch.id, InterfaceName.gigabitEthernet(0, 0), pc2.id, pc2.nicName, CableType.COPPER_STRAIGHT_THROUGH)

        runCli(
            isp, "enable", "conf t",
            "int gi0/0", "ip address 203.0.113.2 255.255.255.252", "no shut",
            "int gi0/1", "ip address 198.51.100.2 255.255.255.252", "no shut", "end"
        )
        runCli(
            hq, "enable", "conf t",
            "crypto isakmp policy 10", "encryption aes", "hash sha", "authentication pre-share", "group 14", "exit",
            "crypto isakmp key SuperVpnKey! address 198.51.100.1",
            "crypto ipsec transform-set CORP_TS esp-aes esp-sha-hmac",
            "ip access-list extended VPN_TRAFFIC", "permit ip 10.1.0.0 0.0.0.255 10.2.0.0 0.0.0.255", "exit",
            "crypto map VPN_MAP 10 ipsec-isakmp", "set peer 198.51.100.1", "set transform-set CORP_TS", "match address VPN_TRAFFIC", "exit",
            "int gi0/0", "ip address 10.1.0.1 255.255.255.0", "no shut",
            "int gi0/1", "ip address 203.0.113.1 255.255.255.252", "crypto map VPN_MAP", "no shut",
            "exit",
            "ip route 0.0.0.0 0.0.0.0 203.0.113.2", "end"
        )
        runCli(
            branch, "enable", "conf t",
            "crypto isakmp policy 10", "encryption aes", "hash sha", "authentication pre-share", "group 14", "exit",
            "crypto isakmp key SuperVpnKey! address 203.0.113.1",
            "crypto ipsec transform-set CORP_TS esp-aes esp-sha-hmac",
            "ip access-list extended VPN_TRAFFIC", "permit ip 10.2.0.0 0.0.0.255 10.1.0.0 0.0.0.255", "exit",
            "crypto map VPN_MAP 10 ipsec-isakmp", "set peer 203.0.113.1", "set transform-set CORP_TS", "match address VPN_TRAFFIC", "exit",
            "int gi0/0", "ip address 10.2.0.1 255.255.255.0", "no shut",
            "int gi0/1", "ip address 198.51.100.1 255.255.255.252", "crypto map VPN_MAP", "no shut",
            "exit",
            "ip route 0.0.0.0 0.0.0.0 198.51.100.2", "end"
        )
        engine.runUntilIdle()

        // 1. Matching PSK -> real ESP packets cross ISP and ping succeeds 100%!
        var okPing: PingSummary? = null
        pc1.startPing(Ipv4Address.parse("10.2.0.10"), count = 3, intervalMs = 100L) { okPing = it }
        engine.runUntilIdle()

        assertEquals(3, okPing?.received, "Site-to-Site IPsec VPN ping must succeed with matching PSK")
        val espAtIsp = engine.traceHistory.count { rec ->
            rec.deviceId == isp.id && (rec.frame.payload as? Ipv4Packet)?.payload is EspPacket
        }
        assertTrue(espAtIsp >= 6, "Expected genuine ESP-encrypted packets crossing ISP, got $espAtIsp")
        assertTrue(hq.cli.execute("show crypto isakmp sa").output.contains("QM_IDLE"))
        assertTrue(hq.cli.execute("show crypto ipsec sa").output.contains("#pkts encrypt: 3"))
        assertTrue(hq.cli.execute("show crypto ipsec sa").output.contains("#pkts decrypt: 3"))

        // 2. Break PSK on BRANCH -> ESP verification fails and ping drops with 0/2 received!
        runCli(branch, "conf t", "crypto isakmp key WrongVpnKey address 203.0.113.1", "end")
        var badPing: PingSummary? = null
        pc1.startPing(Ipv4Address.parse("10.2.0.10"), count = 2, intervalMs = 100L) { badPing = it }
        engine.runUntilIdle()

        assertEquals(0, badPing?.received, "Mismatched IPsec PSK must drop ESP packets")
        assertTrue(branch.cli.execute("show crypto ipsec sa").output.contains("#pkts verify failed: 2"))
    }

    @Test
    fun `QoS MQC marks DSCP EF on the wire and enforces rate-limiting policer drops`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0073_33L)
        val pc1 = PcDevice(DeviceId("PC1"), "PC1", macGenerator = macGen)
        val r1 = RouterDevice(DeviceId("R1"), "R1", gigabitPorts = 2, macGenerator = macGen)
        val srv = ServerDevice(DeviceId("SRV"), "SRV", macGenerator = macGen)
        listOf(pc1, r1, srv).forEach { engine.topology.addDevice(it) }

        pc1.configureIpv4("10.1.0.10", "255.255.255.0", "10.1.0.1")
        srv.configureIpv4("10.2.0.10", "255.255.255.0", "10.2.0.1")

        engine.topology.connect(pc1.id, pc1.nicName, r1.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 1), srv.id, srv.nicName, CableType.COPPER_STRAIGHT_THROUGH)

        // Mark ICMP with DSCP EF (46) and police strictly at 1200 bps (~2 small 60-byte packets per 1s window; 3rd+ dropped!)
        runCli(
            r1, "enable", "conf t",
            "class-map match-all VOICE_ICMP", "match protocol icmp", "exit",
            "policy-map EDGE_QOS",
            "class VOICE_ICMP", "set ip dscp ef", "priority 128", "police 1200", "exit",
            "exit",
            "int gi0/0", "ip address 10.1.0.1 255.255.255.0", "no shut",
            "int gi0/1", "ip address 10.2.0.1 255.255.255.0", "service-policy output EDGE_QOS", "no shut",
            "end"
        )
        engine.runUntilIdle()

        // Send 5 rapid ICMP pings (50ms apart = all 5 within 250ms inside 1-second police window)
        var summary: PingSummary? = null
        pc1.startPing(Ipv4Address.parse("10.2.0.10"), count = 5, payloadBytes = 32, intervalMs = 50L) { summary = it }
        engine.runUntilIdle()

        // 60-byte IPv4+ICMP = 480 bits -> 2 packets (960 bits <= 1200 bps) conform, packets 3..5 exceed and are DROPPED!
        assertEquals(2, summary?.received, "Policer at 1200 bps should conform 2 rapid packets and drop 3 excess packets")
        assertTrue(srv.observedDscpValues.isNotEmpty() && srv.observedDscpValues.all { it == 46 }, "Conforming packets must arrive with DSCP EF (46), saw: ${srv.observedDscpValues}")

        val qosOut = r1.cli.execute("show policy-map interface gi0/1").output
        assertTrue(qosOut.contains("QoS Set dscp 46"), "Expected DSCP 46 in show policy-map:\n$qosOut")
        assertTrue(qosOut.contains("conformed 2 packets, exceeded/dropped 3 packets"), "Expected police counters:\n$qosOut")
    }

    @Test
    fun `AAA TACACS+ authenticates centrally refuses fallback on bad password and falls back to local on outage`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0073_44L)
        val adminPc = PcDevice(DeviceId("PC1"), "AdminPC", macGenerator = macGen)
        val r1 = RouterDevice(DeviceId("R1"), "R1", gigabitPorts = 2, macGenerator = macGen)
        val tacacsSrv = ServerDevice(DeviceId("AAA"), "TACACS-SRV", macGenerator = macGen)
        listOf(adminPc, r1, tacacsSrv).forEach { engine.topology.addDevice(it) }

        adminPc.configureIpv4("10.0.1.10", "255.255.255.0", "10.0.1.1")
        tacacsSrv.configureIpv4("10.0.2.50", "255.255.255.0", "10.0.2.1")
        tacacsSrv.tacacsKey = "TacSecret99"
        tacacsSrv.addAaaUser("corpadmin", "TacacsPass!")

        engine.topology.connect(adminPc.id, adminPc.nicName, r1.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 1), tacacsSrv.id, tacacsSrv.nicName, CableType.COPPER_STRAIGHT_THROUGH)

        runCli(
            r1, "enable", "conf t",
            "ip domain-name enterprise.local",
            "crypto key generate rsa modulus 2048",
            "username fallbackadmin secret LocalBackup!",
            "aaa new-model",
            "tacacs-server host 10.0.2.50 key TacSecret99",
            "aaa authentication login default group tacacs+ local",
            "line vty 0 4", "transport input ssh", "exit",
            "int gi0/0", "ip address 10.0.1.1 255.255.255.0", "no shut",
            "int gi0/1", "ip address 10.0.2.1 255.255.255.0", "no shut", "end"
        )
        engine.runUntilIdle()

        // 1. Valid TACACS+ credentials -> Access-Accept!
        var tacOk = false
        adminPc.connectSsh(Ipv4Address.parse("10.0.1.1"), "corpadmin", "TacacsPass!") { ok, _ -> tacOk = ok }
        engine.runUntilIdle()
        assertTrue(tacOk, "TACACS+ server must authenticate valid corpadmin user")
        assertEquals(1L, tacacsSrv.aaaAuthAccepted)

        // 2. Local fallback user tried while TACACS+ IS reachable -> MUST BE REJECTED (authentic Cisco AAA rule!)
        var noFallbackOk = true
        adminPc.connectSsh(Ipv4Address.parse("10.0.1.1"), "fallbackadmin", "LocalBackup!") { ok, _ -> noFallbackOk = ok }
        engine.runUntilIdle()
        assertFalse(noFallbackOk, "Must NOT fall back to local DB while TACACS+ server is reachable")
        assertEquals(1L, tacacsSrv.aaaAuthRejected)

        // 3. Power off TACACS+ server -> router genuinely falls back to `local` and accepts fallbackadmin!
        tacacsSrv.powerOff()
        engine.runUntilIdle()
        var fallbackOk = false
        adminPc.connectSsh(Ipv4Address.parse("10.0.1.1"), "fallbackadmin", "LocalBackup!") { ok, _ -> fallbackOk = ok }
        engine.runUntilIdle()
        assertTrue(fallbackOk, "When TACACS+ server is unreachable, AAA must fall back to local database")
    }
}
