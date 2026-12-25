package com.v2ray.ang.ui.mobile.main.radar

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

enum class RadarPhase { OFF, CONNECTING, ON, PROBLEM }

/** Colours of the radar for one theme. They follow the state of the connection. */
internal data class RadarColors(val accent: Color, val grid: Color, val idleDot: Color)

internal val radarGreen = Color(0xFF19C98A)
internal val radarOrange = Color(0xFFF97910)
internal val radarRed = Color(0xFFFF3D71)
internal val radarBlue = Color(0xFF3D9BFF)

internal fun beamSpeed(phase: RadarPhase): Float = when (phase) {
    RadarPhase.OFF -> 24f
    RadarPhase.CONNECTING -> 300f
    RadarPhase.ON -> 60f
    RadarPhase.PROBLEM -> 150f
}

/**
 * The servers as dots around the connect button. The beam searches while connecting; once
 * connected, waves leave the centre and a line marks the server in use.
 */
@Composable
internal fun RadarView(
    phase: RadarPhase,
    dots: List<RadarDot>,
    activity: Float,
    clock: RadarClock,
    reducedMotion: Boolean,
    darkTheme: Boolean,
    actionLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent by animateColorAsState(
        when (phase) {
            RadarPhase.OFF -> if (darkTheme) Color(0xFF8A93A6) else Color(0xFF7A8396)
            RadarPhase.CONNECTING -> radarOrange
            RadarPhase.ON -> radarGreen
            RadarPhase.PROBLEM -> radarRed
        }, tween(600), label = "accent"
    )
    val on by animateFloatAsState(if (phase == RadarPhase.ON) 1f else 0f, tween(700), label = "on")
    val busy by animateFloatAsState(if (phase == RadarPhase.CONNECTING) 1f else 0f, tween(300), label = "busy")
    val flow by animateFloatAsState(activity, tween(900), label = "flow")
    val colors = RadarColors(
        accent = accent,
        grid = if (darkTheme) Color.White.copy(alpha = 0.10f) else Color.Black.copy(alpha = 0.09f),
        idleDot = if (darkTheme) Color(0xFFB7BECB) else Color(0xFF8B93A3),
    )

    // A ring that runs outwards once, at the moment the connection stands.
    val shock = remember { Animatable(1f) }
    val haptic = LocalHapticFeedback.current
    var lastPhase by remember { mutableStateOf(phase) }
    LaunchedEffect(phase) {
        val before = lastPhase
        lastPhase = phase
        if (before == phase) return@LaunchedEffect
        when (phase) {
            RadarPhase.ON -> haptic.performHapticFeedback(HapticFeedbackType.Confirm)
            RadarPhase.PROBLEM -> haptic.performHapticFeedback(HapticFeedbackType.Reject)
            else -> Unit
        }
        if (phase == RadarPhase.ON && !reducedMotion) {
            shock.snapTo(0f)
            shock.animateTo(1f, tween(1100, easing = FastOutSlowInEasing))
        }
    }

    // The pointer turns to the new server instead of jumping there.
    val selected = dots.firstOrNull { it.selected }
    val pointerAngle = remember { Animatable(selected?.angle ?: 0f) }
    val pointerDistance = remember { Animatable(selected?.distance ?: 0f) }
    LaunchedEffect(selected?.guid) {
        val target = selected ?: return@LaunchedEffect
        val turn = RadarMath.shortestTurn(pointerAngle.value, target.angle)
        pointerAngle.animateTo(pointerAngle.value + turn, spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessLow))
        pointerAngle.snapTo(target.angle)
    }
    LaunchedEffect(selected?.guid, selected?.distance) {
        selected?.let { pointerDistance.animateTo(it.distance, spring(stiffness = Spring.StiffnessLow)) }
    }

    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press by animateFloatAsState(if (pressed) 0.9f else 1f, spring(dampingRatio = 0.45f), label = "press")

    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val radius = min(size.width, size.height) / 2f - 4.dp.toPx()
            val inner = BUTTON_RADIUS.toPx()
            val time = clock.time
            drawParticles(time, colors.accent, radius, inner, on, flow)
            drawGrid(colors, radius, time)
            drawBeam(colors.accent, radius, clock.beam, 0.22f + 0.33f * on + 0.6f * busy)
            if (on > 0f) drawWaves(colors.accent, inner, radius, time, on * (0.45f + 0.55f * flow))
            if (selected != null) drawPointer(colors.accent, radius, inner, pointerAngle.value, pointerDistance.value, time, on)
            dots.forEach { drawServer(it, colors, radius, clock.beam, time, on) }
            if (shock.value < 1f) drawShock(colors.accent, inner, radius * 1.25f, shock.value)
            drawButton(colors.accent, inner, time, clock.beam, on, busy, press, darkTheme)
        }
        Box(
            Modifier
                .size(BUTTON_RADIUS * 2)
                .clip(CircleShape)
                .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
                .semantics { contentDescription = actionLabel }
        )
    }
}

