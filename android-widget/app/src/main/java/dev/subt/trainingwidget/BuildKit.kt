package dev.subt.trainingwidget

import org.json.JSONObject
import java.time.LocalDate
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * The build-in / build-out toolkit and the race taper picks, the pure part (no Android, unit-tested). The app only proposes; nothing is
 * written until you tap Apply ([PhaseWrites]), and each write is logged with Undo.
 *
 * Build-in / build-out (travel, and the refill days of a race build-out), future days only:
 *  - a 40m easy double at 17:30 on a day with exactly one easy or SubT run (same event as the app's other doubles);
 *  - a planned easy run of 40–65 min made 15 min longer (60m → 1h15);
 *  - SubT sessions get 5' easy before and 5' easy after (+10'), in the easy band the app's easy runs use; the SubT steps are untouched.
 *  TT, race and long-run days are never touched (no long-run extension, no double); a day that already has two runs gets no double, nor
 *  one whose run already covers 17:30–18:10. Days in a race's taper or on race day are left alone (the race rules win).
 *  A workout the app already changed (its text has a "Changed by Training Today (…:" line, or the change log tags it) is never changed again.
 *
 * Taper (race build-in), future days of the taper only, each shortening only on your tap:
 *  - drop the doubles: an app-added double is removed (saved first, Undo puts it back); one you planned yourself is advice only;
 *  - the long run about 9 days out (7–11) cut to 1h30 when it is longer than 1h35;
 *  - SubT reps −1/3 in race week (the repeat count only; every step's length and power band stays).
 *
 * Loads are never overestimated: an added session is minutes × the week's easy load per minute (intervals.icu's planned loads), rounded
 * down; a shortened one loses its planned load in proportion to the time it loses, the amount taken off rounded up (so the load left is
 * never overestimated).
 */
object BuildKit {
    enum class Tag(val label: String) { BUILD_IN("build-in"), BUILD_OUT("build-out"), TAPER("taper") }

    enum class Act { DOUBLE, EXTEND, WUCD, DROP_DOUBLE, LONG_CUT, SUBT_REPS, /** A missing ride or walk, added as its own event ([BuildDay]). */ BIKE, WALK }

    enum class Kind { EASY, SUBT, LONG, TT, OTHER }

    /** A planned event as intervals.icu has it. [load] is its planned load (null when it has none); [race] for RACE_* events. */
    data class Item(
        val id: Long, val date: LocalDate, val name: String, val type: String, val minutes: Int, val load: Double?, val desc: String?,
        val race: Boolean = false, val startMin: Int? = null,
    ) {
        val isRun get() = type.contains("Run", ignoreCase = true)
        val appAdded get() = desc?.contains("Added by Training Today") == true
        val isDouble get() = name.contains("(double)", ignoreCase = true)
        /** The text says the app already changed it ([tagLine]). */
        val changedByApp get() = changedText(desc)

        companion object {
            fun fromJson(o: JSONObject): Item? = runCatching {
                val start = o.optString("start_date_local")
                val date = LocalDate.parse(start.take(10))
                val mt = if (o.isNull("moving_time")) 0 else o.optInt("moving_time")
                val load = if (o.has("icu_training_load") && !o.isNull("icu_training_load")) o.optDouble("icu_training_load").takeIf { !it.isNaN() && it > 0 } else null
                val sm = start.takeIf { it.length >= 16 && it[10] == 'T' }?.let { it.substring(11, 13).toInt() * 60 + it.substring(14, 16).toInt() }
                Item(o.getLong("id"), date, if (o.isNull("name")) "" else o.optString("name"), o.optString("type"), (mt + 30) / 60, load,
                    if (o.isNull("description")) null else o.optString("description"), o.optString("category").startsWith("RACE"), sm)
            }.getOrNull()
        }
    }

    /**
     * One proposal. [load] is the change in load (+ added, − taken off; a [Pick.applicable] false pick is advice only). [eventId] is the
     * event changed or removed (null for a new double). [minutes] is the new length (double, extension, long-run cut).
     */
    data class Pick(
        val key: String, val act: Act, val date: LocalDate, val eventId: Long?, val title: String, val load: Double,
        val minutes: Int = 0, val applicable: Boolean = true, val note: String? = null,
    )

    /** A day the toolkit leaves alone, with why ("5K TT not touched"). */
    data class Skip(val date: LocalDate, val text: String)

    class Plan(val picks: List<Pick>, val skips: List<Skip>)

    const val DOUBLE_MIN = 40
    const val DOUBLE_START_MIN = 17 * 60 + 30
    const val DOUBLE_NAME = "Easy run (double)"
    const val EXTEND_MIN = 15
    const val WUCD_EACH = 5
    const val LONG_TO = 90
    const val LONG_FROM_MIN = 95
    const val LONG_DAYS_OUT = 9L
    /** SubT reps −1/3 ([SessionRules.shorten] by 33 %: 6 → 4, 4 → 3, 3 → 2). */
    const val SUBT_CUT_PCT = 33

    fun dayLabel(d: LocalDate) = "${d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)} ${d.dayOfMonth}"

    fun kind(i: Item): Kind = when {
        !i.isRun -> Kind.OTHER
        i.race || Streaks.isTtName(i.name) -> Kind.TT
        SubtWorkouts.isSubtWorkout(i.name) -> Kind.SUBT
        Zones.isLong(i.name, i.date.toString(), i.minutes * 60) -> Kind.LONG
        else -> Kind.EASY
    }

    /** Load of an added easy session of [minutes]: minutes × the week's easy load per minute, rounded down. */
    fun easyLoad(minutes: Int, easyRate: Double): Double = floor(minutes * easyRate.coerceAtLeast(0.0))

    /** Load of [add] more minutes of an easy run: at the lower of the run's own planned rate and the week's easy rate, rounded down. */
    fun extendLoad(i: Item, add: Int, easyRate: Double): Double {
        val own = i.load?.takeIf { i.minutes > 0 }?.let { it / i.minutes }
        return floor(add * (if (own != null) minOf(own, easyRate) else easyRate).coerceAtLeast(0.0))
    }

    /** The planned load a shortening takes off: the load × the share of time lost, rounded up (negative), so the load left is never
     *  overestimated. */
    fun cutLoad(load: Double?, oldSec: Int, newSec: Int): Double {
        if (load == null || oldSec <= 0 || newSec >= oldSec) return 0.0
        return -ceil(load * (oldSec - newSec).toDouble() / oldSec - 1e-9)
    }

    /** True when [desc] carries a "Changed by Training Today (<tag>:" line ([tagLine]) of any phase. */
    fun changedText(desc: String?): Boolean = desc != null && Tag.entries.any { desc.contains("Changed by Training Today (${it.label}:") }

    /** The run's kind the act works on (null: a double, which adds a new event). */
    fun kindFor(act: Act): Kind? = when (act) {
        Act.EXTEND -> Kind.EASY
        Act.WUCD, Act.SUBT_REPS -> Kind.SUBT
        Act.LONG_CUT -> Kind.LONG
        Act.DOUBLE, Act.DROP_DOUBLE, Act.BIKE, Act.WALK -> null
    }

    /**
     * Why the workout [i] can't take a rewrite [act] now (null: it can): read again just before the write, so a second Apply, or a workout
     * changed since the screen opened, never gets the change twice. [changed]: events the change log tags ([PhaseStore.tags]).
     */
    fun rewriteBlock(act: Act, i: Item, changed: Set<Long>): String? {
        if (i.changedByApp || i.id in changed) return "Already changed by the app"
        if (i.race || !i.isRun) return "Not a planned run"
        if (i.isDouble) return "A double is not changed"
        val want = kindFor(act) ?: return null
        if (kind(i) != want) return "It's not ${if (want == Kind.EASY) "an easy run" else if (want == Kind.SUBT) "a SubT session" else "a long run"} any more"
        if (act == Act.EXTEND && i.minutes !in EXTEND_RANGE) return "Only an easy run of 40–65 min is made longer"
        return null
    }

    /** Easy runs of this length (minutes) can be made [EXTEND_MIN] longer. */
    val EXTEND_RANGE = 40..65

    /** True when [i] (a run with a start time) overlaps the double's slot ([DOUBLE_START_MIN] for [DOUBLE_MIN] minutes). */
    fun overlapsDouble(i: Item): Boolean {
        val st = i.startMin ?: return false
        val end = st + i.minutes
        return st < DOUBLE_START_MIN + DOUBLE_MIN && end > DOUBLE_START_MIN
    }

    /** Days in a race's taper or on race day ([RacePhases.on]): the toolkit leaves them alone. */
    fun raceBlocked(d: LocalDate, races: List<Streaks.RaceRef>): RacePhases.Stage? =
        RacePhases.on(d, races)?.stage?.takeIf { it == RacePhases.Stage.TAPER || it == RacePhases.Stage.RACE_DAY }

    // ---------------------------------------------------------------- build-in / build-out

    /**
     * The toolkit's picks for the days in [from]..[to] after [today]. [easyRate]: the week's easy load per minute; [easyPct] the easy power
     * range ("61-65%") the app's easy runs use. [tag] names the phase in each pick's key. [races]: A / B / C races; days in a race's taper
     * or on race day are left alone. At most one double a week ([doubled]: days that have one already), none where [noDouble]. [changed]: events the change log tags ([PhaseStore.tags]); they are never changed again.
     */
    fun buildPicks(items: List<Item>, today: LocalDate, from: LocalDate, to: LocalDate, easyRate: Double, easyPct: String, tag: Tag,
                   races: List<Streaks.RaceRef> = emptyList(), changed: Set<Long> = emptySet(), doubled: Set<LocalDate> = emptySet(), noDouble: (LocalDate) -> Boolean = { false }): Plan {
        val picks = ArrayList<Pick>(); val skips = ArrayList<Skip>()
        // one double a week: the days that have one now, then the ones picked here
        val weekDoubles = (doubled + Doubles.days(items.filter { it.isRun && !it.race && !it.date.isBefore(today) }.map { Doubles.Run(it.date, it.name, it.minutes * 60, true) })).toHashSet()
        fun inWindow(i: Item) = i.date.isAfter(today) && !i.date.isBefore(from) && !i.date.isAfter(to)
        // race events by category, whatever their type: the race day is skipped
        val raceDays = items.filter { it.race && inWindow(it) }.groupBy { it.date }
        val days = items.filter { it.isRun && inWindow(it) }.groupBy { it.date }.toSortedMap()
        for (d in raceDays.keys.filter { it !in days.keys }.sorted()) skips += Skip(d, "${dayLabel(d)} · ${raceDays.getValue(d).first().name.take(28)} not touched")
        for ((d, runs) in days) {
            val race = raceDays[d]?.firstOrNull()
            if (race != null) { skips += Skip(d, "${dayLabel(d)} · ${race.name.take(28)} not touched"); continue }
            val blocked = raceBlocked(d, races)
            if (blocked != null) { skips += Skip(d, "${dayLabel(d)} · race ${blocked.label}: not touched"); continue }
            val tt = runs.firstOrNull { kind(it) == Kind.TT }
            if (tt != null) { skips += Skip(d, "${dayLabel(d)} · ${tt.name.take(28)} not touched"); continue }
            val long = runs.firstOrNull { kind(it) == Kind.LONG }
            if (long != null) { skips += Skip(d, "${dayLabel(d)} · long run not extended"); continue }
            if (runs.size == 1) {
                val r = runs[0]
                if (!r.isDouble && (kind(r) == Kind.EASY || kind(r) == Kind.SUBT)) {
                    if (overlapsDouble(r)) skips += Skip(d, "${dayLabel(d)} · no double: the run at ${Swaps.hhmm(r.startMin ?: 0)} takes the ${Swaps.hhmm(DOUBLE_START_MIN)} slot")
                    else if (noDouble(d)) skips += Skip(d, "${dayLabel(d)} · no double: you travel")
                    else if (Doubles.weekTaken(d, weekDoubles)) skips += Skip(d, "${dayLabel(d)} · no double: one a week")
                    else {
                        picks += Pick("${tag.name}-dbl-$d", Act.DOUBLE, d, null, "${dayLabel(d)} · ${Swaps.hhmm(DOUBLE_START_MIN)} · easy ${DOUBLE_MIN}m double",
                            easyLoad(DOUBLE_MIN, easyRate), DOUBLE_MIN)
                        weekDoubles += d
                    }
                }
            } else skips += Skip(d, "${dayLabel(d)} · already a double")
            for (r in runs) {
                if (r.isDouble) continue
                if (r.changedByApp || r.id in changed) { if (kind(r) == Kind.EASY || kind(r) == Kind.SUBT) skips += Skip(d, "${dayLabel(d)} · ${r.name.take(24)}: already changed by the app"); continue }
                when (kind(r)) {
                    Kind.EASY -> if (r.minutes in EXTEND_RANGE && extendText(r.desc, r.minutes, r.minutes + EXTEND_MIN, easyPct) != null)
                        picks += Pick("${tag.name}-ext-${r.id}", Act.EXTEND, d, r.id, "${dayLabel(d)} · ${r.name.take(24)} ${Fmt.dur(r.minutes)} → ${Fmt.dur(r.minutes + EXTEND_MIN)}",
                            extendLoad(r, EXTEND_MIN, easyRate), r.minutes + EXTEND_MIN)
                    Kind.SUBT -> if (addWuCd(r.desc, WUCD_EACH, easyPct) != null)
                        picks += Pick("${tag.name}-wucd-${r.id}", Act.WUCD, d, r.id, "${dayLabel(d)} · ${r.name.take(24)} +${2 * WUCD_EACH}' easy",
                            easyLoad(2 * WUCD_EACH, easyRate), r.minutes + 2 * WUCD_EACH)
                    else -> Unit
                }
            }
        }
        return Plan(picks, skips)
    }

    // ---------------------------------------------------------------- taper

    /** The taper picks for [race] from the day after [today] to race eve. [changed]: events the change log tags; never shortened again. */
    fun taperPicks(items: List<Item>, today: LocalDate, race: Streaks.RaceRef, easyRate: Double, changed: Set<Long> = emptySet()): Plan {
        val picks = ArrayList<Pick>(); val skips = ArrayList<Skip>()
        val start = RacePhases.taperStart(race)
        val runs = items.filter { it.isRun && !it.race && it.date.isAfter(today) && !it.date.isBefore(start) && it.date.isBefore(race.date) }
        fun out(d: LocalDate) = ChronoUnit.DAYS.between(d, race.date)
        // doubles: the shorter easy run of a day with two runs
        for ((d, rs) in runs.groupBy { it.date }.toSortedMap()) {
            if (rs.size < 2) continue
            val second = rs.filter { it.isDouble }.minByOrNull { it.minutes } ?: rs.filter { kind(it) == Kind.EASY }.minByOrNull { it.minutes } ?: continue
            val load = -(second.load ?: easyLoad(second.minutes, easyRate))
            picks += if (second.appAdded) Pick("TAPER-drop-${second.id}", Act.DROP_DOUBLE, d, second.id, "${dayLabel(d)} · drop the double (${Fmt.dur(second.minutes)}) · ${out(d)} days out", load)
            else Pick("TAPER-drop-${second.id}", Act.DROP_DOUBLE, d, second.id, "${dayLabel(d)} · skip the double (${Fmt.dur(second.minutes)}) · ${out(d)} days out", load,
                applicable = false, note = "You planned it: advice only, remove it yourself in intervals.icu")
        }
        // the long run about 9 days out
        fun fresh(i: Item) = !i.changedByApp && i.id !in changed
        runs.filter { kind(it) == Kind.LONG && fresh(it) && it.minutes > LONG_FROM_MIN && out(it.date) in 7L..11L }.minByOrNull { abs(out(it.date) - LONG_DAYS_OUT) }?.let { l ->
            val text = longCutText(l.desc, l.minutes, LONG_TO)
            if (text != null) {
                val newSec = PowerBars.parseDescription(text).sumOf { it.seconds }.takeIf { it > 0 } ?: LONG_TO * 60
                val oldSec = PowerBars.parseDescription(l.desc).sumOf { it.seconds }.takeIf { it > 0 } ?: l.minutes * 60
                picks += Pick("TAPER-long-${l.id}", Act.LONG_CUT, l.date, l.id, "${dayLabel(l.date)} · long run ${Fmt.dur(l.minutes)} → ${Fmt.durSec(newSec)} · ${out(l.date)} days out",
                    cutLoad(l.load, oldSec, newSec), (newSec + 30) / 60)
            } else skips += Skip(l.date, "${dayLabel(l.date)} · long run: its steps can't be shortened here")
        }
        // SubT reps −1/3 in race week
        for (r in runs.filter { kind(it) == Kind.SUBT && fresh(it) && out(it.date) in 1L..7L }) {
            val s = subtReps(r.desc)
            if (s == null) { skips += Skip(r.date, "${dayLabel(r.date)} · ${r.name.take(24)}: too few reps to cut"); continue }
            picks += Pick("TAPER-reps-${r.id}", Act.SUBT_REPS, r.date, r.id, "${dayLabel(r.date)} · ${r.name.take(24)} reps ${s.note}",
                cutLoad(r.load, s.oldSeconds, s.newSeconds), (s.newSeconds + 30) / 60)
        }
        return Plan(picks.sortedBy { it.date }, skips.sortedBy { it.date })
    }

    // ---------------------------------------------------------------- workout text

    private val STEP_START = Regex("""^\s*-""")

    private fun totalSec(desc: String?) = PowerBars.parseDescription(desc).sumOf { it.seconds }

    /**
     * [desc] with an easy step of [each] minutes before the first block of steps and one after the last, each on its own (blank lines
     * around it, so it never joins a repeat set). The power range is [easyPct], the one the app's easy runs use; every other line stays as
     * it is. Null when the text has no steps, or the total doesn't come out exactly 2 × [each] minutes longer.
     */
    fun addWuCd(desc: String?, each: Int, easyPct: String): String? {
        if (desc.isNullOrBlank() || each <= 0) return null
        val lines = desc.lines()
        val old = totalSec(desc)
        if (old <= 0) return null
        // blocks: runs of non-blank lines
        val blocks = ArrayList<IntRange>()
        var i = 0
        while (i < lines.size) {
            if (lines[i].isBlank()) { i++; continue }
            val st = i
            while (i < lines.size && lines[i].isNotBlank()) i++
            blocks += st until i
        }
        val withSteps = blocks.filter { b -> b.any { STEP_START.containsMatchIn(lines[it]) && PowerBars.secondsIn(lines[it].trim()) > 0 } }
        if (withSteps.isEmpty()) return null
        val first = withSteps.first().first; val last = withSteps.last().last
        val step = "- ${each}m $easyPct"
        val out = ArrayList<String>()
        out += lines.subList(0, first)
        out += step; out += ""
        out += lines.subList(first, last + 1)
        out += ""; out += step
        out += lines.subList(last + 1, lines.size)
        val text = out.joinToString("\n")
        return text.takeIf { totalSec(it) == old + 2 * each * 60 }
    }

    /**
     * An easy run from [fromMin] to [toMin] minutes ([FitnessPlan.editSteps]: one step resized, or the extra minutes as a last easy step).
     * Null when the steps can't be read, or the total doesn't change by exactly the minutes added.
     */
    fun extendText(desc: String?, fromMin: Int, toMin: Int, easyPct: String): String? {
        val text = FitnessPlan.editSteps(desc, fromMin, toMin, easyPct) ?: return null
        val old = totalSec(desc)
        val new = totalSec(text)
        return text.takeIf { if (old > 0) new == old + (toMin - fromMin) * 60 else new == toMin * 60 }
    }

    /** SubT reps −1/3: the repeat count only ([SessionRules.shorten]); null when the session has no repeats to cut. */
    fun subtReps(desc: String?): SessionRules.Shortened? = SessionRules.shorten(desc, SUBT_CUT_PCT)?.takeIf { it.note.contains("×") }

    /**
     * The long run cut from [fromMin] to about [toMin]: one main step scaled ([SessionRules.shorten]), else the minutes taken off the last
     * step that can lose them ([FitnessPlan.editSteps]). Null unless the result is within 5 min of [toMin].
     */
    fun longCutText(desc: String?, fromMin: Int, toMin: Int): String? {
        if (desc.isNullOrBlank() || fromMin <= toMin) return null
        val pct = ((1.0 - toMin.toDouble() / fromMin) * 100).roundToInt()
        fun ok(t: String?) = t != null && totalSec(t).let { it > 0 && abs(it - toMin * 60) <= 5 * 60 }
        val a = SessionRules.shorten(desc, pct)?.text
        if (ok(a)) return a
        val b = FitnessPlan.editSteps(desc, fromMin, toMin, "")
        return if (ok(b) && b != desc) b else null
    }

    /** The line added at the end of a changed workout's text, so intervals.icu shows what changed and why. */
    fun tagLine(tag: Tag, what: String) = "Changed by Training Today (${tag.label}: $what)"

    /** The note of an added double: "Added by Training Today (build-in double)". */
    fun doubleNote(tag: Tag) = "Added by Training Today (${tag.label} double)"

    /** [text] with the tag line added at the end. */
    fun tagged(text: String, tag: Tag, what: String): String = text.trimEnd() + "\n\n" + tagLine(tag, what)
}

/**
 * Projections for the picks (pure): intervals.icu's exp model ([WhatIf.simulate], with its per-sport factors, as [LoadImpact]) played to the
 * end of the phase window as planned and with the picks; Form as intervals.icu shows it ([WhatIf.Series.formShownOn]).
 */
object PhaseProj {
    class Proj(val base: WhatIf.Series, val alt: WhatIf.Series)

    /** The Form guard: −20 / −25 / −30 (default, intervals.icu's high-risk line) or off (0). */
    val GUARDS = listOf(-20, -25, -30, 0)
    const val DEFAULT_GUARD = -30

    fun project(s: Snapshot, today: LocalDate, until: LocalDate, changes: List<LoadImpact.Change>): Proj? {
        val base = WhatIf.baseLoads(s, today)
        if (base.isEmpty() || until.isBefore(today)) return null
        val plan = WhatIf.simulate(s, today, base, until) ?: return null
        val fm = if (s.loadFactors.isNotEmpty()) s.loadFactors else LoadFactors.current
        val live = changes.filter { !it.date.isBefore(today) && !it.date.isAfter(until) && it.load != 0.0 }
        val loads = LinkedHashMap(base)
        for (c in live) loads[c.date] = ((loads[c.date] ?: 0.0) + LoadFactors.fit(c.type, c.load, fm)).coerceAtLeast(0.0)
        val sim = WhatIf.simulate(s, today, loads, until) ?: return null
        val ka = LoadModel.K_FATIGUE
        val atl = sim.atl.mapIndexed { i, a ->
            var v = a
            for (c in live) {
                val k = ChronoUnit.DAYS.between(c.date, sim.dates[i]).toInt()
                if (k >= 0) v += (LoadFactors.fat(c.type, c.load, fm) - LoadFactors.fit(c.type, c.load, fm)) * ka * Math.pow(1 - ka, k.toDouble())
            }
            v
        }
        return Proj(plan, WhatIf.Series(sim.dates, sim.ctl, atl))
    }

    /** The lowest shown Form from [from] to [to] (date and value), or null. */
    fun minForm(sr: WhatIf.Series, from: LocalDate, to: LocalDate): Pair<LocalDate, Double>? =
        sr.dates.filter { !it.isBefore(from) && !it.isAfter(to) }.mapNotNull { d -> sr.formShownOn(d)?.let { d to it } }.minByOrNull { it.second }

    /** True when the guard is on and any day from [from] to [to] would end below it with the picks. */
    fun overGuard(p: Proj, from: LocalDate, to: LocalDate, guard: Int): Boolean {
        if (guard >= 0) return false
        val m = minForm(p.alt, from, to) ?: return false
        return Math.round(m.second) < guard
    }

    private fun dTxt(d: Long) = if (d > 0) "+$d" else if (d < 0) "−${-d}" else "0"

    private fun delta1(v: Double): String { val r = Math.round(v * 10) / 10.0; return if (r == 0.0) "0.0" else WhatIf.signed1(r) }

    /** "Sun: Form −24% (−10) · Fitness 60.0 (+1.2)" on [day]: the value with the picks, the change in brackets. */
    fun endLine(p: Proj, day: LocalDate, pct: Boolean = FormCalc.percent): String? {
        val fb = p.base.formShownOn(day) ?: return null; val fa = p.alt.formShownOn(day) ?: return null
        val cb = p.base.ctlOn(day) ?: return null; val ca = p.alt.ctlOn(day) ?: return null
        val a = Math.round(fa); val b = Math.round(fb)
        return "${day.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)}: Form ${FormCalc.fmt(a.toDouble(), pct)} (${dTxt(a - b)}) · Fitness ${WhatIf.f1(ca)} (${delta1(ca - cb)})"
    }

    /** "Race morning: Fatigue 41 (−7) · Form +19% (+3)": the end of race eve, with the picks, the change in brackets. */
    fun raceMorningLine(p: Proj, race: LocalDate, pct: Boolean = FormCalc.percent): String? {
        val eve = race.minusDays(1)
        val ab = p.base.atlOn(eve) ?: return null; val aa = p.alt.atlOn(eve) ?: return null
        val fb = p.base.formShownOn(eve) ?: return null; val fa = p.alt.formShownOn(eve) ?: return null
        val a1 = Math.round(aa); val a0 = Math.round(ab); val f1 = Math.round(fa); val f0 = Math.round(fb)
        return "Race morning: Fatigue $a1 (${dTxt(a1 - a0)}) · Form ${FormCalc.fmt(f1.toDouble(), pct)} (${dTxt(f1 - f0)})"
    }

    /** The changes of [picks] (applicable ones) as load changes on their days. */
    fun changes(picks: List<BuildKit.Pick>): List<LoadImpact.Change> = picks.filter { it.applicable && it.load != 0.0 }.map { LoadImpact.Change(it.date, it.load, if (it.act == BuildKit.Act.BIKE) "Ride" else if (it.act == BuildKit.Act.WALK) "Walk" else "Run") }

    // ---------------------------------------------------------------- refill the valley

    /** Build-out refill: how far Fitness is back from the low since the trip started ([low]) toward the pre-trip value ([pre]), 0..1. */
    fun refillProgress(now: Double, pre: Double, low: Double): Double {
        if (now >= pre) return 1.0
        val span = pre - minOf(low, now)
        if (span <= 0) return 1.0
        return ((now - minOf(low, now)) / span).coerceIn(0.0, 1.0)
    }

    /** The first day the planned Fitness reaches [pre], or null within the series. */
    fun backBy(sr: WhatIf.Series, pre: Double): LocalDate? = sr.dates.firstOrNull { d -> (sr.ctlOn(d) ?: 0.0) >= pre }
}
