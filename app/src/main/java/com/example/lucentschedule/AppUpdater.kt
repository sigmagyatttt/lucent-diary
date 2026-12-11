package com.example.lucentschedule

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

data class UpdateRelease(
    val tagName: String,
    val title: String,
    val changelog: String,
    val apkUrl: String,
    val apkSizeBytes: Long,
    val htmlUrl: String
)

sealed class UpdateCheckResult {
    data class Available(val release: UpdateRelease) : UpdateCheckResult()
    data class UpToDate(val currentVersion: String) : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

/**
 * Автопроверка и установка обновлений Lucent Дневник через GitHub Releases
 * (репозиторий sigmagyatttt/lucent-diary).
 */
object AppUpdater {

    const val GITHUB_OWNER = "sigmagyatttt"
    const val GITHUB_REPO = "lucent-diary"
    private const val RELEASES_API_URL =
        "https://api.github.com/repos/$GITHUB_OWNER/$GITHUB_REPO/releases?per_page=10"
    const val RELEASES_PAGE_URL =
        "https://github.com/$GITHUB_OWNER/$GITHUB_REPO/releases"

    private const val PREFS_NAME = "lucent_updater"
    private const val KEY_LAST_CHECK_MS = "last_check_ms"
    private const val KEY_CACHED_TAG = "cached_tag"
    private const val KEY_CACHED_TITLE = "cached_title"
    private const val KEY_CACHED_CHANGELOG = "cached_changelog"
    private const val KEY_CACHED_APK_URL = "cached_apk_url"
    private const val KEY_CACHED_APK_SIZE = "cached_apk_size"
    private const val KEY_CACHED_HTML_URL = "cached_html_url"

    private const val AUTO_CHECK_INTERVAL_MS = 12L * 60L * 60L * 1000L
    private const val MAX_APK_BYTES = 50L * 1024L * 1024L
    private const val MAX_REDIRECTS = 5
    private const val USER_AGENT = "LucentDiary-Android-Updater"

    private val ALLOWED_DOWNLOAD_HOSTS = setOf(
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com",
        "github-releases.githubusercontent.com"
    )

    fun currentVersionName(context: Context): String {
        return runCatching {
            val pm = context.applicationContext.packageManager
            val pkg = context.applicationContext.packageName
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(pkg, 0)
            }
            info.versionName?.takeIf { it.isNotBlank() } ?: "1.0.0"
        }.getOrDefault("1.0.0")
    }

    fun shouldAutoCheck(context: Context, nowMs: Long = System.currentTimeMillis()): Boolean {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val last = sp.getLong(KEY_LAST_CHECK_MS, 0L)
        return (nowMs - last) >= AUTO_CHECK_INTERVAL_MS
    }

    fun getCachedAvailableUpdate(context: Context): UpdateRelease? {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val tag = sp.getString(KEY_CACHED_TAG, null) ?: return null
        val apkUrl = sp.getString(KEY_CACHED_APK_URL, null) ?: return null
        if (!isAllowedDownloadUrl(apkUrl)) return null
        val current = currentVersionName(context)
        if (!isRemoteNewer(current, tag)) {
            clearCachedUpdate(context)
            cleanupUpdateCache(context)
            return null
        }
        return UpdateRelease(
            tagName = tag,
            title = sp.getString(KEY_CACHED_TITLE, null)?.ifBlank { tag } ?: tag,
            changelog = sp.getString(KEY_CACHED_CHANGELOG, "").orEmpty(),
            apkUrl = apkUrl,
            apkSizeBytes = sp.getLong(KEY_CACHED_APK_SIZE, 0L),
            htmlUrl = sp.getString(KEY_CACHED_HTML_URL, null)?.ifBlank { RELEASES_PAGE_URL }
                ?: RELEASES_PAGE_URL
        )
    }

