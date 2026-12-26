package com.packagedock.app.ui.cloud

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.packagedock.app.util.formatBytes
import com.yunx.app.data.network.SharePlatform
import com.yunx.app.data.network.model.ShareFile

@Composable
fun CloudScreen(
    viewModel: CloudViewModel = viewModel(),
    initialText: String? = null,
    onInitialTextConsumed: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(initialText) {
        if (!initialText.isNullOrBlank()) {
            viewModel.onInputChange(initialText)
            onInitialTextConsumed()
        }
    }
    if (state.opened == null) {
        CloudInput(
            state = state,
            onInputChange = viewModel::onInputChange,
            onCookieChange = viewModel::onCookieChange,
            onSaveCredentialChange = viewModel::setSaveCredential,
            onClearSavedCredential = viewModel::clearSavedCredential,
            onOpen = viewModel::openShare,
        )
    } else {
        CloudBrowser(
            state = state,
            onBackToInput = viewModel::closeShare,
            onUp = viewModel::goUp,
            onDirectory = viewModel::enterDirectory,
            onDownload = viewModel::downloadApk,
        )
    }
}

@Composable
private fun CloudInput(
    state: CloudUiState,
    onInputChange: (String) -> Unit,
    onCookieChange: (String) -> Unit,
    onSaveCredentialChange: (Boolean) -> Unit,
    onClearSavedCredential: () -> Unit,
    onOpen: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("网盘分享解析", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Text(
            "粘贴夸克、UC、蓝奏云、蓝奏优享、光鸭、123 云盘或 139 和彩云、115 网盘、迅雷或百度网盘分享文案，应用会尝试识别链接和提取码。当前先接入游客解析；可选填 Cookie 使用现有登录态，Cookie 只保留在本次页面内存中。",
            style = MaterialTheme.typography.bodyMedium,
        )
        OutlinedTextField(
            value = state.input,
            onValueChange = onInputChange,
            modifier = Modifier.fillMaxWidth(),
            minLines = 3,
            maxLines = 6,
            label = { Text("分享链接或整段分享文案") },
            supportingText = {
                val platform = state.detectedPlatform
                val label = when (platform) {
                    null -> "支持夸克 / UC / 蓝奏云 / 蓝奏优享 / 光鸭 / 123 云盘 / 139 和彩云 / 115 网盘 / 迅雷 / 百度网盘（公共无提取码分享）"
                    SharePlatform.QUARK, SharePlatform.UC, SharePlatform.LANZOU, SharePlatform.ILANZOU, SharePlatform.GUANGYA, SharePlatform.PAN123, SharePlatform.C139, SharePlatform.PAN115, SharePlatform.XUNLEI, SharePlatform.BAIDU -> "已识别：${platform.displayName}"
                    else -> "已识别：${platform.displayName}（当前版本尚未接入）"
                }
                Text(label)
            },
        )
        OutlinedTextField(
            value = state.cookie,
            onValueChange = onCookieChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("可选 Cookie / Token（123 authorToken、139 Cookie；默认仅内存）") },
            visualTransformation = PasswordVisualTransformation(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = state.saveCredential || state.credentialSaved,
                onCheckedChange = onSaveCredentialChange,
                enabled = !state.credentialSaved && state.cookie.isNotBlank() && state.detectedPlatform != null && state.detectedPlatform != SharePlatform.GITHUB,
            )
            Text(
                text = if (state.credentialSaved) "本机已有加密凭证（Android Keystore）" else "加密保存到本机（可选，Android Keystore）",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            if (state.credentialSaved) {
                TextButton(onClick = onClearSavedCredential) { Text("清除") }
            }
        }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        Button(onClick = onOpen, enabled = !state.isWorking && state.input.isNotBlank()) {
            if (state.isWorking) {
                CircularProgressIndicator(modifier = Modifier.padding(end = 8.dp))
                Text("正在解析…")
            } else Text("解析并浏览文件")
        }
        Text(
            "当前只把网盘中的普通 APK 文件送入下载任务；split 组件、压缩包和其他文件仅展示，不提供下载入口。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun CloudBrowser(
    state: CloudUiState,
    onBackToInput: () -> Unit,
    onUp: () -> Unit,
    onDirectory: (ShareFile) -> Unit,
    onDownload: (ShareFile) -> Unit,
) {
    val opened = state.opened ?: return
    Column(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBackToInput) { Text("返回输入") }
                if (state.dirStack.isNotEmpty()) {
                    TextButton(onClick = onUp, enabled = !state.isWorking) { Text("上一级") }
                }
            }
            Text(opened.session.title.ifBlank { "未命名分享" }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Text(
                text = when {
                    opened.platform == SharePlatform.PAN123 && state.cookie.isBlank() -> "123 云盘 · 可匿名浏览；下载需返回填写 authorToken"
                    opened.platform == SharePlatform.C139 && state.cookie.isBlank() -> "139 和彩云 · 可匿名浏览；下载需返回填写账号 Cookie"
                    opened.platform == SharePlatform.PAN115 -> "115 网盘 · 匿名浏览与小文件网页直链；大文件登录转存稍后接入"
                    opened.platform == SharePlatform.XUNLEI -> "迅雷 · 当前仅支持匿名浏览；登录转存取链稍后接入"
                    opened.platform == SharePlatform.BAIDU -> "百度网盘 · 仅支持公共无提取码分享匿名浏览；下载稍后接入"
                    else -> "${opened.platform.displayName} · 仅 APK 可下载"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        state.error?.let {
            Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        }
        state.notice?.let {
            Card(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) { Text(it, modifier = Modifier.padding(12.dp)) }
        }
        if (state.isWorking) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator()
                Text("正在读取分享目录…")
            }
        } else if (state.files.isEmpty()) {
            Text("这个目录是空的。", modifier = Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                items(state.files, key = { it.fid }) { file ->
                    CloudFileCard(
                        file = file,
                        busy = state.busyFileId == file.fid,
                        onClick = { if (file.isdir) onDirectory(file) else onDownload(file) },
                    )
                }
            }
        }
    }
}

@Composable
private fun CloudFileCard(file: ShareFile, busy: Boolean, onClick: () -> Unit) {
    val isApk = !file.isdir && file.fname.lowercase().endsWith(".apk") && !file.fname.lowercase().contains("split")
    val enabled = file.isdir || isApk
    Card(
        modifier = Modifier.fillMaxWidth().then(if (enabled) Modifier.clickable(onClick = onClick) else Modifier),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = file.fname,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = when {
                        file.isdir -> "文件夹 · 点击进入"
                        isApk -> "${formatBytes(file.fsize)} · APK，可下载"
                        file.fname.lowercase().contains("split") -> "split 组件，MVP 暂不支持"
                        else -> "${formatBytes(file.fsize)} · 非 APK，不提供下载"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (busy) CircularProgressIndicator(modifier = Modifier.padding(8.dp))
            else if (isApk) OutlinedButton(onClick = onClick) { Text("下载") }
        }
    }
}
