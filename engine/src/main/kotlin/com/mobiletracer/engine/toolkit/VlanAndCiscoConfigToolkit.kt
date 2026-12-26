package com.mobiletracer.engine.toolkit

import com.mobiletracer.engine.device.CiscoIosDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.l2.VlanListParser
import com.mobiletracer.engine.model.CiscoHardwareModel
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.physical.SwitchportMode
import com.mobiletracer.engine.sim.SimulationEngine
import kotlinx.serialization.Serializable

@Serializable
data class TrunkEndpointInput(
    val deviceName: String,
    val interfaceName: String,
    val isTrunkMode: Boolean = true,
    val nativeVlan: Int = 1,
    val allowedVlansExpr: String = "1-4094",
    val vlanDatabaseExpr: String = "1,10,20,30"
)

@Serializable
data class TrunkAnalysisResult(
    val healthy: Boolean,
    val forwardingVlans: List<Int>,
    val blockedOrMismatchedVlans: List<Int>,
    val findings: List<String>,
    val recommendedFixes: List<String>
)

@Serializable
enum class PortConfigRole(val label: String) {
    ACCESS("Access Port"),
    TRUNK("802.1Q Trunk"),
    ROUTED("L3 Routed Port"),
    ETHERCHANNEL_LACP("EtherChannel (LACP)")
}

@Serializable
data class PortConfigRequest(
    val model: CiscoHardwareModel,
    val interfaceName: String,
    val role: PortConfigRole,
    val description: String = "",
    val accessVlan: Int = 10,
    val voiceVlan: Int? = null,
    val nativeVlan: Int = 1,
    val allowedVlans: String = "10,20,30",
    val ipv4Address: String = "10.0.0.1",
    val subnetMask: String = "255.255.255.252",
    val channelGroupId: Int = 1,
    val portFast: Boolean = true,
    val bpduGuard: Boolean = true,
    val portSecurityMax: Int? = 2
)

@Serializable
data class GeneratedConfigResult(
    val commands: List<String>,
    val warnings: List<String>,
    val unsupportedNotes: List<String>,
    val explanation: String
)

@Serializable
data class InterfaceRangeResult(
    val command: String,
    val expandedCount: Int,
    val validatedAgainstDevice: Boolean,
    val missingInterfaces: List<String>,
    val explanation: String
)

@Serializable
data class ConfigFinding(
    val severity: String, // CRITICAL, WARNING, INFO
    val category: String,
    val evidence: String,
    val recommendation: String
)

@Serializable
data class ConfigAnalysisReport(
    val targetModel: String,
    val parsedInterfaces: Int,
    val parsedVlans: List<Int>,
    val findings: List<ConfigFinding>,
    val summary: String
)

@Serializable
data class ConfigDiffLine(
    val kind: String, // ADDED, REMOVED, CONTEXT
    val lineText: String,
    val potentiallyDisruptive: Boolean
)

@Serializable
data class ConfigDiffReport(
    val addedCount: Int,
    val removedCount: Int,
    val disruptiveCount: Int,
    val lines: List<ConfigDiffLine>,
    val summary: String
)

@Serializable
data class ShowOutputAnalysisReport(
    val detectedCommand: String,
    val summary: String,
    val anomalies: List<String>,
    val highlights: List<String>,
    val nextVerificationCommands: List<String>
)

@Serializable
data class PortMappingRow(
    val switchName: String,
    val switchPort: String,
    val patchPanel: String,
    val panelPort: String,
    val outletId: String,
    val room: String,
    val system: String,
    val vlanId: Int
)

/**
 * Pure-Kotlin VLAN, Trunking, and Cisco IOS/IOS-XE Engineering Utilities.
 */
object VlanAndCiscoConfigToolkit {

    // -------------------------------------------------------------------------
    // 1. Trunk Analyzer (Standalone & Live Topology Link Inspection)
    // -------------------------------------------------------------------------

