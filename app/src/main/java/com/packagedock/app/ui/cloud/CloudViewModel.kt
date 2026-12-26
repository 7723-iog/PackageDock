package com.packagedock.app.ui.cloud

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.packagedock.app.PackageDockApplication
import com.packagedock.app.data.cloud.CloudOpened
import com.packagedock.app.data.cloud.CloudShareService
import com.packagedock.app.data.settings.CloudCredentialStore
import com.packagedock.app.domain.download.CloudTaskReference
import com.packagedock.app.domain.download.DownloadRequest
import com.yunx.app.data.network.SharePlatform
import com.yunx.app.data.network.model.ShareFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class CloudUiState(
    val input: String = "",
    val cookie: String = "",
    val detectedPlatform: SharePlatform? = null,
    val isWorking: Boolean = false,
    val opened: CloudOpened? = null,
    val currentDirId: String? = null,
    val dirStack: List<String> = emptyList(),
    val files: List<ShareFile> = emptyList(),
    val error: String? = null,
    val notice: String? = null,
    val busyFileId: String? = null,
    val credentialSaved: Boolean = false,
    val saveCredential: Boolean = false,
)

class CloudViewModel(application: Application) : AndroidViewModel(application) {
    private val service = CloudShareService()
    private val engine = (application as PackageDockApplication).downloadEngine
    private val credentialStore = CloudCredentialStore(application)
    private val _state = MutableStateFlow(CloudUiState())
    val state: StateFlow<CloudUiState> = _state.asStateFlow()

    fun onInputChange(value: String) {
        val platform = service.recognize(value)
        _state.update { current ->
            val saved = platform?.let(credentialStore::get)
            val platformChanged = platform != current.detectedPlatform
            val loadSaved = platform != null && !saved.isNullOrBlank() && (platformChanged || current.cookie.isBlank())
            val nextCookie = when {
                loadSaved -> saved.orEmpty()
                platform != null && platformChanged -> ""
                else -> current.cookie
            }
            current.copy(
                input = value,
                detectedPlatform = platform,
                cookie = nextCookie,
                credentialSaved = !saved.isNullOrBlank(),
                saveCredential = if (platformChanged) false else current.saveCredential,
                error = if (value.isBlank() || platform != null) null else "还没有识别到网盘分享链接",
                notice = if (loadSaved) "已加载本机加密保存的${platform?.displayName}凭证" else null,
            )
        }
        val latest = _state.value
        if (platform != null) credentialStore.rememberSession(platform, latest.cookie)
    }

    fun onCookieChange(value: String) {
        _state.update { it.copy(cookie = value, notice = null, saveCredential = false) }
        _state.value.detectedPlatform?.let { platform ->
            credentialStore.rememberSession(platform, value)
        }
    }

    fun setSaveCredential(enabled: Boolean) {
        _state.update { it.copy(saveCredential = enabled) }
    }

    fun clearSavedCredential() {
        val platform = _state.value.detectedPlatform ?: return
        credentialStore.clear(platform)
        _state.update {
            it.copy(
                cookie = "",
                credentialSaved = false,
                saveCredential = false,
                notice = "已清除本机保存的${platform.displayName}凭证",
            )
        }
    }

    fun openShare() {
        val snapshot = _state.value
        if (snapshot.input.isBlank() || snapshot.isWorking) return
        snapshot.detectedPlatform?.let { platform ->
            credentialStore.rememberSession(platform, snapshot.cookie)
        }
        if (snapshot.saveCredential && snapshot.cookie.isNotBlank()) {
            snapshot.detectedPlatform?.let { platform ->
                runCatching { credentialStore.save(platform, snapshot.cookie) }
                    .onSuccess { _state.update { it.copy(credentialSaved = true, saveCredential = false) } }
            }
        }
        viewModelScope.launch {
            _state.update { it.copy(isWorking = true, error = null, notice = null) }
            val openedResult = service.open(snapshot.input, password = null, cookie = snapshot.cookie)
            openedResult.onFailure { error ->
                _state.update { it.copy(isWorking = false, error = error.message ?: "解析失败") }
                return@launch
            }
            val opened = openedResult.getOrThrow()
            service.list(opened, opened.rootDirId, snapshot.cookie)
                .onSuccess { files ->
                    _state.update {
                        it.copy(
                            isWorking = false,
                            opened = opened,
                            currentDirId = opened.rootDirId,
                            dirStack = emptyList(),
                            files = files,
                            error = null,
                        )
                    }
                }
                .onFailure { error ->
                    _state.update { it.copy(isWorking = false, error = error.message ?: "读取分享目录失败") }
                }
        }
    }

