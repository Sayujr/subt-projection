package dev.subt.trainingwidget

import android.content.Context
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Last month's Mechanics report as text, for the monthly report notification: the same title and lines as the report card at the bottom of
 * the Mechanics page, built from the saved Mechanics data (nothing is downloaded). Safe to call off the main thread.
 */
object MechReport {
    /** (title, body) of last month's report, or null when there's no saved data or no Stryd run last month. */
    fun lastMonthSummary(ctx: Context): Pair<String, String>? = runCatching {
        val all = MechStore.load(ctx)?.runs ?: return null
        val today = LocalDate.now()
        val recent = MechMath.between(all, today.minusDays(MechMath.BASE_DAYS), today.plusDays(1))
        val p0 = MechMath.refPower(recent.filter { it.hasStryd }) ?: MechMath.refPower(recent) ?: return null
        val kg = runCatching { PowerModel.now(ctx)?.kg }.getOrNull()
        val lines = MechMath.monthly(all, p0, kg, today) ?: return null
        text(lines, today)
    }.onFailure { DebugLog.error("mechanics: monthly summary", it) }.getOrNull()

    /** The card's title ("November form report") and its lines, one "label: value" per line (pure). */
    fun text(lines: List<Pair<String, String>>, today: LocalDate): Pair<String, String> {
        val month = today.withDayOfMonth(1).minusMonths(1).format(DateTimeFormatter.ofPattern("MMMM", Locale.US))
        return "$month form report" to lines.joinToString("\n") { "${it.first}: ${it.second}" }
    }
}
