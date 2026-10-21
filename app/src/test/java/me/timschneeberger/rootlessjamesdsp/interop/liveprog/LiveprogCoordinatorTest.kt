package me.timschneeberger.rootlessjamesdsp.interop.liveprog

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class LiveprogCoordinatorTest {
    @Test fun initialValuesAreOwnedAndSubmittedWithoutRewritingSource() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val seen = java.util.concurrent.atomic.AtomicReference<List<LiveprogInitialParameter>>()
        val native = object : TestNative() {
            override fun prepare(source: ByteArray, initialParameters: List<LiveprogInitialParameter>): LiveprogPrepared {
                entered.countDown(); check(release.await(5, TimeUnit.SECONDS))
                seen.set(initialParameters.toList()); return LiveprogPrepared(7, 3)
            }
            override fun publish(candidate: Long, enabled: Boolean) = LiveprogPublish.PUBLISHED
        }
        val results = LinkedBlockingQueue<LiveprogResult>()
        val coordinator = LiveprogCoordinator(native, results::add)
        val source = "gain:.5<0,1>Gain\r\n@init\r\nderived=gain*2;\r\n@sample\r\nspl0*=derived;".toByteArray()
        val initial = mutableListOf(LiveprogInitialParameter("gain", .5f))
        try {
            coordinator.submit(source, "/gain.eel", true, initialParameters = initial)
            assertTrue(entered.await(5, TimeUnit.SECONDS)); initial.clear(); source.fill(0); release.countDown()
            val result = results.poll(5, TimeUnit.SECONDS) ?: error("Missing terminal")
            assertEquals(LiveprogTerminal.PUBLISHED, result.terminal)
            assertEquals(listOf(LiveprogInitialParameter("gain", .5f)), seen.get())
            assertEquals("gain:.5<0,1>Gain\r\n@init\r\nderived=gain*2;\r\n@sample\r\nspl0*=derived;", result.source.toString(Charsets.UTF_8))
        } finally { release.countDown(); coordinator.close() }
    }

    @Test fun adapterUsesOwnedByteNamesAndFloatArrayForInitialValues() {
        var called = false
        val calls = object : TestCalls() {
            override fun prepareWithInitialParameters(handle: Long, source: ByteArray, names: Array<ByteArray>, values: FloatArray): LiveprogNativePrepared {
                called = true; assertEquals(123L, handle)
                assertArrayEquals("gain".toByteArray(), names.single()); assertArrayEquals(floatArrayOf(.5f), values, 0f)
                assertArrayEquals("original".toByteArray(), source)
                return LiveprogNativePrepared(7, 3, 1, 1, 0, 0, 0, 0, "")
            }
        }
        val adapter = LiveprogNativeAdapter(123, calls)
        try {
            val result = adapter.prepare("original".toByteArray(), listOf(LiveprogInitialParameter("gain", .5f)))
            assertTrue(called); assertEquals(7L, result.candidate)
        } finally { adapter.close() }
    }

    @Test fun documentBindingIsAnnouncedBeforeTerminalAndPreservedExactly() {
        val events = LinkedBlockingQueue<String>()
        val native = HeldNative()
        val coordinator = LiveprogCoordinator(native,
            { events.add("terminal:${it.documentToken}:${it.requestId}") }, {},
            { events.add("started:${it.documentToken}:${it.requestId}") })
        try {
            val id = coordinator.submit("@sample\nspl0=0;".toByteArray(), "/gain.eel", true, "document-α")
            assertEquals("started:document-α:$id", events.poll(5, TimeUnit.SECONDS))
            assertTrue(native.preparing.await(5, TimeUnit.SECONDS))
            native.release.countDown()
            assertEquals("terminal:document-α:$id", events.poll(5, TimeUnit.SECONDS))
        } finally { native.release.countDown(); coordinator.close() }
    }

    @Test fun startedListenerFailureDoesNotStrandCandidateOrTerminal() {
        val results = LinkedBlockingQueue<LiveprogResult>()
        val native = HeldNative()
        val coordinator = LiveprogCoordinator(native, results::add, {}, { error("View closed") })
        try {
            coordinator.submit(byteArrayOf(1), "gain", true, "document")
            native.release.countDown()
            assertEquals(LiveprogTerminal.PUBLISHED, results.poll(5, TimeUnit.SECONDS)?.terminal)
        } finally { native.release.countDown(); coordinator.close() }
    }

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
            assertEquals(91L, result.generation)
            assertEquals(42L, result.runtimeRevision)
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
            assertEquals(91L, it.generation)
            assertEquals(17L, it.runtimeRevision)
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
            assertEquals(123L, it.generation)
            assertEquals(31L, it.runtimeRevision)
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

    @Test fun queuedControlsStayOrderedBehindPrepareAndDoNotSupersedeSource() {
        val native = object : TestNative() {
            val preparing = CountDownLatch(1)
            val release = CountDownLatch(1)
            var frozen = false
            var enabled = true
            override fun prepare(source: ByteArray): LiveprogPrepared {
                preparing.countDown(); check(release.await(5, TimeUnit.SECONDS)); return LiveprogPrepared(7, 1)
            }
            override fun publish(candidate: Long, enabled: Boolean) = LiveprogPublish.PUBLISHED
            override fun control(operation: LiveprogControlOperation, name: String?, value: Float): LiveprogControlOutcome {
                when (operation) {
                    LiveprogControlOperation.FROZEN -> frozen = value != 0f
                    LiveprogControlOperation.ENABLED -> enabled = value != 0f
                    else -> error("Unexpected operation")
                }
                return LiveprogControlOutcome(1)
            }
        }
        val results = LinkedBlockingQueue<LiveprogResult>()
        val coordinator = LiveprogCoordinator(native, results::add)
        try {
            val source = coordinator.submit(byteArrayOf(1), "source", true)
            assertTrue(native.preparing.await(5, TimeUnit.SECONDS))
            val freeze = coordinator.setFrozen(true)
            val disable = coordinator.setEnabled(false)
            val unfreeze = coordinator.setFrozen(false)
            assertFalse(disable.isDone)
            native.release.countDown()
            assertEquals(LiveprogTerminal.PUBLISHED, results.poll(5, TimeUnit.SECONDS)?.terminal)
            val a = freeze.get(5, TimeUnit.SECONDS); val b = disable.get(5, TimeUnit.SECONDS); val c = unfreeze.get(5, TimeUnit.SECONDS)
            assertEquals(LiveprogControlStatus.APPLIED, b.status)
            assertTrue(source < a.requestId && a.requestId < b.requestId && b.requestId < c.requestId)
            assertFalse(native.enabled); assertFalse(native.frozen)
        } finally { native.release.countDown(); coordinator.close() }
    }

    @Test fun controlBusyRetriesAndParameterOutcomeRequiresReloadWithoutRewritingSource() {
        var attempt = 0
        val native = object : TestNative() {
            override fun control(operation: LiveprogControlOperation, name: String?, value: Float) =
                if (attempt++ == 0) LiveprogControlOutcome(0) else LiveprogControlOutcome(1, 2, 17)
        }
        val coordinator = LiveprogCoordinator(native) {}
        try {
            val result = coordinator.setParameter("gain", .5f).get(5, TimeUnit.SECONDS)
            assertEquals(LiveprogControlStatus.RELOAD_REQUIRED, result.status)
            assertEquals(91L, result.generation); assertEquals(17L, result.runtimeRevision); assertEquals(2, result.parameterCode)
        } finally { coordinator.close() }
    }

    @Test fun adapterVariableSnapshotDoesNotAliasMutableTransportArrays() {
        val names = arrayOf("gain"); val values = floatArrayOf(.5f)
        val calls = object : TestCalls() {
            override fun control(handle: Long, operation: Int, name: ByteArray?, value: Float): LiveprogNativeControl {
                check(operation == 4) { "Incorrect native snapshot operation" }
                return LiveprogNativeControl(1, 0, 19, names, values)
            }
        }
        val coordinator = LiveprogCoordinator(LiveprogNativeAdapter(123, calls)) {}
        try {
            val result = coordinator.requestVariables().get(5, TimeUnit.SECONDS)
            names[0] = "changed"; values[0] = 99f
            assertEquals(LiveprogControlStatus.SNAPSHOT, result.status)
            assertEquals(listOf(LiveprogVariable("gain", .5f)), result.variables)
            assertThrows(UnsupportedOperationException::class.java) {
                (result.variables as MutableList<LiveprogVariable>).clear()
            }
        } finally { coordinator.close() }
    }

    @Test fun closeCancelsQueuedControlWithoutNativeExecution() {
        val native = HeldNative()
        val results = LinkedBlockingQueue<LiveprogResult>()
        val coordinator = LiveprogCoordinator(native, results::add)
        try {
            coordinator.submit(byteArrayOf(1), "source", true)
            assertTrue(native.preparing.await(5, TimeUnit.SECONDS))
            val command = coordinator.setEnabled(false)
            val closer = Thread { coordinator.close() }.apply { start() }
            // Admission rejection provides a deterministic close boundary.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (true) {
                try { coordinator.requestVariables() } catch (_: IllegalStateException) { break }
                check(System.nanoTime() < deadline); Thread.yield()
            }
            native.release.countDown()
            assertEquals(LiveprogControlStatus.CANCELLED, command.get(5, TimeUnit.SECONDS).status)
            closer.join(5000); assertFalse(closer.isAlive)
        } finally { native.release.countDown(); coordinator.close() }
    }

    @Test fun idleOutputDrainAndOutputCallbackCanCloseWorker() {
        val output = LinkedBlockingQueue<LiveprogOutputStatus>()
        val start = CountDownLatch(1)
        val native = object : TestNative() {
            var first = true
            override fun drainOutput(): Long {
                check(start.await(5, TimeUnit.SECONDS))
                return if (first) { first = false; 3 } else 0
            }
        }
        lateinit var coordinator: LiveprogCoordinator
        coordinator = LiveprogCoordinator(native, {}, { coordinator.close(); output.add(it) })
        try {
            start.countDown()
            assertEquals(3L, output.poll(5, TimeUnit.SECONDS)?.dropped)
            coordinator.close()
        } finally { start.countDown(); coordinator.close() }
    }

    @Test fun controlCompletionCanCloseWithoutJoiningItsOwnWorker() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val native = object : TestNative() {
            override fun control(operation: LiveprogControlOperation, name: String?, value: Float): LiveprogControlOutcome {
                entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); return LiveprogControlOutcome(1)
            }
        }
        val coordinator = LiveprogCoordinator(native) {}
        try {
            val future = coordinator.setEnabled(true)
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val callback = future.thenAccept { coordinator.close() }
            release.countDown(); callback.get(5, TimeUnit.SECONDS)
            coordinator.close()
        } finally { release.countDown(); coordinator.close() }
    }

    @Test fun outputFailureIsReportedAndDoesNotStrandCommands() {
        var first = true
        val native = object : TestNative() {
            override fun drainOutput(): Long { if (first) { first = false; error("drain failed") }; return 0 }
            override fun control(operation: LiveprogControlOperation, name: String?, value: Float) = LiveprogControlOutcome(1)
        }
        val output = LinkedBlockingQueue<LiveprogOutputStatus>()
        val coordinator = LiveprogCoordinator(native, {}, output::add)
        try {
            assertEquals("drain failed", output.poll(5, TimeUnit.SECONDS)?.failure)
            assertEquals(LiveprogControlStatus.APPLIED, coordinator.setEnabled(false).get(5, TimeUnit.SECONDS).status)
        } finally { coordinator.close() }
    }

    @Test fun adapterParameterUsesNativeOperationAndExactStandardUtf8Bytes() {
        val calls = object : TestCalls() {
            override fun control(handle: Long, operation: Int, name: ByteArray?, value: Float): LiveprogNativeControl {
                check(operation == 3 && handle == 123L && value == .25f)
                check(name!!.contentEquals(byteArrayOf(103, 97, 105, 110, -16, -97, -104, -128)))
                return LiveprogNativeControl(-4, 0, 7, emptyArray(), floatArrayOf())
            }
        }
        val adapter = LiveprogNativeAdapter(123, calls)
        try { assertEquals(-4, adapter.control(LiveprogControlOperation.PARAMETER, "gain\uD83D\uDE00", .25f).runtimeCode) }
        finally { adapter.close() }
    }

    @Test fun engineGenerationChangeDuringPrepareRejectsOldPublication() {
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val native = object : TestNative() {
            @Volatile var epoch = 201L
            var discarded = 0L
            override val engineGeneration: Long get() = epoch
            override fun prepare(source: ByteArray): LiveprogPrepared {
                entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); return LiveprogPrepared(7, 3)
            }
            override fun publish(candidate: Long, enabled: Boolean) = LiveprogPublish.PUBLISHED
            override fun discard(candidate: Long) { discarded = candidate }
        }
        val results = LinkedBlockingQueue<LiveprogResult>()
        val coordinator = LiveprogCoordinator(native, results::add)
        try {
            coordinator.submit(byteArrayOf(1), "source", true)
            assertTrue(entered.await(5, TimeUnit.SECONDS)); native.epoch = 202
            release.countDown()
            val result = results.poll(5, TimeUnit.SECONDS) ?: error("Missing old-engine terminal")
            assertEquals(LiveprogTerminal.SUPERSEDED, result.terminal)
            assertEquals(201L, result.generation); assertEquals(3L, result.runtimeRevision)
            assertEquals(7L, native.discarded)
        } finally { release.countDown(); coordinator.close() }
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
        override val engineGeneration: Long get() = 91
        override fun prepare(source: ByteArray): LiveprogPrepared = error("Unexpected prepare")
        override fun publish(candidate: Long, enabled: Boolean): LiveprogPublish = error("Must not publish")
        override fun discard(candidate: Long) = Unit
        override fun close() = Unit
    }

    // Native compilation is the external boundary. The coordinator and its worker are real.
    private class HeldNative(@Volatile var busy: Boolean = false) : LiveprogNative {
        override val engineGeneration: Long get() = 91
        val publishing = CountDownLatch(1)
        val discarded = mutableSetOf<Long>()
        @Volatile var closed = false
        private var nextCandidate = 0L
        val preparing = CountDownLatch(1)
        val release = CountDownLatch(1)
        override fun prepare(source: ByteArray): LiveprogPrepared {
            preparing.countDown()
            check(release.await(5, TimeUnit.SECONDS)) { "Prepare barrier timed out" }
            return LiveprogPrepared(candidate = ++nextCandidate, runtimeRevision = 42)
        }
        override fun publish(candidate: Long, enabled: Boolean): LiveprogPublish {
            publishing.countDown()
            return if (busy) LiveprogPublish.BUSY else LiveprogPublish.PUBLISHED
        }
        override fun discard(candidate: Long) { check(discarded.add(candidate)) }
        override fun close() { closed = true }
    }
}
