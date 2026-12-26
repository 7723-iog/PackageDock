package com.packagedock.app.domain.download

import org.json.JSONObject
import java.net.URI

/**
 * Non-sensitive resume reference for a cloud-drive download task.
 *
 * It stores only the public share URL, optional share password (extraction code), the selected
 * file identity and its container directory. Account credentials, cookies and temporary CDN
 * headers must never be placed in this object or its serialized form.
 */
data class CloudTaskReference(
    val platform: String,
    val sourceUrl: String,
    val password: String?,
    val fileId: String,
    val fileName: String,
    val fileSizeBytes: Long?,
    val parentDirId: String?,
    val resolvedFileName: String? = null,
    val credentialBound: Boolean = false,
) {
    fun toJson(): String = JSONObject()
        .put("version", FORMAT_VERSION)
        .put("platform", platform)
        .put("sourceUrl", sourceUrl)
        .put("password", password ?: JSONObject.NULL)
        .put("fileId", fileId)
        .put("fileName", fileName)
        .put("fileSizeBytes", fileSizeBytes ?: JSONObject.NULL)
        .put("parentDirId", parentDirId ?: JSONObject.NULL)
        .put("resolvedFileName", resolvedFileName ?: JSONObject.NULL)
        .put("credentialBound", credentialBound)
        .toString()

    fun isValid(): Boolean =
        platform.matches(PLATFORM_PATTERN) &&
            isSafeShareUrl(sourceUrl) &&
            (password == null || (password.length <= MAX_PASSWORD_LENGTH && !password.hasControlChars())) &&
            fileId.isNotBlank() &&
            fileId.length <= MAX_ID_LENGTH &&
            !fileId.hasControlChars() &&
            fileName.isNotBlank() &&
            fileName.length <= MAX_FILE_NAME_LENGTH &&
            !fileName.contains('/') &&
            !fileName.contains('\\') &&
            fileName != "." &&
            fileName != ".." &&
            !fileName.hasControlChars() &&
            fileName.endsWith(".apk", ignoreCase = true) &&
            (fileSizeBytes == null || fileSizeBytes > 0L) &&
            (parentDirId == null || (parentDirId.length <= MAX_ID_LENGTH && !parentDirId.hasControlChars())) &&
            (resolvedFileName == null || isSafeLeafFileName(resolvedFileName))

    companion object {
        const val FORMAT_VERSION = 1
        private const val MAX_URL_LENGTH = 2048
        private const val MAX_PASSWORD_LENGTH = 128
        private const val MAX_ID_LENGTH = 1024
        private const val MAX_FILE_NAME_LENGTH = 255
        private val PLATFORM_PATTERN = Regex("[A-Z0-9_]{1,32}")

        fun fromJson(raw: String?): CloudTaskReference? {
            if (raw.isNullOrBlank()) return null
            return runCatching {
                val json = JSONObject(raw)
                if (json.optInt("version", -1) != FORMAT_VERSION) return@runCatching null
                val password = if (json.isNull("password")) null else json.optString("password").takeIf { it.isNotEmpty() }
                val parentDirId = if (json.isNull("parentDirId")) null else json.optString("parentDirId").takeIf { it.isNotBlank() }
                val resolvedFileName = if (json.isNull("resolvedFileName")) null else json.optString("resolvedFileName").trim().takeIf { it.isNotEmpty() }
                val rawSize = json.opt("fileSizeBytes")
                val fileSizeBytes = when (rawSize) {
                    null, JSONObject.NULL -> null
                    is Number -> rawSize.toLong().takeIf { it > 0L } ?: return@runCatching null
                    else -> return@runCatching null
                }
                CloudTaskReference(
                    platform = json.optString("platform").trim(),
                    sourceUrl = json.optString("sourceUrl").trim(),
                    password = password,
                    fileId = json.optString("fileId"),
                    fileName = json.optString("fileName").trim(),
                    fileSizeBytes = fileSizeBytes,
                    parentDirId = parentDirId,
                    resolvedFileName = resolvedFileName,
                    credentialBound = json.optBoolean("credentialBound", false),
                ).takeIf { it.isValid() }
            }.getOrNull()
        }

        private fun isSafeShareUrl(value: String): Boolean {
            if (value.length > MAX_URL_LENGTH) return false
            val uri = runCatching { URI(value) }.getOrNull() ?: return false
            val scheme = uri.scheme?.lowercase()
            return (scheme == "http" || scheme == "https") &&
                !uri.host.isNullOrBlank() &&
                uri.userInfo == null
        }

        private fun isSafeLeafFileName(value: String): Boolean =
            value.isNotBlank() &&
                value.length <= MAX_FILE_NAME_LENGTH &&
                !value.contains('/') &&
                !value.contains('\\') &&
                value != "." &&
                value != ".." &&
                !value.hasControlChars()

        private fun String.hasControlChars(): Boolean = any { it.code < 0x20 || it.code == 0x7f }
    }
}