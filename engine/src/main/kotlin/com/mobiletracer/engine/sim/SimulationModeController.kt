package com.mobiletracer.engine.sim

import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.LinkId
import com.mobiletracer.engine.packet.EthernetFrame
import com.mobiletracer.engine.packet.OsiLayer
import com.mobiletracer.engine.packet.OsiLayerDetail
import kotlinx.serialization.Serializable
import java.util.concurrent.atomic.AtomicLong

/**
 * Captured packet flight & device processing step for Simulation Mode animation and PDU inspection.
 */
@Serializable
data class SimulationPacketHop(
    val hopId: Long,
    val timestampMs: Long,
    val sourceDeviceId: DeviceId,
    val sourceInterface: InterfaceName,
    val targetDeviceId: DeviceId,
    val targetInterface: InterfaceName,
    val linkId: LinkId,
    val protocolTag: String,
    val summary: String,
    val isDropped: Boolean,
    val dropReason: String?,
    val frame: EthernetFrame,
    val inboundOsiDetails: List<OsiLayerDetail>,
    val outboundActions: List<String>,
    val outboundFrame: EthernetFrame? = null,
    val mutations: List<com.mobiletracer.engine.packet.PacketFieldMutation> = emptyList(),
    val pipelineStages: List<com.mobiletracer.engine.packet.DevicePipelineStage> = emptyList()
)

/**
 * Full 7-layer OSI presentation item for the PDU Inspector (Layers 7 down to 1).
 */
data class OsiStackRow(
    val layer: OsiLayer,
    val active: Boolean,
    val protocol: String,
    val summary: String,
    val fields: Map<String, String>
)

/**
 * Pure-Kotlin Simulation Mode controller driving event-by-event forward/backward stepping,
 * protocol filtering, and Layer 1–7 PDU inspection directly from real [SimulationEngine] events.
 */
