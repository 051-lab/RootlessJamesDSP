package me.timschneeberger.rootlessjamesdsp.interop.liveprog

import me.timschneeberger.rootlessjamesdsp.interop.LiveprogApplication
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class LiveprogApplicationTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun fileSubmissionKeepsOriginalBytesAndMetadataAndFailedReadDoesNotDisable() {
        val prepared = LinkedBlockingQueue<Pair<ByteArray, List<LiveprogInitialParameter>>>()
        val controls = LinkedBlockingQueue<LiveprogControlOperation>()
        val results = LinkedBlockingQueue<LiveprogResult>()
        val native = object : LiveprogNative {
            override val engineGeneration = 19L
            override fun prepare(source: ByteArray) = error("Initial parameters required")
            override fun prepare(source: ByteArray, initialParameters: List<LiveprogInitialParameter>): LiveprogPrepared {
                prepared.add(source.copyOf() to initialParameters.toList())
                return LiveprogPrepared(1, 1)
            }
            override fun publish(candidate: Long, enabled: Boolean) = LiveprogPublish.PUBLISHED
            override fun discard(candidate: Long) {}
            override fun control(operation: LiveprogControlOperation, name: String?, value: Float): LiveprogControlOutcome {
                controls.add(operation); return LiveprogControlOutcome(1)
            }
            override fun close() {}
        }
        val worker = LiveprogCoordinator(native, results::add)
        val app = LiveprogApplication(worker)
        val bytes = "gain:.5<0,1>Gain\r\n@init\r\nderived=gain*2;\r\n@sample\r\nspl0*=derived;".toByteArray()
        val file = temporary.newFile("gain.eel").apply { writeBytes(bytes) }
        try {
            assertTrue(app.load(true, file.path, "document"))
            val seen = prepared.poll(5, TimeUnit.SECONDS) ?: error("No preparation")
            assertArrayEquals(bytes, seen.first)
            assertEquals(listOf(LiveprogInitialParameter("gain", .5f)), seen.second)
            val result = results.poll(5, TimeUnit.SECONDS) ?: error("No completion")
            assertEquals(file.path, result.path); assertEquals("document", result.documentToken)
            assertFalse(app.load(true, file.path + ".missing"))
            assertTrue(app.load(false, file.path + ".missing"))
            assertEquals(LiveprogControlOperation.ENABLED, controls.poll(5, TimeUnit.SECONDS))
            assertTrue(controls.isEmpty()); assertTrue(prepared.isEmpty())
        } finally { worker.close() }
    }
    @Test fun onlyReloadRequiredRequestsSavedFileReload() {
        val reloads = java.util.concurrent.atomic.AtomicInteger()
        val native = object : LiveprogNative {
            override val engineGeneration = 20L
            override fun prepare(source: ByteArray) = LiveprogPrepared(1, 1)
            override fun publish(candidate: Long, enabled: Boolean) = LiveprogPublish.PUBLISHED
            override fun discard(candidate: Long) {}
            override fun control(operation: LiveprogControlOperation, name: String?, value: Float) =
                LiveprogControlOutcome(1, parameterCode = when (name) { "initOnly" -> 2; "live" -> 1; else -> 0 })
            override fun close() {}
        }
        val worker = LiveprogCoordinator(native, {})
        val app = LiveprogApplication(worker)
        try {
            for ((name, status) in listOf("live" to LiveprogControlStatus.APPLIED,
                "missing" to LiveprogControlStatus.REJECTED, "initOnly" to LiveprogControlStatus.RELOAD_REQUIRED)) {
                assertEquals(status, app.updateParameter(name, .75f, { reloads.incrementAndGet() }).get(5, TimeUnit.SECONDS).status)
            }
            assertEquals(1, reloads.get())
        } finally { worker.close() }
    }

    @Test fun snapshotReturnsImmediatelyAndObservesEarlierQueuedSource() {
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        var published = false
        val native = object : LiveprogNative {
            override val engineGeneration = 21L
            override fun prepare(source: ByteArray): LiveprogPrepared {
                entered.countDown(); check(release.await(5, TimeUnit.SECONDS)); return LiveprogPrepared(1, 1)
            }
            override fun publish(candidate: Long, enabled: Boolean): LiveprogPublish {
                published = true; return LiveprogPublish.PUBLISHED
            }
            override fun discard(candidate: Long) {}
            override fun control(operation: LiveprogControlOperation, name: String?, value: Float): LiveprogControlOutcome {
                check(published); check(operation == LiveprogControlOperation.VARIABLES)
                return LiveprogControlOutcome(1, variables = listOf(LiveprogVariable("derived", 1.5f)))
            }
            override fun close() {}
        }
        val worker = LiveprogCoordinator(native, {})
        try {
            worker.submit("@sample\nspl0=0;".toByteArray(), "/source.eel", true)
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val snapshot = LiveprogApplication(worker).requestVariables()
            assertFalse(snapshot.isDone)
            release.countDown()
            val result = snapshot.get(5, TimeUnit.SECONDS)
            assertEquals(LiveprogControlStatus.SNAPSHOT, result.status)
            assertEquals(listOf(LiveprogVariable("derived", 1.5f)), result.variables)
        } finally { release.countDown(); worker.close() }
    }

}
