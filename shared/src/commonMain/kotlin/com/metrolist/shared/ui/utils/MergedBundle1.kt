package com.metrolist.shared.ui.utils

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.gestures.FlingBehavior
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import coil3.Image
import coil3.request.ImageRequest
import com.metrolist.shared.BuildConfig
import com.metrolist.shared.discord.DiscordTokenStore
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.diagnostics_disabled
import com.metrolist.shared.generated.resources.diagnostics_enabled
import com.metrolist.shared.generated.resources.diagnostics_logged_in
import com.metrolist.shared.generated.resources.diagnostics_logged_out
import com.metrolist.shared.generated.resources.diagnostics_no_override
import com.metrolist.shared.generated.resources.diagnostics_not_set_up
import com.metrolist.shared.generated.resources.diagnostics_override
import com.metrolist.shared.generated.resources.diagnostics_report
import com.metrolist.shared.generated.resources.diagnostics_session_expired
import com.metrolist.shared.generated.resources.diagnostics_signed_in
import com.metrolist.shared.generated.resources.diagnostics_unavailable
import com.metrolist.shared.generated.resources.file_size_unit_byte
import com.metrolist.shared.generated.resources.file_size_unit_gigabyte
import com.metrolist.shared.generated.resources.file_size_unit_kilobyte
import com.metrolist.shared.generated.resources.file_size_unit_megabyte
import com.metrolist.shared.generated.resources.file_size_unit_terabyte
import com.metrolist.shared.scrobble.ScrobbleProvider
import com.metrolist.shared.scrobble.ScrobbleSessions
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.utils.FileSizeUnits
import com.metrolist.shared.utils.formatFileSize
import kotlin.math.absoluteValue
import kotlin.math.sign
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

internal data class DiagnosticDeviceInfo(
    val platform: String,
    val version: String,
    val device: String,
    val crashes: Int?,
)

internal expect suspend fun diagnosticDeviceInfo(): DiagnosticDeviceInfo

@Composable
internal fun rememberCopyAppDiagnostics(isSignedIn: Boolean): () -> Unit {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    return {
        scope.launch {
            val settings = Settings.shared
            val account = getString(if (isSignedIn) Res.string.diagnostics_logged_in else Res.string.diagnostics_logged_out)
            val discord =
                getString(
                    if (DiscordTokenStore.retrieve().isNullOrBlank()) {
                        Res.string.diagnostics_not_set_up
                    } else {
                        Res.string.diagnostics_signed_in
                    },
                )
            val lastFm =
                getString(
                    when {
                        ScrobbleSessions.current(ScrobbleProvider.LAST_FM) == null -> Res.string.diagnostics_not_set_up
                        settings.lastFmSessionExpired -> Res.string.diagnostics_session_expired
                        else -> Res.string.diagnostics_signed_in
                    },
                )
            val devtools = getString(if (settings.devtoolsUnlocked) Res.string.diagnostics_enabled else Res.string.diagnostics_disabled)
            val override =
                if (settings.devtoolsPlaybackClient == "AUTO") {
                    getString(Res.string.diagnostics_no_override)
                } else {
                    getString(Res.string.diagnostics_override, settings.devtoolsPlaybackClient)
                }
            val device = withContext(Dispatchers.IO) { diagnosticDeviceInfo() }
            clipboard.setText(
                getString(
                    Res.string.diagnostics_report,
                    BuildConfig.APP_VERSION,
                    device.platform,
                    device.version,
                    device.device,
                    account,
                    discord,
                    lastFm,
                    device.crashes?.toString() ?: getString(Res.string.diagnostics_unavailable),
                    devtools,
                    override,
                ),
            )
        }
    }
}

expect fun Modifier.artworkBlur(
    radius: Dp,
    backgroundColor: Color,
): Modifier

internal expect val renderEffectBlurSupported: Boolean

fun supportsNativeBlur(): Boolean = renderEffectBlurSupported

