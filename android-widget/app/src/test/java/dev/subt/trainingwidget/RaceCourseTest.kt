package dev.subt.trainingwidget

import dev.subt.trainingwidget.RaceWeek.Segment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin

/** The course beside the race power plan: climbs, splitting and reading a GPX file, on invented courses in the open sea. */
class RaceCourseTest {
    private val mi = RGeo.M_PER_MI

    /** Heights every 20 m through (mile, metres) corners. */
    private fun shape(vararg c: Pair<Double, Double>, noise: (Int) -> Double = { 0.0 }): Pair<DoubleArray, DoubleArray> {
        val n = (c.last().first * mi / 20).toInt() + 1
        val d = DoubleArray(n) { it * 20.0 }
        val e = DoubleArray(n) { i ->
            val m = d[i] / mi
            val k = (1 until c.size).firstOrNull { m <= c[it].first } ?: c.lastIndex
            val (m0, e0) = c[k - 1]; val (m1, e1) = c[k]
            e0 + (e1 - e0) * ((m - m0) / (m1 - m0)).coerceIn(0.0, 1.0) + noise(i)
        }
        return d to e
    }
    private fun climbs(s: Pair<DoubleArray, DoubleArray>) = RaceCourse.climbs(s.first, s.second)

    @Test fun aFlatCourseHasNoClimbs() {
        assertEquals(emptyList<RaceCourse.Climb>(), climbs(shape(0.0 to 10.0, 6.0 to 10.0)))
        assertEquals(emptyList<RaceCourse.Climb>(), RaceCourse.climbs(DoubleArray(0), DoubleArray(0)))
    }

    @Test fun noiseIsNotClimbing() {
        for (seed in 1L..20L) {
            val r = Random(seed)
            assertEquals("seed $seed", emptyList<RaceCourse.Climb>(), climbs(shape(0.0 to 10.0, 13.0 to 10.0, noise = { r.nextDouble() * 6 - 3 })))
        }
        // a slow wave of a GPS height drifting ±5 m
        assertEquals(emptyList<RaceCourse.Climb>(), climbs(shape(0.0 to 10.0, 13.0 to 10.0, noise = { 5 * sin(it * 20.0 / 2000 * 2 * PI) })))
    }

    @Test fun oneClimbWhereItIs() {
        for (noise in listOf(0.0, 2.0)) {
            val r = Random(3)
            val l = climbs(shape(0.0 to 20.0, 15.5 to 20.0, 17.0 to 84.0, 18.0 to 20.0, 26.2 to 20.0, noise = { (r.nextDouble() * 2 - 1) * noise }))
            assertEquals(1, l.size)
            assertEquals(15.5, l[0].fromMi, 0.11); assertEquals(17.0, l[0].toMi, 0.11)
            assertEquals(64.0, l[0].gainM, 4.0); assertEquals(0.027, l[0].grade, 0.002)
        }
    }

    @Test fun flatRoadBeforeAndAfterIsNotPartOfIt() {
        // 3 mi at 0.8% lead into the climb, and 2 mi at 0.5% follow it
        val l = climbs(shape(0.0 to 0.0, 3.0 to 38.6, 3.8 to 90.1, 5.8 to 106.2))
        assertEquals(1, l.size)
        assertEquals(3.0, l[0].fromMi, 0.11); assertEquals(3.8, l[0].toMi, 0.11)
    }

    @Test fun climbsAtTheStartAndTheEnd() {
        val l = climbs(shape(0.0 to 10.0, 0.8 to 50.0, 2.0 to 10.0, 5.5 to 10.0, 6.2 to 45.0))
        assertEquals(2, l.size)
        assertEquals(0.0, l[0].fromMi, 0.05); assertEquals(0.8, l[0].toMi, 0.11)
        assertEquals(5.5, l[1].fromMi, 0.11); assertEquals(6.2, l[1].toMi, 0.05)
    }

