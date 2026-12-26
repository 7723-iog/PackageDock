package com.packagedock.app.data.github

import android.content.Context
import com.packagedock.app.data.settings.TokenStore
import com.packagedock.app.domain.model.AppError
import com.packagedock.app.domain.model.AppErrorKind
import com.packagedock.app.domain.model.AppResult
import com.packagedock.app.domain.model.ReleaseSummary
import com.packagedock.app.domain.model.RepositorySummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class GitHubRepository(
    private val service: GitHubService,
    private val tokenStore: TokenStore,
    private val cache: GitHubCache,
) {
    constructor(context: Context) : this(
        service = NetworkGitHubService(),
        tokenStore = TokenStore(context),
        cache = GitHubCache(context),
    )

    fun hasToken(): Boolean = tokenStore.hasToken()

    fun token(): String? = tokenStore.getToken()

    fun saveToken(token: String) = tokenStore.saveToken(token)

    fun clearToken() = tokenStore.clear()

    suspend fun search(query: String, forceRefresh: Boolean = false): AppResult<List<RepositorySummary>> {
        val normalized = query.trim()
        if (normalized.isEmpty()) {
            return AppResult.Success(emptyList())
        }
        if (!forceRefresh) {
            cache.getRepositories(normalized)?.let { return AppResult.Success(it, fromCache = true) }
        }
        return when (val result = request { service.searchRepositories(normalized, tokenStore.getToken()) }) {
            is AppResult.Success -> {
                cache.putRepositories(normalized, result.value)
                result
            }
            is AppResult.Failure -> result
        }
    }

    suspend fun latestRelease(repo: RepositorySummary, forceRefresh: Boolean = false): AppResult<ReleaseSummary> {
        if (!forceRefresh) {
            cache.getRelease(repo.owner, repo.name)?.let { return AppResult.Success(it, fromCache = true) }
        }
        return when (val result = request { service.getLatestRelease(repo.owner, repo.name, tokenStore.getToken()) }) {
            is AppResult.Success -> {
                cache.putRelease(repo.owner, repo.name, result.value)
                result
            }
            is AppResult.Failure -> result
        }
    }

    private suspend fun <T> request(block: suspend () -> T): AppResult<T> = withContext(Dispatchers.IO) {
        try {
            AppResult.Success(block())
        } catch (error: GitHubRequestException) {
            AppResult.Failure(error.error)
        } catch (error: Exception) {
            AppResult.Failure(
                AppError(
                    AppErrorKind.INVALID_RESPONSE,
                    "请求没有完成",
                    "发生了未预期的错误，请稍后重试。",
                )
            )
        }
    }
}