private val BUTTON_RADIUS = 40.dp
private const val PARTICLES = 34
private const val TURN = (2 * PI).toFloat()

private fun DrawScope.at(angle: Float, distance: Float): Offset {
    val radians = angle * PI.toFloat() / 180f
    return Offset(center.x + cos(radians) * distance, center.y + sin(radians) * distance)
}

/** Dust that drifts outwards, and flies when a lot of data moves. */
private fun DrawScope.drawParticles(time: Float, color: Color, radius: Float, inner: Float, on: Float, flow: Float) {
    val reach = radius * 1.5f
    repeat(PARTICLES) { index ->
        // The number of rounds per hour is whole, so the restart of the clock is not visible.
        val rounds = 180 + (RadarMath.scatter(index, 1) * 180).toInt()
        val progress = (time / 3600f * rounds + RadarMath.scatter(index, 2)) % 1f
        val distance = inner + (reach - inner) * progress
        val angle = RadarMath.scatter(index, 3) * 360f
        val alpha = (1f - progress) * progress * 4f * (0.10f + 0.25f * on + 0.4f * flow)
        val length = (2f + 26f * flow * on).dp.toPx() * progress
        drawLine(
            color.copy(alpha = alpha.coerceIn(0f, 1f)), at(angle, distance), at(angle, distance + length + 1f),
            strokeWidth = (0.8f + RadarMath.scatter(index, 4)).dp.toPx(), cap = StrokeCap.Round,
        )
    }
}

private fun DrawScope.drawGrid(colors: RadarColors, radius: Float, time: Float) {
    drawCircle(
        Brush.radialGradient(listOf(colors.accent.copy(alpha = 0.20f), Color.Transparent), center, radius * 1.1f),
        radius * 1.1f,
    )
    val line = Stroke(1.dp.toPx())
    for (step in 1..3) drawCircle(colors.grid, radius * (0.25f + 0.25f * step), style = line)
    for (angle in 0 until 180 step 45) drawLine(colors.grid, at(angle.toFloat(), radius), at(angle + 180f, radius), 1.dp.toPx())
    // Six degrees per second and a mark every six degrees, like the scale of a compass.
    rotate(time * 3f % 360f) {
        for (mark in 0 until 60) {
            val long = mark % 5 == 0
            drawLine(
                colors.accent.copy(alpha = if (long) 0.55f else 0.22f),
                at(mark * 6f, radius), at(mark * 6f, radius - (if (long) 7 else 4).dp.toPx()), 1.dp.toPx(),
            )
        }
    }
}

private fun DrawScope.drawBeam(color: Color, radius: Float, beam: Float, strength: Float) {
    if (strength <= 0f) return
    rotate(beam) {
        drawCircle(
            Brush.sweepGradient(0f to Color.Transparent, 0.70f to Color.Transparent, 1f to color.copy(alpha = strength.coerceAtMost(0.75f)), center = center),
            radius,
        )
        drawLine(color.copy(alpha = (strength * 1.4f).coerceAtMost(1f)), center, Offset(center.x + radius, center.y), 1.5.dp.toPx())
    }
}

private fun DrawScope.drawWaves(color: Color, inner: Float, radius: Float, time: Float, strength: Float) {
    repeat(3) { index ->
        val progress = (time / 3f + index / 3f) % 1f
        drawCircle(
            color.copy(alpha = (1f - progress) * 0.5f * strength), inner + (radius - inner) * progress,
            style = Stroke((1f + 2f * (1f - progress)).dp.toPx()),
        )
    }
}

