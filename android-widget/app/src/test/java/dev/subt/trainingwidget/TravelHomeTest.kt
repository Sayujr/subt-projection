package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The travel Focus home: the sky phase and colours, the sun's arc, the rings, the Where card's words and the trip timeline. */
class TravelHomeTest {
    private val rise = 1_000_000_000_000L
    private val set = rise + 10 * 3600_000L
    private val min = 60_000L

    @Test fun skyPhaseFromSunriseAndSunset() {
        assertEquals(TravelSky.Phase.DAWN, TravelSky.phase(rise - 30 * min, rise, set, 7))
        assertEquals(TravelSky.Phase.DAWN, TravelSky.phase(rise + 45 * min, rise, set, 7))
        assertEquals(TravelSky.Phase.DAY, TravelSky.phase(rise + 46 * min, rise, set, 8))
        assertEquals(TravelSky.Phase.DAY, TravelSky.phase(rise + 5 * 3600_000L, rise, set, 12))
        assertEquals(TravelSky.Phase.DUSK, TravelSky.phase(set - 20 * min, rise, set, 17))
        assertEquals(TravelSky.Phase.DUSK, TravelSky.phase(set + 40 * min, rise, set, 18))
        assertEquals(TravelSky.Phase.NIGHT, TravelSky.phase(set + 2 * 3600_000L, rise, set, 20))
        assertEquals(TravelSky.Phase.NIGHT, TravelSky.phase(rise - 3 * 3600_000L, rise, set, 4))
        // no sunrise / sunset (place unknown, polar): by the clock
        assertEquals(TravelSky.Phase.DAY, TravelSky.phase(0, null, null, 12))
        assertEquals(TravelSky.Phase.DAWN, TravelSky.phase(0, null, null, 6))
        assertEquals(TravelSky.Phase.DUSK, TravelSky.phase(0, null, null, 18))
        assertEquals(TravelSky.Phase.NIGHT, TravelSky.phase(0, null, null, 23))
    }

    private fun r(c: Int) = (c shr 16) and 0xFF
    private fun g(c: Int) = (c shr 8) and 0xFF
    private fun b(c: Int) = c and 0xFF
    private fun spread(c: Int) = maxOf(r(c), g(c), b(c)) - minOf(r(c), g(c), b(c))

    @Test fun skyColoursByPhaseAndWeather() {
        val day = TravelSky.colors(TravelSky.Phase.DAY, 0.0)
        assertTrue("day is blue", b(day[0]) > r(day[0]) && b(day[1]) > r(day[1]))
        val dawn = TravelSky.colors(TravelSky.Phase.DAWN, 0.0)
        assertTrue("dawn is orange at the horizon", r(dawn[1]) > b(dawn[1]))
        val dusk = TravelSky.colors(TravelSky.Phase.DUSK, 0.0)
        assertTrue("dusk: orange on top, purple below", r(dusk[0]) > b(dusk[0]) && b(dusk[1]) > g(dusk[1]))
        val night = TravelSky.colors(TravelSky.Phase.NIGHT, 0.0)
        assertTrue("night is dark", night.all { r(it) + g(it) + b(it) < 3 * 80 })
        // cloud and rain grey it: less colour, more with rain
        val cloudy = TravelSky.colors(TravelSky.Phase.DAY, TravelSky.grey("☁"))
        val rainy = TravelSky.colors(TravelSky.Phase.DAY, TravelSky.grey("🌧"))
        assertTrue(spread(cloudy[0]) < spread(day[0]))
        assertTrue(spread(rainy[0]) < spread(cloudy[0]))
        assertEquals(0.0, TravelSky.grey("☀"), 0.0)
        assertEquals(0.0, TravelSky.grey(null), 0.0)
        assertTrue(TravelSky.grey("🌨") > TravelSky.grey("⛅"))
        // opaque and exact at the ends
        assertEquals(0xFF000000.toInt(), TravelSky.blend(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0.0))
        assertEquals(0xFFFFFFFF.toInt(), TravelSky.blend(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 1.0))
        assertEquals(0xFF808080.toInt(), TravelSky.blend(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0.5))
        assertNotEquals(TravelSky.hills(TravelSky.Phase.DAY)[0], TravelSky.hills(TravelSky.Phase.NIGHT)[0])
    }

