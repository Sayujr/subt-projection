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
                failed += "${p.title}: ${e.message ?: e.javaClass.simpleName}"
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
        // the calendar is read again: a second run may have been added since the screen opened
        val runs = api.fetchBuildEvents(date, date).filter { it.optString("type").contains("Run", ignoreCase = true) && it.optString("start_date_local").startsWith(date.toString()) }
        if (runs.size >= 2) throw IllegalStateException("That day already has two runs")
        if (runs.any { it.optString("category").startsWith("RACE") || BuildKit.kind(BuildKit.Item.fromJson(it) ?: return@any true) !in setOf(BuildKit.Kind.EASY, BuildKit.Kind.SUBT) })
            throw IllegalStateException("That day's run is not one to double")
        val text = SessionRules.easyDoc(BuildKit.DOUBLE_MIN, pct, BuildKit.doubleNote(tag))
        val id = api.createRunEvent(date.toString(), BuildKit.DOUBLE_START_MIN, BuildKit.DOUBLE_NAME, BuildKit.DOUBLE_MIN, text)
        val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), date.toString(), why, FixLog.Kind.EVENT_CREATED, id.toString(),
            "${tag.label.replaceFirstChar { it.uppercase() }}: double ${Gym.dayLabel(date)}", null, JSONObject().put("name", BuildKit.DOUBLE_NAME))
        FixLog.add(ctx, rec)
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
