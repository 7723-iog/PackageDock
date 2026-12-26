package com.packagedock.app.domain.download

enum class DownloadPhase {
    QUEUED,
    RUNNING,
    PAUSED,
    VERIFYING,
    COMPLETED,
    FAILED,
    CANCELED,
}

data class DownloadRequest(
    val sourceKey: String,
    val sourceKind: String,
    val url: String,
    val displayName: String,
    val expectedSizeBytes: Long? = null,
    val expectedSha256Hex: String? = null,
    val cloudReference: CloudTaskReference? = null,
)

data class DownloadTask(
    val id: Long,
    val sourceKey: String,
    val sourceKind: String,
    val displayName: String,
    val phase: DownloadPhase,
    val downloadedBytes: Long,
    val totalBytes: Long?,
    val expectedSha256Hex: String?,
    val actualSha256Hex: String?,
    val artifactId: String?,
    val errorCode: String?,
    val errorMessage: String?,
    val bytesPerSecond: Long = 0L,
    val connectionCount: Int = 0,
    val createdAt: Long,
    val updatedAt: Long,
) {
    val progress: Float?
        get() = totalBytes?.takeIf { it > 0 }?.let { (downloadedBytes.toDouble() / it).coerceIn(0.0, 1.0).toFloat() }
}

interface DownloadEngine {
    val tasks: kotlinx.coroutines.flow.StateFlow<List<DownloadTask>>

    suspend fun enqueue(request: DownloadRequest, transientHeaders: Map<String, String> = emptyMap()): Long
    suspend fun pause(taskId: Long)
    suspend fun resume(taskId: Long)
    suspend fun retry(taskId: Long)
    suspend fun cancel(taskId: Long)
    suspend fun delete(taskId: Long, deleteArtifact: Boolean = false)
    suspend fun artifactFile(taskId: Long): java.io.File?
}
