package com.questbot.app.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class SavedAccount(
    val id: String,
    val label: String,
    val token: String,
    val enabled: Boolean = true
) {
    fun maskedToken(): String {
        val clean = token.trim()
        return if (clean.length <= 12) {
            "••••••••"
        } else {
            "${clean.take(6)}••••••${clean.takeLast(4)}"
        }
    }
}

class AccountStore(context: Context) {
    private val prefs = context.getSharedPreferences("quest_bot_prefs", Context.MODE_PRIVATE)

    companion object {
        private const val KEY_ACCOUNTS_JSON = "saved_accounts_json"
        private const val KEY_WEBHOOK = "webhook"
        private const val KEY_LEGACY_TOKEN = "token"
    }

    fun getAccounts(): List<SavedAccount> {
        val raw = prefs.getString(KEY_ACCOUNTS_JSON, null)
        if (raw.isNullOrBlank()) {
            // Migrate any single token saved from v1.0.0
            val legacyToken = prefs.getString(KEY_LEGACY_TOKEN, null)?.trim()
            if (!legacyToken.isNullOrBlank()) {
                val migrated = listOf(
                    SavedAccount(
                        id = UUID.randomUUID().toString(),
                        label = "Account 1",
                        token = legacyToken,
                        enabled = true
                    )
                )
                saveAccounts(migrated)
                prefs.edit().remove(KEY_LEGACY_TOKEN).apply()
                return migrated
            }
            return emptyList()
        }

        return try {
            val array = JSONArray(raw)
            val list = ArrayList<SavedAccount>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val token = obj.optString("token", "").trim()
                if (token.isBlank()) continue
                list.add(
                    SavedAccount(
                        id = obj.optString("id", UUID.randomUUID().toString()),
                        label = obj.optString("label", "Account ${i + 1}"),
                        token = token,
                        enabled = obj.optBoolean("enabled", true)
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveAccounts(accounts: List<SavedAccount>) {
        val array = JSONArray()
        accounts.forEach { acc ->
            array.put(
                JSONObject().apply {
                    put("id", acc.id)
                    put("label", acc.label)
                    put("token", acc.token)
                    put("enabled", acc.enabled)
                }
            )
        }
        prefs.edit().putString(KEY_ACCOUNTS_JSON, array.toString()).apply()
    }

    fun addAccounts(rawLabel: String, rawTokensInput: String): Int {
        val existing = getAccounts().toMutableList()
        val existingTokens = existing.map { it.token }.toHashSet()
        val tokens = rawTokensInput
            .lines()
            .map { it.trim().removeSurrounding("\"").removeSurrounding("'") }
            .filter { it.isNotBlank() }

        var addedCount = 0
        for (token in tokens) {
            if (existingTokens.contains(token)) continue
            val nextIndex = existing.size + 1
            val label = when {
                rawLabel.isBlank() -> "Account $nextIndex"
                tokens.size == 1 -> rawLabel.trim()
                else -> "${rawLabel.trim()} #${addedCount + 1}"
            }
            existing.add(
                SavedAccount(
                    id = UUID.randomUUID().toString(),
                    label = label,
                    token = token,
                    enabled = true
                )
            )
            existingTokens.add(token)
            addedCount++
        }
        if (addedCount > 0) {
            saveAccounts(existing)
        }
        return addedCount
    }

    fun setAccountEnabled(id: String, enabled: Boolean) {
        val updated = getAccounts().map { acc ->
            if (acc.id == id) acc.copy(enabled = enabled) else acc
        }
        saveAccounts(updated)
    }

    fun removeAccount(id: String) {
        val updated = getAccounts().filterNot { it.id == id }
        saveAccounts(updated)
    }

    fun getWebhook(): String = prefs.getString(KEY_WEBHOOK, "").orEmpty()

    fun saveWebhook(webhook: String) {
        prefs.edit().putString(KEY_WEBHOOK, webhook.trim()).apply()
    }
}
