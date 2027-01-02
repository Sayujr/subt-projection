package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import dev.subt.trainingwidget.Goals.G
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * ☰ More › Goals: all goals as rings, one inside the other, for a day, a week or a month. Tap a ring (or its line below) for the rings inside it;
 * hold one of the More goals and drag it onto the big ring to add it. Everything is read from what the app has; nothing is written anywhere.
 */
class GoalsActivity : Activity() {
    companion object {
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, GoalsActivity::class.java).apply { if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        /** Opens with the rings inside one goal (its [G] name). */
        const val EXTRA_SUB = "goal_sub"
        fun tone(t: Goals.Tone) = when (t) {
            Goals.Tone.GOOD -> GymColors.GOOD; Goals.Tone.WARN -> GymColors.WARN; Goals.Tone.OVER -> 0xFFB58CFF.toInt(); Goals.Tone.BAD -> GymColors.BAD; Goals.Tone.DIM -> GymColors.DIM
        }
        private val WORDS = listOf("No", "One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight")
    }

    private lateinit var ui: GymUi
    private lateinit var col: LinearLayout
    private var view = Goals.View.WEEK
    private var date: LocalDate = LocalDate.now()
    private var sub: G? = null
    private var calGoal: G? = null
    private var calc: Goals.Calc? = null
    private var order: List<G> = Goals.MAIN
    private var msg: String? = null
    private var busy = false
    private var undo: Pair<String, List<G>>? = null
    private var shownRings: GoalRingsView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        view = GoalsStore.view(this)
        if (savedInstanceState == null) sub = intent?.getStringExtra(EXTRA_SUB)?.let { n -> G.entries.firstOrNull { it.name == n } }
        savedInstanceState?.let { b ->
            b.getString("date")?.let { date = LocalDate.parse(it) }
            sub = b.getString("sub")?.let { n -> G.entries.firstOrNull { it.name == n } }
        }
        val sv = ScrollView(this).apply { setBackgroundColor(0xFF0F1218.toInt()); isFillViewport = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(28)) }
        sv.addView(col)
        setContentView(sv)
        render()
    }
    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putString("date", date.toString()); sub?.let { o.putString("sub", it.name) } }

    override fun onResume() { super.onResume(); load(); fetch() }

    @Deprecated("Deprecated in Java") override fun onBackPressed() {
        if (sub != null) { sub = null; render() } else @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun trip() = GoalsData.travelling(this)

    /** Works the numbers out from the caches, off the main thread. */
    private fun load() {
        val app = applicationContext; val o = GoalsStore.order(this, trip(), view); val v = view
        Thread {
            val r = runCatching { Goals.Calc(GoalsData.inputs(app, o)) }
            runOnUiThread {
                if (isFinishing || v != view) return@runOnUiThread
                r.onSuccess { calc = it; order = o }.onFailure { msg = "Couldn't work the goals out: ${ErrText.shown("GoalsActivity", it)}" }
                render(); celebrate()
            }
            runCatching { WatchGoals.sendIfChanged(app) }.onFailure { DebugLog.error("goals to the watch failed", it) }
        }.start()
    }

    /** Past weeks and the runs' zones, when they aren't here yet. */
    private fun fetch() {
        if (busy || Prefs.credentials(this) == null) return
        busy = true
        val app = applicationContext; val (a, b) = Goals.range(view, date); val v = view; val d = date
        // a day needs its whole week for the rings inside
        val (from, to) = if (v == Goals.View.DAY) Goals.range(Goals.View.WEEK, d) else a to b
        Thread {
            val r = runCatching { GoalsData.sync(app, from, to) }
            runOnUiThread {
                busy = false
                if (isFinishing) return@runOnUiThread
                r.onFailure { msg = "Some weeks couldn't be read: ${ErrText.shown("GoalsActivity", it)}"; render() }
                r.onSuccess { msg = null; if (it) load() else render() }
                if (view != v || date != d) fetch()
            }
        }.start()
    }

    private fun go(v: Goals.View = view, d: LocalDate = date) {
        val change = v != view
        view = v; date = d
        if (change) { GoalsStore.setView(this, v); order = GoalsStore.order(this, trip(), v) }
        if (change) load()
        render(); fetch()
    }

    /** Rings that closed since they were last looked at run round once; all of them closed gets the small burst. */
    private fun celebrate() {
        val c = calc ?: return; val rv = shownRings ?: return
        val (a, b) = Goals.range(view, date)
        if (sub != null || LocalDate.now() !in a..b) return
        val l = c.big(view, date)
        val had = GoalsStore.celebrated(this, view, a)
        val now = order.indices.filter { it < l.size && l[it].closed && order[it].name !in had }.toSet()
        val all = Goals.allClosed(l) && "ALL_RINGS" !in had
        if (now.isEmpty() && !all) return
        GoalsStore.setCelebrated(this, view, a, had + now.map { order[it].name } + (if (all) listOf("ALL_RINGS") else emptyList()))
        rv.celebrate(if (all) l.indices.filter { l[it].closed }.toSet() else now, all)
    }

    // ---------------------------------------------------------------- the page

    private fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)
    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun tv(t: CharSequence, sp: Float, color: Int = GymColors.TEXT, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = sp; setTextColor(color); if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private fun spans(vararg p: Pair<String, Int>): CharSequence = SpannableStringBuilder().apply { for ((t, c) in p) { val s = length; append(t); setSpan(ForegroundColorSpan(c), s, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) } }
    private fun round(color: Int, r: Int = 12) = GradientDrawable().apply { setColor(color); cornerRadius = ui.dp(r).toFloat() }

    private fun render() {
        col.removeAllViews(); shownRings = null
        ui.header(col, "Goals", "", onBack = { if (sub != null) { sub = null; render() } else finish() }, debug = {
            "goals" to listOf("view: $view $date", "rings: ${order.joinToString { it.name }}", "days read: ${calc?.i?.days?.size}", "runs with zones: ${calc?.i?.zones?.size}", "best weeks: ${calc?.i?.peak?.weeks?.firstOrNull()}")
        })
        segments(); dates()
        msg?.let { ui.text(col, it, 13f, GymColors.WARN, top = 4); col.addView(View(this), lp(h = ui.dp(8))) }
        val c = calc
        if (c == null) { ui.text(col, "Working your goals out…", 14f, GymColors.DIM, top = 20); return }
        val s = sub
        if (s != null) { subCard(c, s); if (s == G.MOVE) moveCard(c); if (s == G.SLEEP) sleepCard(c) } else { bigCard(c); if (view == Goals.View.DAY) moveCard(c); if (view == Goals.View.WEEK) weekCard(c); if (view == Goals.View.MONTH) monthCard(c); moreCard(c) }
        keyCard()
        if (s == null) ui.text(ui.card(col), "Races ›", 14.5f, GymColors.TEXT).setOnClickListener { RacesActivity.open(this) }
    }

    private fun segments() {
        val r = row().apply { background = round(0xFF1B1F2A.toInt()); setPadding(ui.dp(4), ui.dp(4), ui.dp(4), ui.dp(4)) }
        for (v in Goals.View.entries) r.addView(tv(v.label, 14f, if (v == view) GymColors.TEXT else GymColors.DIM, v == view).apply {
            gravity = Gravity.CENTER; setPadding(0, ui.dp(9), 0, ui.dp(9)); if (v == view) background = round(0xFF2F4B70.toInt(), 9)
            contentDescription = v.label + if (v == view) ", selected" else ""
            setOnClickListener { if (v != view) go(v) }
        }, lp(0, weight = 1f))
        col.addView(r, lp())
    }

    private fun dates() {
        val today = LocalDate.now(); val r = row().apply { setPadding(0, ui.dp(4), 0, ui.dp(6)) }
        val next = Goals.move(view, date, 1); val can = !Goals.range(view, next).first.isAfter(today)
        fun arrow(t: String, desc: String, on: Boolean, f: () -> Unit) = tv(t, 24f, if (on) GymColors.TEXT else 0xFF3A4152.toInt()).apply { gravity = Gravity.CENTER; contentDescription = desc; minWidth = ui.dp(48); minHeight = ui.dp(44); if (on) setOnClickListener { f() } }
        r.addView(arrow("‹", "Earlier", true) { go(d = Goals.move(view, date, -1)) })
        r.addView(tv(Goals.title(view, date, today), 15f, bold = true).apply { gravity = Gravity.CENTER; if (today !in Goals.range(view, date).let { it.first..it.second }) { contentDescription = "$text. Tap for now"; setOnClickListener { go(d = today) } } }, lp(0, weight = 1f))
        r.addView(arrow("›", "Later", can) { go(d = if (view == Goals.View.DAY && next.isAfter(today)) today else next) })
        col.addView(r, lp())
    }

    /** Icon, name and number of each ring, two side by side. */
    private fun list(parent: LinearLayout, l: List<Goals.Ring>, tap: ((Int) -> Unit)?) {
        for (k in l.indices step 2) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (j in k..k + 1) {
                val w = lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (j == k) marginEnd = ui.dp(4) else marginStart = ui.dp(4) }
                if (j >= l.size) { r.addView(View(this), w); continue }
                val q = l[j]
                val b = row().apply { background = round(0xFF2C3345.toInt()); setPadding(ui.dp(9), ui.dp(8), ui.dp(8), ui.dp(8)); contentDescription = GoalRingsView.describe(q); if (tap != null) setOnClickListener { tap(j) } }
                b.addView(tv(q.icon, 13f).apply { gravity = Gravity.CENTER; background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(q.a, q.b)).apply { shape = GradientDrawable.OVAL } }, lp(ui.dp(28), ui.dp(28)).apply { marginEnd = ui.dp(8) })
                val t = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                t.addView(tv(q.label, 13.5f, GoalPaint.mix(q.b, 0xFFFFFFFF.toInt(), 0.15), true))
                // a weight change leads with the change itself, the goal after it
                val lead = q.tag.startsWith("↑") || q.tag.startsWith("↓")
                t.addView(tv(if (lead) spans(q.tag to tone(q.tone), " " + q.text to 0xFFC4CBD7.toInt()) else spans(q.text to (if (q.tag.isEmpty() && q.tone == Goals.Tone.WARN) GymColors.WARN else 0xFFC4CBD7.toInt()), (if (q.tag.isEmpty()) "" else " " + q.tag) to tone(q.tone)), 12.5f))
                if (q.note.isNotEmpty()) t.addView(tv(q.note, 11.5f, GymColors.FAINT))
                b.addView(t, lp(0, weight = 1f)); r.addView(b, w)
            }
            parent.addView(r, lp().apply { topMargin = ui.dp(8) })
        }
    }

    private fun hasSub(g: G) = g in setOf(G.LOAD, G.STEPS, G.MOVE, G.SUBT, G.SLEEP, G.FOOD, G.WEIGHT, G.WHOLE, G.GYM, G.MUSCLES, G.LONG)
    private fun tap(g: G) { if (hasSub(g)) { sub = g; render(); (col.parent as? ScrollView)?.scrollTo(0, 0) } else when (g) { G.EASY -> askEasy(); G.BED -> askBed(); else -> page(g) } }

    private fun bigCard(c: Goals.Calc) {
        val l = c.big(view, date); val ord = c.i.order
        val card = ui.card(col)
        val rv = GoalRingsView(this)
        rv.show(l, ord.map { GoalsStore.word(this, it) }, GoalsStore.floorWords(this), ord.indices.filter { ord[it] == G.LOAD }.toSet(), ord.indexOf(G.WEIGHT).takeIf { it > 0 })
        rv.onTap = { tap(ord[it]) }
        rv.acceptDrops { (it as? String)?.takeIf { n -> n.startsWith("goal:") } }
        rv.onDrop = { n, under -> G.entries.firstOrNull { "goal:" + it.name == n }?.let { add(it, under?.let { k -> ord.getOrNull(k) }) } }
        card.addView(rv, lp()); shownRings = rv
        val (n, of) = Goals.closedCount(l)
        val all = Goals.allClosed(l)
        val line = row().apply { setPadding(0, ui.dp(8), 0, 0) }
        line.addView(tv(if (all) "All ${(WORDS.getOrNull(n) ?: "$n").lowercase()} closed 🎉" else "$n of $of closed · tap a ring to open it", 13f, if (all) GymColors.GOOD else GymColors.DIM), lp(0, weight = 1f))
        line.addView(tv("Edit ✎", 13f, GymColors.LINK).apply { setPadding(ui.dp(10), ui.dp(6), 0, ui.dp(6)); contentDescription = "Arrange rings"; setOnClickListener { GoalsArrangeActivity.open(this@GoalsActivity, view) } })
        card.addView(line, lp())
        undo?.let { (t, before) -> actionRow(card, t, "Undo") { GoalsStore.setOrder(this, trip(), view, before); undo = null; load() } }
        list(card, l) { tap(ord[it]) }
        // only what needs doing
        val today = LocalDate.now(); val since = c.i.sinceLong
        val lr = FocusRings.long(since, c.i.nextLong?.first, c.i.nextLong?.second, today)
        if (lr.action && today in Goals.range(view, date).let { it.first..it.second })
            actionRow(card, "🛣️  Long run: " + (since?.let { "${FocusRings.daysWithout(it)} full days without one" } ?: "none lately"), "Plan it ›") { main("PLAN") }
    }

    private fun actionRow(parent: LinearLayout, t: String, act: String, f: () -> Unit) {
        val r = row().apply { background = round(0xFF2C3345.toInt()); setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(10)); setOnClickListener { f() }; contentDescription = "$t. $act" }
        r.addView(tv(t, 13f), lp(0, weight = 1f)); r.addView(tv(act, 13f, GymColors.LINK))
        parent.addView(r, lp().apply { topMargin = ui.dp(8) })
    }

    private fun add(g: G, under: G?) {
        val before = order; val next = Goals.drop(order, g, under)
        if (next == before) return
        GoalsStore.setOrder(this, trip(), view, next)
        val out = before.firstOrNull { it !in next }
        undo = (if (out != null) "${g.label} took ${out.label}'s place" else "${g.label} is on the big ring") to before
        load()
    }

    // ---------------------------------------------------------------- the rings inside one

    private fun subCard(c: Goals.Calc, g: G) {
        val l = c.sub(g, view, date); val card = ui.card(col)
        val h = row().apply { setPadding(0, 0, 0, ui.dp(8)) }
        h.addView(tv("‹ All", 14f, GymColors.LINK).apply { setPadding(0, ui.dp(6), ui.dp(12), ui.dp(6)); setOnClickListener { sub = null; render() } })
        h.addView(tv(g.label, 16f, bold = true), lp(0, weight = 1f))
        h.addView(tv("Open page ›", 14f, GymColors.LINK).apply { setPadding(ui.dp(12), ui.dp(6), 0, ui.dp(6)); setOnClickListener { page(g) } })
        card.addView(h, lp())
        val rv = GoalRingsView(this)
        rv.show(l.take(Goals.MAX_RINGS), floorWords = GoalsStore.floorWords(this))
        card.addView(rv, lp()); list(card, l, null)
        when (g) {
            G.SUBT -> mixCard(card, c)
            G.WEIGHT, G.WHOLE -> weightCard(card, c)
            G.LONG -> if (FocusRings.long(c.i.sinceLong, c.i.nextLong?.first, c.i.nextLong?.second, LocalDate.now()).action) actionRow(card, "No long run in the last days", "Plan it ›") { main("PLAN") }
            G.FOOD -> ui.text(card, if (view == Goals.View.DAY) "kcal, sugar and sat fat close when the day ends under its limit; a red lap is over it. Protein and fibre close when they are reached." else "Days each of Cadence's goals was met. Only days you closed in Cadence count.", 12.5f, GymColors.DIM, top = 8)
            G.GYM, G.MUSCLES -> ui.text(card, "Sets this week against each muscle's aim, lowest first (warm-ups and holds count, as on the Gym page).", 12.5f, GymColors.DIM, top = 8)
            G.STEPS -> ui.text(card, "20k a day while travelling, 10k at home; without runs 7k. Today joins the average once it lifts it.", 12.5f, GymColors.DIM, top = 8)
            else -> {}
        }
    }

    /** Where the easy and LT1 goals come from: minutes now, this week's goal, the best five weeks; and the two shares as bars. */
    private fun mixCard(card: LinearLayout, c: Goals.Calc) {
        val m = c.mix(view, date); val p = c.i.peak
        if (m.read < m.runs) ui.text(card, if (busy) "Reading your runs… ${m.read} of ${m.runs}" else "${m.read} of ${m.runs} runs read for easy and LT1", 12.5f, GymColors.DIM, top = 8)
        val on = GoalsStore.open(this, "mix")
        card.addView(tv("Details ${if (on) "⌃" else "⌄"}", 14f, GymColors.LINK).apply { setPadding(0, ui.dp(12), 0, ui.dp(4)); setOnClickListener { GoalsStore.setOpen(this@GoalsActivity, "mix", !on); render() } })
        if (!on) return
        if (p == null) { ui.text(card, "Your best five weeks aren't worked out yet" + if (busy) ": reading them now…" else ".", 13f, GymColors.DIM); return }
        val per = if (view == Goals.View.MONTH) "month" else "week"
        fun line(a: String, b: String, x: String, y: String, color: Int = GymColors.TEXT, bold: Boolean = false) {
            val r = row().apply { setPadding(0, ui.dp(4), 0, 0) }
            r.addView(tv(a, 13f, color, bold), lp(0, weight = 1.1f)); for (t in listOf(b, x, y)) r.addView(tv(t, 13f, if (bold) GymColors.DIM else GymColors.TEXT).apply { gravity = Gravity.END }, lp(0, weight = 1f))
            card.addView(r, lp())
        }
        val planned = c.subt(if (view == Goals.View.MONTH) Goals.View.MONTH else Goals.View.WEEK, date)
        line("", "now", "this $per", "best weeks", bold = true)
        line("Easy", Goals.mins(m.easy), m.goalEasy?.let { Goals.mins(it) } ?: "—", Goals.mins(p.easy), Goals.EASY_C.second)
        line("LT1", Goals.mins(m.lt1), m.goalLt1?.let { Goals.mins(it) } ?: "—", Goals.mins(p.lt1), Goals.LT1_C.second)
        line("SubT", Goals.mins(m.subt), if (planned.na || "/ " !in planned.text) "—" else planned.text.substringAfter("/ ").substringBefore(","), Goals.mins(p.subt), G.SUBT.b)
        fun share(t: String, a: Double, b: Double, x: Double) {
            val s = a + b + x; if (s <= 0) return
            ui.text(card, t, 12.5f, GymColors.DIM, top = 10)
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; contentDescription = "$t: easy ${(a / s * 100).roundToInt()}, LT1 ${(b / s * 100).roundToInt()}, SubT ${(x / s * 100).roundToInt()} percent" }
            for ((v, col) in listOf(a to Goals.EASY_C.first, b to Goals.LT1_C.second, x to G.SUBT.b)) r.addView(tv("${(v / s * 100).roundToInt()}%", 11.5f, 0xFF10151E.toInt(), true).apply { gravity = Gravity.CENTER; maxLines = 1; setBackgroundColor(col); setPadding(0, ui.dp(3), 0, ui.dp(3)) }, lp(0, weight = (v / s).toFloat().coerceAtLeast(0.02f)))
            card.addView(r, lp().apply { topMargin = ui.dp(4) })
        }
        share("Best five weeks (${Goals.dm(p.weeks.first())} – ${Goals.dm(p.weeks.last().plusDays(6))})", p.easy, p.lt1, p.subt)
        share("This $per so far", m.easy, m.lt1, m.subt)
        ui.text(card, "Easy is under ${Goals.EASY_TOP.toInt()} bpm, LT1 ${Goals.EASY_TOP.toInt()}–${Prefs.lt1(this)}. The goals are the best weeks' shares of this $per's running, done and planned. Race weeks don't count. Moves by itself when you have a stronger five weeks.", 12.5f, GymColors.DIM, top = 10)
    }

    private fun weightCard(card: LinearLayout, c: Goals.Calc) {
        val w = c.i.weight; val s = w.startKg; val t = w.goalKg; val bars = c.bars()
        if (s == null || t == null) { ui.text(card, "Cadence hasn't sent a weight goal yet.", 13f, GymColors.DIM, top = 8); return }
        ui.text(card, "Week by week", 14f, bold = true, top = 14)
        val say = tv("Tap a bar to read it", 12.5f, GymColors.DIM).apply { setPadding(0, ui.dp(2), 0, ui.dp(4)) }
        card.addView(say)
        val v = GoalBarsView(this, bars, s, t)
        v.onPick = { i -> if (i != null) say.text = v.words(i) }
        card.addView(v, lp())
        ui.text(card, listOfNotNull(c.timeGone()?.let { "$it % of the goal's time has gone" }, w.lastWeighIn?.takeIf { it.isBefore(LocalDate.now()) }?.let { "no weigh-in since ${Goals.dm(it)}" }).joinToString(" · "), 13f, GymColors.TEXT, top = 6)
        ui.text(card, "Cadence's weight trend. Gold is closer to the goal, red further away, striped a best guess without a weigh-in.", 12.5f, GymColors.DIM, top = 4)
    }

    /** The day's hours with a walk and the minutes sat in a row; on a week or month: its last day. */
    private fun moveCard(c: Goals.Calc) {
        val today = LocalDate.now(); val (a, b) = Goals.range(view, date); val day = if (today in a..b) today else b
        val m = c.i.moves[day]; val card = ui.card(col); val now = c.nowOf(day)
        ui.label(card, "Hours with a walk", right = if (view == Goals.View.DAY) null else Goals.dm(day))
        if (m == null) { ui.text(card, "No steps read for this day. They come from Health Connect, which keeps the detail of the last days only.", 13f, GymColors.DIM, top = 6); return }
        fun lead(n: String, t: String) = tv(SpannableStringBuilder(n + "  " + t).apply {
            setSpan(android.text.style.RelativeSizeSpan(1.7f), 0, n.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); setSpan(ForegroundColorSpan(GymColors.TEXT), 0, n.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, n.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }, 13.5f, 0xFFC4CBD7.toInt()).apply { setPadding(0, ui.dp(4), 0, ui.dp(6)) }
        card.addView(lead("${m.count(now)}", "of ${Moves.HOURS} waking hours" + if (m.quiet) "" else ", aim ${m.aim}"))
        val say = tv(Moves.line(m, now), 12.5f, GymColors.DIM).apply { setPadding(0, ui.dp(4), 0, 0) }
        card.addView(MoveHoursView(this, m, now).apply { onPick = { say.text = words(it) } }, lp()); card.addView(say)
        card.addView(View(this), lp(h = ui.dp(14)))
        ui.label(card, "Minutes sat in a row")
        val n = m.long(now)
        card.addView(lead("$n", if (n == 1) "long sit, an hour or more" else "long sits, an hour or more"))
        val say2 = tv("Each triangle grows while you sit and drops when you walk. Red: over an hour.", 12.5f, GymColors.DIM).apply { setPadding(0, ui.dp(4), 0, 0) }
        card.addView(SitView(this, m, now).apply { onPick = { say2.text = words(it) } }, lp()); card.addView(say2)
        card.addView(View(this), lp(h = ui.dp(14)))
        ui.label(card, "Long sits, 7 days")
        val l = (13L downTo 0L).map { k -> day.minusDays(k).let { x -> x to c.i.moves[x]?.long(c.nowOf(x)) } }
        val say3 = tv(Moves.compare(l.map { it.second }) ?: "", 12.5f, GymColors.DIM).apply { setPadding(0, ui.dp(4), 0, 0) }
        card.addView(LongSitsView(this, l.takeLast(7)).apply { onPick = { i -> l.takeLast(7)[i].let { (x, k) -> say3.text = "${Goals.dm(x)}: " + if (k == null) "not read" else if (k == 1) "1 long sit" else "$k long sits" } } }, lp()); card.addView(say3)
    }

    /** The nights of the week, each on the clock. */
    private fun sleepCard(c: Goals.Calc) {
        val end = minOf(Goals.range(view, date).second, LocalDate.now()); val days = Goals.span(end.minusDays(6), end); val all = SleepNights.load(this); val l = days.mapNotNull { all[it] }
        val card = ui.card(col); ui.label(card, "Sleep week", right = "${Goals.dm(days.first())} – ${Goals.dm(end)}")
        val u = SleepNights.usual(l)
        if (u == null) { ui.text(card, "No nights read from Health Connect for these days. Garmin Connect and Sleep as Android can both write them there.", 13f, GymColors.DIM, top = 6); return }
        val t = SleepNights.clock(u)
        card.addView(tv(SpannableStringBuilder(t + "  " + SleepNights.against(u, c.i.bedGoal)).apply { setSpan(android.text.style.RelativeSizeSpan(1.7f), 0, t.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(GymColors.TEXT), 0, t.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, t.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }, 13.5f, 0xFFC4CBD7.toInt()).apply { setPadding(0, ui.dp(4), 0, ui.dp(6)) })
        val say = tv("Tap a night to read it", 12.5f, GymColors.DIM).apply { setPadding(0, ui.dp(6), 0, 0) }
        card.addView(SleepWeekView(this, SleepNights.Art(days, all, c.i.bedGoal)).apply { onPick = { say.text = SleepNights.words(days[it], all[days[it]]) } }, lp())
        val p = SleepNights.Stage.entries.flatMap { listOf("■ " to it.color, it.label + "   " to GymColors.DIM) } + if (c.i.bedGoal != null) listOf("╌ " to 0xFF5CF09A.toInt(), "Asleep by" to GymColors.DIM) else emptyList()
        card.addView(tv(spans(*p.toTypedArray()), 12f).apply { setPadding(0, ui.dp(4), 0, 0) }); card.addView(say)
        if (l.any { it.source == SleepNights.SLEEP_AS }) ui.text(card, "SaA: Garmin had no sleep that night, so it is Sleep as Android's.", 12f, GymColors.FAINT, top = 4)
        if (c.i.bedGoal == null) actionRow(card, "No bedtime set", "Set one ›") { askBed() }
    }

    // ---------------------------------------------------------------- week and month

    private fun weekCard(c: Goals.Calc) {
        val card = ui.card(col); ui.label(card, "Day by day", right = "tap a day")
        val (a, _) = Goals.range(Goals.View.WEEK, date); val today = LocalDate.now()
        val head = row().apply { setPadding(0, ui.dp(8), 0, 0) }
        head.addView(View(this), lp(ui.dp(62), 1))
        for (k in 0L..6L) { val d = a.plusDays(k); head.addView(tv("${"MTWTFSS"[k.toInt()]}\n${d.dayOfMonth}", 11f, if (d == today) GymColors.TEXT else GymColors.DIM, d == today).apply { gravity = Gravity.CENTER; if (!d.isAfter(today)) { contentDescription = "Open ${Goals.dm(d)}"; setOnClickListener { go(Goals.View.DAY, d) } } }, lp(0, weight = 1f)) }
        card.addView(head, lp())
        for (g in c.i.order.filter { it in Goals.DAILY }) {
            val r = row().apply { setPadding(0, ui.dp(5), 0, 0) }
            r.addView(tv(g.label, 12f, g.b).apply { maxLines = 1 }, lp(ui.dp(62)))
            for (k in 0L..6L) {
                val d = a.plusDays(k); val q = if (d.isAfter(today)) null else c.ring(g, Goals.View.DAY, d)
                r.addView(GoalMiniView(this, q, thick = 0.2f).apply { contentDescription = "${Goals.dm(d)}: " + (q?.let { GoalRingsView.describe(it) } ?: "to come"); if (q != null) setOnClickListener { go(Goals.View.DAY, d) } }, lp(0, ui.dp(32), 1f))
            }
            card.addView(r, lp())
        }
    }

    private fun monthCard(c: Goals.Calc) {
        val daily = c.i.order.filter { it in Goals.DAILY }
        if (daily.isEmpty()) return
        val hit = ui.card(col); ui.label(hit, "How often each goal was reached")
        for (g in daily) {
            val (n, of) = c.hits(g, date)
            val r = row().apply { setPadding(0, ui.dp(7), 0, 0); contentDescription = "${g.label}: $n of $of days" }
            r.addView(tv(g.label, 13f, g.b), lp(ui.dp(70)))
            val bar = LinearLayout(this).apply { background = round(GoalPaint.mix(0xFF000000.toInt(), g.a, 0.25), 6) }
            if (n > 0) bar.addView(View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(g.a, g.b)).apply { cornerRadius = ui.dp(6).toFloat() } }, lp(0, ui.dp(11), n.toFloat()))
            bar.addView(View(this), lp(0, ui.dp(11), (of - n).coerceAtLeast(0).toFloat().let { if (of == 0) 1f else it }))
            r.addView(bar, lp(0, weight = 1f)); r.addView(tv(if (of == 0) "no days" else "$n of $of", 12.5f, GymColors.DIM).apply { gravity = Gravity.END }, lp(ui.dp(70)))
            hit.addView(r, lp())
        }
        val card = ui.card(col); ui.label(card, "Calendar", right = "tap a day")
        val sel = calGoal?.takeIf { it in daily }
        val hs = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val chips = row(); hs.addView(chips)
        chips.addView(ui.chip("All", sel == null) { calGoal = null; render() }, lp(ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ui.dp(6) })
        for (g in daily) chips.addView(ui.chip(g.label, g == sel) { calGoal = g; render() }, lp(ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = ui.dp(6) })
        card.addView(hs, lp().apply { topMargin = ui.dp(8) })
        val (a, b) = Goals.range(Goals.View.MONTH, date); val today = LocalDate.now()
        val head = row().apply { setPadding(0, ui.dp(8), 0, 0) }
        for (x in "MTWTFSS") head.addView(tv("$x", 11f, GymColors.DIM).apply { gravity = Gravity.CENTER }, lp(0, weight = 1f))
        card.addView(head, lp())
        var d = Goals.monday(a)
        while (!d.isAfter(b)) {
            val r = row().apply { setPadding(0, ui.dp(4), 0, 0) }
            for (k in 0L..6L) {
                val x = d.plusDays(k)
                if (x < a || x > b) { r.addView(View(this), lp(0, ui.dp(42), 1f)); continue }
                val q = if (x.isAfter(today)) null else if (sel != null) c.ring(sel, Goals.View.DAY, x) else daily.map { c.ring(it, Goals.View.DAY, x) }.filter { !it.na }.let { l ->
                    if (l.isEmpty()) null else Goals.Ring("All goals", "", Goals.GREEN.first, Goals.GREEN.second, l.count { it.closed } / l.size.toDouble(), "${l.count { it.closed }} of ${l.size} closed") }
                val blank = Goals.Ring("", "", 0xFF2A3040.toInt(), 0xFF2A3040.toInt(), 0.0, "")
                r.addView(GoalMiniView(this, if (q == null || q.na) blank else q, "${x.dayOfMonth}", thick = 0.13f, dim = q == null || q.na).apply {
                    contentDescription = "${Goals.dm(x)}: " + (q?.let { GoalRingsView.describe(it) } ?: "nothing to show"); if (!x.isAfter(today)) setOnClickListener { go(Goals.View.DAY, x) }
                }, lp(0, ui.dp(42), 1f))
            }
            card.addView(r, lp()); d = d.plusWeeks(1)
        }
    }

    // ---------------------------------------------------------------- more goals

    private fun moreCard(c: Goals.Calc) {
        val card = ui.card(col); ui.label(card, "More goals", right = "hold and drag onto the ring")
        val l = G.entries.filter { it !in c.i.order && !(it == G.WHOLE && view == Goals.View.MONTH && G.WEIGHT in c.i.order) }
        for (k in l.indices step 3) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (j in k..k + 2) {
                val w = lp(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (j > k) marginStart = ui.dp(6) }
                if (j >= l.size) { r.addView(View(this), w); continue }
                val g = l[j]; val q = c.ring(g, view, date)
                val b = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; background = round(0xFF000000.toInt()); setPadding(ui.dp(4), ui.dp(8), ui.dp(4), ui.dp(8)); contentDescription = "${GoalRingsView.describe(q)}${if (q.big.isEmpty()) "" else ", ${q.big}"}. Hold and drag onto the big ring to add it." }
                b.addView(GoalMiniView(this, q.copy(label = g.label), q.big.ifEmpty { "${(q.frac * 100).roundToInt()}%" }, "·", 0.13f, q.na), lp(ui.dp(74), ui.dp(74)))
                b.addView(tv("${g.icon} ${g.label}", 12f, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, ui.dp(4), 0, 0) })
                b.addView(tv(q.text + (if (q.tag == "✓") " ✓" else ""), 11f, if (q.closed) GymColors.GOOD else GymColors.DIM).apply { gravity = Gravity.CENTER })
                b.setOnClickListener { tap(g) }
                b.setOnLongClickListener { v -> v.startDragAndDrop(ClipData.newPlainText("goal", g.label), View.DragShadowBuilder(v), "goal:" + g.name, 0) }
                r.addView(b, w)
            }
            card.addView(r, lp().apply { topMargin = ui.dp(8) })
        }
    }

    private fun askEasy() {
        val opts = listOf(60, 65, 70, 75, 80, 85, 90)
        val now = GoalsStore.easyGoal(this)
        AlertDialog.Builder(this).setTitle("Share of easy running each week")
            .setSingleChoiceItems((opts.map { "$it %" } + "No goal").toTypedArray(), now?.let { opts.indexOf(it) } ?: opts.size) { d, i -> GoalsStore.setEasyGoal(this, opts.getOrNull(i)); d.dismiss(); load() }
            .setNegativeButton("Close", null).show()
    }
    private fun askBed() {
        val opts = (0..14).map { 180 + it * 15 }   // 21:00 to 00:30
        val now = GoalsStore.bedGoal(this)
        AlertDialog.Builder(this).setTitle("Asleep by")
            .setSingleChoiceItems((opts.map { Goals.bedText(it) } + "No goal").toTypedArray(), now?.let { opts.indexOf(it) } ?: opts.size) { d, i -> GoalsStore.setBedGoal(this, opts.getOrNull(i)); d.dismiss(); load() }
            .setNegativeButton("Close", null).show()
    }

    // ---------------------------------------------------------------- the key and other pages

    private fun keyCard() {
        val on = GoalsStore.open(this, "key"); val card = ui.card(col)
        val h = row().apply { contentDescription = "What the rings and colours mean, " + if (on) "open" else "closed"; setOnClickListener { GoalsStore.setOpen(this@GoalsActivity, "key", !on); render() } }
        h.addView(tv("What the rings and colours mean", 14f, 0xFFC4CBD7.toInt()), lp(0, weight = 1f)); h.addView(tv(if (on) "⌃" else "⌄", 16f, GymColors.DIM))
        card.addView(h, lp())
        if (!on) return
        fun line(k: Int, t: String) { val r = row().apply { setPadding(0, ui.dp(8), 0, 0) }; r.addView(Sample(this, k), lp(ui.dp(58), ui.dp(20)).apply { marginEnd = ui.dp(12) }); r.addView(tv(t, 13f), lp(0, weight = 1f)); card.addView(r, lp()) }
        line(0, "Bright: done"); line(1, "Medium: still planned"); line(2, "Dark: not planned, still open"); line(3, "Second lap: more than the goal"); line(4, "Red lap: over a food limit")
        line(5, "White mark: the load floor (while travelling)"); line(6, "Thin dots, red backwards from the top: weight going up. They go out as it comes down"); line(7, "Red end: progress given back this month")
        ui.text(card, "", 4f)
        card.addView(tv(spans("Words: " to GymColors.DIM, "green" to GymColors.GOOD, " on track · " to GymColors.DIM, "amber" to GymColors.WARN, " behind · " to GymColors.DIM, "purple" to 0xFFB58CFF.toInt(), " over plan · " to GymColors.DIM, "red" to GymColors.BAD, " over a limit or the wrong way" to GymColors.DIM), 13f))
        ui.text(card, "A rest day or a day without data doesn't hold the others back.", 12.5f, GymColors.DIM, top = 6)
        for (r in G.entries.filter { it in order }.chunked(3)) {
            val x = row().apply { setPadding(0, ui.dp(8), 0, 0) }
            for (g in r) { x.addView(View(this).apply { background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(g.a, g.b)).apply { cornerRadius = ui.dp(6).toFloat() } }, lp(ui.dp(26), ui.dp(12)).apply { marginEnd = ui.dp(6) }); x.addView(tv(g.label, 12.5f), lp(0, weight = 1f)) }
            repeat(3 - r.size) { x.addView(View(this), lp(0, 1, 1f)) }
            card.addView(x, lp())
        }
    }

    /** A short piece of ring for the key. */
    private class Sample(ctx: Context, val k: Int) : View(ctx) {
        override fun onDraw(c: Canvas) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG); val h = height.toFloat(); val w = width.toFloat(); val a = if (k == 7) G.WEIGHT.a else G.LOAD.a; val b = if (k == 4) G.FOOD.b else if (k == 7) G.WEIGHT.a else G.LOAD.b
            fun bar(to: Float, col: Int, t: Float = 0.2f) { p.color = col; c.drawRoundRect(RectF(0f, h * t, w * to, h * (1 - t)), h / 2, h / 2, p) }
            when (k) {
                0 -> bar(1f, b); 1 -> { bar(1f, GoalPaint.mix(0xFF000000.toInt(), a, 0.45)); bar(0.4f, b) }; 2 -> bar(1f, GoalPaint.mix(0xFF000000.toInt(), a, 0.2))
                3 -> { bar(1f, b); bar(0.5f, 0x66000000); bar(0.44f, GoalPaint.mix(b, 0xFFFFFFFF.toInt(), 0.5)) }
                4 -> { bar(1f, b); bar(0.5f, 0x66000000); bar(0.44f, 0xFFFF4A46.toInt()) }
                5 -> { bar(1f, b); p.color = 0xFFFFFFFF.toInt(); c.drawRect(w * 0.6f, 0f, w * 0.6f + h * 0.14f, h, p) }
                6 -> for (i in 0 until 9) { p.color = if (i >= 5) 0xFFFF4A46.toInt() else 0xFF5A4A20.toInt(); c.drawCircle(w * (i + 0.5f) / 9, h / 2, h * if (i >= 5) 0.13f else 0.08f, p) }
                7 -> { bar(1f, GoalPaint.mix(0xFF000000.toInt(), a, 0.2)); bar(0.7f, 0xFFFF4A46.toInt()); bar(0.5f, b) }
            }
        }
    }

    private fun main(tab: String, scroll: String? = null) = startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, tab).apply { scroll?.let { putExtra(MainActivity.EXTRA_SCROLL, it) } }.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
    private fun page(g: G) {
        when (g) {
            G.LOAD, G.WORKOUTS, G.LONG -> main("WEEK"); G.STEPS, G.MOVE -> main("STREAKS", MainActivity.SCROLL_STEPS); G.SUBT -> main("SUBT"); G.SLEEP, G.BED -> main("RECOVERY")
            G.FOOD, G.WEIGHT, G.WHOLE, G.WEIGHINS, G.CLOSED -> FoodActivity.open(this); G.GYM, G.MUSCLES -> GymActivity.open(this); G.STREAK -> main("STREAKS"); G.RACE -> main("RACE")
            G.CADENCE -> CadenceActivity.open(this, null); G.EASY -> ZonesCalendarActivity.open(this, false); G.ALL -> go(Goals.View.WEEK, Goals.monday(LocalDate.now()).minusDays(1))
        }
    }
}

