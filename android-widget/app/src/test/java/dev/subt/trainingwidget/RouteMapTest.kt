package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.cos

/**
 * The route map and "Routes near your stay", the pure parts: terrarium decoding, tile maths, hillshade, height colours, contours,
 * surface and road-safety tags, grade colours, the scrub label, stretch numbers, GPX, matching a route to OSM ways, and category
 * scoring. Made-up routes beside a public park in Denver (City Park); no real stay or run anywhere.
 */
class RouteMapTest {
    private val lat0 = 39.7475
    private val lon0 = -104.9506

    private fun at(dx: Double, dy: Double) = LL(lat0 + dy / 110_540.0, lon0 + dx / (111_320.0 * cos(Math.toRadians(lat0))))

    private var nextId = 5000L
    private fun way(tags: Map<String, String>, vararg pts: LL): Osm.Way =
        Osm.Way(nextId++, LongArray(pts.size) { nextId++ }, pts.map { it.lat }.toDoubleArray(), pts.map { it.lon }.toDoubleArray(), tags)

    // ---------------------------------------------------------------- terrain

    @Test fun terrariumDecode() {
        assertEquals(0.0, Terrain.decode(128, 0, 0), 1e-9)
        assertEquals(100.5, Terrain.decode(128, 100, 128), 1e-9)
        assertEquals(-32768.0, Terrain.decode(0, 0, 0), 1e-9)
        assertEquals(100.5, Terrain.decodeArgb(0xFF806480.toInt()), 1e-9)
        val t = Terrain.decodeTile(intArrayOf(0xFF800000.toInt(), 0xFF8103E8.toInt()))
        assertEquals(0f, t[0], 1e-3f)
        assertEquals(256f + 3f + 0xE8 / 256f, t[1], 1e-3f)
        assertEquals("https://s3.amazonaws.com/elevation-tiles-prod/terrarium/14/3410/6200.png", Terrain.url(14, 3410, 6200))
    }

    @Test fun tileMaths() {
        assertEquals(128.0, Terrain.px(0.0, 0), 1e-9)
        assertEquals(128.0, Terrain.py(0.0, 0), 1e-9)
        assertEquals(lon0, Terrain.lonOf(Terrain.px(lon0, 14), 14), 1e-9)
        assertEquals(lat0, Terrain.latOf(Terrain.py(lat0, 14), 14), 1e-9)
        assertEquals(156543.03, Terrain.metersPerPixel(0.0, 0), 0.01)
        assertEquals(15, Terrain.zoomToFit(0.0, 0.0, 0.01, 0.01, 1200))
        assertEquals(10, Terrain.zoomToFit(0.0, 0.0, 1.0, 1.0, 1200))
    }

    @Test fun hillshadeMaths() {
        assertEquals(Math.sqrt(0.5), Terrain.hillshade(0.0, 0.0), 1e-9)
        // rising to the east, falling to the north: faces north-west, into the light
        val nw = Terrain.hillshade(0.5, -0.5)
        val se = Terrain.hillshade(-0.5, 0.5)
        assertEquals(0.9856, nw, 1e-3)
        assertEquals(0.1691, se, 1e-3)
        assertTrue(nw > Terrain.hillshade(0.0, 0.0) && se < Terrain.hillshade(0.0, 0.0))
        assertEquals(0.0, Terrain.hillshade(-50.0, 50.0), 1e-9)
        // a 3×3 grid rising to the east (10 m per 10 m cell), zf 1: the middle faces west-ish
        val e = floatArrayOf(0f, 10f, 20f, 0f, 10f, 20f, 0f, 10f, 20f)
        assertEquals(Terrain.hillshade(1.0, 0.0), Terrain.shadeAt(e, 3, 3, 1, 1, 10.0, zf = 1.0), 1e-9)
        // north is row 0: rising to the north
        val n = floatArrayOf(20f, 20f, 20f, 10f, 10f, 10f, 0f, 0f, 0f)
        assertEquals(Terrain.hillshade(0.0, 1.0), Terrain.shadeAt(n, 3, 3, 1, 1, 10.0, zf = 1.0), 1e-9)
    }

