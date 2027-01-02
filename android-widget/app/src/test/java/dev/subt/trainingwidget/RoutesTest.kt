package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos

/**
 * Where to run, the pure parts: sun position (NOAA), shade raycast, out-and-back distance, crossings, join points under access
 * limits, day / night ranking, rounding before any request, the Strava OAuth URL. Synthetic map data around a public park in Denver
 * (City Park); no real stay anywhere.
 */
class RoutesTest {
    private val lat0 = 39.7475
    private val lon0 = -104.9506

    /** A point [dx] m east and [dy] m north of the park. */
    private fun at(dx: Double, dy: Double) = LL(lat0 + dy / 110_540.0, lon0 + dx / (111_320.0 * cos(Math.toRadians(lat0))))

    private var nextId = 1000L
    private fun way(tags: Map<String, String>, vararg pts: Pair<Long, LL>): Osm.Way =
        Osm.Way(nextId++, pts.map { it.first }.toLongArray(), pts.map { it.second.lat }.toDoubleArray(), pts.map { it.second.lon }.toDoubleArray(), tags)

    // ---------------------------------------------------------------- sun

    @Test fun sunPositionMatchesReference() {
        // reference: NREL SPA (the NOAA calculator agrees within a few hundredths of a degree) at Denver City Park
        val ref = listOf(
            Triple(1782050400000L, 79.908, 25.623),    // 2026-06-21 14:00 UTC
            Triple(1797883200000L, 195.712, 25.208),   // 2026-12-21 20:00 UTC
            Triple(1774024200000L, 127.979, 36.553),   // 2026-03-20 16:30 UTC
            Triple(1790204400000L, 250.931, 20.940),   // 2026-09-23 23:00 UTC
        )
        for ((t, az, el) in ref) {
            val p = SolarPos.at(t, lat0, lon0)
            assertEquals("azimuth at $t", az, p.azimuth, 0.15)
            assertEquals("elevation at $t", el, p.elevation, 0.15)
        }
        // night at 06:00 UTC (23:00 local), day at noon local
        assertTrue(SolarPos.dark(1782021600000L, lat0, lon0))
        assertFalse(SolarPos.dark(1782064800000L, lat0, lon0))
    }

    @Test fun sunriseAndSunset() {
        // 2026-06-21 local midnight (UTC−6): sunrise ≈ 05:32, sunset ≈ 20:31 MDT
        val day = 1782021600000L
        val (rise, set) = SolarPos.riseSet(day, lat0, lon0)!!
        assertEquals(5 * 60 + 32.0, (rise - day) / 60_000.0, 3.0)
        assertEquals(20 * 60 + 31.0, (set - day) / 60_000.0, 3.0)
    }

    // ---------------------------------------------------------------- shade

    @Test fun buildingShadeRaycast() {
        val m = ShadeModel(RGeo.Proj(lat0, lon0))
        // a 20 m tall block 10 m south of the runner (its north face at y = −10)
        m.addBuilding(doubleArrayOf(-20.0, 20.0, 20.0, -20.0), doubleArrayOf(-10.0, -10.0, -30.0, -30.0), 20.0)
        assertTrue("sun low in the south: in its shadow", m.shaded(0.0, 0.0, 180.0, 45.0))
        assertFalse("sun high: over the roof", m.shaded(0.0, 0.0, 180.0, 70.0))
        assertFalse("sun in the north: the block is behind you", m.shaded(0.0, 0.0, 0.0, 30.0))
        assertTrue("below the horizon counts as shade (no sun)", m.shaded(0.0, 0.0, 90.0, -2.0))
        // no height mapped: estimated 9 m
        val e = ShadeModel(RGeo.Proj(lat0, lon0))
        e.addBuilding(doubleArrayOf(10.0, 20.0, 20.0, 10.0), doubleArrayOf(-5.0, -5.0, 5.0, 5.0), null)
        assertTrue(e.shaded(0.0, 0.0, 90.0, 30.0))      // 10 m away: 10·tan30 = 5.8 < 7.5
        assertFalse(e.shaded(0.0, 0.0, 90.0, 45.0))     // 10 < 7.5 fails
        assertEquals(9.0, ShadeModel.EST_BUILDING, 0.0)
        assertEquals(12.0 * 3.2, Osm.buildingHeight(mapOf("building:levels" to "12"))!!, 1e-9)
        assertEquals(25.0, Osm.buildingHeight(mapOf("height" to "25 m", "building:levels" to "3"))!!, 1e-9)
        assertNull(Osm.buildingHeight(mapOf("building" to "yes")))
    }

