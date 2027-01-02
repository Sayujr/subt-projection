package dev.subt.trainingwidget

import android.content.Context
import android.widget.LinearLayout
import dev.subt.trainingwidget.Report.Kind
import dev.subt.trainingwidget.Report.M
import dev.subt.trainingwidget.Report.Span
import org.json.JSONObject
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** The pages behind a report: one for each area, over the same period. */
internal object ReportAreas {
    fun of(a: ReportActivity, col: LinearLayout, x: ReportActivity.Area): List<Pair<String, () -> Unit>> = P(a, col).let { p -> if (a.span.from > a.today) emptyList() else when (x) {
        ReportActivity.Area.RUNNING -> listOf("running" to p::running, "running mix" to p::runMix, "running months" to p::runMonths, "runs" to p::runs)
        ReportActivity.Area.SUBT -> listOf("subt" to p::subt)
        ReportActivity.Area.GYM -> listOf("muscles" to p::muscles, "gym sets" to p::gymSets, "lifts" to p::lifts, "gym months" to p::gymMonths)
        ReportActivity.Area.BODY -> listOf("body short" to p::bodyShort, "body" to p::body)
        ReportActivity.Area.FOOD -> listOf("food" to p::food)
        ReportActivity.Area.GOALS -> listOf("goals short" to p::goalsShort, "goal days" to p::goalDays, "glance" to p::glance, "streaks" to p::streaks, "reached" to p::reached, "weeks" to p::weeks)
        ReportActivity.Area.TRIPS -> listOf("trip" to p::trip, "walks" to p::walked, "hikes" to p::hikes)
    } }

    /** The heaviest working set of each main lift, in lb, and its day. */
    fun tops(ctx: Context, from: LocalDate, to: LocalDate): Map<Gym.Lift, Pair<Double, LocalDate>> {
        val out = HashMap<Gym.Lift, Pair<Double, LocalDate>>()
        for (w in GymStore.hevyCached(ctx)) { val d = w.date() ?: continue; if (d < from || d > to) continue
            for (e in w.exercises) { val l = Gym.liftOfExercise(e.title) ?: continue; val x = e.logs.filter { !it.warmup && it.reps > 0 }.maxOfOrNull { it.weightLb } ?: continue; if (x > (out[l]?.first ?: 0.0)) out[l] = x to d } }
        return out
    }
    enum class Part(val label: String, val color: Int, val groups: List<GymOverload.Group>) {
        LEGS("Legs", 0xFFFF7A1A.toInt(), listOf(GymOverload.Group.QUADS, GymOverload.Group.HAMSTRINGS, GymOverload.Group.GLUTES, GymOverload.Group.CALVES)), BACK("Back", 0xFF4DA3F5.toInt(), listOf(GymOverload.Group.BACK)),
        ARMS("Arms", 0xFFC8F03A.toInt(), listOf(GymOverload.Group.BICEPS, GymOverload.Group.TRICEPS)), CORE("Core", 0xFFFF3287.toInt(), listOf(GymOverload.Group.CORE)),
        SHOULDERS("Shoulders", 0xFFA06CFF.toInt(), listOf(GymOverload.Group.SHOULDERS)), CHEST("Chest", 0xFF00D8C8.toInt(), listOf(GymOverload.Group.CHEST))
    }

    private class P(val a: ReportActivity, val col: LinearLayout) {
        val ui = a.ui; val s = a.span; val b = a.b; val last = minOf(s.to, a.today); val prev = Report.against(b, s); val year = b.year(s)
        private fun months(c: LinearLayout, m: M, v: List<Double?> = year.map { b.value(m, it) }, color: Int = m.color, bare: (Double) -> String = { Report.bare(m, it) }, full: (Double) -> String = { Report.text(m, it) }, h: Int = 130) =
            a.bars(c, year.map { it.letter }, year.map { it.title }, v, color, bare, full, h, on = year.indexOfFirst { it.from == Report.span(Kind.MONTH, last).from }.takeIf { s.kind == Kind.MONTH } ?: -1) { a.openSpan(year[it]) }
        private fun find(l: List<M>): List<Triple<String, Int, CharSequence>> { val c = Report.changes(b, s, prev).filter { it.m in l }; val out = ArrayList<Triple<String, Int, CharSequence>>()
            fun add(h: String, x: Report.Change) { val t = Report.sentence(x, prev); out += Triple(h, x.m.color, a.colored(x.m.color, t.first, t.second)) }
            c.filter { it.score > 0.02 }.maxByOrNull { it.score }?.let { add("Went well", it) }; c.filter { it.score < -0.02 }.minByOrNull { it.score }?.let { add("Slipped", it) }; return out }

