package com.mobiletracer.app.ui.tools

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobiletracer.app.viewmodel.DeviceNodeUi
import com.mobiletracer.app.viewmodel.TopologyViewModel
import com.mobiletracer.app.viewmodel.WorkspaceUiState

enum class ToolCategory(val label: String, val accentHex: Long) {
    IP_SUBNET("IP & Subnet", 0xFF0284C7L),
    VLAN_CISCO("VLAN & Cisco", 0xFF0F766EL),
    DIAGNOSTICS("Diagnostics", 0xFFD97706L),
    PROTOCOLS_QOS("Protocols & QoS", 0xFF7C3AEDL),
    WIRELESS_RF("Wireless RF", 0xFFDB2777L),
    FIBER_POE("Fiber & PoE", 0xFF059669L),
    CAPACITY_DESIGN("Capacity & Design", 0xFF4F46E5L)
}

enum class NetworkToolId(
    val title: String,
    val subtitle: String,
    val category: ToolCategory,
    val badge: String
) {
    // 1. IP Addressing & Subnetting
    IPV4_SUBNET("IPv4 Subnet Calculator", "CIDR, mask, wildcard, binary, /31 RFC 3021, /32, /0", ToolCategory.IP_SUBNET, "IPv4"),
    IPV6_SUBNET("IPv6 Subnet Calculator", "128-bit expansion, RFC 5952 compression, GUA/LLA/ULA", ToolCategory.IP_SUBNET, "IPv6"),
    VLSM_ALLOCATOR("VLSM Subnet Allocator", "Zero-overlap multi-network host allocation & packing", ToolCategory.IP_SUBNET, "VLSM"),
    CIDR_SUMMARY("CIDR Summarizer & Splitter", "Route aggregation, gap check, and equal subnet split", ToolCategory.IP_SUBNET, "CIDR"),
    IP_CONVERTER("IP Address Converter", "Decimal, binary, hex (0x), dotted, CIDR ↔ mask/wildcard", ToolCategory.IP_SUBNET, "CONV"),
    IP_VLAN_PLANNER("IP & VLAN Project Planner", "Import live topology, detect overlaps/dupes, export CSV", ToolCategory.IP_SUBNET, "PLAN"),

    // 2. VLAN & Cisco Engineering Utilities
    TRUNK_ANALYZER("802.1Q Trunk Analyzer", "Native VLAN, allowed list, VLAN DB & live trunk audit", ToolCategory.VLAN_CISCO, "TRUNK"),
    PORT_CONFIG_GEN("Cisco Port & Command Gen", "Model-aware Access/Trunk/Routed/LACP/Security CLI", ToolCategory.VLAN_CISCO, "CLI"),
    INTERFACE_RANGE("Interface Range Generator", "Collapse Gi1/0/x & Te1/1/x ranges + live port check", ToolCategory.VLAN_CISCO, "RANGE"),
    CONFIG_ANALYZER("Cisco Config Analyzer", "Audit pasted or live running-config for flaws & security", ToolCategory.VLAN_CISCO, "AUDIT"),
    CONFIG_DIFF("Cisco Configuration Diff", "Compare baseline vs candidate + disruptive change alerts", ToolCategory.VLAN_CISCO, "DIFF"),
    SHOW_ANALYZER("Cisco 'show' Output Analyzer", "Parse interfaces, OSPF, STP, trunk, route & VLAN outputs", ToolCategory.VLAN_CISCO, "SHOW"),
    DESC_PORT_MAP("Interface Desc & Port Map", "Standardize descriptions + patch-panel CSV port matrix", ToolCategory.VLAN_CISCO, "DOC"),

    // 3. Live Simulator Diagnostics & Performance
    SIM_PING("Simulated Ping Tool", "Real ICMP probes from any PC/Router/L3 SW (RTT & loss)", ToolCategory.DIAGNOSTICS, "SIM"),
    SIM_TRACEROUTE("Simulated Traceroute", "Incrementing-TTL hop-by-hop path trace across engine", ToolCategory.DIAGNOSTICS, "SIM"),
    SIM_DNS("Simulated DNS Lookup", "Live UDP/53 A-record query + record type reference", ToolCategory.DIAGNOSTICS, "DNS"),
    ARP_MAC_LOCATOR("Live ARP & MAC Switch Locator", "Search live ARP caches & trace MACs to switch ports", ToolCategory.DIAGNOSTICS, "CAM"),
    SIM_PORT_CHECK("Simulated TCP/UDP Port Check", "Open, Closed, Filtered & UDP inconclusive verification", ToolCategory.DIAGNOSTICS, "PORT"),
    MTU_PATH("MTU & Path MTU Calculator", "Ethernet/802.1Q/IPv4/IPv6/GRE/IPsec MSS & fragmentation", ToolCategory.DIAGNOSTICS, "MTU"),
    BANDWIDTH_CALC("Bandwidth & Throughput", "Strict bits vs bytes (Mbps/Gbps/MB/s) & transfer time", ToolCategory.DIAGNOSTICS, "BW"),
    LATENCY_JITTER("Latency, Jitter & Loss", "Min/avg/max, RFC 3550 jitter, p95 & VoIP MOS readiness", ToolCategory.DIAGNOSTICS, "RTT"),

    // 4. Protocols, TCP & QoS
    TCP_SEQ_BDP("TCP Seq/ACK & Window BDP", "Interactive handshake/reTx flow + Bandwidth-Delay Product", ToolCategory.PROTOCOLS_QOS, "TCP"),
    QOS_CALC("QoS & DSCP Calculator", "DSCP/CoS/Precedence table, CIR/Bc/Tc shaping & LLQ check", ToolCategory.PROTOCOLS_QOS, "QoS"),
    PROTOCOL_REF("Network Protocol Reference", "Ports, IP protos, EtherTypes, ICMP, Multicast, OSI/Cisco", ToolCategory.PROTOCOLS_QOS, "REF"),

    // 5. Wireless RF Engineering
    WIFI_CHANNELS("Wi-Fi Channel Reference", "2.4 / 5 / 6 GHz channels, DFS, widths & regulatory notes", ToolCategory.WIRELESS_RF, "WiFi"),
    RF_UNITS_POWER("RF Frequency, Power & Gain", "MHz/GHz↔λ, dBm/dBW/mW/W & dBi/dBd (relative vs absolute)", ToolCategory.WIRELESS_RF, "RF"),
    RF_LINK_BUDGET("FSPL & Wireless Link Budget", "ITU Free-Space Path Loss, EIRP, RSL & Fade Margin", ToolCategory.WIRELESS_RF, "LINK"),

    // 6. Fiber Optics, Cabling & PoE
    FIBER_BUDGET("Fiber Link Budget & Power", "OS2/OM3/OM4 attenuation, connectors, splices & Rx margin", ToolCategory.FIBER_POE, "FIBER"),
    CABLE_DRUMS("Cable Length & Drum Planner", "TIA-568 drop totals, spare %, and 305 m box/drum counts", ToolCategory.FIBER_POE, "CAT6"),
    POE_BUDGET("IEEE PoE Budget Calculator", "802.3af/at/bt Type 3-4 PSE vs PD + live AP import", ToolCategory.FIBER_POE, "PoE"),

    // 7. Capacity, Resilience & Rack/Power Design
    SWITCH_UPLINK("Switch Port & Uplink Planner", "Switch quantities, spare %, and oversubscription ratio", ToolCategory.CAPACITY_DESIGN, "CAP"),
    AVAILABILITY_SLA("Network Availability (Nines)", "Exact daily, monthly, and yearly downtime (99%–99.9999%)", ToolCategory.CAPACITY_DESIGN, "SLA"),
    LIVE_RESILIENCE("Live Topology SPOF Analyzer", "Graph cut-vertex & bridge audit on active simulator", ToolCategory.CAPACITY_DESIGN, "HA"),
    RACK_POWER("Rack Space & Power Planner", "42U usage, Watts, VA, BTU/hr cooling & 120V/230V Amps", ToolCategory.CAPACITY_DESIGN, "RACK")
}

