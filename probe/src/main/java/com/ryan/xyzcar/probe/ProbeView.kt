package com.ryan.xyzcar.probe

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.zxing.common.BitMatrix
import kotlin.math.roundToInt

class Action(val label: String, val primary: Boolean = false, val quiet: Boolean = false, val run: () -> Unit)

sealed interface Page {
    /** 居中的一页：提示、标题、状态文字、按钮 */
    data class Center(
        val title: String,
        val lead: String? = null,
        val status: String? = null,
        val waiting: Boolean = false,
        val done: Boolean = false,
        val progress: Float? = null,
        val actions: List<Action> = emptyList(),
    ) : Page

    data class Result(
        val title: String,
        val subtitle: String,
        val rows: List<Row>,
        val tests: List<Pair<Outcome?, Action>>,
        val report: Report,
    ) : Page
}

/** 全部界面。尺寸按整块屏幕换算，和正式版同一基准：1280×720 */
@SuppressLint("ViewConstructor")
class ProbeView(context: Context, private val scale: Float) : FrameLayout(context) {
    private val dark = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    private val text = if (dark) 0xFFF2F2F4.toInt() else 0xFF1A1A1C.toInt()
    private val sub = if (dark) 0xFFA0A0A7.toInt() else 0xFF75757B.toInt()
    private val card = if (dark) 0xFF1B1C1F.toInt() else 0xFFFFFFFF.toInt()
    private val fill = if (dark) 0xFF1F2024.toInt() else 0xFFF2F3F5.toInt()
    private val line = if (dark) 0xFF2A2B2F.toInt() else 0xFFEFEFF2.toInt()
    private val border = if (dark) 0xFF2E2F34.toInt() else 0xFFE6E6EA.toInt()
    private val accent = if (dark) 0xFF6CC6EE.toInt() else 0xFF17719F.toInt()
    private val onAccent = if (dark) 0xFF06212E.toInt() else 0xFFFFFFFF.toInt()
    private val good = if (dark) 0xFF6FD39A.toInt() else 0xFF1F8A4C.toInt()
    private val bad = if (dark) 0xFFFF8A80.toInt() else 0xFFD32F2F.toInt()

    private var page: Page? = null
    private var lead: TextView? = null
    private var status: TextView? = null
    private var bar: ProgressLine? = null

    init {
        setBackgroundColor(if (dark) 0xFF121214.toInt() else 0xFFFFFFFF.toInt())
    }

    private fun px(dp: Int) = (dp * scale).roundToInt()

    fun show(p: Page) {
        val old = page
        page = p
        // 同一页只变文字和进度时原地更新，不重播进场动画
        if (old is Page.Center && p is Page.Center && old.title == p.title && old.actions.map { it.label } == p.actions.map { it.label } && (old.status == null) == (p.status == null)) {
            lead?.text = p.lead
            status?.text = p.status
            p.progress?.let { bar?.to(it) }
            return
        }
        if (width > 0) swap(build(p), animate = true)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // 布局过程中不能增删子视图，排到这一轮之后
        if (page != null) post { page?.let { swap(build(it), animate = false) } }
    }

    /** 截图测试没有消息循环，直接按给定尺寸搭好 */
    fun showNow(p: Page, w: Int, h: Int) {
        page = p
        removeAllViews()
        addView(build(p, w, h))
    }

