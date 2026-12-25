package com.v2ray.ang.ui.radar

import com.v2ray.ang.ui.mobile.main.radar.DotHealth
import com.v2ray.ang.ui.mobile.main.radar.LiveConnection
import com.v2ray.ang.ui.mobile.main.radar.RadarMath
import com.v2ray.ang.ui.mobile.main.radar.TrafficSample
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RadarModelTest {
    private fun servers(count: Int) = (1..count).map { "guid-%03d".format(it) to (it * 20L) }

    @Test
    fun aDotStaysWhereItIsWhenTheListIsSortedOrTested() {
        val servers = servers(12)
        val before = RadarMath.dots(servers, "guid-003").associateBy { it.guid }
        val after = RadarMath.dots(servers.reversed().map { it.first to 0L }, "guid-005").associateBy { it.guid }
        before.forEach { (guid, dot) -> assertEquals(dot.angle, after.getValue(guid).angle) }
        assertEquals(listOf("guid-005"), after.values.filter { it.selected }.map { it.guid })
    }

    @Test
    fun aLongListKeepsTheSelectedServerAndTheFastest() {
        val dots = RadarMath.dots(servers(300), "guid-299")
        assertEquals(RadarMath.MAX_DOTS, dots.size)
        assertTrue(dots.any { it.guid == "guid-299" && it.selected })
        assertTrue(dots.any { it.guid == "guid-001" })
        assertTrue(dots.none { it.guid == "guid-200" })
    }

    @Test
    fun everyDotFitsOnTheRadar() {
        for (delay in listOf(-1L, 0L, 1L, 39L, 40L, 500L, 2000L, 999_999L)) {
            assertTrue(RadarMath.distance(delay) in 0.4f..0.96f, "delay $delay")
        }
        assertEquals(DotHealth.DEAD, RadarMath.health(-1))
        assertEquals(DotHealth.UNKNOWN, RadarMath.health(0))
        assertEquals(DotHealth.FAST, RadarMath.health(120))
        assertEquals(DotHealth.SLOW, RadarMath.health(1500))
    }

    @Test
    fun aDotGlowsRightAfterTheBeamAndNotBefore() {
        assertEquals(1f, RadarMath.glow(90f, 90f))
        assertEquals(0f, RadarMath.glow(89f, 90f))
        assertTrue(RadarMath.glow(120f, 90f) in 0.5f..0.99f)
        assertTrue(RadarMath.glow(5f, 355f) > 0.8f)
    }

    @Test
    fun thePointerTakesTheShortWay() {
        assertEquals(20f, RadarMath.shortestTurn(350f, 10f))
        assertEquals(-20f, RadarMath.shortestTurn(10f, 350f))
        assertEquals(180f, RadarMath.shortestTurn(0f, 180f))
    }

    @Test
    fun activityAndBarsStayInRange() {
        assertEquals(0f, RadarMath.activity(0))
        assertEquals(1f, RadarMath.activity(Long.MAX_VALUE / 4))
        assertTrue(RadarMath.activity(100_000) < RadarMath.activity(1_000_000))
        assertEquals(listOf(0, 0, 4, 3, 2, 1), listOf(-1L, 0L, 100L, 400L, 800L, 3000L).map { RadarMath.bars(it) })
        repeat(200) { assertTrue(RadarMath.scatter(it, 3) in 0f..1f) }
    }

    @Test
    fun samplesAreCheckedAndLimited() {
        assertNull(TrafficSample.from(null))
        assertNull(TrafficSample.from(longArrayOf(1, 2)))
        assertEquals(TrafficSample(0, 5, 1, 2), TrafficSample.from(longArrayOf(-3, 5, 1, 2)))
        var live = LiveConnection()
        repeat(100) { live = live.plus(TrafficSample(proxyDown = it.toLong())) }
        assertEquals(LiveConnection.MAX_SAMPLES, live.samples.size)
        assertEquals(100L, live.sampleCount)
        assertEquals(99L, live.latest.down)
        assertTrue(live.disconnected().samples.isEmpty())
    }
}
