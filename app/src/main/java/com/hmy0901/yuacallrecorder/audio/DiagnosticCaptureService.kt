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
 * Route D visible zero-capture standby lifecycle phase.
 * Pure Kotlin (zero Android dependencies) so every legal and illegal transition is verified in JVM tests.
 */
enum class StandbyPhase {
    IDLE,
    STANDBY_ACTIVE,
    RECORDING,
    NEEDS_REAUTH
}

/**
 * Immutable policy state governing Route D visible zero-capture standby and active recording transitions.
 */
data class StandbyPolicyState(
    val phase: StandbyPhase = StandbyPhase.IDLE,
    val liveTokenId: Long? = null,
    val revokedTokenIds: Set<Long> = emptySet(),
    val returnToStandbyOnStop: Boolean = false,
    val activeCaptureMode: CaptureMode? = null,
    val stopReason: String? = null
) {
    val hasLiveProjection: Boolean
        get() = liveTokenId != null && liveTokenId !in revokedTokenIds

    val standbyActive: Boolean
        get() = phase == StandbyPhase.STANDBY_ACTIVE && hasLiveProjection

    val standbyNeedsReauth: Boolean
        get() = phase == StandbyPhase.NEEDS_REAUTH

    /**
     * Hard invariant: outside [StandbyPhase.RECORDING], zero audio capture is permitted
     * (no AudioRecord, no microphone, no pre-roll, no ring buffer).
     */
    val zeroAudioCaptureGuaranteed: Boolean
        get() = phase != StandbyPhase.RECORDING
}

/**
 * Result of evaluating a state transition against [StandbySessionPolicy].
 */
sealed class StandbyTransitionResult {
    data class Allowed(
        val nextState: StandbyPolicyState,
        val reuseLiveProjection: Boolean = false,
        val downgradeToStandby: Boolean = false
    ) : StandbyTransitionResult()

    data class Rejected(
        val currentState: StandbyPolicyState,
        val reasonCode: String
    ) : StandbyTransitionResult()
}

/**
 * Pure-Kotlin state machine enforcing Route D zero-capture standby invariants:
 * 1. Entering standby requires user consent and a live MediaProjection token.
 * 2. Entering standby NEVER overwrites an active recording session.
 * 3. Starting capture requires explicit user consent; projection-based modes require either
 *    a live standby projection or a brand-new unrevoked consent token.
 * 4. Receiving MediaProjection `onStop()` or service `onTimeout()` ALWAYS transitions to
 *    [StandbyPhase.NEEDS_REAUTH], revokes the token, and forbids any reuse of stopped tokens.
 * 5. Stopping recording with `returnToStandbyOnStop = true` and a still-alive projection
 *    downgrades cleanly back to [StandbyPhase.STANDBY_ACTIVE] with zero audio capture.
 * 6. Reboot or process restart ALWAYS resets to [StandbyPhase.IDLE] (never auto-restarts standby).
 */
object StandbySessionPolicy {
    const val REASON_PROJECTION_STOPPED = "PROJECTION_STOPPED"
    const val REASON_USER_EXITED_STANDBY = "USER_EXITED_STANDBY"

    const val REJECT_CONSENT_REQUIRED = "CONSENT_REQUIRED"
    const val REJECT_PROJECTION_REQUIRED = "PROJECTION_REQUIRED"
    const val REJECT_CANNOT_OVERWRITE_ACTIVE_RECORDING = "CANNOT_OVERWRITE_ACTIVE_RECORDING"
    const val REJECT_REVOKED_TOKEN_REUSE_FORBIDDEN = "REVOKED_TOKEN_REUSE_FORBIDDEN"
    const val REJECT_TOKEN_ALREADY_IN_USE = "TOKEN_ALREADY_IN_USE"
    const val REJECT_ALREADY_RECORDING = "ALREADY_RECORDING"
    const val REJECT_REAUTH_REQUIRED = "REAUTH_REQUIRED"
    const val REJECT_NOT_RECORDING = "NOT_RECORDING"
    const val REJECT_NOT_IN_STANDBY = "NOT_IN_STANDBY"
    const val REJECT_CANNOT_EXIT_STANDBY_WHILE_RECORDING = "CANNOT_EXIT_STANDBY_WHILE_RECORDING"

    fun enterStandby(
        state: StandbyPolicyState,
        hasConsent: Boolean,
        projectionReady: Boolean,
        tokenId: Long?
    ): StandbyTransitionResult {
        if (!hasConsent) {
            return StandbyTransitionResult.Rejected(state, REJECT_CONSENT_REQUIRED)
        }
        if (state.phase == StandbyPhase.RECORDING) {
            return StandbyTransitionResult.Rejected(state, REJECT_CANNOT_OVERWRITE_ACTIVE_RECORDING)
        }
        if (!projectionReady || tokenId == null) {
            return StandbyTransitionResult.Rejected(state, REJECT_PROJECTION_REQUIRED)
        }
        if (tokenId in state.revokedTokenIds) {
            return StandbyTransitionResult.Rejected(state, REJECT_REVOKED_TOKEN_REUSE_FORBIDDEN)
        }
        if (state.phase == StandbyPhase.STANDBY_ACTIVE && state.liveTokenId == tokenId) {
            return StandbyTransitionResult.Rejected(state, REJECT_TOKEN_ALREADY_IN_USE)
        }

        val updatedRevoked = if (state.liveTokenId != null) {
            state.revokedTokenIds + state.liveTokenId
        } else {
            state.revokedTokenIds
        }

        return StandbyTransitionResult.Allowed(
            nextState = StandbyPolicyState(
                phase = StandbyPhase.STANDBY_ACTIVE,
                liveTokenId = tokenId,
                revokedTokenIds = updatedRevoked,
                returnToStandbyOnStop = false,
                activeCaptureMode = null,
                stopReason = null
            )
        )
    }

    fun startCapture(
        state: StandbyPolicyState,
        captureMode: CaptureMode,
        hasExplicitConsent: Boolean,
        freshProjectionReady: Boolean = false,
        freshTokenId: Long? = null,
        returnToStandbyOnStop: Boolean = false
    ): StandbyTransitionResult {
        if (!hasExplicitConsent) {
            return StandbyTransitionResult.Rejected(state, REJECT_CONSENT_REQUIRED)
        }
        if (state.phase == StandbyPhase.RECORDING) {
            return StandbyTransitionResult.Rejected(state, REJECT_ALREADY_RECORDING)
        }
        if (freshTokenId != null && freshTokenId in state.revokedTokenIds) {
            return StandbyTransitionResult.Rejected(state, REJECT_REVOKED_TOKEN_REUSE_FORBIDDEN)
        }

        val needsProjection = captureMode == CaptureMode.PLAYBACK_ONLY ||
            captureMode == CaptureMode.DUAL_DIAGNOSTIC

        if (state.phase == StandbyPhase.STANDBY_ACTIVE) {
            if (!state.hasLiveProjection) {
                return StandbyTransitionResult.Rejected(state, REJECT_REAUTH_REQUIRED)
            }
            if (freshProjectionReady && freshTokenId != null) {
                if (freshTokenId == state.liveTokenId) {
                    return StandbyTransitionResult.Rejected(state, REJECT_TOKEN_ALREADY_IN_USE)
                }
                val updatedRevoked = state.revokedTokenIds + requireNotNull(state.liveTokenId)
                return StandbyTransitionResult.Allowed(
                    nextState = StandbyPolicyState(
                        phase = StandbyPhase.RECORDING,
                        liveTokenId = freshTokenId,
                        revokedTokenIds = updatedRevoked,
                        returnToStandbyOnStop = returnToStandbyOnStop,
                        activeCaptureMode = captureMode,
                        stopReason = null
                    ),
                    reuseLiveProjection = false
                )
            }
            return StandbyTransitionResult.Allowed(
                nextState = StandbyPolicyState(
                    phase = StandbyPhase.RECORDING,
                    liveTokenId = state.liveTokenId,
                    revokedTokenIds = state.revokedTokenIds,
                    returnToStandbyOnStop = returnToStandbyOnStop,
                    activeCaptureMode = captureMode,
                    stopReason = null
                ),
                reuseLiveProjection = needsProjection
            )
        }

        // Currently IDLE or NEEDS_REAUTH
        if (needsProjection) {
            if (!freshProjectionReady || freshTokenId == null) {
                val reason = if (state.phase == StandbyPhase.NEEDS_REAUTH) {
                    REJECT_REAUTH_REQUIRED
                } else {
                    REJECT_PROJECTION_REQUIRED
                }
                return StandbyTransitionResult.Rejected(state, reason)
            }
            return StandbyTransitionResult.Allowed(
                nextState = StandbyPolicyState(
                    phase = StandbyPhase.RECORDING,
                    liveTokenId = freshTokenId,
                    revokedTokenIds = state.revokedTokenIds,
                    returnToStandbyOnStop = returnToStandbyOnStop,
                    activeCaptureMode = captureMode,
                    stopReason = null
                ),
                reuseLiveProjection = false
            )
        }

        // MIC_ONLY without standby projection
        return StandbyTransitionResult.Allowed(
            nextState = StandbyPolicyState(
                phase = StandbyPhase.RECORDING,
                liveTokenId = null,
                revokedTokenIds = state.revokedTokenIds,
                returnToStandbyOnStop = false,
                activeCaptureMode = captureMode,
                stopReason = null
            ),
            reuseLiveProjection = false
        )
    }

