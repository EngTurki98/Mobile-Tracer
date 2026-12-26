package com.mobiletracer.app.ui.capture

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobiletracer.app.ui.inspector.protocolBadgeColor
import com.mobiletracer.engine.model.NetworkEventCategory
import com.mobiletracer.engine.model.NetworkEventRecord
import com.mobiletracer.engine.sim.PacketTraceAction
import com.mobiletracer.engine.sim.PacketTraceRecord

/**
 * Wireshark-style Live Packet Capture & Chronological Network Event Timeline workspace.
 * Every row comes directly from real [com.mobiletracer.engine.sim.SimulationEngine] packet traces
 * and chronological system/protocol events — zero fabricated captures.
 */
@Composable
fun PacketCaptureScreen(
    traces: List<PacketTraceRecord>,
    events: List<NetworkEventRecord>,
    onInspectTrace: (PacketTraceRecord) -> Unit,
    onExportPcap: () -> Unit,
    onRefresh: () -> Unit,
    onClearCapture: () -> Unit,
    modifier: Modifier = Modifier
) {
    var activeTab by remember { mutableIntStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedProto by remember { mutableStateOf<String?>(null) }
    var dropsOnly by remember { mutableStateOf(false) }
    var selectedCategory by remember { mutableStateOf<NetworkEventCategory?>(null) }

    val availableProtos = remember(traces) {
        traces.map { it.protocolTag }.distinct().sorted()
    }
    val filteredTraces = remember(traces, searchQuery, selectedProto, dropsOnly) {
        val q = searchQuery.trim().lowercase()
        traces.asReversed().filter { t ->
            val protoOk = selectedProto == null || t.protocolTag.equals(selectedProto, ignoreCase = true)
            val dropOk = !dropsOnly || t.action == PacketTraceAction.DROPPED
            val searchOk = q.isEmpty() ||
                t.deviceId.value.lowercase().contains(q) ||
                t.protocolTag.lowercase().contains(q) ||
                t.summary.lowercase().contains(q) ||
                (t.interfaceName?.shortName?.lowercase()?.contains(q) == true) ||
                (t.frame.dot1qTag?.vlanId?.value?.toString() == q)
            protoOk && dropOk && searchOk
        }
    }
    val filteredEvents = remember(events, searchQuery, selectedCategory) {
        val q = searchQuery.trim().lowercase()
        events.asReversed().filter { ev ->
            val catOk = selectedCategory == null || ev.category == selectedCategory
            val qOk = q.isEmpty() ||
                ev.deviceId.value.lowercase().contains(q) ||
                ev.title.lowercase().contains(q) ||
                ev.detail.lowercase().contains(q)
            catOk && qOk
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Header Action Strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Packet Capture & Event Log", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(
                    text = "${traces.size} frames captured • ${traces.count { it.action == PacketTraceAction.DROPPED }} drops • ${events.size} events",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedButton(
                onClick = onExportPcap,
                enabled = traces.isNotEmpty(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(".pcap", fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            }
            IconButton(onClick = onRefresh, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Default.Refresh, contentDescription = "Refresh capture")
            }
            IconButton(onClick = onClearCapture, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Default.DeleteSweep, contentDescription = "Clear capture")
            }
        }

        TabRow(selectedTabIndex = activeTab) {
            Tab(selected = activeTab == 0, onClick = { activeTab = 0 }, text = { Text("Live Capture (${filteredTraces.size})", fontSize = 12.sp) })
            Tab(selected = activeTab == 1, onClick = { activeTab = 1 }, text = { Text("Event Timeline (${filteredEvents.size})", fontSize = 12.sp) })
        }

        // Filter Bar
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Filter by IP, device, interface, VLAN, protocol...", fontSize = 12.sp) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp)
        )

        if (activeTab == 0) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item {
                    FilterChip(
                        selected = dropsOnly,
                        onClick = { dropsOnly = !dropsOnly },
                        label = { Text("Drops Only", fontSize = 11.sp) }
                    )
                }
                item {
                    FilterChip(
                        selected = selectedProto == null,
                        onClick = { selectedProto = null },
                        label = { Text("All Protos", fontSize = 11.sp) }
                    )
                }
                items(availableProtos) { proto ->
                    FilterChip(
                        selected = selectedProto == proto,
                        onClick = { selectedProto = if (selectedProto == proto) null else proto },
                        label = { Text(proto, fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            HorizontalDivider()

            if (filteredTraces.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "No matching packets captured yet.\nRun a ping or Simple PDU to capture live frames.",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(8.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    items(filteredTraces, key = { it.traceId }) { rec ->
                        val isDrop = rec.action == PacketTraceAction.DROPPED
                        val badge = protocolBadgeColor(rec.protocolTag, isDrop)
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (isDrop) Color(0xFF450A0A).copy(alpha = 0.45f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            border = BorderStroke(1.dp, if (isDrop) Color(0xFFEF4444) else MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onInspectTrace(rec) }
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Surface(shape = RoundedCornerShape(4.dp), color = badge) {
                                        Text(
                                            text = rec.protocolTag,
                                            color = Color.White,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 10.sp,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "${rec.deviceId.value}:${rec.interfaceName?.shortName ?: "-"}",
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = rec.action.name,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp,
                                        color = if (isDrop) Color(0xFFFCA5A5) else MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = "${rec.timestampMs}ms • ${rec.frame.wireSizeBytes}B",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Spacer(modifier = Modifier.height(3.dp))
                                val vlanPrefix = rec.frame.dot1qTag?.let { "[VLAN ${it.vlanId.value}] " } ?: ""
                                Text(
                                    text = "$vlanPrefix${rec.summary}",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        } else {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                item {
                    FilterChip(
                        selected = selectedCategory == null,
                        onClick = { selectedCategory = null },
                        label = { Text("All Events", fontSize = 11.sp) }
                    )
                }
                items(NetworkEventCategory.entries) { cat ->
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = if (selectedCategory == cat) null else cat },
                        label = { Text(cat.label, fontSize = 11.sp) }
                    )
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            HorizontalDivider()

            if (filteredEvents.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "No syslog/protocol events recorded yet.",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(8.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    items(filteredEvents, key = { it.eventId }) { ev ->
                        val sevColor = when (ev.severity) {
                            "ERROR" -> Color(0xFFEF4444)
                            "WARN" -> Color(0xFFF59E0B)
                            else -> Color(0xFF38BDF8)
                        }
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            border = BorderStroke(1.dp, sevColor.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(sevColor))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = "${ev.deviceId.value} • ${ev.title}",
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.sp,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = "${ev.timestampMs}ms",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(ev.detail, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}
