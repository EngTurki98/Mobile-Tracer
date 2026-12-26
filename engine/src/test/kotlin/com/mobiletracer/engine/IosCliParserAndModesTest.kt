package com.mobiletracer.engine

import com.mobiletracer.engine.cli.CliExecutionStatus
import com.mobiletracer.engine.cli.CliMode
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.MacAddressGenerator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IosCliParserAndModesTest {

    @Test
    fun `All 17 Cisco IOS modes render exact prompts and support exit, end, Ctrl+Z, and Ctrl+C`() {
        val router = RouterDevice(DeviceId("R1"), hostname = "Router", macGenerator = MacAddressGenerator())
        val cli = router.cli

        assertEquals("Router>", cli.prompt)

        assertEquals("Router#", cli.execute("en").promptAfter)
        assertEquals("Router(config)#", cli.execute("conf t").promptAfter)

        // Interface, Subinterface, Interface Range
        assertEquals("Router(config-if)#", cli.execute("int g0/0").promptAfter)
        assertEquals("Router(config-subif)#", cli.execute("int g0/0.10").promptAfter)
        assertEquals("Router(config)#", cli.execute("exit").promptAfter)

        assertEquals("Router(config-if-range)#", cli.execute("int range g0/0 - 2").promptAfter)
        assertEquals("Router(config)#", cli.execute("exit").promptAfter)

        // Line & VLAN
        assertEquals("Router(config-line)#", cli.execute("line vty 0 4").promptAfter)
        assertEquals("Router(config)#", cli.execute("exit").promptAfter)
        assertEquals("Router(config-vlan)#", cli.execute("vlan 20").promptAfter)
        assertEquals("Router(config)#", cli.execute("exit").promptAfter)

        // Routing protocols: router -> router-af -> router-af-interface -> step-by-step exit
        assertEquals("Router(config-router)#", cli.execute("router eigrp NAMED_INST").promptAfter)
        assertEquals("Router(config-router-af)#", cli.execute("address-family ipv4 unicast").promptAfter)
        assertEquals("Router(config-router-af-interface)#", cli.execute("af-interface g0/0").promptAfter)
        assertEquals("Router(config-router-af)#", cli.execute("exit").promptAfter)
        assertEquals("Router(config-router)#", cli.execute("exit").promptAfter)
        assertEquals("Router(config)#", cli.execute("exit").promptAfter)

        // Security, Policy, QoS, DHCP
        assertEquals("Router(config-std-nacl)#", cli.execute("ip access-list standard MGMT").promptAfter)
        assertEquals("Router(config)#", cli.execute("exit").promptAfter)
        assertEquals("Router(config-ext-nacl)#", cli.execute("ip access-list extended EDGE_IN").promptAfter)
        assertEquals("Router(config)#", cli.execute("exit").promptAfter)
        assertEquals("Router(config-route-map)#", cli.execute("route-map RM_BGP permit 10").promptAfter)
        assertEquals("Router(config)#", cli.execute("exit").promptAfter)
        assertEquals("Router(config-cmap)#", cli.execute("class-map match-all VOICE").promptAfter)
        assertEquals("Router(config)#", cli.execute("exit").promptAfter)
        assertEquals("Router(config-pmap)#", cli.execute("policy-map WAN_QOS").promptAfter)
        assertEquals("Router(config)#", cli.execute("exit").promptAfter)
        assertEquals("Router(config-dhcp)#", cli.execute("ip dhcp pool LAN_POOL").promptAfter)

        // Ctrl+C aborts line without leaving mode
        val ctrlC = cli.handleCtrlC("netwo")
        assertEquals("netwo^C", ctrlC.output)
        assertEquals("Router(config-dhcp)#", ctrlC.promptAfter)

        // Ctrl+Z jumps straight to Privileged EXEC with syslog notification
        val ctrlZ = cli.handleCtrlZ()
        assertEquals("Router#", ctrlZ.promptAfter)
        assertEquals(CliMode.PrivilegedExec, ctrlZ.modeAfter)
        assertTrue(ctrlZ.output.contains("%SYS-5-CONFIG_I"))

        // disable returns to User EXEC
        assertEquals("Router>", cli.execute("disable").promptAfter)
    }

    @Test
    fun `Parser enforces exact Cisco Incomplete, Ambiguous, and column-aligned Invalid caret errors`() {
        val router = RouterDevice(DeviceId("R1"), hostname = "Router", macGenerator = MacAddressGenerator())
        val cli = router.cli
        cli.execute("enable")

        // Incomplete command
        val inc = cli.execute("show ip")
        assertEquals(CliExecutionStatus.INCOMPLETE, inc.status)
        assertEquals("% Incomplete command.", inc.output)

        // Ambiguous command: "sh i" matches "interfaces" and "ip"
        val amb = cli.execute("sh i")
        assertEquals(CliExecutionStatus.AMBIGUOUS, amb.status)
        assertEquals("% Ambiguous command: \"sh i\"", amb.output)

        // Invalid input with exact caret column alignment under 'f' in "foo"
        // Prompt is "Router#" (len 7), input is "show ip foo" ('f' is at index 8) -> 7 + 8 = 15 spaces before '^'
        val inv = cli.execute("show ip foo")
        assertEquals(CliExecutionStatus.INVALID_INPUT, inv.status)
        assertEquals(8, inv.errorOffset)
        val lines = inv.output.lines()
        assertEquals(" ".repeat(7 + 8) + "^", lines[0])
        assertEquals("% Invalid input detected at '^' marker.", lines[1])
    }

    @Test
    fun `Context-sensitive help supports inline and spaced queries across EXEC, config, no, do, and pipe`() {
        val router = RouterDevice(DeviceId("R1"), hostname = "Router", macGenerator = MacAddressGenerator())
        val cli = router.cli
        cli.execute("enable")

        // Inline help: `sh?` -> `show`
        val inlineSh = cli.help("sh?")
        assertEquals("show", inlineSh.output)
        assertEquals("sh", inlineSh.restoredBuffer)

        // Inline help: `show i?` -> `interfaces  inventory  ip  ipv6`
        val inlineShowI = cli.help("show i?")
        assertEquals("interfaces  inventory  ip  ipv6", inlineShowI.output)
        assertEquals("show i", inlineShowI.restoredBuffer)

        // Spaced help: `show ip ?` -> lists arp & interface with Cisco descriptions
        val spacedShowIp = cli.help("show ip ?")
        assertTrue(spacedShowIp.output.contains("arp"))
        assertTrue(spacedShowIp.output.contains("interface"))
        assertEquals("show ip ", spacedShowIp.restoredBuffer)

        // Pipe help: `show run | ?`
        val pipeHelp = cli.help("show run | ?")
        assertTrue(pipeHelp.output.contains("begin"))
        assertTrue(pipeHelp.output.contains("exclude"))
        assertTrue(pipeHelp.output.contains("include"))
        assertTrue(pipeHelp.output.contains("section"))

        // Config mode `no ?` and `do sh ?`
        cli.execute("conf t")
        val noHelp = cli.help("no ?")
        assertTrue(noHelp.output.contains("hostname"))
        assertTrue(noHelp.output.contains("ip"))

        val doHelp = cli.help("do show ip ?")
        assertTrue(doHelp.output.contains("interface"))
    }

    @Test
    fun `Tab auto-completion expands unambiguous keywords and interfaces and beeps on ambiguity`() {
        val sw = SwitchDevice(DeviceId("SW1"), hostname = "Switch", macGenerator = MacAddressGenerator())
        val cli = sw.cli
        cli.execute("en")

        val t1 = cli.tabComplete("sh")
        assertTrue(t1.changed)
        assertFalse(t1.beep)
        assertEquals("show ", t1.completedLine)

        val t2 = cli.tabComplete("show ip int")
        assertTrue(t2.changed)
        assertEquals("show ip interface ", t2.completedLine)

        // Ambiguous `show i` -> unchanged + beep
        val amb = cli.tabComplete("show i")
        assertFalse(amb.changed)
        assertTrue(amb.beep)
        assertEquals("show i", amb.completedLine)

        // Pipe filter Tab completion
        val pipeTab = cli.tabComplete("show run | sec")
        assertTrue(pipeTab.changed)
        assertEquals("show run | section ", pipeTab.completedLine)

        // Config mode `no` + interface completion
        cli.execute("conf t")
        val ifaceTab = cli.tabComplete("interface fa0/1")
        assertTrue(ifaceTab.changed)
        assertEquals("interface FastEthernet0/1 ", ifaceTab.completedLine)

        cli.execute("int fa0/1")
        val noShutTab = cli.tabComplete("no sh")
        assertTrue(noShutTab.changed)
        assertEquals("no shutdown ", noShutTab.completedLine)
    }

    @Test
    fun `Command history supports Up and Down navigation while preserving draft line`() {
        val router = RouterDevice(DeviceId("R1"), hostname = "Router", macGenerator = MacAddressGenerator())
        val cli = router.cli

        cli.execute("enable")
        cli.execute("show version")
        cli.execute("show ip interface brief")

        // User starts typing a draft, then presses Up/Up/Down/Down
        assertEquals("show ip interface brief", cli.historyUp("sh run"))
        assertEquals("show version", cli.historyUp("show ip interface brief"))
        assertEquals("enable", cli.historyUp("show version"))
        assertEquals("show version", cli.historyDown("enable"))
        assertEquals("show ip interface brief", cli.historyDown("show version"))
        assertEquals("sh run", cli.historyDown("show ip interface brief"))

        val showHist = cli.execute("show history")
        assertTrue(showHist.output.contains("show version"))
        assertTrue(showHist.output.contains("show ip interface brief"))
    }
}
