package com.deviceconnect.localserver.db

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.deviceconnect.localserver.model.AuditLogEntry
import com.deviceconnect.shared.security.SecurityCrypto

data class StoredDeviceRow(
    val id: String,
    val name: String,
    val model: String,
    val androidVersion: String,
    val appVersion: String,
    val lastSeenAt: Long,
    val createdAt: Long
)

class LocalAdminDatabase(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS devices (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                token_hash TEXT NOT NULL UNIQUE,
                model TEXT NOT NULL DEFAULT '',
                android_version TEXT NOT NULL DEFAULT '',
                app_version TEXT NOT NULL DEFAULT '2.0.0',
                last_seen_at INTEGER NOT NULL,
                created_at INTEGER NOT NULL,
                revoked_at INTEGER
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS pairing_codes (
                code_hash TEXT PRIMARY KEY,
                label TEXT,
                created_at INTEGER NOT NULL,
                expires_at INTEGER NOT NULL,
                used_at INTEGER,
                used_by_device_id TEXT
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS sharing_sessions (
                id TEXT PRIMARY KEY,
                device_id TEXT NOT NULL,
                resources TEXT NOT NULL,
                status TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                authorized_at INTEGER,
                ended_at INTEGER,
                end_reason TEXT,
                FOREIGN KEY(device_id) REFERENCES devices(id) ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS audit_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                event_type TEXT NOT NULL,
                actor TEXT NOT NULL,
                device_id TEXT,
                details TEXT,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
    }

    fun savePairingCode(rawCode: String, label: String?, ttlMs: Long = 10 * 60 * 1000L): Long {
        val now = System.currentTimeMillis()
        val expiresAt = now + ttlMs
        val hash = SecurityCrypto.sha256(SecurityCrypto.normalizePairingCode(rawCode))
        writableDatabase.delete("pairing_codes", "expires_at < ? AND used_at IS NULL", arrayOf(now.toString()))
        val cv = ContentValues().apply {
            put("code_hash", hash)
            put("label", label?.trim()?.take(64))
            put("created_at", now)
            put("expires_at", expiresAt)
        }
        writableDatabase.insertWithOnConflict("pairing_codes", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        logAudit("pairing_code_created", "admin", null, label)
        return expiresAt
    }

    /**
     * Atomically consumes a valid single-use pairing code and creates a new registered device.
     * Returns Pair(deviceId, rawDeviceToken) or error message.
     */
    fun redeemPairingCode(
        rawCode: String,
        deviceName: String,
        model: String,
        androidVersion: String,
        appVersion: String
    ): Result<Triple<String, String, String>> {
        val normalized = SecurityCrypto.normalizePairingCode(rawCode)
        if (normalized.length != 8) {
            return Result.failure(IllegalArgumentException("Invalid pairing code format"))
        }
        val hash = SecurityCrypto.sha256(normalized)
        val now = System.currentTimeMillis()
        val db = writableDatabase
        db.beginTransaction()
        try {
            val cursor = db.rawQuery(
                "SELECT label, expires_at, used_at FROM pairing_codes WHERE code_hash = ?",
                arrayOf(hash)
            )
            cursor.use {
                if (!it.moveToFirst()) {
                    logAudit("pair_failed", "client", null, "unknown_code")
                    return Result.failure(SecurityException("Invalid or expired pairing code"))
                }
                val label = it.getString(0)
                val expiresAt = it.getLong(1)
                val isUsed = !it.isNull(2)
                if (isUsed) {
                    logAudit("pair_failed", "client", null, "code_already_used")
                    return Result.failure(SecurityException("Pairing code already used"))
                }
                if (now > expiresAt) {
                    logAudit("pair_failed", "client", null, "code_expired")
                    return Result.failure(SecurityException("Pairing code expired"))
                }

                val deviceId = SecurityCrypto.generateId("dev")
                val rawToken = SecurityCrypto.generateToken(32)
                val tokenHash = SecurityCrypto.sha256(rawToken)
                val finalName = deviceName.trim().ifBlank { label?.takeIf { s -> s.isNotBlank() } ?: model.ifBlank { "Android Device" } }.take(64)

                val updateCode = ContentValues().apply {
                    put("used_at", now)
                    put("used_by_device_id", deviceId)
                }
                val rows = db.update("pairing_codes", updateCode, "code_hash = ? AND used_at IS NULL", arrayOf(hash))
                if (rows != 1) {
                    return Result.failure(SecurityException("Pairing code already consumed"))
                }

                val devCv = ContentValues().apply {
                    put("id", deviceId)
                    put("name", finalName)
                    put("token_hash", tokenHash)
                    put("model", model.trim().take(80))
                    put("android_version", androidVersion.trim().take(32))
                    put("app_version", appVersion.trim().take(32))
                    put("last_seen_at", now)
                    put("created_at", now)
                }
                db.insertOrThrow("devices", null, devCv)
                db.setTransactionSuccessful()
                logAudit("device_paired", "client", deviceId, finalName)
                return Result.success(Triple(deviceId, rawToken, finalName))
            }
        } finally {
            db.endTransaction()
        }
    }

    fun authenticateDevice(deviceId: String, rawToken: String): StoredDeviceRow? {
        if (deviceId.isBlank() || rawToken.isBlank()) return null
        val hash = SecurityCrypto.sha256(rawToken)
        readableDatabase.rawQuery(
            """
            SELECT id, name, model, android_version, app_version, last_seen_at, created_at
            FROM devices
            WHERE id = ? AND token_hash = ? AND revoked_at IS NULL
            """.trimIndent(),
            arrayOf(deviceId, hash)
        ).use { c ->
            if (!c.moveToFirst()) return null
            return StoredDeviceRow(
                id = c.getString(0),
                name = c.getString(1),
                model = c.getString(2),
                androidVersion = c.getString(3),
                appVersion = c.getString(4),
                lastSeenAt = c.getLong(5),
                createdAt = c.getLong(6)
            )
        }
    }

    fun listActiveDevices(): List<StoredDeviceRow> {
        val list = mutableListOf<StoredDeviceRow>()
        readableDatabase.rawQuery(
            """
            SELECT id, name, model, android_version, app_version, last_seen_at, created_at
            FROM devices
            WHERE revoked_at IS NULL
            ORDER BY last_seen_at DESC
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(
                    StoredDeviceRow(
                        id = c.getString(0),
                        name = c.getString(1),
                        model = c.getString(2),
                        androidVersion = c.getString(3),
                        appVersion = c.getString(4),
                        lastSeenAt = c.getLong(5),
                        createdAt = c.getLong(6)
                    )
                )
            }
        }
        return list
    }

    fun touchDevice(deviceId: String, model: String? = null, androidVersion: String? = null, appVersion: String? = null) {
        val cv = ContentValues().apply {
            put("last_seen_at", System.currentTimeMillis())
            if (!model.isNullOrBlank()) put("model", model.take(80))
            if (!androidVersion.isNullOrBlank()) put("android_version", androidVersion.take(32))
            if (!appVersion.isNullOrBlank()) put("app_version", appVersion.take(32))
        }
        writableDatabase.update("devices", cv, "id = ?", arrayOf(deviceId))
    }

    fun renameDevice(deviceId: String, newName: String): Boolean {
        val clean = newName.trim().take(64)
        if (clean.isBlank()) return false
        val cv = ContentValues().apply { put("name", clean) }
        val updated = writableDatabase.update("devices", cv, "id = ? AND revoked_at IS NULL", arrayOf(deviceId)) > 0
        if (updated) logAudit("device_renamed", "admin", deviceId, clean)
        return updated
    }

    fun revokeDevice(deviceId: String): Boolean {
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply { put("revoked_at", now) }
        val updated = writableDatabase.update("devices", cv, "id = ? AND revoked_at IS NULL", arrayOf(deviceId)) > 0
        if (updated) {
            val endSess = ContentValues().apply {
                put("status", "revoked")
                put("ended_at", now)
                put("end_reason", "device_unpaired")
            }
            writableDatabase.update("sharing_sessions", endSess, "device_id = ? AND status IN ('pending','authorized')", arrayOf(deviceId))
            logAudit("device_unpaired", "admin", deviceId, null)
        }
        return updated
    }

    fun recordSessionCreated(sessionId: String, deviceId: String, resources: Collection<String>) {
        val cv = ContentValues().apply {
            put("id", sessionId)
            put("device_id", deviceId)
            put("resources", resources.joinToString(","))
            put("status", "pending")
            put("created_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("sharing_sessions", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        logAudit("auth_requested", "admin", deviceId, resources.joinToString(","))
    }

    fun recordSessionAuthorized(sessionId: String, deviceId: String, approved: Collection<String>) {
        val cv = ContentValues().apply {
            put("status", "authorized")
            put("resources", approved.joinToString(","))
            put("authorized_at", System.currentTimeMillis())
        }
        writableDatabase.update("sharing_sessions", cv, "id = ?", arrayOf(sessionId))
        logAudit("session_authorized", "client_user", deviceId, approved.joinToString(","))
    }

    fun recordSessionEnded(sessionId: String, deviceId: String, status: String, reason: String) {
        val cv = ContentValues().apply {
            put("status", status)
            put("ended_at", System.currentTimeMillis())
            put("end_reason", reason)
        }
        writableDatabase.update("sharing_sessions", cv, "id = ?", arrayOf(sessionId))
        logAudit("session_$status", "system", deviceId, reason)
    }

    fun logAudit(eventType: String, actor: String, deviceId: String?, details: String?) {
        try {
            val cv = ContentValues().apply {
                put("event_type", eventType)
                put("actor", actor)
                put("device_id", deviceId)
                put("details", details?.take(200))
                put("created_at", System.currentTimeMillis())
            }
            writableDatabase.insert("audit_logs", null, cv)
        } catch (_: Exception) {
            // Never crash control flow on audit write error
        }
    }

    fun recentAuditLogs(limit: Int = 50): List<AuditLogEntry> {
        val out = mutableListOf<AuditLogEntry>()
        readableDatabase.rawQuery(
            "SELECT id, event_type, actor, device_id, details, created_at FROM audit_logs ORDER BY created_at DESC LIMIT ?",
            arrayOf(limit.coerceIn(1, 200).toString())
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    AuditLogEntry(
                        id = c.getLong(0),
                        eventType = c.getString(1),
                        actor = c.getString(2),
                        deviceId = c.getString(3),
                        details = c.getString(4),
                        createdAt = c.getLong(5)
                    )
                )
            }
        }
        return out
    }

    companion object {
        private const val DB_NAME = "device_connect_admin.db"
        private const val DB_VERSION = 1
    }
}
