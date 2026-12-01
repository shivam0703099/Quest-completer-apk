package com.questbot.app.core

import android.util.Base64
import org.json.JSONObject
import java.util.UUID

object Constants {
    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) discord/1.0.9236 Chrome/138.0.7204.251 Electron/37.6.0 Safari/537.36"

    const val ANDROID_USER_AGENT = "Discord-Android/316011;RNA"

    @Volatile
    var clientBuildNumber: Int = 539951

    private val clientLaunchId = UUID.randomUUID().toString()
    private val launchSignature = UUID.randomUUID().toString()
    private val heartbeatSessionId = UUID.randomUUID().toString()
    private val androidDeviceVendorId = UUID.randomUUID().toString()
    private val androidLaunchId = UUID.randomUUID().toString()
    private val androidHeartbeatSessionId = UUID.randomUUID().toString()

    fun desktopPropertiesJson(): JSONObject = JSONObject().apply {
        put("os", "Windows")
        put("browser", "Discord Client")
        put("release_channel", "stable")
        put("client_version", "1.0.9236")
        put("os_version", "10.0.19045")
        put("os_arch", "x64")
        put("app_arch", "x64")
        put("system_locale", "en-US")
        put("has_client_mods", false)
        put("client_launch_id", clientLaunchId)
        put("browser_user_agent", USER_AGENT)
        put("browser_version", "37.6.0")
        put("os_sdk_version", "19045")
        put("client_build_number", clientBuildNumber)
        put("native_build_number", 81687)
        put("client_event_source", JSONObject.NULL)
        put("launch_signature", launchSignature)
        put("client_heartbeat_session_id", heartbeatSessionId)
        put("client_app_state", "focused")
    }

    fun androidPropertiesJson(): JSONObject = JSONObject().apply {
        put("os", "Android")
        put("browser", "Discord Android")
        put("device", "b0q")
        put("system_locale", "en-US")
        put("has_client_mods", false)
        put("client_version", "316.11 - rn")
        put("release_channel", "googleRelease")
        put("device_vendor_id", androidDeviceVendorId)
        put("design_id", 2)
        put("browser_user_agent", "")
        put("browser_version", "")
        put("os_version", "28")
        put("client_build_number", 5169)
        put("client_event_source", JSONObject.NULL)
        put("client_launch_id", androidLaunchId)
        put("launch_signature", "1771754995045142953")
        put("client_app_state", "active")
        put("client_heartbeat_session_id", androidHeartbeatSessionId)
    }

    fun desktopSuperPropertiesBase64(): String {
        val bytes = desktopPropertiesJson().toString().toByteArray(Charsets.UTF_8)
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    fun androidSuperPropertiesBase64(): String {
        val bytes = androidPropertiesJson().toString().toByteArray(Charsets.UTF_8)
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    fun buildIdentifyPayload(token: String): JSONObject {
        val props = desktopPropertiesJson().apply {
            put("is_fast_connect", false)
            put("gateway_connect_reasons", "AppSkeleton")
        }
        val d = JSONObject().apply {
            put("token", token)
            put("properties", props)
            put("capabilities", 0)
            put("compress", false)
            put("client_state", JSONObject().apply {
                put("guild_versions", JSONObject())
            })
        }
        return JSONObject().apply {
            put("op", 2)
            put("d", d)
        }
    }
}
