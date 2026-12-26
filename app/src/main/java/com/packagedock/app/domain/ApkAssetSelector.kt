package com.packagedock.app.domain

import com.packagedock.app.domain.model.ApkAssetCandidate
import com.packagedock.app.domain.model.AssetCompatibility
import com.packagedock.app.domain.model.AssetSelection
import com.packagedock.app.domain.model.ReleaseAsset

object ApkAssetSelector {
    private val splitMarkers = listOf("split_config", "split-", ".config.", " config.", "base-master", "base_arm64")
    private val arm64Markers = listOf("arm64-v8a", "arm64_v8a", "arm64", "aarch64")
    private val arm32Markers = listOf("armeabi-v7a", "armeabi_v7a", "armeabi")
    private val x86Markers = listOf("x86_64", "x86-64", "x86")
    private val universalMarkers = listOf("universal", "noarch", "all-abi", "all_abi")

    fun select(assets: List<ReleaseAsset>, deviceAbis: List<String>): AssetSelection {
        val candidates = mutableListOf<ApkAssetCandidate>()
        val excluded = mutableListOf<ReleaseAsset>()
        val duplicates = mutableListOf<ReleaseAsset>()
        val seen = mutableSetOf<String>()

        assets.forEach { asset ->
            val duplicateKey = buildString {
                append(asset.name.lowercase())
                append('|')
                append(asset.size)
                append('|')
                append(asset.digest?.lowercase().orEmpty())
            }
            if (!seen.add(duplicateKey)) {
                duplicates += asset
                return@forEach
            }
            val lower = asset.name.lowercase()
            when {
                !lower.endsWith(".apk") -> excluded += asset
                splitMarkers.any { lower.contains(it) } -> {
                    candidates += ApkAssetCandidate(
                        asset = asset,
                        compatibility = AssetCompatibility.UNSUPPORTED_SPLIT,
                        reason = "看起来是 split 组件；MVP 不支持合并安装",
                        recommended = false,
                    )
                }
                else -> candidates += classifyApk(asset, lower, deviceAbis)
            }
        }

        val sorted = candidates.sortedWith(
            compareBy<ApkAssetCandidate>(
                { it.compatibility == AssetCompatibility.UNSUPPORTED_SPLIT },
                { !it.recommended },
                { compatibilityRank(it.compatibility) },
                { it.asset.size },
            )
        )
        return AssetSelection(sorted, excluded, duplicates)
    }

    private fun classifyApk(
        asset: ReleaseAsset,
        lowerName: String,
        deviceAbis: List<String>,
    ): ApkAssetCandidate {
        val normalizedAbis = deviceAbis.map { it.lowercase() }
        val hasArm64Device = normalizedAbis.any { it.contains("arm64") || it.contains("aarch64") }
        val hasArm32Device = normalizedAbis.any { it.contains("armeabi") }
        val hasX86Device = normalizedAbis.any { it.contains("x86") }

        return when {
            universalMarkers.any { lowerName.contains(it) } -> ApkAssetCandidate(
                asset = asset,
                compatibility = AssetCompatibility.PREFERRED_UNIVERSAL,
                reason = "文件名标注 universal；下载后仍需检查实际 ABI",
                recommended = true,
            )
            arm64Markers.any { lowerName.contains(it) } -> {
                val compatible = hasArm64Device || normalizedAbis.isEmpty()
                ApkAssetCandidate(
                    asset = asset,
                    compatibility = if (compatible) AssetCompatibility.PREFERRED_ARM64 else AssetCompatibility.LIKELY_INCOMPATIBLE,
                    reason = if (compatible) "文件名标注 arm64，与本机主 ABI 匹配" else "文件名标注 arm64，但本机未报告 arm64",
                    recommended = compatible,
                )
            }
            arm32Markers.any { lowerName.contains(it) } -> ApkAssetCandidate(
                asset = asset,
                compatibility = if (hasArm32Device) AssetCompatibility.COMPATIBLE_32BIT else AssetCompatibility.LIKELY_INCOMPATIBLE,
                reason = if (hasArm32Device) "文件名标注 32 位 ARM" else "文件名标注 32 位 ARM，但本机未报告对应 ABI",
                recommended = false,
            )
            x86Markers.any { lowerName.contains(it) } -> ApkAssetCandidate(
                asset = asset,
                compatibility = if (hasX86Device) AssetCompatibility.COMPATIBLE_32BIT else AssetCompatibility.LIKELY_INCOMPATIBLE,
                reason = if (hasX86Device) "文件名标注 x86，与本机 ABI 匹配" else "文件名标注 x86，与常见 ARM 手机不匹配",
                recommended = false,
            )
            else -> ApkAssetCandidate(
                asset = asset,
                compatibility = AssetCompatibility.UNKNOWN,
                reason = "文件名没有可靠 ABI 信息；下载后体检确认",
                recommended = false,
            )
        }
    }

    private fun compatibilityRank(value: AssetCompatibility): Int = when (value) {
        AssetCompatibility.PREFERRED_ARM64 -> 0
        AssetCompatibility.PREFERRED_UNIVERSAL -> 1
        AssetCompatibility.COMPATIBLE_32BIT -> 2
        AssetCompatibility.UNKNOWN -> 3
        AssetCompatibility.LIKELY_INCOMPATIBLE -> 4
        AssetCompatibility.UNSUPPORTED_SPLIT -> 5
    }
}
