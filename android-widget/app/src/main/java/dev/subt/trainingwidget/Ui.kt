package dev.subt.trainingwidget

/**
 * The app's text sizes (sp), taken from the sizes the screens already use most, so the look stays the same.
 * New screens use these names; [snap] maps an odd size to the nearest one.
 */
object Ui {
    const val XS = 10f        // chart axis notes, tiny captions
    const val LABEL = 11f     // UPPERCASE card labels, footnotes
    const val SMALL = 12f     // secondary lines, hints
    const val NOTE = 12.5f    // tab labels, folded explanations
    const val BODY_S = 13f    // rows, chips, buttons' small text
    const val BODY = 14f      // main text
    const val HEAD = 15f      // emphasised lines
    const val LEAD = 16f      // sheet and card headings
    const val TITLE = 18f     // sheet titles
    const val BIG = 22f       // big numbers

    /** "5.6 mi (9.0 km)" with the km part smaller, for big numbers; any other text stays as it is. */
    fun smallKm(t: String): CharSequence {
        val i = t.lastIndexOf('('); if (i < 1 || !t.endsWith("km)")) return t
        return android.text.SpannableString(t).apply { setSpan(android.text.style.RelativeSizeSpan(0.65f), i, t.length, 0) }
    }

    val SCALE = listOf(XS, LABEL, SMALL, NOTE, BODY_S, BODY, HEAD, LEAD, TITLE, BIG)

    /** The scale value nearest to [sp] (the larger one on a tie). */
    fun snap(sp: Float): Float = SCALE.minWithOrNull(compareBy<Float> { Math.abs(it - sp) }.thenByDescending { it }) ?: sp
}
