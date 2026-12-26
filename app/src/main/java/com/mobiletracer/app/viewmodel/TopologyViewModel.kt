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
import com.mobiletracer.engine.device.NetworkDevice
import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.RouterDevice
import com.mobiletracer.engine.device.ServerDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.device.WlcDevice
import com.mobiletracer.engine.labs.BuiltInLabCatalog
import com.mobiletracer.engine.labs.LabGradeReport
import com.mobiletracer.engine.labs.LabGradingEngine
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.DeviceType
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.Ipv4InterfaceAddress
import com.mobiletracer.engine.model.LinkId
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.model.SubnetMask
import com.mobiletracer.engine.persistence.MtrLabSerializer
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.physical.PortLedState
import com.mobiletracer.engine.sim.SimMode
import com.mobiletracer.engine.sim.SimulationEngine
import com.mobiletracer.engine.sim.SimulationSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
    val hardwareSlots: List<HardwareSlotUi> = emptyList()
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
    val labName: String = "Starter Campus LAN",
    val snapshot: SimulationSnapshot = SimulationSnapshot(mode = SimMode.REALTIME),
    val devices: List<DeviceNodeUi> = emptyList(),
    val links: List<LinkUi> = emptyList(),
    val selectedDeviceId: DeviceId? = null,
    val selectedLinkForInspect: LinkUi? = null,
    val fitTriggerVersion: Int = 0,
    val openSheetDeviceId: DeviceId? = null,
    val isTerminalExpanded: Boolean = false,
    val activeTool: WorkspaceTool = WorkspaceTool.SELECT_MOVE,
    val cableDraft: CableDraftState = CableDraftState(),
    val pduSourceDeviceId: DeviceId? = null,
    val isSimulationMode: Boolean = false,
    val isAutoPlayingSim: Boolean = false,
    val simHops: List<com.mobiletracer.engine.sim.SimulationPacketHop> = emptyList(),
    val activeSimHop: com.mobiletracer.engine.sim.SimulationPacketHop? = null,
    val activeSimIndex: Int = -1,
    val visibleProtocols: Set<String> = com.mobiletracer.engine.sim.SimulationModeController.DEFAULT_PROTOCOLS,
    val inspectedHop: com.mobiletracer.engine.sim.SimulationPacketHop? = null,
    val physicalRackDeviceId: DeviceId? = null,
    val hardwareSwapFeedback: String? = null,
    val showPortLabels: Boolean = true,
    val snapToGrid: Boolean = true,
    val darkMode: Boolean = true,
    val iosTerminal: IosTerminalUiState? = null,
    val pcDesktop: PcDesktopUiState? = null,
    val wirelessPanel: WirelessPanelUiState? = null,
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
                    val doc = MtrLabSerializer.captureFromEngine(engine, labName = _uiState.value.labName)
                    val b64 = Base64.encodeToString(MtrLabSerializer.encodeToMtrBytes(doc), Base64.NO_WRAP)
                    labProgressDao.saveAutoSnapshot(
                        AutoSaveSnapshotEntity(
                            slotId = "latest",
                            labId = lab.id,
                            labName = _uiState.value.labName,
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
                        guidedLabId = snap.labId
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
        guidedLabId: String? = null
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
                selectedDeviceId = null,
                selectedLinkForInspect = null,
                fitTriggerVersion = current.fitTriggerVersion + 1,
                openSheetDeviceId = null,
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

    fun addDevice(type: DeviceType, worldX: Float, worldY: Float) {
        viewModelScope.launch(Dispatchers.Default) {
            engine.withEngineLock {
                var targetX = snapCoordinate(worldX)
                var targetY = snapCoordinate(worldY)
                // Gently spiral outward if another device already occupies this spot so nodes never stack!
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
                    if (!collides) {
                        targetX = cx
                        targetY = cy
                        break
                    }
                }

                val prefix = when (type) {
                    DeviceType.ROUTER -> "R"
                    DeviceType.SWITCH_L3 -> "MLS"
                    DeviceType.SWITCH_L2 -> "SW"
                    DeviceType.SERVER -> "SRV"
                    DeviceType.ACCESS_POINT -> "AP"
                    DeviceType.WLC -> "WLC"
                    else -> "PC"
                }
                var idx = 1
                while (engine.topology.getDevice(DeviceId("$prefix$idx")) != null) {
                    idx++
                }
                val id = DeviceId("$prefix$idx")
                val device: NetworkDevice = when (type) {
                    DeviceType.ROUTER -> RouterDevice(id, hostname = id.value, macGenerator = macGenerator, canvasX = targetX, canvasY = targetY)
                    DeviceType.SWITCH_L3 -> com.mobiletracer.engine.device.MultilayerSwitchDevice(id, hostname = id.value, macGenerator = macGenerator, canvasX = targetX, canvasY = targetY)
                    DeviceType.SWITCH_L2 -> SwitchDevice(id, hostname = id.value, macGenerator = macGenerator, canvasX = targetX, canvasY = targetY)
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
                        openSheetDeviceId = if (clearSheet) null else state.openSheetDeviceId,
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
                        "Cisco IOS Software, ${device.deviceType.modelNumber}, Version ${device.iosVersion}",
                        "Connected to ${device.hostname} console0. Press '?' for context-sensitive help.",
                        ""
                    )
                }
                _uiState.update {
                    it.copy(
                        selectedDeviceId = deviceId,
                        openSheetDeviceId = deviceId,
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
                        "Mobile Tracer PC Command Prompt [Version 1.0]",
                        "Type 'help' for commands (ipconfig, arp -a, ping, tracert).",
                        ""
                    )
                }
                _uiState.update {
                    it.copy(
                        selectedDeviceId = deviceId,
                        openSheetDeviceId = deviceId,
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

    // --- .mtr Lab Save / Load ---

    fun saveCurrentLab(labName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val cleanName = labName.trim().ifEmpty { _uiState.value.labName }
            val doc = MtrLabSerializer.captureFromEngine(engine, labName = cleanName)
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
                        banner = "Loaded '${doc.labName}' (${doc.devices.size} devices, ${doc.links.size} links)"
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
            val doc = MtrLabSerializer.captureFromEngine(engine, labName = _uiState.value.labName)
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
                    attachNewEngine(restored, doc.labName, "Imported '${doc.labName}'")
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

    // --- Phase 5: Simulation Mode, PDU Inspector & Physical Rack View ---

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
                kotlinx.coroutines.delay(850L)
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

    fun openPduInspector(hop: com.mobiletracer.engine.sim.SimulationPacketHop?) {
        _uiState.update { it.copy(inspectedHop = hop) }
    }

    fun closePduInspector() {
        _uiState.update { it.copy(inspectedHop = null) }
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
                hardwareSlots = slots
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

        _uiState.update { state ->
            state.copy(devices = deviceNodes, links = linkUis)
        }
    }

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
