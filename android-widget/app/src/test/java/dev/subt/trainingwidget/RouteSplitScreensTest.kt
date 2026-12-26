package dev.subt.trainingwidget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate
import kotlin.math.cos

/** Routes: the nice part against getting there, short paths only at the bottom, the map that zooms. All places are made up. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class RouteSplitScreensTest {
    @get:org.junit.Rule val stuck = StuckWatch(60)
    private lateinit var ctx: Context
    private val outDir = File(System.getProperty("screens.dir") ?: "build/screens").apply { mkdirs() }
    private val la0 = 41.0; private val lo0 = -105.0
    private fun at(dx: Double, dy: Double) = LL(la0 + dy / 110_540.0, lo0 + dx / (111_320.0 * cos(Math.toRadians(la0))))

    private fun way(id: Int, tags: String, pts: List<Pair<Long, LL>>) = """{"type":"way","id":$id,"nodes":[${pts.joinToString(",") { "${it.first}" }}],
        "geometry":[${pts.joinToString(",") { """{"lat":${it.second.lat},"lon":${it.second.lon}}""" }}],"tags":{$tags}}"""

    /** Streets every 100 m, a river path 800 m east (long when [river]), a short park path 300 m north. */
    private fun map(river: Boolean): String {
        val ways = ArrayList<String>()
        var id = 1
        fun n(i: Int, j: Int) = 10_000L + (i + 50) * 200 + (j + 50)
        for (k in -8..8) {
            ways += way(id++, "\"highway\":\"residential\",\"name\":\"Street $k\",\"lit\":\"yes\"", (-8..8).map { n(it, k) to at(it * 100.0, k * 100.0) })
            ways += way(id++, "\"highway\":\"residential\",\"name\":\"Avenue $k\",\"lit\":\"yes\"", (-8..8).map { n(k, it) to at(k * 100.0, it * 100.0) })
        }
        if (river) ways += way(id++, "\"highway\":\"path\",\"name\":\"River Path B\",\"surface\":\"asphalt\",\"lit\":\"yes\"",
            (0..60).map { j -> (if (j == 0) n(8, 0) else 90_000L + j) to at(800.0 + j * 12.0, j * 100.0) })
        ways += way(id++, "\"highway\":\"path\",\"name\":\"Park Path A\",\"surface\":\"asphalt\",\"lit\":\"yes\"",
            listOf(n(0, 3) to at(0.0, 300.0)) + (1..4).map { (95_000L + it) to at(it * 100.0, 330.0) } + (4 downTo 0).map { (96_000L + it) to at(it * 100.0, 370.0) })
        return "{\"elements\":[${ways.joinToString(",")}]}"
    }

    private fun seed(river: Boolean) {
        val (inner, outer, _) = RouteEngine.boxes(LL(la0, lo0), RouteStore.limits(ctx, LocalDate.now()), RoutePace.speed(ctx)?.first)
        RouteStore.cachePut(ctx, RouteEngine.areaKey(inner, outer), map(river))
    }

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        Fixture.seed(ctx)
        if (RoutePace.speed(ctx) == null) RouteStore.setPaceFallback(ctx, 2.6)
        val d = LocalDate.now()
        TravelStore.saveTrip(ctx, Travel.Trip(listOf(Travel.Stop(d, d.plusDays(2), "Town A, ST", Travel.Kind.HOTEL, lat = la0, lon = lo0)), "paste", "placeholder"))
        Net.offline = true
    }
    @After fun tearDown() { TravelStore.saveTrip(ctx, null); Net.offline = false }

    private fun texts(v: View, l: MutableList<String> = mutableListOf()): MutableList<String> {
        if (v is TextView && v.isShown) l += v.text.toString()
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), l)
        return l
    }
    private fun find(v: View, t: (View) -> Boolean): View? {
        if (t(v)) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i), t)?.let { return it }
        return null
    }
    private fun waitFor(what: String, a: RoutesActivity, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 25_000
        while (!ok()) {
            shadowOf(Looper.getMainLooper()).idle()
            if (System.currentTimeMillis() > end) throw AssertionError("never came: $what in ${texts(root(a))}")
            Thread.sleep(50)
        }
    }
    private fun root(a: RoutesActivity) = a.findViewById<ViewGroup>(android.R.id.content)
    private fun shoot(a: RoutesActivity, name: String) {
        val col = (root(a).getChildAt(0) as ViewGroup).getChildAt(0)
        val w = (412 * ctx.resources.displayMetrics.density).toInt()
        col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        col.layout(0, 0, w, col.measuredHeight.coerceIn(1, 14000))
        val b = Bitmap.createBitmap(w, col.height, Bitmap.Config.ARGB_8888)
        Canvas(b).apply { drawColor(0xFF0F1218.toInt()); col.draw(this) }
        FileOutputStream(File(outDir, "$name.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun open() = Robolectric.buildActivity(RoutesActivity::class.java).setup()

    @Test fun longPathFirstShortOnesAtTheBottom() {
        seed(true)
        val c = open(); val a = c.get()
        waitFor("the picks", a) { texts(root(a)).any { it.startsWith("Too short for this run") } && texts(root(a)).any { it.contains("nice part") } }
        val t = texts(root(a))
        assertTrue("$t", t.any { it.startsWith("River Path B") || it.endsWith("River Path B") })
        assertFalse("not among the picks: $t", t.any { it.contains("Park Path A") })
        assertTrue("$t", t.any { it.contains("getting there and back") } && t.any { it.startsWith("Run there 0.5 mi") })
        shoot(a, "routes_split_list")
        find(root(a)) { it is TextView && it.text.startsWith("Too short for this run") }!!.performClick()
        assertTrue("${texts(root(a))}", "Park Path A" in texts(root(a)))
        shoot(a, "routes_split_short")
        // the route's own page
        find(root(a)) { it is TextView && it.text == "Map & shade ›" }!!.performClick()
        val p = texts(root(a))
        assertTrue("$p", p.any { it.startsWith("Your ") && it.endsWith(" here") } && "Whole run, from your door" in p)
        shoot(a, "routes_split_page")
        val m = find(root(a)) { it is RouteMapView } as RouteMapView
        assertFalse(m.zoomed)
        m.zoomBy(3f, m.width / 2f, m.height * 0.7f); assertTrue(m.zoomed)
        shoot(a, "routes_split_zoomed")
        m.zoomBy(0.01f, 0f, 0f); assertFalse("never smaller than the whole route", m.zoomed)
        find(root(a)) { it is MapSizeButton }!!.performClick()
        val i = shadowOf(a).nextStartedActivity
        assertEquals(RouteMapActivity::class.java.name, i.component?.className); assertTrue(i.getBooleanExtra(RouteMapActivity.EXTRA_FULL, false))
        c.pause().stop().destroy()
        val f = Robolectric.buildActivity(RouteMapActivity::class.java, i).setup(); val r = f.get()
        val end = System.currentTimeMillis() + 20_000
        fun map() = find(r.findViewById(android.R.id.content)) { it is ReliefMapView } as ReliefMapView
        while (map().thereM == null && System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(50) }
        assertEquals("getting there is 800 m", 800.0, map().thereM!!, 60.0)
        val v = r.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
        FileOutputStream(File(outDir, "routes_split_full.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        f.pause().stop().destroy()
    }

    @Test fun nothingLongEnoughSaysSo() {
        seed(false)
        val c = open(); val a = c.get()
        waitFor("the note", a) { texts(root(a)).any { it.contains("is long enough for") } && texts(root(a)).any { it.startsWith("Too short") } }
        val t = texts(root(a))
        assertTrue("$t", t.any { it.startsWith("From the door") } && t.any { it.startsWith("Longer paths a short drive away") })
        assertFalse("$t", t.any { it.contains("Park Path A") })
        shoot(a, "routes_split_none")
        c.pause().stop().destroy()
    }
}
