package com.mobiletracer.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.NetworkPing
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mobiletracer.app.ui.theme.MobileTracerTheme
import com.mobiletracer.app.viewmodel.EngineDashboardState
import com.mobiletracer.app.viewmodel.LabEngineViewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val viewModel: LabEngineViewModel = viewModel()
            val state by viewModel.uiState.collectAsState()
            MobileTracerTheme(darkTheme = state.darkMode) {
                EngineVerificationScreen(
                    state = state,
                    onPingClick = viewModel::triggerPingPc1ToPc2,
                    onTogglePortClick = viewModel::toggleSwitchPortFa02Shutdown,
                    onClearTablesClick = viewModel::clearDynamicTables,
                    onToggleTheme = viewModel::toggleTheme
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EngineVerificationScreen(
    state: EngineDashboardState,
    onPingClick: () -> Unit,
    onTogglePortClick: () -> Unit,
    onClearTablesClick: () -> Unit,
    onToggleTheme: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "Mobile Tracer",
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Phase 1 Engine Kernel • Real L1/L2/L3 Stack",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onToggleTheme) {
                        Icon(
                            imageVector = if (state.darkMode) Icons.Default.LightMode else Icons.Default.DarkMode,
                            contentDescription = "Toggle theme"
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SectionCard(title = "Discrete-Event Engine Telemetry") {
                Text(
                    text = "Sim Clock: ${state.snapshot.currentTimeMs} ms  |  Mode: ${state.snapshot.mode}  |  Events: ${state.snapshot.processedEventCount}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "TX Frames: ${state.snapshot.totalFramesTransmitted}  |  Dropped: ${state.snapshot.totalFramesDropped}",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.secondary
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "PC1 (192.168.1.10/24) <---> SW1 Fa0/1 [${state.sw1Fa01Status}]",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp
                )
                Text(
                    text = "PC2 (192.168.1.20/24) <---> SW1 Fa0/2 [${state.sw1Fa02Status}]",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onPingClick,
                    enabled = !state.isPingRunning,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.NetworkPing, contentDescription = null)
                    Text(" Ping PC1→PC2", maxLines = 1)
                }
                OutlinedButton(
                    onClick = onTogglePortClick,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.PowerSettingsNew, contentDescription = null)
                    Text(if (state.sw1Fa02AdminDown) " no shut Fa0/2" else " shut Fa0/2", maxLines = 1)
                }
            }

            OutlinedButton(
                onClick = onClearTablesClick,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Refresh, contentDescription = null)
                Text(" Clear Dynamic MAC / ARP / Traces")
            }

            SectionCard(title = "PC1 Command Output (Live ICMP)") {
                Text(
                    text = state.pingLog,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp
                )
            }

            SectionCard(title = "SW1 MAC Address Table (Live CAM)") {
                Text(
                    text = state.switchMacTableText,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp
                )
            }

            SectionCard(title = "PC1 ARP Cache") {
                Text(
                    text = state.pc1ArpTableText,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp
                )
            }

            SectionCard(title = "Recent Packet Traces (${state.recentTraces.size})") {
                if (state.recentTraces.isEmpty()) {
                    Text(
                        text = "No frames transmitted yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    state.recentTraces.take(10).forEach { trace ->
                        Text(
                            text = "[${trace.timestampMs}ms] ${trace.deviceId.value}:${trace.interfaceName?.shortName ?: "-"} ${trace.action.name} (${trace.protocolTag}) — ${trace.summary}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(6.dp))
            content()
        }
    }
}
