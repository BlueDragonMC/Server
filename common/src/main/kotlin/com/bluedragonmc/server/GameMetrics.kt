package com.bluedragonmc.server

import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight process-local counters updated by game lifecycle code and
 * exported by the server metrics endpoint.
 */
object GameMetrics {
    val gamesStarted = AtomicLong()
    val gamesEnded = AtomicLong()
    val gameDurationMillisTotal = AtomicLong()
    val gameInitializationFailures = AtomicLong()

    fun recordGameStarted() {
        gamesStarted.incrementAndGet()
    }

    fun recordGameEnded(durationMillis: Long) {
        gamesEnded.incrementAndGet()
        gameDurationMillisTotal.addAndGet(durationMillis.coerceAtLeast(0L))
    }

    fun recordInitializationFailure() {
        gameInitializationFailures.incrementAndGet()
    }
}
