package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * One pop-up on opening the app listing what needs a look: food that was in twice (already cleaned up), Health Connect steps that look wrong,
 * a workout that is in twice. Each line opens the screen that deals with it. Nothing here writes; steps and workouts are only changed by a tap there.
 * Dismiss only hides it for now: an open issue comes back on a later open (at most every [AGAIN_MS]) until it's fixed or you tap Ignore on it.
 * Done items (food already cleaned up) show once.
 */
object Issues {
    enum class Target { FOOD, STEPS, WORKOUT }

    data class Issue(val key: String, val done: Boolean, val text: String, val target: Target, val activityId: String? = null)

    const val STEP_DAYS = 7L
    const val SAME_START_MIN = 10L
    const val SAME_TIME_PCT = 0.15
    const val AGAIN_MS = 3 * 60 * 60_000L

    private fun sp(ctx: Context) = ctx.getSharedPreferences("issues", Context.MODE_PRIVATE)

    // ---------------------------------------------------------------- finding (pure, tested)

    /** Food: the day count Training Today's copy was removed from (MacroFactor's kept). */
    fun food(removed: Int, today: LocalDate): Issue? = if (removed <= 0) null else
        Issue("food-$today-$removed", true, "Food twice on $removed day${if (removed == 1) "" else "s"}: kept the other app's, removed ours", Target.FOOD)

    /** Health Connect steps of the last 7 days that look wrong: counted twice, sources far apart, or no Garmin lately when there was before. */
    fun steps(days: Map<LocalDate, StepsCheck.Day>, today: LocalDate, icuTooHigh: Boolean): Issue? {
        val recent = days.filterKeys { !it.isBefore(today.minusDays(STEP_DAYS)) && it.isBefore(today) }.values.sortedBy { it.date }
        val doubled = recent.filter { it.doubled }.map { it.date }
        val unsure = recent.filter { it.unsure }.map { it.date }
        val hadGarmin = days.values.any { it.garmin && it.date.isBefore(today.minusDays(3)) }
        val lostGarmin = hadGarmin && recent.filter { !it.date.isBefore(today.minusDays(3)) }.let { l -> l.isNotEmpty() && l.none { it.garmin } }
        val text = when {
            doubled.isNotEmpty() -> "Health Connect steps look counted twice (${list(doubled)})"
            lostGarmin -> "Garmin steps stopped reaching Health Connect"
            unsure.isNotEmpty() -> "Health Connect step sources disagree (${list(unsure)})"
            icuTooHigh -> "intervals.icu steps look too high on a recent day"
            else -> return null
        }
        return Issue("steps-" + (doubled + unsure).joinToString(",") + "-$lostGarmin-$icuTooHigh", false, text, Target.STEPS)
    }

    private fun list(d: List<LocalDate>) = d.takeLast(3).joinToString(", ") { Gym.dayLabel(it) }

    private fun startOf(r: IcuApi.ActRow) = r.start?.let { runCatching { LocalDateTime.parse(it.take(19)) }.getOrNull() }

    /** Two activities of the same type starting within 10 minutes with about the same length: the same workout in twice (e.g. Garmin and a Strava copy). */
    fun workouts(rows: List<IcuApi.ActRow>): List<Issue> {
        val out = mutableListOf<Issue>()
        val seen = mutableSetOf<String>()
        val sorted = rows.sortedBy { it.start ?: it.date }
        for ((i, a) in sorted.withIndex()) for (b in sorted.drop(i + 1)) {
            if (a.id in seen || b.id in seen || a.type.isBlank() || a.type != b.type || a.date != b.date) continue
            val ta = startOf(a) ?: continue
            val tb = startOf(b) ?: continue
            if (Math.abs(Duration.between(ta, tb).toMinutes()) > SAME_START_MIN) continue
            val la = a.seconds; val lb = b.seconds
            if (la <= 0 || lb <= 0 || Math.abs(la - lb) > SAME_TIME_PCT * maxOf(la, lb)) continue
            seen += a.id; seen += b.id
            val d = runCatching { LocalDate.parse(a.date) }.getOrNull()
            val name = a.name.ifBlank { a.type }
            out += Issue("workout-${listOf(a.id, b.id).sorted().joinToString("-")}", false,
                "$name ${d?.let { Gym.dayLabel(it) } ?: a.date} is in twice", Target.WORKOUT, b.id)
        }
        return out
    }

    /**
     * What to show: never an ignored issue or a done one already shown; an open issue when it's new, or when the last pop-up was [AGAIN_MS] ago.
     */
    fun fresh(all: List<Issue>, shown: Set<String>, ignored: Set<String>, lastShownMs: Long, nowMs: Long): List<Issue> {
        val again = nowMs - lastShownMs >= AGAIN_MS
        return all.filter { it.key !in ignored && (it.key !in shown || (!it.done && again)) }
    }

    // ---------------------------------------------------------------- running it

    private fun shown(ctx: Context): Set<String> = runCatching {
        val a = JSONArray(sp(ctx).getString("shown", "[]")); (0 until a.length()).map { a.getString(it) }.toSet()
    }.getOrDefault(emptySet())

    private fun markShown(ctx: Context, keys: List<String>) {
        val keep = (shown(ctx).toList() + keys).distinct().takeLast(100)
        sp(ctx).edit().putString("shown", JSONArray(keep).toString()).putLong("last", System.currentTimeMillis()).apply()
    }

    fun ignored(ctx: Context): Set<String> = runCatching {
        val a = JSONArray(sp(ctx).getString("ignored", "[]")); (0 until a.length()).map { a.getString(it) }.toSet()
    }.getOrDefault(emptySet())

