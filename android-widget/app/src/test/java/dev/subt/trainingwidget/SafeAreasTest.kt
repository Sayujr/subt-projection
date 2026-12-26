package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos

/** Areas to avoid from the trip note, and what counts as good enough after dark. All places are made up. */
class SafeAreasTest {
    private val la0 = 41.0; private val lo0 = -105.0
    private fun at(dx: Double, dy: Double) = LL(la0 + dy / 110_540.0, lo0 + dx / (111_320.0 * cos(Math.toRadians(la0))))
    private fun n(i: Int, j: Int) = 10_000L + (i + 50) * 200 + (j + 50)

    /** Back streets every 100 m, a river path 800 m east, a lit main road to the southwest, a park with a lit path to the north. */
    private fun town(): Osm.Data {
        val ways = ArrayList<Osm.Way>(); var id = 1L
        fun way(t: Map<String, String>, p: List<Pair<Long, LL>>) { ways += Osm.Way(id++, LongArray(p.size) { p[it].first }, DoubleArray(p.size) { p[it].second.lat }, DoubleArray(p.size) { p[it].second.lon }, t) }
        for (q in -8..8) {
            way(mapOf("highway" to "residential", "name" to "Street $q"), (-8..8).map { n(it, q) to at(it * 100.0, q * 100.0) })
            way(mapOf("highway" to "residential", "name" to "Avenue $q"), (-8..8).map { n(q, it) to at(q * 100.0, it * 100.0) })
        }
        way(mapOf("highway" to "path", "name" to "River Path B", "lit" to "yes"), (0..60).map { j -> (if (j == 0) n(8, 0) else 90_000L + j) to at(800.0 + j * 12, j * 100.0) })
        way(mapOf("highway" to "secondary", "name" to "Main Road M"), (0..60).map { j -> (if (j == 0) n(0, 0) else 80_000L + j) to at(-j * 70.0, -j * 72.0) })
        return Osm.Data(emptyList(), ways, emptyList())
    }
    private fun box(x0: Double, y0: Double, x1: Double, y1: Double) = SafeAreas.Area("Area X", listOf(at(x0, y0), at(x1, y0), at(x1, y1), at(x0, y1)))
    private fun find(avoid: List<SafeAreas.Area>, min: Int = 40) =
        RouteFinder.find(town(), RouteFinder.Params(at(0.0, 0.0), min, 2.6, RouteFinder.Limits(runInM = 3218.7), avoid), 7 * 60, 6 * 60, 18 * 60)

    @Test fun readsTheNote() {
        val t = """2030-03-03..2030-03-05 Town A, ST hotel @ 1 Example Street, Town A, ST
            |Avoid Area X: 1st St to 5th St, Oak Ave to Elm Ave (41.0010,-105.0020; 41.0010,-104.9900; 40.9950,-104.9900; 40.9950,-105.0020)
            |- avoid Area Y: Pine St to Lake St
            |Avoid Area Z (41.0,-105.0; 41.1,-105.0; oops)
            |
            |Read by Training Today (travel mode).""".trimMargin()
        val p = SafeAreas.parse(t)
        assertEquals(listOf("Area X"), p.areas.map { it.name }); assertEquals(4, p.areas[0].corners.size)
        assertEquals(LL(41.0010, -105.0020), p.areas[0].corners[0])
        assertEquals("said to be unplaced, never silently dropped", listOf("Area Y", "Area Z"), p.noCorners)
        assertEquals(1, Travel.parse(t).stops.size)   // the stops read as before
        assertTrue(SafeAreas.parse(null).areas.isEmpty())
    }

    @Test fun nothingGoesThroughAnAreaOrItsBlock() {
        val area = box(300.0, -250.0, 600.0, 250.0)
        val free = find(emptyList()).picks.first { it.name == "River Path B" }
        assertTrue("it went straight through", SafeAreas.crosses(listOf(area), free.access.path))
        val f = find(listOf(area))
        val pk = f.picks.first { it.name == "River Path B" }
        assertTrue("goes round: ${pk.access.meters}", pk.access.meters > free.access.meters + 300)
        for (p in f.picks) assertFalse(p.name, SafeAreas.crosses(listOf(area), p.access.path + p.trail))
        assertEquals(listOf("Area X"), SafeAreas.near(listOf(area), pk.bbox).map { it.name })
        // the path itself runs through one: it ends there
        val onPath = SafeAreas.Area("Area P", listOf(at(700.0, 2000.0), at(1400.0, 2000.0), at(1400.0, 2500.0), at(700.0, 2500.0)))
        find(listOf(onPath)).picks.firstOrNull { it.name == "River Path B" }?.let { assertTrue("${it.availM}", it.availM <= 1900.0); assertFalse(SafeAreas.crosses(listOf(onPath), it.trail)) }
    }

    @Test fun stayingInsideAnArea() {
        val f = find(listOf(box(-200.0, -200.0, 200.0, 200.0)))
        assertTrue(f.picks.isEmpty()); assertEquals("Area X", f.inside)
        assertTrue(f.note!!.startsWith("Where you stay is inside Area X"))
    }

    @Test fun afterDarkOnlyLitMainStreets() {
        val f = find(emptyList())
        fun why(p: RouteFinder.Pick) = RouteFinder.nightWhy(p.metrics(), false)
        val quiet = f.picks.first { it.kind == RouteFinder.Kind.DOOR && !it.mainDoor }
        val main = f.picks.first { it.mainDoor }
        assertNotNull(why(quiet)); assertNull(why(main))
        assertTrue("${main.dark}", main.dark!!.main > 0.9 && main.dark!!.lit > 0.9)
        assertNotNull("a lit path away from streets", why(f.picks.first { it.name == "River Path B" }))
        val ok = RouteFinder.Dark(0.9, 0.9, 0.0)
        fun w(d: RouteFinder.Dark) = RouteFinder.nightWhy(RouteFinder.Metrics(lit = 1.0, dark = d), false)
        assertNull(w(ok)); assertEquals("unlit", w(ok.copy(lit = 0.6))); assertEquals("through a park", w(ok.copy(park = 0.3))); assertEquals("quiet back streets", w(ok.copy(main = 0.5)))
        assertFalse("a motorway isn't a main street", RouteFinder.isMain("motorway") || RouteFinder.isMain("trunk")); assertTrue(RouteFinder.isMain("primary") && RouteFinder.isMain("tertiary"))
    }
}
