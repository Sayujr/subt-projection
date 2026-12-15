package dev.subt.trainingwidget

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/** Streaks with a trip: travel weeks don't count or break; build-in above the zone doesn't break; everything outside the window is unchanged. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TravelStreaksTest {
    private lateinit var ctx: Context
    private val today = LocalDate.now()
    private val tripMon = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(4)
    private val tripEnd = tripMon.plusDays(6)
    private val buildMon = tripMon.minusDays(14)

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE).edit().clear().commit()
        ctx.getSharedPreferences("travel", Context.MODE_PRIVATE).edit().clear().commit()
        // steady Form −2, but heavy (Form −18) in the two build-in weeks and fresh (Form +20) while away
        val days = (200 downTo 0).map {
            val d = today.minusDays(it.toLong())
            when {
                !d.isBefore(tripMon) && !d.isAfter(tripEnd) -> Day(d.toString(), 50.0, 30.0)
                !d.isBefore(buildMon) && d.isBefore(tripMon) -> Day(d.toString(), 50.0, 68.0)
                else -> Day(d.toString(), 50.0, 52.0)
            }
        }
        Prefs.saveSnapshot(ctx, Snapshot(System.currentTimeMillis(), today.toString(), days, emptyList()), days.size)
    }

    private fun withTrip() {
        val stop = Travel.Stop(tripMon, tripEnd, "Springfield, IL", Travel.Kind.FAMILY)
        TravelStore.saveTrip(ctx, Travel.Trip(listOf(stop), "paste", "placeholder"))
        ctx.getSharedPreferences("travel", Context.MODE_PRIVATE).edit().putString("home_on", tripEnd.plusDays(1).toString()).commit()
    }

    @Test fun travelAndBuildInWeeks() {
        val before = Streaks.compute(ctx)!!
        val travelWeek0 = before.weeks.first { it.monday == tripMon }
        assertEquals("without a trip the fresh week fails", false, travelWeek0.passed)
        assertTrue("and so do the heavy weeks", before.weeks.filter { it.monday == buildMon || it.monday == buildMon.plusWeeks(1) }.all { it.passed == false })

        withTrip()
        assertEquals(TravelPhases.Phase.TRAVEL, TravelStore.phase(ctx, tripMon.plusDays(2)).phase)
        val after = Streaks.compute(ctx)!!
        val tw = after.weeks.first { it.monday == tripMon }
        assertNull("a travel week doesn't count", tw.passed)
        assertEquals(WeekOutlook.TRAVEL_KIND, tw.kind)
        assertTrue(after.days.filter { !it.date.isBefore(tripMon) && !it.date.isAfter(tripEnd) }.all { it.status == Streaks.Status.EXEMPT })
        val build = after.weeks.filter { it.monday == buildMon || it.monday == buildMon.plusWeeks(1) }
        assertTrue("above the zone in build-in doesn't break: ${build.map { it.reasons }}", build.all { it.passed == true && it.kind == WeekOutlook.BUILD_KIND })
        // outside the window, nothing changes
        val outside = { s: Streaks.Summary -> s.weeks.filter { it.monday.isBefore(buildMon) }.map { it.monday to it.passed } }
        assertEquals(outside(before), outside(after))
        assertTrue("the streak runs through the trip", after.weekStreak > before.weekStreak)
    }
}
