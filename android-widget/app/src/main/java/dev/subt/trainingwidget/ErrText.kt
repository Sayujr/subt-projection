package dev.subt.trainingwidget

/** Error lines that are never empty in the debug log. */
object ErrText {
    /** The exception's message, or its class name when it has none. */
    fun of(e: Throwable): String = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName

    /**
     * Like [DebugLog.error], but Android prints no stack trace for some exceptions (no network, for one), which left the line empty
     * after the colon: then the class name and message are logged instead.
     */
    fun log(where: String, e: Throwable) {
        if (android.util.Log.getStackTraceString(e).isNotBlank()) DebugLog.error(where, e)
        else DebugLog.log(null, DebugLog.ERR, "$where: ${e.javaClass.simpleName}" + (e.message?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ""))
    }
}
