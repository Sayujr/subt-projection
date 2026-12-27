package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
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

/** The Hikes page, one hike's day, the hike cards, and the full-screen route map with names, on made-up places. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class HikesScreensTest {
    @get:org.junit.Rule val stuck = StuckWatch(60)
    private lateinit var ctx: Context
    private val today: LocalDate get() = LocalDate.now()
    private val outDir = File(System.getProperty("screens.dir") ?: "build/screens").apply { mkdirs() }
    private val lake = LL(40.12, -105.0)

    private val zone = java.util.TimeZone.getDefault()

    @Before fun setUp() {
        // the made-up places are there: 09:30 is morning
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/Denver"))
        ctx = ApplicationProvider.getApplicationContext()
        Fixture.seed(ctx)
        HikeUi.forget()
        ctx.getSharedPreferences("hikes", 0).edit().clear().commit()
        RwStore.setLocation(ctx, 40.0, -105.0, "Town C")
        HikeStore.saveNotes(ctx, listOf("""
            updated: ${today.minusDays(2)}
            # Home
            Lake Loop | 4.7 | 5400 reviews | 2.4 mi | 260 ft | 70 min | loop | kids, stroller, forest | eat: Curry House A Old Town (Indian 4.6) | start 40.12,-105.0 | https://www.alltrails.com/trail/lake-loop
            start checked: County parks, 2030-01-02
            meet: Lake Cafe, by the stone gate
            parking: Free lot at Oak Rd, 40 cars; Street, permit only on weekends
            hours: 06:00-22:30
            about: A quiet loop round the lake, then up the old stairs to a view of the peaks.
            why: Herons and turtles up close; A view of the peaks for ten minutes of climbing; Cinnamon rolls at the start
            careful: Steep, narrow stairs; No shade after 11:00
            Falls Canyon Trail | 4.8 | 2310 reviews | 5.2 mi | 1240 ft | 2h30 | out & back | kids, waterfall | start 40.75,-105.2
            Cove Trail | 4.6 | 1120 reviews | 3.1 mi | 180 ft | 80 min | loop | kids, beach | start 40.2,-105.2 | closed: part of the trail
            Dry Ridge | 4.1 | 90 reviews | 4.0 mi | 700 ft | 2h00 | loop | start 40.05,-105.1

            Food (ratings looked up; check hours first)
            Curry House A, Old Town: Indian, family-owned, 4.6 from about 1,200 reviews
            Dosa Place B, North Side: South Indian, vegetarian, 4.4 from about 430 reviews
            Bean Corner, Old Town: coffee, 4.7 from about 90 reviews

            # Town A
            Observatory Loop | 4.8 | 3000 reviews | 2.6 mi | 300 ft | 80 min | loop | stroller | start 41.03,-105.0

            Gyms (check prices first)
            Gym A, downtown: squat racks, day pass about ${'$'}20
            Gym B, waterfront: squat rack, bumper plates

            # Town B
            Canyon Walk | 4.5 | 800 reviews | 3.0 mi | 200 ft | 90 min | loop | start 42.52,-105.0
            # On the road
            Halfway Path | 4.7 | 700 reviews | 1.4 mi | 60 ft | 40 min | out & back | kids | start 41.75,-105.02
        """.trimIndent()))
        fun el(la: Double, lo: Double, vararg t: Pair<String, String>) = JSONObject().put("type", "node").put("lat", la).put("lon", lo).put("tags", JSONObject(t.toMap()))
        RouteStore.cachePut(ctx, "hikefun|${RGeo.fmt3(lake.lat)}|${RGeo.fmt3(lake.lon)}", JSONObject().put("elements", JSONArray().put(el(40.13, -105.0, "name" to "Big playground", "leisure" to "playground"))
            .put(el(40.14, -105.01, "name" to "Steam railway", "railway" to "station"))).toString())
        // places to eat: two of the note found on the map, and two more near the hike and near home
        RouteStore.cachePut(ctx, "eatloc|curry house a, old town", "40.14,-105.0"); RouteStore.cachePut(ctx, "eatloc|dosa place b, north side", "40.16,-105.02")
        RouteStore.cachePut(ctx, "eatloc|gym a, town a", "41.01,-105.0")
        for (p in listOf(lake, LL(40.0, -105.0))) RouteStore.cachePut(ctx, "eatosm|INDIAN|${RGeo.fmt3(p.lat)}|${RGeo.fmt3(p.lon)}", JSONObject().put("elements", JSONArray()
            .put(el(p.lat + 0.03, p.lon, "name" to "Tandoor C", "amenity" to "restaurant", "cuisine" to "indian", "phone" to "+1 555 0100"))
            .put(el(p.lat + 0.05, p.lon, "name" to "Spice Kitchen D", "amenity" to "restaurant", "cuisine" to "indian", "opening_hours" to "11:30-21:00"))).toString())
        // woods over the trail, and toilets by the start
        val box = RGeo.BBox.around(lake.lat, lake.lon, 1100.0).outward(3)
        RouteStore.cachePut(ctx, "rmap|" + box.key, JSONObject().put("elements", JSONArray()
            .put(way(1, listOf(40.12 to -105.0, 40.124 to -105.0, 40.127 to -104.997), "highway" to "path", "name" to "Lake Trail"))
            .put(way(2, listOf(40.117 to -105.004, 40.125 to -105.004, 40.125 to -104.995, 40.117 to -104.995, 40.117 to -105.004), "natural" to "wood"))
            .put(way(6, listOf(40.12 to -105.0, 40.1195 to -105.003, 40.121 to -105.006, 40.124 to -105.007), "highway" to "residential", "name" to "Oak Road"))
            .put(way(7, listOf(40.12 to -105.0, 40.1185 to -104.997, 40.117 to -104.991), "highway" to "secondary", "name" to "Main Street"))
            .put(way(8, listOf(40.124 to -105.0, 40.1238 to -105.004, 40.124 to -105.007), "highway" to "steps"))
            .put(el(40.1201, -105.0, "amenity" to "toilets").put("id", 5))).toString())
        // two photos near the start, and heights that rise to the north
        fun shot(n: String, la: Double, c: Int): JSONObject {
            val url = "https://example.org/$n.jpg"
            val f = File(File(ctx.cacheDir, "photos").apply { mkdirs() }, java.security.MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) } + ".jpg")
            FileOutputStream(f).use { Bitmap.createBitmap(500, 340, Bitmap.Config.ARGB_8888).apply { eraseColor(c) }.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            return JSONObject().put("title", "File:$n.jpg").put("coordinates", JSONArray().put(JSONObject().put("lat", la).put("lon", -105.0)))
                .put("imageinfo", JSONArray().put(JSONObject().put("mime", "image/jpeg").put("thumburl", url).put("url", url).put("width", 1200).put("height", 800)))
        }
        RouteStore.cachePut(ctx, "photos|40.12|-105.00", JSONObject().put("query", JSONObject().put("pages", JSONArray().put(shot("Lake view", 40.1203, 0xFF46627E.toInt())).put(shot("Old stairs", 40.1238, 0xFF7A5A48.toInt())))).toString())
        val z = 14; val x0 = (Terrain.px(-105.0, z) / 256).toInt(); val y0 = (Terrain.py(40.12, z) / 256).toInt()
        for (x in x0 - 1..x0 + 1) for (y in y0 - 1..y0 + 1) FileOutputStream(File(File(ctx.filesDir, "terrain").apply { mkdirs() }, "$z-$x-$y.png")).use {
            Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply { for (r in 0 until 256) { val m = 33268 - ((y - y0) * 256 + r) / 2; for (q in 0 until 256) setPixel(q, r, android.graphics.Color.rgb(m / 256, m % 256, 0)) } }.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }

    @After fun tearDown() { java.util.TimeZone.setDefault(zone); TravelStore.saveTrip(ctx, null); HikeUi.forget() }

    private fun way(id: Int, p: List<Pair<Double, Double>>, vararg t: Pair<String, String>) = JSONObject().put("type", "way").put("id", id)
        // the same place is the same node, so ways that meet are joined
        .put("nodes", JSONArray(p.map { Math.round(it.first * 1e5) * 100_000_000L + Math.round(-it.second * 1e5) }))
        .put("geometry", JSONArray(p.map { JSONObject().put("lat", it.first).put("lon", it.second) })).put("tags", JSONObject(t.toMap()))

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
    private fun waitFor(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 20_000
        while (!ok()) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            if (System.currentTimeMillis() > end) throw AssertionError("never came: $what")
            Thread.sleep(50)
        }
    }
    private fun shoot(col: View, name: String, tall: Int? = null) {
        val w = (412 * ctx.resources.displayMetrics.density).toInt()
        col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), if (tall != null) View.MeasureSpec.makeMeasureSpec(tall, View.MeasureSpec.EXACTLY) else View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val h = col.measuredHeight.coerceIn(1, 12000)
        col.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply { drawColor(0xFF0F1218.toInt()); col.draw(this) }
        FileOutputStream(File(outDir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun root(a: Activity) = a.findViewById<ViewGroup>(android.R.id.content)
    private fun col(a: Activity) = (root(a).getChildAt(0) as ViewGroup).getChildAt(0)
    /** Taps the text, or the nearest thing round it that takes a tap. */
    private fun tap(a: Activity, t: String) {
        var v: View? = find(root(a)) { it is TextView && it.isShown && it.text.toString() == t } ?: throw AssertionError("no \"$t\" in ${texts(root(a))}")
        while (v != null && !v.hasOnClickListeners()) v = v.parent as? View
        v!!.performClick(); shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    @Test fun weekendThenOneHike() {
        val c = Robolectric.buildActivity(HikesActivity::class.java, HikesActivity.intent(ctx)).setup()
        val a = c.get()
        waitFor("the hikes") { "Lake Loop" in texts(root(a)) }
        val t = texts(root(a))
        assertTrue("$t", "★ 4.8" in t && t.any { it.contains("drive · ") } && t.any { it.contains("part of the trail") } && "Below your rule for this distance" in t)
        assertTrue("$t", "Every weekend" in t && "★ 4.8 and 1,000+ reviews ›" in t)
        shoot(col(a), "hikes_weekend")
        tap(a, "Shade")
        assertFalse("Cove Trail" in texts(root(a)))
        tap(a, "Lake Loop")
        waitFor("the places for kids") { "Big playground" in texts(root(a)) }
        waitFor("the shade") { texts(root(a)).any { it.contains("% shaded at") } }
        tap(a, "Big playground")
        val d = texts(root(a))
        assertTrue("$d", "Start hike" in d && "09:30 ›" in d && d.any { it.startsWith("Big playground · ") } && d.any { it.startsWith("Total: hike 2.4 mi") } && "Toilets near the start." in d)
        shoot(col(a), "hikes_day")
        tap(a, "Save this plan")
        assertEquals("Big playground", HikeStore.plans(ctx).single().stop!!.name)
        waitFor("the photos") { find(root(a)) { it.contentDescription?.toString()?.startsWith("Photo: Lake view") == true } != null }
        waitFor("the climb") { texts(root(a)).any { it.startsWith("Climb on the way: +") } }
        val p = texts(root(a))
        assertTrue("$p", "✓ Start checked: County parks, 2030-01-02" in p && "Lake Cafe, by the stone gate" in p && "06:00-22:30" in p && "⚠ Steep, narrow stairs" in p && p.any { it.contains("to finish before sunset (") })
        assertTrue("$p", p.any { it.startsWith("To Lake Trail: ") })
        (find(root(a)) { it is RouteProfileView } as RouteProfileView).onCursor!!(20)
        assertTrue("${texts(root(a))}", texts(root(a)).any { it.contains(" from the start · ") && it.endsWith(" so far") })
        shoot(col(a), "hikes_info")
        (find(root(a)) { it is HikeMapView } as HikeMapView).onPick!!(LL(40.1239, -105.0035))
        waitFor("the stairs") { texts(root(a)).any { it.startsWith("To stairs: ") && it.endsWith(", with stairs") } }
        waitFor("their climb") { texts(root(a)).any { it.startsWith("Climb on the way: +") } }
        shoot(col(a), "hikes_info_stairs")
        tap(a, "Full screen ›")
        org.robolectric.shadows.ShadowDialog.getLatestDialog().let { d ->
            assertTrue(d.isShowing)
            shoot((d.findViewById<ViewGroup>(android.R.id.content)).getChildAt(0), "hikes_map_full", 1800); d.dismiss()
        }
        tap(a, "Share with others")
        @Suppress("DEPRECATION") val sent = shadowOf(a).nextStartedActivity.getParcelableExtra<android.content.Intent>(android.content.Intent.EXTRA_INTENT)!!
        assertTrue(sent.type == "image/jpeg" && sent.getStringExtra(android.content.Intent.EXTRA_TEXT)!!.contains("Herons and turtles up close"))
        tap(a, "Drive to the start")
        val i = shadowOf(a).nextStartedActivity
        assertTrue("${i.data}", i.data.toString().contains("destination=40.120000%2C-105.000000"))
        @Suppress("DEPRECATION") a.onBackPressed()
        tap(a, "Saved")
        assertTrue("${texts(root(a))}", texts(root(a)).any { it.startsWith("Lake Loop · ") })
        shoot(col(a), "hikes_saved")
        tap(a, "Remove")
        assertTrue(HikeStore.plans(ctx).isEmpty())
        c.pause().stop().destroy()
    }

    @Test fun foodTabFoodOnAHikeAndDone() {
        val c = Robolectric.buildActivity(HikesActivity::class.java, HikesActivity.intent(ctx)).setup()
        val a = c.get()
        waitFor("the hikes") { "Lake Loop" in texts(root(a)) }
        assertTrue("${texts(root(a))}", texts(root(a)).any { it.startsWith("Eat after: Curry House A ★ 4.6 · about ") })
        tap(a, "Food")
        waitFor("the map's places") { "Tandoor C" in texts(root(a)) }
        val t = texts(root(a))
        assertTrue("$t", "Picked for you" in t && "Curry House A" in t && "Dosa Place B" in t && "Bean Corner" !in t && "More on the map" in t && "Your usual food: Indian first · change ›" in t)
        shoot(col(a), "hikes_food")
        tap(a, "Coffee")
        assertTrue("${texts(root(a))}", "Bean Corner" in texts(root(a)))
        tap(a, "This weekend")
        waitFor("the hikes again") { "Lake Loop" in texts(root(a)) }
        tap(a, "Lake Loop")
        waitFor("food at the hike") { texts(root(a)).let { "Tandoor C" in it && "add ›" in it } }
        tap(a, "Curry House A  ★ 4.6")
        assertTrue("${texts(root(a))}", "in your day ✓" in texts(root(a)) && texts(root(a)).any { it.startsWith("Curry House A · ") })
        assertTrue("Did you do this one?" in texts(root(a)))
        // did it: rate it; it stays on the phone
        HikeDone.put(ctx, Eats.Did(HikeStore.note(ctx).hikes.first { it.name == "Lake Loop" }.id, "Lake Loop", today.minusDays(3)))
        tap(a, "Coffee"); tap(a, "Indian")
        waitFor("food at the hike again") { "Tandoor C" in texts(root(a)) }
        find(root(a)) { it.contentDescription == "4 of 5 stars" }!!.performClick()
        tap(a, "Kids liked it")
        assertEquals(4 to true, HikeDone.byHike(ctx).values.single().let { it.stars to it.kids })
        assertTrue("${texts(root(a))}", "Also in intervals.icu…" in texts(root(a)))
        shoot(col(a), "hikes_day_food_done")
        @Suppress("DEPRECATION") a.onBackPressed()
        waitFor("done on the list") { texts(root(a)).any { it.startsWith("✓ Done ") && it.contains("★★★★☆ · Kids liked it") } }
        assertTrue(texts(root(a)).let { it.indexOf("Lake Loop") > it.indexOf("Cove Trail") })
        c.pause().stop().destroy()
    }

    @Test fun pastNotices() {
        NotifyLog.clear(ctx)
        NotifyLog.add(ctx, 1, "Easy run at 07:00", "Best time 07:00 to 08:30", android.content.Intent(ctx, CalendarActivity::class.java))
        NotifyLog.add(ctx, 2, "Hike this weekend", "Saturday looks dry", null)
        val c = Robolectric.buildActivity(NoticesActivity::class.java).setup()
        val a = c.get()
        assertTrue("${texts(root(a))}", "Hike this weekend" in texts(root(a)))
        shoot(col(a), "past_notices")
        tap(a, "Easy run at 07:00")
        assertEquals(CalendarActivity::class.java.name, shadowOf(a).nextStartedActivity.component?.className)
        c.pause().stop().destroy()
    }

    @Test fun tripAndCards() {
        TravelStore.saveTrip(ctx, Travel.Trip(listOf(Travel.Stop(today, today.plusDays(2), "Town A, ST", Travel.Kind.HOTEL, lat = 41.0, lon = -105.0),
            Travel.Stop(today.plusDays(3), today.plusDays(4), "Town B, ST", Travel.Kind.HOTEL, lat = 42.5, lon = -105.0)), "paste", "placeholder"))
        assertTrue(HikeStore.onToday(ctx)); assertTrue("hikes" in HomeOrder.load(ctx))
        val c = Robolectric.buildActivity(HikesActivity::class.java, HikesActivity.intent(ctx)).setup()
        val a = c.get()
        tap(a, "My trip")
        waitFor("both towns") { texts(root(a)).let { "Observatory Loop" in it && "Canyon Walk" in it && "Halfway Path" in it } }
        assertTrue("On the way: Town A → Town B" in texts(root(a)))
        shoot(col(a), "hikes_trip")
        c.pause().stop().destroy()

        val b = Robolectric.buildActivity(Activity::class.java).setup().get()
        val col = LinearLayout(b).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }
        b.setContentView(col)
        fun draw() { col.removeAllViews(); HikeUi.todayCard(b, col) { draw() }; HikeUi.routesCard(b, col, HikeFinder.home(b)!!) { draw() } }
        draw()
        waitFor("the cards") { texts(col).let { "Observatory Loop" in it && "Lake Loop" in it } }
        assertTrue("Hikes today" in texts(col) && "Worth a hike" in texts(col))
        shoot(col, "hikes_cards")
        col.removeAllViews(); EatsUi.gymsCard(b, col) {}
        assertTrue("${texts(col)}", "Gyms near your stay" in texts(col) && "Gym A" in texts(col) && "Gym B" in texts(col) && texts(col).any { it.startsWith("about ") && it.contains("drive") })
        shoot(col, "travel_gyms")
        HikeStore.setTrip(ctx, false)
        assertFalse("hikes" in HomeOrder.load(ctx))
    }

    @Test fun mapFullScreenWithNames() {
        val pts = (0..80).map { LL(40.0 + it * 0.0002, -105.0 + it * 0.00012) }
        val box = RGeo.BBox.of(pts.map { it.lat to it.lon })!!.pad(400.0).outward(3)
        RouteStore.cachePut(ctx, "rmap|" + box.key, JSONObject().put("elements", JSONArray()
            .put(way(1, pts.filterIndexed { i, _ -> i % 8 == 0 }.map { it.lat to it.lon }, "highway" to "footway", "name" to "Creek Path", "surface" to "gravel"))
            .put(way(2, listOf(40.004 to -105.004, 40.004 to -104.988), "highway" to "secondary", "name" to "Mill Road", "surface" to "asphalt"))
            .put(way(3, listOf(40.011 to -105.004, 40.011 to -104.986), "highway" to "residential", "name" to "Orchard Street"))
            .put(way(4, listOf(40.0 to -104.991, 40.016 to -104.991), "highway" to "path", "name" to "Ridge Trail"))
            .put(way(5, listOf(40.007 to -105.004, 40.007 to -104.99), "highway" to "path"))).toString())
        val c = Robolectric.buildActivity(RouteMapActivity::class.java, RouteMapActivity.intent(ctx, RouteMapActivity.writeRouteFile(ctx, "Creek run", pts).path, "Creek run")).setup()
        val a = c.get()
        val map = find(root(a)) { it is ReliefMapView } as ReliefMapView
        waitFor("the streets") { map.model?.data != null }
        assertTrue(MapLayer.NAMES in map.layers && MapLayer.POPULAR !in map.layers)
        map.layers = map.layers + MapLayer.POPULAR
        map.popular = listOf(RouteFinder.Segment(1, "Ridge climb", listOf(LL(40.002, -104.991), LL(40.009, -104.991)), 4200, 9000), RouteFinder.Segment(2, "Mill mile", listOf(LL(40.004, -105.003), LL(40.004, -104.997)), 160, 300))
        find(root(a)) { it.contentDescription == "Full screen" }!!.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val full = root(a).getChildAt(0)
        shoot(full, "route_map_full", root(a).height.coerceAtLeast(1600))
        assertTrue("${map.height}", map.height > root(a).height / 2)
        map.onNameTap!!(RouteNames.lines(map.model!!.data!!).first { it.name == "Creek Path" })
        val t = texts(root(a))
        assertTrue("$t", "Creek Path" in t && t.any { it.startsWith("Footpath · trail (gravel)") } && t.any { it.startsWith("On your route: 0.0–") })
        map.onPopularTap!!(map.popular[0])
        waitFor("its surface") { texts(root(a)).any { it.startsWith("4,200 runners · ") && !it.endsWith("…") } }
        shoot(full, "route_map_full_card", root(a).height.coerceAtLeast(1600))
        tap(a, "Make a route from this ›")
        assertEquals(RouteMapActivity::class.java.name, shadowOf(a).nextStartedActivity.component?.className)
        // back closes the full screen, not the route
        @Suppress("DEPRECATION") a.onBackPressed()
        assertFalse(a.isFinishing)
        assertTrue("This route" in texts(root(a)))
        shoot(col(a), "route_map_page")
        c.pause().stop().destroy()
    }
}
