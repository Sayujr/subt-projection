package dev.subt.trainingwidget

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs
import kotlin.math.roundToInt

class AuthException : IOException("intervals.icu rejected the athlete ID / API key")

data class Credentials(val athleteId: String, val apiKey: String)

/** Minimal intervals.icu REST client (https://intervals.icu/api/v1). */
class IcuApi(private val creds: Credentials) {

    fun fetchSnapshot(
        today: LocalDate = LocalDate.now(), historyDays: Long = 42,
        /** Finished days whose intervals.icu Form is already cached (date -> Fitness, Fatigue, Form): not fetched again. */
        knownForms: Map<String, Triple<Double, Double, Double>> = emptyMap(),
    ): Snapshot = fetchSnapshotSplit(today, historyDays, knownForms).snapshot

    /**
     * A refresh's result: the [snapshot] (always the full structure), the [raw] lists it was built from (kept for the next fast refresh),
     * whether it was [fast] (only the recent windows read), and whether a [newActivity] appeared since the kept lists.
     */
    class SplitResult(val snapshot: Snapshot, val raw: RefreshSplit.Raw, val fast: Boolean, val newActivity: Boolean)

    /**
     * The snapshot, as [fetchSnapshot]. With [wantFast] and [cached] lists from a full refresh earlier today, only the recent part of the
     * wellness, activity and calendar lists is read and spliced into them ([RefreshSplit]); the power curve is taken from them. A new
     * activity, or lists that don't cover what is needed now, make it a full refresh. [fullCalendar]: the whole planned calendar is read
     * even then (after a change made in the app, which may have moved a workout to any day).
     */
    fun fetchSnapshotSplit(
        today: LocalDate = LocalDate.now(), historyDays: Long = 42,
        knownForms: Map<String, Triple<Double, Double, Double>> = emptyMap(),
        cached: RefreshSplit.Raw? = null, wantFast: Boolean = false, fullCalendar: Boolean = false,
    ): SplitResult {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val todayStr = today.toString()
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val sunday = monday.plusDays(6)
        val lastMonday = monday.minusDays(7)
        val startedAt = System.currentTimeMillis()

        // ---- The windows: full lists, and the recent part a fast refresh reads again
        val wellFrom = today.minusDays(historyDays - 1).toString()
        val actFrom = minOf(lastMonday, today.minusDays(89)).toString()
        val actTo = today.plusDays(1).toString()
        val recentFrom = today.minusDays(RefreshSplit.FAST_DAYS)
        val recentStr = recentFrom.toString()
        val idOf = { o: JSONObject -> RefreshSplit.idOf(o) }
        val dateOf = { o: JSONObject -> date(o) }
        val wellDateOf = { o: JSONObject -> RefreshSplit.wellDate(o) }
        val sameAthlete = cached?.takeIf { it.athlete == creds.athleteId }
        val kept = sameAthlete?.takeIf { wantFast && it.day == todayStr }
        var fast = kept != null && RefreshSplit.covers(kept.actFrom, kept.actTo, actFrom, actTo) && RefreshSplit.covers(kept.wellFrom, kept.wellTo, wellFrom, todayStr)

        // ---- Activities first: a fast refresh reads the recent ones only, and a new one makes it a full refresh
        var activityList: List<JSONObject>? = null
        var newActivity = false
        if (fast && kept != null) {
            val fresh = getArray("/athlete/$ath/activities", mapOf("oldest" to recentFrom.minusDays(1).toString(), "newest" to actTo)).objects()
            newActivity = RefreshSplit.hasNew(kept.activities, fresh, recentStr, dateOf, idOf)
            if (newActivity) fast = false
            else activityList = RefreshSplit.splice(kept.activities, fresh, recentStr, actTo, actFrom, actTo, dateOf, idOf)
        }

        // ---- Fitness / fatigue history + wellness
        val wellnessList: List<JSONObject> = if (fast && kept != null) {
            val fresh = getArray("/athlete/$ath/wellness", mapOf("oldest" to recentFrom.minusDays(1).toString(), "newest" to todayStr)).objects()
            RefreshSplit.splice(kept.wellness, fresh, recentStr, todayStr, wellFrom, todayStr, wellDateOf, wellDateOf)
        } else getArray(
            "/athlete/$ath/wellness",
            mapOf("oldest" to wellFrom, "newest" to todayStr),
        ).objects()
        val rawDays = wellnessList.mapNotNull { o ->
            val ctl = o.optNum("ctl") ?: return@mapNotNull null
            val atl = o.optNum("atl") ?: return@mapNotNull null
            Day(
                o.optString("id"), ctl, atl,
                hrv = o.optNum("hrv")?.takeIf { it > 0 },
                rhr = o.optNum("restingHR")?.takeIf { it > 0 },
                sleepSecs = o.optNum("sleepSecs")?.takeIf { it > 0 },
                breath = o.optNum("respiration")?.takeIf { it > 0 },
                load = o.optNum("ctlLoad"),
                rampRate = o.optNum("rampRate"),
                runEftp = runEftpOf(o),
                carbs = o.optNum("carbohydrates")?.takeIf { it > 0 },
            )
        }.sortedBy { it.date }
        // Form of finished days is intervals.icu's own (athlete-summary), never subtracted here: the last 3 days again (it can still move),
        // plus up to 45 not yet cached, newest first, so a long history fills in over a few refreshes
        val pastDates = rawDays.map { it.date }.filter { it < todayStr }.sortedDescending()
        // Days that were asked and had no values are remembered (a week, then for good after 60 days and two tries): not asked again every refresh
        val misses = DayCache.misses(); val nowMs = System.currentTimeMillis()
        val recent = pastDates.take(DayCache.RECENT_DAYS)
        val wantForms = (recent + pastDates.filter { it !in knownForms && DayCache.shouldAsk(LocalDate.parse(it), today, misses[it], nowMs) }.take(45)).distinct()
        val fetched = if (wantForms.isEmpty()) FormFetch(emptyMap(), emptySet()) else runCatching { fetchDayForms(wantForms.map { LocalDate.parse(it) }) }.getOrDefault(FormFetch(emptyMap(), emptySet()))
        val fetchedForms = fetched.found
        // kept at once: a refresh that fails further on doesn't ask intervals.icu for the same finished days again next time
        runCatching { DayCache.addForms(fetchedForms.filterKeys { it < todayStr }) }
        val noValues = fetched.none.filter { it !in recent }
        if (noValues.isNotEmpty()) DayCache.saveMisses(DayCache.withMisses(misses, noValues, nowMs))
        val forms = knownForms + fetchedForms
        val days = rawDays.map { d -> forms[d.date]?.takeIf { d.date < todayStr }?.let { d.copy(icuFit = it.first, icuFat = it.second, icuForm = it.third) } ?: d }

        // ---- Upcoming races (next year)
        val raceArray = try {
            getArray(
                "/athlete/$ath/events",
                mapOf(
                    "oldest" to todayStr, "newest" to today.plusDays(366).toString(),
                    "category" to "RACE_A,RACE_B,RACE_C",
                ),
            )
        } catch (e: AuthException) {
            throw e
        } catch (e: IOException) {
            // Category filter not accepted: look over a shorter window and filter here instead
            getArray("/athlete/$ath/events", mapOf("oldest" to todayStr, "newest" to today.plusDays(180).toString()))
        }
        val raceEvents = raceArray.objects().filter { it.optString("category").startsWith("RACE") }
            .sortedBy { it.optString("start_date_local") }
            .take(6)

        // ---- Calendar: this week, plus the whole planned calendar (up to the next A race, at least 16 weeks) for projections
        val raceDates = raceEvents.mapNotNull { runCatching { LocalDate.parse(date(it)) }.getOrNull() }
        val nextARace = raceEvents.filter { it.optString("category") == "RACE_A" }
            .mapNotNull { runCatching { LocalDate.parse(date(it)) }.getOrNull() }.filter { !it.isBefore(today) }.minOrNull()
        val fetchTo = PlanHorizon.fetchTo(today, nextARace)
        // One calendar list for the plan (from Monday) and the doubles history (the last 56 days): workouts and races only
        val evFrom = today.minusDays(56).toString()
        val evTo = fetchTo.plusDays(1).toString()
        val planned = { o: JSONObject -> val cat = o.optString("category"); cat == "WORKOUT" || cat.startsWith("RACE") }
        val eventList: List<JSONObject> = if (fast && kept != null && !fullCalendar && RefreshSplit.covers(kept.evFrom, kept.evTo, evFrom, evTo)) {
            val ahead = today.plusDays(RefreshSplit.FAST_AHEAD)
            val fresh = getArray("/athlete/$ath/events", mapOf("oldest" to recentFrom.minusDays(1).toString(), "newest" to ahead.plusDays(1).toString(), "resolve" to "true"))
                .objects().filter(planned)
            RefreshSplit.splice(kept.events, fresh, recentStr, ahead.toString(), evFrom, evTo, dateOf, idOf)
        } else getArray("/athlete/$ath/events", mapOf("oldest" to evFrom, "newest" to evTo, "resolve" to "true")).objects().filter(planned)
        val events = eventList.filter {
            date(it) >= monday.toString() && it.optLong("id") !in BuildPending.hidden
        }.sortedBy { it.optString("start_date_local") }
        val planEnd = PlanHorizon.planEnd(today, events.map { date(it) }, fetchTo)
        val projectTo = PlanHorizon.projectTo(today, sunday, raceDates, planEnd, fetchTo)

        val actList: List<JSONObject> = activityList ?: getArray(
            "/athlete/$ath/activities",
            mapOf("oldest" to actFrom, "newest" to actTo),
        ).objects()
        // a full read compared with the lists kept last time (any day): an activity since then refreshes the PBs too
        if (activityList == null && !newActivity && sameAthlete != null) newActivity = RefreshSplit.hasNew(sameAthlete.activities, actList, recentStr, dateOf, idOf)
        val activities = actList.sortedBy { it.optString("start_date_local") }

        // Run aerobic metrics (HR drift, efficiency) over ~90 days
        val runs = activities.filter { it.optString("type").contains("Run", ignoreCase = true) }.map {
            val zt = it.optJSONArray("icu_zone_times")
            // Power zones Z1…Z7; intervals.icu also lists an overlapping "Sweet Spot" entry, so skip it
            val zones = if (zt == null) emptyList() else (0 until zt.length()).mapNotNull { i ->
                val zo = zt.optJSONObject(i)
                when {
                    zo == null -> zt.optInt(i)
                    zo.optString("id") == "SS" || zo.optBoolean("gap") -> null
                    else -> zo.optInt("secs")
                }
            }
            RunMetric(
                watts = (it.optNum("icu_average_watts") ?: it.optNum("average_watts"))?.takeIf { v -> v > 0 },
                distanceM = it.optNum("distance")?.takeIf { v -> v > 0 },
                // Rolling eFTP first (what intervals.icu shows as eFTP); per-activity model values only as fallback
                cp = listOf("icu_rolling_ftp", "icu_rolling_cp", "icu_pm_ftp_watts", "icu_pm_cp")
                    .firstNotNullOfOrNull { k -> it.optNum(k)?.takeIf { v -> v > 50 } },
                zoneSecs = zones,
                date = date(it),
                name = it.optString("name"),
                seconds = (it.optNum("moving_time") ?: 0.0).toInt(),
                avgHr = it.optNum("average_heartrate")?.takeIf { v -> v > 0 },
                decoupling = it.optNum("decoupling"),
                ef = it.optNum("icu_efficiency_factor")?.takeIf { v -> v > 0 },
                powerHr = it.optNum("icu_power_hr")?.takeIf { v -> v > 0 },
                rpe = it.optNum("icu_rpe")?.toInt()?.takeIf { v -> v > 0 },
            )
        }

        // intervals.icu's own week rows (Load per Monday-Sunday week, what its calendar shows); Strava stubs carry no load in the activity list
        val weekTotals = runCatching { fetchWeekTotals(monday.minusWeeks(11), sunday) }.getOrDefault(emptyMap())
        val weekLoads = weekTotals.mapValues { it.value.load }
        val lastWeekLoad = weekLoads[lastMonday.toString()] ?: activities
            .filter { date(it) >= lastMonday.toString() && date(it) < monday.toString() }
            .sumOf { (it.optNum("icu_training_load") ?: 0.0).toInt() }

        runFtp = fetchRunFtp(ath)
        val formPercent = formAsPercent()
        val weekEvents = events.filter { date(it) in monday.toString()..sunday.toString() }
        val weekActivities = activities.filter { date(it) >= monday.toString() }
        // Done days carry intervals.icu's own daily Load and time (athlete-summary per day, which adds up to its week row)
        val dayTotals = runCatching { fetchDayTotals(generateSequence(monday) { it.plusDays(1) }.takeWhile { !it.isAfter(today) }.toList()) }.getOrDefault(emptyMap())
        val factors = loadFactors()
        val weekItems = merge(weekEvents, weekActivities)
        val week = LoadTotals.reconcile(weekItems, dayTotals, factors = factors, dayFit = hiddenDayFit(weekItems, monday, today))
        val todays = week.filter { it.date == todayStr }
        // Planned sessions after this week, up to a week from today: lets run windows suggest swapping with a day next week
        val aheadEvents = events.filter { date(it) > sunday.toString() && date(it) <= today.plusDays(7).toString() }
        val ahead = merge(aheadEvents, emptyList())

        // ---- Project Fitness / Fatigue forward from today using planned loads
        val doneEventIds = weekActivities.mapNotNull { it.optNum("paired_event_id")?.toLong() }.toSet() + softPairs(weekEvents, weekActivities).keys
        // Fitness and Fatigue loads per day, each weighted by intervals.icu's per-sport factors
        val plannedList = events
            .filter { it.optString("category") == "WORKOUT" && it.optLong("id") !in doneEventIds && date(it) >= todayStr }
            .groupBy { date(it) }
        val plannedByDay = plannedList.mapValues { (_, list) -> list.sumOf { LoadFactors.fit(it.optString("type"), it.optNum("icu_training_load") ?: 0.0, factors) } }
        val plannedFat = plannedList.mapValues { (_, list) -> list.sumOf { LoadFactors.fat(it.optString("type"), it.optNum("icu_training_load") ?: 0.0, factors) } }
        // The plan line is intervals.icu's own: its Fitness / Fatigue for every future day (what its fitness chart draws, with its own
        // per-sport load weighting and separate Fitness / Fatigue loads). Only past the last day it returns does the app continue it.
        val icuAhead: Map<String, Pair<Double, Double>> = runCatching {
            getArray("/athlete/$ath/wellness", mapOf("oldest" to today.plusDays(1).toString(), "newest" to projectTo.toString()))
                .objects().mapNotNull { o ->
                    val c = o.optNum("ctl") ?: return@mapNotNull null
                    val a = o.optNum("atl") ?: return@mapNotNull null
                    o.optString("id").takeIf { it.length == 10 }?.let { it to (c to a) }
                }.toMap()
        }.getOrDefault(emptyMap())
        val own = project(days.lastOrNull(), days.lastOrNull()?.date?.let { LocalDate.parse(it) } ?: today, plannedByDay, plannedFat, projectTo)
        val projections: Map<String, Pair<Double, Double>> = if (icuAhead.isEmpty()) own else {
            val lastIcu = icuAhead.keys.maxOrNull()!!
            val (lc, la) = icuAhead.getValue(lastIcu)
            val tail = project(Day(lastIcu, lc, la), LocalDate.parse(lastIcu), plannedByDay, plannedFat, projectTo)
            own.filterKeys { it <= todayStr } + icuAhead + tail.filterKeys { it > lastIcu }
        }

        val races = raceEvents.map { e ->
            val d = date(e)
            // Race-morning values = end of the previous day
            val p = runCatching { projections[LocalDate.parse(d).minusDays(1).toString()] }.getOrNull()
            Race(
                date = d,
                name = e.optString("name").ifBlank { "Race" },
                type = e.optString("type"),
                category = e.optString("category"),
                projCtl = p?.first,
                projAtl = p?.second,
                distanceM = e.optNum("distance")?.takeIf { it > 0 },
                eventId = e.optLong("id", 0L).takeIf { it > 0 },
                notes = if (e.isNull("description")) null else e.optString("description").trim().take(400).ifBlank { null },
                startLocal = e.optString("start_date_local").ifBlank { null },
            )
        }

        val proj = projections.entries.filter { it.key > todayStr }.sortedBy { it.key }
            .map { Day(it.key, it.value.first, it.value.second) }
        val weight = wellnessList.sortedBy { it.optString("id") }.mapNotNull { it.optNum("weight")?.takeIf { w -> w > 25 } }.lastOrNull()
        // the 90-day power curve changes only with a new activity: a fast refresh keeps the last full one's
        val curveCp = if (fast && kept != null) kept.curveCp else runCatching { fetchCurveCp(ath) }.getOrNull()
        // Doubles: two planned runs on a day (the later, or lighter, one is the second). Last 8 weeks give "you did N of M".
        val isRun = { e: JSONObject -> e.optString("category") == "WORKOUT" && e.optString("type").contains("Run", ignoreCase = true) }
        val doubles = events.filter(isRun).filter { date(it) >= todayStr }.groupBy { date(it) }
            .filter { it.value.size >= 2 }
            .map { (d, l) -> PlannedDouble(d, l.sortedBy { it.optString("start_date_local") }.drop(1).sumOf { it.optNum("icu_training_load") ?: 0.0 }) }
            .sortedBy { it.date }
        val doubleHistory = runCatching {
            val pastEvents = eventList.filter { date(it) in evFrom..todayStr }.filter(isRun)
            val pairedAll = activities.mapNotNull { it.optNum("paired_event_id")?.toLong() }.toSet()
            val pastDays = pastEvents.filter { date(it) < todayStr }.groupBy { date(it) }.filter { it.value.size >= 2 }
            pastDays.size.let { planned -> pastDays.count { (_, l) -> l.all { it.optLong("id") in pairedAll } } to planned }
        }.getOrNull()
        FormCalc.percent = formPercent
        LoadFactors.current = factors
        val snapshot = Snapshot(System.currentTimeMillis(), todayStr, days, todays, week, lastWeekLoad, races, proj, runs, weight ?: athleteWeight, runFtp, curveCp, ahead, planEnd?.toString(), doubles, doubleHistory,
            formPercent = formPercent, weekLoads = weekLoads, loadFactors = factors)
        val raw = RefreshSplit.Raw(
            day = todayStr, fullAt = if (fast && kept != null) kept.fullAt else startedAt, savedAt = System.currentTimeMillis(), historyDays = historyDays,
            wellFrom = wellFrom, wellTo = todayStr, wellness = wellnessList,
            evFrom = evFrom, evTo = evTo, events = eventList,
            actFrom = actFrom, actTo = actTo, activities = actList,
            curveCp = curveCp, athlete = creds.athleteId,
        )
        return SplitResult(snapshot, raw, fast, newActivity)
    }

