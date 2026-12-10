package dev.subt.trainingwidget

import java.util.concurrent.locks.ReentrantLock

/**
 * One process-wide lock for the automatic writers to intervals.icu (the gym sync and linking, the gym roll-forward, the 19:00 bike check,
 * run-target and run-rating fixes, the history load fill). Two of them never run at the same time, so no two can read the same state
 * and both act on it (a double delete, a doubled manual activity, a lost saved copy). Re-entrant: a writer called from inside another
 * (the sync calls the roll-forward) simply continues. Taps in the app that write once (Undo, Push) don't need it.
 */
object IcuWriteLock {
    private val lock = ReentrantLock()

    /** Runs [block] holding the lock, waiting for any other writer to finish first. */
    fun <T> hold(block: () -> T): T {
        lock.lock()
        try { return block() } finally { lock.unlock() }
    }

    val isHeld: Boolean get() = lock.isLocked
}
