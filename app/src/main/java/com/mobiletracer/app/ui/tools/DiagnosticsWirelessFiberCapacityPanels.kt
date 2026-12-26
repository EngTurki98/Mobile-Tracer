package com.mobiletracer.app.ui.tools

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import com.mobiletracer.engine.model.DeviceType
import com.mobiletracer.engine.toolkit.ArpLookupRow
import com.mobiletracer.engine.toolkit.DiagnosticsAndProtocolToolkit
import com.mobiletracer.engine.toolkit.FiberMediaPreset
import com.mobiletracer.engine.toolkit.IeeePoeStandard
import com.mobiletracer.engine.toolkit.MacLocationRow
import com.mobiletracer.engine.toolkit.PoeDeviceLoad
import com.mobiletracer.engine.toolkit.PortCheckReport
import com.mobiletracer.engine.toolkit.SimulatedDnsReport
import com.mobiletracer.engine.toolkit.SimulatedPingReport
import com.mobiletracer.engine.toolkit.SimulatedTracerouteReport
import com.mobiletracer.engine.toolkit.TopologyResilienceReport
import com.mobiletracer.engine.toolkit.WirelessFiberCapacityToolkit

@Composable
fun DiagnosticsWirelessFiberCapacityContent(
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
            NetworkToolId.SIM_PING -> item { SimulatedPingToolPanel(state, viewModel, onCopy) }
            NetworkToolId.SIM_TRACEROUTE -> item { SimulatedTracerouteToolPanel(state, viewModel, onCopy) }
            NetworkToolId.SIM_DNS -> item { SimulatedDnsToolPanel(state, viewModel, onCopy) }
            NetworkToolId.ARP_MAC_LOCATOR -> item { ArpAndMacLocatorPanel(viewModel, onCopy) }
            NetworkToolId.SIM_PORT_CHECK -> item { SimulatedPortCheckerPanel(state, viewModel, onCopy) }
            NetworkToolId.MTU_PATH -> item { MtuCalculatorPanel(onCopy) }
            NetworkToolId.BANDWIDTH_CALC -> item { BandwidthCalculatorPanel(onCopy) }
            NetworkToolId.LATENCY_JITTER -> item { LatencyJitterPanel(onCopy) }
            NetworkToolId.TCP_SEQ_BDP -> item { TcpSequenceAndBdpPanel(onCopy) }
            NetworkToolId.QOS_CALC -> item { QosCalculatorPanel(onCopy) }
            NetworkToolId.PROTOCOL_REF -> item { ProtocolReferencePanel(onCopy) }
            NetworkToolId.WIFI_CHANNELS -> item { WifiChannelReferencePanel(onCopy) }
            NetworkToolId.RF_UNITS_POWER -> item { RfFrequencyPowerUnitsPanel(onCopy) }
            NetworkToolId.RF_LINK_BUDGET -> item { FsplAndWirelessLinkBudgetPanel(onCopy) }
            NetworkToolId.FIBER_BUDGET -> item { FiberLinkBudgetPanel(onCopy) }
            NetworkToolId.CABLE_DRUMS -> item { CableMaterialPanel(onCopy) }
            NetworkToolId.POE_BUDGET -> item { PoeBudgetPanel(viewModel, onCopy) }
            NetworkToolId.SWITCH_UPLINK -> item { SwitchAndUplinkCapacityPanel(onCopy) }
            NetworkToolId.AVAILABILITY_SLA -> item { AvailabilitySlaPanel(onCopy) }
            NetworkToolId.LIVE_RESILIENCE -> item { LiveResilienceSpofPanel(viewModel, onCopy, onExport) }
            NetworkToolId.RACK_POWER -> item { RackAndPowerPanel(onCopy) }
            else -> Unit
        }
    }
}

// =============================================================================
// 1. LIVE SIMULATOR DIAGNOSTICS (REAL ENGINE PACKETS — LABELED [SIMULATED])
// =============================================================================

