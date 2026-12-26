package com.mobiletracer.app.ui.inspector

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Mail
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.mobiletracer.engine.packet.WirePacketCodec
import com.mobiletracer.engine.sim.SimulationModeController
import com.mobiletracer.engine.sim.SimulationPacketHop

fun protocolBadgeColor(protocolTag: String, isDropped: Boolean = false): Color {
    if (isDropped) return Color(0xFFEF4444)
    return when (SimulationModeController.normalizeProtocolKey(protocolTag)) {
        "ICMP", "ICMPV6" -> Color(0xFF38BDF8)
        "ARP" -> Color(0xFF22C55E)
        "STP" -> Color(0xFFF59E0B)
        "CDP", "LLDP" -> Color(0xFFA855F7)
        "DTP", "VTP", "LACP", "PAGP" -> Color(0xFFEC4899)
        "OSPF", "EIGRP", "BGP" -> Color(0xFF14B8A6)
        "DHCP", "DNS" -> Color(0xFF6366F1)
        "HSRP", "VRRP" -> Color(0xFFF97316)
        "SSH", "TELNET", "TACACS+", "RADIUS" -> Color(0xFF10B981)
        "GRE", "ESP" -> Color(0xFF8B5CF6)
        else -> Color(0xFF94A3B8)
    }
}

/**
 * Simulation Mode control strip with step back/forward, play/pause, speed multiplier (`0.5x–4x`),
 * protocol filters, PDU inspector trigger, and horizontal captured hop timeline.
 */
