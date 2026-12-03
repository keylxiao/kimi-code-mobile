package com.kimicode.pocket

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL

object ReleaseApi {
    fun fetchLatestRelease(): AppRelease? {
        val connection = open(LATEST_RELEASE_URL, "application/vnd.github+json")
        return try {
            if (connection.responseCode == HttpURLConnection.HTTP_NOT_FOUND) return null
            if (connection.responseCode !in 200..299) {
                throw IOException("GitHub 返回 ${connection.responseCode}")
            }
            val json = connection.inputStream.bufferedReader().use { it.readText() }
            ReleaseChecker.parseLatestRelease(json)
        } finally {
            connection.disconnect()
        }
    }

    fun downloadApk(
        release: AppRelease,
        directory: File,
        isCancelled: () -> Boolean,
        onProgress: (downloaded: Long, total: Long) -> Unit
    ): File {
        if (!directory.exists() && !directory.mkdirs()) {
            throw IOException("无法创建更新目录")
        }
        val target = File(directory, "kimi-code-${release.version}.apk")
        val temporary = File(directory, "${target.name}.download")
        val connection = open(release.apkUrl, "application/vnd.android.package-archive")
        try {
            if (connection.url.protocol != "https") throw IOException("下载连接不是 HTTPS")
            if (connection.responseCode !in 200..299) {
                throw IOException("下载地址返回 ${connection.responseCode}")
            }
            val total = connection.contentLengthLong.takeIf { it > 0 } ?: release.apkSize
            if (total > MAX_APK_BYTES) throw IOException("安装包大小异常")
            var downloaded = 0L
            connection.inputStream.use { input ->
                FileOutputStream(temporary, false).use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        if (isCancelled() || Thread.currentThread().isInterrupted) {
                            throw InterruptedIOException("下载已取消")
                        }
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        downloaded += count
                        if (downloaded > MAX_APK_BYTES) throw IOException("安装包大小异常")
                        onProgress(downloaded, total)
                    }
                }
            }
            if (release.apkSize > 0 && downloaded != release.apkSize) {
                throw IOException("安装包下载不完整")
            }
            if (downloaded == 0L) throw IOException("安装包为空")
            if (target.exists() && !target.delete()) throw IOException("无法替换旧安装包")
            if (!temporary.renameTo(target)) throw IOException("无法保存安装包")
            return target
        } catch (error: Exception) {
            temporary.delete()
            throw error
        } finally {
            connection.disconnect()
        }
    }

    private fun open(url: String, accept: String): HttpURLConnection {
        return (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MILLIS
            readTimeout = TIMEOUT_MILLIS
            instanceFollowRedirects = true
            setRequestProperty("Accept", accept)
            setRequestProperty("User-Agent", "KimiCode-Android/${BuildConfig.VERSION_NAME}")
        }
    }

    private const val LATEST_RELEASE_URL =
        "https://api.github.com/repos/keylxiao/kimi-code-mobile/releases/latest"
    private const val TIMEOUT_MILLIS = 15_000
    private const val MAX_APK_BYTES = 200L * 1024 * 1024
}