@Composable
private fun SimulatedPingToolPanel(state: WorkspaceUiState, viewModel: TopologyViewModel, onCopy: (String, String) -> Unit) {
    val sources = remember(state.devices) { state.devices.filter { it.deviceType == DeviceType.PC || it.deviceType == DeviceType.SERVER || it.deviceType == DeviceType.ROUTER || it.deviceType == DeviceType.SWITCH_L3 } }
    var srcId by remember(sources) { mutableStateOf(sources.firstOrNull()?.id) }
    var dstIp by remember { mutableStateOf(sources.getOrNull(1)?.primaryIpLabel?.substringBefore("/") ?: "192.168.1.20") }
    var countText by remember { mutableStateOf("4") }
    var sizeText by remember { mutableStateOf("64") }
    var report by remember { mutableStateOf<SimulatedPingReport?>(null) }
    var errMsg by remember { mutableStateOf<String?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Source Device (Live Simulator):", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        DevicePickerRow(sources, srcId, { srcId = it.id })
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = dstIp, onValueChange = { dstIp = it }, label = { Text("Destination IP / Hostname") }, singleLine = true, modifier = Modifier.weight(1.5f))
            OutlinedTextField(value = countText, onValueChange = { countText = it }, label = { Text("Count") }, singleLine = true, modifier = Modifier.weight(0.6f))
            OutlinedTextField(value = sizeText, onValueChange = { sizeText = it }, label = { Text("Bytes") }, singleLine = true, modifier = Modifier.weight(0.6f))
        }
        Button(
            onClick = {
                val id = srcId ?: return@Button
                viewModel.runToolkitPing(id, dstIp, countText.toIntOrNull() ?: 4, sizeText.toIntOrNull() ?: 64).fold(
                    onSuccess = { report = it; errMsg = null },
                    onFailure = { errMsg = it.message; report = null }
                )
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Send Real Simulated ICMP Echo Probes", fontSize = 12.sp) }

        errMsg?.let { Text("Error: $it", color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
        report?.let { r ->
            val full = r.summary + "\n" + r.lines.joinToString("\n")
            ToolResultCard(
                title = "${r.sourceLabel} Ping ${r.sourceDevice} → ${r.destination}",
                accent = if (r.received > 0) Color(0xFF22C55E) else Color(0xFFEF4444),
                copyPayload = full,
                onCopy = onCopy
            ) {
                KeyValueLine("Sent / Received / Loss", "${r.sent} / ${r.received} / ${"%.0f".format(r.lossPercent)}%")
                if (r.minRttMs != null) {
                    KeyValueLine("RTT Min / Avg / Max", "${r.minRttMs} / ${"%.1f".format(r.avgRttMs)} / ${r.maxRttMs} ms")
                }
                HorizontalDivider()
                r.lines.forEach { Text(it, fontFamily = FontFamily.Monospace, fontSize = 10.sp) }
            }
        }
    }
}

@Composable
private fun SimulatedTracerouteToolPanel(state: WorkspaceUiState, viewModel: TopologyViewModel, onCopy: (String, String) -> Unit) {
    val sources = remember(state.devices) { state.devices.filter { it.deviceType == DeviceType.PC || it.deviceType == DeviceType.SERVER || it.deviceType == DeviceType.ROUTER } }
    var srcId by remember(sources) { mutableStateOf(sources.firstOrNull()?.id) }
    var dstIp by remember { mutableStateOf(sources.lastOrNull()?.primaryIpLabel?.substringBefore("/") ?: "198.51.100.10") }
    var report by remember { mutableStateOf<SimulatedTracerouteReport?>(null) }
    var errMsg by remember { mutableStateOf<String?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Source Device:", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        DevicePickerRow(sources, srcId, { srcId = it.id })
        OutlinedTextField(value = dstIp, onValueChange = { dstIp = it }, label = { Text("Destination IPv4") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Button(
            onClick = {
                val id = srcId ?: return@Button
                viewModel.runToolkitTraceroute(id, dstIp).fold(
                    onSuccess = { report = it; errMsg = null },
                    onFailure = { errMsg = it.message; report = null }
                )
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Run Incrementing-TTL Traceroute", fontSize = 12.sp) }

        errMsg?.let { Text("Error: $it", color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
        report?.let { r ->
            val text = r.summary + "\n" + r.hops.joinToString("\n") { "${it.ttl}  ${it.responderIp ?: "*"}  ${it.rttMs?.let { t -> "${t}ms" } ?: "*"}  ${it.status}" }
            ToolResultCard(
                title = "${r.sourceLabel} Traceroute → ${r.destination}",
                accent = if (r.reachedDestination) Color(0xFF22C55E) else Color(0xFFF59E0B),
                copyPayload = text,
                onCopy = onCopy
            ) {
                Text(r.summary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                r.hops.forEach { h ->
                    Text(
                        text = "${h.ttl.toString().padStart(2)}  ${(h.responderIp ?: "* * *").padEnd(16)} ${h.rttMs?.let { "${it}ms" } ?: "-"}  ${h.status}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun SimulatedDnsToolPanel(state: WorkspaceUiState, viewModel: TopologyViewModel, onCopy: (String, String) -> Unit) {
    val pcs = remember(state.devices) { state.devices.filter { it.deviceType == DeviceType.PC || it.deviceType == DeviceType.SERVER } }
    var srcId by remember(pcs) { mutableStateOf(pcs.firstOrNull()?.id) }
    var host by remember { mutableStateOf("portal.hotel.local") }
    var recType by remember { mutableStateOf("A") }
    var report by remember { mutableStateOf<SimulatedDnsReport?>(null) }
    var errMsg by remember { mutableStateOf<String?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Client PC / Server:", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        DevicePickerRow(pcs, srcId, { srcId = it.id })
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(listOf("A", "AAAA", "CNAME", "MX", "NS", "TXT", "PTR", "SOA")) { t ->
                FilterChip(selected = recType == t, onClick = { recType = t }, label = { Text(t, fontSize = 10.sp) })
            }
        }
        OutlinedTextField(value = host, onValueChange = { host = it }, label = { Text("Domain / Hostname") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Button(
            onClick = {
                val id = srcId ?: return@Button
                viewModel.runToolkitDnsLookup(id, host, recType).fold(
                    onSuccess = { report = it; errMsg = null },
                    onFailure = { errMsg = it.message; report = null }
                )
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Query Simulated DNS Server (UDP/53)", fontSize = 12.sp) }

        errMsg?.let { Text("Error: $it", color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
        report?.let { r ->
            ToolResultCard(
                title = "${r.sourceLabel} DNS ${r.recordType} (${r.status})",
                accent = if (r.status == "NOERROR") Color(0xFF22C55E) else Color(0xFFF59E0B),
                copyPayload = (r.answers + r.note).joinToString("\n"),
                onCopy = onCopy
            ) {
                r.answers.forEach { Text(it, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 11.sp) }
                Text(r.note, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ArpAndMacLocatorPanel(viewModel: TopologyViewModel, onCopy: (String, String) -> Unit) {
    var query by remember { mutableStateOf("") }
    var arpRows by remember { mutableStateOf<List<ArpLookupRow>>(viewModel.lookupLiveArp("")) }
    var macRows by remember { mutableStateOf<List<MacLocationRow>>(viewModel.locateLiveMac("")) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = {
                query = it
                arpRows = viewModel.lookupLiveArp(it)
                macRows = viewModel.locateLiveMac(it)
            },
            label = { Text("Filter by IP, MAC (e.g. 000c.29), or Device Hostname") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedButton(onClick = {
            arpRows = viewModel.lookupLiveArp(query)
            macRows = viewModel.locateLiveMac(query)
        }, modifier = Modifier.fillMaxWidth()) { Text("Refresh Live ARP & Switch CAM Tables", fontSize = 11.sp) }

        val macText = macRows.joinToString("\n") { "${it.switchHostname} | VLAN ${it.vlanId} | ${it.macAddress} | ${it.portName} (${it.entryType})" }
        ToolResultCard(title = "Switch MAC Address Locator (${macRows.size} live CAM entries)", copyPayload = macText, onCopy = onCopy) {
            if (macRows.isEmpty()) {
                Text("No matching CAM entries yet (send a ping across switches to populate dynamic MAC tables).", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                macRows.take(25).forEach { m ->
                    Text("${m.switchHostname} • VLAN ${m.vlanId} • ${m.macAddress} → ${m.portName} [${m.entryType}]", fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                }
            }
        }

        val arpText = arpRows.joinToString("\n") { "${it.hostname} | ${it.ipAddress} -> ${it.macAddress} (${it.interfaceName}, ${it.state})" }
        ToolResultCard(title = "Live ARP Table Lookup (${arpRows.size} entries)", accent = Color(0xFF38BDF8), copyPayload = arpText, onCopy = onCopy) {
            if (arpRows.isEmpty()) {
                Text("No matching ARP entries yet.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                arpRows.take(25).forEach { a ->
                    Text("${a.hostname} • ${a.ipAddress} → ${a.macAddress} (${a.interfaceName}, ${a.state}, ${a.ageMs / 1000}s)", fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                }
            }
        }
    }
}

@Composable
private fun SimulatedPortCheckerPanel(state: WorkspaceUiState, viewModel: TopologyViewModel, onCopy: (String, String) -> Unit) {
    val ipDevs = remember(state.devices) { state.devices.filter { it.deviceType != DeviceType.SWITCH_L2 } }
    var srcId by remember(ipDevs) { mutableStateOf(ipDevs.firstOrNull()?.id) }
    var dstId by remember(ipDevs) { mutableStateOf(ipDevs.lastOrNull()?.id) }
    var proto by remember { mutableStateOf("TCP") }
    var portText by remember { mutableStateOf("22") }
    var report by remember { mutableStateOf<PortCheckReport?>(null) }
    var err by remember { mutableStateOf<String?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Source Device:", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        DevicePickerRow(ipDevs, srcId, { srcId = it.id })
        Text("Target Device:", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        DevicePickerRow(ipDevs, dstId, { dstId = it.id })
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            FilterChip(selected = proto == "TCP", onClick = { proto = "TCP" }, label = { Text("TCP", fontSize = 11.sp) })
            FilterChip(selected = proto == "UDP", onClick = { proto = "UDP" }, label = { Text("UDP", fontSize = 11.sp) })
            OutlinedTextField(value = portText, onValueChange = { portText = it }, label = { Text("Port (1–65535)") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("TCP" to 22, "TCP" to 23, "UDP" to 53, "UDP" to 67, "TCP" to 49, "TCP" to 179, "TCP" to 443).forEach { (p, num) ->
                item { FilterChip(selected = proto == p && portText == num.toString(), onClick = { proto = p; portText = num.toString() }, label = { Text("$p/$num", fontSize = 10.sp) }) }
            }
        }
        Button(
            onClick = {
                val s = srcId ?: return@Button
                val d = dstId ?: return@Button
                viewModel.runToolkitPortCheck(s, d, proto, portText.toIntOrNull() ?: 22).fold(
                    onSuccess = { report = it; err = null },
                    onFailure = { err = it.message; report = null }
                )
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Verify Simulated Port Reachability", fontSize = 12.sp) }

        err?.let { Text("Error: $it", color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
        report?.let { r ->
            val col = when {
                r.state == "OPEN" -> Color(0xFF22C55E)
                r.state == "FILTERED" -> Color(0xFFEF4444)
                else -> Color(0xFFF59E0B)
            }
            ToolResultCard(title = "${r.protocol}/${r.port} (${r.serviceName}) → ${r.state}", accent = col, copyPayload = "${r.state}: ${r.explanation}", onCopy = onCopy) {
                Text(r.sourceLabel, fontFamily = FontFamily.Monospace, fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                KeyValueLine("Flow", "${r.sourceDevice} → ${r.targetDevice}")
                Text(r.explanation, fontSize = 11.sp)
            }
        }
    }
}

// =============================================================================
// 2. MTU, BANDWIDTH, LATENCY/JITTER, TCP SEQ/BDP, QoS & PROTOCOL REFERENCE
// =============================================================================

@Composable
private fun MtuCalculatorPanel(onCopy: (String, String) -> Unit) {
    var mtuText by remember { mutableStateOf("1500") }
    var payloadText by remember { mutableStateOf("1460") }
    var isIpv6 by remember { mutableStateOf(false) }
    var isTcp by remember { mutableStateOf(true) }
    var tunnel by remember { mutableStateOf("NONE") }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = mtuText, onValueChange = { mtuText = it }, label = { Text("Link MTU (B)") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = payloadText, onValueChange = { payloadText = it }, label = { Text("App Payload (B)") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = !isIpv6, onClick = { isIpv6 = false }, label = { Text("IPv4 (20B)", fontSize = 10.sp) })
            FilterChip(selected = isIpv6, onClick = { isIpv6 = true }, label = { Text("IPv6 (40B)", fontSize = 10.sp) })
            FilterChip(selected = isTcp, onClick = { isTcp = true }, label = { Text("TCP (20B)", fontSize = 10.sp) })
            FilterChip(selected = !isTcp, onClick = { isTcp = false }, label = { Text("UDP (8B)", fontSize = 10.sp) })
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(listOf("NONE", "GRE", "IPSEC_TUNNEL", "GRE_OVER_IPSEC")) { t ->
                FilterChip(selected = tunnel == t, onClick = { tunnel = t }, label = { Text(t.replace("_", " "), fontSize = 10.sp) })
            }
        }
        val res = remember(mtuText, payloadText, isIpv6, isTcp, tunnel) {
            DiagnosticsAndProtocolToolkit.calculateMtu(mtuText.toIntOrNull() ?: 1500, isIpv6, isTcp, 0, tunnel, payloadText.toIntOrNull() ?: 1460)
        }
        res.fold(
            onSuccess = { r ->
                ToolResultCard(
                    title = "Path MTU & Overhead Breakdown",
                    accent = if (r.willFragment) Color(0xFFF59E0B) else Color(0xFF22C55E),
                    copyPayload = "MTU=${r.linkMtuBytes} MaxPayload=${r.maxPayloadBytes} TCP-MSS=${r.tcpMssBytes} Frags=${r.fragmentCount}\n${r.explanation}",
                    onCopy = onCopy
                ) {
                    KeyValueLine("L2 / L3 / L4 / Tunnel", "${r.l2HeaderBytes}B / ${r.l3HeaderBytes}B / ${r.l4HeaderBytes}B / ${r.tunnelOverheadBytes}B")
                    KeyValueLine("Max Unfragmented Payload", "${r.maxPayloadBytes} bytes")
                    KeyValueLine("Recommended TCP MSS", "${r.tcpMssBytes} bytes")
                    KeyValueLine("Fragmentation", if (r.willFragment) "YES (${r.fragmentCount} frags: ${r.fragmentPayloadSizes.joinToString("+")}B)" else "NO (Fits Cleanly)")
                    Text(r.explanation, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            onFailure = { Text("Error: ${it.message}", color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
        )
    }
}

@Composable
private fun BandwidthCalculatorPanel(onCopy: (String, String) -> Unit) {
    var speedMbps by remember { mutableStateOf("1000") }
    var fileMb by remember { mutableStateOf("4096") }
    var currentMbps by remember { mutableStateOf("350") }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = speedMbps, onValueChange = { speedMbps = it }, label = { Text("Link (Mbps)") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = fileMb, onValueChange = { fileMb = it }, label = { Text("File (MB)") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = currentMbps, onValueChange = { currentMbps = it }, label = { Text("Load (Mbps)") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        val res = remember(speedMbps, fileMb, currentMbps) {
            DiagnosticsAndProtocolToolkit.calculateBandwidth(speedMbps.toDoubleOrNull() ?: 100.0, fileMb.toDoubleOrNull() ?: 100.0, currentMbps.toDoubleOrNull())
        }
        res.fold(
            onSuccess = { r ->
                ToolResultCard(title = "Bandwidth & Transfer Rate [CALCULATED]", copyPayload = r.explanation, onCopy = onCopy) {
                    KeyValueLine("Bit Rate", "${"%.2f".format(r.bandwidthMbps)} Mbps (${"%.3f".format(r.bandwidthGbps)} Gbps)")
                    KeyValueLine("Byte Rate (÷ 8)", "${"%.2f".format(r.throughputMBps)} MB/s (${"%.4f".format(r.throughputGBps)} GB/s)")
                    KeyValueLine("Est. Transfer Time", r.transferTimeFormatted)
                    r.linkUtilizationPercent?.let { KeyValueLine("Link Utilization", "${"%.1f".format(it)}%") }
                    Text(r.explanation, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            onFailure = { Text("Error: ${it.message}", color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
        )
    }
}

@Composable
private fun LatencyJitterPanel(onCopy: (String, String) -> Unit) {
    var samplesText by remember { mutableStateOf("12.4, 14.1, 13.8, 19.5, 12.9, 15.2, 13.1, 14.0") }
    var lostText by remember { mutableStateOf("0") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(value = samplesText, onValueChange = { samplesText = it }, label = { Text("RTT Samples in ms (comma-separated)") }, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(value = lostText, onValueChange = { lostText = it }, label = { Text("Lost Packets Count") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        val samples = remember(samplesText) { samplesText.split(",", " ", "\n").mapNotNull { it.trim().toDoubleOrNull() } }
        val res = remember(samples, lostText) { DiagnosticsAndProtocolToolkit.analyzeLatencyAndLoss(samples, lostText.toIntOrNull() ?: 0) }
        res.fold(
            onSuccess = { r ->
                ToolResultCard(title = "Latency, Jitter & VoIP Readiness", copyPayload = "${r.voipReadiness}\n${r.explanation}", onCopy = onCopy) {
                    KeyValueLine("Min / Avg / Max", "${"%.2f".format(r.minMs)} / ${"%.2f".format(r.avgMs)} / ${"%.2f".format(r.maxMs)} ms")
                    KeyValueLine("Mean Jitter / p95", "${"%.2f".format(r.meanJitterMs)} ms / ${"%.2f".format(r.p95Ms)} ms")
                    KeyValueLine("Packet Loss", "${"%.2f".format(r.packetLossPercent)}% (${r.sampleCount} total)")
                    Text(r.voipReadiness, fontWeight = FontWeight.Bold, fontSize = 11.sp, color = MaterialTheme.colorScheme.primary)
                }
            },
            onFailure = { Text("Error: ${it.message}", color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
        )
    }
}

@Composable
private fun TcpSequenceAndBdpPanel(onCopy: (String, String) -> Unit) {
    var bwText by remember { mutableStateOf("100") }
    var rttText by remember { mutableStateOf("60") }
    var winText by remember { mutableStateOf("65535") }
    var simRetx by remember { mutableStateOf(true) }
    var useRst by remember { mutableStateOf(false) }

    val bdp = remember(bwText, rttText, winText) {
        DiagnosticsAndProtocolToolkit.calculateTcpBdp(bwText.toDoubleOrNull() ?: 100.0, rttText.toDoubleOrNull() ?: 50.0, winText.toLongOrNull() ?: 65535L)
    }
    val steps = remember(simRetx, useRst) { DiagnosticsAndProtocolToolkit.buildTcpSequenceFlow(simulateRetransmission = simRetx, terminateWithRst = useRst) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("TCP Window & Bandwidth-Delay Product (BDP)", fontWeight = FontWeight.Bold, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = bwText, onValueChange = { bwText = it }, label = { Text("BW (Mbps)") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = rttText, onValueChange = { rttText = it }, label = { Text("RTT (ms)") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = winText, onValueChange = { winText = it }, label = { Text("Win (B)") }, singleLine = true, modifier = Modifier.weight(1.2f))
        }
        bdp.fold(
            onSuccess = { r ->
                ToolResultCard(title = "BDP & Single-Flow Throughput", copyPayload = r.bottleneckNote, onCopy = onCopy) {
                    KeyValueLine("BDP (In-Flight Bytes)", "${r.bdpBytes} bytes")
                    KeyValueLine("Max Single-Flow Rate", "${"%.2f".format(r.maxSingleFlowThroughputMbps)} Mbps")
                    KeyValueLine("RFC 7323 Scale Shift", "Shift >= ${r.recommendedWindowScaleShift}")
                    Text(r.bottleneckNote, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            onFailure = { Text("Error: ${it.message}", color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
        )

        HorizontalDivider()
        Text("TCP Sequence & Acknowledgment Flow Visualizer", fontWeight = FontWeight.Bold, fontSize = 12.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = simRetx, onCheckedChange = { simRetx = it })
            Text("Retransmission", fontSize = 11.sp)
            Checkbox(checked = useRst, onCheckedChange = { useRst = it })
            Text("Abort with RST", fontSize = 11.sp)
        }
        ToolResultCard(title = "TCP Handshake, Data & Teardown (${steps.size} segments)") {
            steps.forEach { s ->
                Text("${s.stepNumber}. ${s.direction} [${s.flags}] Seq=${s.seq} Ack=${s.ack} Len=${s.payloadBytes}B → ${s.stateAfter}", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, fontSize = 10.sp)
                Text("   ${s.note}", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun QosCalculatorPanel(onCopy: (String, String) -> Unit) {
    var linkMbps by remember { mutableStateOf("100") }
    var cirMbps by remember { mutableStateOf("50") }
    var tcMs by remember { mutableStateOf("10") }
    var llqMbps by remember { mutableStateOf("20") }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = linkMbps, onValueChange = { linkMbps = it }, label = { Text("Link Mbps") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = cirMbps, onValueChange = { cirMbps = it }, label = { Text("CIR Mbps") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = tcMs, onValueChange = { tcMs = it }, label = { Text("Tc (ms)") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = llqMbps, onValueChange = { llqMbps = it }, label = { Text("LLQ Voice Mbps") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        val res = remember(linkMbps, cirMbps, tcMs, llqMbps) {
            DiagnosticsAndProtocolToolkit.calculateQosShapingAndLlq(linkMbps.toDoubleOrNull() ?: 100.0, cirMbps.toDoubleOrNull() ?: 50.0, tcMs.toDoubleOrNull() ?: 10.0, llqMbps.toDoubleOrNull() ?: 0.0)
        }
        res.fold(
            onSuccess = { r ->
                ToolResultCard(title = "MQC Shaping / Policing / LLQ", accent = if (r.warning != null) Color(0xFFF59E0B) else Color(0xFF22C55E), copyPayload = r.explanation, onCopy = onCopy) {
                    KeyValueLine("CIR / Bc / Be", "${r.cirBps} bps / ${r.bcBits} b / ${r.beBits} b")
                    KeyValueLine("LLQ Share of Link", "${"%.1f".format(r.llqPercentOfLink)}% (target <= 33%)")
                    r.warning?.let { Text("⚠ $it", color = Color(0xFFF59E0B), fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
                    Text(r.explanation, fontFamily = FontFamily.Monospace, fontSize = 10.sp)
                }
            },
            onFailure = { Text("Error: ${it.message}", color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
        )
        ToolResultCard(title = "DSCP / IP Precedence / 802.1p CoS Reference") {
            DiagnosticsAndProtocolToolkit.DSCP_REFERENCE.forEach { d ->
                Text("${d.dscpName.padEnd(8)} Dec=${d.dscpDecimal.toString().padStart(2)} Bin=${d.dscpBinary6} Prec=${d.ipPrecedence} CoS=${d.cos8021p} — ${d.phbUsage}", fontFamily = FontFamily.Monospace, fontSize = 9.sp)
            }
        }
    }
}

@Composable
private fun ProtocolReferencePanel(onCopy: (String, String) -> Unit) {
    var filter by remember { mutableStateOf("") }
    val items = remember(filter) {
        val q = filter.trim().lowercase()
        DiagnosticsAndProtocolToolkit.PROTOCOL_REFERENCE.filter {
            q.isEmpty() || it.category.lowercase().contains(q) || it.code.lowercase().contains(q) || it.name.lowercase().contains(q) || it.details.lowercase().contains(q)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(value = filter, onValueChange = { filter = it }, label = { Text("Search Ports, IP Protocols, EtherTypes, ICMP, Multicast, OSI...") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        ToolResultCard(title = "Protocol Quick Reference (${items.size} entries)", copyPayload = items.joinToString("\n") { "[${it.category}] ${it.code} ${it.name}: ${it.details}" }, onCopy = onCopy) {
            items.forEach { p ->
                Text("[${p.category}] ${p.code} • ${p.name}", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                Text("  ${p.details}", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

// =============================================================================
// 3. WIRELESS RF, FIBER OPTICS, CABLING & IEEE PoE
// =============================================================================

@Composable
private fun WifiChannelReferencePanel(onCopy: (String, String) -> Unit) {
    var band by remember { mutableStateOf("ALL") }
    val list = remember(band) {
        WirelessFiberCapacityToolkit.WIFI_CHANNEL_REFERENCE.filter { band == "ALL" || it.band.startsWith(band) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(listOf("ALL", "2.4 GHz", "5 GHz", "6 GHz")) { b ->
                FilterChip(selected = band == b, onClick = { band = b }, label = { Text(b, fontSize = 11.sp) })
            }
        }
        ToolResultCard(title = "Wi-Fi Channels & Regulatory Domain Notes", copyPayload = list.joinToString("\n") { "${it.band} Ch ${it.channel} (${it.centerFreqMhz} MHz) — ${it.regulatoryNote}" }, onCopy = onCopy) {
            list.forEach { ch ->
                Text("${ch.band} Ch ${ch.channel} • ${ch.centerFreqMhz} MHz • ${ch.widthsSupported}", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 10.sp)
                Text("  ${ch.nonOverlappingNote} | ${ch.regulatoryNote}", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun RfFrequencyPowerUnitsPanel(onCopy: (String, String) -> Unit) {
    var freqVal by remember { mutableStateOf("5180") }
    var freqUnit by remember { mutableStateOf("MHz") }
    var pwrVal by remember { mutableStateOf("20") }
    var pwrUnit by remember { mutableStateOf("dBm") }
    var gainVal by remember { mutableStateOf("6") }
    var gainUnit by remember { mutableStateOf("dBi") }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Frequency ↔ Wavelength Converter", fontWeight = FontWeight.Bold, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(value = freqVal, onValueChange = { freqVal = it }, label = { Text("Value") }, singleLine = true, modifier = Modifier.weight(1f))
            listOf("MHz", "GHz", "M").forEach { u -> FilterChip(selected = freqUnit == u, onClick = { freqUnit = u }, label = { Text(u, fontSize = 10.sp) }) }
        }
        WirelessFiberCapacityToolkit.convertFrequencyAndWavelength(freqVal.toDoubleOrNull() ?: 2412.0, freqUnit).onSuccess { r ->
            ToolResultCard(title = "Frequency & Wavelength", copyPayload = "${r.frequencyMhz} MHz = ${r.wavelengthCentimeters} cm", onCopy = onCopy) {
                KeyValueLine("Frequency", "${"%.2f".format(r.frequencyMhz)} MHz (${"%.4f".format(r.frequencyGhz)} GHz)")
                KeyValueLine("Wavelength (λ)", "${"%.4f".format(r.wavelengthMeters)} m (${"%.2f".format(r.wavelengthCentimeters)} cm)")
                Text(r.explanation, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        HorizontalDivider()
        Text("Absolute RF / Optical Power (dBm ↔ dBW ↔ mW ↔ W)", fontWeight = FontWeight.Bold, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(value = pwrVal, onValueChange = { pwrVal = it }, label = { Text("Power") }, singleLine = true, modifier = Modifier.weight(1f))
            listOf("dBm", "dBW", "mW", "W").forEach { u -> FilterChip(selected = pwrUnit == u, onClick = { pwrUnit = u }, label = { Text(u, fontSize = 10.sp) }) }
        }
        WirelessFiberCapacityToolkit.convertPower(pwrVal.toDoubleOrNull() ?: 20.0, pwrUnit).onSuccess { r ->
            ToolResultCard(title = "Absolute Power Conversion", copyPayload = "${"%.2f".format(r.dbm)} dBm = ${"%.4f".format(r.milliwatts)} mW", onCopy = onCopy) {
                KeyValueLine("dBm / dBW", "${"%.2f".format(r.dbm)} dBm / ${"%.2f".format(r.dbw)} dBW")
                KeyValueLine("mW / Watts", "${"%.4f".format(r.milliwatts)} mW / ${"%.6f".format(r.watts)} W")
                Text(r.explanation, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }

        HorizontalDivider()
        Text("Relative Antenna Gain (dBi ↔ dBd)", fontWeight = FontWeight.Bold, fontSize = 12.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(value = gainVal, onValueChange = { gainVal = it }, label = { Text("Gain") }, singleLine = true, modifier = Modifier.weight(1f))
            listOf("dBi", "dBd").forEach { u -> FilterChip(selected = gainUnit == u, onClick = { gainUnit = u }, label = { Text(u, fontSize = 10.sp) }) }
        }
        WirelessFiberCapacityToolkit.convertRfGainUnits(gainVal.toDoubleOrNull() ?: 6.0, gainUnit).onSuccess { r ->
            ToolResultCard(title = "Antenna Gain (Relative Units Only)", copyPayload = r.explanation, onCopy = onCopy) {
                KeyValueLine("dBi / dBd", "${"%.2f".format(r.dbi)} dBi / ${"%.2f".format(r.dbd)} dBd (×${"%.2f".format(r.linearGainRatio)})")
                Text(r.explanation, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun FsplAndWirelessLinkBudgetPanel(onCopy: (String, String) -> Unit) {
    var freqMhz by remember { mutableStateOf("5180") }
    var distKm by remember { mutableStateOf("1.5") }
    var txPwr by remember { mutableStateOf("20") }
    var txGain by remember { mutableStateOf("14") }
    var rxGain by remember { mutableStateOf("14") }
    var cableLoss by remember { mutableStateOf("2.0") }
    var rxSens by remember { mutableStateOf("-82") }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = freqMhz, onValueChange = { freqMhz = it }, label = { Text("Freq (MHz)") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = distKm, onValueChange = { distKm = it }, label = { Text("Dist (km)") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = txPwr, onValueChange = { txPwr = it }, label = { Text("Tx dBm") }, singleLine = true, modifier = Modifier.weight(0.9f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = txGain, onValueChange = { txGain = it }, label = { Text("Tx dBi") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = rxGain, onValueChange = { rxGain = it }, label = { Text("Rx dBi") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = cableLoss, onValueChange = { cableLoss = it }, label = { Text("Loss/End dB") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = rxSens, onValueChange = { rxSens = it }, label = { Text("Rx Sens") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        val res = remember(freqMhz, distKm, txPwr, txGain, rxGain, cableLoss, rxSens) {
            WirelessFiberCapacityToolkit.calculateWirelessLinkBudget(
                txPwr.toDoubleOrNull() ?: 20.0, txGain.toDoubleOrNull() ?: 14.0, cableLoss.toDoubleOrNull() ?: 2.0,
                freqMhz.toDoubleOrNull() ?: 5180.0, distKm.toDoubleOrNull() ?: 1.0,
                rxGain.toDoubleOrNull() ?: 14.0, cableLoss.toDoubleOrNull() ?: 2.0, rxSens.toDoubleOrNull() ?: -82.0
            )
        }
        res.fold(
            onSuccess = { r ->
                val c = when {
                    r.verdict.startsWith("PASS") -> Color(0xFF22C55E)
                    r.verdict.startsWith("MARGINAL") -> Color(0xFFF59E0B)
                    else -> Color(0xFFEF4444)
                }
                ToolResultCard(title = "Wireless Link Budget • ${r.verdict}", accent = c, copyPayload = r.explanation, onCopy = onCopy) {
                    KeyValueLine("EIRP", "${"%.2f".format(r.eirpDbm)} dBm")
                    KeyValueLine("Free-Space Path Loss", "${"%.2f".format(r.fsplDb)} dB")
                    KeyValueLine("Est. Received Signal (RSL)", "${"%.2f".format(r.estimatedRslDbm)} dBm")
                    KeyValueLine("Fade Margin", "${"%.2f".format(r.fadeMarginDb)} dB")
                    Text(r.explanation, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            onFailure = { Text("Error: ${it.message}", color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
        )
    }
}

@Composable
private fun FiberLinkBudgetPanel(onCopy: (String, String) -> Unit) {
    var preset by remember { mutableStateOf(FiberMediaPreset.SMF_OS2_1310) }
    var lenKm by remember { mutableStateOf("2.5") }
    var atten by remember { mutableStateOf("0.35") }
    var conns by remember { mutableStateOf("4") }
    var splices by remember { mutableStateOf("2") }
    var txDbm by remember { mutableStateOf("-5.0") }
    var rxSens by remember { mutableStateOf("-20.0") }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(FiberMediaPreset.entries) { p ->
                FilterChip(
                    selected = preset == p,
                    onClick = { preset = p; atten = p.typicalAttenuationDbPerKm.toString() },
                    label = { Text(p.label, fontSize = 10.sp) }
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = lenKm, onValueChange = { lenKm = it }, label = { Text("Length (km)") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = atten, onValueChange = { atten = it }, label = { Text("dB/km") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = conns, onValueChange = { conns = it }, label = { Text("Connectors") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = splices, onValueChange = { splices = it }, label = { Text("Splices") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = txDbm, onValueChange = { txDbm = it }, label = { Text("Tx dBm") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = rxSens, onValueChange = { rxSens = it }, label = { Text("Rx Sens dBm") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        val res = remember(lenKm, atten, conns, splices, txDbm, rxSens) {
            WirelessFiberCapacityToolkit.calculateFiberLinkBudget(
                lenKm.toDoubleOrNull() ?: 1.0, atten.toDoubleOrNull() ?: 0.35,
                conns.toIntOrNull() ?: 4, 0.5, splices.toIntOrNull() ?: 2, 0.1, 3.0,
                txDbm.toDoubleOrNull() ?: -5.0, rxSens.toDoubleOrNull() ?: -20.0
            )
        }
        res.fold(
            onSuccess = { r ->
                ToolResultCard(
                    title = if (r.passed) "Fiber Link PASS (+${"%.2f".format(r.powerMarginDb)} dB Margin)" else "Fiber Link FAIL (${"%.2f".format(r.powerMarginDb)} dB)",
                    accent = if (r.passed) Color(0xFF22C55E) else Color(0xFFEF4444),
                    copyPayload = r.explanation,
                    onCopy = onCopy
                ) {
                    KeyValueLine("Fiber / Conn / Splice / Safety", "${"%.2f".format(r.fiberLossDb)} + ${"%.2f".format(r.connectorLossDb)} + ${"%.2f".format(r.spliceLossDb)} + ${"%.1f".format(r.safetyMarginDb)} dB")
                    KeyValueLine("Total Optical Loss", "${"%.2f".format(r.totalLinkLossDb)} dB")
                    KeyValueLine("Estimated Rx Power", "${"%.2f".format(r.estimatedRxPowerDbm)} dBm")
                    Text(r.explanation, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            onFailure = { Text("Error: ${it.message}", color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
        )
    }
}

@Composable
private fun CableMaterialPanel(onCopy: (String, String) -> Unit) {
    var drops by remember { mutableStateOf("96") }
    var avgLen by remember { mutableStateOf("45") }
    var spare by remember { mutableStateOf("15") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = drops, onValueChange = { drops = it }, label = { Text("Drops") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = avgLen, onValueChange = { avgLen = it }, label = { Text("Avg Run (m)") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = spare, onValueChange = { spare = it }, label = { Text("Spare %") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        WirelessFiberCapacityToolkit.calculateCableMaterials(drops.toIntOrNull() ?: 48, avgLen.toDoubleOrNull() ?: 45.0, spare.toDoubleOrNull() ?: 15.0).fold(
            onSuccess = { r ->
                ToolResultCard(title = "Structured Cabling Material Estimate", copyPayload = r.explanation, onCopy = onCopy) {
                    KeyValueLine("Total Cable (with spare)", "${"%.1f".format(r.totalMetersWithSpare)} m (${"%.0f".format(r.totalFeetWithSpare)} ft)")
                    KeyValueLine("305 m (1,000 ft) Drums", "${r.drums305mNeeded} box(es) / drum(s)")
                    Text(r.explanation, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            onFailure = { Text("Error: ${it.message}", color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
        )
    }
}

@Composable
private fun PoeBudgetPanel(viewModel: TopologyViewModel, onCopy: (String, String) -> Unit) {
    var switchBudget by remember { mutableStateOf("740") }
    var afQty by remember { mutableStateOf("12") }
    var atQty by remember { mutableStateOf("10") }
    var bt3Qty by remember { mutableStateOf("2") }
    var bt4Qty by remember { mutableStateOf("0") }

    val loads = remember(afQty, atQty, bt3Qty, bt4Qty) {
        listOf(
            PoeDeviceLoad("IP Phones (802.3af)", IeeePoeStandard.AF_802_3AF, afQty.toIntOrNull() ?: 0),
            PoeDeviceLoad("Wi-Fi 6 APs / Cameras (802.3at)", IeeePoeStandard.AT_802_3AT, atQty.toIntOrNull() ?: 0),
            PoeDeviceLoad("Wi-Fi 6E/7 APs (802.3bt T3)", IeeePoeStandard.BT_TYPE3, bt3Qty.toIntOrNull() ?: 0),
            PoeDeviceLoad("High-Power PTZ (802.3bt T4)", IeeePoeStandard.BT_TYPE4, bt4Qty.toIntOrNull() ?: 0)
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            val live = viewModel.extractLivePoeLoads()
            afQty = (live.firstOrNull { it.standard == IeeePoeStandard.AF_802_3AF }?.quantity ?: 0).toString()
            atQty = (live.firstOrNull { it.standard == IeeePoeStandard.AT_802_3AT }?.quantity ?: 0).toString()
        }, modifier = Modifier.fillMaxWidth()) { Text("Import PoE Endpoints from Active Topology", fontSize = 11.sp) }

        OutlinedTextField(value = switchBudget, onValueChange = { switchBudget = it }, label = { Text("Switch PSE PoE Budget (Watts — e.g. 370 / 740 / 1440)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = afQty, onValueChange = { afQty = it }, label = { Text("802.3af (15.4W)") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = atQty, onValueChange = { atQty = it }, label = { Text("802.3at (30W)") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = bt3Qty, onValueChange = { bt3Qty = it }, label = { Text("bt T3 (60W)") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = bt4Qty, onValueChange = { bt4Qty = it }, label = { Text("bt T4 (90W)") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        WirelessFiberCapacityToolkit.calculatePoeBudget(switchBudget.toDoubleOrNull() ?: 370.0, loads).fold(
            onSuccess = { r ->
                ToolResultCard(
                    title = if (r.withinBudget) "PoE Budget OK (${"%.1f".format(r.utilizationPercent)}%)" else "PoE BUDGET EXCEEDED!",
                    accent = if (r.withinBudget) Color(0xFF22C55E) else Color(0xFFEF4444),
                    copyPayload = r.explanation + "\n" + r.breakdown.joinToString("\n"),
                    onCopy = onCopy
                ) {
                    KeyValueLine("Switch PSE Draw", "${"%.1f".format(r.totalPseDrawWatts)} W / ${"%.0f".format(r.switchBudgetWatts)} W")
                    KeyValueLine("Delivered at Endpoints (PD)", "${"%.1f".format(r.totalPdDeliveredWatts)} W")
                    KeyValueLine("Cable Loss (PSE - PD)", "${"%.1f".format(r.cableDissipationWatts)} W")
                    KeyValueLine("Remaining Switch Budget", "${"%.1f".format(r.remainingBudgetWatts)} W")
                    r.breakdown.forEach { Text("• $it", fontFamily = FontFamily.Monospace, fontSize = 10.sp) }
                }
            },
            onFailure = { Text("Error: ${it.message}", color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
        )
    }
}

// =============================================================================
// 4. CAPACITY, AVAILABILITY, LIVE RESILIENCE SPOF & RACK/POWER
// =============================================================================

@Composable
private fun SwitchAndUplinkCapacityPanel(onCopy: (String, String) -> Unit) {
    var reqPorts by remember { mutableStateOf("180") }
    var portsPerSw by remember { mutableStateOf("48") }
    var sparePct by remember { mutableStateOf("20") }
    var uplinksPerSw by remember { mutableStateOf("2") }
    var uplinkGbps by remember { mutableStateOf("10") }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = reqPorts, onValueChange = { reqPorts = it }, label = { Text("Req Ports") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = portsPerSw, onValueChange = { portsPerSw = it }, label = { Text("Ports/SW") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = sparePct, onValueChange = { sparePct = it }, label = { Text("Spare %") }, singleLine = true, modifier = Modifier.weight(0.9f))
        }
        val swCap = remember(reqPorts, portsPerSw, sparePct) {
            WirelessFiberCapacityToolkit.calculateSwitchPortCapacity(reqPorts.toIntOrNull() ?: 48, portsPerSw.toIntOrNull() ?: 48, sparePct.toDoubleOrNull() ?: 20.0)
        }
        swCap.onSuccess { r ->
            ToolResultCard(title = "Switch Quantity & Utilization", copyPayload = r.explanation, onCopy = onCopy) {
                KeyValueLine("Switches Required", "${r.switchesRequired} × ${r.usablePortsPerSwitch}-port")
                KeyValueLine("Total Deployed Ports", "${r.totalDeployedPorts} (${"%.1f".format(r.utilizationPercent)}% Day-1)")
                Text(r.explanation, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = uplinksPerSw, onValueChange = { uplinksPerSw = it }, label = { Text("Uplinks/SW") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = uplinkGbps, onValueChange = { uplinkGbps = it }, label = { Text("Uplink Gbps") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        val swCount = swCap.getOrNull()?.switchesRequired ?: 1
        WirelessFiberCapacityToolkit.calculateUplinkOversubscription(swCount, portsPerSw.toIntOrNull() ?: 48, 1000.0, uplinksPerSw.toIntOrNull() ?: 2, uplinkGbps.toDoubleOrNull() ?: 10.0).onSuccess { r ->
            ToolResultCard(title = "Uplink Oversubscription: ${r.ratioLabel}", accent = if (r.oversubscriptionRatio <= 20.0) Color(0xFF22C55E) else Color(0xFFEF4444), copyPayload = "${r.ratioLabel} — ${r.assessment}", onCopy = onCopy) {
                KeyValueLine("Access Aggregate", "${"%.1f".format(r.totalAccessAggregateGbps)} Gbps")
                KeyValueLine("Total Uplink Capacity", "${"%.1f".format(r.totalUplinkCapacityGbps)} Gbps")
                Text(r.assessment, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun AvailabilitySlaPanel(onCopy: (String, String) -> Unit) {
    var pctText by remember { mutableStateOf("99.99") }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("99.0", "99.9", "99.95", "99.99", "99.999", "99.9999").forEach { n ->
                item { FilterChip(selected = pctText == n, onClick = { pctText = n }, label = { Text("$n%", fontSize = 10.sp) }) }
            }
        }
        OutlinedTextField(value = pctText, onValueChange = { pctText = it }, label = { Text("Availability SLA (%)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        WirelessFiberCapacityToolkit.calculateAvailability(pctText.toDoubleOrNull() ?: 99.99).fold(
            onSuccess = { r ->
                ToolResultCard(title = "${r.availabilityPercent}% SLA Downtime Budget", copyPayload = "Year: ${r.downtimePerYear} | Month: ${r.downtimePerMonth} | Day: ${r.downtimePerDay}", onCopy = onCopy) {
                    KeyValueLine("Downtime / Year", r.downtimePerYear)
                    KeyValueLine("Downtime / Month", r.downtimePerMonth)
                    KeyValueLine("Downtime / Day", r.downtimePerDay)
                    Text(r.tierDescription, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            onFailure = { Text("Error: ${it.message}", color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
        )
    }
}

@Composable
private fun LiveResilienceSpofPanel(viewModel: TopologyViewModel, onCopy: (String, String) -> Unit, onExport: (String, String) -> Unit) {
    var report by remember { mutableStateOf<TopologyResilienceReport>(viewModel.analyzeLiveResilience()) }
    val md = buildString {
        appendLine("# Live Topology Resilience & SPOF Report")
        appendLine(report.summary)
        appendLine("\n## Single Points of Failure")
        report.singlePointsOfFailure.forEach { appendLine("- $it") }
        appendLine("\n## Single-Link Bridges")
        report.singleLinkBridges.forEach { appendLine("- $it") }
        appendLine("\n## Gateway Redundancy")
        report.gatewayRedundancyNotes.forEach { appendLine("- $it") }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { report = viewModel.analyzeLiveResilience() }, modifier = Modifier.fillMaxWidth()) {
            Text("Re-Scan Active Topology Graph for SPOFs", fontSize = 12.sp)
        }
        ToolResultCard(
            title = "Resilience Score: ${report.resilienceScorePercent}% (${report.deviceCount} dev, ${report.linkCount} up links)",
            accent = if (report.resilienceScorePercent >= 80) Color(0xFF22C55E) else Color(0xFFF59E0B),
            copyPayload = md,
            onCopy = onCopy,
            exportFileName = "topology_resilience_report.md",
            exportPayload = md,
            onExport = onExport
        ) {
            Text(report.summary, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
            if (report.singlePointsOfFailure.isNotEmpty()) {
                Text("Device SPOFs:", fontWeight = FontWeight.Bold, fontSize = 11.sp, color = Color(0xFFEF4444))
                report.singlePointsOfFailure.forEach { Text("• $it", fontSize = 10.sp) }
            }
            if (report.singleLinkBridges.isNotEmpty()) {
                Text("Single-Link Bridges:", fontWeight = FontWeight.Bold, fontSize = 11.sp, color = Color(0xFFF59E0B))
                report.singleLinkBridges.forEach { Text("• $it", fontSize = 10.sp) }
            }
            report.gatewayRedundancyNotes.forEach { Text("• $it", fontSize = 10.sp, color = Color(0xFF38BDF8)) }
        }
    }
}

@Composable
private fun RackAndPowerPanel(onCopy: (String, String) -> Unit) {
    var rackU by remember { mutableStateOf("42") }
    var circuitW by remember { mutableStateOf("3000") }
    var c9300Qty by remember { mutableStateOf("4") }
    var isrQty by remember { mutableStateOf("2") }
    var asaQty by remember { mutableStateOf("2") }
    var upsQty by remember { mutableStateOf("1") }

    val equip = remember(c9300Qty, isrQty, asaQty, upsQty) {
        listOf(
            Triple("Catalyst 9300 (1U, 450W)", (c9300Qty.toIntOrNull() ?: 0) * 1, (c9300Qty.toIntOrNull() ?: 0) * 450.0),
            Triple("Cisco ISR 4321 (1U, 125W)", (isrQty.toIntOrNull() ?: 0) * 1, (isrQty.toIntOrNull() ?: 0) * 125.0),
            Triple("Cisco ASA 5506-X (1U, 60W)", (asaQty.toIntOrNull() ?: 0) * 1, (asaQty.toIntOrNull() ?: 0) * 60.0),
            Triple("Rack UPS + Patch Panels (4U, 80W)", (upsQty.toIntOrNull() ?: 0) * 4, (upsQty.toIntOrNull() ?: 0) * 80.0)
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = rackU, onValueChange = { rackU = it }, label = { Text("Rack U") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = circuitW, onValueChange = { circuitW = it }, label = { Text("Circuit Limit (W)") }, singleLine = true, modifier = Modifier.weight(1.3f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(value = c9300Qty, onValueChange = { c9300Qty = it }, label = { Text("C9300 Qty") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = isrQty, onValueChange = { isrQty = it }, label = { Text("ISR Qty") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = asaQty, onValueChange = { asaQty = it }, label = { Text("ASA Qty") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(value = upsQty, onValueChange = { upsQty = it }, label = { Text("UPS/PP") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        WirelessFiberCapacityToolkit.calculateRackAndPower(rackU.toIntOrNull() ?: 42, equip, circuitW.toDoubleOrNull() ?: 3000.0).fold(
            onSuccess = { r ->
                ToolResultCard(
                    title = "Rack & Power Budget (${r.usedU}/${r.rackCapacityU}U • ${"%.1f".format(r.powerUtilizationPercent)}%)",
                    accent = if (r.powerUtilizationPercent <= 80.0 && r.freeU >= 0) Color(0xFF22C55E) else Color(0xFFEF4444),
                    copyPayload = "Used ${r.usedU}/${r.rackCapacityU}U | ${"%.0f".format(r.totalWatts)}W | ${"%.0f".format(r.btuPerHour)} BTU/hr | ${r.assumptions}",
                    onCopy = onCopy
                ) {
                    KeyValueLine("Rack Space", "${r.usedU}U used / ${r.freeU}U free")
                    KeyValueLine("Estimated Load", "${"%.0f".format(r.totalWatts)} W (${"%.0f".format(r.estimatedVa)} VA)")
                    KeyValueLine("Thermal Cooling Load", "${"%.0f".format(r.btuPerHour)} BTU/hr")
                    KeyValueLine("Current Draw", "${"%.1f".format(r.ampsAt230V)} A @230V / ${"%.1f".format(r.ampsAt120V)} A @120V")
                    Text(r.assumptions, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            onFailure = { Text("Error: ${it.message}", color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
        )
    }
}
