package com.mobiletracer.engine

import com.mobiletracer.engine.cli.CliExecutionStatus
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.model.VlanId
import com.mobiletracer.engine.physical.AdminState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IosCliModifiersAndConfigLifecycleTest {

    @Test
    fun `Pipe filters include, exclude, begin, and section filter real running-config and show outputs`() {
        val router = RouterDevice(DeviceId("R1"), hostname = "CoreR1", macGenerator = MacAddressGenerator())
        val cli = router.cli
        cli.execute("en")
        cli.execute("conf t")
        cli.execute("int g0/0")
        cli.execute("description WAN Uplink")
        cli.execute("ip address 203.0.113.1 255.255.255.252")
        cli.execute("no shut")
        cli.execute("int g0/1")
        cli.execute("description LAN Gateway")
        cli.execute("ip address 192.168.10.1 255.255.255.0")
        cli.execute("end")

        // | include
        val inc = cli.execute("sh ip int br | inc 203.0.113.1")
        assertEquals(1, inc.output.lines().size)
        assertTrue(inc.output.contains("GigabitEthernet0/0"))

        // | exclude
        val exc = cli.execute("sh ip int br | exc unassigned")
        assertFalse(exc.output.contains("GigabitEthernet0/2"))
        assertTrue(exc.output.contains("GigabitEthernet0/0"))
        assertTrue(exc.output.contains("GigabitEthernet0/1"))

        // | begin
        val beg = cli.execute("sh run | beg interface GigabitEthernet0/1")
        assertTrue(beg.output.startsWith("interface GigabitEthernet0/1"))
        assertFalse(beg.output.contains("hostname CoreR1"))

        // | section extracts matching header + indented children only
        val sec = cli.execute("sh run | sec interface GigabitEthernet0/0")
        assertTrue(sec.output.contains("interface GigabitEthernet0/0"))
        assertTrue(sec.output.contains(" description WAN Uplink"))
        assertTrue(sec.output.contains(" ip address 203.0.113.1 255.255.255.252"))
        assertFalse(sec.output.contains("interface GigabitEthernet0/1"))
    }

    @Test
    fun `do modifier executes Privileged EXEC commands and pipes from any config mode`() {
        val router = RouterDevice(DeviceId("R1"), hostname = "R1", macGenerator = MacAddressGenerator())
        val cli = router.cli
        cli.execute("en")
        cli.execute("conf t")
        cli.execute("int g0/0")
        cli.execute("ip address 10.0.0.1 255.255.255.0")

        val doShow = cli.execute("do sh ip int br | i 10.0.0.1")
        assertEquals(CliExecutionStatus.SUCCESS, doShow.status)
        assertTrue(doShow.output.contains("GigabitEthernet0/0"))
        assertEquals("R1(config-if)#", doShow.promptAfter)

        // Invalid token inside `do` still aligns '^' at exact character offset
        val badDo = cli.execute("do sh ip bogus")
        assertEquals(CliExecutionStatus.INVALID_INPUT, badDo.status)
        assertEquals(9, badDo.errorOffset)
    }

    @Test
    fun `no prefix negates live config and interface range configures multiple ports atomically`() {
        val sw = SwitchDevice(DeviceId("SW1"), hostname = "Switch", macGenerator = MacAddressGenerator())
        val cli = sw.cli
        cli.execute("en")
        cli.execute("conf t")
        cli.execute("hostname DistSW1")
        assertEquals("DistSW1(config)#", cli.prompt)

        cli.execute("vlan 10")
        cli.execute("name SALES")
        cli.execute("exit")

        // Interface range syntax: `int range fa0/1 - 3, fa0/5`
        val rangeRes = cli.execute("int range fa0/1 - 3, fa0/5")
        assertEquals("DistSW1(config-if-range)#", rangeRes.promptAfter)
        cli.execute("description Access Sales Port")
        cli.execute("switchport access vlan 10")
        cli.execute("shutdown")

        for (port in listOf(1, 2, 3, 5)) {
            val iface = sw.getInterface(InterfaceName.fastEthernet(0, port))!!
            assertEquals("Access Sales Port", iface.description)
            assertEquals(VlanId(10), iface.accessVlan)
            assertEquals(AdminState.ADMIN_DOWN, iface.adminState)
        }
        assertEquals(VlanId.DEFAULT, sw.getInterface(InterfaceName.fastEthernet(0, 4))!!.accessVlan)

        // Negate with `no`
        cli.execute("no shutdown")
        cli.execute("no description")
        cli.execute("exit")
        cli.execute("no hostname")

        assertEquals("Switch(config)#", cli.prompt)
        assertEquals(AdminState.UP, sw.getInterface(InterfaceName.fastEthernet(0, 1))!!.adminState)
        assertEquals("", sw.getInterface(InterfaceName.fastEthernet(0, 1))!!.description)
    }

    @Test
    fun `Config lifecycle write memory, erase startup-config, reload, and enable secret auth work authentically`() {
        val router = RouterDevice(DeviceId("R1"), hostname = "Router", macGenerator = MacAddressGenerator())
        val cli = router.cli
        cli.execute("en")

        // Initially no startup-config in NVRAM
        assertEquals("startup-config is not present", cli.execute("sh start").output)

        // Configure live state and save with `wr`
        cli.execute("conf t")
        cli.execute("hostname HQ-RTR")
        cli.execute("enable secret ccnp2026")
        cli.execute("banner motd #Authorized Personnel Only#")
        cli.execute("int g0/0")
        cli.execute("ip address 10.10.10.1 255.255.255.0")
        cli.execute("no shut")
        cli.execute("end")
        val saveRes = cli.execute("wr")
        assertTrue(saveRes.output.contains("[OK]"))

        // Make unsaved change after saving
        cli.execute("conf t")
        cli.execute("hostname UNSAVED-TEMP")
        cli.execute("int g0/1")
        cli.execute("ip address 172.16.99.1 255.255.255.0")
        cli.execute("end")
        assertEquals("UNSAVED-TEMP#", cli.prompt)

        // Reload: reverts unsaved changes and replays saved startup-config
        val reloadRes = cli.execute("reload")
        assertTrue(reloadRes.output.contains("Authorized Personnel Only"))
        assertEquals("HQ-RTR>", reloadRes.promptAfter)
        assertNotNull(router.getInterface("Gi0/0")!!.ipAddress)
        assertNull(router.getInterface("Gi0/1")!!.ipAddress)

        // Enable now requires the saved secret (`ccnp2026`)
        val promptRes = cli.execute("enable")
        assertEquals(CliExecutionStatus.AUTH_PROMPT, promptRes.status)
        assertEquals("Password: ", promptRes.promptAfter)

        // 3 wrong attempts -> `% Bad secrets`
        cli.execute("wrong1")
        cli.execute("wrong2")
        val fail3 = cli.execute("wrong3")
        assertEquals(CliExecutionStatus.AUTH_FAILED, fail3.status)
        assertEquals("% Bad secrets", fail3.output)
        assertEquals("HQ-RTR>", fail3.promptAfter)

        // Correct secret succeeds
        cli.execute("en")
        val okAuth = cli.execute("ccnp2026")
        assertEquals(CliExecutionStatus.SUCCESS, okAuth.status)
        assertEquals("HQ-RTR#", okAuth.promptAfter)

        // Erase startup-config + reload resets back to factory defaults
        cli.execute("erase startup-config")
        assertEquals("startup-config is not present", cli.execute("sh start").output)
        cli.execute("reload")
        assertEquals("Router>", cli.prompt)
        assertNull(router.getInterface("Gi0/0")!!.ipAddress)
    }
}