    @Test fun heightColoursAndContours() {
        assertEquals(0xFF2C5A38.toInt(), Terrain.heightColour(0.0))
        assertEquals(0xFFF1EDE2.toInt(), Terrain.heightColour(1.0))
        assertEquals(0xFFF1EDE2.toInt(), Terrain.heightColour(1.7))
        assertEquals(0xFF808080.toInt(), Terrain.mix(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 128 / 255.0 + 0.001))
        assertEquals(0xFF808080.toInt(), Terrain.lit(0xFF808080.toInt(), 0.7))
        assertEquals(0xFF4C4C4C.toInt(), Terrain.lit(0xFFFFFFFF.toInt(), 0.0))
        assertEquals(50.0 to 200.0, Terrain.contourStep(900.0))
        assertEquals(10.0 to 50.0, Terrain.contourStep(120.0))
        assertEquals(100.0, Terrain.contourCrossed(99f, 101f, 99f, 10.0)!!, 1e-9)
        assertNull(Terrain.contourCrossed(91f, 92f, 93f, 10.0))
        assertTrue(Terrain.isMajor(200.0, 200.0))
        assertFalse(Terrain.isMajor(150.0, 200.0))
    }

    @Test fun elevGridSamplesBilinear() {
        val z = 12
        val x0 = Math.floor(Terrain.px(lon0, z)).toInt(); val y0 = Math.floor(Terrain.py(lat0, z)).toInt()
        val g = ElevGrid(z, x0, y0, 2, 2, floatArrayOf(0f, 10f, 20f, 30f))
        assertEquals(0.0, g.at(Terrain.latOf(y0 + 0.5, z), Terrain.lonOf(x0 + 0.5, z))!!, 1e-6)
        assertEquals(30.0, g.at(Terrain.latOf(y0 + 1.5, z), Terrain.lonOf(x0 + 1.5, z))!!, 1e-6)
        assertEquals(15.0, g.at(Terrain.latOf(y0 + 1.0, z), Terrain.lonOf(x0 + 1.0, z))!!, 1e-6)
        assertNull(g.at(Terrain.latOf(y0 + 5.0, z), Terrain.lonOf(x0 + 1.0, z)))
        assertEquals(0f, g.lo); assertEquals(30f, g.hi)
    }

    @Test fun reliefPaintShadesColoursAndContours() {
        val z = 14
        val e = FloatArray(16) { (it % 4) * 30f }   // rising to the east, 30 m a cell
        e[15] = Float.NaN
        val g = ElevGrid(z, 0, 0, 4, 4, e)
        val withC = ReliefPaint.pixels(g, lat0, colours = true, contours = true)
        val noC = ReliefPaint.pixels(g, lat0, colours = true, contours = false)
        val plain = ReliefPaint.pixels(g, lat0, colours = false, contours = false)
        assertEquals(ReliefPaint.MISSING, withC[15])
        assertTrue(withC.all { (it ushr 24) == 0xFF })
        assertTrue("contours brighten", (0 until 15).any { withC[it] != noC[it] })
        assertTrue("height colours differ from plain", (0 until 15).any { noC[it] != plain[it] })
    }

    // ---------------------------------------------------------------- tags

