package com.nuvio.app.features.streams

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoveToInbox
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.tivio_request_downloading
import nuvio.composeapp.generated.resources.tivio_request_failed
import nuvio.composeapp.generated.resources.tivio_request_not_in_sources
import nuvio.composeapp.generated.resources.tivio_request_retrying
import nuvio.composeapp.generated.resources.tivio_request_sending
import nuvio.composeapp.generated.resources.tivio_request_time_left
import org.jetbrains.compose.resources.stringResource
import kotlin.math.floor
import kotlin.time.Clock

/** The request session of the stream page being shown; null where requests are not offered. */
internal val LocalTivioRequestSession = staticCompositionLocalOf<TivioRequestSession?> { null }

/**
 * A Tivio request entry in the stream list: a button ("Request movie") while the title can be
 * requested, otherwise its live status. Work in progress always moves: a download's progress is
 * carried forward between polls, other running states show a running bar, and a failing connection
 * is said. Shows nothing for entries the page folds into one status.
 */
@Composable
internal fun TivioRequestCard(
    marker: TivioRequestMarker,
    modifier: Modifier = Modifier,
    bottomSpacing: Dp = 0.dp,
) {
    val session = LocalTivioRequestSession.current
    val pageState = if (session != null) {
        session.state.collectAsStateWithLifecycle().value
    } else {
        TivioRequestPageState(markers = listOf(marker))
    }
    val display = if (session != null) {
        pageState.displayFor(marker) ?: return
    } else {
        TivioRequestEntryDisplay(marker.status, tappable = false, busy = false)
    }

    val status = display.status
    val isStatusRow = !display.tappable && !display.busy && status.state != TivioRequestState.REQUESTABLE
    val download = pageState.download?.takeIf { isStatusRow && status.state == TivioRequestState.DOWNLOADING }
    val isWorking = isStatusRow && status.state in WorkingStates
    val showsConnectionProblem = isStatusRow && pageState.connectionProblem && session != null

    // A clock for a download carried forward between polls.
    var nowMs by remember { mutableLongStateOf(currentTimeMs()) }
    var shownProgress by remember(download == null) { mutableDoubleStateOf(download?.progress?.toDouble() ?: 0.0) }
    LaunchedEffect(download) {
        while (download != null) {
            nowMs = currentTimeMs()
            // Never backwards: when the estimate ran ahead of the backend, the bar waits for it.
            shownProgress = maxOf(shownProgress, download.progressAt(nowMs))
            delay(250)
        }
    }

    val accent = TivioAccent
    val shape = RoundedCornerShape(12.dp)
    val isError = status.state == TivioRequestState.ERROR || status.state == TivioRequestState.RATE_LIMITED
    val label = when {
        download != null -> {
            val percent = stringResource(Res.string.tivio_request_downloading, "${floor(shownProgress).toInt()} %")
            val remaining = download.remainingSecondsAt(nowMs)?.let { formatRemaining(it) }
            if (remaining != null) "$percent · ${stringResource(Res.string.tivio_request_time_left, remaining)}" else percent
        }
        else -> status.label.ifBlank { stringResource(Res.string.tivio_request_failed) }
    }
    val subtitle = when {
        display.busy -> stringResource(Res.string.tivio_request_sending)
        status.state == TivioRequestState.REQUESTABLE && display.tappable ->
            stringResource(Res.string.tivio_request_not_in_sources)
        else -> null
    }
    val connectionText = if (showsConnectionProblem) stringResource(Res.string.tivio_request_retrying) else null

    val pulse = if (isWorking) {
        rememberInfiniteTransition(label = "tivioRequestPulse").animateFloat(
            initialValue = 1f,
            targetValue = 0.45f,
            animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
            label = "tivioRequestPulseAlpha",
        ).value
    } else {
        1f
    }

    Column(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 68.dp)
                .clip(shape)
                .background(if (display.tappable) accent.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.05f))
                .border(
                    width = 1.dp,
                    color = if (display.tappable || display.busy) accent.copy(alpha = 0.52f) else Color.White.copy(alpha = 0.08f),
                    shape = shape,
                )
                .clickable(
                    enabled = display.tappable && session != null,
                    role = Role.Button,
                    onClick = { session?.request(marker) },
                )
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(
                        if (isError) MaterialTheme.colorScheme.error.copy(alpha = 0.16f) else accent.copy(alpha = 0.18f),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (display.busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = accent,
                        strokeWidth = 2.dp,
                    )
                } else {
                    Icon(
                        imageVector = status.icon(display.tappable),
                        contentDescription = null,
                        tint = if (isError) MaterialTheme.colorScheme.error else accent,
                        modifier = Modifier
                            .size(20.dp)
                            .alpha(pulse),
                    )
                }
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 20.sp),
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                if (subtitle != null) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 18.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                when {
                    download != null -> {
                        Spacer(modifier = Modifier.height(8.dp))
                        DownloadBar(progressPercent = shownProgress.toFloat(), accent = accent)
                    }
                    isWorking -> {
                        Spacer(modifier = Modifier.height(8.dp))
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp)),
                            color = accent,
                            trackColor = Color.White.copy(alpha = 0.10f),
                            strokeCap = StrokeCap.Round,
                        )
                    }
                }
                if (connectionText != null) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = connectionText,
                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
        if (bottomSpacing > 0.dp) {
            Spacer(modifier = Modifier.height(bottomSpacing))
        }
    }
}

