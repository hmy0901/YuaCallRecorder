package com.hmy0901.yuacallrecorder.rules

import com.hmy0901.yuacallrecorder.model.CallCandidate
import com.hmy0901.yuacallrecorder.model.CallDirection
import com.hmy0901.yuacallrecorder.model.CandidateConfidence
import com.hmy0901.yuacallrecorder.model.ContactRule

class CallNotificationMatcher(allowedPackages: Set<String> = setOf(LINE_PACKAGE)) {
    private val allowedPackages = allowedPackages.toSet()

    fun acceptsPackage(packageName: String): Boolean = packageName in allowedPackages

    /** A returned candidate is solely for a prompt that requires a user tap. */
    fun match(
        packageName: String,
        observedAtElapsedMs: Long,
        isCallCategory: Boolean,
        callStyleType: Int?,
        direction: CallDirection,
        rules: List<ContactRule>,
        alias: String? = null,
        personKey: String? = null
    ): CallCandidate? {
        if (!acceptsPackage(packageName)) return null
        val knownStyleType = callStyleType?.takeIf { it in 1..3 }
        if (!isCallCategory && knownStyleType == null) return null

        fun candidate(confidence: CandidateConfidence, reason: String, ruleId: String? = null) =
            CallCandidate(
                packageName, observedAtElapsedMs, isCallCategory, knownStyleType,
                ruleId, direction, confidence, reason
            )

        if (direction == CallDirection.UNKNOWN) {
            return candidate(CandidateConfidence.UNVERIFIED_NOTIFICATION, "UNKNOWN_DIRECTION")
        }
        if ((alias == null && personKey == null) ||
            (alias != null && !hasIdentity(alias)) ||
            (personKey != null && !hasIdentity(personKey))
        ) {
            return candidate(CandidateConfidence.UNVERIFIED_NOTIFICATION, "MISSING_OR_MASKED_IDENTITY")
        }
        val active = rules.filter(ContactRule::enabled)
        val matches = active.filter { rule ->
            val identity = if (rule.verifiedStableId) personKey else alias
            identity != null && identity == rule.exactKeyOrAlias
        }

        // Evaluate identity conflicts before direction so a direction toggle cannot resolve a duplicate.
        val conflictingAlias = alias != null && matches.isNotEmpty() && active.count { rule ->
            rule.displayAlias == alias || (!rule.verifiedStableId && rule.exactKeyOrAlias == alias)
        } > 1
        if (matches.size > 1 || conflictingAlias) {
            return candidate(CandidateConfidence.AMBIGUOUS, "MULTIPLE_RULES")
        }
        val matched = matches.singleOrNull()
            ?: return candidate(CandidateConfidence.UNVERIFIED_NOTIFICATION, "NO_EXACT_IDENTITY")
        val allowed = when (direction) {
            CallDirection.INCOMING -> matched.allowIncoming
            CallDirection.OUTGOING -> matched.allowOutgoing
            CallDirection.UNKNOWN -> false
        }
        if (!allowed) {
            return candidate(CandidateConfidence.UNVERIFIED_NOTIFICATION, "DIRECTION_DISABLED")
        }
        return candidate(CandidateConfidence.EXACT_USER_CONFIRMED_ALIAS, "EXACT_RULE", matched.ruleId)
    }

    private fun hasIdentity(value: String): Boolean {
        val trimmed = value.trim()
        return trimmed.isNotEmpty() &&
            trimmed.none { it in "*＊•●…�" || it.isISOControl() } &&
            "..." !in trimmed &&
            trimmed.lowercase() !in maskedIdentities &&
            trimmed.any { it.isLetterOrDigit() || Character.isSurrogate(it) }
    }

    companion object {
        const val LINE_PACKAGE = "jp.naver.line.android"
        private val maskedIdentities = setOf(
            "unknown", "unknown caller", "private number", "redacted", "[redacted]",
            "<redacted>", "hidden", "masked", "anonymous",
            "未知", "不明", "未知來電", "隱藏", "已遮蔽", "不明來電", "通知內容已隱藏"
        )
    }
}
