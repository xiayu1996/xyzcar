package com.ryan.xyzcar.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.IBinder
import android.os.Parcel
import android.provider.Settings
import java.io.File

/**
 * 思路来自 denza-lab 对 DiLink 5.1 固件的记录，代码自写。
 * 事务编号只按方法名从 IActivityTaskManager$Stub 解析，解析不到就不调用，绝不写死；
 * UnionActivityManager 只调 get / is 只读方法，唯一的写入是 setSplitScreenPersistentApp。
 * 实车（Di150 / Android 14）：meta-data 让 7 分屏可用，setSplitScreenPersistentApp 让 3 分屏可用。
 */
object BydBridge {
    const val VOICE_PKG = "com.byd.autovoice"
    const val MUSIC_SWITCH = "MUSIC_SWITCH"
    const val APPLE_MUSIC = "com.apple.android.music"
    private val PERSON_BEAN: Uri = Uri.parse("content://$VOICE_PKG/PersonBean")
    private val PKG = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
    private val PKG_IN_TEXT = Regex("\\b(?:com|cn|tv|net|org|io)\\.[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+")
    private const val UNION_AM = "android.app.UnionActivityManager"

    private fun err(t: Throwable) = (t as? java.lang.reflect.InvocationTargetException)?.targetException?.let { "${it.javaClass.simpleName}:${it.message.orEmpty()}" }
        ?: "${t.javaClass.simpleName}:${t.message.orEmpty()}"

    data class Transactions(val all: Map<String, Int>, val error: String?) {
        val split: Map<String, Int> get() = all.filterKeys { SPLIT_NAME.containsMatchIn(it) }
    }

    private val SPLIT_NAME = Regex("(?i)split|multi|ivi|area|union|byd")

    fun transactions(): Transactions = runCatching {
        val stub = Class.forName("android.app.IActivityTaskManager\$Stub")
        val fields = stub.declaredFields.filter { it.name.startsWith("TRANSACTION_") }
        if (fields.isEmpty()) return@runCatching Transactions(emptyMap(), "fields_hidden")
        Transactions(fields.associate { f -> f.isAccessible = true; f.name.removePrefix("TRANSACTION_") to f.getInt(null) }.toSortedMap(), null)
    }.getOrElse { Transactions(emptyMap(), err(it)) }

    private fun activityTask(): IBinder? = Class.forName("android.os.ServiceManager")
        .getMethod("getService", String::class.java).invoke(null, "activity_task") as? IBinder