    @Test fun aShortDipDoesNotSplitAClimbALongOneDoes() {
        val short = climbs(shape(0.0 to 10.0, 2.0 to 10.0, 2.6 to 45.0, 2.7 to 40.0, 3.3 to 75.0, 5.0 to 10.0))
        assertEquals(1, short.size)
        assertEquals(2.0, short[0].fromMi, 0.11); assertEquals(3.3, short[0].toMi, 0.11)
        assertEquals(1, climbs(shape(0.0 to 10.0, 2.0 to 10.0, 2.3 to 25.0, 2.37 to 22.0, 2.67 to 37.0, 5.0 to 10.0)).size)
        assertEquals("half a mile down between them", 2, climbs(shape(0.0 to 10.0, 2.0 to 10.0, 2.6 to 45.0, 3.1 to 25.0, 3.7 to 60.0, 6.0 to 10.0)).size)
        assertEquals("half a mile of flat between them", 2, climbs(shape(0.0 to 10.0, 2.0 to 10.0, 2.6 to 45.0, 3.1 to 45.0, 3.7 to 80.0, 6.0 to 10.0)).size)
    }

    @Test fun tooShortTooLowOrTooGentleIsNoClimb() {
        assertEquals("0.15 mi", 0, climbs(shape(0.0 to 10.0, 2.0 to 10.0, 2.15 to 30.0, 2.3 to 10.0, 4.0 to 10.0)).size)
        assertEquals("30 ft", 0, climbs(shape(0.0 to 10.0, 2.0 to 10.0, 2.27 to 19.0, 4.0 to 10.0)).size)
        assertEquals("1.5% for 3 mi", 0, climbs(shape(0.0 to 10.0, 2.0 to 10.0, 5.0 to 82.0, 8.0 to 10.0)).size)
    }

    // ---------------------------------------------------------------- your plan

    private val big = RaceCourse.Climb(15.5 * mi, 17.0 * mi, 64.0)
    private val small = RaceCourse.Climb(22.0 * mi, 23.0 * mi, 18.3)
    private val plan = listOf(Segment(0.0, 3.0, 285, 290, 160), Segment(3.0, 20.0, 290, 295, 168, "gel every 5"), Segment(20.0, 26.2, 290, 290, null, "then all in"))

    @Test fun climbsUnderYourParts() {
        val l = listOf(big, small)
        assertEquals("Mile 15.5–17: +210 ft (64 m)", big.text)
        assertEquals("Mile 15.5 to 17.0 (24.9 to 27.4 km)", big.where); assertEquals("2.7%", big.slope)
        assertEquals(listOf(emptyList(), listOf(big), listOf(small)), plan.map { RaceCourse.climbsIn(plan, it, l) })
        assertEquals(big, RaceCourse.bigOne(l)); assertNull(RaceCourse.bigOne(listOf(big))); assertNull(RaceCourse.bigOne(listOf(big, big.copy(gainM = 60.0))))
        assertEquals(listOf(small), RaceCourse.climbsOutside(plan.take(2), l))
        assertEquals(l, RaceCourse.climbsOutside(emptyList(), l))
        assertEquals("290–295 W", RaceCourse.planHere(plan, big))
        assertEquals("290–295 W, then 290 W", RaceCourse.planHere(plan, RaceCourse.Climb(19.5 * mi, 20.5 * mi, 40.0)))
        assertEquals("Not in your plan", RaceCourse.planHere(emptyList(), big))
        assertEquals(listOf(3.0, 20.0), RaceCourse.changes(plan, 26.2))
        assertEquals(1, RaceCourse.climbsIn(plan, plan[1], listOf(RaceCourse.Climb(19.9 * mi, 20.0 * mi, 13.0))).size)
    }

