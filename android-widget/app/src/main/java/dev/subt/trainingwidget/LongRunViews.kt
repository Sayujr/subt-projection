package dev.subt.trainingwidget

import android.app.Activity
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The long-run parts of the workout page, all extras above / beside the existing sections (which don't change):
 *  A · the report card (6 rows against the usual, then "Next long run") and B · its 6-tile strip, on runs of 90 min or more;
 *  the after-run prompt (carbs, stomach, RPE) after runs of 75 min or more, TTs and races while carbs are empty, and a small
 *  "Add RPE" / "Add carbs" on every other run whose field is empty in intervals.icu;
 *  C · first 20% vs last 20%, power-matched on flat stretches, on runs of 90 min or more (rows without their stream are hidden).
 */
object LongRunViews {
    private val boxesC = HashMap<String, WeakReference<LinearLayout>>()
    private val inFlight = HashSet<String>()

    /** At the top of the workout page, under the title. */
    fun top(a: Activity, col: LinearLayout, raw: JSONObject) {
        val act = raw.optJSONObject("a") ?: return
        val r = LongRunStore.rowOf(act)
        if (!LongRunMath.isRunType(r.type) || r.id.isBlank()) return
        runCatching { LongRunStore.mergeRuns(a, listOf(r)) }
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        col.addView(box)
        fillTop(a, box, r)
        if (r.isLong && LongRunStore.metricsFor(a, r.id) == null) fetch(a, r) {
            fillTop(a, box, r)
            boxesC[r.id]?.get()?.let { fillC(a, it, r) }
        }
    }

    /** Section C, placed by the workout page. */
    fun earlyLate(a: Activity, col: LinearLayout, raw: JSONObject) {
        val act = raw.optJSONObject("a") ?: return
        val r = LongRunStore.rowOf(act)
        if (!r.isLong) return
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        col.addView(box)
        boxesC[r.id] = WeakReference(box)
        fillC(a, box, r)
    }

    /** Reads the run's streams once (and the recent runs for the usual), then redraws. */
    private fun fetch(a: Activity, r: LongRunStore.RunRow, done: () -> Unit) {
        val creds = Prefs.credentials(a) ?: return
        synchronized(inFlight) { if (!inFlight.add(r.id)) return }
        val app = a.applicationContext
        Thread {
            val kg = LongRunStore.weight(app)
            runCatching { LongRunStore.compute(app, creds, r.id, kg) }.onFailure { DebugLog.error("long run ${r.id} streams", it) }
            if (LongRunStore.runsAgeMs(app) > 6 * 3600_000L) runCatching { LongRunStore.refreshRuns(app, creds) }.onFailure { DebugLog.error("long runs list", it) }
            runCatching { LongRunStore.backfill(app, creds, kg, max = 4) }
            synchronized(inFlight) { inFlight.remove(r.id) }
            a.runOnUiThread { if (!a.isFinishing) done() }
        }.start()
    }

    private fun busy(id: String) = synchronized(inFlight) { id in inFlight }

    private fun fillTop(a: Activity, box: LinearLayout, r0: LongRunStore.RunRow) {
        box.removeAllViews()
        // the cached row may have the RPE / carbs just written from this page
        val r = LongRunStore.runs(a).firstOrNull { it.id == r0.id } ?: r0
        if (r.isLong) report(a, box, r)
        logCard(a, box, r)
    }

    private fun report(a: Activity, box: LinearLayout, r: LongRunStore.RunRow) {
        val cur = LongRunStore.valsOf(a, r)
        val past = LongRunStore.pastLong(a, r.date, r.id).map { LongRunStore.valsOf(a, it) }
        val aim = LongRunStore.aimBefore(a, r.date, r.id)
        val rows = LongRunMath.reportRows(cur, past, aim)

        val head = LrUi.card(box)
        LrUi.text(head, "Long-run report", Ui.LEAD, LrUi.TEXT, bold = true)
        val word = LongRunMath.dayWord(rows)
        val sc = when (word) { "durable day" -> LrUi.GOOD; "mixed day" -> LrUi.WARN; "tough day" -> LrUi.BAD; else -> LrUi.DIM }
        LrUi.text(head, LongRunMath.summary(rows), Ui.BODY, sc, top = 4)
        if (busy(r.id)) LrUi.text(head, "Reading this run's streams from intervals.icu…", Ui.SMALL, LrUi.FAINT, top = 4)

        val c = LrUi.card(box)
        rows.forEachIndexed { i, row ->
            val line = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, LrUi.dp(a, 9), 0, LrUi.dp(a, 9)) }
            line.addView(TextView(a).apply { text = row.label; setTextColor(LrUi.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f))
            line.addView(TextView(a).apply { text = row.value; setTextColor(LrUi.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.HEAD); typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            line.addView(TextView(a).apply { text = row.note; setTextColor(if (row.missing) LrUi.BLUE else LrUi.toneColor(row.tone)); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY_S) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            line.setOnClickListener { openRow(a, row, r) }
            c.addView(line)
            if (i < rows.size - 1) c.addView(View(a).apply { setBackgroundColor(0xFF2C3240.toInt()) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
        }

        val n = LrUi.card(box)
        LrUi.text(n, "Next long run", Ui.LEAD, LrUi.TEXT, bold = true)
        val nextG = LongRunMath.nextGph(cur.gph, cur.stomach)
        LongRunMath.tips(rows, cur, nextG).forEachIndexed { i, t -> LrUi.text(n, "• $t", Ui.BODY, if (t.startsWith("Tap")) LrUi.DIM else LrUi.TEXT, top = if (i == 0) 6 else 4) }

        // B · the compact strip
        val s = LrUi.card(box)
        LrUi.text(s, "At a glance", Ui.SMALL, LrUi.DIM)
        val strip = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        rows.forEach { row ->
            val t = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(LrUi.INNER); setPadding(LrUi.dp(a, 7), LrUi.dp(a, 7), LrUi.dp(a, 4), LrUi.dp(a, 9)) }
            t.addView(TextView(a).apply { text = row.short; setTextColor(LrUi.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.XS) })
            t.addView(TextView(a).apply {
                text = shortValue(row); setTextColor(if (row.missing) LrUi.FAINT else LrUi.toneColor(row.tone)); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.HEAD)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL); maxLines = 1
            })
            t.setOnClickListener { openRow(a, row, r) }
            strip.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = LrUi.dp(a, 4) })
        }
        s.addView(strip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = LrUi.dp(a, 6) })
        LrUi.text(s, "Tap any tile → full trend", Ui.SMALL, LrUi.FAINT, top = 6)
    }

    fun shortValue(row: LongRunMath.Row): String = when (row.id) {
        "duty" -> row.value.removeSuffix(" pts")
        "carbs" -> row.value.removeSuffix(" g/h")
        "stomach" -> row.value.substringBefore(" /")
        else -> row.value
    }

    private fun openRow(a: Activity, row: LongRunMath.Row, r: LongRunStore.RunRow) {
        if (row.missing) LongRunActivity.open(a, LongRunActivity.PAGE_LOG, r.id) else LongRunActivity.open(a, row.page, r.id)
    }

    /**
     * The prompt or the small "Add RPE" / "Add carbs" row, when intervals.icu has the field empty. Gone for good once it was saved or
     * skipped for this run ([CardLines.RUN_LOG]); the values still show in the long-run report.
     */
    private fun logCard(a: Activity, box: LinearLayout, r: LongRunStore.RunRow) {
        if (LongRunStore.skipped(a, r.id) || CardLines.answered(a, CardLines.RUN_LOG, r.id)) return
        val done = { CardLines.setAnswered(a, CardLines.RUN_LOG, r.id); fillTop(a, box, r) }
        val needCarbs = r.carbs == null
        val needRpe = r.rpe == null
        val auto = r.carbsPrompt && needCarbs && !LongRunStore.skipped(a, r.id)
        if (auto) {
            val c = LrUi.card(box)
            LrForm.build(a, c, r, askCarbs = true, askStomach = true, askRpe = needRpe) { done() }
            return
        }
        // stomach score for a prompted run whose carbs came from elsewhere (the watch, intervals.icu)
        val wantStomach = r.carbsPrompt && LongRunStore.stomach(a, r.id) == null && !LongRunStore.skipped(a, r.id)
        if (!needCarbs && !needRpe && !wantStomach) return
        val c = LrUi.card(box)
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        fun expand(carbs: Boolean, stomach: Boolean, rpe: Boolean) {
            c.removeAllViews()
            LrForm.build(a, c, r, askCarbs = carbs, askStomach = stomach, askRpe = rpe) { done() }
        }
        if (needRpe) LrUi.addChip(row, LrUi.chip(a, "Add RPE", false) { expand(false, false, true) })
        if (needCarbs) LrUi.addChip(row, LrUi.chip(a, "Add carbs", false) { expand(true, r.carbsPrompt, false) })
        if (!needCarbs && wantStomach) LrUi.addChip(row, LrUi.chip(a, "Add stomach score", false) { expand(false, true, false) })
        c.addView(row)
        LrUi.text(c, "Empty in intervals.icu. Saved there only while it stays empty, with Undo.", Ui.SMALL, LrUi.FAINT, top = 6)
    }

    // ---------------------------------------------------------------- C · early vs late

    private fun fillC(a: Activity, box: LinearLayout, r: LongRunStore.RunRow) {
        box.removeAllViews()
        val m = LongRunStore.metricsFor(a, r.id)
        if (m == null) {
            if (busy(r.id)) LrUi.text(LrUi.card(box), "Same run, fresh vs tired: reading streams…", Ui.BODY_S, LrUi.FAINT)
            return
        }
        val el = LongRunStore.earlyLateOf(m)
        data class L(val label: String, val c: LongRunMath.Cmp, val f: (Double) -> String)
        val lines = listOfNotNull(
            el.powerAtHr?.let { L("Power @ ${el.hrRef?.roundToInt() ?: "–"} bpm", it) { v -> "${v.roundToInt()} W" } },
            el.duty?.let { L("Duty factor", it) { v -> String.format(Locale.US, "%.1f%%", v) } },
            el.gct?.let { L("GCT", it) { v -> "${v.roundToInt()} ms" } },
            el.cadence?.let { L("Cadence", it) { v -> "${v.roundToInt()}" } },
            el.effectiveness?.let { L("Effectiveness", it) { v -> String.format(Locale.US, "%.2f", v) } },
            el.formRatio?.let { L("Form power ratio", it) { v -> "${v.roundToInt()}%" } },
            el.air?.let { L("Air power", it) { v -> String.format(Locale.US, "%.1f%%", v) } },
        )
        if (lines.isEmpty()) return
        val c = LrUi.card(box)
        val hdr = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
        hdr.addView(TextView(a).apply { text = "Same run, fresh vs tired"; setTextColor(LrUi.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.LEAD); typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f))
        c.addView(hdr)
        val cols = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, LrUi.dp(a, 6), 0, 0) }
        cols.addView(View(a), LinearLayout.LayoutParams(0, 1, 2f))
        cols.addView(TextView(a).apply { text = "first"; setTextColor(LrUi.BLUE); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY_S) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        cols.addView(TextView(a).apply { text = "last"; setTextColor(LrUi.WARN); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY_S) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        c.addView(cols)
        for (l in lines) {
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, LrUi.dp(a, 8), 0, 0) }
            row.addView(TextView(a).apply { text = l.label; setTextColor(LrUi.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f))
            listOf(l.c.first, l.c.last).forEach { v ->
                row.addView(TextView(a).apply { text = l.f(v); setTextColor(LrUi.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY); typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            c.addView(row)
            LrUi.heldBar(c, LongRunMath.held(l.c))
        }
        val f = LrUi.card(box)
        val st = LongRunStore.stomach(a, r.id)
        val top = listOfNotNull(r.gph?.let { "Fuel ${it.roundToInt()} g/h" }, st?.let { "Stomach $it" }, r.rpe?.let { "RPE $it" }).joinToString(" · ")
        if (top.isNotEmpty()) LrUi.text(f, top, Ui.HEAD, LrUi.TEXT, bold = true)
        LrUi.text(f, "Bars = how well each held from the first to the last 20% (full = no change)", Ui.BODY_S, LrUi.DIM, top = if (top.isNotEmpty()) 6 else 0)
        LrUi.text(f, "Power @ HR at the same heart rate; the rest power-matched (±5%). Flat stretches only.", Ui.SMALL, LrUi.FAINT, top = 4)
    }
}