        // ---------------------------------------------------------------- running
        fun running() {
            a.short(find(listOf(M.DIST, M.SUBT, M.LONG)))
            val c = a.card("This ${s.kind.label.lowercase()}"); fun big(m: M) = b.value(m, s)?.let { v -> Rep.Big(m.label, Report.text(m, v), b.value(m, prev.from, prev.to)?.let { "was ${Report.text(m, it)}" }) }
            Rep.bigs(ui, c, listOfNotNull(big(M.DIST), big(M.RUNS), big(M.TIME))); Rep.bigs(ui, c, listOfNotNull(big(M.SUBT), big(M.LONG), big(M.LOAD)), 12); a.tip(c, "\"Was\" = ${prev.name}.")
        }
        fun runMix() {
            val w = Report.mix(b, if (s.kind == Kind.MONTH) Span(Kind.QUARTER, s.from.minusMonths(2)) else s); if (w.size < 2) return
            val c = a.card("Miles a week", "A day counts once: as a long run when it was 1h30 or more, else as SubT when it was a SubT workout, test or race."); val v = StackView(a, w); ui.addView(c, v, top = 8)
            a.scrub(v) { x -> val i = v.indexAt(x); val k = w[i]; Scrubber.Info(v.xAt(i), emptyList(), listOf(Scrubber.Line("${Report.dm(k.from)} to ${Report.dm(k.from.plusDays(6))} · ${Report.text(M.DIST, k.all)}"), Scrubber.Line("long ${Report.text(M.DIST, k.long)}", Report.LONG), Scrubber.Line("SubT days ${Report.text(M.DIST, k.hard)}", Report.SUBT), Scrubber.Line("easy ${Report.text(M.DIST, k.easy)}", Report.RUN))) }
            a.legend(c, listOf("easy" to Report.RUN, "SubT and test days" to Report.SUBT, "long runs" to Report.LONG)); if (s.kind == Kind.MONTH) a.quiet(c, "The 3 months to ${s.title}.", 4)
        }
        /** Your easy running only, so a month with more SubT doesn't look fitter than it was. */
        fun runMonths() {
            val acts = RunStore.acts(a); val laps = RunStore.laps(a); val easy = acts.values.filter { r -> r.isRun && r.metres > 1500 && r.sec > 900 && !Tests.counts(r) && !SubtTarget.isSubt(r.name, null) && (laps[r.id]?.sub?.minutes ?: 0.0) <= 0 }.groupBy { it.date.take(7) }
            fun of(k: Span) = if (k.from < b.first) emptyList() else easy[k.from.toString().take(7)].orEmpty()
            val pace = year.map { k -> of(k).takeIf { it.size >= 3 }?.let { l -> l.sumOf { it.sec } / (l.sumOf { it.metres } / 1000) } }
            val hr = year.map { k -> val l = of(k).flatMap { laps[it.id]?.laps.orEmpty() }.filter { it.hr != null }; if (l.sumOf { it.sec } < 3600) null else l.sumOf { it.hr!! * it.sec } / l.sumOf { it.sec } }
            if (pace.count { it != null } >= 2) { val c = a.card("Easy pace by month", "Runs without SubT, tests or races. Months with fewer than 3 such runs are left out."); val lo = pace.filterNotNull().min() * 0.9
                // from a raised floor, or every bar looks the same: taller = faster
                val top = pace.filterNotNull().max() * 1.04; a.bars(c, year.map { it.letter }, year.map { it.title }, pace.map { p -> p?.let { top - it } }, Report.RUN, { Fmt.clock((top - it) * Fmt.KM_PER_MI) }, { Fmt.paceSec(top - it) }, 130) { a.openSpan(year[it]) }; if (lo > 0) a.tip(c, "Minutes a mile. A taller bar is faster; the bars don't start at zero.") }
            if (hr.count { it != null } >= 2) { val c = a.card("Heart rate on easy runs by month"); val f = hr.filterNotNull().min() - 12; a.bars(c, year.map { it.letter }, year.map { it.title }, hr.map { it?.minus(f) }, 0xFFFF6B6B.toInt(), { Report.n(it + f) }, { "${Report.n(it + f)} bpm" }, 130) { a.openSpan(year[it]) }; a.tip(c, "Average bpm. Read it with the pace above: same pace at a lower heart rate is fitter. The bars don't start at zero.") }
        }
        fun runs() {
            val l = RunStore.acts(a).values.filter { it.isRun && it.date >= s.from.toString() && it.date <= s.to.toString() }.sortedByDescending { it.start.ifEmpty { it.date } }; if (l.isEmpty()) return
            val all = a.pick["runs"] == 1; val c = a.card("Every run · ${l.size}"); (if (all) l else l.take(8)).forEachIndexed { i, r -> a.link(c, r.name.ifBlank { "Run" }, listOfNotNull(Report.dm(LocalDate.parse(r.date)), if (r.metres > 0) Fmt.dist(r.metres) else null, Fmt.durSec(r.sec), if (r.load > 0) "load ${r.load}" else null).joinToString(" · "), i > 0) { WorkoutActivity.open(a, r.id) } }
            if (!all && l.size > 8) ui.smallButtons(c, listOf(Triple("Show all ${l.size}", false) { a.pick["runs"] = 1; a.redraw() }))
        }

