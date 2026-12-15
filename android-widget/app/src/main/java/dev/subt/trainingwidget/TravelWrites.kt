package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/**
 * Every intervals.icu write of travel mode, each recorded in the change log ([FixLog]) with Undo:
 *  - a walk from steps ([ProxyWalk]): a manual Walk activity; on your tap, or on its own in travel mode after 21:00 (with an "Added … Undo" card);
 *  - the plan-ahead Save: easy runs (singles, doubles, the long run, in your week's easy band) and planned walks, as new events. Nothing
 *    existing is changed or deleted; SubT and gym picks are reminders only.
 */
object TravelWrites {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("travel_writes", Context.MODE_PRIVATE)

    // ---------------------------------------------------------------- walk from steps

    /** The walk from steps already added (or being added) for [date]: its change-log id, "pending", or null. */
    fun proxyFor(ctx: Context, date: LocalDate): String? = sp(ctx).getString("proxy_$date", null)

    /** The change-log record of the walk added for [date], while it is not undone. */
    fun proxyRec(ctx: Context, date: LocalDate): FixLog.Rec? {
        val id = proxyFor(ctx, date) ?: return null
        return FixLog.all(ctx).lastOrNull { it.id == id && it.why == FixLog.Why.PROXY_WALK }
    }

    /** Today's walk from steps, if one is due: minutes from the step count and the day's logged activities, or null. */
    fun proposal(ctx: Context, date: LocalDate = LocalDate.now()): Int? {
        if (proxyFor(ctx, date) != null) return null
        val s = Prefs.snapshot(ctx) ?: return null
        val day = s.week.filter { it.date == date.toString() }
        return ProxyWalk.proposal(StepsStore.all(ctx)[date], day)
    }