    /** Never pop this one up again (it still shows on its own page). */
    fun ignore(ctx: Context, key: String) {
        val keep = (ignored(ctx).toList() + key).distinct().takeLast(100)
        sp(ctx).edit().putString("ignored", JSONArray(keep).toString()).apply()
    }

    fun unignore(ctx: Context, key: String) {
        sp(ctx).edit().putString("ignored", JSONArray(ignored(ctx).toList() - key).toString()).apply()
    }

    /** Blocking (network): food clean-up first, then the checks. Returns the issues not shown before ([everything]: every open one, for More › Needs a look). */
    fun find(ctx: Context, everything: Boolean = false): List<Issue> {
        val today = LocalDate.now()
        val all = mutableListOf<Issue>()
        runCatching { food(FoodImport.autoCleanup(ctx), today) }.onFailure { DebugLog.error("issues: food", it) }.getOrNull()?.let { all += it }
        runCatching {
            if (StepsCheckRun.status(ctx) == HcStepsSource.Status.OK) {
                StepsCheckRun.refreshIfStale(ctx, 60 * 60_000L)
                steps(StepsCheckRun.days(ctx), today, StepsCheckRun.needsAttention(ctx, today))
            } else null
        }.onFailure { DebugLog.error("issues: steps", it) }.getOrNull()?.let { all += it }
        runCatching {
            Prefs.credentials(ctx)?.let { workouts(IcuApi(it).fetchActivityRows(today.minusDays(14), today)) }
        }.onFailure { DebugLog.error("issues: workouts", it) }.getOrNull()?.let { all += it }
        if (everything) return all.filter { !it.done }
        return fresh(all, shown(ctx), ignored(ctx), sp(ctx).getLong("last", 0L), System.currentTimeMillis())
    }

    @Volatile private var openAt = 0L

    /** On opening the app: checks in the background, then one pop-up (only when something new was found). */
    fun checkOnOpen(a: Activity) {
        val app = a.applicationContext
        // coming back to the app within a quarter of an hour doesn't read the activities again
        val now = android.os.SystemClock.elapsedRealtime()
        if (openAt != 0L && now - openAt in 0..15 * 60_000L) return
        openAt = now
        Thread {
            val list = runCatching { find(app) }.onFailure { DebugLog.error("issues", it) }.getOrDefault(emptyList())
            if (list.isEmpty()) return@Thread
            a.runOnUiThread { if (!a.isFinishing && !a.isDestroyed) show(a, list) }
        }.start()
    }

    /** More › Needs a look: every open issue now, ignored ones included (dismissing it there changes nothing). */
    fun openNow(a: Activity) {
        val app = a.applicationContext
        android.widget.Toast.makeText(a, "Checking…", android.widget.Toast.LENGTH_SHORT).show()
        Thread {
            val list = runCatching { find(app, everything = true) }.onFailure { DebugLog.error("issues", it) }.getOrDefault(emptyList())
            a.runOnUiThread {
                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                if (list.isEmpty()) android.widget.Toast.makeText(a, "Nothing needs a look ✓", android.widget.Toast.LENGTH_LONG).show() else show(a, list)
            }
        }.start()
    }

    fun open(a: Activity, i: Issue) = when (i.target) {
        Target.FOOD -> a.startActivity(Intent(a, FoodActivity::class.java))
        Target.STEPS -> a.startActivity(Intent(a, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(MainActivity.EXTRA_TAB, "STREAKS").putExtra(MainActivity.EXTRA_SCROLL, MainActivity.SCROLL_STEPS))
        Target.WORKOUT -> i.activityId?.let { WorkoutActivity.open(a, it) } ?: Unit
    }

    fun show(a: Activity, list: List<Issue>) {
        val dp = a.resources.displayMetrics.density
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding((20 * dp).toInt(), (8 * dp).toInt(), (20 * dp).toInt(), 0) }
        lateinit var dialog: AlertDialog
        for (i in list) {
            val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            row.addView(TextView(a).apply {
                text = (if (i.done) "✓  " else "⚑  ") + i.text + "  ›"
                textSize = 16f
                setTextColor(if (i.done) 0xFF34C77B.toInt() else 0xFFF5C542.toInt())
                setPadding(0, (12 * dp).toInt(), 0, (12 * dp).toInt())
                isClickable = true
                setOnClickListener { dialog.dismiss(); open(a, i) }
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (!i.done) row.addView(TextView(a).apply {
                text = "Ignore"
                textSize = 13f; setTextColor(0xFF9AA3B2.toInt())
                setPadding((12 * dp).toInt(), (12 * dp).toInt(), 0, (12 * dp).toInt())
                isClickable = true
                setOnClickListener {
                    ignore(a, i.key)
                    row.alpha = 0.4f; isEnabled = false; text = "Ignored"
                    android.widget.Toast.makeText(a, "Won't pop up again. It stays on its page.", android.widget.Toast.LENGTH_SHORT).show()
                }
            })
            col.addView(row)
        }
        col.addView(TextView(a).apply {
            text = "Tap one to open it. Dismiss: it pops up again later until fixed. Ignore: never pops up again."
            textSize = 13f; setTextColor(0xFF9AA3B2.toInt()); typeface = Typeface.DEFAULT
            setPadding(0, (8 * dp).toInt(), 0, 0)
        })
        val n = list.size
        dialog = AlertDialog.Builder(a)
            .setTitle("$n thing${if (n == 1) "" else "s"} need${if (n == 1) "s" else ""} a look")
            .setView(col)
            .setPositiveButton("Dismiss", null)
            .create()
        dialog.show()
        markShown(a, list.map { it.key })
    }
}
