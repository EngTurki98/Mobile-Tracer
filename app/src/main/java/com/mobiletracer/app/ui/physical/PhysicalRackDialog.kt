package com.mobiletracer.app.ui.physical

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobiletracer.app.viewmodel.DeviceNodeUi
import com.mobiletracer.app.viewmodel.HardwareSlotUi
import com.mobiletracer.engine.physical.HardwareModuleType
import com.mobiletracer.engine.physical.PortLedState

/**
 * Physical Rack View dialog displaying the Cisco hardware chassis faceplate,
 * interactive power rocker switch (must power OFF before hot-swapping modules!),
 * live port LED strip, and modular expansion slots (`HWIC-2T`, `NIM-2T`, `HWIC-4ESW`, `GLC-LH-SMD`).
 */
@Composable
fun PhysicalRackDialog(
    device: DeviceNodeUi,
    swapFeedback: String?,
    onTogglePower: () -> Unit,
    onInstallModule: (slotIndex: Int, moduleType: HardwareModuleType) -> Unit,
    onRemoveModule: (slotIndex: Int) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Memory, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Physical View • ${device.hostname}", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(
                        text = device.deviceType.modelNumber,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Brushed-metal Cisco chassis faceplate with Power Switch + Port LEDs
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xFF1A2234),
                    border = BorderStroke(1.5.dp, Color(0xFF475569)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(if (device.poweredOn) Color(0xFF22C55E) else Color(0xFFEF4444))
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = if (device.poweredOn) "PWR ON" else "PWR OFF",
                                color = if (device.poweredOn) Color(0xFF4ADE80) else Color(0xFFF87171),
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = onTogglePower,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (device.poweredOn) Color(0xFFDC2626) else Color(0xFF16A34A)
                                )
                            ) {
                                Icon(Icons.Default.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(if (device.poweredOn) "Power OFF" else "Power ON", fontSize = 12.sp)
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Front Panel Port LEDs (${device.upPortCount}/${device.totalPortCount} UP)",
                            color = Color(0xFF94A3B8),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            device.ports.take(16).forEach { port ->
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(RoundedCornerShape(2.dp))
                                        .background(
                                            when (port.ledState) {
                                                PortLedState.GREEN_UP -> Color(0xFF22C55E)
                                                PortLedState.AMBER_TRANSITION -> Color(0xFFF59E0B)
                                                PortLedState.RED_DOWN -> Color(0xFFEF4444)
                                                PortLedState.OFF -> Color(0xFF334155)
                                            }
                                        )
                                )
                            }
                        }
                    }
                }

                if (swapFeedback != null) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = if (swapFeedback.contains("Cannot")) Color(0xFF7F1D1D) else MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = swapFeedback,
                            color = if (swapFeedback.contains("Cannot")) Color(0xFFFECACA) else MaterialTheme.colorScheme.onSecondaryContainer,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }

                if (device.hardwareSlots.isEmpty()) {
                    Text(
                        text = "This device has a fixed non-modular chassis.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Text(
                        text = "Modular Expansion Slots (Power OFF to swap)",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(device.hardwareSlots) { slot ->
                            HardwareSlotCard(
                                slot = slot,
                                onInstall = { mod -> onInstallModule(slot.slotIndex, mod) },
                                onRemove = { onRemoveModule(slot.slotIndex) }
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

@Composable
private fun HardwareSlotCard(
    slot: HardwareSlotUi,
    onInstall: (HardwareModuleType) -> Unit,
    onRemove: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = slot.label,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = slot.installedModule.code,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (slot.installedModule == HardwareModuleType.EMPTY) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        Color(0xFF22C55E)
                    }
                )
            }
            if (slot.installedInterfaces.isNotEmpty()) {
                Text(
                    text = "Ports: ${slot.installedInterfaces.joinToString(", ")}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
            HorizontalDivider()
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                for (mod in slot.acceptedModules) {
                    val isInstalled = mod == slot.installedModule
                    OutlinedButton(
                        onClick = { onInstall(mod) },
                        enabled = !isInstalled,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(mod.code, fontSize = 11.sp, maxLines = 1)
                    }
                }
                if (slot.installedModule != HardwareModuleType.EMPTY) {
                    OutlinedButton(
                        onClick = onRemove,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text("Remove", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
}
