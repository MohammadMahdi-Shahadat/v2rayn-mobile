package com.v2ray.ang.ui.mobile.main.radar

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import com.v2ray.ang.extension.toSpeedString

/**
 * The two ways out of the phone: the upper lane goes through the server, the lower one uses the
 * phone's own connection. Every dot is moving data, and more traffic means more and faster dots.
 */
@Composable
internal fun FlowPath(connected: Boolean, sample: TrafficSample, clock: RadarClock, proxyColor: Color, modifier: Modifier = Modifier) {
    val proxy by animateFloatAsState(if (connected) RadarMath.activity(sample.proxyDown + sample.proxyUp) else 0f, tween(900), label = "proxy")
    val direct by animateFloatAsState(if (connected) RadarMath.activity(sample.directDown + sample.directUp) else 0f, tween(900), label = "direct")
    val lane = MaterialTheme.colorScheme.outlineVariant
    Box(modifier.fillMaxWidth().height(52.dp)) {
        Canvas(Modifier.fillMaxSize().padding(horizontal = 34.dp)) {
            val mirrored = layoutDirection == LayoutDirection.Rtl
            drawLane(-1f, proxy, clock.time, proxyColor, lane, connected, mirrored)
            drawLane(1f, direct, clock.time, radarBlue, lane, connected, mirrored)
        }
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Node(R.drawable.ic_phone_24dp)
            Node(R.drawable.ic_globe_24dp)
        }
        Icon(
            painterResource(R.drawable.ic_server_24dp), contentDescription = null,
            tint = if (connected) proxyColor else MaterialTheme.colorScheme.outline,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .size(22.dp)
                .background(MaterialTheme.colorScheme.surface, CircleShape)
                .padding(2.dp),
        )
    }
}

@Composable
private fun Node(icon: Int) {
    Icon(painterResource(icon), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(26.dp))
}

/** @param side -1 bends the lane upwards, 1 downwards. */
private fun DrawScope.drawLane(side: Float, activity: Float, time: Float, color: Color, laneColor: Color, connected: Boolean, mirrored: Boolean) {
    val bend = size.height * 0.62f * side
    val middle = size.height / 2f
    fun point(progress: Float): Offset {
        val x = if (mirrored) size.width * (1f - progress) else size.width * progress
        return Offset(x, middle + bend * 2f * progress * (1f - progress))
    }
    val path = Path()
    path.moveTo(point(0f).x, point(0f).y)
    for (step in 1..24) point(step / 24f).let { path.lineTo(it.x, it.y) }
    drawPath(path, laneColor.copy(alpha = if (connected) 0.9f else 0.45f), style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round))
    if (activity <= 0.01f) return
    val dots = 3 + (activity * 9f).toInt()
    // Whole rounds per hour keep the movement smooth when the clock starts again.
    val rounds = if (activity > 0.66f) 3600 else if (activity > 0.33f) 2400 else 1440
    repeat(dots) { index ->
        val progress = (time / 3600f * rounds + index / dots.toFloat()) % 1f
        // Mostly downloads, so every third dot runs from the phone to the site and the rest back.
        val place = point(if (index % 3 == 0) progress else 1f - progress)
        val fade = (progress * (1f - progress) * 6f).coerceAtMost(1f)
        drawCircle(color.copy(alpha = 0.25f * fade), (3.5f + 2f * activity).dp.toPx(), place)
        drawCircle(color.copy(alpha = fade), (1.7f + 1.1f * activity).dp.toPx(), place)
    }
}

/** The last 40 seconds. The curve glides to the left between two samples instead of jumping. */
@Composable
internal fun SpeedWave(live: LiveConnection, connected: Boolean, clock: RadarClock, color: Color, reducedMotion: Boolean, modifier: Modifier = Modifier) {
    val top by animateFloatAsState(RadarMath.chartTop(live.samples), tween(800), label = "top")
    // Read without observation, otherwise this function would run again on every tick of the clock.
    val arrived = remember(live.sampleCount) { Snapshot.withoutReadObservation { clock.time } }
    Canvas(modifier.fillMaxWidth()) {
        val samples = live.samples
        val base = size.height - 1.dp.toPx()
        drawLine(color.copy(alpha = 0.25f), Offset(0f, base), Offset(size.width, base), 1.dp.toPx())
        if (!connected || samples.size < 2) return@Canvas
        val step = size.width / (LiveConnection.MAX_SAMPLES - 3)
        val waited = clock.time - arrived
        val slide = if (reducedMotion) 1f else (if (waited < 0f) 1f else waited).coerceIn(0f, 1f)
        fun line(value: (TrafficSample) -> Long): Path {
            val points = samples.mapIndexed { index, sample ->
                val behind = samples.lastIndex - index
                Offset(size.width - (behind - 1 + slide) * step, base - (value(sample) / top).coerceIn(0f, 1f) * (size.height - 4.dp.toPx()))
            }
            val path = Path()
            path.moveTo(points[0].x, points[0].y)
            // Catmull-Rom: the curve passes every sample without a step between two of them.
            for (index in 1..points.lastIndex) {
                val from = points[index - 1]
                val to = points[index]
                val before = points[(index - 2).coerceAtLeast(0)]
                val after = points[(index + 1).coerceAtMost(points.lastIndex)]
                path.cubicTo(
                    from.x + (to.x - before.x) / 6f, (from.y + (to.y - before.y) / 6f).coerceAtMost(base),
                    to.x - (after.x - from.x) / 6f, (to.y - (after.y - from.y) / 6f).coerceAtMost(base),
                    to.x, to.y,
                )
            }
            return path
        }
        clipRect {
            val down = line { it.down }
            val filled = Path().apply {
                addPath(down)
                lineTo(size.width + step, size.height)
                lineTo(size.width - (samples.lastIndex - 1 + slide) * step, size.height)
                close()
            }
            drawPath(filled, Brush.verticalGradient(listOf(color.copy(alpha = 0.38f), Color.Transparent)))
            drawPath(line { it.up }, radarOrange.copy(alpha = 0.7f), style = Stroke(1.2.dp.toPx(), join = StrokeJoin.Round))
            drawPath(down, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** What the colours of the two lanes mean, with their speed right now. */
@Composable
internal fun FlowLegend(connected: Boolean, sample: TrafficSample, proxyColor: Color, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Legend(proxyColor, stringResource(R.string.hero_lane_server), if (connected) sample.proxyDown else 0L)
        Legend(radarBlue, stringResource(R.string.hero_lane_direct), if (connected) sample.directDown else 0L)
    }
}

@Composable
private fun Legend(color: Color, label: String, speed: Long) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).background(color, CircleShape))
        Spacer(Modifier.width(6.dp))
        Column {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("↓ " + speed.toSpeedString(), style = MaterialTheme.typography.labelMedium)
        }
    }
}
