package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context

/**
 * The "Travel view" switch at the top of Today. On a trip it switches the real travel view; off lasts until 06:00 tomorrow. On other days
 * (when "Show the switch any time" is on in Settings › Travel) it shows the travel view as the preview does: nothing is saved, off at midnight.
 */
object TravelSwitch {
    private const val K_ANY = "travel_switch_any"
    private fun sp(ctx: Context) = ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE)
    fun any(ctx: Context): Boolean = sp(ctx).getBoolean(K_ANY, false)
    fun setAny(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean(K_ANY, on).apply()

    private fun travelDay(ctx: Context) = runCatching { TravelStore.isTravelDay(ctx) }.getOrDefault(false)
    /** Also while a preview runs, so the switch can always turn off what it shows. */
    fun shown(ctx: Context): Boolean = any(ctx) || travelDay(ctx) || PreviewStore.active(ctx)

    /** The words next to the switch, for a screen [wDp] wide. Pure. */
    fun label(wDp: Int): String = if (wDp >= 400) "✈ Travel view" else "✈ Travel"

    /** [after] runs when Today can be drawn again, also when it couldn't be switched on. */
    fun set(a: Activity, on: Boolean, after: () -> Unit) {
        val trip = travelDay(a)
        if (on) {
            if (trip) { TravelStore.setFocus(a, true); after() } else PreviewUi.live(a, after, after)
        } else {
            if (PreviewStore.active(a)) PreviewStore.exit(a)
            if (trip) { TravelStore.setFocus(a, false); GymUi(a).toast("Travel view is off until 06:00 tomorrow") }
            after()
        }
    }
}
