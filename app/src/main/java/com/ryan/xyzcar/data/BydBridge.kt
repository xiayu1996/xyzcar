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
    private const val MUSIC_SWITCH = "MUSIC_SWITCH"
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
    private fun readSwitch(ctx: Context, key: String): String? = runCatching {
        ctx.contentResolver.query(PERSON_BEAN, arrayOf("VALUE"), "SETTING=?", arrayOf(key), null)?.use { c ->
            if (c.count == 1 && c.moveToFirst()) c.getString(0).orEmpty() else null
        }
    }.getOrNull()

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

    /** v0.1.9 及以前能把小迪默认音乐改成本应用，实车没有作用，已去掉；以前改过的在升级后还原一次 */
    fun undoMusicRole(ctx: Context, store: LocalStore) {
        if (!store.labMusicRole) return
        val cur = readSwitch(ctx, MUSIC_SWITCH) ?: return
        val target = musicRestoreTarget(cur, ctx.packageName, store.musicOriginal)
        // 没写成就保留标记，下次启动再试
        if (target == null || writeSwitch(ctx, MUSIC_SWITCH, cur, target)) store.labMusicRole = false
    }

    /** 只有当前仍是本应用时才还原，不覆盖用户后来另选的应用 */
    internal fun musicRestoreTarget(current: String, self: String, original: String): String? =
        if (current != self) null else original.takeIf { PKG.matches(it) && it != self } ?: "com.byd.mediacenter"
}
