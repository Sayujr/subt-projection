package dev.subt.trainingwidget

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FoodDataTest {
    private fun day(ver: Long = 3, closedBy: String = "owner", sent: String = "2026-12-17T10:45:00Z", entries: String = DEFAULT_ENTRIES, tz: String = "America/New_York") = """
        {"schema":"cadence.nutrition.v1","date":"2026-12-16","tz":"$tz","dayVersion":$ver,"sentAt":"$sent",
         "closedBy":"$closedBy","confirmedAt":"2026-12-17T10:43:00Z","estimate":"guess","day_type":"normal",
         "totals":{"kcal":700,"protein_g":20,"sugar_g":5},"totals_partial":["sugar_g"],
         "entries":$entries,
         "energy":{"maintenance_kcal":2500,"target_kcal":2000,"balance_kcal":-300},
         "met":{"kcal":true,"protein_g":false}}
    """.trimIndent()

    companion object {
        const val DEFAULT_ENTRIES = """[
            {"id":"bf05dosa2","meal":"breakfast","time":"08:30","name":"2 dosa","kcal":336,"protein_g":5.2,"estimate":null},
            {"id":"ln1","meal":"lunch","name":"rice & dal","kcal":364,"protein_g":14.8,"sugar_g":null,"estimate":"guess"},
            {"id":"ln1","meal":"lunch","name":"duplicate id dropped","kcal":1},
            {"id":"x y!","meal":"elevenses","name":"odd","kcal":0}
        ]"""
    }

    private fun ok(t: String) = (FoodData.parse(t).single() as FoodData.Parsed.Ok).day

    @Test fun parsesAClosedDay() {
        val d = ok(day())
        assertEquals(LocalDate.of(2026, 12, 16), d.date)
        assertEquals(3L, d.dayVersion)
        assertEquals(3, d.entries.size)
        assertEquals("cadence-2026-12-16-bf05dosa2", d.recordId(d.entries[0]))
        assertEquals(LocalTime.of(8, 30), d.timeOf(d.entries[0]))
        assertEquals("no time: lunch at 13:00", LocalTime.of(13, 0), d.timeOf(d.entries[1]))
        assertEquals("only the guessed food is marked", "2 dosa", d.entries[0].hcName)
        assertEquals("Est: rice & dal", d.entries[1].hcName)
        assertNull("null stays unknown, never 0", d.entries[1].sugar)
        assertEquals("id cleaned, unknown meal → snack", "xy", d.entries[2].id)
        assertEquals("snack", d.entries[2].meal)
        assertEquals("16:00 in the day's own zone", "-05:00", d.startOf(d.entries[2]).offset.toString())
        assertEquals("trip days follow their tz", "-08:00", ok(day(tz = "America/Los_Angeles")).let { it.startOf(it.entries[0]) }.offset.toString())
        assertEquals(setOf("sugar_g"), FoodData.partial(d.raw))
        assertEquals(true, FoodData.met(d.raw, "kcal")); assertEquals(false, FoodData.met(d.raw, "protein_g")); assertNull(FoodData.met(d.raw, "fiber_g"))
    }

    @Test fun rejectsWhatIsNotYours() {
        val r = FoodData.parse(day(closedBy = "coach")).single()
        assertTrue(r is FoodData.Parsed.Rejected)
        assertTrue(FoodData.parse("hello").single() is FoodData.Parsed.Rejected)
        assertTrue(FoodData.parse(day().replace("cadence.nutrition.v1", "other.v1")).single() is FoodData.Parsed.Rejected)
        assertTrue(FoodData.parse(day().replace("\"dayVersion\":3,", "")).single() is FoodData.Parsed.Rejected)
        // a list ("Send all unsent"): each day on its own
        val list = FoodData.parse("[${day()},${day(closedBy = "x")}]")
        assertEquals(2, list.size); assertTrue(list[0] is FoodData.Parsed.Ok); assertTrue(list[1] is FoodData.Parsed.Rejected)
        assertTrue(FoodData.looks(day())); assertFalse(FoodData.looks("Flight to Denver 9:40"))
    }

    @Test fun versionsAndSentAt() {
        val d3 = ok(day())
        val t = Instant.parse("2026-12-17T10:45:00Z")
        assertEquals(FoodData.Action.WRITE_FOOD, FoodData.action(d3, null, null))
        assertEquals("higher replaces, even a jump", FoodData.Action.WRITE_FOOD, FoodData.action(ok(day(ver = 7)), 3, t))
        assertEquals(FoodData.Action.NOTHING, FoodData.action(d3, 3, t))
        assertEquals("an older version never touches the food", FoodData.Action.NOTHING, FoodData.action(ok(day(ver = 2)), 3, t))
        assertEquals("same version, newer figures", FoodData.Action.FIGURES_ONLY, FoodData.action(ok(day(sent = "2026-12-18T09:00:00Z")), 3, t))
        // removed foods: kept ids the new version no longer has
        val kept = listOf("cadence-2026-12-16-bf05dosa2", "cadence-2026-12-16-old", "cadence-2026-12-15-other")
        assertEquals(listOf("cadence-2026-12-16-old"), FoodData.removedIds(d3, kept))
        assertTrue(FoodData.receipt(d3, 3, 1, t).contains("\"written\":3"))
    }

    @Test fun storeKeepsFoodPrevAndFigures() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val date = LocalDate.of(2026, 12, 16)
        assertFalse(FoodStore.ever(ctx))
        val d = ok(day())
        FoodStore.put(ctx, date, FoodStore.Kept(d.raw, null, d.raw, listOf("a"), 1L, waiting = false))
        val k = FoodStore.get(ctx, date)!!
        assertEquals(3L, k.version); assertEquals(Instant.parse("2026-12-17T10:45:00Z"), k.sentAt); assertEquals(listOf("a"), k.ids)
        assertTrue(FoodStore.ever(ctx)); assertEquals(listOf(date), FoodStore.dates(ctx))
        assertEquals(-300.0, FoodData.num(FoodData.obj(FoodStore.figures(ctx, date), "energy"), "balance_kcal")!!, 0.0)
    }
}
