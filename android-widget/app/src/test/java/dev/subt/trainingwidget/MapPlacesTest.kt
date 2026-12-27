package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/** The clear route map on an invented town: which way to set off, what you pass, mile marks, and the picture. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class MapPlacesTest {
    @get:org.junit.Rule val stuck = StuckWatch(60)
    /** About 2.4 miles north, then the same way back. */
    private val out = (0..180).map { LL(40.0 + it * 0.0002, -105.0 + 0.003 * (1 - Math.cos(it / 30.0))) }
    private val course = out + out.dropLast(1).reversed()

    private fun place(name: String, lat: Double, lon: Double, vararg tags: Pair<String, String>) = JSONObject().put("type", "node").put("id", name.hashCode()).put("lat", lat).put("lon", lon)
        .put("tags", JSONObject().put("name", name).apply { tags.forEach { (k, v) -> put(k, v) } })
    private val landmarks = JSONObject().put("elements", JSONArray()
        .put(place("Old Harbor", 40.012, -104.9995, "place" to "neighbourhood")).put(place("Northside", 40.031, -104.994, "place" to "suburb"))
        .put(place("Town Stadium", 40.02, -104.992, "leisure" to "stadium", "wikidata" to "Q1")).put(place("Town Hall", 40.003, -105.003, "amenity" to "townhall", "wikidata" to "Q2"))
        .put(place("Town Hall", 40.0031, -105.003, "amenity" to "townhall"))).toString()

    @Test fun wordsForTheWay() {
        assertEquals(listOf("north", "north-east", "east", "south", "north-west", "north"), listOf(0.0, 44.0, 91.0, 180.0, -45.0, 359.0).map { MapPlaces.wind(it) })
        val pl = MapPlaces.parse(landmarks)
        assertEquals(4, pl.size)
        val pts = RouteMatch.points(course); val turn = RouteProfile.length(out)
        assertEquals(listOf(1, 2), MapPlaces.miles(pts, turn).map { it.first })
        val (t, more) = MapPlaces.start(pts, emptyList(), pl)!!
        assertEquals("Start: head north", t); assertTrue("$more", more!!.startsWith("Town Hall "))
        val s = MapPlaces.strip(pts, turn, emptyList(), pl, null, "Your stay")
        assertEquals("Your stay", s.first().name); assertEquals("Turn round", s.last().name)
        assertTrue("${s.map { it.name }}", "Old Harbor" in s.map { it.name } && s.zipWithNext().all { (a, b) -> a.d < b.d })
    }

    @Test fun shortGapsDontSplitASidewalkFlag() {
        val pts = RouteMatch.points(out)
        for ((i, p) in pts.withIndex()) p.safety = when { i in 40..41 -> Safety.OFFROAD; i < 80 -> Safety.SIDEWALK; else -> Safety.NONE }
        val f = MapPlaces.flags(pts, Double.MAX_VALUE)
        assertEquals(listOf(Safety.SIDEWALK, Safety.NONE), f.map { it.safety })
        // an out and back counts one way only
        val b = RouteMatch.points(course).onEach { it.safety = Safety.SIDEWALK }; val turn = RouteProfile.length(out)
        assertEquals(turn, MapPlaces.flags(b, turn).single().len, 30.0)
    }

    private fun way(id: Long, pts: List<Pair<Double, Double>>, vararg tags: Pair<String, String>) = JSONObject().put("type", "way").put("id", id)
        .put("nodes", JSONArray().apply { pts.indices.forEach { put(if (it == pts.lastIndex && pts[it] == pts[0]) id * 1000 else id * 1000 + it) } })
        .put("geometry", JSONArray().apply { pts.forEach { put(JSONObject().put("lat", it.first).put("lon", it.second)) } })
        .put("tags", JSONObject().apply { tags.forEach { (k, v) -> put(k, v) } })

    private fun find(v: View, ok: (View) -> Boolean): View? = if (ok(v)) v else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it), ok) } }
    private fun texts(v: View): List<String> = (if (v is TextView) listOf(v.text.toString()) else emptyList()) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { texts(g.getChildAt(it)) } } ?: emptyList())
    private fun shoot(a: Activity, name: String) {
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val v = (a.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0)
        v.measure(View.MeasureSpec.makeMeasureSpec(824, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1830, View.MeasureSpec.EXACTLY)); v.layout(0, 0, 824, 1830)
        val b = Bitmap.createBitmap(824, 1830, Bitmap.Config.ARGB_8888); val c = Canvas(b); c.drawColor(0xFF0B0E13.toInt()); v.draw(c)
        FileOutputStream(File(File(System.getProperty("screens.dir") ?: "build/screens").apply { mkdirs() }, "$name.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun theClearMapAndTheReliefMap() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        Fixture.seed(ctx)
        ctx.getSharedPreferences("routemap", 0).edit().clear().commit()
        val box = RGeo.BBox.of(course.map { it.lat to it.lon })!!.pad(400.0).outward(3)
        val els = JSONArray()
        // a grid of streets, two main roads, a freeway, the path itself and a park
        for (i in 0..18) els.put(way(100L + i, listOf(39.997 + i * 0.0022 to -105.009, 39.997 + i * 0.0022 to -104.99), "highway" to if (i % 6 == 2) "secondary" else "residential", "name" to "Street ${'A' + i}", "sidewalk" to if (i < 9) "both" else "no"))
        for (i in 0..6) els.put(way(200L + i, listOf(39.996 to -105.009 + i * 0.003, 40.04 to -105.009 + i * 0.003), "highway" to "residential", "name" to "Avenue ${i + 1}"))
        els.put(way(300, listOf(40.008 to -105.012, 40.028 to -104.988), "highway" to "motorway", "ref" to "XR 7", "name" to "Harbor Freeway"))
        els.put(way(301, out.filterIndexed { i, _ -> i % 4 == 0 }.map { it.lat to it.lon }, "highway" to "tertiary", "name" to "Mill Road", "surface" to "asphalt", "sidewalk" to "both"))
        els.put(way(302, listOf(40.022 to -105.006, 40.028 to -105.006, 40.028 to -104.998, 40.022 to -104.998, 40.022 to -105.006), "leisure" to "park", "name" to "Harbor Park"))
        RouteStore.cachePut(ctx, "rmap|" + box.key, JSONObject().put("elements", els).toString())
        RouteStore.cachePut(ctx, "rland|" + box.key, landmarks)
        val c = Robolectric.buildActivity(RouteMapActivity::class.java, RouteMapActivity.intent(ctx, RouteMapActivity.writeRouteFile(ctx, "Town run", course).path, "Town run")).setup()
        val a = c.get(); val root = a.findViewById<ViewGroup>(android.R.id.content)
        val map = find(root) { it is ReliefMapView } as ReliefMapView
        val end = System.currentTimeMillis() + 20_000
        while (map.spots.isEmpty() && System.currentTimeMillis() < end) { shadowOf(android.os.Looper.getMainLooper()).idle(); Thread.sleep(50) }
        assertTrue("names", map.spots.size == 4 && map.clear)
        map.pins = listOf(out[60], out[130])
        shoot(a, "route_clear")
        val t = texts(root)
        assertTrue("$t", t.any { it.startsWith("Start: head north") } && t.any { "Turn round" in it } && "Relief map" in t && "Clear map" in t)
        // full screen keeps the line and the strip
        find(root) { it.contentDescription == "Full screen" }!!.performClick()
        shoot(a, "route_clear_full")
        assertTrue(texts(root).any { it.startsWith("Start: head north") })
        // the relief map is one tap away and is remembered
        find(root) { it is TextView && it.text.toString() == "Relief map" }!!.performClick()
        assertTrue(!map.clear && ctx.getSharedPreferences("routemap", 0).getString("style", null) == "relief")
        shoot(a, "route_relief_full")
        c.pause().stop().destroy()
    }
}
