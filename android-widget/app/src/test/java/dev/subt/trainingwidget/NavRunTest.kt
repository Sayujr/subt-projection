package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos

/**
 * Navigation run screen, the pure parts: GPX parsing and the course file, turn detection, off-route distance and the way back, the
 * time-based turnaround, cue text, the battery estimate, OSM names, and the live tracker's spoken cues. Synthetic routes in metres around
 * an arbitrary point; no real place or person.
 */
class NavRunTest {
    private val lat0 = 40.0
    private val lon0 = -105.0

    private fun lat(dy: Double) = lat0 + dy / 110_540.0
    private fun lon(dx: Double) = lon0 + dx / (111_320.0 * cos(Math.toRadians(lat0)))
    private fun pt(dx: Double, dy: Double, ele: Double? = null, name: String? = null) = NavGpx.Pt(lat(dy), lon(dx), ele, name)

    /** East 300 m, then north 640 m climbing 58 m; a point every 10 m. */
    private fun lRoute(): List<NavGpx.Pt> {
        val pts = ArrayList<NavGpx.Pt>()
        for (i in 0..30) pts += pt(i * 10.0, 0.0, 100.0)
        for (j in 1..64) pts += pt(300.0, j * 10.0, 100.0 + 58.0 * j / 64)
        return pts
    }

    /** East 1,000 m and back the same way, flat. */
    private fun outBack(): List<NavGpx.Pt> {
        val pts = ArrayList<NavGpx.Pt>()
        for (i in 0..100) pts += pt(i * 10.0, 0.0, 50.0)
        for (i in 99 downTo 0) pts += pt(i * 10.0, 0.0, 50.0)
        return pts
    }

    // ---------------------------------------------------------------- GPX

    @Test fun parsesTrackWaypointsAndName() {
        val xml = """<?xml version="1.0"?>
            <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
              <wpt lat="40.001" lon="-105.002"><name>Turnaround</name></wpt>
              <wpt lat='40.0005' lon='-105.001'><name>No sidewalk · shoulder only</name><type>nosidewalk</type></wpt>
              <trk><name>Creek &amp; Ridge</name><trkseg>
                <trkpt lat="40.0" lon="-105.0"><ele>1600.5</ele><name>Elm Street</name></trkpt>
                <trkpt lon="-105.001" lat="40.0"/>
                <trkpt lat="40.0" lon="-105.001"/>
                <trkpt lat="40.001" lon="-105.002"><ele>1610</ele></trkpt>
              </trkseg></trk>
            </gpx>"""
        val r = NavGpx.parse(xml)
        assertEquals("Creek & Ridge", r.name)
        assertEquals("duplicate point merged", 3, r.pts.size)
        assertEquals(1600.5, r.pts[0].ele!!, 1e-9)
        assertEquals("Elm Street", r.pts[0].name)
        assertNull(r.pts[1].ele)
        assertEquals(-105.001, r.pts[1].lon, 1e-9)
        assertEquals(2, r.wpts.size)
        assertTrue(NavMarks.isTurnaround(r.wpts[0]))
        assertTrue(NavMarks.isNoSidewalk(r.wpts[1]))
    }

    @Test fun routePointsWhenNoTrack() {
        val r = NavGpx.parse("<gpx><rte><name>R</name><rtept lat=\"1\" lon=\"2\"/><rtept lat=\"1.001\" lon=\"2\"/></rte></gpx>")
        assertEquals("R", r.name)
        assertEquals(2, r.pts.size)
    }

    @Test fun courseRoundTrips() {
        val pts = lRoute()
        val xml = NavGpx.course("Test <run>", pts, listOf(NavGpx.Wpt(pts[10].lat, pts[10].lon, "Turnaround", "turnaround", null)))
        val r = NavGpx.parse(xml)
        assertEquals("Test <run>", r.name)
        assertEquals(pts.size, r.pts.size)
        assertEquals(pts.last().ele!!, r.pts.last().ele!!, 0.05)
        assertEquals(pts[7].lat, r.pts[7].lat, 1e-6)
        assertTrue(NavMarks.isTurnaround(r.wpts.single()))
    }

    // ---------------------------------------------------------------- turns

    @Test fun findsTheLeftTurnOnly() {
        val line = NavLine(lRoute())
        assertEquals(940.0, line.total, 2.0)
        val turns = NavTurns.detect(line)
        assertEquals(1, turns.size)
        assertEquals(300.0, turns[0].along, 5.0)
        assertFalse(turns[0].right)
        assertEquals("Left", NavText.action(turns[0]))
    }

