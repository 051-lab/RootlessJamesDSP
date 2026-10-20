package me.timschneeberger.rootlessjamesdsp.interop.liveprog

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class LiveprogCoordinatorTest {
    @Test fun submittedBytesAreOwnedUntilPublication() {
        val native = HeldNative()
        val results = LinkedBlockingQueue<LiveprogResult>()
        val coordinator = LiveprogCoordinator(native, results::add)
        try {
            val source = "@sample\nspl0=0;".toByteArray()
            val id = coordinator.submit(source, "original.eel", true)
            assertTrue(native.preparing.await(5, TimeUnit.SECONDS))
            source.fill(0)
            native.release.countDown()
            val result = results.poll(5, TimeUnit.SECONDS) ?: error("No terminal result")
            assertEquals(id, result.requestId)
            assertEquals(42L, result.generation)
            assertEquals(LiveprogTerminal.PUBLISHED, result.terminal)
            assertEquals("@sample\nspl0=0;", result.source.toString(Charsets.UTF_8))
            val returned = result.source
            returned.fill(0)
            assertEquals("@sample\nspl0=0;", result.source.toString(Charsets.UTF_8))
            assertEquals("original.eel", result.path)
        } finally {
            native.release.countDown()
            coordinator.close()
        }
    }

    @Test fun replacementDuringPrepareSupersedesOlderRequestExactlyOnce() {
        val native = HeldNative()
        val results = LinkedBlockingQueue<LiveprogResult>()
        val coordinator = LiveprogCoordinator(native, results::add)
        try {
            val first = coordinator.submit(byteArrayOf(1), "first", true)
            assertTrue(native.preparing.await(5, TimeUnit.SECONDS))
            val second = coordinator.submit(byteArrayOf(2), "second", true)
            native.release.countDown()
            val terminals = (1..2).map { results.poll(5, TimeUnit.SECONDS) ?: error("Missing terminal") }
            assertEquals(setOf(first, second), terminals.map { it.requestId }.toSet())
            assertEquals(LiveprogTerminal.SUPERSEDED, terminals.single { it.requestId == first }.terminal)
            assertEquals(LiveprogTerminal.PUBLISHED, terminals.single { it.requestId == second }.terminal)
            coordinator.close()
            assertTrue(results.isEmpty())
        } finally {
            native.release.countDown()
            coordinator.close()
        }
    }

    @Test fun busyPublicationRetainsCandidateAndDoesNotReportSuccess() {
        val native = HeldNative(busy = true)
        val results = LinkedBlockingQueue<LiveprogResult>()
        val coordinator = LiveprogCoordinator(native, results::add)
        try {
            coordinator.submit(byteArrayOf(1), "busy", true)
            native.release.countDown()
            assertTrue(native.publishing.await(5, TimeUnit.SECONDS))
            assertNull(results.poll())
            coordinator.submit(byteArrayOf(2), "replacement", true)
            native.busy = false
            val first = results.poll(5, TimeUnit.SECONDS) ?: error("Missing superseded result")
            val second = results.poll(5, TimeUnit.SECONDS) ?: error("Missing published result")
            assertEquals(LiveprogTerminal.SUPERSEDED, first.terminal)
            assertEquals(LiveprogTerminal.PUBLISHED, second.terminal)
            coordinator.close()
            assertEquals(setOf(1L), native.discarded)
        } finally {
            native.release.countDown()
            coordinator.close()
        }
    }

    @Test fun closeDuringPrepareCancelsAndDrainsBeforeReturning() {
        val native = HeldNative()
        val results = LinkedBlockingQueue<LiveprogResult>()
        val coordinator = LiveprogCoordinator(native, results::add)
        val closeStarted = CountDownLatch(1)
        val closeFinished = CountDownLatch(1)
        try {
            val accepted = mutableSetOf(coordinator.submit(byteArrayOf(1), "closing", true))
            assertTrue(native.preparing.await(5, TimeUnit.SECONDS))
            val closer = Thread {
                closeStarted.countDown()
                coordinator.close()
                closeFinished.countDown()
            }.apply { start() }
            assertTrue(closeStarted.await(5, TimeUnit.SECONDS))
            // Wait until submission is rejected, proving close has reached the state boundary.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (true) {
                try { accepted.add(coordinator.submit(byteArrayOf(2), "queued", true)) }
                catch (_: IllegalStateException) { break }
                check(System.nanoTime() < deadline) { "Close never stopped admission" }
                Thread.yield()
            }
            assertEquals(1L, closeFinished.count)
            native.release.countDown()
            assertTrue(closeFinished.await(5, TimeUnit.SECONDS))
            closer.join()
            val terminals = mutableListOf<LiveprogResult>()
            results.drainTo(terminals)
            assertEquals(accepted, terminals.map { it.requestId }.toSet())
            assertTrue(terminals.all { it.terminal == LiveprogTerminal.CANCELLED })
            assertEquals(terminals.size, terminals.map { it.requestId }.toSet().size)
            assertEquals(setOf(1L), native.discarded)
            assertTrue(native.closed)
        } finally {
            native.release.countDown()
            coordinator.close()
        }
    }

    @Test fun completionCallbackCanCloseWithoutJoiningItself() {
        val native = HeldNative()
        val callbackFinished = CountDownLatch(1)
        lateinit var coordinator: LiveprogCoordinator
        coordinator = LiveprogCoordinator(native) {
            coordinator.close()
            callbackFinished.countDown()
        }
        try {
            coordinator.submit(byteArrayOf(1), "callback", true)
            native.release.countDown()
            assertTrue(callbackFinished.await(5, TimeUnit.SECONDS))
            coordinator.close()
            assertTrue(native.closed)
        } finally {
            native.release.countDown()
            coordinator.close()
        }
    }

    @Test fun busyPreparationRetriesWithoutPublishingAnInvalidCandidate() {
        var attempt = 0
        val native = object : TestNative() {
            override fun prepare(source: ByteArray) = if (attempt++ == 0)
                LiveprogPrepared(runtimeCode = 0) else LiveprogPrepared(7, 19)
            override fun publish(candidate: Long, enabled: Boolean): LiveprogPublish {
                check(candidate == 7L) { "Unprepared candidate published" }
                return LiveprogPublish.PUBLISHED
            }
        }
        withResult(native) { assertEquals(LiveprogTerminal.PUBLISHED, it.terminal); assertEquals(1, it.runtimeCode) }
    }

    @Test fun failedPreparationPreservesDiagnosticAndHashOfSubmittedBytes() {
        val native = object : TestNative() {
            override fun prepare(source: ByteArray) = LiveprogPrepared(0, 17, -5,
                LiveprogDiagnostic(-1, 6, 4, 9, 2, "unexpected token"))
        }
        withResult(native) {
            assertEquals(LiveprogTerminal.FAILED, it.terminal)
            assertEquals(-5, it.runtimeCode)
            assertEquals(17L, it.generation)
            assertEquals(LiveprogDiagnostic(-1, 6, 4, 9, 2, "unexpected token"), it.diagnostic)
            assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", it.sourceHash)
        }
    }

    @Test fun stalePublicationIsSupersededAndDiscardsItsCandidate() {
        var discarded = 0L
        val native = object : TestNative() {
            override fun prepare(source: ByteArray) = LiveprogPrepared(13, 21)
            override fun publish(candidate: Long, enabled: Boolean) = LiveprogPublish.STALE
            override fun discard(candidate: Long) { discarded = candidate }
        }
        withResult(native) {
            assertEquals(LiveprogTerminal.SUPERSEDED, it.terminal)
            assertEquals(-3, it.runtimeCode)
            assertEquals(13L, discarded)
        }
    }

    @Test fun closedNativePreparationCancelsWithoutPublishing() {
        val native = object : TestNative() {
            override fun prepare(source: ByteArray) = LiveprogPrepared(runtimeCode = -2)
        }
        withResult(native) { assertEquals(LiveprogTerminal.CANCELLED, it.terminal); assertEquals(-2, it.runtimeCode) }
    }

    @Test fun cleanupFailureStillDeliversTerminalAndAllowsNextRequest() {
        var candidate = 0L
        val native = object : TestNative() {
            override fun prepare(source: ByteArray) = LiveprogPrepared(++candidate, 1)
            override fun publish(candidate: Long, enabled: Boolean) =
                if (candidate == 1L) LiveprogPublish.STALE else LiveprogPublish.PUBLISHED
            override fun discard(candidate: Long) { throw IllegalStateException("cleanup failed") }
        }
        val results = LinkedBlockingQueue<LiveprogResult>()
        val coordinator = LiveprogCoordinator(native, results::add)
        try {
            val first = coordinator.submit(byteArrayOf(1), "first", true)
            val failed = results.poll(5, TimeUnit.SECONDS) ?: error("Missing cleanup terminal")
            assertEquals(first, failed.requestId)
            assertEquals(LiveprogTerminal.SUPERSEDED, failed.terminal)
            assertEquals("cleanup failed", failed.failure)
            val second = coordinator.submit(byteArrayOf(2), "second", true)
            val published = results.poll(5, TimeUnit.SECONDS) ?: error("Worker stranded later request")
            assertEquals(second, published.requestId)
            assertEquals(LiveprogTerminal.PUBLISHED, published.terminal)
            coordinator.close()
            assertTrue(results.isEmpty())
        } finally { coordinator.close() }
    }

    @Test fun nativeAdapterDeliversOwnedFailurePayloadThroughCoordinator() {
        val calls = object : TestCalls() {
            override fun prepare(handle: Long, source: ByteArray) =
                LiveprogNativePrepared(0, 31, -5, -1, 6, 4, 12, 3, "native diagnostic")
        }
        withResult(LiveprogNativeAdapter(123, calls)) {
            assertEquals(LiveprogTerminal.FAILED, it.terminal)
            assertEquals(-5, it.runtimeCode)
            assertEquals(31L, it.generation)
            assertEquals(LiveprogDiagnostic(-1, 6, 4, 12, 3, "native diagnostic"), it.diagnostic)
        }
    }

    @Test fun nativeAdapterPreservesPublicationCodesAndAcceptsAlreadyRetiredCleanup() {
        var code = 0
        val calls = object : TestCalls() {
            override fun publish(handle: Long, candidate: Long, enabled: Boolean) = code
            override fun discard(handle: Long, candidate: Long) = code
        }
        val adapter = LiveprogNativeAdapter(123, calls)
        for ((native, expected) in listOf(1 to LiveprogPublish.PUBLISHED, 0 to LiveprogPublish.BUSY,
            -1 to LiveprogPublish.INVALID, -2 to LiveprogPublish.CLOSED, -3 to LiveprogPublish.STALE,
            -4 to LiveprogPublish.REJECTED, -5 to LiveprogPublish.FAILED)) {
            code = native
            assertEquals(expected, adapter.publish(17, true))
        }
        for (retired in listOf(1, -1, -2)) { code = retired; adapter.discard(17) }
        code = -5
        assertThrows(IllegalStateException::class.java) { adapter.discard(17) }
        adapter.close()
        assertThrows(IllegalStateException::class.java) { adapter.publish(17, true) }
        assertThrows(IllegalStateException::class.java) { adapter.prepare(byteArrayOf(1)) }
    }

    private abstract class TestCalls : LiveprogCandidateCalls {
        override fun prepare(handle: Long, source: ByteArray): LiveprogNativePrepared = error("Unexpected prepare")
        override fun publish(handle: Long, candidate: Long, enabled: Boolean): Int = error("Unexpected publish")
        override fun discard(handle: Long, candidate: Long): Int = error("Unexpected discard")
    }

    private fun withResult(native: LiveprogNative, check: (LiveprogResult) -> Unit) {
        val results = LinkedBlockingQueue<LiveprogResult>()
        val coordinator = LiveprogCoordinator(native, results::add)
        try {
            coordinator.submit("abc".toByteArray(), "source.eel", true)
            check(results.poll(5, TimeUnit.SECONDS) ?: error("Missing terminal"))
        } finally { coordinator.close() }
    }

    private abstract class TestNative : LiveprogNative {
        override fun publish(candidate: Long, enabled: Boolean): LiveprogPublish = error("Must not publish")
        override fun discard(candidate: Long) = Unit
        override fun close() = Unit
    }

    // Native compilation is the external boundary. The coordinator and its worker are real.
    private class HeldNative(@Volatile var busy: Boolean = false) : LiveprogNative {
        val publishing = CountDownLatch(1)
        val discarded = mutableSetOf<Long>()
        @Volatile var closed = false
        private var nextCandidate = 0L
        val preparing = CountDownLatch(1)
        val release = CountDownLatch(1)
        override fun prepare(source: ByteArray): LiveprogPrepared {
            preparing.countDown()
            check(release.await(5, TimeUnit.SECONDS)) { "Prepare barrier timed out" }
            return LiveprogPrepared(candidate = ++nextCandidate, generation = 42)
        }
        override fun publish(candidate: Long, enabled: Boolean): LiveprogPublish {
            publishing.countDown()
            return if (busy) LiveprogPublish.BUSY else LiveprogPublish.PUBLISHED
        }
        override fun discard(candidate: Long) { check(discarded.add(candidate)) }
        override fun close() { closed = true }
    }
}
