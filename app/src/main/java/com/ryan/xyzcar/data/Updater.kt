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
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Gitee 优先（国内稳定），失败再用 GitHub；安装包必须和 CI 同时发布的 .sha256 一致才允许安装 */
class Updater(
    private val http: OkHttpClient,
    private val dir: File,
    private val sources: List<Source> = DEFAULT_SOURCES,
) {
    data class Source(
        val name: String,
        val latestApi: String,
        val downloadBase: String,
        val releasesApi: String = latestApi.removeSuffix("/latest") + "?per_page=20",
    )

    data class VersionNotes(val tag: String, val notes: String)

    data class Release(val tag: String, val notes: String, val changelog: List<VersionNotes> = emptyList()) {
        val version get() = tag.removePrefix("v")
        val apkName get() = "xyzcar-$version.apk"
    }

    /** 各源上次的 ETag 和内容，用于 If-None-Match / 304 */
    private val metaDir = File(dir, "meta")

    fun latest(): Release {
        val errors = mutableListOf<String>()
        for (s in sources) {
            try {
                return parseLatest(getCached(s.name + "_latest", s.latestApi)) ?: throw IOException("返回内容不对")
            } catch (e: Exception) {
                errors += "${s.name}：${e.message ?: e.javaClass.simpleName}"
            }
        }
        throw IOException(errors.joinToString("；"))
    }

    /**
     * 拉取发行版列表，汇总从 [currentVersion] 到最新版之间跨越的所有版本中文更新说明；
     * 若列表接口不可用则自动回退到单版 /latest 接口。
     */
    fun check(currentVersion: String): Release {
        val errors = mutableListOf<String>()
        for (s in sources) {
            try {
                val list = runCatching { parseReleases(getCached(s.name + "_list", s.releasesApi)) }.getOrNull().orEmpty()
                if (list.isNotEmpty()) {
                    val sorted = list.sortedWith { a, b -> compareVersions(b.version, a.version) }
                    val top = sorted.first()
                    val newer = sorted.filter { isNewer(it.version, currentVersion) }
                    val sections = newer.mapNotNull { r ->
                        r.notes.takeIf { it.isNotBlank() }?.let { VersionNotes(r.tag, it) }
                    }
                    return top.copy(changelog = sections)
                }
                val single = parseLatest(getCached(s.name + "_latest", s.latestApi)) ?: throw IOException("返回内容不对")
                val sections = if (isNewer(single.version, currentVersion) && single.notes.isNotBlank()) {
                    listOf(VersionNotes(single.tag, single.notes))
                } else emptyList()
                return single.copy(changelog = sections)
            } catch (e: Exception) {
                errors += "${s.name}：${e.message ?: e.javaClass.simpleName}"
            }
        }
        throw IOException(errors.joinToString("；"))
    }

    fun download(r: Release, onProgress: (Float) -> Unit): File {
        dir.mkdirs()
        val out = File(dir, r.apkName)
        dir.listFiles()?.filter { it.isFile && it.name != out.name }?.forEach { it.delete() }
        val errors = mutableListOf<String>()
        for (s in sources) {
            try {
                val url = "${s.downloadBase}/${r.tag}/${r.apkName}"
                val expected = parseSha(get("$url.sha256")) ?: throw IOException("校验文件格式不对")
                if (out.exists() && sha256(out) == expected) return out.also { onProgress(1f) }
                val part = File(dir, r.apkName + ".part")
                val actual = fetchTo(url, part, onProgress)
                if (actual != expected) {
                    part.delete()
                    throw IOException("文件校验不一致")
                }
                out.delete()
                if (!part.renameTo(out)) throw IOException("保存失败")
                return out
            } catch (e: Exception) {
                errors += "${s.name}：${e.message ?: e.javaClass.simpleName}"
            }
        }
        throw IOException(errors.joinToString("；"))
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
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val text = resp.body?.string() ?: throw IOException("空响应")
            val newTag = resp.header("ETag")
            runCatching {
                metaDir.mkdirs()
                if (newTag.isNullOrEmpty()) { tagFile.delete(); bodyFile.delete() }
                else { bodyFile.writeText(text); tagFile.writeText(newTag) }
            }
            return text
        }
    }

    private fun get(url: String): String =
        http.newCall(Request.Builder().url(url).header("Accept", "application/json").build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            resp.body?.string() ?: throw IOException("空响应")
        }

    private fun fetchTo(url: String, file: File, onProgress: (Float) -> Unit): String =
        http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("空响应")
            val total = body.contentLength()
            val md = MessageDigest.getInstance("SHA-256")
            var read = 0L
            var lastPct = -1
            body.byteStream().use { input ->
                file.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        md.update(buf, 0, n)
                        read += n
                        if (total > 0) {
                            val pct = (read * 100 / total).toInt()
                            if (pct != lastPct) { lastPct = pct; onProgress(pct / 100f) }
                        }
                    }
                }
            }
            md.digest().toHex()
        }

    companion object {
        val DEFAULT_SOURCES = listOf(
            Source(
                "Gitee",
                "https://gitee.com/api/v5/repos/xiayuryan/xyzcar/releases/latest",
                "https://gitee.com/xiayuryan/xyzcar/releases/download",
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

        private fun parseReleaseObj(o: JsonObject): Release? {
            val tag = o["tag_name"]?.jsonPrimitive?.content?.takeIf { it.startsWith("v") } ?: return null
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
