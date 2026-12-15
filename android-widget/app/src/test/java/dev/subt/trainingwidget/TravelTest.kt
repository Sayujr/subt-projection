package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Travel mode, the pure parts: the itinerary parser, the phases and their ticker, the streak exemptions. Placeholder places only (Robolectric for org.json). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TravelTest {
    private val text = """
        # a trip
        2026-01-10..2026-01-12 Springfield, IL family
        - 2026-01-13 road Riverton, WY hotel depart 08:30 arrive 17:15
        2026-01-14..2026-01-16 flight Lakeside, CA arrive 21:05

        not an itinerary line
        2026-01-20..2026-01-18 Backwards, ST hotel
    """.trimIndent()

    private fun d(s: String) = LocalDate.parse(s)

    @Test fun parsesItineraryLines() {
        val p = Travel.parse(text)
        assertEquals(3, p.stops.size)
        assertEquals("a line that isn't a stop and a backwards range are errors", 2, p.errors.size)
        val (a, b, c) = p.stops
        assertEquals("Springfield, IL", a.city); assertEquals(Travel.Kind.FAMILY, a.kind)
        assertEquals(d("2026-01-10"), a.from); assertEquals(d("2026-01-12"), a.to)
        assertEquals("Riverton, WY", b.city); assertEquals(Travel.Kind.ROAD, b.kind)
        assertEquals(b.from, b.to); assertEquals("08:30", b.depart); assertEquals("17:15", b.arrive)
        assertEquals("Lakeside, CA", c.city); assertEquals(Travel.Kind.FLIGHT, c.kind); assertEquals("21:05", c.arrive); assertNull(c.depart)
        assertEquals(Travel.Kind.HOTEL, Travel.parse("2026-02-01 Hilltown, OR").stops.single().kind)
        assertTrue("over 120 days is an error", Travel.parse("2026-01-01..2026-06-30 Hilltown, OR").stops.isEmpty())
    }

    @Test fun tripJsonRoundTripAndStopOn() {
        val t = Travel.Trip(Travel.parse(text).stops, "paste", text)
        val back = Travel.Trip.fromJson(t.toJson())!!
        assertEquals(t.stops, back.stops)
        assertEquals(d("2026-01-10"), back.start); assertEquals(d("2026-01-16"), back.end); assertEquals(7, back.days)
        assertEquals("Springfield, IL", back.stopOn(d("2026-01-11"))?.city)
        assertEquals("Riverton, WY", back.stopOn(d("2026-01-13"))?.city)
        assertNull(back.stopOn(d("2026-01-09")))
        assertEquals("Springfield" to "IL", Travel.splitCity("Springfield, IL"))
        assertTrue(Travel.regionMatches("IL", "Illinois", "US")); assertFalse(Travel.regionMatches("IL", "Oregon", "US"))
    }

    @Test fun carriesLocationsForTheSameCity() {
        val old = listOf(Travel.Stop(d("2026-01-01"), d("2026-01-02"), "Springfield, IL", Travel.Kind.HOTEL, lat = 39.8, lon = -89.6, zone = "America/Chicago"))
        val new = Travel.carryLocations(Travel.parse("2026-03-01 springfield, il family").stops, old)
        assertEquals(39.8, new.single().lat!!, 0.0); assertEquals("America/Chicago", new.single().zone)
    }

    @Test fun phasesAroundATrip() {
        val t = Travel.Trip(Travel.parse(text).stops, "paste", text)
        val before = TravelPhases.on(d("2026-01-01"), t, d("2026-01-01"))
        assertEquals(TravelPhases.Phase.BUILD_IN, before.phase)
        assertEquals(6, before.day); assertEquals(14, before.length); assertEquals(9, before.toTrip)
        assertEquals("✈ Travel in 9 days · build-in day 6 of 14", TravelPhases.ticker(before))
        assertEquals(TravelPhases.Phase.NONE, TravelPhases.on(d("2025-12-26"), t, d("2025-12-26")).phase)
        assertEquals("7-day build-in", TravelPhases.Phase.NONE, TravelPhases.on(d("2026-01-01"), t, d("2026-01-01"), buildIn = 7).phase)
        val mid = TravelPhases.on(d("2026-01-12"), t, d("2026-01-12"))
        assertEquals(TravelPhases.Phase.TRAVEL, mid.phase); assertEquals(3, mid.day); assertEquals(7, mid.length)
        assertNull("no ticker while travelling", TravelPhases.ticker(mid))
        // past the trip's end without "Home again?" answered: still travelling (never ends silently)
        assertEquals(TravelPhases.Phase.TRAVEL, TravelPhases.on(d("2026-01-18"), t, d("2026-01-18")).phase)
        // confirmed home on the 17th: build-out from the 17th
        val out = TravelPhases.on(d("2026-01-18"), t, d("2026-01-18"), homeOn = d("2026-01-17"))
        assertEquals(TravelPhases.Phase.BUILD_OUT, out.phase); assertEquals(2, out.day)
        assertEquals("🏠 Back home · build-out day 2 of 14", TravelPhases.ticker(out))
        assertEquals(TravelPhases.Phase.BUILD_OUT, TravelPhases.on(d("2026-01-30"), t, d("2026-01-30"), homeOn = d("2026-01-17")).phase)
        assertEquals(TravelPhases.Phase.NONE, TravelPhases.on(d("2026-01-31"), t, d("2026-01-31"), homeOn = d("2026-01-17")).phase)
        assertEquals("21-day build-out", TravelPhases.Phase.BUILD_OUT, TravelPhases.on(d("2026-02-05"), t, d("2026-02-05"), buildOut = 21, homeOn = d("2026-01-17")).phase)
        assertEquals(d("2025-12-27") to d("2026-01-30"), TravelPhases.window(t, d("2026-01-20"), 14, 14, d("2026-01-17")))
        assertEquals(TravelPhases.Phase.NONE, TravelPhases.on(d("2026-01-12"), null, d("2026-01-12")).phase)
        assertEquals("✈ Travel in 1 day · build-in day 14 of 14", TravelPhases.ticker(TravelPhases.on(d("2026-01-09"), t, d("2026-01-09"))))
    }

    @Test fun streakExemptionsOnlyInThePhases() {
        val none = TravelPhases.Phase.NONE; val bin = TravelPhases.Phase.BUILD_IN; val bout = TravelPhases.Phase.BUILD_OUT
        // above the zone (Form below −10) doesn't break in build-in / build-out, but does outside them
        assertTrue(PhaseStreaks.formOk(bin, -18.0)); assertTrue(PhaseStreaks.formOk(bout, -25.0)); assertFalse(PhaseStreaks.formOk(none, -18.0))
        // below the zone (fresh) breaks everywhere
        assertFalse(PhaseStreaks.formOk(bin, 9.0)); assertFalse(PhaseStreaks.formOk(none, 9.0))
        assertTrue(PhaseStreaks.formOk(none, -2.0))
        // day streak: a deep 3-day Form with the Fitness floor kept is fine in a build phase only
        assertTrue(PhaseStreaks.dayOk(bin, floorOk = true, form3 = -20.0, normalOk = false))
        assertFalse(PhaseStreaks.dayOk(bin, floorOk = false, form3 = -20.0, normalOk = false))
        assertFalse(PhaseStreaks.dayOk(none, floorOk = true, form3 = -20.0, normalOk = false))
        assertFalse(PhaseStreaks.dayOk(bout, floorOk = true, form3 = 12.0, normalOk = false))
        assertTrue("normal results are kept as they are", PhaseStreaks.dayOk(none, floorOk = true, form3 = 0.0, normalOk = true))
    }
}
