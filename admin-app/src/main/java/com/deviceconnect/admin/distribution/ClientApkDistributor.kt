package com.deviceconnect.admin.distribution

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.deviceconnect.shared.protocol.ClientApkMetadata
import java.io.File
import java.io.FileOutputStream

class ClientApkDistributor(private val context: Context) {

    fun loadMetadata(): ClientApkMetadata? {
        return try {
            val raw = context.assets.open(ASSET_META_PATH).bufferedReader().use { it.readText() }
            ClientApkMetadata.fromJson(raw)
        } catch (_: Exception) {
            null
        }
    }

    fun isBundledApkAvailable(): Boolean {
        return try {
            context.assets.open(ASSET_APK_PATH).use { true }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Exports bundled Client APK to device Downloads folder using MediaStore (API 29+)
     * or legacy Downloads directory (API 24-28).
     */
    fun exportToDownloads(): Result<String> {
        if (!isBundledApkAvailable()) {
            return Result.failure(IllegalStateException("Client APK bundle missing from Admin build."))
        }
        val meta = loadMetadata()
        val fileName = meta?.fileName ?: "Device-Connect-Client.apk"

        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, MIME_APK)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: error("Unable to create file in Downloads")
                resolver.openOutputStream(uri)?.use { out ->
                    context.assets.open(ASSET_APK_PATH).use { inp -> inp.copyTo(out) }
                } ?: error("Unable to write to Downloads")
                Result.success("Downloads/$fileName")
            } else {
                @Suppress("DEPRECATION")
                val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                dir.mkdirs()
                val outFile = File(dir, fileName)
                FileOutputStream(outFile).use { out ->
                    context.assets.open(ASSET_APK_PATH).use { inp -> inp.copyTo(out) }
                }
                Result.success(outFile.absolutePath)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Prepares a FileProvider-backed Intent to share the bundled Client APK via
     * WhatsApp, Quick Share, Bluetooth, or any Android share target.
     */
    fun createShareIntent(): Result<Intent> {
        if (!isBundledApkAvailable()) {
            return Result.failure(IllegalStateException("Client APK bundle missing from Admin build."))
        }
        val meta = loadMetadata()
        val fileName = meta?.fileName ?: "Device-Connect-Client.apk"

        return try {
            val dir = File(context.cacheDir, "shared_apks").apply { mkdirs() }
            val cachedApk = File(dir, fileName)
            FileOutputStream(cachedApk).use { out ->
                context.assets.open(ASSET_APK_PATH).use { inp -> inp.copyTo(out) }
            }
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                cachedApk
            )
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = MIME_APK
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Device Connect Client APK (v${meta?.versionName ?: "2.0.0"})")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            Result.success(Intent.createChooser(shareIntent, "Share Device Connect Client APK"))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    companion object {
        private const val ASSET_APK_PATH = "distribution/Device-Connect-Client.apk"
        private const val ASSET_META_PATH = "distribution/client-apk-meta.json"
        private const val MIME_APK = "application/vnd.android.package-archive"
    }
}