    @Test fun surfaceClassification() {
        assertEquals(Surface.PAVED, RouteTags.surface(mapOf("highway" to "path", "surface" to "asphalt")))
        assertEquals(Surface.UNPAVED, RouteTags.surface(mapOf("highway" to "path", "surface" to "dirt")))
        assertEquals(Surface.UNPAVED, RouteTags.surface(mapOf("highway" to "cycleway", "surface" to "fine_gravel")))
        assertEquals(Surface.UNKNOWN, RouteTags.surface(mapOf("highway" to "path")))
        assertEquals(Surface.UNKNOWN, RouteTags.surface(mapOf("highway" to "footway")))
        assertEquals(Surface.UNPAVED, RouteTags.surface(mapOf("highway" to "track")))
        assertEquals(Surface.PAVED, RouteTags.surface(mapOf("highway" to "track", "tracktype" to "grade1")))
        assertEquals(Surface.PAVED, RouteTags.surface(mapOf("highway" to "residential")))
        assertEquals(Surface.PAVED, RouteTags.surface(mapOf("highway" to "footway", "footway" to "sidewalk")))
        assertEquals(Surface.UNKNOWN, RouteTags.surface(mapOf("highway" to "path", "surface" to "weird")))
        assertEquals("trail (fine gravel)", RouteTags.surfaceText(Surface.UNPAVED, "fine_gravel"))
        assertEquals("surface unknown", RouteTags.surfaceText(Surface.UNKNOWN, null))
    }

    @Test fun roadSafetyClassification() {
        assertEquals(Safety.OFFROAD, RouteTags.safety(mapOf("highway" to "path")))
        assertEquals(Safety.SIDEWALK, RouteTags.safety(mapOf("highway" to "footway", "footway" to "sidewalk")))
        assertEquals(Safety.SIDEWALK, RouteTags.safety(mapOf("highway" to "residential", "sidewalk" to "both")))
        assertEquals(Safety.SIDEWALK, RouteTags.safety(mapOf("highway" to "secondary", "sidewalk:right" to "yes")))
        assertEquals(Safety.SIDEWALK, RouteTags.safety(mapOf("highway" to "tertiary", "sidewalk" to "separate")))
        assertEquals(Safety.SHOULDER, RouteTags.safety(mapOf("highway" to "secondary", "sidewalk" to "no", "shoulder" to "both")))
        assertEquals(Safety.NONE, RouteTags.safety(mapOf("highway" to "secondary", "sidewalk" to "no")))
        assertEquals(Safety.NONE, RouteTags.safety(mapOf("highway" to "unclassified", "shoulder" to "no")))
        assertEquals(Safety.UNKNOWN, RouteTags.safety(mapOf("highway" to "residential")))
        assertEquals(Safety.SIDEWALK, RouteTags.safety(mapOf("highway" to "living_street")))
        assertEquals("⚠ 0.3 mi (0.5 km) no sidewalk · shoulder only", RouteProfile.safetyFlag(Safety.SHOULDER, 480.0))
        assertEquals("⚠ 0.3 mi (0.5 km) no footpath", RouteProfile.safetyFlag(Safety.NONE, 480.0))
        assertNull(RouteProfile.safetyFlag(Safety.OFFROAD, 480.0))
    }

    @Test fun gradeColouring() {
        assertEquals(RouteProfile.GREEN, RouteProfile.gradeColour(0.0))
        assertEquals(RouteProfile.GREEN, RouteProfile.gradeColour(0.049))
        assertEquals(RouteProfile.AMBER, RouteProfile.gradeColour(0.05))
        assertEquals(RouteProfile.AMBER, RouteProfile.gradeColour(-0.08))
        assertEquals(RouteProfile.AMBER, RouteProfile.gradeColour(0.10))
        assertEquals(RouteProfile.RED, RouteProfile.gradeColour(0.11))
        assertEquals(RouteProfile.RED, RouteProfile.gradeColour(-0.12))
        assertEquals("8% ↑", RouteProfile.gradeText(0.081))
        assertEquals("3% ↓", RouteProfile.gradeText(-0.03))
        assertEquals("flat", RouteProfile.gradeText(0.002))
    }

    // ---------------------------------------------------------------- geometry and heights

