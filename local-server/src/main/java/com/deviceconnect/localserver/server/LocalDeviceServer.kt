package com.deviceconnect.localserver.server

import android.content.Context
import android.util.Log
import com.deviceconnect.localserver.db.LocalAdminDatabase
import com.deviceconnect.localserver.model.LiveLocationData
import com.deviceconnect.localserver.model.RegisteredDevice
import com.deviceconnect.localserver.model.ServerSnapshot
import com.deviceconnect.localserver.nsd.NsdBroadcaster
import com.deviceconnect.shared.net.NetworkUtils
import com.deviceconnect.shared.protocol.FeatureState
import com.deviceconnect.shared.protocol.FeatureType
import com.deviceconnect.shared.protocol.ProtocolHelper
import com.deviceconnect.shared.protocol.QrPairingPayload
import com.deviceconnect.shared.protocol.WsEvent
import com.deviceconnect.shared.security.SecurityCrypto
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.timeout
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.ServerSocket
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

interface WebRtcSignalReceiver {
    fun onClientWebRtcOffer(deviceId: String, sessionId: String, feature: String, sdp: String)
    fun onClientWebRtcIce(deviceId: String, sessionId: String, feature: String, candidate: String, sdpMid: String, sdpMLineIndex: Int)
    fun onClientSessionEnded(deviceId: String, sessionId: String)
    fun onClientFeatureStopped(deviceId: String, feature: String)
}

