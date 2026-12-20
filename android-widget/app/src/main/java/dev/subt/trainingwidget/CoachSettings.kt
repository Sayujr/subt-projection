package dev.subt.trainingwidget

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.roundToInt

/** The Coach tab's settings (main process only; the service gets them in [WattsonStart] and [WattsonCoachConfig]). */
object CoachPrefs {
    private fun sp(ctx: Context): SharedPreferences = ctx.getSharedPreferences("wattson_coach", Context.MODE_PRIVATE)

    /** Run types with their own talk level, metrics and ECG switch. */
    val TYPES = listOf(WRunType.SUBT, WRunType.EASY, WRunType.LONG, WRunType.RECOVERY, WRunType.RACE)

    fun talk(ctx: Context, t: WRunType): WTalk = runCatching { WTalk.valueOf(sp(ctx).getString("talk_${t.name}", null) ?: "CHATTY") }.getOrDefault(WTalk.CHATTY)
    fun setTalk(ctx: Context, t: WRunType, v: WTalk) = sp(ctx).edit().putString("talk_${t.name}", v.name).apply()

    /** Extra numbers on the live screen besides power and heart rate (always shown): "cadence", "dfa", "gct", "fp" (Stryd form power, % of power; off by default). */
    // Power and heart rate are always on the live screen (you run by them); these are the extras. No pace.
    val METRICS = listOf("cadence" to "Cadence", "dfa" to "α1", "gct" to "GCT", "fp" to "Form power")
    private val METRIC_DEFAULT = setOf("cadence", "dfa")
    fun metrics(ctx: Context, t: WRunType): Set<String> = sp(ctx).getStringSet("metrics_${t.name}", null) ?: METRIC_DEFAULT
    fun setMetrics(ctx: Context, t: WRunType, v: Set<String>) = sp(ctx).edit().putStringSet("metrics_${t.name}", HashSet(v)).apply()

    fun ecg(ctx: Context, t: WRunType): Boolean = sp(ctx).getBoolean("ecg_${t.name}", false)
    fun setEcg(ctx: Context, t: WRunType, on: Boolean) = sp(ctx).edit().putBoolean("ecg_${t.name}", on).apply()

    /** Between reps: "book" (your audiobook plays; Wattson pauses it to speak), "fun" (push music the whole run), "silence". */
    fun audio(ctx: Context): String = sp(ctx).getString("audio", "book") ?: "book"
    fun setAudio(ctx: Context, v: String) = sp(ctx).edit().putString("audio", v).apply()

    /** The "Push" playlist folder (a document tree URI), or null: then nothing plays during reps. */
    fun pushFolder(ctx: Context): String? = sp(ctx).getString("push_folder", null)
    fun setPushFolder(ctx: Context, uri: String?) = sp(ctx).edit().putString("push_folder", uri).apply()

    fun showStrip(ctx: Context): Boolean = sp(ctx).getBoolean("show_strip", false)
    fun setShowStrip(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("show_strip", on).apply()

    /** Remembered sensors: Bluetooth address and the name it advertised. */
    fun stryd(ctx: Context): Pair<String, String>? = sp(ctx).getString("stryd_addr", null)?.let { it to (sp(ctx).getString("stryd_name", null) ?: "Stryd") }
    fun h10(ctx: Context): Pair<String, String>? = sp(ctx).getString("h10_addr", null)?.let { it to (sp(ctx).getString("h10_name", null) ?: "Polar H10") }
    fun setStryd(ctx: Context, addr: String?, name: String?) = sp(ctx).edit().putString("stryd_addr", addr).putString("stryd_name", name).apply()
    fun setH10(ctx: Context, addr: String?, name: String?) = sp(ctx).edit().putString("h10_addr", addr).putString("h10_name", name).apply()

    fun easyCap(ctx: Context): Int = sp(ctx).getInt("easy_cap", 135)
    fun setEasyCap(ctx: Context, v: Int) = sp(ctx).edit().putInt("easy_cap", v.coerceIn(110, 175)).apply()
    fun subtCap(ctx: Context): Int = sp(ctx).getInt("subt_cap", 172)
    fun setSubtCap(ctx: Context, v: Int) = sp(ctx).edit().putInt("subt_cap", v.coerceIn(140, 195)).apply()

    /** "What you told me": kinds of line you switched off ("form", "cadence", "praise", "band", "numbers"). */
    val MUTES = listOf("band" to "No band corrections", "cadence" to "No cadence nudges", "form" to "No form notes", "praise" to "No praise", "numbers" to "No time checks")
    fun mutes(ctx: Context): Set<String> = sp(ctx).getStringSet("mutes", null) ?: emptySet()
    fun setMutes(ctx: Context, v: Set<String>) = sp(ctx).edit().putStringSet("mutes", HashSet(v)).apply()

    /** Today's morning briefing was listened to / dismissed. */
    fun briefingDone(ctx: Context): String? = sp(ctx).getString("brief_done", null)
    fun setBriefingDone(ctx: Context, date: String) = sp(ctx).edit().putString("brief_done", date).apply()
}

/** Today's startable workouts, the plan Wattson runs, and the start bundle. */
object WattsonPlanner {
    /** The coach's run type for a planned run (same reading as the rest of the app: [Weather.typeOf]). */
    fun runType(w: Workout): WRunType = when {
        w.status == WorkoutStatus.RACE -> WRunType.RACE
        Regex("(?i)\\brecovery\\b").containsMatchIn(w.name) -> WRunType.RECOVERY
        else -> when (Weather.typeOf(w)) {
            Weather.RunType.TT -> WRunType.RACE
            Weather.RunType.SUBT -> WRunType.SUBT
            Weather.RunType.LONG -> WRunType.LONG
            Weather.RunType.EASY -> WRunType.EASY
        }
    }

