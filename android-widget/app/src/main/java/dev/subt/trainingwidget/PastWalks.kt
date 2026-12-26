package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/**
 * Walks from steps for past days, pure (no Android), tested. The same rules as today's walk ([ProxyWalk]: 3,000 everyday steps and the
 * day's logged runs and walks taken off, 110 steps a minute, rounded down, 10 minutes or more), for each day from yesterday back to
 * [DAYS_BACK] days ago, with that day's steps (the lower of intervals.icu and Health Connect while Settings › Steps says so) and that day's
 * activities in intervals.icu. A day that already has the app's walk ([ProxyWalk.WALK_NAME]) in intervals.icu, or a local record of one
 * (added, still being added, or undone), is left out: a walk is never added twice, and an undone day is left alone.
 *
 * Normal days only offer Add / Add all. In travel mode, from [AUTO_FROM_HOUR] the morning refresh adds a past trip day on its own only when
 * every check of [autoWait] passes; any doubt and it waits for a tap.
 */
object PastWalks {
    const val DAYS_BACK = 7
    /** Travel mode adds past days on its own from this hour (local), in the background refresh. */
    const val AUTO_FROM_HOUR = 8

    /** One activity of the day in intervals.icu (type, name, moving time, and its start as a minute of the day when known). */
    data class Act(val type: String, val name: String, val seconds: Int, val startMin: Int? = null, /** The part after midnight of one that started the day before. */ val carried: Boolean = false,
                   /** Seconds from start to end, stops included (0: not known, the moving time is used). */ val elapsed: Int = 0) {
        val span: Int get() = maxOf(elapsed, seconds)
    }

    /**
     * [acts] with every run, walk or ride that goes past midnight split over its two days, so its steps are left out on both (a 23:38 run used
     * to look like a walk at 00:00 the next day). The app's own walks stay whole.
     */
    fun splitMidnight(acts: Map<LocalDate, List<Act>>): Map<LocalDate, List<Act>> {
        val out = HashMap<LocalDate, List<Act>>()
        for ((d, l) in acts) for (a in l) {
            val s = a.startMin
            val here = if (s == null) a.seconds else (24 * 60 - s) * 60
            if (s == null || a.span <= here || ProxyWalk.alreadyAdded(listOf(a.type to a.name))) { out[d] = out[d].orEmpty() + a; continue }
            val moved = (a.seconds.toLong() * here / a.span).toInt()
            out[d] = out[d].orEmpty() + a.copy(seconds = moved, elapsed = here)
            out[d.plusDays(1)] = listOf(a.copy(seconds = a.seconds - moved, startMin = 0, carried = true, elapsed = a.span - here)) + out[d.plusDays(1)].orEmpty()
        }
        return out
    }

    /**
     * One past day as read: [steps] the count the walk uses (null: no count), [acts] the day's activities in intervals.icu, [openRun] a
     * planned run that day not done, [recorded] the day is on hold (nothing offered), [timeline] its timed steps from Health Connect, [marks]
     * the walks the app wrote that day (added, being added, or undone).
     */
    data class Day(val date: LocalDate, val steps: Int?, val acts: List<Act>, val openRun: Boolean = false, val recorded: Boolean = false,
                   val timeline: WalkSplit.Timeline? = null, val marks: List<WalkSplit.Mark> = emptyList())

    /** A day whose walk is not in intervals.icu: [minutes] (rounded down), from [steps]. */
    data class Due(val date: LocalDate, val minutes: Int, val steps: Int) {
        val load: Int get() = ProxyWalk.load(minutes)
    }

    fun workouts(d: Day): List<Workout> = d.acts.map { Workout(it.name, it.type, it.seconds, 0, 0.0, WorkoutStatus.DONE, d.date.toString()) }

    /** The minutes of the day's logged activities (not the app's own walks), with room either side, to leave out of the split. */
    fun excluded(acts: List<Act>): List<Pair<Int, Int>> = acts.filter { it.startMin != null && it.seconds > 0 }.map { a ->
        val s = a.startMin ?: 0
        (s - WalkSplit.PAD_MIN) to (s + (a.span + 59) / 60 + WalkSplit.PAD_MIN)
    }