    @Test fun treeShadeRaycast() {
        val m = ShadeModel(RGeo.Proj(lat0, lon0))
        m.addTree(5.0, 0.0)          // crown edge 1 m east
        assertTrue(m.shaded(0.0, 0.0, 90.0, 30.0))
        assertFalse("sun in the west: the tree is behind you", m.shaded(0.0, 0.0, 270.0, 30.0))
        val far = ShadeModel(RGeo.Proj(lat0, lon0))
        far.addTree(20.0, 0.0)       // crown 16 m away: 16·tan30 = 9.2 > 8.5
        assertFalse(far.shaded(0.0, 0.0, 90.0, 30.0))
        assertTrue(far.shaded(0.0, 0.0, 90.0, 15.0))
        val row = ShadeModel(RGeo.Proj(lat0, lon0))
        row.addTreeRow(doubleArrayOf(-50.0, 50.0), doubleArrayOf(6.0, 6.0))   // a row 6 m north
        assertTrue(row.shaded(0.0, 0.0, 0.0, 40.0))
        assertFalse(row.shaded(0.0, 0.0, 180.0, 40.0))
        val wood = ShadeModel(RGeo.Proj(lat0, lon0))
        wood.addWood(doubleArrayOf(-100.0, 100.0, 100.0, -100.0), doubleArrayOf(-100.0, -100.0, 100.0, 100.0))
        assertTrue("under the canopy", wood.shaded(0.0, 0.0, 180.0, 80.0))
        assertTrue("wood edge 10 m south, 15 m tall, sun at 45°", wood.shaded(0.0, 110.0, 180.0, 45.0))
        assertFalse(wood.shaded(0.0, 130.0, 180.0, 45.0))
    }

    @Test fun shadeConfidence() {
        assertEquals(RouteShade.Confidence.LOW, RouteShade.confidence(0, 0, false))
        assertEquals(RouteShade.Confidence.HIGH, RouteShade.confidence(10, 8, true))
        assertEquals(RouteShade.Confidence.MEDIUM, RouteShade.confidence(10, 2, true))
        assertEquals(RouteShade.Confidence.MEDIUM, RouteShade.confidence(10, 10, false))
    }

    @Test fun shadeOverTheRunUsesWhenYouPassEachPoint() {
        val v = RouteShade.visits(listOf(0.0 to 0.0, 0.0 to 100.0), listOf(0.0 to 100.0, 0.0 to 300.0), speed = 2.0, step = 100.0)
        // run-in out (0, 100), trail out and back (100, 300 / 300, 100), run-in back
        val times = v.map { it.atSec }.sorted()
        assertEquals(0.0, times.first(), 1e-9)
        assertEquals((100 + 2 * 200 + 100) / 2.0, times.last(), 1e-9)
    }

    // ---------------------------------------------------------------- distances

    @Test fun outAndBackTurnWithRunIn() {
        // 60 min at 3 m/s = 10.8 km; a 1 km run-in each way leaves 8.8 km: turn after 4.4 km
        assertEquals(4400.0, RouteFinder.turnDistance(60, 3.0, 1000.0), 1e-9)
        assertEquals(5400.0, RouteFinder.turnDistance(60, 3.0, 0.0), 1e-9)
        assertEquals(0.0, RouteFinder.turnDistance(10, 3.0, 2000.0), 1e-9)
        assertEquals("2.3 mi (3.7 km)", RGeo.miKm(3700.0))
    }

    // ---------------------------------------------------------------- crossings

