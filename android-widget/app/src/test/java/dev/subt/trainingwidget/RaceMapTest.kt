package dev.subt.trainingwidget

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RaceMapTest {
    /** A line east along the equator, [m] metres long from [from]. */
    private fun line(from: Double, m: Double) = (0..50).map { LL(0.0, (from + m * it / 50) / 111195.0) }
    private fun kml(vararg l: List<LL>) = "<kml><Document>" + l.joinToString("") { "<Placemark><name>x</name><LineString><tessellate>1</tessellate><coordinates>\n" + it.joinToString("\n") { p -> "${p.lon},${p.lat},0" } + "\n</coordinates></LineString></Placemark>" } + "</Document></kml>"

    @Test fun theLineNearestTheRaceIsItsCourse() {
        val l = RaceMap.lines(kml(line(0.0, 5000.0), line(0.0, 10050.0), line(0.0, 21100.0)))
        assertEquals(3, l.size)
        assertEquals(10050.0, RouteProfile.length(RaceMap.pick(l, 10000.0)!!), 30.0)
        assertNull(RaceMap.pick(l, 42195.0))
        assertNull(RaceMap.pick(emptyList(), 5000.0))
    }
    @Test fun aCourseDrawnInPiecesIsJoined() {
        val l = listOf(line(0.0, 6000.0), line(6000.0, 4000.0).reversed())
        assertEquals(10000.0, RouteProfile.length(RaceMap.pick(l, 10000.0)!!), 30.0)
    }
    @Test fun badPointsAreLeftOut() {
        assertEquals(2, RaceMap.lines("<LineString><coordinates>1,2,0 x,y 200,95 1.1,2.1</coordinates></LineString>").single().size)
        assertTrue(RaceMap.lines("<html>not a map</html>").isEmpty())
    }
    @Test fun onlyRaceJoysOwnFile() {
        val at = "https://triperta-web1.racejoy.com/TRI_M2M15_CONTENT/KML/1-2.kml"
        assertEquals(at, RaceMap.joyKml("""if (f.endsWith(".kml")) load('$at');"""))
        assertEquals(at, RaceMap.joyKml("\"/TRI_M2M15_CONTENT/KML/1-2.kml\""))
        assertNull(RaceMap.joyKml("'https://example.com/a.kml'"))
        assertNull(RaceMap.joyKml("no map"))
    }
    @Test fun googleMapIds() {
        val id = "1AbCdEfGhIjKlMnOpQrStUvWxYz0"
        assertEquals(listOf(id), RaceMap.googleIds("""<a href="https://www.google.com/maps/d/u/0/viewer?ll=1,2&amp;mid=$id&amp;z=3">a</a> <iframe src="https://www.google.com/maps/d/embed?mid=$id">"""))
        assertTrue(RaceMap.googleIds("https://www.google.com/maps/place/Somewhere").isEmpty())
    }
    @Test fun theEventsOwnDay() {
        val b = """{"race":{"events":[{"event_id":7,"race_event_days_id":70},{"event_id":8,"race_event_days_id":71}]}}"""
        assertEquals(71L, RaceMap.dayId(b, 8)); assertNull(RaceMap.dayId(b, 9)); assertNull(RaceMap.dayId("[]", 9))
    }
    @Test fun climbFilter() {
        assertTrue(RaceMap.under(null, 0)); assertFalse(RaceMap.under(null, 200))
        assertTrue(RaceMap.under(150 * RGeo.M_PER_FT, 200)); assertFalse(RaceMap.under(250 * RGeo.M_PER_FT, 200))
        assertEquals("about +520 ft (158 m)", RaceMap.climbText(520 * RGeo.M_PER_FT))
    }
    @Test fun keptAndReadAgain() {
        val l = line(0.0, 5000.0)
        val p = RaceCourse.profile(l, l.map { null }) { q -> q.map { 10 + it.lon * 111195.0 * 0.03 } }!!
        val r = RaceMapStore.fromJson(RaceMapStore.toJson(p))!!
        assertEquals(p.upM!!, r.upM!!, 0.01); assertEquals(p.totalM, r.totalM, 40.0); assertEquals(p.pts.last().ele!!, r.pts.last().ele!!, 2.0)
        assertNull(RaceMapStore.fromJson(RaceMapStore.toJson(null)))
    }
}
