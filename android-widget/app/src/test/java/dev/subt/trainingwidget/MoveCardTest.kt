package dev.subt.trainingwidget

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate
import java.time.ZoneId

/** The travel day's run windows card: two invented towns, the drive, trying another leaving time, and the one changed line of the note. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class MoveCardTest {
    private val zone = ZoneId.of("UTC")
    private val day = LocalDate.of(2031, 1, 14)
    private val s = RwSettings(auto = false, summerFrom = 300, summerTo = 1380, winterFrom = 300, winterTo = 1380, heatBlocks = false)
    private fun t(h: Int, m: Int = 0) = day.atStartOfDay(zone).toEpochSecond() + h * 3600L + m * 60L

    private fun plan(type: Weather.RunType, wet: IntRange, temp: Double, now: Long?): Weather.DayPlan {
        val hours = (0..23).map { h -> Weather.Combined(t(h), temp + h / 4.0, temp + h / 4.0, 5.0, if (h in wet) 95.0 else 30.0, 0.0, if (h in wet) 2.0 else 0.0, if (h in wet) 90.0 else 5.0, 6.0, 9.0, null, false) }
        val run = Weather.PlannedRun("Run", 60, type, planned = true)
        return Weather.plan(day, hours, emptyList(), listOf(Weather.Sun(day, t(7), t(17))), run, s, now, zone)
    }

    private fun card(now: Long? = null, type: Weather.RunType = Weather.RunType.EASY, kind: Travel.Kind = Travel.Kind.ROAD, arrive: String? = null,
                     destWet: IntRange = 16..21, drive: Int = 120): MoveCard {
        val trip = Travel.Trip(listOf(
            Travel.Stop(day.minusDays(2), day.minusDays(1), "Town A, ST", Travel.Kind.HOTEL, lat = 1.0, lon = 1.0, zone = "UTC"),
            Travel.Stop(day, day, "Town B, ST", kind, "17:00", arrive, lat = 2.0, lon = 1.0, zone = "UTC"),
        ), "note", "")
        return MoveCard(day, trip, zone, drive, true, true, plan(type, 20..23, 10.0, now), plan(type, destWet, 6.0, now), s, s, now)
    }

    // ---------------------------------------------------------------- the two towns and the drive

    @Test fun theDriveCountsAndTheWindowsAreEachTownsOwn() {
        val c = card()
        val v = c.plan
        assertEquals(17 * 60, v.departMin); assertEquals(19 * 60, v.arriveMin)
        assertTrue(v.origin.windows.isNotEmpty() && v.origin.windows.all { it.end <= t(17) })
        assertTrue(v.dest.windows.all { it.start >= t(19) })
        assertEquals("Town A until 17:00", c.placeLine(v))
        val then = c.thenLine(v)!!
        assertEquals("Then Town B from about 19:00: rain until 22:00, no dry window", then.text)
        assertFalse(then.good)
    }

    @Test fun leavingEarlierShowsTheNextTownsWindow() {
        val c = card()
        val v = c.at(11 * 60 + 30)
        assertEquals("If you leave Town A at 11:30 · plan 17:00", c.placeLine(v))
        assertEquals(13 * 60 + 30, v.arriveMin)
        assertTrue(v.origin.windows.all { it.end <= t(11, 30) })
        val then = c.thenLine(v)!!
        assertTrue(then.text, then.good && then.text.startsWith("Then Town B from about 13:30: 13:30–") && then.text.endsWith("rain 16:00–22:00"))
        assertEquals(17 * 60, c.planMin)
    }

    @Test fun aNotedArrivalMovesWithTheLeavingTimeAndAFlightCannotMove() {
        val c = card(arrive = "20:00")
        assertEquals(20 * 60, c.plan.arriveMin)
        assertEquals(17 * 60, c.at(14 * 60).arriveMin)
        assertTrue(c.thenLine(c.plan)!!.text.startsWith("Then Town B from 20:00"))
        val f = card(kind = Travel.Kind.FLIGHT)
        assertFalse(f.movable)
        assertNull(f.thenLine(f.plan))
        assertTrue(c.movable)
    }

    @Test fun onTheDayOnlyTimesAheadCanBeTriedAndAfterwardsItIsTheNextTown() {
        val c = card(now = t(13, 5))
        assertEquals(13 * 60 + 15, c.snap(8 * 60f))
        assertEquals(14 * 60 + 30, c.snap(14 * 60f + 33f))
        val gone = card(now = t(21), destWet = 0..23)
        assertTrue(gone.plan.left); assertFalse(gone.movable)
        assertEquals("Town B · left Town A 17:00", gone.placeLine(gone.plan))
        assertNull(gone.thenLine(gone.plan))
        assertEquals("An easy run is fine to drop on a trip", gone.nothingLeft(gone.plan))
        val subt = card(now = t(21), type = Weather.RunType.SUBT, destWet = 0..23)
        assertEquals("Or run it tomorrow instead", subt.nothingLeft(subt.plan))
    }

    // ---------------------------------------------------------------- the note

    @Test fun onlyTheLeavingTimeOfThatLineChanges() {
        val note = "2031-01-12..2031-01-13 Town A, ST hotel @ 1 depart 09:00 Example Rd\n2031-01-14 road Town B, ST depart 17:00 @ 2 Example Rd\n\n2031-01-14 Town B, ST hotel\n2031-01-15 road Town C, ST depart 12:00\n# Avoid the harbour"
        val e = MoveNote.leaveAt(note, day, "Town B, ST", 17 * 60, 11 * 60 + 30)!!
        assertEquals("2031-01-14 road Town B, ST depart 11:30 @ 2 Example Rd", e.newLine)
        assertEquals(note.replace("Town B, ST depart 17:00", "Town B, ST depart 11:30"), e.text)
        // back again gives the same note, letter for letter
        assertEquals(note, MoveNote.leaveAt(e.text, day, "Town B, ST", 11 * 60 + 30, 17 * 60)!!.text)
    }

    @Test fun aMissingTimeIsAddedAnArrivalMovesAndAnUnclearNoteIsLeftAlone() {
        assertEquals("2031-01-14 road Town B, ST depart 10:00 @ 2 Example Rd", MoveNote.leaveAt("2031-01-14 road Town B, ST @ 2 Example Rd", day, "Town B, ST", 720, 600)!!.newLine)
        assertEquals("2031-01-14 road Town B, ST depart 10:00 arrive 12:15", MoveNote.leaveAt("2031-01-14 road Town B, ST depart 17:00 arrive 19:15", day, "Town B, ST", 1020, 600)!!.newLine)
        assertNull(MoveNote.leaveAt("2031-01-14 Town B, ST hotel", day, "Town B, ST", 1020, 600))
        assertNull(MoveNote.leaveAt("2031-01-14 road Town B, ST\n2031-01-14 road Town B, ST depart 09:00", day, "Town B, ST", 1020, 600))
    }

    // ---------------------------------------------------------------- the card on screen

    private fun texts(v: View, out: MutableList<String> = mutableListOf()): MutableList<String> {
        if (v is TextView && v.visibility == View.VISIBLE) out += v.text.toString()
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }
    private fun chart(v: View): MoveChartView? = if (v is MoveChartView) v else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { chart(g.getChildAt(it)) } }

    private fun layout(col: View) {
        val w = (380 * col.resources.displayMetrics.density).toInt()
        col.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        col.layout(0, 0, w, col.measuredHeight)
    }
    private fun save(col: View, name: String) {
        val dir = File(System.getProperty("screens.dir") ?: "build/screens").apply { mkdirs() }
        val bmp = Bitmap.createBitmap(col.width, col.height, Bitmap.Config.ARGB_8888)
        Canvas(bmp).also { it.drawColor(0xFF181C26.toInt()); col.draw(it) }
        FileOutputStream(File(dir, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun build(c: MoveCard): LinearLayout {
        val act = Robolectric.buildActivity(Activity::class.java).create().get()
        val col = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(28, 28, 28, 28) }
        MoveCardUi(act, c, null, { l, p -> l.addView(TextView(act).apply { text = RwText.headline(p, zone, c.nowSec).text; textSize = 19f; setTextColor(-1) }) }) {}.add(col)
        layout(col)
        return col
    }
    private fun touch(v: View, action: Int, x: Float, y: Float) = MotionEvent.obtain(0, 0, action, x, y, 0).let { e -> v.dispatchTouchEvent(e).also { e.recycle() } }

    @Test fun draggingTheLineShowsAnotherTimeAndOnlyOffersToSave() {
        val c = card()
        MoveCardUi.keep(c, null)
        val col = build(c)
        save(col, "move_card_plan")
        assertTrue(texts(col).toString(), texts(col).none { it.startsWith("Save ") } && "Town A until 17:00" in texts(col))
        val v = chart(col)!!
        val d = v.resources.displayMetrics.density
        val g = { h: Float -> 8f * d + (h - 5f) / 18f * (v.width - 16f * d) }
        assertTrue(touch(v, MotionEvent.ACTION_DOWN, g(17f), 12f * d))
        touch(v, MotionEvent.ACTION_MOVE, g(14f), 12f * d)
        touch(v, MotionEvent.ACTION_MOVE, g(11.5f), 12f * d)
        assertEquals(11 * 60 + 30, v.shown())
        touch(v, MotionEvent.ACTION_UP, g(11.5f), 12f * d)
        layout(col); save(col, "move_card_dragged")
        val t = texts(col)
        assertTrue(t.toString(), "If you leave Town A at 11:30 · plan 17:00" in t && "Back to 17:00" in t && "Save 11:30 to trip note" in t)
        assertEquals(11 * 60 + 30, MoveCardUi.tried(c)!!)
        // elsewhere on the chart the hours are still read, and the line stays
        touch(v, MotionEvent.ACTION_DOWN, g(20f), 45f * d); touch(v, MotionEvent.ACTION_MOVE, g(21f), 45f * d); touch(v, MotionEvent.ACTION_CANCEL, g(21f), 45f * d)
        assertEquals(11 * 60 + 30, v.shown())
        MoveCardUi.keep(c, null)
        assertNull(MoveCardUi.tried(c))
    }

    @Test fun afterLeavingTheCardIsTheNextTowns() {
        val c = card(now = t(18, 30), destWet = 16..23)
        val col = build(c)
        save(col, "move_card_left")
        assertTrue(texts(col).toString(), "Town B · left Town A 17:00" in texts(col) && texts(col).none { it.startsWith("Then ") })
        assertNotNull(chart(col))
    }
}
