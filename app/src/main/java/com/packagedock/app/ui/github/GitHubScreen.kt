package com.packagedock.app.ui.github

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.packagedock.app.domain.model.ApkAssetCandidate
import com.packagedock.app.domain.model.AppError
import com.packagedock.app.domain.model.AssetCompatibility
import com.packagedock.app.domain.model.RepositorySummary
import com.packagedock.app.util.formatBytes

@Composable
fun GitHubScreen(
    state: GitHubUiState,
    onQueryChange: (String) -> Unit,
    onSearch: (Boolean) -> Unit,
    onOpenRepository: (RepositorySummary) -> Unit,
    onCloseRepository: () -> Unit,
    onDownload: (ApkAssetCandidate) -> Unit,
    onOpenTokenDialog: () -> Unit,
    onSearchHistory: (String) -> Unit = {},
    onClearSearchHistory: () -> Unit = {},
) {
    val selected = state.selectedRepo
    if (selected == null) {
        SearchContent(
            state = state,
            onQueryChange = onQueryChange,
            onSearch = onSearch,
            onOpenRepository = onOpenRepository,
            onOpenTokenDialog = onOpenTokenDialog,
            onSearchHistory = onSearchHistory,
            onClearSearchHistory = onClearSearchHistory,
        )
    } else {
        RepositoryContent(
            state = state,
            onBack = onCloseRepository,
            onRetry = { onSearch(false) },
            onDownload = onDownload,
        )
    }
}

@Composable
private fun SearchContent(
    state: GitHubUiState,
    onQueryChange: (String) -> Unit,
    onSearch: (Boolean) -> Unit,
    onOpenRepository: (RepositorySummary) -> Unit,
    onOpenTokenDialog: () -> Unit,
    onSearchHistory: (String) -> Unit,
    onClearSearchHistory: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        OutlinedTextField(
            value = state.query,
            onValueChange = onQueryChange,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            singleLine = true,
            label = { Text("搜索 GitHub 仓库") },
            placeholder = { Text("例如：KeePassDX、Termux") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onSearch(false) }),
            trailingIcon = {
                if (state.isSearching) {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
                } else {
                    IconButton(onClick = { onSearch(false) }) {
                        Icon(Icons.Outlined.Search, contentDescription = "搜索")
                    }
                }
            },
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = if (state.tokenConfigured) "已启用 GitHub Token" else "匿名访问；可配置 Token 提高限额",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onOpenTokenDialog) {
                Icon(Icons.Outlined.Key, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.size(6.dp))
                Text(if (state.tokenConfigured) "Token 设置" else "配置 Token")
            }
        }

        if (state.searchHistory.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "最近搜索",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onClearSearchHistory) { Text("清空") }
            }
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(state.searchHistory) { query ->
                    AssistChip(
                        onClick = { onSearchHistory(query) },
                        label = { Text(query) },
                    )
                }
            }
        }

        if (state.fromCache && state.repositories.isNotEmpty()) {
            Text(
                text = "当前显示 10 分钟内的本地缓存；下拉刷新按钮可重新请求。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }

        when {
            state.searchError != null -> ErrorPanel(
                error = state.searchError,
                onRetry = { onSearch(true) },
                modifier = Modifier.padding(16.dp),
            )
            state.hasSearched && state.repositories.isEmpty() && !state.isSearching -> EmptyPanel(
                title = "没有找到仓库",
                detail = "换一个应用名或仓库关键词再试。",
            )
            !state.hasSearched && !state.isSearching -> EmptyPanel(
                title = "从 GitHub Release 找安装包",
                detail = "先搜索仓库，再查看最新 Release 中的 APK 资产。下载前提示仅基于文件名，下载后会做权威体检。",
            )
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(state.repositories, key = { it.id }) { repo ->
                    RepositoryCard(repo = repo, onClick = { onOpenRepository(repo) })
                }
            }
        }
    }
}

@Composable
private fun RepositoryCard(repo: RepositorySummary, onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(repo.fullName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            repo.description?.takeIf { it.isNotBlank() }?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.StarOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.size(3.dp))
                    Text(repo.stars.toString(), style = MaterialTheme.typography.bodySmall)
                }
                Text("更新 ${repo.displayDate}", style = MaterialTheme.typography.bodySmall)
                repo.licenseName?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

