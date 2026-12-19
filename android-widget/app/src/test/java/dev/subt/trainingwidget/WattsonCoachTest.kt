package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** Wattson's coach voice: the trigger rules, talk levels, the queue and the phrase picker (pure; plain JUnit). */
class WattsonCoachTest {
    private val subtSteps = listOf(
        WStep(0, WStepKind.WARMUP, 600, null, 150.0, 190.0),
        WStep(1, WStepKind.WORK, 480, null, 225.0, 250.0),
        WStep(2, WStepKind.REST, 120, null, null, 180.0),
        WStep(3, WStepKind.WORK, 480, null, 225.0, 250.0),
        WStep(4, WStepKind.REST, 120, null, null, 180.0),
        WStep(5, WStepKind.WORK, 480, null, 225.0, 250.0),
        WStep(6, WStepKind.COOLDOWN, 600, null, 150.0, 190.0),
    )
    private val subt = WPlan(1L, "3×8 SubT", "2026-12-19", WRunType.SUBT, subtSteps, 270.0)
    private val easy = WPlan(2L, "Easy 60", "2026-12-19", WRunType.EASY, listOf(WStep(0, WStepKind.WORK, 3600, null, 160.0, 190.0)), 270.0)

    private fun start(plan: WPlan, talk: WTalk = WTalk.CHATTY, dewF: Double? = null) =
        WattsonStart(plan, "run", mapOf(plan.type to talk), null, null, false, "book", null, dewF, 135, 135, 172)

    /** Drives the brain second by second and "speaks" every line it hands out at once. */
    inner class Sim(val plan: WPlan, talk: WTalk = WTalk.CHATTY, dewF: Double? = null, muted: Set<String> = emptySet()) {
        val brain = WattsonBrain(start(plan, talk, dewF), WattsonPhrases(Random(7)), muted)
        var now = 10_000L
        var total = 0
        /** (run second, step second, line) of everything said. */
        val said = ArrayList<Triple<Int, Int, WattsonBrain.Line>>()

        fun step(i: Int, secs: Int = plan.steps[i].seconds, events: List<WEvent> = listOf(WEvent.StepStart(i)),
                 power: (Int) -> Double? = { 238.0 }, hr: (Int) -> Int? = { 150 }, cad: (Int) -> Double? = { 180.0 },
                 band: (Int) -> Int? = { 0 }, dfa: (Int) -> Double? = { null }, extraAt: Map<Int, List<WEvent>> = emptyMap()) {
            for (t in 0 until secs) {
                val ev = (if (t == 0) events else emptyList()) + extraAt[t].orEmpty()
                val sample = WSample(now * 1000, total, power(t), cad(t), 3.5, null, null, hr(t), dfaA1 = dfa(t))
                val snap = WattsonSnapshot(true, "run", plan, i, t, plan.steps[i].seconds - t, false, total, sample, band(t), null, null, false, "connected", "connected")
                brain.observe(snap, ev, now)
                brain.next(now)?.let { brain.spoken(it, now); said += Triple(total, t, it.line) }
                now++; total++
            }
        }

        fun kinds() = said.map { it.third.kind }
        fun of(k: WKind) = said.filter { it.third.kind == k }
    }

    // ------------------------------------------------------------------ step events

    @Test fun repStartSaysTheBandInWords() {
        val s = Sim(subt)
        s.step(0, 10); s.step(1, 5)
        val rep = s.of(WKind.REP_START).single().third.text
        assertTrue(rep, rep.contains("wo twenty-five") && rep.contains("two fifty") && rep.contains("1"))
        assertTrue(s.kinds().contains(WKind.WARMUP_START))
    }

    @Test fun lastRepIsNamedLast() {
        val s = Sim(subt)
        s.step(5, 5)
        assertEquals(1, s.of(WKind.REP_START_LAST).size)
    }