    fun analyzeTrunk(local: TrunkEndpointInput, remote: TrunkEndpointInput): TrunkAnalysisResult {
        val findings = mutableListOf<String>()
        val fixes = mutableListOf<String>()

        if (!local.isTrunkMode || !remote.isTrunkMode) {
            findings.add("Trunk mode mismatch: ${local.deviceName}:${local.interfaceName} trunk=${local.isTrunkMode}, ${remote.deviceName}:${remote.interfaceName} trunk=${remote.isTrunkMode}.")
            fixes.add("Configure 'switchport mode trunk' on both ends (and 'switchport trunk encapsulation dot1q' on older Catalyst platforms).")
        }

        if (local.nativeVlan != remote.nativeVlan) {
            findings.add("CRITICAL Native VLAN mismatch: ${local.deviceName} native VLAN ${local.nativeVlan} vs ${remote.deviceName} native VLAN ${remote.nativeVlan}. Untagged traffic leaks between VLANs and CDP/STP triggers PVID inconsistency!")
            fixes.add("Align native VLAN on both ends: 'switchport trunk native vlan ${local.nativeVlan}' on ${remote.deviceName}:${remote.interfaceName}.")
        }

        val localAllowed = parseVlanSet(local.allowedVlansExpr)
        val remoteAllowed = parseVlanSet(remote.allowedVlansExpr)
        val localDb = parseVlanSet(local.vlanDatabaseExpr)
        val remoteDb = parseVlanSet(remote.vlanDatabaseExpr)

        val onlyLocalAllowed = (localAllowed - remoteAllowed).sorted()
        val onlyRemoteAllowed = (remoteAllowed - localAllowed).sorted()
        if (onlyLocalAllowed.isNotEmpty()) {
            findings.add("VLANs allowed on ${local.deviceName} but MISSING on ${remote.deviceName}: ${compressVlanRanges(onlyLocalAllowed)}.")
            fixes.add("On ${remote.deviceName}:${remote.interfaceName} run: 'switchport trunk allowed vlan add ${compressVlanRanges(onlyLocalAllowed)}'.")
        }
        if (onlyRemoteAllowed.isNotEmpty()) {
            findings.add("VLANs allowed on ${remote.deviceName} but MISSING on ${local.deviceName}: ${compressVlanRanges(onlyRemoteAllowed)}.")
            fixes.add("On ${local.deviceName}:${local.interfaceName} run: 'switchport trunk allowed vlan add ${compressVlanRanges(onlyRemoteAllowed)}'.")
        }

        val commonAllowed = (localAllowed intersect remoteAllowed)
        val missingInLocalDb = (commonAllowed.filter { it <= 1005 && localDb.isNotEmpty() && it !in localDb }).take(20)
        val missingInRemoteDb = (commonAllowed.filter { it <= 1005 && remoteDb.isNotEmpty() && it !in remoteDb }).take(20)

        // Check explicitly listed non-default DB gaps
        val activeLocal = if (localDb.isEmpty()) localAllowed else (localAllowed intersect localDb)
        val activeRemote = if (remoteDb.isEmpty()) remoteAllowed else (remoteAllowed intersect remoteDb)
        val missingDbLocalExplicit = (activeRemote - localDb).filter { it in localAllowed }.sorted()
        val missingDbRemoteExplicit = (activeLocal - remoteDb).filter { it in remoteAllowed }.sorted()

        if (missingDbLocalExplicit.isNotEmpty()) {
            findings.add("VLAN(s) ${compressVlanRanges(missingDbLocalExplicit)} are allowed on trunk but NOT created in ${local.deviceName} VLAN database.")
            fixes.add("Create missing VLAN(s) on ${local.deviceName}: 'vlan ${compressVlanRanges(missingDbLocalExplicit)}'.")
        }
        if (missingDbRemoteExplicit.isNotEmpty()) {
            findings.add("VLAN(s) ${compressVlanRanges(missingDbRemoteExplicit)} are allowed on trunk but NOT created in ${remote.deviceName} VLAN database.")
            fixes.add("Create missing VLAN(s) on ${remote.deviceName}: 'vlan ${compressVlanRanges(missingDbRemoteExplicit)}'.")
        }

        val forwarding = (activeLocal intersect activeRemote).sorted()
        val blocked = ((localAllowed union remoteAllowed) - forwarding.toSet()).filter { it in (localDb union remoteDb) }.sorted()

        return TrunkAnalysisResult(
            healthy = findings.isEmpty(),
            forwardingVlans = forwarding,
            blockedOrMismatchedVlans = blocked,
            findings = findings.ifEmpty { listOf("Trunk endpoints align cleanly (Native VLAN ${local.nativeVlan}, ${forwarding.size} active forwarding VLAN(s)).") },
            recommendedFixes = fixes
        )
    }

