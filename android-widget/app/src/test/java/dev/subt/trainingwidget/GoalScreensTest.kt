package dev.subt.trainingwidget

import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.Assert.*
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

/** The Goal page, the "Towards sub-3" card and the three notices, from invented numbers (screenshots in build/screens). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class GoalScreensTest {
    @get:org.junit.Rule val stuck = StuckWatch(150)
    private lateinit var ctx: Context
    private val outDir = File(System.getProperty("screens.dir") ?: "build/screens").apply { mkdirs() }
    private val today: LocalDate = LocalDate.now()

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext(); WorkManagerTestInitHelper.initializeTestWorkManager(ctx); Fixture.seed(ctx)
        shadowOf(ctx as android.app.Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val acts = ArrayList<RunStore.Act>(); val laps = HashMap<String, RunStore.Laps>(); val reps = ArrayList<SubtRep>()
        fun run(id: String, k: Long, name: String, mi: Double, min: Int, cp: Double, l: List<SubtTarget.Lap> = emptyList(), sub: SubtTarget.Score? = null) {
            val d = today.minusDays(k).toString(); acts += RunStore.Act(id, d, "Run", name, mi * Fmt.M_PER_MI, min * 60, 60, 20.0, cp, null, null, 3, false, 180.0, 165.0, "${d}T07:00:00"); laps[id] = RunStore.Laps(l, sub, 1L) }
        for (k in 200L downTo 0L) { val cp = if (k > 75) 290.0 - (k - 75) / 12 else 290.0
            when { k % 50 == 20L -> run("t$k", k, "5K time trial", 3.11, 24, cp, listOf(SubtTarget.Lap(1400 + k.toInt() / 2, 5000.0 / (1400 + k / 2.0), 290.0, 175.0, "WORK")))
                k % 7 == 0L -> { val id = if (k == 0L) "i999" else "s$k"; val p = 4.72 + k * 0.0011
                    run(id, k, "6'x5 SubT", 7.0, 62, cp, sub = SubtTarget.Score(30.0, 5, true, true, 250.0, 260.0, 255.0)); repeat(5) { reps += SubtRep(id, today.minusDays(k).toString(), "6'x5 SubT", it, 360, p, 158.0 + k * 0.02, 166.0, cp * 0.9) } }
                k % 2 == 0L -> run("e$k", k, "Easy", 6.0, 58, cp) } }
        RunStore.saveActs(ctx, acts); RunStore.saveLaps(ctx, laps); Prefs.saveSubtReps(ctx, reps); Prefs.setGoalWeight(ctx, 70.0)
    }

    private fun <T : View> all(v: View, c: Class<T>, out: MutableList<T> = mutableListOf()): MutableList<T> { if (c.isInstance(v)) out += c.cast(v)!!; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), c, out); return out }
    private fun texts(a: Activity) = all(a.window.decorView, TextView::class.java).map { it.text.toString() }
    private fun settle() = repeat(3) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(60) }
    private fun save(name: String, a: Activity) {
        val child = all(a.window.decorView, ScrollView::class.java).first().getChildAt(0); val w = child.width.takeIf { it > 0 } ?: 824
        child.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)); child.layout(0, 0, w, child.measuredHeight)
        val b = Bitmap.createBitmap(w, child.measuredHeight.coerceIn(1, 16000), Bitmap.Config.ARGB_8888); Canvas(b).let { it.drawColor(0xFF0F1218.toInt()); child.draw(it) }; FileOutputStream(File(outDir, "$name.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun goal(): Activity = Robolectric.buildActivity(MainActivity::class.java, Notifier.target(ctx, GoalNotify.TAB)).setup().also { settle() }.get()

    @Test fun theGoalPageShowsRatesCpWorkAndRaces() {
        val a = goal(); save("goal_page", a); val t = texts(a)
        for (h in listOf("SUB-3 MARATHON", "YOUR RATE AGAINST THE RATE YOU NEED", "CP TOWARDS SUB-3", "THE WORK · WEEKLY AVERAGE", "SAME FITNESS, OTHER RACES")) assertTrue("$h in $t", h in t)
        assertTrue("both dates $t", t.count { it.contains("goal date: ") } == 2); assertTrue("$t", t.any { it.startsWith("Likely ") || it.startsWith("Your SubT is there") })
        val adj = all(a.window.decorView, TextView::class.java).filter { it.text.toString() == "Adjusted to my bests" }
        assertTrue("adjusted times stay folded $t", t.any { it.contains("▾") } && adj.none { v -> generateSequence(v as View) { it.parent as? View }.all { it.visibility == View.VISIBLE } })
    }

    @Test fun theWorkoutPageShowsWhereTheRunStands() {
        WorkoutDetail.save(ctx, "i999", Fixture.workoutRaw())
        val a = Robolectric.buildActivity(WorkoutActivity::class.java, Intent(ctx, WorkoutActivity::class.java).putExtra(WorkoutActivity.EXTRA_ID, "i999")).setup().also { settle() }.get()
        val t = texts(a); assertTrue("$t", "TOWARDS SUB-3" in t && t.any { it.endsWith(" line") } && "4 WKS BEFORE" in t); save("goal_workout", a)
    }

    @Test fun theLineStaysUntilTheDateChanges() {
        val g = GoalData.of(ctx)!!; val kept = Prefs.goalLine(ctx, 0); assertEquals(today.minusDays(28), g.lines[0].from)
        GoalData.of(ctx, today.plusDays(9)); assertEquals(kept, Prefs.goalLine(ctx, 0))
        Prefs.setMarathonDate(ctx, today.plusDays(400).toString()); GoalData.of(ctx); assertNotEquals(kept, Prefs.goalLine(ctx, 0))
    }

    @Test fun eachNoticeComesOnce() {
        val nm = ctx.getSystemService(NotificationManager::class.java); fun n(id: Int) = shadowOf(nm).getNotification(id)
        val m = GoalNotify.monthText(GoalData.of(ctx)!!); assertTrue(m.first, m.first.startsWith("Sub-3 check: ")); assertTrue(m.second, "CP stalled since" in m.second)
        val line = GoalNotify.lineForRunDone(ctx); assertTrue("$line", line!!.startsWith("SubT done: ")); assertNull("told once", GoalNotify.lineForRunDone(ctx))
        GoalNotify.check(ctx); assertNull("already in the run-done notice", n(GoalNotify.SUBT_ID))
        Prefs.setLastNotified(ctx, "goal_subt", ""); GoalNotify.check(ctx); assertEquals("i999", Prefs.lastNotified(ctx, "goal_subt"))
    }
}
