package dev.subt.trainingwidget

import java.time.DayOfWeek
import java.time.LocalDate

/** Made-up planner data for the screenshots: ten weeks of training with a two-week dip just before [today], then ten planned weeks. */
object PlannerFixture {
    private val week = mapOf(DayOfWeek.MONDAY to 30.0, DayOfWeek.TUESDAY to 70.0, DayOfWeek.WEDNESDAY to 45.0, DayOfWeek.THURSDAY to 70.0,
        DayOfWeek.FRIDAY to 30.0, DayOfWeek.SATURDAY to 75.0, DayOfWeek.SUNDAY to 70.0)

    fun data(today: LocalDate): Planner.Data {
        val rows = ArrayList<Planner.Row>()
        var c = 54.0; var a = 54.0
        var d = today.minusDays(70)
        while (!d.isAfter(today.plusDays(84))) {
            val load = if (!d.isBefore(today.minusDays(14)) && d.isBefore(today)) 8.0 else week[d.dayOfWeek]!!
            val st = LoadModel.step(c, a, load, load); c = st.first; a = st.second
            rows += Planner.Row(d, c, a, load, load)
            d = d.plusDays(1)
        }
        val events = ArrayList<Planner.Ev>()
        var id = 5000L
        d = today
        while (!d.isAfter(today.plusDays(84))) {
            events += when (d.dayOfWeek) {
                DayOfWeek.MONDAY, DayOfWeek.FRIDAY -> Planner.Ev(id++, d, "Run", "60m Easy", 3600, 30.0, "2x\n- 30m 60-65% HR press lap")
                DayOfWeek.WEDNESDAY -> Planner.Ev(id++, d, "Run", "Midweek steady", 4800, 45.0, "- 80m 65-72% HR")
                DayOfWeek.SUNDAY -> Planner.Ev(id++, d, "Run", "Long steady", 7200, 70.0, "- 120m 65-72% HR")
                DayOfWeek.SATURDAY -> Planner.Ev(id++, d, "Run", "Reps C", 4500, 75.0, "5x\n- 6m 85% HR\n- 1m 50% HR")
                else -> Planner.Ev(id++, d, "Run", "Reps A", 4200, 70.0, "10x\n- 3m 85% HR\n- 1m 50% HR")
            }
            d = d.plusDays(1)
        }
        val lib = listOf(
            Planner.Lib("Long progressive", "Run", 7200, 110.0, "- 120m 70-80% HR"), Planner.Lib("Long with surges", "Run", 7200, 90.0, "6x\n- 8m 80% HR\n- 8m 60% HR"),
            Planner.Lib("Midweek 90", "Run", 6600, 62.0, "- 110m 65-72% HR"),
            Planner.Lib("Easy Bike 20", "Ride", 1200, 5.0, "2x\n- 10m 40-60% HR"), Planner.Lib("40m Walk", "Walk", 2400, 6.0, "- 40m 40-50% HR"))
        return Planner.Data(today, rows, events, lib, mapOf("Walk" to LoadFactors.F(0.8, 0.1)))
    }

    val scenarios = listOf(
        Planner.Scenario("p1", "Longer easy runs", setOf(Planner.Tool.EASY_LONG), weeks = 6),
        Planner.Scenario("p2", "Easy runs + a double", setOf(Planner.Tool.EASY_LONG, Planner.Tool.DOUBLE), weeks = 6),
        Planner.Scenario("p3", "Everything", Planner.Tool.values().toSet(), weeks = 8, sunday = listOf("Long progressive", "Long steady", "Long with surges"), midweek = listOf("Midweek 90"), bikeMin = 40),
    )
}
