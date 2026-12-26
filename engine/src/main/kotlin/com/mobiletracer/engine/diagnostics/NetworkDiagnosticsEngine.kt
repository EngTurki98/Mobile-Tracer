package com.mobiletracer.engine.diagnostics

import com.mobiletracer.engine.device.CiscoIosDevice
import com.mobiletracer.engine.device.FirewallDevice
import com.mobiletracer.engine.device.MultilayerSwitchDevice
import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.physical.AdminState
import com.mobiletracer.engine.physical.NetworkInterface
import com.mobiletracer.engine.sim.PacketTraceAction
import com.mobiletracer.engine.sim.SimulationEngine
import kotlinx.serialization.Serializable

@Serializable
enum class DiagnosticSeverity { CRITICAL, WARNING, INFO }

/**
 * Evidence-backed network diagnostic finding generated exclusively from live [SimulationEngine]
 * topology, device configurations, protocol tables, and packet traces. Never fabricated.
 */
@Serializable
data class DiagnosticFinding(
    val id: String,
    val severity: DiagnosticSeverity,
    val category: String,
    val deviceId: String,
    val whatHappened: String,
    val whereItHappened: String,
    val whyItHappened: String,
    val evidence: String,
    val relevantConfig: String,
    val recommendedFixCli: List<String>,
    val expectedResult: String
)

/**
 * Genuine CCIE-grade automated troubleshooting engine.
 * Inspects real device state, link negotiation, VLAN/Trunk alignment, STP, EtherChannel,
 * OSPF adjacency parameters, IP/gateway consistency, MTU parity, and real packet drop traces.
 */
object NetworkDiagnosticsEngine {