    @Test fun recapAfterEveryWorkRepAndBestRep() {
        val s = Sim(subt)
        s.step(1, band = { if (it in 100..250) -1 else 0 }, power = { if (it in 100..250) 215.0 else 238.0 })
        s.step(2)
        s.step(3)
        s.step(4, 10)
        val recaps = s.of(WKind.RECAP).map { it.third.text }
        assertEquals(2, recaps.size)
        assertTrue(recaps[0], recaps[0].startsWith("Rep 1") || recaps[0].contains("rep 1"))
        assertTrue(recaps[1], recaps[1].contains("all in band"))
        assertTrue(recaps[1], WattsonPhrases.TABLE.getValue(WKind.RECAP_BEST).any { recaps[1].contains(it) })
    }

    @Test fun anAutoJumpIsAnnouncedOnceWithoutASecondRepStart() {
        val s = Sim(subt)
        s.step(0, 100)
        s.step(1, 10, events = listOf(WEvent.Jumped(WJump(0, 1, 100, "Power has been in the rep band for 20 s", true))))
        val j = s.of(WKind.JUMP_AUTO).single().third.text
        assertTrue(j, j.contains("rep 1") || j.contains("Rep 1"))
        assertTrue(s.of(WKind.REP_START).isEmpty())
    }

    // ------------------------------------------------------------------ band corrections

    @Test fun underTheBandIsCorrectedAfter15sButNeverInTheFirstMinute() {
        val s = Sim(subt)
        s.step(1, 200, band = { if (it < 120) -1 else 0 }, power = { if (it < 120) 218.0 else 238.0 })
        val under = s.of(WKind.UNDER)
        assertEquals(1, under.size)
        assertEquals(60, under[0].second)
        assertTrue(under[0].third.text, under[0].third.text.contains("two eighteen"))
        // back in band praise after the correction
        val back = s.of(WKind.BACK_IN).single()
        assertTrue(back.second in 124..150)
    }

    @Test fun overTheBandAfter10s() {
        val s = Sim(subt)
        s.step(1, 200, band = { if (it in 90..130) 1 else 0 }, power = { if (it in 90..130) 262.0 else 238.0 })
        val over = s.of(WKind.OVER).single()
        assertEquals(99, over.second)
    }

    @Test fun quietSkipsBandCorrectionsButKeepsRepStartAndRecap() {
        val s = Sim(subt, WTalk.QUIET)
        s.step(1, band = { if (it in 70..200) -1 else 0 })
        s.step(2, 5)
        assertTrue(s.of(WKind.UNDER).isEmpty())
        assertEquals(1, s.of(WKind.REP_START).size)
        assertEquals(1, s.of(WKind.RECAP).size)
        assertTrue(s.of(WKind.REST_START).isEmpty())
    }

    @Test fun aLineThatMustWaitForTheGapIsDroppedAfter20s() {
        // Normal: 45 s between lines. Under at 60 s is said; over at 80 s waits, and is dropped at 100 s before the gap ends at 105 s.
        val s = Sim(subt, WTalk.NORMAL)
        s.step(1, 200, band = { when (it) { in 0..69 -> -1; in 70..95 -> 1; else -> 0 } })
        assertEquals(1, s.of(WKind.UNDER).size)
        assertTrue(s.of(WKind.OVER).isEmpty())
        // back in band (queued at 100 s) is said once the gap allows, within its 20 s
        val back = s.of(WKind.BACK_IN).single()
        assertTrue("${back.second}", back.second >= 60 + 45)
    }

    @Test fun mutedBandCorrectionsAreNeverSaid() {
        val s = Sim(subt, muted = setOf("band"))
        s.step(1, 200, band = { if (it < 120) -1 else 0 })
        assertTrue(s.of(WKind.UNDER).isEmpty())
    }

    // ------------------------------------------------------------------ safety

