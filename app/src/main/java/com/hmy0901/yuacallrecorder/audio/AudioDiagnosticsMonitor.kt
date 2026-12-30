package com.hmy0901.yuacallrecorder.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioRecordingConfiguration
import android.os.Handler
import android.os.HandlerThread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Passive, 100%-public-API audio environment diagnostics monitor (API 31–36).
 *
 * Design guarantees:
 * - Strictly passive: NEVER calls [AudioManager.requestAudioFocus].
 * - Zero deprecated APIs: NEVER calls API-36-deprecated
 *   [AudioPlaybackConfiguration.getAudioDeviceInfo] or deprecated [AudioManager.isSpeakerphoneOn].
 * - Zero PII: only numeric enums, session IDs, and aggregate counts are recorded.
 *
 * Platform anonymization caveat (AOSP `AudioService` / `AudioPlaybackConfiguration` /
 * `AudioRecordingConfiguration`):
 * For non-privileged third-party apps, Android strips caller UID, PID, and playerType from
 * [AudioPlaybackConfiguration] and [AudioRecordingConfiguration], and maps
 * `ALLOW_CAPTURE_BY_SYSTEM` to `ALLOW_CAPTURE_BY_NONE`. Therefore, playback/recording
 * configuration callbacks are strictly **auxiliary diagnostic evidence** and MUST NOT be used
 * to attribute a stream solely to LINE or to store any PII.
 */
