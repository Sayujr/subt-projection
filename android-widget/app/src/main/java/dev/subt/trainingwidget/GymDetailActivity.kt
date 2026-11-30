package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.min

/**
 * One gym day. A day with a logged Hevy workout shows how it went (main lift against target, avg AND max RPE and weight, per-set dots,
 * accessories, heart rate with the exercise blocks shaded). A day without one shows the plan with Start in Hevy, Mark done, Move and Swap.
 */
class GymDetailActivity : Activity() {
    companion object {
        const val EXTRA_DATE = "date"
        fun open(ctx: Context, date: LocalDate) {
            ctx.startActivity(Intent(ctx, GymDetailActivity::class.java).putExtra(EXTRA_DATE, date.toString()).apply { if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
        }

        /** Start in Hevy: offers to fill the routine with today's targets first (a routine this app created), then opens Hevy. */
        fun startInHevy(ui: GymUi, b: GymPlan.Built, s: Gym.Session) {
            val a = ui.a
            val key = SecureKey.loadHevy(a)
            val title = GymPlan.routineTitle(a, s)
            val id = GymStore.routineIds(a)[title]
            if (key == null || id == null) { a.startActivity(GymHevy.startIntent(a, id)); return }
            AlertDialog.Builder(a)
                .setTitle("Start in Hevy")
                .setMessage("Fill your Hevy routine \"$title\" with today's target weights first?\n\nThis updates only a routine this app created. Your logged workouts and your own routines are never changed.")
                .setPositiveButton("Fill and open") { _, _ ->
                    Thread {
                        val msg = try { GymHevy.updateRoutine(a.applicationContext, key, b, s); null } catch (e: Exception) { "Couldn't update the routine: ${e.message ?: e.javaClass.simpleName}" }
                        a.runOnUiThread { if (msg != null) ui.toast(msg); a.startActivity(GymHevy.startIntent(a, id)) }
                    }.start()
                }
                .setNeutralButton("Just open") { _, _ -> a.startActivity(GymHevy.startIntent(a, id)) }
                .setNegativeButton("Cancel", null).show()
        }

        fun swapToIso(ui: GymUi, b: GymPlan.Built, s: Gym.Session, onChange: () -> Unit) {
            val desired = LinkedHashMap(b.sessions)
            desired[s.date] = Gym.Session(s.date, Gym.Kind.ISO, avoid = s.avoid)
            GymCards.runApply(ui, "Swap ${Gym.dayLabel(s.date)} to isometric", GymFlow.diff(b, desired, setOf(s.date))) { onChange() }
        }
    }

    private lateinit var col: LinearLayout
    private lateinit var ui: GymUi
    private var date: LocalDate = LocalDate.now()
    private var hr: List<Int>? = null
    private var hrLoading = false
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        date = runCatching { LocalDate.parse(intent?.getStringExtra(EXTRA_DATE).orEmpty()) }.getOrDefault(LocalDate.now())
        ui = GymUi(this)
        val sv = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        sv.addView(col)
        setContentView(sv)
        render()
        if (GymSync.stale(this, 10)) GymSync.refreshAsync(this) { runOnUiThread { if (!isFinishing) render() } }
    }

    private fun render() {
        col.removeAllViews()
        val b = GymPlan.build(this)
        val s = b.session(date) ?: Gym.Session(date, Gym.Kind.NONE)
        val w = b.hevyOn(date)
        val gymItem = b.doneGym(date) ?: b.plannedGym(date)
        val title = when {
            s.kind == Gym.Kind.COMPOUND -> "Compound · ${s.lift!!.label}"
            s.kind == Gym.Kind.ISO -> "Isometric"
            else -> "No gym"
        }
        val mins = w?.let { x -> if (x.start != null && x.end != null) ((x.end.epochSecond - x.start.epochSecond) / 60).toInt() else null } ?: gymItem?.seconds?.div(60)?.takeIf { it > 0 } ?: 25
        val load = gymItem?.let { if (it.load > 0) it.load else it.plannedLoad }?.takeIf { it > 0 }
        ui.header(col, title, listOfNotNull(Gym.dayLabel(date), GymStore.defaultGym(this), "$mins min", load?.let { "load $it" }).joinToString(" · "), debug = {
            "gym day" to listOf("screen: gym detail $date", "session: ${s.kind} ${s.lift ?: ""}",
                "hevy workout: ${w?.let { "${it.title} (${it.exercises.size} exercises)" } ?: "none"}",
                "gym activity: ${b.doneGym(date)?.let { "${it.activityId} '${it.name}' ${it.seconds}s load ${it.load}" } ?: "none"}",
                "planned event: ${b.plannedGym(date)?.let { "${it.eventId} '${it.name}'" } ?: "none"}",
                "caches: intervals.icu ${(System.currentTimeMillis() - GymStore.itemsAt(this)) / 60000} min old, Hevy ${(System.currentTimeMillis() - GymStore.hevyAt(this)) / 60000} min old")
        })
        if (!SecureKey.hasHevy(this)) {
            val c = ui.card(col)
            ui.text(c, "Add your Hevy key in Settings", 15f, GymColors.WARN, bold = true)
            ui.text(c, "The calendar and plan work from intervals.icu. Logged sessions, targets and Start in Hevy need the key.", 13f, GymColors.DIM, top = 2)
            ui.button(c, "Open Settings") { startActivity(Intent(this, SetupActivity::class.java)) }
        }
        if (w != null) logged(b, s, w) else plan(b, s)
        val c = ui.card(col)
        ui.label(c, "Changes the app made")
        val h = GymStore.history(this, 5).reversed()
        if (h.isEmpty()) ui.text(c, "None yet", 13f, GymColors.FAINT, top = 4) else h.forEach { ui.text(c, it, 12f, GymColors.DIM, top = 3) }
        ui.button(c, "All changes · Undo…") { FixedActivity.open(this) }
    }

    // ---------------------------------------------------------------- a day that is still to do

    private fun plan(b: GymPlan.Built, s: Gym.Session) {
        if (s.kind == Gym.Kind.NONE) {
            val c = ui.card(col)
            ui.text(c, "No gym session this day", 15f)
            GymPlan.nextCompound(b)?.let { ui.text(c, it, 13f, GymColors.DIM, top = 4) }
            if (!date.isBefore(b.today) && b.byDate[date]?.run?.hard == true) ui.button(c, "Make it a compound day…") { chooseLift(b, s) }
            return
        }
        val done = GymStore.isDone(this, date)
        if (date == b.today) for (sug in GymCards.suggestions(this, b)) GymCards.suggestionCard(ui, col, b, sug) { render() }
        val c = ui.card(col)
        ui.label(c, if (date.isBefore(b.today)) "Planned · not logged" else "Plan", "These are the targets the plan has for this day. The text under it is what goes in the intervals.icu event (one short line per exercise, so it shows on your Garmin).")
        if (s.kind == Gym.Kind.COMPOUND) {
            val p = GymPlan.workPlanFor(b, s).let { if (s.technique) Gym.techniquePlan(it) else it }
            val st = b.targets.tm.getValue(s.lift!!)
            ui.text(c, "${s.lift.main} · ${p.text}", 17f, GymColors.TEXT, bold = true, top = 4)
            ui.text(c, "TM ${Gym.n1(st.tm)} lb · ${if (p.single) "single at RPE 8" else "${(p.pct * 100).let { Gym.n1(it) }}% of TM, last set RIR 2"}" +
                (if (s.technique) " · technique day (race close)" else "") + (if (s.capRpe8) " · cap RPE 8: long run tomorrow" else ""), 12.5f, GymColors.DIM, top = 2)
        } else ui.text(c, "Isometric circuit · take what's free", 17f, GymColors.TEXT, bold = true, top = 4)
        for (line in GymPlan.describe(b, s).lines()) ui.text(c, line, 12.5f, GymColors.DIM, top = 3)
        GymPlan.lastTime(b, s)?.let { ui.text(c, it, 12.5f, GymColors.GOOD, top = 6) }
        if (!b.converted) ui.text(c, "intervals.icu still has your old event names. Convert them once in Settings → Gym.", 12f, GymColors.FAINT, top = 6)
        if (done) ui.text(c, "Marked done ✓", 14f, GymColors.GOOD, top = 8)
        if (!date.isBefore(b.today) && !done) {
            ui.button(c, "▶  Start in Hevy", primary = true) { startInHevy(ui, b, s) }
            ui.button(c, if (busy) "Working…" else "Mark done (log planned sets in Hevy)", enabled = !busy) { markDone(b, s) }
        }
        if (!date.isBefore(b.today)) {
            val m = ui.card(col)
            ui.label(m, "Move or swap", "Moving puts the compound lift on the next SubT / TT / Long day and makes this day isometric. Nothing is written until you confirm; events are renamed or added, never deleted.")
            if (s.kind == Gym.Kind.COMPOUND) {
                ui.button(m, "Move to the next hard day") { moveNext(b, s) }
                ui.button(m, "Swap the lift…") { chooseLift(b, s) }
                ui.button(m, "Technique version (2×3 at about 85%)") {
                    val desired = LinkedHashMap(b.sessions); desired[date] = s.copy(technique = true)
                    GymCards.runApply(ui, "Technique ${Gym.dayLabel(date)}", GymFlow.diff(b, desired, setOf(date))) { render() }
                }
                ui.button(m, "Swap to isometric") { swapToIso(ui, b, s) { render() } }
            } else if (b.byDate[date]?.run?.hard == true) ui.button(m, "Make this a compound day…") { chooseLift(b, s) }
            else ui.text(m, "Compound days only go on SubT, TT or Long run days.", 12.5f, GymColors.FAINT, top = 4)
        }
        GymCards.undoCard(ui, col) { render() }
    }

    private fun chooseLift(b: GymPlan.Built, s: Gym.Session) {
        val lifts = Gym.Lift.entries.filter { it != s.lift }
        AlertDialog.Builder(this).setTitle("Lift for ${Gym.dayLabel(date)}")
            .setItems(lifts.map { it.label }.toTypedArray()) { _, i ->
                val desired = LinkedHashMap(b.sessions)
                desired[date] = Gym.compoundSession(date, lifts[i], b.byDate)
                GymCards.runApply(ui, "${Gym.dayLabel(date)}: ${lifts[i].label}", GymFlow.diff(b, desired, setOf(date))) { render() }
            }.setNegativeButton("Cancel", null).show()
    }

    private fun moveNext(b: GymPlan.Built, s: Gym.Session) {
        val target = Gym.nextHardDay(b.days, b.sessions, date.plusDays(1), ignore = date)
        if (target == null) { ui.toast("No later SubT / TT / Long day fits the spacing"); return }
        val desired = LinkedHashMap(b.sessions)
        desired[date] = Gym.Session(date, Gym.Kind.ISO)
        desired[target] = Gym.compoundSession(target, s.lift!!, b.byDate)
        GymCards.runApply(ui, "${s.lift.label}: ${Gym.dayLabel(date)} to ${Gym.dayLabel(target)}", GymFlow.diff(b, desired, setOf(date, target))) { render() }
    }

    private fun markDone(b: GymPlan.Built, s: Gym.Session) {
        val key = SecureKey.loadHevy(this) ?: run { ui.toast("Add your Hevy key in Settings first"); return }
        AlertDialog.Builder(this).setTitle("Mark done?")
            .setMessage("This logs a new workout in Hevy with the planned sets and weights (started 25 minutes ago) and marks the day done here. Your existing Hevy workouts are not changed.")
            .setPositiveButton("Log it") { _, _ ->
                busy = true; render()
                Thread {
                    val msg = try { GymHevy.markDone(applicationContext, key, b, s) } catch (e: Exception) { "Couldn't log it: ${e.message ?: e.javaClass.simpleName}" }
                    GymSync.refreshAsync(applicationContext) { runOnUiThread { busy = false; if (!isFinishing) render() } }
                    runOnUiThread { ui.toast(msg) }
                }.start()
            }.setNegativeButton("Cancel", null).show()
    }

    // ---------------------------------------------------------------- a logged day

    private fun fmtRpe(v: Double, assumed: Boolean = false) = Gym.n1(Math.rint(v * 10) / 10) + (if (assumed) "*" else "")

    private fun logged(b: GymPlan.Built, s: Gym.Session, w: HevyWorkout) {
        val zone = ZoneId.systemDefault()
        val mainEx = w.exercises.firstOrNull { Gym.liftOfExercise(it.title) != null }
        val others = w.exercises.filter { it !== mainEx }
        if (mainEx != null) mainCard(b, mainEx)
        val c = ui.card(col)
        val isIso = mainEx == null
        ui.label(c, if (isIso) "Isometric · RPE target 7–8.5" else "Accessories · RPE target 7–8.5",
            "Work sets only. Iso hold sets are logged as 1 rep, so they are not judged: they show as \"holds ✓\". Green when average and max RPE are inside 7–8.5; amber when either is outside; red when max RPE is above 10.")
        if (others.isEmpty()) ui.text(c, "No other exercises logged", 13f, GymColors.FAINT, top = 4)
        var assumed = false
        for (e in others) {
            val logs = e.logs
            val j = Gym.judge(logs, Gym.ACC_LO, Gym.ACC_HI, null, null, excludeOneRep = true)
            val col2 = GymColors.of(j.verdict)
            val work = logs.filter { !it.warmup && it.reps > 1 }
            val setsTxt = if (work.isEmpty()) "holds only" else "${work.size}×${work.first().reps} @ ${Gym.n1(Math.rint(work.first().weightLb))} lb"
            val inc = Gym.learnIncrement(logs.map { it.weightLb })
            val next = Gym.nextWeight(logs, inc)
            val right = when {
                j.verdict == Gym.Verdict.NONE && j.holds > 0 -> "holds ✓"
                j.avgRpe == null -> "—"
                else -> "RPE avg ${fmtRpe(j.avgRpe, j.anyAssumed)} · max ${fmtRpe(j.maxRpe!!, j.anyAssumed)}" + when (j.verdict) { Gym.Verdict.GREEN -> " ✓"; Gym.Verdict.AMBER -> if (j.avgRpe < Gym.ACC_LO) " · easy" else " · hard"; else -> " · too hard" }
            }
            if (j.anyAssumed) assumed = true
            val sub = if (j.workSets > 0) "weight avg ${Gym.n1(Math.rint(j.avgW))} · max ${Gym.n1(Math.rint(j.maxW))}" +
                (if (next != null && next > j.maxW + 0.1) " · next time ${Gym.n1(Math.rint(next))} lb" else "") + (if (j.holds > 0) " · holds ✓" else "") else null
            ui.row(c, "${e.title} · $setsTxt", right, col2, sub)
            if (j.avgRpe != null) ui.addView(c, RangeBarView(this, 5.0, 10.0, Gym.ACC_LO, Gym.ACC_HI, j.avgRpe, j.maxRpe, col2) { fmtRpe(it) }, top = 0)
        }
        if (assumed) ui.text(c, "* ${Gym.ASSUMED_HELP}", 12f, GymColors.DIM, top = 6)
        // heart rate
        val gi = b.doneGym(date)
        val hc = ui.card(col)
        ui.label(hc, "Heart rate · exercises shaded", "From the intervals.icu activity. The blocks are an estimate: Hevy has no timestamps per set, so the session is split by number of sets (warm-up, main lift, the rest).")
        val aid = gi?.activityId
        if (aid == null) ui.text(hc, "No intervals.icu activity for this day yet", 13f, GymColors.FAINT, top = 4)
        else {
            val data = hr
            if (data == null) {
                ui.text(hc, "Loading…", 13f, GymColors.FAINT, top = 4)
                if (!hrLoading) {
                    hrLoading = true
                    val creds = Prefs.credentials(this)
                    Thread {
                        val l = if (creds == null) emptyList() else GymIcu(creds).heartRate(aid)
                        runOnUiThread { hr = l; hrLoading = false; if (!isFinishing) render() }
                    }.start()
                }
            } else if (data.isEmpty()) ui.text(hc, "No heart-rate data for this session", 13f, GymColors.FAINT, top = 4)
            else ui.addView(hc, HrView(this, data, hrBlocks(w, mainEx)), top = 8)
        }
        ui.text(col, "Logged in Hevy: ${w.title} · ${w.date(zone)?.let { Gym.dayLabel(it) } ?: ""}", 11.5f, GymColors.FAINT).setPadding(ui.dp(4), 0, 0, 0)
    }

    private fun hrBlocks(w: HevyWorkout, main: HevyExercise?): List<HrBlock> {
        val warm = (main?.sets?.count { it.type == "warmup" } ?: 0) * 0.6 + 1.0
        val work = (main?.sets?.count { it.type != "warmup" } ?: 0) * 1.6
        val rest = w.exercises.filter { it !== main }.sumOf { e -> e.sets.size * 1.0 }
        val total = warm + work + rest
        val out = ArrayList<HrBlock>()
        var x = 0.0
        fun add(len: Double, label: String, color: Int) { if (len > 0) { out += HrBlock((x / total).toFloat(), ((x + len) / total).toFloat(), label, color); x += len } }
        if (main != null) { add(warm, "warm-up", GymColors.GREY); add(work, main.title.substringBefore(" (").lowercase() + " sets", GymColors.ORANGE); add(rest, "accessories", GymColors.GREY) }
        else add(total, "isometric circuit", GymColors.ORANGE)
        return out
    }

    private fun mainCard(b: GymPlan.Built, e: HevyExercise) {
        val lift = Gym.liftOfExercise(e.title)!!
        val logs = e.logs
        val work = logs.filter { !it.warmup }
        // the weight planned for the session: the one most work sets were done at (a heavier set then shows as above range)
        val pw = work.groupingBy { Math.rint(it.weightLb) }.eachCount().entries.sortedWith(compareByDescending<Map.Entry<Double, Int>> { it.value }.thenBy { it.key }).firstOrNull()?.key ?: 0.0
        val wLo = pw - 5; val wHi = pw + 5
        val j = Gym.judge(logs, Gym.MAIN_LO, Gym.MAIN_HI, wLo, wHi, excludeOneRep = false)
        val vc = GymColors.of(j.verdict)
        val st = b.targets.tm.getValue(lift)
        val c = ui.card(col)
        ui.label(c, "Main lift · against target", "Work sets are judged on RPE 8–10 and a weight within 5 lb of the plan. Warm-ups are shown grey and judged separately (RPE 6–7, 7–8 accepted). The white marker is the average, the ▲ the max: red when max RPE is above 10 or the max weight is above the weight range, even when the average is fine.")
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(6), 0, 0) }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ui.text(left, "${lift.main} · ${j.workSets}×${work.lastOrNull()?.reps ?: 0} @ ${Gym.n1(pw)} lb", 15f)
        ui.text(left, "TM ${Gym.n1(st.tm)} lb · last set RIR target 2", 12.5f, GymColors.DIM, top = 1)
        top.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.END }
        ui.text(right, "${j.onTarget}/${j.workSets}", 24f, vc, bold = true).gravity = android.view.Gravity.END
        ui.text(right, "sets on target", 11.5f, GymColors.FAINT).gravity = android.view.Gravity.END
        top.addView(right)
        c.addView(top)
        val dots = logs.map { s ->
            val inBand = s.rpe >= Gym.MAIN_LO - 0.01 && s.rpe <= Gym.MAIN_HI + 0.01
            DotSet(if (s.warmup) "W ${Gym.n1(Math.rint(s.weightLb))}×${s.reps}" else "${Gym.n1(Math.rint(s.weightLb))}×${s.reps}", s.rpe, s.warmup,
                if (s.warmup) GymColors.GREY else if (inBand && s.weightLb <= wHi + 0.5) GymColors.GOOD else if (s.weightLb > wHi + 0.5) GymColors.BAD else GymColors.WARN, s.rpeAssumed)
        }
        ui.addView(c, SetDotsView(this, dots, Gym.MAIN_LO, Gym.MAIN_HI), top = 6)
        if (j.anyAssumed) ui.text(c, "* ${Gym.ASSUMED_HELP}", 12f, GymColors.DIM, top = 4)
        ui.text(c, "Work sets only" + (j.warmupAvgRpe?.let { " · warm-ups ${fmtRpe(it)} ${if (j.warmupOk == true) "✓" else "·"} (target 6–7)" } ?: ""), 12f, GymColors.FAINT)
        if (j.avgRpe != null) {
            ui.label(c, if (j.anyAssumed) "RPE* · avg and max" else "RPE · avg and max", if (j.anyAssumed) Gym.ASSUMED_HELP + ". The * marks values that include sets with no logged RPE." else null, if (j.verdict == Gym.Verdict.GREEN) "both in 8–10 ✓" else if (j.verdict == Gym.Verdict.RED) "max out of range" else "outside 8–10", vc)
            ui.addView(c, RangeBarView(this, 6.0, 10.0, Gym.MAIN_LO, Gym.MAIN_HI, j.avgRpe, j.maxRpe, vc) { fmtRpe(it) }, top = 2)
        }
        if (j.workSets > 0) {
            val wInside = j.maxW <= wHi + 0.5 && j.avgW >= wLo - 0.5
            ui.label(c, "Weight · avg and max", null, if (wInside) "both in ${Gym.n1(wLo)}–${Gym.n1(wHi)} ✓" else "max above ${Gym.n1(wHi)}", if (wInside) GymColors.GOOD else GymColors.BAD)
            ui.addView(c, RangeBarView(this, wLo - 15, wHi + 15, wLo, wHi, j.avgW, j.maxW, if (j.maxW > wHi + 0.5) GymColors.BAD else GymColors.GOOD) { Gym.n1(Math.rint(it * 10) / 10) }, top = 2)
        }
        ui.text(c, "Avg shows how the session went · max catches one set that ran too heavy or too hard (red if max > 10 or above the weight range, even when avg is fine).", 11.5f, GymColors.FAINT, top = 2)
        val note = b.targets.notes[lift]
        ui.text(c, note ?: "Next TM ${Gym.n1(st.tm)} lb", 12.5f, GymColors.GOOD, top = 6)
    }
}
