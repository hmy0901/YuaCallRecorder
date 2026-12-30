package com.hmy0901.yuacallrecorder.audio

import com.hmy0901.yuacallrecorder.model.CaptureMode
import com.hmy0901.yuacallrecorder.model.TrackMetrics
import com.hmy0901.yuacallrecorder.model.TrackSignalStatus
import com.hmy0901.yuacallrecorder.model.VerificationLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class PcmSignalAnalyzerTest {

    @Test
    fun allZeroSamples_reportsSilenceMetricsAndNoValidSignal() {
        val analyzer = PcmSignalAnalyzer(sampleRateHz = 48_000, channels = 1)
        val zeros = ShortArray(48_000) // 1000 ms of silence
        analyzer.processSamples(zeros)

        val metrics = analyzer.snapshot()
        assertEquals(48_000L, metrics.sampleCount)
        assertEquals(0, metrics.maxAbsSample)
        assertEquals(TrackMetrics.SILENCE_FLOOR_DBFS, metrics.rmsDbfs, 0.001)
        assertEquals(TrackMetrics.SILENCE_FLOOR_DBFS, metrics.peakDbfs, 0.001)
        assertEquals(1.0, metrics.zeroSampleRatio, 0.0001)
        assertEquals(1.0, metrics.allZeroFrameRatio, 0.0001)
        assertEquals(1_000L, metrics.maxConsecutiveZeroMs)
        assertEquals(1.0, metrics.digitalSilenceFloorRatio, 0.0001)

        assertFalse(PcmSignalAnalyzer.hasValidSignal(metrics))
        assertEquals(
            TrackSignalStatus.SILENCE_OR_ZERO,
            PcmSignalAnalyzer.classifyTrackSignal(
                metrics = metrics,
                apiRejected = false,
                unavailable = false,
                isPlaybackTrack = false
            )
        )
        assertEquals(
            TrackSignalStatus.NO_REMOTE_SIGNAL,
            PcmSignalAnalyzer.classifyTrackSignal(
                metrics = metrics,
                apiRejected = false,
                unavailable = false,
                isPlaybackTrack = true
            )
        )
    }

    @Test
    fun plusMinusOneAndTwoLsbJitter_notClassifiedAsValidSignal() {
        val analyzer1 = PcmSignalAnalyzer(sampleRateHz = 48_000, channels = 1)
        val jitter1 = ShortArray(24_000) { idx ->
            when (idx % 3) {
                0 -> 1.toShort()
                1 -> (-1).toShort()
                else -> 0.toShort()
            }
        }
        analyzer1.processSamples(jitter1)
        val metrics1 = analyzer1.snapshot()

        assertEquals(1, metrics1.maxAbsSample)
        assertTrue(metrics1.peakDbfs < -85.0)
        assertEquals(0.0, metrics1.allZeroFrameRatio, 0.0001)
        assertEquals(1.0, metrics1.digitalSilenceFloorRatio, 0.0001)
        assertFalse(PcmSignalAnalyzer.hasValidSignal(metrics1))
        assertEquals(
            TrackSignalStatus.SILENCE_OR_ZERO,
            PcmSignalAnalyzer.classifyTrackSignal(metrics1, isPlaybackTrack = false)
        )
        assertEquals(
            TrackSignalStatus.NO_REMOTE_SIGNAL,
            PcmSignalAnalyzer.classifyTrackSignal(metrics1, isPlaybackTrack = true)
        )

        // ±2 LSB floor should also stay inside digitalSilenceFloorRatio and fail hasValidSignal
        val analyzer2 = PcmSignalAnalyzer(sampleRateHz = 48_000, channels = 1)
        val jitter2 = ShortArray(24_000) { idx -> if (idx % 2 == 0) 2.toShort() else (-2).toShort() }
        analyzer2.processSamples(jitter2)
        val metrics2 = analyzer2.snapshot()

        assertEquals(2, metrics2.maxAbsSample)
        assertEquals(1.0, metrics2.digitalSilenceFloorRatio, 0.0001)
        assertFalse(PcmSignalAnalyzer.hasValidSignal(metrics2))
    }

    @Test
    fun validSineWave_reportsExpectedDbfsAndActiveSignal() {
        val sampleRate = 48_000
        val amplitude = 16_384.0 // -6.02 dBFS peak, -9.03 dBFS RMS
        val analyzer = PcmSignalAnalyzer(sampleRateHz = sampleRate, channels = 1)
        val sine = generateSineMono(sampleRateHz = sampleRate, durationMs = 1_000, freqHz = 1_000.0, amplitude = amplitude)
        analyzer.processSamples(sine)

        val metrics = analyzer.snapshot()
        assertEquals(48_000L, metrics.sampleCount)
        assertTrue(metrics.maxAbsSample in 16_380..16_384)
        assertEquals(-6.02, metrics.peakDbfs, 0.15)
        assertEquals(-9.03, metrics.rmsDbfs, 0.15)
        assertEquals(0.0, metrics.allZeroFrameRatio, 0.0001)
        assertEquals(0.0, metrics.digitalSilenceFloorRatio, 0.0001)
        assertTrue(metrics.maxConsecutiveZeroMs < 5L)

        assertTrue(PcmSignalAnalyzer.hasValidSignal(metrics))
        assertEquals(
            TrackSignalStatus.ACTIVE_SIGNAL,
            PcmSignalAnalyzer.classifyTrackSignal(metrics, isPlaybackTrack = false)
        )
        assertEquals(
            TrackSignalStatus.ACTIVE_SIGNAL,
            PcmSignalAnalyzer.classifyTrackSignal(metrics, isPlaybackTrack = true)
        )
    }

    @Test
    fun non48kHzSampleRate_16kHzDynamicSubFramesAndConsecutiveZeros() {
        // 16 kHz mono -> 20 ms sub-frame must be 320 frames (not hard-coded 960)
        val analyzer = PcmSignalAnalyzer(sampleRateHz = 16_000, channels = 1)
        assertEquals(320, analyzer.framesPerSubFrame)
        assertEquals(320, analyzer.samplesPerSubFrame)

        // 200 ms active + 400 ms all-zero + 400 ms active = 1000 ms (50 sub-frames, 20 zero sub-frames)
        val part1 = generateSineMono(sampleRateHz = 16_000, durationMs = 200, freqHz = 440.0, amplitude = 8_000.0)
        val part2 = ShortArray(16_000 * 400 / 1_000) // 400 ms silence
        val part3 = generateSineMono(sampleRateHz = 16_000, durationMs = 400, freqHz = 440.0, amplitude = 8_000.0)

        analyzer.processSamples(part1)
        analyzer.processSamples(part2)
        analyzer.processSamples(part3)

        val metrics = analyzer.snapshot()
        assertEquals(16_000L, metrics.sampleCount)
        assertEquals(0.4, metrics.allZeroFrameRatio, 0.001)
        assertEquals(0.4, metrics.digitalSilenceFloorRatio, 0.001)
        assertEquals(400L, metrics.maxConsecutiveZeroMs)
        assertTrue(PcmSignalAnalyzer.hasValidSignal(metrics))
    }

    @Test
    fun stereo16kHzAndLeBytes_handlesShortMinValueWithoutOverflow() {
        val analyzer = PcmSignalAnalyzer(sampleRateHz = 16_000, channels = 2)
        assertEquals(320, analyzer.framesPerSubFrame)
        assertEquals(640, analyzer.samplesPerSubFrame)

        // 1 frame of Short.MIN_VALUE (-32768) in LE bytes: 0x00, 0x80 on both channels
        val bytes = byteArrayOf(0x00, 0x80.toByte(), 0x00, 0x80.toByte())
        analyzer.processPcm16LeBytes(bytes)
        val metrics = analyzer.snapshot()

        assertEquals(2L, metrics.sampleCount)
        assertEquals(32_768, metrics.maxAbsSample)
        assertEquals(0.0, metrics.peakDbfs, 0.001)
        assertEquals(0.0, metrics.rmsDbfs, 0.001)
        assertTrue(PcmSignalAnalyzer.hasValidSignal(metrics))
    }

    @Test
    fun clientSilencedTelemetry_tracksSeenAndStickyEverTrueLatch() {
        val analyzer = PcmSignalAnalyzer(sampleRateHz = 48_000, channels = 1)
        assertFalse(analyzer.snapshot().clientSilencedSeen)
        assertFalse(analyzer.snapshot().clientSilencedEverTrue)

        analyzer.recordClientSilenced(false)
        assertTrue(analyzer.snapshot().clientSilencedSeen)
        assertFalse(analyzer.snapshot().clientSilencedEverTrue)

        analyzer.recordClientSilenced(true)
        analyzer.recordClientSilenced(false)
        assertTrue(analyzer.snapshot().clientSilencedSeen)
        assertTrue(analyzer.snapshot().clientSilencedEverTrue)
    }

    @Test
    fun classifySessionLevel_level5ApiRejected() {
        assertEquals(
            VerificationLevel.LEVEL_5_API_REJECTED,
            PcmSignalAnalyzer.classifySessionLevel(
                captureMode = CaptureMode.DUAL_DIAGNOSTIC,
                micStatus = TrackSignalStatus.ACTIVE_SIGNAL,
                playbackStatus = TrackSignalStatus.ACTIVE_SIGNAL,
                communicationDeviceType = DEVICE_TYPE_USB_HEADSET,
                headsetIsolatedDeclared = true,
                remotePeerConfirmedHeardLocal = true,
                apiInitOrStartException = true
            )
        )
        assertEquals(
            VerificationLevel.LEVEL_5_API_REJECTED,
            PcmSignalAnalyzer.classifySessionLevel(
                captureMode = CaptureMode.DUAL_DIAGNOSTIC,
                micStatus = TrackSignalStatus.ACTIVE_SIGNAL,
                playbackStatus = TrackSignalStatus.API_REJECTED
            )
        )
        assertEquals(
            VerificationLevel.LEVEL_5_API_REJECTED,
            PcmSignalAnalyzer.classifySessionLevel(
                captureMode = CaptureMode.MIC_ONLY,
                micStatus = TrackSignalStatus.API_REJECTED,
                playbackStatus = TrackSignalStatus.NOT_REQUESTED
            )
        )
    }

    @Test
    fun classifySessionLevel_level4SilenceOrZero() {
        assertEquals(
            VerificationLevel.LEVEL_4_SILENCE_OR_ZERO,
            PcmSignalAnalyzer.classifySessionLevel(
                captureMode = CaptureMode.DUAL_DIAGNOSTIC,
                micStatus = TrackSignalStatus.SILENCE_OR_ZERO,
                playbackStatus = TrackSignalStatus.NO_REMOTE_SIGNAL
            )
        )
        assertEquals(
            VerificationLevel.LEVEL_4_SILENCE_OR_ZERO,
            PcmSignalAnalyzer.classifySessionLevel(
                captureMode = CaptureMode.PLAYBACK_ONLY,
                micStatus = TrackSignalStatus.NOT_REQUESTED,
                playbackStatus = TrackSignalStatus.NO_REMOTE_SIGNAL
            )
        )
    }

    @Test
    fun classifySessionLevel_level3AcousticCouplingNeverSpoofsLevel1() {
        // Playback has no remote signal, Mic is active under TYPE_BUILTIN_SPEAKER -> MUST be Level 3
        val level = PcmSignalAnalyzer.classifySessionLevel(
            captureMode = CaptureMode.DUAL_DIAGNOSTIC,
            micStatus = TrackSignalStatus.ACTIVE_SIGNAL,
            playbackStatus = TrackSignalStatus.NO_REMOTE_SIGNAL,
            communicationDeviceType = PcmSignalAnalyzer.DEVICE_TYPE_BUILTIN_SPEAKER,
            headsetIsolatedDeclared = true, // Even if falsely checked, cannot spoof Level 1 or Level 2
            remotePeerConfirmedHeardLocal = true
        )
        assertEquals(VerificationLevel.LEVEL_3_ACOUSTIC_COUPLING, level)
    }

    @Test
    fun classifySessionLevel_level2LocalOnlyAndRemoteOnly() {
        assertEquals(
            VerificationLevel.LEVEL_2_LOCAL_ONLY,
            PcmSignalAnalyzer.classifySessionLevel(
                captureMode = CaptureMode.DUAL_DIAGNOSTIC,
                micStatus = TrackSignalStatus.ACTIVE_SIGNAL,
                playbackStatus = TrackSignalStatus.NO_REMOTE_SIGNAL,
                communicationDeviceType = DEVICE_TYPE_WIRED_HEADSET
            )
        )
        assertEquals(
            VerificationLevel.LEVEL_2_REMOTE_ONLY,
            PcmSignalAnalyzer.classifySessionLevel(
                captureMode = CaptureMode.DUAL_DIAGNOSTIC,
                micStatus = TrackSignalStatus.SILENCE_OR_ZERO,
                playbackStatus = TrackSignalStatus.ACTIVE_SIGNAL,
                communicationDeviceType = DEVICE_TYPE_WIRED_HEADSET
            )
        )
        assertEquals(
            VerificationLevel.LEVEL_2_REMOTE_ONLY,
            PcmSignalAnalyzer.classifySessionLevel(
                captureMode = CaptureMode.PLAYBACK_ONLY,
                micStatus = TrackSignalStatus.NOT_REQUESTED,
                playbackStatus = TrackSignalStatus.ACTIVE_SIGNAL
            )
        )
    }

    @Test
    fun classifySessionLevel_level1StrictAntiSpoofingBoundaries() {
        val cleanMicMetrics = TrackMetrics(
            sampleCount = 48_000L,
            rmsDbfs = -15.0,
            peakDbfs = -6.0,
            maxAbsSample = 16_000,
            zeroSampleRatio = 0.0,
            allZeroFrameRatio = 0.0,
            maxConsecutiveZeroMs = 0L,
            digitalSilenceFloorRatio = 0.0,
            clientSilencedSeen = true,
            clientSilencedEverTrue = false
        )

        // All 5 strict requirements met -> LEVEL_1_TRUE_DUAL_DIGITAL
        assertEquals(
            VerificationLevel.LEVEL_1_TRUE_DUAL_DIGITAL,
            PcmSignalAnalyzer.classifySessionLevel(
                captureMode = CaptureMode.DUAL_DIAGNOSTIC,
                micStatus = TrackSignalStatus.ACTIVE_SIGNAL,
                playbackStatus = TrackSignalStatus.ACTIVE_SIGNAL,
                micMetrics = cleanMicMetrics,
                communicationDeviceType = DEVICE_TYPE_USB_HEADSET,
                headsetIsolatedDeclared = true,
                remotePeerConfirmedHeardLocal = true
            )
        )

        // Missing headset isolation declaration -> UNKNOWN_NEEDS_HEADSET_CHECK
        assertEquals(
            VerificationLevel.UNKNOWN_NEEDS_HEADSET_CHECK,
            PcmSignalAnalyzer.classifySessionLevel(
                captureMode = CaptureMode.DUAL_DIAGNOSTIC,
                micStatus = TrackSignalStatus.ACTIVE_SIGNAL,
                playbackStatus = TrackSignalStatus.ACTIVE_SIGNAL,
                micMetrics = cleanMicMetrics,
                communicationDeviceType = DEVICE_TYPE_USB_HEADSET,
                headsetIsolatedDeclared = false,
                remotePeerConfirmedHeardLocal = true
            )
        )

        // Speaker route active -> NEVER Level 1 -> UNKNOWN_NEEDS_HEADSET_CHECK
        assertEquals(
            VerificationLevel.UNKNOWN_NEEDS_HEADSET_CHECK,
            PcmSignalAnalyzer.classifySessionLevel(
                captureMode = CaptureMode.DUAL_DIAGNOSTIC,
                micStatus = TrackSignalStatus.ACTIVE_SIGNAL,
                playbackStatus = TrackSignalStatus.ACTIVE_SIGNAL,
                micMetrics = cleanMicMetrics,
                communicationDeviceType = PcmSignalAnalyzer.DEVICE_TYPE_BUILTIN_SPEAKER,
                headsetIsolatedDeclared = true,
                remotePeerConfirmedHeardLocal = true
            )
        )

        // Mic experienced isClientSilenced() == true -> NEVER Level 1 -> UNKNOWN_NEEDS_HEADSET_CHECK
        assertEquals(
            VerificationLevel.UNKNOWN_NEEDS_HEADSET_CHECK,
            PcmSignalAnalyzer.classifySessionLevel(
                captureMode = CaptureMode.DUAL_DIAGNOSTIC,
                micStatus = TrackSignalStatus.ACTIVE_SIGNAL,
                playbackStatus = TrackSignalStatus.ACTIVE_SIGNAL,
                micMetrics = cleanMicMetrics.copy(clientSilencedEverTrue = true),
                communicationDeviceType = DEVICE_TYPE_USB_HEADSET,
                headsetIsolatedDeclared = true,
                remotePeerConfirmedHeardLocal = true
            )
        )

        // Remote peer did not confirm hearing local voice -> UNKNOWN_NEEDS_HEADSET_CHECK
        assertEquals(
            VerificationLevel.UNKNOWN_NEEDS_HEADSET_CHECK,
            PcmSignalAnalyzer.classifySessionLevel(
                captureMode = CaptureMode.DUAL_DIAGNOSTIC,
                micStatus = TrackSignalStatus.ACTIVE_SIGNAL,
                playbackStatus = TrackSignalStatus.ACTIVE_SIGNAL,
                micMetrics = cleanMicMetrics,
                communicationDeviceType = DEVICE_TYPE_USB_HEADSET,
                headsetIsolatedDeclared = true,
                remotePeerConfirmedHeardLocal = false
            )
        )
    }

    private fun generateSineMono(
        sampleRateHz: Int,
        durationMs: Int,
        freqHz: Double,
        amplitude: Double
    ): ShortArray {
        val count = (sampleRateHz.toLong() * durationMs.toLong() / 1_000L).toInt()
        return ShortArray(count) { i ->
            val phase = 2.0 * PI * freqHz * i.toDouble() / sampleRateHz.toDouble()
            (sin(phase) * amplitude).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    companion object {
        private const val DEVICE_TYPE_WIRED_HEADSET = 3
        private const val DEVICE_TYPE_USB_HEADSET = 22
    }
}
