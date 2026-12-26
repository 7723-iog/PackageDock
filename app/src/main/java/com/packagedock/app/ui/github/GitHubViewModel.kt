package com.packagedock.app.ui.github

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.packagedock.app.PackageDockApplication
import com.packagedock.app.data.github.GitHubRepository
import com.packagedock.app.data.settings.SearchHistoryStore
import com.packagedock.app.domain.ApkAssetSelector
import com.packagedock.app.domain.download.DownloadRequest
import com.packagedock.app.domain.model.ApkAssetCandidate
import com.packagedock.app.domain.model.AppError
import com.packagedock.app.domain.model.AssetCompatibility
import com.packagedock.app.domain.model.AppResult
import com.packagedock.app.domain.model.AssetSelection
import com.packagedock.app.domain.model.ReleaseSummary
import com.packagedock.app.domain.model.RepositorySummary
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class GitHubUiState(
    val query: String = "",
    val isSearching: Boolean = false,
    val repositories: List<RepositorySummary> = emptyList(),
    val hasSearched: Boolean = false,
    val fromCache: Boolean = false,
    val searchError: AppError? = null,
    val selectedRepo: RepositorySummary? = null,
    val isLoadingRelease: Boolean = false,
    val release: ReleaseSummary? = null,
    val selection: AssetSelection? = null,
    val releaseFromCache: Boolean = false,
    val releaseError: AppError? = null,
    val tokenConfigured: Boolean = false,
    val searchHistory: List<String> = emptyList(),
    val showTokenDialog: Boolean = false,
    val enqueueingAssetId: Long? = null,
    val downloadNotice: String? = null,
)

class GitHubViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = GitHubRepository(application)
    private val searchHistoryStore = SearchHistoryStore(application)
    private val downloadEngine = (application as PackageDockApplication).downloadEngine
    private val deviceAbis: List<String> = Build.SUPPORTED_ABIS.toList()

    private val _state = MutableStateFlow(
        GitHubUiState(
            tokenConfigured = repository.hasToken(),
            searchHistory = searchHistoryStore.load(),
        ),
    )
    val state: StateFlow<GitHubUiState> = _state.asStateFlow()

    private var searchJob: Job? = null
    private var releaseJob: Job? = null

    fun onQueryChange(value: String) {
        _state.update { it.copy(query = value, searchError = null) }
    }

    fun search(forceRefresh: Boolean = false) {
        val query = _state.value.query.trim()
        if (query.isEmpty()) {
            _state.update { it.copy(searchError = AppError(com.packagedock.app.domain.model.AppErrorKind.INVALID_RESPONSE, "请输入关键词", "例如应用名、仓库名或包名。")) }
            return
        }
        _state.update { it.copy(searchHistory = searchHistoryStore.add(query)) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    isSearching = true,
                    searchError = null,
                    selectedRepo = null,
                    release = null,
                    selection = null,
                    releaseError = null,
                )
            }
            when (val result = repository.search(query, forceRefresh)) {
                is AppResult.Success -> _state.update {
                    it.copy(
                        isSearching = false,
                        repositories = result.value,
                        hasSearched = true,
                        fromCache = result.fromCache,
                    )
                }
                is AppResult.Failure -> _state.update {
                    it.copy(isSearching = false, hasSearched = true, searchError = result.error)
                }
            }
        }
    }

    fun searchFromHistory(query: String) {
        if (query.isBlank()) return
        _state.update { it.copy(query = query) }
        search()
    }

    fun clearSearchHistory() {
        _state.update { it.copy(searchHistory = searchHistoryStore.clear()) }
    }

    fun openRepository(repo: RepositorySummary) {
        _state.update {
            it.copy(
                selectedRepo = repo,
                release = null,
                selection = null,
                releaseError = null,
            )
        }
        loadRelease(repo, forceRefresh = false)
    }

    fun closeRepository() {
        releaseJob?.cancel()
        _state.update {
            it.copy(
                selectedRepo = null,
                isLoadingRelease = false,
                release = null,
                selection = null,
                releaseError = null,
            )
        }
    }

    fun refreshCurrent() {
        val repo = _state.value.selectedRepo
        if (repo != null) {
            loadRelease(repo, forceRefresh = true)
        } else {
            search(forceRefresh = true)
        }
    }

    private fun loadRelease(repo: RepositorySummary, forceRefresh: Boolean) {
        releaseJob?.cancel()
        releaseJob = viewModelScope.launch {
            _state.update { it.copy(isLoadingRelease = true, releaseError = null) }
            when (val result = repository.latestRelease(repo, forceRefresh)) {
                is AppResult.Success -> _state.update {
                    it.copy(
                        isLoadingRelease = false,
                        release = result.value,
                        selection = ApkAssetSelector.select(result.value.assets, deviceAbis),
                        releaseFromCache = result.fromCache,
                    )
                }
                is AppResult.Failure -> _state.update {
                    it.copy(isLoadingRelease = false, releaseError = result.error)
                }
            }
        }
    }


    fun downloadCandidate(candidate: ApkAssetCandidate) {
        if (candidate.compatibility == AssetCompatibility.UNSUPPORTED_SPLIT) return
        if (_state.value.enqueueingAssetId != null) return
        val asset = candidate.asset
        viewModelScope.launch {
            _state.update { it.copy(enqueueingAssetId = asset.id, downloadNotice = null) }
            val result = runCatching {
                val useApiAssetEndpoint = asset.downloadUrl.isNotBlank()
                val headers = buildMap {
                    if (useApiAssetEndpoint) put("Accept", "application/octet-stream")
                    repository.token()?.takeIf { it.isNotBlank() }?.let { token ->
                        put("Authorization", "Bearer ${token.trim()}")
                    }
                }
                downloadEngine.enqueue(
                    request = DownloadRequest(
                        sourceKey = "github:${asset.id}",
                        sourceKind = "github",
                        url = if (useApiAssetEndpoint) asset.downloadUrl else asset.browserDownloadUrl,
                        displayName = asset.name,
                        expectedSizeBytes = asset.size.takeIf { it > 0 },
                        expectedSha256Hex = asset.digest,
                    ),
                    transientHeaders = headers,
                )
            }
            _state.update {
                it.copy(
                    enqueueingAssetId = null,
                    downloadNotice = result.fold(
                        onSuccess = { "已加入下载任务。请到“任务”页查看进度。" },
                        onFailure = { error -> "无法创建任务：${error.message ?: "未知错误"}" },
                    ),
                )
            }
        }
    }
    fun openTokenDialog() {
        _state.update { it.copy(showTokenDialog = true) }
    }

    fun closeTokenDialog() {
        _state.update { it.copy(showTokenDialog = false) }
    }

    fun saveToken(token: String) {
        repository.saveToken(token)
        _state.update { it.copy(tokenConfigured = repository.hasToken(), showTokenDialog = false) }
    }

    fun clearToken() {
        repository.clearToken()
        _state.update { it.copy(tokenConfigured = false, showTokenDialog = false) }
    }
}

