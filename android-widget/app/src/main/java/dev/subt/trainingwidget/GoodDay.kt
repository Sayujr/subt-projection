package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.widget.LinearLayout
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Is the planned test day a good day for a personal best? Your Form on the mornings of past tests like it, next to the Form your plan
 * gives for that morning, and what a lighter week or another date would change. Form and Fitness are intervals.icu's, played forward with
 * its own formula ([PhaseProj]). A judgement in words: no chance in percent, no promised time. Pure.
 */
object GoodDay {
    /** One past test. [y]: its time in seconds, or its watts for a CP test. */
    class Past(val date: LocalDate, val form: Double, val y: Double, val id: String)

    /** Tests like [p], newest first: the same distance (races too), or CP tests, each with the Form at the end of the day before. */
    fun past(p: TestData.Plan, results: List<Tests.Result>, days: Map<String, RunStore.DayRow>): List<Past> = results.mapNotNull { r ->
        val d = runCatching { LocalDate.parse(r.date) }.getOrNull() ?: return@mapNotNull null
        val y = if (p.metres != null) r.best?.takeIf { abs(it.metres - p.metres) / p.metres < 0.03 }?.let { it.sec * p.metres / it.metres } else if (r.title == p.title) r.best?.watts ?: r.top?.watts else null
        val e = days[d.minusDays(1).toString()]; val c = e?.ctl; val a = e?.atl
        if (y == null || c == null || a == null) null else Past(d, FormCalc.shown(c, a, c - a), y, r.act.id)
    }.sortedByDescending { it.date }.take(12)

    fun best(l: List<Past>, lowIsBest: Boolean): List<Past> = (if (lowIsBest) l.sortedBy { it.y } else l.sortedByDescending { it.y }).take(3)

    /** The Form from which a morning counts as fresh: 0, or lower when one of your three best came from there (never under −5). */
    fun freshFrom(best: List<Past>): Double = if (best.size < 3) 0.0 else best.minOf { it.form }.coerceIn(-5.0, 0.0)

    enum class Say(val text: String, val good: Boolean) { YES("Yes, you'd be fresh", true), CLOSE("Nearly, a little tired", false), TIRED("Not yet, you'd be tired", false) }
    fun say(form: Double, from: Double): Say { val f = form.roundToInt(); return if (f >= from.roundToInt()) Say.YES else if (f >= from.roundToInt() - 5) Say.CLOSE else Say.TIRED }

    /** One session of a lighter week: a double the app added goes, or the last SubT before the test becomes easy. */
    class Cut(val item: BuildKit.Item, val drop: Boolean, val load: Double) { val text get() = BuildKit.dayLabel(item.date) + " · " + if (drop) "remove the ${item.minutes}m double" else "${item.name} → ${EASY}m easy" }
    const val EASY = 40
    /** What a lighter week before [test] would change. Only doubles the app added, and only a SubT one or two days before. */
    fun lighter(items: List<BuildKit.Item>, test: LocalDate, today: LocalDate, easyRate: Double): List<Cut> = items.filter { it.isRun && !it.race && it.date.isAfter(today) && it.date.isBefore(test) && !it.date.isBefore(test.minusDays(6)) }.mapNotNull { i ->
        if (i.isDouble && i.appAdded) Cut(i, true, -(i.load ?: BuildKit.easyLoad(i.minutes, easyRate)))
        else if (BuildKit.kind(i) == BuildKit.Kind.SUBT && !i.date.isBefore(test.minusDays(2)) && i.load != null) { val e = ceil(EASY * easyRate); if (e < i.load) Cut(i, false, e - i.load) else null } else null
    }.sortedBy { it.item.date }

    class Option(val date: LocalDate, val form: Double, val fitness: Double, val cuts: List<Cut>, val moved: Boolean) { var sub = ""; var best = false }

