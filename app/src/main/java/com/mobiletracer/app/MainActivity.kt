package com.mobiletracer.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FactCheck
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.filled.Cable
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Mail
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.SettingsInputAntenna
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mobiletracer.app.ui.canvas.TopologyCanvas
import com.mobiletracer.app.ui.console.IosTerminalPanel
import com.mobiletracer.app.ui.console.PcDesktopPanel
import com.mobiletracer.app.ui.dialogs.DeviceLinksDialog
import com.mobiletracer.app.ui.dialogs.LabStorageDialog
import com.mobiletracer.app.ui.dialogs.PortPickerDialog
import com.mobiletracer.app.ui.dialogs.WirelessConfigDialog
import com.mobiletracer.app.ui.inspector.PduInspectorDialog
import com.mobiletracer.app.ui.inspector.ProtocolFilterDialog
import com.mobiletracer.app.ui.inspector.SimulationControlsBar
import com.mobiletracer.app.ui.labs.GuidedLabLibraryDialog
import com.mobiletracer.app.ui.labs.LabGraderDialog
import com.mobiletracer.app.ui.physical.PhysicalRackDialog
import com.mobiletracer.app.ui.theme.MobileTracerTheme
import com.mobiletracer.app.viewmodel.DeviceNodeUi
import com.mobiletracer.app.viewmodel.TopologyViewModel
import com.mobiletracer.app.viewmodel.WorkspaceTool
import com.mobiletracer.app.viewmodel.WorkspaceUiState
import com.mobiletracer.engine.labs.BuiltInLabCatalog
import com.mobiletracer.engine.model.DeviceType
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.sim.SimulationModeController

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val viewModel: TopologyViewModel = viewModel()
            val state by viewModel.uiState.collectAsState()

            val exportLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.CreateDocument("application/octet-stream")
            ) { uri ->
                if (uri != null) viewModel.exportCurrentLabToUri(uri)
            }

            val importLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument()
            ) { uri ->
                if (uri != null) viewModel.importLabFromUri(uri)
            }

            MobileTracerTheme(darkTheme = state.darkMode) {
                MobileTracerWorkspaceScreen(
                    state = state,
                    viewModel = viewModel,
                    onExportMtr = { exportLauncher.launch("${state.labName}.mtr") },
                    onImportMtr = { importLauncher.launch(arrayOf("*/*")) }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MobileTracerWorkspaceScreen(
    state: WorkspaceUiState,
    viewModel: TopologyViewModel,
    onExportMtr: () -> Unit,
    onImportMtr: () -> Unit
) {
    var showLabDialog by remember { mutableStateOf(false) }
    var showGuidedLibraryDialog by remember { mutableStateOf(false) }
    var showLabGraderDialog by remember { mutableStateOf(false) }
    var showDeviceLinksDialog by remember { mutableStateOf(false) }
    var showProtocolFilterDialog by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }

    val selectedDevice = state.devices.firstOrNull { it.id == state.selectedDeviceId }
    val sheetDevice = state.devices.firstOrNull { it.id == state.openSheetDeviceId }
    val awaitingPortDevice = state.devices.firstOrNull { it.id == state.cableDraft.awaitingPortForDeviceId }
    val physicalRackDevice = state.devices.firstOrNull { it.id == state.physicalRackDeviceId }
    val activeGuidedLab = state.activeGuidedLabId?.let { BuiltInLabCatalog.findById(it) }

    Scaffold(
        modifier = Modifier.imePadding(),
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = state.labName,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${state.devices.size} dev • ${state.links.size} links • TX ${state.snapshot.totalFramesTransmitted}",
                            fontFamily = FontFamily.Monospace,
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    // Guided CCNA, CCNP & CCIE Mega-Lab Library button
                    IconButton(onClick = { showGuidedLibraryDialog = true }) {
                        Icon(
                            imageVector = Icons.Default.School,
                            contentDescription = "Guided CCNA, CCNP & CCIE Labs",
                            tint = if (activeGuidedLab != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    // Realtime vs Simulation Mode pill button
                    Surface(
                        onClick = viewModel::toggleSimulationMode,
                        shape = RoundedCornerShape(10.dp),
                        color = if (state.isSimulationMode) Color(0xFFD97706) else Color(0xFF059669),
                        modifier = Modifier.padding(end = 2.dp)
                    ) {
                        Text(
                            text = if (state.isSimulationMode) "SIM" else "REAL",
                            color = Color.White,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp)
                        )
                    }
                    IconButton(onClick = { showLabDialog = true }) {
                        Icon(
                            imageVector = Icons.Default.Folder,
                            contentDescription = "Save or load .mtr lab"
                        )
                    }
                    // Compact overflow menu keeps narrow mobile TopAppBars clean & uncrowded
                    Box {
                        IconButton(onClick = { showOverflowMenu = true }) {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = "Workspace display options"
                            )
                        }
                        DropdownMenu(
                            expanded = showOverflowMenu,
                            onDismissRequest = { showOverflowMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(if (state.showPortLabels) "Hide Port Labels" else "Show Port Labels") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Label,
                                        contentDescription = null,
                                        tint = if (state.showPortLabels) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                },
                                onClick = {
                                    viewModel.togglePortLabels()
                                    showOverflowMenu = false
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(if (state.snapToGrid) "Disable Snap-to-Grid" else "Enable Snap-to-Grid") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.GridOn,
                                        contentDescription = null,
                                        tint = if (state.snapToGrid) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                },
                                onClick = {
                                    viewModel.toggleSnapToGrid()
                                    showOverflowMenu = false
                                }
                            )
                            DropdownMenuItem(
                                text = { Text(if (state.darkMode) "Switch to Light Mode" else "Switch to Dark Mode") },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (state.darkMode) Icons.Default.LightMode else Icons.Default.DarkMode,
                                        contentDescription = null
                                    )
                                },
                                onClick = {
                                    viewModel.toggleTheme()
                                    showOverflowMenu = false
                                }
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (activeGuidedLab != null) {
                val pct = state.activeLabGrade?.percentComplete ?: 0
                val passed = state.activeLabGrade?.isCompleted == true
                Surface(
                    onClick = { showLabGraderDialog = true },
                    color = if (passed) Color(0xFF14532D).copy(alpha = 0.25f) else MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.FactCheck,
                                contentDescription = null,
                                tint = if (passed) Color(0xFF22C55E) else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "${activeGuidedLab.track.displayName} • $pct% Complete",
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            TextButton(
                                onClick = { viewModel.gradeActiveLab() },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Text(if (state.isGradingLab) "Grading..." else "Grade Now", fontSize = 11.sp)
                            }
                            TextButton(
                                onClick = { showLabGraderDialog = true },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
                            ) {
                                Text("Objectives", fontSize = 11.sp)
                            }
                        }
                        LinearProgressIndicator(
                            progress = { pct / 100f },
                            modifier = Modifier.fillMaxWidth(),
                            color = if (passed) Color(0xFF22C55E) else MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            if (state.statusBanner != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.primaryContainer)
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = state.statusBanner,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        fontSize = 12.sp,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    TextButton(onClick = viewModel::dismissBanner) {
                        Text("OK", fontSize = 11.sp)
                    }
                }
            }

            if (state.isSimulationMode) {
                SimulationControlsBar(
                    hops = state.simHops,
                    activeHop = state.activeSimHop,
                    activeIndex = state.activeSimIndex,
                    isAutoPlaying = state.isAutoPlayingSim,
                    visibleProtocolCount = state.visibleProtocols.size,
                    totalProtocolCount = SimulationModeController.DEFAULT_PROTOCOLS.size,
                    onStepBack = viewModel::stepSimulationBackward,
                    onTogglePlay = viewModel::toggleSimulationAutoPlay,
                    onStepForward = viewModel::stepSimulationForward,
                    onOpenFilters = { showProtocolFilterDialog = true },
                    onInspectActive = { viewModel.openPduInspector(state.activeSimHop) },
                    onClearTimeline = viewModel::clearSimulationTimeline,
                    onSelectHop = viewModel::selectSimulationHop
                )
            }

            var viewportCenterX by remember { mutableFloatStateOf(440f) }
            var viewportCenterY by remember { mutableFloatStateOf(360f) }

            val hasConsoleOpen = state.iosTerminal != null || state.pcDesktop != null
            val canvasWeight = when {
                !hasConsoleOpen -> 1f
                state.isTerminalExpanded && state.iosTerminal != null -> 0.14f
                else -> 0.45f
            }
            val consoleWeight = when {
                state.isTerminalExpanded && state.iosTerminal != null -> 0.86f
                else -> 0.55f
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(canvasWeight)
            ) {
                TopologyCanvas(
                    devices = state.devices,
                    links = state.links,
                    selectedDeviceId = state.selectedDeviceId,
                    activeTool = state.activeTool,
                    cableDraft = state.cableDraft,
                    activeSimHop = if (state.isSimulationMode) state.activeSimHop else null,
                    fitTriggerVersion = state.fitTriggerVersion,
                    showPortLabels = state.showPortLabels,
                    snapToGrid = state.snapToGrid,
                    darkMode = state.darkMode,
                    onDeviceTap = viewModel::onDeviceTapped,
                    onLinkTap = viewModel::onLinkTapped,
                    onEnvelopeTap = viewModel::openPduInspector,
                    onCanvasBackgroundTap = viewModel::onCanvasBackgroundTapped,
                    onDeviceMoved = viewModel::moveDevice,
                    onViewportCenterChanged = { cx, cy ->
                        viewportCenterX = cx
                        viewportCenterY = cy
                    }
                )

                // Floating live Cable Mode guidance pill so connecting devices on mobile is effortless
                if (state.cableDraft.sourceDeviceId != null && state.cableDraft.sourceInterface != null) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xEE065F46),
                        border = BorderStroke(1.dp, Color(0xFF34D399)),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Cable, contentDescription = null, tint = Color(0xFF6EE7B7), modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "${state.cableDraft.sourceDeviceId.value}:${state.cableDraft.sourceInterface.shortName} → Tap destination",
                                color = Color.White,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            TextButton(
                                onClick = viewModel::cancelActiveCableDraft,
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Text("Cancel", color = Color(0xFFFDE68A), fontSize = 11.sp)
                            }
                        }
                    }
                }

                if (!hasConsoleOpen && selectedDevice != null) {
                    SelectedDeviceActionBar(
                        device = selectedDevice,
                        onOpenConsole = { viewModel.openDeviceConsole(selectedDevice.id) },
                        onQuickCable = { viewModel.quickCableFromSelected(selectedDevice.id) },
                        onOpenPhysical = { viewModel.openPhysicalRack(selectedDevice.id) },
                        onTogglePower = { viewModel.toggleDevicePower(selectedDevice.id) },
                        onManageCables = { showDeviceLinksDialog = true },
                        onDelete = { viewModel.deleteDevice(selectedDevice.id) },
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 10.dp, start = 12.dp, end = 12.dp)
                    )
                }
            }

            if (state.iosTerminal != null && sheetDevice != null) {
                HorizontalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.primary)
                IosTerminalPanel(
                    state = state.iosTerminal,
                    poweredOn = sheetDevice.poweredOn,
                    allDevices = state.devices,
                    isExpanded = state.isTerminalExpanded,
                    onToggleExpand = viewModel::toggleTerminalExpanded,
                    onSwitchDevice = { targetId -> viewModel.openDeviceConsole(targetId) },
                    onInputChanged = { viewModel.updateIosInput(sheetDevice.id, it) },
                    onInsertToken = { token -> viewModel.insertIosToken(sheetDevice.id, token) },
                    onSubmitCommand = { viewModel.submitIosCommand(sheetDevice.id, it) },
                    onSubmitBatch = { lines -> viewModel.submitIosBatch(sheetDevice.id, lines) },
                    onClearOutput = { viewModel.clearIosOutput(sheetDevice.id) },
                    onTab = { viewModel.triggerIosTab(sheetDevice.id) },
                    onHelp = { viewModel.triggerIosHelp(sheetDevice.id, state.iosTerminal.inputBuffer) },
                    onPipe = { viewModel.appendIosPipeChar(sheetDevice.id) },
                    onCtrlZ = { viewModel.triggerIosCtrlZ(sheetDevice.id) },
                    onCtrlC = { viewModel.triggerIosCtrlC(sheetDevice.id) },
                    onHistoryUp = { viewModel.triggerIosHistoryUp(sheetDevice.id) },
                    onHistoryDown = { viewModel.triggerIosHistoryDown(sheetDevice.id) },
                    onTogglePower = { viewModel.toggleDevicePower(sheetDevice.id) },
                    onClose = viewModel::closeDeviceConsole,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(consoleWeight)
                )
            } else if (state.pcDesktop != null && sheetDevice != null) {
                HorizontalDivider(thickness = 2.dp, color = MaterialTheme.colorScheme.primary)
                PcDesktopPanel(
                    state = state.pcDesktop,
                    poweredOn = sheetDevice.poweredOn,
                    onApplyIpConfig = { ip, mask, gw, dns -> viewModel.applyPcIpConfig(sheetDevice.id, ip, mask, gw, dns) },
                    onRequestDhcp = { viewModel.requestPcDhcp(sheetDevice.id) },
                    onAddDnsRecord = { host, ip -> viewModel.addServerDnsRecord(sheetDevice.id, host, ip) },
                    onAddAaaUser = { user, pass, key -> viewModel.addServerAaaUser(sheetDevice.id, user, pass, key) },
                    onCmdInputChanged = { viewModel.updatePcCmdInput(sheetDevice.id, it) },
                    onSubmitCmd = { viewModel.submitPcCommand(sheetDevice.id, it) },
                    onCancelCmd = { viewModel.cancelPcCommand(sheetDevice.id) },
                    onTogglePower = { viewModel.toggleDevicePower(sheetDevice.id) },
                    onClose = viewModel::closeDeviceConsole,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(0.55f)
                )
            } else {
                BottomPaletteDock(
                    state = state,
                    onAddDevice = { type ->
                        viewModel.addDevice(type, viewportCenterX, viewportCenterY)
                    },
                    onSelectTool = viewModel::selectTool
                )
            }
        }
    }

    if (state.wirelessPanel != null) {
        WirelessConfigDialog(
            state = state.wirelessPanel,
            onAddWlan = { ssid, pass, mode -> viewModel.addWlanProfile(state.wirelessPanel.deviceId, ssid, pass, mode) },
            onJoinCapwap = { wlcId, apId -> viewModel.joinApToWlc(wlcId, apId) },
            onAssociateClient = { apId, clientId, ssid, pass -> viewModel.associateWirelessClient(apId, clientId, ssid, pass) },
            onDisassociateClient = { apId, clientId -> viewModel.disassociateWirelessClient(apId, clientId) },
            onDismiss = viewModel::closeWirelessPanel
        )
    }

    if (state.selectedLinkForInspect != null) {
        val link = state.selectedLinkForInspect
        AlertDialog(
            onDismissRequest = viewModel::dismissLinkInspector,
            title = { Text("Cable Link Details", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "${link.deviceAId.value}:${link.interfaceA.canonical} ↔ ${link.deviceBId.value}:${link.interfaceB.canonical}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text("Cable: ${link.cableType.displayName}", fontSize = 12.sp)
                    Text(
                        text = if (link.isUp) "Status: UP / UP" else "Status: DOWN (${link.failureReason ?: "admin down"})",
                        color = if (link.isUp) Color(0xFF22C55E) else Color(0xFFEF4444),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.disconnectLink(link.id) }) {
                    Text("Disconnect Cable", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissLinkInspector) {
                    Text("Close")
                }
            }
        )
    }

    if (showGuidedLibraryDialog) {
        GuidedLabLibraryDialog(
            activeLabId = state.activeGuidedLabId,
            progressMap = state.labProgressMap,
            onStartLab = { labId ->
                viewModel.loadGuidedLab(labId)
                showLabGraderDialog = true
            },
            onDismiss = { showGuidedLibraryDialog = false }
        )
    }

    if (showLabGraderDialog && activeGuidedLab != null) {
        LabGraderDialog(
            lab = activeGuidedLab,
            report = state.activeLabGrade,
            isGrading = state.isGradingLab,
            onGradeNow = { viewModel.gradeActiveLab() },
            onResetLab = viewModel::resetActiveGuidedLab,
            onDismiss = { showLabGraderDialog = false }
        )
    }

    if (awaitingPortDevice != null) {
        PortPickerDialog(
            device = awaitingPortDevice,
            onPortSelected = { port -> viewModel.onCablePortPicked(awaitingPortDevice.id, port) },
            onDismiss = viewModel::dismissCablePortPicker
        )
    }

    if (showDeviceLinksDialog && selectedDevice != null) {
        DeviceLinksDialog(
            device = selectedDevice,
            links = state.links,
            onDisconnect = viewModel::disconnectLink,
            onDismiss = { showDeviceLinksDialog = false }
        )
    }

    if (showLabDialog) {
        LabStorageDialog(
            currentLabName = state.labName,
            savedLabs = state.savedLabs,
            hasAutoSave = state.hasAutoSaveSnapshot,
            onSaveLab = viewModel::saveCurrentLab,
            onLoadLab = viewModel::loadSavedLab,
            onDeleteLab = viewModel::deleteSavedLab,
            onLoadStarter = viewModel::loadStarterTopology,
            onRestoreAutoSave = viewModel::restoreLastAutoSave,
            onNewEmptyLab = viewModel::createEmptyLab,
            onExportMtr = onExportMtr,
            onImportMtr = onImportMtr,
            onDismiss = { showLabDialog = false }
        )
    }

    if (state.inspectedHop != null) {
        PduInspectorDialog(
            hop = state.inspectedHop,
            onDismiss = viewModel::closePduInspector
        )
    }

    if (showProtocolFilterDialog) {
        ProtocolFilterDialog(
            visibleProtocols = state.visibleProtocols,
            onToggleProtocol = viewModel::toggleProtocolFilter,
            onSelectAll = { viewModel.setAllProtocolsVisible(true) },
            onClearAll = { viewModel.setAllProtocolsVisible(false) },
            onDismiss = { showProtocolFilterDialog = false }
        )
    }

    if (physicalRackDevice != null) {
        PhysicalRackDialog(
            device = physicalRackDevice,
            swapFeedback = state.hardwareSwapFeedback,
            onTogglePower = { viewModel.toggleDevicePower(physicalRackDevice.id) },
            onInstallModule = { slot, mod -> viewModel.installModuleOnDevice(physicalRackDevice.id, slot, mod) },
            onRemoveModule = { slot -> viewModel.removeModuleFromDevice(physicalRackDevice.id, slot) },
            onDismiss = viewModel::closePhysicalRack
        )
    }
}

