package com.v2ray.ang.ui.mobile.main.radar

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp

/** Four bars that grow out of the ground when a test result arrives. */
@Composable
fun SignalBars(delayMillis: Long, modifier: Modifier = Modifier) {
    val bars = RadarMath.bars(delayMillis)
    val color = when (bars) {
        0 -> radarRed
        1, 2 -> radarOrange
        else -> radarGreen
    }
    val empty = MaterialTheme.colorScheme.outlineVariant
    val growth = remember { Animatable(0f) }
    LaunchedEffect(delayMillis) {
        growth.snapTo(0f)
        growth.animateTo(1f, spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow))
    }
    Canvas(modifier.size(18.dp, 12.dp)) {
        val width = size.width / 5.5f
        repeat(4) { index ->
            val full = size.height * (0.35f + 0.65f * index / 3f)
            val height = (full * growth.value).coerceIn(0f, size.height)
            drawRoundRect(
                if (index < bars || bars == 0) color else empty,
                Offset(index * width * 1.5f, size.height - height), Size(width, height), CornerRadius(width / 2f),
            )
        }
    }
}