    @Test fun resampleAndShapes() {
        val line = (0..20).map { at(it * 50.0, 0.0) }
        val rs = RouteProfile.resample(line, 20.0)
        assertEquals(51, rs.size)
        assertEquals(1000.0, rs.last().second, 2.0)
        assertEquals(20.0, rs[1].second, 1e-9)
        val ob = line + line.reversed().drop(1)
        assertEquals(20, RouteProfile.turnaround(ob))
        assertEquals("out & back", RouteProfile.kindWord(ob))
        val square = listOf(at(0.0, 0.0), at(500.0, 0.0), at(500.0, 500.0), at(0.0, 500.0), at(0.0, 0.0))
        val sq = RouteProfile.resample(square, 50.0).map { it.first }
        assertNull(RouteProfile.turnaround(sq))
        assertTrue(RouteProfile.isLoop(sq))
        assertEquals("loop", RouteProfile.kindWord(sq))
        assertEquals("one way", RouteProfile.kindWord(line))
        assertEquals(41, RouteProfile.outAndBack(line, 20).size)
    }

    @Test fun climbIgnoresWiggles() {
        val (up, down) = RouteProfile.climbDrop(listOf(100.0, 101.0, 102.0, 104.0, 103.0, 99.0, null, 105.0), 3.0)
        assertEquals(10.0, up, 1e-9)
        assertEquals(5.0, down, 1e-9)
        assertEquals(listOf(null, 3.0, 3.0), RouteProfile.smooth(listOf(null, 2.0, 4.0), 1).let { listOf(it[0], it[1], it[2]) })
    }

    @Test fun turnsFromTheShape() {
        val pts = RouteMatch.points(listOf(at(0.0, 0.0), at(200.0, 0.0), at(200.0, 200.0)))
        val t = RouteProfile.turns(pts)
        assertEquals(1, t.size)
        assertEquals("turn left", t[0].text)
        assertEquals(200.0, t[0].d, 25.0)
    }

    private fun climbRoute(n: Int, perStep: Double): List<RPoint> = (0 until n).map { k ->
        RPoint(at(k * 20.0, 0.0).lat, at(k * 20.0, 0.0).lon, k * 20.0, 100 + k * perStep, Surface.UNPAVED, "dirt", Safety.OFFROAD)
    }

    @Test fun scrubLabelText() {
        val pts = climbRoute(101, 1.6)   // 2 km at 8 %
        val g = RouteProfile.grades(pts)
        assertEquals(0.08, g[5], 1e-9)
        val zone = ZoneId.of("UTC")
        val eta = Instant.parse("2026-06-01T16:52:00Z").toEpochMilli()
        val along = listOf(Along(300.0, "turn", "turn left"), Along(500.0, "crossing", "crossing"), Along(1500.0, "water", "water"))
        val lines = RouteProfile.scrubLines(pts, g, 5, null, eta, RouteProfile.Sun.SHADE, along, zone)
        assertEquals("0.1 mi (0.1 km) from start · 1.2 mi (1.9 km) to go", lines[0])
        assertEquals("354 ft · grade 8% ↑ · trail (dirt)", lines[1])
        assertEquals("ETA 16:52 at your pace · shade ✓ at that time", lines[2])
        assertEquals("Next: turn left in 0.1 mi (0.2 km) · crossing in 0.2 mi (0.4 km) · water at 0.9 mi (1.5 km)", lines[3])
        assertEquals(4, lines.size)
        val toTurn = RouteProfile.scrubLines(pts, g, 5, 1000.0, null, null, emptyList(), zone)
        assertEquals("0.1 mi (0.1 km) from start · 0.6 mi (0.9 km) to the turnaround", toTurn[0])
        assertEquals("Pace unknown: no ETA", toTurn[2])
        assertEquals(3, toTurn.size)
        // on a street: the footpath line
        pts[50].safety = Safety.SHOULDER; pts[50].wayName = "Oak Road"
        val street = RouteProfile.scrubLines(pts, g, 50, null, eta, RouteProfile.Sun.DARK, emptyList(), zone)
        assertTrue(street[2].endsWith("dark by then"))
        assertEquals("Street: shoulder only (Oak Road)", street[3])
        // water passed
        assertEquals("Next: water at 0.9 mi (1.5 km) (passed)", RouteProfile.nextLine(1800.0, listOf(Along(1500.0, "water", "water"))))
    }

