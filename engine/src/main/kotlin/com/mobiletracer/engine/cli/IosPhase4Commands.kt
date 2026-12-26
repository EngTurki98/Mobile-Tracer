package com.mobiletracer.engine.cli

import com.mobiletracer.engine.device.MultilayerSwitchDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.l2.ChannelMode
import com.mobiletracer.engine.l2.PortSecurityViolationMode
import com.mobiletracer.engine.l2.StpMode
import com.mobiletracer.engine.l2.VlanListParser
import com.mobiletracer.engine.l2.VtpMode
import com.mobiletracer.engine.model.VlanId
import com.mobiletracer.engine.physical.ErrDisableReason
import com.mobiletracer.engine.physical.NetworkInterface
import com.mobiletracer.engine.physical.SwitchportMode

/**
 * Phase 4 CCNA L2/L3 Cisco IOS commands registered onto [IosCommandRegistry]:
 * - VLANs, 802.1Q Trunks, Native/Allowed/Voice VLAN, DTP, VTP (v1/v2/v3)
 * - STP / Rapid-PVST+ / MST, Priority, Root Primary/Secondary, PortFast, BPDU Guard, Root Guard
 * - EtherChannel (LACP / PAgP / Static)
 * - Port Security (static/sticky, protect/restrict/shutdown) & Err-Disable Recovery
 * - CDP / LLDP
 * - Router-on-a-Stick (`encapsulation dot1Q`) & L3 Switch (`no switchport`, SVIs)
 */
internal object IosPhase4Commands {

    fun addShowCommands(showNode: CommandNode) {
        showNode.keyword(name = "interfaces", help = "Interface status and configuration") {
            keyword(
                name = "trunk",
                help = "Show interface trunking information",
                allowPipe = true,
                executor = { ctx ->
                    val sw = ctx.device as? SwitchDevice
                        ?: return@keyword CliActionResult("% Command only supported on switches.", isError = true)
                    CliActionResult(output = sw.formatShowInterfacesTrunk())
                }
            )
            keyword(name = "status", help = "Show interface line status") {
                keyword(
                    name = "err-disabled",
                    help = "Show interfaces in err-disabled state",
                    allowPipe = true,
                    executor = { ctx ->
                        val errs = ctx.device.interfaces.values
                            .filter { it.isErrDisabled }
                            .sortedBy { it.name }
                        val out = buildString {
                            appendLine("Port      Name               Status       Reason               Err-disabled")
                            for (i in errs) {
                                appendLine(
                                    "${i.name.shortName.padEnd(9)} ${i.description.take(18).padEnd(18)} err-disabled ${(i.errDisableReason?.cliLabel ?: "").padEnd(20)} err-disabled"
                                )
                            }
                        }.trimEnd()
                        CliActionResult(output = out)
                    }
                )
            }
        }

        showNode.keyword(
            name = "spanning-tree",
            help = "Spanning tree topology",
            allowPipe = true,
            executor = { ctx ->
                val sw = ctx.device as? SwitchDevice
                    ?: return@keyword CliActionResult("% Spanning-tree only supported on switches.", isError = true)
                CliActionResult(output = sw.stpEngine.formatShowSpanningTree())
            }
        ) {
            keyword(name = "vlan", help = "VLAN Switch Spanning Trees") {
                arg(
                    matcher = CliMatcher.IntRangeArg("vlanId", 1, 4094, helpText = "VLAN ID"),
                    allowPipe = true,
                    executor = { ctx ->
                        val sw = ctx.device as? SwitchDevice
                            ?: return@arg CliActionResult("% Spanning-tree only supported on switches.", isError = true)
                        CliActionResult(output = sw.stpEngine.formatShowSpanningTree(VlanId(ctx.getInt("vlanId"))))
                    }
                )
            }
        }

        showNode.keyword(name = "etherchannel", help = "EtherChannel information") {
            keyword(
                name = "summary",
                help = "One-line summary per channel-group",
                allowPipe = true,
                executor = { ctx ->
                    val sw = ctx.device as? SwitchDevice
                        ?: return@keyword CliActionResult("% EtherChannel only supported on switches.", isError = true)
                    CliActionResult(output = sw.etherChannel.formatShowEtherChannelSummary())
                }
            )
        }

        showNode.keyword(name = "vtp", help = "VTP information") {
            keyword(
                name = "status",
                help = "VTP domain status",
                allowPipe = true,
                executor = { ctx ->
                    val sw = ctx.device as? SwitchDevice
                        ?: return@keyword CliActionResult("% VTP only supported on switches.", isError = true)
                    CliActionResult(output = sw.vtpEngine.formatShowVtpStatus(sw.vlans.size).trimEnd())
                }
            )
        }

        showNode.keyword(
            name = "port-security",
            help = "Show secure port information",
            allowPipe = true,
            executor = { ctx ->
                val sw = ctx.device as? SwitchDevice
                    ?: return@keyword CliActionResult("% Port-security only supported on switches.", isError = true)
                CliActionResult(output = sw.portSecurity.formatShowPortSecurity())
            }
        ) {
            keyword(name = "interface", help = "Show port-security for a specific interface") {
                arg(
                    matcher = CliMatcher.InterfaceArg("iface"),
                    allowPipe = true,
                    executor = { ctx ->
                        val sw = ctx.device as? SwitchDevice
                            ?: return@arg CliActionResult("% Port-security only supported on switches.", isError = true)
                        CliActionResult(output = sw.portSecurity.formatShowPortSecurity(ctx.getInterface("iface")))
                    }
                )
            }
        }

        showNode.keyword(name = "cdp", help = "CDP information") {
            keyword(
                name = "neighbors",
                help = "CDP neighbor entries",
                allowPipe = true,
                executor = { ctx ->
                    val now = ctx.device.topology?.engine?.currentTimeMs ?: 0L
                    CliActionResult(output = ctx.device.neighborDiscovery.formatShowCdpNeighbors(detail = false, nowMs = now))
                }
            ) {
                keyword(
                    name = "detail",
                    help = "Show detailed information",
                    allowPipe = true,
                    executor = { ctx ->
                        val now = ctx.device.topology?.engine?.currentTimeMs ?: 0L
                        CliActionResult(output = ctx.device.neighborDiscovery.formatShowCdpNeighbors(detail = true, nowMs = now))
                    }
                )
            }
        }

        showNode.keyword(name = "lldp", help = "LLDP information") {
            keyword(
                name = "neighbors",
                help = "Show LLDP neighbors",
                allowPipe = true,
                executor = { ctx ->
                    val now = ctx.device.topology?.engine?.currentTimeMs ?: 0L
                    CliActionResult(output = ctx.device.neighborDiscovery.formatShowLldpNeighbors(nowMs = now))
                }
            )
        }
    }

