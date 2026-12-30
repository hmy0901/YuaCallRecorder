package com.hmy0901.yuacallrecorder.audio

import com.hmy0901.yuacallrecorder.model.CaptureMode
import com.hmy0901.yuacallrecorder.model.TrackMetrics
import com.hmy0901.yuacallrecorder.model.TrackSignalStatus
import com.hmy0901.yuacallrecorder.model.VerificationLevel
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Pure-Kotlin streaming PCM16 LE signal analyzer and 5-level anti-spoofing classifier.
 *
 * Intentionally has zero Android framework dependencies so every signal metric and
 * verification boundary can be exhaustively verified in JVM unit tests.
 *
 * Sub-frame analysis uses 20 ms windows derived dynamically from the actual delivered
 * [sampleRateHz] and [channels] (never hard-coded to 48 kHz).
 */
class PcmSignalAnalyzer(
    val sampleRateHz: Int,
    val channels: Int
) {
    init {
        require(sampleRateHz > 0) { "sampleRateHz must be > 0, was $sampleRateHz" }
        require(channels > 0) { "channels must be > 0, was $channels" }
    }

    /** Number of PCM frames (each frame = [channels] samples) per 20 ms analysis sub-frame. */
    val framesPerSubFrame: Int = max(1, ((sampleRateHz.toLong() * SUB_FRAME_DURATION_MS) / 1000L).toInt())

    /** Number of PCM16 samples per 20 ms analysis sub-frame. */
    val samplesPerSubFrame: Int = framesPerSubFrame * channels

    private val lock = Any()

    private var sampleCount: Long = 0L
    private var sumSquares: Double = 0.0
    private var maxAbsSample: Int = 0
    private var zeroSampleCount: Long = 0L

    // Completed 20 ms sub-frame counters
    private var completedSubFrames: Long = 0L
    private var allZeroSubFrames: Long = 0L
    private var digitalSilenceFloorSubFrames: Long = 0L

    // Current in-progress 20 ms sub-frame accumulator
    private var currentSubFrameSampleCount: Int = 0
    private var currentSubFrameMaxAbs: Int = 0

    // Per-frame consecutive zero run tracker (a PCM frame is zero iff all channels are 0)
    private var currentFrameChannelIndex: Int = 0
    private var currentFrameAllZero: Boolean = true
    private var currentConsecutiveZeroFrames: Long = 0L
    private var maxConsecutiveZeroFrames: Long = 0L

    // Telemetry from AudioRecordingConfiguration.isClientSilenced()
    private var clientSilencedSeen: Boolean = false
    private var clientSilencedEverTrue: Boolean = false

    /**
     * Feeds signed 16-bit PCM samples into the analyzer.
     */
    fun processSamples(samples: ShortArray, offset: Int = 0, length: Int = samples.size - offset) {
        if (length <= 0) return
        require(offset >= 0 && offset + length <= samples.size) {
            "Invalid slice offset=$offset length=$length for array size=${samples.size}"
        }
        synchronized(lock) {
            val end = offset + length
            for (i in offset until end) {
                ingestSampleLocked(samples[i].toInt())
            }
        }
    }

    /**
     * Feeds little-endian signed 16-bit PCM bytes into the analyzer.
     * Any trailing odd byte (if [length] is odd) is ignored.
     */
    fun processPcm16LeBytes(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset) {
        if (length < 2) return
        require(offset >= 0 && offset + length <= bytes.size) {
            "Invalid slice offset=$offset length=$length for array size=${bytes.size}"
        }
        val evenLength = length and 1.inv()
        synchronized(lock) {
            var i = offset
            val end = offset + evenLength
            while (i < end) {
                val lo = bytes[i].toInt() and 0xFF
                val hi = bytes[i + 1].toInt()
                val sample = (hi shl 8) or lo
                ingestSampleLocked(sample)
                i += 2
            }
        }
    }

    /**
     * Records an observation of `AudioRecordingConfiguration.isClientSilenced()` for this track.
     * Once called, [TrackMetrics.clientSilencedSeen] becomes true; if [isSilenced] is ever true,
     * [TrackMetrics.clientSilencedEverTrue] latches permanently to true for the session.
     */
    fun recordClientSilenced(isSilenced: Boolean) {
        synchronized(lock) {
            clientSilencedSeen = true
            if (isSilenced) {
                clientSilencedEverTrue = true
            }
        }
    }

    /**
     * Returns an immutable point-in-time [TrackMetrics] snapshot without mutating internal state.
     * Any partially filled trailing sub-frame is included in sub-frame ratio calculations.
     */
    fun snapshot(): TrackMetrics = synchronized(lock) {
        if (sampleCount == 0L) {
            return TrackMetrics(
                sampleCount = 0L,
                rmsDbfs = TrackMetrics.SILENCE_FLOOR_DBFS,
                peakDbfs = TrackMetrics.SILENCE_FLOOR_DBFS,
                maxAbsSample = 0,
                zeroSampleRatio = 1.0,
                allZeroFrameRatio = 1.0,
                maxConsecutiveZeroMs = 0L,
                digitalSilenceFloorRatio = 1.0,
                clientSilencedSeen = clientSilencedSeen,
                clientSilencedEverTrue = clientSilencedEverTrue
            )
        }

        val rmsLinear = sqrt(sumSquares / sampleCount.toDouble()) / PCM16_FULL_SCALE
        val rmsDbfs = linearToDbfs(rmsLinear)
        val peakDbfs = linearToDbfs(maxAbsSample.toDouble() / PCM16_FULL_SCALE)
        val zeroSampleRatio = zeroSampleCount.toDouble() / sampleCount.toDouble()

        var totalSubFrames = completedSubFrames
        var totalAllZeroSubFrames = allZeroSubFrames
        var totalFloorSubFrames = digitalSilenceFloorSubFrames
        if (currentSubFrameSampleCount > 0) {
            totalSubFrames += 1L
            if (currentSubFrameMaxAbs == 0) {
                totalAllZeroSubFrames += 1L
            }
            if (currentSubFrameMaxAbs <= DIGITAL_SILENCE_MAX_ABS_SAMPLE) {
                totalFloorSubFrames += 1L
            }
        }

        val allZeroRatio = if (totalSubFrames > 0L) {
            totalAllZeroSubFrames.toDouble() / totalSubFrames.toDouble()
        } else {
            1.0
        }

        val floorRatio = if (totalSubFrames > 0L) {
            totalFloorSubFrames.toDouble() / totalSubFrames.toDouble()
        } else {
            1.0
        }

        val maxConsecutiveZeroMs = (maxConsecutiveZeroFrames * 1000L) / sampleRateHz.toLong()

        TrackMetrics(
            sampleCount = sampleCount,
            rmsDbfs = rmsDbfs,
            peakDbfs = peakDbfs,
            maxAbsSample = maxAbsSample,
            zeroSampleRatio = zeroSampleRatio,
            allZeroFrameRatio = allZeroRatio,
            maxConsecutiveZeroMs = maxConsecutiveZeroMs,
            digitalSilenceFloorRatio = floorRatio,
            clientSilencedSeen = clientSilencedSeen,
            clientSilencedEverTrue = clientSilencedEverTrue
        )
    }

    private fun ingestSampleLocked(sampleInt: Int) {
        val absVal = abs(sampleInt)
        sampleCount += 1L
        val d = sampleInt.toDouble()
        sumSquares += d * d
        if (absVal > maxAbsSample) {
            maxAbsSample = absVal
        }
        if (absVal == 0) {
            zeroSampleCount += 1L
        } else {
            currentFrameAllZero = false
        }

        // Track PCM frame boundaries across channels for consecutive zero ms
        currentFrameChannelIndex += 1
        if (currentFrameChannelIndex >= channels) {
            if (currentFrameAllZero) {
                currentConsecutiveZeroFrames += 1L
                if (currentConsecutiveZeroFrames > maxConsecutiveZeroFrames) {
                    maxConsecutiveZeroFrames = currentConsecutiveZeroFrames
                }
            } else {
                currentConsecutiveZeroFrames = 0L
            }
            currentFrameChannelIndex = 0
            currentFrameAllZero = true
        }

        // Track 20 ms sub-frames
        if (absVal > currentSubFrameMaxAbs) {
            currentSubFrameMaxAbs = absVal
        }
        currentSubFrameSampleCount += 1
        if (currentSubFrameSampleCount >= samplesPerSubFrame) {
            completedSubFrames += 1L
            if (currentSubFrameMaxAbs == 0) {
                allZeroSubFrames += 1L
            }
            if (currentSubFrameMaxAbs <= DIGITAL_SILENCE_MAX_ABS_SAMPLE) {
                digitalSilenceFloorSubFrames += 1L
            }
            currentSubFrameSampleCount = 0
            currentSubFrameMaxAbs = 0
        }
    }

    companion object {
        const val SUB_FRAME_DURATION_MS = 20L
        const val PCM16_FULL_SCALE = 32768.0

        /**
         * Matches Peak < -85 dBFS digital silence floor criterion (`maxAbsSample <= 2`).
         * Rejects ±1 LSB and ±2 LSB dither/quantization jitter as silence floor.
         */
        const val DIGITAL_SILENCE_MAX_ABS_SAMPLE = 2

        /**
         * Minimum peak sample magnitude (~ -66.2 dBFS) required for valid non-jitter audio signal.
         */
        const val VALID_SIGNAL_MIN_PEAK_SAMPLE = 16
        const val VALID_SIGNAL_MIN_PEAK_DBFS = -68.0
        const val VALID_SIGNAL_MIN_RMS_DBFS = -80.0

        /**
         * Mirrors [android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER] (value = 2)
         * without pulling Android framework dependencies into pure-Kotlin code.
         */
        const val DEVICE_TYPE_BUILTIN_SPEAKER = 2

        /**
         * Converts normalized linear amplitude in `[0.0, 1.0]` to dBFS,
         * clamped at [TrackMetrics.SILENCE_FLOOR_DBFS] (-120.0 dBFS).
         */
        fun linearToDbfs(linear: Double): Double {
            if (linear <= 0.0 || linear.isNaN()) return TrackMetrics.SILENCE_FLOOR_DBFS
            val db = 20.0 * log10(linear)
            return max(TrackMetrics.SILENCE_FLOOR_DBFS, db)
        }

        /**
         * Determines whether [metrics] represents valid audible audio signal.
         * Explicitly rejects all-zero buffers, ±1/±2 LSB quantization jitter,
         * and sub-floor noise (< -85 dBFS).
         */
        fun hasValidSignal(metrics: TrackMetrics): Boolean {
            if (metrics.sampleCount <= 0L) return false
            if (metrics.maxAbsSample < VALID_SIGNAL_MIN_PEAK_SAMPLE) return false
            if (metrics.peakDbfs < VALID_SIGNAL_MIN_PEAK_DBFS) return false
            if (metrics.rmsDbfs < VALID_SIGNAL_MIN_RMS_DBFS) return false
            if (metrics.digitalSilenceFloorRatio >= 1.0) return false
            return true
        }

        /**
         * Classifies a single track's observed signal status.
         */
        fun classifyTrackSignal(
            metrics: TrackMetrics,
            apiRejected: Boolean = false,
            unavailable: Boolean = false,
            isPlaybackTrack: Boolean = false,
            notRequested: Boolean = false
        ): TrackSignalStatus {
            if (notRequested) return TrackSignalStatus.NOT_REQUESTED
            if (apiRejected) return TrackSignalStatus.API_REJECTED
            if (unavailable) return TrackSignalStatus.UNAVAILABLE
            if (hasValidSignal(metrics)) return TrackSignalStatus.ACTIVE_SIGNAL
            return if (isPlaybackTrack) {
                TrackSignalStatus.NO_REMOTE_SIGNAL
            } else {
                TrackSignalStatus.SILENCE_OR_ZERO
            }
        }

        /**
         * Strict 5-level anti-spoofing session verification classifier (P0 cross-review spec).
         *
         * Rules enforced in priority order:
         * 1. Any initialization/start API exception or requested-track `API_REJECTED` -> [VerificationLevel.LEVEL_5_API_REJECTED].
         * 2. No requested track has valid signal -> [VerificationLevel.LEVEL_4_SILENCE_OR_ZERO].
         * 3. Playback has no valid signal AND Mic is active under speakerphone routing
         *    ([DEVICE_TYPE_BUILTIN_SPEAKER]) -> [VerificationLevel.LEVEL_3_ACOUSTIC_COUPLING]
         *    (never spoofed as Level 1!).
         * 4. Only one side has valid signal -> [VerificationLevel.LEVEL_2_LOCAL_ONLY] or
         *    [VerificationLevel.LEVEL_2_REMOTE_ONLY].
         * 5. Both Mic and Playback are [TrackSignalStatus.ACTIVE_SIGNAL]:
         *    ONLY when ALL five conditions hold:
         *    - [headsetIsolatedDeclared] == true
         *    - [communicationDeviceType] != [DEVICE_TYPE_BUILTIN_SPEAKER]
         *    - Playback & Mic both [TrackSignalStatus.ACTIVE_SIGNAL]
         *    - ![micMetrics.clientSilencedEverTrue]
         *    - [remotePeerConfirmedHeardLocal] == true
         *    returns [VerificationLevel.LEVEL_1_TRUE_DUAL_DIGITAL];
         *    otherwise returns [VerificationLevel.UNKNOWN_NEEDS_HEADSET_CHECK].
         */
        fun classifySessionLevel(
            captureMode: CaptureMode,
            micStatus: TrackSignalStatus,
            playbackStatus: TrackSignalStatus,
            micMetrics: TrackMetrics = TrackMetrics(),
            communicationDeviceType: Int? = null,
            headsetIsolatedDeclared: Boolean = false,
            remotePeerConfirmedHeardLocal: Boolean = false,
            apiInitOrStartException: Boolean = false
        ): VerificationLevel {
            if (apiInitOrStartException) {
                return VerificationLevel.LEVEL_5_API_REJECTED
            }

            val micRequested = captureMode == CaptureMode.MIC_ONLY || captureMode == CaptureMode.DUAL_DIAGNOSTIC
            val playbackRequested = captureMode == CaptureMode.PLAYBACK_ONLY || captureMode == CaptureMode.DUAL_DIAGNOSTIC

            val micRejected = micRequested && micStatus == TrackSignalStatus.API_REJECTED
            val playbackRejected = playbackRequested && playbackStatus == TrackSignalStatus.API_REJECTED
            if (micRejected || playbackRejected) {
                return VerificationLevel.LEVEL_5_API_REJECTED
            }

            val micActive = micRequested && micStatus == TrackSignalStatus.ACTIVE_SIGNAL
            val playbackActive = playbackRequested && playbackStatus == TrackSignalStatus.ACTIVE_SIGNAL
            val isSpeakerRoute = communicationDeviceType == DEVICE_TYPE_BUILTIN_SPEAKER

            if (!micActive && !playbackActive) {
                return VerificationLevel.LEVEL_4_SILENCE_OR_ZERO
            }

            if (micActive && !playbackActive) {
                return if (isSpeakerRoute) {
                    VerificationLevel.LEVEL_3_ACOUSTIC_COUPLING
                } else {
                    VerificationLevel.LEVEL_2_LOCAL_ONLY
                }
            }

            if (!micActive && playbackActive) {
                return VerificationLevel.LEVEL_2_REMOTE_ONLY
            }

            // Both Mic and Playback are ACTIVE_SIGNAL (only reachable in DUAL_DIAGNOSTIC).
            val meetsAllLevel1Criteria = headsetIsolatedDeclared &&
                !isSpeakerRoute &&
                !micMetrics.clientSilencedEverTrue &&
                remotePeerConfirmedHeardLocal

            return if (meetsAllLevel1Criteria) {
                VerificationLevel.LEVEL_1_TRUE_DUAL_DIGITAL
            } else {
                VerificationLevel.UNKNOWN_NEEDS_HEADSET_CHECK
            }
        }
    }
}
