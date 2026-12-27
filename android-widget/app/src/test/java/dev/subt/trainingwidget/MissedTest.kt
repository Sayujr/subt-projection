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
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/** The card for a missed sub-threshold session or long run (invented sessions), and the limits that keep the app from asking the network too often. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class MissedTest {
    @get:org.junit.Rule val stuck = StuckWatch(60)
    private val wed = LocalDate.of(2031, 5, 7)
    private fun run(name: String, day: LocalDate, id: Long?, min: Int, status: WorkoutStatus = WorkoutStatus.PLANNED) =
        Workout(name, "Run", min * 60, 50, 0.0, status, date = day.toString(), plannedLoad = 50, eventId = id, plannedSeconds = if (status == WorkoutStatus.PLANNED) min * 60 else 0)
    private fun kind(w: Workout) = when { w.name.startsWith("S") -> Swaps.Kind.WORKOUT; w.name.startsWith("L") -> Swaps.Kind.LONG; else -> Swaps.Kind.EASY }
    private fun find(l: List<Workout>, gone: Boolean = false) = MissedRules.find(l, wed, gone, ::kind).map { it.w.eventId }

    @Test fun onlyHardAndLongRunsOfTheLastTwoDays() {
        val all = listOf(run("S1", wed.minusDays(1), 1, 60), run("Easy", wed.minusDays(1), 2, 45), run("L1", wed.minusDays(2), 3, 90), run("S2", wed.minusDays(3), 4, 60), run("S3", wed, 5, 60), run("S4", wed.plusDays(1), 6, 60))
        assertEquals(listOf(1L, 3L), find(all))
        assertEquals(listOf(5L, 1L, 3L), find(all, gone = true))
    }

    @Test fun aRunThatReplacedItEndsTheQuestion() {
        val s = run("S1", wed.minusDays(1), 1, 60)
        assertEquals(listOf(1L), find(listOf(s, run("Jog", wed.minusDays(1), null, 30, WorkoutStatus.DONE))))
        assertTrue(find(listOf(s, run("Session", wed.minusDays(1), null, 55, WorkoutStatus.DONE))).isEmpty())
        assertTrue(find(listOf(s, run("S1", wed, null, 60, WorkoutStatus.DONE))).isEmpty())
    }

    @Test fun itGoesToTheFirstDayWithoutAnotherHardSession() {
        val plan = mapOf(wed to listOf(run("S2", wed, 2, 60)), wed.plusDays(1) to listOf(run("L1", wed.plusDays(1), 3, 90)))
        fun day(d: LocalDate) = plan[d].orEmpty()
        assertEquals(wed.plusDays(1), MissedRules.target(Swaps.Kind.WORKOUT, wed, ::day, ::kind))
        assertEquals(wed.plusDays(2), MissedRules.target(Swaps.Kind.LONG, wed, ::day, ::kind))
        assertEquals(3L, MissedRules.clash(day(wed.plusDays(1)), 1)?.eventId)
        assertNull(MissedRules.clash(day(wed), 2))
    }

    private fun texts(v: View, out: MutableList<String> = mutableListOf()): MutableList<String> {
        if (v is TextView) out += v.text.toString()
        if (v is ViewGroup) for (i in 0 until v.childCount) texts(v.getChildAt(i), out)
        return out
    }

    @Test fun theCardAndTheQuestionAfterTheMove() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        Fixture.seed(ctx)
        val today = LocalDate.now()
        Prefs.saveSnapshot(ctx, Fixture.snapshot().copy(week = listOf(run("6'x6 SubT", today.minusDays(1), 9001, 72)), ahead = emptyList()), 400)
        val sp = ctx.getSharedPreferences("training_widget", 0)
        for (k in sp.all.keys.filter { it.startsWith("swap_") || it == "missed_ask" }) sp.edit().remove(k).commit()
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        fun draw(name: String): List<String> {
            val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF0B0E13.toInt()); setPadding(24, 24, 24, 24) }
            Missed.card(a, col) {}
            col.measure(View.MeasureSpec.makeMeasureSpec(824, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED); col.layout(0, 0, 824, col.measuredHeight)
            val b = Bitmap.createBitmap(824, col.measuredHeight.coerceAtLeast(1), Bitmap.Config.ARGB_8888); col.draw(Canvas(b))
            FileOutputStream(File(File(System.getProperty("screens.dir") ?: "build/screens").apply { mkdirs() }, "$name.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            return texts(col)
        }
        val t = draw("missed_card")
        assertTrue("$t", "6'x6 SubT" in t && "Other day" in t && "Skip it" in t && t.any { it.startsWith("MISSED · ") } && t.any { it.startsWith("Move to ") })
        sp.edit().putString("swap_skip_9001", today.minusDays(1).toString()).putString("missed_ask", JSONObject().put("rec", "x").put("movedId", 9001).put("movedName", "6'x6 SubT").put("movedMin", 72)
            .put("movedLoad", 70).put("day", today.toString()).put("id", 9002).put("name", "80m Steady").put("min", 80).put("load", 45).put("long", true).toString()).commit()
        val q = draw("missed_question")
        assertTrue("$q", "And the 80m Steady?" in q && "60m evening" in q && "Keep it" in q && "Undo" in q && "Both today: load 115, about 2h32" in q)
        assertFalse(q.any { it.startsWith("MISSED") })
    }

    @Test fun aHugeLogIsCopiedInPart() {
        val (all, whole) = DebugLogActivity.newest("a\nb", 10)
        assertEquals("a\nb", all); assertTrue(whole)
        val log = (1..100_000).joinToString("\n") { "line $it" }
        val (part, w) = DebugLogActivity.newest(log)
        assertFalse(w); assertTrue(part.length <= DebugLogActivity.COPY_MAX && part.startsWith("line ") && part.endsWith("line 100000"))
    }

    @Test fun refusalsAreNotAskedAgainAtOnce() {
        assertEquals(24 * 60L, RouteApis.orsPauseMin(410)); assertEquals(60L, RouteApis.orsPauseMin(429)); assertEquals(15L, RouteApis.orsPauseMin(503)); assertEquals(0L, RouteApis.orsPauseMin(404))
        assertEquals(listOf(15L, 30L, 60L, 120L, 240L, 360L, 360L), (0..6).map { WatchGoals.retryMin(it) })
    }
}