    fun inspectLiveTrunksFromTopology(engine: SimulationEngine): List<Pair<String, TrunkAnalysisResult>> {
        val out = mutableListOf<Pair<String, TrunkAnalysisResult>>()
        for (link in engine.topology.links.values) {
            val devA = engine.topology.getDevice(link.endpointADeviceId) as? SwitchDevice ?: continue
            val devB = engine.topology.getDevice(link.endpointBDeviceId) as? SwitchDevice ?: continue
            val ifA = devA.getInterface(link.endpointAInterface) ?: continue
            val ifB = devB.getInterface(link.endpointBInterface) ?: continue
            val aTrunk = ifA.switchportMode == SwitchportMode.TRUNK || ifA.operationalTrunk
            val bTrunk = ifB.switchportMode == SwitchportMode.TRUNK || ifB.operationalTrunk
            if (!aTrunk && !bTrunk) continue

            val epA = TrunkEndpointInput(
                deviceName = devA.hostname,
                interfaceName = ifA.name.shortName,
                isTrunkMode = aTrunk,
                nativeVlan = ifA.trunkNativeVlan.value,
                allowedVlansExpr = ifA.allowedTrunkVlans?.let { compressVlanRanges(it.map { v -> v.value }.sorted()) } ?: "1-4094",
                vlanDatabaseExpr = compressVlanRanges(devA.vlans.keys.map { it.value }.sorted())
            )
            val epB = TrunkEndpointInput(
                deviceName = devB.hostname,
                interfaceName = ifB.name.shortName,
                isTrunkMode = bTrunk,
                nativeVlan = ifB.trunkNativeVlan.value,
                allowedVlansExpr = ifB.allowedTrunkVlans?.let { compressVlanRanges(it.map { v -> v.value }.sorted()) } ?: "1-4094",
                vlanDatabaseExpr = compressVlanRanges(devB.vlans.keys.map { it.value }.sorted())
            )
            out.add("${devA.hostname}:${ifA.name.shortName} ↔ ${devB.hostname}:${ifB.name.shortName}" to analyzeTrunk(epA, epB))
        }
        return out
    }

    // -------------------------------------------------------------------------
    // 2. Model-Aware Cisco Port & Command Generator
    // -------------------------------------------------------------------------

    fun generatePortConfig(req: PortConfigRequest): GeneratedConfigResult {
        val cmds = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val unsupported = mutableListOf<String>()
        val iface = req.interfaceName.trim().ifEmpty { "GigabitEthernet1/0/1" }

        cmds.add("configure terminal")
        when (req.role) {
            PortConfigRole.ACCESS -> {
                if (!req.model.supportsSwitchports) {
                    unsupported.add("${req.model.displayName} does not support L2 switchport access commands.")
                }
                cmds.add("vlan ${req.accessVlan}")
                cmds.add("exit")
                if (req.voiceVlan != null) {
                    cmds.add("vlan ${req.voiceVlan}")
                    cmds.add("exit")
                }
                cmds.add("interface $iface")
                if (req.description.isNotBlank()) cmds.add(" description ${req.description.trim()}")
                cmds.add(" switchport mode access")
                cmds.add(" switchport access vlan ${req.accessVlan}")
                if (req.voiceVlan != null) cmds.add(" switchport voice vlan ${req.voiceVlan}")
                if (req.portFast) cmds.add(" spanning-tree portfast")
                if (req.bpduGuard) cmds.add(" spanning-tree bpduguard enable")
                if (req.portSecurityMax != null && req.portSecurityMax > 0) {
                    cmds.add(" switchport port-security")
                    cmds.add(" switchport port-security maximum ${req.portSecurityMax}")
                    cmds.add(" switchport port-security mac-address sticky")
                    cmds.add(" switchport port-security violation restrict")
                }
                cmds.add(" no shutdown")
                cmds.add("end")
            }
            PortConfigRole.TRUNK -> {
                if (!req.model.supportsSwitchports) {
                    unsupported.add("${req.model.displayName} does not support L2 802.1Q switchport trunking (use subinterfaces on ISR routers).")
                }
                cmds.add("interface $iface")
                if (req.description.isNotBlank()) cmds.add(" description ${req.description.trim()}")
                if (req.model == CiscoHardwareModel.CATALYST_3650 || req.model == CiscoHardwareModel.CATALYST_2960) {
                    warnings.add("Classic Catalyst IOS may use 'switchport trunk encapsulation dot1q' on legacy 3560; Catalyst 2960-X/9200L/9300 default to 802.1Q only.")
                }
                cmds.add(" switchport mode trunk")
                if (req.nativeVlan != 1) cmds.add(" switchport trunk native vlan ${req.nativeVlan}")
                if (req.allowedVlans.isNotBlank()) cmds.add(" switchport trunk allowed vlan ${req.allowedVlans.trim()}")
                cmds.add(" switchport nonegotiate")
                cmds.add(" no shutdown")
                cmds.add("end")
            }
            PortConfigRole.ROUTED -> {
                if (!req.model.supportsIpRouting) {
                    unsupported.add("${req.model.displayName} is a pure Layer 2 switch and does NOT support 'no switchport' routed ports or 'ip routing'!")
                }
                cmds.add("interface $iface")
                if (req.description.isNotBlank()) cmds.add(" description ${req.description.trim()}")
                if (req.model.supportsSwitchports) cmds.add(" no switchport")
                cmds.add(" ip address ${req.ipv4Address.trim()} ${req.subnetMask.trim()}")
                cmds.add(" no shutdown")
                cmds.add("end")
            }
            PortConfigRole.ETHERCHANNEL_LACP -> {
                if (!req.model.supportsSwitchports) {
                    unsupported.add("${req.model.displayName} does not support L2 switchport EtherChannel bundling.")
                }
                val pg = req.channelGroupId.coerceIn(1, 48)
                cmds.add("interface $iface")
                if (req.description.isNotBlank()) cmds.add(" description ${req.description.trim()}")
                cmds.add(" switchport mode trunk")
                if (req.allowedVlans.isNotBlank()) cmds.add(" switchport trunk allowed vlan ${req.allowedVlans.trim()}")
                cmds.add(" channel-group $pg mode active")
                cmds.add(" no shutdown")
                cmds.add("exit")
                cmds.add("interface Port-channel$pg")
                cmds.add(" switchport mode trunk")
                if (req.allowedVlans.isNotBlank()) cmds.add(" switchport trunk allowed vlan ${req.allowedVlans.trim()}")
                cmds.add("end")
            }
        }

        return GeneratedConfigResult(
            commands = cmds,
            warnings = warnings,
            unsupportedNotes = unsupported,
            explanation = "Generated ${req.role.label} configuration tailored for ${req.model.displayName} (${req.model.osFamily} ${req.model.iosVersion})."
        )
    }

