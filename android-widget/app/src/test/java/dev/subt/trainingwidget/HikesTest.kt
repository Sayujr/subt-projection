package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject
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

/** The Hikes rules, on made-up places. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HikesTest {
    private val home = LL(40.0, -105.0)
    private fun north(km: Double) = LL(40.0 + km / 111.2, -105.0)
    private fun hike(n: String, r: Double? = 4.6, rev: Int? = 900, vararg f: String, min: Int? = 90) = Hike(n, "Town A", r, rev, 5000.0, 100.0, min, "loop", f.toList())
    private fun item(h: Hike, km: Double) = Hikes.about(home, north(km)).let { Hikes.Item(h, north(km), it, Hikes.worth(h, it)) }

    @Test fun readsTheNote() {
        val n = Hikes.parse("""
            Ask Claude to refresh this.
            updated: 2030-01-02
            today: 2030-01-05..2030-01-06, 2030-01-12
            # Home
            Lake Loop | 4.7 | 5,400 reviews | 2.4 mi | 260 ft | 70 min | loop | kids, stroller, forest | at: Oak Park, Town C | https://www.alltrails.com/trail/lake-loop
            - Falls Trail | ★ 4.8 | 2310 reviews | 8.4 km | +378 m | 2h30 | out & back | waterfall | start 40.5,-105.5 | closed: part of the upper loop
            # Town A, ST
            Cliff Path [CLOSED] | 4.5
            - just words
        """.trimIndent())
        assertEquals(LocalDate.of(2030, 1, 2), n.updated)
        assertEquals(listOf(LocalDate.of(2030, 1, 5) to LocalDate.of(2030, 1, 6), LocalDate.of(2030, 1, 12) to LocalDate.of(2030, 1, 12)), n.today)
        assertEquals(3, n.hikes.size); assertEquals(1, n.unread)
        val a = n.hikes[0]
        assertEquals("Home", a.base); assertEquals(4.7, a.rating!!, 1e-9); assertEquals(5400, a.reviews); assertEquals(70, a.minutes); assertEquals("loop", a.type)
        assertEquals(260 * 0.3048, a.climbM!!, 0.01); assertEquals(2.4 * 1609.344, a.lengthM!!, 0.1); assertEquals("Oak Park, Town C", a.where)
        assertTrue(a.kids && a.stroller && a.shade && !a.waterfall && a.link!!.startsWith("https"))
        val b = n.hikes[1]
        assertEquals(150, b.minutes); assertEquals(378.0, b.climbM!!, 0.01); assertEquals(8400.0, b.lengthM!!, 0.1); assertEquals(LL(40.5, -105.5), b.start)
        assertEquals("out & back", b.type); assertTrue(b.closed!!.contains("part") && !b.fullyClosed)
        assertTrue(n.hikes[2].fullyClosed); assertEquals("Cliff Path", n.hikes[2].name)
        assertEquals(listOf("Cliff Path"), Hikes.forBase(n.hikes, "Town A").map { it.name })
        for (h in n.hikes) assertEquals(h, Hike.fromJson(JSONObject(h.toJson().toString())))
    }

    @Test fun furtherNeedsBetter() {
        assertTrue(item(hike("Near", 4.3, 10), 5.0).worth)
        assertFalse(item(hike("Middle, few reviews", 4.6, 50), 25.0).worth)
        assertTrue(item(hike("Middle", 4.5, 300), 25.0).worth)
        assertFalse(item(hike("Far", 4.7, 2000), 75.0).worth)
        assertTrue(item(hike("Far, great", 4.8, 2000), 75.0).worth)
        assertFalse(item(hike("Over 2 hours", 5.0, 9000), 200.0).worth)
        assertFalse(item(hike("Closed").copy(closed = "Closed"), 5.0).worth)
        assertFalse(item(hike("Unrated", null), 5.0).worth)
        // your own rule, kept as text
        val t = Hikes.TIERS.mapIndexed { i, x -> if (i == 0) x.copy(rating = 4.8, reviews = 500) else x }
        assertEquals(t, Hikes.tiersFrom(Hikes.tiersToText(t))); assertEquals(Hikes.TIERS, Hikes.tiersFrom("junk"))
        assertFalse(Hikes.worth(hike("Near", 4.3), Hikes.about(home, north(5.0)), t))
        assertEquals("★ 4.8 and 1,000+ reviews", Hikes.TIERS.last().need)
    }

    @Test fun filtersAndOrder() {
        val a = item(hike("Shady", 4.4, 900, "forest"), 6.0); val b = item(hike("Kids", 4.5, 900, "kids", "stroller", min = 50), 10.0)
        val c = item(hike("Best", 4.9, 5000, "waterfall"), 70.0); val u = item(hike("Unrated", null), 2.0); val far = item(hike("Too far"), 220.0)
        val all = listOf(u, far, a, b, c)
        assertEquals(listOf("Unrated"), Hikes.list(all, emptySet(), Hikes.Sort.NEAR).takeLast(1).map { it.hike.name })
        assertEquals(listOf("Shady", "Kids", "Best", "Unrated"), Hikes.list(all, emptySet(), Hikes.Sort.NEAR).map { it.hike.name })
        assertEquals("Best", Hikes.list(all, emptySet(), Hikes.Sort.RATED)[0].hike.name)
        assertEquals("Kids", Hikes.list(all, emptySet(), Hikes.Sort.KIDS)[0].hike.name)
        assertEquals("Shady", Hikes.list(all, emptySet(), Hikes.Sort.SHADE)[0].hike.name)
        assertEquals(listOf("Kids"), Hikes.list(all, setOf(Hikes.Filter.KIDS, Hikes.Filter.SHORT, Hikes.Filter.HOUR), Hikes.Sort.WORTH).map { it.hike.name })
        assertEquals("Far, but among the best rated within 2 hours", Hikes.why(c, all).takeIf { c.drive!!.minutes >= 60 } ?: "Far, but among the best rated within 2 hours")
        assertEquals("Closest good one", Hikes.why(a, all))
    }

    @Test fun betterDayAndToday() {
        val sat = LocalDate.of(2030, 1, 5); val sun = sat.plusDays(1)
        val wet = Hikes.DayWx(sat, 12.0, 80, 13, 17 * 60, 100, "Long run"); val dry = Hikes.DayWx(sun, 15.0, 5, null, 17 * 60, 0, null)
        assertEquals(sun, Hikes.better(listOf(wet, dry))!!.date)
        assertNull(Hikes.better(listOf(dry, Hikes.DayWx(sat, 15.0, 5, null, null, 0, null))))
        assertNull(Hikes.better(listOf(dry, Hikes.DayWx(sat, null, null, null, null, 0, null))))
        assertTrue(Hikes.dayText(wet), Hikes.dayText(wet).endsWith("rain from 13:00 · sunset 17:00"))
        assertEquals(sat to sun, Hikes.weekend(LocalDate.of(2030, 1, 2))); assertEquals(sat to sun, Hikes.weekend(sun))
        assertEquals(sat.plusWeeks(1), Hikes.weekend(sat, 1).first)
        fun r(trip: Boolean = false, every: Boolean = false, once: Set<LocalDate> = emptySet(), note: List<Pair<LocalDate, LocalDate>> = emptyList()) = Hikes.TodayRule(trip, every, once, note)
        assertTrue(Hikes.onToday(r(trip = true), sat.minusDays(3), true)); assertFalse(Hikes.onToday(r(trip = true), sat, false))
        assertTrue(Hikes.onToday(r(once = setOf(sat)), sun, false)); assertFalse(Hikes.onToday(r(once = setOf(sat)), sun.plusDays(6), false))
        assertFalse(Hikes.onToday(r(every = true), sat.minusDays(1), false)); assertTrue(Hikes.onToday(r(every = true), sat, false))
        assertTrue(Hikes.onToday(r(note = listOf(sat.minusDays(1) to sat)), sat.minusDays(1), false))
    }

    @Test fun theDayAddsUp() {
        val at = north(20.0)
        val p = Hikes.Plan("x", "Lake Loop", LocalDate.of(2030, 1, 5), 9 * 60 + 30, 14 * 60, 30, null, 45, 35, 30_000.0, 90, 5000.0, at, "home", false)
        val d = Hikes.day(p)
        assertEquals(8 * 60 + 45, d.leave); assertEquals(12 * 60 + 5, d.back); assertEquals(115, d.spare); assertEquals(11 * 60 + 25, d.latestStart); assertEquals(60_000.0, d.driveM, 0.1)
        val q = p.copy(stop = Hikes.Fun("Big playground", "Playground", north(22.0), 2000.0), backBy = 12 * 60 + 30)
        val e = Hikes.day(q)
        assertTrue(e.back > d.back + 45 && e.spare!! < 0 && e.driveM > 60_000)
        assertEquals("Back", e.steps.last().text)
        // starting when it says makes it just in time
        assertEquals(0, Hikes.day(q.copy(start = e.latestStart!!)).spare)
        assertEquals(q, Hikes.Plan.fromJson(JSONObject(q.toJson().toString())))
        val (h, m) = Hikes.totals(listOf(p, p)); assertEquals(10_000.0, h, 0.1); assertEquals(120_000.0, m, 0.1)
    }

    @Test fun carRoute() {
        assertEquals("https://www.google.com/maps/dir/?api=1&destination=40.500000%2C-105.500000&travelmode=driving", Hikes.mapsUrl(LL(40.5, -105.5), "X", null, null))
        val u = Hikes.mapsUrl(null, "Lake Loop, Town C", LL(40.6, -105.6), LL(40.0, -105.0))
        assertTrue(u, u.contains("&origin=40.000000%2C-105.000000") && u.contains("&destination=40.000000%2C-105.000000") && u.contains("&waypoints=Lake+Loop%2C+Town+C%7C40.600000%2C-105.600000"))
    }

    @Test fun onTheWayBetweenTowns() {
        val b = north(150.0)
        val mid = hike("Halfway"); val off = hike("Far off the road"); val inA = hike("In Town A")
        val l = Hikes.onTheWay(home, b, listOf(mid to LL(north(75.0).lat, -104.98), off to LL(north(75.0).lat, -103.6), inA to north(2.0)))
        assertEquals(listOf("Halfway"), l.map { it.item.hike.name })
        assertTrue(l[0].extraMin <= 15); assertEquals("about halfway", Hikes.alongWord(l[0].along))
        assertTrue(Hikes.onTheWay(home, north(5.0), listOf(mid to north(3.0))).isEmpty())
    }

    @Test fun readsTheMap() {
        fun el(la: Double, lo: Double, vararg t: Pair<String, String>) = JSONObject().put("type", "node").put("lat", la).put("lon", lo).put("tags", JSONObject(t.toMap()))
        val j = JSONObject().put("elements", JSONArray().put(el(40.01, -105.0, "name" to "Big playground", "leisure" to "playground")).put(el(40.03, -105.0, "name" to "Cones", "amenity" to "ice_cream"))
            .put(el(40.02, -105.0, "leisure" to "playground")).put(JSONObject().put("type", "way").put("center", JSONObject().put("lat", 40.02).put("lon", -105.0)).put("tags", JSONObject().put("name", "Zoo").put("tourism", "zoo")))).toString()
        assertEquals(listOf("Playground", "Zoo", "Ice cream"), Hikes.parseFun(j, home).map { it.kind })
        val t = JSONObject().put("elements", JSONArray().put(JSONObject().put("type", "relation").put("center", JSONObject().put("lat", 40.1).put("lon", -105.1)).put("tags", JSONObject().put("name", "Ridge Trail").put("distance", "6.5 km")))).toString()
        Hikes.parseTrails(t, "Town A").single().let { assertTrue(it.osm && it.rating == null); assertEquals(6500.0, it.lengthM!!, 0.1); assertNotNull(it.start) }
    }

    @Test fun shadeByHour() {
        fun sq(la: Double, lo: Double, r: Double) = doubleArrayOf(la - r, la - r, la + r, la + r) to doubleArrayOf(lo - r, lo + r, lo + r, lo - r)
        fun way(id: Long, name: String, lo: Double) = Osm.Way(id, longArrayOf(id * 10, id * 10 + 1), doubleArrayOf(40.0, 40.004), doubleArrayOf(lo, lo), mapOf("highway" to "path", "name" to name))
        val d = Osm.Data(emptyList(), listOf(way(1, "Lake Trail", -105.0), way(2, "Bare Ridge", -104.98)), listOf(Osm.Area(9, listOf(sq(40.002, -105.0, 0.004)), mapOf("natural" to "wood"))))
        val date = LocalDate.of(2030, 6, 15); val z = ZoneId.of("America/Denver")
        val a = HikeFinder.shade(d, "Lake Loop Trail", home, date, z)
        assertTrue(a.named); assertTrue("${a.byHour}", a.byHour[12]!! > 0.95 && 6 in a.byHour)
        assertTrue(HikeFinder.shade(d, "Something else", home, date, z).let { !it.named && it.byHour[12]!! in 0.3..0.7 })
        assertTrue(HikeFinder.shade(Osm.Data(emptyList(), d.ways, emptyList()), "Lake Loop", home, date, z).byHour.isEmpty())
    }

    // ================================================================ names on the route map

    @Test fun namesJoinAndFit() {
        fun way(id: Long, n: LongArray, la: DoubleArray, lo: DoubleArray, vararg t: Pair<String, String>) = Osm.Way(id, n, la, lo, t.toMap())
        val d = Osm.Data(emptyList(), listOf(
            way(1, longArrayOf(1, 2), doubleArrayOf(40.0, 40.0), doubleArrayOf(-105.0, -104.99), "highway" to "footway", "name" to "Creek Path", "surface" to "gravel"),
            way(2, longArrayOf(3, 2), doubleArrayOf(40.0, 40.0), doubleArrayOf(-104.98, -104.99), "highway" to "footway", "name" to "Creek Path", "surface" to "gravel"),
            way(3, longArrayOf(7, 8), doubleArrayOf(40.0, 40.1), doubleArrayOf(-105.0, -105.0), "highway" to "residential")), emptyList())
        val l = RouteNames.lines(d).single()       // the street without a name stays without one
        assertEquals("Creek Path", l.name); assertEquals(3, l.lat.size); assertEquals(-104.98, l.lon.last(), 1e-9)
        assertEquals("footpath", RouteNames.kind(l)); assertTrue(RouteNames.surface(l), RouteNames.surface(l).contains("gravel"))
        val x = floatArrayOf(300f, 0f); val y = floatArrayOf(50f, 50f)
        val at = RouteNames.place(x, y, 80f, 300f, 100f)!!
        val p = RouteNames.piece(x, y, at.first, at.second)
        assertTrue(p.first().first < p.last().first); assertEquals(80f, p.last().first - p.first().first, 0.5f)
        assertNull(RouteNames.place(x, y, 290f, 300f, 100f))                                          // too short for it: shows after zooming in
        assertNull(RouteNames.place(x, y, 80f, 300f, 100f) { _, _ -> false })
        // a tight zigzag has no straight stretch for the text
        assertNull(RouteNames.place(floatArrayOf(0f, 30f, 0f, 30f, 0f, 30f), floatArrayOf(0f, 10f, 20f, 30f, 40f, 50f), 80f, 100f, 100f))
        assertEquals(5f, RouteNames.away(x, y, 100f, 55f), 0.01f)
    }

    @Test fun whatATapSays() {
        val pts = RouteMatch.points((0..20).map { LL(40.0 + it * 0.001, -105.0) })
        for (p in pts.filter { it.d in 500.0..1100.0 }) { p.wayName = "Creek Path"; p.ele = 100.0 + p.d / 100 }
        val t = RouteNames.onRoute("Creek Path", pts)
        assertTrue(t, t.startsWith("On your route: 0.3–0.7 mi (0.5–1.1 km) · +1") || t.startsWith("On your route: 0.3–0.7 mi (0.5–1.1 km) · +2"))
        assertEquals("Not on your route", RouteNames.onRoute("Elsewhere", pts))
        assertEquals(RouteNames.HEAT[0], RouteNames.heat(10, 10, 9000)); assertEquals(RouteNames.HEAT[3], RouteNames.heat(9000, 10, 9000))
        val s = listOf(LL(40.0, -105.0), LL(40.01, -105.0)); assertEquals(3, RouteNames.course(s).size)
        val loop = listOf(LL(40.0, -105.0), LL(40.01, -105.0), LL(40.0, -105.0001)); assertEquals(loop, RouteNames.course(loop))
    }
}
