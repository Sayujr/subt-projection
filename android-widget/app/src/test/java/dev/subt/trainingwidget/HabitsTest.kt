package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** Daily habits: the list, the morning card's rules, the day shift and the averages (invented answers and values). */
class HabitsTest {
    private val H = Habits
    private val today: LocalDate = LocalDate.of(2030, 3, 20)
    private val yesterday = today.minusDays(1)

    private fun at(h: Int, m: Int = 0): LocalDateTime = today.atTime(h, m)

    private fun with(vararg ids: String, on: Boolean = true): Habits.State = ids.fold(Habits.State(on = on)) { s, id -> H.pick(s, id).state!! }

    // ---------------------------------------------------------------- the card

    @Test fun offByDefaultMeansNoCard() {
        assertFalse(Habits.State().on)
        assertFalse(H.cardShows(Habits.State(), at(8), false))
        assertFalse("a list, but the switch is off", H.cardShows(with("alcohol", on = false), at(8), false))
        assertFalse("on, but nothing picked", H.cardShows(Habits.State(on = true), at(8), false))
        assertTrue("nothing is on the list until you pick it", H.active(Habits.State(on = true)).isEmpty())
    }

    @Test fun onlyInTheMorning() {
        val s = with("alcohol")
        assertFalse(H.cardShows(s, at(5, 59), false))
        assertTrue(H.cardShows(s, at(6), false))
        assertTrue(H.cardShows(s, at(11, 59), false))
        assertFalse(H.cardShows(s, at(12), false))
        assertFalse(H.cardShows(s, at(23, 30), false))
        assertFalse(H.cardShows(s, at(0, 30), false))
    }

    @Test fun answeredGoesAndUnansweredIsNeverNo() {
        val s = with("alcohol", "late")
        val a = H.setDay(s, yesterday, mapOf("alcohol" to true))
        assertFalse(H.cardShows(a, at(8), false))
        assertFalse("answered from the card", H.cardShows(s, at(8), true))
        assertTrue("an older day answered doesn't count for yesterday", H.cardShows(H.setDay(s, today.minusDays(2), H.none(H.active(s))), at(8), false))
        assertEquals("the other one is left out", mapOf("alcohol" to true), H.answers(a, yesterday))
        assertEquals(0, H.compare(H.active(a).first { it.id == "late" }, a, emptyMap(), today).no)
        assertEquals(mapOf("alcohol" to false, "late" to false), H.none(H.active(s)))
        assertTrue("cleared: not answered again", H.setDay(a, yesterday, emptyMap()).days.isEmpty())
    }

    @Test fun dayText() {
        val act = H.active(with("alcohol", "late", "caffeine"))
        assertEquals("Not answered", H.dayText(act, emptyMap()))
        assertEquals("None of these", H.dayText(act, H.none(act)))
        assertEquals("Caffeine after 14:00, Late meal", H.dayText(act, mapOf("late" to true, "alcohol" to false, "caffeine" to true)))
        assertEquals("Late meal · 2 left out", H.dayText(act, mapOf("late" to true)))
        assertEquals("No to 2 · 1 left out", H.dayText(act, mapOf("late" to false, "alcohol" to false)))
    }

    @Test fun lastSevenDaysCanBeEdited() {
        val d = H.editable(today)
        assertEquals(7, d.size); assertEquals(yesterday, d.first()); assertEquals(today.minusDays(7), d.last())
    }

    // ---------------------------------------------------------------- the list

    @Test fun upToFive() {
        var s = with("caffeine", "alcohol", "late", "screens")
        s = H.add(s, "  Long   nap ", 100).state!!
        assertEquals("Long nap", H.active(s).last().name)
        assertEquals(5, H.active(s).size)
        assertEquals(H.FULL, H.add(s, "Sauna", 101).error)
        assertNull(H.add(s, "Sauna", 101).state)
        val four = H.remove(s, "late", false)
        assertNotNull(H.add(four, "Sauna", 101).state)
        assertEquals(H.FULL, H.pick(H.add(four, "Sauna", 101).state!!, "late").error)
    }

    @Test fun namesAreShortAndNotTwice() {
        val s = with("alcohol")
        assertNotNull(H.add(s, "   ", 1).error)
        assertNotNull(H.add(s, "ALCOHOL", 1).error)
        assertEquals("a ready-made one typed by hand is that one", listOf("alcohol", "late"), H.active(H.add(s, "late meal", 1).state!!).map { it.id })
        assertEquals(H.MAX_NAME, H.active(H.add(s, "x".repeat(80), 1).state!!).last().name.length)
        assertNotNull(H.rename(s, "alcohol", "Late meal").error)
        assertNotNull(H.rename(s, "alcohol", " ").error)
    }

