package com.mobiletracer.engine

import com.mobiletracer.engine.device.AccessPointDevice
import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.ServerDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.l3.HsrpState
import com.mobiletracer.engine.labs.BuiltInLabCatalog
import com.mobiletracer.engine.labs.LabGradingEngine
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.persistence.MtrLabSerializer
import com.mobiletracer.engine.sim.SimulationModeController
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Heavy multi-protocol CCIE Enterprise Mega-Lab stress & failover torture tests.
 * Verifies real-world protocol interplay, failover, negative security enforcement,
 * Simulation Mode inspection, and `.mtr` round-trip fidelity across Labs #23–#26.
 */
class MegaLabEnterpriseStressTest {

    @Test
    fun `Mega-Lab 23 Enterprise Campus survives LACP single-link cut AND CORE1 HSRP Active failover with continuous reachability`() {
        val lab = BuiltInLabCatalog.findById("mega-23")!!
        val e = lab.buildInitialTopology()
        lab.referenceSolution(e)

        val initialGrade = LabGradingEngine.grade(lab, e)
        assertEquals(100, initialGrade.percentComplete, "Mega-Lab 23 initial solution failed: ${initialGrade.objectives}")

        // 1. Cut 1 of the 2 LACP EtherChannel links (Fa0/21) -> traffic MUST continue over remaining bundled link Fa0/22!
        LabGradingEngine.runCliScript(e, "MLS1", "conf t", "int fa0/21", "shutdown", "end")
        e.advanceBy(1_500L)
        val afterLacpCut = LabGradingEngine.checkPcPing(e, "PC1", "10.10.20.50")
        assertTrue(afterLacpCut.passed, "LACP Po1 should keep forwarding after 1 member cut: ${afterLacpCut.detail}")

        // 2. Shut down CORE1 Gi0/0 (HSRP Active) -> CORE2 MUST take over VIP 10.0.1.254 via Gratuitous ARP and keep routing!
        LabGradingEngine.runCliScript(e, "CORE1", "conf t", "int gi0/0", "shutdown", "end")
        (e.topology.getDevice(DeviceId("CORE2")) as RouterDevice).triggerRoutingConvergence()
        e.advanceBy(12_000L)

        val core2 = e.topology.getDevice(DeviceId("CORE2")) as RouterDevice
        val hsrp2 = core2.fhrpEngine.hsrpGroups[InterfaceName.gigabitEthernet(0, 0) to 1]
        assertEquals(HsrpState.ACTIVE, hsrp2?.state, "CORE2 should become HSRP Active after CORE1 shutdown")

        val afterFailover = LabGradingEngine.checkPcPing(e, "PC1", "10.0.1.254")
        assertTrue(afterFailover.passed, "PC1 should still reach HSRP VIP 10.0.1.254 via CORE2 after CORE1 failure: ${afterFailover.detail}")

        // 3. Verify LLDP neighbor discovery between MLS1 and SW1
        val sw1 = e.topology.getDevice(DeviceId("SW1")) as SwitchDevice
        assertTrue(sw1.neighborDiscovery.formatShowLldpNeighbors().contains("MLS"), "Expected LLDP neighbor MLS on SW1")
    }

    @Test
    fun `Mega-Lab 24 Multi-Domain WAN enforces AAA TACACS+ bad-password rejection, falls back to local on outage, and traces multi-hop OSPF-EIGRP-BGP`() {
        val lab = BuiltInLabCatalog.findById("mega-24")!!
        val e = lab.buildInitialTopology()
        lab.referenceSolution(e)

        val grade = LabGradingEngine.grade(lab, e)
        assertEquals(100, grade.percentComplete, "Mega-Lab 24 failed: ${grade.objectives}")

        val edge = e.topology.getDevice(DeviceId("EDGE")) as RouterDevice
        // Configure local fallback admin on EDGE
        LabGradingEngine.runCliScript(e, "EDGE", "conf t", "username fallback secret LocalOnly99", "end")

        // When TACACS server IS reachable, bad password MUST be rejected (NO fallback to local!)
        val badAuth = edge.authenticateVty("ssh", "fallback", "LocalOnly99")
        assertFalse(badAuth.first, "TACACS+ reachable must authoritatively reject unknown user instead of falling back to local")

        // When TACACS server powers OFF (outage), AAA MUST fall back to local database!
        val aaaSrv = e.topology.getDevice(DeviceId("AAA")) as ServerDevice
        aaaSrv.powerOff()
        val fallbackAuth = edge.authenticateVty("ssh", "fallback", "LocalOnly99")
        assertTrue(fallbackAuth.first, "AAA must fall back to local when TACACS+ server is down: ${fallbackAuth.second}")

        // Verify Cisco IOS traceroute from R1 across ASBR -> R3 -> PC_EIGRP
        val r1 = e.topology.getDevice(DeviceId("R1")) as RouterDevice
        val traceOut = r1.cli.execute("traceroute 172.16.3.10").output
        assertTrue(traceOut.contains("10.12.0.2"), "Expected hop 1 ASBR in trace:\n$traceOut")
        assertTrue(traceOut.contains("10.23.0.2"), "Expected hop 2 EIGRP-R3 in trace:\n$traceOut")
        assertTrue(traceOut.contains("172.16.3.10"), "Expected final destination PC_EIGRP in trace:\n$traceOut")
    }

