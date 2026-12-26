package com.mobiletracer.engine

import com.mobiletracer.engine.device.MultilayerSwitchDevice
import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.l3.PingSummary
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.persistence.MtrLabSerializer
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.sim.SimulationEngine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class InterVlanRoutingTest {

    @Test
    fun `Router-on-a-Stick routes inter-VLAN traffic across 802_1Q subinterfaces configured via Cisco IOS CLI`() {
        val engine = SimulationEngine()
        val macs = MacAddressGenerator(oui = 0x001B_D5L, initialNic = 1L)

        val r1 = RouterDevice(DeviceId("R1"), hostname = "R1", macGenerator = macs)
        val sw1 = SwitchDevice(DeviceId("SW1"), hostname = "SW1", macGenerator = macs)
        val pc10 = PcDevice(DeviceId("PC10"), macGenerator = macs).apply {
            configureIpv4("192.168.10.10", "255.255.255.0", gateway = "192.168.10.1")
        }
        val pc20 = PcDevice(DeviceId("PC20"), macGenerator = macs).apply {
            configureIpv4("192.168.20.20", "255.255.255.0", gateway = "192.168.20.1")
        }

        listOf(r1, sw1, pc10, pc20).forEach { engine.topology.addDevice(it) }

        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 0), sw1.id, InterfaceName.gigabitEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH, 2L)
        engine.topology.connect(pc10.id, pc10.nicName, sw1.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH, 2L)
        engine.topology.connect(pc20.id, pc20.nicName, sw1.id, InterfaceName.fastEthernet(0, 2), CableType.COPPER_STRAIGHT_THROUGH, 2L)

        // Configure SW1 access ports + 802.1Q trunk to R1
        sw1.cli.execute("en"); sw1.cli.execute("conf t")
        sw1.cli.execute("vlan 10"); sw1.cli.execute("name SALES"); sw1.cli.execute("exit")
        sw1.cli.execute("vlan 20"); sw1.cli.execute("name ENG"); sw1.cli.execute("exit")
        sw1.cli.execute("int fa0/1"); sw1.cli.execute("switchport mode access"); sw1.cli.execute("switchport access vlan 10")
        sw1.cli.execute("int fa0/2"); sw1.cli.execute("switchport mode access"); sw1.cli.execute("switchport access vlan 20")
        sw1.cli.execute("int gi0/1"); sw1.cli.execute("switchport mode trunk"); sw1.cli.execute("end")

        // Configure R1 Router-on-a-Stick subinterfaces Gi0/0.10 & Gi0/0.20
        r1.cli.execute("en"); r1.cli.execute("conf t")
        r1.cli.execute("int gi0/0"); r1.cli.execute("no shut")
        r1.cli.execute("int gi0/0.10")
        r1.cli.execute("encapsulation dot1Q 10")
        r1.cli.execute("ip address 192.168.10.1 255.255.255.0")
        r1.cli.execute("int gi0/0.20")
        r1.cli.execute("encapsulation dot1Q 20")
        r1.cli.execute("ip address 192.168.20.1 255.255.255.0")
        r1.cli.execute("end")

        engine.advanceBy(1_000L)

        // Real inter-VLAN ping: PC10 (VLAN 10) -> SW1 -> R1 Gi0/0.10 -> R1 Gi0/0.20 -> SW1 -> PC20 (VLAN 20)
        var summary: PingSummary? = null
        pc10.startPing(Ipv4Address.parse("192.168.20.20"), count = 3, intervalMs = 300L) { summary = it }
        engine.advanceBy(10_000L)

        val res = requireNotNull(summary)
        assertTrue(res.isCompleteSuccess, "Router-on-a-Stick inter-VLAN ping must succeed 100%")
        assertEquals(3, res.received)
        assertEquals(127, res.probes.first().ttl, "TTL must be decremented by R1 (128 -> 127)")
    }

    @Test
    fun `Layer 3 Multilayer Switch routes between SVIs and no-switchport routed ports and survives mtr round-trip`() {
        val engine = SimulationEngine()
        val macs = MacAddressGenerator(oui = 0x001D_A1L, initialNic = 1L)

        val mls = MultilayerSwitchDevice(DeviceId("MLS1"), hostname = "MLS1", macGenerator = macs)
        val pc10 = PcDevice(DeviceId("PC10"), macGenerator = macs).apply {
            configureIpv4("10.10.10.10", "255.255.255.0", gateway = "10.10.10.1")
        }
        val pc20 = PcDevice(DeviceId("PC20"), macGenerator = macs).apply {
            configureIpv4("10.20.20.20", "255.255.255.0", gateway = "10.20.20.1")
        }
        val serverRouted = PcDevice(DeviceId("SRV1"), macGenerator = macs).apply {
            configureIpv4("172.16.1.10", "255.255.255.0", gateway = "172.16.1.1")
        }

        listOf(mls, pc10, pc20, serverRouted).forEach { engine.topology.addDevice(it) }

        engine.topology.connect(pc10.id, pc10.nicName, mls.id, InterfaceName.fastEthernet(0, 1))
        engine.topology.connect(pc20.id, pc20.nicName, mls.id, InterfaceName.fastEthernet(0, 2))
        engine.topology.connect(serverRouted.id, serverRouted.nicName, mls.id, InterfaceName.gigabitEthernet(0, 1))

        // Configure VLANs, access ports, SVIs, and a `no switchport` routed port (without `ip routing` first!)
        mls.cli.execute("en"); mls.cli.execute("conf t")
        mls.cli.execute("vlan 10"); mls.cli.execute("name DATA"); mls.cli.execute("exit")
        mls.cli.execute("vlan 20"); mls.cli.execute("name VOICE"); mls.cli.execute("exit")
        mls.cli.execute("int fa0/1"); mls.cli.execute("switchport mode access"); mls.cli.execute("switchport access vlan 10")
        mls.cli.execute("int fa0/2"); mls.cli.execute("switchport mode access"); mls.cli.execute("switchport access vlan 20")
        mls.cli.execute("int vlan 10"); mls.cli.execute("ip address 10.10.10.1 255.255.255.0"); mls.cli.execute("no shut")
        mls.cli.execute("int vlan 20"); mls.cli.execute("ip address 10.20.20.1 255.255.255.0"); mls.cli.execute("no shut")
        mls.cli.execute("int gi0/1"); mls.cli.execute("no switchport"); mls.cli.execute("ip address 172.16.1.1 255.255.255.0")
        mls.cli.execute("end")

        engine.advanceBy(1_000L)

        assertTrue(mls.getInterface("Vlan10")!!.isUpUp, "SVI Vlan10 must be up/up with active Fa0/1 in VLAN 10")
        assertTrue(mls.getInterface("Vlan20")!!.isUpUp, "SVI Vlan20 must be up/up with active Fa0/2 in VLAN 20")
        assertFalse(mls.getInterface("Gi0/1")!!.isSwitchport)

        // Before `ip routing`, inter-VLAN ping MUST fail!
        var beforeRouting: PingSummary? = null
        pc10.startPing(Ipv4Address.parse("10.20.20.20"), count = 2, timeoutMs = 400L, intervalMs = 500L) { beforeRouting = it }
        engine.advanceBy(5_000L)
        assertEquals(0, requireNotNull(beforeRouting).received)

        // Enable `ip routing` -> SVI-to-SVI AND SVI-to-RoutedPort pings succeed!
        mls.cli.execute("conf t"); mls.cli.execute("ip routing"); mls.cli.execute("end")

        var sviToSvi: PingSummary? = null
        pc10.startPing(Ipv4Address.parse("10.20.20.20"), count = 3, intervalMs = 200L) { sviToSvi = it }
        engine.advanceBy(5_000L)
        assertTrue(requireNotNull(sviToSvi).isCompleteSuccess)
        assertEquals(127, sviToSvi!!.probes.first().ttl)

        var sviToRouted: PingSummary? = null
        pc10.startPing(Ipv4Address.parse("172.16.1.10"), count = 3, intervalMs = 200L) { sviToRouted = it }
        engine.advanceBy(5_000L)
        assertTrue(requireNotNull(sviToRouted).isCompleteSuccess)
        assertEquals(127, sviToRouted!!.probes.first().ttl)

        // Save to gzipped .mtr archive and restore into a fresh engine -> inter-VLAN routing still works!
        val bytes = MtrLabSerializer.encodeToMtrBytes(MtrLabSerializer.captureFromEngine(engine, "L3 Switch Lab"))
        val restoredEngine = MtrLabSerializer.restoreIntoEngine(MtrLabSerializer.decodeFromMtrBytes(bytes))
        restoredEngine.advanceBy(1_000L)

        val restoredPc10 = restoredEngine.topology.getDevice(DeviceId("PC10")) as PcDevice
        var restoredPing: PingSummary? = null
        restoredPc10.startPing(Ipv4Address.parse("172.16.1.10"), count = 2, intervalMs = 200L) { restoredPing = it }
        restoredEngine.advanceBy(5_000L)
        assertTrue(requireNotNull(restoredPing).isCompleteSuccess)
    }
}