    @Test fun splittingLeavesTheWattsEmptyAndLosesNothing() {
        val n = RaceCourse.split(plan, big)!!
        assertEquals(listOf(plan[0], Segment(3.0, 15.5, 290, 295, 168, "gel every 5"), Segment(15.5, 17.0, null, null, 168), Segment(17.0, 20.0, 290, 295, 168, "gel every 5"), plan[2]), n)
        assertEquals("Set watts ›", n[2].watts); assertFalse(n[2].filled)
        assertEquals("Set watts ›", RaceCourse.planHere(n, big))
        assertNull("already its own part", RaceCourse.split(n, big))
        assertEquals("the next biggest is offered", small, RaceCourse.toSplit(n, listOf(big, small)))
        assertNull(RaceCourse.toSplit(RaceCourse.split(n, small)!!, listOf(big, small)))
        assertEquals("only the climb, no plan yet", listOf(Segment(15.5, 17.0, null, null)), RaceCourse.split(emptyList(), big))
    }

    @Test fun splittingAcrossAndAroundYourParts() {
        // across a boundary: both keep their side; the caps differ, so the climb gets none
        val a = RaceCourse.split(plan, RaceCourse.Climb(19.0 * mi, 21.0 * mi, 60.0))!!
        assertEquals(listOf(0.0 to 3.0, 3.0 to 19.0, 19.0 to 21.0, 21.0 to 26.2), a.map { it.fromMi to it.toMi })
        assertEquals("then all in", a[3].note); assertNull(a[2].hrCap); assertNull(a[2].loW)
        // a part you already made inside the climb stays
        val own = listOf(Segment(0.0, 5.0, 280, 280), Segment(5.0, 5.5, 300, 300, 170, "crest"), Segment(5.5, 10.0, 280, 285))
        val b = RaceCourse.split(own, RaceCourse.Climb(4.5 * mi, 6.0 * mi, 60.0))!!
        assertEquals(listOf(0.0 to 4.5, 4.5 to 5.0, 5.0 to 5.5, 5.5 to 6.0, 6.0 to 10.0), b.map { it.fromMi to it.toMi })
        assertEquals(own[1], b[2]); assertEquals(listOf(true, false, true, false, true), b.map { it.filled })
        // an edge near your own boundary uses it: no slivers
        assertEquals(listOf(0.0 to 3.0, 3.0 to 3.8, 3.8 to 20.0, 20.0 to 26.2), RaceCourse.split(plan, RaceCourse.Climb(3.1 * mi, 3.8 * mi, 40.0))!!.map { it.fromMi to it.toMi })
        // a short climb right across one boundary is still split
        assertEquals(1, RaceCourse.split(plan, RaceCourse.Climb(2.9 * mi, 3.1 * mi, 13.0))!!.count { !it.filled })
        for (x in listOf(a, b)) for (k in 1 until x.size) assertTrue("no overlaps", x[k].fromMi >= x[k - 1].toMi - 1e-9)
    }

    @Test fun aPartWithoutWattsCanBeKeptAndFilled() {
        val others = listOf(plan[0])
        val kept = RaceWeek.check("15.5", "17", "", "", "165", "steady", others, emptyOk = true).segment!!
        assertEquals(Segment(15.5, 17.0, null, null, 165, "steady"), kept)
        assertEquals(Segment(15.5, 17.0, 300, 300), RaceWeek.check("15.5", "17", "300", "", "", "", others, emptyOk = true).segment)
        assertNotNull("only the higher number", RaceWeek.check("15.5", "17", "", "300", "", "", others, emptyOk = true).error)
        assertNotNull("a new part needs watts", RaceWeek.check("15.5", "17", "", "", "", "", others).error)
        assertNotNull("still no overlaps", RaceWeek.check("2", "4", "", "", "", "", others, emptyOk = true).error)
    }

    @Test fun lengthMismatch() {
        assertEquals("Course is 25.4 mi (40.9 km), race is 26.2 mi (42.2 km)", RaceCourse.mismatch(25.4 * mi, 42195.0))
        assertNull(RaceCourse.mismatch(26.6 * mi, 42195.0)); assertNull(RaceCourse.mismatch(10_000.0, null))
        assertEquals(42195.0, RaceCourse.raceM(Race("2027-03-14", "Spring Marathon", "Run", "RACE_A"))!!, 0.0)
        assertEquals(15000.0, RaceCourse.raceM(Race("2027-03-14", "Spring Marathon", "Run", "RACE_A", distanceM = 15000.0))!!, 0.0)
        assertNull(RaceCourse.raceM(Race("2027-03-14", "Harbour Dash", "Run", "RACE_A")))
    }

