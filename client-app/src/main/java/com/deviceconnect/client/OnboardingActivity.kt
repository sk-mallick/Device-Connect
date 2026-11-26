package com.deviceconnect.client

import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.deviceconnect.client.data.ClientConfig
import com.deviceconnect.client.utils.ClientPermissions
import com.deviceconnect.client.utils.PermissionState
import com.deviceconnect.shared.R as SharedR
import com.google.android.material.button.MaterialButton

class OnboardingActivity : AppCompatActivity() {

    private lateinit var config: ClientConfig
    private lateinit var permCameraBadge: TextView
    private lateinit var permMicBadge: TextView
    private lateinit var permLocationBadge: TextView
    private lateinit var permNotifBadge: TextView
    private lateinit var summaryText: TextView
    private lateinit var grantNextButton: MaterialButton
    private lateinit var openSettingsButton: MaterialButton
    private lateinit var locationSettingsButton: MaterialButton

    private val pendingQueue = ArrayDeque<Array<String>>()

    private val multiPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refreshStatus()
            requestNextGroup()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_onboarding)

        config = ClientConfig(this)
        val root = findViewById<View>(R.id.onboardingRoot)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(v.paddingLeft, bars.top + 16, v.paddingRight, bars.bottom + 16)
            insets
        }

        permCameraBadge = findViewById(R.id.permCameraBadge)
        permMicBadge = findViewById(R.id.permMicBadge)
        permLocationBadge = findViewById(R.id.permLocationBadge)
        permNotifBadge = findViewById(R.id.permNotifBadge)
        summaryText = findViewById(R.id.onboardingSummaryText)
        grantNextButton = findViewById(R.id.grantNextPermissionButton)
        openSettingsButton = findViewById(R.id.openSettingsButton)
        locationSettingsButton = findViewById(R.id.locationSettingsButton)

        grantNextButton.setOnClickListener {
            pendingQueue.clear()
            // Centralized manager returns ONLY missing, requestable groups (never re-requests granted ones)
            pendingQueue.addAll(ClientPermissions.getMissingPermissionGroups(this, this))
            requestNextGroup()
        }

        openSettingsButton.setOnClickListener {
            ClientPermissions.openAppSettings(this)
        }

        locationSettingsButton.setOnClickListener {
            ClientPermissions.openLocationSettings(this)
        }

        findViewById<MaterialButton>(R.id.continueButton).setOnClickListener {
            config.hasCompletedOnboarding = true
            finish()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun requestNextGroup() {
        val next = pendingQueue.removeFirstOrNull() ?: return
        ClientPermissions.markRequested(this, next)
        multiPermissionLauncher.launch(next)
    }

    private fun refreshStatus() {
        val snap = ClientPermissions.getSnapshot(this, this)
        applyBadge(permCameraBadge, snap.camera)
        applyBadge(permMicBadge, snap.microphone)
        applyBadge(permLocationBadge, snap.location)
        applyBadge(permNotifBadge, snap.notifications)

        val grantedCount = listOf(snap.camera, snap.microphone, snap.location, snap.notifications)
            .count { it == PermissionState.GRANTED }
        val unavailableCount = listOf(snap.camera, snap.microphone, snap.location, snap.notifications)
            .count { it == PermissionState.UNAVAILABLE }
        val missingRequestable = ClientPermissions.getMissingPermissionGroups(this, this)

        summaryText.text = when {
            snap.allCoreGranted && snap.locationServicesEnabled ->
                "All 4 permissions granted and ready."
            snap.allCoreGranted && !snap.locationServicesEnabled ->
                "All 4 permissions granted. Device Location service is currently turned off."
            unavailableCount > 0 ->
                "$grantedCount of 4 granted. $unavailableCount unavailable — enable in App Settings if needed."
            else ->
                "$grantedCount of 4 granted. Tap below to grant the remaining permissions once."
        }

        grantNextButton.visibility = if (missingRequestable.isNotEmpty()) View.VISIBLE else View.GONE
        openSettingsButton.visibility = if (unavailableCount > 0 || !snap.allCoreGranted) View.VISIBLE else View.GONE
        locationSettingsButton.visibility = if (snap.location == PermissionState.GRANTED && !snap.locationServicesEnabled) View.VISIBLE else View.GONE
    }

    private fun applyBadge(view: TextView, state: PermissionState) {
        val (label, bg, fg) = when (state) {
            PermissionState.GRANTED -> Triple("Granted", SharedR.color.dc_success_bg, SharedR.color.dc_success)
            PermissionState.UNAVAILABLE -> Triple("Unavailable", SharedR.color.dc_warning_bg, SharedR.color.dc_warning)
            PermissionState.NOT_GRANTED -> Triple("Not Granted", SharedR.color.dc_bg_elevated, SharedR.color.dc_text_secondary)
        }
        view.text = label
        view.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, bg))
        view.setTextColor(ContextCompat.getColor(this, fg))
    }
}