    /**
     * The walks still to add for [d], one per walk ([WalkSplit]): the daily rule's minutes (the app's own walks not counted) are the cap; the
     * day's Health Connect timeline splits them into walks when every logged run or walk that day has a start time (else one walk spread over
     * the day); the walks the app added (the local records [Day.marks], and the app's walks found in intervals.icu by name) and [skips] are left
     * out, and the rest fits in what the cap has left. [Day.recorded]: the day is on hold (nothing offered).
     */
    fun walks(d: Day, skips: List<WalkSplit.Skip> = emptyList()): List<WalkSplit.Walk> {
        if (d.recorded) return emptyList()
        val s = d.steps ?: return emptyList()
        val app = d.acts.filter { ProxyWalk.alreadyAdded(listOf(it.type to it.name)) }
        val other = d.acts.filter { a -> app.none { it === a } }
        val cap = ProxyWalk.proposal(s, workouts(d.copy(acts = other))) ?: return emptyList()
        val tl = d.timeline
        // a run or walk without a start time can't be taken out of the timeline: then no split (one walk spread over the day)
        val timesKnown = other.none { (it.type.contains("Run", ignoreCase = true) || ProxyWalk.isWalk(it.type)) && it.startMin == null && it.seconds > 0 }
        val stretches = if (tl != null && timesKnown) WalkSplit.stretches(tl, excluded(other)) else emptyList()
        return WalkSplit.offer(d.date, cap, stretches, tl?.source, d.marks, app.map { it.startMin to it.seconds / 60 }, skips)
            .sortedWith(compareBy({ it.startMin == null }, { it.startMin ?: 0 }))
    }

    /** The day's walks still to add as one total, or null: no step count, the app's walks already cover it, or under 10 minutes. */
    fun dueDay(d: Day, skips: List<WalkSplit.Skip> = emptyList()): Due? {
        val w = walks(d, skips)
        if (w.isEmpty()) return null
        return Due(d.date, w.sumOf { it.minutes }, d.steps ?: 0)
    }

    /** The past days due (yesterday back to [DAYS_BACK] days ago; today is [TravelWrites.proposal]'s), newest first. */
    fun due(days: List<Day>, today: LocalDate, skips: List<WalkSplit.Skip> = emptyList()): List<Due> =
        pastDays(days, today).mapNotNull { dueDay(it, skips) }.sortedByDescending { it.date }

    /** Yesterday back to [DAYS_BACK] days ago, one each. */
    fun pastDays(days: List<Day>, today: LocalDate): List<Day> =
        days.filter { it.date.isBefore(today) && !it.date.isBefore(today.minusDays(DAYS_BACK.toLong())) }.distinctBy { it.date }

    /** "Today", "Yesterday", or "Mon 14 Dec" (the list's day column). */
    fun listDay(d: LocalDate, today: LocalDate): String = when (d) { today -> "Today"; today.minusDays(1) -> "Yesterday"; else -> dayLabel(d) }

    // ---------------------------------------------------------------- travel: added on their own

    /** Why a due day waits for a tap instead of being added on its own ([NONE]: it may be added). */
    enum class Wait(val why: String) {
        NONE(""),
        TOO_EARLY("before 08:00"),
        NOT_TRAVEL("not a day of the trip"),
        NOT_FINISHED("the day isn't over"),
        NOT_SYNCED("the step count wasn't synced after the day ended"),
        NOT_READ("intervals.icu wasn't read after the day ended"),
        TOO_LONG("more than 4h of walking"),
        RUN_OPEN("a planned run that day is still open"),
        FLAGGED("Check steps: intervals.icu and Health Connect disagree that day"),
        HC_NOT_FRESH("Health Connect's count for that day isn't in yet"),
    }

    /** The moment [date] ended (local midnight after it), in ms. */
    fun endOf(date: LocalDate, zone: ZoneId): Long = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

