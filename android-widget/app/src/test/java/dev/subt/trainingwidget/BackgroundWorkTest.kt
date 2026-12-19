package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Less repeated background work: the same answers, asked for fewer times. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackgroundWorkTest {
    private fun w(id: String, upd: String) = JSONObject().put("id", id).put("title", "W$id").put("updated_at", upd)
    private fun arr(vararg o: JSONObject) = JSONArray().apply { o.forEach { put(it) } }

    @Test fun hevyFirstPageAgainstCache() {
        val page = arr(*(10 downTo 1).map { w("$it", "t$it") }.toTypedArray())
        val cached = arr(*(10 downTo 1).map { w("$it", "t$it") }.toTypedArray(), w("0", "t0"))
        assertTrue("same top: the cache is kept", HevyParse.sameTop(page, cached))
        // a new workout, an edit or a deletion at the top all change the first page
        assertFalse(HevyParse.sameTop(arr(w("11", "t11"), *(10 downTo 2).map { w("$it", "t$it") }.toTypedArray()), cached))
        assertFalse(HevyParse.sameTop(arr(w("10", "edited"), *(9 downTo 1).map { w("$it", "t$it") }.toTypedArray()), cached))
        assertFalse(HevyParse.sameTop(arr(*(9 downTo 0).map { w("$it", "t$it") }.toTypedArray()), cached))
        // a short page is the whole list: the cache must be exactly that
        assertTrue(HevyParse.sameTop(arr(w("2", "a"), w("1", "b")), arr(w("2", "a"), w("1", "b"))))
        assertFalse(HevyParse.sameTop(arr(w("2", "a")), arr(w("2", "a"), w("1", "b"))))
        assertFalse("nothing cached yet", HevyParse.sameTop(page, JSONArray()))
        assertTrue(HevyParse.sameTop(JSONArray(), JSONArray()))
        // without updated_at the whole workout is compared
        assertFalse(HevyParse.sameTop(arr(JSONObject().put("id", "1").put("title", "A")), arr(JSONObject().put("id", "1").put("title", "B"))))
    }

    private fun snap(rhr: Double): Snapshot {
        val t = LocalDate.now()
        val days = (20 downTo 1).map { Day(t.minusDays(it.toLong()).toString(), 55.0, 57.0, rhr = 50.0) } + Day(t.toString(), 55.0, 51.0, rhr = rhr)
        return Snapshot(1_000L, t.toString(), days, emptyList())
    }

    @Test fun verdictWorkedOutOncePerSnapshot() {
        val a = Verdict.compute(snap(50.0))!!
        // the same snapshot read again (another widget, the notification): the same call, not worked out again
        assertSame(a, Verdict.compute(snap(50.0)))
        // different readings or data: worked out again, as before
        val b = Verdict.compute(snap(50.0), rhrToday = 60.0)!!
        assertNotSame(a, b)
        assertNotSame(b, Verdict.compute(snap(51.0)))
        assertEquals(a.call, Verdict.compute(snap(50.0))!!.call)
    }

    @Test fun formsKeptAsTheyArrive() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val sp = ctx.getSharedPreferences("training_widget", android.content.Context.MODE_PRIVATE)
        sp.edit().clear().commit()
        val old = DayCache.store
        DayCache.store = object : DayStore {
            override fun load(key: String): String? = sp.getString(key, null)
            override fun save(key: String, value: String) { sp.edit().putString(key, value).commit() }
        }
        try {
            Prefs.saveFormCache(ctx, mapOf("2026-01-01" to Triple(50.0, 55.0, -5.0)))
            sp.edit().commit()
            DayCache.addForms(mapOf("2026-01-02" to Triple(51.0, 54.0, -3.0)))
            val m = Prefs.formCache(ctx)
            assertEquals(Triple(50.0, 55.0, -5.0), m["2026-01-01"])
            assertEquals(Triple(51.0, 54.0, -3.0), m["2026-01-02"])
        } finally { DayCache.store = old }
    }
}
