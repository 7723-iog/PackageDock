package com.packagedock.app

import android.app.Application
import com.packagedock.app.data.download.YunXDownloadEngine
import com.packagedock.app.domain.download.DownloadEngine

class PackageDockApplication : Application() {
    val downloadEngine: DownloadEngine by lazy { YunXDownloadEngine(this) }
}
