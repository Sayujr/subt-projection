package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** Your next CP test or time trial: the power that would raise your Stryd CP, and by about how much; and whether
 * the day is a good one for it ([GoodDayCards], the only part that can write, on your tap and a yes). */
class TestActivity : Activity() {
    companion object {
        fun open(ctx: Context, p: TestData.Plan) = ctx.startActivity(Intent(ctx, TestActivity::class.java).putExtra("n", p.name).putExtra("d", p.date.toString()))
        private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
        private val LONG = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

        /** Your last effort over the test's distance: its time and watts. */
        fun last(ctx: Context, p: TestData.Plan): Pair<Int, Double>? {
            val m = p.metres ?: return null; val today = LocalDate.now()
            return Tests.results(RunStore.acts(ctx).values, RunStore.laps(ctx), today.minusDays(200).toString(), today.toString()).firstNotNullOfOrNull { r ->
                r.best?.takeIf { it.watts != null && abs(it.metres - m) / m < 0.03 }?.let { (it.sec * m / it.metres).roundToInt() to it.watts!! } }
                ?: PowerModel.now(ctx)?.let { n -> val re = n.re ?: return@let null; val kg = n.kg ?: return@let null; val w = n.cp * (if (m < 7000) 1.04 else 1.0); (m / (re * w / kg)).roundToInt() to w }
        }
        fun calc(ctx: Context, p: TestData.Plan): TestCalc? = TestData.cached(ctx, p)?.takeIf { it.model != null }?.let { TestCalc(it, last(ctx, p)) }

        /** The card at the top of Races. */
        fun card(ui: GymUi, col: LinearLayout, p: TestData.Plan, today: LocalDate, redraw: () -> Unit) {
            val a = ui.a; val c = ui.card(col)
            ui.text(c, p.title, 17f, bold = true)
            val n = ChronoUnit.DAYS.between(today, p.date)
            ui.text(c, "Test · ${p.date.format(DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH))} · " + away(n), 13.5f, GymColors.DIM, top = 2)
            val s = TestData.cached(a, p); val k = calc(a, p)
            if (s == null) { load(a, p) { ok -> if (ok) redraw() }; TestData.cpNow(RunStore.acts(a).values)?.let { ui.row(c, "Stryd CP now", "${it.roundToInt()} W") } }
            else {
                if (k != null) ui.row(c, "To raise your Stryd CP", k.aim?.let { "hold ${it.first()}–${it.last()} W" } ?: "see the lengths inside", if (k.aim != null) GymColors.GOOD else GymColors.TEXT)
                if (k != null) ui.row(c, "Best to beat", "${k.best(k.main)} W for ${k.main.sec / 60} min")
                ui.row(c, "Stryd CP now", "${s.cpNow.roundToInt()} W")
            }
            ui.smallButtons(c, listOf(Triple("Power, range, why ›", false) { open(a, p) }))
        }
        private fun away(n: Long) = when { n == 0L -> "today"; n == 1L -> "tomorrow"; n < 14 -> "in $n days"; else -> "${n / 7} weeks away" }
        private val busy = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        private val failed = java.util.concurrent.ConcurrentHashMap<String, Long>()
        /** Once at a time; a failed read waits ten minutes before the Races card tries again. */
        fun load(a: Activity, p: TestData.Plan, force: Boolean = false, done: (Boolean) -> Unit) {
            val k = "${p.date}${p.name}"; if (!force && System.currentTimeMillis() - (failed[k] ?: 0L) < 600_000L) return
            val cr = Prefs.credentials(a) ?: run { done(false); return }; if (!busy.add(k)) return
            val app = a.applicationContext
            Thread {
                val ok = runCatching { if (RunStore.acts(app).isEmpty()) RunStore.sync(app, cr, 45, 0); TestData.load(app, cr, p)?.also { s -> if (s.model != null) TestCalc(s, last(app, p)).let { it.aim; it.noTestLater } } != null }.onFailure { DebugLog.error("test page", it) }.getOrDefault(false)
                busy.remove(k); if (ok) failed.remove(k) else failed[k] = System.currentTimeMillis()
                a.runOnUiThread { if (!a.isFinishing) done(ok) }
            }.start()
        }
    }