    @Test fun stretchStats() {
        val pts = climbRoute(11, 2.0)   // 10 %
        pts[9].surface = Surface.PAVED
        val s = RouteProfile.stretch(pts, 7, 2)
        assertEquals(40.0, s.fromM, 1e-9); assertEquals(140.0, s.toM, 1e-9)
        assertEquals(10.0, s.climbM, 1e-9)
        assertEquals(10.0, s.avgGradePct, 1e-9)
        assertEquals("0.0 → 0.1 mi (0.0 → 0.1 km) · +33 ft · avg 10.0% · 100% trail", RouteProfile.stretchText(s))
        val s2 = RouteProfile.stretch(pts, 8, 10)
        assertEquals("0.1 → 0.1 mi (0.2 → 0.2 km) · +13 ft · avg 10.0% · 50% paved · 50% trail", RouteProfile.stretchText(s2))
    }

    @Test fun totalsAndStreetWords() {
        val pts = (0..10).map { k -> RPoint(0.0, 0.0, k * 100.0, null, if (k < 7) Surface.UNPAVED else Surface.PAVED, null, if (k < 7) Safety.OFFROAD else Safety.SIDEWALK) }
        val t = RouteProfile.totals(pts)
        assertEquals(1000.0, t.totalM, 1e-9)
        assertEquals(0.7, t.offroadFrac, 1e-9)
        assertEquals(300.0, t.streetM, 1e-9)
        assertEquals("0.2 mi (0.3 km) street (sidewalk)", RouteProfile.streetText(t))
        assertEquals(GymColors.GOOD, RouteProfile.streetTone(t))
        val mixed = RouteProfile.Totals(2000.0, 700.0, 1300.0, 700.0, 0.0, mapOf(Safety.SIDEWALK to 805.0, Safety.SHOULDER to 483.0), 0.0, 0.0, 0.0)
        assertEquals("0.8 mi (1.3 km) street · 0.5 mi (0.8 km) sidewalk · 0.3 mi (0.5 km) shoulder", RouteProfile.streetText(mixed))
        assertEquals(GymColors.WARN, RouteProfile.streetTone(mixed))
        assertEquals("sidewalk 0.5 mi (0.8 km) · shoulder 0.3 mi (0.5 km) · none 0.0 mi (0.0 km)", RouteProfile.safetyLine(mixed))
    }

    @Test fun daylightAndClosing() {
        assertEquals("Finishes 17:40, after sunset (17:05)", RouteProfile.daylightWarning(1060, 1025, null, 1000, 420))
        assertNull(RouteProfile.daylightWarning(1010, 1025, null, 960, 420))
        assertEquals(1025, RouteProfile.closingAfter("sunrise-sunset", 1000, 420, 1025))
        assertEquals(1080, RouteProfile.closingAfter("06:00-18:00", 1000, 420, 1025))
        assertNull(RouteProfile.closingAfter("24/7", 1000, 420, 1025))
        assertEquals("Closes 18:00 (posted hours), you finish 18:20", RouteProfile.daylightWarning(1100, null, 1080, 1000, null))
    }

    // ---------------------------------------------------------------- GPX

    @Test fun gpxRoundTrip() {
        val pts = listOf(at(0.0, 0.0), at(100.0, 50.0))
        val text = RouteGpx.write("Creek & Hill", pts, listOf(100.0, null))
        val p = RouteGpx.parse(text)
        assertEquals("Creek & Hill", p.name)
        assertEquals(2, p.pts.size)
        assertEquals(pts[1].lat, p.pts[1].lat, 1e-6); assertEquals(pts[1].lon, p.pts[1].lon, 1e-6)
        assertEquals(listOf(100.0, null), p.ele)
        val rte = RouteGpx.parse("<gpx><rte><name>R</name><rtept lon=\"-104.9\" lat=\"39.7\"><ele>1600</ele></rtept><rtept lon='-104.8' lat='39.71'/></rte></gpx>")
        assertEquals(2, rte.pts.size)
        assertEquals(39.7, rte.pts[0].lat, 1e-9); assertEquals(-104.8, rte.pts[1].lon, 1e-9)
        assertEquals(1600.0, rte.ele[0]!!, 1e-9)
        assertEquals("route-creek-hill.gpx", RouteGpx.fileName("Creek & Hill"))
    }

