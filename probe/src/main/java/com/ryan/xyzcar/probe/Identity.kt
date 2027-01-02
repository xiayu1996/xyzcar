package com.ryan.xyzcar.probe

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/**
 * 换包名测试：同一个检测工具，只把包名换成系统可能认识的音乐应用，看播放条和语音是不是按包名放行。
 * 只用来做实验，名称写明是适配检测；和官方应用包名相同，所以两者不能同时安装。
 */
enum class Identity(val key: String, val pkg: String, val official: String) {
    /** 公开资料里几份不同车型的播放名单都有它 */
    NETEASE("netease", "com.netease.cloudmusic.iot", "网易云车机"),
    COSMOS("cosmos", Known.COSMOS, "小宇宙"),
    /** 同车型的第三方播放器用它通过语音登记 */
    LUNA_CAR("lunacar", "com.luna.music.car", "汽水车机"),
    /** 海狮 05 上有人用它进了系统的第三方应用列表 */
    LUNA("luna", "com.luna.music", "汽水音乐");

    /** COMPONENT：播放条组件，用小宇宙的包名，签名和本工具相同但没有界面 */
    enum class State { NONE, OURS, COMPONENT, OFFICIAL }

    fun state(ctx: Context): State {
        val pm = ctx.packageManager
        try { pm.getPackageInfo(pkg, 0) } catch (_: PackageManager.NameNotFoundException) { return State.NONE }
        // 签名和本工具一致才是我们自己装的，官方应用绝不去动
        @Suppress("DEPRECATION")
        if (pm.checkSignatures(ctx.packageName, pkg) != PackageManager.SIGNATURE_MATCH) return State.OFFICIAL
        return if (openIntent(ctx)?.component?.className == MainActivity::class.java.name) State.OURS else State.COMPONENT
    }

    fun openIntent(ctx: Context): Intent? = ctx.packageManager.getLaunchIntentForPackage(pkg)

    fun removeIntent(): Intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg"))

    fun fileName(version: String) = "xyzcar-probe-$key-$version.apk"

    companion object {
        val self: Identity? = entries.firstOrNull { it.key == BuildConfig.IDENTITY }
    }
}
