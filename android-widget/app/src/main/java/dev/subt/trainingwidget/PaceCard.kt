package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** Training paces and power from your best race or test of the last 8 weeks, on the SubT page. For reference: it changes nothing in the plan. */
object PaceCard {
    const val WEEKS = 8L
    private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    private val TONES = intArrayOf(0xFF8F97A8.toInt(), 0xFF4DA3F5.toInt(), 0xFF3DD68C.toInt(), 0xFFFFC53D.toInt(), 0xFFFF9D4A.toInt())
    private val PACE_TONES = intArrayOf(0xFF3DD68C.toInt(), 0xFF4DA3F5.toInt(), 0xFFFF9D4A.toInt(), 0xFFFF7A7A.toInt(), 0xFFB07CFF.toInt())
    private var power = false
    private var asked = false

    /** Your run power zones in intervals.icu: each upper end in % of FTP, with its name. */
    internal fun zones(ctx: Context): List<Pair<String, Double>> = PlannerStore.cached(ctx, "run_zones", 60L * 24 * 3600_000)?.let { parseZones(it) }.orEmpty()
    internal fun parseZones(t: String): List<Pair<String, Double>> = runCatching { val o = JSONObject(t); val z = o.getJSONArray("z"); val n = o.optJSONArray("n"); (0 until z.length()).map { (n?.optString(it)?.takeIf { x -> x.isNotBlank() } ?: "Zone ${it + 1}") to z.getDouble(it) } }.getOrDefault(emptyList())
    internal fun pick(settings: JSONArray): String? = (0 until settings.length()).map { settings.getJSONObject(it) }.firstOrNull { it.optJSONArray("types")?.toString()?.contains("\"Run\"") == true }?.let { s ->
        s.optJSONArray("power_zones")?.let { JSONObject().put("z", it).putOpt("n", s.optJSONArray("power_zone_names")).toString() } }

    private fun fetch(a: Activity, done: () -> Unit) {
        if (asked) return; asked = true
        if (PlannerStore.cached(a, "run_zones", 24L * 3600_000) != null) return
        val cr = Prefs.credentials(a) ?: return; val app = a.applicationContext
        Thread { runCatching { pick(JSONArray(IcuHttp.request(cr, "GET", "/athlete/${URLEncoder.encode(cr.athleteId, "UTF-8")}/sport-settings")))?.let { PlannerStore.cache(app, "run_zones", it); a.runOnUiThread { if (!a.isFinishing) done() } } }.onFailure { DebugLog.error("run zones", it) } }.start()
    }

