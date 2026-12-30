package com.hmy0901.yuacallrecorder.rules

import com.hmy0901.yuacallrecorder.model.ContactRule
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ContactRuleStoreTest {
    @get:Rule val temporaryFolder = TemporaryFolder()
    private lateinit var ruleDirectory: File
    private lateinit var store: ContactRuleStore

    @Before
    fun setUp() {
        ruleDirectory = File(temporaryFolder.root, "automation")
        store = ContactRuleStore(ruleDirectory)
    }

    @Test
    fun emptyStoreDoesNotCreateFiles() {
        assertTrue(store.loadRules().isEmpty())
        assertFalse(ruleDirectory.exists())
    }

    @Test
    fun upsertReplacesByOpaqueIdAndRoundTripsAllFields() {
        val first = rule("完整別名")
        val second = rule("另一個別名").copy(exactKeyOrAlias = "person:opaque-key", verifiedStableId = true)
        store.upsertRule(first).getOrThrow()
        store.upsertRule(second).getOrThrow()

        val replacement = first.copy(displayAlias = "更新別名", enabled = false)
        store.upsertRule(replacement).getOrThrow()
        assertEquals(listOf(replacement, second), ContactRuleStore(ruleDirectory).loadRules())

        val file = File(ruleDirectory, "rules.json")
        val json = JSONObject(file.readText()).getJSONArray("rules").getJSONObject(1)
        assertEquals(second.ruleId, json.getString("ruleId"))
        assertTrue(json.getBoolean("allowOutgoing"))
        assertFalse(json.getBoolean("allowIncoming"))
        assertTrue(json.getBoolean("verifiedStableId"))
        assertFalse(File(ruleDirectory, "rules.json.tmp").exists())
    }

    @Test
    fun toggleAndDeleteOnlyAffectTheSelectedRuleAndPreserveRecordings() {
        val recording = temporaryFolder.newFolder("recordings")
        val sentinel = File(recording, "manifest.json").apply { writeText("private recording") }
        val first = rule("一")
        val second = rule("二")
        store.upsertRule(first).getOrThrow()
        store.upsertRule(second).getOrThrow()

        assertTrue(store.setEnabled(first.ruleId, false).getOrThrow())
        assertEquals(listOf(first.copy(enabled = false), second), store.loadRules())
        assertTrue(store.deleteRule(first.ruleId).getOrThrow())
        assertFalse(store.deleteRule(first.ruleId).getOrThrow())
        assertFalse(store.setEnabled(first.ruleId, true).getOrThrow())
        assertEquals(listOf(second), store.loadRules())
        assertEquals("private recording", sentinel.readText())
    }

    @Test
    fun invalidRulesAndBlockedTemporaryWritePreserveLastCommittedRules() {
        val first = rule("完整別名")
        store.upsertRule(first).getOrThrow()
        assertTrue(store.upsertRule(first.copy(ruleId = "name-as-id")).isFailure)
        assertTrue(store.upsertRule(first.copy(exactKeyOrAlias = " ")).isFailure)
        assertTrue(store.deleteRule("../recordings").isFailure)

        val temp = File(ruleDirectory, "rules.json.tmp")
        assertTrue(temp.mkdir())
        File(temp, "obstruction").writeText("x")
        assertTrue(store.setEnabled(first.ruleId, false).isFailure)
        assertEquals(listOf(first), store.loadRules())
    }

    @Test
    fun corruptRulesCannotBeUsedOrSilentlyOverwritten() {
        assertTrue(ruleDirectory.mkdir())
        val file = File(ruleDirectory, "rules.json")
        val invalid = """{"rules":[{"ruleId":"invalid"}]}"""
        file.writeText(invalid)
        assertThrows(IOException::class.java) { store.loadRules() }
        assertTrue(store.upsertRule(rule("新規則")).isFailure)
        assertEquals(invalid, file.readText())
    }

    @Test
    fun rulesDirectoryCannotRedirectWritesIntoRecordings() {
        val recordingDirectory = temporaryFolder.newFolder("recordings")
        Files.createSymbolicLink(ruleDirectory.toPath(), recordingDirectory.toPath())
        assertTrue(store.upsertRule(rule("私有別名")).isFailure)
        assertThrows(IOException::class.java) { store.loadRules() }
        assertEquals(emptyList<String>(), recordingDirectory.list()!!.toList())
    }

    @Test
    fun concurrentStoresDoNotLoseUpserts() {
        val rules = List(12) { rule("name-$it") }
        val executor = Executors.newFixedThreadPool(4)
        try {
            val futures = rules.map { rule ->
                executor.submit { ContactRuleStore(ruleDirectory).upsertRule(rule).getOrThrow() }
            }
            futures.forEach { it.get(5, TimeUnit.SECONDS) }
            assertEquals(rules.toSet(), store.loadRules().toSet())
        } finally {
            executor.shutdownNow()
        }
    }

    private fun rule(alias: String) = ContactRule(
        ruleId = UUID.randomUUID().toString(),
        displayAlias = alias,
        enabled = true,
        allowIncoming = false,
        allowOutgoing = true,
        exactKeyOrAlias = alias
    )
}
