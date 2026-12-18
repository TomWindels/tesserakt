package dev.tesserakt.concurrent

import kotlin.time.Duration

expect inline fun spinLoopHint()

/**
 * Backs off inside a spin loop that waits on another thread. The first few attempts busy-wait, after which the thread
 *  yields, as the thread being waited on may have been preempted, in which case spinning only delays it from being
 *  rescheduled. Waiting stops once [timeout] has elapsed since yielding started.
 */
internal class SpinWait(timeout: Duration) {

    private val timeoutNanos = timeout.inWholeNanoseconds

    private var attempt = 0

    private var yieldingSince = 0L

    /**
     * Waits a single step, returning `false` (without waiting) once the timeout has expired.
     */
    fun await(): Boolean {
        if (attempt < SPINS_BEFORE_YIELD) {
            ++attempt
            spinLoopHint()
            return true
        }
        val now = System.nanoTime()
        if (attempt == SPINS_BEFORE_YIELD) {
            ++attempt
            yieldingSince = now
        } else if (now - yieldingSince >= timeoutNanos) {
            return false
        }
        Thread.yield()
        return true
    }

    private companion object {
        const val SPINS_BEFORE_YIELD = 64
    }

}
