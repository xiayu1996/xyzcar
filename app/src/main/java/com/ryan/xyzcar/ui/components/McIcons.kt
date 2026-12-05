package com.ryan.xyzcar.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import com.ryan.xyzcar.R

/**
 * 媒体中心（QQ 音乐车机版）里剥离出来的一套 48dp 线性矢量图标。
 *
 * 源：媒体中心 res 的 drawable-* 目录（ic_all_ / ic_media_ / ic_navigation_applist_ 三族），
 * 剥离脚本 `I:\A07\work\mc_extract.py`，统一把 fillColor 改成中性暖灰 `#FF5A5552`。
 * 用 `Icon(painter = McIcons.play, tint = x.text)` 绘制，颜色仍由主题区块决定。
 */
object McIcons {
    val play: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_play)
    val pause: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_pause)
    val next: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_next)
    val prev: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_prev)
    val shuffle: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_shuffle)

    val list: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_list)
    val queue: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_queue)
    val playlistAdd: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_playlist_add)

    val like: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_like)
    val unlike: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_unlike)

    val volume: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_volume)
    val volumeOff: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_volume_off)

    val down: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_down)
    val sync: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_sync)

    val back: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_back)
    val forward: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_forward)

    val more: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_more)
    val share: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_share)
    val setup: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_setup)
    val feedback: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_feedback)

    val find: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_find)
    val wave: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_wave)
    val equalizer: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_equalizer)

    val clock: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_clock)
    val user: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_user)
    val search: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_search)
    val close: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_close)

    val car: Painter
        @Composable get() = painterResource(R.drawable.mc_ic_car)
}