private fun DrawScope.drawPointer(color: Color, radius: Float, inner: Float, angle: Float, distance: Float, time: Float, on: Float) {
    val end = radius * distance
    drawLine(color.copy(alpha = 0.18f + 0.35f * on), at(angle, inner), at(angle, end), 1.5.dp.toPx())
    if (on <= 0f) return
    // Data on its way to the server.
    repeat(3) { index ->
        val progress = (time / 1.2f + index / 3f) % 1f
        drawCircle(color.copy(alpha = on * (1f - progress * 0.6f)), 2.2.dp.toPx(), at(angle, inner + (end - inner) * progress))
    }
}

private fun DrawScope.drawServer(dot: RadarDot, colors: RadarColors, radius: Float, beam: Float, time: Float, on: Float) {
    val place = at(dot.angle, radius * dot.distance)
    val glow = RadarMath.glow(beam, dot.angle)
    val color = when (dot.health) {
        DotHealth.UNKNOWN -> colors.idleDot
        DotHealth.FAST -> radarGreen
        DotHealth.OK -> Color(0xFFB7C92E)
        DotHealth.SLOW -> radarOrange
        DotHealth.DEAD -> radarRed.copy(alpha = 0.6f)
    }
    if (glow > 0f) drawCircle(color.copy(alpha = 0.28f * glow), (4f + 7f * glow).dp.toPx(), place)
    drawCircle(color.copy(alpha = color.alpha * (0.5f + 0.5f * glow)), (2.4f + 1.2f * glow).dp.toPx(), place)
    if (dot.selected) {
        val pulse = 0.5f + 0.5f * sin(time * TURN / 2f)
        drawCircle(colors.accent, 4.dp.toPx(), place)
        drawCircle(colors.accent.copy(alpha = 0.35f + 0.4f * on * (1f - pulse)), (7f + 4f * pulse * on).dp.toPx(), place, style = Stroke(1.5.dp.toPx()))
    }
}

private fun DrawScope.drawShock(color: Color, inner: Float, reach: Float, progress: Float) {
    drawCircle(
        color.copy(alpha = (1f - progress) * 0.8f), inner + (reach - inner) * progress,
        style = Stroke((10f * (1f - progress) + 1f).dp.toPx()),
    )
}

private fun DrawScope.drawButton(color: Color, inner: Float, time: Float, turn: Float, on: Float, busy: Float, press: Float, darkTheme: Boolean) {
    val breath = 1f + 0.035f * sin(time * TURN / 4f) * on
    val core = inner * 0.80f
    scale(press * breath, center) {
        drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.45f), Color.Transparent), center, inner * 1.5f), inner * 1.5f)
        drawCircle(if (darkTheme) Color(0xFF15181E) else Color.White, core)
        drawCircle(Brush.linearGradient(listOf(color.copy(alpha = 0.95f), color.copy(alpha = 0.65f)), Offset(center.x, center.y - core), Offset(center.x, center.y + core)), core * 0.90f)
        // The power symbol.
        val sign = core * 0.36f
        val stroke = Stroke(3.dp.toPx(), cap = StrokeCap.Round)
        drawArc(Color.White, -60f, 300f, false, Offset(center.x - sign, center.y - sign), Size(sign * 2, sign * 2), style = stroke)
        drawLine(Color.White, Offset(center.x, center.y - sign * 1.25f), Offset(center.x, center.y - sign * 0.15f), 3.dp.toPx(), StrokeCap.Round)
    }
    // Two arcs run against each other, fast while connecting and slowly afterwards.
    val visible = maxOf(busy, 0.35f + 0.25f * on)
    val outer = inner * 0.98f
    val length = 60f + 70f * busy
    val box = Size(outer * 2, outer * 2)
    val corner = Offset(center.x - outer, center.y - outer)
    val ring = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round)
    drawArc(color.copy(alpha = visible), turn, length, false, corner, box, style = ring)
    drawArc(color.copy(alpha = visible), turn + 180f, length, false, corner, box, style = ring)
    val far = inner * 1.12f
    drawArc(
        color.copy(alpha = visible * 0.6f), -turn, length * 0.7f, false,
        Offset(center.x - far, center.y - far), Size(far * 2, far * 2), style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round),
    )
}
