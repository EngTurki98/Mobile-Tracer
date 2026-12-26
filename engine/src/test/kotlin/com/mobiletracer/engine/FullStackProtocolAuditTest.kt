package com.mobiletracer.engine

import com.mobiletracer.engine.cli.PcCommandPrompt
import com.mobiletracer.engine.device.AccessPointDevice
import com.mobiletracer.engine.device.MultilayerSwitchDevice
import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.ServerDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.device.WlanProfile
import com.mobiletracer.engine.device.WlcDevice
import com.mobiletracer.engine.l3.RouteProtocol
import com.mobiletracer.engine.labs.BuiltInLabCatalog
import com.mobiletracer.engine.labs.LabGradingEngine
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.Ipv4InterfaceAddress
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.model.SubnetMask
import com.mobiletracer.engine.packet.OsiLayer
import com.mobiletracer.engine.persistence.MtrLabSerializer
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.sim.SimMode
import com.mobiletracer.engine.sim.SimulationEngine
import com.mobiletracer.engine.sim.SimulationModeController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Exhaustive CCIE-grade L1–L7 protocol, CLI, persistence, Simulation Mode,
 * and concurrent Realtime Auto-Grader verification suite.
 */
class FullStackProtocolAuditTest {

    @Test
    fun `show vlan brief excludes trunk ports, routed ports, and SVIs while listing access ports accurately`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val mls = MultilayerSwitchDevice(DeviceId("MLS1"), "MLS1", fastEthernetPorts = 4, gigabitEthernetPorts = 2)
        val sw2 = SwitchDevice(DeviceId("SW2"), "SW2", fastEthernetPorts = 4, gigabitEthernetPorts = 2)
        engine.topology.addDevice(mls)
        engine.topology.addDevice(sw2)
        engine.topology.connect(mls.id, InterfaceName.gigabitEthernet(0, 1), sw2.id, InterfaceName.gigabitEthernet(0, 1), CableType.COPPER_CROSSOVER)

        mls.cli.execute("enable")
        mls.cli.execute("configure terminal")
        mls.cli.execute("vlan 10")
        mls.cli.execute("name ENG")
        mls.cli.execute("exit")
        mls.cli.execute("interface Fa0/1")
        mls.cli.execute("switchport mode access")
        mls.cli.execute("switchport access vlan 10")
        mls.cli.execute("interface Gi0/1")
        mls.cli.execute("switchport mode trunk")
        mls.cli.execute("interface Gi0/2")
        mls.cli.execute("no switchport")
        mls.cli.execute("ip address 10.0.0.1 255.255.255.252")
        mls.cli.execute("interface Vlan10")
        mls.cli.execute("ip address 192.168.10.1 255.255.255.0")
        mls.cli.execute("no shutdown")
        mls.cli.execute("end")

