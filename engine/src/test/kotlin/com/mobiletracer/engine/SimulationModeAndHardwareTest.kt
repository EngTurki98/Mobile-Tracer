package com.mobiletracer.engine

import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.InterfaceType
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.packet.OsiLayer
import com.mobiletracer.engine.persistence.MtrLabSerializer
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.physical.HardwareModuleType
import com.mobiletracer.engine.physical.HardwareSwapResult
import com.mobiletracer.engine.sim.SimulationEngine
import com.mobiletracer.engine.sim.SimulationModeController
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SimulationModeAndHardwareTest {

    @Test
    fun `Modular chassis rejects hot-swap while powered ON, installs HWIC-2T when OFF, enforces Serial DCE clock rate, and persists in mtr`() {
        val engine = SimulationEngine()
        val macs = MacAddressGenerator(oui = 0x001B_D5L, initialNic = 1L)

        val r1 = RouterDevice(DeviceId("R1"), hostname = "R1", macGenerator = macs)
        val r2 = RouterDevice(DeviceId("R2"), hostname = "R2", macGenerator = macs)
        engine.topology.addDevice(r1)
        engine.topology.addDevice(r2)

        // 1. Must REJECT module installation while powered ON
        val hotReject = r1.installModule(0, HardwareModuleType.HWIC_2T)
        assertTrue(hotReject is HardwareSwapResult.Rejected)
        assertTrue((hotReject as HardwareSwapResult.Rejected).reason.contains("power is on"))

        // 2. Power OFF -> install HWIC-2T into Slot 0 on both routers -> power ON
        r1.powerOff()
        r2.powerOff()
        val ok1 = r1.installModule(0, HardwareModuleType.HWIC_2T)
        val ok2 = r2.installModule(0, HardwareModuleType.HWIC_2T)
        assertTrue(ok1 is HardwareSwapResult.Success)
        assertTrue(ok2 is HardwareSwapResult.Success)

        val s000 = InterfaceName(InterfaceType.SERIAL, "0/0/0")
        assertNotNull(r1.getInterface(s000))
        assertNotNull(r2.getInterface(s000))

        r1.powerOn()
        r2.powerOn()

        // 3. Connect Serial DCE/DTE cable (R1 = DCE, R2 = DTE)
        val serialLink = engine.topology.connect(r1.id, s000, r2.id, s000, CableType.SERIAL_DCE_DTE, propagationDelayMs = 4L)

        // Bring both interfaces up via CLI WITHOUT setting clock rate on DCE -> link MUST stay DOWN!
        r1.cli.execute("en"); r1.cli.execute("conf t")
        r1.cli.execute("int s0/0/0"); r1.cli.execute("ip address 10.255.0.1 255.255.255.252"); r1.cli.execute("no shut"); r1.cli.execute("end")
        r2.cli.execute("en"); r2.cli.execute("conf t")
        r2.cli.execute("int s0/0/0"); r2.cli.execute("ip address 10.255.0.2 255.255.255.252"); r2.cli.execute("no shut"); r2.cli.execute("end")

        assertFalse(serialLink.isUp, "Serial DCE/DTE link must stay DOWN without 'clock rate' on DCE endpoint")
        assertTrue(serialLink.lastFailureReason?.contains("clock rate") == true)

        // 4. Configure `clock rate 64000` on R1 DCE -> link immediately comes UP and real CLI ping succeeds 5/5!
        r1.cli.execute("conf t"); r1.cli.execute("int s0/0/0"); r1.cli.execute("clock rate 64000"); r1.cli.execute("end")
        assertTrue(serialLink.isUp, "Serial DCE/DTE link must come UP after configuring clock rate on DCE")

        val pingOut = r1.cli.execute("ping 10.255.0.2").output
        assertTrue(pingOut.contains("!!!!!"))
        assertTrue(pingOut.contains("Success rate is 100 percent (5/5)"))

        // 5. Save to gzipped .mtr and restore -> HWIC-2T, Serial0/0/0, clock rate, and UP serial link are all preserved!
        val mtrBytes = MtrLabSerializer.encodeToMtrBytes(MtrLabSerializer.captureFromEngine(engine, "Serial WAN Lab"))
        val restored = MtrLabSerializer.restoreIntoEngine(MtrLabSerializer.decodeFromMtrBytes(mtrBytes))
        val restoredR1 = restored.topology.getDevice(DeviceId("R1")) as RouterDevice
        assertEquals(HardwareModuleType.HWIC_2T, restoredR1.hardwareSlots[0]!!.installedModule)
        assertEquals(64000L, restoredR1.getInterface(s000)!!.clockRateBps)
        assertTrue(restoredR1.getInterface(s000)!!.isUpUp)

        // 6. Power OFF -> remove HWIC-2T -> cleanly disconnects link and removes Serial ports
        restoredR1.powerOff()
        val rmRes = restoredR1.removeModule(0)
        assertTrue(rmRes is HardwareSwapResult.Success)
        assertNull(restoredR1.getInterface(s000))
        assertTrue(restored.topology.links.isEmpty())
    }

    @Test
    fun `SimulationModeController steps forward and backward across ARP+ICMP hops, filters protocols, and builds 7-layer OSI stack`() {
        val engine = SimulationEngine()
        val macs = MacAddressGenerator()
        val sw = SwitchDevice(DeviceId("SW1"), hostname = "SW1", macGenerator = macs)
        val pc1 = PcDevice(DeviceId("PC1"), hostname = "PC1", macGenerator = macs).apply {
            configureIpv4("192.168.1.10", "255.255.255.0")
        }
        val pc2 = PcDevice(DeviceId("PC2"), hostname = "PC2", macGenerator = macs).apply {
            configureIpv4("192.168.1.20", "255.255.255.0")
        }
        listOf(sw, pc1, pc2).forEach { engine.topology.addDevice(it) }
        engine.topology.connect(pc1.id, pc1.nicName, sw.id, InterfaceName.fastEthernet(0, 1), propagationDelayMs = 2L)
        engine.topology.connect(pc2.id, pc2.nicName, sw.id, InterfaceName.fastEthernet(0, 2), propagationDelayMs = 2L)

        // Drain initial link-up control packets before entering Simulation Mode
        engine.runUntilIdle(maxTimeMs = 1_000L)

        val simCtrl = SimulationModeController(engine)
        simCtrl.enterSimulationMode()

        // Inject a genuine 1-packet ping from PC1 -> PC2
        pc1.startPing(Ipv4Address.parse("192.168.1.20"), count = 1, timeoutMs = 2_000L)

        // Step forward through all 8 packet flights:
        // 1-2: ARP Request (PC1->SW1, SW1->PC2)
        // 3-4: ARP Reply (PC2->SW1, SW1->PC1)
        // 5-6: ICMP Echo Request (PC1->SW1, SW1->PC2)
        // 7-8: ICMP Echo Reply (PC2->SW1, SW1->PC1)
        val hops = mutableListOf<String>()
        repeat(8) {
            val hop = requireNotNull(simCtrl.stepForward()) { "Expected hop #${it + 1}" }
            hops.add("${hop.protocolTag}:${hop.sourceDeviceId.value}->${hop.targetDeviceId.value}")
        }
        assertEquals(
            listOf(
                "ARP:PC1->SW1",
                "ARP:SW1->PC2",
                "ARP:PC2->SW1",
                "ARP:SW1->PC1",
                "ICMP:PC1->SW1",
                "ICMP:SW1->PC2",
                "ICMP:PC2->SW1",
                "ICMP:SW1->PC1"
            ),
            hops
        )

        // Verify full 7-layer OSI stack on the ICMP Echo Reply hop
        val icmpHop = requireNotNull(simCtrl.currentHop)
        val osiStack = SimulationModeController.buildFullOsiStack(icmpHop)
        assertEquals(7, osiStack.size)
        assertEquals(OsiLayer.LAYER_7_APPLICATION, osiStack.first().layer)
        assertEquals(OsiLayer.LAYER_1_PHYSICAL, osiStack.last().layer)
        assertTrue(osiStack.first { it.layer == OsiLayer.LAYER_1_PHYSICAL }.active)
        assertTrue(osiStack.first { it.layer == OsiLayer.LAYER_2_DATA_LINK }.active)
        assertTrue(osiStack.first { it.layer == OsiLayer.LAYER_3_NETWORK }.active)
        assertFalse(osiStack.first { it.layer == OsiLayer.LAYER_7_APPLICATION }.active)

        // Step backward 2 hops -> returns to ICMP:SW1->PC2
        val back1 = simCtrl.stepBackward()!!
        assertEquals("ICMP", back1.protocolTag)
        assertEquals(DeviceId("PC2"), back1.sourceDeviceId)
        val back2 = simCtrl.stepBackward()!!
        assertEquals("ICMP", back2.protocolTag)
        assertEquals(DeviceId("PC2"), back2.targetDeviceId)

        // Filter to ICMP only -> ARP hops hidden cleanly
        simCtrl.setVisibleProtocols(setOf("ICMP"))
        assertEquals(4, simCtrl.filteredHops.size)
        assertTrue(simCtrl.filteredHops.all { it.protocolTag == "ICMP" })
    }
}
