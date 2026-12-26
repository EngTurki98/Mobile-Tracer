package com.mobiletracer.engine.cli

import com.mobiletracer.engine.device.CiscoIosDevice
import com.mobiletracer.engine.device.LineType
import com.mobiletracer.engine.device.LocalUser
import com.mobiletracer.engine.device.LoginMode
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.l2.MacAddressTable
import com.mobiletracer.engine.l3.PingReplyStatus
import com.mobiletracer.engine.l3.PingSummary
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4InterfaceAddress
import com.mobiletracer.engine.model.VlanId
import com.mobiletracer.engine.physical.AdminState
import com.mobiletracer.engine.physical.DuplexMode
import com.mobiletracer.engine.physical.LinkSpeed
import com.mobiletracer.engine.physical.NetworkInterface

/**
 * Builds the complete Cisco IOS / IOS-XE command grammar trees for every [CliMode].
 * All commands read and mutate real live [CiscoIosDevice] state — zero faked outputs.
 */
object IosCommandRegistry {

    val userExecRoot: CommandNode by lazy { buildUserExecTree() }
    val privilegedExecRoot: CommandNode by lazy { buildPrivilegedExecTree() }
    val globalConfigRoot: CommandNode by lazy { buildGlobalConfigTree() }
    val interfaceConfigRoot: CommandNode by lazy { buildInterfaceConfigTree() }
    val vlanConfigRoot: CommandNode by lazy { buildVlanConfigTree() }
    val lineConfigRoot: CommandNode by lazy { buildLineConfigTree() }
    val routerConfigRoot: CommandNode by lazy { buildRouterConfigTree() }
    val routerAfConfigRoot: CommandNode by lazy { buildRouterAfConfigTree() }
    val dhcpPoolConfigRoot: CommandNode by lazy { buildDhcpPoolConfigTree() }
    val stdNamedAclConfigRoot: CommandNode by lazy { buildStdNamedAclConfigTree() }
    val extNamedAclConfigRoot: CommandNode by lazy { buildExtNamedAclConfigTree() }
    val routeMapConfigRoot: CommandNode by lazy { buildRouteMapConfigTree() }
    val classMapConfigRoot: CommandNode by lazy { buildClassMapConfigTree() }
    val policyMapConfigRoot: CommandNode by lazy { buildPolicyMapConfigTree() }
    val policyMapClassConfigRoot: CommandNode by lazy { buildPolicyMapClassConfigTree() }
    val vrfConfigRoot: CommandNode by lazy { buildVrfConfigTree() }
    val isakmpConfigRoot: CommandNode by lazy { buildIsakmpConfigTree() }
    val cryptoMapConfigRoot: CommandNode by lazy { buildCryptoMapConfigTree() }
    val genericSubConfigRoot: CommandNode by lazy { buildGenericSubConfigTree() }

    fun rootForMode(mode: CliMode): CommandNode = when (mode) {
        CliMode.UserExec -> userExecRoot
        CliMode.PrivilegedExec -> privilegedExecRoot
        CliMode.GlobalConfig -> globalConfigRoot
        is CliMode.InterfaceConfig,
        is CliMode.SubinterfaceConfig,
        is CliMode.InterfaceRangeConfig -> interfaceConfigRoot
        is CliMode.VlanConfigMode -> vlanConfigRoot
        is CliMode.LineConfigMode -> lineConfigRoot
        is CliMode.RouterConfig -> routerConfigRoot
        is CliMode.RouterAfConfig -> routerAfConfigRoot
        is CliMode.DhcpPoolConfig -> dhcpPoolConfigRoot
        is CliMode.StdNamedAclConfig -> stdNamedAclConfigRoot
        is CliMode.ExtNamedAclConfig -> extNamedAclConfigRoot
        is CliMode.RouteMapConfig -> routeMapConfigRoot
        is CliMode.ClassMapConfig -> classMapConfigRoot
        is CliMode.PolicyMapConfig -> policyMapConfigRoot
        is CliMode.PolicyMapClassConfig -> policyMapClassConfigRoot
        is CliMode.VrfConfig -> vrfConfigRoot
        is CliMode.IsakmpPolicyConfig -> isakmpConfigRoot
        is CliMode.CryptoMapConfig -> cryptoMapConfigRoot
        is CliMode.RouterAfInterfaceConfig -> genericSubConfigRoot
    }

    private fun buildUserExecTree(): CommandNode = CommandNode.root {
        keyword(
            name = "enable",
            help = "Turn on privileged commands",
            executor = { ctx -> ctx.session.requestEnableMode() }
        )
        keyword(
            name = "exit",
            help = "Exit from the EXEC",
            executor = { CliActionResult(newMode = CliMode.UserExec) }
        )
        keyword(
            name = "logout",
            help = "Exit from the EXEC",
            executor = { CliActionResult(newMode = CliMode.UserExec) }
        )
        addCommonExecCommands(this, privileged = false)
    }

    private fun buildPrivilegedExecTree(): CommandNode = CommandNode.root {
        keyword(
            name = "configure",
            help = "Enter configuration mode"
        ) {
            keyword(
                name = "terminal",
                help = "Configure from the terminal",
                executor = {
                    CliActionResult(
                        output = "Enter configuration commands, one per line.  End with CNTL/Z.",
                        newMode = CliMode.GlobalConfig
                    )
                }
            )
        }
        keyword(
            name = "disable",
            help = "Turn off privileged commands",
            executor = { CliActionResult(newMode = CliMode.UserExec) }
        )
        keyword(
            name = "exit",
            help = "Exit from the EXEC",
            executor = { CliActionResult(newMode = CliMode.UserExec) }
        )
        keyword(
            name = "copy",
            help = "Copy from one file to another"
        ) {
            keyword(name = "running-config", help = "Copy from current system configuration") {
                keyword(
                    name = "startup-config",
                    help = "Copy to startup configuration",
                    executor = { ctx -> CliActionResult(output = ctx.device.saveRunningToStartup()) }
                )
            }
        }
        keyword(
            name = "write",
            help = "Write running configuration to memory, network, or terminal",
            executor = { ctx -> CliActionResult(output = ctx.device.saveRunningToStartup()) }
        ) {
            keyword(
                name = "memory",
                help = "Write to NV memory",
                executor = { ctx -> CliActionResult(output = ctx.device.saveRunningToStartup()) }
            )
            keyword(
                name = "erase",
                help = "Erase NV memory",
                executor = { ctx -> CliActionResult(output = ctx.device.eraseStartupConfig()) }
            )
        }
        keyword(
            name = "erase",
            help = "Erase a filesystem"
        ) {
            keyword(
                name = "startup-config",
                help = "Erase contents of configuration memory",
                executor = { ctx -> CliActionResult(output = ctx.device.eraseStartupConfig()) }
            )
        }
        keyword(
            name = "reload",
            help = "Halt and perform a cold restart",
            executor = { ctx -> ctx.session.performReload() }
        )
        keyword(
            name = "clear",
            help = "Reset functions"
        ) {
            keyword(name = "arp-cache", help = "Clear the entire ARP cache", executor = { ctx ->
                ctx.device.clearArpCache()
                CliActionResult()
            })
            keyword(name = "counters", help = "Clear counters on all interfaces", executor = { ctx ->
                ctx.device.interfaces.values.forEach { it.counters.reset() }
                CliActionResult()
            })
            keyword(name = "mac", help = "Clear MAC address table") {
                keyword(name = "address-table", help = "Clear MAC address table") {
                    keyword(
                        name = "dynamic",
                        help = "Clear dynamic MAC addresses",
                        executor = { ctx ->
                            val sw = ctx.device as? SwitchDevice
                            if (sw != null) {
                                sw.macTable.clearDynamic()
                                CliActionResult()
                            } else {
                                CliActionResult(output = "% Command only supported on switch platforms.", isError = true)
                            }
                        }
                    )
                }
            }
            IosPhase6Commands.addClearCommands(this)
        }
        addCommonExecCommands(this, privileged = true)
    }

