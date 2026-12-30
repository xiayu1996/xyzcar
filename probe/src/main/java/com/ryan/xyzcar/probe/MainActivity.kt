package com.ryan.xyzcar.probe

import android.Manifest
import android.app.Activity
import android.app.SearchManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.KeyEvent
import android.view.WindowManager

class MainActivity : Activity() {
    private lateinit var view: ProbeView
    private val main = Handler(Looper.getMainLooper())
    private var check: AutoCheck? = null
    private var running: HandsOn? = null
    private var voice: BydVoice? = null
    private var media: BydMedia? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 检测和拍照期间不要熄屏
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        attach()
        if (savedInstanceState == null) noteOpen(intent)
        if (Probe.rows.isEmpty()) home() else result()
        // 只在首页提示，不打断检测和拍照
        Update.start(applicationContext) { if (atHome && !isDestroyed) home() }
    }

    private fun attach() {
        val (w, h) = AutoCheck.displaySize(this)
        view = ProbeView(this, ProbeView.scaleFor(w, h)).apply { fitsSystemWindows = true }
        setContentView(view)
    }

    private var atHome = false

    private fun home(status: String = "检查这台车机能不能用语音、方向盘、分屏和播放条控制播放。") {
        atHome = true
        val update = Update.ready?.let { r -> Action("更新到 ${r.version}") { Update.install(this, r)?.let(::home) } }
        view.show(Page.Center("XYZCar 适配检测", status = status, actions = listOfNotNull(Action("开始检测", primary = true, run = ::ask), update)))
    }

    private var asking = false

    /** 第一次先要权限；拒绝也照常检测。有的车机不弹窗也不回调，所以另设一个上限 */
    private fun ask() {
        val want = buildList {
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) add(Manifest.permission.POST_NOTIFICATIONS)
            if (AutoCheck.listPermission(this@MainActivity) == "denied") add(AutoCheck.LIST_PERMISSION)
        }
        if (want.isEmpty() || asked) { start(); return }
        asked = true
        asking = true
        requestPermissions(want.toTypedArray(), 1)
        main.postDelayed({ answered() }, 15_000)
    }

    private fun answered() {
        if (!asking) return
        asking = false
        start()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        answered()
    }

    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        setIntent(i)
        noteOpen(i)
    }

    /** 语音助手可能用打开界面的方式传话；只记参数名 */
    private fun noteOpen(i: Intent) {
        val what = "open:" + i.action.orEmpty().substringAfterLast('.') + BydVoice.keys(i.extras).joinToString("+").let { if (it.isEmpty()) "" else "[$it]" }
        Probe.report.put("open", what + "<" + referrer?.host.orEmpty(), 1)
        Probe.note(what)
        if (i.action == MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) {
            Probe.emit(Event("intent", "playFromSearch", named = BydVoice.named(try { i.getStringExtra(SearchManager.QUERY).orEmpty() } catch (_: RuntimeException) { "" })))
        }
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        // 有的方向盘按键直接发给界面，不走媒体控制
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) Probe.note("ui:${e.keyCode}")
        return super.dispatchKeyEvent(e)
    }

    private fun start() {
        asking = false
        atHome = false
        check?.cancelled = true
        fun page(label: String, p: Float) = Page.Center("正在检测", status = label, progress = p, actions = listOf(Action("停止", quiet = true) { check?.cancelled = true; check = null; home() }))
        val c = AutoCheck(applicationContext) { label, p -> main.post { if (check?.cancelled == false && running == null) view.show(page(label, p)) } }
        check = c
        view.show(page("正在查看系统", 0f))
        Thread {
            val done = c.run()
            main.post { if (done && check === c) { check = null; result() } }
        }.start()
    }

    private fun result() {
        val (w, h) = AutoCheck.displaySize(this)
        val model = Build.MODEL.let(Redact::clean).take(16)
        val brand = Probe.brand
        view.show(
            Page.Result(
                title = if (brand == Brand.OTHER) model else "${brand.label} $model",
                subtitle = "Android ${Build.VERSION.RELEASE} · ${w}×$h",
                rows = Probe.rows,
                tests = HandsOn.entries.map { t -> Probe.outcomes[t] to Action(t.label) { begin(t) } },
                report = Probe.report,
            ),
        )
    }

    // ---------- 动手测试 ----------

    private fun begin(t: HandsOn) {
        running = t
        main.removeCallbacksAndMessages(null)
        if (Probe.brand == Brand.BYD) BydMedia(applicationContext).let { m ->
            media = m
            Thread { Probe.report.put("mc.link", m.open(waitMs = 4000), 0) }.start()
        }
        when (t) {
            HandsOn.VOICE -> voiceTest()
            HandsOn.WHEEL -> wheelTest()
            HandsOn.BAR -> barTest()
            HandsOn.SPLIT -> splitTest()
        }
    }

    /** [outcome] 为 null 表示跳过，不改原来的结果 */
    private fun finish(outcome: Outcome?, detail: String? = null) {
        val t = running ?: return
        running = null
        main.removeCallbacksAndMessages(null)
        Probe.listener = null
        Probe.scene(null)
        media?.let { m -> media = null; Thread { m.close() }.start() }
        voice?.let { v ->
            voice = null
            Thread { Probe.report.put("voice.unreg", v.unregister(), 1) }.start()
        }
        ToneService.stop(this)
        if (outcome == null) { result(); return }
        Probe.outcomes[t] = outcome
        Probe.report.put("t.${t.key}", detail ?: outcome.text, 0)
        // 停一次车尽量多测几项，做完直接接下一项
        val next = HandsOn.entries.firstOrNull { it !in Probe.outcomes.keys }
        if (next == null) result()
        else view.show(
            Page.Center(
                "接下来测${next.label}", status = "${t.label}：${outcome.text}",
                actions = listOf(Action("开始", primary = true) { begin(next) }, Action("看结果") { result() }),
            ),
        )
    }

    private val skip get() = Action("跳过", quiet = true) { finish(null) }

    /** 请用户说的话；先测不会切走声音的，再测会让别的应用开始播放的 */
    private enum class Say(val key: String, val words: String) {
        NEXT("next", "下一首"),
        PAUSE("pause", "暂停播放"),
        PLAY("play", "播放${BydVoice.SAMPLE}"),
        APP("app", "用适配检测播放${BydVoice.SAMPLE}"),
        SONG("song", "播放${BydVoice.SINGER}的歌"),
    }

    private fun voiceTest() {
        val again = Probe.outcomes[HandsOn.VOICE]?.mark == Mark.NO
        if (Probe.brand == Brand.BYD) {
            val v = BydVoice(applicationContext)
            voice = v
            Thread {
                val r = v.register(waitMs = 6000)
                Probe.report.put("voice.reg", r.detail, 0)
                // 旧方式没有注销办法，只在新方式不行，或上一轮什么都没收到时才用
                if (!r.ok || again) v.registerOldWay()
            }.start()
        }
        say(0, if (again) "v2." else "v1.", mutableSetOf())
    }

    private fun say(i: Int, prefix: String, heard: MutableSet<Say>) {
        val s = Say.entries.getOrNull(i)
        if (s == null) {
            val asked = heard.isNotEmpty()
            finish(Outcome(if (asked) Mark.OK else Mark.NO, if (asked) "收到 ${heard.size}/$i 句" else "没收到"), heard.joinToString("+") { it.key }.ifEmpty { "none" })
            return
        }
        // 每一句都从「正在播放」开始，结果才能互相比较
        ToneService.start(this, play = true)
        Probe.scene(prefix + s.key)
        var got: String? = null
        fun show() = view.show(
            Page.Center(
                "“${s.words}”", lead = "第 ${i + 1} 句，共 ${Say.entries.size} 句。唤醒语音助手后说",
                status = got?.let { "已收到：$it" } ?: "说完等几秒，再选发生了什么", waiting = true,
                actions = listOf("照做了" to "ok", "别的应用播放了" to "other", "说做不到" to "refused", "没有动静" to "silent")
                    .map { (label, key) -> Action(label) { Probe.report.put(prefix + s.key + ".saw", key, 0); say(i + 1, prefix, heard) } } + skip,
            ),
        )
        Probe.listener = { e ->
            if (!e.query && e.channel != "wake") {
                heard += s
                got = NAMES[e.action] ?: e.action
                show()
            }
        }
        show()
    }

    private fun wheelTest() {
        val got = linkedSetOf<String>()
        fun show() = view.show(
            Page.Center(
                "按方向盘的“下一首”“上一首”“暂停”", waiting = true,
                status = if (got.isEmpty()) "测试声音播放中" else "已收到：" + got.joinToString("、"),
                actions = if (got.isEmpty()) listOf(Action("没有反应") { finish(Outcome(Mark.NO, "没反应"), "none") }, skip)
                else listOf(Action("完成", primary = true) { finish(Outcome(Mark.OK, "收到 ${got.size} 种"), got.joinToString("+")) }),
            ),
        )
        ToneService.start(this, play = true)
        Probe.scene("wheel")
        Probe.listener = { e -> if (e.channel == "media") { got += NAMES[e.action] ?: e.action; show() } }
        show()
    }

    /** 分三步问：能不能控制、显示的是谁、能不能选到本工具 */
    private fun barTest() {
        val control = linkedSetOf<String>()
        away = null
        ToneService.start(this, play = true)
        Probe.scene("bar")
        fun choose(shown: String) = view.show(
            Page.Center(
                "播放条里能选到“适配检测”吗？", status = "有的播放条可以点开，换一个音乐应用。",
                actions = listOf("能" to "yes", "不能" to "no", "没有选择入口" to "noentry").map { (label, pick) ->
                    Action(label) {
                        val o = when {
                            shown == "self" && control.isNotEmpty() -> Outcome(Mark.OK, "可以用")
                            shown == "self" -> Outcome(Mark.UNKNOWN, "只能显示")
                            control.isNotEmpty() -> Outcome(Mark.UNKNOWN, "只能控制")
                            else -> Outcome(Mark.NO, "不能用")
                        }
                        finish(o, "shown:$shown,pick:$pick,control:${control.joinToString("+").ifEmpty { "none" }},away:${away ?: "?"}")
                    }
                },
            ),
        )
        fun look() = view.show(
            Page.Center(
                "播放条上显示的是什么？", status = "看歌名那一行。",
                actions = listOf("测试声音" to "self", "其他应用" to "other", "空白" to "blank").map { (label, shown) -> Action(label) { choose(shown) } },
            ),
        )
        var asking = true
        fun use() = view.show(
            Page.Center(
                "打开地图三分屏，点播放条的“暂停”和“下一首”", waiting = true,
                lead = "只点屏幕，不要按方向盘",
                status = if (control.isEmpty()) "测试声音播放中，试完回到这里" else "已收到：" + control.joinToString("、") { NAMES[it] ?: it },
                actions = listOf(Action("试完了", primary = true) { asking = false; look() }, Action("没有播放条") { asking = false; finish(Outcome(Mark.UNKNOWN, "没有播放条"), "nobar") }, skip),
            ),
        )
        Probe.listener = { e -> if (e.channel == "media" && asking) { control += e.action; use() } }
        use()
    }

    private var leftAt = 0L
    private var leftPlaying = false
    /** 离开界面时声音有没有继续放；离开时本来就停着的不算 */
    private var away: Boolean? = null

    override fun onStop() {
        super.onStop()
        leftAt = ToneService.current?.progress ?: 0
        leftPlaying = ToneService.current?.playing == true
    }

    override fun onStart() {
        super.onStart()
        if (running == HandsOn.BAR && leftPlaying) away = (ToneService.current?.progress ?: 0) > leftAt
    }

    private val sizes = linkedSetOf<String>()
    private var splitBroken = false

    private fun splitTest() {
        sizes.clear()
        splitBroken = false
        ToneService.start(this, play = true)
        Probe.scene("split")
        showSplit()
    }

    private fun showSplit() = view.show(
        Page.Center(
            "把本工具放进分屏，再拖动大小", waiting = true,
            status = if (sizes.isEmpty()) "测试声音播放中" else "窗口变化 ${sizes.size} 次" + if (splitBroken) "，声音中断" else "，声音正常",
            actions = if (sizes.isEmpty()) listOf(Action("放不进去") { finish(Outcome(Mark.NO, "放不进去"), "none") }, skip)
            else listOf(Action("完成", primary = true) { finish(if (splitBroken) Outcome(Mark.NO, "声音中断") else Outcome(Mark.OK, "正常"), sizes.joinToString("+") + ",sound:${!splitBroken}") }),
        ),
    )

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // 深浅色变化要重建颜色；窗口大小变化由 ProbeView 自己重新排版
        val dark = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (dark != lastNight && lastNight != -1) { recreate(); return }
        lastNight = dark
        if (running != HandsOn.SPLIT) return
        sizes += "${newConfig.screenWidthDp}x${newConfig.screenHeightDp}${if (isInMultiWindowMode) "m" else ""}"
        val before = ToneService.current?.progress ?: 0
        main.postDelayed({
            if (running == HandsOn.SPLIT) {
                // 用户自己按了暂停不算中断
                if (ToneService.current?.playing == true && (ToneService.current?.progress ?: 0) <= before) splitBroken = true
                showSplit()
            }
        }, 700)
    }

    private var lastNight = -1

    override fun onResume() {
        super.onResume()
        lastNight = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
    }

    override fun onDestroy() {
        check?.cancelled = true
        main.removeCallbacksAndMessages(null)
        Probe.listener = null
        voice?.let { v -> Thread { v.unregister() }.start() }
        media?.let { m -> Thread { m.close() }.start() }
        ToneService.stop(this)
        super.onDestroy()
    }

    private companion object {
        /** 每次打开只问一次权限 */
        var asked = false
        val NAMES = mapOf("play" to "播放", "pause" to "暂停", "next" to "下一首", "prev" to "上一首", "stop" to "停止", "forward" to "快进", "rewind" to "快退", "seek" to "拖动进度", "previous" to "上一首", "searchMusic" to "点播")
    }
}
