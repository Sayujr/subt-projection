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
import java.time.LocalDateTime
import java.time.ZoneId

/** A day you fly: the times before the flight, the airport in the trip note, and the windows that end in time. Places are made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FlightDayTest {
    private val day = LocalDate.of(2025, 3, 10)
    private val utc = ZoneId.of("UTC")

    @Test fun timesBeforeTheFlight() {
        val pre = FlightDay.Pre("SFO", 47, false)
        val t = FlightDay.times(21 * 60, pre)
        assertEquals(19 * 60, t.atAirport); assertEquals(18 * 60 + 10, t.leave); assertEquals(16 * 60 + 40, t.doneBy)
        assertEquals(21 * 60 - t.doneBy, pre.total)
        assertEquals("✈ 21:00 from SFO · be there 19:00 · leave by 18:10 (47m drive) · run done by 16:40 · start your 1h12 by 15:28", FlightDay.line(21 * 60, pre, 72))
    }

    @Test fun withoutAnAirportItSaysSo() {
        val l = FlightDay.line(21 * 60, FlightDay.Pre(null, FlightDay.DRIVE_DEFAULT, true), null)
        assertTrue(l, l.startsWith("✈ 21:00 · be there 19:00 · leave by 18:15 (about 45m drive, airport not in your trip note) · run done by 16:45"))
        assertFalse(l.contains("start your"))
    }

    @Test fun noteGivesTheAirport() {
        val a = Travel.parse("2025-03-10 flight Town B, ST depart 21:00 from SFO").stops.single()
        assertEquals("SFO", a.airport); assertEquals("Town B, ST", a.city); assertEquals("21:00", a.depart)
        val b = Travel.parse("2025-03-10 flight Town B, ST from SFO depart 21:00").stops.single()
        assertEquals("SFO", b.airport); assertEquals("Town B, ST", b.city); assertEquals("21:00", b.depart)
        assertNull(Travel.parse("2025-03-10 flight Town B, ST depart 21:00").stops.single().airport)
        assertNull("a word, not a code", Travel.parse("2025-03-10 road Town B, ST depart 09:00 from here").stops.single().airport)
        assertEquals("SFO", Travel.Stop.fromJson(a.toJson())!!.airport)
        assertEquals(LL(37.6213, -122.3790), Airports.of("sfo"))
    }

    private fun trip(kind: Travel.Kind) = Travel.Trip(listOf(
        Travel.Stop(day.minusDays(2), day.minusDays(1), "Town A, ST", Travel.Kind.HOTEL, lat = 1.0, lon = 1.0, zone = "UTC"),
        Travel.Stop(day, day, "Town B, ST", kind, "21:00", lat = 2.0, lon = 1.0, zone = "UTC", airport = "SFO"),
    ), "note", "")

    @Test fun windowsEndInTimeForAFlightOnly() {
        val f = MoveSplit.of(trip(Travel.Kind.FLIGHT), day, utc, preMin = 260)!!
        assertEquals(16 * 60 + 40, f.origin.toMin)
        assertEquals("SFO", trip(Travel.Kind.FLIGHT).moveDest(day)!!.airport)
        assertEquals(21 * 60, MoveSplit.of(trip(Travel.Kind.ROAD), day, utc, preMin = 260)!!.origin.toMin)
        assertFalse("an early flight leaves no window", MoveSplit.of(trip(Travel.Kind.FLIGHT), day, utc, preMin = 21 * 60)!!.origin.open)
    }

    @Test fun notSyncedOnlyWhenTheCountStoppedBeforeTheEvening() {
        assertTrue(MissedRules.notSynced(LocalDateTime.of(2025, 3, 10, 16, 45), day))
        assertTrue("nothing since the day before", MissedRules.notSynced(LocalDateTime.of(2025, 3, 9, 22, 0), day))
        assertFalse(MissedRules.notSynced(LocalDateTime.of(2025, 3, 10, 22, 30), day))
        assertFalse(MissedRules.notSynced(LocalDateTime.of(2025, 3, 11, 8, 0), day))
        assertFalse("not known: the missed card as before", MissedRules.notSynced(null, day))
    }
}
