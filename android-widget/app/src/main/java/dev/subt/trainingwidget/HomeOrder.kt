package dev.subt.trainingwidget

import android.content.Context

/** The order of the cards on the Today screen, set in Settings → Home screen. */
object HomeOrder {
    /** key → name shown in Settings. */
    val CARDS = linkedMapOf(
        "tomorrow" to "Tomorrow in one line (after 22:00)",
        "verdict" to "Today's call",
        "habits" to "Yesterday's habits (mornings)",
        "today" to "Today (workouts, Fitness chart)",
        "power" to "Today's power targets",
        "hikes" to "Hikes (trips, and weekends you ask for)",
        "window" to "Best run window",
        "busy" to "Busy today (times you can't run)",
        "boost" to "Long-run boost (Fri, Sat, Tue)",
        "coach" to "Coach replied",
        "gym" to "Gym today",
        "deviations" to "Your numbers vs intervals.icu",
        "recent" to "Recent workouts",
        "checklist" to "This week's checklist",
        "streak" to "Streak",
    )
    val DEFAULT = listOf("tomorrow", "verdict", "habits", "today", "power", "window", "busy", "hikes", "boost", "coach", "gym", "deviations", "recent", "checklist", "streak")
    private const val K = "home_order"

    /** The order; the habits card is only in it while Settings › Daily habits is on, the hikes card only on its days ([HikeStore.onToday]). */
    fun load(ctx: Context): List<String> = saved(ctx).let { if (HabitsStore.on(ctx)) it else it - "habits" }.let { if (HikeStore.onToday(ctx)) it else it - "hikes" }
        .let { if (TomorrowLine.due(ctx)) it else it - "tomorrow" }

    /** Saved order; cards added in later versions are appended in their default place, unknown keys dropped. */
    private fun saved(ctx: Context): List<String> {
        val saved = ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE).getString(K, null)
            ?.split(",")?.map { it.trim() }?.filter { it in CARDS }?.distinct() ?: return DEFAULT
        return merge(saved)
    }

    /** A card missing from [saved] goes right after the card before it in [DEFAULT] (e.g. Busy today under the run window), else at its default index. */
    fun merge(saved: List<String>): List<String> {
        val out = saved.toMutableList()
        for ((i, k) in DEFAULT.withIndex()) if (k !in out) {
            val prev = DEFAULT.getOrNull(i - 1)
            out.add(if (prev != null && prev in out) out.indexOf(prev) + 1 else minOf(i, out.size), k)
        }
        return out
    }

    fun save(ctx: Context, order: List<String>) =
        ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE).edit().putString(K, order.joinToString(",")).apply()

    fun move(order: List<String>, key: String, by: Int): List<String> {
        val i = order.indexOf(key); val j = i + by
        if (i < 0 || j !in order.indices) return order
        return order.toMutableList().apply { removeAt(i); add(j, key) }
    }
}
