package com.v2ray.ang.ui.mobile.main.radar

import kotlin.math.abs
import kotlin.math.ln

/** Traffic of the last second, in bytes per second. */
data class TrafficSample(
    val proxyUp: Long = 0L,
    val proxyDown: Long = 0L,
    val directUp: Long = 0L,
    val directDown: Long = 0L,
) {
    val up get() = proxyUp + directUp
    val down get() = proxyDown + directDown

    companion object {
        fun from(values: LongArray?): TrafficSample? =
            if (values == null || values.size < 4) null
            else TrafficSample(values[0].coerceAtLeast(0), values[1].coerceAtLeast(0), values[2].coerceAtLeast(0), values[3].coerceAtLeast(0))
    }
}

/** A short message in the hero, for example after the app moved to another server. */
sealed interface LiveNotice {
    data class ServerSwitched(val serverName: String) : LiveNotice
    data class SiteRouteLearned(val host: String) : LiveNotice
}

data class LiveConnection(
    val samples: List<TrafficSample> = emptyList(),
    /** Grows with every sample, also when two samples are equal. */
    val sampleCount: Long = 0L,
    val problem: String = "",
    val notice: LiveNotice? = null,
) {
    val latest: TrafficSample get() = samples.lastOrNull() ?: TrafficSample()

    fun plus(sample: TrafficSample): LiveConnection =
        copy(samples = (samples + sample).takeLast(MAX_SAMPLES), sampleCount = sampleCount + 1)

    fun disconnected(): LiveConnection = LiveConnection(sampleCount = sampleCount)

    companion object {
        const val MAX_SAMPLES = 40
    }
}

enum class DotHealth { UNKNOWN, FAST, OK, SLOW, DEAD }

/** @property angle degrees, clockwise from three o'clock. @property distance 0 is the centre, 1 the edge. */
data class RadarDot(
    val guid: String,
    val angle: Float,
    val distance: Float,
    val health: DotHealth,
    val selected: Boolean,
)

object RadarMath {
    const val MAX_DOTS = 48
    private const val GOLDEN_ANGLE = 137.50777f
    private const val TRAIL_DEGREES = 110f

    fun health(delayMillis: Long): DotHealth = when {
        delayMillis < 0 -> DotHealth.DEAD
        delayMillis == 0L -> DotHealth.UNKNOWN
        delayMillis <= 300 -> DotHealth.FAST
        delayMillis <= 800 -> DotHealth.OK
        else -> DotHealth.SLOW
    }

    /** Fast servers are close to the centre, servers without an answer sit at the edge. */
    fun distance(delayMillis: Long): Float = when {
        delayMillis < 0 -> 0.95f
        delayMillis == 0L -> 0.74f
        else -> 0.42f + 0.48f * ((delayMillis.coerceIn(40, 2000) - 40) / 1960f)
    }

    /**
     * Places servers on the radar. The place only depends on the server itself and on its rank by
     * id, so a dot does not jump when a test changes the order of the list.
     */
    fun dots(servers: List<Pair<String, Long>>, selectedGuid: String?): List<RadarDot> {
        val visible = if (servers.size <= MAX_DOTS) servers else {
            val selected = servers.filter { it.first == selectedGuid }
            selected + servers.filter { it.first != selectedGuid }
                .sortedBy { if (it.second > 0) it.second else if (it.second == 0L) Long.MAX_VALUE - 1 else Long.MAX_VALUE }
                .take(MAX_DOTS - selected.size)
        }
        return visible.sortedBy { it.first }.mapIndexed { index, (guid, delay) ->
            RadarDot(guid, (index * GOLDEN_ANGLE) % 360f, distance(delay), health(delay), guid == selectedGuid)
        }
    }

    /** 1 at the moment the beam passes a dot, then fading to 0. */
    fun glow(beam: Float, angle: Float): Float {
        val behind = normalize(beam - angle)
        return if (behind >= TRAIL_DEGREES) 0f else 1f - behind / TRAIL_DEGREES
    }

    fun normalize(degrees: Float): Float = ((degrees % 360f) + 360f) % 360f

    /** The shortest way from one direction to another, between -180 and 180. */
    fun shortestTurn(from: Float, to: Float): Float {
        val turn = normalize(to - from)
        return if (turn > 180f) turn - 360f else turn
    }

    /** 0 without traffic, 1 at about 20 MB/s. Logarithmic, because speeds span many sizes. */
    fun activity(bytesPerSecond: Long): Float =
        if (bytesPerSecond <= 0) 0f else (ln(1.0 + bytesPerSecond / 1024.0) / ln(1.0 + 20_480.0)).toFloat().coerceIn(0f, 1f)

    /** Top of the chart. Never below 32 KB/s, so background noise does not look like a download. */
    fun chartTop(samples: List<TrafficSample>): Float =
        (samples.maxOfOrNull { maxOf(it.down, it.up) } ?: 0L).coerceAtLeast(32 * 1024L) * 1.15f

    /** Signal strength between 0 and 4 bars. */
    fun bars(delayMillis: Long): Int = when {
        delayMillis <= 0 -> 0
        delayMillis <= 200 -> 4
        delayMillis <= 450 -> 3
        delayMillis <= 900 -> 2
        else -> 1
    }

    /** A repeatable value between 0 and 1, used to scatter the background particles. */
    fun scatter(index: Int, salt: Int): Float {
        val mixed = (index * 374761393 + salt * 668265263).let { (it xor (it ushr 13)) * 1274126177 }
        return abs((mixed xor (mixed ushr 16)) % 10_000) / 10_000f
    }
}
