package com.metrolist.shared.ui.components.sliders

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import com.metrolist.shared.playback.PendingSeekPosition
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull

@Composable
fun rememberPendingSeekPosition(
    songId: String?,
    durationMs: Long,
    enabled: Boolean,
    position: () -> Long,
    renderedPosition: () -> Long = position,
): MutableState<PendingSeekPosition?> {
    val pending = remember(songId, durationMs, enabled) { mutableStateOf<PendingSeekPosition?>(null) }
    val latestPosition by rememberUpdatedState(position)
    val latestRenderedPosition by rememberUpdatedState(renderedPosition)
    LaunchedEffect(pending, pending.value) {
        val seek = pending.value ?: return@LaunchedEffect
        // Release a rejected seek instead of leaving the slider pinned indefinitely.
        withTimeoutOrNull(5_000L) {
            snapshotFlow { seek.isAcknowledged(latestPosition(), latestRenderedPosition()) }.first { it }
        }
        if (pending.value == seek) pending.value = null
    }
    return pending
}

@Composable
fun <T, R> StateFlow<T>.collectPlaybackDisplayState(
    active: Boolean,
    transform: (T) -> R,
): State<R> =
    key(this, active, transform) {
        produceState(transform(value)) {
            if (active) map(transform).distinctUntilChanged().collect { value = it }
        }
    }

fun progressAtPixel(
    fraction: Float,
    lengthPx: Int,
): Float {
    if (!fraction.isFinite()) return 0f
    val bounded = fraction.coerceIn(0f, 1f)
    if (lengthPx <= 0) return bounded
    return (bounded * lengthPx).roundToInt().toFloat() / lengthPx
}

internal inline fun distanceAtX(
    x: Float,
    length: Float,
    positionX: (Float) -> Float,
): Float {
    var before = 0f
    var after = length
    repeat(24) {
        val middle = (before + after) / 2f
        if (positionX(middle) < x) before = middle else after = middle
    }
    return after
}

internal fun waveAmplitude(
    containerHeight: Float,
    strokeWidth: Float,
    thumbRadius: Float,
): Float {
    val available = (containerHeight - strokeWidth).coerceAtLeast(0f)
    return if (thumbRadius > 0f) minOf(available, (2f * thumbRadius - strokeWidth).coerceAtLeast(0f)) else available
}
