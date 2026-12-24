package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The Gym tab: a month calendar where every day shows the run and the gym session, the streak, the 6-month lift mix, suggested changes
 * (fatigue, how you feel, a missed day) and, under Progress, each lift's estimated 1RM against the standards with its path.
 */
class GymActivity : Activity() {
    companion object {
        const val EXTRA_TAB = "tab"
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, GymActivity::class.java).apply { if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
    }

    private enum class Tab(val label: String) { CALENDAR("Calendar"), PROGRESS("Progress") }

    private lateinit var col: LinearLayout
    private lateinit var ui: GymUi
    private var tab = Tab.CALENDAR
    private var month: YearMonth = YearMonth.now()
    private var syncing = false
    private var syncError: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        tab = Tab.entries.firstOrNull { it.name == intent?.getStringExtra(EXTRA_TAB) } ?: Tab.CALENDAR
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col)
        setContentView(sv)
        render()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == GymHr.REQ_HEALTH && !isFinishing) render()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == GymHr.REQ_HEALTH && !isFinishing) render()
    }

    /** Once: explains and opens Health Connect's heart-rate permission (only when Health Connect is there and it isn't granted yet). */
    private fun askHealthOnce() {
        if (GymStore.flag(this, "gym_hc_asked") || !GymHr.available(this)) return
        GymStore.setFlag(this, "gym_hc_asked")
        val app = applicationContext
        Thread {
            if (GymHr.granted(app)) return@Thread
            runOnUiThread {
                if (!isFinishing) android.app.AlertDialog.Builder(this).setTitle("Heart rate from Health Connect")
                    .setMessage("Hevy sessions don't carry heart rate into intervals.icu. Allow read-only access to heart rate in Health Connect and the gym page shows it for each session, and its average goes on the gym activity. You can also allow it later from a session's heart-rate card.")
                    .setPositiveButton("Allow") { _, _ -> GymHr.request(this) }
                    .setNegativeButton("Not now", null).show()
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        if (Prefs.credentials(this) != null && GymSync.stale(this, 15) && !syncing) {
            syncing = true
            GymSync.refreshAsync(this) { err -> runOnUiThread { syncing = false; syncError = err; if (!isFinishing) render() } }
        }
        render()
    }

    private fun render() {
        col.removeAllViews()
        val b = GymPlan.build(this)
        val streak = Gym.streakWeeks(GymPlan.doneDates(b), b.today)
        ui.header(col, "Gym", Gym.streakText(GymCards.thisWeekCount(b), streak))
        ui.chipRow(col, Tab.entries.map { t -> ui.chip(t.label, t == tab) { tab = t; render() } })
        col.getChildAt(col.childCount - 1).setPadding(0, 0, 0, ui.dp(10))
        if (Prefs.credentials(this) == null) {
            val c = ui.card(col)
            ui.text(c, "Connect intervals.icu in Settings first: the calendar comes from your planned week.", 14.5f)
            ui.button(c, "Open Settings") { startActivity(Intent(this, SetupActivity::class.java)) }
            return
        }
        if (syncing) ui.text(col, "Updating from intervals.icu and Hevy…", 12f, GymColors.FAINT).setPadding(ui.dp(4), 0, 0, ui.dp(8))
        syncError?.let { ui.text(col, "Couldn't update everything: $it", 12f, GymColors.WARN).setPadding(ui.dp(4), 0, 0, ui.dp(8)) }
        if (tab == Tab.CALENDAR) calendar(b) else progress(b)
        if (!syncing) HistoryFillUi.askOnce(this) { runOnUiThread { if (!isFinishing) render() } }
        askHealthOnce()
    }

    // ---------------------------------------------------------------- calendar

    private fun calendar(b: GymPlan.Built) {
        GymSettings.setupCard(this, ui, col)
        if (!SecureKey.hasHevy(this)) {
            val c = ui.card(col)
            ui.text(c, "Add your Hevy key in Settings", 15f, GymColors.WARN, bold = true)
            ui.text(c, "The calendar works from intervals.icu. Logged sessions, targets and the progress page need the key.", 13f, GymColors.DIM, top = 2)
            ui.button(c, "Open Settings") { startActivity(Intent(this, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_OPEN, "gym")) }
        }
        if (!b.converted && b.items.any { GymPlan.isGym(it) && it.status == WorkoutStatus.PLANNED }) {
            val c = ui.card(col)
            ui.text(c, "Your gym events still have the old names", 15f, GymColors.WARN, bold = true)
            ui.text(c, "The calendar below is the plan. Convert your intervals.icu events once: you see every change before anything is written.", 13f, GymColors.DIM, top = 2)
            val say = TextView(this).apply { setTextColor(GymColors.GOOD); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); setPadding(0, ui.dp(4), 0, 0) }
            ui.button(c, "Convert intervals gym events…") { GymSetup.convert(ui) { m -> say.text = m } }
            c.addView(say)
        }
        for (s in GymCards.suggestions(this, b)) GymCards.suggestionCard(ui, col, b, s) { render() }
        GymCards.feelCard(ui, col, b) { render() }
        GymCards.undoCard(ui, col) { render() }
        fixedCard()
        monthGrid(b)
        mixCard(b)
    }

    /** Short list of the app's latest writes to intervals.icu, with the way into the full list (and Undo). */
    private fun fixedCard() {
        val c = ui.card(col)
        val all = FixLog.newestFirst(this)
        ui.label(c, "Fixed by Training Today", "Every change the app made in intervals.icu: gym fixes, pairings, load copies, run ratings, plan changes. Each one can be undone from the full list.", "${all.size}")
        if (all.isEmpty()) ui.text(c, "Nothing yet", 13f, GymColors.FAINT, top = 4)
        else all.take(3).forEach { ui.text(c, FixLog.line(it), 12f, GymColors.DIM, top = 3) }
        ui.button(c, "See all · Undo…") { FixedActivity.open(this) }
    }

    private fun monthGrid(b: GymPlan.Built) {
        val c = ui.card(col)
        val nav = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fun arrow(t: String, desc: String, by: Long) = TextView(this).apply {
            text = t; textSize = 24f; setTextColor(GymColors.TEXT); contentDescription = desc; setPadding(ui.dp(10), 0, ui.dp(10), 0)
            setOnClickListener { month = month.plusMonths(by); render() }
        }
        nav.addView(arrow("‹", "Previous month", -1))
        nav.addView(TextView(this).apply { text = month.format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.getDefault())); textSize = 17f; setTextColor(GymColors.TEXT); gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        nav.addView(arrow("›", "Next month", 1))
        c.addView(nav)
        val legend = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(6), 0, ui.dp(6)) }
        for (l in Gym.Lift.entries) legend.addView(TextView(this).apply {
            text = "● ${l.suffix}"; setTextColor(GymColors.lift(l)); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f); setPadding(0, 0, ui.dp(10), 0)
        })
        legend.addView(TextView(this).apply { text = "● Iso"; setTextColor(0xFF6FA8A0.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f); setPadding(0, 0, ui.dp(10), 0) })
        legend.addView(TextView(this).apply { text = "✓ done"; setTextColor(GymColors.GOOD); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f) })
        c.addView(legend)
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (dow in DayOfWeek.entries) head.addView(TextView(this).apply {
            text = dow.getDisplayName(TextStyle.SHORT, Locale.getDefault()); setTextColor(GymColors.FAINT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f); gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        c.addView(head)
        var d = month.atDay(1).with(java.time.temporal.TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val last = month.atEndOfMonth()
        while (!d.isAfter(last)) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(2), 0, 0) }
            repeat(7) {
                row.addView(cell(b, d), LinearLayout.LayoutParams(0, ui.dp(68), 1f).apply { marginStart = ui.dp(1); marginEnd = ui.dp(1) })
                d = d.plusDays(1)
            }
            c.addView(row)
        }
        ui.text(c, "Tap a day: logged days show how the session went, other days the plan with Move and Swap.", 11.5f, GymColors.FAINT, top = 6)
    }

    private fun cell(b: GymPlan.Built, day: LocalDate): TextView {
        val inMonth = YearMonth.from(day) == month
        val s = b.session(day)
        val run = b.byDate[day]?.run
        val done = GymStore.isDone(this, day) || b.logged.contains(day) || b.doneGym(day) != null
        val fill = when (s?.kind) {
            Gym.Kind.COMPOUND -> (GymColors.lift(s?.lift) and 0x00FFFFFF) or 0x66000000
            Gym.Kind.ISO -> 0x4D4E8A82
            else -> 0xFF1B1F28.toInt()
        }
        return TextView(this).apply {
            val gymTxt = (if (s == null) "—" else Gym.sessionLabel(s)) + if (done) " ✓" else ""
            text = "${day.dayOfMonth}\n🏃${run?.label ?: "—"}\n$gymTxt"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f); gravity = Gravity.CENTER
            setTextColor(if (inMonth) GymColors.TEXT else GymColors.FAINT); alpha = if (inMonth) 1f else 0.45f
            setLineSpacing(0f, 1.05f); maxLines = 3
            background = GradientDrawable().apply {
                setColor(fill); cornerRadius = ui.dp(8).toFloat()
                if (day == b.today) setStroke(ui.dp(2), GymColors.LINK) else if (done) setStroke(ui.dp(1), GymColors.GOOD)
            }
            setOnClickListener { GymDetailActivity.open(this@GymActivity, day) }
            tag = "day:$day"
        }
    }

    private fun mixCard(b: GymPlan.Built) {
        val c = ui.card(col)
        val from = b.today.minusDays(91); val to = b.today.plusDays(91)
        val sess = b.sessions.values.filter { !it.date.isBefore(from) && !it.date.isAfter(to) }
        val counts = sess.filter { it.kind == Gym.Kind.COMPOUND }.groupingBy { it.lift!! }.eachCount()
        val total = counts.values.sum()
        ui.label(c, "6-month mix · compound lifts", "Three months back and three months ahead. The plan keeps the mix near squat 50%, deadlift 25%, shoulder press 15%, bench 10%: each new compound day goes to the lift furthest behind its share.")
        for (l in Gym.Lift.entries) {
            val n = counts[l] ?: 0
            val pct = if (total == 0) 0 else (n * 100.0 / total).roundToInt()
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(8), 0, 0) }
            r.addView(TextView(this).apply { text = l.label; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) }, LinearLayout.LayoutParams(ui.dp(96), ViewGroup.LayoutParams.WRAP_CONTENT))
            val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setBackgroundColor(GymColors.TRACK) }
            val f = (pct / 100f).coerceIn(0.01f, 0.99f)
            bar.addView(View(this).apply { setBackgroundColor(GymColors.lift(l)) }, LinearLayout.LayoutParams(0, ui.dp(8), f))
            bar.addView(View(this), LinearLayout.LayoutParams(0, ui.dp(8), 1f - f))
            r.addView(bar, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(TextView(this).apply { text = "$n · $pct% (${(l.share * 100).roundToInt()}%)"; setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); gravity = Gravity.END },
                LinearLayout.LayoutParams(ui.dp(92), ViewGroup.LayoutParams.WRAP_CONTENT))
            c.addView(r)
        }
        ui.text(c, Gym.streakText(GymCards.thisWeekCount(b), Gym.streakWeeks(GymPlan.doneDates(b), b.today)), 13f, GymColors.GOOD, top = 10)
    }

    // ---------------------------------------------------------------- progress

    private fun progress(b: GymPlan.Built) {
        val bw = GymPlan.bodyweightLb(this)
        val head = ui.card(col)
        ui.label(head, "Progress", "Estimated 1RM from your logged work sets (RPE-adjusted when an RPE is logged, 10 reps or fewer). Standards are multiples of your bodyweight (from intervals.icu wellness, 183 lb if unknown). \"Every session clears\" adds a step each time a lift comes up; \"one repeat a month\" repeats one session a month.")
        ui.text(head, "Bodyweight ${Gym.n1(Math.rint(bw))} lb" + if (b.targets.fromHevy) "" else " · no Hevy data yet, showing reference numbers", 13f, GymColors.DIM, top = 4)
        val horizon = b.today.plusDays(182)
        val monthFmt = DateTimeFormatter.ofPattern("MMM yyyy", Locale.getDefault())
        for (l in Gym.Lift.entries) {
            val e = b.targets.e1rm.getValue(l)
            val st = b.targets.tm.getValue(l)
            val work = Gym.round5(st.tm * 0.8)
            val planned = b.sessions.values.count { it.kind == Gym.Kind.COMPOUND && it.lift == l && !it.date.isBefore(b.today) && !it.date.isAfter(horizon) }
            val perMonth = if (planned > 0) planned / 6.0 else l.share * 20 / 6.0
            val c = ui.card(col)
            val std = Gym.standardsLb(l, bw)
            ui.label(c, l.label, null, Gym.levelOf(e, l, bw), GymColors.GOOD)
            val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, ui.dp(4), 0, 0) }
            top.addView(TextView(this).apply { text = "${Gym.n1(Math.rint(e))} lb"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f); setTextColor(GymColors.TEXT) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            top.addView(TextView(this).apply { text = "${String.format(Locale.US, "%.2f", e / bw)}× bodyweight"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); setTextColor(GymColors.DIM); gravity = Gravity.END })
            c.addView(top)
            ui.text(c, "estimated 1RM · working weight about ${Gym.n1(work)} lb · training max ${Gym.n1(st.tm)} lb · best ${Gym.n1(Math.rint(st.best))} lb", 12f, GymColors.FAINT)
            ui.addView(c, StandardsView(this, e, std.first, std.second, std.third), top = 8)
            val nm = Gym.nextMilestone(e, l, bw)
            if (nm == null) ui.text(c, "Past the Advanced standard.", 13f, GymColors.GOOD, top = 4)
            else {
                val clear = Gym.monthsTo(l, e, work, perMonth, false, nm.second)
                val rep = Gym.monthsTo(l, e, work, perMonth, true, nm.second)
                fun at(m: Int?) = m?.let { b.today.plusMonths(it.toLong()).format(monthFmt) } ?: "beyond 3 years"
                ui.text(c, "Next: ${nm.first} at ${Gym.n1(Math.rint(nm.second))} lb (${Gym.n1(Math.rint(nm.second - e))} lb to go)", 14f, GymColors.TEXT, top = 4)
                ui.text(c, "${at(clear)} if every session clears · ${at(rep)} with one repeat a month · ${Gym.n1(Math.rint(perMonth * 10) / 10)} sessions a month", 12.5f, GymColors.DIM, top = 2)
            }
            val months = 6
            val p1 = Gym.path(l, e, work, perMonth, false, months)
            val p2 = Gym.path(l, e, work, perMonth, true, months)
            val labels = (0..months).map { b.today.plusMonths(it.toLong()).month.getDisplayName(TextStyle.SHORT, Locale.getDefault()) }
            ui.addView(c, PathChartView(this, labels, listOf(PathSeries("every session clears", GymColors.GOOD, p1.map { it.working }), PathSeries("one repeat a month", GymColors.WARN, p2.map { it.working }))), top = 8)
            val lg = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            lg.addView(TextView(this).apply { text = "● every session clears  ${Gym.n1(p1.last().working)} lb"; setTextColor(GymColors.GOOD); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); setPadding(0, 0, ui.dp(12), 0) })
            lg.addView(TextView(this).apply { text = "● one repeat a month  ${Gym.n1(p2.last().working)} lb"; setTextColor(GymColors.WARN); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f) })
            c.addView(lg)
            ui.text(c, "${l.label} comes up about $planned times in the next 6 months (working weight shown at the end of the period).", 11.5f, GymColors.FAINT, top = 2)
        }
    }
}
