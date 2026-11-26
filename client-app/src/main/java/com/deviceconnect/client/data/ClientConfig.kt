package com.deviceconnect.client.data

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

class ClientConfig(context: Context) {

    private val prefs: SharedPreferences = createSecurePrefs(context.applicationContext)

    private fun createSecurePrefs(context: Context): SharedPreferences {
        return try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                PREFS_SECURE,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (e: Exception) {
            Log.w(TAG, "Falling back to private SharedPreferences", e)
            context.getSharedPreferences(PREFS_FALLBACK, Context.MODE_PRIVATE)
        }
    }

    var serverUrl: String
        get() = prefs.getString(KEY_SERVER_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SERVER_URL, value.trim().trimEnd('/')).apply()

    var deviceId: String
        get() = prefs.getString(KEY_DEVICE_ID, "") ?: ""
        set(value) = prefs.edit().putString(KEY_DEVICE_ID, value.trim()).apply()

    var deviceToken: String
        get() = prefs.getString(KEY_DEVICE_TOKEN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_DEVICE_TOKEN, value.trim()).apply()

    var deviceName: String
        get() = prefs.getString(KEY_DEVICE_NAME, defaultDeviceName()) ?: defaultDeviceName()
        set(value) = prefs.edit().putString(KEY_DEVICE_NAME, value.trim()).apply()

    var isConnectionEnabled: Boolean
        get() = prefs.getBoolean(KEY_CONNECTION_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_CONNECTION_ENABLED, value).apply()

    var hasCompletedOnboarding: Boolean
        get() = prefs.getBoolean(KEY_ONBOARDING_DONE, false)
        set(value) = prefs.edit().putBoolean(KEY_ONBOARDING_DONE, value).apply()

    val isPaired: Boolean
        get() = serverUrl.isNotBlank() && deviceId.isNotBlank() && deviceToken.isNotBlank()

    fun savePairing(url: String, id: String, token: String, name: String) {
        prefs.edit()
            .putString(KEY_SERVER_URL, url.trim().trimEnd('/'))
            .putString(KEY_DEVICE_ID, id.trim())
            .putString(KEY_DEVICE_TOKEN, token.trim())
            .putString(KEY_DEVICE_NAME, name.trim())
            .putBoolean(KEY_CONNECTION_ENABLED, true)
            .apply()
    }

    fun clearPairing() {
        prefs.edit()
            .remove(KEY_DEVICE_ID)
            .remove(KEY_DEVICE_TOKEN)
            .putBoolean(KEY_CONNECTION_ENABLED, false)
            .apply()
    }

    private fun defaultDeviceName(): String {
        val mfr = Build.MANUFACTURER?.replaceFirstChar { it.uppercase() }.orEmpty()
        val model = Build.MODEL.orEmpty()
        return if (model.startsWith(mfr, ignoreCase = true)) model else "$mfr $model".trim().ifBlank { "Android Device" }
    }

    companion object {
        private const val TAG = "ClientConfig"
        private const val PREFS_SECURE = "dc_client_secure_prefs"
        private const val PREFS_FALLBACK = "dc_client_fallback_prefs"
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_DEVICE_TOKEN = "device_token"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_CONNECTION_ENABLED = "connection_enabled"
        private const val KEY_ONBOARDING_DONE = "onboarding_done"
    }
}
