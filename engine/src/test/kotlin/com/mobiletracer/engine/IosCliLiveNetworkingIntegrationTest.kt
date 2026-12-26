package com.mobiletracer.engine

import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.l3.PingSummary
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.sim.SimulationEngine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IosCliLiveNetworkingIntegrationTest {

    @Test
    fun `Configuring a factory-default Router solely via Cisco IOS CLI enables real L3 routing and CLI ping`() {
        val engine = SimulationEngine()
        val macs = MacAddressGenerator(oui = 0x001B_D5L, initialNic = 1L)

        val r1 = RouterDevice(DeviceId("R1"), hostname = "Router", macGenerator = macs)
        val pc1 = PcDevice(DeviceId("PC1"), macGenerator = macs).apply {
            configureIpv4("10.1.1.10", "255.255.255.0", gateway = "10.1.1.1")
        }
        val pc2 = PcDevice(DeviceId("PC2"), macGenerator = macs).apply {
            configureIpv4("10.2.2.20", "255.255.255.0", gateway = "10.2.2.1")
        }

        engine.topology.addDevice(r1)
        engine.topology.addDevice(pc1)
        engine.topology.addDevice(pc2)

        engine.topology.connect(pc1.id, pc1.nicName, r1.id, InterfaceName.gigabitEthernet(0, 0), CableType.COPPER_CROSSOVER, propagationDelayMs = 2L)
        engine.topology.connect(pc2.id, pc2.nicName, r1.id, InterfaceName.gigabitEthernet(0, 1), CableType.COPPER_CROSSOVER, propagationDelayMs = 2L)

        // Before CLI configuration, Cisco router interfaces default to administratively down -> ping MUST fail
        var beforeSummary: PingSummary? = null
        pc1.startPing(Ipv4Address.parse("10.2.2.20"), count = 2, timeoutMs = 400L, intervalMs = 500L) {
            beforeSummary = it
        }
        engine.runUntilIdle(maxTimeMs = 5_000L)
        assertEquals(0, requireNotNull(beforeSummary).received)

        // Configure R1 strictly through abbreviated Cisco IOS CLI commands
        val cli = r1.cli
        cli.execute("en")
        cli.execute("conf t")
        cli.execute("hostname R1")
        cli.execute("int g0/0")
        cli.execute("ip add 10.1.1.1 255.255.255.0")
        cli.execute("no sh")
        cli.execute("int g0/1")
        cli.execute("ip add 10.2.2.1 255.255.255.0")
        cli.execute("no sh")
        cli.execute("end")
        cli.execute("wr")

        // Verify live `show ip interface brief` reflects both up/up interfaces
        val brief = cli.execute("sh ip int br")
        assertTrue(brief.output.contains("GigabitEthernet0/0     10.1.1.1"))
        assertTrue(brief.output.contains("GigabitEthernet0/1     10.2.2.1"))

        // Now run real end-to-end routed ping PC1 -> R1 -> PC2
        var afterSummary: PingSummary? = null
        pc1.startPing(Ipv4Address.parse("10.2.2.20"), count = 3, timeoutMs = 1_000L, intervalMs = 400L) {
            afterSummary = it
        }
        engine.runUntilIdle(maxTimeMs = 20_000L)

        val routed = requireNotNull(afterSummary)
        assertTrue(routed.isCompleteSuccess)
        assertEquals(3, routed.received)
        // Verify TTL was genuinely decremented by R1 (128 -> 127)
        assertEquals(127, routed.probes.first().ttl)

        // Verify R1 `show ip arp` contains both PC1 and PC2 learned via wire ARP
        val arpOut = cli.execute("sh ip arp").output
        assertTrue(arpOut.contains("10.1.1.10"))
        assertTrue(arpOut.contains(pc1.nic.macAddress.toCiscoString()))
        assertTrue(arpOut.contains("10.2.2.20"))
        assertTrue(arpOut.contains(pc2.nic.macAddress.toCiscoString()))

        // Verify Cisco IOS CLI `ping 10.1.1.10` from R1 runs real ICMP over SimulationEngine
        val routerPing = cli.execute("ping 10.1.1.10")
        assertTrue(routerPing.output.contains("!!!!!"))
        assertTrue(routerPing.output.contains("Success rate is 100 percent (5/5)"))
    }
}