@Composable
private fun SelectedDeviceActionBar(
    device: DeviceNodeUi,
    onOpenConsole: () -> Unit,
    onQuickCable: () -> Unit,
    onOpenPhysical: () -> Unit,
    onTogglePower: () -> Unit,
    onManageCables: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        tonalElevation = 6.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = device.hostname,
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 6.dp)
            )
            IconButton(onClick = onOpenConsole) {
                Icon(Icons.Default.Terminal, contentDescription = "Open CLI or Desktop", tint = MaterialTheme.colorScheme.primary)
            }
            IconButton(onClick = onQuickCable) {
                Icon(Icons.Default.Cable, contentDescription = "Quick Cable from ${device.hostname}", tint = Color(0xFF10B981))
            }
            IconButton(onClick = onOpenPhysical) {
                Icon(Icons.Default.Memory, contentDescription = "Physical Rack View")
            }
            IconButton(onClick = onManageCables) {
                Icon(Icons.Default.LinkOff, contentDescription = "Manage cables")
            }
            IconButton(onClick = onTogglePower) {
                Icon(
                    imageVector = Icons.Default.PowerSettingsNew,
                    contentDescription = "Toggle power",
                    tint = if (device.poweredOn) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error
                )
            }
            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = "Delete device",
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun BottomPaletteDock(
    state: WorkspaceUiState,
    onAddDevice: (DeviceType) -> Unit,
    onSelectTool: (WorkspaceTool, CableType) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 6.dp
    ) {
        Column(modifier = Modifier.padding(vertical = 8.dp)) {
            HorizontalDivider()
            Spacer(modifier = Modifier.size(6.dp))
            LazyRow(
                contentPadding = PaddingValues(horizontal = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                item {
                    FilterChip(
                        selected = state.activeTool == WorkspaceTool.SELECT_MOVE,
                        onClick = { onSelectTool(WorkspaceTool.SELECT_MOVE, state.cableDraft.cableType) },
                        label = { Text("Select") },
                        leadingIcon = { Icon(Icons.Default.TouchApp, null, modifier = Modifier.size(16.dp)) }
                    )
                }
                item {
                    FilterChip(
                        selected = state.activeTool == WorkspaceTool.SIMPLE_PDU,
                        onClick = { onSelectTool(WorkspaceTool.SIMPLE_PDU, state.cableDraft.cableType) },
                        label = { Text("Simple PDU") },
                        leadingIcon = { Icon(Icons.Default.Mail, null, modifier = Modifier.size(16.dp)) }
                    )
                }
                item {
                    DockAddButton("Router", Icons.Default.Router) { onAddDevice(DeviceType.ROUTER) }
                }
                item {
                    DockAddButton("L2 SW", Icons.Default.Hub) { onAddDevice(DeviceType.SWITCH_L2) }
                }
                item {
                    DockAddButton("L3 SW", Icons.Default.Hub) { onAddDevice(DeviceType.SWITCH_L3) }
                }
                item {
                    DockAddButton("PC", Icons.Default.Computer) { onAddDevice(DeviceType.PC) }
                }
                item {
                    DockAddButton("Server", Icons.Default.Dns) { onAddDevice(DeviceType.SERVER) }
                }
                item {
                    DockAddButton("AP", Icons.Default.Wifi) { onAddDevice(DeviceType.ACCESS_POINT) }
                }
                item {
                    DockAddButton("WLC", Icons.Default.SettingsInputAntenna) { onAddDevice(DeviceType.WLC) }
                }
                val cables = listOf(
                    "Auto Cable" to CableType.AUTO,
                    "Straight" to CableType.COPPER_STRAIGHT_THROUGH,
                    "Crossover" to CableType.COPPER_CROSSOVER,
                    "Fiber" to CableType.FIBER,
                    "Serial DCE" to CableType.SERIAL_DCE_DTE
                )
                items(cables) { (label, cableType) ->
                    val isSelected = state.activeTool == WorkspaceTool.CABLE && state.cableDraft.cableType == cableType
                    FilterChip(
                        selected = isSelected,
                        onClick = { onSelectTool(WorkspaceTool.CABLE, cableType) },
                        label = { Text(label) },
                        leadingIcon = { Icon(Icons.Default.Cable, null, modifier = Modifier.size(16.dp)) }
                    )
                }
            }
        }
    }
}

@Composable
private fun DockAddButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(modifier = Modifier.width(6.dp))
            Text("+ $label", fontSize = 12.sp, fontWeight = FontWeight.Medium)
        }
    }
}