    // ---------------------------------------------------------------- matching to OSM

    @Test fun matchSurfaceSafetyAndThingsAlong() {
        val path = way(mapOf("highway" to "path", "surface" to "dirt", "name" to "Creek Trail"), at(0.0, 5.0), at(200.0, 5.0))
        val road = way(mapOf("highway" to "secondary", "sidewalk" to "no", "shoulder" to "yes", "name" to "Oak Road"), at(200.0, 0.0), at(400.0, 0.0))
        val cr = at(300.0, 2.0); val wa = at(100.0, 20.0)
        val nodes = listOf(
            Osm.Node(1, cr.lat, cr.lon, mapOf("highway" to "crossing")),
            Osm.Node(2, wa.lat, wa.lon, mapOf("amenity" to "drinking_water")),
        )
        val pts = RouteMatch.points(listOf(at(0.0, 0.0), at(400.0, 0.0)))
        assertEquals(21, pts.size)
        val r = RouteMatch.match(pts, Osm.Data(nodes, listOf(path, road), emptyList()))
        assertEquals(Surface.UNPAVED, r.pts[2].surface)
        assertEquals(Safety.OFFROAD, r.pts[2].safety)
        assertEquals("Creek Trail", r.pts[2].wayName)
        assertEquals(Surface.PAVED, r.pts[15].surface)
        assertEquals(Safety.SHOULDER, r.pts[15].safety)
        assertNotNull(r.along.firstOrNull { it.kind == "crossing" && abs(it.d - 300) <= 20 })
        assertNotNull(r.along.firstOrNull { it.kind == "water" && abs(it.d - 100) <= 20 })
        val t = RouteProfile.totals(r.pts)
        assertTrue(t.offroadFrac in 0.45..0.6)
    }

    @Test fun pointsCarryFileHeights() {
        val pts = RouteMatch.points(listOf(at(0.0, 0.0), at(100.0, 0.0)), listOf(100.0, 110.0))
        assertEquals(100.0, pts.first().ele!!, 1e-9)
        assertEquals(110.0, pts.last().ele!!, 1e-6)
        assertEquals(104.0, pts[2].ele!!, 0.2)
    }

    @Test fun mapQueryIsRoundedAndSmall() {
        val small = RGeo.BBox.around(39.7475123, -104.9506789, 800.0).outward(3)
        val q = RouteMapReq.query(small)
        val nums = Regex("-?[0-9]+\\.[0-9]+").findAll(q).map { it.value }.toList()
        assertTrue(nums.isNotEmpty() && nums.all { it.substringAfter('.').length <= 3 })
        assertTrue(q.startsWith("[out:json][timeout:25];"))
        assertTrue(q.contains("building"))
        assertTrue(q.contains("street_lamp") && q.contains("drinking_water") && q.contains("peak"))
        val big = RGeo.BBox.around(39.7475, -104.9506, 5000.0).outward(3)
        assertFalse(RouteMapReq.query(big).contains("building"))
    }

    // ---------------------------------------------------------------- categories

    private fun info(off: Double = 0.8, climb: Double? = 100.0, shade: Double? = 0.5, loop: Boolean = false, lit: Double = 0.2,
                     street: Map<Safety, Double> = emptyMap(), fit: Double? = 1.0, summit: Boolean = false, total: Double = 5000.0) =
        RouteCats.Info(total, off, climb, shade, loop, lit, false, street, fit, 0, summit)

