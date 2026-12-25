package com.mobiletracer.app.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mobiletracer.engine.device.PcDevice
import com.mobiletracer.engine.device.SwitchDevice
import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.model.MacAddressGenerator
import com.mobiletracer.engine.physical.AdminState
import com.mobiletracer.engine.physical.CableType
import com.mobiletracer.engine.sim.PacketTraceRecord
import com.mobiletracer.engine.sim.SimMode
import com.mobiletracer.engine.sim.SimulationEngine
import com.mobiletracer.engine.sim.SimulationSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class EngineDashboardState(
    val snapshot: SimulationSnapshot = SimulationSnapshot(mode = SimMode.REALTIME),
    val sw1Fa01Status: String = "down/down",
    val sw1Fa02Status: String = "down/down",
    val sw1Fa02AdminDown: Boolean = false,
    val switchMacTableText: String = "",
    val pc1ArpTableText: String = "",
    val pingLog: String = "Ready. Tap 'Ping PC1 -> PC2' to send real ARP + ICMP frames across SW1.",
    val isPingRunning: Boolean = false,
    val recentTraces: List<PacketTraceRecord> = emptyList(),
    val darkMode: Boolean = true
)

/**
 * MVVM ViewModel connecting the Android UI to the pure-Kotlin [SimulationEngine].
 * All discrete-event simulation work executes off the main thread on [Dispatchers.Default].
 */
class LabEngineViewModel : ViewModel() {

    private val macGenerator = MacAddressGenerator(oui = 0x000C_29L, initialNic = 0x0010_01L)
    private val engine = SimulationEngine(initialMode = SimMode.REALTIME)

    private val sw1 = SwitchDevice(
        id = DeviceId("SW1"),
        hostname = "SW1",
        fastEthernetPorts = 24,
        gigabitEthernetPorts = 2,
        macGenerator = macGenerator
    )
    private val pc1 = PcDevice(
        id = DeviceId("PC1"),
        hostname = "PC1",
        macGenerator = macGenerator
    )
    private val pc2 = PcDevice(
        id = DeviceId("PC2"),
        hostname = "PC2",
        macGenerator = macGenerator
    )

    private val _uiState = MutableStateFlow(EngineDashboardState())
    val uiState: StateFlow<EngineDashboardState> = _uiState.asStateFlow()

    init {
        pc1.configureIpv4("192.168.1.10", "255.255.255.0")
        pc2.configureIpv4("192.168.1.20", "255.255.255.0")

        engine.topology.addDevice(sw1)
        engine.topology.addDevice(pc1)
        engine.topology.addDevice(pc2)

        engine.topology.connect(
            deviceAId = pc1.id,
            interfaceA = pc1.nicName,
            deviceBId = sw1.id,
            interfaceB = InterfaceName.fastEthernet(0, 1),
            cableType = CableType.COPPER_STRAIGHT_THROUGH,
            propagationDelayMs = 2L
        )
        engine.topology.connect(
            deviceAId = pc2.id,
            interfaceA = pc2.nicName,
            deviceBId = sw1.id,
            interfaceB = InterfaceName.fastEthernet(0, 2),
            cableType = CableType.COPPER_STRAIGHT_THROUGH,
            propagationDelayMs = 2L
        )

        engine.startRealtimeLoop(scope = viewModelScope, tickIntervalMs = 20L)
        refreshDeviceTables()

        viewModelScope.launch(Dispatchers.Default) {
            engine.snapshot.collect { snap ->
                _uiState.update { current ->
                    current.copy(
                        snapshot = snap,
                        sw1Fa01Status = sw1.getInterface(InterfaceName.fastEthernet(0, 1))?.ciscoStatusString.orEmpty(),
                        sw1Fa02Status = sw1.getInterface(InterfaceName.fastEthernet(0, 2))?.ciscoStatusString.orEmpty(),
                        sw1Fa02AdminDown = sw1.getInterface(InterfaceName.fastEthernet(0, 2))?.adminState == AdminState.ADMIN_DOWN,
                        switchMacTableText = sw1.macTable.formatCiscoTable(),
                        pc1ArpTableText = pc1.arpProcess.formatArpTable(snap.currentTimeMs),
                        recentTraces = engine.traceHistory.takeLast(20).reversed()
                    )
                }
            }
        }
    }

