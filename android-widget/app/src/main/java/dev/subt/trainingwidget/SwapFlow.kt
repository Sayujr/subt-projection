package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * The Android side of missed-session swaps: finds sessions that look missed or at risk, builds the engine's input from
 * the intervals.icu week and the forecast, remembers what you dismissed or applied, and (only after you confirm on the
 * swap page) writes to intervals.icu, with Undo.
 */
object SwapFlow {
    class Cand(val date: LocalDate, val workout: Workout, val trigger: Swaps.Trigger, val why: String?)

    class Pickable(val date: LocalDate, val workout: Workout)

    fun kindOf(w: Workout): Swaps.Kind = when {
        !w.type.contains("Run", ignoreCase = true) -> Swaps.Kind.OTHER
        w.status == WorkoutStatus.RACE -> Swaps.Kind.RACE
        else -> when (Weather.typeOf(w)) {
            Weather.RunType.TT -> Swaps.Kind.TT
            Weather.RunType.SUBT -> Swaps.Kind.WORKOUT
            Weather.RunType.LONG -> Swaps.Kind.LONG
            Weather.RunType.EASY -> Swaps.Kind.EASY
        }
    }

    fun minutesOf(w: Workout): Int = when {
        w.seconds > 0 -> (w.seconds / 60.0).roundToInt().coerceAtLeast(10)
        w.distanceM > 0 -> (w.distanceM / 1000.0 * 5.5).roundToInt().coerceAtLeast(10)
        else -> 60
    }

    fun sessionOf(w: Workout) = Swaps.Session(w.eventId, w.name, kindOf(w), minutesOf(w), w.startLocal)

    private fun dateOf(w: Workout): LocalDate? = runCatching { LocalDate.parse(w.date) }.getOrNull()

    /** Every planned (not done) session this week and the days after, as engine slots. */
    fun slots(ctx: Context): List<Swaps.Slot> =
        RunWindows.weekRuns(ctx).filter { it.status != WorkoutStatus.DONE }
            .mapNotNull { w -> dateOf(w)?.let { it to sessionOf(w) } }
            .groupBy({ it.first }, { it.second })
            .map { (d, ss) -> Swaps.Slot(d, ss) }

    /** Planned runs that could be marked as missed: from yesterday to a week ahead, with an event id so they can move. */
    fun pickable(ctx: Context): List<Pickable> {
        val today = LocalDate.now()
        return RunWindows.weekRuns(ctx)
            .filter { it.status == WorkoutStatus.PLANNED && it.eventId != null && kindOf(it) != Swaps.Kind.OTHER && kindOf(it) != Swaps.Kind.RACE }
            .mapNotNull { w -> dateOf(w)?.let { Pickable(it, w) } }
            .filter { !it.date.isBefore(today.minusDays(1)) && !it.date.isAfter(today.plusDays(8)) }
            .sortedWith(compareBy<Pickable>({ it.date }, { it.workout.name }))
    }

    /** Good windows per day from the run-window plans (a day with no forecast counts as 1). */
    fun winFn(ctx: Context, dbl: Int): (LocalDate) -> Swaps.DayWin {
        val today = LocalDate.now()
        val s = RwStore.load(ctx)
        val data = RunWindows.data(ctx)
        val plans = RunWindows.plans(ctx, today, 7).associateBy { it.date }
        val zone = ZoneId.systemDefault()
        val nowSec = System.currentTimeMillis() / 1000
        return { d: LocalDate ->
            val p = plans[d]
            if (p == null || data == null) Swaps.DayWin(1)
            else Swaps.goodWindows(p, s, data.suns, zone, dbl, if (d == today) nowSec else null)
        }
    }

    /** The options for one session (empty when nothing can be offered). */
    fun optionsFor(ctx: Context, date: LocalDate, w: Workout): List<Swaps.Option> {
        val slots = slots(ctx)
        val missed = sessionOf(w)
        val dbl = Swaps.doubleMinutes(slots, date)
        // the session being replaced doesn't count as the week's double
        val doubled = Prefs.snapshot(ctx)?.let { Doubles.of(it, LocalDate.now(), w.eventId) }.orEmpty()
        return Swaps.options(missed, date, slots, winFn(ctx, dbl), LocalDate.now()) { d -> !TravelStore.isTravelling(ctx, d) && !Doubles.weekTaken(d, doubled) }
    }

