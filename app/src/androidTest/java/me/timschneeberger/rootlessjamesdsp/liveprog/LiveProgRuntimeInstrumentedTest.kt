package me.timschneeberger.rootlessjamesdsp.liveprog

import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import me.timschneeberger.rootlessjamesdsp.interop.liveprog.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import me.timschneeberger.rootlessjamesdsp.interop.JamesDspLocalEngine
import me.timschneeberger.rootlessjamesdsp.service.DarwinAudioHandoff
import me.timschneeberger.rootlessjamesdsp.service.DarwinRequestGate
import me.timschneeberger.rootlessjamesdsp.service.DarwinCommitResult
import me.timschneeberger.rootlessjamesdsp.interop.JamesDspWrapper
import me.timschneeberger.rootlessjamesdsp.model.ProcessorMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LiveProgRuntimeInstrumentedTest {
    @Test
    fun parsesListPropertiesWithAndroidRegexEngine() {
        val parser = EelParser().apply {
            contents = """
                mode:1<0,2,1{Off, Normal, Wide}>Mode
                @init
                mode = 1;
                @sample
                spl0 = spl0;
                spl1 = spl1;
            """.trimIndent()
            parse()
        }

        val property = parser.properties.single() as EelListProperty
        assertEquals(listOf("Off", "Normal", "Wide"), property.options)
    }

    @Test
    fun executesSliderAndBlockAtTheirExpectedLifecyclePoints() {
        val callbacks = RecordingCallbacks()
        val handle = JamesDspWrapper.alloc(callbacks)
        assertNotEquals(0L, handle)

        try {
            assertTrue(JamesDspWrapper.setLimiterEnabled(handle, false))
            JamesDspWrapper.setSamplingRate(handle, 48_000f, false)
            assertTrue(
                JamesDspWrapper.setLiveprog(
                    handle,
                    true,
                    "lifecycle-test",
                    """
                    @init
                    block_count = 0;
                    slider_count = 0;
                    slider1 = 0.5;
                    @slider
                    slider_count += 1;
                    gain = slider1 + slider_count * 0.001;
                    @block
                    block_count += 1;
                    block_size = samplesblock;
                    @sample
                    spl0 = spl0 * gain + block_count * 0.01;
                    spl1 = spl1 * gain + block_size * 0.000001;
                    """.trimIndent(),
                )
            )
            assertEquals(1, callbacks.resultCode)

            val input = FloatArray(16) { 0.2f }
            val output = FloatArray(input.size)

            JamesDspWrapper.processFloat(handle, input, output)
            assertStereoBlock(output, 0.1102f, 0.100208f)

            JamesDspWrapper.processFloat(handle, input, output)
            assertStereoBlock(output, 0.1202f, 0.100208f)

            assertTrue(JamesDspWrapper.manipulateEelVariable(handle, "slider1", 0.25f))
            JamesDspWrapper.processFloat(handle, input, output)
            assertStereoBlock(output, 0.0804f, 0.050408f)

            assertFalse(JamesDspWrapper.manipulateEelVariable(handle, "unknown_slider", 1f))
        } finally {
            JamesDspWrapper.free(handle)
        }
    }

    @Test
    fun acceptsBlockAndSampleWithoutInit() {
        val callbacks = RecordingCallbacks()
        val handle = JamesDspWrapper.alloc(callbacks)
        assertNotEquals(0L, handle)

        try {
            assertTrue(JamesDspWrapper.setLimiterEnabled(handle, false))
            assertTrue(
                JamesDspWrapper.setLiveprog(
                    handle,
                    true,
                    "optional-init-test",
                    """
                    @block
                    block_count += 1;
                    @sample
                    spl0 = block_count * 0.01;
                    spl1 = samplesblock * 0.001;
                    """.trimIndent(),
                )
            )
            assertEquals(1, callbacks.resultCode)

            val output = FloatArray(8)
            JamesDspWrapper.processFloat(handle, FloatArray(output.size), output)
            assertStereoBlock(output, 0.01f, 0.004f)
        } finally {
            JamesDspWrapper.free(handle)
        }
    }

    @Test
    fun updatesSrateWhenEngineRateChanges() {
        val callbacks = RecordingCallbacks()
        val handle = JamesDspWrapper.alloc(callbacks)
        assertNotEquals(0L, handle)

        try {
            assertTrue(JamesDspWrapper.setLimiterEnabled(handle, false))
            JamesDspWrapper.setSamplingRate(handle, 48_000f, false)
            assertTrue(JamesDspWrapper.setLiveprog(
                handle,
                true,
                "sample-rate-test",
                "@sample\nspl0 = srate / 100000; spl1 = spl0;",
            ))
            val output = FloatArray(8)
            JamesDspWrapper.processFloat(handle, FloatArray(output.size), output)
            assertStereoBlock(output, 0.48f, 0.48f)

            JamesDspWrapper.setSamplingRate(handle, 44_100f, false)
            JamesDspWrapper.processFloat(handle, FloatArray(output.size), output)
            assertStereoBlock(output, 0.441f, 0.441f)
        } finally {
            JamesDspWrapper.free(handle)
        }
    }

    @Test
    fun reportsSectionSpecificParseFailures() {
        val callbacks = RecordingCallbacks()
        val handle = JamesDspWrapper.alloc(callbacks)
        assertNotEquals(0L, handle)

        try {
            assertLoadResult(
                handle,
                callbacks,
                "@slider\ngain = ;\n@sample\nspl0 = spl0;",
                -4,
            )
            assertLoadResult(
                handle,
                callbacks,
                "@block\nblock_value = ;\n@sample\nspl0 = spl0;",
                -5,
            )
            assertLoadResult(
                handle,
                callbacks,
                "@sample\nspl0 = spl0;\n@sample\nspl1 = spl1;",
                -6,
            )
            assertLoadResult(handle, callbacks, "@init\nvalue = 1;", -2)
        } finally {
            JamesDspWrapper.free(handle)
        }
    }

    @Test
    fun failedReloadPreservesTheActiveProgram() {
        val callbacks = RecordingCallbacks()
        val handle = JamesDspWrapper.alloc(callbacks)
        assertNotEquals(0L, handle)

        try {
            assertTrue(JamesDspWrapper.setLimiterEnabled(handle, false))
            assertTrue(JamesDspWrapper.setLiveprog(
                handle,
                true,
                "first",
                "@sample\nspl0 = 0.25; spl1 = 0.25;",
            ))
            val output = FloatArray(8)
            JamesDspWrapper.processFloat(handle, FloatArray(output.size), output)
            assertStereoBlock(output, 0.25f, 0.25f)

            assertFalse(JamesDspWrapper.setLiveprog(
                handle,
                true,
                "invalid",
                "@sample\nspl0 = ; spl1 = 0;",
            ))
            assertEquals(-3, callbacks.resultCode)
            JamesDspWrapper.processFloat(handle, FloatArray(output.size), output)
            assertStereoBlock(output, 0.25f, 0.25f)

            assertTrue(JamesDspWrapper.setLiveprog(
                handle,
                true,
                "second",
                "@sample\nspl0 = 0.5; spl1 = 0.5;",
            ))
            JamesDspWrapper.processFloat(handle, FloatArray(output.size), output)
            assertStereoBlock(output, 0.5f, 0.5f)
        } finally {
            JamesDspWrapper.free(handle)
        }
    }

    /** Uses the same owned worker/JNI adapter as LocalEngine, without opening audio devices. */
    @Test
    fun ownedWorkerPreservesLastValidAndFrozenReloadAcrossRestart() {
        repeat(3) { restart ->
            val handle = JamesDspWrapper.alloc(RecordingCallbacks())
            assertNotEquals(0L, handle)
            val results = LinkedBlockingQueue<LiveprogResult>()
            val worker = LiveprogCoordinator(JamesDspWrapper.liveprogOwnedCandidateAdapter(handle),
                { results.add(it) })
            try {
                assertTrue(JamesDspWrapper.setLimiterEnabled(handle, false))
                JamesDspWrapper.setSamplingRate(handle, 48_000f, false)
                fun load(source: String, terminal: LiveprogTerminal) {
                    val bytes = source.toByteArray(Charsets.UTF_8)
                    val token = "document-$restart"
                    val request = worker.submit(bytes, "/worker-test.eel", true, token)
                    val result = results.poll(10, TimeUnit.SECONDS)
                        ?: throw AssertionError("Worker completion timed out")
                    assertEquals(request, result.requestId)
                    assertEquals(handle, result.generation)
                    assertEquals(token, result.documentToken)
                    assertTrue(bytes.contentEquals(result.source))
                    assertEquals(terminal, result.terminal)
                }
                fun output(expected: Float) {
                    val out = FloatArray(16)
                    JamesDspWrapper.processFloat(handle, FloatArray(16) { 0.5f }, out)
                    assertStereoBlock(out, expected, expected)
                }
                fun script(gain: String) = "@init\nobserved_rate=srate;gain=$gain;\n@slider\ncoefficient=gain;\n@block\nactive_gain=coefficient;\n@sample\nspl0*=active_gain;spl1*=active_gain;"
                load(script(".5"), LiveprogTerminal.PUBLISHED)
                output(.25f)
                load("@sample\nspl0 = ;", LiveprogTerminal.FAILED)
                output(.25f)
                assertEquals(LiveprogControlStatus.APPLIED,
                    worker.setFrozen(true).get(10, TimeUnit.SECONDS).status)
                load(script(".25"), LiveprogTerminal.PUBLISHED)
                output(.5f)
                assertEquals(LiveprogControlStatus.APPLIED,
                    worker.setFrozen(false).get(10, TimeUnit.SECONDS).status)
                output(.125f)
                for ((rate, direct, frames) in listOf(
                    Triple(96_000f, true, 257), Triple(96_000f, false, 31),
                    Triple(22_050f, false, 193), Triple(44_100f, true, 17),
                    Triple(48_000f, false, 64))) {
                    if (direct) JamesDspWrapper.setDirectSamplingRate(handle, rate, true)
                    else JamesDspWrapper.setSamplingRate(handle, rate, true)
                    assertTrue(JamesDspWrapper.setBlockSize(handle, frames))
                    assertTrue(JamesDspWrapper.setLimiterEnabled(handle, false))
                    val input = FloatArray(frames * 2) { .5f }
                    val out = FloatArray(input.size)
                    repeat(64) { JamesDspWrapper.processFloat(handle, input, out) }
                    for (sample in out) assertEquals(.125f, sample, .001f)
                    val snapshot = worker.requestVariables().get(10, TimeUnit.SECONDS)
                    assertEquals(LiveprogControlStatus.SNAPSHOT, snapshot.status)
                    val effectiveRate = when {
                        direct || rate in 44_100f..48_000f -> rate
                        rate == 22_050f -> 44_100f
                        else -> 48_000f
                    }
                    assertEquals(effectiveRate,
                        snapshot.variables.single { it.name == "observed_rate" }.value, 0f)
                }
            } finally {
                worker.close()
                worker.close() // Idempotence also covers owned native release.
            }
        }
    }

    @Test
    fun localEngineLoadsOriginalFileSeedsOverridesAndDrainsClose() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File.createTempFile("task6-local-", ".eel", context.cacheDir)
        val callbacks = RecordingCallbacks()
        val engine = JamesDspLocalEngine(context, callbacks, reportSampleRate = false)
        fun barrier() = engine.requestEelVariables().get(10, TimeUnit.SECONDS).also {
            assertEquals(LiveprogControlStatus.SNAPSHOT, it.status)
        }
        fun output(expected: Float) {
            val input = FloatArray(32) { .5f }
            val out = FloatArray(34) { 123f }
            engine.processFloat(input, out, 0, input.size)
            for (sample in out.take(32)) assertEquals(expected, sample, .00001f)
            assertEquals(123f, out[32], 0f); assertEquals(123f, out[33], 0f)
        }
        try {
            assertTrue(engine.setDirectSamplingRate(48_000f))
            for (invalid in listOf(Float.NaN, Float.POSITIVE_INFINITY, .5f, Float.MAX_VALUE)) {
                assertFalse(engine.setDirectSamplingRate(invalid))
                assertEquals(48_000f, engine.sampleRate, 0f)
                engine.sampleRate = invalid
                assertEquals(48_000f, engine.sampleRate, 0f)
            }
            assertTrue(engine.reserveProcessingFrames(16))
            assertTrue(engine.setOutputLimiterEnabled(false))
            val original = "gain:.5<0,1>Gain\r\n@init\r\nobserved_rate=srate;\r\n@slider\r\ncoefficient=gain;\r\n@block\r\nactive_gain=coefficient;\r\n@sample\r\nspl0*=active_gain;spl1*=active_gain;"
            source.writeText(original)
            assertTrue(engine.setLiveprog(true, source.absolutePath, "first-document"))
            val first = callbacks.completions.poll(10, TimeUnit.SECONDS)
                ?: throw AssertionError("LocalEngine completion timed out")
            assertEquals(LiveprogTerminal.PUBLISHED, first.terminal)
            assertEquals("first-document", first.submission.documentToken)
            assertEquals(source.absolutePath, first.submission.path)
            assertEquals(liveprogSourceHash(original.toByteArray()), first.submission.sourceHash)
            output(.25f)
            assertEquals(LiveprogControlStatus.APPLIED,
                engine.updateLiveprogParameter("gain", .25f).get(10, TimeUnit.SECONDS).status)
            output(.125f)
            source.writeText("@sample\nspl0=;")
            assertTrue(engine.setLiveprog(true, source.absolutePath, "bad-document"))
            val failed = callbacks.completions.poll(10, TimeUnit.SECONDS)
                ?: throw AssertionError("Failed reload completion timed out")
            assertEquals(LiveprogTerminal.FAILED, failed.terminal)
            output(.125f)
            engine.freezeLiveprogExecution(true); barrier(); output(.5f)
            source.writeText(original.replace("observed_rate=srate;", "gain=.75;observed_rate=srate;"))
            assertTrue(engine.setLiveprog(true, source.absolutePath, "frozen-document"))
            assertEquals(LiveprogTerminal.PUBLISHED,
                callbacks.completions.poll(10, TimeUnit.SECONDS)?.terminal)
            output(.5f)
            engine.freezeLiveprogExecution(false); barrier(); output(.375f)
        } finally {
            engine.close(); engine.close(); source.delete()
        }
        output(.5f) // Detached LocalEngine copies input; no retired handle is reused.
    }

    @Test
    fun actualAdapterDiscardsSupersededPreparedSourceOnAndroid() {
        val handle = JamesDspWrapper.alloc(RecordingCallbacks())
        val adapter = JamesDspWrapper.liveprogOwnedCandidateAdapter(handle)
        val prepared = CountDownLatch(1); val release = CountDownLatch(1)
        val results = LinkedBlockingQueue<LiveprogResult>()
        var first = true
        val held = object : LiveprogNative by adapter {
            override fun prepare(source: ByteArray, initialParameters: List<LiveprogInitialParameter>): LiveprogPrepared {
                val result = adapter.prepare(source, initialParameters)
                if (first) {
                    first = false; prepared.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                }
                return result
            }
        }
        val worker = LiveprogCoordinator(held, { results.add(it) })
        try {
            assertTrue(JamesDspWrapper.setLimiterEnabled(handle, false))
            val old = worker.submit("@sample\nspl0=.75;spl1=.75;".toByteArray(), "/old.eel", true)
            assertTrue(prepared.await(10, TimeUnit.SECONDS))
            val current = worker.submit("@sample\nspl0=.25;spl1=.25;".toByteArray(), "/current.eel", true)
            release.countDown()
            val stale = results.poll(10, TimeUnit.SECONDS) ?: error("Stale terminal missing")
            assertEquals(old, stale.requestId); assertEquals(LiveprogTerminal.SUPERSEDED, stale.terminal)
            val published = results.poll(10, TimeUnit.SECONDS) ?: error("Current terminal missing")
            assertEquals(current, published.requestId); assertEquals(LiveprogTerminal.PUBLISHED, published.terminal)
            val out = FloatArray(16)
            JamesDspWrapper.processFloat(handle, FloatArray(16), out)
            assertStereoBlock(out, .25f, .25f)
        } finally { release.countDown(); worker.close() }
    }

    @Test
    fun heldJavaCompletionAllowsAudioAndOrdersNextPublication() {
        val handle = JamesDspWrapper.alloc(RecordingCallbacks())
        val entered = CountDownLatch(1); val release = CountDownLatch(1)
        val results = LinkedBlockingQueue<LiveprogResult>()
        var first = true
        val worker = LiveprogCoordinator(JamesDspWrapper.liveprogOwnedCandidateAdapter(handle), { result ->
            if (first) {
                first = false; entered.countDown()
                check(release.await(10, TimeUnit.SECONDS))
            }
            results.add(result)
        })
        try {
            assertTrue(JamesDspWrapper.setLimiterEnabled(handle, false))
            worker.submit("@sample\nspl0=.25;spl1=.25;".toByteArray(), "/first.eel", true)
            assertTrue(entered.await(10, TimeUnit.SECONDS))
            worker.submit("@sample\nspl0=.5;spl1=.5;".toByteArray(), "/second.eel", true)
            val out = FloatArray(16)
            JamesDspWrapper.processFloat(handle, FloatArray(16), out)
            assertStereoBlock(out, .25f, .25f)
            assertTrue(results.isEmpty())
            release.countDown()
            repeat(2) { assertEquals(LiveprogTerminal.PUBLISHED,
                results.poll(10, TimeUnit.SECONDS)?.terminal) }
            JamesDspWrapper.processFloat(handle, FloatArray(16), out)
            assertStereoBlock(out, .5f, .5f)
        } finally { release.countDown(); worker.close() }
    }

    @Test
    fun twoOwnedEnginesDeliverStdoutToTheirActualJavaRecipients() {
        val first = RecordingCallbacks(); val second = RecordingCallbacks()
        val a = JamesDspWrapper.alloc(first); val b = JamesDspWrapper.alloc(second)
        val resultsA = LinkedBlockingQueue<LiveprogResult>(); val resultsB = LinkedBlockingQueue<LiveprogResult>()
        val workerA = LiveprogCoordinator(JamesDspWrapper.liveprogOwnedCandidateAdapter(a), { resultsA.add(it) })
        val workerB = LiveprogCoordinator(JamesDspWrapper.liveprogOwnedCandidateAdapter(b), { resultsB.add(it) })
        fun source(tag: String) = "@init\nprintf(\"$tag-init\");count=0;\n@sample\ncount==0?printf(\"$tag-audio\");count+=1;spl0*=.5;spl1*=.5;".toByteArray()
        fun receive(callbacks: RecordingCallbacks, tag: String, phase: String) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (System.nanoTime() < deadline) {
                val text = callbacks.outputs.poll(1, TimeUnit.SECONDS) ?: continue
                assertTrue("Unexpected recipient output: $text", text.startsWith(tag))
                if (text.contains(phase)) return
            }
            error("Missing $tag-$phase output")
        }
        try {
            assertTrue(JamesDspWrapper.setLimiterEnabled(a, false)); assertTrue(JamesDspWrapper.setLimiterEnabled(b, false))
            workerA.submit(source("first"), "/first.eel", true)
            workerB.submit(source("second"), "/second.eel", true)
            assertEquals(LiveprogTerminal.PUBLISHED, resultsA.poll(10, TimeUnit.SECONDS)?.terminal)
            assertEquals(LiveprogTerminal.PUBLISHED, resultsB.poll(10, TimeUnit.SECONDS)?.terminal)
            receive(first, "first", "init"); receive(second, "second", "init")
            for (handle in listOf(a, b)) {
                val out = FloatArray(16)
                JamesDspWrapper.processFloat(handle, FloatArray(16) { .5f }, out)
                assertStereoBlock(out, .25f, .25f)
            }
            receive(first, "first", "audio"); receive(second, "second", "audio")
            workerA.close()
            JamesDspWrapper.setSamplingRate(b, 44_100f, true)
            val out = FloatArray(16)
            JamesDspWrapper.processFloat(b, FloatArray(16) { .5f }, out)
            assertStereoBlock(out, .25f, .25f)
            receive(second, "second", "init")
        } finally { workerA.close(); workerB.close() }
    }

    @Test
    fun captureOwnershipProtocolRetainsBusyAndRetiresStaleOnAndroid() {
        val gate = DarwinRequestGate(1)
        val handoff = DarwinAudioHandoff<Int>()
        val retired = mutableListOf<Int>()
        handoff.offer(1)
        assertEquals(DarwinCommitResult.BUSY,
            handoff.attempt({ gate.tryCommit(it) { DarwinCommitResult.BUSY } }, retired::add))
        val samples = floatArrayOf(.5f, .5f, 123f)
        assertTrue(handoff.silence(samples, 2))
        assertEquals(0f, samples[0], 0f); assertEquals(123f, samples[2], 0f)
        gate.close()
        assertEquals(DarwinCommitResult.STALE,
            handoff.attempt({ gate.tryCommit(it) { error("Closed gate executed native commit") } }, retired::add))
        assertEquals(listOf(1), retired)
        assertEquals(null, handoff.abandon())
        assertFalse(gate.request(2))
    }

    private fun assertLoadResult(
        handle: Long,
        callbacks: RecordingCallbacks,
        script: String,
        expectedResult: Int,
    ) {
        assertFalse(JamesDspWrapper.setLiveprog(handle, true, "parse-test", script))
        assertEquals(expectedResult, callbacks.resultCode)
    }

    private fun assertStereoBlock(output: FloatArray, left: Float, right: Float) {
        for (frame in output.indices step 2) {
            assertEquals(left, output[frame], 0.00001f)
            assertEquals(right, output[frame + 1], 0.00001f)
        }
    }

    private class RecordingCallbacks : JamesDspWrapper.JamesDspCallbacks {
        val completions = LinkedBlockingQueue<LiveprogCompletion>()
        override fun onLiveprogCompleted(completion: LiveprogCompletion) { completions.add(completion) }
        var resultCode: Int? = null

        val outputs = LinkedBlockingQueue<String>()
        override fun onLiveprogOutput(message: String) { outputs.add(message) }
        override fun onLiveprogExec(id: String) = Unit
        override fun onLiveprogResult(resultCode: Int, id: String, errorMessage: String?) {
            this.resultCode = resultCode
        }

        override fun onVdcParseError() = Unit
        override fun onConvolverParseError(errorCode: ProcessorMessage.ConvolverErrorCode) = Unit
    }
}
