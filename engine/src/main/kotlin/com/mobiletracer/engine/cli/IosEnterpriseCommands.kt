package com.mobiletracer.engine.cli

import com.mobiletracer.engine.device.FirewallDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.l2.VlanListParser
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddress
import com.mobiletracer.engine.model.VlanId
import com.mobiletracer.engine.physical.NetworkInterface

/**
 * Enterprise Cisco IOS / IOS-XE / ASA CLI extensions:
 * - `show interfaces status`, `show logging`, `show inventory`
 * - `show ip dhcp snooping binding`, `show ip arp inspection`
 * - `show nameif`, `show conn` (Cisco ASA 5506-X)
 * - `ip dhcp snooping`, `ip dhcp snooping vlan`, `ip dhcp snooping trust`, `ip dhcp snooping binding`
 * - `ip arp inspection vlan`, `ip arp inspection trust`, `ip verify source`
 * - `mtu <68-9216>` on interfaces
 * - `nameif <zone>` and `security-level <0-100>` on Cisco ASA interfaces
 */
object IosEnterpriseCommands {

    fun addShowCommands(showNode: CommandNode) {
        // `show interfaces status`
        showNode.keyword(name = "interfaces", help = "Interface status and configuration") {
            keyword(
                name = "status",
                help = "Show interface line status",
                allowPipe = true,
                executor = { ctx ->
                    CliActionResult(output = ctx.device.formatShowInterfacesStatus())
                }
            )
        }

        // `show logging`
        showNode.keyword(
            name = "logging",
            help = "Show the contents of logging buffers",
            allowPipe = true,
            executor = { ctx -> CliActionResult(output = ctx.device.formatShowLogging()) }
        )

        // `show inventory`
        showNode.keyword(
            name = "inventory",
            help = "Show the physical inventory",
            allowPipe = true,
            executor = { ctx -> CliActionResult(output = ctx.device.formatShowInventory()) }
        )

        // `show ip dhcp snooping binding` & `show ip arp inspection`
        showNode.keyword(name = "ip", help = "IP information") {
            keyword(name = "dhcp", help = "Show items in the DHCP database") {
                keyword(name = "snooping", help = "DHCP snooping") {
                    keyword(
                        name = "binding",
                        help = "DHCP snooping bindings",
                        allowPipe = true,
                        executor = { ctx ->
                            val sw = ctx.device as? SwitchDevice
                                ?: return@keyword CliActionResult("% DHCP snooping is only supported on Catalyst switches.", isError = true)
                            CliActionResult(output = sw.l2Security.formatShowDhcpSnoopingBindings())
                        }
                    )
                }
            }
            keyword(name = "arp", help = "IP ARP table and inspection") {
                keyword(
                    name = "inspection",
                    help = "Dynamic ARP Inspection status",
                    allowPipe = true,
                    executor = { ctx ->
                        val sw = ctx.device as? SwitchDevice
                            ?: return@keyword CliActionResult("% Dynamic ARP Inspection is only supported on Catalyst switches.", isError = true)
                        CliActionResult(output = sw.l2Security.formatShowDaiSummary())
                    }
                )
            }
        }

        // Cisco ASA 5506-X `show nameif` & `show conn`
        showNode.keyword(
            name = "nameif",
            help = "Show ASA interface security zones",
            allowPipe = true,
            executor = { ctx ->
                val fw = ctx.device as? FirewallDevice
                    ?: return@keyword CliActionResult("% 'show nameif' is only supported on Cisco ASA firewalls.", isError = true)
                CliActionResult(output = fw.formatShowNameif())
            }
        )
        showNode.keyword(
            name = "conn",
            help = "Show ASA active stateful connections",
            allowPipe = true,
            executor = { ctx ->
                val fw = ctx.device as? FirewallDevice
                    ?: return@keyword CliActionResult("% 'show conn' is only supported on Cisco ASA firewalls.", isError = true)
                CliActionResult(output = fw.formatShowConn())
            }
        )
    }

