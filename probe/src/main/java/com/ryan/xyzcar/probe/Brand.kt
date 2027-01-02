package com.ryan.xyzcar.probe

enum class Brand(val label: String) {
    BYD("比亚迪"),
    ZEEKR("极氪"),
    LYNKCO("领克"),
    GEELY("吉利系"),
    XPENG("小鹏"),
    OTHER("其他车机");

    companion object {
        /** 先看系统自报的品牌，再看有没有品牌特有的系统应用 */
        fun detect(names: List<String>, installed: (String) -> Boolean): Brand {
            val s = names.joinToString(" ").lowercase()
            return when {
                "byd" in s || "denza" in s -> BYD
                "zeekr" in s -> ZEEKR
                "lynk" in s -> LYNKCO
                "xpeng" in s || "xiaopeng" in s -> XPENG
                "geely" in s || "ecarx" in s -> GEELY
                installed(Known.BYD_VOICE) || installed("com.byd.mediacenter") -> BYD
                installed("com.zeekr.coreservice") || installed("com.zeekr.mediacenter") -> ZEEKR
                installed("com.xiaopeng.musicradio") -> XPENG
                installed("ecarx.launcher3") || installed("ecarx.xsf.mediacenter") -> GEELY
                else -> OTHER
            }
        }
    }
}

object Known {
    const val BYD_VOICE = "com.byd.autovoice"
    const val COSMOS = "app.podcast.cosmos"
    const val XYZCAR = "com.ryan.xyzcar"

    /** 只查这几个应用，不读取完整应用列表 */
    val MUSIC = linkedMapOf(
        "com.netease.cloudmusic.iot" to "wy_car",
        "com.netease.cloudmusic" to "wy",
        "com.tencent.qqmusiccar" to "qq_car",
        "com.tencent.qqmusic" to "qq",
        "com.kugou.android.auto" to "kg_car",
        "cn.kuwo.kwmusiccar" to "kw_car",
        "com.ximalaya.ting.android.car.byd" to "xmly_byd",
        "com.ximalaya.ting.android.car" to "xmly_car",
        "com.ximalaya.ting.android" to "xmly",
        "com.luna.music.car" to "qs_car",
        "com.luna.music" to "qs",
        "com.kugou.android" to "kg",
        "cn.kuwo.player" to "kw",
        "cn.wenyu.bodian" to "bodian",
        "bubei.tingshu.hd" to "lrts",
        "com.apple.android.music" to "apple",
        COSMOS to "cosmos",
    )
}
