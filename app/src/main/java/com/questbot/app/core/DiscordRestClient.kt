package com.questbot.app.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.ceil

class DiscordApiException(
    val statusCode: Int,
    override val message: String,
    val rawBody: String = ""
) : IOException(message)

class DiscordRestClient(
    private val token: String,
    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .build()
) {
    companion object {
        private const val API_BASE = "https://discord.com/api/v10"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }

    private fun buildDiscordHeaders(isAndroidRequest: Boolean): Headers {
        val builder = Headers.Builder()
            .add("Authorization", token.removePrefix("Bot ").trim())
            .add("accept-language", "en-US")
            .add("x-debug-options", "bugReporterEnabled")
            .add("x-discord-locale", "en-US")
            .add("x-discord-timezone", "Asia/Saigon")

        if (isAndroidRequest) {
            builder
                .set("accept-language", "vi")
                .set("User-Agent", Constants.ANDROID_USER_AGENT)
                .set("x-super-properties", Constants.androidSuperPropertiesBase64())
        } else {
            builder
                .set("accept-language", "vi")
                .set("User-Agent", Constants.USER_AGENT)
                .set("origin", "https://discord.com")
                .set("referer", "https://discord.com/channels/@me")
                .set("pragma", "no-cache")
                .set("priority", "u=1, i")
                .set("sec-ch-ua", "\"Not)A;Brand\";v=\"8\", \"Chromium\";v=\"138\"")
                .set("sec-ch-ua-mobile", "?0")
                .set("sec-ch-ua-platform", "\"Windows\"")
                .set("sec-fetch-dest", "empty")
                .set("sec-fetch-mode", "cors")
                .set("sec-fetch-site", "same-origin")
                .set("x-super-properties", Constants.desktopSuperPropertiesBase64())
        }
        return builder.build()
    }

    private fun buildDesktopPlainHeaders(): Headers.Builder {
        return Headers.Builder()
            .add("accept-language", "vi")
            .add("User-Agent", Constants.USER_AGENT)
            .add("pragma", "no-cache")
            .add("priority", "u=1, i")
            .add("sec-ch-ua", "\"Not)A;Brand\";v=\"8\", \"Chromium\";v=\"138\"")
            .add("sec-ch-ua-mobile", "?0")
            .add("sec-ch-ua-platform", "\"Windows\"")
            .add("sec-fetch-dest", "empty")
            .add("sec-fetch-mode", "cors")
            .add("sec-fetch-site", "same-origin")
    }

    suspend fun getJsonObject(
        path: String,
        query: Map<String, String> = emptyMap(),
        isAndroidRequest: Boolean = false
    ): JSONObject {
        val raw = executeDiscordRequest("GET", path, null, query, isAndroidRequest)
        return if (raw.isBlank()) JSONObject() else JSONObject(raw)
    }

    suspend fun getJsonArray(
        path: String,
        query: Map<String, String> = emptyMap(),
        isAndroidRequest: Boolean = false
    ): JSONArray {
        val raw = executeDiscordRequest("GET", path, null, query, isAndroidRequest)
        return if (raw.isBlank()) JSONArray() else JSONArray(raw)
    }

    suspend fun postJsonObject(
        path: String,
        body: JSONObject = JSONObject(),
        query: Map<String, String> = emptyMap(),
        isAndroidRequest: Boolean = false
    ): JSONObject {
        val raw = executeDiscordRequest("POST", path, body.toString(), query, isAndroidRequest)
        return if (raw.isBlank()) JSONObject() else JSONObject(raw)
    }

    suspend fun delete(
        path: String,
        isAndroidRequest: Boolean = false
    ) {
        executeDiscordRequest("DELETE", path, null, emptyMap(), isAndroidRequest)
    }

    private suspend fun executeDiscordRequest(
        method: String,
        path: String,
        jsonBody: String?,
        query: Map<String, String>,
        isAndroidRequest: Boolean,
        attempt: Int = 0
    ): String = withContext(Dispatchers.IO) {
        val baseUrl = (API_BASE + path).toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid Discord API URL: $path")
        val urlBuilder = baseUrl.newBuilder()
        for ((k, v) in query) {
            urlBuilder.addQueryParameter(k, v)
        }

        val reqBuilder = Request.Builder()
            .url(urlBuilder.build())
            .headers(buildDiscordHeaders(isAndroidRequest))

        when (method) {
            "GET" -> reqBuilder.get()
            "DELETE" -> reqBuilder.delete()
            "POST" -> reqBuilder.post((jsonBody ?: "{}").toRequestBody(JSON_MEDIA_TYPE))
            else -> throw IllegalArgumentException("Unsupported method: $method")
        }

        httpClient.newCall(reqBuilder.build()).execute().use { response ->
            val responseBody = response.body?.string().orEmpty()

            if (response.code == 429 && attempt < 5) {
                var retryAfterMs = 5000L
                var scope = "route"
                try {
                    val errJson = JSONObject(responseBody)
                    val retrySec = errJson.optDouble("retry_after", 5.0)
                    retryAfterMs = ceil(retrySec * 1000.0).toLong().coerceAtLeast(1000L)
                    if (errJson.optBoolean("global", false)) {
                        scope = "global"
                    }
                } catch (_: Exception) {
                    val headerRetry = response.header("Retry-After")?.toDoubleOrNull()
                    if (headerRetry != null) {
                        retryAfterMs = ceil(headerRetry * 1000.0).toLong().coerceAtLeast(1000L)
                    }
                }
                LogBus.warn(
                    "[RateLimit] $method $path ($scope) — retrying after ${String.format(Locale.US, "%.2f", retryAfterMs / 1000.0)}s"
                )
                delay(retryAfterMs)
                return@withContext executeDiscordRequest(
                    method,
                    path,
                    jsonBody,
                    query,
                    isAndroidRequest,
                    attempt + 1
                )
            }

            if (!response.isSuccessful) {
                throw DiscordApiException(
                    statusCode = response.code,
                    message = "HTTP ${response.code} on $method $path: ${responseBody.take(200)}",
                    rawBody = responseBody
                )
            }

            responseBody
        }
    }

    suspend fun updateLatestBuildVersion() = withContext(Dispatchers.IO) {
        try {
            LogBus.info("Fetching latest Discord build number (Desktop Version)...")
            val req = Request.Builder()
                .url("https://discord.com/app")
                .header("User-Agent", Constants.USER_AGENT)
                .get()
                .build()

            val html = httpClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) {
                    LogBus.warn("Failed to fetch Discord page (${res.code})")
                    return@withContext
                }
                res.body?.string().orEmpty()
            }

            val scriptRegex = Regex("/assets/web\\.[a-f0-9]+\\.js")
            val scripts = scriptRegex.findAll(html).map { it.value }.distinct().toList()
            if (scripts.isEmpty()) {
                LogBus.warn("No JS assets found in Discord HTML; using default build ${Constants.clientBuildNumber}.")
                return@withContext
            }

            val buildRegex = Regex("buildNumber[\"\\s:]+[\"\\s]*(\\d{5,7})")
            for (scriptPath in scripts) {
                try {
                    val assetReq = Request.Builder()
                        .url("https://discord.com$scriptPath")
                        .header("User-Agent", Constants.USER_AGENT)
                        .get()
                        .build()

                    val jsContent = httpClient.newCall(assetReq).execute().use { assetRes ->
                        if (!assetRes.isSuccessful) return@use null
                        assetRes.body?.string()
                    } ?: continue

                    val match = buildRegex.find(jsContent)
                    if (match != null) {
                        val buildNum = match.groupValues[1].toInt()
                        Constants.clientBuildNumber = buildNum
                        LogBus.info("Updated Discord desktop build number: $buildNum")
                        return@withContext
                    }
                } catch (_: Exception) {
                    continue
                }
            }
            LogBus.warn("Build number not found in JS assets; using default ${Constants.clientBuildNumber}.")
        } catch (e: Exception) {
            LogBus.warn("Error fetching latest build number: ${e.message}")
        }
    }

    suspend fun validateWebhook(webhookUrl: String): String? = withContext(Dispatchers.IO) {
        val trimmed = webhookUrl.trim()
        if (trimmed.isBlank()) {
            LogBus.info("No webhook URL provided; webhook notifications disabled.")
            return@withContext null
        }
        val parsed = trimmed.toHttpUrlOrNull()
        if (parsed == null || !trimmed.contains("/webhooks/")) {
            LogBus.warn("Invalid webhook URL format; webhook notifications disabled.")
            return@withContext null
        }
        try {
            val req = Request.Builder().url(trimmed).get().build()
            httpClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) {
                    LogBus.warn("Failed to validate webhook URL (HTTP ${res.code}).")
                    return@withContext null
                }
            }
            LogBus.success("Webhook setup complete.")
            trimmed
        } catch (e: Exception) {
            LogBus.warn("Could not reach webhook URL: ${e.message}")
            null
        }
    }

    suspend fun sendWebhookMessage(webhookUrl: String?, content: String) = withContext(Dispatchers.IO) {
        if (webhookUrl.isNullOrBlank()) return@withContext
        try {
            val payload = JSONObject().put("content", content).toString()
            val req = Request.Builder()
                .url(webhookUrl)
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            httpClient.newCall(req).execute().close()
        } catch (_: Exception) {
            // Silently ignore webhook delivery errors as in original bot
        }
    }

    suspend fun getProxyTicket(applicationId: String): String {
        val res = postJsonObject("/applications/$applicationId/proxy-tickets", JSONObject())
        return res.optString("ticket", "")
    }

    suspend fun getActivityReferrer(applicationId: String): String {
        val ticket = getProxyTicket(applicationId)
        val url = "https://$applicationId.discordsays.com/".toHttpUrlOrNull()!!
            .newBuilder()
            .addQueryParameter("instance_id", "example-cl-instance")
            .addQueryParameter("platform", "desktop")
            .addQueryParameter("discord_proxy_ticket", ticket)
            .build()
        return url.toString()
    }

    suspend fun authorizeDiscordSays(
        applicationId: String,
        questId: String,
        authCode: String
    ): Triple<String?, String?, String> = withContext(Dispatchers.IO) {
        val activityReferrer = getActivityReferrer(applicationId)
        val headers = buildDesktopPlainHeaders()
            .add("Content-Type", "application/json")
            .add("X-Auth-Token", "")
            .add("X-Discord-Quest-ID", questId)
            .add("Referer", activityReferrer)
            .build()

        try {
            val body = JSONObject().put("code", authCode).toString()
            val req = Request.Builder()
                .url("https://$applicationId.discordsays.com/.proxy/acf/authorize")
                .headers(headers)
                .post(body.toRequestBody(JSON_MEDIA_TYPE))
                .build()

            httpClient.newCall(req).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    return@withContext Triple(null, "HTTP ${res.code}: $raw", activityReferrer)
                }
                val token = JSONObject(raw).optString("token", "")
                if (token.isBlank()) {
                    Triple(null, "Empty auth token in response", activityReferrer)
                } else {
                    Triple(token, null, activityReferrer)
                }
            }
        } catch (e: Exception) {
            Triple(null, e.message ?: e.toString(), activityReferrer)
        }
    }

    suspend fun progressDiscordSays(
        applicationId: String,
        questId: String,
        authToken: String,
        questTarget: Int,
        activityReferrer: String
    ): Pair<Boolean, String?> = withContext(Dispatchers.IO) {
        val headers = buildDesktopPlainHeaders()
            .add("Content-Type", "application/json")
            .add("X-Auth-Token", authToken)
            .add("X-Discord-Quest-ID", questId)
            .add("Referer", activityReferrer)
            .build()

        try {
            val body = JSONObject().put("progress", questTarget).toString()
            val req = Request.Builder()
                .url("https://$applicationId.discordsays.com/.proxy/acf/quest/progress")
                .headers(headers)
                .post(body.toRequestBody(JSON_MEDIA_TYPE))
                .build()

            httpClient.newCall(req).execute().use { res ->
                if (res.isSuccessful) {
                    Pair(true, null)
                } else {
                    Pair(false, "HTTP ${res.code}: ${res.body?.string().orEmpty()}")
                }
            }
        } catch (e: Exception) {
            Pair(false, e.message ?: e.toString())
        }
    }
}
