package dev.subt.trainingwidget

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.floor

/** One raw Health Connect steps record: who wrote it ([origin], a package name), its time span (epoch seconds) and its count. */
data class RawSteps(val origin: String, val startSec: Long, val endSec: Long, val count: Long)

/** Health Connect, as the steps check sees it. Read only: nothing here ever writes to Health Connect. Tests use a fake. */
interface HcStepsSource {
    enum class Status { UNAVAILABLE, NO_PERMISSION, OK }
    fun status(): Status
    /** Raw step records touching the local days [from]..[to] (every origin). */
    fun records(from: LocalDate, to: LocalDate): List<RawSteps>
    /** Health Connect's own daily totals ([androidx.health.connect.client.HealthConnectClient.aggregate]: it follows the user's app priority). */
    fun aggregate(from: LocalDate, to: LocalDate): Map<LocalDate, Int>
}

/**
 * Check Steps, pure (no Android): intervals.icu's wellness steps against Garmin's count in Health Connect.
 *
 * Health Connect's plain sum isn't trusted (it can hold the same steps twice: Garmin writing both the activity and the daily steps, or a
 * second source such as the phone). So for each local day:
 *  1. the raw records are read with their origin; exact duplicates (same origin, start, end and count) are dropped;
 *  2. within an origin, overlapping records are merged on a timeline: where they overlap the highest steps-per-second rate counts, never the sum;
 *  3. Garmin Connect's origin is preferred when it has records that day; otherwise every origin is merged together the same way;
 *  4. the day's number is the LOWER of that deduped total and Health Connect's own aggregate. Never overestimated.
 * A day is "unsure" when Garmin has no steps that day and more than one other origin has steps that differ by more than 20%: no one-tap fix then, a number can be typed.
 */
object StepsCheck {
    const val GARMIN_PKG = "com.garmin.android.apps.connectmobile"
    const val DAYS = 90
    const val MIN_DIFF = 1000
    const val MIN_PCT = 0.05
    /** Today is compared only from this hour (local): before it the counts are still coming in. */
    const val TODAY_FROM_HOUR = 21
    const val UNSURE_PCT = 0.20
    /** The sources add up to at least this many times the deduped total: Health Connect probably counts steps twice. */
    const val DOUBLED_RATIO = 1.7
    const val NOTICE_DAYS = 7
    const val DOUBLE_HINT = "Health Connect may count steps twice: another app writes steps too. Tap Garmin's number to keep the right count."

    /** The apps adding steps besides Garmin (this app's own records are never read), biggest first: (package, steps). */
    fun adders(origins: Map<String, Int>): List<Pair<String, Int>> =
        origins.entries.filter { it.key != GARMIN_PKG && it.value > 0 }.sortedByDescending { it.value }.map { it.key to it.value }

    /** "Google Fit adds 15,805" (", Samsung Health adds 2,100" …), or null when no other app wrote steps that day. [label]: an app's name. */
    fun addersText(origins: Map<String, Int>, label: (String) -> String): String? =
        adders(origins).takeIf { it.isNotEmpty() }?.joinToString(", ") { (pkg, n) -> "${label(pkg)} adds ${Steps.fmt(n)}" }

    /** "Health Connect shows 33,043: Google Fit adds 15,805 on top", or "…: another app is adding on top" when none is named. */
    fun addingOnTop(hcN: Int, origins: Map<String, Int>, label: (String) -> String): String =
        "Health Connect shows ${Steps.fmt(hcN)}: " + (addersText(origins, label)?.let { "$it on top" } ?: "another app is adding on top")

    // ---------------------------------------------------------------- dedupe and merge

    fun dropExactDuplicates(recs: List<RawSteps>): List<RawSteps> = recs.distinctBy { listOf(it.origin, it.startSec, it.endSec, it.count) }

    /**
     * Steps of [recs] inside [from]..[to] (epoch seconds) with overlaps merged: the timeline is cut at every record edge, and each piece
     * counts at the highest rate of the records covering it. A record of zero length counts in full when it lies in the window and no other
     * record covers that moment (several at the same moment: the largest). Returns (steps, how many records overlapped another).
     */
    fun merged(recs: List<RawSteps>, from: Long, to: Long): Pair<Double, Int> {
        val spans = recs.filter { it.endSec > it.startSec && it.endSec > from && it.startSec < to && it.count > 0 }
        val points = recs.filter { it.endSec <= it.startSec && it.startSec in from until to && it.count > 0 }
        val cuts = (spans.flatMap { listOf(it.startSec.coerceIn(from, to), it.endSec.coerceIn(from, to)) } + from + to).distinct().sorted()
        var total = 0.0
        for (i in 0 until cuts.size - 1) {
            val a = cuts[i]; val b = cuts[i + 1]
            if (b <= a) continue
            val rate = spans.filter { it.startSec <= a && it.endSec >= b }.maxOfOrNull { it.count.toDouble() / (it.endSec - it.startSec) } ?: continue
            total += rate * (b - a)
        }
        for ((_, at) in points.groupBy { it.startSec }) {
            if (spans.none { it.startSec <= at.first().startSec && it.endSec > at.first().startSec }) total += at.maxOf { it.count }.toDouble()
        }
        var overlapped = 0
        for (r in spans) if (spans.any { o -> o !== r && o.startSec < r.endSec && r.startSec < o.endSec }) overlapped++
        return total to overlapped
    }

