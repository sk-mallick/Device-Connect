package com.deviceconnect.client.nsd

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import com.deviceconnect.shared.protocol.ProtocolHelper

data class DiscoveredAdminServer(
    val name: String,
    val host: String,
    val port: Int
) {
    val url: String get() = "http://$host:$port"
}

class LocalServerDiscoverer(context: Context) {

    private val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private var discoveryListener: NsdManager.DiscoveryListener? = null

    fun startDiscovery(onFound: (DiscoveredAdminServer) -> Unit) {
        stopDiscovery()
        val mgr = nsdManager ?: return
        try {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {
                    Log.d(TAG, "NSD discovery started")
                }

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (serviceInfo.serviceType.contains("_deviceconnect")) {
                        @Suppress("DEPRECATION")
                        mgr.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                                Log.w(TAG, "NSD resolve failed: $errorCode")
                            }

                            override fun onServiceResolved(info: NsdServiceInfo) {
                                val host = info.host?.hostAddress ?: return
                                onFound(DiscoveredAdminServer(info.serviceName, host, info.port))
                            }
                        })
                    }
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    stopDiscovery()
                }
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                    stopDiscovery()
                }
            }
            discoveryListener = listener
            mgr.discoverServices(ProtocolHelper.NSD_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            Log.w(TAG, "NSD discovery unavailable: ${e.message}")
        }
    }

    fun stopDiscovery() {
        val listener = discoveryListener ?: return
        discoveryListener = null
        try {
            nsdManager?.stopServiceDiscovery(listener)
        } catch (_: Exception) {}
    }

    companion object {
        private const val TAG = "LocalServerDiscoverer"
    }
}
