package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The time zone plan's rules on invented trips: light and dark times, days, nights before, short trips, the flight home, reminders. */
class BodyClockTest {
    private val B = BodyClock
    private val west = ZoneId.of("America/Los_Angeles")
    private val east = ZoneId.of("America/New_York")
    private val d0: LocalDate = LocalDate.of(2030, 1, 9)
    private val s = BodyClock.Settings()
    private val sun: (Travel.Stop?, LocalDate, ZoneId) -> Pair<Int, Int>? = { _, _, _ -> 7 * 60 to 17 * 60 }

    private fun stop(from: LocalDate, days: Long, zone: String?, dep: String? = "06:00", arr: String? = "14:00", city: String = "Town B, ST", kind: Travel.Kind = Travel.Kind.FLIGHT) =
        Travel.Stop(from, from.plusDays(days), city, kind, dep, arr, zone = zone)
    private fun trip(vararg st: Travel.Stop) = Travel.Trip(st.toList(), "paste", "")
    private fun legs(t: Travel.Trip, homeOn: LocalDate? = null, set: BodyClock.Settings = s, ch: Map<String, BodyClock.Choice> = emptyMap(), home: ZoneId = west) =
        B.legs(t, home, homeOn, set, ch, sun)
    private fun at(d: LocalDate, h: Int, z: ZoneId, m: Int = 0): Instant = d.atTime(h, m).atZone(z).toInstant()

    @Test fun threeHoursEast() {
        // lands after the light time: day 1 is the next day
        val l = legs(trip(stop(d0, 9, "America/New_York"))).single()
        assertEquals(180, l.gap); assertEquals(180, l.zones); assertTrue(l.east); assertFalse(l.later)
        assertEquals(listOf(d0.plusDays(1), d0.plusDays(2), d0.plusDays(3)), l.days.map { it.date })
        assertEquals(listOf("07:00–10:00", "07:00–09:00", "07:00–08:00"), l.days.map { it.light!!.text })
        assertEquals(listOf("04:00–07:00", "03:00–06:00", "02:00–05:00"), l.days.map { it.avoid.text })
        assertEquals("Get outside 07:00–10:00", B.title(l, l.days[0]))
        assertEquals("Your body is 3 h behind Town B", B.behind(l, l.days[0]))
        assertEquals("Home → Town B · 3 h east", B.legLine(l))
        assertEquals("Clock moves about 1 h a day · about 3 days", B.speed(l))
    }

    @Test fun anEarlyLandingStartsTheSameDay() {
        val l = legs(trip(stop(d0, 9, "America/New_York", "00:30", "08:45"))).single()
        assertEquals(d0, l.days.first().date)
    }

    @Test fun anArrivalBeforeTheDepartureIsTheNextMorning() {
        val l = legs(trip(stop(d0, 9, "America/New_York", "21:00", "05:30"))).single()
        assertEquals(d0.plusDays(1), l.arriveDay)
        assertEquals(d0.plusDays(1), l.days.first().date)
    }

    @Test fun lateSunriseCutsTheLightTime() {
        val day = B.day(3, d0, 60, s, 7 * 60 + 18 to 1000)
        assertEquals("07:20–08:00", day.light!!.text); assertTrue(day.cut)
        // nothing left after sunrise
        val none = B.day(3, d0, 60, s, 8 * 60 to 1000)
        assertNull(none.light)
        val l = legs(trip(stop(d0, 9, "America/New_York"))).single()
        assertEquals("Get light as soon as you're up", B.title(l, none))
    }

    @Test fun threeHoursWest() {
        val l = legs(trip(stop(d0, 9, "America/Los_Angeles")), home = east).single()
        assertEquals(-180, l.gap); assertFalse(l.east); assertTrue(l.later)
        assertEquals(2, l.days.size); assertEquals(d0, l.days.first().date)
        val a = l.days.first()
        assertEquals("19:00–23:00", a.light!!.text); assertEquals("01:00–04:00", a.avoid.text)
        assertTrue(a.dark); assertTrue(a.toBed)
        assertEquals("Keep it bright until bed", B.title(l, a))
        assertEquals("Your body is 3 h ahead of Town B", B.behind(l, a))
    }

    @Test fun bigShifts() {
        assertEquals(480, B.gapOf(480)); assertEquals(8, B.daysFor(480))
        // 9 hours east goes the long way round: 15 h later at 2 h a day
        assertEquals(-900, B.gapOf(540)); assertEquals(8, B.daysFor(-900))
        assertEquals(-480, B.gapOf(-480)); assertEquals(-720, B.gapOf(720))
        // 8 h west: low point 20:00, light before it, dark after it
        val d = B.day(1, d0, -480, s, null)
        assertEquals("17:00–20:00", d.light!!.text); assertEquals("20:00–23:00", d.avoid.text)
        // 8 h east: low point at noon
        assertEquals("12:00–15:00", B.day(1, d0, 480, s, null).light!!.text)
    }

    @Test fun nothingUnderThreeZonesOrWithoutAZone() {
        assertTrue(legs(trip(stop(d0, 9, "America/Chicago"))).isEmpty())
        assertTrue(legs(trip(stop(d0, 9, null))).isEmpty())
        assertTrue(legs(trip(stop(d0, 9, "America/Los_Angeles"))).isEmpty())
    }

