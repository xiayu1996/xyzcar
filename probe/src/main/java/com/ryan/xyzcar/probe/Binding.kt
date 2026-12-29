package com.ryan.xyzcar.probe

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 连接系统服务；不能在主线程调用，回调要靠主线程送达 */
class Binding private constructor(private val ctx: Context, private val conn: ServiceConnection, val binder: IBinder?, val state: String) {
    fun close() {
        try { ctx.unbindService(conn) } catch (_: IllegalArgumentException) { }
    }

    companion object {
        fun open(ctx: Context, intent: Intent, waitMs: Long): Binding {
            val latch = CountDownLatch(1)
            var got: IBinder? = null
            var state = "timeout"
            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) { got = service; state = "ok"; latch.countDown() }
                override fun onServiceDisconnected(name: ComponentName?) = Unit
                override fun onNullBinding(name: ComponentName?) { state = "null"; latch.countDown() }
            }
            val bound = try {
                ctx.bindService(intent, conn, Context.BIND_AUTO_CREATE).also { if (!it) state = "refused" }
            } catch (e: SecurityException) {
                state = "denied"
                false
            }
            if (bound) latch.await(waitMs, TimeUnit.MILLISECONDS)
            return Binding(ctx, conn, got, state)
        }

        /** 连上就断开，只返回接口名 */
        fun peek(ctx: Context, intent: Intent, waitMs: Long): String {
            val b = open(ctx, intent, waitMs)
            return try {
                b.binder?.let { it.interfaceDescriptor ?: "ok" } ?: b.state
            } catch (e: Exception) {
                AutoCheck.describe(e)
            } finally {
                b.close()
            }
        }
    }
}
