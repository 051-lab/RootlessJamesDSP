package me.timschneeberger.rootlessjamesdsp.service

import org.junit.Assert.*
import org.junit.Test

class ProducerRestartTest {
    @Test fun failedStopDoesNotClearShutdownFlagOrStartAnotherProducer() {
        var disposing = true
        var starts = 0
        assertFalse(restartAfterProducerStopped(stop = { false }, restart = { disposing = false; starts++ }))
        assertTrue(disposing); assertEquals(0, starts)
    }

    @Test fun successfulStopPrecedesResetAndReplacementStart() {
        val events = mutableListOf<String>()
        assertTrue(restartAfterProducerStopped(
            stop = { events.add("stopped"); true },
            restart = { events.add("reset"); events.add("started") }))
        assertEquals(listOf("stopped", "reset", "started"), events)
    }
}