    /** Adds the walk as a manual activity (the day's steps, [minutes], load floor(min × 6 / 40)). Blocking. */
    fun addProxyWalk(ctx: Context, date: LocalDate, minutes: Int, auto: Boolean): FixLog.Rec {
        val creds = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        val steps = StepsStore.all(ctx)[date] ?: throw IllegalStateException("No step count for that day yet")
        return IcuWriteLock.hold {
            if (proxyFor(ctx, date) != null) throw IllegalStateException("A walk from steps was already added for that day")
            // marked before the write: a kill in between never leads to a second walk
            if (!sp(ctx).edit().putString("proxy_$date", "pending").commit()) throw java.io.IOException("Couldn't record the change, so it wasn't made")
            val load = ProxyWalk.load(minutes)
            val name = "Walk (from steps)"
            val desc = "Added by Training Today from your step count (${Steps.fmt(steps)} steps, after 3,000 everyday steps and the steps of " +
                "logged runs and walks: ${Fmt.dur(minutes)} at 110 steps a minute). Load ${load}, as intervals.icu's 40m Walk (6). " +
                (if (auto) "Added on its own in travel mode; " else "") + "Undo removes it."
            val id = try {
                GymIcu(creds).createManualWalk(name, "${date}T12:00:00", minutes * 60, load, desc)
            } catch (e: Exception) {
                if (FixWrite.refused(e)) sp(ctx).edit().remove("proxy_$date").apply()
                throw e
            }
            val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), date.toString(), FixLog.Why.PROXY_WALK, FixLog.Kind.ACTIVITY_CREATED, id,
                "Walk from steps · ${Gym.dayLabel(date)}", null, JSONObject().put("name", name).put("moving_time", minutes * 60).put("icu_training_load", load))
            FixLog.add(ctx, rec)
            sp(ctx).edit().putString("proxy_$date", rec.id).apply()
            DebugLog.decision(ctx, "travel: walk from steps added for $date (${minutes} min, load $load, ${if (auto) "auto" else "tap"})")
            rec
        }
    }

    /** Undo of the walk from steps; the day is then left alone (never added again on its own). */
    fun undoProxy(ctx: Context, rec: FixLog.Rec) {
        FixLog.undo(ctx, rec)
        sp(ctx).edit().putString("proxy_${rec.date}", "undone").apply()
    }

    // ---------------------------------------------------------------- plan ahead

    /** The saved plan (reminders and the focus view read it). */
    fun savedPlan(ctx: Context): List<TravelPlan.Day> = runCatching { planFromJson(sp(ctx).getString("plan", null)) }.getOrDefault(emptyList())

    fun keepPlan(ctx: Context, days: List<TravelPlan.Day>) {
        val keep = (savedPlan(ctx).filter { o -> days.none { it.date == o.date } && !o.date.isBefore(LocalDate.now().minusDays(1)) } + days).sortedBy { it.date }
        sp(ctx).edit().putString("plan", planToJson(keep)).apply()
    }

    /**
     * Save: keeps the plan on the phone (reminders at the chosen times) and adds the easy runs and planned walks to intervals.icu.
     * Returns the change-log records (Undo takes them all off again).
     */
    fun savePlan(ctx: Context, days: List<TravelPlan.Day>): List<FixLog.Rec> {
        keepPlan(ctx, days)
        val creds = Prefs.credentials(ctx) ?: return emptyList()
        val api = IcuApi(creds)
        val out = ArrayList<FixLog.Rec>()
        val pct = runCatching { SwapFlow.weekEasyPct(ctx, api) }.getOrNull() ?: throw IllegalStateException("Couldn't read this week's easy power range")
        IcuWriteLock.hold {
            for (d in days) {
                for ((sec, slot) in d.slots) {
                    val p = slot.pick
                    if (p != null && p.write) {
                        val text = SwapFlow.easyDocText(p.minutes, pct, "Added by Training Today (travel plan: ${p.kind.label}, ${sec.label.lowercase()}, saved by you)")
                        val id = api.createRunEvent(d.date.toString(), p.startMin, p.title, p.minutes, text)
                        out += FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), d.date.toString(), FixLog.Why.TRAVEL_PLAN, FixLog.Kind.EVENT_CREATED, id.toString(),
                            "Travel plan ${Gym.dayLabel(d.date)}: ${p.title}", null, JSONObject().put("name", p.title))
                        FixLog.add(ctx, out.last())
                    }
                    if (slot.use == TravelPlan.Use.WALK && slot.walkMin >= 20) {
                        val name = "${if (slot.hike) "Hike" else "Walk"} ${Fmt.dur(slot.walkMin)}" + (slot.note.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
                        val id = api.createWalkEvent(d.date.toString(), sec.from * 60, name, slot.walkMin,
                            SwapFlow.walkDoc(slot.walkMin, slot.hike, "Added by Training Today (travel plan, saved by you)"), if (slot.hike) "Hike" else "Walk")
                        out += FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), d.date.toString(), FixLog.Why.TRAVEL_PLAN, FixLog.Kind.EVENT_CREATED, id.toString(),
                            "Travel plan ${Gym.dayLabel(d.date)}: $name", null, JSONObject().put("name", name))
                        FixLog.add(ctx, out.last())
                    }
                }
            }
        }
        DebugLog.decision(ctx, "travel: plan saved for ${days.size} day(s), ${out.size} event(s) added")
        return out
    }

    fun planToJson(days: List<TravelPlan.Day>): String = JSONArray().apply {
        for (d in days) put(JSONObject().put("d", d.date.toString()).put("s", JSONObject().apply {
            for ((sec, sl) in d.slots) put(sec.name, JSONObject().put("u", sl.use.name).put("n", sl.note).put("w", sl.walkMin).put("h", sl.hike).apply {
                sl.pick?.let { p ->
                    put("p", JSONObject().put("k", p.kind.name).put("t", p.title).put("m", p.minutes).put("l", p.load).put("s", p.startMin)
                        .put("sm", p.subtMin).put("wr", p.write).put("ty", p.type))
                }
            })
        }))
    }.toString()

    fun planFromJson(s: String?): List<TravelPlan.Day> {
        if (s.isNullOrBlank()) return emptyList()
        val a = JSONArray(s)
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val date = runCatching { LocalDate.parse(o.getString("d")) }.getOrNull() ?: return@mapNotNull null
            val so = o.optJSONObject("s") ?: JSONObject()
            val slots = LinkedHashMap<TravelPlan.Sec, TravelPlan.Slot>()
            for (sec in TravelPlan.Sec.entries) {
                val x = so.optJSONObject(sec.name) ?: continue
                val p = x.optJSONObject("p")?.let { po ->
                    TravelPlan.Pick(TravelPlan.Kind.entries.firstOrNull { it.name == po.optString("k") } ?: TravelPlan.Kind.RUN, po.optString("t"), po.optInt("m"),
                        po.optDouble("l", 0.0), po.optInt("s"), po.optInt("sm"), po.optBoolean("wr"), po.optString("ty", "Run"))
                }
                slots[sec] = TravelPlan.Slot(TravelPlan.Use.entries.firstOrNull { it.name == x.optString("u") } ?: TravelPlan.Use.FREE, x.optString("n"), x.optInt("w"), x.optBoolean("h"), p)
            }
            TravelPlan.Day(date, slots)
        }
    }

    // ---------------------------------------------------------------- where you are (from the snapshot)

    /** The numbers the plan and the focus view work from, out of the cached intervals.icu week. */
    fun ctx(ctx: Context, s: Snapshot, today: LocalDate = LocalDate.now(), gymOk: Boolean = true): TravelPlan.Ctx {
        val done = s.week.filter { it.status == WorkoutStatus.DONE }
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val weekDone = (s.weekLoads[monday.toString()]?.toDouble()?.takeIf { it > 0 } ?: LoadFactors.sum(done).toDouble())
        val weekPlanned = LoadFactors.sum(s.week) { if (it.status == WorkoutStatus.DONE) maxOf(it.plannedLoad, it.load) else it.load }.toDouble()
        val longDates = (s.runs.filter { it.seconds >= 90 * 60 }.map { it.date } +
            done.filter { it.type.contains("Run", true) && it.seconds >= 90 * 60 }.map { it.date }).mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }
        val since = longDates.filter { !it.isAfter(today) }.maxOrNull()?.let { java.time.temporal.ChronoUnit.DAYS.between(it, today).toInt() }
        val subt = s.week.filter { SubtWorkouts.isSubtWorkout(it.name) && it.type.contains("Run", true) }
        val subtDone = subt.filter { it.status == WorkoutStatus.DONE }.sumOf { TravelPlan.subtMinutes(it.name) }
        val subtPlanned = subt.sumOf { TravelPlan.subtMinutes(it.name) }
        val easy = FitnessPlan.weekEasyRate(s.week)
        val subtRated = subt.filter { it.seconds > 0 && LoadImpact.loadOf(it) != null }
        val subtRate = if (subtRated.isEmpty()) easy else subtRated.sumOf { LoadImpact.loadOf(it)!! } / subtRated.sumOf { it.seconds / 60.0 }
        val planned = (s.week + s.ahead).filter { it.status != WorkoutStatus.DONE }.groupBy { runCatching { LocalDate.parse(it.date) }.getOrDefault(today) }
        return TravelPlan.Ctx(weekDone, weekPlanned, since, subtDone, subtPlanned, easy, minOf(subtRate, easy * 2), planned, gymOk, today)
    }
}