    /**
     * Whether [due] may be added on its own (travel mode). Every one must hold, else it waits for a tap:
     *  - it is [AUTO_FROM_HOUR] or later ([nowHour]);
     *  - [tripDay]: the day is a travel day within the trip's dates;
     *  - the day is over (before [today]), the step count was synced after it ended ([stepsSyncedAt]) and the day's activities were read
     *    after it ended ([readAt]);
     *  - at most [ProxyWalk.AUTO_MAX_MINUTES] minutes;
     *  - no planned run that day is still open ([openRun]);
     *  - Check steps doesn't flag the day ([flagged]: intervals.icu and Health Connect differ, or unsure) and Health Connect's count for it
     *    is in when it is used ([hcDoubt]).
     */
    fun autoWait(due: Due, today: LocalDate, nowHour: Int, tripDay: Boolean, stepsSyncedAt: Long, readAt: Long, openRun: Boolean,
                 flagged: Boolean, hcDoubt: Boolean, zone: ZoneId = ZoneId.systemDefault()): Wait {
        val end = endOf(due.date, zone)
        return when {
            nowHour < AUTO_FROM_HOUR -> Wait.TOO_EARLY
            !tripDay -> Wait.NOT_TRAVEL
            !due.date.isBefore(today) -> Wait.NOT_FINISHED
            stepsSyncedAt < end -> Wait.NOT_SYNCED
            readAt < end -> Wait.NOT_READ
            due.minutes > ProxyWalk.AUTO_MAX_MINUTES || due.minutes < ProxyWalk.MIN_MINUTES -> Wait.TOO_LONG
            openRun -> Wait.RUN_OPEN
            flagged -> Wait.FLAGGED
            hcDoubt -> Wait.HC_NOT_FRESH
            else -> Wait.NONE
        }
    }

    /** Check steps flags [date]: intervals.icu and Health Connect differ that day (either way, or unsure). */
    fun flagged(rows: List<StepsCheck.Row>, date: LocalDate): Boolean = rows.any { it.date == date && it.state == StepsCheck.State.MISMATCH }

    /** A day within the trip's dates that travel mode counts as a travel day. */
    fun tripDay(date: LocalDate, tripStart: LocalDate?, tripEnd: LocalDate?, travelDay: Boolean): Boolean =
        travelDay && tripStart != null && tripEnd != null && !date.isBefore(tripStart) && !date.isAfter(tripEnd)

    // ---------------------------------------------------------------- texts

    /** "Mon 14 Dec". */
    fun dayLabel(d: LocalDate): String = Gym.dayLabel(d) + " " + d.month.getDisplayName(TextStyle.SHORT, Locale.US)

    /** "yesterday", or "Mon 14 Dec". */
    fun dayWord(d: LocalDate, today: LocalDate): String = if (d == today.minusDays(1)) "yesterday" else dayLabel(d)

    /** "walk 1h20 · load 12". */
    fun rowText(minutes: Int, load: Int = ProxyWalk.load(minutes)): String = "walk ${Fmt.dur(minutes)} · load $load"

    /** "3 days · load 36 not in intervals.icu" (today's walk so far included when [todayMin] is set). */
    fun header(due: List<Due>, todayMin: Int?): String {
        val n = due.size + if (todayMin != null) 1 else 0
        val load = due.sumOf { it.load } + (todayMin?.let { ProxyWalk.load(it) } ?: 0)
        return "$n day${if (n == 1) "" else "s"} · load $load not in intervals.icu"
    }

    /** "Add all 2 · load 30" (past days only; today waits for its count). */
    fun addAllText(due: List<Due>): String = "Add all ${due.size} · load ${due.sumOf { it.load }}"

    /** "3 walks added · load 34". */
    fun addedText(n: Int, load: Int): String = "$n walk${if (n == 1) "" else "s"} added · load $load"

    /** The Focus home line: "Added while away: 3 walks · load 34 ›". */
    fun awayLine(n: Int, load: Int): String = "Added while away: $n walk${if (n == 1) "" else "s"} · load $load ›"

    /** The Focus home line when nothing was added yet: "Walks from steps: 2 days to add · load 30 ›". */
    fun toAddLine(due: List<Due>): String = "Walks from steps: ${due.size} day${if (due.size == 1) "" else "s"} to add · load ${due.sumOf { it.load }} ›"

    /** One walk added on its own (for the morning notice). */
    data class Added(val date: LocalDate, val minutes: Int, val load: Int, val steps: Int)

