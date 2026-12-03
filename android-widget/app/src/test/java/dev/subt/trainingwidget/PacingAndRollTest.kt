package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.time.DayOfWeek
import java.time.LocalDate

/** Pure rules (no Android): intervals.icu pacing and 429 retry, missed gym sessions rolling forward, the 6-month lift mix. */
class PacingAndRollTest {
    // ================================================================ HTTP 429: Retry-After, backoff, throttle, retry

    @Test fun retryAfterParsing() {
        assertEquals(3000L, Pacing.parseRetryAfter("3"))
        assertEquals(1500L, Pacing.parseRetryAfter(" 1.5 "))
        assertEquals(0L, Pacing.parseRetryAfter("0"))
        assertNull(Pacing.parseRetryAfter(null)); assertNull(Pacing.parseRetryAfter("")); assertNull(Pacing.parseRetryAfter("soon")); assertNull(Pacing.parseRetryAfter("-4"))
        // an HTTP date is read relative to now; a date in the past means no wait
        val now = java.time.ZonedDateTime.parse("2026-12-03T10:00:00Z").toInstant().toEpochMilli()
        assertEquals(30_000L, Pacing.parseRetryAfter("Thu, 03 Dec 2026 10:00:30 GMT", now))
        assertEquals(0L, Pacing.parseRetryAfter("Thu, 03 Dec 2026 09:00:00 GMT", now))
    }

    @Test fun backoffDoublesHonoursRetryAfterAndIsCapped() {
        assertEquals(listOf(1000L, 2000L, 4000L, 8000L), (1..4).map { Pacing.backoffMs(it, null) })
        assertEquals("Retry-After longer than the backoff wins", 7000L, Pacing.backoffMs(1, 7000))
        assertEquals("backoff longer than Retry-After wins", 4000L, Pacing.backoffMs(3, 1000))
        assertEquals("capped at a minute", 60_000L, Pacing.backoffMs(2, 600_000))
        assertEquals(60_000L, Pacing.backoffMs(30, null))
    }

    @Test fun throttleSpacesRequestsAtMostTwoPerSecond() {
        var clock = 10_000L
        val slept = ArrayList<Long>()
        val t = Pacing.Throttle(500, now = { clock }, sleep = { slept += it; clock += it })
        val starts = ArrayList<Long>()
        repeat(6) { t.acquire(); starts += clock }
        for ((a, b) in starts.zipWithNext()) assertTrue("gap ${b - a}", b - a >= 500)
        assertEquals("6 requests take 2.5 s: at most 2 per second", 2500L, starts.last() - starts.first())
        assertEquals(0L, 0L.coerceAtLeast(starts.first() - 10_000L))
        // after a quiet spell the next request goes at once
        clock += 5_000; slept.clear()
        t.acquire(); assertTrue(slept.isEmpty())
    }

    @Test fun throttleHoldOffDelaysEveryone() {
        var clock = 0L
        val slept = ArrayList<Long>()
        val t = Pacing.Throttle(500, now = { clock }, sleep = { slept += it; clock += it })
        t.acquire()
        t.holdOff(4000)
        assertEquals(4000L, t.acquire())
    }

    @Test fun retryWaitsRetryAfterThenSucceeds() {
        val waits = ArrayList<Long>(); val told = ArrayList<Pair<Int, Long>>()
        var calls = 0
        val r = Pacing.withRetry(sleep = { waits += it }, onWait = { n, ms -> told += n to ms }) {
            calls++
            if (calls < 3) throw TooManyRequests(if (calls == 1) 5000L else null)
            "ok"
        }
        assertEquals("ok", r); assertEquals(3, calls)
        assertEquals("first wait is Retry-After (5 s), second the backoff (2 s)", listOf(5000L, 2000L), waits)
        assertEquals(listOf(1 to 5000L, 2 to 2000L), told)
    }