    // -------------------------------------------------------------------------
    // 3. Interface Range Generator (Consecutive Collapse + Device Validation)
    // -------------------------------------------------------------------------

    fun generateInterfaceRange(
        rawInterfaces: List<String>,
        targetDevice: CiscoIosDevice? = null
    ): Result<InterfaceRangeResult> = runCatching {
        val parsed = rawInterfaces
            .flatMap { it.split(",", "\n", ";") }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { InterfaceName.parse(it) }
            .distinct()
            .sorted()

        require(parsed.isNotEmpty()) { "Enter at least one Cisco interface (e.g. Gi1/0/1, Gi1/0/2, Gi1/0/3)." }

        val missing = if (targetDevice != null) {
            parsed.filter { targetDevice.getInterface(it) == null }.map { it.canonical }
        } else {
            emptyList()
        }

        // Group by (type, slotPrefix) so `Gi1/0/1`, `Gi1/0/2`, `Gi1/0/3` collapse into `GigabitEthernet1/0/1 - 3`
        val grouped = linkedMapOf<String, MutableList<Pair<Int, InterfaceName>>>()
        val nonNumeric = mutableListOf<InterfaceName>()
        for (iface in parsed) {
            val slashIdx = iface.slotPort.lastIndexOf('/')
            val slotPrefix = if (slashIdx >= 0) iface.slotPort.substring(0, slashIdx + 1) else ""
            val portNum = if (slashIdx >= 0) iface.slotPort.substring(slashIdx + 1).toIntOrNull() else iface.slotPort.toIntOrNull()
            if (portNum != null) {
                val key = "${iface.type.canonicalPrefix}$slotPrefix"
                grouped.getOrPut(key) { mutableListOf() }.add(portNum to iface)
            } else {
                nonNumeric.add(iface)
            }
        }

        val segments = mutableListOf<String>()
        for ((prefixKey, list) in grouped) {
            val nums = list.map { it.first }.distinct().sorted()
            var start = nums.first()
            var prev = start
            for (i in 1 until nums.size) {
                val cur = nums[i]
                if (cur == prev + 1) {
                    prev = cur
                } else {
                    segments.add(if (start == prev) "$prefixKey$start" else "$prefixKey$start - $prev")
                    start = cur
                    prev = cur
                }
            }
            segments.add(if (start == prev) "$prefixKey$start" else "$prefixKey$start - $prev")
        }
        nonNumeric.forEach { segments.add(it.canonical) }

        val cmd = "interface range ${segments.joinToString(" , ")}"
        InterfaceRangeResult(
            command = cmd,
            expandedCount = parsed.size,
            validatedAgainstDevice = targetDevice != null,
            missingInterfaces = missing,
            explanation = if (targetDevice != null) {
                if (missing.isEmpty()) {
                    "Collapsed ${parsed.size} interfaces into valid IOS range; all ports verified on ${targetDevice.hostname} (${targetDevice.hardwareModel.displayName})."
                } else {
                    "WARNING: ${missing.size} interface(s) do NOT exist on ${targetDevice.hostname}: ${missing.joinToString()}."
                }
            } else {
                "Collapsed ${parsed.size} interfaces into ${segments.size} Cisco IOS range segment(s)."
            }
        )
    }

