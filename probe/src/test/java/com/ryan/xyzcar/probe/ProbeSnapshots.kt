package com.ryan.xyzcar.probe

import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import com.android.resources.Density
import com.android.resources.NightMode
import com.android.resources.ScreenOrientation
import org.junit.Rule
import org.junit.Test

/** 全部用合成数据。整屏按 1920×1080 换算 */
class ProbeSnapshots {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = config(1920, 900), theme = "Theme.Probe", showSystemUi = false)

    private fun config(w: Int, h: Int, night: Boolean = false) = DeviceConfig(
        screenWidth = w, screenHeight = h, xdpi = 240, ydpi = 240, density = Density.HIGH,
        orientation = if (w > h) ScreenOrientation.LANDSCAPE else ScreenOrientation.PORTRAIT,
        nightMode = if (night) NightMode.NIGHT else NightMode.NOTNIGHT, softButtons = false,
    )

    private fun shot(name: String, page: Page, w: Int = 1920, h: Int = 900, night: Boolean = false, scale: Float = 1.5f) {
        paparazzi.unsafeUpdateConfig(config(w, h, night))
        paparazzi.snapshot(ProbeView(paparazzi.context, scale).apply { showNow(page, w, h) }, name)
    }

    private fun act(l: String, primary: Boolean = false, quiet: Boolean = false) = Action(l, primary, quiet) {}

    private fun report(lines: Int = 34) = Report().apply {
        put("tool", "0.1.0", 0); put("os", "14/34", 0); put("model", "Demo150", 0); put("disp", "1920x1080@240", 0)
        repeat(lines) { put("demo.key$it", "value${it * 7919}:SecurityException", 1 + it % 3) }
    }

    private fun sample(vararg done: String) = Page.Result(
        "比亚迪 Demo150", "Android 14 · 1920×1080",
        listOf(
            Row(Mark.OK, "媒体控制", "正常"), Row(Mark.OK, "声音播放", "正常"), Row(Mark.UNKNOWN, "音乐应用", "2 个"),
            Row(Mark.OK, "语音助手", "已找到"), Row(Mark.NO, "语音登记", "被拒绝"), Row(Mark.OK, "分屏", "支持"),
            Row(Mark.UNKNOWN, "音乐名单", "3 处命中"), Row(Mark.OK, "名单含小宇宙", "有"), Row(Mark.UNKNOWN, "读不到", "3 个应用"),
        ),
        HandsOn.entries.mapIndexed { i, t -> done.getOrElse(i) { "" } to act(t.label) }, report(),
    )

    @Test fun home() = shot("home", Page.Center("XYZCar 适配检测", status = "检查这台车机能不能用语音、方向盘、分屏和播放条控制播放。", actions = listOf(act("开始检测", true))))
    @Test fun homeUpdate() = shot("homeUpdate", Page.Center("XYZCar 适配检测", status = "检查这台车机能不能用语音、方向盘、分屏和播放条控制播放。", actions = listOf(act("开始检测", true), act("更新到 0.1.2"))))
    @Test fun checking() = shot("checking", Page.Center("正在检测", status = "正在查找系统的音乐名单", progress = 0.62f, actions = listOf(act("停止", quiet = true))))
    @Test fun result() = shot("result", sample("收到指令", "收到 2 种", "显示其他音乐", "声音中断"))
    @Test fun resultDark() = shot("resultDark", sample(), night = true)
    @Test fun resultSplit7() = shot("resultSplit7", sample("收到指令"), w = 1344)
    @Test fun resultHalf() = shot("resultHalf", sample(), w = 960)
    @Test fun resultSplit3() = shot("resultSplit3", sample("收到指令"), w = 576)
    @Test fun resultPortrait() = shot("resultPortrait", sample(), w = 1080, h = 1770)
    @Test fun result3k() = shot("result3k", sample(), w = 2880, h = 1200, scale = 2f)
    @Test fun voice() = shot("voice", Page.Center("“播放${BydVoice.SAMPLE}”", "测试期间会登记为音乐应用。唤醒语音助手后说", "还没有收到，剩余 24 秒", waiting = true, actions = listOf(act("跳过", quiet = true))))
    @Test fun heard() = shot("heard", Page.Center("收到语音指令", status = "searchMusic，带节目名", done = true, actions = listOf(act("完成", true), act("再试一次"))))
    @Test fun barSplit3() = shot("barSplit3", bar(), w = 576)
    @Test fun barFull() = shot("bar", bar())

    private fun bar(): Page = Page.Center("地图下面的播放条显示了什么？", status = "测试声音播放中。打开地图三分屏，点一下暂停和下一首，再回来选。", actions = listOf(act("测试声音"), act("其他音乐"), act("没有变化")))
}
