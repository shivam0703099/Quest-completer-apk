package com.questbot.app.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject

data class ReadyUser(
    val id: String,
    val username: String
)

class DiscordGatewayClient(
    private val token: String,
    private val httpClient: OkHttpClient,
    private val scope: CoroutineScope
) {
    companion object {
        private const val GATEWAY_URL = "wss://gateway.discord.gg/?v=10&encoding=json"
    }

    private var webSocket: WebSocket? = null
    private var heartbeatJob: Job? = null

    @Volatile
    private var lastSequence: Int? = null

    suspend fun connectAndAwaitReady(timeoutMs: Long = 120_000L): ReadyUser {
        val readyDeferred = CompletableDeferred<ReadyUser>()
        val request = Request.Builder().url(GATEWAY_URL).build()

        LogBus.info("Connecting to Discord Gateway...")
        webSocket = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onMessage(ws: WebSocket, text: String) {
                try {
                    val payload = JSONObject(text)
                    val op = payload.optInt("op", -1)
                    if (!payload.isNull("s")) {
                        lastSequence = payload.optInt("s")
                    }

                    when (op) {
                        10 -> { // Hello
                            val interval = payload.optJSONObject("d")
                                ?.optLong("heartbeat_interval", 41250L) ?: 41250L
                            startHeartbeat(ws, interval)
                            val identify = Constants.buildIdentifyPayload(token)
                            ws.send(identify.toString())
                        }

                        1 -> { // Heartbeat request
                            sendHeartbeat(ws)
                        }

                        0 -> { // Dispatch
                            val eventName = payload.optString("t", "")
                            if (eventName == "READY") {
                                val userObj = payload.optJSONObject("d")?.optJSONObject("user")
                                val userId = userObj?.optString("id", "") ?: ""
                                val username = userObj?.optString("username", "unknown") ?: "unknown"
                                readyDeferred.complete(ReadyUser(userId, username))
                            }
                        }
                    }
                } catch (e: Exception) {
                    LogBus.warn("Gateway parse warning: ${e.message}")
                }
            }

            override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                ws.close(1000, null)
                if (!readyDeferred.isCompleted) {
                    val msg = if (code == 4004) {
                        "Authentication failed (4004): Invalid Discord token."
                    } else {
                        "Gateway closed ($code): $reason"
                    }
                    readyDeferred.completeExceptionally(IllegalStateException(msg))
                }
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                if (!readyDeferred.isCompleted) {
                    readyDeferred.completeExceptionally(
                        IllegalStateException("Gateway connection failed: ${t.message}", t)
                    )
                }
            }
        })

        return withTimeout(timeoutMs) {
            readyDeferred.await()
        }
    }

    private fun startHeartbeat(ws: WebSocket, intervalMs: Long) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch(Dispatchers.IO) {
            delay((intervalMs * 0.25).toLong().coerceAtLeast(1000L))
            while (isActive) {
                sendHeartbeat(ws)
                delay(intervalMs)
            }
        }
    }

    private fun sendHeartbeat(ws: WebSocket) {
        val hb = JSONObject().apply {
            put("op", 1)
            put("d", lastSequence ?: JSONObject.NULL)
        }
        ws.send(hb.toString())
    }

    fun destroy() {
        heartbeatJob?.cancel()
        heartbeatJob = null
        try {
            webSocket?.close(1000, "Client shutdown")
        } catch (_: Exception) {
        }
        webSocket = null
    }
}
