package com.mobiletracer.engine.cli

import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.l3.AclAction
import com.mobiletracer.engine.l3.AclEntry
import com.mobiletracer.engine.l3.AclType
import com.mobiletracer.engine.l3.DynamicNatRule
import com.mobiletracer.engine.l3.EigrpNetworkStatement
import com.mobiletracer.engine.l3.Ipv4RouteEntry
import com.mobiletracer.engine.l3.Ipv6RouteEntry
import com.mobiletracer.engine.l3.NatPool
import com.mobiletracer.engine.l3.NatRole
import com.mobiletracer.engine.l3.OspfAreaType
import com.mobiletracer.engine.l3.OspfNetworkStatement
import com.mobiletracer.engine.l3.PortOperator
import com.mobiletracer.engine.l3.RouteProtocol
import com.mobiletracer.engine.l3.StaticIpv4RouteConfig
import com.mobiletracer.engine.l3.StaticNatRule
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.Ipv6Address
import com.mobiletracer.engine.model.Ipv6Prefix
import com.mobiletracer.engine.model.SubnetMask
import com.mobiletracer.engine.physical.NetworkInterface

/**
 * Phase 6 CCNA Complete Cisco IOS CLI commands registered onto [IosCommandRegistry]:
 * - Static, Default & Floating Static routes (`ip route`, `ipv6 route`, `ipv6 unicast-routing`)
 * - OSPFv2 (`router ospf`, `network ... area`, `router-id`, `passive-interface`, `ip ospf cost|priority|authentication-key`, `area stub|nssa`)
 * - EIGRP Classic & Named (`router eigrp`, `network`, `variance`, `no auto-summary`, `passive-interface`, `ip summary-address eigrp`)
 * - DHCP Server & Relay (`ip dhcp pool`, `ip dhcp excluded-address`, `ip helper-address`)
 * - Static NAT, Dynamic NAT Pools & PAT Overload (`ip nat inside|outside`, `ip nat pool`, `ip nat inside source ...`)
 * - Standard & Extended ACLs (numbered & named, `ip access-group ... in|out`)
 * - SSHv2 (`crypto key generate rsa modulus <bits>`)
 * - First-Hop Redundancy: HSRP v1/v2 (`standby ...`) & VRRP (`vrrp ...`)
 * - Full `show` and `clear` verification commands
 */
internal object IosPhase6Commands {

