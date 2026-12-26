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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobiletracer.app.viewmodel.DeviceNodeUi
import com.mobiletracer.app.viewmodel.IosTerminalUiState
import com.mobiletracer.engine.model.DeviceId

private val TerminalBackground = Color(0xFF060B14)
private val TerminalHeaderBg = Color(0xFF0F172A)
private val QuickKeyBarBg = Color(0xFF111827)
private val PromptGreen = Color(0xFF34D399)
private val ErrorAmber = Color(0xFFFBBF24)
private val SyslogCyan = Color(0xFF38BDF8)

/**
 * Production-grade mobile Cisco IOS / IOS-XE terminal featuring:
 * - Proper Android IME-safe [TextFieldValue] state (preserves mid-line cursor & Gboard composition)
 * - Multi-line Cisco config paste support (splits & executes line-by-line automatically)
 * - 1-tap Device Switcher strip in header (`R1 | R2 | SW1 | PC1`)
 * - Full-Screen / Split-Screen expand toggle so engineers can view long outputs or watch canvas LEDs
 * - Selectable & copyable monospace scrollback with auto-scroll and Clear action
 * - Enhanced scrollable Cisco Quick-Key Bar right above the Android soft keyboard
 */
@Composable
fun IosTerminalPanel(
    state: IosTerminalUiState,
    poweredOn: Boolean,
    allDevices: List<DeviceNodeUi>,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onSwitchDevice: (DeviceId) -> Unit,
    onInputChanged: (String) -> Unit,
    onInsertToken: (String) -> Unit,
    onSubmitCommand: (String?) -> Unit,
    onSubmitBatch: (List<String>) -> Unit,
    onClearOutput: () -> Unit,
    onTab: () -> Unit,
    onHelp: () -> Unit,
    onPipe: () -> Unit,
    onCtrlZ: () -> Unit,
    onCtrlC: () -> Unit,
    onHistoryUp: () -> Unit,
    onHistoryDown: () -> Unit,
    onTogglePower: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    val clipboard = LocalClipboardManager.current
    val focusRequester = remember { FocusRequester() }

    // IME-safe TextFieldValue: preserve user's mid-line cursor & Gboard composition,
    // syncing from ViewModel ONLY on programmatic changes (Tab, ?, History, Submit, Clear, Quick-Key).
    var textFieldValue by remember(state.deviceId) {
        mutableStateOf(
            TextFieldValue(
                text = state.inputBuffer,
                selection = TextRange(state.inputBuffer.length)
            )
        )
    }

    LaunchedEffect(state.inputBuffer) {
        if (state.inputBuffer != textFieldValue.text) {
            textFieldValue = TextFieldValue(
                text = state.inputBuffer,
                selection = TextRange(state.inputBuffer.length)
            )
        }
    }

    LaunchedEffect(state.deviceId) {
        runCatching { focusRequester.requestFocus() }
    }

    LaunchedEffect(state.lines.size) {
        if (state.lines.isNotEmpty()) {
            listState.scrollToItem(state.lines.lastIndex)
        }
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = TerminalBackground,
        tonalElevation = 4.dp
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Terminal Header Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(TerminalHeaderBg)
                    .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "CLI • ${state.hostname}",
                    color = Color(0xFFE2E8F0),
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = if (poweredOn) "ONLINE" else "OFF",
                    color = if (poweredOn) PromptGreen else Color(0xFFF87171),
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 11.sp
                )
                IconButton(
                    onClick = { clipboard.setText(AnnotatedString(state.lines.joinToString("\n"))) },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = "Copy terminal output",
                        tint = Color(0xFF94A3B8),
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = onClearOutput,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.DeleteSweep,
                        contentDescription = "Clear terminal scrollback",
                        tint = Color(0xFF94A3B8),
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = onToggleExpand,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = if (isExpanded) Icons.Default.CloseFullscreen else Icons.Default.OpenInFull,
                        contentDescription = if (isExpanded) "Split screen view" else "Full screen terminal",
                        tint = Color(0xFF38BDF8),
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = onTogglePower,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.PowerSettingsNew,
                        contentDescription = "Toggle device power",
                        tint = if (poweredOn) PromptGreen else Color(0xFFF87171),
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close terminal",
                        tint = Color(0xFF94A3B8),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            // 1-Tap Device Switcher Strip so engineers jump between routers/switches/PCs effortlessly
            if (allDevices.size > 1) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF0A1221))
                        .padding(vertical = 4.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(allDevices, key = { it.id.value }) { dev ->
                        val active = dev.id == state.deviceId
                        Surface(
                            onClick = { if (!active) onSwitchDevice(dev.id) },
                            shape = RoundedCornerShape(6.dp),
                            color = if (active) Color(0xFF1D4ED8) else Color(0xFF1E293B),
                            border = BorderStroke(
                                1.dp,
                                if (active) Color(0xFF60A5FA) else Color(0xFF334155)
                            )
                        ) {
                            Text(
                                text = dev.hostname,
                                color = if (active) Color.White else Color(0xFFCBD5E1),
                                fontFamily = FontFamily.Monospace,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = Color(0xFF1E293B))

            // Monospace Selectable Output Scrollback
            SelectionContainer(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(1.dp)
                ) {
                    items(state.lines) { line ->
                        val color = when {
                            line.startsWith("%LINK-") || line.startsWith("%SYS-") || line.startsWith("%OSPF-") || line.startsWith("%BGP-") -> SyslogCyan
                            line.startsWith("% ") || line.trim() == "^" -> ErrorAmber
                            else -> Color(0xFFE2E8F0)
                        }
                        Text(
                            text = line,
                            color = color,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 16.sp
                        )
                    }
                }
            }

            HorizontalDivider(color = Color(0xFF1E293B))

            // Live Interactive Prompt + IME-safe Command Input (supports multi-line paste!)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF0B1220))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = state.prompt,
                    color = PromptGreen,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp
                )
                Spacer(modifier = Modifier.width(4.dp))
                BasicTextField(
                    value = textFieldValue,
                    onValueChange = { updated ->
                        // Multi-line Cisco config paste support!
                        if (updated.text.contains('\n') || updated.text.contains('\r')) {
                            val pastedLines = updated.text
                                .replace("\r\n", "\n")
                                .replace("\r", "\n")
                                .split('\n')
                                .map { it.trimEnd() }
                                .filter { it.isNotBlank() }
                            textFieldValue = TextFieldValue("")
                            if (pastedLines.isNotEmpty()) {
                                onSubmitBatch(pastedLines)
                            }
                            return@BasicTextField
                        }
                        textFieldValue = updated
                        onInputChanged(updated.text)
                    },
                    enabled = poweredOn,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = Color(0xFFF8FAFC),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp
                    ),
                    cursorBrush = SolidColor(PromptGreen),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Send
                    ),
                    keyboardActions = KeyboardActions(
                        onSend = { onSubmitCommand(null) },
                        onDone = { onSubmitCommand(null) }
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(focusRequester)
                )
                IconButton(
                    onClick = { onSubmitCommand(null) },
                    enabled = poweredOn,
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = "Send command",
                        tint = if (poweredOn) MaterialTheme.colorScheme.primary else Color(0xFF475569)
                    )
                }
            }

            // Scrollable Cisco Quick-Key Bar right above the Android keyboard
            CiscoQuickKeyBar(
                enabled = poweredOn,
                onTab = onTab,
                onHelp = onHelp,
                onPipe = onPipe,
                onCtrlZ = onCtrlZ,
                onCtrlC = onCtrlC,
                onHistoryUp = onHistoryUp,
                onHistoryDown = onHistoryDown,
                onInsertToken = onInsertToken,
                onMacro = { macro -> onSubmitCommand(macro) }
            )
        }
    }
}