    @Test fun sunArcPosition() {
        assertEquals(0.0, TravelSky.arcFrac(rise, rise, set)!!, 1e-9)
        assertEquals(0.5, TravelSky.arcFrac(rise + 5 * 3600_000L, rise, set)!!, 1e-9)
        assertEquals(1.0, TravelSky.arcFrac(set, rise, set)!!, 1e-9)
        assertNull("down before sunrise", TravelSky.arcFrac(rise - 1, rise, set))
        assertNull("down after sunset", TravelSky.arcFrac(set + 1, rise, set))
        assertNull(TravelSky.arcFrac(rise, null, set))
        // sunrise on the left at the base, noon on top, sunset on the right
        val (x0, y0) = TravelSky.arcPoint(0.0, 100.0, 200.0, 50.0)
        assertEquals(50.0, x0, 1e-9); assertEquals(200.0, y0, 1e-9)
        val (xm, ym) = TravelSky.arcPoint(0.5, 100.0, 200.0, 50.0)
        assertEquals(100.0, xm, 1e-9); assertEquals(150.0, ym, 1e-9)
        val (x1, y1) = TravelSky.arcPoint(1.0, 100.0, 200.0, 50.0)
        assertEquals(150.0, x1, 1e-9); assertEquals(200.0, y1, 1e-9)
        val (xq, yq) = TravelSky.arcPoint(0.25, 100.0, 200.0, 50.0)
        assertTrue(xq < 100.0 && yq < 200.0 && yq > 150.0)
    }

    @Test fun stepsRing() {
        val s = FocusRings.steps(6_100, 12_300)
        assertEquals(0.305, s.frac, 1e-9)
        assertEquals("6.1k", s.big); assertEquals("of 20k", s.small); assertEquals("week avg 12.3k", s.sub)
        assertEquals(FocusRings.Tone.WARN, s.tone)
        assertEquals(FocusRings.Tone.BLUE, FocusRings.steps(12_000, null).tone)
        val done = FocusRings.steps(21_500, 20_100)
        assertEquals(1.0, done.frac, 0.0); assertEquals(FocusRings.Tone.GOOD, done.tone)
        assertEquals("", FocusRings.steps(0, null).sub)
    }

    @Test fun loadRing() {
        val ok = FocusRings.load(214.0, 240.0, 223.0)
        assertEquals(214.0 / 223.0, ok.frac, 1e-9)
        assertEquals("214", ok.big); assertEquals("floor 223", ok.small)
        assertEquals("projected 240 · above the floor ✓", ok.sub); assertEquals(FocusRings.Tone.GOOD, ok.tone)
        val low = FocusRings.load(100.0, 180.0, 223.0)
        assertEquals("projected 180 · 43 under", low.sub); assertEquals(FocusRings.Tone.WARN, low.tone)
        assertEquals(1.0, FocusRings.load(300.0, 300.0, 223.0).frac, 0.0)
        assertEquals(1.0, FocusRings.load(0.0, 0.0, 0.0).frac, 0.0)
    }

    @Test fun longRunRing() {
        val today = LocalDate.of(2026, 12, 16)   // a Wednesday
        // planned Sunday, last one 2 days ago: blue, the day and duration
        val planned = FocusRings.long(2, LocalDate.of(2026, 12, 20), 100, today)
        assertEquals("Sun", planned.big); assertEquals("1h40", planned.small); assertEquals("last 2 d ago ✓", planned.sub)
        assertEquals(FocusRings.Tone.BLUE, planned.tone); assertFalse(planned.action)
        // nothing planned, last one 3 days ago: green
        val recent = FocusRings.long(3, null, null, today)
        assertEquals("3d", recent.big); assertEquals("last 3 d ago ✓", recent.sub); assertEquals(FocusRings.Tone.GOOD, recent.tone)
        // 6 days ago, nothing planned: amber, Plan it ›
        val due = FocusRings.long(6, null, null, today)
        assertEquals(FocusRings.Tone.WARN, due.tone); assertTrue(due.action); assertEquals("Plan it ›", due.sub)
        // none lately at all
        assertEquals("—", FocusRings.long(null, null, null, today).big)
        // 6 days ago, planned tomorrow (7 days apart): fine
        val inTime = FocusRings.long(6, today.plusDays(1), 95, today)
        assertEquals(FocusRings.Tone.BLUE, inTime.tone); assertEquals("Thu", inTime.big); assertEquals("1h35", inTime.small)
        // 6 days ago, planned in 4 days (10 apart): amber, still shows the planned day
        val late = FocusRings.long(6, today.plusDays(4), 100, today)
        assertEquals(FocusRings.Tone.WARN, late.tone); assertEquals("Sun", late.big); assertTrue(late.action)
        assertEquals("Today", FocusRings.long(null, today, 90, today).big)
    }

