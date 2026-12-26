package com.packagedock.app.data.github

import com.packagedock.app.domain.model.AppError
import com.packagedock.app.domain.model.AppErrorKind
import com.packagedock.app.domain.model.ReleaseSummary
import com.packagedock.app.domain.model.RepositorySummary
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

interface GitHubService {
    suspend fun searchRepositories(query: String, token: String?, page: Int = 1): List<RepositorySummary>
    suspend fun getLatestRelease(owner: String, repo: String, token: String?): ReleaseSummary
}

class GitHubRequestException(val error: AppError) : Exception(error.title)

class NetworkGitHubService(
    private val client: OkHttpClient = OkHttpClient.Builder().build(),
    private val baseUrl: HttpUrl = DEFAULT_BASE_URL,
) : GitHubService {
    override suspend fun searchRepositories(query: String, token: String?, page: Int): List<RepositorySummary> {
        val url = baseUrl.newBuilder()
            .addPathSegment("search")
            .addPathSegment("repositories")
            .addQueryParameter("q", query)
            .addQueryParameter("per_page", "20")
            .addQueryParameter("page", page.coerceAtLeast(1).toString())
            .build()
        return GitHubJson.parseRepositories(execute(url, token))
    }

    override suspend fun getLatestRelease(owner: String, repo: String, token: String?): ReleaseSummary {
        val url = baseUrl.newBuilder()
            .addPathSegment("repos")
            .addPathSegment(owner)
            .addPathSegment(repo)
            .addPathSegment("releases")
            .addPathSegment("latest")
            .build()
        return GitHubJson.parseRelease(execute(url, token))
    }

    private fun execute(url: HttpUrl, token: String?): JSONObject {
        val requestBuilder = Request.Builder()
            .url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "PackageDock/0.1")
        if (!token.isNullOrBlank()) {
            requestBuilder.header("Authorization", "Bearer ${token.trim()}")
        }

        val response = try {
            client.newCall(requestBuilder.build()).execute()
        } catch (error: UnknownHostException) {
            throw GitHubRequestException(
                AppError(AppErrorKind.OFFLINE, "网络不可用", "无法连接 GitHub，请检查网络后重试。")
            )
        } catch (error: SocketTimeoutException) {
            throw GitHubRequestException(
                AppError(AppErrorKind.OFFLINE, "连接超时", "GitHub 响应较慢，请稍后重试。")
            )
        } catch (error: IOException) {
            throw GitHubRequestException(
                AppError(AppErrorKind.OFFLINE, "网络请求失败", "请检查网络连接后重试。")
            )
        }

        response.use {
            val bodyText = it.body?.string().orEmpty()
            if (!it.isSuccessful) {
                throw GitHubRequestException(mapHttpError(it.code, it.header("Retry-After"), it.header("X-RateLimit-Remaining"), bodyText))
            }
            if (it.code == 404 || bodyText.isBlank()) {
                throw GitHubRequestException(AppError(AppErrorKind.NO_RELEASE, "没有可用 Release", "该仓库尚未发布正式 Release。"))
            }
            return try {
                JSONObject(bodyText)
            } catch (error: Exception) {
                throw GitHubRequestException(
                    AppError(AppErrorKind.INVALID_RESPONSE, "响应无法解析", "GitHub 返回了无法识别的数据。")
                )
            }
        }
    }

    private fun mapHttpError(status: Int, retryAfter: String?, remaining: String?, body: String): AppError {
        val bodyMessage = runCatching { JSONObject(body).optString("message") }.getOrDefault("")
        val seconds = retryAfter?.toLongOrNull()
        return when {
            status == 401 -> AppError(
                AppErrorKind.UNAUTHORIZED,
                "Token 无效或已过期",
                "请在设置中清除或更换 GitHub Token；清除后仍可匿名使用。",
            )
            status == 403 || status == 429 -> {
                val limited = status == 429 || remaining == "0" || seconds != null || bodyMessage.contains("rate limit", ignoreCase = true)
                if (limited) {
                    AppError(
                        AppErrorKind.RATE_LIMITED,
                        "GitHub 请求已达限额",
                        "可配置个人 Token 提高额度，或稍后重试。",
                        retryAfterSeconds = seconds,
                    )
                } else {
                    AppError(AppErrorKind.UNAUTHORIZED, "GitHub 拒绝了请求", "请检查 Token 权限后重试。")
                }
            }
            status == 404 -> AppError(
                AppErrorKind.NO_RELEASE,
                "没有可用 Release",
                "该仓库尚未发布正式 Release，或仓库已不可访问。",
            )
            status >= 500 -> AppError(
                AppErrorKind.SERVER,
                "GitHub 服务暂时不可用",
                "这是 GitHub 侧错误，请稍后重试。",
            )
            else -> AppError(AppErrorKind.INVALID_RESPONSE, "请求失败（$status）", bodyMessage.ifBlank { "GitHub 返回了异常响应。" })
        }
    }

    companion object {
        val DEFAULT_BASE_URL: HttpUrl = "https://api.github.com/".toHttpUrl()
    }
}
