package com.questbot.app.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient

class ClientQuest(
    private val accountLabel: String,
    private val token: String,
    private val validatedWebhookUrl: String?,
    httpClient: OkHttpClient,
    scope: CoroutineScope
) {
    val rest = DiscordRestClient(token, httpClient)
    private val gateway = DiscordGatewayClient(token, httpClient, scope)

    @Volatile
    private var loggedInUsername: String? = null

    suspend fun runAllQuestsForAccount() {
        try {
            val user = gateway.connectAndAwaitReady()
            loggedInUsername = user.username
            LogBus.success("[$accountLabel] Logged in as @${user.username}")

            LogBus.info("[$accountLabel] Fetching active quests...")
            val questsResponse = rest.getJsonObject("/quests/@me")
            val manager = QuestManager.fromResponse(this, questsResponse)
            val validQuests = manager.filterQuestsValidToDo()
            LogBus.info("[$accountLabel] Found ${validQuests.size} eligible quest(s) to do.")

            if (validQuests.isNotEmpty()) {
                coroutineScope {
                    validQuests.map { quest ->
                        async {
                            try {
                                manager.doingQuest(quest)
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (e: Exception) {
                                LogBus.error("[$accountLabel] Error on quest \"${quest.questName}\": ${e.message}")
                            }
                        }
                    }.awaitAll()
                }
            }

            LogBus.success("[$accountLabel] All quests processed. Disconnecting...")
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val msg = e.message ?: e.toString()
            LogBus.error("[$accountLabel] Error: $msg")
            sendWebhookMessage("[$accountLabel] Error during client connection: $msg")
            throw e
        } finally {
            destroy()
        }
    }

    suspend fun sendWebhookMessage(content: String) {
        rest.sendWebhookMessage(validatedWebhookUrl, content)
    }

    suspend fun emitQuestCompleted(questId: String, questName: String) {
        val who = loggedInUsername?.let { "@$it" } ?: accountLabel
        sendWebhookMessage("[$who] [Quest Completed: $questName](https://discord.com/quests/$questId)")
    }

    fun destroy() {
        gateway.destroy()
    }
}
