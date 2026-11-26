package com.deviceconnect.admin.auth

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.deviceconnect.admin.BuildConfig
import com.deviceconnect.shared.security.SecurityCrypto

class AdminAuthManager(context: Context) {

    private val prefs: SharedPreferences = createSecurePrefs(context.applicationContext)

    @Volatile
    var isSessionAuthenticated: Boolean = false
        private set

    init {
        if (prefs.getString(KEY_PASSWORD_HASH, null).isNullOrBlank()) {
            if (BuildConfig.DEBUG) {
                // Local debug build initializes with 454 only; user is prompted to replace it before distribution.
                prefs.edit()
                    .putString(KEY_PASSWORD_HASH, SecurityCrypto.hashPassword("454"))
                    .putBoolean(KEY_IS_DEFAULT_PW, true)
                    .apply()
            }
        }
    }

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
            Log.w(TAG, "EncryptedSharedPreferences fallback", e)
            context.getSharedPreferences(PREFS_FALLBACK, Context.MODE_PRIVATE)
        }
    }

    fun needsInitialPasswordSetup(): Boolean {
        return prefs.getString(KEY_PASSWORD_HASH, null).isNullOrBlank()
    }

    fun isDefaultPasswordActive(): Boolean = prefs.getBoolean(KEY_IS_DEFAULT_PW, false)

    fun remainingLockoutSeconds(): Long {
        val lockUntil = prefs.getLong(KEY_LOCKOUT_UNTIL, 0L)
        val remaining = lockUntil - System.currentTimeMillis()
        return if (remaining > 0) (remaining + 999) / 1000 else 0L
    }

    fun setupInitialPassword(newPassword: String): Result<Unit> {
        if (newPassword.length < 10 || newPassword == "454") {
            return Result.failure(IllegalArgumentException("Password must be at least 10 characters and cannot be 454."))
        }
        prefs.edit()
            .putString(KEY_PASSWORD_HASH, SecurityCrypto.hashPassword(newPassword))
            .putBoolean(KEY_IS_DEFAULT_PW, false)
            .putInt(KEY_FAILED_COUNT, 0)
            .putLong(KEY_LOCKOUT_UNTIL, 0L)
            .apply()
        isSessionAuthenticated = true
        return Result.success(Unit)
    }

    fun login(password: String): Result<Unit> {
        val lockSec = remainingLockoutSeconds()
        if (lockSec > 0) {
            return Result.failure(SecurityException("Too many failed attempts. Wait ${lockSec}s and try again."))
        }
        val hash = prefs.getString(KEY_PASSWORD_HASH, null)
            ?: return Result.failure(IllegalStateException("Administrator password is not configured."))

        return if (SecurityCrypto.verifyPassword(password, hash)) {
            prefs.edit()
                .putInt(KEY_FAILED_COUNT, 0)
                .putLong(KEY_LOCKOUT_UNTIL, 0L)
                .apply()
            isSessionAuthenticated = true
            Result.success(Unit)
        } else {
            val fails = prefs.getInt(KEY_FAILED_COUNT, 0) + 1
            val editor = prefs.edit().putInt(KEY_FAILED_COUNT, fails)
            if (fails >= MAX_FAILED_ATTEMPTS) {
                editor.putLong(KEY_LOCKOUT_UNTIL, System.currentTimeMillis() + LOCKOUT_DURATION_MS)
                editor.putInt(KEY_FAILED_COUNT, 0)
            }
            editor.apply()
            Result.failure(SecurityException("Invalid password"))
        }
    }

    fun changePassword(currentPassword: String, newPassword: String): Result<Unit> {
        val hash = prefs.getString(KEY_PASSWORD_HASH, null)
        if (!SecurityCrypto.verifyPassword(currentPassword, hash)) {
            return Result.failure(SecurityException("Current password is incorrect"))
        }
        if (newPassword.length < 10) {
            return Result.failure(IllegalArgumentException("New password must be at least 10 characters"))
        }
        if (newPassword == "454") {
            return Result.failure(IllegalArgumentException("Cannot reuse development password 454"))
        }
        prefs.edit()
            .putString(KEY_PASSWORD_HASH, SecurityCrypto.hashPassword(newPassword))
            .putBoolean(KEY_IS_DEFAULT_PW, false)
            .apply()
        return Result.success(Unit)
    }

    fun logout() {
        isSessionAuthenticated = false
    }

    companion object {
        private const val TAG = "AdminAuthManager"
        private const val PREFS_SECURE = "dc_admin_auth_secure"
        private const val PREFS_FALLBACK = "dc_admin_auth_fallback"
        private const val KEY_PASSWORD_HASH = "pw_hash"
        private const val KEY_IS_DEFAULT_PW = "is_default_pw"
        private const val KEY_FAILED_COUNT = "failed_count"
        private const val KEY_LOCKOUT_UNTIL = "lockout_until"
        private const val MAX_FAILED_ATTEMPTS = 5
        private const val LOCKOUT_DURATION_MS = 60_000L
    }
}