    /** The days worth looking at: the test as planned, with a lighter week, a week later, and the next test like it. */
    fun options(s: Snapshot, p: TestData.Plan, items: List<BuildKit.Item>, today: LocalDate, easyRate: Double, from: Double): List<Option> {
        val like = items.filter { it.isRun && Tests.isTest(it.name) && Tests.title(it.name) == p.title && it.date.isAfter(p.date) && !it.date.isAfter(p.date.plusDays(60)) }.minByOrNull { it.date }
        val own = items.firstOrNull { it.date == p.date && it.name == p.name }
        fun at(d: LocalDate, ch: List<LoadImpact.Change>, cuts: List<Cut>, moved: Boolean = false): Option? {
            val e = d.minusDays(1); if (e.isBefore(today)) return null; val r = PhaseProj.project(s, today, e, ch) ?: return null; return Option(d, r.alt.formShownOn(e) ?: return null, r.alt.ctlOn(e) ?: return null, cuts, moved) }
        fun light(d: LocalDate) = lighter(items, d, today, easyRate).takeIf { it.isNotEmpty() }?.let { c -> at(d, c.map { LoadImpact.Change(it.item.date, it.load, "Run") }, c) }
        val plan = at(p.date, emptyList(), emptyList()) ?: return emptyList(); val lite = light(p.date); val week = p.date.plusDays(7)
        val later = if (items.any { it.race && it.date == week }) null else own?.load?.let { l -> at(week, listOf(LoadImpact.Change(p.date, -l, "Run"), LoadImpact.Change(week, l, "Run")), emptyList(), true) }
        val next = like?.let { light(it.date) ?: at(it.date, emptyList(), emptyList()) }
        val all = listOfNotNull(next, lite, plan, later); val fresh = all.filter { say(it.form, from).good }
        val best = fresh.maxByOrNull { it.fitness } ?: all.maxByOrNull { it.form }!!; best.best = fresh.isNotEmpty()
        fun on(d: LocalDate) = if (d.month != p.date.month) "in " + d.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH) else "on ${d.dayOfMonth} " + d.month.getDisplayName(TextStyle.SHORT, Locale.ENGLISH)
        for (o in all) o.sub = when {
            o === best && fresh.isNotEmpty() -> if (all.any { it !== o && it.fitness < o.fitness - 1 }) "fresh and fitter" else "you'd be fresh"
            o === plan -> "Nothing changes"
            o.moved -> if (o.form - plan.form < 2) "Moving it a week does not help" else if (say(o.form, from).good) "Fresh a week later" else "A little fresher, still tired"
            say(o.form, from).good -> if (o.fitness < best.fitness - 1) "Fresh, but less fit than ${on(best.date)}" else "Fresh"
            o === best -> "Your freshest option"
            else -> "Fresher, still tired"
        }
        return (listOf(best) + listOfNotNull(next, lite, plan, later)).distinct()
    }

    /** "+2% to +9%", or one number. */
    fun span(l: List<Past>): String { val a = l.minOf { it.form }; val b = l.maxOf { it.form }; return if (a.roundToInt() == b.roundToInt()) FormCalc.fmt(a) else "${FormCalc.fmt(a)} to ${FormCalc.fmt(b)}" }
}

/** Past tests as dots: Form that morning to the right, the best result at the top, with the planned morning as a dashed line. */
internal class FormDotsView(ctx: Context, private val l: List<GoodDay.Past>, private val time: Boolean, private val plan: Double, private val from: Double, private val planText: String) : RepChart(ctx) {
    private val top = GoodDay.best(l, time).toSet(); private val step = if (time) { val r = l.maxOf { it.y } - l.minOf { it.y }; if (r > 360) 120.0 else if (r > 90) 60.0 else 30.0 } else if (l.maxOf { it.y } - l.minOf { it.y } > 50) 20.0 else 10.0
    private val x0 = floor(minOf(l.minOf { it.form }, plan, -10.0) / 10 - 0.05) * 10; private val x1 = maxOf(l.maxOf { it.form }, plan, 10.0) + 6
    private val lo = floor((l.minOf { it.y } - step * 0.15) / step) * step; private val hi = ceil((l.maxOf { it.y } + step * 0.15) / step) * step
    private val a0 get() = (if (time) 44 else 46) * d; private val t0 get() = 20 * d; private val b0 get() = height - 22 * d
    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize(0, w), (210 * d).roundToInt())
    private fun x(f: Double) = (a0 + (width - a0 - 6 * d) * ((f - x0) / (x1 - x0))).toFloat()
    private fun y(v: Double) = (if (time) t0 + (b0 - t0) * ((v - lo) / (hi - lo)) else b0 - (b0 - t0) * ((v - lo) / (hi - lo))).toFloat()
    fun near(px: Float, py: Float) = l.minByOrNull { val a = x(it.form) - px; val b = y(it.y) - py; a * a + b * b }!!
    fun at(p: GoodDay.Past) = x(p.form) to y(p.y)
    fun say(p: GoodDay.Past) = if (time) SubtModel.time(p.y) else "${p.y.roundToInt()} W"
    override fun onDraw(c: Canvas) {
        val g = GymColors.GOOD
        c.drawRect(x(from), t0, x(10.0), b0, fill(clear(g, 0.16f))); c.drawText("fresh", (x(from) + x(10.0)) / 2, t0 - 6 * d, txt(g, 12f, Paint.Align.CENTER))
        var v = lo; while (v <= hi + 0.1) { line(Rep.LINE, 1f); c.drawLine(a0, y(v), width.toFloat(), y(v), p); c.drawText(if (time) SubtModel.time(v) else "${v.roundToInt()} W", 0f, y(v) + 4 * d, txt(sp = 11f)); v += step }
        var f = ceil(x0 / 10) * 10; while (f <= x1) { c.drawText(FormCalc.fmt(f), x(f), height - 4 * d, txt(sp = 11f, a = Paint.Align.CENTER)); f += 10 }
        val px = x(plan); line(GymColors.WARN, 2f, true); c.drawLine(px, t0, px, b0, p)
        val t = txt(GymColors.WARN, 12f); val left = px - a0 > t.measureText(planText) + 8 * d; t.textAlign = if (left) Paint.Align.RIGHT else Paint.Align.LEFT; c.drawText(planText, if (left) px - 6 * d else px + 6 * d, b0 - 6 * d, t)
        for (q in l.sortedBy { it in top }) { c.drawCircle(x(q.form), y(q.y), 6.5f * d, fill(0xFF232733.toInt())); c.drawCircle(x(q.form), y(q.y), 5 * d, fill(if (q in top) g else Report.RUN)) }
        val s = if (time) l.sortedBy { it.y } else l.sortedByDescending { it.y }
        for ((i, q) in (s.take(2) + listOfNotNull(s.last().takeIf { l.size > 2 })).withIndex()) { val tx = txt(GymColors.TEXT, 12f); val w = tx.measureText(say(q)); val right = (i != 1 || x(q.form) > x(s[0].form)) && x(q.form) + 10 * d + w < width; tx.textAlign = if (right) Paint.Align.LEFT else Paint.Align.RIGHT; c.drawText(say(q), x(q.form) + (if (right) 10 else -10) * d, y(q.y) + 4 * d, tx) }
    }
}