fun Modifier.nativeBlurCompat(
    radiusPx: Float,
    offscreen: Boolean = false,
    enabled: Boolean = true,
): Modifier =
    if (enabled && supportsNativeBlur() && radiusPx > 0f) {
        graphicsLayer {
            renderEffect = BlurEffect(radiusPx, radiusPx, TileMode.Clamp)
            if (offscreen) {
                compositingStrategy = CompositingStrategy.Offscreen
            }
        }
    } else {
        this
    }

internal const val PROGRESSIVE_BLUR_H_SKSL = """
uniform shader content;
uniform float blurRadius;
uniform float4 crop;
uniform float startY;
uniform float endY;

float getIntensity(float y) {
    float fraction = clamp((y - startY) / max(endY - startY, 1.0), 0.0, 1.0);
    return fraction * fraction * (3.0 - 2.0 * fraction);
}

float4 blurH(float2 coord, float radius) {
    if (radius <= 0.001) {
        return content.eval(coord);
    }

    float4 result = content.eval(coord);
    float stepDist = radius / 10.0;

    for (float k = 1.0; k <= 10.0; k += 1.0) {
        float weight = exp(-k * k * 0.03462604);
        float2 offset = float2(k * stepDist, 0.0);
        float2 coord1 = clamp(coord - offset, crop.xy, crop.zw);
        float2 coord2 = clamp(coord + offset, crop.xy, crop.zw);
        result += (content.eval(coord1) + content.eval(coord2)) * weight;
    }

    return result / 9.47198;
}

half4 main(float2 coord) {
    float radius = blurRadius * getIntensity(coord.y);
    return half4(blurH(coord, radius));
}
"""

internal const val PROGRESSIVE_BLUR_V_SKSL = """
uniform shader content;
uniform float blurRadius;
uniform float4 crop;
uniform float startY;
uniform float endY;

float getIntensity(float y) {
    float fraction = clamp((y - startY) / max(endY - startY, 1.0), 0.0, 1.0);
    return fraction * fraction * (3.0 - 2.0 * fraction);
}

float4 blurV(float2 coord, float radius) {
    if (radius <= 0.001) {
        return content.eval(coord);
    }

    float4 result = content.eval(coord);
    float stepDist = radius / 10.0;

    for (float k = 1.0; k <= 10.0; k += 1.0) {
        float weight = exp(-k * k * 0.03462604);
        float2 offset = float2(0.0, k * stepDist);
        float2 coord1 = clamp(coord - offset, crop.xy, crop.zw);
        float2 coord2 = clamp(coord + offset, crop.xy, crop.zw);
        result += (content.eval(coord1) + content.eval(coord2)) * weight;
    }

    return result / 9.47198;
}

half4 main(float2 coord) {
    float radius = blurRadius * getIntensity(coord.y);
    return half4(blurV(coord, radius));
}
"""

internal const val PROGRESSIVE_BLUR_HORIZONTAL_H_SKSL = """
uniform shader content;
uniform float blurRadius;
uniform float4 crop;
uniform float leftStartX;
uniform float leftEndX;
uniform float rightStartX;
uniform float rightEndX;

float getIntensity(float x) {
    float left = 0.0;
    if (leftEndX > leftStartX) {
        float f = clamp((leftEndX - x) / max(leftEndX - leftStartX, 1.0), 0.0, 1.0);
        left = f * f * (3.0 - 2.0 * f);
    }
    float right = 0.0;
    if (rightEndX > rightStartX) {
        float f = clamp((x - rightStartX) / max(rightEndX - rightStartX, 1.0), 0.0, 1.0);
        right = f * f * (3.0 - 2.0 * f);
    }
    return max(left, right);
}

float4 blurH(float2 coord, float radius) {
    if (radius <= 0.001) {
        return content.eval(coord);
    }

    float4 result = content.eval(coord);
    float stepDist = radius / 10.0;

    for (float k = 1.0; k <= 10.0; k += 1.0) {
        float weight = exp(-k * k * 0.03462604);
        float2 offset = float2(k * stepDist, 0.0);
        float2 coord1 = clamp(coord - offset, crop.xy, crop.zw);
        float2 coord2 = clamp(coord + offset, crop.xy, crop.zw);
        result += (content.eval(coord1) + content.eval(coord2)) * weight;
    }

    return result / 9.47198;
}

half4 main(float2 coord) {
    float radius = blurRadius * getIntensity(coord.x);
    return half4(blurH(coord, radius));
}
"""