    private fun swap(next: View, animate: Boolean) {
        val old = (0 until childCount).map(::getChildAt)
        addView(next, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        if (!animate) {
            old.forEach(::removeView)
            return
        }
        next.alpha = 0f
        next.translationY = px(12).toFloat()
        next.animate().alpha(1f).translationY(0f).setDuration(240).setInterpolator(DecelerateInterpolator()).start()
        old.forEach { v ->
            v.isEnabled = false
            v.animate().alpha(0f).setDuration(140).withEndAction { removeView(v) }.start()
        }
    }

    private fun build(p: Page, w: Int = width - paddingLeft - paddingRight, h: Int = height - paddingTop - paddingBottom): View {
        lead = null; status = null; bar = null
        return when (p) {
            is Page.Center -> center(p, w < px(600))
            is Page.Result -> result(p, w, h)
        }
    }

    private fun center(p: Page.Center, narrow: Boolean): View {
        val col = column().apply {
            gravity = Gravity.CENTER
            setPadding(px(if (narrow) 16 else 32), px(20), px(if (narrow) 16 else 32), px(20))
        }
        val gap = px(24)
        if (p.waiting) col.addView(Pulse(context, accent), LinearLayout.LayoutParams(px(20), px(20)))
        if (p.done) col.addView(MarkView(context, Mark.OK, good), LinearLayout.LayoutParams(px(48), px(48)))
        p.lead?.let { col.addView(label(it, 24, sub).also { v -> lead = v; v.gravity = Gravity.CENTER; v.maxWidth = px(760) }, top(gap)) }
        col.addView(label(p.title, if (narrow) 32 else 42, text, bold = true).apply { gravity = Gravity.CENTER }, top(px(16)))
        p.progress?.let { col.addView(ProgressLine(context, fill, accent).also { v -> bar = v; v.to(it) }, LinearLayout.LayoutParams(px(if (narrow) 320 else 560), px(10)).apply { topMargin = gap }) }
        p.status?.let { col.addView(label(it, 24, sub).also { v -> status = v; v.gravity = Gravity.CENTER; v.maxWidth = px(860) }, top(px(16))) }
        // 超过三个就排成两列，一眼能选
        val many = p.actions.size > 3
        val rows = p.actions.chunked(if (narrow) 1 else if (many) 2 else 3)
        rows.forEachIndexed { r, cells ->
            val row = LinearLayout(context).apply { gravity = Gravity.CENTER }
            cells.forEachIndexed { i, a ->
                row.addView(button(a), LinearLayout.LayoutParams(if (narrow || many) px(320) else LayoutParams.WRAP_CONTENT, px(if (many) 76 else 80)).apply { if (i > 0) leftMargin = px(16) })
            }
            col.addView(row, top(px(if (r == 0) 28 else 12)))
        }
        return ScrollView(context).apply { isScrollbarFadingEnabled = false; isFillViewport = true; addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)) }
    }

    private fun result(p: Page.Result, w: Int, h: Int): View {
        val wide = w >= px(760)
        val roomy = w >= px(1100)
        val pad = px(if (!wide) 16 else if (roomy) 32 else 20)
        val gap = px(if (roomy) 32 else 20)
        val below = px(100) // 二维码下面的文字或翻页按钮
        val side = if (wide) minOf(px(if (roomy) 468 else 400), h - pad * 2 - below) else minOf(px(468), w - pad * 2, h - pad * 2 - below)
        val code = codeCard(p.report, side)

        val left = column()
        left.addView(LinearLayout(context).apply {
            orientation = if (roomy) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            addView(label(p.title, 30, text, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            addView(label(p.subtitle, 19, sub).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { if (roomy) { leftMargin = px(14); bottomMargin = px(3) } })
        })
        val twoCols = roomy || (!wide && w >= px(560))
        val lines = (p.rows.size + if (twoCols) 1 else 0) / if (twoCols) 2 else 1
        val testCols = if (w < px(420)) 1 else if (roomy) 3 else 2
        val testRows = (p.tests.size + testCols - 1) / testCols
        // 横屏时把行高压到刚好一屏放完，不让下面的测试按钮被切掉
        val used = pad * 2 + px(if (roomy) 44 else 76) + px(10) + px(12) + px(76) * testRows + px(12) * (testRows - 1)
        val rowH = if (wide) ((h - used) / lines).coerceIn(px(26), px(if (roomy) 46 else 34)) else px(46)
        left.addView(grid(p.rows.map { fact(it, if (rowH < px(36)) 18 else 20) }, if (twoCols) 2 else 1, rowH, px(28), 0), top(px(10), LayoutParams.MATCH_PARENT))
        if (wide) left.addView(View(context), LinearLayout.LayoutParams(0, 0, 1f))
        left.addView(grid(p.tests.map { (value, a) -> test(value, a) }, testCols, px(76), px(12), px(12)), top(px(12), LayoutParams.MATCH_PARENT))

        if (wide) return LinearLayout(context).apply {
            setPadding(pad, pad, pad, pad)
            gravity = Gravity.CENTER_VERTICAL
            addView(left, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            addView(code, LinearLayout.LayoutParams(side, LayoutParams.WRAP_CONTENT).apply { leftMargin = gap })
        }.let { row ->
            // 内容比窗口高时可以滚动，不裁掉
            ScrollView(context).apply { isScrollbarFadingEnabled = false; isFillViewport = true; addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)) }
        }
        val col = column().apply {
            setPadding(pad, pad, pad, pad)
            addView(code, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(left, top(px(16), LayoutParams.MATCH_PARENT))
        }
        return ScrollView(context).apply { isScrollbarFadingEnabled = false; addView(col) }
    }

    private fun codeCard(report: Report, side: Int): View {
        val modules = Report.modulesFor(side)
        val col = column().apply { gravity = Gravity.CENTER_HORIZONTAL }
        if (modules == null) {
            col.background = round(fill, 20)
            col.setPadding(px(20), px(20), px(20), px(20))
            col.addView(label("切到全屏再拍照", 22, text, bold = true))
            return col
        }
        val pages = report.pages(modules)
        val code = CodeView(context, pages[0].matrix, px(20).toFloat(), border)
        col.addView(code, LinearLayout.LayoutParams(side, side))
        if (pages.size == 1) {
            col.addView(label("拍下整个屏幕即可", 22, text, bold = true), top(px(12)))
            return col
        }
        var at = 0
        fun hint() = "共 ${pages.size} 张，这是第 ${at + 1} 张。拍完换下一张"
        val next = label(hint(), 20, text, bold = true).apply { gravity = Gravity.CENTER }
        press(next, card, 20, run = {
            at = (at + 1) % pages.size
            next.text = hint()
            code.animate().alpha(0f).setDuration(120).withEndAction {
                code.show(pages[at].matrix)
                code.animate().alpha(1f).setDuration(160).start()
            }.start()
        })
        col.addView(next, LinearLayout.LayoutParams(side, px(76)).apply { topMargin = px(12) })
        return col
    }

    private fun color(m: Mark) = when (m) { Mark.OK -> good; Mark.NO -> bad; Mark.UNKNOWN -> sub }

    private fun fact(r: Row, size: Int): View = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = BottomLine(line, scale)
        addView(MarkView(context, r.mark, color(r.mark)), LinearLayout.LayoutParams(px(24), px(24)))
        addView(label(r.name, size, sub).apply { maxLines = 1 }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = px(10) })
        addView(label(r.value, size, text, bold = true).apply { maxLines = 1 })
        contentDescription = "${r.name}，${r.value}"
    }

    private fun test(o: Outcome?, a: Action): View = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(20), 0, px(20), 0)
        addView(column().apply {
            addView(label(a.label, 22, text, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            addView(label(o?.text ?: "去测试", 16, sub).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        if (o != null) addView(MarkView(context, o.mark, color(o.mark)), LinearLayout.LayoutParams(px(24), px(24)).apply { leftMargin = px(8) })
        contentDescription = "${a.label}，${o?.text ?: "去测试"}"
        press(this, card, 20, a.run)
    }

    private fun button(a: Action): View = label(a.label, 24, when { a.primary -> onAccent; a.quiet -> sub; else -> text }, bold = true).apply {
        gravity = Gravity.CENTER
        minWidth = px(200)
        setPadding(px(36), 0, px(36), 0)
        press(this, if (a.primary) accent else card, 24, a.run, stroke = !a.primary && !a.quiet)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun press(v: View, color: Int, radius: Int, run: () -> Unit, stroke: Boolean = true) {
        val shape = round(color, radius)
        if (stroke) shape.setStroke(maxOf(1, px(1)), border)
        v.background = RippleDrawable(ColorStateList.valueOf(sub and 0x33FFFFFF), shape, round(0xFFFFFFFF.toInt(), radius))
        v.isClickable = true
        v.isFocusable = true
        v.setOnClickListener { if (v.isAttachedToWindow) run() }
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> view.animate().scaleX(0.97f).scaleY(0.97f).setDuration(90).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.animate().scaleX(1f).scaleY(1f).setDuration(160).start()
            }
            false
        }
    }

    private fun grid(views: List<View>, cols: Int, rowH: Int, gapX: Int, gapY: Int): View = column().apply {
        views.chunked(cols).forEachIndexed { i, cells ->
            val row = LinearLayout(context)
            for (c in 0 until cols) {
                val lp = LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply { if (c > 0) leftMargin = gapX }
                row.addView(cells.getOrNull(c) ?: View(context), lp)
            }
            addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, rowH).apply { if (i > 0) topMargin = gapY })
        }
    }

    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private fun top(m: Int, w: Int = LayoutParams.WRAP_CONTENT) = LinearLayout.LayoutParams(w, LayoutParams.WRAP_CONTENT).apply { topMargin = m }
    private fun round(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = px(radius).toFloat() }
    private fun label(s: String, size: Int, color: Int, bold: Boolean = false) = TextView(context).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size * scale)
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setLineSpacing(0f, 1.12f)
    }

    companion object {
        /** 与正式版 autoDensityFor 同一算法 */
        fun scaleFor(w: Int, h: Int): Float = minOf(maxOf(w, h) / 1280f, minOf(w, h) / 720f).coerceIn(0.8f, 4f)
    }
}

