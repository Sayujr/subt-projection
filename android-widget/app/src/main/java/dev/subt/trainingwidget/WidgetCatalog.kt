package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context

/**
 * Every home-screen widget the app offers, for the in-app Widgets gallery ([WidgetsActivity]) and the travel carousel ([WidgetsUi]):
 * its provider, group, name, size, one line on what it shows and its preview picture. Adding goes through the launcher's own pin dialog
 * ([AppWidgetManager.requestPinAppWidget]); launchers that can't pin get short instructions. Nothing here writes anywhere.
 */
object WidgetCatalog {
    enum class Group(val title: String, val key: String) {
        NORMAL("Normal days", "normal"),
        TRAVEL("Travel", "travel"),
        OTHER("Run windows & other", "other"),
    }

    /** [label] / [desc]: the launcher's own strings (so the gallery and the launcher list say the same). [size]: cells (width × height). */
    data class Entry(
        val key: String, val cls: Class<*>, val group: Group, val label: Int, val desc: Int, val size: String, val preview: Int?,
        val plan: PlanWidgets.Kind? = null,
        /** Also counts as a travel widget (the auto-swap Training Today widget, listed with the normal ones): the travel carousel offers it and
         *  the travel-widget reminder stops once it is placed. */
        val alsoTravel: Boolean = false,
    ) {
        val small: Boolean get() = size.startsWith("2")
        val slim: Boolean get() = size.endsWith("×1")
    }

    val ENTRIES: List<Entry> = listOf(
        Entry("plan_countdown", PlanCountdownWidgetProvider::class.java, Group.NORMAL, R.string.plan_countdown_widget_label, R.string.plan_countdown_widget_description,
            "4×2", R.drawable.preview_plan_countdown, PlanWidgets.Kind.COUNTDOWN),
        Entry("plan_fallback", PlanFallbackWidgetProvider::class.java, Group.NORMAL, R.string.plan_fallback_widget_label, R.string.plan_fallback_widget_description,
            "4×2", R.drawable.preview_plan_fallback, PlanWidgets.Kind.FALLBACK),
        Entry("plan_ring", PlanRingWidgetProvider::class.java, Group.NORMAL, R.string.plan_ring_widget_label, R.string.plan_ring_widget_description,
            "2×2", R.drawable.preview_plan_ring, PlanWidgets.Kind.RING),
        Entry("plan_risk", PlanRiskWidgetProvider::class.java, Group.NORMAL, R.string.plan_risk_widget_label, R.string.plan_risk_widget_description,
            "2×2", R.drawable.preview_plan_risk, PlanWidgets.Kind.RISK),
        Entry("plan_move", PlanMoveWidgetProvider::class.java, Group.NORMAL, R.string.plan_move_widget_label, R.string.plan_move_widget_description,
            "4×2", R.drawable.preview_plan_move, PlanWidgets.Kind.MOVE_NORMAL),
        Entry("plan_smart", PlanSmartWidgetProvider::class.java, Group.NORMAL, R.string.plan_smart_widget_label, R.string.plan_smart_widget_description,
            "4×2", R.drawable.preview_plan_smart, PlanWidgets.Kind.SMART),
        Entry("plan_week", PlanWeekWidgetProvider::class.java, Group.NORMAL, R.string.plan_week_widget_label, R.string.plan_week_widget_description,
            "4×1", R.drawable.preview_plan_week, PlanWidgets.Kind.WEEK_STRIP),
        Entry("plan_auto", PlanAutoWidgetProvider::class.java, Group.NORMAL, R.string.plan_auto_widget_label, R.string.plan_auto_widget_description,
            "4×2", R.drawable.preview_plan_auto, PlanWidgets.Kind.AUTO, alsoTravel = true),
        Entry("travel_focus", TravelFocusWidgetProvider::class.java, Group.TRAVEL, R.string.travel_focus_widget_label, R.string.travel_focus_widget_description,
            "4×3", R.drawable.preview_travel_focus, PlanWidgets.Kind.TRAVEL_FOCUS),
        Entry("travel_move", TravelMoveWidgetProvider::class.java, Group.TRAVEL, R.string.travel_move_widget_label, R.string.travel_move_widget_description,
            "4×2", R.drawable.preview_travel_move, PlanWidgets.Kind.MOVE_DAY),
        Entry("travel_small", TravelSmallWidgetProvider::class.java, Group.TRAVEL, R.string.travel_small_widget_label, R.string.travel_small_widget_description,
            "2×2", R.drawable.preview_travel_small, PlanWidgets.Kind.TRAVEL_SMALL),
        Entry("travel_steps", TravelStepsWidgetProvider::class.java, Group.TRAVEL, R.string.travel_steps_widget_label, R.string.travel_steps_widget_description,
            "2×2", R.drawable.preview_travel_steps, PlanWidgets.Kind.STEPS_FLOOR),
        Entry("travel_trip", TravelTripWidgetProvider::class.java, Group.TRAVEL, R.string.travel_trip_widget_label, R.string.travel_trip_widget_description,
            "4×1", R.drawable.preview_travel_trip, PlanWidgets.Kind.TRIP_STRIP),
        Entry("runwindows", RunWindowsWidgetProvider::class.java, Group.OTHER, R.string.runwindows_widget_label, R.string.runwindows_widget_description, "4×2", null),
        Entry("full", TrainingWidgetProvider::class.java, Group.OTHER, R.string.widget_label, R.string.widget_description, "4×3", R.drawable.preview_full),
        Entry("trend", TrendWidgetProvider::class.java, Group.OTHER, R.string.trend_widget_label, R.string.trend_widget_description, "4×2", R.drawable.preview_trend),
        Entry("compact", CompactWidgetProvider::class.java, Group.OTHER, R.string.compact_widget_label, R.string.compact_widget_description, "4×2", R.drawable.preview_compact),
        Entry("workouts", WorkoutsWidgetProvider::class.java, Group.OTHER, R.string.workouts_widget_label, R.string.workouts_widget_description, "4×1", R.drawable.preview_workouts),
        Entry("week", WeekWidgetProvider::class.java, Group.OTHER, R.string.week_widget_label, R.string.week_widget_description, "4×2", R.drawable.preview_week),
        Entry("race", RaceWidgetProvider::class.java, Group.OTHER, R.string.race_widget_label, R.string.race_widget_description, "2×2", R.drawable.preview_race),
        Entry("recovery", RecoveryWidgetProvider::class.java, Group.OTHER, R.string.recovery_widget_label, R.string.recovery_widget_description, "4×2", R.drawable.preview_recovery),
        Entry("sleep_week", SleepWeekWidgetProvider::class.java, Group.OTHER, R.string.sleep_week_widget_label, R.string.sleep_week_widget_description, "4×2", R.drawable.preview_sleep_week),
        Entry("subt", SubtWidgetProvider::class.java, Group.OTHER, R.string.subt_widget_label, R.string.subt_widget_description, "2×2", R.drawable.preview_subt),
    )

