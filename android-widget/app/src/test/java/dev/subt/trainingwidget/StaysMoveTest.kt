package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

/** Exact stays (reuse in the same city), the live-location override's expiry, and the move-day split. Made-up places and numbers only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StaysMoveTest {
    private fun d(s: String) = LocalDate.parse(s)
    private val east = ZoneId.of("America/New_York")
    private val west = ZoneId.of("America/Los_Angeles")

    private val lakeA = Travel.Stop(d("2026-12-21"), d("2026-12-23"), "Lakeside, CA", Travel.Kind.FAMILY, lat = 10.11, lon = 20.22, zone = "America/Los_Angeles")
    private val river = Travel.Stop(d("2026-12-24"), d("2026-12-25"), "Riverton, CA", Travel.Kind.ROAD, lat = 11.11, lon = 21.22, zone = "America/Los_Angeles")
    private val lakeB = Travel.Stop(d("2026-12-29"), d("2026-12-30"), "lakeside", Travel.Kind.ROAD, lat = 10.11, lon = 20.22, zone = "America/Los_Angeles")
    private val trip = Travel.Trip(listOf(lakeA, river, lakeB), "paste", "")

    // ---------------------------------------------------------------- reuse

    @Test fun laterStopInSameCityReusesEarlierStay() {
        val saved = mapOf(RouteStore.stopKey(lakeA) to (LL(10.1234, 20.5678) to "your stay (pin)"))
        val read = { s: Travel.Stop -> saved[RouteStore.stopKey(s)] }
        val a = Stays.resolve(trip, lakeA, read)
        assertEquals(Stay.Source.SAVED, a?.source)
        assertEquals("Exact: your stay (pin)", Stays.statusLine(a))
        val b = Stays.resolve(trip, lakeB, read)
        assertEquals(Stay.Source.REUSED, b?.source)
        assertEquals(lakeA, b?.reusedFrom)
        assertEquals(10.1234, b!!.lat, 1e-9)
        assertEquals("Same as 21–23 Dec ✓ (reused)", Stays.statusLine(b))
        assertNull(Stays.resolve(trip, river, read))
        assertEquals("City centre · Set exact stay ›", Stays.statusLine(null))
    }

    @Test fun ownStayWinsAndEarlierStopsDontReuseLaterOnes() {
        val saved = mapOf(
            RouteStore.stopKey(lakeA) to (LL(1.0, 2.0) to "a"),
            RouteStore.stopKey(lakeB) to (LL(3.0, 4.0) to "b"),
        )
        val b = Stays.resolve(trip, lakeB) { saved[RouteStore.stopKey(it)] }
        assertEquals(Stay.Source.SAVED, b?.source); assertEquals(3.0, b!!.lat, 0.0)
        // a stay set only at the later stop is not used for the earlier one
        val onlyLater = mapOf(RouteStore.stopKey(lakeB) to (LL(3.0, 4.0) to "b"))
        assertNull(Stays.resolve(trip, lakeA) { onlyLater[RouteStore.stopKey(it)] })
    }

    @Test fun weatherGetsAboutOneKm() {
        val s = Stay(10.12345, -20.98765, "x", Stay.Source.SAVED)
        assertEquals(10.12, s.weatherLat, 1e-9)
        assertEquals(-20.99, s.weatherLon, 1e-9)
    }

    @Test fun rangeLabels() {
        assertEquals("21–23 Dec", Stays.rangeLabel(d("2026-12-21"), d("2026-12-23")))
        assertEquals("28 Dec", Stays.rangeLabel(d("2026-12-28"), d("2026-12-28")))
        assertEquals("30 Dec–2 Jan", Stays.rangeLabel(d("2026-12-30"), d("2027-01-02")))
    }

    // ---------------------------------------------------------------- live override

    @Test fun liveOverrideLastsUntilNextStopStarts() {
        val live = Stays.Live(1.0, 2.0, d("2026-12-22"), Stays.anchorOf(lakeA))
        assertTrue(Stays.liveApplies(live, d("2026-12-22"), Stays.anchorOf(lakeA)))
        assertTrue(Stays.liveApplies(live, d("2026-12-23"), Stays.anchorOf(lakeA)))
        assertFalse(Stays.liveApplies(live, d("2026-12-21"), Stays.anchorOf(lakeA)))   // not before it was set
        assertFalse(Stays.liveApplies(live, d("2026-12-24"), Stays.anchorOf(river)))   // next stop started
        assertTrue(Stays.liveExpired(live, d("2026-12-24"), Stays.anchorOf(river)))
        // the same city later is another stop: the override doesn't come back
        assertFalse(Stays.liveApplies(live, d("2026-12-29"), Stays.anchorOf(lakeB)))
        assertFalse(Stays.liveApplies(null, d("2026-12-22"), Stays.anchorOf(lakeA)))
        assertEquals("until Riverton starts (24 Dec)", Stays.liveUntil(live, trip))
        assertEquals("until you're home", Stays.liveUntil(Stays.Live(1.0, 2.0, d("2026-12-29"), Stays.anchorOf(lakeB)), trip))
    }

    @Test fun liveOverrideAtHomeEndsWhenTripStarts() {
        val live = Stays.Live(1.0, 2.0, d("2026-12-10"), Stays.HOME)
        assertEquals(Stays.HOME, Stays.anchorOf(null))
        assertTrue(Stays.liveApplies(live, d("2026-12-20"), Stays.HOME))
        assertTrue(Stays.liveExpired(live, d("2026-12-21"), Stays.anchorOf(lakeA)))
        assertEquals("until your trip starts (21 Dec)", Stays.liveUntil(live, trip))
        assertEquals("until you switch it off", Stays.liveUntil(live, null))
    }

    @Test fun liveJsonRoundTrip() {
        val live = Stays.Live(1.5, -2.5, d("2026-12-22"), "2026-12-21|lakeside, ca")
        assertEquals(live, Stays.Live.fromJson(live.toJson()))
        assertNull(Stays.Live.fromJson("not json"))
    }

    // ---------------------------------------------------------------- move-day split

    private val eastStop = Travel.Stop(d("2026-12-29"), d("2026-12-30"), "Eastville, PA", Travel.Kind.FAMILY, lat = 40.0, lon = -75.0, zone = "America/New_York")
    private fun westFlight(depart: String?, arrive: String?) =
        Travel.Stop(d("2026-12-31"), d("2027-01-02"), "Westville, CA", Travel.Kind.FLIGHT, depart, arrive, lat = 37.0, lon = -122.0, zone = "America/Los_Angeles")

    @Test fun moveDaySplitsAtDepartureInEachPlacesTime() {
        val t = Travel.Trip(listOf(eastStop, westFlight("09:00", null)), "paste", "")
        val sp = MoveSplit.of(t, d("2026-12-31"), ZoneId.of("UTC"))!!
        assertEquals(eastStop, sp.origin.stop)
        assertEquals(east, sp.origin.zone)
        assertEquals(5 * 60, sp.origin.fromMin); assertEquals(9 * 60, sp.origin.toMin)
        // no arrival time: the moment you leave, on the destination's clock (09:00 east = 06:00 west)
        assertEquals(west, sp.dest.zone)
        assertEquals(6 * 60, sp.dest.fromMin); assertEquals(23 * 60, sp.dest.toMin)
        assertEquals(Weather.atMinutes(d("2026-12-31"), 9 * 60, east), sp.departSec)
        assertNull(MoveSplit.of(t, d("2026-12-30"), ZoneId.of("UTC")))
        assertFalse(MoveSplit.destNow(sp, sp.departSec - 60))
        assertTrue(MoveSplit.destNow(sp, sp.departSec))
        assertFalse(MoveSplit.destNow(sp, null))
    }

    @Test fun moveDayUsesArrivalAndDefaultsToNoon() {
        val t = Travel.Trip(listOf(eastStop, westFlight("09:00", "13:30")), "paste", "")
        val sp = MoveSplit.of(t, d("2026-12-31"), ZoneId.of("UTC"))!!
        assertEquals(13 * 60 + 30, sp.dest.fromMin)
        val noon = MoveSplit.of(Travel.Trip(listOf(eastStop, westFlight(null, null)), "paste", ""), d("2026-12-31"), ZoneId.of("UTC"))!!
        assertEquals(12 * 60, noon.origin.toMin)
        assertEquals(9 * 60, noon.dest.fromMin)   // 12:00 east = 09:00 west
    }

    @Test fun lateEastboundFlightLeavesNoDestinationWindows() {
        val westStop = Travel.Stop(d("2026-12-29"), d("2026-12-30"), "Westville, CA", Travel.Kind.HOTEL, lat = 37.0, lon = -122.0, zone = "America/Los_Angeles")
        val home = Travel.Stop(d("2026-12-31"), d("2026-12-31"), "Eastville, PA", Travel.Kind.FLIGHT, "21:00", null, lat = 40.0, lon = -75.0, zone = "America/New_York")
        val sp = MoveSplit.of(Travel.Trip(listOf(westStop, home), "paste", ""), d("2026-12-31"), ZoneId.of("UTC"))!!
        assertEquals(21 * 60, sp.origin.toMin)
        assertFalse(sp.dest.open)
        assertEquals(listOf(BusyBlock(0, 24 * 60)), MoveSplit.cutsOf(sp.dest))
        assertEquals(listOf(BusyBlock(0, 5 * 60), BusyBlock(21 * 60, 23 * 60 + 60)), MoveSplit.cutsOf(sp.origin))
    }

    @Test fun firstLegFromHomeUsesHomeZone() {
        val t = Travel.Trip(listOf(westFlight("08:00", null)), "paste", "")
        assertFalse(t.isMoveDay(d("2026-12-30")))
        val sp = MoveSplit.of(t, d("2026-12-31"), east)
        assertNotNull(sp)
        assertNull(sp!!.origin.stop)
        assertEquals(east, sp.origin.zone)
        assertEquals("Home", MoveSplit.nameOf(sp.origin.stop))
    }

    @Test fun moveLineNamesEachPlaceInItsOwnTime() {
        val day = d("2026-12-31")
        val o = listOf(Weather.atMinutes(day, 7 * 60, east) to Weather.atMinutes(day, 9 * 60, east))
        val w = listOf(Weather.atMinutes(day, 17 * 60, west) to Weather.atMinutes(day, 20 * 60, west))
        assertEquals("Eastville 07:00–09:00 · Westville 17:00–20:00 (local)", MoveSplit.label("Eastville", o, east, "Westville", w, west, day))
        assertEquals("Eastville no window · Westville 17:00–20:00 (local)", MoveSplit.label("Eastville", emptyList(), east, "Westville", w, west, day))
        assertEquals("A 07:00–09:00 · B no window", MoveSplit.label("A", o, east, "B", emptyList(), east, day))
    }
}