    /** One activity from the full-history listing: just what the load fill needs. [load] null = missing. */
    data class ActRow(val id: String, val type: String, val name: String, val date: String, val load: Int?, val start: String? = null, val seconds: Int = 0, /** Start to end, stops included. */ val elapsed: Int = 0)

    /** Activities from [start] to [end], id / type / name / date / load only. Strava-only stubs (no data via the API) are left out. */
    fun fetchActivityRows(start: LocalDate, end: LocalDate): List<ActRow> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        return getArray("/athlete/$ath/activities", mapOf("oldest" to start.toString(), "newest" to end.toString()))
            .objects().filter { it.has("start_date_local") && !it.has("_note") && it.optString("id").isNotBlank() }
            .map { ActRow(it.optString("id"), if (it.isNull("type")) "" else it.optString("type"), if (it.isNull("name")) "" else it.optString("name"),
                date(it), if (it.isNull("icu_training_load")) null else it.optNum("icu_training_load")?.roundToInt(),
                it.optString("start_date_local").takeIf { s -> s.isNotBlank() }, it.optInt("moving_time", 0), it.optInt("elapsed_time", 0)) }
    }

    /**
     * The walk from steps of past days ([PastWalksRun]), read only, one events and one activities read for [start]..[end]: the days' planned
     * workouts merged with what was done (an open planned run shows as not done), and the activities' own rows (name, type, time).
     */
    fun fetchPastDays(start: LocalDate, end: LocalDate): Pair<List<Workout>, List<ActRow>> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val eventsRaw = getArray("/athlete/$ath/events", mapOf("oldest" to start.toString(), "newest" to end.plusDays(1).toString())).objects()
        val actsRaw = getArray("/athlete/$ath/activities", mapOf("oldest" to start.toString(), "newest" to end.plusDays(1).toString())).objects()
        return pastDaysOf(eventsRaw, actsRaw, start, end)
    }

    /** [fetchPastDays] from lists already read (the refresh's shared lists, [RefreshShared]); no network. */
    fun pastDaysOf(eventsRaw: List<JSONObject>, actsRaw: List<JSONObject>, start: LocalDate, end: LocalDate): Pair<List<Workout>, List<ActRow>> {
        val s = start.toString()
        val e = end.toString()
        val events = eventsRaw.filter {
            val cat = it.optString("category")
            (cat == "WORKOUT" || cat.startsWith("RACE")) && date(it) in s..e && it.optLong("id") !in BuildPending.hidden
        }.sortedBy { it.optString("start_date_local") }
        val acts = actsRaw.filter { date(it) in s..e }.sortedBy { it.optString("start_date_local") }
        val rows = acts.filter { it.has("start_date_local") && !it.has("_note") && it.optString("id").isNotBlank() }
            .map { ActRow(it.optString("id"), if (it.isNull("type")) "" else it.optString("type"), if (it.isNull("name")) "" else it.optString("name"),
                date(it), if (it.isNull("icu_training_load")) null else it.optNum("icu_training_load")?.roundToInt(),
                it.optString("start_date_local").takeIf { x -> x.isNotBlank() }, it.optInt("moving_time", 0), it.optInt("elapsed_time", 0)) }
        return merge(events, acts) to rows
    }

    /** Daily wellness rows (id, ctl, atl, ctlLoad) for one calendar year; [Years refresh] aggregates them. */
    fun fetchWellnessYear(year: Int, today: LocalDate = LocalDate.now()): List<YearsData.Row> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val end = minOf(LocalDate.of(year, 12, 31), today)
        return getArray("/athlete/$ath/wellness", mapOf("oldest" to "$year-01-01", "newest" to end.toString(), "cols" to "id,ctl,atl,ctlLoad"))
            .objects().mapNotNull { o ->
                val ctl = o.optNum("ctl") ?: return@mapNotNull null
                val atl = o.optNum("atl") ?: return@mapNotNull null
                YearsData.Row(o.optString("id"), ctl, atl, o.optNum("ctlLoad") ?: 0.0)
            }
    }

    /** Planned workouts, races and completed activities between [start] and [end] (inclusive), for the app's Week screen. */
    fun fetchRange(start: LocalDate, end: LocalDate): List<Workout> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val s = start.toString()
        val e = end.toString()
        val events = getArray(
            "/athlete/$ath/events", mapOf("oldest" to s, "newest" to end.plusDays(1).toString(), "resolve" to "true"),
        ).objects().filter {
            val cat = it.optString("category")
            (cat == "WORKOUT" || cat.startsWith("RACE")) && date(it) in s..e && it.optLong("id") !in BuildPending.hidden
        }.sortedBy { it.optString("start_date_local") }
        val activities = if (start.isAfter(LocalDate.now())) emptyList() else getArray(
            "/athlete/$ath/activities", mapOf("oldest" to s, "newest" to end.plusDays(1).toString()),
        ).objects().filter { date(it) in s..e }.sortedBy { it.optString("start_date_local") }
        val merged = merge(events, activities)
        if (start.isAfter(LocalDate.now())) return merged
        // done days: intervals.icu's own Load / time (a day each up to five weeks, else a week each)
        val last = minOf(end, LocalDate.now())
        return withTotals(merged, start, last, end)
    }

    // ---------------------------------------------------------------- intervals.icu athlete settings and summaries

    private val athleteInfo: JSONObject? by lazy {
        runCatching { JSONObject(getText("/athlete/${URLEncoder.encode(creds.athleteId, "UTF-8")}", emptyMap())) }.getOrNull()
    }

    /** The athlete setting `icu_form_as_percent`: intervals.icu shows Form as a percentage of Fitness. */
    fun formAsPercent(): Boolean = athleteInfo?.optBoolean("icu_form_as_percent", false) ?: false

    /** The athlete setting `icu_type_settings`: per-sport Fitness / Fatigue factors. */
    fun loadFactors(): Map<String, LoadFactors.F> = LoadFactors.parse(athleteInfo?.optJSONArray("icu_type_settings"))

    /** athlete-summary rows (one per Monday-Sunday week touched by [start]..[end]) for this athlete only. */
    private fun summaryRows(start: LocalDate, end: LocalDate): List<JSONObject> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val rows = getArray("/athlete/$ath/athlete-summary", mapOf("start" to start.toString(), "end" to end.toString())).objects()
        val own = athleteInfo?.optString("id")?.takeIf { it.isNotBlank() }
        return if (own == null) rows else rows.filter { it.optString("athlete_id") == own }
    }

    private fun totalOf(o: JSONObject) = LoadTotals.Tot(
        (o.optNum("training_load") ?: 0.0).roundToInt(), (o.optNum("moving_time") ?: o.optNum("time") ?: 0.0).roundToInt(),
        o.optJSONArray("byCategory")?.objects().orEmpty().map { c ->
            LoadTotals.Cat(c.optString("category"), c.optInt("count"), (c.optNum("training_load") ?: 0.0).roundToInt(), (c.optNum("moving_time") ?: c.optNum("time") ?: 0.0).roundToInt())
        },
    )

    /**
     * intervals.icu's exact Fitness load of the finished days in [start]..[end] (wellness ctlLoad), asked only when [items] has a hidden (Strava)
     * activity. Today is left out: its load already counts what is still planned.
     */
    private fun hiddenDayFit(items: List<Workout>, start: LocalDate, end: LocalDate): Map<String, Double> {
        if (items.none { it.status == WorkoutStatus.DONE && GymLink.isStravaId(it.activityId) }) return emptyMap()
        val today = LocalDate.now().toString()
        return runCatching {
            getArray("/athlete/${URLEncoder.encode(creds.athleteId, "UTF-8")}/wellness", mapOf("oldest" to start.toString(), "newest" to end.toString(), "cols" to "id,ctlLoad"))
                .objects().mapNotNull { o -> o.optNum("ctlLoad")?.let { o.optString("id") to it } }.filter { it.first < today }.toMap()
        }.getOrDefault(emptyMap())
    }

    /** [items] of [start]..[last] with intervals.icu's own Load / time (a day each up to five weeks, else a week each) and the hidden activities filled in. */
    private fun withTotals(items: List<Workout>, start: LocalDate, last: LocalDate, end: LocalDate): List<Workout> {
        val nDays = ChronoUnit.DAYS.between(start, last).toInt() + 1
        val totals = runCatching {
            if (nDays <= 35) fetchDayTotals(generateSequence(start) { it.plusDays(1) }.takeWhile { !it.isAfter(last) }.toList())
            else fetchWeekTotals(start.with(TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY)), last).filterKeys { LocalDate.parse(it).plusDays(6) <= end || end >= LocalDate.now() }
        }.getOrDefault(emptyMap())
        return LoadTotals.reconcile(items, totals, if (nDays <= 35) { d -> d } else { d -> LoadTotals.mondayOf(d) }, loadFactors(), hiddenDayFit(items, start, last))
    }

    /**
     * The calendar's activities with the hidden (Strava) ones filled in: sport, time and load from intervals.icu's totals, the name from Hevy
     * ([hevy]), the plan they are linked to. One entry per gym session: a hidden one next to its own copy or watch recording is left out.
     */
    fun fillHidden(events: List<JSONObject>, acts: List<JSONObject>, start: LocalDate, last: LocalDate, hevy: List<HevyWorkout>): List<JSONObject> {
        if (acts.none { GymLink.isStravaId(it.optString("id")) }) return acts
        val rows = GymLink.mergeTwins(GymLink.fillStravaFromHevy(GymLink.hideStravaStubs(withTotals(merge(emptyList(), acts), start, last, last)), hevy))
        val byId = rows.filter { it.activityId != null }.associateBy { it.activityId!! }
        val planOf = pairedByEvent(events, acts).entries.associate { (e, a) -> a.optString("id") to e }
        return acts.mapNotNull { a ->
            val id = a.optString("id")
            val w = byId[id] ?: return@mapNotNull if (GymLink.isStravaId(id)) null else a
            when {
                GymLink.isStravaId(id) && a.has("_note") -> JSONObject(a.toString()).apply {
                    remove("_note")
                    put("type", w.type.ifBlank { "Activity" }).put("name", w.name).put("moving_time", w.seconds).put("icu_training_load", w.load)
                    planOf[id]?.let { put("paired_event_id", it) }
                }
                w.manual && w.load != (a.optNum("icu_training_load") ?: 0.0).toInt() -> JSONObject(a.toString()).put("icu_training_load", w.load)
                else -> a
            }
        }
    }

    /** Plans that intervals.icu itself linked to an activity, from the plan's side: a hidden activity doesn't say which plan it did. */
    private fun pairedByEvent(events: List<JSONObject>, activities: List<JSONObject>): Map<Long, JSONObject> {
        val byId = activities.associateBy { it.optString("id") }
        return events.mapNotNull { e -> if (e.isNull("paired_activity_id")) null else byId[e.optString("paired_activity_id")]?.let { e.optLong("id") to it } }.toMap()
    }

    /** One day's athlete-summary row as fetched during this refresh (null row: the day had none). Shared by [fetchDayForms] and [fetchDayTotals]. */
    private class DayRow(val at: Long, val row: JSONObject?)
    private val dayRows = java.util.concurrent.ConcurrentHashMap<String, DayRow>()

    /** The day's athlete-summary row, fetched once per refresh whoever asks first. Throws when the request fails (a failure is not remembered). */
    private fun dayRow(d: LocalDate): JSONObject? {
        val k = d.toString(); val now = System.currentTimeMillis()
        dayRows[k]?.takeIf { now - it.at < 120_000L }?.let { return it.row }
        val row = summaryRows(d, d).firstOrNull()
        dayRows[k] = DayRow(now, row)
        return row
    }

    /**
     * intervals.icu's Load and moving time for each day in [days] (one athlete-summary call per day, shared with [fetchDayForms]).
     * Finished days (older than yesterday) are kept between refreshes ([DayCache]), so only today and yesterday are fetched again.
     * Days that fail are left out.
     */
    fun fetchDayTotals(days: List<LocalDate>): Map<String, LoadTotals.Tot> {
        if (days.isEmpty()) return emptyMap()
        val today = LocalDate.now()
        val cached = DayCache.totals()
        val out = HashMap<String, LoadTotals.Tot>()
        val ask = ArrayList<LocalDate>()
        for (d in days) { val c = cached[d.toString()]; if (c != null && DayCache.finished(d, today)) out[d.toString()] = c else ask += d }
        if (ask.isEmpty()) return out
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val futures = ask.map { d -> pool.submit<Pair<String, LoadTotals.Tot>?> {
                runCatching { dayRow(d)?.let { d.toString() to totalOf(it) } }.getOrNull()
            } }
            val got = futures.mapNotNull { it.get() }.toMap()
            out += got
            val keep = got.filterKeys { DayCache.finished(LocalDate.parse(it), today) }
            if (keep.isNotEmpty()) DayCache.saveTotals(cached + keep)
        } finally { pool.shutdown() }
        return out
    }

    /** [found]: days with intervals.icu's Fitness, Fatigue and Form. [none]: days whose row came back without them (asked, nothing there). Failed requests are in neither. */
    class FormFetch(val found: Map<String, Triple<Double, Double, Double>>, val none: Set<String>)

    /** intervals.icu's end-of-day Fitness, Fatigue and Form (points) for each day in [days] (athlete-summary, one call per day, shared with [fetchDayTotals]). */
    fun fetchDayForms(days: List<LocalDate>): FormFetch {
        if (days.isEmpty()) return FormFetch(emptyMap(), emptySet())
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            // value: the triple, or null when the day was answered without values; a failed request throws and is left out
            val futures = days.map { d -> pool.submit<Pair<String, Triple<Double, Double, Double>?>?> {
                runCatching {
                    val o = dayRow(d)
                    val fit = o?.optNum("fitness"); val fat = o?.optNum("fatigue"); val form = o?.optNum("form")
                    d.toString() to (if (fit != null && fat != null && form != null) Triple(fit, fat, form) else null)
                }.getOrNull()
            } }
            val all = futures.mapNotNull { it.get() }
            return FormFetch(all.mapNotNull { (k, v) -> v?.let { k to it } }.toMap(), all.filter { it.second == null }.map { it.first }.toSet())
        } finally { pool.shutdown() }
    }

    /** intervals.icu's week rows (Load and time) by Monday date for the weeks touched by [start]..[end]. */
    fun fetchWeekTotals(start: LocalDate, end: LocalDate): Map<String, LoadTotals.Tot> =
        summaryRows(start, end).associate { it.optString("date").take(10) to totalOf(it) }.filterKeys { it.length == 10 }

    /**
     * SubT reps from runs in the last [daysBack] days, using the same lap filter as the projection
     * page (refresh_data.py): avg HR > 160, max HR ≤ 172, 1.5–15 min, pace 3:30–9:00 /km.
     */
    /** Everything the workout detail screen needs for one activity: summary, steps, streams, planned workout. */
    fun fetchWorkoutRaw(activityId: String): JSONObject {
        val id = URLEncoder.encode(activityId, "UTF-8")
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val a = getObject("/activity/$id")
        val out = JSONObject().put("a", a)
        runCatching { getObject("/activity/$id/intervals") }.onSuccess { out.put("i", it) }
        runCatching { getArray("/activity/$id/streams", mapOf("types" to "time,watts,heartrate,velocity_smooth,cadence,altitude")) }.onSuccess { out.put("s", it) }
        val pairedId = a.optNum("paired_event_id")?.toLong()?.takeIf { it > 0 }
        var src = "none"
        if (pairedId != null) {
            runCatching { getObject("/athlete/$ath/events/$pairedId") }
                .onSuccess { out.put("e", it); src = "paired" }
                .onFailure { DebugLog.error("planned event $pairedId of activity $activityId not fetched", it) }
        }
        if (!out.has("e")) {
            // Not paired (yet), or the event couldn't be read: that day's planned workout of the same sport, closest start time
            val day = a.optString("start_date_local").take(10)
            if (day.length == 10) runCatching {
                val evs = getArray("/athlete/$ath/events", mapOf("oldest" to day, "newest" to day)).objects()
                WorkoutDetail.pickSameDayEvent(a, evs)?.optNum("id")?.toLong()?.let { id -> getObject("/athlete/$ath/events/$id") }
            }.onSuccess { ev -> if (ev != null) { out.put("e", ev); src = "same-day" } }
                .onFailure { DebugLog.error("same-day planned event for $activityId not fetched", it) }
        }
        out.put("ts", System.currentTimeMillis()).put("e_src", src)
        DebugLog.decision("planned targets for $activityId (${a.optString("type")} ${a.optString("start_date_local").take(10)}): paired_event_id=${pairedId ?: "none"} event=${src} " +
            "steps=${out.optJSONObject("e")?.optJSONObject("workout_doc")?.optJSONArray("steps")?.length() ?: 0}")
        return out
    }

    /**
     * Time-in-target numbers for the runs in [start]..[end] that aren't in [have] yet (read-only GETs).
     * SubT workouts need the whole workout (steps, planned targets); other runs only need the streams.
     * A run whose fetch fails is left out so it is tried again next time.
     */
    fun fetchZones(start: LocalDate, end: LocalDate, lt1: Double, fallbackFtp: Double?, have: Set<String>, marks: Map<String, Map<Int, WorkoutDetail.Kind>> = emptyMap()): List<Zones.Run> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val s = start.toString(); val e = end.toString()
        val acts = getArray("/athlete/$ath/activities", mapOf("oldest" to s, "newest" to end.plusDays(1).toString()))
            .objects().filter { it.optString("type").contains("Run", ignoreCase = true) && date(it) in s..e && it.optString("id") !in have }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val futures = acts.map { act ->
                pool.submit<Zones.Run?> {
                    runCatching {
                        val id = act.optString("id")
                        // steps are needed for SubT workouts, planned workouts (warm-up / cool-down, tests, 45/15) and races / tests
                        val nm = act.optString("name")
                        val needSteps = SubtWorkouts.isSubtWorkout(nm) || Streaks.isTtName(nm) || act.optBoolean("race") ||
                            act.optNum("paired_event_id") != null
                        val raw = if (needSteps) fetchWorkoutRaw(id)
                        else JSONObject().put("a", act).put("s", getArray("/activity/${URLEncoder.encode(id, "UTF-8")}/streams",
                            mapOf("types" to "time,heartrate,velocity_smooth,watts")))
                        Zones.compute(raw, lt1, fallbackFtp, marks[id].orEmpty())
                    }.getOrNull()
                }
            }
            return futures.mapNotNull { it.get() }
        } finally {
            pool.shutdown()
        }
    }

    /**
     * Minutes in SubT, easy and LT1 for each run in [start]..[end] not in [have] (read-only GETs): streams, and for SubT workouts intervals.icu's
     * intervals. A run that can't be read is left out and tried again next time.
     */
    fun fetchGoalZones(start: LocalDate, end: LocalDate, lt1: Double, cp: Double?, have: Set<String>): Map<String, Goals.Zone> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val s = start.toString(); val e = end.toString()
        val acts = getArray("/athlete/$ath/activities", mapOf("oldest" to s, "newest" to end.plusDays(1).toString()))
            .objects().filter { it.optString("type").contains("Run", ignoreCase = true) && date(it) in s..e && it.optString("id") !in have }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val futures = acts.map { a ->
                pool.submit<Pair<String, Goals.Zone>?> {
                    runCatching {
                        val id = a.optString("id"); val enc = URLEncoder.encode(id, "UTF-8"); val name = a.optString("name")
                        val st = getArray("/activity/$enc/streams", mapOf("types" to "time,heartrate"))
                        // the planned workout gives the target of that day; its name counts too when the run was given another
                        val eid = a.optNum("paired_event_id")?.toLong()?.takeIf { it > 0 }
                        val ev = eid?.let { IcuHttp.request(creds, "GET", "/athlete/$ath/events/$it", okOn404 = true).takeIf { b -> b.isNotBlank() }?.let { b -> JSONObject(b) } }
                        val plan = ev?.optString("name")
                        val iv = if (SubtTarget.isSubt(name, plan)) getObject("/activity/$enc/intervals") else null
                        id to Goals.zone(date(a), name, st, iv, (a.optNum("moving_time") ?: 0.0).toInt(), lt1, a.optNum("icu_ftp")?.takeIf { it > 0 } ?: cp,
                            plan, ev?.optJSONObject("workout_doc"), a.optNum("athlete_max_hr")?.takeIf { it > 0 }, a.optNum("lthr")?.takeIf { it > 0 })
                    }.getOrNull()
                }
            }
            return futures.mapNotNull { it.get() }.toMap()
        } finally {
            pool.shutdown()
        }
    }

    /** The laps of [runs] and, for SubT workouts, their score against the planned workout's own target (reads only). A run that can't be read is left out. */
    fun fetchRunLaps(runs: List<RunStore.Act>, now: Long): Map<String, RunStore.Laps> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            return runs.map { r -> pool.submit<Pair<String, RunStore.Laps>?> {
                runCatching {
                    val laps = RunStore.lapsOf(getObject("/activity/${URLEncoder.encode(r.id, "UTF-8")}/intervals"))
                    // the plan is only needed for its target; a deleted plan means no saved target, any other failure tries this run again later
                    val ev = if (r.eventId == null) null else IcuHttp.request(creds, "GET", "/athlete/$ath/events/${r.eventId}", okOn404 = true).takeIf { it.isNotBlank() }?.let { JSONObject(it) }
                    r.id to RunStore.Laps(laps, SubtTarget.score(r.name, ev?.optString("name"), ev?.optJSONObject("workout_doc"), laps, r.ftp, r.maxHr, r.lthr), now)
                }.getOrNull()
            } }.mapNotNull { it.get() }.toMap()
        } finally { pool.shutdown() }
    }

    data class SubtScan(val reps: List<SubtRep>, val scanned: Set<String>)

    /**
     * SubT laps / reps over the last [SubtWorkouts.HISTORY_DAYS]: before the switch month, laps from any
     * run that hit 155+ bpm (HR rule); from the switch month, reps from named SubT workouts (3-6-10).
     * Runs already read ([scanned]) aren't fetched again, except the last few days.
     */
    fun fetchSubtReps(
        today: LocalDate = LocalDate.now(), cached: List<SubtRep> = emptyList(), scanned: Set<String> = emptySet(),
        /** null: list the whole history (a full scan). Else list only the last this many days and keep the cached reps before them. */
        windowDays: Long? = null,
    ): SubtScan {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val switch = SubtWorkouts.fetchFrom().toString()
        val historyFrom = today.minusDays(SubtWorkouts.HISTORY_DAYS)
        // a windowed scan lists a day more than it replaces, so a run on the first day is never lost to the list's edge
        val windowFrom = windowDays?.let { maxOf(historyFrom, today.minusDays(it)) }
        val acts = getArray(
            "/athlete/$ath/activities",
            mapOf("oldest" to (windowFrom?.minusDays(1) ?: historyFrom).toString(), "newest" to today.plusDays(1).toString()),
        ).objects().filter { it.optString("type").contains("Run", ignoreCase = true) }
            .filter { a ->
                if (date(a) < switch) (a.optNum("max_heartrate") ?: 999.0) >= 155   // no lap can average 155+ otherwise
                else SubtWorkouts.isSubtWorkout(a.optString("name"))
            }
        val recent = today.minusDays(4).toString()
        val ids = acts.map { it.optString("id") }.toSet()
        val toFetch = acts.filter { it.optString("id") !in scanned || date(it) >= recent }
        val fetchIds = toFetch.map { it.optString("id") }.toSet()
        val keep = SubtWorkouts.keepCached(cached, ids, fetchIds, windowFrom?.toString(), historyFrom.toString())
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val futures = toFetch.map { act ->
                pool.submit<Pair<String, List<SubtRep>>?> {
                    val id = act.optString("id")
                    val old = date(act) < switch
                    val lengths = SubtWorkouts.repLengths(act.optString("name"))
                    val o = runCatching { getObject("/activity/${URLEncoder.encode(id, "UTF-8")}/intervals") }.getOrNull()
                        ?: return@submit null
                    val ivs = o.optJSONArray("icu_intervals")?.objects().orEmpty()
                    val reps = ivs.mapIndexedNotNull { i, iv ->
                        val type = iv.optString("type")
                        val el = iv.optNum("moving_time") ?: iv.optNum("elapsed_time") ?: return@mapIndexedNotNull null
                        val sp = iv.optNum("average_speed") ?: return@mapIndexedNotNull null
                        if (sp <= 0) return@mapIndexedNotNull null
                        val pace = (1000 / sp) / 60
                        val hr = iv.optNum("average_heartrate")
                        val ok = if (old) SubtWorkouts.oldRuleLap(hr, el, pace)
                            else (type.isEmpty() || type.equals("WORK", ignoreCase = true)) && SubtWorkouts.newRuleRep(el, pace, lengths)
                        if (!ok) return@mapIndexedNotNull null
                        SubtRep(
                            id, date(act), act.optString("name"), i + 1, el.toInt(), pace,
                            hr ?: 0.0, iv.optNum("max_heartrate") ?: 0.0,
                            (iv.optNum("average_watts") ?: iv.optNum("weighted_average_watts"))?.takeIf { it > 0 },
                        )
                    }
                    id to (if (old) reps else SubtWorkouts.dropTestEfforts(reps))
                }
            }
            val got = futures.mapNotNull { it.get() }
            val reps = (keep + got.flatMap { it.second }).sortedWith(compareBy({ it.date }, { it.activityId }, { it.index }))
            val stillScanned = if (windowFrom == null) scanned intersect ids else scanned
            return SubtScan(reps, stillScanned + got.map { it.first })
        } finally {
            pool.shutdown()
        }
    }

    /**
     * Best 5K / 10K / half-marathon times over the last year: from intervals.icu's pace curve
     * when available, and from runs of those distances (time trials, races), keeping the faster.
     */
    fun fetchPbs(today: LocalDate = LocalDate.now()): Pbs {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val targets = listOf(5000.0, 10000.0, 21097.5)
        val best = arrayOfNulls<Pb>(3)
        var recent: Pb? = null
        val since = today.minusDays(SubtModel.OLD_DAYS).toString()
        fun offer(i: Int, pb: Pb) {
            if (best[i] == null || pb.seconds < best[i]!!.seconds) best[i] = pb
            if (i == 0 && pb.date != null && pb.date >= since && (recent == null || pb.seconds < recent!!.seconds)) recent = pb
        }

        // 1) Pace curve (defensive parsing: distances in metres + times in seconds, or speeds)
        runCatching {
            val text = getText("/athlete/$ath/pace-curves", mapOf("type" to "Run", "curves" to "1y,180d"))
            val root = org.json.JSONTokener(text).nextValue()
            val curves = when (root) {
                is JSONObject -> root.optJSONArray("list")?.objects() ?: listOf(root)
                is JSONArray -> root.objects()
                else -> emptyList()
            }
            // each best names the run it came from; the runs are listed beside the curves
            val runs = (root as? JSONObject)?.optJSONObject("activities")
            for (cv in curves) {
                val ids = cv.optJSONArray("activity_id")
                val dist = cv.optJSONArray("distance") ?: continue
                val vals = cv.optJSONArray("values") ?: cv.optJSONArray("secs") ?: continue
                for ((ti, target) in targets.withIndex()) {
                    var bi = -1; var bd = Double.MAX_VALUE
                    for (k in 0 until minOf(dist.length(), vals.length())) {
                        val dd = abs(dist.optDouble(k) - target)
                        if (dd < bd) { bd = dd; bi = k }
                    }
                    if (bi < 0 || bd > target * 0.02) continue
                    var v = vals.optDouble(bi)
                    if (v.isNaN() || v <= 0) continue
                    if (v < 20) v = target / v          // a speed (m/s), not a time
                    if (v in target * 0.12..target * 0.6) {
                        val run = ids?.optString(bi)?.takeIf { it.isNotBlank() && it != "null" }?.let { runs?.optJSONObject(it) }
                        offer(ti, Pb(v, run?.optString("start_date_local")?.take(10)?.takeIf { it.length == 10 }, run?.optString("name")?.ifBlank { null } ?: "pace curve"))
                    }
                }
            }
        }
        // 2) Runs of (about) those distances in the last year
        runCatching {
            val acts = getArray(
                "/athlete/$ath/activities",
                mapOf("oldest" to today.minusDays(365).toString(), "newest" to today.plusDays(1).toString()),
            ).objects().filter { it.optString("type").contains("Run", ignoreCase = true) }
            for (a in acts) {
                val dist = a.optNum("distance") ?: continue
                val secs = a.optNum("moving_time") ?: a.optNum("elapsed_time") ?: continue
                for ((ti, target) in targets.withIndex()) {
                    if (dist in target * 0.99..target * 1.05) offer(ti, Pb(secs * target / dist, date(a), a.optString("name")))
                }
            }
        }
        return Pbs(System.currentTimeMillis(), best[0], best[1], best[2], recent)
    }

    /**
     * Past races (A/B/C events) over [years] with the activity that was raced and the Fitness /
     * Fatigue going in: race-eve values and the Fitness peaks over the 2, 3 and 4 months before.
     */
    fun fetchRaceHistory(years: Long = 3, today: LocalDate = LocalDate.now()): List<RaceResult> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val evs = getArray(
            "/athlete/$ath/events",
            mapOf("oldest" to today.minusYears(years).toString(), "newest" to today.toString(), "category" to "RACE_A,RACE_B,RACE_C"),
        ).objects().filter { it.optString("category").startsWith("RACE") && date(it) < today.toString() }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            return evs.map { ev ->
                pool.submit<RaceResult> {
                    val d = LocalDate.parse(date(ev))
                    val acts = runCatching {
                        getArray("/athlete/$ath/activities", mapOf("oldest" to d.toString(), "newest" to d.plusDays(1).toString()))
                            .objects().filter { date(it) == d.toString() && it.optString("type").contains("Run", ignoreCase = true) }
                    }.getOrDefault(emptyList())
                    val act = acts.firstOrNull { it.optNum("paired_event_id")?.toLong() == ev.optLong("id") }
                        ?: acts.maxByOrNull { it.optNum("distance") ?: 0.0 }
                    val well = runCatching {
                        getArray("/athlete/$ath/wellness", mapOf("oldest" to d.minusDays(121).toString(), "newest" to d.minusDays(1).toString()))
                            .objects().mapNotNull { o -> o.optNum("ctl")?.let { c -> Triple(o.optString("id"), c, o.optNum("atl")) } }
                    }.getOrDefault(emptyList())
                    fun peak(days: Long) = well.filter { it.first >= d.minusDays(days).toString() }.maxOfOrNull { it.second }
                    val eve = well.maxByOrNull { it.first }
                    val elapsed = act?.optNum("elapsed_time"); val moving = act?.optNum("moving_time")
                    RaceResult(
                        date = d.toString(),
                        name = ev.optString("name").ifBlank { act?.optString("name") ?: "Race" },
                        category = ev.optString("category"),
                        distanceM = act?.optNum("distance") ?: ev.optNum("distance"),
                        seconds = if (elapsed != null && moving != null && elapsed <= moving * 1.1) elapsed else moving ?: elapsed,
                        avgHr = act?.optNum("average_heartrate"),
                        eveCtl = eve?.second, eveAtl = eve?.third,
                        peak60 = peak(60), peak90 = peak(90), peak120 = peak(120),
                    )
                }
            }.map { it.get() }.sortedBy { it.date }
        } finally {
            pool.shutdown()
        }
    }

    /** Dates of activities whose name marks a TT / race / CP test, from [oldest] to today (fetched a year at a time). */
    fun fetchTtDates(oldest: LocalDate, today: LocalDate = LocalDate.now()): List<String> = fetchActivityIndex(oldest, today).first

    /**
     * TT / race / CP-test dates plus the actual load, from [oldest] to today (a year at a time). The load is intervals.icu's own week
     * Load (its week row, Strava sessions included), keyed by the week's Monday; [Streaks] sums it for a week or a month.
     */
    fun fetchActivityIndex(oldest: LocalDate, today: LocalDate = LocalDate.now(), failed: MutableList<Pair<LocalDate, LocalDate>>? = null): Pair<List<String>, Map<String, Int>> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val tts = mutableListOf<String>()
        val loads = mutableMapOf<String, Int>()
        var from = oldest
        while (!from.isAfter(today)) {
            val to = minOf(from.plusYears(1).minusDays(1), today)
            val wk = runCatching { fetchWeekTotals(from, to) }.getOrNull()
            wk?.forEach { (mon, t) -> loads[mon] = t.load }
            // [failed]: chunks whose activities couldn't be read, so the caller can keep what it had cached for them
            if (runCatching {
                getArray("/athlete/$ath/activities", mapOf("oldest" to from.toString(), "newest" to to.plusDays(1).toString()))
                    .objects().forEach {
                        val d = date(it)
                        if (Streaks.isTtName(it.optString("name"))) tts += d
                        if (wk == null) loads[d] = (loads[d] ?: 0) + (it.optNum("icu_training_load") ?: 0.0).toInt()
                    }
            }.isFailure) failed?.add(from to to)
            from = to.plusDays(1)
        }
        return tts.distinct().sorted() to loads
    }

    /** Planned load per day (WORKOUT and race events) from [oldest] to [until]. */
    fun fetchPlannedLoads(oldest: LocalDate, until: LocalDate = LocalDate.now().plusDays(7)): Map<String, Int> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val out = mutableMapOf<String, Int>()
        var from = oldest
        while (!from.isAfter(until)) {
            val to = minOf(from.plusMonths(6).minusDays(1), until)
            runCatching {
                getArray("/athlete/$ath/events", mapOf("oldest" to from.toString(), "newest" to to.plusDays(1).toString()))
                    .objects().filter { val c = it.optString("category"); (c == "WORKOUT" || c.startsWith("RACE")) && it.optLong("id") !in BuildPending.hidden }
                    .forEach { val d = date(it); out[d] = (out[d] ?: 0) + (it.optNum("icu_training_load") ?: 0.0).toInt() }
            }
            from = to.plusDays(1)
        }
        return out
    }

    /** Fitness / Fatigue history from [oldest] to today (for the multi-year calendar). */
    fun fetchFitnessHistory(oldest: LocalDate, today: LocalDate = LocalDate.now()): List<Day> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        return getArray("/athlete/$ath/wellness", mapOf("oldest" to oldest.toString(), "newest" to today.toString()))
            .objects().mapNotNull { o ->
                val c = o.optNum("ctl") ?: return@mapNotNull null
                val a = o.optNum("atl") ?: return@mapNotNull null
                Day(o.optString("id"), c, a, load = o.optNum("ctlLoad"), rampRate = o.optNum("rampRate"), runEftp = runEftpOf(o))
            }.sortedBy { it.date }
    }

    /** Daily steps from intervals.icu wellness (synced from the watch): date → steps; days without a count are left out. Read-only. [updated]: also when intervals.icu last changed that day (date, steps, ISO time). */
    fun fetchSteps(oldest: LocalDate, newest: LocalDate, updated: ((String, Int, String) -> Unit)? = null): Map<String, Int> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val out = sortedMapOf<String, Int>()
        for (o in getArray("/athlete/$ath/wellness", mapOf("oldest" to oldest.toString(), "newest" to newest.toString(), "cols" to "id,steps,updated")).objects()) {
            val d = o.optString("id")
            val st = o.optNum("steps")?.takeIf { it > 0 } ?: continue
            if (d.length == 10) { out[d] = st.roundToInt(); if (!o.isNull("updated")) updated?.invoke(d, st.roundToInt(), o.optString("updated")) }
        }
        return out
    }

    /** The NOTE events called [name] ("Travel itinerary", or "Hikes" for [HikeStore]) from [start] to [end] (date, event id, description, version = updated time + text hash), oldest first. Read-only. */
    fun fetchItineraryNotes(start: LocalDate, end: LocalDate, name: String = TravelStore.NOTE_NAME): List<TravelSync.Note> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val arr = runCatching { getArray("/athlete/$ath/events", mapOf("oldest" to start.toString(), "newest" to end.toString(), "category" to "NOTE")) }
            .getOrElse { if (it is AuthException) throw it; getArray("/athlete/$ath/events", mapOf("oldest" to start.toString(), "newest" to end.toString())) }
        return arr.objects().filter { it.optString("category") == "NOTE" && it.optString("name").trim().equals(name, ignoreCase = true) && it.has("id") && !it.isNull("id") }
            .map {
                val text = if (it.isNull("description")) "" else it.optString("description")
                val upd = if (it.isNull("updated")) "" else it.optString("updated")
                TravelSync.Note(date(it), it.getLong("id"), text, "$upd#${text.hashCode()}")
            }
            .sortedBy { it.date }
    }

    /**
     * Plan widgets' risk line: the days from [start] to [end] with a planned Run workout, and the local start of every run activity
     * ("yyyy-MM-ddTHH:mm:ss"). Read-only (two GETs).
     */
    fun fetchRunDays(start: LocalDate, end: LocalDate): List<PlanCalc.DayRec> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val p = mapOf("oldest" to start.toString(), "newest" to end.plusDays(1).toString())
        val planned = getArray("/athlete/$ath/events", p).objects()
            .filter { it.optString("category") == "WORKOUT" && it.optString("type").contains("Run", ignoreCase = true) }
            .mapNotNull { runCatching { LocalDate.parse(date(it)) }.getOrNull() }
            .filter { !it.isBefore(start) && !it.isAfter(end) }
        val starts = getArray("/athlete/$ath/activities", p).objects()
            .filter { it.optString("type").contains("Run", ignoreCase = true) }
            .mapNotNull { it.optString("start_date_local").takeIf { s -> s.length >= 10 } }
        return PlanCalc.allDays(planned, starts)
    }

    /** Sets the run FTP in intervals.icu sport settings (only when you tap "Send" in Settings). */
    fun updateRunFtp(ftp: Int) {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val o = JSONObject(getText("/athlete/$ath", emptyMap()))
        val run = o.optJSONArray("sportSettings")?.objects().orEmpty()
            .firstOrNull { s -> s.optJSONArray("types")?.let { t -> (0 until t.length()).any { t.optString(it) == "Run" } } == true }
            ?: throw IOException("No Run sport settings found in intervals.icu")
        val id = run.opt("id")?.toString() ?: throw IOException("Run sport settings have no id")
        sendJson("PUT", "/athlete/$ath/sport-settings/${URLEncoder.encode(id, "UTF-8")}", JSONObject().put("ftp", ftp))
    }

    /** Sets one wellness field for a day in intervals.icu (used to correct an obviously wrong sleep value). */
    /** Changes a race's priority (RACE_A / RACE_B / RACE_C), only when you confirm it on the Race screen. */
    fun updateEventCategory(eventId: Long, category: String) {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        sendJson("PUT", "/athlete/$ath/events/$eventId", JSONObject().put("category", category))
    }

    /** Season starts (calendar events of category SEASON_START) over the last 8 years: (date, name), oldest first. Read-only. */
    fun fetchSeasons(today: LocalDate = LocalDate.now()): List<Pair<String, String>> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        return getArray("/athlete/$ath/events", mapOf("oldest" to today.minusYears(8).toString(), "newest" to today.plusDays(1).toString(), "category" to "SEASON_START"))
            .objects().filter { it.optString("category") == "SEASON_START" && date(it).isNotEmpty() }
            .map { date(it) to (if (it.isNull("name")) "" else it.optString("name")) }.sortedBy { it.first }
    }

    /** The "Coach notes" NOTE events in [start]..[end]: date → (event id, description). Read-only. */
    fun fetchCoachNotes(start: LocalDate, end: LocalDate): Map<String, Pair<Long, String>> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val out = linkedMapOf<String, Pair<Long, String>>()
        for (o in getArray("/athlete/$ath/events", mapOf("oldest" to start.toString(), "newest" to end.toString())).objects()) {
            if (o.optString("category") != "NOTE" || o.optString("name") != CoachNotes.NAME) continue
            val day = date(o)
            if (day.isEmpty() || day in out || !o.has("id") || o.isNull("id")) continue
            out[day] = o.getLong("id") to (if (o.isNull("description")) "" else o.optString("description"))
        }
        return out
    }

    /**
     * Writes the day's "Coach notes" note: creates it (POST) when [eventId] is null, else replaces its
     * description (PUT). The only event this app ever creates or edits besides a race's priority. Returns the event id.
     */
    fun saveCoachNote(date: String, eventId: Long?, description: String): Long {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        if (eventId == null) {
            val body = JSONObject().put("category", "NOTE").put("start_date_local", "${date}T00:00:00")
                .put("name", CoachNotes.NAME).put("description", description)
            return JSONObject(sendJson("POST", "/athlete/$ath/events", body)).getLong("id")
        }
        sendJson("PUT", "/athlete/$ath/events/$eventId", JSONObject().put("description", description))
        return eventId
    }

    /** A note on one day, after your yes (a hike's rating). Returns the event id. */
    fun createNote(date: String, name: String, text: String): Long {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        return JSONObject(sendJson("POST", "/athlete/$ath/events", JSONObject().put("category", "NOTE").put("start_date_local", "${date}T00:00:00").put("name", name).put("description", text))).getLong("id")
    }

    /** Hikes recorded between [from] and [to]: activity id and day. Read-only. */
    fun fetchHikes(from: LocalDate, to: LocalDate): List<Pair<String, LocalDate>> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        return getArray("/athlete/$ath/activities", mapOf("oldest" to from.toString(), "newest" to to.plusDays(1).toString(), "fields" to "id,type,start_date_local")).objects()
            .filter { it.optString("type") == "Hike" }.mapNotNull { o -> runCatching { o.getString("id") to LocalDate.parse(o.getString("start_date_local").take(10)) }.getOrNull() }
    }

    /** Up to about 60 points along an activity's track. Read-only; empty when it has none. */
    fun fetchTrack(id: String): List<LL> {
        val a = JSONObject(IcuHttp.request(creds, "GET", "$BASE/activity/${URLEncoder.encode(id, "UTF-8")}/map")).optJSONArray("latlngs") ?: return emptyList()
        val step = (a.length() / 60).coerceAtLeast(1)
        return (0 until a.length() step step).mapNotNull { a.optJSONArray(it) }.filter { it.length() >= 2 && !it.isNull(0) }.map { LL(it.getDouble(0), it.getDouble(1)) }
    }

    /**
     * Moves a planned session to [newDate], keeping its time of day from [startLocal]. Only ever called after you
     * confirm an option on the "Fit in a missed session" page.
     */
    fun moveEvent(eventId: Long, newDate: String, startLocal: String?) {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val time = startLocal?.takeIf { it.length > 11 && it[10] == 'T' }?.substring(11) ?: "00:00:00"
        sendJson("PUT", "/athlete/$ath/events/$eventId", JSONObject().put("start_date_local", "${newDate}T$time"))
    }

    /**
     * Changes a planned session's duration and workout text (its steps). Only ever called after you confirm a suggestion on the
     * "Fitness & fatigue" page; Undo calls it again with the original values.
     */
    fun updateEventDuration(eventId: Long, movingTimeSec: Int, description: String?) {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val body = JSONObject().put("moving_time", movingTimeSec)
        if (description != null) body.put("description", description)
        sendJson("PUT", "/athlete/$ath/events/$eventId", body)
    }

    /**
     * Adds a planned run (an easy run, a double or a copy of a missed test) to the calendar. Only ever called after you
     * confirm an option on the "Fit in a missed session" page. Returns the new event's id (kept so Undo can remove it).
     */
    fun createRunEvent(date: String, startMin: Int, name: String, minutes: Int, description: String): Long {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val start = String.format(java.util.Locale.US, "%sT%02d:%02d:00", date, startMin / 60, startMin % 60)
        val body = JSONObject().put("category", "WORKOUT").put("type", "Run").put("start_date_local", start)
            .put("name", name).put("moving_time", minutes * 60).put("description", description)
        return JSONObject(sendJson("POST", "/athlete/$ath/events", body)).getLong("id")
    }

    /**
     * Adds a planned ride (an indoor easy ride standing in for a double with no run window). Only called after you tap
     * "Add to intervals.icu" and confirm. [type] is "Ride" or "VirtualRide". Returns the new event's id.
     */
    fun createRideEvent(date: String, startMin: Int, name: String, minutes: Int, description: String, type: String = "Ride", indoor: Boolean = false): Long {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val start = String.format(java.util.Locale.US, "%sT%02d:%02d:00", date, startMin / 60, startMin % 60)
        val body = JSONObject().put("category", "WORKOUT").put("type", type).put("start_date_local", start)
            .put("name", name).put("moving_time", minutes * 60).put("description", description)
        if (indoor) body.put("indoor", true)
        return JSONObject(sendJson("POST", "/athlete/$ath/events", body)).getLong("id")
    }

    /**
     * Adds a planned Walk or Hike with heart-rate steps (description like "- 60m 40-50% HR") so intervals.icu counts its load.
     * Only called after you tap "Add to intervals.icu" and confirm. [type] is "Walk" or "Hike". Returns the new event's id.
     */
    fun createWalkEvent(date: String, startMin: Int, name: String, minutes: Int, description: String, type: String = "Walk"): Long {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val start = String.format(java.util.Locale.US, "%sT%02d:%02d:00", date, startMin / 60, startMin % 60)
        val body = JSONObject().put("category", "WORKOUT").put("type", type).put("start_date_local", start)
            .put("name", name).put("moving_time", minutes * 60).put("description", description)
        return JSONObject(sendJson("POST", "/athlete/$ath/events", body)).getLong("id")
    }

    // ---------------------------------------------------------------- Build page: reads, then the two writes (new events; Undo / Remove deletes via deleteEvent)

    /** Planned workouts and races from [start] to [end] as intervals.icu has them (raw JSON), for the Build page. Read-only. */
    fun fetchBuildEvents(start: LocalDate, end: LocalDate): List<JSONObject> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        return getArray("/athlete/$ath/events", mapOf("oldest" to start.toString(), "newest" to end.toString()))
            .objects().filter { val c = it.optString("category"); c == "WORKOUT" || c.startsWith("RACE") }
    }

    /** Runs from [oldest] to [today]: id, date, name, time, distance, load. Read-only. */
    fun fetchBuildHistory(oldest: LocalDate, today: LocalDate): List<MileageBuild.HistRun> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        return getArray("/athlete/$ath/activities", mapOf("oldest" to oldest.toString(), "newest" to today.plusDays(1).toString()))
            .objects().filter { it.has("start_date_local") && !it.has("_note") && it.optString("type").contains("Run", ignoreCase = true) }
            .map {
                MileageBuild.HistRun(
                    it.optString("id"), date(it), if (it.isNull("name")) "" else it.optString("name"), it.optString("type"),
                    (it.optNum("moving_time") ?: 0.0).toInt(), it.optNum("distance") ?: 0.0, it.optNum("icu_training_load") ?: 0.0,
                )
            }
    }

    /** The work laps (time, distance) of one activity, from its intervals. Read-only. */
    fun fetchWorkLaps(activityId: String): List<MileageBuild.Lap> {
        val o = getObject("/activity/${URLEncoder.encode(activityId, "UTF-8")}/intervals")
        return o.optJSONArray("icu_intervals")?.objects().orEmpty().mapNotNull { iv ->
            val type = iv.optString("type")
            if (type.isNotEmpty() && !type.equals("WORK", ignoreCase = true)) return@mapNotNull null
            val secs = iv.optNum("moving_time") ?: iv.optNum("elapsed_time") ?: return@mapNotNull null
            val dist = iv.optNum("distance") ?: ((iv.optNum("average_speed") ?: 0.0) * secs)
            if (secs < 90 || dist <= 0) null else MileageBuild.Lap(secs, dist)
        }
    }

    /**
     * Adds one planned run built by the Build page (a copy of an original workout with minutes added). Only ever called after you tap
     * "Push" and confirm. Never touches an existing event. Returns the new event's id (kept so Undo can delete exactly it).
     */
    fun createBuildEvent(e: MileageBuild.NewEvent): Long {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val body = JSONObject().put("category", "WORKOUT").put("type", e.type).put("start_date_local", e.startLocal)
            .put("name", e.name).put("moving_time", e.movingSec)
        if (e.description != null) body.put("description", e.description)
        else if (e.workoutDoc != null) body.put("workout_doc", JSONObject(e.workoutDoc))
        return JSONObject(sendJson("POST", "/athlete/$ath/events", body)).getLong("id")
    }

    /** A planned event's description (its workout text), or null. */
    fun eventDescription(eventId: Long): String? = runCatching {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        getObject("/athlete/$ath/events/$eventId").optString("description").takeIf { it.isNotBlank() }
    }.getOrNull()

    /**
     * Today's bike check (19:00): planned Ride events on [date] (full JSON) and whether any ride activity was done that day (Ride, VirtualRide,
     * EBikeRide, other cycling types, and any activity paired with one of the day's rides, however late it synced).
     */
    fun bikeDay(date: String): Pair<List<JSONObject>, Boolean> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val ev = getArray("/athlete/$ath/events", mapOf("oldest" to date, "newest" to date)).objects()
            .filter { it.optString("category") == "WORKOUT" && it.optString("type").contains("Ride", true) }
        val acts = getArray("/athlete/$ath/activities", mapOf("oldest" to date, "newest" to date)).objects()
        val rideIds = ev.map { it.optLong("id") }.toSet()
        val done = acts.any { BikeCore.isRide(it.optString("type")) || it.optLong("paired_event_id", -1L) in rideIds }
        return ev to done
    }

    /** Whether the event is still on the calendar (404 = gone). */
    fun eventExists(eventId: Long): Boolean {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        return IcuHttp.request(creds, "GET", "/athlete/$ath/events/$eventId", okOn404 = true).isNotBlank()
    }

    /** Re-creates a deleted planned event from its saved JSON (the Restore button). Returns the new id. */
    fun restoreEvent(o: JSONObject): Long {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val body = EventFields.restoreBody(o)
        return JSONObject(sendJson("POST", "/athlete/$ath/events", body)).getLong("id")
    }

    /** Deletes an event (404: already gone, which counts as done). Only used by Undo, the agreed 7pm bike rule and explicit taps. */
    fun deleteEvent(eventId: Long) {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        IcuHttp.request(creds, "DELETE", "/athlete/$ath/events/$eventId", okOn404 = true)
    }

    private fun sendJson(method: String, path: String, body: JSONObject): String = IcuHttp.request(creds, method, path, body)

    data class HrPower(val cp: Double?, val lthr: Double?, val watts: List<Double?>, val hr: List<Double?>)

    /** One run's CP (icu_ftp), LTHR and its 1-s power and heart-rate streams (read only; the LT watch). */
    fun fetchHrPower(activityId: String): HrPower {
        val id = URLEncoder.encode(activityId, "UTF-8")
        val a = getObject("/activity/$id")
        val st = getArray("/activity/$id/streams", mapOf("types" to "watts,heartrate")).objects()
        fun one(t: String): List<Double?> = st.firstOrNull { it.optString("type") == t }?.optJSONArray("data")?.let { arr ->
            (0 until arr.length()).map { if (arr.isNull(it)) null else arr.optDouble(it).takeUnless { v -> v.isNaN() } } } ?: emptyList()
        return HrPower(a.optNum("icu_ftp")?.takeIf { it > 0 }, a.optNum("lthr")?.takeIf { it > 100 }, one("watts"), one("heartrate"))
    }

    /** Every calendar event (workouts, notes, races) for [start]..[end], raw (read only; the calendar). */
    fun fetchEventsRaw(start: LocalDate, end: LocalDate, /** Adds the targets in watts / bpm (only for showing: never written back). */ resolve: Boolean = false): List<JSONObject> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        return getArray("/athlete/$ath/events", mapOf("oldest" to start.toString(), "newest" to end.plusDays(1).toString()) + (if (resolve) mapOf("resolve" to "true") else emptyMap())).objects()
            .filter { it.optString("start_date_local").take(10) in start.toString()..end.toString() && it.optLong("id") !in BuildPending.hidden }
    }

    /** Completed activities for [start]..[end], raw (read only; the calendar). */
    fun fetchActivitiesRaw(start: LocalDate, end: LocalDate): List<JSONObject> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        return getArray("/athlete/$ath/activities", mapOf("oldest" to start.toString(), "newest" to end.plusDays(1).toString())).objects()
            .filter { it.optString("start_date_local").take(10) in start.toString()..end.toString() }
    }

    /** intervals.icu's own week rows (athlete-summary) for [start]..[end] (read only; the calendar's week cards). */
    fun fetchSummaryWeeks(start: LocalDate, end: LocalDate): List<JSONObject> = summaryRows(start, end)

    /** Wellness records for [oldest]..[newest] (read only; the food check). */
    fun fetchWellnessRange(oldest: LocalDate, newest: LocalDate): List<JSONObject> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val arr = getArray("/athlete/$ath/wellness", mapOf("oldest" to oldest.toString(), "newest" to newest.toString()))
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }

    /** One day's wellness record (an empty object when intervals.icu has none). */
    fun fetchWellnessDay(date: String): JSONObject {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val s = IcuHttp.request(creds, "GET", "$BASE/athlete/$ath/wellness/${URLEncoder.encode(date, "UTF-8")}", okOn404 = true)
        return if (s.isBlank()) JSONObject() else JSONObject(s)
    }

    fun updateWellness(date: String, fields: JSONObject) {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        sendJson("PUT", "/athlete/$ath/wellness/${URLEncoder.encode(date, "UTF-8")}", fields)
    }

    private fun getText(path: String, params: Map<String, String>): String {
        val query = params.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
        return IcuHttp.request(creds, "GET", "$BASE$path?$query")
    }

    private fun getObject(path: String): JSONObject {
        return JSONObject(IcuHttp.request(creds, "GET", "$BASE$path"))
    }

    /** Running FTP from the athlete's sport settings (used to turn %FTP steps into watts). */
    private var runFtp: Double? = null

    /** Weight on the athlete profile (used when wellness has none). */
    private var athleteWeight: Double? = null

    private fun fetchRunFtp(@Suppress("UNUSED_PARAMETER") ath: String): Double? = runCatching {
        val o = athleteInfo ?: throw IOException("athlete not read")
        athleteWeight = o.optNum("icu_weight")?.takeIf { it > 25 } ?: o.optNum("weight")?.takeIf { it > 25 }
        val ss = o.optJSONArray("sportSettings")?.objects().orEmpty()
        ss.firstOrNull { s -> s.optJSONArray("types")?.let { t -> (0 until t.length()).any { t.optString(it).contains("Run") } } == true }
            ?.optNum("ftp")?.takeIf { it > 50 }
    }.getOrNull()

    /** CP from the 90-day power curve: 2-parameter model from the best 3-min and 12-min powers. */
    private fun fetchCurveCp(ath: String): Double? {
        val text = getText("/athlete/$ath/power-curves", mapOf("type" to "Run", "curves" to "90d"))
        val root = org.json.JSONTokener(text).nextValue()
        val curves = when (root) {
            is JSONObject -> root.optJSONArray("list")?.objects() ?: listOf(root)
            is JSONArray -> root.objects()
            else -> emptyList()
        }
        for (cv in curves) {
            val secs = cv.optJSONArray("secs") ?: continue
            val watts = cv.optJSONArray("watts") ?: cv.optJSONArray("values") ?: continue
            fun at(t: Int): Double? {
                var bi = -1; var bd = Int.MAX_VALUE
                for (k in 0 until minOf(secs.length(), watts.length())) {
                    val dd = abs(secs.optInt(k) - t); if (dd < bd) { bd = dd; bi = k }
                }
                return if (bi >= 0 && bd <= t / 10) watts.optDouble(bi).takeIf { !it.isNaN() && it > 50 } else null
            }
            val p3 = at(180) ?: continue
            val p12 = at(720) ?: continue
            val cp = (p12 * 720 - p3 * 180) / (720 - 180)
            if (cp in 80.0..700.0) return cp
        }
        return null
    }

    /** Turns an intervals.icu workout_doc into a short line of steps with power targets. */
    private fun stepsText(doc: JSONObject): String {
        val ftp = runFtp
        fun dur(s: Int) = if (s >= 60) "${(s + 30) / 60}′" else "${s}″"
        fun target(st: JSONObject): String {
            val hr = st.optJSONObject("hr")
            if (st.optJSONObject("power") == null && hr != null) {
                val lo = hr.optNum("start") ?: hr.optNum("value"); val hi = hr.optNum("end")
                return when { lo == null -> "easy"; hi == null || hi == lo -> "${lo.roundToInt()}% HR"; else -> "${lo.roundToInt()}–${hi.roundToInt()}% HR" }
            }
            val p = st.optJSONObject("power") ?: return st.optString("text").takeIf { it.isNotBlank() }?.take(24) ?: "easy"
            val units = p.optString("units")
            val lo = p.optNum("start") ?: p.optNum("value")
            val hi = p.optNum("end") ?: lo
            if (lo == null) return "easy"
            fun w(v: Double) = if (units.contains("%") || units.contains("ftp", true)) ftp?.let { (v / 100 * it).roundToInt() } else v.roundToInt()
            val a = w(lo); val b = w(hi ?: lo)
            return if (a == null || b == null) "${lo.roundToInt()}–${(hi ?: lo).roundToInt()}% FTP"
            else if (a == b) "$a W" else "$a–$b W"
        }
        fun render(arr: JSONArray?): List<String> = (0 until (arr?.length() ?: 0)).mapNotNull { i ->
            val st = arr!!.optJSONObject(i) ?: return@mapNotNull null
            val reps = st.optInt("reps", 0)
            val inner = st.optJSONArray("steps")
            if (inner != null && inner.length() > 0) {
                val body = render(inner).joinToString(" · ")
                if (reps > 1) "$reps× ($body)" else body
            } else {
                val d = st.optInt("duration", 0)
                val dist = st.optNum("distance") ?: 0.0
                val t = target(st)
                val tag = if (st.optBoolean("warmup")) "WU " else if (st.optBoolean("cooldown")) "CD " else ""
                val len = if (dist > 0 && st.optJSONObject("power") != null && dist > 1000) Fmt.distShort(dist) else if (d > 0) dur(d) else ""
                if (len.isNotEmpty()) "$tag$len @ $t" else "$tag$t"
            }
        }
        return render(doc.optJSONArray("steps")).joinToString(" · ")
    }

    /** A done gym row shows what was done: the paired activity's own name when it is a real one and differs from the event's. Runs keep the event name. */
    private fun doneGymName(e: JSONObject, done: JSONObject?): String? {
        if (done == null) return null
        val type = e.optString("type").ifBlank { done.optString("type") }
        if (!type.contains("Weight", true)) return null
        val n = done.optString("name").trim()
        if (n.isBlank() || done.isNull("name") || n.equals(e.optString("name").trim(), true)) return null
        if (GymLink.isPlaceholder(Workout(n, done.optString("type"), 0, 0, 0.0, WorkoutStatus.DONE))) return null
        return n
    }

    /** Unlinked done runs / rides matched to the day's unlinked planned workout of the same sport ([SoftPair]); event id → activity. */
    private fun softPairs(events: List<JSONObject>, activities: List<JSONObject>): Map<Long, JSONObject> {
        val eventIds = events.map { it.optLong("id") }.toSet()
        val linkedActs = activities.filter { a -> a.optNum("paired_event_id")?.toLong()?.let { it in eventIds } == true }.map { it.optString("id") }.toSet()
        val linkedEvents = activities.mapNotNull { it.optNum("paired_event_id")?.toLong() }.toSet()
        val evs = events.map { SoftPair.Ev(it.optLong("id"), date(it), it.optString("type"), it.optString("name"), it.optString("description"), it.optString("start_date_local"), it.optString("category")) }
        val acts = activities.map { SoftPair.Act(it.optString("id"), date(it), it.optString("type"), it.optString("start_date_local")) }
        val byId = activities.associateBy { it.optString("id") }
        return SoftPair.pairs(evs, acts, linkedEvents, linkedActs).mapNotNull { (e, a) -> byId[a]?.let { e to it } }.toMap()
    }

    /** Planned events (marked done when an activity is paired with them, or matched by [softPairs]) + unplanned completed activities. */
    private fun merge(events: List<JSONObject>, activities: List<JSONObject>): List<Workout> {
        val activityByEvent = activities.mapNotNull { a ->
            a.optNum("paired_event_id")?.toLong()?.let { it to a }
        }.toMap() + softPairs(events, activities) + pairedByEvent(events, activities)
        val used = mutableSetOf<String>()
        val out = mutableListOf<Workout>()
        for (e in events) {
            val done = activityByEvent[e.optLong("id")]
            if (done != null) used += done.optString("id")
            val src = done ?: e
            out += Workout(
                name = doneGymName(e, done) ?: e.optString("name").ifBlank { e.optString("type", "Workout") },
                type = e.optString("type").ifBlank { src.optString("type") },
                seconds = (src.optNum("moving_time") ?: 0.0).toInt(),
                load = (src.optNum("icu_training_load") ?: 0.0).toInt(),
                distanceM = src.optNum("distance") ?: 0.0,
                status = when {
                    done != null -> WorkoutStatus.DONE
                    e.optString("category").startsWith("RACE") -> WorkoutStatus.RACE
                    else -> WorkoutStatus.PLANNED
                },
                date = date(e),
                plannedLoad = (e.optNum("icu_training_load") ?: 0.0).toInt(),
                steps = e.optJSONObject("workout_doc")?.let { stepsText(it) }?.takeIf { it.isNotBlank() },
                activityId = done?.optString("id")?.takeIf { it.isNotBlank() },
                eventId = e.optLong("id", 0L).takeIf { it > 0 },
                startLocal = e.optString("start_date_local").takeIf { it.isNotBlank() },
                hasDescription = done != null && done.optString("description").isNotBlank() && !done.isNull("description"),
                plannedSeconds = (e.optNum("moving_time") ?: 0.0).toInt(),
                plannedDistanceM = (e.optNum("distance") ?: e.optNum("distance_target"))?.takeIf { it > 0 },
                manual = done?.optString("source") == "MANUAL",
                stepTargets = if (done == null && e.optString("type").contains("Run", true)) ExpDist.encode(ExpDist.targets(e.optJSONObject("workout_doc"))) else null,
                doneName = done?.optString("name")?.trim()?.takeIf { it.isNotBlank() && !done.isNull("name") && it != e.optString("name").trim() },
            )
        }
        for (a in activities) {
            if (a.optString("id") in used) continue
            out += Workout(
                name = a.optString("name").ifBlank { a.optString("type", "Activity") },
                type = a.optString("type"),
                seconds = (a.optNum("moving_time") ?: 0.0).toInt(),
                load = (a.optNum("icu_training_load") ?: 0.0).toInt(),
                distanceM = a.optNum("distance") ?: 0.0,
                status = WorkoutStatus.DONE,
                date = date(a),
                activityId = a.optString("id").takeIf { it.isNotBlank() },
                startLocal = a.optString("start_date_local").takeIf { it.isNotBlank() },
                hasDescription = a.optString("description").isNotBlank() && !a.isNull("description"),
                manual = a.optString("source") == "MANUAL",
            )
        }
        return out.sortedBy { it.date }
    }

    /**
     * Steps the Fitness (42-day) and Fatigue (7-day) exponential averages forward one day at a time, feeding in planned load
     * ([fit] for Fitness, [fat] for Fatigue, both already weighted per sport). [start] is intervals.icu's row for [today], which
     * already counts today's planned sessions, so the stepping starts the day after. Returns end-of-day (ctl, atl) per date.
     */
    private fun project(
        start: Day?, today: LocalDate, fit: Map<String, Double>, fat: Map<String, Double>, until: LocalDate,
    ): Map<String, Pair<Double, Double>> {
        if (start == null) return emptyMap()
        var ctl = start.ctl
        var atl = start.atl
        val out = mutableMapOf(today.toString() to (ctl to atl))
        var d = today.plusDays(1)
        while (!d.isAfter(until)) {
            val n = LoadModel.step(ctl, atl, fit[d.toString()] ?: 0.0, fat[d.toString()] ?: 0.0)
            ctl = n.first; atl = n.second
            out[d.toString()] = ctl to atl
            d = d.plusDays(1)
        }
        return out
    }

    /** Trends (read only): intervals.icu's daily load (wellness ctlLoad) and run distance per day (m) for [start]..[end]. */
    fun fetchTrend(start: LocalDate, end: LocalDate): Pair<Map<LocalDate, Double>, Map<LocalDate, Double>> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        val p = mapOf("oldest" to start.toString(), "newest" to end.toString())
        val loads = getArray("/athlete/$ath/wellness", p).objects().mapNotNull { o ->
            val d = runCatching { LocalDate.parse(o.optString("id")) }.getOrNull() ?: return@mapNotNull null
            o.optNum("ctlLoad")?.let { d to it }
        }.toMap()
        val runs = HashMap<LocalDate, Double>()
        getArray("/athlete/$ath/activities", p).objects().filter { it.optString("type").contains("Run", true) && !it.has("_note") }.forEach { o ->
            val d = runCatching { LocalDate.parse(date(o)) }.getOrNull() ?: return@forEach
            o.optNum("distance")?.takeIf { it > 0 }?.let { runs[d] = (runs[d] ?: 0.0) + it }
        }
        return loads to runs
    }

    private fun date(o: JSONObject) = o.optString("start_date_local").take(10)

    /** Run eFTP from a wellness row's sportInfo (what intervals.icu shows as the Run eFTP on that day). */
    private fun runEftpOf(o: JSONObject): Double? =
        o.optJSONArray("sportInfo")?.objects()?.firstOrNull { it.optString("type") == "Run" }?.optNum("eftp")?.takeIf { it > 50 }

    /** intervals.icu's own Fitness (ctl) per day from [from] to [until]; future days are its projection from the planned workouts. */
    fun fitnessDays(from: LocalDate, until: LocalDate): List<Pair<String, Double>> {
        val ath = URLEncoder.encode(creds.athleteId, "UTF-8")
        return getArray("/athlete/$ath/wellness", mapOf("oldest" to from.toString(), "newest" to until.toString(), "cols" to "id,ctl"))
            .objects().mapNotNull { o -> o.optNum("ctl")?.let { o.optString("id") to it } }.sortedBy { it.first }
    }

    private fun getArray(path: String, params: Map<String, String>): JSONArray {
        val query = params.entries.joinToString("&") {
            "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}"
        }
        return JSONArray(IcuHttp.request(creds, "GET", "$BASE$path?$query", notFoundText = "Athlete not found (HTTP 404) – check the athlete ID"))
    }

    companion object {
        private const val BASE = "https://intervals.icu/api/v1"
    }
}

