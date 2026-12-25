package com.mobiletracer.engine

import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.l3.PingReplyStatus
import com.mobiletracer.engine.l3.PingSummary
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.model.VlanId
import com.mobiletracer.engine.packet.ArpOperation
import com.mobiletracer.engine.packet.ArpPacket
import com.mobiletracer.engine.packet.EthernetFrame
import com.mobiletracer.engine.packet.IcmpPacket
import com.mobiletracer.engine.packet.IcmpType
import com.mobiletracer.engine.packet.Ipv4Packet
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.sim.PacketTraceAction
import com.mobiletracer.engine.sim.SimulationEngine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SwitchingAndHostStackTest {

    @Test
    fun `End-to-end PC1 to PC2 ping through Switch performs genuine ARP resolution, MAC learning, and ICMP echo`() {
        val engine = SimulationEngine()
        val macs = MacAddressGenerator(oui = 0x000C_29L, initialNic = 1L)

        val sw1 = SwitchDevice(DeviceId("SW1"), macGenerator = macs)
        val pc1 = PcDevice(DeviceId("PC1"), macGenerator = macs).apply {
            configureIpv4("192.168.1.10", "255.255.255.0")
        }
        val pc2 = PcDevice(DeviceId("PC2"), macGenerator = macs).apply {
            configureIpv4("192.168.1.20", "255.255.255.0")
        }

        engine.topology.addDevice(sw1)
        engine.topology.addDevice(pc1)
        engine.topology.addDevice(pc2)

        val fa01 = InterfaceName.fastEthernet(0, 1)
        val fa02 = InterfaceName.fastEthernet(0, 2)
        engine.topology.connect(pc1.id, pc1.nicName, sw1.id, fa01, CableType.COPPER_STRAIGHT_THROUGH, propagationDelayMs = 2L)
        engine.topology.connect(pc2.id, pc2.nicName, sw1.id, fa02, CableType.COPPER_STRAIGHT_THROUGH, propagationDelayMs = 2L)

        var completedSummary: PingSummary? = null
        pc1.startPing(
            targetIp = Ipv4Address.parse("192.168.1.20"),
            count = 4,
            timeoutMs = 1_000L,
            intervalMs = 500L,
            onSessionComplete = { completedSummary = it }
        )

        engine.runUntilIdle(maxTimeMs = 10_000L)

        val summary = requireNotNull(completedSummary) { "Ping session should have completed" }
        assertTrue(summary.isCompleteSuccess)
        assertEquals(4, summary.sent)
        assertEquals(4, summary.received)
        assertEquals(0, summary.lossPercent)

        // Probe 1 traverses ARP Request (2+2ms) + ARP Reply (2+2ms) + Echo Request (2+2ms) + Echo Reply (2+2ms) = 16ms
        // Probes 2-4 hit warm ARP cache: Echo Request (4ms) + Echo Reply (4ms) = 8ms
        assertEquals(16L, summary.probes[0].rttMs)
        assertEquals(8L, summary.probes[1].rttMs)
        assertEquals(8L, summary.probes[2].rttMs)
        assertEquals(8L, summary.probes[3].rttMs)

        // Verify Switch CAM table genuinely learned both PC MACs on exact ingress ports
        assertEquals(fa01, sw1.macTable.lookup(VlanId.DEFAULT, pc1.nic.macAddress)?.port)
        assertEquals(fa02, sw1.macTable.lookup(VlanId.DEFAULT, pc2.nic.macAddress)?.port)

        // Verify both PCs genuinely populated their ARP caches from wire traffic
        assertEquals(
            pc2.nic.macAddress,
            pc1.arpProcess.lookup(Ipv4Address.parse("192.168.1.20"), engine.currentTimeMs)?.macAddress
        )
        assertEquals(
            pc1.nic.macAddress,
            pc2.arpProcess.lookup(Ipv4Address.parse("192.168.1.10"), engine.currentTimeMs)?.macAddress
        )

        // Verify exact protocol sequence in wire traces: ARP Request -> ARP Reply -> ICMP Echo Request -> ICMP Echo Reply
        val txTraces = engine.traceHistory.filter { it.action == PacketTraceAction.TRANSMITTED && it.deviceId != sw1.id }
        val firstFour = txTraces.take(4).map { it.frame.payload }
        assertTrue(firstFour[0] is ArpPacket && (firstFour[0] as ArpPacket).operation == ArpOperation.REQUEST)
        assertTrue(firstFour[1] is ArpPacket && (firstFour[1] as ArpPacket).operation == ArpOperation.REPLY)
        assertTrue(firstFour[2] is Ipv4Packet && ((firstFour[2] as Ipv4Packet).payload as IcmpPacket).type == IcmpType.ECHO_REQUEST)
        assertTrue(firstFour[3] is Ipv4Packet && ((firstFour[3] as Ipv4Packet).payload as IcmpPacket).type == IcmpType.ECHO_REPLY)
    }

    @Test
    fun `Switch floods broadcasts and unknown unicast but selectively forwards known unicast away from bystander PC3`() {
        val engine = SimulationEngine()
        val macs = MacAddressGenerator()

        val sw1 = SwitchDevice(DeviceId("SW1"), macGenerator = macs)
        val pc1 = PcDevice(DeviceId("PC1"), macGenerator = macs).apply { configureIpv4("10.0.0.1", "255.255.255.0") }
        val pc2 = PcDevice(DeviceId("PC2"), macGenerator = macs).apply { configureIpv4("10.0.0.2", "255.255.255.0") }
        val pc3 = PcDevice(DeviceId("PC3"), macGenerator = macs).apply { configureIpv4("10.0.0.3", "255.255.255.0") }

        engine.topology.addDevice(sw1)
        engine.topology.addDevice(pc1)
        engine.topology.addDevice(pc2)
        engine.topology.addDevice(pc3)

        engine.topology.connect(pc1.id, pc1.nicName, sw1.id, InterfaceName.fastEthernet(0, 1))
        engine.topology.connect(pc2.id, pc2.nicName, sw1.id, InterfaceName.fastEthernet(0, 2))
        engine.topology.connect(pc3.id, pc3.nicName, sw1.id, InterfaceName.fastEthernet(0, 3))

        // First ping: ARP Request (broadcast) floods to PC2 AND PC3, so PC3 receives exactly 1 frame (the ARP Request).
        // ARP Reply, ICMP Echo Request, and ICMP Echo Reply are ALL known unicast and must NEVER reach PC3!
        pc1.startPing(Ipv4Address.parse("10.0.0.2"), count = 3, intervalMs = 200L)
        engine.runUntilIdle(maxTimeMs = 5_000L)

        assertEquals(1L, pc3.nic.counters.rxFrames, "Bystander PC3 must receive only the initial ARP broadcast and zero unicast frames")
        assertEquals(0L, pc3.nic.counters.txFrames)

        // Second ping with warm ARP + MAC tables: PC3 must receive ZERO additional frames
        val pc3Before = pc3.nic.counters.rxFrames
        pc1.startPing(Ipv4Address.parse("10.0.0.2"), count = 2, intervalMs = 200L)
        engine.runUntilIdle(maxTimeMs = 10_000L)
        assertEquals(pc3Before, pc3.nic.counters.rxFrames, "Known unicast ping traffic must never leak to PC3")
    }

    @Test
    fun `Switch filters frames whose destination MAC is learned on the same ingress port`() {
        val engine = SimulationEngine()
        val macs = MacAddressGenerator()
        val sw = SwitchDevice(DeviceId("SW1"), macGenerator = macs)
        val pc1 = PcDevice(DeviceId("PC1"), macGenerator = macs)
        val pc2 = PcDevice(DeviceId("PC2"), macGenerator = macs)
        engine.topology.addDevice(sw)
        engine.topology.addDevice(pc1)
        engine.topology.addDevice(pc2)

        val fa01 = InterfaceName.fastEthernet(0, 1)
        val fa02 = InterfaceName.fastEthernet(0, 2)
        engine.topology.connect(pc1.id, pc1.nicName, sw.id, fa01)
        engine.topology.connect(pc2.id, pc2.nicName, sw.id, fa02)

        // Pre-learn PC2's MAC on Fa0/1 (same segment as ingress Fa0/1)
        sw.macTable.learn(VlanId.DEFAULT, pc2.nic.macAddress, fa01, nowMs = 0L)

        val frame = EthernetFrame(
            srcMac = pc1.nic.macAddress,
            dstMac = pc2.nic.macAddress,
            payload = ArpPacket(
                operation = ArpOperation.REPLY,
                senderMac = pc1.nic.macAddress,
                senderIp = Ipv4Address.parse("10.0.0.1"),
                targetMac = pc2.nic.macAddress,
                targetIp = Ipv4Address.parse("10.0.0.2")
            )
        )
        sw.receiveFrame(fa01, frame, engine)
        engine.runUntilIdle()

        assertEquals(0L, pc2.nic.counters.rxFrames, "Same-port frame must be filtered and not forwarded to Fa0/2")
        assertTrue(engine.traceHistory.any { it.action == PacketTraceAction.DROPPED && it.summary.contains("Filtered") })
    }

    @Test
    fun `Switch updates port on MAC station move and evicts dynamic MAC after aging timer while keeping static`() {
        val engine = SimulationEngine()
        val macs = MacAddressGenerator()
        val sw = SwitchDevice(DeviceId("SW1"), macGenerator = macs, agingTimeMs = 5_000L)
        val pc1 = PcDevice(DeviceId("PC1"), macGenerator = macs).apply { configureIpv4("10.0.0.1", "255.255.255.0") }
        val pc2 = PcDevice(DeviceId("PC2"), macGenerator = macs).apply { configureIpv4("10.0.0.2", "255.255.255.0") }

        engine.topology.addDevice(sw)
        engine.topology.addDevice(pc1)
        engine.topology.addDevice(pc2)

        val fa01 = InterfaceName.fastEthernet(0, 1)
        val fa02 = InterfaceName.fastEthernet(0, 2)
        val fa05 = InterfaceName.fastEthernet(0, 5)
        val link1 = engine.topology.connect(pc1.id, pc1.nicName, sw.id, fa01)
        engine.topology.connect(pc2.id, pc2.nicName, sw.id, fa02)

        // Add static MAC for PC2 on Fa0/2
        sw.macTable.addStatic(VlanId.DEFAULT, pc2.nic.macAddress, fa02, nowMs = 0L)

        // Ping once so PC1 MAC is dynamically learned on Fa0/1
        pc1.startPing(Ipv4Address.parse("10.0.0.2"), count = 1)
        engine.runUntilIdle(maxTimeMs = 1_000L)
        assertEquals(fa01, sw.macTable.lookup(VlanId.DEFAULT, pc1.nic.macAddress)?.port)

        // Move PC1 cable from Fa0/1 to Fa0/5 and ping again -> MAC table updates to Fa0/5
        engine.topology.disconnect(link1.id)
        engine.topology.connect(pc1.id, pc1.nicName, sw.id, fa05)
        pc1.startPing(Ipv4Address.parse("10.0.0.2"), count = 1)
        engine.runUntilIdle(maxTimeMs = 2_000L)
        assertEquals(fa05, sw.macTable.lookup(VlanId.DEFAULT, pc1.nic.macAddress)?.port)

        // Advance simulation past the 5,000ms aging timer -> dynamic PC1 entry ages out, static PC2 stays
        engine.advanceBy(6_000L)
        assertNull(sw.macTable.lookup(VlanId.DEFAULT, pc1.nic.macAddress))
        assertNotNull(sw.macTable.lookup(VlanId.DEFAULT, pc2.nic.macAddress))
    }

    @Test
    fun `Multi-switch daisy-chain topology delivers ARP and ICMP across two switches`() {
        val engine = SimulationEngine()
        val macs = MacAddressGenerator()

        val sw1 = SwitchDevice(DeviceId("SW1"), macGenerator = macs)
        val sw2 = SwitchDevice(DeviceId("SW2"), macGenerator = macs)
        val pc1 = PcDevice(DeviceId("PC1"), macGenerator = macs).apply { configureIpv4("172.16.10.11", "255.255.255.0") }
        val pc2 = PcDevice(DeviceId("PC2"), macGenerator = macs).apply { configureIpv4("172.16.10.22", "255.255.255.0") }

        engine.topology.addDevice(sw1)
        engine.topology.addDevice(sw2)
        engine.topology.addDevice(pc1)
        engine.topology.addDevice(pc2)

        val sw1ToPc1 = InterfaceName.fastEthernet(0, 1)
        val sw1Uplink = InterfaceName.gigabitEthernet(0, 1)
        val sw2Uplink = InterfaceName.gigabitEthernet(0, 1)
        val sw2ToPc2 = InterfaceName.fastEthernet(0, 2)

        engine.topology.connect(pc1.id, pc1.nicName, sw1.id, sw1ToPc1, CableType.COPPER_STRAIGHT_THROUGH, propagationDelayMs = 1L)
        engine.topology.connect(sw1.id, sw1Uplink, sw2.id, sw2Uplink, CableType.COPPER_CROSSOVER, propagationDelayMs = 3L)
        engine.topology.connect(pc2.id, pc2.nicName, sw2.id, sw2ToPc2, CableType.COPPER_STRAIGHT_THROUGH, propagationDelayMs = 1L)

        var result: PingSummary? = null
        pc1.startPing(Ipv4Address.parse("172.16.10.22"), count = 3, intervalMs = 400L) { result = it }
        engine.runUntilIdle(maxTimeMs = 10_000L)

        val summary = requireNotNull(result)
        assertTrue(summary.isCompleteSuccess)
        // One-way latency = 1 + 3 + 1 = 5ms -> warm RTT = 10ms, cold ARP+ICMP RTT = 20ms
        assertEquals(20L, summary.probes[0].rttMs)
        assertEquals(10L, summary.probes[1].rttMs)

        // Verify both switches learned MACs on the proper access and uplink ports
        assertEquals(sw1ToPc1, sw1.macTable.lookup(VlanId.DEFAULT, pc1.nic.macAddress)?.port)
        assertEquals(sw1Uplink, sw1.macTable.lookup(VlanId.DEFAULT, pc2.nic.macAddress)?.port)
        assertEquals(sw2Uplink, sw2.macTable.lookup(VlanId.DEFAULT, pc1.nic.macAddress)?.port)
        assertEquals(sw2ToPc2, sw2.macTable.lookup(VlanId.DEFAULT, pc2.nic.macAddress)?.port)
    }

    @Test
    fun `Ping to nonexistent host times out with 100 percent loss and off-subnet ping without gateway is unreachable`() {
        val engine = SimulationEngine()
        val macs = MacAddressGenerator()
        val sw = SwitchDevice(DeviceId("SW1"), macGenerator = macs)
        val pc1 = PcDevice(DeviceId("PC1"), macGenerator = macs).apply {
            configureIpv4("192.168.1.10", "255.255.255.0") // No default gateway
        }
        engine.topology.addDevice(sw)
        engine.topology.addDevice(pc1)
        engine.topology.connect(pc1.id, pc1.nicName, sw.id, InterfaceName.fastEthernet(0, 1))

        // 1. Nonexistent host on same subnet -> real ARP requests go unanswered -> REQUEST_TIMED_OUT
        var missingSummary: PingSummary? = null
        pc1.startPing(
            targetIp = Ipv4Address.parse("192.168.1.99"),
            count = 2,
            timeoutMs = 500L,
            intervalMs = 600L,
            onSessionComplete = { missingSummary = it }
        )
        engine.runUntilIdle(maxTimeMs = 10_000L)

        val missing = requireNotNull(missingSummary)
        assertEquals(0, missing.received)
        assertEquals(100, missing.lossPercent)
        assertTrue(missing.probes.all { it.status == PingReplyStatus.REQUEST_TIMED_OUT })

        // 2. Off-subnet host without default gateway -> DESTINATION_UNREACHABLE
        var offSubnetSummary: PingSummary? = null
        pc1.startPing(
            targetIp = Ipv4Address.parse("10.99.0.1"),
            count = 2,
            intervalMs = 100L,
            onSessionComplete = { offSubnetSummary = it }
        )
        engine.runUntilIdle(maxTimeMs = 5_000L)

        val offSubnet = requireNotNull(offSubnetSummary)
        assertEquals(0, offSubnet.received)
        assertTrue(offSubnet.probes.all { it.status == PingReplyStatus.DESTINATION_UNREACHABLE })
    }

    @Test
    fun `Shutting down switch port blocks traffic and frames with bad FCS increment CRC error counters`() {
        val engine = SimulationEngine()
        val macs = MacAddressGenerator()
        val sw = SwitchDevice(DeviceId("SW1"), macGenerator = macs)
        val pc1 = PcDevice(DeviceId("PC1"), macGenerator = macs).apply { configureIpv4("10.1.1.1", "255.255.255.0") }
        val pc2 = PcDevice(DeviceId("PC2"), macGenerator = macs).apply { configureIpv4("10.1.1.2", "255.255.255.0") }
        engine.topology.addDevice(sw)
        engine.topology.addDevice(pc1)
        engine.topology.addDevice(pc2)

        val fa01 = InterfaceName.fastEthernet(0, 1)
        val fa02 = InterfaceName.fastEthernet(0, 2)
        engine.topology.connect(pc1.id, pc1.nicName, sw.id, fa01)
        engine.topology.connect(pc2.id, pc2.nicName, sw.id, fa02)

        // Bad FCS frame delivered to SW1 Fa0/1 must be dropped and counted as CRC error
        val corruptFrame = EthernetFrame(
            srcMac = pc1.nic.macAddress,
            dstMac = pc2.nic.macAddress,
            payload = ArpPacket(
                operation = ArpOperation.REQUEST,
                senderMac = pc1.nic.macAddress,
                senderIp = Ipv4Address.parse("10.1.1.1"),
                targetMac = pc2.nic.macAddress,
                targetIp = Ipv4Address.parse("10.1.1.2")
            ),
            fcsValid = false
        )
        sw.receiveFrame(fa01, corruptFrame, engine)
        assertEquals(1L, sw.getInterface(fa01)!!.counters.crcErrors)
        assertEquals(1L, sw.getInterface(fa01)!!.counters.rxDrops)
        assertNull(sw.macTable.lookup(VlanId.DEFAULT, pc1.nic.macAddress))

        // Shut down Fa0/2 -> PC1 ping to PC2 must fail with 100% loss
        sw.shutdownInterface(fa02)
        var blockedSummary: PingSummary? = null
        pc1.startPing(Ipv4Address.parse("10.1.1.2"), count = 2, timeoutMs = 400L, intervalMs = 500L) {
            blockedSummary = it
        }
        engine.runUntilIdle(maxTimeMs = 10_000L)
        assertEquals(0, requireNotNull(blockedSummary).received)
    }
}
