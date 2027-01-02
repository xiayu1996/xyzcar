package com.ryan.xyzcar.probe

import android.content.Context
import android.content.Intent
import android.media.session.PlaybackState
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 比亚迪媒体控制器会把「现在是谁在放」推给第三方媒体卡片，这里只听，用来判断系统认不认本工具。
 * 协议要点来自 liuguang-native 的公开记录，代码自写。不记歌名，只记是不是本工具的。
 */
class BydMedia(private val ctx: Context) {
    private var binding: Binding? = null
    private var playing: Boolean? = null
    @Volatile private var closed = false
    @Volatile var source: String? = null
        private set

    /** 不能在主线程调用 */
    @Synchronized
    fun open(waitMs: Long): String {
        if (closed) return "closed"
        val intent = Intent("com.byd.mediacontroller.thirdapp.controller").setClassName(PKG, "$PKG.service.MainService")
        val name = ctx.packageName + "/probe"
        // 对方按这个标识在断开时清掉监听
        if (Build.VERSION.SDK_INT >= 29) intent.identifier = name
        val b = Binding.open(ctx, intent, waitMs)
        val remote = b.binder ?: return b.state.also { b.close() }
        binding = b
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken("$PKG.sdk.IMediaControllerSdkInterface")
            data.writeString(name)
            data.writeStrongBinder(listener)
            if (!remote.transact(1, data, reply, 0)) "unsupported" else { reply.readException(); "ok" }
        } catch (e: Exception) {
            AutoCheck.describe(e)
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    /**
     * 取媒体中心画好的播放卡片，看上面写的是不是本工具的标题：不用开地图也能判断系统认不认。
     * 不能在主线程调用。只记结论，不记歌名。
     */
    fun card(): String {
        val remote = synchronized(this) { binding?.binder } ?: return "nolink"
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        val views = try {
            data.writeInterfaceToken("$PKG.sdk.IMediaControllerSdkInterface")
            if (!remote.transact(GET_CARD, data, reply, 0)) return "unsupported"
            reply.readException()
            if (reply.readInt() == 0) return "null"
            RemoteViews.CREATOR.createFromParcel(reply)
        } catch (e: Exception) {
            return AutoCheck.describe(e)
        } finally {
            data.recycle()
            reply.recycle()
        }
        var result = "timeout"
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            result = try { judge(texts(views.apply(ctx, FrameLayout(ctx)))) } catch (e: Exception) { AutoCheck.describe(e) }
            latch.countDown()
        }
        latch.await(3, TimeUnit.SECONDS)
        return result
    }

    private fun texts(v: View): List<String> = when (v) {
        is TextView -> listOf(v.text?.toString().orEmpty())
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    @Synchronized
    fun close() {
        closed = true
        binding?.close()
        binding = null
    }

    private val listener = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code !in IBinder.FIRST_CALL_TRANSACTION..IBinder.LAST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
            if (!closed) try {
                data.enforceInterface("$PKG.sdk.IMediaControllerSdkListener")
                when (code) {
                    2 -> bundle(data)?.let(::onSource)
                    3 -> if (data.readInt() != 0) onState(PlaybackState.CREATOR.createFromParcel(data))
                    4 -> bundle(data)?.let(::onMetadata)
                    7 -> Probe.report.put("mc.list", data.createIntArray()?.joinToString("+"), 1)
                }
            } catch (e: Exception) {
                Probe.report.put("mc.err$code", AutoCheck.describe(e), 2)
            }
            reply?.writeNoException()
            return true
        }
    }

    private fun bundle(p: Parcel): Bundle? = if (p.readInt() != 0) p.readBundle(BydMedia::class.java.classLoader) else null

    private fun onSource(b: Bundle) {
        val pkg = b.getString("PACKAGENAME") ?: "?"
        val s = (if (pkg == ctx.packageName) "self" else pkg) + "#" + b.getInt("MEDIA_SOURCE", -1)
        if (s == source) return
        source = s
        Probe.report.put("mc.src", s, 0)
        Probe.note("src:$s")
    }

    private fun onState(s: PlaybackState) {
        val on = s.state == PlaybackState.STATE_PLAYING
        if (on == playing) return
        playing = on
        Probe.note(if (on) "mc:play" else "mc:stop")
    }

    private var lastTitleMine: Boolean? = null
    private fun onMetadata(b: Bundle) {
        val mine = ToneService.TITLE in b.getString("android.media.metadata.TITLE").orEmpty()
        if (mine == lastTitleMine) return
        lastTitleMine = mine
        Probe.note(if (mine) "title:self" else "title:other")
    }

    companion object {
        private const val PKG = "com.byd.mediacontroller"
        private const val GET_CARD = 12

        internal fun judge(texts: List<String>): String = when {
            texts.any { ToneService.TITLE in it } -> "self"
            texts.all { it.isBlank() } -> "blank"
            else -> "other"
        }
    }
}
