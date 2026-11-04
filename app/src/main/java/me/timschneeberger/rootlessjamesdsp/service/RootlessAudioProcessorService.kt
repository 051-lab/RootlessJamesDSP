package me.timschneeberger.rootlessjamesdsp.service

import me.timschneeberger.rootlessjamesdsp.interop.liveprog.LiveprogControlStatus
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.core.content.getSystemService
import androidx.lifecycle.Observer
import androidx.lifecycle.asLiveData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import me.timschneeberger.rootlessjamesdsp.BuildConfig
import me.timschneeberger.rootlessjamesdsp.R
import me.timschneeberger.rootlessjamesdsp.flavor.CrashlyticsImpl
import me.timschneeberger.rootlessjamesdsp.dsp.DarwinFilterPackage
import me.timschneeberger.rootlessjamesdsp.dsp.DarwinOversampling
import me.timschneeberger.rootlessjamesdsp.dsp.Pcm16Converter
import me.timschneeberger.rootlessjamesdsp.interop.JamesDspLocalEngine
import me.timschneeberger.rootlessjamesdsp.interop.PreferenceCache
import me.timschneeberger.rootlessjamesdsp.interop.ProcessorMessageHandler
import me.timschneeberger.rootlessjamesdsp.interop.sanitizeFiniteFloat
import me.timschneeberger.rootlessjamesdsp.model.IEffectSession
import me.timschneeberger.rootlessjamesdsp.model.ProcessorMessage
import me.timschneeberger.rootlessjamesdsp.model.preference.AudioEncoding
import me.timschneeberger.rootlessjamesdsp.model.room.AppBlocklistDatabase
import me.timschneeberger.rootlessjamesdsp.model.room.AppBlocklistRepository
import me.timschneeberger.rootlessjamesdsp.model.room.BlockedApp
import me.timschneeberger.rootlessjamesdsp.model.rootless.SessionRecordingPolicyEntry
import me.timschneeberger.rootlessjamesdsp.session.rootless.OnRootlessSessionChangeListener
import me.timschneeberger.rootlessjamesdsp.session.rootless.RootlessSessionDatabase
import me.timschneeberger.rootlessjamesdsp.session.rootless.RootlessSessionManager
import me.timschneeberger.rootlessjamesdsp.session.rootless.SessionRecordingPolicyManager
import me.timschneeberger.rootlessjamesdsp.utils.Constants
import me.timschneeberger.rootlessjamesdsp.utils.Constants.ACTION_PREFERENCES_UPDATED
import me.timschneeberger.rootlessjamesdsp.utils.Constants.ACTION_SAMPLE_RATE_UPDATED
import me.timschneeberger.rootlessjamesdsp.utils.Constants.ACTION_SERVICE_HARD_REBOOT_CORE
import me.timschneeberger.rootlessjamesdsp.utils.Constants.ACTION_SERVICE_RELOAD_LIVEPROG
import me.timschneeberger.rootlessjamesdsp.utils.Constants.ACTION_SERVICE_SOFT_REBOOT_CORE
import me.timschneeberger.rootlessjamesdsp.utils.Constants.ACTION_SERVICE_UPDATE_LIVEPROG_PARAMETER
import me.timschneeberger.rootlessjamesdsp.utils.extensions.CompatExtensions.getParcelableAs
import me.timschneeberger.rootlessjamesdsp.utils.extensions.ContextExtensions.registerLocalReceiver
import me.timschneeberger.rootlessjamesdsp.utils.extensions.ContextExtensions.sendLocalBroadcast
import me.timschneeberger.rootlessjamesdsp.utils.extensions.ContextExtensions.toast
import me.timschneeberger.rootlessjamesdsp.utils.extensions.ContextExtensions.unregisterLocalReceiver
import me.timschneeberger.rootlessjamesdsp.utils.extensions.PermissionExtensions.hasRecordPermission
import me.timschneeberger.rootlessjamesdsp.utils.notifications.Notifications
import me.timschneeberger.rootlessjamesdsp.utils.notifications.ServiceNotificationHelper
import me.timschneeberger.rootlessjamesdsp.utils.preferences.Preferences
import me.timschneeberger.rootlessjamesdsp.utils.sdkAbove
import org.koin.android.ext.android.inject
import timber.log.Timber
import java.io.IOException
import java.io.File
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.math.log10
import kotlin.math.min


@RequiresApi(Build.VERSION_CODES.Q)
class RootlessAudioProcessorService : BaseAudioProcessorService() {
    // System services
    private lateinit var mediaProjectionManager: MediaProjectionManager
    private lateinit var notificationManager: NotificationManager
    private lateinit var audioManager: AudioManager

    // Media projection token
    private var mediaProjection: MediaProjection? = null
    private var mediaProjectionStartIntent: Intent? = null

    // Processing
    @Volatile private var recreateRecorderRequested = false
    @Volatile private var recorderThread: Thread? = null
    @Volatile private var activeRecorder: AudioRecord? = null
    @Volatile private var activeTrack: AudioTrack? = null
    private lateinit var engine: JamesDspLocalEngine
    private val processorMessageHandler = ProcessorMessageHandler()
    @Volatile private var darwinEngine: JamesDspLocalEngine? = null
    @Volatile private var activeDarwinConfig: DarwinConfig? = null
    private var activeDarwinHeadroomDb = 0f
    private var activeDarwinFirLatencySamples = 0.0
    private val pendingDarwinUpdate = AtomicReference<DarwinUpdate?>(null)
    private val pendingBypass = AtomicReference<Boolean?>(null)
    private val darwinRequests = DarwinRequestGate<DarwinConfig>()
    private val retiredDarwinEngines =
        AtomicReferenceArray<JamesDspLocalEngine?>(DARWIN_RETIREMENT_CAPACITY)
    private val deferredDarwinRetirement = AtomicReference<JamesDspLocalEngine?>(null)
    private val darwinMaintenanceSignal = Semaphore(0)
    private val darwinPreferenceSyncPending = AtomicBoolean(false)
    private val darwinSyncNamespaces = arrayOf(
        Constants.PREF_DARWIN,
        Constants.PREF_CONVOLVER,
        Constants.PREF_TUBE,
        Constants.PREF_OUTPUT,
    )
    @Volatile private var darwinMaintenanceStopping = false
    private var darwinMaintenanceThread: Thread? = null
    @Volatile private var processingSampleRate = 48000
    @Volatile private var processingBufferFrames = 4096
    private var processingBypassed = false
    private val isRunning: Boolean
        get() = recorderThread?.isAlive == true

    // Session management
    private lateinit var sessionManager: RootlessSessionManager
    private var sessionLossRetryCount = 0
    @Volatile
    private var notificationSessions: Array<IEffectSession> = emptyArray()

