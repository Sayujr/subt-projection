package dev.subt.trainingwidget

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Each night from Health Connect: when you fell asleep, when you got up, and the stages between. Garmin's night first, Sleep as Android's
 * only for a night Garmin doesn't have; two sources are never added up. Times are minutes after 18:00 the evening before the date.
 */
object SleepNights {
    const val FILE = "goals_nights.json"
    private const val KEEP = 400L
    const val GARMIN = "com.garmin.android.apps.connectmobile"
    const val SLEEP_AS = "com.urbandroid.sleep"

    enum class Stage(val label: String, val color: Int) {
        DEEP("Deep", 0xFF3B2BB8.toInt()), LIGHT("Light", 0xFF7C5CFF.toInt()), REM("REM", 0xFFB9A4FF.toInt()), AWAKE("Awake", 0xFFF2A65A.toInt())
    }
    data class Part(val from: Int, val to: Int, val stage: Stage)
    data class Night(val start: Int, val end: Int, val parts: List<Part> = emptyList(), val source: String = GARMIN) {
        /** Minute of the day you got up; null before midnight. */
        val wake: Int? get() = (end - 360).takeIf { it >= 0 }
        val awake: Int get() = parts.filter { it.stage == Stage.AWAKE }.sumOf { it.to - it.from }
        fun of(s: Stage) = parts.filter { it.stage == s }.sumOf { it.to - it.from }
    }

    /** Health Connect's stage numbers; the rest (out of bed, unknown) stay blank. */
    fun stage(n: Int): Stage? = when (n) { 1, 7 -> Stage.AWAKE; 2, 4 -> Stage.LIGHT; 5 -> Stage.DEEP; 6 -> Stage.REM; else -> null }

    /** One night out of what each app sent: Garmin, else Sleep as Android, else whoever has one; the longest of that source. */
    fun choose(l: List<Night>): Night? = (l.filter { it.source == GARMIN }.ifEmpty { l.filter { it.source == SLEEP_AS } }.ifEmpty { l }).maxByOrNull { it.end - it.start }

    /** "49 min", "1h06". */
    fun long(m: Int): String = if (m < 60) "$m min" else Fmt.dur(m)
    fun clock(m: Int): String = Goals.bedText(m)

    /** The usual bedtime: the middle of these nights, so one late night doesn't move it. */
    fun usual(l: List<Night>): Int? = l.map { it.start }.sorted().let { if (it.isEmpty()) null else if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2 }

    /** "usual bedtime, 49 min after 22:45". */
    fun against(usual: Int, goal: Int?): String = "usual bedtime" + when {
        goal == null -> ""
        abs(usual - goal) < 3 -> ", on time for ${clock(goal)}"
        else -> ", ${long(abs(usual - goal))} ${if (usual > goal) "after" else "before"} ${clock(goal)}"
    }

    fun words(d: LocalDate, n: Night?): String {
        val t = d.format(java.time.format.DateTimeFormatter.ofPattern("EEE d MMM", java.util.Locale.US))
        if (n == null) return "$t: no night read"
        return "$t: ${clock(n.start)}–${clock(n.end)}" + (if (n.parts.isEmpty()) ", no stages" else ", " + Stage.entries.filter { n.of(it) > 0 }.joinToString(", ") { "${it.label.lowercase().replace("rem", "REM")} ${long(n.of(it))}" }) +
            (if (n.source == SLEEP_AS) " (Sleep as Android)" else "")
    }

    // ---- kept on this phone
    fun load(ctx: Context): Map<LocalDate, Night> = runCatching {
        val f = File(ctx.filesDir, FILE); if (!f.exists()) return emptyMap()
        val o = JSONObject(f.readText())
        o.keys().asSequence().associate { k ->
            val x = o.getJSONObject(k); val p = x.getJSONArray("p")
            LocalDate.parse(k) to Night(x.getInt("a"), x.getInt("b"), (0 until p.length() / 3).map { Part(p.getInt(it * 3), p.getInt(it * 3 + 1), Stage.entries[p.getInt(it * 3 + 2)]) }, x.optString("s"))
        }
    }.getOrDefault(emptyMap())

