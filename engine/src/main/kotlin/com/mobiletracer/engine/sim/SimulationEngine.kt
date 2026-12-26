package com.mobiletracer.engine.sim

import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.model.InterfaceName
import com.mobiletracer.engine.model.LinkId
import com.mobiletracer.engine.packet.EthernetFrame
import com.mobiletracer.engine.packet.OsiLayer
import com.mobiletracer.engine.topology.NetworkTopology
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.PriorityQueue
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Deterministic discrete-event simulation kernel.
 *
 * All networking events (frame arrivals, MAC/ARP aging timers, ARP retries, ping intervals/timeouts)
 * execute strictly in `(executeAtMs, sequenceId)` order. The kernel has zero Android dependencies
 * and can run either synchronously in headless JUnit tests or asynchronously on [Dispatchers.Default]
 * in realtime mode.
 */
class SimulationEngine(
    val topology: NetworkTopology = NetworkTopology(),
    initialMode: SimMode = SimMode.SIMULATION,
    private val maxTraceHistory: Int = 2_000
) {
    private data class ScheduledEvent(
        val executeAtMs: Long,
        val sequenceId: Long,
        val handle: EventHandle,
        val event: SimEvent
    ) : Comparable<ScheduledEvent> {
        override fun compareTo(other: ScheduledEvent): Int {
            val timeCmp = executeAtMs.compareTo(other.executeAtMs)
            return if (timeCmp != 0) timeCmp else sequenceId.compareTo(other.sequenceId)
        }
    }

    private val lock = Any()
    private val dispatchLock = ReentrantLock()
    private val eventQueue = PriorityQueue<ScheduledEvent>()
    private val sequenceCounter = AtomicLong(0L)
    private val traceCounter = AtomicLong(0L)

    /**
     * Executes [block] while holding the engine's exclusive dispatch lock so CLI mutations,
     * topology edits, and Auto-Grader probes never race with the realtime simulation loop.
     */
    fun <T> withEngineLock(block: () -> T): T = dispatchLock.withLock(block)

    private var _currentTimeMs: Long = 0L
    private var _mode: SimMode = initialMode
    private var _processedEventCount: Long = 0L
    private var _totalFramesTransmitted: Long = 0L
    private var _totalFramesDropped: Long = 0L
    private var realtimeJob: Job? = null

    private val _traceHistory = ArrayDeque<PacketTraceRecord>()

    private val _snapshot = MutableStateFlow(SimulationSnapshot(mode = initialMode))
    val snapshot: StateFlow<SimulationSnapshot> = _snapshot.asStateFlow()

    private val _packetTraces = MutableSharedFlow<PacketTraceRecord>(extraBufferCapacity = 512)
    val packetTraces: SharedFlow<PacketTraceRecord> = _packetTraces.asSharedFlow()

    val currentTimeMs: Long
        get() = synchronized(lock) { _currentTimeMs }

    val mode: SimMode
        get() = synchronized(lock) { _mode }

    val pendingEventCount: Int
        get() = synchronized(lock) { eventQueue.count { !it.handle.isCancelled } }

    val processedEventCount: Long
        get() = synchronized(lock) { _processedEventCount }

    val traceHistory: List<PacketTraceRecord>
        get() = synchronized(lock) { _traceHistory.toList() }

    private val networkEventCounter = AtomicLong(0L)
    private val _networkEvents = ArrayDeque<com.mobiletracer.engine.model.NetworkEventRecord>()

    val networkEvents: List<com.mobiletracer.engine.model.NetworkEventRecord>
        get() = synchronized(lock) { _networkEvents.toList() }

    init {
        topology.attachEngine(this)
    }

    fun recordEvent(
        deviceId: DeviceId,
        category: com.mobiletracer.engine.model.NetworkEventCategory,
        title: String,
        detail: String,
        interfaceName: InterfaceName? = null,
        severity: String = "INFO"
    ): com.mobiletracer.engine.model.NetworkEventRecord {
        return synchronized(lock) {
            val rec = com.mobiletracer.engine.model.NetworkEventRecord(
                eventId = networkEventCounter.incrementAndGet(),
                timestampMs = _currentTimeMs,
                deviceId = deviceId,
                interfaceName = interfaceName,
                category = category,
                severity = severity,
                title = title,
                detail = detail
            )
            if (_networkEvents.size >= 1_000) {
                _networkEvents.removeFirst()
            }
            _networkEvents.addLast(rec)
            rec
        }
    }

    fun clearNetworkEvents() {
        synchronized(lock) { _networkEvents.clear() }
    }

    fun setMode(newMode: SimMode) {
        synchronized(lock) {
            _mode = newMode
            publishSnapshotLocked()
        }
    }

    fun scheduleAfter(delayMs: Long, event: SimEvent): EventHandle {
        require(delayMs >= 0L) { "Event delay must be non-negative, got $delayMs" }
        return synchronized(lock) {
            scheduleAtLocked(_currentTimeMs + delayMs, event)
        }
    }

    fun scheduleAt(timestampMs: Long, event: SimEvent): EventHandle {
        return synchronized(lock) {
            require(timestampMs >= _currentTimeMs) {
                "Cannot schedule event in the past ($timestampMs < $_currentTimeMs)"
            }
            scheduleAtLocked(timestampMs, event)
        }
    }

    fun scheduleTimer(
        deviceId: DeviceId,
        timerKey: String,
        delayMs: Long,
        action: () -> Unit
    ): EventHandle = scheduleAfter(
        delayMs = delayMs,
        event = SimEvent.TimerFired(deviceId = deviceId, timerKey = timerKey, action = action)
    )

    fun recordTrace(
        deviceId: DeviceId,
        interfaceName: InterfaceName?,
        linkId: LinkId?,
        action: PacketTraceAction,
        layer: OsiLayer,
        summary: String,
        frame: EthernetFrame
    ): PacketTraceRecord {
        val record = synchronized(lock) {
            if (action == PacketTraceAction.TRANSMITTED) {
                _totalFramesTransmitted++
            } else if (action == PacketTraceAction.DROPPED) {
                _totalFramesDropped++
            }
            val entry = PacketTraceRecord(
                traceId = traceCounter.incrementAndGet(),
                timestampMs = _currentTimeMs,
                deviceId = deviceId,
                interfaceName = interfaceName,
                linkId = linkId,
                action = action,
                layer = layer,
                protocolTag = frame.protocolTag,
                summary = summary,
                frame = frame
            )
            if (maxTraceHistory > 0) {
                if (_traceHistory.size >= maxTraceHistory) {
                    _traceHistory.removeFirst()
                }
                _traceHistory.addLast(entry)
            }
            publishSnapshotLocked()
            entry
        }
        _packetTraces.tryEmit(record)
        return record
    }

    fun clearTraceHistory() {
        synchronized(lock) {
            _traceHistory.clear()
        }
    }

    /**
     * Executes the single earliest non-cancelled event in the queue and advances [currentTimeMs] to it.
     * Returns the executed [SimEvent], or `null` if the queue is empty.
     */
    fun stepNextEvent(): SimEvent? = dispatchLock.withLock {
        val next = synchronized(lock) {
            val popped = pollNextValidLocked() ?: return@withLock null
            _currentTimeMs = popped.executeAtMs
            _processedEventCount++
            publishSnapshotLocked()
            popped
        }
        dispatchEvent(next.event)
        synchronized(lock) { publishSnapshotLocked() }
        next.event
    }

    /**
     * Advances the simulation clock up to [targetTimeMs], executing every scheduled event whose
     * timestamp is `<= targetTimeMs` in strict chronological/FIFO order.
     *
     * Returns the number of events executed.
     */
    fun advanceTo(targetTimeMs: Long): Int = dispatchLock.withLock {
        var executed = 0
        while (true) {
            val next = synchronized(lock) {
                val peeked = peekNextValidLocked()
                if (peeked == null || peeked.executeAtMs > targetTimeMs) {
                    if (targetTimeMs > _currentTimeMs) {
                        _currentTimeMs = targetTimeMs
                        publishSnapshotLocked()
                    }
                    return@withLock executed
                }
                val popped = eventQueue.poll()
                _currentTimeMs = popped.executeAtMs
                _processedEventCount++
                popped
            }
            dispatchEvent(next.event)
            executed++
        }
        executed
    }

    /**
     * Advances the simulation clock by [deltaMs] milliseconds.
     */
    fun advanceBy(deltaMs: Long): Int {
        require(deltaMs >= 0L) { "deltaMs must be non-negative" }
        return advanceTo(currentTimeMs + deltaMs)
    }

    /**
     * Drains events until either the event queue is empty, [maxTimeMs] is exceeded,
     * or [maxEvents] events have been processed.
     */
    fun runUntilIdle(maxTimeMs: Long = Long.MAX_VALUE, maxEvents: Int = 100_000): Int = dispatchLock.withLock {
        var executed = 0
        while (executed < maxEvents) {
            val next = synchronized(lock) {
                val peeked = peekNextValidLocked()
                if (peeked == null || peeked.executeAtMs > maxTimeMs) {
                    publishSnapshotLocked()
                    return@withLock executed
                }
                val popped = eventQueue.poll()
                _currentTimeMs = popped.executeAtMs
                _processedEventCount++
                popped
            }
            dispatchEvent(next.event)
            executed++
        }
        synchronized(lock) { publishSnapshotLocked() }
        executed
    }

    /**
     * Starts a non-blocking realtime loop on [Dispatchers.Default] that ticks the simulation clock
     * without ever touching the Android main thread.
     */
    fun startRealtimeLoop(
        scope: CoroutineScope,
        tickIntervalMs: Long = 16L,
        timeScale: Double = 1.0
    ) {
        require(tickIntervalMs > 0L) { "tickIntervalMs must be positive" }
        require(timeScale > 0.0) { "timeScale must be positive" }
        stopRealtimeLoop()
        synchronized(lock) {
            _mode = SimMode.REALTIME
            publishSnapshotLocked(runningOverride = true)
        }
        realtimeJob = scope.launch(Dispatchers.Default) {
            var lastWallMs = System.nanoTime() / 1_000_000L
            while (isActive) {
                delay(tickIntervalMs)
                val nowWallMs = System.nanoTime() / 1_000_000L
                val wallDelta = (nowWallMs - lastWallMs).coerceAtLeast(0L)
                lastWallMs = nowWallMs
                val simDelta = (wallDelta * timeScale).toLong().coerceAtLeast(1L)
                if (mode == SimMode.REALTIME) {
                    advanceBy(simDelta)
                }
            }
        }
    }

    fun stopRealtimeLoop() {
        realtimeJob?.cancel()
        realtimeJob = null
        synchronized(lock) {
            publishSnapshotLocked(runningOverride = false)
        }
    }

    /**
     * Resets the clock, pending queue, and traces while preserving the attached topology.
     */
    fun resetClockAndQueue() {
        stopRealtimeLoop()
        synchronized(lock) {
            eventQueue.clear()
            _currentTimeMs = 0L
            _processedEventCount = 0L
            _totalFramesTransmitted = 0L
            _totalFramesDropped = 0L
            _traceHistory.clear()
            publishSnapshotLocked(runningOverride = false)
        }
    }

    private fun scheduleAtLocked(timestampMs: Long, event: SimEvent): EventHandle {
        val seq = sequenceCounter.incrementAndGet()
        val handle = EventHandle(sequenceId = seq, scheduledTimeMs = timestampMs)
        eventQueue.add(
            ScheduledEvent(
                executeAtMs = timestampMs,
                sequenceId = seq,
                handle = handle,
                event = event
            )
        )
        publishSnapshotLocked()
        return handle
    }

    private fun peekNextValidLocked(): ScheduledEvent? {
        while (eventQueue.isNotEmpty() && eventQueue.peek().handle.isCancelled) {
            eventQueue.poll()
        }
        return eventQueue.peek()
    }

    private fun pollNextValidLocked(): ScheduledEvent? {
        val valid = peekNextValidLocked() ?: return null
        eventQueue.poll()
        return valid
    }

    private fun dispatchEvent(event: SimEvent) {
        when (event) {
            is SimEvent.FrameDelivery -> {
                topology.deliverFrame(event)
            }
            is SimEvent.TimerFired -> {
                event.action.invoke()
            }
            is SimEvent.Callback -> {
                event.action.invoke()
            }
        }
    }

    private fun publishSnapshotLocked(runningOverride: Boolean? = null) {
        val isRunning = runningOverride ?: (realtimeJob?.isActive == true)
        _snapshot.value = SimulationSnapshot(
            currentTimeMs = _currentTimeMs,
            mode = _mode,
            isRunning = isRunning,
            pendingEventCount = eventQueue.count { !it.handle.isCancelled },
            processedEventCount = _processedEventCount,
            totalFramesTransmitted = _totalFramesTransmitted,
            totalFramesDropped = _totalFramesDropped
        )
    }
}