        // ---------------------------------------------------------------- SubT
        fun subt() {
            val w = if (s.kind == Kind.MONTH || s.kind == Kind.QUARTER) Span(Kind.HALF, Report.span(Kind.MONTH, last).from.minusMonths(5)) else s; val from = maxOf(w.from, b.first)
            val l = Report.sessions(RunStore.acts(a), RunStore.laps(a), from, last).sortedBy { it.date }
            if (l.isEmpty()) { val c = a.card("SubT against target"); ui.text(c, "No SubT run with a saved target was found here yet.", 14f, GymColors.DIM, top = 4) }
            else {
                val inP = l.filter { it.date in s.from..s.to }; if (inP.isNotEmpty()) { val m = inP.sumOf { it.minutes }; val dev = inP.sumOf { it.dev * it.minutes } / m; val n = inP.count { abs(it.dev) < 0.5 }
                    a.short(listOf(Triple("Against target", Report.SUBT, a.colored(Report.SUBT, "SubT reps", " averaged ${Report.off(dev)}${if (abs(dev) < 0.5) " the target" else " target"} over ${inP.size} session${if (inP.size == 1) "" else "s"}; $n of them ${if (n == 1) "was" else "were"} inside.")))) }
                for (r in Report.REPS) { val x = l.filter { Report.rep(it) == r }; if (x.isEmpty()) continue; val c = a.card("$r minute reps, watts", "The grey box is the target that workout had on the day, from its own percentages and your CP then. The dot is your average watts over the reps.")
                    val v = TargetView(a, x, from, last); ui.addView(c, v, top = 8); a.scrub(v) { px -> val q = v.at(px); Scrubber.Info(v.x(q.date), listOf(Scrubber.Dot(v.y(q.watts), Report.SUBT)), listOf(Scrubber.Line("${Report.dm(q.date)} · ${q.act.name}"), Scrubber.Line("${Report.n(q.watts)} W, ${Report.off(q.dev)}", Report.SUBT), Scrubber.Line("target ${Report.n(q.lo)}–${Report.n(q.hi)} W"))) { WorkoutActivity.open(a, q.act.id) } } }
                val n = a.card("How to read it"); a.legend(n, listOf("that day's target" to 0xFF5A6278.toInt(), "your average watts" to Report.SUBT), 4); val other = l.count { Report.rep(it) == null }
                a.quiet(n, "The target climbs as your CP climbs, so each session is held against its own target and never against today's." + (if (other > 0) " $other session${if (other == 1) "" else "s"} with other or mixed rep lengths ${if (other == 1) "is" else "are"} not in the charts above." else "") + (if (w != s) " Shown: ${Report.dm(from)} to ${Report.dm(last)}." else ""), 4)
            }
            // months you can swipe back through, as far as this phone keeps
            val end = Report.span(Kind.MONTH, last); val acts = RunStore.acts(a); val laps = RunStore.laps(a)
            val all = Report.sessions(acts, laps, b.first, last); val hr = Report.sessions(acts, laps, b.first, last, hr = true)
            val m = generateSequence(end) { it.move(-1) }.takeWhile { it.to >= b.first }.take(36).toList().reversed()
            val empty = m.drop(maxOf(0, m.size - 12)).firstOrNull()?.let { k -> m.indexOf(k) } ?: 0
            val from0 = m.indices.firstOrNull { k -> (b.value(M.SUBT, m[k]) ?: 0.0) > 0 || (all + hr).any { it.date in m[k].from..m[k].to } }?.coerceAtMost(empty) ?: empty; val months = m.drop(from0)
            fun off(l: List<Report.Session>) = months.map { k -> l.filter { it.date in k.from..k.to }.takeIf { it.isNotEmpty() }?.let { q -> q.sumOf { it.dev * it.minutes } / q.sumOf { it.minutes } } }
            val w1 = off(all); val h1 = off(hr)
            if (w1.any { it != null } || h1.any { it != null }) {
                val lastHr = hr.maxOfOrNull { it.date }; val firstW = all.minOfOrNull { it.date }; fun my(d: LocalDate) = Report.span(Kind.MONTH, d).title
                val c = a.card("How far from target, on average", "0 = inside the target. Below = under it. Reps cut short are left out." + (if (lastHr != null && firstW != null) "\n\nYour workouts had heart rate targets until ${my(lastHr)} and power targets from ${my(firstW)}, so each is measured in its own unit." else "") + "\n\n– = no saved target. Swipe for older months, tap one to read it.")
                fun n(v: Double) = String.format(Locale.US, "%.1f", v).let { if (it == "-0.0") "0.0" else it }
                swipe(c, months, listOfNotNull(if (w1.any { it != null }) MonthsView.Row("Power targets, watts", Report.SUBT, w1, ::n, { Report.off(it) + if (abs(it) < 0.5) " the target" else "" }) else null,
                    if (h1.any { it != null }) MonthsView.Row("Heart rate targets, bpm", 0xFFFF6B6B.toInt(), h1, ::n, { Report.off(it, "bpm") + if (abs(it) < 0.5) " the target" else "" }) else null), "far")
            }
            val c = a.card("SubT time by month", "Minutes at each workout's own target. Runs with no saved target are counted by their rep length.\n\n– = no SubT that month. A month is empty until every SubT run in it has been read. Swipe for older months.")
            swipe(c, months, listOf(MonthsView.Row(null, M.SUBT.color, months.map { k -> if (k.to < b.first) null else b.value(M.SUBT, k)?.takeIf { it > 0 } ?: if (b.value(M.SUBT, k) == null) Double.NaN else null }, { Report.bare(M.SUBT, it) }, { Report.text(M.SUBT, it) }, 130)), "time")
        }
        private fun swipe(c: LinearLayout, months: List<Span>, rows: List<MonthsView.Row>, key: String) {
            val v = MonthsView(a, months, rows, if (s.kind == Kind.MONTH) months.size - 1 else -1)
            MonthsView.add(ui, c, v, a.pick["at$key"] ?: 0) { a.pick["at$key"] = it }
            // a sideways drag swipes the months; a tap or a long press reads one
            Scrubber.attach(v, hold = months.size > 12, tapShows = true) { x, _ -> val i = v.indexAt(x); Scrubber.Info(v.xAt(i), v.dots(i), listOf(Scrubber.Line(months[i].title)) + v.words(i).map { Scrubber.Line(it.first, it.second) }.ifEmpty { listOf(Scrubber.Line("nothing to show")) }) { a.openSpan(months[i]) } }
        }

        // ---------------------------------------------------------------- gym
        private val hevy by lazy { GymStore.hevyCached(a) }
        private fun tally(x: LocalDate, y: LocalDate) = GymOverload.tally(hevy, x, y, GymStore.muscles(a))
        fun muscles() {
            val now = tally(s.from, last); if (now.sessions == 0) { val c = a.card("Gym"); ui.text(c, "No Hevy sessions in ${s.title}.", 14f, GymColors.DIM, top = 4); return }
            val was = tally(prev.from, prev.to); fun n(t: GymOverload.Tally, p: Part) = p.groups.sumOf { t.sets[it] ?: 0 }
            val hi = Part.entries.maxOf { maxOf(n(now, it), n(was, it)) }.coerceAtLeast(1).toDouble()
            val top = Part.entries.maxByOrNull { n(now, it) }!!; val low = Part.entries.minByOrNull { n(now, it) }!!
            a.short(listOf(Triple("Most work", top.color, a.colored(top.color, top.label, " took ${n(now, top)} sets, ${n(was, top)} in ${prev.name}.")), Triple("Least work", low.color, a.colored(low.color, low.label, " took ${n(now, low)}, ${n(was, low)} in ${prev.name}."))))
            val c = a.card("Where the sets went", "Sets from Hevy by muscle group, warm-ups and holds included, as on the Gym page."); ui.addView(c, SpiderView(a, Part.entries.map { it.label }, Part.entries.map { it.color }, Part.entries.map { sqrt(n(now, it) / hi) }, if (was.sessions > 0) Part.entries.map { sqrt(n(was, it) / hi) } else null, Part.entries.map { "${n(now, it)}, was ${n(was, it)}" }), top = 6)
            a.tip(c, "Colour = ${s.name}. Dashed = ${prev.name}. Stretched near the middle, so small numbers can still be seen.")
        }
        fun gymSets() {
            val t = tally(s.from, last); if (t.sessions == 0) return; val p = tally(prev.from, prev.to); val w = hevy.filter { x -> x.date()?.let { it in s.from..last } == true }; val min = w.sumOf { x -> if (x.start != null && x.end != null) java.time.Duration.between(x.start, x.end).toMinutes().coerceIn(0, 240) else 0L }.toInt()
            val c = a.card("Totals"); Rep.bigs(ui, c, listOf(Rep.Big("Sessions", "${t.sessions}", "was ${p.sessions}"), Rep.Big("Sets", "${t.sets.values.sum()}", "was ${p.sets.values.sum()}"), Rep.Big("Time", Fmt.dur(min))))
            val g = GymOverload.Group.entries.sortedByDescending { t.sets[it] ?: 0 }; val d = a.card("Sets by muscle"); ui.addView(d, HBarsView(a, g.map { x -> HBarsView.Row(x.label, null, "${t.sets[x] ?: 0}", "was ${p.sets[x] ?: 0}", (t.sets[x] ?: 0).toDouble(), (p.sets[x] ?: 0).toDouble(), Part.entries.first { x in it.groups }.color) }), top = 8); a.quiet(d, "White line = ${prev.name}.")
        }
        fun lifts() {
            val l = tops(a, s.from, last); if (l.isEmpty()) return; val p = tops(a, prev.from, prev.to); val c = a.card("Top lifts"); Gym.Lift.entries.filter { it in l }.forEachIndexed { i, x -> val (v, d) = l[x]!!; a.link(c, "${x.label} · ${Gym.n1(v)} lb", Report.dm(d) + (p[x]?.let { " · was ${Gym.n1(it.first)} lb" } ?: ""), i > 0) { GymDetailActivity.open(a, d) } }
        }
        fun gymMonths() { val c = a.card("Gym days by month"); months(c, M.GYM) }

