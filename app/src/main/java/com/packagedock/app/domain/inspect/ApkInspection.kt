package com.packagedock.app.domain.inspect

import java.io.File

enum class InspectionRisk {
    NO_OBVIOUS_RISK,
    NEEDS_ATTENTION,
    NOT_RECOMMENDED,
}

data class ApkInspectionReport(
    val file: File,
    val fileSizeBytes: Long,
    val localSha256: String,
    val expectedSha256: String?,
    val hashMatchesUpstream: Boolean?,
    val packageName: String?,
    val versionName: String?,
    val versionCode: Long?,
    val minSdk: Int?,
    val targetSdk: Int?,
    val abis: List<String>,
    val permissions: List<String>,
    val dangerousPermissions: List<String>,
    val signerSha256: String?,
    val debuggable: Boolean,
    val testOnly: Boolean,
    val isSplit: Boolean,
    val blockers: List<String>,
    val warnings: List<String>,
    val facts: List<String>,
    val risk: InspectionRisk,
) {
    val canInstall: Boolean get() = blockers.isEmpty() && hashMatchesUpstream != false
}

interface ApkInspector {
    suspend fun inspect(file: File, expectedSha256Hex: String?): ApkInspectionReport
}

object ApkInstallPolicy {
    fun canPresentSystemInstaller(report: ApkInspectionReport): Boolean = report.canInstall
}
