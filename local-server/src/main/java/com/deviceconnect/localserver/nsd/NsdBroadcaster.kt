package com.deviceconnect.localserver.nsd

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import com.deviceconnect.shared.protocol.ProtocolHelper

class NsdBroadcaster(context: Context) {

    private val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private var registrationListener: NsdManager.RegistrationListener? = null

    fun register(serviceName: String, port: Int) {
        unregister()
        val mgr = nsdManager ?: return
        try {
            val info = NsdServiceInfo().apply {
                this.serviceName = serviceName
                this.serviceType = ProtocolHelper.NSD_SERVICE_TYPE
                this.port = port
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(nsdServiceInfo: NsdServiceInfo) {
                    Log.i(TAG, "NSD registered: ${nsdServiceInfo.serviceName} on port $port")
                }
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    Log.w(TAG, "NSD registration failed: $errorCode")
                }
                override fun onServiceUnregistered(arg0: NsdServiceInfo) {
                    Log.i(TAG, "NSD unregistered")
                }
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    Log.w(TAG, "NSD unregistration failed: $errorCode")
                }
            }
            registrationListener = listener
            mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (e: Exception) {
            Log.w(TAG, "Unable to advertise NSD service: ${e.message}")
        }
    }

    fun unregister() {
        val listener = registrationListener ?: return
        registrationListener = null
        try {
            nsdManager?.unregisterService(listener)
        } catch (_: Exception) {}
    }

    companion object {
        private const val TAG = "NsdBroadcaster"
    }
}