    fun stopCapture(
        state: StandbyPolicyState,
        reason: TerminationReason,
        projectionStillAlive: Boolean
    ): StandbyTransitionResult {
        if (state.phase != StandbyPhase.RECORDING) {
            return StandbyTransitionResult.Rejected(state, REJECT_NOT_RECORDING)
        }

        if (reason == TerminationReason.PROJECTION_STOPPED || reason == TerminationReason.SERVICE_TIMEOUT) {
            return onProjectionStopped(state, REASON_PROJECTION_STOPPED)
        }

        if (reason == TerminationReason.USER_STOPPED &&
            state.returnToStandbyOnStop &&
            projectionStillAlive &&
            state.hasLiveProjection
        ) {
            return StandbyTransitionResult.Allowed(
                nextState = StandbyPolicyState(
                    phase = StandbyPhase.STANDBY_ACTIVE,
                    liveTokenId = state.liveTokenId,
                    revokedTokenIds = state.revokedTokenIds,
                    returnToStandbyOnStop = false,
                    activeCaptureMode = null,
                    stopReason = null
                ),
                downgradeToStandby = true
            )
        }

        val updatedRevoked = if (state.liveTokenId != null) {
            state.revokedTokenIds + state.liveTokenId
        } else {
            state.revokedTokenIds
        }

        if (state.liveTokenId != null && !projectionStillAlive) {
            return StandbyTransitionResult.Allowed(
                nextState = StandbyPolicyState(
                    phase = StandbyPhase.NEEDS_REAUTH,
                    liveTokenId = null,
                    revokedTokenIds = updatedRevoked,
                    returnToStandbyOnStop = false,
                    activeCaptureMode = null,
                    stopReason = REASON_PROJECTION_STOPPED
                ),
                downgradeToStandby = false
            )
        }

        return StandbyTransitionResult.Allowed(
            nextState = StandbyPolicyState(
                phase = StandbyPhase.IDLE,
                liveTokenId = null,
                revokedTokenIds = updatedRevoked,
                returnToStandbyOnStop = false,
                activeCaptureMode = null,
                stopReason = null
            ),
            downgradeToStandby = false
        )
    }

    fun exitStandby(
        state: StandbyPolicyState,
        reason: String = REASON_USER_EXITED_STANDBY
    ): StandbyTransitionResult {
        if (state.phase == StandbyPhase.RECORDING) {
            return StandbyTransitionResult.Rejected(state, REJECT_CANNOT_EXIT_STANDBY_WHILE_RECORDING)
        }
        if (state.phase != StandbyPhase.STANDBY_ACTIVE) {
            return StandbyTransitionResult.Rejected(state, REJECT_NOT_IN_STANDBY)
        }
        val updatedRevoked = if (state.liveTokenId != null) {
            state.revokedTokenIds + state.liveTokenId
        } else {
            state.revokedTokenIds
        }
        return StandbyTransitionResult.Allowed(
            nextState = StandbyPolicyState(
                phase = StandbyPhase.IDLE,
                liveTokenId = null,
                revokedTokenIds = updatedRevoked,
                returnToStandbyOnStop = false,
                activeCaptureMode = null,
                stopReason = reason
            )
        )
    }

    fun onProjectionStopped(
        state: StandbyPolicyState,
        reason: String = REASON_PROJECTION_STOPPED
    ): StandbyTransitionResult {
        val updatedRevoked = if (state.liveTokenId != null) {
            state.revokedTokenIds + state.liveTokenId
        } else {
            state.revokedTokenIds
        }
        return StandbyTransitionResult.Allowed(
            nextState = StandbyPolicyState(
                phase = StandbyPhase.NEEDS_REAUTH,
                liveTokenId = null,
                revokedTokenIds = updatedRevoked,
                returnToStandbyOnStop = false,
                activeCaptureMode = null,
                stopReason = reason
            )
        )
    }

    /**
     * Reboot or process death ALWAYS starts cleanly in [StandbyPhase.IDLE];
     * standby is NEVER automatically restarted without fresh interactive user consent.
     */
    fun onProcessRestartedOrBoot(): StandbyPolicyState = StandbyPolicyState(phase = StandbyPhase.IDLE)
}

/**
 * Process-local session controller exposing live capture & Route D standby state,
 * start/stop/standby intent helpers, and a completion callback for [DiagnosticCaptureService].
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

    fun isStandbyActive(): Boolean = _liveState.value.standbyActive

    fun hasLiveProjection(): Boolean = _liveState.value.projectionActive

    fun createEnterStandbyIntent(
        context: Context,
        projectionResultCode: Int,
        projectionResultData: Intent
    ): Intent {
        return Intent(context, DiagnosticCaptureService::class.java).apply {
            action = DiagnosticCaptureService.ACTION_ENTER_STANDBY
            putExtra(DiagnosticCaptureService.EXTRA_PROJECTION_RESULT_CODE, projectionResultCode)
            putExtra(DiagnosticCaptureService.EXTRA_PROJECTION_DATA, projectionResultData)
        }
    }

    fun enterStandby(
        context: Context,
        projectionResultCode: Int,
        projectionResultData: Intent
    ) {
        val intent = createEnterStandbyIntent(
            context = context,
            projectionResultCode = projectionResultCode,
            projectionResultData = projectionResultData
        )
        ContextCompat.startForegroundService(context, intent)
    }

    fun createExitStandbyIntent(
        context: Context,
        reason: String = StandbySessionPolicy.REASON_USER_EXITED_STANDBY
    ): Intent {
        return Intent(context, DiagnosticCaptureService::class.java).apply {
            action = DiagnosticCaptureService.ACTION_EXIT_STANDBY
            putExtra(DiagnosticCaptureService.EXTRA_STANDBY_STOP_REASON, reason)
        }
    }

    fun exitStandby(
        context: Context,
        reason: String = StandbySessionPolicy.REASON_USER_EXITED_STANDBY
    ) {
        if (!isStandbyActive() && !hasLiveProjection()) return
        val intent = createExitStandbyIntent(context, reason)
        runCatching { context.startService(intent) }
    }

    fun createStartIntent(
        context: Context,
        captureMode: CaptureMode,
        projectionResultCode: Int? = null,
        projectionResultData: Intent? = null,
        headsetIsolatedDeclared: Boolean = false,
        remotePeerConfirmedHeardLocal: Boolean = false,
        ruleId: String? = null,
        useVoiceCommunicationExperimental: Boolean = false,
        returnToStandby: Boolean = false,
        explicitConsentConfirmed: Boolean = true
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
            putExtra(DiagnosticCaptureService.EXTRA_RETURN_TO_STANDBY, returnToStandby)
            putExtra(DiagnosticCaptureService.EXTRA_EXPLICIT_CONSENT_CONFIRMED, explicitConsentConfirmed)
        }
    }

    fun createStopIntent(
        context: Context,
        reason: TerminationReason = TerminationReason.USER_STOPPED,
        returnToStandby: Boolean? = null
    ): Intent {
        return Intent(context, DiagnosticCaptureService::class.java).apply {
            action = DiagnosticCaptureService.ACTION_STOP_CAPTURE
            putExtra(DiagnosticCaptureService.EXTRA_TERMINATION_REASON, reason.name)
            if (returnToStandby != null) {
                putExtra(DiagnosticCaptureService.EXTRA_RETURN_TO_STANDBY, returnToStandby)
            }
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
        useVoiceCommunicationExperimental: Boolean = false,
        returnToStandby: Boolean = false,
        explicitConsentConfirmed: Boolean = true
    ) {
        if (!explicitConsentConfirmed) {
            updateState { it.copy(lastError = StandbySessionPolicy.REJECT_CONSENT_REQUIRED) }
            return
        }
        val intent = createStartIntent(
            context = context,
            captureMode = captureMode,
            projectionResultCode = projectionResultCode,
            projectionResultData = projectionResultData,
            headsetIsolatedDeclared = headsetIsolatedDeclared,
            remotePeerConfirmedHeardLocal = remotePeerConfirmedHeardLocal,
            ruleId = ruleId,
            useVoiceCommunicationExperimental = useVoiceCommunicationExperimental,
            returnToStandby = returnToStandby,
            explicitConsentConfirmed = explicitConsentConfirmed
        )
        ContextCompat.startForegroundService(context, intent)
    }

    fun stopCapture(
        context: Context,
        reason: TerminationReason = TerminationReason.USER_STOPPED,
        returnToStandby: Boolean? = null
    ) {
        if (!isRecording()) return
        val intent = createStopIntent(context, reason, returnToStandby)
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
 * Android 14–16 compliant foreground diagnostic capture service (`mediaProjection|microphone`)
 * supporting both direct manual capture (Alpha.1 compatible) and Route D visible zero-capture
 * standby sessions.
 *
 * Strictly enforces:
 * 1. Route D visible zero-capture standby (`ACTION_ENTER_STANDBY`):
 *    - Calls `ServiceCompat.startForeground()` with ONLY `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION`
 *      first (never requests `MICROPHONE` on projection consent return, avoiding Single-App
 *      picker background switch `SecurityException`).
 *    - Acquires `MediaProjection` via `getMediaProjection()` ONLY after `startForeground()`,
 *      and IMMEDIATELY calls `registerCallback()`.
 *    - HARD ZERO-AUDIO-CAPTURE GUARANTEE during standby: NEVER opens `AudioRecord`, NEVER starts
 *      microphone, NEVER buffers/pre-rolls, NEVER creates a `VirtualDisplay`, and NEVER saves or
 *      analyzes any audio.
 *    - Displays ongoing visible notification ("已授權待命（未採集音訊）") with "停止待命" action.
 *    - On `MediaProjection.Callback.onStop()` or `onTimeout()`, immediately releases projection,
 *      ends standby, marks `standbyActive = false, standbyNeedsReauth = true,
 *      standbyStopReason = "PROJECTION_STOPPED"`, never reuses old Intent/token, and never
 *      auto-restarts (`START_NOT_STICKY`).
 * 2. Capture from standby (`ACTION_START_CAPTURE`):
 *    - Reuses the SAME live `MediaProjection` without triggering a second consent prompt.
 *    - Upgrades FGS to include `FOREGROUND_SERVICE_TYPE_MICROPHONE` only when a mic track is
 *      requested from foreground/notification user interaction.
 *    - When stopping with `returnToStandby = true` and a still-live projection, safely stops and
 *      releases all `AudioRecord` instances and downgrades back to `MEDIA_PROJECTION`-only visible
 *      zero-capture standby.
 * 3. Direct manual capture (`MIC_ONLY`, `PLAYBACK_ONLY`, `DUAL_DIAGNOSTIC`):
 *    - 100% backward compatible with Alpha.1 callers.
 *    - For `DUAL_DIAGNOSTIC` with fresh projection consent, starts `MEDIA_PROJECTION` FGS and
 *      acquires `MediaProjection` first, then upgrades to `MICROPHONE`; if Single-App switch
 *      blocks the `MICROPHONE` upgrade from background, gracefully falls back to visible
 *      zero-capture standby and persists an honest failed diagnostic manifest.
 * 4. Independent dual `AudioRecord` tracks (`AudioSource.MIC` default; `AudioPlaybackCapture`
 *    restricted to `MEDIA`/`GAME`/`UNKNOWN` + `excludeUid(myUid)`), `TIMEBASE_MONOTONIC` alignment,
 *    never calls `requestAudioFocus()`, zero PII, atomic `manifest.json` promotion.
 */
