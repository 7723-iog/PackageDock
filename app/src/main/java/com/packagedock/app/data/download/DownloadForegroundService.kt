package com.packagedock.app.data.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.packagedock.app.PackageDockApplication
import com.packagedock.app.domain.download.DownloadPhase
import com.packagedock.app.util.formatBytes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class DownloadForegroundService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var collector: Job? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val initial = buildNotification("准备下载", null, null)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, initial)
        }
        val engine = (application as PackageDockApplication).downloadEngine
        collector = scope.launch {
            engine.tasks.collectLatest { tasks ->
                val active = tasks.filter { it.phase in ACTIVE_PHASES }
                if (active.isEmpty()) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@collectLatest
                }
                val first = active.first()
                val text = if (first.totalBytes != null) {
                    "${formatBytes(first.downloadedBytes)} / ${formatBytes(first.totalBytes)} · 共 ${active.size} 个任务"
                } else {
                    "${formatBytes(first.downloadedBytes)} · 共 ${active.size} 个任务"
                }
                val progress = first.progress?.times(100)?.toInt() ?: 0
                val indeterminate = first.totalBytes == null || first.phase == DownloadPhase.VERIFYING
                notifySafely(buildNotification(first.displayName, text, progress, indeterminate, active.size))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        collector?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "下载任务",
                NotificationManager.IMPORTANCE_LOW,
            ).apply { description = "显示断点续传下载的进度" }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(
        title: String,
        text: String?,
        progress: Int?,
        indeterminate: Boolean = false,
        activeCount: Int = 1,
    ): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        if (text != null) builder.setContentText(text)
        if (progress != null) {
            builder.setProgress(100, progress.coerceIn(0, 100), indeterminate)
        } else {
            builder.setProgress(0, 0, true)
        }
        if (activeCount > 1) builder.setSubText("$activeCount 个下载任务")
        return builder.build()
    }

    private fun notifySafely(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        runCatching { NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification) }
    }

    companion object {
        const val CHANNEL_ID = "downloads"
        const val NOTIFICATION_ID = 4101
        private val ACTIVE_PHASES = setOf(DownloadPhase.QUEUED, DownloadPhase.RUNNING, DownloadPhase.VERIFYING)

        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, DownloadForegroundService::class.java))
            }
        }
    }
}

