package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Send to Hevy: reading a library workout's text into exercises, and matching names to Hevy's exercise templates. Made-up texts, pure. */
class HevySendTest {
    private val circuit = """
        Circuit A · 3 rounds (no rest after the last exercise)
        • Plank 45s
        • Side Plank 30s (each side)
        • Goblet Squat 12 reps
        • Bird Dog 10 reps (5 each side)

        Glute Bridge 15 reps (pause at the top)

        Circuit B · 2 rounds
        • Clam Shells 12 reps
        • Fire Hydrant, slow and controlled
        • Wall sit 1:30

        Cool down
        • Child's pose 1 min
    """.trimIndent()

    @Test fun circuitRoundsBecomeSets() {
        val ex = HevySendText.parse(circuit)
        assertEquals(listOf("Plank", "Side Plank", "Goblet Squat", "Bird Dog", "Glute Bridge", "Clam Shells", "Fire Hydrant", "Wall sit", "Child's pose"), ex.map { it.name })
        val plank = ex[0]
        assertEquals(3, plank.sets); assertEquals(45, plank.seconds); assertNull(plank.reps)
        assertEquals(3, ex[2].sets); assertEquals(12, ex[2].reps); assertNull(ex[2].seconds)
        assertEquals("each side", ex[1].notes)
        assertEquals("5 each side", ex[3].notes)
        // circuit A is one group, B another; the lone glute bridge and the one-exercise cool down are not grouped
        assertEquals(listOf(0, 0, 0, 0), ex.take(4).map { it.group })
        assertNull(ex[4].group)
        assertEquals(listOf(1, 1, 1), ex.subList(5, 8).map { it.group })
        assertNull(ex[8].group)
        assertEquals(1, ex[4].sets); assertEquals(15, ex[4].reps); assertEquals("pause at the top", ex[4].notes)
        assertEquals(2, ex[5].sets)
        assertEquals(90, ex[7].seconds)
        assertEquals(60, ex[8].seconds); assertEquals(1, ex[8].sets)
    }

    @Test fun restInsideCircuitsAndAfterThem() {
        val ex = HevySendText.parse(circuit)
        assertEquals(listOf(0, 0, 0, 0), ex.take(4).map { it.rest })          // "no rest after the last exercise"
        assertEquals(listOf(0, 0, HevySendText.REST_DEFAULT), ex.subList(5, 8).map { it.rest })
        assertEquals(HevySendText.REST_DEFAULT, ex[4].rest)
    }

    @Test fun noNumberKeepsTheTextAsANote() {
        val e = HevySendText.parse("• Fire Hydrant, slow and controlled (band above knees)").single()
        assertEquals("Fire Hydrant", e.name)
        assertEquals(1, e.sets); assertNull(e.reps); assertNull(e.seconds)
        assertEquals("slow and controlled; band above knees", e.notes)
    }

    @Test fun manyWaysOfWritingSetsAndReps() {
        val ex = HevySendText.parse(
            """
            1. Split Squat 3x10
            2. Push-up 3 sets of 12
            3) Dead Bug x8
            - Hollow hold 4 × 20s
            * Good Morning 8
            Farmer carry 2 min
            Superman 3 sets of 30 seconds
            """.trimIndent()
        )
        assertEquals(listOf("Split Squat", "Push-up", "Dead Bug", "Hollow hold", "Good Morning", "Farmer carry", "Superman"), ex.map { it.name })
        assertEquals(3, ex[0].sets); assertEquals(10, ex[0].reps)
        assertEquals(3, ex[1].sets); assertEquals(12, ex[1].reps)
        assertEquals(1, ex[2].sets); assertEquals(8, ex[2].reps)
        assertEquals(4, ex[3].sets); assertEquals(20, ex[3].seconds)
        assertEquals(8, ex[4].reps)
        assertEquals(120, ex[5].seconds)
        assertEquals(3, ex[6].sets); assertEquals(30, ex[6].seconds)
    }

    @Test fun headersWithRoundsWrittenOtherWays() {
        assertEquals(3, HevySendText.headerRounds("3 rounds:"))
        assertEquals(4, HevySendText.headerRounds("Superset B x4"))
        assertEquals(2, HevySendText.headerRounds("Circuit C · 2 rounds (rest 60s between)"))
        assertEquals(1, HevySendText.headerRounds("Warm-up"))
        assertEquals(1, HevySendText.headerRounds("Main block:"))
        assertNull(HevySendText.headerRounds("• Plank 30s"))
        assertNull(HevySendText.headerRounds("Glute Bridge 15 reps"))
        val ex = HevySendText.parse("3 rounds:\n- Squat 10\n- Row 12\nRest 90s\n\nPlank 30s")
        assertEquals(listOf(3, 3, 1), ex.map { it.sets })
        assertEquals(listOf(0, 90, HevySendText.REST_DEFAULT), ex.map { it.rest })
    }

    @Test fun repeatsMultiplyLineSets() {
        val ex = HevySendText.parse("Circuit · 2 rounds\n• Lunge 2x10\n• Plank 30s")
        assertEquals(4, ex[0].sets); assertEquals(10, ex[0].reps)
        assertEquals(2, ex[1].sets)
    }