    @Test fun gentleCurveIsNoTurn() {
        // 2° per 10 m: a long bend, never 35° over 40 m
        val pts = ArrayList<NavGpx.Pt>()
        var x = 0.0; var y = 0.0; var h = 90.0
        for (i in 0..60) { pts += pt(x, y); x += 10 * Math.sin(Math.toRadians(h)); y += 10 * Math.cos(Math.toRadians(h)); h -= 2 }
        assertTrue(NavTurns.detect(NavLine(pts)).isEmpty())
    }

    @Test fun bendOnSameWayAtNoJunctionIsSkipped() {
        // a 45° bend
        val pts = ArrayList<NavGpx.Pt>()
        for (i in 0..20) pts += pt(i * 10.0, 0.0)
        for (j in 1..20) pts += pt(200.0 + j * 7.07, j * 7.07)
        val line = NavLine(pts)
        assertEquals(1, NavTurns.detect(line).size)
        val names = List(line.n) { "Creek Path" }
        val junction = List(line.n) { false }
        assertTrue(NavTurns.detect(line, names, junction).isEmpty())
        val t = NavTurns.detect(line, names, List(line.n) { true }).single()
        assertNull("staying on the same way: no 'onto'", t.name)
        assertEquals("Bear left", NavText.action(t))
    }

    // ---------------------------------------------------------------- off route

    @Test fun offRouteDistanceAndAlong() {
        val line = NavLine(lRoute())
        val f = line.locate(lat(40.0), lon(120.0), null)
        assertEquals(40.0, f.off, 0.5)
        assertEquals(120.0, f.along, 0.5)
    }

    @Test fun outAndBackPrefersTheHalfYouAreOn() {
        val line = NavLine(outBack())
        assertTrue(line.isOutAndBack())
        assertEquals(1000.0, line.farthestAlong(), 1.0)
        val out = line.locate(lat(0.0), lon(300.0), 290.0)
        assertEquals(300.0, out.along, 1.0)
        val back = line.locate(lat(0.0), lon(300.0), 1690.0)
        assertEquals(1700.0, back.along, 1.0)
        assertFalse(NavLine(lRoute()).isOutAndBack())
    }

    @Test fun offRouteTextSaysWhichWay() {
        assertEquals("Turn around, path is behind you on the right", NavText.offRoute(12.0, 160.0, "SW").second)
        assertEquals("Turn around, path is behind you on the left", NavText.offRoute(12.0, -170.0, "SW").second)
        assertEquals("Path is on your left", NavText.offRoute(12.0, -90.0, "W").second)
        assertEquals("Path is ahead of you", NavText.offRoute(12.0, 10.0, "N").second)
        assertEquals("Path is 40 ft (12 m) to the SW", NavText.offRoute(12.0, null, "SW").second)
        assertEquals("Off route · 40 ft (12 m)", NavText.offRoute(12.0, null, "SW").first)
        assertEquals("Off route. Turn around, path is behind you on the right.", NavText.spokenOff("Turn around, path is behind you on the right"))
    }

    @Test fun offRouteAlertsAfterTenSeconds() {
        val pts = ArrayList<NavGpx.Pt>(); for (i in 0..100) pts += pt(i * 10.0, 0.0)
        val line = NavLine(pts)
        val tr = NavTracker(line, emptyList(), null, line.total, emptyList(), null, null, 0L)
        assertTrue(tr.update(lat(0.0), lon(0.0), 5f, 0L, 90.0).second.isEmpty())
        var saidAt = -1
        for (s in 1..15) {
            val (st, say) = tr.update(lat(40.0), lon(100.0), 5f, s * 1000L, 90.0)
            if (say.any { it.startsWith("Off route.") }) { saidAt = s; assertTrue(st.offRoute); assertEquals("Path is on your right", st.offBody) }
            if (s <= 10) assertFalse("not before 10 s off (s=$s)", st.offRoute)
        }
        assertEquals(11, saidAt)
        val (back, say) = tr.update(lat(2.0), lon(110.0), 5f, 16_000L, 90.0)
        assertFalse(back.offRoute)
        assertEquals(listOf("Back on route."), say)
    }

    // ---------------------------------------------------------------- cues

