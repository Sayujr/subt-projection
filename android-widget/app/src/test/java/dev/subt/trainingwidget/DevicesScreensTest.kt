package dev.subt.trainingwidget

import android.app.Notification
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
import java.time.LocalDateTime

/** Devices, race prices, and notices on the phone: stacking, clearing, every new button. All numbers and names are invented. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class DevicesScreensTest {
    @get:org.junit.Rule val stuck = StuckWatch(150)
    private lateinit var ctx: Context
    private val outDir = File(System.getProperty("screens.dir") ?: "build/screens").apply { mkdirs() }
    private val today: LocalDate = LocalDate.now()
    private val nm get() = ctx.getSystemService(NotificationManager::class.java)

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext(); WorkManagerTestInitHelper.initializeTestWorkManager(ctx); Fixture.seed(ctx); GymFixture.seed(ctx)
        shadowOf(ctx as android.app.Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        for (p in listOf("notice_state", "notify_log", "notify_queue", "race_prices", "devices")) ctx.getSharedPreferences(p, Context.MODE_PRIVATE).edit().clear().commit()
        nm.cancelAll(); QuietHours.set(0, 0)
        val now = System.currentTimeMillis() / 1000; val d = 86400L
        val lv = listOf(92 to 87, 79 to 74, 66 to 61, 53 to 48, 40 to 35, 98 to 93, 85 to 80, 72 to 67, 59 to 54, 46 to 41, 33 to 28)
        DeviceData.save(ctx, lv.mapIndexed { i, (a, b) -> val s = now - (lv.size - 1 - i) * d - 3 * 3600; val x = i % 3 == 2
            Battery.Run("r$i", s, s + 3600, a, b, if (x) "777" else "111", if (x) 90 - i * 4 else 100, if (x) 20 else 100, if (x) 20 else 100, false) }, emptySet())
        DeviceData.addStryd(ctx, 64)
    }

    private fun <T : View> all(v: View, c: Class<T>, out: MutableList<T> = mutableListOf()): MutableList<T> { if (c.isInstance(v)) out += c.cast(v)!!; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), c, out); return out }
    private fun texts(a: android.app.Activity) = all(a.window.decorView, TextView::class.java).map { it.text.toString() }
    private fun settle() = repeat(3) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(60) }
    private fun save(name: String, a: android.app.Activity) {
        val child = all(a.window.decorView, ScrollView::class.java).first().getChildAt(0); val w = child.width.takeIf { it > 0 } ?: 824
        child.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)); child.layout(0, 0, w, child.measuredHeight)
        val b = Bitmap.createBitmap(w, child.measuredHeight.coerceIn(1, 16000), Bitmap.Config.ARGB_8888); Canvas(b).let { it.drawColor(0xFF0F1218.toInt()); child.draw(it) }; FileOutputStream(File(outDir, "$name.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun tap(a: android.app.Activity, t: String) { all(a.window.decorView, TextView::class.java).first { it.text.toString().startsWith(t, true) }.let { v -> generateSequence<View>(v) { it.parent as? View }.first { it.hasOnClickListeners() }.performClick() }; settle() }

    @Test fun devicesPages() {
        for ((p, n) in listOf("" to "devices", "watch" to "devices_watch", "straps" to "devices_straps")) {
            val a = Robolectric.buildActivity(DevicesActivity::class.java, Intent(ctx, DevicesActivity::class.java).putExtra("page", p)).setup().get(); settle(); save(n, a)
            val t = texts(a); assertTrue("$p: $t", t.any { it.contains(if (p == "straps") "777" else "27%") })
        }
    }

    /** What is stored comes back the same. */
    @Test fun storedAndReadBack() {
        val runs = DeviceData.runs(ctx); val rb = Battery.fromJson(Battery.toJson(runs)); assertEquals(runs.size, rb.size); assertEquals(Battery.toJson(runs), Battery.toJson(rb))
        val w = listOf(RacePrice.of(race(7, "Sample City Half", 120, 80.0, 92.0), 5), RacePrice.Watch("a", "B", null, "https://example.com", label = "Half", seen = listOf(RacePrice.Seen(today, 70.0, before = true), RacePrice.Seen(today, 75.0))))
        val wb = RacePrice.fromJson(RacePrice.toJson(w)); assertEquals(2, wb.size); assertEquals(RacePrice.toJson(w), RacePrice.toJson(wb)); assertTrue(wb[1].seen[0].before); assertEquals(5L, wb[0].readAt)
        val l = listOf(NotifyLog.Note(1, 25, "A", "x", null, until = 9, goneAt = 5, why = "the window is over"), NotifyLog.Note(2, 8, "B", "y", null)); assertEquals(l, NotifyLog.fromJson(NotifyLog.toJson(l)))
        val k = listOf(NoticeState.Kept(200, "T", "X", 5, 6, "o"), NoticeState.Kept(8, "T", "", 0, 0, null)); assertEquals(k, NoticeState.fromJson(NoticeState.toJson(k)))
    }

    private fun race(id: Long, name: String, in1: Long, vararg v: Double): RaceFind.Found {
        val now = LocalDateTime.now(); val n = v.size; val l = v.mapIndexed { i, x -> RaceFind.Period(now.minusDays(90L - i * 60), now.minusDays(90L - (i + 1) * 60), x, 6.0) }
        return RaceFind.Found(id, id, name, "Half Marathon", today.plusDays(in1), 480, 21097.5, "1 Main St", "Sampletown", "IL", "60601", "https://runsignup.com/Race/IL/Sampletown/Sample$id", false, l,
            v.mapIndexed { i, x -> RaceFind.Period(now.minusDays(455L - i * 60), now.minusDays(455L - (i + 1) * 60), x - 5, 6.0) })
    }

    @Test fun racePrices() {
        val ms = System.currentTimeMillis()
        PriceWatch.add(ctx, RacePrice.of(race(7, "Sample City Half", 120, 80.0, 92.0, 104.0, 118.0), ms))
        PriceWatch.add(ctx, RacePrice.Watch("pg1", "Prairie Ten", today.plusDays(200), "https://example.com/register", label = "10 mile", seen = listOf(RacePrice.Seen(today.minusDays(40), 60.0), RacePrice.Seen(today.minusDays(6), 70.0)), readAt = ms, triedAt = ms))
        PlannerStore.saveText(ctx, "findZip", "60601"); PriceWatch.keepNear(ctx, "60601", listOf(race(8, "Lakefront Half", 90, 70.0, 85.0, 99.0), race(9, "Harvest Half", 150, 60.0, 66.0, 75.0)))
        val a = Robolectric.buildActivity(RacesActivity::class.java, Intent(ctx, RacesActivity::class.java)).setup().get(); settle(); save("races_prices", a)
        val t = texts(a); assertTrue("$t", t.any { it == "Sample City Half" } && t.any { it.startsWith("up from $60") } && t.any { it == "Lakefront Half" })
        tap(a, "Sample City Half"); save("races_prices_open", a); assertTrue("${texts(a)}", texts(a).any { it == "Check now" })
        val b = Robolectric.buildActivity(RaceInfoActivity::class.java, Intent(ctx, RaceInfoActivity::class.java).putExtra("found", race(7, "Sample City Half", 120, 80.0, 92.0, 104.0, 118.0).toJson())).setup().get(); settle(); save("race_cost", b)
        assertTrue("${texts(b)}", texts(b).any { it == "Went up since sign-up opened" } && texts(b).any { it == "Same day last year" })
    }

    // ---------------------------------------------------------------- notices

    private fun shown() = nm.activeNotifications.associate { it.id to it.notification }
    private fun post(id: Int, title: String, undo: String? = null) = Notifier.show(ctx, "", id, title, "words", "HOME", undo?.let { IcuUndo.action(ctx, it) })
    private fun press(id: Int, label: String) { val act = shown().getValue(id).actions.first { it.title == label }.actionIntent; act.send(); settle() }
    private fun swipe(id: Int) { val n = shown().getValue(id); nm.cancel(id); n.deleteIntent.send(); settle() }

    @Test fun fourOrMoreStack() {
        post(69, "intervals.icu updated"); post(20, "Tomorrow"); post(1, "Go"); post(62, "Gym before it closes")
        assertNull("three and an urgent one: no stack", shown()[NoticeOrder.NOW_ID]); assertTrue(shown().values.none { it.group == NoticeOrder.NOW })
        post(200, "Charge your watch")
        val s = shown(); assertEquals(setOf(69, 20, 1, 200, NoticeOrder.NOW_ID), s.filterValues { it.group == NoticeOrder.NOW }.keys); assertTrue("gym closing on its own", s.getValue(62).group != NoticeOrder.NOW)
        assertEquals("what is for today names the stack", "Charge your watch", s.getValue(NoticeOrder.NOW_ID).extras.getString(Notification.EXTRA_TITLE)); assertEquals("buttons are kept", "Later", s.getValue(200).actions[0].title)
        post(125, "Last week's food"); assertNull(shown()[NoticeOrder.LATER_ID]); post(193, "Shoe miles"); assertEquals("2 more to read", shown().getValue(NoticeOrder.LATER_ID).extras.getString(Notification.EXTRA_TITLE)); post(40, "Update"); assertEquals("tt_40", shown().getValue(40).group)
        for (i in listOf(69, 20, 1, 200)) { nm.cancel(i) }; NoticeOrder.fold(ctx); assertNull("an empty stack goes", shown()[NoticeOrder.NOW_ID]); assertNotNull(shown()[62])
    }

    @Test fun clearedWithAReason() {
        post(25, "67 min left"); post(8, "Today: Easy"); post(69, "intervals.icu updated")
        NoticeOrder.over(shown().keys, NoticeOrder.Facts(runDone = true)).forEach { (i, w) -> NoticeOrder.clear(ctx, i, w) }
        assertEquals(setOf(69), shown().keys); assertEquals(listOf("the run is done", "the run is done"), NotifyLog.cleared(NotifyLog.all(ctx), today).map { it.why })
        post(200, "Charge your watch"); press(200, "Not today"); post(200, "Charge your watch"); assertFalse("hidden till tomorrow", 200 in shown())
        NoticeState.swiped(ctx, "x"); repeat(5) { post(125, "Last week's food"); swipe(125) }
        assertEquals(setOf("food_week"), NoticeState.open(ctx)); assertNotNull("asked once as a notice", shown()[NoticeOrder.ASK_ID])
        val a = Robolectric.buildActivity(NoticesActivity::class.java).setup().get(); settle(); save("notices_closed", a); assertTrue("${texts(a)}", texts(a).any { it == "Cleared today · 3 ›" })
        tap(a, "Cleared today"); save("notices_cleared", a); assertTrue("${texts(a)}", texts(a).any { it.endsWith("the run is done") }); assertEquals("only in the cleared part", 1, texts(a).count { it == "67 min left" })
        press(NoticeOrder.ASK_ID, "Once a week"); assertTrue(NoticeState.open(ctx).isEmpty() && NotifySettings.weekly(ctx, "food_week")); assertNull(shown()[NoticeOrder.ASK_ID]); post(125, "Last week's food"); assertFalse("once a week", 125 in shown())
    }

    @Test fun laterUndoAndOpening() {
        if (NoticeOrder.laterAt(LocalDateTime.now()) != null) {
            post(61, "Gym today"); press(61, "Later"); assertFalse(61 in shown()); assertEquals(listOf(61), NoticeState.kept(ctx).map { it.id })
            NoticeState.keep(ctx, NoticeState.kept(ctx)[0].copy(at = 1)); NoticeOrder.release(ctx); assertEquals("Gym today", shown().getValue(61).extras.getString(Notification.EXTRA_TITLE)); assertEquals(listOf("Later", "Not today"), shown().getValue(61).actions.map { it.title })
        }
        post(69, "intervals.icu updated", "fix:none"); post(67, "Gym moved", "fix:other"); NoticeOrder.undone(ctx, "fix:none"); assertFalse(69 in shown()); assertTrue("another one's Undo stays", 67 in shown())
        NoticeState.swiped(ctx, "gym_roll"); NoticeState.swiped(ctx, "gym_roll"); Robolectric.buildActivity(NoticesActivity::class.java, Intent(ctx, NoticesActivity::class.java).putExtra(NoticeOrder.EXTRA, 67)).setup(); settle()
        repeat(4) { assertFalse("opening it starts the count again", NoticeState.swiped(ctx, "gym_roll")) }; assertTrue(NoticeState.swiped(ctx, "gym_roll"))
        NotifySettings.setOn(ctx, NotifySettings.cat("icu_changes"), false); post(69, "intervals.icu updated"); assertFalse("switched off", 69 in shown())
    }

    @Test fun heldDuringARun() {
        val live = Notification.Builder(ctx, NotifyChannels.WATTSON_LIVE).setSmallIcon(R.drawable.ic_notify).setContentTitle("Wattson").setOngoing(true).build()
        Notifier.ensureChannels(ctx); nm.notify(WattsonService.NOTE_ID, live)
        post(193, "Shoe miles"); post(62, "Gym before it closes"); post(IcuUndo.RESULT_ID, "Undo")
        assertEquals("urgent ones and answers come at once", setOf(WattsonService.NOTE_ID, 62, IcuUndo.RESULT_ID), shown().keys)
        NoticeOrder.release(ctx); assertFalse("still running", 193 in shown()); nm.cancel(WattsonService.NOTE_ID); NoticeOrder.release(ctx); assertTrue(193 in shown()); assertTrue(NoticeState.kept(ctx).isEmpty())
    }

    @Test fun settingsThreeChoices() {
        val a = Robolectric.buildActivity(SetupActivity::class.java).create().get(); settle()
        fun seg(k: String, t: String) = all(a.window.decorView, TextView::class.java).first { it.contentDescription == "${NotifySettings.cat(k).label}: $t" }
        val box = a.findViewById<View>(R.id.notify_rows); val w = (392 * ctx.resources.displayMetrics.density).toInt(); box.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)); box.layout(0, 0, w, box.measuredHeight)
        val b = Bitmap.createBitmap(w, box.measuredHeight.coerceIn(1, 16000), Bitmap.Config.ARGB_8888); Canvas(b).let { it.drawColor(0xFF0F1218.toInt()); box.draw(it) }; FileOutputStream(File(outDir, "settings_choices.png")).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue(seg("gym_last", "On its own").isSelected); assertTrue(seg("food_week", "In the stack").isSelected)
        seg("food_week", "Off").performClick(); assertFalse(NotifySettings.ownOn(ctx, NotifySettings.cat("food_week"))); seg("food_week", "On its own").performClick(); assertTrue(NotifySettings.ownOn(ctx, NotifySettings.cat("food_week"))); assertFalse(NotifySettings.stacked(ctx, "food_week"))
        seg("rw_today", "Off").performClick(); assertFalse(NotifySettings.ownOn(ctx, NotifySettings.cat("rw_today")))
    }
}
