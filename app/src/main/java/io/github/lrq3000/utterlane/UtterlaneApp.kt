package io.github.lrq3000.utterlane

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.util.Log
import io.github.lrq3000.utterlane.asr.DictionaryManager
import io.github.lrq3000.utterlane.asr.ModelManager
import io.github.lrq3000.utterlane.asr.RecognizerManager
import io.github.lrq3000.utterlane.notification.ServiceAlertNotification
import io.github.lrq3000.utterlane.settings.SettingsRepository
import io.github.lrq3000.utterlane.transcribe.TranscribeManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import io.github.lrq3000.utterlane.history.RecordingHistory
import io.github.lrq3000.utterlane.history.HistoryCleanupService
import java.io.File
import io.github.lrq3000.utterlane.asr.CacheArtifacts
import io.github.lrq3000.utterlane.asr.MicrophoneSessionFactory
import io.github.lrq3000.utterlane.asr.DeviceWakeObserver
import io.github.lrq3000.utterlane.asr.ModelIdleTimeout
import kotlinx.coroutines.flow.distinctUntilChanged

class UtterlaneApp : Application() {
    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(io.github.lrq3000.utterlane.settings.AppLanguage.wrap(base))
    }
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        io.github.lrq3000.utterlane.settings.AppLanguage.refresh(this)
    }

    var microphoneSessions = MicrophoneSessionFactory()
        internal set
    val audioPlayback by lazy { io.github.lrq3000.utterlane.transcribe.AudioPlaybackController(this) }
    val homeController by lazy { io.github.lrq3000.utterlane.home.HomeController(this) }
    internal val transcriptionQueue by lazy { io.github.lrq3000.utterlane.transcribe.TranscriptionQueue(this) }
    internal val workQuit by lazy { io.github.lrq3000.utterlane.service.WorkQuit(this) }

    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var modelWakeObserver: DeviceWakeObserver? = null

    lateinit var settingsRepository: SettingsRepository
        private set

    lateinit var audioInputs: io.github.lrq3000.utterlane.audio.AudioInputController
        private set
    val microphoneDiagnostics = io.github.lrq3000.utterlane.audio.MicrophoneDiagnostics()

    lateinit var modelManager: ModelManager
        private set

    /**
     * Speaker labeling installs one variant of the Nemotron ladder. The automatic
     * variant is derived from total RAM exactly once per process, and an explicit
     * user choice (persisted by [io.github.lrq3000.utterlane.settings.SettingsRepository])
     * always overrides it.
     */
    val diarizationModels by lazy {
        ModelManager(this, slot = io.github.lrq3000.utterlane.asr.ModelSlot(
            io.github.lrq3000.utterlane.asr.DiarizationModel.quants,
            io.github.lrq3000.utterlane.asr.SpeakerModelRamp.modelForDevice(
                io.github.lrq3000.utterlane.util.DeviceMemory.totalBytes(this)
            ),
            io.github.lrq3000.utterlane.asr.ModelSlotPreference.SPEAKER
        ))
    }

    /** Hub metadata access. The rest of the app never calls the API directly. */
    val hub: io.github.lrq3000.utterlane.hub.HubCatalog by lazy {
        io.github.lrq3000.utterlane.hub.HuggingFaceHub()
    }

    lateinit var recognizerManager: RecognizerManager
        private set

    lateinit var recognitionDiagnostics: io.github.lrq3000.utterlane.diagnostics.LocalRecognitionDiagnostics
        private set

    lateinit var dictionaryManager: DictionaryManager
        private set

    lateinit var transcribeManager: TranscribeManager
        private set

    lateinit var recordingHistory: RecordingHistory
        private set
    lateinit var transcriptHistory: io.github.lrq3000.utterlane.history.TranscriptHistory
        private set
    lateinit var historyCleanup: io.github.lrq3000.utterlane.history.HistoryCleanupCoordinator
        private set
    lateinit var archival: io.github.lrq3000.utterlane.archive.ArchivalCoordinator
        private set

    val serviceAlertNotification: ServiceAlertNotification by lazy {
        ServiceAlertNotification(this)
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        // The private recognition worker owns only model inference. Initializing
        // DataStore, auto-load or monitor services there would duplicate the app
        // lifecycle and could recursively start a second model.
        val processName = if (Build.VERSION.SDK_INT >= 28) getProcessName() else
            getSystemService(android.app.ActivityManager::class.java).runningAppProcesses?.firstOrNull { it.pid == android.os.Process.myPid() }?.processName
        if (processName != null && processName != packageName) return
        settingsRepository = SettingsRepository(this)
        audioInputs = io.github.lrq3000.utterlane.audio.AudioInputController(
            io.github.lrq3000.utterlane.audio.AndroidAudioInputDevices(this), settingsRepository, applicationScope
        ) { Log.e(TAG, "Could not refresh microphone selection", it) }
        dictionaryManager = DictionaryManager(this)
        modelManager = ModelManager(this)
        recognitionDiagnostics = io.github.lrq3000.utterlane.diagnostics.AndroidRecognitionDiagnostics.create(this)
        recognizerManager = RecognizerManager(this, modelManager)
        recognizerManager.setActivityListener(recognitionDiagnostics::activity)
        // Application lifetime, not Settings lifetime: file transcription and
        // background microphone entry points share the same idle policy.
        applicationScope.launch(Dispatchers.IO) {
            settingsRepository.modelIdleTimeout.distinctUntilChanged().collect {
                recognizerManager.setIdleTimeout(it)
            }
        }
        modelWakeObserver = DeviceWakeObserver(this) { recognizerManager.recheckIdleTimeout() }
        transcribeManager = TranscribeManager(this)
        val archiveJobs = io.github.lrq3000.utterlane.archive.ArchivalJobStore(File(noBackupFilesDir, "managed-artifacts"))
        recordingHistory = RecordingHistory(File(filesDir, "microphone-history"), archiveJobs,
            io.github.lrq3000.utterlane.archive.AndroidAudioAssetIO(this))
        transcriptHistory = io.github.lrq3000.utterlane.history.TranscriptHistory(File(noBackupFilesDir, "transcript-history"), archiveJobs)
        recordingHistory.awaitingQueueReview = transcriptionQueue::protectsAudio
        recordingHistory.queueNeedsOriginal = transcriptionQueue.journal::protectsOriginal
        transcriptHistory.awaitingQueueReview = transcriptionQueue.journal::protectsText
        archival = io.github.lrq3000.utterlane.archive.ArchivalCoordinator(this, archiveJobs)
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: android.app.Activity) = archival.visible(activity, true)
            override fun onActivityPaused(activity: android.app.Activity) = archival.visible(activity, false)
            override fun onActivityDestroyed(activity: android.app.Activity) = archival.visible(activity, false)
            override fun onActivityCreated(activity: android.app.Activity, state: android.os.Bundle?) {}
            override fun onActivityStarted(activity: android.app.Activity) {}
            override fun onActivityStopped(activity: android.app.Activity) {}
            override fun onActivitySaveInstanceState(activity: android.app.Activity, state: android.os.Bundle) {}
        })
        historyCleanup = io.github.lrq3000.utterlane.history.HistoryCleanupCoordinator(this)
        createNotificationChannel()
        // Repair descriptors and any missed terminal notification even when a service rather than Home first recreates the main process. Recovery does not start a queue producer.
        applicationScope.launch(Dispatchers.IO) {
            try { transcriptionQueue.initialized() } catch (e: Exception) { Log.e(TAG, "Queue recovery failed", e) }
        }

        // Policy changes update schedules without scanning histories. Background
        // process startup must not release Immediate-unpin user-launch holds.
        applicationScope.launch(Dispatchers.IO) {
            kotlinx.coroutines.flow.combine(settingsRepository.audioHistoryRetention, settingsRepository.transcriptHistoryRetention) { audio, text -> audio to text }
                .distinctUntilChanged().collect { (audio, text) -> HistoryCleanupService.schedule(this@UtterlaneApp, audio, text) }
        }
        applicationScope.launch(Dispatchers.IO) {
            try {
                recordingHistory.initialize()
                transcriptHistory.initialize()
                if (recordingHistory.recoveryCount() > 0) io.github.lrq3000.utterlane.history.RecordingRecovery.show(this@UtterlaneApp)
            } catch (e: Exception) { Log.e(TAG, "History initialization failed", e) }
        }

        // Auto-load model on startup if setting is enabled
        applicationScope.launch(Dispatchers.IO) {
            modelManager.initializeSelection()
            val autoLoad = settingsRepository.autoLoadModel.first()
            val idleTimeout = settingsRepository.modelIdleTimeout.first()
            if (autoLoad && idleTimeout != ModelIdleTimeout.IMMEDIATE && modelManager.isModelReady()) {
                Log.i(TAG, "Auto-loading speech model")
                recognizerManager.initialize()
            }
        }

        // Auto-start audio monitor if enabled
        try {
            transcribeManager.startEnabledTriggers()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start enabled triggers", e)
        }
    }

    fun cleanupCacheArtifacts() {
        io.github.lrq3000.utterlane.asr.TranscriptStore.prune(File(cacheDir, "transcripts"), 7 * 86400000L)
        // An ordinary keyboard take may have been interrupted before opting into the queue. Do not expire any registered result here.
        transcriptionQueue.pruneUnclaimedText(7 * 86400000L)
        CacheArtifacts.prune(File(cacheDir, "transcripts/exports"), 86400000L)
        CacheArtifacts.prune(File(cacheDir, "history-exports"), 86400000L)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager = getSystemService(NotificationManager::class.java)

            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                "Utterlane Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows when voice transcription service is active"
                setShowBadge(false)
            }
            notificationManager.createNotificationChannel(channel)

            val alertChannel = NotificationChannel(
                SERVICE_ALERT_CHANNEL_ID,
                getString(R.string.service_alert_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.service_alert_channel_description)
            }
            notificationManager.createNotificationChannel(alertChannel)
        }
    }

    companion object {
        private const val TAG = "UtterlaneApp"
        const val NOTIFICATION_CHANNEL_ID = "utterlane_service"
        const val SERVICE_ALERT_CHANNEL_ID = "service_alert"
        const val NOTIFICATION_ID = 1001
        const val SERVICE_ALERT_NOTIFICATION_ID = 1002

        lateinit var instance: UtterlaneApp
            private set
    }
}
