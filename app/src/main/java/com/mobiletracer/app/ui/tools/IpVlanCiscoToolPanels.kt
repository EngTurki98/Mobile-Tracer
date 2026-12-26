package com.mobiletracer.app.ui.tools

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import com.mobiletracer.app.viewmodel.TopologyViewModel
import com.mobiletracer.app.viewmodel.WorkspaceUiState
import com.mobiletracer.engine.model.CiscoHardwareModel
import com.mobiletracer.engine.model.DeviceType
import com.mobiletracer.engine.toolkit.IpAddressingToolkit
import com.mobiletracer.engine.toolkit.IpPlanEntry
import com.mobiletracer.engine.toolkit.PortConfigRequest
import com.mobiletracer.engine.toolkit.PortConfigRole
import com.mobiletracer.engine.toolkit.PortMappingRow
import com.mobiletracer.engine.toolkit.TrunkEndpointInput
import com.mobiletracer.engine.toolkit.VlanAndCiscoConfigToolkit
import com.mobiletracer.engine.toolkit.VlsmRequirement

@Composable
fun IpVlanCiscoToolContent(
    toolId: NetworkToolId,
    state: WorkspaceUiState,
    viewModel: TopologyViewModel,
    onCopy: (String, String) -> Unit,
    onExport: (String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        when (toolId) {
            NetworkToolId.IPV4_SUBNET -> item { Ipv4SubnetToolPanel(state, onCopy) }
            NetworkToolId.IPV6_SUBNET -> item { Ipv6SubnetToolPanel(onCopy) }
            NetworkToolId.VLSM_ALLOCATOR -> item { VlsmAllocatorToolPanel(onCopy, onExport) }
            NetworkToolId.CIDR_SUMMARY -> item { CidrSummarySplitterPanel(onCopy) }
            NetworkToolId.IP_CONVERTER -> item { IpConverterPanel(onCopy) }
            NetworkToolId.IP_VLAN_PLANNER -> item { IpVlanPlannerPanel(state, viewModel, onCopy, onExport) }
            NetworkToolId.TRUNK_ANALYZER -> item { TrunkAnalyzerPanel(viewModel, onCopy) }
            NetworkToolId.PORT_CONFIG_GEN -> item { PortConfigGeneratorPanel(state, viewModel, onCopy) }
            NetworkToolId.INTERFACE_RANGE -> item { InterfaceRangeGeneratorPanel(state, viewModel, onCopy) }
            NetworkToolId.CONFIG_ANALYZER -> item { ConfigAnalyzerPanel(state, viewModel, onCopy) }
            NetworkToolId.CONFIG_DIFF -> item { ConfigDiffPanel(state, viewModel, onCopy) }
            NetworkToolId.SHOW_ANALYZER -> item { ShowOutputAnalyzerPanel(state, viewModel, onCopy) }
            NetworkToolId.DESC_PORT_MAP -> item { InterfaceDescAndPortMapPanel(onCopy, onExport) }
            else -> Unit
        }
    }
}