class AudioDiagnosticsMonitor(
    context: Context,
    private val onDiagnosticEvent: ((eventType: String, detail: String) -> Unit)? = null,
    private val onOwnClientSilencedObserved: ((Boolean) -> Unit)? = null
) {
    private val audioManager: AudioManager =
        context.applicationContext.getSystemService(AudioManager::class.java)
            ?: throw IllegalStateException("AudioManager system service unavailable")

    private val started = AtomicBoolean(false)
    private val trackedAudioSessionId = AtomicReference<Int?>(null)

    private var handlerThread: HandlerThread? = null
    private var callbackHandler: Handler? = null

    private var modeListener: AudioManager.OnModeChangedListener? = null
    private var commDeviceListener: AudioManager.OnCommunicationDeviceChangedListener? = null
    private var playbackCallback: AudioManager.AudioPlaybackCallback? = null
    private var recordingCallback: AudioManager.AudioRecordingCallback? = null

    data class Snapshot(
        val audioMode: Int = AudioManager.MODE_NORMAL,
        val communicationDeviceType: Int? = null,
        val activePlaybackCount: Int = 0,
        val activePlaybackUsages: List<Int> = emptyList(),
        val activePlaybackCapturePolicies: List<Int> = emptyList(),
        val activeRecordingCount: Int = 0,
        val anyClientSilenced: Boolean = false,
        val ownSessionClientSilenced: Boolean? = null
    )

    private val _snapshot = MutableStateFlow(Snapshot())
    val snapshot: StateFlow<Snapshot> = _snapshot.asStateFlow()

    /**
     * Associates our own [android.media.AudioRecord.getAudioSessionId] so [AudioRecordingCallback]
     * can report whether our capture session is being silenced by Android's concurrent input
     * arbitration (`isClientSilenced()`).
     */
    fun setTrackedAudioSessionId(sessionId: Int?) {
        trackedAudioSessionId.set(sessionId)
        if (sessionId != null) {
            queryOwnClientSilenced(sessionId)?.let { silenced ->
                _snapshot.update { it.copy(ownSessionClientSilenced = silenced) }
                onOwnClientSilencedObserved?.invoke(silenced)
            }
        }
    }

    /**
     * Passively inspects current [AudioManager.getActiveRecordingConfigurations] for our
     * own [audioSessionId]. Returns null if no matching active configuration is visible.
     */
    fun queryOwnClientSilenced(audioSessionId: Int): Boolean? {
        return try {
            val configs = audioManager.activeRecordingConfigurations
            val match = configs.firstOrNull { it.clientAudioSessionId == audioSessionId }
            match?.isClientSilenced
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Starts passive monitoring across all four Android AudioManager diagnostic listeners.
     * Safe to call multiple times (idempotent).
     */
    fun start() {
        if (!started.compareAndSet(false, true)) return

        val thread = HandlerThread("yua-audio-diagnostics").apply { start() }
        val handler = Handler(thread.looper)
        val executor = Executor { command -> handler.post(command) }
        handlerThread = thread
        callbackHandler = handler

        // Capture initial passive snapshot immediately so mode & route are known even if unchanged.
        val initialMode = runCatching { audioManager.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        val initialDeviceType = runCatching { audioManager.communicationDevice?.type }.getOrNull()
        val initialPlaybacks = runCatching { audioManager.activePlaybackConfigurations }.getOrDefault(emptyList())
        val initialRecordings = runCatching { audioManager.activeRecordingConfigurations }.getOrDefault(emptyList())

        applyInitialSnapshot(initialMode, initialDeviceType, initialPlaybacks, initialRecordings)

        // 1. Audio mode changes (API 31+)
        val modeChanged = AudioManager.OnModeChangedListener { mode ->
            _snapshot.update { it.copy(audioMode = mode) }
            onDiagnosticEvent?.invoke(
                "AUDIO_MODE_CHANGED",
                "mode=$mode(${audioModeName(mode)})"
            )
        }
        modeListener = modeChanged
        runCatching { audioManager.addOnModeChangedListener(executor, modeChanged) }

        // 2. Communication routing device changes (API 31+; replaces deprecated isSpeakerphoneOn)
        val commDeviceChanged = AudioManager.OnCommunicationDeviceChangedListener { device ->
            val deviceType = device?.type
            _snapshot.update { it.copy(communicationDeviceType = deviceType) }
            onDiagnosticEvent?.invoke(
                "COMM_DEVICE_CHANGED",
                "deviceType=${deviceType ?: -1}(${deviceTypeName(deviceType)})"
            )
        }
        commDeviceListener = commDeviceChanged
        runCatching { audioManager.addOnCommunicationDeviceChangedListener(executor, commDeviceChanged) }

        // 3. Playback configurations (anonymized auxiliary evidence; never calls deprecated getAudioDeviceInfo())
        val pbCallback = object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
                handlePlaybackConfigs(configs.orEmpty(), emitEvent = true)
            }
        }
        playbackCallback = pbCallback
        runCatching { audioManager.registerAudioPlaybackCallback(pbCallback, handler) }

        // 4. Recording configurations (anonymized auxiliary evidence + own session isClientSilenced check)
        val recCallback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>?) {
                handleRecordingConfigs(configs.orEmpty(), emitEvent = true)
            }
        }
        recordingCallback = recCallback
        runCatching { audioManager.registerAudioRecordingCallback(recCallback, handler) }
    }

    /**
     * Unregisters all passive listeners and releases the background callback thread.
     * Safe to call multiple times (idempotent).
     */
    fun stop() {
        if (!started.compareAndSet(true, false)) return

        modeListener?.let { listener ->
            runCatching { audioManager.removeOnModeChangedListener(listener) }
        }
        modeListener = null

        commDeviceListener?.let { listener ->
            runCatching { audioManager.removeOnCommunicationDeviceChangedListener(listener) }
        }
        commDeviceListener = null

        playbackCallback?.let { cb ->
            runCatching { audioManager.unregisterAudioPlaybackCallback(cb) }
        }
        playbackCallback = null

        recordingCallback?.let { cb ->
            runCatching { audioManager.unregisterAudioRecordingCallback(cb) }
        }
        recordingCallback = null

        callbackHandler?.removeCallbacksAndMessages(null)
        callbackHandler = null

        handlerThread?.quitSafely()
        handlerThread = null
    }

    private fun applyInitialSnapshot(
        mode: Int,
        deviceType: Int?,
        playbacks: List<AudioPlaybackConfiguration>,
        recordings: List<AudioRecordingConfiguration>
    ) {
        val pbUsages = playbacks.mapNotNull { runCatching { it.audioAttributes.usage }.getOrNull() }.distinct()
        val pbPolicies = playbacks.mapNotNull { runCatching { it.audioAttributes.allowedCapturePolicy }.getOrNull() }.distinct()
        val anySilenced = recordings.any { runCatching { it.isClientSilenced }.getOrDefault(false) }
        val trackedId = trackedAudioSessionId.get()
        val ownSilenced = trackedId?.let { id ->
            recordings.firstOrNull { it.clientAudioSessionId == id }?.isClientSilenced
        }

        _snapshot.value = Snapshot(
            audioMode = mode,
            communicationDeviceType = deviceType,
            activePlaybackCount = playbacks.size,
            activePlaybackUsages = pbUsages,
            activePlaybackCapturePolicies = pbPolicies,
            activeRecordingCount = recordings.size,
            anyClientSilenced = anySilenced,
            ownSessionClientSilenced = ownSilenced
        )

        if (ownSilenced != null) {
            onOwnClientSilencedObserved?.invoke(ownSilenced)
        }

        onDiagnosticEvent?.invoke(
            "AUDIO_DIAG_INIT",
            "mode=$mode(${audioModeName(mode)}),deviceType=${deviceType ?: -1}(${deviceTypeName(deviceType)}),pbCount=${playbacks.size},recCount=${recordings.size}"
        )
    }

    private fun handlePlaybackConfigs(
        configs: List<AudioPlaybackConfiguration>,
        emitEvent: Boolean
    ) {
        // NOTE: AudioPlaybackConfiguration is anonymized by Android for non-privileged apps:
        // UID/PID/playerType are stripped, and ALLOW_CAPTURE_BY_SYSTEM is mapped to ALLOW_CAPTURE_BY_NONE.
        // We intentionally do NOT call API-36-deprecated getAudioDeviceInfo().
        val usages = configs.mapNotNull { runCatching { it.audioAttributes.usage }.getOrNull() }.distinct()
        val policies = configs.mapNotNull { runCatching { it.audioAttributes.allowedCapturePolicy }.getOrNull() }.distinct()

        _snapshot.update {
            it.copy(
                activePlaybackCount = configs.size,
                activePlaybackUsages = usages,
                activePlaybackCapturePolicies = policies
            )
        }

        if (emitEvent) {
            onDiagnosticEvent?.invoke(
                "PLAYBACK_CONFIG_CHANGED",
                "count=${configs.size},usages=$usages,policies=$policies"
            )
        }
    }

    private fun handleRecordingConfigs(
        configs: List<AudioRecordingConfiguration>,
        emitEvent: Boolean
    ) {
        // NOTE: AudioRecordingConfiguration is anonymized by Android for non-privileged apps;
        // used strictly as auxiliary diagnostic evidence and to detect own isClientSilenced().
        val anySilenced = configs.any { runCatching { it.isClientSilenced }.getOrDefault(false) }
        val trackedId = trackedAudioSessionId.get()
        val ownSilenced = trackedId?.let { id ->
            configs.firstOrNull { it.clientAudioSessionId == id }?.isClientSilenced
        }

        _snapshot.update {
            it.copy(
                activeRecordingCount = configs.size,
                anyClientSilenced = anySilenced,
                ownSessionClientSilenced = ownSilenced ?: it.ownSessionClientSilenced
            )
        }

        if (ownSilenced != null) {
            onOwnClientSilencedObserved?.invoke(ownSilenced)
        }

        if (emitEvent) {
            onDiagnosticEvent?.invoke(
                "RECORDING_CONFIG_CHANGED",
                "count=${configs.size},anySilenced=$anySilenced,ownSilenced=${ownSilenced ?: "unknown"}"
            )
        }
    }

    companion object {
        @SuppressLint("InlinedApi")
        fun audioModeName(mode: Int): String = when (mode) {
            AudioManager.MODE_NORMAL -> "MODE_NORMAL"
            AudioManager.MODE_RINGTONE -> "MODE_RINGTONE"
            AudioManager.MODE_IN_CALL -> "MODE_IN_CALL"
            AudioManager.MODE_IN_COMMUNICATION -> "MODE_IN_COMMUNICATION"
            AudioManager.MODE_CALL_SCREENING -> "MODE_CALL_SCREENING"
            AudioManager.MODE_CALL_REDIRECT -> "MODE_CALL_REDIRECT"
            AudioManager.MODE_COMMUNICATION_REDIRECT -> "MODE_COMMUNICATION_REDIRECT"
            else -> "MODE_UNKNOWN_$mode"
        }

        fun deviceTypeName(deviceType: Int?): String = when (deviceType) {
            null -> "NONE"
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "TYPE_BUILTIN_EARPIECE"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "TYPE_BUILTIN_SPEAKER"
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> "TYPE_WIRED_HEADSET"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "TYPE_WIRED_HEADPHONES"
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "TYPE_BLUETOOTH_SCO"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "TYPE_BLUETOOTH_A2DP"
            AudioDeviceInfo.TYPE_USB_DEVICE -> "TYPE_USB_DEVICE"
            AudioDeviceInfo.TYPE_USB_HEADSET -> "TYPE_USB_HEADSET"
            AudioDeviceInfo.TYPE_BLE_HEADSET -> "TYPE_BLE_HEADSET"
            AudioDeviceInfo.TYPE_BLE_SPEAKER -> "TYPE_BLE_SPEAKER"
            AudioDeviceInfo.TYPE_HEARING_AID -> "TYPE_HEARING_AID"
            else -> "TYPE_$deviceType"
        }

        fun capturePolicyName(policy: Int): String = when (policy) {
            AudioAttributes.ALLOW_CAPTURE_BY_ALL -> "ALLOW_CAPTURE_BY_ALL"
            AudioAttributes.ALLOW_CAPTURE_BY_SYSTEM -> "ALLOW_CAPTURE_BY_SYSTEM"
            AudioAttributes.ALLOW_CAPTURE_BY_NONE -> "ALLOW_CAPTURE_BY_NONE"
            else -> "POLICY_$policy"
        }
    }
}