    /** "Walk added for yesterday: 1h40 · load 15", or "3 walks added · load 34". */
    fun noticeTitle(added: List<Added>, today: LocalDate): String =
        if (added.size == 1) added[0].let { "Walk added for ${dayWord(it.date, today)}: ${Fmt.dur(it.minutes)} · load ${it.load}" }
        else addedText(added.size, added.sumOf { it.load })

    /** "from 22,410 steps · Undo", or "Sun 13 Dec 1h10 · Mon 14 Dec 1h05 · Tue 15 Dec 1h40 · Undo". */
    fun noticeText(added: List<Added>): String =
        if (added.size == 1) "from ${Steps.fmt(added[0].steps)} steps · Undo"
        else added.sortedBy { it.date }.joinToString(" · ") { "${dayLabel(it.date)} ${Fmt.dur(it.minutes)}" } + " · Undo"
}

/**
 * Walks from steps for past days on the phone: the last read of the days' activities in intervals.icu (read only, kept for the Today card),
 * the travel-mode morning add (with one notice, Undo), and the taps. Every write goes through [TravelWrites.addProxyWalk] (the same POST,
 * the same change-log record with Undo, never twice for a day) and [TravelWrites.undoProxy].
 */
object PastWalksRun {
    /** Notice: walks from steps added on their own for past days (with Undo). */
    const val NOTICE_ID = 119
    /** The background refresh reads the days again after this long (only while a day may be due). */
    const val MAX_AGE_MS = 20 * 60_000L
    /** Raised when what the kept list holds changes. */
    private const val VERSION = 2

    private fun sp(ctx: Context) = ctx.getSharedPreferences("past_walks", Context.MODE_PRIVATE)

    /** The last read: when, the window, each day's activities, the days with a planned run still open. */
    data class Cache(val at: Long, val from: LocalDate, val to: LocalDate, val acts: Map<LocalDate, List<PastWalks.Act>>, val openRun: Set<LocalDate>)

    fun cache(ctx: Context): Cache? {
        val raw = sp(ctx).getString("cache", null) ?: return null
        return runCatching { parse(raw) }.getOrNull()
    }

    fun parse(raw: String): Cache {
        val o = JSONObject(raw)
        // a list kept by an older version has no end times or midnight parts: read again
        require(o.optInt("v", 1) >= VERSION) { "older list" }
        val acts = HashMap<LocalDate, List<PastWalks.Act>>()
        val ao = o.getJSONObject("acts")
        for (k in ao.keys()) {
            val a = ao.getJSONArray(k)
            acts[LocalDate.parse(k)] = (0 until a.length()).map { i -> a.getJSONObject(i).let { PastWalks.Act(it.optString("t"), it.optString("n"), it.optInt("s"), if (it.has("m")) it.optInt("m") else null, it.optBoolean("c", false), it.optInt("e", 0)) } }
        }
        val op = o.getJSONArray("open")
        return Cache(o.getLong("at"), LocalDate.parse(o.getString("from")), LocalDate.parse(o.getString("to")), acts, (0 until op.length()).map { LocalDate.parse(op.getString(it)) }.toSet())
    }

    fun save(ctx: Context, c: Cache) { sp(ctx).edit().putString("cache", toJson(c)).apply() }

    fun toJson(c: Cache): String {
        val ao = JSONObject()
        for ((d, l) in c.acts) ao.put(d.toString(), JSONArray().apply { l.forEach { put(JSONObject().put("t", it.type).put("n", it.name).put("s", it.seconds).apply { it.startMin?.let { m -> put("m", m) }; if (it.carried) put("c", true); if (it.elapsed > 0) put("e", it.elapsed) }) } })
        val o = JSONObject().put("v", VERSION).put("at", c.at).put("from", c.from.toString()).put("to", c.to.toString()).put("acts", ao)
            .put("open", JSONArray().apply { c.openRun.forEach { put(it.toString()) } })
        return o.toString()
    }

