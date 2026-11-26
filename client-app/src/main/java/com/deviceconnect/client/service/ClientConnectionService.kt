package com.deviceconnect.client.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.deviceconnect.client.AuthorizationActivity
import com.deviceconnect.client.MainActivity
import com.deviceconnect.client.R
import com.deviceconnect.client.data.ClientConfig
import com.deviceconnect.client.data.ClientConnStatus
import com.deviceconnect.client.data.ClientState
import com.deviceconnect.client.location.AdaptiveLocationTracker
import com.deviceconnect.client.location.ClientLocationFix
import com.deviceconnect.client.media.ClientWebRtcListener
import com.deviceconnect.client.media.ClientWebRtcManager
import com.deviceconnect.client.utils.ClientPermissions
import com.deviceconnect.shared.net.NetworkUtils
import com.deviceconnect.shared.protocol.FeatureState
import com.deviceconnect.shared.protocol.FeatureType
import com.deviceconnect.shared.protocol.ProtocolHelper
import com.deviceconnect.shared.protocol.WsEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import org.webrtc.IceCandidate
import java.util.concurrent.TimeUnit

class ClientConnectionService : Service(), ClientWebRtcListener {

    private lateinit var config: ClientConfig
    private lateinit var webRtc: ClientWebRtcManager
    private lateinit var locationTracker: AdaptiveLocationTracker

    private val wsClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(25, TimeUnit.SECONDS)
        .build()

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var webSocket: WebSocket? = null
    private var reconnectJob: Job? = null
    private var reconnectDelayMs = 2_000L
    private var shouldStayConnected = false

