package com.deviceconnect.admin

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.deviceconnect.admin.service.AdminServerService
import com.deviceconnect.admin.ui.DeviceListAdapter
import com.deviceconnect.localserver.model.RegisteredDevice
import com.deviceconnect.localserver.model.ServerSnapshot
import com.deviceconnect.shared.qr.QrCodeGenerator
import com.deviceconnect.shared.R as SharedR
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AdminDashboardActivity : AppCompatActivity() {

    private lateinit var app: AdminApp
    private lateinit var adapter: DeviceListAdapter

    private lateinit var rootView: CoordinatorLayout
    private lateinit var headerServerDot: View
    private lateinit var headerServerStatus: TextView
    private lateinit var serverIcon: ImageView
    private lateinit var serverBadge: TextView
    private lateinit var networkInfoText: TextView
    private lateinit var connectedCountText: TextView
    private lateinit var serverAddressText: TextView
    private lateinit var serverErrorText: TextView
    private lateinit var startStopServerButton: MaterialButton
    private lateinit var pairDeviceTopButton: MaterialButton
    private lateinit var toggleServerDetailsBtn: MaterialButton
    private lateinit var serverDetailsBody: TextView

    private lateinit var statTotalDevices: TextView
    private lateinit var statOnlineDevices: TextView
    private lateinit var statActiveSessions: TextView

    private lateinit var deviceSearchInput: TextInputEditText
    private lateinit var emptyDevicesText: TextView
    private lateinit var devicesRecyclerView: RecyclerView

    private lateinit var apkVersionBadge: TextView
    private lateinit var apkMetaText: TextView
    private lateinit var downloadApkButton: MaterialButton
    private lateinit var shareApkButton: MaterialButton

    private var searchQuery = ""
    private var detailsVisible = false
    private var allDevices: List<RegisteredDevice> = emptyList()

    private val notifPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as AdminApp
        if (!app.authManager.isSessionAuthenticated) {
            startActivity(Intent(this, AdminLoginActivity::class.java))
            finish()
            return
        }

        enableEdgeToEdge()
        setContentView(R.layout.activity_admin_dashboard)

        bindViews()
        applyInsets()
        setupRecycler()
        setupActions()
        loadApkDistributionInfo()
        observeServerAndDevices()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onResume() {
        super.onResume()
        app.localServer.refreshNetworkInfo()
    }

    private fun bindViews() {
        rootView = findViewById(R.id.adminRoot)
        headerServerDot = findViewById(R.id.headerServerDot)
        headerServerStatus = findViewById(R.id.headerServerStatus)
        serverIcon = findViewById(R.id.serverIcon)
        serverBadge = findViewById(R.id.serverBadge)
        networkInfoText = findViewById(R.id.networkInfoText)
        connectedCountText = findViewById(R.id.connectedCountText)
        serverAddressText = findViewById(R.id.serverAddressText)
        serverErrorText = findViewById(R.id.serverErrorText)
        startStopServerButton = findViewById(R.id.startStopServerButton)
        pairDeviceTopButton = findViewById(R.id.pairDeviceTopButton)
        toggleServerDetailsBtn = findViewById(R.id.toggleServerDetailsBtn)
        serverDetailsBody = findViewById(R.id.serverDetailsBody)

        statTotalDevices = findViewById(R.id.statTotalDevices)
        statOnlineDevices = findViewById(R.id.statOnlineDevices)
        statActiveSessions = findViewById(R.id.statActiveSessions)

        deviceSearchInput = findViewById(R.id.deviceSearchInput)
        emptyDevicesText = findViewById(R.id.emptyDevicesText)
        devicesRecyclerView = findViewById(R.id.devicesRecyclerView)

        apkVersionBadge = findViewById(R.id.apkVersionBadge)
        apkMetaText = findViewById(R.id.apkMetaText)
        downloadApkButton = findViewById(R.id.downloadApkButton)
        shareApkButton = findViewById(R.id.shareApkButton)
    }

    private fun applyInsets() {
        val bar = findViewById<View>(R.id.adminAppBar)
        val scroll = findViewById<View>(R.id.adminScroll)
        ViewCompat.setOnApplyWindowInsetsListener(bar) { v, insets ->
            v.setPadding(0, insets.getInsets(WindowInsetsCompat.Type.statusBars()).top, 0, 0)
            insets
        }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            v.setPadding(0, 0, 0, insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom)
            insets
        }
    }

    private fun setupRecycler() {
        adapter = DeviceListAdapter(
            onOpenDevice = { dev ->
                val i = Intent(this, DeviceDetailActivity::class.java).apply {
                    putExtra(DeviceDetailActivity.EXTRA_DEVICE_ID, dev.id)
                }
                startActivity(i)
            },
            onRenameDevice = { dev -> showRenameDialog(dev) },
            onUnpairDevice = { dev -> showUnpairDialog(dev) }
        )
        devicesRecyclerView.layoutManager = LinearLayoutManager(this)
        devicesRecyclerView.adapter = adapter
    }

    private fun setupActions() {
        findViewById<ImageButton>(R.id.settingsIconButton).setOnClickListener { showSettingsDialog() }

        startStopServerButton.setOnClickListener {
            if (app.localServer.serverState.value.isRunning) {
                AdminServerService.stopServer(this)
                showToast("Local server stopped")
            } else {
                AdminServerService.startServer(this)
            }
        }

        pairDeviceTopButton.setOnClickListener { showPairingQrDialog() }

        toggleServerDetailsBtn.setOnClickListener {
            detailsVisible = !detailsVisible
            serverDetailsBody.visibility = if (detailsVisible) View.VISIBLE else View.GONE
            toggleServerDetailsBtn.text = if (detailsVisible) "Hide Details" else "Server Details"
        }

        deviceSearchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString().orEmpty()
                renderFilteredDevices()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        downloadApkButton.setOnClickListener {
            lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) { app.apkDistributor.exportToDownloads() }
                if (res.isSuccess) {
                    showToast("Saved to ${res.getOrNull()}")
                } else {
                    showToast(res.exceptionOrNull()?.message ?: "Download failed", isError = true)
                }
            }
        }

        shareApkButton.setOnClickListener {
            lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) { app.apkDistributor.createShareIntent() }
                if (res.isSuccess) {
                    startActivity(res.getOrThrow())
                } else {
                    showToast(res.exceptionOrNull()?.message ?: "Share unavailable", isError = true)
                }
            }
        }
    }

    private fun loadApkDistributionInfo() {
        val meta = app.apkDistributor.loadMetadata()
        val available = app.apkDistributor.isBundledApkAvailable()
        if (available && meta != null) {
            apkVersionBadge.text = "v${meta.versionName}"
            apkMetaText.text = "${meta.appName} · ${meta.formattedSize()} · ${meta.buildType.uppercase()}"
            downloadApkButton.isEnabled = true
            shareApkButton.isEnabled = true
        } else {
            apkVersionBadge.text = "Missing"
            apkMetaText.text = "Run packageDistributionApks Gradle task to bundle Device-Connect-Client.apk."
            downloadApkButton.isEnabled = false
            shareApkButton.isEnabled = false
        }
    }

    private fun observeServerAndDevices() {
        lifecycleScope.launch {
            app.localServer.serverState.collect { renderServerState(it) }
        }
        lifecycleScope.launch {
            app.localServer.devicesState.collect { list ->
                allDevices = list
                val online = list.count { it.isOnline }
                val active = list.count { it.hasActiveSharing }
                statTotalDevices.text = list.size.toString()
                statOnlineDevices.text = online.toString()
                statActiveSessions.text = active.toString()
                connectedCountText.text = "$online connected"
                renderFilteredDevices()
            }
        }
    }

    private fun renderServerState(snap: ServerSnapshot) {
        val running = snap.isRunning
        val dotColor = if (running) SharedR.color.dc_success else SharedR.color.dc_text_muted
        val badgeBg = if (running) SharedR.color.dc_success_bg else SharedR.color.dc_bg_elevated
        val badgeFg = if (running) SharedR.color.dc_success else SharedR.color.dc_text_secondary

        headerServerDot.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, dotColor))
        headerServerStatus.text = if (running) "${snap.localIp}:${snap.port}" else "Local Console"
        serverIcon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(this, dotColor))
        serverBadge.text = if (running) "Running" else if (snap.isStarting) "Starting" else "Stopped"
        serverBadge.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, badgeBg))
        serverBadge.setTextColor(ContextCompat.getColor(this, badgeFg))

        networkInfoText.text = "Network: ${snap.networkLabel}" + if (snap.localIp != null) " (${snap.localIp})" else ""
        serverAddressText.text = snap.serverUrl ?: "Server stopped"
        serverAddressText.visibility = if (running) View.VISIBLE else View.GONE

        if (!snap.errorMessage.isNullOrBlank()) {
            serverErrorText.text = snap.errorMessage
            serverErrorText.visibility = View.VISIBLE
        } else {
            serverErrorText.visibility = View.GONE
        }

        startStopServerButton.text = if (running) "Stop Server" else "Start Server"
        startStopServerButton.backgroundTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, if (running) SharedR.color.dc_error else SharedR.color.dc_primary)
        )
        pairDeviceTopButton.isEnabled = running

        val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        val started = if (snap.startedAt > 0 && running) fmt.format(Date(snap.startedAt)) else "--"
        serverDetailsBody.text =
            "Port: ${snap.port}\n" +
            "LAN Discovery (NSD): ${if (running) "Advertising _deviceconnect._tcp." else "Inactive"}\n" +
            "Started: $started\n" +
            "Tip: If Clients fail to connect on the same Wi-Fi, disable AP/Client Isolation on your router."
    }

    private fun renderFilteredDevices() {
        val q = searchQuery.trim().lowercase()
        val filtered = if (q.isBlank()) {
            allDevices
        } else {
            allDevices.filter {
                it.name.lowercase().contains(q) || it.id.lowercase().contains(q) || it.model.lowercase().contains(q)
            }
        }
        adapter.submitList(filtered)
        emptyDevicesText.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        devicesRecyclerView.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun showPairingQrDialog() {
        val payloadRes = app.localServer.createPairingPayload()
        if (payloadRes.isFailure) {
            showToast(payloadRes.exceptionOrNull()?.message ?: "Start server first", isError = true)
            return
        }
        val payload = payloadRes.getOrThrow()
        val view = layoutInflater.inflate(R.layout.dialog_pair_qr, null)
        val qrImg = view.findViewById<ImageView>(R.id.pairQrImage)
        val codeTxt = view.findViewById<TextView>(R.id.pairCodeText)
        val urlTxt = view.findViewById<TextView>(R.id.pairUrlText)
        val expTxt = view.findViewById<TextView>(R.id.pairExpiryText)

        qrImg.setImageBitmap(QrCodeGenerator.generate(payload.toJsonString(), 520))
        codeTxt.text = payload.pairingCode
        urlTxt.text = payload.serverUrl
        val expTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(payload.expiresAt))
        expTxt.text = "Single-use code valid until $expTime"

        MaterialAlertDialogBuilder(this)
            .setBackground(ContextCompat.getDrawable(this, SharedR.drawable.dc_bg_dialog))
            .setTitle("Pair Client Device")
            .setView(view)
            .setPositiveButton("Done", null)
            .show()
    }

    private fun showRenameDialog(dev: RegisteredDevice) {
        val input = EditText(this).apply {
            setText(dev.name)
            setTextColor(ContextCompat.getColor(this@AdminDashboardActivity, SharedR.color.dc_text_primary))
            setPadding(40, 30, 40, 30)
        }
        MaterialAlertDialogBuilder(this)
            .setBackground(ContextCompat.getDrawable(this, SharedR.drawable.dc_bg_dialog))
            .setTitle("Rename Device")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val next = input.text.toString().trim()
                if (next.isNotBlank() && app.localServer.renameDevice(dev.id, next)) {
                    showToast("Renamed to $next")
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showUnpairDialog(dev: RegisteredDevice) {
        MaterialAlertDialogBuilder(this)
            .setBackground(ContextCompat.getDrawable(this, SharedR.drawable.dc_bg_dialog))
            .setTitle("Remove / Unpair Device?")
            .setMessage("Revokes credentials for \"${dev.name}\" and immediately disconnects any active session.")
            .setPositiveButton("Unpair") { _, _ ->
                app.localServer.unpairDevice(dev.id)
                showToast("Device unpaired")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showSettingsDialog() {
        val options = arrayOf(
            if (app.authManager.isDefaultPasswordActive()) "Change Admin Password (Default Active!)" else "Change Admin Password",
            "View Security Audit Logs",
            "Logout"
        )
        MaterialAlertDialogBuilder(this)
            .setBackground(ContextCompat.getDrawable(this, SharedR.drawable.dc_bg_dialog))
            .setTitle("Admin Settings")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showChangePasswordDialog()
                    1 -> showAuditLogsDialog()
                    2 -> {
                        app.authManager.logout()
                        startActivity(Intent(this, AdminLoginActivity::class.java))
                        finish()
                    }
                }
            }
            .show()
    }

    private fun showChangePasswordDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }
        val curInput = EditText(this).apply {
            hint = "Current password"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(ContextCompat.getColor(this@AdminDashboardActivity, SharedR.color.dc_text_primary))
        }
        val newInput = EditText(this).apply {
            hint = "New password (min 10 chars)"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(ContextCompat.getColor(this@AdminDashboardActivity, SharedR.color.dc_text_primary))
        }
        container.addView(curInput)
        container.addView(newInput)

        MaterialAlertDialogBuilder(this)
            .setBackground(ContextCompat.getDrawable(this, SharedR.drawable.dc_bg_dialog))
            .setTitle("Change Admin Password")
            .setView(container)
            .setPositiveButton("Update") { _, _ ->
                val res = app.authManager.changePassword(curInput.text.toString(), newInput.text.toString())
                if (res.isSuccess) {
                    app.database.logAudit("admin_password_changed", "admin", null, null)
                    showToast("Administrator password updated")
                } else {
                    showToast(res.exceptionOrNull()?.message ?: "Update failed", isError = true)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAuditLogsDialog() {
        val logs = app.database.recentAuditLogs(30)
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
        val text = if (logs.isEmpty()) {
            "No security events recorded."
        } else {
            logs.joinToString("\n") { l ->
                "${fmt.format(Date(l.createdAt))} · ${l.eventType} (${l.actor})${if (!l.details.isNullOrBlank()) " — ${l.details}" else ""}"
            }
        }
        MaterialAlertDialogBuilder(this)
            .setBackground(ContextCompat.getDrawable(this, SharedR.drawable.dc_bg_dialog))
            .setTitle("Security Audit Log")
            .setMessage(text)
            .setPositiveButton("Close", null)
            .show()
    }

    private fun showToast(msg: String, isError: Boolean = false) {
        Snackbar.make(rootView, msg, Snackbar.LENGTH_SHORT)
            .setBackgroundTint(ContextCompat.getColor(this, if (isError) SharedR.color.dc_error_bg else SharedR.color.dc_bg_elevated))
            .setTextColor(ContextCompat.getColor(this, if (isError) SharedR.color.dc_error_text else SharedR.color.dc_text_primary))
            .show()
    }
}
