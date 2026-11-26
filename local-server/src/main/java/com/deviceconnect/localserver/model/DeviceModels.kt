package com.deviceconnect.localserver.model

import com.deviceconnect.shared.protocol.FeatureState

data class LiveLocationData(
    val deviceId: String,
    val sessionId: String,
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float,
    val speedMps: Float?,
    val provider: String,
    val recordedAt: Long,
    val receivedAt: Long
)

data class RegisteredDevice(
    val id: String,
    val name: String,
    val model: String,
    val androidVersion: String,
    val appVersion: String,
    val isOnline: Boolean,
    val lastSeenAt: Long,
    val networkType: String = "",
    val batteryLevel: Int = -1,
    val permCamera: Boolean = false,
    val permMicrophone: Boolean = false,
    val permLocation: Boolean = false,
    val locationServiceEnabled: Boolean = true,
    val authorizedSessionId: String? = null,
    val pendingAuthSessionId: String? = null,
    val approvedResources: Set<String> = emptySet(),
    val cameraState: String = FeatureState.IDLE,
    val cameraFacing: String = "rear",
    val cameraStatusMessage: String? = null,
    val microphoneState: String = FeatureState.IDLE,
    val microphoneStatusMessage: String? = null,
    val locationState: String = FeatureState.IDLE,
    val locationStatusMessage: String? = null,
    val liveLocation: LiveLocationData? = null
) {
    val hasActiveSharing: Boolean
        get() = cameraState == FeatureState.ACTIVE ||
            microphoneState == FeatureState.ACTIVE ||
            locationState == FeatureState.ACTIVE

    val isAuthorized: Boolean
        get() = !authorizedSessionId.isNullOrBlank() && approvedResources.isNotEmpty()
}

data class ServerSnapshot(
    val isRunning: Boolean = false,
    val isStarting: Boolean = false,
    val localIp: String? = null,
    val port: Int = 8448,
    val networkLabel: String = "Checking...",
    val isWifiAvailable: Boolean = false,
    val errorMessage: String? = null,
    val startedAt: Long = 0L
) {
    val serverUrl: String?
        get() = if (isRunning && !localIp.isNullOrBlank()) "http://$localIp:$port" else null
}

data class AuditLogEntry(
    val id: Long,
    val eventType: String,
    val actor: String,
    val deviceId: String?,
    val details: String?,
    val createdAt: Long
)