    @Test fun subtHeartRateCapAfter30s() {
        val s = Sim(subt)
        s.step(1, 200, hr = { if (it >= 100) 175 else 160 })
        val cap = s.of(WKind.HR_CAP).single()
        assertEquals(129, cap.second)
        assertEquals(1, cap.third.prio)
        assertTrue(cap.third.text.contains("175") && cap.third.text.contains("172"))
    }

    @Test fun easyHeartRateCapAfter60sEvenWhenQuiet() {
        val s = Sim(easy, WTalk.QUIET)
        s.step(0, 400, hr = { if (it >= 200) 140 else 130 })
        assertEquals(259, s.of(WKind.HR_CAP).single().second)
    }

    @Test fun alphaOneOnlyAfterMinute3OfLongReps() {
        val s = Sim(subt)
        s.step(1, 300, dfa = { 0.4 })
        val d = s.of(WKind.DFA_LOW).single()
        assertEquals(209, d.second) // counted from 180 s, held 30 s
        val short = WPlan(3L, "6×3", "2026-12-19", WRunType.SUBT, listOf(WStep(0, WStepKind.WORK, 180, null, 240.0, 260.0)), 270.0)
        val s2 = Sim(short)
        s2.step(0, 180, dfa = { 0.3 })
        assertTrue(s2.of(WKind.DFA_LOW).isEmpty())
    }

    // ------------------------------------------------------------------ cadence

    @Test fun cadenceNudgeUnder174AtMostEvery5Minutes() {
        val s = Sim(easy)
        s.step(0, 800, cad = { 172.0 }, hr = { 130 })
        val n = s.of(WKind.CAD_NUDGE).map { it.second }
        assertEquals(listOf(119, 419, 719), n)
        assertTrue(s.of(WKind.CAD_WARN).isEmpty())
    }

    @Test fun cadenceWarningUnder170RepeatsEvery2MinutesAndIsKeptWhenQuiet() {
        val s = Sim(subt, WTalk.QUIET)
        s.step(1, 400, cad = { 168.0 })
        // due at 89 s; Quiet keeps 90 s after the rep start line, so the first one is said at 90 s
        assertEquals(listOf(90, 209, 329), s.of(WKind.CAD_WARN).map { it.second })
        assertTrue(s.of(WKind.CAD_WARN)[0].third.text.contains("168"))
        assertTrue(s.of(WKind.CAD_NUDGE).isEmpty())
    }

    @Test fun noCadenceLinesInRestOrWarmup() {
        val s = Sim(subt)
        s.step(0, 400, cad = { 160.0 })
        s.step(2, cad = { 150.0 })
        assertTrue(s.of(WKind.CAD_NUDGE).isEmpty() && s.of(WKind.CAD_WARN).isEmpty())
    }

    // ------------------------------------------------------------------ drift and heat

    @Test fun heartRateUpOnRep1AtTheSameWattsIsANote() {
        val s = Sim(subt)
        s.step(1, hr = { 150 })
        s.step(2)
        s.step(3, 200, hr = { 157 })
        val n = s.of(WKind.HR_UP_NOTE).single()
        assertTrue(n.third.text, n.third.text.contains("7"))
    }

    @Test fun heatAllowanceIsTakenOffAndAnnouncedOnce() {
        val s = Sim(subt, dewF = 66.0)
        assertEquals(4, s.brain.heatBpm)
        assertEquals(3.0, s.brain.heatPct, 0.0)
        s.step(1, hr = { 150 })
        s.step(2)
        s.step(3, 200, hr = { 157 }) // +7, minus 4 for the heat: under the note line
        assertTrue(s.of(WKind.HR_UP_NOTE).isEmpty())
        assertEquals(1, s.of(WKind.HEAT).size)
        assertEquals(2, Sim(subt, dewF = 62.0).brain.heatBpm)
        assertEquals(0, Sim(subt, dewF = 55.0).brain.heatBpm)
    }

