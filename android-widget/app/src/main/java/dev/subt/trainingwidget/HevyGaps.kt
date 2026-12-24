package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import java.time.LocalDate
import java.time.ZoneId

/**
 * Read-only check: Hevy gym sessions whose day has no gym-like activity in intervals.icu (nothing that isn't a run, ride, walk
 * or hike). Writes nothing; it only lists the days.
 */
object HevyGaps {
    private val NOT_GYM = Regex("run|ride|bike|cycl|walk|hike", RegexOption.IGNORE_CASE)
    private val CARDIO_ONLY = Regex("^(running|cycling|walking)$", RegexOption.IGNORE_CASE)

    data class Gap(val date: LocalDate, val title: String, val minutes: Int)

    /** Hevy gym workouts (not "Running"/"Cycling" entries) on days with no gym-like intervals activity. */
    fun find(hevy: List<HevyWorkout>, rows: List<IcuApi.ActRow>, zone: ZoneId = ZoneId.systemDefault()): List<Gap> {
        val gymDays = rows.filter { !NOT_GYM.containsMatchIn(it.type) }.map { it.date }.toSet()
        return hevy.filter { h -> h.exercises.any { !CARDIO_ONLY.matches(it.title.trim()) } }
            .mapNotNull { h ->
                val d = h.date(zone) ?: return@mapNotNull null
                if (d.toString() in gymDays) null
                else Gap(d, h.title, if (h.start != null && h.end != null) java.time.Duration.between(h.start, h.end).toMinutes().toInt() else 0)
            }.sortedBy { it.date }
    }

    /** Settings → Gym button: reads all Hevy workouts and the matching years of intervals.icu, then shows the list. */
    fun check(a: Activity, say: (String) -> Unit) {
        val key = SecureKey.loadHevy(a) ?: return say("Add your Hevy key first")
        val creds = Prefs.credentials(a) ?: return say("Connect intervals.icu first")
        say("Reading Hevy and intervals.icu…")
        Thread {
            val r = runCatching {
                val hevy = HevyParse.workouts(HevyApi(key).workouts(maxPages = 100))
                val first = hevy.mapNotNull { it.date() }.minOrNull() ?: LocalDate.now()
                val api = IcuApi(creds)
                val rows = (first.year..LocalDate.now().year).flatMap { y ->
                    api.fetchActivityRows(LocalDate.of(y, 1, 1), LocalDate.of(y, 12, 31).plusDays(1))
                }
                hevy.size to find(hevy, rows)
            }
            a.runOnUiThread {
                r.fold({ (n, gaps) ->
                    say("Checked $n Hevy workouts: ${gaps.size} gym day(s) not in intervals.icu")
                    val byYear = gaps.groupBy { it.date.year }.toSortedMap().entries.joinToString("\n") { (y, l) -> "$y: ${l.size}" }
                    val list = gaps.takeLast(80).joinToString("\n") { "${it.date} · ${it.title.take(30)} · ${it.minutes} min" }
                    AlertDialog.Builder(a).setTitle("Hevy days missing in intervals.icu")
                        .setMessage(if (gaps.isEmpty()) "Every Hevy gym session has an activity that day in intervals.icu." else
                            "Nothing was changed; this is only a list.\n\n$byYear\n\n$list" + if (gaps.size > 80) "\n… and ${gaps.size - 80} earlier" else "")
                        .setPositiveButton("OK", null).show()
                }, { say("Couldn't check: ${ErrText.shown("HevyGaps", it)}") })
            }
        }.start()
    }
}