    @Test fun renameKeepsAnswers() {
        val s = H.setDay(with("alcohol"), yesterday, mapOf("alcohol" to true))
        val r = H.rename(s, "alcohol", "Wine").state!!
        assertEquals("Wine", H.active(r).single().name)
        assertEquals(s.days, r.days)
        assertEquals("Wine", H.dayText(H.active(r), H.answers(r, yesterday)))
    }

    @Test fun removeKeepsAnswersUnlessYouDeleteThem() {
        val s = H.setDay(with("alcohol", "late"), yesterday, mapOf("alcohol" to true, "late" to false))
        val kept = H.remove(s, "alcohol", false)
        assertEquals(listOf("late"), H.active(kept).map { it.id })
        assertEquals(s.days, kept.days)
        assertEquals("saving the day again leaves a removed habit's answer", mapOf("alcohol" to true, "late" to true), H.setDay(kept, yesterday, mapOf("late" to true)).days[yesterday])
        assertEquals("picked again: the old answers count", mapOf("alcohol" to true, "late" to false), H.answers(H.pick(kept, "alcohol").state!!, yesterday))
        val gone = H.remove(s, "alcohol", true)
        assertEquals(mapOf(yesterday to mapOf("late" to false)), gone.days)
        assertTrue("a day with nothing left is unanswered", H.remove(gone, "late", true).days.isEmpty())
        // your own habit without answers leaves nothing behind
        val own = H.add(s, "Sauna", 5).state!!
        assertEquals(s.habits, H.remove(own, "c5", false).habits)
    }

    @Test fun undoPutsBackTheHabitAndItsAnswers() {
        val s = H.setDay(with("alcohol", "late"), yesterday, mapOf("alcohol" to true, "late" to false))
        for (delete in listOf(true, false)) assertEquals(s, H.undoRemove(H.remove(s, "alcohol", delete), s, "alcohol"))
        // something answered in between stays
        val later = H.setDay(H.remove(s, "alcohol", true), today.minusDays(2), mapOf("late" to true))
        val back = H.undoRemove(later, s, "alcohol")
        assertEquals(mapOf("late" to true), back.days[today.minusDays(2)])
        assertEquals(true, back.days[yesterday]!!["alcohol"])
    }

    // ---------------------------------------------------------------- the numbers

    private val habit = Habits.Habit("late", "Late meal", true)

    /** Answers for the days before [today]: true, false or null (skipped), yesterday first. */
    private fun answered(a: List<Boolean?>) = Habits.State(true, listOf(habit),
        a.mapIndexedNotNull { i, v -> v?.let { today.minusDays(i + 1L) to mapOf("late" to it) } }.toMap())

    @Test fun aDayGoesWithTheNextDaysValues() {
        val nights = mapOf(yesterday to Habits.Night(1.0, 1.0, 1.0), today to Habits.Night(25200.0, 60.0, 50.0))
        assertEquals(60.0, H.nightAfter(nights, yesterday)!!.hrv!!, 0.0)
        assertNull(H.nightAfter(nights, today))
        // five yes days, HRV 50 on the next day; five no days, 70
        val s = answered(List(10) { it < 5 })
        val n = (0..10).associate { today.minusDays(it.toLong()) to Habits.Night(hrv = if (it < 5) 50.0 + it % 2 else 70.0 + it % 2) }
        val r = H.compare(habit, s, n, today)
        val hrv = r.rows.first { it.measure == Habits.Measure.HRV }
        assertEquals(50.4, hrv.yes!!, 1e-9)
        assertEquals(70.6, hrv.no!!, 1e-9)
    }

    @Test fun onlyTheLast90Days() {
        fun one(back: Long) = Habits.State(true, listOf(habit), mapOf(today.minusDays(back) to mapOf("late" to true)))
        assertEquals(1, H.compare(habit, one(90), emptyMap(), today).yes)
        assertEquals(0, H.compare(habit, one(91), emptyMap(), today).yes)
        assertEquals("today isn't over", 0, H.compare(habit, one(0), emptyMap(), today).yes)
    }

    private fun nights(n: Int = 40, f: (Int) -> Habits.Night?) = (0 until n).mapNotNull { i -> f(i)?.let { today.minusDays(i.toLong()) to it } }.toMap()

    @Test fun needsFiveOfEach() {
        val full = nights { Habits.Night(25000.0 + it, 60.0 + it % 3, 50.0) }
        fun few(yes: Int, no: Int) = H.compare(habit, answered(List(yes) { true } + List(no) { false }), full, today).let { H.tooFew(it) }
        assertEquals("Too few yes days yet (needs 5)", few(4, 20))
        assertEquals("Too few no days yet (needs 5)", few(20, 4))
        assertEquals("Too few yes and no days yet (needs 5 of each)", few(1, 2))
        assertNull(few(5, 5))
        val r = H.compare(habit, answered(List(18) { true } + List(3) { null } + List(12) { false }), full, today)
        assertEquals("skipped days aren't counted", "18 yes · 12 no", H.countText(r))
        // answers without any values the next day
        assertEquals("Too few yes days with data yet (needs 5)",
            H.tooFew(H.compare(habit, answered(List(6) { true } + List(6) { false }), full.filterKeys { it.isBefore(today.minusDays(3)) }, today)))
    }

