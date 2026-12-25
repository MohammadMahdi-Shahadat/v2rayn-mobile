package com.v2ray.ang.ui.mobile.main.radar

import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay

/** One clock for every moving part of the hero, read only while drawing, so nothing recomposes. */
@Stable
class RadarClock {
    /** Seconds. Starts again after an hour, which every period of the animations divides. */
    var time by mutableFloatStateOf(0f)
        private set

    /** Direction of the beam in degrees. Integrated, so a speed change never makes it jump. */
    var beam by mutableFloatStateOf(270f)
        private set

    internal fun advance(seconds: Float, beamSpeed: Float) {
        time = (time + seconds) % WRAP_SECONDS
        beam = RadarMath.normalize(beam + seconds * beamSpeed)
    }

    private companion object {
        const val WRAP_SECONDS = 3600f
    }
}

/** True when animations are switched off in the accessibility or developer settings. */
@Composable
fun rememberReducedMotion(): Boolean {
    val resolver = LocalContext.current.contentResolver
    return remember(resolver) { Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
}

/**
 * Runs while it is part of a visible screen. Compose stops the frame clock when the screen is off
 * or the app is in the background, so nothing is drawn there.
 *
 * @param calm draws about 30 instead of 60 or 120 frames per second, to save battery.
 */
@Composable
fun rememberRadarClock(beamSpeed: Float, calm: Boolean, reducedMotion: Boolean): RadarClock {
    val clock = remember { RadarClock() }
    val speed by rememberUpdatedState(beamSpeed)
    LaunchedEffect(calm, reducedMotion) {
        if (reducedMotion) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            clock.advance(((now - last) / 1_000_000_000f).coerceIn(0f, 0.1f), speed)
            last = now
            if (calm) delay(CALM_PAUSE_MS)
        }
    }
    return clock
}

private const val CALM_PAUSE_MS = 22L