    @Test fun countsRoadCrossings() {
        val proj = RGeo.Proj(lat0, lon0)
        val n = (1L..9L).associateWith { at(it * 100.0, 0.0) }
        val trail = way(mapOf("highway" to "path", "name" to "Test Trail"), *(1L..9L).map { it to n[it]!! }.toTypedArray())
        // two roads cross at nodes 3 and 6 (6 has signals), a road ends at node 8, a bridge passes over without a shared node
        val r1 = way(mapOf("highway" to "residential", "name" to "A St"), 31L to at(300.0, -100.0), 3L to n[3L]!!, 32L to at(300.0, 100.0))
        val r2 = way(mapOf("highway" to "primary", "name" to "B Ave"), 61L to at(600.0, -100.0), 6L to n[6L]!!, 62L to at(600.0, 100.0))
        val r3 = way(mapOf("highway" to "residential", "name" to "C Ct"), 81L to at(800.0, -100.0), 8L to n[8L]!!)
        val r4 = way(mapOf("highway" to "secondary", "bridge" to "yes"), 41L to at(450.0, -100.0), 42L to at(450.0, 100.0))
        val g = RGraph.build(proj, listOf(trail, r1, r2, r3, r4)) { Osm.walkable(it) }
        val path = (1L..9L).map { g.indexOf(it)!! }
        val cr = RouteFinder.crossings(g, path, mapOf(6L to mapOf("highway" to "traffic_signals")))
        assertEquals(2, cr.size)
        assertEquals(listOf("A St", "B Ave"), cr.map { it.road })
        assertEquals(listOf(false, true), cr.map { it.signal })
    }

    // ---------------------------------------------------------------- join point and access limits

    /** A 3 km creek trail running north 600–3600 m east of the stay, a street from the stay to its middle, a far trailhead. */
    private fun area(): Osm.Data {
        val trailPts = (0..30).map { (5000L + it) to at(600.0, -1500.0 + it * 100.0) }
        val trail = way(mapOf("highway" to "path", "name" to "Creek Trail", "surface" to "gravel", "lit" to "no"), *trailPts.toTypedArray())
        val street = way(mapOf("highway" to "residential", "name" to "Oak Ave"), *(0..6).map { (100L + it) to at(it * 100.0, 0.0) }.toTypedArray() + (5015L to at(600.0, 0.0)))
        val creek = way(mapOf("waterway" to "stream", "name" to "Test Creek"), *(0..30).map { (9000L + it) to at(620.0, -1500.0 + it * 100.0) }.toTypedArray())
        return Osm.Data(emptyList(), listOf(trail, street, creek), emptyList())
    }

    @Test fun joinsAtTheNearestPointNotTheTrailhead() {
        val p = RouteFinder.Params(at(0.0, 0.0), 60, 3.0, RouteFinder.Limits(runInM = 3218.7, walk = 10, drive = 15))
        val f = RouteFinder.find(area(), p, 7 * 60, 6 * 60, 18 * 60)
        val pk = f.picks.first { it.name == "Creek Trail" }
        // the join is where Oak Ave meets the trail (600 m east), not its southern end
        assertEquals(600.0, RGeo.dist(lat0, lon0, pk.join.lat, pk.join.lon), 5.0)
        assertEquals(RouteFinder.Mode.RUN, pk.access.mode)
        assertEquals(3, pk.access.minutes)            // 600 m at 3 m/s
        // 4,800 m each way are left but the path goes on for 1,500 m: 4 times, so too short for an hour
        assertEquals(4, pk.reps); assertTrue(pk.tooShort); assertEquals(1200.0, pk.outM, 1e-6)
        assertEquals("the turn is on the path itself", 1200.0, RGeo.dist(pk.join.lat, pk.join.lon, pk.turn.lat, pk.turn.lon), 10.0)   // the made-up map uses 110,540 m a degree, 0.6 % off
        assertEquals(10_800.0, pk.totalM, 1.0); assertEquals(1200.0, pk.thereM, 1.0)
        assertEquals("creek", pk.water)
        assertEquals("Oak Ave", pk.joinWhere)
    }

