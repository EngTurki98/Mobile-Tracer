package com.mobiletracer.engine

import com.mobiletracer.engine.model.DeviceId
import com.mobiletracer.engine.sim.SimEvent
import com.mobiletracer.engine.sim.SimulationEngine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SimulationKernelTest {

    @Test
    fun `SimulationEngine executes events in strict timestamp and FIFO tie-break order`() {
        val engine = SimulationEngine()
        val order = mutableListOf<String>()

        engine.scheduleAfter(50L, SimEvent.Callback("t50") { order.add("t50") })
        engine.scheduleAfter(10L, SimEvent.Callback("t10-a") { order.add("t10-a") })
        engine.scheduleAfter(10L, SimEvent.Callback("t10-b") { order.add("t10-b") })
        engine.scheduleAfter(25L, SimEvent.Callback("t25") { order.add("t25") })

        val executed = engine.runUntilIdle()
        assertEquals(4, executed)
        assertEquals(listOf("t10-a", "t10-b", "t25", "t50"), order)
        assertEquals(50L, engine.currentTimeMs)
    }

    @Test
    fun `Cancelled timers are skipped cleanly and never execute`() {
        val engine = SimulationEngine()
        val fired = mutableListOf<String>()
        val dev = DeviceId("SW1")

        val handle1 = engine.scheduleTimer(dev, "t1", 100L) { fired.add("t1") }
        engine.scheduleTimer(dev, "t2", 200L) { fired.add("t2") }
        handle1.cancel()

        assertEquals(1, engine.pendingEventCount)
        engine.runUntilIdle()
        assertEquals(listOf("t2"), fired)
        assertEquals(200L, engine.currentTimeMs)
        assertNull(engine.stepNextEvent())
    }

    @Test
    fun `stepNextEvent and advanceTo support deterministic Simulation Mode stepping`() {
        val engine = SimulationEngine()
        val log = mutableListOf<Long>()

        engine.scheduleAfter(15L, SimEvent.Callback("e1") { log.add(engine.currentTimeMs) })
        engine.scheduleAfter(40L, SimEvent.Callback("e2") { log.add(engine.currentTimeMs) })
        engine.scheduleAfter(90L, SimEvent.Callback("e3") { log.add(engine.currentTimeMs) })

        engine.stepNextEvent()
        assertEquals(15L, engine.currentTimeMs)
        assertEquals(listOf(15L), log)

        val count = engine.advanceTo(50L)
        assertEquals(1, count)
        assertEquals(50L, engine.currentTimeMs)
        assertEquals(listOf(15L, 40L), log)

        engine.advanceTo(100L)
        assertEquals(listOf(15L, 40L, 90L), log)
    }
}
