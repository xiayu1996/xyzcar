package com.ryan.xyzcar.probe

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * 比亚迪语音助手的两种登记方式：连接 AUTOVOICE_MEDIA_REGISTER 服务（新），FUNCTION_UPDATE 广播（旧）。
 * 协议要点来自 NeriPlayer_BYD、Byd-Lx、denza-lab 的公开记录，代码自写；两份记录对回调编号说法不一，
 * 所以按内容判断，并把原始编号记进报告。
 */
class BydVoice(private val ctx: Context) {
    val pkg: String = systemProperty("persist.sys.autovoice.pkgName").ifEmpty { Known.BYD_VOICE }

    data class Registration(val ok: Boolean, val service: String, val detail: String)

    private var binding: Binding? = null
    private var receiver: BroadcastReceiver? = null
    private var closed = false
    @Volatile private var callback: IBinder? = null
    val hasCallback: Boolean get() = callback != null

    /** 不能在主线程调用 */
    @Synchronized
    fun register(waitMs: Long): Registration {
        val intent = Intent(REGISTER).setPackage(pkg)
        val info = ctx.packageManager.queryIntentServices(intent, 0).firstOrNull()?.serviceInfo
            ?: return Registration(false, "none", "-")
        val service = info.name.substringAfterLast('.') + (if (info.exported) "" else ",private") + (info.permission?.let { ",perm:$it" } ?: "")
        val b = Binding.open(ctx, intent, waitMs)
        binding = b
        val binder = b.binder ?: return Registration(false, service, b.state).also { b.close(); binding = null }
        val detail = call(binder, 1) {
            it.writeString(ctx.packageName)
            it.writeIntArray(intArrayOf(MEDIA_TYPE_MUSIC))
            it.writeStrongBinder(listener)
        }
        return Registration(detail == "ok", service, detail)
    }

    @Synchronized
    fun unregister(): String {
        closed = true
        receiver?.let { ctx.unregisterReceiver(it) }
        receiver = null
        callback = null
        val b = binding ?: return "none"
        binding = null
        val r = b.binder?.let { call(it, 4) { p -> p.writeString(ctx.packageName) } } ?: b.state
        b.close()
        return r
    }

