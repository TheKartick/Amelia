package com.metrolist.shared.ui.components.images

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.repeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.compose.rememberAsyncImagePainter
import coil3.compose.rememberConstraintsSizeResolver
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Scale
import com.metrolist.shared.ui.player.ShareMiniPlayerArtwork
import com.metrolist.shared.utils.isDesktop
import com.metrolist.shared.utils.rememberCachedArtworkPreview

@Composable
fun AsyncImage(
    url: String?,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    contentScale: ContentScale = ContentScale.Crop,
    alignment: Alignment = Alignment.Center,
    shape: Shape? = null,
    error: Painter? = null,
    previewUrl: String? = null,
    saturation: Float = 1f,
) {
    val context = LocalPlatformContext.current
    val sizeResolver = rememberConstraintsSizeResolver()
    val preview = rememberCachedArtworkPreview(url, previewUrl)
    val decodeScale = if (contentScale == ContentScale.Fit || contentScale == ContentScale.Inside) Scale.FIT else Scale.FILL
    val request =
        remember(url, context, sizeResolver, decodeScale, preview) {
            ImageRequest
                .Builder(context)
                .data(url)
                .placeholderMemoryCacheKey(preview?.first)
                .error(preview?.second?.image)
                .size(sizeResolver)
                .scale(decodeScale)
                .crossfade(true)
                .build()
        }
    val painter = rememberAsyncImagePainter(model = request, contentScale = contentScale)
    val state by painter.state.collectAsState()
    ShareMiniPlayerArtwork(url, (state as? AsyncImagePainter.State.Success)?.result)
    val errorPainter = error.takeIf { state is AsyncImagePainter.State.Error }
    val showImage = state is AsyncImagePainter.State.Success || errorPainter != null

    val saturationFilter =
        remember(saturation) {
            ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(saturation) })
        }

    Box(
        modifier =
            (if (shape != null) modifier.clip(shape) else modifier)
                .then(sizeResolver)
                .then(if (isDesktop) Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh) else Modifier),
    ) {
        if (!url.isNullOrBlank() && !showImage && preview == null) {
            if (previewUrl != null && previewUrl != url) {
                AsyncImage(previewUrl, Modifier.fillMaxSize(), contentScale = contentScale, alignment = alignment, saturation = saturation)
            } else {
                ImageLoadingPlaceholder(
                    modifier = Modifier.fillMaxSize(),
                    animated = state !is AsyncImagePainter.State.Error,
                )
            }
        }
        Image(
            painter = errorPainter ?: painter,
            contentDescription = contentDescription,
            modifier = Modifier.fillMaxSize(),
            contentScale = contentScale,
            alignment = alignment,
            colorFilter = saturationFilter,
        )
    }
}

@Composable
internal fun ImageLoadingPlaceholder(
    modifier: Modifier = Modifier,
    animated: Boolean = true,
) {
    val base = MaterialTheme.colorScheme.surfaceContainerHigh
    if (!animated) {
        Box(modifier = modifier.clearAndSetSemantics { }.background(base))
        return
    }
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val progress = remember { Animatable(-1f) }
    LaunchedEffect(lifecycleState) {
        if (lifecycleState == Lifecycle.State.RESUMED && progress.value < 2f) {
            progress.animateTo(2f, repeatable(3, tween(1_100), RepeatMode.Restart))
        }
    }
    val highlight = MaterialTheme.colorScheme.surfaceVariant
    Box(
        modifier =
            modifier
                .clearAndSetSemantics { }
                .drawWithCache {
                    val brush =
                        Brush.linearGradient(
                            colors = listOf(base, highlight, base),
                            start = Offset.Zero,
                            end = Offset(240f, 240f),
                        )
                    onDrawBehind {
                        val offset = progress.value * 360f
                        translate(left = offset) {
                            drawRect(brush, topLeft = Offset(-offset, 0f), size = size)
                        }
                    }
                },
    )
}