    /** What Health Connect says about one day. [count] is the number the check uses (deduped, lower of that and the aggregate). */
    data class Day(
        val date: LocalDate, val count: Int, val deduped: Int, val aggregate: Int?, val origins: Map<String, Int>,
        val merged: Int, val duplicates: Int, val garmin: Boolean, val unsure: Boolean, val doubled: Boolean,
    ) {
        /** The lowest number seen for the day (prefilled when the day is unsure and you type one). */
        val lowest: Int get() = (origins.values.filter { it > 0 } + listOfNotNull(aggregate?.takeIf { it > 0 }) + count).min()

        fun toJson(): JSONObject = JSONObject().put("d", date.toString()).put("c", count).put("dd", deduped).putOpt("ag", aggregate)
            .put("o", JSONObject().apply { origins.forEach { (k, v) -> put(k, v) } }).put("m", merged).put("du", duplicates)
            .put("g", garmin).put("u", unsure).put("x", doubled)

        companion object {
            fun fromJson(o: JSONObject) = Day(
                LocalDate.parse(o.getString("d")), o.getInt("c"), o.optInt("dd", o.getInt("c")), if (o.has("ag")) o.getInt("ag") else null,
                o.optJSONObject("o")?.let { j -> j.keys().asSequence().associateWith { j.getInt(it) } } ?: emptyMap(),
                o.optInt("m"), o.optInt("du"), o.optBoolean("g"), o.optBoolean("u"), o.optBoolean("x"),
            )
        }
    }

    /** True when more than one origin has steps and the highest is over 20% above the lowest. */
    fun unsure(origins: Map<String, Int>): Boolean {
        val v = origins.values.filter { it > 0 }
        if (v.size < 2) return false
        return (v.max() - v.min()) > UNSURE_PCT * v.max()
    }

    /** The day's numbers from its raw records and Health Connect's aggregate; null when there are no steps that day. */
    fun day(date: LocalDate, raw: List<RawSteps>, aggregate: Int?, zone: ZoneId = ZoneId.systemDefault()): Day? {
        val from = date.atStartOfDay(zone).toEpochSecond()
        val to = date.plusDays(1).atStartOfDay(zone).toEpochSecond()
        val inDay = raw.filter { (it.endSec > from && it.startSec < to) || (it.endSec <= it.startSec && it.startSec in from until to) }
        val clean = dropExactDuplicates(inDay)
        val dupes = inDay.size - clean.size
        val byOrigin = clean.groupBy { it.origin }.mapValues { (_, l) -> merged(l, from, to) }
        val origins = byOrigin.mapValues { floor(it.value.first).toInt() }.filterValues { it > 0 }
        val garmin = (origins[GARMIN_PKG] ?: 0) > 0
        val (total, overlaps) = if (garmin) byOrigin.getValue(GARMIN_PKG) else merged(clean, from, to)
        val deduped = floor(total).toInt()
        val agg = aggregate?.takeIf { it > 0 }
        val count = lowerOf(deduped, agg)
        if (count <= 0) return null
        // what a plain sum would say: every record's share of the day (all origins), and Health Connect's own aggregate
        val rawSum = clean.sumOf { r -> if (r.endSec <= r.startSec) r.count.toDouble() else r.count.toDouble() * (minOf(r.endSec, to) - maxOf(r.startSec, from)).coerceAtLeast(0) / (r.endSec - r.startSec) }
        val doubled = deduped > 0 && maxOf(rawSum, (agg ?: 0).toDouble()) >= DOUBLED_RATIO * deduped
        return Day(date, count, deduped, agg, origins, overlaps, dupes, garmin, !garmin && unsure(origins), doubled)
    }

    /** The lower of the deduped total and Health Connect's aggregate (either may be missing). Never the higher. */
    fun lowerOf(deduped: Int, aggregate: Int?): Int = when {
        deduped <= 0 -> aggregate ?: 0
        aggregate == null || aggregate <= 0 -> deduped
        else -> minOf(deduped, aggregate)
    }

