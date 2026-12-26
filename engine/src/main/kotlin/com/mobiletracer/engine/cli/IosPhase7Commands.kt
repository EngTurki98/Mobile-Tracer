package com.mobiletracer.engine.cli

import com.mobiletracer.engine.device.RedistributionRule
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.l3.AclAction
import com.mobiletracer.engine.l3.DistributeListRule
import com.mobiletracer.engine.l3.IpsecTransformSet
import com.mobiletracer.engine.l3.PingReplyStatus
import com.mobiletracer.engine.l3.PingSummary
import com.mobiletracer.engine.l3.PrefixListEntry
import com.mobiletracer.engine.l3.QosEngine
import com.mobiletracer.engine.l3.StaticIpv4RouteConfig
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.SubnetMask
import com.mobiletracer.engine.physical.NetworkInterface

/**
 * Phase 7 CCNP Enterprise Cisco IOS CLI commands registered onto [IosCommandRegistry]:
 * - Multi-Area OSPF Virtual Links (`area <id> virtual-link <rid>`)
 * - BGP (`router bgp`, `neighbor` / `peer-group`, `next-hop-self`, `route-reflector-client`, `update-source`, `route-map in|out`, `show ip bgp`)
 * - Mutual Route Redistribution (`redistribute ospf|eigrp|bgp|static|connected`), Prefix-Lists, Distribute-Lists, Route-Maps, PBR
 * - VRF-Lite (`ip vrf`, `ip vrf forwarding`, `ip route vrf`, `ping vrf`, `show ip route vrf`, `show ip vrf`)
 * - GRE Tunnels (`interface tunnel`, `tunnel source|destination|mode|key`) & IPsec Site-to-Site VPN (`crypto isakmp`, `crypto ipsec`, `crypto map`)
 * - QoS MQC (`class-map`, `policy-map`, `service-policy`, `show policy-map interface`)
 * - AAA (`aaa new-model`, `aaa authentication login default`, `tacacs-server`, `radius-server`)
 */
internal object IosPhase7Commands {

    fun addExecCommands(root: CommandNode) {
        // `ping vrf <vrfName> <targetIp>`
        root.keyword(name = "ping", help = "Send echo messages") {
            keyword(name = "vrf", help = "Select VPN Routing/Forwarding instance") {
                arg(matcher = CliMatcher.WordArg("vrfName", helpText = "VRF name")) {
                    arg(
                        matcher = CliMatcher.Ipv4Arg("targetIp", helpText = "Destination IPv4 address"),
                        allowPipe = true,
                        executor = { ctx -> executeVrfPing(ctx, ctx.getString("vrfName")) }
                    )
                }
            }
        }
    }

    fun addShowCommands(showNode: CommandNode) {
        showNode.keyword(name = "ip", help = "IP information") {
            keyword(
                name = "bgp",
                help = "BGP information",
                allowPipe = true,
                executor = { ctx ->
                    val r = ctx.device as? RouterDevice
                        ?: return@keyword CliActionResult("% BGP requires a Layer 3 router.", isError = true)
                    val rid = r.bgpEngine.effectiveRouterId(r.interfaces.values)
                    CliActionResult(output = r.bgpEngine.formatShowIpBgp(rid))
                }
            ) {
                keyword(
                    name = "summary",
                    help = "Summary of BGP neighbor status",
                    allowPipe = true,
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice
                            ?: return@keyword CliActionResult("% BGP requires a Layer 3 router.", isError = true)
                        val rid = r.bgpEngine.effectiveRouterId(r.interfaces.values)
                        CliActionResult(output = r.bgpEngine.formatShowIpBgpSummary(rid))
                    }
                )
            }
            keyword(name = "route", help = "IP routing table") {
                keyword(name = "vrf", help = "Display routes for a VPN Routing/Forwarding instance") {
                    arg(
                        matcher = CliMatcher.WordArg("vrfName", helpText = "VRF name"),
                        allowPipe = true,
                        executor = { ctx ->
                            val r = ctx.device as? RouterDevice
                                ?: return@arg CliActionResult("% Routing table requires a Layer 3 router.", isError = true)
                            val vrf = ctx.getString("vrfName")
                            CliActionResult(output = r.routingTable.formatShowIpRoute(r.connectedIpv4Routes(), vrfName = vrf))
                        }
                    )
                }
            }
            keyword(
                name = "vrf",
                help = "VPN Routing/Forwarding instance information",
                allowPipe = true,
                executor = { ctx ->
                    val r = ctx.device as? RouterDevice
                        ?: return@keyword CliActionResult("% VRF requires a Layer 3 router.", isError = true)
                    CliActionResult(output = r.formatShowIpVrf())
                }
            )
            keyword(
                name = "prefix-list",
                help = "Build a prefix list",
                allowPipe = true,
                executor = { ctx ->
                    val r = ctx.device as? RouterDevice
                        ?: return@keyword CliActionResult("% Prefix-lists require a Layer 3 router.", isError = true)
                    CliActionResult(output = r.policyEngine.formatShowPrefixLists())
                }
            )
        }

        showNode.keyword(
            name = "route-map",
            help = "route-map information",
            allowPipe = true,
            executor = { ctx ->
                val r = ctx.device as? RouterDevice
                    ?: return@keyword CliActionResult("% Route-maps require a Layer 3 router.", isError = true)
                CliActionResult(output = r.policyEngine.formatShowRouteMap())
            }
        )

