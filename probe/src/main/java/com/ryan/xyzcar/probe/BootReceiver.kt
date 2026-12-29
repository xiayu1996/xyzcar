package com.ryan.xyzcar.probe

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock

/** 只记下有没有收到开机广播，用来判断系统是否允许自启动 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        prefs(context).edit().putLong(KEY, System.currentTimeMillis()).apply()
    }

    companion object {
        private const val KEY = "boot_at"
        private fun prefs(c: Context) = c.getSharedPreferences("probe", Context.MODE_PRIVATE)

        fun state(c: Context): String {
            val at = prefs(c).getLong(KEY, 0)
            val bootedAt = System.currentTimeMillis() - SystemClock.elapsedRealtime()
            return when {
                at == 0L -> "never"
                at >= bootedAt - 60_000 -> "ok"
                else -> "old"
            }
        }
    }
}
