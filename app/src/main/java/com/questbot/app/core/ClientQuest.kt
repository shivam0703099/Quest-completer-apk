package com.questbot.app.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

class ClientQuest(
    private val token: String,
    private val rawWebhookUrl: String,
    scope: CoroutineScope
) {
    val rest = DiscordRestClient(token)
    private val gateway = DiscordGatewayClient(token, rest.httpClient, scope)

    @Volatile
    private var validatedWebhookUrl: String? = null

    suspend fun runAllQuests() {
        try {
            coroutineScope {
                val buildJob = async { rest.updateLatestBuildVersion() }
                val webhookJob = async {
                    validatedWebhookUrl = rest.validateWebhook(rawWebhookUrl)
                }
                buildJob.await()
                webhookJob.await()
            }

            val user = gateway.connectAndAwaitReady()
            LogBus.success("Logged in as @${user.username}")

            LogBus.info("Fetching active quests...")
            val questsResponse = rest.getJsonObject("/quests/@me")
            val manager = QuestManager.fromResponse(this, questsResponse)
            val validQuests = manager.filterQuestsValidToDo()
            LogBus.info("Found ${validQuests.size} valid quest(s) to do.")

            if (validQuests.isNotEmpty()) {
                coroutineScope {
                    validQuests.map { quest ->
                        async {
                            try {
                                manager.doingQuest(quest)
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (e: Exception) {
                                LogBus.error("Error on quest \"${quest.questName}\": ${e.message}")
                            }
                        }
                    }.awaitAll()
                }
            }

            LogBus.success("All quests processed. Disconnecting...")
        } catch (ce: CancellationException) {
            LogBus.warn("Bot stopped by user.")
            throw ce
        } catch (e: Exception) {
            val msg = e.message ?: e.toString()
            LogBus.error("Error during client execution: $msg")
            sendWebhookMessage("Error during client connection: $msg")
            throw e
        } finally {
            destroy()
        }
    }

    suspend fun sendWebhookMessage(content: String) {
        rest.sendWebhookMessage(validatedWebhookUrl, content)
    }

    suspend fun emitQuestCompleted(questId: String) {
        sendWebhookMessage("[Quest Completed!](https://discord.com/quests/$questId)")
    }

    fun destroy() {
        gateway.destroy()
    }
}