    fun clearCachedUpdate(context: Context) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit()
            .remove(KEY_CACHED_TAG)
            .remove(KEY_CACHED_TITLE)
            .remove(KEY_CACHED_CHANGELOG)
            .remove(KEY_CACHED_APK_URL)
            .remove(KEY_CACHED_APK_SIZE)
            .remove(KEY_CACHED_HTML_URL)
            .apply()
    }

    private fun saveCachedUpdate(context: Context, release: UpdateRelease) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit()
            .putString(KEY_CACHED_TAG, release.tagName)
            .putString(KEY_CACHED_TITLE, release.title)
            .putString(KEY_CACHED_CHANGELOG, release.changelog)
            .putString(KEY_CACHED_APK_URL, release.apkUrl)
            .putLong(KEY_CACHED_APK_SIZE, release.apkSizeBytes)
            .putString(KEY_CACHED_HTML_URL, release.htmlUrl)
            .apply()
    }

    private fun markCheckedNow(context: Context) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        sp.edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis()).apply()
    }

    fun checkForUpdate(context: Context): UpdateCheckResult {
        val appContext = context.applicationContext
        val current = currentVersionName(appContext)
        return try {
            val conn = (URL(RELEASES_API_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 12_000
                readTimeout = 15_000
                requestMethod = "GET"
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", USER_AGENT)
            }
            val code: Int
            val body: String
            try {
                code = conn.responseCode
                val stream = if (code >= 400) conn.errorStream else conn.inputStream
                body = if (stream != null) {
                    stream.use { input ->
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        while (true) {
                            val r = input.read(buf)
                            if (r <= 0) break
                            out.write(buf, 0, r)
                        }
                        out.toString("UTF-8")
                    }
                } else {
                    ""
                }
            } finally {
                conn.disconnect()
            }

            if (code == 404) {
                markCheckedNow(appContext)
                clearCachedUpdate(appContext)
                return UpdateCheckResult.UpToDate(current)
            }
            if (code == 403) {
                return UpdateCheckResult.Error("GitHub временно ограничил запросы — попробуйте позже")
            }
            if (code !in 200..299) {
                return UpdateCheckResult.Error("GitHub ответил HTTP $code")
            }

            markCheckedNow(appContext)
            val best = pickBestReleaseFromJson(JSONArray(body))
            if (best != null && isRemoteNewer(current, best.tagName)) {
                saveCachedUpdate(appContext, best)
                UpdateCheckResult.Available(best)
            } else {
                clearCachedUpdate(appContext)
                cleanupUpdateCache(appContext)
                UpdateCheckResult.UpToDate(current)
            }
        } catch (e: IOException) {
            UpdateCheckResult.Error("Нет соединения с GitHub")
        } catch (t: Throwable) {
            UpdateCheckResult.Error(t.message?.take(120) ?: "Не удалось проверить обновления")
        }
    }

    fun updateApkFile(context: Context): File {
        val dir = File(context.applicationContext.cacheDir, "updates")
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "lucent-update.apk")
    }

    fun cleanupUpdateCache(context: Context) {
        runCatching {
            val dir = File(context.applicationContext.cacheDir, "updates")
            if (dir.exists()) {
                dir.listFiles()?.forEach { it.delete() }
            }
        }
    }

    /**
     * Скачивает APK-релиз в cacheDir/updates/lucent-update.apk с проверкой HTTPS-хоста,
     * размера, заголовка ZIP/APK и поддержкой отмены.
     */
    fun downloadApk(
        context: Context,
        release: UpdateRelease,
        cancelled: AtomicBoolean,
        onProgress: (percent: Int, downloadedBytes: Long, totalBytes: Long) -> Unit
    ): File {
        if (!isAllowedDownloadUrl(release.apkUrl)) {
            throw IOException("Недопустимый URL загрузки обновления")
        }

        val target = updateApkFile(context)
        val tmp = File(target.parentFile, "${target.name}.tmp")
        if (tmp.exists()) tmp.delete()

        var currentUrl = release.apkUrl
        var conn: HttpURLConnection? = null
        try {
            var redirects = 0
            while (true) {
                if (cancelled.get()) throw IOException("Загрузка отменена")
                val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    instanceFollowRedirects = false
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", USER_AGENT)
                    setRequestProperty("Accept", "application/octet-stream")
                }
                val code = c.responseCode
                if (code in 301..308 && code != 304) {
                    val loc = c.getHeaderField("Location")
                    c.disconnect()
                    if (loc.isNullOrBlank() || redirects >= MAX_REDIRECTS) {
                        throw IOException("Слишком много перенаправлений при загрузке APK")
                    }
                    val resolved = URL(URL(currentUrl), loc).toString()
                    if (!isAllowedDownloadUrl(resolved)) {
                        throw IOException("Перенаправление на недоверенный домен заблокировано")
                    }
                    currentUrl = resolved
                    redirects++
                    continue
                }
                conn = c
                if (code !in 200..299) {
                    throw IOException("Ошибка загрузки APK (HTTP $code)")
                }
                break
            }

            val activeConn = conn ?: throw IOException("Не удалось открыть соединение")
            val contentLength = activeConn.contentLengthLong.takeIf { it > 0L } ?: release.apkSizeBytes
            if (contentLength > MAX_APK_BYTES) {
                throw IOException("Файл обновления слишком большой")
            }

            var downloaded = 0L
            var lastReportedPct = -1
            activeConn.inputStream.use { input ->
                FileOutputStream(tmp).use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        if (cancelled.get()) throw IOException("Загрузка отменена")
                        val read = input.read(buf)
                        if (read <= 0) break
                        downloaded += read
                        if (downloaded > MAX_APK_BYTES) {
                            throw IOException("Превышен лимит размера APK")
                        }
                        output.write(buf, 0, read)
                        val pct = if (contentLength > 0L) {
                            ((downloaded * 100L) / contentLength).toInt().coerceIn(0, 100)
                        } else {
                            -1
                        }
                        if (pct != lastReportedPct) {
                            lastReportedPct = pct
                            onProgress(pct, downloaded, contentLength)
                        }
                    }
                    output.fd.sync()
                }
            }

            if (downloaded < 1024L || !looksLikeApkZip(tmp)) {
                tmp.delete()
                throw IOException("Скачанный файл повреждён или не является APK")
            }

            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            onProgress(100, downloaded, downloaded)
            return target
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        } finally {
            conn?.disconnect()
        }
    }

    fun buildInstallIntent(context: Context, apkFile: File): Intent {
        val appContext = context.applicationContext
        val uri: Uri = FileProvider.getUriForFile(
            appContext,
            "${appContext.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return ""
        val mb = bytes / (1024.0 * 1024.0)
        return String.format(Locale.US, "%.2f МБ", mb).replace('.', ',')
    }

    internal fun isAllowedDownloadUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        val parsed = runCatching { URL(rawUrl) }.getOrNull() ?: return false
        if (!parsed.protocol.equals("https", ignoreCase = true)) return false
        val host = parsed.host.lowercase(Locale.ROOT)
        return host in ALLOWED_DOWNLOAD_HOSTS || host.endsWith(".githubusercontent.com")
    }

    internal fun pickBestReleaseFromJson(arr: JSONArray): UpdateRelease? {
        var best: UpdateRelease? = null
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optBoolean("draft", false)) continue
            val tag = obj.optString("tag_name", "").trim()
            if (tag.isEmpty()) continue
            val assets = obj.optJSONArray("assets") ?: continue
            var apkAsset: JSONObject? = null
            for (j in 0 until assets.length()) {
                val a = assets.optJSONObject(j) ?: continue
                val name = a.optString("name", "").lowercase(Locale.ROOT)
                val url = a.optString("browser_download_url", "")
                if (name.endsWith(".apk") && isAllowedDownloadUrl(url)) {
                    if (apkAsset == null || name.contains("release")) {
                        apkAsset = a
                    }
                }
            }
            if (apkAsset == null) continue
            val candidate = UpdateRelease(
                tagName = tag,
                title = obj.optString("name", "").trim().ifEmpty { tag },
                changelog = obj.optString("body", "").trim(),
                apkUrl = apkAsset.optString("browser_download_url", ""),
                apkSizeBytes = apkAsset.optLong("size", 0L),
                htmlUrl = obj.optString("html_url", "").trim().ifEmpty { RELEASES_PAGE_URL }
            )
            if (best == null || compareVersions(candidate.tagName, best.tagName) > 0) {
                best = candidate
            }
        }
        return best
    }

    internal fun isRemoteNewer(currentVersion: String, remoteTag: String): Boolean =
        compareVersions(remoteTag, currentVersion) > 0

    internal fun compareVersions(aRaw: String, bRaw: String): Int {
        val a = parseVersion(aRaw)
        val b = parseVersion(bRaw)
        if (a.major != b.major) return a.major.compareTo(b.major)
        if (a.minor != b.minor) return a.minor.compareTo(b.minor)
        if (a.patch != b.patch) return a.patch.compareTo(b.patch)
        if (a.stageRank != b.stageRank) return a.stageRank.compareTo(b.stageRank)
        return a.stageNum.compareTo(b.stageNum)
    }

    private data class ParsedVersion(
        val major: Int,
        val minor: Int,
        val patch: Int,
        val stageRank: Int, // 0=alpha, 1=beta, 2=rc, 3=stable
        val stageNum: Int
    )

    private fun parseVersion(raw: String): ParsedVersion {
        val clean = raw.trim().lowercase(Locale.ROOT).removePrefix("v").trim()
        val mainPart = clean.substringBefore('-')
        val prePart = if (clean.contains('-')) clean.substringAfter('-') else ""

        val nums = mainPart.split('.').map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        val major = nums.getOrElse(0) { 0 }
        val minor = nums.getOrElse(1) { 0 }
        val patch = nums.getOrElse(2) { 0 }

        if (prePart.isEmpty()) {
            return ParsedVersion(major, minor, patch, stageRank = 3, stageNum = 0)
        }
        val stageRank = when {
            prePart.startsWith("rc") -> 2
            prePart.startsWith("beta") || prePart.startsWith("b") -> 1
            prePart.startsWith("alpha") || prePart.startsWith("a") -> 0
            else -> 1
        }
        val digits = prePart.dropWhile { !it.isDigit() }.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        return ParsedVersion(major, minor, patch, stageRank, digits)
    }

    private fun looksLikeApkZip(file: File): Boolean {
        if (!file.exists() || file.length() < 4) return false
        return runCatching {
            file.inputStream().use { input ->
                val header = ByteArray(4)
                val read = input.read(header)
                read == 4 &&
                    header[0] == 0x50.toByte() &&
                    header[1] == 0x4B.toByte() &&
                    header[2] == 0x03.toByte() &&
                    header[3] == 0x04.toByte()
            }
        }.getOrDefault(false)
    }
}