        // ---------------------------------------------------------------- body
        fun bodyShort() = a.short(find(listOf(M.SLEEP, M.STEPS)) + listOfNotNull(Report.why(b, s, prev)?.let { Triple(it.head, it.m.color, a.colored(it.m.color, it.bold, it.text)) }))
        fun body() {
            val l = b.list(s.from, s.to); val wk = s.kind != Kind.MONTH; val w = if (wk) Report.weeks(b, s) else emptyList()
            for (m in listOf(M.SLEEP, M.STEPS, M.RHR, M.CTL)) {
                val v: List<Double?> = if (wk) w.map { (x, y) -> b.value(m, x, y) } else l.map { d -> when (m) { M.SLEEP -> d.sleep?.toDouble(); M.STEPS -> d.steps?.toDouble(); M.RHR -> d.rhr?.toDouble(); else -> d.ctl } }
                if (v.count { it != null } < 2) continue
                val c = a.card(m.label); val now = b.value(m, s); Rep.bigs(ui, c, listOfNotNull(now?.let { Rep.Big(if (m == M.CTL) "At the end" else "Average", Report.text(m, it)) }, b.value(m, prev.from, prev.to)?.let { Rep.Big(prev.name, Report.text(m, it)) }, if (m == M.SLEEP) Rep.Big("7h or more", "${l.count { (it.sleep ?: 0) >= 420 }} nights") else if (m == M.STEPS) Rep.Big("10k or more", "${l.count { (it.steps ?: 0) >= 10000 }} days") else null), 4)
                val f = if (m == M.RHR || m == M.CTL) v.filterNotNull().min() - (if (m == M.RHR) 6 else 4) else 0.0; val cut = f > 0
                a.bars(c, if (wk) w.map { Report.dm(it.first) } else l.map { "${it.date.dayOfMonth}" }, if (wk) w.map { "${Report.dm(it.first)} to ${Report.dm(it.second)}" } else l.map { Report.dm(it.date) }, v.map { q -> q?.let { if (cut) it - f else it } }, m.color, { if (v.size > 16) "" else Report.bare(m, if (cut) it + f else it) }, { Report.text(m, if (cut) it + f else it) }, 130, open = if (wk) null else { i -> a.openDay(l[i].date) })
                a.tip(c, (if (wk) "Week by week. " else "") + "Slide across to read one." + if (cut) " The bars don't start at zero." else "")
                if (wk || s.kind == Kind.MONTH) { val x = year.map { b.value(m, it) }; val on = a.pick["y${m.name}"] == 1; ui.text(c, if (on) "Hide the last 12 months" else "See the last 12 months ›", 14f, GymColors.LINK, top = 8).setOnClickListener { a.pick["y${m.name}"] = if (on) 0 else 1; a.redraw() }; if (on) months(c, m, x.map { q -> q?.let { if (cut) it - x.filterNotNull().min() + 4 else it } }, bare = { Report.bare(m, if (cut) it + x.filterNotNull().min() - 4 else it) }, full = { Report.text(m, if (cut) it + x.filterNotNull().min() - 4 else it) }) }
            }
        }