    /** Reads the window's activities and planned runs from intervals.icu (read only) and keeps them. Blocking. */
    fun fetch(ctx: Context, creds: Credentials, today: LocalDate = LocalDate.now()): Cache {
        val from = today.minusDays(PastWalks.DAYS_BACK.toLong())
        // one day more, for a run that went past midnight into the first day
        val readFrom = from.minusDays(1)
        // the background refresh's own lists when they cover the window, else one events and one activities read
        val api = IcuApi(creds)
        val sharedEvents = RefreshShared.events(ctx, readFrom, today)
        val sharedActs = sharedEvents?.let { RefreshShared.activities(ctx, readFrom, today) }
        val (wk, rows) = if (sharedEvents != null && sharedActs != null) api.pastDaysOf(sharedEvents, sharedActs, readFrom, today) else api.fetchPastDays(readFrom, today)
        val acts = rows.mapNotNull { r -> runCatching { LocalDate.parse(r.date.take(10)) }.getOrNull()?.let { it to PastWalks.Act(r.type, r.name, r.seconds, WalkSplit.minuteOf(r.start), elapsed = r.elapsed) } }
            .groupBy({ it.first }, { it.second }).let { PastWalks.splitMidnight(it) }
        val open = wk.filter { it.type.contains("Run", ignoreCase = true) && it.status != WorkoutStatus.DONE }
            .mapNotNull { runCatching { LocalDate.parse(it.date.take(10)) }.getOrNull() }.toSet()
        val c = Cache(System.currentTimeMillis(), from, today, acts, open)
        save(ctx, c)
        DebugLog.decision(ctx, "walks from steps: read ${rows.size} activities of the last ${PastWalks.DAYS_BACK} days")
        return c
    }

    /** Whether a past day of the window may be due on its steps alone (an upper bound): otherwise intervals.icu isn't read at all. */
    fun anyCandidate(ctx: Context, today: LocalDate = LocalDate.now()): Boolean = (1..PastWalks.DAYS_BACK).any { k ->
        val d = today.minusDays(k.toLong())
        // per walk now: a day with one walk added may still have others, so only the steps decide
        StepsCheckRun.walkSteps(ctx, d)?.let { ProxyWalk.minutes(it, 0) >= ProxyWalk.MIN_MINUTES } ?: false
    }

    /** Background: reads the window again when a day may be due and the last read is older than [maxAgeMs] (or from another day). Blocking. */
    fun syncIfDue(ctx: Context, creds: Credentials, maxAgeMs: Long = MAX_AGE_MS) {
        val today = LocalDate.now()
        if (!anyCandidate(ctx, today)) return
        val c = cache(ctx)
        if (c != null && c.to == today && System.currentTimeMillis() - c.at in 0 until maxAgeMs) return
        fetch(ctx, creds, today)
    }

    /** The past days of the window that the last read covers (read after the day ended), with their steps and local records. */
    fun days(ctx: Context, today: LocalDate = LocalDate.now()): List<PastWalks.Day> {
        val c = cache(ctx) ?: return emptyList()
        val zone = ZoneId.systemDefault()
        return (1..PastWalks.DAYS_BACK).mapNotNull { k ->
            val d = today.minusDays(k.toLong())
            if (d.isBefore(c.from) || d.isAfter(c.to) || c.at < PastWalks.endOf(d, zone)) return@mapNotNull null
            PastWalks.Day(d, runCatching { StepsCheckRun.walkSteps(ctx, d) }.getOrNull(), c.acts[d].orEmpty(), d in c.openRun,
                timeline = runCatching { StepsCheckRun.timeline(ctx, d) }.getOrNull(), marks = runCatching { TravelWrites.marks(ctx, d) }.getOrDefault(emptyList()))
        }
    }

    /**
     * Today as the walks see it: the step count so far, the day's activities from the last read when it covers today and has at least what
     * the week shows as done (with start times: the split can leave runs out), else the week's (no start times: one walk spread over the day).
     */
    fun todayDay(ctx: Context, today: LocalDate = LocalDate.now()): PastWalks.Day {
        val s = Prefs.snapshot(ctx)
        val week = s?.week.orEmpty().filter { it.date == today.toString() && it.status == WorkoutStatus.DONE }
        val c = cache(ctx)
        val fromCache = c?.takeIf { it.to == today && System.currentTimeMillis() - it.at in 0 until 3 * MAX_AGE_MS }?.acts?.get(today)
        val acts = if (fromCache != null && fromCache.count { !it.carried } >= week.size) fromCache else fromCache.orEmpty().filter { it.carried } + week.map { PastWalks.Act(it.type, it.name, it.seconds) }
        return PastWalks.Day(today, runCatching { StepsCheckRun.walkSteps(ctx, today) }.getOrNull(), acts,
            timeline = runCatching { StepsCheckRun.timeline(ctx, today) }.getOrNull(), marks = runCatching { TravelWrites.marks(ctx, today) }.getOrDefault(emptyList()))
    }