/** The two cards at the top of a test's page, and the writes behind "Lighter week" (your tap and a yes; one set with Undo). */
internal class GoodDayCards(private val a: Activity, private val ui: GymUi, private val changed: (LocalDate?) -> Unit) {
    companion object {
        private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH); private val LONG = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
        /** For screen tests: the calendar as if it had been read. */
        internal var given: List<BuildKit.Item>? = null
    }
    private var items: List<BuildKit.Item>? = given; private var failed = false; private var kept = false; private var busy = false; private var asked = false

    private fun read(p: TestData.Plan) {
        if (items != null || asked) return; val cr = Prefs.credentials(a) ?: return; asked = true
        Thread { val r = runCatching { IcuApi(cr).fetchBuildEvents(LocalDate.now(), p.date.plusDays(60)).mapNotNull { BuildKit.Item.fromJson(it) } }.onFailure { DebugLog.error("good day for a test: calendar", it) }
            a.runOnUiThread { if (!a.isFinishing) { items = r.getOrNull(); failed = r.isFailure; changed(null) } } }.start()
    }
    private fun reread(to: LocalDate? = null) { items = given; asked = false; changed(to) }

    fun add(col: LinearLayout, p: TestData.Plan) {
        val today = LocalDate.now(); val s = Prefs.snapshot(a) ?: return; read(p); if (!p.date.isAfter(today)) return
        val eve = p.date.minusDays(1); val form = PhaseProj.project(s, today, eve, emptyList())?.base?.formShownOn(eve) ?: return
        val l = GoodDay.past(p, Tests.results(RunStore.acts(a).values, RunStore.laps(a), today.minusDays(RunStore.KEEP_DAYS).toString(), today.toString()), RunStore.days(a)); val time = p.metres != null; val top = GoodDay.best(l, time); val from = GoodDay.freshFrom(top); val say = GoodDay.say(form, from)
        val what = if (time) p.title.removeSuffix(" time trial") + "s" else "CP tests"
        val c = ui.card(col); ui.label(c, if (time) "Good day for a PB?" else "Good day to raise your CP?", "Compares your Form on the evening before past tests with the Form your plan gives for this one. Form and Fitness are intervals.icu's, played forward with the loads on your calendar. A few results can't give a real chance, so this is a judgement, not a promise. Sleep, weather and the course count too.")
        ui.text(c, say.text, 24f, if (say.good) GymColors.GOOD else GymColors.WARN, top = 4)
        ui.text(c, "Form that morning ${FormCalc.fmt(form)}." + if (l.isEmpty()) " No past test like this one to compare with yet." else if (l.size < 3) " Your past $what: ${GoodDay.span(l)}." else " Your 3 ${if (time) "fastest" else "strongest"} $what: ${GoodDay.span(top)}.", 13.5f, GymColors.DIM, top = 2)
        if (l.size >= 2) { val v = FormDotsView(a, l, time, form, from, "${p.date.format(DAY)} as planned"); ui.addView(c, v, top = 10)
            Scrubber.attach(v) { x, y -> val q = v.near(x, y); val (px, py) = v.at(q); Scrubber.Info(px, listOf(Scrubber.Dot(py, if (q in top) GymColors.GOOD else Report.RUN)), listOf(Scrubber.Line(q.date.format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH))), Scrubber.Line("${v.say(q)} · Form ${FormCalc.fmt(q.form)}"))) { WorkoutActivity.open(a, q.id) } }
            ui.text(c, "Your last ${l.size} hard $what: Form that morning and ${if (time) "time" else "watts"}", 12.5f, GymColors.DIM, top = 6) }
        can(col, p, s, today, from)
    }

    private fun can(col: LinearLayout, p: TestData.Plan, s: Snapshot, today: LocalDate, from: Double) {
        val done = IcuSets.groups(a, IcuSets.Owner.TEST).firstOrNull(); val its = items
        val c = ui.card(col); ui.label(c, "What you can do", "A lighter week removes the double the app added that week and makes a SubT one or two days before the test a 40m easy run. \"A week later\" moves only the test. Nothing is written until you say yes.")
        if (its == null) { ui.text(c, if (failed) "Couldn't read your calendar now." else if (Prefs.credentials(a) == null) "Connect intervals.icu first." else "Reading your calendar…", 14f, GymColors.DIM, top = 4); if (failed) ui.smallButtons(c, listOf(Triple("Try again", false) { failed = false; reread() })); return }
        val rate = FitnessPlan.weekEasyRate(s.week); val o = GoodDay.options(s, p, its, today, rate, from)
        if (kept) { ui.text(c, "Kept as planned. Nothing was changed.", 14f, top = 4); ui.smallButtons(c, listOf(Triple("Show the options", false) { kept = false; changed(null) })) }
        else if (o.isEmpty()) ui.text(c, "Your plan doesn't reach that day yet.", 14f, GymColors.DIM, top = 4)
        else { val w = listOf(2.6f, 0.9f, 0.8f); Rep.cols(ui, c, listOf("" to GymColors.DIM, "Form" to GymColors.DIM, "Fitness" to GymColors.DIM), w, head = true)
            for (x in o) { val good = GoodDay.say(x.form, from).good
                val sub: CharSequence = if (x.best) SpannableStringBuilder("Best chance · ${x.sub}").apply { setSpan(ForegroundColorSpan(GymColors.GOOD), 0, 11, 0) } else x.sub
                Rep.cols(ui, c, listOf(x.date.format(LONG) + (if (x.cuts.isNotEmpty()) ", lighter week" else if (x.date == p.date) ", as planned" else "") to GymColors.TEXT, FormCalc.fmt(x.form) to (if (good) GymColors.GOOD else GymColors.WARN), "${x.fitness.roundToInt()}" to GymColors.TEXT), w, sub, tap = if (x.cuts.isEmpty()) null else ({ ask(p, x, s, today) })) }
            val lite = o.firstOrNull { it.date == p.date && it.cuts.isNotEmpty() }
            ui.chipRow(c, listOfNotNull(lite?.let { ui.chip("Lighter week…", o.none { x -> x.best && x.date == p.date && x.cuts.isEmpty() }) { ask(p, it, s, today) } }, ui.chip("Move it…", false) { move(p) }, ui.chip("Keep", false) { kept = true; changed(null) })) }
        if (done != null) { ui.text(c, "Done: ${done.label}", 13f, GymColors.GOOD, top = 10); ui.smallButtons(c, listOf(Triple("Undo lighter week", false) { undo(done) })) }
    }

    private fun undo(g: IcuSets.Group) { if (busy) return; busy = true; val app = a.applicationContext
        Thread { val r = runCatching { IcuSets.undo(app, g).let { u -> if (u.failed > 0) "${u.failed} couldn't be put back yet: try again" else u.text() } }; busy = false; a.runOnUiThread { Refresh.now(app, replace = true); if (!a.isFinishing) { ui.toast(r.getOrElse { "Not undone: ${ErrText.shown("GoodDay", it)}" }); reread() } } }.start() }

    private fun ask(p: TestData.Plan, o: GoodDay.Option, s: Snapshot, today: LocalDate) {
        if (busy) return; val eve = o.date.minusDays(1); val now = PhaseProj.project(s, today, eve, emptyList())?.base
        AlertDialog.Builder(a).setTitle("Lighter week before ${o.date.format(LONG)}?")
            .setMessage(o.cuts.joinToString("\n") { "• " + it.text } + "\n\nForm that morning ${FormCalc.fmt(o.form)}" + (now?.formShownOn(eve)?.let { " instead of ${FormCalc.fmt(it)}" } ?: "") + ". Fitness ${o.fitness.roundToInt()}" + (now?.ctlOn(eve)?.let { " instead of ${it.roundToInt()}" } ?: "") + ".\n\nWrites to intervals.icu. You can undo it here for 7 days.")
            .setPositiveButton("Yes, change ${if (o.cuts.size == 1) "it" else "them"}") { _, _ -> busy = true; val app = a.applicationContext
                Thread { val r = runCatching { GoodDayWrite.lighter(app, o) }; busy = false
                    a.runOnUiThread { Refresh.now(app, replace = true); if (!a.isFinishing) { r.onFailure { ui.toast("Not changed: ${ErrText.shown("GoodDay", it)}") }.onSuccess { ui.toast("Done. Undo is on this card.") }; reread() } } }.start() }
            .setNegativeButton("Cancel", null).show()
    }

    /** The app's own move sheet; the page then follows the test to its new day. */
    private fun move(p: TestData.Plan) {
        val cr = Prefs.credentials(a) ?: run { ui.toast("Connect intervals.icu first"); return }
        Thread { val r = runCatching { IcuApi(cr).fetchRange(p.date, p.date).firstOrNull { it.name == p.name && it.eventId != null && it.status != WorkoutStatus.DONE } }
            a.runOnUiThread { if (a.isFinishing) return@runOnUiThread; val w = r.getOrNull(); if (w == null) { ui.toast(if (r.isFailure) "Couldn't read your calendar now" else "It's no longer on that day in intervals.icu"); return@runOnUiThread }
                MoveDay.open(a, w) { Thread { val d = runCatching { IcuSets.event(cr, w.eventId!!)?.optString("start_date_local")?.take(10)?.let { LocalDate.parse(it) } }.getOrNull(); a.runOnUiThread { if (!a.isFinishing) reread(d) } }.start() } } }.start()
    }
}

