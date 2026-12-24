package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos

/**
 * Phone navigation's safety rules (pure): the GPS hard stops, the GPS state line, unspoken-cue kinds and how long they stay worth
 * saying, the check-in reminder time, and the log text with nothing personal in it. Made-up points and times only.
 */
class NavSafetyTest {
    private val lat0 = 40.0
    private val lon0 = -105.0
    private fun lat(dy: Double) = lat0 + dy / 110_540.0
    private fun lon(dx: Double) = lon0 + dx / (111_320.0 * cos(Math.toRadians(lat0)))
    private val MIN = 60_000L

    // ---------------------------------------------------------------- hard stops

    @Test fun carriesOnWhileMovingWithFixes() {
        val start = 1_000_000L
        assertNull(NavStops.decide(start + 30 * MIN, start, 60, start + 30 * MIN - 1000, start + 29 * MIN))
    }

    @Test fun stopsWithNoFixFor5Min() {
        val start = 1_000_000L
        // never a fix: 5 min from the start
        assertNull(NavStops.decide(start + 4 * MIN, start, 60, null, start))
        assertEquals(NavStops.Reason.NO_FIX, NavStops.decide(start + 5 * MIN, start, 60, null, start))
        // fixes stopped coming
        assertEquals(NavStops.Reason.NO_FIX, NavStops.decide(start + 20 * MIN, start, 60, start + 15 * MIN, start + 15 * MIN))
        assertNull(NavStops.decide(start + 19 * MIN, start, 60, start + 15 * MIN, start + 15 * MIN))
    }

    @Test fun stopsWhenNotMovingFor10Min() {
        val start = 1_000_000L
        val now = start + 40 * MIN
        assertEquals(NavStops.Reason.NOT_MOVING, NavStops.decide(now, start, 60, now - 1000, now - 10 * MIN))
        assertNull(NavStops.decide(now, start, 60, now - 1000, now - 9 * MIN))
    }

    @Test fun stopsAnHourPastThePlanOr4hWithNone() {
        val start = 1_000_000L
        assertEquals(60 * MIN + 60 * MIN, NavStops.limitMs(60))
        assertEquals(4 * 60 * MIN, NavStops.limitMs(null))
        assertEquals(4 * 60 * MIN, NavStops.limitMs(0))
        val t1 = start + 120 * MIN
        assertEquals(NavStops.Reason.PAST_PLAN, NavStops.decide(t1, start, 60, t1 - 500, t1 - MIN))
        assertNull(NavStops.decide(t1 - 1, start, 60, t1 - 500, t1 - MIN))
        val t2 = start + 240 * MIN
        assertEquals(NavStops.Reason.MAX_TIME, NavStops.decide(t2, start, null, t2 - 500, t2 - MIN))
        assertNull(NavStops.decide(t2 - 1, start, null, t2 - 500, t2 - MIN))
        assertEquals("1h past your planned time", NavStops.Reason.PAST_PLAN.text)
    }

    @Test fun stillTracksMovingOver30m() {
        val st = NavStops.Still(0L)
        st.feed(lat(0.0), lon(0.0), 5f, 1_000L)
        assertEquals(1_000L, st.sinceMs)
        st.feed(lat(10.0), lon(10.0), 5f, 60_000L)           // 14 m: still
        assertEquals(1_000L, st.sinceMs)
        st.feed(lat(0.0), lon(200.0), 80f, 120_000L)         // far but a poor fix: ignored
        assertEquals(1_000L, st.sinceMs)
        st.feed(lat(0.0), lon(40.0), 5f, 180_000L)           // 40 m: moved
        assertEquals(180_000L, st.sinceMs)
        st.feed(lat(0.0), lon(75.0), 40f, 240_000L)          // 35 m but accuracy 40 m: jitter, not moving
        assertEquals(180_000L, st.sinceMs)
    }

    @Test fun gpsStateLine() {
        assertEquals(NavStops.Gps.OFF, NavStops.gps(100_000L, 99_000L, providerOff = true))
        assertEquals(NavStops.Gps.WAITING, NavStops.gps(100_000L, null, false))
        assertEquals(NavStops.Gps.OK, NavStops.gps(100_000L, 90_000L, false))
        assertEquals(NavStops.Gps.WEAK, NavStops.gps(100_000L, 84_000L, false))
        assertEquals("Weak GPS · last fix 40 s ago", NavStops.gpsLine(NavStops.Gps.WEAK, 100_000L, 60_000L))
        assertTrue(NavStops.gpsLine(NavStops.Gps.OFF, 0L, null)!!.startsWith("GPS is off"))
        assertNull(NavStops.gpsLine(NavStops.Gps.OK, 0L, 0L))
    }

    // ---------------------------------------------------------------- unspoken cues

