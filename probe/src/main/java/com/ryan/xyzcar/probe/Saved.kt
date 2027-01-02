package com.ryan.xyzcar.probe

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.io.IOException

/**
 * 把测过的结果留在本机，下次打开或更新工具后只测剩下的。
 * 车机系统变了才全部作废；某一项的测法变了，只作废那一项（[HandsOn.rev]）。
 */
object Saved {
    /** 自动检查的内容变了就加一，只会重跑自动检查 */
    private const val CHECK_REV = 1

    data class State(
        val system: String,
        val brand: Brand = Brand.OTHER,
        val rows: List<Row> = emptyList(),
        val outcomes: Map<HandsOn, Outcome> = emptyMap(),
        val entries: List<Report.Saved> = emptyList(),
    )

    private fun file(ctx: Context) = File(ctx.filesDir, "results.txt")

    private fun version(ctx: Context, pkg: String) = try { ctx.packageManager.getPackageInfo(pkg, 0).versionName.orEmpty() } catch (_: PackageManager.NameNotFoundException) { "" }

    private fun system(ctx: Context) = listOf(Build.FINGERPRINT, version(ctx, Known.BYD_VOICE), version(ctx, MEDIA_CONTROLLER)).joinToString("|").replace(Regex("\\s"), "_")

    fun load(ctx: Context) {
        val sys = system(ctx)
        val text = try { file(ctx).readText() } catch (_: IOException) { null }
        val s = text?.let(::decode)?.takeIf { it.system == sys }
            ?: (if (Identity.self == null) known(Build.MODEL, version(ctx, Known.BYD_VOICE), version(ctx, MEDIA_CONTROLLER)) else null)
            ?: return
        Probe.brand = s.brand
        Probe.rows = s.rows
        Probe.outcomes.putAll(s.outcomes)
        Probe.report.restore(s.entries)
    }

    @Synchronized
    fun store(ctx: Context) {
        val text = encode(State(system(ctx), Probe.brand, Probe.rows, Probe.outcomes.toMap(), Probe.report.saved()))
        val tmp = File(ctx.filesDir, "results.tmp")
        try {
            tmp.writeText(text)
            tmp.renameTo(file(ctx))
        } catch (_: IOException) {
            // 存不下只是下次要重测，不影响这次
        }
    }

    internal fun encode(s: State): String = buildString {
        fun line(vararg parts: Any) = append(parts.joinToString("\t") { it.toString().replace(Regex("[\\t\\n\\r]"), " ") }).append('\n')
        line("sys", s.system)
        line("brand", s.brand.name)
        s.rows.forEach { line("row", CHECK_REV, it.mark.name, it.name, it.value) }
        s.outcomes.forEach { (t, o) -> line("test", t.key, t.rev, o.mark.name, o.text) }
        s.entries.forEach { line("put", it.priority, it.key, it.value) }
    }

    /** 认不出的行跳过，旧版本存的内容也能读 */
    internal fun decode(text: String): State? {
        var s: State? = null
        val rows = mutableListOf<Row>()
        val outcomes = linkedMapOf<HandsOn, Outcome>()
        val entries = mutableListOf<Report.Saved>()
        var brand = Brand.OTHER
        for (p in text.lineSequence().map { it.split('\t') }) {
            try {
                when (p[0]) {
                    "sys" -> s = State(p[1])
                    "brand" -> brand = Brand.valueOf(p[1])
                    "row" -> if (p[1].toInt() == CHECK_REV) rows += Row(Mark.valueOf(p[2]), p[3], p[4])
                    "test" -> HandsOn.entries.firstOrNull { it.key == p[1] && it.rev == p[2].toInt() }?.let { outcomes[it] = Outcome(Mark.valueOf(p[3]), p[4]) }
                    "put" -> entries += Report.Saved(p[2], p[3], p[1].toInt())
                }
            } catch (_: IllegalArgumentException) {
            } catch (_: IndexOutOfBoundsException) {
            }
        }
        return s?.copy(brand = brand, rows = rows, outcomes = outcomes, entries = entries)
    }

    private const val MEDIA_CONTROLLER = "com.byd.mediacontroller"

    /**
     * v0.1.3 及以前不保存结果。同款车、同版本系统上已经测清楚的（2026-12-30 至 2027-01-02 实车），
     * 不再请用户重测；想重测随时可以点那一项。
     */
    internal fun known(model: String, voice: String, controller: String): State? {
        if (model != "Di150VCP" || !voice.startsWith("15.3.208.13.") || !controller.startsWith("4.5.1.0.")) return null
        return State(
            "", Brand.BYD,
            outcomes = mapOf(
                HandsOn.VOICE to Outcome(Mark.OK, "收到 5/5 句"),
                HandsOn.WHEEL to Outcome(Mark.OK, "正常"),
                HandsOn.BAR to Outcome(Mark.NO, "不能用"),
                HandsOn.SPLIT to Outcome(Mark.OK, "正常"),
                HandsOn.RIVAL to Outcome(Mark.NO, "都不显示"),
                HandsOn.IDENTITY to Outcome(Mark.OK, "小宇宙包名能显示"),
            ),
            // 这几种说法小迪没有发来任何内容，剩下两句要看它实际发了什么
            entries = listOf("play", "of", "podcast", "app").map { Report.Saved("s1.$it.saw", "silent", 0) } + Report.Saved("known", "0.1.3", 0),
        )
    }
}
