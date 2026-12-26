package com.packagedock.app

import android.app.Application
import com.packagedock.app.data.download.YunXDownloadEngine
import com.packagedock.app.domain.download.DownloadEngine

class PackageDockApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        com.yunx.app.data.network.Pan123DeviceId.install(this)
        com.yunx.app.data.network.XunleiDeviceFingerprint.init(this)
    }

    val downloadEngine: DownloadEngine by lazy { YunXDownloadEngine(this) }
}
