package com.packagedock.app.data.install

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.app.PendingIntent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.packagedock.app.domain.inspect.ApkInspectionReport
import com.packagedock.app.domain.inspect.ApkInstallPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

sealed interface InstallStartResult {
    data class Started(val sessionId: Int) : InstallStartResult
    data object NeedsUnknownSources : InstallStartResult
    data class Blocked(val reason: String) : InstallStartResult
    data class Failed(val reason: String) : InstallStartResult
}

data class InstallOutcome(
    val status: Int,
    val message: String,
    val timestamp: Long = System.currentTimeMillis(),
)

object InstallResultBus {
    private val _outcome = MutableStateFlow<InstallOutcome?>(null)
    val outcome: StateFlow<InstallOutcome?> = _outcome.asStateFlow()

    fun publish(outcome: InstallOutcome) {
        _outcome.value = outcome
    }

    fun clear() {
        _outcome.value = null
    }
}

interface InstallerGateway {
    fun canRequestPackageInstalls(): Boolean
    fun unknownSourcesSettingsIntent(): Intent
    suspend fun install(report: ApkInspectionReport): InstallStartResult
}

class AndroidInstallerGateway(context: Context) : InstallerGateway {
    private val appContext = context.applicationContext

    override fun canRequestPackageInstalls(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) appContext.packageManager.canRequestPackageInstalls() else true

    override fun unknownSourcesSettingsIntent(): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${appContext.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    override suspend fun install(report: ApkInspectionReport): InstallStartResult = withContext(Dispatchers.IO) {
        if (!ApkInstallPolicy.canPresentSystemInstaller(report)) {
            return@withContext InstallStartResult.Blocked(report.blockers.firstOrNull() ?: "体检未通过，不能安装")
        }
        if (!canRequestPackageInstalls()) {
            return@withContext InstallStartResult.NeedsUnknownSources
        }
        runCatching {
            val installer = appContext.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setSize(report.fileSizeBytes)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
                }
            }
            val sessionId = installer.createSession(params)
            val session = installer.openSession(sessionId)
            try {
                session.openWrite("base.apk", 0, report.fileSizeBytes).use { output ->
                    report.file.inputStream().use { input -> input.copyTo(output) }
                    session.fsync(output)
                }
                val callbackIntent = Intent(appContext, InstallResultReceiver::class.java)
                    .setAction(ACTION_INSTALL_STATUS)
                    .setPackage(appContext.packageName)
                val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val pendingIntent = PendingIntent.getBroadcast(appContext, sessionId, callbackIntent, pendingFlags)
                session.commit(pendingIntent.intentSender)
            } catch (error: Exception) {
                runCatching { session.abandon() }
                throw error
            } finally {
                runCatching { session.close() }
            }
            InstallStartResult.Started(sessionId)
        }.getOrElse { error ->
            InstallStartResult.Failed(error.message?.take(160) ?: "无法启动系统安装会话")
        }
    }

    companion object {
        const val ACTION_INSTALL_STATUS = "com.packagedock.app.INSTALL_STATUS"
    }
}

class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AndroidInstallerGateway.ACTION_INSTALL_STATUS) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_INTENT) as? Intent
            }
            confirmIntent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { context.startActivity(it) }
            InstallResultBus.publish(InstallOutcome(status, "等待系统安装确认"))
            return
        }
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        val readable = when (status) {
            PackageInstaller.STATUS_SUCCESS -> "安装成功"
            PackageInstaller.STATUS_FAILURE_ABORTED -> "安装已取消"
            PackageInstaller.STATUS_FAILURE_BLOCKED -> "安装被系统阻止：${message.ifBlank { "请检查安全设置" }}"
            PackageInstaller.STATUS_FAILURE_CONFLICT -> "安装冲突：通常是与已安装版本签名不一致"
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "安装包与当前系统不兼容：$message"
            PackageInstaller.STATUS_FAILURE_INVALID -> "安装包无效：$message"
            PackageInstaller.STATUS_FAILURE_STORAGE -> "存储空间不足：$message"
            else -> "安装未完成（状态 $status）：$message"
        }
        InstallResultBus.publish(InstallOutcome(status, readable))
    }
}
