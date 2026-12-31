package dev.subt.trainingwidget

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import kotlin.math.cos

/**
 * Where to run, loading: an Overpass answer (a small fixture) through the parser and the candidate finder, the "nothing within your
 * limits" message with what to try, the short server timeout, the new getting-there defaults and their one-time migration, and the
 * All-times tags. Synthetic data around a public park in Denver; no real stay anywhere.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RouteLoadTest {
    private val lat0 = 39.7475
    private val lon0 = -104.9506
    private fun at(dx: Double, dy: Double) = LL(lat0 + dy / 110_540.0, lon0 + dx / (111_320.0 * cos(Math.toRadians(lat0))))

    /** Overpass JSON ("out body geom"): Oak Ave from the stay 500 m east to a 2 km named footway running north–south, sharing node 5010. */
    private fun fixture(): String {
        fun geom(pts: List<LL>) = pts.joinToString(",", "[", "]") { "{\"lat\":${it.lat},\"lon\":${it.lon}}" }
        val trailIds = (0..20).map { 5000L + it }
        val trailPts = (0..20).map { at(500.0, -1000.0 + it * 100.0) }
        val streetIds = (0..4).map { 100L + it } + 5010L
        val streetPts = (0..4).map { at(it * 100.0, 0.0) } + at(500.0, 0.0)
        return """{"version":0.6,"elements":[
            {"type":"way","id":1,"nodes":${trailIds.joinToString(",", "[", "]")},"geometry":${geom(trailPts)},
             "tags":{"highway":"footway","name":"Fixture Trail","surface":"gravel","lit":"yes"}},
            {"type":"way","id":2,"nodes":${streetIds.joinToString(",", "[", "]")},"geometry":${geom(streetPts)},
             "tags":{"highway":"residential","name":"Oak Ave"}},
            {"type":"node","id":9,"lat":${at(510.0, 300.0).lat},"lon":${at(510.0, 300.0).lon},"tags":{"amenity":"drinking_water"}}
        ]}"""
    }

    @Test fun parsesTheFixtureAndFindsTheTrailOnFoot() {
        val data = RouteApis.parse(fixture())
        assertEquals(2, data.ways.size)
        assertEquals(1, data.nodes.size)
        val p = RouteFinder.Params(at(0.0, 0.0), 60, 3.0, RouteFinder.Limits())   // the default: walk ≤ 10 min only
        val f = RouteFinder.find(data, p, 7 * 60, 6 * 60, 18 * 60)
        val pk = f.picks.firstOrNull { it.name == "Fixture Trail" }
        assertNotNull("picks: ${f.picks.map { it.name }} note: ${f.note}", pk)
        assertEquals(RouteFinder.Mode.WALK, pk!!.access.mode)         // 500 m ≈ 6 min on foot; run in and drive are off
        assertTrue(pk.access.minutes in 5..7)
        assertTrue(pk.litFrac >= 0.8)
        assertNull(f.note)
    }

    @Test fun nothingWithinTheLimitsSaysWhatToTry() {
        val data = RouteApis.parse(fixture())
        val p = RouteFinder.Params(at(0.0, 0.0), 60, 3.0, RouteFinder.Limits(walk = 5))
        val f = RouteFinder.find(data, p, 7 * 60, 6 * 60, 18 * 60)
        assertTrue(f.picks.none { it.name == "Fixture Trail" })
        if (f.picks.isEmpty()) assertEquals("Nothing within a 5-min walk — try 10 min or turn on Drive", f.note)
        assertEquals("Nothing within a 10-min walk — try 15 min or turn on Drive", RouteFinder.emptyMessage(RouteFinder.Limits()))
        assertEquals("Nothing within a 20-min walk — turn on Drive", RouteFinder.emptyMessage(RouteFinder.Limits(walk = 20)))
        assertEquals("Nothing within a 10-min walk or a 15-min drive — try 15 min or allow a longer drive",
            RouteFinder.emptyMessage(RouteFinder.Limits(walk = 10, drive = 15)))
        assertTrue(RouteFinder.emptyMessage(RouteFinder.Limits(walk = null)).contains("turn on Walk"))
    }

    @Test fun smallQueriesWithAShortServerTimeout() {
        val b = RGeo.BBox.around(lat0, lon0, 1000.0).outward(2)
        val q = RouteReq.overpassArea(b, b)
        assertTrue(q, q.startsWith("[out:json][timeout:25];"))
        assertTrue(RouteReq.overpassBuildings(listOf(b)).startsWith("[out:json][timeout:25];"))
        assertTrue(RouteReq.OVERPASS_SERVERS.size >= 2)
        // walk 10 min: about 800 m plus room for the corridor, far under the old 2.3–8 km
        val lim = RouteFinder.Limits()
        assertEquals(798.0 + RouteFinder.CORRIDOR_ROOM_M, RouteFinder.radius(lim, 3.0), 1.0)
        assertEquals(1098.0, RouteFinder.streetRadius(lim, 3.0), 1.0)
        // running there up to 2 mi: paths and main streets further out, every street only near you
        val far = RouteFinder.Limits(runInM = 3218.7)
        assertEquals(3218.7 / 1.25 + RouteFinder.CORRIDOR_ROOM_M, RouteFinder.radius(far, 3.0), 1.0)
        assertEquals(1600.0, RouteFinder.streetRadius(far, 3.0), 1.0)
    }

    @Test fun gettingThereDefaultsAndMigration() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val sp = ctx.getSharedPreferences("routes", Context.MODE_PRIVATE)
        // an old install that stored the old defaults, and one day you chose yourself
        sp.edit().clear().putInt("lim_run", 15).putInt("lim_drive", 15).putInt("lim_walk", 10)
            .putString("limd_2026-12-20", "{\"drive\":15}").commit()
        assertEquals("2 mi, in tenths", 20, RouteStore.defaultLimit(ctx, RouteStore.Lim.RUN))
        assertNull(RouteStore.defaultLimit(ctx, RouteStore.Lim.DRIVE))
        assertEquals(10, RouteStore.defaultLimit(ctx, RouteStore.Lim.WALK))
        assertEquals(15, RouteStore.limits(ctx, LocalDate.parse("2026-12-20")).drive)   // the day's own choice stays
        assertEquals(RouteFinder.Limits(20 * 160.9344, 10, null), RouteStore.limits(ctx, LocalDate.parse("2026-12-21")))
        assertEquals(listOf(5, 10, 15, 20), RouteStore.choices(RouteStore.Lim.WALK))
        // a fresh install
        sp.edit().clear().commit()
        assertEquals(RouteFinder.Limits(20 * 160.9344, 10, null), RouteStore.limits(ctx, LocalDate.parse("2026-12-21")))
    }

    @Test fun allTimesBlendAndTags() {
        data class C(val name: String, val m: RouteFinder.Metrics)
        val shadyUnlit = C("shady creek", RouteFinder.Metrics(shade = 0.9, nature = 0.9, outBack = 1.0, crossings = 1, lit = 0.1))
        val litPath = C("lit river path", RouteFinder.Metrics(shade = 0.6, nature = 0.7, outBack = 1.0, crossings = 1, lit = 0.9))
        val street = C("busy street", RouteFinder.Metrics(shade = 0.2, nature = 0.0, outBack = 1.0, crossings = 8, lit = 1.0, traffic = 0.9))
        val b = RouteFinder.blend(listOf(shadyUnlit, street, litPath), { it.m }, RouteFinder.Crit.DAY, RouteFinder.Crit.NIGHT, cloudy = false, popularityKnown = false)
        assertEquals("lit river path", b.first().item.name)       // good by day and at night
        val creek = b.first { it.item.name == "shady creek" }
        assertNull(creek.night); assertEquals("unlit", creek.nightWhy)
        val byHour = (6..18).associateWith { if (it < 10) 0.8 else 0.3 }
        assertEquals(listOf("best by day · shaded until 10:00", "day only · unlit"), RouteFinder.whenTags(creek, 0.1, byHour))
        assertEquals(listOf("best at night", "OK at night · lit", "by day: shaded until 10:00"), RouteFinder.whenTags(b.first(), 0.9, byHour))
        assertEquals("shaded from 15:00", RouteFinder.shadeSpan((6..18).associateWith { if (it >= 15) 0.7 else 0.2 }))
        assertEquals("shaded all day", RouteFinder.shadeSpan((6..18).associateWith { 0.9 }))
        assertNull(RouteFinder.shadeSpan(null))
        // before sunrise is not shade: 06 all dark, 07 mostly, 08 a fifth
        val shade = mapOf(6 to 1.0, 7 to 0.9, 8 to 0.4, 9 to 0.3, 10 to 0.37); val dark = mapOf(6 to 1.0, 7 to 0.7, 8 to 0.2)
        assertEquals("shaded until 08:00", RouteFinder.shadeSpan(shade))
        val sun = RouteShade.lightOnly(shade, dark)
        assertEquals(setOf(8, 9, 10), sun.keys); assertEquals(0.25, sun[8]!!, 1e-9); assertEquals(0.37, sun[10]!!, 1e-9)
        assertEquals("little shade", RouteFinder.shadeSpan(sun))
    }
}
