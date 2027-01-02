package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.subt.trainingwidget.Report.Kind
import dev.subt.trainingwidget.Report.M
import dev.subt.trainingwidget.Report.Span
import java.io.File
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToInt

/** Your month, quarter, half or year in pictures, and a page for each area. Reads only. */
class ReportActivity : Activity() {
    enum class Area(val label: String, val sub: String) {
        RUNNING("Running", "runs, pace, heart rate"), SUBT("SubT against target", "each session by its own target"), GYM("Gym", "sessions, lifts, muscles"), BODY("Body", "sleep, steps, resting HR, Fitness"),
        FOOD("Food and weight", "from Cadence"), GOALS("Goals and streaks", "how often each was reached"), TRIPS("Hikes and travel", "what you did away from home")
    }
    companion object {
        private const val KIND = "kind"; private const val FROM = "from"; private const val AREA = "area"
        fun intent(ctx: Context, s: Span? = null, area: Area? = null): Intent = Intent(ctx, ReportActivity::class.java).apply {
            if (s != null) putExtra(KIND, s.kind.name).putExtra(FROM, s.from.toString()); if (area != null) putExtra(AREA, area.name); if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        fun open(ctx: Context, s: Span? = null, area: Area? = null) = ctx.startActivity(intent(ctx, s, area))
    }

    internal lateinit var ui: GymUi; private lateinit var col: LinearLayout; private lateinit var scroll: ScrollView
    internal lateinit var span: Span; private var area: Area? = null
    internal lateinit var b: Report.Book; internal val today: LocalDate = LocalDate.now()
    /** The choices inside cards: which comparison, which number the bars show. */
    internal val pick = HashMap<String, Int>()
    private var failed = false

    override fun onCreate(s: Bundle?) {
        super.onCreate(s); ui = GymUi(this)
        span = runCatching { Span(Kind.valueOf((s?.getString(KIND) ?: intent.getStringExtra(KIND))!!), LocalDate.parse(s?.getString(FROM) ?: intent.getStringExtra(FROM))) }.getOrDefault(Report.opensOn(today))
        area = intent.getStringExtra(AREA)?.let { a -> Area.entries.firstOrNull { it.name == a } }
        s?.getBundle("pick")?.let { p -> p.keySet().forEach { pick[it] = p.getInt(it) } }
        scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        scroll.addView(col); setContentView(scroll); show()
    }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); runCatching { span = Span(Kind.valueOf(i.getStringExtra(KIND)!!), LocalDate.parse(i.getStringExtra(FROM))) }.onFailure { span = Report.opensOn(today) }; area = i.getStringExtra(AREA)?.let { a -> Area.entries.firstOrNull { it.name == a } }; scroll.scrollTo(0, 0); show() }
    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putString(KIND, span.kind.name); o.putString(FROM, span.from.toString()); o.putBundle("pick", Bundle().apply { pick.forEach { (k, v) -> putInt(k, v) } }) }

    private fun show() { ReportData.markOpened(this, span); draw(); get(false) }
    private fun get(force: Boolean) {
        val s = span; val far = area == Area.SUBT; if (!force && !ReportData.missing(this, s, far) || ReportData.isBusy(s)) return
        val app = applicationContext; failed = false
        Thread { val ok = ReportData.load(app, s, force, far) { runOnUiThread { if (!isFinishing && !isDestroyed && span == s) draw() } }; runOnUiThread { if (!isFinishing && !isDestroyed && span == s) { failed = !ok; draw() } } }.start()
    }
    internal fun redraw() = draw()
    private fun go(s: Span) { span = s; scroll.scrollTo(0, 0); show() }

    private fun draw() {
        Scrubber.clearSticky(); val y = scroll.scrollY; col.removeAllViews()
        b = ReportData.book(this, today)
        val a = area; head(a)
        if (b.days.isEmpty()) { val c = ui.card(col); ui.text(c, if (failed) "Couldn't read your numbers from intervals.icu. Check your connection and try again." else "Reading your runs and days from intervals.icu…", 14f, GymColors.DIM); if (failed) ui.button(c, "Try again") { get(true) }; return }
        if (ReportData.isBusy(span)) ui.text(col, "Still reading older days; numbers fill in as they come.", 12.5f, GymColors.DIM).setPadding(ui.dp(4), 0, 0, ui.dp(8))
        else if (failed) { val t = ui.text(col, "Some numbers couldn't be read. Tap to try again.", 13f, GymColors.WARN); t.setPadding(ui.dp(4), ui.dp(4), 0, ui.dp(10)); t.setOnClickListener { get(true) } }
        // a card that fails is left out and logged; the rest of the report stays
        for ((n, f) in if (a == null) ReportPages.of(this, col) else ReportAreas.of(this, col, a)) { val at = col.childCount; runCatching(f).onFailure { while (col.childCount > at) col.removeViewAt(at); DebugLog.error("report: $n left out", it) } }
        scroll.post { scroll.scrollTo(0, y) }
    }

    private fun head(a: Area?) {
        val open = b.open(span); val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val h = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ui.header(h, a?.label ?: "Report", when { a != null -> span.title + (if (a == Area.FOOD) " · from Cadence" else ""); span.from > today -> "Hasn't started yet"; open -> "So far · ${Report.dm(span.from)} to today"; else -> "Final · all days are in" })
        r.addView(h, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.addView(TextView(this).apply { text = "Share"; textSize = 14f; setTextColor(GymColors.LINK); setPadding(ui.dp(12), ui.dp(12), ui.dp(8), ui.dp(12)); setOnClickListener { share() } }); col.addView(r)
        if (a == null) { val k = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (x in Kind.entries) k.addView(ui.chip(x.label, x == span.kind) { if (x != span.kind) go(Report.span(x, if (b.open(span)) today else span.to)) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = if (x == Kind.YEAR) 0 else ui.dp(6) }); col.addView(k) }
        val m = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(6), 0, ui.dp(8)) }
        fun arrow(t: String, s: Span, on: Boolean) = TextView(this).apply { text = t; textSize = 24f; gravity = Gravity.CENTER; setTextColor(if (on) GymColors.TEXT else Rep.LINE); contentDescription = s.title; if (on) setOnClickListener { go(s) } }
        m.addView(arrow("‹", span.move(-1), span.move(-1).to >= b.first || b.days.isEmpty()), LinearLayout.LayoutParams(ui.dp(48), ui.dp(44)))
        m.addView(TextView(this).apply { text = span.title; textSize = 16f; gravity = Gravity.CENTER; setTextColor(GymColors.TEXT); typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        m.addView(arrow("›", span.move(1), span.move(1).from <= today), LinearLayout.LayoutParams(ui.dp(48), ui.dp(44))); col.addView(m)
    }

    /** The whole page as one picture, to the share sheet. */
    private fun share() {
        Scrubber.clearSticky()
        runCatching {
            val k = minOf(1f, 1080f / col.width, 14000f / col.height); val bmp = Bitmap.createBitmap((col.width * k).roundToInt(), (col.height * k).roundToInt(), Bitmap.Config.ARGB_8888)
            Canvas(bmp).apply { drawColor(0xFF0F1219.toInt()); scale(k, k); col.draw(this) }
            val dir = File(cacheDir, "shared").apply { mkdirs() }; val name = "report-${span.from.toString().take(7)}-${(area?.name ?: span.kind.name).lowercase()}.png"
            File(dir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }; bmp.recycle(); val uri = LogFileProvider.uriFor(this, name)
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri).apply { clipData = android.content.ClipData.newRawUri(name, uri) }.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share report"))
        }.onFailure { DebugLog.error("report: couldn't share", it); ui.toast("Couldn't make the picture.") }
    }

    // ---------------------------------------------------------------- pieces both kinds of page use
    internal fun card(title: String, note: String? = null): LinearLayout = ui.card(col).also { ui.label(it, title, note ?: ""); if (note == null) info(it).visibility = View.GONE }
    private fun info(c: LinearLayout) = (c.getChildAt(0) as LinearLayout).let { it.getChildAt(it.childCount - 1) }
    /** An explanation under the card's ⓘ, so the card itself keeps only the chart and its colours. */
    internal fun tip(c: LinearLayout, t: String) { if (t.isBlank()) return; val b = c.getChildAt(1) as TextView; b.text = listOf(b.text.toString(), t.trim()).filter { it.isNotBlank() }.joinToString("\n\n"); info(c).visibility = View.VISIBLE }
    internal fun legend(c: LinearLayout, l: List<Pair<String, Int>>, top: Int = 8) { val s = SpannableStringBuilder(); l.forEachIndexed { i, (t, col) -> if (i > 0) s.append("    "); val a = s.length; s.append("● "); s.setSpan(ForegroundColorSpan(col), a, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); s.append(t.replace(' ', '\u00A0')) }; ui.text(c, s, 12.5f, GymColors.DIM, top = top) }
    internal fun quiet(c: LinearLayout, t: String, top: Int = 8) = ui.text(c, t, 12.5f, GymColors.DIM, top = top)
    internal fun scrub(v: View, f: (Float) -> Scrubber.Info?) = Scrubber.attach(v) { x, _ -> f(x) }
    internal fun colored(color: Int, word: String, rest: String): CharSequence = SpannableStringBuilder(word + rest).apply { setSpan(ForegroundColorSpan(color), 0, word.length, 0); setSpan(StyleSpan(Typeface.BOLD), 0, word.length, 0) }
    /** "In short": a bar in the colour of what it is about, and that colour's wash over the card. */
    internal fun short(l: List<Triple<String, Int, CharSequence>>) {
        if (l.isEmpty()) return; val c = card("In short")
        c.background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Rep.mix(0xFF232836.toInt(), l[0].second, 0.24f), 0xFF232836.toInt(), 0xFF232836.toInt())).apply { cornerRadius = ui.dp(16).toFloat() }
        for ((h, color, t) in l) { val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(12), 0, 0) }
            r.addView(View(this).apply { background = GradientDrawable().apply { setColor(color); cornerRadius = ui.dp(2).toFloat() } }, LinearLayout.LayoutParams(ui.dp(4), ViewGroup.LayoutParams.MATCH_PARENT).apply { marginEnd = ui.dp(11) })
            val x = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }; ui.text(x, h.uppercase(), 11f, GymColors.DIM).letterSpacing = 0.05f; ui.text(x, t, 15f, top = 1); r.addView(x, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)); c.addView(r) }
    }
    internal fun link(c: LinearLayout, title: String, sub: CharSequence?, rule: Boolean = true, tap: () -> Unit) {
        if (rule) Rep.rule(ui, c, 0); val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = ui.dp(52); setPadding(0, ui.dp(8), 0, ui.dp(8)); setOnClickListener { tap() } }
        val x = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }; ui.text(x, title, 15f); sub?.let { ui.text(x, it, 12.5f, GymColors.DIM) }
        r.addView(x, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)); r.addView(TextView(this).apply { text = "›"; textSize = 20f; setTextColor(GymColors.DIM); setPadding(ui.dp(10), 0, ui.dp(2), 0) }); c.addView(r)
    }
    /** Bars you slide over: the label keeps the value and stays; a tap on it opens [open]. */
    internal fun bars(c: LinearLayout, labels: List<String>, names: List<String>, v: List<Double?>, color: Int, text: (Double) -> String, full: (Double) -> String = text, h: Int = 150, on: Int = -1, colors: List<Int>? = null, open: ((Int) -> Unit)? = null) {
        val x = ColsView(this, v, labels, color, text, on, colors); ui.addView(c, x, ui.dp(h), 8)
        scrub(x) { px -> val i = x.indexAt(px); Scrubber.Info(x.xAt(i), if (v[i] != null) listOf(Scrubber.Dot(x.yAt(i), colors?.get(i) ?: color)) else emptyList(), listOf(Scrubber.Line(names[i]), Scrubber.Line(v[i]?.let(full) ?: "nothing recorded", colors?.get(i) ?: color)), open?.let { o -> { o(i) } }) }
    }
    internal fun openSpan(s: Span) = open(this, s)
    internal fun openArea(a: Area) = open(this, span, a)

    /** One day in words, with what can be opened. */
    internal fun openDay(d: LocalDate) {
        val x = b.days[d] ?: Report.Day(d); val l = RunStore.acts(this).values.filter { it.date == d.toString() }; val row = ArrayList<Pair<String, (() -> Unit)?>>()
        for (a in l) row += (a.name.ifBlank { a.type } + "\n" + listOfNotNull(if (a.metres > 0) Fmt.dist(a.metres) else null, Fmt.durSec(a.sec), if (a.load > 0) "load ${a.load}" else null).joinToString(" · ") + "  ›") to { WorkoutActivity.open(this, a.id) }
        if (x.gym > 0) row += "Gym sets and weights  ›" to { GymDetailActivity.open(this, d) }
        if (FoodStore.figures(this, d) != null) row += "Food that day  ›" to { FoodActivity.openDay(this, d) }
        listOfNotNull(x.steps?.let { "${Report.n(it.toDouble())} steps" }, x.sleep?.let { "slept ${Fmt.dur(it)}" }, x.rhr?.let { "resting HR $it" }, x.ctl?.let { "Fitness ${Report.n(it)}" }).takeIf { it.isNotEmpty() }?.let { row += it.joinToString(" · ") to null }
        if (row.isEmpty()) row += "Nothing recorded." to null
        AlertDialog.Builder(this).setTitle(d.format(java.time.format.DateTimeFormatter.ofPattern("EEEE d MMMM", java.util.Locale.ENGLISH))).setItems(row.map { it.first }.toTypedArray()) { _, i -> row[i].second?.invoke() }.setNegativeButton("Close", null).show()
    }
}

