package com.mobiletracer.app.viewmodel

import android.app.Application
import android.net.Uri
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.mobiletracer.app.storage.AutoSaveSnapshotEntity
import com.mobiletracer.app.storage.LabFileStorage
import com.mobiletracer.app.storage.LabProgressEntity
import com.mobiletracer.app.storage.MobileTracerDatabase
import com.mobiletracer.app.storage.SavedLabInfo
import com.mobiletracer.engine.cli.PcCommandPrompt
import com.mobiletracer.engine.device.AccessPointDevice
import com.mobiletracer.engine.device.CiscoIosDevice
import com.mobiletracer.engine.device.FirewallDevice
import com.mobiletracer.engine.device.MultilayerSwitchDevice
import com.mobiletracer.engine.device.NetworkDevice
import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.ServerDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.device.WlcDevice
import com.mobiletracer.engine.diagnostics.AssistantMode
import com.mobiletracer.engine.diagnostics.CiscoConfigGeneratorValidator
import com.mobiletracer.engine.diagnostics.ConfigValidationReport
import com.mobiletracer.engine.diagnostics.DiagnosticFinding
import com.mobiletracer.engine.diagnostics.NetworkDiagnosticsEngine
import com.mobiletracer.engine.diagnostics.NetworkEngineerAssistant
import com.mobiletracer.engine.diagnostics.ProposedCliAction
import com.mobiletracer.engine.labs.BuiltInLabCatalog
import com.mobiletracer.engine.labs.LabGradeReport
import com.mobiletracer.engine.labs.LabGradingEngine
import com.mobiletracer.engine.model.CiscoHardwareModel
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.DeviceType
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.Ipv4InterfaceAddress
import com.mobiletracer.engine.model.LinkId
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.model.NetworkEventCategory
import com.mobiletracer.engine.model.NetworkEventRecord
import com.mobiletracer.engine.model.SubnetMask
import com.mobiletracer.engine.packet.DevicePipelineStage
import com.mobiletracer.engine.packet.OsiLayer
import com.mobiletracer.engine.packet.WirePacketCodec
import com.mobiletracer.engine.persistence.MtrCanvasNote
import com.mobiletracer.engine.persistence.MtrCanvasZone
import com.mobiletracer.engine.persistence.MtrLabSerializer
import com.mobiletracer.engine.physical.AdminState
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.physical.PortLedState
import com.mobiletracer.engine.sim.PacketTraceAction
import com.mobiletracer.engine.sim.PacketTraceRecord
import com.mobiletracer.engine.sim.SimMode
import com.mobiletracer.engine.sim.SimulationEngine
import com.mobiletracer.engine.sim.SimulationPacketHop
import com.mobiletracer.engine.sim.SimulationSnapshot
import com.mobiletracer.app.ui.tools.NetworkToolId
import com.mobiletracer.engine.toolkit.ArpLookupRow
import com.mobiletracer.engine.toolkit.DiagnosticsAndProtocolToolkit
import com.mobiletracer.engine.toolkit.InterfaceRangeResult
import com.mobiletracer.engine.toolkit.IpAddressingToolkit
import com.mobiletracer.engine.toolkit.IpPlanEntry
import com.mobiletracer.engine.toolkit.MacLocationRow
import com.mobiletracer.engine.toolkit.PoeDeviceLoad
import com.mobiletracer.engine.toolkit.PortCheckReport
import com.mobiletracer.engine.toolkit.SimulatedDnsReport
import com.mobiletracer.engine.toolkit.SimulatedPingReport
import com.mobiletracer.engine.toolkit.SimulatedTracerouteReport
import com.mobiletracer.engine.toolkit.TopologyResilienceReport
import com.mobiletracer.engine.toolkit.TrunkAnalysisResult
import com.mobiletracer.engine.toolkit.VlanAndCiscoConfigToolkit
import com.mobiletracer.engine.toolkit.WirelessFiberCapacityToolkit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class AppNavTab(val label: String) {
    TOPOLOGY("Topology"),
    CLI("CLI"),
    TOOLS("Tools"),
    CAPTURE("Capture"),
    ENGINEER("Engineer"),
    PROJECTS("Projects")
}

data class AssistantChatEntry(
    val id: Long,
    val isUser: Boolean,
    val text: String,
    val toolsUsed: List<String> = emptyList(),
    val proposedActions: List<ProposedCliAction> = emptyList(),
    val hasBlueprint: Boolean = false
)

data class PortOptionUi(
    val name: InterfaceName,
    val shortName: String,
    val canonicalName: String,
    val isConnected: Boolean,
    val statusString: String,
    val ledState: PortLedState
)

data class HardwareSlotUi(
    val slotIndex: Int,
    val label: String,
    val installedModule: com.mobiletracer.engine.physical.HardwareModuleType,
    val acceptedModules: List<com.mobiletracer.engine.physical.HardwareModuleType>,
    val installedInterfaces: List<String>
)

data class DeviceNodeUi(
    val id: DeviceId,
    val hostname: String,
    val deviceType: DeviceType,
    val x: Float,
    val y: Float,
    val poweredOn: Boolean,
    val primaryIpLabel: String?,
    val upPortCount: Int,
    val totalPortCount: Int,
    val ports: List<PortOptionUi>,
    val hardwareSlots: List<HardwareSlotUi> = emptyList(),
    val hardwareModelLabel: String = deviceType.modelNumber
)

data class LinkUi(
    val id: LinkId,
    val deviceAId: DeviceId,
    val interfaceA: InterfaceName,
    val ledA: PortLedState,
    val deviceBId: DeviceId,
    val interfaceB: InterfaceName,
    val ledB: PortLedState,
    val cableType: CableType,
    val isUp: Boolean,
    val failureReason: String?
)

data class IosTerminalUiState(
    val deviceId: DeviceId,
    val hostname: String,
    val prompt: String,
    val inputBuffer: String = "",
    val lines: List<String> = emptyList()
)

data class PcDesktopUiState(
    val deviceId: DeviceId,
    val hostname: String,
    val macAddress: String,
    val linkStatus: String,
    val ipv4Text: String,
    val maskText: String,
    val gatewayText: String,
    val dnsText: String = "",
    val isServer: Boolean = false,
    val dnsRecords: Map<String, String> = emptyMap(),
    val aaaUsers: Map<String, String> = emptyMap(),
    val tacacsKey: String = "",
    val ipError: String? = null,
    val ipSavedMessage: String? = null,
    val cmdInput: String = "",
    val cmdLines: List<String> = emptyList(),
    val isCmdRunning: Boolean = false
)

data class WirelessPanelUiState(
    val deviceId: DeviceId,
    val hostname: String,
    val isWlc: Boolean,
    val isLightweightMode: Boolean = false,
    val statusSummary: String = "",
    val wlans: List<com.mobiletracer.engine.device.WlanProfile> = emptyList(),
    val availableAps: List<Triple<DeviceId, String, Boolean>> = emptyList(),
    val availableWlcs: List<Pair<DeviceId, String>> = emptyList(),
    val associatedClients: List<Pair<DeviceId, String>> = emptyList(),
    val availableClients: List<Pair<DeviceId, String>> = emptyList(),
    val feedback: String? = null
)

enum class WorkspaceTool {
    SELECT_MOVE,
    CABLE,
    SIMPLE_PDU
}

data class CableDraftState(
    val cableType: CableType = CableType.AUTO,
    val sourceDeviceId: DeviceId? = null,
    val sourceInterface: InterfaceName? = null,
    val awaitingPortForDeviceId: DeviceId? = null,
    val returnToSelectAfterCable: Boolean = false
)

data class WorkspaceUiState(
    val activeNavTab: AppNavTab = AppNavTab.TOPOLOGY,
    val activeNetworkToolId: NetworkToolId? = null,
    val favoriteTools: Set<NetworkToolId> = setOf(
        NetworkToolId.IPV4_SUBNET,
        NetworkToolId.VLSM_ALLOCATOR,
        NetworkToolId.TRUNK_ANALYZER,
        NetworkToolId.SIM_PING
    ),
    val recentTools: List<NetworkToolId> = emptyList(),
    val labName: String = "Starter Campus LAN",
    val snapshot: SimulationSnapshot = SimulationSnapshot(mode = SimMode.REALTIME),
    val devices: List<DeviceNodeUi> = emptyList(),
    val links: List<LinkUi> = emptyList(),
    val canvasZones: List<MtrCanvasZone> = emptyList(),
    val canvasNotes: List<MtrCanvasNote> = emptyList(),
    val selectedDeviceId: DeviceId? = null,
    val selectedLinkForInspect: LinkUi? = null,
    val propertiesDeviceId: DeviceId? = null,
    val fitTriggerVersion: Int = 0,
    val openSheetDeviceId: DeviceId? = null,
    val openTerminalTabs: List<DeviceId> = emptyList(),
    val isTerminalExpanded: Boolean = false,
    val activeTool: WorkspaceTool = WorkspaceTool.SELECT_MOVE,
    val cableDraft: CableDraftState = CableDraftState(),
    val pduSourceDeviceId: DeviceId? = null,
    val isSimulationMode: Boolean = false,
    val isAutoPlayingSim: Boolean = false,
    val simSpeedMultiplier: Float = 1f,
    val simHops: List<SimulationPacketHop> = emptyList(),
    val activeSimHop: SimulationPacketHop? = null,
    val activeSimIndex: Int = -1,
    val visibleProtocols: Set<String> = com.mobiletracer.engine.sim.SimulationModeController.DEFAULT_PROTOCOLS,
    val inspectedHop: SimulationPacketHop? = null,
    val physicalRackDeviceId: DeviceId? = null,
    val hardwareSwapFeedback: String? = null,
    val showPortLabels: Boolean = true,
    val snapToGrid: Boolean = true,
    val darkMode: Boolean = true,
    val iosTerminal: IosTerminalUiState? = null,
    val pcDesktop: PcDesktopUiState? = null,
    val wirelessPanel: WirelessPanelUiState? = null,
    val capturedTraces: List<PacketTraceRecord> = emptyList(),
    val networkEvents: List<NetworkEventRecord> = emptyList(),
    val diagnosticFindings: List<DiagnosticFinding> = emptyList(),
    val assistantMode: AssistantMode = AssistantMode.ADVISORY,
    val assistantChat: List<AssistantChatEntry> = emptyList(),
    val configValidationReport: ConfigValidationReport? = null,
    val savedLabs: List<SavedLabInfo> = emptyList(),
    val hasAutoSaveSnapshot: Boolean = false,
    val activeGuidedLabId: String? = null,
    val activeLabGrade: LabGradeReport? = null,
    val labProgressMap: Map<String, LabProgressEntity> = emptyMap(),
    val isGradingLab: Boolean = false,
    val statusBanner: String? = null
)

/**
 * Primary MVVM ViewModel coordinating the 60fps Compose Topology Canvas,
 * slide-up Cisco IOS Terminal, PC Desktop Tools, Guided CCNA/CCNP Auto-Grader,
 * Room DB progress/auto-save, and `.mtr` lab persistence.
 *
 * All discrete-event engine execution stays strictly off the main thread on [Dispatchers.Default].
 */
class TopologyViewModel(application: Application) : AndroidViewModel(application) {

    private val storage = LabFileStorage(application.applicationContext)
    private val database = MobileTracerDatabase.getInstance(application.applicationContext)
    private val labProgressDao = database.labProgressDao()
    private val macGenerator = MacAddressGenerator(oui = 0x000C_29L, initialNic = 0x0020_01L)

    private var engine: SimulationEngine = SimulationEngine(initialMode = SimMode.REALTIME)
    private var simController: com.mobiletracer.engine.sim.SimulationModeController =
        com.mobiletracer.engine.sim.SimulationModeController(engine)
    private var snapshotCollectorJob: Job? = null
    private var simAutoPlayJob: Job? = null