    @Test fun nextLongRunFromPlan() {
        val today = LocalDate.of(2026, 12, 16)
        fun w(type: String, min: Int, st: WorkoutStatus = WorkoutStatus.PLANNED) = Workout("x", type, min * 60, 50, 0.0, st)
        val planned = mapOf(
            today.minusDays(1) to listOf(w("Run", 120)),
            today to listOf(w("Run", 45), w("Run", 100, WorkoutStatus.DONE)),
            today.plusDays(2) to listOf(w("Ride", 150)),
            today.plusDays(4) to listOf(w("Run", 100)),
            today.plusDays(6) to listOf(w("Run", 130)),
        )
        assertEquals(today.plusDays(4) to 100, FocusRings.nextLong(planned, today))
        assertNull(FocusRings.nextLong(emptyMap(), today))
        assertEquals("SubT 18 / 30 min this week", FocusRings.subtText(18, 30))
    }

    @Test fun whereWordsAndTimeline() {
        assertEquals("Turn at 2.9 mi (4.7 km)", FocusText.turn(4667.0, "out & back"))
        assertEquals("Loop 3.1 mi (5.0 km)", FocusText.turn(5000.0, "loop"))
        assertNull(FocusText.turn(null, "out & back"))
        assertEquals(GymColors.GOOD, FocusText.tagTone("shade 80% @7am"))
        assertEquals(RouteColors.WATER, FocusText.tagTone("creek"))
        assertEquals(GymColors.WARN, FocusText.tagTone("lit"))
        val d = LocalDate.of(2026, 12, 21)
        assertEquals("Dec 21–23", FocusText.dates(d, d.plusDays(2), null))
        assertEquals("24–28", FocusText.dates(d.plusDays(3), d.plusDays(7), d.plusDays(2)))
        assertEquals("Jan 2", FocusText.dates(LocalDate.of(2027, 1, 2), LocalDate.of(2027, 1, 2), d.plusDays(10)))
        val stops = listOf(d to d.plusDays(2), d.plusDays(3) to d.plusDays(7), d.plusDays(8) to d.plusDays(9))
        assertEquals(0.0, FocusText.progress(stops, d.minusDays(1)), 0.0)
        assertEquals(0.0, FocusText.progress(stops, d), 0.0)
        assertEquals(1.0 / 3, FocusText.progress(stops, d.plusDays(1)), 1e-9)
        assertEquals(1.0, FocusText.progress(stops, d.plusDays(3)), 1e-9)
        assertEquals(2.0, FocusText.progress(stops, d.plusDays(9)), 0.0)
        assertEquals(2.0, FocusText.progress(stops, d.plusDays(20)), 0.0)
        assertEquals(0.0, FocusText.progress(stops.take(1), d.plusDays(1)), 0.0)
    }

    @Test fun briefKeepsMiniMapGeometry() {
        val pts = (0 until 100).map { 37.0 + it * 1e-4 to -122.0 - it * 1e-4 }
        val t = RouteStore.thin(pts, 40)
        assertEquals(40, t.size)
        assertEquals(pts.first(), t.first()); assertEquals(pts.last().first, t.last().first, 1e-9)
        assertEquals(5, RouteStore.thin(pts.take(5)).size)
    }
}