    // -------------------------------------------------------------------------
    // 4. Cisco Running-Config Analyzer
    // -------------------------------------------------------------------------

    fun analyzeRunningConfig(
        configText: String,
        targetModel: CiscoHardwareModel = CiscoHardwareModel.CATALYST_9300
    ): ConfigAnalysisReport {
        val lines = configText.lines()
        val findings = mutableListOf<ConfigFinding>()
        var ifaceCount = 0
        val vlans = linkedSetOf<Int>()

        var currentSection = ""
        var curIfaceHasPortFast = false
        var curIfaceHasBpduGuard = false
        var curIfaceIsTrunk = false
        var curIfaceHasAccessVlan1 = false
        var curIfaceIsShutdown = false
        var hasEnableSecret = false
        var hasPlainEnablePassword = false
        var hasServicePasswordEncryption = false
        var hasIpRouting = false
        var vtyAllowsTelnet = false
        var vtyHasTransportInput = false
        var inVty = false

        fun flushInterface() {
            if (!currentSection.startsWith("interface ", ignoreCase = true)) return
            if (curIfaceHasPortFast && !curIfaceHasBpduGuard && !curIfaceIsShutdown) {
                findings.add(
                    ConfigFinding(
                        severity = "WARNING",
                        category = "STP Security",
                        evidence = "$currentSection has 'spanning-tree portfast' without 'spanning-tree bpduguard enable'.",
                        recommendation = "Add 'spanning-tree bpduguard enable' on edge access ports to prevent rogue switch loops."
                    )
                )
            }
            if (curIfaceHasPortFast && curIfaceIsTrunk) {
                findings.add(
                    ConfigFinding(
                        severity = "CRITICAL",
                        category = "STP Conflict",
                        evidence = "$currentSection combines 'switchport mode trunk' with 'spanning-tree portfast'.",
                        recommendation = "Remove 'spanning-tree portfast' from switch-to-switch trunks (or use 'portfast trunk' only toward hypervisors/routers)."
                    )
                )
            }
            if (curIfaceHasAccessVlan1 && !curIfaceIsShutdown) {
                findings.add(
                    ConfigFinding(
                        severity = "INFO",
                        category = "VLAN Best Practice",
                        evidence = "$currentSection is an active access port explicitly assigned to default VLAN 1.",
                        recommendation = "Move active user ports to a dedicated data VLAN and reserve VLAN 1."
                    )
                )
            }
        }

        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("!")) continue

            if (!raw.startsWith(" ")) {
                flushInterface()
                currentSection = line
                curIfaceHasPortFast = false
                curIfaceHasBpduGuard = false
                curIfaceIsTrunk = false
                curIfaceHasAccessVlan1 = false
                curIfaceIsShutdown = false
                inVty = line.startsWith("line vty", ignoreCase = true)
            }