class DiagnosticCaptureService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val stateLock = Any()
    private val nextTokenId = AtomicLong(0L)
    private val isRunning = AtomicBoolean(false)
    private val isShuttingDown = AtomicBoolean(false)

    @Volatile
    private var policyState: StandbyPolicyState = StandbySessionPolicy.onProcessRestartedOrBoot()

    @Volatile
    private var liveProjection: LiveProjectionHolder? = null

    @Volatile
    private var activeSession: ActiveSession? = null

    private class LiveProjectionHolder(
        val tokenId: Long,
        val projection: MediaProjection,
        val callback: MediaProjection.Callback
    )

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
        @Volatile var returnToStandbyOnStop: Boolean,
        val reusedStandbyProjection: Boolean,
        val diagnosticsMonitor: AudioDiagnosticsMonitor
    ) {
        val stopRequested = AtomicBoolean(false)
        val terminationReason = AtomicReference<TerminationReason?>(null)
        val events: MutableList<DiagnosticEvent> = Collections.synchronizedList(mutableListOf())

        @Volatile var projectionTokenId: Long? = null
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
            ACTION_ENTER_STANDBY -> handleEnterStandbyIntent(intent)
            ACTION_EXIT_STANDBY -> {
                val reason = intent.getStringExtra(EXTRA_STANDBY_STOP_REASON)
                    ?: StandbySessionPolicy.REASON_USER_EXITED_STANDBY
                handleExitStandby(reason)
            }
            ACTION_START_CAPTURE -> handleStartIntent(intent)
            ACTION_STOP_CAPTURE -> {
                val reasonName = intent.getStringExtra(EXTRA_TERMINATION_REASON)
                val reason = reasonName?.let { runCatching { TerminationReason.valueOf(it) }.getOrNull() }
                    ?: TerminationReason.USER_STOPPED
                if (intent.hasExtra(EXTRA_RETURN_TO_STANDBY)) {
                    val overrideReturn = intent.getBooleanExtra(EXTRA_RETURN_TO_STANDBY, false)
                    activeSession?.returnToStandbyOnStop = overrideReturn
                    synchronized(stateLock) {
                        if (policyState.phase == StandbyPhase.RECORDING) {
                            policyState = policyState.copy(returnToStandbyOnStop = overrideReturn)
                        }
                    }
                }
                requestShutdown(reason)
            }
            ACTION_NOTIFICATION_DISMISSED -> handleNotificationDismissed()
            else -> {
                if (!isRunning.get() && !isStandbyAlive()) {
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
        val detachedProjection = detachLiveProjectionAndMarkNeedsReauth(
            StandbySessionPolicy.REASON_PROJECTION_STOPPED
        )
        releaseProjectionQuietly(detachedProjection)

        val session = activeSession
        if (session != null && isRunning.get()) {
            appendEvent(session, "SERVICE_ON_TIMEOUT", "fgsType=$fgsType")
            requestShutdown(TerminationReason.SERVICE_TIMEOUT)
        } else {
            RecordingSessionController.updateState {
                it.copy(
                    isRecording = false,
                    activeSessionId = null,
                    projectionActive = false,
                    standbyActive = false,
                    standbyNeedsReauth = true,
                    standbyStopReason = StandbySessionPolicy.REASON_PROJECTION_STOPPED,
                    lastError = "SERVICE_TIMEOUT"
                )
            }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        RecordingSessionController.activeFlagUpdater = null
        val session = activeSession
        if (session != null && isRunning.get()) {
            // Best-effort synchronous release if destroyed unexpectedly
            session.stopRequested.set(true)
            session.terminationReason.compareAndSet(null, TerminationReason.UNKNOWN)
            stopAndReleaseAudioRecords(session)
            session.diagnosticsMonitor.stop()
            isRunning.set(false)
        }
        val projectionToRelease = synchronized(stateLock) {
            val holder = liveProjection
            liveProjection = null
            policyState = StandbySessionPolicy.onProcessRestartedOrBoot()
            holder
        }
        releaseProjectionQuietly(projectionToRelease)
        RecordingSessionController.updateState {
            it.copy(
                isRecording = false,
                activeSessionId = null,
                projectionActive = false,
                standbyActive = false
            )
        }
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun handleNotificationDismissed() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val session = activeSession
        if (session != null && isRunning.get() && !isShuttingDown.get()) {
            appendEvent(session, "NOTIFICATION_DISMISSED_REPOSTED", "reposting_ongoing_fgs_notification")
            Log.i(TAG, "event=NOTIFICATION_DISMISSED_REPOSTED sessionId=${session.sessionId}")
            nm.notify(
                NOTIFICATION_ID,
                buildRecordingNotification(session.captureMode, session.returnToStandbyOnStop)
            )
            return
        }
        if (isStandbyAlive()) {
            Log.i(TAG, "event=STANDBY_NOTIFICATION_DISMISSED_REPOSTED")
            nm.notify(NOTIFICATION_ID, buildStandbyNotification())
        }
    }

    /**
     * Route D: enters visible zero-capture standby holding ONLY `FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION`.
     * NEVER requests `MICROPHONE`, NEVER opens `AudioRecord`, NEVER buffers or analyzes audio.
     */
    private fun handleEnterStandbyIntent(intent: Intent) {
        if (isRunning.get() || policyState.phase == StandbyPhase.RECORDING) {
            Log.w(TAG, "event=ENTER_STANDBY_REJECTED reason=${StandbySessionPolicy.REJECT_CANNOT_OVERWRITE_ACTIVE_RECORDING}")
            return
        }

        val projectionResultCode = intent.getIntExtra(EXTRA_PROJECTION_RESULT_CODE, Activity.RESULT_CANCELED)
        val projectionResultData = IntentCompat.getParcelableExtra(intent, EXTRA_PROJECTION_DATA, Intent::class.java)

        // Step 1: ALWAYS enter foreground with MEDIA_PROJECTION ONLY (NEVER MICROPHONE here!).
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildStandbyNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } catch (t: Throwable) {
            val failureCode = "STANDBY_START_FOREGROUND_FAILED_${safeExceptionTag(t)}"
            Log.e(TAG, "event=STANDBY_START_FOREGROUND_FAILED err=${t.javaClass.simpleName}")
            val prev = detachLiveProjectionAndMarkNeedsReauth(StandbySessionPolicy.REASON_PROJECTION_STOPPED)
            releaseProjectionQuietly(prev)
            RecordingSessionController.updateState {
                it.copy(
                    isRecording = false,
                    activeSessionId = null,
                    projectionActive = false,
                    standbyActive = false,
                    standbyNeedsReauth = true,
                    standbyStopReason = StandbySessionPolicy.REASON_PROJECTION_STOPPED,
                    provisionalLevel = VerificationLevel.LEVEL_5_API_REJECTED,
                    lastError = failureCode
                )
            }
            persistStartupFailureManifest(
                captureMode = CaptureMode.PLAYBACK_ONLY,
                failureCode = failureCode,
                terminationReason = TerminationReason.AUDIO_INIT_FAILED,
                eventType = "STANDBY_ENTER_FAILED",
                eventDetail = "code=$failureCode"
            )
            stopSelf()
            return
        }

        // Step 2: Validate single-use consent payload.
        if (projectionResultCode != Activity.RESULT_OK || projectionResultData == null) {
            val failureCode = "PROJECTION_CONSENT_MISSING"
            Log.w(TAG, "event=STANDBY_CONSENT_MISSING")
            if (!isStandbyAlive()) {
                RecordingSessionController.updateState {
                    it.copy(
                        isRecording = false,
                        projectionActive = false,
                        standbyActive = false,
                        standbyNeedsReauth = true,
                        standbyStopReason = StandbySessionPolicy.REASON_PROJECTION_STOPPED,
                        provisionalLevel = VerificationLevel.LEVEL_5_API_REJECTED,
                        lastError = failureCode
                    )
                }
                persistStartupFailureManifest(
                    captureMode = CaptureMode.PLAYBACK_ONLY,
                    failureCode = failureCode,
                    terminationReason = TerminationReason.AUDIO_INIT_FAILED,
                    eventType = "PROJECTION_INIT_FAILED",
                    eventDetail = "code=$failureCode"
                )
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return
        }

        // Release any previous live standby projection cleanly before acquiring the new one.
        val previousProjection = synchronized(stateLock) {
            val old = liveProjection
            liveProjection = null
            old
        }
        releaseProjectionQuietly(previousProjection)

        // Step 3: Acquire MediaProjection AFTER startForeground() and IMMEDIATELY registerCallback().
        val acquired = acquireLiveProjection(projectionResultCode, projectionResultData)
        if (acquired == null) {
            // acquireLiveProjection already logged failure code, updated LiveCaptureState, and persisted failure manifest.
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        // Step 4: Commit STANDBY_ACTIVE transition via StandbySessionPolicy (zero audio capture!).
        val transition = synchronized(stateLock) {
            val result = StandbySessionPolicy.enterStandby(
                state = policyState,
                hasConsent = true,
                projectionReady = true,
                tokenId = acquired.tokenId
            )
            if (result is StandbyTransitionResult.Allowed) {
                policyState = result.nextState
                liveProjection = acquired
            }
            result
        }

        when (transition) {
            is StandbyTransitionResult.Allowed -> {
                Log.i(TAG, "event=STANDBY_ENTERED zeroAudioCapture=true")
                RecordingSessionController.updateState {
                    it.copy(
                        isRecording = false,
                        activeSessionId = null,
                        projectionActive = true,
                        standbyActive = true,
                        standbyNeedsReauth = false,
                        standbyStopReason = null,
                        lastError = null
                    )
                }
            }
            is StandbyTransitionResult.Rejected -> {
                Log.w(TAG, "event=STANDBY_POLICY_REJECTED reason=${transition.reasonCode}")
                releaseProjectionQuietly(acquired)
                RecordingSessionController.updateState {
                    it.copy(
                        isRecording = false,
                        projectionActive = false,
                        standbyActive = false,
                        lastError = transition.reasonCode
                    )
                }
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun handleExitStandby(reason: String) {
        val (transition, projectionToRelease) = synchronized(stateLock) {
            val res = StandbySessionPolicy.exitStandby(policyState, reason)
            if (res is StandbyTransitionResult.Allowed) {
                policyState = res.nextState
                val holder = liveProjection
                liveProjection = null
                res to holder
            } else {
                res to null
            }
        }

        when (transition) {
            is StandbyTransitionResult.Allowed -> {
                releaseProjectionQuietly(projectionToRelease)
                Log.i(TAG, "event=STANDBY_EXITED reason=$reason")
                RecordingSessionController.updateState {
                    it.copy(
                        isRecording = false,
                        activeSessionId = null,
                        projectionActive = false,
                        standbyActive = false,
                        standbyNeedsReauth = false,
                        standbyStopReason = reason
                    )
                }
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            is StandbyTransitionResult.Rejected -> {
                Log.w(TAG, "event=EXIT_STANDBY_REJECTED reason=${transition.reasonCode}")
                if (!isRunning.get() && !isStandbyAlive()) {
                    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
    }

    /**
     * Handles `MediaProjection.Callback.onStop()` from status-bar chip, lockscreen, system revoke,
     * or another projection taking over. Immediately releases projection, ends standby, marks
     * `NEEDS_REAUTH` (`standbyStopReason = "PROJECTION_STOPPED"`), and never reuses the token.
     */
    private fun handleProjectionCallbackStopped(stoppedTokenId: Long) {
        val matchingProjection: LiveProjectionHolder? = synchronized(stateLock) {
            val current = liveProjection
            if (current == null || current.tokenId != stoppedTokenId) {
                null
            } else {
                liveProjection = null
                val res = StandbySessionPolicy.onProjectionStopped(
                    state = policyState,
                    reason = StandbySessionPolicy.REASON_PROJECTION_STOPPED
                )
                if (res is StandbyTransitionResult.Allowed) {
                    policyState = res.nextState
                }
                current
            }
        }
        if (matchingProjection == null) return

        releaseProjectionQuietly(matchingProjection)

        val session = activeSession
        if (session != null && isRunning.get()) {
            appendEvent(session, "PROJECTION_CALLBACK_ON_STOP", "system_or_user_stopped_projection")
            Log.i(TAG, "event=PROJECTION_CALLBACK_ON_STOP sessionId=${session.sessionId}")
            requestShutdown(TerminationReason.PROJECTION_STOPPED)
        } else {
            Log.i(TAG, "event=STANDBY_PROJECTION_CALLBACK_ON_STOP")
            RecordingSessionController.updateState {
                it.copy(
                    isRecording = false,
                    activeSessionId = null,
                    projectionActive = false,
                    standbyActive = false,
                    standbyNeedsReauth = true,
                    standbyStopReason = StandbySessionPolicy.REASON_PROJECTION_STOPPED
                )
            }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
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
        val returnToStandby = intent.getBooleanExtra(EXTRA_RETURN_TO_STANDBY, false)
        val explicitConsentConfirmed = intent.getBooleanExtra(EXTRA_EXPLICIT_CONSENT_CONFIRMED, true)

        val projectionResultCode = intent.getIntExtra(EXTRA_PROJECTION_RESULT_CODE, Activity.RESULT_CANCELED)
        val projectionResultData = IntentCompat.getParcelableExtra(intent, EXTRA_PROJECTION_DATA, Intent::class.java)

        val needsProjection = captureMode == CaptureMode.PLAYBACK_ONLY || captureMode == CaptureMode.DUAL_DIAGNOSTIC
        val needsMic = captureMode == CaptureMode.MIC_ONLY || captureMode == CaptureMode.DUAL_DIAGNOSTIC
        val hasFreshConsent = projectionResultCode == Activity.RESULT_OK && projectionResultData != null

        val existingStandbyHolder = synchronized(stateLock) {
            if (policyState.standbyActive) liveProjection else null
        }

        // Guard 1: Explicit consent required before any capture.
        if (!explicitConsentConfirmed) {
            isRunning.set(false)
            val failCode = StandbySessionPolicy.REJECT_CONSENT_REQUIRED
            Log.w(TAG, "event=START_REJECTED reason=$failCode")
            RecordingSessionController.updateState { it.copy(lastError = failCode) }
            if (existingStandbyHolder == null) {
                stopSelf()
            }
            return
        }

        // Step 1 & Step 2: Foreground service entry / upgrade + MediaProjection acquisition (or live standby reuse).
        var activeHolder: LiveProjectionHolder? = null
        var reusedStandby = false

        if (existingStandbyHolder != null && !hasFreshConsent) {
            // Reusing live standby MediaProjection without showing a second consent dialog!
            activeHolder = existingStandbyHolder
            reusedStandby = true
            val fgsType = foregroundServiceTypeFor(
                captureMode = captureMode,
                preserveLiveProjection = true
            )
            try {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    buildRecordingNotification(captureMode, returnToStandby),
                    fgsType
                )
            } catch (t: Throwable) {
                val failureCode = "START_FOREGROUND_MIC_UPGRADE_FAILED_${safeExceptionTag(t)}"
                Log.e(TAG, "event=STANDBY_MIC_UPGRADE_FAILED mode=${captureMode.name} err=${t.javaClass.simpleName}")
                isRunning.set(false)
                // Preserve live standby projection (zero audio capture!) and report anonymous error.
                runCatching {
                    ServiceCompat.startForeground(
                        this,
                        NOTIFICATION_ID,
                        buildStandbyNotification(),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    )
                }
                RecordingSessionController.updateState {
                    it.copy(
                        isRecording = false,
                        activeSessionId = null,
                        projectionActive = isStandbyAlive(),
                        standbyActive = isStandbyAlive(),
                        provisionalLevel = VerificationLevel.LEVEL_5_API_REJECTED,
                        lastError = failureCode
                    )
                }
                persistStartupFailureManifest(
                    captureMode = captureMode,
                    failureCode = failureCode,
                    terminationReason = TerminationReason.AUDIO_INIT_FAILED,
                    eventType = "STANDBY_MIC_UPGRADE_BLOCKED",
                    eventDetail = "code=$failureCode"
                )
                return
            }
        } else if (needsProjection) {
            // Direct capture with fresh MediaProjection consent (Alpha.1 compatible + Single-App race fix!):
            // First start foreground with MEDIA_PROJECTION ONLY, acquire MediaProjection + registerCallback(),
            // and ONLY THEN upgrade to MICROPHONE if DUAL_DIAGNOSTIC is requested.
            try {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    buildRecordingNotification(captureMode, returnToStandby),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                )
            } catch (t: Throwable) {
                val failureCode = "START_FOREGROUND_FAILED_${safeExceptionTag(t)}"
                Log.e(TAG, "event=START_FOREGROUND_FAILED mode=${captureMode.name} err=${t.javaClass.simpleName}")
                isRunning.set(false)
                RecordingSessionController.updateState {
                    it.copy(
                        isRecording = false,
                        projectionActive = isStandbyAlive(),
                        standbyActive = isStandbyAlive(),
                        provisionalLevel = VerificationLevel.LEVEL_5_API_REJECTED,
                        lastError = failureCode
                    )
                }
                persistStartupFailureManifest(
                    captureMode = captureMode,
                    failureCode = failureCode,
                    terminationReason = TerminationReason.AUDIO_INIT_FAILED,
                    eventType = "PROJECTION_INIT_FAILED",
                    eventDetail = "code=$failureCode"
                )
                if (!isStandbyAlive()) {
                    stopSelf()
                }
                return
            }

            if (!hasFreshConsent) {
                val failCode = if (policyState.standbyNeedsReauth) {
                    StandbySessionPolicy.REJECT_REAUTH_REQUIRED
                } else {
                    "PROJECTION_CONSENT_MISSING"
                }
                Log.w(TAG, "event=PROJECTION_CONSENT_MISSING mode=${captureMode.name}")
                isRunning.set(false)
                RecordingSessionController.updateState {
                    it.copy(
                        isRecording = false,
                        projectionActive = false,
                        standbyActive = false,
                        provisionalLevel = VerificationLevel.LEVEL_5_API_REJECTED,
                        lastError = failCode
                    )
                }
                persistStartupFailureManifest(
                    captureMode = captureMode,
                    failureCode = failCode,
                    terminationReason = TerminationReason.AUDIO_INIT_FAILED,
                    eventType = "PROJECTION_INIT_FAILED",
                    eventDetail = "code=$failCode"
                )
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }

            // Release any prior standby projection before replacing with fresh consent token.
            if (existingStandbyHolder != null) {
                val old = synchronized(stateLock) {
                    val prev = liveProjection
                    liveProjection = null
                    prev
                }
                releaseProjectionQuietly(old)
            }

            val acquired = acquireLiveProjection(projectionResultCode, projectionResultData!!)
            if (acquired == null) {
                isRunning.set(false)
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }
            activeHolder = acquired

            // Upgrade FGS to include MICROPHONE if DUAL_DIAGNOSTIC requires it.
            if (needsMic) {
                val dualFgsType = foregroundServiceTypeFor(captureMode, preserveLiveProjection = true)
                try {
                    ServiceCompat.startForeground(
                        this,
                        NOTIFICATION_ID,
                        buildRecordingNotification(captureMode, returnToStandby),
                        dualFgsType
                    )
                } catch (t: Throwable) {
                    // Single-App MediaProjection background switch race caught!
                    // Keep the freshly authorized live MediaProjection in visible zero-capture standby
                    // instead of crashing or losing the session!
                    val failureCode = "MIC_FGS_BG_BLOCKED_ENTERED_STANDBY"
                    Log.w(
                        TAG,
                        "event=MIC_FGS_BG_BLOCKED_FALLBACK_TO_STANDBY err=${t.javaClass.simpleName}"
                    )
                    val standbyTransition = synchronized(stateLock) {
                        val res = StandbySessionPolicy.enterStandby(
                            state = policyState,
                            hasConsent = true,
                            projectionReady = true,
                            tokenId = acquired.tokenId
                        )
                        if (res is StandbyTransitionResult.Allowed) {
                            policyState = res.nextState
                            liveProjection = acquired
                        }
                        res
                    }
                    isRunning.set(false)
                    if (standbyTransition is StandbyTransitionResult.Allowed) {
                        runCatching {
                            ServiceCompat.startForeground(
                                this,
                                NOTIFICATION_ID,
                                buildStandbyNotification(),
                                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                            )
                        }
                        RecordingSessionController.updateState {
                            it.copy(
                                isRecording = false,
                                activeSessionId = null,
                                captureMode = captureMode,
                                projectionActive = true,
                                standbyActive = true,
                                standbyNeedsReauth = false,
                                standbyStopReason = null,
                                provisionalLevel = VerificationLevel.LEVEL_5_API_REJECTED,
                                lastError = failureCode
                            )
                        }
                        persistStartupFailureManifest(
                            captureMode = captureMode,
                            failureCode = failureCode,
                            terminationReason = TerminationReason.AUDIO_INIT_FAILED,
                            eventType = "STANDBY_MIC_UPGRADE_BLOCKED",
                            eventDetail = "code=$failureCode"
                        )
                    } else {
                        releaseProjectionQuietly(acquired)
                        RecordingSessionController.updateState {
                            it.copy(
                                isRecording = false,
                                projectionActive = false,
                                standbyActive = false,
                                standbyNeedsReauth = true,
                                standbyStopReason = StandbySessionPolicy.REASON_PROJECTION_STOPPED,
                                provisionalLevel = VerificationLevel.LEVEL_5_API_REJECTED,
                                lastError = failureCode
                            )
                        }
                        persistStartupFailureManifest(
                            captureMode = captureMode,
                            failureCode = failureCode,
                            terminationReason = TerminationReason.AUDIO_INIT_FAILED,
                            eventType = "STANDBY_MIC_UPGRADE_BLOCKED",
                            eventDetail = "code=$failureCode"
                        )
                        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                    return
                }
            }
        } else {
            // MIC_ONLY without live standby projection
            val fgsType = foregroundServiceTypeFor(captureMode, preserveLiveProjection = false)
            try {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    buildRecordingNotification(captureMode, returnToStandbyOnStop = false),
                    fgsType
                )
            } catch (t: Throwable) {
                val failureCode = "START_FOREGROUND_FAILED_${safeExceptionTag(t)}"
                Log.e(TAG, "event=START_FOREGROUND_FAILED mode=${captureMode.name} err=${t.javaClass.simpleName}")
                isRunning.set(false)
                RecordingSessionController.updateState {
                    it.copy(
                        isRecording = false,
                        projectionActive = false,
                        standbyActive = false,
                        provisionalLevel = VerificationLevel.LEVEL_5_API_REJECTED,
                        lastError = failureCode
                    )
                }
                persistStartupFailureManifest(
                    captureMode = captureMode,
                    failureCode = failureCode,
                    terminationReason = TerminationReason.AUDIO_INIT_FAILED,
                    eventType = "MIC_INIT_FAILED",
                    eventDetail = "code=$failureCode"
                )
                stopSelf()
                return
            }
        }

        // Verify RECORD_AUDIO permission (required for Mic and AudioPlaybackCapture alike).
        val hasRecordAudio = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasRecordAudio) {
            val failureCode = "PERMISSION_REVOKED:RECORD_AUDIO"
            Log.w(TAG, "event=PERMISSION_REVOKED permission=RECORD_AUDIO")
            isRunning.set(false)
            persistStartupFailureManifest(
                captureMode = captureMode,
                failureCode = failureCode,
                terminationReason = TerminationReason.PERMISSION_REVOKED,
                eventType = "MIC_INIT_FAILED",
                eventDetail = "code=$failureCode"
            )
            if (reusedStandby && activeHolder != null && isStandbyAlive()) {
                runCatching {
                    ServiceCompat.startForeground(
                        this,
                        NOTIFICATION_ID,
                        buildStandbyNotification(),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    )
                }
                RecordingSessionController.updateState {
                    it.copy(
                        isRecording = false,
                        projectionActive = true,
                        standbyActive = true,
                        provisionalLevel = VerificationLevel.LEVEL_5_API_REJECTED,
                        lastError = failureCode
                    )
                }
            } else {
                if (policyState.standbyActive) {
                    detachLiveProjectionAndMarkNeedsReauth(StandbySessionPolicy.REASON_PROJECTION_STOPPED)
                }
                releaseProjectionQuietly(activeHolder)
                RecordingSessionController.updateState {
                    it.copy(
                        isRecording = false,
                        projectionActive = false,
                        standbyActive = false,
                        provisionalLevel = VerificationLevel.LEVEL_5_API_REJECTED,
                        lastError = failureCode
                    )
                }
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            return
        }

        // Commit RECORDING transition via StandbySessionPolicy.
        val effectiveReturnToStandby = returnToStandby && activeHolder != null
        val startTransition = synchronized(stateLock) {
            val freshReady = !reusedStandby && activeHolder != null
            val freshId = if (freshReady) activeHolder?.tokenId else null
            val res = StandbySessionPolicy.startCapture(
                state = policyState,
                captureMode = captureMode,
                hasExplicitConsent = explicitConsentConfirmed,
                freshProjectionReady = freshReady,
                freshTokenId = freshId,
                returnToStandbyOnStop = effectiveReturnToStandby
            )
            if (res is StandbyTransitionResult.Allowed) {
                policyState = res.nextState
                if (activeHolder != null) {
                    liveProjection = activeHolder
                }
            }
            res
        }

        if (startTransition is StandbyTransitionResult.Rejected) {
            Log.w(TAG, "event=START_POLICY_REJECTED reason=${startTransition.reasonCode}")
            isRunning.set(false)
            if (!reusedStandby) {
                releaseProjectionQuietly(activeHolder)
            }
            RecordingSessionController.updateState {
                it.copy(
                    isRecording = false,
                    projectionActive = isStandbyAlive(),
                    standbyActive = isStandbyAlive(),
                    lastError = startTransition.reasonCode
                )
            }
            if (!isStandbyAlive()) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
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
            returnToStandbyOnStop = effectiveReturnToStandby,
            reusedStandbyProjection = reusedStandby,
            diagnosticsMonitor = diagnosticsMonitor
        ).apply {
            projectionTokenId = activeHolder?.tokenId
        }
        activeSession = sessionRef

        RecordingSessionController.activeFlagUpdater = { headset, remoteHeard ->
            if (headset != null) sessionRef.headsetIsolatedDeclared = headset
            if (remoteHeard != null) sessionRef.remotePeerConfirmedHeardLocal = remoteHeard
            publishLiveSnapshot(sessionRef)
        }

        val activeFgsType = foregroundServiceTypeFor(
            captureMode = captureMode,
            preserveLiveProjection = activeHolder != null
        )
        appendEvent(sessionRef, "SESSION_STARTED", "mode=${captureMode.name},fgsType=$activeFgsType")
        if (reusedStandby) {
            appendEvent(sessionRef, "STANDBY_REUSED_FOR_CAPTURE", "mode=${captureMode.name}")
        }
        if (activeHolder != null) {
            appendEvent(sessionRef, "PROJECTION_READY", "callback_registered")
        }
        Log.i(TAG, "event=SESSION_STARTED sessionId=$sessionId mode=${captureMode.name} reusedStandby=$reusedStandby")

        diagnosticsMonitor.start()

        // Guard against projection onStop() firing right before track initialization.
        if (needsProjection) {
            val stillLive = synchronized(stateLock) {
                liveProjection != null && liveProjection?.tokenId == activeHolder?.tokenId
            }
            if (!stillLive || activeHolder == null) {
                sessionRef.playbackApiRejected = true
                sessionRef.apiInitOrStartException = true
                sessionRef.playbackErrorCode = StandbySessionPolicy.REASON_PROJECTION_STOPPED
                sessionRef.failureCode = StandbySessionPolicy.REASON_PROJECTION_STOPPED
                appendEvent(sessionRef, "PROJECTION_CALLBACK_ON_STOP", "stopped_before_track_init")
                requestShutdown(TerminationReason.PROJECTION_STOPPED)
                return
            }
        }

        // Step 3: Initialize independent AudioRecord tracks & WavTrackWriters.
        if (needsMic) {
            initMicTrack(sessionRef, useExperimentalVoiceComm)
        }
        if (needsProjection && activeHolder != null) {
            initPlaybackTrack(sessionRef, activeHolder.projection)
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

    /**
     * Acquires a single-use [MediaProjection] AFTER `startForeground(MEDIA_PROJECTION)` and
     * IMMEDIATELY registers [MediaProjection.Callback]. On failure, records an anonymous failure
     * code into [LiveCaptureState.lastError] and persists a failed diagnostic `manifest.json`.
     */
    private fun acquireLiveProjection(
        resultCode: Int,
        resultData: Intent
    ): LiveProjectionHolder? {
        return try {
            val projectionManager = getSystemService(MediaProjectionManager::class.java)
            val projection = projectionManager?.getMediaProjection(resultCode, resultData)
            if (projection == null) {
                val failureCode = "GET_MEDIA_PROJECTION_NULL"
                Log.e(TAG, "event=PROJECTION_INIT_FAILED reason=$failureCode")
                detachLiveProjectionAndMarkNeedsReauth(StandbySessionPolicy.REASON_PROJECTION_STOPPED)
                RecordingSessionController.updateState {
                    it.copy(
                        isRecording = false,
                        projectionActive = false,
                        standbyActive = false,
                        standbyNeedsReauth = true,
                        standbyStopReason = StandbySessionPolicy.REASON_PROJECTION_STOPPED,
                        provisionalLevel = VerificationLevel.LEVEL_5_API_REJECTED,
                        lastError = failureCode
                    )
                }
                persistStartupFailureManifest(
                    captureMode = CaptureMode.PLAYBACK_ONLY,
                    failureCode = failureCode,
                    terminationReason = TerminationReason.AUDIO_INIT_FAILED,
                    eventType = "PROJECTION_INIT_FAILED",
                    eventDetail = "code=$failureCode"
                )
                return null
            }
            val tokenId = nextTokenId.incrementAndGet()
            val callback = object : MediaProjection.Callback() {
                override fun onStop() {
                    handleProjectionCallbackStopped(tokenId)
                }
            }
            // Mandatory on Android 14+: registerCallback immediately before creating capture session.
            projection.registerCallback(callback, mainHandler)
            LiveProjectionHolder(
                tokenId = tokenId,
                projection = projection,
                callback = callback
            )
        } catch (t: Throwable) {
            val failureCode = "PROJECTION_EXCEPTION_${safeExceptionTag(t)}"
            Log.e(TAG, "event=PROJECTION_INIT_EXCEPTION err=${t.javaClass.simpleName}")
            detachLiveProjectionAndMarkNeedsReauth(StandbySessionPolicy.REASON_PROJECTION_STOPPED)
            RecordingSessionController.updateState {
                it.copy(
                    isRecording = false,
                    projectionActive = false,
                    standbyActive = false,
                    standbyNeedsReauth = true,
                    standbyStopReason = StandbySessionPolicy.REASON_PROJECTION_STOPPED,
                    provisionalLevel = VerificationLevel.LEVEL_5_API_REJECTED,
                    lastError = failureCode
                )
            }
            persistStartupFailureManifest(
                captureMode = CaptureMode.PLAYBACK_ONLY,
                failureCode = failureCode,
                terminationReason = TerminationReason.AUDIO_INIT_FAILED,
                eventType = "PROJECTION_INIT_EXCEPTION",
                eventDetail = "code=$failureCode"
            )
            null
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
                    .setContext(this)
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
                lastExceptionName = safeExceptionTag(t)
            }
        }

        if (createdRecord == null) {
            session.micApiRejected = true
            session.apiInitOrStartException = true
            session.micErrorCode = lastExceptionName?.let { "MIC_INIT_EX_$it" } ?: "MIC_STATE_UNINITIALIZED"
            session.failureCode = session.failureCode ?: session.micErrorCode
            appendEvent(session, "MIC_INIT_FAILED", "code=${session.micErrorCode ?: "MIC_STATE_UNINITIALIZED"}")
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
                appendEvent(session, "MIC_WRITER_OPEN_FAILED", "code=${openResult.errorCode}")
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
            "source=$sourceLabel,rate=$actualRate,ch=$actualChannels"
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
            session.playbackErrorCode = "PLAYBACK_CONFIG_EX_${safeExceptionTag(t)}"
            session.failureCode = session.failureCode ?: session.playbackErrorCode
            appendEvent(session, "PLAYBACK_CONFIG_FAILED", "code=${session.playbackErrorCode}")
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
                    .setContext(this)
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
                lastExceptionName = safeExceptionTag(t)
            }
        }

        if (createdRecord == null) {
            session.playbackApiRejected = true
            session.apiInitOrStartException = true
            session.playbackErrorCode = lastExceptionName?.let { "PLAYBACK_INIT_EX_$it" }
                ?: "PLAYBACK_STATE_UNINITIALIZED"
            session.failureCode = session.failureCode ?: session.playbackErrorCode
            appendEvent(
                session,
                "PLAYBACK_INIT_FAILED",
                "code=${session.playbackErrorCode ?: "PLAYBACK_STATE_UNINITIALIZED"}"
            )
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
                appendEvent(session, "PLAYBACK_WRITER_OPEN_FAILED", "code=${openResult.errorCode}")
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
            appendEvent(session, "${track.trackId.name}_START_EXCEPTION", "code=START_EX_${safeExceptionTag(t)}")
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
                    track.readErrorCode = "READ_EX_${safeExceptionTag(t)}"
                    appendEvent(session, "${track.trackId.name}_READ_EXCEPTION", "code=${track.readErrorCode}")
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
        val hasLiveProj = synchronized(stateLock) {
            liveProjection != null && liveProjection?.tokenId == session.projectionTokenId
        }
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
                projectionActive = hasLiveProj && !session.stopRequested.get(),
                standbyActive = false,
                standbyNeedsReauth = false,
                standbyStopReason = null
            )
        }
    }

    private fun requestShutdown(reason: TerminationReason) {
        val session = activeSession
        if (session == null) {
            if (!isStandbyAlive()) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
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

        // Stop hardware AudioRecords first to unblock READ_BLOCKING loops
        stopAudioRecordsOnly(session)

        withTimeoutOrNull(CAPTURE_JOIN_TIMEOUT_MS) {
            session.micTrack?.captureJob?.join()
            session.playbackTrack?.captureJob?.join()
        }

        // Always stop and release BOTH AudioRecords and passive diagnostics monitor (zero audio capture!)
        stopAndReleaseAudioRecords(session)
        val finalDiag = session.diagnosticsMonitor.snapshot.value
        session.diagnosticsMonitor.stop()

        // Decide via StandbySessionPolicy whether to downgrade cleanly to zero-capture standby
        // or release the MediaProjection and stop the service.
        var projectionToRelease: LiveProjectionHolder? = null
        val (returnToStandbyNow, nextPolicyState) = synchronized(stateLock) {
            val currentLive = liveProjection
            val projAlive = currentLive != null && currentLive.tokenId == session.projectionTokenId
            if (policyState.phase == StandbyPhase.RECORDING) {
                val res = StandbySessionPolicy.stopCapture(
                    state = policyState,
                    reason = finalReason,
                    projectionStillAlive = projAlive
                )
                if (res is StandbyTransitionResult.Allowed) {
                    policyState = res.nextState
                    if (!res.downgradeToStandby) {
                        projectionToRelease = currentLive
                        liveProjection = null
                    }
                    res.downgradeToStandby to res.nextState
                } else {
                    projectionToRelease = currentLive
                    liveProjection = null
                    false to policyState
                }
            } else {
                // Already transitioned (e.g., onProjectionStopped fired while recording)
                if (policyState.phase != StandbyPhase.STANDBY_ACTIVE) {
                    projectionToRelease = currentLive
                    liveProjection = null
                }
                false to policyState
            }
        }

        if (returnToStandbyNow) {
            appendEvent(session, "STANDBY_RETURNED_AFTER_CAPTURE", "zero_audio_capture_restored")
        } else {
            releaseProjectionQuietly(projectionToRelease)
        }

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

        persistManifestAndPromoteDir(session.inProgressDir, session.finalDir, manifest)

        Log.i(
            TAG,
            "event=SESSION_FINISHED sessionId=${session.sessionId} fileStatus=${overallFileStatus.wireName} level=${finalVerificationLevel.wireName} reason=${finalReason.wireName} returnToStandby=$returnToStandbyNow"
        )

        val needsReauth = nextPolicyState.standbyNeedsReauth
        val stopReason = if (needsReauth) {
            StandbySessionPolicy.REASON_PROJECTION_STOPPED
        } else {
            nextPolicyState.stopReason
        }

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
                projectionActive = returnToStandbyNow,
                standbyActive = returnToStandbyNow,
                standbyNeedsReauth = needsReauth,
                standbyStopReason = stopReason
            )
        }

        RecordingSessionController.notifySessionFinished(manifest)

        activeSession = null
        isRunning.set(false)
        isShuttingDown.set(false)

        mainHandler.post {
            if (returnToStandbyNow && isStandbyAlive()) {
                try {
                    // Downgrade FGS cleanly to MEDIA_PROJECTION ONLY with visible zero-capture standby notification.
                    ServiceCompat.startForeground(
                        this@DiagnosticCaptureService,
                        NOTIFICATION_ID,
                        buildStandbyNotification(),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    )
                } catch (t: Throwable) {
                    Log.e(TAG, "event=STANDBY_DOWNGRADE_FAILED err=${t.javaClass.simpleName}")
                    val detached = detachLiveProjectionAndMarkNeedsReauth(
                        StandbySessionPolicy.REASON_PROJECTION_STOPPED
                    )
                    releaseProjectionQuietly(detached)
                    RecordingSessionController.updateState {
                        it.copy(
                            projectionActive = false,
                            standbyActive = false,
                            standbyNeedsReauth = true,
                            standbyStopReason = StandbySessionPolicy.REASON_PROJECTION_STOPPED,
                            lastError = "STANDBY_DOWNGRADE_FAILED_${safeExceptionTag(t)}"
                        )
                    }
                    ServiceCompat.stopForeground(
                        this@DiagnosticCaptureService,
                        ServiceCompat.STOP_FOREGROUND_REMOVE
                    )
                    stopSelf()
                }
            } else {
                ServiceCompat.stopForeground(
                    this@DiagnosticCaptureService,
                    ServiceCompat.STOP_FOREGROUND_REMOVE
                )
                stopSelf()
            }
        }
    }

    /**
     * Persists an honest failed `manifest.json` when startup (`startForeground` / `getMediaProjection` /
     * permission check / `MICROPHONE` upgrade) fails, so users and anonymous diagnostic exports
     * always see the real failure code instead of a silent disappearance or fake success.
     */
    private fun persistStartupFailureManifest(
        captureMode: CaptureMode,
        failureCode: String,
        terminationReason: TerminationReason,
        eventType: String,
        eventDetail: String
    ) {
        val sessionId = UUID.randomUUID().toString()
        val nowInstant = Instant.now()
        val timestampUtc = nowInstant.toString()
        val displayTitle = "${captureMode.labelZhTw} 啟動失敗 ${DISPLAY_TIME_FORMATTER.format(nowInstant)}"

        val tracks = buildList {
            if (captureMode == CaptureMode.MIC_ONLY || captureMode == CaptureMode.DUAL_DIAGNOSTIC) {
                add(
                    TrackManifest(
                        id = TrackId.MIC,
                        fileName = null,
                        source = "MIC",
                        sampleRateHz = 0,
                        channels = 0,
                        fileStatus = RecordingFileStatus.FAILED,
                        signalStatus = TrackSignalStatus.API_REJECTED,
                        errorCode = failureCode
                    )
                )
            }
            if (captureMode == CaptureMode.PLAYBACK_ONLY || captureMode == CaptureMode.DUAL_DIAGNOSTIC) {
                add(
                    TrackManifest(
                        id = TrackId.PLAYBACK,
                        fileName = null,
                        source = "AUDIO_PLAYBACK_CAPTURE(MEDIA|GAME|UNKNOWN)",
                        sampleRateHz = 0,
                        channels = 0,
                        fileStatus = RecordingFileStatus.FAILED,
                        signalStatus = TrackSignalStatus.API_REJECTED,
                        errorCode = failureCode
                    )
                )
            }
        }

        val manifest = RecordingSessionManifest(
            schemaVersion = 2,
            sessionId = sessionId,
            displayTitle = displayTitle,
            appVersion = BuildConfig.VERSION_NAME,
            buildType = BuildConfig.BUILD_TYPE,
            captureMode = captureMode,
            fileStatus = RecordingFileStatus.FAILED,
            verificationLevel = VerificationLevel.LEVEL_5_API_REJECTED,
            terminationReason = terminationReason,
            startedAtUtc = timestampUtc,
            endedAtUtc = timestampUtc,
            durationMs = 0L,
            failureCode = failureCode,
            tracks = tracks,
            events = listOf(
                DiagnosticEvent(
                    elapsedMs = 0L,
                    eventType = eventType,
                    detail = eventDetail
                )
            )
        )

        val recordingsRoot = File(noBackupFilesDir, RECORDINGS_DIR_NAME)
        val inProgressDir = File(recordingsRoot, "$IN_PROGRESS_PREFIX$sessionId")
        val finalDir = File(recordingsRoot, sessionId)
        persistManifestAndPromoteDir(inProgressDir, finalDir, manifest)
        RecordingSessionController.notifySessionFinished(manifest)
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
        inProgressDir: File,
        finalDir: File,
        manifest: RecordingSessionManifest
    ) {
        try {
            if (!inProgressDir.exists()) {
                inProgressDir.mkdirs()
            }
            val tmpManifest = File(inProgressDir, "manifest.json.tmp")
            val finalManifestInStage = File(inProgressDir, MANIFEST_FILE_NAME)
            val jsonBytes = serializeManifestJson(manifest).toString(2).toByteArray(StandardCharsets.UTF_8)

            FileOutputStream(tmpManifest).use { fos ->
                fos.write(jsonBytes)
                fos.flush()
                fos.fd.sync()
            }
            atomicMoveFile(tmpManifest, finalManifestInStage)
            atomicMoveFile(inProgressDir, finalDir)
        } catch (ioe: IOException) {
            Log.e(TAG, "event=MANIFEST_PERSIST_FAILED sessionId=${manifest.sessionId} err=${ioe.javaClass.simpleName}")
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

    private fun stopAndReleaseAudioRecords(session: ActiveSession) {
        listOfNotNull(session.micTrack, session.playbackTrack).forEach { track ->
            runCatching {
                if (track.audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    track.audioRecord.stop()
                }
            }
            runCatching { track.audioRecord.release() }
        }
    }

    private fun detachLiveProjectionAndMarkNeedsReauth(reason: String): LiveProjectionHolder? {
        return synchronized(stateLock) {
            val holder = liveProjection
            liveProjection = null
            val res = StandbySessionPolicy.onProjectionStopped(policyState, reason)
            if (res is StandbyTransitionResult.Allowed) {
                policyState = res.nextState
            }
            holder
        }
    }

    private fun releaseProjectionQuietly(holder: LiveProjectionHolder?) {
        if (holder == null) return
        runCatching { holder.projection.unregisterCallback(holder.callback) }
        runCatching { holder.projection.stop() }
    }

    private fun isStandbyAlive(): Boolean = synchronized(stateLock) {
        policyState.standbyActive && liveProjection != null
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

    private fun foregroundServiceTypeFor(
        captureMode: CaptureMode,
        preserveLiveProjection: Boolean = false
    ): Int = when (captureMode) {
        CaptureMode.MIC_ONLY -> {
            if (preserveLiveProjection) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
        }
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
     * Builds the Route D visible zero-capture standby notification:
     * - Clearly displays "已授權待命（未採集音訊）"
     * - Explicitly states zero audio capture (no mic, no pre-roll)
     * - Tapping opens foreground confirmation in [MainActivity]
     * - Provides one-tap "停止待命" action (`ACTION_EXIT_STANDBY`)
     * - Uses `FOREGROUND_SERVICE_IMMEDIATE`, `setDeleteIntent()` reposting, NEVER `CallStyle`, zero PII.
     */
    private fun buildStandbyNotification(): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPENED_FROM_STANDBY_NOTIFICATION, true)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            REQ_CODE_OPEN_APP_STANDBY,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val exitStandbyPendingIntent = PendingIntent.getService(
            this,
            REQ_CODE_EXIT_STANDBY_ACTION,
            RecordingSessionController.createExitStandbyIntent(
                this,
                StandbySessionPolicy.REASON_USER_EXITED_STANDBY
            ),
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

        val contentText = "未開啟麥克風、無預錄、未採集任何音訊。點擊開啟前景確認開始，或按「停止待命」結束。"

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("已授權待命（未採集音訊）")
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
                android.R.drawable.ic_menu_close_clear_cancel,
                "停止待命",
                exitStandbyPendingIntent
            )
            .build()
    }

    /**
     * Builds the ongoing foreground recording notification:
     * - Uses `FOREGROUND_SERVICE_IMMEDIATE` (no 10s deferral).
     * - NEVER spoofs `CallStyle`.
     * - Explicitly states "未驗證雙向原始音訊" and contains ZERO PII (no contact names).
     * - Provides a one-tap "立即停止" PendingIntent action.
     * - Registers `setDeleteIntent()` so swiping away on Android 14+ immediately reposts the notice.
     */
    private fun buildRecordingNotification(
        captureMode: CaptureMode,
        returnToStandbyOnStop: Boolean = false
    ): Notification {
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
            RecordingSessionController.createStopIntent(
                context = this,
                reason = TerminationReason.USER_STOPPED,
                returnToStandby = returnToStandbyOnStop
            ),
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

        val suffix = if (returnToStandbyOnStop) {
            "停止後將回到未採集音訊之可見待命。"
        } else {
            "點擊「立即停止」可隨時結束。"
        }
        val contentText = "模式：${captureMode.labelZhTw}｜未驗證雙向原始音訊，$suffix"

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

    private fun safeExceptionTag(t: Throwable): String {
        val raw = t.javaClass.simpleName
        return raw.filter { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' }
            .ifBlank { "Throwable" }
            .take(40)
    }

    companion object {
        private const val TAG = "YuaCaptureService"

        const val ACTION_ENTER_STANDBY = "com.hmy0901.yuacallrecorder.action.ENTER_STANDBY"
        const val ACTION_EXIT_STANDBY = "com.hmy0901.yuacallrecorder.action.EXIT_STANDBY"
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
        const val EXTRA_RETURN_TO_STANDBY = "extra_return_to_standby"
        const val EXTRA_EXPLICIT_CONSENT_CONFIRMED = "extra_explicit_consent_confirmed"
        const val EXTRA_STANDBY_STOP_REASON = "extra_standby_stop_reason"
        const val EXTRA_OPENED_FROM_STANDBY_NOTIFICATION = "extra_opened_from_standby_notification"

        const val NOTIFICATION_CHANNEL_ID = "yua_recording_status"
        const val NOTIFICATION_ID = 1001

        const val RECORDINGS_DIR_NAME = "recordings"
        const val IN_PROGRESS_PREFIX = ".inprogress-"
        const val MANIFEST_FILE_NAME = "manifest.json"

        private const val REQ_CODE_OPEN_APP = 2001
        private const val REQ_CODE_STOP_ACTION = 2002
        private const val REQ_CODE_DISMISSED = 2003
        private const val REQ_CODE_OPEN_APP_STANDBY = 2004
        private const val REQ_CODE_EXIT_STANDBY_ACTION = 2005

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