        // ---------------------------------------------------------------- food and weight
        private class Key(val k: String, val label: String, val color: Int, val limit: Boolean, val unit: String, val target: String)
        private val KEYS = listOf(Key("protein_g", "Protein", 0xFF00D8C8.toInt(), false, "g", "protein_g_min"), Key("fiber_g", "Fibre", 0xFFB7FF00.toInt(), false, "g", "fiber_g_min"), Key("kcal", "Calories", Report.FOOD, true, "", "kcal_max"), Key("sugar_g", "Sugar", Report.LOAD, true, "g", "sugar_g_max"), Key("satFat_g", "Sat fat", 0xFFFFB800.toInt(), true, "g", "satFat_g_max"), Key("chol_mg", "Cholesterol", Report.SLEEP, true, "mg", "chol_mg_max"))
        private fun limit(o: JSONObject, k: Key) = FoodData.num(FoodData.obj(o, "targets"), k.target) ?: if (k.k == "kcal") FoodData.num(FoodData.obj(o, "energy"), "target_kcal") else null
        private fun guess(o: JSONObject) = o.optString("estimate") == "guess"
        fun food() {
            val data = FoodUi.load(a); val f = data.figures.filterKeys { it in s.from..last }.toSortedMap(); if (f.isEmpty()) { val c = a.card("Food and weight"); ui.text(c, "No closed days from Cadence in ${s.title}.", 14f, GymColors.DIM, top = 4); return }
            val hit = KEYS.associateWith { k -> f.values.mapNotNull { FoodData.met(it, k.k) } }; val avg = KEYS.associateWith { k -> f.values.mapNotNull { FoodData.total(it, k.k) }.takeIf { it.isNotEmpty() }?.average() }; val lim = KEYS.associateWith { k -> f.values.mapNotNull { limit(it, k) }.takeIf { it.isNotEmpty() }?.average() }
            val goal = FoodUi.currentGoal(data); val ins = FoodUi.weighIns(data).toSortedMap(); val rate = hit.filterValues { it.size >= 3 }.mapValues { (_, l) -> l.count { it } / l.size.toDouble() }; val out = ArrayList<Triple<String, Int, CharSequence>>()
            rate.maxByOrNull { it.value }?.takeIf { it.value >= 0.5 }?.let { (k, _) -> out += Triple("Went well", k.color, a.colored(k.color, k.label, " met on ${hit[k]!!.count { it }} of ${hit[k]!!.size} days.")) }
            rate.minByOrNull { it.value }?.takeIf { it.value < 0.5 }?.let { (k, _) -> val n = hit[k]!!.count { it }; val v = avg[k]; val t = lim[k]; out += Triple("Slipped", k.color, a.colored(k.color, k.label, (if (v != null && t != null) " averaged ${Report.n(v)}${k.unit} against ${Report.n(t)}${k.unit}" else " was often missed") + ", met on $n of ${hit[k]!!.size} days.")) }
            val lastIn = listOfNotNull(ins.keys.filter { it <= last }.maxOrNull(), FoodAlerts.last(a, data.figures)?.takeIf { it <= last }).maxOrNull()
            if (lastIn == null || lastIn < last.minusDays(14)) out += Triple("Worth knowing", Report.WEIGHT, a.colored(Report.WEIGHT, "Weigh-ins", if (lastIn == null) ": none yet, so the weight below is only an estimate." else ": none since ${Report.dm(lastIn)}, so the weight since then is an estimate."))
            a.short(out)

            // calories: by day in a month, else the average day of each week or month
            val c = a.card("Calories a day", "From Cadence. A day counts as a best guess when Cadence marked some of its foods as guessed."); val days = s.kind == Kind.MONTH; val burn = f.values.mapNotNull { FoodData.num(FoodData.obj(it, "energy"), "maintenance_kcal") }
            val groups: List<Pair<String, List<LocalDate>>> = when { days -> b.list(s.from, s.to).map { "${it.date.dayOfMonth}" to listOf(it.date) }; s.kind == Kind.YEAR -> s.months().filter { it.from <= last }.map { m -> m.mon to f.keys.filter { it in m.from..m.to } }; else -> Report.weeks(b, s).map { (x, y) -> Report.dm(x) to f.keys.filter { it in x..y } } }
            fun av(l: List<LocalDate>, g: (JSONObject) -> Double?) = l.mapNotNull { f[it]?.let(g) }.takeIf { it.isNotEmpty() }?.average()
            val v = groups.map { (_, l) -> Triple(av(l) { FoodData.total(it, "kcal") }, l.count { d -> f[d]?.let { guess(it) } == true } * 2 > l.size.coerceAtLeast(1), av(l) { FoodData.num(FoodData.obj(it, "energy"), "maintenance_kcal") }) }
            val kv = KcalView(a, v, groups.indices.filter { it % (if (days) 7 else maxOf(1, groups.size / 5)) == 0 }.map { it to groups[it].first }); ui.addView(c, kv, top = 8)
            a.scrub(kv) { x -> val i = kv.indexAt(x); val q = v[i]; Scrubber.Info(kv.xAt(i), q.first?.let { listOf(Scrubber.Dot(kv.y(it), Report.FOOD)) }.orEmpty(), listOfNotNull(Scrubber.Line(if (days) Report.dm(groups[i].second[0]) else groups[i].first), Scrubber.Line(q.first?.let { "${Report.n(it)} kcal" + if (q.second) ", best guess" else "" } ?: "not closed", Report.FOOD), q.third?.let { Scrubber.Line("burned ${Report.n(it)}") }), if (days && q.first != null) ({ FoodActivity.openDay(a, groups[i].second[0]) }) else null) }
            val g = f.values.count { guess(it) }; a.legend(c, listOfNotNull("logged (${f.size - g} days)" to Report.FOOD, if (g > 0) "best guess ($g days)" to Rep.mix(0xFF232836.toInt(), Report.FOOD, 0.45f) else null)); a.quiet(c, (if (burn.isNotEmpty()) "Dashed line = what you burn, ${Report.n(burn.average())} on average. " else "") + if (g > 0) "Pale bars are guesses, so read the shape and not the exact number." else "", 4)

            val shown = KEYS.filter { hit[it]!!.isNotEmpty() }.sortedByDescending { k -> hit[k]!!.count { it } }
            if (shown.isNotEmpty()) { val d = a.card("Which goals, which days", "Cadence's own pass or fail for each goal.")
                if (days) { val l = b.list(s.from, s.to); val gv = GoalGridView(a, shown.map { it.label to it.color }, l.size, { r, i -> f[l[i].date]?.let { FoodData.met(it, shown[r].k) } }); ui.addView(d, gv, top = 8); gv.onTap = { x, _ -> gv.at(x)?.let { i -> if (l[i].date in f) FoodActivity.openDay(a, l[i].date) } }; a.tip(d, "One square per day. Filled = goal met. Tap a day to see what you ate.") }
                else { ui.addView(d, CellsView(a, groups.map { it.first.take(if (s.kind == Kind.YEAR) 3 else 2).trim() }, shown.map { it.label to null }, { r, i -> val l = groups[i].second.mapNotNull { f[it]?.let { o -> FoodData.met(o, shown[r].k) } }; if (l.isEmpty()) "–" to 0xFF1C2130.toInt() else "${l.count { it }}" to Rep.mix(0xFF232A3C.toInt(), shown[r].color, 0.1f + 0.9f * l.count { it } / l.size) }, 78, textSp = 11f), top = 8); a.tip(d, "Days each goal was met, by ${if (s.kind == Kind.YEAR) "month" else "week"}.") } }

            val t = KEYS.filter { avg[it] != null && lim[it] != null && lim[it]!! > 0 }; if (t.isNotEmpty()) { val d = a.card("Average against target"); val one = t.maxOf { avg[it]!! / lim[it]!! }.coerceAtLeast(1.2)
                ui.addView(d, HBarsView(a, t.sortedBy { avg[it]!! / lim[it]!! }.map { k -> HBarsView.Row(k.label, "${if (k.limit) "up to" else "at least"} ${Report.n(lim[k]!!)}${k.unit}", "${Report.n(avg[k]!!)}${k.unit}", null, avg[k]!! / lim[k]!!, 1.0, k.color) }, one), top = 10); a.quiet(d, "White line = your target. Bars share one scale: times the target.") }

            val wt = Goals.weightOf(data.figures, goal); val from = s.from.minusDays(7); val line = wt.trend.toSortedMap().filterKeys { it in from..last }; val near = ins.filterKeys { it in from..last }
            if (line.size >= 2) { val d = a.card("Weight, kg", "Cadence's trend. Dashed where there was no weigh-in to check it against."); val pm = FoodData.num(goal, "trend_pm_kg")?.takeIf { goal?.optBoolean("trend_estimated") == true }; val end = line.keys.last(); val asOf = FoodData.str(goal, "as_of"); val p = pm?.takeIf { asOf == end.toString() }
                val w = WeightView(a, line.map { (k, x) -> WeightView.P(k, x, wt.guess(k), if (k == end) p else null) }, near.map { it.key to it.value }, line.keys.first(), maxOf(end, near.keys.maxOrNull() ?: end)); ui.addView(d, w, top = 8)
                a.scrub(w) { x -> val q = w.at(x)!!; Scrubber.Info(w.x(q.date), listOf(Scrubber.Dot(w.y(q.kg), Report.WEIGHT)), listOfNotNull(Scrubber.Line(Report.dm(q.date)), Scrubber.Line(String.format(Locale.US, "%.1f kg%s", q.kg, if (q.guess) ", estimate" else ""), Report.WEIGHT), ins[q.date]?.let { Scrubber.Line(String.format(Locale.US, "weigh-in %.1f kg", it)) })) }
                a.legend(d, listOf("weigh-in" to 0xFFFFFFFF.toInt(), "Cadence's trend" to Report.WEIGHT)); if (p != null) Rep.note(ui, d, String.format(Locale.US, "Estimate for %s: %.1f kg, give or take %.1f.", Report.dm(end), line[end], p)) }

            val spans: List<Pair<String, List<LocalDate>>> = if (days) generateSequence(s.from) { it.plusDays(7) }.takeWhile { it <= last }.map { x -> val y = minOf(x.plusDays(6), last); "${x.dayOfMonth}–${Report.dm(y)}" to f.keys.filter { it in x..y } }.toList() else groups
            val bal = spans.mapNotNull { (n, l) -> av(l) { FoodData.num(FoodData.obj(it, "energy"), "balance_kcal") }?.let { n to it } }
            if (bal.isNotEmpty()) { val d = a.card("Eaten minus burned, per day", "Cadence's balance: calories eaten less what it works out you burned."); val hi = bal.maxOf { abs(it.second) }.coerceAtLeast(1.0); ui.addView(d, HBarsView(a, bal.map { (n, x) -> HBarsView.Row(n, if (x < 0) "under" else "over", FoodUi.signed(x) + " kcal", null, abs(x), null, Report.FOOD, pale = x < 0) }, hi), top = 8)
                val cut = FoodData.str(goal, "kcal_from")?.let { runCatching { LocalDate.parse(it) }.getOrNull() }; a.tip(d, "Bright = ate more than you burned, pale = less." + if (cut != null && cut > s.to) " Your cut numbers start on ${Report.dm(cut)}, so this is the \"before\" picture." else "") }
        }

