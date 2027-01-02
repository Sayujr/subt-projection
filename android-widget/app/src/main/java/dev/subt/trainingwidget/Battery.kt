package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/** Battery levels out of a run's original FIT file: the watch's own every few minutes, and the heart rate strap's. Nothing else is read. Pure. */
object FitBattery {
    private const val EPOCH = 631065600L
    const val POLAR = 123; const val GARMIN = 1; const val STRYD = 95
    private const val HR_TYPE = 120

    class Level(val at: Long, val pct: Int)
    /** [straps]: levels by the last three digits of the strap's serial number. [hr]: whether the run has any heart rate; [sec]: length. */
    class Read(val start: Long, val end: Long, val watch: List<Level>, val straps: Map<String, List<Level>>, val strapSeen: Boolean, val hr: Boolean)

    private class Field(val num: Int, val size: Int)
    private class Def(val big: Boolean, val global: Int, val fields: List<Field>, val extra: Int)

    fun parse(raw: ByteArray): Read? {
        val b = if (raw.size > 2 && raw[0] == 0x1f.toByte() && raw[1] == 0x8b.toByte()) java.util.zip.GZIPInputStream(raw.inputStream()).readBytes() else raw
        if (b.size < 14 || String(b, 8, 4, Charsets.ISO_8859_1) != ".FIT") return null
        fun u(at: Int, n: Int, big: Boolean): Long { var v = 0L; for (k in 0 until n) v = v or ((b[at + k].toLong() and 0xFF) shl (8 * if (big) n - 1 - k else k)); return v }
        var p = b[0].toInt() and 0xFF; val end = minOf(b.size.toLong(), p + u(4, 4, false)).toInt()
        val defs = arrayOfNulls<Def>(16); var t = 0L; var first = 0L; var last = 0L; var hr = false; var seen = false
        val watch = ArrayList<Level>(); val straps = LinkedHashMap<String, ArrayList<Level>>()
        while (p < end) {
            val h = b[p++].toInt() and 0xFF
            val packed = h and 0x80 != 0; val local = if (packed) (h shr 5) and 3 else h and 15
            if (!packed && h and 0x40 != 0) {
                if (p + 5 > end) break
                val big = b[p + 1].toInt() == 1; val g = u(p + 2, 2, big).toInt(); val n = b[p + 4].toInt() and 0xFF; p += 5
                if (p + 3 * n > end) break
                val f = (0 until n).map { Field(b[p + 3 * it].toInt() and 0xFF, b[p + 3 * it + 1].toInt() and 0xFF) }; p += 3 * n
                var extra = 0
                if (h and 0x20 != 0) { val m = b[p++].toInt() and 0xFF; if (p + 3 * m > end) break; for (k in 0 until m) extra += b[p + 3 * k + 1].toInt() and 0xFF; p += 3 * m }
                defs[local] = Def(big, g, f, extra); continue
            }
            val d = defs[local] ?: return null
            val size = d.fields.sumOf { it.size } + d.extra; if (p + size > end) break
            if (packed) t += ((h and 31) - (t and 31)).let { if (it < 0) it + 32 else it }
            if (d.global == 20 || d.global == 23 || d.global == 104) {
                var at = p; val v = HashMap<Int, Long>()
                for (f in d.fields) { if (f.size in intArrayOf(1, 2, 4)) u(at, f.size, d.big).let { x -> if (x != (1L shl (8 * f.size)) - 1) v[f.num] = x }; at += f.size }
                v[253]?.let { t = it }
                val s = t + EPOCH
                when (d.global) {
                    20 -> { if (first == 0L) first = s; last = s; if ((v[3] ?: 0L) > 0) hr = true }
                    104 -> v[2]?.toInt()?.takeIf { it in 0..100 }?.let { watch += Level(s, it) }
                    23 -> if (v[2] == POLAR.toLong() || (v[1] == HR_TYPE.toLong() && v[2] != GARMIN.toLong())) {
                        seen = true
                        val id = v[3]?.let { "%03d".format(it % 1000) }; val l = v[32]?.toInt()?.takeIf { it in 0..100 }
                        if (id != null && l != null) straps.getOrPut(id) { ArrayList() } += Level(s, l)
                    }
                }
            }
            p += size
        }
        return if (first == 0L) null else Read(first, last, watch, straps, seen, hr)
    }
}

/** What the levels mean: how fast each battery drains, whether the next run is safe, and which strap is failing. Pure. */
object Battery {
    /** A watch under this at the end of a run is too low. */
    const val FLOOR = 20
    /** One run: levels at its start and end; [strap] is the last digits of the strap worn, null for none. Times in seconds. */
    class Run(val id: String, val start: Long, val end: Long, val w0: Int?, val w1: Int?, val strap: String?, val s0: Int?, val s1: Int?, /** Lowest. */ val sLow: Int?, val noStrap: Boolean) {
        val hours get() = (end - start) / 3600.0
    }
    class At(val at: Long, val pct: Double)
    /** Percent a day without running and an hour of running. */
    class Rate(val day: Double, val hour: Double)
    class Next(val start: Long, val sec: Int)

