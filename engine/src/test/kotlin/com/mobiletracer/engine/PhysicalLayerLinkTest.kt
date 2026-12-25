package com.mobiletracer.engine

import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.MacAddress
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.model.VlanId
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.physical.DuplexMode
import com.mobiletracer.engine.physical.LinkSpeed
import com.mobiletracer.engine.sim.SimulationEngine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PhysicalLayerLinkTest {

    @Test
    fun `Admin shutdown transitions local port to administratively down and peer to down`() {
        val engine = SimulationEngine()
        val macs = MacAddressGenerator()
        val sw = SwitchDevice(DeviceId("SW1"), macGenerator = macs)
        val pc = PcDevice(DeviceId("PC1"), macGenerator = macs)
        engine.topology.addDevice(sw)
        engine.topology.addDevice(pc)

        val fa01 = InterfaceName.fastEthernet(0, 1)
        val link = engine.topology.connect(pc.id, pc.nicName, sw.id, fa01, CableType.COPPER_STRAIGHT_THROUGH)

        assertTrue(link.isUp)
        assertEquals("up/up", sw.getInterface(fa01)!!.ciscoStatusString)
        assertEquals("up/up", pc.nic.ciscoStatusString)

        sw.shutdownInterface(fa01)
        assertFalse(link.isUp)
        assertEquals("administratively down/down", sw.getInterface(fa01)!!.ciscoStatusString)
        assertEquals("down/down", pc.nic.ciscoStatusString)

        sw.noShutdownInterface(fa01)
        assertTrue(link.isUp)
        assertEquals("up/up", sw.getInterface(fa01)!!.ciscoStatusString)
        assertEquals("up/up", pc.nic.ciscoStatusString)
    }

    @Test
    fun `Copper pinout enforces straight-through vs crossover when Auto-MDIX is disabled`() {
        val engine = SimulationEngine()
        val macs = MacAddressGenerator()
        val sw1 = SwitchDevice(DeviceId("SW1"), macGenerator = macs)
        val sw2 = SwitchDevice(DeviceId("SW2"), macGenerator = macs)
        engine.topology.addDevice(sw1)
        engine.topology.addDevice(sw2)

        val fa01 = InterfaceName.fastEthernet(0, 1)
        sw1.setInterfaceAutoMdix(fa01, enabled = false)
        sw2.setInterfaceAutoMdix(fa01, enabled = false)

        // Two MDIX switches connected with a straight-through cable and Auto-MDIX disabled -> link DOWN
        val straightLink = engine.topology.connect(
            sw1.id, fa01, sw2.id, fa01, CableType.COPPER_STRAIGHT_THROUGH
        )
        assertFalse(straightLink.isUp)

        // Enabling Auto-MDIX on either side immediately brings the physical link UP
        sw1.setInterfaceAutoMdix(fa01, enabled = true)
        assertTrue(straightLink.isUp)

        // With Auto-MDIX disabled on both sides, a crossover cable between two switches works
        engine.topology.disconnect(straightLink.id)
        sw1.setInterfaceAutoMdix(fa01, enabled = false)
        sw2.setInterfaceAutoMdix(fa01, enabled = false)
        val crossoverLink = engine.topology.connect(
            sw1.id, fa01, sw2.id, fa01, CableType.COPPER_CROSSOVER
        )
        assertTrue(crossoverLink.isUp)
    }

    @Test
    fun `Fixed speed mismatch brings link down and parallel detection negotiates half duplex on 100Mbps`() {
        val engine = SimulationEngine()
        val macs = MacAddressGenerator()
        val sw = SwitchDevice(DeviceId("SW1"), macGenerator = macs)
        val pc = PcDevice(DeviceId("PC1"), macGenerator = macs)
        engine.topology.addDevice(sw)
        engine.topology.addDevice(pc)

        val gi01 = InterfaceName.gigabitEthernet(0, 1)
        val link = engine.topology.connect(pc.id, pc.nicName, sw.id, gi01, CableType.COPPER_STRAIGHT_THROUGH)
        assertTrue(link.isUp)
        assertEquals(LinkSpeed.MBPS_100, link.negotiatedSpeed)

        // Force switch Gi0/1 to 1000Mbps while PC FastEthernet0 maxes out at 100Mbps -> link DOWN
        sw.setInterfaceSpeed(gi01, LinkSpeed.MBPS_1000)
        assertFalse(link.isUp)

        // Force switch to 100Mbps + Full Duplex while PC stays Auto -> link UP with Half/Full duplex mismatch
        sw.setInterfaceSpeed(gi01, LinkSpeed.MBPS_100)
        sw.setInterfaceDuplex(gi01, DuplexMode.FULL)
        assertTrue(link.isUp)
        assertEquals(DuplexMode.FULL, sw.getInterface(gi01)!!.operationalDuplex)
        assertEquals(DuplexMode.HALF, pc.nic.operationalDuplex)
    }

    @Test
    fun `Powering off a switch drops links and clears dynamic MAC entries while preserving static ones`() {
        val engine = SimulationEngine()
        val macs = MacAddressGenerator()
        val sw = SwitchDevice(DeviceId("SW1"), macGenerator = macs)
        val pc = PcDevice(DeviceId("PC1"), macGenerator = macs)
        engine.topology.addDevice(sw)
        engine.topology.addDevice(pc)

        val fa01 = InterfaceName.fastEthernet(0, 1)
        val link = engine.topology.connect(pc.id, pc.nicName, sw.id, fa01)
        val dynMac = MacAddress.parse("000c.29aa.0001")
        val staticMac = MacAddress.parse("000c.29bb.0002")

        sw.macTable.learn(VlanId.DEFAULT, dynMac, fa01, nowMs = 0L)
        sw.macTable.addStatic(VlanId.DEFAULT, staticMac, fa01, nowMs = 0L)

        sw.powerOff()
        assertFalse(link.isUp)
        assertNull(sw.macTable.lookup(VlanId.DEFAULT, dynMac))
        assertEquals(fa01, sw.macTable.lookup(VlanId.DEFAULT, staticMac)?.port)

        sw.powerOn()
        assertTrue(link.isUp)
    }
}