    @Test fun cueText() {
        assertEquals("200 ft (60 m)", NavText.short(60.0))
        assertEquals("0.4 mi (0.6 km)", NavText.short(0.4 * 1609.344))
        assertEquals("200 feet", NavText.spokenDist(62.0))
        val line = NavLine(lRoute())
        val t = NavTurn(300.0, -90.0, "Rogue Valley Trail")
        val then = NavText.thenLine(line, t, null)
        assertEquals("then 0.4 mi (0.6 km) climb · 9%", then)
        assertEquals("spoken in miles only", "then 0.4 miles climb at 9 percent", NavText.spokenThen(then))
        val (a, b, c) = NavText.banner(60.0, t, then)
        assertEquals("In 200 ft (60 m)", a)
        assertEquals("Left onto Rogue Valley Trail", b)
        assertEquals("then 0.4 mi (0.6 km) climb · 9%", c)
        assertEquals("In 200 feet, left onto Rogue Valley Trail, then 0.4 miles climb at 9 percent.", NavText.spokenAhead(60.0, t, then))
        assertEquals("Left now onto Rogue Valley Trail.", NavText.spokenAt(t))
        assertEquals("↰", NavText.glyph(t))
        assertEquals("then right", NavText.thenLine(NavLine(outBack()), NavTurn(100.0, -90.0, null), NavTurn(200.0, 80.0, null)))
    }

    @Test fun trackerSpeaksBeforeAndAtTheTurnAndAtTheEnd() {
        val line = NavLine(lRoute())
        val turns = listOf(NavTurn(300.0, -90.0, "Oak Trail"))
        val tr = NavTracker(line, turns, null, line.total, emptyList(), null, 3.0, 0L)
        val said = ArrayList<Pair<Double, String>>()
        var t = 0L
        var a = 0.0
        while (a <= line.total) {
            val p = line.llAt(a)
            val (st, say) = tr.update(p.lat, p.lon, 5f, t, line.headingAt(a))
            say.forEach { said += st.alongM to it }
            a += 3.0; t += 1000
        }
        val ahead = said.first { it.second.startsWith("In ") }
        assertTrue("ahead cue ~60 m before: ${ahead.first}", ahead.first in 230.0..240.0)
        assertTrue(ahead.second, ahead.second.startsWith("In 200 feet, left onto Oak Trail"))
        val at = said.first { it.second.startsWith("Left now") }
        assertTrue(at.first in 285.0..300.0)
        assertTrue(said.any { it.second == "End of route. Nice run." })
        assertEquals("each cue once", 3, said.size)
    }

    @Test fun trackerTurnaroundOnOutAndBackAndEnd() {
        val line = NavLine(outBack())
        val tr = NavTracker(line, NavTurns.detect(line), line.farthestAlong(), line.total, emptyList(), null, 3.0, 0L)
        val said = ArrayList<Pair<Double, String>>()
        var a = 0.0; var t = 0L
        while (a <= line.total) {
            val p = line.llAt(a)
            val (st, say) = tr.update(p.lat, p.lon, 5f, t, null)
            say.forEach { said += st.alongM to it }
            a += 3.0; t += 1000
        }
        val ta = said.single { it.second.startsWith("Turnaround") }
        assertEquals(1000.0, ta.first, 20.0)
        assertTrue(said.any { it.second.startsWith("End of route") })
        assertFalse("the U-turn is the turnaround cue, not a turn", said.any { it.second.contains("U-turn") })
        assertEquals(2000.0, tr.last!!.doneM, 30.0)
    }

    @Test fun earlyTurnFollowsTheWayBack() {
        val line = NavLine(outBack())
        val tr = NavTracker(line, emptyList(), line.farthestAlong(), line.total, emptyList(), null, 3.0, 0L)
        var t = 0L
        for (x in 0..400 step 5) { tr.update(lat(0.0), lon(x.toDouble()), 5f, t, 90.0); t += 1000 }
        var st: NavTracker.State? = null
        for (x in 395 downTo 200 step 5) { st = tr.update(lat(0.0), lon(x.toDouble()), 5f, t, 270.0).first; t += 1000 }
        assertEquals("on the way back", 1800.0, st!!.alongM, 5.0)
        assertEquals("to end", st.targetLabel)
        assertEquals(200.0, st.targetM!!, 5.0)
    }

    // ---------------------------------------------------------------- loops