    fun of(id: String, r: FitBattery.Read): Run {
        val s = r.straps.maxByOrNull { it.value.size }
        return Run(id, r.start, r.end, r.watch.firstOrNull()?.pct, r.watch.lastOrNull()?.pct, s?.key, s?.value?.first()?.pct, s?.value?.last()?.pct, s?.value?.minOf { it.pct }, !r.strapSeen && r.hr)
    }

    private const val DAY = 86400.0
    /** Your watch's own drain; null until there are 3 runs and 3 rests without a charge between them. */
    fun rate(l: List<Run>): Rate? {
        val r = l.filter { it.w0 != null && it.w1 != null }.sortedBy { it.start }
        val on = r.filter { it.w0!! >= it.w1!! && it.hours > 0.3 }
        val off = r.zipWithNext().filter { (a, b) -> b.w0!! <= a.w1!! && b.start - a.end in 6 * 3600L..4 * 86400L }
        if (on.size < 3 || off.size < 3) return null
        return Rate(off.sumOf { (a, b) -> (a.w1!! - b.w0!!).toDouble() } / off.sumOf { (a, b) -> (b.start - a.end) / DAY }, on.sumOf { (it.w0!! - it.w1!!).toDouble() } / on.sumOf { it.hours })
    }

    /** The newest level known: after a run, read live, or full when you said you charged it. */
    fun last(l: List<Run>, live: At?, charged: Long?): At? = listOfNotNull(l.filter { it.w1 != null }.maxByOrNull { it.end }?.let { At(it.end, it.w1!!.toDouble()) }, live, charged?.let { At(it, 100.0) }).maxByOrNull { it.at }

    fun level(a: At, r: Rate, t: Long) = (a.pct - r.day * maxOf(0L, t - a.at) / DAY).coerceAtLeast(0.0)
    /** Where the next run would end. */
    fun endOf(a: At, r: Rate, n: Next) = (level(a, r, n.start) - r.hour * n.sec / 3600.0).coerceAtLeast(0.0)

    /** Runs in a row, no charge between them, that leave a full watch at [FLOOR] or more, in days of one hour a day. */
    fun fullDays(r: Rate): Int = (80 / (r.day + r.hour)).toInt()

    // ---------------------------------------------------------------- straps

    enum class Strap(val text: String, val bad: Boolean) { DEAD("battery nearly dead", true), WEAK("weak battery", true), LOW("low", true), FINE("fine", false) }
    /** A fall of this much in one run is a failing battery, not use. */
    const val DROP = 30

    fun straps(l: List<Run>): List<String> = l.filter { it.strap != null }.sortedByDescending { it.end }.map { it.strap!! }.distinct()
    fun of(l: List<Run>, strap: String, changed: Long?): List<Run> = l.filter { it.strap == strap && it.s0 != null && (changed == null || it.start > changed) }.sortedBy { it.start }

    /** Times the level came back by itself between two runs, by 10 points or more (a new battery starts near 100, so that doesn't count). */
    fun recovers(r: List<Run>): Int = r.zipWithNext().count { (a, b) -> b.s0!! - a.s1!! >= 10 && b.s0 < 95 }

    /** [r]: the runs of one strap since its battery was changed. */
    fun state(r: List<Run>): Strap {
        val n = r.lastOrNull() ?: return Strap.FINE
        val fell = r.takeLast(3).any { it.s0!! - it.sLow!! >= DROP }
        return when {
            fell || n.sLow!! <= 10 -> Strap.DEAD
            recovers(r.takeLast(6)) >= 2 -> Strap.WEAK
            n.sLow <= 30 -> Strap.LOW
            else -> Strap.FINE
        }
    }
    fun say(r: List<Run>): String {
        if (r.isEmpty()) return "No run since you changed its battery."
        val d = r.map { it.s0!! - it.sLow!! }; val a = d.min(); val b = d.max()
        val fall = if (b == 0) "Doesn't fall in a run." else if (a == b) "Falls $a points in one run." else "Falls $a to $b points in one run."
        return fall + when (state(r)) { Strap.DEAD -> " Change its battery."; Strap.WEAK -> " It rises again at rest, which a worn battery does. Change it."; Strap.LOW -> " Change its battery soon."; Strap.FINE -> "" }
    }

    /** Notice for the newest run: its strap fell a lot, or there was no strap although you usually wear one. */
    fun strapAlert(l: List<Run>, changed: (String) -> Long?): Pair<String, String>? {
        val r = l.sortedBy { it.start }; val n = r.lastOrNull() ?: return null
        if (n.strap == null) {
            val before = r.dropLast(1).takeLast(6)
            return if (n.noStrap && before.size >= 4 && before.count { it.strap != null } >= before.size - 1) "No chest strap on your last run" to "Heart rate came from the wrist. If you wore the strap, check its battery or wet the contacts." else null
        }
        val own = of(l, n.strap, changed(n.strap)); if (own.lastOrNull() !== n || n.s0!! - n.sLow!! < DROP) return null
        val other = straps(l).firstOrNull { it != n.strap && state(of(l, it, changed(it))) == Strap.FINE && of(l, it, changed(it)).isNotEmpty() }
        return "Strap …${n.strap} is dying" to "It fell from ${n.s0}% to ${n.sLow}% in one run. Change its battery" + (if (other != null) " or wear …$other." else ".")
    }