    /** A read: the days' counts, and the last [PastWalks.DAYS_BACK] days' timed steps ([timelines], for splitting walks from steps by time). */
    data class Read(val status: HcStepsSource.Status, val days: Map<LocalDate, Day>, val timelines: Map<LocalDate, WalkSplit.Timeline> = emptyMap()) {
        val garmin: Boolean get() = days.values.any { it.garmin }
    }

    /** Reads [from]..[to] from [src]: per day, Garmin's records when it has any that day, else every origin; merged and lowered as above. */
    fun read(src: HcStepsSource, from: LocalDate, to: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Read {
        val st = src.status()
        if (st != HcStepsSource.Status.OK) return Read(st, emptyMap())
        val raw = src.records(from, to)
        val agg = runCatching { src.aggregate(from, to) }.getOrDefault(emptyMap())
        val out = sortedMapOf<LocalDate, Day>()
        var d = from
        while (!d.isAfter(to)) {
            day(d, raw, agg[d], zone)?.let { out[d] = it }
            d = d.plusDays(1)
        }
        val tl = HashMap<LocalDate, WalkSplit.Timeline>()
        for (k in 0..PastWalks.DAYS_BACK) {
            val day = to.minusDays(k.toLong())
            if (day.isBefore(from)) break
            runCatching { WalkSplit.timeline(day, raw, zone) }.getOrNull()?.let { tl[day] = it }
        }
        return Read(st, out, tl)
    }

    // ---------------------------------------------------------------- reading less (raw records for the last days only)

    /** Raw records are read again for this many days (today and the 7 before: the walks from steps and their split need only those). */
    const val RAW_DAYS = 8

    /**
     * First day whose raw records are read: the whole [DAYS] window the first time ([fullDone] false) or with no earlier read; else the
     * last [RAW_DAYS] days, reaching back to the day of the last read ([lastRead]: read before that day ended, so not final) after a gap.
     */
    fun rawFrom(today: LocalDate, lastRead: LocalDate?, fullDone: Boolean): LocalDate {
        val first = today.minusDays(DAYS.toLong() - 1)
        if (!fullDone || lastRead == null) return first
        return maxOf(first, minOf(today.minusDays(RAW_DAYS.toLong() - 1), lastRead))
    }

    /** A kept day with Health Connect's aggregate read again ([agg]): the count stays the lower of the deduped total and the aggregate. */
    fun withAggregate(d: Day, agg: Int?): Day {
        val a = agg?.takeIf { it > 0 } ?: return d
        val count = lowerOf(d.deduped, a)
        if (count <= 0) return d
        val doubled = d.doubled || (d.deduped > 0 && a >= DOUBLED_RATIO * d.deduped)
        return d.copy(count = count, aggregate = a, doubled = doubled)
    }

    /**
     * Like [read], with raw records only from [rawFrom]: older days of [from]..[to] are the [kept] ones (finished, read raw before) with the
     * aggregate read again, or from the aggregate alone when none was kept. One aggregate read covers the whole window.
     */
    fun readSplit(src: HcStepsSource, from: LocalDate, rawFrom: LocalDate, to: LocalDate, kept: Map<LocalDate, Day>, zone: ZoneId = ZoneId.systemDefault()): Read {
        val st = src.status()
        if (st != HcStepsSource.Status.OK) return Read(st, emptyMap())
        val raw = src.records(rawFrom, to)
        val agg = runCatching { src.aggregate(from, to) }.getOrDefault(emptyMap())
        val out = sortedMapOf<LocalDate, Day>()
        var d = from
        while (!d.isAfter(to)) {
            val one: Day? = if (d.isBefore(rawFrom)) kept[d]?.let { withAggregate(it, agg[d]) } ?: day(d, emptyList(), agg[d], zone)
                else day(d, raw, agg[d], zone)
            one?.let { out[d] = it }
            d = d.plusDays(1)
        }
        val tl = HashMap<LocalDate, WalkSplit.Timeline>()
        for (k in 0..PastWalks.DAYS_BACK) {
            val td = to.minusDays(k.toLong())
            if (td.isBefore(rawFrom)) break
            runCatching { WalkSplit.timeline(td, raw, zone) }.getOrNull()?.let { tl[td] = it }
        }
        return Read(st, out, tl)
    }

    /** "Garmin" when the counts come from Garmin Connect, else "Health Connect". */
    fun sourceName(garmin: Boolean) = if (garmin) "Garmin" else "Health Connect"

    // ---------------------------------------------------------------- comparing

    /** The two counts differ by at least 1,000 steps and at least 5% (of the higher one). */
    fun differs(icu: Int, hc: Int): Boolean {
        val diff = abs(icu - hc)
        return diff >= MIN_DIFF && diff >= MIN_PCT * maxOf(icu, hc)
    }

    /** Today before 21:00 local: not compared yet. */
    fun todayPending(date: LocalDate, today: LocalDate, nowHour: Int): Boolean = date == today && nowHour < TODAY_FROM_HOUR

    /** NO_GARMIN: Garmin has no steps that day; other apps' counts are never used, only a number you type. */
    enum class State { MATCH, MISMATCH, TODAY_PENDING, NO_GARMIN }

    data class Row(val date: LocalDate, val hc: Day, val icu: Int, val state: State) {
        /** Garmin differs: you can use its number either way (your tap decides). */
        val fixable: Boolean get() = state == State.MISMATCH && !hc.unsure
        /** intervals.icu is above Garmin: what the dot, the pop-up and the 21:00 notice look for. */
        val icuHigh: Boolean get() = fixable && hc.count < icu
        val unsure: Boolean get() = state == State.MISMATCH && hc.unsure
        val noGarmin: Boolean get() = state == State.NO_GARMIN
        /** You may type your own count for this day (any day already checked; it must be below intervals.icu's). */
        val typeable: Boolean get() = state != State.TODAY_PENDING
    }

    /** The days both sides have, newest first, over the last [days] days (as far back as Health Connect has data). */
    fun rows(icu: Map<LocalDate, Int>, hc: Map<LocalDate, Day>, today: LocalDate, nowHour: Int, days: Int = DAYS): List<Row> {
        val first = today.minusDays(days.toLong() - 1)
        return hc.values.filter { !it.date.isBefore(first) && !it.date.isAfter(today) }.mapNotNull { h ->
            val i = icu[h.date] ?: return@mapNotNull null
            val st = when {
                todayPending(h.date, today, nowHour) -> State.TODAY_PENDING
                !h.garmin -> State.NO_GARMIN
                differs(i, h.count) -> State.MISMATCH
                else -> State.MATCH
            }
            Row(h.date, h, i, st)
        }.sortedByDescending { it.date }
    }

    // ---------------------------------------------------------------- the write (on your tap only)

    /** The intervals.icu wellness body of a fix: only the steps field. */
    fun fixBody(steps: Int): JSONObject = JSONObject().put("steps", steps)

    /** The body that puts the old count back. */
    fun undoBody(old: Int): JSONObject = JSONObject().put("steps", old)

    const val MAX_STEPS = 200_000
    /** A number you pick or type: any real count, higher or lower (you confirm it's right for that day). */
    fun typedOk(typed: Int?): Boolean = typed != null && typed in 1..MAX_STEPS

    // ---------------------------------------------------------------- walk from steps

    /** The count the walk from steps uses: the lower of intervals.icu and Health Connect when [useLower]; never higher than intervals.icu. */
    fun walkSteps(icu: Int?, hc: Int?, useLower: Boolean): Int? = when {
        icu == null -> null
        !useLower || hc == null || hc <= 0 -> icu
        else -> minOf(icu, hc)
    }

    /**
     * Whether Health Connect's count for [date] may be used now ([readAtMs]: when it was read). A past day counts once it was read after the
     * day ended; today only when it was read at most 30 min before intervals.icu's count ([icuAtMs]) or after it.
     */
    fun hcUsable(date: LocalDate, today: LocalDate, readAtMs: Long, icuAtMs: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (readAtMs <= 0) return false
        val readDay = Instant.ofEpochMilli(readAtMs).atZone(zone).toLocalDate()
        return if (date.isBefore(today)) readDay.isAfter(date) else date == today && readDay == today && readAtMs >= icuAtMs - 30 * 60_000L
    }

    // ---------------------------------------------------------------- the 21:00 notice

    data class Notice(val date: LocalDate, val icu: Int, val hc: Int, val garmin: Boolean) {
        fun title(): String = "Steps: intervals.icu has ${Steps.fmt(icu)} for ${date.dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.US)}, ${sourceName(garmin)} ${Steps.fmt(hc)} · Fix ›"
    }

    /**
     * The one notice to send, or null: the newest day of the last 7 that intervals.icu has too high (fixable, or unsure), not notified before. Skipped
     * entirely in the last days before a race and on race day (it isn't positive, and it can wait: nothing is marked as sent).
     */
    fun notice(rows: List<Row>, today: LocalDate, notified: Set<String>, profile: PhaseNotify.Profile): Notice? {
        if (profile == PhaseNotify.Profile.PRE_RACE || profile == PhaseNotify.Profile.RACE_DAY) return null
        val first = today.minusDays(NOTICE_DAYS.toLong() - 1)
        val r = rows.filter { it.icuHigh && !it.date.isBefore(first) && it.date.toString() !in notified }.maxByOrNull { it.date } ?: return null
        return Notice(r.date, r.icu, r.hc.count, r.hc.garmin)
    }
}
