package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate

/**
 * The travel Focus home rendered from sample data to PNGs in build/screens (a normal travel day and a move day), built in a plain
 * activity so it never waits on the main screen. Runs in its own non-blocking CI step, like ScreensTest.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class TravelScreensTest {
    private lateinit var ctx: Context
    private val outDir = File(System.getProperty("screens.dir") ?: "build/screens").apply { mkdirs() }
    private val today = LocalDate.now()

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        Fixture.seed(ctx)          // offline, with a plan, load and steps
        WxFixture.seed(ctx)        // a cached forecast for the run windows and the stop's weather
    }

    @After fun tearDown() {
        TravelStore.saveTrip(ctx, null)
    }

    private fun texts(v: View, out: MutableList<String> = mutableListOf()): MutableList<String> {
        if (v is TextView) out += v.text.toString()
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    /** Builds the Focus home into a scrolling column, saves it as [name].png and returns its words. */
    private fun render(name: String): List<String> {
        val act = Robolectric.buildActivity(Activity::class.java).create().get()
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 32, 32, 32) }
        ScrollView(act).addView(col)
        TravelUi.focus(act, col, 412) {}
        val w = (412 * act.resources.displayMetrics.density).toInt()
        col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val h = col.measuredHeight.coerceIn(1, 16000)
        col.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(0xFF0F1218.toInt())
        col.draw(c)
        FileOutputStream(File(outDir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return texts(col)
    }

    @Test fun travelHomeNormalDay() {
        TravelStore.saveTrip(ctx, Travel.Trip(listOf(
            Travel.Stop(today.minusDays(1), today.plusDays(1), "Example City, ST", Travel.Kind.FAMILY, lat = 40.02, lon = -105.27),
            Travel.Stop(today.plusDays(2), today.plusDays(5), "Other Town, ST", Travel.Kind.ROAD, depart = "10:00", arrive = "16:00", lat = 39.74, lon = -104.99),
        ), "paste", "placeholder"))
        val t = render("travel_home")
        assertTrue("the pill: $t", t.any { it.startsWith("✈ ") && it.contains("Day ") })
        assertTrue("the city: $t", t.contains("Example City"))
        assertTrue("today's plan link: $t", t.contains("Today's plan ›"))
        assertTrue("the action chips: $t", t.contains("Plan ahead ›") && t.contains("📍 Where to run ›") && t.contains("Trip & changes ›"))
        assertTrue("no separate Today card: $t", !t.contains("TODAY"))
        assertTrue("no separate timeline card: $t", !t.contains("TRIP"))
    }

    @Test fun travelHomeMoveDay() {
        TravelStore.saveTrip(ctx, Travel.Trip(listOf(
            Travel.Stop(today.minusDays(2), today.minusDays(1), "Example City, ST", Travel.Kind.FAMILY, lat = 40.02, lon = -105.27),
            Travel.Stop(today, today.plusDays(3), "Other Town, ST", Travel.Kind.ROAD, depart = "10:00", arrive = "16:00", lat = 39.74, lon = -104.99),
        ), "paste", "placeholder"))
        val t = render("travel_home_move")
        assertTrue("A → B: $t", t.contains("Example City → Other Town"))
        assertTrue("the drive: $t", t.any { it.startsWith("🚗 drive ~6h · 10:00–16:00") })
        assertTrue("run before you leave, or why not: $t", t.any { it.startsWith("Run before you leave") || it.startsWith("No window before you leave") || it.startsWith("✓ ") || it.startsWith("Rest day") })
        assertTrue("the move-day card is in the hero, not separate: $t", t.none { it.contains("· move to ") })
    }
}
