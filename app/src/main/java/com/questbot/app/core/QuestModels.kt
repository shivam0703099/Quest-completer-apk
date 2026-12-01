package com.questbot.app.core

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.OffsetDateTime

data class Quest(
    val id: String,
    val raw: JSONObject
) {
    val config: JSONObject
        get() = raw.optJSONObject("config") ?: JSONObject()

    var userStatus: JSONObject?
        get() = if (raw.isNull("user_status")) null else raw.optJSONObject("user_status")
        set(value) {
            if (value == null) {
                raw.put("user_status", JSONObject.NULL)
            } else {
                raw.put("user_status", value)
            }
        }

    val questName: String
        get() = config.optJSONObject("messages")?.optString("quest_name", id) ?: id

    val applicationId: String
        get() = config.optJSONObject("application")?.optString("id", "") ?: ""

    val applicationName: String
        get() = config.optJSONObject("application")?.optString("name", "Unknown App") ?: "Unknown App"

    val trafficMetadataRaw: String?
        get() = if (raw.has("traffic_metadata_raw") && !raw.isNull("traffic_metadata_raw")) {
            raw.optString("traffic_metadata_raw")
        } else null

    val trafficMetadataSealed: String?
        get() = if (raw.has("traffic_metadata_sealed") && !raw.isNull("traffic_metadata_sealed")) {
            raw.optString("traffic_metadata_sealed")
        } else null

    val tasks: JSONObject
        get() = config.optJSONObject("task_config_v2")?.optJSONObject("tasks") ?: JSONObject()

    fun isExpired(nowMillis: Long = System.currentTimeMillis()): Boolean {
        val expiresAtStr = config.optString("expires_at", "")
        if (expiresAtStr.isBlank()) return false
        val expiresAtMs = parseIsoMillis(expiresAtStr) ?: return false
        return nowMillis > expiresAtMs
    }

    fun isCompleted(): Boolean {
        val status = userStatus ?: return false
        return !status.isNull("completed_at") && status.optString("completed_at", "").isNotBlank()
    }

    fun isEnrolled(): Boolean {
        val status = userStatus ?: return false
        return !status.isNull("enrolled_at") && status.optString("enrolled_at", "").isNotBlank()
    }

    fun hasClaimedRewards(): Boolean {
        val status = userStatus ?: return false
        return !status.isNull("claimed_at") && status.optString("claimed_at", "").isNotBlank()
    }

    fun enrolledAtMillis(): Long {
        val enrolledStr = userStatus?.optString("enrolled_at", "") ?: ""
        return parseIsoMillis(enrolledStr) ?: System.currentTimeMillis()
    }

    fun progressValue(taskName: String): Double {
        val progressObj = userStatus?.optJSONObject("progress") ?: return 0.0
        val taskObj = progressObj.optJSONObject(taskName) ?: return 0.0
        return taskObj.optDouble("value", 0.0)
    }

    companion object {
        fun parseIsoMillis(iso: String): Long? {
            if (iso.isBlank()) return null
            return try {
                Instant.parse(iso).toEpochMilli()
            } catch (_: Exception) {
                try {
                    OffsetDateTime.parse(iso).toInstant().toEpochMilli()
                } catch (_: Exception) {
                    null
                }
            }
        }

        fun parseList(array: JSONArray?): List<Quest> {
            if (array == null) return emptyList()
            val list = ArrayList<Quest>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id", "")
                if (id.isNotBlank()) {
                    list.add(Quest(id, obj))
                }
            }
            return list
        }
    }
}