    @Test fun quietSavesFatigueNotesForTheRecap() {
        val s = Sim(subt, WTalk.QUIET)
        s.step(1, hr = { 150 })
        s.step(2)
        s.step(3, hr = { 157 })
        s.step(4, 5)
        assertTrue(s.of(WKind.HR_UP_NOTE).isEmpty())
        val recap = s.of(WKind.RECAP).last().third.text
        assertTrue(recap, recap.contains("Heart rate up 7"))
    }

    @Test fun easyRunDriftNoteAndTurnBack() {
        val s = Sim(easy)
        // HR:power steady for 25 min, then 7 % higher
        s.step(0, 3000, hr = { if (it < 1500) 125 else 134 }, power = { 175.0 })
        val drift = s.of(WKind.RUN_DRIFT_NOTE)
        assertEquals(1, drift.size)
        assertEquals(1800, s.of(WKind.TURN_BACK).single().first)
    }

    // ------------------------------------------------------------------ queue rules

    @Test fun sameKindNotWithin3Minutes() {
        val s = Sim(easy)
        s.step(0, 600, band = { if ((it / 40) % 2 == 0) 0 else -1 }, power = { 175.0 }, hr = { 130 })
        val under = s.of(WKind.UNDER).map { it.first }
        assertTrue(under.isNotEmpty())
        under.zipWithNext().forEach { (a, b) -> assertTrue("$a $b", b - a >= 180) }
    }

    @Test fun talkLevels() {
        val b = WattsonBrain(start(subt))
        assertTrue(b.allowed(WKind.HR_CAP, 1, WTalk.QUIET))
        assertTrue(b.allowed(WKind.REP_START, 2, WTalk.QUIET))
        assertTrue(b.allowed(WKind.CAD_WARN, 4, WTalk.QUIET))
        assertFalse(b.allowed(WKind.CAD_NUDGE, 4, WTalk.QUIET))
        assertFalse(b.allowed(WKind.HALFWAY, 2, WTalk.QUIET))
        assertTrue(b.allowed(WKind.HALFWAY, 2, WTalk.NORMAL))
        assertTrue(b.allowed(WKind.UNDER, 3, WTalk.NORMAL))
        assertFalse(b.allowed(WKind.FORM_GCT, 5, WTalk.NORMAL))
        assertFalse(b.allowed(WKind.STEADY, 6, WTalk.NORMAL))
        assertTrue(b.allowed(WKind.FORM_GCT, 5, WTalk.CHATTY))
        b.quieter(); assertEquals(WTalk.NORMAL, b.talk)
        b.quieter(); assertEquals(WTalk.QUIET, b.talk)
    }

    @Test fun formChangeAgainstRep1FromTheChestSensor() {
        val plan = subt
        val b = WattsonBrain(start(plan), WattsonPhrases(Random(1)))
        var now = 0L; var total = 0
        val said = ArrayList<WattsonBrain.Line>()
        fun run(i: Int, gct: Double) {
            for (t in 0 until plan.steps[i].seconds) {
                val smp = WSample(0, total, 238.0, 180.0, 3.5, null, null, 150, gctMsChest = gct)
                b.observe(WattsonSnapshot(true, "run", plan, i, t, plan.steps[i].seconds - t, false, total, smp, 0, null, null, false, "c", "c"),
                    if (t == 0) listOf(WEvent.StepStart(i)) else emptyList(), now)
                b.next(now)?.let { b.spoken(it, now); said += it.line }
                now++; total++
            }
        }
        run(1, 230.0); run(2, 240.0); run(3, 244.0)
        val f = said.single { it.kind == WKind.FORM_GCT }
        assertTrue(f.text, f.text.contains("14"))
    }

    // ------------------------------------------------------------------ phrases and words

