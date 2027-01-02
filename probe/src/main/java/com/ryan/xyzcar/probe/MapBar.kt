package com.ryan.xyzcar.probe

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import com.ryan.xyzcar.mapbar.MapBarProtocol

/** 连接播放条组件：声音由本工具放，播放信息由组件用小宇宙的包名给车机看 */
class MapBar(private val ctx: Context) {
    /** 几种配合方式，从最省事的开始试；[host] 本工具自己的媒体会话是否也开着，[silent] 组件是否也放静音 */
    enum class Mode(val host: Boolean, val silent: Boolean) {
        BOTH(true, false), BOTH_SILENT(true, true), ONLY(false, false), ONLY_SILENT(false, true)
    }

    private var binding: Binding? = null
    private var outbox: Messenger? = null
    private var closed = false
    @Volatile private var mode = Mode.BOTH

    private val inbox = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(m: Message) {
            if (closed || m.what != MapBarProtocol.MSG_COMMAND) return
            val action = m.data.getString(MapBarProtocol.COMMAND) ?: return
            when (action) { "play" -> ToneService.current?.setPlaying(true); "pause", "stop" -> ToneService.current?.setPlaying(false) }
            Probe.emit(Event(CHANNEL, action, m.data.getString(MapBarProtocol.FROM)))
        }
    })

    /** 不能在主线程调用 */
    @Synchronized
    fun open(waitMs: Long): String {
        if (closed) return "closed"
        val b = Binding.open(ctx, Intent(MapBarProtocol.ACTION).setClassName(MapBarProtocol.PKG, MapBarProtocol.SERVICE), waitMs)
        val remote = b.binder ?: return b.state.also { b.close() }
        binding = b
        outbox = Messenger(remote)
        ToneService.onState = ::push
        return "ok"
    }

    @Synchronized
    fun use(m: Mode) {
        if (closed) return
        mode = m
        ToneService.current?.exposed(m.host)
        push()
    }

    /** 播放状态一变就告诉组件 */
    @Synchronized
    private fun push() {
        val to = outbox ?: return
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val m = Message.obtain(null, MapBarProtocol.MSG_STATE).apply {
            replyTo = inbox
            data = Bundle().apply {
                putString(MapBarProtocol.TITLE, TITLE)
                putString(MapBarProtocol.ARTIST, ToneService.ARTIST)
                putParcelable(MapBarProtocol.ART, ToneService.cover())
                putLong(MapBarProtocol.DURATION, 600_000)
                putBoolean(MapBarProtocol.PLAYING, ToneService.current?.playing == true)
                putBoolean(MapBarProtocol.SILENT, mode.silent)
                putParcelable(MapBarProtocol.OPEN, open)
            }
        }
        try { to.send(m) } catch (e: RemoteException) { Probe.report.put("comp.err", AutoCheck.describe(e), 0) }
    }

    @Synchronized
    fun close() {
        closed = true
        ToneService.onState = null
        outbox = null
        binding?.close()
        binding = null
    }

    companion object {
        const val CHANNEL = "comp"
        /** 和本工具自己的标题不同，一眼看出播放条上是谁 */
        const val TITLE = "组件" + ToneService.TITLE
        const val ASSET = "mapbar.apk"

        @Suppress("DEPRECATION")
        fun outdated(ctx: Context): Boolean =
            try { ctx.packageManager.getPackageInfo(MapBarProtocol.PKG, 0).versionCode < MapBarProtocol.VERSION } catch (_: PackageManager.NameNotFoundException) { true }
    }
}