/** A determinate bar that glides to each value, with a light sheen running over the filled part. */
@Composable
private fun DownloadBar(progressPercent: Float, accent: Color) {
    val fraction by animateFloatAsState(
        targetValue = (progressPercent / 100f).coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 300, easing = LinearEasing),
        label = "tivioRequestDownload",
    )
    val sheen by rememberInfiniteTransition(label = "tivioRequestSheen").animateFloat(
        initialValue = -0.3f,
        targetValue = 1.3f,
        animationSpec = infiniteRepeatable(tween(1_600, easing = LinearEasing)),
        label = "tivioRequestSheenOffset",
    )
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(Color.White.copy(alpha = 0.10f)),
    ) {
        val filledWidth = maxWidth * fraction
        Box(
            modifier = Modifier
                .width(filledWidth)
                .fillMaxHeight()
                .clip(RoundedCornerShape(2.dp))
                .background(accent),
        ) {
            val sheenWidth = 48.dp
            Box(
                modifier = Modifier
                    .offset(x = filledWidth * sheen - sheenWidth / 2)
                    .width(sheenWidth)
                    .fillMaxHeight()
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color.Transparent, Color.White.copy(alpha = 0.55f), Color.Transparent),
                        ),
                    ),
            )
        }
    }
}

/** States in which Radarr/Sonarr or the sources are still at work. */
private val WorkingStates = setOf(
    TivioRequestState.REQUESTED,
    TivioRequestState.DOWNLOADING,
    TivioRequestState.IMPORTING,
    TivioRequestState.AVAILABLE_SOON,
    TivioRequestState.AVAILABLE,
)

private fun currentTimeMs(): Long = Clock.System.now().toEpochMilliseconds()

/** "45 s", "12 min", "1 h 5 min": the same in English and German. */
internal fun formatRemaining(seconds: Long): String {
    if (seconds < 60) return "$seconds s"
    val totalMinutes = (seconds + 59) / 60
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return when {
        hours == 0L -> "$minutes min"
        minutes == 0L -> "$hours h"
        else -> "$hours h $minutes min"
    }
}

/** The purple of the Tivio logo. */
private val TivioAccent = Color(0xFF8B7CFF)

private fun TivioRequestStatus.icon(tappable: Boolean): ImageVector =
    when (state) {
        TivioRequestState.REQUESTABLE -> if (tappable) Icons.Rounded.Add else Icons.Rounded.Info
        TivioRequestState.REQUESTED, TivioRequestState.WAITING_RELEASE -> Icons.Rounded.Schedule
        TivioRequestState.DOWNLOADING -> Icons.Rounded.Download
        TivioRequestState.IMPORTING -> Icons.Rounded.MoveToInbox
        TivioRequestState.AVAILABLE_SOON, TivioRequestState.AVAILABLE -> Icons.Rounded.CheckCircle
        TivioRequestState.ERROR -> if (tappable) Icons.Rounded.Refresh else Icons.Rounded.ErrorOutline
        TivioRequestState.RATE_LIMITED -> Icons.Rounded.ErrorOutline
        else -> Icons.Rounded.Info
    }
