package com.hmy0901.yuacallrecorder.audio

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.hmy0901.yuacallrecorder.BuildConfig
import com.hmy0901.yuacallrecorder.MainActivity
import com.hmy0901.yuacallrecorder.R
import com.hmy0901.yuacallrecorder.model.CaptureMode
import com.hmy0901.yuacallrecorder.model.DiagnosticEvent
import com.hmy0901.yuacallrecorder.model.LiveCaptureState
import com.hmy0901.yuacallrecorder.model.RecordingFileStatus
import com.hmy0901.yuacallrecorder.model.RecordingSessionManifest
import com.hmy0901.yuacallrecorder.model.TerminationReason
import com.hmy0901.yuacallrecorder.model.TrackId
import com.hmy0901.yuacallrecorder.model.TrackManifest
import com.hmy0901.yuacallrecorder.model.TrackMetrics
import com.hmy0901.yuacallrecorder.model.TrackSignalStatus
import com.hmy0901.yuacallrecorder.model.VerificationLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Process-local session controller exposing live capture state, start/stop intent helpers,
 * and a completion callback for [DiagnosticCaptureService].
 */
object RecordingSessionController {
    private val _liveState = MutableStateFlow(LiveCaptureState())
    val liveState: StateFlow<LiveCaptureState> = _liveState.asStateFlow()

    /**
     * Optional hook invoked on a background I/O thread upon completion of each recording session
     * (after `manifest.json` has been written and the session directory has been atomically moved
     * into `noBackupFilesDir/recordings/<uuid>/`).
     */
    @Volatile
    var onSessionFinished: ((RecordingSessionManifest) -> Unit)? = null

    @Volatile
    internal var activeFlagUpdater: ((Boolean?, Boolean?) -> Unit)? = null

    fun isRecording(): Boolean = _liveState.value.isRecording

    fun createStartIntent(
        context: Context,
        captureMode: CaptureMode,
        projectionResultCode: Int? = null,
        projectionResultData: Intent? = null,
        headsetIsolatedDeclared: Boolean = false,
        remotePeerConfirmedHeardLocal: Boolean = false,
        ruleId: String? = null,
        useVoiceCommunicationExperimental: Boolean = false
    ): Intent {
        return Intent(context, DiagnosticCaptureService::class.java).apply {
            action = DiagnosticCaptureService.ACTION_START_CAPTURE
            putExtra(DiagnosticCaptureService.EXTRA_CAPTURE_MODE, captureMode.name)
            if (projectionResultCode != null) {
                putExtra(DiagnosticCaptureService.EXTRA_PROJECTION_RESULT_CODE, projectionResultCode)
            }
            if (projectionResultData != null) {
                putExtra(DiagnosticCaptureService.EXTRA_PROJECTION_DATA, projectionResultData)
            }
            putExtra(DiagnosticCaptureService.EXTRA_HEADSET_ISOLATED, headsetIsolatedDeclared)
            putExtra(DiagnosticCaptureService.EXTRA_REMOTE_CONFIRMED_HEARD_LOCAL, remotePeerConfirmedHeardLocal)
            if (ruleId != null) {
                putExtra(DiagnosticCaptureService.EXTRA_RULE_ID, ruleId)
            }
            putExtra(
                DiagnosticCaptureService.EXTRA_EXPERIMENTAL_VOICE_COMM_SOURCE,
                useVoiceCommunicationExperimental
            )
        }
    }

    fun createStopIntent(
        context: Context,
        reason: TerminationReason = TerminationReason.USER_STOPPED
    ): Intent {
        return Intent(context, DiagnosticCaptureService::class.java).apply {
            action = DiagnosticCaptureService.ACTION_STOP_CAPTURE
            putExtra(DiagnosticCaptureService.EXTRA_TERMINATION_REASON, reason.name)
        }
    }

    fun startCapture(
        context: Context,
        captureMode: CaptureMode,
        projectionResultCode: Int? = null,
        projectionResultData: Intent? = null,
        headsetIsolatedDeclared: Boolean = false,
        remotePeerConfirmedHeardLocal: Boolean = false,
        ruleId: String? = null,
        useVoiceCommunicationExperimental: Boolean = false
    ) {
        val intent = createStartIntent(
            context = context,
            captureMode = captureMode,
            projectionResultCode = projectionResultCode,
            projectionResultData = projectionResultData,
            headsetIsolatedDeclared = headsetIsolatedDeclared,
            remotePeerConfirmedHeardLocal = remotePeerConfirmedHeardLocal,
            ruleId = ruleId,
            useVoiceCommunicationExperimental = useVoiceCommunicationExperimental
        )
        ContextCompat.startForegroundService(context, intent)
    }

    fun stopCapture(
        context: Context,
        reason: TerminationReason = TerminationReason.USER_STOPPED
    ) {
        if (!isRecording()) return
        val intent = createStopIntent(context, reason)
        runCatching { context.startService(intent) }
    }

    /**
     * Updates user-declared verification checklist flags during an active diagnostic session
     * so provisional verification level and final manifest stay in sync.
     */
    fun updateLiveVerificationFlags(
        headsetIsolatedDeclared: Boolean? = null,
        remotePeerConfirmedHeardLocal: Boolean? = null
    ) {
        activeFlagUpdater?.invoke(headsetIsolatedDeclared, remotePeerConfirmedHeardLocal)
    }

    internal fun updateState(transform: (LiveCaptureState) -> LiveCaptureState) {
        _liveState.update(transform)
    }

    internal fun notifySessionFinished(manifest: RecordingSessionManifest) {
        runCatching { onSessionFinished?.invoke(manifest) }
    }
}

/**
 * Android 14–16 compliant foreground diagnostic capture service (`mediaProjection|microphone`).
 *
 * Strictly enforces:
 * 1. User consent (`resultCode`/`resultData`) -> `ServiceCompat.startForeground()` with exact
 *    `CaptureMode` FGS type subset, `FOREGROUND_SERVICE_IMMEDIATE`, immediate-stop action,
 *    `setDeleteIntent()` reposting while recording, no `CallStyle` spoofing, and zero PII.
 * 2. `getMediaProjection()` ONLY after `startForeground()` succeeds.
 * 3. Immediate `MediaProjection.registerCallback()` with safe teardown on `onStop()`.
 * 4. Independent dual `AudioRecord` tracks:
 *    - Mic defaults to `MediaRecorder.AudioSource.MIC` (NEVER defaults to `VOICE_COMMUNICATION`).
 *    - Playback uses `AudioPlaybackCaptureConfiguration` matching `MEDIA`/`GAME`/`UNKNOWN` only
 *      (NEVER explicitly adds `USAGE_VOICE_COMMUNICATION`).
 * 5. Timestamp alignment preferring `AudioRecord.getTimestamp(TIMEBASE_MONOTONIC)` with fallback
 *    to `SystemClock.elapsedRealtimeNanos()`.
 * 6. Never calls `requestAudioFocus()`. Never logs PII.
 * 7. Writes into `noBackupFilesDir/recordings/.inprogress-<uuid>/` and atomically moves to
 *    `noBackupFilesDir/recordings/<uuid>/` with `manifest.json` on finalize.
 */