private class BottomLine(color: Int, private val w: Float) : android.graphics.drawable.Drawable() {
    private val paint = Paint().apply { this.color = color }
    override fun draw(c: Canvas) = c.drawRect(bounds.left.toFloat(), bounds.bottom - w, bounds.right.toFloat(), bounds.bottom.toFloat(), paint)
    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(f: android.graphics.ColorFilter?) = Unit
    @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}

/** 勾、叉、横线；形状不同，不只靠颜色区分 */
private class MarkView(c: Context, private val mark: Mark, color: Int) : View(c) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val path = Path()
    override fun onDraw(c: Canvas) {
        val u = width / 24f
        paint.strokeWidth = 3 * u
        path.rewind()
        when (mark) {
            Mark.OK -> { path.moveTo(4 * u, 12 * u); path.lineTo(9 * u, 17 * u); path.lineTo(20 * u, 6 * u) }
            Mark.NO -> { path.moveTo(6 * u, 6 * u); path.lineTo(18 * u, 18 * u); path.moveTo(18 * u, 6 * u); path.lineTo(6 * u, 18 * u) }
            Mark.UNKNOWN -> { path.moveTo(5 * u, 12 * u); path.lineTo(19 * u, 12 * u) }
        }
        c.drawPath(path, paint)
    }
}

