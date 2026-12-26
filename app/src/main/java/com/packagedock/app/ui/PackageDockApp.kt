package com.packagedock.app.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.packagedock.app.ui.about.AboutScreen
import com.packagedock.app.ui.cloud.CloudScreen
import com.packagedock.app.ui.github.GitHubScreen
import com.packagedock.app.ui.github.GitHubViewModel
import com.packagedock.app.ui.github.TokenDialog

enum class MainTab(val label: String) {
    GITHUB("GitHub"),
    CLOUD("网盘"),
    TASKS("任务"),
    ABOUT("关于"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PackageDockApp(
    viewModel: GitHubViewModel = viewModel(),
    sharedText: String? = null,
    onSharedTextConsumed: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(MainTab.GITHUB) }
    var cloudDraft by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(sharedText) {
        if (!sharedText.isNullOrBlank()) {
            cloudDraft = sharedText
            tab = MainTab.CLOUD
            onSharedTextConsumed()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    val selectedRepo = state.selectedRepo
                    Text(if (selectedRepo != null && tab == MainTab.GITHUB) selectedRepo.fullName else "包坞 · ${tab.label}")
                },
                actions = {
                    if (tab == MainTab.GITHUB) {
                        IconButton(onClick = viewModel::refreshCurrent) {
                            Icon(Icons.Outlined.Refresh, contentDescription = "刷新")
                        }
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                MainTab.entries.forEach { item ->
                    NavigationBarItem(
                        selected = tab == item,
                        onClick = { tab = item },
                        icon = {
                            Icon(
                                imageVector = when (item) {
                                    MainTab.GITHUB -> Icons.Outlined.Search
                                    MainTab.CLOUD -> Icons.Outlined.CloudQueue
                                    MainTab.TASKS -> Icons.Outlined.Download
                                    MainTab.ABOUT -> Icons.Outlined.Info
                                },
                                contentDescription = item.label,
                            )
                        },
                        label = { Text(item.label) },
                    )
                }
            }
        },
    ) { innerPadding ->
        val contentModifier = Modifier.padding(innerPadding)
        when (tab) {
            MainTab.GITHUB -> androidx.compose.foundation.layout.Box(modifier = contentModifier) {
                GitHubScreen(
                    state = state,
                    onQueryChange = viewModel::onQueryChange,
                    onSearch = viewModel::search,
                    onOpenRepository = viewModel::openRepository,
                    onCloseRepository = viewModel::closeRepository,
                    onDownload = viewModel::downloadCandidate,
                    onOpenTokenDialog = viewModel::openTokenDialog,
                    onSearchHistory = viewModel::searchFromHistory,
                    onClearSearchHistory = viewModel::clearSearchHistory,
                )
            }
            MainTab.CLOUD -> androidx.compose.foundation.layout.Box(modifier = contentModifier) {
                CloudScreen(
                    initialText = cloudDraft,
                    onInitialTextConsumed = { cloudDraft = null },
                )
            }
            MainTab.TASKS -> androidx.compose.foundation.layout.Box(modifier = contentModifier) { TasksScreen() }
            MainTab.ABOUT -> androidx.compose.foundation.layout.Box(modifier = contentModifier) { AboutScreen() }
        }
    }

    if (state.showTokenDialog) {
        TokenDialog(
            tokenConfigured = state.tokenConfigured,
            onDismiss = viewModel::closeTokenDialog,
            onSave = viewModel::saveToken,
            onClear = viewModel::clearToken,
        )
    }
}