class DiagnosticCaptureService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val isRunning = AtomicBoolean(false)
    private val isShuttingDown = AtomicBoolean(false)

    @Volatile
    private var activeSession: ActiveSession? = null

    private class TrackRuntime(
        val trackId: TrackId,
        val sourceLabel: String,
        val audioRecord: AudioRecord,
        val sampleRateHz: Int,
        val channels: Int,
        val analyzer: PcmSignalAnalyzer,
        val writer: WavTrackWriter
    ) {
        val startMonoNanos = AtomicLong(UNSET_MONO_NANOS)
        @Volatile
        var captureJob: Job? = null
        @Volatile
        var writeFailedReason: TerminationReason? = null
        @Volatile
        var writeErrorCode: String? = null
        @Volatile
        var readErrorCode: String? = null
    }

    private class ActiveSession(
        val sessionId: String,
        val displayTitle: String,
        val captureMode: CaptureMode,
        val startedAtUtc: String,
        val startedAtElapsedMs: Long,
        val inProgressDir: File,
        val finalDir: File,
        val ruleId: String?,
        @Volatile var headsetIsolatedDeclared: Boolean,
        @Volatile var remotePeerConfirmedHeardLocal: Boolean,
        val diagnosticsMonitor: AudioDiagnosticsMonitor
    ) {
        val stopRequested = AtomicBoolean(false)
        val terminationReason = AtomicReference<TerminationReason?>(null)
        val events: MutableList<DiagnosticEvent> = Collections.synchronizedList(mutableListOf())

        @Volatile var mediaProjection: MediaProjection? = null
        @Volatile var projectionCallback: MediaProjection.Callback? = null
        @Volatile var micTrack: TrackRuntime? = null
        @Volatile var playbackTrack: TrackRuntime? = null
        @Volatile var micApiRejected: Boolean = false
        @Volatile var playbackApiRejected: Boolean = false
        @Volatile var micUnavailable: Boolean = false
        @Volatile var playbackUnavailable: Boolean = false
        @Volatile var micErrorCode: String? = null
        @Volatile var playbackErrorCode: String? = null
        @Volatile var apiInitOrStartException: Boolean = false
        @Volatile var failureCode: String? = null
        @Volatile var tickerJob: Job? = null
        @Volatile var micSilencedEventLogged: Boolean = false
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        when (action) {
            ACTION_START_CAPTURE -> handleStartIntent(intent)
            ACTION_STOP_CAPTURE -> {
                val reasonName = intent.getStringExtra(EXTRA_TERMINATION_REASON)
                val reason = reasonName?.let { runCatching { TerminationReason.valueOf(it) }.getOrNull() }
                    ?: TerminationReason.USER_STOPPED
                requestShutdown(reason)
            }
            ACTION_NOTIFICATION_DISMISSED -> handleNotificationDismissed()
            else -> {
                if (!isRunning.get()) {
                    stopSelf(startId)
                }
            }
        }
        return START_NOT_STICKY
    }

    /**
     * Defensive timeout handler (API 34).
     */
    override fun onTimeout(startId: Int) {
        handleServiceTimeout(startId, fgsType = -1)
    }

    /**
     * Defensive timeout handler (API 35+).
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        handleServiceTimeout(startId, fgsType)
    }

    private fun handleServiceTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "event=SERVICE_ON_TIMEOUT startId=$startId fgsType=$fgsType")
        activeSession?.let { session ->
            appendEvent(session, "SERVICE_ON_TIMEOUT", "fgsType=$fgsType")
        }
        requestShutdown(TerminationReason.SERVICE_TIMEOUT)
    }

    override fun onDestroy() {
        RecordingSessionController.activeFlagUpdater = null
        val session = activeSession
        if (session != null && isRunning.get()) {
            // Best-effort synchronous release if destroyed unexpectedly
            session.stopRequested.set(true)
            session.terminationReason.compareAndSet(null, TerminationReason.UNKNOWN)
            stopAndReleaseHardware(session)
            session.diagnosticsMonitor.stop()
            isRunning.set(false)
            RecordingSessionController.updateState {
                it.copy(isRecording = false, projectionActive = false)
            }
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun handleNotificationDismissed() {
        val session = activeSession ?: return
        if (!isRunning.get() || isShuttingDown.get()) return
        appendEvent(session, "NOTIFICATION_DISMISSED_REPOSTED", "reposting_ongoing_fgs_notification")
        Log.i(TAG, "event=NOTIFICATION_DISMISSED_REPOSTED sessionId=${session.sessionId}")
        val nm = getSystemService(NotificationManager::class.java) ?: return
        nm.notify(NOTIFICATION_ID, buildRecordingNotification(session.captureMode))
    }

    private fun handleStartIntent(intent: Intent) {
        if (!isRunning.compareAndSet(false, true)) {
            Log.w(TAG, "event=START_IGNORED_ALREADY_RUNNING")
            return
        }
        isShuttingDown.set(false)

        val captureMode = intent.getStringExtra(EXTRA_CAPTURE_MODE)
            ?.let { runCatching { CaptureMode.valueOf(it) }.getOrNull() }
            ?: CaptureMode.DUAL_DIAGNOSTIC

        val headsetIsolated = intent.getBooleanExtra(EXTRA_HEADSET_ISOLATED, false)
        val remoteConfirmed = intent.getBooleanExtra(EXTRA_REMOTE_CONFIRMED_HEARD_LOCAL, false)
        val ruleId = intent.getStringExtra(EXTRA_RULE_ID)
        val useExperimentalVoiceComm = intent.getBooleanExtra(EXTRA_EXPERIMENTAL_VOICE_COMM_SOURCE, false)

        val projectionResultCode = intent.getIntExtra(EXTRA_PROJECTION_RESULT_CODE, Activity.RESULT_CANCELED)
        val projectionResultData = IntentCompat.getParcelableExtra(intent, EXTRA_PROJECTION_DATA, Intent::class.java)

        // Step 1: Must enter foreground immediately before MediaProjection or AudioRecord.
        val fgsType = foregroundServiceTypeFor(captureMode)
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildRecordingNotification(captureMode),
                fgsType
            )
        } catch (t: Throwable) {
            Log.e(TAG, "event=START_FOREGROUND_FAILED mode=${captureMode.name} err=${t.javaClass.simpleName}")
            isRunning.set(false)
            RecordingSessionController.updateState {
                it.copy(
                    isRecording = false,
                    projectionActive = false,
                    provisionalLevel = VerificationLevel.LEVEL_5_API_REJECTED,
                    lastError = "START_FOREGROUND_FAILED:${t.javaClass.simpleName}"
                )
            }
            stopSelf()
            return
        }

        // Verify RECORD_AUDIO permission (required for Mic and AudioPlaybackCapture alike).
        val hasRecordAudio = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasRecordAudio) {
            Log.w(TAG, "event=PERMISSION_REVOKED permission=RECORD_AUDIO")
            RecordingSessionController.updateState {
                it.copy(
                    isRecording = false,
                    projectionActive = false,
                    provisionalLevel = VerificationLevel.LEVEL_5_API_REJECTED,
                    lastError = "PERMISSION_REVOKED:RECORD_AUDIO"
                )
            }
            isRunning.set(false)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        val sessionId = UUID.randomUUID().toString()
        val nowInstant = Instant.now()
        val startedAtUtc = nowInstant.toString()
        val displayTitle = "${captureMode.labelZhTw} ${DISPLAY_TIME_FORMATTER.format(nowInstant)}"
        val startedElapsedMs = SystemClock.elapsedRealtime()

        val recordingsRoot = File(noBackupFilesDir, RECORDINGS_DIR_NAME)
        val inProgressDir = File(recordingsRoot, "$IN_PROGRESS_PREFIX$sessionId")
        val finalDir = File(recordingsRoot, sessionId)
        inProgressDir.mkdirs()

        lateinit var sessionRef: ActiveSession
        val diagnosticsMonitor = AudioDiagnosticsMonitor(
            context = this,
            onDiagnosticEvent = { eventType, detail ->
                appendEvent(sessionRef, eventType, detail)
            },
            onOwnClientSilencedObserved = { isSilenced ->
                sessionRef.micTrack?.analyzer?.recordClientSilenced(isSilenced)
                if (isSilenced && !sessionRef.micSilencedEventLogged) {
                    sessionRef.micSilencedEventLogged = true
                    appendEvent(sessionRef, "MIC_CLIENT_SILENCED_TRUE", "observed_via_recording_callback")
                }
            }
        )

        sessionRef = ActiveSession(
            sessionId = sessionId,
            displayTitle = displayTitle,
            captureMode = captureMode,
            startedAtUtc = startedAtUtc,
            startedAtElapsedMs = startedElapsedMs,
            inProgressDir = inProgressDir,
            finalDir = finalDir,
            ruleId = ruleId,
            headsetIsolatedDeclared = headsetIsolated,
            remotePeerConfirmedHeardLocal = remoteConfirmed,
            diagnosticsMonitor = diagnosticsMonitor
        )
        activeSession = sessionRef

        RecordingSessionController.activeFlagUpdater = { headset, remoteHeard ->
            if (headset != null) sessionRef.headsetIsolatedDeclared = headset
            if (remoteHeard != null) sessionRef.remotePeerConfirmedHeardLocal = remoteHeard
            publishLiveSnapshot(sessionRef)
        }

        appendEvent(sessionRef, "SESSION_STARTED", "mode=${captureMode.name},fgsType=$fgsType")
        Log.i(TAG, "event=SESSION_STARTED sessionId=$sessionId mode=${captureMode.name}")

        diagnosticsMonitor.start()

        // Step 2: Acquire MediaProjection AFTER startForeground(), and IMMEDIATELY registerCallback().
        val needsProjection = captureMode == CaptureMode.PLAYBACK_ONLY || captureMode == CaptureMode.DUAL_DIAGNOSTIC
        if (needsProjection) {
            if (projectionResultCode != Activity.RESULT_OK || projectionResultData == null) {
                sessionRef.playbackApiRejected = true
                sessionRef.apiInitOrStartException = true
                sessionRef.playbackErrorCode = "PROJECTION_CONSENT_MISSING"
                sessionRef.failureCode = "PROJECTION_CONSENT_MISSING"
                appendEvent(sessionRef, "PROJECTION_INIT_FAILED", "consent_missing")
                requestShutdown(TerminationReason.AUDIO_INIT_FAILED)
                return
            }

            try {
                val projectionManager = getSystemService(MediaProjectionManager::class.java)
                val projection = projectionManager?.getMediaProjection(projectionResultCode, projectionResultData)
                if (projection == null) {
                    sessionRef.playbackApiRejected = true
                    sessionRef.apiInitOrStartException = true
                    sessionRef.playbackErrorCode = "GET_MEDIA_PROJECTION_NULL"
                    sessionRef.failureCode = "GET_MEDIA_PROJECTION_NULL"
                    appendEvent(sessionRef, "PROJECTION_INIT_FAILED", "getMediaProjection_returned_null")
                    requestShutdown(TerminationReason.AUDIO_INIT_FAILED)
                    return
                }
                val callback = object : MediaProjection.Callback() {
                    override fun onStop() {
                        appendEvent(sessionRef, "PROJECTION_CALLBACK_ON_STOP", "system_or_user_stopped_projection")
                        Log.i(TAG, "event=PROJECTION_CALLBACK_ON_STOP sessionId=$sessionId")
                        requestShutdown(TerminationReason.PROJECTION_STOPPED)
                    }
                }
                // Mandatory on Android 14+: registerCallback immediately before creating capture session.
                projection.registerCallback(callback, mainHandler)
                sessionRef.mediaProjection = projection
                sessionRef.projectionCallback = callback
                appendEvent(sessionRef, "PROJECTION_READY", "callback_registered")
            } catch (t: Throwable) {
                sessionRef.playbackApiRejected = true
                sessionRef.apiInitOrStartException = true
                sessionRef.playbackErrorCode = "PROJECTION_EXCEPTION_${t.javaClass.simpleName}"
                sessionRef.failureCode = sessionRef.playbackErrorCode
                appendEvent(sessionRef, "PROJECTION_INIT_EXCEPTION", t.javaClass.simpleName)
                Log.e(TAG, "event=PROJECTION_INIT_EXCEPTION sessionId=$sessionId err=${t.javaClass.simpleName}")
                requestShutdown(TerminationReason.AUDIO_INIT_FAILED)
                return
            }
        }

        // Step 3: Initialize independent AudioRecord tracks & WavTrackWriters.
        val needsMic = captureMode == CaptureMode.MIC_ONLY || captureMode == CaptureMode.DUAL_DIAGNOSTIC
        if (needsMic) {
            initMicTrack(sessionRef, useExperimentalVoiceComm)
        }
        if (needsProjection && sessionRef.mediaProjection != null) {
            initPlaybackTrack(sessionRef, sessionRef.mediaProjection!!)
        }

        val micTrack = sessionRef.micTrack
        val playbackTrack = sessionRef.playbackTrack
        if (micTrack == null && playbackTrack == null) {
            if (sessionRef.micApiRejected || sessionRef.playbackApiRejected) {
                sessionRef.apiInitOrStartException = true
            }
            if (sessionRef.failureCode == null) {
                sessionRef.failureCode = sessionRef.micErrorCode
                    ?: sessionRef.playbackErrorCode
                    ?: "NO_TRACK_INITIALIZED"
            }
            val reason = if (sessionRef.failureCode == "INSUFFICIENT_STORAGE") {
                TerminationReason.INSUFFICIENT_STORAGE
            } else {
                sessionRef.apiInitOrStartException = true
                TerminationReason.AUDIO_INIT_FAILED
            }
            requestShutdown(reason)
            return
        }

        // Step 4: Start AudioRecord instances and launch concurrent capture loops.
        var startedCount = 0
        if (micTrack != null) {
            if (startAudioRecordTrack(sessionRef, micTrack)) {
                startedCount++
                micTrack.captureJob = launchCaptureLoop(sessionRef, micTrack)
            } else {
                sessionRef.micApiRejected = true
                sessionRef.apiInitOrStartException = true
                sessionRef.micErrorCode = "MIC_START_RECORDING_FAILED"
                sessionRef.failureCode = sessionRef.failureCode ?: "MIC_START_RECORDING_FAILED"
            }
        }
        if (playbackTrack != null) {
            if (startAudioRecordTrack(sessionRef, playbackTrack)) {
                startedCount++
                playbackTrack.captureJob = launchCaptureLoop(sessionRef, playbackTrack)
            } else {
                sessionRef.playbackApiRejected = true
                sessionRef.apiInitOrStartException = true
                sessionRef.playbackErrorCode = "PLAYBACK_START_RECORDING_FAILED"
                sessionRef.failureCode = sessionRef.failureCode ?: "PLAYBACK_START_RECORDING_FAILED"
            }
        }

        if (startedCount == 0) {
            requestShutdown(TerminationReason.AUDIO_INIT_FAILED)
            return
        }

        // Publish initial live state and start periodic live telemetry ticker.
        publishLiveSnapshot(sessionRef)
        sessionRef.tickerJob = serviceScope.launch {
            while (isActive && !sessionRef.stopRequested.get()) {
                delay(LIVE_UPDATE_INTERVAL_MS)
                pollOwnMicSilence(sessionRef)
                publishLiveSnapshot(sessionRef)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun initMicTrack(session: ActiveSession, useExperimentalVoiceComm: Boolean) {
        // Default strictly to AudioSource.MIC; VOICE_COMMUNICATION is NEVER default.
        val audioSource = if (useExperimentalVoiceComm) {
            appendEvent(session, "MIC_SOURCE_EXPERIMENTAL_VOICE_COMM", "user_explicit_override")
            MediaRecorder.AudioSource.VOICE_COMMUNICATION
        } else {
            MediaRecorder.AudioSource.MIC
        }
        val sourceLabel = if (useExperimentalVoiceComm) {
            "VOICE_COMMUNICATION_EXPERIMENTAL"
        } else {
            "MIC"
        }

        val candidates = listOf(48_000, 16_000)
        var createdRecord: AudioRecord? = null
        var lastExceptionName: String? = null

        for (rate in candidates) {
            val minBuf = AudioRecord.getMinBufferSize(
                rate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) continue
            val bufSize = maxOf(minBuf * 2, rate * 2 * 40 / 1000) // >= 40 ms buffer
            try {
                val record = AudioRecord.Builder()
                    .setAudioSource(audioSource)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufSize)
                    .build()
                if (record.state == AudioRecord.STATE_INITIALIZED) {
                    createdRecord = record
                    break
                } else {
                    record.release()
                }
            } catch (t: Throwable) {
                lastExceptionName = t.javaClass.simpleName
            }
        }

        if (createdRecord == null) {
            session.micApiRejected = true
            session.apiInitOrStartException = true
            session.micErrorCode = lastExceptionName?.let { "MIC_INIT_EX_$it" } ?: "MIC_STATE_UNINITIALIZED"
            session.failureCode = session.failureCode ?: session.micErrorCode
            appendEvent(session, "MIC_INIT_FAILED", session.micErrorCode ?: "unknown")
            return
        }

        val actualRate = createdRecord.sampleRate
        val actualChannels = createdRecord.channelCount
        val wavFile = File(session.inProgressDir, TrackId.MIC.fileName)
        val writer = WavTrackWriter(
            targetFile = wavFile,
            sampleRateHz = actualRate,
            channels = actualChannels
        )
        when (val openResult = writer.open()) {
            is WavTrackWriter.OpenResult.Failure -> {
                createdRecord.release()
                session.micUnavailable = true
                session.micErrorCode = openResult.errorCode
                session.failureCode = session.failureCode ?: openResult.errorCode
                appendEvent(session, "MIC_WRITER_OPEN_FAILED", openResult.errorCode)
                return
            }
            WavTrackWriter.OpenResult.Success -> Unit
        }

        val analyzer = PcmSignalAnalyzer(sampleRateHz = actualRate, channels = actualChannels)
        session.diagnosticsMonitor.setTrackedAudioSessionId(createdRecord.audioSessionId)
        session.micTrack = TrackRuntime(
            trackId = TrackId.MIC,
            sourceLabel = sourceLabel,
            audioRecord = createdRecord,
            sampleRateHz = actualRate,
            channels = actualChannels,
            analyzer = analyzer,
            writer = writer
        )
        appendEvent(
            session,
            "MIC_TRACK_INITIALIZED",
            "source=$sourceLabel,rate=$actualRate,ch=$actualChannels,sessionId=${createdRecord.audioSessionId}"
        )
    }

    @SuppressLint("MissingPermission")
    private fun initPlaybackTrack(session: ActiveSession, projection: MediaProjection) {
        // Strictly match MEDIA, GAME, UNKNOWN; NEVER add USAGE_VOICE_COMMUNICATION.
        val playbackConfig = try {
            AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .excludeUid(Process.myUid())
                .build()
        } catch (t: Throwable) {
            session.playbackApiRejected = true
            session.apiInitOrStartException = true
            session.playbackErrorCode = "PLAYBACK_CONFIG_EX_${t.javaClass.simpleName}"
            session.failureCode = session.failureCode ?: session.playbackErrorCode
            appendEvent(session, "PLAYBACK_CONFIG_FAILED", t.javaClass.simpleName)
            return
        }

        val candidates = listOf(
            48_000 to AudioFormat.CHANNEL_IN_STEREO,
            48_000 to AudioFormat.CHANNEL_IN_MONO,
            16_000 to AudioFormat.CHANNEL_IN_MONO
        )
        var createdRecord: AudioRecord? = null
        var lastExceptionName: String? = null

        for ((rate, channelMask) in candidates) {
            val minBuf = AudioRecord.getMinBufferSize(
                rate,
                channelMask,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) continue
            val channels = if (channelMask == AudioFormat.CHANNEL_IN_STEREO) 2 else 1
            val bufSize = maxOf(minBuf * 2, rate * channels * 2 * 40 / 1000)
            try {
                val record = AudioRecord.Builder()
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(channelMask)
                            .build()
                    )
                    .setAudioPlaybackCaptureConfig(playbackConfig)
                    .setBufferSizeInBytes(bufSize)
                    .build()
                if (record.state == AudioRecord.STATE_INITIALIZED) {
                    createdRecord = record
                    break
                } else {
                    record.release()
                }
            } catch (t: Throwable) {
                lastExceptionName = t.javaClass.simpleName
            }
        }

        if (createdRecord == null) {
            session.playbackApiRejected = true
            session.apiInitOrStartException = true
            session.playbackErrorCode = lastExceptionName?.let { "PLAYBACK_INIT_EX_$it" }
                ?: "PLAYBACK_STATE_UNINITIALIZED"
            session.failureCode = session.failureCode ?: session.playbackErrorCode
            appendEvent(session, "PLAYBACK_INIT_FAILED", session.playbackErrorCode ?: "unknown")
            return
        }

        val actualRate = createdRecord.sampleRate
        val actualChannels = createdRecord.channelCount
        val wavFile = File(session.inProgressDir, TrackId.PLAYBACK.fileName)
        val writer = WavTrackWriter(
            targetFile = wavFile,
            sampleRateHz = actualRate,
            channels = actualChannels
        )
        when (val openResult = writer.open()) {
            is WavTrackWriter.OpenResult.Failure -> {
                createdRecord.release()
                session.playbackUnavailable = true
                session.playbackErrorCode = openResult.errorCode
                session.failureCode = session.failureCode ?: openResult.errorCode
                appendEvent(session, "PLAYBACK_WRITER_OPEN_FAILED", openResult.errorCode)
                return
            }
            WavTrackWriter.OpenResult.Success -> Unit
        }

        val analyzer = PcmSignalAnalyzer(sampleRateHz = actualRate, channels = actualChannels)
        session.playbackTrack = TrackRuntime(
            trackId = TrackId.PLAYBACK,
            sourceLabel = "AUDIO_PLAYBACK_CAPTURE(MEDIA|GAME|UNKNOWN)",
            audioRecord = createdRecord,
            sampleRateHz = actualRate,
            channels = actualChannels,
            analyzer = analyzer,
            writer = writer
        )
        appendEvent(
            session,
            "PLAYBACK_TRACK_INITIALIZED",
            "rate=$actualRate,ch=$actualChannels"
        )
    }

    private fun startAudioRecordTrack(session: ActiveSession, track: TrackRuntime): Boolean {
        return try {
            track.audioRecord.startRecording()
            if (track.audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                appendEvent(session, "${track.trackId.name}_START_NOT_RECORDING", "state=${track.audioRecord.recordingState}")
                false
            } else {
                appendEvent(session, "${track.trackId.name}_RECORDING_STARTED", "ok")
                true
            }
        } catch (t: Throwable) {
            appendEvent(session, "${track.trackId.name}_START_EXCEPTION", t.javaClass.simpleName)
            Log.e(TAG, "event=START_RECORDING_EX track=${track.trackId.name} err=${t.javaClass.simpleName}")
            false
        }
    }

    private fun launchCaptureLoop(session: ActiveSession, track: TrackRuntime): Job {
        return serviceScope.launch(Dispatchers.IO) {
            // Read in 20 ms chunks derived from actual delivered rate & channels.
            val chunkSamples = maxOf(
                track.channels,
                ((track.sampleRateHz.toLong() * PcmSignalAnalyzer.SUB_FRAME_DURATION_MS) / 1000L).toInt() * track.channels
            )
            val buffer = ShortArray(chunkSamples)
            val timestamp = AudioTimestamp()

            while (isActive && !session.stopRequested.get()) {
                val readCount = try {
                    track.audioRecord.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                } catch (t: Throwable) {
                    track.readErrorCode = "READ_EX_${t.javaClass.simpleName}"
                    appendEvent(session, "${track.trackId.name}_READ_EXCEPTION", t.javaClass.simpleName)
                    break
                }

                if (readCount > 0) {
                    if (track.startMonoNanos.get() == UNSET_MONO_NANOS) {
                        val firstMonoNanos = resolveTrackStartMonoNanos(
                            session = session,
                            track = track,
                            timestamp = timestamp,
                            readSamples = readCount
                        )
                        track.startMonoNanos.compareAndSet(UNSET_MONO_NANOS, firstMonoNanos)
                    }

                    track.analyzer.processSamples(buffer, 0, readCount)

                    when (val writeResult = track.writer.writePcm16(buffer, 0, readCount)) {
                        is WavTrackWriter.WriteResult.Success -> Unit
                        is WavTrackWriter.WriteResult.Failure -> {
                            track.writeFailedReason = writeResult.reason
                            track.writeErrorCode = writeResult.errorCode
                            session.failureCode = session.failureCode ?: writeResult.errorCode
                            appendEvent(
                                session,
                                "${track.trackId.name}_WRITE_FAILED",
                                "reason=${writeResult.reason.wireName},code=${writeResult.errorCode}"
                            )
                            Log.e(
                                TAG,
                                "event=TRACK_WRITE_FAILED track=${track.trackId.name} reason=${writeResult.reason.wireName}"
                            )
                            requestShutdown(writeResult.reason)
                            break
                        }
                    }
                } else if (readCount < 0) {
                    if (!session.stopRequested.get()) {
                        track.readErrorCode = "AUDIORECORD_READ_ERR_$readCount"
                        appendEvent(session, "${track.trackId.name}_READ_ERROR", "code=$readCount")
                        Log.w(TAG, "event=AUDIORECORD_READ_ERR track=${track.trackId.name} code=$readCount")
                    }
                    break
                }
            }
        }
    }

    /**
     * Prefers [AudioRecord.getTimestamp] with [AudioTimestamp.TIMEBASE_MONOTONIC] for hardware-level
     * track offset alignment; falls back cleanly to [SystemClock.elapsedRealtimeNanos] when unsupported.
     */
    private fun resolveTrackStartMonoNanos(
        session: ActiveSession,
        track: TrackRuntime,
        timestamp: AudioTimestamp,
        readSamples: Int
    ): Long {
        val framesRead = maxOf(1L, (readSamples / track.channels).toLong())
        val status = runCatching {
            track.audioRecord.getTimestamp(timestamp, AudioTimestamp.TIMEBASE_MONOTONIC)
        }.getOrDefault(AudioRecord.ERROR_INVALID_OPERATION)

        return if (status == AudioRecord.SUCCESS && timestamp.nanoTime > 0L && timestamp.framePosition >= 0L) {
            val frameOffsetNanos = (timestamp.framePosition * 1_000_000_000L) / track.sampleRateHz.toLong()
            timestamp.nanoTime - frameOffsetNanos
        } else {
            appendEvent(
                session,
                "${track.trackId.name}_TIMESTAMP_FALLBACK",
                "status=$status,fallback=elapsedRealtimeNanos"
            )
            val readDurationNanos = (framesRead * 1_000_000_000L) / track.sampleRateHz.toLong()
            SystemClock.elapsedRealtimeNanos() - readDurationNanos
        }
    }

    private fun pollOwnMicSilence(session: ActiveSession) {
        val micTrack = session.micTrack ?: return
        val activeConfig = runCatching { micTrack.audioRecord.activeRecordingConfiguration }.getOrNull()
        val silenced = activeConfig?.isClientSilenced
            ?: session.diagnosticsMonitor.queryOwnClientSilenced(micTrack.audioRecord.audioSessionId)
        if (silenced != null) {
            micTrack.analyzer.recordClientSilenced(silenced)
            if (silenced && !session.micSilencedEventLogged) {
                session.micSilencedEventLogged = true
                appendEvent(session, "MIC_CLIENT_SILENCED_TRUE", "observed_via_active_config_poll")
            }
        }
    }

    private fun publishLiveSnapshot(session: ActiveSession) {
        val diagSnap = session.diagnosticsMonitor.snapshot.value
        val micMetrics = session.micTrack?.analyzer?.snapshot() ?: TrackMetrics()
        val pbMetrics = session.playbackTrack?.analyzer?.snapshot() ?: TrackMetrics()

        val micRequested = session.captureMode == CaptureMode.MIC_ONLY ||
            session.captureMode == CaptureMode.DUAL_DIAGNOSTIC
        val pbRequested = session.captureMode == CaptureMode.PLAYBACK_ONLY ||
            session.captureMode == CaptureMode.DUAL_DIAGNOSTIC

        val micStatus = PcmSignalAnalyzer.classifyTrackSignal(
            metrics = micMetrics,
            apiRejected = session.micApiRejected,
            unavailable = session.micUnavailable,
            isPlaybackTrack = false,
            notRequested = !micRequested
        )
        val pbStatus = PcmSignalAnalyzer.classifyTrackSignal(
            metrics = pbMetrics,
            apiRejected = session.playbackApiRejected,
            unavailable = session.playbackUnavailable,
            isPlaybackTrack = true,
            notRequested = !pbRequested
        )

        val provisional = PcmSignalAnalyzer.classifySessionLevel(
            captureMode = session.captureMode,
            micStatus = micStatus,
            playbackStatus = pbStatus,
            micMetrics = micMetrics,
            communicationDeviceType = diagSnap.communicationDeviceType,
            headsetIsolatedDeclared = session.headsetIsolatedDeclared,
            remotePeerConfirmedHeardLocal = session.remotePeerConfirmedHeardLocal,
            apiInitOrStartException = session.apiInitOrStartException
        )

        val elapsed = (SystemClock.elapsedRealtime() - session.startedAtElapsedMs).coerceAtLeast(0L)
        RecordingSessionController.updateState {
            LiveCaptureState(
                isRecording = !session.stopRequested.get(),
                activeSessionId = session.sessionId,
                captureMode = session.captureMode,
                elapsedMs = elapsed,
                audioMode = diagSnap.audioMode,
                commDeviceType = diagSnap.communicationDeviceType,
                micMetrics = micMetrics,
                playbackMetrics = pbMetrics,
                provisionalLevel = provisional,
                lastError = session.failureCode,
                projectionActive = session.mediaProjection != null && !session.stopRequested.get()
            )
        }
    }

    private fun requestShutdown(reason: TerminationReason) {
        val session = activeSession
        if (session == null) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        session.terminationReason.compareAndSet(null, reason)
        session.stopRequested.set(true)

        if (!isShuttingDown.compareAndSet(false, true)) {
            return
        }

        serviceScope.launch(Dispatchers.IO) {
            finalizeAndStopSession(session)
        }
    }

    private suspend fun finalizeAndStopSession(session: ActiveSession) {
        val finalReason = session.terminationReason.get() ?: TerminationReason.USER_STOPPED
        appendEvent(session, "SESSION_STOPPING", "reason=${finalReason.wireName}")
        Log.i(TAG, "event=SESSION_STOPPING sessionId=${session.sessionId} reason=${finalReason.wireName}")

        RecordingSessionController.activeFlagUpdater = null
        session.tickerJob?.cancel()

        // Final silence poll before stopping AudioRecord
        pollOwnMicSilence(session)

        // Stop hardware records first to unblock READ_BLOCKING loops
        stopAudioRecordsOnly(session)

        withTimeoutOrNull(CAPTURE_JOIN_TIMEOUT_MS) {
            session.micTrack?.captureJob?.join()
            session.playbackTrack?.captureJob?.join()
        }

        // Release AudioRecords, MediaProjection, and passive diagnostics monitor
        stopAndReleaseHardware(session)
        val finalDiag = session.diagnosticsMonitor.snapshot.value
        session.diagnosticsMonitor.stop()

        val endedAtUtc = Instant.now().toString()
        val sessionDurationMs = (SystemClock.elapsedRealtime() - session.startedAtElapsedMs).coerceAtLeast(0L)

        // Compute relative monotonic track start offsets
        val startNanosList = listOfNotNull(
            session.micTrack?.startMonoNanos?.get()?.takeIf { it != UNSET_MONO_NANOS },
            session.playbackTrack?.startMonoNanos?.get()?.takeIf { it != UNSET_MONO_NANOS }
        )
        val baseMonoNanos = startNanosList.minOrNull()

        val markTracksPartial = finalReason != TerminationReason.USER_STOPPED

        val trackManifests = mutableListOf<TrackManifest>()
        val micRequested = session.captureMode == CaptureMode.MIC_ONLY ||
            session.captureMode == CaptureMode.DUAL_DIAGNOSTIC
        val pbRequested = session.captureMode == CaptureMode.PLAYBACK_ONLY ||
            session.captureMode == CaptureMode.DUAL_DIAGNOSTIC

        val micManifest = buildTrackManifest(
            track = session.micTrack,
            trackId = TrackId.MIC,
            requested = micRequested,
            apiRejected = session.micApiRejected,
            unavailable = session.micUnavailable,
            fallbackSource = "MIC",
            fallbackError = session.micErrorCode,
            baseMonoNanos = baseMonoNanos,
            markPartial = markTracksPartial
        )
        if (micManifest != null) {
            trackManifests.add(micManifest)
        }

        val pbManifest = buildTrackManifest(
            track = session.playbackTrack,
            trackId = TrackId.PLAYBACK,
            requested = pbRequested,
            apiRejected = session.playbackApiRejected,
            unavailable = session.playbackUnavailable,
            fallbackSource = "AUDIO_PLAYBACK_CAPTURE(MEDIA|GAME|UNKNOWN)",
            fallbackError = session.playbackErrorCode,
            baseMonoNanos = baseMonoNanos,
            markPartial = markTracksPartial
        )
        if (pbManifest != null) {
            trackManifests.add(pbManifest)
        }

        val micStatus = micManifest?.signalStatus ?: TrackSignalStatus.NOT_REQUESTED
        val pbStatus = pbManifest?.signalStatus ?: TrackSignalStatus.NOT_REQUESTED
        val micMetrics = micManifest?.metrics ?: TrackMetrics()

        val finalVerificationLevel = PcmSignalAnalyzer.classifySessionLevel(
            captureMode = session.captureMode,
            micStatus = micStatus,
            playbackStatus = pbStatus,
            micMetrics = micMetrics,
            communicationDeviceType = finalDiag.communicationDeviceType,
            headsetIsolatedDeclared = session.headsetIsolatedDeclared,
            remotePeerConfirmedHeardLocal = session.remotePeerConfirmedHeardLocal,
            apiInitOrStartException = session.apiInitOrStartException
        )

        val overallFileStatus = computeOverallFileStatus(
            tracks = trackManifests,
            terminationReason = finalReason
        )

        val manifest = RecordingSessionManifest(
            schemaVersion = 2,
            sessionId = session.sessionId,
            displayTitle = session.displayTitle,
            appVersion = BuildConfig.VERSION_NAME,
            buildType = BuildConfig.BUILD_TYPE,
            captureMode = session.captureMode,
            fileStatus = overallFileStatus,
            verificationLevel = finalVerificationLevel,
            terminationReason = finalReason,
            startedAtUtc = session.startedAtUtc,
            endedAtUtc = endedAtUtc,
            durationMs = sessionDurationMs,
            audioModeObserved = finalDiag.audioMode,
            communicationDeviceType = finalDiag.communicationDeviceType,
            headsetIsolatedDeclared = session.headsetIsolatedDeclared,
            remotePeerConfirmedHeardLocal = session.remotePeerConfirmedHeardLocal,
            ruleId = session.ruleId,
            failureCode = session.failureCode,
            tracks = trackManifests,
            events = synchronized(session.events) { session.events.toList() }
        )

        persistManifestAndPromoteDir(session, manifest)

        Log.i(
            TAG,
            "event=SESSION_FINISHED sessionId=${session.sessionId} fileStatus=${overallFileStatus.wireName} level=${finalVerificationLevel.wireName} reason=${finalReason.wireName}"
        )

        RecordingSessionController.updateState {
            LiveCaptureState(
                isRecording = false,
                activeSessionId = null,
                captureMode = session.captureMode,
                elapsedMs = sessionDurationMs,
                audioMode = finalDiag.audioMode,
                commDeviceType = finalDiag.communicationDeviceType,
                micMetrics = micMetrics,
                playbackMetrics = pbManifest?.metrics ?: TrackMetrics(),
                provisionalLevel = finalVerificationLevel,
                lastError = session.failureCode,
                projectionActive = false
            )
        }

        RecordingSessionController.notifySessionFinished(manifest)

        activeSession = null
        isRunning.set(false)
        isShuttingDown.set(false)

        mainHandler.post {
            ServiceCompat.stopForeground(this@DiagnosticCaptureService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun buildTrackManifest(
        track: TrackRuntime?,
        trackId: TrackId,
        requested: Boolean,
        apiRejected: Boolean,
        unavailable: Boolean,
        fallbackSource: String,
        fallbackError: String?,
        baseMonoNanos: Long?,
        markPartial: Boolean
    ): TrackManifest? {
        if (!requested) return null

        if (track == null) {
            val metrics = TrackMetrics()
            val signalStatus = PcmSignalAnalyzer.classifyTrackSignal(
                metrics = metrics,
                apiRejected = apiRejected,
                unavailable = unavailable || !apiRejected,
                isPlaybackTrack = trackId == TrackId.PLAYBACK
            )
            return TrackManifest(
                id = trackId,
                fileName = null,
                source = fallbackSource,
                sampleRateHz = 0,
                channels = 0,
                startOffsetMs = 0L,
                dataBytes = 0L,
                durationMs = 0L,
                fileStatus = RecordingFileStatus.FAILED,
                signalStatus = signalStatus,
                sha256 = null,
                errorCode = fallbackError,
                metrics = metrics
            )
        }

        val finalizeResult = track.writer.finalize(markAsPartial = markPartial)
        val metrics = track.analyzer.snapshot()
        val signalStatus = PcmSignalAnalyzer.classifyTrackSignal(
            metrics = metrics,
            apiRejected = apiRejected,
            unavailable = unavailable || (finalizeResult.fileStatus == RecordingFileStatus.FAILED && metrics.sampleCount == 0L),
            isPlaybackTrack = trackId == TrackId.PLAYBACK
        )

        val trackStart = track.startMonoNanos.get()
        val startOffsetMs = if (baseMonoNanos != null && trackStart != UNSET_MONO_NANOS) {
            ((trackStart - baseMonoNanos) / 1_000_000L).coerceAtLeast(0L)
        } else {
            0L
        }

        return TrackManifest(
            id = trackId,
            fileName = finalizeResult.outputFile?.name,
            source = track.sourceLabel,
            sampleRateHz = track.sampleRateHz,
            channels = track.channels,
            bitsPerSample = track.writer.bitsPerSample,
            startOffsetMs = startOffsetMs,
            dataBytes = finalizeResult.dataBytes,
            durationMs = finalizeResult.durationMs,
            fileStatus = finalizeResult.fileStatus,
            signalStatus = signalStatus,
            sha256 = finalizeResult.sha256,
            errorCode = finalizeResult.errorCode ?: track.writeErrorCode ?: track.readErrorCode ?: fallbackError,
            metrics = metrics
        )
    }

    private fun computeOverallFileStatus(
        tracks: List<TrackManifest>,
        terminationReason: TerminationReason
    ): RecordingFileStatus {
        if (tracks.isEmpty()) return RecordingFileStatus.FAILED
        val allFailed = tracks.all { it.fileStatus == RecordingFileStatus.FAILED }
        if (allFailed) return RecordingFileStatus.FAILED
        val anyFailedOrPartial = tracks.any { it.fileStatus != RecordingFileStatus.COMPLETE }
        if (anyFailedOrPartial || terminationReason != TerminationReason.USER_STOPPED) {
            return RecordingFileStatus.PARTIAL
        }
        return RecordingFileStatus.COMPLETE
    }

    private fun persistManifestAndPromoteDir(
        session: ActiveSession,
        manifest: RecordingSessionManifest
    ) {
        try {
            if (!session.inProgressDir.exists()) {
                session.inProgressDir.mkdirs()
            }
            val tmpManifest = File(session.inProgressDir, "manifest.json.tmp")
            val finalManifestInStage = File(session.inProgressDir, MANIFEST_FILE_NAME)
            val jsonBytes = serializeManifestJson(manifest).toString(2).toByteArray(StandardCharsets.UTF_8)

            FileOutputStream(tmpManifest).use { fos ->
                fos.write(jsonBytes)
                fos.flush()
                fos.fd.sync()
            }
            atomicMoveFile(tmpManifest, finalManifestInStage)
            atomicMoveFile(session.inProgressDir, session.finalDir)
        } catch (ioe: IOException) {
            Log.e(TAG, "event=MANIFEST_PERSIST_FAILED sessionId=${session.sessionId} err=${ioe.javaClass.simpleName}")
        }
    }

    private fun stopAudioRecordsOnly(session: ActiveSession) {
        listOfNotNull(session.micTrack, session.playbackTrack).forEach { track ->
            runCatching {
                if (track.audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    track.audioRecord.stop()
                }
            }
        }
    }

    private fun stopAndReleaseHardware(session: ActiveSession) {
        listOfNotNull(session.micTrack, session.playbackTrack).forEach { track ->
            runCatching {
                if (track.audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    track.audioRecord.stop()
                }
            }
            runCatching { track.audioRecord.release() }
        }
        session.mediaProjection?.let { projection ->
            session.projectionCallback?.let { cb ->
                runCatching { projection.unregisterCallback(cb) }
            }
            runCatching { projection.stop() }
        }
        session.mediaProjection = null
        session.projectionCallback = null
    }

    private fun appendEvent(session: ActiveSession, eventType: String, detail: String) {
        val elapsedMs = (SystemClock.elapsedRealtime() - session.startedAtElapsedMs).coerceAtLeast(0L)
        session.events.add(
            DiagnosticEvent(
                elapsedMs = elapsedMs,
                eventType = eventType,
                detail = detail
            )
        )
    }

    private fun foregroundServiceTypeFor(captureMode: CaptureMode): Int = when (captureMode) {
        CaptureMode.MIC_ONLY -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        CaptureMode.PLAYBACK_ONLY -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        CaptureMode.DUAL_DIAGNOSTIC ->
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(NOTIFICATION_CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            getString(R.string.recording_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.recording_channel_desc)
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(channel)
    }

    /**
     * Builds the ongoing foreground notification:
     * - Uses `FOREGROUND_SERVICE_IMMEDIATE` (no 10s deferral).
     * - NEVER spoofs `CallStyle`.
     * - Explicitly states "未驗證雙向原始音訊" and contains ZERO PII (no contact names).
     * - Provides a one-tap "立即停止" PendingIntent action.
     * - Registers `setDeleteIntent()` so swiping away on Android 14+ immediately reposts the notice.
     */
    private fun buildRecordingNotification(captureMode: CaptureMode): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            REQ_CODE_OPEN_APP,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopPendingIntent = PendingIntent.getService(
            this,
            REQ_CODE_STOP_ACTION,
            RecordingSessionController.createStopIntent(this, TerminationReason.USER_STOPPED),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val dismissedIntent = Intent(this, DiagnosticCaptureService::class.java).apply {
            action = ACTION_NOTIFICATION_DISMISSED
        }
        val deletePendingIntent = PendingIntent.getService(
            this,
            REQ_CODE_DISMISSED,
            dismissedIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val contentText = "模式：${captureMode.labelZhTw}｜未驗證雙向原始音訊，點擊「立即停止」可隨時結束。"

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("YuaCallRecorder 錄音診斷中（未驗證雙向原始音訊）")
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(contentPendingIntent)
            .setDeleteIntent(deletePendingIntent)
            .addAction(
                android.R.drawable.ic_media_pause,
                "立即停止",
                stopPendingIntent
            )
            .build()
    }

    companion object {
        private const val TAG = "YuaCaptureService"

        const val ACTION_START_CAPTURE = "com.hmy0901.yuacallrecorder.action.START_CAPTURE"
        const val ACTION_STOP_CAPTURE = "com.hmy0901.yuacallrecorder.action.STOP_CAPTURE"
        const val ACTION_NOTIFICATION_DISMISSED = "com.hmy0901.yuacallrecorder.action.NOTIFICATION_DISMISSED"

        const val EXTRA_CAPTURE_MODE = "extra_capture_mode"
        const val EXTRA_PROJECTION_RESULT_CODE = "extra_projection_result_code"
        const val EXTRA_PROJECTION_DATA = "extra_projection_data"
        const val EXTRA_HEADSET_ISOLATED = "extra_headset_isolated"
        const val EXTRA_REMOTE_CONFIRMED_HEARD_LOCAL = "extra_remote_confirmed_heard_local"
        const val EXTRA_RULE_ID = "extra_rule_id"
        const val EXTRA_EXPERIMENTAL_VOICE_COMM_SOURCE = "extra_experimental_voice_comm_source"
        const val EXTRA_TERMINATION_REASON = "extra_termination_reason"

        const val NOTIFICATION_CHANNEL_ID = "yua_recording_status"
        const val NOTIFICATION_ID = 1001

        const val RECORDINGS_DIR_NAME = "recordings"
        const val IN_PROGRESS_PREFIX = ".inprogress-"
        const val MANIFEST_FILE_NAME = "manifest.json"

        private const val REQ_CODE_OPEN_APP = 2001
        private const val REQ_CODE_STOP_ACTION = 2002
        private const val REQ_CODE_DISMISSED = 2003

        private const val LIVE_UPDATE_INTERVAL_MS = 250L
        private const val CAPTURE_JOIN_TIMEOUT_MS = 3_000L
        private const val UNSET_MONO_NANOS = Long.MIN_VALUE

        private val DISPLAY_TIME_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())

        /**
         * Serializes [RecordingSessionManifest] to schemaVersion 2 JSON using `org.json`.
         * Strictly free of PII.
         */
        fun serializeManifestJson(manifest: RecordingSessionManifest): JSONObject {
            return JSONObject().apply {
                put("schemaVersion", manifest.schemaVersion)
                put("sessionId", manifest.sessionId)
                put("displayTitle", manifest.displayTitle)
                put("appVersion", manifest.appVersion)
                put("buildType", manifest.buildType)
                put("captureMode", manifest.captureMode.name)
                put("fileStatus", manifest.fileStatus.wireName)
                put("verificationLevel", manifest.verificationLevel.wireName)
                put("terminationReason", manifest.terminationReason.wireName)
                put("startedAtUtc", manifest.startedAtUtc)
                put("endedAtUtc", manifest.endedAtUtc ?: JSONObject.NULL)
                put("durationMs", manifest.durationMs)
                put("audioModeObserved", manifest.audioModeObserved ?: JSONObject.NULL)
                put("communicationDeviceType", manifest.communicationDeviceType ?: JSONObject.NULL)
                put("headsetIsolatedDeclared", manifest.headsetIsolatedDeclared)
                put("remotePeerConfirmedHeardLocal", manifest.remotePeerConfirmedHeardLocal)
                put("ruleId", manifest.ruleId ?: JSONObject.NULL)
                put("failureCode", manifest.failureCode ?: JSONObject.NULL)

                val tracksArr = JSONArray()
                manifest.tracks.forEach { track ->
                    tracksArr.put(
                        JSONObject().apply {
                            put("id", track.id.name)
                            put("fileName", track.fileName ?: JSONObject.NULL)
                            put("source", track.source)
                            put("encoding", track.encoding)
                            put("sampleRateHz", track.sampleRateHz)
                            put("channels", track.channels)
                            put("bitsPerSample", track.bitsPerSample)
                            put("startOffsetMs", track.startOffsetMs)
                            put("dataBytes", track.dataBytes)
                            put("durationMs", track.durationMs)
                            put("fileStatus", track.fileStatus.wireName)
                            put("signalStatus", track.signalStatus.wireName)
                            put("sha256", track.sha256 ?: JSONObject.NULL)
                            put("errorCode", track.errorCode ?: JSONObject.NULL)
                            put(
                                "metrics",
                                JSONObject().apply {
                                    put("sampleCount", track.metrics.sampleCount)
                                    put("rmsDbfs", track.metrics.rmsDbfs)
                                    put("peakDbfs", track.metrics.peakDbfs)
                                    put("maxAbsSample", track.metrics.maxAbsSample)
                                    put("zeroSampleRatio", track.metrics.zeroSampleRatio)
                                    put("allZeroFrameRatio", track.metrics.allZeroFrameRatio)
                                    put("maxConsecutiveZeroMs", track.metrics.maxConsecutiveZeroMs)
                                    put("digitalSilenceFloorRatio", track.metrics.digitalSilenceFloorRatio)
                                    put("clientSilencedSeen", track.metrics.clientSilencedSeen)
                                    put("clientSilencedEverTrue", track.metrics.clientSilencedEverTrue)
                                }
                            )
                        }
                    )
                }
                put("tracks", tracksArr)

                val eventsArr = JSONArray()
                manifest.events.forEach { event ->
                    eventsArr.put(
                        JSONObject().apply {
                            put("elapsedMs", event.elapsedMs)
                            put("eventType", event.eventType)
                            put("detail", event.detail)
                        }
                    )
                }
                put("events", eventsArr)
            }
        }

        private fun atomicMoveFile(source: File, destination: File) {
            try {
                Files.move(
                    source.toPath(),
                    destination.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: UnsupportedOperationException) {
                Files.move(
                    source.toPath(),
                    destination.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: IOException) {
                if (!source.renameTo(destination)) {
                    Files.move(
                        source.toPath(),
                        destination.toPath(),
                        StandardCopyOption.REPLACE_EXISTING
                    )
                }
            }
        }
    }
}
