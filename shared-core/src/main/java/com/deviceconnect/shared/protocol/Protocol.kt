package com.deviceconnect.shared.protocol

import org.json.JSONArray
import org.json.JSONObject

object FeatureType {
    const val CAMERA = "camera"
    const val MICROPHONE = "microphone"
    const val LOCATION = "location"
    val ALL = listOf(CAMERA, MICROPHONE, LOCATION)
}

object FeatureState {
    const val IDLE = "idle"
    const val CONNECTING = "connecting"
    const val ACTIVE = "active"
    const val SHARING = "active" // Alias kept for wire compatibility
    const val STOPPING = "stopping"
    const val UNAVAILABLE = "unavailable"
    const val DISCONNECTED = "disconnected"
    const val ERROR = "error"
    const val STOPPED = "idle"
}

object WsEvent {
    const val SERVER_WELCOME = "server:welcome"
    const val SERVER_RENAMED = "server:renamed"
    const val SERVER_REVOKED = "server:revoked"

    const val CLIENT_STATUS = "client:status"
    const val CLIENT_FEATURE_STATE = "client:feature_state"

    const val ADMIN_AUTH_REQUEST = "admin:auth_request"
    const val CLIENT_AUTH_RESPONSE = "client:auth_response"
    const val SESSION_REVOKE = "session:revoke"

    const val ADMIN_FEATURE_CONTROL = "admin:feature_control"

    const val WEBRTC_OFFER = "webrtc:offer"
    const val WEBRTC_ANSWER = "webrtc:answer"
    const val WEBRTC_ICE = "webrtc:ice"

    const val LOCATION_UPDATE = "location:update"
}

object ProtocolHelper {
    const val DEFAULT_LOCAL_PORT = 8448
    const val NSD_SERVICE_TYPE = "_deviceconnect._tcp."

    fun envelope(type: String, payload: JSONObject = JSONObject()): String {
        return JSONObject().apply {
            put("type", type)
            put("payload", payload)
            put("ts", System.currentTimeMillis())
        }.toString()
    }

    fun parseEnvelope(raw: String): Pair<String, JSONObject>? {
        return try {
            val obj = JSONObject(raw)
            val type = obj.optString("type", "")
            if (type.isBlank()) return null
            val payload = obj.optJSONObject("payload") ?: JSONObject()
            type to payload
        } catch (_: Exception) {
            null
        }
    }

    fun jsonArrayToStringSet(arr: JSONArray?): Set<String> {
        if (arr == null) return emptySet()
        val out = LinkedHashSet<String>()
        for (i in 0 until arr.length()) {
            val v = arr.optString(i, "")
            if (v.isNotBlank()) out.add(v)
        }
        return out
    }

    fun stringCollectionToJsonArray(items: Collection<String>): JSONArray {
        val arr = JSONArray()
        items.forEach { arr.put(it) }
        return arr
    }
}

data class QrPairingPayload(
    val serverUrl: String,
    val pairingCode: String,
    val serverName: String = "Device Connect Admin",
    val expiresAt: Long = 0L
) {
    fun toJsonString(): String = JSONObject().apply {
        put("v", 2)
        put("url", serverUrl.trimEnd('/'))
        put("code", pairingCode)
        put("name", serverName)
        put("exp", expiresAt)
    }.toString()

    companion object {
        fun fromJsonString(raw: String): QrPairingPayload? {
            return try {
                val obj = JSONObject(raw)
                val url = obj.optString("url", "").trim().trimEnd('/')
                val code = obj.optString("code", "").trim()
                if (!url.startsWith("http://") && !url.startsWith("https://")) return null
                if (code.replace("-", "").length != 8) return null
                QrPairingPayload(
                    serverUrl = url,
                    pairingCode = code,
                    serverName = obj.optString("name", "Device Connect Admin"),
                    expiresAt = obj.optLong("exp", 0L)
                )
            } catch (_: Exception) {
                null
            }
        }
    }
}

data class ClientApkMetadata(
    val appName: String,
    val packageName: String,
    val versionName: String,
    val versionCode: Int,
    val fileName: String,
    val sizeBytes: Long,
    val sha256: String,
    val buildType: String,
    val builtAt: Long
) {
    fun formattedSize(): String {
        val mb = sizeBytes / (1024.0 * 1024.0)
        return String.format(java.util.Locale.US, "%.2f MB", mb)
    }

    companion object {
        fun fromJson(raw: String): ClientApkMetadata? {
            return try {
                val o = JSONObject(raw)
                ClientApkMetadata(
                    appName = o.optString("appName", "Device Connect Client"),
                    packageName = o.optString("packageName", "com.deviceconnect.client"),
                    versionName = o.optString("versionName", "2.0.0"),
                    versionCode = o.optInt("versionCode", 2),
                    fileName = o.optString("fileName", "Device-Connect-Client.apk"),
                    sizeBytes = o.optLong("sizeBytes", 0L),
                    sha256 = o.optString("sha256", ""),
                    buildType = o.optString("buildType", "debug"),
                    builtAt = o.optLong("builtAt", 0L)
                )
            } catch (_: Exception) {
                null
            }
        }
    }
}