            when {
                line.startsWith("interface ", ignoreCase = true) -> ifaceCount++
                line.startsWith("vlan ", ignoreCase = true) -> {
                    parseVlanSet(line.removePrefix("vlan ").trim()).forEach { vlans.add(it) }
                }
                line.equals("ip routing", ignoreCase = true) -> {
                    hasIpRouting = true
                    if (!targetModel.supportsIpRouting) {
                        findings.add(
                            ConfigFinding(
                                severity = "CRITICAL",
                                category = "Platform Incompatibility",
                                evidence = "'ip routing' found, but ${targetModel.displayName} is a Layer 2 switch.",
                                recommendation = "Remove 'ip routing' or deploy a Layer 3 switch (Catalyst 9200L/9300/3650) or ISR Router."
                            )
                        )
                    }
                }
                line.startsWith("enable secret", ignoreCase = true) -> hasEnableSecret = true
                line.startsWith("enable password", ignoreCase = true) -> hasPlainEnablePassword = true
                line.equals("service password-encryption", ignoreCase = true) -> hasServicePasswordEncryption = true
                line.startsWith("password ", ignoreCase = true) && !hasServicePasswordEncryption -> {
                    findings.add(
                        ConfigFinding(
                            severity = "WARNING",
                            category = "Credential Security",
                            evidence = "Cleartext '$line' under '$currentSection' without 'service password-encryption'.",
                            recommendation = "Enable 'service password-encryption' and prefer 'enable secret' / 'username <user> secret <pass>'."
                        )
                    )
                }
                line.contains("spanning-tree portfast", ignoreCase = true) -> curIfaceHasPortFast = true
                line.contains("bpduguard enable", ignoreCase = true) -> curIfaceHasBpduGuard = true
                line.equals("switchport mode trunk", ignoreCase = true) -> {
                    curIfaceIsTrunk = true
                    if (!targetModel.supportsSwitchports) {
                        findings.add(
                            ConfigFinding(
                                severity = "CRITICAL",
                                category = "Platform Incompatibility",
                                evidence = "'$line' on $currentSection is unsupported on ${targetModel.displayName}.",
                                recommendation = "Use 802.1Q routed subinterfaces ('encapsulation dot1Q <vlan>') on routers."
                            )
                        )
                    }
                }
                line.equals("switchport access vlan 1", ignoreCase = true) -> curIfaceHasAccessVlan1 = true
                line.equals("shutdown", ignoreCase = true) -> curIfaceIsShutdown = true
                inVty && line.startsWith("transport input", ignoreCase = true) -> {
                    vtyHasTransportInput = true
                    if (line.contains("telnet", ignoreCase = true) || line.contains("all", ignoreCase = true)) {
                        vtyAllowsTelnet = true
                    }
                }
            }
        }
        flushInterface()

        if (hasPlainEnablePassword && !hasEnableSecret) {
            findings.add(
                ConfigFinding(
                    severity = "CRITICAL",
                    category = "Management Security",
                    evidence = "'enable password' is configured without 'enable secret'.",
                    recommendation = "Replace with 'enable secret <strong-password>'."
                )
            )
        }
        if (vtyAllowsTelnet) {
            findings.add(
                ConfigFinding(
                    severity = "CRITICAL",
                    category = "Management Security",
                    evidence = "VTY lines allow insecure plaintext Telnet ('transport input telnet/all').",
                    recommendation = "Configure 'transport input ssh' under 'line vty 0 4' after generating RSA keys."
                )
            )
        } else if (!vtyHasTransportInput && configText.contains("line vty", ignoreCase = true)) {
            findings.add(
                ConfigFinding(
                    severity = "INFO",
                    category = "Management Security",
                    evidence = "VTY lines do not explicitly restrict transport protocol.",
                    recommendation = "Add 'transport input ssh' under 'line vty 0 4'."
                )
            )
        }
        if (targetModel.supportsIpRouting && configText.contains("interface Vlan", ignoreCase = true) && !hasIpRouting) {
            findings.add(
                ConfigFinding(
                    severity = "WARNING",
                    category = "Inter-VLAN Routing",
                    evidence = "Multiple/active SVIs detected on ${targetModel.displayName}, but 'ip routing' is not present in config.",
                    recommendation = "Add global 'ip routing' to enable hardware inter-VLAN forwarding."
                )
            )
        }

        return ConfigAnalysisReport(
            targetModel = targetModel.displayName,
            parsedInterfaces = ifaceCount,
            parsedVlans = vlans.sorted(),
            findings = findings,
            summary = if (findings.isEmpty()) {
                "Analyzed $ifaceCount interface(s) and ${vlans.size} VLAN(s) for ${targetModel.displayName} — no issues flagged."
            } else {
                "Analyzed $ifaceCount interface(s) and ${vlans.size} VLAN(s): found ${findings.count { it.severity == "CRITICAL" }} critical, ${findings.count { it.severity == "WARNING" }} warning, ${findings.count { it.severity == "INFO" }} info item(s)."
            }
        )
    }

    // -------------------------------------------------------------------------
    // 5. Cisco Configuration Diff
    // -------------------------------------------------------------------------

    fun diffConfigurations(baselineConfig: String, candidateConfig: String): ConfigDiffReport {
        val baseLines = baselineConfig.lines().map { it.trimEnd() }.filter { it.isNotBlank() && !it.trim().startsWith("!") }
        val candLines = candidateConfig.lines().map { it.trimEnd() }.filter { it.isNotBlank() && !it.trim().startsWith("!") }

        val baseSet = baseLines.toSet()
        val candSet = candLines.toSet()
        val diff = mutableListOf<ConfigDiffLine>()
        var added = 0
        var removed = 0
        var disruptive = 0

        fun isDisruptive(line: String): Boolean {
            val l = line.trim().lowercase()
            return l == "shutdown" ||
                l.startsWith("no ip routing") ||
                l.startsWith("no router ") ||
                l.startsWith("switchport trunk allowed vlan ") ||
                l.startsWith("no switchport") ||
                l.startsWith("ip access-group") ||
                l.startsWith("no vlan ") ||
                l.startsWith("no ip address")
        }

        for (line in baseLines) {
            if (line !in candSet) {
                val risk = isDisruptive(line)
                if (risk) disruptive++
                removed++
                diff.add(ConfigDiffLine("REMOVED", "- $line", risk))
            }
        }
        for (line in candLines) {
            if (line !in baseSet) {
                val risk = isDisruptive(line)
                if (risk) disruptive++
                added++
                diff.add(ConfigDiffLine("ADDED", "+ $line", risk))
            }
        }

        return ConfigDiffReport(
            addedCount = added,
            removedCount = removed,
            disruptiveCount = disruptive,
            lines = diff,
            summary = if (diff.isEmpty()) "Configurations are identical." else "+$added added, -$removed removed ($disruptive potentially traffic-disruptive change(s))."
        )
    }

    // -------------------------------------------------------------------------
    // 6. Cisco `show` Output Analyzer
    // -------------------------------------------------------------------------

    fun analyzeShowOutput(rawOutput: String): ShowOutputAnalysisReport {
        val text = rawOutput.trim()
        val lower = text.lowercase()
        val anomalies = mutableListOf<String>()
        val highlights = mutableListOf<String>()
        val nextCmds = mutableListOf<String>()

        return when {
            lower.contains("err-disabled") || (lower.contains("port") && lower.contains("status") && lower.contains("vlan") && lower.contains("duplex")) -> {
                val lines = text.lines()
                val errDis = lines.filter { it.contains("err-disabled", ignoreCase = true) }
                val connected = lines.count { it.contains(" connected ", ignoreCase = true) }
                val disabled = lines.count { it.contains(" disabled ", ignoreCase = true) }
                highlights.add("Detected $connected connected port(s), $disabled admin-disabled port(s), ${errDis.size} err-disabled port(s).")
                errDis.forEach { anomalies.add("ERR-DISABLED PORT: ${it.trim()}") }
                nextCmds.addAll(listOf("show interfaces status err-disabled", "show logging", "show port-security"))
                ShowOutputAnalysisReport("show interfaces status", "Parsed Catalyst interface status table.", anomalies, highlights, nextCmds)
            }
            lower.contains("neighbor id") && lower.contains("state") && lower.contains("dead time") -> {
                val nonFull = text.lines().drop(1).filter { line ->
                    val t = line.trim()
                    t.isNotEmpty() && !t.contains("FULL", ignoreCase = true) && t.first().isDigit()
                }
                val fullCount = text.lines().count { it.contains("FULL", ignoreCase = true) }
                highlights.add("$fullCount OSPF neighbor(s) in FULL adjacency.")
                nonFull.forEach { anomalies.add("OSPF neighbor NOT FULL: ${it.trim()} (check MTU, area ID, timers, or authentication).") }
                nextCmds.addAll(listOf("show ip ospf interface brief", "show ip route ospf", "show logging"))
                ShowOutputAnalysisReport("show ip ospf neighbor", "Parsed OSPF neighbor adjacency table.", anomalies, highlights, nextCmds)
            }
            lower.contains("vlans allowed on trunk") || (lower.contains("native vlan") && lower.contains("802.1q")) -> {
                highlights.add("Parsed 802.1Q trunk status table.")
                if (lower.contains("inconsistent")) anomalies.add("Trunk reports inconsistent/blocked VLAN state.")
                nextCmds.addAll(listOf("show vlan brief", "show spanning-tree", "show cdp neighbors detail"))
                ShowOutputAnalysisReport("show interfaces trunk", "Parsed active 802.1Q trunks and allowed/forwarding VLAN lists.", anomalies, highlights, nextCmds)
            }
            lower.contains("root id") || (lower.contains("role") && lower.contains("sts") && lower.contains("cost")) -> {
                val blkLines = text.lines().filter { it.contains(" BLK ", ignoreCase = true) || it.contains("Altn", ignoreCase = true) }
                val rootBridge = lower.contains("this bridge is the root")
                highlights.add(if (rootBridge) "This switch is elected STP Root Bridge." else "Non-root bridge forwarding toward upstream Root.")
                if (blkLines.isNotEmpty()) highlights.add("${blkLines.size} Alternate/Blocked port(s) actively preventing Layer 2 loops.")
                if (lower.contains("bkn*") || lower.contains("root_inc")) anomalies.add("STP Guard inconsistency detected (Root Guard / Loop Guard / PVID).")
                nextCmds.addAll(listOf("show spanning-tree summary", "show interfaces trunk", "show logging"))
                ShowOutputAnalysisReport("show spanning-tree", "Parsed Spanning Tree topology roles and port states.", anomalies, highlights, nextCmds)
            }
            lower.contains("gateway of last resort") || lower.contains("codes: c - connected") -> {
                val hasDefault = lower.contains("0.0.0.0/0") || lower.contains("s*") || lower.contains("o*e")
                highlights.add(if (hasDefault) "Default route (0.0.0.0/0) is installed in the RIB." else "No default route (0.0.0.0/0) detected in RIB.")
                if (!hasDefault) anomalies.add("Gateway of last resort is not set — Internet/external destinations will fail with ICMP Unreachable.")
                nextCmds.addAll(listOf("show ip interface brief", "show ip protocols", "show ip ospf neighbor"))
                ShowOutputAnalysisReport("show ip route", "Parsed IPv4 Routing Information Base (RIB).", anomalies, highlights, nextCmds)
            }
            lower.contains("vlan name") && lower.contains("status") && lower.contains("ports") -> {
                val suspended = text.lines().filter { it.contains("suspend", ignoreCase = true) || it.contains("act/lshut", ignoreCase = true) }
                highlights.add("Parsed Switch VLAN database.")
                suspended.forEach { anomalies.add("Non-active VLAN state: ${it.trim()}") }
                nextCmds.addAll(listOf("show interfaces trunk", "show mac address-table"))
                ShowOutputAnalysisReport("show vlan brief", "Parsed VLAN database and access port memberships.", anomalies, highlights, nextCmds)
            }
            else -> {
                val cfgReport = analyzeRunningConfig(text)
                ShowOutputAnalysisReport(
                    detectedCommand = "show running-config / general IOS output",
                    summary = cfgReport.summary,
                    anomalies = cfgReport.findings.map { "[${it.severity}] ${it.category}: ${it.evidence}" },
                    highlights = listOf("Interfaces parsed: ${cfgReport.parsedInterfaces}", "VLANs referenced: ${cfgReport.parsedVlans.joinToString().ifEmpty { "none" }}"),
                    nextVerificationCommands = listOf("show ip interface brief", "show interfaces status", "show logging")
                )
            }
        }
    }

    // -------------------------------------------------------------------------
    // 7. Interface Description Generator & Port Mapping Export
    // -------------------------------------------------------------------------

    fun generateInterfaceDescription(
        localRole: String,
        remoteDevice: String,
        remoteInterface: String,
        floor: String,
        room: String,
        system: String,
        purpose: String
    ): String {
        val parts = listOfNotNull(
            localRole.trim().takeIf { it.isNotEmpty() }?.uppercase(),
            remoteDevice.trim().takeIf { it.isNotEmpty() }?.let { "TO:${it.uppercase()}" },
            remoteInterface.trim().takeIf { it.isNotEmpty() },
            listOf(floor.trim(), room.trim()).filter { it.isNotEmpty() }.joinToString("-").takeIf { it.isNotEmpty() },
            system.trim().takeIf { it.isNotEmpty() }?.uppercase(),
            purpose.trim().takeIf { it.isNotEmpty() }
        )
        return "description ${parts.joinToString(" | ")}"
    }

    fun exportPortMappingCsv(rows: List<PortMappingRow>): String = buildString {
        appendLine("Switch,Interface,Patch_Panel,Panel_Port,Outlet_ID,Room,System,VLAN")
        rows.forEach { r ->
            appendLine("${r.switchName},${r.switchPort},${r.patchPanel},${r.panelPort},${r.outletId},${r.room},${r.system},${r.vlanId}")
        }
    }.trimEnd()

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun parseVlanSet(expr: String): Set<Int> {
        val clean = expr.trim().lowercase()
        if (clean.isEmpty() || clean == "none") return emptySet()
        if (clean == "all") return (1..4094).toSet()
        return runCatching { VlanListParser.parse(clean)?.map { it.value }?.toSet().orEmpty() }.getOrElse { emptySet() }
    }

    private fun compressVlanRanges(sorted: List<Int>): String {
        if (sorted.isEmpty()) return "none"
        val out = mutableListOf<String>()
        var start = sorted.first()
        var prev = start
        for (i in 1 until sorted.size) {
            val cur = sorted[i]
            if (cur == prev + 1) {
                prev = cur
            } else {
                out.add(if (start == prev) "$start" else "$start-$prev")
                start = cur
                prev = cur
            }
        }
        out.add(if (start == prev) "$start" else "$start-$prev")
        return out.joinToString(",")
    }
}
