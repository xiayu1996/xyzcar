package com.ryan.xyzcar.data

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.IBinder
import android.os.Parcel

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
    private const val UNION_AM = "android.app.UnionActivityManager"

    private fun err(t: Throwable) = (t as? java.lang.reflect.InvocationTargetException)?.targetException?.let { "${it.javaClass.simpleName}:${it.message.orEmpty()}" }
        ?: "${t.javaClass.simpleName}:${t.message.orEmpty()}"

    data class Transactions(val all: Map<String, Int>, val error: String?)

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

    fun isSupportSplit(pkg: String, ctx: Context? = null): String {
        val names = transactions().all.keys.filter { Regex("(?i)^is\\w*support\\w*split").containsMatchIn(it) }
        if (names.size != 1) {
            if (ctx != null) unionCallAll(ctx, "isSupportSplit", pkg).firstOrNull()?.let { return "union:${it.second}" }
            return "unresolved(candidates=${names.size})"
        }
        return callWithPackage(names[0], pkg, replyInt = true).fold({ "${it ?: "not_called"}" }, { "error:" + err(it) })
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

    /** 小迪的默认应用设置，值是包名 */
    fun readSwitch(ctx: Context, key: String): String? = runCatching {
        ctx.contentResolver.query(PERSON_BEAN, arrayOf("VALUE"), "SETTING=?", arrayOf(key), null)?.use { c ->
            if (c.count == 1 && c.moveToFirst()) c.getString(0).orEmpty() else null
        }
    }.getOrNull()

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
}
