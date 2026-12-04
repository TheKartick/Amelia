package com.metrolist.shared.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.basicMarquee
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal actual fun ModalSheetDialog(
    onDismissRequest: suspend () -> Unit,
    properties: ModalBottomSheetProperties,
    contentColor: Color,
    content: @Composable (backProgress: Float) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val onDismiss = rememberUpdatedState(onDismissRequest)
    Dialog(
        onDismissRequest = { scope.launch { onDismiss.value() } },
        properties =
            DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
                securePolicy = properties.securePolicy,
                dismissOnBackPress = properties.shouldDismissOnBackPress,
                dismissOnClickOutside = properties.shouldDismissOnClickOutside,
            ),
    ) {
        val progress by rememberSheetBackProgress(
            enabled = properties.shouldDismissOnBackPress,
            onBack = { onDismiss.value() },
        )
        val view = LocalView.current
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            window.setDimAmount(0f)
            window.setWindowAnimations(0)
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = contentColor.luminance() < 0.5f
                isAppearanceLightNavigationBars = contentColor.luminance() < 0.5f
            }
        }
        content(progress)
    }
}

actual fun Modifier.playbackMarquee(
    iterations: Int,
    initialDelayMillis: Int,
    velocity: Dp,
): Modifier = basicMarquee(iterations = iterations, initialDelayMillis = initialDelayMillis, velocity = velocity)

internal actual suspend fun Animatable<Float, AnimationVector1D>.animateMarquee(
    distance: Int,
    durationMillis: Int,
) {
    animateTo(distance.toFloat(), tween(durationMillis, easing = LinearEasing))
}
