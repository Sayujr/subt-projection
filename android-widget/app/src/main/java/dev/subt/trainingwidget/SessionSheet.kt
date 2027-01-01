package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * The details sheet of a planned session (opened by tapping it on Today or on the Plan tab): name, time, duration, distance, load and
 * the targets when the plan has them. Inside it: [SessionFlow]'s Switch Isometric / Compound, Add a double and Shorten, and "Remove from
 * intervals.icu", the existing [DayRemove] flow (each asked first, with Undo).
 */
object SessionSheet {
    private const val TEXT = 0xFFF2F4F8.toInt()
    private const val DIM = 0xFF9AA3B2.toInt()
    private const val FAINT = 0xFF6B7386.toInt()
    private const val BAD = 0xFFFF7A7A.toInt()
    private const val ACCENT = 0xFF4EA1FF.toInt()
    private const val PANEL = 0xFF1B202B.toInt()

    /** One label / value line of the sheet. */
    class Line(val label: String, val value: String)

    /** "07:00" from an event's start_date_local ("2026-11-26T07:00:00"); null when it has no time of day (midnight counts as none). */
    fun timeOf(startLocal: String?): String? {
        val t = startLocal?.substringAfter('T', "")?.take(5).orEmpty()
        return t.takeIf { it.length == 5 && it[2] == ':' && it != "00:00" }
    }

    /** The lines to show for [w]; only what the plan has. */
    fun lines(w: Workout): List<Line> {
        val out = ArrayList<Line>()
        out += Line("Day", w.date.ifBlank { "–" })
        out += Line("Time", timeOf(w.startLocal) ?: "No time set")
        if (w.seconds > 0) out += Line("Duration", Fmt.durSec(w.seconds))
        val dist = (w.plannedDistanceM ?: w.distanceM).takeIf { it > 0 }
        if (dist != null) out += Line("Distance", Fmt.dist(dist))
        if (w.load > 0) out += Line("Load", w.load.toString())
        return out
    }

    fun show(a: Activity, w: Workout, onChange: () -> Unit) {
        val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).roundToInt()
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(18), dp(18), dp(14)) }
        col.addView(TextView(a).apply {
            text = w.name; setTextColor(TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.TITLE)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        for (l in lines(w)) {
            val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, 0) }
            r.addView(TextView(a).apply { text = l.label; setTextColor(DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY) },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            r.addView(TextView(a).apply { text = l.value; setTextColor(TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY); gravity = Gravity.END })
            col.addView(r)
        }
        w.steps?.takeIf { it.isNotBlank() }?.let { steps ->
            col.addView(TextView(a).apply {
                text = "TARGETS"; setTextColor(DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.LABEL); letterSpacing = 0.08f; setPadding(0, dp(16), 0, dp(2))
            })
            col.addView(TextView(a).apply {
                text = steps; setTextColor(TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.BODY_S); setLineSpacing(dp(2).toFloat(), 1f)
            })
        }
        RunStore.expected(a, w)?.let { runCatching { ExpDistUi.block(a, col, it) }.onFailure { e -> DebugLog.error("expected distance block", e) } }
        lateinit var dialog: AlertDialog
        fun button(t: String, color: Int, onClick: () -> Unit) = TextView(a).apply {
            text = t; gravity = Gravity.CENTER; setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.HEAD)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(color)
            background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(Color.TRANSPARENT); setStroke(dp(1), color) }
            setPadding(dp(12), dp(11), dp(12), dp(11))
            setOnClickListener { onClick() }
        }
        // Switch Isometric / Compound, Add a double, Shorten: each asks first, writes to intervals.icu and offers Undo (see SessionFlow)
        val actions = ArrayList<Triple<String, String?, () -> Unit>>()
        val wDate = runCatching { java.time.LocalDate.parse(w.date) }.getOrNull()
        SessionFlow.gymSwitchToCompound(w)?.let { toCompound ->
            // estimate from the event's own planned load: compound is double the isometric load, back is half
            val old = LoadImpact.loadOf(w)
            val imp = if (wDate != null && old != null) LoadImpactUi.line(a, LoadImpact.add(wDate, if (toCompound) old else -old / 2, "WeightTraining", true)) else null
            actions += Triple(if (toCompound) "Switch to Compound" else "Switch to Isometric", imp) { SessionFlow.switchGym(a, w, onChange) }
        }
        if (SessionFlow.canDouble(a, w)) {
            val imp = wDate?.let { d ->
                val mins = Swaps.doubleMinutes(SwapFlow.slots(a), d)
                LoadImpactUi.line(a, LoadImpact.add(d, LoadImpact.easyRunLoad(LoadImpactUi.snapshot(a), mins), "Run", true))
            }
            actions += Triple("Add a double", imp) { SessionFlow.addDouble(a, w, onChange) }
        }
        if (SessionFlow.canShorten(w)) actions += Triple("Shorten", null as String?) { SessionFlow.shorten(a, w, onChange) }
        for ((i, act) in actions.withIndex()) {
            col.addView(button(act.first, ACCENT) { dialog.dismiss(); act.third() },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(if (i == 0) 16 else 8) })
            act.second?.let { l -> col.addView(TextView(a).apply { text = l; setTextColor(DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.SMALL); gravity = Gravity.CENTER; setPadding(0, dp(3), 0, 0) }) }
        }
        if (actions.isNotEmpty()) col.addView(TextView(a).apply {
            text = "Each one asks first and has Undo."; setTextColor(FAINT); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.SMALL); setPadding(0, dp(6), 0, 0)
        })
        if (DayRemove.removable(w)) {
            col.addView(button("Remove from intervals.icu", BAD) { dialog.dismiss(); DayRemove.ask(a, w, onChange) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(16) })
            LoadImpactUi.line(a, LoadImpact.skip(w))?.let { l -> col.addView(TextView(a).apply { text = l; setTextColor(DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.SMALL); gravity = Gravity.CENTER; setPadding(0, dp(3), 0, 0) }) }
            col.addView(TextView(a).apply {
                text = "Asked first; Undo puts it back."; setTextColor(FAINT); setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.SMALL); setPadding(0, dp(6), 0, 0)
            })
        }
        dialog = AlertDialog.Builder(a).setView(ScrollView(a).apply { isVerticalScrollBarEnabled = false; addView(col); setBackgroundColor(PANEL) }).create()
        dialog.window?.setBackgroundDrawable(GradientDrawable().apply { setColor(PANEL); cornerRadii = floatArrayOf(dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat(), dp(16).toFloat(), 0f, 0f, 0f, 0f) })
        dialog.show()
        // anchored to the bottom like a sheet, full width
        dialog.window?.apply { setGravity(Gravity.BOTTOM); setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT) }
    }
}
