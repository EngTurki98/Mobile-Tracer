package com.mobiletracer.engine.l2

import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.MacAddress
import com.mobiletracer.engine.model.VlanId
import com.mobiletracer.engine.packet.BpduPacket
import com.mobiletracer.engine.packet.Dot1QTag
import com.mobiletracer.engine.packet.EthernetFrame
import com.mobiletracer.engine.physical.LinkSpeed
import com.mobiletracer.engine.sim.EventHandle
import com.mobiletracer.engine.sim.SimulationEngine
import kotlinx.serialization.Serializable

@Serializable
enum class StpMode(val cliKeyword: String, val protocolVersion: Int, val displayName: String) {
    PVST("pvst", 0, "ieee (PVST+)"),
    RAPID_PVST("rapid-pvst", 2, "rstp (Rapid-PVST+)"),
    MST("mst", 3, "mstp (MST 802.1s)")
}

@Serializable
enum class StpPortRole(val shortLabel: String) {
    ROOT("Root"),
    DESIGNATED("Desg"),
    ALTERNATE("Altn"),
    BACKUP("Back"),
    DISABLED("Disb")
}

@Serializable
enum class StpPortState(val shortLabel: String, val forwardsData: Boolean, val learnsMac: Boolean) {
    DISABLED("DIS", false, false),
    BLOCKING("BLK", false, false),
    LISTENING("LIS", false, false),
    LEARNING("LRN", false, true),
    FORWARDING("FWD", true, true),
    ROOT_INCONSISTENT("BKN*", false, false)
}

@Serializable
data class BridgeId(
    val priority: Int,
    val macAddress: MacAddress
) : Comparable<BridgeId> {
    override fun compareTo(other: BridgeId): Int {
        val prioCmp = priority.compareTo(other.priority)
        return if (prioCmp != 0) prioCmp else macAddress.compareTo(other.macAddress)
    }

    override fun toString(): String = "$priority.${macAddress.toCiscoString()}"
}

data class StpPortConfig(
    var portFast: Boolean = false,
    var bpduGuard: Boolean = false,
    var rootGuard: Boolean = false,
    var customCost: Int? = null,
    var portPriority: Int = 128
)

data class StpPortRuntime(
    val port: InterfaceName,
    var role: StpPortRole = StpPortRole.DESIGNATED,
    var state: StpPortState = StpPortState.FORWARDING,
    var pathCost: Int = 19,
    var lastSuperiorBpduAtMs: Long = -1L,
    var receivedRootId: BridgeId? = null,
    var receivedRootCost: Int = Int.MAX_VALUE,
    var receivedSenderId: BridgeId? = null,
    var receivedSenderPort: Int = Int.MAX_VALUE,
    var transitionHandle: EventHandle? = null
)

/**
 * Per-VLAN (PVST+ / Rapid-PVST+) or per-MST-Instance (802.1s) Spanning Tree state.
 */
class StpInstanceState(
    val instanceKey: Int, // vlanId in PVST+/Rapid-PVST+, or MST instance ID (0..15) in MST
    val localBridgeId: BridgeId
) {
    var rootBridgeId: BridgeId = localBridgeId
    var rootPathCost: Int = 0
    var rootPort: InterfaceName? = null
    val ports: MutableMap<InterfaceName, StpPortRuntime> = linkedMapOf()

    val isRootBridge: Boolean get() = rootBridgeId == localBridgeId
}

/**
 * IEEE 802.1D PVST+ / 802.1w Rapid-PVST+ / 802.1s MST Spanning Tree Engine.
 *
 * Exchanges genuine [BpduPacket] frames across switch links to elect the Root Bridge,
 * Root Ports, Designated Ports, and Alternate (Blocking) Ports — breaking L2 broadcast loops
 * without any faking. Supports PortFast, BPDU Guard (`err-disabled`), and Root Guard (`BKN*`).
 */
