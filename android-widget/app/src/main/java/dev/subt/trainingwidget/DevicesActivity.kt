package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.ENGLISH)
private fun day(s: Long) = Instant.ofEpochSecond(s).atZone(ZoneId.systemDefault()).toLocalDate()
private fun stamp(s: Long) = Instant.ofEpochSecond(s).atZone(ZoneId.systemDefault()).format(STAMP)

/** Percent against days; the axis shared by the watch and strap charts. */
internal abstract class BatChart(ctx: Context, protected val from: Long, protected val to: Long, private val hDp: Int) : RepChart(ctx) {
    protected val left get() = 38 * d
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (hDp * d).roundToInt())
    protected fun x(t: Long) = left + 4 * d + (t - from).toFloat() / max(1L, to - from) * (width - left - 10 * d)
    protected fun y(p: Double) = (8 * d + (100 - p) / 100 * (height - 34 * d)).toFloat()
    protected fun axes(c: Canvas) {
        for (v in listOf(0, 25, 50, 75, 100)) { val q = y(v.toDouble()); c.drawLine(left, q, width.toFloat(), q, line(0xFF343A48.toInt(), 1f)); if (v % 50 == 0) c.drawText("$v%", 0f, q + 4 * d, txt()) }
        val n = 4; for (k in 0 until n) { val t = from + (to - from) * k / (n - 1); c.drawText(day(t).format(DAY), x(t), height - 4 * d, txt(a = if (k == 0) Paint.Align.LEFT else if (k == n - 1) Paint.Align.RIGHT else Paint.Align.CENTER)) }
    }
}

/** The watch: one line per charge, a dot after each run, amber under the floor, dashed to the end of the next run. */
internal class WatchChart(ctx: Context, private val l: List<Battery.Run>, private val ahead: List<Battery.At>, to: Long) : BatChart(ctx, l.first().start, to, 190) {
    init { contentDescription = "Watch battery: " + l.takeLast(5).joinToString { "${it.w1}% after ${day(it.end).format(DAY)}" }
        Scrubber.attach(this) { px, _ -> val r = l.minByOrNull { abs(x(it.end) - px) }!!
            Scrubber.Info(x(r.end), listOf(Scrubber.Dot(y(r.w1!!.toDouble()), if (Battery.FLOOR > r.w1) GymColors.WARN else GymColors.GOOD)), listOf(Scrubber.Line(stamp(r.start)), Scrubber.Line("${r.w0}% before, ${r.w1}% after", GymColors.GOOD), Scrubber.Line(Fmt.dur((r.hours * 60).roundToInt()) + " run", GymColors.DIM))) } }
    override fun onDraw(c: Canvas) {
        c.drawRect(left, y(Battery.FLOOR.toDouble()), width.toFloat(), y(0.0), fill(clear(GymColors.WARN, .13f))); axes(c)
        var path = Path(); var prev: Battery.Run? = null
        for (r in l) {
            if (prev == null || r.w0!! > prev.w1!!) { c.drawPath(path, line(GymColors.GOOD, 2f)); path = Path(); path.moveTo(x(r.start), y(r.w0!!.toDouble())) } else path.lineTo(x(r.start), y(r.w0.toDouble()))
            path.lineTo(x(r.end), y(r.w1!!.toDouble())); prev = r
        }
        c.drawPath(path, line(GymColors.GOOD, 2f))
        if (ahead.size > 1) c.drawPath(Path().apply { ahead.forEachIndexed { k, a -> if (k == 0) moveTo(x(a.at), y(a.pct)) else lineTo(x(a.at), y(a.pct)) } }, line(if (ahead.last().pct < Battery.FLOOR) GymColors.WARN else GymColors.GOOD, 2f, dash = true))
        for (r in l) { val low = !(r.w1!! >= Battery.FLOOR); c.drawCircle(x(r.end), y(r.w1.toDouble()), 4.5f * d, fill(0xFF232733.toInt())); c.drawCircle(x(r.end), y(r.w1.toDouble()), 3.2f * d, fill(if (low) GymColors.WARN else GymColors.GOOD)) }
    }
}

/** A strap: one bar a run, from the level at its start down to the lowest. */
internal class StrapChart(ctx: Context, private val l: List<Battery.Run>, private val col: Int, from: Long, to: Long) : BatChart(ctx, from, to, 140) {
    init { contentDescription = "Strap battery: " + l.takeLast(5).joinToString { "${it.s0}% to ${it.sLow}% on ${day(it.end).format(DAY)}" }
        if (l.isNotEmpty()) Scrubber.attach(this) { px, _ -> val r = l.minByOrNull { abs(x(it.start) - px) }!!
            Scrubber.Info(x(r.start), listOf(Scrubber.Dot(y(r.sLow!!.toDouble()), col)), listOf(Scrubber.Line(stamp(r.start)), Scrubber.Line("${r.s0}% at the start", col), Scrubber.Line("${r.sLow}% at the lowest", col))) } }
    override fun onDraw(c: Canvas) { axes(c); for (r in l) c.drawLine(x(r.start), y(r.s0!!.toDouble()), x(r.start), y(r.sLow!!.toDouble()) + .1f, line(col, 5f)) }
}

