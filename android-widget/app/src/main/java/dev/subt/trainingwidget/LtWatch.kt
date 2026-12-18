package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.time.LocalDate
import java.time.temporal.IsoFields
import kotlin.math.roundToInt

/**
 * Watches whether LT1 and LT2 heart rates have moved. Once a week: the heart rate on steady stretches of the last 4 weeks' runs at
 * LT1 power (75–80% of CP, after the first 15 min) and at CP power (97–103% of CP, held 3 min), one median per week. When all 4 weeks
 * sit 3+ bpm off the same side of the current value (LT1 in Settings; LT2 = the LTHR intervals.icu gives the run), a toast shows once
 * and a note waits in Settings with Use / Keep. Nothing changes on its own; LTHR is only ever changed in intervals.icu.
 */
object LtWatch {
    const val WEEKS = 4
    const val GAP = 3
    const val MIN_SAMPLES = 120

    private fun sp(ctx: Context) = ctx.getSharedPreferences("lt_watch", Context.MODE_PRIVATE)

    /** A weekly median, or null when the week had too few steady samples. */
    fun median(v: List<Double>): Double? = if (v.size < MIN_SAMPLES) null else v.sorted().let { s ->
        if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    /** The new value when every one of the last [WEEKS] weekly medians is [GAP]+ bpm above (or below) [current]; else null. */
    fun verdict(weekly: List<Double?>, current: Int): Int? {
        if (weekly.size < WEEKS) return null
        val last = weekly.takeLast(WEEKS)
        if (last.any { it == null }) return null
        val v = last.filterNotNull()
        val up = v.all { it >= current + GAP }; val down = v.all { it <= current - GAP }
        if (!up && !down) return null
        return v.sorted().let { (it[1] + it[2]) / 2 }.roundToInt()
    }

    /** Steady-stretch heart rates of one run: (at LT1 power, at CP power). */
    fun samples(watts: List<Double?>, hr: List<Double?>, cp: Double): Pair<List<Double>, List<Double>> {
        val lt1 = ArrayList<Double>(); val lt2 = ArrayList<Double>()
        val n = minOf(watts.size, hr.size)
        if (cp <= 0 || n < 400) return lt1 to lt2
        // prefix sums for the rolling means
        val sum = DoubleArray(n + 1); val cnt = IntArray(n + 1)
        for (i in 0 until n) { val w = watts[i]; sum[i + 1] = sum[i] + (w ?: 0.0); cnt[i + 1] = cnt[i] + (if (w != null) 1 else 0) }
        fun mean(a: Int, b: Int): Double? { val c = cnt[b] - cnt[a]; return if (c < (b - a) * 0.9) null else (sum[b] - sum[a]) / c }
        // the window ends at (and includes) second i, the second whose heart rate is taken
        for (i in 179 until n) {
            val h = hr[i] ?: continue
            val m60 = mean(i - 59, i + 1) ?: continue
            var lo = Double.MAX_VALUE; var hi = 0.0
            for (j in i - 59..i) { val w = watts[j] ?: continue; if (w < lo) lo = w; if (w > hi) hi = w }
            if (hi - lo > 60) continue
            val pct = m60 / cp
            if (i >= 900 && pct in 0.75..0.80) lt1 += h
            else if (pct in 0.97..1.03 && (mean(i - 179, i + 1)?.let { it / cp in 0.95..1.05 } == true)) lt2 += h
        }
        return lt1 to lt2
    }

    data class Note(val kind: String, val from: Int, val to: Int, val at: String)

    fun notes(ctx: Context): List<Note> = listOf("lt1", "lt2").mapNotNull { k ->
        sp(ctx).getString("note_$k", null)?.let { runCatching { JSONObject(it).let { o -> Note(k, o.getInt("from"), o.getInt("to"), o.getString("at")) } }.getOrNull() }
    }

    private fun setNote(ctx: Context, n: Note?, k: String) {
        val e = sp(ctx).edit()
        if (n == null) e.remove("note_$k") else e.putString("note_$k", JSONObject().put("from", n.from).put("to", n.to).put("at", n.at).toString()).putBoolean("toasted_$k", false)
        e.apply()
    }

    /** Keep: the note goes, and the next one needs 4 new weeks after today. */
    fun keep(ctx: Context, k: String) { setNote(ctx, null, k); sp(ctx).edit().putString("kept_$k", LocalDate.now().toString()).apply() }

    /** Weekly, from the background refresh. Network; read only. */
    fun checkIfDue(ctx: Context) {
        val today = LocalDate.now()
        val last = sp(ctx).getString("checked", null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        if (last != null && last.plusDays(7).isAfter(today)) return
        val creds = Prefs.credentials(ctx) ?: return
        val api = IcuApi(creds)
        val start = today.minusWeeks(WEEKS.toLong()).with(java.time.DayOfWeek.MONDAY)
        val byWeek1 = sortedMapOf<Int, MutableList<Double>>(); val byWeek2 = sortedMapOf<Int, MutableList<Double>>()
        val lthrs = ArrayList<Double>()
        for (r in api.fetchActivityRows(start, today.minusDays(1)).filter { it.type.contains("Run", true) && !it.type.contains("Virtual", true) }) {
            val s = runCatching { api.fetchHrPower(r.id) }.getOrNull() ?: continue
            val d = runCatching { LocalDate.parse(r.date) }.getOrNull() ?: continue
            val wk = d.get(IsoFields.WEEK_BASED_YEAR) * 100 + d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)
            s.lthr?.let { lthrs += it }
            val (a, b) = samples(s.watts, s.hr, s.cp ?: continue)
            byWeek1.getOrPut(wk) { ArrayList() }.addAll(a); byWeek2.getOrPut(wk) { ArrayList() }.addAll(b)
        }
        val weeks = (0 until WEEKS).map { today.minusWeeks((WEEKS - it).toLong()) }.map { it.get(IsoFields.WEEK_BASED_YEAR) * 100 + it.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR) }
        fun judge(k: String, by: Map<Int, List<Double>>, current: Int?) {
            current ?: return
            val kept = sp(ctx).getString("kept_$k", null)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            if (kept != null && kept.plusWeeks(WEEKS.toLong()).isAfter(today)) return
            val med = weeks.map { w -> by[w]?.let { median(it) } }
            val to = verdict(med, current)
            DebugLog.decision(ctx, "lt watch $k: current $current, weekly ${med.map { it?.roundToInt() }} → ${to ?: "no change"}")
            setNote(ctx, to?.let { Note(k, current, it, today.toString()) }, k)
        }
        judge("lt1", byWeek1, Prefs.lt1(ctx))
        judge("lt2", byWeek2, lthrs.lastOrNull()?.roundToInt())
        sp(ctx).edit().putString("checked", today.toString()).apply()
    }

