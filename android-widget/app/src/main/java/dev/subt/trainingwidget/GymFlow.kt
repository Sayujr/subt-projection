package dev.subt.trainingwidget

import android.content.Context
import android.content.Intent
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate

/**
 * Writes to intervals.icu for the Gym section. Nothing here runs without an explicit tap on a confirm dialog (the one automatic
 * write, copying planned load onto a finished gym activity, lives in GymSync). Events are renamed in place or added, never deleted
 * except by Undo, and only for events this feature created; Undo puts renamed events back as they were.
 */
object GymFlow {
    sealed class Change {
        class Rename(val eventId: Long, val date: LocalDate, val oldName: String, val newName: String, val newDesc: String, val newLoad: Int) : Change()
        class Create(val date: LocalDate, val startMin: Int, val name: String, val desc: String, val load: Int) : Change()
    }

    fun describe(c: Change): String = when (c) {
        is Change.Rename -> "${Gym.dayLabel(c.date)}: rename \"${c.oldName}\" to \"${c.newName}\", new description, planned load ${c.newLoad}"
        is Change.Create -> "${Gym.dayLabel(c.date)}: add \"${c.name}\" at ${GymPlan.hhmm(c.startMin)} (25 min, planned load ${c.load})"
    }

    private fun typicalStart(b: GymPlan.Built): Int {
        val mins = b.items.filter { GymPlan.isGym(it) }.mapNotNull { it.startLocal }.filter { it.length >= 16 }
            .mapNotNull { sl -> (sl.substring(11, 13).toIntOrNull() ?: return@mapNotNull null) * 60 + (sl.substring(14, 16).toIntOrNull() ?: return@mapNotNull null) }.sorted()
        return if (mins.isEmpty()) 18 * 60 else mins[mins.size / 2]
    }

    /**
     * What has to change in intervals.icu to make [desired] true: existing planned gym events are renamed in place (new description and
     * load, same date and time); a compound day with no gym event gets a new one right after that day's run. [forceDesc] lists days
     * whose description changes even when the name is already right (technique, an injury).
     */
    fun diff(b: GymPlan.Built, desired: Map<LocalDate, Gym.Session>, forceDesc: Set<LocalDate> = emptySet()): List<Change> {
        val med = Gym.medianLoad(b.items.filter { GymPlan.isGym(it) && it.plannedLoad > 0 }.map { it.plannedLoad }).takeIf { it > 0 } ?: 30
        val out = ArrayList<Change>()
        for ((date, s) in desired.toSortedMap()) {
            if (s.kind == Gym.Kind.NONE || date.isBefore(b.today)) continue
            val ev = b.plannedGym(date)
            if (ev != null) {
                if (ev.name == s.eventName && date !in forceDesc) continue
                val base = if (Gym.liftOfEventName(ev.name) != null) maxOf(1, ev.plannedLoad / 2) else ev.plannedLoad.takeIf { it > 0 } ?: med
                out += Change.Rename(ev.eventId!!, date, ev.name, s.eventName, GymPlan.describe(b, s), Gym.loadFor(s, base))
            } else if (s.kind == Gym.Kind.COMPOUND) {
                out += Change.Create(date, GymPlan.afterRunMin(b, date) ?: typicalStart(b), s.eventName, GymPlan.describe(b, s), Gym.loadFor(s, med))
            }
        }
        return out
    }

    /** A new gym event for [s] (Isometric or Compound) on its date, after that day's run; what "Add gym today" writes. */
    fun createFor(b: GymPlan.Built, s: Gym.Session): Change.Create {
        val med = Gym.medianLoad(b.items.filter { GymPlan.isGym(it) && it.plannedLoad > 0 }.map { it.plannedLoad }).takeIf { it > 0 } ?: 30
        return Change.Create(s.date, GymPlan.afterRunMin(b, s.date) ?: typicalStart(b), s.eventName, GymPlan.describe(b, s), Gym.loadFor(s, med))
    }

    /** The one-time conversion: every planned day in the horizon as the plan has it. */
    fun conversion(b: GymPlan.Built): List<Change> = diff(b, b.sessions.filterKeys { !it.isBefore(b.today) })

