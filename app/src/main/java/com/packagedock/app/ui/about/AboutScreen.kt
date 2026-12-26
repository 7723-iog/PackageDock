package com.packagedock.app.ui.about

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.packagedock.app.BuildConfig

@Composable
fun AboutScreen() {
    val uriHandler = LocalUriHandler.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "包坞 PackageDock",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = "版本 ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）",
            style = MaterialTheme.typography.bodyMedium,
        )

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("开源与许可证", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "本项目采用 GNU Affero General Public License v3.0-or-later。下载核心与网盘解析改编自 YunX，遵循相同许可证。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = "上游 YunX：https://github.com/CYQawa/YunX",
                    style = MaterialTheme.typography.bodySmall,
                )
                TextButton(onClick = { uriHandler.openUri("https://github.com/CYQawa/YunX") }) {
                    Text("打开 YunX 仓库")
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("项目与发布", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "源码、测试报告、隐私说明和 Release APK 均在 GitHub 仓库中维护。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { uriHandler.openUri("https://github.com/7723-iog/PackageDock") }) {
                        Text("GitHub 仓库")
                    }
                    TextButton(onClick = { uriHandler.openUri("https://github.com/7723-iog/PackageDock/releases/tag/v0.2.0") }) {
                        Text("v0.2.0 Release")
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("隐私与安全", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "GitHub Token 与网盘凭证默认仅保存在内存；显式保存时使用 Android Keystore AES-GCM 加密。日志不输出 Token、Cookie 或完整本地路径。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                TextButton(onClick = { uriHandler.openUri("https://github.com/7723-iog/PackageDock/blob/master/docs/PRIVACY.md") }) {
                    Text("查看隐私说明")
                }
            }
        }
    }
}