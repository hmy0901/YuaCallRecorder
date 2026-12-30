package com.hmy0901.yuacallrecorder.update

import java.util.Locale

/**
 * Pure Kotlin policy rules for OTA auto-check throttling, release channel defaults,
 * install safety gating, notification suppression, and cache filename sanitization.
 *
 * Intentionally free of Android framework dependencies for deterministic unit testing.
 */
object UpdateThrottlePolicy {
    const val DEFAULT_MIN_INTERVAL_MS: Long = 86_400_000L // 24 hours
    const val CHANNEL_PREVIEW: String = "PREVIEW"
    const val CHANNEL_STABLE: String = "STABLE"

    private const val MAX_CACHE_FILE_NAME_LENGTH = 128
    private val SAFE_CACHE_FILE_NAME_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$")
    private val FALLBACK_PRERELEASE_REGEX =
        Regex("-(alpha|beta|rc)(?:$|[.\\-0-9])", RegexOption.IGNORE_CASE)

    /**
     * Determines whether a cold-start or background automatic update check may run.
     *
     * Rules (in strict precedence order):
     * 1. Disabled auto-check -> false.
     * 2. Active recording/call capture -> false (never interrupt recording).
     * 3. Active HTTP 403/429 retry-after backoff (`nowMs < retryAfterUntilMs`) -> false.
     * 4. First check (`lastCheckedAtMs <= 0`), clock rollback (`nowMs < lastCheckedAtMs`),
     *    or elapsed interval `>= minIntervalMs` -> true.
     */
    fun shouldAutoCheck(
        autoCheckEnabled: Boolean,
        isRecording: Boolean,
        lastCheckedAtMs: Long,
        nowMs: Long,
        minIntervalMs: Long = DEFAULT_MIN_INTERVAL_MS,
        retryAfterUntilMs: Long = 0L
    ): Boolean {
        if (!autoCheckEnabled) return false
        if (isRecording) return false
        if (retryAfterUntilMs > 0L && nowMs < retryAfterUntilMs) return false

        if (lastCheckedAtMs <= 0L) return true
        if (nowMs < lastCheckedAtMs) return true

        val effectiveMinIntervalMs = minIntervalMs.coerceAtLeast(0L)
        return (nowMs - lastCheckedAtMs) >= effectiveMinIntervalMs
    }

    /**
     * Selects the default release channel based on the currently installed version name.
     * Pre-release versions (`-alpha`, `-beta`, `-rc`, or any SemVer pre-release) default to
     * [CHANNEL_PREVIEW]; stable releases default to [CHANNEL_STABLE].
     */
    fun defaultChannelForVersion(versionName: String): String {
        val trimmed = versionName.trim()
        if (trimmed.isEmpty()) return CHANNEL_STABLE

        val parsed = SemVer.parse(trimmed)
        if (parsed != null) {
            return if (parsed.preRelease != null) CHANNEL_PREVIEW else CHANNEL_STABLE
        }

        val withoutBuildMetadata = trimmed.substringBefore('+')
        return if (FALLBACK_PRERELEASE_REGEX.containsMatchIn(withoutBuildMetadata)) {
            CHANNEL_PREVIEW
        } else {
            CHANNEL_STABLE
        }
    }

    /**
     * Normalizes a persisted or caller-supplied channel string into [CHANNEL_PREVIEW] or
     * [CHANNEL_STABLE], falling back to [defaultChannelForVersion] when unrecognized.
     */
    fun normalizeChannel(raw: String?, fallbackVersionName: String): String {
        return when (raw?.trim()?.uppercase(Locale.US)) {
            CHANNEL_PREVIEW -> CHANNEL_PREVIEW
            CHANNEL_STABLE -> CHANNEL_STABLE
            else -> defaultChannelForVersion(fallbackVersionName)
        }
    }

    /**
     * Gate before launching Android's system package installer.
     * Never allows launching while recording is active or before integrity & signature verification.
     */
    fun canInstallNow(isRecording: Boolean, isVerified: Boolean): Boolean {
        return !isRecording && isVerified
    }

    /**
     * Returns true when a user-facing update notification should be shown for [versionName],
     * respecting both explicitly skipped versions and deferred notifications.
     */
    fun shouldNotifyVersion(
        versionName: String,
        skippedVersionName: String?,
        deferredNotificationVersion: String?
    ): Boolean {
        val cleanVersion = versionName.trim()
        if (cleanVersion.isEmpty()) return false
        if (skippedVersionName?.trim() == cleanVersion) return false
        if (deferredNotificationVersion?.trim() == cleanVersion) return false
        return true
    }

    /**
     * Strictly validates a single cache file name (no path separators, no parent references,
     * no hidden dotfiles, no NUL/control characters, no URL-encoded traversal sequences).
     *
     * Returns the validated file name or `null` if rejected.
     */
    fun sanitizeCacheFileName(name: String): String? {
        if (name.isEmpty() || name.length > MAX_CACHE_FILE_NAME_LENGTH) return null
        if (name == "." || name == "..") return null
        if (name.startsWith('.') || name.endsWith('.')) return null
        if (name.contains("..")) return null
        if (name.contains('/') || name.contains('\\') || name.contains('\u0000')) return null
        if (!SAFE_CACHE_FILE_NAME_REGEX.matches(name)) return null
        return name
    }
}
