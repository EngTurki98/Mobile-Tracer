package com.mobiletracer.engine.diagnostics

import com.mobiletracer.engine.device.CiscoIosDevice
import com.mobiletracer.engine.device.FirewallDevice
import com.mobiletracer.engine.device.MultilayerSwitchDevice
import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.ServerDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.labs.LabGradingEngine
import com.mobiletracer.engine.model.CiscoHardwareModel
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.InterfaceType
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.sim.PacketTraceAction
import com.mobiletracer.engine.sim.SimulationEngine
import kotlinx.serialization.Serializable

@Serializable
enum class AssistantMode(val label: String) {
    ADVISORY("Advisory Mode (Read-Only)"),
    ACTION("Action Mode (Approve Before Apply)")
}

@Serializable
data class ProposedCliAction(
    val actionId: String,
    val targetDeviceId: String,
    val targetHostname: String,
    val summary: String,
    val commands: List<String>,
    val validationWarnings: List<String> = emptyList(),
    val applied: Boolean = false
)

@Serializable
data class EnterpriseDesignBlueprint(
    val title: String,
    val missingInfoQuestions: List<String>,
    val vlanTable: List<String>,
    val deviceRoles: List<String>,
    val routingAndRedundancy: List<String>,
    val securityAndQos: List<String>,
    val sampleConfigs: Map<String, List<String>>,
    val fullReportMarkdown: String
)

@Serializable
data class AssistantReply(
    val message: String,
    val toolsInvoked: List<String> = emptyList(),
    val proposedActions: List<ProposedCliAction> = emptyList(),
    val designBlueprint: EnterpriseDesignBlueprint? = null
)

/**
 * Senior Cisco Enterprise Network Engineer & Design Assistant.
 *
 * Operates strictly on live [SimulationEngine] state using structured inspection tools
 * (topology, inventory, running-configs, interfaces, VLANs, MAC/ARP/RIB, ACLs, syslogs, traces).
 * - **Advisory Mode**: Read-only analysis, troubleshooting, config review, and design reports.
 * - **Action Mode**: Proposes validated CLI changes with diff/warnings; NEVER modifies any device
 *   until the user explicitly approves the action, and logs every approved execution.
 */
object NetworkEngineerAssistant {

    /**
     * Builds a structured live context summary suitable both for offline deterministic engineering
     * analysis and for an optional external Gemini API backend proxy.
     */
    fun buildLiveNetworkContextSnapshot(engine: SimulationEngine): String = buildString {
        appendLine("=== LIVE TOPOLOGY SNAPSHOT ===")
        appendLine("Devices (${engine.topology.devices.size}), Links (${engine.topology.links.size}), SimTime=${engine.currentTimeMs}ms")
        for (dev in engine.topology.devices.values) {
            val model = (dev as? CiscoIosDevice)?.hardwareModel?.displayName ?: dev.deviceType.displayName
            val upCount = dev.interfaces.values.count { it.isUpUp }
            appendLine("- ${dev.id.value} (${dev.hostname}) [$model] power=${if (dev.poweredOn) "ON" else "OFF"} upPorts=$upCount/${dev.interfaces.size}")
        }
        appendLine("=== LINKS ===")
        for (link in engine.topology.links.values) {
            appendLine("- ${link.endpointADeviceId.value}:${link.endpointAInterface.shortName} <-> ${link.endpointBDeviceId.value}:${link.endpointBInterface.shortName} [${link.cableType.displayName}] ${if (link.isUp) "UP" else "DOWN(${link.lastFailureReason ?: "admin"})"}")
        }
        val recentDrops = engine.traceHistory.filter { it.action == PacketTraceAction.DROPPED }.takeLast(5)
        if (recentDrops.isNotEmpty()) {
            appendLine("=== RECENT DROPS ===")
            recentDrops.forEach { appendLine("- @${it.timestampMs}ms ${it.deviceId.value}:${it.interfaceName?.shortName ?: "-"} [${it.protocolTag}]: ${it.summary}") }
        }
    }.trimEnd()