/** Goals › Edit ✎: which rings the big ring has and in what order, at home and travelling; words along them. Saved as you go. */
class GoalsArrangeActivity : Activity() {
    companion object {
        private const val EXTRA_VIEW = "goal_view"
        fun open(ctx: Context, v: Goals.View) = ctx.startActivity(Intent(ctx, GoalsArrangeActivity::class.java).putExtra(EXTRA_VIEW, v.name))
    }
    private lateinit var ui: GymUi
    private lateinit var col: LinearLayout
    private var trip = false
    private var view = Goals.View.WEEK
    private val back = ArrayList<Map<String, Any?>>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this); trip = GoalsData.travelling(this)
        view = Goals.View.entries.firstOrNull { it.name == intent?.getStringExtra(EXTRA_VIEW) } ?: Goals.View.WEEK
        val sv = ScrollView(this).apply { setBackgroundColor(0xFF0F1218.toInt()); isFillViewport = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(28)) }
        sv.addView(col); setContentView(sv); render()
    }

    private fun lp(w: Int = ViewGroup.LayoutParams.MATCH_PARENT, h: Int = ViewGroup.LayoutParams.WRAP_CONTENT, weight: Float = 0f) = LinearLayout.LayoutParams(w, h, weight)
    private fun change(f: () -> Unit) { back += GoalsStore.save(this); f(); render() }
    private fun put(l: List<G>) = change { GoalsStore.setOrder(this, trip, view, l) }

    private fun switchRow(parent: LinearLayout, t: String, sub: String?, on: Boolean, f: (Boolean) -> Unit) {
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(6), 0, ui.dp(2)) }
        val x = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ui.text(x, t, 14.5f); if (sub != null) ui.text(x, sub, 12f, GymColors.FAINT)
        r.addView(x, lp(0, weight = 1f))
        r.addView(android.widget.Switch(this).apply { isChecked = on; contentDescription = t; setOnCheckedChangeListener { _, v -> change { f(v) } } })
        parent.addView(r, lp())
    }

    private fun render() {
        col.removeAllViews()
        ui.header(col, "Arrange rings", "Saved as you go")
        ui.chipRow(col, listOf(ui.chip("At home", !trip) { trip = false; render() }, ui.chip("Travelling", trip) { trip = true; render() }))
        val same = GoalsStore.sync(this)
        if (!same) ui.chipRow(col, Goals.View.entries.map { v -> ui.chip(v.label, v == view) { view = v; render() } })
        val order = GoalsStore.order(this, trip, view)
        val c = ui.card(col.also { it.addView(View(this), lp(h = ui.dp(10))) })
        ui.label(c, "On the big ring", right = "outside first · ${order.size} of ${Goals.MAX_RINGS}")
        for ((i, g) in order.withIndex()) ringRow(c, order, i, g)
        val rest = G.entries.filter { it !in order }
        if (rest.isNotEmpty()) {
            val m = ui.card(col); ui.label(m, "More goals", right = if (order.size >= Goals.MAX_RINGS) "the ring is full" else null)
            for (g in rest) {
                val r = line(g)
                r.addView(sign("+", "Add ${g.label}", order.size < Goals.MAX_RINGS) { put(order + g) }); m.addView(r, lp())
            }
        }
        val s = ui.card(col)
        switchRow(s, "Same rings in Day, Week and Month", if (same) "Off: each view gets its own set" else "On again: Week's set is used everywhere, yours are kept", same) { GoalsStore.setSync(this, it) }
        if (WatchGoals.garminHere(this)) { val g = ui.card(col); switchRow(g, "Rings on the Garmin watch", WatchGoals.line(this), WatchGoals.on(this)) { WatchGoals.setOn(this, it) } }
        val w = ui.card(col); ui.label(w, "Words along the rings")
        ui.smallButtons(w, listOf(Triple("All on", false) { change { GoalsStore.allWords(this, true) } }, Triple("All off", false) { change { GoalsStore.allWords(this, false) } }))
        for (g in order) switchRow(w, g.label, null, GoalsStore.word(this, g)) { GoalsStore.setWord(this, g, it) }
        if (G.LOAD in order) switchRow(w, "Floor and full, on the load ring", null, GoalsStore.floorWords(this)) { GoalsStore.setFloorWords(this, it) }
        ui.smallButtons(col, listOfNotNull(if (back.isNotEmpty()) Triple("Undo", true) { GoalsStore.restore(this, back.removeAt(back.size - 1)); render() } else null, Triple("Back to default", false) { change { GoalsStore.reset(this) } }))
    }

    private fun line(g: G) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(3), 0, ui.dp(3))
        addView(TextView(this@GoalsArrangeActivity).apply { text = g.icon; textSize = 13f; gravity = Gravity.CENTER; background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(g.a, g.b)).apply { shape = GradientDrawable.OVAL } }, lp(ui.dp(28), ui.dp(28)).apply { marginEnd = ui.dp(10) })
        addView(TextView(this@GoalsArrangeActivity).apply { text = g.label; textSize = 14.5f; setTextColor(GymColors.TEXT) }, lp(0, weight = 1f))
    }
    private fun sign(t: String, desc: String, on: Boolean, f: () -> Unit) = TextView(this).apply {
        text = t; textSize = 20f; gravity = Gravity.CENTER; setTextColor(if (on) GymColors.TEXT else 0xFF3A4152.toInt()); contentDescription = desc; if (on) setOnClickListener { f() }
        minWidth = ui.dp(44); minHeight = ui.dp(44)
    }

    /** One ring with its ≡ handle: touch the handle and drag the row up or down; the row under the finger shows where it lands. */
    private fun ringRow(parent: LinearLayout, order: List<G>, i: Int, g: G) {
        val r = line(g)
        r.addView(sign("−", "Take ${g.label} off the big ring", order.size > 1) { put(Goals.remove(order, g)) })
        val handle = sign("≡", "Move ${g.label}: drag up or down", true) {}
        handle.setOnTouchListener { v, e ->
            if (e.actionMasked == android.view.MotionEvent.ACTION_DOWN) { r.startDragAndDrop(ClipData.newPlainText("ring", g.label), View.DragShadowBuilder(r), "ring:" + g.name, 0); r.alpha = 0.35f; v.performClick() }
            true
        }
        // the same without dragging, for screen readers
        r.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(h: View, n: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(h, n)
                if (i > 0) n.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(android.R.id.button1, "Move out"))
                if (i < order.size - 1) n.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(android.R.id.button2, "Move in"))
            }
            override fun performAccessibilityAction(h: View, a: Int, b: Bundle?): Boolean = when (a) {
                android.R.id.button1 -> { put(moved(order, g, order[i - 1], false)); true }
                android.R.id.button2 -> { put(moved(order, g, order[i + 1], true)); true }
                else -> super.performAccessibilityAction(h, a, b)
            }
        }
        r.setOnDragListener { v, e ->
            val m = (e.localState as? String)?.removePrefix("ring:")?.let { n -> G.entries.firstOrNull { it.name == n } } ?: return@setOnDragListener false
            when (e.action) {
                android.view.DragEvent.ACTION_DRAG_LOCATION -> { if (m != g) v.background = GradientDrawable().apply { setColor(0xFF2F4B70.toInt()); cornerRadius = ui.dp(10).toFloat() }; true }
                android.view.DragEvent.ACTION_DRAG_EXITED -> { v.background = null; true }
                android.view.DragEvent.ACTION_DROP -> { val next = moved(order, m, g, order.indexOf(m) < i); if (next != order) v.post { put(next) }; true }
                android.view.DragEvent.ACTION_DRAG_ENDED -> { v.background = null; v.alpha = 1f; true }
                else -> true
            }
        }
        r.addView(handle); parent.addView(r, lp())
    }
    private fun moved(l: List<G>, m: G, to: G, below: Boolean): List<G> {
        if (m == to) return l
        val out = (l - m).toMutableList(); out.add(out.indexOf(to) + (if (below) 1 else 0), m); return out
    }
}
