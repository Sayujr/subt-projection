package dev.subt.trainingwidget

import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Fails a test that hangs after [seconds] and prints where its thread was, so a frozen screen names its cause instead of using up the
 * whole run's time limit.
 */
class StuckWatch(private val seconds: Long = 60) : TestRule {
    override fun apply(base: Statement, d: Description) = object : Statement() {
        override fun evaluate() {
            val test = Thread.currentThread()
            val done = java.util.concurrent.atomic.AtomicBoolean()
            val watch = Thread({
                try {
                    Thread.sleep(seconds * 1000)
                    for (n in 1..4) {
                        if (done.get()) return@Thread
                        println("STUCK ${d.methodName} ($n):\n" + test.stackTrace.take(70).joinToString("\n") { "   at $it" })
                        Thread.sleep(1500)
                    }
                    // the app's own catch blocks may swallow the first ones
                    for (n in 1..40) { if (done.get()) return@Thread; @Suppress("DEPRECATION") test.stop(); Thread.sleep(500) }
                    if (!done.get()) { System.out.flush(); Runtime.getRuntime().halt(3) }
                } catch (_: InterruptedException) {}
            }, "stuck-watch").apply { isDaemon = true }
            watch.start()
            try { base.evaluate() } finally { done.set(true); watch.interrupt() }
        }
    }
}