object GoodDayWrite {
    /** Writes one lighter week. Every event is read again first; if one can't be changed, what was written goes back. */
    fun lighter(ctx: Context, o: GoodDay.Option) = IcuWriteLock.hold {
        PreviewAsk.check(ctx); val c = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first"); val api = IcuApi(c); val pct = SwapFlow.weekEasyPct(ctx, api); val set = IcuSets.newId(IcuSets.Owner.TEST)
        val label = "lighter week before ${BuildKit.dayLabel(o.date)}"
        val now = o.cuts.map { x -> val e = IcuSets.event(c, x.item.id) ?: throw IllegalStateException("${x.item.name} is gone from intervals.icu"); val i = BuildKit.Item.fromJson(e)
            if (i == null || i.date != x.item.date || i.name != x.item.name || i.desc != x.item.desc || !e.isNull("paired_activity_id")) throw IllegalStateException("${x.item.name} changed in intervals.icu; open this page again"); x to e }
        try {
            for ((x, e) in now) if (x.drop) {
                if (!x.item.appAdded || !x.item.isDouble) throw IllegalStateException("You planned this double, so it stays")
                FixWrite.recorded(ctx, FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), x.item.date.toString(), FixLog.Why.PLAN_CHANGE, FixLog.Kind.EVENT_DELETED, x.item.id.toString(), x.item.name, e, null, batch = set, note = label)) { api.deleteEvent(x.item.id) }
            } else IcuSets.change(ctx, c, set, label, e, JSONObject().put("name", "${GoodDay.EASY}m Easy").put("moving_time", GoodDay.EASY * 60).put("description", SwapFlow.easyDocText(ctx, GoodDay.EASY, pct, "Changed by Training Today ($label; was ${x.item.name})")))
        } catch (e: Exception) { val left = IcuSets.rollback(ctx, set); if (left > 0) throw IllegalStateException("It stopped half-way and $left change${if (left == 1) "" else "s"} couldn't be put back: use Undo in the change list", e); throw e }
        DebugLog.decision(ctx, "$label: ${o.cuts.size} changes (tap)")
    }
}
