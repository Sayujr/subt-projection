package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONObject
import java.time.LocalDate

/**
 * The intervals.icu writes of the build-in / build-out picks and the taper picks ([BuildKit]). Only ever called from Apply (your tap).
 * Each change is read again under the write lock, recorded in the change log first ([FixLog], with Undo), then written:
 *  - a double: a new "Easy run (double)" event at 17:30 ("Added by Training Today (build-in double)"); Undo removes it;
 *  - an easy run 15 min longer, +10' easy warm-up / cool-down on a SubT session, the long run cut, SubT reps −1/3: the event's workout text
 *    and moving time (a line at the end says what changed); Undo puts both back;
 *  - a missing ride or walk: a new event on that day, without a time; Undo removes it;
 *  - an app-added double dropped in the taper: removed with its full event saved first; Undo puts it back. Events you planned are never removed.
 */
object PhaseWrites {
    class Result(val recs: List<FixLog.Rec>, val failed: List<String>)

    fun apply(ctx: Context, picks: List<BuildKit.Pick>, tag: BuildKit.Tag): Result {
        val creds = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        val api = IcuApi(creds)
        val gym = GymIcu(creds)
        val pct = SwapFlow.weekEasyPct(ctx, api)
        val why = PhaseStore.whyOf(tag)
        val recs = ArrayList<FixLog.Rec>(); val failed = ArrayList<String>()
        for (p in picks.filter { it.applicable }) {
            runCatching {
                IcuWriteLock.hold {
                    when (p.act) {
                        BuildKit.Act.DOUBLE -> addDouble(ctx, api, p, pct, tag, why)
                        BuildKit.Act.BIKE, BuildKit.Act.WALK -> addExtra(ctx, api, p, tag, why)
                        BuildKit.Act.EXTEND -> rewrite(ctx, api, gym, p, why, "${tag.label}: ${p.title}") { desc, min ->
                            BuildKit.extendText(desc, min, min + BuildKit.EXTEND_MIN, pct)?.let {
                                BuildKit.tagged(it, tag, "${Fmt.dur(min)} → ${Fmt.dur(min + BuildKit.EXTEND_MIN)} easy") to BuildKit.EXTEND_MIN * 60
                            }
                        }
                        BuildKit.Act.WUCD -> rewrite(ctx, api, gym, p, why, "${tag.label}: ${p.title}") { desc, _ ->
                            BuildKit.addWuCd(desc, BuildKit.WUCD_EACH, pct)?.let {
                                BuildKit.tagged(it, tag, "+${BuildKit.WUCD_EACH}' easy warm-up, +${BuildKit.WUCD_EACH}' easy cool-down") to 2 * BuildKit.WUCD_EACH * 60
                            }
                        }
                        BuildKit.Act.LONG_CUT -> rewrite(ctx, api, gym, p, why, "${tag.label}: ${p.title}") { desc, min ->
                            BuildKit.longCutText(desc, min, BuildKit.LONG_TO)?.let { t ->
                                val lost = PowerBars.parseDescription(desc).sumOf { it.seconds } - PowerBars.parseDescription(t).sumOf { it.seconds }
                                BuildKit.tagged(t, tag, "long run ${Fmt.dur(min)} → ${Fmt.dur(BuildKit.LONG_TO)}") to -lost
                            }
                        }
                        BuildKit.Act.SUBT_REPS -> rewrite(ctx, api, gym, p, why, "${tag.label}: ${p.title}") { desc, _ ->
                            BuildKit.subtReps(desc)?.let { s -> BuildKit.tagged(s.text, tag, "reps ${s.note}") to -(s.oldSeconds - s.newSeconds) }
                        }
                        BuildKit.Act.DROP_DOUBLE -> dropDouble(ctx, api, gym, p, why)
                    }
                }
            }.onSuccess { recs += it }.onFailure { e ->
                failed += "${p.title}: ${ErrText.shown("PhaseWrites", e)}"
                DebugLog.error("phase pick not applied (${p.act})", e)
            }
        }
        DebugLog.decision(ctx, "phases: ${tag.label} picks applied by tap: ${recs.size} done, ${failed.size} not")
        runCatching { Refresh.now(ctx.applicationContext, replace = true) }
        return Result(recs, failed)
    }