    /** A 2 km square loop, back to its first point. */
    private fun square(): List<NavGpx.Pt> {
        val p = ArrayList<NavGpx.Pt>()
        for (i in 0..50) p += pt(i * 10.0, 0.0); for (i in 1..50) p += pt(500.0, i * 10.0)
        for (i in 49 downTo 0) p += pt(i * 10.0, 500.0); for (i in 49 downTo 0) p += pt(0.0, i * 10.0)
        return p
    }

    @Test fun aLoopDoesNotEndAtItsStart() {
        val line = NavLine(square())
        assertTrue(line.isLoop()); assertFalse(NavLine(outBack()).isLoop()); assertFalse(NavLine(lRoute()).isLoop())
        val tr = NavTracker(line, emptyList(), null, line.total, emptyList(), null, 3.0, 0L)
        val said = ArrayList<Pair<Double, String>>()
        var t = 0L
        fun go(x: Double, y: Double) { val (st, say) = tr.update(lat(y), lon(x), 5f, t, null); say.forEach { said += st.doneM to it }; t += 1000 }
        // waiting at the start, the first fixes 60 m off on the side the loop comes back on
        for (i in 0..20) go(-60.0 + i, 20.0)
        for (i in 0..20) go(-40.0 + 2 * i, 20.0 - i)
        assertFalse(said.any { it.second.startsWith("End of route") })
        assertTrue("near the start: ${tr.last!!.alongM}", tr.last!!.alongM < 200)
        var a = 0.0
        while (a < line.total * 0.9) { val p = line.llAt(a); val (st, say) = tr.update(p.lat, p.lon, 5f, t, null); say.forEach { said += st.doneM to it }; a += 3; t += 1000 }
        assertFalse(said.any { it.second.startsWith("End of route") })
        assertEquals(line.total * 0.9, tr.last!!.alongM, 40.0)
        while (a <= line.total) { val p = line.llAt(a); val (st, say) = tr.update(p.lat, p.lon, 5f, t, null); say.forEach { said += st.doneM to it }; a += 3; t += 1000 }
        assertEquals("ends once, at the end", 1, said.count { it.second.startsWith("End of route") })
        assertTrue(said.single { it.second.startsWith("End of route") }.first > line.total * 0.9)
    }

    // ---------------------------------------------------------------- time-based turnaround

    @Test fun timeTurnaroundFlat() {
        val pts = ArrayList<NavGpx.Pt>(); for (i in 0..500) pts += pt(i * 10.0, 0.0, 10.0)
        val line = NavLine(pts)
        // 50 min at 2.5 m/s: 7.5 km in all, so turn at 3.75 km
        val p = NavTime.plan(line, 0.0, 0.0, 3000.0, 2.5, line.total)
        assertEquals(3750.0, p.turnAt, 1.0)
        assertFalse(p.turnNow)
        // 1 km out after 400 s at the same pace: still 3.75 km
        assertEquals(3750.0, NavTime.plan(line, 1000.0, 400.0, 3000.0, 2.5, line.total).turnAt, 1.0)
        // behind plan: turn now
        val late = NavTime.plan(line, 2000.0, 2300.0, 3000.0, 2.5, line.total)
        assertTrue(late.turnNow)
        assertEquals(2000.0, late.turnAt, 0.1)
        // never past the route's own turnaround
        assertEquals(2000.0, NavTime.plan(line, 0.0, 0.0, 9000.0, 2.5, 2000.0).turnAt, 0.1)
    }

    @Test fun timeTurnaroundCountsTheClimb() {
        // the way out climbs 50 m over the first 1 km (the way back descends it); climbing costs time going out only
        val pts = ArrayList<NavGpx.Pt>(); for (i in 0..500) pts += pt(i * 10.0, 0.0, if (i <= 100) i * 0.5 else 50.0)
        val line = NavLine(pts)
        assertEquals(50.0, line.up.last(), 2.1)
        val p = NavTime.plan(line, 0.0, 0.0, 3000.0, 2.5, line.total)
        // 2x + 8*50 = 7500 → x = 3550
        assertEquals(3550.0, p.turnAt, 20.0)
        assertNull(NavTime.flatSpeed(100.0, 0.0, 60.0))
        assertEquals(2.5, NavTime.flatSpeed(500.0, 0.0, 200.0)!!, 1e-9)
    }

    // ---------------------------------------------------------------- battery, share, marks