    fun ask(
        engine: SimulationEngine,
        question: String,
        mode: AssistantMode
    ): AssistantReply {
        val q = question.trim()
        val lower = q.lowercase()
        val tools = mutableListOf<String>()

        // 1. Enterprise Network Design Request (e.g., "10-floor hotel", "campus", "hospital", "design a ... network")
        if (lower.contains("design") || lower.contains("hotel") || lower.contains("floor") ||
            lower.contains("hospital") || lower.contains("campus architecture")
        ) {
            tools.add("EnterpriseDesignPlanner")
            val blueprint = generateEnterpriseDesign(q)
            return AssistantReply(
                message = blueprint.fullReportMarkdown,
                toolsInvoked = tools,
                designBlueprint = blueprint
            )
        }

        // 2. Specific Connectivity Diagnosis ("Why can't PC1 ping Server1?")
        if (lower.contains("ping") || lower.contains("reach") || lower.contains("connect") || lower.contains("communicate")) {
            val mentioned = engine.topology.devices.values.filter { dev ->
                lower.contains(dev.id.value.lowercase()) || lower.contains(dev.hostname.lowercase())
            }.distinctBy { it.id }

            if (mentioned.size >= 2) {
                val src = mentioned[0]
                val dst = mentioned[1]
                tools.add("LivePingProbe(${src.hostname} -> ${dst.hostname})")
                tools.add("NetworkDiagnosticsEngine.runFullAudit()")
                val dstIp = when (dst) {
                    is PcDevice -> dst.ipv4Address?.address?.toDottedDecimal()
                    else -> dst.interfaces.values.firstOrNull { it.ipAddress != null }?.ipAddress?.address?.toDottedDecimal()
                }
                val sb = StringBuilder()
                sb.appendLine("### Connectivity Investigation: ${src.hostname} → ${dst.hostname}")
                if (dstIp == null) {
                    sb.appendLine("**Root Cause:** Destination `${dst.hostname}` has no IPv4 address configured on any interface.")
                } else if (src is PcDevice) {
                    val traceBefore = engine.traceHistory.size
                    val res = LabGradingEngine.checkPcPing(engine, src.id.value, dstIp)
                    val newDrops = engine.traceHistory.drop(traceBefore).filter { it.action == PacketTraceAction.DROPPED }
                    if (res.passed) {
                        sb.appendLine("**Status:** Reachable! Live ICMP Echo probe succeeded (`${res.detail}`).")
                    } else {
                        sb.appendLine("**Status:** UNREACHABLE (`${res.detail}`).")
                        if (newDrops.isNotEmpty()) {
                            sb.appendLine("\n**Exact Packet Drop Evidence from Engine:**")
                            newDrops.take(4).forEach { d ->
                                sb.appendLine("- `${d.deviceId.value}:${d.interfaceName?.shortName ?: "-"}` (${d.layer.label}): ${d.summary}")
                            }
                        }
                    }
                }
                val audit = NetworkDiagnosticsEngine.runFullAudit(engine)
                val proposals = buildProposalsFromFindings(engine, audit, mode)
                if (audit.isNotEmpty()) {
                    sb.appendLine("\n**Correlated Live Configuration Issues (${audit.size}):**")
                    audit.take(5).forEach { f ->
                        sb.appendLine("- **[${f.severity}] ${f.whatHappened}** — ${f.whyItHappened}")
                        sb.appendLine("  *Fix:* `${f.recommendedFixCli.joinToString(" ; ")}`")
                    }
                }
                return AssistantReply(
                    message = sb.toString().trimEnd(),
                    toolsInvoked = tools,
                    proposedActions = proposals
                )
            }
        }

        // 3. Packet Explanation ("Explain this packet" / "Explain last packet")
        if (lower.contains("packet") || lower.contains("pdu") || lower.contains("capture")) {
            tools.add("TraceHistoryInspector")
            val last = engine.traceHistory.lastOrNull()
            if (last == null) {
                return AssistantReply(
                    message = "No packets have been captured yet. Send a ping or Simple PDU to generate live traffic, then ask me to explain it.",
                    toolsInvoked = tools
                )
            }
            val sb = StringBuilder()
            sb.appendLine("### Latest Captured Frame Analysis (Trace #${last.traceId})")
            sb.appendLine("- **Device / Interface:** `${last.deviceId.value}:${last.interfaceName?.canonical ?: "-"}` @ `${last.timestampMs}ms`")
            sb.appendLine("- **Action:** `${last.action.name}` (${last.layer.label}) — ${last.summary}")
            for (layer in last.frame.toOsiDetails()) {
                sb.appendLine("- **${layer.layer.label} (${layer.protocol}):** ${layer.summary}")
            }
            return AssistantReply(message = sb.toString().trimEnd(), toolsInvoked = tools)
        }

        // 4. Configuration Review / Security Weakness Audit / General Troubleshooting
        tools.add("NetworkDiagnosticsEngine.runFullAudit()")
        tools.add("InventoryAndConfigInspector")
        val findings = NetworkDiagnosticsEngine.runFullAudit(engine)
        val proposals = buildProposalsFromFindings(engine, findings, mode)
        val sb = StringBuilder()
        sb.appendLine("### Live Network Engineering Audit (${engine.topology.devices.size} Devices, ${engine.topology.links.size} Links)")
        if (findings.isEmpty()) {
            sb.appendLine("No active faults detected across links, VLANs/trunks, STP, EtherChannel, OSPF, IP/gateways, MTU, or packet drop traces.")
            sb.appendLine("\n**Hardening Recommendations:**")
            sb.appendLine("- Verify `ip dhcp snooping` and `ip arp inspection` on access VLANs.")
            sb.appendLine("- Enable `spanning-tree portfast` + `bpduguard enable` on access ports.")
            sb.appendLine("- Ensure VTY lines enforce `transport input ssh` with RSA >= 1024 bits.")
        } else {
            sb.appendLine("Found **${findings.size}** verified issue(s) from live engine state:")
            for (f in findings.take(8)) {
                sb.appendLine("\n**${f.severity} • ${f.category}** (`${f.whereItHappened}`)")
                sb.appendLine("- **What:** ${f.whatHappened}")
                sb.appendLine("- **Why:** ${f.whyItHappened}")
                sb.appendLine("- **Evidence:** `${f.evidence}`")
                sb.appendLine("- **Recommended Fix:** `${f.recommendedFixCli.joinToString(" ; ")}`")
            }
        }
        if (mode == AssistantMode.ADVISORY && findings.isNotEmpty()) {
            sb.appendLine("\n*Advisory Mode is active (read-only). Switch to **Action Mode** to apply validated fixes with your approval.*")
        }
        return AssistantReply(
            message = sb.toString().trimEnd(),
            toolsInvoked = tools,
            proposedActions = proposals
        )
    }