    fun addGlobalConfigCommands(globalRoot: CommandNode) {
        // VTP configuration
        globalRoot.keyword(name = "vtp", help = "Configure global VTP state", negatable = true) {
            keyword(name = "mode", help = "Configure VTP device mode") {
                keyword(name = "server", help = "Set the device to server mode", executor = { ctx ->
                    val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                    sw.vtpEngine.mode = VtpMode.SERVER
                    CliActionResult("Setting device to VTP Server mode.")
                })
                keyword(name = "client", help = "Set the device to client mode", executor = { ctx ->
                    val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                    sw.vtpEngine.mode = VtpMode.CLIENT
                    CliActionResult("Setting device to VTP Client mode.")
                })
                keyword(name = "transparent", help = "Set the device to transparent mode", executor = { ctx ->
                    val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                    sw.vtpEngine.mode = VtpMode.TRANSPARENT
                    CliActionResult("Setting device to VTP Transparent mode.")
                })
                keyword(name = "off", help = "Set the device to off mode", executor = { ctx ->
                    val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                    sw.vtpEngine.mode = VtpMode.OFF
                    CliActionResult("Setting device to VTP Off mode.")
                })
            }
            keyword(name = "domain", help = "Set the name of the VTP administrative domain") {
                arg(matcher = CliMatcher.WordArg("domain", helpText = "The ascii name for the VTP administrative domain"), executor = { ctx ->
                    val sw = ctx.device as? SwitchDevice ?: return@arg CliActionResult("% Switches only.", isError = true)
                    val prev = sw.vtpEngine.domainName
                    val next = ctx.getString("domain")
                    sw.vtpEngine.setDomain(next)
                    CliActionResult("Changing VTP domain name from ${prev.ifEmpty { "NULL" }} to $next")
                })
            }
            keyword(
                name = "password",
                help = "Set the password for the VTP administrative domain",
                negatable = true,
                negateExecutor = { ctx ->
                    (ctx.device as? SwitchDevice)?.vtpEngine?.password = null
                    CliActionResult("Clearing device VTP password.")
                }
            ) {
                arg(matcher = CliMatcher.WordArg("pw", helpText = "The ascii password for the VTP administrative domain"), executor = { ctx ->
                    val sw = ctx.device as? SwitchDevice ?: return@arg CliActionResult("% Switches only.", isError = true)
                    sw.vtpEngine.password = ctx.getString("pw")
                    CliActionResult("Setting device VTP password to ${ctx.getString("pw")}")
                })
            }
            keyword(name = "version", help = "Set the administrative domain to VTP version") {
                arg(matcher = CliMatcher.IntRangeArg("ver", 1, 3, helpText = "VTP version 1, 2, or 3"), executor = { ctx ->
                    val sw = ctx.device as? SwitchDevice ?: return@arg CliActionResult("% Switches only.", isError = true)
                    sw.vtpEngine.version = ctx.getInt("ver")
                    CliActionResult()
                })
            }
        }

        // Spanning Tree global configuration
        globalRoot.keyword(name = "spanning-tree", help = "Spanning Tree Subsystem", negatable = true) {
            keyword(name = "mode", help = "Spanning tree operating mode") {
                keyword(name = "pvst", help = "Per-Vlan spanning tree mode", executor = { ctx ->
                    val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                    sw.stpEngine.mode = StpMode.PVST
                    sw.stpEngine.instances.clear()
                    sw.syncSpanningTree()
                    CliActionResult()
                })
                keyword(name = "rapid-pvst", help = "Per-Vlan rapid spanning tree mode", executor = { ctx ->
                    val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                    sw.stpEngine.mode = StpMode.RAPID_PVST
                    sw.stpEngine.instances.clear()
                    sw.syncSpanningTree()
                    CliActionResult()
                })
                keyword(name = "mst", help = "Multiple spanning tree mode", executor = { ctx ->
                    val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                    sw.stpEngine.mode = StpMode.MST
                    sw.stpEngine.instances.clear()
                    sw.syncSpanningTree()
                    CliActionResult()
                })
            }
            keyword(name = "vlan", help = "VLAN Switch Spanning Tree", negatable = true) {
                arg(matcher = CliMatcher.IntRangeArg("vlanId", 1, 4094, helpText = "VLAN ID"), negatable = true) {
                    keyword(
                        name = "priority",
                        help = "Set the bridge priority for the spanning tree",
                        negatable = true,
                        negateExecutor = { ctx ->
                            val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                            sw.stpEngine.setVlanPriority(ctx.getInt("vlanId"), 32768)
                            sw.syncSpanningTree()
                            CliActionResult()
                        }
                    ) {
                        arg(matcher = CliMatcher.IntRangeArg("prio", 0, 61440, helpText = "Bridge priority in increments of 4096"), executor = { ctx ->
                            val sw = ctx.device as? SwitchDevice ?: return@arg CliActionResult("% Switches only.", isError = true)
                            val prio = ctx.getInt("prio")
                            if (prio % 4096 != 0) {
                                return@arg CliActionResult("% Bridge Priority must be in increments of 4096.", isError = true)
                            }
                            sw.stpEngine.setVlanPriority(ctx.getInt("vlanId"), prio)
                            sw.syncSpanningTree()
                            CliActionResult()
                        })
                    }
                    keyword(name = "root", help = "Configure switch as root") {
                        keyword(name = "primary", help = "Configure this switch as primary root for this spanning tree", executor = { ctx ->
                            val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                            sw.stpEngine.setVlanPriority(ctx.getInt("vlanId"), 24576)
                            sw.syncSpanningTree()
                            CliActionResult()
                        })
                        keyword(name = "secondary", help = "Configure switch as secondary root", executor = { ctx ->
                            val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                            sw.stpEngine.setVlanPriority(ctx.getInt("vlanId"), 28672)
                            sw.syncSpanningTree()
                            CliActionResult()
                        })
                    }
                }
            }
            keyword(name = "mst", help = "Multiple spanning tree configuration") {
                arg(matcher = CliMatcher.IntRangeArg("inst", 0, 15, helpText = "MST instance number")) {
                    keyword(name = "priority", help = "Set the bridge priority for MST instance") {
                        arg(matcher = CliMatcher.IntRangeArg("prio", 0, 61440, helpText = "Priority in increments of 4096"), executor = { ctx ->
                            val sw = ctx.device as? SwitchDevice ?: return@arg CliActionResult("% Switches only.", isError = true)
                            val prio = ctx.getInt("prio")
                            if (prio % 4096 != 0) return@arg CliActionResult("% Bridge Priority must be in increments of 4096.", isError = true)
                            sw.stpEngine.setVlanPriority(ctx.getInt("inst"), prio)
                            sw.syncSpanningTree()
                            CliActionResult()
                        })
                    }
                    keyword(name = "vlan", help = "Map VLAN list to MST instance") {
                        arg(matcher = CliMatcher.WordArg("vlanList", helpText = "VLAN list (e.g. 10,20-30)"), executor = { ctx ->
                            val sw = ctx.device as? SwitchDevice ?: return@arg CliActionResult("% Switches only.", isError = true)
                            val parsed = VlanListParser.parse(ctx.getString("vlanList"))
                                ?: return@arg CliActionResult("% Invalid VLAN list.", isError = true)
                            val inst = ctx.getInt("inst")
                            parsed.forEach { sw.stpEngine.mapVlanToMstInstance(it, inst) }
                            sw.syncSpanningTree()
                            CliActionResult()
                        })
                    }
                }
            }
        }

        // Err-disable recovery
        globalRoot.keyword(name = "errdisable", help = "Error disable", negatable = true) {
            keyword(name = "recovery", help = "Error disable recovery", negatable = true) {
                keyword(name = "cause", help = "Enable error disable recovery for application", negatable = true) {
                    keyword(
                        name = "psecure-violation",
                        help = "Enable timer to recover from psecure violation error disable state",
                        negatable = true,
                        executor = { ctx ->
                            ctx.device.errDisableRecoveryCauses.add(ErrDisableReason.PORT_SECURITY)
                            CliActionResult()
                        },
                        negateExecutor = { ctx ->
                            ctx.device.errDisableRecoveryCauses.remove(ErrDisableReason.PORT_SECURITY)
                            CliActionResult()
                        }
                    )
                    keyword(
                        name = "bpduguard",
                        help = "Enable timer to recover from BPDU Guard error disable state",
                        negatable = true,
                        executor = { ctx ->
                            ctx.device.errDisableRecoveryCauses.add(ErrDisableReason.BPDU_GUARD)
                            CliActionResult()
                        },
                        negateExecutor = { ctx ->
                            ctx.device.errDisableRecoveryCauses.remove(ErrDisableReason.BPDU_GUARD)
                            CliActionResult()
                        }
                    )
                }
                keyword(
                    name = "interval",
                    help = "Error disable recovery timer value",
                    negatable = true,
                    negateExecutor = { ctx ->
                        ctx.device.errDisableRecoveryIntervalMs = 300_000L
                        CliActionResult()
                    }
                ) {
                    arg(matcher = CliMatcher.IntRangeArg("secs", 30, 86400, helpText = "Timer interval in seconds"), executor = { ctx ->
                        ctx.device.errDisableRecoveryIntervalMs = ctx.getInt("secs").toLong() * 1_000L
                        CliActionResult()
                    })
                }
            }
        }

        // CDP & LLDP global toggles
        globalRoot.keyword(name = "cdp", help = "Global CDP configuration subcommands", negatable = true) {
            keyword(
                name = "run",
                help = "Enable CDP",
                negatable = true,
                executor = { ctx ->
                    ctx.device.neighborDiscovery.cdpEnabled = true
                    ctx.device.sendDiscoveryOnAllUpInterfaces()
                    CliActionResult()
                },
                negateExecutor = { ctx ->
                    ctx.device.neighborDiscovery.cdpEnabled = false
                    ctx.device.neighborDiscovery.cdpNeighbors.clear()
                    CliActionResult()
                }
            )
        }
        globalRoot.keyword(name = "lldp", help = "Global LLDP configuration subcommands", negatable = true) {
            keyword(
                name = "run",
                help = "Enable LLDP",
                negatable = true,
                executor = { ctx ->
                    ctx.device.neighborDiscovery.lldpEnabled = true
                    ctx.device.sendDiscoveryOnAllUpInterfaces()
                    CliActionResult()
                },
                negateExecutor = { ctx ->
                    ctx.device.neighborDiscovery.lldpEnabled = false
                    ctx.device.neighborDiscovery.lldpNeighbors.clear()
                    CliActionResult()
                }
            )
        }
    }