    // ---------------------------------------------------------------- the track

    /** North from 0°, 0° (open sea), a point every 50 m. */
    private fun track(km: Double) = (0..(km * 20).toInt()).map { LL(it * 50 / 111_195.0, 0.0) }
    private val noMap: (List<LL>) -> List<Double?> = { l -> l.map { null } }

    @Test fun heightsFromTheFileElseTheMapElseNone() {
        val t = track(10.0)
        fun hill(i: Int) = if (i < 100) 10.0 else minOf(50.0, 10.0 + (i - 100) * 2.0)     // 4% from 5 km
        val p = RaceCourse.profile(t, t.indices.map { hill(it) }, { throw AssertionError("not asked") })!!
        assertEquals(RaceCourse.Heights.FILE, p.heights)
        assertEquals(10_000.0, p.totalM, 20.0); assertEquals(1, p.climbs.size); assertEquals(3.1, p.climbs[0].fromMi, 0.11)
        val route = RouteProfile.climbDrop(RouteProfile.smooth(RouteMatch.points(t, t.indices.map { hill(it) }).map { it.ele }, 1)).first
        assertEquals("the route map's own total", route, p.upM!!, 0.0)
        for (none in listOf(t.map { null }, t.map { 0.0 })) {
            assertEquals(RaceCourse.Heights.MAP, RaceCourse.profile(t, none) { l -> l.map { it.lat * 5000 } }!!.heights)
            val n = RaceCourse.profile(t, none, noMap)!!
            assertEquals(RaceCourse.Heights.NONE, n.heights); assertNull(n.upM); assertTrue(n.climbs.isEmpty()); assertEquals(10_000.0, n.totalM, 20.0)
        }
        assertNull(RaceCourse.profile(t.take(1), listOf(1.0), noMap))
        assertNull("points all over the world", RaceCourse.profile(listOf(LL(0.0, 0.0), LL(60.0, 120.0)), listOf(1.0, 2.0), noMap))
    }

    @Test fun scrubLabel() {
        val t = track(10.0)
        val p = RaceCourse.profile(t, t.map { 30.48 }, noMap)!!
        val i = p.indexAt(5 * mi)
        assertEquals(5 * mi, p.pts[i].d, 10.1)
        assertEquals(listOf("Mile 5.0 (8.0 km)", "100 ft (30 m) · flat", "290–295 W"), RaceCourse.scrub(p, plan, i).map { it.first })
        assertEquals("no watts yet", RaceCourse.scrub(p, listOf(Segment(3.0, 6.0, null, null)), i).last().first)
        assertEquals(2, RaceCourse.scrub(p, emptyList(), i).size)
        assertEquals(0, p.indexAt(-5.0)); assertEquals(p.pts.lastIndex, p.indexAt(1e9))
        assertEquals(5.0, RaceCourse.tick(26.2), 0.0)
    }

    // ---------------------------------------------------------------- GPX files

    private fun gpx(pts: String, head: String = "<name>Harbour Loop</name>") = "<?xml version=\"1.0\"?><gpx version=\"1.1\"><metadata>$head</metadata><trk><trkseg>$pts</trkseg></trk></gpx>"
    private fun pts(tag: String = "trkpt", n: Int = 40) = (0 until n).joinToString("") { "<$tag lat=\"${it * 0.001}\" lon=\"0.5\"><ele>${10 + it}</ele></$tag>" }
    private fun bad(t: String): String = try { RaceGpx.read(t.toByteArray()); "read" } catch (e: RaceGpx.Bad) { e.message!! }