/** Reads the monthly SubT medians that the repo's GitHub Action keeps in data.json. */
object SubtApi {
    const val DATA_URL = "https://raw.githubusercontent.com/Sayujr/subt-projection/main/data.json"
    const val PAGE_URL = "https://sayujr.github.io/subt-projection/"

    fun fetch(today: LocalDate = LocalDate.now()): SubtData {
        val conn = Net.open(URL(DATA_URL))
        val body = try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 25_000
            if (conn.responseCode !in 200..299) throw IOException("SubT data returned HTTP ${conn.responseCode}")
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
        val o = JSONObject(body)
        val laps = o.optJSONArray("all_repeats")?.objects().orEmpty()
        val hrByMonth = laps.groupBy { it.optString("date").take(7) }
            .mapValues { (_, l) -> l.mapNotNull { x -> x.optDouble("hr").takeIf { !it.isNaN() && it > 0 } }.sorted() }
            .mapValues { (_, v) -> if (v.isEmpty()) null else if (v.size % 2 == 1) v[v.size / 2] else (v[v.size / 2 - 1] + v[v.size / 2]) / 2 }
        val monthly = o.getJSONArray("monthly").objects().map {
            SubtMonth(
                it.getString("date").take(7), it.getDouble("pace"), it.optInt("n"), it.optBoolean("is_outlier"),
                hrByMonth[it.getString("date").take(7)],
            )
        }.sortedBy { it.month }
        val cutoff = today.minusDays(30).toString()
        return SubtData(
            fetchedAt = System.currentTimeMillis(),
            months = monthly,
            lapsLast30d = laps.count { it.optString("date") >= cutoff },
            lastLapDate = laps.maxOfOrNull { it.optString("date") } ?: "",
        )
    }
}

