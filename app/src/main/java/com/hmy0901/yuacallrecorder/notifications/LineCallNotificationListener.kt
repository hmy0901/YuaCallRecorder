package com.hmy0901.yuacallrecorder.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.hmy0901.yuacallrecorder.MainActivity
import com.hmy0901.yuacallrecorder.R
import com.hmy0901.yuacallrecorder.model.CallDirection
import com.hmy0901.yuacallrecorder.model.CandidateConfidence
import com.hmy0901.yuacallrecorder.rules.CallNotificationMatcher
import com.hmy0901.yuacallrecorder.rules.ContactRuleStore

class LineCallNotificationListener : NotificationListenerService() {
    private val matcher = CallNotificationMatcher()
    private val ruleStore by lazy { ContactRuleStore(applicationContext) }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val sourcePackage = sbn.packageName
        if (!matcher.acceptsPackage(sourcePackage)) return
        if (!isCandidatePromptEnabled(this)) return
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val manager = getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return

        try {
            val notification = sbn.notification
            if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
            val isCallCategory = notification.category == Notification.CATEGORY_CALL
            val extras = notification.extras ?: return
            val isCallStyle = extras.getString(Notification.EXTRA_TEMPLATE) == Notification.CallStyle::class.java.name
            if (!isCallCategory && !isCallStyle) return

            // Call direction uses the public CallStyle signal. Ongoing can mean either direction.
            if (!isCallStyle || Build.VERSION.SDK_INT < 34) return
            val callType = extras.getInt(Notification.EXTRA_CALL_TYPE)
            if (callType != Notification.CallStyle.CALL_TYPE_INCOMING) return

            val caller = extras.getParcelable(Notification.EXTRA_CALL_PERSON, Person::class.java) ?: return
            val people = extras.getParcelableArrayList(Notification.EXTRA_PEOPLE_LIST, Person::class.java).orEmpty()
            val alias = caller.name?.toString()
            val key = caller.key
            if (people.size > 1 || people.any { it.key != key || it.name?.toString() != alias }) return
            val candidate = matcher.match(
                packageName = sourcePackage,
                observedAtElapsedMs = SystemClock.elapsedRealtime(),
                isCallCategory = isCallCategory,
                callStyleType = callType,
                direction = CallDirection.INCOMING,
                rules = ruleStore.loadRules(),
                alias = alias,
                personKey = key
            )
            // This listener only posts an activity prompt. A user must open it to start any consent flow.
            if (candidate?.confidence == CandidateConfidence.EXACT_USER_CONFIRMED_ALIAS) {
                postPrompt(manager)
            }
        } catch (_: Exception) {
            // Malformed notification data, unreadable rules, or revoked permissions suppress the prompt.
        }
    }

    private fun postPrompt(manager: NotificationManager) {
        manager.createNotificationChannel(NotificationChannel(
            CANDIDATE_CHANNEL_ID,
            getString(R.string.candidate_channel_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = getString(R.string.candidate_channel_desc)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        })
        val openActivity = PendingIntent.getActivity(
            this,
            CANDIDATE_NOTIFICATION_ID,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE
        )
        val prompt = Notification.Builder(this, CANDIDATE_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(getString(R.string.candidate_channel_name))
            .setContentText("點一下開啟 App，確認後手動開始錄音。")
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(openActivity)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000L)
            .build()
        manager.notify(CANDIDATE_NOTIFICATION_ID, prompt)
    }

    companion object {
        const val CANDIDATE_CHANNEL_ID = "candidate_channel"
        private const val CANDIDATE_NOTIFICATION_ID = 1401
        private const val PREFERENCES_NAME = "notification_automation"
        private const val PROMPT_ENABLED_KEY = "candidate_prompt_enabled"

        fun isCandidatePromptEnabled(context: Context): Boolean =
            context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
                .getBoolean(PROMPT_ENABLED_KEY, false)

        fun setCandidatePromptEnabled(context: Context, enabled: Boolean) {
            context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(PROMPT_ENABLED_KEY, enabled).apply()
            if (!enabled) {
                context.getSystemService(NotificationManager::class.java).cancel(CANDIDATE_NOTIFICATION_ID)
            }
        }
    }
}
