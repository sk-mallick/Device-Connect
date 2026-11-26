package com.deviceconnect.client.utils

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat

enum class PermissionState {
    GRANTED,
    NOT_GRANTED,
    UNAVAILABLE
}

data class PermissionSnapshot(
    val camera: PermissionState,
    val microphone: PermissionState,
    val location: PermissionState,
    val preciseLocation: Boolean,
    val notifications: PermissionState,
    val locationServicesEnabled: Boolean
) {
    val allCoreGranted: Boolean
        get() = camera == PermissionState.GRANTED &&
            microphone == PermissionState.GRANTED &&
            location == PermissionState.GRANTED &&
            notifications == PermissionState.GRANTED
}

/**
 * Centralized Permission Manager.
 * Always reads real Android OS permission status as the sole source of truth.
 * Persists only whether a permission has been previously requested so permanently
 * denied/restricted permissions can be accurately classified as UNAVAILABLE without
 * re-triggering dead Android permission prompts.
 */
object ClientPermissions {

    private const val PREFS_NAME = "dc_permission_history"

    fun hasCamera(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    fun hasMicrophone(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun hasFineLocation(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasLocation(context: Context): Boolean =
        hasFineLocation(context) ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasNotifications(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun isLocationServiceEnabled(context: Context): Boolean {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
        return runCatching { LocationManagerCompat.isLocationEnabled(lm) }.getOrDefault(false)
    }

    fun markRequested(context: Context, permissions: Array<String>) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val editor = prefs.edit()
        for (p in permissions) {
            editor.putBoolean("asked_$p", true)
        }
        editor.apply()
    }

    private fun wasRequestedBefore(context: Context, permission: String): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean("asked_$permission", false)
    }

    fun getState(context: Context, permission: String, activity: Activity? = null): PermissionState {
        if (ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED) {
            return PermissionState.GRANTED
        }
        val askedBefore = wasRequestedBefore(context, permission)
        if (askedBefore && activity != null && !ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)) {
            return PermissionState.UNAVAILABLE
        }
        return PermissionState.NOT_GRANTED
    }

    fun getSnapshot(context: Context, activity: Activity? = null): PermissionSnapshot {
        val locState = if (hasLocation(context)) {
            PermissionState.GRANTED
        } else {
            getState(context, Manifest.permission.ACCESS_FINE_LOCATION, activity)
        }
        val notifState = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getState(context, Manifest.permission.POST_NOTIFICATIONS, activity)
        } else {
            PermissionState.GRANTED
        }
        return PermissionSnapshot(
            camera = getState(context, Manifest.permission.CAMERA, activity),
            microphone = getState(context, Manifest.permission.RECORD_AUDIO, activity),
            location = locState,
            preciseLocation = hasFineLocation(context),
            notifications = notifState,
            locationServicesEnabled = isLocationServiceEnabled(context)
        )
    }

    /**
     * Returns only the ungranted permission groups needed for sequential onboarding.
     * Already-granted permissions are NEVER returned.
     * On Android 12+, Fine and Coarse location are requested together as required by Android.
     */
    fun getMissingPermissionGroups(context: Context, activity: Activity): List<Array<String>> {
        val groups = mutableListOf<Array<String>>()
        if (getState(context, Manifest.permission.CAMERA, activity) == PermissionState.NOT_GRANTED) {
            groups.add(arrayOf(Manifest.permission.CAMERA))
        }
        if (getState(context, Manifest.permission.RECORD_AUDIO, activity) == PermissionState.NOT_GRANTED) {
            groups.add(arrayOf(Manifest.permission.RECORD_AUDIO))
        }
        if (!hasLocation(context) && getState(context, Manifest.permission.ACCESS_FINE_LOCATION, activity) == PermissionState.NOT_GRANTED) {
            groups.add(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            getState(context, Manifest.permission.POST_NOTIFICATIONS, activity) == PermissionState.NOT_GRANTED
        ) {
            groups.add(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
        }
        return groups
    }

    fun openAppSettings(context: Context) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun openLocationSettings(context: Context) {
        val intent = Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    fun getBatteryLevel(context: Context): Int {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        return if (level >= 0 && scale > 0) (level * 100) / scale else -1
    }
}