    @Test fun theFlightHome() {
        val t = trip(stop(d0, 9, "America/New_York"))
        val home = legs(t, homeOn = d0.plusDays(9))
        assertEquals(2, home.size)
        assertEquals(-180, home[1].gap); assertTrue(home[1].toHome); assertFalse(home[1].askShift)
        assertEquals("Your body is 3 h ahead of home time", B.behind(home[1], home[1].days[0]))
        assertEquals("Town B → home · 3 h west", B.legLine(home[1]))
        // home as a stop of the trip gives the same plan
        val listed = legs(trip(stop(d0, 8, "America/New_York"), stop(d0.plusDays(9), 0, "America/Los_Angeles", city = "Town A, ST")))
        assertEquals(listOf(180, -180), listed.map { it.gap }); assertTrue(listed[1].toHome)
        // an evening flight home without an arrival time, and "I'm home" tapped that same day: the plan starts the next morning
        val night = trip(stop(d0, 8, "America/Los_Angeles"), stop(d0.plusDays(9), 0, "America/New_York", "21:00", null, "Town A, ST"))
        for (on in listOf(null, d0.plusDays(9), d0.plusDays(10))) {
            val back = legs(night, homeOn = on, home = east)
            assertEquals(listOf(-180, 180), back.map { it.gap })
            assertEquals(d0.plusDays(10), back[1].days.first().date)
            assertEquals("Your body is 3 h behind home time", B.behind(back[1], back[1].days.first()))
        }
        // back before the body had shifted by 3 hours: nothing to undo
        assertEquals(1, legs(t, homeOn = d0.plusDays(2)).size)
    }

    @Test fun shortTrips() {
        val t = trip(stop(d0, 3, "America/New_York"))
        val l = legs(t).single()
        assertTrue(l.askShift); assertEquals(3, l.daysAway())
        assertFalse(legs(trip(stop(d0, 9, "America/New_York"))).single().askShift)
        // asked from the day before the flight, until answered
        val ls = legs(t)
        assertNull(B.question(ls, at(d0.minusDays(2), 12, west)))
        assertNotNull(B.question(ls, at(d0.minusDays(1), 12, west)))
        // on home time: no plan there and none on the way back
        val stay = legs(t, homeOn = d0.plusDays(4), ch = mapOf(l.key to BodyClock.Choice.HOME))
        assertEquals(1, stay.size)
        assertNull(B.question(stay, at(d0, 12, west)))
        assertNull(B.now(stay, at(d0.plusDays(1), 9, east)))
        assertNotNull(B.onHomeTime(stay, at(d0.plusDays(1), 9, east)))
        assertNull(B.onHomeTime(stay, at(d0.plusDays(9), 9, east)))
    }

    @Test fun nightsBeforeTheFlight() {
        val t = trip(stop(d0, 9, "America/New_York"))
        assertTrue(legs(t).single().nights.isEmpty())
        val l = legs(t, set = s.copy(preFrom = d0.minusDays(20))).single()
        assertEquals(listOf(3L, 2L, 1L), l.nights.map { d0.toEpochDay() - it.date.toEpochDay() })
        assertEquals(listOf("22:00", "21:00", "20:00"), l.nights.map { B.hm(it.bed) })
        assertEquals(listOf("06:00", "05:00", "04:00"), l.nights.map { B.hm(it.up) })
        assertTrue(l.days.isEmpty()); assertEquals("You should land already on local time", B.speed(l))
        // switched on the day before: one night, two days left there
        val late = legs(t, set = s.copy(preFrom = d0.minusDays(1))).single()
        assertEquals(1, late.nights.size); assertEquals(2, late.days.size)
        val n = B.now(listOf(l), at(d0.minusDays(3), 20, west))!!
        assertEquals(BodyClock.Stage.BEFORE, n.stage); assertEquals("22:00", B.hm(n.night!!.bed))
        assertNull(B.now(listOf(l), at(d0.minusDays(5), 20, west)))
        // going west: later nights
        val w = legs(trip(stop(d0, 9, "America/Los_Angeles")), set = s.copy(preFrom = d0.minusDays(9)), home = east).single()
        assertEquals(listOf("00:00", "01:00", "02:00"), w.nights.map { B.hm(it.bed) })
    }

    @Test fun whatShowsWhen() {
        val ls = legs(trip(stop(d0, 9, "America/New_York")))
        assertNull(B.now(ls, at(d0.minusDays(1), 12, west)))
        assertEquals(BodyClock.Stage.LANDING, B.now(ls, at(d0, 9, west))!!.stage)
        assertEquals(BodyClock.Stage.LANDING, B.now(ls, at(d0, 18, east))!!.stage)
        val day = B.now(ls, at(d0.plusDays(2), 8, east))!!
        assertEquals(BodyClock.Stage.DAY, day.stage); assertEquals(2, day.day!!.n)
        assertNull("caught up", B.now(ls, at(d0.plusDays(4), 8, east)))
        assertEquals(listOf(d0, d0.plusDays(1), d0.plusDays(2)), ls.single().lightDays())
    }

    @Test fun coffeeRunWindowAndReminders() {
        assertEquals("Fine now. None after 17:00", B.coffee(s, 9 * 60))
        assertEquals("None now: it's after 17:00", B.coffee(s, 18 * 60))
        assertEquals("18:30", B.hm(B.coffeeBy(s.copy(bed = 30))))
        val l = legs(trip(stop(d0, 9, "America/New_York"))).single(); val d = l.days[0]
        assertEquals(true, B.runLine(d, 7 * 60, 9 * 60 + 30)!!.second)
        assertEquals("Your run window (14:00–16:00) is outside the light time" to false, B.runLine(d, 14 * 60, 16 * 60))
        val r = B.reminders(l, d, s)
        assertEquals(listOf("Get outside 07:00–10:00", "Last coffee by 17:00"), r.map { it.second })
        assertEquals(listOf(7 to 0, 16 to 30), r.map { it.first.hour to it.first.minute })
        // nothing in quiet hours (bed at 05:00: the coffee time is 23:00)
        assertEquals(1, B.reminders(l, d, s.copy(bed = 5 * 60 + 30)).size)
    }
}