    /**
     * Writes the changes one by one (paced, 429 retried; see [IcuHttp]). If one fails, the ones already written stay (logged, with Undo),
     * and a [PartialApply] says how many went through; the rest is worked out again from the calendar next time, so applying again
     * carries on where it stopped.
     */
    fun apply(ctx: Context, label: String, changes: List<Change>): String {
        PreviewAsk.check(ctx)
        val creds = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        if (changes.isEmpty()) return "Nothing to change"
        val api = GymIcu(creds)
        val renames = ArrayList<GymStore.Undo.Rename>()
        val created = ArrayList<Long>()
        val planLog = ArrayList<FixLog.Rec>()
        var stopped: Exception? = null
        var done = 0
        for (c in changes) {
            try {
                when (c) {
                    is Change.Rename -> {
                        val e = api.getEvent(c.eventId)
                        val old = GymStore.Undo.Rename(c.eventId, e.optString("name"), if (e.isNull("description")) "" else e.optString("description"),
                            if (e.has("icu_training_load") && !e.isNull("icu_training_load")) e.optInt("icu_training_load") else null)
                        api.editEvent(c.eventId, c.newName, c.newDesc, c.newLoad)
                        renames += old
                        val bef = org.json.JSONObject().put("name", old.name).put("description", old.desc).put("icu_training_load", old.load ?: org.json.JSONObject.NULL)
                        val aft = org.json.JSONObject().put("name", c.newName).put("description", c.newDesc)
                        aft.put("icu_training_load", c.newLoad)
                        planLog += FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), LocalDate.now().toString(), FixLog.Why.PLAN_CHANGE, FixLog.Kind.EVENT, c.eventId.toString(), "$label: ${old.name}", bef, aft)
                    }
                    is Change.Create -> {
                        val nid = api.createGymEvent(c.date.toString(), c.startMin, c.name, c.desc, c.load)
                        created += nid
                        planLog += FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), c.date.toString(), FixLog.Why.PLAN_CHANGE, FixLog.Kind.EVENT_CREATED, nid.toString(), c.name,
                            null, org.json.JSONObject().put("name", c.name))
                    }
                }
                done++
            } catch (e: Exception) { stopped = e; break }
        }
        if (renames.isNotEmpty() || created.isNotEmpty()) {
            GymStore.saveUndoStack(ctx, GymStore.undoStack(ctx) + GymStore.Undo(label, LocalDate.now().toString(), renames, created))
            FixLog.addAll(ctx, planLog)
            WarmupStore.follow(ctx, changes.take(done))
        }
        if (stopped != null) {
            DebugLog.error("gym apply stopped after $done of ${changes.size}", stopped)
            throw PartialApply(Pacing.Progress(done, changes.size, Pacing.reason(stopped)))
        }
        return "Applied in intervals.icu: ${renames.size} renamed, ${created.size} added"
    }

    fun lastUndo(ctx: Context): GymStore.Undo? = GymStore.undoStack(ctx).lastOrNull()

    /** Puts renamed events back as they were and deletes only the events the last apply created. */
    fun undo(ctx: Context): String {
        PreviewAsk.check(ctx, undo = true)
        val stack = GymStore.undoStack(ctx)
        val u = stack.lastOrNull() ?: throw IllegalStateException("Nothing to undo")
        val creds = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
        val api = GymIcu(creds)
        var failed = 0
        for (r in u.renames.reversed()) try { api.editEvent(r.id, r.name, r.desc, r.load) } catch (e: Exception) { failed++ }
        for (id in u.created) try { IcuApi(creds).deleteEvent(id) } catch (e: Exception) { failed++ }
        if (failed > 0) throw IOException("$failed change(s) couldn't be undone; try again (the rest went back)")
        GymStore.saveUndoStack(ctx, stack.dropLast(1))
        WarmupStore.unfollow(ctx, u.renames.map { it.id }.toSet() + u.created)
        if (u.label.startsWith("Lighter gym week")) GymStore.setLightWeek(ctx, null, null)
        FixLog.markUndone(ctx, FixLog.all(ctx).filter { r -> r.why == FixLog.Why.PLAN_CHANGE && !r.undone && (u.renames.any { it.id.toString() == r.target } || r.target.toLongOrNull() in u.created) }.map { it.id }.toSet())
        return "Undone: ${u.label}"
    }
}

/** Hevy side: the one-time routine setup, filling in a day's targets before you start, and logging a planned session as done. */
object GymHevy {
    private fun templatesFile(ctx: Context) = File(ctx.filesDir, "gym_templates.json")