    fun isRun(w: Workout) = w.type.contains("Run", ignoreCase = true)

    /** Today's intervals.icu calendar items that can be started: planned runs (main run first), then planned gym. */
    fun today(s: Snapshot?): Pair<List<Workout>, List<Workout>> {
        if (s == null) return emptyList<Workout>() to emptyList()
        val today = LocalDate.now().toString()
        val items = s.workouts.filter { (it.date.isEmpty() || it.date == today) && it.status != WorkoutStatus.DONE && it.eventId != null }
        val runs = items.filter { isRun(it) }.sortedWith(compareByDescending<Workout> { it.load }.thenByDescending { it.seconds })
        val gym = items.filter { GymPlan.isGym(it) }
        return runs to gym
    }

    /** "4×8 SubT · 6:45" for the widget and the strip. */
    fun shortLabel(w: Workout): String {
        val t = startTime(w)?.let { String.format(java.util.Locale.US, "%d:%02d", it.hour.let { h -> if (h % 12 == 0) 12 else h % 12 }, it.minute) }
        return listOfNotNull(w.name.take(28), t).joinToString(" · ")
    }

    fun startTime(w: Workout): LocalDateTime? = w.startLocal?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }
        ?.takeIf { it.hour != 0 || it.minute != 0 }

    /** Steps from an intervals.icu event (its workout_doc), read like the workout page: power from notes, HR-only steps get the Easy band. */
    fun planFrom(event: JSONObject?, w: Workout, cp: Double?): WPlan {
        val type = runType(w)
        val doc = event?.optJSONObject("workout_doc")
        val desc = event?.takeIf { !it.isNull("description") }?.optString("description")
        val base = runCatching { WorkoutDetail.flattenPlan(doc, cp) }.getOrDefault(emptyList())
        val plan = if (base.isEmpty()) base else runCatching {
            val matched = PowerBars.matchSteps(base.map { it.seconds }, PowerBars.parseDescription(desc))
            WorkoutDetail.flattenPlan(doc, cp, notes = matched.map { it?.note }, easyFallback = true,
                roles = WorkoutDetail.Roles(matched, WorkoutDetail.isAllWorkName(w.name)))
        }.getOrDefault(base)
        val steps = plan.mapIndexed { i, p ->
            val (lo, hi) = when {
                p.loW != null && !p.hrTarget -> p.loW to p.hiW
                p.note != null && cp != null -> p.note.lo / 100 * cp to p.note.hi / 100 * cp
                else -> null to null
            }
            WStep(i, kindOf(p.kind), p.seconds, p.distance.takeIf { it > 0 }, lo, hi, p.hrLo, p.hrHi, p.kind.label)
        }.ifEmpty {
            // no structured steps: one step of the planned time
            listOf(WStep(0, WStepKind.WORK, (w.plannedSeconds.takeIf { it > 0 } ?: w.seconds).coerceAtLeast(600), w.plannedDistanceM, null, null, label = w.name))
        }
        return WPlan(w.eventId, w.name, w.date.ifEmpty { LocalDate.now().toString() }, type, steps, cp)
    }

