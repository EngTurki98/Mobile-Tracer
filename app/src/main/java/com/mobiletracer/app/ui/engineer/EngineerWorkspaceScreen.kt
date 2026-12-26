package com.mobiletracer.app.ui.engineer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobiletracer.app.viewmodel.AssistantChatEntry
import com.mobiletracer.app.viewmodel.DeviceNodeUi
import com.mobiletracer.engine.diagnostics.AssistantMode
import com.mobiletracer.engine.diagnostics.CiscoConfigGeneratorValidator
import com.mobiletracer.engine.diagnostics.ConfigValidationReport
import com.mobiletracer.engine.diagnostics.DiagnosticFinding
import com.mobiletracer.engine.diagnostics.DiagnosticSeverity
import com.mobiletracer.engine.diagnostics.ProposedCliAction
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.DeviceType

/**
 * Senior Cisco Network Engineering Hub:
 * 1. **Diagnostics**: Evidence-backed 7-part root-cause audit of live topology & packet drops.
 * 2. **AI Engineer & Designer**: Advisory Mode (read-only) & Action Mode (approve-before-apply),
 *    live troubleshooting queries, and Enterprise Hotel/Campus Design Blueprint generator.
 * 3. **Config Gen & Validator**: Model-aware Cisco IOS/IOS-XE/ASA config generation, capability checks, and diff preview.
 */