    @Test fun proseAndEmptyTextAreSkipped() {
        assertTrue(HevySendText.parse(null).isEmpty())
        assertTrue(HevySendText.parse("   ").isEmpty())
        val ex = HevySendText.parse("Do this twice a week on easy run days if you can.\n• Plank 30s\n---")
        assertEquals(listOf("Plank"), ex.map { it.name })
    }

    @Test fun setsTextReads() {
        assertEquals("3 × 45s", HevySendText.Ex("Plank", 3, null, 45, "", null, 60).setsText)
        assertEquals("2 × 1:30", HevySendText.Ex("Wall sit", 2, null, 90, "", null, 60).setsText)
        assertEquals("2 × 10", HevySendText.Ex("Squat", 2, 10, null, "", null, 60).setsText)
        assertEquals("1 × —", HevySendText.Ex("Hydrant", 1, null, null, "", null, 60).setsText)
    }

    @Test fun resultAndErrorTexts() {
        assertEquals("Sent 1 routine to Hevy › Home workouts", HevySendText.resultText(1, "Home workouts"))
        assertEquals("Sent 3 routines to Hevy › Core", HevySendText.resultText(3, "Core"))
        assertEquals("1 new, 2 updated", HevySendText.detailText(1, 2))
        assertEquals("2 updated", HevySendText.detailText(0, 2))
        assertEquals("No network. Try again when you're online.", HevySendText.errorText(java.net.UnknownHostException("api.example")))
        assertEquals("No network. Try again when you're online.", HevySendText.errorText(java.io.IOException("wrapped", java.net.SocketTimeoutException())))
        assertEquals("Hevy didn't accept your API key. Check it in Settings.", HevySendText.errorText(java.io.IOException("Hevy rejected the API key (HTTP 401)")))
        assertEquals("Hevy said no (HTTP 500). Try again later.", HevySendText.errorText(java.io.IOException("Hevy returned HTTP 500")))
        assertEquals("Add your Hevy key first", HevySendText.errorText(IllegalStateException("Add your Hevy key first")))
    }

    // ---------------------------------------------------------------- matcher

    private val tpl = listOf(
        "t1" to "Plank", "t2" to "Side Plank", "t3" to "Split Squat (Dumbbell)", "t4" to "Goblet Squat", "t5" to "Glute Bridge",
        "t6" to "Clamshell", "t7" to "Fire Hydrant", "t8" to "Sit Up", "t9" to "Push Up", "t10" to "Good Morning (Barbell)",
        "t11" to "Bird Dog", "t12" to "Squat (Barbell)", "t13" to "Lunge (Dumbbell)", "t14" to "Walking Lunge", "t15" to "Bicep Curl (Dumbbell)",
        "t16" to "Crunch", "t17" to "Superman",
    )

    @Test fun exactAndReorderedNamesAreSure() {
        fun sure(name: String, id: String) { val m = HevyMatch.best(name, tpl); assertEquals(name, id, m.id); assertTrue(name, m.confident) }
        sure("Plank", "t1")
        sure("side plank", "t2")
        sure("Dumbbell Split Squat", "t3")
        sure("DB split squats", "t3")
        sure("Sit-up", "t8")
        sure("Situps", "t8")
        sure("Push-ups", "t9")
        sure("Glute Bridges", "t5")
        sure("Crunches", "t16")
        sure("Biceps curl dumbbell", "t15")
    }

    @Test fun closeButDifferentIsNotSure() {
        val gm = HevyMatch.best("Good Morning", tpl)
        assertEquals("t10", gm.id); assertFalse(gm.confident)
        val clam = HevyMatch.best("Banded Clam Shells", tpl)
        assertEquals("t6", clam.id); assertFalse(clam.confident)
        val lunge = HevyMatch.best("Lunge", tpl)
        assertFalse(lunge.confident)
        val none = HevyMatch.best("Zzz qqq", listOf("a" to "Bench Press"))
        assertFalse(none.confident)
    }

    @Test fun rememberedChoiceWins() {
        val mem = mapOf(HevyMatch.key("Banded clam shells") to "t6")
        val m = HevyMatch.best("banded Clam Shell", tpl, mem)
        assertEquals("t6", m.id); assertTrue(m.confident); assertTrue(m.remembered)
        // a remembered template that no longer exists falls back to the fuzzy match
        val gone = HevyMatch.best("Plank", tpl, mapOf(HevyMatch.key("Plank") to "deleted"))
        assertEquals("t1", gone.id); assertFalse(gone.remembered)
    }

    @Test fun searchPutsTypedWordsFirst() {
        val r = HevyMatch.search("lunge", "Walking Lunge", tpl)
        assertEquals(listOf("t14", "t13").toSet(), r.take(2).map { it.first }.toSet())
        val guess = HevyMatch.search("", "Walking Lunges", tpl)
        assertEquals("t14", guess.first().first)
    }

    @Test fun scoreIsSymmetricEnoughAndBounded() {
        assertEquals(1.0, HevyMatch.score("Squat (Barbell)", "barbell squat"), 1e-9)
        val s = HevyMatch.score("Goblet squat", "Squat (Barbell)")
        assertTrue(s > 0.0 && s < HevyMatch.SURE)
        assertEquals(0.0, HevyMatch.score("", "Plank"), 1e-9)
    }
}
