package com.hmy0901.yuacallrecorder.rules

import com.hmy0901.yuacallrecorder.model.CallCandidate
import com.hmy0901.yuacallrecorder.model.CallDirection
import com.hmy0901.yuacallrecorder.model.CandidateConfidence
import com.hmy0901.yuacallrecorder.model.ContactRule
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CallNotificationMatcherTest {
    private val matcher = CallNotificationMatcher()
    private val rule = aliasRule("Alice")

    @Test
    fun rejectsNonLinePackageAndLookalikesBeforeConsideringCandidate() {
        for (packageName in listOf("com.example.chat", "jp.naver.line.android.clone", "JP.NAVER.LINE.ANDROID")) {
            assertNull(match(packageName = packageName))
        }
        val custom = CallNotificationMatcher(setOf("example.authorized"))
        assertNull(match(matcher = custom))
        assertEquals(rule.ruleId, match(packageName = "example.authorized", matcher = custom)?.matchedRuleId)
    }

    @Test
    fun rejectsNonCallWithoutRecognizedStyle() {
        for (type in listOf(null, 0, -1, 4)) {
            assertNull(match(isCallCategory = false, callStyleType = type))
        }
        assertEquals(rule.ruleId, match(isCallCategory = false, callStyleType = 1)?.matchedRuleId)
        assertEquals(rule.ruleId, match(isCallCategory = true, callStyleType = null)?.matchedRuleId)
    }

    @Test
    fun exactMatchReturnsOnlyTheOpaqueRuleIdAndCandidateMetadata() {
        val candidate = match()!!
        assertEquals(CandidateConfidence.EXACT_USER_CONFIRMED_ALIAS, candidate.confidence)
        assertEquals(rule.ruleId, candidate.matchedRuleId)
        assertEquals(CallDirection.INCOMING, candidate.direction)
        assertEquals(45_000L, candidate.observedAtElapsedMs)
        assertEquals(CallNotificationMatcher.LINE_PACKAGE, candidate.packageName)
        assertEquals("EXACT_RULE", candidate.reasonCode)
    }

    @Test
    fun aliasesAreNeverMatchedBySubstringCaseFoldingOrWhitespaceNormalization() {
        for (alias in listOf("Ali", "Incoming call from Alice", "ALICE", " Alice", "Alice ")) {
            val candidate = match(alias = alias)!!
            assertEquals(CandidateConfidence.UNVERIFIED_NOTIFICATION, candidate.confidence)
            assertNull(candidate.matchedRuleId)
        }
    }

    @Test
    fun duplicateAliasesStayAmbiguousEvenIfOnlyOneAllowsTheDirection() {
        val other = aliasRule("Alice").copy(allowIncoming = false, allowOutgoing = true)
        val conflicting = match(rules = listOf(rule, other))!!
        assertEquals(CandidateConfidence.AMBIGUOUS, conflicting.confidence)
        assertNull(conflicting.matchedRuleId)
        assertEquals(rule.ruleId, match(rules = listOf(rule, other.copy(enabled = false)))?.matchedRuleId)
        assertNull(match(rules = listOf(rule.copy(enabled = false)))?.matchedRuleId)
    }

    @Test
    fun conflictingAliasAndVerifiedKeyDoNotChooseOneRule() {
        val key = aliasRule("Bob").copy(exactKeyOrAlias = "person:bob", verifiedStableId = true)
        val candidate = match(rules = listOf(rule, key), personKey = key.exactKeyOrAlias)!!
        assertEquals(CandidateConfidence.AMBIGUOUS, candidate.confidence)
        assertNull(candidate.matchedRuleId)

        val sameName = key.copy(displayAlias = "Alice")
        val keyWithSameName = match(rules = listOf(rule, sameName), personKey = key.exactKeyOrAlias)!!
        assertEquals(CandidateConfidence.AMBIGUOUS, keyWithSameName.confidence)
        assertNull(keyWithSameName.matchedRuleId)

        val firstKey = rule.copy(verifiedStableId = true, exactKeyOrAlias = "person:alice")
        val matchingKeyWithDuplicateName =
            match(rules = listOf(firstKey, sameName), personKey = firstKey.exactKeyOrAlias)!!
        assertEquals(CandidateConfidence.AMBIGUOUS, matchingKeyWithDuplicateName.confidence)
        assertNull(matchingKeyWithDuplicateName.matchedRuleId)
    }

    @Test
    fun directionMustBeKnownAndExplicitlyAllowed() {
        val outgoing = rule.copy(allowIncoming = false, allowOutgoing = true)
        val rejected = listOf(
            match(direction = CallDirection.OUTGOING),
            match(direction = CallDirection.UNKNOWN, rules = listOf(rule.copy(allowOutgoing = true))),
            match(direction = CallDirection.INCOMING, rules = listOf(outgoing))
        )
        for (candidate in rejected) {
            assertNotNull(candidate)
            assertEquals(CandidateConfidence.UNVERIFIED_NOTIFICATION, candidate?.confidence)
            assertNull(candidate?.matchedRuleId)
        }
        assertEquals(rule.ruleId, match(direction = CallDirection.OUTGOING, rules = listOf(outgoing))?.matchedRuleId)
    }

    @Test
    fun aPersonKeyCanOnlyMatchAStableIdRule() {
        val verified = rule.copy(exactKeyOrAlias = "Person:stable-key", verifiedStableId = true)
        assertEquals(verified.ruleId, match(alias = null, personKey = "Person:stable-key", rules = listOf(verified))?.matchedRuleId)
        assertNull(match(alias = null, personKey = "person:stable-key", rules = listOf(verified))?.matchedRuleId)
        assertNull(match(alias = verified.exactKeyOrAlias, rules = listOf(verified))?.matchedRuleId)
        assertNull(match(alias = null, personKey = "Alice")?.matchedRuleId)
    }

    @Test
    fun blankAndMaskedValuesAreRejectedEvenWhenAStoredAliasIsIdentical() {
        for (value in listOf("", " ", "***", "Al…", "A•••e", "未知來電", "[redacted]")) {
            val candidate = match(alias = value, rules = listOf(aliasRule(value)))!!
            assertEquals(CandidateConfidence.UNVERIFIED_NOTIFICATION, candidate.confidence)
            assertNull(candidate.matchedRuleId)
        }
        assertNull(match(alias = null)?.matchedRuleId)
        val stable = rule.copy(verifiedStableId = true, exactKeyOrAlias = "person:id")
        assertNull(match(alias = "已遮蔽", personKey = "person:id", rules = listOf(stable))?.matchedRuleId)
    }

    private fun match(
        packageName: String = CallNotificationMatcher.LINE_PACKAGE,
        isCallCategory: Boolean = true,
        callStyleType: Int? = 1,
        direction: CallDirection = CallDirection.INCOMING,
        alias: String? = rule.exactKeyOrAlias,
        personKey: String? = null,
        rules: List<ContactRule> = listOf(rule),
        matcher: CallNotificationMatcher = this.matcher
    ): CallCandidate? = matcher.match(
        packageName = packageName,
        observedAtElapsedMs = 45_000L,
        isCallCategory = isCallCategory,
        callStyleType = callStyleType,
        direction = direction,
        rules = rules,
        alias = alias,
        personKey = personKey
    )

    private fun aliasRule(alias: String) = ContactRule(
        ruleId = UUID.randomUUID().toString(),
        displayAlias = alias,
        exactKeyOrAlias = alias
    )
}