    @Test fun cueKinds() {
        val left = NavTurn(500.0, -90.0, "Elm Path")
        assertEquals(NavCues.Kind.TURN, NavCues.kind(NavText.spokenAhead(60.0, left, null)))
        assertEquals(NavCues.Kind.TURN, NavCues.kind(NavText.spokenAt(left)))
        assertEquals(NavCues.Kind.OFF_ROUTE, NavCues.kind(NavText.spokenOff("Path is on your left")))
        assertEquals(NavCues.Kind.TURNAROUND, NavCues.kind("Turnaround. Head back the way you came."))
        assertEquals(NavCues.Kind.TURNAROUND, NavCues.kind("Time to turn around, to be back on plan. Head back the way you came."))
        assertEquals(NavCues.Kind.BACK_ON, NavCues.kind("Back on route."))
        assertEquals(NavCues.Kind.TURN, NavCues.kind("Back on route. In 200 feet, turn left."))
        assertEquals(NavCues.Kind.OTHER, NavCues.kind("End of route. Nice run."))
        assertEquals(NavCues.Kind.OTHER, NavCues.kind("Heads up, 0.2 miles with no sidewalk ahead. Keep to the left, facing traffic."))
        // a made-up name with "now" inside a word isn't a turn-now cue
        assertEquals(NavCues.Kind.OTHER, NavCues.kind("End of route at Snowfield. Nice run."))
        // distinct vibrations for the three cue types
        val p = listOf(NavCues.Kind.TURN, NavCues.Kind.OFF_ROUTE, NavCues.Kind.TURNAROUND).map { NavCues.pattern(it).toList() }
        assertEquals(3, p.toSet().size)
    }

    @Test fun cueRelevance() {
        val t0 = 50_000L
        val turn = NavCues.Cue(NavCues.Kind.TURN, "In 200 feet, turn left.", t0, 500.0)
        assertTrue(NavCues.relevant(turn, t0 + 3_000, 450.0, false))
        assertTrue(NavCues.relevant(turn, t0 + 3_000, 507.0, false))
        assertFalse("passed the turn", NavCues.relevant(turn, t0 + 3_000, 510.0, false))
        assertFalse("too old", NavCues.relevant(turn, t0 + 10_001, 450.0, false))
        assertTrue(NavCues.relevant(turn, t0 + 10_000, 450.0, false))
        val off = NavCues.Cue(NavCues.Kind.OFF_ROUTE, "Off route. Path is ahead of you.", t0, null)
        assertTrue(NavCues.relevant(off, t0 + 6_000, 300.0, offRoute = true))
        assertFalse("back on route", NavCues.relevant(off, t0 + 6_000, 300.0, offRoute = false))
        val back = NavCues.Cue(NavCues.Kind.BACK_ON, "Back on route.", t0, null)
        assertFalse(NavCues.relevant(back, t0 + 1_000, 300.0, offRoute = true))
        val ta = NavCues.Cue(NavCues.Kind.TURNAROUND, "Turnaround.", t0, null)
        assertTrue(NavCues.relevant(ta, t0 + 9_000, null, false))
        assertFalse(NavCues.relevant(ta, t0 + 11_000, null, false))
    }

    // ---------------------------------------------------------------- check-in reminder

    @Test fun checkInTimedFromTheStart() {
        val start = 10_000_000L
        assertEquals(start + (75 + 30) * MIN, NavCheckInTime.dueAt(start, 75))
        assertEquals(start + 75 * MIN, NavCheckInTime.finishAt(start, 75))
        assertEquals(start + 30 * MIN, NavCheckInTime.dueAt(start, -5))
    }

    @Test fun checkInAfterAReboot() {
        val now = 50_000_000L
        assertEquals(NavCheckInTime.Rearm.NONE, NavCheckInTime.rearm(0L, false, now))
        assertEquals(NavCheckInTime.Rearm.ALARM, NavCheckInTime.rearm(now + MIN, false, now))
        assertEquals(NavCheckInTime.Rearm.POST_NOW, NavCheckInTime.rearm(now - 30 * MIN, false, now))
        assertEquals(NavCheckInTime.Rearm.NONE, NavCheckInTime.rearm(now - 30 * MIN, true, now))
        assertEquals(NavCheckInTime.Rearm.NONE, NavCheckInTime.rearm(now - 3 * 60 * MIN, false, now))
    }

    // ---------------------------------------------------------------- logs

    @Test fun logsHoldNothingPersonal() {
        assertEquals("/api/v3/athletes/…/routes", NavLogText.stravaPath("/api/v3/athletes/12345678/routes"))
        assertEquals("GET www.example.com/api/v3/athletes/…/routes?page=2&per_page=50 -> 200",
            NavLogText.stravaRequest("GET", "www.example.com", "/api/v3/athletes/987/routes", "page=2&per_page=50", 200))
        assertEquals("/api/v3/athlete", NavLogText.stravaPath("/api/v3/athlete"))
        val tile = NavLogText.tileRequest("tiles.example.com", 14, 200)
        assertEquals("GET tiles.example.com (terrain tile, zoom 14) -> 200", tile)
        assertEquals("23 chars", NavLogText.spoken("Turn left onto Elm Path"))
        assertFalse(NavLogText.spoken("Turn left onto Elm Path").contains("Elm"))
    }
}
