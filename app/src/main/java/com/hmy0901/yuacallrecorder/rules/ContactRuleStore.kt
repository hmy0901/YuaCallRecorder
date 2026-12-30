package com.hmy0901.yuacallrecorder.rules

import android.content.Context
import com.hmy0901.yuacallrecorder.model.ContactRule
import com.hmy0901.yuacallrecorder.storage.isOpaqueUuid
import com.hmy0901.yuacallrecorder.storage.isRealDirectory
import com.hmy0901.yuacallrecorder.storage.isRegularFile
import com.hmy0901.yuacallrecorder.storage.writeAtomicText
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** [baseDir] is the private automation directory, independent of the recording repository. */
class ContactRuleStore(private val baseDir: File) {
    constructor(
        context: Context,
        baseDir: File = File(context.noBackupFilesDir, "automation")
    ) : this(baseDir)

    private val rulesFile = File(baseDir, "rules.json")

    fun loadRules(): List<ContactRule> = synchronized(lock) { readRules() }

    fun upsertRule(rule: ContactRule): Result<Unit> = synchronized(lock) {
        runCatching {
            requireValidRule(rule)
            val rules = readRules().associateByTo(linkedMapOf(), ContactRule::ruleId)
            rules[rule.ruleId] = rule
            writeRules(rules.values)
        }
    }

    fun setEnabled(ruleId: String, enabled: Boolean): Result<Boolean> = synchronized(lock) {
        runCatching {
            require(isOpaqueUuid(ruleId)) { "INVALID_RULE_ID" }
            val rules = readRules()
            val rule = rules.find { it.ruleId == ruleId } ?: return@runCatching false
            if (rule.enabled != enabled) {
                writeRules(rules.map { if (it.ruleId == ruleId) it.copy(enabled = enabled) else it })
            }
            true
        }
    }

    fun deleteRule(ruleId: String): Result<Boolean> = synchronized(lock) {
        runCatching {
            require(isOpaqueUuid(ruleId)) { "INVALID_RULE_ID" }
            val rules = readRules()
            val remaining = rules.filterNot { it.ruleId == ruleId }
            if (remaining.size == rules.size) return@runCatching false
            writeRules(remaining)
            true
        }
    }

    private fun readRules(): List<ContactRule> {
        if (Files.notExists(baseDir.toPath(), NOFOLLOW_LINKS)) return emptyList()
        if (!baseDir.isRealDirectory()) throw IOException("INVALID_RULES_DIRECTORY")
        if (Files.notExists(rulesFile.toPath(), NOFOLLOW_LINKS)) return emptyList()
        if (!rulesFile.isRegularFile()) throw IOException("INVALID_RULES_FILE")
        return try {
            val rules = JSONObject(rulesFile.readText()).getJSONArray("rules")
            List(rules.length()) { index ->
                val json = rules.getJSONObject(index)
                ContactRule(
                    ruleId = json.getString("ruleId"),
                    displayAlias = json.getString("displayAlias"),
                    enabled = json.getBoolean("enabled"),
                    allowIncoming = json.getBoolean("allowIncoming"),
                    allowOutgoing = json.getBoolean("allowOutgoing"),
                    exactKeyOrAlias = json.getString("exactKeyOrAlias"),
                    verifiedStableId = json.getBoolean("verifiedStableId")
                ).also(::requireValidRule)
            }.also {
                require(it.distinctBy(ContactRule::ruleId).size == it.size) { "DUPLICATE_RULE_ID" }
            }
        } catch (_: JSONException) {
            throw IOException("INVALID_RULES")
        } catch (_: IllegalArgumentException) {
            throw IOException("INVALID_RULES")
        }
    }

    private fun writeRules(rules: Collection<ContactRule>) {
        val array = JSONArray()
        for (rule in rules) {
            array.put(JSONObject()
                .put("ruleId", rule.ruleId)
                .put("displayAlias", rule.displayAlias)
                .put("enabled", rule.enabled)
                .put("allowIncoming", rule.allowIncoming)
                .put("allowOutgoing", rule.allowOutgoing)
                .put("exactKeyOrAlias", rule.exactKeyOrAlias)
                .put("verifiedStableId", rule.verifiedStableId))
        }
        Files.createDirectories(baseDir.toPath())
        if (!baseDir.isRealDirectory()) throw IOException("INVALID_RULES_DIRECTORY")
        writeAtomicText(rulesFile, JSONObject().put("rules", array).toString(2))
    }

    private fun requireValidRule(rule: ContactRule) {
        require(isOpaqueUuid(rule.ruleId)) { "INVALID_RULE_ID" }
        require(rule.displayAlias.isNotBlank() && rule.exactKeyOrAlias.isNotBlank()) { "EMPTY_RULE_IDENTITY" }
    }

    companion object {
        private val lock = Any()
    }
}