    fun enterDirectory(file: ShareFile) {
        val snapshot = _state.value
        val opened = snapshot.opened ?: return
        if (!file.isdir || snapshot.isWorking) return
        loadDirectory(file.fid, snapshot.dirStack + (snapshot.currentDirId ?: opened.rootDirId))
    }

    fun goUp() {
        val snapshot = _state.value
        val opened = snapshot.opened ?: return
        val previous = snapshot.dirStack.lastOrNull() ?: return
        loadDirectory(previous, snapshot.dirStack.dropLast(1))
    }

    fun closeShare() {
        _state.update {
            CloudUiState(
                input = it.input,
                cookie = it.cookie,
                detectedPlatform = it.detectedPlatform,
                credentialSaved = it.credentialSaved,
                saveCredential = it.saveCredential,
            )
        }
    }

    private fun loadDirectory(dirId: String, newStack: List<String>) {
        val snapshot = _state.value
        val opened = snapshot.opened ?: return
        viewModelScope.launch {
            _state.update { it.copy(isWorking = true, error = null) }
            service.list(opened, dirId, snapshot.cookie)
                .onSuccess { files ->
                    _state.update {
                        it.copy(
                            isWorking = false,
                            currentDirId = dirId,
                            dirStack = newStack,
                            files = files,
                            notice = null,
                        )
                    }
                }
                .onFailure { error ->
                    _state.update { it.copy(isWorking = false, error = error.message ?: "读取目录失败") }
                }
        }
    }

    fun downloadApk(file: ShareFile) {
        val snapshot = _state.value
        val opened = snapshot.opened ?: return
        if (!service.isApkFile(file)) return
        if (snapshot.busyFileId != null) return
        if (opened.platform == SharePlatform.PAN123 && snapshot.cookie.isBlank()) {
            _state.update { it.copy(notice = "123 云盘当前仅支持浏览；请返回输入页填写 authorToken 后再下载 APK。") }
            return
        }
        if (opened.platform == SharePlatform.C139 && snapshot.cookie.isBlank()) {
            _state.update { it.copy(notice = "139 和彩云当前仅支持浏览；请返回输入页填写账号 Cookie 后再下载 APK。") }
            return
        }
        if (opened.platform == SharePlatform.XUNLEI) {
            _state.update { it.copy(notice = "迅雷当前仅支持匿名浏览；登录、验证码与转存取链将在后续阶段接入。") }
            return
        }
        if (opened.platform == SharePlatform.BAIDU) {
            _state.update { it.copy(notice = "百度网盘当前仅支持公共无提取码分享匿名浏览；登录转存取链将在后续阶段接入。") }
            return
        }
        credentialStore.rememberSession(opened.platform, snapshot.cookie)
        viewModelScope.launch {
            _state.update { it.copy(busyFileId = file.fid, notice = null, error = null) }
            service.resolve(opened, file, snapshot.cookie)
                .onSuccess { resolved ->
                    val result = runCatching {
                        engine.enqueue(
                            request = DownloadRequest(
                                sourceKey = "cloud:${opened.platform.name}:${file.fid}",
                                sourceKind = "cloud:${opened.platform.name}",
                                url = resolved.url,
                                displayName = resolved.fileName,
                                expectedSizeBytes = resolved.sizeBytes.takeIf { it > 0 } ?: file.fsize.takeIf { it > 0 },
                                expectedSha256Hex = null,
                                cloudReference = CloudTaskReference(
                                    platform = opened.platform.name,
                                    sourceUrl = opened.sourceUrl,
                                    password = opened.sharePassword,
                                    fileId = file.fid,
                                    fileName = file.fname,
                                    fileSizeBytes = resolved.sizeBytes.takeIf { it > 0 } ?: file.fsize.takeIf { it > 0 },
                                    parentDirId = snapshot.currentDirId ?: opened.rootDirId,
                                    resolvedFileName = resolved.fileName.trim().takeIf { it.isNotBlank() },
                                    credentialBound = snapshot.cookie.isNotBlank() &&
                                        opened.platform in setOf(
                                            SharePlatform.QUARK,
                                            SharePlatform.UC,
                                            SharePlatform.PAN123,
                                            SharePlatform.C139,
                                        ),
                                ),
                            ),
                            transientHeaders = resolved.headers,
                        )
                    }
                    _state.update {
                        it.copy(
                            busyFileId = null,
                            notice = result.fold(
                                onSuccess = { "已加入下载任务。请在“任务”页查看进度。" },
                                onFailure = { error -> "无法创建任务：${error.message ?: "未知错误"}" },
                            ),
                        )
                    }
                }
                .onFailure { error ->
                    _state.update {
                        it.copy(busyFileId = null, error = error.message ?: "获取下载直链失败")
                    }
                }
        }
    }
}
