package dev.subt.trainingwidget

/** Error lines that are never empty in the debug log, and plain error text for the screen ([plain]). */
object ErrText {
    const val NO_CONNECTION = "No connection · try again"
    const val GENERIC = "Something went wrong · try again"
    const val SERVER = "The server had a problem · try again later"
    const val TOO_MANY = "Too many requests · try again in a minute"

    private val NETWORK = setOf(
        "UnknownHostException", "SocketTimeoutException", "ConnectException", "NoRouteToHostException", "SocketException",
        "SSLException", "SSLHandshakeException", "SSLProtocolException", "SSLPeerUnverifiedException", "InterruptedIOException",
        "PortUnreachableException", "HttpRetryException", "UnresolvedAddressException", "ConnectTimeoutException",
    )
    /** Programming errors: their messages are never meant for people. */
    private val TECHNICAL = setOf(
        "NullPointerException", "KotlinNullPointerException", "ClassCastException", "IndexOutOfBoundsException",
        "ArrayIndexOutOfBoundsException", "StringIndexOutOfBoundsException", "NumberFormatException", "JSONException",
        "ArithmeticException", "ConcurrentModificationException", "UninitializedPropertyAccessException", "NoSuchElementException",
        "OutOfMemoryError", "StackOverflowError", "DateTimeParseException", "DateTimeException", "UnsupportedOperationException",
        "NoSuchMethodError", "NoClassDefFoundError", "SecurityException", "EOFException", "FileNotFoundException",
    )
    private val TECH_WORDS = listOf("Exception", "Error:", "java.", "javax.", "kotlin.", "android.", "org.json", "\tat ", "Attempt to invoke",
        "Unable to resolve host", "failed to connect", "timeout", "timed out", "ECONNREFUSED", "ENETUNREACH")

    /**
     * Plain text for the screen or a toast (pure): "No connection · try again" for network failures, short server / rate-limit lines,
     * the app's own readable messages as they are, and [fallback] for anything technical. Full details belong in the debug log ([log]).
     */
    fun plain(className: String, message: String?, fallback: String = GENERIC): String {
        val m = message?.trim().orEmpty()
        val lower = m.lowercase()
        if (className in NETWORK || "unable to resolve host" in lower || "failed to connect" in lower || "timeout" in lower ||
            "timed out" in lower || "econnrefused" in lower || "enetunreach" in lower || "network is unreachable" in lower ||
            lower.startsWith("offline")) return NO_CONNECTION
        if (Regex("""HTTP 429\b""").containsMatchIn(m)) return TOO_MANY
        if (Regex("""HTTP 5\d\d\b""").containsMatchIn(m)) return SERVER
        if (className in TECHNICAL || m.isEmpty()) return fallback
        if (m.startsWith("No value for ") || (m.startsWith("Value ") && " of type " in m)) return fallback   // org.json
        if (TECH_WORDS.any { it in m } && !m.startsWith("intervals.icu") && !m.startsWith("Hevy") && !m.startsWith("Strava")) return fallback
        return if (m.length > 160) m.take(157).trimEnd() + "…" else m
    }

    /** [plain] for a thrown error, looking through its causes for a network failure first. */
    fun plain(e: Throwable, fallback: String = GENERIC): String {
        var c: Throwable? = e
        var depth = 0
        while (c != null && depth < 5) {
            if (plain(c.javaClass.simpleName, c.message, fallback) == NO_CONNECTION) return NO_CONNECTION
            c = c.cause; depth++
        }
        return plain(e.javaClass.simpleName, e.message, fallback)
    }

    /** For the screen: logs the full error under [where] ([log]) and returns its [plain] text. */
    fun shown(where: String, e: Throwable, fallback: String = GENERIC): String {
        runCatching { log(where, e) }
        return plain(e, fallback)
    }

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