        val vlanBrief = mls.cli.execute("show vlan brief").output
        assertTrue(vlanBrief.contains("10   ENG"), vlanBrief)
        assertTrue(vlanBrief.contains("Fa0/1"), vlanBrief)
        // Trunk Gi0/1, routed port Gi0/2, and SVI Vlan10 MUST NOT appear in `show vlan brief`!
        assertFalse(vlanBrief.contains("Gi0/1"), "Trunk port should not appear in show vlan brief:\n$vlanBrief")
        assertFalse(vlanBrief.contains("Gi0/2"), "Routed port should not appear in show vlan brief:\n$vlanBrief")
        assertFalse(vlanBrief.contains("Vlan10"), "SVI should not appear in show vlan brief:\n$vlanBrief")
    }

    @Test
    fun `Layer 3 IPv6 data-plane routes ICMPv6 across three routers and drops transit traffic when ipv6 unicast-routing is off`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val mac = MacAddressGenerator(oui = 0x00AA_11L)
        val r1 = RouterDevice(DeviceId("R1"), "R1", macGenerator = mac)
        val r2 = RouterDevice(DeviceId("R2"), "R2", macGenerator = mac)
        val r3 = RouterDevice(DeviceId("R3"), "R3", macGenerator = mac)
        listOf(r1, r2, r3).forEach { engine.topology.addDevice(it) }
        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 0), r2.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(r2.id, InterfaceName.gigabitEthernet(0, 1), r3.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)

        fun cfg(r: RouterDevice, vararg cmds: String) = cmds.forEach { r.cli.execute(it) }
        cfg(r1, "en", "conf t", "ipv6 unicast-routing",
            "int g0/0", "ipv6 address 2001:db8:12::1/64", "no shut",
            "exit", "ipv6 route 2001:db8:23::/64 2001:db8:12::2", "end")
        cfg(r2, "en", "conf t",
            "int g0/0", "ipv6 address 2001:db8:12::2/64", "no shut",
            "int g0/1", "ipv6 address 2001:db8:23::1/64", "no shut", "end")
        cfg(r3, "en", "conf t", "ipv6 unicast-routing",
            "int g0/0", "ipv6 address 2001:db8:23::2/64", "no shut",
            "exit", "ipv6 route 2001:db8:12::/64 2001:db8:23::1", "end")

        // Before `ipv6 unicast-routing` on transit R2, IPv6 ping MUST fail!
        val beforeOut = r1.cli.execute("ping ipv6 2001:db8:23::2").output
        assertTrue(beforeOut.contains("0 percent (0/5)"), "Expected 0% before ipv6 unicast-routing on R2:\n$beforeOut")

        // Enable `ipv6 unicast-routing` on R2 -> genuine multi-hop ICMPv6 Echo succeeds 100%!
        cfg(r2, "conf t", "ipv6 unicast-routing", "end")
        val afterOut = r1.cli.execute("ping ipv6 2001:db8:23::2").output
        assertTrue(afterOut.contains("100 percent (5/5)"), "Expected 100% IPv6 ping after enabling routing:\n$afterOut")
    }

    @Test
    fun `MultilayerSwitch Catalyst 3650 supports static default ip route, show ip route, and routes to remote subnet behind Router`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val mac = MacAddressGenerator(oui = 0x00BB_22L)
        val mls = MultilayerSwitchDevice(DeviceId("MLS1"), "MLS1", fastEthernetPorts = 4, gigabitEthernetPorts = 2, macGenerator = mac)
        val r1 = RouterDevice(DeviceId("R1"), "R1", macGenerator = mac)
        val pc1 = PcDevice(DeviceId("PC1"), "PC1", macGenerator = mac).apply {
            configureIpv4("192.168.10.10", "255.255.255.0", gateway = "192.168.10.1")
        }
        val pc2 = PcDevice(DeviceId("PC2"), "PC2", macGenerator = mac).apply {
            configureIpv4("172.16.99.10", "255.255.255.0", gateway = "172.16.99.1")
        }
        listOf(mls, r1, pc1, pc2).forEach { engine.topology.addDevice(it) }
        engine.topology.connect(pc1.id, pc1.nicName, mls.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH)
        engine.topology.connect(mls.id, InterfaceName.gigabitEthernet(0, 1), r1.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 1), pc2.id, pc2.nicName, CableType.COPPER_STRAIGHT_THROUGH)

        LabGradingEngine.runCliScript(engine, "MLS1",
            "en", "conf t", "ip routing",
            "vlan 10", "exit",
            "int fa0/1", "switchport mode access", "switchport access vlan 10", "spanning-tree portfast",
            "int vlan 10", "ip address 192.168.10.1 255.255.255.0", "no shut",
            "int gi0/1", "no switchport", "ip address 10.0.0.2 255.255.255.252", "no shut",
            "exit", "ip route 0.0.0.0 0.0.0.0 10.0.0.1", "end"
        )
        LabGradingEngine.runCliScript(engine, "R1",
            "en", "conf t",
            "int g0/0", "ip address 10.0.0.1 255.255.255.252", "no shut",
            "int g0/1", "ip address 172.16.99.1 255.255.255.0", "no shut",
            "exit", "ip route 192.168.10.0 255.255.255.0 10.0.0.2", "end"
        )
        engine.advanceBy(3_000L)

        val ribOut = mls.cli.execute("show ip route").output
        assertTrue(ribOut.contains("S*") && ribOut.contains("10.0.0.1"), "Expected default static route in MLS1 RIB:\n$ribOut")

        val pingRes = LabGradingEngine.checkPcPing(engine, "PC1", "172.16.99.10")
        assertTrue(pingRes.passed, pingRes.detail)

        // Verify .mtr persistence preserves MLS static route
        val doc = MtrLabSerializer.captureFromEngine(engine, "MLS Static Test")
        val restored = MtrLabSerializer.restoreIntoEngine(MtrLabSerializer.decodeFromMtrBytes(MtrLabSerializer.encodeToMtrBytes(doc)))
        restored.advanceBy(3_000L)
        val restoredPing = LabGradingEngine.checkPcPing(restored, "PC1", "172.16.99.10")
        assertTrue(restoredPing.passed, "Restored MLS static route failed: ${restoredPing.detail}")
    }

    @Test
    fun `Cisco Router IOS traceroute traces real incrementing-TTL hops and ping reports U for unroutable targets`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val mac = MacAddressGenerator(oui = 0x00CC_33L)
        val r1 = RouterDevice(DeviceId("R1"), "R1", macGenerator = mac)
        val r2 = RouterDevice(DeviceId("R2"), "R2", macGenerator = mac)
        val r3 = RouterDevice(DeviceId("R3"), "R3", macGenerator = mac)
        listOf(r1, r2, r3).forEach { engine.topology.addDevice(it) }
        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 0), r2.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        engine.topology.connect(r2.id, InterfaceName.gigabitEthernet(0, 1), r3.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)

        LabGradingEngine.runCliScript(engine, "R1",
            "en", "conf t", "int g0/0", "ip address 10.12.0.1 255.255.255.252", "no shut",
            "exit", "ip route 10.23.0.0 255.255.255.252 10.12.0.2", "end")
        LabGradingEngine.runCliScript(engine, "R2",
            "en", "conf t", "int g0/0", "ip address 10.12.0.2 255.255.255.252", "no shut",
            "int g0/1", "ip address 10.23.0.1 255.255.255.252", "no shut", "end")
        LabGradingEngine.runCliScript(engine, "R3",
            "en", "conf t", "int g0/0", "ip address 10.23.0.2 255.255.255.252", "no shut",
            "exit", "ip route 10.12.0.0 255.255.255.252 10.23.0.1", "end")

        val traceOut = r1.cli.execute("traceroute 10.23.0.2").output
        assertTrue(traceOut.contains("10.12.0.2"), "Expected hop 1 = R2 (10.12.0.2):\n$traceOut")
        assertTrue(traceOut.contains("10.23.0.2"), "Expected hop 2 = R3 (10.23.0.2):\n$traceOut")

        val unreachOut = r1.cli.execute("ping 198.51.100.99").output
        assertTrue(unreachOut.contains("UUUUU"), "Expected immediate UUUUU for unroutable IP:\n$unreachOut")
    }

    @Test
    fun `Complete Phase 6 and 7 running-config, Server services, Wireless AP-WLC, and RSA key survive GZIP mtr round-trip`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val mac = MacAddressGenerator(oui = 0x00DD_44L)
        val r1 = RouterDevice(DeviceId("R1"), "R1", macGenerator = mac)
        val srv = ServerDevice(DeviceId("SRV1"), "SRV1", macGenerator = mac).apply {
            configureIpv4("10.10.10.10", "255.255.255.0", gateway = "10.10.10.1", dns = "10.10.10.10")
            addDnsRecord("portal.corp.local", "10.10.10.10")
            addAaaUser("netops", "CciePass1!")
            tacacsKey = "TacKey99"
        }
        val ap = AccessPointDevice(DeviceId("AP1"), "AP1", macGenerator = mac, isLightweightMode = false).apply {
            configureStandaloneWlan(WlanProfile(1, "CORP-WIFI", passphrase = "SuperSecretPassword"))
        }
        val wlc = WlcDevice(
            DeviceId("WLC1"), "WLC1", macGenerator = mac,
            initialManagementIp = Ipv4InterfaceAddress(Ipv4Address.parse("10.10.10.20"), SubnetMask.fromPrefixLength(24))
        ).apply {
            addWlan(WlanProfile(1, "ENT-WIFI", passphrase = "EntPassword123"))
        }
        listOf(r1, srv, ap, wlc).forEach { engine.topology.addDevice(it) }

        LabGradingEngine.runCliScript(engine, "R1",
            "en", "conf t",
            "hostname EDGE-R1",
            "ip domain-name corp.local",
            "crypto key generate rsa modulus 2048",
            "ip vrf CUST_X", "exit",
            "int g0/0", "ip vrf forwarding CUST_X", "ip address 192.168.50.1 255.255.255.0", "no shut", "exit",
            "ipv6 unicast-routing",
            "ipv6 route 2001:db8:cafe::/48 GigabitEthernet0/1",
            "ip prefix-list PL_IN seq 10 permit 10.0.0.0/8 le 24",
            "route-map RM_BGP permit 10", "match ip address prefix-list PL_IN", "set local-preference 250", "exit",
            "class-map match-all CM_ICMP", "match protocol icmp", "exit",
            "policy-map PM_QOS", "class CM_ICMP", "set ip dscp ef", "exit", "exit",
            "crypto isakmp policy 10", "encryption aes", "hash sha", "authentication pre-share", "group 14", "exit",
            "crypto isakmp key VPNKEY1 address 203.0.113.2",
            "crypto ipsec transform-set TS1 esp-aes esp-sha-hmac",
            "router bgp 65001", "neighbor IBGP peer-group", "neighbor IBGP remote-as 65001", "neighbor 10.0.0.2 peer-group IBGP", "neighbor 10.0.0.2 route-map RM_BGP in", "exit",
            "end", "write memory"
        )

        val bytes = MtrLabSerializer.encodeToMtrBytes(MtrLabSerializer.captureFromEngine(engine, "Full CCNP Roundtrip"))
        val restored = MtrLabSerializer.restoreIntoEngine(MtrLabSerializer.decodeFromMtrBytes(bytes))

        val r1Restored = restored.topology.getDevice(DeviceId("R1")) as RouterDevice
        assertEquals("EDGE-R1", r1Restored.hostname)
        assertTrue(r1Restored.isSshV2Enabled, "SSHv2 RSA key must persist across .mtr round-trip")
        assertEquals("CUST_X", r1Restored.getInterface(InterfaceName.gigabitEthernet(0, 0))?.vrfName)
        assertEquals("192.168.50.1", r1Restored.getInterface(InterfaceName.gigabitEthernet(0, 0))?.ipAddress?.address?.toDottedDecimal())
        assertTrue(r1Restored.policyEngine.prefixLists.containsKey("PL_IN"))
        assertEquals(250, r1Restored.policyEngine.routeMaps["RM_BGP"]?.clauses?.get(10)?.setLocalPreference)
        assertEquals(46, r1Restored.qosEngine.policyMaps["PM_QOS"]?.classes?.get("CM_ICMP")?.setDscp)
        assertEquals("VPNKEY1", r1Restored.tunnelIpsecEngine.isakmpKeys[Ipv4Address.parse("203.0.113.2")])
        assertEquals("RM_BGP", r1Restored.bgpEngine.neighbors[Ipv4Address.parse("10.0.0.2")]?.routeMapIn)

        val srvRestored = restored.topology.getDevice(DeviceId("SRV1")) as ServerDevice
        assertEquals(Ipv4Address.parse("10.10.10.10"), srvRestored.dnsRecords["portal.corp.local"])
        assertEquals("CciePass1!", srvRestored.aaaUsers["netops"])
        assertEquals("TacKey99", srvRestored.tacacsKey)

        val apRestored = restored.topology.getDevice(DeviceId("AP1")) as AccessPointDevice
        assertEquals("CORP-WIFI", apRestored.wlanProfiles["CORP-WIFI"]?.ssid)

        val wlcRestored = restored.topology.getDevice(DeviceId("WLC1")) as WlcDevice
        assertEquals("ENT-WIFI", wlcRestored.wlans[1]?.ssid)
        assertEquals("10.10.10.20", wlcRestored.managementPort.ipAddress?.address?.toDottedDecimal())
    }

    @Test
    fun `SimulationModeController supports all L1-L7 protocols including PAgP, DHCP, DNS, EIGRP, HSRP, GRE, ESP and builds 7-layer OSI stack`() {
        val defaults = SimulationModeController.DEFAULT_PROTOCOLS
        val mustContain = listOf("ICMP", "ICMPV6", "ARP", "STP", "DTP", "VTP", "LACP", "PAGP", "CDP", "LLDP", "OSPF", "EIGRP", "BGP", "DHCP", "DNS", "HSRP", "VRRP", "SSH", "TELNET", "GRE", "ESP", "TACACS+", "RADIUS")
        for (proto in mustContain) {
            assertTrue(proto in defaults, "Missing protocol '$proto' from SimulationModeController.DEFAULT_PROTOCOLS")
        }

        // Verify genuine L1-L7 stack capture for DHCP DORA packet
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val simCtrl = SimulationModeController(engine)
        val r1 = RouterDevice(DeviceId("R1"), "R1")
        val pc1 = PcDevice(DeviceId("PC1"), "PC1")
        engine.topology.addDevice(r1)
        engine.topology.addDevice(pc1)
        engine.topology.connect(pc1.id, pc1.nicName, r1.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER)
        LabGradingEngine.runCliScript(engine, "R1",
            "en", "conf t", "int g0/0", "ip address 192.168.1.1 255.255.255.0", "no shut", "exit",
            "ip dhcp pool LAN", "network 192.168.1.0 255.255.255.0", "default-router 192.168.1.1", "end")

        pc1.requestDhcpLease()
        var hop = simCtrl.stepForward()
        while (hop != null && hop.protocolTag != "DHCP") {
            hop = simCtrl.stepForward()
        }
        assertNotNull(hop, "Expected DHCP DISCOVER hop in Simulation Mode")
        assertEquals("DHCP", hop!!.protocolTag)
        val osi = SimulationModeController.buildFullOsiStack(hop)
        assertEquals(7, osi.size)
        assertTrue(osi.first { it.layer == OsiLayer.LAYER_1_PHYSICAL }.active)
        assertTrue(osi.first { it.layer == OsiLayer.LAYER_2_DATA_LINK }.active)
        assertTrue(osi.first { it.layer == OsiLayer.LAYER_3_NETWORK }.active)
        assertTrue(osi.first { it.layer == OsiLayer.LAYER_4_TRANSPORT }.active)
        assertTrue(osi.first { it.layer == OsiLayer.LAYER_7_APPLICATION }.active)
    }

    @Test
    fun `PC Desktop prompt supports ipconfig release and DNS-resolved hostname ping over real UDP 53 + ICMP`() {
        val engine = SimulationEngine(initialMode = SimMode.SIMULATION)
        val pc = PcDevice(DeviceId("PC1"), "PC1").apply {
            configureIpv4("10.0.0.10", "255.255.255.0", gateway = "10.0.0.1", dns = "10.0.0.53")
        }
        val srv = ServerDevice(DeviceId("SRV1"), "SRV1").apply {
            configureIpv4("10.0.0.53", "255.255.255.0", gateway = "10.0.0.1")
            addDnsRecord("web.lab.local", "10.0.0.53")
        }
        engine.topology.addDevice(pc)
        engine.topology.addDevice(srv)
        engine.topology.connect(pc.id, pc.nicName, srv.id, srv.nicName, CableType.COPPER_CROSSOVER)

        val prompt = PcCommandPrompt(pc)
        val lines = mutableListOf<String>()
        var done = false
        val res = prompt.execute("ping -n 2 web.lab.local", onAsyncLine = { lines.add(it) }, onAsyncComplete = { done = true })
        assertTrue(res.isAsyncRunning)
        LabGradingEngine.drainUntilDone(engine, maxSteps = 300) { done }
        assertTrue(done, "DNS-resolved ping should complete")
        assertTrue(lines.any { it.contains("10.0.0.53") && it.contains("Reply from") }, "Expected reply from resolved IP:\n${lines.joinToString("\n")}")

        val rel = prompt.execute("ipconfig /release")
        assertTrue(rel.immediateOutput.contains("released", ignoreCase = true))
        assertNull(pc.ipv4Address)
    }

    @Test
    fun `Realtime loop running concurrently with Auto-Grader and CLI commands produces zero concurrency errors`() = runBlocking {
        val lab = BuiltInLabCatalog.findById("ccna-09")!!
        val engine = lab.buildInitialTopology()
        lab.referenceSolution(engine)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            engine.startRealtimeLoop(scope = scope, tickIntervalMs = 10L)
            val jobs = (1..4).map { idx ->
                launch(Dispatchers.Default) {
                    repeat(3) {
                        val report = LabGradingEngine.grade(lab, engine)
                        assertEquals(100, report.percentComplete, "Concurrent grade #$idx expected 100%: ${report.objectives}")
                        engine.withEngineLock {
                            val r1 = engine.topology.getDevice(DeviceId("R1")) as RouterDevice
                            val rib = r1.cli.execute("show ip route").output
                            assertTrue(rib.contains("O"), "Expected OSPF routes in RIB during realtime concurrency")
                        }
                        delay(15L)
                    }
                }
            }
            jobs.forEach { it.join() }
        } finally {
            engine.stopRealtimeLoop()
            scope.cancel()
        }
    }
}