    @Test fun retryGivesUpAfterFiveTriesAndSaysSo() {
        var calls = 0; val waits = ArrayList<Long>()
        try {
            Pacing.withRetry(sleep = { waits += it }) { calls++; throw TooManyRequests(null) }
            fail("should throw")
        } catch (e: RateLimitException) {
            assertEquals(5, e.tries); assertEquals(5, calls)
            assertEquals("no wait after the last try", listOf(1000L, 2000L, 4000L, 8000L), waits)
            assertTrue(e.message!!.contains("429"))
        }
    }

    @Test fun otherErrorsAreNotRetried() {
        var calls = 0
        try { Pacing.withRetry(sleep = { fail("no wait") }) { calls++; throw IOException("HTTP 500") }; fail() } catch (e: IOException) { assertEquals(1, calls) }
    }

    @Test fun bulkRunKeepsWhatWasAppliedAndReportsHonestly() {
        val done = ArrayList<Int>()
        val p = Pacing.applyAll(listOf(1, 2, 3, 4, 5)) { if (it == 4) throw RateLimitException(5, 15_000) else done += it }
        assertEquals(listOf(1, 2, 3), done)
        assertEquals(3, p.done); assertEquals(2, p.left); assertFalse(p.complete)
        assertTrue(p.text(), p.text().startsWith("Applied 3 of 5; 2 left"))
        assertTrue(p.text().contains("429") && p.text().contains("Tap again"))
        val all = Pacing.applyAll(listOf(1, 2)) { }
        assertTrue(all.complete); assertEquals("Applied 2 of 2", all.text())
        assertTrue(Pacing.applyAll(listOf(1, 2)) { throw TooManyRequests(null) }.text().startsWith("Nothing applied (2 left)"))
        assertTrue(PartialApply(p).message!!.startsWith("Applied 3 of 5"))
    }

    // ================================================================ lift mix over the plan horizon

    private fun days(from: LocalDate, n: Int, race: LocalDate? = null, tt: Boolean = true): List<Gym.DayIn> = (0 until n).map { i ->
        val d = from.plusDays(i.toLong())
        val run = when {
            d == race -> Gym.RunKind.RACE
            d.dayOfWeek == DayOfWeek.TUESDAY || d.dayOfWeek == DayOfWeek.SATURDAY -> Gym.RunKind.SUBT
            d.dayOfWeek == DayOfWeek.THURSDAY -> if (tt) Gym.RunKind.TT else Gym.RunKind.SUBT
            d.dayOfWeek == DayOfWeek.SUNDAY -> Gym.RunKind.LONG
            else -> Gym.RunKind.EASY
        }
        Gym.DayIn(d, run, hasGym = i % 2 == 0)
    }

    private fun shares(counts: Map<Gym.Lift, Int>): Map<Gym.Lift, Double> {
        val n = counts.values.sum().toDouble()
        return Gym.Lift.entries.associateWith { (counts[it] ?: 0) * 100.0 / n }
    }

    @Test fun nextLiftPicksTheLiftFurthestBelowItsShare() {
        // the real 6-month mix: squat 45 %, deadlift 18 %, press 18 %, bench 18 % over 11 sessions
        val real = mapOf(Gym.Lift.SQUAT to 5, Gym.Lift.DEADLIFT to 2, Gym.Lift.PRESS to 2, Gym.Lift.BENCH to 2)
        assertEquals("squat is the furthest below 50 %", Gym.Lift.SQUAT, Gym.nextLift(real))
        assertEquals(Gym.Lift.SQUAT, Gym.nextLift(emptyMap()))
        // bench and press are over their shares: deadlift is next
        assertEquals(Gym.Lift.DEADLIFT, Gym.nextLift(mapOf(Gym.Lift.SQUAT to 6, Gym.Lift.DEADLIFT to 2, Gym.Lift.PRESS to 2, Gym.Lift.BENCH to 2)))
    }

