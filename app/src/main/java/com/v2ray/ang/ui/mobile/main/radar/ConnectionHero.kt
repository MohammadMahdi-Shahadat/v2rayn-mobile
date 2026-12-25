package com.v2ray.ang.ui.mobile.main.radar

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.v2ray.ang.R
import com.v2ray.ang.ui.mobile.compose.LocalDarkTheme

/** Below this height (landscape, split screen) the server list needs the room more. */
private const val MIN_SCREEN_HEIGHT_DP = 560

@Composable
fun ConnectionHero(
    isRunning: Boolean,
    isConnecting: Boolean,
    serverName: String,
    dots: List<RadarDot>,
    live: LiveConnection,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onToggle: () -> Unit,
    onPing: () -> Unit,
    onPickFastest: () -> Unit,
    isTesting: Boolean,
    pingMillis: Long?,
    modifier: Modifier = Modifier,
) {
    if (LocalConfiguration.current.screenHeightDp < MIN_SCREEN_HEIGHT_DP) return
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(tween(350)) + fadeIn(tween(350)),
            exit = shrinkVertically(tween(300)) + fadeOut(tween(200)),
        ) {
            Box {
                HeroContent(isRunning, isConnecting, serverName, dots, live, onToggle)
                Pill(stringResource(R.string.pick_fastest_short), !isTesting, onPickFastest, Modifier.align(Alignment.TopStart))
                if (isRunning) Pill(
                    when {
                        isTesting -> "…"
                        pingMillis == null -> stringResource(R.string.hero_ping)
                        pingMillis < 0 -> "×"
                        else -> "$pingMillis ms"
                    },
                    !isTesting, onPing, Modifier.align(Alignment.TopEnd),
                )
            }
        }
        val turn by animateFloatAsState(if (expanded) 180f else 0f, tween(300), label = "turn")
        Box(
            Modifier
                .fillMaxWidth()
                .clickable(onClickLabel = stringResource(if (expanded) R.string.hero_collapse else R.string.hero_expand)) { onExpandedChange(!expanded) }
                .padding(vertical = 2.dp),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(R.drawable.ic_expand_more_24dp),
                contentDescription = stringResource(if (expanded) R.string.hero_collapse else R.string.hero_expand),
                tint = MaterialTheme.colorScheme.outline,
                modifier = Modifier.rotate(turn),
            )
        }
    }
}

@Composable
private fun Pill(text: String, enabled: Boolean, onClick: () -> Unit, modifier: Modifier) {
    Surface(
        onClick = onClick, enabled = enabled, shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.75f),
        modifier = modifier.padding(horizontal = 14.dp, vertical = 6.dp),
    ) {
        AnimatedContent(text, label = "pill") { shown ->
            Text(shown, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
        }
    }
}

@Composable
private fun HeroContent(
    isRunning: Boolean,
    isConnecting: Boolean,
    serverName: String,
    dots: List<RadarDot>,
    live: LiveConnection,
    onToggle: () -> Unit,
) {
    val phase = when {
        isConnecting -> RadarPhase.CONNECTING
        live.problem.isNotEmpty() -> RadarPhase.PROBLEM
        isRunning -> RadarPhase.ON
        else -> RadarPhase.OFF
    }
    val sample = live.latest
    val activity = if (phase == RadarPhase.ON) RadarMath.activity(sample.down + sample.up) else 0f
    val reducedMotion = rememberReducedMotion()
    val clock = rememberRadarClock(beamSpeed(phase), calm = phase == RadarPhase.OFF || phase == RadarPhase.ON, reducedMotion = reducedMotion)
    val flowColor by animateColorAsState(if (phase == RadarPhase.PROBLEM) radarRed else radarGreen, tween(500), label = "flow")
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        RadarView(
            phase = phase,
            dots = dots,
            activity = activity,
            clock = clock,
            reducedMotion = reducedMotion,
            darkTheme = LocalDarkTheme.current,
            actionLabel = stringResource(if (isRunning) R.string.acc_stop else R.string.acc_start),
            onClick = onToggle,
            modifier = Modifier.fillMaxWidth().height(224.dp),
        )
        HeadLine(phase, serverName, live)
        FlowPath(isRunning, sample, clock, flowColor, Modifier.padding(top = 4.dp))
        FlowLegend(isRunning, sample, flowColor)
        SpeedWave(live, isRunning, clock, flowColor, reducedMotion, Modifier.height(38.dp).padding(top = 4.dp))
    }
}

private data class HeadLineText(val text: String, val color: Color)

/** State and server name. Problems and news of the smart features replace it for a while. */
@Composable
private fun HeadLine(phase: RadarPhase, serverName: String, live: LiveConnection) {
    val notice = live.notice
    val line = when {
        phase == RadarPhase.PROBLEM -> HeadLineText(live.problem, radarRed)
        notice is LiveNotice.ServerSwitched -> HeadLineText(stringResource(R.string.hero_switched, notice.serverName), radarOrange)
        notice is LiveNotice.SiteRouteLearned -> HeadLineText(stringResource(R.string.hero_site_learned, notice.host), radarBlue)
        phase == RadarPhase.CONNECTING -> HeadLineText(stringResource(R.string.hero_connecting), radarOrange)
        serverName.isBlank() -> HeadLineText(stringResource(R.string.hero_no_server), MaterialTheme.colorScheme.onSurfaceVariant)
        else -> HeadLineText(serverName, MaterialTheme.colorScheme.onSurface)
    }
    val highlighted = phase == RadarPhase.PROBLEM || notice != null
    Surface(
        color = if (highlighted) line.color.copy(alpha = 0.14f) else Color.Transparent,
        shape = RoundedCornerShape(50),
    ) {
        AnimatedContent(
            targetState = line,
            transitionSpec = {
                (slideInVertically(tween(320)) { it } + fadeIn(tween(320))) togetherWith (slideOutVertically(tween(240)) { -it } + fadeOut(tween(200)))
            },
            label = "headline",
        ) { shown ->
            Text(
                shown.text,
                color = shown.color,
                style = MaterialTheme.typography.titleSmall,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
            )
        }
    }
}