    fun runFullAudit(engine: SimulationEngine): List<DiagnosticFinding> {
        val findings = mutableListOf<DiagnosticFinding>()
        var seq = 1

        // 1. Inspect every physical link & endpoint pair
        for (link in engine.topology.links.values) {
            val devA = engine.topology.getDevice(link.endpointADeviceId) ?: continue
            val devB = engine.topology.getDevice(link.endpointBDeviceId) ?: continue
            val ifA = devA.getInterface(link.endpointAInterface) ?: continue
            val ifB = devB.getInterface(link.endpointBInterface) ?: continue

            // 1a. Administratively shut down wired interfaces
            listOf(Triple(devA, ifA, devB), Triple(devB, ifB, devA)).forEach { (dev, iface, peer) ->
                if (iface.adminState == AdminState.ADMIN_DOWN) {
                    findings.add(
                        DiagnosticFinding(
                            id = "diag-${seq++}",
                            severity = DiagnosticSeverity.CRITICAL,
                            category = "Layer 1 / Interface Shutdown",
                            deviceId = dev.id.value,
                            whatHappened = "Interface ${iface.name.shortName} on ${dev.hostname} is administratively down",
                            whereItHappened = "${dev.hostname}:${iface.name.canonical} (connected to ${peer.hostname})",
                            whyItHappened = "The interface has 'shutdown' configured, preventing Layer 1 link bring-up and all traffic.",
                            evidence = "Status: ${iface.ciscoStatusString}; Link ${link.id.value} isUp=${link.isUp}",
                            relevantConfig = "interface ${iface.name.canonical}\n shutdown",
                            recommendedFixCli = listOf("configure terminal", "interface ${iface.name.canonical}", "no shutdown", "end"),
                            expectedResult = "${iface.name.shortName} transitions to up/up and link to ${peer.hostname} becomes operational."
                        )
                    )
                }
                if (iface.isErrDisabled) {
                    findings.add(
                        DiagnosticFinding(
                            id = "diag-${seq++}",
                            severity = DiagnosticSeverity.CRITICAL,
                            category = "Layer 2 Security / Err-Disable",
                            deviceId = dev.id.value,
                            whatHappened = "Port ${iface.name.shortName} on ${dev.hostname} is err-disabled (${iface.errDisableReason?.cliLabel})",
                            whereItHappened = "${dev.hostname}:${iface.name.canonical}",
                            whyItHappened = "A violation (${iface.errDisableReason?.cliLabel}) shut down the port to protect the network.",
                            evidence = "errDisableReason=${iface.errDisableReason}, rxDrops=${iface.counters.rxDrops}",
                            relevantConfig = "interface ${iface.name.canonical}\n ! Currently err-disabled (${iface.errDisableReason?.cliLabel})",
                            recommendedFixCli = listOf("configure terminal", "interface ${iface.name.canonical}", "shutdown", "no shutdown", "end"),
                            expectedResult = "Port exits err-disable state after resolving the offending device/BPDU source."
                        )
                    )
                }
            }

            // 1b. Physical link failure (speed mismatch, missing Serial DCE clock rate, wrong cable)
            if (!link.isUp && ifA.adminState == AdminState.UP && ifB.adminState == AdminState.UP &&
                !ifA.isErrDisabled && !ifB.isErrDisabled && devA.poweredOn && devB.poweredOn
            ) {
                val reason = link.lastFailureReason ?: "Physical Layer negotiation failed"
                val isClock = reason.contains("clock", ignoreCase = true)
                findings.add(
                    DiagnosticFinding(
                        id = "diag-${seq++}",
                        severity = DiagnosticSeverity.CRITICAL,
                        category = "Layer 1 / Physical Link",
                        deviceId = devA.id.value,
                        whatHappened = "Physical link between ${devA.hostname}:${ifA.name.shortName} and ${devB.hostname}:${ifB.name.shortName} is DOWN",
                        whereItHappened = "Link ${link.id.value} (${link.cableType.displayName})",
                        whyItHappened = reason,
                        evidence = "${devA.hostname}:${ifA.name.shortName}=${ifA.ciscoStatusString}, ${devB.hostname}:${ifB.name.shortName}=${ifB.ciscoStatusString}",
                        relevantConfig = if (isClock) "interface ${ifA.name.canonical}\n ! Missing clock rate on DCE end" else "speed/duplex/cable mismatch",
                        recommendedFixCli = if (isClock) {
                            listOf("configure terminal", "interface ${ifA.name.canonical}", "clock rate 64000", "no shutdown", "end")
                        } else {
                            listOf("configure terminal", "interface ${ifA.name.canonical}", "speed auto", "duplex auto", "end")
                        },
                        expectedResult = "Link negotiates cleanly to up/up with green status LEDs."
                    )
                )
            }

            // 1c. Switch-to-Switch Trunk Native VLAN mismatch & Trunk/Access mismatch
            if (devA is SwitchDevice && devB is SwitchDevice && link.isUp) {
                if (ifA.operationalTrunk != ifB.operationalTrunk && ifA.isSwitchport && ifB.isSwitchport) {
                    val accessDev = if (!ifA.operationalTrunk) devA else devB
                    val accessIf = if (!ifA.operationalTrunk) ifA else ifB
                    val trunkDev = if (ifA.operationalTrunk) devA else devB
                    val trunkIf = if (ifA.operationalTrunk) ifA else ifB
                    findings.add(
                        DiagnosticFinding(
                            id = "diag-${seq++}",
                            severity = DiagnosticSeverity.CRITICAL,
                            category = "Layer 2 / Trunk Mismatch",
                            deviceId = accessDev.id.value,
                            whatHappened = "Trunk/Access mode mismatch between ${trunkDev.hostname}:${trunkIf.name.shortName} (trunk) and ${accessDev.hostname}:${accessIf.name.shortName} (access)",
                            whereItHappened = "${accessDev.hostname}:${accessIf.name.canonical} ↔ ${trunkDev.hostname}:${trunkIf.name.canonical}",
                            whyItHappened = "One side is an 802.1Q trunk sending tagged frames while the peer is an access port dropping tagged frames.",
                            evidence = "${trunkDev.hostname}=${trunkIf.switchportMode.cliLabel} (trunk), ${accessDev.hostname}=${accessIf.switchportMode.cliLabel} (access VLAN ${accessIf.accessVlan.value})",
                            relevantConfig = "interface ${accessIf.name.canonical}\n switchport mode ${accessIf.switchportMode.cliLabel}",
                            recommendedFixCli = listOf("configure terminal", "interface ${accessIf.name.canonical}", "switchport mode trunk", "end"),
                            expectedResult = "Both ends operate as 802.1Q trunks and carry tagged VLAN frames."
                        )
                    )
                } else if (ifA.operationalTrunk && ifB.operationalTrunk && ifA.trunkNativeVlan != ifB.trunkNativeVlan) {
                    findings.add(
                        DiagnosticFinding(
                            id = "diag-${seq++}",
                            severity = DiagnosticSeverity.WARNING,
                            category = "Layer 2 / Native VLAN Mismatch",
                            deviceId = devB.id.value,
                            whatHappened = "802.1Q Native VLAN mismatch: ${devA.hostname} uses VLAN ${ifA.trunkNativeVlan.value}, ${devB.hostname} uses VLAN ${ifB.trunkNativeVlan.value}",
                            whereItHappened = "${devA.hostname}:${ifA.name.shortName} ↔ ${devB.hostname}:${ifB.name.shortName}",
                            whyItHappened = "Untagged frames sent on native VLAN ${ifA.trunkNativeVlan.value} are erroneously classified into VLAN ${ifB.trunkNativeVlan.value} on the peer (VLAN hopping & STP inconsistency).",
                            evidence = "${devA.hostname}:${ifA.name.shortName} native=${ifA.trunkNativeVlan.value}, ${devB.hostname}:${ifB.name.shortName} native=${ifB.trunkNativeVlan.value}",
                            relevantConfig = "interface ${ifB.name.canonical}\n switchport trunk native vlan ${ifB.trunkNativeVlan.value}",
                            recommendedFixCli = listOf("configure terminal", "interface ${ifB.name.canonical}", "switchport trunk native vlan ${ifA.trunkNativeVlan.value}", "end"),
                            expectedResult = "Both trunk endpoints agree on native VLAN ${ifA.trunkNativeVlan.value}."
                        )
                    )
                }

                // 1d. Unbundled EtherChannel member mismatch
                if (devA.etherChannel.isUnbundledChannelMember(ifA.name) || devB.etherChannel.isUnbundledChannelMember(ifB.name)) {
                    val mA = devA.etherChannel.groupForPort(ifA.name)?.memberModes?.get(ifA.name)?.cliKeyword ?: "none"
                    val mB = devB.etherChannel.groupForPort(ifB.name)?.memberModes?.get(ifB.name)?.cliKeyword ?: "none"
                    findings.add(
                        DiagnosticFinding(
                            id = "diag-${seq++}",
                            severity = DiagnosticSeverity.CRITICAL,
                            category = "Layer 2 / EtherChannel Mismatch",
                            deviceId = devA.id.value,
                            whatHappened = "EtherChannel bundle failed to form between ${devA.hostname}:${ifA.name.shortName} ($mA) and ${devB.hostname}:${ifB.name.shortName} ($mB)",
                            whereItHappened = "${devA.hostname}:${ifA.name.shortName} ↔ ${devB.hostname}:${ifB.name.shortName}",
                            whyItHappened = "Incompatible or non-initiating EtherChannel modes (e.g., passive+passive, auto+auto, or LACP vs PAgP) prevent bundling and drop all data frames.",
                            evidence = "${devA.hostname} mode=$mA (bundled=${!devA.etherChannel.isUnbundledChannelMember(ifA.name)}), ${devB.hostname} mode=$mB",
                            relevantConfig = "interface ${ifA.name.canonical}\n channel-group ${ifA.channelGroupId ?: 1} mode $mA",
                            recommendedFixCli = listOf("configure terminal", "interface ${ifA.name.canonical}", "channel-group ${ifA.channelGroupId ?: 1} mode active", "end"),
                            expectedResult = "LACP negotiates SU/P bundle state and Port-channel forwards traffic."
                        )
                    )
                }
            }

            // 1e. Layer 3 MTU Mismatch & OSPF Area/Subnet Mismatch between routers
            if (link.isUp && ifA.ipAddress != null && ifB.ipAddress != null) {
                if (ifA.mtuBytes != ifB.mtuBytes) {
                    findings.add(
                        DiagnosticFinding(
                            id = "diag-${seq++}",
                            severity = DiagnosticSeverity.WARNING,
                            category = "Layer 3 / MTU Mismatch",
                            deviceId = devB.id.value,
                            whatHappened = "Interface MTU mismatch: ${devA.hostname}:${ifA.name.shortName}=${ifA.mtuBytes}B vs ${devB.hostname}:${ifB.name.shortName}=${ifB.mtuBytes}B",
                            whereItHappened = "${devA.hostname}:${ifA.name.shortName} ↔ ${devB.hostname}:${ifB.name.shortName}",
                            whyItHappened = "Mismatched MTUs drop oversized frames and can stall OSPF ExStart DBD negotiation.",
                            evidence = "MTU ${ifA.mtuBytes} != ${ifB.mtuBytes}",
                            relevantConfig = "interface ${ifB.name.canonical}\n mtu ${ifB.mtuBytes}",
                            recommendedFixCli = listOf("configure terminal", "interface ${ifB.name.canonical}", "mtu ${ifA.mtuBytes}", "end"),
                            expectedResult = "Both routers agree on ${ifA.mtuBytes}-byte MTU."
                        )
                    )
                }
                if (ifA.ipAddress!!.networkAddress != ifB.ipAddress!!.networkAddress || ifA.ipAddress!!.mask != ifB.ipAddress!!.mask) {
                    findings.add(
                        DiagnosticFinding(
                            id = "diag-${seq++}",
                            severity = DiagnosticSeverity.CRITICAL,
                            category = "Layer 3 / Subnet Mismatch",
                            deviceId = devB.id.value,
                            whatHappened = "Connected L3 link subnet mismatch: ${ifA.ipAddress!!.toCidrString()} vs ${ifB.ipAddress!!.toCidrString()}",
                            whereItHappened = "${devA.hostname}:${ifA.name.shortName} ↔ ${devB.hostname}:${ifB.name.shortName}",
                            whyItHappened = "Directly connected Layer 3 interfaces must belong to the same IPv4 subnet to exchange ARP, OSPF/EIGRP hellos, and routed packets.",
                            evidence = "${devA.hostname}=${ifA.ipAddress!!.toCidrString()}, ${devB.hostname}=${ifB.ipAddress!!.toCidrString()}",
                            relevantConfig = "interface ${ifB.name.canonical}\n ip address ${ifB.ipAddress!!.address} ${ifB.ipAddress!!.mask}",
                            recommendedFixCli = listOf("configure terminal", "interface ${ifB.name.canonical}", "! Assign an IP inside ${ifA.ipAddress!!.networkAddress}/${ifA.ipAddress!!.mask.prefixLength}", "end"),
                            expectedResult = "Routers share the same subnet and can ping / form dynamic routing adjacencies."
                        )
                    )
                }
            }

            if (devA is RouterDevice && devB is RouterDevice && link.isUp) {
                val areaA = if (devA.ospfEngine.enabled) devA.ospfEngine.areaForInterface(ifA) else null
                val areaB = if (devB.ospfEngine.enabled) devB.ospfEngine.areaForInterface(ifB) else null
                if (areaA != null && areaB != null && areaA != areaB) {
                    findings.add(
                        DiagnosticFinding(
                            id = "diag-${seq++}",
                            severity = DiagnosticSeverity.CRITICAL,
                            category = "Routing / OSPF Area Mismatch",
                            deviceId = devB.id.value,
                            whatHappened = "OSPF Area ID mismatch: ${devA.hostname} Area $areaA vs ${devB.hostname} Area $areaB",
                            whereItHappened = "${devA.hostname}:${ifA.name.shortName} ↔ ${devB.hostname}:${ifB.name.shortName}",
                            whyItHappened = "RFC 2328 requires OSPF neighbors on the same link to advertise identical Area IDs in Hello packets.",
                            evidence = "${devA.hostname} OSPF area=$areaA, ${devB.hostname} OSPF area=$areaB",
                            relevantConfig = "router ospf ${devB.ospfEngine.processId}\n ! Interface ${ifB.name.shortName} is in area $areaB instead of area $areaA",
                            recommendedFixCli = listOf("configure terminal", "router ospf ${devB.ospfEngine.processId}", "network ${ifB.ipAddress?.networkAddress ?: "0.0.0.0"} 0.0.0.255 area $areaA", "end"),
                            expectedResult = "OSPF Hello packets match and adjacency converges to FULL."
                        )
                    )
                }
                if (areaA != null && ifA.name in devA.ospfEngine.passiveInterfaces && areaB != null) {
                    findings.add(
                        DiagnosticFinding(
                            id = "diag-${seq++}",
                            severity = DiagnosticSeverity.WARNING,
                            category = "Routing / OSPF Passive Interface",
                            deviceId = devA.id.value,
                            whatHappened = "OSPF passive-interface suppresses Hellos on router-to-router link ${devA.hostname}:${ifA.name.shortName}",
                            whereItHappened = "${devA.hostname}:${ifA.name.canonical} → ${devB.hostname}",
                            whyItHappened = "Passive interfaces do not transmit OSPF Hellos, preventing neighbor adjacency with ${devB.hostname}.",
                            evidence = "${ifA.name.shortName} is listed in passive-interface on ${devA.hostname}",
                            relevantConfig = "router ospf ${devA.ospfEngine.processId}\n passive-interface ${ifA.name.canonical}",
                            recommendedFixCli = listOf("configure terminal", "router ospf ${devA.ospfEngine.processId}", "no passive-interface ${ifA.name.canonical}", "end"),
                            expectedResult = "OSPF resumes sending Hellos on ${ifA.name.shortName} and forms FULL adjacency."
                        )
                    )
                }
            }
        }

        // 2. Inspect Endpoints (PCs/Servers) for missing IP, wrong-subnet gateway, or missing gateway router
        val allRouterIps = engine.topology.devices.values.flatMap { dev ->
            val ips = dev.interfaces.values.mapNotNull { it.ipAddress?.address }.toMutableList()
            if (dev is RouterDevice) {
                ips.addAll(dev.fhrpEngine.hsrpGroups.values.mapNotNull { it.virtualIp })
                ips.addAll(dev.fhrpEngine.vrrpGroups.values.mapNotNull { it.virtualIp })
            }
            ips
        }.toSet()

        for (dev in engine.topology.devices.values) {
            if (dev is PcDevice && dev.poweredOn) {
                val ipCfg = dev.ipv4Address
                val gw = dev.defaultGateway
                if (ipCfg == null && dev.nic.isUpUp) {
                    findings.add(
                        DiagnosticFinding(
                            id = "diag-${seq++}",
                            severity = DiagnosticSeverity.WARNING,
                            category = "Endpoint / Missing IPv4",
                            deviceId = dev.id.value,
                            whatHappened = "${dev.hostname} has an UP link but no IPv4 address configured",
                            whereItHappened = "${dev.hostname} (${dev.nicName.shortName})",
                            whyItHappened = "Without an IPv4 address (static or DHCP), the host cannot originate or reply to IPv4 packets.",
                            evidence = "ip=unassigned, link=${dev.nic.ciscoStatusString}",
                            relevantConfig = "PC IP Configuration: Static/DHCP unset",
                            recommendedFixCli = listOf("ipconfig /renew  (or configure Static IP in Desktop panel)"),
                            expectedResult = "${dev.hostname} obtains a valid IPv4 address and subnet mask."
                        )
                    )
                } else if (ipCfg != null && gw != null && !ipCfg.contains(gw)) {
                    findings.add(
                        DiagnosticFinding(
                            id = "diag-${seq++}",
                            severity = DiagnosticSeverity.CRITICAL,
                            category = "Endpoint / Wrong Default Gateway",
                            deviceId = dev.id.value,
                            whatHappened = "${dev.hostname}'s default gateway $gw is outside its local subnet ${ipCfg.toCidrString()}",
                            whereItHappened = "${dev.hostname} IP Configuration",
                            whyItHappened = "A host can only ARP for a default gateway inside its own broadcast domain/subnet.",
                            evidence = "Host=${ipCfg.toCidrString()}, Gateway=$gw (network mismatch)",
                            relevantConfig = "IP: ${ipCfg.address}, Mask: ${ipCfg.mask}, Gateway: $gw",
                            recommendedFixCli = listOf("Update ${dev.hostname} Default Gateway to a router/SVI IP inside ${ipCfg.networkAddress}/${ipCfg.mask.prefixLength}"),
                            expectedResult = "${dev.hostname} resolves gateway ARP and routes off-subnet traffic."
                        )
                    )
                } else if (ipCfg != null && gw != null && gw !in allRouterIps) {
                    findings.add(
                        DiagnosticFinding(
                            id = "diag-${seq++}",
                            severity = DiagnosticSeverity.WARNING,
                            category = "Endpoint / Unreachable Gateway IP",
                            deviceId = dev.id.value,
                            whatHappened = "${dev.hostname}'s gateway $gw is not configured on any Router/L3 Switch/HSRP VIP",
                            whereItHappened = "${dev.hostname} → Gateway $gw",
                            whyItHappened = "ARP requests for $gw will time out because no Layer 3 device owns that IP address.",
                            evidence = "Gateway $gw absent from all topology interfaces & FHRP virtual IPs",
                            relevantConfig = "Host Gateway: $gw",
                            recommendedFixCli = listOf("Configure $gw on the local Router interface or Catalyst L3 SVI (and 'no shutdown')"),
                            expectedResult = "Gateway answers ARP and forwards off-subnet traffic."
                        )
                    )
                }
            }

            // 3. Check L3 Multilayer Switch with SVIs but `ip routing` disabled
            if (dev is MultilayerSwitchDevice && !dev.ipRoutingEnabled) {
                val upSvis = dev.interfaces.values.count { it.name.type == com.mobiletracer.engine.model.InterfaceType.VLAN && it.ipAddress != null }
                if (upSvis >= 2) {
                    findings.add(
                        DiagnosticFinding(
                            id = "diag-${seq++}",
                            severity = DiagnosticSeverity.CRITICAL,
                            category = "Layer 3 / Inter-VLAN Routing Disabled",
                            deviceId = dev.id.value,
                            whatHappened = "${dev.hostname} has $upSvis Layer 3 SVIs configured but 'ip routing' is disabled",
                            whereItHappened = "${dev.hostname} Global Config",
                            whyItHappened = "Without global 'ip routing', a multilayer switch acts as a Layer 2 switch and will not route packets between VLAN SVIs.",
                            evidence = "SVIs configured=$upSvis, ipRoutingEnabled=false",
                            relevantConfig = "no ip routing",
                            recommendedFixCli = listOf("configure terminal", "ip routing", "end"),
                            expectedResult = "Inter-VLAN traffic routes across SVIs at wire speed."
                        )
                    )
                }
            }
        }

        // 4. Correlate real recent packet drops from SimulationEngine.traceHistory!
        val recentDrops = engine.traceHistory
            .filter { it.action == PacketTraceAction.DROPPED }
            .takeLast(8)
            .distinctBy { "${it.deviceId.value}|${it.summary.take(48)}" }
        for (drop in recentDrops) {
            val dev = engine.topology.getDevice(drop.deviceId)
            val cat = when {
                drop.summary.contains("ACL", ignoreCase = true) -> "Security / ACL Drop"
                drop.summary.contains("ASA Firewall", ignoreCase = true) -> "Security / ASA Stateful Drop"
                drop.summary.contains("STP", ignoreCase = true) -> "Layer 2 / STP Blocking"
                drop.summary.contains("DHCP Snooping", ignoreCase = true) -> "Layer 2 Security / DHCP Snooping"
                drop.summary.contains("DAI", ignoreCase = true) || drop.summary.contains("ARP Inspection", ignoreCase = true) -> "Layer 2 Security / DAI"
                drop.summary.contains("MTU", ignoreCase = true) -> "Layer 3 / MTU Drop"
                drop.summary.contains("QoS", ignoreCase = true) -> "QoS / Policer or Congestion Drop"
                drop.summary.contains("No route", ignoreCase = true) -> "Layer 3 / Missing Route"
                else -> "Packet Drop Observed"
            }
            findings.add(
                DiagnosticFinding(
                    id = "diag-${seq++}",
                    severity = DiagnosticSeverity.WARNING,
                    category = cat,
                    deviceId = drop.deviceId.value,
                    whatHappened = "${drop.protocolTag} packet dropped on ${dev?.hostname ?: drop.deviceId.value}",
                    whereItHappened = "${dev?.hostname ?: drop.deviceId.value}:${drop.interfaceName?.shortName ?: "-"} @ ${drop.timestampMs}ms",
                    whyItHappened = drop.summary,
                    evidence = "Live trace #${drop.traceId} (${drop.layer.label}): ${drop.summary}",
                    relevantConfig = "Inspect '${dev?.hostname ?: drop.deviceId.value}' via 'show running-config' and 'show logging'",
                    recommendedFixCli = when {
                        cat.contains("ACL") -> listOf("show access-lists", "! Review permit/deny order and implicit deny any")
                        cat.contains("ASA") -> listOf("show nameif", "show conn", "! Add ingress ACL permit for outside->inside flows if intended")
                        cat.contains("Missing Route") -> listOf("show ip route", "! Add static route or advertise subnet in OSPF/EIGRP/BGP")
                        else -> listOf("show logging", "show interfaces status")
                    },
                    expectedResult = "Legitimate traffic passes once the blocking policy or missing route is corrected."
                )
            )
        }

        return findings
    }
}