    fun text(n: Note): String = if (n.kind == "lt1")
        "LT1 heart rate may have moved: ${n.from} → ${n.to} (heart rate at your LT1 power, last 4 weeks)"
    else "LT2 heart rate may have moved: intervals.icu LTHR ${n.from}, your runs at CP power ${n.to} (last 4 weeks). Change LTHR in intervals.icu if you agree."

    /** Once per note, when the app opens. */
    fun toastIfNew(a: Activity) {
        for (n in notes(a)) {
            if (sp(a).getBoolean("toasted_${n.kind}", false)) continue
            Toast.makeText(a, text(n) + (if (n.kind == "lt1") " · Settings" else ""), Toast.LENGTH_LONG).show()
            sp(a).edit().putBoolean("toasted_${n.kind}", true).apply()
        }
    }

    /** The waiting notes for Settings, with Use / Keep (LT1) or OK (LT2). */
    fun noteViews(a: Activity, after: () -> Unit): List<android.view.View> = notes(a).map { n ->
        val d = a.resources.displayMetrics.density
        LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; setPadding(0, (8 * d).toInt(), 0, (4 * d).toInt())
            addView(TextView(a).apply { text = text(n); textSize = 13f; setTextColor(0xFFF5C542.toInt()) })
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
            if (n.kind == "lt1") {
                row.addView(Button(a).apply { text = "Use ${n.to}"; isAllCaps = false; setOnClickListener {
                    Prefs.setLt1(a, n.to); Prefs.saveZones(a, emptyList()); setNote(a, null, "lt1"); after() } })
                row.addView(Button(a).apply { text = "Keep ${n.from}"; isAllCaps = false; setOnClickListener { keep(a, "lt1"); after() } })
            } else row.addView(Button(a).apply { text = "OK"; isAllCaps = false; setOnClickListener { keep(a, "lt2"); after() } })
            addView(row)
        }
    }
}