@Composable
fun EngineerWorkspaceScreen(
    devices: List<DeviceNodeUi>,
    findings: List<DiagnosticFinding>,
    assistantMode: AssistantMode,
    chatEntries: List<AssistantChatEntry>,
    configReport: ConfigValidationReport?,
    onRunDiagnostics: () -> Unit,
    onApplyDiagnosticFix: (String, List<String>) -> Unit,
    onSetAssistantMode: (AssistantMode) -> Unit,
    onAskAssistant: (String) -> Unit,
    onApproveProposedAction: (ProposedCliAction) -> Unit,
    onLoadEnterpriseBlueprint: () -> Unit,
    onGenerateConfig: (DeviceId, CiscoConfigGeneratorValidator.DeviceRoleTemplate) -> Unit,
    onApplyValidatedConfig: (ConfigValidationReport) -> Unit,
    modifier: Modifier = Modifier
) {
    var activeTab by remember { mutableIntStateOf(0) }
    var promptText by remember { mutableStateOf("") }
    val ciscoDevices = remember(devices) {
        devices.filter {
            it.deviceType == DeviceType.ROUTER ||
                it.deviceType == DeviceType.SWITCH_L2 ||
                it.deviceType == DeviceType.SWITCH_L3 ||
                it.deviceType == DeviceType.FIREWALL
        }
    }
    var selectedDeviceId by remember(ciscoDevices) { mutableStateOf(ciscoDevices.firstOrNull()?.id) }
    var selectedTemplate by remember { mutableStateOf(CiscoConfigGeneratorValidator.DeviceRoleTemplate.ACCESS_SWITCH_HARDENED) }

    Column(modifier = modifier.fillMaxSize()) {
        TabRow(selectedTabIndex = activeTab) {
            Tab(selected = activeTab == 0, onClick = { activeTab = 0 }, text = { Text("Diagnostics (${findings.size})", fontSize = 11.sp) })
            Tab(selected = activeTab == 1, onClick = { activeTab = 1 }, text = { Text("AI Engineer & Design", fontSize = 11.sp) })
            Tab(selected = activeTab == 2, onClick = { activeTab = 2 }, text = { Text("Config Validator", fontSize = 11.sp) })
        }

        when (activeTab) {
            0 -> {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Live Network Root-Cause Audit", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Text("Inspects real configs, links, VLANs, STP, OSPF, MTU & packet drops.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Button(onClick = onRunDiagnostics) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Run Audit", fontSize = 12.sp)
                    }
                }
                HorizontalDivider()
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (findings.isEmpty()) {
                        item {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = Color(0xFF14532D).copy(alpha = 0.25f),
                                border = BorderStroke(1.dp, Color(0xFF22C55E)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(modifier = Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Color(0xFF22C55E))
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text("No active network faults detected. Tap 'Run Audit' anytime after changing configs or traffic.", fontSize = 12.sp)
                                }
                            }
                        }
                    } else {
                        items(findings, key = { it.id }) { f ->
                            val sevColor = when (f.severity) {
                                DiagnosticSeverity.CRITICAL -> Color(0xFFEF4444)
                                DiagnosticSeverity.WARNING -> Color(0xFFF59E0B)
                                DiagnosticSeverity.INFO -> Color(0xFF38BDF8)
                            }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                                border = BorderStroke(1.dp, sevColor),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Surface(shape = RoundedCornerShape(4.dp), color = sevColor) {
                                            Text(
                                                text = f.severity.name,
                                                color = Color.White,
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 10.sp,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(f.category, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                    }
                                    Text("What: ${f.whatHappened}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    Text("Where: ${f.whereItHappened}", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                                    Text("Why: ${f.whyItHappened}", fontSize = 11.sp)
                                    Text("Evidence: ${f.evidence}", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Surface(shape = RoundedCornerShape(6.dp), color = Color(0xFF060B14), modifier = Modifier.fillMaxWidth()) {
                                        Text(
                                            text = f.recommendedFixCli.joinToString("\n"),
                                            color = Color(0xFF34D399),
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            modifier = Modifier.padding(8.dp)
                                        )
                                    }
                                    Text("Expected: ${f.expectedResult}", fontSize = 11.sp, color = Color(0xFF86EFAC))
                                    val canAutoApply = f.recommendedFixCli.firstOrNull()?.startsWith("conf", ignoreCase = true) == true
                                    if (canAutoApply) {
                                        OutlinedButton(
                                            onClick = { onApplyDiagnosticFix(f.deviceId, f.recommendedFixCli) },
                                            modifier = Modifier.align(Alignment.End)
                                        ) {
                                            Icon(Icons.Default.Build, contentDescription = null, modifier = Modifier.size(14.dp))
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text("Apply Fix to ${f.deviceId}", fontSize = 11.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            1 -> {
                // Mode Toggle Strip
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilterChip(
                        selected = assistantMode == AssistantMode.ADVISORY,
                        onClick = { onSetAssistantMode(AssistantMode.ADVISORY) },
                        label = { Text("Advisory (Read-Only)", fontSize = 11.sp) }
                    )
                    FilterChip(
                        selected = assistantMode == AssistantMode.ACTION,
                        onClick = { onSetAssistantMode(AssistantMode.ACTION) },
                        label = { Text("Action (Approve Fixes)", fontSize = 11.sp) }
                    )
                }

                // Quick Engineering Prompts
                val quickPrompts = listOf(
                    "Audit my network",
                    "Why can't PC1 ping PC2?",
                    "Explain last packet",
                    "Design 10-floor hotel network with CCTV, Wi-Fi, IP phones, guest & staff"
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(quickPrompts) { qp ->
                        OutlinedButton(
                            onClick = { onAskAssistant(qp) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(qp.take(36), fontSize = 11.sp)
                        }
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(top = 6.dp))

                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (chatEntries.isEmpty()) {
                        item {
                            Text(
                                text = "Ask your Senior Cisco Network Engineer anything about the live topology, packet drops, OSPF/STP/VLAN configs, or describe an enterprise design (e.g., 10-floor hotel network).",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    items(chatEntries) { entry ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (entry.isUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    text = if (entry.isUser) "You" else "Cisco Engineer AI (${entry.toolsUsed.joinToString(", ").ifEmpty { "Live Context" }})",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(entry.text, fontSize = 12.sp, lineHeight = 17.sp)

                                if (entry.hasBlueprint) {
                                    Button(onClick = onLoadEnterpriseBlueprint, modifier = Modifier.fillMaxWidth()) {
                                        Text("Load Live Cisco Enterprise Blueprint Topology (C9300 + 2960-X + ASA + ISR4321)", fontSize = 11.sp)
                                    }
                                }

                                for (act in entry.proposedActions) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = Color(0xFF060B14),
                                        border = BorderStroke(1.dp, if (act.applied) Color(0xFF22C55E) else Color(0xFFF59E0B)),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(
                                                text = "Proposed Action on ${act.targetHostname}: ${act.summary}",
                                                color = Color(0xFFFDE68A),
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 11.sp
                                            )
                                            Text(
                                                text = act.commands.joinToString("\n"),
                                                color = Color(0xFF34D399),
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 10.sp
                                            )
                                            Button(
                                                onClick = { onApproveProposedAction(act) },
                                                enabled = !act.applied,
                                                modifier = Modifier.align(Alignment.End)
                                            ) {
                                                Text(if (act.applied) "Approved & Applied" else "Approve & Apply", fontSize = 11.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = promptText,
                        onValueChange = { promptText = it },
                        placeholder = { Text("Ask about connectivity, configs, or design...", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = {
                            if (promptText.isNotBlank()) {
                                onAskAssistant(promptText.trim())
                                promptText = ""
                            }
                        }
                    ) {
                        Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send prompt", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }

            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item {
                        Text("Target Cisco Device", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Spacer(modifier = Modifier.height(4.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(ciscoDevices) { d ->
                                FilterChip(
                                    selected = selectedDeviceId == d.id,
                                    onClick = { selectedDeviceId = d.id },
                                    label = { Text("${d.hostname} (${d.hardwareModelLabel})", fontSize = 11.sp) }
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text("Cisco Configuration Role Template", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        Spacer(modifier = Modifier.height(4.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            CiscoConfigGeneratorValidator.DeviceRoleTemplate.entries.forEach { tmpl ->
                                FilterChip(
                                    selected = selectedTemplate == tmpl,
                                    onClick = { selectedTemplate = tmpl },
                                    label = { Text(tmpl.label, fontSize = 11.sp) }
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Button(
                            onClick = { selectedDeviceId?.let { onGenerateConfig(it, selectedTemplate) } },
                            enabled = selectedDeviceId != null,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Generate & Validate Against Device Hardware", fontSize = 12.sp)
                        }
                    }

                    if (configReport != null) {
                        item {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(1.dp, if (configReport.isValid) Color(0xFF22C55E) else Color(0xFFEF4444)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(
                                        text = "${configReport.hostname} • ${configReport.hardwareModel} (${configReport.iosVersion})",
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp
                                    )
                                    Text(configReport.explanation, fontSize = 12.sp)
                                    if (configReport.unsupportedCommands.isNotEmpty()) {
                                        Surface(color = Color(0xFF7F1D1D), shape = RoundedCornerShape(6.dp), modifier = Modifier.fillMaxWidth()) {
                                            Column(modifier = Modifier.padding(8.dp)) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Icon(Icons.Default.Warning, contentDescription = null, tint = Color(0xFFFCA5A5), modifier = Modifier.size(16.dp))
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text("Unsupported Commands on This Model:", color = Color(0xFFFECACA), fontWeight = FontWeight.Bold, fontSize = 11.sp)
                                                }
                                                configReport.unsupportedCommands.forEach {
                                                    Text("• $it", color = Color(0xFFFECACA), fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                                                }
                                            }
                                        }
                                    }
                                    if (configReport.warnings.isNotEmpty()) {
                                        configReport.warnings.forEach { w ->
                                            Text("⚠ $w", color = Color(0xFFFBBF24), fontSize = 11.sp)
                                        }
                                    }
                                    Text("Config Diff vs Live Running-Config (${configReport.diffLines.size} additions):", fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
                                    Surface(color = Color(0xFF060B14), shape = RoundedCornerShape(6.dp), modifier = Modifier.fillMaxWidth()) {
                                        Text(
                                            text = configReport.diffLines.joinToString("\n").ifEmpty { "(no changes)" },
                                            color = Color(0xFF34D399),
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            modifier = Modifier.padding(8.dp)
                                        )
                                    }
                                    Text("Expected Result: ${configReport.expectedResult}", fontSize = 11.sp, color = Color(0xFF86EFAC))
                                    Button(
                                        onClick = { onApplyValidatedConfig(configReport) },
                                        enabled = configReport.isValid,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(if (configReport.isValid) "Approve & Apply Validated Config" else "Blocked — Incompatible With Device Model", fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