    // Idle detection
    @Volatile private var isProcessorIdle = false
    @Volatile private var suspendOnIdle = false

    // Exclude restricted apps flag
    private var excludeRestrictedSessions = false

    // Termination flags
    @Volatile private var isProcessorDisposing = false
    @Volatile private var isServiceDisposing = false

    // Shared preferences
    private val preferences: Preferences.App by inject()
    private val preferencesVar: Preferences.Var by inject()

    // Room databases
    private val applicationScope = CoroutineScope(SupervisorJob())
    private val blockedAppDatabase by lazy { AppBlocklistDatabase.getDatabase(this, applicationScope) }
    private val blockedAppRepository by lazy { AppBlocklistRepository(blockedAppDatabase.appBlocklistDao()) }
    private val blockedApps by lazy { blockedAppRepository.blocklist.asLiveData() }
    private val blockedAppObserver = Observer<List<BlockedApp>?> {
        Timber.d("blockedAppObserver: Database changed; ignored=${!isRunning}")
        if(isRunning)
            recreateRecorderRequested = true
    }

    @SuppressLint("ForegroundServiceType")
    override fun onCreate() {
        super.onCreate()

        // Get reference to system services
        audioManager = getSystemService<AudioManager>()!!
        mediaProjectionManager = applicationContext.getSystemService<MediaProjectionManager>()!!
        notificationManager = getSystemService<NotificationManager>()!!

        // Setup session manager
        sessionManager = RootlessSessionManager(this)
        sessionManager.sessionDatabase.setOnSessionLossListener(onSessionLossListener)
        sessionManager.sessionDatabase.setOnAppProblemListener(onAppProblemListener)
        sessionManager.sessionDatabase.registerOnSessionChangeListener(onSessionChangeListener)
        sessionManager.sessionPolicyDatabase.registerOnRestrictedSessionChangeListener(onSessionPolicyChangeListener)

        // Setup core engine
        engine = JamesDspLocalEngine(this, processorMessageHandler).apply {
            externalDarwinConvolver = true
        }
        startDarwinMaintenance()

        // Setup general-purpose broadcast receiver
        val filter = IntentFilter()
        filter.addAction(ACTION_PREFERENCES_UPDATED)
        filter.addAction(ACTION_SAMPLE_RATE_UPDATED)
        filter.addAction(ACTION_SERVICE_RELOAD_LIVEPROG)
        filter.addAction(ACTION_SERVICE_UPDATE_LIVEPROG_PARAMETER)
        filter.addAction(ACTION_SERVICE_HARD_REBOOT_CORE)
        filter.addAction(ACTION_SERVICE_SOFT_REBOOT_CORE)
        filter.addAction(Constants.ACTION_PROCESSING_BYPASS)
        registerLocalReceiver(broadcastReceiver, filter)

        // Setup shared preferences
        preferences.registerOnSharedPreferenceChangeListener(preferencesListener)
        loadFromPreferences(getString(R.string.key_powersave_suspend))
        loadFromPreferences(getString(R.string.key_session_exclude_restricted))

        // Setup database observer
        blockedApps.observeForever(blockedAppObserver)

        notificationManager.cancel(Notifications.ID_SERVICE_STARTUP)

        // No need to recreate in this stage
        recreateRecorderRequested = false

        // Launch foreground service
        startForeground(
            Notifications.ID_SERVICE_STATUS,
            ServiceNotificationHelper.createServiceNotification(this, arrayOf()),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        )
    }

    override fun onStartCommand(intent: Intent, flags: Int, startId: Int): Int {

        Timber.d("onStartCommand")

        // Handle intent action
        when (intent.action) {
            null -> {
                Timber.wtf("onStartCommand: intent.action is null")
            }
            ACTION_START -> {
                Timber.d("Starting service")
            }
            ACTION_STOP -> {
                Timber.d("Stopping service")
                stopSelf()
                return START_NOT_STICKY
            }
        }

        if (isRunning) {
            return START_NOT_STICKY
        }

        // Cancel outdated notifications
        notificationManager.cancel(Notifications.ID_SERVICE_SESSION_LOSS)
        notificationManager.cancel(Notifications.ID_SERVICE_APPCOMPAT)

        // Setup media projection
        mediaProjectionStartIntent = intent.extras?.getParcelableAs(EXTRA_MEDIA_PROJECTION_DATA)

        mediaProjection = try {
            mediaProjectionManager.getMediaProjection(
                Activity.RESULT_OK,
                mediaProjectionStartIntent!!
            )
        }
        catch (ex: Exception) {
            Timber.e("Failed to acquire media projection")
            sendLocalBroadcast(Intent(Constants.ACTION_DISCARD_AUTHORIZATION))
            Timber.e(ex)
            null
        }

        mediaProjection?.registerCallback(projectionCallback, Handler(Looper.getMainLooper()))

        if (mediaProjection != null) {
            startRecording()
            sendLocalBroadcast(Intent(Constants.ACTION_SERVICE_STARTED))
        } else {
            Timber.w("Failed to capture audio")
            stopSelf()
        }

        return START_REDELIVER_INTENT
    }

    override fun onDestroy() {
        isServiceDisposing = true
        // Drain publication admission before stopping producers and taking the final pending update.
        darwinRequests.close()

        // Stop recording before releasing any native engine used by the worker.
        // If a device refuses to unblock audio I/O, leave native state alive rather
        // than freeing it while the audio thread may still be inside JNI.
        val recorderStopped = stopRecording()
        if (recorderStopped) {
            pendingDarwinUpdate.getAndSet(null)?.engine?.close()
            stopDarwinMaintenance()
            engine.close()
        } else {
            Timber.e("Recorder thread did not terminate; retaining native engines")
        }
        applicationScope.cancel()

        // Stop foreground service
        stopForeground(STOP_FOREGROUND_REMOVE)

        // Notify app about service termination
        sendLocalBroadcast(Intent(Constants.ACTION_SERVICE_STOPPED))

        // Unregister database observer
        blockedApps.removeObserver(blockedAppObserver)

        // Unregister receivers and release resources
        unregisterLocalReceiver(broadcastReceiver)
        mediaProjection?.unregisterCallback(projectionCallback)
        mediaProjection?.stop()
        mediaProjection = null
        mediaProjectionStartIntent = null

        sessionManager.sessionPolicyDatabase.unregisterOnRestrictedSessionChangeListener(onSessionPolicyChangeListener)
        sessionManager.sessionDatabase.unregisterOnSessionChangeListener(onSessionChangeListener)
        sessionManager.destroy()

        preferences.unregisterOnSharedPreferenceChangeListener(preferencesListener)
        notificationManager.cancel(Notifications.ID_SERVICE_STATUS)

        stopSelf()
        super.onDestroy()
    }