@Composable
fun SimulationControlsBar(
    hops: List<SimulationPacketHop>,
    activeHop: SimulationPacketHop?,
    activeIndex: Int,
    isAutoPlaying: Boolean,
    simSpeedMultiplier: Float = 1f,
    visibleProtocolCount: Int,
    totalProtocolCount: Int,
    onStepBack: () -> Unit,
    onTogglePlay: () -> Unit,
    onStepForward: () -> Unit,
    onCycleSpeed: () -> Unit = {},
    onOpenFilters: () -> Unit,
    onInspectActive: () -> Unit,
    onClearTimeline: () -> Unit,
    onSelectHop: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceVariant,
        tonalElevation = 4.dp
    ) {
        Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onStepBack, enabled = activeIndex > 0, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.SkipPrevious, contentDescription = "Step backward")
                }
                IconButton(onClick = onTogglePlay, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = if (isAutoPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (isAutoPlaying) "Pause simulation" else "Auto-play simulation",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                IconButton(onClick = onStepForward, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.SkipNext, contentDescription = "Step forward")
                }
                Surface(
                    onClick = onCycleSpeed,
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                ) {
                    val speedStr = if (simSpeedMultiplier == 0.5f) "0.5x" else "${simSpeedMultiplier.toInt()}x"
                    Text(
                        text = speedStr,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f).padding(horizontal = 6.dp)) {
                    Text(
                        text = if (activeHop != null) {
                            "#${activeIndex + 1}/${hops.size} • ${activeHop.protocolTag} @ ${activeHop.timestampMs}ms"
                        } else {
                            "SIM PAUSED • ${hops.size} hops"
                        },
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = activeHop?.let {
                            "${it.sourceDeviceId.value}:${it.sourceInterface.shortName} → ${it.targetDeviceId.value}:${it.targetInterface.shortName}"
                        } ?: "Tap Step ▶ or inject traffic",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                IconButton(onClick = onInspectActive, enabled = activeHop != null, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.Visibility, contentDescription = "Inspect active PDU")
                }
                IconButton(onClick = onOpenFilters, modifier = Modifier.size(34.dp)) {
                    Icon(
                        Icons.Default.FilterList,
                        contentDescription = "Filter protocols ($visibleProtocolCount/$totalProtocolCount)"
                    )
                }
                IconButton(onClick = onClearTimeline, enabled = hops.isNotEmpty(), modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.DeleteSweep, contentDescription = "Clear event timeline")
                }
            }

            if (hops.isNotEmpty()) {
                LazyRow(
                    contentPadding = PaddingValues(vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(hops) { hop ->
                        val isCurrent = hop.hopId == activeHop?.hopId
                        val badgeColor = protocolBadgeColor(hop.protocolTag, hop.isDropped)
                        Surface(
                            onClick = { onSelectHop(hop.hopId) },
                            shape = RoundedCornerShape(8.dp),
                            color = if (isCurrent) badgeColor.copy(alpha = 0.25f) else MaterialTheme.colorScheme.surface,
                            border = BorderStroke(
                                width = if (isCurrent) 1.5.dp else 1.dp,
                                color = if (isCurrent) badgeColor else MaterialTheme.colorScheme.outline
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(badgeColor)
                                )
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(
                                    text = "${hop.protocolTag} ${hop.sourceDeviceId.value}→${hop.targetDeviceId.value}",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Full 4-Tab Engineering Packet Inspector:
 * 1. **OSI Layers & Headers** (Layers 1–7 actual field breakdown + RFC 1071 IPv4 checksum)
 * 2. **Before / After Diff** (exact inbound vs outbound header mutations across routing/NAT/QoS/802.1Q)
 * 3. **Device Pipeline** (ordered internal processing stages: PASS / MODIFY / DROP / DELIVER)
 * 4. **Hex / ASCII** (genuine big-endian wire serialization via [WirePacketCodec])
 */
@Composable
fun PduInspectorDialog(
    hop: SimulationPacketHop,
    onDismiss: () -> Unit
) {
    var selectedTab by remember(hop.hopId) { mutableIntStateOf(0) }
    val osiRows = remember(hop.hopId) { SimulationModeController.buildFullOsiStack(hop) }
    val wireBytes = remember(hop.hopId) { WirePacketCodec.serializeToWireBytes(hop.frame) }
    val hexDump = remember(hop.hopId) { WirePacketCodec.formatHexAsciiDump(wireBytes) }
    val badgeColor = protocolBadgeColor(hop.protocolTag, hop.isDropped)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Mail, contentDescription = null, tint = badgeColor)
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text(
                        text = "Packet Inspector • ${hop.protocolTag}",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${hop.sourceDeviceId.value}:${hop.sourceInterface.shortName} → ${hop.targetDeviceId.value}:${hop.targetInterface.shortName} @ ${hop.timestampMs}ms (${wireBytes.size}B)",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (hop.isDropped && hop.dropReason != null) {
                    Surface(
                        color = Color(0xFF7F1D1D),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                    ) {
                        Text(
                            text = "DROPPED: ${hop.dropReason}",
                            color = Color(0xFFFECACA),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }

                ScrollableTabRow(selectedTabIndex = selectedTab, edgePadding = 0.dp) {
                    Tab(selected = selectedTab == 0, onClick = { selectedTab = 0 }, text = { Text("OSI & Headers", fontSize = 11.sp) })
                    Tab(selected = selectedTab == 1, onClick = { selectedTab = 1 }, text = { Text("Before/After (${hop.mutations.size})", fontSize = 11.sp) })
                    Tab(selected = selectedTab == 2, onClick = { selectedTab = 2 }, text = { Text("Pipeline (${hop.pipelineStages.size})", fontSize = 11.sp) })
                    Tab(selected = selectedTab == 3, onClick = { selectedTab = 3 }, text = { Text("Hex / ASCII", fontSize = 11.sp) })
                }

                Spacer(modifier = Modifier.height(8.dp))

                when (selectedTab) {
                    0 -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(osiRows.filter { it.active }) { row ->
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(9.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = "L${row.layer.number} • ${row.protocol}",
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 11.sp,
                                                color = badgeColor,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Text(
                                                text = row.layer.label.substringAfter(" - "),
                                                fontSize = 10.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(3.dp))
                                        Text(
                                            text = row.summary,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Medium
                                        )
                                        if (row.fields.isNotEmpty()) {
                                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                                            for ((k, v) in row.fields) {
                                                Row(modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
                                                    Text(
                                                        text = "${k.substringAfter(": ")}:",
                                                        fontFamily = FontFamily.Monospace,
                                                        fontSize = 10.sp,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.width(118.dp)
                                                    )
                                                    Text(
                                                        text = v,
                                                        fontFamily = FontFamily.Monospace,
                                                        fontSize = 10.sp,
                                                        modifier = Modifier.weight(1f)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    1 -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (hop.mutations.isEmpty()) {
                                item {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = if (hop.isDropped) {
                                                "Frame was DROPPED at ${hop.targetDeviceId.value} — no outbound frame produced."
                                            } else if (hop.outboundFrame == null) {
                                                "Frame was delivered locally to ${hop.targetDeviceId.value} (destination endpoint)."
                                            } else {
                                                "Layer 2 transparent forward — Ethernet & IP headers unchanged across ${hop.targetDeviceId.value}."
                                            },
                                            fontSize = 12.sp,
                                            modifier = Modifier.padding(12.dp)
                                        )
                                    }
                                }
                            } else {
                                items(hop.mutations) { m ->
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        border = BorderStroke(1.dp, Color(0xFF38BDF8)),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text(
                                                text = "${m.layer} • ${m.field}",
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 11.sp,
                                                color = Color(0xFF38BDF8)
                                            )
                                            Text(
                                                text = "BEFORE: ${m.beforeValue}",
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 11.sp,
                                                color = Color(0xFFFCA5A5)
                                            )
                                            Text(
                                                text = "AFTER:  ${m.afterValue}",
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 11.sp,
                                                color = Color(0xFF86EFAC),
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text(
                                                text = m.explanation,
                                                fontSize = 10.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    2 -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(hop.pipelineStages) { st ->
                                val stColor = when (st.outcome) {
                                    "DROP" -> Color(0xFFEF4444)
                                    "MODIFY" -> Color(0xFFF59E0B)
                                    "DELIVER" -> Color(0xFF22C55E)
                                    else -> Color(0xFF38BDF8)
                                }
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    border = BorderStroke(1.dp, stColor.copy(alpha = 0.6f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(8.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Surface(shape = RoundedCornerShape(4.dp), color = stColor) {
                                                Text(
                                                    text = "${st.stageNumber}. ${st.outcome}",
                                                    color = Color.White,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontWeight = FontWeight.Bold,
                                                    fontSize = 9.sp,
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = st.stageName,
                                                fontWeight = FontWeight.SemiBold,
                                                fontSize = 11.sp,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Text(
                                                text = "L${st.layer.number}",
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 10.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Spacer(modifier = Modifier.height(3.dp))
                                        Text(
                                            text = st.detail,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp
                                        )
                                    }
                                }
                            }
                        }
                    }

                    else -> {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF060B14),
                            border = BorderStroke(1.dp, Color(0xFF1E293B)),
                            modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)
                        ) {
                            SelectionContainer {
                                LazyColumn(modifier = Modifier.padding(8.dp)) {
                                    item {
                                        Text(
                                            text = "Wire Bytes (${wireBytes.size} bytes, Ethernet II big-endian):",
                                            color = Color(0xFF38BDF8),
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = hexDump,
                                            color = Color(0xFFE2E8F0),
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            lineHeight = 14.sp,
                                            modifier = Modifier.horizontalScroll(rememberScrollState())
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

/**
 * Protocol visibility filter dialog for Simulation Mode.
 */
@Composable
fun ProtocolFilterDialog(
    visibleProtocols: Set<String>,
    onToggleProtocol: (String) -> Unit,
    onSelectAll: () -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit
) {
    val all = remember { SimulationModeController.DEFAULT_PROTOCOLS.toList() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Simulation Protocol Filters") },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    TextButton(onClick = onSelectAll) { Text("Show All") }
                    TextButton(onClick = onClearAll) { Text("Hide All") }
                }
                LazyColumn(modifier = Modifier.heightIn(max = 300.dp)) {
                    items(all) { proto ->
                        val checked = proto in visibleProtocols
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onToggleProtocol(proto) }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = { onToggleProtocol(proto) }
                            )
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(protocolBadgeColor(proto))
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = proto,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        }
    )
}