    private fun callWithPackage(method: String, pkg: String, replyInt: Boolean): Result<Int?> = runCatching {
        val code = transactions().all[method] ?: return Result.success(null)
        val binder = activityTask() ?: error("no activity_task binder")
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(binder.interfaceDescriptor ?: error("no descriptor"))
            data.writeString(pkg)
            check(binder.transact(code, data, reply, 0)) { "transact $method#$code rejected" }
            reply.readException()
            if (replyInt) reply.readInt() else 0
        } finally {
            data.recycle(); reply.recycle()
        }
    }

    private fun unionClass(): Class<*>? = runCatching { Class.forName(UNION_AM) }.getOrNull()

    private fun unionInstance(cls: Class<*>, ctx: Context): Any? =
        runCatching { cls.getMethod("getInstance", Context::class.java).invoke(null, ctx) }.getOrNull()

    private fun unionCallAll(ctx: Context, name: String, pkg: String = ctx.packageName, area: Int = 0): List<Pair<String, String>> {
        val cls = unionClass() ?: return emptyList()
        val inst by lazy { unionInstance(cls, ctx) }
        return cls.methods.filter { it.name == name }.map { m ->
            val sig = "$name(" + m.parameterTypes.joinToString(",") { it.simpleName } + ")"
            val args = m.parameterTypes.map { t ->
                when (t) {
                    Int::class.javaPrimitiveType, Int::class.javaObjectType -> area
                    String::class.java -> pkg
                    Context::class.java -> ctx
                    else -> return@map sig to "skip:param_${t.simpleName}"
                }
            }
            sig to runCatching {
                val target = if (java.lang.reflect.Modifier.isStatic(m.modifiers)) null else inst ?: error("no instance")
                describe(m.invoke(target, *args.toTypedArray()))
            }.getOrElse { "error:" + err(it) }
        }
    }

    private fun describe(v: Any?): String = when (v) {
        null -> "null"
        is Collection<*> -> "[" + v.joinToString(";") { describe(it) } + "]"
        is Array<*> -> "[" + v.joinToString(";") { describe(it) } + "]"
        is IntArray -> v.contentToString()
        is android.content.ComponentName -> v.flattenToShortString()
        else -> v.toString()
    }.replace('\n', ' ').take(800)

    fun unionSignatures(): List<Pair<String, String>> = listOf(UNION_AM, "android.view.UnionWindowManager").map { name ->
        val cls = runCatching { Class.forName(name) }.getOrNull()
        "sig.${name.substringAfterLast('.')}" to (cls?.methods?.filter { it.declaringClass == cls }
            ?.map { m -> m.name + "(" + m.parameterTypes.joinToString(",") { it.simpleName } + ")" + m.returnType.simpleName }
            ?.distinct()?.sorted()?.joinToString(" ") ?: "absent")
    }

    fun isSupportSplit(pkg: String, ctx: Context? = null): String {
        val names = transactions().all.keys.filter { Regex("(?i)^is\\w*support\\w*split").containsMatchIn(it) }
        if (names.size != 1) {
            if (ctx != null) unionCallAll(ctx, "isSupportSplit", pkg).firstOrNull()?.let { return "union:${it.second}" }
            return "unresolved(candidates=${names.size})"
        }
        return callWithPackage(names[0], pkg, replyInt = true).fold({ "${it ?: "not_called"}" }, { "error:" + err(it) })
    }

    /** 「选择分屏应用」列表大概率来自 getSplitScreenListByAreaId；Apple Music 在列表里、本应用不在，拿来对照 */
    fun splitProbe(ctx: Context): List<Pair<String, String>> {
        val tx = transactions()
        val out = mutableListOf(
            "split.meta" to splitMetaData(ctx),
            "split.tx.count" to (tx.error ?: tx.all.size.toString()),
            "split.tx.split" to tx.split.entries.joinToString(",") { "${it.key}#${it.value}" }.ifEmpty { "none" },
            "split.isSupportSplit.self" to isSupportSplit(ctx.packageName, ctx),
            "split.isSupportSplit.apple" to isSupportSplit(APPLE_MUSIC, ctx),
        )
        if (unionClass() == null) return out + ("split.union" to "absent") + splitSettings(ctx)
        out += unionCallAll(ctx, "getScreenAreaInfoForMulti").map { "split.union.${it.first}" to it.second }
        for (area in 0..5) out += unionCallAll(ctx, "getSplitScreenListByAreaId", area = area).map { "split.union.${it.first}[$area]" to it.second }
        for (pkg in listOf(ctx.packageName, APPLE_MUSIC)) {
            val who = if (pkg == ctx.packageName) "self" else "apple"
            for (name in listOf("isCanSplit", "getAppAreaIdForMulti")) out += unionCallAll(ctx, name, pkg).map { "split.union.${it.first}.$who" to it.second }
        }
        out += unionCallAll(ctx, "getLockActivityForMulti").map { "split.union.${it.first}" to it.second }
        return out + splitSettings(ctx)
    }

    fun addPersistentSplitApp(ctx: Context): String {
        var via = "tx"
        var r = callWithPackage("setSplitScreenPersistentApp", ctx.packageName, replyInt = false).fold(
            { if (it == null) "unresolved" else "ok" }, { "error:" + err(it) },
        )
        if (r == "unresolved") unionCallAll(ctx, "setSplitScreenPersistentApp").firstOrNull()?.let { via = "union"; r = it.second }
        DebugLog.kv("split", "persist", "via" to via, "result" to r, "isSupportSplit" to isSupportSplit(ctx.packageName, ctx))
        val ok = r == "ok" || (via == "union" && !r.startsWith("error") && !r.startsWith("skip"))
        return if (ok) "已请求（3 分屏可用；车机重启后需再打开本应用一次）" else "失败：$r"
    }

    fun splitSettings(ctx: Context): List<Pair<String, String>> {
        val r = ctx.contentResolver
        fun sys(k: String) = runCatching { Settings.System.getString(r, k) ?: "null" }.getOrElse { "error:${it.javaClass.simpleName}" }
        fun glob(k: String) = runCatching { Settings.Global.getString(r, k) ?: "null" }.getOrElse { "error:${it.javaClass.simpleName}" }
        return listOf("byd_smart_multi_primary_activity", "byd_smart_multi_second_activity", "byd_smart_multi_primary_position", "byd_smart_multi_split_window_mode")
            .map { "settings.system.$it" to sys(it) } +
            listOf("force_resizable_activities", "enable_freeform_support").map { "settings.global.$it" to glob(it) }
    }

    fun splitMetaData(ctx: Context): String = runCatching {
        val ai = ctx.packageManager.getApplicationInfoCompat(ctx.packageName, PackageManager.GET_META_DATA)
        val meta = ai.metaData ?: return@runCatching "absent"
        val key = "BYD_SUPPORT_SPLIT_ACTIVITY"
        formatMetaDataValue(
            containsKey = { meta.containsKey(key) },
            getInt = { meta.getInt(key, it) },
            getString = { meta.getString(key) },
            getBoolean = { meta.getBoolean(key, it) },
        )
    }.getOrElse { "error:${it.javaClass.simpleName}" }

    internal fun formatMetaDataValue(
        containsKey: () -> Boolean,
        getInt: (Int) -> Int,
        getString: () -> String?,
        getBoolean: (Boolean) -> Boolean,
    ): String {
        if (!containsKey()) return "absent"
        val intVal = getInt(Int.MIN_VALUE)
        if (intVal != Int.MIN_VALUE || getInt(Int.MAX_VALUE) == Int.MIN_VALUE) return "$intVal(Integer)"
        getString()?.let { return "$it(String)" }
        val boolVal = getBoolean(false)
        if (boolVal || !getBoolean(true)) return "$boolVal(Boolean)"
        return "absent"
    }

    /** 小迪的默认应用设置，值是包名 */
    fun readSwitch(ctx: Context, key: String): String? = runCatching {
        ctx.contentResolver.query(PERSON_BEAN, arrayOf("VALUE"), "SETTING=?", arrayOf(key), null)?.use { c ->
            if (c.count == 1 && c.moveToFirst()) c.getString(0).orEmpty() else null
        }
    }.getOrNull()

    /** 只照写包名、短数字、布尔；其他值只记长度和包名，因为个人设置里可能有地址、昵称 */
    fun voiceProbe(ctx: Context): List<Pair<String, String>> {
        val ver = runCatching { ctx.packageManager.getPackageInfoCompat(VOICE_PKG, 0).versionName ?: "?" }.getOrNull()
            ?: return listOf("voice.version" to "absent")
        val out = mutableListOf("voice.version" to ver)
        out += "voice.provider" to (runCatching { ctx.packageManager.resolveContentProviderCompat(VOICE_PKG, 0) }.getOrNull()?.let { "exported=${it.exported}" } ?: "absent")
        runCatching {
            ctx.contentResolver.query(PERSON_BEAN, arrayOf("SETTING", "VALUE"), null, null, null)?.use { c ->
                out += "voice.rows" to c.count.toString()
                while (c.moveToNext()) {
                    val k = c.getString(0) ?: continue
                    val v = c.getString(1).orEmpty()
                    out += "voice.row.$k" to when {
                        PKG.matches(v) -> v
                        v.length <= 5 && v.all { it.isDigit() || it == '-' } -> v
                        v == "true" || v == "false" -> v
                        else -> "len=${v.length}" + PKG_IN_TEXT.findAll(v).map { it.value }.distinct().joinToString(",").let { if (it.isEmpty()) "" else " pkgs=$it" }
                    }
                }
            } ?: run { out += "voice.rows" to "null_cursor" }
        }.onFailure { out += "voice.rows" to "error:" + err(it) }
        return out
    }

    data class MusicRoleResult(
        val confirmed: Boolean,
        val isSelf: Boolean,
        val currentPkg: String?,
        val currentLabel: String?,
        val message: String,
        val logReason: String,
    )

    internal fun fallbackAppLabel(pkg: String, selfPkg: String? = null): String = when {
        pkg.isBlank() -> "未设置"
        selfPkg != null && pkg == selfPkg -> "本应用"
        pkg == "com.byd.mediacenter" -> "媒体中心"
        pkg == "com.byd.localmusic" -> "本地音乐"
        pkg == APPLE_MUSIC -> "Apple Music"
        else -> "未知应用"
    }

    /** 通过 PackageManager 解析用户可读的应用名称；失败时回退到可读兜底文案，不向 UI 暴露原始包名 */
    fun resolveAppLabel(ctx: Context, pkg: String): String {
        if (pkg.isBlank()) return fallbackAppLabel(pkg, ctx.packageName)
        val resolved = runCatching {
            ctx.packageManager.getApplicationLabel(ctx.packageManager.getApplicationInfoCompat(pkg, 0)).toString()
        }.getOrNull()?.trim()
        if (!resolved.isNullOrEmpty() && !PKG.matches(resolved)) return resolved
        return fallbackAppLabel(pkg, ctx.packageName)
    }

    private fun writeSwitch(ctx: Context, key: String, expected: String, value: String): Boolean {
        require(PKG.matches(value))
        var error: String? = null
        val n = runCatching {
            ctx.contentResolver.update(PERSON_BEAN, ContentValues().apply { put("VALUE", value) }, "SETTING=? AND VALUE=?", arrayOf(key, expected))
        }.getOrElse { error = err(it); -1 }
        val back = readSwitch(ctx, key)
        DebugLog.kv("voice", "write", "key" to key, "from" to expected, "to" to value, "matched" to n, "readback" to back, "error" to error)
        return back == value
    }

    fun takeMusicRole(ctx: Context, store: LocalStore): MusicRoleResult = takeMusicRoleInternal(
        selfPkg = ctx.packageName,
        read = { readSwitch(ctx, MUSIC_SWITCH) },
        write = { expected, value -> writeSwitch(ctx, MUSIC_SWITCH, expected, value) },
        resolveLabel = { resolveAppLabel(ctx, it) },
        saveOriginal = { store.musicOriginal = it },
        log = { reason, extra -> DebugLog.kv("voice", "take_music", *buildList { add("result" to reason); addAll(extra) }.toTypedArray()) },
    )

    /** 只有当前仍是本应用时才恢复，避免覆盖用户在系统里另选的应用 */
    fun restoreMusicRole(ctx: Context, store: LocalStore): MusicRoleResult = restoreMusicRoleInternal(
        selfPkg = ctx.packageName,
        read = { readSwitch(ctx, MUSIC_SWITCH) },
        write = { expected, value -> writeSwitch(ctx, MUSIC_SWITCH, expected, value) },
        resolveLabel = { resolveAppLabel(ctx, it) },
        getOriginal = { store.musicOriginal },
        log = { reason, extra -> DebugLog.kv("voice", "restore_music", *buildList { add("result" to reason); addAll(extra) }.toTypedArray()) },
    )

    internal fun takeMusicRoleInternal(
        selfPkg: String,
        read: () -> String?,
        write: (expected: String, value: String) -> Boolean,
        resolveLabel: (String) -> String,
        saveOriginal: (String) -> Unit,
        log: (String, List<Pair<String, Any?>>) -> Unit = { _, _ -> },
    ): MusicRoleResult {
        val cur = read()
        if (cur == null) {
            log("read_failed", emptyList())
            return MusicRoleResult(
                confirmed = false,
                isSelf = false,
                currentPkg = null,
                currentLabel = null,
                message = "读不到小迪的默认音乐设置",
                logReason = "read_failed",
            )
        }
        val selfLabel = resolveLabel(selfPkg)
        if (cur == selfPkg) {
            log("already", listOf("current" to cur))
            return MusicRoleResult(
                confirmed = true,
                isSelf = true,
                currentPkg = cur,
                currentLabel = selfLabel,
                message = "当前已是$selfLabel",
                logReason = "already",
            )
        }
        if (PKG.matches(cur)) saveOriginal(cur)
        val prevLabel = resolveLabel(cur)
        val ok = write(cur, selfPkg)
        if (ok) {
            log("ok", listOf("from" to cur, "to" to selfPkg))
            val suffix = if (cur.isBlank()) "" else "（原来是 $prevLabel）"
            return MusicRoleResult(
                confirmed = true,
                isSelf = true,
                currentPkg = selfPkg,
                currentLabel = selfLabel,
                message = "已设为$selfLabel$suffix",
                logReason = "ok",
            )
        }
        log("write_failed", listOf("from" to cur, "to" to selfPkg))
        return MusicRoleResult(
            confirmed = false,
            isSelf = false,
            currentPkg = cur,
            currentLabel = prevLabel,
            message = "设置失败（系统未接受写入）",
            logReason = "write_failed",
        )
    }

    internal fun restoreMusicRoleInternal(
        selfPkg: String,
        read: () -> String?,
        write: (expected: String, value: String) -> Boolean,
        resolveLabel: (String) -> String,
        getOriginal: () -> String,
        log: (String, List<Pair<String, Any?>>) -> Unit = { _, _ -> },
    ): MusicRoleResult {
        val cur = read()
        if (cur == null) {
            log("read_failed", emptyList())
            return MusicRoleResult(
                confirmed = false,
                isSelf = false,
                currentPkg = null,
                currentLabel = null,
                message = "读不到小迪的默认音乐设置",
                logReason = "read_failed",
            )
        }
        if (cur != selfPkg) {
            val curLabel = resolveLabel(cur)
            log("skip", listOf("current" to cur))
            val msg = if (cur.isBlank()) "当前未设置默认音乐，无需恢复" else "当前已是 $curLabel，无需恢复"
            return MusicRoleResult(
                confirmed = true,
                isSelf = false,
                currentPkg = cur,
                currentLabel = curLabel,
                message = msg,
                logReason = "skip",
            )
        }
        val orig = getOriginal().ifEmpty { "com.byd.mediacenter" }
        val origLabel = resolveLabel(orig)
        val ok = write(cur, orig)
        if (ok) {
            log("ok", listOf("from" to cur, "to" to orig))
            return MusicRoleResult(
                confirmed = true,
                isSelf = false,
                currentPkg = orig,
                currentLabel = origLabel,
                message = "已恢复为 $origLabel",
                logReason = "ok",
            )
        }
        log("write_failed", listOf("from" to cur, "to" to orig))
        return MusicRoleResult(
            confirmed = false,
            isSelf = true,
            currentPkg = cur,
            currentLabel = resolveLabel(cur),
            message = "恢复失败（系统未接受写入）",
            logReason = "write_failed",
        )
    }

    /** localmusic 是海外固件的本地音乐，合作应用名单在它里面 */
    val MEDIA_PKGS = listOf("com.byd.mediacenter", "com.byd.localmusic", VOICE_PKG)
    private val MEDIA_ACTIONS = listOf(
        "byd.intent.action.START_MEDIA", "byd.intent.action.SWITCH_MEDIA_MODE",
        "byd.intent.action.HANDLE_MEDIA_KEY", "byd.intent.action.KILL_MEDIA_CENTER",
    )

    /** com.fce.* 是海外固件的助手包 */
    fun mediaProbe(ctx: Context): List<Pair<String, String>> {
        val pm = ctx.packageManager
        val out = mutableListOf<Pair<String, String>>()
        for (pkg in MEDIA_PKGS) {
            val short = pkg.substringAfterLast('.')
            val flags = PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS
            val pi = runCatching { pm.getPackageInfoCompat(pkg, flags) }.getOrNull()
            if (pi == null) { out += "media.$short" to "absent"; continue }
            val ai = pi.applicationInfo
            out += "media.$short.version" to "${pi.versionName}/${androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(pi)}"
            out += "media.$short.apk" to "${ai?.sourceDir} size=${ai?.sourceDir?.let { File(it).length() }} splits=${ai?.splitSourceDirs?.size ?: 0}"
            out += "media.$short.services" to pi.services.orEmpty().filter { it.exported }.joinToString(",") { "${it.name.removePrefix(pkg)}(${it.permission ?: "open"})" }.ifEmpty { "none" }
            out += "media.$short.receivers" to pi.receivers.orEmpty().filter { it.exported }.joinToString(",") { "${it.name.removePrefix(pkg)}(${it.permission ?: "open"})" }.ifEmpty { "none" }
            out += "media.$short.providers" to pi.providers.orEmpty().filter { it.exported }.joinToString(",") { "${it.authority}(r=${it.readPermission ?: "open"})" }.ifEmpty { "none" }
            val intents = AppProbe.readManifest(ctx, pkg)?.first?.joinToString(",") ?: "unreadable"
            intents.chunked(500).forEachIndexed { i, part -> out += "media.$short.intents.$i" to part }
        }
        for (a in MEDIA_ACTIONS) {
            out += "media.action.${a.substringAfterLast('.')}" to runCatching {
                pm.queryIntentServicesCompat(Intent(a), 0).joinToString(",") { "${it.serviceInfo.packageName}/${it.serviceInfo.name}(${it.serviceInfo.permission ?: "open"})" }
            }.getOrElse { "error:" + err(it) }.ifEmpty { "none" }
        }
        out += "media.browser_services" to runCatching {
            pm.queryIntentServicesCompat(Intent("android.media.browse.MediaBrowserService"), 0).map { it.serviceInfo.packageName }.distinct().sorted().joinToString(",")
        }.getOrElse { "error:" + err(it) }.ifEmpty { "none" }
        out += "media.fce_helpers" to runCatching {
            pm.queryIntentActivitiesCompat(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { it.activityInfo.packageName }.filter { it.startsWith("com.fce.") }.distinct().joinToString(",")
        }.getOrElse { "error:" + err(it) }.ifEmpty { "none" }
        return out
    }
}
