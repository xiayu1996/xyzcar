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

    private fun sample(vararg done: Outcome, lines: Int = 34) = Page.Result(
        "比亚迪 Demo150", "Android 14 · 1920×1080",
        listOf(
            Row(Mark.OK, "媒体控制", "正常"), Row(Mark.OK, "声音播放", "正常"), Row(Mark.UNKNOWN, "音乐应用", "2 个"),
            Row(Mark.NO, "应用内语音识别", "没有"), Row(Mark.OK, "语音助手", "已找到"), Row(Mark.NO, "语音登记", "被拒绝"), Row(Mark.OK, "媒体中心", "已连接"), Row(Mark.OK, "分屏", "支持"),
            Row(Mark.UNKNOWN, "音乐名单", "3 处，2 个读不到"), Row(Mark.OK, "名单含小宇宙", "有"),
        ),
        HandsOn.available(Brand.BYD, "").mapIndexed { i, t -> done.getOrNull(i) to act(t.label) }, report(lines),
    )

    @Test fun home() = shot("home", Page.Center("XYZCar 适配检测", status = "检查这台车机能不能用语音、方向盘、分屏和播放条控制播放。", actions = listOf(act("开始检测", true))))
    @Test fun homeUpdate() = shot("homeUpdate", Page.Center("XYZCar 适配检测", status = "检查这台车机能不能用语音、方向盘、分屏和播放条控制播放。", actions = listOf(act("开始检测", true), act("更新到 0.1.2"))))
    @Test fun homeAgain() = shot("homeAgain", again())
    @Test fun homeAgainSplit3() = shot("homeAgainSplit3", again(), w = 576)
    @Test fun component() = shot("component", comp())
    @Test fun componentSplit3() = shot("componentSplit3", comp(), w = 576)
    @Test fun componentLook() = shot("componentLook", Page.Center("播放条上显示的是什么？", status = "看歌名那一行。", actions = listOf(act(MapBar.TITLE), act(ToneService.TITLE), act("其他应用"), act("空白或没有播放条"))))
    @Test fun heard() = shot("heard", Page.Center("“我想听${BydVoice.SAMPLE}”", "第 1 句，共 2 句。唤醒语音助手后说", "已收到：点播（artist:示例,song:示例节目,source:我想听示例节目）", waiting = true, actions = listOf(act("照做了"), act("别的应用播放了"), act("说做不到"), act("没有动静"), act("跳过", quiet = true))))
    @Test fun checking() = shot("checking", Page.Center("正在检测", status = "正在查找系统的音乐名单", progress = 0.62f, actions = listOf(act("停止", quiet = true))))
    @Test fun result() = shot("result", sample(Outcome(Mark.OK, "收到 3/5 句"), Outcome(Mark.OK, "收到 2/6 句"), Outcome(Mark.OK, "收到 3 种"), Outcome(Mark.UNKNOWN, "只能控制"), Outcome(Mark.NO, "声音中断"), lines = 120))
    @Test fun resultDark() = shot("resultDark", sample(), night = true)
    @Test fun resultSplit7() = shot("resultSplit7", sample(Outcome(Mark.OK, "收到 3/5 句"), Outcome(Mark.NO, "没反应"), lines = 90), w = 1344, h = 840)
    @Test fun resultHalf() = shot("resultHalf", sample(), w = 960)
    @Test fun resultSplit3() = shot("resultSplit3", sample(Outcome(Mark.OK, "收到 3/5 句"), lines = 90), w = 576)
    @Test fun resultPortrait() = shot("resultPortrait", sample(), w = 1080, h = 1770)
    @Test fun result3k() = shot("result3k", sample(), w = 2880, h = 1200, scale = 2f)
    @Test fun voice() = shot("voice", say())
    @Test fun voiceSplit7() = shot("voiceSplit7", say(), w = 1344, h = 840)
    @Test fun voiceSplit3() = shot("voiceSplit3", say(), w = 576)
    @Test fun next() = shot("next", Page.Center("接下来测方向盘", status = "语音点播：没收到", actions = listOf(act("开始", true), act("看结果"))))
    @Test fun barSplit3() = shot("barSplit3", bar(), w = 576)
    @Test fun music() = shot("music", choose())
    @Test fun musicSplit3() = shot("musicSplit3", choose(), w = 576)
    @Test fun rival() = shot("rival", Page.Center("选一个应用来对比", status = "打开后放点声音，再到地图三分屏看播放条，然后回到这里。", actions = listOf(act("小宇宙"), act("汽水音乐"), act("喜马拉雅"), act("完成", quiet = true))))
    @Test fun identity() = shot("identity", names())
    @Test fun identitySplit3() = shot("identitySplit3", names(), w = 576)
    @Test fun barFull() = shot("bar", bar())

    private fun comp(): Page = Page.Center("播放条组件", "看播放条能不能通过一个小组件显示本工具", "组件没有界面，也不会出现在桌面。装好后回到这里。", actions = listOf(act("安装组件", true), act("跳过", quiet = true)))
    private fun again(): Page = Page.Center("XYZCar 适配检测", status = "测过的结果还在，只剩：播放条组件、语音点播", actions = listOf(act("继续测播放条组件", true), act("看结果"), act("重新自动检查"), act("更新到 0.1.5")))
    private fun say(): Page = Page.Center("“用适配检测播放${BydVoice.SAMPLE}”", "第 4 句，共 5 句。唤醒语音助手后说", "说完等几秒，再选发生了什么", waiting = true, actions = listOf(act("照做了"), act("别的应用播放了"), act("说做不到"), act("没有动静"), act("跳过", quiet = true)))
    private fun bar(): Page = Page.Center("打开地图三分屏，点播放条的“暂停”和“下一首”", "只点屏幕，不要按方向盘", "已收到：暂停、下一首", waiting = true, actions = listOf(act("试完了", true), act("没有播放条"), act("跳过", quiet = true)))
    private fun choose(): Page = Page.Center("把默认音乐选成“XYZCar 适配检测”", "设置 → 语音 → 个性化 → 默认音乐。选好后回到这里", "现在选的是：音乐", waiting = true, actions = listOf(act("选不了，直接测"), act("跳过", quiet = true)))
    private fun names(): Page = Page.Center("换包名测试", "在换包名的版本里也做语音和播放条测试，并拍下它的结果", "装好后回到这里，点“打开”。", actions = listOf(act("打开小宇宙包名版", true), act("卸载小宇宙包名版"), act("安装网易云车机包名版"), act("安装汽水车机包名版"), act("安装汽水音乐包名版"), act("完成", quiet = true)))
}
