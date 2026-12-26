package com.packagedock.app.ui.tasks

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.packagedock.app.PackageDockApplication
import com.packagedock.app.data.inspect.AndroidApkInspector
import com.packagedock.app.data.install.AndroidInstallerGateway
import com.packagedock.app.data.install.InstallResultBus
import com.packagedock.app.domain.download.DownloadTask
import com.packagedock.app.domain.inspect.ApkInspectionReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

sealed interface InspectionState {
    data object Idle : InspectionState
    data class Inspecting(val taskId: Long) : InspectionState
    data class Ready(val taskId: Long, val report: ApkInspectionReport, val installMessage: String? = null) : InspectionState
    data class Error(val message: String) : InspectionState
}

class TasksViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as PackageDockApplication
    private val engine = app.downloadEngine
    private val inspector = AndroidApkInspector(application)
    private val installer = AndroidInstallerGateway(application)
    val tasks: StateFlow<List<DownloadTask>> = engine.tasks
    val installOutcome = InstallResultBus.outcome

    private val _inspection = MutableStateFlow<InspectionState>(InspectionState.Idle)
    val inspection: StateFlow<InspectionState> = _inspection.asStateFlow()

    fun pause(id: Long) = viewModelScope.launch { engine.pause(id) }
    fun resume(id: Long) = viewModelScope.launch { engine.resume(id) }
    fun retry(id: Long) = viewModelScope.launch { engine.retry(id) }
    fun cancel(id: Long) = viewModelScope.launch { engine.cancel(id) }
    fun delete(task: DownloadTask) = viewModelScope.launch { engine.delete(task.id, deleteArtifact = true) }

    fun inspect(task: DownloadTask) {
        viewModelScope.launch {
            _inspection.value = InspectionState.Inspecting(task.id)
            val file = engine.artifactFile(task.id)
            if (file == null || !file.exists()) {
                _inspection.value = InspectionState.Error("找不到已完成文件，请重新下载")
                return@launch
            }
            runCatching { inspector.inspect(file, task.expectedSha256Hex) }
                .onSuccess { report -> _inspection.value = InspectionState.Ready(task.id, report) }
                .onFailure { error -> _inspection.value = InspectionState.Error(error.message ?: "体检失败") }
        }
    }

    fun installCurrent() {
        val ready = _inspection.value as? InspectionState.Ready ?: return
        viewModelScope.launch {
            val artifact = engine.artifactFile(ready.taskId)
            val unchanged = artifact != null &&
                artifact.exists() &&
                artifact.length() == ready.report.fileSizeBytes &&
                withContext(Dispatchers.IO) { sha256(artifact) } == ready.report.localSha256
            if (!unchanged) {
                _inspection.value = ready.copy(
                    installMessage = "文件在体检后发生变化，已阻止安装；请重新下载并体检。",
                )
                return@launch
            }
            when (val result = installer.install(ready.report)) {
                is com.packagedock.app.data.install.InstallStartResult.Started -> _inspection.value = ready.copy(
                    installMessage = "已启动系统安装确认，请按系统提示操作。"
                )
                com.packagedock.app.data.install.InstallStartResult.NeedsUnknownSources -> {
                    runCatching { app.startActivity(installer.unknownSourcesSettingsIntent()) }
                    _inspection.value = ready.copy(
                        installMessage = "请先在系统设置中允许“包坞”安装未知应用，返回后再次点击安装。"
                    )
                }
                is com.packagedock.app.data.install.InstallStartResult.Blocked -> _inspection.value = ready.copy(
                    installMessage = "不能安装：${result.reason}"
                )
                is com.packagedock.app.data.install.InstallStartResult.Failed -> _inspection.value = ready.copy(
                    installMessage = "启动安装失败：${result.reason}"
                )
            }
        }
    }

    fun closeInspection() {
        _inspection.value = InspectionState.Idle
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
