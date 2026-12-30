package com.hmy0901.yuacallrecorder.notifications

import com.hmy0901.yuacallrecorder.model.NlsReasonCode
import org.junit.Assert.assertEquals
import org.junit.Test

class NlsDiagnosticsLogicTest {
    @Test
    fun incrementCountAccumulatesPerReasonAndResetClearsCounts() {
        val first = NlsDiagnostics.incrementCount(emptyMap(), NlsReasonCode.IGNORED_NOT_LINE)
        val second = NlsDiagnostics.incrementCount(first, NlsReasonCode.IGNORED_NOT_LINE)
        val third = NlsDiagnostics.incrementCount(second, NlsReasonCode.PROMPT_DISABLED)

        assertEquals(2, third[NlsReasonCode.IGNORED_NOT_LINE])
        assertEquals(1, third[NlsReasonCode.PROMPT_DISABLED])
        assertEquals(emptyMap<NlsReasonCode, Int>(), NlsDiagnostics.resetCounts())
    }

    @Test
    fun sanitizeCountsOnlyKeepsKnownNonNegativeIntegerCounters() {
        val sanitized = NlsDiagnostics.sanitizeCounts(
            mapOf(
                NlsReasonCode.CHANNEL_BLOCKED.wireName to 3,
                "UNRECOGNIZED_REASON" to 20,
                NlsReasonCode.GROUP_SUMMARY.wireName to -1,
                NlsReasonCode.PROCESSING_ERROR.wireName to "not a counter"
            )
        )

        assertEquals(mapOf(NlsReasonCode.CHANNEL_BLOCKED to 3), sanitized)
    }
}