class SpanningTreeEngine(
    private val deviceId: DeviceId,
    val baseMac: MacAddress,
    private val sendBpdu: (InterfaceName, EthernetFrame) -> Unit,
    private val onBpduGuardTriggered: (InterfaceName) -> Unit,
    private val onPortStateChanged: (InterfaceName) -> Unit
) {
    var mode: StpMode = StpMode.RAPID_PVST
    var helloTimeMs: Long = 2_000L
    var forwardDelayMs: Long = 15_000L
    var maxAgeMs: Long = 20_000L

    /**
     * Configured base priority per VLAN/instance (multiples of 4096, default 32768).
     */
    val configuredPriorities: MutableMap<Int, Int> = linkedMapOf()

    /**
     * MST VLAN-to-instance mapping (default: all VLANs map to instance 0).
     */
    val mstVlanToInstance: MutableMap<VlanId, Int> = linkedMapOf()

    /**
     * Per-port STP toolkit configuration (PortFast, BPDU Guard, Root Guard, Cost).
     */
    val portConfigs: MutableMap<InterfaceName, StpPortConfig> = linkedMapOf()

    val instances: MutableMap<Int, StpInstanceState> = linkedMapOf()

    private var helloTimerHandle: EventHandle? = null

    fun portConfig(port: InterfaceName): StpPortConfig =
        portConfigs.getOrPut(port) { StpPortConfig() }

    fun instanceKeyForVlan(vlanId: VlanId): Int = when (mode) {
        StpMode.PVST, StpMode.RAPID_PVST -> vlanId.value
        StpMode.MST -> mstVlanToInstance[vlanId] ?: 0
    }

    fun setVlanPriority(vlanOrInstance: Int, basePriority: Int) {
        require(basePriority in 0..61440 && basePriority % 4096 == 0) {
            "Bridge priority must be in increments of 4096 (0..61440), got $basePriority"
        }
        configuredPriorities[vlanOrInstance] = basePriority
        instances.remove(vlanOrInstance)
    }

    fun mapVlanToMstInstance(vlanId: VlanId, mstInstance: Int) {
        require(mstInstance in 0..15) { "MST instance must be 0..15" }
        mstVlanToInstance[vlanId] = mstInstance
    }

    fun localBridgeIdFor(instanceKey: Int): BridgeId {
        val base = configuredPriorities[instanceKey] ?: 32768
        val extended = (base + instanceKey).coerceAtMost(65535)
        return BridgeId(priority = extended, macAddress = baseMac)
    }

    fun getOrCreateInstance(instanceKey: Int): StpInstanceState =
        instances.getOrPut(instanceKey) {
            StpInstanceState(instanceKey = instanceKey, localBridgeId = localBridgeIdFor(instanceKey))
        }

    fun isPortForwarding(port: InterfaceName, vlanId: VlanId): Boolean {
        val instKey = instanceKeyForVlan(vlanId)
        val inst = instances[instKey] ?: return true
        val runtime = inst.ports[port] ?: return true
        return runtime.state.forwardsData
    }

    fun isPortBlockingOrTransitioningAnyVlan(port: InterfaceName): Boolean =
        instances.values.any { inst ->
            val st = inst.ports[port]?.state
            st != null && !st.forwardsData && st != StpPortState.DISABLED
        }

    /**
     * Called when a logical port comes up, goes down, or active VLAN membership changes.
     */
    fun syncActivePorts(
        engine: SimulationEngine?,
        activeVlans: Set<VlanId>,
        portVlansProvider: () -> Map<InterfaceName, Pair<Set<VlanId>, LinkSpeed>>
    ) {
        val activePorts = portVlansProvider()
        val activeInstanceKeys = activeVlans.map { instanceKeyForVlan(it) }.toSet()

        for (instKey in activeInstanceKeys) {
            val inst = getOrCreateInstance(instKey)
            val portsForInst = activePorts.filterValues { (vlans, _) ->
                vlans.any { instanceKeyForVlan(it) == instKey }
            }

            // Remove ports no longer up in this instance
            val removed = inst.ports.keys.filter { it !in portsForInst.keys }
            for (r in removed) {
                inst.ports.remove(r)?.transitionHandle?.cancel()
                if (inst.rootPort == r) {
                    inst.rootPort = null
                }
            }

            // Add newly up ports
            for ((port, pair) in portsForInst) {
                val (_, speed) = pair
                val cost = portConfig(port).customCost ?: ieeePortCost(speed)
                val existing = inst.ports[port]
                if (existing == null) {
                    val cfg = portConfig(port)
                    val initialState = when {
                        cfg.portFast -> StpPortState.FORWARDING
                        mode == StpMode.PVST -> StpPortState.LISTENING
                        else -> StpPortState.FORWARDING // Rapid-PVST/MST starts designated edge/p2p ready, blocks upon inferior BPDU
                    }
                    val runtime = StpPortRuntime(
                        port = port,
                        role = StpPortRole.DESIGNATED,
                        state = initialState,
                        pathCost = cost
                    )
                    inst.ports[port] = runtime
                    if (initialState == StpPortState.LISTENING && engine != null) {
                        schedulePvstTransition(engine, inst, runtime)
                    }
                    onPortStateChanged(port)
                } else {
                    existing.pathCost = cost
                }
            }

            recomputeRoles(engine, inst)
        }

        if (engine != null) {
            ensureHelloTimerRunning(engine, activeVlans, portVlansProvider)
            transmitAllBpdus(activeVlans, portVlansProvider)
        }
    }

    /**
     * Processes a genuine [BpduPacket] arriving on [ingressPort].
     */
    fun handleIncomingBpdu(
        engine: SimulationEngine,
        ingressPort: InterfaceName,
        bpdu: BpduPacket,
        activeVlans: Set<VlanId>,
        portVlansProvider: () -> Map<InterfaceName, Pair<Set<VlanId>, LinkSpeed>>
    ) {
        val cfg = portConfig(ingressPort)

        // 1. BPDU Guard check: ANY BPDU received on a BPDU Guard port triggers immediate err-disable!
        if (cfg.bpduGuard) {
            onBpduGuardTriggered(ingressPort)
            return
        }

        val instKey = if (mode == StpMode.MST) bpdu.mstInstance else bpdu.vlanId.value
        val inst = getOrCreateInstance(instKey)
        val runtime = inst.ports[ingressPort] ?: run {
            syncActivePorts(engine, activeVlans, portVlansProvider)
            inst.ports[ingressPort] ?: return
        }

        val incomingRootId = BridgeId(bpdu.rootBridgePriority, bpdu.rootBridgeMac)
        val incomingSenderId = BridgeId(bpdu.senderBridgePriority, bpdu.senderBridgeMac)
        val candidateCost = bpdu.rootPathCost + runtime.pathCost

        // 2. Root Guard check: if incoming BPDU advertises a superior Root Bridge (or superior vector trying to make this port Root)
        if (cfg.rootGuard && isSuperiorToLocalBridge(incomingRootId, candidateCost, incomingSenderId, inst.localBridgeId)) {
            if (runtime.state != StpPortState.ROOT_INCONSISTENT) {
                runtime.transitionHandle?.cancel()
                runtime.role = StpPortRole.DESIGNATED
                runtime.state = StpPortState.ROOT_INCONSISTENT
                runtime.lastSuperiorBpduAtMs = engine.currentTimeMs
                onPortStateChanged(ingressPort)
            } else {
                runtime.lastSuperiorBpduAtMs = engine.currentTimeMs
            }
            return
        }

        runtime.receivedRootId = incomingRootId
        runtime.receivedRootCost = candidateCost
        runtime.receivedSenderId = incomingSenderId
        runtime.receivedSenderPort = bpdu.senderPortNumber
        runtime.lastSuperiorBpduAtMs = engine.currentTimeMs

        val changed = recomputeRoles(engine, inst)
        if (changed) {
            consecutiveSteadyHellos = 0
            transmitBpdusForInstance(inst, activeVlans, portVlansProvider)
            ensureHelloTimerRunning(engine, activeVlans, portVlansProvider)
        }
    }

    private fun isSuperiorToLocalBridge(
        incomingRootId: BridgeId,
        candidateCost: Int,
        incomingSenderId: BridgeId,
        localBridgeId: BridgeId
    ): Boolean {
        val cmp = incomingRootId.compareTo(localBridgeId)
        if (cmp < 0) return true
        if (cmp > 0) return false
        return candidateCost < 0 || incomingSenderId < localBridgeId
    }

    /**
     * Runs the IEEE 802.1D / 802.1w Spanning Tree vector selection algorithm across all active ports
     * in [inst] to elect Root Bridge, Root Port, Designated Ports, and Alternate (Blocking) Ports.
     */
    private fun recomputeRoles(engine: SimulationEngine?, inst: StpInstanceState): Boolean {
        val oldRoot = inst.rootBridgeId
        val oldCost = inst.rootPathCost
        val oldRootPort = inst.rootPort

        // Start assuming we are Root Bridge; then inspect every port's received superior BPDU
        var bestRoot = inst.localBridgeId
        var bestCost = 0
        var bestSender = inst.localBridgeId
        var bestSenderPort = 0
        var bestRootPort: InterfaceName? = null

        val nowMs = engine?.currentTimeMs ?: 0L
        for ((port, rt) in inst.ports) {
            if (rt.state == StpPortState.ROOT_INCONSISTENT) {
                // Recover Root Guard if superior BPDUs ceased past MaxAge
                if (nowMs - rt.lastSuperiorBpduAtMs >= maxAgeMs && rt.lastSuperiorBpduAtMs >= 0L) {
                    rt.state = if (mode == StpMode.PVST) StpPortState.LISTENING else StpPortState.FORWARDING
                    if (rt.state == StpPortState.LISTENING && engine != null) {
                        schedulePvstTransition(engine, inst, rt)
                    }
                    onPortStateChanged(port)
                }
                continue
            }

            // Expire stale peer BPDUs past MaxAge
            if (rt.receivedRootId != null && rt.lastSuperiorBpduAtMs >= 0L && (nowMs - rt.lastSuperiorBpduAtMs) > maxAgeMs) {
                rt.receivedRootId = null
                rt.receivedSenderId = null
                rt.receivedRootCost = Int.MAX_VALUE
                rt.receivedSenderPort = Int.MAX_VALUE
            }

            val peerRoot = rt.receivedRootId ?: continue
            val peerSender = rt.receivedSenderId ?: continue
            val candCost = rt.receivedRootCost
            val candPortNum = rt.receivedSenderPort

            if (isBetterRootVector(
                    peerRoot, candCost, peerSender, candPortNum, port,
                    bestRoot, bestCost, bestSender, bestSenderPort, bestRootPort
                )
            ) {
                bestRoot = peerRoot
                bestCost = candCost
                bestSender = peerSender
                bestSenderPort = candPortNum
                bestRootPort = port
            }
        }

        inst.rootBridgeId = bestRoot
        inst.rootPathCost = bestCost
        inst.rootPort = bestRootPort

        var topologyChanged = (oldRoot != bestRoot || oldCost != bestCost || oldRootPort != bestRootPort)

        // Assign port roles & states: Root Port, Designated Port, or Alternate (Blocking) Port
        for ((port, rt) in inst.ports) {
            if (rt.state == StpPortState.ROOT_INCONSISTENT) continue
            val prevRole = rt.role
            val prevState = rt.state

            when {
                port == bestRootPort -> {
                    rt.role = StpPortRole.ROOT
                    transitionTowardForwarding(engine, inst, rt)
                }
                rt.receivedRootId != null && rt.receivedSenderId != null -> {
                    // Compare OUR advertised vector (bestRoot, bestCost, localBridgeId, localPortNum)
                    // against PEER's advertised vector (rt.receivedRootId, rt.receivedRootCost - rt.pathCost, rt.receivedSenderId, rt.receivedSenderPort)
                    val peerAdvertisedCost = (rt.receivedRootCost - rt.pathCost).coerceAtLeast(0)
                    val localPortNum = portNumberOf(port)
                    val weAreDesignated = isBetterDesignatedVector(
                        bestRoot, bestCost, inst.localBridgeId, localPortNum,
                        rt.receivedRootId!!, peerAdvertisedCost, rt.receivedSenderId!!, rt.receivedSenderPort
                    )
                    if (weAreDesignated) {
                        rt.role = StpPortRole.DESIGNATED
                        transitionTowardForwarding(engine, inst, rt)
                    } else {
                        rt.role = StpPortRole.ALTERNATE
                        rt.transitionHandle?.cancel()
                        rt.transitionHandle = null
                        rt.state = StpPortState.BLOCKING
                    }
                }
                else -> {
                    rt.role = StpPortRole.DESIGNATED
                    transitionTowardForwarding(engine, inst, rt)
                }
            }

            if (prevRole != rt.role || prevState != rt.state) {
                topologyChanged = true
                onPortStateChanged(port)
            }
        }

        return topologyChanged
    }

    private fun transitionTowardForwarding(
        engine: SimulationEngine?,
        inst: StpInstanceState,
        rt: StpPortRuntime
    ) {
        if (rt.state == StpPortState.FORWARDING) return
        val cfg = portConfig(rt.port)
        if (cfg.portFast || mode == StpMode.RAPID_PVST || mode == StpMode.MST) {
            rt.transitionHandle?.cancel()
            rt.transitionHandle = null
            rt.state = StpPortState.FORWARDING
            return
        }
        // Classic 802.1D PVST+ steps through LISTENING (15s) -> LEARNING (15s) -> FORWARDING
        if (rt.state == StpPortState.BLOCKING || rt.state == StpPortState.DISABLED) {
            rt.state = StpPortState.LISTENING
            if (engine != null) {
                schedulePvstTransition(engine, inst, rt)
            }
        }
    }

    private fun schedulePvstTransition(
        engine: SimulationEngine,
        inst: StpInstanceState,
        rt: StpPortRuntime
    ) {
        rt.transitionHandle?.cancel()
        rt.transitionHandle = engine.scheduleTimer(
            deviceId = deviceId,
            timerKey = "stp-fwd-${inst.instanceKey}-${rt.port.shortName}",
            delayMs = forwardDelayMs
        ) {
            when (rt.state) {
                StpPortState.LISTENING -> {
                    rt.state = StpPortState.LEARNING
                    onPortStateChanged(rt.port)
                    schedulePvstTransition(engine, inst, rt)
                }
                StpPortState.LEARNING -> {
                    rt.state = StpPortState.FORWARDING
                    rt.transitionHandle = null
                    onPortStateChanged(rt.port)
                }
                else -> Unit
            }
        }
    }

    private var consecutiveSteadyHellos: Int = 0

    private fun ensureHelloTimerRunning(
        engine: SimulationEngine,
        activeVlans: Set<VlanId>,
        portVlansProvider: () -> Map<InterfaceName, Pair<Set<VlanId>, LinkSpeed>>
    ) {
        if (helloTimerHandle != null && !helloTimerHandle!!.isCancelled) return
        val hasPeerOrTransition = instances.values.any { inst ->
            inst.ports.values.any { rt ->
                rt.receivedRootId != null ||
                    rt.state == StpPortState.LISTENING ||
                    rt.state == StpPortState.LEARNING ||
                    rt.state == StpPortState.ROOT_INCONSISTENT
            }
        }
        // In deterministic SIMULATION mode, do not spin infinite periodic hellos on standalone switches with no STP peers
        if (engine.mode == com.mobiletracer.engine.sim.SimMode.SIMULATION && !hasPeerOrTransition) {
            return
        }
        helloTimerHandle = engine.scheduleTimer(
            deviceId = deviceId,
            timerKey = "stp-hello",
            delayMs = helloTimeMs
        ) {
            helloTimerHandle = null
            val currentPorts = portVlansProvider()
            if (currentPorts.isNotEmpty()) {
                var anyChanged = false
                for (inst in instances.values) {
                    if (recomputeRoles(engine, inst)) anyChanged = true
                }
                if (anyChanged) {
                    consecutiveSteadyHellos = 0
                } else {
                    consecutiveSteadyHellos++
                }
                val stillTransitioning = instances.values.any { inst ->
                    inst.ports.values.any { rt ->
                        rt.state == StpPortState.LISTENING ||
                            rt.state == StpPortState.LEARNING ||
                            rt.state == StpPortState.ROOT_INCONSISTENT
                    }
                }
                transmitAllBpdus(activeVlans, portVlansProvider)
                val shouldContinue = engine.mode == com.mobiletracer.engine.sim.SimMode.REALTIME ||
                    stillTransitioning ||
                    consecutiveSteadyHellos < 2
                if (shouldContinue) {
                    ensureHelloTimerRunning(engine, activeVlans, portVlansProvider)
                }
            }
        }
    }

    fun transmitAllBpdus(
        activeVlans: Set<VlanId>,
        portVlansProvider: () -> Map<InterfaceName, Pair<Set<VlanId>, LinkSpeed>>
    ) {
        for (inst in instances.values) {
            transmitBpdusForInstance(inst, activeVlans, portVlansProvider)
        }
    }

    private fun transmitBpdusForInstance(
        inst: StpInstanceState,
        activeVlans: Set<VlanId>,
        portVlansProvider: () -> Map<InterfaceName, Pair<Set<VlanId>, LinkSpeed>>
    ) {
        val activePorts = portVlansProvider()
        val vlanForTag = if (mode == StpMode.MST) VlanId.DEFAULT else VlanId(inst.instanceKey.coerceIn(1, 4094))
        for ((port, rt) in inst.ports) {
            if (port !in activePorts) continue
            // Designated ports (and Root-inconsistent ports still advertising our root view) transmit BPDUs
            if (rt.role != StpPortRole.DESIGNATED) continue
            val bpdu = BpduPacket(
                protocolVersion = mode.protocolVersion,
                vlanId = vlanForTag,
                mstInstance = if (mode == StpMode.MST) inst.instanceKey else 0,
                rootBridgePriority = inst.rootBridgeId.priority,
                rootBridgeMac = inst.rootBridgeId.macAddress,
                rootPathCost = inst.rootPathCost,
                senderBridgePriority = inst.localBridgeId.priority,
                senderBridgeMac = inst.localBridgeId.macAddress,
                senderPortNumber = portNumberOf(port),
                proposal = mode != StpMode.PVST,
                agreement = mode != StpMode.PVST && inst.isRootBridge
            )
            val dstMac = if (mode == StpMode.MST || vlanForTag == VlanId.DEFAULT) {
                MacAddress.STP_MULTICAST
            } else {
                MacAddress.PVST_MULTICAST
            }
            val dot1q = if (mode != StpMode.MST && vlanForTag != VlanId.DEFAULT) Dot1QTag(vlanForTag) else null
            val frame = EthernetFrame(
                srcMac = baseMac,
                dstMac = dstMac,
                payload = bpdu,
                dot1qTag = dot1q
            )
            sendBpdu(port, frame)
        }
    }

    fun stopAllTimers() {
        helloTimerHandle?.cancel()
        helloTimerHandle = null
        instances.values.forEach { inst ->
            inst.ports.values.forEach { it.transitionHandle?.cancel() }
        }
    }

    fun reset() {
        stopAllTimers()
        instances.clear()
        configuredPriorities.clear()
        mstVlanToInstance.clear()
        portConfigs.clear()
        mode = StpMode.RAPID_PVST
    }

    fun formatShowSpanningTree(vlanFilter: VlanId? = null): String = buildString {
        val list = if (vlanFilter != null) {
            listOfNotNull(instances[instanceKeyForVlan(vlanFilter)])
        } else {
            instances.values.sortedBy { it.instanceKey }
        }
        if (list.isEmpty()) {
            appendLine("No spanning tree instance exists.")
            return@buildString
        }
        for (inst in list) {
            val heading = if (mode == StpMode.MST) "MST${inst.instanceKey}" else "VLAN${inst.instanceKey.toString().padStart(4, '0')}"
            appendLine(heading)
            appendLine("  Spanning tree enabled protocol ${mode.displayName}")
            appendLine("  Root ID    Priority    ${inst.rootBridgeId.priority}")
            appendLine("             Address     ${inst.rootBridgeId.macAddress.toCiscoString()}")
            if (inst.isRootBridge) {
                appendLine("             This bridge is the root")
            } else {
                appendLine("             Cost        ${inst.rootPathCost}")
                appendLine("             Port        ${inst.rootPort?.shortName ?: "-"}")
            }
            appendLine("  Bridge ID  Priority    ${inst.localBridgeId.priority}  (priority ${inst.localBridgeId.priority - inst.instanceKey} sys-id-ext ${inst.instanceKey})")
            appendLine("             Address     ${inst.localBridgeId.macAddress.toCiscoString()}")
            appendLine()
            appendLine("Interface           Role Sts Cost      Prio.Nbr Type")
            appendLine("------------------- ---- --- --------- -------- --------------------------------")
            for ((port, rt) in inst.ports.entries.sortedBy { it.key }) {
                val cfg = portConfig(port)
                val extras = buildList {
                    add("P2p")
                    if (cfg.portFast) add("Edge")
                    if (rt.state == StpPortState.ROOT_INCONSISTENT) add("*ROOT_Inc")
                }.joinToString(" ")
                appendLine(
                    "${port.shortName.padEnd(19)} ${rt.role.shortLabel.padEnd(4)} ${rt.state.shortLabel.padEnd(4)} ${rt.pathCost.toString().padEnd(9)} ${cfg.portPriority}.${portNumberOf(port).toString().padEnd(4)} $extras"
                )
            }
            appendLine()
        }
    }.trimEnd()

    companion object {
        fun ieeePortCost(speed: LinkSpeed): Int = when (speed) {
            LinkSpeed.MBPS_10 -> 100
            LinkSpeed.MBPS_100 -> 19
            LinkSpeed.MBPS_1000 -> 4
            LinkSpeed.MBPS_10000 -> 2
            LinkSpeed.AUTO -> 19
        }

        private fun portNumberOf(port: InterfaceName): Int {
            val nums = port.slotPort.split('/', '.').mapNotNull { it.toIntOrNull() }
            return nums.lastOrNull() ?: 1
        }

        private fun isBetterRootVector(
            candRoot: BridgeId, candCost: Int, candSender: BridgeId, candSenderPort: Int, candLocalPort: InterfaceName,
            bestRoot: BridgeId, bestCost: Int, bestSender: BridgeId, bestSenderPort: Int, bestLocalPort: InterfaceName?
        ): Boolean {
            if (candRoot != bestRoot) return candRoot < bestRoot
            if (candCost != bestCost) return candCost < bestCost
            if (candSender != bestSender) return candSender < bestSender
            if (candSenderPort != bestSenderPort) return candSenderPort < bestSenderPort
            if (bestLocalPort == null) return true
            return candLocalPort < bestLocalPort
        }

        private fun isBetterDesignatedVector(
            rootA: BridgeId, costA: Int, senderA: BridgeId, portA: Int,
            rootB: BridgeId, costB: Int, senderB: BridgeId, portB: Int
        ): Boolean {
            if (rootA != rootB) return rootA < rootB
            if (costA != costB) return costA < costB
            if (senderA != senderB) return senderA < senderB
            return portA <= portB
        }
    }
}