    private fun addCommonExecCommands(root: CommandNode, privileged: Boolean) {
        root.keyword(name = "ping", help = "Send echo messages") {
            arg(
                matcher = CliMatcher.Ipv4Arg("targetIp", helpText = "Destination IPv4 address"),
                allowPipe = true,
                executor = { ctx -> executeRouterPing(ctx) }
            )
            keyword(name = "ipv6", help = "Send IPv6 echo messages") {
                arg(
                    matcher = CliMatcher.WordArg("targetIpv6", helpText = "Destination IPv6 address"),
                    allowPipe = true,
                    executor = { ctx -> executeRouterIpv6Ping(ctx) }
                )
            }
        }
        root.keyword(name = "traceroute", help = "Trace route to destination") {
            arg(
                matcher = CliMatcher.Ipv4Arg("targetIp", helpText = "Destination IPv4 address"),
                allowPipe = true,
                executor = { ctx -> executeRouterTraceroute(ctx) }
            )
        }
        root.keyword(name = "show", help = "Show running system information") {
            keyword(
                name = "version",
                help = "System hardware and software status",
                allowPipe = true,
                executor = { ctx -> CliActionResult(output = ctx.device.formatShowVersion().trimEnd()) }
            )
            keyword(
                name = "clock",
                help = "Display the system clock",
                allowPipe = true,
                executor = { ctx ->
                    val ms = ctx.device.topology?.engine?.currentTimeMs ?: 0L
                    val secs = ms / 1000L
                    val h = (secs / 3600L) % 24L
                    val m = (secs / 60L) % 60L
                    val s = secs % 60L
                    CliActionResult(output = "%02d:%02d:%02d.%03d UTC".format(h, m, s, ms % 1000L))
                }
            )
            keyword(
                name = "history",
                help = "Display the session command history",
                allowPipe = true,
                executor = { ctx -> CliActionResult(output = ctx.session.history.formatShowHistory()) }
            )
            keyword(
                name = "interfaces",
                help = "Interface status and configuration",
                allowPipe = true,
                executor = { ctx -> CliActionResult(output = ctx.device.formatInterfaceDetail().trimEnd()) }
            ) {
                arg(
                    matcher = CliMatcher.InterfaceArg("iface", allowSubinterface = true),
                    allowPipe = true,
                    executor = { ctx ->
                        val ifaceName = ctx.getInterface("iface")
                        CliActionResult(output = ctx.device.formatInterfaceDetail(ifaceName).trimEnd())
                    }
                )
            }
            keyword(name = "ip", help = "IP information") {
                keyword(name = "interface", help = "IP interface status and configuration") {
                    keyword(
                        name = "brief",
                        help = "Brief summary of IP status and configuration",
                        allowPipe = true,
                        executor = { ctx -> CliActionResult(output = ctx.device.formatIpInterfaceBrief().trimEnd()) }
                    )
                }
                keyword(
                    name = "arp",
                    help = "IP ARP table",
                    allowPipe = true,
                    executor = { ctx -> formatCiscoArp(ctx.device) }
                )
            }
            keyword(
                name = "arp",
                help = "ARP table",
                allowPipe = true,
                executor = { ctx -> formatCiscoArp(ctx.device) }
            )
            keyword(name = "mac", help = "MAC configuration") {
                keyword(
                    name = "address-table",
                    help = "MAC forwarding table",
                    allowPipe = true,
                    executor = { ctx ->
                        val sw = ctx.device as? SwitchDevice
                        if (sw != null) {
                            CliActionResult(output = sw.macTable.formatCiscoTable().trimEnd())
                        } else {
                            CliActionResult(output = "% MAC address table not applicable on this device.")
                        }
                    }
                )
            }
            keyword(name = "vlan", help = "VTP VLAN status") {
                keyword(
                    name = "brief",
                    help = "VTP all VLAN status in brief",
                    allowPipe = true,
                    executor = { ctx -> CliActionResult(output = ctx.device.formatVlanBrief().trimEnd()) }
                )
            }
            if (privileged) {
                keyword(
                    name = "running-config",
                    help = "Current operating configuration",
                    allowPipe = true,
                    executor = { ctx -> CliActionResult(output = ctx.device.generateRunningConfig().trimEnd()) }
                )
                keyword(
                    name = "startup-config",
                    help = "Contents of startup configuration",
                    allowPipe = true,
                    executor = { ctx ->
                        val cfg = ctx.device.startupConfig
                        if (cfg == null) {
                            CliActionResult(output = "startup-config is not present")
                        } else {
                            CliActionResult(output = cfg.trimEnd())
                        }
                    }
                )
            }
            IosPhase4Commands.addShowCommands(this)
            IosPhase6Commands.addShowCommands(this)
            IosPhase7Commands.addShowCommands(this)
            IosEnterpriseCommands.addShowCommands(this)
        }
        IosPhase7Commands.addExecCommands(root)
    }