    @Test fun sixMonthMixStaysWithinFivePointsOfTheTarget() {
        val from = LocalDate.of(2026, 12, 4)
        val history = mapOf(Gym.Lift.SQUAT to 5, Gym.Lift.DEADLIFT to 2, Gym.Lift.PRESS to 2, Gym.Lift.BENCH to 2)
        val horizon = 190
        val plan = Gym.planCompounds(days(from, horizon + 1), emptyMap(), history, from, from.plusDays(horizon.toLong()))
        assertTrue("about one compound every 9 days over 27 weeks, got ${plan.size}", plan.size in 15..25)
        val planned = plan.values.groupingBy { it }.eachCount()
        // after every planned session (history + plan so far) the shares stay within 5 points once there are 20 sessions
        val running = HashMap(history)
        var checked = 0
        for ((_, l) in plan.toSortedMap()) {
            running[l] = (running[l] ?: 0) + 1
            if (running.values.sum() >= 20) {
                checked++
                for ((lift, pct) in shares(running)) assertEquals("${lift.label} share after ${running.values.sum()} sessions", lift.share * 100, pct, 5.0)
            }
        }
        assertTrue(checked > 0)
        // and over the plan alone, with a fresh history, the same holds
        val fresh = Gym.planCompounds(days(from, horizon + 1), emptyMap(), emptyMap(), from, from.plusDays(horizon.toLong()))
        val fc = fresh.values.groupingBy { it }.eachCount()
        for ((lift, pct) in shares(fc)) assertEquals("${lift.label} over the plan", lift.share * 100, pct, 5.0)
        assertNotNull(planned)
    }

    @Test fun plannerSpacingStillHoldsWithTheTimeTrialRule() {
        val from = LocalDate.of(2026, 12, 1)
        val ds = days(from, 182)
        val plan = Gym.planCompounds(ds, emptyMap(), emptyMap(), from, from.plusDays(181))
        assertTrue("about 20 compound days in 6 months, got ${plan.size}", plan.size in 17..23)
        for ((a, b) in plan.keys.sorted().zipWithNext()) {
            val gap = java.time.temporal.ChronoUnit.DAYS.between(a, b).toInt()
            assertTrue("gap $gap between $a and $b", gap in 7..12)
        }
    }

    // ================================================================ race and time-trial rules (planner and roll-forward share them)

    @Test fun compoundRulesAroundRacesAndTimeTrials() {
        val from = LocalDate.of(2026, 12, 1)
        val race = LocalDate.of(2026, 12, 20)            // a Sunday
        val ds = days(from, 60, race)
        val byDate = ds.associateBy { it.date }
        // no compound on race day or in the 7 days before it
        for (k in 0..7) assertFalse("race-$k", Gym.compoundAllowed(race.minusDays(k.toLong()), byDate))
        assertTrue(Gym.compoundAllowed(race.minusDays(8), byDate))
        // no gym at all on race day or the day before
        assertFalse(Gym.gymAllowed(race, byDate)); assertFalse(Gym.gymAllowed(race.minusDays(1), byDate))
        assertTrue(Gym.gymAllowed(race.minusDays(2), byDate))
        // no compound in the 3 days before a TT (Thursday 3 Dec): Mon 30 Nov .. Wed 2 Dec; the TT day itself is fine
        val tt = LocalDate.of(2026, 12, 10)
        assertEquals(Gym.RunKind.TT, byDate[tt]!!.run)
        for (k in 1..3) assertFalse("tt-$k", Gym.compoundAllowed(tt.minusDays(k.toLong()), byDate))
        assertTrue(Gym.compoundAllowed(tt, byDate))
        // the planner never breaks them
        val plan = Gym.planSessions(ds, emptyMap(), emptyMap(), from, from.plusDays(59))
        for (s in plan.values) {
            if (s.kind == Gym.Kind.COMPOUND) assertTrue("compound ${s.date}", Gym.compoundAllowed(s.date, byDate) && byDate[s.date]!!.run.hard)
            if (s.date == race || s.date == race.minusDays(1)) assertEquals("no gym ${s.date}", Gym.Kind.NONE, s.kind)
        }
        assertTrue(plan.values.any { it.kind == Gym.Kind.COMPOUND })
    }