    // Preferences listener
    private val preferencesListener = SharedPreferences.OnSharedPreferenceChangeListener {
            _, key ->
        loadFromPreferences(key)
    }

    // Projection termination callback
    private val projectionCallback = object: MediaProjection.Callback() {
        override fun onStop() {
            if(isServiceDisposing) {
                // Planned shutdown
                return
            }

            Timber.w("Capture permission revoked. Stopping service.")

            sendLocalBroadcast(Intent(Constants.ACTION_DISCARD_AUTHORIZATION))

            if(!preferencesVar.get<Boolean>(R.string.key_is_activity_active))
                this@RootlessAudioProcessorService.toast(getString(R.string.capture_permission_revoked_toast))

            notificationManager.cancel(Notifications.ID_SERVICE_STATUS)
            stopSelf()
        }
    }

    // General purpose broadcast receiver
    private val broadcastReceiver: BroadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                ACTION_SAMPLE_RATE_UPDATED -> if (isRunning)
                    engine.syncWithPreferences(arrayOf(Constants.PREF_CONVOLVER))
                ACTION_PREFERENCES_UPDATED -> {
                    applyOutputStages(readOutputConfig())
                    var darwinChanged = false
                    readDarwinConfig().let { config ->
                        if (!darwinRequests.isCurrent(config)) {
                            darwinChanged = true
                            prepareDarwinUpdate(config)
                        }
                    }
                    if (!darwinChanged) engine.syncWithPreferences()
                }
                ACTION_SERVICE_RELOAD_LIVEPROG -> engine.reloadLiveprog(
                    intent.getStringExtra(Constants.EXTRA_LIVEPROG_DOCUMENT_TOKEN))
                ACTION_SERVICE_UPDATE_LIVEPROG_PARAMETER -> {
                    val name = intent.getStringExtra(Constants.EXTRA_LIVEPROG_PARAMETER_NAME)
                    val value = intent.getFloatExtra(Constants.EXTRA_LIVEPROG_PARAMETER_VALUE, Float.NaN)
                    if (!name.isNullOrBlank() && value.isFinite()) {
                        try {
                            engine.updateLiveprogParameter(name, value).whenComplete { result, error ->
                                if (error != null) Timber.w(error, "LiveProg parameter update failed")
                                else if (result.status != LiveprogControlStatus.APPLIED &&
                                    result.status != LiveprogControlStatus.RELOAD_REQUIRED)
                                    Timber.w("LiveProg parameter update: ${result.status}")
                            }
                        } catch (_: IllegalStateException) { Timber.w("LiveProg parameter update rejected after close") }
                    }
                }
                ACTION_SERVICE_HARD_REBOOT_CORE -> restartRecording()
                ACTION_SERVICE_SOFT_REBOOT_CORE -> requestAudioRecordRecreation()
                Constants.ACTION_PROCESSING_BYPASS -> pendingBypass.set(
                    intent.getBooleanExtra(Constants.EXTRA_PROCESSING_BYPASSED, false)
                )
            }
        }
    }

    // Session loss listener
    private val onSessionLossListener = object: RootlessSessionDatabase.OnSessionLossListener {
        override fun onSessionLost(sid: Int) {
            // Push notification if enabled
            if(!preferences.get<Boolean>(R.string.key_session_loss_ignore)) {
                // Check if retry count exceeded
                if(sessionLossRetryCount < SESSION_LOSS_MAX_RETRIES) {
                    // Retry
                    sessionLossRetryCount++
                    Timber.d("Session lost. Retry count: $sessionLossRetryCount/$SESSION_LOSS_MAX_RETRIES")
                    sessionManager.pollOnce(false)
                    restartRecording()
                    return
                }
                else {
                    sessionLossRetryCount = 0
                    Timber.d("Giving up on saving session. User interaction required.")
                }

                // Request users attention
                notificationManager.cancel(Notifications.ID_SERVICE_STATUS)
                ServiceNotificationHelper.pushSessionLossNotification(this@RootlessAudioProcessorService, mediaProjectionStartIntent)
                this@RootlessAudioProcessorService.toast(getString(R.string.session_control_loss_toast), false)
                Timber.w("Terminating service due to session loss")
                stopSelf()
            }
        }
    }

    // Session change listener
    private val onSessionChangeListener = object : OnRootlessSessionChangeListener {
        override fun onSessionChanged(sessionList: HashMap<Int, IEffectSession>) {
            isProcessorIdle = sessionList.size == 0
            Timber.d("onSessionChanged: isProcessorIdle=$isProcessorIdle")

            notificationSessions = sessionList.values.toTypedArray()

            ServiceNotificationHelper.pushServiceNotification(
                this@RootlessAudioProcessorService,
                notificationSessions
            )
        }
    }

    // App problem listener
    private val onAppProblemListener = object : RootlessSessionDatabase.OnAppProblemListener {
        override fun onAppProblemDetected(uid: Int) {
            // Push notification if enabled
            if(!preferences.get<Boolean>(R.string.key_session_app_problem_ignore)) {
                // Request users attention
                notificationManager.cancel(Notifications.ID_SERVICE_STATUS)

                // Determine if we should redirect instantly, or push a non-intrusive notification
                if(preferencesVar.get<Boolean>(R.string.key_is_activity_active) ||
                    preferencesVar.get<Boolean>(R.string.key_is_app_compat_activity_active)) {
                    startActivity(
                        ServiceNotificationHelper.createAppTroubleshootIntent(
                            this@RootlessAudioProcessorService,
                            mediaProjectionStartIntent,
                            uid,
                            directLaunch = true
                        )
                    )
                    notificationManager.cancel(Notifications.ID_SERVICE_APPCOMPAT)
                }
                else
                    ServiceNotificationHelper.pushAppIssueNotification(this@RootlessAudioProcessorService, mediaProjectionStartIntent, uid)

                this@RootlessAudioProcessorService.toast(getString(R.string.session_app_compat_toast), false)
                Timber.w("Terminating service due to app incompatibility; redirect user to troubleshooting options")
                stopSelf()
            }
        }
    }

    // Session policy change listener
    private val onSessionPolicyChangeListener = object : SessionRecordingPolicyManager.OnSessionRecordingPolicyChangeListener {
        override fun onSessionRecordingPolicyChanged(sessionList: HashMap<String, SessionRecordingPolicyEntry>, isMinorUpdate: Boolean) {
            if(!this@RootlessAudioProcessorService.excludeRestrictedSessions) {
                Timber.d("onRestrictedSessionChanged: blocked; excludeRestrictedSessions disabled")
                return
            }

            if(!isMinorUpdate) {
                Timber.d("onRestrictedSessionChanged: major update detected; requesting soft-reboot")
                requestAudioRecordRecreation()
            }
            else {
                Timber.d("onRestrictedSessionChanged: minor update detected")
            }
        }
    }

    private fun loadFromPreferences(key: String?){
        when (key) {
            getString(R.string.key_powersave_suspend) -> {
                suspendOnIdle = preferences.get<Boolean>(R.string.key_powersave_suspend)
                Timber.d("Suspend on idle set to $suspendOnIdle")
            }
            getString(R.string.key_session_exclude_restricted) -> {
                excludeRestrictedSessions = preferences.get<Boolean>(R.string.key_session_exclude_restricted)
                Timber.d("Exclude restricted set to $excludeRestrictedSessions")

                requestAudioRecordRecreation()
            }
        }
    }

    // Request recreation of the AudioRecord object to update AudioPlaybackRecordingConfiguration
    fun requestAudioRecordRecreation() {
        if(isProcessorDisposing || isServiceDisposing) {
            Timber.e("recreateAudioRecorder: service or processor already disposing")
            return
        }

        recreateRecorderRequested = true
    }

    // Start recording thread
    @SuppressLint("BinaryOperationInTimber")
    @Synchronized
    private fun startRecording() {
        if (isServiceDisposing || recorderThread?.isAlive == true)
            return

        // Sanity check
        if (!hasRecordPermission()) {
            Timber.e("Record audio permission missing. Can't record")
            stopSelf()
            return
        }

        // Load preferences
        val encoding = AudioEncoding.fromInt(
            preferences.get<String>(R.string.key_audioformat_encoding).toIntOrNull() ?: 1
        )
        val bufferSize = preferences.get<Float>(R.string.key_audioformat_buffersize)
            .takeIf(Float::isFinite)
            ?.toInt()
            ?.coerceIn(MIN_BUFFER_SAMPLES, MAX_BUFFER_SAMPLES)
            ?.let { it - it % 2 }
            ?: resources.getInteger(R.integer.default_audioformat_buffersize)
        val bufferFrames = bufferSize / 2
        val bufferSizeBytes = when (encoding) {
            AudioEncoding.PcmFloat -> bufferSize * Float.SIZE_BYTES
            else -> bufferSize * Short.SIZE_BYTES
        }
        val encodingFormat = when (encoding) {
            AudioEncoding.PcmShort -> AudioFormat.ENCODING_PCM_16BIT
            else -> AudioFormat.ENCODING_PCM_FLOAT
        }
        val sampleRate = determineSamplingRate().coerceIn(MIN_SAMPLE_RATE, MAX_SAMPLE_RATE)
        if(engine.sampleRate.toInt() != sampleRate)
            Timber.d("Sampling rate changed to ${sampleRate}Hz")
        if (!engine.setDirectSamplingRate(sampleRate.toFloat())) {
            Timber.e("Unable to configure $sampleRate Hz DSP format")
            stopSelf()
            return
        }
        if (!engine.reserveProcessingFrames(bufferFrames)) {
            Timber.e("Unable to reserve $bufferFrames DSP frames")
            stopSelf()
            return
        }
        processingSampleRate = sampleRate
        processingBufferFrames = bufferFrames
        val darwinConfig = readDarwinConfig()
        darwinRequests.request(darwinConfig) { pendingDarwinUpdate.getAndSet(null) }?.engine?.close()
        val darwinUpdate = try {
            buildDarwinUpdate(darwinConfig, sampleRate, bufferFrames)
        } catch (ex: Exception) {
            Timber.e(ex, "Unable to initialize Darwin processing")
            val fallback = darwinConfig.copy(enabled = false)
            if (darwinRequests.restoreIfCurrent(darwinConfig, fallback))
                reportDarwinError(darwinConfig)
            DarwinUpdate(fallback, null, 0f, 0.0, readOutputConfig())
        }
        commitDarwinUpdate(darwinUpdate)

        Timber.i("Sample rate: $sampleRate; Encoding: ${encoding.name}; " +
                "Buffer size: $bufferSize; Buffer size (bytes): $bufferSizeBytes ; " +
                "HAL buffer size (bytes): ${determineBufferSize()}")

        // Create recorder and track
        var recorder: AudioRecord
        val track: AudioTrack
        var trackFailure: Exception? = null
        try {
            recorder = buildAudioRecord(encodingFormat, sampleRate, bufferSizeBytes)
        }
        catch(ex: Exception) {
            Timber.e("Failed to create initial audio record")
            Timber.e(ex)
            stopSelf()
            return
        }
        track = (try {
            buildAudioTrack(
                encodingFormat,
                sampleRate,
                bufferSizeBytes
            )
        } catch (ex: Exception) {
            trackFailure = ex
            if (darwinEngine == null) null else {
            Timber.w(ex, "Audio track initialization failed with Darwin enabled; retrying without Darwin")
            darwinEngine?.close()
            darwinEngine = null
            activeDarwinHeadroomDb = 0f
            activeDarwinFirLatencySamples = 0.0
            engine.externalDarwinProcessing = false
            engine.externalDarwinHarmonics = false
            applyOutputStages(readOutputConfig())
            engine.syncWithPreferences(arrayOf(
                Constants.PREF_DARWIN,
                Constants.PREF_CONVOLVER,
                Constants.PREF_TUBE,
                Constants.PREF_OUTPUT,
            ))
            try {
                buildAudioTrack(encodingFormat, sampleRate, bufferSizeBytes)
            } catch (retry: Exception) {
                ex.addSuppressed(retry)
                null
            }
            }
        }) ?: run {
            Timber.e(trackFailure, "Failed to create audio track")
            recorder.release()
            stopSelf()
            return
        }

        activeRecorder = recorder
        activeTrack = track

        // TODO Move all audio-related code to C++
        val handoff = DarwinAudioHandoff<DarwinUpdate>()
        val thread = Thread {
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                // Rebuilding the processing pipeline must not overwrite the current
                // session-aware notification with a false "idle" state.
                ServiceNotificationHelper.pushServiceNotification(
                    applicationContext,
                    notificationSessions,
                )

                val floatBuffer = FloatArray(bufferSize)
                val floatOutBuffer = FloatArray(bufferSize)
                val shortBuffer = ShortArray(bufferSize)
                val shortOutBuffer = ShortArray(bufferSize)
                val darwinFloatOutBuffer = FloatArray(bufferSize)
                val pcm16Converter = Pcm16Converter()
                val fadeFrames = min(bufferFrames, sampleRate / 50) // 20 ms
                var fadeInNextBuffer = false
                var processingLoad = 0f
                var lastStatusUpdate = 0L
                while (!isProcessorDisposing) {
                    if(recreateRecorderRequested) {
                        recreateRecorderRequested = false
                        Timber.d("Recreating recorder without stopping thread...")

                        // Suspend track, release recorder
                        activeRecorder = null
                        runCatching { recorder.stop() }
                        runCatching { track.stop() }
                        recorder.release()

                        if (isProcessorDisposing)
                            break
                        if (mediaProjection == null) {
                            Timber.e("Media projection handle is null, stopping service")
                            stopSelf()
                            return@Thread
                        }

                        // Recreate recorder with new AudioPlaybackRecordingConfiguration
                        recorder = buildAudioRecord(encodingFormat, sampleRate, bufferSizeBytes)
                        activeRecorder = recorder
                        Timber.d("Recorder recreated")
                        if (isProcessorDisposing)
                            break
                    }

                    // Suspend core while idle
                    if(isProcessorIdle && suspendOnIdle)
                    {
                        if(recorder.state == AudioRecord.STATE_INITIALIZED &&
                            recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
                            recorder.stop()
                        if(track.state == AudioTrack.STATE_INITIALIZED &&
                            track.playState != AudioTrack.PLAYSTATE_STOPPED)
                            track.stop()

                        try {
                            Thread.sleep(50)
                        }
                        catch(e: InterruptedException) {
                            break
                        }
                        continue
                    }

                    // Resume recorder if suspended
                    if(recorder.recordingState == AudioRecord.RECORDSTATE_STOPPED) {
                        recorder.startRecording()
                    }
                    // Resume track if suspended
                    if(track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                        track.play()
                    }

                    val readCount = if(encoding == AudioEncoding.PcmShort)
                        recorder.read(shortBuffer, 0, shortBuffer.size, AudioRecord.READ_BLOCKING)
                    else
                        recorder.read(floatBuffer, 0, floatBuffer.size, AudioRecord.READ_BLOCKING)
                    if (readCount <= 0) {
                        if (isProcessorDisposing) break
                        throw IOException("AudioRecord.read failed: $readCount")
                    }
                    val sampleCount = readCount - readCount % 2
                    if (sampleCount == 0)
                        continue

                    val waitingForHandoff = handoff.isWaiting
                    val fadingIn = fadeInNextBuffer && !waitingForHandoff
                    val darwinUpdate = if (
                        !waitingForHandoff && !fadingIn && deferredDarwinRetirement.get() == null
                    ) pendingDarwinUpdate.getAndSet(null) else null
                    if (darwinUpdate != null) handoff.offer(darwinUpdate)
                    val bypassUpdate = if (!waitingForHandoff && !fadingIn)
                        pendingBypass.getAndSet(null)?.takeIf { it != processingBypassed }
                    else null
                    val fadingOut = darwinUpdate != null || bypassUpdate != null
                    val processingStart = System.nanoTime()

                    if(encoding == AudioEncoding.PcmShort) {
                        if (handoff.silence(shortOutBuffer, sampleCount)) {
                            // Retained transition is muted while admission is busy.
                        } else if (processingBypassed) {
                            shortBuffer.copyInto(shortOutBuffer, endIndex = sampleCount)
                            if (fadingIn) DarwinOversampling.fadeHead(shortOutBuffer, fadeFrames, sampleCount)
                            if (fadingOut) DarwinOversampling.fadeTail(shortOutBuffer, fadeFrames, sampleCount)
                        } else {
                            pcm16Converter.decode(shortBuffer, floatBuffer, sampleCount)
                            engine.processFloat(floatBuffer, floatOutBuffer, 0, sampleCount)
                            darwinEngine?.let { darwin ->
                                darwin.processFloat(floatOutBuffer, darwinFloatOutBuffer, 0, sampleCount)
                                darwinFloatOutBuffer.copyInto(floatOutBuffer, endIndex = sampleCount)
                            }
                            if (fadingIn) DarwinOversampling.fadeHead(floatOutBuffer, fadeFrames, sampleCount)
                            if (fadingOut) DarwinOversampling.fadeTail(floatOutBuffer, fadeFrames, sampleCount)
                            pcm16Converter.encode(floatOutBuffer, shortOutBuffer, sampleCount)
                        }
                    }
                    else {
                        if (handoff.silence(floatOutBuffer, sampleCount)) {
                            // No native control or processing wait on this buffer.
                        } else if (processingBypassed) floatBuffer.copyInto(floatOutBuffer, endIndex = sampleCount) else {
                            engine.processFloat(floatBuffer, floatOutBuffer, 0, sampleCount)
                            darwinEngine?.let { darwin ->
                                darwin.processFloat(floatOutBuffer, darwinFloatOutBuffer, 0, sampleCount)
                                darwinFloatOutBuffer.copyInto(floatOutBuffer, endIndex = sampleCount)
                            }
                        }
                        if (fadingIn) DarwinOversampling.fadeHead(floatOutBuffer, fadeFrames, sampleCount)
                        if (fadingOut) DarwinOversampling.fadeTail(floatOutBuffer, fadeFrames, sampleCount)
                    }

                    val processingElapsedNanos = System.nanoTime() - processingStart
                    if (encoding == AudioEncoding.PcmShort)
                        writeFully(track, shortOutBuffer, sampleCount)
                    else
                        writeFully(track, floatOutBuffer, sampleCount)

                    val bufferDurationNanos = sampleCount / 2 * 1_000_000_000.0 / sampleRate
                    processingLoad = updateProcessingLoad(processingLoad, processingElapsedNanos, bufferDurationNanos)
                    if (isProcessorDisposing) break

                    if (darwinUpdate != null || waitingForHandoff) {
                        val result = handoff.attempt(::tryCommitDarwinUpdate) { stale ->
                            stale.engine?.let(::retireDarwinEngine)
                        }
                        fadeInNextBuffer = result != DarwinCommitResult.BUSY
                    } else if (fadingOut) fadeInNextBuffer = true
                    else if (fadingIn) fadeInNextBuffer = false
                    bypassUpdate?.let { processingBypassed = it }

                    SystemClock.elapsedRealtime().let { now ->
                        if (now - lastStatusUpdate >= STATUS_UPDATE_INTERVAL_MS) {
                            lastStatusUpdate = now
                            reportProcessingStatus(track, processingLoad, sampleRate)
                        }
                    }
                }
            } catch (e: IOException) {
                Timber.w(e)
                if (!isProcessorDisposing)
                    stopSelf()
            } catch (e: Exception) {
                Timber.e("Exception in recorderThread raised")
                Timber.e(e)
                stopSelf()
            } finally {
                // Clean up recorder and track
                activeRecorder = null
                activeTrack = null
                runCatching {
                    if(recorder.state == AudioRecord.STATE_INITIALIZED &&
                        recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
                }
                runCatching {
                    if(track.state == AudioTrack.STATE_INITIALIZED &&
                        track.playState != AudioTrack.PLAYSTATE_STOPPED) track.stop()
                }
                runCatching { recorder.release() }
                runCatching { track.release() }
                try {
                    handoff.abandon()?.engine?.close()
                } finally {
                    try { darwinEngine?.close() }
                    finally {
                        darwinEngine = null
                        if (recorderThread === Thread.currentThread()) recorderThread = null
                    }
                }
            }
        }
        recorderThread = thread
        thread.start()
    }

    // Terminate recording thread
    @Synchronized
    fun stopRecording(): Boolean {
        val thread = recorderThread ?: return true
        isProcessorDisposing = true
        runCatching {
            activeRecorder?.takeIf { it.recordingState == AudioRecord.RECORDSTATE_RECORDING }?.stop()
        }
        runCatching {
            activeTrack?.takeIf { it.playState != AudioTrack.PLAYSTATE_STOPPED }?.stop()
        }
        thread.interrupt()

        if (thread !== Thread.currentThread()) {
            var interrupted = false
            try {
                thread.join(RECORDING_THREAD_SHUTDOWN_TIMEOUT_MS)
            } catch (_: InterruptedException) {
                interrupted = true
            }
            if (interrupted)
                Thread.currentThread().interrupt()
        }

        val stopped = !thread.isAlive
        if (!stopped)
            Timber.e("Recorder thread did not stop within ${RECORDING_THREAD_SHUTDOWN_TIMEOUT_MS}ms")
        else if (recorderThread === thread)
            recorderThread = null
        return stopped
    }

    private fun writeFully(track: AudioTrack, buffer: ShortArray, size: Int) {
        var offset = 0
        while (offset < size && !isProcessorDisposing) {
            val written = track.write(buffer, offset, size - offset, AudioTrack.WRITE_BLOCKING)
            if (written <= 0)
                throw IOException("AudioTrack.write failed: $written")
            offset += written
        }
    }

    private fun writeFully(track: AudioTrack, buffer: FloatArray, size: Int) {
        var offset = 0
        while (offset < size && !isProcessorDisposing) {
            val written = track.write(buffer, offset, size - offset, AudioTrack.WRITE_BLOCKING)
            if (written <= 0)
                throw IOException("AudioTrack.write failed: $written")
            offset += written
        }
    }

    // Hard restart recording thread
    @Synchronized
    fun restartRecording() {
        if(isProcessorDisposing || isServiceDisposing) {
            Timber.e("restartRecording: service or processor already disposing")
            return
        }

        if (!restartAfterProducerStopped(stop = ::stopRecording, restart = {
            isProcessorDisposing = false
            recreateRecorderRequested = false
            startRecording()
        })) Timber.e("Recorder restart skipped; old producer has not stopped")
    }

    private fun buildAudioTrack(encoding: Int, sampleRate: Int, bufferSizeBytes: Int): AudioTrack {
        val attributesBuilder = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_UNKNOWN)
            .setContentType(AudioAttributes.CONTENT_TYPE_UNKNOWN)
            .setFlags(0)

        sdkAbove(Build.VERSION_CODES.Q) {
            attributesBuilder.setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
        }

        val format = AudioFormat.Builder()
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .setEncoding(encoding)
            .setSampleRate(sampleRate)
            .build()

        val frameSizeInBytes: Int = if (encoding == AudioFormat.ENCODING_PCM_16BIT) {
            2 /* channels */ * 2 /* bytes */
        } else {
            2 /* channels */ * 4 /* bytes */
        }

        val bufferSize = if (((bufferSizeBytes % frameSizeInBytes) != 0 || bufferSizeBytes < 1)) {
            Timber.e("Invalid audio buffer size $bufferSizeBytes")
            128 * (bufferSizeBytes / 128)
        }
        else bufferSizeBytes

        Timber.d("Using buffer size $bufferSize")

        return AudioTrack.Builder()
            .setAudioFormat(format)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setAudioAttributes(attributesBuilder.build())
            .setBufferSizeInBytes(bufferSize)
            .build()
    }

    @SuppressLint("MissingPermission")
    private fun buildAudioRecord(encoding: Int, sampleRate: Int, bufferSizeBytes: Int): AudioRecord {
        if (!hasRecordPermission()) {
            Timber.e("buildAudioRecord: RECORD_AUDIO not granted")
            throw RuntimeException("RECORD_AUDIO not granted")
        }

        val format = AudioFormat.Builder()
            .setEncoding(encoding)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()

        val configBuilder = AudioPlaybackCaptureConfiguration.Builder(mediaProjection!!)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)

        val excluded = (if(excludeRestrictedSessions)
            sessionManager.sessionPolicyDatabase.getRestrictedUids().toList()
        else {
            sessionManager.pollOnce(false)
            emptyList()
        }).toMutableList()

        blockedApps.value?.map { it.uid }?.let {
            excluded += it
        }
        excluded += Process.myUid()

        excluded.forEach { configBuilder.excludeUid(it) }
        sessionManager.sessionDatabase.setExcludedUids(excluded.toTypedArray())
        sessionManager.pollOnce(false)

        Timber.d("buildAudioRecord: Excluded UIDs: ${excluded.joinToString("; ")}")

        return AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferSizeBytes)
            .setAudioPlaybackCaptureConfig(configBuilder.build())
            .build()
    }

    // Determine HAL sampling rate
    private fun determineSamplingRate(): Int {
        val sampleRateStr: String? = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
        val srate = sampleRateStr?.toIntOrNull()?.takeIf { it > 0 } ?: 48000
        Timber.i("Real HAL sampling rate is $srate")
        return srate
    }

    private fun prepareDarwinUpdate(config: DarwinConfig) {
        if (!darwinRequests.replaceRequest(config,
            takePending = { pendingDarwinUpdate.getAndSet(null) },
            dispose = { it.engine?.close() })) return
        if (!darwinRequests.isCurrent(config)) return
        applicationScope.launch(Dispatchers.IO) {
            val update = try {
                buildDarwinUpdate(config, processingSampleRate, processingBufferFrames)
            } catch (ex: Exception) {
                Timber.e(ex, "Invalid Darwin update; keeping the active filter")
                if (darwinRequests.restoreIfCurrent(config, activeDarwinConfig)) {
                    reportDarwinError(config)
                }
                return@launch
            }

            var replaced: DarwinUpdate? = null
            var published = false
            if (isServiceDisposing || config != readDarwinConfig()) {
                update.engine?.close()
                return@launch
            }
            darwinRequests.runIfCurrent(config) {
                if (!isServiceDisposing) {
                    replaced = pendingDarwinUpdate.getAndSet(update)
                    published = true
                }
            }
            if (!published) {
                update.engine?.close()
                return@launch
            }
            replaced?.engine?.close()
        }
    }

    private fun buildDarwinUpdate(config: DarwinConfig, sampleRate: Int, bufferFrames: Int): DarwinUpdate {
        val outputConfig = readOutputConfig()
        if (!config.enabled) return DarwinUpdate(config, null, 0f, 0.0, outputConfig)

        val impulse = DarwinFilterPackage.read(
            File(me.timschneeberger.rootlessjamesdsp.preference.FileLibraryPreference.createFullPathCompat(this, config.path)),
            config.filter
        )
        val prepared = DarwinOversampling.prepareImpulse(impulse.samples, config.legacyDirect)
        val harmonicAmount = DarwinOversampling.harmonicAmount(config.harmonic)
        // Package DC normalization, final-FIR headroom, nonlinear headroom, and
        // user output gain intentionally remain independent.
        val gain = if (config.autoHeadroom) {
            DarwinOversampling.headroomScale(prepared.samples) *
                DarwinOversampling.harmonicHeadroomScale(harmonicAmount)
        } else 1f
        val replacement = JamesDspLocalEngine(this, reportSampleRate = false)
        try {
            check(replacement.setDirectSamplingRate(sampleRate.toFloat()))
            check(replacement.reserveProcessingFrames(bufferFrames))
            check(replacement.setOutputControl(
                outputConfig.threshold,
                outputConfig.release,
                outputConfig.postGain,
            ))
            check(replacement.setOutputLimiterEnabled(true))
            check(replacement.setVacuumTube(config.harmonic > 0f, 0f))
            check(replacement.setVacuumTubeHarmonicGain(harmonicAmount))
            check(replacement.setConvolverCoefficients(
                DarwinOversampling.applyGain(prepared.samples, gain),
                DarwinOversampling.preparedCrc(impulse.crc, config.legacyDirect)
            ))
        } catch (ex: Exception) {
            replacement.close()
            throw ex
        }
        return DarwinUpdate(
            config,
            replacement,
            if (gain < 1f) -20f * log10(gain) else 0f,
            prepared.dcGroupDelaySamples,
            outputConfig,
        )
    }

    private fun commitDarwinUpdate(update: DarwinUpdate) {
        var previous: JamesDspLocalEngine? = null
        val committed = darwinRequests.runIfCurrent(update.config) {
            previous = darwinEngine
            if (update.engine != null) {
                if (!engine.disableConvolver())
                    Timber.w("Unable to disable the main convolver before Darwin handoff")
                if (update.config.harmonic > 0f && !engine.setVacuumTube(false, 0f))
                    Timber.w("Unable to disable the main tube stage before Darwin handoff")
            }
            darwinEngine = update.engine
            activeDarwinConfig = update.config
            activeDarwinHeadroomDb = update.headroomDb
            activeDarwinFirLatencySamples = update.firLatencySamples
            engine.externalDarwinProcessing = update.engine != null
            engine.externalDarwinHarmonics = update.engine != null && update.config.harmonic > 0f
        }
        if (!committed) {
            val staleEngine = update.engine
            if (staleEngine != null)
                retireDarwinEngine(staleEngine)
            return
        }
        applyOutputStages(update.outputConfig)
        requestDarwinPreferenceSync()
        if (previous != null)
            retireDarwinEngine(previous!!)
    }

    /** Capture-only path: all admissions try once; incoming engine is already configured. */
    private fun tryCommitDarwinUpdate(update: DarwinUpdate): DarwinCommitResult {
        var previous: JamesDspLocalEngine? = null
        val result = darwinRequests.tryCommit(update.config) {
            when (engine.tryDarwinHandoff(update.engine != null,
                update.engine != null && update.config.harmonic > 0f,
                update.outputConfig.threshold, update.outputConfig.release, update.outputConfig.postGain)) {
                0 -> DarwinCommitResult.BUSY
                1 -> {
                    previous = darwinEngine
                    darwinEngine = update.engine
                    activeDarwinConfig = update.config
                    activeDarwinHeadroomDb = update.headroomDb
                    activeDarwinFirLatencySamples = update.firLatencySamples
                    DarwinCommitResult.APPLIED
                }
                else -> DarwinCommitResult.FAILED
            }
        }
        if (result == DarwinCommitResult.APPLIED) {
            requestDarwinPreferenceSync()
            previous?.let(::retireDarwinEngine)
        }
        return result
    }

    /**
     * Filter retirement and the preference resync run on one persistent worker.
     * The audio callback only performs bounded atomic stores into storage allocated
     * at service creation; ordinary filter switches therefore create no jobs,
     * arrays, queue nodes, or engine-destruction work on the real-time thread.
     */
    private fun startDarwinMaintenance() {
        check(darwinMaintenanceThread == null)
        darwinMaintenanceStopping = false
        darwinMaintenanceThread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            while (true) {
                try {
                    darwinMaintenanceSignal.acquire()
                } catch (_: InterruptedException) {
                    if (!darwinMaintenanceStopping)
                        continue
                }

                drainRetiredDarwinEngines()
                if (!darwinMaintenanceStopping &&
                    darwinPreferenceSyncPending.getAndSet(false)
                ) {
                    engine.syncWithPreferences(darwinSyncNamespaces)
                }
                if (darwinMaintenanceStopping) {
                    drainRetiredDarwinEngines()
                    return@Thread
                }
            }
        }, "Darwin maintenance").also(Thread::start)
    }

    private fun requestDarwinPreferenceSync() {
        darwinPreferenceSyncPending.set(true)
        darwinMaintenanceSignal.release()
    }

    private fun retireDarwinEngine(retired: JamesDspLocalEngine) {
        for (index in 0 until retiredDarwinEngines.length()) {
            if (retiredDarwinEngines.compareAndSet(index, null, retired)) {
                darwinMaintenanceSignal.release()
                return
            }
        }

        // The audio loop will not accept another update until this fixed
        // overflow slot is clear. Engine destruction therefore stays off the
        // real-time thread even during an artificial rapid-switch storm.
        check(deferredDarwinRetirement.compareAndSet(null, retired))
        darwinMaintenanceSignal.release()
    }

    private fun drainRetiredDarwinEngines() {
        for (index in 0 until retiredDarwinEngines.length())
            retiredDarwinEngines.getAndSet(index, null)?.close()
        deferredDarwinRetirement.getAndSet(null)?.close()
    }

    private fun stopDarwinMaintenance() {
        val worker = darwinMaintenanceThread ?: return
        darwinMaintenanceStopping = true
        darwinMaintenanceSignal.release()
        var interrupted = false
        while (worker.isAlive) {
            try {
                worker.join()
            } catch (_: InterruptedException) {
                interrupted = true
            }
        }
        darwinMaintenanceThread = null
        drainRetiredDarwinEngines()
        if (interrupted)
            Thread.currentThread().interrupt()
    }

    private fun reportDarwinError(config: DarwinConfig) {
        val file = File(me.timschneeberger.rootlessjamesdsp.preference.FileLibraryPreference.createFullPathCompat(this, config.path))
        processorMessageHandler.onConvolverParseError(
            if (file.isFile) ProcessorMessage.ConvolverErrorCode.DarwinCorrupted
            else ProcessorMessage.ConvolverErrorCode.DarwinMissing
        )
    }

    private fun updateProcessingLoad(previous: Float, elapsedNanos: Long, bufferDurationNanos: Double): Float {
        val current = (elapsedNanos / bufferDurationNanos * 100.0).toFloat()
        return if (previous == 0f) current else previous * 0.9f + current * 0.1f
    }

    private fun reportProcessingStatus(track: AudioTrack, processingLoad: Float, sampleRate: Int) {
        val limiterReduction = if (processingBypassed) 0f else
            darwinEngine?.getLimiterGainReduction() ?: engine.getLimiterGainReduction()
        sendLocalBroadcast(Intent(Constants.ACTION_PROCESSING_STATUS).apply {
            putExtra(Constants.EXTRA_SAMPLE_RATE, sampleRate)
            putExtra(Constants.EXTRA_PROCESSING_LOAD, processingLoad)
            putExtra(Constants.EXTRA_UNDERRUN_COUNT, track.underrunCount)
            putExtra(Constants.EXTRA_LIMITER_REDUCTION, limiterReduction)
            putExtra(Constants.EXTRA_DARWIN_HEADROOM, activeDarwinHeadroomDb)
            putExtra(
                Constants.EXTRA_DARWIN_FIR_LATENCY_MS,
                (activeDarwinFirLatencySamples * 1000.0 / sampleRate).toFloat(),
            )
            putExtra(Constants.EXTRA_PROCESSING_BYPASSED, processingBypassed)
        })
    }

    private fun readDarwinConfig(): DarwinConfig {
        val prefs = PreferenceCache.getPreferences(this, Constants.PREF_DARWIN)
        return DarwinConfig(
            prefs.getBoolean(getString(R.string.key_darwin_enable), false),
            prefs.getString(getString(R.string.key_darwin_file), "").orEmpty(),
            prefs.getString(getString(R.string.key_darwin_filter), "").orEmpty(),
            sanitizeFiniteFloat(
                prefs.getFloat(getString(R.string.key_darwin_harmonic), 0f),
                0f,
                0f..100f,
            ),
            prefs.getBoolean(getString(R.string.key_darwin_auto_headroom), true),
            prefs.getBoolean(getString(R.string.key_darwin_legacy_direct), false),
        )
    }

    private fun readOutputConfig(): OutputConfig {
        val prefs = PreferenceCache.getPreferences(this, Constants.PREF_OUTPUT)
        return OutputConfig(
            sanitizeFiniteFloat(
                prefs.getFloat(getString(R.string.key_limiter_threshold), -0.1f),
                -0.1f,
                -60f..-0.1f,
            ),
            sanitizeFiniteFloat(
                prefs.getFloat(getString(R.string.key_limiter_release), 60f),
                60f,
                1.5f..500f,
            ),
            sanitizeFiniteFloat(
                prefs.getFloat(getString(R.string.key_output_postgain), 0f),
                0f,
                -15f..15f,
            ),
        )
    }

    private fun applyOutputStages(config: OutputConfig) {
        val finalDarwinEngine = darwinEngine
        val mainConfigured = engine.setOutputControl(
            config.threshold,
            config.release,
            if (finalDarwinEngine == null) config.postGain else 0f,
        ) and engine.setOutputLimiterEnabled(finalDarwinEngine == null)
        val darwinConfigured = finalDarwinEngine?.let {
            it.setOutputControl(config.threshold, config.release, config.postGain) and
                it.setOutputLimiterEnabled(true)
        } ?: true
        if (!mainConfigured || !darwinConfigured)
            Timber.w("Unable to configure the final output stage")
    }

    private data class DarwinConfig(
        val enabled: Boolean,
        val path: String,
        val filter: String,
        val harmonic: Float,
        val autoHeadroom: Boolean,
        val legacyDirect: Boolean,
    )

    private data class DarwinUpdate(
        val config: DarwinConfig,
        val engine: JamesDspLocalEngine?,
        val headroomDb: Float,
        val firLatencySamples: Double,
        val outputConfig: OutputConfig,
    )

    private data class OutputConfig(
        val threshold: Float,
        val release: Float,
        val postGain: Float,
    )

    // Determine HAL buffer size
    private fun determineBufferSize(): Int {
        val framesPerBuffer: String? = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)
        return framesPerBuffer?.toIntOrNull()?.takeIf { it > 0 } ?: 256
    }

    companion object {
        const val SESSION_LOSS_MAX_RETRIES = 1
        private const val RECORDING_THREAD_SHUTDOWN_TIMEOUT_MS = 5_000L
        const val STATUS_UPDATE_INTERVAL_MS = 1000L
        const val MIN_BUFFER_SAMPLES = 128
        const val MAX_BUFFER_SAMPLES = 16384
        const val MIN_SAMPLE_RATE = 44100
        const val MAX_SAMPLE_RATE = 96000
        private const val DARWIN_RETIREMENT_CAPACITY = 256

        const val ACTION_START = BuildConfig.APPLICATION_ID + ".rootless.service.START"
        const val ACTION_STOP = BuildConfig.APPLICATION_ID + ".rootless.service.STOP"
        const val EXTRA_MEDIA_PROJECTION_DATA = "mediaProjectionData"
        const val EXTRA_APP_UID = "uid"
        const val EXTRA_APP_COMPAT_INTERNAL_CALL = "appCompatInternalCall"

        fun start(context: Context, data: Intent?) {
            try {
                context.startForegroundService(ServiceNotificationHelper.createStartIntent(context, data))
            }
            catch(ex: Exception) {
                CrashlyticsImpl.recordException(ex)
            }
        }

        fun stop(context: Context) {
            try {
                context.startForegroundService(ServiceNotificationHelper.createStopIntent(context))
            }
            catch(ex: Exception) {
                CrashlyticsImpl.recordException(ex)
            }
        }
    }
}
