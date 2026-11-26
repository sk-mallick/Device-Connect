package com.deviceconnect.admin

import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.deviceconnect.localserver.model.RegisteredDevice
import com.deviceconnect.shared.protocol.FeatureState
import com.deviceconnect.shared.protocol.FeatureType
import com.deviceconnect.shared.R as SharedR
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DeviceDetailActivity : AppCompatActivity() {

    private lateinit var app: AdminApp
    private var deviceId: String = ""
    private var activeTab: String = FeatureType.CAMERA
    private var isFullscreen = false
    private var rendererInitialized = false
    private var lastActionAt = 0L

    private lateinit var detailRoot: View
    private lateinit var detailDeviceName: TextView
    private lateinit var detailDeviceMeta: TextView
    private lateinit var detailOnlineBadge: TextView
    private lateinit var authStatusTitle: TextView
    private lateinit var authStatusSubtitle: TextView
    private lateinit var requestAuthButton: MaterialButton
    private lateinit var revokeSessionButton: MaterialButton

    private lateinit var tabCameraBtn: MaterialButton
    private lateinit var tabMicBtn: MaterialButton
    private lateinit var tabLocationBtn: MaterialButton
    private lateinit var cameraSection: LinearLayout
    private lateinit var micSection: LinearLayout
    private lateinit var locationSection: LinearLayout

    // Camera views
    private lateinit var videoContainer: FrameLayout
    private lateinit var remoteVideoRenderer: SurfaceViewRenderer
    private lateinit var cameraPlaceholder: View
    private lateinit var cameraOverlayText: TextView
    private lateinit var cameraFeatureBadge: TextView
    private lateinit var cameraQualityText: TextView

    // Audio views
    private lateinit var micFeatureBadge: TextView
    private lateinit var micQualityText: TextView
    private lateinit var micStatusMessage: TextView
    private lateinit var micLevelBar: ProgressBar

    // Location views
    private lateinit var locFeatureBadge: TextView
    private lateinit var locUpdatedText: TextView
    private lateinit var locStatusMessage: TextView
    private lateinit var locCoordsText: TextView

    // Contextual bottom action bar
    private lateinit var contextualActionBar: View
    private lateinit var primaryActionBtn: MaterialButton
    private lateinit var secondaryActionBtn1: MaterialButton
    private lateinit var secondaryActionBtn2: MaterialButton

    private var currentDevice: RegisteredDevice? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as AdminApp
        deviceId = intent.getStringExtra(EXTRA_DEVICE_ID).orEmpty()
        if (deviceId.isBlank()) {
            finish()
            return
        }

        enableEdgeToEdge()
        setContentView(R.layout.activity_device_detail)
        bindViews()
        applyInsets()
        initRenderer()
        setupListeners()
        switchTab(FeatureType.CAMERA)
        observeState()
    }

    override fun onDestroy() {
        app.webRtcReceiver.attachVideoSink(deviceId, null)
        if (rendererInitialized) {
            runCatching {
                remoteVideoRenderer.clearImage()
                remoteVideoRenderer.release()
            }
            rendererInitialized = false
        }
        super.onDestroy()
    }

    private fun bindViews() {
        detailRoot = findViewById(R.id.detailRoot)
        detailDeviceName = findViewById(R.id.detailDeviceName)
        detailDeviceMeta = findViewById(R.id.detailDeviceMeta)
        detailOnlineBadge = findViewById(R.id.detailOnlineBadge)
        authStatusTitle = findViewById(R.id.authStatusTitle)
        authStatusSubtitle = findViewById(R.id.authStatusSubtitle)
        requestAuthButton = findViewById(R.id.requestAuthButton)
        revokeSessionButton = findViewById(R.id.revokeSessionButton)

        tabCameraBtn = findViewById(R.id.tabCameraBtn)
        tabMicBtn = findViewById(R.id.tabMicBtn)
        tabLocationBtn = findViewById(R.id.tabLocationBtn)
        cameraSection = findViewById(R.id.cameraSection)
        micSection = findViewById(R.id.micSection)
        locationSection = findViewById(R.id.locationSection)

        videoContainer = findViewById(R.id.videoContainer)
        remoteVideoRenderer = findViewById(R.id.remoteVideoRenderer)
        cameraPlaceholder = findViewById(R.id.cameraPlaceholder)
        cameraOverlayText = findViewById(R.id.cameraOverlayText)
        cameraFeatureBadge = findViewById(R.id.cameraFeatureBadge)
        cameraQualityText = findViewById(R.id.cameraQualityText)

        micFeatureBadge = findViewById(R.id.micFeatureBadge)
        micQualityText = findViewById(R.id.micQualityText)
        micStatusMessage = findViewById(R.id.micStatusMessage)
        micLevelBar = findViewById(R.id.micLevelBar)

        locFeatureBadge = findViewById(R.id.locFeatureBadge)
        locUpdatedText = findViewById(R.id.locUpdatedText)
        locStatusMessage = findViewById(R.id.locStatusMessage)
        locCoordsText = findViewById(R.id.locCoordsText)

        contextualActionBar = findViewById(R.id.contextualActionBar)
        primaryActionBtn = findViewById(R.id.primaryActionBtn)
        secondaryActionBtn1 = findViewById(R.id.secondaryActionBtn1)
        secondaryActionBtn2 = findViewById(R.id.secondaryActionBtn2)
    }

    private fun applyInsets() {
        val bar = findViewById<View>(R.id.detailAppBar)
        ViewCompat.setOnApplyWindowInsetsListener(bar) { v, insets ->
            val top = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            v.setPadding(v.paddingLeft, top + 8, v.paddingRight, v.paddingBottom)
            insets
        }
        ViewCompat.setOnApplyWindowInsetsListener(contextualActionBar) { v, insets ->
            val bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, bottom + 12)
            insets
        }
    }

    private fun initRenderer() {
        try {
            remoteVideoRenderer.init(app.webRtcReceiver.getEglContext(), null)
            remoteVideoRenderer.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
            remoteVideoRenderer.setEnableHardwareScaler(true)
            rendererInitialized = true
            app.webRtcReceiver.attachVideoSink(deviceId, remoteVideoRenderer)
        } catch (_: Exception) {
            cameraOverlayText.text = "Camera preview unavailable."
        }
    }

    private fun setupListeners() {
        findViewById<ImageButton>(R.id.backButton).setOnClickListener { finish() }
        findViewById<ImageButton>(R.id.detailOverflowBtn).setOnClickListener { anchor ->
            val dev = currentDevice ?: return@setOnClickListener
            val menu = PopupMenu(this, anchor)
            if (dev.isAuthorized) {
                menu.menu.add(0, 1, 0, "End Sharing Session")
            } else if (dev.isOnline) {
                menu.menu.add(0, 2, 0, "Request Session Authorization")
            }
            menu.menu.add(0, 3, 1, "Rename Device")
            menu.menu.add(0, 4, 2, "Remove / Unpair")
            menu.setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> {
                        app.localServer.revokeSession(deviceId, "stopped_by_admin")
                        showToast("Sharing session ended.")
                    }
                    2 -> requestAuthorization()
                    3 -> showRenameDialog(dev)
                    4 -> confirmUnpair(dev)
                }
                true
            }
            menu.show()
        }

        requestAuthButton.setOnClickListener { requestAuthorization() }
        revokeSessionButton.setOnClickListener {
            app.localServer.revokeSession(deviceId, "stopped_by_admin")
            if (rendererInitialized) runCatching { remoteVideoRenderer.clearImage() }
            showToast("Sharing session ended.")
        }

        tabCameraBtn.setOnClickListener { switchTab(FeatureType.CAMERA) }
        tabMicBtn.setOnClickListener { switchTab(FeatureType.MICROPHONE) }
        tabLocationBtn.setOnClickListener { switchTab(FeatureType.LOCATION) }

        primaryActionBtn.setOnClickListener {
            if (isDebounced()) return@setOnClickListener
            val dev = currentDevice ?: return@setOnClickListener
            when (activeTab) {
                FeatureType.CAMERA -> {
                    val running = dev.cameraState == FeatureState.ACTIVE || dev.cameraState == FeatureState.CONNECTING
                    if (running) {
                        app.webRtcReceiver.closePeer(deviceId, FeatureType.CAMERA)
                        if (rendererInitialized) runCatching { remoteVideoRenderer.clearImage() }
                        control(FeatureType.CAMERA, "stop")
                    } else {
                        control(FeatureType.CAMERA, "start", dev.cameraFacing)
                    }
                }
                FeatureType.MICROPHONE -> {
                    val running = dev.microphoneState == FeatureState.ACTIVE || dev.microphoneState == FeatureState.CONNECTING
                    if (running) {
                        app.webRtcReceiver.closePeer(deviceId, FeatureType.MICROPHONE)
                        control(FeatureType.MICROPHONE, "stop")
                    } else {
                        control(FeatureType.MICROPHONE, "start")
                    }
                }
                FeatureType.LOCATION -> {
                    val running = dev.locationState == FeatureState.ACTIVE || dev.locationState == FeatureState.CONNECTING
                    if (running) {
                        control(FeatureType.LOCATION, "stop")
                    } else {
                        control(FeatureType.LOCATION, "start")
                    }
                }
            }
        }

        secondaryActionBtn1.setOnClickListener {
            if (isDebounced()) return@setOnClickListener
            when (activeTab) {
                FeatureType.CAMERA -> control(FeatureType.CAMERA, "switch_camera")
                FeatureType.MICROPHONE -> {
                    val nextMute = !app.webRtcReceiver.mediaStats.value.isMicMuted
                    app.webRtcReceiver.setMicMuted(deviceId, nextMute)
                    currentDevice?.let { renderActionBar(it) }
                }
                FeatureType.LOCATION -> {
                    val loc = currentDevice?.liveLocation
                    if (loc != null) {
                        showToast("Centered on ${String.format(Locale.US, "%.5f, %.5f", loc.latitude, loc.longitude)}")
                    }
                }
            }
        }

        secondaryActionBtn2.setOnClickListener {
            when (activeTab) {
                FeatureType.CAMERA -> toggleFullscreen()
                FeatureType.LOCATION -> openExternalMap()
                else -> {}
            }
        }
    }

    private fun requestAuthorization() {
        val res = app.localServer.requestSessionAuthorization(deviceId, FeatureType.ALL)
        if (res.isSuccess) {
            showToast("Authorization request sent.")
        } else {
            showToast(res.exceptionOrNull()?.message ?: "Device is offline.", isError = true)
        }
    }

    private fun toggleFullscreen() {
        isFullscreen = !isFullscreen
        updateVideoContainerHeight(currentDevice?.cameraState == FeatureState.ACTIVE)
    }

    private fun updateVideoContainerHeight(isLiveVideo: Boolean) {
        val density = resources.displayMetrics.density
        val targetHeight = when {
            isFullscreen -> (resources.displayMetrics.heightPixels * 0.60).toInt()
            isLiveVideo -> (300 * density).toInt()
            else -> (176 * density).toInt()
        }
        val lp = videoContainer.layoutParams
        if (lp.height != targetHeight) {
            lp.height = targetHeight
            videoContainer.layoutParams = lp
        }
    }

    private fun openExternalMap() {
        val loc = currentDevice?.liveLocation
        if (loc == null) {
            showToast("No live location available yet.", isError = true)
            return
        }
        val uri = Uri.parse("geo:${loc.latitude},${loc.longitude}?q=${loc.latitude},${loc.longitude}(${Uri.encode(currentDevice?.name ?: "Device")})")
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            .onFailure { showToast("No map application available on this device.", isError = true) }
    }

    private fun control(feature: String, action: String, facing: String? = null) {
        val res = app.localServer.controlFeature(deviceId, feature, action, facing)
        if (res.isFailure) {
            showToast(res.exceptionOrNull()?.message ?: "Unable to control $feature.", isError = true)
        }
    }

    private fun switchTab(tab: String) {
        activeTab = tab
        cameraSection.visibility = if (tab == FeatureType.CAMERA) View.VISIBLE else View.GONE
        micSection.visibility = if (tab == FeatureType.MICROPHONE) View.VISIBLE else View.GONE
        locationSection.visibility = if (tab == FeatureType.LOCATION) View.VISIBLE else View.GONE

        fun styleTab(btn: MaterialButton, selected: Boolean) {
            btn.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, if (selected) SharedR.color.dc_primary else android.R.color.transparent)
            )
            val fg = ContextCompat.getColor(this, if (selected) SharedR.color.dc_on_primary else SharedR.color.dc_text_secondary)
            btn.setTextColor(fg)
            btn.iconTint = ColorStateList.valueOf(fg)
        }
        styleTab(tabCameraBtn, tab == FeatureType.CAMERA)
        styleTab(tabMicBtn, tab == FeatureType.MICROPHONE)
        styleTab(tabLocationBtn, tab == FeatureType.LOCATION)

        currentDevice?.let { renderActionBar(it) }
    }

    private fun observeState() {
        lifecycleScope.launch {
            app.localServer.devicesState.collect { list ->
                val dev = list.firstOrNull { it.id == deviceId }
                if (dev == null) {
                    finish()
                    return@collect
                }
                currentDevice = dev
                renderDevice(dev)
            }
        }
        lifecycleScope.launch {
            app.webRtcReceiver.mediaStats.collect { stats ->
                cameraQualityText.text = stats.cameraStatsText
                micQualityText.text = stats.micStatsText
                micLevelBar.progress = stats.micAudioLevel
                if (stats.hasActiveVideo && currentDevice?.cameraState == FeatureState.ACTIVE) {
                    cameraPlaceholder.visibility = View.GONE
                    updateVideoContainerHeight(isLiveVideo = true)
                }
                currentDevice?.let { renderActionBar(it) }
            }
        }
    }

    private fun renderDevice(dev: RegisteredDevice) {
        detailDeviceName.text = dev.name
        val bat = if (dev.batteryLevel >= 0) "${dev.batteryLevel}%" else "--"
        detailDeviceMeta.text = "${dev.networkType.ifBlank { "Wi-Fi" }} · Battery $bat"

        detailOnlineBadge.text = if (dev.isOnline) "Online" else "Offline"
        detailOnlineBadge.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, if (dev.isOnline) SharedR.color.dc_success_bg else SharedR.color.dc_bg_elevated)
        )
        detailOnlineBadge.setTextColor(
            ContextCompat.getColor(this, if (dev.isOnline) SharedR.color.dc_success else SharedR.color.dc_text_muted)
        )

        // Session Strip
        when {
            dev.isAuthorized -> {
                authStatusTitle.text = "Session Authorized"
                authStatusSubtitle.text = "Approved: ${dev.approvedResources.joinToString(", ") { it.replaceFirstChar { c -> c.uppercase() } }}"
                requestAuthButton.visibility = View.GONE
                revokeSessionButton.visibility = View.VISIBLE
                revokeSessionButton.text = "End"
            }
            !dev.pendingAuthSessionId.isNullOrBlank() -> {
                authStatusTitle.text = "Waiting for Approval"
                authStatusSubtitle.text = "Approve the prompt on ${dev.name}."
                requestAuthButton.visibility = View.GONE
                revokeSessionButton.visibility = View.VISIBLE
                revokeSessionButton.text = "Cancel"
            }
            else -> {
                authStatusTitle.text = "Session Not Authorized"
                authStatusSubtitle.text = if (dev.isOnline) "Authorize once to control approved resources." else "Device is offline."
                requestAuthButton.visibility = View.VISIBLE
                requestAuthButton.isEnabled = dev.isOnline
                revokeSessionButton.visibility = View.GONE
            }
        }

        // Camera Section
        applyFeatureBadge(cameraFeatureBadge, dev.cameraState)
        val hasVideo = app.webRtcReceiver.mediaStats.value.hasActiveVideo && dev.cameraState == FeatureState.ACTIVE
        if (hasVideo) {
            cameraPlaceholder.visibility = View.GONE
            updateVideoContainerHeight(isLiveVideo = true)
        } else {
            cameraPlaceholder.visibility = View.VISIBLE
            if (dev.cameraState != FeatureState.ACTIVE && rendererInitialized) {
                runCatching { remoteVideoRenderer.clearImage() }
            }
            updateVideoContainerHeight(isLiveVideo = false)
            cameraOverlayText.text = when (dev.cameraState) {
                FeatureState.CONNECTING -> "Connecting camera stream..."
                FeatureState.STOPPING -> "Stopping camera..."
                FeatureState.UNAVAILABLE, FeatureState.ERROR -> dev.cameraStatusMessage ?: "Camera is unavailable."
                else -> if (!dev.isOnline) "Device is offline."
                else if (dev.isAuthorized && dev.approvedResources.contains(FeatureType.CAMERA)) "Camera ready · Tap Start Camera"
                else "Authorize session to stream camera."
            }
        }

        // Audio Section
        applyFeatureBadge(micFeatureBadge, dev.microphoneState)
        micStatusMessage.text = when (dev.microphoneState) {
            FeatureState.ACTIVE -> if (app.webRtcReceiver.mediaStats.value.isMicMuted) "Audio active (Muted)" else "Receiving live audio"
            FeatureState.CONNECTING -> "Connecting audio stream..."
            FeatureState.STOPPING -> "Stopping audio..."
            FeatureState.UNAVAILABLE, FeatureState.ERROR -> dev.microphoneStatusMessage ?: "Microphone permission is unavailable."
            else -> if (!dev.isOnline) "Device is offline." else "Audio stream idle"
        }
        if (dev.microphoneState != FeatureState.ACTIVE) {
            micLevelBar.progress = 0
        }

        // Location Section
        applyFeatureBadge(locFeatureBadge, dev.locationState)
        if (!dev.locationServiceEnabled && dev.isOnline) {
            locStatusMessage.text = "Location services are disabled on ${dev.name}."
            locStatusMessage.visibility = View.VISIBLE
        } else if (!dev.locationStatusMessage.isNullOrBlank() &&
            (dev.locationState == FeatureState.UNAVAILABLE || dev.locationState == FeatureState.ERROR)
        ) {
            locStatusMessage.text = dev.locationStatusMessage
            locStatusMessage.visibility = View.VISIBLE
        } else {
            locStatusMessage.visibility = View.GONE
        }

        val loc = dev.liveLocation
        if (loc != null && dev.locationState == FeatureState.ACTIVE) {
            val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
            locUpdatedText.text = "Live · ${fmt.format(Date(loc.receivedAt))}"
            val spd = loc.speedMps?.let { String.format(Locale.US, "%.1f m/s", it) } ?: "--"
            locCoordsText.text = String.format(
                Locale.US,
                "Latitude:  %.6f\nLongitude: %.6f\nAccuracy:  ±%.1f m\nSpeed:     %s (%s)",
                loc.latitude, loc.longitude, loc.accuracyMeters, spd, loc.provider
            )
        } else {
            locUpdatedText.text = when (dev.locationState) {
                FeatureState.CONNECTING -> "Waiting for GPS fix..."
                FeatureState.STOPPING -> "Stopping location..."
                else -> "No live location"
            }
            locCoordsText.text = "Latitude:  --\nLongitude: --\nAccuracy:  --"
        }

        renderActionBar(dev)
    }

    private fun renderActionBar(dev: RegisteredDevice) {
        when (activeTab) {
            FeatureType.CAMERA -> {
                val allowed = dev.isOnline && dev.isAuthorized && dev.approvedResources.contains(FeatureType.CAMERA)
                val active = dev.cameraState == FeatureState.ACTIVE || dev.cameraState == FeatureState.CONNECTING
                val transitioning = dev.cameraState == FeatureState.STOPPING

                stylePrimaryToggle(
                    isActive = active,
                    startLabel = "Start Camera",
                    stopLabel = if (dev.cameraState == FeatureState.CONNECTING) "Cancel Camera" else "Stop Camera",
                    enabled = allowed && !transitioning
                )
                secondaryActionBtn1.visibility = View.VISIBLE
                secondaryActionBtn1.setIconResource(SharedR.drawable.dc_ic_switch_camera)
                secondaryActionBtn1.contentDescription = "Switch camera"
                secondaryActionBtn1.isEnabled = allowed && dev.cameraState == FeatureState.ACTIVE

                secondaryActionBtn2.visibility = View.VISIBLE
                secondaryActionBtn2.setIconResource(SharedR.drawable.dc_ic_fullscreen)
                secondaryActionBtn2.contentDescription = "Toggle fullscreen"
                secondaryActionBtn2.isEnabled = dev.cameraState == FeatureState.ACTIVE
            }

            FeatureType.MICROPHONE -> {
                val allowed = dev.isOnline && dev.isAuthorized && dev.approvedResources.contains(FeatureType.MICROPHONE)
                val active = dev.microphoneState == FeatureState.ACTIVE || dev.microphoneState == FeatureState.CONNECTING
                val transitioning = dev.microphoneState == FeatureState.STOPPING
                val muted = app.webRtcReceiver.mediaStats.value.isMicMuted

                stylePrimaryToggle(
                    isActive = active,
                    startLabel = "Start Audio",
                    stopLabel = if (dev.microphoneState == FeatureState.CONNECTING) "Cancel Audio" else "Stop Audio",
                    enabled = allowed && !transitioning
                )
                secondaryActionBtn1.visibility = View.VISIBLE
                secondaryActionBtn1.setIconResource(if (muted) SharedR.drawable.dc_ic_volume_off else SharedR.drawable.dc_ic_volume_on)
                secondaryActionBtn1.contentDescription = if (muted) "Unmute audio" else "Mute audio"
                secondaryActionBtn1.isEnabled = dev.microphoneState == FeatureState.ACTIVE

                secondaryActionBtn2.visibility = View.GONE
            }

            FeatureType.LOCATION -> {
                val allowed = dev.isOnline && dev.isAuthorized && dev.approvedResources.contains(FeatureType.LOCATION)
                val active = dev.locationState == FeatureState.ACTIVE || dev.locationState == FeatureState.CONNECTING
                val transitioning = dev.locationState == FeatureState.STOPPING
                val hasFix = dev.liveLocation != null && dev.locationState == FeatureState.ACTIVE

                stylePrimaryToggle(
                    isActive = active,
                    startLabel = "Start Location",
                    stopLabel = if (dev.locationState == FeatureState.CONNECTING) "Cancel Location" else "Stop Location",
                    enabled = allowed && !transitioning
                )
                secondaryActionBtn1.visibility = View.VISIBLE
                secondaryActionBtn1.setIconResource(SharedR.drawable.dc_ic_my_location)
                secondaryActionBtn1.contentDescription = "Center location"
                secondaryActionBtn1.isEnabled = hasFix

                secondaryActionBtn2.visibility = View.VISIBLE
                secondaryActionBtn2.setIconResource(SharedR.drawable.dc_ic_map)
                secondaryActionBtn2.contentDescription = "Open map"
                secondaryActionBtn2.isEnabled = hasFix
            }
        }
    }

    private fun stylePrimaryToggle(isActive: Boolean, startLabel: String, stopLabel: String, enabled: Boolean) {
        primaryActionBtn.isEnabled = enabled
        primaryActionBtn.text = if (isActive) stopLabel else startLabel
        val bgRes = when {
            !enabled -> SharedR.color.dc_bg_disabled
            isActive -> SharedR.color.dc_error
            else -> SharedR.color.dc_primary
        }
        val fgRes = if (!enabled) SharedR.color.dc_text_disabled else SharedR.color.dc_on_primary
        primaryActionBtn.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, bgRes))
        primaryActionBtn.setTextColor(ContextCompat.getColor(this, fgRes))
    }

    private fun applyFeatureBadge(view: TextView, state: String) {
        val (label, bg, fg) = when (state) {
            FeatureState.ACTIVE -> Triple("Active", SharedR.color.dc_error_bg, SharedR.color.dc_error_text)
            FeatureState.CONNECTING -> Triple("Connecting", SharedR.color.dc_warning_bg, SharedR.color.dc_warning)
            FeatureState.STOPPING -> Triple("Stopping", SharedR.color.dc_bg_elevated, SharedR.color.dc_text_secondary)
            FeatureState.UNAVAILABLE -> Triple("Unavailable", SharedR.color.dc_warning_bg, SharedR.color.dc_warning)
            FeatureState.ERROR -> Triple("Error", SharedR.color.dc_error_bg, SharedR.color.dc_error_text)
            else -> Triple("Idle", SharedR.color.dc_bg_elevated, SharedR.color.dc_text_secondary)
        }
        view.text = label
        view.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, bg))
        view.setTextColor(ContextCompat.getColor(this, fg))
    }

    private fun showRenameDialog(dev: RegisteredDevice) {
        val input = EditText(this).apply {
            setText(dev.name)
            setTextColor(ContextCompat.getColor(this@DeviceDetailActivity, SharedR.color.dc_text_primary))
            setPadding(40, 28, 40, 28)
        }
        MaterialAlertDialogBuilder(this)
            .setBackground(ContextCompat.getDrawable(this, SharedR.drawable.dc_bg_dialog))
            .setTitle("Rename Device")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val next = input.text.toString().trim()
                if (next.isNotBlank() && app.localServer.renameDevice(dev.id, next)) {
                    showToast("Device renamed.")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun confirmUnpair(dev: RegisteredDevice) {
        MaterialAlertDialogBuilder(this)
            .setBackground(ContextCompat.getDrawable(this, SharedR.drawable.dc_bg_dialog))
            .setTitle("Remove / Unpair Device?")
            .setMessage("Revokes credentials for \"${dev.name}\" and stops any active sharing.")
            .setPositiveButton("Unpair") { _, _ ->
                app.localServer.unpairDevice(dev.id)
                finish()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun isDebounced(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastActionAt < 450L) return true
        lastActionAt = now
        return false
    }

    private fun showToast(msg: String, isError: Boolean = false) {
        Snackbar.make(detailRoot, msg, Snackbar.LENGTH_SHORT)
            .setBackgroundTint(ContextCompat.getColor(this, if (isError) SharedR.color.dc_error_bg else SharedR.color.dc_bg_elevated))
            .setTextColor(ContextCompat.getColor(this, if (isError) SharedR.color.dc_error_text else SharedR.color.dc_text_primary))
            .show()
    }

    companion object {
        const val EXTRA_DEVICE_ID = "extra_device_id"
    }
}