    @Test fun averagesLeaveOutMissingValues() {
        val s = answered(List(12) { it < 6 })
        val n = nights { i -> Habits.Night(
            sleepSecs = if (i == 0) 15 * 3600.0 else 7 * 3600.0,               // a tracking error is left out
            hrv = if (i == 1) null else 60.0,
            rhr = if (i < 3) 50.0 else null) }                                  // too few resting HR values on both sides
        val r = H.compare(habit, s, n, today).rows.associateBy { it.measure }
        assertEquals(7 * 3600.0, r[Habits.Measure.SLEEP]!!.yes!!, 0.0)
        assertEquals(60.0, r[Habits.Measure.HRV]!!.yes!!, 0.0)
        assertNull(r[Habits.Measure.RHR]!!.yes); assertNull(r[Habits.Measure.RHR]!!.no)
        assertEquals(Habits.Tone.NEUTRAL, r[Habits.Measure.RHR]!!.tone)
    }

    @Test fun colourOnlyWhenClearlyBeyondTheSpread() {
        val no = listOf(58.0, 62.0, 60.0, 64.0, 56.0, 60.0)                     // variance 8, average 60
        fun yes(by: Double) = no.map { it + by }
        // standard error of the difference: sqrt(8/6 + 8/6) = 1.63
        assertEquals(Habits.Tone.NEUTRAL, H.tone(Habits.Measure.HRV, yes(-3.2), no))
        assertEquals(Habits.Tone.WORSE, H.tone(Habits.Measure.HRV, yes(-3.4), no))
        assertEquals(Habits.Tone.MUCH_WORSE, H.tone(Habits.Measure.HRV, yes(-5.0), no))
        assertEquals(Habits.Tone.BETTER, H.tone(Habits.Measure.HRV, yes(5.0), no))
        assertEquals("a higher resting HR is worse", Habits.Tone.MUCH_WORSE, H.tone(Habits.Measure.RHR, yes(5.0), no))
        assertEquals(Habits.Tone.BETTER, H.tone(Habits.Measure.RHR, yes(-5.0), no))
        assertEquals("the same number on screen", Habits.Tone.NEUTRAL, H.tone(Habits.Measure.HRV, List(5) { 60.2 }, List(5) { 59.8 }))
        assertEquals(Habits.Tone.NEUTRAL, H.tone(Habits.Measure.HRV, no, no))
    }

    @Test fun texts() {
        assertEquals("6h40", Habits.Measure.SLEEP.text(6 * 3600 + 40 * 60.0))
        assertEquals("7h05", Habits.Measure.SLEEP.text(7 * 3600 + 5 * 60 + 10.0))
        assertEquals("8h00", Habits.Measure.SLEEP.text(7 * 3600 + 59 * 60 + 45.0))
        assertEquals("58", Habits.Measure.HRV.text(57.6))
    }

    // ---------------------------------------------------------------- storage text, Today order, backup

    @Test fun roundTrip() {
        val l = listOf(Habits.Habit("alcohol", "Wine | beer; 50% = \"é\"", true), Habits.Habit("c123", "Nap", false))
        assertEquals(l, H.decodeList(H.encodeList(l)))
        val d = mapOf("alcohol" to true, "c123" to false)
        assertEquals(d, H.decodeDay(H.encodeDay(d)))
        assertEquals(emptyList<Habits.Habit>(), H.decodeList(null))
        assertEquals(emptyList<Habits.Habit>(), H.decodeList("junk\n|1|x\na|1|"))
        assertEquals(mapOf("late" to true), H.decodeDay("late=1;x;alcohol=yes;=1"))
        val seven = List(7) { Habits.Habit("c$it", "Habit $it", true) }
        assertEquals("never more than five on the list", 5, H.decodeList(H.encodeList(seven)).count { it.active })
    }

    @Test fun placeOnToday() {
        assertTrue("habits" in HomeOrder.CARDS)
        assertEquals("habits", HomeOrder.DEFAULT[HomeOrder.DEFAULT.indexOf("verdict") + 1])
        assertEquals(HomeOrder.CARDS.keys, HomeOrder.DEFAULT.toSet())
    }

    @Test fun backedUp() {
        val s = BackupStores.store("habits")!!
        for (k in listOf("on", "list", "a_2030-03-19")) assertEquals(k, BackupStores.Keep.ADD, s.keep(k))
    }
}
