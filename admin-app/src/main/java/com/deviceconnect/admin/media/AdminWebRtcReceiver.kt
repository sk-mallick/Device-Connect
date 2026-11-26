package com.deviceconnect.admin.media

import android.content.Context
import android.util.Log
import com.deviceconnect.localserver.server.LocalDeviceServer
import com.deviceconnect.localserver.server.WebRtcSignalReceiver
import com.deviceconnect.shared.protocol.FeatureType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.webrtc.AudioTrack
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import java.util.concurrent.ConcurrentHashMap

data class MediaStatsSnapshot(
    val cameraStatsText: String = "--",
    val micStatsText: String = "--",
    val micAudioLevel: Int = 0, // 0..100 real WebRTC inbound-rtp audioLevel
    val hasActiveVideo: Boolean = false,
    val isMicMuted: Boolean = false
)

class AdminWebRtcReceiver(
    private val context: Context,
    private val server: LocalDeviceServer
) : WebRtcSignalReceiver {

    private data class PeerEntry(
        val key: String,
        val deviceId: String,
        val sessionId: String,
        val feature: String,
        val pc: PeerConnection,
        val pendingIce: MutableList<IceCandidate> = mutableListOf(),
        var remoteDescSet: Boolean = false,
        var videoTrack: VideoTrack? = null,
        var audioTrack: AudioTrack? = null,
        var prevBytes: Long = 0L,
        var prevTs: Long = 0L
    )

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var eglBase: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    private val peers = ConcurrentHashMap<String, PeerEntry>()
    private var activeVideoSink: VideoSink? = null
    private var activeSinkDeviceId: String? = null
    private var statsJob: Job? = null
    private var micMuted = false

    private val _mediaStats = MutableStateFlow(MediaStatsSnapshot())
    val mediaStats: StateFlow<MediaStatsSnapshot> = _mediaStats.asStateFlow()

    @Synchronized
    fun getEglContext(): EglBase.Context {
        ensureFactory()
        return eglBase!!.eglBaseContext
    }

    @Synchronized
    private fun ensureFactory() {
        if (factory != null) return
        val initOptions = PeerConnectionFactory.InitializationOptions.builder(context.applicationContext)
            .setEnableInternalTracer(false)
            .createInitializationOptions()
        PeerConnectionFactory.initialize(initOptions)

        val egl = EglBase.create()
        eglBase = egl
        factory = PeerConnectionFactory.builder()
            .setVideoEncoderFactory(DefaultVideoEncoderFactory(egl.eglBaseContext, true, true))
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(egl.eglBaseContext))
            .createPeerConnectionFactory()
    }

    fun attachVideoSink(deviceId: String, sink: VideoSink?) {
        val oldSink = activeVideoSink
        val oldDev = activeSinkDeviceId
        if (oldSink != null && oldDev != null) {
            peers[peerKey(oldDev, FeatureType.CAMERA)]?.videoTrack?.removeSink(oldSink)
        }
        activeVideoSink = sink
        activeSinkDeviceId = deviceId
        if (sink != null) {
            peers[peerKey(deviceId, FeatureType.CAMERA)]?.videoTrack?.addSink(sink)
        }
    }

    fun setMicMuted(deviceId: String, muted: Boolean) {
        micMuted = muted
        peers[peerKey(deviceId, FeatureType.MICROPHONE)]?.audioTrack?.setEnabled(!muted)
        _mediaStats.value = _mediaStats.value.copy(
            isMicMuted = muted,
            micAudioLevel = if (muted) 0 else _mediaStats.value.micAudioLevel
        )
    }

    override fun onClientWebRtcOffer(deviceId: String, sessionId: String, feature: String, sdp: String) {
        scope.launch {
            handleOfferInternal(deviceId, sessionId, feature, sdp)
        }
    }

    override fun onClientWebRtcIce(
        deviceId: String,
        sessionId: String,
        feature: String,
        candidate: String,
        sdpMid: String,
        sdpMLineIndex: Int
    ) {
        scope.launch {
            val entry = peers[peerKey(deviceId, feature)] ?: return@launch
            val ice = IceCandidate(sdpMid, sdpMLineIndex, candidate)
            if (entry.remoteDescSet) {
                entry.pc.addIceCandidate(ice)
            } else {
                entry.pendingIce.add(ice)
            }
        }
    }

    override fun onClientSessionEnded(deviceId: String, sessionId: String) {
        scope.launch {
            closePeer(deviceId, FeatureType.CAMERA)
            closePeer(deviceId, FeatureType.MICROPHONE)
        }
    }

    override fun onClientFeatureStopped(deviceId: String, feature: String) {
        scope.launch {
            closePeer(deviceId, feature)
        }
    }

    private fun handleOfferInternal(deviceId: String, sessionId: String, feature: String, sdp: String) {
        closePeer(deviceId, feature)
        try {
            ensureFactory()
            val pcf = factory ?: return
            val rtcConfig = PeerConnection.RTCConfiguration(emptyList()).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            }

            val key = peerKey(deviceId, feature)
            val pc = pcf.createPeerConnection(rtcConfig, createObserver(deviceId, sessionId, feature)) ?: return
            val entry = PeerEntry(key, deviceId, sessionId, feature, pc)
            peers[key] = entry

            val remoteDesc = SessionDescription(SessionDescription.Type.OFFER, sdp)
            pc.setRemoteDescription(object : SdpObserver {
                override fun onSetSuccess() {
                    entry.remoteDescSet = true
                    for (c in entry.pendingIce) pc.addIceCandidate(c)
                    entry.pendingIce.clear()

                    val answerConstraints = MediaConstraints().apply {
                        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", if (feature == FeatureType.CAMERA) "true" else "false"))
                        mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", if (feature == FeatureType.MICROPHONE) "true" else "false"))
                    }
                    pc.createAnswer(object : SdpObserver {
                        override fun onCreateSuccess(ans: SessionDescription?) {
                            if (ans == null) return
                            pc.setLocalDescription(object : SdpObserver {
                                override fun onSetSuccess() {
                                    server.sendWebRtcAnswer(deviceId, sessionId, feature, ans.description)
                                }
                                override fun onSetFailure(e: String?) { Log.e(TAG, "setLocalAnswer: $e") }
                                override fun onCreateSuccess(p0: SessionDescription?) {}
                                override fun onCreateFailure(p0: String?) {}
                            }, ans)
                        }
                        override fun onCreateFailure(e: String?) { Log.e(TAG, "createAnswer: $e") }
                        override fun onSetSuccess() {}
                        override fun onSetFailure(p0: String?) {}
                    }, answerConstraints)
                }
                override fun onSetFailure(e: String?) { Log.e(TAG, "setRemoteOffer: $e") }
                override fun onCreateSuccess(p0: SessionDescription?) {}
                override fun onCreateFailure(p0: String?) {}
            }, remoteDesc)

            ensureStatsPolling()
        } catch (e: Exception) {
            Log.e(TAG, "Admin WebRTC offer error", e)
            closePeer(deviceId, feature)
        }
    }

    private fun createObserver(deviceId: String, sessionId: String, feature: String) = object : PeerConnection.Observer {
        override fun onSignalingChange(s: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {}
        override fun onIceConnectionReceivingChange(r: Boolean) {}
        override fun onIceGatheringChange(s: PeerConnection.IceGatheringState?) {}
        override fun onIceCandidate(c: IceCandidate?) {
            if (c != null) {
                server.sendWebRtcIce(deviceId, sessionId, feature, c.sdp, c.sdpMid, c.sdpMLineIndex)
            }
        }
        override fun onIceCandidatesRemoved(c: Array<out IceCandidate>?) {}
        override fun onAddStream(s: MediaStream?) {}
        override fun onRemoveStream(s: MediaStream?) {}
        override fun onDataChannel(d: DataChannel?) {}
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
            val track = receiver?.track() ?: return
            scope.launch {
                val entry = peers[peerKey(deviceId, feature)] ?: return@launch
                if (track is VideoTrack && feature == FeatureType.CAMERA) {
                    entry.videoTrack = track
                    track.setEnabled(true)
                    if (activeSinkDeviceId == deviceId && activeVideoSink != null) {
                        track.addSink(activeVideoSink)
                    }
                    _mediaStats.value = _mediaStats.value.copy(hasActiveVideo = true)
                } else if (track is AudioTrack && feature == FeatureType.MICROPHONE) {
                    entry.audioTrack = track
                    track.setEnabled(!micMuted)
                }
            }
        }
        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
            if (newState == PeerConnection.PeerConnectionState.FAILED || newState == PeerConnection.PeerConnectionState.CLOSED) {
                scope.launch { closePeer(deviceId, feature) }
            }
        }
    }

    private fun ensureStatsPolling() {
        if (statsJob?.isActive == true) return
        statsJob = scope.launch {
            while (isActive && peers.isNotEmpty()) {
                for (entry in peers.values) {
                    pollEntryStats(entry)
                }
                delay(1500)
            }
        }
    }

    private fun pollEntryStats(entry: PeerEntry) {
        entry.pc.getStats { report ->
            var bytes = 0L
            var width = 0
            var height = 0
            var fps = 0.0
            var audioLevel = 0.0
            var rttMs: Long? = null

            for (stat in report.statsMap.values) {
                if (stat.type == "inbound-rtp") {
                    val kind = stat.members["kind"]?.toString()
                    if (kind == "video" && entry.feature == FeatureType.CAMERA) {
                        bytes = (stat.members["bytesReceived"] as? Number)?.toLong() ?: bytes
                        width = (stat.members["frameWidth"] as? Number)?.toInt() ?: width
                        height = (stat.members["frameHeight"] as? Number)?.toInt() ?: height
                        fps = (stat.members["framesPerSecond"] as? Number)?.toDouble() ?: fps
                    } else if (kind == "audio" && entry.feature == FeatureType.MICROPHONE) {
                        bytes = (stat.members["bytesReceived"] as? Number)?.toLong() ?: bytes
                        audioLevel = (stat.members["audioLevel"] as? Number)?.toDouble() ?: audioLevel
                    }
                } else if (stat.type == "candidate-pair" && stat.members["state"] == "succeeded") {
                    val rtt = (stat.members["currentRoundTripTime"] as? Number)?.toDouble()
                    if (rtt != null) rttMs = (rtt * 1000).toLong()
                }
            }

            val now = System.currentTimeMillis()
            val kbps = if (entry.prevTs > 0 && now > entry.prevTs) {
                val deltaBits = (bytes - entry.prevBytes).coerceAtLeast(0L) * 8L
                (deltaBits * 1000L / (now - entry.prevTs) / 1000L).toInt()
            } else 0
            entry.prevBytes = bytes
            entry.prevTs = now

            scope.launch {
                val cur = _mediaStats.value
                if (entry.feature == FeatureType.CAMERA) {
                    val parts = mutableListOf<String>()
                    if (width > 0 && height > 0) parts.add("${width}x${height}")
                    if (fps > 0) parts.add("${fps.toInt()}fps")
                    parts.add("${kbps} kbps")
                    rttMs?.let { parts.add("${it}ms") }
                    _mediaStats.value = cur.copy(cameraStatsText = parts.joinToString(" · "))
                } else if (entry.feature == FeatureType.MICROPHONE) {
                    val lvl = if (micMuted) 0 else (audioLevel * 100).toInt().coerceIn(0, 100)
                    val parts = mutableListOf("${kbps} kbps")
                    rttMs?.let { parts.add("${it}ms") }
                    _mediaStats.value = cur.copy(
                        micStatsText = parts.joinToString(" · "),
                        micAudioLevel = lvl
                    )
                }
            }
        }
    }

    fun closePeer(deviceId: String, feature: String) {
        val entry = peers.remove(peerKey(deviceId, feature)) ?: return
        try {
            activeVideoSink?.let { entry.videoTrack?.removeSink(it) }
        } catch (_: Exception) {}
        try {
            entry.pc.close()
            entry.pc.dispose()
        } catch (_: Exception) {}

        val cur = _mediaStats.value
        if (feature == FeatureType.CAMERA) {
            _mediaStats.value = cur.copy(hasActiveVideo = false, cameraStatsText = "--")
        } else if (feature == FeatureType.MICROPHONE) {
            _mediaStats.value = cur.copy(micAudioLevel = 0, micStatsText = "--")
        }
        if (peers.isEmpty()) {
            statsJob?.cancel()
            statsJob = null
        }
    }

    private fun peerKey(deviceId: String, feature: String) = "$deviceId:$feature"

    companion object {
        private const val TAG = "AdminWebRtcReceiver"
    }
}
