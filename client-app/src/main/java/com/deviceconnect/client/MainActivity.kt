package com.deviceconnect.client

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.ImageButton
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.deviceconnect.client.data.ClientConfig
import com.deviceconnect.client.data.ClientConnStatus
import com.deviceconnect.client.data.ClientState
import com.deviceconnect.client.data.ClientUiState
import com.deviceconnect.client.nsd.LocalServerDiscoverer
import com.deviceconnect.client.service.ClientConnectionService
import com.deviceconnect.client.utils.ClientPermissions
import com.deviceconnect.client.utils.PermissionState
import com.deviceconnect.shared.protocol.FeatureState
import com.deviceconnect.shared.protocol.QrPairingPayload
import com.deviceconnect.shared.R as SharedR
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.android.material.textfield.TextInputEditText
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var config: ClientConfig
    private lateinit var discoverer: LocalServerDiscoverer
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    // Header & Root
    private lateinit var rootCoordinator: CoordinatorLayout
    private lateinit var headerStatusDot: View
    private lateinit var headerSubtitleText: TextView

    // Setup Card
    private lateinit var setupCard: MaterialCardView
    private lateinit var scanQrButton: MaterialButton
    private lateinit var discoveredServerBox: View
    private lateinit var discoveredServerUrlText: TextView
    private lateinit var useDiscoveredButton: MaterialButton
    private lateinit var serverUrlInput: TextInputEditText
    private lateinit var deviceNameInput: TextInputEditText
    private lateinit var pairingCodeInput: TextInputEditText
    private lateinit var setupErrorText: TextView
    private lateinit var pairConnectButton: MaterialButton

    // Paired Minimalist Dashboard
    private lateinit var pairedContainer: View
    private lateinit var activeSessionCard: MaterialCardView
    private lateinit var activeSessionTitle: TextView
    private lateinit var activeSessionDetails: TextView
    private lateinit var stopAllSharingButton: MaterialButton

    private lateinit var deviceNameText: TextView
    private lateinit var connectionStatusDot: View
    private lateinit var connectionStatusText: TextView
    private lateinit var connectionSwitch: SwitchMaterial

    private lateinit var permReadyCameraBadge: TextView
    private lateinit var permReadyMicBadge: TextView
    private lateinit var permReadyLocationBadge: TextView
    private lateinit var locationDisabledBannerBtn: MaterialButton

    private lateinit var cameraStatusBadge: TextView
    private lateinit var micStatusBadge: TextView
    private lateinit var locationStatusBadge: TextView

    private var suppressSwitch = false
    private var discoveredUrl: String? = null

    private val qrLauncher = registerForActivityResult(ScanContract()) { result ->
        val raw = result.contents ?: return@registerForActivityResult
        val parsed = QrPairingPayload.fromJsonString(raw)
        if (parsed == null) {
            showSetupError("Invalid QR code. Scan the QR code displayed inside Device Connect Admin.")
            return@registerForActivityResult
        }
        serverUrlInput.setText(parsed.serverUrl)
        pairingCodeInput.setText(parsed.pairingCode)
        clearSetupError()
        performPairing(parsed.serverUrl, deviceNameInput.text?.toString().orEmpty(), parsed.pairingCode)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        config = ClientConfig(this)
        discoverer = LocalServerDiscoverer(this)
        bindViews()
        applyWindowInsets()
        setupListeners()
        observeState()

        // Launch dedicated permission onboarding once on first run (never repeat once completed)
        if (!config.hasCompletedOnboarding) {
            startActivity(Intent(this, OnboardingActivity::class.java))
        }

        if (config.isPaired && config.isConnectionEnabled) {
            ClientConnectionService.start(this)
        }
    }

    override fun onResume() {
        super.onResume()
        renderUi(ClientState.state.value)
        if (!config.isPaired) {
            discoverer.startDiscovery { found ->
                runOnUiThread {
                    discoveredUrl = found.url
                    discoveredServerUrlText.text = found.url
                    discoveredServerBox.visibility = View.VISIBLE
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        discoverer.stopDiscovery()
    }

    private fun bindViews() {
        rootCoordinator = findViewById(R.id.rootCoordinator)
        headerStatusDot = findViewById(R.id.headerStatusDot)
        headerSubtitleText = findViewById(R.id.headerSubtitleText)

        setupCard = findViewById(R.id.setupCard)
        scanQrButton = findViewById(R.id.scanQrButton)
        discoveredServerBox = findViewById(R.id.discoveredServerBox)
        discoveredServerUrlText = findViewById(R.id.discoveredServerUrlText)
        useDiscoveredButton = findViewById(R.id.useDiscoveredButton)
        serverUrlInput = findViewById(R.id.serverUrlInput)
        deviceNameInput = findViewById(R.id.deviceNameInput)
        pairingCodeInput = findViewById(R.id.pairingCodeInput)
        setupErrorText = findViewById(R.id.setupErrorText)
        pairConnectButton = findViewById(R.id.pairConnectButton)

        pairedContainer = findViewById(R.id.pairedContainer)
        activeSessionCard = findViewById(R.id.activeSessionCard)
        activeSessionTitle = findViewById(R.id.activeSessionTitle)
        activeSessionDetails = findViewById(R.id.activeSessionDetails)
        stopAllSharingButton = findViewById(R.id.stopAllSharingButton)

        deviceNameText = findViewById(R.id.deviceNameText)
        connectionStatusDot = findViewById(R.id.connectionStatusDot)
        connectionStatusText = findViewById(R.id.connectionStatusText)
        connectionSwitch = findViewById(R.id.connectionSwitch)

        permReadyCameraBadge = findViewById(R.id.permReadyCameraBadge)
        permReadyMicBadge = findViewById(R.id.permReadyMicBadge)
        permReadyLocationBadge = findViewById(R.id.permReadyLocationBadge)
        locationDisabledBannerBtn = findViewById(R.id.locationDisabledBannerBtn)

        cameraStatusBadge = findViewById(R.id.cameraStatusBadge)
        micStatusBadge = findViewById(R.id.micStatusBadge)
        locationStatusBadge = findViewById(R.id.locationStatusBadge)

        deviceNameInput.setText(config.deviceName)
        if (config.serverUrl.isNotBlank()) serverUrlInput.setText(config.serverUrl)
    }

    private fun applyWindowInsets() {
        val appBar = findViewById<View>(R.id.appBarLayout)
        val scroll = findViewById<View>(R.id.nestedScrollView)
        ViewCompat.setOnApplyWindowInsetsListener(appBar) { v, insets ->
            v.setPadding(0, insets.getInsets(WindowInsetsCompat.Type.statusBars()).top, 0, 0)
            insets
        }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            v.setPadding(0, 0, 0, insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom)
            insets
        }
    }

    private fun setupListeners() {
        findViewById<ImageButton>(R.id.clientSettingsBtn).setOnClickListener { showClientSettingsMenu() }

        scanQrButton.setOnClickListener {
            if (!ClientPermissions.hasCamera(this)) {
                startActivity(Intent(this, OnboardingActivity::class.java))
                return@setOnClickListener
            }
            val opts = ScanOptions().apply {
                setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                setPrompt("Scan pairing QR from Device Connect Admin")
                setBeepEnabled(false)
                setOrientationLocked(false)
            }
            qrLauncher.launch(opts)
        }

        useDiscoveredButton.setOnClickListener {
            discoveredUrl?.let { serverUrlInput.setText(it) }
            pairingCodeInput.requestFocus()
        }

        pairConnectButton.setOnClickListener {
            performPairing(
                serverUrlInput.text?.toString().orEmpty(),
                deviceNameInput.text?.toString().orEmpty(),
                pairingCodeInput.text?.toString().orEmpty()
            )
        }

        connectionSwitch.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSwitch) return@setOnCheckedChangeListener
            config.isConnectionEnabled = isChecked
            if (isChecked) ClientConnectionService.start(this) else ClientConnectionService.stop(this)
        }

        stopAllSharingButton.setOnClickListener {
            ClientConnectionService.stopSharing(this)
            showToast("Sharing session ended.")
        }

        findViewById<MaterialButton>(R.id.managePermissionsBtn).setOnClickListener {
            startActivity(Intent(this, OnboardingActivity::class.java))
        }

        locationDisabledBannerBtn.setOnClickListener {
            ClientPermissions.openLocationSettings(this)
        }
    }

    private fun showClientSettingsMenu() {
        val items = if (config.isPaired) {
            arrayOf("Device Details & Diagnostics", "Permissions Setup", "Location Settings", "Unpair Device")
        } else {
            arrayOf("Permissions Setup", "Location Settings")
        }
        MaterialAlertDialogBuilder(this)
            .setBackground(ContextCompat.getDrawable(this, SharedR.drawable.dc_bg_dialog))
            .setTitle("Settings")
            .setItems(items) { _, which ->
                if (config.isPaired) {
                    when (which) {
                        0 -> showDeviceDetailsDialog()
                        1 -> startActivity(Intent(this, OnboardingActivity::class.java))
                        2 -> ClientPermissions.openLocationSettings(this)
                        3 -> confirmUnpair()
                    }
                } else {
                    when (which) {
                        0 -> startActivity(Intent(this, OnboardingActivity::class.java))
                        1 -> ClientPermissions.openLocationSettings(this)
                    }
                }
            }
            .show()
    }

    private fun showDeviceDetailsDialog() {
        val snap = ClientPermissions.getSnapshot(this, this)
        val ui = ClientState.state.value
        val details = buildString {
            appendLine("Device Name: ${config.deviceName}")
            appendLine("Device ID: ${config.deviceId}")
            appendLine("Admin Server: ${config.serverUrl}")
            appendLine("Connection: ${ui.statusDetail}")
            appendLine("Location Service: ${if (snap.locationServicesEnabled) "Enabled" else "Disabled"}")
            appendLine("App Version: 2.1.0")
        }.trim()

        MaterialAlertDialogBuilder(this)
            .setBackground(ContextCompat.getDrawable(this, SharedR.drawable.dc_bg_dialog))
            .setTitle("Device Details")
            .setMessage(details)
            .setPositiveButton("Close", null)
            .show()
    }

    private fun confirmUnpair() {
        MaterialAlertDialogBuilder(this)
            .setBackground(ContextCompat.getDrawable(this, SharedR.drawable.dc_bg_dialog))
            .setTitle("Unpair Device?")
            .setMessage("Removes stored credentials and immediately stops any active sharing.")
            .setPositiveButton("Unpair") { _, _ ->
                ClientConnectionService.stop(this)
                config.clearPairing()
                renderUi(ClientState.state.value)
                showToast("Device unpaired.")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun performPairing(rawUrlInput: String, rawNameInput: String, rawCodeInput: String) {
        clearSetupError()
        val url = rawUrlInput.trim().trimEnd('/')
        val name = rawNameInput.trim().ifBlank { config.deviceName }
        val code = rawCodeInput.trim()

        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            showSetupError("Enter a valid Admin server address.")
            return
        }
        if (code.replace("-", "").length != 8) {
            showSetupError("Enter the 8-character pairing code.")
            return
        }

        hideKeyboard()
        pairConnectButton.isEnabled = false
        scanQrButton.isEnabled = false
        pairConnectButton.text = "Pairing..."

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    val body = JSONObject().apply {
                        put("pairingCode", code)
                        put("deviceName", name)
                        put("model", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
                        put("androidVersion", Build.VERSION.RELEASE)
                        put("appVersion", "2.1.0")
                    }
                    val req = Request.Builder()
                        .url("$url/api/pair")
                        .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                        .build()

                    httpClient.newCall(req).execute().use { resp ->
                        val text = resp.body?.string().orEmpty()
                        val json = runCatching { JSONObject(text) }.getOrNull()
                        if (resp.isSuccessful && json?.optBoolean("ok") == true) {
                            Triple(true, json, null)
                        } else {
                            Triple(false, null, json?.optString("error") ?: "Invalid or expired pairing code.")
                        }
                    }
                } catch (_: Exception) {
                    Triple(false, null, "Unable to reach Admin server. Verify both devices are on the same Wi-Fi.")
                }
            }

            pairConnectButton.isEnabled = true
            scanQrButton.isEnabled = true
            pairConnectButton.text = "Pair Manually"

            val (ok, json, err) = result
            if (ok && json != null) {
                config.savePairing(
                    url = url,
                    id = json.optString("deviceId"),
                    token = json.optString("deviceToken"),
                    name = json.optString("deviceName", name)
                )
                pairingCodeInput.setText("")
                discoverer.stopDiscovery()
                hideKeyboard()
                ClientConnectionService.start(this@MainActivity)
                renderUi(ClientState.state.value)
                showToast("Device paired.")
            } else {
                showSetupError(err ?: "Pairing failed.")
            }
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            ClientState.state.collect { renderUi(it) }
        }
    }

    private fun renderUi(ui: ClientUiState) {
        val paired = config.isPaired
        setupCard.visibility = if (paired) View.GONE else View.VISIBLE
        pairedContainer.visibility = if (paired) View.VISIBLE else View.GONE

        if (!paired) {
            headerStatusDot.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, SharedR.color.dc_text_muted))
            headerSubtitleText.text = "Not paired"
            return
        }

        deviceNameText.text = config.deviceName

        suppressSwitch = true
        connectionSwitch.isChecked = config.isConnectionEnabled
        suppressSwitch = false

        val dotColorRes = when (ui.connectionStatus) {
            ClientConnStatus.CONNECTED -> SharedR.color.dc_success
            ClientConnStatus.CONNECTING -> SharedR.color.dc_warning
            ClientConnStatus.DISCONNECTED -> SharedR.color.dc_error
        }
        val colorInt = ContextCompat.getColor(this, dotColorRes)
        headerStatusDot.backgroundTintList = ColorStateList.valueOf(colorInt)
        headerSubtitleText.text = ui.statusDetail
        connectionStatusDot.backgroundTintList = ColorStateList.valueOf(colorInt)
        connectionStatusText.text = ui.statusDetail
        connectionStatusText.setTextColor(colorInt)

        // 1. Active Sharing / Authorized Banner (ONLY visible when session is authorized or active)
        if (ui.isSessionAuthorized || ui.hasActiveFeature) {
            activeSessionCard.visibility = View.VISIBLE
            activeSessionTitle.text = if (ui.hasActiveFeature) "Sharing Active" else "Session Authorized"
            val approvedText = ui.approvedResources.joinToString(", ") { it.replaceFirstChar { c -> c.uppercase() } }
            activeSessionDetails.text = if (ui.hasActiveFeature) "Active now · Approved: $approvedText" else "Ready · Approved: $approvedText"
        } else {
            activeSessionCard.visibility = View.GONE
        }

        // 2. Permission Readiness Badges (Strictly separate from active sharing!)
        val permSnap = ClientPermissions.getSnapshot(this, this)
        applyPermissionBadge(permReadyCameraBadge, permSnap.camera)
        applyPermissionBadge(permReadyMicBadge, permSnap.microphone)
        applyPermissionBadge(permReadyLocationBadge, permSnap.location)
        locationDisabledBannerBtn.visibility =
            if (permSnap.location == PermissionState.GRANTED && !permSnap.locationServicesEnabled) View.VISIBLE else View.GONE

        // 3. Live Sharing Status Badges (Actual hardware state only!)
        applySharingBadge(cameraStatusBadge, ui.cameraState)
        applySharingBadge(micStatusBadge, ui.microphoneState)
        applySharingBadge(locationStatusBadge, ui.locationState)
    }

    private fun applyPermissionBadge(view: TextView, state: PermissionState) {
        val (label, bg, fg) = when (state) {
            PermissionState.GRANTED -> Triple("Granted", SharedR.color.dc_success_bg, SharedR.color.dc_success)
            PermissionState.UNAVAILABLE -> Triple("Unavailable", SharedR.color.dc_warning_bg, SharedR.color.dc_warning)
            PermissionState.NOT_GRANTED -> Triple("Not Granted", SharedR.color.dc_bg_elevated, SharedR.color.dc_text_secondary)
        }
        view.text = label
        view.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, bg))
        view.setTextColor(ContextCompat.getColor(this, fg))
    }

    private fun applySharingBadge(view: TextView, state: String) {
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

    private fun showSetupError(msg: String) {
        setupErrorText.text = msg
        setupErrorText.visibility = View.VISIBLE
    }

    private fun clearSetupError() {
        setupErrorText.visibility = View.GONE
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        currentFocus?.let { imm?.hideSoftInputFromWindow(it.windowToken, 0) }
    }

    private fun showToast(msg: String) {
        Snackbar.make(rootCoordinator, msg, Snackbar.LENGTH_SHORT)
            .setBackgroundTint(ContextCompat.getColor(this, SharedR.color.dc_bg_elevated))
            .setTextColor(ContextCompat.getColor(this, SharedR.color.dc_text_primary))
            .show()
    }
}
