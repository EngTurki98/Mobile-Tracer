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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import com.mobiletracer.engine.model.CiscoHardwareModel
import com.mobiletracer.engine.model.DeviceType

/**
 * Categorized Cisco Hardware & Endpoint Catalog Picker.
 * Every Cisco device exposes its exact hardware PID, IOS / IOS-XE / ASA version,
 * interface naming scheme, and genuine engine capabilities.
 */
@Composable
fun CiscoHardwareCatalogDialog(
    onAddCiscoModel: (CiscoHardwareModel) -> Unit,
    onAddEndpoint: (DeviceType) -> Unit,
    onDismiss: () -> Unit
) {
    val ciscoModels = remember {
        listOf(
            "Switches (Catalyst)" to listOf(
                CiscoHardwareModel.CATALYST_2960X,
                CiscoHardwareModel.CATALYST_2960,
                CiscoHardwareModel.CATALYST_9200L,
                CiscoHardwareModel.CATALYST_9300,
                CiscoHardwareModel.CATALYST_3650
            ),
            "Routers & Security (ISR / ASA)" to listOf(
                CiscoHardwareModel.ISR_4321,
                CiscoHardwareModel.ISR_2911,
                CiscoHardwareModel.ASA_5506X
            ),
            "Cisco Wireless (WLC / Aironet)" to listOf(
                CiscoHardwareModel.WLC_3504,
                CiscoHardwareModel.AIRONET_2800
            )
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("Cisco Hardware Catalog", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text(
                    text = "Select exact Cisco IOS / IOS-XE / ASA platform or endpoint",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ciscoModels.forEach { (section, models) ->
                    item {
                        Text(
                            text = section,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    items(models) { model ->
                        val caps = buildList {
                            if (model.supportsSwitchports) add("L2 Switch")
                            if (model.supportsIpRouting) add("L3 Routing")
                            if (model.supportsDynamicRouting) add("OSPF/EIGRP/BGP")
                            if (model.supportsStatefulFirewall) add("Stateful Zones")
                            if (model.supportsL2Security) add("Snooping/DAI")
                        }.joinToString(" • ").ifEmpty { model.deviceType.displayName }
                        Surface(
                            onClick = {
                                onAddCiscoModel(model)
                                onDismiss()
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = model.displayName,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = "${model.osFamily} ${model.iosVersion}",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.sp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                Text(
                                    text = "PID: ${model.pid} • $caps",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                item {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Endpoints & Servers",
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                onAddEndpoint(DeviceType.PC)
                                onDismiss()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("+ Workstation PC", fontSize = 11.sp)
                        }
                        Button(
                            onClick = {
                                onAddEndpoint(DeviceType.SERVER)
                                onDismiss()
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("+ Enterprise Server", fontSize = 11.sp)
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

@Composable
fun AddCanvasZoneDialog(
    onAddZone: (String, Long) -> Unit,
    onClearZones: () -> Unit,
    hasExistingZones: Boolean,
    onDismiss: () -> Unit
) {
    var label by remember { mutableStateOf("VLAN 10 • Staff Zone") }
    var selectedColor by remember { mutableLongStateOf(0xFF1D4ED8L) }
    val palette = listOf(
        "Blue" to 0xFF1D4ED8L,
        "Teal" to 0xFF0F766EL,
        "Indigo" to 0xFF4F46E5L,
        "Amber" to 0xFFD97706L,
        "Crimson" to 0xFFB91C1CL
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add Logical Topology Zone", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Zone / Building / Subnet Label") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    palette.forEach { (name, hex) ->
                        FilterChip(
                            selected = selectedColor == hex,
                            onClick = { selectedColor = hex },
                            label = { Text(name, fontSize = 10.sp, color = Color(hex)) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onAddZone(label, selectedColor)
                    onDismiss()
                }
            ) {
                Text("Place Zone")
            }
        },
        dismissButton = {
            Row {
                if (hasExistingZones) {
                    TextButton(onClick = { onClearZones(); onDismiss() }) {
                        Text("Clear All", color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}

@Composable
fun AddCanvasNoteDialog(
    onAddNote: (String) -> Unit,
    onClearNotes: () -> Unit,
    hasExistingNotes: Boolean,
    onDismiss: () -> Unit
) {
    var noteText by remember { mutableStateOf("Subnet: 10.10.10.0/24 • GW .1") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Pin Topology Note", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
        text = {
            OutlinedTextField(
                value = noteText,
                onValueChange = { noteText = it },
                label = { Text("Engineering Note / IP Plan") },
                maxLines = 3,
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    onAddNote(noteText)
                    onDismiss()
                }
            ) {
                Text("Pin Note")
            }
        },
        dismissButton = {
            Row {
                if (hasExistingNotes) {
                    TextButton(onClick = { onClearNotes(); onDismiss() }) {
                        Text("Clear All", color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    )
}