    @Test fun categoryFit() {
        assertEquals(0.8, RouteCats.fit(RouteCats.Cat.TRAIL, info())!!, 1e-9)
        assertNull(RouteCats.fit(RouteCats.Cat.TRAIL, info(off = 0.3)))
        assertNull(RouteCats.fit(RouteCats.Cat.HILLY, info(climb = null)))
        assertNull(RouteCats.fit(RouteCats.Cat.HILLY, info(climb = 40.0)))           // 8 m / km
        assertEquals(1.0, RouteCats.fit(RouteCats.Cat.HILLY, info(climb = 300.0))!!, 1e-9)
        assertEquals(0.75, RouteCats.fit(RouteCats.Cat.FLAT, info(climb = 20.0))!!, 1e-9)
        assertNull(RouteCats.fit(RouteCats.Cat.SHADY, info(shade = 0.2)))
        assertNull(RouteCats.fit(RouteCats.Cat.LOOP, info()))
        assertNotNull(RouteCats.fit(RouteCats.Cat.LOOP, info(loop = true)))
        assertNull(RouteCats.fit(RouteCats.Cat.NIGHT, info(lit = 0.4)))
        assertEquals(0.9, RouteCats.fit(RouteCats.Cat.NIGHT, info(lit = 0.9))!!, 1e-9)
        assertNull(RouteCats.fit(RouteCats.Cat.NIGHT, RouteCats.Info(5000.0, 0.8, 0.0, 0.0, false, 0.9, true, emptyMap(), null, 0, false)))
    }

    @Test fun categoryScoringPrefersSafeStreetsTravelAndSummit() {
        val side = info(street = mapOf(Safety.SIDEWALK to 500.0))
        val shoulder = info(street = mapOf(Safety.SHOULDER to 500.0))
        val none = info(street = mapOf(Safety.NONE to 500.0))
        assertEquals(0.1, RouteCats.roadPenalty(side.street, 5000.0), 1e-9)
        assertEquals(0.2, RouteCats.roadPenalty(shoulder.street, 5000.0), 1e-9)
        assertEquals(0.35, RouteCats.roadPenalty(none.street, 5000.0), 1e-9)
        val c = RouteCats.Cat.TRAIL
        val sSide = RouteCats.score(c, side, false, false)!!; val sSh = RouteCats.score(c, shoulder, false, false)!!; val sNone = RouteCats.score(c, none, false, false)!!
        assertTrue(sSide > sSh && sSh > sNone)
        // travelling leans to climbing and shade
        val hillyShady = info(climb = 150.0, shade = 0.8); val flatSunny = info(climb = 10.0, shade = 0.1)
        assertTrue(RouteCats.score(c, hillyShady, true, false)!! - RouteCats.score(c, flatSunny, true, false)!! >
            RouteCats.score(c, hillyShady, false, false)!! - RouteCats.score(c, flatSunny, false, false)!!)
        // a length far from the plan costs
        assertTrue(RouteCats.score(c, info(fit = 1.0), false, false)!! > RouteCats.score(c, info(fit = 1.6), false, false)!!)
        // include a summit
        val top = info(summit = true); val noTop = info(off = 0.95)
        val ranked = RouteCats.rank(c, listOf("a" to noTop, "b" to top), travel = false, wantSummit = true)
        assertEquals("b", ranked.first().first)
        assertEquals("a", RouteCats.rank(c, listOf("a" to noTop, "b" to top), travel = false, wantSummit = false).first().first)
        assertEquals(1, RouteCats.rank(c, listOf("a" to noTop, "b" to info(off = 0.2)), false, false).size)
        assertEquals(RouteCats.Cat.TRAIL, RouteCats.defaultCat(listOf("a" to info(off = 0.1, loop = true)), travel = true))
        assertEquals(RouteCats.Cat.HILLY, RouteCats.defaultCat(listOf("a" to info(off = 0.1, climb = 300.0, shade = 0.1)), travel = false))
    }

    @Test fun cardLine() {
        assertEquals("81% off-road · +610 ft (186 m) · 60% shade", RouteCats.line(info(off = 0.81, climb = 185.93, shade = 0.6)))
        assertEquals("95% off-road · ▲ summit", RouteCats.line(info(off = 0.95, climb = null, shade = null, summit = true)))
    }
}
