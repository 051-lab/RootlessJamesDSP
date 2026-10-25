package me.timschneeberger.rootlessjamesdsp.service

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DarwinAudioHandoffTest {
    @Test fun busyRetainsReplacementAndSilencesOnlySubmittedSamplesUntilCommit() {
        val handoff = DarwinAudioHandoff<String>(); val retired = mutableListOf<String>()
        handoff.offer("replacement")
        assertEquals(DarwinCommitResult.BUSY, handoff.attempt({ DarwinCommitResult.BUSY }, retired::add))
        val floats = floatArrayOf(1f, 2f, 3f, 99f); val shorts = shortArrayOf(1, 2, 3, 99)
        assertTrue(handoff.silence(floats, 3)); assertTrue(handoff.silence(shorts, 3))
        assertArrayEquals(floatArrayOf(0f, 0f, 0f, 99f), floats, 0f)
        assertArrayEquals(shortArrayOf(0, 0, 0, 99), shorts); assertTrue(retired.isEmpty())
        assertEquals(DarwinCommitResult.APPLIED, handoff.attempt({ assertEquals("replacement", it); DarwinCommitResult.APPLIED }, retired::add))
        assertFalse(handoff.isWaiting); assertFalse(handoff.silence(floats, 3)); assertNull(handoff.abandon())
        assertTrue(retired.isEmpty())
    }

    @Test fun staleAndFailedReplacementRetireExactlyOnce() {
        for (status in listOf(DarwinCommitResult.STALE, DarwinCommitResult.FAILED)) {
            val handoff = DarwinAudioHandoff<String>(); val retired = mutableListOf<String>()
            handoff.offer("replacement")
            assertEquals(status, handoff.attempt({ status }, retired::add))
            assertEquals(listOf("replacement"), retired); assertNull(handoff.abandon()); assertFalse(handoff.isWaiting)
        }
    }

    @Test fun exceptionBeforeCommitLeavesOwnershipForProducerFinally() {
        val handoff = DarwinAudioHandoff<String>()
        handoff.offer("selected-before-write")
        assertThrows(IllegalStateException::class.java) { handoff.attempt({ error("I/O failed") }, { error("Not retired yet") }) }
        assertEquals("selected-before-write", handoff.abandon()); assertNull(handoff.abandon())
    }

    @Test(timeout = 15000) fun heldRequestGateReturnsBusyWithoutEnteringCommit() {
        val gate = DarwinRequestGate("latest"); val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val holder = executor.submit<Boolean> { gate.runIfCurrent("latest") {
                entered.countDown(); check(release.await(5, TimeUnit.SECONDS))
            } }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val attempt = executor.submit<DarwinCommitResult> { gate.tryCommit("latest") { error("Held gate entered") } }
            assertEquals(DarwinCommitResult.BUSY, attempt.get(1, TimeUnit.SECONDS))
            release.countDown(); assertTrue(holder.get(5, TimeUnit.SECONDS))
            assertEquals(DarwinCommitResult.APPLIED, gate.tryCommit("latest") { DarwinCommitResult.APPLIED })
        } finally { release.countDown(); executor.shutdownNow(); assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS)) }
    }

    @Test fun staleClosedAndNativeBusyDoNotPublishMetadata() {
        val gate = DarwinRequestGate("latest"); var publications = 0
        assertEquals(DarwinCommitResult.STALE, gate.tryCommit("old") { publications++; DarwinCommitResult.APPLIED })
        assertEquals(DarwinCommitResult.BUSY, gate.tryCommit("latest") { DarwinCommitResult.BUSY })
        assertEquals(0, publications); assertTrue(gate.isCurrent("latest"))
        gate.close()
        assertEquals(DarwinCommitResult.STALE, gate.tryCommit("latest") { publications++; DarwinCommitResult.APPLIED })
        assertEquals(0, publications)
    }
    @Test fun fadesOutThenMutesBusyBuffersThenFadesInReplacement() {
        val handoff = DarwinAudioHandoff<String>(); handoff.offer("new")
        val old = floatArrayOf(.25f,.25f,.25f,.25f,99f,99f)
        me.timschneeberger.rootlessjamesdsp.dsp.DarwinOversampling.fadeTail(old, 2, 4)
        assertArrayEquals(floatArrayOf(.25f,.25f,0f,0f,99f,99f), old, 0f)
        handoff.attempt({ DarwinCommitResult.BUSY }, { error("Still owned") })
        assertTrue(handoff.silence(old, 4))
        assertArrayEquals(floatArrayOf(0f,0f,0f,0f,99f,99f), old, 0f)
        handoff.attempt({ DarwinCommitResult.APPLIED }, { error("Now active") })
        val replacement = floatArrayOf(.5f,.5f,.5f,.5f,99f,99f)
        assertFalse(handoff.silence(replacement, 4))
        me.timschneeberger.rootlessjamesdsp.dsp.DarwinOversampling.fadeHead(replacement, 2, 4)
        assertArrayEquals(floatArrayOf(0f,0f,.5f,.5f,99f,99f), replacement, 0f)
    }

    @Test fun retirementFailureLeavesOwnershipForFinallyCleanup() {
        val handoff = DarwinAudioHandoff<String>(); handoff.offer("incoming")
        assertThrows(IllegalStateException::class.java) {
            handoff.attempt({ DarwinCommitResult.STALE }, { error("Retirement failed") })
        }
        assertEquals("incoming", handoff.abandon()); assertNull(handoff.abandon())
    }

}
