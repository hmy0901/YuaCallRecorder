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
import com.hmy0901.yuacallrecorder.model.NlsReasonCode
import com.hmy0901.yuacallrecorder.rules.CallNotificationMatcher
import com.hmy0901.yuacallrecorder.rules.ContactRuleStore

class LineCallNotificationListener : NotificationListenerService() {
    private val matcher = CallNotificationMatcher()
    private val ruleStore by lazy { ContactRuleStore(applicationContext) }

    override fun onListenerConnected() {
        super.onListenerConnected()
        NlsDiagnostics.setListenerConnected(true)
    }

    override fun onListenerDisconnected() {
        NlsDiagnostics.setListenerConnected(false)
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            val sourcePackage = sbn.packageName
            if (!matcher.acceptsPackage(sourcePackage)) {
                NlsDiagnostics.record(this, NlsReasonCode.IGNORED_NOT_LINE)
                return
            }
            if (!isCandidatePromptEnabled(this)) {
                NlsDiagnostics.record(this, NlsReasonCode.PROMPT_DISABLED)
                return
            }
            if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                NlsDiagnostics.record(this, NlsReasonCode.NO_POST_NOTIF_PERM)
                return
            }
            val manager = getSystemService(NotificationManager::class.java)
            if (!manager.areNotificationsEnabled()) {
                NlsDiagnostics.record(this, NlsReasonCode.APP_NOTIFICATIONS_DISABLED)
                return
            }
            if (!NlsDiagnostics.isCandidateChannelEnabled(this)) {
                NlsDiagnostics.record(this, NlsReasonCode.CHANNEL_BLOCKED)
                return
            }

            val notification = sbn.notification
            if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) {
                NlsDiagnostics.record(this, NlsReasonCode.GROUP_SUMMARY)
                return
            }
            val isCallCategory = notification.category == Notification.CATEGORY_CALL
            val extras = notification.extras
            if (extras == null) {
                NlsDiagnostics.record(this, NlsReasonCode.MISSING_EXTRAS)
                return
            }
            val isCallStyle = extras.getString(Notification.EXTRA_TEMPLATE) == Notification.CallStyle::class.java.name
            if (!isCallCategory && !isCallStyle) {
                NlsDiagnostics.record(this, NlsReasonCode.MISSING_CALL_CATEGORY)
                return
            }

            // Call direction uses the public CallStyle signal. Ongoing can mean either direction.
            if (!isCallStyle) {
                NlsDiagnostics.record(this, NlsReasonCode.NOT_CALL_STYLE)
                return
            }
            if (Build.VERSION.SDK_INT < 34) {
                NlsDiagnostics.record(this, NlsReasonCode.UNSUPPORTED_API_LEVEL)
                return
            }
            val callType = extras.getInt(Notification.EXTRA_CALL_TYPE)
            if (callType != Notification.CallStyle.CALL_TYPE_INCOMING) {
                NlsDiagnostics.record(this, NlsReasonCode.NOT_INCOMING_CALL_TYPE)
                return
            }

            val caller = extras.getParcelable(Notification.EXTRA_CALL_PERSON, Person::class.java)
            if (caller == null) {
                NlsDiagnostics.record(this, NlsReasonCode.MISSING_CALL_PERSON)
                return
            }
            val people = extras.getParcelableArrayList(Notification.EXTRA_PEOPLE_LIST, Person::class.java).orEmpty()
            val alias = caller.name?.toString()
            val key = caller.key
            if (people.size > 1 || people.any { it.key != key || it.name?.toString() != alias }) {
                NlsDiagnostics.record(this, NlsReasonCode.AMBIGUOUS_PEOPLE)
                return
            }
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
            if (candidate == null) {
                NlsDiagnostics.record(this, NlsReasonCode.NO_EXACT_RULE)
                return
            }
            // This listener only posts an activity prompt. A user must open it to start any consent flow.
            when {
                candidate.confidence == CandidateConfidence.EXACT_USER_CONFIRMED_ALIAS -> {
                    postPrompt(manager)
                    NlsDiagnostics.record(this, NlsReasonCode.RULE_MATCHED_POSTED)
                }
                candidate.reasonCode == "MULTIPLE_RULES" ->
                    NlsDiagnostics.record(this, NlsReasonCode.AMBIGUOUS_RULE_MATCH)
                candidate.reasonCode == "DIRECTION_DISABLED" ->
                    NlsDiagnostics.record(this, NlsReasonCode.DIRECTION_DISABLED)
                candidate.reasonCode == "MISSING_OR_MASKED_IDENTITY" ->
                    NlsDiagnostics.record(this, NlsReasonCode.MASKED_OR_MISSING_IDENTITY)
                else -> NlsDiagnostics.record(this, NlsReasonCode.NO_EXACT_RULE)
            }
        } catch (_: Exception) {
            NlsDiagnostics.record(this, NlsReasonCode.PROCESSING_ERROR)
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