private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

/** Number field or null when missing / JSON null / not a number. */
private fun JSONObject.optNum(key: String): Double? {
    if (!has(key) || isNull(key)) return null
    val v = optDouble(key)
    return if (v.isNaN()) null else v
}

/** All network access goes through here; tests switch it off so screens render from sample data. */
object Net {
    @Volatile var offline = false
    fun open(url: URL): HttpURLConnection {
        if (offline) throw IOException("offline (test)")
        DebugLog.started()
        return url.openConnection() as HttpURLConnection
    }
}

/** How far the calendar is fetched and projected: the whole plan, not just the next race. */
object PlanHorizon {
    const val MIN_DAYS = 112

    /** Fetch planned events up to the next A race, but at least [MIN_DAYS] (16 weeks) from [today]. */
    fun fetchTo(today: LocalDate, nextARace: LocalDate?): LocalDate =
        listOfNotNull(today.plusDays(MIN_DAYS.toLong()), nextARace?.takeIf { it.isAfter(today) }).max()

    /** Last day (today or later, within [fetchTo]) that has any planned event, or null when nothing is planned. */
    fun planEnd(today: LocalDate, eventDates: List<String>, fetchTo: LocalDate): LocalDate? =
        eventDates.mapNotNull { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }
            .filter { !it.isBefore(today) && !it.isAfter(fetchTo) }.maxOrNull()

    /** Project to the end of the plan, but at least to Sunday, two weeks out, and the last race within [fetchTo]. */
    fun projectTo(today: LocalDate, sunday: LocalDate, raceDates: List<LocalDate>, planEnd: LocalDate?, fetchTo: LocalDate): LocalDate =
        (listOf(sunday, today.plusDays(14)) + raceDates.filter { !it.isBefore(today) && !it.isAfter(fetchTo) } + listOfNotNull(planEnd)).max()
}
