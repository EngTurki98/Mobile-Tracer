package com.mobiletracer.app.ui.dialogs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.mobiletracer.app.viewmodel.DeviceNodeUi
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.physical.PortLedState

/**
 * Interactive Device Properties & Interface Configuration Dialog:
 * - Rename any device live (synced with Cisco `hostname` + topology canvas + CLI prompt!)
 * - View hardware model / PID / IOS-XE version / power status
 * - Toggle individual interfaces UP (`no shutdown`) / DOWN (`shutdown`) with live LED state!
 */
@Composable
fun DevicePropertiesDialog(
    device: DeviceNodeUi,
    onRenameDevice: (String) -> Unit,
    onToggleInterfaceAdmin: (InterfaceName) -> Unit,
    onOpenCli: () -> Unit,
    onDismiss: () -> Unit
) {
    var hostnameInput by remember(device.id, device.hostname) { mutableStateOf(device.hostname) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("${device.hostname} • Properties", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(
                    text = "${device.hardwareModelLabel} • ${device.upPortCount}/${device.totalPortCount} ports UP",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = hostnameInput,
                        onValueChange = { hostnameInput = it },
                        label = { Text("Device Hostname") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            if (hostnameInput.isNotBlank()) onRenameDevice(hostnameInput.trim())
                        }
                    ) {
                        Text("Rename", fontSize = 12.sp)
                    }
                }

                HorizontalDivider()
                Text("Interfaces (${device.ports.size})", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(device.ports, key = { it.canonicalName }) { port ->
                        val ledColor = when (port.ledState) {
                            PortLedState.GREEN_UP -> Color(0xFF22C55E)
                            PortLedState.AMBER_TRANSITION -> Color(0xFFF59E0B)
                            PortLedState.RED_DOWN -> Color(0xFFEF4444)
                            PortLedState.OFF -> Color(0xFF64748B)
                        }
                        val isAdminUp = !port.statusString.contains("administratively down")
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                            border = BorderStroke(1.dp, ledColor.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = port.canonicalName,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp
                                    )
                                    Text(
                                        text = "${port.statusString}${if (port.isConnected) " • wired" else " • free"}",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp,
                                        color = ledColor
                                    )
                                }
                                Switch(
                                    checked = isAdminUp,
                                    onCheckedChange = { onToggleInterfaceAdmin(port.name) }
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            OutlinedButton(onClick = {
                onDismiss()
                onOpenCli()
            }) {
                Text("Open CLI")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}
