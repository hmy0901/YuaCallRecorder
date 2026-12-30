package com.hmy0901.yuacallrecorder.notifications

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import com.hmy0901.yuacallrecorder.model.NlsReasonCode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object NlsDiagnostics {
    private const val PREFERENCES_NAME = "nls_diag_counters"
    private val codesByWireName = NlsReasonCode.entries.associateBy(NlsReasonCode::wireName)
    private val countersLock = Any()

    private val _isListenerConnected = MutableStateFlow(false)
    val isListenerConnected: StateFlow<Boolean> = _isListenerConnected.asStateFlow()

    fun record(context: Context, reasonCode: NlsReasonCode) {
        synchronized(countersLock) {
            val preferences = context.applicationContext
                .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
            val counts = sanitizeCounts(preferences.all)
            val updatedCounts = incrementCount(counts, reasonCode)
            preferences.edit().putInt(reasonCode.wireName, updatedCounts.getValue(reasonCode)).apply()
        }
    }

    fun getCounts(context: Context): Map<NlsReasonCode, Int> =
        synchronized(countersLock) {
            sanitizeCounts(
                context.applicationContext
                    .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
                    .all
            )
        }

    fun reset(context: Context) {
        synchronized(countersLock) {
            context.applicationContext
                .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .apply()
        }
    }

    fun isCandidateChannelEnabled(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        val manager = context.getSystemService(NotificationManager::class.java) ?: return true
        return manager.getNotificationChannel(LineCallNotificationListener.CANDIDATE_CHANNEL_ID)
            ?.importance != NotificationManager.IMPORTANCE_NONE
    }

    internal fun sanitizeCounts(raw: Map<String, *>): Map<NlsReasonCode, Int> =
        raw.mapNotNull { (wireName, value) ->
            val reasonCode = codesByWireName[wireName] ?: return@mapNotNull null
            val count = value as? Int ?: return@mapNotNull null
            if (count < 0) return@mapNotNull null
            reasonCode to count
        }.toMap()

    internal fun incrementCount(
        counts: Map<NlsReasonCode, Int>,
        reasonCode: NlsReasonCode
    ): Map<NlsReasonCode, Int> {
        if (reasonCode !in NlsReasonCode.entries) return counts
        val current = counts[reasonCode]?.coerceAtLeast(0) ?: 0
        return counts + (reasonCode to if (current == Int.MAX_VALUE) Int.MAX_VALUE else current + 1)
    }

    internal fun resetCounts(): Map<NlsReasonCode, Int> = emptyMap()

    internal fun setListenerConnected(connected: Boolean) {
        _isListenerConnected.value = connected
    }
}