    /** The past days due (each day's walks as one total, skips left out), newest first. */
    fun due(ctx: Context, today: LocalDate = LocalDate.now()): List<PastWalks.Due> = runCatching { PastWalks.due(days(ctx, today), today, skips(ctx)) }.getOrDefault(emptyList())

    /** The walks of one day still to add (skips left out). */
    fun walksOn(ctx: Context, date: LocalDate, today: LocalDate = LocalDate.now()): List<WalkSplit.Walk> = runCatching {
        val d = if (date == today) todayDay(ctx, today) else days(ctx, today).firstOrNull { it.date == date } ?: return@runCatching emptyList<WalkSplit.Walk>()
        PastWalks.walks(d, skips(ctx))
    }.getOrDefault(emptyList())

    /** Every walk still to add, today first, then newest first (by time within a day, the spread walk last). Skips left out. */
    fun walks(ctx: Context, today: LocalDate = LocalDate.now()): List<WalkSplit.Walk> = runCatching {
        val sk = skips(ctx)
        val todays = runCatching { PastWalks.walks(todayDay(ctx, today), sk) }.getOrDefault(emptyList())
        todays + PastWalks.pastDays(days(ctx, today), today).sortedByDescending { it.date }.flatMap { PastWalks.walks(it, sk) }
    }.getOrDefault(emptyList())

    /** The walks the app added in the window (today included unless [withToday] is false) and still in intervals.icu (not undone), newest first. */
    fun added(ctx: Context, today: LocalDate = LocalDate.now(), withToday: Boolean = false): List<FixLog.Rec> =
        ((if (withToday) 0 else 1)..PastWalks.DAYS_BACK).flatMap { k -> TravelWrites.recs(ctx, today.minusDays(k.toLong())) }

    // ---------------------------------------------------------------- skips (on the phone only)

    fun skips(ctx: Context): List<WalkSplit.Skip> = runCatching {
        val a = JSONArray(sp(ctx).getString("skips", "[]"))
        (0 until a.length()).mapNotNull { WalkSplit.Skip.decode(a.getString(it)) }
    }.getOrDefault(emptyList())

    private fun saveSkips(ctx: Context, l: List<WalkSplit.Skip>) {
        val keep = l.filter { !it.date.isBefore(LocalDate.now().minusDays(PastWalks.DAYS_BACK + 7L)) }.map { it.encode() }.distinct()
        sp(ctx).edit().putString("skips", JSONArray(keep).toString()).apply()
    }

    /** Skip: the walk is never offered again (nothing is written to intervals.icu). */
    fun skip(ctx: Context, w: WalkSplit.Walk) {
        saveSkips(ctx, skips(ctx) + WalkSplit.Skip.of(w))
        DebugLog.decision(ctx, "walks from steps: ${w.key} skipped")
    }

    /** Undo of a skip: the walk is offered again. */
    fun unskip(ctx: Context, w: WalkSplit.Walk) {
        val s = WalkSplit.Skip.of(w)
        saveSkips(ctx, skips(ctx).filter { it != s })
        DebugLog.decision(ctx, "walks from steps: ${w.key} offered again")
    }

    fun minutesOf(r: FixLog.Rec): Int = (r.after?.optInt("moving_time") ?: 0) / 60
    fun loadOf(r: FixLog.Rec): Int = r.after?.optInt("icu_training_load", ProxyWalk.load(minutesOf(r))) ?: ProxyWalk.load(minutesOf(r))

    // ---------------------------------------------------------------- travel: added on their own