        // ---------------------------------------------------------------- goals and streaks
        private val sleepGoal = 420
        private class G(val label: String, val color: Int, val on: (Report.Day) -> Boolean)
        private val goals = listOf(G("10k steps", Report.STEPS) { (it.steps ?: 0) >= 10000 }, G("ran", Report.RUN) { it.runs > 0 }, G("7h sleep", Report.SLEEP) { (it.sleep ?: 0) >= sleepGoal }, G("gym", Report.GYM) { it.gym > 0 })
        private val days by lazy { b.list(s.from, s.to) }
        fun goalsShort() {
            val n = days.size; if (n == 0) return; val st = days.count(goals[0].on); val run = Report.streaks(days) { it.runs > 0 }.maxByOrNull { it.n }; val sl = days.count(goals[2].on)
            a.short(listOfNotNull(Triple(if (st * 2 >= n) "Went well" else "Steps", Report.STEPS, a.colored(Report.STEPS, "Steps", " over 10k on $st of $n days.")), run?.let { Triple("Longest run of days", Report.RUN, a.colored(Report.RUN, "Ran", " ${it.n} day${if (it.n == 1) "" else "s"} in a row, ${Report.dm(it.from)} to ${Report.dm(it.to)}.")) }, Triple(if (sl * 2 < n) "Slipped" else "Sleep", Report.SLEEP, a.colored(Report.SLEEP, "Sleep", " was 7h or more on $sl of $n nights, and 8h or more on ${days.count { (it.sleep ?: 0) >= 480 }}."))))
        }
        fun goalDays() {
            val n = days.size; if (n == 0) return; val p = if (prev.from >= b.first) b.list(prev.from, prev.to) else emptyList(); val c = a.card("Days each goal was reached"); val l = listOf(goals[0], goals[1], G("8h sleep", Report.SLEEP) { (it.sleep ?: 0) >= 480 }, goals[2], goals[3])
            ui.addView(c, HBarsView(a, l.map { g -> HBarsView.Row(g.label.replaceFirstChar { it.uppercase() }, null, "${days.count(g.on)} of $n", if (p.isEmpty()) null else "was ${p.count(g.on)} of ${p.size}", days.count(g.on) / n.toDouble(), if (p.isEmpty()) null else p.count(g.on) / p.size.toDouble(), g.color) }, 1.0), top = 10); if (p.isNotEmpty()) a.quiet(c, "White line = ${prev.name}.")
        }
        fun glance() {
            if (s.kind != Kind.MONTH) return; val c = a.card("Every day at a glance"); val v = DayRingsView(a, s.from, s.days, { i -> goals.map { g -> g.color.takeIf { days.getOrNull(i)?.let(g.on) == true } } }); ui.addView(c, v, top = 10); v.onTap = { x, y -> v.at(x, y)?.let { i -> days.getOrNull(i)?.let { a.openDay(it.date) } } }
            a.legend(c, goals.map { it.label to it.color }); a.tip(c, "Four goals, four parts of the ring. A full ring = all four. Tap a day to open it.")
        }
        fun streaks() {
            val from = maxOf(year.first().from, b.first); val l = b.list(from, last); if (l.size < 14) return; val c = a.card("Streaks across the year")
            for ((t, g) in listOf("Days in a row with a run" to goals[1], "Days in a row over 10k steps" to goals[0])) { val r = Report.streaks(l, g.on); if (r.isEmpty()) continue; ui.text(c, t, 13.5f, top = 10); val v = StreakBar(a, from, last, r, g.color); ui.addView(c, v, top = 5); val out = ui.text(c, "", 12.5f, GymColors.DIM)
                fun say(x: Report.Streak) { out.text = "${x.n} day${if (x.n == 1) "" else "s"}, ${Report.dm(x.from)} to ${Report.dm(x.to)}" + (if (x.to >= last) ", still going" else "; ended on ${Report.dm(x.to.plusDays(1))}" + (b.days[x.to.plusDays(1)]?.let { d -> if (g === goals[0]) d.steps?.let { " with ${Report.n(it.toDouble())} steps" } ?: " with no steps read" else ", a day without a run" } ?: "")) }
                say(r.maxByOrNull { it.n }!!); v.onTap = { x, _ -> v.at(x)?.let { say(it) } } }
            a.tip(c, "Brightest = your longest. Tap a bar for its dates and what ended it.")
        }
        fun reached() {
            val c = a.card("Days reached, month by month"); val rows = goals.map { g -> year.map { m -> if (m.from < b.first) null else b.list(m.from, m.to).count(g.on) } }
            val v = CellsView(a, year.map { it.letter }, listOf("Steps", "Ran", "7h sleep", "Gym").map { it to null }, { r, k -> val x = rows[r][k]; val y = rows[r].filterNotNull(); val lo = y.minOrNull() ?: 0; val hi = y.maxOrNull() ?: 1; if (x == null) "–" to 0xFF1C2130.toInt() else "$x" to Rep.mix(0xFF232A3C.toInt(), goals[r].color, if (hi > lo) 0.15f + 0.85f * (x - lo) / (hi - lo) else 0.6f) }, 62, textSp = 11f); ui.addView(c, v, top = 8); a.tip(c, "Dark = lowest month, bright = best.")
        }
        /** The Streaks page's own results; nothing is judged again here. */
        fun weeks() {
            val w = Streaks.compute(a)?.weeks.orEmpty().filter { it.monday.plusDays(6) >= s.from && it.monday <= last }; if (w.isEmpty()) return; val c = a.card("Load-balance weeks", "The same result as on your Streaks page.")
            for (r in w.chunked(6)) { val x = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
                for (k in 0 until 6) { val q = r.getOrNull(k); val z = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }; if (q != null) { val (t, col) = when { !q.complete -> "now" to 0xFF2B3144.toInt(); q.passed == true -> "pass" to 0xFF2F9E6B.toInt(); q.passed == false -> "missed" to 0xFFC24B4B.toInt(); q.kind.contains("travel", true) -> "travel" to 0xFF3A4568.toInt(); else -> "not judged" to 0xFF2B3144.toInt() }
                        ui.text(z, t, 11.5f).apply { gravity = android.view.Gravity.CENTER; setPadding(0, ui.dp(9), 0, ui.dp(9)); maxLines = 1; background = android.graphics.drawable.GradientDrawable().apply { setColor(col); cornerRadius = ui.dp(6).toFloat() } }; ui.text(z, Report.dm(q.monday), 11f, GymColors.DIM, top = 3).gravity = android.view.Gravity.CENTER }
                    x.addView(z, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = ui.dp(4) }) }; ui.addView(c, x, top = 8) }
            ui.smallButtons(c, listOf(Triple("Open Streaks ›", false) { a.startActivity(android.content.Intent(a, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, "STREAKS").addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)) }))
        }

        // ---------------------------------------------------------------- hikes and travel
        private val mi = { m: Double -> m / Fmt.M_PER_MI }
        /** The saved trip when it touches this period, else the one in that month's own note (without places on a map). */
        private fun tripOf(): Travel.Trip? = TravelStore.trip(a)?.takeIf { it.stops.isNotEmpty() && it.start <= last && it.end >= s.from } ?: s.months().firstNotNullOfOrNull { m -> ReportData.month(a, m.from)?.trip?.let { t -> Travel.parse(t).stops.takeIf { it.isNotEmpty() }?.let { Travel.Trip(it, "note", "") } }?.takeIf { it.start <= last && it.end >= s.from } }
        fun trip() {
            val t = tripOf() ?: return; val x = maxOf(t.start, s.from); val y = minOf(t.end, last); val l = b.list(x, y); if (l.isEmpty()) return; val home = b.list(s.from, last).filter { it.date < t.start || it.date > t.end }; val acts = RunStore.acts(a)
            val walk = l.sumOf { mi(it.walk) }; val run = l.sumOf { mi(it.metres) }; val n = l.sumOf { it.runs }; fun avg(q: List<Report.Day>, f: (Report.Day) -> Int?) = q.mapNotNull(f).takeIf { it.isNotEmpty() }?.average()
            val s1 = avg(l) { it.steps }; val s0 = avg(home) { it.steps }; val z1 = avg(l) { it.sleep }; val z0 = avg(home) { it.sleep }; val enough = home.size >= 5; val out = ArrayList<Triple<String, Int, CharSequence>>()
            out += Triple("The trip", Report.WALK, a.colored(Report.WALK, "${Fmt.distMi(walk)} walked", " in ${l.size} day${if (l.size == 1) "" else "s"}, $n run${if (n == 1) "" else "s"} for ${Report.text(M.DIST, run)}."))
            if (enough && s1 != null && s0 != null) out += Triple(if (Report.text(M.STEPS, s1) == Report.text(M.STEPS, s0)) "Same steps" else if (s1 > s0) "More steps" else "Fewer steps", Report.STEPS, a.colored(Report.STEPS, "Steps", " averaged ${Report.text(M.STEPS, s1)} a day, against ${Report.text(M.STEPS, s0)} at home."))
            if (enough && z1 != null && z0 != null) out += Triple(if (abs(z1 - z0) < 5) "Same sleep" else if (z1 > z0) "More sleep" else "Slipped", Report.SLEEP, a.colored(Report.SLEEP, "Sleep", " ${Report.text(M.SLEEP, z1)} a night, against ${Report.text(M.SLEEP, z0)} at home.")); a.short(out)
            val towns = ArrayList<Pair<Travel.Stop, Double>>(); for (d in l) { val q = t.stopOn(d.date) ?: continue; val i = towns.indexOfFirst { Travel.sameTown(it.first, q) }; if (i < 0) towns += q to mi(d.walk) else towns[i] = towns[i].let { it.first to it.second + mi(d.walk) } }
            val put = towns.filter { it.first.located }; if (put.size >= 2) { val c = a.card("Where you walked, miles (km)", "Each walk counts for the town your trip note has for that day."); ui.addView(c, TownsView(a, put.map { (q, m) -> TownsView.T(q.city.substringBefore(','), q.lat!!, q.lon!!, m) }), top = 8); a.tip(c, "Bigger circle = more miles. Town level only, never an address.") }
            else if (towns.isNotEmpty()) { val c = a.card("Where you walked"); for ((q, m) in towns) ui.row(c, q.city.substringBefore(','), Fmt.distMi(m), GymColors.DIM) }
            val c = a.card("The trip, day by day"); val lab = l.map { "${it.date.dayOfMonth}" }; val nm = l.map { Report.dm(it.date) }; fun strip(h: String, v: List<Double?>, color: Int, tx: (Double) -> String, full: (Double) -> String, colors: List<Int>? = null) { a.quiet(c, h); a.bars(c, lab, nm, v, color, tx, full, 84, colors = colors) { a.openDay(l[it].date) } }
            strip("Run, mi", l.map { mi(it.metres).takeIf { q -> q > 0 } }, Report.RUN, { Fmt.mi(it) }, { Fmt.distMi(it) }, l.map { if (it.hard) Report.SUBT else Report.RUN }); strip("Walk, mi", l.map { mi(it.walk).takeIf { q -> q > 0 } }, Report.WALK, { Fmt.mi(it) }, { Fmt.distMi(it) }); strip("Steps, thousands", l.map { it.steps?.toDouble() }, Report.STEPS, { Report.n(it / 1000) }, { "${Report.n(it)} steps" })
            a.legend(c, listOf("SubT or test" to Report.SUBT, "other run" to Report.RUN, "walk" to Report.WALK, "steps" to Report.STEPS))
            if (enough) { val kc = { q: List<Report.Day> -> q.mapNotNull { d -> FoodData.total(FoodStore.figures(a, d.date), "kcal") }.takeIf { it.size >= 3 }?.average() }; val rows = ArrayList<HBarsView.Row>()
                fun two(name: String, color: Int, h: Double?, w: Double?, tx: (Double) -> String) { if (h == null || w == null) return; val hi = maxOf(h, w, 1e-9); rows += HBarsView.Row(name, "home", tx(h), null, h / hi, null, color, pale = true); rows += HBarsView.Row("", "trip", tx(w), null, w / hi, null, color) }
                two("Runs a week", Report.RUN, home.sumOf { it.runs } * 7.0 / home.size, n * 7.0 / l.size) { Fmt.mi(it) }; two("Steps a day", Report.STEPS, s0, s1) { Report.text(M.STEPS, it) }; two("Sleep", Report.SLEEP, z0, z1) { Report.text(M.SLEEP, it) }; two("Walked a day", Report.WALK, home.sumOf { mi(it.walk) } / home.size, walk / l.size) { "${Fmt.mi(it)} mi" }; two("Calories", Report.FOOD, kc(home), kc(l)) { Report.n(it) }
                val d = a.card("Home against trip"); a.quiet(d, "Pale = home, the other ${home.size} days of ${s.name}. Bright = trip, ${Report.dm(x)} to ${Report.dm(y)}."); ui.addView(d, HBarsView(a, rows, 1.0), top = 8) }
            if (acts.isEmpty()) a.quiet(c, "Runs and walks are still being read.")
        }
        fun walked() {
            val v = year.map { m -> if (m.from < b.first) null else b.list(m.from, m.to).sumOf { mi(it.walk) } }; if (v.all { (it ?: 0.0) <= 0 }) { val c = a.card("Walked"); ui.text(c, "No recorded walks in the last 12 months.", 14f, GymColors.DIM, top = 4); return }
            val c = a.card("Walked, month by month"); a.bars(c, year.map { it.letter }, year.map { it.title }, v, Report.WALK, { Report.n(it) }, { Fmt.distMi(it) }, 150) { a.openSpan(year[it]) }; a.quiet(c, "Miles on recorded walks and hikes. Walks added from your step count have no distance, so they are not in this chart.")
        }
        fun hikes() {
            val c = a.card("Hikes"); val acts = RunStore.acts(a); val l = acts.values.filter { it.isHike && it.date >= s.from.toString() && it.date <= s.to.toString() }; val did = HikeDone.all(a).filter { !it.off && it.date in s.from..s.to }; val ids = did.mapNotNull { it.act }.toSet(); var n = 0
            for (x in did.sortedBy { it.date }) { val q = x.act?.let { acts[it] }; a.link(c, x.name, listOfNotNull(Report.dm(x.date), q?.let { Fmt.dist(it.metres) }, q?.let { "+${Report.n(it.climb * 3.28084)} ft (${Report.n(it.climb)} m)" }, q?.let { Fmt.durSec(it.sec) }, if (x.stars > 0) Eats.stars(x.stars) else null).joinToString(" · "), n++ > 0) { a.startActivity(HikesActivity.intent(a, hikeId = x.hikeId)) } }
            for (q in l.filter { it.id !in ids }.sortedBy { it.date }) a.link(c, q.name.ifBlank { "Hike" }, listOf(Report.dm(LocalDate.parse(q.date)), Fmt.dist(q.metres), "+${Report.n(q.climb * 3.28084)} ft (${Report.n(q.climb)} m)", Fmt.durSec(q.sec)).joinToString(" · "), n++ > 0) { WorkoutActivity.open(a, q.id) }
            if (n == 0) { ui.text(c, "None recorded as a hike in ${s.title}.", 14f, top = 4); a.quiet(c, "When there is one you'll see its miles, climb, time and your rating here.") }
        }
    }
}
