package me.timschneeberger.rootlessjamesdsp.interop

import android.content.Context
import android.content.Intent
import me.timschneeberger.rootlessjamesdsp.interop.liveprog.LiveprogCoordinator
import me.timschneeberger.rootlessjamesdsp.interop.liveprog.LiveprogControlStatus
import me.timschneeberger.rootlessjamesdsp.preference.FileLibraryPreference
import me.timschneeberger.rootlessjamesdsp.utils.Constants
import me.timschneeberger.rootlessjamesdsp.utils.extensions.ContextExtensions.sendLocalBroadcast
import timber.log.Timber

class JamesDspLocalEngine(
    context: Context,
    callbacks: JamesDspWrapper.JamesDspCallbacks? = null,
    private val reportSampleRate: Boolean = true,
) : JamesDspBaseEngine(context, callbacks, reportSampleRate) {
    @Volatile private var handle: JamesDspHandle = JamesDspWrapper.alloc(callbacks ?: DummyCallbacks())
    private val liveprogControl = JamesDspWrapper.liveprogOwnedCandidateAdapter(handle).let { native ->
        try {
            LiveprogCoordinator(native,
                listener = { callbacks?.onLiveprogCompleted(it.completion()) },
                outputListener = {
                    if (it.dropped != 0L) Timber.w("LiveProg dropped ${it.dropped} stdout messages")
                    it.failure?.let { failure -> Timber.w("LiveProg stdout delivery failed: $failure") }
                },
                startedListener = { callbacks?.onLiveprogStarted(it) })
        } catch (error: Throwable) {
            // No worker/processing caller owns this newly allocated engine if startup fails.
            try { native.close() } catch (cleanup: Throwable) { error.addSuppressed(cleanup) }
            throw error
        }
    }

    private val liveprogApplication = LiveprogApplication(liveprogControl)

    private val controlAccess = EngineControlAccess(this) { handle }

    private fun <T> withHandle(fallback: T, block: (JamesDspHandle) -> T): T =
        controlAccess.withHandle(fallback, block)

    /** Opt-in bounded native bundle; capture-loop retry/metadata ownership is handled by its caller. */
    fun tryDarwinHandoff(external: Boolean, harmonics: Boolean,
        threshold: Float, release: Float, gain: Float): Int = controlAccess.tryWithHandle(0, -1) {
        val result = JamesDspWrapper.tryDarwinHandoff(it, external, harmonics, threshold, release, gain)
        if (result == 1) {
            if (handle != it) return@tryWithHandle -1
            externalDarwinProcessing = external
            externalDarwinHarmonics = external && harmonics
        }
        result
    }

    override var sampleRate: Float
        set(value) {
            applySampleRate(value, direct = false)
        }
        get() = super.sampleRate
    override var enabled: Boolean = true

    fun reserveProcessingFrames(frames: Int): Boolean =
        frames > 0 && withHandle(false) { JamesDspWrapper.setBlockSize(it, frames) }

    fun setDirectSamplingRate(value: Float) {
        applySampleRate(value, direct = true)
    }

    private fun applySampleRate(value: Float, direct: Boolean) {
        withHandle(Unit) { current ->
            if (direct)
                JamesDspWrapper.setDirectSamplingRate(current, value, false)
            else
                JamesDspWrapper.setSamplingRate(current, value, false)
            controlAccess.commitIfCurrent(current, Unit) {
                super.sampleRate = value
                if (reportSampleRate)
                    context.sendLocalBroadcast(Intent(Constants.ACTION_SAMPLE_RATE_UPDATED))
            }
        }
    }

    init {
        if(BenchmarkManager.hasBenchmarksCached())
            BenchmarkManager.loadBenchmarksFromCache()
    }

    override fun close() {
        val detached = synchronized(this) {
            if (handle == 0L) false else {
                handle = 0L // PCM has returned; native registry retirement drains admitted controls.
                true
            }
        }
        try {
            if (detached) super.close()
        } finally {
            liveprogControl.requestClose()
            // A callback may close reentrantly under a control or caller-held PCM monitor.
            // Request shutdown there; joining can deadlock another worker callback using that monitor.
            if (!Thread.holdsLock(this) && !controlAccess.isHeldByCurrentThread) liveprogControl.close()
        }
    }

    // Processing
    fun processInt16(input: ShortArray, output: ShortArray, offset: Int = -1, length: Int = -1)
    {
        synchronized(this) {
            if(!enabled || handle == 0L) {
                if(offset < 0 && length < 0) {
                    input.copyInto(output)
                }
                else {
                    input.copyInto(output, 0, offset, offset + length)
                }
            }
            else {
                JamesDspWrapper.processInt16(handle, input, output, offset, length)
            }
        }
    }

    fun processInt32(input: IntArray, output: IntArray, offset: Int = -1, length: Int = -1)
    {
        synchronized(this) {
            if(!enabled || handle == 0L) {
                if(offset < 0 && length < 0) {
                    input.copyInto(output)
                }
                else {
                    input.copyInto(output, 0, offset, offset + length)
                }
            }
            else {
                JamesDspWrapper.processInt32(handle, input, output, offset, length)
            }
        }
    }

    fun processFloat(input: FloatArray, output: FloatArray, offset: Int = -1, length: Int = -1)
    {
        synchronized(this) {
            if(!enabled || handle == 0L) {
                if(offset < 0 && length < 0) {
                    input.copyInto(output)
                }
                else {
                    input.copyInto(output, 0, offset, offset + length)
                }
            }
            else {
                JamesDspWrapper.processFloat(handle, input, output, offset, length)
            }
        }
    }

    // Effect config
    override fun setOutputControl(threshold: Float, release: Float, postGain: Float): Boolean {
        return withHandle(false) {
            JamesDspWrapper.setLimiter(it, threshold, release) and JamesDspWrapper.setPostGain(it, DarwinStagePolicy.mainGain(postGain, externalDarwinProcessing))
        }
    }

    override fun setOutputLimiterEnabled(enabled: Boolean): Boolean =
        withHandle(false) { JamesDspWrapper.setLimiterEnabled(it, DarwinStagePolicy.mainEnabled(enabled, externalDarwinProcessing)) }

    override fun setReverb(enable: Boolean, preset: Int): Boolean
    {
        return withHandle(false) { JamesDspWrapper.setReverb(it, enable, preset) }
    }

    override fun setCrossfeed(enable: Boolean, mode: Int): Boolean
    {
        return withHandle(false) { JamesDspWrapper.setCrossfeed(it, enable, mode, 0, 0) }
    }

    override fun setCrossfeedCustom(enable: Boolean, fcut: Int, feed: Int): Boolean
    {
        return withHandle(false) { JamesDspWrapper.setCrossfeed(it, enable, 99, fcut, feed) }
    }

    override fun setBassBoost(enable: Boolean, maxGain: Float): Boolean
    {
        return withHandle(false) { JamesDspWrapper.setBassBoost(it, enable, maxGain) }
    }

    override fun setStereoEnhancement(enable: Boolean, level: Float): Boolean
    {
        return withHandle(false) { JamesDspWrapper.setStereoEnhancement(it, enable, level) }
    }

    override fun setVacuumTube(enable: Boolean, level: Float): Boolean
    {
        return withHandle(false) { JamesDspWrapper.setVacuumTube(it, DarwinStagePolicy.mainEnabled(enable, externalDarwinHarmonics), level) }
    }

    fun getLimiterGainReduction(): Float = withHandle(0f, JamesDspWrapper::getLimiterGainReduction)

    fun setVacuumTubeHarmonicGain(amount: Float): Boolean =
        withHandle(false) { JamesDspWrapper.setVacuumTubeHarmonicGain(it, amount) }

    override fun setMultiEqualizerInternal(
        enable: Boolean,
        filterType: Int,
        interpolationMode: Int,
        bands: DoubleArray
    ): Boolean {
        return withHandle(false) {
            JamesDspWrapper.setMultiEqualizer(it, enable, filterType, interpolationMode, bands)
        }
    }

    override fun setCompanderInternal(
        enable: Boolean,
        timeConstant: Float,
        granularity: Int,
        tfTransforms: Int,
        bands: DoubleArray
    ): Boolean {
        return withHandle(false) {
            JamesDspWrapper.setCompander(it, enable, timeConstant, granularity, tfTransforms, bands)
        }
    }

    override fun setVdcInternal(enable: Boolean, vdc: String): Boolean {
        return withHandle(false) { JamesDspWrapper.setVdc(it, enable, vdc) }
    }

    override fun setConvolverInternal(
        enable: Boolean,
        impulseResponse: FloatArray,
        irChannels: Int,
        irFrames: Int,
        irCrc: Int,
        irSampleRate: Int,
    ): Boolean {
        return withHandle(false) {
            JamesDspWrapper.setConvolver(it, DarwinStagePolicy.mainEnabled(enable, externalDarwinProcessing), impulseResponse, irChannels, irFrames)
        }
    }

    override fun setGraphicEqInternal(enable: Boolean, bands: String): Boolean {
        return withHandle(false) { JamesDspWrapper.setGraphicEq(it, enable, bands) }
    }

    override fun setLiveprog(enable: Boolean, path: String, documentToken: String?): Boolean =
        liveprogApplication.load(enable,
            FileLibraryPreference.createFullPathCompat(context, path),
            documentToken)

    fun updateLiveprogParameter(name: String, value: Float) =
        liveprogApplication.updateParameter(name, value) { reloadLiveprog() }

    override fun setLiveprogInternal(enable: Boolean, name: String, script: String): Boolean {
        return withHandle(false) { JamesDspWrapper.setLiveprog(it, enable, name, script) }
    }

    // Feature support
    override fun supportsEelVmAccess(): Boolean { return true }
    override fun supportsCustomCrossfeed(): Boolean { return true }

    // EEL VM utilities
    override fun requestEelVariables() = liveprogApplication.requestVariables()

    override fun manipulateEelVariable(name: String, value: Float): Boolean
    {
        return try {
            updateLiveprogParameter(name, value).thenAccept {
                if (it.status != LiveprogControlStatus.APPLIED &&
                    it.status != LiveprogControlStatus.RELOAD_REQUIRED)
                    Timber.w("LiveProg parameter update: ${it.status}")
            }
            true // Legacy adapter reports queue acceptance only.
        } catch (_: IllegalStateException) { false }
    }

    override fun freezeLiveprogExecution(freeze: Boolean)
    {
        try {
            liveprogControl.setFrozen(freeze).thenAccept {
                if (it.status != LiveprogControlStatus.APPLIED)
                    Timber.w("LiveProg freeze update: ${it.status}")
            }
        } catch (_: IllegalStateException) { Timber.w("LiveProg freeze rejected after close") }
    }
}