    // ---------------------------------------------------------------- is anything low

    /** [stryd]: last level read from the pod. */
    class Input(val runs: List<Run>, val live: At?, val charged: Long?, val next: Next?, val now: Long, val changed: (String) -> Long?, val stryd: At?, val strydCharged: Long?)
    class Low(val what: String, val title: String, val text: String)

    private fun run(n: Next, now: Long, zone: ZoneId): String {
        val d = ChronoUnit.DAYS.between(date(now, zone), date(n.start, zone))
        return when (d) { 0L -> "Today's"; 1L -> "Tomorrow's"; else -> date(n.start, zone).dayOfWeek.name.lowercase().replaceFirstChar { it.uppercase() } + "'s" } + " ${Fmt.dur(n.sec / 60)} run"
    }
    private fun date(s: Long, z: ZoneId): LocalDate = Instant.ofEpochSecond(s).atZone(z).toLocalDate()

    /** Level now and at the end of the next run, when both can be worked out. */
    fun watch(i: Input): Pair<Double, Double?>? { val a = last(i.runs, i.live, i.charged) ?: return null; val r = rate(i.runs) ?: return a.pct to null; return level(a, r, i.now) to i.next?.let { endOf(a, r, it) } }

    fun low(i: Input, zone: ZoneId = ZoneId.systemDefault()): List<Low> {
        val out = ArrayList<Low>()
        watch(i)?.let { (now, end) ->
            if (end != null && end < FLOOR) out += Low("watch", "Charge your watch: about ${now.roundToInt()}%", run(i.next!!, i.now, zone) + if (end < 1) " would run it empty." else " would end near ${end.roundToInt()}%.")
            else if (end == null && now < FLOOR + 5) out += Low("watch", "Charge your watch: about ${now.roundToInt()}%", "It is low for a run.")
        }
        // only the strap you wore last: a spare in a drawer isn't news every day
        i.runs.maxByOrNull { it.end }?.strap?.let { s ->
            val own = of(i.runs, s, i.changed(s)); val st = state(own)
            if (own.isNotEmpty() && st.bad) out += Low("strap", "Strap …$s: ${st.text}", "It was at ${own.last().sLow}% in your last run. " + (straps(i.runs).firstOrNull { o -> o != s && of(i.runs, o, i.changed(o)).let { it.isNotEmpty() && state(it) == Strap.FINE } }?.let { "Change its battery or wear …$it." } ?: "Change its battery."))
        }
        i.stryd?.takeIf { it.pct in 1.0..20.0 && (i.strydCharged ?: 0) < it.at }?.let { out += Low("stryd", "Charge your Stryd: ${it.pct.roundToInt()}%", "Read after your last run.") }
        return out
    }

    /** One notice out of everything that is low. */
    fun notice(l: List<Low>): Pair<String, String>? = if (l.isEmpty()) null else l[0].title to (listOf(l[0].text) + l.drop(1).map { it.title + "." }).joinToString(" ")

    // ---------------------------------------------------------------- when to say it

    enum class Slot(val key: String) { AFTER("bat_after"), NEXT_DAY("bat_next"), EVENING("bat_eve") }
    /** The reminder due now: 2 h after a run, the next day at [nextMin], and at [eveMin] the evening before a run. */
    fun slot(now: LocalDateTime, lastEnd: LocalDateTime?, nextRun: LocalDate?, nextMin: Int, eveMin: Int): Slot? {
        val m = now.hour * 60 + now.minute
        if (nextRun == now.toLocalDate().plusDays(1) && m in eveMin until eveMin + 150) return Slot.EVENING
        if (lastEnd == null) return null
        if (ChronoUnit.MINUTES.between(lastEnd, now) in 120..330) return Slot.AFTER
        return if (lastEnd.toLocalDate() == now.toLocalDate().minusDays(1) && m in nextMin until nextMin + 240) Slot.NEXT_DAY else null
    }

    // ---------------------------------------------------------------- keeping

    fun toJson(l: List<Run>): String = JSONArray(l.map { r -> JSONArray().apply { for (v in listOf(r.id, r.start, r.end, r.w0, r.w1, r.strap, r.s0, r.s1, r.sLow, r.noStrap)) put(v ?: JSONObject.NULL) } }).toString()
    fun fromJson(t: String): List<Run> = runCatching { val a = JSONArray(t); (0 until a.length()).map { a.getJSONArray(it) }.map { x ->
        fun n(i: Int) = if (x.isNull(i)) null else x.getInt(i)
        Run(x.getString(0), x.getLong(1), x.getLong(2), n(3), n(4), if (x.isNull(5)) null else x.getString(5), n(6), n(7), n(8), x.getBoolean(9)) } }.getOrDefault(emptyList())
}
