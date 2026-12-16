package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.LocalDate

class LongHistoryTest {
    private val today = LocalDate.of(2026, 12, 16)

    /** A fake wellness feed: ctl 40 on every day from [start], ctl 0 before it; [broken] years throw. */
    private fun feed(start: LocalDate, broken: Set<Int> = emptySet(), calls: MutableList<Pair<LocalDate, LocalDate>> = mutableListOf()) =
        { a: LocalDate, b: LocalDate ->
            calls += a to b
            if (a.year in broken) throw IOException("timeout")
            generateSequence(a) { it.plusDays(1) }.takeWhile { !it.isAfter(b) }
                .map { Day(it.toString(), if (it.isBefore(start)) 0.0 else 40.0, 40.0) }.toList()
        }

    @Test fun stopsAtTheFirstEmptyYear() {
        val calls = mutableListOf<Pair<LocalDate, LocalDate>>()
        val r = LongHistory.collect(today, null, feed(LocalDate.of(2014, 3, 1), calls = calls))
        assertTrue(r.loadedAny)
        assertTrue(r.failedYears.isEmpty())
        assertEquals("2014-01-01", r.days.first().date)
        assertEquals(today.toString(), r.days.last().date)
        // 2026 back to 2013 (empty, the stop): no further requests
        assertEquals(2013, calls.last().first.year)
        assertEquals(14, calls.size)
        assertFalse(r.days.any { it.date.startsWith("2013") })
    }

    @Test fun aYearWithFitnessAboutZeroCountsAsEmpty() {
        val r = LongHistory.collect(today, null) { a, b ->
            generateSequence(a) { it.plusDays(1) }.takeWhile { !it.isAfter(b) }.map { Day(it.toString(), if (it.year >= 2024) 30.0 else 0.2, 1.0) }.toList()
        }
        assertEquals(2024, LocalDate.parse(r.days.first().date).year)
    }

    @Test fun anEmptyStartOfThisYearDoesNotStop() {
        val jan = LocalDate.of(2027, 1, 3)
        val r = LongHistory.collect(jan, null) { a, b ->
            generateSequence(a) { it.plusDays(1) }.takeWhile { !it.isAfter(b) }.map { Day(it.toString(), if (it.year == 2027 || it.year < 2025) 0.0 else 50.0, 50.0) }.toList()
        }
        assertEquals("2025-01-01", r.days.first().date)
    }

    @Test fun reachesTheFloorWithA130DayWarmUp() {
        val calls = mutableListOf<Pair<LocalDate, LocalDate>>()
        val r = LongHistory.collect(today, null, feed(LocalDate.of(1990, 1, 1), calls = calls))
        assertEquals(LocalDate.of(2000, 1, 1).minusDays(LongHistory.WARM_UP_DAYS).toString(), r.days.first().date)
        assertTrue(calls.none { it.first.year < 1999 })
        assertEquals(r.days.size, r.days.map { it.date }.distinct().size)
    }

    @Test fun aFailedYearKeepsItsCachedDaysAndTheWalkGoesOn() {
        val cached = listOf(Day("2019-05-01", 33.0, 30.0), Day("2019-05-02", 34.0, 31.0), Day("2020-06-01", 1.0, 1.0))
        val r = LongHistory.collect(today, cached, feed(LocalDate.of(2017, 1, 1), broken = setOf(2019)))
        assertEquals(listOf(2019), r.failedYears)
        assertTrue(r.days.any { it.date == "2019-05-01" && it.ctl == 33.0 })
        // a year that loaded uses the fresh value, not the cached one
        assertEquals(40.0, r.days.first { it.date == "2020-06-01" }.ctl, 0.0)
        assertEquals("2017-01-01", r.days.first().date)
    }

    @Test fun threeFailuresInARowStopAndKeepAllOlderCachedYears() {
        val cached = listOf(Day("2010-01-01", 20.0, 20.0), Day("2023-01-01", 21.0, 21.0))
        val r = LongHistory.collect(today, cached, feed(LocalDate.of(2005, 1, 1), broken = setOf(2024, 2023, 2022)))
        assertEquals(listOf(2024, 2023, 2022), r.failedYears)
        assertTrue(r.days.any { it.date == "2010-01-01" })
        assertTrue(r.days.any { it.date == "2023-01-01" })
        assertTrue(r.loadedAny)
    }

    @Test fun nothingReadableLoadsNothing() {
        val r = LongHistory.collect(today, null) { _, _ -> throw IOException("offline") }
        assertFalse(r.loadedAny)
        assertEquals(listOf(2026, 2025, 2024), r.failedYears)
    }

    @Test(expected = AuthException::class) fun aRejectedKeyStopsAtOnce() {
        LongHistory.collect(today, null) { _, _ -> throw AuthException() }
    }

    @Test fun keepsCachedEntriesOnlyInFailedRanges() {
        val ranges = listOf(LocalDate.of(2018, 1, 1) to LocalDate.of(2018, 12, 31))
        val out = LongHistory.keepInRanges(mapOf("2020-01-06" to 300), mapOf("2018-03-05" to 250, "2016-01-04" to 200), ranges)
        assertEquals(mapOf("2020-01-06" to 300, "2018-03-05" to 250), out)
    }
}
