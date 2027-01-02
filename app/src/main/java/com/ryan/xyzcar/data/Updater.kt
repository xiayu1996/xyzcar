package com.ryan.xyzcar.data

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import javax.net.ssl.SSLException

/**
 * Gitee 优先（国内稳定），失败再用 GitHub；安装包必须和 CI 同时发布的 .sha256 一致才允许安装。
 * Gitee 的下载页会单独限流（HTTP 429），这时改走它的接口下载，两条线路的限流分开计算。
 */
class Updater(
    private val http: OkHttpClient,
    private val dir: File,
    private val sources: List<Source> = DEFAULT_SOURCES,
    private val pause: (Long) -> Unit = Thread::sleep,
) {
    enum class ErrorKind {
        NetworkUnreachable,
        Timeout,
        RateLimited,
        ServerError,
        ChecksumMismatch,
        StorageFailure,
    }

    data class SourceError(
        val source: String,
        val kind: ErrorKind,
        val detail: String,
    )

    class UpdateException(
        val kind: ErrorKind,
        val sourceErrors: List<SourceError>,
        message: String,
        cause: Throwable? = null,
    ) : IOException(message, cause) {
        val diagnostics: String get() = message.orEmpty()
    }

    data class DownloadProgress(
        val fraction: Float?,
        val downloadedBytes: Long,
        val totalBytes: Long = -1L,
    )

    private class HttpStatusException(val code: Int, val retryAfterSec: Long? = null) : IOException("HTTP $code")
    private class ServerResponseException(message: String) : IOException(message)
    private class ChecksumException(message: String) : IOException(message)
    private class StorageException(message: String, cause: Throwable? = null) : IOException(message, cause)

    data class Source(
        val name: String,
        val latestApi: String,
        val downloadBase: String,
        val releasesApi: String = latestApi.removeSuffix("/latest") + "?per_page=20",
        /** 能否按附件编号从接口下载；只有 Gitee 用得上 */
        val apiDownload: Boolean = false,
    )

    data class VersionNotes(val tag: String, val notes: String)

    data class Release(val tag: String, val notes: String, val changelog: List<VersionNotes> = emptyList()) {
        val version get() = tag.removePrefix("v")
        val apkName get() = "xyzcar-$version.apk"
    }

    /** 各源上次的 ETag 和内容，用于 If-None-Match / 304 */
    private val metaDir = File(dir, "meta")

    /** 上次下载走的线路和之前失败的原因，写进诊断日志 */
    @Volatile var lastRoute: String = ""
        private set

    private fun <T> trySources(block: (Source) -> T): T {
        val errors = mutableListOf<SourceError>()
        var lastCause: Throwable? = null
        for (s in sources) {
            try {
                return block(s)
            } catch (e: Exception) {
                lastCause = e
                val detail = e.message ?: e.javaClass.simpleName
                errors += SourceError(s.name, classifyError(e), detail)
            }
        }
        val diagnostics = errors.joinToString("；") { "${it.source}：${it.detail}" }
        throw UpdateException(aggregateErrorKind(errors), errors, diagnostics, lastCause)
    }
    /**
     * 拉取发行版列表，汇总从 [currentVersion] 到最新版之间跨越的所有版本中文更新说明；
     * 若列表接口不可用则自动回退到单版 /latest 接口。
     */
    fun check(currentVersion: String): Release = trySources { s ->
        val list = runCatching { parseReleases(getCached(s.name + "_list", s.releasesApi)) }.getOrNull().orEmpty()
        if (list.isNotEmpty()) {
            val sorted = list.sortedWith { a, b -> compareVersions(b.version, a.version) }
            val top = sorted.first()
            val newer = sorted.filter { isNewer(it.version, currentVersion) }
            val sections = newer.mapNotNull { r ->
                r.notes.takeIf { it.isNotBlank() }?.let { VersionNotes(r.tag, it) }
            }
            return@trySources top.copy(changelog = sections)
        }
        val single = parseLatest(getCached(s.name + "_latest", s.latestApi)) ?: throw ServerResponseException("返回内容不对")
        val sections = if (isNewer(single.version, currentVersion) && single.notes.isNotBlank()) {
            listOf(VersionNotes(single.tag, single.notes))
        } else emptyList()
        single.copy(changelog = sections)
    }

    fun download(r: Release, onProgress: (Float) -> Unit): File =
        downloadWithProgress(r) { p -> p.fraction?.let(onProgress) }

    fun downloadWithProgress(r: Release, onProgress: (DownloadProgress) -> Unit): File {
        if (!isValidTag(r.tag)) throw UpdateException(ErrorKind.ServerError, emptyList(), "版本号格式不对")
        dir.mkdirs()
        val out = File(dir, r.apkName)
        val part = File(dir, r.apkName + ".part")
        if (!isConfinedTo(out, dir) || !isConfinedTo(part, dir)) {
            throw UpdateException(ErrorKind.StorageFailure, emptyList(), "文件路径非法")
        }
        dir.listFiles()?.filter { it.isFile && it.name != out.name }?.forEach { it.delete() }
        val errors = mutableListOf<SourceError>()
        var lastCause: Throwable? = null
        var waitSec: Long? = null
        for (round in 0..1) {
            if (round == 1) {
                // 只有被限流才值得等一下再试，其他失败马上再来也一样
                pause((waitSec ?: break).coerceIn(MIN_WAIT_SEC, MAX_WAIT_SEC) * 1000)
            }
            for (route in routes(r, retry = round == 1)) {
                try {
                    val file = fetchVerified(route, out, part, onProgress)
                    lastRoute = (errors.map { "${it.source}:${it.detail}" } + route.name).joinToString(" > ")
                    return file
                } catch (e: Exception) {
                    lastCause = e
                    errors += SourceError(route.name, classifyError(e), e.message ?: e.javaClass.simpleName)
                    if (e is HttpStatusException && e.code == 429) waitSec = maxOf(waitSec ?: 0, e.retryAfterSec ?: DEFAULT_WAIT_SEC)
                    // 存不下换线路也没用
                    if (e is StorageException) break
                }
            }
            if (errors.lastOrNull()?.kind == ErrorKind.StorageFailure) break
        }
        part.delete()
        throw UpdateException(aggregateErrorKind(errors), errors, errors.joinToString("；") { "${it.source}：${it.detail}" }, lastCause)
    }

    /** [urls] 返回安装包和校验文件的地址；接口线路要先查附件编号，所以用到时才算 */
    private class Route(val name: String, val urls: () -> Pair<String, String>)

    /** 等过之后只重试会限流的那个源，不再等一遍连不上的 GitHub */
    private fun routes(r: Release, retry: Boolean): List<Route> = sources.filter { !retry || it.apiDownload }.flatMap { s ->
        val page = Route(s.name) {
            val base = s.downloadBase.toHttpUrl().newBuilder().addPathSegment(r.tag).build()
            base.newBuilder().addPathSegment(r.apkName).build().toString() to base.newBuilder().addPathSegment("${r.apkName}.sha256").build().toString()
        }
        if (s.apiDownload) listOf(page, Route("${s.name} 接口") { attachmentUrls(s, r) }) else listOf(page)
    }

    private fun attachmentUrls(s: Source, r: Release): Pair<String, String> {
        val api = s.latestApi.removeSuffix("/latest")
        val id = parseId(get("$api/tags/${r.tag}")) ?: throw ServerResponseException("找不到发行版")
        val files = parseAttachments(get("$api/$id/attach_files?per_page=100"))
        fun url(name: String) = "$api/$id/attach_files/${files[name] ?: throw ServerResponseException("找不到安装包")}/download"
        return url(r.apkName) to url("${r.apkName}.sha256")
    }

    private fun fetchVerified(route: Route, out: File, part: File, onProgress: (DownloadProgress) -> Unit): File {
        val (url, shaUrl) = route.urls()
        val expected = parseSha(get(shaUrl)) ?: throw ChecksumException("校验文件格式不对")
        if (out.exists() && sha256(out) == expected) {
            val size = out.length()
            return out.also { onProgress(DownloadProgress(1f, size, size)) }
        }
        val actual = fetchTo(url, part, onProgress)
        if (actual != expected) {
            part.delete()
            throw ChecksumException("文件校验不一致")
        }
        out.delete()
        if (!part.renameTo(out)) throw StorageException("保存失败")
        return out
    }

    private fun getCached(cacheName: String, url: String): String {
        val key = cacheName.lowercase().filter { it.isLetterOrDigit() || it == '_' }
        val bodyFile = File(metaDir, "$key.json")
        val tagFile = File(metaDir, "$key.etag")
        val etag = if (bodyFile.exists() && tagFile.exists()) runCatching { tagFile.readText() }.getOrNull() else null
        val req = Request.Builder().url(url).header("Accept", "application/json")
            .apply { if (!etag.isNullOrEmpty()) header("If-None-Match", etag) }.build()
        http.newCall(req).execute().use { resp ->
            if (resp.code == 304 && etag != null) return bodyFile.readText()
            if (!resp.isSuccessful) throw statusError(resp)
            val text = resp.body?.string() ?: throw ServerResponseException("空响应")
            val newTag = resp.header("ETag")
            runCatching {
                metaDir.mkdirs()
                if (newTag.isNullOrEmpty()) { tagFile.delete(); bodyFile.delete() }
                else { bodyFile.writeText(text); tagFile.writeText(newTag) }
            }
            return text
        }
    }

    private fun statusError(resp: okhttp3.Response) = HttpStatusException(resp.code, resp.header("Retry-After")?.trim()?.toLongOrNull())

    private fun get(url: String): String =
        http.newCall(Request.Builder().url(url).header("Accept", "application/json").build()).execute().use { resp ->
            if (!resp.isSuccessful) throw statusError(resp)
            resp.body?.string() ?: throw ServerResponseException("空响应")
        }

    private fun fetchTo(url: String, file: File, onProgress: (DownloadProgress) -> Unit): String =
        http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw statusError(resp)
            val body = resp.body ?: throw ServerResponseException("空响应")
            val total = body.contentLength()
            val md = MessageDigest.getInstance("SHA-256")
            var read = 0L
            var lastPct = -1
            var lastReportedBytes = 0L
            if (total <= 0) {
                onProgress(DownloadProgress(null, 0L, total))
            }
            body.byteStream().use { input ->
                val output = try {
                    file.outputStream()
                } catch (e: IOException) {
                    throw StorageException(e.message ?: "无法写入文件", e)
                }
                output.use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        try {
                            out.write(buf, 0, n)
                        } catch (e: IOException) {
                            throw StorageException(e.message ?: "写入失败", e)
                        }
                        md.update(buf, 0, n)
                        read += n
                        if (total > 0) {
                            val pct = ((read * 100) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(DownloadProgress(pct / 100f, read, total))
                            }
                        } else if (read - lastReportedBytes >= 64 * 1024L) {
                            lastReportedBytes = read
                            onProgress(DownloadProgress(null, read, total))
                        }
                    }
                }
            }
            if (total <= 0 && read > lastReportedBytes) {
                onProgress(DownloadProgress(null, read, total))
            }
            md.digest().toHex()
        }

    companion object {
        private const val DEFAULT_WAIT_SEC = 5L
        private const val MIN_WAIT_SEC = 3L
        private const val MAX_WAIT_SEC = 20L

        fun classifyError(e: Throwable): ErrorKind = when (e) {
            is UpdateException -> e.kind
            is StorageException, is FileNotFoundException -> ErrorKind.StorageFailure
            is ChecksumException -> ErrorKind.ChecksumMismatch
            is HttpStatusException -> if (e.code == 429) ErrorKind.RateLimited else ErrorKind.ServerError
            is ServerResponseException -> ErrorKind.ServerError
            is SocketTimeoutException, is InterruptedIOException -> ErrorKind.Timeout
            is UnknownHostException, is ConnectException, is NoRouteToHostException, is SocketException, is SSLException -> ErrorKind.NetworkUnreachable
            is IOException -> {
                val msg = e.message.orEmpty()
                when {
                    msg.contains("ENOSPC", ignoreCase = true) || msg.contains("No space", ignoreCase = true) -> ErrorKind.StorageFailure
                    msg.contains("timeout", ignoreCase = true) || msg.contains("timed out", ignoreCase = true) -> ErrorKind.Timeout
                    else -> ErrorKind.NetworkUnreachable
                }
            }
            else -> ErrorKind.ServerError
        }

        internal fun aggregateErrorKind(errors: List<SourceError>): ErrorKind {
            if (errors.isEmpty()) return ErrorKind.ServerError
            val kinds = errors.map { it.kind }
            return when {
                ErrorKind.StorageFailure in kinds -> ErrorKind.StorageFailure
                ErrorKind.ChecksumMismatch in kinds -> ErrorKind.ChecksumMismatch
                ErrorKind.RateLimited in kinds -> ErrorKind.RateLimited
                ErrorKind.ServerError in kinds -> ErrorKind.ServerError
                ErrorKind.Timeout in kinds -> ErrorKind.Timeout
                else -> ErrorKind.NetworkUnreachable
            }
        }
        val DEFAULT_SOURCES = listOf(
            Source(
                "Gitee",
                "https://gitee.com/api/v5/repos/xiayuryan/xyzcar/releases/latest",
                "https://gitee.com/xiayuryan/xyzcar/releases/download",
                apiDownload = true,
            ),
            Source(
                "GitHub",
                "https://api.github.com/repos/xiayu1996/xyzcar/releases/latest",
                "https://github.com/xiayu1996/xyzcar/releases/download",
            ),
        )

        private val json = Json { ignoreUnknownKeys = true }

        fun parseLatest(text: String): Release? = runCatching {
            parseReleaseObj(json.parseToJsonElement(text).jsonObject)
        }.getOrNull()

        fun parseReleases(text: String): List<Release> = runCatching {
            val arr = json.parseToJsonElement(text) as? JsonArray ?: return emptyList()
            arr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                if (o["draft"]?.jsonPrimitive?.booleanOrNull == true || o["prerelease"]?.jsonPrimitive?.booleanOrNull == true) return@mapNotNull null
                parseReleaseObj(o)
            }
        }.getOrDefault(emptyList())

        internal fun parseId(text: String): Long? = runCatching { json.parseToJsonElement(text).jsonObject["id"]?.jsonPrimitive?.longOrNull }.getOrNull()

        /** 附件名 → 编号 */
        internal fun parseAttachments(text: String): Map<String, Long> = runCatching {
            (json.parseToJsonElement(text) as JsonArray).mapNotNull { el ->
                val o = el.jsonObject
                val id = o["id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
                (o["name"]?.jsonPrimitive?.content ?: return@mapNotNull null) to id
            }.toMap()
        }.getOrDefault(emptyMap())

        private val VALID_TAG = Regex("\\Av\\d+\\.\\d+\\.\\d+\\z")

        fun isValidTag(tag: String): Boolean = VALID_TAG.matches(tag)

        internal fun isConfinedTo(file: File, baseDir: File): Boolean =
            file.canonicalFile.parentFile == baseDir.canonicalFile

        private fun parseReleaseObj(o: JsonObject): Release? {
            val tag = o["tag_name"]?.jsonPrimitive?.content?.takeIf(::isValidTag) ?: return null
            val raw = o["body"]?.jsonPrimitive?.content.orEmpty()
            return Release(tag, cleanNotes(raw, tag))
        }

        /** 按数字逐段比较：0.0.10 > 0.0.9 */
        fun compareVersions(remote: String, current: String): Int {
            val a = remote.removePrefix("v").split('.').map { it.toIntOrNull() ?: 0 }
            val b = current.removePrefix("v").split('.').map { it.toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(a.size, b.size)) {
                val d = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
                if (d != 0) return d
            }
            return 0
        }

        fun isNewer(remote: String, current: String): Boolean = compareVersions(remote, current) > 0

        fun parseSha(text: String): String? = Regex("^[0-9a-fA-F]{64}").find(text.trim())?.value?.lowercase()

        private val HAS_CJK = Regex("[\\u4e00-\\u9fff]")
        private val COMMIT_PREFIX = Regex("^(feat|fix|perf|refactor)(?:\\([^)]*\\))?!?:\\s*", RegexOption.IGNORE_CASE)

        /** 已发布的早期英文 Release 中文摘要兜底，保证跨老版本升级也能用中文清晰呈现 */
        private val HISTORICAL_CN_NOTES = mapOf(
            "v0.1.3" to "• 修复：向下兼容 Android 7.0+（覆盖老款 DiLink 1.0/2.0 车机）\n• 修复：启用 V1 + V2 双签名，解决部分车机安装提示安装包无法解析",
            "v0.1.2" to "• 新增：多车型分辨率自动密度适配，解决 2K/3K 车机文字与图标偏小\n• 优化：「显示大小」升级为全局 5 档协同缩放\n• 优化：超宽带鱼屏、准方形大窗与分屏排版自适应",
            "v0.1.1" to "• 新增：全屏播放页右侧「播放列表」面板\n• 优化：全屏播放页默认展示文字稿、氛围背景与播放按钮微动效\n• 优化：精简各页面冗余提示文案",
            "v0.1.0" to "• 优化：发现页与推荐页定位分离，推荐支持 19 个官方分类分页\n• 修复：车机播放进度与手机端收听历史双向同步\n• 优化：全屏播放页外环进度与纯图标操作栏",
        )

        /** 清理 Release 说明：保留中文分类与列表项；历史纯英文 commit 列表自动转中文摘要或前缀本地化 */
        fun cleanNotes(body: String, tag: String = ""): String {
            if (tag.isNotEmpty() && !HAS_CJK.containsMatchIn(body)) {
                HISTORICAL_CN_NOTES[tag]?.let { return it }
            }
            return body.lines()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("**Full Changelog") && !it.startsWith("## What's Changed") }
                .mapNotNull { line ->
                    when {
                        line.startsWith("### ") -> line.removePrefix("### ").trim().takeIf { it.isNotEmpty() }?.let { "【$it】" }
                        line.startsWith("#") -> null
                        else -> {
                            val stripped = line.replace(Regex(" by @\\S+ in \\S+$"), "").replace(Regex("^[*-]\\s+"), "")
                            val localized = COMMIT_PREFIX.replace(stripped) { m ->
                                when (m.groupValues[1].lowercase()) {
                                    "feat" -> "新增："
                                    "fix" -> "修复："
                                    "perf" -> "优化："
                                    else -> "调整："
                                }
                            }
                            "• $localized"
                        }
                    }
                }
                .joinToString("\n")
        }

        fun sha256(f: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            f.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().toHex()
        }

        private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

        fun canInstall(ctx: Context) =
            android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O || ctx.packageManager.canRequestPackageInstalls()

        /** 侧载时通常是车机的文件管理 */
        fun selfInstaller(ctx: Context): String? = runCatching {
            val pm = ctx.packageManager
            if (android.os.Build.VERSION.SDK_INT >= 30) pm.getInstallSourceInfo(ctx.packageName).let { it.initiatingPackageName ?: it.installingPackageName }
            else @Suppress("DEPRECATION") pm.getInstallerPackageName(ctx.packageName)
        }.getOrNull()

        private val SYSTEM_INSTALLERS = Regex("packageinstaller|^android$|^com\\.android\\.shell$")
        private val FILE_MANAGER_PKG = Regex("file(manager|explorer|browser)|documentsui", RegexOption.IGNORE_CASE)

        /** 比亚迪车机只给自带的文件管理开了安装权限，本应用自己装不了（设置里也没有开关） */
        fun fileManagerIntent(ctx: Context): Intent? = runCatching {
            val pm = ctx.packageManager
            selfInstaller(ctx)?.takeUnless { SYSTEM_INSTALLERS.containsMatchIn(it) }?.let { pm.getLaunchIntentForPackage(it) }
                ?.let { return@runCatching it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            pm.queryIntentActivitiesCompat(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .firstOrNull { it.loadLabel(pm).contains("文件") || FILE_MANAGER_PKG.containsMatchIn(it.activityInfo.packageName) }
                ?.let { Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(it.activityInfo.packageName, it.activityInfo.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        }.getOrNull()

        fun installIntent(ctx: Context, apk: File): Intent =
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(FileProvider.getUriForFile(ctx, "${ctx.packageName}.updates", apk), "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
