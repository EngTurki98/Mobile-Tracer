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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mobiletracer.app.viewmodel.IosTerminalUiState

private val TerminalBackground = Color(0xFF060B14)
private val TerminalHeaderBg = Color(0xFF0F172A)
private val QuickKeyBarBg = Color(0xFF111827)
private val PromptGreen = Color(0xFF34D399)
private val ErrorAmber = Color(0xFFFBBF24)
private val SyslogCyan = Color(0xFF38BDF8)

/**
 * Mobile-optimized split-screen Cisco IOS / IOS-XE terminal featuring:
 * - High-contrast monospace scrollback with auto-scroll
 * - Live interactive prompt + `?` help interception
 * - Scrollable Cisco Quick-Key Bar docked right above the Android soft keyboard:
 *   `[Tab] [?] [|] [Ctrl+Z] [Ctrl+C] [↑] [↓] [conf t] [no shut] [sh ip int br] [sh run]`
 */
@Composable
fun IosTerminalPanel(
    state: IosTerminalUiState,
    poweredOn: Boolean,
    onInputChanged: (String) -> Unit,
    onSubmitCommand: (String?) -> Unit,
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
                    .padding(horizontal = 12.dp, vertical = 6.dp),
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
                    text = if (poweredOn) "ONLINE" else "POWER OFF",
                    color = if (poweredOn) PromptGreen else Color(0xFFF87171),
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 11.sp
                )
                IconButton(onClick = onTogglePower) {
                    Icon(
                        imageVector = Icons.Default.PowerSettingsNew,
                        contentDescription = "Toggle device power",
                        tint = if (poweredOn) PromptGreen else Color(0xFFF87171)
                    )
                }
                IconButton(onClick = onClose) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Close terminal",
                        tint = Color(0xFF94A3B8)
                    )
                }
            }

            HorizontalDivider(color = Color(0xFF1E293B))

            // Monospace Output Scrollback
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                items(state.lines) { line ->
                    val color = when {
                        line.startsWith("%LINK-") || line.startsWith("%SYS-") -> SyslogCyan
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

            HorizontalDivider(color = Color(0xFF1E293B))

            // Live Interactive Prompt + Command Input
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF0B1220))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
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
                val fieldValue = TextFieldValue(
                    text = state.inputBuffer,
                    selection = TextRange(state.inputBuffer.length)
                )
                BasicTextField(
                    value = fieldValue,
                    onValueChange = { updated -> onInputChanged(updated.text) },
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
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = { onSubmitCommand(null) },
                    enabled = poweredOn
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
                onMacro = { macro -> onSubmitCommand(macro) }
            )
        }
    }
}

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
    onMacro: (String) -> Unit
) {
    val keys: List<Pair<String, () -> Unit>> = listOf(
        "Tab" to onTab,
        "?" to onHelp,
        "|" to onPipe,
        "Ctrl+Z" to onCtrlZ,
        "Ctrl+C" to onCtrlC,
        "↑" to onHistoryUp,
        "↓" to onHistoryDown,
        "conf t" to { onMacro("conf t") },
        "no shut" to { onMacro("no shut") },
        "sh ip int br" to { onMacro("sh ip int br") },
        "sh run" to { onMacro("sh run") }
    )

    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .background(QuickKeyBarBg)
            .padding(vertical = 6.dp),
        contentPadding = PaddingValues(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        items(keys) { (label, action) ->
            Surface(
                onClick = action,
                enabled = enabled,
                shape = RoundedCornerShape(8.dp),
                color = Color(0xFF1E293B),
                border = BorderStroke(1.dp, Color(0xFF334155))
            ) {
                Text(
                    text = label,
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
