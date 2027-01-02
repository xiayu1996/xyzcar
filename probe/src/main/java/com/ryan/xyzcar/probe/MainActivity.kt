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
        if (!loaded) { loaded = true; Saved.load(applicationContext) }
        Probe.report.put("tool", BuildConfig.VERSION_NAME, 0)
        if (savedInstanceState == null) noteOpen(intent)
        if (savedInstanceState == null || Probe.rows.isEmpty()) home() else result()
        // 只在首页提示，不打断检测和拍照
        Update.start(applicationContext) { if (atHome && !isDestroyed) home() }
    }

    private fun attach() {
        val (w, h) = AutoCheck.displaySize(this)
        view = ProbeView(this, ProbeView.scaleFor(w, h)).apply { fitsSystemWindows = true }
        setContentView(view)
    }

    private var atHome = false
    private val appName by lazy { getString(R.string.app_name) }

    private fun home(status: String = intro()) {
        atHome = true
        val update = Update.ready?.let { r -> Action("更新到 ${r.version}") { Update.install(this, r)?.let(::home) } }
        val next = pending.firstOrNull()
        val actions = if (Probe.rows.isEmpty()) listOf(Action("开始检测", primary = true, run = ::ask)) else listOfNotNull(
            next?.let { t -> Action("继续测${t.label}", primary = true) { atHome = false; begin(t) } },
            Action("看结果", primary = next == null) { atHome = false; result() },
            Action("重新自动检查", run = ::ask),
        )
        view.show(Page.Center(appName, status = status, actions = actions + listOfNotNull(update)))
    }

    /** 播放条组件决定正式版怎么做，先测 */
    private val pending get() = tests.filter { it !in Probe.outcomes.keys }.sortedBy { it != HandsOn.COMPONENT }

    private fun intro(): String = when {
        Probe.rows.isEmpty() -> if (Identity.self == null) HOME else "这是换了包名的测试版，用来对比播放条和语音。测完可以卸载。"
        pending.isEmpty() -> "都测过了，结果还在。"
        else -> "测过的结果还在，只剩：" + pending.joinToString("、") { it.label }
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
        // 自动检查会登记再注销，和动手测试用的不能重叠
        dropVoice()
        fun page(label: String, p: Float) = Page.Center("正在检测", status = label, progress = p, actions = listOf(Action("停止", quiet = true) { check?.cancelled = true; check = null; home() }))
        val c = AutoCheck(applicationContext) { label, p -> main.post { if (check?.cancelled == false && running == null) view.show(page(label, p)) } }
        check = c
        view.show(page("正在查看系统", 0f))
        Thread {
            val done = c.run()
            main.post { if (done && check === c) { check = null; Saved.store(applicationContext); result() } }
        }.start()
    }

    private fun result() {
        val (w, h) = AutoCheck.displaySize(this)
        val model = Build.MODEL.let(Redact::clean).take(16)
        val brand = Probe.brand
        Probe.report.put("upd", Update.history, 1)
        view.show(
            Page.Result(
                title = if (brand == Brand.OTHER) model else "${brand.label} $model",
                subtitle = "Android ${Build.VERSION.RELEASE} · ${w}×$h",
                rows = Probe.rows,
                tests = tests.map { t -> Probe.outcomes[t] to Action(t.label) { begin(t) } },
                report = Probe.report,
            ),
        )
    }

    // ---------- 动手测试 ----------

    /** 记下媒体中心现在画出来的卡片上是谁 */
    private fun readCard(key: String) {
        val m = media ?: return
        Thread { Probe.report.put(key, m.card(), 0) }.start()
    }

    private val tests get() = HandsOn.available(Probe.brand, BuildConfig.IDENTITY)

    /** 登记一直保持到退出：取消登记后系统会清掉「默认音乐」，后面的播放条就测不到选中后的样子 */
    private fun keepVoice(oldWay: Boolean = false) {
        if (Probe.brand != Brand.BYD) return
        val v = voice ?: BydVoice(applicationContext).also { voice = it }
        Thread {
            val r = v.register(waitMs = 6000)
            Probe.report.put("voice.reg", r.detail, 0)
            // 旧方式没有注销办法，只在新方式不行，或上一轮什么都没收到时才用
            if (!r.ok || oldWay) v.registerOldWay()
        }.start()
    }

    private fun dropVoice() {
        val v = voice ?: return
        voice = null
        Thread { Probe.report.put("voice.unreg", v.unregister(), 1) }.start()
    }

    private fun begin(t: HandsOn) {
        running = t
        main.removeCallbacksAndMessages(null)
        if (Probe.brand == Brand.BYD) BydMedia(applicationContext).let { m ->
            media = m
            Thread { Probe.report.put("mc.link", m.open(waitMs = 4000), 0) }.start()
        }
        when (t) {
            HandsOn.VOICE -> voiceTest()
            HandsOn.SEARCH -> searchTest()
            HandsOn.WHEEL -> wheelTest()
            HandsOn.BAR -> barTest()
            HandsOn.COMPONENT -> componentTest()
            HandsOn.SPLIT -> splitTest()
            HandsOn.RIVAL -> rivalTest()
            HandsOn.IDENTITY -> identityTest()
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
        closeMapBar()
        ToneService.stop(this)
        if (outcome == null) { result(); return }
        Probe.outcomes[t] = outcome
        Probe.report.put("t.${t.key}", detail ?: outcome.text, 0)
        Saved.store(applicationContext)
        // 停一次车尽量多测几项，做完直接接下一项
        val next = pending.firstOrNull()
        if (next == null) result()
        else view.show(
            Page.Center(
                "接下来测${next.label}", status = "${t.label}：${outcome.text}",
                actions = listOf(Action("开始", primary = true) { begin(next) }, Action("看结果") { result() }),
            ),
        )
    }

    private val skip get() = Action("跳过", quiet = true) { finish(null) }

    /** 请用户说的话；先测不会切走声音的，再测会让别的应用开始播放的。[control] 的不需要选成默认音乐 */
    private enum class Say(val key: String, val words: String, val control: Boolean = false) {
        NEXT("next", "下一首", true),
        PREV("prev", "上一首", true),
        PAUSE("pause", "暂停播放", true),
        RESUME("resume", "继续播放", true),
        FORWARD("forward", "快进三十秒", true),
        PLAY("play", "播放${BydVoice.SAMPLE}"),
        OF("of", "播放${BydVoice.SAMPLE}的歌"),
        HEAR("hear", "我想听${BydVoice.SAMPLE}"),
        PODCAST("podcast", "播放播客${BydVoice.SAMPLE}"),
        APP("app", "用适配检测播放${BydVoice.SAMPLE}"),
        SONG("song", "播放${BydVoice.SINGER}的歌"),
    }

    private fun voiceTest() {
        val again = Probe.outcomes[HandsOn.VOICE]?.mark == Mark.NO
        keepVoice(oldWay = again)
        sayRest(Say.entries.filter { it.control }, if (again) "v2." else "v1.")
    }

    /** 实车：只有被选成默认音乐，「播放某某」才会发过来，所以先请用户选好 */
    private fun searchTest() {
        val again = Probe.outcomes[HandsOn.SEARCH]?.mark == Mark.NO
        keepVoice(oldWay = again)
        val words = Say.entries.filter { !it.control }
        fun go() = sayRest(words, if (again) "s2." else "s1.")
        if (Probe.brand != Brand.BYD) { go(); return }
        ToneService.start(this, play = false)
        var now: String? = null
        var left = false
        fun next() {
            if (left) return
            left = true
            Probe.report.put("dm", if (now == packageName) "self" else now ?: "unreadable", 0)
            go()
        }
        fun show() = view.show(
            Page.Center(
                "把默认音乐选成“$appName”", lead = "设置 → 语音 → 个性化 → 默认音乐。选好后回到这里",
                status = now?.let { "现在选的是：${appLabel(it)}" } ?: "正在读取现在的选择", waiting = true,
                actions = listOf(Action("选不了，直接测") { next() }, skip),
            ),
        )
        fun poll() {
            if (left || running != HandsOn.SEARCH) return
            Thread {
                val v = BydSettings.defaultMusic(applicationContext)
                main.post {
                    if (left || running != HandsOn.SEARCH) return@post
                    now = v
                    // 人还在设置里时先不开始，等回到这里
                    if (v == packageName && front) next() else { show(); main.postDelayed(::poll, 1000) }
                }
            }.start()
        }
        show()
        poll()
    }

    private fun appLabel(pkg: String): String = when (pkg) {
        packageName -> appName
        "" -> "没有选"
        else -> try {
            packageManager.getApplicationInfo(pkg, 0).loadLabel(packageManager).toString().take(16)
        } catch (_: PackageManager.NameNotFoundException) {
            "其他应用"
        }
    }

    /** 只问还没有答案的句子；都问过了，说明用户想重测，就从头来 */
    private fun sayRest(all: List<Say>, prefix: String) {
        val rest = all.filter { Probe.report[prefix + it.key + ".saw"] == null }
        if (rest.isEmpty()) Probe.report.remove { k -> all.any { k == prefix + it.key || k.startsWith(prefix + it.key + ".") } }
        say(all, rest.ifEmpty { all }, 0, prefix)
    }

    private fun say(all: List<Say>, words: List<Say>, i: Int, prefix: String) {
        val s = words.getOrNull(i)
        if (s == null) {
            val heard = all.filter { Probe.report[prefix + it.key + ".got"] != null }
            val any = heard.isNotEmpty()
            finish(Outcome(if (any) Mark.OK else Mark.NO, if (any) "收到 ${heard.size}/${all.size} 句" else "没收到"), heard.joinToString("+") { it.key }.ifEmpty { "none" })
            return
        }
        // 每一句都从「正在播放」开始，结果才能互相比较
        ToneService.start(this, play = true)
        Probe.scene(prefix + s.key)
        var got: String? = null
        fun show() = view.show(
            Page.Center(
                "“${s.words}”", lead = "第 ${i + 1} 句，共 ${words.size} 句。唤醒语音助手后说",
                status = got?.let { "已收到：$it" } ?: "说完等几秒，再选发生了什么", waiting = true,
                actions = listOf("照做了" to "ok", "别的应用播放了" to "other", "说做不到" to "refused", "没有动静" to "silent")
                    .map { (label, key) ->
                        Action(label) {
                            Probe.report.put(prefix + s.key + ".saw", key, 0)
                            // 中途退出也不用重说已经说过的
                            Saved.store(applicationContext)
                            say(all, words, i + 1, prefix)
                        }
                    } + skip,
            ),
        )
        Probe.listener = { e ->
            if (!e.query && e.channel != "wake") {
                // 点播要知道小迪到底发来什么文字，正式版才能照着找节目
                val text = e.text?.takeIf { !s.control && it.isNotEmpty() }
                Probe.report.put(prefix + s.key + ".got", text ?: e.action, 0)
                got = (NAMES[e.action] ?: e.action) + text?.let { "（$it）" }.orEmpty()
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
        keepVoice()
        ToneService.start(this, play = true)
        Probe.scene("bar")
        if (Probe.brand == Brand.BYD) Thread {
            // 选没选成默认音乐，可能影响播放条认不认
            Probe.report.put("bar.dm", BydSettings.defaultMusic(applicationContext)?.let { if (it == packageName) "self" else it } ?: "unreadable", 0)
        }.start()
        fun choose(shown: String) = view.show(
            Page.Center(
                "播放条里能选到“$appName”吗？", status = "有的播放条可以点开，换一个音乐应用。",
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
        main.postDelayed({ readCard("bar.card") }, 5000)
        var asking = true
        fun use() = view.show(
            Page.Center(
                "打开地图三分屏，点播放条的“暂停”和“下一首”", waiting = true,
                lead = "只点屏幕，不要按方向盘",
                status = if (control.isEmpty()) "测试声音播放中，试完回到这里" else "已收到：" + control.joinToString("、") { NAMES[it] ?: it },
                actions = listOf(Action("试完了", primary = true) { asking = false; readCard("bar.card2"); look() }, Action("没有播放条") { asking = false; finish(Outcome(Mark.UNKNOWN, "没有播放条"), "nobar") }, skip),
            ),
        )
        Probe.listener = { e -> if (e.channel == "media" && asking) { control += e.action; use() } }
        use()
    }

    // ---------- 播放条组件 ----------

    private var mapBar: MapBar? = null

    private fun closeMapBar() { mapBar?.let { m -> mapBar = null; Thread { m.close() }.start() } }

    /** 正式版不换包名、只带一个小组件，播放条能不能用 */
    private fun componentTest(said: String? = null) {
        val state = Identity.COSMOS.state(this)
        val old = state == Identity.State.COMPONENT && MapBar.outdated(this)
        Probe.report.put("comp", state.name.lowercase() + if (old) ",old" else "", 0)
        val (status, actions) = when {
            state == Identity.State.OFFICIAL -> "组件和官方小宇宙包名相同。先卸载官方小宇宙，再来测。" to emptyList()
            state == Identity.State.COMPONENT && !old -> "组件已装好。测试时会放测试声音。" to listOf(
                Action("开始", primary = true) { tryComponent() },
                Action("卸载组件") { try { startActivity(Identity.COSMOS.removeIntent()) } catch (_: RuntimeException) { componentTest("请到系统的应用管理里卸载“小宇宙播放条”。") } },
            )
            else -> "组件没有界面，也不会出现在桌面。装好后回到这里。" to listOf(Action("安装组件", primary = true) {
                Thread {
                    val r = Update.component(applicationContext)
                    main.post { if (!isDestroyed && running == HandsOn.COMPONENT) (if (r == null) "取不出组件，请重装本工具。" else Update.install(this, r))?.let { componentTest(it) } }
                }.start()
            })
        }
        view.show(Page.Center("播放条组件", lead = "看播放条能不能通过一个小组件显示本工具", status = said ?: status, actions = actions + skip))
    }

    private fun tryComponent() {
        val m = MapBar(applicationContext)
        mapBar = m
        ToneService.start(this, play = true)
        Probe.scene("comp.bar")
        fun live() = mapBar === m && running == HandsOn.COMPONENT
        fun page(s: String) = view.show(Page.Center("正在连接车机", status = s, waiting = true, actions = listOf(skip)))
        page("大约 20 秒")
        Thread {
            val r = m.open(waitMs = 6000)
            Probe.report.put("comp.bind", r, 0)
            if (r != "ok") { main.post { if (live()) finish(Outcome(Mark.NO, "连不上组件"), "bind:$r") }; return@Thread }
            waitFor(3000) { ToneService.current?.playing == true }
            // 车机的媒体中心认了哪种方式，就用哪种去看播放条；都不认也照样看一眼
            var hit: MapBar.Mode? = null
            for (mode in MapBar.Mode.entries) {
                if (!live()) return@Thread
                m.use(mode)
                val ok = waitFor(4000) { media?.source?.startsWith(Identity.COSMOS.pkg) == true }
                Probe.report.put("comp.m${mode.ordinal}", media?.source ?: "none", 0)
                if (ok) { hit = mode; break }
            }
            val used = hit?.ordinal?.toString() ?: "none"
            if (hit == null) m.use(MapBar.Mode.BOTH)
            main.post { if (live()) { readCard("comp.card"); componentBar(used) } }
        }.start()
    }

    /** 不能在主线程调用 */
    private fun waitFor(ms: Long, ok: () -> Boolean): Boolean {
        repeat((ms / 100).toInt()) { if (ok()) return true; Thread.sleep(100) }
        return ok()
    }

    private fun componentBar(mode: String) {
        val bar = linkedSetOf<String>()
        fun wheel(shown: String) {
            val keys = linkedSetOf<String>()
            fun done() {
                val o = when {
                    shown == "self" && bar.isNotEmpty() -> Outcome(Mark.OK, "可以用")
                    shown == "self" -> Outcome(Mark.UNKNOWN, "只能显示")
                    else -> Outcome(Mark.NO, "不能用")
                }
                finish(o, "mode:$mode,shown:$shown,bar:${bar.joinToString("+").ifEmpty { "none" }},wheel:${keys.joinToString("+").ifEmpty { "none" }}")
            }
            fun show() = view.show(
                Page.Center(
                    "按方向盘的“下一首”和“暂停”", lead = "看按键还能不能控制", waiting = true,
                    status = if (keys.isEmpty()) "测试声音播放中" else "已收到：" + names(keys),
                    actions = listOf(Action("完成", primary = true) { done() }),
                ),
            )
            ToneService.current?.setPlaying(true)
            Probe.scene("comp.wheel")
            Probe.listener = { e -> if (e.channel == "media" || e.channel == MapBar.CHANNEL) { keys += e.channel + "." + e.action; show() } }
            show()
        }
        fun look() = view.show(
            Page.Center(
                "播放条上显示的是什么？", status = "看歌名那一行。",
                actions = listOf(MapBar.TITLE to "self", ToneService.TITLE to "host", "其他应用" to "other", "空白或没有播放条" to "blank").map { (label, shown) -> Action(label) { wheel(shown) } },
            ),
        )
        fun use() = view.show(
            Page.Center(
                "打开地图三分屏，点播放条的“暂停”和“下一首”", lead = "只点屏幕，不要按方向盘", waiting = true,
                status = if (bar.isEmpty()) "显示“${MapBar.TITLE}”就是成功，试完回到这里" else "已收到：" + names(bar),
                actions = listOf(Action("试完了", primary = true) { Probe.listener = null; readCard("comp.card2"); look() }, skip),
            ),
        )
        Probe.listener = { e -> if (e.channel == "media" || e.channel == MapBar.CHANNEL) { bar += e.channel + "." + e.action; use() } }
        use()
    }

    private fun names(keys: Set<String>) = keys.map { it.substringAfter('.') }.distinct().joinToString("、") { NAMES[it] ?: it }

    // ---------- 对比其他应用 ----------

    /** 本工具显示不出来时，看别的应用能不能显示：能，就说明系统是挑应用的 */
    private fun rivalTest() {
        val apps = (Known.MUSIC + (Known.XYZCAR to "xyzcar")).filterKeys { it != packageName && packageManager.getLaunchIntentForPackage(it) != null }.toList()
        Probe.report.put("rival.apps", apps.joinToString("+") { it.second }.ifEmpty { "none" }, 1)
        pickRival(apps, linkedMapOf())
    }

    private fun pickRival(apps: List<Pair<String, String>>, seen: MutableMap<String, String>) {
        val rest = apps.filter { it.second !in seen }.take(5)
        fun done() {
            if (seen.isEmpty()) { finish(null); return }
            val shown = seen.values.count { it == "shown" || it == "works" }
            finish(Outcome(if (shown > 0) Mark.OK else Mark.NO, if (shown > 0) "$shown 个能显示" else "都不显示"), seen.entries.joinToString("+") { "${it.key}:${it.value}" })
        }
        if (rest.isEmpty() && seen.isNotEmpty()) { done(); return }
        Probe.scene(null)
        view.show(
            Page.Center(
                if (rest.isEmpty()) "没有找到其他音乐应用" else "选一个应用来对比",
                status = if (rest.isEmpty()) "装上小宇宙或汽水音乐再来测，最能说明问题。" else "打开后放点声音，再到地图三分屏看播放条，然后回到这里。",
                actions = rest.map { (pkg, key) -> Action(appLabel(pkg)) { rival(pkg, key, apps, seen) } } + Action(if (seen.isEmpty()) "跳过" else "完成", quiet = true) { done() },
            ),
        )
    }

    private var rivalKey: String? = null

    private fun rival(pkg: String, key: String, apps: List<Pair<String, String>>, seen: MutableMap<String, String>) {
        Probe.scene("rival.$key")
        rivalKey = key
        fun answer(what: String) { rivalKey = null; seen[key] = what; pickRival(apps, seen) }
        view.show(
            Page.Center(
                "播放条显示的是“${appLabel(pkg)}”吗？", lead = "看完地图三分屏下面的播放条再选", waiting = true,
                actions = listOf("是，也能暂停" to "works", "是，按了没用" to "shown", "不是" to "no", "没有播放条" to "nobar").map { (l, w) -> Action(l) { answer(w) } },
            ),
        )
        try {
            startActivity(checkNotNull(packageManager.getLaunchIntentForPackage(pkg)))
        } catch (_: RuntimeException) {
            answer("noopen")
        }
    }

    // ---------- 换包名测试 ----------

    private val opened = linkedSetOf<String>()

    private fun identityTest(status: String = "播放条可能只认固定的几个应用。装一个换了包名的检测工具，看它认不认。") {
        val states = Identity.entries.associateWith { it.state(this) }
        Probe.report.put("identity", states.entries.joinToString("+") { "${it.key.key}:${it.value.name.lowercase()}" }, 0)
        val acts = states.flatMap { (id, state) ->
            when (state) {
                Identity.State.NONE -> listOf(Action("安装${id.official}包名版") { getIdentity(id) })
                Identity.State.OURS -> listOf(
                    Action("打开${id.official}包名版", primary = true) {
                        opened += id.key
                        // 两个工具同时登记会互相影响
                        dropVoice()
                        id.openIntent(this)?.let { i -> try { startActivity(i) } catch (_: RuntimeException) { identityTest("打不开，请从桌面打开。") } }
                    },
                    Action("卸载${id.official}包名版") { try { startActivity(id.removeIntent()) } catch (_: RuntimeException) { identityTest("请到系统的应用管理里卸载。") } },
                )
                Identity.State.COMPONENT -> listOf(Action("已装播放条组件") { identityTest("播放条组件用了同一个包名。要测这一项，先到“播放条组件”里卸载它。") })
                Identity.State.OFFICIAL -> listOf(Action("已装官方${id.official}") { identityTest("包名相同，不能同时装。已装官方${id.official}时，用“对比其他应用”就能测。") })
            }
        }
        view.show(
            Page.Center(
                "换包名测试", lead = "在换包名的版本里也做语音和播放条测试，并拍下它的结果", status = status,
                actions = acts + Action("完成", quiet = true) { finish(if (opened.isEmpty()) null else Outcome(Mark.UNKNOWN, "测了 ${opened.size} 个"), opened.joinToString("+")) },
            ),
        )
    }

    private fun getIdentity(id: Identity) {
        view.show(Page.Center("正在下载", status = "${id.official}包名版，约 120 KB，请稍等", waiting = true, actions = listOf(Action("返回", quiet = true) { identityTest() })))
        Update.identity(applicationContext, id) { r ->
            if (isDestroyed || running != HandsOn.IDENTITY) return@identity
            val said = if (r == null) "下载失败，请检查网络，过几分钟再试。" else Update.install(this, r)
            identityTest(said ?: "装好后回到这里，点“打开”。")
        }
    }

    private var leftAt = 0L
    private var leftPlaying = false
    /** 离开界面时声音有没有继续放；离开时本来就停着的不算 */
    private var away: Boolean? = null

    override fun onStop() {
        super.onStop()
        // 还没检查过就没有可存的
        if (Probe.rows.isNotEmpty()) Saved.store(applicationContext)
        leftAt = ToneService.current?.progress ?: 0
        leftPlaying = ToneService.current?.playing == true
    }

    override fun onStart() {
        super.onStart()
        // 刚从对比的应用回来，它还在放，这时的卡片最准
        rivalKey?.let { if (running == HandsOn.RIVAL) readCard("rival.$it.card") }
        // 从安装或卸载界面回来，刷新按钮
        if (running == HandsOn.IDENTITY) identityTest()
        if (running == HandsOn.COMPONENT && mapBar == null) componentTest()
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

    private var front = false

    override fun onPause() {
        front = false
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        front = true
        lastNight = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
    }

    override fun onDestroy() {
        check?.cancelled = true
        main.removeCallbacksAndMessages(null)
        Probe.listener = null
        voice?.let { v -> Thread { v.unregister() }.start() }
        media?.let { m -> Thread { m.close() }.start() }
        closeMapBar()
        ToneService.stop(this)
        super.onDestroy()
    }

    private companion object {
        const val HOME = "检查这台车机能不能用语音、方向盘、分屏和播放条控制播放。"
        /** 每次打开只问一次权限 */
        var asked = false
        var loaded = false
        val NAMES = mapOf("play" to "播放", "pause" to "暂停", "next" to "下一首", "prev" to "上一首", "stop" to "停止", "forward" to "快进", "rewind" to "快退", "seek" to "拖动进度", "previous" to "上一首", "searchMusic" to "点播")
    }
}
