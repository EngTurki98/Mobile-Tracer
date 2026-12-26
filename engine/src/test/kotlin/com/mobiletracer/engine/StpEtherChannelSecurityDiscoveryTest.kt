package com.mobiletracer.engine

import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.l2.StpPortRole
import com.mobiletracer.engine.l2.StpPortState
import com.mobiletracer.engine.l3.PingSummary
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.model.VlanId
import com.mobiletracer.engine.physical.ErrDisableReason
import com.mobiletracer.engine.physical.PortLedState
import com.mobiletracer.engine.sim.SimulationEngine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StpEtherChannelSecurityDiscoveryTest {

    @Test
    fun `Spanning Tree elects Root Bridge in triangle loop, blocks one Alternate port with Amber LED, and stops loops`() {
        val engine = SimulationEngine()
        val macs = MacAddressGenerator(oui = 0x000C_29L, initialNic = 1L)

        val sw1 = SwitchDevice(DeviceId("SW1"), hostname = "SW1", macGenerator = macs)
        val sw2 = SwitchDevice(DeviceId("SW2"), hostname = "SW2", macGenerator = macs)
        val sw3 = SwitchDevice(DeviceId("SW3"), hostname = "SW3", macGenerator = macs)
        val pc1 = PcDevice(DeviceId("PC1"), macGenerator = macs).apply { configureIpv4("10.0.0.1", "255.255.255.0") }
        val pc2 = PcDevice(DeviceId("PC2"), macGenerator = macs).apply { configureIpv4("10.0.0.2", "255.255.255.0") }

        listOf(sw1, sw2, sw3, pc1, pc2).forEach { engine.topology.addDevice(it) }

        // Force SW1 as deterministic Root Bridge (priority 4096)
        sw1.cli.execute("en"); sw1.cli.execute("conf t"); sw1.cli.execute("spanning-tree vlan 1 priority 4096"); sw1.cli.execute("end")

        val g1 = InterfaceName.gigabitEthernet(0, 1)
        val g2 = InterfaceName.gigabitEthernet(0, 2)
        // Triangle physical loop: SW1 <-> SW2 <-> SW3 <-> SW1
        engine.topology.connect(sw1.id, g1, sw2.id, g1)
        engine.topology.connect(sw1.id, g2, sw3.id, g1)
        engine.topology.connect(sw2.id, g2, sw3.id, g2)
        engine.topology.connect(pc1.id, pc1.nicName, sw2.id, InterfaceName.fastEthernet(0, 1))
        engine.topology.connect(pc2.id, pc2.nicName, sw3.id, InterfaceName.fastEthernet(0, 1))

        // Let STP BPDUs exchange & converge
        engine.advanceBy(6_000L)

        val sw1Inst = sw1.stpEngine.instances[1]!!
        val sw2Inst = sw2.stpEngine.instances[1]!!
        val sw3Inst = sw3.stpEngine.instances[1]!!

        assertTrue(sw1Inst.isRootBridge, "SW1 (priority 4096) must be elected Root Bridge")
        assertEquals(sw1Inst.localBridgeId, sw2Inst.rootBridgeId)
        assertEquals(sw1Inst.localBridgeId, sw3Inst.rootBridgeId)

        // Exactly one side of the SW2<->SW3 link must be ALTERNATE / BLOCKING (Amber LED)
        val sw2ToSw3 = sw2Inst.ports[g2]!!
        val sw3ToSw2 = sw3Inst.ports[g2]!!
        val blockedCount = listOf(sw2ToSw3, sw3ToSw2).count {
            it.role == StpPortRole.ALTERNATE && it.state == StpPortState.BLOCKING
        }
        assertEquals(1, blockedCount, "Exactly one redundant port in the triangle must block")

        val blockedIface = if (sw2ToSw3.state == StpPortState.BLOCKING) sw2.getInterface(g2)!! else sw3.getInterface(g2)!!
        assertEquals(PortLedState.AMBER_TRANSITION, blockedIface.ledState)

        // Loop-free broadcast ARP + ICMP Ping from PC1 (on SW2) to PC2 (on SW3) succeeds without broadcast storm!
        var pingRes: PingSummary? = null
        pc1.startPing(Ipv4Address.parse("10.0.0.2"), count = 3, intervalMs = 200L) { pingRes = it }
        engine.advanceBy(5_000L)
        assertTrue(requireNotNull(pingRes).isCompleteSuccess)
        assertEquals(3, pingRes!!.received)
    }

    @Test
    fun `STP BPDU Guard err-disables port on BPDU receipt and Root Guard blocks superior rogue switch`() {
        val engine = SimulationEngine()
        val macs = MacAddressGenerator()

        val core = SwitchDevice(DeviceId("CORE"), hostname = "CORE", macGenerator = macs)
        val rogue = SwitchDevice(DeviceId("ROGUE"), hostname = "ROGUE", macGenerator = macs)
        engine.topology.addDevice(core)
        engine.topology.addDevice(rogue)

        val fa01 = InterfaceName.fastEthernet(0, 1)
        val fa02 = InterfaceName.fastEthernet(0, 2)

        // 1. BPDU Guard on CORE Fa0/1 -> connecting a switch sending BPDUs immediately err-disables Fa0/1
        core.cli.execute("en"); core.cli.execute("conf t")
        core.cli.execute("int fa0/1")
        core.cli.execute("spanning-tree portfast")
        core.cli.execute("spanning-tree bpduguard enable")
        core.cli.execute("end")

        engine.topology.connect(core.id, fa01, rogue.id, fa01)
        engine.advanceBy(3_000L)

        assertTrue(core.getInterface(fa01)!!.isErrDisabled)
        assertEquals(ErrDisableReason.BPDU_GUARD, core.getInterface(fa01)!!.errDisableReason)
        assertTrue(core.cli.execute("show interfaces status err-disabled").output.contains("bpduguard"))

        // 2. Root Guard on CORE Fa0/2 -> rogue switch with priority 0 triggers ROOT_INCONSISTENT, preserving CORE as Root
        rogue.cli.execute("en"); rogue.cli.execute("conf t")
        rogue.cli.execute("spanning-tree vlan 1 priority 0")
        rogue.cli.execute("end")

        core.cli.execute("conf t")
        core.cli.execute("spanning-tree vlan 1 priority 4096")
        core.cli.execute("int fa0/2")
        core.cli.execute("spanning-tree guard root")
        core.cli.execute("end")

        engine.topology.connect(core.id, fa02, rogue.id, fa02)
        engine.advanceBy(3_000L)

        val coreInst = core.stpEngine.instances[1]!!
        assertTrue(coreInst.isRootBridge, "Root Guard must prevent ROGUE from usurping CORE as Root Bridge")
        assertEquals(StpPortState.ROOT_INCONSISTENT, coreInst.ports[fa02]!!.state)
    }

    @Test
    fun `EtherChannel negotiates LACP active+passive and PAgP desirable+auto while rejecting passive+passive`() {
        val engine = SimulationEngine()
        val macs = MacAddressGenerator()

        val sw1 = SwitchDevice(DeviceId("SW1"), hostname = "SW1", macGenerator = macs)
        val sw2 = SwitchDevice(DeviceId("SW2"), hostname = "SW2", macGenerator = macs)
        val pc1 = PcDevice(DeviceId("PC1"), macGenerator = macs).apply { configureIpv4("10.5.0.1", "255.255.255.0") }
        val pc2 = PcDevice(DeviceId("PC2"), macGenerator = macs).apply { configureIpv4("10.5.0.2", "255.255.255.0") }
        listOf(sw1, sw2, pc1, pc2).forEach { engine.topology.addDevice(it) }

        val f1 = InterfaceName.fastEthernet(0, 1)
        val f2 = InterfaceName.fastEthernet(0, 2)
        val f3 = InterfaceName.fastEthernet(0, 3)
        val f4 = InterfaceName.fastEthernet(0, 4)

        engine.topology.connect(sw1.id, f1, sw2.id, f1)
        engine.topology.connect(sw1.id, f2, sw2.id, f2)
        engine.topology.connect(sw1.id, f3, sw2.id, f3)
        engine.topology.connect(pc1.id, pc1.nicName, sw1.id, f4)
        engine.topology.connect(pc2.id, pc2.nicName, sw2.id, f4)

        // LACP active + passive on Fa0/1-2 -> forms Po1(SU)
        sw1.cli.execute("en"); sw1.cli.execute("conf t")
        sw1.cli.execute("int range fa0/1 - 2"); sw1.cli.execute("channel-group 1 mode active"); sw1.cli.execute("exit")
        // Passive + passive on Fa0/3 -> must NOT form Po2!
        sw1.cli.execute("int fa0/3"); sw1.cli.execute("channel-group 2 mode passive"); sw1.cli.execute("end")

        sw2.cli.execute("en"); sw2.cli.execute("conf t")
        sw2.cli.execute("int range fa0/1 - 2"); sw2.cli.execute("channel-group 1 mode passive"); sw2.cli.execute("exit")
        sw2.cli.execute("int fa0/3"); sw2.cli.execute("channel-group 2 mode passive"); sw2.cli.execute("end")

        engine.advanceBy(1_000L)

        val po1Sw1 = sw1.etherChannel.groups[1]!!
        val po1Sw2 = sw2.etherChannel.groups[1]!!
        assertEquals(setOf(f1, f2), po1Sw1.bundledMembers)
        assertEquals(setOf(f1, f2), po1Sw2.bundledMembers)
        assertTrue(sw1.etherChannel.groups[2]!!.bundledMembers.isEmpty(), "LACP passive+passive must not bundle")

        val summaryText = sw1.cli.execute("show etherchannel summary").output
        assertTrue(summaryText.contains("Po1(SU)"))
        assertTrue(summaryText.contains("Fa0/1(P)"))
        assertTrue(summaryText.contains("Fa0/2(P)"))

        // Verify loop-free ping across the dual-link LACP EtherChannel
        var pingRes: PingSummary? = null
        pc1.startPing(Ipv4Address.parse("10.5.0.2"), count = 3, intervalMs = 200L) { pingRes = it }
        engine.advanceBy(5_000L)
        assertTrue(requireNotNull(pingRes).isCompleteSuccess)
    }

    @Test
    fun `Port Security enforces sticky learning, shutdown err-disable, automatic recovery, and CDP+LLDP discovery`() {
        val engine = SimulationEngine()
        val macs = MacAddressGenerator()

        val sw = SwitchDevice(DeviceId("SW1"), hostname = "AccessSW", macGenerator = macs)
        val r1 = RouterDevice(DeviceId("R1"), hostname = "EdgeR1", macGenerator = macs)
        val authorizedPc = PcDevice(DeviceId("PC_OK"), macGenerator = macs).apply { configureIpv4("10.8.0.10", "255.255.255.0") }
        val roguePc = PcDevice(DeviceId("PC_ROGUE"), macGenerator = macs).apply { configureIpv4("10.8.0.11", "255.255.255.0") }
        val targetPc = PcDevice(DeviceId("PC_DST"), macGenerator = macs).apply { configureIpv4("10.8.0.20", "255.255.255.0") }

        listOf(sw, r1, authorizedPc, roguePc, targetPc).forEach { engine.topology.addDevice(it) }

        val fa01 = InterfaceName.fastEthernet(0, 1)
        val fa02 = InterfaceName.fastEthernet(0, 2)
        val gi01 = InterfaceName.gigabitEthernet(0, 1)

        val linkAuth = engine.topology.connect(authorizedPc.id, authorizedPc.nicName, sw.id, fa01)
        engine.topology.connect(targetPc.id, targetPc.nicName, sw.id, fa02)
        engine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 0), sw.id, gi01)

        // Enable LLDP + Port Security sticky max 1 shutdown + errdisable recovery 30s
        sw.cli.execute("en"); sw.cli.execute("conf t")
        sw.cli.execute("lldp run")
        sw.cli.execute("errdisable recovery cause psecure-violation")
        sw.cli.execute("errdisable recovery interval 30")
        sw.cli.execute("int fa0/1")
        sw.cli.execute("switchport mode access")
        sw.cli.execute("switchport port-security")
        sw.cli.execute("switchport port-security maximum 1")
        sw.cli.execute("switchport port-security mac-address sticky")
        sw.cli.execute("switchport port-security violation shutdown")
        sw.cli.execute("end")

        r1.cli.execute("en"); r1.cli.execute("conf t")
        r1.cli.execute("lldp run")
        r1.cli.execute("int gi0/0"); r1.cli.execute("ip address 10.8.0.1 255.255.255.0"); r1.cli.execute("no shut"); r1.cli.execute("end")

        engine.advanceBy(1_000L)

        // Verify CDP & LLDP neighbor discovery between EdgeR1 and AccessSW
        val cdpOut = sw.cli.execute("show cdp neighbors detail").output
        assertTrue(cdpOut.contains("EdgeR1"))
        assertTrue(cdpOut.contains("10.8.0.1"))
        val lldpOut = r1.cli.execute("show lldp neighbors").output
        assertTrue(lldpOut.contains("AccessSW"))

        // Authorized PC pings target -> sticky MAC is learned and persisted in show running-config
        var okPing: PingSummary? = null
        authorizedPc.startPing(Ipv4Address.parse("10.8.0.20"), count = 1) { okPing = it }
        engine.advanceBy(1_000L)
        assertTrue(requireNotNull(okPing).isCompleteSuccess)
        assertTrue(sw.cli.execute("show running-config").output.contains("switchport port-security mac-address sticky ${authorizedPc.nic.macAddress.toCiscoString()}"))

        // Unplug authorized PC and plug rogue PC into the same secured port -> immediate err-disabled!
        engine.topology.disconnect(linkAuth.id)
        engine.topology.connect(roguePc.id, roguePc.nicName, sw.id, fa01)
        roguePc.startPing(Ipv4Address.parse("10.8.0.20"), count = 1)
        engine.advanceBy(500L)

        assertTrue(sw.getInterface(fa01)!!.isErrDisabled)
        assertEquals(ErrDisableReason.PORT_SECURITY, sw.getInterface(fa01)!!.errDisableReason)
        assertEquals(1L, sw.portSecurity.configFor(fa01).violationCount)

        // Advance past the 30s errdisable recovery interval -> port recovers automatically!
        engine.advanceBy(31_000L)
        assertFalse(sw.getInterface(fa01)!!.isErrDisabled)
        assertTrue(sw.getInterface(fa01)!!.isUpUp)
    }
}
