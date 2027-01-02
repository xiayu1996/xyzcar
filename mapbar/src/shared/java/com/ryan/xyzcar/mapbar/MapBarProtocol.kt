package com.ryan.xyzcar.mapbar

/** 播放器和播放条组件之间的约定，两边编译同一份 */
object MapBarProtocol {
    const val PKG = "app.podcast.cosmos"
    const val SERVICE = "com.ryan.xyzcar.mapbar.MapBarService"
    const val ACTION = "com.ryan.xyzcar.mapbar.CONNECT"
    /** 和 mapbar/build.gradle.kts 的 versionCode 一致，由单元测试核对 */
    const val VERSION = 1000

    /** 播放器 → 组件：现在在放什么 */
    const val MSG_STATE = 1
    /** 组件 → 播放器：用户点了什么 */
    const val MSG_COMMAND = 2

    const val TITLE = "title"
    const val ARTIST = "artist"
    const val ART = "art"
    const val DURATION = "duration"
    const val POSITION = "position"
    const val SPEED = "speed"
    const val PLAYING = "playing"
    /** 点播放条时打开谁 */
    const val OPEN = "open"
    /** 组件自己也放静音，给只看「谁在出声」的车机用 */
    const val SILENT = "silent"

    const val COMMAND = "command"
    const val FROM = "from"
}