    fun addShowCommands(showNode: CommandNode) {
        showNode.keyword(name = "ip", help = "IP information") {
            keyword(
                name = "route",
                help = "IP routing table",
                allowPipe = true,
                executor = { ctx ->
                    when (val dev = ctx.device) {
                        is RouterDevice -> CliActionResult(output = dev.routingTable.formatShowIpRoute(dev.connectedIpv4Routes()))
                        is com.mobiletracer.engine.device.MultilayerSwitchDevice ->
                            CliActionResult(output = dev.routingTable.formatShowIpRoute(dev.connectedIpv4Routes()))
                        else -> CliActionResult("% Routing table requires a Layer 3 router or multilayer switch.", isError = true)
                    }
                }
            )
            keyword(name = "ospf", help = "OSPF information") {
                keyword(
                    name = "neighbor",
                    help = "Neighbor list",
                    allowPipe = true,
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice
                            ?: return@keyword CliActionResult("% OSPF requires a Layer 3 router.", isError = true)
                        CliActionResult(output = r.ospfEngine.formatShowNeighbors())
                    }
                )
                keyword(
                    name = "database",
                    help = "Database summary",
                    allowPipe = true,
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice
                            ?: return@keyword CliActionResult("% OSPF requires a Layer 3 router.", isError = true)
                        val rid = r.ospfEngine.effectiveRouterId(r.interfaces.values)
                        CliActionResult(output = r.ospfEngine.formatShowDatabase(rid))
                    }
                )
            }
            keyword(name = "eigrp", help = "IP-EIGRP show commands") {
                keyword(
                    name = "neighbors",
                    help = "IP-EIGRP neighbors",
                    allowPipe = true,
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice
                            ?: return@keyword CliActionResult("% EIGRP requires a Layer 3 router.", isError = true)
                        CliActionResult(output = r.eigrpEngine.formatShowNeighbors())
                    }
                )
                keyword(
                    name = "topology",
                    help = "IP-EIGRP Topology Table",
                    allowPipe = true,
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice
                            ?: return@keyword CliActionResult("% EIGRP requires a Layer 3 router.", isError = true)
                        CliActionResult(output = r.eigrpEngine.formatShowTopology())
                    }
                )
            }
            keyword(name = "nat", help = "IP NAT information") {
                keyword(
                    name = "translations",
                    help = "Translation entries",
                    allowPipe = true,
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice
                            ?: return@keyword CliActionResult("% NAT requires a Layer 3 router.", isError = true)
                        CliActionResult(output = r.natEngine.formatShowTranslations())
                    }
                )
                keyword(
                    name = "statistics",
                    help = "Translation statistics",
                    allowPipe = true,
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice
                            ?: return@keyword CliActionResult("% NAT requires a Layer 3 router.", isError = true)
                        CliActionResult(output = r.natEngine.formatShowStatistics())
                    }
                )
            }
            keyword(name = "dhcp", help = "Show items in the DHCP database") {
                keyword(
                    name = "binding",
                    help = "DHCP address bindings",
                    allowPipe = true,
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice
                            ?: return@keyword CliActionResult("% DHCP server requires a Layer 3 router.", isError = true)
                        CliActionResult(output = r.dhcpEngine.formatShowBindings())
                    }
                )
            }
        }

        showNode.keyword(name = "ipv6", help = "IPv6 information") {
            keyword(
                name = "route",
                help = "IPv6 routing table",
                allowPipe = true,
                executor = { ctx ->
                    val r = ctx.device as? RouterDevice
                        ?: return@keyword CliActionResult("% IPv6 routing table requires a Layer 3 router.", isError = true)
                    CliActionResult(output = r.routingTable.formatShowIpv6Route(r.connectedIpv6Routes()))
                }
            )
            keyword(name = "interface", help = "IPv6 interface status and configuration") {
                keyword(
                    name = "brief",
                    help = "Brief summary of IPv6 status and configuration",
                    allowPipe = true,
                    executor = { ctx -> CliActionResult(output = ctx.device.formatIpv6InterfaceBrief()) }
                )
            }
        }

        showNode.keyword(
            name = "access-lists",
            help = "List access lists",
            allowPipe = true,
            executor = { ctx ->
                val r = ctx.device as? RouterDevice
                    ?: return@keyword CliActionResult("% Access lists require a Layer 3 router.", isError = true)
                CliActionResult(output = r.aclEngine.formatShowAccessLists())
            }
        )

        showNode.keyword(
            name = "standby",
            help = "Hot Standby Router Protocol (HSRP) information",
            allowPipe = true,
            executor = { ctx ->
                val r = ctx.device as? RouterDevice
                    ?: return@keyword CliActionResult("% HSRP requires a Layer 3 router.", isError = true)
                CliActionResult(output = r.fhrpEngine.formatShowStandbyBrief(r.interfaces))
            }
        ) {
            keyword(
                name = "brief",
                help = "Brief output",
                allowPipe = true,
                executor = { ctx ->
                    val r = ctx.device as? RouterDevice
                        ?: return@keyword CliActionResult("% HSRP requires a Layer 3 router.", isError = true)
                    CliActionResult(output = r.fhrpEngine.formatShowStandbyBrief(r.interfaces))
                }
            )
        }

        showNode.keyword(
            name = "vrrp",
            help = "VRRP information",
            allowPipe = true,
            executor = { ctx ->
                val r = ctx.device as? RouterDevice
                    ?: return@keyword CliActionResult("% VRRP requires a Layer 3 router.", isError = true)
                CliActionResult(output = r.fhrpEngine.formatShowVrrpBrief())
            }
        ) {
            keyword(
                name = "brief",
                help = "Brief output",
                allowPipe = true,
                executor = { ctx ->
                    val r = ctx.device as? RouterDevice
                        ?: return@keyword CliActionResult("% VRRP requires a Layer 3 router.", isError = true)
                    CliActionResult(output = r.fhrpEngine.formatShowVrrpBrief())
                }
            )
        }
    }

    fun addClearCommands(clearNode: CommandNode) {
        clearNode.keyword(name = "ip", help = "IP clear commands") {
            keyword(name = "nat", help = "Clear NAT") {
                keyword(name = "translation", help = "Clear dynamic translation") {
                    keyword(
                        name = "*",
                        help = "Delete all dynamic translations",
                        executor = { ctx ->
                            (ctx.device as? RouterDevice)?.natEngine?.clearDynamicTranslations()
                            CliActionResult()
                        }
                    )
                }
            }
        }
    }

    fun addGlobalConfigCommands(root: CommandNode) {
        // `ip route`, `ip dhcp excluded-address`, `ip nat ...`
        root.keyword(name = "ip", help = "Global IP configuration subcommands", negatable = true) {
            keyword(name = "route", help = "Establish static routes", negatable = true) {
                arg(matcher = CliMatcher.Ipv4Arg("net", helpText = "Destination prefix"), negatable = true) {
                    arg(matcher = CliMatcher.SubnetMaskArg("mask", helpText = "Destination prefix mask"), negatable = true) {
                        // Next-hop IPv4 address
                        arg(
                            matcher = CliMatcher.Ipv4Arg("nextHop", helpText = "Forwarding router's address"),
                            negatable = true,
                            executor = { ctx ->
                                val rt = l3RoutingTableOf(ctx.device)
                                    ?: return@arg CliActionResult("% Static routing requires a Layer 3 router or multilayer switch.", isError = true)
                                val net = ctx.getIpv4("net")
                                val mask = ctx.getSubnetMask("mask")
                                val nh = ctx.getIpv4("nextHop")
                                rt.addStaticIpv4(
                                    StaticIpv4RouteConfig(
                                        network = net.networkAddress(mask),
                                        mask = mask,
                                        nextHopIp = nh,
                                        adminDistance = 1
                                    )
                                )
                                CliActionResult()
                            },
                            negateExecutor = { ctx ->
                                val rt = l3RoutingTableOf(ctx.device) ?: return@arg CliActionResult()
                                val mask = ctx.getSubnetMask("mask")
                                rt.removeStaticIpv4(ctx.getIpv4("net").networkAddress(mask), mask, ctx.getIpv4("nextHop"))
                                CliActionResult()
                            }
                        ) {
                            arg(
                                matcher = CliMatcher.IntRangeArg("ad", 1, 255, helpText = "Distance metric for this route"),
                                negatable = true,
                                executor = { ctx ->
                                    val rt = l3RoutingTableOf(ctx.device)
                                        ?: return@arg CliActionResult("% Static routing requires a Layer 3 router or multilayer switch.", isError = true)
                                    val net = ctx.getIpv4("net")
                                    val mask = ctx.getSubnetMask("mask")
                                    val nh = ctx.getIpv4("nextHop")
                                    val ad = ctx.getInt("ad")
                                    rt.addStaticIpv4(
                                        StaticIpv4RouteConfig(
                                            network = net.networkAddress(mask),
                                            mask = mask,
                                            nextHopIp = nh,
                                            adminDistance = ad
                                        )
                                    )
                                    CliActionResult()
                                },
                                negateExecutor = { ctx ->
                                    val rt = l3RoutingTableOf(ctx.device) ?: return@arg CliActionResult()
                                    val mask = ctx.getSubnetMask("mask")
                                    rt.removeStaticIpv4(ctx.getIpv4("net").networkAddress(mask), mask, ctx.getIpv4("nextHop"))
                                    CliActionResult()
                                }
                            )
                        }
                        // Egress interface static route
                        arg(
                            matcher = CliMatcher.InterfaceArg("iface", allowSubinterface = true),
                            negatable = true,
                            executor = { ctx ->
                                val rt = l3RoutingTableOf(ctx.device)
                                    ?: return@arg CliActionResult("% Static routing requires a Layer 3 router or multilayer switch.", isError = true)
                                val net = ctx.getIpv4("net")
                                val mask = ctx.getSubnetMask("mask")
                                val egress = ctx.getInterface("iface")
                                rt.addStaticIpv4(
                                    StaticIpv4RouteConfig(
                                        network = net.networkAddress(mask),
                                        mask = mask,
                                        egressInterface = egress,
                                        adminDistance = 1
                                    )
                                )
                                CliActionResult()
                            },
                            negateExecutor = { ctx ->
                                val rt = l3RoutingTableOf(ctx.device) ?: return@arg CliActionResult()
                                val mask = ctx.getSubnetMask("mask")
                                rt.removeStaticIpv4(ctx.getIpv4("net").networkAddress(mask), mask, null)
                                CliActionResult()
                            }
                        ) {
                            arg(
                                matcher = CliMatcher.IntRangeArg("ad", 1, 255, helpText = "Distance metric for this route"),
                                negatable = true,
                                executor = { ctx ->
                                    val rt = l3RoutingTableOf(ctx.device)
                                        ?: return@arg CliActionResult("% Static routing requires a Layer 3 router or multilayer switch.", isError = true)
                                    val net = ctx.getIpv4("net")
                                    val mask = ctx.getSubnetMask("mask")
                                    val egress = ctx.getInterface("iface")
                                    rt.addStaticIpv4(
                                        StaticIpv4RouteConfig(
                                            network = net.networkAddress(mask),
                                            mask = mask,
                                            egressInterface = egress,
                                            adminDistance = ctx.getInt("ad")
                                        )
                                    )
                                    CliActionResult()
                                },
                                negateExecutor = { ctx ->
                                    val rt = l3RoutingTableOf(ctx.device) ?: return@arg CliActionResult()
                                    val mask = ctx.getSubnetMask("mask")
                                    rt.removeStaticIpv4(ctx.getIpv4("net").networkAddress(mask), mask, null)
                                    CliActionResult()
                                }
                            )
                        }
                    }
                }
            }

            keyword(name = "dhcp", help = "Configure DHCP server and relay parameters", negatable = true) {
                keyword(name = "excluded-address", help = "Prevent DHCP from assigning certain addresses", negatable = true) {
                    arg(
                        matcher = CliMatcher.Ipv4Arg("low", helpText = "Low IP address"),
                        negatable = true,
                        executor = { ctx ->
                            val r = ctx.device as? RouterDevice
                                ?: return@arg CliActionResult("% DHCP requires a Layer 3 router.", isError = true)
                            r.dhcpEngine.addExcludedRange(ctx.getIpv4("low"))
                            CliActionResult()
                        },
                        negateExecutor = { ctx ->
                            val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                            val low = ctx.getIpv4("low")
                            r.dhcpEngine.excludedRanges.removeIf { it.startIp == low && it.endIp == low }
                            CliActionResult()
                        }
                    ) {
                        arg(
                            matcher = CliMatcher.Ipv4Arg("high", helpText = "High IP address"),
                            negatable = true,
                            executor = { ctx ->
                                val r = ctx.device as? RouterDevice
                                    ?: return@arg CliActionResult("% DHCP requires a Layer 3 router.", isError = true)
                                r.dhcpEngine.addExcludedRange(ctx.getIpv4("low"), ctx.getIpv4("high"))
                                CliActionResult()
                            },
                            negateExecutor = { ctx ->
                                val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                                val low = ctx.getIpv4("low")
                                val high = ctx.getIpv4("high")
                                r.dhcpEngine.excludedRanges.removeIf { it.startIp == low && it.endIp == high }
                                CliActionResult()
                            }
                        )
                    }
                }
            }

            keyword(name = "nat", help = "NAT configuration commands", negatable = true) {
                keyword(name = "pool", help = "Define pool of addresses", negatable = true) {
                    arg(matcher = CliMatcher.WordArg("poolName", helpText = "Pool name"), negatable = true) {
                        arg(matcher = CliMatcher.Ipv4Arg("startIp", helpText = "Start IP address")) {
                            arg(matcher = CliMatcher.Ipv4Arg("endIp", helpText = "End IP address")) {
                                keyword(name = "netmask", help = "Specify the network mask") {
                                    arg(
                                        matcher = CliMatcher.SubnetMaskArg("mask"),
                                        executor = { ctx ->
                                            val r = ctx.device as? RouterDevice
                                                ?: return@arg CliActionResult("% NAT requires a Layer 3 router.", isError = true)
                                            val name = ctx.getString("poolName")
                                            r.natEngine.pools[name] = NatPool(
                                                name = name,
                                                startIp = ctx.getIpv4("startIp"),
                                                endIp = ctx.getIpv4("endIp"),
                                                netmask = ctx.getSubnetMask("mask")
                                            )
                                            CliActionResult()
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
                keyword(name = "inside", help = "Inside address translation", negatable = true) {
                    keyword(name = "source", help = "Source address translation", negatable = true) {
                        keyword(name = "static", help = "Specify static local->global mapping", negatable = true) {
                            arg(matcher = CliMatcher.Ipv4Arg("localIp", helpText = "Inside local IP address"), negatable = true) {
                                arg(
                                    matcher = CliMatcher.Ipv4Arg("globalIp", helpText = "Inside global IP address"),
                                    negatable = true,
                                    executor = { ctx ->
                                        val r = ctx.device as? RouterDevice
                                            ?: return@arg CliActionResult("% NAT requires a Layer 3 router.", isError = true)
                                        val rule = StaticNatRule(ctx.getIpv4("localIp"), ctx.getIpv4("globalIp"))
                                        if (rule !in r.natEngine.staticRules) r.natEngine.staticRules.add(rule)
                                        CliActionResult()
                                    },
                                    negateExecutor = { ctx ->
                                        val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                                        val loc = ctx.getIpv4("localIp")
                                        val glob = ctx.getIpv4("globalIp")
                                        r.natEngine.staticRules.removeIf { it.insideLocal == loc && it.insideGlobal == glob }
                                        CliActionResult()
                                    }
                                )
                            }
                        }
                        keyword(name = "list", help = "Specify access list describing local addresses", negatable = true) {
                            arg(matcher = CliMatcher.WordArg("aclName", helpText = "Access list number or name"), negatable = true) {
                                keyword(name = "interface", help = "Specify interface for global address", negatable = true) {
                                    arg(
                                        matcher = CliMatcher.InterfaceArg("outIf", allowSubinterface = true),
                                        negatable = true,
                                        executor = { ctx ->
                                            val r = ctx.device as? RouterDevice
                                                ?: return@arg CliActionResult("% NAT requires a Layer 3 router.", isError = true)
                                            r.natEngine.dynamicRules.add(
                                                DynamicNatRule(aclName = ctx.getString("aclName"), outsideInterface = ctx.getInterface("outIf"), overload = false)
                                            )
                                            CliActionResult()
                                        },
                                        negateExecutor = { ctx ->
                                            val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                                            r.natEngine.dynamicRules.removeIf { it.aclName == ctx.getString("aclName") && it.outsideInterface == ctx.getInterface("outIf") }
                                            CliActionResult()
                                        }
                                    ) {
                                        keyword(
                                            name = "overload",
                                            help = "Overload an address translation (PAT)",
                                            negatable = true,
                                            executor = { ctx ->
                                                val r = ctx.device as? RouterDevice
                                                    ?: return@keyword CliActionResult("% NAT requires a Layer 3 router.", isError = true)
                                                r.natEngine.dynamicRules.add(
                                                    DynamicNatRule(aclName = ctx.getString("aclName"), outsideInterface = ctx.getInterface("outIf"), overload = true)
                                                )
                                                CliActionResult()
                                            },
                                            negateExecutor = { ctx ->
                                                val r = ctx.device as? RouterDevice ?: return@keyword CliActionResult()
                                                r.natEngine.dynamicRules.removeIf { it.aclName == ctx.getString("aclName") && it.outsideInterface == ctx.getInterface("outIf") }
                                                CliActionResult()
                                            }
                                        )
                                    }
                                }
                                keyword(name = "pool", help = "Name pool of global addresses", negatable = true) {
                                    arg(
                                        matcher = CliMatcher.WordArg("poolName", helpText = "Pool name"),
                                        negatable = true,
                                        executor = { ctx ->
                                            val r = ctx.device as? RouterDevice
                                                ?: return@arg CliActionResult("% NAT requires a Layer 3 router.", isError = true)
                                            r.natEngine.dynamicRules.add(
                                                DynamicNatRule(aclName = ctx.getString("aclName"), poolName = ctx.getString("poolName"), overload = false)
                                            )
                                            CliActionResult()
                                        },
                                        negateExecutor = { ctx ->
                                            val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                                            r.natEngine.dynamicRules.removeIf { it.aclName == ctx.getString("aclName") && it.poolName == ctx.getString("poolName") }
                                            CliActionResult()
                                        }
                                    ) {
                                        keyword(
                                            name = "overload",
                                            help = "Overload an address translation (PAT)",
                                            negatable = true,
                                            executor = { ctx ->
                                                val r = ctx.device as? RouterDevice
                                                    ?: return@keyword CliActionResult("% NAT requires a Layer 3 router.", isError = true)
                                                r.natEngine.dynamicRules.add(
                                                    DynamicNatRule(aclName = ctx.getString("aclName"), poolName = ctx.getString("poolName"), overload = true)
                                                )
                                                CliActionResult()
                                            },
                                            negateExecutor = { ctx ->
                                                val r = ctx.device as? RouterDevice ?: return@keyword CliActionResult()
                                                r.natEngine.dynamicRules.removeIf { it.aclName == ctx.getString("aclName") && it.poolName == ctx.getString("poolName") }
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
        }

        // `ipv6 unicast-routing` and `ipv6 route <prefix> <nextHop|iface>`
        root.keyword(name = "ipv6", help = "Global IPv6 configuration commands", negatable = true) {
            keyword(
                name = "unicast-routing",
                help = "Enable unicast routing",
                negatable = true,
                executor = { ctx ->
                    ctx.device.ipv6UnicastRouting = true
                    CliActionResult()
                },
                negateExecutor = { ctx ->
                    ctx.device.ipv6UnicastRouting = false
                    CliActionResult()
                }
            )
            keyword(name = "route", help = "Configure static IPv6 routes", negatable = true) {
                arg(matcher = CliMatcher.WordArg("prefix", helpText = "X:X:X:X::X/<0-128> IPv6 prefix"), negatable = true) {
                    arg(
                        matcher = CliMatcher.InterfaceArg("iface", allowSubinterface = true),
                        negatable = true,
                        executor = { ctx ->
                            val r = ctx.device as? RouterDevice
                                ?: return@arg CliActionResult("% IPv6 routing requires a Layer 3 router.", isError = true)
                            val pfx = Ipv6Prefix.parseOrNull(ctx.getString("prefix"))
                                ?: return@arg CliActionResult("% Invalid IPv6 prefix '${ctx.getString("prefix")}'.", isError = true)
                            r.routingTable.addStaticIpv6(
                                Ipv6RouteEntry(pfx, RouteProtocol.STATIC, 1, 0L, egressInterface = ctx.getInterface("iface"))
                            )
                            CliActionResult()
                        }
                    )
                    arg(
                        matcher = CliMatcher.WordArg("nextHop", helpText = "IPv6 next-hop address"),
                        negatable = true,
                        executor = { ctx ->
                            val r = ctx.device as? RouterDevice
                                ?: return@arg CliActionResult("% IPv6 routing requires a Layer 3 router.", isError = true)
                            val pfx = Ipv6Prefix.parseOrNull(ctx.getString("prefix"))
                                ?: return@arg CliActionResult("% Invalid IPv6 prefix '${ctx.getString("prefix")}'.", isError = true)
                            val nh = Ipv6Address.parseOrNull(ctx.getString("nextHop"))
                                ?: return@arg CliActionResult("% Invalid IPv6 next-hop '${ctx.getString("nextHop")}'.", isError = true)
                            val egress = r.interfaces.values.firstOrNull { it.ipv6Address?.contains(nh) == true }?.name
                            r.routingTable.addStaticIpv6(
                                Ipv6RouteEntry(pfx, RouteProtocol.STATIC, 1, 0L, nextHop = nh, egressInterface = egress)
                            )
                            CliActionResult()
                        }
                    )
                }
            }
        }

        // `crypto key generate rsa modulus <512-4096>`
        root.keyword(name = "crypto", help = "Encryption module", negatable = true) {
            keyword(name = "key", help = "Long term key operations", negatable = true) {
                keyword(name = "generate", help = "Generate new keys") {
                    keyword(
                        name = "rsa",
                        help = "Generate RSA keys",
                        executor = { ctx -> generateRsaKeys(ctx, 1024) }
                    ) {
                        keyword(name = "modulus", help = "Provide number of modulus bits on the command line") {
                            arg(
                                matcher = CliMatcher.IntRangeArg("bits", 512, 4096, helpText = "Modulus size in bits"),
                                executor = { ctx -> generateRsaKeys(ctx, ctx.getInt("bits")) }
                            )
                        }
                        keyword(name = "general-keys", help = "Generate a general purpose RSA key pair for signing and encryption") {
                            keyword(name = "modulus", help = "Provide number of modulus bits") {
                                arg(
                                    matcher = CliMatcher.IntRangeArg("bits", 512, 4096, helpText = "Modulus size in bits"),
                                    executor = { ctx -> generateRsaKeys(ctx, ctx.getInt("bits")) }
                                )
                            }
                        }
                    }
                }
                keyword(name = "zeroize", help = "Remove keys") {
                    keyword(name = "rsa", help = "Remove RSA keys", executor = { ctx ->
                        ctx.device.rsaKeyModulusBits = null
                        CliActionResult(output = "% RSA keys zeroized.")
                    })
                }
            }
        }

        // Numbered standard ACL shorthand: `access-list <1-99> permit|deny any | host <ip> | <ip> [<wc>]`
        root.keyword(name = "access-list", help = "Add an access list entry", negatable = true) {
            arg(
                matcher = CliMatcher.IntRangeArg("aclNum", 1, 99, helpText = "IP standard access list"),
                negatable = true,
                negateExecutor = { ctx ->
                    (ctx.device as? RouterDevice)?.aclEngine?.accessLists?.remove(ctx.getInt("aclNum").toString())
                    CliActionResult()
                }
            ) {
                addStandardAclRuleNodes(this, resolveAclName = { it.getInt("aclNum").toString() })
            }
            arg(
                matcher = CliMatcher.IntRangeArg("aclNum", 100, 199, helpText = "IP extended access list"),
                negatable = true,
                negateExecutor = { ctx ->
                    (ctx.device as? RouterDevice)?.aclEngine?.accessLists?.remove(ctx.getInt("aclNum").toString())
                    CliActionResult()
                }
            ) {
                addExtendedAclRuleNodes(this, resolveAclName = { it.getInt("aclNum").toString() })
            }
        }
    }

    private fun generateRsaKeys(ctx: CliCommandContext, bits: Int): CliActionResult {
        val domain = ctx.device.domainName
        if (domain.isNullOrBlank()) {
            return CliActionResult(
                output = "% Please define a domain-name first.",
                isError = true
            )
        }
        ctx.device.rsaKeyModulusBits = bits
        val sshNote = if (bits >= 768) "\n%SSH-5-ENABLED: SSH 1.99 has been enabled" else ""
        return CliActionResult(
            output = "The name for the keys will be: ${ctx.device.hostname}.$domain\n" +
                "[OK - $bits bits RSA key generated]$sshNote"
        )
    }

    fun addInterfaceConfigCommands(
        root: CommandNode,
        forEachTargetInterface: (CliCommandContext, (NetworkInterface) -> Unit) -> Unit
    ) {
        root.keyword(name = "ip", help = "Interface Internet Protocol config commands", negatable = true) {
            keyword(name = "helper-address", help = "Specify a destination address for UDP broadcasts", negatable = true) {
                arg(
                    matcher = CliMatcher.Ipv4Arg("serverIp", helpText = "IP destination address"),
                    negatable = true,
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice
                            ?: return@arg CliActionResult("% DHCP relay requires a Layer 3 router.", isError = true)
                        val serverIp = ctx.getIpv4("serverIp")
                        forEachTargetInterface(ctx) { iface ->
                            val list = r.dhcpEngine.helperAddresses.getOrPut(iface.name) { mutableListOf() }
                            if (serverIp !in list) list.add(serverIp)
                        }
                        CliActionResult()
                    },
                    negateExecutor = { ctx ->
                        val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                        val serverIp = ctx.getIpv4("serverIp")
                        forEachTargetInterface(ctx) { iface ->
                            r.dhcpEngine.helperAddresses[iface.name]?.remove(serverIp)
                        }
                        CliActionResult()
                    }
                )
            }

            keyword(name = "nat", help = "NAT interface commands", negatable = true) {
                keyword(
                    name = "inside",
                    help = "Inside interface for address translation",
                    negatable = true,
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice
                            ?: return@keyword CliActionResult("% NAT requires a Layer 3 router.", isError = true)
                        forEachTargetInterface(ctx) { r.natEngine.interfaceRoles[it.name] = NatRole.INSIDE }
                        CliActionResult()
                    },
                    negateExecutor = { ctx ->
                        val r = ctx.device as? RouterDevice ?: return@keyword CliActionResult()
                        forEachTargetInterface(ctx) { r.natEngine.interfaceRoles.remove(it.name) }
                        CliActionResult()
                    }
                )
                keyword(
                    name = "outside",
                    help = "Outside interface for address translation",
                    negatable = true,
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice
                            ?: return@keyword CliActionResult("% NAT requires a Layer 3 router.", isError = true)
                        forEachTargetInterface(ctx) { r.natEngine.interfaceRoles[it.name] = NatRole.OUTSIDE }
                        CliActionResult()
                    },
                    negateExecutor = { ctx ->
                        val r = ctx.device as? RouterDevice ?: return@keyword CliActionResult()
                        forEachTargetInterface(ctx) { r.natEngine.interfaceRoles.remove(it.name) }
                        CliActionResult()
                    }
                )
            }

            keyword(name = "access-group", help = "Specify access control for packets", negatable = true) {
                arg(matcher = CliMatcher.WordArg("aclName", helpText = "Access list name or number"), negatable = true) {
                    keyword(
                        name = "in",
                        help = "Inbound packets",
                        negatable = true,
                        executor = { ctx ->
                            val r = ctx.device as? RouterDevice
                                ?: return@keyword CliActionResult("% ACLs require a Layer 3 router.", isError = true)
                            val name = ctx.getString("aclName")
                            forEachTargetInterface(ctx) { r.aclEngine.inboundGroups[it.name] = name }
                            CliActionResult()
                        },
                        negateExecutor = { ctx ->
                            val r = ctx.device as? RouterDevice ?: return@keyword CliActionResult()
                            forEachTargetInterface(ctx) { r.aclEngine.inboundGroups.remove(it.name) }
                            CliActionResult()
                        }
                    )
                    keyword(
                        name = "out",
                        help = "Outbound packets",
                        negatable = true,
                        executor = { ctx ->
                            val r = ctx.device as? RouterDevice
                                ?: return@keyword CliActionResult("% ACLs require a Layer 3 router.", isError = true)
                            val name = ctx.getString("aclName")
                            forEachTargetInterface(ctx) { r.aclEngine.outboundGroups[it.name] = name }
                            CliActionResult()
                        },
                        negateExecutor = { ctx ->
                            val r = ctx.device as? RouterDevice ?: return@keyword CliActionResult()
                            forEachTargetInterface(ctx) { r.aclEngine.outboundGroups.remove(it.name) }
                            CliActionResult()
                        }
                    )
                }
            }

            keyword(name = "ospf", help = "OSPF interface commands", negatable = true) {
                keyword(
                    name = "cost",
                    help = "Interface cost",
                    negatable = true,
                    negateExecutor = { ctx ->
                        val r = ctx.device as? RouterDevice ?: return@keyword CliActionResult()
                        forEachTargetInterface(ctx) { r.ospfEngine.interfaceConfig(it.name).customCost = null }
                        r.triggerRoutingConvergence()
                        CliActionResult()
                    }
                ) {
                    arg(
                        matcher = CliMatcher.IntRangeArg("cost", 1, 65535, helpText = "Cost"),
                        executor = { ctx ->
                            val r = ctx.device as? RouterDevice
                                ?: return@arg CliActionResult("% OSPF requires a Layer 3 router.", isError = true)
                            val c = ctx.getInt("cost")
                            forEachTargetInterface(ctx) { r.ospfEngine.interfaceConfig(it.name).customCost = c }
                            r.triggerRoutingConvergence()
                            CliActionResult()
                        }
                    )
                }
                keyword(name = "priority", help = "Router priority", negatable = true) {
                    arg(
                        matcher = CliMatcher.IntRangeArg("prio", 0, 255, helpText = "Priority"),
                        executor = { ctx ->
                            val r = ctx.device as? RouterDevice
                                ?: return@arg CliActionResult("% OSPF requires a Layer 3 router.", isError = true)
                            val p = ctx.getInt("prio")
                            forEachTargetInterface(ctx) { r.ospfEngine.interfaceConfig(it.name).priority = p }
                            r.triggerRoutingConvergence()
                            CliActionResult()
                        }
                    )
                }
                keyword(
                    name = "authentication-key",
                    help = "Authentication password (key)",
                    negatable = true,
                    negateExecutor = { ctx ->
                        val r = ctx.device as? RouterDevice ?: return@keyword CliActionResult()
                        forEachTargetInterface(ctx) { r.ospfEngine.interfaceConfig(it.name).authKey = null }
                        CliActionResult()
                    }
                ) {
                    arg(
                        matcher = CliMatcher.WordArg("key", helpText = "The OSPF password (key)"),
                        executor = { ctx ->
                            val r = ctx.device as? RouterDevice
                                ?: return@arg CliActionResult("% OSPF requires a Layer 3 router.", isError = true)
                            val k = ctx.getString("key")
                            forEachTargetInterface(ctx) { r.ospfEngine.interfaceConfig(it.name).authKey = k }
                            CliActionResult()
                        }
                    )
                }
            }

            keyword(name = "summary-address", help = "Perform address summarization", negatable = true) {
                keyword(name = "eigrp", help = "Enhanced Interior Gateway Routing Protocol (EIGRP)") {
                    arg(matcher = CliMatcher.IntRangeArg("as", 1, 65535, helpText = "AS number")) {
                        arg(matcher = CliMatcher.Ipv4Arg("net", helpText = "IP address")) {
                            arg(
                                matcher = CliMatcher.SubnetMaskArg("mask"),
                                executor = { ctx ->
                                    val r = ctx.device as? RouterDevice
                                        ?: return@arg CliActionResult("% EIGRP requires a Layer 3 router.", isError = true)
                                    val pair = ctx.getIpv4("net") to ctx.getSubnetMask("mask")
                                    forEachTargetInterface(ctx) { iface ->
                                        r.eigrpEngine.interfaceSummaries.getOrPut(iface.name) { mutableListOf() }.add(pair)
                                    }
                                    r.triggerRoutingConvergence()
                                    CliActionResult()
                                }
                            )
                        }
                    }
                }
            }
        }

        // `ipv6 address <prefix>`
        root.keyword(name = "ipv6", help = "IPv6 interface subcommands", negatable = true) {
            keyword(
                name = "address",
                help = "Configure IPv6 address on interface",
                negatable = true,
                negateExecutor = { ctx ->
                    forEachTargetInterface(ctx) { it.ipv6Address = null }
                    CliActionResult()
                }
            ) {
                arg(
                    matcher = CliMatcher.WordArg("prefix", helpText = "X:X:X:X::X/<0-128>"),
                    negatable = true,
                    executor = { ctx ->
                        val pfx = Ipv6Prefix.parseOrNull(ctx.getString("prefix"))
                            ?: return@arg CliActionResult("% Invalid IPv6 address/prefix '${ctx.getString("prefix")}'.", isError = true)
                        forEachTargetInterface(ctx) { it.ipv6Address = pfx }
                        CliActionResult()
                    },
                    negateExecutor = { ctx ->
                        forEachTargetInterface(ctx) { it.ipv6Address = null }
                        CliActionResult()
                    }
                )
            }
        }

        // `standby` (HSRP v1/v2)
        root.keyword(name = "standby", help = "HSRP interface configuration commands", negatable = true) {
            keyword(name = "version", help = "HSRP version") {
                arg(
                    matcher = CliMatcher.IntRangeArg("ver", 1, 2, helpText = "Version 1 or 2"),
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice
                            ?: return@arg CliActionResult("% HSRP requires a Layer 3 router.", isError = true)
                        val ver = ctx.getInt("ver")
                        forEachTargetInterface(ctx) { iface ->
                            r.fhrpEngine.hsrpGroups.values
                                .filter { it.interfaceName == iface.name }
                                .forEach { it.version = ver }
                        }
                        CliActionResult()
                    }
                )
            }
            arg(matcher = CliMatcher.IntRangeArg("group", 0, 4095, helpText = "Group number"), negatable = true) {
                keyword(
                    name = "ip",
                    help = "Enable HSRP and set the virtual IP address",
                    negatable = true,
                    negateExecutor = { ctx ->
                        val r = ctx.device as? RouterDevice ?: return@keyword CliActionResult()
                        val grpId = ctx.getInt("group")
                        forEachTargetInterface(ctx) { r.fhrpEngine.hsrpGroups.remove(it.name to grpId) }
                        CliActionResult()
                    }
                ) {
                    arg(
                        matcher = CliMatcher.Ipv4Arg("vip", helpText = "Virtual IP address"),
                        executor = { ctx ->
                            val r = ctx.device as? RouterDevice
                                ?: return@arg CliActionResult("% HSRP requires a Layer 3 router.", isError = true)
                            val grpId = ctx.getInt("group")
                            val vip = ctx.getIpv4("vip")
                            forEachTargetInterface(ctx) { iface ->
                                val cfg = r.fhrpEngine.getOrCreateHsrp(iface.name, grpId)
                                cfg.virtualIp = vip
                            }
                            r.fhrpEngine.broadcastAllHellos(r.interfaces)
                            CliActionResult()
                        }
                    )
                }
                keyword(name = "priority", help = "Priority level") {
                    arg(
                        matcher = CliMatcher.IntRangeArg("prio", 0, 255, helpText = "Priority value"),
                        executor = { ctx ->
                            val r = ctx.device as? RouterDevice
                                ?: return@arg CliActionResult("% HSRP requires a Layer 3 router.", isError = true)
                            val grpId = ctx.getInt("group")
                            val prio = ctx.getInt("prio")
                            forEachTargetInterface(ctx) { iface ->
                                r.fhrpEngine.getOrCreateHsrp(iface.name, grpId).configuredPriority = prio
                            }
                            r.fhrpEngine.broadcastAllHellos(r.interfaces)
                            CliActionResult()
                        }
                    )
                }
                keyword(
                    name = "preempt",
                    help = "Overthrow lower priority Active routers",
                    negatable = true,
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice
                            ?: return@keyword CliActionResult("% HSRP requires a Layer 3 router.", isError = true)
                        val grpId = ctx.getInt("group")
                        forEachTargetInterface(ctx) { iface ->
                            r.fhrpEngine.getOrCreateHsrp(iface.name, grpId).preempt = true
                        }
                        r.fhrpEngine.broadcastAllHellos(r.interfaces)
                        CliActionResult()
                    },
                    negateExecutor = { ctx ->
                        val r = ctx.device as? RouterDevice ?: return@keyword CliActionResult()
                        val grpId = ctx.getInt("group")
                        forEachTargetInterface(ctx) { iface ->
                            r.fhrpEngine.getOrCreateHsrp(iface.name, grpId).preempt = false
                        }
                        CliActionResult()
                    }
                )
                keyword(name = "track", help = "Priority tracking") {
                    arg(
                        matcher = CliMatcher.InterfaceArg("trackedIf", allowSubinterface = true),
                        executor = { ctx ->
                            val r = ctx.device as? RouterDevice
                                ?: return@arg CliActionResult("% HSRP requires a Layer 3 router.", isError = true)
                            val grpId = ctx.getInt("group")
                            val tracked = ctx.getInterface("trackedIf")
                            forEachTargetInterface(ctx) { iface ->
                                r.fhrpEngine.getOrCreateHsrp(iface.name, grpId).trackedInterfaces[tracked] = 10
                            }
                            r.fhrpEngine.broadcastAllHellos(r.interfaces)
                            CliActionResult()
                        }
                    ) {
                        keyword(name = "decrement", help = "Decrement priority when interface goes down") {
                            arg(
                                matcher = CliMatcher.IntRangeArg("dec", 1, 255, helpText = "Decrement value"),
                                executor = { ctx ->
                                    val r = ctx.device as? RouterDevice
                                        ?: return@arg CliActionResult("% HSRP requires a Layer 3 router.", isError = true)
                                    val grpId = ctx.getInt("group")
                                    val tracked = ctx.getInterface("trackedIf")
                                    val dec = ctx.getInt("dec")
                                    forEachTargetInterface(ctx) { iface ->
                                        r.fhrpEngine.getOrCreateHsrp(iface.name, grpId).trackedInterfaces[tracked] = dec
                                    }
                                    r.fhrpEngine.broadcastAllHellos(r.interfaces)
                                    CliActionResult()
                                }
                            )
                        }
                    }
                }
            }
        }

        // `vrrp`
        root.keyword(name = "vrrp", help = "VRRP interface configuration commands", negatable = true) {
            arg(matcher = CliMatcher.IntRangeArg("group", 1, 255, helpText = "Group number"), negatable = true) {
                keyword(name = "ip", help = "Enable VRRP for interface and set virtual IP") {
                    arg(
                        matcher = CliMatcher.Ipv4Arg("vip", helpText = "Virtual IP address"),
                        executor = { ctx ->
                            val r = ctx.device as? RouterDevice
                                ?: return@arg CliActionResult("% VRRP requires a Layer 3 router.", isError = true)
                            val grpId = ctx.getInt("group")
                            val vip = ctx.getIpv4("vip")
                            forEachTargetInterface(ctx) { iface ->
                                r.fhrpEngine.getOrCreateVrrp(iface.name, grpId).virtualIp = vip
                            }
                            r.fhrpEngine.broadcastAllHellos(r.interfaces)
                            CliActionResult()
                        }
                    )
                }
                keyword(name = "priority", help = "Priority of VRRP router") {
                    arg(
                        matcher = CliMatcher.IntRangeArg("prio", 1, 254, helpText = "Priority value"),
                        executor = { ctx ->
                            val r = ctx.device as? RouterDevice
                                ?: return@arg CliActionResult("% VRRP requires a Layer 3 router.", isError = true)
                            val grpId = ctx.getInt("group")
                            val prio = ctx.getInt("prio")
                            forEachTargetInterface(ctx) { iface ->
                                r.fhrpEngine.getOrCreateVrrp(iface.name, grpId).configuredPriority = prio
                            }
                            r.fhrpEngine.broadcastAllHellos(r.interfaces)
                            CliActionResult()
                        }
                    )
                }
            }
        }
    }

    fun addRouterConfigCommands(root: CommandNode) {
        root.keyword(name = "router-id", help = "Router-id for this routing process", negatable = true) {
            arg(
                matcher = CliMatcher.Ipv4Arg("rid", helpText = "Router ID in IP address format"),
                executor = { ctx ->
                    val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                    val mode = ctx.session.mode as? CliMode.RouterConfig
                    if (mode?.protocol == "ospf") {
                        r.ospfEngine.configuredRouterId = ctx.getIpv4("rid")
                        r.triggerRoutingConvergence()
                    }
                    CliActionResult()
                }
            )
        }

        root.keyword(name = "network", help = "Enable routing on an IP network", negatable = true) {
            arg(
                matcher = CliMatcher.Ipv4Arg("net", helpText = "Network number"),
                negatable = true,
                executor = { ctx ->
                    val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                    val mode = ctx.session.mode as? CliMode.RouterConfig
                    if (mode?.protocol == "eigrp") {
                        val net = ctx.getIpv4("net")
                        val classfulWc = when {
                            (net.rawValue ushr 24) < 128L -> Ipv4Address.parse("0.255.255.255")
                            (net.rawValue ushr 24) < 192L -> Ipv4Address.parse("0.0.255.255")
                            else -> Ipv4Address.parse("0.0.0.255")
                        }
                        r.eigrpEngine.networks.add(EigrpNetworkStatement(net, classfulWc))
                        r.triggerRoutingConvergence()
                        CliActionResult()
                    } else {
                        CliActionResult("% Incomplete command.", isError = true)
                    }
                }
            ) {
                arg(
                    matcher = CliMatcher.Ipv4Arg("wc", helpText = "Wildcard bits"),
                    negatable = true,
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                        val mode = ctx.session.mode as? CliMode.RouterConfig
                        if (mode?.protocol == "eigrp") {
                            r.eigrpEngine.networks.add(EigrpNetworkStatement(ctx.getIpv4("net"), ctx.getIpv4("wc")))
                            r.triggerRoutingConvergence()
                            CliActionResult()
                        } else {
                            CliActionResult("% Incomplete command.", isError = true)
                        }
                    }
                ) {
                    keyword(name = "area", help = "Set the OSPF area ID") {
                        arg(
                            matcher = CliMatcher.IntRangeArg("areaId", 0, 65535, helpText = "OSPF area ID as a decimal value"),
                            executor = { ctx ->
                                val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                                val stmt = OspfNetworkStatement(ctx.getIpv4("net"), ctx.getIpv4("wc"), ctx.getInt("areaId"))
                                if (stmt !in r.ospfEngine.networks) {
                                    r.ospfEngine.networks.add(stmt)
                                }
                                r.triggerRoutingConvergence()
                                CliActionResult()
                            }
                        )
                    }
                }
            }
        }

        root.keyword(name = "passive-interface", help = "Suppress routing updates on an interface", negatable = true) {
            arg(
                matcher = CliMatcher.InterfaceArg("iface", allowSubinterface = true),
                negatable = true,
                executor = { ctx ->
                    val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                    val mode = ctx.session.mode as? CliMode.RouterConfig
                    val iface = ctx.getInterface("iface")
                    when (mode?.protocol) {
                        "ospf" -> r.ospfEngine.passiveInterfaces.add(iface)
                        "eigrp" -> r.eigrpEngine.passiveInterfaces.add(iface)
                    }
                    CliActionResult()
                },
                negateExecutor = { ctx ->
                    val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                    val mode = ctx.session.mode as? CliMode.RouterConfig
                    val iface = ctx.getInterface("iface")
                    when (mode?.protocol) {
                        "ospf" -> r.ospfEngine.passiveInterfaces.remove(iface)
                        "eigrp" -> r.eigrpEngine.passiveInterfaces.remove(iface)
                    }
                    r.triggerRoutingConvergence()
                    CliActionResult()
                }
            )
        }

        root.keyword(name = "variance", help = "Control load balancing variance", negatable = true) {
            arg(
                matcher = CliMatcher.IntRangeArg("mult", 1, 128, helpText = "Metric variance multiplier"),
                executor = { ctx ->
                    val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                    r.eigrpEngine.variance = ctx.getInt("mult")
                    r.eigrpEngine.recomputeDualAndInstallRoutes(r.interfaces.values)
                    CliActionResult()
                }
            )
        }

        root.keyword(
            name = "auto-summary",
            help = "Enable automatic network number summarization",
            negatable = true,
            executor = { ctx ->
                (ctx.device as? RouterDevice)?.eigrpEngine?.autoSummary = true
                CliActionResult()
            },
            negateExecutor = { ctx ->
                (ctx.device as? RouterDevice)?.eigrpEngine?.autoSummary = false
                CliActionResult()
            }
        )

        root.keyword(name = "area", help = "OSPF area parameters", negatable = true) {
            arg(matcher = CliMatcher.IntRangeArg("areaId", 0, 65535, helpText = "OSPF area ID")) {
                keyword(
                    name = "stub",
                    help = "Specify a stub area",
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice ?: return@keyword CliActionResult()
                        r.ospfEngine.areaTypes[ctx.getInt("areaId")] = OspfAreaType.STUB
                        r.triggerRoutingConvergence()
                        CliActionResult()
                    }
                ) {
                    keyword(
                        name = "no-summary",
                        help = "Do not send summary LSA into stub area (Totally Stubby)",
                        executor = { ctx ->
                            val r = ctx.device as? RouterDevice ?: return@keyword CliActionResult()
                            r.ospfEngine.areaTypes[ctx.getInt("areaId")] = OspfAreaType.TOTALLY_STUBBY
                            r.triggerRoutingConvergence()
                            CliActionResult()
                        }
                    )
                }
                keyword(
                    name = "nssa",
                    help = "Specify a NSSA area",
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice ?: return@keyword CliActionResult()
                        r.ospfEngine.areaTypes[ctx.getInt("areaId")] = OspfAreaType.NSSA
                        r.triggerRoutingConvergence()
                        CliActionResult()
                    }
                )
            }
        }
    }

    fun addRouterAfConfigCommands(root: CommandNode) {
        // Named EIGRP support inside `(config-router-af)#`
        root.keyword(name = "network", help = "Enable routing on an IP network", negatable = true) {
            arg(matcher = CliMatcher.Ipv4Arg("net", helpText = "Network number")) {
                arg(
                    matcher = CliMatcher.Ipv4Arg("wc", helpText = "Wildcard bits"),
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                        r.eigrpEngine.networks.add(EigrpNetworkStatement(ctx.getIpv4("net"), ctx.getIpv4("wc")))
                        r.triggerRoutingConvergence()
                        CliActionResult()
                    }
                )
            }
        }
        root.keyword(name = "topology", help = "Topology configuration mode") {
            keyword(name = "base", help = "Base Topology", executor = { CliActionResult() })
        }
    }

    fun addDhcpPoolConfigCommands(root: CommandNode) {
        root.keyword(name = "network", help = "Network number and mask", negatable = true) {
            arg(matcher = CliMatcher.Ipv4Arg("net", helpText = "Network number")) {
                arg(
                    matcher = CliMatcher.SubnetMaskArg("mask"),
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                        val poolName = (ctx.session.mode as? CliMode.DhcpPoolConfig)?.poolName ?: return@arg CliActionResult()
                        val pool = r.dhcpEngine.getOrCreatePool(poolName)
                        pool.network = ctx.getIpv4("net")
                        pool.mask = ctx.getSubnetMask("mask")
                        CliActionResult()
                    }
                )
            }
        }
        root.keyword(name = "default-router", help = "Default routers", negatable = true) {
            arg(
                matcher = CliMatcher.Ipv4Arg("gw", helpText = "Router's IP address"),
                executor = { ctx ->
                    val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                    val poolName = (ctx.session.mode as? CliMode.DhcpPoolConfig)?.poolName ?: return@arg CliActionResult()
                    r.dhcpEngine.getOrCreatePool(poolName).defaultRouter = ctx.getIpv4("gw")
                    CliActionResult()
                }
            )
        }
        root.keyword(name = "dns-server", help = "DNS servers", negatable = true) {
            arg(
                matcher = CliMatcher.Ipv4Arg("dns", helpText = "Server's IP address"),
                executor = { ctx ->
                    val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                    val poolName = (ctx.session.mode as? CliMode.DhcpPoolConfig)?.poolName ?: return@arg CliActionResult()
                    r.dhcpEngine.getOrCreatePool(poolName).dnsServer = ctx.getIpv4("dns")
                    CliActionResult()
                }
            )
        }
        root.keyword(name = "domain-name", help = "Domain name", negatable = true) {
            arg(
                matcher = CliMatcher.WordArg("domain", helpText = "Domain name"),
                executor = { ctx ->
                    val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                    val poolName = (ctx.session.mode as? CliMode.DhcpPoolConfig)?.poolName ?: return@arg CliActionResult()
                    r.dhcpEngine.getOrCreatePool(poolName).domainName = ctx.getString("domain")
                    CliActionResult()
                }
            )
        }
    }

    fun addStdAclConfigCommands(root: CommandNode) {
        addStandardAclRuleNodes(root, resolveAclName = {
            (it.session.mode as? CliMode.StdNamedAclConfig)?.aclName ?: ""
        })
    }

    fun addExtAclConfigCommands(root: CommandNode) {
        addExtendedAclRuleNodes(root, resolveAclName = {
            (it.session.mode as? CliMode.ExtNamedAclConfig)?.aclName ?: ""
        })
    }

    private fun addStandardAclRuleNodes(parent: CommandNode, resolveAclName: (CliCommandContext) -> String) {
        for ((kw, action) in listOf("permit" to AclAction.PERMIT, "deny" to AclAction.DENY)) {
            parent.keyword(name = kw, help = "Specify packets to $kw") {
                keyword(
                    name = "any",
                    help = "Any source host",
                    executor = { ctx ->
                        addStandardAclEntry(ctx, resolveAclName(ctx), action, Ipv4Address.UNSPECIFIED, Ipv4Address.LIMITED_BROADCAST)
                    }
                )
                keyword(name = "host", help = "A single host address") {
                    arg(
                        matcher = CliMatcher.Ipv4Arg("srcIp", helpText = "Host address"),
                        executor = { ctx ->
                            addStandardAclEntry(ctx, resolveAclName(ctx), action, ctx.getIpv4("srcIp"), Ipv4Address.UNSPECIFIED)
                        }
                    )
                }
                arg(
                    matcher = CliMatcher.Ipv4Arg("srcIp", helpText = "Address to match"),
                    executor = { ctx ->
                        addStandardAclEntry(ctx, resolveAclName(ctx), action, ctx.getIpv4("srcIp"), Ipv4Address.UNSPECIFIED)
                    }
                ) {
                    arg(
                        matcher = CliMatcher.Ipv4Arg("wc", helpText = "Wildcard bits"),
                        executor = { ctx ->
                            addStandardAclEntry(ctx, resolveAclName(ctx), action, ctx.getIpv4("srcIp"), ctx.getIpv4("wc"))
                        }
                    )
                }
            }
        }
    }

    private fun addStandardAclEntry(
        ctx: CliCommandContext,
        aclName: String,
        action: AclAction,
        srcIp: Ipv4Address,
        srcWc: Ipv4Address
    ): CliActionResult {
        val r = ctx.device as? RouterDevice
            ?: return CliActionResult("% Access lists require a Layer 3 router.", isError = true)
        val acl = r.aclEngine.getOrCreate(aclName, AclType.STANDARD)
        acl.entries.add(
            AclEntry(
                sequence = acl.nextSequence(),
                action = action,
                protocol = "ip",
                srcIp = srcIp,
                srcWildcard = srcWc
            )
        )
        return CliActionResult()
    }

    private fun addExtendedAclRuleNodes(parent: CommandNode, resolveAclName: (CliCommandContext) -> String) {
        for ((kw, action) in listOf("permit" to AclAction.PERMIT, "deny" to AclAction.DENY)) {
            parent.keyword(name = kw, help = "Specify packets to $kw") {
                for (proto in listOf("ip", "icmp", "tcp", "udp")) {
                    keyword(name = proto, help = "Match $proto protocol packets") {
                        arg(
                            matcher = CliMatcher.RestOfLineArg("spec", helpText = "<src> <dst> [eq|neq|gt|lt <port>]"),
                            executor = { ctx ->
                                parseAndAddExtendedAclEntry(ctx, resolveAclName(ctx), action, proto, ctx.getString("spec"))
                            }
                        )
                    }
                }
            }
        }
    }

    private fun parseAndAddExtendedAclEntry(
        ctx: CliCommandContext,
        aclName: String,
        action: AclAction,
        proto: String,
        spec: String
    ): CliActionResult {
        val r = ctx.device as? RouterDevice
            ?: return CliActionResult("% Access lists require a Layer 3 router.", isError = true)
        val tokens = spec.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        var idx = 0

        fun parseAddr(): Pair<Ipv4Address, Ipv4Address>? {
            if (idx >= tokens.size) return null
            val tok = tokens[idx].lowercase()
            return when (tok) {
                "any" -> {
                    idx++
                    Ipv4Address.UNSPECIFIED to Ipv4Address.LIMITED_BROADCAST
                }
                "host" -> {
                    val ip = tokens.getOrNull(idx + 1)?.let { Ipv4Address.parseOrNull(it) } ?: return null
                    idx += 2
                    ip to Ipv4Address.UNSPECIFIED
                }
                else -> {
                    val ip = Ipv4Address.parseOrNull(tokens[idx]) ?: return null
                    val wc = tokens.getOrNull(idx + 1)?.let { Ipv4Address.parseOrNull(it) } ?: return null
                    idx += 2
                    ip to wc
                }
            }
        }

        val (srcIp, srcWc) = parseAddr()
            ?: return CliActionResult("% Invalid extended ACL source address in '$spec'.", isError = true)
        val (dstIp, dstWc) = parseAddr()
            ?: return CliActionResult("% Invalid extended ACL destination address in '$spec'.", isError = true)

        var portOp: PortOperator? = null
        var portNum: Int? = null
        if (idx < tokens.size) {
            portOp = when (tokens[idx].lowercase()) {
                "eq" -> PortOperator.EQ
                "neq" -> PortOperator.NEQ
                "gt" -> PortOperator.GT
                "lt" -> PortOperator.LT
                else -> return CliActionResult("% Invalid port operator '${tokens[idx]}'.", isError = true)
            }
            val rawPort = tokens.getOrNull(idx + 1)
                ?: return CliActionResult("% Incomplete command.", isError = true)
            portNum = rawPort.toIntOrNull() ?: when (rawPort.lowercase()) {
                "ftp" -> 21
                "ssh" -> 22
                "telnet" -> 23
                "smtp" -> 25
                "domain", "dns" -> 53
                "www", "http" -> 80
                "https" -> 443
                else -> return CliActionResult("% Invalid port '$rawPort'.", isError = true)
            }
        }

        val acl = r.aclEngine.getOrCreate(aclName, AclType.EXTENDED)
        acl.entries.add(
            AclEntry(
                sequence = acl.nextSequence(),
                action = action,
                protocol = proto,
                srcIp = srcIp,
                srcWildcard = srcWc,
                dstIp = dstIp,
                dstWildcard = dstWc,
                dstPortOp = portOp,
                dstPort = portNum
            )
        )
        return CliActionResult()
    }

    private fun l3RoutingTableOf(device: com.mobiletracer.engine.device.CiscoIosDevice): com.mobiletracer.engine.l3.RoutingTable? =
        when (device) {
            is RouterDevice -> device.routingTable
            is com.mobiletracer.engine.device.MultilayerSwitchDevice -> device.routingTable
            else -> null
        }
}