    fun add(a: Activity, col: LinearLayout) {
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }
        col.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        fun draw() { box.removeAllViews(); runCatching { cards(a, box) { draw() } }.onFailure { box.removeAllViews(); DebugLog.error("pace card", it) } }
        draw(); fetch(a) { draw() }
    }

    private fun clock(s: Double) = Fmt.clock(s)
    private fun mi(secPerKm: Double) = clock(secPerKm * Fmt.KM_PER_MI)

    private fun cards(a: Activity, box: LinearLayout, again: () -> Unit) {
        val ui = GymUi(a); val today = LocalDate.now()
        val r = Tests.results(RunStore.acts(a).values, RunStore.laps(a), today.minusWeeks(WEEKS).toString(), today.toString())
        val v = r.filter { it.vdot != null }.maxByOrNull { it.vdot!! }; val p = r.filter { it.cp != null }.maxByOrNull { it.cp!! }; val now = PowerModel.now(a)
        val c = ui.card(box)
        ui.label(c, "Training paces", "Pace uses Jack Daniels' VDOT formula on your best race, time trial or CP test of the last 8 weeks. Power uses intervals.icu's own eFTP from that run, and your run power zones in intervals.icu. It is for reference only: your plan stays on watts and heart rate.")
        ui.chipRow(c, listOf(ui.chip("Pace (VDOT)", !power) { power = false; again() }, ui.chip("Power (CP)", power) { power = true; again() }))
        fun zone(tone: Int, name: String, what: String, big: String, unit: String, l: List<String>) {
            Rep.rule(ui, c, 0)
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(8), 0, ui.dp(8)) }
            row.addView(View(a).apply { background = GradientDrawable().apply { setColor(tone); cornerRadius = ui.dp(2).toFloat() } }, LinearLayout.LayoutParams(ui.dp(4), ui.dp(32)).apply { marginEnd = ui.dp(10) })
            val x = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }; ui.text(x, name, 15f); ui.text(x, what, 12f, GymColors.DIM); row.addView(x, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val y = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }; ui.text(y, big + unit, 15f, bold = true).gravity = Gravity.END; l.forEach { ui.text(y, it, 12f, GymColors.DIM).gravity = Gravity.END }; row.addView(y)
            c.addView(row)
        }
        fun from(x: Tests.Result) = "From your ${x.title}, ${LocalDate.parse(x.date).format(DAY)}"
        if (!power) {
            if (v == null) ui.text(c, "No race, time trial or test of a mile or more in the last 8 weeks. This fills in after your next one.", 14f, GymColors.DIM, top = 8)
            else {
                ui.text(c, String.format(Locale.US, "%.1f VDOT", v.vdot), 26f, bold = true, top = 8); ui.text(c, from(v), 13.5f, GymColors.DIM).setPadding(0, 0, 0, ui.dp(8))
                for ((i, z) in Vdot.zones(v.vdot!!).withIndex()) zone(PACE_TONES[i], z.name, z.what, mi(z.fast) + (z.slow?.let { "–" + mi(it) } ?: ""), " /mi", listOf(clock(z.fast) + (z.slow?.let { "–" + clock(it) } ?: "") + " /km"))
                val easy = RunStore.acts(a).values.filter { it.isRun && it.date >= today.minusDays(28).toString() && it.metres > 3000 && Regex("easy|steady", RegexOption.IGNORE_CASE).containsMatchIn(it.name) && !Tests.counts(it) }
                Rep.note(ui, c, "For reference. Your plan stays on watts and heart rate." + if (easy.size >= 2) " Your easy runs lately: ${Fmt.paceSec(easy.sumOf { it.sec } / (easy.sumOf { it.metres } / 1000))}." else "")
            }
        } else {
            val cp = p?.cp ?: now?.eftp
            if (cp == null) ui.text(c, "intervals.icu has no eFTP for your runs yet.", 14f, GymColors.DIM, top = 8)
            else {
                val kg = now?.kg
                ui.text(c, if (kg != null) String.format(Locale.US, "%.2f W/kg · %d W", cp / kg, cp.roundToInt()) else "${cp.roundToInt()} W", 26f, bold = true, top = 8)
                ui.text(c, (if (p != null) from(p) else "intervals.icu's eFTP now") + "." + (now?.let { s -> Prefs.snapshot(a)?.runFtp?.let { " Set in intervals.icu: ${it.roundToInt()} W" } } ?: ""), 13.5f, GymColors.DIM).setPadding(0, 0, 0, ui.dp(8))
                val z = zones(a); val set = Prefs.snapshot(a)?.runFtp ?: cp; val line = Tests.line(RunStore.recentLaps(a))
                if (z.isEmpty()) ui.text(c, "Your power zones load with the next refresh.", 13.5f, GymColors.DIM)
                fun pace(w: Double) = line?.speed(w)?.let { 1000 / it }
                for (i in 0 until minOf(5, z.size)) { val lo = if (i == 0) null else z[i - 1].second * set / 100; val hi = z[i].second * set / 100; val slow = lo?.let { pace(it) }; val fast = pace(hi)
                    val l = if (i == 0) listOfNotNull(fast?.let { "slower than ${mi(it)} /mi" }, fast?.let { "(${clock(it)} /km)" }) else if (slow != null && fast != null) listOf("${mi(fast)}–${mi(slow)} /mi", "${clock(fast)}–${clock(slow)} /km") else emptyList()
                    zone(TONES[i], z[i].first, "Zone ${i + 1}", if (lo == null) "under ${hi.roundToInt()}" else "${lo.roundToInt()}–${hi.roundToInt()}", " W", l) }
                Rep.note(ui, c, "Watts are your intervals.icu zones. " + if (line != null) "Paces are fitted to your own runs at those watts in the last 6 weeks." else "Paces need more runs with power.")
            }
        }
        // ---- the same fitness at other distances
        val cpUsed = p?.cp ?: now?.eftp
        if (v != null || (cpUsed != null && now?.re != null && now.kg != null)) {
            val x = ui.card(box); ui.label(x, "Same fitness, other distances", "VDOT: Daniels' formula. CP: your speed per watt over the last 10 runs, at 104% of CP for 5K, 100% for 10K, 94% for a half and ${Prefs.fmPct(a)}% for a marathon.")
            val w = listOf(1.1f, 1f, 1f, 1.1f); Rep.cols(ui, x, listOf("", "VDOT", "CP", "BEST, 1 YEAR").map { it to GymColors.DIM }, w, head = true)
            val b = Prefs.pbs(a)
            for ((d, best) in listOf(RaceDistance.K5 to b?.fiveK, RaceDistance.K10 to b?.tenK, RaceDistance.HALF to b?.half, RaceDistance.FULL to null)) {
                val t = v?.vdot?.let { SubtModel.time(Vdot.time(it, d.metres)) } ?: "–"
                val q = if (cpUsed != null && now?.re != null && now.kg != null) PowerModel.share(a, d)?.let { SubtModel.time(PowerModel.time(d.metres, cpUsed, it, now.re!!, now.kg!!)) } ?: "–" else "–"
                Rep.cols(ui, x, listOf(d.label to GymColors.TEXT, t to (if (power) GymColors.DIM else GymColors.TEXT), q to (if (power) GymColors.TEXT else GymColors.DIM), (best?.let { SubtModel.time(it.seconds) } ?: "–") to GymColors.DIM), w, bold = if (power) 2 else 1)
            }
            ui.text(x, "Longer races also need the long-run training to match.", 12.5f, GymColors.DIM, top = 6)
        }
        if (r.isNotEmpty()) {
            val x = ui.card(box); ui.label(x, "Races and tests, last 8 weeks"); val w = listOf(2.4f, 0.8f, 1f)
            Rep.cols(ui, x, listOf("", "VDOT", "CP").map { it to GymColors.DIM }, w, head = true); val used = if (power) p else v
            for (t in r) Rep.cols(ui, x, listOf((if (t === used) android.text.SpannableStringBuilder(t.title).append("  ✓ used").apply { setSpan(android.text.style.ForegroundColorSpan(GymColors.GOOD), length - 6, length, 0) } else t.title) to GymColors.TEXT,
                (t.vdot?.let { String.format(Locale.US, "%.1f", it) } ?: "–") to GymColors.TEXT, (t.cp?.let { "${it.roundToInt()} W" } ?: "–") to GymColors.TEXT), w, listOf(LocalDate.parse(t.date).format(DAY), t.text).filter { it.isNotEmpty() }.joinToString(" · ")) { WorkoutActivity.open(a, t.act.id) }
            Rep.note(ui, x, "The best one counts. A test needs one effort of 5 min or more for CP, and about a mile or more for VDOT." + if (r.any { it.vdot == null && it.cp == null }) " Shorter ones show here but can't set a number." else "")
        }
    }
}
