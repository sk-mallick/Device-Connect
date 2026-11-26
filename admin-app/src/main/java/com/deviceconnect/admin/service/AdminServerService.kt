package com.deviceconnect.admin.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.deviceconnect.admin.AdminApp
import com.deviceconnect.admin.AdminDashboardActivity
import com.deviceconnect.admin.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class AdminServerService : Service() {

    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        registerNetworkWatcher()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as AdminApp
        when (intent?.action) {
            ACTION_STOP -> {
                app.localServer.stop()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                startForegroundSafe(buildNotification("Starting local Wi-Fi server..."))
                val res = app.localServer.start()
                if (res.isFailure) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                observeServerUpdates(app)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        unregisterNetworkWatcher()
        val app = application as AdminApp
        if (app.localServer.serverState.value.isRunning) {
            app.localServer.stop()
        }
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun observeServerUpdates(app: AdminApp) {
        scope.launch {
            app.localServer.serverState.collect { snap ->
                if (!snap.isRunning && !snap.isStarting) {
                    stopSelf()
                } else {
                    val online = app.localServer.devicesState.value.count { it.isOnline }
                    val text = snap.serverUrl?.let { "$it · $online online" } ?: "Running"
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(NOTIF_ID, buildNotification(text))
                }
            }
        }
    }

    private fun registerNetworkWatcher() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val app = application as AdminApp
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                app.localServer.refreshNetworkInfo()
            }
            override fun onLost(network: Network) {
                app.localServer.refreshNetworkInfo()
            }
        }
        networkCallback = cb
        runCatching { cm.registerNetworkCallback(NetworkRequest.Builder().build(), cb) }
    }

    private fun unregisterNetworkWatcher() {
        val cb = networkCallback ?: return
        networkCallback = null
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    private fun startForegroundSafe(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(this, NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun buildNotification(text: String): Notification {
        val openPending = PendingIntent.getActivity(
            this, 0, Intent(this, AdminDashboardActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPending = PendingIntent.getService(
            this, 5002, Intent(this, AdminServerService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_admin_logo)
            .setContentTitle("Device Connect Admin Server")
            .setContentText(text)
            .setContentIntent(openPending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Stop Server", stopPending)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Local Admin Server", NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                }
            )
        }
    }

    companion object {
        private const val NOTIF_ID = 5001
        private const val CHANNEL_ID = "dc_admin_server"
        const val ACTION_START = "com.deviceconnect.admin.START_SERVER"
        const val ACTION_STOP = "com.deviceconnect.admin.STOP_SERVER"

        fun startServer(context: Context) {
            val intent = Intent(context, AdminServerService::class.java).apply { action = ACTION_START }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stopServer(context: Context) {
            context.startService(Intent(context, AdminServerService::class.java).apply { action = ACTION_STOP })
        }
    }
}
