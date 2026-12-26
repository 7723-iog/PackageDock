package com.packagedock.app.domain.model

data class RepositorySummary(
    val id: Long,
    val owner: String,
    val name: String,
    val fullName: String,
    val description: String?,
    val stars: Int,
    val updatedAt: String?,
    val defaultBranch: String?,
    val htmlUrl: String,
    val licenseName: String?,
) {
    val displayDate: String get() = updatedAt?.substringBefore('T') ?: "未知"
}

data class ReleaseAsset(
    val id: Long,
    val name: String,
    val size: Long,
    val contentType: String?,
    val downloadUrl: String,
    val browserDownloadUrl: String,
    val digest: String?,
    val updatedAt: String?,
) {
    val displayUpdatedDate: String get() = updatedAt?.substringBefore('T') ?: "未知"
}

data class ReleaseSummary(
    val id: Long,
    val tagName: String,
    val name: String?,
    val publishedAt: String?,
    val htmlUrl: String,
    val prerelease: Boolean,
    val draft: Boolean,
    val assets: List<ReleaseAsset>,
) {
    val displayName: String get() = name?.takeIf { it.isNotBlank() } ?: tagName
    val displayDate: String get() = publishedAt?.substringBefore('T') ?: "未知"
}

enum class AssetCompatibility {
    PREFERRED_ARM64,
    PREFERRED_UNIVERSAL,
    COMPATIBLE_32BIT,
    UNKNOWN,
    LIKELY_INCOMPATIBLE,
    UNSUPPORTED_SPLIT,
}

data class ApkAssetCandidate(
    val asset: ReleaseAsset,
    val compatibility: AssetCompatibility,
    val reason: String,
    val recommended: Boolean,
)

data class AssetSelection(
    val candidates: List<ApkAssetCandidate>,
    val excluded: List<ReleaseAsset>,
    val duplicates: List<ReleaseAsset> = emptyList(),
) {
    val recommended: ApkAssetCandidate? get() = candidates.firstOrNull { it.recommended }
    val eligibleCount: Int get() = candidates.count { it.compatibility != AssetCompatibility.UNSUPPORTED_SPLIT }
    val splitCount: Int get() = candidates.count { it.compatibility == AssetCompatibility.UNSUPPORTED_SPLIT }
}

sealed interface AppResult<out T> {
    data class Success<T>(val value: T, val fromCache: Boolean = false) : AppResult<T>
    data class Failure(val error: AppError) : AppResult<Nothing>
}

enum class AppErrorKind {
    UNAUTHORIZED,
    RATE_LIMITED,
    NOT_FOUND,
    OFFLINE,
    SERVER,
    INVALID_RESPONSE,
    NO_RELEASE,
}

data class AppError(
    val kind: AppErrorKind,
    val title: String,
    val detail: String,
    val retryAfterSeconds: Long? = null,
)