class LocalDeviceServer(
    private val context: Context,
    val database: LocalAdminDatabase
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val nsdBroadcaster = NsdBroadcaster(context)

    private var engine: CIOApplicationEngine? = null
    private val sockets = ConcurrentHashMap<String, DefaultWebSocketServerSession>()
    private val runtimeDevices = ConcurrentHashMap<String, RegisteredDevice>()
    private val failedPairAttempts = ConcurrentHashMap<String, MutableList<Long>>()

    @Volatile
    var signalReceiver: WebRtcSignalReceiver? = null

    private val _serverState = MutableStateFlow(ServerSnapshot())
    val serverState: StateFlow<ServerSnapshot> = _serverState.asStateFlow()

    private val _devicesState = MutableStateFlow<List<RegisteredDevice>>(emptyList())
    val devicesState: StateFlow<List<RegisteredDevice>> = _devicesState.asStateFlow()

    init {
        reloadDevicesFromDb()
    }

    fun reloadDevicesFromDb() {
        val dbRows = database.listActiveDevices()
        val activeIds = dbRows.map { it.id }.toSet()
        runtimeDevices.keys.retainAll(activeIds)
        for (row in dbRows) {
            val prev = runtimeDevices[row.id]
            runtimeDevices[row.id] = prev?.copy(
                name = row.name,
                model = row.model,
                androidVersion = row.androidVersion,
                appVersion = row.appVersion,
                lastSeenAt = maxOf(prev.lastSeenAt, row.lastSeenAt)
            ) ?: RegisteredDevice(
                id = row.id,
                name = row.name,
                model = row.model,
                androidVersion = row.androidVersion,
                appVersion = row.appVersion,
                isOnline = false,
                lastSeenAt = row.lastSeenAt
            )
        }
        publishDevices()
    }

    fun refreshNetworkInfo() {
        val net = NetworkUtils.getLocalNetworkInfo(context)
        val cur = _serverState.value
        _serverState.value = cur.copy(
            localIp = net.localIpv4,
            networkLabel = net.transportLabel,
            isWifiAvailable = net.isWifiAvailable
        )
    }

    fun start(preferredPort: Int = ProtocolHelper.DEFAULT_LOCAL_PORT): Result<ServerSnapshot> {
        if (_serverState.value.isRunning) {
            return Result.success(_serverState.value)
        }

        val net = NetworkUtils.getLocalNetworkInfo(context)
        if (net.localIpv4.isNullOrBlank()) {
            val failed = ServerSnapshot(
                isRunning = false,
                localIp = null,
                networkLabel = net.transportLabel,
                isWifiAvailable = false,
                errorMessage = "Connect to Wi-Fi or enable Hotspot before starting the local server."
            )
            _serverState.value = failed
            return Result.failure(IllegalStateException(failed.errorMessage))
        }

        val freePort = findAvailablePort(preferredPort)
            ?: return Result.failure(IllegalStateException("No available local port in $preferredPort..${preferredPort + 10}"))

        _serverState.value = ServerSnapshot(
            isRunning = false,
            isStarting = true,
            localIp = net.localIpv4,
            port = freePort,
            networkLabel = net.transportLabel,
            isWifiAvailable = net.isWifiAvailable
        )

        return try {
            val server = embeddedServer(CIO, port = freePort, host = "0.0.0.0") {
                install(WebSockets) {
                    pingPeriod = Duration.ofSeconds(25)
                    timeout = Duration.ofSeconds(40)
                    maxFrameSize = 1024 * 1024
                    masking = false
                }

                routing {
                    get("/api/health") {
                        val body = JSONObject().apply {
                            put("ok", true)
                            put("service", "Device Connect Admin")
                            put("version", "2.0.0")
                            put("serverTime", System.currentTimeMillis())
                        }.toString()
                        call.respondText(body, ContentType.Application.Json)
                    }

                    post("/api/pair") {
                        val remoteKey = call.request.local.remoteHost
                        if (isRateLimited(remoteKey)) {
                            call.respondText(
                                JSONObject().put("ok", false).put("error", "Too many failed pairing attempts. Try again later.").toString(),
                                ContentType.Application.Json,
                                HttpStatusCode.TooManyRequests
                            )
                            return@post
                        }

                        val raw = runCatching { call.receiveText() }.getOrDefault("")
                        val json = runCatching { JSONObject(raw) }.getOrNull()
                        if (json == null) {
                            call.respondText(
                                JSONObject().put("ok", false).put("error", "Invalid JSON payload").toString(),
                                ContentType.Application.Json,
                                HttpStatusCode.BadRequest
                            )
                            return@post
                        }

                        val code = json.optString("pairingCode", "")
                        val name = json.optString("deviceName", "")
                        val model = json.optString("model", "Android Device")
                        val androidVer = json.optString("androidVersion", "")
                        val appVer = json.optString("appVersion", "2.0.0")

                        val res = database.redeemPairingCode(code, name, model, androidVer, appVer)
                        if (res.isFailure) {
                            recordFailedPair(remoteKey)
                            call.respondText(
                                JSONObject().put("ok", false).put("error", res.exceptionOrNull()?.message ?: "Pairing failed").toString(),
                                ContentType.Application.Json,
                                HttpStatusCode.Unauthorized
                            )
                            return@post
                        }

                        val (deviceId, deviceToken, savedName) = res.getOrThrow()
                        reloadDevicesFromDb()

                        val resp = JSONObject().apply {
                            put("ok", true)
                            put("deviceId", deviceId)
                            put("deviceToken", deviceToken)
                            put("deviceName", savedName)
                            put("serverName", "Device Connect Admin")
                        }.toString()
                        call.respondText(resp, ContentType.Application.Json, HttpStatusCode.Created)
                    }

                    webSocket("/ws/device") {
                        val deviceId = call.request.headers["X-Device-Id"].orEmpty().trim()
                        val deviceToken = call.request.headers["X-Device-Token"].orEmpty().trim()
                        val model = call.request.headers["X-Device-Model"].orEmpty().trim()
                        val androidVer = call.request.headers["X-Android-Version"].orEmpty().trim()
                        val appVer = call.request.headers["X-App-Version"].orEmpty().trim()

                        val authenticated = database.authenticateDevice(deviceId, deviceToken)
                        if (authenticated == null) {
                            database.logAudit("ws_rejected", "client", deviceId.ifBlank { null }, "invalid_token")
                            close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Unauthorized"))
                            return@webSocket
                        }

                        handleClientSocket(this, authenticated.id, authenticated.name, model, androidVer, appVer)
                    }
                }
            }

            server.start(wait = false)
            engine = server
            nsdBroadcaster.register("DeviceConnectAdmin", freePort)

            val snapshot = ServerSnapshot(
                isRunning = true,
                isStarting = false,
                localIp = net.localIpv4,
                port = freePort,
                networkLabel = net.transportLabel,
                isWifiAvailable = net.isWifiAvailable,
                errorMessage = null,
                startedAt = System.currentTimeMillis()
            )
            _serverState.value = snapshot
            database.logAudit("server_started", "admin", null, "http://${net.localIpv4}:$freePort")
            Result.success(snapshot)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start local server", e)
            nsdBroadcaster.unregister()
            val failed = ServerSnapshot(
                isRunning = false,
                isStarting = false,
                localIp = net.localIpv4,
                port = freePort,
                networkLabel = net.transportLabel,
                isWifiAvailable = net.isWifiAvailable,
                errorMessage = "Server start failed: ${e.message}"
            )
            _serverState.value = failed
            Result.failure(e)
        }
    }

    fun stop() {
        nsdBroadcaster.unregister()

        // Gracefully terminate all sessions & sockets before stopping Ktor engine
        val activeDeviceIds = sockets.keys.toList()
        for (devId in activeDeviceIds) {
            val dev = runtimeDevices[devId]
            val sessId = dev?.authorizedSessionId ?: dev?.pendingAuthSessionId
            if (!sessId.isNullOrBlank()) {
                database.recordSessionEnded(sessId, devId, "ended", "server_stopped")
                signalReceiver?.onClientSessionEnded(devId, sessId)
            }
            val sock = sockets.remove(devId)
            scope.launch {
                runCatching {
                    sock?.send(Frame.Text(ProtocolHelper.envelope(WsEvent.SESSION_REVOKE, JSONObject().put("reason", "server_stopped"))))
                    sock?.close(CloseReason(CloseReason.Codes.GOING_AWAY, "Server stopped"))
                }
            }
            markDeviceOfflineLocal(devId)
        }

        val currentEngine = engine
        engine = null
        scope.launch {
            runCatching { currentEngine?.stop(400, 1200) }
        }

        val net = NetworkUtils.getLocalNetworkInfo(context)
        _serverState.value = ServerSnapshot(
            isRunning = false,
            isStarting = false,
            localIp = net.localIpv4,
            port = _serverState.value.port,
            networkLabel = net.transportLabel,
            isWifiAvailable = net.isWifiAvailable,
            errorMessage = null
        )
        database.logAudit("server_stopped", "admin", null, null)
    }

    private suspend fun handleClientSocket(
        session: DefaultWebSocketServerSession,
        deviceId: String,
        deviceName: String,
        model: String,
        androidVer: String,
        appVer: String
    ) {
        // Replace any previous stale socket for the same device
        sockets.put(deviceId, session)?.let { old ->
            runCatching { old.close(CloseReason(CloseReason.Codes.NORMAL, "Replaced by new connection")) }
        }

        database.touchDevice(deviceId, model, androidVer, appVer)
        database.logAudit("device_connected", "client", deviceId, model)

        val current = runtimeDevices[deviceId]
        runtimeDevices[deviceId] = (current ?: RegisteredDevice(
            id = deviceId,
            name = deviceName,
            model = model,
            androidVersion = androidVer,
            appVersion = appVer,
            isOnline = true,
            lastSeenAt = System.currentTimeMillis()
        )).copy(
            isOnline = true,
            lastSeenAt = System.currentTimeMillis(),
            model = model.ifBlank { current?.model.orEmpty() },
            androidVersion = androidVer.ifBlank { current?.androidVersion.orEmpty() },
            appVersion = appVer.ifBlank { current?.appVersion ?: "2.0.0" },
            // Never assume an active session after reconnect
            authorizedSessionId = null,
            pendingAuthSessionId = null,
            approvedResources = emptySet(),
            cameraState = FeatureState.IDLE,
            microphoneState = FeatureState.IDLE,
            locationState = FeatureState.IDLE,
            liveLocation = null
        )
        publishDevices()

        val welcome = JSONObject().apply {
            put("deviceId", deviceId)
            put("deviceName", deviceName)
            put("serverTime", System.currentTimeMillis())
        }
        session.send(Frame.Text(ProtocolHelper.envelope(WsEvent.SERVER_WELCOME, welcome)))

        try {
            for (frame in session.incoming) {
                if (frame is Frame.Text) {
                    val parsed = ProtocolHelper.parseEnvelope(frame.readText()) ?: continue
                    handleIncomingClientMessage(deviceId, parsed.first, parsed.second)
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "Client socket closed for $deviceId: ${e.message}")
        } finally {
            if (sockets[deviceId] === session) {
                sockets.remove(deviceId)
                val dev = runtimeDevices[deviceId]
                val openSess = dev?.authorizedSessionId ?: dev?.pendingAuthSessionId
                if (!openSess.isNullOrBlank()) {
                    database.recordSessionEnded(openSess, deviceId, "ended", "client_disconnected")
                    signalReceiver?.onClientSessionEnded(deviceId, openSess)
                }
                database.touchDevice(deviceId)
                database.logAudit("device_disconnected", "client", deviceId, null)
                markDeviceOfflineLocal(deviceId)
            }
        }
    }

    private fun handleIncomingClientMessage(deviceId: String, type: String, payload: JSONObject) {
        val now = System.currentTimeMillis()
        when (type) {
            WsEvent.CLIENT_STATUS -> {
                database.touchDevice(deviceId)
                val existing = runtimeDevices[deviceId] ?: return
                val features = payload.optJSONObject("featureStates")
                val authSess = payload.optString("authorizedSessionId", "").ifBlank { null }
                val approved = ProtocolHelper.jsonArrayToStringSet(payload.optJSONArray("authorizedResources"))
                runtimeDevices[deviceId] = existing.copy(
                    isOnline = true,
                    lastSeenAt = now,
                    networkType = payload.optString("networkType", existing.networkType),
                    batteryLevel = payload.optInt("batteryLevel", existing.batteryLevel),
                    permCamera = payload.optBoolean("permCamera", existing.permCamera),
                    permMicrophone = payload.optBoolean("permMicrophone", existing.permMicrophone),
                    permLocation = payload.optBoolean("permLocation", existing.permLocation),
                    locationServiceEnabled = payload.optBoolean("locationServiceEnabled", existing.locationServiceEnabled),
                    authorizedSessionId = authSess,
                    approvedResources = if (authSess != null) approved else emptySet(),
                    cameraState = features?.optString(FeatureType.CAMERA, existing.cameraState) ?: existing.cameraState,
                    microphoneState = features?.optString(FeatureType.MICROPHONE, existing.microphoneState) ?: existing.microphoneState,
                    locationState = features?.optString(FeatureType.LOCATION, existing.locationState) ?: existing.locationState
                )
                publishDevices()
            }

            WsEvent.CLIENT_AUTH_RESPONSE -> {
                val existing = runtimeDevices[deviceId] ?: return
                val sessionId = payload.optString("sessionId", "")
                val decision = payload.optString("decision", "declined")
                if (decision == "authorized") {
                    val approved = ProtocolHelper.jsonArrayToStringSet(payload.optJSONArray("approvedResources"))
                    if (approved.isNotEmpty()) {
                        database.recordSessionAuthorized(sessionId, deviceId, approved)
                        runtimeDevices[deviceId] = existing.copy(
                            authorizedSessionId = sessionId,
                            pendingAuthSessionId = null,
                            approvedResources = approved
                        )
                    } else {
                        database.recordSessionEnded(sessionId, deviceId, "declined", "no_resources_selected")
                        runtimeDevices[deviceId] = existing.copy(pendingAuthSessionId = null)
                    }
                } else {
                    val reason = payload.optString("reason", "declined_by_user")
                    database.recordSessionEnded(sessionId, deviceId, "declined", reason)
                    runtimeDevices[deviceId] = existing.copy(
                        pendingAuthSessionId = null,
                        authorizedSessionId = null,
                        approvedResources = emptySet()
                    )
                }
                publishDevices()
            }

            WsEvent.CLIENT_FEATURE_STATE -> {
                val existing = runtimeDevices[deviceId] ?: return
                val feature = payload.optString("feature", "")
                val state = payload.optString("state", FeatureState.IDLE)
                val facing = payload.optString("cameraFacing", existing.cameraFacing).ifBlank { existing.cameraFacing }
                val reason = payload.optString("reason", "").ifBlank { null }
                val updated = when (feature) {
                    FeatureType.CAMERA -> existing.copy(
                        cameraState = state,
                        cameraFacing = facing,
                        cameraStatusMessage = reason
                    )
                    FeatureType.MICROPHONE -> existing.copy(
                        microphoneState = state,
                        microphoneStatusMessage = reason
                    )
                    FeatureType.LOCATION -> existing.copy(
                        locationState = state,
                        locationStatusMessage = reason,
                        liveLocation = if (state == FeatureState.ACTIVE || state == FeatureState.CONNECTING) existing.liveLocation else null
                    )
                    else -> existing
                }
                runtimeDevices[deviceId] = updated
                if (state == FeatureState.IDLE || state == FeatureState.UNAVAILABLE || state == FeatureState.ERROR) {
                    signalReceiver?.onClientFeatureStopped(deviceId, feature)
                }
                publishDevices()
            }

            WsEvent.SESSION_REVOKE -> {
                val existing = runtimeDevices[deviceId] ?: return
                val sessionId = payload.optString("sessionId", existing.authorizedSessionId.orEmpty())
                val reason = payload.optString("reason", "stopped_by_client")
                if (sessionId.isNotBlank()) {
                    database.recordSessionEnded(sessionId, deviceId, "revoked", reason)
                    signalReceiver?.onClientSessionEnded(deviceId, sessionId)
                }
                runtimeDevices[deviceId] = existing.copy(
                    authorizedSessionId = null,
                    pendingAuthSessionId = null,
                    approvedResources = emptySet(),
                    cameraState = FeatureState.IDLE,
                    microphoneState = FeatureState.IDLE,
                    locationState = FeatureState.IDLE,
                    liveLocation = null
                )
                publishDevices()
            }

            WsEvent.WEBRTC_OFFER -> {
                val existing = runtimeDevices[deviceId] ?: return
                val sessionId = payload.optString("sessionId", "")
                val feature = payload.optString("feature", "")
                val sdp = payload.optString("sdp", "")
                if (sessionId == existing.authorizedSessionId && existing.approvedResources.contains(feature) && sdp.isNotBlank()) {
                    signalReceiver?.onClientWebRtcOffer(deviceId, sessionId, feature, sdp)
                }
            }

            WsEvent.WEBRTC_ICE -> {
                val existing = runtimeDevices[deviceId] ?: return
                val sessionId = payload.optString("sessionId", "")
                val feature = payload.optString("feature", "")
                val cand = payload.optString("candidate", "")
                val mid = payload.optString("sdpMid", "")
                val idx = payload.optInt("sdpMLineIndex", 0)
                if (sessionId == existing.authorizedSessionId && cand.isNotBlank()) {
                    signalReceiver?.onClientWebRtcIce(deviceId, sessionId, feature, cand, mid, idx)
                }
            }

            WsEvent.LOCATION_UPDATE -> {
                val existing = runtimeDevices[deviceId] ?: return
                val sessionId = payload.optString("sessionId", "")
                if (sessionId != existing.authorizedSessionId || !existing.approvedResources.contains(FeatureType.LOCATION)) {
                    return
                }
                val lat = payload.optDouble("latitude", Double.NaN)
                val lng = payload.optDouble("longitude", Double.NaN)
                if (lat.isNaN() || lng.isNaN() || lat < -90 || lat > 90 || lng < -180 || lng > 180) return
                val loc = LiveLocationData(
                    deviceId = deviceId,
                    sessionId = sessionId,
                    latitude = lat,
                    longitude = lng,
                    accuracyMeters = payload.optDouble("accuracy", 0.0).toFloat(),
                    speedMps = if (payload.has("speed")) payload.optDouble("speed").toFloat() else null,
                    provider = payload.optString("provider", "gps"),
                    recordedAt = payload.optLong("timestamp", now),
                    receivedAt = now
                )
                runtimeDevices[deviceId] = existing.copy(
                    locationState = FeatureState.SHARING,
                    liveLocation = loc,
                    lastSeenAt = now
                )
                publishDevices()
            }
        }
    }

    // --- Admin Actions ---

    fun createPairingPayload(label: String? = null): Result<QrPairingPayload> {
        val snap = _serverState.value
        val url = snap.serverUrl ?: return Result.failure(IllegalStateException("Start the local server first"))
        val code = SecurityCrypto.generatePairingCode()
        val expiresAt = database.savePairingCode(code, label)
        return Result.success(
            QrPairingPayload(
                serverUrl = url,
                pairingCode = code,
                serverName = "Device Connect Admin",
                expiresAt = expiresAt
            )
        )
    }

    fun requestSessionAuthorization(deviceId: String, resources: List<String> = FeatureType.ALL): Result<String> {
        val dev = runtimeDevices[deviceId]
        if (dev == null || !dev.isOnline || sockets[deviceId] == null) {
            return Result.failure(IllegalStateException("Device is offline"))
        }
        val sessionId = SecurityCrypto.generateId("ses")
        database.recordSessionCreated(sessionId, deviceId, resources)
        runtimeDevices[deviceId] = dev.copy(pendingAuthSessionId = sessionId)
        publishDevices()

        val payload = JSONObject().apply {
            put("sessionId", sessionId)
            put("requestedResources", ProtocolHelper.stringCollectionToJsonArray(resources))
            put("mode", "ongoing")
        }
        sendToDevice(deviceId, WsEvent.ADMIN_AUTH_REQUEST, payload)
        return Result.success(sessionId)
    }

    fun controlFeature(
        deviceId: String,
        feature: String,
        action: String,
        cameraFacing: String? = null
    ): Result<Unit> {
        val dev = runtimeDevices[deviceId]
            ?: return Result.failure(IllegalStateException("Device not found"))
        if (!dev.isOnline || sockets[deviceId] == null) {
            return Result.failure(IllegalStateException("Device is offline"))
        }
        val sessionId = dev.authorizedSessionId
            ?: return Result.failure(IllegalStateException("Request user authorization first"))
        if (!dev.approvedResources.contains(feature)) {
            return Result.failure(IllegalStateException("$feature was not approved for this session"))
        }

        // Guard against duplicate rapid Start/Stop operations while transitioning
        val currentFeatureState = when (feature) {
            FeatureType.CAMERA -> dev.cameraState
            FeatureType.MICROPHONE -> dev.microphoneState
            FeatureType.LOCATION -> dev.locationState
            else -> FeatureState.IDLE
        }
        if (action == "start" && (currentFeatureState == FeatureState.CONNECTING || currentFeatureState == FeatureState.ACTIVE)) {
            return Result.success(Unit)
        }
        if (action == "stop" && (currentFeatureState == FeatureState.IDLE || currentFeatureState == FeatureState.STOPPING)) {
            return Result.success(Unit)
        }

        val payload = JSONObject().apply {
            put("sessionId", sessionId)
            put("feature", feature)
            put("action", action)
            if (!cameraFacing.isNullOrBlank()) put("cameraFacing", cameraFacing)
        }
        sendToDevice(deviceId, WsEvent.ADMIN_FEATURE_CONTROL, payload)

        if (action == "start") {
            runtimeDevices[deviceId] = when (feature) {
                FeatureType.CAMERA -> dev.copy(cameraState = FeatureState.CONNECTING, cameraFacing = cameraFacing ?: dev.cameraFacing, cameraStatusMessage = null)
                FeatureType.MICROPHONE -> dev.copy(microphoneState = FeatureState.CONNECTING, microphoneStatusMessage = null)
                FeatureType.LOCATION -> dev.copy(locationState = FeatureState.CONNECTING, locationStatusMessage = null)
                else -> dev
            }
            publishDevices()
        } else if (action == "stop") {
            runtimeDevices[deviceId] = when (feature) {
                FeatureType.CAMERA -> dev.copy(cameraState = FeatureState.STOPPING, cameraStatusMessage = null)
                FeatureType.MICROPHONE -> dev.copy(microphoneState = FeatureState.STOPPING, microphoneStatusMessage = null)
                FeatureType.LOCATION -> dev.copy(locationState = FeatureState.STOPPING, liveLocation = null, locationStatusMessage = null)
                else -> dev
            }
            publishDevices()
        }
        return Result.success(Unit)
    }

    fun revokeSession(deviceId: String, reason: String = "stopped_by_admin") {
        val dev = runtimeDevices[deviceId] ?: return
        val sessId = dev.authorizedSessionId ?: dev.pendingAuthSessionId
        if (!sessId.isNullOrBlank()) {
            database.recordSessionEnded(sessId, deviceId, "ended", reason)
            signalReceiver?.onClientSessionEnded(deviceId, sessId)
            sendToDevice(
                deviceId,
                WsEvent.SESSION_REVOKE,
                JSONObject().put("sessionId", sessId).put("reason", reason).put("actor", "admin")
            )
        }
        runtimeDevices[deviceId] = dev.copy(
            authorizedSessionId = null,
            pendingAuthSessionId = null,
            approvedResources = emptySet(),
            cameraState = FeatureState.IDLE,
            microphoneState = FeatureState.IDLE,
            locationState = FeatureState.IDLE,
            liveLocation = null
        )
        publishDevices()
    }

    fun sendWebRtcAnswer(deviceId: String, sessionId: String, feature: String, sdp: String) {
        val payload = JSONObject().apply {
            put("sessionId", sessionId)
            put("feature", feature)
            put("sdp", sdp)
        }
        sendToDevice(deviceId, WsEvent.WEBRTC_ANSWER, payload)
    }

    fun sendWebRtcIce(deviceId: String, sessionId: String, feature: String, candidate: String, sdpMid: String, sdpMLineIndex: Int) {
        val payload = JSONObject().apply {
            put("sessionId", sessionId)
            put("feature", feature)
            put("candidate", candidate)
            put("sdpMid", sdpMid)
            put("sdpMLineIndex", sdpMLineIndex)
        }
        sendToDevice(deviceId, WsEvent.WEBRTC_ICE, payload)
    }

    fun renameDevice(deviceId: String, newName: String): Boolean {
        val ok = database.renameDevice(deviceId, newName)
        if (ok) {
            runtimeDevices[deviceId]?.let { runtimeDevices[deviceId] = it.copy(name = newName.trim()) }
            sendToDevice(deviceId, WsEvent.SERVER_RENAMED, JSONObject().put("name", newName.trim()))
            publishDevices()
        }
        return ok
    }

    fun unpairDevice(deviceId: String): Boolean {
        val ok = database.revokeDevice(deviceId)
        if (ok) {
            val dev = runtimeDevices.remove(deviceId)
            dev?.authorizedSessionId?.let { signalReceiver?.onClientSessionEnded(deviceId, it) }
            val sock = sockets.remove(deviceId)
            scope.launch {
                runCatching {
                    sock?.send(Frame.Text(ProtocolHelper.envelope(WsEvent.SERVER_REVOKED, JSONObject().put("reason", "unpaired_by_admin"))))
                    sock?.close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Unpaired"))
                }
            }
            publishDevices()
        }
        return ok
    }

    fun getDevice(deviceId: String): RegisteredDevice? = runtimeDevices[deviceId]

    private fun sendToDevice(deviceId: String, type: String, payload: JSONObject) {
        val sock = sockets[deviceId] ?: return
        val frame = ProtocolHelper.envelope(type, payload)
        scope.launch {
            runCatching { sock.send(Frame.Text(frame)) }
                .onFailure { Log.w(TAG, "Failed sending $type to $deviceId: ${it.message}") }
        }
    }

    private fun markDeviceOfflineLocal(deviceId: String) {
        val dev = runtimeDevices[deviceId] ?: return
        runtimeDevices[deviceId] = dev.copy(
            isOnline = false,
            lastSeenAt = System.currentTimeMillis(),
            authorizedSessionId = null,
            pendingAuthSessionId = null,
            approvedResources = emptySet(),
            cameraState = FeatureState.IDLE,
            microphoneState = FeatureState.IDLE,
            locationState = FeatureState.IDLE,
            liveLocation = null
        )
        publishDevices()
    }

    private fun publishDevices() {
        val sorted = runtimeDevices.values.sortedWith(
            compareByDescending<RegisteredDevice> { it.isOnline }
                .thenByDescending { it.hasActiveSharing }
                .thenByDescending { it.lastSeenAt }
        )
        _devicesState.value = sorted
    }

    private fun findAvailablePort(startPort: Int): Int? {
        for (port in startPort..(startPort + 10)) {
            try {
                ServerSocket(port).use { return port }
            } catch (_: Exception) {
                // try next port
            }
        }
        return null
    }

    private fun isRateLimited(key: String): Boolean {
        val now = System.currentTimeMillis()
        val windowStart = now - 10 * 60 * 1000L
        val list = failedPairAttempts[key] ?: return false
        synchronized(list) {
            list.removeAll { it < windowStart }
            return list.size >= 15
        }
    }

    private fun recordFailedPair(key: String) {
        val now = System.currentTimeMillis()
        val list = failedPairAttempts.computeIfAbsent(key) { mutableListOf() }
        synchronized(list) {
            list.add(now)
        }
    }

    companion object {
        private const val TAG = "LocalDeviceServer"
    }
}