    /** Hevy's exercise templates, from the phone's copy; [fresh] reads them from Hevy again (and replaces the copy). */
    fun templates(ctx: Context, api: HevyApi, fresh: Boolean = false): List<Pair<String, String>> {
        if (!fresh) runCatching {
            val a = JSONArray(templatesFile(ctx).readText())
            val l = (0 until a.length()).map { a.getJSONArray(it).let { p -> p.getString(0) to p.getString(1) } }
            if (l.isNotEmpty()) return l
        }
        val l = api.templates()
        runCatching { templatesFile(ctx).writeText(JSONArray().apply { l.forEach { put(JSONArray().put(it.first).put(it.second)) } }.toString()) }
        return l
    }

    private val MAIN_KEYS = mapOf(
        Gym.Lift.SQUAT to listOf("squat (barbell)"), Gym.Lift.DEADLIFT to listOf("deadlift (barbell)"), Gym.Lift.BENCH to listOf("bench press (barbell)"),
        Gym.Lift.PRESS to listOf("seated overhead press (barbell)", "overhead press (barbell)", "shoulder press (barbell)"),
    )

    private fun ex(t: List<Pair<String, String>>, keys: List<String>, sets: List<Triple<String, Double?, Int>>, rest: Int = 90): RoutineEx? =
        HevyApi.matchTemplate(t, keys)?.let { RoutineEx(it.first, it.second, sets, rest) }

    /** "2×15" / "2×10/side" / "2×20 s/side" → sets of reps (timed sets are negative seconds). */
    private fun accSets(a: Gym.Acc): List<Triple<String, Double?, Int>> {
        val n = a.sets.substringBefore("×").toIntOrNull() ?: 2
        val v = a.sets.substringAfter("×").takeWhile { it.isDigit() }.toIntOrNull() ?: 10
        val timed = a.sets.contains(" s")
        return List(n) { Triple("normal", null, if (timed) -v else v) }
    }

    /** A compound routine: warm-up ramp, work sets at the planned weight, then the day's accessories (those Hevy has a template for). */
    fun compoundSpec(t: List<Pair<String, String>>, lift: Gym.Lift, plan: Gym.WorkPlan, index: Int, avoid: Set<Gym.Body> = emptySet(), technique: Boolean = false): RoutineSpec {
        val p = if (technique) Gym.techniquePlan(plan) else plan
        val sets = ArrayList<Triple<String, Double?, Int>>()
        for ((w, r) in Gym.ramp(p.weight)) sets += Triple("warmup", Gym.lbToKg(w), r)
        repeat(p.sets) { sets += Triple("normal", Gym.lbToKg(p.weight), p.reps) }
        p.topWeight?.let { sets += Triple("normal", Gym.lbToKg(it), 2) }
        val list = ArrayList<RoutineEx>()
        ex(t, MAIN_KEYS.getValue(lift), sets, 180)?.let { list += it }
        for (a in Gym.accessories(lift, index, avoid)) {
            val keys = listOf(a.name, a.name.replace("-", " "), a.name.split(" ").takeLast(2).joinToString(" "))
            ex(t, keys, accSets(a))?.let { list += it }
        }
        return RoutineSpec("Compound · ${lift.suffix}", list, "${p.sets}×${p.reps} @ ${Gym.lbKg(p.weight)}" + (p.topText?.let { ", $it" } ?: ""))
    }

    private fun isoSpecFromSlots(t: List<Pair<String, String>>, title: String, isoLb: List<Double>): RoutineSpec {
        val list = ArrayList<RoutineEx>()
        for (name in Gym.ISO_EXERCISES) {
            val idx = Gym.ISO_SLOTS.indexOfFirst { sl -> sl.keys.any { name.lowercase().contains(it) } }
            val lb = if (idx >= 0) isoLb.getOrElse(idx) { Gym.ISO_SLOTS[idx].defaultLb } else 100.0
            val kg = Gym.lbToKg(lb)
            ex(t, listOf(name), listOf(Triple("normal", kg, 12), Triple("normal", kg, 12), Triple("normal", kg * 0.75, 1)), 60)?.let { list += it }
        }
        return RoutineSpec(title, list, "2×12, then a hold logged as 1 rep")
    }