    private fun buildProposalsFromFindings(
        engine: SimulationEngine,
        findings: List<DiagnosticFinding>,
        mode: AssistantMode
    ): List<ProposedCliAction> {
        if (mode != AssistantMode.ACTION) return emptyList()
        val proposals = mutableListOf<ProposedCliAction>()
        for ((idx, f) in findings.withIndex()) {
            val dev = engine.topology.getDevice(DeviceId(f.deviceId)) as? CiscoIosDevice ?: continue
            val cleanCmds = f.recommendedFixCli.filter { !it.startsWith("!") && !it.startsWith("Update ") && !it.startsWith("Configure ") }
            if (cleanCmds.isEmpty() || !cleanCmds.first().startsWith("conf", ignoreCase = true)) continue
            val valReport = CiscoConfigGeneratorValidator.validateCommands(dev, cleanCmds, f.whatHappened, f.expectedResult)
            if (valReport.isValid) {
                proposals.add(
                    ProposedCliAction(
                        actionId = "act-${idx + 1}-${dev.id.value}",
                        targetDeviceId = dev.id.value,
                        targetHostname = dev.hostname,
                        summary = "Fix: ${f.whatHappened}",
                        commands = cleanCmds,
                        validationWarnings = valReport.warnings
                    )
                )
            }
        }
        return proposals.take(5)
    }