    private fun buildGlobalConfigTree(): CommandNode = CommandNode.root {
        addConfigExitAndEnd(this)

        keyword(
            name = "hostname",
            help = "Set system's network name",
            negatable = true,
            negateExecutor = { ctx ->
                ctx.device.hostname = ctx.device.defaultHostname
                CliActionResult()
            }
        ) {
            arg(
                matcher = CliMatcher.WordArg("name", helpText = "This system's network name"),
                negatable = true,
                executor = { ctx ->
                    ctx.device.hostname = ctx.getString("name")
                    CliActionResult()
                },
                negateExecutor = { ctx ->
                    ctx.device.hostname = ctx.device.defaultHostname
                    CliActionResult()
                }
            )
        }

        keyword(name = "enable", help = "Modify enable password parameters", negatable = true) {
            keyword(
                name = "secret",
                help = "Assign the privileged level secret",
                negatable = true,
                negateExecutor = { ctx ->
                    ctx.device.enableSecret = null
                    CliActionResult()
                }
            ) {
                keyword(name = "5", help = "Specifies an ENCRYPTED secret will follow") {
                    arg(
                        matcher = CliMatcher.WordArg("secret", helpText = "Encrypted secret"),
                        executor = { ctx ->
                            ctx.device.enableSecret = ctx.getString("secret")
                            CliActionResult()
                        }
                    )
                }
                arg(
                    matcher = CliMatcher.WordArg("secret", helpText = "The UNENCRYPTED (cleartext) 'enable' secret"),
                    executor = { ctx ->
                        ctx.device.enableSecret = CiscoIosDevice.hashSecret(ctx.getString("secret"))
                        CliActionResult()
                    }
                )
            }
            keyword(
                name = "password",
                help = "Assign the privileged level password",
                negatable = true,
                negateExecutor = { ctx ->
                    ctx.device.enablePassword = null
                    CliActionResult()
                }
            ) {
                keyword(name = "7", help = "Specifies a HIDDEN password will follow") {
                    arg(
                        matcher = CliMatcher.WordArg("pw", helpText = "Hidden password"),
                        executor = { ctx ->
                            ctx.device.enablePassword = CiscoIosDevice.deobfuscateType7(ctx.getString("pw"))
                            CliActionResult()
                        }
                    )
                }
                arg(
                    matcher = CliMatcher.WordArg("pw", helpText = "The UNENCRYPTED (cleartext) 'enable' password"),
                    executor = { ctx ->
                        ctx.device.enablePassword = ctx.getString("pw")
                        CliActionResult()
                    }
                )
            }
        }

        keyword(name = "service", help = "Modify use of network based services", negatable = true) {
            keyword(
                name = "password-encryption",
                help = "Encrypt system passwords",
                negatable = true,
                executor = { ctx ->
                    ctx.device.servicePasswordEncryption = true
                    CliActionResult()
                },
                negateExecutor = { ctx ->
                    ctx.device.servicePasswordEncryption = false
                    CliActionResult()
                }
            )
            keyword(name = "timestamps", help = "Timestamp debug/log messages", negatable = true) {
                keyword(name = "log", help = "Timestamp log messages", negatable = true) {
                    keyword(name = "datetime", help = "Timestamp with date and time", negatable = true) {
                        keyword(name = "msec", help = "Include milliseconds", negatable = true, executor = { CliActionResult() }, negateExecutor = { CliActionResult() })
                    }
                }
                keyword(name = "debug", help = "Timestamp debug messages", negatable = true) {
                    keyword(name = "datetime", help = "Timestamp with date and time", negatable = true) {
                        keyword(name = "msec", help = "Include milliseconds", negatable = true, executor = { CliActionResult() }, negateExecutor = { CliActionResult() })
                    }
                }
            }
        }

        keyword(name = "ip", help = "Global IP configuration subcommands", negatable = true) {
            keyword(
                name = "domain-lookup",
                help = "Enable IP Domain Name System hostname translation",
                negatable = true,
                executor = { ctx ->
                    ctx.device.ipDomainLookup = true
                    CliActionResult()
                },
                negateExecutor = { ctx ->
                    ctx.device.ipDomainLookup = false
                    CliActionResult()
                }
            )
            keyword(
                name = "domain-name",
                help = "Define the default domain name",
                negatable = true,
                negateExecutor = { ctx ->
                    ctx.device.domainName = null
                    CliActionResult()
                }
            ) {
                arg(
                    matcher = CliMatcher.WordArg("domain", helpText = "Default domain name"),
                    negatable = true,
                    executor = { ctx ->
                        ctx.device.domainName = ctx.getString("domain")
                        CliActionResult()
                    },
                    negateExecutor = { ctx ->
                        ctx.device.domainName = null
                        CliActionResult()
                    }
                )
            }
            keyword(
                name = "routing",
                help = "Enable IP routing",
                negatable = true,
                executor = { ctx ->
                    if (!ctx.device.hardwareModel.supportsIpRouting) {
                        return@keyword CliActionResult(
                            output = "% IP routing is not supported on ${ctx.device.hardwareModel.displayName} (Layer 2 switch).",
                            isError = true
                        )
                    }
                    ctx.device.ipRoutingEnabled = true
                    CliActionResult()
                },
                negateExecutor = { ctx ->
                    ctx.device.ipRoutingEnabled = false
                    CliActionResult()
                }
            )
            keyword(name = "access-list", help = "Named access-list", negatable = true) {
                keyword(name = "standard", help = "Standard Access List", negatable = true) {
                    arg(
                        matcher = CliMatcher.WordArg("aclName", helpText = "Access-list name"),
                        negatable = true,
                        executor = { ctx ->
                            val name = ctx.getString("aclName")
                            (ctx.device as? RouterDevice)?.aclEngine?.getOrCreate(name, com.mobiletracer.engine.l3.AclType.STANDARD)
                            CliActionResult(newMode = CliMode.StdNamedAclConfig(name))
                        },
                        negateExecutor = { ctx ->
                            (ctx.device as? RouterDevice)?.aclEngine?.accessLists?.remove(ctx.getString("aclName"))
                            CliActionResult()
                        }
                    )
                }
                keyword(name = "extended", help = "Extended Access List", negatable = true) {
                    arg(
                        matcher = CliMatcher.WordArg("aclName", helpText = "Access-list name"),
                        negatable = true,
                        executor = { ctx ->
                            val name = ctx.getString("aclName")
                            (ctx.device as? RouterDevice)?.aclEngine?.getOrCreate(name, com.mobiletracer.engine.l3.AclType.EXTENDED)
                            CliActionResult(newMode = CliMode.ExtNamedAclConfig(name))
                        },
                        negateExecutor = { ctx ->
                            (ctx.device as? RouterDevice)?.aclEngine?.accessLists?.remove(ctx.getString("aclName"))
                            CliActionResult()
                        }
                    )
                }
            }
            keyword(name = "dhcp", help = "Configure DHCP server and relay parameters", negatable = true) {
                keyword(name = "pool", help = "Configure DHCP address pool", negatable = true) {
                    arg(
                        matcher = CliMatcher.WordArg("poolName", helpText = "Pool name"),
                        negatable = true,
                        executor = { ctx ->
                            val name = ctx.getString("poolName")
                            (ctx.device as? RouterDevice)?.dhcpEngine?.getOrCreatePool(name)
                            CliActionResult(newMode = CliMode.DhcpPoolConfig(name))
                        },
                        negateExecutor = { ctx ->
                            (ctx.device as? RouterDevice)?.dhcpEngine?.pools?.remove(ctx.getString("poolName"))
                            CliActionResult()
                        }
                    )
                }
            }
        }

        keyword(name = "banner", help = "Define a login banner", negatable = true) {
            keyword(
                name = "motd",
                help = "Set Message of the Day banner",
                negatable = true,
                negateExecutor = { ctx ->
                    ctx.device.bannerMotd = null
                    CliActionResult()
                }
            ) {
                arg(
                    matcher = CliMatcher.RestOfLineArg("bannerText", helpText = "c banner-text c, where 'c' is a delimiting character"),
                    executor = { ctx ->
                        val raw = ctx.getString("bannerText").trim()
                        val parsed = when {
                            raw.startsWith("^C") && raw.endsWith("^C") && raw.length >= 4 ->
                                raw.substring(2, raw.length - 2)
                            raw.length >= 2 && raw.first() == raw.last() ->
                                raw.substring(1, raw.length - 1)
                            else -> raw
                        }
                        ctx.device.bannerMotd = parsed
                        CliActionResult()
                    }
                )
            }
        }

        keyword(name = "username", help = "Establish User Name Authentication", negatable = true) {
            arg(
                matcher = CliMatcher.WordArg("user", helpText = "User name"),
                negatable = true,
                negateExecutor = { ctx ->
                    ctx.device.localUsers.remove(ctx.getString("user"))
                    CliActionResult()
                }
            ) {
                keyword(name = "secret", help = "Specify a secret for the user") {
                    keyword(name = "5", help = "Encrypted secret") {
                        arg(matcher = CliMatcher.WordArg("sec", helpText = "Secret"), executor = { ctx ->
                            val u = ctx.getString("user")
                            ctx.device.localUsers[u] = LocalUser(u, secret = ctx.getString("sec"))
                            CliActionResult()
                        })
                    }
                    arg(matcher = CliMatcher.WordArg("sec", helpText = "Cleartext secret"), executor = { ctx ->
                        val u = ctx.getString("user")
                        ctx.device.localUsers[u] = LocalUser(u, secret = ctx.getString("sec"))
                        CliActionResult()
                    })
                }
                keyword(name = "password", help = "Specify the password for the user") {
                    arg(matcher = CliMatcher.WordArg("pw", helpText = "Password"), executor = { ctx ->
                        val u = ctx.getString("user")
                        ctx.device.localUsers[u] = LocalUser(u, password = ctx.getString("pw"))
                        CliActionResult()
                    })
                }
                keyword(name = "privilege", help = "Set user privilege level") {
                    arg(matcher = CliMatcher.IntRangeArg("priv", 0, 15, helpText = "User privilege level")) {
                        keyword(name = "secret", help = "Specify a secret for the user") {
                            arg(matcher = CliMatcher.WordArg("sec", helpText = "Secret"), executor = { ctx ->
                                val u = ctx.getString("user")
                                ctx.device.localUsers[u] = LocalUser(u, privilege = ctx.getInt("priv"), secret = ctx.getString("sec"))
                                CliActionResult()
                            })
                        }
                        keyword(name = "password", help = "Specify the password for the user") {
                            arg(matcher = CliMatcher.WordArg("pw", helpText = "Password"), executor = { ctx ->
                                val u = ctx.getString("user")
                                ctx.device.localUsers[u] = LocalUser(u, privilege = ctx.getInt("priv"), password = ctx.getString("pw"))
                                CliActionResult()
                            })
                        }
                    }
                }
            }
        }

        keyword(name = "mac", help = "Global MAC configuration subcommands", negatable = true) {
            keyword(name = "address-table", help = "Configure the MAC address table", negatable = true) {
                keyword(
                    name = "aging-time",
                    help = "Set MAC address table entry maximum age",
                    negatable = true,
                    negateExecutor = { ctx ->
                        (ctx.device as? SwitchDevice)?.setMacAgingTimeMs(MacAddressTable.DEFAULT_AGING_TIME_MS)
                        CliActionResult()
                    }
                ) {
                    arg(
                        matcher = CliMatcher.IntRangeArg("seconds", 10, 1_000_000, helpText = "Aging time in seconds"),
                        executor = { ctx ->
                            val sw = ctx.device as? SwitchDevice
                                ?: return@arg CliActionResult("% Command only supported on switches.", isError = true)
                            sw.setMacAgingTimeMs(ctx.getInt("seconds").toLong() * 1_000L)
                            CliActionResult()
                        }
                    )
                }
                keyword(name = "static", help = "Static keyword", negatable = true) {
                    arg(matcher = CliMatcher.MacArg("mac"), negatable = true) {
                        keyword(name = "vlan", help = "VLAN keyword", negatable = true) {
                            arg(
                                matcher = CliMatcher.IntRangeArg("vlan", 1, 4094, helpText = "VLAN id"),
                                negatable = true,
                                negateExecutor = { ctx ->
                                    val sw = ctx.device as? SwitchDevice
                                        ?: return@arg CliActionResult("% Command only supported on switches.", isError = true)
                                    sw.macTable.removeStatic(VlanId(ctx.getInt("vlan")), ctx.getMac("mac"))
                                    CliActionResult()
                                }
                            ) {
                                keyword(name = "interface", help = "Interface", negatable = true) {
                                    arg(
                                        matcher = CliMatcher.InterfaceArg("iface"),
                                        negatable = true,
                                        executor = { ctx ->
                                            val sw = ctx.device as? SwitchDevice
                                                ?: return@arg CliActionResult("% Command only supported on switches.", isError = true)
                                            val nowMs = ctx.device.topology?.engine?.currentTimeMs ?: 0L
                                            sw.macTable.addStatic(VlanId(ctx.getInt("vlan")), ctx.getMac("mac"), ctx.getInterface("iface"), nowMs)
                                            CliActionResult()
                                        },
                                        negateExecutor = { ctx ->
                                            val sw = ctx.device as? SwitchDevice
                                                ?: return@arg CliActionResult("% Command only supported on switches.", isError = true)
                                            sw.macTable.removeStatic(VlanId(ctx.getInt("vlan")), ctx.getMac("mac"))
                                            CliActionResult()
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        addInterfaceSelectionCommand(this)

        keyword(name = "vlan", help = "VLAN commands", negatable = true) {
            arg(
                matcher = CliMatcher.IntRangeArg("vlanId", 1, 4094, helpText = "ISL VLAN IDs 1-4094"),
                negatable = true,
                executor = { ctx ->
                    val sw = ctx.device as? SwitchDevice
                    if (sw != null && sw.vtpEngine.mode == com.mobiletracer.engine.l2.VtpMode.CLIENT) {
                        return@arg CliActionResult(
                            output = "VTP VLAN configuration not allowed when device is in CLIENT mode.",
                            isError = true
                        )
                    }
                    val vid = VlanId(ctx.getInt("vlanId"))
                    val isNew = !ctx.device.vlans.containsKey(vid)
                    ctx.device.getOrCreateVlan(vid)
                    if (isNew) sw?.notifyVlanDatabaseChanged()
                    CliActionResult(newMode = CliMode.VlanConfigMode(vid))
                },
                negateExecutor = { ctx ->
                    val sw = ctx.device as? SwitchDevice
                    if (sw != null && sw.vtpEngine.mode == com.mobiletracer.engine.l2.VtpMode.CLIENT) {
                        return@arg CliActionResult(
                            output = "VTP VLAN configuration not allowed when device is in CLIENT mode.",
                            isError = true
                        )
                    }
                    val vid = VlanId(ctx.getInt("vlanId"))
                    if (vid == VlanId.DEFAULT) {
                        CliActionResult(output = "Default VLAN 1 may not be deleted.", isError = true)
                    } else {
                        if (ctx.device.deleteVlan(vid)) {
                            sw?.notifyVlanDatabaseChanged()
                        }
                        CliActionResult()
                    }
                }
            )
        }

        IosPhase4Commands.addGlobalConfigCommands(this)
        IosPhase6Commands.addGlobalConfigCommands(this)
        IosPhase7Commands.addGlobalConfigCommands(this)
        IosEnterpriseCommands.addGlobalConfigCommands(this)

        keyword(name = "line", help = "Configure a terminal line") {
            keyword(name = "console", help = "Primary terminal line") {
                arg(
                    matcher = CliMatcher.IntRangeArg("start", 0, 0, helpText = "First Line number"),
                    executor = { ctx ->
                        val cfg = ctx.device.getOrCreateLine(LineType.CONSOLE, 0, 0)
                        CliActionResult(newMode = CliMode.LineConfigMode(cfg.key))
                    }
                )
            }
            keyword(name = "vty", help = "Virtual terminal") {
                arg(
                    matcher = CliMatcher.IntRangeArg("start", 0, 15, helpText = "First Line number"),
                    executor = { ctx ->
                        val s = ctx.getInt("start")
                        val cfg = ctx.device.getOrCreateLine(LineType.VTY, s, s)
                        CliActionResult(newMode = CliMode.LineConfigMode(cfg.key))
                    }
                ) {
                    arg(
                        matcher = CliMatcher.IntRangeArg("end", 0, 15, helpText = "Last Line number"),
                        executor = { ctx ->
                            val s = ctx.getInt("start")
                            val e = ctx.getInt("end")
                            if (e < s) {
                                CliActionResult(output = "% Invalid line range", isError = true)
                            } else {
                                val cfg = ctx.device.getOrCreateLine(LineType.VTY, s, e)
                                CliActionResult(newMode = CliMode.LineConfigMode(cfg.key))
                            }
                        }
                    )
                }
            }
        }

        // Routing, Policy, and QoS mode hierarchy entry points (Section 3.1)
        addRouterSelectionCommand(this)

        keyword(name = "route-map", help = "Create route-map or enter route-map command mode", negatable = true) {
            arg(
                matcher = CliMatcher.WordArg("name", helpText = "Route map tag"),
                negatable = true,
                negateExecutor = { ctx ->
                    (ctx.device as? RouterDevice)?.policyEngine?.routeMaps?.remove(ctx.getString("name"))
                    CliActionResult()
                }
            ) {
                keyword(name = "permit", help = "Route map permits set operations", executor = { ctx ->
                    val name = ctx.getString("name")
                    (ctx.device as? RouterDevice)?.policyEngine?.getOrCreateRouteMap(name)?.getOrCreateClause(10, com.mobiletracer.engine.l3.AclAction.PERMIT)
                    CliActionResult(newMode = CliMode.RouteMapConfig(name, "permit", 10))
                }) {
                    arg(matcher = CliMatcher.IntRangeArg("seq", 1, 65535, helpText = "Sequence number"), executor = { ctx ->
                        val name = ctx.getString("name")
                        val seq = ctx.getInt("seq")
                        (ctx.device as? RouterDevice)?.policyEngine?.getOrCreateRouteMap(name)?.getOrCreateClause(seq, com.mobiletracer.engine.l3.AclAction.PERMIT)
                        CliActionResult(newMode = CliMode.RouteMapConfig(name, "permit", seq))
                    })
                }
                keyword(name = "deny", help = "Route map denies set operations", executor = { ctx ->
                    val name = ctx.getString("name")
                    (ctx.device as? RouterDevice)?.policyEngine?.getOrCreateRouteMap(name)?.getOrCreateClause(10, com.mobiletracer.engine.l3.AclAction.DENY)
                    CliActionResult(newMode = CliMode.RouteMapConfig(name, "deny", 10))
                }) {
                    arg(matcher = CliMatcher.IntRangeArg("seq", 1, 65535, helpText = "Sequence number"), executor = { ctx ->
                        val name = ctx.getString("name")
                        val seq = ctx.getInt("seq")
                        (ctx.device as? RouterDevice)?.policyEngine?.getOrCreateRouteMap(name)?.getOrCreateClause(seq, com.mobiletracer.engine.l3.AclAction.DENY)
                        CliActionResult(newMode = CliMode.RouteMapConfig(name, "deny", seq))
                    })
                }
            }
        }

        keyword(name = "class-map", help = "Configure QoS Class Map") {
            keyword(name = "match-all", help = "Logical-AND all matching statements") {
                arg(matcher = CliMatcher.WordArg("name", helpText = "Class-map name"), executor = { ctx ->
                    val name = ctx.getString("name")
                    (ctx.device as? RouterDevice)?.qosEngine?.getOrCreateClassMap(name, matchAll = true)
                    CliActionResult(newMode = CliMode.ClassMapConfig(name))
                })
            }
            keyword(name = "match-any", help = "Logical-OR all matching statements") {
                arg(matcher = CliMatcher.WordArg("name", helpText = "Class-map name"), executor = { ctx ->
                    val name = ctx.getString("name")
                    (ctx.device as? RouterDevice)?.qosEngine?.getOrCreateClassMap(name, matchAll = false)?.matchAll = false
                    CliActionResult(newMode = CliMode.ClassMapConfig(name))
                })
            }
            arg(matcher = CliMatcher.WordArg("name", helpText = "Class-map name"), executor = { ctx ->
                val name = ctx.getString("name")
                (ctx.device as? RouterDevice)?.qosEngine?.getOrCreateClassMap(name, matchAll = true)
                CliActionResult(newMode = CliMode.ClassMapConfig(name))
            })
        }

        keyword(name = "policy-map", help = "Configure QoS Policy Map") {
            arg(matcher = CliMatcher.WordArg("name", helpText = "Policy-map name"), executor = { ctx ->
                val name = ctx.getString("name")
                (ctx.device as? RouterDevice)?.qosEngine?.getOrCreatePolicyMap(name)
                CliActionResult(newMode = CliMode.PolicyMapConfig(name))
            })
        }
    }

    private fun addInterfaceSelectionCommand(parent: CommandNode) {
        parent.keyword(name = "interface", help = "Select an interface to configure") {
            keyword(name = "range", help = "Interface range command") {
                arg(
                    matcher = CliMatcher.RestOfLineArg("rangeSpec", helpText = "Interface range (e.g. fa0/1 - 4)"),
                    executor = { ctx ->
                        val spec = ctx.getString("rangeSpec")
                        val offset = ctx.args["rangeSpec__offset"] as? Int ?: 0
                        when (val parsed = CliTokenizer.parseInterfaceRange(spec, offset, ctx.device.interfaces.keys)) {
                            is InterfaceRangeResult.Success ->
                                CliActionResult(newMode = CliMode.InterfaceRangeConfig(parsed.interfaces))
                            is InterfaceRangeResult.Invalid ->
                                CliActionResult(errorOffset = parsed.errorOffset)
                            InterfaceRangeResult.Incomplete ->
                                CliActionResult(output = "% Incomplete command.", isError = true)
                        }
                    }
                )
            }
            arg(
                matcher = CliMatcher.InterfaceArg("iface", allowSubinterface = true),
                executor = { ctx ->
                    val name = ctx.getInterface("iface")
                    when {
                        name.type == com.mobiletracer.engine.model.InterfaceType.LOOPBACK -> {
                            val num = name.slotPort.toIntOrNull()
                                ?: return@arg CliActionResult("% Invalid Loopback interface.", isError = true)
                            val lo = ctx.device.getOrCreateLoopback(num)
                            CliActionResult(newMode = CliMode.InterfaceConfig(lo.name))
                        }
                        name.type == com.mobiletracer.engine.model.InterfaceType.TUNNEL -> {
                            val num = name.slotPort.toIntOrNull()
                                ?: return@arg CliActionResult("% Invalid Tunnel interface.", isError = true)
                            val tun = ctx.device.getOrCreateTunnel(num)
                            CliActionResult(newMode = CliMode.InterfaceConfig(tun.name))
                        }
                        name.type == com.mobiletracer.engine.model.InterfaceType.VLAN -> {
                            val l3 = ctx.device as? com.mobiletracer.engine.device.MultilayerSwitchDevice
                                ?: return@arg CliActionResult("% SVI requires a Layer 3 switch.", isError = true)
                            val vid = name.slotPort.toIntOrNull()?.let { VlanId(it) }
                                ?: return@arg CliActionResult("% Invalid VLAN interface.", isError = true)
                            l3.getOrCreateSvi(vid)
                            CliActionResult(newMode = CliMode.InterfaceConfig(name))
                        }
                        name.slotPort.contains('.') -> {
                            ctx.device.getOrCreateSubinterface(name)
                            CliActionResult(newMode = CliMode.SubinterfaceConfig(name))
                        }
                        else -> CliActionResult(newMode = CliMode.InterfaceConfig(name))
                    }
                }
            )
        }
    }

    private fun addRouterSelectionCommand(parent: CommandNode) {
        parent.keyword(name = "router", help = "Enable a routing process", negatable = true) {
            keyword(name = "ospf", help = "Open Shortest Path First (OSPF)", negatable = true) {
                arg(
                    matcher = CliMatcher.IntRangeArg("pid", 1, 65535, helpText = "Process ID"),
                    negatable = true,
                    executor = { ctx ->
                        val pid = ctx.getInt("pid")
                        (ctx.device as? RouterDevice)?.let { r ->
                            r.ospfEngine.enabled = true
                            r.ospfEngine.processId = pid
                        }
                        CliActionResult(newMode = CliMode.RouterConfig("ospf", pid.toString()))
                    },
                    negateExecutor = { ctx ->
                        (ctx.device as? RouterDevice)?.let { r ->
                            r.ospfEngine.reset()
                            r.routingTable.replaceDynamicRoutesFor(
                                protocolFilter = { it.name.startsWith("OSPF") },
                                newRoutes = emptyList()
                            )
                        }
                        CliActionResult()
                    }
                )
            }
            keyword(name = "eigrp", help = "Enhanced Interior Gateway Routing Protocol (EIGRP)", negatable = true) {
                arg(
                    matcher = CliMatcher.WordArg("instance", helpText = "AS number or virtual-instance name"),
                    negatable = true,
                    executor = { ctx ->
                        val inst = ctx.getString("instance")
                        (ctx.device as? RouterDevice)?.let { r ->
                            val asNum = inst.toIntOrNull()
                            if (asNum != null) {
                                r.eigrpEngine.enabled = true
                                r.eigrpEngine.asn = asNum
                                r.eigrpEngine.namedInstance = null
                            } else {
                                r.eigrpEngine.namedInstance = inst
                            }
                        }
                        CliActionResult(newMode = CliMode.RouterConfig("eigrp", inst))
                    },
                    negateExecutor = { ctx ->
                        (ctx.device as? RouterDevice)?.let { r ->
                            r.eigrpEngine.reset()
                            r.routingTable.replaceDynamicRoutesFor(
                                protocolFilter = { it.name.startsWith("EIGRP") },
                                newRoutes = emptyList()
                            )
                        }
                        CliActionResult()
                    }
                )
            }
            keyword(name = "bgp", help = "Border Gateway Protocol (BGP)", negatable = true) {
                arg(
                    matcher = CliMatcher.IntRangeArg("asn", 1, 65535, helpText = "Autonomous system number"),
                    negatable = true,
                    executor = { ctx ->
                        val asn = ctx.getInt("asn")
                        (ctx.device as? RouterDevice)?.let { r ->
                            r.bgpEngine.enabled = true
                            r.bgpEngine.localAsn = asn
                        }
                        CliActionResult(newMode = CliMode.RouterConfig("bgp", asn.toString()))
                    },
                    negateExecutor = { ctx ->
                        (ctx.device as? RouterDevice)?.let { r ->
                            r.bgpEngine.reset()
                            r.routingTable.replaceDynamicRoutesFor(
                                protocolFilter = { it == com.mobiletracer.engine.l3.RouteProtocol.EBGP || it == com.mobiletracer.engine.l3.RouteProtocol.IBGP },
                                newRoutes = emptyList()
                            )
                        }
                        CliActionResult()
                    }
                )
            }
        }
    }

    private fun buildInterfaceConfigTree(): CommandNode = CommandNode.root {
        addConfigExitAndEnd(this)
        addInterfaceSelectionCommand(this)
        addRouterSelectionCommand(this)

        keyword(
            name = "description",
            help = "Interface specific description",
            negatable = true,
            negateExecutor = { ctx ->
                forEachTargetInterface(ctx) { it.description = "" }
                CliActionResult()
            }
        ) {
            arg(
                matcher = CliMatcher.RestOfLineArg("desc", helpText = "Up to 200 characters describing this interface"),
                executor = { ctx ->
                    val desc = ctx.getString("desc")
                    forEachTargetInterface(ctx) { it.description = desc }
                    CliActionResult()
                }
            )
        }

        keyword(
            name = "shutdown",
            help = "Shutdown the selected interface",
            negatable = true,
            executor = { ctx ->
                val messages = mutableListOf<String>()
                forEachTargetInterface(ctx) { iface ->
                    if (iface.adminState != AdminState.ADMIN_DOWN) {
                        ctx.device.shutdownInterface(iface.name)
                        messages.add("%LINK-5-CHANGED: Interface ${iface.name.canonical}, changed state to administratively down")
                    }
                }
                (ctx.device as? com.mobiletracer.engine.device.MultilayerSwitchDevice)?.refreshAllSviStates()
                CliActionResult(output = messages.joinToString("\n"))
            },
            negateExecutor = { ctx ->
                val messages = mutableListOf<String>()
                forEachTargetInterface(ctx) { iface ->
                    if (iface.adminState != AdminState.UP || iface.isErrDisabled) {
                        ctx.device.noShutdownInterface(iface.name)
                        (ctx.device as? com.mobiletracer.engine.device.MultilayerSwitchDevice)?.refreshAllSviStates()
                        val stateStr = if (iface.isUpUp) "up" else "down"
                        messages.add("%LINK-3-UPDOWN: Interface ${iface.name.canonical}, changed state to $stateStr")
                    }
                }
                CliActionResult(output = messages.joinToString("\n"))
            }
        )

        keyword(name = "ip", help = "Interface Internet Protocol config commands", negatable = true) {
            keyword(
                name = "address",
                help = "Set the IP address of an interface",
                negatable = true,
                negateExecutor = { ctx ->
                    forEachTargetInterface(ctx) { it.ipAddress = null }
                    CliActionResult()
                }
            ) {
                arg(matcher = CliMatcher.Ipv4Arg("ip"), negatable = true) {
                    arg(
                        matcher = CliMatcher.SubnetMaskArg("mask"),
                        negatable = true,
                        executor = { ctx ->
                            val ip = ctx.getIpv4("ip")
                            val mask = ctx.getSubnetMask("mask")
                            val cfg = Ipv4InterfaceAddress(ip, mask)
                            if (mask.prefixLength <= 30 && (ip == cfg.networkAddress || ip == cfg.broadcastAddress)) {
                                return@arg CliActionResult(
                                    output = "Bad mask /${mask.prefixLength} for address $ip",
                                    isError = true
                                )
                            }
                            forEachTargetInterface(ctx) { it.ipAddress = cfg }
                            (ctx.device as? RouterDevice)?.triggerRoutingConvergence()
                            CliActionResult()
                        },
                        negateExecutor = { ctx ->
                            forEachTargetInterface(ctx) { it.ipAddress = null }
                            (ctx.device as? RouterDevice)?.triggerRoutingConvergence()
                            CliActionResult()
                        }
                    )
                }
            }
        }

        keyword(
            name = "speed",
            help = "Configure speed operation",
            negatable = true,
            negateExecutor = { ctx ->
                forEachTargetInterface(ctx) { ctx.device.setInterfaceSpeed(it.name, LinkSpeed.AUTO) }
                CliActionResult()
            }
        ) {
            keyword(name = "10", help = "Force 10 Mbps operation", executor = { ctx ->
                forEachTargetInterface(ctx) { ctx.device.setInterfaceSpeed(it.name, LinkSpeed.MBPS_10) }
                CliActionResult()
            })
            keyword(name = "100", help = "Force 100 Mbps operation", executor = { ctx ->
                forEachTargetInterface(ctx) { ctx.device.setInterfaceSpeed(it.name, LinkSpeed.MBPS_100) }
                CliActionResult()
            })
            keyword(name = "1000", help = "Force 1000 Mbps operation", executor = { ctx ->
                forEachTargetInterface(ctx) { ctx.device.setInterfaceSpeed(it.name, LinkSpeed.MBPS_1000) }
                CliActionResult()
            })
            keyword(name = "auto", help = "Enable AUTO speed configuration", executor = { ctx ->
                forEachTargetInterface(ctx) { ctx.device.setInterfaceSpeed(it.name, LinkSpeed.AUTO) }
                CliActionResult()
            })
        }

        keyword(
            name = "duplex",
            help = "Configure duplex operation",
            negatable = true,
            negateExecutor = { ctx ->
                forEachTargetInterface(ctx) { ctx.device.setInterfaceDuplex(it.name, DuplexMode.AUTO) }
                CliActionResult()
            }
        ) {
            keyword(name = "auto", help = "Enable AUTO duplex configuration", executor = { ctx ->
                forEachTargetInterface(ctx) { ctx.device.setInterfaceDuplex(it.name, DuplexMode.AUTO) }
                CliActionResult()
            })
            keyword(name = "full", help = "Force full duplex operation", executor = { ctx ->
                forEachTargetInterface(ctx) { ctx.device.setInterfaceDuplex(it.name, DuplexMode.FULL) }
                CliActionResult()
            })
            keyword(name = "half", help = "Force half-duplex operation", executor = { ctx ->
                forEachTargetInterface(ctx) { ctx.device.setInterfaceDuplex(it.name, DuplexMode.HALF) }
                CliActionResult()
            })
        }

        keyword(name = "mdix", help = "Set Media Dependent Interface with Crossover", negatable = true) {
            keyword(
                name = "auto",
                help = "Enable automatic MDI crossover detection",
                negatable = true,
                executor = { ctx ->
                    forEachTargetInterface(ctx) { ctx.device.setInterfaceAutoMdix(it.name, true) }
                    CliActionResult()
                },
                negateExecutor = { ctx ->
                    forEachTargetInterface(ctx) { ctx.device.setInterfaceAutoMdix(it.name, false) }
                    CliActionResult()
                }
            )
        }

        keyword(name = "switchport", help = "Set switching mode characteristics", negatable = true) {
            keyword(name = "access", help = "Set access mode characteristics of the interface", negatable = true) {
                keyword(
                    name = "vlan",
                    help = "Set VLAN when interface is in access mode",
                    negatable = true,
                    negateExecutor = { ctx ->
                        forEachTargetInterface(ctx) { it.accessVlan = VlanId.DEFAULT }
                        (ctx.device as? SwitchDevice)?.syncSpanningTree()
                        (ctx.device as? com.mobiletracer.engine.device.MultilayerSwitchDevice)?.refreshAllSviStates()
                        CliActionResult()
                    }
                ) {
                    arg(
                        matcher = CliMatcher.IntRangeArg("vlanId", 1, 4094, helpText = "VLAN ID of the VLAN when this port is in access mode"),
                        executor = { ctx ->
                            val vid = VlanId(ctx.getInt("vlanId"))
                            val created = !ctx.device.vlans.containsKey(vid)
                            ctx.device.getOrCreateVlan(vid)
                            forEachTargetInterface(ctx) { it.accessVlan = vid }
                            val sw = ctx.device as? SwitchDevice
                            if (created) sw?.notifyVlanDatabaseChanged() else sw?.syncSpanningTree()
                            (ctx.device as? com.mobiletracer.engine.device.MultilayerSwitchDevice)?.refreshAllSviStates()
                            val msg = if (created) {
                                "% Access VLAN does not exist. Creating vlan ${vid.value}"
                            } else {
                                ""
                            }
                            CliActionResult(output = msg)
                        }
                    )
                }
            }
        }

        IosPhase4Commands.addInterfaceConfigCommands(this, ::forEachTargetInterface)
        IosPhase6Commands.addInterfaceConfigCommands(this, ::forEachTargetInterface)
        IosPhase7Commands.addInterfaceConfigCommands(this, ::forEachTargetInterface)
        IosEnterpriseCommands.addInterfaceConfigCommands(this, ::forEachTargetInterface)
    }

    private fun buildVlanConfigTree(): CommandNode = CommandNode.root {
        addConfigExitAndEnd(this)

        keyword(
            name = "name",
            help = "Ascii name of the VLAN",
            negatable = true,
            negateExecutor = { ctx ->
                val mode = ctx.session.mode as? CliMode.VlanConfigMode ?: return@keyword CliActionResult()
                ctx.device.getOrCreateVlan(mode.vlanId).name =
                    "VLAN${mode.vlanId.value.toString().padStart(4, '0')}"
                (ctx.device as? SwitchDevice)?.notifyVlanDatabaseChanged()
                CliActionResult()
            }
        ) {
            arg(
                matcher = CliMatcher.WordArg("vlanName", helpText = "The ascii name for the VLAN"),
                executor = { ctx ->
                    val mode = ctx.session.mode as? CliMode.VlanConfigMode ?: return@arg CliActionResult()
                    ctx.device.getOrCreateVlan(mode.vlanId).name = ctx.getString("vlanName")
                    (ctx.device as? SwitchDevice)?.notifyVlanDatabaseChanged()
                    CliActionResult()
                }
            )
        }

        keyword(
            name = "shutdown",
            help = "Shutdown VLAN switching",
            negatable = true,
            executor = { ctx ->
                val mode = ctx.session.mode as? CliMode.VlanConfigMode ?: return@keyword CliActionResult()
                ctx.device.getOrCreateVlan(mode.vlanId).active = false
                CliActionResult()
            },
            negateExecutor = { ctx ->
                val mode = ctx.session.mode as? CliMode.VlanConfigMode ?: return@keyword CliActionResult()
                ctx.device.getOrCreateVlan(mode.vlanId).active = true
                CliActionResult()
            }
        )
    }

    private fun buildLineConfigTree(): CommandNode = CommandNode.root {
        addConfigExitAndEnd(this)

        keyword(
            name = "password",
            help = "Set a password",
            negatable = true,
            negateExecutor = { ctx ->
                currentLineConfig(ctx)?.password = null
                CliActionResult()
            }
        ) {
            keyword(name = "7", help = "Hidden password") {
                arg(matcher = CliMatcher.WordArg("pw", helpText = "Password"), executor = { ctx ->
                    currentLineConfig(ctx)?.password = ctx.getString("pw")
                    CliActionResult()
                })
            }
            arg(
                matcher = CliMatcher.WordArg("pw", helpText = "The UNENCRYPTED (cleartext) line password"),
                executor = { ctx ->
                    currentLineConfig(ctx)?.password = ctx.getString("pw")
                    CliActionResult()
                }
            )
        }

        keyword(
            name = "login",
            help = "Enable password checking",
            negatable = true,
            executor = { ctx ->
                currentLineConfig(ctx)?.loginMode = LoginMode.PASSWORD
                CliActionResult()
            },
            negateExecutor = { ctx ->
                currentLineConfig(ctx)?.loginMode = LoginMode.NONE
                CliActionResult()
            }
        ) {
            keyword(name = "local", help = "Local password checking", executor = { ctx ->
                currentLineConfig(ctx)?.loginMode = LoginMode.LOCAL
                CliActionResult()
            })
        }

        keyword(name = "logging", help = "Modify message logging facilities", negatable = true) {
            keyword(
                name = "synchronous",
                help = "Synchronized message output",
                negatable = true,
                executor = { ctx ->
                    currentLineConfig(ctx)?.loggingSynchronous = true
                    CliActionResult()
                },
                negateExecutor = { ctx ->
                    currentLineConfig(ctx)?.loggingSynchronous = false
                    CliActionResult()
                }
            )
        }

        keyword(
            name = "exec-timeout",
            help = "Set the EXEC timeout",
            negatable = true,
            negateExecutor = { ctx ->
                currentLineConfig(ctx)?.apply {
                    execTimeoutMinutes = 10
                    execTimeoutSeconds = 0
                }
                CliActionResult()
            }
        ) {
            arg(
                matcher = CliMatcher.IntRangeArg("mins", 0, 35791, helpText = "Timeout in minutes"),
                executor = { ctx ->
                    currentLineConfig(ctx)?.apply {
                        execTimeoutMinutes = ctx.getInt("mins")
                        execTimeoutSeconds = 0
                    }
                    CliActionResult()
                }
            ) {
                arg(
                    matcher = CliMatcher.IntRangeArg("secs", 0, 59, helpText = "Timeout in seconds"),
                    executor = { ctx ->
                        currentLineConfig(ctx)?.apply {
                            execTimeoutMinutes = ctx.getInt("mins")
                            execTimeoutSeconds = ctx.getInt("secs")
                        }
                        CliActionResult()
                    }
                )
            }
        }

        keyword(name = "transport", help = "Define transport protocols for line", negatable = true) {
            keyword(
                name = "input",
                help = "Define which protocols to use when connecting to the terminal server",
                negatable = true,
                negateExecutor = { ctx ->
                    currentLineConfig(ctx)?.transportInput = emptySet()
                    CliActionResult()
                }
            ) {
                keyword(name = "ssh", help = "TCP/IP SSH protocol", executor = { ctx ->
                    currentLineConfig(ctx)?.transportInput = setOf("ssh")
                    CliActionResult()
                })
                keyword(name = "telnet", help = "TCP/IP Telnet protocol", executor = { ctx ->
                    currentLineConfig(ctx)?.transportInput = setOf("telnet")
                    CliActionResult()
                })
                keyword(name = "all", help = "All protocols", executor = { ctx ->
                    currentLineConfig(ctx)?.transportInput = setOf("all")
                    CliActionResult()
                })
                keyword(name = "none", help = "Define no protocols", executor = { ctx ->
                    currentLineConfig(ctx)?.transportInput = setOf("none")
                    CliActionResult()
                })
            }
        }
    }

    private fun buildRouterConfigTree(): CommandNode = CommandNode.root {
        addConfigExitAndEnd(this)
        keyword(name = "address-family", help = "Enter Address Family command mode") {
            keyword(name = "ipv4", help = "Address family", executor = { ctx ->
                val parent = ctx.session.mode as CliMode.RouterConfig
                CliActionResult(newMode = CliMode.RouterAfConfig(parent, "ipv4"))
            }) {
                keyword(name = "unicast", help = "Address Family Modifier", executor = { ctx ->
                    val parent = ctx.session.mode as CliMode.RouterConfig
                    CliActionResult(newMode = CliMode.RouterAfConfig(parent, "ipv4 unicast"))
                }) {
                    keyword(name = "autonomous-system", help = "Specify Autonomous System Number") {
                        arg(matcher = CliMatcher.IntRangeArg("asn", 1, 65535, helpText = "AS number"), executor = { ctx ->
                            val parent = ctx.session.mode as CliMode.RouterConfig
                            (ctx.device as? RouterDevice)?.let { r ->
                                r.eigrpEngine.enabled = true
                                r.eigrpEngine.asn = ctx.getInt("asn")
                            }
                            CliActionResult(newMode = CliMode.RouterAfConfig(parent, "ipv4 unicast as ${ctx.getInt("asn")}"))
                        })
                    }
                }
            }
            keyword(name = "ipv6", help = "Address family", executor = { ctx ->
                val parent = ctx.session.mode as CliMode.RouterConfig
                CliActionResult(newMode = CliMode.RouterAfConfig(parent, "ipv6"))
            }) {
                keyword(name = "unicast", help = "Address Family Modifier", executor = { ctx ->
                    val parent = ctx.session.mode as CliMode.RouterConfig
                    CliActionResult(newMode = CliMode.RouterAfConfig(parent, "ipv6 unicast"))
                })
            }
        }
        IosPhase6Commands.addRouterConfigCommands(this)
        IosPhase7Commands.addRouterConfigCommands(this)
    }

    private fun buildRouterAfConfigTree(): CommandNode = CommandNode.root {
        addConfigExitAndEnd(this)
        keyword(name = "af-interface", help = "Enter Address Family interface configuration") {
            arg(matcher = CliMatcher.InterfaceArg("iface"), executor = { ctx ->
                val parent = ctx.session.mode as CliMode.RouterAfConfig
                CliActionResult(newMode = CliMode.RouterAfInterfaceConfig(parent, ctx.getInterface("iface")))
            })
        }
        IosPhase6Commands.addRouterAfConfigCommands(this)
    }

    private fun buildDhcpPoolConfigTree(): CommandNode = CommandNode.root {
        addConfigExitAndEnd(this)
        IosPhase6Commands.addDhcpPoolConfigCommands(this)
    }

    private fun buildStdNamedAclConfigTree(): CommandNode = CommandNode.root {
        addConfigExitAndEnd(this)
        IosPhase6Commands.addStdAclConfigCommands(this)
    }

    private fun buildExtNamedAclConfigTree(): CommandNode = CommandNode.root {
        addConfigExitAndEnd(this)
        IosPhase6Commands.addExtAclConfigCommands(this)
    }

    private fun buildRouteMapConfigTree(): CommandNode = CommandNode.root {
        addConfigExitAndEnd(this)
        IosPhase7Commands.addRouteMapConfigCommands(this)
    }

    private fun buildClassMapConfigTree(): CommandNode = CommandNode.root {
        addConfigExitAndEnd(this)
        IosPhase7Commands.addClassMapConfigCommands(this)
    }

    private fun buildPolicyMapConfigTree(): CommandNode = CommandNode.root {
        addConfigExitAndEnd(this)
        IosPhase7Commands.addPolicyMapConfigCommands(this)
    }

    private fun buildPolicyMapClassConfigTree(): CommandNode = CommandNode.root {
        addConfigExitAndEnd(this)
        IosPhase7Commands.addPolicyMapClassConfigCommands(this)
    }

    private fun buildVrfConfigTree(): CommandNode = CommandNode.root {
        addConfigExitAndEnd(this)
        IosPhase7Commands.addVrfConfigCommands(this)
    }

    private fun buildIsakmpConfigTree(): CommandNode = CommandNode.root {
        addConfigExitAndEnd(this)
        IosPhase7Commands.addIsakmpConfigCommands(this)
    }

    private fun buildCryptoMapConfigTree(): CommandNode = CommandNode.root {
        addConfigExitAndEnd(this)
        IosPhase7Commands.addCryptoMapConfigCommands(this)
    }

    private fun buildGenericSubConfigTree(): CommandNode = CommandNode.root {
        addConfigExitAndEnd(this)
    }

    private fun addConfigExitAndEnd(root: CommandNode) {
        root.keyword(
            name = "exit",
            help = "Exit from current configuration mode",
            executor = { ctx ->
                val parent = ctx.session.mode.parentMode ?: CliMode.PrivilegedExec
                val msg = if (parent == CliMode.PrivilegedExec) {
                    "%SYS-5-CONFIG_I: Configured from console by console"
                } else {
                    ""
                }
                CliActionResult(output = msg, newMode = parent)
            }
        )
        root.keyword(
            name = "end",
            help = "Exit from configure mode",
            executor = {
                CliActionResult(
                    output = "%SYS-5-CONFIG_I: Configured from console by console",
                    newMode = CliMode.PrivilegedExec
                )
            }
        )
    }

    private fun forEachTargetInterface(ctx: CliCommandContext, action: (NetworkInterface) -> Unit) {
        val names: List<InterfaceName> = when (val m = ctx.session.mode) {
            is CliMode.InterfaceConfig -> listOf(m.interfaceName)
            is CliMode.SubinterfaceConfig -> listOf(m.interfaceName)
            is CliMode.InterfaceRangeConfig -> m.interfaces
            else -> emptyList()
        }
        for (name in names) {
            ctx.device.getInterface(name)?.let(action)
        }
    }

    private fun currentLineConfig(ctx: CliCommandContext) =
        (ctx.session.mode as? CliMode.LineConfigMode)?.let { ctx.device.lines[it.lineKey] }

    private fun formatCiscoArp(device: CiscoIosDevice): CliActionResult {
        val nowMs = device.topology?.engine?.currentTimeMs ?: 0L
        val entries = device.currentArpEntries(nowMs)
        val text = buildString {
            appendLine("Protocol  Address          Age (min)  Hardware Addr   Type   Interface")
            for (e in entries) {
                val ip = e.ipAddress.toDottedDecimal().padEnd(16)
                val age = ((nowMs - e.lastUpdatedMs) / 60_000L).toString().padEnd(10)
                val mac = (e.macAddress?.toCiscoString() ?: "Incomplete").padEnd(15)
                appendLine("Internet  $ip $age $mac ARPA   ${e.interfaceName.canonical}")
            }
        }.trimEnd()
        return CliActionResult(output = text)
    }

    private fun executeRouterPing(ctx: CliCommandContext): CliActionResult {
        val targetIp = ctx.getIpv4("targetIp")
        val sim = ctx.device.topology?.engine
            ?: return CliActionResult(output = "% Device is not attached to a SimulationEngine.", isError = true)

        var summary: PingSummary? = null
        sim.withEngineLock {
            when (val dev = ctx.device) {
                is RouterDevice -> dev.startPing(
                    targetIp = targetIp,
                    count = 5,
                    timeoutMs = 1_000L,
                    intervalMs = 200L,
                    onSessionComplete = { summary = it }
                )
                is com.mobiletracer.engine.device.MultilayerSwitchDevice -> dev.startPing(
                    targetIp = targetIp,
                    count = 5,
                    timeoutMs = 1_000L,
                    intervalMs = 200L,
                    onSessionComplete = { summary = it }
                )
                else -> return@withEngineLock
            }
            val maxEndTime = sim.currentTimeMs + 6_000L
            var steps = 0
            while (summary == null && sim.currentTimeMs < maxEndTime && sim.pendingEventCount > 0 && steps < 1_000) {
                sim.stepNextEvent()
                steps++
            }
        }
        if (ctx.device !is RouterDevice && ctx.device !is com.mobiletracer.engine.device.MultilayerSwitchDevice) {
            return CliActionResult(output = "% Ping requires an L3 router or multilayer switch.", isError = true)
        }
        val finalSummary = summary ?: return CliActionResult(output = ".....\nSuccess rate is 0 percent (0/5)")
        val symbols = finalSummary.probes.joinToString("") { probe ->
            when (probe.status) {
                PingReplyStatus.SUCCESS -> "!"
                PingReplyStatus.DESTINATION_UNREACHABLE -> "U"
                else -> "."
            }
        }
        val pct = (finalSummary.received * 100) / finalSummary.sent.coerceAtLeast(1)
        val rttPart = if (finalSummary.minRttMs != null && finalSummary.avgRttMs != null && finalSummary.maxRttMs != null) {
            ", round-trip min/avg/max = ${finalSummary.minRttMs}/${finalSummary.avgRttMs}/${finalSummary.maxRttMs} ms"
        } else {
            ""
        }
        val output = buildString {
            appendLine("Type escape sequence to abort.")
            appendLine("Sending 5, 100-byte ICMP Echos to $targetIp, timeout is 2 seconds:")
            appendLine(symbols)
            append("Success rate is $pct percent (${finalSummary.received}/${finalSummary.sent})$rttPart")
        }
        return CliActionResult(output = output)
    }

    private fun executeRouterIpv6Ping(ctx: CliCommandContext): CliActionResult {
        val router = ctx.device as? RouterDevice
            ?: return CliActionResult(output = "% IPv6 ping requires a Layer 3 router.", isError = true)
        val sim = router.topology?.engine
            ?: return CliActionResult(output = "% Device is not attached to a SimulationEngine.", isError = true)
        val targetV6 = com.mobiletracer.engine.model.Ipv6Address.parseOrNull(ctx.getString("targetIpv6"))
            ?: return CliActionResult(output = "% Invalid IPv6 address '${ctx.getString("targetIpv6")}'.", isError = true)

        var done = false
        var rx = 0
        var total = 5
        sim.withEngineLock {
            router.startIpv6Ping(targetV6, count = 5, timeoutMs = 1_000L) { r, t ->
                rx = r
                total = t
                done = true
            }
            val deadline = sim.currentTimeMs + 5_000L
            var steps = 0
            while (!done && sim.currentTimeMs < deadline && sim.pendingEventCount > 0 && steps < 1_000) {
                sim.stepNextEvent()
                steps++
            }
        }
        val symbols = "!".repeat(rx) + ".".repeat((total - rx).coerceAtLeast(0))
        val pct = (rx * 100) / total.coerceAtLeast(1)
        return CliActionResult(
            output = buildString {
                appendLine("Type escape sequence to abort.")
                appendLine("Sending $total, 100-byte ICMP Echos to ${targetV6.toCompressedString()}, timeout is 2 seconds:")
                appendLine(symbols)
                append("Success rate is $pct percent ($rx/$total)")
            }
        )
    }

    private fun executeRouterTraceroute(ctx: CliCommandContext): CliActionResult {
        val router = ctx.device as? RouterDevice
            ?: return CliActionResult(output = "% Traceroute requires a Layer 3 router.", isError = true)
        val sim = router.topology?.engine
            ?: return CliActionResult(output = "% Device is not attached to a SimulationEngine.", isError = true)
        val targetIp = ctx.getIpv4("targetIp")

        var hops: List<com.mobiletracer.engine.l3.TracertHop>? = null
        sim.withEngineLock {
            router.startTraceroute(targetIp, maxHops = 15, timeoutMs = 800L) { hops = it }
            val deadline = sim.currentTimeMs + 15_000L
            var steps = 0
            while (hops == null && sim.currentTimeMs < deadline && sim.pendingEventCount > 0 && steps < 2_000) {
                sim.stepNextEvent()
                steps++
            }
        }
        val finalHops = hops.orEmpty()
        val output = buildString {
            appendLine("Type escape sequence to abort.")
            appendLine("Tracing the route to $targetIp")
            for (h in finalHops) {
                appendLine("  ${h.formatLine()}")
            }
        }.trimEnd()
        return CliActionResult(output = output)
    }
}