    @Test fun wattsAsWords() {
        assertEquals("two thirty-four", WattsonWords.watts(234))
        assertEquals("two oh five", WattsonWords.watts(205))
        assertEquals("two hundred", WattsonWords.watts(200))
        assertEquals("one ninety", WattsonWords.watts(190))
        assertEquals("three ten", WattsonWords.watts(310))
        assertEquals("ninety-nine", WattsonWords.watts(99))
        assertEquals("two eighteen", WattsonWords.watts(217.6))
    }

    @Test fun durationsAsWords() {
        assertEquals("thirty seconds", WattsonWords.duration(30))
        assertEquals("a minute", WattsonWords.duration(60))
        assertEquals("ninety seconds", WattsonWords.duration(90))
        assertEquals("two minutes", WattsonWords.duration(120))
        assertEquals("eight minutes", WattsonWords.duration(480))
        assertEquals("four and a half minutes", WattsonWords.duration(270))
        assertEquals("an hour and ten minutes", WattsonWords.duration(4200))
    }

    @Test fun everyKindHas6To10Variants() {
        for (k in WKind.values()) {
            val n = WattsonPhrases.TABLE[k]?.size
            assertNotNull("$k has no lines", n)
            assertTrue("$k has $n", n!! in 6..10)
        }
    }

    @Test fun neverOneOfTheLast3() {
        val p = WattsonPhrases(Random(3))
        val picks = (0 until 200).map { p.pickIndex(WKind.SECS30) }
        picks.windowed(4).forEach { w -> assertFalse("$w", w.last() in w.dropLast(1)) }
    }

    @Test fun placeholdersAreAllFilled() {
        val p = WattsonPhrases(Random(5))
        val vars = mapOf("n" to "2", "lo" to "two twenty-five", "hi" to "two fifty", "w" to "two thirty-four", "hr" to "158", "cad" to "177", "cap" to "172",
            "dfa" to "0.45", "ceil" to "0.50", "d" to "5", "pct" to "6", "dur" to "two minutes", "step" to "rep 3", "name" to "Stryd", "reps" to "4",
            "band" to ", all in band", "dew" to "66", "bpm" to "4", "min" to "twenty")
        for (k in WKind.values()) repeat(12) {
            val line = p.say(k, vars)
            assertFalse("$k: $line", line.contains("{"))
        }
    }

    @Test fun approvedLinesArePresent() {
        val all = WattsonPhrases.TABLE.values.flatten()
        listOf("Rep {n}. {lo} to {hi}. Let it build, don't chase it.", "Low in the band, {w}. A touch more.", "That's it, {w}, right in.",
            "Halfway. Heart rate {hr}, cadence {cad}.", "Heart rate's up {d} at the same watts. Hold here.", "Ground time up {d} since rep 1. Quick contact.",
            "Cadence {cad}, quick light feet.", "Cadence {cad}, that's too low, shorten your stride.", "Thirty seconds, stay smooth.",
            "Heart rate dropped {d} in a minute. Good recovery.", "Halfway, turn back.", "Fuel time.", "Over {hi}, ease off.",
            "Drift {pct} percent at the same watts. Ease a touch.").forEach { assertTrue(it, it in all) }
    }

    @Test fun voiceCommands() {
        assertEquals(WattsonCommands.Cmd.QUIETER, WattsonCommands.parse("quieter"))
        assertEquals(WattsonCommands.Cmd.QUIETER, WattsonCommands.parse("Too much, quiet down"))
        assertEquals(WattsonCommands.Cmd.POWER, WattsonCommands.parse("what's my power"))
        assertEquals(WattsonCommands.Cmd.HR, WattsonCommands.parse("What's my heart rate?"))
        assertEquals(WattsonCommands.Cmd.NEXT, WattsonCommands.parse("next step"))
        assertEquals(WattsonCommands.Cmd.REPS_LEFT, WattsonCommands.parse("how many reps left"))
        assertEquals(WattsonCommands.Cmd.UNDO, WattsonCommands.parse("undo"))
        assertNull(WattsonCommands.parse("nice weather today"))
        assertNull(WattsonCommands.parse(""))
    }
}
