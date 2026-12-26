package com.mobiletracer.app.ui.console

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.Button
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobiletracer.app.viewmodel.PcDesktopUiState

/**
 * End-device PC & Server Desktop Tools panel providing:
 * 1. IPv4 + DNS Configuration GUI + One-Tap Real DHCP Lease (DORA)
 * 2. Desktop Command Prompt (`C:\>`) wired to real `PcCommandPrompt` (`ipconfig`, `arp`, `ping`, `tracert`, `nslookup`, `ssh`, `telnet`)
 * 3. Server Services Panel (on Server devices): live DNS A-Records & AAA TACACS+/RADIUS configuration
 */
@Composable
fun PcDesktopPanel(
    state: PcDesktopUiState,
    poweredOn: Boolean,
    onApplyIpConfig: (ip: String, mask: String, gateway: String, dns: String) -> Unit,
    onRequestDhcp: () -> Unit,
    onAddDnsRecord: (hostname: String, ip: String) -> Unit,
    onAddAaaUser: (username: String, password: String, tacacsKey: String) -> Unit,
    onCmdInputChanged: (String) -> Unit,
    onSubmitCmd: (String?) -> Unit,
    onCancelCmd: () -> Unit,
    onTogglePower: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    var selectedTab by remember(state.deviceId) { mutableIntStateOf(0) }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 4.dp
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${if (state.isServer) "Server" else "Desktop"} • ${state.hostname}",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = state.linkStatus,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    color = if (state.linkStatus == "up/up") Color(0xFF22C55E) else Color(0xFFF87171)
                )
                IconButton(onClick = onTogglePower) {
                    Icon(
                        imageVector = Icons.Default.PowerSettingsNew,
                        contentDescription = "Toggle power",
                        tint = if (poweredOn) Color(0xFF22C55E) else Color(0xFFF87171)
                    )
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = "Close desktop")
                }
            }

            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("IP Config", fontSize = 12.sp) }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("Command Prompt", fontSize = 12.sp) }
                )
                if (state.isServer) {
                    Tab(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        text = { Text("Services", fontSize = 12.sp) }
                    )
                }
            }

            when (selectedTab) {
                0 -> PcIpConfigTab(
                    state = state,
                    poweredOn = poweredOn,
                    onApplyIpConfig = onApplyIpConfig,
                    onRequestDhcp = onRequestDhcp,
                    modifier = Modifier.weight(1f)
                )
                1 -> PcCommandPromptTab(
                    state = state,
                    poweredOn = poweredOn,
                    onCmdInputChanged = onCmdInputChanged,
                    onSubmitCmd = onSubmitCmd,
                    onCancelCmd = onCancelCmd,
                    modifier = Modifier.weight(1f)
                )
                2 -> ServerServicesTab(
                    state = state,
                    poweredOn = poweredOn,
                    onAddDnsRecord = onAddDnsRecord,
                    onAddAaaUser = onAddAaaUser,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun PcIpConfigTab(
    state: PcDesktopUiState,
    poweredOn: Boolean,
    onApplyIpConfig: (String, String, String, String) -> Unit,
    onRequestDhcp: () -> Unit,
    modifier: Modifier = Modifier
) {
    var ipField by remember(state.deviceId, state.ipv4Text) { mutableStateOf(state.ipv4Text) }
    var maskField by remember(state.deviceId, state.maskText) { mutableStateOf(state.maskText) }
    var gwField by remember(state.deviceId, state.gatewayText) { mutableStateOf(state.gatewayText) }
    var dnsField by remember(state.deviceId, state.dnsText) { mutableStateOf(state.dnsText) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = "FastEthernet0 MAC: ${state.macAddress}",
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        OutlinedTextField(
            value = ipField,
            onValueChange = { ipField = it },
            label = { Text("IPv4 Address") },
            placeholder = { Text("192.168.1.10") },
            singleLine = true,
            enabled = poweredOn,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = maskField,
            onValueChange = { maskField = it },
            label = { Text("Subnet Mask") },
            placeholder = { Text("255.255.255.0") },
            singleLine = true,
            enabled = poweredOn,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = gwField,
            onValueChange = { gwField = it },
            label = { Text("Default Gateway (optional)") },
            placeholder = { Text("192.168.1.1") },
            singleLine = true,
            enabled = poweredOn,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = dnsField,
            onValueChange = { dnsField = it },
            label = { Text("DNS Server (optional)") },
            placeholder = { Text("8.8.8.8") },
            singleLine = true,
            enabled = poweredOn,
            modifier = Modifier.fillMaxWidth()
        )

        if (state.ipError != null) {
            Text(
                text = state.ipError,
                color = MaterialTheme.colorScheme.error,
                fontSize = 12.sp
            )
        }
        if (state.ipSavedMessage != null) {
            Text(
                text = state.ipSavedMessage,
                color = Color(0xFF22C55E),
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { onApplyIpConfig(ipField, maskField, gwField, dnsField) },
                enabled = poweredOn,
                modifier = Modifier.weight(1f)
            ) {
                Text("Apply Static IP", fontSize = 12.sp)
            }
            OutlinedButton(
                onClick = onRequestDhcp,
                enabled = poweredOn,
                modifier = Modifier.weight(1f)
            ) {
                Text("DHCP Renew", fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun ServerServicesTab(
    state: PcDesktopUiState,
    poweredOn: Boolean,
    onAddDnsRecord: (String, String) -> Unit,
    onAddAaaUser: (String, String, String) -> Unit,
    modifier: Modifier = Modifier
) {
    var dnsHost by remember { mutableStateOf("") }
    var dnsIp by remember { mutableStateOf("") }
    var aaaUser by remember { mutableStateOf("") }
    var aaaPass by remember { mutableStateOf("") }
    var tacacsKey by remember(state.deviceId, state.tacacsKey) { mutableStateOf(state.tacacsKey) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("DNS A-Records (UDP 53)", fontWeight = FontWeight.Bold, fontSize = 13.sp)
        if (state.dnsRecords.isEmpty()) {
            Text("No DNS records yet.", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            state.dnsRecords.forEach { (host, ip) ->
                Text(
                    text = "  $host  ->  $ip",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = dnsHost,
                onValueChange = { dnsHost = it },
                label = { Text("Host", fontSize = 11.sp) },
                placeholder = { Text("www.lab.local") },
                singleLine = true,
                enabled = poweredOn,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = dnsIp,
                onValueChange = { dnsIp = it },
                label = { Text("IPv4", fontSize = 11.sp) },
                placeholder = { Text("10.0.0.10") },
                singleLine = true,
                enabled = poweredOn,
                modifier = Modifier.weight(1f)
            )
        }
        Button(
            onClick = {
                if (dnsHost.isNotBlank() && dnsIp.isNotBlank()) {
                    onAddDnsRecord(dnsHost.trim(), dnsIp.trim())
                    dnsHost = ""
                    dnsIp = ""
                }
            },
            enabled = poweredOn,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Add DNS A-Record", fontSize = 12.sp)
        }

        HorizontalDivider()
        Text("AAA TACACS+ / RADIUS Users", fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Text(
            text = "Users: ${state.aaaUsers.keys.joinToString(", ").ifEmpty { "none" }} • Key: ${state.tacacsKey.ifEmpty { "unset" }}",
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(
            value = tacacsKey,
            onValueChange = { tacacsKey = it },
            label = { Text("Shared TACACS+/RADIUS Key", fontSize = 11.sp) },
            singleLine = true,
            enabled = poweredOn,
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = aaaUser,
                onValueChange = { aaaUser = it },
                label = { Text("Username", fontSize = 11.sp) },
                singleLine = true,
                enabled = poweredOn,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = aaaPass,
                onValueChange = { aaaPass = it },
                label = { Text("Password", fontSize = 11.sp) },
                singleLine = true,
                enabled = poweredOn,
                modifier = Modifier.weight(1f)
            )
        }
        OutlinedButton(
            onClick = {
                if (aaaUser.isNotBlank() && aaaPass.isNotBlank()) {
                    onAddAaaUser(aaaUser.trim(), aaaPass.trim(), tacacsKey.trim())
                    aaaUser = ""
                    aaaPass = ""
                }
            },
            enabled = poweredOn,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Save AAA User & Key", fontSize = 12.sp)
        }
    }
}

@Composable
private fun PcCommandPromptTab(
    state: PcDesktopUiState,
    poweredOn: Boolean,
    onCmdInputChanged: (String) -> Unit,
    onSubmitCmd: (String?) -> Unit,
    onCancelCmd: () -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()

    LaunchedEffect(state.cmdLines.size) {
        if (state.cmdLines.isNotEmpty()) {
            listState.scrollToItem(state.cmdLines.lastIndex)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF060B14))
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            items(state.cmdLines) { line ->
                Text(
                    text = line,
                    color = Color(0xFFE2E8F0),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                )
            }
        }

        HorizontalDivider(color = Color(0xFF1E293B))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF0B1220))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "C:\\> ",
                color = Color(0xFF38BDF8),
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp
            )
            BasicTextField(
                value = state.cmdInput,
                onValueChange = onCmdInputChanged,
                enabled = poweredOn && !state.isCmdRunning,
                singleLine = true,
                textStyle = TextStyle(
                    color = Color(0xFFF8FAFC),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp
                ),
                cursorBrush = SolidColor(Color(0xFF38BDF8)),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Send
                ),
                keyboardActions = KeyboardActions(
                    onSend = { onSubmitCmd(null) },
                    onDone = { onSubmitCmd(null) }
                ),
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(4.dp))
            IconButton(
                onClick = { onSubmitCmd(null) },
                enabled = poweredOn && !state.isCmdRunning
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Send,
                    contentDescription = "Run PC command",
                    tint = Color(0xFF38BDF8)
                )
            }
        }

        val gw = state.gatewayText.ifBlank { "192.168.1.1" }
        val quickChips: List<Pair<String, () -> Unit>> = listOf(
            "ipconfig /all" to { onSubmitCmd("ipconfig /all") },
            "ipconfig /renew" to { onSubmitCmd("ipconfig /renew") },
            "arp -a" to { onSubmitCmd("arp -a") },
            "ping $gw" to { onSubmitCmd("ping $gw") },
            "tracert $gw" to { onSubmitCmd("tracert $gw") },
            "Ctrl+C" to onCancelCmd,
            "cls" to { onSubmitCmd("cls") }
        )

        LazyRow(
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF111827))
                .padding(vertical = 6.dp),
            contentPadding = PaddingValues(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(quickChips) { (label, action) ->
                Surface(
                    onClick = action,
                    enabled = poweredOn,
                    shape = RoundedCornerShape(8.dp),
                    color = Color(0xFF1E293B),
                    border = BorderStroke(1.dp, Color(0xFF334155))
                ) {
                    Text(
                        text = label,
                        color = Color(0xFFE2E8F0),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier
                            .height(32.dp)
                            .padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }
            }
        }
    }
}