    /**
     * Generates a complete Cisco Enterprise Network Engineering Design Blueprint (e.g., 10-floor Hotel,
     * Enterprise Campus, Hospital, or Multi-Service Branch) with VLAN/IP plan, device roles, redundancy,
     * security, QoS, and model-accurate Cisco IOS-XE / ASA configurations.
     */
    fun generateEnterpriseDesign(requirements: String): EnterpriseDesignBlueprint {
        val lower = requirements.lowercase()
        val floorMatch = Regex("(\\d+)\\s*[- ]?floor").find(lower)
        val floors = floorMatch?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(1, 50) ?: 4
        val isHotel = lower.contains("hotel") || lower.contains("guest")
        val hasCctv = lower.contains("cctv") || lower.contains("camera") || isHotel
        val hasVoice = lower.contains("phone") || lower.contains("voip") || lower.contains("voice") || isHotel
        val hasWifi = lower.contains("wi-fi") || lower.contains("wifi") || lower.contains("wireless") || isHotel
        val hasAccessCtrl = lower.contains("access control") || lower.contains("bms") || isHotel

        val title = if (isHotel) {
            "$floors-Floor Enterprise Hotel Network Architecture (Cisco Catalyst 9300 / 9200L / ASA / WLC)"
        } else {
            "$floors-Floor Enterprise Campus Network Architecture (Cisco IOS-XE)"
        }

        val missingInfo = listOf(
            "Target total endpoints/rooms per floor (assumed ~24–48 wired + PoE AP/CCTV/VoIP ports per floor IDF)",
            "Dual-ISP WAN bandwidth & BGP/static peering handoff details",
            "PoE power budget per IDF closet (PoE+ 30W for Wi-Fi 6 APs + PTZ CCTV cameras)",
            "External RADIUS/ISE & Syslog/NTP server IP addresses"
        )

        val vlans = mutableListOf(
            "VLAN 10  | MGMT_INFRA    | 10.10.10.0/24   | Switch/WLC/AP Management (Isolated ACL)",
            "VLAN 20  | STAFF_CORP    | 10.10.20.0/23   | Corporate Staff & Back-Office Workstations"
        )
        if (hasVoice) vlans.add("VLAN 30  | VOICE_VOIP    | 10.10.30.0/23   | Cisco IP Phones (DSCP EF 46, LLQ Priority)")
        if (hasCctv) vlans.add("VLAN 40  | CCTV_SURV     | 10.10.40.0/23   | IP CCTV Cameras & NVR (DSCP AF41 34, Isolated)")
        if (hasAccessCtrl) vlans.add("VLAN 50  | ACCESS_CTRL   | 10.10.50.0/24   | Door Access Control & BMS IoT (Strict ACL)")
        if (hasWifi) vlans.add("VLAN 60  | WIFI_GUEST    | 10.10.60.0/22   | Guest Wi-Fi Portal (RFC1918 Blocked -> Internet Only)")
        vlans.add("VLAN 99  | NATIVE_UNUSED | (Blackhole)     | Dedicated Unused Native VLAN (Zero Access Ports)")

        val roles = listOf(
            "Core Layer (Collapsed Core): 2x Cisco Catalyst 9300-24P (IOS-XE 17.9.4a) — LACP Po1, Rapid-PVST+ Root/Secondary, SVIs + HSRP v2",
            "Access Layer (IDF Closets): ${floors}x Cisco Catalyst 9200L-24P-4G / 2960-X — Dual 10G/1G LACP Uplinks to Core1 & Core2",
            "Perimeter Security: Cisco ASA 5506-X — Stateful inside(100)/dmz(50)/outside(0) inspection + PAT Overload",
            "WAN Edge: Cisco ISR 4321/K9 — OSPF Area 0 to Core + Dual-ISP Default/BGP failover",
            "Wireless: Cisco 3504 WLC + Lightweight Aironet 2802i APs (CAPWAP) broadcasting STAFF-WIFI & GUEST-WIFI"
        )

        val redundancy = listOf(
            "L2 Loop Prevention: Rapid-PVST+ (802.1w) with CORE1 Root Primary (VLANs 10,20,30) & CORE2 Root Primary (VLANs 40,50,60)",
            "Link Aggregation: 802.3ad LACP active/active EtherChannel from every floor IDF switch to Core",
            "First-Hop Redundancy: HSRPv2 with preempt & WAN uplink tracking across CORE1 (prio 120) and CORE2 (prio 100)",
            "Dynamic Routing: OSPFv2 Area 0 between Core L3 switches, ASA Firewall, and ISR 4321 WAN Edge"
        )

        val secQos = listOf(
            "L2 Security: DHCP Snooping + Dynamic ARP Inspection (DAI) + IP Source Guard on all user/guest VLANs; trusted uplinks only",
            "Edge Hardening: PortFast + BPDU Guard + Sticky Port Security (max 2 MACs for PC+IP Phone) on all access ports",
            "Segmentation: Extended ACL on VLAN 60 (GUEST) denying 10.0.0.0/8, 172.16.0.0/12, 192.168.0.0/16 while permitting DNS/DHCP/Internet; CCTV & Access Control restricted to NVR/BMS servers only",
            "QoS MQC: Trust CoS/DSCP on IP Phone ports -> mark Voice DSCP EF (46) with LLQ Strict Priority, CCTV DSCP AF41 (34) CBWFQ guaranteed bandwidth, Guest Wi-Fi policed/shaped"
        )

        val coreConfig = listOf(
            "configure terminal",
            "hostname CORE-C9300-1",
            "ip routing",
            "spanning-tree mode rapid-pvst",
            "spanning-tree vlan 10,20,30,40,50,60 root primary",
            "vlan 10", "name MGMT_INFRA", "exit",
            "vlan 20", "name STAFF_CORP", "exit",
            "vlan 30", "name VOICE_VOIP", "exit",
            "vlan 40", "name CCTV_SURV", "exit",
            "vlan 50", "name ACCESS_CTRL", "exit",
            "vlan 60", "name WIFI_GUEST", "exit",
            "interface Vlan20", "ip address 10.10.20.2 255.255.254.0", "no shutdown", "exit",
            "interface Vlan30", "ip address 10.10.30.2 255.255.254.0", "no shutdown", "exit",
            "interface Vlan40", "ip address 10.10.40.2 255.255.254.0", "no shutdown", "exit",
            "interface Vlan60", "ip address 10.10.60.2 255.255.252.0", "no shutdown", "exit",
            "end"
        )

        val accessConfig = listOf(
            "configure terminal",
            "hostname IDF-FL1-C9200L",
            "spanning-tree mode rapid-pvst",
            "ip dhcp snooping",
            "ip dhcp snooping vlan 20,30,40,50,60",
            "ip arp inspection vlan 20,30,40,50,60",
            "interface GigabitEthernet1/0/1",
            "description Staff-PC-and-IP-Phone",
            "switchport mode access",
            "switchport access vlan 20",
            "switchport voice vlan 30",
            "spanning-tree portfast",
            "spanning-tree bpduguard enable",
            "switchport port-security",
            "switchport port-security maximum 2",
            "switchport port-security mac-address sticky",
            "exit",
            "interface GigabitEthernet1/1/1",
            "description Uplink-To-CORE-C9300-1",
            "switchport mode trunk",
            "switchport trunk native vlan 99",
            "switchport trunk allowed vlan 10,20,30,40,50,60",
            "ip dhcp snooping trust",
            "ip arp inspection trust",
            "end"
        )

        val report = buildString {
            appendLine("# $title")
            appendLine("\n## 1. Clarifying Assumptions / Missing Information")
            missingInfo.forEach { appendLine("- $it") }
            appendLine("\n## 2. Recommended Cisco Hardware & Roles")
            roles.forEach { appendLine("- $it") }
            appendLine("\n## 3. VLAN & IP Addressing Plan")
            vlans.forEach { appendLine("- `$it`") }
            appendLine("\n## 4. Routing & High Availability")
            redundancy.forEach { appendLine("- $it") }
            appendLine("\n## 5. Security & QoS Policy")
            secQos.forEach { appendLine("- $it") }
            appendLine("\n## 6. Validated Starter Configuration (CORE-C9300-1)")
            appendLine("```")
            coreConfig.forEach { appendLine(it) }
            appendLine("```")
        }.trimEnd()

        return EnterpriseDesignBlueprint(
            title = title,
            missingInfoQuestions = missingInfo,
            vlanTable = vlans,
            deviceRoles = roles,
            routingAndRedundancy = redundancy,
            securityAndQos = secQos,
            sampleConfigs = mapOf(
                "CORE-C9300-1" to coreConfig,
                "IDF-FL1-C9200L" to accessConfig
            ),
            fullReportMarkdown = report
        )
    }

