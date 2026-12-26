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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import com.mobiletracer.app.viewmodel.WirelessPanelUiState
import com.mobiletracer.engine.device.WirelessSecurityMode
import com.mobiletracer.engine.model.DeviceId

/**
 * Interactive Wireless configuration dialog for both [com.mobiletracer.engine.device.AccessPointDevice]
 * (Standalone / Lightweight CAPWAP AP) and [com.mobiletracer.engine.device.WlcDevice] (Cisco 3504 WLC).
 */
@Composable
fun WirelessConfigDialog(
    state: WirelessPanelUiState,
    onAddWlan: (ssid: String, passphrase: String, mode: WirelessSecurityMode) -> Unit,
    onJoinCapwap: (wlcId: DeviceId, apId: DeviceId) -> Unit,
    onAssociateClient: (apId: DeviceId, clientId: DeviceId, ssid: String, passphrase: String) -> Unit,
    onDisassociateClient: (apId: DeviceId, clientId: DeviceId) -> Unit,
    onDismiss: () -> Unit
) {
    var ssidInput by remember(state.deviceId) { mutableStateOf("CORP-WIFI") }
    var passphraseInput by remember(state.deviceId) { mutableStateOf("CiscoWifi2026!") }
    var secMode by remember(state.deviceId) { mutableStateOf(WirelessSecurityMode.WPA2_PSK) }
    var clientSsid by remember(state.deviceId, state.wlans) {
        mutableStateOf(state.wlans.firstOrNull()?.ssid ?: "CORP-WIFI")
    }
    var clientPass by remember(state.deviceId) { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Wifi, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    Text(
                        text = if (state.isWlc) "WLC • ${state.hostname}" else "Access Point • ${state.hostname}",
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                    Text(
                        text = state.statusSummary,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (state.feedback != null) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = state.feedback,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                }

                // Active WLANs
                Text("Configured WLANs (${state.wlans.size})", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                if (state.wlans.isEmpty()) {
                    Text("No WLAN SSIDs configured yet.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    for (w in state.wlans) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = w.ssid,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "${w.securityMode.name} • Ch ${w.channel}",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }

                // Add WLAN (WLC or Autonomous AP)
                if (state.isWlc || !state.isLightweightMode) {
                    HorizontalDivider()
                    Text(
                        text = if (state.isWlc) "Create & Push WLC WLAN" else "Add Standalone SSID",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp
                    )
                    OutlinedTextField(
                        value = ssidInput,
                        onValueChange = { ssidInput = it },
                        label = { Text("SSID Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            WirelessSecurityMode.WPA2_PSK to "WPA2",
                            WirelessSecurityMode.WPA3_SAE to "WPA3",
                            WirelessSecurityMode.OPEN to "Open"
                        ).forEach { (mode, label) ->
                            FilterChip(
                                selected = secMode == mode,
                                onClick = { secMode = mode },
                                label = { Text(label, fontSize = 11.sp) }
                            )
                        }
                    }
                    if (secMode != WirelessSecurityMode.OPEN) {
                        OutlinedTextField(
                            value = passphraseInput,
                            onValueChange = { passphraseInput = it },
                            label = { Text("Passphrase") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Button(
                        onClick = {
                            if (ssidInput.isNotBlank()) {
                                onAddWlan(ssidInput.trim(), passphraseInput, secMode)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (state.isWlc) "Add WLAN & Push via CAPWAP" else "Broadcast SSID")
                    }
                }

                // CAPWAP Join section
                if (state.isWlc && state.availableAps.isNotEmpty()) {
                    HorizontalDivider()
                    Text("CAPWAP Lightweight APs", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    for ((apId, apLabel, isJoined) in state.availableAps) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = apLabel,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                modifier = Modifier.weight(1f)
                            )
                            if (isJoined) {
                                Text("JOINED", color = Color(0xFF22C55E), fontFamily = FontFamily.Monospace, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            } else {
                                OutlinedButton(onClick = { onJoinCapwap(state.deviceId, apId) }) {
                                    Text("Join CAPWAP", fontSize = 11.sp)
                                }
                            }
                        }
                    }
                } else if (!state.isWlc && state.availableWlcs.isNotEmpty()) {
                    HorizontalDivider()
                    Text("Join Wireless LAN Controller (CAPWAP)", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    for ((wlcId, wlcLabel) in state.availableWlcs) {
                        OutlinedButton(
                            onClick = { onJoinCapwap(wlcId, state.deviceId) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Join $wlcLabel via CAPWAP", fontSize = 12.sp)
                        }
                    }
                }

                // Wireless Client Association section (for AccessPointDevice)
                if (!state.isWlc) {
                    HorizontalDivider()
                    Text("Associated Wireless Clients (${state.associatedClients.size})", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    for ((clientId, label) in state.associatedClients) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(label, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.weight(1f))
                            IconButton(onClick = { onDisassociateClient(state.deviceId, clientId) }) {
                                Icon(Icons.Default.Close, contentDescription = "Disassociate", tint = MaterialTheme.colorScheme.error)
                            }
                        }
                    }

                    if (state.availableClients.isNotEmpty() && state.wlans.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(2.dp))
                        Text("Connect PC / Laptop to Wi-Fi", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                        OutlinedTextField(
                            value = clientSsid,
                            onValueChange = { clientSsid = it },
                            label = { Text("Target SSID") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = clientPass,
                            onValueChange = { clientPass = it },
                            label = { Text("WPA2/WPA3 Passphrase") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        for ((clientId, clientName) in state.availableClients) {
                            OutlinedButton(
                                onClick = { onAssociateClient(state.deviceId, clientId, clientSsid.trim(), clientPass) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Associate $clientName → $clientSsid", fontSize = 12.sp)
                            }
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
