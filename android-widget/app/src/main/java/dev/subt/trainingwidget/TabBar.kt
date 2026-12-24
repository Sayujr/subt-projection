package dev.subt.trainingwidget

/**
 * The app's bottom bar, left to right: Today · Week · Plan · Wattson · Calendar, then ☰ More (pure, no Android).
 * Entries are the tab names widgets and notifications send in [MainActivity.EXTRA_TAB]. Tabs not listed here
 * (Streaks, SubT, Power, Race, Recovery) are in More and still open by name, so old deep links keep working.
 */
object TabBar {
    /** Calendar sits in the bar but opens its own screen ([CalendarActivity]). */
    const val CALENDAR = "CALENDAR"
    const val CALENDAR_ICON = "▦"
    const val CALENDAR_LABEL = "Calendar"

    val ORDER: List<String> = listOf("HOME", "WEEK", "PLAN", "COACH", CALENDAR)

    fun inBar(name: String?): Boolean = name != null && name in ORDER

    /** A bar entry that opens a separate screen instead of a tab inside the app. */
    fun opensActivity(name: String?): Boolean = name == CALENDAR

    /** Position in the bar (0 = left), or -1 for tabs that live in More. */
    fun index(name: String?): Int = if (name == null) -1 else ORDER.indexOf(name)
}
