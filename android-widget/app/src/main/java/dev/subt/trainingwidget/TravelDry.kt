package dev.subt.trainingwidget

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Travel run window: outside runs are fine 05:00–23:00, so the card says when the hours outside the drawn (or best) window are dry too
 * ("Also dry 20:00–23:00 — fine to run later (lit route)", "Dry from 05:00 — early run possible") and marks rain forecast in the
 * morning or at night. Pure (no Android), so it is unit tested. Normal mode never uses it.
 */
object TravelDry {
    const val FROM_H = TravelStore.TRAVEL_FROM / 60
    const val TO_H = TravelStore.TRAVEL_TO / 60

    /** An hour counts as dry under 0.25 mm/h and under a 40 % chance of rain. */
    fun dry(h: Weather.Combined): Boolean = h.rainMm <= 0.25 && h.rainPct < 40.0

    class Line(val text: String, val warn: Boolean)

    /**
     * Lines for [date]: [refStart]..[refEnd] (epoch s) is the window drawn (the best stretch, else the first window), null when none.
     * Hours that have passed ([nowSec]) are left out. [why] (slot start → reason, [Weather.DayPlan.why]): no "earlier run possible"
     * through hours the run windows rule out for sun or heat, so the two never contradict each other.
     */
    fun lines(hours: List<Weather.Combined>, date: LocalDate, refStart: Long?, refEnd: Long?, nowSec: Long?, zone: ZoneId,
              why: Map<Long, String> = emptyMap()): List<Line> {
        val byH = HashMap<Int, Weather.Combined>()
        for (h in hours) {
            val z = Instant.ofEpochSecond(h.t).atZone(zone)
            if (z.toLocalDate() == date) byH[z.hour] = h
        }
        if (byH.isEmpty()) return emptyList()
        val nowH = nowSec?.let { Instant.ofEpochSecond(it).atZone(zone) }?.takeIf { it.toLocalDate() == date }?.hour
        val lo = maxOf(FROM_H, nowH ?: FROM_H)
        fun isDry(h: Int) = byH[h]?.let { dry(it) } == true
        fun blocked(h: Int): Boolean { val t = byH[h]?.t ?: return false; return (0 until 4).any { (t + it * 900L) in why } }
        fun hh(h: Int) = RGeo.hhmm(h * 60)
        val out = ArrayList<Line>()
        if (refStart != null && refEnd != null) {
            val zs = Instant.ofEpochSecond(refStart).atZone(zone)
            val ze = Instant.ofEpochSecond(refEnd).atZone(zone)
            val startH = if (zs.toLocalDate() == date) zs.hour else FROM_H
            val endH = if (ze.toLocalDate() == date) (if (ze.minute > 0) ze.hour + 1 else ze.hour) else TO_H
            // after the window, up to 23:00
            var k = maxOf(endH, lo)
            val from = k
            while (k < TO_H && isDry(k)) k++
            if (k > from) {
                val startText = if (from == endH && ze.toLocalDate() == date) RGeo.hhmm(ze.hour * 60 + ze.minute) else hh(from)
                out += Line(if (k == TO_H) "Also dry $startText–${hh(TO_H)} — fine to run later (lit route)" else "Also dry $startText–${hh(k)}", false)
            }
            // before the window, from 05:00 (or now)
            var b = startH
            if (!(zs.minute > 0 && blocked(startH))) while (b - 1 >= lo && isDry(b - 1) && !blocked(b - 1)) b--
            if (b < startH && startH - b >= 1)
                out += Line(if (b == FROM_H) "Dry from ${hh(FROM_H)} — early run possible" else "Dry from ${hh(b)} — earlier run possible", false)
        }
        // rain in the morning (05–11) or at night (19–23)
        for ((range, word) in listOf((FROM_H until 11) to "morning", (19 until TO_H) to "night")) {
            val wet = range.filter { it >= lo && byH[it]?.let { h -> !dry(h) } == true }
            if (wet.isEmpty()) continue
            val spans = ArrayList<Pair<Int, Int>>()
            for (h in wet) if (spans.isNotEmpty() && spans.last().second == h) spans[spans.size - 1] = spans.last().first to h + 1 else spans += h to h + 1
            out += Line("🌧 Rain $word " + spans.joinToString(", ") { "${hh(it.first)}–${hh(it.second)}" } + " — not then outside", true)
        }
        return out
    }
}