    /** How a path fills the run, with the way there and back counted when it's run. */
    @Test fun pathsAreRepeatedThreeTimesAtMost() {
        assertEquals(RouteFinder.Shape(1, 4400.0), RouteFinder.shape(false, 9000.0, 4400.0))     // longer than needed: turn on the way
        assertEquals(RouteFinder.Shape(1, 4100.0), RouteFinder.shape(false, 4100.0, 4400.0))     // a little short: once, not twice
        assertEquals(RouteFinder.Shape(3, 1500.0), RouteFinder.shape(false, 1600.0, 4500.0))
        assertTrue(RouteFinder.shape(false, 300.0, 4500.0).reps > RouteFinder.MAX_REPS)
        assertEquals(RouteFinder.Shape(2, 3000.0), RouteFinder.shape(true, 3000.0, 3000.0))      // 6 km on a 3 km loop
        assertTrue(RouteFinder.shape(true, 800.0, 4500.0).reps > RouteFinder.MAX_REPS)
        // 32 min hold: 600 m away leaves 2,280 m each way on 1,500 m of path: twice, 1,140 m out
        val f = RouteFinder.find(area(), RouteFinder.Params(at(0.0, 0.0), 32, 3.0, RouteFinder.Limits(runInM = 3218.7)), 7 * 60, 6 * 60, 18 * 60)
        val pk = f.picks.first { it.name == "Creek Trail" }
        assertEquals(2, pk.reps); assertEquals(1140.0, pk.outM, 1.0); assertFalse(pk.tooShort)
        assertEquals(79, RouteEngine.nicePct(pk))
        assertEquals("79% nice part" to "21% getting there and back", RouteEngine.splitText(pk))
        assertEquals("2 times out and back · turn at 0.7 mi (1.1 km)", RouteEngine.howText(pk))
        assertEquals("1h00 → path too short", RouteEngine.fitText(pk, 60, 3.0))
        assertEquals("Run there 0.4 mi (0.6 km)", RouteEngine.accessText(pk.access))
        // the way there would eat the run: walk it instead
        val short = RouteFinder.find(area(), RouteFinder.Params(at(0.0, 0.0), 7, 3.0, RouteFinder.Limits(runInM = 3218.7)), 7 * 60, 6 * 60, 18 * 60)
        assertEquals(RouteFinder.Mode.WALK, short.picks.first { it.name == "Creek Trail" }.access.mode)
        assertEquals("3 × out & back, turn at 0.6 mi (1.0 km)", FocusText.turn(1000.0, "out & back", 3))
        assertEquals("≤ 2 mi (3.2 km)" to "≤ 1.5 mi (2.4 km)", RouteStore.limitWord(RouteStore.Lim.RUN, 20) to RouteStore.limitWord(RouteStore.Lim.RUN, 15))
    }

    /** The detailed streets end before the turn of a long run: the door route is a shorter one, repeated, never missing. */
    @Test fun fromTheDoorRepeatsWhereTheStreetsEnd() {
        val ways = ArrayList<Osm.Way>(); var id = 1L
        fun n(i: Int, j: Int) = 10_000L + (i + 50) * 200 + (j + 50)
        fun street(p: List<Pair<Long, LL>>) { ways += Osm.Way(id++, LongArray(p.size) { p[it].first }, DoubleArray(p.size) { p[it].second.lat }, DoubleArray(p.size) { p[it].second.lon }, mapOf("highway" to "residential")) }
        for (q in -8..8) { street((-8..8).map { n(it, q) to at(it * 100.0, q * 100.0) }); street((-8..8).map { n(q, it) to at(q * 100.0, it * 100.0) }) }
        fun door(min: Int) = RouteFinder.find(Osm.Data(emptyList(), ways, emptyList()), RouteFinder.Params(at(0.0, 0.0), min, 2.6, RouteFinder.Limits()), 7 * 60, 6 * 60, 18 * 60).picks.firstOrNull { it.kind == RouteFinder.Kind.DOOR }
        assertEquals(1, door(15)!!.reps)
        door(40)!!.let { assertTrue("${it.reps}", it.reps in 2..3); assertTrue("${it.totalM}", it.totalM in 40 * 60 * 2.6 * 0.84..40 * 60 * 2.6 + 1); assertEquals("streets are no nice part", 0.0, it.metrics().nice, 0.0) }
        assertEquals("turns at the real distance", 15 * 60 * 2.6 / 2, door(15)!!.outM, 1.0)
        assertNull("never more than three", door(120))
    }