    fun addGlobalConfigCommands(root: CommandNode) {
        root.keyword(name = "ip", help = "Global IP configuration subcommands", negatable = true) {
            keyword(name = "dhcp", help = "Configure DHCP server, relay and snooping parameters", negatable = true) {
                keyword(
                    name = "snooping",
                    help = "DHCP Snooping",
                    negatable = true,
                    executor = { ctx ->
                        val sw = ctx.device as? SwitchDevice
                            ?: return@keyword CliActionResult("% DHCP snooping requires a Catalyst switch.", isError = true)
                        sw.l2Security.dhcpSnoopingEnabled = true
                        CliActionResult()
                    },
                    negateExecutor = { ctx ->
                        val sw = ctx.device as? SwitchDevice
                            ?: return@keyword CliActionResult("% DHCP snooping requires a Catalyst switch.", isError = true)
                        sw.l2Security.dhcpSnoopingEnabled = false
                        CliActionResult()
                    }
                ) {
                    keyword(name = "vlan", help = "DHCP Snooping VLAN", negatable = true) {
                        arg(
                            matcher = CliMatcher.WordArg("vlanList", helpText = "VLAN number or range (e.g. 10,20 or 10-30)"),
                            negatable = true,
                            executor = { ctx ->
                                val sw = ctx.device as? SwitchDevice
                                    ?: return@arg CliActionResult("% DHCP snooping requires a Catalyst switch.", isError = true)
                                val parsed = VlanListParser.parse(ctx.getString("vlanList"))
                                    ?: return@arg CliActionResult("% Invalid VLAN list '${ctx.getString("vlanList")}'.", isError = true)
                                sw.l2Security.dhcpSnoopingVlans.addAll(parsed)
                                CliActionResult()
                            },
                            negateExecutor = { ctx ->
                                val sw = ctx.device as? SwitchDevice
                                    ?: return@arg CliActionResult("% DHCP snooping requires a Catalyst switch.", isError = true)
                                val parsed = VlanListParser.parse(ctx.getString("vlanList"))
                                    ?: return@arg CliActionResult("% Invalid VLAN list.", isError = true)
                                sw.l2Security.dhcpSnoopingVlans.removeAll(parsed)
                                CliActionResult()
                            }
                        )
                    }
                }
            }
            keyword(name = "arp", help = "Global ARP configuration", negatable = true) {
                keyword(name = "inspection", help = "Dynamic ARP Inspection (DAI)", negatable = true) {
                    keyword(name = "vlan", help = "Enable/Disable ARP Inspection on VLANs", negatable = true) {
                        arg(
                            matcher = CliMatcher.WordArg("vlanList", helpText = "VLAN number or range"),
                            negatable = true,
                            executor = { ctx ->
                                val sw = ctx.device as? SwitchDevice
                                    ?: return@arg CliActionResult("% Dynamic ARP Inspection requires a Catalyst switch.", isError = true)
                                val parsed = VlanListParser.parse(ctx.getString("vlanList"))
                                    ?: return@arg CliActionResult("% Invalid VLAN list.", isError = true)
                                sw.l2Security.daiEnabledVlans.addAll(parsed)
                                CliActionResult()
                            },
                            negateExecutor = { ctx ->
                                val sw = ctx.device as? SwitchDevice
                                    ?: return@arg CliActionResult("% Dynamic ARP Inspection requires a Catalyst switch.", isError = true)
                                val parsed = VlanListParser.parse(ctx.getString("vlanList"))
                                    ?: return@arg CliActionResult("% Invalid VLAN list.", isError = true)
                                sw.l2Security.daiEnabledVlans.removeAll(parsed)
                                CliActionResult()
                            }
                        )
                    }
                }
            }
        }
    }

