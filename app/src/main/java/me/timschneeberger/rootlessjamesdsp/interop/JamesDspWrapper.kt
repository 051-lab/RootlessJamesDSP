package me.timschneeberger.rootlessjamesdsp.interop

import me.timschneeberger.rootlessjamesdsp.interop.structure.EelVmVariable
import me.timschneeberger.rootlessjamesdsp.interop.liveprog.LiveprogNativePrepared
import me.timschneeberger.rootlessjamesdsp.interop.liveprog.LiveprogNativeAdapter
import me.timschneeberger.rootlessjamesdsp.interop.liveprog.LiveprogCandidateCalls
import me.timschneeberger.rootlessjamesdsp.interop.liveprog.LiveprogNativeControl
import me.timschneeberger.rootlessjamesdsp.interop.liveprog.LiveprogSubmission
import me.timschneeberger.rootlessjamesdsp.interop.liveprog.LiveprogCompletion
import me.timschneeberger.rootlessjamesdsp.model.ProcessorMessage

typealias JamesDspHandle = Long

object JamesDspWrapper {
    // Memory management
    external fun alloc(callbacks: JamesDspCallbacks): JamesDspHandle
    external fun free(self: JamesDspHandle)
    external fun isHandleValid(self: JamesDspHandle): Boolean
    // Serialized control worker only; returns dropped stdout messages.
    external fun drainLiveprogOutput(self: JamesDspHandle): Long

    // One nonblocking registry/control admission. OK=1, BUSY=0, invalid=-1, rejected=-4.
    external fun tryDarwinHandoff(self: JamesDspHandle, external: Boolean, harmonics: Boolean,
        threshold: Float, release: Float, gain: Float): Int

    // Serialized LiveProg control worker. IDs remain owned until publish OK or discard.
    external fun prepareLiveprogCandidate(self: JamesDspHandle, source: ByteArray): LiveprogNativePrepared
    external fun prepareLiveprogCandidateWithParameters(self: JamesDspHandle, source: ByteArray,
        names: Array<ByteArray>, values: FloatArray): LiveprogNativePrepared
    external fun publishLiveprogCandidate(self: JamesDspHandle, candidate: Long, enabled: Boolean): Int
    external fun discardLiveprogCandidate(self: JamesDspHandle, candidate: Long): Int

    private external fun liveprogControl(self: JamesDspHandle, operation: Int, name: ByteArray?, value: Float): LiveprogNativeControl

    /** Borrows this engine: its owner must close the coordinator before free(self). */
    fun liveprogCandidateAdapter(self: JamesDspHandle) = createLiveprogCandidateAdapter(self) {}

    /** Takes engine ownership. Coordinator cleanup must be the final caller of adapter.close(). */
    fun liveprogOwnedCandidateAdapter(self: JamesDspHandle) = createLiveprogCandidateAdapter(self) { free(self) }

    private fun createLiveprogCandidateAdapter(self: JamesDspHandle, release: () -> Unit) = LiveprogNativeAdapter(self,
        object : LiveprogCandidateCalls {
            override fun prepare(handle: Long, source: ByteArray) = prepareLiveprogCandidate(handle, source)
            override fun prepareWithInitialParameters(handle: Long, source: ByteArray, names: Array<ByteArray>, values: FloatArray) =
                prepareLiveprogCandidateWithParameters(handle, source, names, values)
            override fun publish(handle: Long, candidate: Long, enabled: Boolean) =
                publishLiveprogCandidate(handle, candidate, enabled)
            override fun discard(handle: Long, candidate: Long) = discardLiveprogCandidate(handle, candidate)
            override fun control(handle: Long, operation: Int, name: ByteArray?, value: Float) =
                liveprogControl(handle, operation, name, value)
            override fun drainOutput(handle: Long) = drainLiveprogOutput(handle)
        }, release)

    // Benchmarking
    external fun getBenchmarkSize(): Int
    external fun runBenchmark(c0: DoubleArray, c1: DoubleArray)
    external fun loadBenchmark(c0: DoubleArray, c1: DoubleArray)

