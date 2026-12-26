package com.packagedock.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.ContextCompat
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.packagedock.app.domain.download.DownloadPhase
import com.packagedock.app.domain.download.DownloadTask
import com.packagedock.app.domain.inspect.ApkInspectionReport
import com.packagedock.app.domain.inspect.InspectionRisk
import com.packagedock.app.ui.tasks.InspectionState
import com.packagedock.app.ui.tasks.TasksViewModel
import com.packagedock.app.util.formatBytes

@Composable
fun TasksScreen(viewModel: TasksViewModel = viewModel()) {
    val tasks by viewModel.tasks.collectAsStateWithLifecycle()
    val inspection by viewModel.inspection.collectAsStateWithLifecycle()
    val installOutcome by viewModel.installOutcome.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var notificationAsked by rememberSaveable { mutableStateOf(false) }
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }
    val hasActiveTask = tasks.any {
        it.phase == DownloadPhase.QUEUED ||
            it.phase == DownloadPhase.RUNNING ||
            it.phase == DownloadPhase.VERIFYING
    }
    LaunchedEffect(hasActiveTask) {
        if (hasActiveTask &&
            !notificationAsked &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationAsked = true
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    Column(modifier = Modifier.fillMaxSize()) {
        Text(
            "下载任务",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
        )
        if (tasks.isEmpty()) {
            Text(
                "还没有下载任务。先在 GitHub 或网盘页选择一个 APK 开始下载。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(tasks, key = { it.id }) { task ->
                    TaskCard(
                        task = task,
                        onPause = { viewModel.pause(task.id) },
                        onResume = { viewModel.resume(task.id) },
                        onRetry = { viewModel.retry(task.id) },
                        onCancel = { viewModel.cancel(task.id) },
                        onDelete = { viewModel.delete(task) },
                        onInspect = { viewModel.inspect(task) },
                    )
                }
            }
        }
    }

    when (val current = inspection) {
        InspectionState.Idle -> Unit
        is InspectionState.Inspecting -> AlertDialog(
            onDismissRequest = viewModel::closeInspection,
            title = { Text("正在体检 APK") },
            text = {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator()
                    Text("正在读取包信息、签名指纹、权限与 ABI…")
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = viewModel::closeInspection) { Text("关闭") } },
        )
        is InspectionState.Error -> AlertDialog(
            onDismissRequest = viewModel::closeInspection,
            title = { Text("体检失败") },
            text = { Text(current.message) },
            confirmButton = { TextButton(onClick = viewModel::closeInspection) { Text("关闭") } },
        )
        is InspectionState.Ready -> InspectionDialog(
            report = current.report,
            installMessage = current.installMessage ?: installOutcome?.message,
            onInstall = viewModel::installCurrent,
            onDismiss = viewModel::closeInspection,
        )
    }
}

@Composable
private fun TaskCard(
    task: DownloadTask,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    onInspect: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(task.displayName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                text = buildString {
                    append(phaseLabel(task))
                    if (task.phase == DownloadPhase.RUNNING && task.bytesPerSecond > 0L) {
                        append(" · ")
                        append(formatBytes(task.bytesPerSecond))
                        append("/s")
                    }
                    if (task.phase == DownloadPhase.RUNNING && task.connectionCount > 1) {
                        append(" · ")
                        append(task.connectionCount)
                        append(" 线程")
                    }
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (task.phase == DownloadPhase.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (task.phase in setOf(DownloadPhase.QUEUED, DownloadPhase.RUNNING, DownloadPhase.PAUSED, DownloadPhase.VERIFYING)) {
                val progress = task.progress
                if (progress != null) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    "${formatBytes(task.downloadedBytes)} / ${task.totalBytes?.let(::formatBytes) ?: "未知大小"}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            task.errorMessage?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when (task.phase) {
                    DownloadPhase.QUEUED, DownloadPhase.RUNNING, DownloadPhase.VERIFYING -> {
                        OutlinedButton(onClick = onPause) { Text("暂停") }
                        OutlinedButton(onClick = onCancel) { Text("取消") }
                    }
                    DownloadPhase.PAUSED -> {
                        Button(onClick = onResume) { Text("继续") }
                        OutlinedButton(onClick = onCancel) { Text("取消") }
                    }
                    DownloadPhase.FAILED -> {
                        Button(onClick = onRetry) { Text("重试") }
                        OutlinedButton(onClick = onDelete) { Text("删除") }
                    }
                    DownloadPhase.CANCELED -> OutlinedButton(onClick = onDelete) { Text("删除") }
                    DownloadPhase.COMPLETED -> {
                        Button(onClick = onInspect) { Text("校验体检与安装") }
                        OutlinedButton(onClick = onDelete) { Text("删除") }
                    }
                }
            }
        }
    }
}

@Composable
private fun InspectionDialog(
    report: ApkInspectionReport,
    installMessage: String?,
    onInstall: () -> Unit,
    onDismiss: () -> Unit,
) {
    val riskLabel = when (report.risk) {
        InspectionRisk.NO_OBVIOUS_RISK -> "未发现明显风险"
        InspectionRisk.NEEDS_ATTENTION -> "需注意"
        InspectionRisk.NOT_RECOMMENDED -> "不建议安装"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("APK 体检") },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("结论：$riskLabel", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text("风险提示只陈述事实，不代表绝对安全。\n")
                InfoLine("包名", report.packageName ?: "无法解析")
                InfoLine("版本", listOfNotNull(report.versionName, report.versionCode?.let { "($it)" }).joinToString(" ").ifBlank { "未知" })
                InfoLine("minSdk / targetSdk", "${report.minSdk ?: "?"} / ${report.targetSdk ?: "?"}")
                InfoLine("ABI", report.abis.joinToString().ifBlank { "无原生库" })
                InfoLine("文件大小", formatBytes(report.fileSizeBytes))
                InfoLine("本地 SHA-256", report.localSha256)
                InfoLine("上游摘要", when (report.hashMatchesUpstream) { true -> "一致"; false -> "不一致"; null -> "未提供" })
                InfoLine("签名证书 SHA-256", report.signerSha256 ?: "无法读取；安装时仍由系统校验")
                InfoLine("权限", if (report.permissions.isEmpty()) "未声明权限" else "${report.permissions.size} 项（危险权限 ${report.dangerousPermissions.size} 项）")
                report.dangerousPermissions.takeIf { it.isNotEmpty() }?.let { InfoLine("危险权限", it.joinToString()) }
                report.permissions.takeIf { it.isNotEmpty() }?.let { InfoLine("权限列表", it.joinToString()) }
                report.blockers.forEach { Text("阻断：$it", color = MaterialTheme.colorScheme.error) }
                report.warnings.forEach { Text("提示：$it") }
                report.facts.forEach { Text("事实：$it", style = MaterialTheme.typography.bodySmall) }
                installMessage?.let {
                    Text("\n$it", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            Button(onClick = onInstall, enabled = report.canInstall) { Text("调用系统安装器") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

@Composable
private fun InfoLine(label: String, value: String) {
    Text("$label：$value", style = MaterialTheme.typography.bodySmall)
}

private fun phaseLabel(task: DownloadTask): String = when (task.phase) {
    DownloadPhase.QUEUED -> "排队中"
    DownloadPhase.RUNNING -> "下载中"
    DownloadPhase.PAUSED -> "已暂停"
    DownloadPhase.VERIFYING -> "正在合并并校验 SHA-256"
    DownloadPhase.COMPLETED -> "已完成"
    DownloadPhase.FAILED -> "下载失败"
    DownloadPhase.CANCELED -> "已取消"
}
