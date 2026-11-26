package com.deviceconnect.client.media

import android.content.Context
import android.util.Log
import com.deviceconnect.shared.protocol.FeatureType
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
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
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import java.util.concurrent.ConcurrentHashMap

interface ClientWebRtcListener {
    fun onLocalOffer(sessionId: String, feature: String, sdp: String)
    fun onLocalIce(sessionId: String, feature: String, candidate: IceCandidate)
    fun onPeerConnected(feature: String)
    fun onPeerDisconnected(feature: String, reason: String)
}

/**
 * Independent WebRTC sender for Camera and Microphone.
 * - Works over local Wi-Fi without requiring internet STUN/TURN servers (host ICE candidates).
 * - Microphone-only sharing strictly never initializes or opens the camera.
 */
class ClientWebRtcManager(
    private val context: Context,
    private val listener: ClientWebRtcListener
) {
    private data class ActivePeer(
        val sessionId: String,
        val feature: String,
        val pc: PeerConnection,
        val capturer: CameraVideoCapturer? = null,
        val surfaceHelper: SurfaceTextureHelper? = null,
        val videoSource: VideoSource? = null,
        val videoTrack: VideoTrack? = null,
        val audioSource: AudioSource? = null,
        val audioTrack: AudioTrack? = null,
        var cameraFacing: String = "rear"
    )

    private var eglBase: EglBase? = null
    private var factory: PeerConnectionFactory? = null
    private val peers = ConcurrentHashMap<String, ActivePeer>() // key = feature ("camera" or "microphone")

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

    fun startCamera(sessionId: String, facing: String) {
        stopFeature(FeatureType.CAMERA)
        try {
            ensureFactory()
            val pcf = factory ?: error("WebRTC factory unavailable")
            val egl = eglBase ?: error("EglBase unavailable")

            val capturer = createCameraCapturer(facing == "front")
                ?: error("Camera unavailable on this device")

            val rtcConfig = PeerConnection.RTCConfiguration(emptyList()).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            }
            val pc = pcf.createPeerConnection(rtcConfig, createObserver(sessionId, FeatureType.CAMERA))
                ?: error("Failed to create camera PeerConnection")

            val surfaceHelper = SurfaceTextureHelper.create("DcClientCam", egl.eglBaseContext)
            val videoSource = pcf.createVideoSource(capturer.isScreencast)
            capturer.initialize(surfaceHelper, context.applicationContext, videoSource.capturerObserver)
            // Balanced low-latency Wi-Fi & battery-friendly profile
            capturer.startCapture(640, 480, 24)

            val videoTrack = pcf.createVideoTrack("dc_cam_$sessionId", videoSource)
            videoTrack.setEnabled(true)

            val sender = pc.addTrack(videoTrack, listOf("dc_cam_stream"))
            try {
                val params = sender.parameters
                if (params.encodings.isNotEmpty()) {
                    params.encodings[0].maxBitrateBps = 900_000
                    params.encodings[0].minBitrateBps = 150_000
                    sender.parameters = params
                }
            } catch (_: Exception) {}

            peers[FeatureType.CAMERA] = ActivePeer(
                sessionId = sessionId,
                feature = FeatureType.CAMERA,
                pc = pc,
                capturer = capturer,
                surfaceHelper = surfaceHelper,
                videoSource = videoSource,
                videoTrack = videoTrack,
                cameraFacing = facing
            )
            createOffer(sessionId, FeatureType.CAMERA, pc)
        } catch (e: Exception) {
            Log.e(TAG, "Camera start failed", e)
            stopFeature(FeatureType.CAMERA)
            listener.onPeerDisconnected(FeatureType.CAMERA, e.message ?: "Camera unavailable")
        }
    }

    fun switchCamera(onSwitched: (String) -> Unit) {
        val cam = peers[FeatureType.CAMERA] ?: return
        val capturer = cam.capturer ?: return
        capturer.switchCamera(object : CameraVideoCapturer.CameraSwitchHandler {
            override fun onCameraSwitchDone(isFront: Boolean) {
                val facing = if (isFront) "front" else "rear"
                cam.cameraFacing = facing
                onSwitched(facing)
            }

            override fun onCameraSwitchError(err: String?) {
                Log.w(TAG, "Camera switch failed: $err")
            }
        })
    }

    fun startMicrophone(sessionId: String) {
        stopFeature(FeatureType.MICROPHONE)
        try {
            ensureFactory()
            val pcf = factory ?: error("WebRTC factory unavailable")

            val rtcConfig = PeerConnection.RTCConfiguration(emptyList()).apply {
                sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY
            }
            val pc = pcf.createPeerConnection(rtcConfig, createObserver(sessionId, FeatureType.MICROPHONE))
                ?: error("Failed to create audio PeerConnection")

            val audioConstraints = MediaConstraints().apply {
                mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
                mandatory.add(MediaConstraints.KeyValuePair("googAutoGainControl", "true"))
            }
            val audioSource = pcf.createAudioSource(audioConstraints)
            val audioTrack = pcf.createAudioTrack("dc_mic_$sessionId", audioSource)
            audioTrack.setEnabled(true)

            pc.addTrack(audioTrack, listOf("dc_mic_stream"))

            peers[FeatureType.MICROPHONE] = ActivePeer(
                sessionId = sessionId,
                feature = FeatureType.MICROPHONE,
                pc = pc,
                audioSource = audioSource,
                audioTrack = audioTrack
            )
            createOffer(sessionId, FeatureType.MICROPHONE, pc)
        } catch (e: Exception) {
            Log.e(TAG, "Microphone start failed", e)
            stopFeature(FeatureType.MICROPHONE)
            listener.onPeerDisconnected(FeatureType.MICROPHONE, e.message ?: "Microphone unavailable")
        }
    }

    fun handleAnswer(feature: String, sdp: String) {
        val pc = peers[feature]?.pc ?: return
        pc.setRemoteDescription(simpleSdpObserver("setAnswer"), SessionDescription(SessionDescription.Type.ANSWER, sdp))
    }

    fun handleIce(feature: String, candidate: String, sdpMid: String, sdpMLineIndex: Int) {
        val pc = peers[feature]?.pc ?: return
        pc.addIceCandidate(IceCandidate(sdpMid, sdpMLineIndex, candidate))
    }

    fun stopFeature(feature: String) {
        val peer = peers.remove(feature) ?: return
        try { peer.capturer?.stopCapture() } catch (_: Exception) {}
        try { peer.capturer?.dispose() } catch (_: Exception) {}
        try { peer.videoTrack?.dispose() } catch (_: Exception) {}
        try { peer.videoSource?.dispose() } catch (_: Exception) {}
        try { peer.surfaceHelper?.dispose() } catch (_: Exception) {}
        try { peer.audioTrack?.dispose() } catch (_: Exception) {}
        try { peer.audioSource?.dispose() } catch (_: Exception) {}
        try {
            peer.pc.close()
            peer.pc.dispose()
        } catch (_: Exception) {}
    }

    fun stopAll() {
        for (k in peers.keys.toList()) {
            stopFeature(k)
        }
    }

    fun release() {
        stopAll()
        try { factory?.dispose() } catch (_: Exception) {}
        factory = null
        try { eglBase?.release() } catch (_: Exception) {}
        eglBase = null
    }

    private fun createCameraCapturer(preferFront: Boolean): CameraVideoCapturer? {
        val enumerator = Camera2Enumerator(context.applicationContext)
        val names = enumerator.deviceNames
        val chosen = names.firstOrNull {
            if (preferFront) enumerator.isFrontFacing(it) else enumerator.isBackFacing(it)
        } ?: names.firstOrNull() ?: return null
        return enumerator.createCapturer(chosen, null)
    }

    private fun createOffer(sessionId: String, feature: String, pc: PeerConnection) {
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "false"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "false"))
        }
        pc.createOffer(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription?) {
                if (desc == null) return
                pc.setLocalDescription(object : SdpObserver {
                    override fun onSetSuccess() {
                        listener.onLocalOffer(sessionId, feature, desc.description)
                    }
                    override fun onSetFailure(err: String?) {
                        listener.onPeerDisconnected(feature, "SDP error: $err")
                    }
                    override fun onCreateSuccess(p0: SessionDescription?) {}
                    override fun onCreateFailure(p0: String?) {}
                }, desc)
            }
            override fun onCreateFailure(err: String?) {
                listener.onPeerDisconnected(feature, "Offer failed: $err")
            }
            override fun onSetSuccess() {}
            override fun onSetFailure(p0: String?) {}
        }, constraints)
    }

    private fun createObserver(sessionId: String, feature: String) = object : PeerConnection.Observer {
        override fun onSignalingChange(s: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(s: PeerConnection.IceConnectionState?) {}
        override fun onIceConnectionReceivingChange(r: Boolean) {}
        override fun onIceGatheringChange(s: PeerConnection.IceGatheringState?) {}
        override fun onIceCandidate(c: IceCandidate?) {
            if (c != null) listener.onLocalIce(sessionId, feature, c)
        }
        override fun onIceCandidatesRemoved(c: Array<out IceCandidate>?) {}
        override fun onAddStream(s: MediaStream?) {}
        override fun onRemoveStream(s: MediaStream?) {}
        override fun onDataChannel(d: DataChannel?) {}
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(r: RtpReceiver?, s: Array<out MediaStream>?) {}
        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState?) {
            when (newState) {
                PeerConnection.PeerConnectionState.CONNECTED -> listener.onPeerConnected(feature)
                PeerConnection.PeerConnectionState.FAILED -> listener.onPeerDisconnected(feature, "Media connection failed")
                else -> {}
            }
        }
    }

    private fun simpleSdpObserver(label: String) = object : SdpObserver {
        override fun onCreateSuccess(p0: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(e: String?) { Log.w(TAG, "$label: $e") }
        override fun onSetFailure(e: String?) { Log.w(TAG, "$label: $e") }
    }

    companion object {
        private const val TAG = "ClientWebRtcManager"
    }
}
