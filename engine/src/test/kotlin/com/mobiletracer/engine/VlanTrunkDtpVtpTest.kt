package com.mobiletracer.engine

import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.l3.PingSummary
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.model.VlanId
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.sim.PacketTraceAction
import com.mobiletracer.engine.sim.SimulationEngine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VlanTrunkDtpVtpTest {

    @Test
    fun `VLAN isolation separates broadcast domains while 802_1Q trunk tags non-native VLANs and respects allowed list`() {
        val engine = SimulationEngine()
        val macs = MacAddressGenerator(oui = 0x000C_29L, initialNic = 1L)

        val sw1 = SwitchDevice(DeviceId("SW1"), hostname = "SW1", macGenerator = macs)
        val sw2 = SwitchDevice(DeviceId("SW2"), hostname = "SW2", macGenerator = macs)
        val pcA10 = PcDevice(DeviceId("PC_A10"), macGenerator = macs).apply { configureIpv4("10.10.0.1", "255.255.255.0") }
        val pcB10 = PcDevice(DeviceId("PC_B10"), macGenerator = macs).apply { configureIpv4("10.10.0.2", "255.255.255.0") }
        val pcA20 = PcDevice(DeviceId("PC_A20"), macGenerator = macs).apply { configureIpv4("10.10.0.20", "255.255.255.0") }
        val pcB20 = PcDevice(DeviceId("PC_B20"), macGenerator = macs).apply { configureIpv4("10.10.0.21", "255.255.255.0") }
        val pcA99 = PcDevice(DeviceId("PC_A99"), macGenerator = macs).apply { configureIpv4("10.99.0.1", "255.255.255.0") }
        val pcB99 = PcDevice(DeviceId("PC_B99"), macGenerator = macs).apply { configureIpv4("10.99.0.2", "255.255.255.0") }

        listOf(sw1, sw2, pcA10, pcB10, pcA20, pcB20, pcA99, pcB99).forEach { engine.topology.addDevice(it) }

        val trunk1 = InterfaceName.gigabitEthernet(0, 1)
        val trunk2 = InterfaceName.gigabitEthernet(0, 1)
        engine.topology.connect(sw1.id, trunk1, sw2.id, trunk2, CableType.COPPER_CROSSOVER, propagationDelayMs = 2L)
        engine.topology.connect(pcA10.id, pcA10.nicName, sw1.id, InterfaceName.fastEthernet(0, 1))
        engine.topology.connect(pcA20.id, pcA20.nicName, sw1.id, InterfaceName.fastEthernet(0, 2))
        engine.topology.connect(pcA99.id, pcA99.nicName, sw1.id, InterfaceName.fastEthernet(0, 3))
        engine.topology.connect(pcB10.id, pcB10.nicName, sw2.id, InterfaceName.fastEthernet(0, 1))
        engine.topology.connect(pcB20.id, pcB20.nicName, sw2.id, InterfaceName.fastEthernet(0, 2))
        engine.topology.connect(pcB99.id, pcB99.nicName, sw2.id, InterfaceName.fastEthernet(0, 3))

        // Configure both switches strictly via Cisco IOS CLI
        for (sw in listOf(sw1, sw2)) {
            sw.cli.execute("en")
            sw.cli.execute("conf t")
            sw.cli.execute("vlan 10"); sw.cli.execute("name USERS"); sw.cli.execute("exit")
            sw.cli.execute("vlan 20"); sw.cli.execute("name SERVERS"); sw.cli.execute("exit")
            sw.cli.execute("vlan 99"); sw.cli.execute("name NATIVE_MGMT"); sw.cli.execute("exit")
            sw.cli.execute("int fa0/1"); sw.cli.execute("switchport mode access"); sw.cli.execute("switchport access vlan 10")
            sw.cli.execute("int fa0/2"); sw.cli.execute("switchport mode access"); sw.cli.execute("switchport access vlan 20")
            sw.cli.execute("int fa0/3"); sw.cli.execute("switchport mode access"); sw.cli.execute("switchport access vlan 99")
            sw.cli.execute("int gi0/1")
            sw.cli.execute("switchport mode trunk")
            sw.cli.execute("switchport trunk native vlan 99")
            sw.cli.execute("switchport trunk allowed vlan 10,99") // Deliberately exclude VLAN 20
            sw.cli.execute("end")
        }
        engine.runUntilIdle(maxTimeMs = 1_000L)

        // 1. Same VLAN 10 across trunk -> succeeds AND carries genuine 802.1Q tag VLAN 10 on the trunk wire
        engine.clearTraceHistory()
        var vlan10Ping: PingSummary? = null
        pcA10.startPing(Ipv4Address.parse("10.10.0.2"), count = 2, intervalMs = 200L) { vlan10Ping = it }
        engine.runUntilIdle(maxTimeMs = 5_000L)
        assertTrue(requireNotNull(vlan10Ping).isCompleteSuccess)
        val trunkTaggedVlan10 = engine.traceHistory.any {
            it.deviceId == sw1.id && it.interfaceName == trunk1 &&
                it.action == PacketTraceAction.TRANSMITTED && it.frame.dot1qTag?.vlanId == VlanId(10)
        }
        assertTrue(trunkTaggedVlan10, "VLAN 10 frames traversing the trunk must carry 802.1Q tag 10")

        // 2. Native VLAN 99 across trunk -> succeeds AND travels UNTAGGED on the trunk wire
        engine.clearTraceHistory()
        var nativePing: PingSummary? = null
        pcA99.startPing(Ipv4Address.parse("10.99.0.2"), count = 2, intervalMs = 200L) { nativePing = it }
        engine.runUntilIdle(maxTimeMs = 10_000L)
        assertTrue(requireNotNull(nativePing).isCompleteSuccess)
        val trunkUntaggedNative = engine.traceHistory.any {
            it.deviceId == sw1.id && it.interfaceName == trunk1 &&
                it.action == PacketTraceAction.TRANSMITTED && it.frame.protocolTag == "ICMP" && it.frame.dot1qTag == null
        }
        assertTrue(trunkUntaggedNative, "Native VLAN 99 frames must traverse the 802.1Q trunk untagged")

        // 3. Cross-VLAN isolation (PC_A10 -> PC_A20 even on same switch & same IP subnet!) MUST fail
        var crossVlanPing: PingSummary? = null
        pcA10.startPing(Ipv4Address.parse("10.10.0.20"), count = 2, timeoutMs = 400L, intervalMs = 500L) { crossVlanPing = it }
        engine.runUntilIdle(maxTimeMs = 15_000L)
        assertEquals(0, requireNotNull(crossVlanPing).received)

        // 4. Disallowed VLAN 20 across trunk -> fails until `allowed vlan add 20` is applied!
        var blockedVlan20: PingSummary? = null
        pcA20.startPing(Ipv4Address.parse("10.10.0.21"), count = 2, timeoutMs = 400L, intervalMs = 500L) { blockedVlan20 = it }
        engine.runUntilIdle(maxTimeMs = 20_000L)
        assertEquals(0, requireNotNull(blockedVlan20).received)

        for (sw in listOf(sw1, sw2)) {
            sw.cli.execute("conf t"); sw.cli.execute("int gi0/1")
            sw.cli.execute("switchport trunk allowed vlan add 20"); sw.cli.execute("end")
        }
        var allowedVlan20: PingSummary? = null
        pcA20.startPing(Ipv4Address.parse("10.10.0.21"), count = 2, intervalMs = 200L) { allowedVlan20 = it }
        engine.runUntilIdle(maxTimeMs = 25_000L)
        assertTrue(requireNotNull(allowedVlan20).isCompleteSuccess)
    }

    @Test
    fun `DTP negotiates trunk for desirable+auto, stays access for auto+auto, and VTP syncs Server through Transparent to Client`() {
        val engine = SimulationEngine()
        val macs = MacAddressGenerator()

        val swServer = SwitchDevice(DeviceId("SW_SRV"), hostname = "SW_SRV", macGenerator = macs)
        val swTrans = SwitchDevice(DeviceId("SW_TRN"), hostname = "SW_TRN", macGenerator = macs)
        val swClient = SwitchDevice(DeviceId("SW_CLI"), hostname = "SW_CLI", macGenerator = macs)
        listOf(swServer, swTrans, swClient).forEach { engine.topology.addDevice(it) }

        val gi01 = InterfaceName.gigabitEthernet(0, 1)
        val gi02 = InterfaceName.gigabitEthernet(0, 2)
        engine.topology.connect(swServer.id, gi01, swTrans.id, gi01)
        engine.topology.connect(swTrans.id, gi02, swClient.id, gi01)
        engine.runUntilIdle(maxTimeMs = 1_000L)

        // Default auto + auto stays access (not trunking)
        assertFalse(swServer.getInterface(gi01)!!.operationalTrunk)
        assertFalse(swTrans.getInterface(gi01)!!.operationalTrunk)

        // Set dynamic desirable on SW_SRV Gi0/1 and SW_TRN Gi0/2 -> DTP negotiates trunks automatically!
        swServer.cli.execute("en"); swServer.cli.execute("conf t")
        swServer.cli.execute("int gi0/1"); swServer.cli.execute("switchport mode dynamic desirable"); swServer.cli.execute("exit")
        swServer.cli.execute("vtp domain CORP"); swServer.cli.execute("vtp mode server")

        swTrans.cli.execute("en"); swTrans.cli.execute("conf t")
        swTrans.cli.execute("int gi0/2"); swTrans.cli.execute("switchport mode dynamic desirable"); swTrans.cli.execute("exit")
        swTrans.cli.execute("vtp domain CORP"); swTrans.cli.execute("vtp mode transparent")

        swClient.cli.execute("en"); swClient.cli.execute("conf t")
        swClient.cli.execute("vtp domain CORP"); swClient.cli.execute("vtp mode client")

        engine.runUntilIdle(maxTimeMs = 2_000L)
        assertTrue(swServer.getInterface(gi01)!!.operationalTrunk)
        assertTrue(swTrans.getInterface(gi01)!!.operationalTrunk)
        assertTrue(swTrans.getInterface(gi02)!!.operationalTrunk)
        assertTrue(swClient.getInterface(gi01)!!.operationalTrunk)

        // Client rejects local VLAN creation
        val clientReject = swClient.cli.execute("vlan 55")
        assertTrue(clientReject.output.contains("CLIENT mode"))

        // Server creates VLAN 30 ENGINEERING -> VTP relays through Transparent to Client!
        swServer.cli.execute("vlan 30")
        swServer.cli.execute("name ENGINEERING")
        engine.runUntilIdle(maxTimeMs = 3_000L)

        assertNull(swTrans.vlans[VlanId(30)], "VTP Transparent switch must NOT add Server's VLAN to its own database")
        assertEquals("ENGINEERING", swClient.vlans[VlanId(30)]?.name, "VTP Client must synchronize VLAN 30 through Transparent relay")
        assertTrue(swClient.vtpEngine.revisionNumber >= 1)
    }
}