    // ---------------------------------------------------------------- what you have dealt with

    private fun sp(ctx: Context) = ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE)

    /** "applied" or "dismissed" once you have dealt with that session; null before. */
    fun state(ctx: Context, eventId: Long): String? = sp(ctx).getString("swap_state_$eventId", null)
    fun mark(ctx: Context, eventId: Long, st: String) { memo = null; sp(ctx).edit().putString("swap_state_$eventId", st).apply() }

    // ---------------------------------------------------------------- detection

    /** Sessions that look missed, or are at risk of being missed, that you haven't dealt with. Strongest first. */
    fun candidates(ctx: Context): List<Cand> {
        if (Prefs.credentials(ctx) == null) return emptyList()
        val week = RunWindows.weekRuns(ctx)
        // one draw of the Today page asks several times: worked out once per few seconds for the same plan
        val key = 31 * week.hashCode() + System.identityHashCode(RunWindows.data(ctx)); val now = System.currentTimeMillis()
        memo?.takeIf { it.key == key && now - it.at in 0..MEMO_MS && it.day == LocalDate.now() }?.let { return it.list }
        return work(ctx, week).also { memo = Memo(key, now, LocalDate.now(), it) }
    }

    private class Memo(val key: Int, val at: Long, val day: LocalDate, val list: List<Cand>)
    @Volatile private var memo: Memo? = null
    private const val MEMO_MS = 4_000L
    @Volatile private var logged = ""

    private fun work(ctx: Context, week: List<Workout>): List<Cand> {
        val today = LocalDate.now()
        val out = ArrayList<Cand>()
        fun eligible(date: LocalDate): Workout? {
            val w = Weather.plannedWorkout(week, date.toString()) ?: return null
            val id = w.eventId ?: return null
            val k = kindOf(w)
            if (k == Swaps.Kind.OTHER || k == Swaps.Kind.RACE) return null
            if (state(ctx, id) != null) return null
            if (Weather.runOf(week, date.toString()).done) return null
            return w
        }
        val y = today.minusDays(1)
        eligible(y)?.let { out += Cand(y, it, Swaps.Trigger.MISSED_YESTERDAY, null) }
        val s = RwStore.load(ctx)
        val plans = RunWindows.plans(ctx, today, 7)
        val nowMin = LocalTime.now().let { it.hour * 60 + it.minute }
        val p0 = plans.getOrNull(0)
        val wToday = eligible(today)
        if (wToday != null) {
            if (p0 != null && Swaps.isMissedNow(p0, nowMin)) {
                out += Cand(today, wToday, if (p0.passed) Swaps.Trigger.MISSED_PASSED else Swaps.Trigger.MISSED_LATE, null)
            } else if (p0 == null && nowMin >= 21 * 60) {
                out += Cand(today, wToday, Swaps.Trigger.MISSED_LATE, null)
            } else if (p0 != null) {
                val risk = Swaps.atRisk(p0, s)
                if (risk != null) out += Cand(today, wToday, Swaps.Trigger.AT_RISK, risk)
                else if (Swaps.isTight(p0)) out += Cand(today, wToday, Swaps.Trigger.TIGHT, p0.window?.let { "(" + Weather.range(it, ZoneId.systemDefault()) + ")" })
            }
        }
        for (i in 1..6) {
            val p = plans.getOrNull(i) ?: continue
            val why = Swaps.atRisk(p, s) ?: continue
            eligible(p.date)?.let { out += Cand(p.date, it, Swaps.Trigger.AT_RISK, why) }
        }
        val line = "swap suggestions: ${out.size} candidate(s)" + out.joinToString("") { " [${it.date} '${it.workout.name}' ${it.trigger}${it.why?.let { w -> ": $w" } ?: ""}]" }
        if (line != logged) { logged = line; DebugLog.decision(ctx, line) }   // only when it changed
        return out
    }

    private val MISSED = setOf(Swaps.Trigger.MISSED_YESTERDAY, Swaps.Trigger.MISSED_PASSED, Swaps.Trigger.MISSED_LATE)

    /** The one prompt for the Today card: missed first, then at-risk today / tomorrow, then a tight window today. */
    fun banner(ctx: Context): Cand? {
        val today = LocalDate.now()
        // missed sub-threshold sessions and long runs have their own card on top of Today ([Missed])
        val all = candidates(ctx).filterNot { it.trigger in MISSED && Missed.covers(it.workout) }
        return all.firstOrNull { it.trigger == Swaps.Trigger.MISSED_YESTERDAY || it.trigger == Swaps.Trigger.MISSED_PASSED || it.trigger == Swaps.Trigger.MISSED_LATE }
            ?: all.filter { it.trigger == Swaps.Trigger.AT_RISK && !it.date.isAfter(today.plusDays(1)) }.minByOrNull { it.date }
            ?: all.firstOrNull { it.trigger == Swaps.Trigger.TIGHT }
    }

    /** The prompt for one day's plan (any trigger), or null. */
    fun forDate(ctx: Context, date: LocalDate): Cand? = candidates(ctx).firstOrNull { it.date == date }

    // ---------------------------------------------------------------- applying (only from the confirm dialog) and undo

    class Mv(val id: Long, val from: String, val fromStart: String?, val to: String)
    class UndoRec(val day: String, val label: String, val moves: List<Mv>, val created: List<Long>, /** Its set in the change log. */ val set: String? = null) {
        fun toJson(): String = JSONObject().put("day", day).put("label", label)
            .put("moves", JSONArray().apply { moves.forEach { put(JSONObject().put("id", it.id).put("from", it.from).put("fromStart", it.fromStart ?: "").put("to", it.to)) } })
            .put("created", JSONArray().apply { created.forEach { put(it) } }).toString()
        companion object {
            fun fromJson(s: String?): UndoRec? = runCatching {
                val o = JSONObject(s ?: return null)
                val mv = o.getJSONArray("moves")
                val cr = o.getJSONArray("created")
                UndoRec(o.getString("day"), o.optString("label"),
                    (0 until mv.length()).map { val m = mv.getJSONObject(it); Mv(m.getLong("id"), m.getString("from"), m.optString("fromStart").ifEmpty { null }, m.getString("to")) },
                    (0 until cr.length()).map { cr.getLong(it) })
            }.getOrNull()
        }
    }

    /** Every swap or one-tap add that can still be undone (7 days), newest first; a copy saved by an older version of the app comes last. */
    fun undoRecs(ctx: Context): List<UndoRec> = IcuSets.groups(ctx, IcuSets.Owner.SWAP).map { g ->
        UndoRec(g.day, g.label, g.recs.filter { it.kind == FixLog.Kind.EVENT }.map { r ->
            Mv(r.target.toLongOrNull() ?: 0L, r.before?.optString("start_date_local").orEmpty().take(10), r.before?.optString("start_date_local"), r.after?.optString("start_date_local").orEmpty().take(10))
        }, g.recs.filter { it.kind == FixLog.Kind.EVENT_CREATED }.map { it.target.toLongOrNull() ?: 0L }, g.id)
    } + listOfNotNull(old(ctx))

    fun undoRec(ctx: Context): UndoRec? = undoRecs(ctx).firstOrNull()

    private fun old(ctx: Context): UndoRec? = UndoRec.fromJson(sp(ctx).getString("swap_undo", null))?.takeIf { UndoWindow.valid(it.day) }

    /** The easy power range of this week's own easy run ("61-65%"; that default when it has none), so an added run counts load like it. */
    fun weekEasyPct(ctx: Context, api: IcuApi): String {
        val ref = RunWindows.weekRuns(ctx).firstOrNull { it.eventId != null && it.status != WorkoutStatus.DONE && Weather.typeOf(it) == Weather.RunType.EASY }
        val desc = ref?.eventId?.let { api.eventDescription(it) }
        return desc?.let { Regex("""(\d{2,3})\s*-\s*(\d{2,3})\s*%""").find(it) }?.let { "${it.groupValues[1]}-${it.groupValues[2]}%" } ?: "61-65%"
    }

    /**
     * Workout text of an added easy run: 2 equal steps of half the time, in the plan's format with the easy heart-rate range of
     * Settings › Training targets and the power range [pct] ([EasyRunText]), then the note.
     */
    fun easyDocText(ctx: Context, minutes: Int, pct: String, note: String) =
        SessionRules.easyDoc(minutes, pct, note, RunTargetsStore.hrRange(ctx, RunTargets.Role.EASY), RunTargetsStore.mode(ctx))

    /** Workout text of a planned walk / hike: one heart-rate step (% of max HR), which is what makes intervals.icu count its load. */
    fun walkDoc(minutes: Int, hike: Boolean, note: String) = "- ${minutes}m ${if (hike) "50-60" else "40-50"}% HR\n\n$note"

    /** Where a partly applied option stopped: "day|signature|changes done". Valid the same day, for the same option. */
    private fun progressKey(opt: Swaps.Option, missedEventId: Long?): String =
        LocalDate.now().toString() + "|" + (missedEventId ?: 0L) + "|" + opt.changes.joinToString("|") { it.toString() }.hashCode()

    /** Changes done and the set they are in, when the same option stopped part-way today and was not undone since. */
    private fun savedProgress(ctx: Context, key: String): Pair<Int, String>? {
        val p = sp(ctx).getString("swap_progress", null)?.split("#")?.takeIf { it.size == 3 && it[0] == key } ?: return null
        val n = p[1].toIntOrNull()?.takeIf { it > 0 } ?: return null
        return if (IcuSets.groups(ctx, IcuSets.Owner.SWAP).any { it.id == p[2] }) n to p[2] else null
    }

    /**
     * Writes the option to intervals.icu, one change at a time (paced, 429 retried; see [IcuHttp]), each recorded with its old values
     * ([IcuSets]). If a change fails, what was already done stays, Undo covers it, and a [PartialApply] says how far it got; applying the
     * same option again carries on with the rest.
     */
    fun apply(ctx: Context, opt: Swaps.Option, missedName: String, missedEventId: Long?): String {
        PreviewAsk.check(ctx)
        val creds = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        val api = IcuApi(creds)
        val key = progressKey(opt, missedEventId)
        return IcuWriteLock.hold {
            val saved = savedProgress(ctx, key)
            val start = (saved?.first ?: 0).coerceAtMost(opt.changes.size)
            val set = saved?.second ?: IcuSets.newId(IcuSets.Owner.SWAP)
            // read before anything moves: a half-done swap can have two runs on a day for a moment
            if (start == 0) for (ch in opt.changes.filterIsInstance<Swaps.Change.AddDouble>()) Doubles.check(ctx, api, ch.date, without = missedEventId)
            // intervals.icu only counts load for planned runs written as workout steps ("- 35m 61-65%"),
            // so added runs copy the power range of this week's own easy run (default 61-65 % of CP)
            var easyPctCache: String? = null
            fun easyPct(): String = easyPctCache ?: weekEasyPct(ctx, api).also { easyPctCache = it }
            fun easyDoc(minutes: Int, note: String) = easyDocText(ctx, minutes, easyPct(), note)
            fun add(type: String, date: LocalDate, startMin: Int, name: String, minutes: Int, text: String) {
                IcuSets.create(ctx, creds, set, missedName, JSONObject().put("category", "WORKOUT").put("type", type)
                    .put("start_date_local", String.format(java.util.Locale.US, "%sT%02d:%02d:00", date, startMin / 60, startMin % 60))
                    .put("name", name).put("moving_time", minutes * 60).put("description", text))
            }
            var done = start
            var moved = 0; var added = 0
            try {
                for ((i, ch) in opt.changes.withIndex()) {
                    if (i < start) continue
                    when (ch) {
                        is Swaps.Change.Move -> {
                            val cur = IcuSets.event(creds, ch.eventId) ?: throw IllegalStateException("A session in this swap is no longer on your calendar")
                            if (cur.optString("start_date_local").take(10) != ch.from.toString()) throw IllegalStateException("${cur.optString("name")} was moved in intervals.icu since")
                            val time = ch.startLocal?.takeIf { it.length > 11 && it[10] == 'T' }?.substring(11) ?: "00:00:00"
                            IcuSets.change(ctx, creds, set, missedName, cur, JSONObject().put("start_date_local", "${ch.to}T$time"))
                            moved++
                        }
                        is Swaps.Change.AddEasy -> { add("Run", ch.date, ch.startMin, ch.name, ch.minutes, easyDoc(ch.minutes, "Added by Training Today (easy run to keep the week balanced, for $missedName)")); added++ }
                        is Swaps.Change.AddDouble -> { add("Run", ch.date, ch.startMin, "Easy run (double)", ch.minutes, easyDoc(ch.minutes, "Added by Training Today (double for ${ch.forName})")); added++ }
                        is Swaps.Change.AddCopy -> {
                            val steps = missedEventId?.let { IcuSets.event(creds, it) }?.let { IcuSets.text(it) }
                            add("Run", ch.date, ch.startMin, ch.name, ch.minutes, (steps?.let { "$it\n\n" } ?: "") + "Added by Training Today (copy of missed ${ch.name})"); added++
                        }
                        is Swaps.Change.AddWalk -> {
                            add(if (ch.hike) "Hike" else "Walk", ch.date, ch.startMin, "${ch.label} (save the week)", ch.minutes,
                                walkDoc(ch.minutes, ch.hike, "Added by Training Today (${ch.label.lowercase()} so this week's load balance passes)")); added++
                        }
                        is Swaps.Change.LeaveInPlace -> Unit
                    }
                    done = i + 1
                }
            } catch (e: Exception) {
                sp(ctx).edit().putString("swap_progress", "$key#$done#$set").apply()
                DebugLog.error("swap apply stopped after $done of ${opt.changes.size}", e)
                if (done == 0 && e is IllegalStateException) throw e
                throw PartialApply(Pacing.Progress(done, opt.changes.size, Pacing.reason(e)))
            }
            sp(ctx).edit().remove("swap_progress").apply()
            missedEventId?.let { mark(ctx, it, "applied") }
            Refresh.now(ctx.applicationContext, replace = true)
            "Applied in intervals.icu: $moved moved, $added added"
        }
    }

    /** Undoes the swap [set] (null: the newest): moved events go back, and only events it created are removed. One you edited since is left. */
    fun undo(ctx: Context, set: String? = null): String {
        val g = IcuSets.groups(ctx, IcuSets.Owner.SWAP).firstOrNull { set == null || it.id == set }
        if (g == null) { if (set == null) return undoOld(ctx); throw IllegalStateException("Nothing to undo") }
        val u = IcuSets.undo(ctx, g)
        // the same option starts from the beginning next time, and the missed session's card may ask again
        sp(ctx).edit().remove("swap_progress").apply()
        if (u.failed == 0) for (r in g.recs) r.target.toLongOrNull()?.let { if (state(ctx, it) == "applied") { memo = null; sp(ctx).edit().remove("swap_state_$it").apply() } }
        Refresh.now(ctx.applicationContext, replace = true)
        if (u.failed > 0) throw PartialApply(Pacing.Progress(u.back, u.back + u.failed, u.why), "Put back")
        return u.text()
    }

    /** A swap applied by an older version of the app: its one saved copy. */
    internal fun undoOld(ctx: Context): String {
        PreviewAsk.check(ctx, undo = true)
        val rec = old(ctx) ?: throw IllegalStateException("Nothing to undo")
        val creds = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        val api = IcuApi(creds)
        val movesLeft = ArrayList<Mv>(); val createdLeft = ArrayList<Long>()
        var why: String? = null
        for (m in rec.moves.reversed()) try { api.moveEvent(m.id, m.from, m.fromStart) } catch (e: Exception) { movesLeft += m; why = why ?: Pacing.reason(e) }
        for (id in rec.created) try { api.deleteEvent(id) } catch (e: Exception) { createdLeft += id; why = why ?: Pacing.reason(e) }
        val failed = movesLeft.size + createdLeft.size
        // what went back stays back; only the rest is kept for the next try
        if (failed == 0) sp(ctx).edit().remove("swap_undo").apply()
        else sp(ctx).edit().putString("swap_undo", UndoRec(rec.day, rec.label, movesLeft.reversed(), createdLeft).toJson()).apply()
        Refresh.now(ctx.applicationContext, replace = true)
        if (failed > 0) throw PartialApply(Pacing.Progress(rec.moves.size + rec.created.size - failed, rec.moves.size + rec.created.size, why), "Put back")
        sp(ctx).edit().remove("swap_progress").apply()
        return "Undone: everything is back as it was"
    }
}
