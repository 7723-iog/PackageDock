package com.packagedock.app.data.github

import android.content.Context
import com.packagedock.app.domain.model.ReleaseSummary
import com.packagedock.app.domain.model.RepositorySummary
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class GitHubCache(context: Context, private val nowMillis: () -> Long = System::currentTimeMillis) {
    private val prefs = context.applicationContext.getSharedPreferences("github_cache", Context.MODE_PRIVATE)

    fun getRepositories(query: String): List<RepositorySummary>? = get(key("repos", normalize(query)))?.let { payload ->
        runCatching { GitHubJson.parseRepositories(JSONObject(payload)) }.getOrNull()
    }

    fun putRepositories(query: String, value: List<RepositorySummary>) {
        put(key("repos", normalize(query)), GitHubJson.repositoriesToJson(value))
    }

    fun getRelease(owner: String, repo: String): ReleaseSummary? = get(key("release", "${owner.lowercase()}/${repo.lowercase()}"))?.let { payload ->
        runCatching { GitHubJson.parseRelease(JSONObject(payload)) }.getOrNull()
    }

    fun putRelease(owner: String, repo: String, value: ReleaseSummary) {
        put(key("release", "${owner.lowercase()}/${repo.lowercase()}"), GitHubJson.releaseToJson(value))
    }

    private fun get(storageKey: String): String? {
        val raw = prefs.getString(storageKey, null) ?: return null
        val envelope = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val savedAt = envelope.optLong("savedAt", 0L)
        if (nowMillis() - savedAt > CACHE_TTL_MS) {
            prefs.edit().remove(storageKey).apply()
            return null
        }
        return envelope.optString("payload").takeIf { it.isNotBlank() }
    }

    private fun put(storageKey: String, payload: String) {
        val envelope = JSONObject().put("savedAt", nowMillis()).put("payload", payload)
        prefs.edit().putString(storageKey, envelope.toString()).apply()
    }

    private fun normalize(query: String): String = query.trim().lowercase().replace(Regex("\\s+"), " ")

    private fun key(prefix: String, value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return "${prefix}_${digest.joinToString("") { "%02x".format(it) }}"
    }

    private companion object {
        val CACHE_TTL_MS: Long = TimeUnit.MINUTES.toMillis(10)
    }
}