    @Test fun accessLimitsDecideTheWay() {
        val lim = RouteFinder.Limits(runInM = 2700.0, walk = 10, drive = 15)
        // 600 m: run in (3 min at 3 m/s)
        assertEquals(RouteFinder.Mode.RUN, RouteFinder.chooseAccess(600.0, 900.0, lim, 3.0)!!.first.first)
        // run-in off: walk (600 m at 1.33 m/s ≈ 7.5 min ≤ 10)
        assertEquals(RouteFinder.Mode.WALK, RouteFinder.chooseAccess(600.0, 900.0, lim.copy(runInM = null), 3.0)!!.first.first)
        // 4 km on foot: too far to run in 15 min or walk 10; 5 km by road ≈ 8.6 min drive
        val c = RouteFinder.chooseAccess(4000.0, 5000.0, lim, 3.0)!!
        assertEquals(RouteFinder.Mode.DRIVE, c.first.first)
        assertEquals(RouteFinder.Mode.RUN, c.second!!.first)   // "or run in 22 min"
        // drive off: nothing fits
        assertNull(RouteFinder.chooseAccess(4000.0, 5000.0, lim.copy(drive = null), 3.0))
        // pace unknown: no run-in (never a guess)
        assertEquals(RouteFinder.Mode.WALK, RouteFinder.chooseAccess(600.0, null, lim, null)!!.first.first)
        // on the corridor already
        assertEquals(RouteFinder.Mode.DOOR, RouteFinder.chooseAccess(30.0, null, lim, 3.0)!!.first.first)
    }

    @Test fun tooFarIsLeftOut() {
        val p = RouteFinder.Params(at(0.0, 0.0), 60, 3.0, RouteFinder.Limits(runInM = 360.0, walk = 2, drive = null))
        val f = RouteFinder.find(area(), p, 7 * 60, 6 * 60, 18 * 60)
        assertTrue(f.picks.none { it.name == "Creek Trail" })
    }

    // ---------------------------------------------------------------- ranking

    private data class C(val name: String, val m: RouteFinder.Metrics)

    @Test fun dayAndNightRanking() {
        val shady = C("shady creek", RouteFinder.Metrics(shade = 0.85, nature = 0.9, outBack = 1.0, crossings = 2, lit = 0.1, popularity = 300, traffic = 0.1))
        val street = C("lit street", RouteFinder.Metrics(shade = 0.4, nature = 0.1, outBack = 1.0, crossings = 6, lit = 1.0, popularity = 50, traffic = 0.3))
        val river = C("river path", RouteFinder.Metrics(shade = 0.3, nature = 0.6, outBack = 1.0, crossings = 0, lit = 0.9, popularity = 900, traffic = 0.0))
        val park = C("park loop", RouteFinder.Metrics(shade = 0.6, nature = 0.8, outBack = 1.0, crossings = 0, lit = 0.8, popularity = 120, closed = true))
        val quiet = C("quiet lane", RouteFinder.Metrics(shade = 0.5, nature = 0.3, outBack = 1.0, crossings = 1, lit = 0.9, popularity = 0, traffic = 0.1))
        val all = listOf(street, river, shady, park, quiet)

        val day = RouteFinder.rank(all, { it.m }, RouteFinder.Crit.DAY, night = false, cloudy = false, popularityKnown = true)
        assertEquals("shady creek", day.picks.first().name)
        assertTrue(day.excluded.isEmpty())

        val night = RouteFinder.rank(all, { it.m }, RouteFinder.Crit.NIGHT, night = true, cloudy = false, popularityKnown = true)
        assertEquals(listOf("river path", "lit street"), night.picks.map { it.name })
        assertEquals(mapOf("shady creek" to "unlit", "park loop" to "closed after dark", "quiet lane" to "no recent runners"),
            night.excluded.associate { it.first.name to it.second })

        // without popularity data nothing is left out for it, and popularity doesn't count
        val noPop = RouteFinder.rank(all.map { it.copy(m = it.m.copy(popularity = null)) }, { it.m }, RouteFinder.Crit.NIGHT, night = true, cloudy = false, popularityKnown = false)
        assertTrue(noPop.picks.any { it.name == "quiet lane" })

        // your own order: nature first
        val natureFirst = RouteFinder.rank(listOf(river, street), { it.m }, listOf(RouteFinder.Crit.NATURE, RouteFinder.Crit.SHADE, RouteFinder.Crit.OUT_BACK, RouteFinder.Crit.CROSSINGS), night = false, cloudy = false, popularityKnown = true)
        assertEquals("river path", natureFirst.picks.first().name)
    }

    @Test fun heavyCloudShadeCountsLess() {
        val shade = C("shade only", RouteFinder.Metrics(shade = 1.0, nature = 0.0, outBack = 1.0, crossings = 3))
        val nature = C("nature", RouteFinder.Metrics(shade = 0.2, nature = 0.9, outBack = 1.0, crossings = 3))
        assertEquals("shade only", RouteFinder.rank(listOf(shade, nature), { it.m }, RouteFinder.Crit.DAY, false, cloudy = false, popularityKnown = false).picks.first().name)
        assertEquals("nature", RouteFinder.rank(listOf(shade, nature), { it.m }, RouteFinder.Crit.DAY, false, cloudy = true, popularityKnown = false).picks.first().name)
    }

