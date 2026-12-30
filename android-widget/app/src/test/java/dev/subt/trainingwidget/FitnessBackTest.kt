package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class FitnessBackTest {
    private val start = LocalDate.of(2025, 3, 10)
    private fun d(day: Int, c: Double) = Day(LocalDate.of(2025, 3, 1).plusDays(day - 1L).toString(), c, 40.0)
    private fun snap(today: Int, days: List<Day>, proj: List<Day>) = Snapshot(0L, LocalDate.of(2025, 3, today).toString(), days, emptyList(), proj = proj)

    @Test fun firstDayThePlanIsBack() {
        val b = FitnessBack.of(snap(12, listOf(d(9, 40.02), d(10, 39.5), d(11, 39.0), d(12, 38.6)), listOf(d(13, 38.9), d(20, 39.98), d(21, 39.6), d(25, 41.0))), start)!!
        assertEquals(LocalDate.of(2025, 3, 20), b.on)   // 40.0 as intervals.icu shows it
        assertEquals("Fitness back to 40.0, as before the trip: 20 Mar on your plan", FitnessBack.line(b))
    }

    @Test fun goesAwayEightWeeksAfterTheTrip() {
        val days = listOf(d(9, 40.0), d(12, 38.0)); val p = listOf(d(13, 38.4), d(20, 39.1))
        assertEquals(39.1, FitnessBack.of(snap(12, days, p), start, LocalDate.of(2025, 1, 15))!!.best, 0.001)   // 56 days after
        assertNull(FitnessBack.of(snap(12, days, p), start, LocalDate.of(2025, 1, 14)))
    }

    @Test fun planNeverGetsThere() {
        val b = FitnessBack.of(snap(12, listOf(d(9, 40.0), d(12, 38.0)), listOf(d(13, 38.4), d(20, 39.1), d(21, 38.8))), start)!!
        assertNull(b.on)
        assertEquals("Fitness was 40.0 before the trip; your plan reaches 39.1 by 21 Mar", FitnessBack.line(b))
    }

    @Test fun nothingBeforeTheTripNorOnceBack() {
        val p = listOf(d(25, 45.0))
        assertNull(FitnessBack.of(snap(8, listOf(d(8, 40.0)), p), start))
        assertNull(FitnessBack.of(snap(12, listOf(d(9, 40.0), d(10, 40.2), d(12, 40.4)), p), start))
        assertNull(FitnessBack.of(snap(14, listOf(d(9, 40.0), d(11, 39.0), d(13, 40.1), d(14, 39.8)), p), start))
        assertNull(FitnessBack.of(snap(12, listOf(d(12, 38.0)), p), start))
    }
}
