package com.mobiletracer.app.ui.dialogs

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobiletracer.app.storage.SavedLabInfo
import com.mobiletracer.app.viewmodel.DeviceNodeUi
import com.mobiletracer.app.viewmodel.LinkUi
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.LinkId
import com.mobiletracer.engine.physical.PortLedState

/**
 * Dialog for picking a free physical port when manually cabling two devices.
 */
@Composable
fun PortPickerDialog(
    device: DeviceNodeUi,
    onPortSelected: (InterfaceName) -> Unit,
    onDismiss: () -> Unit
) {
    val freePorts = device.ports.filter { !it.isConnected }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Select Port on ${device.hostname}") },
        text = {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(freePorts) { port ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onPortSelected(port.name) }
                            .padding(vertical = 10.dp, horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(
                                    when (port.ledState) {
                                        PortLedState.GREEN_UP -> Color(0xFF22C55E)
                                        PortLedState.AMBER_TRANSITION -> Color(0xFFF59E0B)
                                        PortLedState.RED_DOWN -> Color(0xFFEF4444)
                                        PortLedState.OFF -> Color(0xFF64748B)
                                    }
                                )
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = port.canonicalName,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = port.shortName,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    HorizontalDivider()
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

/**
 * Dialog for disconnecting cables attached to a selected device.
 */
@Composable
fun DeviceLinksDialog(
    device: DeviceNodeUi,
    links: List<LinkUi>,
    onDisconnect: (LinkId) -> Unit,
    onDismiss: () -> Unit
) {
    val deviceLinks = links.filter { it.deviceAId == device.id || it.deviceBId == device.id }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Cables on ${device.hostname}") },
        text = {
            if (deviceLinks.isEmpty()) {
                Text("No cables connected to ${device.hostname}.")
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (link in deviceLinks) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${link.deviceAId.value}:${link.interfaceA.shortName} ↔ ${link.deviceBId.value}:${link.interfaceB.shortName}",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = "${link.cableType.displayName} • ${if (link.isUp) "UP" else "DOWN"}",
                                    fontSize = 11.sp,
                                    color = if (link.isUp) Color(0xFF22C55E) else Color(0xFFF87171)
                                )
                            }
                            IconButton(onClick = { onDisconnect(link.id) }) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = "Disconnect cable",
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        }
    )
}

/**
 * Save / Load `.mtr` lab file management dialog with offline library + SAF export/import.
 */
@Composable
fun LabStorageDialog(
    currentLabName: String,
    savedLabs: List<SavedLabInfo>,
    hasAutoSave: Boolean = false,
    onSaveLab: (String) -> Unit,
    onLoadLab: (String) -> Unit,
    onDeleteLab: (String) -> Unit,
    onLoadStarter: () -> Unit,
    onRestoreAutoSave: () -> Unit = {},
    onNewEmptyLab: (String) -> Unit,
    onExportMtr: () -> Unit,
    onImportMtr: () -> Unit,
    onDismiss: () -> Unit
) {
    var nameInput by remember(currentLabName) { mutableStateOf(currentLabName) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(".mtr Lab Manager") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text("Lab Name (.mtr)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            onSaveLab(nameInput)
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Save, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Save .mtr")
                    }
                    OutlinedButton(
                        onClick = {
                            onNewEmptyLab("New Lab")
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("New Empty")
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            onExportMtr()
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Upload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Export", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = {
                            onImportMtr()
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Import", fontSize = 12.sp)
                    }
                }

                if (hasAutoSave) {
                    OutlinedButton(
                        onClick = {
                            onRestoreAutoSave()
                            onDismiss()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Restore Last Auto-Save Snapshot")
                    }
                }

                OutlinedButton(
                    onClick = {
                        onLoadStarter()
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Reset to Starter Campus LAN")
                }

                HorizontalDivider()
                Text(
                    text = "Saved Local Labs (${savedLabs.size})",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold
                )
                if (savedLabs.isEmpty()) {
                    Text(
                        text = "No saved .mtr labs yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 180.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(savedLabs) { lab ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onLoadLab(lab.fileName)
                                        onDismiss()
                                    }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.FolderOpen,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(lab.labName, fontWeight = FontWeight.Medium, fontSize = 13.sp)
                                    Text(
                                        "${lab.fileName} • ${lab.sizeBytes} bytes",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(onClick = { onDeleteLab(lab.fileName) }) {
                                    Icon(
                                        imageVector = Icons.Default.Delete,
                                        contentDescription = "Delete lab",
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        }
    )
}
