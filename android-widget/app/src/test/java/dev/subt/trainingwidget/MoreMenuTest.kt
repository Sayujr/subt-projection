package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/** ☰ More: every screen once, the row of four, and the sheet drawn. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class MoreMenuTest {
    private val outDir = File(System.getProperty("screens.dir") ?: "build/screens").apply { mkdirs() }

    private fun texts(v: View, l: MutableList<String> = mutableListOf()): MutableList<String> {
        if (v is TextView) l += v.text.toString()
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), l)
        return l
    }

    private fun tile(v: View, label: String): View? {
        if (v.contentDescription == label) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) tile(v.getChildAt(i), label)?.let { return it }
        return null
    }

    private fun shot(v: View, name: String): View {
        v.measure(View.MeasureSpec.makeMeasureSpec(824, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        val b = Bitmap.createBitmap(v.measuredWidth, v.measuredHeight, Bitmap.Config.ARGB_8888)
        Canvas(b).apply { drawColor(Color.rgb(28, 33, 43)); v.draw(this) }
        FileOutputStream(File(outDir, "$name.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return v
    }

    @Test fun nothingIsLostAndNothingIsShownTwice() {
        val all = MoreMenu.Item.entries.toSet()
        assertEquals(19, all.size)
        assertEquals(all.toList(), MoreMenu.groups(emptyList()).flatMap { it.second })
        val four = MoreMenu.DEFAULT
        val shown = four + MoreMenu.groups(four).flatMap { it.second }
        assertEquals(all, shown.toSet()); assertEquals(all.size, shown.size)
        // a group whose tiles are all in the row isn't an empty heading
        val places = MoreMenu.Item.entries.filter { it.group == MoreMenu.Group.PLACES }
        assertFalse(MoreMenu.groups(places).any { it.first == MoreMenu.Group.PLACES })
    }

    @Test fun theFourAreAlwaysFour() {
        assertEquals(MoreMenu.DEFAULT, MoreMenu.parse(null))
        assertEquals(listOf("GYM", "RACE", "ROUTES", "TRAVEL"), MoreMenu.parse("GYM,NO_LONGER_THERE,GYM,RACE").map { it.name })
        val four = MoreMenu.DEFAULT
        assertEquals(listOf("ROUTES", "GYM", "GOALS", "FOOD"), MoreMenu.swap(four, MoreMenu.Item.TRAVEL, MoreMenu.Item.GYM).map { it.name })
        assertEquals("already in the row", four, MoreMenu.swap(four, MoreMenu.Item.TRAVEL, MoreMenu.Item.FOOD))
    }

    @Test fun theSheet() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        var picked: MoreMenu.Item? = null
        val plain = shot(MoreMenu.view(a, { picked = it }) {}, "more_menu")
        val t = texts(plain)
        for (i in MoreMenu.Item.entries) assertEquals(i.label, 1, t.count { it == i.label })
        assertFalse("off at first", t.any { it.contains("YOUR FOUR") })
        tile(plain, "Hikes")!!.performClick()
        assertEquals(MoreMenu.Item.HIKES, picked)
        assertTrue("fits a 915 dp screen above the tabs", plain.measuredHeight / 2 < 760)
        MoreMenu.setFourOn(ctx, true)
        val withFour = shot(MoreMenu.view(a, {}) {}, "more_menu_four")
        assertTrue(texts(withFour).any { it.contains("YOUR FOUR") })
        for (i in MoreMenu.Item.entries) assertEquals(i.label, 1, texts(withFour).count { it == i.label })
        assertTrue(withFour.measuredHeight / 2 < 800)
    }
}