        showNode.keyword(name = "crypto", help = "Encryption module") {
            keyword(name = "isakmp", help = "Show ISAKMP information") {
                keyword(
                    name = "sa",
                    help = "Show all current IKE SAs",
                    allowPipe = true,
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice
                            ?: return@keyword CliActionResult("% Crypto requires a Layer 3 router.", isError = true)
                        CliActionResult(output = r.tunnelIpsecEngine.formatShowCryptoIsakmpSa())
                    }
                )
            }
            keyword(name = "ipsec", help = "Show IPsec information") {
                keyword(
                    name = "sa",
                    help = "Show active IPsec SAs",
                    allowPipe = true,
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice
                            ?: return@keyword CliActionResult("% Crypto requires a Layer 3 router.", isError = true)
                        CliActionResult(output = r.tunnelIpsecEngine.formatShowCryptoIpsecSa())
                    }
                )
            }
        }

        showNode.keyword(name = "policy-map", help = "Show QoS Policy Map") {
            keyword(name = "interface", help = "Show QoS policy-map statistics on an interface") {
                arg(
                    matcher = CliMatcher.InterfaceArg("iface", allowSubinterface = true),
                    allowPipe = true,
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice
                            ?: return@arg CliActionResult("% QoS requires a Layer 3 router.", isError = true)
                        CliActionResult(output = r.qosEngine.formatShowPolicyMapInterface(ctx.getInterface("iface")))
                    }
                )
            }
        }
    }

    fun addGlobalConfigCommands(root: CommandNode) {
        // `ip vrf <name>`, `ip prefix-list ...`, `ip route vrf <name> ...`
        root.keyword(name = "ip", help = "Global IP configuration subcommands", negatable = true) {
            keyword(name = "vrf", help = "Configure an IP VPN Routing/Forwarding instance", negatable = true) {
                arg(
                    matcher = CliMatcher.WordArg("vrfName", helpText = "VRF name"),
                    negatable = true,
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice
                            ?: return@arg CliActionResult("% VRF requires a Layer 3 router.", isError = true)
                        val name = ctx.getString("vrfName")
                        r.vrfs.add(name)
                        CliActionResult(newMode = CliMode.VrfConfig(name))
                    },
                    negateExecutor = { ctx ->
                        val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                        val name = ctx.getString("vrfName")
                        r.vrfs.remove(name)
                        r.interfaces.values.filter { it.vrfName == name }.forEach { it.vrfName = "default" }
                        CliActionResult()
                    }
                )
            }

            keyword(name = "prefix-list", help = "Build a prefix list", negatable = true) {
                arg(
                    matcher = CliMatcher.WordArg("plName", helpText = "Name of a prefix list"),
                    negatable = true,
                    negateExecutor = { ctx ->
                        (ctx.device as? RouterDevice)?.policyEngine?.prefixLists?.remove(ctx.getString("plName"))
                        CliActionResult()
                    }
                ) {
                    arg(
                        matcher = CliMatcher.RestOfLineArg("spec", helpText = "[seq <n>] permit|deny A.B.C.D/len [ge <n>] [le <n>]"),
                        executor = { ctx -> parsePrefixListCommand(ctx) }
                    )
                }
            }

            keyword(name = "route", help = "Establish static routes", negatable = true) {
                keyword(name = "vrf", help = "Configure static route for a VRF", negatable = true) {
                    arg(matcher = CliMatcher.WordArg("vrfName", helpText = "VRF name"), negatable = true) {
                        arg(matcher = CliMatcher.Ipv4Arg("net", helpText = "Destination prefix"), negatable = true) {
                            arg(matcher = CliMatcher.SubnetMaskArg("mask", helpText = "Destination prefix mask"), negatable = true) {
                                arg(
                                    matcher = CliMatcher.Ipv4Arg("nextHop", helpText = "Forwarding router's address"),
                                    negatable = true,
                                    executor = { ctx ->
                                        val r = ctx.device as? RouterDevice
                                            ?: return@arg CliActionResult("% VRF routing requires a Layer 3 router.", isError = true)
                                        val mask = ctx.getSubnetMask("mask")
                                        r.routingTable.addStaticIpv4(
                                            StaticIpv4RouteConfig(
                                                network = ctx.getIpv4("net").networkAddress(mask),
                                                mask = mask,
                                                nextHopIp = ctx.getIpv4("nextHop"),
                                                vrfName = ctx.getString("vrfName")
                                            )
                                        )
                                        CliActionResult()
                                    }
                                )
                                arg(
                                    matcher = CliMatcher.InterfaceArg("iface", allowSubinterface = true),
                                    negatable = true,
                                    executor = { ctx ->
                                        val r = ctx.device as? RouterDevice
                                            ?: return@arg CliActionResult("% VRF routing requires a Layer 3 router.", isError = true)
                                        val mask = ctx.getSubnetMask("mask")
                                        r.routingTable.addStaticIpv4(
                                            StaticIpv4RouteConfig(
                                                network = ctx.getIpv4("net").networkAddress(mask),
                                                mask = mask,
                                                egressInterface = ctx.getInterface("iface"),
                                                vrfName = ctx.getString("vrfName")
                                            )
                                        )
                                        CliActionResult()
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        // `crypto isakmp ...`, `crypto ipsec ...`, `crypto map ...`
        root.keyword(name = "crypto", help = "Encryption module", negatable = true) {
            keyword(name = "isakmp", help = "Configure ISAKMP policy", negatable = true) {
                keyword(name = "policy", help = "Set policy for an ISAKMP protection suite") {
                    arg(
                        matcher = CliMatcher.IntRangeArg("prio", 1, 10000, helpText = "Priority of protection suite"),
                        executor = { ctx ->
                            val r = ctx.device as? RouterDevice
                                ?: return@arg CliActionResult("% Crypto requires a Layer 3 router.", isError = true)
                            val p = ctx.getInt("prio")
                            r.tunnelIpsecEngine.getOrCreateIsakmpPolicy(p)
                            CliActionResult(newMode = CliMode.IsakmpPolicyConfig(p))
                        }
                    )
                }
                keyword(name = "key", help = "Set pre-shared key for remote peer") {
                    arg(matcher = CliMatcher.WordArg("psk", helpText = "Pre-shared key")) {
                        keyword(name = "address", help = "Specify peer IPv4 address") {
                            arg(
                                matcher = CliMatcher.Ipv4Arg("peerIp", helpText = "Peer IP address"),
                                executor = { ctx ->
                                    val r = ctx.device as? RouterDevice
                                        ?: return@arg CliActionResult("% Crypto requires a Layer 3 router.", isError = true)
                                    r.tunnelIpsecEngine.isakmpKeys[ctx.getIpv4("peerIp")] = ctx.getString("psk")
                                    CliActionResult()
                                }
                            )
                        }
                    }
                }
            }
            keyword(name = "ipsec", help = "Configure IPsec policy") {
                keyword(name = "transform-set", help = "Define transform and settings") {
                    arg(matcher = CliMatcher.WordArg("tsName", helpText = "Transform set tag")) {
                        arg(matcher = CliMatcher.WordArg("enc", helpText = "ESP encryption transform (e.g. esp-aes)")) {
                            arg(
                                matcher = CliMatcher.WordArg("auth", helpText = "ESP auth transform (e.g. esp-sha-hmac)"),
                                executor = { ctx ->
                                    val r = ctx.device as? RouterDevice
                                        ?: return@arg CliActionResult("% Crypto requires a Layer 3 router.", isError = true)
                                    val name = ctx.getString("tsName")
                                    r.tunnelIpsecEngine.transformSets[name] = IpsecTransformSet(
                                        name = name,
                                        espEncryption = ctx.getString("enc"),
                                        espAuth = ctx.getString("auth")
                                    )
                                    CliActionResult()
                                }
                            )
                        }
                    }
                }
            }
            keyword(name = "map", help = "Enter a crypto map") {
                arg(matcher = CliMatcher.WordArg("mapName", helpText = "Crypto map tag")) {
                    arg(matcher = CliMatcher.IntRangeArg("seq", 1, 65535, helpText = "Sequence number")) {
                        keyword(
                            name = "ipsec-isakmp",
                            help = "IPsec w/ISAKMP",
                            executor = { ctx ->
                                val r = ctx.device as? RouterDevice
                                    ?: return@keyword CliActionResult("% Crypto requires a Layer 3 router.", isError = true)
                                val name = ctx.getString("mapName")
                                val seq = ctx.getInt("seq")
                                r.tunnelIpsecEngine.getOrCreateCryptoMapEntry(name, seq)
                                CliActionResult(newMode = CliMode.CryptoMapConfig(name, seq))
                            }
                        )
                    }
                }
            }
        }

        // AAA (`aaa new-model`, `aaa authentication login default ...`, `tacacs-server`, `radius-server`)
        root.keyword(name = "aaa", help = "Authentication, Authorization and Accounting", negatable = true) {
            keyword(
                name = "new-model",
                help = "Enable Access Control",
                negatable = true,
                executor = { ctx ->
                    (ctx.device as? RouterDevice)?.aaaEngine?.newModelEnabled = true
                    CliActionResult()
                },
                negateExecutor = { ctx ->
                    (ctx.device as? RouterDevice)?.aaaEngine?.newModelEnabled = false
                    CliActionResult()
                }
            )
            keyword(name = "authentication", help = "Authentication configurations parameters") {
                keyword(name = "login", help = "Set authentication lists for logins") {
                    keyword(name = "default", help = "The default authentication list") {
                        arg(
                            matcher = CliMatcher.RestOfLineArg("methods", helpText = "group tacacs+|radius [local]"),
                            executor = { ctx ->
                                val r = ctx.device as? RouterDevice
                                    ?: return@arg CliActionResult("% AAA requires a Layer 3 router.", isError = true)
                                val tokens = ctx.getString("methods").trim().split(Regex("\\s+"))
                                val parsed = mutableListOf<String>()
                                var i = 0
                                while (i < tokens.size) {
                                    when (tokens[i].lowercase()) {
                                        "group" -> {
                                            val grp = tokens.getOrNull(i + 1)?.lowercase()
                                            if (grp != null) parsed.add(grp)
                                            i += 2
                                        }
                                        "local", "none" -> {
                                            parsed.add(tokens[i].lowercase())
                                            i++
                                        }
                                        else -> i++
                                    }
                                }
                                r.aaaEngine.loginMethodList.clear()
                                r.aaaEngine.loginMethodList.addAll(parsed)
                                CliActionResult()
                            }
                        )
                    }
                }
            }
        }

        root.keyword(name = "tacacs-server", help = "Modify TACACS query parameters", negatable = true) {
            keyword(name = "host", help = "Specify a TACACS server") {
                arg(matcher = CliMatcher.Ipv4Arg("hostIp", helpText = "IP address of TACACS server")) {
                    keyword(name = "key", help = "Set TACACS+ encryption key") {
                        arg(
                            matcher = CliMatcher.WordArg("secret", helpText = "Shared secret"),
                            executor = { ctx ->
                                val r = ctx.device as? RouterDevice
                                    ?: return@arg CliActionResult("% AAA requires a Layer 3 router.", isError = true)
                                r.aaaEngine.addServer("tacacs+", ctx.getIpv4("hostIp"), ctx.getString("secret"))
                                CliActionResult()
                            }
                        )
                    }
                }
            }
        }

        root.keyword(name = "radius-server", help = "Modify RADIUS query parameters", negatable = true) {
            keyword(name = "host", help = "Specify a RADIUS server") {
                arg(matcher = CliMatcher.Ipv4Arg("hostIp", helpText = "IP address of RADIUS server")) {
                    keyword(name = "key", help = "Set RADIUS encryption key") {
                        arg(
                            matcher = CliMatcher.WordArg("secret", helpText = "Shared secret"),
                            executor = { ctx ->
                                val r = ctx.device as? RouterDevice
                                    ?: return@arg CliActionResult("% AAA requires a Layer 3 router.", isError = true)
                                r.aaaEngine.addServer("radius", ctx.getIpv4("hostIp"), ctx.getString("secret"))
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
        root.keyword(name = "ip", help = "Interface Internet Protocol config commands", negatable = true) {
            keyword(name = "vrf", help = "VPN Routing/Forwarding parameters on the interface", negatable = true) {
                keyword(
                    name = "forwarding",
                    help = "Configure forwarding table",
                    negatable = true,
                    negateExecutor = { ctx ->
                        forEachTargetInterface(ctx) { it.vrfName = "default" }
                        CliActionResult()
                    }
                ) {
                    arg(
                        matcher = CliMatcher.WordArg("vrfName", helpText = "VRF name"),
                        executor = { ctx ->
                            val r = ctx.device as? RouterDevice
                                ?: return@arg CliActionResult("% VRF requires a Layer 3 router.", isError = true)
                            val vrf = ctx.getString("vrfName")
                            r.vrfs.add(vrf)
                            forEachTargetInterface(ctx) { it.vrfName = vrf }
                            CliActionResult()
                        }
                    )
                }
            }

            keyword(name = "policy", help = "Enable policy routing", negatable = true) {
                keyword(
                    name = "route-map",
                    help = "Policy route-map",
                    negatable = true,
                    negateExecutor = { ctx ->
                        val r = ctx.device as? RouterDevice ?: return@keyword CliActionResult()
                        forEachTargetInterface(ctx) { r.policyEngine.interfacePbrMaps.remove(it.name) }
                        CliActionResult()
                    }
                ) {
                    arg(
                        matcher = CliMatcher.WordArg("rmName", helpText = "Route-map name"),
                        executor = { ctx ->
                            val r = ctx.device as? RouterDevice
                                ?: return@arg CliActionResult("% PBR requires a Layer 3 router.", isError = true)
                            val rm = ctx.getString("rmName")
                            forEachTargetInterface(ctx) { r.policyEngine.interfacePbrMaps[it.name] = rm }
                            CliActionResult()
                        }
                    )
                }
            }
        }

        // GRE Tunnel interface commands: `tunnel source|destination|mode|key`
        root.keyword(name = "tunnel", help = "Protocol-over-protocol tunneling", negatable = true) {
            keyword(name = "source", help = "Source of tunnel packets") {
                arg(
                    matcher = CliMatcher.Ipv4Arg("srcIp", helpText = "IP address"),
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                        val ip = ctx.getIpv4("srcIp")
                        forEachTargetInterface(ctx) {
                            val cfg = r.tunnelIpsecEngine.getOrCreateGreTunnel(it.name)
                            cfg.sourceIp = ip
                            cfg.sourceInterface = null
                        }
                        CliActionResult()
                    }
                )
                arg(
                    matcher = CliMatcher.InterfaceArg("srcIf", allowSubinterface = true),
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                        val srcIf = ctx.getInterface("srcIf")
                        forEachTargetInterface(ctx) {
                            val cfg = r.tunnelIpsecEngine.getOrCreateGreTunnel(it.name)
                            cfg.sourceInterface = srcIf
                            cfg.sourceIp = null
                        }
                        CliActionResult()
                    }
                )
            }
            keyword(name = "destination", help = "Destination of tunnel") {
                arg(
                    matcher = CliMatcher.Ipv4Arg("dstIp", helpText = "IP address"),
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                        val dst = ctx.getIpv4("dstIp")
                        forEachTargetInterface(ctx) {
                            r.tunnelIpsecEngine.getOrCreateGreTunnel(it.name).destinationIp = dst
                        }
                        CliActionResult()
                    }
                )
            }
            keyword(name = "mode", help = "Tunnel encapsulation method") {
                keyword(name = "gre", help = "Generic route encapsulation protocol") {
                    keyword(name = "ip", help = "Over IP", executor = { ctx ->
                        val r = ctx.device as? RouterDevice ?: return@keyword CliActionResult()
                        forEachTargetInterface(ctx) { r.tunnelIpsecEngine.getOrCreateGreTunnel(it.name).mode = "gre ip" }
                        CliActionResult()
                    })
                }
            }
            keyword(name = "key", help = "Security or selector key") {
                arg(
                    matcher = CliMatcher.IntRangeArg("key", 0, Int.MAX_VALUE, helpText = "Tunnel key"),
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                        val k = ctx.getInt("key")
                        forEachTargetInterface(ctx) { r.tunnelIpsecEngine.getOrCreateGreTunnel(it.name).tunnelKey = k }
                        CliActionResult()
                    }
                )
            }
        }

        // `crypto map <name>` on interface
        root.keyword(name = "crypto", help = "Encryption/Decryption commands", negatable = true) {
            keyword(
                name = "map",
                help = "Assign a crypto map",
                negatable = true,
                negateExecutor = { ctx ->
                    val r = ctx.device as? RouterDevice ?: return@keyword CliActionResult()
                    forEachTargetInterface(ctx) { r.tunnelIpsecEngine.interfaceCryptoMaps.remove(it.name) }
                    CliActionResult()
                }
            ) {
                arg(
                    matcher = CliMatcher.WordArg("mapName", helpText = "Crypto map tag"),
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice
                            ?: return@arg CliActionResult("% Crypto map requires a Layer 3 router.", isError = true)
                        val name = ctx.getString("mapName")
                        forEachTargetInterface(ctx) { r.tunnelIpsecEngine.interfaceCryptoMaps[it.name] = name }
                        CliActionResult()
                    }
                )
            }
        }

        // `service-policy input|output <pmap>`
        root.keyword(name = "service-policy", help = "Configure QoS Service Policy", negatable = true) {
            keyword(name = "input", help = "Assign policy-map to the input of an interface", negatable = true) {
                arg(
                    matcher = CliMatcher.WordArg("pmap", helpText = "Policy-map name"),
                    negatable = true,
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice
                            ?: return@arg CliActionResult("% QoS requires a Layer 3 router.", isError = true)
                        val p = ctx.getString("pmap")
                        forEachTargetInterface(ctx) { r.qosEngine.inputPolicies[it.name] = p }
                        CliActionResult()
                    },
                    negateExecutor = { ctx ->
                        val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                        forEachTargetInterface(ctx) { r.qosEngine.inputPolicies.remove(it.name) }
                        CliActionResult()
                    }
                )
            }
            keyword(name = "output", help = "Assign policy-map to the output of an interface", negatable = true) {
                arg(
                    matcher = CliMatcher.WordArg("pmap", helpText = "Policy-map name"),
                    negatable = true,
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice
                            ?: return@arg CliActionResult("% QoS requires a Layer 3 router.", isError = true)
                        val p = ctx.getString("pmap")
                        forEachTargetInterface(ctx) { r.qosEngine.outputPolicies[it.name] = p }
                        CliActionResult()
                    },
                    negateExecutor = { ctx ->
                        val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                        forEachTargetInterface(ctx) { r.qosEngine.outputPolicies.remove(it.name) }
                        CliActionResult()
                    }
                )
            }
        }
    }

    fun addRouterConfigCommands(root: CommandNode) {
        // OSPF Virtual Link: `area <id> virtual-link <peerRid>`
        root.keyword(name = "area", help = "OSPF area parameters", negatable = true) {
            arg(matcher = CliMatcher.IntRangeArg("areaId", 0, 65535, helpText = "OSPF area ID")) {
                keyword(name = "virtual-link", help = "Define a virtual link and its parameters") {
                    arg(
                        matcher = CliMatcher.Ipv4Arg("peerRid", helpText = "ID (IP addr) associated with virtual link neighbor"),
                        executor = { ctx ->
                            val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                            val areaId = ctx.getInt("areaId")
                            val peer = ctx.getIpv4("peerRid")
                            r.ospfEngine.virtualLinkPeers.getOrPut(areaId) { linkedSetOf() }.add(peer)
                            r.ospfEngine.floodUpdatedLsdb(r.interfaces.values)
                            CliActionResult()
                        }
                    )
                }
            }
        }

        // BGP: `bgp router-id <ip>`
        root.keyword(name = "bgp", help = "BGP specific commands") {
            keyword(name = "router-id", help = "Override configured router identifier") {
                arg(
                    matcher = CliMatcher.Ipv4Arg("rid", helpText = "Manually configured router identifier"),
                    executor = { ctx ->
                        val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                        r.bgpEngine.configuredRouterId = ctx.getIpv4("rid")
                        CliActionResult()
                    }
                )
            }
        }

        // BGP `network <ip> mask <mask>` (merged onto existing `network` keyword!)
        root.keyword(name = "network", help = "Enable routing on an IP network", negatable = true) {
            arg(matcher = CliMatcher.Ipv4Arg("net", helpText = "Network number")) {
                keyword(name = "mask", help = "Network mask") {
                    arg(
                        matcher = CliMatcher.SubnetMaskArg("mask"),
                        executor = { ctx ->
                            val r = ctx.device as? RouterDevice ?: return@arg CliActionResult()
                            val net = ctx.getIpv4("net")
                            val mask = ctx.getSubnetMask("mask")
                            r.bgpEngine.originatedNetworks.add(net.networkAddress(mask) to mask)
                            r.bgpEngine.initiateSessionsAndAdvertise(r.interfaces, r.policyEngine, r.aclEngine)
                            CliActionResult()
                        }
                    )
                }
            }
        }

        // BGP `neighbor <ip|groupName> ...`
        root.keyword(name = "neighbor", help = "Specify a neighbor router", negatable = true) {
            arg(matcher = CliMatcher.WordArg("target", helpText = "Neighbor IP address or peer-group name")) {
                arg(
                    matcher = CliMatcher.RestOfLineArg("spec", helpText = "Neighbor configuration parameters"),
                    executor = { ctx -> parseBgpNeighborCommand(ctx) }
                )
            }
        }

        // Mutual Route Redistribution: `redistribute <ospf|eigrp|bgp|static|connected> ...`
        root.keyword(name = "redistribute", help = "Redistribute information from another routing protocol") {
            arg(
                matcher = CliMatcher.RestOfLineArg("spec", helpText = "Source protocol and options (metric, subnets, tag, route-map)"),
                executor = { ctx -> parseRedistributeCommand(ctx) }
            )
        }

        // Distribute-Lists: `distribute-list prefix <plist> in|out` or `distribute-list <acl> in|out`
        root.keyword(name = "distribute-list", help = "Filter networks in routing updates") {
            keyword(name = "prefix", help = "Filter prefixes in routing updates") {
                arg(matcher = CliMatcher.WordArg("plName", helpText = "Name of an IP prefix-list")) {
                    keyword(name = "in", help = "Filter incoming routing updates", executor = { ctx ->
                        addDistributeList(ctx, "in", aclName = null, prefixListName = ctx.getString("plName"))
                    })
                    keyword(name = "out", help = "Filter outgoing routing updates", executor = { ctx ->
                        addDistributeList(ctx, "out", aclName = null, prefixListName = ctx.getString("plName"))
                    })
                }
            }
            arg(matcher = CliMatcher.WordArg("aclName", helpText = "IP access list number or name")) {
                keyword(name = "in", help = "Filter incoming routing updates", executor = { ctx ->
                    addDistributeList(ctx, "in", aclName = ctx.getString("aclName"), prefixListName = null)
                })
                keyword(name = "out", help = "Filter outgoing routing updates", executor = { ctx ->
                    addDistributeList(ctx, "out", aclName = ctx.getString("aclName"), prefixListName = null)
                })
            }
        }
    }

    fun addRouteMapConfigCommands(root: CommandNode) {
        root.keyword(name = "match", help = "Match values from routing table") {
            keyword(name = "ip", help = "IP specific information") {
                keyword(name = "address", help = "Match address of route or match packet") {
                    keyword(name = "prefix-list", help = "Match entries of prefix-lists") {
                        arg(matcher = CliMatcher.WordArg("plName", helpText = "IP prefix-list name"), executor = { ctx ->
                            currentRouteMapClause(ctx)?.matchPrefixLists?.add(ctx.getString("plName"))
                            CliActionResult()
                        })
                    }
                    arg(matcher = CliMatcher.WordArg("aclName", helpText = "IP access-list number or name"), executor = { ctx ->
                        currentRouteMapClause(ctx)?.matchAclNames?.add(ctx.getString("aclName"))
                        CliActionResult()
                    })
                }
            }
            keyword(name = "tag", help = "Match tag of route") {
                arg(matcher = CliMatcher.IntRangeArg("tag", 0, Int.MAX_VALUE, helpText = "Tag value"), executor = { ctx ->
                    currentRouteMapClause(ctx)?.matchTags?.add(ctx.getInt("tag"))
                    CliActionResult()
                })
            }
        }

        root.keyword(name = "set", help = "Set values in destination routing protocol") {
            keyword(name = "local-preference", help = "BGP local preference path attribute") {
                arg(matcher = CliMatcher.IntRangeArg("lp", 0, Int.MAX_VALUE, helpText = "Preference value"), executor = { ctx ->
                    currentRouteMapClause(ctx)?.setLocalPreference = ctx.getInt("lp")
                    CliActionResult()
                })
            }
            keyword(name = "weight", help = "BGP weight for routing table") {
                arg(matcher = CliMatcher.IntRangeArg("wt", 0, 65535, helpText = "Weight value"), executor = { ctx ->
                    currentRouteMapClause(ctx)?.setWeight = ctx.getInt("wt")
                    CliActionResult()
                })
            }
            keyword(name = "metric", help = "Metric value for destination routing protocol") {
                arg(matcher = CliMatcher.IntRangeArg("m", 0, Int.MAX_VALUE, helpText = "Metric value"), executor = { ctx ->
                    currentRouteMapClause(ctx)?.setMetric = ctx.getInt("m").toLong()
                    CliActionResult()
                })
            }
            keyword(name = "metric-type", help = "Type of metric for destination routing protocol") {
                keyword(name = "type-1", help = "OSPF external type 1 metric", executor = { ctx ->
                    currentRouteMapClause(ctx)?.setMetricType = 1
                    CliActionResult()
                })
                keyword(name = "type-2", help = "OSPF external type 2 metric", executor = { ctx ->
                    currentRouteMapClause(ctx)?.setMetricType = 2
                    CliActionResult()
                })
            }
            keyword(name = "as-path", help = "Transform BGP AS_PATH attribute") {
                keyword(name = "prepend", help = "Prepend to the as-path") {
                    arg(matcher = CliMatcher.RestOfLineArg("asns", helpText = "AS numbers to prepend"), executor = { ctx ->
                        val asList = ctx.getString("asns").trim().split(Regex("\\s+")).mapNotNull { it.toIntOrNull() }
                        currentRouteMapClause(ctx)?.setAsPathPrepend?.addAll(asList)
                        CliActionResult()
                    })
                }
            }
            keyword(name = "tag", help = "Tag value for destination routing protocol") {
                arg(matcher = CliMatcher.IntRangeArg("tag", 0, Int.MAX_VALUE, helpText = "Tag value"), executor = { ctx ->
                    currentRouteMapClause(ctx)?.setTag = ctx.getInt("tag")
                    CliActionResult()
                })
            }
            keyword(name = "ip", help = "IP specific information") {
                keyword(name = "next-hop", help = "Next hop address") {
                    arg(matcher = CliMatcher.Ipv4Arg("nh", helpText = "IP address of next hop"), executor = { ctx ->
                        currentRouteMapClause(ctx)?.setIpNextHop = ctx.getIpv4("nh")
                        CliActionResult()
                    })
                }
            }
        }
    }

    fun addClassMapConfigCommands(root: CommandNode) {
        root.keyword(name = "match", help = "Classification criteria") {
            keyword(name = "access-group", help = "Access group") {
                keyword(name = "name", help = "Named access list") {
                    arg(matcher = CliMatcher.WordArg("aclName", helpText = "Access list name"), executor = { ctx ->
                        currentClassMap(ctx)?.matchAclNames?.add(ctx.getString("aclName"))
                        CliActionResult()
                    })
                }
                arg(matcher = CliMatcher.WordArg("aclNum", helpText = "Access list number or name"), executor = { ctx ->
                    currentClassMap(ctx)?.matchAclNames?.add(ctx.getString("aclNum"))
                    CliActionResult()
                })
            }
            keyword(name = "ip", help = "IP specific values") {
                keyword(name = "dscp", help = "Match IP DSCP") {
                    arg(matcher = CliMatcher.WordArg("dscp", helpText = "DSCP value (ef, af41, 0-63)"), executor = { ctx ->
                        val v = QosEngine.parseDscpValue(ctx.getString("dscp"))
                            ?: return@arg CliActionResult("% Invalid DSCP value.", isError = true)
                        currentClassMap(ctx)?.matchDscpValues?.add(v)
                        CliActionResult()
                    })
                }
            }
            keyword(name = "dscp", help = "Match DSCP in IPv4 packets") {
                arg(matcher = CliMatcher.WordArg("dscp", helpText = "DSCP value"), executor = { ctx ->
                    val v = QosEngine.parseDscpValue(ctx.getString("dscp"))
                        ?: return@arg CliActionResult("% Invalid DSCP value.", isError = true)
                    currentClassMap(ctx)?.matchDscpValues?.add(v)
                    CliActionResult()
                })
            }
            keyword(name = "protocol", help = "Configure NBAR protocol match") {
                arg(matcher = CliMatcher.WordArg("proto", helpText = "Protocol (icmp, tcp, udp, http, ssh, rtp)"), executor = { ctx ->
                    currentClassMap(ctx)?.matchProtocols?.add(ctx.getString("proto"))
                    CliActionResult()
                })
            }
        }
    }

    fun addPolicyMapConfigCommands(root: CommandNode) {
        root.keyword(name = "class", help = "Policy criteria") {
            arg(matcher = CliMatcher.WordArg("className", helpText = "Class-map name or class-default"), executor = { ctx ->
                val parent = ctx.session.mode as? CliMode.PolicyMapConfig ?: return@arg CliActionResult()
                val cname = ctx.getString("className")
                (ctx.device as? RouterDevice)?.qosEngine?.getOrCreatePolicyMap(parent.mapName)?.getOrCreateClass(cname)
                CliActionResult(newMode = CliMode.PolicyMapClassConfig(parent, cname))
            })
        }
    }

    fun addPolicyMapClassConfigCommands(root: CommandNode) {
        root.keyword(name = "set", help = "Set QoS values") {
            keyword(name = "ip", help = "Set IP specific values") {
                keyword(name = "dscp", help = "Set IP DSCP (DiffServ CodePoint)") {
                    arg(matcher = CliMatcher.WordArg("dscp", helpText = "DSCP value (ef, af41, cs3, 0-63)"), executor = { ctx ->
                        val v = QosEngine.parseDscpValue(ctx.getString("dscp"))
                            ?: return@arg CliActionResult("% Invalid DSCP value.", isError = true)
                        currentPolicyClass(ctx)?.setDscp = v
                        CliActionResult()
                    })
                }
            }
            keyword(name = "dscp", help = "Set DSCP in IPv4 packets") {
                arg(matcher = CliMatcher.WordArg("dscp", helpText = "DSCP value"), executor = { ctx ->
                    val v = QosEngine.parseDscpValue(ctx.getString("dscp"))
                        ?: return@arg CliActionResult("% Invalid DSCP value.", isError = true)
                    currentPolicyClass(ctx)?.setDscp = v
                    CliActionResult()
                })
            }
        }
        root.keyword(name = "priority", help = "Strict Scheduling Priority for this Class (LLQ)") {
            arg(matcher = CliMatcher.IntRangeArg("kbps", 1, 10_000_000, helpText = "Kilo Bits per second"), executor = { ctx ->
                currentPolicyClass(ctx)?.priorityKbps = ctx.getInt("kbps")
                CliActionResult()
            })
        }
        root.keyword(name = "bandwidth", help = "Guaranteed Bandwidth (CBWFQ)") {
            arg(matcher = CliMatcher.IntRangeArg("kbps", 1, 10_000_000, helpText = "Kilo Bits per second"), executor = { ctx ->
                currentPolicyClass(ctx)?.bandwidthKbps = ctx.getInt("kbps")
                CliActionResult()
            })
        }
        root.keyword(name = "police", help = "Police traffic rate") {
            arg(matcher = CliMatcher.IntRangeArg("bps", 1, Int.MAX_VALUE, helpText = "Bits per second"), executor = { ctx ->
                currentPolicyClass(ctx)?.policeBps = ctx.getInt("bps").toLong()
                CliActionResult()
            })
        }
        root.keyword(name = "shape", help = "Traffic Shaping") {
            keyword(name = "average", help = "Configure token bucket: CIR (bps)") {
                arg(matcher = CliMatcher.IntRangeArg("bps", 1, Int.MAX_VALUE, helpText = "Target Bit Rate (bps)"), executor = { ctx ->
                    currentPolicyClass(ctx)?.shapeAverageBps = ctx.getInt("bps").toLong()
                    CliActionResult()
                })
            }
        }
    }

    fun addVrfConfigCommands(root: CommandNode) {
        root.keyword(name = "rd", help = "Specify Route Distinguisher") {
            arg(matcher = CliMatcher.WordArg("rdVal", helpText = "ASN:nn or IP:nn"), executor = { CliActionResult() })
        }
    }

    fun addIsakmpConfigCommands(root: CommandNode) {
        root.keyword(name = "encryption", help = "Set encryption algorithm") {
            arg(matcher = CliMatcher.WordArg("alg", helpText = "aes, 3des, des"), executor = { ctx ->
                currentIsakmpPolicy(ctx)?.encryption = ctx.getString("alg")
                CliActionResult()
            })
        }
        root.keyword(name = "hash", help = "Set hash algorithm") {
            arg(matcher = CliMatcher.WordArg("alg", helpText = "sha, sha256, md5"), executor = { ctx ->
                currentIsakmpPolicy(ctx)?.hash = ctx.getString("alg")
                CliActionResult()
            })
        }
        root.keyword(name = "authentication", help = "Set authentication method") {
            arg(matcher = CliMatcher.WordArg("auth", helpText = "pre-share, rsa-sig"), executor = { ctx ->
                currentIsakmpPolicy(ctx)?.authMethod = ctx.getString("auth")
                CliActionResult()
            })
        }
        root.keyword(name = "group", help = "Set Diffie-Hellman group") {
            arg(matcher = CliMatcher.IntRangeArg("dh", 1, 24, helpText = "DH group"), executor = { ctx ->
                currentIsakmpPolicy(ctx)?.dhGroup = ctx.getInt("dh")
                CliActionResult()
            })
        }
    }

    fun addCryptoMapConfigCommands(root: CommandNode) {
        root.keyword(name = "set", help = "Set values for encryption/decryption") {
            keyword(name = "peer", help = "Allowed Encryption/Decryption peer") {
                arg(matcher = CliMatcher.Ipv4Arg("peerIp", helpText = "Peer IP address"), executor = { ctx ->
                    currentCryptoMapEntry(ctx)?.peerIp = ctx.getIpv4("peerIp")
                    CliActionResult()
                })
            }
            keyword(name = "transform-set", help = "Specify list of transform sets") {
                arg(matcher = CliMatcher.WordArg("tsName", helpText = "Transform set tag"), executor = { ctx ->
                    currentCryptoMapEntry(ctx)?.transformSetName = ctx.getString("tsName")
                    CliActionResult()
                })
            }
        }
        root.keyword(name = "match", help = "Match values") {
            keyword(name = "address", help = "Match address of packet to encrypt") {
                arg(matcher = CliMatcher.WordArg("aclName", helpText = "Access list number or name"), executor = { ctx ->
                    currentCryptoMapEntry(ctx)?.matchAclName = ctx.getString("aclName")
                    CliActionResult()
                })
            }
        }
    }

    // --- Parsing Helpers ---

    private fun parsePrefixListCommand(ctx: CliCommandContext): CliActionResult {
        val r = ctx.device as? RouterDevice
            ?: return CliActionResult("% Prefix-lists require a Layer 3 router.", isError = true)
        val pl = r.policyEngine.getOrCreatePrefixList(ctx.getString("plName"))
        val tokens = ctx.getString("spec").trim().split(Regex("\\s+"))
        var i = 0
        var seq = pl.nextSequence()
        if (tokens.getOrNull(i)?.equals("seq", ignoreCase = true) == true) {
            seq = tokens.getOrNull(i + 1)?.toIntOrNull() ?: return CliActionResult("% Invalid seq.", isError = true)
            i += 2
        }
        val action = when (tokens.getOrNull(i)?.lowercase()) {
            "permit" -> AclAction.PERMIT
            "deny" -> AclAction.DENY
            else -> return CliActionResult("% Expected permit or deny.", isError = true)
        }
        i++
        val cidr = tokens.getOrNull(i) ?: return CliActionResult("% Incomplete command.", isError = true)
        val slashIdx = cidr.indexOf('/')
        if (slashIdx <= 0) return CliActionResult("% Invalid prefix '$cidr' (expected A.B.C.D/len).", isError = true)
        val net = Ipv4Address.parseOrNull(cidr.substring(0, slashIdx))
            ?: return CliActionResult("% Invalid IPv4 network in '$cidr'.", isError = true)
        val len = cidr.substring(slashIdx + 1).toIntOrNull()?.takeIf { it in 0..32 }
            ?: return CliActionResult("% Invalid prefix length in '$cidr'.", isError = true)
        i++

        var ge: Int? = null
        var le: Int? = null
        while (i < tokens.size) {
            when (tokens[i].lowercase()) {
                "ge" -> {
                    ge = tokens.getOrNull(i + 1)?.toIntOrNull()
                    i += 2
                }
                "le" -> {
                    le = tokens.getOrNull(i + 1)?.toIntOrNull()
                    i += 2
                }
                else -> i++
            }
        }
        pl.entries.removeIf { it.sequence == seq }
        pl.entries.add(PrefixListEntry(seq, action, net.networkAddress(SubnetMask.fromPrefixLength(len)), len, ge, le))
        return CliActionResult()
    }

    private fun parseBgpNeighborCommand(ctx: CliCommandContext): CliActionResult {
        val r = ctx.device as? RouterDevice
            ?: return CliActionResult("% BGP requires a Layer 3 router.", isError = true)
        val target = ctx.getString("target")
        val tokens = ctx.getString("spec").trim().split(Regex("\\s+"))
        if (tokens.isEmpty()) return CliActionResult("% Incomplete command.", isError = true)

        val peerIp = Ipv4Address.parseOrNull(target)
        val kw = tokens[0].lowercase()

        // Peer-group creation or peer-group attribute assignment
        if (peerIp == null) {
            val pg = r.bgpEngine.getOrCreatePeerGroup(target)
            when (kw) {
                "peer-group" -> Unit
                "remote-as" -> pg.remoteAs = tokens.getOrNull(1)?.toIntOrNull()
                    ?: return CliActionResult("% Invalid AS number.", isError = true)
                "update-source" -> pg.updateSource = InterfaceName.parseOrNull(tokens.drop(1).joinToString(" "))
                    ?: return CliActionResult("% Invalid interface.", isError = true)
                "next-hop-self" -> pg.nextHopSelf = true
                "route-reflector-client" -> pg.routeReflectorClient = true
                "weight" -> pg.weight = tokens.getOrNull(1)?.toIntOrNull()
                "route-map" -> {
                    val rm = tokens.getOrNull(1) ?: return CliActionResult("% Incomplete command.", isError = true)
                    when (tokens.getOrNull(2)?.lowercase()) {
                        "in" -> pg.routeMapIn = rm
                        "out" -> pg.routeMapOut = rm
                        else -> return CliActionResult("% Specify 'in' or 'out'.", isError = true)
                    }
                }
                else -> return CliActionResult("% Unsupported neighbor peer-group option '$kw'.", isError = true)
            }
            r.bgpEngine.initiateSessionsAndAdvertise(r.interfaces, r.policyEngine, r.aclEngine)
            return CliActionResult()
        }

        // Specific IPv4 BGP neighbor
        val nbr = r.bgpEngine.getOrCreateNeighbor(peerIp)
        when (kw) {
            "remote-as" -> nbr.remoteAs = tokens.getOrNull(1)?.toIntOrNull()
                ?: return CliActionResult("% Invalid AS number.", isError = true)
            "peer-group" -> nbr.peerGroupName = tokens.getOrNull(1)
                ?: return CliActionResult("% Missing peer-group name.", isError = true)
            "update-source" -> nbr.updateSource = InterfaceName.parseOrNull(tokens.drop(1).joinToString(" "))
                ?: return CliActionResult("% Invalid interface.", isError = true)
            "next-hop-self" -> nbr.nextHopSelf = true
            "route-reflector-client" -> nbr.routeReflectorClient = true
            "ebgp-multihop" -> nbr.ebgpMultihop = tokens.getOrNull(1)?.toIntOrNull() ?: 255
            "weight" -> nbr.weight = tokens.getOrNull(1)?.toIntOrNull()
                ?: return CliActionResult("% Invalid weight.", isError = true)
            "route-map" -> {
                val rm = tokens.getOrNull(1) ?: return CliActionResult("% Incomplete command.", isError = true)
                when (tokens.getOrNull(2)?.lowercase()) {
                    "in" -> nbr.routeMapIn = rm
                    "out" -> nbr.routeMapOut = rm
                    else -> return CliActionResult("% Specify 'in' or 'out'.", isError = true)
                }
            }
            else -> return CliActionResult("% Unsupported BGP neighbor option '$kw'.", isError = true)
        }
        r.bgpEngine.initiateSessionsAndAdvertise(r.interfaces, r.policyEngine, r.aclEngine)
        return CliActionResult()
    }

    private fun parseRedistributeCommand(ctx: CliCommandContext): CliActionResult {
        val r = ctx.device as? RouterDevice
            ?: return CliActionResult("% Redistribution requires a Layer 3 router.", isError = true)
        val targetProto = (ctx.session.mode as? CliMode.RouterConfig)?.protocol
            ?: return CliActionResult("% Must be in router configuration mode.", isError = true)

        val tokens = ctx.getString("spec").trim().split(Regex("\\s+"))
        val srcProto = tokens.getOrNull(0)?.lowercase()
            ?: return CliActionResult("% Incomplete command.", isError = true)

        var i = 1
        if (srcProto in setOf("ospf", "eigrp", "bgp") && tokens.getOrNull(i)?.toIntOrNull() != null) {
            i++ // consume process ID / AS number
        }
        var seedMetric: Long? = null
        var metricType = 2
        var bwKbps = 100_000L
        var dlyTens = 10L
        var routeMap: String? = null
        var tag = 0

        while (i < tokens.size) {
            when (tokens[i].lowercase()) {
                "subnets" -> i++
                "metric" -> {
                    val v1 = tokens.getOrNull(i + 1)?.toLongOrNull()
                    val v2 = tokens.getOrNull(i + 2)?.toLongOrNull()
                    if (targetProto == "eigrp" && v1 != null && v2 != null) {
                        bwKbps = v1
                        dlyTens = v2
                        // Consume 5 EIGRP K-metric values (bw delay rel load mtu) if provided
                        i += 2
                        while (i < tokens.size && tokens[i].toLongOrNull() != null) i++
                    } else if (v1 != null) {
                        seedMetric = v1
                        i += 2
                    } else {
                        i++
                    }
                }
                "metric-type" -> {
                    metricType = tokens.getOrNull(i + 1)?.toIntOrNull() ?: 2
                    i += 2
                }
                "route-map" -> {
                    routeMap = tokens.getOrNull(i + 1)
                    i += 2
                }
                "tag" -> {
                    tag = tokens.getOrNull(i + 1)?.toIntOrNull() ?: 0
                    i += 2
                }
                else -> i++
            }
        }

        r.redistributionRules.removeIf { it.targetProtocol == targetProto && it.sourceProtocol == srcProto }
        r.redistributionRules.add(
            RedistributionRule(
                targetProtocol = targetProto,
                sourceProtocol = srcProto,
                seedMetric = seedMetric,
                metricType = metricType,
                seedBandwidthKbps = bwKbps,
                seedDelayTensUsec = dlyTens,
                routeMapName = routeMap,
                tag = tag
            )
        )
        r.runRedistribution()
        return CliActionResult()
    }

    private fun addDistributeList(
        ctx: CliCommandContext,
        direction: String,
        aclName: String?,
        prefixListName: String?
    ): CliActionResult {
        val r = ctx.device as? RouterDevice ?: return CliActionResult()
        val proto = (ctx.session.mode as? CliMode.RouterConfig)?.protocol ?: return CliActionResult()
        r.policyEngine.distributeLists.add(DistributeListRule(proto, direction, aclName, prefixListName))
        r.triggerRoutingConvergence()
        return CliActionResult()
    }

    private fun executeVrfPing(ctx: CliCommandContext, vrfName: String): CliActionResult {
        val r = ctx.device as? RouterDevice
            ?: return CliActionResult("% VRF ping requires a Layer 3 router.", isError = true)
        val sim = r.topology?.engine
            ?: return CliActionResult("% Device is not attached to a SimulationEngine.", isError = true)
        val targetIp = ctx.getIpv4("targetIp")
        var summary: PingSummary? = null
        r.startPing(targetIp = targetIp, count = 5, timeoutMs = 1_000L, intervalMs = 200L, vrfName = vrfName) {
            summary = it
        }
        val maxEnd = sim.currentTimeMs + 10_000L
        while (summary == null && sim.currentTimeMs < maxEnd && sim.pendingEventCount > 0) {
            sim.stepNextEvent()
        }
        val finalSummary = summary ?: return CliActionResult(output = ".....\nSuccess rate is 0 percent (0/5)")
        val symbols = finalSummary.probes.joinToString("") {
            when (it.status) {
                PingReplyStatus.SUCCESS -> "!"
                PingReplyStatus.DESTINATION_UNREACHABLE -> "U"
                else -> "."
            }
        }
        val pct = (finalSummary.received * 100) / finalSummary.sent.coerceAtLeast(1)
        return CliActionResult(output = "$symbols\nSuccess rate is $pct percent (${finalSummary.received}/${finalSummary.sent})")
    }

    private fun currentRouteMapClause(ctx: CliCommandContext) =
        (ctx.session.mode as? CliMode.RouteMapConfig)?.let { m ->
            val act = if (m.action.equals("deny", ignoreCase = true)) AclAction.DENY else AclAction.PERMIT
            (ctx.device as? RouterDevice)?.policyEngine?.getOrCreateRouteMap(m.mapName)?.getOrCreateClause(m.sequence, act)
        }

    private fun currentClassMap(ctx: CliCommandContext) =
        (ctx.session.mode as? CliMode.ClassMapConfig)?.let { m ->
            (ctx.device as? RouterDevice)?.qosEngine?.getOrCreateClassMap(m.mapName)
        }

    private fun currentPolicyClass(ctx: CliCommandContext) =
        (ctx.session.mode as? CliMode.PolicyMapClassConfig)?.let { m ->
            (ctx.device as? RouterDevice)?.qosEngine?.getOrCreatePolicyMap(m.parentPolicy.mapName)?.getOrCreateClass(m.className)
        }

    private fun currentIsakmpPolicy(ctx: CliCommandContext) =
        (ctx.session.mode as? CliMode.IsakmpPolicyConfig)?.let { m ->
            (ctx.device as? RouterDevice)?.tunnelIpsecEngine?.getOrCreateIsakmpPolicy(m.priority)
        }

    private fun currentCryptoMapEntry(ctx: CliCommandContext) =
        (ctx.session.mode as? CliMode.CryptoMapConfig)?.let { m ->
            (ctx.device as? RouterDevice)?.tunnelIpsecEngine?.getOrCreateCryptoMapEntry(m.mapName, m.sequence)
        }
}