    override fun onCreate() {
        super.onCreate()
        config = ClientConfig(this)
        webRtc = ClientWebRtcManager(this, this)
        locationTracker = AdaptiveLocationTracker(this)
        createNotificationChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        updateForegroundNotification()

        when (intent?.action) {
            ACTION_STOP -> {
                shouldStayConnected = false
                revokeActiveSession("service_stopped", notifyServer = true)
                disconnectSocket()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_AUTH_RESPONSE -> {
                cancelAuthNotification()
                val sessionId = intent.getStringExtra(EXTRA_SESSION_ID).orEmpty()
                val decision = intent.getStringExtra(EXTRA_DECISION).orEmpty()
                val approved = intent.getStringArrayListExtra(EXTRA_RESOURCES)?.toSet() ?: emptySet()
                handleUserAuthDecision(sessionId, decision, approved)
            }
            ACTION_STOP_SHARING -> {
                revokeActiveSession("stopped_by_user", notifyServer = true)
            }
            else -> {
                if (config.isPaired && config.isConnectionEnabled) {
                    shouldStayConnected = true
                    connectSocket()
                } else {
                    shouldStayConnected = false
                    ClientState.setConnection(ClientConnStatus.DISCONNECTED, "Disconnected")
                    stopSelf()
                    return START_NOT_STICKY
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        shouldStayConnected = false
        reconnectJob?.cancel()
        revokeActiveSession("service_destroyed", notifyServer = false)
        disconnectSocket()
        webRtc.release()
        scope.cancel()
        ClientState.setConnection(ClientConnStatus.DISCONNECTED, "Disconnected")
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun connectSocket() {
        if (!config.isPaired || !shouldStayConnected) return
        if (webSocket != null) return

        reconnectJob?.cancel()
        ClientState.setConnection(ClientConnStatus.CONNECTING, "Connecting to Admin...")

        val wsUrl = buildWsUrl(config.serverUrl)
        val req = Request.Builder()
            .url(wsUrl)
            .header("X-Device-Id", config.deviceId)
            .header("X-Device-Token", config.deviceToken)
            .header("X-Device-Model", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
            .header("X-Android-Version", Build.VERSION.RELEASE)
            .header("X-App-Version", "2.1.0")
            .build()

        webSocket = wsClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                reconnectDelayMs = 2_000L
                val net = NetworkUtils.getLocalNetworkInfo(this@ClientConnectionService)
                ClientState.setConnection(ClientConnStatus.CONNECTED, "Connected · ${net.transportLabel}")
                sendStatusSnapshot()
                scope.launch { updateForegroundNotification() }
            }

            override fun onMessage(ws: WebSocket, text: String) {
                val parsed = ProtocolHelper.parseEnvelope(text) ?: return
                scope.launch { handleServerMessage(parsed.first, parsed.second) }
            }

            override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                ws.close(1000, null)
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                scope.launch { onSocketLost(code, reason) }
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                val code = response?.code ?: 0
                scope.launch { onSocketLost(code, t.message ?: "Connection failed") }
            }
        })
    }

    private fun onSocketLost(code: Int, reason: String) {
        webSocket = null
        // Always stop active sensors when connection drops; never auto-restart on reconnect
        revokeActiveSession("connection_lost", notifyServer = false)

        if (code == 401 || code == 1008 || reason.contains("Unauthorized", ignoreCase = true)) {
            shouldStayConnected = false
            config.clearPairing()
            ClientState.setConnection(ClientConnStatus.DISCONNECTED, "Credentials revoked")
            stopSelf()
            return
        }

        if (shouldStayConnected && config.isPaired && config.isConnectionEnabled) {
            ClientState.setConnection(ClientConnStatus.CONNECTING, "Reconnecting...")
            updateForegroundNotification()
            scheduleReconnect()
        } else {
            ClientState.setConnection(ClientConnStatus.DISCONNECTED, "Disconnected")
            updateForegroundNotification()
        }
    }

    private fun scheduleReconnect() {
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            delay(reconnectDelayMs)
            reconnectDelayMs = (reconnectDelayMs * 2).coerceAtMost(15_000L)
            if (shouldStayConnected && config.isPaired && config.isConnectionEnabled) {
                connectSocket()
            }
        }
    }

    private fun disconnectSocket() {
        reconnectJob?.cancel()
        val ws = webSocket
        webSocket = null
        runCatching { ws?.close(1000, "Client disconnected") }
    }

    private fun handleServerMessage(type: String, payload: JSONObject) {
        when (type) {
            WsEvent.SERVER_WELCOME -> {
                val serverName = payload.optString("deviceName", "")
                if (serverName.isNotBlank()) config.deviceName = serverName
                sendStatusSnapshot()
            }

            WsEvent.SERVER_RENAMED -> {
                val newName = payload.optString("name", "")
                if (newName.isNotBlank()) config.deviceName = newName
            }

            WsEvent.SERVER_REVOKED -> {
                shouldStayConnected = false
                revokeActiveSession("unpaired_by_admin", notifyServer = false)
                config.clearPairing()
                disconnectSocket()
                ClientState.setConnection(ClientConnStatus.DISCONNECTED, "Unpaired by Admin")
                stopSelf()
            }

            WsEvent.ADMIN_AUTH_REQUEST -> {
                val sessionId = payload.optString("sessionId", "")
                val requested = ProtocolHelper.jsonArrayToStringSet(payload.optJSONArray("requestedResources"))
                if (sessionId.isNotBlank()) {
                    presentAuthorizationPrompt(sessionId, requested)
                }
            }

            WsEvent.SESSION_REVOKE -> {
                cancelAuthNotification()
                revokeActiveSession(payload.optString("reason", "stopped_by_admin"), notifyServer = false)
            }

            WsEvent.ADMIN_FEATURE_CONTROL -> {
                handleFeatureControl(payload)
            }

            WsEvent.WEBRTC_ANSWER -> {
                val sessionId = payload.optString("sessionId", "")
                val feature = payload.optString("feature", "")
                val sdp = payload.optString("sdp", "")
                if (sessionId == ClientState.state.value.authorizedSessionId && sdp.isNotBlank()) {
                    webRtc.handleAnswer(feature, sdp)
                }
            }

            WsEvent.WEBRTC_ICE -> {
                val sessionId = payload.optString("sessionId", "")
                val feature = payload.optString("feature", "")
                val cand = payload.optString("candidate", "")
                val mid = payload.optString("sdpMid", "")
                val idx = payload.optInt("sdpMLineIndex", 0)
                if (sessionId == ClientState.state.value.authorizedSessionId && cand.isNotBlank()) {
                    webRtc.handleIce(feature, cand, mid, idx)
                }
            }
        }
    }

    private fun presentAuthorizationPrompt(sessionId: String, requested: Set<String>) {
        val authIntent = Intent(this, AuthorizationActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_SESSION_ID, sessionId)
            putStringArrayListExtra(EXTRA_RESOURCES, ArrayList(requested))
        }

        val pending = PendingIntent.getActivity(
            this,
            AUTH_NOTIFICATION_ID,
            authIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val declineIntent = Intent(this, ClientConnectionService::class.java).apply {
            action = ACTION_AUTH_RESPONSE
            putExtra(EXTRA_SESSION_ID, sessionId)
            putExtra(EXTRA_DECISION, "declined")
        }
        val declinePending = PendingIntent.getService(
            this,
            AUTH_NOTIFICATION_ID + 1,
            declineIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(this, CHANNEL_AUTH)
            .setSmallIcon(R.drawable.ic_client_logo)
            .setContentTitle("Sharing Authorization Request")
            .setContentText("Device Connect Admin requested access to: ${requested.joinToString(", ")}.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .addAction(0, "Review", pending)
            .addAction(0, "Decline", declinePending)
            .build()

        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(AUTH_NOTIFICATION_ID, notif)

        runCatching { startActivity(authIntent) }
    }

    private fun cancelAuthNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(AUTH_NOTIFICATION_ID)
    }

    private fun handleUserAuthDecision(sessionId: String, decision: String, approvedResources: Set<String>) {
        if (decision == "authorized" && approvedResources.isNotEmpty()) {
            ClientState.setAuthorizedSession(sessionId, approvedResources)
            val payload = JSONObject().apply {
                put("sessionId", sessionId)
                put("decision", "authorized")
                put("approvedResources", ProtocolHelper.stringCollectionToJsonArray(approvedResources))
            }
            sendWs(WsEvent.CLIENT_AUTH_RESPONSE, payload)
        } else {
            val payload = JSONObject().apply {
                put("sessionId", sessionId)
                put("decision", "declined")
                put("reason", "declined_by_user")
            }
            sendWs(WsEvent.CLIENT_AUTH_RESPONSE, payload)
        }
        updateForegroundNotification()
        sendStatusSnapshot()
    }

    private fun handleFeatureControl(payload: JSONObject) {
        val st = ClientState.state.value
        val sessionId = payload.optString("sessionId", "")
        val feature = payload.optString("feature", "")
        val action = payload.optString("action", "")
        val facing = payload.optString("cameraFacing", "rear").ifBlank { "rear" }

        // Strict authorization guard: refuse any control outside user-approved session/resources
        if (sessionId.isBlank() || sessionId != st.authorizedSessionId || !st.approvedResources.contains(feature)) {
            sendFeatureState(sessionId, feature, FeatureState.UNAVAILABLE, reason = "not_authorized")
            return
        }

        when (feature) {
            FeatureType.CAMERA -> when (action) {
                "start" -> {
                    if (!ClientPermissions.hasCamera(this)) {
                        ClientState.setFeatureState(FeatureType.CAMERA, FeatureState.UNAVAILABLE)
                        sendFeatureState(sessionId, FeatureType.CAMERA, FeatureState.UNAVAILABLE, reason = "Camera permission is unavailable.")
                        return
                    }
                    ClientState.setFeatureState(FeatureType.CAMERA, FeatureState.CONNECTING, facing)
                    updateForegroundNotification()
                    sendFeatureState(sessionId, FeatureType.CAMERA, FeatureState.CONNECTING, facing)
                    webRtc.startCamera(sessionId, facing)
                }
                "switch_camera" -> {
                    webRtc.switchCamera { newFacing ->
                        ClientState.setFeatureState(FeatureType.CAMERA, ClientState.state.value.cameraState, newFacing)
                        sendFeatureState(sessionId, FeatureType.CAMERA, ClientState.state.value.cameraState, newFacing)
                    }
                }
                "stop" -> {
                    ClientState.setFeatureState(FeatureType.CAMERA, FeatureState.STOPPING)
                    webRtc.stopFeature(FeatureType.CAMERA)
                    ClientState.setFeatureState(FeatureType.CAMERA, FeatureState.IDLE)
                    updateForegroundNotification()
                    sendFeatureState(sessionId, FeatureType.CAMERA, FeatureState.IDLE)
                }
            }

            FeatureType.MICROPHONE -> when (action) {
                "start" -> {
                    if (!ClientPermissions.hasMicrophone(this)) {
                        ClientState.setFeatureState(FeatureType.MICROPHONE, FeatureState.UNAVAILABLE)
                        sendFeatureState(sessionId, FeatureType.MICROPHONE, FeatureState.UNAVAILABLE, reason = "Microphone permission is unavailable.")
                        return
                    }
                    ClientState.setFeatureState(FeatureType.MICROPHONE, FeatureState.CONNECTING)
                    updateForegroundNotification()
                    sendFeatureState(sessionId, FeatureType.MICROPHONE, FeatureState.CONNECTING)
                    webRtc.startMicrophone(sessionId)
                }
                "stop" -> {
                    ClientState.setFeatureState(FeatureType.MICROPHONE, FeatureState.STOPPING)
                    webRtc.stopFeature(FeatureType.MICROPHONE)
                    ClientState.setFeatureState(FeatureType.MICROPHONE, FeatureState.IDLE)
                    updateForegroundNotification()
                    sendFeatureState(sessionId, FeatureType.MICROPHONE, FeatureState.IDLE)
                }
            }

            FeatureType.LOCATION -> when (action) {
                "start" -> {
                    if (!ClientPermissions.hasLocation(this)) {
                        ClientState.setFeatureState(FeatureType.LOCATION, FeatureState.UNAVAILABLE)
                        sendFeatureState(sessionId, FeatureType.LOCATION, FeatureState.UNAVAILABLE, reason = "Location permission is unavailable.")
                        return
                    }
                    if (!ClientPermissions.isLocationServiceEnabled(this)) {
                        ClientState.setFeatureState(FeatureType.LOCATION, FeatureState.UNAVAILABLE)
                        sendFeatureState(sessionId, FeatureType.LOCATION, FeatureState.UNAVAILABLE, reason = "Location services are disabled.")
                        return
                    }
                    ClientState.setFeatureState(FeatureType.LOCATION, FeatureState.CONNECTING)
                    updateForegroundNotification()
                    sendFeatureState(sessionId, FeatureType.LOCATION, FeatureState.CONNECTING)
                    locationTracker.start(
                        sessionId = sessionId,
                        onFix = { id, fix -> onLocationFix(id, fix) },
                        onError = { err ->
                            ClientState.setFeatureState(FeatureType.LOCATION, FeatureState.UNAVAILABLE)
                            updateForegroundNotification()
                            sendFeatureState(sessionId, FeatureType.LOCATION, FeatureState.UNAVAILABLE, reason = err)
                        }
                    )
                }
                "stop" -> {
                    ClientState.setFeatureState(FeatureType.LOCATION, FeatureState.STOPPING)
                    locationTracker.stop()
                    ClientState.setFeatureState(FeatureType.LOCATION, FeatureState.IDLE)
                    updateForegroundNotification()
                    sendFeatureState(sessionId, FeatureType.LOCATION, FeatureState.IDLE)
                }
            }
        }
    }

    private fun onLocationFix(sessionId: String, fix: ClientLocationFix) {
        if (ClientState.state.value.authorizedSessionId != sessionId) {
            locationTracker.stop()
            return
        }
        if (ClientState.state.value.locationState != FeatureState.SHARING) {
            ClientState.setFeatureState(FeatureType.LOCATION, FeatureState.SHARING)
            updateForegroundNotification()
        }
        val payload = JSONObject().apply {
            put("sessionId", sessionId)
            put("latitude", fix.latitude)
            put("longitude", fix.longitude)
            put("accuracy", fix.accuracy.toDouble())
            fix.speed?.let { put("speed", it.toDouble()) }
            put("provider", fix.provider)
            put("timestamp", fix.timestamp)
        }
        sendWs(WsEvent.LOCATION_UPDATE, payload)
    }

    private fun revokeActiveSession(reason: String, notifyServer: Boolean) {
        val currentSess = ClientState.state.value.authorizedSessionId
        webRtc.stopAll()
        locationTracker.stop()
        ClientState.clearSession()
        cancelAuthNotification()

        if (notifyServer && !currentSess.isNullOrBlank()) {
            sendWs(
                WsEvent.SESSION_REVOKE,
                JSONObject().put("sessionId", currentSess).put("reason", reason).put("actor", "client_user")
            )
        }
        updateForegroundNotification()
    }

    // --- ClientWebRtcListener ---
    override fun onLocalOffer(sessionId: String, feature: String, sdp: String) {
        sendWs(
            WsEvent.WEBRTC_OFFER,
            JSONObject().put("sessionId", sessionId).put("feature", feature).put("sdp", sdp)
        )
    }

    override fun onLocalIce(sessionId: String, feature: String, candidate: IceCandidate) {
        sendWs(
            WsEvent.WEBRTC_ICE,
            JSONObject()
                .put("sessionId", sessionId)
                .put("feature", feature)
                .put("candidate", candidate.sdp)
                .put("sdpMid", candidate.sdpMid)
                .put("sdpMLineIndex", candidate.sdpMLineIndex)
        )
    }

    override fun onPeerConnected(feature: String) {
        val sessId = ClientState.state.value.authorizedSessionId ?: return
        ClientState.setFeatureState(feature, FeatureState.SHARING)
        scope.launch { updateForegroundNotification() }
        sendFeatureState(sessId, feature, FeatureState.SHARING, ClientState.state.value.cameraFacing)
    }

    override fun onPeerDisconnected(feature: String, reason: String) {
        val sessId = ClientState.state.value.authorizedSessionId.orEmpty()
        webRtc.stopFeature(feature)
        ClientState.setFeatureState(feature, FeatureState.UNAVAILABLE)
        scope.launch { updateForegroundNotification() }
        if (sessId.isNotBlank()) {
            sendFeatureState(sessId, feature, FeatureState.UNAVAILABLE, reason = reason)
        }
    }

    private fun sendFeatureState(
        sessionId: String,
        feature: String,
        state: String,
        cameraFacing: String? = null,
        reason: String? = null
    ) {
        val obj = JSONObject().apply {
            put("sessionId", sessionId)
            put("feature", feature)
            put("state", state)
            if (!cameraFacing.isNullOrBlank()) put("cameraFacing", cameraFacing)
            if (!reason.isNullOrBlank()) put("reason", reason)
        }
        sendWs(WsEvent.CLIENT_FEATURE_STATE, obj)
    }

    private fun sendStatusSnapshot() {
        val st = ClientState.state.value
        val net = NetworkUtils.getLocalNetworkInfo(this)
        val payload = JSONObject().apply {
            put("networkType", net.transportLabel)
            put("batteryLevel", ClientPermissions.getBatteryLevel(this@ClientConnectionService))
            put("permCamera", ClientPermissions.hasCamera(this@ClientConnectionService))
            put("permMicrophone", ClientPermissions.hasMicrophone(this@ClientConnectionService))
            put("permLocation", ClientPermissions.hasLocation(this@ClientConnectionService))
            put("locationServiceEnabled", ClientPermissions.isLocationServiceEnabled(this@ClientConnectionService))
            put("authorizedSessionId", st.authorizedSessionId ?: "")
            put("authorizedResources", ProtocolHelper.stringCollectionToJsonArray(st.approvedResources))
            put(
                "featureStates",
                JSONObject()
                    .put(FeatureType.CAMERA, st.cameraState)
                    .put(FeatureType.MICROPHONE, st.microphoneState)
                    .put(FeatureType.LOCATION, st.locationState)
            )
        }
        sendWs(WsEvent.CLIENT_STATUS, payload)
    }

    private fun sendWs(type: String, payload: JSONObject) {
        webSocket?.send(ProtocolHelper.envelope(type, payload))
    }

    private fun buildWsUrl(httpUrl: String): String {
        val base = httpUrl.trim().trimEnd('/')
        val wsBase = when {
            base.startsWith("https://") -> "wss://" + base.removePrefix("https://")
            base.startsWith("http://") -> "ws://" + base.removePrefix("http://")
            else -> "ws://$base"
        }
        return "$wsBase/ws/device"
    }

    private fun computeForegroundTypes(): Int {
        var mask = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        val st = ClientState.state.value
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if ((st.cameraState == FeatureState.SHARING || st.cameraState == FeatureState.CONNECTING) && ClientPermissions.hasCamera(this)) {
                mask = mask or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            }
            if ((st.microphoneState == FeatureState.SHARING || st.microphoneState == FeatureState.CONNECTING) && ClientPermissions.hasMicrophone(this)) {
                mask = mask or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if ((st.locationState == FeatureState.SHARING || st.locationState == FeatureState.CONNECTING) && ClientPermissions.hasLocation(this)) {
                mask = mask or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            }
        }
        return mask
    }

    private fun updateForegroundNotification() {
        val st = ClientState.state.value
        val activeLabels = mutableListOf<String>()
        if (st.cameraState == FeatureState.SHARING) activeLabels.add("Camera")
        if (st.microphoneState == FeatureState.SHARING) activeLabels.add("Mic")
        if (st.locationState == FeatureState.SHARING) activeLabels.add("GPS")

        val title = when {
            activeLabels.isNotEmpty() -> "Live Sharing: ${activeLabels.joinToString(", ")}"
            st.isSessionAuthorized -> "Sharing Session Authorized"
            else -> "Device Connect Client"
        }
        val text = when {
            activeLabels.isNotEmpty() -> "Active sensors streaming. Tap Stop Sharing to end immediately."
            st.isSessionAuthorized -> "Approved resources: ${st.approvedResources.joinToString(", ")}"
            else -> st.statusDetail
        }

        val openPending = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_client_logo)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(!st.isSessionAuthorized)

        if (st.isSessionAuthorized || activeLabels.isNotEmpty()) {
            val stopIntent = Intent(this, ClientConnectionService::class.java).apply { action = ACTION_STOP_SHARING }
            val stopPending = PendingIntent.getService(
                this, 4002, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "Stop Sharing", stopPending)
        }

        val notif: Notification = builder.build()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(this, SERVICE_NOTIFICATION_ID, notif, computeForegroundTypes())
            } else {
                startForeground(SERVICE_NOTIFICATION_ID, notif)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Foreground elevation fallback: ${e.message}")
            startForeground(SERVICE_NOTIFICATION_ID, notif)
        }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_SERVICE, "Client Connection & Sharing", NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                }
            )
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_AUTH, "Session Authorization Requests", NotificationManager.IMPORTANCE_HIGH)
            )
        }
    }

    companion object {
        private const val TAG = "ClientConnService"
        private const val SERVICE_NOTIFICATION_ID = 4001
        private const val AUTH_NOTIFICATION_ID = 4002
        private const val CHANNEL_SERVICE = "dc_client_service"
        private const val CHANNEL_AUTH = "dc_client_auth"

        const val ACTION_START = "com.deviceconnect.client.START"
        const val ACTION_STOP = "com.deviceconnect.client.STOP"
        const val ACTION_AUTH_RESPONSE = "com.deviceconnect.client.AUTH_RESPONSE"
        const val ACTION_STOP_SHARING = "com.deviceconnect.client.STOP_SHARING"

        const val EXTRA_SESSION_ID = "extra_session_id"
        const val EXTRA_DECISION = "extra_decision"
        const val EXTRA_RESOURCES = "extra_resources"

        fun start(context: Context) {
            val intent = Intent(context, ClientConnectionService::class.java).apply { action = ACTION_START }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.startService(Intent(context, ClientConnectionService::class.java).apply { action = ACTION_STOP })
        }

        fun stopSharing(context: Context) {
            context.startService(Intent(context, ClientConnectionService::class.java).apply { action = ACTION_STOP_SHARING })
        }

        fun sendAuthResponse(context: Context, sessionId: String, decision: String, approved: ArrayList<String>) {
            val intent = Intent(context, ClientConnectionService::class.java).apply {
                action = ACTION_AUTH_RESPONSE
                putExtra(EXTRA_SESSION_ID, sessionId)
                putExtra(EXTRA_DECISION, decision)
                putStringArrayListExtra(EXTRA_RESOURCES, approved)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