private data class QuickKeySpec(
    val label: String,
    val isAccent: Boolean = false,
    val action: () -> Unit
)

@Composable
private fun CiscoQuickKeyBar(
    enabled: Boolean,
    onTab: () -> Unit,
    onHelp: () -> Unit,
    onPipe: () -> Unit,
    onCtrlZ: () -> Unit,
    onCtrlC: () -> Unit,
    onHistoryUp: () -> Unit,
    onHistoryDown: () -> Unit,
    onInsertToken: (String) -> Unit,
    onMacro: (String) -> Unit
) {
    val keys: List<QuickKeySpec> = listOf(
        QuickKeySpec("Tab", isAccent = true, action = onTab),
        QuickKeySpec("?", isAccent = true, action = onHelp),
        QuickKeySpec("|", action = onPipe),
        QuickKeySpec("Ctrl+Z", action = onCtrlZ),
        QuickKeySpec("Ctrl+C", action = onCtrlC),
        QuickKeySpec("↑", action = onHistoryUp),
        QuickKeySpec("↓", action = onHistoryDown),
        QuickKeySpec("en") { onMacro("en") },
        QuickKeySpec("conf t") { onMacro("conf t") },
        QuickKeySpec("int ") { onInsertToken("interface ") },
        QuickKeySpec("ip add ") { onInsertToken("ip address ") },
        QuickKeySpec("do ") { onInsertToken("do ") },
        QuickKeySpec("no shut") { onMacro("no shut") },
        QuickKeySpec("exit") { onMacro("exit") },
        QuickKeySpec("wr") { onMacro("wr") },
        QuickKeySpec("sh ip int br") { onMacro("sh ip int br") },
        QuickKeySpec("sh ip route") { onMacro("sh ip route") },
        QuickKeySpec("sh run") { onMacro("sh run") }
    )

    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .background(QuickKeyBarBg)
            .padding(vertical = 6.dp),
        contentPadding = PaddingValues(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        items(keys) { key ->
            Surface(
                onClick = key.action,
                enabled = enabled,
                shape = RoundedCornerShape(8.dp),
                color = if (key.isAccent) Color(0xFF1E3A8A) else Color(0xFF1E293B),
                border = BorderStroke(1.dp, if (key.isAccent) Color(0xFF3B82F6) else Color(0xFF334155))
            ) {
                Text(
                    text = key.label,
                    color = if (enabled) Color(0xFFE2E8F0) else Color(0xFF64748B),
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .height(34.dp)
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                )
            }
        }
    }
}
