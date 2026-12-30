package dev.subt.trainingwidget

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
import kotlin.math.cos

/** Police reports near a route after dark. All reports are made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IncidentsTest {
    private val la0 = 34.10; private val lo0 = -118.40
    private fun at(dx: Double, dy: Double) = LL(la0 + dy / 110_540.0, lo0 + dx / (111_320.0 * cos(Math.toRadians(la0))))
    private fun b(dx: Double, dy: Double, all: Int, dark: Int) = at(dx, dy).let { Incidents.Block(it.lat, it.lon, all, dark) }
    private val from = LocalDate.of(2025, 1, 1); private val to = LocalDate.of(2025, 3, 20)
    private val line = listOf(at(0.0, 0.0), at(4000.0, 0.0))
    private val quiet = (0..10).map { b(it * 400.0, 300.0, 2, 0) }

    @Test fun countsWithinABlockAndSaysWhere() {
        val n = Incidents.near(Incidents.Data(from, to, quiet + b(2150.0, 60.0, 9, 6) + b(300.0, 100.0, 3, 1) + b(1000.0, 260.0, 9, 9)), line)!!
        assertEquals(7, n.count)
        assertEquals(2200.0, n.worstM!!, 1.0)
        val (t, warn) = Incidents.line(n)
        assertTrue(warn); assertTrue(t, t.startsWith("7 robberies or serious assaults") && t.contains("1.4 mi (2.2 km)") && !t.contains("no data"))
        assertEquals("7 after-dark reports nearby", Incidents.small(n))
    }

    @Test fun fromYourDoorSaysSo() {
        val n = Incidents.near(Incidents.Data(from, to, quiet + b(2150.0, 60.0, 9, 6)), line, door = true)!!
        assertTrue(Incidents.line(n).first.contains("1.4 mi (2.2 km) from your start"))
    }

    @Test fun noneIsNeverCalledSafe() {
        val n = Incidents.near(Incidents.Data(from, to, quiet), line)!!
        val (t, warn) = Incidents.line(n)
        assertFalse(warn); assertTrue(t, t.contains("doesn't make it safe"))
        assertNull(Incidents.small(n))
    }

    @Test fun noDataSaysSo() {
        assertTrue(Incidents.line(null).first.startsWith("No incident data"))
        val far = Incidents.near(Incidents.Data(from, to, listOf(b(9000.0, 0.0, 5, 5))), line)!!
        assertTrue(Incidents.line(far).first.startsWith("No incident data"))
        val half = Incidents.near(Incidents.Data(from, to, quiet.take(5)), line)!!
        assertTrue(Incidents.line(half).first.contains("Part of the route has no data"))
    }

    @Test fun wholeSquaresOnlyAndOnlyInTheCity() {
        assertTrue(Incidents.tiles(listOf(LL(41.0, -105.0))).isEmpty())
        val t = Incidents.tiles(line)
        assertTrue(t.isNotEmpty())
        val u = java.net.URLDecoder.decode(Incidents.url(t[0], from), "UTF-8")
        assertNotNull(Regex("hndrdth_lat>=34\\.\\d[05] ").find(u))
        assertFalse(u.contains("34.1036") || u.contains("118.3567"))
    }

    @Test fun philadelphiaSaysHomesAreIn() {
        val route = listOf(LL(39.9300, -75.1000), LL(39.9330, -75.1000))
        assertEquals(Incidents.City.PHILADELPHIA, Incidents.city(route))
        val u = java.net.URLDecoder.decode(Incidents.url(Incidents.tiles(route)[0], from, Incidents.City.PHILADELPHIA), "UTF-8")
        assertTrue(u, u.contains("point_y >= 39.90 and point_y < 39.95"))
        val d = Incidents.parse("""{"rows":[{"hndrdth_lat":39.9301,"hndrdth_lon":-75.1000,"n":4,"s":2,"d":"2025-03-20"}],"time":0.1}""", from, homes = true)
        val n = Incidents.near(d, route)!!
        assertEquals(2, n.count)
        assertTrue(Incidents.line(n).first.contains("inside homes"))
    }

    @Test fun readsTheRows() {
        val d = Incidents.parse("""[{"hndrdth_lat":"34.1000","hndrdth_lon":"-118.4000","n":"5","s":"2","d":"2025-03-20T21:00:00.000"},{"n":"3","s":"1"}]""", from)
        assertEquals(1, d.blocks.size); assertEquals(2, d.blocks[0].dark); assertEquals(to, d.to)
    }
}