    private lateinit var ui: GymUi; private lateinit var col: LinearLayout; private lateinit var p: TestData.Plan
    private val good by lazy { GoodDayCards(this, ui) { d -> if (d != null && d != p.date) { p = TestData.plan(p.name, d); intent.putExtra("d", d.toString()); k = null; get(true) } else render() } }
    private var k: TestCalc? = null; private var failedNow = false
    private var len = -1; private var pick = 5; private var goal = 1; private var pair = 1; private val open = HashSet<Int>()

    override fun onCreate(s: Bundle?) {
        super.onCreate(s); ui = GymUi(this)
        p = TestData.plan(intent.getStringExtra("n") ?: run { finish(); return }, runCatching { LocalDate.parse(intent.getStringExtra("d")) }.getOrNull() ?: run { finish(); return })
        s?.getIntArray("t")?.let { len = it[0]; pick = it[1]; goal = it[2]; pair = it[3]; it.drop(4).forEach { x -> open += x } }
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col); setContentView(sv)
        get(false); render()
    }
    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putIntArray("t", (listOf(len, pick, goal, pair) + open).toIntArray()) }
    private fun get(force: Boolean) { k = calc(this, p); if (TestData.cached(this, p) == null) load(this, p, force = true) { ok -> failedNow = !ok; k = calc(this, p); render() } else if (force) render() }

    private fun render() {
        col.removeAllViews(); val today = LocalDate.now(); val n = ChronoUnit.DAYS.between(today, p.date)
        val set = TestData.cached(this, p); val cp = set?.cpNow ?: TestData.cpNow(RunStore.acts(this).values)
        ui.header(col, p.title, listOfNotNull(p.date.format(LONG), away(n), cp?.let { "Stryd CP ${it.roundToInt()} W" }).joinToString(" · "))
        col.childCount.let { b -> runCatching { good.add(col, p) }.onFailure { while (col.childCount > b) col.removeViewAt(col.childCount - 1); DebugLog.error("test page card", it) } }
        val c = k
        if (c == null) {
            val x = ui.card(col); ui.label(x, "Power to hold")
            when {
                set == null && !failedNow -> ui.text(x, "Reading your power curves…", 14f, GymColors.DIM, top = 4)
                set == null -> { ui.text(x, if (cp == null) "No Stryd CP on your runs in intervals.icu yet. This page needs the \"StrydCP\" field on them." else "Couldn't read your power curves now.", 14f, GymColors.DIM, top = 4); ui.button(x, "Try again") { failedNow = false; render(); get(true) } }
                else -> { ui.text(x, "Too few Stryd CP readings in the last 5 months to work out what a test would add. Here is what to beat.", 14f, GymColors.DIM, top = 4)
                    for (m in listOf(3, 5, 8, 12, 20)) ui.row(x, "Best $m min, last 90 days", "${set.test.at(m * 60).roundToInt()} W") }
            }
            past(ui.card(col)); return
        }
        if (len !in c.lens.indices) len = c.lens.indexOf(c.main)
        for (f in listOf<() -> Unit>({ hold(c) }, { every(c) }, { lasts(c) }, { cheapest(c) }, { grid(c) }, { two(c) }, { more(c) })) { val b = col.childCount
            runCatching(f).onFailure { while (col.childCount > b) col.removeViewAt(col.childCount - 1); DebugLog.error("test page card", it) } }
    }

    private fun day(id: String?): LocalDate? = id?.let { RunStore.acts(this)[it]?.date }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    private fun hold(c: TestCalc) {
        val x = ui.card(col); val l = c.main
        ui.label(x, "Your ${if (c.raceSec != null) c.raceLabel else l.label} on ${p.date.format(DAY)}", "An estimate. Stryd doesn't publish how it works out CP. This is fitted to your own ${c.m.readings} Stryd CP readings and matches them within about ${Math.ceil(c.m.off).toInt()} W. Only your best power at each length in the last 90 days counts.")
        val a = c.aim
        if (a == null) ui.text(x, if (c.kind(l) == TestCalc.Kind.LOWERS) "A ${l.label} test on its own would lower your CP, however hard. Look at the longer ones below." else "A ${l.label} test hardly moves your CP. Look at the longer ones below.", 15f, top = 4)
        else {
            ui.text(x, android.text.SpannableStringBuilder("${a.first()}–${a.last()}").append("  W to raise your CP").apply { setSpan(android.text.style.RelativeSizeSpan(0.5f), length - 20, length, 0); setSpan(android.text.style.ForegroundColorSpan(GymColors.DIM), length - 20, length, 0) }, 30f, bold = true, top = 4)
            Rep.bigs(ui, x, a.map { w -> Rep.Big("$w W", "+${c.gain(l, w).roundToInt()}", c.time(w)?.let { SubtModel.time(it) }, GymColors.GOOD) })
        }
        val out = c.leaving(l.sec); val d = day(out)?.plusDays(90)
        val w = a?.get(1)
        val t = when {
            d != null && w != null && c.cpLater(l, w) >= c.cpAt(l, w) - 1 -> "This gain lasts. It replaces your ${day(out)!!.format(DAY)} best, which stops counting around ${d.format(DAY)}."
            w != null && c.cpLater(l, w) < c.cpAt(l, w) - 1 -> "Part of it fades: some of your older bests stop counting in the two weeks after."
            w != null -> "Your other bests still count two weeks later, so this gain lasts."
            else -> null }
        t?.let { Rep.note(ui, x, it, 10) }
    }

    private fun every(c: TestCalc) {
        val x = ui.card(col); ui.label(x, "Every watt"); val show = c.lens.filter { it.sec in listOf(180, 300, 480, 600, 720) || it == c.main || it == c.lens.last() }
        Rep.chips(ui, x, show.map { l -> Triple(l.label, c.lens[len] == l) { len = c.lens.indexOf(l); render() } }, 4)
        val l = c.lens[len]; val b = c.best(l); val g = (0..13).map { c.gain(l, b + it) }; pick = pick.coerceIn(0, 13)
        val heads = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }; x.addView(heads)
        fun head() { heads.removeAllViews(); val w = b + pick; val r = c.range(l, w)
            Rep.bigs(ui, heads, listOf(Rep.Big("You hold", "$w W", if (c.main == l) c.time(w)?.let { SubtModel.time(it) } else null), Rep.Big("Over best", "+$pick W"), Rep.Big("Stryd CP, about", "${(c.noTest + g[pick]).roundToInt()} W", "${CpModel.signed(g[pick])}, likely ${CpModel.signed(r.first)} to ${CpModel.signed(r.second)}", if (g[pick] >= 0.5) GymColors.GOOD else if (g[pick] <= -0.5) GymColors.WARN else GymColors.TEXT)))
        }
        head()
        ui.text(x, "CP gained at each watt, ${l.label}", 13f, GymColors.DIM, top = 8)
        fun bars() = ColsView(this, g, (0..13).map { "${b + it}" }, GymColors.GOOD, { if (abs(it) < 0.05) "" else String.format(Locale.US, "%.1f", abs(it)).let { t -> if (it < 0) "−$t" else t } }, pick, g.map { if (it < 0) 0xFFB07A3C.toInt() else GymColors.GOOD }, (0..13).map { if (it == 0) "best" else "" })
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }; x.addView(box)
        fun draw() { box.removeAllViews(); val v = bars(); ui.addView(box, v, ui.dp(170), 2)
            v.setOnTouchListener { _, e -> when (e.actionMasked) { android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_MOVE -> { v.parent.requestDisallowInterceptTouchEvent(true); val i = v.indexAt(e.x); if (i != pick) { pick = i; head(); v.pickNow(i) } }; }; true } }
        draw()
        ui.text(x, if (c.kind(l) == TestCalc.Kind.LOWERS) "Slide across the bars. A short hard effort makes the curve steeper, and that lowers CP." else "Slide across the bars. The gain grows with every extra watt.", 13f, GymColors.DIM, top = 4)
    }

    private fun lasts(c: TestCalc) {
        val x = ui.card(col); ui.label(x, "Does the gain last?", "Stryd counts your best power at each length over the last 90 days. When an old best passes 90 days it drops out, and CP can fall if nothing replaced it.")
        val w = listOf(1.6f, 1f, 1f); val now = c.set.cpNow.roundToInt()
        Rep.cols(ui, x, listOf("" to GymColors.DIM, p.date.format(DAY).uppercase() to GymColors.DIM, p.date.plusDays(TestData.LATER).format(DAY).uppercase() to GymColors.DIM), w, head = true)
        fun col(v: Double) = if (v.roundToInt() > now) GymColors.GOOD else if (v.roundToInt() < now) GymColors.WARN else GymColors.TEXT
        fun line(t: String, a: Double, b: Double) = Rep.cols(ui, x, listOf(t to GymColors.TEXT, "${a.roundToInt()}" to col(a), "${b.roundToInt()}" to col(b)), w)
        line("No test", c.noTest, c.noTestLater)
        val l = c.main
        for (v in listOf(c.best(l) - 2) + c.aim.orEmpty()) line("${l.label} at $v W", c.cpAt(l, v), c.cpLater(l, v))
        val o = if (l.sec == 720) c.lens.last() else c.lens.first { it.sec == 720 }
        c.need(o, 1.0)?.let { n -> for (v in listOf(n, n + 3, n + 7)) line("${o.label} at $v W", c.cpAt(o, v), c.cpLater(o, v)) }
        val drop = c.noTest - c.noTestLater; val d = day(c.leaving(1200) ?: c.leaving(720) ?: c.leaving(l.sec))
        Rep.note(ui, x, if (drop >= 1) "Without a test your CP may slip by about ${drop.roundToInt()} W" + (d?.let { ", as your ${it.format(DAY)} best stops counting around ${it.plusDays(90).format(DAY)}" } ?: "") + "." else "None of the bests that hold your CP up run out in those two weeks.")
    }

    private fun cheapest(c: TestCalc) {
        val x = ui.card(col); ui.label(x, "Cheapest way to gain", "\"Over your curve\" compares the watts with what the fitted curve says you can already hold for that long. The smaller it is, the easier the gain.")
        Rep.chips(ui, x, listOf(1, 2, 3, 5, 10).map { g -> Triple("+$g W", goal == g) { goal = g; render() } }, 5)
        val w = listOf(1.1f, 1.6f, 1.1f, 1.4f)
        Rep.cols(ui, x, listOf("TEST", "HOLD", "OVER BEST", "OVER CURVE").map { it to GymColors.DIM }, w, head = true)
        val r = c.lens.filter { it.sec !in listOf(240, 360) }.map { l -> val k = c.kind(l); val n = if (k == TestCalc.Kind.LOWERS) null else c.need(l, goal.toDouble()); Triple(l, k, n?.let { it to it - c.m.holds(c.set.test, l.sec) }) }
        val least = r.mapNotNull { it.third?.second }.minOrNull()
        for ((l, k, n) in r) {
            val easy = n != null && n.second <= least!! + 0.6
            Rep.cols(ui, x, if (n == null) listOf(l.label to GymColors.TEXT, (if (k == TestCalc.Kind.LOWERS) "lowers it" else "too little") to (if (k == TestCalc.Kind.LOWERS) GymColors.WARN else GymColors.DIM), "" to 0, "" to 0)
                else listOf(l.label to GymColors.TEXT, "${n.first} W" to (if (easy) GymColors.GOOD else GymColors.TEXT), "+${n.first - c.best(l)}" to GymColors.DIM, n.second.roundToInt().let { if (it > 0) "+$it" else if (it < 0) "−${-it}" else "0" } to (if (easy) GymColors.GOOD else GymColors.TEXT)), w, bold = 1)
        }
        val e = r.filter { it.third != null && it.third!!.second <= least!! + 0.6 }.map { it.first.label }
        if (e.isNotEmpty()) Rep.note(ui, x, "Easiest: ${e.joinToString(" or ")}, about ${least!!.roundToInt().let { if (it <= 0) "no more than" else "$it W more than" }} what your curve says you can already hold.")
    }

    private fun grid(c: TestCalc) {
        val x = ui.card(col); ui.label(x, "All tests, ${c.lens.first().label} to ${c.lens.last().label}"); ui.text(x, "CP change for each watt over your best", 13f, GymColors.DIM, top = 2)
        val o = listOf(1, 2, 3, 5, 8, 12, 16); val g = c.lens.map { l -> o.map { c.gain(l, c.best(l) + it) } }; val most = g.flatten().maxOrNull()?.coerceAtLeast(5.0) ?: 5.0
        ui.addView(x, CellsView(this, o.map { "+$it" }, c.lens.map { it.label to "best ${c.best(it)}" }, { r, k -> CpModel.signed(g[r][k]) to CellsView.gain(g[r][k], most) }), top = 8)
        fun names(k: TestCalc.Kind) = c.lens.filter { c.kind(it) == k }.let { l -> if (l.isEmpty()) null else if (l.size == 1) l[0].label else "${l.first().label} to ${l.last().label}" }
        Rep.note(ui, x, listOfNotNull(names(TestCalc.Kind.LOWERS)?.let { "$it: every watt over your best lowers CP." }, names(TestCalc.Kind.LITTLE)?.let { "$it: hardly moves it." }, names(TestCalc.Kind.GAINS)?.let { "$it: gains build up." }).joinToString("\n"))
    }

    private fun two(c: TestCalc) {
        val x = ui.card(col); ui.label(x, "Two efforts in one test"); val ls = listOf(540, 720); val long = c.lens.first { it.sec == ls[pair] }; val short = c.lens.first { it.sec == 180 }
        ui.chipRow(x, ls.mapIndexed { i, s -> ui.chip("3 + ${s / 60} min", pair == i) { pair = i; render() } })
        ui.text(x, "Across: ${long.label} power. Down: 3 min power.", 13f, GymColors.DIM, top = 8)
        val bs = c.best(short); val bl = c.best(long); val across = (0..5).map { bl + it * if (pair == 0) 5 else 3 }; val down = listOf(0, 4, 7, 12, 17).map { bs + it }
        fun g(a: Int, b: Int) = c.m.gain(c.set.test, c.set.test.with(long.sec, b.toDouble()).with(180, a.toDouble()))
        val v = down.map { a -> across.map { b -> g(a, b) } }; val most = v.flatten().maxOrNull()!!.coerceAtLeast(5.0)
        ui.addView(x, CellsView(this, across.map { "$it" }, down.mapIndexed { i, a -> (if (i == 0) "up to $a" else "$a") to null }, { r, k -> CpModel.signed(v[r][k]) to CellsView.gain(v[r][k], most) }, ring = 0 to 3), top = 4)
        Rep.note(ui, x, if (v.last()[3] < v[0][3] - 0.5) "Keep the 3 min at $bs W or less and save it for the long one. With ${long.label} at ${across[3]} W you gain ${CpModel.signed(v[0][3]).removePrefix("+")}. Push the 3 min to ${down.last()} W as well and it becomes ${CpModel.signed(v.last()[3])}." else "The 3 min makes little difference here.")
    }

    private fun more(c: TestCalc) {
        val x = ui.card(col)
        fun fold(i: Int, t: String, sub: String, f: (LinearLayout) -> Unit) { if (i > 0) Rep.rule(ui, x, 4)
            Rep.cols(ui, x, listOf(t to GymColors.TEXT, (if (i in open) "close" else "open ›") to GymColors.LINK), listOf(3f, 1f), sub, rule = false) { if (!open.remove(i)) open += i; render() }
            if (i in open) { val b = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, ui.dp(8)) }; x.addView(b); f(b) } }
        fold(0, "What a higher CP gives you", "W/kg, SubT watts, race times") { higher(it, c) }
        fold(1, "What your last tests did", "How your Stryd CP moved") { tests(it) }
        fold(2, "How sure is this", "Matches your ${c.m.readings} readings within ${Math.ceil(c.m.off).toInt()} W") { b ->
            ui.text(b, "Stryd doesn't publish its formula. The app tries many ways of drawing a power curve through your best efforts, keeps those that match the Stryd CP you had on ${c.m.readings} dates, and shows their middle. The real change can differ by several watts, most of all for a big jump or a length you rarely run hard. Treat it as a guide to which effort helps, not a promise.", 13.5f, GymColors.DIM) }
    }

    private fun higher(b: LinearLayout, c: TestCalc) {
        val a = c.set.cpNow; val n = a + (c.aim?.let { c.gain(c.main, it[1]) }?.coerceAtLeast(1.0) ?: 5.0); val w = listOf(1.5f, 1.2f, 1.2f); val m = PowerModel.now(this)
        Rep.cols(ui, b, listOf("" to GymColors.DIM, "CP ${a.roundToInt()}" to GymColors.DIM, "CP ${n.roundToInt()}" to GymColors.DIM), w, head = true)
        fun line(t: String, x: String, y: String) = Rep.cols(ui, b, listOf(t to GymColors.TEXT, x to GymColors.DIM, y to GymColors.TEXT), w, bold = 2)
        m?.kg?.let { kg -> line("Watts per kg", String.format(Locale.US, "%.2f", a / kg), String.format(Locale.US, "%.2f", n / kg)) }
        val s = Prefs.snapshot(this); val seen = HashSet<Int>()
        for (x in s?.let { it.week + it.ahead }.orEmpty().filter { SubtTarget.isSubt(null, it.name) && it.stepTargets != null }) ExpDist.decode(x.stepTargets).filter { it.wLo != null && it.wHi != null && it.sec >= 110 }.maxByOrNull { it.wHi!! }?.let { t ->
            if (seen.add(t.sec)) line("SubT ${t.sec / 60} min", "${t.wLo!!.roundToInt()}–${t.wHi!!.roundToInt()} W", "${(t.wLo!! * n / a).roundToInt()}–${(t.wHi!! * n / a).roundToInt()} W") }
        val re = m?.re; val kg = m?.kg
        if (re != null && kg != null) for ((t, d, sh) in listOf(Triple("10K", 10000.0, 1.0), Triple("Half", 21097.5, 0.94), Triple("Marathon", 42195.0, PowerModel.fmShare(this))))
            line(t, "–", SubtModel.time(PowerModel.time(d, a, sh, re, kg) - PowerModel.time(d, n, sh, re, kg)) + " faster")
        Rep.note(ui, b, "Race gains are estimates and need the long-run training too. SubT watts only move if you change your CP in intervals.icu. The app won't change it.")
    }

    private fun tests(b: LinearLayout) {
        val today = LocalDate.now(); val acts = RunStore.acts(this).values
        val cps = acts.filter { it.isRun && it.strydCp != null }.sortedBy { it.start.ifEmpty { it.date } }
        val r = Tests.results(acts, RunStore.laps(this), today.minusDays(120).toString(), today.toString())
        if (r.isEmpty()) ui.text(b, "No tests with a Stryd CP in the last 4 months.", 13.5f, GymColors.DIM)
        for (x in r) { val was = x.act.strydCp ?: cps.lastOrNull { it.start <= x.act.start }?.strydCp; val to = cps.firstOrNull { it.date > x.act.date }?.strydCp; val d = if (was != null && to != null) (to - was).roundToInt() else null
            Rep.cols(ui, b, listOf(x.title to GymColors.TEXT, (was?.let { "${it.roundToInt()} → " } ?: "") + (to?.let { "${it.roundToInt()}" } ?: "after your next run") + (d?.let { if (it > 0) "  up $it" else if (it < 0) "  down ${-it}" else "  no change" } ?: "") to (if (d == null || d == 0) GymColors.DIM else if (d > 0) GymColors.GOOD else GymColors.WARN)), listOf(1f, 1f),
                LocalDate.parse(x.date).format(DAY) + (if (x.text.isEmpty()) "" else " · ${x.text}")) { WorkoutActivity.open(this, x.act.id) } }
    }
    private fun past(x: LinearLayout) { ui.label(x, "What your last tests did"); tests(x) }
}