internal class BatSpark(ctx: Context, private val v: List<Int>, private val col: Int) : RepChart(ctx) {
    override fun onDraw(c: Canvas) { if (v.size < 2) return
        fun x(i: Int) = 3 * d + i * (width - 6 * d) / (v.size - 1)
        fun y(p: Int) = 3 * d + (100 - p) / 100f * (height - 6 * d)
        c.drawPath(Path().apply { v.forEachIndexed { i, p -> if (i == 0) moveTo(x(i), y(p)) else lineTo(x(i), y(p)) } }, line(col, 2f)) }
}

/** More › Devices: is everything charged for the next run, what is connected now, and each device's battery over time. */
class DevicesActivity : Activity() {
    companion object {
        private const val PAGE = "page"
        fun open(ctx: Context, page: String = "") = ctx.startActivity(Intent(ctx, DevicesActivity::class.java).putExtra(PAGE, page))
    }
    private lateinit var ui: GymUi
    private lateinit var col: LinearLayout
    private var stop: () -> Unit = {}
    private var busy = false
    private var audio: WattsonAudio? = null
    private val page get() = intent?.getStringExtra(PAGE).orEmpty()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col); setContentView(sv)
    }
    override fun onResume() { super.onResume(); draw(); if (page != "straps") stop = WatchLive.listen(this) { if (!isFinishing) draw() } }
    override fun onPause() { stop(); stop = {}; audio?.shutdown(); audio = null; super.onPause() }

    private fun draw() { col.removeAllViews(); val i = DeviceData.input(this); when (page) { "watch" -> watch(i); "straps" -> straps(i); else -> main(i) } }
    private fun dim(c: LinearLayout, t: String, top: Int = 4) = ui.text(c, t, 13f, GymColors.DIM, top = top)

    // ---------------------------------------------------------------- all devices

    private fun main(i: Battery.Input) {
        ui.header(col, "Devices", "Batteries for your next run")
        val low = Battery.low(i); val head = Headphones.now(this); val w = Battery.watch(i); val strap = i.runs.maxByOrNull { it.end }?.strap ?: Battery.straps(i.runs).firstOrNull()
        val c = ui.card(col)
        ui.label(c, "Ready for your next run?", "Watch and strap levels come from your runs' own files, read from intervals.icu after each run. Between runs the watch's level is worked out from how fast yours usually drains.")
        if (i.runs.isEmpty()) ui.text(c, "No levels yet", 20f, bold = true, top = 4).also { dim(c, "They come with your runs: the next refreshes read the last ${DeviceData.DAYS} days, a few runs at a time.") }
        else {
            val what = low.map { when (it.what) { "watch" -> "charge the watch"; "stryd" -> "charge the Stryd"; else -> "change the strap battery" } }
            ui.text(c, if (low.isEmpty()) "Yes" else "Not yet: " + what.joinToString(" and "), 21f, if (low.isEmpty()) GymColors.GOOD else GymColors.WARN, bold = true, top = 4)
            val n = i.next; dim(c, if (n == null) "No run planned in the next week." else "Next run: ${Instant.ofEpochSecond(n.start).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH))}, ${Fmt.dur(n.sec / 60)}")
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(12), 0, 0) }
            fun tick(name: String, ok: Boolean?) = r.addView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                addView(TextView(this@DevicesActivity).apply { text = when (ok) { true -> "✓"; false -> "!"; null -> "?" }; textSize = 18f; gravity = Gravity.CENTER; setTextColor(when (ok) { true -> GymColors.GOOD; false -> GymColors.WARN; null -> GymColors.DIM }) })
                addView(TextView(this@DevicesActivity).apply { text = name; textSize = 12f; gravity = Gravity.CENTER; setTextColor(GymColors.DIM) }) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            tick("Watch", if (w == null) null else low.none { it.what == "watch" })
            if (strap != null) tick("Strap …$strap", low.none { it.what == "strap" })
            tick("Stryd", if (i.stryd == null) null else low.none { it.what == "stryd" })
            if (head != null) tick("Headphones", head.pct?.let { it > 30 })
            c.addView(r)
        }

        val n = ui.card(col)
        ui.label(n, "Connected now")
        if (head == null) ui.text(n, "No Bluetooth headphones", 15f, GymColors.DIM, top = 4)
        else ui.row(n, head.name, head.pct?.let { "$it%" } ?: "connected", if ((head.pct ?: 100) <= 30) GymColors.WARN else GymColors.GOOD, sub = if (head.pct == null) "Your phone doesn't share their level" else null)
        dim(n, if (head == null) "Wattson's voice would come from the phone." else "Wattson's voice and your book play here.")
        ui.smallButtons(n, listOf(Triple("Play a test cue", false) { cue() }, Triple("Bluetooth settings ›", false) { runCatching { startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)) } }))

        val l = ui.card(col)
        ui.label(l, "Your devices")
        val ws = i.runs.filter { it.w1 != null }.takeLast(12).flatMap { listOf(it.w0!!, it.w1!!) }
        device(l, "Watch", low.firstOrNull { it.what == "watch" }?.text ?: w?.second?.let { "Next run would end near ${it.roundToInt()}%" } ?: "Level after your last run", w?.first?.roundToInt(), low.any { it.what == "watch" }, ws) { open(this, "watch") }
        for (s in Battery.straps(i.runs)) { val own = Battery.of(i.runs, s, i.changed(s)); val st = Battery.state(own)
            device(l, "HR strap …$s", (if (own.isEmpty()) "New battery" else st.text.replaceFirstChar { it.uppercase() }) + " · worn " + day(i.runs.last { it.strap == s }.end).format(DAY), own.lastOrNull()?.sLow, st.bad, own.takeLast(10).flatMap { listOf(it.s0!!, it.sLow!!) }) { open(this, "straps") } }
        val sl = DeviceData.stryd(this); val paired = CoachPrefs.stryd(this) != null; val hrs = DeviceData.strydHours(this)
        device(l, "Stryd pod", if (!paired) "Pick it in Settings › Wattson" else listOfNotNull(if (busy) "Reading…" else sl.lastOrNull()?.let { "Read ${day(it.at).format(DAY)}" } ?: "Not read yet", hrs?.let { "${Fmt.dur((it * 60).roundToInt())} of running since a charge" }).joinToString(" · "),
            sl.lastOrNull()?.pct?.roundToInt(), low.any { it.what == "stryd" }, sl.map { it.pct.roundToInt() }, arrow = false) { }
        if (paired) ui.smallButtons(l, listOf(Triple(if (busy) "Reading…" else "Read the pod now", false) { readStryd() }, charge("stryd", "I charged it")))
    }

    private fun device(c: LinearLayout, name: String, sub: String, pct: Int?, bad: Boolean, v: List<Int>, arrow: Boolean = true, tap: () -> Unit) {
        Rep.rule(ui, c, 6)
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(9), 0, ui.dp(9)); if (arrow) setOnClickListener { tap() } }
        val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ui.text(t, name, 15f); ui.text(t, sub, 12.5f, GymColors.DIM, top = 1)
        r.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val color = if (bad) GymColors.WARN else GymColors.GOOD
        r.addView(BatSpark(this, v, color), LinearLayout.LayoutParams(ui.dp(74), ui.dp(28)).apply { marginStart = ui.dp(8) })
        fun side(x: String, w: Int, col: Int) = r.addView(TextView(this).apply { text = x; setTextColor(col); setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f); gravity = Gravity.END }, LinearLayout.LayoutParams(ui.dp(w), ViewGroup.LayoutParams.WRAP_CONTENT))
        side(pct?.let { "$it%" } ?: "–", 52, if (pct == null) GymColors.DIM else color); side(if (arrow) "›" else "", 16, GymColors.DIM)
        c.addView(r)
    }

    /** "I charged it", or Undo while it is from today. */
    private fun charge(what: String, label: String): Triple<String, Boolean, () -> Unit> {
        val at = DeviceData.charged(this, what)?.takeIf { day(it) == LocalDate.now() }
        return Triple(if (at == null) label else "Undo: ${label.removePrefix("I ")}", false) { DeviceData.setCharged(this, what, if (at == null) System.currentTimeMillis() / 1000 else null); draw() }
    }

    private fun readStryd() {
        if (busy) return
        if (!CoachUi.hasBle(this)) { requestPermissions(CoachUi.blePerms(), 1); return }
        busy = true; draw()
        Thread { val r = StrydBattery.read(applicationContext); runOnUiThread { busy = false; if (!isFinishing) { ui.toast(r ?: "Stryd: ${DeviceData.stryd(this).last().pct.roundToInt()}%"); draw() } } }.start()
    }

    /** The same voice and the same rules as on a run: it asks the book to pause and stays silent when the book doesn't. */
    private fun cue() {
        audio?.shutdown()
        val w = WattsonAudio(this, "off", null); audio = w
        w.onReady = { ok -> if (!ok) ui.toast("The phone's speech engine didn't start") else w.say("This is Wattson. You can hear me.") { said -> if (!isFinishing && audio === w) ui.toast(if (said) "Played" else "Not played: something else is playing and didn't pause") } }
        w.start()
    }

    // ---------------------------------------------------------------- the watch

    private fun watch(i: Battery.Input) {
        ui.header(col, "Watch", "Devices › Watch")
        val l = i.runs.filter { it.w0 != null && it.w1 != null }; val c = ui.card(col)
        if (l.size < 2) { ui.text(c, "No levels yet", 20f, bold = true); dim(c, "They come with your runs' files."); return }
        val low = Battery.low(i).firstOrNull { it.what == "watch" }; val w = Battery.watch(i)!!; val a = Battery.last(i.runs, i.live, i.charged)!!; val r = Battery.rate(i.runs); val n = i.next
        val name = n?.let { day(it.start) }?.let { if (it == LocalDate.now()) "today's run" else it.format(DateTimeFormatter.ofPattern("EEEE", Locale.ENGLISH)) }
        ui.text(c, if (low != null) "Charge it" + (name?.let { " before $it" } ?: "") else "Enough charge", 21f, if (low != null) GymColors.WARN else GymColors.GOOD, bold = true)
        val src = if (a === i.live) "read from the watch" else if (a.at == i.charged) "when you charged it" else "after your ${day(a.at).format(DAY)} run"
        dim(c, "${a.pct.roundToInt()}% $src, about ${w.first.roundToInt()}% now." + (w.second?.let { " The next run would end near ${it.roundToInt()}%." } ?: ""))
        val ahead = if (r == null) emptyList() else if (n == null) listOf(a, Battery.At(i.now, w.first)) else listOf(a, Battery.At(n.start, Battery.level(a, r, n.start)), Battery.At(n.start + n.sec, w.second!!))
        ui.addView(c, WatchChart(this, l, ahead, max(i.now, ahead.lastOrNull()?.at ?: 0L)), top = 10)
        dim(c, "● after a run   ● amber: under ${Battery.FLOOR}%   gap: you charged it   dashed: to come", 6)
        ui.smallButtons(c, listOf(charge("watch", "I charged it")))
        val f = ui.card(col); ui.label(f, "What uses it", "From your own last ${DeviceData.DAYS} days, without the times you charged it.")
        if (r == null) dim(f, "Needs a few more runs.") else { ui.row(f, "A day without running", "about ${r.day.roundToInt()}%"); ui.row(f, "An hour of running", "about ${Fmt.mi(r.hour).removeSuffix(".0")}%"); ui.row(f, "A full charge, an hour a day", "about ${Battery.fullDays(r)} days to ${Battery.FLOOR}%") }
        val m = l.minOf { it.w1!! }; val k = l.count { it.w1 == m }
        ui.row(f, "Lowest", "$m%" + if (k == 1) ", on ${day(l.first { it.w1 == m }.end).format(DAY)}" else ", $k times", if (m < Battery.FLOOR) GymColors.WARN else GymColors.TEXT)
        dim(f, "Open Training Today on the watch while this page is open to see its level now.", 10)
    }

    // ---------------------------------------------------------------- straps

    private fun straps(i: Battery.Input) {
        ui.header(col, "HR straps", "Devices › HR straps")
        val l = Battery.straps(i.runs)
        if (l.isEmpty()) { ui.text(ui.card(col), "No strap with a battery level in your last ${DeviceData.DAYS} days of runs.", 14f, GymColors.DIM); return }
        for (s in l) {
            val own = Battery.of(i.runs, s, i.changed(s)); val st = Battery.state(own); val color = if (st.bad) GymColors.WARN else GymColors.GOOD; val c = ui.card(col)
            ui.row(c, "…$s", if (own.isEmpty()) "new battery" else st.text, color)
            dim(c, Battery.say(own))
            ui.addView(c, StrapChart(this, Battery.of(i.runs, s, null), color, i.runs.first().start, max(i.now, i.runs.last().end)), top = 8)
            ui.smallButtons(c, listOf(charge("strap_$s", "I changed its battery")))
        }
        dim(col, "One bar a run: the level at its start, down to the lowest. The name is the end of the strap's serial number.", 0)
        val no = i.runs.filter { it.noStrap }
        if (no.isNotEmpty()) { val c = ui.card(col); (c.layoutParams as LinearLayout.LayoutParams).topMargin = ui.dp(10); ui.text(c, if (no.size == 1) "1 run with no strap" else "${no.size} runs with no strap", 15f, bold = true); dim(c, no.takeLast(8).joinToString(", ") { day(it.start).format(DAY) }) }
    }
}