internal const val PROGRESSIVE_BLUR_HORIZONTAL_V_SKSL = """
uniform shader content;
uniform float blurRadius;
uniform float4 crop;
uniform float leftStartX;
uniform float leftEndX;
uniform float rightStartX;
uniform float rightEndX;

float getIntensity(float x) {
    float left = 0.0;
    if (leftEndX > leftStartX) {
        float f = clamp((leftEndX - x) / max(leftEndX - leftStartX, 1.0), 0.0, 1.0);
        left = f * f * (3.0 - 2.0 * f);
    }
    float right = 0.0;
    if (rightEndX > rightStartX) {
        float f = clamp((x - rightStartX) / max(rightEndX - rightStartX, 1.0), 0.0, 1.0);
        right = f * f * (3.0 - 2.0 * f);
    }
    return max(left, right);
}

float4 blurV(float2 coord, float radius) {
    if (radius <= 0.001) {
        return content.eval(coord);
    }

    float4 result = content.eval(coord);
    float stepDist = radius / 10.0;

    for (float k = 1.0; k <= 10.0; k += 1.0) {
        float weight = exp(-k * k * 0.03462604);
        float2 offset = float2(0.0, k * stepDist);
        float2 coord1 = clamp(coord - offset, crop.xy, crop.zw);
        float2 coord2 = clamp(coord + offset, crop.xy, crop.zw);
        result += (content.eval(coord1) + content.eval(coord2)) * weight;
    }

    return result / 9.47198;
}

half4 main(float2 coord) {
    float radius = blurRadius * getIntensity(coord.x);
    return half4(blurV(coord, radius));
}
"""

internal const val PROGRESSIVE_BLUR_VERTICAL_H_SKSL = """
uniform shader content;
uniform float blurRadius;
uniform float4 crop;
uniform float topStartY;
uniform float topEndY;
uniform float bottomStartY;
uniform float bottomEndY;

float getIntensity(float y) {
    float top = 0.0;
    if (topEndY > topStartY) {
        float f = clamp((topEndY - y) / max(topEndY - topStartY, 1.0), 0.0, 1.0);
        top = f * f * (3.0 - 2.0 * f);
    }
    float bottom = 0.0;
    if (bottomEndY > bottomStartY) {
        float f = clamp((y - bottomStartY) / max(bottomEndY - bottomStartY, 1.0), 0.0, 1.0);
        bottom = f * f * (3.0 - 2.0 * f);
    }
    return max(top, bottom);
}

float4 blurH(float2 coord, float radius) {
    if (radius <= 0.001) {
        return content.eval(coord);
    }

    float4 result = content.eval(coord);
    float stepDist = radius / 10.0;

    for (float k = 1.0; k <= 10.0; k += 1.0) {
        float weight = exp(-k * k * 0.03462604);
        float2 offset = float2(k * stepDist, 0.0);
        float2 coord1 = clamp(coord - offset, crop.xy, crop.zw);
        float2 coord2 = clamp(coord + offset, crop.xy, crop.zw);
        result += (content.eval(coord1) + content.eval(coord2)) * weight;
    }

    return result / 9.47198;
}

half4 main(float2 coord) {
    float radius = blurRadius * getIntensity(coord.y);
    return half4(blurH(coord, radius));
}
"""