    private fun kindOf(k: WorkoutDetail.Kind): WStepKind = when (k) {
        WorkoutDetail.Kind.WARMUP -> WStepKind.WARMUP
        WorkoutDetail.Kind.WORK, WorkoutDetail.Kind.TEST -> WStepKind.WORK
        WorkoutDetail.Kind.RECOVERY -> WStepKind.REST
        WorkoutDetail.Kind.COOLDOWN -> WStepKind.COOLDOWN
        WorkoutDetail.Kind.OTHER -> WStepKind.OTHER
    }

    fun cp(ctx: Context): Double? = Prefs.cpOverride(ctx) ?: Prefs.snapshot(ctx)?.runFtp

    /** Fetches today's event for [w] from intervals.icu (background thread) and builds its plan; offline it falls back to one step. */
    fun fetchPlan(ctx: Context, w: Workout, done: (WPlan) -> Unit) {
        val app = ctx.applicationContext
        Thread {
            val cp = cp(app)
            val ev = runCatching {
                val creds = Prefs.credentials(app) ?: return@runCatching null
                val d = runCatching { LocalDate.parse(w.date) }.getOrDefault(LocalDate.now())
                IcuApi(creds).fetchEventsRaw(d, d).firstOrNull { it.optLong("id") == w.eventId }
            }.getOrNull()
            done(planFrom(ev, w, cp))
        }.start()
    }

    /** The weather for a run starting about now (or at its planned time): temperature (feels-like) and dew point, °F. */
    data class Wx(val tempF: Double?, val dewF: Double?, val tempC: Double?, val dewC: Double?)

    fun weather(ctx: Context, at: Long = System.currentTimeMillis() / 1000): Wx? = runCatching {
        val p = RunWindows.plan(ctx, LocalDate.now()) ?: return@runCatching null
        val h = p.hours.lastOrNull { it.t <= at } ?: p.hours.firstOrNull() ?: return@runCatching null
        val tc = h.feels ?: h.temp
        Wx(tc?.let { it * 9 / 5 + 32 }, h.dew?.let { it * 9 / 5 + 32 }, tc, h.dew)
    }.getOrNull()

    /** "72°F (22°C) · dew 63°F (17°C)" */
    fun wxLine(x: Wx): String = listOfNotNull(
        x.tempF?.let { "${it.roundToInt()}°F (${x.tempC!!.roundToInt()}°C)" },
        x.dewF?.let { "dew ${it.roundToInt()}°F (${x.dewC!!.roundToInt()}°C)" }).joinToString(" · ")

    /** The heat note: what the coach will allow for the dew point (same rule as [WattsonBrain]). */
    fun heatNote(x: Wx?): String? {
        val dew = x?.dewF ?: return null
        return when {
            dew > 65 -> "Humid: the coach allows +4 bpm and +3% drift today"
            dew > 60 -> "A bit humid: the coach allows +2 bpm and +2% drift today"
            else -> null
        }
    }

    /** Everything the service needs, from the Coach settings. [mode]: "run", or "watch" (the clock starts when running is detected). */
    fun buildStart(ctx: Context, plan: WPlan?, mode: String, ecg: Boolean, audio: String, wx: Wx?): WattsonStart {
        val told = WattsonCoachConfig.toldList(ctx)
        val talk = WRunType.values().associateWith { t ->
            WattsonCoachConfig.level(if (t in CoachPrefs.TYPES) CoachPrefs.talk(ctx, t) else WTalk.CHATTY, t, told)
        }
        WattsonCoachConfig.write(ctx, WattsonCoachConfig.Cfg(CoachPrefs.pushFolder(ctx), CoachPrefs.mutes(ctx)))
        return WattsonStart(plan, mode, talk, CoachPrefs.stryd(ctx)?.first, CoachPrefs.h10(ctx)?.first, ecg, audio,
            wx?.tempF, wx?.dewF, Prefs.lt1(ctx), CoachPrefs.easyCap(ctx), CoachPrefs.subtCap(ctx))
    }

    /** Minutes until [w]'s planned start (negative once passed), or null without a time. */
    fun minutesTo(w: Workout, now: LocalDateTime = LocalDateTime.now(ZoneId.systemDefault())): Long? =
        startTime(w)?.let { java.time.Duration.between(now, it).toMinutes() }
}