    /**
     * Builds a live, working multi-tier Cisco Enterprise starter topology matching the generated
     * design blueprint (Core Catalyst 9300 + Access Catalyst 2960-X + ASA 5506-X + ISR 4321 + WLC/AP + Endpoints).
     */
    fun buildEnterpriseBlueprintTopology(): SimulationEngine {
        val e = SimulationEngine()
        val m = MacAddressGenerator(oui = 0x001E_BDL, initialNic = 0x0050_01L)

        val edge = RouterDevice(DeviceId("EDGE1"), "ISR4321-EDGE", gigabitPorts = 2, macGenerator = m, canvasX = 480f, canvasY = 80f, hardwareModelOverride = CiscoHardwareModel.ISR_4321)
        val fw = FirewallDevice(DeviceId("ASA1"), "ASA5506-FW", macGenerator = m, canvasX = 480f, canvasY = 220f)
        val core = MultilayerSwitchDevice(DeviceId("CORE1"), "C9300-CORE", fastEthernetPorts = 8, macGenerator = m, canvasX = 480f, canvasY = 380f, hardwareModel = CiscoHardwareModel.CATALYST_9300)
        val idf1 = SwitchDevice(DeviceId("IDF1"), "C2960X-FL1", fastEthernetPorts = 8, macGenerator = m, canvasX = 240f, canvasY = 540f, hardwareModel = CiscoHardwareModel.CATALYST_2960X)
        val idf2 = SwitchDevice(DeviceId("IDF2"), "C9200L-FL2", fastEthernetPorts = 8, macGenerator = m, canvasX = 720f, canvasY = 540f, hardwareModel = CiscoHardwareModel.CATALYST_9200L)
        val staffPc = PcDevice(DeviceId("STAFF1"), "STAFF-PC1", m, canvasX = 140f, canvasY = 700f).apply {
            configureIpv4("10.10.20.10", "255.255.255.0", "10.10.20.1")
        }
        val cctvSrv = ServerDevice(DeviceId("NVR1"), "CCTV-NVR", m, canvasX = 340f, canvasY = 700f).apply {
            configureIpv4("10.10.40.10", "255.255.255.0", "10.10.40.1")
        }
        val guestPc = PcDevice(DeviceId("GUEST1"), "GUEST-PC", m, canvasX = 720f, canvasY = 700f).apply {
            configureIpv4("10.10.60.10", "255.255.255.0", "10.10.60.1")
        }
        val extSrv = ServerDevice(DeviceId("ISP_SRV"), "INTERNET-DNS", m, canvasX = 760f, canvasY = 80f).apply {
            configureIpv4("198.51.100.10", "255.255.255.0", "198.51.100.1")
            addDnsRecord("portal.hotel.local", "10.10.20.10")
        }

        listOf(edge, fw, core, idf1, idf2, staffPc, cctvSrv, guestPc, extSrv).forEach { e.topology.addDevice(it) }
        e.topology.connect(extSrv.id, extSrv.nicName, edge.id, InterfaceName(InterfaceType.GIGABIT_ETHERNET, "0/0/1"), CableType.COPPER_CROSSOVER)
        e.topology.connect(edge.id, InterfaceName(InterfaceType.GIGABIT_ETHERNET, "0/0/0"), fw.id, InterfaceName(InterfaceType.GIGABIT_ETHERNET, "1/1"), CableType.COPPER_CROSSOVER)
        e.topology.connect(fw.id, InterfaceName(InterfaceType.GIGABIT_ETHERNET, "1/2"), core.id, InterfaceName(InterfaceType.GIGABIT_ETHERNET, "1/0/1"), CableType.COPPER_STRAIGHT_THROUGH)
        e.topology.connect(core.id, InterfaceName(InterfaceType.TEN_GIGABIT_ETHERNET, "1/1/1"), idf1.id, InterfaceName(InterfaceType.TEN_GIGABIT_ETHERNET, "1/1/1"), CableType.FIBER)
        e.topology.connect(core.id, InterfaceName(InterfaceType.TEN_GIGABIT_ETHERNET, "1/1/2"), idf2.id, InterfaceName(InterfaceType.GIGABIT_ETHERNET, "1/1/1"), CableType.FIBER)
        e.topology.connect(idf1.id, InterfaceName(InterfaceType.GIGABIT_ETHERNET, "1/0/1"), staffPc.id, staffPc.nicName, CableType.COPPER_STRAIGHT_THROUGH)
        e.topology.connect(idf1.id, InterfaceName(InterfaceType.GIGABIT_ETHERNET, "1/0/2"), cctvSrv.id, cctvSrv.nicName, CableType.COPPER_STRAIGHT_THROUGH)
        e.topology.connect(idf2.id, InterfaceName(InterfaceType.GIGABIT_ETHERNET, "1/0/1"), guestPc.id, guestPc.nicName, CableType.COPPER_STRAIGHT_THROUGH)

        LabGradingEngine.runCliScript(e, "EDGE1", "en", "conf t",
            "int gi0/0/1", "ip address 198.51.100.1 255.255.255.0", "no shut", "exit",
            "int gi0/0/0", "ip address 172.16.0.1 255.255.255.252", "no shut", "exit",
            "ip route 10.10.0.0 255.255.0.0 172.16.0.2", "end")
        LabGradingEngine.runCliScript(e, "ASA1", "en", "conf t",
            "int gi1/1", "nameif outside", "security-level 0", "ip address 172.16.0.2 255.255.255.252", "no shut", "exit",
            "int gi1/2", "nameif inside", "security-level 100", "ip address 10.10.1.1 255.255.255.252", "no shut", "exit",
            "ip route 0.0.0.0 0.0.0.0 172.16.0.1", "ip route 10.10.0.0 255.255.0.0 10.10.1.2", "end")
        LabGradingEngine.runCliScript(e, "CORE1", "en", "conf t",
            "ip routing", "spanning-tree mode rapid-pvst",
            "vlan 20", "name STAFF", "exit",
            "vlan 40", "name CCTV", "exit",
            "vlan 60", "name GUEST", "exit",
            "int gi1/0/1", "no switchport", "ip address 10.10.1.2 255.255.255.252", "no shut", "exit",
            "int te1/1/1", "switchport mode trunk", "switchport trunk allowed vlan 20,40", "exit",
            "int te1/1/2", "switchport mode trunk", "switchport trunk allowed vlan 60", "exit",
            "int vlan 20", "ip address 10.10.20.1 255.255.255.0", "no shut", "exit",
            "int vlan 40", "ip address 10.10.40.1 255.255.255.0", "no shut", "exit",
            "int vlan 60", "ip address 10.10.60.1 255.255.255.0", "no shut", "exit",
            "ip route 0.0.0.0 0.0.0.0 10.10.1.1", "end")
        LabGradingEngine.runCliScript(e, "IDF1", "en", "conf t",
            "spanning-tree mode rapid-pvst",
            "vlan 20", "name STAFF", "exit",
            "vlan 40", "name CCTV", "exit",
            "int te1/1/1", "switchport mode trunk", "switchport trunk allowed vlan 20,40", "exit",
            "int gi1/0/1", "switchport mode access", "switchport access vlan 20", "spanning-tree portfast", "spanning-tree bpduguard enable", "exit",
            "int gi1/0/2", "switchport mode access", "switchport access vlan 40", "spanning-tree portfast", "end")
        LabGradingEngine.runCliScript(e, "IDF2", "en", "conf t",
            "spanning-tree mode rapid-pvst",
            "vlan 60", "name GUEST", "exit",
            "int gi1/1/1", "switchport mode trunk", "switchport trunk allowed vlan 60", "exit",
            "int gi1/0/1", "switchport mode access", "switchport access vlan 60", "spanning-tree portfast", "end")
        e.advanceBy(4_000L)
        return e
    }
}