    // ================================================================ missed gym sessions roll forward

    private val mon = LocalDate.of(2026, 12, 7)   // Monday
    private fun item(d: LocalDate, k: Gym.Kind, l: Gym.Lift? = null, id: Long = d.toEpochDay()) = GymRoll.Item(d, k, l, id)
    private fun roll(missed: List<GymRoll.Item>, planned: List<GymRoll.Item> = emptyList(), busy: Set<LocalDate> = emptySet(), ds: List<Gym.DayIn>, today: LocalDate,
                     open: (LocalDate) -> Boolean = { true }) =
        GymRoll.plan(missed, planned.associateBy { it.date }, busy, ds, today, open)

    @Test fun missedIsoTakesTheNextFreeDay() {
        val ds = days(mon.minusDays(10), 60)
        val r = roll(listOf(item(mon, Gym.Kind.ISO)), planned = listOf(item(mon.plusDays(1), Gym.Kind.ISO)), ds = ds, today = mon.plusDays(1))
        // Tuesday (today) already has an iso: Wednesday is the next free day
        assertEquals(mon.plusDays(2), r.moves.single().to)
        assertEquals("Monday's iso moved to Wednesday", GymRoll.text(r.moves.single()))
        // nothing there: the next day, Tuesday
        val r2 = roll(listOf(item(mon, Gym.Kind.ISO)), ds = ds, today = mon.plusDays(1))
        assertEquals("Monday's iso moved to Tuesday", GymRoll.text(r2.moves.single()))
        assertNull(r2.moves.single().replaces)
    }

    @Test fun isoSkipsClosedDaysDoneDaysAndRaceDays() {
        val race = mon.plusDays(3)                       // Thursday
        val ds = days(mon.minusDays(10), 60, race)
        val busy = setOf(mon.plusDays(1))                // Tuesday: a session already logged
        val closed = mon.plusDays(2)                     // Wednesday: gym closed
        val r = roll(listOf(item(mon, Gym.Kind.ISO)), busy = busy, ds = ds, today = mon.plusDays(1), open = { it != closed })
        // Thursday is race day and Wednesday the day before... Wed closed, Thu race, Fri is the day after the race: free
        assertEquals(mon.plusDays(4), r.moves.single().to)
        val r2 = roll(listOf(item(mon, Gym.Kind.ISO)), ds = ds, today = mon.plusDays(1))
        assertEquals("Wednesday is the day before the race", mon.plusDays(1), r2.moves.single().to)
        val r3 = roll(listOf(item(mon, Gym.Kind.ISO)), busy = setOf(mon.plusDays(1)), ds = ds, today = mon.plusDays(1))
        assertTrue("Wed is the day before the race and Thu race day: Fri", r3.moves.single().to == mon.plusDays(4))
    }

    @Test fun isoWithNoFreeDayInTheWeekIsSkipped() {
        val ds = days(mon.minusDays(10), 60)
        val planned = (2..6).map { item(mon.plusDays(it.toLong()), Gym.Kind.ISO) }   // Wed..Sun all taken (Tue is today: gym closed)
        val r = roll(listOf(item(mon, Gym.Kind.ISO)), planned = planned, ds = ds, today = mon.plusDays(1), open = { it != mon.plusDays(1) })
        assertTrue(r.moves.isEmpty()); assertEquals(1, r.skipped.size)
    }