    // Processing (interleaved)
    external fun processInt16(self: JamesDspHandle, input: ShortArray, output: ShortArray, offset: Int = -1, length: Int = -1)
    external fun processInt8U24(self: JamesDspHandle, input: IntArray): IntArray
    external fun processInt24Packed(self: JamesDspHandle, input: BooleanArray): BooleanArray
    external fun processInt32(self: JamesDspHandle, input: IntArray, output: IntArray, offset: Int = -1, length: Int = -1)
    external fun processFloat(self: JamesDspHandle, input: FloatArray, output: FloatArray, offset: Int = -1, length: Int = -1)

    // Engine config
    external fun setSamplingRate(self: JamesDspHandle, sampleRate: Float, forceRefresh: Boolean)
    external fun configureSamplingRate(self: JamesDspHandle, sampleRate: Float, direct: Boolean): Boolean
    external fun setDirectSamplingRate(self: JamesDspHandle, sampleRate: Float, forceRefresh: Boolean)
    external fun setBlockSize(self: JamesDspHandle, frames: Int): Boolean

    // Effect config
    external fun setLimiter(self: JamesDspHandle, threshold: Float, release: Float): Boolean
    external fun setLimiterEnabled(self: JamesDspHandle, enabled: Boolean): Boolean
    external fun getLimiterGainReduction(self: JamesDspHandle): Float
    external fun setPostGain(self: JamesDspHandle, postGain: Float): Boolean
    external fun setMultiEqualizer(self: JamesDspHandle, enable: Boolean, filterType: Int, interpolationMode: Int, bands: DoubleArray): Boolean
    external fun setVdc(self: JamesDspHandle, enable: Boolean, vdcContents: String): Boolean
    external fun setCompander(self: JamesDspHandle, enable: Boolean, timeConstant: Float, granularity: Int, tfResolution: Int, bands: DoubleArray): Boolean
    external fun setReverb(self: JamesDspHandle, enable: Boolean, preset: Int): Boolean
    external fun setConvolver(self: JamesDspHandle, enable: Boolean, impulseResponse: FloatArray, irChannels: Int, irFrames: Int): Boolean
    external fun setGraphicEq(self: JamesDspHandle, enable: Boolean, graphicEq: String): Boolean
    external fun setCrossfeed(self: JamesDspHandle, enable: Boolean, mode: Int, customFcut: Int, customFeed: Int): Boolean
    external fun setBassBoost(self: JamesDspHandle, enable: Boolean, maxGain: Float): Boolean
    external fun setStereoEnhancement(self: JamesDspHandle, enable: Boolean, level: Float): Boolean
    external fun setVacuumTube(self: JamesDspHandle, enable: Boolean, level: Float): Boolean
    external fun setVacuumTubeHarmonicGain(self: JamesDspHandle, amount: Float): Boolean
    external fun setLiveprog(self: JamesDspHandle, enable: Boolean, id: String, liveprogContent: String): Boolean

    // EEL VM utilities
    external fun enumerateEelVariables(self: JamesDspHandle): ArrayList<EelVmVariable>
    external fun manipulateEelVariable(self: JamesDspHandle, name: String, value: Float): Boolean
    external fun freezeLiveprogExecution(self: JamesDspHandle, freeze: Boolean)
    external fun eelErrorCodeToString(errorCode: Int): String

    // Callbacks
    interface JamesDspCallbacks
    {
        fun onLiveprogStarted(submission: LiveprogSubmission) {}
        fun onLiveprogCompleted(completion: LiveprogCompletion) {}
        fun onLiveprogOutput(message: String)
        fun onLiveprogExec(id: String)
        fun onLiveprogResult(resultCode: Int, id: String, errorMessage: String?)
        fun onVdcParseError()
        fun onConvolverParseError(errorCode: ProcessorMessage.ConvolverErrorCode)
    }

    init
    {
        System.loadLibrary("jamesdsp-wrapper")
    }
}