    fun addInterfaceConfigCommands(
        ifaceRoot: CommandNode,
        forEachTarget: (CliCommandContext, (NetworkInterface) -> Unit) -> Unit
    ) {
        // Router-on-a-Stick 802.1Q subinterface encapsulation
        ifaceRoot.keyword(name = "encapsulation", help = "Set encapsulation type for an interface", negatable = true) {
            keyword(
                name = "dot1Q",
                help = "IEEE 802.1Q Virtual LAN",
                negatable = true,
                negateExecutor = { ctx ->
                    forEachTarget(ctx) {
                        it.dot1qEncapsulationVlan = null
                        it.isDot1qNative = false
                    }
                    CliActionResult()
                }
            ) {
                arg(
                    matcher = CliMatcher.IntRangeArg("vlanId", 1, 4094, helpText = "IEEE 802.1Q VLAN ID"),
                    executor = { ctx ->
                        val vid = VlanId(ctx.getInt("vlanId"))
                        forEachTarget(ctx) {
                            it.dot1qEncapsulationVlan = vid
                            it.isDot1qNative = false
                        }
                        CliActionResult()
                    }
                ) {
                    keyword(
                        name = "native",
                        help = "Make this as native vlan",
                        executor = { ctx ->
                            val vid = VlanId(ctx.getInt("vlanId"))
                            forEachTarget(ctx) {
                                it.dot1qEncapsulationVlan = vid
                                it.isDot1qNative = true
                            }
                            CliActionResult()
                        }
                    )
                }
            }
        }

        // Switchport L2/L3 toggle (`no switchport` routed port) + mode + trunk + voice + port-security
        ifaceRoot.keyword(
            name = "switchport",
            help = "Set switching mode characteristics",
            negatable = true,
            executor = { ctx ->
                val l3 = ctx.device as? MultilayerSwitchDevice
                    ?: return@keyword CliActionResult()
                forEachTarget(ctx) { l3.setRoutedPortMode(it.name, routed = false) }
                CliActionResult()
            },
            negateExecutor = { ctx ->
                val l3 = ctx.device as? MultilayerSwitchDevice
                    ?: return@keyword CliActionResult("% Routed ports ('no switchport') require a Layer 3 switch.", isError = true)
                forEachTarget(ctx) { l3.setRoutedPortMode(it.name, routed = true) }
                CliActionResult()
            }
        ) {
            keyword(name = "mode", help = "Set trunking mode of the interface") {
                keyword(name = "access", help = "Set trunking mode to ACCESS unconditionally", executor = { ctx ->
                    val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                    forEachTarget(ctx) { sw.setSwitchportMode(it.name, SwitchportMode.ACCESS) }
                    CliActionResult()
                })
                keyword(name = "trunk", help = "Set trunking mode to TRUNK unconditionally", executor = { ctx ->
                    val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                    forEachTarget(ctx) { sw.setSwitchportMode(it.name, SwitchportMode.TRUNK) }
                    CliActionResult()
                })
                keyword(name = "dynamic", help = "Set trunking mode to dynamically negotiate access or trunk mode") {
                    keyword(name = "auto", help = "Set trunking mode dynamic negotiation parameter to AUTO", executor = { ctx ->
                        val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                        forEachTarget(ctx) { sw.setSwitchportMode(it.name, SwitchportMode.DYNAMIC_AUTO) }
                        CliActionResult()
                    })
                    keyword(name = "desirable", help = "Set trunking mode dynamic negotiation parameter to DESIRABLE", executor = { ctx ->
                        val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                        forEachTarget(ctx) { sw.setSwitchportMode(it.name, SwitchportMode.DYNAMIC_DESIRABLE) }
                        CliActionResult()
                    })
                }
            }

            keyword(name = "voice", help = "Voice appliance attributes", negatable = true) {
                keyword(
                    name = "vlan",
                    help = "Vlan for voice traffic",
                    negatable = true,
                    negateExecutor = { ctx ->
                        forEachTarget(ctx) { it.voiceVlan = null }
                        CliActionResult()
                    }
                ) {
                    arg(matcher = CliMatcher.IntRangeArg("vlanId", 1, 4094, helpText = "Vlan for voice traffic"), executor = { ctx ->
                        val vid = VlanId(ctx.getInt("vlanId"))
                        ctx.device.getOrCreateVlan(vid)
                        forEachTarget(ctx) { it.voiceVlan = vid }
                        (ctx.device as? SwitchDevice)?.syncSpanningTree()
                        CliActionResult()
                    })
                }
            }

            keyword(
                name = "nonegotiate",
                help = "Device will not engage in negotiation protocol on this interface",
                negatable = true,
                executor = { ctx ->
                    forEachTarget(ctx) { it.dtpNonegotiate = true }
                    CliActionResult()
                },
                negateExecutor = { ctx ->
                    forEachTarget(ctx) { it.dtpNonegotiate = false }
                    CliActionResult()
                }
            )

            keyword(name = "trunk", help = "Set trunking characteristics of the interface", negatable = true) {
                keyword(name = "encapsulation", help = "Set trunking encapsulation when interface is in trunking mode") {
                    keyword(name = "dot1q", help = "Interface uses only 802.1q trunking encapsulation", executor = { CliActionResult() })
                }
                keyword(name = "native", help = "Set trunking native characteristics when interface is in trunking mode", negatable = true) {
                    keyword(
                        name = "vlan",
                        help = "Set native VLAN when interface is in trunking mode",
                        negatable = true,
                        negateExecutor = { ctx ->
                            forEachTarget(ctx) { it.trunkNativeVlan = VlanId.DEFAULT }
                            CliActionResult()
                        }
                    ) {
                        arg(matcher = CliMatcher.IntRangeArg("vlanId", 1, 4094, helpText = "VLAN ID of the native VLAN"), executor = { ctx ->
                            val vid = VlanId(ctx.getInt("vlanId"))
                            forEachTarget(ctx) { it.trunkNativeVlan = vid }
                            CliActionResult()
                        })
                    }
                }
                keyword(name = "allowed", help = "Set allowed VLAN characteristics when interface is in trunking mode", negatable = true) {
                    keyword(
                        name = "vlan",
                        help = "Set allowed VLANs when interface is in trunking mode",
                        negatable = true,
                        negateExecutor = { ctx ->
                            forEachTarget(ctx) { it.allowedTrunkVlans = null }
                            (ctx.device as? SwitchDevice)?.syncSpanningTree()
                            CliActionResult()
                        }
                    ) {
                        keyword(name = "all", help = "All VLANs", executor = { ctx ->
                            forEachTarget(ctx) { it.allowedTrunkVlans = null }
                            (ctx.device as? SwitchDevice)?.syncSpanningTree()
                            CliActionResult()
                        })
                        keyword(name = "add", help = "Add VLANs to the current list") {
                            arg(matcher = CliMatcher.WordArg("vlanList", helpText = "VLAN list"), executor = { ctx ->
                                val parsed = VlanListParser.parse(ctx.getString("vlanList"))
                                    ?: return@arg CliActionResult("% Invalid VLAN list.", isError = true)
                                forEachTarget(ctx) {
                                    val set = it.allowedTrunkVlans ?: linkedSetOf<VlanId>().apply {
                                        for (v in 1..4094) add(VlanId(v))
                                    }
                                    set.addAll(parsed)
                                    it.allowedTrunkVlans = set
                                }
                                (ctx.device as? SwitchDevice)?.syncSpanningTree()
                                CliActionResult()
                            })
                        }
                        keyword(name = "remove", help = "Remove VLANs from the current list") {
                            arg(matcher = CliMatcher.WordArg("vlanList", helpText = "VLAN list"), executor = { ctx ->
                                val parsed = VlanListParser.parse(ctx.getString("vlanList"))
                                    ?: return@arg CliActionResult("% Invalid VLAN list.", isError = true)
                                forEachTarget(ctx) {
                                    val set = it.allowedTrunkVlans ?: linkedSetOf<VlanId>().apply {
                                        for (v in 1..4094) add(VlanId(v))
                                    }
                                    set.removeAll(parsed)
                                    it.allowedTrunkVlans = set
                                }
                                (ctx.device as? SwitchDevice)?.syncSpanningTree()
                                CliActionResult()
                            })
                        }
                        arg(matcher = CliMatcher.WordArg("vlanList", helpText = "VLAN IDs of allowed VLANs (e.g. 10,20,30-40)"), executor = { ctx ->
                            val parsed = VlanListParser.parse(ctx.getString("vlanList"))
                                ?: return@arg CliActionResult("% Invalid VLAN list.", isError = true)
                            forEachTarget(ctx) { it.allowedTrunkVlans = parsed.toMutableSet() }
                            (ctx.device as? SwitchDevice)?.syncSpanningTree()
                            CliActionResult()
                        })
                    }
                }
            }

            // Port Security
            keyword(
                name = "port-security",
                help = "Security related command",
                negatable = true,
                executor = { ctx ->
                    val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                    forEachTarget(ctx) { sw.portSecurity.configFor(it.name).enabled = true }
                    CliActionResult()
                },
                negateExecutor = { ctx ->
                    val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                    forEachTarget(ctx) { sw.portSecurity.configFor(it.name).enabled = false }
                    CliActionResult()
                }
            ) {
                keyword(name = "maximum", help = "Max secure addresses", negatable = true, negateExecutor = { ctx ->
                    val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                    forEachTarget(ctx) { sw.portSecurity.configFor(it.name).maxMacAddresses = 1 }
                    CliActionResult()
                }) {
                    arg(matcher = CliMatcher.IntRangeArg("max", 1, 132, helpText = "Maximum addresses"), executor = { ctx ->
                        val sw = ctx.device as? SwitchDevice ?: return@arg CliActionResult("% Switches only.", isError = true)
                        val max = ctx.getInt("max")
                        forEachTarget(ctx) { sw.portSecurity.configFor(it.name).maxMacAddresses = max }
                        CliActionResult()
                    })
                }
                keyword(name = "violation", help = "Security violation mode") {
                    keyword(name = "protect", help = "Security violation protect mode", executor = { ctx ->
                        val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                        forEachTarget(ctx) { sw.portSecurity.configFor(it.name).violationMode = PortSecurityViolationMode.PROTECT }
                        CliActionResult()
                    })
                    keyword(name = "restrict", help = "Security violation restrict mode", executor = { ctx ->
                        val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                        forEachTarget(ctx) { sw.portSecurity.configFor(it.name).violationMode = PortSecurityViolationMode.RESTRICT }
                        CliActionResult()
                    })
                    keyword(name = "shutdown", help = "Security violation shutdown mode", executor = { ctx ->
                        val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                        forEachTarget(ctx) { sw.portSecurity.configFor(it.name).violationMode = PortSecurityViolationMode.SHUTDOWN }
                        CliActionResult()
                    })
                }
                keyword(name = "mac-address", help = "Secure mac address", negatable = true) {
                    keyword(
                        name = "sticky",
                        help = "Configure dynamic secure addresses as sticky",
                        negatable = true,
                        executor = { ctx ->
                            val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                            forEachTarget(ctx) { sw.portSecurity.configFor(it.name).stickyEnabled = true }
                            CliActionResult()
                        },
                        negateExecutor = { ctx ->
                            val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                            forEachTarget(ctx) {
                                val cfg = sw.portSecurity.configFor(it.name)
                                cfg.stickyEnabled = false
                                cfg.stickyMacs.clear()
                            }
                            CliActionResult()
                        }
                    ) {
                        arg(matcher = CliMatcher.MacArg("mac"), executor = { ctx ->
                            val sw = ctx.device as? SwitchDevice ?: return@arg CliActionResult("% Switches only.", isError = true)
                            val mac = ctx.getMac("mac")
                            forEachTarget(ctx) {
                                val cfg = sw.portSecurity.configFor(it.name)
                                cfg.stickyEnabled = true
                                cfg.stickyMacs.add(mac)
                            }
                            CliActionResult()
                        })
                    }
                    arg(
                        matcher = CliMatcher.MacArg("mac"),
                        negatable = true,
                        executor = { ctx ->
                            val sw = ctx.device as? SwitchDevice ?: return@arg CliActionResult("% Switches only.", isError = true)
                            val mac = ctx.getMac("mac")
                            forEachTarget(ctx) { sw.portSecurity.configFor(it.name).staticMacs.add(mac) }
                            CliActionResult()
                        },
                        negateExecutor = { ctx ->
                            val sw = ctx.device as? SwitchDevice ?: return@arg CliActionResult("% Switches only.", isError = true)
                            val mac = ctx.getMac("mac")
                            forEachTarget(ctx) { sw.portSecurity.configFor(it.name).staticMacs.remove(mac) }
                            CliActionResult()
                        }
                    )
                }
            }
        }

        // Interface-level Spanning Tree toolkit (PortFast, BPDU Guard, Root Guard, Cost)
        ifaceRoot.keyword(name = "spanning-tree", help = "Spanning Tree Subsystem", negatable = true) {
            keyword(
                name = "portfast",
                help = "Enable an interface to move directly to forwarding on link up",
                negatable = true,
                executor = { ctx ->
                    val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                    forEachTarget(ctx) { sw.stpEngine.portConfig(it.name).portFast = true }
                    sw.syncSpanningTree()
                    CliActionResult()
                },
                negateExecutor = { ctx ->
                    val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                    forEachTarget(ctx) { sw.stpEngine.portConfig(it.name).portFast = false }
                    sw.syncSpanningTree()
                    CliActionResult()
                }
            )
            keyword(
                name = "bpduguard",
                help = "Don't accept BPDUs on this interface",
                negatable = true,
                negateExecutor = { ctx ->
                    val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                    forEachTarget(ctx) { sw.stpEngine.portConfig(it.name).bpduGuard = false }
                    CliActionResult()
                }
            ) {
                keyword(name = "enable", help = "Enable BPDU guard for this interface", executor = { ctx ->
                    val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                    forEachTarget(ctx) { sw.stpEngine.portConfig(it.name).bpduGuard = true }
                    CliActionResult()
                })
                keyword(name = "disable", help = "Disable BPDU guard for this interface", executor = { ctx ->
                    val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                    forEachTarget(ctx) { sw.stpEngine.portConfig(it.name).bpduGuard = false }
                    CliActionResult()
                })
            }
            keyword(name = "guard", help = "Change an interface's spanning tree guard mode", negatable = true) {
                keyword(
                    name = "root",
                    help = "Enable guard root for this interface",
                    negatable = true,
                    executor = { ctx ->
                        val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                        forEachTarget(ctx) { sw.stpEngine.portConfig(it.name).rootGuard = true }
                        CliActionResult()
                    },
                    negateExecutor = { ctx ->
                        val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                        forEachTarget(ctx) { sw.stpEngine.portConfig(it.name).rootGuard = false }
                        CliActionResult()
                    }
                )
                keyword(name = "none", help = "Disable guard for this interface", executor = { ctx ->
                    val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                    forEachTarget(ctx) { sw.stpEngine.portConfig(it.name).rootGuard = false }
                    CliActionResult()
                })
            }
            keyword(
                name = "cost",
                help = "Change an interface's spanning tree port path cost",
                negatable = true,
                negateExecutor = { ctx ->
                    val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                    forEachTarget(ctx) { sw.stpEngine.portConfig(it.name).customCost = null }
                    sw.syncSpanningTree()
                    CliActionResult()
                }
            ) {
                arg(matcher = CliMatcher.IntRangeArg("cost", 1, 200000, helpText = "Port path cost"), executor = { ctx ->
                    val sw = ctx.device as? SwitchDevice ?: return@arg CliActionResult("% Switches only.", isError = true)
                    val cost = ctx.getInt("cost")
                    forEachTarget(ctx) { sw.stpEngine.portConfig(it.name).customCost = cost }
                    sw.syncSpanningTree()
                    CliActionResult()
                })
            }
        }

        // EtherChannel channel-group
        ifaceRoot.keyword(
            name = "channel-group",
            help = "Etherchannel/port bundling configuration",
            negatable = true,
            negateExecutor = { ctx ->
                val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                forEachTarget(ctx) { sw.removeChannelGroup(it.name) }
                CliActionResult()
            }
        ) {
            arg(matcher = CliMatcher.IntRangeArg("group", 1, 48, helpText = "Channel group number"), negatable = true, negateExecutor = { ctx ->
                val sw = ctx.device as? SwitchDevice ?: return@arg CliActionResult("% Switches only.", isError = true)
                forEachTarget(ctx) { sw.removeChannelGroup(it.name) }
                CliActionResult()
            }) {
                keyword(name = "mode", help = "Etherchannel Mode of the interface") {
                    for (m in ChannelMode.entries) {
                        keyword(name = m.cliKeyword, help = "Enable ${m.protocol.displayName} (${m.cliKeyword})", executor = { ctx ->
                            val sw = ctx.device as? SwitchDevice ?: return@keyword CliActionResult("% Switches only.", isError = true)
                            val gid = ctx.getInt("group")
                            var errorMsg: String? = null
                            forEachTarget(ctx) { iface ->
                                val err = sw.configureChannelGroup(iface.name, gid, m)
                                if (err != null) errorMsg = err
                            }
                            if (errorMsg != null) CliActionResult(errorMsg!!, isError = true) else CliActionResult()
                        })
                    }
                }
            }
        }

        // Serial DCE clock rate
        ifaceRoot.keyword(name = "clock", help = "Configure serial interface clock", negatable = true) {
            keyword(
                name = "rate",
                help = "Configure serial interface clock speed",
                negatable = true,
                negateExecutor = { ctx ->
                    forEachTarget(ctx) { ctx.device.setInterfaceClockRate(it.name, null) }
                    CliActionResult()
                }
            ) {
                arg(
                    matcher = CliMatcher.IntRangeArg("bps", 1200, 4_000_000, helpText = "Speed (bits per second, e.g. 64000)"),
                    executor = { ctx ->
                        val bps = ctx.getInt("bps").toLong()
                        forEachTarget(ctx) { ctx.device.setInterfaceClockRate(it.name, bps) }
                        CliActionResult()
                    }
                )
            }
        }
    }
}
