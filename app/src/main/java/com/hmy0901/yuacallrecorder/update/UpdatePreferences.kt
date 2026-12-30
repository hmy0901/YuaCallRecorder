package com.hmy0901.yuacallrecorder.update

import android.content.Context
import android.content.SharedPreferences
import com.hmy0901.yuacallrecorder.BuildConfig

/**
 * Stores non-sensitive OTA update preferences and HTTP cache metadata in an isolated
 * `SharedPreferences("update_preferences", MODE_PRIVATE)` file.
 *
 * Security & privacy guarantees:
 * - Excluded from cloud backup and device transfer via `allowBackup="false"` and
 *   `res/xml/data_extraction_rules.xml`.
 * - Never stores accounts, tokens, credentials, or any PII.
 */
class UpdatePreferences(
    context: Context,
    private val currentVersionName: String = BuildConfig.VERSION_NAME
) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Selected release channel (`"PREVIEW"` or `"STABLE"`). */
    var updateChannel: String
        get() = UpdateThrottlePolicy.normalizeChannel(
            raw = prefs.getString(KEY_UPDATE_CHANNEL, null),
            fallbackVersionName = currentVersionName
        )
        set(value) {
            val normalized = UpdateThrottlePolicy.normalizeChannel(
                raw = value,
                fallbackVersionName = currentVersionName
            )
            prefs.edit().putString(KEY_UPDATE_CHANNEL, normalized).apply()
        }

    /** Whether cold-start throttled update checks are enabled (defaults to `true`). */
    var autoCheckEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CHECK_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_CHECK_ENABLED, value).apply()
        }

    /** Epoch timestamp (ms) of the last completed update check. */
    var lastCheckedAtMs: Long
        get() = prefs.getLong(KEY_LAST_CHECKED_AT_MS, 0L)
        set(value) {
            prefs.edit().putLong(KEY_LAST_CHECKED_AT_MS, value.coerceAtLeast(0L)).apply()
        }

    /** Epoch timestamp (ms) until which automatic checks must back off (HTTP 403/429). */
    var retryAfterUntilMs: Long
        get() = prefs.getLong(KEY_RETRY_AFTER_UNTIL_MS, 0L)
        set(value) {
            prefs.edit().putLong(KEY_RETRY_AFTER_UNTIL_MS, value.coerceAtLeast(0L)).apply()
        }

    /** Last HTTP ETag returned by GitHub Releases API for conditional `If-None-Match` requests. */
    var etag: String?
        get() = prefs.getString(KEY_ETAG, null)?.takeIf { it.isNotBlank() }
        set(value) {
            putNullableTrimmed(KEY_ETAG, value)
        }

    /** Cached raw JSON payload of the latest fetched releases response. */
    var releasesJson: String?
        get() = prefs.getString(KEY_RELEASES_JSON, null)?.takeIf { it.isNotBlank() }
        set(value) {
            prefs.edit().apply {
                if (value.isNullOrBlank()) {
                    remove(KEY_RELEASES_JSON)
                } else {
                    putString(KEY_RELEASES_JSON, value)
                }
            }.apply()
        }

    /** Version name of an available update waiting for user action. */
    var pendingUpdateVersionName: String?
        get() = prefs.getString(KEY_PENDING_UPDATE_VERSION_NAME, null)?.takeIf { it.isNotBlank() }
        set(value) {
            putNullableTrimmed(KEY_PENDING_UPDATE_VERSION_NAME, value)
        }

    /** Version name explicitly skipped by the user. */
    var skippedVersionName: String?
        get() = prefs.getString(KEY_SKIPPED_VERSION_NAME, null)?.takeIf { it.isNotBlank() }
        set(value) {
            putNullableTrimmed(KEY_SKIPPED_VERSION_NAME, value)
        }

    /** Version name for which the user deferred or dismissed the update notification. */
    var deferredNotificationVersion: String?
        get() = prefs.getString(KEY_DEFERRED_NOTIFICATION_VERSION, null)?.takeIf { it.isNotBlank() }
        set(value) {
            putNullableTrimmed(KEY_DEFERRED_NOTIFICATION_VERSION, value)
        }

    /** Evaluates [UpdateThrottlePolicy.shouldAutoCheck] against the stored preferences. */
    fun shouldAutoCheck(
        isRecording: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        minIntervalMs: Long = UpdateThrottlePolicy.DEFAULT_MIN_INTERVAL_MS
    ): Boolean = UpdateThrottlePolicy.shouldAutoCheck(
        autoCheckEnabled = autoCheckEnabled,
        isRecording = isRecording,
        lastCheckedAtMs = lastCheckedAtMs,
        nowMs = nowMs,
        minIntervalMs = minIntervalMs,
        retryAfterUntilMs = retryAfterUntilMs
    )

    /** Returns true if notifications for [versionName] have been skipped or deferred. */
    fun isNotificationSuppressedFor(versionName: String): Boolean =
        !UpdateThrottlePolicy.shouldNotifyVersion(
            versionName = versionName,
            skippedVersionName = skippedVersionName,
            deferredNotificationVersion = deferredNotificationVersion
        )

    /** Clears any deferred-notification state so future prompts are not suppressed. */
    fun clearDeferredNotification() {
        prefs.edit().remove(KEY_DEFERRED_NOTIFICATION_VERSION).apply()
    }

    /**
     * Clears cached release metadata (`etag`, `releasesJson`, `pendingUpdateVersionName`).
     * Preserves user preferences (`updateChannel`, `autoCheckEnabled`, `skippedVersionName`)
     * and rate-limit backoff (`retryAfterUntilMs`).
     */
    fun clearCachedReleaseMetadata() {
        prefs.edit()
            .remove(KEY_ETAG)
            .remove(KEY_RELEASES_JSON)
            .remove(KEY_PENDING_UPDATE_VERSION_NAME)
            .apply()
    }

    private fun putNullableTrimmed(key: String, value: String?) {
        val cleaned = value?.trim()?.takeIf { it.isNotEmpty() }
        prefs.edit().apply {
            if (cleaned == null) remove(key) else putString(key, cleaned)
        }.apply()
    }

    companion object {
        const val PREFS_NAME = "update_preferences"

        private const val KEY_UPDATE_CHANNEL = "update_channel"
        private const val KEY_AUTO_CHECK_ENABLED = "auto_check_enabled"
        private const val KEY_LAST_CHECKED_AT_MS = "last_checked_at_ms"
        private const val KEY_RETRY_AFTER_UNTIL_MS = "retry_after_until_ms"
        private const val KEY_ETAG = "etag"
        private const val KEY_RELEASES_JSON = "releases_json"
        private const val KEY_PENDING_UPDATE_VERSION_NAME = "pending_update_version_name"
        private const val KEY_SKIPPED_VERSION_NAME = "skipped_version_name"
        private const val KEY_DEFERRED_NOTIFICATION_VERSION = "deferred_notification_version"
    }
}
