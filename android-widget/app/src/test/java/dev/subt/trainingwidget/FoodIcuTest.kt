package dev.subt.trainingwidget

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FoodIcuTest {
    private val food = JSONObject("""
        {"schema":"cadence.nutrition.v1","date":"2026-12-16","tz":"UTC","dayVersion":2,"closedBy":"owner",
         "totals":{"kcal":2499.6,"protein_g":150.04,"carbs_g":300,"fat_g":80.26},
         "entries":[{"id":"a","meal":"lunch","name":"x","kcal":2499.6,"estimate":"guess"}],
         "body":{"weight_kg":80.04}}
    """.trimIndent())

    @Test fun wantsCadenceTotalsWeightAndNote() {
        val w = FoodIcu.wanted(food, null, foodOn = true, weightOn = true)
        assertEquals(2500, w.getInt("kcalConsumed"))
        assertEquals(150.0, w.getDouble("protein"), 0.001)
        assertEquals(80.3, w.getDouble("fatTotal"), 0.001)
        assertEquals(80.0, w.getDouble("weight"), 0.001)
        assertEquals(FoodIcu.NOTE, w.getString("comments"))
        val off = FoodIcu.wanted(food, null, foodOn = false, weightOn = false)
        assertEquals(0, off.length())
    }

    @Test fun emptyFieldsAreWritten() {
        val w = FoodIcu.wanted(food, null, true, true)
        val p = FoodIcu.plan(w, JSONObject("""{"id":"2026-12-16","steps":9000}"""), emptyList())
        assertTrue(p.kept.isEmpty())
        assertEquals(2500, p.write.getInt("kcalConsumed"))
        assertTrue(p.before.isNull("weight"))
    }

    @Test fun anotherSourcesValuesAreKeptAndFlagged() {
        val w = FoodIcu.wanted(food, null, true, true)
        val cur = JSONObject("""{"weight":81.5,"kcalConsumed":1800,"comments":"felt good"}""")
        val p = FoodIcu.plan(w, cur, emptyList())
        assertFalse(p.write.has("weight")); assertFalse(p.write.has("kcalConsumed")); assertFalse(p.write.has("comments"))
        assertEquals(setOf("weight", "kcalConsumed", "comments"), p.kept.keys)
        assertTrue(p.write.has("protein"))
    }

    @Test fun ourOwnEarlierValuesAreReplaced() {
        val w = FoodIcu.wanted(food, null, true, true)
        val cur = JSONObject("""{"weight":79.0,"kcalConsumed":2100,"comments":"${FoodIcu.NOTE}"}""")
        val ours = listOf(JSONObject("""{"weight":79.0,"kcalConsumed":2100,"comments":"${FoodIcu.NOTE}"}"""))
        val p = FoodIcu.plan(w, cur, ours)
        assertTrue(p.kept.isEmpty())
        assertEquals(2500, p.write.getInt("kcalConsumed"))
        assertEquals(2100, p.before.getInt("kcalConsumed"))
        assertFalse(p.write.has("comments"))   // same note already there
    }

    @Test fun ourNoteIsClearedWhenTheDayIsNoLongerAGuess() {
        val sure = JSONObject(food.toString()).put("entries", org.json.JSONArray().put(JSONObject("""{"id":"a","meal":"lunch","name":"x","kcal":2500}""")))
        val w = FoodIcu.wanted(sure, null, true, false)
        val mine = FoodIcu.plan(w, JSONObject("""{"comments":"${FoodIcu.NOTE}"}"""), listOf(JSONObject("""{"comments":"${FoodIcu.NOTE}"}""")))
        assertTrue(mine.write.isNull("comments"))
        val theirs = FoodIcu.plan(w, JSONObject("""{"comments":"felt good"}"""), emptyList())
        assertFalse(theirs.write.has("comments")); assertTrue(theirs.kept.isEmpty())
    }

    @Test fun nothingWhenAlreadyThere() {
        val w = FoodIcu.wanted(food, null, true, true)
        val p = FoodIcu.plan(w, JSONObject(w.toString()).put("weight", 80.02), emptyList())
        assertEquals(0, p.write.length()); assertTrue(p.kept.isEmpty())
    }
}
