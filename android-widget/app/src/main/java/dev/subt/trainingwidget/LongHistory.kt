package dev.subt.trainingwidget

import java.time.LocalDate

/**
 * The full Fitness history for the streak calendar, fetched a calendar year at a time going back from this year (pure logic: the fetch is
 * passed in). It stops at the first whole year with no Fitness (no ctl, or ctl about 0 every day), or at [FLOOR_YEAR]. A year that can't
 * be read is listed in [Result.failedYears] and its cached days are kept; it never wipes what loaded before.
 */
object LongHistory {
    const val FLOOR_YEAR = 2000
    /** Days fetched before the floor year so its first months have the 60 / 90 / 120-day Fitness peaks the streak rules use. */
    const val WARM_UP_DAYS = 130L
    /** Fitness below this all year counts as no data. */
    const val EMPTY_CTL = 0.5
    /** Consecutive unreadable years after which the walk back stops (offline, server down). */
    const val MAX_MISSES = 3

    class Result(val days: List<Day>, val failedYears: List<Int>, val loadedAny: Boolean)

    fun isEmptyYear(days: List<Day>) = days.none { it.ctl >= EMPTY_CTL }

    /** [fetch] (from, to inclusive) for each chunk, newest year first; [cached] is the stored history, kept for years that fail. */
    fun collect(today: LocalDate, cached: List<Day>?, fetch: (LocalDate, LocalDate) -> List<Day>): Result {
        val got = mutableListOf<Day>()
        val failed = mutableListOf<Int>()
        var misses = 0
        var abortedBelow: Int? = null
        var y = today.year
        var reachedFloor = false
        while (true) {
            if (y < FLOOR_YEAR) { reachedFloor = true; break }
            val from = LocalDate.of(y, 1, 1)
            val to = minOf(LocalDate.of(y, 12, 31), today)
            val r = runCatching { fetch(from, to) }
            r.exceptionOrNull()?.let { if (it is AuthException) throw it }
            val chunk = r.getOrNull()
            if (chunk == null) {
                failed += y
                if (++misses >= MAX_MISSES) { abortedBelow = y; break }
                y--; continue
            }
            misses = 0
            // this year isn't whole yet, so an empty start of it doesn't end the history
            if (y < today.year && isEmptyYear(chunk)) break
            got += chunk.filter { !LocalDate.parse(it.date).isBefore(from) && !LocalDate.parse(it.date).isAfter(to) }
            y--
        }
        var warmFailed = false
        if (reachedFloor) {
            val first = LocalDate.of(FLOOR_YEAR, 1, 1)
            runCatching { fetch(first.minusDays(WARM_UP_DAYS), first.minusDays(1)) }
                .onSuccess { got += it.filter { d -> d.date < first.toString() } }
                .onFailure { if (it is AuthException) throw it; warmFailed = true }
        }
        // keep the cached days of every year that couldn't be read (and of all older years when the walk stopped early)
        val keep: (Int) -> Boolean = { yr -> yr in failed || (abortedBelow != null && yr < abortedBelow) || (warmFailed && yr < FLOOR_YEAR) }
        val have = got.map { it.date }.toHashSet()
        val kept = cached.orEmpty().filter { runCatching { keep(it.date.substring(0, 4).toInt()) }.getOrDefault(false) && it.date !in have }
        val days = (got + kept).distinctBy { it.date }.sortedBy { it.date }
        return Result(days, failed.sortedDescending(), got.isNotEmpty())
    }

    /** Keeps cached values whose date lies in one of [ranges] (chunks that couldn't be read) when the fresh data has nothing for that date. */
    fun <V> keepInRanges(fresh: Map<String, V>, cached: Map<String, V>?, ranges: List<Pair<LocalDate, LocalDate>>): Map<String, V> {
        if (ranges.isEmpty() || cached == null) return fresh
        val out = fresh.toMutableMap()
        for ((k, v) in cached) if (k !in out && inRanges(k, ranges)) out[k] = v
        return out
    }

    fun inRanges(date: String, ranges: List<Pair<LocalDate, LocalDate>>): Boolean =
        ranges.any { (a, b) -> date >= a.toString() && date <= b.toString() }
}
