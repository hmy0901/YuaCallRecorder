package com.hmy0901.yuacallrecorder.update

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.hmy0901.yuacallrecorder.MainActivity
import com.hmy0901.yuacallrecorder.audio.RecordingSessionController

/**
 * Low-intrusion update availability notifier using a dedicated channel (`yua_update_available`).
 *
 * Guarantees:
 * - Never posts while a recording session is active.
 * - Never posts without `POST_NOTIFICATIONS` permission or when the user disabled notifications.
 * - Respects user-skipped and deferred-notification versions.
 * - Uses silent `IMPORTANCE_DEFAULT` + `VISIBILITY_PRIVATE` and a distinct notification ID so it
 *   never interferes with the ongoing foreground recording service notification.
 * - Copy never implies automatic download or automatic installation.
 */
object UpdateCheckNotifier {
    const val NOTIFICATION_CHANNEL_ID = "yua_update_available"
    const val NOTIFICATION_ID = 1501
    const val EXTRA_OPEN_UPDATE_PANEL = "extra_open_update_panel"
    const val EXTRA_UPDATE_VERSION_NAME = "extra_update_version_name"

    private const val REQ_CODE_OPEN_UPDATE_PANEL = 2501
    private const val CHANNEL_NAME_ZH_TW = "應用程式更新提醒"
    private const val CHANNEL_DESC_ZH_TW =
        "偵測到新版本時提供低干擾提醒，不會自動下載或安裝更新。"

    /**
     * Posts a quiet, clickable notification informing the user that [versionName] is available.
     *
     * @return `true` if the notification was posted, `false` if suppressed by permission,
     *         active recording, user preference, or disabled channel.
     */
    fun notifyUpdateAvailable(
        context: Context,
        versionName: String,
        isPrerelease: Boolean,
        preferences: UpdatePreferences = UpdatePreferences(context),
        isRecording: Boolean = RecordingSessionController.isRecording()
    ): Boolean {
        val cleanVersion = versionName.trim()
        if (cleanVersion.isEmpty()) return false
        if (isRecording) return false
        if (preferences.isNotificationSuppressedFor(cleanVersion)) return false
        if (!hasNotificationPermission(context)) return false

        val notificationManager =
            context.getSystemService(NotificationManager::class.java) ?: return false
        if (!notificationManager.areNotificationsEnabled()) return false

        ensureNotificationChannel(notificationManager)
        val channel = notificationManager.getNotificationChannel(NOTIFICATION_CHANNEL_ID)
        if (channel != null && channel.importance == NotificationManager.IMPORTANCE_NONE) {
            return false
        }

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_UPDATE_PANEL, true)
            putExtra(EXTRA_UPDATE_VERSION_NAME, cleanVersion)
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            REQ_CODE_OPEN_UPDATE_PANEL,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = if (isPrerelease) {
            "發現新的預覽版更新（$cleanVersion）"
        } else {
            "發現新的正式版更新（$cleanVersion）"
        }
        val body = "點一下開啟 App 查看版本說明，確認後可手動下載並安裝更新。"

        val notification = NotificationCompat.Builder(context, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)
            .build()

        return try {
            notificationManager.notify(NOTIFICATION_ID, notification)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    /** Cancels any active update availability notification without affecting recording notices. */
    fun cancelUpdateNotification(context: Context) {
        val notificationManager =
            context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { notificationManager.cancel(NOTIFICATION_ID) }
    }

    private fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun ensureNotificationChannel(notificationManager: NotificationManager) {
        if (notificationManager.getNotificationChannel(NOTIFICATION_CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            NOTIFICATION_CHANNEL_ID,
            CHANNEL_NAME_ZH_TW,
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = CHANNEL_DESC_ZH_TW
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        notificationManager.createNotificationChannel(channel)
    }
}