    private val iosScrollbacks = mutableMapOf<DeviceId, MutableList<String>>()
    private val iosInputBuffers = mutableMapOf<DeviceId, String>()
    private val pcPrompts = mutableMapOf<DeviceId, PcCommandPrompt>()
    private val pcScrollbacks = mutableMapOf<DeviceId, MutableList<String>>()
    private val pcCmdInputs = mutableMapOf<DeviceId, String>()
    private val pcCmdRunning = mutableMapOf<DeviceId, Boolean>()

    private val _uiState = MutableStateFlow(WorkspaceUiState())
    val uiState: StateFlow<WorkspaceUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val autoSnap = labProgressDao.getLatestAutoSnapshot()
            _uiState.update { it.copy(hasAutoSaveSnapshot = autoSnap != null) }
            labProgressDao.observeAllProgress().collect { list ->
                _uiState.update { it.copy(labProgressMap = list.associateBy { e -> e.labId }) }
            }
        }
        loadStarterTopology()
        refreshSavedLabsList()
    }

    fun loadGuidedLab(labId: String) {
        val lab = BuiltInLabCatalog.findById(labId) ?: return
        viewModelScope.launch(Dispatchers.Default) {
            val fresh = lab.buildInitialTopology()
            fresh.setMode(SimMode.REALTIME)
            attachNewEngine(
                newEngine = fresh,
                labName = "Lab #${lab.number.toString().padStart(2, '0')}: ${lab.title}",
                banner = "Loaded ${lab.track.displayName} Lab #${lab.number}: ${lab.title}",
                guidedLabId = lab.id
            )
            // Record lab opened in Room DB
            viewModelScope.launch(Dispatchers.IO) {
                val existing = labProgressDao.getProgress(lab.id)
                val now = System.currentTimeMillis()
                labProgressDao.upsertProgress(
                    LabProgressEntity(
                        labId = lab.id,
                        bestPercent = existing?.bestPercent ?: 0,
                        isCompleted = existing?.isCompleted ?: false,
                        attempts = (existing?.attempts ?: 0) + 1,
                        lastOpenedMs = now,
                        completedAtMs = existing?.completedAtMs
                    )
                )
            }
            gradeActiveLab(silent = true)
        }
    }

    fun resetActiveGuidedLab() {
        val labId = _uiState.value.activeGuidedLabId ?: return
        loadGuidedLab(labId)
    }

    fun gradeActiveLab(silent: Boolean = false) {
        val labId = _uiState.value.activeGuidedLabId ?: return
        val lab = BuiltInLabCatalog.findById(labId) ?: return
        viewModelScope.launch(Dispatchers.Default) {
            _uiState.update { it.copy(isGradingLab = true) }
            val report = LabGradingEngine.grade(lab, engine)
            publishTopologyState()
            _uiState.update { state ->
                state.copy(
                    activeLabGrade = report,
                    isGradingLab = false,
                    statusBanner = if (silent) {
                        state.statusBanner
                    } else if (report.isCompleted) {
                        "Lab #${lab.number} PASSED! 100% (${report.earnedPoints}/${report.totalPoints} pts)"
                    } else {
                        "Graded Lab #${lab.number}: ${report.percentComplete}% (${report.earnedPoints}/${report.totalPoints} pts)"
                    }
                )
            }
            // Persist progress + auto-save snapshot in Room DB
            viewModelScope.launch(Dispatchers.IO) {
                val now = System.currentTimeMillis()
                val existing = labProgressDao.getProgress(lab.id)
                val best = maxOf(existing?.bestPercent ?: 0, report.percentComplete)
                val done = (existing?.isCompleted == true) || report.isCompleted
                labProgressDao.upsertProgress(
                    LabProgressEntity(
                        labId = lab.id,
                        bestPercent = best,
                        isCompleted = done,
                        attempts = (existing?.attempts ?: 0) + if (silent) 0 else 1,
                        lastOpenedMs = now,
                        completedAtMs = existing?.completedAtMs ?: if (report.isCompleted) now else null
                    )
                )
                runCatching {
                    val snapState = _uiState.value
                    val doc = MtrLabSerializer.captureFromEngine(
                        engine = engine,
                        labName = snapState.labName,
                        zones = snapState.canvasZones,
                        notes = snapState.canvasNotes
                    )
                    val b64 = Base64.encodeToString(MtrLabSerializer.encodeToMtrBytes(doc), Base64.NO_WRAP)
                    labProgressDao.saveAutoSnapshot(
                        AutoSaveSnapshotEntity(
                            slotId = "latest",
                            labId = lab.id,
                            labName = snapState.labName,
                            savedAtMs = now,
                            mtrBase64 = b64
                        )
                    )
                    _uiState.update { it.copy(hasAutoSaveSnapshot = true) }
                }
            }
        }
    }

    fun restoreLastAutoSave() {
        viewModelScope.launch(Dispatchers.IO) {
            val snap = labProgressDao.getLatestAutoSnapshot()
            if (snap == null) {
                _uiState.update { it.copy(statusBanner = "No auto-save snapshot available yet.") }
                return@launch
            }
            runCatching {
                val bytes = Base64.decode(snap.mtrBase64, Base64.DEFAULT)
                val doc = MtrLabSerializer.decodeFromMtrBytes(bytes)
                doc to MtrLabSerializer.restoreIntoEngine(doc, initialMode = SimMode.REALTIME)
            }.fold(
                onSuccess = { (doc, restored) ->
                    attachNewEngine(
                        newEngine = restored,
                        labName = snap.labName,
                        banner = "Restored auto-save snapshot '${snap.labName}'",
                        guidedLabId = snap.labId,
                        zones = doc.zones,
                        notes = doc.notes
                    )
                },
                onFailure = { err ->
                    _uiState.update { it.copy(statusBanner = "Failed to restore auto-save: ${err.message}") }
                }
            )
        }
    }

    fun loadStarterTopology() {
        viewModelScope.launch(Dispatchers.Default) {
            val fresh = SimulationEngine(initialMode = SimMode.REALTIME)
            val r1 = RouterDevice(
                id = DeviceId("R1"),
                hostname = "R1",
                macGenerator = macGenerator,
                canvasX = 440f,
                canvasY = 160f
            )
            val sw1 = SwitchDevice(
                id = DeviceId("SW1"),
                hostname = "SW1",
                macGenerator = macGenerator,
                canvasX = 440f,
                canvasY = 360f
            )
            val pc1 = PcDevice(
                id = DeviceId("PC1"),
                hostname = "PC1",
                macGenerator = macGenerator,
                canvasX = 240f,
                canvasY = 560f
            ).apply {
                configureIpv4("192.168.1.10", "255.255.255.0", gateway = "192.168.1.1")
            }
            val pc2 = PcDevice(
                id = DeviceId("PC2"),
                hostname = "PC2",
                macGenerator = macGenerator,
                canvasX = 640f,
                canvasY = 560f
            ).apply {
                configureIpv4("192.168.1.20", "255.255.255.0", gateway = "192.168.1.1")
            }

            fresh.topology.addDevice(r1)
            fresh.topology.addDevice(sw1)
            fresh.topology.addDevice(pc1)
            fresh.topology.addDevice(pc2)

            fresh.topology.connect(
                r1.id, InterfaceName.gigabitEthernet(0, 0),
                sw1.id, InterfaceName.gigabitEthernet(0, 1),
                CableType.COPPER_STRAIGHT_THROUGH,
                propagationDelayMs = 2L
            )
            fresh.topology.connect(
                pc1.id, pc1.nicName,
                sw1.id, InterfaceName.fastEthernet(0, 1),
                CableType.COPPER_STRAIGHT_THROUGH,
                propagationDelayMs = 2L
            )
            fresh.topology.connect(
                pc2.id, pc2.nicName,
                sw1.id, InterfaceName.fastEthernet(0, 2),
                CableType.COPPER_STRAIGHT_THROUGH,
                propagationDelayMs = 2L
            )

            attachNewEngine(
                newEngine = fresh,
                labName = "Starter Campus LAN",
                banner = "Loaded Starter Campus LAN — tap the graduation cap icon for 26 CCNA, CCNP & CCIE Mega-Labs!"
            )
        }
    }

    fun createEmptyLab(labName: String = "Untitled Lab") {
        viewModelScope.launch(Dispatchers.Default) {
            attachNewEngine(
                newEngine = SimulationEngine(initialMode = SimMode.REALTIME),
                labName = labName,
                banner = "Created empty lab '$labName'."
            )
        }
    }

    private fun attachNewEngine(
        newEngine: SimulationEngine,
        labName: String,
        banner: String?,
        guidedLabId: String? = null,
        zones: List<MtrCanvasZone> = emptyList(),
        notes: List<MtrCanvasNote> = emptyList()
    ) {
        engine.stopRealtimeLoop()
        snapshotCollectorJob?.cancel()
        simAutoPlayJob?.cancel()

        iosScrollbacks.clear()
        iosInputBuffers.clear()
        pcPrompts.clear()
        pcScrollbacks.clear()
        pcCmdInputs.clear()
        pcCmdRunning.clear()

        engine = newEngine
        simController = com.mobiletracer.engine.sim.SimulationModeController(engine)
        engine.startRealtimeLoop(scope = viewModelScope, tickIntervalMs = 20L)

        _uiState.update { current ->
            current.copy(
                labName = labName,
                activeGuidedLabId = guidedLabId,
                activeLabGrade = null,
                canvasZones = zones,
                canvasNotes = notes,
                selectedDeviceId = null,
                selectedLinkForInspect = null,
                propertiesDeviceId = null,
                fitTriggerVersion = current.fitTriggerVersion + 1,
                openSheetDeviceId = null,
                openTerminalTabs = emptyList(),
                isTerminalExpanded = false,
                activeTool = WorkspaceTool.SELECT_MOVE,
                cableDraft = CableDraftState(),
                pduSourceDeviceId = null,
                isSimulationMode = false,
                isAutoPlayingSim = false,
                simHops = emptyList(),
                activeSimHop = null,
                activeSimIndex = -1,
                inspectedHop = null,
                physicalRackDeviceId = null,
                hardwareSwapFeedback = null,
                iosTerminal = null,
                pcDesktop = null,
                wirelessPanel = null,
                capturedTraces = engine.traceHistory.toList(),
                networkEvents = engine.networkEvents.toList(),
                diagnosticFindings = emptyList(),
                configValidationReport = null,
                statusBanner = banner
            )
        }
        publishTopologyState()

        snapshotCollectorJob = viewModelScope.launch(Dispatchers.Default) {
            engine.snapshot.collect { snap ->
                _uiState.update { it.copy(snapshot = snap) }
            }
        }
    }

    fun selectNavTab(tab: AppNavTab) {
        _uiState.update { it.copy(activeNavTab = tab) }
        when (tab) {
            AppNavTab.CLI -> {
                val cur = _uiState.value
                if (cur.openSheetDeviceId == null) {
                    val target = cur.openTerminalTabs.firstOrNull()
                        ?: cur.devices.firstOrNull {
                            it.deviceType == DeviceType.ROUTER ||
                                it.deviceType == DeviceType.SWITCH_L2 ||
                                it.deviceType == DeviceType.SWITCH_L3 ||
                                it.deviceType == DeviceType.FIREWALL
                        }?.id
                        ?: cur.devices.firstOrNull()?.id
                    if (target != null) openDeviceConsole(target)
                }
            }
            AppNavTab.CAPTURE -> refreshCaptureAndEvents()
            AppNavTab.ENGINEER -> {
                if (_uiState.value.diagnosticFindings.isEmpty()) {
                    runNetworkDiagnostics()
                }
            }
            else -> Unit
        }
    }

    fun addDevice(type: DeviceType, worldX: Float, worldY: Float) {
        val defaultModel = when (type) {
            DeviceType.ROUTER -> CiscoHardwareModel.ISR_4321
            DeviceType.SWITCH_L2 -> CiscoHardwareModel.CATALYST_2960X
            DeviceType.SWITCH_L3 -> CiscoHardwareModel.CATALYST_9300
            DeviceType.FIREWALL -> CiscoHardwareModel.ASA_5506X
            else -> null
        }
        if (defaultModel != null) {
            addCiscoHardwareDevice(defaultModel, worldX, worldY)
            return
        }
        viewModelScope.launch(Dispatchers.Default) {
            engine.withEngineLock {
                val (targetX, targetY) = findNonCollidingSpot(worldX, worldY)
                val prefix = when (type) {
                    DeviceType.SERVER -> "SRV"
                    DeviceType.ACCESS_POINT -> "AP"
                    DeviceType.WLC -> "WLC"
                    else -> "PC"
                }
                val id = nextUniqueDeviceId(prefix)
                val device: NetworkDevice = when (type) {
                    DeviceType.SERVER -> ServerDevice(id, hostname = id.value, macGenerator = macGenerator, canvasX = targetX, canvasY = targetY)
                    DeviceType.ACCESS_POINT -> AccessPointDevice(id, hostname = id.value, macGenerator = macGenerator, canvasX = targetX, canvasY = targetY)
                    DeviceType.WLC -> WlcDevice(id, hostname = id.value, macGenerator = macGenerator, canvasX = targetX, canvasY = targetY)
                    else -> PcDevice(id, hostname = id.value, macGenerator = macGenerator, canvasX = targetX, canvasY = targetY)
                }
                engine.topology.addDevice(device)
                _uiState.update {
                    it.copy(
                        selectedDeviceId = id,
                        statusBanner = "Added ${type.displayName} ${id.value} — drag to position or tap Cable/CLI below"
                    )
                }
                publishTopologyState()
            }
        }
    }

    fun addCiscoHardwareDevice(model: CiscoHardwareModel, worldX: Float, worldY: Float) {
        viewModelScope.launch(Dispatchers.Default) {
            engine.withEngineLock {
                val (targetX, targetY) = findNonCollidingSpot(worldX, worldY)
                val prefix = when (model) {
                    CiscoHardwareModel.ISR_2911, CiscoHardwareModel.ISR_4321 -> "R"
                    CiscoHardwareModel.ASA_5506X -> "ASA"
                    CiscoHardwareModel.CATALYST_9300, CiscoHardwareModel.CATALYST_9200L, CiscoHardwareModel.CATALYST_3650 -> "MLS"
                    CiscoHardwareModel.CATALYST_2960, CiscoHardwareModel.CATALYST_2960X -> "SW"
                    CiscoHardwareModel.WLC_3504 -> "WLC"
                    CiscoHardwareModel.AIRONET_2800 -> "AP"
                }
                val id = nextUniqueDeviceId(prefix)
                val device: NetworkDevice = when (model) {
                    CiscoHardwareModel.ISR_2911 -> RouterDevice(id, hostname = id.value, macGenerator = macGenerator, canvasX = targetX, canvasY = targetY, hardwareModelOverride = model)
                    CiscoHardwareModel.ISR_4321 -> RouterDevice(id, hostname = id.value, gigabitPorts = 2, macGenerator = macGenerator, canvasX = targetX, canvasY = targetY, hardwareModelOverride = model)
                    CiscoHardwareModel.ASA_5506X -> FirewallDevice(id, hostname = id.value, macGenerator = macGenerator, canvasX = targetX, canvasY = targetY)
                    CiscoHardwareModel.CATALYST_2960 -> SwitchDevice(id, hostname = id.value, macGenerator = macGenerator, canvasX = targetX, canvasY = targetY, hardwareModel = model)
                    CiscoHardwareModel.CATALYST_2960X -> SwitchDevice(id, hostname = id.value, fastEthernetPorts = 12, macGenerator = macGenerator, canvasX = targetX, canvasY = targetY, hardwareModel = model)
                    CiscoHardwareModel.CATALYST_9200L -> MultilayerSwitchDevice(id, hostname = id.value, fastEthernetPorts = 12, macGenerator = macGenerator, canvasX = targetX, canvasY = targetY, hardwareModel = model)
                    CiscoHardwareModel.CATALYST_9300 -> MultilayerSwitchDevice(id, hostname = id.value, fastEthernetPorts = 12, macGenerator = macGenerator, canvasX = targetX, canvasY = targetY, hardwareModel = model)
                    CiscoHardwareModel.CATALYST_3650 -> MultilayerSwitchDevice(id, hostname = id.value, macGenerator = macGenerator, canvasX = targetX, canvasY = targetY, hardwareModel = model)
                    CiscoHardwareModel.WLC_3504 -> WlcDevice(id, hostname = id.value, macGenerator = macGenerator, canvasX = targetX, canvasY = targetY)
                    CiscoHardwareModel.AIRONET_2800 -> AccessPointDevice(id, hostname = id.value, macGenerator = macGenerator, canvasX = targetX, canvasY = targetY)
                }
                engine.topology.addDevice(device)
                engine.recordEvent(
                    deviceId = id,
                    category = NetworkEventCategory.SYSTEM,
                    title = "Device Deployed",
                    detail = "Deployed ${model.displayName} (${model.osFamily} ${model.iosVersion}) as ${id.value}"
                )
                _uiState.update {
                    it.copy(
                        selectedDeviceId = id,
                        statusBanner = "Added ${model.displayName} (${id.value}) — ${model.osFamily} ${model.iosVersion}"
                    )
                }
                publishTopologyState()
            }
        }
    }

    private fun nextUniqueDeviceId(prefix: String): DeviceId {
        var idx = 1
        while (engine.topology.getDevice(DeviceId("$prefix$idx")) != null) {
            idx++
        }
        return DeviceId("$prefix$idx")
    }

    private fun findNonCollidingSpot(worldX: Float, worldY: Float): Pair<Float, Float> {
        val offsets = listOf(
            0f to 0f, 120f to 0f, -120f to 0f, 0f to 120f, 0f to -120f,
            120f to 120f, -120f to 120f, 120f to -120f, -120f to -120f,
            240f to 0f, 0f to 240f
        )
        for ((dx, dy) in offsets) {
            val cx = snapCoordinate(worldX + dx)
            val cy = snapCoordinate(worldY + dy)
            val collides = engine.topology.devices.values.any { dev ->
                kotlin.math.hypot(dev.canvasX - cx, dev.canvasY - cy) < 76f
            }
            if (!collides) return cx to cy
        }
        return snapCoordinate(worldX) to snapCoordinate(worldY)
    }

    fun addCanvasZone(label: String, worldX: Float, worldY: Float, colorHex: Long = 0xFF1D4ED8L) {
        val clean = label.trim().ifEmpty { "Logical Zone" }
        val zone = MtrCanvasZone(
            id = "zone-${System.currentTimeMillis()}",
            label = clean,
            x = snapCoordinate(worldX - 160f),
            y = snapCoordinate(worldY - 110f),
            width = 320f,
            height = 220f,
            colorHex = colorHex
        )
        _uiState.update {
            it.copy(
                canvasZones = it.canvasZones + zone,
                statusBanner = "Added logical zone '$clean'"
            )
        }
    }

    fun clearCanvasZones() {
        _uiState.update { it.copy(canvasZones = emptyList(), statusBanner = "Cleared logical zones") }
    }

    fun addCanvasNote(text: String, worldX: Float, worldY: Float) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val note = MtrCanvasNote(
            id = "note-${System.currentTimeMillis()}",
            text = clean,
            x = snapCoordinate(worldX - 80f),
            y = snapCoordinate(worldY - 24f)
        )
        _uiState.update {
            it.copy(
                canvasNotes = it.canvasNotes + note,
                statusBanner = "Pinned topology note"
            )
        }
    }

    fun clearCanvasNotes() {
        _uiState.update { it.copy(canvasNotes = emptyList(), statusBanner = "Cleared topology notes") }
    }

    fun openDeviceProperties(deviceId: DeviceId) {
        _uiState.update { it.copy(propertiesDeviceId = deviceId) }
    }

    fun closeDeviceProperties() {
        _uiState.update { it.copy(propertiesDeviceId = null) }
    }

    fun renameDevice(deviceId: DeviceId, newName: String) {
        val clean = newName.trim().replace(" ", "-")
        if (clean.isEmpty()) return
        viewModelScope.launch(Dispatchers.Default) {
            engine.withEngineLock {
                val device = engine.topology.getDevice(deviceId) ?: return@withEngineLock
                device.hostname = clean
                if (device is CiscoIosDevice) {
                    refreshOpenTerminal(device)
                } else if (device is PcDevice) {
                    refreshOpenPcDesktop(device)
                }
                engine.recordEvent(
                    deviceId = deviceId,
                    category = NetworkEventCategory.SYSTEM,
                    title = "Hostname Updated",
                    detail = "Renamed ${deviceId.value} hostname to '$clean'"
                )
                _uiState.update { it.copy(statusBanner = "Renamed ${deviceId.value} to '$clean'") }
                publishTopologyState()
            }
        }
    }

    fun toggleInterfaceAdmin(deviceId: DeviceId, ifaceName: InterfaceName) {
        viewModelScope.launch(Dispatchers.Default) {
            engine.withEngineLock {
                val device = engine.topology.getDevice(deviceId) ?: return@withEngineLock
                val iface = device.getInterface(ifaceName) ?: return@withEngineLock
                val turningUp = iface.adminState == AdminState.ADMIN_DOWN
                if (turningUp) device.noShutdownInterface(ifaceName) else device.shutdownInterface(ifaceName)
                engine.recordEvent(
                    deviceId = deviceId,
                    category = NetworkEventCategory.LINK_STATE,
                    title = if (turningUp) "Interface Enabled" else "Interface Shutdown",
                    detail = "${ifaceName.shortName} set to ${if (turningUp) "no shutdown (UP)" else "shutdown (ADMIN DOWN)"}",
                    interfaceName = ifaceName
                )
                publishTopologyState()
            }
        }
    }

    fun moveDevice(deviceId: DeviceId, newWorldX: Float, newWorldY: Float, snap: Boolean) {
        val device = engine.topology.getDevice(deviceId) ?: return
        device.canvasX = if (snap) snapCoordinate(newWorldX) else newWorldX
        device.canvasY = if (snap) snapCoordinate(newWorldY) else newWorldY
        publishTopologyState()
    }

    fun deleteDevice(deviceId: DeviceId) {
        viewModelScope.launch(Dispatchers.Default) {
            engine.withEngineLock {
                engine.topology.removeDevice(deviceId)
                iosScrollbacks.remove(deviceId)
                iosInputBuffers.remove(deviceId)
                pcPrompts.remove(deviceId)
                pcScrollbacks.remove(deviceId)
                _uiState.update { state ->
                    val clearSelection = state.selectedDeviceId == deviceId
                    val clearSheet = state.openSheetDeviceId == deviceId
                    state.copy(
                        selectedDeviceId = if (clearSelection) null else state.selectedDeviceId,
                        propertiesDeviceId = if (state.propertiesDeviceId == deviceId) null else state.propertiesDeviceId,
                        openSheetDeviceId = if (clearSheet) null else state.openSheetDeviceId,
                        openTerminalTabs = state.openTerminalTabs.filterNot { it == deviceId },
                        iosTerminal = if (clearSheet) null else state.iosTerminal,
                        pcDesktop = if (clearSheet) null else state.pcDesktop,
                        statusBanner = "Removed device ${deviceId.value}"
                    )
                }
                publishTopologyState()
            }
        }
    }

    fun disconnectLink(linkId: LinkId) {
        viewModelScope.launch(Dispatchers.Default) {
            engine.withEngineLock {
                engine.topology.disconnect(linkId)
                _uiState.update {
                    it.copy(
                        selectedLinkForInspect = null,
                        statusBanner = "Disconnected cable ${linkId.value}"
                    )
                }
                publishTopologyState()
            }
        }
    }

    fun onLinkTapped(link: LinkUi) {
        _uiState.update { it.copy(selectedLinkForInspect = link) }
    }

    fun dismissLinkInspector() {
        _uiState.update { it.copy(selectedLinkForInspect = null) }
    }

    fun quickCableFromSelected(deviceId: DeviceId) {
        _uiState.update {
            it.copy(
                activeTool = WorkspaceTool.CABLE,
                cableDraft = CableDraftState(
                    cableType = CableType.AUTO,
                    returnToSelectAfterCable = true
                )
            )
        }
        handleCableDeviceTap(deviceId)
    }

    fun cancelActiveCableDraft() {
        _uiState.update {
            it.copy(
                activeTool = WorkspaceTool.SELECT_MOVE,
                cableDraft = CableDraftState(cableType = it.cableDraft.cableType),
                statusBanner = null
            )
        }
    }

    fun toggleDevicePower(deviceId: DeviceId) {
        viewModelScope.launch(Dispatchers.Default) {
            engine.withEngineLock {
                val device = engine.topology.getDevice(deviceId) ?: return@withEngineLock
                if (device.poweredOn) device.powerOff() else device.powerOn()
                _uiState.update {
                    it.copy(statusBanner = "${device.hostname} powered ${if (device.poweredOn) "ON" else "OFF"}")
                }
                publishTopologyState()
            }
        }
    }

    fun selectTool(tool: WorkspaceTool, cableType: CableType = _uiState.value.cableDraft.cableType) {
        _uiState.update {
            it.copy(
                activeTool = tool,
                cableDraft = CableDraftState(cableType = cableType),
                statusBanner = if (tool == WorkspaceTool.CABLE) {
                    "Cable mode (${cableType.displayName}): tap first device"
                } else {
                    null
                }
            )
        }
    }

    fun onDeviceTapped(deviceId: DeviceId) {
        val state = _uiState.value
        if (state.activeTool == WorkspaceTool.CABLE) {
            handleCableDeviceTap(deviceId)
            return
        }
        if (state.activeTool == WorkspaceTool.SIMPLE_PDU) {
            handleSimplePduDeviceTap(deviceId)
            return
        }
        // 1st tap selects the device and surfaces SelectedDeviceActionBar (CLI, Cable, Rack, Power, Delete).
        // 2nd tap on the already-selected device (or if a console is already open) immediately opens its console!
        if (state.selectedDeviceId == deviceId || state.openSheetDeviceId != null) {
            openDeviceConsole(deviceId)
        } else {
            _uiState.update { it.copy(selectedDeviceId = deviceId) }
        }
    }

    private fun handleSimplePduDeviceTap(deviceId: DeviceId) {
        val sourceId = _uiState.value.pduSourceDeviceId
        if (sourceId == null) {
            val dev = engine.topology.getDevice(deviceId)
            if (dev !is PcDevice && dev !is RouterDevice && dev !is com.mobiletracer.engine.device.MultilayerSwitchDevice) {
                _uiState.update { it.copy(statusBanner = "Select an IP-capable source device (PC, Router, or L3 Switch).") }
                return
            }
            _uiState.update {
                it.copy(
                    pduSourceDeviceId = deviceId,
                    statusBanner = "PDU Source: ${dev.hostname}. Now tap the destination device."
                )
            }
            return
        }
        if (sourceId == deviceId) {
            _uiState.update { it.copy(pduSourceDeviceId = null, statusBanner = "Cancelled Simple PDU selection.") }
            return
        }

        viewModelScope.launch(Dispatchers.Default) {
            val src = engine.topology.getDevice(sourceId)
            val dst = engine.topology.getDevice(deviceId)
            val targetIp = when (dst) {
                is PcDevice -> dst.ipv4Address?.address
                else -> dst?.interfaces?.values?.firstOrNull { it.ipAddress != null }?.ipAddress?.address
            }
            if (src == null || dst == null || targetIp == null) {
                _uiState.update {
                    it.copy(
                        pduSourceDeviceId = null,
                        statusBanner = "Destination ${dst?.hostname ?: ""} has no IPv4 address configured."
                    )
                }
                return@launch
            }
            when (src) {
                is PcDevice -> src.startPing(targetIp, count = 1, timeoutMs = 2_000L)
                is RouterDevice -> src.startPing(targetIp, count = 1, timeoutMs = 2_000L)
                is com.mobiletracer.engine.device.MultilayerSwitchDevice -> src.startPing(targetIp, count = 1, timeoutMs = 2_000L)
            }
            _uiState.update {
                it.copy(
                    pduSourceDeviceId = null,
                    statusBanner = "Injected ICMP Echo PDU: ${src.hostname} → ${dst.hostname} ($targetIp)"
                )
            }
            if (_uiState.value.isSimulationMode) {
                simController.stepForward()
                publishSimulationState()
            }
            publishTopologyState()
        }
    }

    fun onCanvasBackgroundTapped() {
        _uiState.update {
            it.copy(
                selectedDeviceId = null,
                cableDraft = if (it.activeTool == WorkspaceTool.CABLE) {
                    CableDraftState(cableType = it.cableDraft.cableType)
                } else {
                    it.cableDraft
                }
            )
        }
    }

    private fun handleCableDeviceTap(deviceId: DeviceId) {
        val draft = _uiState.value.cableDraft
        val device = engine.topology.getDevice(deviceId) ?: return
        val freePorts = device.interfaces.values.filter { it.connectedLinkId == null }
        if (freePorts.isEmpty()) {
            _uiState.update { it.copy(statusBanner = "${device.hostname} has no available free ports.") }
            return
        }

        // AUTO cable picks first free port automatically for ultra-fast mobile cabling
        if (draft.cableType == CableType.AUTO) {
            val chosenPort = freePorts.first().name
            completeCablePortSelection(deviceId, chosenPort)
            return
        }

        // Explicit cable types let the user pick the exact port via a clean port picker sheet
        if (freePorts.size == 1) {
            completeCablePortSelection(deviceId, freePorts.first().name)
        } else {
            _uiState.update {
                it.copy(cableDraft = draft.copy(awaitingPortForDeviceId = deviceId))
            }
        }
    }

    fun onCablePortPicked(deviceId: DeviceId, interfaceName: InterfaceName) {
        completeCablePortSelection(deviceId, interfaceName)
    }

    fun dismissCablePortPicker() {
        _uiState.update { it.copy(cableDraft = it.cableDraft.copy(awaitingPortForDeviceId = null)) }
    }

    private fun completeCablePortSelection(deviceId: DeviceId, interfaceName: InterfaceName) {
        val draft = _uiState.value.cableDraft
        if (draft.sourceDeviceId == null || draft.sourceInterface == null) {
            _uiState.update {
                it.copy(
                    cableDraft = draft.copy(
                        sourceDeviceId = deviceId,
                        sourceInterface = interfaceName,
                        awaitingPortForDeviceId = null
                    ),
                    statusBanner = "Selected ${deviceId.value}:${interfaceName.shortName}. Tap destination device."
                )
            }
            return
        }

        if (draft.sourceDeviceId == deviceId && draft.sourceInterface == interfaceName) {
            _uiState.update {
                it.copy(
                    cableDraft = CableDraftState(cableType = draft.cableType),
                    statusBanner = "Cannot connect an interface to itself."
                )
            }
            return
        }

        viewModelScope.launch(Dispatchers.Default) {
            val result = runCatching {
                engine.topology.connect(
                    deviceAId = draft.sourceDeviceId,
                    interfaceA = draft.sourceInterface,
                    deviceBId = deviceId,
                    interfaceB = interfaceName,
                    cableType = draft.cableType,
                    propagationDelayMs = 2L
                )
            }
            val msg = result.fold(
                onSuccess = { link ->
                    val status = if (link.isUp) "UP" else "DOWN (${link.lastFailureReason ?: "admin down"})"
                    "Connected ${draft.sourceDeviceId.value}:${draft.sourceInterface.shortName} ↔ ${deviceId.value}:${interfaceName.shortName} [$status]"
                },
                onFailure = { err -> err.message ?: "Failed to connect cable" }
            )
            _uiState.update {
                it.copy(
                    activeTool = if (draft.returnToSelectAfterCable) WorkspaceTool.SELECT_MOVE else it.activeTool,
                    cableDraft = CableDraftState(cableType = draft.cableType),
                    statusBanner = msg
                )
            }
            publishTopologyState()
        }
    }

    fun openDeviceConsole(deviceId: DeviceId) {
        val device = engine.topology.getDevice(deviceId) ?: return
        when (device) {
            is CiscoIosDevice -> {
                val lines = iosScrollbacks.getOrPut(deviceId) {
                    mutableListOf(
                        "Cisco ${device.hardwareModel.osFamily} Software, ${device.hardwareModel.displayName} (${device.hardwareModel.pid}), Version ${device.iosVersion}",
                        "Connected to ${device.hostname} console0. Press '?' for context-sensitive help.",
                        ""
                    )
                }
                _uiState.update { state ->
                    val tabs = if (deviceId in state.openTerminalTabs) state.openTerminalTabs else state.openTerminalTabs + deviceId
                    state.copy(
                        selectedDeviceId = deviceId,
                        openSheetDeviceId = deviceId,
                        openTerminalTabs = tabs,
                        pcDesktop = null,
                        wirelessPanel = null,
                        iosTerminal = IosTerminalUiState(
                            deviceId = deviceId,
                            hostname = device.hostname,
                            prompt = device.cli.prompt,
                            inputBuffer = iosInputBuffers[deviceId].orEmpty(),
                            lines = lines.toList()
                        )
                    )
                }
            }
            is PcDevice -> {
                val lines = pcScrollbacks.getOrPut(deviceId) {
                    mutableListOf(
                        "Mobile Tracer PC Command Prompt [Version 2.0]",
                        "Type 'help' for commands (ipconfig, arp -a, ping, tracert, nslookup).",
                        ""
                    )
                }
                _uiState.update { state ->
                    val tabs = if (deviceId in state.openTerminalTabs) state.openTerminalTabs else state.openTerminalTabs + deviceId
                    state.copy(
                        selectedDeviceId = deviceId,
                        openSheetDeviceId = deviceId,
                        openTerminalTabs = tabs,
                        iosTerminal = null,
                        wirelessPanel = null,
                        pcDesktop = buildPcDesktopState(device, lines)
                    )
                }
            }
            is AccessPointDevice -> {
                _uiState.update {
                    it.copy(
                        selectedDeviceId = deviceId,
                        wirelessPanel = buildWirelessPanelState(device)
                    )
                }
            }
            is WlcDevice -> {
                _uiState.update {
                    it.copy(
                        selectedDeviceId = deviceId,
                        wirelessPanel = buildWirelessPanelState(device)
                    )
                }
            }
        }
    }

    fun closeTerminalTab(deviceId: DeviceId) {
        val remaining = _uiState.value.openTerminalTabs.filterNot { it == deviceId }
        if (_uiState.value.openSheetDeviceId == deviceId) {
            val nextTab = remaining.lastOrNull()
            _uiState.update { it.copy(openTerminalTabs = remaining) }
            if (nextTab != null) {
                openDeviceConsole(nextTab)
            } else {
                closeDeviceConsole()
            }
        } else {
            _uiState.update { it.copy(openTerminalTabs = remaining) }
        }
    }

    fun closeDeviceConsole() {
        _uiState.update {
            it.copy(
                openSheetDeviceId = null,
                isTerminalExpanded = false,
                iosTerminal = null,
                pcDesktop = null
            )
        }
    }

    fun toggleTerminalExpanded() {
        _uiState.update { it.copy(isTerminalExpanded = !it.isTerminalExpanded) }
    }

    fun closeWirelessPanel() {
        _uiState.update { it.copy(wirelessPanel = null) }
    }

    fun addWlanProfile(deviceId: DeviceId, ssid: String, passphrase: String, mode: com.mobiletracer.engine.device.WirelessSecurityMode) {
        viewModelScope.launch(Dispatchers.Default) {
            engine.withEngineLock {
                val dev = engine.topology.getDevice(deviceId) ?: return@withEngineLock
                when (dev) {
                    is WlcDevice -> {
                        val nextId = (dev.wlans.keys.maxOrNull() ?: 0) + 1
                        dev.addWlan(com.mobiletracer.engine.device.WlanProfile(nextId, ssid, mode, passphrase))
                        publishTopologyState()
                        _uiState.update {
                            it.copy(wirelessPanel = buildWirelessPanelState(dev, "Added & pushed WLAN '$ssid' (${mode.name})"))
                        }
                    }
                    is AccessPointDevice -> {
                        val nextId = (dev.wlanProfiles.values.maxOfOrNull { it.wlanId } ?: 0) + 1
                        dev.configureStandaloneWlan(com.mobiletracer.engine.device.WlanProfile(nextId, ssid, mode, passphrase))
                        publishTopologyState()
                        _uiState.update {
                            it.copy(wirelessPanel = buildWirelessPanelState(dev, "Broadcasting SSID '$ssid' (${mode.name})"))
                        }
                    }
                }
            }
        }
    }

    fun joinApToWlc(wlcId: DeviceId, apId: DeviceId) {
        viewModelScope.launch(Dispatchers.Default) {
            engine.withEngineLock {
                val wlc = engine.topology.getDevice(wlcId) as? WlcDevice ?: return@withEngineLock
                val ap = engine.topology.getDevice(apId) as? AccessPointDevice ?: return@withEngineLock
                val (_, msg) = wlc.joinLightweightAp(ap)
                publishTopologyState()
                _uiState.update { state ->
                    val openId = state.wirelessPanel?.deviceId
                    val refreshed = when (val openDev = openId?.let { engine.topology.getDevice(it) }) {
                        is WlcDevice -> buildWirelessPanelState(openDev, msg)
                        is AccessPointDevice -> buildWirelessPanelState(openDev, msg)
                        else -> null
                    }
                    state.copy(wirelessPanel = refreshed, statusBanner = msg)
                }
            }
        }
    }

    fun associateWirelessClient(apId: DeviceId, clientId: DeviceId, ssid: String, passphrase: String) {
        viewModelScope.launch(Dispatchers.Default) {
            engine.withEngineLock {
                val ap = engine.topology.getDevice(apId) as? AccessPointDevice ?: return@withEngineLock
                val pc = engine.topology.getDevice(clientId) as? PcDevice ?: return@withEngineLock
                val (_, msg) = ap.associateClient(pc, ssid, passphrase)
                publishTopologyState()
                _uiState.update {
                    it.copy(wirelessPanel = buildWirelessPanelState(ap, msg), statusBanner = msg)
                }
            }
        }
    }

    fun disassociateWirelessClient(apId: DeviceId, clientId: DeviceId) {
        viewModelScope.launch(Dispatchers.Default) {
            engine.withEngineLock {
                val ap = engine.topology.getDevice(apId) as? AccessPointDevice ?: return@withEngineLock
                ap.disassociateClient(clientId)
                publishTopologyState()
                _uiState.update {
                    it.copy(wirelessPanel = buildWirelessPanelState(ap, "Disassociated ${clientId.value}"))
                }
            }
        }
    }

    private fun buildWirelessPanelState(device: NetworkDevice, feedback: String? = null): WirelessPanelUiState {
        return when (device) {
            is WlcDevice -> {
                val aps = engine.topology.devices.values
                    .filterIsInstance<AccessPointDevice>()
                    .map { Triple(it.id, "${it.hostname} (${it.id.value})", device.joinedAps.containsKey(it.id)) }
                WirelessPanelUiState(
                    deviceId = device.id,
                    hostname = device.hostname,
                    isWlc = true,
                    statusSummary = "Joined APs: ${device.joinedAps.size} • WLANs: ${device.wlans.size}",
                    wlans = device.wlans.values.toList(),
                    availableAps = aps,
                    feedback = feedback
                )
            }
            is AccessPointDevice -> {
                val mode = if (device.isLightweightMode) {
                    "LWAP • CAPWAP ${if (device.capwapTunnelUp) "UP" else "DOWN"}"
                } else {
                    "Standalone AP"
                }
                val wlcs = engine.topology.devices.values
                    .filterIsInstance<WlcDevice>()
                    .map { it.id to "${it.hostname} (${it.id.value})" }
                val assocIds = device.associatedClients.keys
                val assocList = device.associatedClients.values.map { it.clientDeviceId to "${it.clientDeviceId.value} (${it.ssid})" }
                val availClients = engine.topology.devices.values
                    .filterIsInstance<PcDevice>()
                    .filter { it !is ServerDevice && it.id !in assocIds }
                    .map { it.id to it.hostname }
                WirelessPanelUiState(
                    deviceId = device.id,
                    hostname = device.hostname,
                    isWlc = false,
                    isLightweightMode = device.isLightweightMode,
                    statusSummary = "$mode • Clients: ${device.associatedClients.size}",
                    wlans = device.wlanProfiles.values.toList(),
                    availableWlcs = wlcs,
                    associatedClients = assocList,
                    availableClients = availClients,
                    feedback = feedback
                )
            }
            else -> WirelessPanelUiState(device.id, device.hostname, isWlc = false, feedback = feedback)
        }
    }

    // --- Cisco IOS CLI Terminal Interactions ---

    fun updateIosInput(deviceId: DeviceId, newText: String) {
        // Trigger authentic live `?` help the moment the user types `?` on the Android keyboard!
        if (newText.endsWith("?")) {
            triggerIosHelp(deviceId, newText)
            return
        }
        iosInputBuffers[deviceId] = newText
        _uiState.update { state ->
            val term = state.iosTerminal?.takeIf { it.deviceId == deviceId } ?: return@update state
            state.copy(iosTerminal = term.copy(inputBuffer = newText))
        }
    }

    fun insertIosToken(deviceId: DeviceId, token: String) {
        val current = iosInputBuffers[deviceId].orEmpty()
        val updated = if (current.isEmpty() || current.endsWith(" ")) "$current$token" else "$current $token"
        iosInputBuffers[deviceId] = updated
        val device = engine.topology.getDevice(deviceId) as? CiscoIosDevice ?: return
        refreshOpenTerminal(device)
    }

    fun clearIosOutput(deviceId: DeviceId) {
        iosScrollbacks[deviceId]?.clear()
        val device = engine.topology.getDevice(deviceId) as? CiscoIosDevice ?: return
        refreshOpenTerminal(device)
    }

    fun submitIosBatch(deviceId: DeviceId, lines: List<String>) {
        if (lines.isEmpty()) return
        viewModelScope.launch(Dispatchers.Default) {
            engine.withEngineLock {
                val device = engine.topology.getDevice(deviceId) as? CiscoIosDevice ?: return@withEngineLock
                val scrollback = iosScrollbacks.getOrPut(deviceId) { mutableListOf() }
                for (raw in lines) {
                    val cmd = raw.trimEnd()
                    val promptBefore = device.cli.prompt
                    scrollback.add("$promptBefore$cmd")
                    val result = device.cli.execute(cmd)
                    if (result.output.isNotEmpty()) {
                        scrollback.addAll(result.output.lines())
                    }
                }
                trimScrollback(scrollback)
                iosInputBuffers[deviceId] = ""
                publishTopologyState()
                refreshOpenTerminal(device)
            }
        }
    }

    fun submitIosCommand(deviceId: DeviceId, explicitCommand: String? = null) {
        viewModelScope.launch(Dispatchers.Default) {
            engine.withEngineLock {
                val device = engine.topology.getDevice(deviceId) as? CiscoIosDevice ?: return@withEngineLock
                val cmd = explicitCommand ?: iosInputBuffers[deviceId].orEmpty()
                val promptBefore = device.cli.prompt
                val scrollback = iosScrollbacks.getOrPut(deviceId) { mutableListOf() }

                scrollback.add("$promptBefore$cmd")
                val result = device.cli.execute(cmd)
                if (result.output.isNotEmpty()) {
                    scrollback.addAll(result.output.lines())
                }
                trimScrollback(scrollback)
                iosInputBuffers[deviceId] = ""

                publishTopologyState()
                refreshOpenTerminal(device)
            }
        }
    }

    fun triggerIosHelp(deviceId: DeviceId, currentBuffer: String) {
        viewModelScope.launch(Dispatchers.Default) {
            val device = engine.topology.getDevice(deviceId) as? CiscoIosDevice ?: return@launch
            val promptBefore = device.cli.prompt
            val displayWithQ = if (currentBuffer.endsWith("?")) currentBuffer else "$currentBuffer?"
            val helpRes = device.cli.help(displayWithQ)
            val scrollback = iosScrollbacks.getOrPut(deviceId) { mutableListOf() }
            scrollback.add("$promptBefore$displayWithQ")
            if (helpRes.output.isNotEmpty()) {
                scrollback.addAll(helpRes.output.lines())
            }
            trimScrollback(scrollback)
            iosInputBuffers[deviceId] = helpRes.restoredBuffer
            refreshOpenTerminal(device)
        }
    }

    fun triggerIosTab(deviceId: DeviceId) {
        viewModelScope.launch(Dispatchers.Default) {
            val device = engine.topology.getDevice(deviceId) as? CiscoIosDevice ?: return@launch
            val current = iosInputBuffers[deviceId].orEmpty()
            val tabRes = device.cli.tabComplete(current)
            iosInputBuffers[deviceId] = tabRes.completedLine
            refreshOpenTerminal(device)
        }
    }

    fun triggerIosCtrlZ(deviceId: DeviceId) {
        viewModelScope.launch(Dispatchers.Default) {
            val device = engine.topology.getDevice(deviceId) as? CiscoIosDevice ?: return@launch
            val promptBefore = device.cli.prompt
            val current = iosInputBuffers[deviceId].orEmpty()
            val scrollback = iosScrollbacks.getOrPut(deviceId) { mutableListOf() }
            scrollback.add("$promptBefore$current^Z")
            val res = device.cli.handleCtrlZ()
            if (res.output.isNotEmpty()) {
                scrollback.addAll(res.output.lines())
            }
            trimScrollback(scrollback)
            iosInputBuffers[deviceId] = ""
            refreshOpenTerminal(device)
        }
    }

    fun triggerIosCtrlC(deviceId: DeviceId) {
        viewModelScope.launch(Dispatchers.Default) {
            val device = engine.topology.getDevice(deviceId) as? CiscoIosDevice ?: return@launch
            val promptBefore = device.cli.prompt
            val current = iosInputBuffers[deviceId].orEmpty()
            val scrollback = iosScrollbacks.getOrPut(deviceId) { mutableListOf() }
            val res = device.cli.handleCtrlC(current)
            scrollback.add("$promptBefore${res.output}")
            trimScrollback(scrollback)
            iosInputBuffers[deviceId] = ""
            refreshOpenTerminal(device)
        }
    }

    fun triggerIosHistoryUp(deviceId: DeviceId) {
        val device = engine.topology.getDevice(deviceId) as? CiscoIosDevice ?: return
        val next = device.cli.historyUp(iosInputBuffers[deviceId].orEmpty())
        iosInputBuffers[deviceId] = next
        refreshOpenTerminal(device)
    }

    fun triggerIosHistoryDown(deviceId: DeviceId) {
        val device = engine.topology.getDevice(deviceId) as? CiscoIosDevice ?: return
        val next = device.cli.historyDown(iosInputBuffers[deviceId].orEmpty())
        iosInputBuffers[deviceId] = next
        refreshOpenTerminal(device)
    }

    fun appendIosPipeChar(deviceId: DeviceId) {
        val current = iosInputBuffers[deviceId].orEmpty()
        val updated = if (current.endsWith(" ") || current.isEmpty()) "$current| " else "$current | "
        iosInputBuffers[deviceId] = updated
        val device = engine.topology.getDevice(deviceId) as? CiscoIosDevice ?: return
        refreshOpenTerminal(device)
    }

    private fun refreshOpenTerminal(device: CiscoIosDevice) {
        val lines = iosScrollbacks[device.id].orEmpty().toList()
        val buffer = iosInputBuffers[device.id].orEmpty()
        _uiState.update { state ->
            if (state.openSheetDeviceId != device.id) return@update state
            state.copy(
                iosTerminal = IosTerminalUiState(
                    deviceId = device.id,
                    hostname = device.hostname,
                    prompt = device.cli.prompt,
                    inputBuffer = buffer,
                    lines = lines
                )
            )
        }
    }

    // --- PC & Server Desktop Tools Interactions ---

    fun applyPcIpConfig(deviceId: DeviceId, ipText: String, maskText: String, gatewayText: String, dnsText: String = "") {
        viewModelScope.launch(Dispatchers.Default) {
            engine.withEngineLock {
                val pc = engine.topology.getDevice(deviceId) as? PcDevice ?: return@withEngineLock
                val parsedIp = Ipv4Address.parseOrNull(ipText.trim())
                val parsedMask = SubnetMask.parseOrNull(maskText.trim())
                val trimmedGw = gatewayText.trim()
                val parsedGw = if (trimmedGw.isEmpty()) null else Ipv4Address.parseOrNull(trimmedGw)
                val trimmedDns = dnsText.trim()
                val parsedDns = if (trimmedDns.isEmpty()) null else Ipv4Address.parseOrNull(trimmedDns)

                val errorMsg = when {
                    parsedIp == null -> "Invalid IPv4 address: '$ipText'"
                    parsedMask == null -> "Invalid contiguous subnet mask: '$maskText'"
                    trimmedGw.isNotEmpty() && parsedGw == null -> "Invalid gateway IPv4 address: '$gatewayText'"
                    trimmedDns.isNotEmpty() && parsedDns == null -> "Invalid DNS IPv4 address: '$dnsText'"
                    else -> null
                }

                if (errorMsg != null) {
                    _uiState.update { state ->
                        val currentPc = state.pcDesktop?.takeIf { it.deviceId == deviceId } ?: return@update state
                        state.copy(pcDesktop = currentPc.copy(ipError = errorMsg, ipSavedMessage = null))
                    }
                    return@withEngineLock
                }

                pc.configureIpv4(Ipv4InterfaceAddress(parsedIp!!, parsedMask!!), parsedGw)
                pc.dnsServer = parsedDns
                publishTopologyState()
                _uiState.update { state ->
                    if (state.openSheetDeviceId != deviceId) return@update state
                    val lines = pcScrollbacks[deviceId].orEmpty()
                    state.copy(
                        pcDesktop = buildPcDesktopState(pc, lines).copy(
                            ipError = null,
                            ipSavedMessage = "Applied ${parsedIp}/${parsedMask.prefixLength}"
                        )
                    )
                }
            }
        }
    }

    fun requestPcDhcp(deviceId: DeviceId) {
        viewModelScope.launch(Dispatchers.Default) {
            engine.withEngineLock {
                val pc = engine.topology.getDevice(deviceId) as? PcDevice ?: return@withEngineLock
                pc.requestDhcpLease { lease ->
                    publishTopologyState()
                    _uiState.update { state ->
                        if (state.openSheetDeviceId != deviceId) return@update state
                        val lines = pcScrollbacks[deviceId].orEmpty()
                        state.copy(
                            pcDesktop = buildPcDesktopState(pc, lines).copy(
                                ipError = if (lease == null) "DHCP failed — no server responded" else null,
                                ipSavedMessage = lease?.let { "DHCP lease acquired: ${it.toCidrString()}" }
                            )
                        )
                    }
                }
            }
        }
    }

    fun addServerDnsRecord(deviceId: DeviceId, hostname: String, ipText: String) {
        viewModelScope.launch(Dispatchers.Default) {
            engine.withEngineLock {
                val srv = engine.topology.getDevice(deviceId) as? ServerDevice ?: return@withEngineLock
                val parsed = Ipv4Address.parseOrNull(ipText.trim()) ?: return@withEngineLock
                srv.addDnsRecord(hostname.trim(), parsed)
                refreshOpenPcDesktop(srv)
            }
        }
    }

    fun addServerAaaUser(deviceId: DeviceId, username: String, password: String, tacacsKey: String) {
        viewModelScope.launch(Dispatchers.Default) {
            engine.withEngineLock {
                val srv = engine.topology.getDevice(deviceId) as? ServerDevice ?: return@withEngineLock
                srv.addAaaUser(username.trim(), password.trim())
                if (tacacsKey.isNotBlank()) {
                    srv.tacacsKey = tacacsKey.trim()
                    srv.radiusKey = tacacsKey.trim()
                }
                refreshOpenPcDesktop(srv)
            }
        }
    }

    fun updatePcCmdInput(deviceId: DeviceId, text: String) {
        pcCmdInputs[deviceId] = text
        _uiState.update { state ->
            val current = state.pcDesktop?.takeIf { it.deviceId == deviceId } ?: return@update state
            state.copy(pcDesktop = current.copy(cmdInput = text))
        }
    }

    fun submitPcCommand(deviceId: DeviceId, explicitCmd: String? = null) {
        viewModelScope.launch(Dispatchers.Default) {
            engine.withEngineLock {
                val pc = engine.topology.getDevice(deviceId) as? PcDevice ?: return@withEngineLock
                val prompt = pcPrompts.getOrPut(deviceId) { PcCommandPrompt(pc) }
                val cmd = explicitCmd ?: pcCmdInputs[deviceId].orEmpty()
                val scrollback = pcScrollbacks.getOrPut(deviceId) { mutableListOf() }

                scrollback.add("C:\\> $cmd")
                pcCmdInputs[deviceId] = ""

                val result = prompt.execute(
                    rawCommand = cmd,
                    onAsyncLine = { line ->
                        scrollback.add(line)
                        trimScrollback(scrollback)
                        refreshOpenPcDesktop(pc)
                    },
                    onAsyncComplete = {
                        pcCmdRunning[deviceId] = false
                        publishTopologyState()
                        refreshOpenPcDesktop(pc)
                    }
                )

                if (result.clearScreen) {
                    scrollback.clear()
                } else if (result.immediateOutput.isNotEmpty()) {
                    scrollback.addAll(result.immediateOutput.lines())
                }
                trimScrollback(scrollback)
                pcCmdRunning[deviceId] = result.isAsyncRunning
                publishTopologyState()
                refreshOpenPcDesktop(pc)
            }
        }
    }

    fun cancelPcCommand(deviceId: DeviceId) {
        viewModelScope.launch(Dispatchers.Default) {
            val pc = engine.topology.getDevice(deviceId) as? PcDevice ?: return@launch
            val prompt = pcPrompts[deviceId] ?: return@launch
            val scrollback = pcScrollbacks.getOrPut(deviceId) { mutableListOf() }
            prompt.cancelActiveCommand { line -> scrollback.add(line) }
            pcCmdRunning[deviceId] = false
            trimScrollback(scrollback)
            refreshOpenPcDesktop(pc)
        }
    }

    private fun refreshOpenPcDesktop(pc: PcDevice) {
        val lines = pcScrollbacks[pc.id].orEmpty().toList()
        _uiState.update { state ->
            if (state.openSheetDeviceId != pc.id) return@update state
            state.copy(pcDesktop = buildPcDesktopState(pc, lines))
        }
    }

    private fun buildPcDesktopState(pc: PcDevice, lines: List<String>): PcDesktopUiState {
        val srv = pc as? ServerDevice
        return PcDesktopUiState(
            deviceId = pc.id,
            hostname = pc.hostname,
            macAddress = pc.nic.macAddress.toCiscoString(),
            linkStatus = pc.nic.ciscoStatusString,
            ipv4Text = pc.ipv4Address?.address?.toDottedDecimal().orEmpty(),
            maskText = pc.ipv4Address?.mask?.toDottedDecimal() ?: "255.255.255.0",
            gatewayText = pc.defaultGateway?.toDottedDecimal().orEmpty(),
            dnsText = pc.dnsServer?.toDottedDecimal().orEmpty(),
            isServer = srv != null,
            dnsRecords = srv?.dnsRecords?.mapValues { it.value.toDottedDecimal() }.orEmpty(),
            aaaUsers = srv?.aaaUsers?.toMap().orEmpty(),
            tacacsKey = srv?.tacacsKey.orEmpty(),
            cmdInput = pcCmdInputs[pc.id].orEmpty(),
            cmdLines = lines.toList(),
            isCmdRunning = pcCmdRunning[pc.id] == true
        )
    }

    // --- .mtr Lab Save / Load / Duplicate ---

    fun saveCurrentLab(labName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val stateSnap = _uiState.value
            val cleanName = labName.trim().ifEmpty { stateSnap.labName }
            val doc = MtrLabSerializer.captureFromEngine(
                engine = engine,
                labName = cleanName,
                zones = stateSnap.canvasZones,
                notes = stateSnap.canvasNotes
            )
            val bytes = MtrLabSerializer.encodeToMtrBytes(doc)
            val saved = storage.saveLab(cleanName, bytes)
            val all = storage.listSavedLabs()
            _uiState.update {
                it.copy(
                    labName = cleanName,
                    savedLabs = all,
                    statusBanner = "Saved '${saved.fileName}' (${saved.sizeBytes} bytes)"
                )
            }
        }
    }

    fun duplicateSavedLab(fileName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val bytes = storage.loadLab(fileName)
                val baseName = fileName.removeSuffix(".mtr")
                val copyName = "${baseName}_copy_${(System.currentTimeMillis() / 1000L) % 1000}"
                val saved = storage.saveLab(copyName, bytes)
                val all = storage.listSavedLabs()
                _uiState.update {
                    it.copy(
                        savedLabs = all,
                        statusBanner = "Duplicated '$fileName' -> '${saved.fileName}'"
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(statusBanner = "Duplicate failed: ${err.message}") }
            }
        }
    }

    fun loadSavedLab(fileName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val bytes = storage.loadLab(fileName)
                val doc = MtrLabSerializer.decodeFromMtrBytes(bytes)
                doc to MtrLabSerializer.restoreIntoEngine(doc, initialMode = SimMode.REALTIME)
            }
            result.fold(
                onSuccess = { (doc, restored) ->
                    attachNewEngine(
                        newEngine = restored,
                        labName = doc.labName,
                        banner = "Loaded '${doc.labName}' (${doc.devices.size} devices, ${doc.links.size} links)",
                        zones = doc.zones,
                        notes = doc.notes
                    )
                },
                onFailure = { err ->
                    _uiState.update { it.copy(statusBanner = "Failed to load '$fileName': ${err.message}") }
                }
            )
        }
    }

    fun deleteSavedLab(fileName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            storage.deleteLab(fileName)
            refreshSavedLabsList()
        }
    }

    fun exportCurrentLabToUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val stateSnap = _uiState.value
            val doc = MtrLabSerializer.captureFromEngine(
                engine = engine,
                labName = stateSnap.labName,
                zones = stateSnap.canvasZones,
                notes = stateSnap.canvasNotes
            )
            val ok = storage.exportToUri(uri, MtrLabSerializer.encodeToMtrBytes(doc))
            _uiState.update {
                it.copy(statusBanner = if (ok) "Exported .mtr lab archive" else "Failed to export .mtr file")
            }
        }
    }

    fun importLabFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val bytes = storage.importFromUri(uri)
            if (bytes == null) {
                _uiState.update { it.copy(statusBanner = "Could not read selected .mtr file") }
                return@launch
            }
            runCatching {
                val doc = MtrLabSerializer.decodeFromMtrBytes(bytes)
                doc to MtrLabSerializer.restoreIntoEngine(doc, initialMode = SimMode.REALTIME)
            }.fold(
                onSuccess = { (doc, restored) ->
                    attachNewEngine(
                        newEngine = restored,
                        labName = doc.labName,
                        banner = "Imported '${doc.labName}'",
                        zones = doc.zones,
                        notes = doc.notes
                    )
                },
                onFailure = { err ->
                    _uiState.update { it.copy(statusBanner = "Invalid .mtr file: ${err.message}") }
                }
            )
        }
    }

    fun togglePortLabels() {
        _uiState.update { it.copy(showPortLabels = !it.showPortLabels) }
    }

    fun toggleSnapToGrid() {
        _uiState.update { it.copy(snapToGrid = !it.snapToGrid) }
    }

    fun toggleTheme() {
        _uiState.update { it.copy(darkMode = !it.darkMode) }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(statusBanner = null) }
    }

    // --- Phase 5 + v2: Simulation Mode, Speed, PDU Inspector & Physical Rack View ---

    fun cycleSimulationSpeed() {
        val next = when (_uiState.value.simSpeedMultiplier) {
            0.5f -> 1f
            1f -> 2f
            2f -> 4f
            else -> 0.5f
        }
        _uiState.update { it.copy(simSpeedMultiplier = next) }
    }

    fun toggleSimulationMode() {
        viewModelScope.launch(Dispatchers.Default) {
            val currentlySim = _uiState.value.isSimulationMode
            if (currentlySim) {
                simAutoPlayJob?.cancel()
                simAutoPlayJob = null
                engine.startRealtimeLoop(scope = viewModelScope, tickIntervalMs = 20L)
                _uiState.update {
                    it.copy(
                        isSimulationMode = false,
                        isAutoPlayingSim = false,
                        statusBanner = "Switched to Realtime Mode"
                    )
                }
            } else {
                simController.enterSimulationMode()
                _uiState.update {
                    it.copy(
                        isSimulationMode = true,
                        isAutoPlayingSim = false,
                        statusBanner = "Simulation Mode active — tap PDU tool or Ping, then Step ▶ to animate envelopes!"
                    )
                }
                publishSimulationState()
            }
        }
    }

    fun stepSimulationForward() {
        viewModelScope.launch(Dispatchers.Default) {
            if (!_uiState.value.isSimulationMode) {
                simController.enterSimulationMode()
            }
            val hop = simController.stepForward()
            publishTopologyState()
            publishSimulationState()
            if (hop == null) {
                _uiState.update { it.copy(statusBanner = "No pending packet events in queue.") }
            }
        }
    }

    fun stepSimulationBackward() {
        viewModelScope.launch(Dispatchers.Default) {
            simController.stepBackward()
            publishSimulationState()
        }
    }

    fun toggleSimulationAutoPlay() {
        if (_uiState.value.isAutoPlayingSim) {
            simAutoPlayJob?.cancel()
            simAutoPlayJob = null
            _uiState.update { it.copy(isAutoPlayingSim = false) }
            return
        }
        _uiState.update { it.copy(isAutoPlayingSim = true) }
        simAutoPlayJob = viewModelScope.launch(Dispatchers.Default) {
            while (true) {
                val hop = simController.stepForward()
                publishTopologyState()
                publishSimulationState()
                if (hop == null) {
                    _uiState.update { it.copy(isAutoPlayingSim = false) }
                    break
                }
                val delayMs = (850L / _uiState.value.simSpeedMultiplier).toLong().coerceAtLeast(150L)
                kotlinx.coroutines.delay(delayMs)
            }
        }
    }

    fun selectSimulationHop(hopId: Long) {
        viewModelScope.launch(Dispatchers.Default) {
            val hop = simController.selectHop(hopId)
            publishSimulationState()
            if (hop != null) {
                _uiState.update { it.copy(inspectedHop = hop) }
            }
        }
    }

    fun clearSimulationTimeline() {
        viewModelScope.launch(Dispatchers.Default) {
            simAutoPlayJob?.cancel()
            simController.clearTimeline()
            _uiState.update { it.copy(isAutoPlayingSim = false, inspectedHop = null) }
            publishSimulationState()
        }
    }

    fun toggleProtocolFilter(protocol: String) {
        viewModelScope.launch(Dispatchers.Default) {
            val key = com.mobiletracer.engine.sim.SimulationModeController.normalizeProtocolKey(protocol)
            val currentlyVisible = key in simController.visibleProtocols
            simController.setProtocolVisible(key, !currentlyVisible)
            publishSimulationState()
        }
    }

    fun setAllProtocolsVisible(visible: Boolean) {
        viewModelScope.launch(Dispatchers.Default) {
            simController.setVisibleProtocols(
                if (visible) com.mobiletracer.engine.sim.SimulationModeController.DEFAULT_PROTOCOLS else emptySet()
            )
            publishSimulationState()
        }
    }

    fun openPduInspector(hop: SimulationPacketHop?) {
        _uiState.update { it.copy(inspectedHop = hop) }
    }

    fun closePduInspector() {
        _uiState.update { it.copy(inspectedHop = null) }
    }

    // --- v2: Wireshark Live Packet Capture, PCAP Export & Chronological Event Timeline ---

    fun refreshCaptureAndEvents() {
        viewModelScope.launch(Dispatchers.Default) {
            engine.withEngineLock {
                val traces = engine.traceHistory.takeLast(500)
                val events = engine.networkEvents.takeLast(500)
                _uiState.update { it.copy(capturedTraces = traces, networkEvents = events) }
            }
        }
    }

    fun clearCaptureAndEvents() {
        viewModelScope.launch(Dispatchers.Default) {
            engine.withEngineLock {
                engine.clearTraceHistory()
                engine.clearNetworkEvents()
                _uiState.update {
                    it.copy(
                        capturedTraces = emptyList(),
                        networkEvents = emptyList(),
                        statusBanner = "Cleared live packet capture & event timeline"
                    )
                }
            }
        }
    }

    fun inspectTraceRecord(rec: PacketTraceRecord) {
        val iface = rec.interfaceName ?: InterfaceName(com.mobiletracer.engine.model.InterfaceType.ETHERNET, "0")
        val linkId = rec.linkId ?: LinkId("cap-${rec.traceId}")
        val stageOutcome = when (rec.action) {
            PacketTraceAction.DROPPED -> "DROP"
            PacketTraceAction.DELIVERED_LOCAL -> "DELIVER"
            else -> "PASS"
        }
        val hop = SimulationPacketHop(
            hopId = rec.traceId,
            timestampMs = rec.timestampMs,
            sourceDeviceId = rec.deviceId,
            sourceInterface = iface,
            targetDeviceId = rec.deviceId,
            targetInterface = iface,
            linkId = linkId,
            protocolTag = rec.protocolTag,
            summary = rec.summary,
            isDropped = rec.action == PacketTraceAction.DROPPED,
            dropReason = if (rec.action == PacketTraceAction.DROPPED) rec.summary else null,
            frame = rec.frame,
            inboundOsiDetails = rec.frame.toOsiDetails(),
            outboundActions = listOf("${rec.action.name} (${iface.shortName}): ${rec.summary}"),
            outboundFrame = null,
            mutations = emptyList(),
            pipelineStages = listOf(
                DevicePipelineStage(
                    stageNumber = 1,
                    stageName = "${rec.action.name} on ${rec.deviceId.value}:${iface.canonical}",
                    layer = rec.layer,
                    outcome = stageOutcome,
                    detail = rec.summary
                )
            )
        )
        _uiState.update { it.copy(inspectedHop = hop) }
    }

    fun exportCaptureToPcapUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val frames = engine.withEngineLock {
                engine.traceHistory.map { it.timestampMs to it.frame }
            }
            if (frames.isEmpty()) {
                _uiState.update { it.copy(statusBanner = "No captured frames to export yet — send traffic first!") }
                return@launch
            }
            val pcapBytes = WirePacketCodec.exportToPcap(frames)
            val ok = storage.exportToUri(uri, pcapBytes)
            _uiState.update {
                it.copy(
                    statusBanner = if (ok) {
                        "Exported ${frames.size} real frames (${pcapBytes.size} bytes) as libpcap .pcap"
                    } else {
                        "Failed to export .pcap capture file"
                    }
                )
            }
        }
    }

    // --- v2: Automated CCIE Diagnostics, AI Network Engineer & Model-Aware Config Validator ---

    fun runNetworkDiagnostics() {
        viewModelScope.launch(Dispatchers.Default) {
            val findings = engine.withEngineLock {
                NetworkDiagnosticsEngine.runFullAudit(engine)
            }
            _uiState.update {
                it.copy(
                    diagnosticFindings = findings,
                    statusBanner = if (findings.isEmpty()) {
                        "Audit clean — 0 network faults detected across live topology."
                    } else {
                        "Audit complete — ${findings.size} live fault(s) identified with evidence."
                    }
                )
            }
        }
    }

    fun applyCliFixToDevice(deviceIdStr: String, commands: List<String>) {
        if (commands.isEmpty()) return
        viewModelScope.launch(Dispatchers.Default) {
            engine.withEngineLock {
                val dev = engine.topology.getDevice(DeviceId(deviceIdStr)) as? CiscoIosDevice
                    ?: return@withEngineLock
                dev.cli.execute("enable")
                for (cmd in commands) {
                    dev.cli.execute(cmd)
                }
                engine.recordEvent(
                    deviceId = dev.id,
                    category = NetworkEventCategory.SYSTEM,
                    title = "Remediation Applied",
                    detail = "Applied approved remediation CLI (${commands.size} cmds) on ${dev.hostname}"
                )
                refreshOpenTerminal(dev)
            }
            publishTopologyState()
            runNetworkDiagnostics()
        }
    }

    fun setAssistantMode(mode: AssistantMode) {
        _uiState.update { it.copy(assistantMode = mode) }
    }

    fun askNetworkEngineer(prompt: String) {
        val clean = prompt.trim()
        if (clean.isEmpty()) return
        val userEntry = AssistantChatEntry(
            id = System.nanoTime(),
            isUser = true,
            text = clean
        )
        _uiState.update { it.copy(assistantChat = it.assistantChat + userEntry) }

        viewModelScope.launch(Dispatchers.Default) {
            val reply = engine.withEngineLock {
                NetworkEngineerAssistant.ask(engine, clean, _uiState.value.assistantMode)
            }
            val aiEntry = AssistantChatEntry(
                id = System.nanoTime() + 1L,
                isUser = false,
                text = reply.message,
                toolsUsed = reply.toolsInvoked,
                proposedActions = reply.proposedActions,
                hasBlueprint = reply.designBlueprint != null
            )
            _uiState.update { it.copy(assistantChat = it.assistantChat + aiEntry) }
        }
    }

    fun approveProposedAction(action: ProposedCliAction) {
        viewModelScope.launch(Dispatchers.Default) {
            var appliedSummary = ""
            engine.withEngineLock {
                val dev = engine.topology.getDevice(DeviceId(action.targetDeviceId)) as? CiscoIosDevice
                if (dev != null) {
                    dev.cli.execute("enable")
                    for (cmd in action.commands) {
                        dev.cli.execute(cmd)
                    }
                    appliedSummary = "Approved & applied ${action.commands.size} CLI commands on ${dev.hostname}"
                    engine.recordEvent(
                        deviceId = dev.id,
                        category = NetworkEventCategory.SYSTEM,
                        title = "AI Action Approved",
                        detail = appliedSummary
                    )
                    refreshOpenTerminal(dev)
                } else {
                    appliedSummary = "Target device ${action.targetDeviceId} not found"
                }
            }
            publishTopologyState()
            _uiState.update { state ->
                val updatedChat = state.assistantChat.map { entry ->
                    entry.copy(
                        proposedActions = entry.proposedActions.map { act ->
                            if (act.actionId == action.actionId) act.copy(applied = true) else act
                        }
                    )
                }
                state.copy(assistantChat = updatedChat, statusBanner = appliedSummary)
            }
            runNetworkDiagnostics()
        }
    }

    fun loadEnterpriseBlueprint() {
        viewModelScope.launch(Dispatchers.Default) {
            val fresh = NetworkEngineerAssistant.buildEnterpriseBlueprintTopology()
            fresh.setMode(SimMode.REALTIME)
            val zones = listOf(
                MtrCanvasZone("z-wan", "WAN Edge & Perimeter ASA", 350f, 20f, 520f, 250f, 0xFFB91C1CL),
                MtrCanvasZone("z-core", "Core MDF (Catalyst 9300)", 350f, 300f, 260f, 150f, 0xFF4F46E5L),
                MtrCanvasZone("z-idf", "Access IDFs (2960-X / 9200L)", 80f, 480f, 760f, 280f, 0xFF0F766EL)
            )
            val notes = listOf(
                MtrCanvasNote("n-1", "VLAN 20 Staff • VLAN 40 CCTV • VLAN 60 Guest", 80f, 310f),
                MtrCanvasNote("n-2", "ASA5506: inside=100, outside=0 (stateful)", 620f, 200f)
            )
            attachNewEngine(
                newEngine = fresh,
                labName = "Enterprise Hotel Campus Blueprint",
                banner = "Deployed live 9-device Enterprise Blueprint (C9300 + C2960-X + C9200L + ASA 5506-X + ISR 4321)!",
                zones = zones,
                notes = notes
            )
            _uiState.update { it.copy(activeNavTab = AppNavTab.TOPOLOGY) }
        }
    }

    fun generateConfigValidation(deviceId: DeviceId, template: CiscoConfigGeneratorValidator.DeviceRoleTemplate) {
        viewModelScope.launch(Dispatchers.Default) {
            val report = engine.withEngineLock {
                val dev = engine.topology.getDevice(deviceId) as? CiscoIosDevice ?: return@withEngineLock null
                CiscoConfigGeneratorValidator.generateForRole(dev, template)
            }
            _uiState.update { it.copy(configValidationReport = report) }
        }
    }

    fun applyValidatedConfig(report: ConfigValidationReport) {
        if (!report.isValid) {
            _uiState.update { it.copy(statusBanner = "Cannot apply invalid config: ${report.unsupportedCommands.firstOrNull() ?: "unsupported commands"}") }
            return
        }
        applyCliFixToDevice(report.deviceId, report.generatedCommands)
        _uiState.update {
            it.copy(
                configValidationReport = null,
                statusBanner = "Applied validated config to ${report.hostname} (${report.generatedCommands.size} commands)"
            )
        }
    }

    fun openPhysicalRack(deviceId: DeviceId) {
        _uiState.update {
            it.copy(
                physicalRackDeviceId = deviceId,
                hardwareSwapFeedback = null
            )
        }
    }

    fun closePhysicalRack() {
        _uiState.update { it.copy(physicalRackDeviceId = null, hardwareSwapFeedback = null) }
    }

    fun installModuleOnDevice(
        deviceId: DeviceId,
        slotIndex: Int,
        moduleType: com.mobiletracer.engine.physical.HardwareModuleType
    ) {
        viewModelScope.launch(Dispatchers.Default) {
            val device = engine.topology.getDevice(deviceId) ?: return@launch
            val feedback = when (val res = device.installModule(slotIndex, moduleType)) {
                is com.mobiletracer.engine.physical.HardwareSwapResult.Success ->
                    "Installed ${res.module.code} into slot $slotIndex (ports: ${res.interfaces.joinToString { it.shortName }})"
                is com.mobiletracer.engine.physical.HardwareSwapResult.Rejected ->
                    res.reason
            }
            _uiState.update { it.copy(hardwareSwapFeedback = feedback) }
            publishTopologyState()
        }
    }

    fun removeModuleFromDevice(deviceId: DeviceId, slotIndex: Int) {
        viewModelScope.launch(Dispatchers.Default) {
            val device = engine.topology.getDevice(deviceId) ?: return@launch
            val feedback = when (val res = device.removeModule(slotIndex)) {
                is com.mobiletracer.engine.physical.HardwareSwapResult.Success ->
                    "Removed module from slot $slotIndex"
                is com.mobiletracer.engine.physical.HardwareSwapResult.Rejected ->
                    res.reason
            }
            _uiState.update { it.copy(hardwareSwapFeedback = feedback) }
            publishTopologyState()
        }
    }

    private fun publishSimulationState() {
        val hops = simController.filteredHops
        val active = simController.currentHop
        val idx = simController.currentCursorPosition
        val protos = simController.visibleProtocols.toSet()
        _uiState.update {
            it.copy(
                simHops = hops,
                activeSimHop = active,
                activeSimIndex = idx,
                visibleProtocols = protos
            )
        }
    }

    private fun refreshSavedLabsList() {
        viewModelScope.launch(Dispatchers.IO) {
            val labs = storage.listSavedLabs()
            _uiState.update { it.copy(savedLabs = labs) }
        }
    }

    private fun publishTopologyState() {
        val deviceNodes = engine.topology.devices.values.map { device ->
            val ports = device.interfaces.values
                .sortedBy { it.name }
                .map { iface ->
                    PortOptionUi(
                        name = iface.name,
                        shortName = iface.name.shortName,
                        canonicalName = iface.name.canonical,
                        isConnected = iface.connectedLinkId != null,
                        statusString = iface.ciscoStatusString,
                        ledState = iface.ledState
                    )
                }
            val slots = device.hardwareSlots.values
                .sortedBy { it.slotIndex }
                .map { slot ->
                    HardwareSlotUi(
                        slotIndex = slot.slotIndex,
                        label = slot.label,
                        installedModule = slot.installedModule,
                        acceptedModules = slot.acceptedModules.toList(),
                        installedInterfaces = slot.installedInterfaces.map { it.shortName }
                    )
                }
            val primaryIp = when (device) {
                is PcDevice -> device.ipv4Address?.toCidrString()
                else -> device.interfaces.values.firstOrNull { it.ipAddress != null }?.ipAddress?.toCidrString()
            }
            val modelLabel = (device as? CiscoIosDevice)?.hardwareModel?.displayName ?: device.deviceType.modelNumber
            DeviceNodeUi(
                id = device.id,
                hostname = device.hostname,
                deviceType = device.deviceType,
                x = device.canvasX,
                y = device.canvasY,
                poweredOn = device.poweredOn,
                primaryIpLabel = primaryIp,
                upPortCount = ports.count { it.ledState == PortLedState.GREEN_UP },
                totalPortCount = ports.size,
                ports = ports,
                hardwareSlots = slots,
                hardwareModelLabel = modelLabel
            )
        }

        val linkUis = engine.topology.links.values.mapNotNull { link ->
            val devA = engine.topology.getDevice(link.endpointADeviceId) ?: return@mapNotNull null
            val devB = engine.topology.getDevice(link.endpointBDeviceId) ?: return@mapNotNull null
            val ifA = devA.getInterface(link.endpointAInterface) ?: return@mapNotNull null
            val ifB = devB.getInterface(link.endpointBInterface) ?: return@mapNotNull null
            LinkUi(
                id = link.id,
                deviceAId = link.endpointADeviceId,
                interfaceA = link.endpointAInterface,
                ledA = ifA.ledState,
                deviceBId = link.endpointBDeviceId,
                interfaceB = link.endpointBInterface,
                ledB = ifB.ledState,
                cableType = link.cableType,
                isUp = link.isUp,
                failureReason = link.lastFailureReason
            )
        }

        val traces = engine.traceHistory.takeLast(500)
        val events = engine.networkEvents.takeLast(500)
        _uiState.update { state ->
            state.copy(
                devices = deviceNodes,
                links = linkUis,
                capturedTraces = traces,
                networkEvents = events
            )
        }
    }

    // --- v2.1: Network Engineer Toolkit Center & Live Topology Integration ---

    fun openNetworkTool(tool: NetworkToolId?) {
        _uiState.update { state ->
            val updatedRecents = if (tool != null) {
                (listOf(tool) + state.recentTools.filterNot { it == tool }).take(6)
            } else {
                state.recentTools
            }
            state.copy(
                activeNetworkToolId = tool,
                recentTools = updatedRecents
            )
        }
    }

    fun toggleFavoriteTool(tool: NetworkToolId) {
        _uiState.update { state ->
            val favs = if (tool in state.favoriteTools) state.favoriteTools - tool else state.favoriteTools + tool
            state.copy(favoriteTools = favs)
        }
    }

    fun showBanner(message: String) {
        _uiState.update { it.copy(statusBanner = message) }
    }

    fun exportTextReportToUri(uri: Uri, content: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val bytes = content.toByteArray(Charsets.UTF_8)
            val ok = storage.exportToUri(uri, bytes)
            _uiState.update {
                it.copy(
                    statusBanner = if (ok) "Exported report (${bytes.size} bytes)" else "Failed to export report"
                )
            }
        }
    }

    fun extractLiveIpPlan(): List<IpPlanEntry> =
        engine.withEngineLock { IpAddressingToolkit.extractPlanFromTopology(engine) }

    fun inspectLiveTrunks(): List<Pair<String, TrunkAnalysisResult>> =
        engine.withEngineLock { VlanAndCiscoConfigToolkit.inspectLiveTrunksFromTopology(engine) }

    fun generateInterfaceRange(rawPorts: String, validateDeviceId: DeviceId?): Result<InterfaceRangeResult> =
        engine.withEngineLock {
            val dev = validateDeviceId?.let { engine.topology.getDevice(it) as? CiscoIosDevice }
            VlanAndCiscoConfigToolkit.generateInterfaceRange(listOf(rawPorts), dev)
        }

    fun pullRunningConfig(deviceId: DeviceId): Pair<String, CiscoHardwareModel?> =
        engine.withEngineLock {
            val dev = engine.topology.getDevice(deviceId) as? CiscoIosDevice
            if (dev != null) dev.generateRunningConfig() to dev.hardwareModel else "" to null
        }

    fun pullStartupConfig(deviceId: DeviceId): String =
        engine.withEngineLock {
            val dev = engine.topology.getDevice(deviceId) as? CiscoIosDevice
            dev?.startupConfig.orEmpty()
        }

    fun runReadOnlyShowCommand(deviceId: DeviceId, command: String): String =
        engine.withEngineLock {
            val dev = engine.topology.getDevice(deviceId) as? CiscoIosDevice ?: return@withEngineLock ""
            val mode = dev.cli.mode
            when {
                mode is com.mobiletracer.engine.cli.CliMode.UserExec -> {
                    dev.cli.execute("enable")
                    dev.cli.execute(command).output
                }
                mode is com.mobiletracer.engine.cli.CliMode.PrivilegedExec -> dev.cli.execute(command).output
                else -> dev.cli.execute("do $command").output
            }
        }

    fun runToolkitPing(
        srcId: DeviceId,
        target: String,
        count: Int = 4,
        packetSize: Int = 64
    ): Result<SimulatedPingReport> {
        val res = DiagnosticsAndProtocolToolkit.runSimulatedPing(engine, srcId, target, count, packetSize)
        publishTopologyState()
        return res
    }

    fun runToolkitTraceroute(srcId: DeviceId, target: String): Result<SimulatedTracerouteReport> {
        val res = DiagnosticsAndProtocolToolkit.runSimulatedTraceroute(engine, srcId, target)
        publishTopologyState()
        return res
    }

    fun runToolkitDnsLookup(srcId: DeviceId, host: String, type: String): Result<SimulatedDnsReport> {
        val res = DiagnosticsAndProtocolToolkit.runSimulatedDnsLookup(engine, srcId, host, type)
        publishTopologyState()
        return res
    }

    fun lookupLiveArp(filter: String): List<ArpLookupRow> =
        DiagnosticsAndProtocolToolkit.lookupArpAcrossTopology(engine, filter)

    fun locateLiveMac(filter: String): List<MacLocationRow> =
        DiagnosticsAndProtocolToolkit.locateMacAcrossSwitches(engine, filter)

    fun runToolkitPortCheck(
        srcId: DeviceId,
        dstId: DeviceId,
        proto: String,
        port: Int
    ): Result<PortCheckReport> {
        val res = DiagnosticsAndProtocolToolkit.checkSimulatedPort(engine, srcId, dstId, proto, port)
        publishTopologyState()
        return res
    }

    fun extractLivePoeLoads(): List<PoeDeviceLoad> =
        engine.withEngineLock { WirelessFiberCapacityToolkit.extractPoeLoadsFromTopology(engine) }

    fun analyzeLiveResilience(): TopologyResilienceReport =
        WirelessFiberCapacityToolkit.analyzeTopologyResilience(engine)

    private fun snapCoordinate(value: Float): Float {
        if (!_uiState.value.snapToGrid) return value
        val grid = 40f
        return kotlin.math.round(value / grid) * grid
    }

    private fun trimScrollback(lines: MutableList<String>) {
        while (lines.size > 300) {
            lines.removeAt(0)
        }
    }

    override fun onCleared() {
        simAutoPlayJob?.cancel()
        engine.stopRealtimeLoop()
        super.onCleared()
    }
}
