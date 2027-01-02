package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Rides, walks and day length around the build-in / build-out picks. Invented sessions. */
class BuildDayTest {
    private val mon = LocalDate.of(2025, 3, 10); private var id = 1L
    private fun i(day: Int, type: String, min: Int, load: Double? = null, name: String = type) = BuildKit.Item(id++, mon.plusDays(day.toLong()), name, type, min, load, null)
    private val week = (0..4).flatMap { listOf(i(it, "Ride", if (it == 3) 20 else 40, if (it == 3) 4.0 else 8.0), i(it, "Run", 60, 40.0, "60m Easy")) } + listOf(i(0, "Walk", 20, 2.0), i(2, "Walk", 20, 2.0), i(5, "Ride", 10, 2.0), i(6, "Ride", 10, 2.0), i(1, "WeightTraining", 25))

    @Test fun onlyGapsAreOffered() {
        val p = BuildDay.plan(week, mon.minusDays(1), mon, mon.plusDays(6), BuildKit.Tag.BUILD_OUT)
        assertEquals(listOf(mon.plusDays(3)), p.rides.map { it.date }); val r = p.rides[0]; assertEquals("Thu 13 · bike +2 × 10m", r.title); assertEquals("2 of 4 rides planned", r.note); assertEquals(20, r.minutes)
        assertEquals("the rate intervals.icu gives the others", 4.0, r.load, 0.0); assertEquals(6, p.full)
        assertEquals("Monday and Wednesday are there, so Friday", listOf(mon.plusDays(4)), p.walks.map { it.date }); assertEquals("2 of 3 that week", p.walks[0].note); assertEquals(2.0, p.walks[0].load, 0.0)
        assertTrue("a walk you did counts", BuildDay.plan(week, mon.minusDays(1), mon, mon.plusDays(6), BuildKit.Tag.BUILD_OUT, setOf(mon.plusDays(6))).walks.isEmpty())
        assertTrue("days you travel are left alone", BuildDay.plan(week, mon.minusDays(1), mon, mon.plusDays(6), BuildKit.Tag.BUILD_OUT) { true }.let { it.rides.isEmpty() && it.walks.isEmpty() })
    }
    @Test fun walksAreNotInTheDay() {
        assertEquals(100, BuildDay.minutes(week, mon)); assertEquals(125, BuildDay.minutes(week, mon.plusDays(1)))
        val p = BuildDay.plan(week, mon.minusDays(1), mon, mon.plusDays(6), BuildKit.Tag.BUILD_OUT); assertEquals(0, BuildDay.adds(p.walks[0])); assertEquals(20, BuildDay.adds(p.rides[0]))
        assertEquals(listOf("Ride", "Walk"), PhaseProj.changes(p.rides + p.walks).map { it.type })
    }
    @Test fun rideText() {
        assertEquals("10'x2 Easy Bike @74-125BPM", BuildDay.rideName(20)); assertEquals("10' Easy Bike @74-125BPM", BuildDay.rideName(10)); assertEquals("2x\n- 10m 38-65% HR\n\nx", BuildDay.rideDoc(20, "x"))
        assertEquals(1200, PowerBars.parseDescription(BuildDay.rideDoc(20, "x")).sumOf { it.seconds })
    }
}