    private fun addDouble(ctx: Context, api: IcuApi, p: BuildKit.Pick, pct: String, tag: BuildKit.Tag, why: FixLog.Why): FixLog.Rec {
        val date = p.date
        if (!date.isAfter(LocalDate.now())) throw IllegalStateException("Only for days ahead")
        // the calendar is read again: a second run may have been added (or the run removed) since the screen opened
        val day = api.fetchBuildEvents(date, date).filter { it.optString("start_date_local").startsWith(date.toString()) }
        if (day.any { it.optString("category").startsWith("RACE") }) throw IllegalStateException("That day has a race")
        val runs = day.filter { it.optString("type").contains("Run", ignoreCase = true) }
        if (runs.size != 1) throw IllegalStateException(if (runs.isEmpty()) "That day has no run to double" else "That day already has two runs")
        Doubles.check(ctx, api, date)
        val run = BuildKit.Item.fromJson(runs[0]) ?: throw IllegalStateException("That day's run can't be read")
        if (run.isDouble || BuildKit.kind(run) !in setOf(BuildKit.Kind.EASY, BuildKit.Kind.SUBT)) throw IllegalStateException("That day's run is not one to double")
        if (BuildKit.overlapsDouble(run)) throw IllegalStateException("The run at ${Swaps.hhmm(run.startMin ?: 0)} takes the ${Swaps.hhmm(BuildKit.DOUBLE_START_MIN)} slot")
        val text = SwapFlow.easyDocText(ctx, BuildKit.DOUBLE_MIN, pct, BuildKit.doubleNote(tag))
        val title = "${tag.label.replaceFirstChar { it.uppercase() }}: double ${Gym.dayLabel(date)}"
        return created(ctx, api, p, why, title, BuildKit.DOUBLE_NAME, "Added at ${Swaps.hhmm(BuildKit.DOUBLE_START_MIN)}") { api.createRunEvent(date.toString(), BuildKit.DOUBLE_START_MIN, BuildKit.DOUBLE_NAME, BuildKit.DOUBLE_MIN, text) }
    }

    /** A ride or walk missing from the day. The day is read again first, so a second Apply never adds it twice. */
    private fun addExtra(ctx: Context, api: IcuApi, p: BuildKit.Pick, tag: BuildKit.Tag, why: FixLog.Why): FixLog.Rec {
        val date = p.date; if (!date.isAfter(LocalDate.now())) throw IllegalStateException("Only for days ahead")
        val day = api.fetchBuildEvents(date, date).mapNotNull { BuildKit.Item.fromJson(it) }.filter { it.date == date }
        if (day.any { it.race }) throw IllegalStateException("That day has a race")
        val note = BuildDay.note(tag); val title = "${tag.label.replaceFirstChar { it.uppercase() }}: ${p.title}"
        if (p.act == BuildKit.Act.WALK) {
            if (day.any { BuildDay.part(it) == BuildDay.Part.WALK }) throw IllegalStateException("That day has a walk already")
            val name = "${p.minutes}m Walk"; return created(ctx, api, p, why, title, name, "Added") { api.createWalkEvent(date.toString(), 0, name, p.minutes, SwapFlow.walkDoc(p.minutes, false, note)) }
        }
        if (BuildDay.rides(day, date) + p.minutes / BuildDay.RIDE > BuildDay.ridesWanted(date)) throw IllegalStateException("The rides of that day changed; open the picks again")
        val name = BuildDay.rideName(p.minutes); return created(ctx, api, p, why, title, name, "Added") { api.createRideEvent(date.toString(), 0, name, p.minutes, BuildDay.rideDoc(p.minutes, note), "Ride", true) }
    }

