package com.v2ray.ang.smart

import com.v2ray.ang.v2rayn.NetUtils
import com.v2ray.ang.v2rayn.Tags
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay

/** What the checker needs from the running service. All calls may block or suspend. */
interface SiteCheckEnvironment {
    fun currentRoutes(): List<SiteRoute>
    fun allowDirectForForeign(): Boolean

    /** Over the running tunnel, exactly as an app would get there. */
    suspend fun probeTunnel(host: String, port: Int): ProbeOutcome

    /** Over the selected server, even when a rule would send the site direct. */
    suspend fun probeSelectedServer(host: String, port: Int): ProbeOutcome
    suspend fun probeDirect(host: String, port: Int): ProbeOutcome
    suspend fun probeOtherServers(host: String, port: Int): List<ServerOutcome>
    suspend fun isInIran(outcome: ProbeOutcome): Boolean

    /** False when the tunnel or the network itself is down, in which case nothing can be learned. */
    suspend fun proxyIsHealthy(): Boolean
    suspend fun directIsHealthy(): Boolean
    suspend fun applyRoute(route: SiteRoute)
}

enum class CheckResult { SKIPPED, FINE, CHANGED, NOTHING_WORKS, NETWORK_DOWN }

/**
 * Checks each newly visited host once. Hosts that are fine are remembered in memory only, because
 * a list of them on disk would be a browsing history.
 */
class SiteRouteChecker(
    private val environment: SiteCheckEnvironment,
    private val now: () -> Long = System::currentTimeMillis,
    private val pauseMs: Long = 1500,
) {
    private data class Visit(val host: String, val port: Int, val direct: Boolean)

    private val queue = Channel<Visit>(64, BufferOverflow.DROP_OLDEST)
    private val seen = object : LinkedHashMap<String, Long>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, Long>) = size > 4000
    }

    /** Called for every reported connection; must return at once. */
    fun onConnection(host: String, port: Int, outboundTag: String) {
        val name = host.lowercase().trimEnd('.')
        if (port != 443 && port != 80) return
        if (!NetUtils.isDomain(name) || !name.contains('.')) return
        synchronized(seen) {
            val last = seen[name]
            if (last != null && now() - last < RECHECK_AFTER_MS) return
            seen[name] = now()
        }
        queue.trySend(Visit(name, port, outboundTag == Tags.DIRECT))
    }

    /** Runs until cancelled. */
    suspend fun run() {
        for (visit in queue) {
            val result = try {
                check(visit.host, visit.port, visit.direct)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                CheckResult.SKIPPED
            }
            // Give the host another chance once the network is back.
            if (result == CheckResult.NETWORK_DOWN) forget(visit.host)
            delay(pauseMs)
        }
    }

    fun forget(host: String) = synchronized(seen) { seen.remove(host); Unit }

    suspend fun check(host: String, port: Int, currentlyDirect: Boolean): CheckResult {
        // The user's own choice for a site is never overruled.
        val known = SiteRoutes.find(environment.currentRoutes(), host)
        if (known != null && !known.auto) return CheckResult.SKIPPED

        val current = if (currentlyDirect) environment.probeDirect(host, port) else environment.probeTunnel(host, port)
        if (current.works) return CheckResult.FINE

        val decision = if (currentlyDirect) {
            if (!environment.directIsHealthy()) return CheckResult.NETWORK_DOWN
            val proxy = environment.probeSelectedServer(host, port)
            val servers = if (proxy.works) emptyList() else environment.probeOtherServers(host, port)
            SiteDecider.afterDirectFailure(proxy, servers)
        } else {
            if (!environment.proxyIsHealthy()) return CheckResult.NETWORK_DOWN
            val direct = environment.probeDirect(host, port)
            val iranian = SiteDecider.isIranian(host, direct, environment.isInIran(direct))
            val servers = if (iranian && direct.works) emptyList() else environment.probeOtherServers(host, port)
            SiteDecider.afterProxyFailure(direct, servers, iranian, environment.allowDirectForForeign())
        }
        return when (decision) {
            is SiteDecision.Change -> {
                environment.applyRoute(SiteRoute(host, decision.target, decision.server?.guid.orEmpty(),
                    decision.server?.name.orEmpty(), auto = true, updatedAt = now()))
                CheckResult.CHANGED
            }
            SiteDecision.Keep -> CheckResult.FINE
            SiteDecision.NothingWorks -> CheckResult.NOTHING_WORKS
        }
    }

    private companion object {
        const val RECHECK_AFTER_MS = 6 * 60 * 60 * 1000L
    }
}
