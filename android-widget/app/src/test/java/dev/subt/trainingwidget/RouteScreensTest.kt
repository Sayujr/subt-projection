package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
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
import java.security.MessageDigest
import kotlin.math.cos

/** The route page with photos, one photo's page and the Open in… list, on a made-up line beside a public park in Denver. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class RouteScreensTest {
    @get:org.junit.Rule val stuck = StuckWatch(60)
    private lateinit var ctx: Context
    private val outDir = File(System.getProperty("screens.dir") ?: "build/screens").apply { mkdirs() }

    private fun at(dx: Double, dy: Double) = LL(39.7475 + dy / 110_540.0, -104.9506 + dx / (111_320.0 * cos(Math.toRadians(39.7475))))
    private val out = (0..150).map { at(it * 20.0, it * 6.0) }
    private val shots = listOf(PhotoFixture.P("One.jpg", at(20.0, 20.0), "Stone gate"), PhotoFixture.P("Two.jpg", at(1500.0, 460.0), "The lake from the path"),
        PhotoFixture.P("Three.jpg", at(2900.0, 880.0), "Old boathouse"))

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        Fixture.seed(ctx)
        for ((la, lo) in PhotoRules.areas(out)) RouteStore.cachePut(ctx, "photos|$la|$lo", PhotoFixture.body(shots))
        val dir = File(ctx.cacheDir, "photos").apply { mkdirs() }
        shots.forEachIndexed { i, p ->
            val b = Bitmap.createBitmap(500, 375, Bitmap.Config.ARGB_8888)
            Canvas(b).apply { drawColor(listOf(0xFF7FA8C9, 0xFF6E9A6B, 0xFFC99A5B)[i].toInt()); drawRect(0f, 250f, 500f, 375f, android.graphics.Paint().apply { color = Color.DKGRAY }) }
            val n = MessageDigest.getInstance("SHA-1").digest(PhotoFixture.thumb(p).toByteArray()).joinToString("") { "%02x".format(it) }
            FileOutputStream(File(dir, "$n.jpg")).use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        }
    }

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

    private fun shoot(col: View, name: String) {
        val w = (412 * ctx.resources.displayMetrics.density).toInt()
        col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val h = col.measuredHeight.coerceIn(1, 12000)
        col.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply { drawColor(0xFF0F1218.toInt()); col.draw(this) }
        FileOutputStream(File(outDir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun root(a: Activity) = a.findViewById<ViewGroup>(android.R.id.content)

    @Test fun routePagePhotosAndStart() {
        val f = RouteMapActivity.writeRouteFile(ctx, "Lake path", out + out.dropLast(1).reversed())
        val c = Robolectric.buildActivity(RouteMapActivity::class.java, RouteMapActivity.intent(ctx, f.path, "Lake path")).setup()
        val a = c.get()
        waitFor("the photos") { "What you'll see" in texts(root(a)) }
        val t = texts(root(a))
        assertTrue("$t", "3 photos" in t && "Go to start" in t && "Open in…" in t && "Get to the start" in t)
        assertTrue("$t", t.any { it.startsWith("0.0 mi (0.0 km) · start") } && "The lake from the path" in t)
        shoot((root(a).getChildAt(0) as ViewGroup).getChildAt(0), "route_photos")
        // a tap opens that photo's page
        find(root(a)) { it.contentDescription?.startsWith("Photo: The lake") == true }!!.performClick()
        val i = shadowOf(a).nextStartedActivity
        assertEquals(RoutePhotoActivity::class.java.name, i.component?.className)
        c.pause().stop().destroy()
        photoPage(i)
    }

    private fun photoPage(i: Intent) {
        val c = Robolectric.buildActivity(RoutePhotoActivity::class.java, i).setup()
        val a = c.get()
        waitFor("the picture") { find(root(a)) { it is android.widget.ImageView && it.drawable != null } != null }
        val t = texts(root(a))
        assertTrue("$t", "2 of 3" in t && "Show on map" in t && "Street View ›" in t && "Hide" in t)
        assertTrue("$t", "Photo: Photographer A · CC BY-SA 4.0 · Wikimedia Commons" in t)
        shoot((root(a).getChildAt(0) as ViewGroup).getChildAt(0), "route_photo_page")
        find(root(a)) { it is TextView && it.text.toString() == "Hide" }!!.performClick()
        assertTrue("Two.jpg" in RoutePhotos.hidden(ctx))
        assertTrue("2 of 2" in texts(root(a)))
        c.pause().stop().destroy()
    }

    @Test fun openInList() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 32, 32, 32) }
        a.setContentView(col)
        var got: RouteOut.To? = null
        RouteOut.cards(GymUi(a), col, RouteOut.list({ true }, null), startsAtStay = true) { got = it }
        val t = texts(col)
        assertTrue("$t", "Google Maps, as a layer" in t && "close, not exact" in t)
        shoot(col, "route_open_in")
        col.getChildAt(1).performClick()
        assertEquals(RouteOut.To.MY_MAPS, got)
    }
}