    /** 旧方式没有已知的注销办法，只在新方式不行时使用 */
    @Synchronized
    fun registerOldWay() {
        if (closed || receiver != null) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) = onBroadcast(i)
        }
        val filter = IntentFilter().apply { BROADCASTS.forEach(::addAction) }
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(r, filter, Context.RECEIVER_EXPORTED)
        else @SuppressLint("UnspecifiedRegisterReceiverFlag") ctx.registerReceiver(r, filter)
        receiver = r
        ctx.sendBroadcast(
            Intent("com.byd.action.FUNCTION_UPDATE").setPackage(pkg)
                .putExtra("EXTRA_PACKAGE_NAME", ctx.packageName)
                .putExtra("EXTRA_APPLICATION_TYPE", "MUSIC")
                .putExtra("ISCONTROL", "TRUE")
                .putExtra("EXTRA_SERVICE_NAME", ToneService::class.java.name),
        )
        Probe.report.put("voice.old", "sent", 1)
    }

    private fun onBroadcast(i: Intent) {
        val action = i.action.orEmpty()
        val extras = i.extras ?: Bundle.EMPTY
        if (action == OLD_RESULT) {
            Probe.report.put("voice.old", "result:" + extras.keySet().joinToString(",") { k -> "$k:${text(extras, k)}" }, 0)
            return
        }
        val short = action.removePrefix("com.byd.action.AUTOVOICE_").removePrefix("cn.kuwo.kwmusicauto.action.")
        val method = extras.keySet().firstOrNull { it.endsWith("_METHOD") }?.let { text(extras, it) }
        val named = extras.keySet().any { SAMPLE in text(extras, it) }
        Probe.report.put("voice.in.$short", (method ?: "-") + ":" + extras.keySet().joinToString("+"), 0)
        val query = action.endsWith("_QUERY")
        if (method != null) {
            ctx.sendBroadcast(Intent(COMMON_RESULT).setPackage(pkg).putExtra("mediaApp", ctx.packageName).putExtra("result", answer(method)))
        }
        Probe.emit(Event("broadcast", method ?: short, pkg, named, query))
    }

    private val listener = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code !in FIRST_CALL_TRANSACTION..LAST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
            data.enforceInterface(LISTENER)
            val at = data.dataPosition()
            val remote = try { data.readStrongBinder() } catch (_: RuntimeException) { null }
            if (remote != null) {
                callback = remote
                Probe.report.put("voice.code$code", "callback", 1)
            } else {
                data.setDataPosition(at)
                val method = data.readString().orEmpty()
                val arg = data.readString().orEmpty()
                onCommand(code, method, arg)
            }
            reply?.writeNoException()
            return true
        }
    }

    private fun onCommand(code: Int, method: String, arg: String) {
        val query = method.startsWith("get")
        // 只记参数名，不记说了什么
        val keys = try { JSONObject(arg).keys().asSequence().joinToString("+") } catch (_: JSONException) { if (arg.isEmpty()) "-" else "text" }
        Probe.report.put((if (query) "voice.ask." else "voice.cmd.") + method.take(40), "code$code:$keys", if (query) 2 else 0)
        Probe.emit(Event("voice", method, pkg, SAMPLE in arg, query))
        val cb = callback ?: return
        Thread {
            val r = call(cb, 1, CALLBACK) { it.writeString(ctx.packageName); it.writeString(answer(method)) }
            if (r != "ok") Probe.report.put("voice.reply", r, 1)
        }.start()
    }

    private fun answer(method: String): String {
        val msg: Any = when (method) {
            "getSupportMediaTypes" -> JSONArray().put(MEDIA_TYPE_MUSIC)
            "getSupportMediaSource" -> JSONArray().put(12)
            "getSupportPatterns" -> JSONArray().put("CYCLE")
            "getCurPattern" -> "CYCLE"
            "getPlayStatus" -> JSONObject().put("playStatus", 0)
            "getPlayState" -> JSONObject().put("playStatus", 0).put("mediaType", MEDIA_TYPE_MUSIC).put("mediaSource", 12)
            "getPlayTime" -> JSONObject().put("time", 0)
            "getPlayContent" -> JSONObject().put("name", ToneService.TITLE).put("artist", ToneService.ARTIST).put("album", "")
            else -> ""
        }
        return JSONObject().put("action", method).put("code", 0).put("msg", msg).toString()
    }

    private fun call(binder: IBinder, code: Int, token: String = SERVICE, write: (Parcel) -> Unit): String {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(token)
            write(data)
            if (!binder.transact(code, data, reply, 0)) return "unsupported"
            reply.readException()
            "ok"
        } catch (e: Exception) {
            AutoCheck.describe(e)
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    companion object {
        /** 请用户说的节目名，只用来判断指令里有没有带上它 */
        const val SAMPLE = "日谈公园"
        private const val MEDIA_TYPE_MUSIC = 1001
        private const val REGISTER = "com.byd.action.AUTOVOICE_MEDIA_REGISTER"
        private const val OLD_RESULT = "com.byd.action.FUNCTION_UPDATE_RESULT"
        private const val COMMON_RESULT = "com.byd.action.AUTOVOICE_COMMON_RESULT"
        private const val SERVICE = "com.bydsdk.autovoice.IBydMediaAIDL"
        private const val LISTENER = "com.bydsdk.autovoice.IBydMediaListener"
        private const val CALLBACK = "com.bydsdk.autovoice.IBydMediaCallback"
        private val BROADCASTS = listOf(OLD_RESULT) +
            listOf("COMMON_CONTROL", "COMMON_OPERATION", "COMMON_QUERY", "SEARCH", "SEARCH_PLUS", "PLAY_RANDOM", "PLAY_LATELY", "RECOMMEND", "JUMP_TO")
                .map { "com.byd.action.AUTOVOICE_$it" } +
            // 有车友记录部分车机按酷我的格式广播点播指令，这里只听
            listOf("PLAY_MUSIC", "SEARCH_MUSIC").map { "cn.kuwo.kwmusicauto.action.$it" }

        @Suppress("DEPRECATION")
        private fun text(b: Bundle, k: String): String = b.get(k)?.toString().orEmpty()

        @SuppressLint("PrivateApi")
        private fun systemProperty(name: String): String = try {
            Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as? String ?: ""
        } catch (_: ReflectiveOperationException) {
            ""
        }
    }
}