    @Test
    fun `Mega-Lab 25 Branch VPN enforces IPsec PSK mismatch drop, maintains VRF isolation, and survives GZIP mtr round-trip`() {
        val lab = BuiltInLabCatalog.findById("mega-25")!!
        val e = lab.buildInitialTopology()
        lab.referenceSolution(e)

        val grade = LabGradingEngine.grade(lab, e)
        assertEquals(100, grade.percentComplete, "Mega-Lab 25 failed: ${grade.objectives}")

        // Round-trip save & reload entire Mega-Lab 25 via compressed GZIP .mtr!
        val bytes = MtrLabSerializer.encodeToMtrBytes(MtrLabSerializer.captureFromEngine(e, "Mega-Lab 25"))
        val restored = MtrLabSerializer.restoreIntoEngine(MtrLabSerializer.decodeFromMtrBytes(bytes))
        restored.advanceBy(1_000L)
        val restoredGrade = LabGradingEngine.grade(lab, restored)
        assertEquals(100, restoredGrade.percentComplete, "Mega-Lab 25 after .mtr reload failed: ${restoredGrade.objectives}")

        // Negative security test: tamper with Branch IPsec PSK -> ESP MUST drop and ping MUST fail!
        LabGradingEngine.runCliScript(restored, "BR", "conf t", "crypto isakmp key WrongKey999 address 203.0.113.1", "end")
        val tamperedPing = LabGradingEngine.checkPcPing(restored, "PC_CORP", "10.20.0.10", expectSuccess = false)
        assertTrue(tamperedPing.passed, "Mismatched IPsec PSK must drop traffic: ${tamperedPing.detail}")
    }

    @Test
    fun `Mega-Lab 26 Wireless CAPWAP + Serial WAN rejects wrong WPA2 passphrase, enforces Serial DCE clock rate, and inspects 7-layer PDU`() {
        val lab = BuiltInLabCatalog.findById("mega-26")!!
        val e = lab.buildInitialTopology()
        lab.referenceSolution(e)

        val grade = LabGradingEngine.grade(lab, e)
        assertEquals(100, grade.percentComplete, "Mega-Lab 26 failed: ${grade.objectives}")

        // Negative wireless security test: wrong WPA2-PSK passphrase MUST be rejected!
        val ap = e.topology.getDevice(DeviceId("AP1")) as AccessPointDevice
        val rogue = PcDevice(DeviceId("ROGUE"), "ROGUE")
        e.topology.addDevice(rogue)
        val (joined, _) = ap.associateClient(rogue, "CORP-WIFI", "WrongPassphrase!")
        assertFalse(joined, "AP must reject wrong WPA2-PSK passphrase")

        // Negative L1 Serial DCE test: removing clock rate on DCE MUST drop Serial0/0/0 and block WAN traffic!
        LabGradingEngine.runCliScript(e, "R1", "conf t", "int se0/0/0", "no clock rate", "end")
        e.advanceBy(1_000L)
        val r1 = e.topology.getDevice(DeviceId("R1")) as RouterDevice
        assertFalse(r1.getInterface(InterfaceName.serial(0, 0, 0))!!.isUpUp, "Serial DCE without clock rate must go down")

        // Re-apply clock rate -> link recovers & Simulation Mode captures full PDU across Serial WAN!
        LabGradingEngine.runCliScript(e, "R1", "conf t", "int se0/0/0", "clock rate 64000", "end")
        r1.triggerRoutingConvergence()
        (e.topology.getDevice(DeviceId("R2")) as RouterDevice).triggerRoutingConvergence()
        e.advanceBy(3_000L)

        val simCtrl = SimulationModeController(e)
        simCtrl.enterSimulationMode()
        val laptop = e.topology.getDevice(DeviceId("LAPTOP1")) as PcDevice
        laptop.startPing(Ipv4Address.parse("10.99.0.10"), count = 1)
        var icmpHop = simCtrl.stepForward()
        while (icmpHop != null && icmpHop.protocolTag != "ICMP") {
            icmpHop = simCtrl.stepForward()
        }
        assertNotNull(icmpHop, "Expected ICMP hop captured in Simulation Mode across Wireless + Serial WAN")
        assertEquals(7, SimulationModeController.buildFullOsiStack(icmpHop!!).size)
    }
}