    @Test fun openingHours() {
        assertEquals(true, Osm.openAt("24/7", 120, 360, 1200))
        assertEquals(false, Osm.openAt("sunrise-sunset", 300, 360, 1200))
        assertEquals(true, Osm.openAt("Mo-Su 05:00-23:00", 330, 360, 1200))
        assertEquals(false, Osm.openAt("06:00-22:00", 1350, 360, 1200))
        assertEquals(true, Osm.openAt("22:00-02:00", 30, 360, 1200))
        assertNull(Osm.openAt("Mo-Fr 06:00-08:00 \"by appointment\"", 400, 360, 1200))
    }

    // ---------------------------------------------------------------- rounding and URLs

    @Test fun coordinatesAreRoundedBeforeAnyRequest() {
        val stay = LL(39.7475123, -104.9506789)
        assertEquals("39.748", RGeo.fmt3(stay.lat))
        assertEquals("-104.951", RGeo.fmt3(stay.lon))
        val b = RGeo.BBox.around(stay.lat, stay.lon, 3000.0).outward()
        val q = RouteReq.overpassArea(b, b)
        val nums = Regex("-?[0-9]+\\.[0-9]+").findAll(q).map { it.value }.toList()
        assertTrue(nums.isNotEmpty())
        assertTrue("at most 3 decimals: $nums", nums.all { it.substringAfter('.').length <= 3 })
        assertFalse(q.contains("39.7475"))
        val body = RouteReq.orsBody(stay, LL(39.7512345, -104.9412345), foot = true)
        assertEquals("{\"coordinates\":[[-104.951,39.748],[-104.941,39.751]],\"options\":{\"profile_params\":{\"weightings\":{\"green\":1,\"quiet\":1}}}}", body)
        assertEquals("https://www.strava.com/api/v3/segments/explore?bounds=39.700,-105.000,39.800,-104.900&activity_type=running",
            RouteReq.stravaExplore(RGeo.BBox(39.7, -105.0, 39.8, -104.9)))
        assertEquals("https://www.strava.com/maps/global-heatmap?style=dark&sport=Run&gColor=hot&gOpacity=100#15/39.748/-104.951",
            RGeo.heatmapUrl(stay.lat, stay.lon, RGeo.heatZoom(3000.0)))
        assertTrue(RouteReq.overpassBuildings(listOf(RGeo.BBox(stay.lat, stay.lon, stay.lat + 0.01, stay.lon + 0.01).outward())).let { s ->
            Regex("-?[0-9]+\\.[0-9]+").findAll(s).all { it.value.substringAfter('.').length <= 3 }
        })
    }

    @Test fun stravaOAuthUrl() {
        val u = RGeo.stravaAuthUrl("12345", "abc")
        assertEquals("https://www.strava.com/oauth/mobile/authorize?client_id=12345&redirect_uri=trainingtoday%3A%2F%2Flocalhost%2Fstrava" +
            "&response_type=code&approval_prompt=auto&scope=read%2Cread_all&state=abc", u)
        assertFalse(u.contains("secret"))
    }

    @Test fun decodesStravaPolylines() {
        // Google's documented example
        val pts = RGeo.decodePolyline("_p~iF~ps|U_ulLnnqC_mqNvxq`@")
        assertEquals(3, pts.size)
        assertEquals(38.5, pts[0].first, 1e-6); assertEquals(-120.2, pts[0].second, 1e-6)
        assertEquals(43.252, pts[2].first, 1e-6); assertEquals(-126.453, pts[2].second, 1e-6)
    }

    @Test fun formatsUnits() {
        assertEquals("+300 ft (+91 m)", RGeo.ftM(91.44))
        assertEquals("ESE", RGeo.compass(112.0))
        assertEquals("7am", RGeo.hourWord(7))
        assertNotNull(RGeo.gpx("A & B", listOf(39.7 to -104.9)).takeIf { it.contains("A &amp; B") && it.contains("lat=\"39.700000\"") })
    }
}