@Composable
private fun Ipv4SubnetToolPanel(state: WorkspaceUiState, onCopy: (String, String) -> Unit) {
    var ipInput by remember { mutableStateOf("192.168.10.45/24") }
    var maskInput by remember { mutableStateOf("") }
    val ipDevices = remember(state.devices) { state.devices.filter { !it.primaryIpLabel.isNullOrBlank() } }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (ipDevices.isNotEmpty()) {
            Text("Pull IP from Live Topology Device:", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(ipDevices, key = { it.id.value }) { dev ->
                    FilterChip(
                        selected = ipInput == dev.primaryIpLabel,
                        onClick = {
                            ipInput = dev.primaryIpLabel.orEmpty()
                            maskInput = ""
                        },
                        label = { Text("${dev.hostname}: ${dev.primaryIpLabel}", fontSize = 10.sp) }
                    )
                }
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("192.168.10.45/24", "10.0.0.1/31", "172.16.1.1/32", "10.1.1.5/30", "0.0.0.0/0").forEach { ex ->
                item {
                    FilterChip(selected = ipInput == ex, onClick = { ipInput = ex; maskInput = "" }, label = { Text(ex, fontSize = 10.sp) })
                }
            }
        }
        OutlinedTextField(
            value = ipInput,
            onValueChange = { ipInput = it },
            label = { Text("IPv4 / CIDR (e.g. 192.168.10.45/24)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = maskInput,
            onValueChange = { maskInput = it },
            label = { Text("Optional Subnet Mask (if no /CIDR above)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        val result = remember(ipInput, maskInput) { IpAddressingToolkit.calculateIpv4Subnet(ipInput, maskInput) }
        result.fold(
            onSuccess = { r ->
                val summaryText = buildString {
                    appendLine("Network:   ${r.networkAddress}/${r.prefixLength}")
                    appendLine("Mask:      ${r.subnetMask} (Wildcard ${r.wildcardMask})")
                    appendLine("Broadcast: ${r.broadcastAddress}")
                    appendLine("Usable:    ${r.usableRange} (${r.usableHosts} hosts / ${r.totalAddresses} total)")
                    appendLine("Scope:     ${r.addressScope} | ${r.ipClass}")
                    appendLine("Binary IP: ${r.ipBinary}")
                }
                ToolResultCard(title = "IPv4 Subnet Breakdown [CALCULATED]", copyPayload = summaryText, onCopy = onCopy) {
                    KeyValueLine("Network", "${r.networkAddress}/${r.prefixLength}")
                    KeyValueLine("Subnet Mask", r.subnetMask)
                    KeyValueLine("Wildcard Mask", r.wildcardMask)
                    KeyValueLine("Broadcast", r.broadcastAddress)
                    KeyValueLine("First Usable", r.firstUsableHost)
                    KeyValueLine("Last Usable", r.lastUsableHost)
                    KeyValueLine("Usable / Total", "${r.usableHosts} / ${r.totalAddresses}")
                    KeyValueLine("Class", r.ipClass)
                    KeyValueLine("Scope", r.addressScope)
                    HorizontalDivider()
                    Text("IP Binary:   ${r.ipBinary}", fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                    Text("Mask Binary: ${r.maskBinary}", fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                    Text("Net Bits (${r.prefixLength}): ${r.networkPortionBits}", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Color(0xFF38BDF8))
                    Text("Host Bits (${32 - r.prefixLength}): ${r.hostPortionBits}", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Color(0xFF22C55E))
                    Text(r.explanation, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            onFailure = { err ->
                Text("Input Error: ${err.message}", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
            }
        )
    }
}

@Composable
private fun Ipv6SubnetToolPanel(onCopy: (String, String) -> Unit) {
    var input by remember { mutableStateOf("2001:db8:acad:1::10/64") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("2001:db8:acad::/48", "2001:db8:1::10/64", "fe80::1/64", "fc00:10::1/48", "ff02::5/128").forEach { ex ->
                item { FilterChip(selected = input == ex, onClick = { input = ex }, label = { Text(ex, fontSize = 10.sp) }) }
            }
        }
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            label = { Text("IPv6 Address / Prefix") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        val res = remember(input) { IpAddressingToolkit.calculateIpv6Subnet(input) }
        res.fold(
            onSuccess = { r ->
                val text = "Prefix: ${r.networkPrefix}\nExpanded: ${r.expandedAddress}\nCompressed: ${r.compressedAddress}\nClass: ${r.classification}\n/64 Subnets: ${r.subnet64Count}"
                ToolResultCard(title = "IPv6 128-Bit Analysis [CALCULATED]", copyPayload = text, onCopy = onCopy) {
                    KeyValueLine("Network Prefix", r.networkPrefix)
                    KeyValueLine("Compressed", r.compressedAddress)
                    KeyValueLine("Classification", r.classification)
                    KeyValueLine("/64 Subnet Count", r.subnet64Count)
                    KeyValueLine("Host Portion", r.hostPortionHex)
                    Text("Expanded: ${r.expandedAddress}", fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                    Text("Range: ${r.firstAddress} – ${r.lastAddress}", fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                    if (r.sampleSubnets.isNotEmpty()) {
                        Text("Planned Subnets: ${r.sampleSubnets.joinToString(", ")}", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Color(0xFF38BDF8))
                    }
                    Text(r.explanation, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            onFailure = { Text("Input Error: ${it.message}", color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
        )
    }
}

@Composable
private fun VlsmAllocatorToolPanel(onCopy: (String, String) -> Unit, onExport: (String, String) -> Unit) {
    var baseCidr by remember { mutableStateOf("10.10.0.0/22") }
    var reqText by remember { mutableStateOf("Staff=200\nCCTV=100\nVoice=50\nManagement=25\nWAN-P2P=2") }
    var useSlash31 by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(value = baseCidr, onValueChange = { baseCidr = it }, label = { Text("Base Supernet (CIDR)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(
            value = reqText,
            onValueChange = { reqText = it },
            label = { Text("Networks (one per line: Name=HostCount)") },
            minLines = 4,
            maxLines = 8,
            modifier = Modifier.fillMaxWidth()
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = useSlash31, onCheckedChange = { useSlash31 = it })
            Text("Use RFC 3021 /31 for 2-host P2P links", fontSize = 11.sp)
        }
        val reqs = remember(reqText) {
            reqText.lines().mapNotNull { line ->
                val parts = line.split("=", ":", ",")
                if (parts.size >= 2) {
                    val h = parts[1].trim().toIntOrNull()
                    if (h != null && h > 0) VlsmRequirement(parts[0].trim(), h) else null
                } else null
            }
        }
        val res = remember(baseCidr, reqs, useSlash31) { IpAddressingToolkit.calculateVlsm(baseCidr, reqs, useSlash31) }
        res.fold(
            onSuccess = { plan ->
                val csv = buildString {
                    appendLine("Network,Required_Hosts,Allocated_Subnet,Mask,Usable_Range,Broadcast,Spare")
                    plan.allocations.forEach { a ->
                        appendLine("${a.name},${a.requiredHosts},${a.allocatedNetwork},${a.subnetMask},${a.usableRange},${a.broadcastAddress},${a.remainingAddresses}")
                    }
                }
                ToolResultCard(
                    title = "VLSM Plan (${"%.1f".format(plan.utilizationPercent)}% of ${plan.baseNetwork})",
                    accent = if (plan.succeeded) Color(0xFF22C55E) else Color(0xFFEF4444),
                    copyPayload = csv,
                    onCopy = onCopy,
                    exportFileName = "vlsm_plan.csv",
                    exportPayload = csv,
                    onExport = onExport
                ) {
                    plan.warnings.forEach { w -> Text("⚠ $w", color = Color(0xFFEF4444), fontSize = 11.sp) }
                    plan.allocations.forEach { a ->
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            color = MaterialTheme.colorScheme.surface,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(7.dp)) {
                                Text("${a.name}: ${a.allocatedNetwork} (${a.subnetMask})", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                                Text("Req ${a.requiredHosts} • Cap ${a.usableCapacity} • Spare ${a.remainingAddresses} • Range: ${a.usableRange}", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Text(plan.remainingSpaceSummary, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            onFailure = { Text("Input Error: ${it.message}", color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
        )
    }
}

@Composable
private fun CidrSummarySplitterPanel(onCopy: (String, String) -> Unit) {
    var routesText by remember { mutableStateOf("192.168.0.0/24\n192.168.1.0/24\n192.168.2.0/24\n192.168.3.0/24") }
    var splitBase by remember { mutableStateOf("10.20.0.0/22") }
    var splitTarget by remember { mutableStateOf("24") }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("CIDR Route Summarization / Supernetting", fontWeight = FontWeight.Bold, fontSize = 13.sp)
        OutlinedTextField(value = routesText, onValueChange = { routesText = it }, label = { Text("Prefixes (one CIDR per line)") }, minLines = 3, maxLines = 6, modifier = Modifier.fillMaxWidth())
        val sumRes = remember(routesText) { IpAddressingToolkit.summarizeCidrRoutes(routesText.lines()) }
        sumRes.fold(
            onSuccess = { s ->
                val copy = "Summary: ${s.summaryNetwork}\nMask: ${s.summaryMask}\nRange: ${s.summaryRange}\nExact Fit: ${s.exactContiguousFit}"
                ToolResultCard(
                    title = "Summary Route",
                    accent = if (s.exactContiguousFit) Color(0xFF22C55E) else Color(0xFFF59E0B),
                    copyPayload = copy,
                    onCopy = onCopy
                ) {
                    KeyValueLine("Summary CIDR", s.summaryNetwork)
                    KeyValueLine("Summary Mask", s.summaryMask)
                    KeyValueLine("Covered Range", s.summaryRange)
                    KeyValueLine("Contiguous Fit", if (s.exactContiguousFit) "EXACT (0 Gaps)" else "SUPERNET (Contains Gaps)")
                    Text(s.explanation, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            onFailure = { Text("Error: ${it.message}", color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
        )

        HorizontalDivider()
        Text("Subnet Splitter", fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = splitBase, onValueChange = { splitBase = it }, label = { Text("Base CIDR") }, singleLine = true, modifier = Modifier.weight(1.5f))
            OutlinedTextField(value = splitTarget, onValueChange = { splitTarget = it }, label = { Text("New /Prefix") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        val splitRes = remember(splitBase, splitTarget) {
            IpAddressingToolkit.splitSubnet(splitBase, splitTarget.trim().toIntOrNull() ?: 24)
        }
        splitRes.fold(
            onSuccess = { subs ->
                val text = subs.joinToString("\n") { "${it.networkAddress}/${it.prefixLength}  (${it.usableRange})" }
                ToolResultCard(title = "Split into ${subs.size} Subnets", copyPayload = text, onCopy = onCopy) {
                    subs.take(16).forEach { sub ->
                        Text("${sub.networkAddress}/${sub.prefixLength}  •  ${sub.usableRange}", fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                    }
                    if (subs.size > 16) Text("... and ${subs.size - 16} more (tap Copy for full list)", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            onFailure = { Text("Split Error: ${it.message}", color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
        )
    }
}

@Composable
private fun IpConverterPanel(onCopy: (String, String) -> Unit) {
    var input by remember { mutableStateOf("192.168.1.1/24") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("192.168.1.1/24", "0x0A000001", "3232235777", "11000000.10101000.00000001.00000001").forEach { ex ->
                item { FilterChip(selected = input == ex, onClick = { input = ex }, label = { Text(ex, fontSize = 10.sp) }) }
            }
        }
        OutlinedTextField(value = input, onValueChange = { input = it }, label = { Text("Dotted IP, IP/CIDR, 0xHex, Decimal, or Binary") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        val res = remember(input) { IpAddressingToolkit.convertIpAddress(input) }
        res.fold(
            onSuccess = { r ->
                val copy = "Dotted: ${r.dottedDecimal}\nDecimal: ${r.unsignedDecimal}\nHex: ${r.hexRepresentation}\nBinary: ${r.dottedBinary}"
                ToolResultCard(title = "Converted Representations", copyPayload = copy, onCopy = onCopy) {
                    KeyValueLine("Dotted Decimal", r.dottedDecimal)
                    KeyValueLine("32-bit Unsigned", r.unsignedDecimal.toString())
                    KeyValueLine("Hexadecimal", r.hexRepresentation)
                    KeyValueLine("Dotted Binary", r.dottedBinary)
                    if (r.prefixLength != null) {
                        KeyValueLine("CIDR / Mask", "/${r.prefixLength} (${r.subnetMask})")
                        KeyValueLine("Wildcard Mask", r.wildcardMask.orEmpty())
                    }
                }
            },
            onFailure = { Text("Error: ${it.message}", color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
        )
    }
}

@Composable
private fun IpVlanPlannerPanel(
    state: WorkspaceUiState,
    viewModel: TopologyViewModel,
    onCopy: (String, String) -> Unit,
    onExport: (String, String) -> Unit
) {
    var entries by remember {
        mutableStateOf(
            listOf(
                IpPlanEntry("p1", 10, "MGMT", "Management", "All Floors", "10.10.10.0/24", "10.10.10.1", "Static Only", 40, "Switches/WLC/APs", "ACL Restricted SSH"),
                IpPlanEntry("p2", 20, "STAFF", "Corporate LAN", "Floors 1-10", "10.10.20.0/23", "10.10.20.1", "10.10.20.50-21.250", 300, "Workstations", "802.1X + DAI"),
                IpPlanEntry("p3", 30, "VOICE", "IP Phones", "Floors 1-10", "10.10.30.0/24", "10.10.30.1", "10.10.30.20-250", 150, "Cisco IP Phones", "DSCP EF 46 LLQ"),
                IpPlanEntry("p4", 40, "CCTV", "Security Cameras", "All Floors", "10.10.40.0/24", "10.10.40.1", "Static NVR", 120, "PoE+ Cameras", "No Internet Access"),
                IpPlanEntry("p5", 60, "GUEST", "Guest Wi-Fi", "Floors 1-10", "10.10.60.0/22", "10.10.60.1", "10.10.60.20-63.250", 600, "Guest WLAN", "DMZ / RFC1918 Blocked")
            )
        )
    }
    var newVlan by remember { mutableStateOf("70") }
    var newName by remember { mutableStateOf("SERVERS") }
    var newCidr by remember { mutableStateOf("10.10.70.0/24") }
    var newGw by remember { mutableStateOf("10.10.70.1") }
    var newHosts by remember { mutableStateOf("60") }

    val report = remember(entries) { IpAddressingToolkit.auditAndExportIpPlan(entries) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = {
                    val live = viewModel.extractLiveIpPlan()
                    if (live.isNotEmpty()) entries = live
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("Import Live Topology (${state.devices.size} dev)", fontSize = 11.sp)
            }
            OutlinedButton(
                onClick = { onExport("${state.labName}_ip_vlan_plan.csv", report.csvExport) }
            ) {
                Text("Export CSV", fontSize = 11.sp)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = newVlan, onValueChange = { newVlan = it }, label = { Text("VLAN") }, singleLine = true, modifier = Modifier.weight(0.7f))
            OutlinedTextField(value = newName, onValueChange = { newName = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.weight(1.2f))
            OutlinedTextField(value = newCidr, onValueChange = { newCidr = it }, label = { Text("Subnet/CIDR") }, singleLine = true, modifier = Modifier.weight(1.4f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(value = newGw, onValueChange = { newGw = it }, label = { Text("Gateway") }, singleLine = true, modifier = Modifier.weight(1.3f))
            OutlinedTextField(value = newHosts, onValueChange = { newHosts = it }, label = { Text("Hosts") }, singleLine = true, modifier = Modifier.weight(0.8f))
            Button(onClick = {
                entries = entries + IpPlanEntry(
                    id = "p-${System.currentTimeMillis()}",
                    vlanId = newVlan.toIntOrNull() ?: 1,
                    name = newName.trim().ifEmpty { "NEW" },
                    departmentOrSystem = newName.trim(),
                    floorOrLocation = "Campus",
                    subnetCidr = newCidr.trim(),
                    defaultGateway = newGw.trim(),
                    dhcpScope = "Auto",
                    requiredHosts = newHosts.toIntOrNull() ?: 20
                )
            }) { Text("+ Add", fontSize = 11.sp) }
        }

        ToolResultCard(
            title = "IP & VLAN Plan Audit (${entries.size} rows • ${report.totalUsableCapacity} usable IPs)",
            accent = if (report.errors.isEmpty()) Color(0xFF22C55E) else Color(0xFFEF4444),
            copyPayload = report.markdownExport,
            onCopy = onCopy,
            exportFileName = "${state.labName}_ip_plan.md",
            exportPayload = report.markdownExport,
            onExport = onExport
        ) {
            if (report.errors.isEmpty()) {
                Text("✓ Zero overlapping subnets, duplicate VLANs, or capacity violations.", color = Color(0xFF22C55E), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            } else {
                report.errors.forEach { Text("✗ $it", color = Color(0xFFEF4444), fontSize = 11.sp) }
            }
            report.warnings.forEach { Text("⚠ $it", color = Color(0xFFF59E0B), fontSize = 11.sp) }
            HorizontalDivider()
            entries.forEach { e ->
                Text(
                    text = "VLAN ${e.vlanId} [${e.name}] • ${e.subnetCidr} • GW ${e.defaultGateway} • Req ${e.requiredHosts}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp
                )
            }
        }
    }
}

@Composable
private fun TrunkAnalyzerPanel(viewModel: TopologyViewModel, onCopy: (String, String) -> Unit) {
    var localNative by remember { mutableStateOf("1") }
    var localAllowed by remember { mutableStateOf("10,20,30") }
    var localDb by remember { mutableStateOf("1,10,20,30") }
    var remoteNative by remember { mutableStateOf("99") }
    var remoteAllowed by remember { mutableStateOf("10,20") }
    var remoteDb by remember { mutableStateOf("1,10,20") }
    var liveResults by remember { mutableStateOf<List<Pair<String, com.mobiletracer.engine.toolkit.TrunkAnalysisResult>>>(emptyList()) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            onClick = { liveResults = viewModel.inspectLiveTrunks() },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Inspect Live Trunks in Active Topology", fontSize = 12.sp)
        }
        if (liveResults.isNotEmpty()) {
            liveResults.forEach { (label, r) ->
                ToolResultCard(
                    title = "Live Trunk: $label",
                    accent = if (r.healthy) Color(0xFF22C55E) else Color(0xFFEF4444)
                ) {
                    r.findings.forEach { Text("• $it", fontSize = 11.sp) }
                    r.recommendedFixes.forEach { Text("Fix: $it", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Color(0xFF38BDF8)) }
                }
            }
        }
        HorizontalDivider()
        Text("Manual Local vs Remote Trunk Comparison", fontWeight = FontWeight.Bold, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = localNative, onValueChange = { localNative = it }, label = { Text("Local Native") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = remoteNative, onValueChange = { remoteNative = it }, label = { Text("Remote Native") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = localAllowed, onValueChange = { localAllowed = it }, label = { Text("Local Allowed") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = remoteAllowed, onValueChange = { remoteAllowed = it }, label = { Text("Remote Allowed") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = localDb, onValueChange = { localDb = it }, label = { Text("Local VLAN DB") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = remoteDb, onValueChange = { remoteDb = it }, label = { Text("Remote VLAN DB") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        val res = remember(localNative, localAllowed, localDb, remoteNative, remoteAllowed, remoteDb) {
            VlanAndCiscoConfigToolkit.analyzeTrunk(
                TrunkEndpointInput("SW-LOCAL", "Te1/1/1", true, localNative.toIntOrNull() ?: 1, localAllowed, localDb),
                TrunkEndpointInput("SW-REMOTE", "Te1/1/1", true, remoteNative.toIntOrNull() ?: 1, remoteAllowed, remoteDb)
            )
        }
        ToolResultCard(
            title = if (res.healthy) "Trunk Healthy" else "Trunk Mismatch Detected",
            accent = if (res.healthy) Color(0xFF22C55E) else Color(0xFFEF4444),
            copyPayload = (res.findings + res.recommendedFixes).joinToString("\n"),
            onCopy = onCopy
        ) {
            KeyValueLine("Forwarding VLANs", res.forwardingVlans.joinToString(",").ifEmpty { "None" })
            res.findings.forEach { Text("• $it", fontSize = 11.sp) }
            res.recommendedFixes.forEach { Text("CLI Fix: $it", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Color(0xFF38BDF8)) }
        }
    }
}

@Composable
private fun PortConfigGeneratorPanel(state: WorkspaceUiState, viewModel: TopologyViewModel, onCopy: (String, String) -> Unit) {
    var model by remember { mutableStateOf(CiscoHardwareModel.CATALYST_9300) }
    var role by remember { mutableStateOf(PortConfigRole.ACCESS) }
    var iface by remember { mutableStateOf("GigabitEthernet1/0/1") }
    var desc by remember { mutableStateOf("STAFF-WORKSTATION") }
    var accessVlan by remember { mutableStateOf("10") }
    var voiceVlan by remember { mutableStateOf("20") }
    var allowedVlans by remember { mutableStateOf("10,20,30") }
    var ipAddr by remember { mutableStateOf("10.10.1.2") }
    var mask by remember { mutableStateOf("255.255.255.252") }
    val ciscoDevs = remember(state.devices) { state.devices.filter { it.deviceType == DeviceType.SWITCH_L2 || it.deviceType == DeviceType.SWITCH_L3 || it.deviceType == DeviceType.ROUTER } }
    var targetApplyDev by remember(ciscoDevs) { mutableStateOf(ciscoDevs.firstOrNull()?.id) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Cisco Platform:", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(listOf(CiscoHardwareModel.CATALYST_2960X, CiscoHardwareModel.CATALYST_9200L, CiscoHardwareModel.CATALYST_9300, CiscoHardwareModel.CATALYST_3650, CiscoHardwareModel.ISR_4321)) { m ->
                FilterChip(selected = model == m, onClick = { model = m }, label = { Text(m.displayName, fontSize = 10.sp) })
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(PortConfigRole.entries) { r ->
                FilterChip(selected = role == r, onClick = { role = r }, label = { Text(r.label, fontSize = 10.sp) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = iface, onValueChange = { iface = it }, label = { Text("Interface") }, singleLine = true, modifier = Modifier.weight(1.1f))
            OutlinedTextField(value = desc, onValueChange = { desc = it }, label = { Text("Description") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        when (role) {
            PortConfigRole.ACCESS -> Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(value = accessVlan, onValueChange = { accessVlan = it }, label = { Text("Access VLAN") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(value = voiceVlan, onValueChange = { voiceVlan = it }, label = { Text("Voice VLAN") }, singleLine = true, modifier = Modifier.weight(1f))
            }
            PortConfigRole.TRUNK, PortConfigRole.ETHERCHANNEL_LACP -> {
                OutlinedTextField(value = allowedVlans, onValueChange = { allowedVlans = it }, label = { Text("Allowed VLANs") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            PortConfigRole.ROUTED -> Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(value = ipAddr, onValueChange = { ipAddr = it }, label = { Text("IPv4 Address") }, singleLine = true, modifier = Modifier.weight(1f))
                OutlinedTextField(value = mask, onValueChange = { mask = it }, label = { Text("Mask") }, singleLine = true, modifier = Modifier.weight(1f))
            }
        }

        val gen = remember(model, role, iface, desc, accessVlan, voiceVlan, allowedVlans, ipAddr, mask) {
            VlanAndCiscoConfigToolkit.generatePortConfig(
                PortConfigRequest(
                    model = model,
                    interfaceName = iface,
                    role = role,
                    description = desc,
                    accessVlan = accessVlan.toIntOrNull() ?: 10,
                    voiceVlan = voiceVlan.toIntOrNull(),
                    allowedVlans = allowedVlans,
                    ipv4Address = ipAddr,
                    subnetMask = mask
                )
            )
        }
        val script = gen.commands.joinToString("\n")
        ToolResultCard(
            title = "Generated Cisco CLI (${model.osFamily} ${model.iosVersion})",
            accent = if (gen.unsupportedNotes.isEmpty()) Color(0xFF22C55E) else Color(0xFFEF4444),
            copyPayload = script,
            onCopy = onCopy
        ) {
            gen.unsupportedNotes.forEach { Text("✗ UNSUPPORTED: $it", color = Color(0xFFEF4444), fontSize = 11.sp, fontWeight = FontWeight.Bold) }
            gen.warnings.forEach { Text("⚠ $it", color = Color(0xFFF59E0B), fontSize = 11.sp) }
            Text(script, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            if (ciscoDevs.isNotEmpty() && gen.unsupportedNotes.isEmpty()) {
                HorizontalDivider()
                Text("Push Directly to Live Topology Device:", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                DevicePickerRow(ciscoDevs, targetApplyDev, { targetApplyDev = it.id })
                Button(
                    onClick = { targetApplyDev?.let { viewModel.applyCliFixToDevice(it.value, gen.commands) } },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Apply CLI to ${ciscoDevs.firstOrNull { it.id == targetApplyDev }?.hostname ?: "Device"}", fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun InterfaceRangeGeneratorPanel(state: WorkspaceUiState, viewModel: TopologyViewModel, onCopy: (String, String) -> Unit) {
    var rawPorts by remember { mutableStateOf("Gi1/0/1, Gi1/0/2, Gi1/0/3, Gi1/0/4, Gi1/0/7, Te1/1/1, Te1/1/2") }
    val ciscoDevs = remember(state.devices) { state.devices.filter { it.deviceType != DeviceType.PC && it.deviceType != DeviceType.SERVER } }
    var validateDevId by remember { mutableStateOf<com.mobiletracer.engine.model.DeviceId?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Optional: Validate Ports Against Live Device:", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item { FilterChip(selected = validateDevId == null, onClick = { validateDevId = null }, label = { Text("Standalone", fontSize = 10.sp) }) }
            items(ciscoDevs, key = { it.id.value }) { d ->
                FilterChip(selected = validateDevId == d.id, onClick = { validateDevId = d.id }, label = { Text(d.hostname, fontSize = 10.sp) })
            }
        }
        OutlinedTextField(value = rawPorts, onValueChange = { rawPorts = it }, label = { Text("Interfaces (comma or newline separated)") }, minLines = 2, modifier = Modifier.fillMaxWidth())
        val res = remember(rawPorts, validateDevId) { viewModel.generateInterfaceRange(rawPorts, validateDevId) }
        res.fold(
            onSuccess = { r ->
                ToolResultCard(
                    title = "Cisco Interface Range (${r.expandedCount} ports)",
                    accent = if (r.missingInterfaces.isEmpty()) Color(0xFF22C55E) else Color(0xFFF59E0B),
                    copyPayload = r.command,
                    onCopy = onCopy
                ) {
                    Text(r.command, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Text(r.explanation, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            onFailure = { Text("Parse Error: ${it.message}", color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
        )
    }
}

@Composable
private fun ConfigAnalyzerPanel(state: WorkspaceUiState, viewModel: TopologyViewModel, onCopy: (String, String) -> Unit) {
    var configText by remember {
        mutableStateOf(
            "hostname ACCESS-SW1\nip routing\ninterface GigabitEthernet1/0/1\n switchport mode access\n switchport access vlan 1\n spanning-tree portfast\nline vty 0 4\n transport input telnet"
        )
    }
    var model by remember { mutableStateOf(CiscoHardwareModel.CATALYST_2960X) }
    val ciscoDevs = remember(state.devices) { state.devices.filter { it.deviceType != DeviceType.PC && it.deviceType != DeviceType.SERVER && it.deviceType != DeviceType.ACCESS_POINT && it.deviceType != DeviceType.WLC } }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (ciscoDevs.isNotEmpty()) {
            Text("Pull Live running-config from Topology:", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(ciscoDevs, key = { it.id.value }) { dev ->
                    FilterChip(
                        selected = false,
                        onClick = {
                            val (cfg, devModel) = viewModel.pullRunningConfig(dev.id)
                            if (cfg.isNotBlank()) configText = cfg
                            if (devModel != null) model = devModel
                        },
                        label = { Text("Pull ${dev.hostname}", fontSize = 10.sp) }
                    )
                }
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(listOf(CiscoHardwareModel.CATALYST_2960X, CiscoHardwareModel.CATALYST_9300, CiscoHardwareModel.ISR_4321, CiscoHardwareModel.ASA_5506X)) { m ->
                FilterChip(selected = model == m, onClick = { model = m }, label = { Text(m.displayName, fontSize = 10.sp) })
            }
        }
        OutlinedTextField(value = configText, onValueChange = { configText = it }, label = { Text("Paste Cisco Running-Config") }, minLines = 5, maxLines = 10, modifier = Modifier.fillMaxWidth())
        val report = remember(configText, model) { VlanAndCiscoConfigToolkit.analyzeRunningConfig(configText, model) }
        ToolResultCard(
            title = "Config Audit (${report.targetModel})",
            accent = if (report.findings.none { it.severity == "CRITICAL" }) Color(0xFF22C55E) else Color(0xFFEF4444),
            copyPayload = report.summary + "\n" + report.findings.joinToString("\n") { "[${it.severity}] ${it.category}: ${it.evidence} -> ${it.recommendation}" },
            onCopy = onCopy
        ) {
            Text(report.summary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            report.findings.forEach { f ->
                val c = when (f.severity) {
                    "CRITICAL" -> Color(0xFFEF4444)
                    "WARNING" -> Color(0xFFF59E0B)
                    else -> Color(0xFF38BDF8)
                }
                Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.surface, border = BorderStroke(1.dp, c.copy(alpha = 0.5f)), modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(7.dp)) {
                        Text("[${f.severity}] ${f.category}", fontWeight = FontWeight.Bold, fontSize = 11.sp, color = c)
                        Text(f.evidence, fontSize = 10.sp)
                        Text("Fix: ${f.recommendation}", fontSize = 10.sp, color = Color(0xFF22C55E))
                    }
                }
            }
        }
    }
}

@Composable
private fun ConfigDiffPanel(state: WorkspaceUiState, viewModel: TopologyViewModel, onCopy: (String, String) -> Unit) {
    var baseCfg by remember { mutableStateOf("interface GigabitEthernet0/0\n ip address 10.0.0.1 255.255.255.0\n no shutdown") }
    var candCfg by remember { mutableStateOf("interface GigabitEthernet0/0\n ip address 10.0.0.1 255.255.255.0\n ip access-group EDGE_IN in\n shutdown") }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val firstCisco = state.devices.firstOrNull { it.deviceType == DeviceType.ROUTER || it.deviceType == DeviceType.SWITCH_L3 || it.deviceType == DeviceType.SWITCH_L2 }
        if (firstCisco != null) {
            OutlinedButton(onClick = {
                val (runCfg, _) = viewModel.pullRunningConfig(firstCisco.id)
                val startCfg = viewModel.pullStartupConfig(firstCisco.id)
                baseCfg = startCfg.ifBlank { runCfg }
                candCfg = runCfg
            }) { Text("Compare startup-config vs running-config (${firstCisco.hostname})", fontSize = 11.sp) }
        }
        OutlinedTextField(value = baseCfg, onValueChange = { baseCfg = it }, label = { Text("Baseline Config") }, minLines = 3, maxLines = 6, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = candCfg, onValueChange = { candCfg = it }, label = { Text("Candidate Config") }, minLines = 3, maxLines = 6, modifier = Modifier.fillMaxWidth())
        val diff = remember(baseCfg, candCfg) { VlanAndCiscoConfigToolkit.diffConfigurations(baseCfg, candCfg) }
        ToolResultCard(
            title = "Config Diff (${diff.summary})",
            accent = if (diff.disruptiveCount > 0) Color(0xFFF59E0B) else Color(0xFF38BDF8),
            copyPayload = diff.lines.joinToString("\n") { it.lineText },
            onCopy = onCopy
        ) {
            diff.lines.forEach { l ->
                val color = if (l.kind == "ADDED") Color(0xFF22C55E) else Color(0xFFEF4444)
                Text(
                    text = l.lineText + if (l.potentiallyDisruptive) "  [DISRUPTIVE]" else "",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = color
                )
            }
        }
    }
}

@Composable
private fun ShowOutputAnalyzerPanel(state: WorkspaceUiState, viewModel: TopologyViewModel, onCopy: (String, String) -> Unit) {
    var outputText by remember {
        mutableStateOf(
            "Neighbor ID     Pri   State           Dead Time   Address         Interface\n" +
                "2.2.2.2           1   EXSTART/DR      00:00:34    10.0.0.2        Gi0/0"
        )
    }
    val ciscoDevs = remember(state.devices) { state.devices.filter { it.deviceType == DeviceType.ROUTER || it.deviceType == DeviceType.SWITCH_L2 || it.deviceType == DeviceType.SWITCH_L3 } }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (ciscoDevs.isNotEmpty()) {
            val d = ciscoDevs.first()
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("show interfaces status", "show vlan brief", "show ip route", "show ip ospf neighbor", "show spanning-tree").forEach { cmd ->
                    item {
                        FilterChip(selected = false, onClick = { outputText = viewModel.runReadOnlyShowCommand(d.id, cmd) }, label = { Text("${d.hostname}: $cmd", fontSize = 10.sp) })
                    }
                }
            }
        }
        OutlinedTextField(value = outputText, onValueChange = { outputText = it }, label = { Text("Paste Cisco 'show' Output") }, minLines = 5, maxLines = 10, modifier = Modifier.fillMaxWidth())
        val report = remember(outputText) { VlanAndCiscoConfigToolkit.analyzeShowOutput(outputText) }
        ToolResultCard(
            title = "Detected: ${report.detectedCommand}",
            accent = if (report.anomalies.isEmpty()) Color(0xFF22C55E) else Color(0xFFEF4444),
            copyPayload = (report.highlights + report.anomalies + report.nextVerificationCommands).joinToString("\n"),
            onCopy = onCopy
        ) {
            Text(report.summary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            report.highlights.forEach { Text("• $it", fontSize = 11.sp) }
            report.anomalies.forEach { Text("⚠ $it", color = Color(0xFFEF4444), fontSize = 11.sp) }
            Text("Next Verification: ${report.nextVerificationCommands.joinToString(" | ")}", fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Color(0xFF38BDF8))
        }
    }
}

@Composable
private fun InterfaceDescAndPortMapPanel(onCopy: (String, String) -> Unit, onExport: (String, String) -> Unit) {
    var role by remember { mutableStateOf("UPLINK") }
    var remoteDev by remember { mutableStateOf("CORE-C9300-1") }
    var remoteIf by remember { mutableStateOf("Te1/1/1") }
    var floor by remember { mutableStateOf("FL3") }
    var room by remember { mutableStateOf("IDF-3B") }
    var system by remember { mutableStateOf("CCTV") }
    var purpose by remember { mutableStateOf("NVR Trunk") }
    var rows by remember {
        mutableStateOf(
            listOf(
                PortMappingRow("IDF1-2960X", "Gi1/0/1", "PP-01", "P01", "O-101A", "Room 101", "Staff PC", 20),
                PortMappingRow("IDF1-2960X", "Gi1/0/2", "PP-01", "P02", "O-102B", "Lobby", "CCTV Cam", 40)
            )
        )
    }

    val descLine = VlanAndCiscoConfigToolkit.generateInterfaceDescription(role, remoteDev, remoteIf, floor, room, system, purpose)
    val csv = VlanAndCiscoConfigToolkit.exportPortMappingCsv(rows)

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Interface Description Standardizer", fontWeight = FontWeight.Bold, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = role, onValueChange = { role = it }, label = { Text("Role") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = remoteDev, onValueChange = { remoteDev = it }, label = { Text("Remote Device") }, singleLine = true, modifier = Modifier.weight(1.2f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = remoteIf, onValueChange = { remoteIf = it }, label = { Text("Remote Port") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = floor, onValueChange = { floor = it }, label = { Text("Floor") }, singleLine = true, modifier = Modifier.weight(0.7f))
            OutlinedTextField(value = room, onValueChange = { room = it }, label = { Text("Room") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = system, onValueChange = { system = it }, label = { Text("System") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = purpose, onValueChange = { purpose = it }, label = { Text("Purpose") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        ToolResultCard(title = "Cisco IOS Description", copyPayload = descLine, onCopy = onCopy) {
            Text(descLine, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 11.sp)
        }
        HorizontalDivider()
        ToolResultCard(
            title = "Switch-to-Patch-Panel Port Mapping (${rows.size} entries)",
            copyPayload = csv,
            onCopy = onCopy,
            exportFileName = "cisco_port_mapping.csv",
            exportPayload = csv,
            onExport = onExport
        ) {
            rows.forEach { r ->
                Text("${r.switchName}:${r.switchPort} → ${r.patchPanel}/${r.panelPort} → ${r.outletId} (${r.room}, ${r.system}, VLAN ${r.vlanId})", fontFamily = FontFamily.Monospace, fontSize = 10.sp)
            }
            Spacer(modifier = Modifier.height(4.dp))
            OutlinedButton(onClick = {
                val n = rows.size + 1
                rows = rows + PortMappingRow("IDF1-2960X", "Gi1/0/$n", "PP-01", "P0$n", "O-10$n", room, system, 20)
            }) { Text("+ Add Next Port Row", fontSize = 11.sp) }
        }
    }
}