    fun triggerPingPc1ToPc2() {
        viewModelScope.launch(Dispatchers.Default) {
            _uiState.update {
                it.copy(
                    isPingRunning = true,
                    pingLog = "Pinging 192.168.1.20 with 32 bytes of data...\n"
                )
            }
            val lines = mutableListOf("Pinging 192.168.1.20 with 32 bytes of data:", "")
            pc1.startPing(
                targetIp = Ipv4Address.parse("192.168.1.20"),
                count = 4,
                timeoutMs = 1_500L,
                intervalMs = 600L,
                onProbeComplete = { probe ->
                    lines.add(
                        when (probe.status) {
                            com.mobiletracer.engine.l3.PingReplyStatus.SUCCESS ->
                                "Reply from ${probe.responderIp}: bytes=${probe.bytes} time=${probe.rttMs}ms TTL=${probe.ttl}"
                            com.mobiletracer.engine.l3.PingReplyStatus.REQUEST_TIMED_OUT ->
                                "Request timed out."
                            com.mobiletracer.engine.l3.PingReplyStatus.DESTINATION_UNREACHABLE ->
                                "Destination host unreachable (${probe.detail})."
                            com.mobiletracer.engine.l3.PingReplyStatus.TTL_EXCEEDED ->
                                "TTL expired in transit."
                        }
                    )
                    _uiState.update { it.copy(pingLog = lines.joinToString("\n")) }
                },
                onSessionComplete = { summary ->
                    _uiState.update {
                        it.copy(
                            isPingRunning = false,
                            pingLog = summary.formatPcOutput()
                        )
                    }
                    refreshDeviceTables()
                }
            )
        }
    }

    fun toggleSwitchPortFa02Shutdown() {
        viewModelScope.launch(Dispatchers.Default) {
            val fa02 = InterfaceName.fastEthernet(0, 2)
            val current = sw1.getInterface(fa02)?.adminState
            if (current == AdminState.ADMIN_DOWN) {
                sw1.noShutdownInterface(fa02)
            } else {
                sw1.shutdownInterface(fa02)
            }
            refreshDeviceTables()
        }
    }

    fun clearDynamicTables() {
        viewModelScope.launch(Dispatchers.Default) {
            sw1.macTable.clearDynamic()
            pc1.arpProcess.clearDynamic()
            pc2.arpProcess.clearDynamic()
            engine.clearTraceHistory()
            refreshDeviceTables()
        }
    }

    fun toggleTheme() {
        _uiState.update { it.copy(darkMode = !it.darkMode) }
    }

    private fun refreshDeviceTables() {
        val nowMs = engine.currentTimeMs
        _uiState.update { current ->
            current.copy(
                sw1Fa01Status = sw1.getInterface(InterfaceName.fastEthernet(0, 1))?.ciscoStatusString.orEmpty(),
                sw1Fa02Status = sw1.getInterface(InterfaceName.fastEthernet(0, 2))?.ciscoStatusString.orEmpty(),
                sw1Fa02AdminDown = sw1.getInterface(InterfaceName.fastEthernet(0, 2))?.adminState == AdminState.ADMIN_DOWN,
                switchMacTableText = sw1.macTable.formatCiscoTable(),
                pc1ArpTableText = pc1.arpProcess.formatArpTable(nowMs),
                recentTraces = engine.traceHistory.takeLast(20).reversed()
            )
        }
    }

    override fun onCleared() {
        engine.stopRealtimeLoop()
        super.onCleared()
    }
}