    private fun specFromRoutine(title: String, r: JSONObject): RoutineSpec {
        val exs = r.optJSONArray("exercises") ?: JSONArray()
        val list = (0 until exs.length()).mapNotNull { exs.optJSONObject(it) }.map { e ->
            val ss = e.optJSONArray("sets") ?: JSONArray()
            val sets = (0 until ss.length()).mapNotNull { ss.optJSONObject(it) }.map { s ->
                Triple(s.optString("type", "normal"), if (s.has("weight_kg") && !s.isNull("weight_kg")) s.optDouble("weight_kg") else null, s.optInt("reps", 0))
            }
            RoutineEx(e.optString("exercise_template_id"), e.optString("title"), sets, e.optInt("rest_seconds", 60))
        }
        return RoutineSpec(title, list, "")
    }

    class Setup(val specs: List<RoutineSpec>, val notes: List<String>)

    /** Reads (read-only) your templates and routines and works out which routines the setup would create. Nothing is written. */
    fun planSetup(ctx: Context, api: HevyApi, targets: GymPlan.Targets): Setup {
        val t = templates(ctx, api)
        val routines = api.routines()
        val saved = GymStore.routineIds(ctx)
        val mine = routines.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }
        val isoRoutines = mine.filter { it.optString("title").lowercase().contains("iso") && it.optString("id") !in saved.values }
        val notes = ArrayList<String>()
        val specs = ArrayList<RoutineSpec>()
        fun iso(gym: String): RoutineSpec {
            val title = "Isometric · $gym"
            val src = isoRoutines.firstOrNull { it.optString("title").lowercase().contains(gym.lowercase()) } ?: isoRoutines.firstOrNull()
            return if (src != null) { notes += "$title: copied from your routine \"${src.optString("title")}\""; specFromRoutine(title, src) }
            else { notes += "$title: built from the isometric priority list"; isoSpecFromSlots(t, title, targets.isoLb) }
        }
        for (g in GymHours.GYMS.map { GymHours.Store.name(ctx, it) }) if ("Isometric · $g" !in saved) specs += iso(g)
        for ((i, l) in Gym.Lift.entries.withIndex()) {
            val title = "Compound · ${l.suffix}"
            if (title in saved) continue
            specs += compoundSpec(t, l, Gym.workPlan(targets.tm.getValue(l).tm, targets.tm.getValue(l).times), i)
        }
        return Setup(specs, notes)
    }

    /** Creates the folder "Current" (once) and the missing routines; remembers their ids. Never touches your own routines. */
    fun runSetup(ctx: Context, api: HevyApi, setup: Setup): String {
        PreviewAsk.check(ctx)
        var folder = GymStore.folderId(ctx)
        if (folder == null) { folder = api.createFolder("Current"); GymStore.setFolderId(ctx, folder) }
        val ids = GymStore.routineIds(ctx).toMutableMap()
        var n = 0
        for (s in setup.specs) {
            ids[s.title] = api.createRoutine(s, folder)
            GymStore.saveRoutineIds(ctx, ids)
            n++
        }
        GymStore.addHistory(ctx, "Hevy: created folder Current and $n routines")
        return "Created $n routines in the Hevy folder \"Current\""
    }

    /** The routine for a day's session with today's target weights filled in (the iso routines keep your exercises and only change weights). */
    fun specFor(ctx: Context, api: HevyApi, b: GymPlan.Built, s: Gym.Session): RoutineSpec {
        val title = GymPlan.routineTitle(ctx, s)
        if (s.kind == Gym.Kind.COMPOUND) {
            val idx = b.sessions.values.count { it.kind == Gym.Kind.COMPOUND && !it.date.isBefore(b.today) && it.date.isBefore(s.date) } + b.targets.tm.values.sumOf { it.times }
            return compoundSpec(templates(ctx, api), s.lift!!, GymPlan.workPlanFor(b, s), idx, s.avoid, s.technique)
        }
        val id = GymStore.routineIds(ctx)[title] ?: throw IllegalStateException("Set up the Hevy routines first (Settings → Gym)")
        var r = (0 until GymStore.routinesCache(ctx).length()).mapNotNull { GymStore.routinesCache(ctx).optJSONObject(it) }.firstOrNull { it.optString("id") == id }
        if (r == null) { val all = api.routines(); GymStore.saveRoutines(ctx, all); r = (0 until all.length()).mapNotNull { all.optJSONObject(it) }.firstOrNull { it.optString("id") == id } }
        val base = specFromRoutine(title, r ?: throw IllegalStateException("The routine \"$title\" isn't in Hevy any more"))
        val exs = base.exercises.map { e ->
            val idx = Gym.ISO_SLOTS.indexOfFirst { sl -> sl.keys.any { e.title.lowercase().contains(it) } }
            if (idx < 0) e else {
                val kg = Gym.lbToKg(b.targets.isoLb.getOrElse(idx) { Gym.ISO_SLOTS[idx].defaultLb })
                RoutineEx(e.templateId, e.title, e.sets.map { (type, w, reps) -> if (type == "warmup" || w == null || reps <= 1) Triple(type, w, reps) else Triple(type, kg, reps) }, e.rest, e.notes)
            }
        }
        // lighter week: one work set per exercise (the first rep set; warm-ups and holds stay)
        val out = if (!s.light) exs else exs.map { e ->
            val first = e.sets.indexOfFirst { it.first != "warmup" && it.third > 1 }
            RoutineEx(e.templateId, e.title, e.sets.filterIndexed { i, t -> t.first == "warmup" || t.third <= 1 || i == first }, e.rest, e.notes)
        }
        return RoutineSpec(title, out, base.notes)
    }

    /**
     * An isometric routine with the target weights in its rep sets. Sets are never added or removed, also in a lighter week (you skip sets
     * then, the routine keeps them); warm-ups, holds and exercises without a target stay as they are. Pure.
     */
    fun isoWeights(plan: List<PEx>, isoLb: List<Double>): List<PEx> = plan.map { e ->
        val idx = Gym.ISO_SLOTS.indexOfFirst { sl -> sl.keys.any { e.title.lowercase().contains(it) } }
        if (idx < 0) e else {
            val kg = Gym.lbToKg(isoLb.getOrElse(idx) { Gym.ISO_SLOTS[idx].defaultLb })
            e.withSets(e.sets.map { if (it.warmup || it.kg == null || (it.reps ?: 0) <= 1) it else it.with(kg = kg) })
        }
    }

    /** Fills today's routine with the target weights (PUT on a routine this app created). Returns the routine id. */
    fun updateRoutine(ctx: Context, key: String, b: GymPlan.Built, s: Gym.Session): String {
        PreviewAsk.check(ctx)
        val api = HevyApi(key)
        val title = GymPlan.routineTitle(ctx, s)
        val id = GymStore.routineIds(ctx)[title] ?: throw IllegalStateException("Set up the Hevy routines first (Settings → Gym)")
        // read as it is in Hevy now: the old routine goes into the change log, and an isometric one keeps everything but its weights
        val cur = api.routine(id)
        val plan = HevyLib.planOf(cur)
        val name = cur.optString("title").ifBlank { title }
        val notes = if (cur.isNull("notes")) "" else cur.optString("notes")
        val before = GymLogSend.routineBody(name, notes, plan)
        val after = if (s.kind == Gym.Kind.COMPOUND) api.routineJson(specFor(ctx, api, b, s)) else GymLogSend.routineBody(name, notes, isoWeights(plan, b.targets.isoLb))
        val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), s.date.toString(), FixLog.Why.HEVY, FixLog.Kind.HEVY_ROUTINE, id, "Hevy routine $title",
            JSONObject().put("routine", before), JSONObject().put("routine", after), note = "filled Hevy routine $title with the target weights")
        FixWrite.recorded(ctx, rec) { api.putRoutineJson(id, after) }
        GymStore.addHistory(ctx, "Hevy: filled \"$title\" with targets for ${s.date}")
        return id
    }

    /** Logs the planned session in Hevy as a workout (start = now − 25 min) with the planned sets and weights. */
    fun markDone(ctx: Context, key: String, b: GymPlan.Built, s: Gym.Session): String {
        PreviewAsk.check(ctx)
        val api = HevyApi(key)
        val spec = specFor(ctx, api, b, s)
        val end = Instant.now()
        api.createWorkout(spec.title, "Logged from Training Today (planned sets)", end.minusSeconds(25 * 60), end, spec.exercises)
        GymStore.setDone(ctx, s.date)
        GymStore.addHistory(ctx, "Hevy: logged \"${spec.title}\" for ${s.date} as done")
        return "Logged in Hevy and marked done"
    }

    /** Opens the Hevy app (or its routine page / the Play Store). */
    fun startIntent(ctx: Context, routineId: String?): Intent {
        ctx.packageManager.getLaunchIntentForPackage("com.hevy")?.let { return it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        val uri = if (routineId != null) "https://hevy.com/routine/$routineId" else "market://details?id=com.hevy"
        return Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
