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
    private var hr: GymHr.Result? = null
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

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == GymHr.REQ_HEALTH) { hr = null; hrLoading = false; render() }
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
            if (!s.technique && !s.capRpe8 && !s.light) p.topText?.let { ui.text(c, it.replaceFirstChar { ch -> ch.uppercase() }, 14f, GymColors.WARN, top = 2) }
            if (s.light) ui.text(c, "Lighter week: 2×3 at about 80% of the training max, no top set", 13f, GymColors.WARN, top = 2)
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
        ui.label(c, if (isIso) "Isometric · weight against target" else "Accessories · weight against target",
            "The bar is the weight: the white tick is the average, the ▲ the max, the green band is the target minus 5 lb up to the target. Green: in the band. Amber: under. Red: over. The target comes from this exercise's earlier sessions: big leg machines step up by the RIR table (RIR 3 is +1 step, RIR 4+ is +2, target RIR 2), other exercises by double progression to 10 reps, and a last set with no logged RPE always uses double progression. With no history it is estimated from the closest similar machine or your e1RM. Warm-ups (marked, RPE 6.5 or lower, or light sets at the start) are left out; holds are judged against their own hold target. RPE is text only: avg · max.")
        if (others.isEmpty()) ui.text(c, "No other exercises logged", 13f, GymColors.FAINT, top = 4)
        var assumed = false
        for (e in others) if (accessoryRow(b, c, e)) assumed = true
        if (assumed) ui.text(c, "* ${Gym.ASSUMED_HELP}", 12f, GymColors.DIM, top = 6)
        // heart rate
        val hc = ui.card(col)
        ui.label(hc, "Heart rate · exercises shaded", "Health Connect heart-rate samples for the Hevy session's start to end (allow it once under Gym). If there are none, Hevy's own workout data, then a watch activity in intervals.icu that overlaps the session. The blocks are an estimate: Hevy has no timestamps per set, so the session is split by number of sets (warm-up, main lift, the rest).")
        val res = hr
        if (res == null) {
            ui.text(hc, "Loading…", 13f, GymColors.FAINT, top = 4)
            if (!hrLoading) {
                hrLoading = true
                val app = applicationContext
                val creds = Prefs.credentials(this)
                val items = b.items
                Thread {
                    val r = GymHr.find(app, w, items, creds)
                    runOnUiThread { hr = r; hrLoading = false; if (!isFinishing) render() }
                }.start()
            }
        } else if (res.series.isEmpty() && res.avg == null) {
            ui.text(hc, "No heart-rate data for this session", 13f, GymColors.DIM, top = 4)
            res.why?.let { ui.text(hc, it, 12.5f, GymColors.FAINT, top = 2) }
            if (res.needsPermission) ui.button(hc, "Allow Health Connect heart rate") { if (!GymHr.request(this)) ui.toast("Health Connect couldn't open") }
        } else {
            ui.text(hc, (res.source ?: "Heart rate") + (res.avg?.let { " · avg $it bpm" } ?: "") + (res.max?.let { " · max $it" } ?: ""), 13f, GymColors.HEART, top = 4)
            if (res.series.isNotEmpty()) ui.addView(hc, HrView(this, res.series, hrBlocks(w, mainEx)), top = 8)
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

    private fun accessoryRow(b: GymPlan.Built, c: LinearLayout, e: HevyExercise): Boolean {
        val cls = GymRules.classify(e.logs, false)
        val workSets = cls.filter { it.role == GymRules.Role.WORK }.map { it.set }
        val holdSets = cls.filter { it.role == GymRules.Role.HOLD }.map { it.set }
        val j = Gym.judge(cls.filter { it.role != GymRules.Role.HOLD }.map { it.judged }, Gym.ACC_LO, Gym.ACC_HI, null, null, excludeOneRep = false)
        val tg = GymPlan.exerciseTarget(b.hevy, e.title, date, b.targets.e1rm)
        val setsTxt = if (workSets.isEmpty()) "holds only" else "${workSets.size}×${workSets.first().reps} @ ${Gym.n1(Math.rint(workSets.first().weightLb))} lb"
        val wv = if (workSets.isEmpty()) Gym.Verdict.NONE else GymRules.weightVerdict(workSets.map { it.weightLb }.average(), workSets.maxOf { it.weightLb }, tg.weight)
        val right = if (workSets.isEmpty()) "holds" else GymRules.rpeText(j.avgRpe, j.maxRpe, j.anyAssumed, Gym.ACC_LO, Gym.ACC_HI)
        val inc = tg.step
        val next = if (workSets.isEmpty()) null else GymRules.nextTarget(GymRules.kindOf(e.title), workSets, inc)
        val sub = if (workSets.isEmpty()) null else {
            val avgW = workSets.map { it.weightLb }.average(); val maxW = workSets.maxOf { it.weightLb }
            "weight avg ${Gym.n1(Math.rint(avgW))} · max ${Gym.n1(Math.rint(maxW))} · target ${Gym.n1(tg.weight)} lb" + (if (tg.estimated) " (${tg.basis})" else "") +
                (GymRules.weightWord(wv).takeIf { it.isNotEmpty() }?.let { " · $it" } ?: "") +
                (if (maxW < tg.lo - 0.5) " · ${Gym.n1(Math.rint(maxW))} lb is the new target" else if (next != null && next.next > maxW + 0.1) " · next time ${Gym.n1(next.next)} lb" else "")
        }
        ui.row(c, "${e.title} · $setsTxt", right, if (j.verdict == Gym.Verdict.NONE) GymColors.DIM else GymColors.of(j.verdict), sub)
        if (workSets.isNotEmpty()) {
            val ws = workSets.map { it.weightLb }
            val lo = minOf(tg.lo - 10, ws.min() - 5); val hi = maxOf(tg.weight + 10, ws.max() + 5)
            ui.addView(c, RangeBarView(this, lo, hi, tg.lo, tg.weight, ws.average(), ws.max(), GymColors.of(wv)) { Gym.n1(Math.rint(it * 10) / 10) }, top = 0)
        }
        if (holdSets.isNotEmpty()) {
            val hw = holdSets.map { it.weightLb }
            val ht = tg.holdWeight
            if (ht == null || hw.all { it <= 1.0 }) ui.text(c, "holds ✓" + (if (hw.any { it > 1.0 }) " · ${Gym.n1(Math.rint(hw.max()))} lb (no earlier hold to compare)" else ""), 12f, GymColors.DIM, top = 2)
            else {
                val hv = GymRules.weightVerdict(hw.average(), hw.max(), ht)
                ui.text(c, "holds avg ${Gym.n1(Math.rint(hw.average()))} · max ${Gym.n1(Math.rint(hw.max()))} · hold target ${Gym.n1(ht)} lb · ${GymRules.weightWord(hv)}", 12f, GymColors.of(hv), top = 2)
                ui.addView(c, RangeBarView(this, minOf(ht - 15, hw.min() - 5), maxOf(ht + 10, hw.max() + 5), ht - 5, ht, hw.average(), hw.max(), GymColors.of(hv)) { Gym.n1(Math.rint(it * 10) / 10) }, top = 0)
            }
        }
        return j.anyAssumed
    }

    private fun mainCard(b: GymPlan.Built, e: HevyExercise) {
        val lift = Gym.liftOfExercise(e.title)!!
        val cls = GymRules.classify(e.logs, true)
        val repSets = cls.filter { it.role == GymRules.Role.WORK && !it.top }.map { it.set }
        val topSets = cls.filter { it.top }.map { it.set }
        // the weight planned for the session: saved when the session advanced the training max, else the one most work sets were done at
        val stored = GymStore.plannedWeight(this, date, lift)
        val pw = stored ?: repSets.groupingBy { Math.rint(it.weightLb) }.eachCount().entries.sortedWith(compareByDescending<Map.Entry<Double, Int>> { it.value }.thenBy { it.key }).firstOrNull()?.key ?: 0.0
        val wLo = pw - 5; val wHi = if (stored != null) pw else pw + 5
        val j = Gym.judge(cls.filter { !it.top }.map { it.judged }, Gym.MAIN_LO, Gym.MAIN_HI, wLo, wHi, excludeOneRep = false)
        val vc = GymColors.of(j.verdict)
        val st = b.targets.tm.getValue(lift)
        val c = ui.card(col)
        ui.label(c, "Main lift · against target", "Work sets are judged on a weight within 5 lb below the planned weight up to it, and RPE 8–10 (text). Warm-ups are shown grey. A heavy double or single after the work sets is the top set: its weight is not held against the work weight, it feeds the e1RM and training max. The white marker is the average, the ▲ the max: red when the max weight is above the planned weight.")
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding(0, ui.dp(6), 0, 0) }
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ui.text(left, "${lift.main} · ${repSets.size}×${repSets.lastOrNull()?.reps ?: 0} @ ${Gym.n1(pw)} lb", 15f)
        ui.text(left, "TM ${Gym.n1(st.tm)} lb · last set RIR target 2", 12.5f, GymColors.DIM, top = 1)
        top.addView(left, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = android.view.Gravity.END }
        ui.text(right, "${j.onTarget}/${j.workSets}", 24f, vc, bold = true).gravity = android.view.Gravity.END
        ui.text(right, "sets on target", 11.5f, GymColors.FAINT).gravity = android.view.Gravity.END
        top.addView(right)
        c.addView(top)
        val dots = cls.map { k ->
            val s = k.set
            val inBand = s.rpe >= Gym.MAIN_LO - 0.01 && s.rpe <= Gym.MAIN_HI + 0.01
            val w = Gym.n1(Math.rint(s.weightLb)) + "×" + s.reps
            DotSet(if (k.role == GymRules.Role.WARMUP) "W $w" else if (k.top) "▲ $w" else w, s.rpe, k.role == GymRules.Role.WARMUP,
                if (k.role == GymRules.Role.WARMUP) GymColors.GREY else if (k.top) (if (s.rpe <= 10.0 + 0.01) GymColors.GOOD else GymColors.BAD)
                else if (inBand && s.weightLb <= wHi + 0.5) GymColors.GOOD else if (s.weightLb > wHi + 0.5) GymColors.BAD else GymColors.WARN, s.rpeAssumed)
        }
        ui.addView(c, SetDotsView(this, dots, Gym.MAIN_LO, Gym.MAIN_HI), top = 6)
        if (j.anyAssumed) ui.text(c, "* ${Gym.ASSUMED_HELP}", 12f, GymColors.DIM, top = 4)
        ui.text(c, "Work sets only" + (j.warmupAvgRpe?.let { " · warm-ups ${fmtRpe(it)} ${if (j.warmupOk == true) "✓" else "·"} (target 6–7)" } ?: ""), 12f, GymColors.FAINT)
        if (j.avgRpe != null) ui.text(c, GymRules.rpeText(j.avgRpe, j.maxRpe, j.anyAssumed, Gym.MAIN_LO, Gym.MAIN_HI) + (if (j.verdict == Gym.Verdict.GREEN) " ✓" else ""), 13f, GymColors.DIM, top = 6)
        if (j.workSets > 0) {
            val wInside = j.maxW <= wHi + 0.5 && j.avgW >= wLo - 0.5
            ui.label(c, "Weight · avg and max", null, if (wInside) "both in ${Gym.n1(wLo)}–${Gym.n1(wHi)} ✓" else if (j.maxW > wHi + 0.5) "over ${Gym.n1(wHi)}" else "under ${Gym.n1(wLo)}", if (wInside) GymColors.GOOD else if (j.maxW > wHi + 0.5) GymColors.BAD else GymColors.WARN)
            ui.addView(c, RangeBarView(this, wLo - 15, wHi + 15, wLo, wHi, j.avgW, j.maxW, if (j.maxW > wHi + 0.5) GymColors.BAD else if (wInside) GymColors.GOOD else GymColors.WARN) { Gym.n1(Math.rint(it * 10) / 10) }, top = 2)
        }
        for (t in topSets) {
            val e1 = Gym.e1rm(t.weightLb, t.reps, GymRules.logged(t))
            ui.text(c, "Top set ${Gym.n1(Math.rint(t.weightLb))}×${t.reps}" + (GymRules.logged(t)?.let { " @ RPE ${Gym.n1(it)}" } ?: " (no RPE)") + (e1?.let { " · e1RM ${Gym.n1(Math.rint(it))} lb" } ?: ""), 13f, GymColors.TEXT, top = 6)
        }
        val note = b.targets.notes[lift]
        ui.text(c, note ?: "Next TM ${Gym.n1(st.tm)} lb", 12.5f, GymColors.GOOD, top = 6)
    }
}