/** The cards of a month, quarter, half or year, in order. */
internal object ReportPages {
    fun of(a: ReportActivity, col: LinearLayout): List<Pair<String, () -> Unit>> = P(a, col).list()

    private class P(val a: ReportActivity, val col: LinearLayout) {
        val ui = a.ui; val s = a.span; val b = a.b; val month = s.kind == Kind.MONTH; val prev = Report.against(b, s)
        /** What the switch at the top says; every card that compares follows it. */
        val cmp by lazy { val laps = RunStore.laps(a); val acts = RunStore.acts(a); ReportCompare(b, s, ReportData.plan(a, s)) { x, y -> laps.filterKeys { id -> acts[id]?.let { it.date >= x.toString() && it.date <= y.toString() } == true }.values.flatMap { l -> l.laps.map { ExpDist.Lap(it.sec, it.speed, it.watts, it.hr) } } } }
        val older get() = b.value(M.DIST, prev.from, prev.to) != null
        val mode: ReportCompare.Mode get() = ReportCompare.Mode.entries.getOrNull(a.pick["cmp"] ?: 0)?.takeIf { it != ReportCompare.Mode.BEFORE || older } ?: ReportCompare.Mode.PLAN
        val beforeName = s.move(-1).name.removePrefix("the ").replaceFirstChar { it.uppercase() }
        val per = s.kind.label.lowercase().let { if (it == "half") "half-year" else it }
        /** A number of the plan or goal: "~212 mi (341 km)" when the distance is estimated, "10k". */
        fun mark(m: M, v: Double, x: ReportCompare.Mode) = (if (x == ReportCompare.Mode.PLAN && (m == M.DIST || m == M.CTL)) "~" else "") + Report.text(m, v).replace(".0k", "k")
        fun against(m: M): String? = cmp.value(m, mode)?.let { v -> when (mode) { ReportCompare.Mode.PLAN -> (if (m == M.STEPS || m == M.SLEEP) "goal " else "of ") + mark(m, v, mode) + (if (m == M.STEPS || m == M.SLEEP) "" else " planned"); ReportCompare.Mode.BEST -> "best ${mark(m, v, mode)}"; else -> "was ${mark(m, v, mode)}" } }

