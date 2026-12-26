package com.mobiletracer.app.ui.inspector

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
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
 * Compact Simulation Mode control strip displaying event stepper buttons, auto-play,
 * protocol filter toggle, PDU inspector button, and horizontal captured event timeline chips.
 */
@Composable
fun SimulationControlsBar(
    hops: List<SimulationPacketHop>,
    activeHop: SimulationPacketHop?,
    activeIndex: Int,
    isAutoPlaying: Boolean,
    visibleProtocolCount: Int,
    totalProtocolCount: Int,
    onStepBack: () -> Unit,
    onTogglePlay: () -> Unit,
    onStepForward: () -> Unit,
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
                IconButton(onClick = onStepBack, enabled = activeIndex > 0) {
                    Icon(Icons.Default.SkipPrevious, contentDescription = "Step backward")
                }
                IconButton(onClick = onTogglePlay) {
                    Icon(
                        imageVector = if (isAutoPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (isAutoPlaying) "Pause simulation" else "Auto-play simulation",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
                IconButton(onClick = onStepForward) {
                    Icon(Icons.Default.SkipNext, contentDescription = "Step forward")
                }

                Column(modifier = Modifier.weight(1f).padding(horizontal = 4.dp)) {
                    Text(
                        text = if (activeHop != null) {
                            "Event ${activeIndex + 1}/${hops.size} • ${activeHop.protocolTag} (${activeHop.timestampMs}ms)"
                        } else {
                            "SIM PAUSED • ${hops.size} captured"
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
                        } ?: "Tap Step ▶ or inject a PDU envelope",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                IconButton(onClick = onInspectActive, enabled = activeHop != null) {
                    Icon(Icons.Default.Visibility, contentDescription = "Inspect active PDU")
                }
                IconButton(onClick = onOpenFilters) {
                    Icon(
                        Icons.Default.FilterList,
                        contentDescription = "Filter protocols ($visibleProtocolCount/$totalProtocolCount)"
                    )
                }
                IconButton(onClick = onClearTimeline, enabled = hops.isNotEmpty()) {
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
 * Full OSI Layer 1–7 & Inbound/Outbound Header PDU Inspector dialog.
 */
@Composable
fun PduInspectorDialog(
    hop: SimulationPacketHop,
    onDismiss: () -> Unit
) {
    var selectedTab by remember(hop.hopId) { mutableIntStateOf(0) }
    val osiRows = remember(hop.hopId) { SimulationModeController.buildFullOsiStack(hop) }
    val badgeColor = protocolBadgeColor(hop.protocolTag, hop.isDropped)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Mail, contentDescription = null, tint = badgeColor)
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text(
                        text = "PDU Inspector • ${hop.protocolTag}",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${hop.sourceDeviceId.value}:${hop.sourceInterface.shortName} → ${hop.targetDeviceId.value}:${hop.targetInterface.shortName} @ ${hop.timestampMs}ms",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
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

                TabRow(selectedTabIndex = selectedTab) {
                    Tab(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        text = { Text("OSI Model (L1–L7)", fontSize = 12.sp) }
                    )
                    Tab(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        text = { Text("PDU Headers", fontSize = 12.sp) }
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                if (selectedTab == 0) {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 340.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(osiRows) { row ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (row.active) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
                                },
                                border = BorderStroke(
                                    1.dp,
                                    if (row.active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(8.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = "L${row.layer.number}",
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 12.sp,
                                            color = if (row.active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = row.layer.label.substringAfter(" - "),
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 12.sp,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = row.protocol,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            color = if (row.active) badgeColor else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (row.active) {
                                        Spacer(modifier = Modifier.height(3.dp))
                                        Text(
                                            text = row.summary,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 10.sp,
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }
                        }

                        if (hop.outboundActions.isNotEmpty()) {
                            item {
                                HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                                Text(
                                    text = "Device Processing / Outbound Actions",
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                hop.outboundActions.forEach { note ->
                                    Text(
                                        text = "• $note",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp
                                    )
                                }
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 340.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(hop.inboundOsiDetails) { detail ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(
                                        text = "${detail.protocol} (${detail.layer.label})",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    for ((k, v) in detail.fields) {
                                        Row(modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
                                            Text(
                                                text = "$k:",
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.width(126.dp)
                                            )
                                            Text(
                                                text = v,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 11.sp,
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
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}

/**
 * Protocol visibility filter dialog for Simulation Mode (ICMP, ARP, STP, DTP, VTP, LACP, CDP, LLDP, OSPF, BGP).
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
