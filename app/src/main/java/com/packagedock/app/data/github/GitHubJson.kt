package com.packagedock.app.data.github

import com.packagedock.app.domain.model.ReleaseAsset
import com.packagedock.app.domain.model.ReleaseSummary
import com.packagedock.app.domain.model.RepositorySummary
import org.json.JSONArray
import org.json.JSONObject

object GitHubJson {
    fun parseRepositories(root: JSONObject): List<RepositorySummary> {
        val items = root.optJSONArray("items") ?: return emptyList()
        return buildList {
            for (i in 0 until items.length()) {
                val item = items.optJSONObject(i) ?: continue
                add(parseRepository(item))
            }
        }
    }

    fun parseRepository(item: JSONObject): RepositorySummary {
        val owner = item.optJSONObject("owner")?.optString("login").orEmpty()
        val name = item.optString("name")
        val license = item.optJSONObject("license")
        val licenseName = license?.let {
            when {
                it.isNull("spdx_id") -> it.optString("name").ifBlank { null }
                else -> it.optString("spdx_id").takeIf { value -> value.isNotBlank() && value != "NOASSERTION" }
                    ?: it.optString("name").ifBlank { null }
            }
        }
        return RepositorySummary(
            id = item.optLong("id"),
            owner = owner,
            name = name,
            fullName = item.optString("full_name", if (owner.isBlank()) name else "$owner/$name"),
            description = item.nullableString("description"),
            stars = item.optInt("stargazers_count"),
            updatedAt = item.nullableString("updated_at"),
            defaultBranch = item.nullableString("default_branch"),
            htmlUrl = item.optString("html_url"),
            licenseName = licenseName,
        )
    }

    fun parseRelease(item: JSONObject): ReleaseSummary {
        val assets = item.optJSONArray("assets") ?: JSONArray()
        return ReleaseSummary(
            id = item.optLong("id"),
            tagName = item.optString("tag_name"),
            name = item.nullableString("name"),
            publishedAt = item.nullableString("published_at"),
            htmlUrl = item.optString("html_url"),
            prerelease = item.optBoolean("prerelease"),
            draft = item.optBoolean("draft"),
            assets = buildList {
                for (i in 0 until assets.length()) {
                    val asset = assets.optJSONObject(i) ?: continue
                    add(
                        ReleaseAsset(
                            id = asset.optLong("id"),
                            name = asset.optString("name"),
                            size = asset.optLong("size"),
                            contentType = asset.nullableString("content_type"),
                            downloadUrl = asset.optString("url"),
                            browserDownloadUrl = asset.optString("browser_download_url"),
                            digest = asset.nullableString("digest"),
                            updatedAt = asset.nullableString("updated_at"),
                        )
                    )
                }
            },
        )
    }

    fun repositoriesToJson(items: List<RepositorySummary>): String {
        val array = JSONArray()
        items.forEach { repo ->
            array.put(
                JSONObject()
                    .put("id", repo.id)
                    .put("owner", JSONObject().put("login", repo.owner))
                    .put("name", repo.name)
                    .put("full_name", repo.fullName)
                    .put("description", repo.description ?: JSONObject.NULL)
                    .put("stargazers_count", repo.stars)
                    .put("updated_at", repo.updatedAt ?: JSONObject.NULL)
                    .put("default_branch", repo.defaultBranch ?: JSONObject.NULL)
                    .put("html_url", repo.htmlUrl)
                    .put("license", repo.licenseName?.let { JSONObject().put("spdx_id", it).put("name", it) } ?: JSONObject.NULL)
            )
        }
        return JSONObject().put("items", array).toString()
    }

    fun releaseToJson(release: ReleaseSummary): String {
        val assets = JSONArray()
        release.assets.forEach { asset ->
            assets.put(
                JSONObject()
                    .put("id", asset.id)
                    .put("name", asset.name)
                    .put("size", asset.size)
                    .put("content_type", asset.contentType ?: JSONObject.NULL)
                    .put("url", asset.downloadUrl)
                    .put("browser_download_url", asset.browserDownloadUrl)
                    .put("digest", asset.digest ?: JSONObject.NULL)
                    .put("updated_at", asset.updatedAt ?: JSONObject.NULL)
            )
        }
        return JSONObject()
            .put("id", release.id)
            .put("tag_name", release.tagName)
            .put("name", release.name ?: JSONObject.NULL)
            .put("published_at", release.publishedAt ?: JSONObject.NULL)
            .put("html_url", release.htmlUrl)
            .put("prerelease", release.prerelease)
            .put("draft", release.draft)
            .put("assets", assets)
            .toString()
    }

    private fun JSONObject.nullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        return optString(key).takeIf { it.isNotBlank() }
    }
}