        fun switch() {
            val t = ui.text(col, "COMPARE EVERYTHING WITH", 11f, GymColors.DIM); t.letterSpacing = 0.08f; t.setPadding(ui.dp(4), ui.dp(4), 0, 0)
            val r = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(2), 0, 0, ui.dp(12)) }; col.addView(r)
            ui.chipRow(r, listOfNotNull("Plan or goal", "Best", if (older) beforeName else null).mapIndexed { i, x -> ui.chip(x, i == mode.ordinal) { a.pick["cmp"] = i; a.redraw() } })
        }

        fun list(): List<Pair<String, () -> Unit>> = if (s.from > a.today) listOf("ahead" to ::ahead) else when (s.kind) {
            Kind.MONTH -> listOf("short" to ::short, "compare" to ::switch, "wheel" to ::wheel, "totals" to ::tiles, "balance" to ::balance, "strips" to ::strips, "side" to ::side, "plan" to ::plan, "next" to ::next, "calendar" to ::calendar, "bests" to ::bests, "areas" to ::areas)
            Kind.YEAR -> listOf("short" to ::short, "compare" to ::switch, "months" to ::monthBars, "totals" to ::tiles, "balance" to ::balance, "side" to ::side, "slope" to ::slope, "grid" to ::yearGrid, "tests" to ::tests, "best months" to ::bestMonths, "bests" to ::bests, "open" to ::inside, "areas" to ::areas)
            else -> listOf("short" to ::short, "compare" to ::switch, "balance" to ::balance, "totals" to ::tiles, "mix" to ::mix, "weeks" to ::weekGrid, "months" to ::monthBars, "side" to ::side, "slope" to ::slope, "grid" to ::yearGrid, "fitness" to ::fitness, "plan" to ::plan, "tests" to ::tests, "four" to ::four, "bests" to ::bests, "open" to ::inside, "areas" to ::areas)
        }
        fun ahead() { val c = a.card("Nothing yet"); ui.text(c, "${s.title} hasn't started.", 14f, GymColors.DIM, top = 4) }

        fun short() = a.short(Report.short(b, s).map { Triple(it.head, it.m.color, a.colored(it.m.color, it.bold, it.text)) })

        fun wheel() {
            val l = b.list(s.from, s.to); val w = cmp.wheel(mode); val P = ReportCompare.Mode.PLAN
            val c = a.card("The whole month in one picture", "One slice a day, clockwise from the top. Outside = run load in intervals.icu, then steps, then sleep.\n\n" + when (mode) { P -> "Full and bright = plan or goal reached; a run counts from 90% of its planned load. Duller = under it. Dashed = a planned run that wasn't done."
                ReportCompare.Mode.BEST -> "Full and bright = your best day this month; a run counts from 90% of its load."; else -> "Full and bright = your average day in ${prev.name}; a run counts from 90% of its load." } + "\n\nTap a slice to open that day.")
            val v = WheelView(a, l, s.days, Report.text(M.DIST, l.sumOf { it.metres } / Fmt.M_PER_MI).substringBefore(" ("), "(${Report.n(l.sumOf { it.metres } / 1000)} km) · ${l.sumOf { it.runs }} runs", w); ui.addView(c, v, top = 10)
            v.onTap = { x, y -> v.at(x, y)?.let { a.openDay(l[it].date) } }
            a.legend(c, listOf("easy run" to Report.RUN, "SubT or test" to Report.SUBT, "gym" to Report.GYM))
            val full = w.count(ReportCompare.Cell.FULL); val cut = w.count(ReportCompare.Cell.SHORT); val name = if (l.any { it.runs > 1 }) "Run days" else "Runs"; val n = l.size
            val known = mode != P || ReportData.plan(a, s) != null
            swatchRow(ui, c, SwatchView(a, Report.RUN, CompareInk.dull(Report.SUBT), false, mode == P), name + (w.run?.let { ", load ${Report.n(it)}" } ?: ""), if (!known) "plan not read yet" else if (mode == P) "$full full · $cut short · ${w.count(ReportCompare.Cell.MISSED)} missed" else "$full of ${full + cut}" + if (name == "Runs") " runs" else " days")
            swatchRow(ui, c, SwatchView(a, Report.STEPS, CompareInk.dull(Report.STEPS), true, false), "Steps, ${mark(M.STEPS, w.steps, mode)}", "${w.stepDays} of $n days")
            swatchRow(ui, c, SwatchView(a, Report.SLEEP, CompareInk.dull(Report.SLEEP), true, false), "Sleep, ${Report.text(M.SLEEP, w.sleep).removeSuffix("00")}", "${w.sleepDays} of $n nights")
        }

        fun tiles() {
            val c = a.card(if (month) "Totals, with your year behind them" else "Totals, with the months behind them", "The line under each number is your last 12 months, this period's last one at the end.")
            val y = b.year(s)
            for (r in Report.AXES.filter { b.value(it, s) != null }.chunked(2)) { val w = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
                for (m in r) {
                    val v = TileView(a, m.label, Report.text(m, b.value(m, s)!!), against(m), m.color, y.map { b.value(m, it) })
                    v.contentDescription = "${m.label} ${Report.text(m, b.value(m, s)!!)}"; v.onTap = { _, _ -> a.openArea(areaOf(m)) }
                    w.addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = if (m == r[0]) ui.dp(8) else 0 }) }
                if (r.size == 1) w.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f)); ui.addView(c, w, top = 8) }
            a.tip(c, when (mode) { ReportCompare.Mode.PLAN -> "Under each number: your plan, or the goal for steps and sleep. ~ = estimated."; ReportCompare.Mode.BEST -> "\"Best\" = your best $per${if (month) " of the last 12" else ""}."; else -> "\"Was\" = ${prev.name}." } + " Tap a number for its page.")
        }
        private fun areaOf(m: M) = when (m) { M.SUBT -> ReportActivity.Area.SUBT; M.GYM -> ReportActivity.Area.GYM; M.STEPS, M.SLEEP, M.CTL, M.RHR -> ReportActivity.Area.BODY; else -> ReportActivity.Area.RUNNING }

        fun balance() {
            val B = ReportCompare.Mode.BEST; val P = ReportCompare.Mode.PLAN; val O = ReportCompare.Mode.BEFORE
            val ax = Report.AXES; val now = ax.map { b.value(it, s) }; val best = ax.map { cmp.value(it, B) }; if (now.count { it != null } < 4) return
            val plan = ax.map { cmp.value(it, P) }; val was = if (mode == O) ax.map { cmp.value(it, O) } else null; fun say(m: M, v: Double) = Report.text(m, v) + if (m == M.GYM) " days" else ""
            val c = a.card("Your balance", "Colour = ${s.name}. The white edge is your best $per${if (month) " of the last 12" else " on this phone"}, each number on its own. Yellow is your plan, or the goal for steps (10k) and sleep (7h); it can reach past the edge.\n\nPlanned distance (~) is estimated from each planned run's own steps. Planned Fitness (~) is where the planned loads would have taken you.")
            ui.addView(c, BalanceView(a, ax.map { it.short }, ax.map { it.color }, ax.mapIndexed { i, m -> now[i]?.let { say(m, it) } ?: "no data" }, now, plan, was, best), top = 6)
            ui.addView(c, LineKeyView(a, listOfNotNull(Triple("plan or goal", CompareInk.PLAN, LineKeyView.DASH), Triple("best $per", CompareInk.BEST, LineKeyView.SOLID), if (was != null) Triple(beforeName, CompareInk.BEST, LineKeyView.DOT) else null)), top = 4)
            val open = a.pick["nums"] == 1
            val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(ui.dp(12), ui.dp(11), ui.dp(12), ui.dp(11)); background = GradientDrawable().apply { setColor(0xFF1B2536.toInt()); cornerRadius = ui.dp(10).toFloat() }; setOnClickListener { a.pick["nums"] = if (open) 0 else 1; a.redraw() } }
            r.addView(TextView(a).apply { text = if (open) "Hide the numbers" else "All 8 numbers"; textSize = 14f; setTextColor(GymColors.TEXT) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)); r.addView(TextView(a).apply { text = if (open) "⌃" else "⌄"; textSize = 16f; setTextColor(Report.CTL) }); ui.addView(c, r, top = 12)
            if (!open) return
            for (q in ax.indices.chunked(2)) { val w = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
                for (i in q) { val m = ax[i]; val v = now[i]; val ref = cmp.value(m, mode); w.addView(compareTile(ui, if (m == M.GYM) "Gym days" else m.short, v?.let { Report.text(m, it) } ?: "–", ref?.let { "of ${mark(m, it, mode)}" } ?: if (mode == P) "no plan read" else "–", m.color, if (v == null || ref == null) null else if (ref <= 0) 1.0 else v / ref) { a.pick["tile"] = if (a.pick["tile"] == i + 1) 0 else i + 1; a.redraw() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = if (i == q[0]) ui.dp(8) else 0 }) }
                ui.addView(c, w, top = 8)
                val i = (a.pick["tile"] ?: 0) - 1; if (i !in q) continue; val m = ax[i]
                val x = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(9), ui.dp(12), ui.dp(9)); background = GradientDrawable().apply { setColor(CompareInk.dull(m.color, 0.22f)); setStroke(ui.dp(1), m.color); cornerRadius = ui.dp(10).toFloat() }; setOnClickListener { a.pick["tile"] = 0; a.redraw() } }
                ui.text(x, if (m == M.GYM) "Gym days" else m.short, 13.5f, bold = true)
                ui.addView(x, FourBarsView(a, listOfNotNull(now[i]?.let { Triple(s.name.removePrefix("the ").replaceFirstChar { z -> z.uppercase() }, it, m.color) }, plan[i]?.let { Triple(if (m == M.STEPS || m == M.SLEEP) "Goal" else "Plan", it, CompareInk.PLAN) }, best[i]?.let { Triple("Best $per", it, CompareInk.BEST) }, cmp.value(m, O)?.let { Triple(beforeName, it, CompareInk.BEFORE) })) { Report.text(m, it).replace(".0k", "k") }, top = 4); ui.addView(c, x, top = 8) }
        }

        fun strips() {
            val l = b.list(s.from, s.to); if (l.size < 3) return
            val c = a.card("Why it moved, day by day", "Each row has its own scale, tallest = your highest day this month. Runs are run load.")
            val top = l.withIndex().filter { it.value.ctl != null }.maxByOrNull { it.value.ctl!! }; val end = l.lastOrNull { it.ctl != null }?.ctl
            val mark = if (top != null && end != null && top.value.ctl!! - end >= 1.5 && top.index < l.size - 3) { val r = l.drop(top.index + 1).sumOf { it.runs }; val n = l.size - 1 - top.index; Triple(top.index + 1, l.size - 1, "$r run${if (r == 1) "" else "s"} in $n days") } else null
            val v = StripsView(a, l, mark); ui.addView(c, v, top = 8)
            a.scrub(v) { x -> val i = v.indexAt(x); val d = l[i]; Scrubber.Info(v.xAt(i), emptyList(), listOfNotNull(Scrubber.Line(Report.dm(d.date)), Scrubber.Line(if (d.runs == 0) "no run" else "${Report.text(M.DIST, d.metres / Fmt.M_PER_MI)}, load ${d.runLoad}", if (d.hard) Report.SUBT else Report.RUN),
                d.sleep?.let { Scrubber.Line("sleep ${Fmt.dur(it)}", Report.SLEEP) }, d.steps?.let { Scrubber.Line("${Report.n(it.toDouble())} steps", Report.STEPS) }, if (d.gym > 0) Scrubber.Line("gym", Report.GYM) else null, d.ctl?.let { Scrubber.Line("Fitness ${Report.n(it)}", Report.CTL) })) { a.openDay(d.date) } }
            a.legend(c, listOf("easy run" to Report.RUN, "SubT or test" to Report.SUBT, "gym day" to Report.GYM)); a.tip(c, "Slide across to read one day in every row.")
        }

        /** What the chips of "Side by side" stand for. */
        private class Other(val chip: String, val say: String, val v: (M) -> Double?)
        fun side() {
            fun of(o: Span, chip: String) = Report.against(b, s, o).let { x -> Other(chip, x.name + (if (b.open(s) || s.kind == Kind.YEAR || x.name.any { it.isDigit() } && !x.name.startsWith("Q")) "" else " ${o.from.year}"), { m -> b.value(m, x.from, x.to) }) }
            // the plan and the best come from the switch; with the period before, the other earlier periods can be picked here
            val one = when (mode) { ReportCompare.Mode.PLAN -> Other("", "your plan, or your goal for steps and sleep") { m -> cmp.value(m, mode) }; ReportCompare.Mode.BEST -> Other("", "your best $per, each number on its own") { m -> cmp.value(m, mode) }; else -> null }
            val l = if (one != null) listOf(one) else listOfNotNull(of(s.move(-1), "Last ${s.kind.label.lowercase()}"), if (s.kind == Kind.YEAR) null else of(s.yearAgo(), if (month) "Last ${s.name}" else "A year ago"),
                if (month && !b.open(s)) Other("Your usual", "the 3 months before, averaged") { m -> (1..3).mapNotNull { b.value(m, s.move(-it)) }.takeIf { it.size == 3 }?.average() } else null).filter { o -> o.v(M.DIST) != null }
            if (l.isEmpty()) return; val k = (a.pick["side"] ?: 0).coerceIn(0, l.size - 1); val o = l[k]; val c = a.card("Side by side", if (one == null) null else "Choose ${beforeName} at the top to see this next to earlier periods, like the same $per last year.")
            if (l.size > 1) Rep.chips(ui, c, l.mapIndexed { i, x -> Triple(x.chip, i == k) { a.pick["side"] = i; a.redraw() } }, 3)
            val rows = listOf(M.DIST, M.SUBT, M.LOAD, M.RUNS, M.CTL, M.GYM, M.SLEEP, M.STEPS, M.RHR).mapNotNull { m -> val v = b.value(m, s) ?: return@mapNotNull null; val w = o.v(m) ?: return@mapNotNull null; DivergeView.Row(m.label, m.color, Report.text(m, v), Report.text(m, w), if (w <= 0) (if (v > 0) Double.POSITIVE_INFINITY else 0.0) else (v - w) / w) }
            a.quiet(c, "Middle line = ${o.say}."); a.tip(c, "Left of the line is less, right is more."); ui.addView(c, DivergeView(a, rows), top = 10)
        }

        fun plan() {
            val p = ReportData.plan(a, s) ?: return; val acts = RunStore.acts(a); val d = Report.done(p, acts.values, s, a.today); if (d.of == 0) return
            val c = a.card("Planned and done", "A planned run counts as done when a run is paired with it in intervals.icu. Run load is every run you did against the load planned.")
            val v = HBarsView(a, listOf(HBarsView.Row("Planned runs done", null, "${d.runs} of ${d.of}", null, d.runs / d.of.toDouble(), null, Report.RUN), HBarsView.Row("Run load", null, Report.n(d.load.toDouble()), "of ${Report.n(d.ofLoad.toDouble())}", if (d.ofLoad > 0) d.load / d.ofLoad.toDouble() else 0.0, null, Report.LOAD)), 1.0); ui.addView(c, v, top = 10)
            if (d.missed.isNotEmpty()) { val on = a.pick["missed"] == 1; ui.text(c, if (on) "Hide the list" else "See the ${d.missed.size} not done ›", 14f, GymColors.LINK, top = 8).setOnClickListener { a.pick["missed"] = if (on) 0 else 1; a.redraw() }
                if (on) for (x in d.missed) ui.row(c, x.name.ifBlank { "Run" }, Report.dm(x.date), GymColors.DIM) }
        }

        fun next() {
            val n = Report.span(Kind.MONTH, a.today).let { now -> if (s.from == now.from) now.move(1) else if (s.from == now.move(-1).from) now else return }
            val p = ReportData.month(a, n.from)?.plan ?: return; val runs = p.filter { it.isRun }; if (runs.isEmpty()) return; val load = p.sumOf { it.load }.toDouble(); val was = b.value(M.LOAD, s) ?: return; val wr = b.value(M.RUNS, s) ?: 0.0
            val c = a.card("${n.name} so far in your plan", "What is on your intervals.icu calendar for ${n.name}, next to what you did in ${s.name}.")
            ui.addView(c, HBarsView(a, listOf(HBarsView.Row("Load", "planned", Report.n(load), "${s.mon} ${Report.n(was)}", load, was, Report.LOAD), HBarsView.Row("Runs", "planned", "${runs.size}", "${s.mon} ${Report.n(wr)}", runs.size * maxOf(load, was) / maxOf(runs.size.toDouble(), wr, 1.0), wr * maxOf(load, was) / maxOf(runs.size.toDouble(), wr, 1.0), Report.RUN))), top = 10)
            val pct = if (was > 0) ((load - was) / was * 100).roundToInt() else 0; val t = runs.filter { Tests.isTest(it.name) && it.date >= a.today }.minByOrNull { it.date }
            a.quiet(c, "White line = ${s.name}, done. " + (if (b.open(s)) "" else "The plan holds ${abs(pct)}% ${if (pct >= 0) "more" else "less"} load. ") + (t?.let { "Next test: ${Tests.title(it.name)}, ${Report.dm(it.date)}." } ?: ""))
        }

        fun calendar() {
            val c = a.card("Every day"); val l = b.list(s.from, s.to); val v = DayRingsView(a, s.from, s.days, { i -> val d = l.getOrNull(i); listOf(d?.takeIf { it.runs > 0 }?.let { if (it.hard) Report.SUBT else if (it.long > 0) Report.LONG else Report.RUN }, if ((d?.gym ?: 0) > 0) Report.GYM else null) }, solid = true)
            ui.addView(c, v, top = 10); v.onTap = { x, y -> v.at(x, y)?.let { i -> l.getOrNull(i)?.let { a.openDay(it.date) } } }
            a.legend(c, listOf("SubT or test" to Report.SUBT, "long run" to Report.LONG, "other run" to Report.RUN, "gym" to Report.GYM)); a.tip(c, "Tap a day to open it.")
        }

        fun bests() {
            val acts = RunStore.acts(a); val f = s.from.toString(); val t = s.to.toString(); val out = ArrayList<Triple<String, String, () -> Unit>>()
            val long = acts.values.filter { it.isRun && it.date in f..t }
            long.maxByOrNull { it.metres }?.takeIf { it.metres > 0 }?.let { x -> out += Triple("Longest run · ${Fmt.dist(x.metres)}", "${Report.dm(LocalDate.parse(x.date))} · ${Fmt.durSec(x.sec)}") { WorkoutActivity.open(a, x.id) } }
            if (month) for (r in Tests.results(acts.values, RunStore.laps(a), f, t).take(3)) out += Triple("${r.title} · ${r.text}", Report.dm(LocalDate.parse(r.date))) { WorkoutActivity.open(a, r.act.id) }
            for ((lift, x) in ReportAreas.tops(a, s.from, s.to)) { val before = ReportAreas.tops(a, s.to.minusYears(1), s.from.minusDays(1))[lift]?.first; if (before == null || x.first > before) out += Triple("Heaviest ${lift.label.lowercase()} of the last 12 months · ${Gym.n1(x.first)} lb", "${Report.dm(x.second)} · Hevy") { GymDetailActivity.open(a, x.second) } }
            if (out.isEmpty()) return; val c = a.card("Bests ${if (month) "this month" else "of ${s.name}"}"); out.forEachIndexed { i, x -> a.link(c, x.first, x.second, i > 0, x.third) }
        }

        fun areas() { val c = a.card("Open an area"); ReportActivity.Area.entries.forEachIndexed { i, x -> a.link(c, x.label, x.sub, i > 0) { a.openArea(x) } } }

        // ---- quarter, half, year
        fun mix() {
            val w = Report.mix(b, s); if (w.size < 2) return; val c = a.card("What the distance was made of", "A day counts once: as a long run when it was 1h30 or more, else as SubT when it was a SubT workout, test or race.")
            val v = StackView(a, w); ui.addView(c, v, top = 8)
            a.scrub(v) { x -> val i = v.indexAt(x); val k = w[i]; Scrubber.Info(v.xAt(i), emptyList(), listOf(Scrubber.Line("${Report.dm(k.from)} to ${Report.dm(k.from.plusDays(6))} · ${Report.text(M.DIST, k.all)}"), Scrubber.Line("long ${Report.text(M.DIST, k.long)}", Report.LONG), Scrubber.Line("SubT days ${Report.text(M.DIST, k.hard)}", Report.SUBT), Scrubber.Line("easy ${Report.text(M.DIST, k.easy)}", Report.RUN))) }
            a.legend(c, listOf("easy" to Report.RUN, "SubT and test days" to Report.SUBT, "long runs" to Report.LONG)); a.tip(c, "Miles a week. Long = 1h30 or more.")
        }
        private fun grid(c: LinearLayout, cols: List<String>, rows: List<Triple<String, Int, List<Pair<String, Double?>>>>, left: Int, tap: (Int) -> Unit) {
            val v = CellsView(a, cols, rows.map { it.first to null }, { r, k -> val l = rows[r].third; val x = l[k]; val y = l.mapNotNull { it.second }; val lo = y.minOrNull() ?: 0.0; val hi = y.maxOrNull() ?: 1.0
                if (x.second == null) "–" to 0xFF1C2130.toInt() else x.first to Rep.mix(0xFF232A3C.toInt(), rows[r].second, if (hi > lo) (0.12 + 0.88 * (x.second!! - lo) / (hi - lo)).toFloat() else 0.6f) }, left, textSp = 11f)
            ui.addView(c, v, top = 8); v.isClickable = true; v.setOnTouchListener { q, e -> if (e.actionMasked == android.view.MotionEvent.ACTION_UP && e.eventTime - e.downTime < 400) { q.performClick(); v.at(e.x, e.y)?.let { tap(it.second) } }; false }
            a.tip(c, "Each row goes from dark (its lowest) to bright (its best) in its own colour.")
        }
        fun weekGrid() {
            val w = Report.weeks(b, s).takeIf { it.size in 3..14 } ?: return; val c = a.card("${w.size} weeks at a glance")
            fun r(n: String, m: M, t: (Double) -> String) = Triple(n, m.color, w.map { (x, y) -> b.value(m, x, y).let { v -> (v?.let(t) ?: "–") to v } })
            grid(c, w.map { "${it.first.dayOfMonth}" }, listOf(r("Miles", M.DIST) { Report.n(it) }, r("SubT m", M.SUBT) { Report.n(it) }, r("Load", M.LOAD) { Report.n(it) }, r("Gym", M.GYM) { Report.n(it) }, r("Sleep h", M.SLEEP) { Report.bare(M.SLEEP, it) }, r("Steps k", M.STEPS) { Report.n(it / 1000) }), 54) { i -> if (w[i].first <= a.today) a.openSpan(Report.span(Kind.MONTH, w[i].first)) }
            a.tip(c, "The number on top is the Monday each week starts. Tap a week for its month.")
        }
        fun yearGrid() {
            if (s.kind == Kind.QUARTER) return; val y = if (s.kind == Kind.YEAR) s.months() else b.year(s); val c = a.card("The year in one grid")
            fun r(n: String, m: M, t: (Double) -> String) = Triple(n, m.color, y.map { k -> b.value(m, k).let { v -> (v?.let(t) ?: "–") to v } })
            grid(c, y.map { it.letter }, listOf(r("Miles", M.DIST) { Report.n(it) }, r("SubT h", M.SUBT) { String.format(java.util.Locale.US, "%.1f", it / 60) }, r("Long", M.LONG) { Report.n(it) }, r("Load, 100s", M.LOAD) { Report.n(it / 100) }, r("Fitness", M.CTL) { Report.n(it) }, r("Gym", M.GYM) { Report.n(it) }, r("Steps k", M.STEPS) { Report.n(it / 1000) }, r("Sleep h", M.SLEEP) { Report.bare(M.SLEEP, it) }), 66) { i -> if (y[i].from <= a.today) a.openSpan(y[i]) }
            a.tip(c, "Tap a month to open it.")
        }
        fun monthBars() {
            val y = if (s.kind == Kind.QUARTER) b.year(s).takeLast(6) else if (s.kind == Kind.YEAR) s.months() else s.months(); val l = listOf(M.DIST, M.LOAD, M.TIME, M.CTL, M.SUBT, M.GYM, M.STEPS, M.SLEEP); val k = (a.pick["bars"] ?: 0).coerceIn(0, l.size - 1); val m = l[k]
            val c = a.card("Month by month"); Rep.chips(ui, c, l.mapIndexed { i, x -> Triple(x.short, i == k) { a.pick["bars"] = i; a.redraw() } }, 4)
            val v = y.map { b.value(m, it) }; val best = v.withIndex().filter { it.value != null }.maxByOrNull { it.value!! }?.index ?: -1
            a.bars(c, y.map { if (y.size > 6) it.letter else it.mon }, y.map { it.title }, v, m.color, { Report.bare(m, it) }, { Report.text(m, it) }, on = if (s.kind == Kind.QUARTER) -1 else best) { a.openSpan(y[it]) }
            if (best >= 0) a.quiet(c, "Best: ${y[best].name}, ${Report.text(m, v[best]!!)}."); a.tip(c, "Slide across, then tap the label to open that month.")
        }
        fun slope() {
            val p = if (s.kind == Kind.YEAR) s.yearAgo() else s.move(-1); if (b.open(s)) return
            val r = Report.AXES.mapNotNull { m -> val v = b.value(m, s) ?: return@mapNotNull null; val w = b.value(m, p) ?: return@mapNotNull null; if (w <= 0) null else Triple(m.short, m.color, (v - w) / w) }; if (r.size < 4) return
            val c = a.card("What went up, what went down"); ui.addView(c, SlopeView(a, r.sortedByDescending { it.third }, p.title, s.title), top = 10)
            r.filter { abs(it.third) > 0.8 }.takeIf { it.isNotEmpty() }?.let { o -> a.tip(c, o.joinToString(", ") { it.first } + " changed by more than 80%, so ${if (o.size == 1) "its line stops" else "their lines stop"} at the edge.") }
        }
        fun fitness() {
            if (s.kind != Kind.HALF) return; val y = s.months(); val c = a.card("Fitness at each month end"); a.bars(c, y.map { it.mon }, y.map { it.title }, y.map { b.value(M.CTL, it) }, Report.CTL, { Report.n(it) }) { a.openSpan(y[it]) }
        }
        fun tests() {
            val l = Tests.results(RunStore.acts(a).values, RunStore.laps(a), s.from.toString(), s.to.toString()); val c = a.card("Tests and races"); if (l.isEmpty()) { ui.text(c, "None in ${s.title}.", 14f, GymColors.DIM, top = 4); return }
            l.forEachIndexed { i, r -> a.link(c, r.title, listOfNotNull(Report.dm(LocalDate.parse(r.date)), r.text.ifBlank { null }, r.vdot?.let { String.format(java.util.Locale.US, "VDOT %.1f", it) }).joinToString(" · "), i > 0) { WorkoutActivity.open(a, r.act.id) } }
        }
        fun four() {
            val y = (3 downTo 0).map { s.move(-it) }.filter { b.value(M.DIST, it) != null }; if (y.size < 2) return; val l = listOf(M.DIST, M.SUBT, M.LOAD, M.CTL, M.GYM); val k = (a.pick["four"] ?: 0).coerceIn(0, l.size - 1); val m = l[k]
            val c = a.card(if (s.kind == Kind.QUARTER) "The last ${y.size} quarters" else "The last ${y.size} halves"); Rep.chips(ui, c, l.mapIndexed { i, x -> Triple(x.short, i == k) { a.pick["four"] = i; a.redraw() } }, 5)
            a.bars(c, y.map { if (s.kind == Kind.QUARTER) "${it.name} ${it.from.year % 100}" else "H${if (it.from.monthValue == 1) 1 else 2} ${it.from.year % 100}" }, y.map { it.title }, y.map { b.value(m, it) }, m.color, { Report.bare(m, it) }, { Report.text(m, it) }, h = 130, on = y.size - 1) { a.openSpan(y[it]) }
        }
        fun bestMonths() {
            val c = a.card("Best months"); var n = 0
            for (m in listOf(M.DIST, M.SUBT, M.LONG, M.LOAD, M.CTL, M.GYM, M.STEPS, M.SLEEP)) { val x = s.months().mapNotNull { k -> b.value(m, k)?.let { k to it } }.maxByOrNull { it.second }?.takeIf { it.second > 0 } ?: continue; a.link(c, "${m.label} · ${Report.text(m, x.second)}", x.first.title, n++ > 0) { a.openSpan(x.first) } }
        }
        fun inside() {
            val l = when (s.kind) { Kind.QUARTER -> s.months(); Kind.HALF -> listOf(0L, 3L).map { Span(Kind.QUARTER, s.from.plusMonths(it)) } + s.months(); else -> (0L..3L).map { Span(Kind.QUARTER, s.from.plusMonths(it * 3)) } }.filter { it.from <= a.today && it.to >= b.first }
            val c = a.card("Open a part"); Rep.chips(ui, c, l.map { Triple(if (it.kind == Kind.MONTH) it.mon else it.title, false) { a.openSpan(it) } }, 4)
        }
    }
}
