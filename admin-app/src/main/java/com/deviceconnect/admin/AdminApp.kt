package com.deviceconnect.admin

import android.app.Application
import com.deviceconnect.admin.auth.AdminAuthManager
import com.deviceconnect.admin.distribution.ClientApkDistributor
import com.deviceconnect.admin.media.AdminWebRtcReceiver
import com.deviceconnect.localserver.db.LocalAdminDatabase
import com.deviceconnect.localserver.server.LocalDeviceServer

class AdminApp : Application() {

    lateinit var database: LocalAdminDatabase
        private set
    lateinit var localServer: LocalDeviceServer
        private set
    lateinit var authManager: AdminAuthManager
        private set
    lateinit var webRtcReceiver: AdminWebRtcReceiver
        private set
    lateinit var apkDistributor: ClientApkDistributor
        private set

    override fun onCreate() {
        super.onCreate()
        database = LocalAdminDatabase(this)
        localServer = LocalDeviceServer(this, database)
        authManager = AdminAuthManager(this)
        webRtcReceiver = AdminWebRtcReceiver(this, localServer)
        apkDistributor = ClientApkDistributor(this)
        localServer.signalReceiver = webRtcReceiver
    }
}
