package com.hmy0901.yuacallrecorder.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateThrottlePolicyTest {

    @Test
    fun defaultIntervalIsTwentyFourHours() {
        assertEquals(86_400_000L, UpdateThrottlePolicy.DEFAULT_MIN_INTERVAL_MS)
    }

    @Test
    fun shouldAutoCheckAllowsFirstCheckAndRespects24HourThrottle() {
        val baseTime = 1_700_000_000_000L
        val interval = UpdateThrottlePolicy.DEFAULT_MIN_INTERVAL_MS

        assertTrue(
            UpdateThrottlePolicy.shouldAutoCheck(
                autoCheckEnabled = true,
                isRecording = false,
                lastCheckedAtMs = 0L,
                nowMs = baseTime
            )
        )
        assertTrue(
            UpdateThrottlePolicy.shouldAutoCheck(
                autoCheckEnabled = true,
                isRecording = false,
                lastCheckedAtMs = -1L,
                nowMs = baseTime
            )
        )
        assertFalse(
            UpdateThrottlePolicy.shouldAutoCheck(
                autoCheckEnabled = true,
                isRecording = false,
                lastCheckedAtMs = baseTime,
                nowMs = baseTime + interval - 1L
            )
        )
        assertTrue(
            UpdateThrottlePolicy.shouldAutoCheck(
                autoCheckEnabled = true,
                isRecording = false,
                lastCheckedAtMs = baseTime,
                nowMs = baseTime + interval
            )
        )
        assertTrue(
            UpdateThrottlePolicy.shouldAutoCheck(
                autoCheckEnabled = true,
                isRecording = false,
                lastCheckedAtMs = baseTime,
                nowMs = baseTime + interval + 60_000L
            )
        )
    }

    @Test
    fun shouldAutoCheckRejectsWhenDisabled() {
        val now = 1_700_000_000_000L
        assertFalse(
            UpdateThrottlePolicy.shouldAutoCheck(
                autoCheckEnabled = false,
                isRecording = false,
                lastCheckedAtMs = 0L,
                nowMs = now
            )
        )
        assertFalse(
            UpdateThrottlePolicy.shouldAutoCheck(
                autoCheckEnabled = false,
                isRecording = false,
                lastCheckedAtMs = now - 10 * UpdateThrottlePolicy.DEFAULT_MIN_INTERVAL_MS,
                nowMs = now
            )
        )
    }

    @Test
    fun shouldAutoCheckRejectsWhileRecording() {
        val now = 1_700_000_000_000L
        assertFalse(
            UpdateThrottlePolicy.shouldAutoCheck(
                autoCheckEnabled = true,
                isRecording = true,
                lastCheckedAtMs = 0L,
                nowMs = now
            )
        )
        assertFalse(
            UpdateThrottlePolicy.shouldAutoCheck(
                autoCheckEnabled = true,
                isRecording = true,
                lastCheckedAtMs = now - 2 * UpdateThrottlePolicy.DEFAULT_MIN_INTERVAL_MS,
                nowMs = now
            )
        )
    }

    @Test
    fun shouldAutoCheckRespectsHttp429RetryAfterBackoff() {
        val now = 1_700_000_000_000L
        val retryAfterUntil = now + 300_000L

        assertFalse(
            UpdateThrottlePolicy.shouldAutoCheck(
                autoCheckEnabled = true,
                isRecording = false,
                lastCheckedAtMs = 0L,
                nowMs = now,
                retryAfterUntilMs = retryAfterUntil
            )
        )
        assertFalse(
            UpdateThrottlePolicy.shouldAutoCheck(
                autoCheckEnabled = true,
                isRecording = false,
                lastCheckedAtMs = now - 2 * UpdateThrottlePolicy.DEFAULT_MIN_INTERVAL_MS,
                nowMs = retryAfterUntil - 1L,
                retryAfterUntilMs = retryAfterUntil
            )
        )
        assertTrue(
            UpdateThrottlePolicy.shouldAutoCheck(
                autoCheckEnabled = true,
                isRecording = false,
                lastCheckedAtMs = now - 2 * UpdateThrottlePolicy.DEFAULT_MIN_INTERVAL_MS,
                nowMs = retryAfterUntil,
                retryAfterUntilMs = retryAfterUntil
            )
        )
    }

    @Test
    fun shouldAutoCheckHandlesClockRollbackSafely() {
        val recordedLastCheck = 1_700_000_000_000L
        val rolledBackNow = recordedLastCheck - 3_600_000L

        assertTrue(
            UpdateThrottlePolicy.shouldAutoCheck(
                autoCheckEnabled = true,
                isRecording = false,
                lastCheckedAtMs = recordedLastCheck,
                nowMs = rolledBackNow
            )
        )
        // Clock rollback must still respect recording and retry-after backoff guards.
        assertFalse(
            UpdateThrottlePolicy.shouldAutoCheck(
                autoCheckEnabled = true,
                isRecording = true,
                lastCheckedAtMs = recordedLastCheck,
                nowMs = rolledBackNow
            )
        )
        assertFalse(
            UpdateThrottlePolicy.shouldAutoCheck(
                autoCheckEnabled = true,
                isRecording = false,
                lastCheckedAtMs = recordedLastCheck,
                nowMs = rolledBackNow,
                retryAfterUntilMs = rolledBackNow + 60_000L
            )
        )
    }

    @Test
    fun defaultChannelForVersionDetectsPrereleaseAndStable() {
        for (previewVersion in listOf(
            "0.1.0-alpha.1",
            "0.1.0-alpha",
            "0.2.0-beta.3",
            "1.0.0-rc.1",
            "v1.2.3-rc.2+build.9",
            "1.0-rc1",
            "0.3.0-ALPHA.2"
        )) {
            assertEquals(
                "Expected PREVIEW for $previewVersion",
                UpdateThrottlePolicy.CHANNEL_PREVIEW,
                UpdateThrottlePolicy.defaultChannelForVersion(previewVersion)
            )
        }

        for (stableVersion in listOf(
            "0.1.0",
            "1.0.0",
            "v2.4.1",
            "1.0.0+build.123",
            "",
            "   "
        )) {
            assertEquals(
                "Expected STABLE for $stableVersion",
                UpdateThrottlePolicy.CHANNEL_STABLE,
                UpdateThrottlePolicy.defaultChannelForVersion(stableVersion)
            )
        }
    }

    @Test
    fun normalizeChannelUsesExplicitValueOrFallsBackToVersionDefault() {
        assertEquals(
            UpdateThrottlePolicy.CHANNEL_STABLE,
            UpdateThrottlePolicy.normalizeChannel("STABLE", "0.1.0-alpha.1")
        )
        assertEquals(
            UpdateThrottlePolicy.CHANNEL_PREVIEW,
            UpdateThrottlePolicy.normalizeChannel("preview", "1.0.0")
        )
        assertEquals(
            UpdateThrottlePolicy.CHANNEL_PREVIEW,
            UpdateThrottlePolicy.normalizeChannel(null, "0.1.0-alpha.1")
        )
        assertEquals(
            UpdateThrottlePolicy.CHANNEL_STABLE,
            UpdateThrottlePolicy.normalizeChannel("INVALID", "1.0.0")
        )
    }

    @Test
    fun canInstallNowRequiresNotRecordingAndVerified() {
        assertTrue(UpdateThrottlePolicy.canInstallNow(isRecording = false, isVerified = true))
        assertFalse(UpdateThrottlePolicy.canInstallNow(isRecording = true, isVerified = true))
        assertFalse(UpdateThrottlePolicy.canInstallNow(isRecording = false, isVerified = false))
        assertFalse(UpdateThrottlePolicy.canInstallNow(isRecording = true, isVerified = false))
    }

    @Test
    fun shouldNotifyVersionRespectsSkippedAndDeferredVersions() {
        assertTrue(UpdateThrottlePolicy.shouldNotifyVersion("0.2.0", null, null))
        assertTrue(UpdateThrottlePolicy.shouldNotifyVersion("0.2.0", "0.1.9", "0.1.8"))
        assertFalse(UpdateThrottlePolicy.shouldNotifyVersion("0.2.0", "0.2.0", null))
        assertFalse(UpdateThrottlePolicy.shouldNotifyVersion("0.2.0", null, "0.2.0"))
        assertFalse(UpdateThrottlePolicy.shouldNotifyVersion("   ", null, null))
    }

    @Test
    fun sanitizeCacheFileNameAcceptsSafeNamesAndRejectsTraversal() {
        for (valid in listOf(
            "YuaCallRecorder-0.1.0-alpha.2.apk",
            "update_1.0.0.apk.part",
            "release.apk",
            "a1"
        )) {
            assertEquals(valid, UpdateThrottlePolicy.sanitizeCacheFileName(valid))
        }

        val longName = "a".repeat(129) + ".apk"
        for (malicious in listOf(
            "",
            " ",
            ".",
            "..",
            "../evil.apk",
            "..\\evil.apk",
            "subdir/update.apk",
            "subdir\\update.apk",
            "/etc/passwd",
            "C:\\Windows\\update.apk",
            ".hidden.apk",
            "update..apk",
            "update.apk.",
            "update\u0000.apk",
            "%2e%2e%2fevil.apk",
            "update.apk ",
            " update.apk",
            "update\n.apk",
            longName
        )) {
            assertNull("Must reject unsafe filename: $malicious", UpdateThrottlePolicy.sanitizeCacheFileName(malicious))
        }
    }
}