    fun inGroup(g: Group) = ENTRIES.filter { it.group == g }
    /** The travel widgets plus those that also count as one (Training Today, which switches to travel content by itself). */
    val TRAVEL: List<Entry> get() = inGroup(Group.TRAVEL) + ENTRIES.filter { it.alsoTravel && it.group != Group.TRAVEL }

    /** The launcher label without the app's name in front ("Training Today · A · Countdown" → "A · Countdown"). */
    fun name(ctx: Context, e: Entry): String = shortName(ctx.getString(e.label))
    fun shortName(label: String): String = label.removePrefix("Training Today · ").removePrefix("Training Today").ifBlank { label }

    /** How many of [e] are on the home screen(s) now. */
    fun placed(ctx: Context, e: Entry): Int =
        runCatching { AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, e.cls)).size }.getOrDefault(0)

    fun anyPlaced(ctx: Context, group: Group): Boolean = (if (group == Group.TRAVEL) TRAVEL else inGroup(group)).any { placed(ctx, it) > 0 }

    fun pinSupported(ctx: Context): Boolean = runCatching { AppWidgetManager.getInstance(ctx).isRequestPinAppWidgetSupported }.getOrDefault(false)

    /** Set when the launcher's pin dialog was opened, so a screen redraws when it comes back (the widget may be on the home screen now). */
    @Volatile var pinAskedAt = 0L
    fun takePinAsked(): Boolean = (pinAskedAt > 0).also { pinAskedAt = 0L }

    /** Opens the launcher's "Add widget" dialog for [e]; when the launcher can't, says how to add it by hand. */
    fun pin(a: Activity, e: Entry) {
        val ok = runCatching {
            val mgr = AppWidgetManager.getInstance(a)
            mgr.isRequestPinAppWidgetSupported && mgr.requestPinAppWidget(ComponentName(a, e.cls), null, null)
        }.getOrDefault(false)
        if (ok) { pinAskedAt = System.currentTimeMillis(); return }
        AlertDialog.Builder(a).setTitle("Add it from the home screen")
            .setMessage(howTo(name(a, e), e.group == Group.TRAVEL))
            .setPositiveButton("OK", null).show()
    }

    fun howTo(name: String, travel: Boolean = false): String =
        "Long-press an empty spot on your home screen › Widgets › Training Today, then drag \"$name\" onto the screen." +
            if (travel) " After the trip, long-press it to remove it." else ""
}