    @Synchronized fun add(ctx: Context, m: Map<LocalDate, Night>, today: LocalDate = LocalDate.now()) {
        if (m.isEmpty()) return
        val o = JSONObject()
        for ((d, n) in load(ctx).filterKeys { it.isAfter(today.minusDays(KEEP)) } + m)
            o.put(d.toString(), JSONObject().put("a", n.start).put("b", n.end).put("s", n.source).put("p", JSONArray(n.parts.flatMap { listOf(it.from, it.to, it.stage.ordinal) })))
        val f = File(ctx.filesDir, FILE); val t = File(f.path + ".tmp"); t.writeText(o.toString())
        if (!t.renameTo(f)) { f.writeText(o.toString()); t.delete() }
    }

    // ---- the picture, for the page and the widget
    class Art(val days: List<LocalDate>, val nights: Map<LocalDate, Night>, val goal: Int?) {
        private val l = days.mapNotNull { nights[it] }
        private val lo = (min(l.minOfOrNull { it.start } ?: 300, goal ?: 999) - 10).floorDiv(120) * 120
        private val hi = -(-(l.maxOfOrNull { it.end } ?: 840)).floorDiv(120) * 120
        private val step = if (hi - lo > 960) 240 else 120
        private fun left(d: Float, s: Float) = 40 * d * s
        fun at(x: Float, w: Float, d: Float, s: Float = 1f): Int = ((x - left(d, s)) / ((w - left(d, s)) / days.size)).toInt().coerceIn(0, days.size - 1)

        /** [d]: pixels per dp, [s]: text scale. */
        fun draw(c: Canvas, w: Float, h: Float, d: Float, pick: Int? = null, s: Float = 1f) {
            val x0 = left(d, s); val top = 7 * d; val bot = h - 20 * d * s
            fun y(m: Int) = top + (m - lo) * (bot - top) / (hi - lo)
            val p = Paint(Paint.ANTI_ALIAS_FLAG); val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11 * d * s; color = GymColors.DIM }
            for (m in lo..hi step step) { p.color = 0xFF3A4152.toInt(); p.strokeWidth = max(1f, d * 0.7f); c.drawLine(x0, y(m), w, y(m), p); c.drawText(clock(m), 0f, y(m) + 4 * d * s, t) }
            val slot = (w - x0) / days.size; val bw = slot * 0.54f
            for ((i, day) in days.withIndex()) {
                val cx = x0 + slot * (i + 0.5f); val n = nights[day]
                if (n != null) {
                    val r = RectF(cx - bw / 2, y(n.start), cx + bw / 2, y(n.end))
                    c.save(); c.clipPath(Path().apply { addRoundRect(r, 3 * d, 3 * d, Path.Direction.CW) })
                    p.color = if (n.parts.isEmpty()) 0xFF55508F.toInt() else 0xFF2C3345.toInt(); c.drawRect(r, p)
                    for (q in n.parts) { p.color = q.stage.color; c.drawRect(r.left, y(q.from), r.right, max(y(q.to), y(q.from) + d), p) }
                    c.restore()
                    if (pick == i) c.drawRoundRect(r, 3 * d, 3 * d, Paint(p).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d; color = -1 })
                    if (n.source == SLEEP_AS) c.drawText("SaA", cx, r.bottom + 10 * d * s, Paint(t).apply { textAlign = Paint.Align.CENTER; textSize = 9 * d * s })
                }
                c.drawText("${"MTWTFSS"[day.dayOfWeek.value - 1]}", cx, h - 4 * d, Paint(t).apply { textAlign = Paint.Align.CENTER; color = if (pick == i) -1 else 0xFFC4CBD7.toInt() })
            }
            goal?.let { g -> c.drawPath(Path().apply { moveTo(x0, y(g)); lineTo(w, y(g)) }, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.6f * d; color = 0xFF5CF09A.toInt(); pathEffect = DashPathEffect(floatArrayOf(6 * d, 4 * d), 0f) }) }
        }
    }
}
