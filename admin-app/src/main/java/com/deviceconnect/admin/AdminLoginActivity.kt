package com.deviceconnect.admin

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText

class AdminLoginActivity : AppCompatActivity() {

    private lateinit var passwordInput: TextInputEditText
    private lateinit var errorText: TextView
    private lateinit var subtitleText: TextView
    private lateinit var loginButton: MaterialButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as AdminApp
        if (app.authManager.isSessionAuthenticated) {
            openDashboard()
            return
        }

        setContentView(R.layout.activity_admin_login)
        passwordInput = findViewById(R.id.adminPasswordInput)
        errorText = findViewById(R.id.loginErrorText)
        subtitleText = findViewById(R.id.loginSubtitle)
        loginButton = findViewById(R.id.adminLoginButton)

        val needsSetup = app.authManager.needsInitialPasswordSetup()
        if (needsSetup) {
            subtitleText.text = "Set a strong password (min 10 characters)"
            loginButton.text = "Set Password & Continue"
        }

        loginButton.setOnClickListener {
            errorText.visibility = View.GONE
            val pw = passwordInput.text?.toString().orEmpty()
            val res = if (needsSetup) {
                app.authManager.setupInitialPassword(pw)
            } else {
                app.authManager.login(pw)
            }
            if (res.isSuccess) {
                app.database.logAudit("admin_login_success", "admin", null, null)
                openDashboard()
            } else {
                app.database.logAudit("admin_login_failed", "admin", null, res.exceptionOrNull()?.message)
                errorText.text = res.exceptionOrNull()?.message ?: "Authentication failed"
                errorText.visibility = View.VISIBLE
            }
        }
    }

    private fun openDashboard() {
        startActivity(Intent(this, AdminDashboardActivity::class.java))
        finish()
    }
}
