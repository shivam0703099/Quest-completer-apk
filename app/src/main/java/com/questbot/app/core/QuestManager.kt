package com.questbot.app.core

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.random.Random

class QuestManager(
    private val client: ClientQuest,
    initialQuests: List<Quest>
) {
    private val quests = LinkedHashMap<String, Quest>().apply {
        initialQuests.forEach { put(it.id, it) }
    }

    companion object {
        private val SUPPORTED_TASKS = listOf(
            "WATCH_VIDEO",
            "PLAY_ON_DESKTOP",
            "PLAY_ON_XBOX",
            "PLAY_ON_PLAYSTATION",
            "STREAM_ON_DESKTOP",
            "PLAY_ACTIVITY",
            "WATCH_VIDEO_ON_MOBILE",
            "ACHIEVEMENT_IN_ACTIVITY"
        )

        fun fromResponse(client: ClientQuest, response: JSONObject): QuestManager {
            if (!response.isNull("quest_enrollment_blocked_until")) {
                val until = response.optString("quest_enrollment_blocked_until")
                if (until.isNotBlank()) {
                    throw IllegalStateException("Quest enrollment is blocked until $until.")
                }
            }
            val parsed = Quest.parseList(response.optJSONArray("quests"))
            return QuestManager(client, parsed)
        }
    }

    fun filterQuestsValidToDo(): List<Quest> {
        return quests.values.filter { !it.isCompleted() && !it.isExpired() }
    }

    private suspend fun acceptQuest(quest: Quest, isAndroid: Boolean): Quest {
        val body = JSONObject().apply {
            put("location", if (isAndroid) 12 else 11)
            put("is_targeted", false)
            put("metadata_sealed", JSONObject.NULL)
            if (quest.trafficMetadataRaw != null) {
                put("traffic_metadata_raw", quest.trafficMetadataRaw)
            }
            if (quest.trafficMetadataSealed != null) {
                put("traffic_metadata_sealed", quest.trafficMetadataSealed)
            }
        }
        val res = client.rest.postJsonObject(
            path = "/quests/${quest.id}/enroll",
            body = body,
            isAndroidRequest = isAndroid
        )
        quest.userStatus = res
        return quest
    }

    suspend fun doingQuest(quest: Quest) {
        currentCoroutineContext().ensureActive()
        val questName = quest.questName
        val tasks = quest.tasks

        val hasMobileVideo = tasks.has("WATCH_VIDEO_ON_MOBILE") && !tasks.isNull("WATCH_VIDEO_ON_MOBILE")
        val hasDesktopVideo = tasks.has("WATCH_VIDEO") && !tasks.isNull("WATCH_VIDEO")
        val isAndroid = hasMobileVideo && !hasDesktopVideo

        if (!quest.isEnrolled()) {
            LogBus.info("Enrolling in quest \"$questName\" (${if (isAndroid) "Android" else "Desktop"} version)...")
            try {
                acceptQuest(quest, isAndroid)
            } catch (e: Exception) {
                LogBus.error("Failed to enroll in quest \"$questName\": ${e.message}")
                return
            }
        } else {
            LogBus.info("Already enrolled in quest \"$questName\".")
        }

        val taskName = SUPPORTED_TASKS.firstOrNull { tasks.has(it) && !tasks.isNull(it) }
        if (taskName == null) {
            LogBus.warn("Unknown quest type for \"$questName\". Use the Discord desktop app to complete it.")
            return
        }

        val taskObj = tasks.optJSONObject(taskName)
        val secondsNeeded = taskObj?.optInt("target", 0) ?: 0
        val secondsDone = quest.progressValue(taskName)
        val applicationName = quest.applicationName

        when (taskName) {
            "WATCH_VIDEO", "WATCH_VIDEO_ON_MOBILE" -> {
                doingWatchVideoQuest(quest, questName, secondsNeeded, secondsDone)
            }

            "PLAY_ON_XBOX", "PLAY_ON_PLAYSTATION", "PLAY_ON_DESKTOP" -> {
                doingPlayOnPlatformQuest(quest, questName, secondsNeeded, taskName, applicationName)
            }

            "PLAY_ACTIVITY" -> {
                doingPlayActivityQuest(quest, questName, secondsNeeded, taskName, applicationName)
            }

            "STREAM_ON_DESKTOP" -> {
                LogBus.warn(
                    "STREAM_ON_DESKTOP is not supported outside the Discord desktop app (skipping \"$questName\")."
                )
            }

            "ACHIEVEMENT_IN_ACTIVITY" -> {
                doingAchievementInActivityQuest(quest, questName, secondsNeeded)
            }
        }
    }

    private suspend fun doingWatchVideoQuest(
        quest: Quest,
        questName: String,
        secondsNeeded: Int,
        initialSecondsDone: Double
    ) {
        val maxFuture = 10.0
        val speed = 7.0
        val intervalMs = 7_000L
        val enrolledAt = quest.enrolledAtMillis()
        var secondsDone = initialSecondsDone
        var completed = false

        LogBus.info("Spoofing video for \"$questName\" (${secondsNeeded}s target)...")

        while (true) {
            currentCoroutineContext().ensureActive()
            val maxAllowed = floor((System.currentTimeMillis() - enrolledAt) / 1000.0) + maxFuture
            val diff = maxAllowed - secondsDone
            val timestamp = secondsDone + speed

            if (diff >= speed) {
                val ts = min(secondsNeeded.toDouble(), timestamp + Random.nextDouble())
                val res = client.rest.postJsonObject(
                    path = "/quests/${quest.id}/video-progress",
                    body = JSONObject().put("timestamp", ts)
                )
                completed = !res.isNull("completed_at") && res.optString("completed_at", "").isNotBlank()
                secondsDone = min(secondsNeeded.toDouble(), timestamp)
                LogBus.info("Video progress \"$questName\": ${secondsDone.toInt()}/${secondsNeeded}s")
            }

            if (timestamp >= secondsNeeded) {
                break
            }
            delay(intervalMs)
        }

        if (!completed) {
            client.rest.postJsonObject(
                path = "/quests/${quest.id}/video-progress",
                body = JSONObject().put("timestamp", secondsNeeded)
            )
        }
        LogBus.success("Quest \"$questName\" completed!")
        client.emitQuestCompleted(quest.id, questName)
    }

    private suspend fun doingPlayOnPlatformQuest(
        quest: Quest,
        questName: String,
        secondsNeeded: Int,
        taskName: String,
        applicationName: String
    ) {
        val intervalMs = 20_000L
        while (!quest.isCompleted()) {
            currentCoroutineContext().ensureActive()
            val secondsDone = quest.progressValue(taskName)
            val res = client.rest.postJsonObject(
                path = "/quests/${quest.id}/heartbeat",
                body = JSONObject()
                    .put("application_id", quest.applicationId)
                    .put("terminal", false)
            )
            quest.userStatus = res
            val minsLeft = ceil((secondsNeeded - secondsDone) / 60.0).toInt().coerceAtLeast(0)
            LogBus.info("Spoofed game \"$applicationName\" ($questName). Wait ~$minsLeft more minute(s).")
            if (quest.isCompleted()) break
            delay(intervalMs)
        }

        val finalRes = client.rest.postJsonObject(
            path = "/quests/${quest.id}/heartbeat",
            body = JSONObject()
                .put("application_id", quest.applicationId)
                .put("terminal", true)
        )
        quest.userStatus = finalRes
        LogBus.success("Quest \"$questName\" completed!")
        client.emitQuestCompleted(quest.id, questName)
    }

    private suspend fun doingPlayActivityQuest(
        quest: Quest,
        questName: String,
        secondsNeeded: Int,
        taskName: String,
        applicationName: String
    ) {
        val intervalMs = 20_000L
        val streamKey = "call:1:1"
        while (!quest.isCompleted()) {
            currentCoroutineContext().ensureActive()
            val secondsDone = quest.progressValue(taskName)
            val res = client.rest.postJsonObject(
                path = "/quests/${quest.id}/heartbeat",
                body = JSONObject()
                    .put("stream_key", streamKey)
                    .put("terminal", false)
            )
            quest.userStatus = res
            val minsLeft = ceil((secondsNeeded - secondsDone) / 60.0).toInt().coerceAtLeast(0)
            LogBus.info("Spoofed activity \"$applicationName\" ($questName). Wait ~$minsLeft more minute(s).")
            if (quest.isCompleted()) break
            delay(intervalMs)
        }

        val finalRes = client.rest.postJsonObject(
            path = "/quests/${quest.id}/heartbeat",
            body = JSONObject()
                .put("stream_key", streamKey)
                .put("terminal", true)
        )
        quest.userStatus = finalRes
        LogBus.success("Quest \"$questName\" completed!")
        client.emitQuestCompleted(quest.id, questName)
    }

    private suspend fun doingAchievementInActivityQuest(
        quest: Quest,
        questName: String,
        questTarget: Int
    ) {
        val applicationId = quest.applicationId
        val applicationName = quest.applicationName

        val authQuery = mapOf(
            "response_type" to "code",
            "client_id" to applicationId,
            "scope" to "identify applications.commands applications.entitlements",
            "state" to ""
        )
        val authBody = JSONObject().apply {
            put("permissions", "0")
            put("authorize", true)
            put("integration_type", 1)
            put("location_context", JSONObject().apply {
                put("guild_id", "10000")
                put("channel_id", "10000")
                put("channel_type", 10000)
            })
        }

        val res2 = client.rest.postJsonObject("/oauth2/authorize", authBody, authQuery)
        LogBus.info("Authorized application $applicationName")

        val location = res2.optString("location", "")
        val authCode = location.toHttpUrlOrNull()?.queryParameter("code")
        if (authCode.isNullOrBlank()) {
            LogBus.error("No auth code received for application $applicationName. Cannot complete quest.")
            return
        }

        val (activityToken, authError, activityReferrer) = client.rest.authorizeDiscordSays(
            applicationId = applicationId,
            questId = quest.id,
            authCode = authCode
        )
        if (authError != null || activityToken.isNullOrBlank()) {
            LogBus.error("Failed to authorize with Discord Says for $applicationName: $authError")
            return
        }

        val (success, progressError) = client.rest.progressDiscordSays(
            applicationId = applicationId,
            questId = quest.id,
            authToken = activityToken,
            questTarget = questTarget,
            activityReferrer = activityReferrer
        )
        if (progressError != null || !success) {
            LogBus.error("Failed to progress quest with Discord Says for $applicationName: $progressError")
            return
        }

        try {
            val tokensArray = client.rest.getJsonArray("/oauth2/tokens")
            for (i in 0 until tokensArray.length()) {
                val entry = tokensArray.optJSONObject(i) ?: continue
                val appId = entry.optJSONObject("application")?.optString("id", "")
                if (appId == applicationId) {
                    val tokenId = entry.optString("id", "")
                    if (tokenId.isNotBlank()) {
                        client.rest.delete("/oauth2/tokens/$tokenId")
                        LogBus.info("Deauthorized application $applicationName")
                    }
                    break
                }
            }
        } catch (e: Exception) {
            LogBus.warn("Failed to deauthorize token for $applicationName: ${e.message}")
        }

        LogBus.success("Quest \"$questName\" completed!")
        client.emitQuestCompleted(quest.id, questName)
    }
}
