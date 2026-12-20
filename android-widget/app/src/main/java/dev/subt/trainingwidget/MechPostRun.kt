package dev.subt.trainingwidget

import android.app.Activity
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.time.LocalDate
import kotlin.math.roundToInt

/**
 * The post-run form card: where one run ranks among your runs of the 90 days before it, metric by metric, at the same power.
 * Shown on the Mechanics page and, when the run is already in the Mechanics cache, on the workout page (nothing is downloaded there).
 */
object MechPostRun {
    /** One bar: label, the run's value as text, its rank 0 (worst) to 1 (best). */
    class Item(val label: String, val value: String, val rank: Double)

    /** The run's items (pure). Each needs 6+ runs with the metric in the 90 days before. */
    fun items(r: MechMath.Run, all: List<MechMath.Run>, p0: Double): List<Item> {
        val day = r.day ?: return emptyList()
        val base = MechMath.between(all, day.minusDays(MechMath.BASE_DAYS), day.plusDays(1), r.treadmill)
        val out = ArrayList<Item>()
        fun add(label: String, f: (MechMath.Run) -> Double?, hb: Boolean, fmt: (Double) -> String) {
            val v = f(r) ?: return
            val pool = base.mapNotNull(f)
            if (pool.size < MechMath.MIN_RUNS) return
            out += Item(label, fmt(v), MechMath.percentile(v, pool, hb))
        }
        add("Stiffness", { it.at(MechMath.M.LSS, p0) }, true) { MechMath.fmt1(it) }
        add("Form power ratio", { it.fpr(p0) }, false) { "${MechMath.fmt1(it)}%" }
        add("Impact", { it.at(MechMath.M.ILR, p0) }, false) { MechMath.fmt0(it) }
        add("Ground time", { it.at(MechMath.M.GCT, p0) }, false) { "${MechMath.fmt0(it)} ms" }
        add("Cadence", { it.at(MechMath.M.CAD, p0) }, true) { MechMath.fmt0(it) }
        add("Duty factor drift", { it.dfDrift() }, false) { "${MechMath.signed1(it)} pts" }
        if (r.isLong) add("Slip point", { x -> if (x.isLong && x.gctMin.size >= 60) (x.slipMin ?: x.gctMin.size).toDouble() else null }, true) { "${it.roundToInt()} min" }
        return out
    }

    /** "Best: stiffness (top 12%) · Watch: ground time". */
    fun summary(items: List<Item>): String? {
        if (items.isEmpty()) return null
        val best = items.maxByOrNull { it.rank }!!
        val watch = items.filter { it.rank < 0.35 }.minByOrNull { it.rank }
        return "Best: ${best.label.lowercase()} (top ${((1 - best.rank) * 100).roundToInt().coerceAtLeast(1)}%)" + (watch?.let { " · Watch: ${it.label.lowercase()}" } ?: "")
    }

    private fun color(rank: Double) = when { rank >= 0.6 -> GymColors.GOOD; rank >= 0.35 -> GymColors.LINK; else -> GymColors.WARN }

    /** Adds the bars for [r] to [c]. */
    fun fill(a: Activity, c: LinearLayout, r: MechMath.Run, all: List<MechMath.Run>, p0: Double) {
        val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).roundToInt()
        val items = items(r, all, p0)
        if (items.isEmpty()) {
            c.addView(TextView(a).apply { text = "Needs Stryd data: too few runs to rank this one."; setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); setPadding(0, dp(6), 0, 0) })
            return
        }
        for (item in items) {
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0); gravity = android.view.Gravity.CENTER_VERTICAL }
            row.addView(TextView(a).apply { text = item.label; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f))
            row.addView(TextView(a).apply { text = item.value; setTextColor(GymColors.TEXT); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f))
            row.addView(MechBar(a, item.rank, color(item.rank)), LinearLayout.LayoutParams(0, dp(16), 1.1f))
            c.addView(row)
        }
        summary(items)?.let { s -> c.addView(TextView(a).apply { text = s; setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f); setPadding(0, dp(8), 0, 0) }) }
    }

    /**
     * Workout page: when this run is in the Mechanics cache, adds a "Form vs your 90 days" block under the cadence row (read on a
     * background thread; nothing is fetched). Does nothing for runs without Stryd data.
     */
    fun row(a: Activity, parent: LinearLayout, activityId: String) {
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        parent.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val app = a.applicationContext
        Thread {
            val runs = runCatching { MechStore.load(app) }.getOrNull()?.runs ?: return@Thread
            val r = runs.firstOrNull { it.id == activityId && it.hasStryd } ?: return@Thread
            val today = LocalDate.now()
            val p0 = MechMath.refPower(MechMath.between(runs, today.minusDays(MechMath.BASE_DAYS), today.plusDays(1)).filter { it.hasStryd }) ?: return@Thread
            a.runOnUiThread {
                if (a.isFinishing) return@runOnUiThread
                val d = a.resources.displayMetrics.density
                box.addView(TextView(a).apply {
                    text = "FORM VS YOUR 90 DAYS · MECHANICS ›"; letterSpacing = 0.06f; setTextColor(GymColors.DIM); setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    setPadding(0, (12 * d).roundToInt(), 0, 0)
                    setOnClickListener { MechanicsActivity.open(a) }
                })
                fill(a, box, r, runs, p0)
            }
        }.start()
    }
}