/**
 * Dedicated **Network Tools Center** with category filtering, search, pinned favorites,
 * recently used strip, clipboard copy, report export, and live topology integration.
 */
@Composable
fun NetworkToolsCenterScreen(
    state: WorkspaceUiState,
    viewModel: TopologyViewModel,
    onExportTextReport: (suggestedFileName: String, content: String) -> Unit,
    modifier: Modifier = Modifier
) {
    val clipboard = LocalClipboardManager.current
    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf<ToolCategory?>(null) }
    var showFavoritesOnly by remember { mutableStateOf(false) }

    val activeTool = state.activeNetworkToolId

    if (activeTool != null) {
        Column(modifier = modifier.fillMaxSize()) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                tonalElevation = 4.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = { viewModel.openNetworkTool(null) }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Network Tools")
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(activeTool.title, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            text = "${activeTool.category.label} • ${activeTool.subtitle}",
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    val isFav = activeTool in state.favoriteTools
                    IconButton(onClick = { viewModel.toggleFavoriteTool(activeTool) }) {
                        Icon(
                            imageVector = if (isFav) Icons.Filled.Star else Icons.Outlined.StarBorder,
                            contentDescription = "Pin favorite tool",
                            tint = if (isFav) Color(0xFFF59E0B) else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            HorizontalDivider()

            val copyHelper: (String, String) -> Unit = { label, text ->
                clipboard.setText(AnnotatedString(text))
                viewModel.showBanner("Copied $label to clipboard")
            }

            when (activeTool.category) {
                ToolCategory.IP_SUBNET, ToolCategory.VLAN_CISCO -> {
                    IpVlanCiscoToolContent(
                        toolId = activeTool,
                        state = state,
                        viewModel = viewModel,
                        onCopy = copyHelper,
                        onExport = onExportTextReport,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                else -> {
                    DiagnosticsWirelessFiberCapacityContent(
                        toolId = activeTool,
                        state = state,
                        viewModel = viewModel,
                        onCopy = copyHelper,
                        onExport = onExportTextReport,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
        return
    }

    // Main Network Tools Center Catalog
    val filteredTools = remember(searchQuery, selectedCategory, showFavoritesOnly, state.favoriteTools) {
        val q = searchQuery.trim().lowercase()
        NetworkToolId.entries.filter { tool ->
            val favOk = !showFavoritesOnly || tool in state.favoriteTools
            val catOk = selectedCategory == null || tool.category == selectedCategory
            val qOk = q.isEmpty() ||
                tool.title.lowercase().contains(q) ||
                tool.subtitle.lowercase().contains(q) ||
                tool.category.label.lowercase().contains(q) ||
                tool.badge.lowercase().contains(q)
            favOk && catOk && qOk
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Search 34 Cisco & Network Engineering tools...", fontSize = 12.sp) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp)
        )

        LazyRow(
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item {
                FilterChip(
                    selected = !showFavoritesOnly && selectedCategory == null,
                    onClick = {
                        showFavoritesOnly = false
                        selectedCategory = null
                    },
                    label = { Text("All (${NetworkToolId.entries.size})", fontSize = 11.sp) }
                )
            }
            item {
                FilterChip(
                    selected = showFavoritesOnly,
                    onClick = { showFavoritesOnly = !showFavoritesOnly },
                    label = { Text("★ Pinned (${state.favoriteTools.size})", fontSize = 11.sp) }
                )
            }
            items(ToolCategory.entries) { cat ->
                FilterChip(
                    selected = selectedCategory == cat,
                    onClick = {
                        showFavoritesOnly = false
                        selectedCategory = if (selectedCategory == cat) null else cat
                    },
                    label = { Text(cat.label, fontSize = 11.sp) }
                )
            }
        }

        if (state.recentTools.isNotEmpty() && searchQuery.isBlank() && selectedCategory == null && !showFavoritesOnly) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.History, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(modifier = Modifier.width(4.dp))
                Text("Recently Used", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(state.recentTools) { recent ->
                    Surface(
                        onClick = { viewModel.openNetworkTool(recent) },
                        shape = RoundedCornerShape(8.dp),
                        color = Color(recent.category.accentHex).copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, Color(recent.category.accentHex).copy(alpha = 0.5f))
                    ) {
                        Text(
                            text = recent.title,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }

        HorizontalDivider(modifier = Modifier.padding(top = 4.dp))

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (filteredTools.isEmpty()) {
                item {
                    Text(
                        text = "No tools match your search/filter.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            } else {
                items(filteredTools, key = { it.name }) { tool ->
                    val accent = Color(tool.category.accentHex)
                    val isFav = tool in state.favoriteTools
                    Surface(
                        onClick = { viewModel.openNetworkTool(tool) },
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = accent
                            ) {
                                Text(
                                    text = tool.badge,
                                    color = Color.White,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 10.sp,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(tool.title, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    text = tool.subtitle,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            IconButton(onClick = { viewModel.toggleFavoriteTool(tool) }) {
                                Icon(
                                    imageVector = if (isFav) Icons.Filled.Star else Icons.Outlined.StarBorder,
                                    contentDescription = "Favorite",
                                    tint = if (isFav) Color(0xFFF59E0B) else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Shared compact result card with Copy & optional Export buttons used across all Toolkit panels. */
@Composable
internal fun ToolResultCard(
    title: String,
    accent: Color = MaterialTheme.colorScheme.primary,
    copyPayload: String? = null,
    onCopy: ((String, String) -> Unit)? = null,
    exportFileName: String? = null,
    exportPayload: String? = null,
    onExport: ((String, String) -> Unit)? = null,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontWeight = FontWeight.Bold, fontSize = 12.sp, color = accent, modifier = Modifier.weight(1f))
                if (copyPayload != null && onCopy != null) {
                    IconButton(onClick = { onCopy(title, copyPayload) }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.ContentCopy, contentDescription = "Copy result", modifier = Modifier.size(15.dp))
                    }
                }
                if (exportFileName != null && exportPayload != null && onExport != null) {
                    IconButton(onClick = { onExport(exportFileName, exportPayload) }, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Download, contentDescription = "Export report", modifier = Modifier.size(15.dp))
                    }
                }
            }
            content()
        }
    }
}

@Composable
internal fun KeyValueLine(label: String, value: String, valueColor: Color = MaterialTheme.colorScheme.onSurface) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.44f))
        Text(value, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, fontSize = 11.sp, color = valueColor, modifier = Modifier.weight(0.56f))
    }
}

@Composable
internal fun DevicePickerRow(
    devices: List<DeviceNodeUi>,
    selectedId: com.mobiletracer.engine.model.DeviceId?,
    onSelect: (DeviceNodeUi) -> Unit,
    emptyText: String = "No compatible devices in topology"
) {
    if (devices.isEmpty()) {
        Text(emptyText, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(devices, key = { it.id.value }) { dev ->
            FilterChip(
                selected = selectedId == dev.id,
                onClick = { onSelect(dev) },
                label = { Text("${dev.hostname}${dev.primaryIpLabel?.let { " ($it)" } ?: ""}", fontSize = 10.sp) }
            )
        }
    }
}