    @Test fun missedCompoundGoesToTheNextHardDayAndReplacesAnIso() {
        // Mon Dec 7 missed squat; today Tue Dec 8 (SubT day). No TT in this calendar so Tuesday is allowed.
        val ds = days(mon.minusDays(10), 60, tt = false)
        val iso = item(mon.plusDays(1), Gym.Kind.ISO)
        val r = roll(listOf(item(mon, Gym.Kind.COMPOUND, Gym.Lift.SQUAT)), planned = listOf(iso), ds = ds, today = mon.plusDays(1))
        val m = r.moves.single()
        assertEquals(mon.plusDays(1), m.to)
        assertEquals("the iso there is displaced, never deleted", iso, m.replaces)
        assertEquals("and moves to the next free day of that week", mon.plusDays(2), m.replacedTo)
        assertEquals("Monday's squat moved to Tuesday", GymRoll.text(m))
        assertTrue(GymRoll.title(m).contains("iso moved to Wednesday"))
        assertEquals(listOf("Monday's squat moved to Tuesday", "Tuesday's iso moved to Wednesday"), GymRoll.notificationText(listOf(m)).lines())
        // Wednesday taken and gym closed Thu-Sun: the iso stays put (two gym events that day) and counts as skipped for the week
        val full = roll(listOf(item(mon, Gym.Kind.COMPOUND, Gym.Lift.SQUAT)), planned = listOf(iso, item(mon.plusDays(2), Gym.Kind.ISO)), ds = ds, today = mon.plusDays(1),
            open = { it <= mon.plusDays(2) })
        val fm = full.moves.single()
        assertEquals(mon.plusDays(1), fm.to); assertNull(fm.replacedTo)
        assertEquals(listOf(iso), full.skipped)
        assertTrue(GymRoll.title(fm).contains("stays"))
        // with a TT on Thursday, Tuesday is inside the 3 days before it: the next hard day is the TT day itself
        val withTt = days(mon.minusDays(10), 60)
        val r2 = roll(listOf(item(mon, Gym.Kind.COMPOUND, Gym.Lift.SQUAT)), ds = withTt, today = mon.plusDays(1))
        assertEquals(mon.plusDays(3), r2.moves.single().to)
        assertEquals(Gym.RunKind.TT, withTt.first { it.date == r2.moves.single().to }.run)
    }

    @Test fun compoundNeverLandsNearARaceOrOnAnotherCompound() {
        val race = mon.plusDays(10)
        val ds = days(mon.minusDays(10), 60, race, tt = false)
        // the next hard days (Tue 8, Thu 10 = SubT, Sat 12, Sun 13...) up to the race on the 17th are all inside the 7 days before it from the 10th on
        val r = roll(listOf(item(mon, Gym.Kind.COMPOUND, Gym.Lift.DEADLIFT)), ds = ds, today = mon.plusDays(1))
        assertEquals(mon.plusDays(1), r.moves.single().to)                                           // Tue 8: 9 days before the race: fine
        val taken = roll(listOf(item(mon, Gym.Kind.COMPOUND, Gym.Lift.DEADLIFT)), planned = listOf(item(mon.plusDays(1), Gym.Kind.COMPOUND, Gym.Lift.SQUAT)), ds = ds, today = mon.plusDays(1))
        assertTrue("Thu 10 is 7 days before the race (inside the rule): nothing", taken.moves.isEmpty() && taken.skipped.size == 1)
        // never on race day or the day before, even for an iso
        val iso = roll(listOf(item(mon.plusDays(8), Gym.Kind.ISO)), ds = ds, today = mon.plusDays(9))
        assertTrue("race is Thu 17: Wed 16 is the day before", iso.moves.isEmpty() || iso.moves.single().to > race)
    }

    @Test fun onlyRecentUnloggedDaysMove() {
        val ds = days(mon.minusDays(30), 90)
        // today's own session isn't missed yet; one from 20 days ago is left alone
        val r = roll(listOf(item(mon.plusDays(1), Gym.Kind.ISO), item(mon.minusDays(20), Gym.Kind.ISO)), ds = ds, today = mon.plusDays(1))
        assertTrue(r.moves.isEmpty() && r.skipped.isEmpty())
        // two missed sessions never take the same day
        val two = roll(listOf(item(mon.plusDays(1), Gym.Kind.ISO), item(mon, Gym.Kind.ISO)), ds = ds, today = mon.plusDays(2))
        assertEquals(2, two.moves.size); assertEquals(2, two.moves.map { it.to }.toSet().size)
    }
}
