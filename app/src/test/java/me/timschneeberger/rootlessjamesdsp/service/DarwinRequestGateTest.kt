package me.timschneeberger.rootlessjamesdsp.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class DarwinRequestGateTest {
    @Test
    fun commitsDisabledToEnabled() {
        val disabled = Config("disabled", false)
        val enabled = Config("enabled", true)
        val gate = DarwinRequestGate(disabled)
        var active = disabled

        gate.request(enabled)

        assertTrue(gate.runIfCurrent(enabled) { active = enabled })
        assertEquals(enabled, active)
    }

    @Test
    fun commitsEnabledReplacementAndRejectsSupersededBuild() {
        val first = Config("first", true)
        val replacement = Config("replacement", true)
        val gate = DarwinRequestGate(first)
        var active = first

        gate.request(replacement)

        assertFalse(gate.runIfCurrent(first) { active = first })
        assertTrue(gate.runIfCurrent(replacement) { active = replacement })
        assertEquals(replacement, active)
    }

    @Test
    fun commitsEnabledToDisabled() {
        val enabled = Config("enabled", true)
        val disabled = Config("disabled", false)
        val gate = DarwinRequestGate(enabled)
        var active = enabled

        gate.request(disabled)

        assertTrue(gate.runIfCurrent(disabled) { active = disabled })
        assertEquals(disabled, active)
    }

    @Test
    fun staleBuildCannotPublishAfterNewerRequest() {
        val stale = Config("stale", true)
        val latest = Config("latest", true)
        val gate = DarwinRequestGate<Config>()
        var published: Config? = null

        gate.request(stale)
        gate.request(latest)

        assertFalse(gate.runIfCurrent(stale) { published = stale })
        assertTrue(gate.runIfCurrent(latest) { published = latest })
        assertEquals(latest, published)
    }

    @Test
    fun invalidReplacementRestoresActiveRequestAndAllowsRetry() {
        val active = Config("active", true)
        val invalid = Config("invalid", true)
        val retry = Config("retry", true)
        val gate = DarwinRequestGate(active)
        var committed = active

        gate.request(invalid)

        assertTrue(gate.restoreIfCurrent(invalid, active))
        assertTrue(gate.isCurrent(active))
        assertFalse(gate.runIfCurrent(invalid) { committed = invalid })

        gate.request(retry)
        assertTrue(gate.runIfCurrent(retry) { committed = retry })
        assertEquals(retry, committed)
    }

    @Test
    fun newerRequestCannotOvertakeCurrentCommit() {
        val first = Config("first", true)
        val latest = Config("latest", true)
        val gate = DarwinRequestGate(first)
        val commitEntered = CountDownLatch(1)
        val releaseCommit = CountDownLatch(1)
        val commitFinished = CountDownLatch(1)
        val requestStarted = CountDownLatch(1)
        val requestFinished = CountDownLatch(1)
        val commitSucceeded = AtomicBoolean(false)

        val commitThread = thread {
            commitSucceeded.set(gate.runIfCurrent(first) {
                commitEntered.countDown()
                releaseCommit.await(5, TimeUnit.SECONDS)
            })
            commitFinished.countDown()
        }
        assertTrue(commitEntered.await(5, TimeUnit.SECONDS))

        val requestThread = thread {
            requestStarted.countDown()
            gate.request(latest)
            requestFinished.countDown()
        }
        assertTrue(requestStarted.await(5, TimeUnit.SECONDS))
        assertFalse(requestFinished.await(100, TimeUnit.MILLISECONDS))

        releaseCommit.countDown()
        assertTrue(commitFinished.await(5, TimeUnit.SECONDS))
        assertTrue(requestFinished.await(5, TimeUnit.SECONDS))
        commitThread.join()
        requestThread.join()

        assertTrue(commitSucceeded.get())
        assertTrue(gate.isCurrent(latest))
    }

    @Test fun closeRejectsLateRequestsPublicationAndRestore() {
        val active = Config("active", true)
        val late = Config("late", true)
        val gate = DarwinRequestGate(active)
        gate.close()
        assertFalse(gate.request(late))
        assertFalse(gate.isCurrent(active)); assertFalse(gate.isCurrent(late))
        assertFalse(gate.restoreIfCurrent(late, active))
        assertFalse(gate.runIfCurrent(active) { error("Closed publication") })
        assertFalse(gate.runIfCurrent(late) { error("Reopened publication") })
        gate.close()
        assertFalse(gate.request(active))
    }

    @Test fun closeDoesNotLetLateRequestClearPendingOwnership() {
        val active = Config("active", true)
        val gate = DarwinRequestGate(active)
        val pending = java.util.concurrent.atomic.AtomicReference(active)
        gate.close()
        org.junit.Assert.assertNull(gate.request(Config("late", true)) { pending.getAndSet(null) })
        assertEquals(active, pending.get())
    }

    @Test(timeout = 15000) fun closeWaitsForAdmittedPublisherBeforeFinalPendingDrain() {
        val active = Config("active", true)
        val gate = DarwinRequestGate(active)
        val pending = java.util.concurrent.atomic.AtomicReference<Config?>()
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val closing = CountDownLatch(1)
        val executor = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val publication = executor.submit<Boolean> {
                gate.runIfCurrent(active) {
                    entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); pending.set(active)
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val shutdown = executor.submit<Config?> {
                closing.countDown(); gate.close(); pending.getAndSet(null)
            }
            assertTrue(closing.await(5, TimeUnit.SECONDS))
            org.junit.Assert.assertThrows(java.util.concurrent.TimeoutException::class.java) {
                shutdown.get(100, TimeUnit.MILLISECONDS)
            }
            release.countDown()
            assertTrue(publication.get(5, TimeUnit.SECONDS))
            assertEquals(active, shutdown.get(5, TimeUnit.SECONDS))
            org.junit.Assert.assertNull(pending.get())
            assertFalse(gate.runIfCurrent(active) { pending.set(active) })
        } finally { release.countDown(); executor.shutdownNow(); assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS)) }
    }

    @Test fun replacementRetiresTransferredPendingBeforeReturningOutsideGateLock() {
        val old = Config("old", true); val latest = Config("latest", true)
        val gate = DarwinRequestGate(old)
        var pending: Config? = old
        val events = mutableListOf<String>()
        assertTrue(gate.replaceRequest(latest,
            takePending = { events.add("taken"); pending.also { pending = null } },
            dispose = {
                assertFalse(gate.lock.isHeldByCurrentThread)
                assertEquals(old, it); events.add("retired")
            }))
        org.junit.Assert.assertNull(pending)
        assertEquals(listOf("taken", "retired"), events)
        assertTrue(gate.isCurrent(latest))
    }

    @Test fun closedReplacementCannotTakePendingOwnership() {
        val gate = DarwinRequestGate(Config("old", true))
        gate.close()
        assertFalse(gate.replaceRequest<Config>(Config("late", true),
            takePending = { error("Closed gate must leave pending owner intact") },
            dispose = { error("No ownership was transferred") }))
    }

    private data class Config(val name: String, val enabled: Boolean)
}