    @Test fun batteryCheck() {
        assertEquals("GPS good · battery 64% · enough for 1h30" to true, NavBattery.check(64, 8f, 90))
        val (low, ok) = NavBattery.check(20, 8f, 90)
        assertEquals("GPS good · battery 20% · only enough for about 50m", low)
        assertFalse(ok)
        assertEquals("GPS weak", NavBattery.gpsWord(60f))
        assertFalse(NavBattery.check(80, null, 60).second)
        assertEquals(0.0, NavBattery.hoursLeft(5), 1e-9)
    }

    @Test fun shareText() {
        val link = NavShare.mapLink(LL(40.0, -105.0), LL(40.01, -105.0), LL(40.0, -105.0))
        assertTrue(link.contains("origin=40.00000,-105.00000"))
        assertTrue(link.contains("waypoints=40.01000,-105.00000"))
        val txt = NavShare.text("Creek run", 11587.0, "16:58", link, "17:28")
        assertTrue(txt.contains("7.2 mi (11.6 km)"))
        assertTrue(txt.contains("Back about 16:58"))
        assertTrue(txt.contains("not back by 17:28"))
        assertFalse(NavShare.text("Creek run", 11587.0, "16:58", link, null).contains("check in"))
    }

    @Test fun marksFromWaypoints() {
        val pts = outBack()
        val line = NavLine(pts)
        val wpts = listOf(
            NavGpx.Wpt(lat(0.0), lon(980.0), "turnaround", null, null),
            NavGpx.Wpt(lat(0.0), lon(200.0), "No sidewalk", null, null),
            NavGpx.Wpt(lat(0.0), lon(350.0), "Sidewalk again", null, null),
        )
        assertEquals(980.0, NavMarks.turnaroundAlong(line, wpts)!!, 2.0)
        assertEquals(line.total, NavMarks.endAlong(line, wpts), 0.1)
        val s = NavMarks.stretches(line, wpts).single()
        assertEquals(200.0, s.start, 2.0)
        assertEquals(350.0, s.end, 2.0)
        assertEquals("In 200 ft (60 m): 0.1 mi (0.2 km) no sidewalk", NavText.noSidewalk(s, 60.0))
    }

    // ---------------------------------------------------------------- OSM names

    private fun way(id: Long, tags: Map<String, String>, vararg xy: Pair<Double, Double>) =
        Osm.Way(id, LongArray(xy.size) { id * 100 + it }, xy.map { lat(it.second) }.toDoubleArray(), xy.map { lon(it.first) }.toDoubleArray(), tags)

    @Test fun osmNamesSurfacesAndJunctions() {
        val line = NavLine(lRoute())
        val elm = way(1, mapOf("highway" to "residential", "name" to "Elm Street", "sidewalk" to "no", "shoulder" to "yes"),
            0.0 to 0.0, 50.0 to 0.0, 100.0 to 0.0, 150.0 to 0.0, 200.0 to 0.0, 250.0 to 0.0, 300.0 to 0.0)
        val oak = way(2, mapOf("highway" to "path", "name" to "Oak Trail", "surface" to "dirt"),
            300.0 to 0.0, 300.0 to 200.0, 300.0 to 400.0, 300.0 to 640.0)
        val far = way(3, mapOf("highway" to "residential", "name" to "Far Away Road"), 5000.0 to 5000.0, 5100.0 to 5000.0)
        val a = NavOsm.annotate(line, listOf(elm, oak, far))
        assertEquals("Elm Street", a.names[5])
        assertEquals("Oak Trail", a.names[30])
        assertEquals("Oak Trail", a.names[50])
        assertEquals(false, a.unpaved[5])
        assertEquals(true, a.unpaved[50])
        assertEquals(true, a.junction[30])
        assertEquals(false, a.junction[15])
        assertNull(a.junction[16])
        assertFalse(a.names.contains("Far Away Road"))
        val turn = NavTurns.detect(line, a.names, a.junction).single()
        assertEquals("Left onto Oak Trail", NavText.turnLine(turn))
        val s = NavOsm.stretches(line, a).single()
        assertEquals(0.0, s.start, 1.0)
        assertEquals(300.0, s.end, 1.0)
        assertEquals("No sidewalk · shoulder only", s.label)
        assertNotNull(NavOsm.noWalk(elm))
        assertTrue(abs(line.total - 940.0) < 2)
    }
}