    fun addInterfaceConfigCommands(
        root: CommandNode,
        forEachTargetInterface: (CliCommandContext, (NetworkInterface) -> Unit) -> Unit
    ) {
        // `mtu <68-9216>` / `no mtu`
        root.keyword(
            name = "mtu",
            help = "Set the interface Maximum Transmission Unit (MTU)",
            negatable = true,
            negateExecutor = { ctx ->
                forEachTargetInterface(ctx) { it.mtuBytes = 1500 }
                CliActionResult()
            }
        ) {
            arg(
                matcher = CliMatcher.IntRangeArg("bytes", 68, 9216, helpText = "MTU size in bytes"),
                executor = { ctx ->
                    val mtu = ctx.getInt("bytes")
                    forEachTargetInterface(ctx) { it.mtuBytes = mtu }
                    CliActionResult()
                }
            )
        }

        // `ip dhcp snooping trust`, `ip arp inspection trust`, `ip verify source`
        root.keyword(name = "ip", help = "Interface Internet Protocol config commands", negatable = true) {
            keyword(name = "dhcp", help = "Configure DHCP parameters for this interface", negatable = true) {
                keyword(name = "snooping", help = "DHCP Snooping", negatable = true) {
                    keyword(
                        name = "trust",
                        help = "DHCP Snooping trust config",
                        negatable = true,
                        executor = { ctx ->
                            val sw = ctx.device as? SwitchDevice
                                ?: return@keyword CliActionResult("% DHCP snooping requires a Catalyst switch.", isError = true)
                            forEachTargetInterface(ctx) { sw.l2Security.dhcpSnoopingTrustedPorts.add(it.name) }
                            CliActionResult()
                        },
                        negateExecutor = { ctx ->
                            val sw = ctx.device as? SwitchDevice
                                ?: return@keyword CliActionResult("% DHCP snooping requires a Catalyst switch.", isError = true)
                            forEachTargetInterface(ctx) { sw.l2Security.dhcpSnoopingTrustedPorts.remove(it.name) }
                            CliActionResult()
                        }
                    )
                }
            }
            keyword(name = "arp", help = "Configure ARP parameters", negatable = true) {
                keyword(name = "inspection", help = "Dynamic ARP Inspection", negatable = true) {
                    keyword(
                        name = "trust",
                        help = "Configure Trust state for DAI",
                        negatable = true,
                        executor = { ctx ->
                            val sw = ctx.device as? SwitchDevice
                                ?: return@keyword CliActionResult("% DAI requires a Catalyst switch.", isError = true)
                            forEachTargetInterface(ctx) { sw.l2Security.daiTrustedPorts.add(it.name) }
                            CliActionResult()
                        },
                        negateExecutor = { ctx ->
                            val sw = ctx.device as? SwitchDevice
                                ?: return@keyword CliActionResult("% DAI requires a Catalyst switch.", isError = true)
                            forEachTargetInterface(ctx) { sw.l2Security.daiTrustedPorts.remove(it.name) }
                            CliActionResult()
                        }
                    )
                }
            }
            keyword(name = "verify", help = "IP Source Guard verification", negatable = true) {
                keyword(
                    name = "source",
                    help = "Enable IP Source Guard on this switchport",
                    negatable = true,
                    executor = { ctx ->
                        val sw = ctx.device as? SwitchDevice
                            ?: return@keyword CliActionResult("% IP Source Guard requires a Catalyst switch.", isError = true)
                        forEachTargetInterface(ctx) { sw.l2Security.ipSourceGuardPorts.add(it.name) }
                        CliActionResult()
                    },
                    negateExecutor = { ctx ->
                        val sw = ctx.device as? SwitchDevice
                            ?: return@keyword CliActionResult("% IP Source Guard requires a Catalyst switch.", isError = true)
                        forEachTargetInterface(ctx) { sw.l2Security.ipSourceGuardPorts.remove(it.name) }
                        CliActionResult()
                    }
                )
            }
        }

        // Cisco ASA 5506-X `nameif <zone>` & `security-level <0-100>`
        root.keyword(name = "nameif", help = "Assign Cisco ASA security zone name", negatable = true) {
            arg(
                matcher = CliMatcher.WordArg("zone", helpText = "Zone name (e.g. inside, outside, dmz)"),
                executor = { ctx ->
                    val fw = ctx.device as? FirewallDevice
                        ?: return@arg CliActionResult("% 'nameif' is only supported on Cisco ASA firewalls.", isError = true)
                    val z = ctx.getString("zone").lowercase()
                    forEachTargetInterface(ctx) {
                        it.zoneName = z
                        if (z == "inside" && it.securityLevel == 0) it.securityLevel = 100
                        if (z == "outside") it.securityLevel = 0
                    }
                    CliActionResult()
                }
            )
        }
        root.keyword(name = "security-level", help = "Assign Cisco ASA security level (0-100)") {
            arg(
                matcher = CliMatcher.IntRangeArg("level", 0, 100, helpText = "Security level 0 (untrusted) to 100 (trusted)"),
                executor = { ctx ->
                    if (ctx.device !is FirewallDevice) {
                        return@arg CliActionResult("% 'security-level' is only supported on Cisco ASA firewalls.", isError = true)
                    }
                    val lvl = ctx.getInt("level")
                    forEachTargetInterface(ctx) { it.securityLevel = lvl }
                    CliActionResult()
                }
            )
        }
    }
}
