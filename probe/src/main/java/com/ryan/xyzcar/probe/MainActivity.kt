package com.ryan.xyzcar.probe

import android.app.Activity
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager

class MainActivity : Activity() {
    private lateinit var view: ProbeView
    private val main = Handler(Looper.getMainLooper())
    private var check: AutoCheck? = null
    private var running: HandsOn? = null
    private var voice: BydVoice? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 检测和拍照期间不要熄屏
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        attach()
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
        view.show(Page.Center("XYZCar 适配检测", status = status, actions = listOfNotNull(Action("开始检测", primary = true, run = ::start), update)))
    }

    private fun start() {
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
                tests = HandsOn.entries.map { t -> Probe.outcomes[t].orEmpty() to Action(t.label) { begin(t) } },
                report = Probe.report,
            ),
        )
    }

    // ---------- 动手测试 ----------

    private fun begin(t: HandsOn) {
        running = t
        main.removeCallbacksAndMessages(null)
        when (t) {
            HandsOn.VOICE -> voiceTest()
            HandsOn.WHEEL -> wheelTest()
            HandsOn.BAR -> barTest()
            HandsOn.SPLIT -> splitTest()
        }
    }

    /** [outcome] 为 null 表示跳过，不改原来的结果 */
    private fun finish(outcome: String?, detail: String? = null) {
        val t = running ?: return
        running = null
        main.removeCallbacksAndMessages(null)
        Probe.listener = null
        voice?.let { v ->
            voice = null
            Thread { Probe.report.put("voice.unreg", v.unregister(), 1) }.start()
        }
        ToneService.stop(this)
        if (outcome != null) {
            Probe.outcomes[t] = outcome
            Probe.report.put("t.${t.key}", detail ?: outcome, 0)
        }
        result()
    }

    private val skip get() = Action("跳过", quiet = true) { finish(null) }

    private fun voiceTest() {
        ToneService.start(this, play = false)
        if (Probe.brand == Brand.BYD) {
            val v = BydVoice(applicationContext)
            voice = v
            Thread {
                val r = v.register(waitMs = 6000)
                Probe.report.put("voice.reg", r.detail, 0)
                if (!r.ok) v.registerOldWay()
            }.start()
        }
        waitVoice()
    }

    /** 等 30 秒；再试一次时沿用已有的登记，并补上旧方式 */
    private fun waitVoice() {
        var left = 30
        var asked = 0
        var over = false
        fun waiting() = view.show(
            Page.Center(
                "“播放${BydVoice.SAMPLE}”",
                lead = if (Probe.brand == Brand.BYD) "测试期间会登记为音乐应用。唤醒语音助手后说" else "唤醒语音助手后说",
                status = if (asked > 0) "语音助手来询问过 $asked 次，剩余 $left 秒" else "还没有收到，剩余 $left 秒",
                waiting = true, actions = listOf(skip),
            ),
        )
        fun end(p: Page) {
            over = true
            main.removeCallbacksAndMessages(null)
            view.show(p)
        }
        val again = Action("再试一次") { voice?.let { v -> Thread { v.registerOldWay() }.start() }; waitVoice() }
        Probe.listener = listener@{ e ->
            // 播放控制也可能来自方向盘，不算作点播
            if (over || e.channel == "media" || e.channel == "wake") return@listener
            if (e.query) { asked++; waiting(); return@listener }
            end(
                Page.Center(
                    "收到语音指令", done = true, status = "${e.action}，${if (e.named) "带节目名" else "没有节目名"}",
                    actions = listOf(Action("完成", primary = true) { finish("收到指令", "${e.channel}:${e.action},named:${e.named}") }, again),
                ),
            )
        }
        val tick = object : Runnable {
            override fun run() {
                if (--left > 0) {
                    waiting()
                    main.postDelayed(this, 1000)
                } else end(
                    Page.Center(
                        "没有收到语音指令", status = if (asked > 0) "语音助手来询问过 $asked 次，但没有发送指令。" else null,
                        actions = listOf(Action("完成", primary = true) { finish("没收到", "none,asked:$asked") }, again),
                    ),
                )
            }
        }
        waiting()
        main.postDelayed(tick, 1000)
    }

    private fun wheelTest() {
        val got = linkedSetOf<String>()
        fun show() = view.show(
            Page.Center(
                "按方向盘的“下一首”和“暂停”", waiting = true,
                status = if (got.isEmpty()) "测试声音播放中" else "已收到：" + got.joinToString("、"),
                actions = if (got.isEmpty()) listOf(Action("没有反应") { finish("没反应", "none") }, skip)
                else listOf(Action("完成", primary = true) { finish("收到 ${got.size} 种", got.joinToString("+")) }),
            ),
        )
        ToneService.start(this, play = true)
        Probe.listener = { e -> if (e.channel == "media") { got += NAMES[e.action] ?: e.action; Probe.report.put("wheel.${e.action}", e.from ?: "?", 1); show() } }
        show()
    }

    private fun barTest() {
        val control = linkedSetOf<String>()
        awayFrames = null
        fun done(outcome: String, key: String) = finish(outcome, "$key,control:${control.joinToString("+").ifEmpty { "none" }},away:${awayFrames ?: "?"}")
        ToneService.start(this, play = true)
        Probe.listener = { e -> if (e.channel == "media") { control += e.action; Probe.report.put("bar.${e.action}", e.from ?: "?", 1) } }
        view.show(
            Page.Center(
                "地图下面的播放条显示了什么？",
                status = "测试声音播放中。打开地图三分屏，点一下暂停和下一首，再回来选。",
                actions = listOf(
                    Action("测试声音") { done(if (control.isEmpty()) "只能显示" else "可控制", "shown") },
                    Action("其他音乐") { done("显示其他音乐", "other") },
                    Action("没有变化") { done("没有变化", "none") },
                ),
            ),
        )
    }

    private var leftAt = 0
    private var awayFrames: Boolean? = null

    override fun onStop() {
        super.onStop()
        leftAt = ToneService.current?.progress ?: 0
    }

    override fun onStart() {
        super.onStart()
        // 离开界面这段时间声音有没有继续放
        if (running == HandsOn.BAR) awayFrames = (ToneService.current?.progress ?: 0) > leftAt
    }

    private val sizes = linkedSetOf<String>()
    private var splitBroken = false

    private fun splitTest() {
        sizes.clear()
        splitBroken = false
        ToneService.start(this, play = true)
        showSplit()
    }

    private fun showSplit() = view.show(
        Page.Center(
            "把本工具放进分屏，再拖动大小", waiting = true,
            status = if (sizes.isEmpty()) "测试声音播放中" else "窗口变化 ${sizes.size} 次" + if (splitBroken) "，声音中断" else "，声音正常",
            actions = if (sizes.isEmpty()) listOf(Action("放不进去") { finish("放不进去", "none") }, skip)
            else listOf(Action("完成", primary = true) { finish(if (splitBroken) "声音中断" else "正常", sizes.joinToString("+") + ",sound:${!splitBroken}") }),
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
                if ((ToneService.current?.progress ?: 0) <= before) splitBroken = true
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
        ToneService.stop(this)
        super.onDestroy()
    }

    private companion object {
        val NAMES = mapOf("play" to "播放", "pause" to "暂停", "next" to "下一首", "prev" to "上一首", "stop" to "停止", "forward" to "快进", "rewind" to "快退", "seek" to "拖动进度")
    }
}