internal const val PROGRESSIVE_BLUR_VERTICAL_V_SKSL = """
uniform shader content;
uniform float blurRadius;
uniform float4 crop;
uniform float topStartY;
uniform float topEndY;
uniform float bottomStartY;
uniform float bottomEndY;

float getIntensity(float y) {
    float top = 0.0;
    if (topEndY > topStartY) {
        float f = clamp((topEndY - y) / max(topEndY - topStartY, 1.0), 0.0, 1.0);
        top = f * f * (3.0 - 2.0 * f);
    }
    float bottom = 0.0;
    if (bottomEndY > bottomStartY) {
        float f = clamp((y - bottomStartY) / max(bottomEndY - bottomStartY, 1.0), 0.0, 1.0);
        bottom = f * f * (3.0 - 2.0 * f);
    }
    return max(top, bottom);
}

float4 blurV(float2 coord, float radius) {
    if (radius <= 0.001) {
        return content.eval(coord);
    }

    float4 result = content.eval(coord);
    float stepDist = radius / 10.0;

    for (float k = 1.0; k <= 10.0; k += 1.0) {
        float weight = exp(-k * k * 0.03462604);
        float2 offset = float2(0.0, k * stepDist);
        float2 coord1 = clamp(coord - offset, crop.xy, crop.zw);
        float2 coord2 = clamp(coord + offset, crop.xy, crop.zw);
        result += (content.eval(coord1) + content.eval(coord2)) * weight;
    }

    return result / 9.47198;
}

half4 main(float2 coord) {
    float radius = blurRadius * getIntensity(coord.y);
    return half4(blurV(coord, radius));
}
"""

@Composable
expect fun Modifier.queueVerticalBlur(
    blurHeight: Dp = 95.dp,
    maxRadius: Dp = 20.dp,
    enabled: Boolean = true,
): Modifier

@Composable
expect fun Modifier.artworkHorizontalProgressiveBlur(
    leftStartFraction: Float = 0f,
    leftEndFraction: Float = 0f,
    rightStartFraction: Float = 0.80f,
    rightEndFraction: Float = 1.0f,
    maxRadius: Dp = 36.dp,
    enabled: Boolean = true,
): Modifier

@Composable
expect fun Modifier.artworkVerticalProgressiveBlur(
    topStartFraction: () -> Float = { 0f },
    topEndFraction: () -> Float = { 0f },
    bottomStartFraction: () -> Float = { 0.55f },
    bottomEndFraction: () -> Float = { 0.70f },
    maxRadius: Dp = 56.dp,
    enabled: Boolean = true,
): Modifier

internal expect fun textClipEntry(text: String): ClipEntry

suspend fun Clipboard.setText(text: String) {
    setClipEntry(textClipEntry(text))
}

internal expect fun ImageRequest.Builder.configurePreparedArtwork(): ImageRequest.Builder

expect fun Image.toImageBitmap(): ImageBitmap

internal expect fun ImageBitmap.markPixelsImmutable()

/** Wraps non-premultiplied ARGB pixels in a bitmap so shared code can draw pixel work it computed itself. */
internal expect fun pixelsToImageBitmap(
    pixels: IntArray,
    width: Int,
    height: Int,
): ImageBitmap

@Composable
fun rememberFileSizeFormatter(): (Long) -> String {
    val units =
        FileSizeUnits(
            byte = stringResource(Res.string.file_size_unit_byte),
            kilobyte = stringResource(Res.string.file_size_unit_kilobyte),
            megabyte = stringResource(Res.string.file_size_unit_megabyte),
            gigabyte = stringResource(Res.string.file_size_unit_gigabyte),
            terabyte = stringResource(Res.string.file_size_unit_terabyte),
        )
    return remember(units) { { bytes -> formatFileSize(bytes, units) } }
}

internal class MouseDragSlop(
    private val horizontal: Boolean,
    private val touchSlop: Float,
) {
    private var accumulated = Offset.Zero
    private var dragging = false
    var rejected = false
        private set

    fun delta(movement: Offset): Float? {
        if (rejected) return null
        if (dragging) return if (horizontal) movement.x else movement.y
        accumulated += movement
        val x = accumulated.x.absoluteValue
        val y = accumulated.y.absoluteValue
        if (maxOf(x, y) <= touchSlop) return null
        if (horizontal != (x > y)) {
            rejected = true
            return null
        }
        dragging = true
        val distance = if (horizontal) accumulated.x else accumulated.y
        return distance - distance.sign * touchSlop
    }
}

