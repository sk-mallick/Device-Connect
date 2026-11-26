package com.deviceconnect.client

import android.os.Bundle
import android.widget.CheckBox
import androidx.appcompat.app.AppCompatActivity
import com.deviceconnect.client.service.ClientConnectionService
import com.deviceconnect.client.utils.ClientPermissions
import com.deviceconnect.shared.protocol.FeatureType
import com.google.android.material.button.MaterialButton

class AuthorizationActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_authorization)

        val sessionId = intent.getStringExtra(ClientConnectionService.EXTRA_SESSION_ID).orEmpty()
        val requested = intent.getStringArrayListExtra(ClientConnectionService.EXTRA_RESOURCES)?.toSet()
            ?: FeatureType.ALL.toSet()

        if (sessionId.isBlank()) {
            finish()
            return
        }

        val checkCam = findViewById<CheckBox>(R.id.checkCamera)
        val checkMic = findViewById<CheckBox>(R.id.checkMicrophone)
        val checkLoc = findViewById<CheckBox>(R.id.checkLocation)

        val hasCam = ClientPermissions.hasCamera(this)
        val hasMic = ClientPermissions.hasMicrophone(this)
        val hasLoc = ClientPermissions.hasLocation(this)

        checkCam.isEnabled = hasCam
        checkCam.isChecked = hasCam && requested.contains(FeatureType.CAMERA)
        if (!hasCam) checkCam.text = "Live Camera (Permission Not Granted)"

        checkMic.isEnabled = hasMic
        checkMic.isChecked = hasMic && requested.contains(FeatureType.MICROPHONE)
        if (!hasMic) checkMic.text = "Live Microphone (Permission Not Granted)"

        checkLoc.isEnabled = hasLoc
        checkLoc.isChecked = hasLoc && requested.contains(FeatureType.LOCATION)
        if (!hasLoc) checkLoc.text = "Live GPS Location (Permission Not Granted)"

        findViewById<MaterialButton>(R.id.declineAuthButton).setOnClickListener {
            ClientConnectionService.sendAuthResponse(this, sessionId, "declined", arrayListOf())
            finish()
        }

        findViewById<MaterialButton>(R.id.approveAuthButton).setOnClickListener {
            val approved = ArrayList<String>()
            if (checkCam.isChecked && hasCam) approved.add(FeatureType.CAMERA)
            if (checkMic.isChecked && hasMic) approved.add(FeatureType.MICROPHONE)
            if (checkLoc.isChecked && hasLoc) approved.add(FeatureType.LOCATION)

            val decision = if (approved.isNotEmpty()) "authorized" else "declined"
            ClientConnectionService.sendAuthResponse(this, sessionId, decision, approved)
            finish()
        }
    }
}
