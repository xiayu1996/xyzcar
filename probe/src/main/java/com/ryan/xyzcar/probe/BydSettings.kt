package com.ryan.xyzcar.probe

import android.content.Context
import android.content.pm.ComponentInfo
import android.content.pm.PackageManager
import android.net.Uri

/** 只读：小迪里跟音乐有关的默认应用设置，和系统应用对外开放的入口 */
object BydSettings {
    private val TABLE: Uri = Uri.parse("content://com.byd.autovoice/PersonBean")
    private val PKG = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*){2,}")
    private const val MUSIC = "MUSIC_SWITCH"
    private val KEYS = listOf("MUSIC", "MEDIA", "RADIO", "AUDIO")

    /** 只记值里的包名，其他内容不记；登记前后各记一次，看本工具有没有进名单 */
    fun record(ctx: Context, prefix: String) {
        val r = Probe.report
        try {
            ctx.contentResolver.query(TABLE, arrayOf("SETTING", "VALUE"), null, null, null).use { c ->
                if (c == null) { r.put(prefix, "none", 1); return }
                var self = "none"
                var n = 0
                while (c.moveToNext()) {
                    n++
                    val key = c.getString(0).orEmpty()
                    val pkgs = packages(c.getString(1).orEmpty())
                    if (ctx.packageName in pkgs) self = key
                    if (pkgs.isNotEmpty() && KEYS.any { it in key.uppercase() }) r.put("$prefix.${key.take(40)}", pkgs.joinToString("+"), 1, 240)
                }
                r.put(prefix, "rows:$n,self:$self", 0)
            }
        } catch (e: Exception) {
            r.put(prefix, AutoCheck.describe(e), 1)
        }
    }

    /** 「设置 → 语音 → 个性化」里现在的默认音乐；读不到返回 null */
    fun defaultMusic(ctx: Context): String? = try {
        ctx.contentResolver.query(TABLE, arrayOf("SETTING", "VALUE"), "SETTING=?", arrayOf(MUSIC), null).use { c ->
            var v: String? = null
            while (c != null && v == null && c.moveToNext()) if (c.getString(0) == MUSIC) v = c.getString(1)
            v
        }
    } catch (_: RuntimeException) {
        null
    }

    fun packages(value: String): List<String> = PKG.findAll(value).map { it.value }.distinct().toList()

    @Suppress("DEPRECATION")
    fun exported(ctx: Context, pkg: String): String = try {
        val i = ctx.packageManager.getPackageInfo(pkg, PackageManager.GET_SERVICES or PackageManager.GET_RECEIVERS or PackageManager.GET_PROVIDERS)
        fun open(kind: String, list: Array<out ComponentInfo>?, permission: (Int) -> String?) =
            list.orEmpty().withIndex().filter { (n, c) -> c.exported && permission(n) == null }.map { kind + it.value.name.substringAfterLast('.') }
        (open("s:", i.services) { i.services!![it].permission } + open("r:", i.receivers) { i.receivers!![it].permission } +
            open("p:", i.providers) { i.providers!![it].readPermission }).joinToString("+").ifEmpty { "none" }
    } catch (_: PackageManager.NameNotFoundException) {
        "missing"
    } catch (e: RuntimeException) {
        AutoCheck.describe(e)
    }
}