/** 二维码始终白底黑码，每格取整像素，不做缩放，保证拍照能认 */
private class CodeView(c: Context, private var m: BitMatrix, private val radius: Float, private val border: Int) : View(c) {
    private val paint = Paint()
    init { contentDescription = "检测报告二维码" }
    fun show(next: BitMatrix) { m = next; invalidate() }
    override fun onDraw(c: Canvas) {
        paint.isAntiAlias = true
        paint.style = Paint.Style.FILL
        paint.color = 0xFFFFFFFF.toInt()
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, paint)
        paint.style = Paint.Style.STROKE
        paint.color = border
        c.drawRoundRect(0.5f, 0.5f, width - 0.5f, height - 0.5f, radius, radius, paint)
        paint.style = Paint.Style.FILL
        paint.isAntiAlias = false
        paint.color = 0xFF000000.toInt()
        val cell = minOf(width, height) / (m.width + Report.QUIET * 2)
        val x0 = (width - cell * m.width) / 2
        val y0 = (height - cell * m.height) / 2
        for (y in 0 until m.height) {
            var x = 0
            while (x < m.width) {
                if (!m.get(x, y)) { x++; continue }
                val from = x
                while (x < m.width && m.get(x, y)) x++
                c.drawRect((x0 + from * cell).toFloat(), (y0 + y * cell).toFloat(), (x0 + x * cell).toFloat(), (y0 + (y + 1) * cell).toFloat(), paint)
            }
        }
    }
}

private class ProgressLine(c: Context, private val back: Int, private val front: Int) : View(c) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var shown = 0f
    private var anim: android.animation.ValueAnimator? = null
    fun to(p: Float) {
        if (!isAttachedToWindow) { shown = p; invalidate(); return }
        anim?.cancel()
        anim = android.animation.ValueAnimator.ofFloat(shown, p).apply {
            duration = 300
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            start()
        }
    }
    override fun onDraw(c: Canvas) {
        val r = height / 2f
        paint.color = back
        c.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r, r, paint)
        paint.color = front
        if (shown > 0) c.drawRoundRect(0f, 0f, maxOf(height.toFloat(), width * shown), height.toFloat(), r, r, paint)
    }
}

private class Pulse(c: Context, color: Int) : View(c) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
    private var anim: android.animation.ObjectAnimator? = null
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        anim = android.animation.ObjectAnimator.ofPropertyValuesHolder(
            this,
            android.animation.PropertyValuesHolder.ofFloat(SCALE_X, 1f, 0.55f),
            android.animation.PropertyValuesHolder.ofFloat(SCALE_Y, 1f, 0.55f),
            android.animation.PropertyValuesHolder.ofFloat(ALPHA, 1f, 0.5f),
        ).apply { duration = 700; repeatMode = android.animation.ValueAnimator.REVERSE; repeatCount = -1; start() }
    }
    override fun onDetachedFromWindow() {
        anim?.cancel()
        super.onDetachedFromWindow()
    }
    override fun onDraw(c: Canvas) = c.drawCircle(width / 2f, height / 2f, width / 2f, paint)
}