internal fun Velocity.mouseDragScrollVelocity(
    horizontal: Boolean,
    reverseDirection: Boolean,
): Float {
    val velocity = if (horizontal) x else y
    return if (reverseDirection) velocity else -velocity
}

internal fun Modifier.mouseDragScroll(
    state: ScrollableState,
    horizontal: Boolean,
    flingBehavior: FlingBehavior,
    reverseDirection: Boolean = false,
): Modifier =
    pointerInput(state, horizontal, reverseDirection, flingBehavior) {
        coroutineScope {
            val pointerScope: CoroutineScope = this
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (down.type != PointerType.Mouse || !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture

                val slop = MouseDragSlop(horizontal, viewConfiguration.touchSlop)
                val velocityTracker = VelocityTracker()
                velocityTracker.addPosition(down.uptimeMillis, down.position)
                var deltas: Channel<Float>? = null
                var completed = false
                var releaseVelocity = 0f
                try {
                    while (true) {
                        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed) break
                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                        if (!change.pressed) {
                            releaseVelocity = velocityTracker.calculateVelocity().mouseDragScrollVelocity(horizontal, reverseDirection)
                            completed = true
                            break
                        }
                        val delta = slop.delta(change.positionChange())
                        if (slop.rejected) break
                        if (delta != null) {
                            if (deltas == null) {
                                val scrollDelta = if (reverseDirection) delta else -delta
                                if ((scrollDelta > 0f && !state.canScrollForward) ||
                                    (scrollDelta < 0f && !state.canScrollBackward)
                                ) {
                                    break
                                }
                                val channel = Channel<Float>(Channel.UNLIMITED)
                                deltas = channel
                                pointerScope.launch {
                                    state.scroll(MutatePriority.UserInput) {
                                        for (amount in channel) {
                                            scrollBy(if (reverseDirection) amount else -amount)
                                        }
                                        if (completed) {
                                            with(flingBehavior) { performFling(releaseVelocity) }
                                        }
                                    }
                                }
                            }
                            change.consume()
                            deltas.trySend(delta)
                        } else {
                            awaitPointerEvent(PointerEventPass.Final)
                            if (change.isConsumed) break
                        }
                    }
                } finally {
                    deltas?.close()
                }
            }
        }
    }

data class MouseScrollFactors(
    val horizontal: Float,
    val vertical: Float,
)

val LocalMouseScrollFactors = staticCompositionLocalOf<MouseScrollFactors?> { null }

fun desktopMouseScrollFactors(density: Density): MouseScrollFactors {
    val pixelsPerTick = with(density) { 48.dp.toPx() }
    return MouseScrollFactors(horizontal = pixelsPerTick, vertical = pixelsPerTick)
}

internal fun mouseWheelDelta(
    delta: Offset,
    horizontal: Boolean,
    verticalToHorizontal: Boolean,
    rtl: Boolean,
    factors: MouseScrollFactors,
): Float =
    if (horizontal) {
        val axis =
            if (delta.x != 0f) {
                delta.x
            } else if (verticalToHorizontal) {
                delta.y
            } else {
                0f
            }
        axis * factors.horizontal * if (rtl) -1f else 1f
    } else {
        -delta.y * factors.vertical
    }

@Composable
internal fun Modifier.mouseWheelScroll(
    horizontal: Boolean,
    onScroll: (Float) -> Float,
): Modifier {
    val factors = LocalMouseScrollFactors.current ?: return this
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return pointerInput(horizontal, factors, rtl, onScroll) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent(if (horizontal) PointerEventPass.Initial else PointerEventPass.Main)
                if (event.type != PointerEventType.Scroll || event.changes.any { it.isConsumed }) continue
                val delta = event.changes.fold(Offset.Zero) { sum, change -> sum + change.scrollDelta }
                val amount = mouseWheelDelta(delta, horizontal, event.keyboardModifiers.isShiftPressed, rtl, factors)
                if (amount != 0f && onScroll(amount) != 0f) event.changes.forEach { it.consume() }
            }
        }
    }
}
