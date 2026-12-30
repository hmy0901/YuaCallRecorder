package com.hmy0901.yuacallrecorder.storage

import android.media.MediaCodec
import android.media.MediaExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SamsungVideoAudioImporterTest {
    @Test
    fun rejectsEncryptedSamplesEvenWithSyncAndPartialFrameFlags() {
        val expected = MappedSampleFlag.Rejected("MP4_DRM_PROTECTED")
        assertEquals(expected, mapExtractorSampleFlags(MediaExtractor.SAMPLE_FLAG_ENCRYPTED))
        assertEquals(
            expected,
            mapExtractorSampleFlags(
                MediaExtractor.SAMPLE_FLAG_ENCRYPTED or
                    MediaExtractor.SAMPLE_FLAG_SYNC or MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME
            )
        )
    }

    @Test
    fun partialFrameValueFourIsRejectedEvenWhenSyncIsPresent() {
        assertEquals(4, MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME)
        assertEquals(MediaCodec.BUFFER_FLAG_END_OF_STREAM, MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME)
        val expected = MappedSampleFlag.Rejected("MP4_PARTIAL_FRAME_UNSUPPORTED")
        assertEquals(expected, mapExtractorSampleFlags(4))
        assertEquals(expected, mapExtractorSampleFlags(4 or MediaExtractor.SAMPLE_FLAG_SYNC))
    }

    @Test
    fun mapsOnlySyncAndDiscardsUnrecognizedBits() {
        val unknownExtractorFlag = MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
        assertEquals(
            MappedSampleFlag.Mapped(MediaCodec.BUFFER_FLAG_KEY_FRAME),
            mapExtractorSampleFlags(MediaExtractor.SAMPLE_FLAG_SYNC or unknownExtractorFlag)
        )
        assertEquals(MappedSampleFlag.Mapped(0), mapExtractorSampleFlags(unknownExtractorFlag))
        assertEquals(MappedSampleFlag.Mapped(0), mapExtractorSampleFlags(0))
    }

    @Test
    fun shiftsNegativeFirstPtsToZeroAndPreservesRelativeTiming() {
        assertEquals(0L, normalizePtsUs(-21_333L, null, -1L))
        assertEquals(21_333L, normalizePtsUs(0L, -21_333L, 0L))
        // -1 is also a possible PTS. The caller detects end of input by track index.
        assertEquals(0L, normalizePtsUs(-1L, null, -1L))
    }

    @Test
    fun zeroAndPositiveBaselinesPreserveSampleSpacing() {
        assertEquals(0L, normalizePtsUs(0L, 0L, -1L))
        assertEquals(20_000L, normalizePtsUs(20_000L, 0L, 0L))
        assertEquals(0L, normalizePtsUs(15_000L, null, -1L))
        assertEquals(15_000L, normalizePtsUs(30_000L, 15_000L, 0L))
    }

    @Test
    fun protectsAgainstDuplicateAndOutOfOrderPts() {
        val afterRegressingSample = normalizePtsUs(19_999L, 0L, 20_000L)
        assertEquals(20_001L, afterRegressingSample)
        val afterDuplicate = normalizePtsUs(20_001L, 0L, afterRegressingSample)
        assertEquals(20_002L, afterDuplicate)
        assertEquals(20_003L, normalizePtsUs(-50L, 0L, afterDuplicate))
        assertEquals(40_000L, normalizePtsUs(40_000L, 0L, 20_003L))
    }

    @Test
    fun rejectsUnrepresentablePtsInsteadOfWrappingToNegative() {
        assertThrows(ArithmeticException::class.java) { normalizePtsUs(Long.MAX_VALUE, -1L, -1L) }
        assertThrows(ArithmeticException::class.java) { normalizePtsUs(0L, 0L, Long.MAX_VALUE) }
    }

    @Test
    fun losslessM4aEligibilityAcceptsOnlyAac() {
        assertTrue(supportedForLosslessM4a("audio/mp4a-latm"))
        for (mimeType in listOf("audio/opus", "audio/ac3", "audio/raw", "audio/mp4", null)) {
            assertFalse("Unexpectedly supported $mimeType", supportedForLosslessM4a(mimeType))
        }
    }
}
