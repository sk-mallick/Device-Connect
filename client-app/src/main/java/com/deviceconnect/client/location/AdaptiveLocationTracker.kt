package com.deviceconnect.client.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.util.Log
import com.deviceconnect.client.utils.ClientPermissions
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority

data class ClientLocationFix(
    val latitude: Double,
    val longitude: Double,
    val accuracy: Float,
    val speed: Float?,
    val provider: String,
    val timestamp: Long
)

/**
 * Adaptive battery-efficient GPS tracker:
 * - Active movement: 5s / 5m balanced-high accuracy.
 * - Stationary detection (3 consecutive fixes < 0.5 m/s): slows down to 15s / 15m to conserve battery.
 * - Never runs outside an approved location session.
 */
class AdaptiveLocationTracker(private val context: Context) {

    private val fusedClient: FusedLocationProviderClient =
        LocationServices.getFusedLocationProviderClient(context)
    private var fusedCallback: LocationCallback? = null
    private var fallbackListener: LocationListener? = null
    private var locationManager: LocationManager? = null
    private var activeSessionId: String? = null
    private var isStationaryMode = false
    private var stationaryCount = 0
    private var onFixRef: ((String, ClientLocationFix) -> Unit)? = null
    private var onErrorRef: ((String) -> Unit)? = null

    fun start(
        sessionId: String,
        onFix: (String, ClientLocationFix) -> Unit,
        onError: (String) -> Unit
    ) {
        stop()
        if (!ClientPermissions.hasLocation(context)) {
            onError("Location permission not granted")
            return
        }
        activeSessionId = sessionId
        onFixRef = onFix
        onErrorRef = onError
        isStationaryMode = false
        stationaryCount = 0
        requestUpdates(intervalMs = 5_000L, minDistanceM = 5f, priority = Priority.PRIORITY_HIGH_ACCURACY)
    }

    @SuppressLint("MissingPermission")
    private fun requestUpdates(intervalMs: Long, minDistanceM: Float, priority: Int) {
        clearCallbacksOnly()
        val sessionId = activeSessionId ?: return
        try {
            val req = LocationRequest.Builder(priority, intervalMs)
                .setMinUpdateIntervalMillis(intervalMs / 2)
                .setMinUpdateDistanceMeters(minDistanceM)
                .build()

            val cb = object : LocationCallback() {
                override fun onLocationResult(result: LocationResult) {
                    val loc = result.lastLocation ?: return
                    if (activeSessionId != sessionId) return
                    val fix = loc.toFix()
                    onFixRef?.invoke(sessionId, fix)
                    evaluateStationaryAdaptation(loc)
                }
            }
            fusedCallback = cb
            fusedClient.requestLocationUpdates(req, cb, Looper.getMainLooper())
                .addOnFailureListener {
                    startLocationManagerFallback(sessionId, intervalMs, minDistanceM)
                }
        } catch (e: Exception) {
            Log.w(TAG, "Fused location unavailable, using LocationManager fallback", e)
            startLocationManagerFallback(sessionId, intervalMs, minDistanceM)
        }
    }

    private fun evaluateStationaryAdaptation(loc: Location) {
        val speed = if (loc.hasSpeed()) loc.speed else 0f
        if (speed < 0.5f) {
            stationaryCount++
            if (!isStationaryMode && stationaryCount >= 3) {
                isStationaryMode = true
                requestUpdates(intervalMs = 15_000L, minDistanceM = 15f, priority = Priority.PRIORITY_BALANCED_POWER_ACCURACY)
            }
        } else {
            stationaryCount = 0
            if (isStationaryMode) {
                isStationaryMode = false
                requestUpdates(intervalMs = 5_000L, minDistanceM = 5f, priority = Priority.PRIORITY_HIGH_ACCURACY)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLocationManagerFallback(sessionId: String, intervalMs: Long, minDistanceM: Float) {
        try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            locationManager = lm
            val provider = when {
                lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
                lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
                else -> {
                    onErrorRef?.invoke("GPS and network location providers are disabled")
                    return
                }
            }
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) {
                    if (activeSessionId != sessionId) return
                    onFixRef?.invoke(sessionId, location.toFix())
                }
                @Deprecated("Deprecated in API")
                override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
            }
            fallbackListener = listener
            lm.requestLocationUpdates(provider, intervalMs, minDistanceM, listener, Looper.getMainLooper())
        } catch (e: Exception) {
            onErrorRef?.invoke("Location unavailable: ${e.message}")
        }
    }

    private fun clearCallbacksOnly() {
        fusedCallback?.let { runCatching { fusedClient.removeLocationUpdates(it) } }
        fusedCallback = null
        fallbackListener?.let { runCatching { locationManager?.removeUpdates(it) } }
        fallbackListener = null
    }

    fun stop() {
        activeSessionId = null
        onFixRef = null
        onErrorRef = null
        clearCallbacksOnly()
        locationManager = null
    }

    private fun Location.toFix() = ClientLocationFix(
        latitude = latitude,
        longitude = longitude,
        accuracy = accuracy,
        speed = if (hasSpeed()) speed else null,
        provider = provider ?: "gps",
        timestamp = time
    )

    companion object {
        private const val TAG = "AdaptiveLocationTracker"
    }
}