class SimulationModeController(
    private val engine: SimulationEngine
) {
    private val hopCounter = AtomicLong(0L)
    private val capturedHops = mutableListOf<SimulationPacketHop>()
    private var cursorIndex: Int = -1

    val visibleProtocols: MutableSet<String> = DEFAULT_PROTOCOLS.toMutableSet()

    val allCapturedHops: List<SimulationPacketHop> get() = capturedHops.toList()

    val filteredHops: List<SimulationPacketHop>
        get() = capturedHops.filter { normalizeProtocolKey(it.protocolTag) in visibleProtocols }

    val currentHop: SimulationPacketHop?
        get() {
            val list = filteredHops
            return list.getOrNull(cursorIndex)
        }

    val currentCursorPosition: Int get() = cursorIndex

    fun setProtocolVisible(protocol: String, visible: Boolean) {
        val key = normalizeProtocolKey(protocol)
        if (visible) visibleProtocols.add(key) else visibleProtocols.remove(key)
        val filtered = filteredHops
        cursorIndex = cursorIndex.coerceIn(-1, filtered.lastIndex)
    }

    fun setVisibleProtocols(protocols: Set<String>) {
        visibleProtocols.clear()
        protocols.forEach { visibleProtocols.add(normalizeProtocolKey(it)) }
        cursorIndex = cursorIndex.coerceIn(-1, filteredHops.lastIndex)
    }

    fun enterSimulationMode() {
        engine.stopRealtimeLoop()
        engine.setMode(SimMode.SIMULATION)
    }

    fun clearTimeline() {
        capturedHops.clear()
        cursorIndex = -1
    }

    /**
     * Steps forward one visible packet event:
     * - If the user previously stepped backward, advances the cursor through already-captured hops.
     * - Otherwise advances the live [SimulationEngine] until the next [SimEvent.FrameDelivery]
     *   matching [visibleProtocols] executes, capturing its full inbound/outbound OSI details,
     *   real Before/After frame mutations, and ordered device processing pipeline stages.
     */
    fun stepForward(maxInternalSteps: Int = 500): SimulationPacketHop? {
        val existingFiltered = filteredHops
        if (cursorIndex + 1 < existingFiltered.size) {
            cursorIndex++
            return existingFiltered[cursorIndex]
        }

        var steps = 0
        while (steps < maxInternalSteps) {
            steps++
            val traceCountBefore = engine.traceHistory.size
            val nextEvent = engine.stepNextEvent() ?: return null

            if (nextEvent is SimEvent.FrameDelivery) {
                val newTraces = engine.traceHistory.drop(traceCountBefore)
                val targetTraces = newTraces.filter { it.deviceId == nextEvent.targetDeviceId }
                val droppedTrace = targetTraces.firstOrNull { it.action == PacketTraceAction.DROPPED }
                val outboundTrace = targetTraces.lastOrNull { it.action == PacketTraceAction.TRANSMITTED }
                    ?: targetTraces.lastOrNull {
                        it.action == PacketTraceAction.FORWARDED || it.action == PacketTraceAction.FLOODED
                    }
                val outboundNotes = targetTraces.map {
                    "${it.action.name} (${it.interfaceName?.shortName ?: "-"}): ${it.summary}"
                }

                val l1Detail = OsiLayerDetail(
                    layer = OsiLayer.LAYER_1_PHYSICAL,
                    protocol = "Physical Media",
                    summary = "${nextEvent.sourceDeviceId.value}:${nextEvent.sourceInterface.shortName} -> ${nextEvent.targetDeviceId.value}:${nextEvent.ingressInterface.shortName}",
                    fields = mapOf(
                        "Link ID" to nextEvent.linkId.value,
                        "Source Port" to "${nextEvent.sourceDeviceId.value} ${nextEvent.sourceInterface.canonical}",
                        "Destination Port" to "${nextEvent.targetDeviceId.value} ${nextEvent.ingressInterface.canonical}",
                        "Sent At" to "${nextEvent.sentAtMs} ms",
                        "Arrived At" to "${engine.currentTimeMs} ms",
                        "Wire Frame Size" to "${nextEvent.frame.wireSizeBytes} bytes"
                    )
                )

                val allOsi = listOf(l1Detail) + nextEvent.frame.toOsiDetails()
                val outFrame = outboundTrace?.frame
                val mutations = if (outFrame != null) {
                    com.mobiletracer.engine.packet.WirePacketCodec.diffFrames(nextEvent.frame, outFrame)
                } else {
                    emptyList()
                }
                val stages = buildPipelineStages(nextEvent, targetTraces, mutations)

                val hop = SimulationPacketHop(
                    hopId = hopCounter.incrementAndGet(),
                    timestampMs = engine.currentTimeMs,
                    sourceDeviceId = nextEvent.sourceDeviceId,
                    sourceInterface = nextEvent.sourceInterface,
                    targetDeviceId = nextEvent.targetDeviceId,
                    targetInterface = nextEvent.ingressInterface,
                    linkId = nextEvent.linkId,
                    protocolTag = nextEvent.frame.protocolTag,
                    summary = nextEvent.frame.toOsiDetails().lastOrNull()?.summary ?: nextEvent.frame.protocolTag,
                    isDropped = droppedTrace != null,
                    dropReason = droppedTrace?.summary,
                    frame = nextEvent.frame,
                    inboundOsiDetails = allOsi,
                    outboundActions = outboundNotes,
                    outboundFrame = outFrame,
                    mutations = mutations,
                    pipelineStages = stages
                )
                capturedHops.add(hop)

                if (normalizeProtocolKey(hop.protocolTag) in visibleProtocols) {
                    val nowFiltered = filteredHops
                    cursorIndex = nowFiltered.lastIndex
                    return hop
                }
            }
        }
        return null
    }

    private fun buildPipelineStages(
        delivery: SimEvent.FrameDelivery,
        targetTraces: List<PacketTraceRecord>,
        mutations: List<com.mobiletracer.engine.packet.PacketFieldMutation>
    ): List<com.mobiletracer.engine.packet.DevicePipelineStage> {
        val stages = mutableListOf<com.mobiletracer.engine.packet.DevicePipelineStage>()
        var idx = 1
        stages.add(
            com.mobiletracer.engine.packet.DevicePipelineStage(
                stageNumber = idx++,
                stageName = "Physical Frame Arrival",
                layer = OsiLayer.LAYER_1_PHYSICAL,
                outcome = "PASS",
                detail = "Arrived on ${delivery.targetDeviceId.value}:${delivery.ingressInterface.canonical} (${delivery.frame.wireSizeBytes} bytes, FCS=${if (delivery.frame.fcsValid) "OK" else "BAD"})"
            )
        )
        for (tr in targetTraces) {
            val outcome = when (tr.action) {
                PacketTraceAction.DROPPED -> "DROP"
                PacketTraceAction.DELIVERED_LOCAL -> "DELIVER"
                PacketTraceAction.TRANSMITTED, PacketTraceAction.FORWARDED, PacketTraceAction.FLOODED ->
                    if (mutations.isNotEmpty()) "MODIFY" else "PASS"
                PacketTraceAction.RECEIVED -> "PASS"
            }
            val stageTitle = when (tr.action) {
                PacketTraceAction.RECEIVED -> "Ingress Inspection (${tr.interfaceName?.shortName ?: "-"})"
                PacketTraceAction.FORWARDED -> "Forwarding Decision (${tr.interfaceName?.shortName ?: "-"})"
                PacketTraceAction.FLOODED -> "VLAN Broadcast / Unknown Unicast Flood"
                PacketTraceAction.TRANSMITTED -> "Egress Serialization (${tr.interfaceName?.shortName ?: "-"})"
                PacketTraceAction.DELIVERED_LOCAL -> "Local Stack Delivery"
                PacketTraceAction.DROPPED -> "Packet Dropped"
            }
            stages.add(
                com.mobiletracer.engine.packet.DevicePipelineStage(
                    stageNumber = idx++,
                    stageName = stageTitle,
                    layer = tr.layer,
                    outcome = outcome,
                    detail = tr.summary
                )
            )
        }
        for (m in mutations) {
            stages.add(
                com.mobiletracer.engine.packet.DevicePipelineStage(
                    stageNumber = idx++,
                    stageName = "Header Mutation: ${m.field}",
                    layer = if (m.layer.contains("Layer 2")) OsiLayer.LAYER_2_DATA_LINK else OsiLayer.LAYER_3_NETWORK,
                    outcome = "MODIFY",
                    detail = "${m.beforeValue} → ${m.afterValue} (${m.explanation})"
                )
            )
        }
        return stages
    }

    /**
     * Steps backward one visible packet hop in the captured simulation timeline.
     */
    fun stepBackward(): SimulationPacketHop? {
        val list = filteredHops
        if (list.isEmpty() || cursorIndex <= 0) {
            return list.firstOrNull()
        }
        cursorIndex--
        return list[cursorIndex]
    }

    fun selectHop(hopId: Long): SimulationPacketHop? {
        val list = filteredHops
        val idx = list.indexOfFirst { it.hopId == hopId }
        if (idx >= 0) {
            cursorIndex = idx
            return list[idx]
        }
        return null
    }

    companion object {
        val DEFAULT_PROTOCOLS: Set<String> = linkedSetOf(
            "ICMP", "ICMPV6", "ARP",
            "STP", "DTP", "VTP", "LACP", "PAGP", "CDP", "LLDP",
            "OSPF", "EIGRP", "BGP",
            "DHCP", "DNS", "HSRP", "VRRP",
            "SSH", "TELNET", "GRE", "ESP",
            "TACACS+", "RADIUS", "TCP", "UDP"
        )

        fun normalizeProtocolKey(tag: String): String = when (tag.uppercase()) {
            "RSTP", "MSTP", "STP" -> "STP"
            "PAGP" -> "PAGP"
            else -> tag.uppercase()
        }

        /**
         * Expands a [SimulationPacketHop]'s captured details into a full Layer 7 -> Layer 1 OSI stack view.
         */
        fun buildFullOsiStack(hop: SimulationPacketHop): List<OsiStackRow> {
            val byLayer = hop.inboundOsiDetails.groupBy { it.layer }
            return OsiLayer.entries.sortedByDescending { it.number }.map { layer ->
                val details = byLayer[layer].orEmpty()
                if (details.isEmpty()) {
                    OsiStackRow(
                        layer = layer,
                        active = false,
                        protocol = "—",
                        summary = "Not active for ${hop.protocolTag} PDU",
                        fields = emptyMap()
                    )
                } else {
                    val combinedProto = details.joinToString(" / ") { it.protocol }
                    val combinedSummary = details.joinToString(" | ") { it.summary }
                    val mergedFields = linkedMapOf<String, String>()
                    for (d in details) {
                        for ((k, v) in d.fields) {
                            mergedFields["${d.protocol}: $k"] = v
                        }
                    }
                    OsiStackRow(
                        layer = layer,
                        active = true,
                        protocol = combinedProto,
                        summary = combinedSummary,
                        fields = mergedFields
                    )
                }
            }
        }
    }
}
