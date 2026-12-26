package com.mobiletracer.engine

import com.mobiletracer.engine.cli.PcCommandPrompt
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
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PcDesktopAndPersistenceTest {

    @Test
    fun `PC Desktop Command Prompt executes ipconfig, arp, ping, ping -t Ctrl+C, and real incrementing-TTL tracert`() {
        val engine = SimulationEngine()
        val macs = MacAddressGenerator(oui = 0x001B_D5L, initialNic = 1L)

        val r1 = RouterDevice(DeviceId("R1"), hostname = "R1", macGenerator = macs)
        val pc1 = PcDevice(DeviceId("PC1"), hostname = "PC1", macGenerator = macs).apply {
            configureIpv4("10.10.1.10", "255.255.255.0", gateway = "10.10.1.1")
        }
        val pc2 = PcDevice(DeviceId("PC2"), hostname = "PC2", macGenerator = macs).apply {
            configureIpv4("10.10.2.20", "255.255.255.0", gateway = "10.10.2.1")
        }

        engine.topology.addDevice(r1)
        engine.topology.addDevice(pc1)
        engine.topology.addDevice(pc2)
        engine.topology.connect(pc1.id, pc1.nicName, r1.id, InterfaceName.gigabitEthernet(0, 0), propagationDelayMs = 2L)
        engine.topology.connect(pc2.id, pc2.nicName, r1.id, InterfaceName.gigabitEthernet(0, 1), propagationDelayMs = 2L)

        // Configure R1 via CLI
        r1.cli.execute("en")
        r1.cli.execute("conf t")
        r1.cli.execute("int g0/0")
        r1.cli.execute("ip address 10.10.1.1 255.255.255.0")
        r1.cli.execute("no shut")
        r1.cli.execute("int g0/1")
        r1.cli.execute("ip address 10.10.2.1 255.255.255.0")
        r1.cli.execute("no shut")
        r1.cli.execute("end")

        val prompt = PcCommandPrompt(pc1)

        // 1. ipconfig /all
        val ipcfg = prompt.execute("ipconfig /all").immediateOutput
        assertTrue(ipcfg.contains("10.10.1.10"))
        assertTrue(ipcfg.contains("255.255.255.0"))
        assertTrue(ipcfg.contains("10.10.1.1"))
        assertTrue(ipcfg.contains(pc1.nic.macAddress.toCiscoString()))

        // 2. Real incrementing-TTL tracert PC1 -> R1 -> PC2
        val traceLines = mutableListOf<String>()
        var traceDone = false
        prompt.execute(
            rawCommand = "tracert 10.10.2.20",
            onAsyncLine = { traceLines.add(it) },
            onAsyncComplete = { traceDone = true }
        )
        engine.runUntilIdle(maxTimeMs = 15_000L)

        assertTrue(traceDone)
        // Hop 1 must be R1 (10.10.1.1) via real ICMP Time Exceeded, Hop 2 must be PC2 (10.10.2.20) via Echo Reply
        assertTrue(traceLines.any { it.trimStart().startsWith("1") && it.contains("10.10.1.1") })
        assertTrue(traceLines.any { it.trimStart().startsWith("2") && it.contains("10.10.2.20") })
        assertTrue(traceLines.last().contains("Trace complete."))

        // 3. arp -a must now show R1's gateway IP/MAC, and arp -d clears it
        val arpOut = prompt.execute("arp -a").immediateOutput
        assertTrue(arpOut.contains("10.10.1.1"))
        prompt.execute("arp -d")
        assertEquals("No ARP Entries Found", prompt.execute("arp -a").immediateOutput)

        // 4. ping -t aborted with Ctrl+C after 2 probes
        val pingLines = mutableListOf<String>()
        prompt.execute("ping -t 10.10.2.20", onAsyncLine = { pingLines.add(it) })
        engine.advanceBy(800L)
        assertTrue(prompt.isBusy)
        prompt.cancelActiveCommand { pingLines.add(it) }
        assertFalse(prompt.isBusy)
        assertTrue(pingLines.any { it.contains("Reply from 10.10.2.20") })
        assertTrue(pingLines.any { it.contains("^C") })
    }

    @Test
    fun `MtrLabSerializer saves compressed gzip mtr archive and restores full live topology and configs`() {
        val originalEngine = SimulationEngine()
        val macs = MacAddressGenerator(oui = 0x000C_29L, initialNic = 10L)

        val r1 = RouterDevice(DeviceId("R1"), hostname = "Router", macGenerator = macs, canvasX = 320f, canvasY = 120f)
        val sw1 = SwitchDevice(DeviceId("SW1"), hostname = "Switch", macGenerator = macs, canvasX = 320f, canvasY = 300f)
        val pc1 = PcDevice(DeviceId("PC1"), hostname = "PC1", macGenerator = macs, canvasX = 160f, canvasY = 460f).apply {
            configureIpv4("192.168.50.10", "255.255.255.0", gateway = "192.168.50.1")
        }
        val pc2 = PcDevice(DeviceId("PC2"), hostname = "PC2", macGenerator = macs, canvasX = 480f, canvasY = 460f).apply {
            configureIpv4("192.168.50.20", "255.255.255.0", gateway = "192.168.50.1")
        }

        originalEngine.topology.addDevice(r1)
        originalEngine.topology.addDevice(sw1)
        originalEngine.topology.addDevice(pc1)
        originalEngine.topology.addDevice(pc2)

        originalEngine.topology.connect(r1.id, InterfaceName.gigabitEthernet(0, 0), sw1.id, InterfaceName.gigabitEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH, 2L)
        originalEngine.topology.connect(pc1.id, pc1.nicName, sw1.id, InterfaceName.fastEthernet(0, 1), CableType.COPPER_STRAIGHT_THROUGH, 2L)
        originalEngine.topology.connect(pc2.id, pc2.nicName, sw1.id, InterfaceName.fastEthernet(0, 2), CableType.COPPER_STRAIGHT_THROUGH, 2L)

        // Configure R1 and SW1 via real IOS CLI
        r1.cli.execute("en")
        r1.cli.execute("conf t")
        r1.cli.execute("hostname BranchR1")
        r1.cli.execute("int g0/0")
        r1.cli.execute("description LAN Trunk Uplink")
        r1.cli.execute("ip address 192.168.50.1 255.255.255.0")
        r1.cli.execute("no shut")
        r1.cli.execute("end")
        r1.cli.execute("wr")

        sw1.cli.execute("en")
        sw1.cli.execute("conf t")
        sw1.cli.execute("hostname AccessSW1")
        sw1.cli.execute("vlan 50")
        sw1.cli.execute("name USERS")
        sw1.cli.execute("end")

        // Serialize to gzipped .mtr bytes
        val doc = MtrLabSerializer.captureFromEngine(originalEngine, labName = "Branch Office Lab", description = "CCNA L2/L3 starter")
        val mtrBytes = MtrLabSerializer.encodeToMtrBytes(doc)

        // Verify GZIP magic header (0x1F, 0x8B)
        assertEquals(0x1F, mtrBytes[0].toInt() and 0xFF)
        assertEquals(0x8B, mtrBytes[1].toInt() and 0xFF)

        // Decode and restore into a completely fresh SimulationEngine
        val decodedDoc = MtrLabSerializer.decodeFromMtrBytes(mtrBytes)
        assertEquals("Branch Office Lab", decodedDoc.labName)
        assertEquals(4, decodedDoc.devices.size)
        assertEquals(3, decodedDoc.links.size)

        val restoredEngine = MtrLabSerializer.restoreIntoEngine(decodedDoc)
        val restoredR1 = restoredEngine.topology.getDevice(DeviceId("R1")) as RouterDevice
        val restoredSw1 = restoredEngine.topology.getDevice(DeviceId("SW1")) as SwitchDevice
        val restoredPc1 = restoredEngine.topology.getDevice(DeviceId("PC1")) as PcDevice

        assertEquals("BranchR1", restoredR1.hostname)
        assertEquals(320f, restoredR1.canvasX)
        assertEquals("LAN Trunk Uplink", restoredR1.getInterface("Gi0/0")!!.description)
        assertEquals("192.168.50.1/24", restoredR1.getInterface("Gi0/0")!!.ipAddress?.toCidrString())
        assertTrue(restoredR1.getInterface("Gi0/0")!!.isUpUp)
        assertNotNull(restoredR1.startupConfig)

        assertEquals("AccessSW1", restoredSw1.hostname)
        assertEquals("USERS", restoredSw1.vlans[com.mobiletracer.engine.model.VlanId(50)]?.name)

        // Verify live networking works identically in the restored engine!
        var pingSummary: PingSummary? = null
        restoredPc1.startPing(Ipv4Address.parse("192.168.50.1"), count = 3, intervalMs = 300L) {
            pingSummary = it
        }
        restoredEngine.runUntilIdle(maxTimeMs = 10_000L)
        assertTrue(requireNotNull(pingSummary).isCompleteSuccess)
        assertEquals(3, pingSummary!!.received)
    }
}
