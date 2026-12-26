package com.packagedock.app.data.inspect

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import com.packagedock.app.domain.inspect.ApkInspectionReport
import com.packagedock.app.domain.inspect.ApkInspector
import com.packagedock.app.domain.inspect.InspectionRisk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

class AndroidApkInspector(context: Context) : ApkInspector {
    private val appContext = context.applicationContext
    private val packageManager = appContext.packageManager

    override suspend fun inspect(file: File, expectedSha256Hex: String?): ApkInspectionReport = withContext(Dispatchers.IO) {
        val size = file.length()
        val localHash = sha256(file)
        val normalizedExpected = normalizeSha256(expectedSha256Hex)
        val hashMatches = normalizedExpected?.let { it.equals(localHash, ignoreCase = true) }
        val parseFlags = PackageManager.GET_PERMISSIONS or if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }

        val archiveInfo = runCatching {
            packageManager.getPackageArchiveInfo(file.absolutePath, parseFlags)?.also { info ->
                info.applicationInfo?.apply {
                    sourceDir = file.absolutePath
                    publicSourceDir = file.absolutePath
                }
            }
        }.getOrNull()

        val blockers = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val facts = mutableListOf<String>()

        if (archiveInfo == null) {
            blockers += "无法解析 APK 包信息，文件可能已损坏或不是 APK"
        }
        if (hashMatches == false) {
            blockers += "文件 SHA-256 与上游摘要不一致"
        }
        if (normalizedExpected == null) {
            facts += "上游未提供 SHA-256；当前仅记录本地指纹，不能证明与发布者文件一致"
        } else if (hashMatches == true) {
            facts += "文件 SHA-256 与 GitHub 上游摘要一致"
        }

        val appInfo = archiveInfo?.applicationInfo
        val minSdk = appInfo?.let { info ->
            if (Build.VERSION.SDK_INT >= 24) info.minSdkVersion else null
        }
        val targetSdk = appInfo?.targetSdkVersion
        if (minSdk != null && minSdk > Build.VERSION.SDK_INT) {
            blockers += "APK 要求 Android API $minSdk，本机为 API ${Build.VERSION.SDK_INT}"
        }

        val abis = readAbis(file)
        val supportedAbis = Build.SUPPORTED_ABIS.toList()
        if (abis.isNotEmpty() && abis.none { abi -> supportedAbis.any { it.equals(abi, ignoreCase = true) } }) {
            blockers += "APK 仅包含 ${abis.joinToString()}，本机支持 ${supportedAbis.joinToString()}"
        }

        val isSplit = (archiveInfo?.splitNames?.isNotEmpty() == true)
        if (isSplit) blockers += "检测到 split APK；MVP 不支持拆分安装"

        val debuggable = appInfo?.flags?.and(ApplicationInfo.FLAG_DEBUGGABLE) != 0
        val testOnly = appInfo?.flags?.and(ApplicationInfo.FLAG_TEST_ONLY) != 0
        if (debuggable) warnings += "应用声明 android:debuggable=\"true\""
        if (testOnly) warnings += "应用是 testOnly 包，普通安装流程可能被系统拒绝"
        if (targetSdk != null && targetSdk < 28) warnings += "targetSdk 为 $targetSdk，低于 Android 9（API 28）"

        val permissions = archiveInfo?.requestedPermissions?.toList().orEmpty().sorted()
        val dangerous = permissions.filter { permission ->
            runCatching {
                val info = packageManager.getPermissionInfo(permission, 0)
                info.protectionLevel and android.content.pm.PermissionInfo.PROTECTION_DANGEROUS != 0
            }.getOrDefault(false)
        }
        if (dangerous.isNotEmpty()) warnings += "请求了 ${dangerous.size} 个运行时危险权限"

        val signer = signerSha256(archiveInfo)
        if (signer == null) {
            warnings += "无法读取签名证书指纹；安装时仍会由系统校验签名"
        }

        val risk = when {
            blockers.isNotEmpty() -> InspectionRisk.NOT_RECOMMENDED
            warnings.isNotEmpty() -> InspectionRisk.NEEDS_ATTENTION
            else -> InspectionRisk.NO_OBVIOUS_RISK
        }

        ApkInspectionReport(
            file = file,
            fileSizeBytes = size,
            localSha256 = localHash,
            expectedSha256 = normalizedExpected,
            hashMatchesUpstream = hashMatches,
            packageName = archiveInfo?.packageName,
            versionName = archiveInfo?.versionName,
            versionCode = archiveInfo?.let(::versionCodeOf),
            minSdk = minSdk,
            targetSdk = targetSdk,
            abis = abis,
            permissions = permissions,
            dangerousPermissions = dangerous,
            signerSha256 = signer,
            debuggable = debuggable,
            testOnly = testOnly,
            isSplit = isSplit,
            blockers = blockers,
            warnings = warnings,
            facts = facts,
            risk = risk,
        )
    }

    private fun versionCodeOf(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }

    private fun signerSha256(info: PackageInfo?): String? {
        if (info == null) return null
        val signatures = if (Build.VERSION.SDK_INT >= 28) {
            val signers = info.signingInfo?.apkContentsSigners
            val history = info.signingInfo?.signingCertificateHistory
            (signers ?: history)?.toList()
        } else {
            @Suppress("DEPRECATION")
            info.signatures?.toList()
        }
        val cert = signatures?.firstOrNull()?.toByteArray() ?: return null
        return MessageDigest.getInstance("SHA-256").digest(cert).toHex()
    }

    private fun readAbis(file: File): List<String> = runCatching {
        ZipFile(file).use { zip ->
            zip.entries().asSequence()
                .mapNotNull { entry ->
                    val match = Regex("""^lib/([^/]+)/.+\.so$""").matchEntire(entry.name)
                    match?.groupValues?.getOrNull(1)
                }
                .distinct()
                .sorted()
                .toList()
        }
    }.getOrDefault(emptyList())

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().toHex()
    }

    private fun normalizeSha256(raw: String?): String? {
        val value = raw?.trim()?.substringAfter("sha256:", missingDelimiterValue = raw.trim())?.lowercase()
        return value?.takeIf { it.matches(Regex("[0-9a-f]{64}")) }
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
