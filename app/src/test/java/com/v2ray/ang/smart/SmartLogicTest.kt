package com.v2ray.ang.smart

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SmartLogicTest {
    private val ok = ProbeOutcome(200, 100)
    private val refused = ProbeOutcome(403, 100)
    private val dead = ProbeOutcome(error = "timeout")
    private val serverA = ServerRef("a", "A")
    private val serverB = ServerRef("b", "B")

    private class Fake(
        val proxy: ProbeOutcome, val direct: ProbeOutcome, val servers: List<ServerOutcome> = emptyList(),
        val iran: Boolean = false, val allow: Boolean = true, val proxyUp: Boolean = true, val directUp: Boolean = true,
        var routes: List<SiteRoute> = emptyList(),
    ) : SiteCheckEnvironment {
        var serverProbes = 0
        override fun currentRoutes() = routes
        override fun allowDirectForForeign() = allow
        override suspend fun probeTunnel(host: String, port: Int) = proxy
        override suspend fun probeSelectedServer(host: String, port: Int) = proxy
        override suspend fun probeDirect(host: String, port: Int) = direct
        override suspend fun probeOtherServers(host: String, port: Int) = servers.also { serverProbes++ }
        override suspend fun isInIran(outcome: ProbeOutcome) = iran
        override suspend fun proxyIsHealthy() = proxyUp
        override suspend fun directIsHealthy() = directUp
        override suspend fun applyRoute(route: SiteRoute) { routes = SiteRoutes.put(routes, route) }
    }

    private fun check(env: Fake, host: String = "site.com", direct: Boolean = false) =
        runBlocking { SiteRouteChecker(env, now = { 1L }).check(host, 443, direct) }

    @Test
    fun `a working site is left alone`() {
        val env = Fake(ok, ok)
        assertEquals(CheckResult.FINE, check(env))
        assertTrue(env.routes.isEmpty())
    }

    @Test
    fun `an Iranian site that refuses the server goes direct without trying servers`() {
        for (env in listOf(Fake(refused, ok, iran = true), Fake(dead, ok.copy(looksPersian = true)))) {
            assertEquals(CheckResult.CHANGED, check(env))
            assertEquals(SiteTarget.DIRECT, env.routes.single().target)
            assertEquals(0, env.serverProbes)
        }
    }

    @Test
    fun `a foreign site rotates to the fastest server that works before going direct`() {
        val env = Fake(refused, ok, listOf(ServerOutcome(serverA, ok.copy(millis = 900)), ServerOutcome(serverB, ok.copy(millis = 300))))
        assertEquals(CheckResult.CHANGED, check(env))
        assertEquals(SiteTarget.SERVER to "b", env.routes.single().let { it.target to it.serverGuid })
    }

    @Test
    fun `direct is the last resort for a foreign site and can be forbidden`() {
        val servers = listOf(ServerOutcome(serverA, refused), ServerOutcome(serverB, dead))
        val allowed = Fake(refused, ok, servers)
        assertEquals(CheckResult.CHANGED, check(allowed))
        assertEquals(SiteTarget.DIRECT, allowed.routes.single().target)
        val forbidden = Fake(refused, ok, servers, allow = false)
        assertEquals(CheckResult.NOTHING_WORKS, check(forbidden))
        assertTrue(forbidden.routes.isEmpty())
    }

    @Test
    fun `a direct site that fails moves to the server`() {
        val env = Fake(ok, dead)
        assertEquals(CheckResult.CHANGED, check(env, "shop.ir", direct = true))
        assertEquals(SiteTarget.PROXY, env.routes.single().target)
    }

    @Test
    fun `an outage teaches nothing`() {
        assertEquals(CheckResult.NETWORK_DOWN, check(Fake(dead, ok, proxyUp = false)))
        assertEquals(CheckResult.NETWORK_DOWN, check(Fake(ok, dead, directUp = false), direct = true))
    }

    @Test
    fun `a manual choice is never overruled`() {
        val env = Fake(refused, ok, iran = true, routes = listOf(SiteRoute("site.com", SiteTarget.PROXY, auto = false)))
        assertEquals(CheckResult.SKIPPED, check(env, "www.site.com"))
        assertEquals(SiteTarget.PROXY, env.routes.single().target)
    }

    @Test
    fun `status codes`() {
        for (code in listOf(200, 204, 301, 400, 401, 404, 405)) assertTrue(ProbeOutcome(code).works, "$code")
        for (code in listOf(403, 429, 451, 500, 502, 503, 522)) assertTrue(!ProbeOutcome(code).works, "$code")
    }

    @Test
    fun `host names come out of links and shared text`() {
        assertEquals("example.com", SiteRoutes.hostOf("https://Example.com/a?b=c"))
        assertEquals("news.example.com", SiteRoutes.hostOf("Look at this: https://news.example.com/x\nnice"))
        assertEquals("example.ir", SiteRoutes.hostOf(" example.ir "))
        assertEquals("example.com", SiteRoutes.hostOf("example.com:8443/path"))
        assertEquals("xn--mgba3a4f16a.ir", SiteRoutes.hostOf("http://ایران.ir"))
        for (bad in listOf(null, "", "hello", "1.2.3.4", "not a site", "http://")) assertNull(SiteRoutes.hostOf(bad), "$bad")
    }

    @Test
    fun `rules group sites by target and match tcp only`() {
        val routes = listOf(
            SiteRoute("a.com", SiteTarget.DIRECT), SiteRoute("www.b.com", SiteTarget.DIRECT, auto = false),
            SiteRoute("c.com", SiteTarget.SERVER, "g1", "S1"), SiteRoute("d.com", SiteTarget.PROXY),
        )
        val rules = SiteRoutes.toRules(routes)
        assertEquals(listOf("full:a.com", "domain:b.com"), rules.first { it.outboundTag == "direct" }.domain)
        assertEquals(setOf("direct", "proxy", "guid:g1"), rules.map { it.outboundTag }.toSet())
        assertTrue(rules.all { it.network == "tcp" })
        assertEquals("www.b.com", SiteRoutes.find(routes, "api.b.com")?.host)
        assertNull(SiteRoutes.find(routes, "api.a.com"))
        assertNull(SiteRoutes.find(routes, "xb.com"))
    }

    @Test
    fun `the store survives damage and keeps manual entries when full`() {
        val manual = SiteRoute("keep.me", SiteTarget.DIRECT, auto = false, updatedAt = 0)
        var routes = listOf(manual)
        repeat(600) { routes = SiteRoutes.put(routes, SiteRoute("h$it.com", SiteTarget.DIRECT, updatedAt = it + 1L)) }
        assertEquals(500, routes.size)
        assertTrue(manual in routes)
        assertEquals("h599.com", routes.first().host)
        assertEquals(routes, SiteRoutes.read(SiteRoutes.write(routes)))
        for (bad in listOf(null, "", "{", "[1]", "[{\"host\":\"a\"}]")) assertTrue(SiteRoutes.read(bad).isEmpty())
    }

    private class Servers(var current: Long, val others: Map<ServerRef, Long>, var network: Boolean = true) : FailoverEnvironment {
        val switched = ArrayList<ServerRef>()
        val down = ArrayList<Boolean>()
        var measured = 0
        override suspend fun measureCurrent() = current
        override suspend fun candidates() = others.keys.toList()
        override suspend fun measure(server: ServerRef) = others.getValue(server).also { measured++ }
        override suspend fun switchTo(server: ServerRef): Boolean { switched.add(server); current = others.getValue(server); return true }
        override fun hasNetwork() = network
        override fun onAllServersDown(down: Boolean) { this.down.add(down) }
    }

    private fun failover(env: Servers) = ServerFailover(env, retryDelayMs = 0, parallel = 2)

    @Test
    fun `a healthy server is kept even when another is faster`() = runBlocking {
        val env = Servers(900, mapOf(serverA to 10))
        assertEquals(ServerFailover.Result.HEALTHY, failover(env).checkOnce())
        assertEquals(0, env.measured)
    }

    @Test
    fun `a dead server is replaced by the fastest of the first working batch`() = runBlocking {
        val c = ServerRef("c", "C")
        val env = Servers(-1, linkedMapOf(serverA to 400, serverB to 200, c to 1))
        assertEquals(ServerFailover.Result.SWITCHED, failover(env).checkOnce())
        assertEquals(listOf(serverB), env.switched)
        assertEquals(2, env.measured)
    }

    @Test
    fun `an outage is reported once and so is the recovery`() = runBlocking {
        val env = Servers(-1, mapOf(serverA to -1L))
        val failover = failover(env)
        repeat(3) { assertEquals(ServerFailover.Result.ALL_DOWN, failover.checkOnce()) }
        env.current = 50
        failover.checkOnce()
        assertEquals(listOf(true, false), env.down)
        env.network = false
        assertEquals(ServerFailover.Result.NO_NETWORK, failover.checkOnce())
    }
}