    @Test fun readsATrackOrARoute() {
        val g = RaceGpx.read(gpx(pts()).toByteArray())
        assertEquals("Harbour Loop", g.name); assertEquals(40, g.pts.size); assertEquals(49.0, g.pts.last().ele!!, 0.0)
        // what is kept can be read by the app's own reader
        val back = RouteGpx.parse(g.gpx("A & B"))
        assertEquals("A & B", back.name); assertEquals(40, back.pts.size); assertEquals(10.0, back.ele[0]!!, 0.0)
        assertEquals(40, RaceGpx.read(gpx(pts("rtept"))).pts.size)
        val odd = "\uFEFF<!-- a > b --><x:gpx a='1>0'><x:trk><x:name><![CDATA[Tom's < 10K]]></x:name><x:trkseg><x:trkpt lon='0.5' lat='0.0'/><x:trkpt lon='0.5' lat='0.01'/></x:trkseg></x:trk></x:gpx>"
        assertEquals("Tom's < 10K", RaceGpx.read(odd).name); assertEquals(2, RaceGpx.read(odd).pts.size)
        assertEquals(40, RaceGpx.read(gpx(pts()).toByteArray(Charsets.UTF_16)).pts.size)
        assertNull("a waypoint's name isn't the route's", RaceGpx.read(gpx(pts(), "<wpt lat='1' lon='1'><name>Water</name></wpt>")).name)
    }

    @Test fun badFilesSayWhy() {
        assertEquals(RaceGpx.NOT_GPX, bad("")); assertEquals(RaceGpx.NOT_GPX, bad("hello")); assertEquals(RaceGpx.NOT_GPX, bad("<html><body>x</body></html>"))
        assertEquals(RaceGpx.NOT_GPX, bad("<!DOCTYPE gpx [<!ENTITY x SYSTEM \"file:///x\">]>" + gpx(pts())))
        assertEquals(RaceGpx.BROKEN, bad(gpx(pts()).dropLast(30))); assertEquals(RaceGpx.BROKEN, bad(gpx("<trkpt lat=\"0\" lon=\"0\"><trkpt lat=\"1\" lon=\"0\">")))
        assertEquals(RaceGpx.BROKEN, bad("<gpx><trk><trkpt lat=\"0"))
        assertEquals(RaceGpx.NO_TRACK, bad(gpx(""))); assertEquals(RaceGpx.NO_TRACK, bad(gpx("<trkpt lat=\"x\" lon=\"NaN\"/><trkpt lat=\"99\" lon=\"0\"/>")))
        assertEquals(RaceGpx.TOO_LONG, bad(gpx("<trkpt lat=\"0\" lon=\"0\"/><trkpt lat=\"50\" lon=\"100\"/>")))
        assertEquals(RaceGpx.TOO_BIG, try { RaceGpx.read(ByteArray(RaceGpx.MAX_BYTES + 1)); "" } catch (e: RaceGpx.Bad) { e.message })
    }

    @Test(timeout = 20_000) fun aHugeOrHostileFileDoesNotHang() {
        val open = "<gpx>" + "<trkpt lat=\"0\" lon=\"0\">".repeat(300_000)
        assertEquals(RaceGpx.BROKEN, bad(open))
        val many = StringBuilder()
        for (i in 0 until 120_000) many.append("<trkpt lat=\"").append(i * 0.00001).append("\" lon=\"0\"/>")
        val g = RaceGpx.read(gpx(many.toString()))
        assertTrue("${g.pts.size}", g.pts.size in 1000..21_000)
        assertEquals(1.19999, g.pts.last().lat, 1e-9)
    }

    @Test fun readingStopsAtTheCap() {
        val s = java.io.ByteArrayInputStream(ByteArray(300_000))
        assertEquals(300_000, RaceCourseStore.capped(java.io.ByteArrayInputStream(ByteArray(300_000)), 300_000).size)
        assertEquals(RaceGpx.TOO_BIG, try { RaceCourseStore.capped(s, 100_000); "" } catch (e: RaceGpx.Bad) { e.message })
    }
}
