package com.kimicode.pocket

import java.net.URI
import org.json.JSONObject

data class AppRelease(
    val version: String,
    val notes: String,
    val apkUrl: String,
    val apkSize: Long
)

object ReleaseChecker {
    fun parseLatestRelease(rawJson: String): AppRelease? {
        val json = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        val tag = json.optString("tag_name")
        if (!VERSION_PATTERN.matches(tag)) return null
        val assets = json.optJSONArray("assets") ?: return null
        for (index in 0 until assets.length()) {
            val asset = assets.optJSONObject(index) ?: continue
            if (asset.optString("name") != APK_ASSET_NAME) continue
            val url = asset.optString("browser_download_url")
            val uri = runCatching { URI(url) }.getOrNull() ?: continue
            if (uri.scheme != "https" || uri.host != "github.com") continue
            return AppRelease(
                version = tag.removePrefix("v").removePrefix("V"),
                notes = json.optString("body"),
                apkUrl = url,
                apkSize = asset.optLong("size", -1)
            )
        }
        return null
    }

    fun isNewer(currentVersion: String, releaseVersion: String): Boolean {
        return compareVersions(releaseVersion, currentVersion) > 0
    }

    fun compareVersions(first: String, second: String): Int {
        val a = parse(first)
        val b = parse(second)
        val coreSize = maxOf(a.core.size, b.core.size)
        for (index in 0 until coreSize) {
            val comparison = (a.core.getOrElse(index) { 0 }).compareTo(
                b.core.getOrElse(index) { 0 }
            )
            if (comparison != 0) return comparison
        }
        if (a.preRelease == null && b.preRelease == null) return 0
        if (a.preRelease == null) return 1
        if (b.preRelease == null) return -1
        val preSize = maxOf(a.preRelease.size, b.preRelease.size)
        for (index in 0 until preSize) {
            val left = a.preRelease.getOrNull(index) ?: return -1
            val right = b.preRelease.getOrNull(index) ?: return 1
            val leftNumber = left.toLongOrNull()
            val rightNumber = right.toLongOrNull()
            val comparison = when {
                leftNumber != null && rightNumber != null -> leftNumber.compareTo(rightNumber)
                leftNumber != null -> -1
                rightNumber != null -> 1
                else -> left.compareTo(right, ignoreCase = true)
            }
            if (comparison != 0) return comparison
        }
        return 0
    }

    private fun parse(rawVersion: String): ParsedVersion {
        val clean = rawVersion.trim().removePrefix("v").removePrefix("V").substringBefore('+')
        val parts = clean.split('-', limit = 2)
        val core = parts[0].split('.').map { it.toIntOrNull() ?: 0 }
        val preRelease = parts.getOrNull(1)?.split('.')?.filter { it.isNotEmpty() }
        return ParsedVersion(core, preRelease)
    }

    private data class ParsedVersion(val core: List<Int>, val preRelease: List<String>?)

    private val VERSION_PATTERN = Regex("^[vV]?\\d+(\\.\\d+)*([-+][0-9A-Za-z.-]+)?$")
    private const val APK_ASSET_NAME = "app-release.apk"
}
