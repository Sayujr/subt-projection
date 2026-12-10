package dev.subt.trainingwidget

import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.max
import kotlin.math.min

/** One attempt got HTTP 429. [retryAfterMs] is the server's Retry-After, when it sent one. */
class TooManyRequests(val retryAfterMs: Long?) : IOException("intervals.icu returned HTTP 429 (too many requests)")

/** Every try ended in HTTP 429. */
class RateLimitException(val tries: Int, val waitedMs: Long) :
    IOException("intervals.icu returned HTTP 429 (too many requests) after $tries tries; waited ${waitedMs / 1000} s")

/**
 * How the app talks to intervals.icu without tripping its rate limit (pure, no Android): writes are spaced at most 2 requests per
 * second by one shared [Throttle]; reads (GET) go through a [Bucket] (a burst of [READ_BURST], then [READ_PER_SEC] a second); and an HTTP 429 is retried after the Retry-After time (or an exponential backoff, whichever is longer),
 * up to [MAX_TRIES] tries. Clock and sleep are injected so the logic is tested without waiting.
 */
object Pacing {
    /** At most 2 requests per second. */
    const val MIN_GAP_MS = 500L
    /** Reads: a burst of 8 requests at once, then 4 a second. */
    const val READ_BURST = 8
    const val READ_PER_SEC = 4.0
    const val MAX_TRIES = 5
    const val BASE_BACKOFF_MS = 1_000L
    /** Never wait longer than this for one retry, whatever Retry-After says. */
    const val MAX_WAIT_MS = 60_000L

    /** Retry-After as milliseconds: a number of seconds (decimals allowed) or an HTTP date; null when missing or unreadable. */
    fun parseRetryAfter(header: String?, nowMs: Long = System.currentTimeMillis()): Long? {
        val h = header?.trim().orEmpty()
        if (h.isEmpty()) return null
        h.toDoubleOrNull()?.let { return if (it < 0 || it.isNaN() || it.isInfinite()) null else (it * 1000).toLong() }
        return runCatching { ZonedDateTime.parse(h, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() - nowMs }
            .getOrNull()?.coerceAtLeast(0L)
    }

    /** The wait after the [attempt]-th failed try (1 = first): 1 s, 2 s, 4 s, 8 s…, at least the server's Retry-After, at most [MAX_WAIT_MS]. */
    fun backoffMs(attempt: Int, retryAfterMs: Long?): Long {
        val exp = BASE_BACKOFF_MS shl min(max(attempt - 1, 0), 10)
        return min(max(exp, retryAfterMs ?: 0L), MAX_WAIT_MS)
    }

    /** Hands out request slots at least [minGapMs] apart, across threads. */
    class Throttle(
        private val minGapMs: Long = MIN_GAP_MS,
        private val now: () -> Long = { System.nanoTime() / 1_000_000 },
        private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    ) {
        private var nextAt = Long.MIN_VALUE

        /** Waits for the next free slot; returns how long it waited (ms). */
        fun acquire(): Long {
            val wait = synchronized(this) {
                val n = now()
                val at = max(n, nextAt)
                nextAt = at + minGapMs
                at - n
            }
            if (wait > 0) sleep(wait)
            return max(wait, 0L)
        }

        /** After a 429: no slot is handed out for [ms] (every thread waits, not only the one that was refused). */
        fun holdOff(ms: Long) = synchronized(this) { nextAt = max(nextAt, now() + ms) }
    }

    /**
     * Token bucket for reads: [burst] requests may go at once, then [perSec] a second. A 429 ([holdOff]) stops every thread for that time.
     * Clock and sleep are injected for tests.
     */
    class Bucket(
        private val burst: Int = READ_BURST,
        private val perSec: Double = READ_PER_SEC,
        private val now: () -> Long = { System.nanoTime() / 1_000_000 },
        private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    ) {
        private var tokens = burst.toDouble()
        private var last = Long.MIN_VALUE
        private var blockedUntil = Long.MIN_VALUE

        /** Waits for a free slot; returns how long it waited (ms). */
        fun acquire(): Long {
            val wait = synchronized(this) {
                val n = now()
                if (last != Long.MIN_VALUE) tokens = min(burst.toDouble(), tokens + (n - last) * perSec / 1000.0)
                last = n
                tokens -= 1.0
                val forTokens = if (tokens >= 0) 0L else Math.ceil(-tokens * 1000.0 / perSec).toLong()
                val forHold = if (blockedUntil == Long.MIN_VALUE) 0L else max(0L, blockedUntil - n)
                max(forTokens, forHold)
            }
            if (wait > 0) sleep(wait)
            return wait
        }

        fun holdOff(ms: Long) = synchronized(this) { blockedUntil = max(blockedUntil, now() + ms) }
    }

    /**
     * Runs [call]; when it throws [TooManyRequests] waits [backoffMs] and tries again, up to [maxTries] tries in all. [onWait] gets
     * (the try that failed, the wait in ms) before each pause, so a caller can say "waiting 4 s". Other exceptions pass through at once.
     * Throws [RateLimitException] when every try was refused.
     */
    fun <T> withRetry(
        maxTries: Int = MAX_TRIES,
        sleep: (Long) -> Unit = { Thread.sleep(it) },
        onWait: (Int, Long) -> Unit = { _, _ -> },
        call: () -> T,
    ): T {
        var attempt = 0
        var waited = 0L
        while (true) {
            attempt++
            try {
                return call()
            } catch (e: TooManyRequests) {
                if (attempt >= maxTries) throw RateLimitException(attempt, waited)
                val w = backoffMs(attempt, e.retryAfterMs)
                onWait(attempt, w)
                sleep(w)
                waited += w
            }
        }
    }

    /** A bulk run's honest result: what was applied, what is left, and why it stopped (null when all went through). */
    class Progress(val done: Int, val total: Int, val stoppedBy: String? = null) {
        val left get() = total - done
        val complete get() = stoppedBy == null && done >= total
        /** "Applied 3 of 5; 2 left (intervals.icu asked us to slow down). Tap again to continue." */
        fun text(what: String = "Applied"): String = when {
            complete -> "$what $done of $total"
            done == 0 -> "Nothing applied ($left left): $stoppedBy. Tap again to continue."
            else -> "$what $done of $total; $left left ($stoppedBy). Tap again to continue."
        }
    }

    /**
     * Applies [items] one by one with [apply]; stops at the first item that fails and keeps what was applied (nothing is rolled back).
     * The rest is reported as left to do, so the caller can run it again later.
     */
    fun <I> applyAll(items: List<I>, apply: (I) -> Unit): Progress {
        var done = 0
        for (item in items) {
            try { apply(item) } catch (e: IOException) { return Progress(done, items.size, reason(e)) }
            done++
        }
        return Progress(done, items.size)
    }

    fun reason(e: Throwable): String = when (e) {
        is RateLimitException, is TooManyRequests -> "intervals.icu asked us to slow down (HTTP 429)"
        else -> e.message ?: e.javaClass.simpleName
    }
}

/** A bulk write stopped part-way: what went through stays applied; [progress] says how far it got and why it stopped. */
class PartialApply(val progress: Pacing.Progress, what: String = "Applied") : IOException(progress.text(what))
