package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The Plan tab: this week day by day, the saved Mileage build, What if, and the latest changes the app made to intervals.icu.
 * Everything is read from what the app already has (snapshot, saved Build setup, change logs); the full screens open from the buttons.
 * [openBuild] / [openWhatIf] switch to the existing Build page and What-if pages; [redraw] redraws this tab.
 */
class PlanUi(
    private val a: Activity,
    private val redraw: () -> Unit,
    private val openBuild: () -> Unit,
    private val openWhatIf: (Int) -> Unit,
) {
    private val d = a.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).roundToInt()

    private val TEXT = 0xFFF2F4F8.toInt()
    private val DIM = 0xFF9AA3B2.toInt()
    private val FAINT = 0xFF6B7386.toInt()
    private val GOOD = 0xFF3DD68C.toInt()
    private val BLUE = 0xFF4EA1FF.toInt()
    private val TILE = 0xFF222733.toInt()
    private val LINE = 0xFF2A3040.toInt()

    private fun tv(parent: ViewGroup, t: CharSequence, sp: Float = Ui.BODY, color: Int = TEXT, bold: Boolean = false, top: Int = 0): TextView {
        val v = TextView(a).apply {
            text = t; setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(color)
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(top), 0, 0)
        }
        parent.addView(v); return v
    }

    private fun card(parent: LinearLayout): LinearLayout {
        val c = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundResource(R.drawable.tile_bg); setPadding(dp(14), dp(12), dp(14), dp(14)) }
        parent.addView(c, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        return c
    }

    /** Card heading: the uppercase label on the left, an optional "Link ›" on the right. */
    private fun head(c: LinearLayout, label: String, link: String? = null, onLink: (() -> Unit)? = null) {
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        r.addView(TextView(a).apply {
            text = label.uppercase(Locale.getDefault()); setTextColor(DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.LABEL); letterSpacing = 0.08f
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (link != null) r.addView(TextView(a).apply {
            text = "$link ›"; setTextColor(BLUE); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.NOTE); setPadding(dp(12), dp(4), 0, dp(4))
            setOnClickListener { onLink?.invoke() }
        })
        c.addView(r)
    }

    private fun divider(c: LinearLayout) =
        c.addView(View(a).apply { setBackgroundColor(LINE) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))

    private fun tile(parent: LinearLayout, title: String, value: CharSequence, sub: String, subColor: Int = DIM) {
        val t = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(TILE); setPadding(dp(9), dp(7), dp(9), dp(7)) }
        tv(t, title, Ui.LABEL, DIM)
        tv(t, value, Ui.LEAD, TEXT, bold = true)
        tv(t, sub, Ui.LABEL, subColor)
        parent.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) })
    }

    private fun button(parent: LinearLayout, text: String, primary: Boolean, onClick: () -> Unit) {
        parent.addView(TextView(a).apply {
            this.text = text; setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY); gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(if (primary) 0xFF0B0D12.toInt() else TEXT)
            if (primary) setBackgroundColor(BLUE) else setBackgroundResource(R.drawable.chip_off)
            setPadding(dp(12), dp(11), dp(12), dp(11))
            setOnClickListener { onClick() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
    }

    // ---------------------------------------------------------------- page

    fun draw(col: LinearLayout) {
        val snap = Prefs.snapshot(a)
        if (snap == null) {
            tv(card(col), "Nothing loaded yet. Pull Today down to update first.", Ui.BODY_S, DIM)
        } else {
            runCatching { weekCard(col, snap) }.onFailure { tv(card(col), "Couldn't draw this week · try again", Ui.BODY_S, DIM).also { _ -> ErrText.log("plan week card", it) } }
        }
        runCatching { buildCard(col) }
        runCatching { whatIfCard(col) }
        runCatching { changesCard(col) }
    }

    // ---------------------------------------------------------------- this week

    /** Metres of this week's runs: done as run, the rest as planned or estimated. Null when a run has neither, or nothing is left to estimate. */
    private fun weekEstimate(snap: Snapshot): Double? {
        val runs = snap.week.filter { it.type.contains("Run", true) }; var sum = 0.0; var est = false
        for (r in runs) sum += r.distanceM.takeIf { it > 0 } ?: RunStore.expected(a, r)?.metres?.also { est = true } ?: return null
        return sum.takeIf { est }
    }

    private fun weekCard(col: LinearLayout, snap: Snapshot) {
        val w = PlanData.week(snap)
        val c = card(col)
        head(c, "This week · " + MileageBuild.dateText(w.monday) + "–" + MileageBuild.dateText(w.monday.plusDays(6)))
        val tiles = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        tile(tiles, "Load", "${w.loadDone} / ${w.loadPlan}", if (w.loadPlan > w.loadDone) "${w.loadPlan - w.loadDone} to go" else "plan reached")
        val doneMi = w.runDoneM / Fmt.M_PER_MI
        // intervals.icu gives no distance for time-based steps: then the whole week is the runs done plus the app's estimate of the rest
        val est = if (w.runPlanM > 0) null else weekEstimate(snap)
        tile(tiles, "Run", Ui.smallKm(Fmt.distMi(doneMi)), if (w.runPlanM > 0) "of ${Fmt.distMi(w.runPlanM / Fmt.M_PER_MI)}" else est?.let { "of ~${ExpDist.whole(it)}, estimated" } ?: "no planned distance")
        val f = w.sundayForm
        if (f != null) {
            val z = FormZone.of(f)
            tile(tiles, "Form Sun", FormCalc.fmt(f), z.label, z.color)
        } else tile(tiles, "Form Sun", "–", "not projected")
        c.addView(tiles, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        for (r in w.days) dayRow(c, r)
        if (w.days.any { PlanData.tappable(it) }) tv(c, "Tap a day for its details; removing a session is in there (with Undo).", Ui.SMALL, FAINT, top = 8)
    }

    private fun dayRow(c: LinearLayout, r: PlanData.DayRow) {
        divider(c)
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(9), 0, dp(9)) }
        val (mark, markColor) = when (r.mark) {
            PlanData.Mark.DONE -> "✓" to GOOD
            PlanData.Mark.TODAY -> "●" to BLUE
            PlanData.Mark.UPCOMING -> "○" to DIM
            PlanData.Mark.MISSED -> "○" to FAINT
            PlanData.Mark.REST -> "" to FAINT
        }
        row.addView(TextView(a).apply { text = mark; setTextColor(markColor); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY_S); gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(dp(20), ViewGroup.LayoutParams.WRAP_CONTENT))
        val day = r.date.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, Locale.ENGLISH)
        val dim = r.mark == PlanData.Mark.DONE || r.mark == PlanData.Mark.MISSED || r.mark == PlanData.Mark.REST
        row.addView(TextView(a).apply {
            text = day + " · " + r.names.ifBlank { "Rest" }
            setTextColor(if (dim) DIM else TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(4) })
        val tap = PlanData.tappable(r)
        row.addView(TextView(a).apply {
            text = PlanData.dayMeta(r) + if (tap) "  ›" else ""
            setTextColor(DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY_S); setPadding(dp(8), 0, 0, 0)
        })
        if (tap) row.setOnClickListener { openDay(r) }
        c.addView(row)
    }

    /** One session: its sheet; several: pick which first. */
    private fun openDay(r: PlanData.DayRow) {
        val onChange = { a.window?.decorView?.post { redraw() }; Unit }
        if (r.open.size == 1) { SessionSheet.show(a, r.open[0], onChange); return }
        AlertDialog.Builder(a).setTitle(r.date.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH))
            .setItems(r.open.map { it.name }.toTypedArray()) { _, i -> SessionSheet.show(a, r.open[i], onChange) }
            .setNegativeButton("Cancel", null).show()
    }

    // ---------------------------------------------------------------- mileage build

    private fun buildCard(col: LinearLayout) {
        val s = Prefs.buildSetup(a)
        val c = card(col)
        head(c, "Mileage build", "Open") { openBuild() }
        val target = if (s.growBy == MileageBuild.GrowBy.PCT) "+${MileageBuild.mi(s.targetPct)}% on your week now" else MileageBuild.miKm(s.targetMiles) + " a week"
        tv(c, "Target: $target", Ui.BODY, TEXT, bold = true, top = 6)
        val step = if (s.growBy == MileageBuild.GrowBy.PCT) "+${MileageBuild.mi(s.stepPct)}%" else "+${MileageBuild.miKm(s.stepMiles)}"
        val start = s.start?.let { MileageBuild.dateDow(it) } ?: "the Monday after this week"
        tv(c, "Steps of $step · ${s.holdWeeks} weeks each" + (if (s.lighter) " + a lighter week" else "") + " · starts $start", Ui.SMALL, DIM, top = 2)
        Prefs.buildPush(a)?.let { rec ->
            val when_ = java.time.Instant.ofEpochMilli(rec.at).atZone(ZoneId.systemDefault()).toLocalDate()
            tv(c, "Last push to intervals.icu: ${rec.stepLabel} · ${rec.items.size} session${if (rec.items.size == 1) "" else "s"} · ${MileageBuild.dateText(when_)}", Ui.SMALL, DIM, top = 4)
        }
        button(c, "Open the Build page", false) { openBuild() }
    }

    // ---------------------------------------------------------------- what if

    private fun whatIfCard(col: LinearLayout) {
        val rows = WhatIfUi.summaries(a, 3)
        val c = card(col)
        head(c, "What if", "All") { openWhatIf(1) }
        if (rows.isEmpty()) tv(c, "Projections of skipping or adding sessions, from your plan and intervals.icu's Fitness.", Ui.BODY_S, DIM, top = 6)
        for ((page, title, result) in rows) {
            divider(c)
            val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(9), 0, dp(9)) }
            r.addView(TextView(a).apply { text = title; setTextColor(TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY); maxLines = 1; ellipsize = TextUtils.TruncateAt.END },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(TextView(a).apply { text = "$result  ›"; setTextColor(DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY_S); setPadding(dp(8), 0, 0, 0) })
            r.setOnClickListener { openWhatIf(page) }
            c.addView(r)
        }
        button(c, "Open What if", false) { openWhatIf(1) }
    }

    // ---------------------------------------------------------------- changes to intervals.icu

    /** One entry of the change card: [at] orders them; [action] (Undo / Restore) runs on a background thread and returns the message to show. */
    class Change(val at: Long, val text: String, val action: String, val run: (() -> String)?)

    private fun dayMillis(day: String, hour: Int): Long =
        runCatching { LocalDate.parse(day).atTime(hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrDefault(0L)

    private fun changes(): List<Change> {
        val out = ArrayList<Change>()
        val app = a.applicationContext
        FixLog.newestFirst(a).filter { it.undoable && !it.pending && !IcuSets.owns(it) }.take(4).forEach { r ->
            out += Change(r.at, r.why.label + " · " + r.title.ifBlank { FixLog.describe(r) } + " · " + r.date, "Undo") {
                FixLog.undo(app, r); GymSync.refreshAsync(app); Refresh.now(app, replace = true); "Undone: ${r.title.ifBlank { r.why.label }}"
            }
        }
        // everything one tap wrote is one row with one Undo
        for (o in IcuSets.Owner.entries) IcuSets.groups(a, o).take(4).forEach { g ->
            val what = when (o) { IcuSets.Owner.SWAP -> "Swap"; IcuSets.Owner.PLAN -> "Plan ahead"; IcuSets.Owner.FITNESS -> "Fitness"; IcuSets.Owner.RACE -> "Race added"; IcuSets.Owner.TEST -> "Test day" }
            out += Change(g.at, "$what · ${g.label.ifBlank { "plan change" }} · ${g.day}", "Undo") {
                val u = IcuSets.undo(app, g); Refresh.now(app, replace = true)
                if (u.failed > 0) "${u.failed} couldn't be put back yet: try again" else u.text()
            }
        }
        SwapFlow.undoRecs(a).firstOrNull { it.set == null }?.let { u -> out += Change(dayMillis(u.day, 12), "Swap · ${u.label.ifBlank { "plan change" }} · ${u.day}", "Undo") { SwapFlow.undoOld(app) } }
        // a ride the 7pm bike check removed: Restore is only on its notice; the change log (FixLog, above) can still undo it
        DayRemove.last(a)?.let { l -> out += Change(l.at.takeIf { it > 0 } ?: dayMillis(l.date, 12), "Removed · ${l.name} · ${l.date}", "Undo") { DayRemove.restoreOld(app).also { Refresh.now(app, replace = true) } } }
        Prefs.buildPush(a)?.let { rec ->
            out += Change(rec.at, "Build push · ${rec.stepLabel} · ${rec.items.size} session${if (rec.items.size == 1) "" else "s"}", "Open") { openBuild(); "" }
        }
        return out.sortedByDescending { it.at }.take(4)
    }

    private fun changesCard(col: LinearLayout) {
        val c = card(col)
        head(c, "Changes to intervals.icu", "History") { FixedActivity.open(a) }
        val list = changes()
        if (list.isEmpty()) tv(c, "Nothing changed by the app yet.", Ui.BODY_S, DIM, top = 6)
        for (ch in list) {
            divider(c)
            val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(9), 0, dp(9)) }
            r.addView(TextView(a).apply { text = ch.text; setTextColor(TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY_S); maxLines = 2; ellipsize = TextUtils.TruncateAt.END },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(TextView(a).apply {
                text = ch.action; setTextColor(BLUE); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY); setPadding(dp(12), dp(4), 0, dp(4))
                setOnClickListener { runChange(ch) }
            })
            c.addView(r)
        }
    }

    private fun runChange(ch: Change) {
        val run = ch.run ?: return
        if (ch.action == "Open") { run(); return }
        Toast.makeText(a, "Working…", Toast.LENGTH_SHORT).show()
        Thread {
            val msg = runCatching { run() }.getOrElse { "Couldn't ${ch.action.lowercase(Locale.ROOT)}: ${ErrText.shown("PlanUi", it)}" }
            a.runOnUiThread {
                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                Toast.makeText(a, msg, Toast.LENGTH_LONG).show(); redraw()
            }
        }.start()
    }
}
