package com.v2ray.ang.smart

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

interface FailoverEnvironment {
    /** Delay of the running tunnel in ms, or a negative value when nothing gets through. */
    suspend fun measureCurrent(): Long
    /** The other servers of the same subscription, best known first. */
    suspend fun candidates(): List<ServerRef>
    suspend fun measure(server: ServerRef): Long
    suspend fun switchTo(server: ServerRef): Boolean
    fun hasNetwork(): Boolean
    /** Called once when no server answers, and again with false after recovery. */
    fun onAllServersDown(down: Boolean)
}

/**
 * Keeps one server for as long as it works and moves to the fastest other one when it stops.
 * Staying put matters: many sites log the user out when the address changes.
 */
class ServerFailover(
    private val environment: FailoverEnvironment,
    private val failuresBeforeSwitch: Int = 2,
    private val retryDelayMs: Long = 3000,
    private val parallel: Int = 6,
) {
    private var reportedDown = false

    enum class Result { HEALTHY, SWITCHED, ALL_DOWN, NO_NETWORK }

    suspend fun checkOnce(): Result {
        repeat(failuresBeforeSwitch) { attempt ->
            if (!environment.hasNetwork()) return Result.NO_NETWORK
            if (environment.measureCurrent() >= 0) return healthy()
            if (attempt < failuresBeforeSwitch - 1) delay(retryDelayMs)
        }
        // Batches keep a large subscription from opening hundreds of tunnels at once.
        for (batch in environment.candidates().chunked(parallel)) {
            if (!environment.hasNetwork()) return Result.NO_NETWORK
            val best = coroutineScope {
                batch.map { server -> async { server to environment.measure(server) } }.map { it.await() }
            }.filter { it.second >= 0 }.sortedBy { it.second }
            for ((server, _) in best) {
                if (environment.switchTo(server)) {
                    healthy()
                    return Result.SWITCHED
                }
            }
        }
        if (!reportedDown) {
            reportedDown = true
            environment.onAllServersDown(true)
        }
        return Result.ALL_DOWN
    }

    private fun healthy(): Result {
        if (reportedDown) {
            reportedDown = false
            environment.onAllServersDown(false)
        }
        return Result.HEALTHY
    }
}
