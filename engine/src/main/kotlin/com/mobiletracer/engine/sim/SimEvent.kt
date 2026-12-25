package com.mobiletracer.engine.sim

import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.LinkId
import com.mobiletracer.engine.packet.EthernetFrame
import com.mobiletracer.engine.packet.OsiLayer
import kotlinx.serialization.Serializable

/**
 * Simulation execution mode.
 * - [REALTIME]: clock advances smoothly with wall-clock time on `Dispatchers.Default`.
 * - [SIMULATION]: clock pauses and advances strictly on discrete event steps.
 */
@Serializable
enum class SimMode {
    REALTIME,
    SIMULATION
}

/**
 * Handle returned when scheduling an event, allowing cancellation (e.g. timer reset or stop).
 */
class EventHandle internal constructor(
    val sequenceId: Long,
    val scheduledTimeMs: Long
) {
    @Volatile
    var isCancelled: Boolean = false
        internal set

    fun cancel() {
        isCancelled = true
    }
}

/**
 * Core events processed by the discrete-event simulation kernel.
 */
sealed interface SimEvent {
    /**
     * An [EthernetFrame] arrives at [targetDeviceId] on [ingressInterface] after traversing [linkId].
     */
    data class FrameDelivery(
        val linkId: LinkId,
        val sourceDeviceId: DeviceId,
        val sourceInterface: InterfaceName,
        val targetDeviceId: DeviceId,
        val ingressInterface: InterfaceName,
        val frame: EthernetFrame,
        val sentAtMs: Long
    ) : SimEvent

    /**
     * A scheduled protocol or device timer firing (e.g. MAC aging, ARP retry, ping timeout).
     */
    data class TimerFired(
        val deviceId: DeviceId,
        val timerKey: String,
        val action: () -> Unit
    ) : SimEvent

    /**
     * A topology-level callback scheduled on the simulation timeline.
     */
    data class Callback(
        val description: String,
        val action: () -> Unit
    ) : SimEvent
}

@Serializable
enum class PacketTraceAction {
    TRANSMITTED,
    RECEIVED,
    FORWARDED,
    FLOODED,
    DELIVERED_LOCAL,
    DROPPED
}

/**
 * Immutable audit record emitted every time a frame is transmitted, received, forwarded,
 * flooded, delivered locally, or dropped in the simulation. Powers Simulation Mode & PDU Inspector.
 */
@Serializable
data class PacketTraceRecord(
    val traceId: Long,
    val timestampMs: Long,
    val deviceId: DeviceId,
    val interfaceName: InterfaceName?,
    val linkId: LinkId?,
    val action: PacketTraceAction,
    val layer: OsiLayer,
    val protocolTag: String,
    val summary: String,
    val frame: EthernetFrame
)

/**
 * Read-only snapshot of the simulation engine's clock and counters for UI observation.
 */
@Serializable
data class SimulationSnapshot(
    val currentTimeMs: Long = 0L,
    val mode: SimMode = SimMode.SIMULATION,
    val isRunning: Boolean = false,
    val pendingEventCount: Int = 0,
    val processedEventCount: Long = 0L,
    val totalFramesTransmitted: Long = 0L,
    val totalFramesDropped: Long = 0L
)
