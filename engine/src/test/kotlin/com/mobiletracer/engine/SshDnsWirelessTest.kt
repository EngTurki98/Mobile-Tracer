package com.mobiletracer.engine

import com.mobiletracer.engine.cli.CliExecutionStatus
import com.mobiletracer.engine.device.AccessPointDevice
import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.ServerDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.device.WirelessSecurityMode
import com.mobiletracer.engine.device.WlanProfile
import com.mobiletracer.engine.device.WlcDevice
import com.mobiletracer.engine.l3.PingSummary
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.sim.SimMode
import com.mobiletracer.engine.sim.SimulationEngine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Phase 6 JUnit 5 tests verifying SSHv2 VTY security, wire-driven DNS resolution,
 * and Wireless (Standalone AP WPA2-PSK + WLC CAPWAP Lightweight AP bridging).
 */
class SshDnsWirelessTest {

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
    fun `SSHv2 requires domain-name and RSA key enforces transport input ssh and authenticates over TCP 22`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0055_11L)
        val r1 = RouterDevice(DeviceId("R1"), "R1", gigabitPorts = 2, macGenerator = macGen)
        val adminPc = PcDevice(DeviceId("PC1"), "AdminPC", macGenerator = macGen)
        engine.topology.addDevice(r1)
        engine.topology.addDevice(adminPc)
        engine.topology.connect(adminPc.id, adminPc.nicName, r1.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_STRAIGHT_THROUGH)

        adminPc.configureIpv4("10.0.0.10", "255.255.255.0", "10.0.0.1")

        // Attempting RSA keygen before ip domain-name must fail like real Cisco IOS
        r1.cli.execute("enable")
        r1.cli.execute("conf t")
        val noDomainRes = r1.cli.execute("crypto key generate rsa modulus 2048")
        assertEquals(CliExecutionStatus.ERROR, noDomainRes.status)
        assertTrue(noDomainRes.output.contains("domain-name"))

        // Configure domain-name, RSA 2048-bit key, local user, and VTY SSH-only transport
        runCli(
            r1,
            "ip domain-name lab.local",
            "crypto key generate rsa modulus 2048",
            "username netadmin secret Cisco123!",
            "line vty 0 4",
            "login local",
            "transport input ssh",
            "exit",
            "int gi0/0", "ip address 10.0.0.1 255.255.255.0", "no shut",
            "end"
        )
        engine.runUntilIdle()

        assertTrue(r1.isSshV2Enabled)

        // 1. Valid SSHv2 credentials over real TCP 22 -> succeeds
        var sshOk = false
        var sshMsg = ""
        adminPc.connectSsh(Ipv4Address.parse("10.0.0.1"), "netadmin", "Cisco123!") { ok, msg ->
            sshOk = ok
            sshMsg = msg
        }
        engine.runUntilIdle()
        assertTrue(sshOk, "Valid SSHv2 login must succeed: $sshMsg")

        // 2. Wrong password -> rejected
        var badPwOk = true
        adminPc.connectSsh(Ipv4Address.parse("10.0.0.1"), "netadmin", "WrongPass") { ok, _ -> badPwOk = ok }
        engine.runUntilIdle()
        assertFalse(badPwOk, "Wrong SSH password must be rejected")

        // 3. Telnet on TCP 23 -> rejected by `transport input ssh`
        var telnetOk = true
        var telnetMsg = ""
        adminPc.connectTelnet(Ipv4Address.parse("10.0.0.1"), "netadmin", "Cisco123!") { ok, msg ->
            telnetOk = ok
            telnetMsg = msg
        }
        engine.runUntilIdle()
        assertFalse(telnetOk, "Telnet must be refused when VTY transport input is ssh: $telnetMsg")
    }

    @Test
    fun `DNS Server resolves A-records over real UDP port 53 packets`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0055_22L)
        val sw = SwitchDevice(DeviceId("SW1"), "SW1", fastEthernetPorts = 4, macGenerator = macGen)
        val pc = PcDevice(DeviceId("PC1"), "PC1", macGenerator = macGen)
        val dnsSrv = ServerDevice(DeviceId("DNS"), "DNS-SRV", macGenerator = macGen)
        listOf(sw, pc, dnsSrv).forEach { engine.topology.addDevice(it) }

        pc.configureIpv4("192.168.5.10", "255.255.255.0", "192.168.5.1", dns = "192.168.5.53")
        dnsSrv.configureIpv4("192.168.5.53", "255.255.255.0", "192.168.5.1")
        dnsSrv.addDnsRecord("portal.corp.local", "192.168.5.80")

        engine.topology.connect(pc.id, pc.nicName, sw.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(dnsSrv.id, dnsSrv.nicName, sw.id, InterfaceName.fastEthernet(0, 2), CableType.COPPER_STRAIGHT_THROUGH)
        engine.runUntilIdle()

        var resolvedIp: Ipv4Address? = null
        pc.nslookup("portal.corp.local") { resolvedIp = it }
        engine.runUntilIdle()
        assertEquals(Ipv4Address.parse("192.168.5.80"), resolvedIp)

        var missingIp: Ipv4Address? = Ipv4Address.parse("1.1.1.1")
        pc.nslookup("nonexistent.corp.local") { missingIp = it }
        engine.runUntilIdle()
        assertNull(missingIp)
    }

    @Test
    fun `WLC pushes WPA2-PSK WLAN over CAPWAP to Lightweight AP and bridges wireless client to wired server`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val macGen = MacAddressGenerator(oui = 0x0055_33L)
        val sw = SwitchDevice(DeviceId("SW1"), "SW1", fastEthernetPorts = 4, macGenerator = macGen)
        val wlc = WlcDevice(DeviceId("WLC1"), "WLC-3504", macGenerator = macGen)
        val lap = AccessPointDevice(DeviceId("LAP1"), "AP-Floor1", macGenerator = macGen, isLightweightMode = true)
        val srv = ServerDevice(DeviceId("SRV1"), "AppServer", macGenerator = macGen)
        val laptop = PcDevice(DeviceId("LAPTOP1"), "Laptop1", macGenerator = macGen)
        listOf(sw, wlc, lap, srv, laptop).forEach { engine.topology.addDevice(it) }

        srv.configureIpv4("10.10.0.100", "255.255.255.0", "10.10.0.1")
        laptop.configureIpv4("10.10.0.50", "255.255.255.0", "10.10.0.1")

        // Wire WLC, Lightweight AP, and Server to SW1; Laptop has NO Ethernet cable (pure Wi-Fi!)
        engine.topology.connect(wlc.id, wlc.managementPortName, sw.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(lap.id, lap.uplinkName, sw.id, InterfaceName.fastEthernet(0, 2), CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(srv.id, srv.nicName, sw.id, InterfaceName.fastEthernet(0, 3), CableType.COPPER_STRAIGHT_THROUGH)
        engine.runUntilIdle()

        // Before joining WLC, Lightweight AP must reject client association
        val (preJoinOk, _) = lap.associateClient(laptop, "CorpWiFi", "UltraSecure2026!")
        assertFalse(preJoinOk, "Lightweight AP must not accept clients before CAPWAP join")

        // Configure WLAN on WLC & join Lightweight AP over CAPWAP
        wlc.addWlan(
            WlanProfile(
                wlanId = 1,
                ssid = "CorpWiFi",
                securityMode = WirelessSecurityMode.WPA2_PSK,
                passphrase = "UltraSecure2026!"
            )
        )
        val (joined, _) = wlc.joinLightweightAp(lap)
        assertTrue(joined)
        assertTrue(lap.capwapTunnelUp)

        // Wrong WPA2 passphrase rejected
        val (badPassOk, _) = lap.associateClient(laptop, "CorpWiFi", "WrongPassphrase")
        assertFalse(badPassOk, "Wrong WPA2-PSK passphrase must be rejected")

        // Correct WPA2 passphrase associates & bridges real ICMP ping Laptop -> AP -> SW1 -> Server!
        val (assocOk, _) = lap.associateClient(laptop, "CorpWiFi", "UltraSecure2026!")
        assertTrue(assocOk)

        var wifiPing: PingSummary? = null
        laptop.startPing(Ipv4Address.parse("10.10.0.100"), count = 3, intervalMs = 100L) { wifiPing = it }
        engine.runUntilIdle()

        assertEquals(3, wifiPing?.received, "Wireless laptop must ping wired server genuinely through CAPWAP AP -> SW1")
    }
}
