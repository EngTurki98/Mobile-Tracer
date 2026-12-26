package com.mobiletracer.engine.l3

import com.mobiletracer.engine.model.Ipv4Address
import com.mobiletracer.engine.sim.EventHandle
import kotlinx.serialization.Serializable

@Serializable
enum class PingReplyStatus {
    SUCCESS,
    REQUEST_TIMED_OUT,
    DESTINATION_UNREACHABLE,
    TTL_EXCEEDED
}

@Serializable
data class PingProbeResult(
    val sequence: Int,
    val status: PingReplyStatus,
    val responderIp: Ipv4Address? = null,
    val bytes: Int = 0,
    val rttMs: Long? = null,
    val ttl: Int? = null,
    val detail: String = ""
)

@Serializable
data class PingSummary(
    val targetIp: Ipv4Address,
    val sent: Int,
    val received: Int,
    val lost: Int,
    val lossPercent: Int,
    val minRttMs: Long?,
    val maxRttMs: Long?,
    val avgRttMs: Long?,
    val probes: List<PingProbeResult>
) {
    val isCompleteSuccess: Boolean get() = sent > 0 && received == sent
    val isPartialOrFullSuccess: Boolean get() = received > 0

    fun formatPcOutput(): String = buildString {
        appendLine("Pinging ${targetIp.toDottedDecimal()} with 32 bytes of data:")
        appendLine()
        for (probe in probes) {
            when (probe.status) {
                PingReplyStatus.SUCCESS -> {
                    val rttStr = if ((probe.rttMs ?: 0L) < 1L) "<1ms" else "${probe.rttMs}ms"
                    appendLine(
                        "Reply from ${probe.responderIp}: bytes=${probe.bytes} time=$rttStr TTL=${probe.ttl}"
                    )
                }
                PingReplyStatus.REQUEST_TIMED_OUT -> appendLine("Request timed out.")
                PingReplyStatus.DESTINATION_UNREACHABLE ->
                    appendLine("Reply from ${probe.responderIp ?: targetIp}: Destination host unreachable.")
                PingReplyStatus.TTL_EXCEEDED ->
                    appendLine("Reply from ${probe.responderIp ?: targetIp}: TTL expired in transit.")
            }
        }
        appendLine()
        appendLine("Ping statistics for ${targetIp.toDottedDecimal()}:")
        appendLine("    Packets: Sent = $sent, Received = $received, Lost = $lost ($lossPercent% loss),")
        if (minRttMs != null && maxRttMs != null && avgRttMs != null) {
            appendLine("Approximate round trip times in milli-seconds:")
            appendLine("    Minimum = ${minRttMs}ms, Maximum = ${maxRttMs}ms, Average = ${avgRttMs}ms")
        }
    }
}

/**
 * Tracks a live ICMP Echo Request/Reply ping session driven purely by discrete-event simulation packets.
 */
class PingSession(
    val identifier: Int,
    val targetIp: Ipv4Address,
    val totalCount: Int,
    val payloadBytes: Int = 32,
    val timeoutMs: Long = 2_000L,
    val intervalMs: Long = 1_000L,
    val ttl: Int = 128,
    private val onProbeComplete: (PingProbeResult) -> Unit = {},
    private val onSessionComplete: (PingSummary) -> Unit = {}
) {
    internal data class InFlightProbe(
        val sequence: Int,
        val sentAtMs: Long,
        var timeoutHandle: EventHandle? = null
    )

    internal val inFlight = LinkedHashMap<Int, InFlightProbe>()
    internal val scheduledSendHandles = mutableListOf<EventHandle>()
    private val results = mutableListOf<PingProbeResult>()
    var sentCount: Int = 0
        internal set

    var isFinished: Boolean = false
        private set

    val probes: List<PingProbeResult>
        get() = results.sortedBy { it.sequence }

    fun cancel(): PingSummary {
        if (!isFinished) {
            isFinished = true
            scheduledSendHandles.forEach { it.cancel() }
            inFlight.values.forEach { it.timeoutHandle?.cancel() }
            inFlight.clear()
            val summary = buildSummary()
            onSessionComplete(summary)
            return summary
        }
        return buildSummary()
    }

    internal fun recordProbeResult(result: PingProbeResult) {
        if (isFinished) return
        inFlight.remove(result.sequence)?.timeoutHandle?.cancel()
        if (results.any { it.sequence == result.sequence }) return
        results.add(result)
        onProbeComplete(result)
        if (results.size >= totalCount) {
            isFinished = true
            scheduledSendHandles.forEach { it.cancel() }
            onSessionComplete(buildSummary())
        }
    }

    fun buildSummary(): PingSummary {
        val sorted = probes
        val received = sorted.count { it.status == PingReplyStatus.SUCCESS }
        val sent = maxOf(sentCount, sorted.size)
        val lost = (sent - received).coerceAtLeast(0)
        val lossPct = if (sent == 0) 0 else ((lost * 100.0) / sent).toInt()
        val rtts = sorted.mapNotNull { it.rttMs }
        return PingSummary(
            targetIp = targetIp,
            sent = sent,
            received = received,
            lost = lost,
            lossPercent = lossPct,
            minRttMs = rtts.minOrNull(),
            maxRttMs = rtts.maxOrNull(),
            avgRttMs = if (rtts.isEmpty()) null else rtts.sum() / rtts.size,
            probes = sorted
        )
    }
}

@Serializable
data class TracertHop(
    val hopNumber: Int,
    val responderIp: Ipv4Address?,
    val rttMs: Long?,
    val reachedDestination: Boolean,
    val timedOut: Boolean
) {
    fun formatLine(): String {
        val hopCol = hopNumber.toString().padStart(3)
        return if (timedOut || responderIp == null) {
            "$hopCol     *        *        *     Request timed out."
        } else {
            val rttStr = if ((rttMs ?: 0L) < 1L) "<1 ms" else "${rttMs} ms"
            "$hopCol   ${rttStr.padStart(6)}   ${rttStr.padStart(6)}   ${rttStr.padStart(6)}  $responderIp"
        }
    }
}