    /** Writes one new event, its record first. */
    private fun created(ctx: Context, api: IcuApi, p: BuildKit.Pick, why: FixLog.Why, title: String, name: String, said: String, write: () -> Long): FixLog.Rec {
        val date = p.date; val after = JSONObject().put("name", name)
        // recorded first (pending, its id not known yet): a kill or a lost answer never leaves the new event without a record
        val pending = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), date.toString(), why, FixLog.Kind.EVENT_CREATED, "", title, null, after,
            note = "$said; the answer from intervals.icu never came, so check that day there", pending = true)
        FixLog.addChecked(ctx, pending)
        val id = try { write() } catch (e: Throwable) {
            if (FixWrite.refused(e)) FixLog.remove(ctx, pending.id)
            else DebugLog.log(null, DebugLog.ERR, "fix log: outcome of the new event on $date unknown, record kept (${e.javaClass.simpleName})")
            throw e
        }
        val rec = FixLog.Rec(pending.id, pending.at, date.toString(), why, FixLog.Kind.EVENT_CREATED, id.toString(), title, null, after)
        FixLog.replace(ctx, rec)
        runCatching { DayCache.forgetTotals(rec.date) }
        return rec
    }

    /**
     * Rewrites one planned run's workout text: [make] gets the current text and minutes, and gives the new text and the change in seconds
     * (null: it can't be done on the text as it is now). The full event is saved in the record before the write.
     */
    private fun rewrite(ctx: Context, api: IcuApi, gym: GymIcu, p: BuildKit.Pick, why: FixLog.Why, title: String, make: (String?, Int) -> Pair<String, Int>?): FixLog.Rec {
        val id = p.eventId ?: throw IllegalStateException("No event")
        val cur = gym.getEvent(id)
        val day = cur.optString("start_date_local").take(10)
        if (day != p.date.toString()) throw IllegalStateException("It moved in intervals.icu; open the picks again")
        if (!p.date.isAfter(LocalDate.now())) throw IllegalStateException("Only for days ahead")
        if (!cur.optString("type").contains("Run", ignoreCase = true) || cur.optString("category").startsWith("RACE")) throw IllegalStateException("Not a planned run")
        // read again: never changed twice (a second Apply, or a change made since the screen opened), and still the kind and length it was
        val item = BuildKit.Item.fromJson(cur) ?: throw IllegalStateException("The workout can't be read")
        BuildKit.rewriteBlock(p.act, item, PhaseStore.tags(ctx).keys)?.let { throw IllegalStateException(it) }
        val desc = if (cur.isNull("description")) null else cur.optString("description")
        val oldMoving = if (cur.isNull("moving_time")) 0 else cur.optInt("moving_time")
        val (text, dSec) = make(desc, (oldMoving + 30) / 60) ?: throw IllegalStateException("The workout changed in intervals.icu; open the picks again")
        val newMoving = if (oldMoving > 0) (oldMoving + dSec).coerceAtLeast(60) else PowerBars.parseDescription(text).sumOf { it.seconds }
        val after = JSONObject().put("description", text).put("moving_time", newMoving)
        val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), day, why, FixLog.Kind.EVENT, id.toString(), title, cur, after)
        FixWrite.recorded(ctx, rec) { api.updateEventDuration(id, newMoving, text) }
        return rec
    }

    /** Removes an app-added double (never one you planned): its full event is saved in the record first, so Undo can put it back. */
    private fun dropDouble(ctx: Context, api: IcuApi, gym: GymIcu, p: BuildKit.Pick, why: FixLog.Why): FixLog.Rec {
        val id = p.eventId ?: throw IllegalStateException("No event")
        val cur = gym.getEvent(id)
        val desc = if (cur.isNull("description")) null else cur.optString("description")
        if (desc?.contains("Added by Training Today") != true) throw IllegalStateException("You planned this one: remove it yourself if you want to")
        if (cur.optString("start_date_local").take(10) != p.date.toString()) throw IllegalStateException("It moved in intervals.icu; open the picks again")
        if (!p.date.isAfter(LocalDate.now())) throw IllegalStateException("Only for days ahead")
        val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), p.date.toString(), why, FixLog.Kind.EVENT_DELETED, id.toString(),
            "Taper: dropped double ${Gym.dayLabel(p.date)}", cur, null)
        FixWrite.recorded(ctx, rec) { api.deleteEvent(id) }
        return rec
    }
}