    /**
     * Travel mode (real travel only, never in the preview), from 08:00 in the background refresh: adds each walk of a due past day of the
     * trip (one per walk, skipped walks never) when the day's total passes every check of [PastWalks.autoWait]; the others wait for a tap. One notice for what was added, with Undo (a write result: it
     * goes out in the days before a race too, neutrally; queued notices wait out quiet hours). Blocking.
     */
    fun autoAdd(ctx: Context, today: LocalDate = LocalDate.now(), now: LocalTime = LocalTime.now()) {
        if (now.hour < PastWalks.AUTO_FROM_HOUR || QuietHours.isQuiet(now)) return
        if (PreviewStore.active(ctx)) return
        if (!TravelStore.isTravelDay(ctx, today)) return
        val trip = TravelStore.trip(ctx) ?: return
        val creds = Prefs.credentials(ctx) ?: return
        runCatching { syncIfDue(ctx, creds) }.onFailure { DebugLog.error("walks from steps: past days not read", it) }
        val c = cache(ctx) ?: return
        val sk = skips(ctx)
        val byDay = PastWalks.pastDays(days(ctx, today), today).map { it to PastWalks.walks(it, sk) }.filter { it.second.isNotEmpty() }
        if (byDay.isEmpty()) return
        val rows = runCatching { StepsCheck.rows(StepsStore.all(ctx), StepsCheckRun.days(ctx), today, now.hour) }.getOrDefault(emptyList())
        val syncedAt = StepsStore.syncedAt(ctx)
        val added = ArrayList<PastWalks.Added>()
        val recs = ArrayList<FixLog.Rec>()
        for ((day, walks) in byDay.sortedBy { it.first.date }) {
            // the day's checks on its total (4h at most, …), then each walk on its own
            val d = PastWalks.Due(day.date, walks.sumOf { it.minutes }, day.steps ?: 0)
            val tripDay = PastWalks.tripDay(d.date, trip.start, trip.end, runCatching { TravelStore.isTravelDay(ctx, d.date) }.getOrDefault(false))
            val hcDoubt = runCatching { StepsCheckRun.hcDoubt(ctx, d.date) }.getOrDefault(true)
            val wait = PastWalks.autoWait(d, today, now.hour, tripDay, syncedAt, c.at, d.date in c.openRun, PastWalks.flagged(rows, d.date), hcDoubt)
            if (wait != PastWalks.Wait.NONE) {
                DebugLog.decision(ctx, "travel: walks from steps for ${d.date} not added on their own (${wait.why}): tap to add")
                continue
            }
            for (walk in walks) runCatching { TravelWrites.addWalk(ctx, walk, auto = true) }
                .onSuccess { rec -> val m = minutesOf(rec); added += PastWalks.Added(d.date, m, loadOf(rec), d.steps); recs += rec }
                .onFailure { DebugLog.error("travel: walk from steps ${walk.key} not added", it) }
        }
        if (recs.isEmpty()) return
        Notifier.post(ctx, Notifier.DAILY, NOTICE_ID, PastWalks.noticeTitle(added, today), PastWalks.noticeText(added), "HOME", undo = IcuUndo.fix(recs.map { it.id }))
    }

    // ---------------------------------------------------------------- foreground

    @Volatile private var busy = false
    @Volatile private var lastTry = 0L

    /** Foreground: reads the window again when a day may be due and the last read is old, then [done] on the main thread. */
    fun refreshAsync(a: Activity, done: () -> Unit) {
        if (busy || Net.offline) return
        val now = System.currentTimeMillis()
        if (now - lastTry < MAX_AGE_MS) return
        val creds = Prefs.credentials(a) ?: return
        busy = true; lastTry = now
        val app = a.applicationContext
        Thread {
            val before = cache(app)?.at
            try { runCatching { syncIfDue(app, creds) }.onFailure { DebugLog.error("walks from steps: past days not read", it) } } finally { busy = false }
            if (cache(app)?.at != before) a.runOnUiThread { if (!a.isFinishing) done() }
        }.start()
    }

    /** "added Wed 08:00". */
    fun addedAt(r: FixLog.Rec): String {
        val t = Instant.ofEpochMilli(r.at).atZone(ZoneId.systemDefault())
        return "added ${t.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)} ${String.format(Locale.US, "%02d:%02d", t.hour, t.minute)}"
    }
}
