package dev.subt.trainingwidget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.widget.Switch
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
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

/** The "Travel view" switch at the top of Today: on a trip, any day when you ask for it, and on a narrow screen. Made-up places. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class TravelSwitchTest {
    @get:org.junit.Rule val stuck = StuckWatch(60)
    private lateinit var ctx: Context
    private val outDir = File(System.getProperty("screens.dir") ?: "build/screens").apply { mkdirs() }

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(ctx)
        Fixture.seed(ctx)
        RwStore.setLocation(ctx, 40.0, -105.0, "Town C")
        TravelStore.saveTrip(ctx, null); PreviewStore.exit(ctx); TravelSwitch.setAny(ctx, false)
    }
    @After fun tearDown() { TravelStore.saveTrip(ctx, null); PreviewStore.exit(ctx); TravelSwitch.setAny(ctx, false) }

    private fun settle() = repeat(4) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(60) }
    private fun main() = Robolectric.buildActivity(MainActivity::class.java, Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "HOME")).setup().also { settle() }
    private fun row(a: MainActivity): View = a.findViewById(R.id.travel_switch_row)
    private fun switch(a: MainActivity): Switch = a.findViewById(R.id.travel_switch)
    private fun shoot(a: MainActivity, name: String) {
        val v = a.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        Canvas(b).let { it.drawColor(0xFF0F1218.toInt()); v.draw(it) }
        FileOutputStream(File(outDir, "$name.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun trip() = LocalDate.now().let { TravelStore.saveTrip(ctx, Travel.Trip(listOf(Travel.Stop(it, it.plusDays(2), "Town A, ST", Travel.Kind.HOTEL, lat = 41.0, lon = -105.0)), "paste", "placeholder")) }

    @Test fun onATrip() {
        trip()
        val c = main(); val a = c.get()
        assertEquals(View.VISIBLE, row(a).visibility); assertTrue(switch(a).isChecked)
        assertEquals("Today", a.findViewById<TextView>(R.id.screen_title).text.toString())
        shoot(a, "travel_switch_on")
        switch(a).performClick(); settle()
        assertFalse(TravelStore.focusOn(ctx)); assertFalse(switch(a).isChecked)
        assertEquals("still there to go back", View.VISIBLE, row(a).visibility)
        shoot(a, "travel_switch_off")
        switch(a).performClick(); settle()
        assertTrue(TravelStore.focusOn(ctx)); assertTrue(switch(a).isChecked)
        c.pause().stop().destroy()
    }

    @Test fun atHomeOnlyWhenAskedFor() {
        val c = main(); val a = c.get()
        assertEquals(View.GONE, row(a).visibility)
        c.pause().stop().destroy()
        TravelSwitch.setAny(ctx, true)
        val d = main(); val b = d.get()
        assertEquals(View.VISIBLE, row(b).visibility); assertFalse(switch(b).isChecked)
        switch(b).performClick(); settle()
        assertTrue(PreviewStore.active(ctx) && switch(b).isChecked)
        assertEquals("no trip is made", null, TravelStore.trip(ctx)); assertFalse(TravelStore.isTravelDay(ctx))
        shoot(b, "travel_switch_home")
        switch(b).performClick(); settle()
        assertFalse(PreviewStore.active(ctx) || switch(b).isChecked)
        d.pause().stop().destroy()
    }

    @Test @Config(sdk = [34], qualifiers = "w360dp-h740dp-xhdpi") fun fitsANarrowScreen() {
        trip()
        val c = main(); val a = c.get()
        shoot(a, "travel_switch_narrow")
        assertEquals("✈ Travel", a.findViewById<TextView>(R.id.travel_switch_label).text.toString())
        for (id in listOf(R.id.screen_title, R.id.travel_switch_label)) a.findViewById<TextView>(id).let { v -> assertEquals(1, v.lineCount); assertEquals("${v.text} cut", 0, v.layout.getEllipsisCount(0)) }
        val gear = a.findViewById<View>(R.id.open_settings)
        assertTrue("the gear is on the screen", gear.width > 0 && gear.right <= (gear.parent as View).width)
        c.pause().stop().destroy()
    }
}