@Composable
private fun RepositoryContent(
    state: GitHubUiState,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onDownload: (ApkAssetCandidate) -> Unit,
) {
    val repo = state.selectedRepo ?: return
    val uriHandler = LocalUriHandler.current
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                }
                Column {
                    Text(repo.fullName, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text("${repo.stars} stars · 更新 ${repo.displayDate}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        repo.description?.takeIf { it.isNotBlank() }?.let { description ->
            item { Text(description, style = MaterialTheme.typography.bodyMedium) }
        }
        item { HorizontalDivider() }

        when {
            state.isLoadingRelease -> item {
                Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            state.releaseError != null -> item {
                ErrorPanel(error = state.releaseError, onRetry = onRetry)
            }
            state.release != null && state.selection != null -> {
                val release = state.release
                val selection = state.selection
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("最新 Release", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Text(release.displayName, style = MaterialTheme.typography.titleMedium)
                        Text("Tag ${release.tagName} · 发布 ${release.displayDate}", style = MaterialTheme.typography.bodySmall)
                        if (state.releaseFromCache) {
                            Text("来自 10 分钟内的本地缓存", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TextButton(onClick = { uriHandler.openUri(release.htmlUrl) }) { Text("打开来源页面") }
                    }
                }
                state.downloadNotice?.let { notice ->
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(notice, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium) }
                    }
                }
                if (selection.candidates.isEmpty()) {
                    item {
                        EmptyPanel(
                            title = "这个 Release 没有 APK",
                            detail = "已排除 ${selection.excluded.size} 个非 APK 资产（源码包、校验文件等）。",
                        )
                    }
                } else {
                    item {
                        Text("APK 候选", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            "按文件名给出下载前提示，不代表安装兼容性已确认。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (selection.eligibleCount > 1) {
                            Text(
                                "此 Release 有 ${selection.eligibleCount} 个可用 APK 候选，请按 ABI / 包类型选择；MVP 不支持 split 合并安装。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (selection.splitCount > 0) {
                            Text(
                                "发现 ${selection.splitCount} 个 split 组件，已标记为不支持下载。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        if (selection.duplicates.isNotEmpty()) {
                            Text(
                                "已忽略 ${selection.duplicates.size} 个重复资产（同名、同大小、同摘要）。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    items(selection.candidates, key = { it.asset.id }) { candidate ->
                        CandidateCard(
                            candidate = candidate,
                            enqueueing = state.enqueueingAssetId == candidate.asset.id,
                            onDownload = { onDownload(candidate) },
                        )
                    }
                    if (selection.excluded.isNotEmpty()) {
                        item {
                            Text(
                                "已排除 ${selection.excluded.size} 个非 APK 资产：${selection.excluded.take(3).joinToString { it.name }}${if (selection.excluded.size > 3) " 等" else ""}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CandidateCard(
    candidate: ApkAssetCandidate,
    enqueueing: Boolean,
    onDownload: () -> Unit,
) {
    val label = when (candidate.compatibility) {
        AssetCompatibility.PREFERRED_ARM64 -> "优先：arm64"
        AssetCompatibility.PREFERRED_UNIVERSAL -> "优先：universal"
        AssetCompatibility.COMPATIBLE_32BIT -> "可能适配"
        AssetCompatibility.UNKNOWN -> "兼容性未知"
        AssetCompatibility.LIKELY_INCOMPATIBLE -> "可能不适配"
        AssetCompatibility.UNSUPPORTED_SPLIT -> "不支持 split"
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = candidate.asset.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                AssistChip(onClick = {}, label = { Text(label) })
            }
            Text(
                "${formatBytes(candidate.asset.size)} · 更新 ${candidate.asset.displayUpdatedDate} · ${candidate.reason}",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = when {
                    candidate.asset.digest != null -> "GitHub 已提供 SHA-256 摘要：${candidate.asset.digest}"
                    else -> "GitHub 未提供资产摘要；下载后只能记录本地指纹，不能证明来源一致"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(
                onClick = onDownload,
                enabled = !enqueueing && candidate.compatibility != AssetCompatibility.UNSUPPORTED_SPLIT,
            ) {
                Text(
                    when {
                        enqueueing -> "正在创建任务…"
                        candidate.compatibility == AssetCompatibility.UNSUPPORTED_SPLIT -> "MVP 暂不支持 split"
                        else -> "下载此 APK"
                    }
                )
            }
        }
    }
}

@Composable
private fun ErrorPanel(error: AppError, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(error.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(error.detail, style = MaterialTheme.typography.bodyMedium)
            error.retryAfterSeconds?.let { Text("建议等待约 $it 秒后重试。", style = MaterialTheme.typography.bodySmall) }
            TextButton(onClick = onRetry) { Text("重试") }
        }
    }
}

@Composable
private fun EmptyPanel(title: String, detail: String) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 44.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun TokenDialog(
    tokenConfigured: Boolean,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    onClear: () -> Unit,
) {
    var token by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("GitHub Token") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Token 仅用于 GitHub API，通过 Android Keystore 加密后保存在本机，不写入日志。建议使用只读、最小权限的 fine-grained token。",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("粘贴 Token（不会回显）") },
                    visualTransformation = PasswordVisualTransformation(),
                )
                if (tokenConfigured) {
                    Text("当前已经保存了一个 Token。输入新 Token 会替换它。", style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(token) },
                enabled = token.isNotBlank(),
            ) { Text("保存") }
        },
        dismissButton = {
            Row {
                if (tokenConfigured) {
                    TextButton(onClick = onClear) { Text("清除") }
                }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        },
    )
}


