package com.metrolist.shared.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.MarqueeDefaults
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DragScope
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.DraggableState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarData
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonShapes
import androidx.compose.material3.carousel.CarouselState
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import coil3.PlatformContext
import coil3.compose.AsyncImagePainter
import coil3.compose.LocalPlatformContext
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import com.metrolist.shared.cast.CastDevice
import com.metrolist.shared.cast.CastError
import com.metrolist.shared.cast.CastProtocol
import com.metrolist.shared.cast.CastState
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.entities.PlaylistEntity
import com.metrolist.shared.deviceconnect.DcSyncState
import com.metrolist.shared.deviceconnect.DeviceConnectManager
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.add_to_queue
import com.metrolist.shared.generated.resources.all
import com.metrolist.shared.generated.resources.bottom_sheet_pane_title
import com.metrolist.shared.generated.resources.cancel
import com.metrolist.shared.generated.resources.cast_connection_failed
import com.metrolist.shared.generated.resources.cast_discovery_failed
import com.metrolist.shared.generated.resources.cast_no_media
import com.metrolist.shared.generated.resources.cast_playback_failed
import com.metrolist.shared.generated.resources.cast_stream_port_unavailable
import com.metrolist.shared.generated.resources.cast_stream_unreachable
import com.metrolist.shared.generated.resources.cast_unsupported_stream
import com.metrolist.shared.generated.resources.choose_cover_image
import com.metrolist.shared.generated.resources.close
import com.metrolist.shared.generated.resources.collapsed
import com.metrolist.shared.generated.resources.dismiss
import com.metrolist.shared.generated.resources.dlna
import com.metrolist.shared.generated.resources.download_filter_in_playlist
import com.metrolist.shared.generated.resources.download_filter_not_in_playlist
import com.metrolist.shared.generated.resources.download_filter_unavailable
import com.metrolist.shared.generated.resources.downloaded
import com.metrolist.shared.generated.resources.edit_playlist_cover
import com.metrolist.shared.generated.resources.edit_playlist_cover_note
import com.metrolist.shared.generated.resources.episode_played
import com.metrolist.shared.generated.resources.expand
import com.metrolist.shared.generated.resources.expanded
import com.metrolist.shared.generated.resources.explicit
import com.metrolist.shared.generated.resources.fcast
import com.metrolist.shared.generated.resources.go_back
import com.metrolist.shared.generated.resources.google_cast
import com.metrolist.shared.generated.resources.library_cover_cached
import com.metrolist.shared.generated.resources.library_cover_downloaded
import com.metrolist.shared.generated.resources.library_cover_episodes_for_later
import com.metrolist.shared.generated.resources.library_cover_liked
import com.metrolist.shared.generated.resources.library_cover_podcasts
import com.metrolist.shared.generated.resources.library_cover_top100
import com.metrolist.shared.generated.resources.library_cover_uploaded
import com.metrolist.shared.generated.resources.liked
import com.metrolist.shared.generated.resources.live
import com.metrolist.shared.generated.resources.logo
import com.metrolist.shared.generated.resources.menu_repeat_all
import com.metrolist.shared.generated.resources.menu_repeat_off
import com.metrolist.shared.generated.resources.menu_repeat_one
import com.metrolist.shared.generated.resources.more_options
import com.metrolist.shared.generated.resources.new_badge
import com.metrolist.shared.generated.resources.next
import com.metrolist.shared.generated.resources.pinned
import com.metrolist.shared.generated.resources.play_next
import com.metrolist.shared.generated.resources.playback_error_track_unavailable
import com.metrolist.shared.generated.resources.playlist
import com.metrolist.shared.generated.resources.playlist_cover_local
import com.metrolist.shared.generated.resources.playlist_cover_local_description
import com.metrolist.shared.generated.resources.playlist_cover_update_failed
import com.metrolist.shared.generated.resources.playlist_cover_youtube
import com.metrolist.shared.generated.resources.previous
import com.metrolist.shared.generated.resources.queue_current_paused
import com.metrolist.shared.generated.resources.queue_current_playing
import com.metrolist.shared.generated.resources.refresh
import com.metrolist.shared.generated.resources.remove_custom_image
import com.metrolist.shared.generated.resources.remove_from_playlist
import com.metrolist.shared.generated.resources.repeat_mode_description
import com.metrolist.shared.generated.resources.retry
import com.metrolist.shared.generated.resources.saved_to_library
import com.metrolist.shared.generated.resources.sonos
import com.metrolist.shared.model.AlbumItem
import com.metrolist.shared.model.BuiltinPlaylist
import com.metrolist.shared.model.PlaylistItem
import com.metrolist.shared.model.RepeatMode
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.YTItem
import com.metrolist.shared.model.canonicalHomeItemId
import com.metrolist.shared.model.isLive
import com.metrolist.shared.playlist.LibraryBookmarkMutations
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.state.EpisodeListeningState
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.state.SongLibraryState
import com.metrolist.shared.state.SongLikeState
import com.metrolist.shared.state.SongMetadataState
import com.metrolist.shared.ui.components.ExpressiveFilterChip
import com.metrolist.shared.ui.components.images.AsyncImage
import com.metrolist.shared.ui.components.lyrics.words.FixedMotionDurationScale
import com.metrolist.shared.ui.components.sliders.rememberWavePhase
import com.metrolist.shared.ui.haptics.HapticEvent
import com.metrolist.shared.ui.haptics.rememberMetrolistHaptics
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.icons.SongStatusIcons
import com.metrolist.shared.ui.menu.ExpressiveSelectionMenu
import com.metrolist.shared.ui.menu.MediaDownloadState
import com.metrolist.shared.ui.menu.SongSelectionMenuSheet
import com.metrolist.shared.ui.menu.songSelectionMenuModel
import com.metrolist.shared.ui.navigation.LocalContentObscured
import com.metrolist.shared.ui.navigation.LocalNavigationContainerState
import com.metrolist.shared.ui.navigation.LocalRootContentActive
import com.metrolist.shared.ui.navigation.NavigationBackHandler
import com.metrolist.shared.ui.navigation.blockInput
import com.metrolist.shared.ui.navigation.navigationPopupSource
import com.metrolist.shared.ui.playback.LocalPlaybackController
import com.metrolist.shared.ui.player.LocalPlayerTrackArtwork
import com.metrolist.shared.ui.player.asStaticShape
import com.metrolist.shared.ui.selection.SelectionTopBar
import com.metrolist.shared.ui.theme.ComponentShapes
import com.metrolist.shared.ui.theme.MdSpacing
import com.metrolist.shared.ui.theme.uiEnhanced
import com.metrolist.shared.ui.tv.tvFocusHighlight
import com.metrolist.shared.ui.utils.carouselScroll
import com.metrolist.shared.ui.utils.configurePreparedArtwork
import com.metrolist.shared.ui.utils.mouseWheelScroll
import com.metrolist.shared.ui.utils.nativeBlurCompat
import com.metrolist.shared.ui.utils.supportsNativeBlur
import com.metrolist.shared.ui.utils.toImageBitmap
import com.metrolist.shared.ui.utils.toLinkSegments
import com.metrolist.shared.utils.isDesktop
import com.metrolist.shared.utils.openUrl
import com.metrolist.shared.viewmodels.DownloadPlaylistFilter
import com.metrolist.shared.viewmodels.supportsDownloadPlaylistFilter
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.saket.swipe.SwipeAction
import me.saket.swipe.SwipeableActionsBox
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

internal class AccountMenuDismissal {
    var visible by mutableStateOf(true)
        private set
    private var action: (() -> Unit)? = null

    fun dismiss(afterDismiss: () -> Unit = {}) {
        if (visible) {
            action = afterDismiss
            visible = false
        }
    }

    fun finish(onDismiss: () -> Unit) {
        val pending = action
        action = null
        onDismiss()
        pending?.invoke()
    }
}

@Composable
internal fun AccountMenuContainer(
    modifier: Modifier,
    shape: Shape,
    color: Color,
    content: @Composable () -> Unit,
) {
    Box(
        modifier
            .popupMotion()
            .shadow(6.dp, shape)
            .background(color, shape)
            .semantics { isTraversalGroup = true }
            .pointerInput(Unit) { detectTapGestures {} },
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColorFor(color), content = content)
    }
}

internal const val ARTWORK_TEXTURE_SIZE = 128
internal const val ARTWORK_TEXTURE_PADDING = 48

// Shared SkSL/AGSL: texture coordinates include the preblurred, transparent layer border.
internal val artworkBackgroundShader =
    """
    uniform shader artwork;
    uniform shader previous;
    uniform float2 viewport;
    uniform float2 ratios;
    uniform float3 cosines;
    uniform float3 sines;
    uniform float crossfade;
    uniform float liquid;
    uniform float4 crop;
    uniform float4 treatment;
    uniform float2 mirror;

    float2 unrotate(float2 p, float c, float s) {
        return float2(c*p.x + s*p.y, -s*p.x + c*p.y);
    }
    half4 over(half4 a, half4 b) { return a + b*(1.0-a.a); }
    half4 sampleArt(float2 uv, float old) {
        float2 p = uv*${ARTWORK_TEXTURE_SIZE}.0 + ${ARTWORK_TEXTURE_PADDING}.0;
        return old > 0.5 ? previous.eval(p) : artwork.eval(p);
    }
    half4 layers(float2 p, float ratio, float old, float alpha) {
        float d = max(viewport.x, viewport.y)*1.3;
        float2 pivot = float2(d*0.5);
        float2 offset = (viewport-float2(d))*0.5;
        float2 dimensions = float2(d*ratio, d);
        float2 a = (unrotate(p-offset-pivot, cosines.x, sines.x)+pivot)/dimensions;
        float2 b = (unrotate(p-offset+viewport*float2(0.95,0.7)-pivot, cosines.y, sines.y)+pivot)/dimensions;
        float2 q = unrotate(p-viewport*0.5, cosines.z, sines.z)+viewport*0.5;
        float2 c = (unrotate(q-offset+viewport*float2(0.5,-0.7)-pivot, cosines.z, sines.z)+pivot)/dimensions;
        // Keep child samples in separate temporaries for Skia's raster runtime.
        half4 first = sampleArt(a,old)*alpha;
        half4 second = sampleArt(b,old)*alpha;
        half4 third = sampleArt(c,old)*alpha;
        return third + (second + first*(1.0-second.a))*(1.0-third.a);
    }
    half4 main(float2 p) {
        if (liquid > 0.5) {
            p = (p-viewport*0.5)/1.3+viewport*0.5;
            half4 color = layers(p, ratios.x, 0.0, crossfade);
            if (crossfade < 1.0) color = over(color, layers(p, ratios.y, 1.0, 1.0-crossfade));
            color = over(half4(0.0,0.0,0.0,128.0/255.0), color);
            return over(half4(13.0/255.0),color);
        }
        // Below the seam the artwork is mirrored. The reflection starts identical to the sharp edge, then blurs more
        // with distance and settles into the bottom edge's muted average colour, so elements seem to leave the frame.
        half4 color;
        if (mirror.x > 0.0 && p.y > mirror.x) {
            float d = (p.y-mirror.x)/viewport.y;
            float spread = viewport.x*0.12*d;
            // The reflection recedes slowly, so only the strip next to the seam is reflected and distant content never bleeds in.
            float2 m = float2(p.x, mirror.x-0.4*(p.y-mirror.x));
            half4 reflection = half4(0.0);
            for (int i = 0; i < 12; i++) {
                float r = sqrt((float(i)+0.5)/12.0)*spread;
                float a = float(i)*2.39996;
                reflection += sampleArt((m+r*float2(cos(a),sin(a))-crop.xy)/crop.zw,0.0)*(1.0/12.0);
            }
            half4 edge = half4(0.0);
            for (int i = 0; i < 5; i++) {
                edge += sampleArt((float2(viewport.x*(0.1+0.2*float(i)),mirror.x)-crop.xy)/crop.zw,0.0)*0.2;
            }
            edge = half4(edge.rgb*0.88, edge.a);
            color = reflection + (edge-reflection)*smoothstep(0.0, 0.3, d);
        } else {
            color = sampleArt((p-crop.xy)/crop.zw,0.0);
        }
        color = over(half4(0.0,0.0,0.0,treatment.x),color);
        float f = p.y/viewport.y;
        if (treatment.y > 0.5) {
            float white = 0.12*max(0.0,1.0-f/0.52);
            float black = 0.42*max(0.0,(f-0.52)/0.48);
            color = over(half4(white,white,white,white),color);
            color = over(half4(0.0,0.0,0.0,black),color);
        }
        if (mirror.x > 0.0) {
            color *= clamp((p.y-mirror.y)/max(1.0,mirror.x-mirror.y),0.0,1.0);
        }
        return color;
    }
    """.trimIndent()

internal fun liquidRotationAngles(timeMs: Long): FloatArray =
    floatArrayOf(
        (-2.0 * PI * (timeMs % 130_000L) / 130_000.0).toFloat(),
        (2.0 * PI * (timeMs % 90_000L) / 90_000.0).toFloat(),
        (2.0 * PI * (timeMs % 70_000L) / 70_000.0).toFloat(),
    )

internal fun artworkBlurBucket(
    radiusPx: Float,
    displayedHeight: Float,
): Int = (ceil(radiusPx * ARTWORK_TEXTURE_SIZE / displayedHeight.coerceAtLeast(1f) / 2f).toInt() * 2).coerceIn(2, 16)

internal fun artworkLegacyBlurRadius(
    radiusPx: Float,
    displayedHeight: Float,
    textureHeight: Int,
): Int = (artworkBlurBucket(radiusPx, displayedHeight) * textureHeight.toFloat() / ARTWORK_TEXTURE_SIZE).toInt().coerceAtLeast(1)

internal data class ArtworkBackdropStyle(
    val blurRadiusPx: Float,
    val scrimAlpha: Float = 0f,
    val lyricsGradient: Boolean = false,
    val verticalBias: Float = 0f,
    val mirrorSeam: Float = 0f,
    val mirrorFadeStart: Float = 0f,
    val pendingScrimAlpha: Float = scrimAlpha,
    val cropOverride: FloatArray? = null,
)

internal fun artworkCrop(
    width: Float,
    height: Float,
    ratio: Float,
    style: ArtworkBackdropStyle,
): FloatArray {
    if (style.cropOverride != null) {
        return style.cropOverride
    }
    val imageHeight = if (style.mirrorSeam > 0f) height * style.mirrorSeam else max(height, width / ratio)
    val imageWidth = imageHeight * ratio
    return floatArrayOf(
        (width - imageWidth) / 2f,
        if (style.mirrorSeam >
            0f
        ) {
            0f
        } else {
            (height - imageHeight) * (1f + style.verticalBias) / 2f
        },
        imageWidth,
        imageHeight,
    )
}

@Composable
internal expect fun PlatformArtworkBackgroundCanvas(
    artwork: ImageBitmap,
    modifier: Modifier,
    style: ArtworkBackdropStyle,
)

@Composable
internal fun BlurredArtworkBackground(
    artwork: ImageBitmap,
    modifier: Modifier = Modifier,
    blurRadiusPx: Float,
    scrimAlpha: Float = 0f,
    lyricsGradient: Boolean = false,
    verticalBias: Float = 0f,
    mirrorSeam: Float = 0f,
    mirrorFadeStart: Float = 0f,
    pendingScrimAlpha: Float = scrimAlpha,
    cropOverride: FloatArray? = null,
) {
    PlatformArtworkBackgroundCanvas(
        artwork,
        modifier,
        ArtworkBackdropStyle(
            blurRadiusPx = blurRadiusPx,
            scrimAlpha = scrimAlpha,
            lyricsGradient = lyricsGradient,
            verticalBias = verticalBias,
            mirrorSeam = mirrorSeam,
            mirrorFadeStart = mirrorFadeStart,
            pendingScrimAlpha = pendingScrimAlpha,
            cropOverride = cropOverride,
        ),
    )
}

// Coil keys ignore size; add a discriminator so this reduced image cannot replace the full-size one.
internal fun artworkBackdropRequest(
    context: PlatformContext,
    url: String?,
): ImageRequest =
    ImageRequest
        .Builder(context)
        .data(url)
        .size(256, 256)
        .memoryCacheKeyExtra("artwork_backdrop", "256")
        .apply { if (!supportsNativeBlur()) configurePreparedArtwork() }
        .build()

@Composable
fun BlurredArtworkBackground(
    url: String?,
    modifier: Modifier = Modifier,
    blurRadiusPx: Float,
    scrimAlpha: Float = 0f,
    lyricsGradient: Boolean = false,
    verticalBias: Float = 0f,
    pendingScrimAlpha: Float = scrimAlpha,
    crossfade: Boolean = false,
) {
    val prepared = LocalPlayerTrackArtwork.current?.takeIf { it.url == url }
    val bitmap =
        if (prepared != null) {
            prepared.bitmap
        } else {
            val context = LocalPlatformContext.current
            val request = remember(url, context) { artworkBackdropRequest(context, url) }
            val painter = key(url) { rememberAsyncImagePainter(request) }
            val state by painter.state.collectAsState()
            remember(state) { (state as? AsyncImagePainter.State.Success)?.result?.image?.toImageBitmap() }
        }
    val content: @Composable (ImageBitmap?, Modifier) -> Unit = { image, imageModifier ->
        image?.let {
            BlurredArtworkBackground(
                it,
                imageModifier,
                blurRadiusPx,
                scrimAlpha,
                lyricsGradient,
                verticalBias,
                pendingScrimAlpha = pendingScrimAlpha,
            )
        }
    }
    if (crossfade) {
        Crossfade(bitmap, modifier, animationSpec = tween(200)) { content(it, Modifier.fillMaxSize()) }
    } else {
        content(bitmap, modifier)
    }
}

@Composable
internal fun LegacyArtworkBackground(
    artwork: ImageBitmap,
    modifier: Modifier,
    style: ArtworkBackdropStyle,
) {
    Canvas(
        modifier
            .fillMaxSize()
            .graphicsLayer { if (style.mirrorSeam > 0f) compositingStrategy = CompositingStrategy.Offscreen }
            .nativeBlurCompat(style.blurRadiusPx, offscreen = style.mirrorSeam > 0f)
            .drawWithContent {
                drawContent()
                drawRect(Color.Black.copy(alpha = style.scrimAlpha))
                if (style.lyricsGradient) {
                    drawRect(
                        Brush.verticalGradient(
                            0f to Color.White.copy(alpha = 0.12f),
                            0.52f to Color.Transparent,
                            1f to Color.Black.copy(alpha = 0.42f),
                        ),
                    )
                }
                if (style.mirrorSeam > 0f) {
                    drawRect(
                        Brush.verticalGradient(style.mirrorFadeStart to Color.Transparent, style.mirrorSeam to Color.Black),
                        blendMode = BlendMode.DstIn,
                    )
                }
            },
    ) {
        val crop = artworkCrop(size.width, size.height, artwork.width.toFloat() / artwork.height, style)

        fun DrawScope.image() {
            drawImage(
                artwork,
                dstOffset = IntOffset(crop[0].toInt(), crop[1].toInt()),
                dstSize = IntSize(crop[2].toInt().coerceAtLeast(1), crop[3].toInt().coerceAtLeast(1)),
            )
        }
        if (style.mirrorSeam > 0f) {
            val seam = size.height * style.mirrorSeam
            clipRect(top = seam) { withTransform({ scale(1f, -1f, Offset(size.width / 2f, seam)) }) { image() } }
        } else {
            image()
        }
    }
}

internal fun blurArtworkPixels(
    pixels: IntArray,
    width: Int,
    height: Int,
    sigma: Int,
    sigmaX: Int = sigma,
) {
    require(width > 0 && height > 0 && pixels.size == width * height)
    if (sigma <= 0) return
    val radius = ((sqrt(4.0 * sigma * sigma + 1.0) - 1.0) / 2.0).roundToInt().coerceAtLeast(1)
    val radiusX = ((sqrt(4.0 * sigmaX * sigmaX + 1.0) - 1.0) / 2.0).roundToInt().coerceAtLeast(1)
    val channels = Array(4) { FloatArray(pixels.size) }
    pixels.forEachIndexed { i, color ->
        val alpha = (color ushr 24).toFloat()
        channels[0][i] = alpha
        channels[1][i] = ((color ushr 16) and 255) * alpha / 255f
        channels[2][i] = ((color ushr 8) and 255) * alpha / 255f
        channels[3][i] = (color and 255) * alpha / 255f
    }
    val scratch = FloatArray(pixels.size)
    val divisor = (radius * 2 + 1).toFloat()
    val divisorX = (radiusX * 2 + 1).toFloat()
    repeat(3) {
        for (channel in channels) {
            for (y in 0 until height) {
                val row = y * width
                var sum = 0f
                for (x in -radiusX..radiusX) sum += channel[row + x.coerceIn(0, width - 1)]
                for (x in 0 until width) {
                    scratch[row + x] = sum / divisorX
                    sum += channel[row + (x + radiusX + 1).coerceAtMost(width - 1)] - channel[row + (x - radiusX).coerceAtLeast(0)]
                }
            }
            for (x in 0 until width) {
                var sum = 0f
                for (y in -radius..radius) sum += scratch[y.coerceIn(0, height - 1) * width + x]
                for (y in 0 until height) {
                    channel[y * width + x] = sum / divisor
                    sum +=
                        scratch[(y + radius + 1).coerceAtMost(height - 1) * width + x] - scratch[(y - radius).coerceAtLeast(0) * width + x]
                }
            }
        }
    }
    for (i in pixels.indices) {
        val alpha = channels[0][i].roundToInt().coerceIn(0, 255)

        fun channel(index: Int): Int = if (alpha == 0) 0 else (channels[index][i] * 255f / channels[0][i]).roundToInt().coerceIn(0, 255)
        pixels[i] = (alpha shl 24) or (channel(1) shl 16) or (channel(2) shl 8) or channel(3)
    }
}

val LocalDownloadedSongIds = compositionLocalOf<Set<String>> { emptySet() }

@Composable
fun ExplicitBadge(modifier: Modifier = Modifier) {
    Icon(
        imageVector = SongStatusIcons.Explicit,
        contentDescription = stringResource(Res.string.explicit),
        tint = Color.Unspecified,
        modifier = modifier.offset(y = 1.dp).size(13.dp),
    )
}

@Composable
fun ItemStatusBadges(
    item: YTItem,
    isDownloaded: Boolean = false,
    showExplicit: Boolean = true,
) {
    val songId = (item as? SongItem)?.id
    val downloaded = isDownloaded || (songId != null && songId in LocalDownloadedSongIds.current)
    when (item) {
        is SongItem -> {
            SongStatusBadges(item, downloaded, showExplicit)
        }

        is AlbumItem -> {
            if (item.isNew || item.isExplicit) {
                Row(
                    modifier = Modifier.padding(end = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (item.isNew) NewBadge()
                    if (item.isExplicit) ExplicitBadge()
                }
            }
        }

        else -> {}
    }
}

@Composable
fun LiveBadge(
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    color: Color = MaterialTheme.colorScheme.error,
) {
    val pulse = rememberDecorativeAnimationPhase(cycleMillis = 800, reverse = true)

    val dotSize = if (compact) 4.5.dp else 6.dp
    val spacing = if (compact) 3.dp else 4.dp
    val fontSize = if (compact) 9.sp else 11.sp

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing),
    ) {
        Box(
            modifier =
                Modifier
                    .size(dotSize)
                    // Reading the alpha while drawing repaints only the dot, without recomposing the badge.
                    .drawBehind { drawCircle(color.copy(alpha = 1f - 0.65f * pulse.value)) },
        )
        Text(
            text = stringResource(Res.string.live),
            style =
                MaterialTheme.typography.labelSmall.copy(
                    fontSize = fontSize,
                    fontWeight = FontWeight.Bold,
                    color = color,
                    letterSpacing = if (compact) 0.3.sp else 0.5.sp,
                ),
        )
    }
}

@Composable
fun NewBadge(modifier: Modifier = Modifier) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape =
            androidx.compose.foundation.shape
                .RoundedCornerShape(2.dp),
        modifier = modifier.height(14.dp),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 4.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                stringResource(Res.string.new_badge),
                style =
                    MaterialTheme.typography.labelSmall.copy(
                        fontSize = 8.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    ),
            )
        }
    }
}

@Composable
fun SongStatusBadges(
    song: SongItem,
    isDownloaded: Boolean = false,
    showExplicit: Boolean = true,
) {
    val isLiked = SongLikeState.isLikedAsState(song.id)
    val isInLibrary = SongMetadataState.isInLibraryAsState(song)
    if (!isLiked && !isInLibrary && !isDownloaded && !(showExplicit && song.isExplicit) && !song.isNew &&
        !song.isLive
    ) {
        return
    }

    Row(
        modifier = Modifier.padding(end = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (song.isLive) LiveBadge(compact = true)
        if (song.isNew) NewBadge()
        if (isLiked) {
            Icon(
                imageVector = SongStatusIcons.Liked,
                contentDescription = stringResource(Res.string.liked),
                tint = Color.Unspecified,
                modifier = Modifier.offset(y = 1.dp).size(13.dp),
            )
        }
        if (isInLibrary) {
            Icon(
                imageVector = SongStatusIcons.Saved,
                contentDescription = stringResource(Res.string.saved_to_library),
                tint = Color.Unspecified,
                modifier = Modifier.offset(y = 1.dp).size(10.dp),
            )
        }
        if (isDownloaded) {
            Icon(
                imageVector = SongStatusIcons.Downloaded,
                contentDescription = stringResource(Res.string.downloaded),
                tint = Color.Unspecified,
                modifier = Modifier.offset(y = 1.dp).size(11.dp),
            )
        }
        if (showExplicit && song.isExplicit) {
            ExplicitBadge()
        }
    }
}

@Composable
fun SpeedDialPinBadge(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.size(24.dp),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
        contentColor = MaterialTheme.colorScheme.primary,
        shadowElevation = 2.dp,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                MetrolistIcons.Filled.PushPin,
                contentDescription = stringResource(Res.string.pinned),
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

@Composable
fun localizedBuiltinPlaylist(playlist: PlaylistItem): PlaylistItem {
    val builtin = BuiltinPlaylist.fromId(playlist.id) ?: return playlist
    val resolved = builtin.resolve(playlist, stringResource(builtin.title))
    return resolved.copy(thumbnail = libraryArtwork(resolved.id, resolved.thumbnail, resolved.customThumbnail))
}

@Composable
fun CastDeviceDialog(
    devices: List<CastDevice>,
    state: CastState,
    onDismiss: () -> Unit,
    onStartDiscovery: () -> Unit,
    onStopDiscovery: () -> Unit,
    onDeviceClick: (CastDevice) -> Unit,
    onDisconnect: () -> Unit,
    deviceState: DeviceConnectManager.State? = null,
    syncState: DcSyncState = DcSyncState(),
    onEnableDeviceConnect: (() -> Unit)? = null,
    onTransferTo: (String) -> Unit = {},
) {
    if (!Settings.shared.castEnabled) return
    val visible by LocalVisualWorkActive.current.collectAsState()
    DisposableEffect(visible) {
        if (visible) onStartDiscovery()
        onDispose(onStopDiscovery)
    }
    BasicAlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.widthIn(max = 480.dp),
    ) {
        Surface(
            shape = AlertDialogDefaults.shape,
            color = AlertDialogDefaults.containerColor,
            tonalElevation = AlertDialogDefaults.TonalElevation,
        ) {
            ConnectedDevicesContent(
                devices = devices,
                castState = state,
                onDeviceClick = onDeviceClick,
                onDisconnectCast = onDisconnect,
                onClose = onDismiss,
                deviceState = deviceState,
                syncState = syncState,
                onEnableDeviceConnect = onEnableDeviceConnect,
                onTransferTo = onTransferTo,
                modifier = Modifier.heightIn(max = 640.dp),
            )
        }
    }
}

@Composable
internal fun protocolName(protocol: CastProtocol): String =
    stringResource(
        when (protocol) {
            CastProtocol.FCAST -> Res.string.fcast
            CastProtocol.GOOGLE_CAST -> Res.string.google_cast
            CastProtocol.DLNA -> Res.string.dlna
            CastProtocol.SONOS -> Res.string.sonos
        },
    )

internal val CastError.stringResource: StringResource
    get() =
        when (this) {
            CastError.DISCOVERY_FAILED -> Res.string.cast_discovery_failed
            CastError.NO_MEDIA -> Res.string.cast_no_media
            CastError.UNSUPPORTED_STREAM -> Res.string.cast_unsupported_stream
            CastError.CONNECTION_FAILED -> Res.string.cast_connection_failed
            CastError.PLAYBACK_FAILED -> Res.string.cast_playback_failed
            CastError.STREAM_PORT_UNAVAILABLE -> Res.string.cast_stream_port_unavailable
            CastError.STREAM_UNREACHABLE -> Res.string.cast_stream_unreachable
        }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistCoverMethodDialog(
    onDismiss: () -> Unit,
    onSelect: (uploadToYouTube: Boolean) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.edit_playlist_cover)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(MdSpacing.sm)) {
                TextButton(onClick = { onSelect(false) }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(Res.string.playlist_cover_local))
                }
                Text(stringResource(Res.string.playlist_cover_local_description))
                TextButton(onClick = { onSelect(true) }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(Res.string.playlist_cover_youtube))
                }
                Text(stringResource(Res.string.edit_playlist_cover_note))
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(Res.string.cancel))
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CollectionCoverDialog(
    hasCover: Boolean,
    busy: Boolean,
    failed: Boolean,
    onChoose: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(Res.string.edit_playlist_cover)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(MdSpacing.xs)) {
                TextButton(
                    onClick = onChoose,
                    enabled = !busy,
                    modifier = Modifier.tvFocusHighlight(CircleShape),
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Text(stringResource(Res.string.choose_cover_image))
                }
                if (hasCover) {
                    TextButton(
                        onClick = onRemove,
                        enabled = !busy,
                        modifier = Modifier.tvFocusHighlight(CircleShape),
                        shapes = ButtonDefaults.shapes(),
                    ) {
                        Text(stringResource(Res.string.remove_custom_image))
                    }
                }
                if (failed) {
                    Text(
                        stringResource(Res.string.playlist_cover_update_failed),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, enabled = !busy, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(Res.string.close))
            }
        },
    )
}

val CollectionHeaderHorizontalPadding = 16.dp

internal fun mediumCollectionArtworkSize(
    contentWidth: Dp,
    contentHeight: Dp,
): Dp =
    minOf(
        256.dp,
        (contentWidth - CollectionHeaderHorizontalPadding * 2 - 24.dp) * 0.4f,
        // Lazy headers have unbounded height; use the viewport to leave room for songs.
        contentHeight.coerceAtLeast(0.dp) * 0.4f,
    )

fun collectionCoverShape(): RoundedCornerShape = RoundedCornerShape(uiEnhanced(8.dp, 28.dp))

fun collectionInfoCardShape(): RoundedCornerShape = RoundedCornerShape(uiEnhanced(8.dp, 20.dp))

@Composable
internal fun CollectionHeader(
    isWide: Boolean,
    isMedium: Boolean,
    modifier: Modifier = Modifier,
    mediumArtworkSize: Dp = 176.dp,
    artwork: @Composable (Modifier, Dp) -> Unit,
    actions: @Composable (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val headerModifier =
        when {
            isWide -> Modifier.fillMaxWidth()
            isMedium -> Modifier.fillMaxWidth().padding(horizontal = CollectionHeaderHorizontalPadding, vertical = 16.dp)
            else -> Modifier.fillMaxWidth().padding(horizontal = CollectionHeaderHorizontalPadding).padding(vertical = 8.dp)
        }
    Column(modifier.then(headerModifier)) {
        if (isMedium && !isWide) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                artwork(Modifier.size(mediumArtworkSize), uiEnhanced(8.dp, 16.dp))
                CollectionInfoCard(Modifier.weight(1f), content)
            }
        } else {
            artwork(Modifier.fillMaxWidth().aspectRatio(1f), uiEnhanced(8.dp, if (isWide) 20.dp else 28.dp))
            Spacer(Modifier.height(16.dp))
            CollectionInfoCard(content = content)
        }
        actions?.let {
            Spacer(Modifier.height(16.dp))
            it()
        }
    }
}

@Composable
fun CollectionInfoCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = collectionInfoCardShape(),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(modifier = Modifier.padding(16.dp), content = content)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DetailBackButton(
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    IconButton(
        onClick = onBackClick,
        modifier = modifier.padding(start = 8.dp, top = 8.dp).tvFocusHighlight(CircleShape),
        shapes = IconButtonDefaults.shapes(),
    ) {
        Icon(
            MetrolistIcons.AutoMirrored.Filled.ArrowBack,
            contentDescription = stringResource(Res.string.go_back),
            tint = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun CollectionHeaderNavigation(
    onBackClick: (() -> Unit)?,
    onMoreOptions: (() -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    selectionControls: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        if (selectionControls != null) {
            Column(Modifier.fillMaxSize()) {
                selectionControls()
                Box(Modifier.weight(1f).fillMaxWidth()) { content() }
            }
        } else {
            Box(Modifier.padding(top = if (onBackClick != null) 64.dp else 0.dp)) { content() }
            if (onBackClick != null) {
                if (title != null) {
                    Box(Modifier.fillMaxWidth().height(64.dp), contentAlignment = Alignment.CenterStart) { title() }
                }
                DetailBackButton(onBackClick)
                if (onMoreOptions != null) {
                    IconButton(
                        onClick = onMoreOptions,
                        modifier =
                            Modifier
                                .align(
                                    Alignment.TopEnd,
                                ).padding(end = 8.dp, top = 8.dp)
                                .tvFocusHighlight(CircleShape)
                                .navigationPopupSource(),
                        shapes = IconButtonDefaults.shapes(),
                    ) {
                        Icon(MetrolistIcons.Default.MoreVert, stringResource(Res.string.more_options))
                    }
                }
            }
        }
    }
}

data class CurrentSongColors(
    val container: Color,
    val content: Color,
    val subtitle: Color,
    val link: Color,
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun animateCurrentSongColors(
    isCurrent: Boolean,
    colorScheme: ColorScheme = MaterialTheme.colorScheme,
    container: Color = Color.Transparent,
    content: Color = colorScheme.onSurface,
    subtitle: Color = colorScheme.onSurfaceVariant,
): CurrentSongColors {
    val progress by animateFloatAsState(
        targetValue = if (isCurrent) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "currentSongColors",
    )
    return CurrentSongColors(
        container = lerp(container, colorScheme.primaryContainer, progress),
        content = lerp(content, colorScheme.onPrimaryContainer, progress),
        subtitle = lerp(subtitle, colorScheme.onPrimaryContainer, progress),
        link = lerp(colorScheme.primary, colorScheme.onPrimaryContainer, progress),
    )
}

@Composable
fun Modifier.currentSongSemantics(
    isCurrent: Boolean,
    isPlaying: Boolean,
): Modifier {
    if (!isCurrent) return this
    val description = stringResource(if (isPlaying) Res.string.queue_current_playing else Res.string.queue_current_paused)
    return semantics { stateDescription = description }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DesktopHorizontalScrollControls(
    state: ScrollableState,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    if (!isDesktop) {
        content()
        return
    }
    val scrollState = horizontalScrollState(state)
    val scope = rememberCoroutineScope()
    val animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val distance = with(LocalDensity.current) { maxWidth.toPx() * 0.8f }

        fun scroll(forward: Boolean) {
            if (if (forward) !scrollState.canScrollForward else !scrollState.canScrollBackward) return
            scope.launch {
                if (state is CarouselState) {
                    state.animateScrollToItem(
                        (state.currentItem + if (forward) 1 else -1).coerceAtLeast(0),
                        animationSpec,
                    )
                } else {
                    state.animateScrollBy(if (forward) distance else -distance, animationSpec)
                }
            }
        }

        content()
        AnimatedVisibility(
            visible = scrollState.canScrollBackward,
            modifier = Modifier.align(Alignment.CenterStart).padding(start = 8.dp),
            enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
            exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
        ) {
            FilledTonalIconButton(onClick = { scroll(false) }, shapes = IconButtonDefaults.shapes()) {
                Icon(MetrolistIcons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(Res.string.previous))
            }
        }
        AnimatedVisibility(
            visible = scrollState.canScrollForward,
            modifier = Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
            enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
            exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
        ) {
            FilledTonalIconButton(onClick = { scroll(true) }, shapes = IconButtonDefaults.shapes()) {
                Icon(MetrolistIcons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(Res.string.next))
            }
        }
    }
}

// Compose 1.13.0-rc01's CarouselState does not forward its pager's measured scroll limits.
@Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
internal fun horizontalScrollState(state: ScrollableState): ScrollableState = if (state is CarouselState) state.pagerState else state

@Composable
fun rememberDownloadPlaylistFilter(database: MusicDatabase): DownloadPlaylistFilter {
    val scope = rememberCoroutineScope()
    return remember(database, scope) {
        DownloadPlaylistFilter(
            scope,
            localMembership = { id -> database.dao().playlistSongs(id).map { rows -> rows.mapTo(mutableSetOf()) { it.song.id } } },
            remoteMembership = { id -> GlobalYouTubeRepository.instance.playlistSongIds(id, allowOfflineFallback = false, refresh = true) },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DownloadPlaylistFilterBar(
    filter: DownloadPlaylistFilter,
    database: MusicDatabase,
    modifier: Modifier = Modifier,
) {
    val state by filter.state.collectAsState()
    val playlists by remember(database) {
        database.dao().playlistsByNameAsc().map { rows ->
            rows
                .map { it.playlist }
                .filter { it.supportsDownloadPlaylistFilter() }
                .distinctBy { if (it.isLocal) it.id else it.browseId?.removePrefix("VL") ?: it.id }
        }
    }.collectAsState(emptyList())
    var expanded by remember { mutableStateOf(false) }
    val scrollState = rememberScrollState()

    Column(modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().carouselScroll(scrollState).horizontalScroll(scrollState),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                ExpressiveFilterChip(
                    selected = state.playlist != null,
                    onClick = { expanded = true },
                    modifier = Modifier.menuAnchorSemantics(expanded),
                    label = {
                        Text(
                            state.playlist?.name ?: stringResource(Res.string.playlist),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
                ExpressiveSelectionMenu<PlaylistEntity?>(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                    options = listOf(null) + playlists,
                    selectedOption = state.playlist,
                    onOptionSelected = filter::select,
                    optionLabel = { it?.name ?: stringResource(Res.string.all) },
                )
            }
            if (state.playlist != null) {
                ExpressiveFilterChip(
                    selected = state.songIds != null && !state.exclude,
                    onClick = { filter.setExcluded(false) },
                    label = { Text(stringResource(Res.string.download_filter_in_playlist)) },
                )
                ExpressiveFilterChip(
                    selected = state.songIds != null && state.exclude,
                    onClick = { filter.setExcluded(true) },
                    label = { Text(stringResource(Res.string.download_filter_not_in_playlist)) },
                )
                IconButton(onClick = filter::refresh, enabled = !state.loading, shapes = IconButtonDefaults.shapes()) {
                    Icon(MetrolistIcons.Outlined.Refresh, stringResource(if (state.failed) Res.string.retry else Res.string.refresh))
                }
            }
        }
        if (state.loading) ContainedLoadingIndicator()
        if (state.failed) Text(stringResource(Res.string.download_filter_unavailable), color = MaterialTheme.colorScheme.error)
    }
}

@Composable
fun DynamicNotificationPill(
    snackbarData: SnackbarData,
    modifier: Modifier = Modifier,
) {
    Snackbar(
        snackbarData = snackbarData,
        modifier =
            modifier
                .padding(horizontal = 16.dp)
                .widthIn(min = 120.dp, max = 400.dp)
                .wrapContentWidth(),
        actionOnNewLine = true,
        shape = RoundedCornerShape(24.dp),
        containerColor = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        actionColor = MaterialTheme.colorScheme.inversePrimary,
    )
}

@Composable
fun episodeProgressFraction(
    episodeId: String,
    durationSeconds: Long? = null,
    serverProgressPercent: Int? = null,
): Float? {
    val progress by EpisodeListeningState.progress.collectAsState()
    val status = progress[episodeId]
    if (status?.isComplete(durationSeconds) == true) return 1f
    val serverFraction = serverProgressPercent?.takeIf { it > 0 }?.coerceAtMost(100)?.div(100f)
    return listOfNotNull(status?.fraction(durationSeconds), serverFraction).maxOrNull()
}

@Composable
fun EpisodePlayedIndicator(
    episodeId: String,
    durationSeconds: Long? = null,
    modifier: Modifier = Modifier,
    serverProgressPercent: Int? = null,
) {
    val fraction = episodeProgressFraction(episodeId, durationSeconds, serverProgressPercent) ?: return
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (fraction >= 1f) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(MetrolistIcons.Filled.Check, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                Text(stringResource(Res.string.episode_played), style = MaterialTheme.typography.labelSmall)
            }
        } else {
            LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
fun ExpandableText(
    text: String = "",
    modifier: Modifier = Modifier,
    collapsedMaxLines: Int = 3,
    initiallyExpanded: Boolean = false,
    showMoreText: String,
    showLessText: String,
    linkColor: Color = MaterialTheme.colorScheme.primary,
    bodyColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onExpandedChange: ((Boolean) -> Unit)? = null,
    onExpansionFinished: (() -> Unit)? = null,
) {
    var isExpanded by remember(text, initiallyExpanded) { mutableStateOf(initiallyExpanded) }
    var hasOverflow by remember(text) { mutableStateOf(false) }
    val toggleExpanded: () -> Unit = {
        isExpanded = !isExpanded
        onExpandedChange?.invoke(isExpanded)
    }

    val runs = remember(text) { text.toLinkSegments() }

    val annotatedText: AnnotatedString =
        remember(text, runs, linkColor) {
            if (runs.isEmpty()) {
                AnnotatedString(text)
            } else {
                buildAnnotatedString {
                    runs.forEach { segment ->
                        if (segment.url != null) {
                            val link =
                                LinkAnnotation.Clickable(
                                    tag = segment.url,
                                    linkInteractionListener = {
                                        openUrl(segment.url)
                                    },
                                )
                            withLink(link) {
                                withStyle(SpanStyle(color = linkColor)) {
                                    append(segment.text)
                                }
                            }
                        } else {
                            append(segment.text)
                        }
                    }
                }
            }
        }

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(enabled = hasOverflow, onClickLabel = if (isExpanded) showLessText else showMoreText, onClick = toggleExpanded)
                .then(modifier)
                .animateContentSize(finishedListener = { _, _ -> if (isExpanded) onExpansionFinished?.invoke() }),
    ) {
        Text(
            text = annotatedText,
            style = MaterialTheme.typography.bodyMedium.copy(color = bodyColor),
            maxLines = if (isExpanded) Int.MAX_VALUE else collapsedMaxLines,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { layoutResult ->
                hasOverflow = layoutResult.hasVisualOverflow || layoutResult.lineCount > collapsedMaxLines
            },
        )

        if (hasOverflow) {
            Text(
                text = if (isExpanded) showLessText else showMoreText,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier =
                    Modifier
                        .padding(top = 4.dp),
            )
        }
    }
}

/** Uses Layout so parents can query intrinsic sizes, which BoxWithConstraints does not support. */
@Composable
fun FittingText(
    text: String,
    compactText: String,
    modifier: Modifier = Modifier,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Layout(
        content = {
            for (shown in listOf(text, compactText)) {
                Text(
                    text = shown,
                    style = style,
                    color = color,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        modifier = modifier,
        measurePolicy =
            object : MeasurePolicy {
                override fun MeasureScope.measure(
                    measurables: List<Measurable>,
                    constraints: Constraints,
                ): MeasureResult {
                    val loose = constraints.copy(minWidth = 0, minHeight = 0)
                    val full = measurables[0].measure(loose.copy(maxWidth = Constraints.Infinity))
                    // Measure both in every pass: lookahead and main passes can pick different children.
                    val compact = measurables[1].measure(loose)
                    val placeable = if (full.width <= constraints.maxWidth) full else compact
                    return layout(
                        placeable.width.coerceIn(constraints.minWidth, constraints.maxWidth),
                        placeable.height.coerceIn(constraints.minHeight, constraints.maxHeight),
                    ) { placeable.placeRelative(0, 0) }
                }

                override fun IntrinsicMeasureScope.minIntrinsicWidth(
                    measurables: List<IntrinsicMeasurable>,
                    height: Int,
                ) = measurables[1].minIntrinsicWidth(height)

                override fun IntrinsicMeasureScope.maxIntrinsicWidth(
                    measurables: List<IntrinsicMeasurable>,
                    height: Int,
                ) = measurables[0].maxIntrinsicWidth(height)

                override fun IntrinsicMeasureScope.minIntrinsicHeight(
                    measurables: List<IntrinsicMeasurable>,
                    width: Int,
                ) = measurables[0].minIntrinsicHeight(width)

                override fun IntrinsicMeasureScope.maxIntrinsicHeight(
                    measurables: List<IntrinsicMeasurable>,
                    width: Int,
                ) = measurables[0].maxIntrinsicHeight(width)
            },
    )
}

@Composable
fun GroupedListItem(
    index: Int,
    count: Int,
    modifier: Modifier = Modifier,
    isSelected: Boolean = false,
    isCurrent: Boolean = false,
    content: @Composable () -> Unit,
) {
    val topRadius = if (index == 0) 16.dp else 4.dp
    val bottomRadius = if (index == count - 1) 16.dp else 4.dp

    val colors =
        animateCurrentSongColors(
            isCurrent = isCurrent,
            container = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer,
        )

    Box(modifier.padding(bottom = if (index < count - 1) 3.dp else 0.dp)) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape =
                if (isCurrent) {
                    CircleShape
                } else {
                    RoundedCornerShape(
                        topStart = topRadius,
                        topEnd = topRadius,
                        bottomStart = bottomRadius,
                        bottomEnd = bottomRadius,
                    )
                },
            color = colors.container,
            content = content,
        )
    }
}

internal data class ItemPlayback(
    val isCurrent: Boolean,
    val isPlaying: Boolean,
)

@Composable
internal fun rememberItemPlayback(
    itemId: String,
    currentSongId: State<String?>,
    isPlaying: State<Boolean>,
    currentQueueItemId: State<String?>? = null,
    preferQueueItemId: State<Boolean>? = null,
    occurrenceKey: String? = null,
    currentOccurrenceKey: State<String?>? = null,
): State<ItemPlayback> =
    remember(itemId, currentSongId, isPlaying, currentQueueItemId, preferQueueItemId, occurrenceKey, currentOccurrenceKey) {
        itemPlayback(itemId, currentSongId, isPlaying, currentQueueItemId, preferQueueItemId, occurrenceKey, currentOccurrenceKey)
    }

internal fun itemPlayback(
    itemId: String,
    currentSongId: State<String?>,
    isPlaying: State<Boolean>,
    currentQueueItemId: State<String?>? = null,
    preferQueueItemId: State<Boolean>? = null,
    occurrenceKey: String? = null,
    currentOccurrenceKey: State<String?>? = null,
): State<ItemPlayback> =
    derivedStateOf(structuralEqualityPolicy()) {
        val queueItemId = currentQueueItemId?.value
        val prefersQueueEntry = queueItemId != null && preferQueueItemId?.value != false
        val currentKey = currentOccurrenceKey?.value
        val matchesMedia = if (prefersQueueEntry) itemId == queueItemId else itemId == currentSongId.value
        val isCurrent = matchesMedia && (occurrenceKey == null || currentKey == null || occurrenceKey == currentKey)
        ItemPlayback(isCurrent = isCurrent, isPlaying = isCurrent && isPlaying.value)
    }

fun libraryCover(identifier: String?): DrawableResource? =
    when (identifier?.let { BuiltinPlaylist.fromId(it.removePrefix("local:"))?.icon } ?: identifier) {
        AUTO_PLAYLIST_ICON_LIKED -> Res.drawable.library_cover_liked
        AUTO_PLAYLIST_ICON_DOWNLOADED -> Res.drawable.library_cover_downloaded
        AUTO_PLAYLIST_ICON_TOP100 -> Res.drawable.library_cover_top100
        AUTO_PLAYLIST_ICON_CACHED -> Res.drawable.library_cover_cached
        AUTO_PLAYLIST_ICON_UPLOADED -> Res.drawable.library_cover_uploaded
        "auto_playlist_icon_podcasts" -> Res.drawable.library_cover_podcasts
        "auto_playlist_icon_episodes" -> Res.drawable.library_cover_episodes_for_later
        else -> null
    }

fun libraryCover(playlist: PlaylistItem): DrawableResource? {
    if (!playlist.customThumbnail.isNullOrBlank()) return null
    val builtin = BuiltinPlaylist.fromId(playlist.id.removePrefix("local:")) ?: return null
    if (builtin.collectionType?.let { Settings.shared.collectionCovers[it] } != null) return null
    return libraryCover(builtin.icon)
}

fun libraryArtwork(
    id: String,
    thumbnail: String? = null,
    customThumbnail: String? = null,
): String? {
    val builtin = BuiltinPlaylist.fromId(id.removePrefix("local:")) ?: return customThumbnail ?: thumbnail
    return customThumbnail ?: builtin.collectionType?.let { Settings.shared.collectionCovers[it] } ?: builtin.icon
}

@Composable
fun LocalPlaylistArtwork(
    thumbnails: List<String>,
    modifier: Modifier = Modifier,
    fallbackUrl: String? = null,
) {
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        if (thumbnails.isEmpty()) {
            PlaylistCoverImage(fallbackUrl, Modifier.fillMaxSize())
        } else {
            Column(Modifier.fillMaxSize()) {
                thumbnails.take(4).chunked(2).forEach { row ->
                    Row(Modifier.fillMaxWidth().weight(1f)) {
                        row.forEach { thumbnail ->
                            AsyncImage(
                                url = thumbnail,
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                contentScale = ContentScale.Crop,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun Modifier.menuAnchorSemantics(expanded: Boolean): Modifier {
    val menuState = stringResource(if (expanded) Res.string.expanded else Res.string.collapsed)
    return semantics {
        role = Role.DropdownList
        stateDescription = menuState
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModalBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    isVisible: Boolean = true,
    sheetState: ModalSheetState = rememberModalSheetState(),
    sheetMaxWidth: Dp = BottomSheetDefaults.SheetMaxWidth,
    shape: Shape = ComponentShapes.BottomSheetShape,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    contentColor: Color = contentColorFor(containerColor),
    tonalElevation: Dp = 0.dp,
    scrimColor: Color = BottomSheetDefaults.ScrimColor,
    dragHandle: @Composable (() -> Unit)? = { BottomSheetDefaults.DragHandle() },
    contentWindowInsets: @Composable () -> WindowInsets = { WindowInsets.safeDrawing },
    properties: ModalBottomSheetProperties = ModalBottomSheetProperties(),
    gesturesEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val requestedVisible = popupSheetVisibility(isVisible, sheetState.isVisible)
    val scope = rememberCoroutineScope()
    val onDismiss = rememberUpdatedState(onDismissRequest)
    val visibilityRequest = rememberUpdatedState(requestedVisible)
    val dismissSheet: suspend () -> Unit = {
        sheetState.dismiss()
    }
    val dismiss: () -> Unit = {
        scope.launch { dismissSheet() }
    }
    val window = remember(sheetState) { ModalSheetWindowState() }
    LaunchedEffect(sheetState, requestedVisible) {
        if (requestedVisible) sheetState.show() else sheetState.hide()
    }
    LaunchedEffect(sheetState) {
        sheetState.observeDismissals {
            if (visibilityRequest.value) onDismiss.value()
        }
    }
    if (!window.shouldMount(requestedVisible, sheetState.isVisible)) return

    val nestedScrollConnection =
        remember(sheetState) {
            object : NestedScrollConnection {
                override fun onPreScroll(
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset =
                    if (source == NestedScrollSource.UserInput && available.y < 0f) {
                        Offset(0f, sheetState.scrollBy(available.y))
                    } else {
                        Offset.Zero
                    }

                override fun onPostScroll(
                    consumed: Offset,
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset = if (source == NestedScrollSource.UserInput) Offset(0f, sheetState.scrollBy(available.y)) else Offset.Zero

                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (available.y < 0f && sheetState.offset > sheetState.anchorsState.anchors.minPosition()) {
                        sheetState.settle(available.y)
                        return available
                    }
                    return Velocity.Zero
                }

                override suspend fun onPostFling(
                    consumed: Velocity,
                    available: Velocity,
                ): Velocity {
                    sheetState.settle(available.y)
                    return available
                }
            }
        }
    val density = LocalDensity.current
    val dismissLabel = stringResource(Res.string.dismiss)
    val sheetLabel = stringResource(Res.string.bottom_sheet_pane_title)
    val expandLabel = stringResource(Res.string.expand)
    val visible = requestedVisible && sheetState.anchorsState.targetValue != SheetValue.Hidden
    val scrimAlpha by animateFloatAsState(if (visible) 1f else 0f, MaterialTheme.motionScheme.fastEffectsSpec())
    val containers = LocalNavigationContainerState.current
    remember { containers?.takePopupSource() }
    ModalSheetDialog(onDismissRequest = dismissSheet, properties = properties, contentColor = contentColor) { backProgress ->
        CompositionLocalProvider(LocalDensity provides density) {
            Box(Modifier.fillMaxSize().blockInput(!requestedVisible || !sheetState.acceptsInput)) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(scrimColor.copy(alpha = scrimColor.alpha * scrimAlpha))
                        .semantics { contentDescription = dismissLabel }
                        .then(
                            if (properties.shouldDismissOnClickOutside) {
                                Modifier.clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = dismiss,
                                )
                            } else {
                                Modifier
                            },
                        ),
                )
                // Insets are independent of the sheet offset, so expanding cannot remeasure its anchors.
                Layout(
                    modifier =
                        Modifier.fillMaxSize().clipToBounds().windowInsetsPadding(
                            contentWindowInsets().only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                        ),
                    content = {
                        Surface(
                            modifier =
                                modifier
                                    .graphicsLayer {
                                        applySheetBackTransform(backProgress, sheetState.offset)
                                    }.widthIn(max = sheetMaxWidth)
                                    .fillMaxWidth()
                                    .then(
                                        if (gesturesEnabled) {
                                            Modifier
                                                .nestedScroll(nestedScrollConnection)
                                                .mouseWheelScroll(horizontal = false) { delta ->
                                                    sheetState.scrollWheelBy(delta, scope)
                                                }.draggable(
                                                    state = sheetState,
                                                    orientation = Orientation.Vertical,
                                                    // An immediate drag would steal taps after the sheet is visually ready.
                                                    startDragImmediately = sheetState.isAnimationRunning && !sheetState.acceptsInput,
                                                    onDragStopped = { velocity ->
                                                        sheetState.settle(velocity)
                                                    },
                                                )
                                        } else {
                                            Modifier
                                        },
                                    ).semantics {
                                        isTraversalGroup = true
                                        paneTitle = sheetLabel
                                        dismiss {
                                            dismiss()
                                            true
                                        }
                                        expand {
                                            scope.launch { sheetState.expand() }
                                            true
                                        }
                                        collapse {
                                            scope.launch { sheetState.show() }
                                            true
                                        }
                                    },
                            shape = shape,
                            color = containerColor,
                            contentColor = contentColor,
                            tonalElevation = tonalElevation,
                        ) {
                            Column(
                                Modifier
                                    .windowInsetsPadding(contentWindowInsets().only(WindowInsetsSides.Bottom))
                                    .graphicsLayer {
                                        applySheetBackContentTransform(backProgress)
                                    },
                            ) {
                                if (dragHandle != null) {
                                    val expanded = sheetState.anchorsState.settledValue == SheetValue.Expanded
                                    Box(
                                        Modifier.fillMaxWidth().clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = null,
                                            onClickLabel = if (expanded) dismissLabel else expandLabel,
                                        ) {
                                            if (expanded) dismiss() else scope.launch { sheetState.expand() }
                                        },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        dragHandle()
                                    }
                                }
                                content()
                            }
                        }
                    },
                ) { measurables, constraints ->
                    val sheet = measurables.single().measure(constraints.copy(minWidth = 0, minHeight = 0))
                    sheetState.updateBounds(constraints.maxHeight.toFloat(), sheet.height.toFloat())
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        sheet.placeRelativeWithLayer((constraints.maxWidth - sheet.width) / 2, sheetState.offset.roundToInt())
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal expect fun ModalSheetDialog(
    onDismissRequest: suspend () -> Unit,
    properties: ModalBottomSheetProperties,
    contentColor: Color,
    content: @Composable (backProgress: Float) -> Unit,
)

@Suppress("DEPRECATION")
@OptIn(ExperimentalMaterial3Api::class)
@Stable
class ModalSheetState internal constructor(
    initialValue: SheetValue,
    private val enabledValues: Set<SheetValue>,
    density: Float,
    private val spatialSpec: AnimationSpec<Float>,
    private val confirmValueChange: (SheetValue) -> Boolean = { true },
) : DraggableState {
    internal val anchorsState =
        AnchoredDraggableState(
            initialValue = initialValue,
            positionalThreshold = { 56f * density },
            velocityThreshold = { 125f * density },
            snapAnimationSpec = spatialSpec,
            decayAnimationSpec = exponentialDecay(),
            confirmValueChange = confirmValueChange,
        )
    var isDragging by mutableStateOf(false)
        private set
    private var pendingAnchors: DraggableAnchors<SheetValue>? = null
    private var animation: Job? = null
    private var wheelSettling: Job? = null
    private val hiddenSlop = density
    private var dismissalRequested by mutableStateOf(false)

    internal val isDismissedByUser: Boolean get() = dismissalRequested && !isVisible

    internal suspend fun observeDismissals(onDismiss: () -> Unit) {
        snapshotFlow { isDismissedByUser }.collect { dismissed ->
            if (dismissed) onDismiss()
        }
    }

    val isVisible: Boolean
        get() {
            if (isDragging) return true
            if (anchorsState.targetValue == SheetValue.Hidden &&
                anchorsState.offset >= anchorsState.anchors.positionOf(SheetValue.Hidden) - hiddenSlop
            ) {
                return false
            }
            return anchorsState.currentValue != SheetValue.Hidden || anchorsState.targetValue != SheetValue.Hidden || isAnimationRunning
        }

    // Input follows the target anchor: a visible sheet stays interactive while it slides in or settles.
    // A sheet moving to Hidden keeps swallowing input, except while the user is still dragging it.
    internal val acceptsInput: Boolean by derivedStateOf {
        isDragging || anchorsState.targetValue != SheetValue.Hidden
    }

    internal val isAnimationRunning: Boolean get() = anchorsState.isAnimationRunning
    internal val offset: Float get() = anchorsState.offset

    internal fun updateBounds(
        fullHeight: Float,
        sheetHeight: Float,
    ) {
        if (fullHeight <= 0f || sheetHeight <= 0f) return
        val anchors =
            DraggableAnchors {
                SheetValue.Hidden at fullHeight
                SheetValue.Expanded at (fullHeight - sheetHeight).coerceAtLeast(0f)
                if (SheetValue.PartiallyExpanded in enabledValues && sheetHeight > fullHeight / 2f) {
                    SheetValue.PartiallyExpanded at fullHeight / 2f
                }
            }
        // Keep anchors stable under Foundation's drag lock, including animations that target a removed anchor.
        if (isDragging || animation != null) pendingAnchors = anchors else applyAnchors(anchors)
    }

    private fun applyAnchors(anchors: DraggableAnchors<SheetValue>) {
        val target = anchorsState.targetValue.let { if (anchors.hasPositionFor(it)) it else SheetValue.Expanded }
        anchorsState.updateAnchors(anchors, target)
    }

    private fun finishDrag() {
        isDragging = false
        applyPendingAnchors(preserveOffset = true)
    }

    private fun applyPendingAnchors(preserveOffset: Boolean = false) {
        if (isDragging || animation != null) return
        pendingAnchors?.let { anchors ->
            pendingAnchors = null
            val offset = anchorsState.offset
            applyAnchors(anchors)
            // Settling follows a drag; keep the finger's position until that animation starts.
            if (preserveOffset) anchorsState.dispatchRawDelta(offset - anchorsState.offset)
        }
    }

    override suspend fun drag(
        dragPriority: MutatePriority,
        block: suspend DragScope.() -> Unit,
    ) {
        wheelSettling?.cancel()
        dismissalRequested = false
        var started = false
        try {
            anchorsState.anchoredDrag(dragPriority) {
                started = true
                isDragging = true
                val scope = this
                block(
                    object : DragScope {
                        override fun dragBy(pixels: Float) {
                            scope.dragTo(
                                (anchorsState.offset + pixels).coerceIn(
                                    anchorsState.anchors.minPosition(),
                                    anchorsState.anchors.maxPosition(),
                                ),
                            )
                        }
                    },
                )
            }
        } finally {
            if (started) finishDrag()
        }
    }

    override fun dispatchRawDelta(delta: Float) {
        scrollBy(delta)
    }

    internal fun scrollBy(delta: Float): Float {
        wheelSettling?.cancel()
        animation?.cancel()
        dismissalRequested = false
        return anchorsState.dispatchRawDelta(delta).also { if (it != 0f) isDragging = true }
    }

    internal fun scrollWheelBy(
        delta: Float,
        scope: CoroutineScope,
    ): Float {
        val consumed = scrollBy(delta)
        // Wheel events have no fling callback; settle after the last event in the burst.
        wheelSettling =
            scope.launch {
                delay(150)
                settle(0f)
            }
        return consumed
    }

    private suspend fun animateTo(
        value: SheetValue,
        dismissParent: Boolean = false,
    ) {
        wheelSettling?.cancel()
        snapshotFlow { anchorsState.anchors.size > 0 }.first { it }
        if (!confirmValueChange(value)) return
        dismissalRequested = dismissParent
        finishDrag()
        val job = currentCoroutineContext()[Job]
        animation = job
        try {
            anchorsState.animateTo(value, spatialSpec)
        } finally {
            if (animation === job) {
                animation = null
                applyPendingAnchors()
            }
        }
    }

    suspend fun show() {
        snapshotFlow { anchorsState.anchors.size > 0 }.first { it }
        animateTo(
            if (anchorsState.anchors.hasPositionFor(SheetValue.PartiallyExpanded)) SheetValue.PartiallyExpanded else SheetValue.Expanded,
        )
    }

    suspend fun hide(): Boolean = hide(dismissParent = false)

    internal suspend fun dismiss(): Boolean = hide(dismissParent = true)

    private suspend fun hide(dismissParent: Boolean): Boolean {
        if (!confirmValueChange(SheetValue.Hidden)) return false
        animateTo(SheetValue.Hidden, dismissParent)
        return anchorsState.settledValue == SheetValue.Hidden
    }

    suspend fun expand() = animateTo(SheetValue.Expanded)

    internal suspend fun settle(velocity: Float) {
        dismissalRequested = true
        finishDrag()
        val job = currentCoroutineContext()[Job]
        animation = job
        try {
            anchorsState.settle(velocity)
        } finally {
            if (animation === job) {
                animation = null
                applyPendingAnchors()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun rememberModalSheetState(
    initialValue: SheetValue = SheetValue.Hidden,
    enabledValues: Set<SheetValue> = setOf(SheetValue.Hidden, SheetValue.PartiallyExpanded, SheetValue.Expanded),
    confirmValueChange: (SheetValue) -> Boolean = { true },
): ModalSheetState {
    val spatialSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    val density = LocalDensity.current.density
    val confirm = rememberUpdatedState(confirmValueChange)
    return rememberSaveable(
        density,
        enabledValues,
        spatialSpec,
        saver =
            Saver(
                save = { it.anchorsState.settledValue },
                restore = { ModalSheetState(it, enabledValues, density, spatialSpec) { value -> confirm.value(value) } },
            ),
    ) { ModalSheetState(initialValue, enabledValues, density, spatialSpec) { confirm.value(it) } }
}

internal class ModalSheetWindowState {
    private var wasRequested = false
    private var hasBeenVisible = false

    fun shouldMount(
        requestedVisible: Boolean,
        sheetVisible: Boolean,
    ): Boolean {
        // A new presentation needs a hidden window for anchor measurement, but later hidden frames must release it.
        if (requestedVisible && !wasRequested) hasBeenVisible = false
        wasRequested = requestedVisible
        if (sheetVisible) hasBeenVisible = true
        return sheetVisible || (requestedVisible && !hasBeenVisible)
    }
}

@Composable
fun NowPlayingBars(
    isPlaying: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
    animated: Boolean = true,
    playbackStateDescription: String? = null,
) {
    if (!isPlaying) {
        Icon(
            MetrolistIcons.Default.Pause,
            contentDescription = playbackStateDescription,
            tint = color,
            modifier = modifier.size(20.dp),
        )
        return
    }
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val motionEnabled =
        animated && lifecycleState == Lifecycle.State.RESUMED && LocalRootContentActive.current && !LocalContentObscured.current
    val phase = rememberWavePhase(motionEnabled, cycleMillis = 28_000L)

    fun height(
        start: Float,
        end: Float,
        duration: Float,
        easing: Easing,
    ): Float {
        val cycle = (phase.value * 28_000f / duration) % 2f
        val fraction = if (cycle <= 1f) cycle else 2f - cycle
        return start + (end - start) * easing.transform(fraction)
    }

    Canvas(
        modifier =
            modifier
                .size(20.dp)
                .semantics { playbackStateDescription?.let { contentDescription = it } },
    ) {
        val totalW = size.width
        val totalH = size.height
        val barW = totalW * 0.2f
        val gap = (totalW - barW * 3f) / 4f
        val radius = CornerRadius(barW / 2f, barW / 2f)

        val h1 = height(0.45f, 1f, 400f, FastOutSlowInEasing) * totalH
        val h2 = height(1f, 0.3f, 500f, FastOutSlowInEasing) * totalH
        val h3 = height(0.7f, 1f, 350f, LinearEasing) * totalH

        drawRoundRect(
            color = color,
            topLeft = Offset(gap, totalH - h1),
            size = Size(barW, h1),
            cornerRadius = radius,
        )
        drawRoundRect(
            color = color,
            topLeft = Offset(gap * 2f + barW, totalH - h2),
            size = Size(barW, h2),
            cornerRadius = radius,
        )
        drawRoundRect(
            color = color,
            topLeft = Offset(gap * 3f + barW * 2f, totalH - h3),
            size = Size(barW, h3),
            cornerRadius = radius,
        )
    }
}

internal val playbackAnimationOrigin = TimeSource.Monotonic.markNow()

internal fun playbackAnimationDelayMillis(
    nowMillis: Long,
    intervalMillis: Long,
): Long = if (intervalMillis > 0L) intervalMillis - nowMillis.mod(intervalMillis) else 0L

internal suspend fun withPlaybackAnimationFrame(
    interval: Duration,
    onFrame: (Long) -> Unit,
) {
    if (interval > Duration.ZERO) {
        delay(playbackAnimationDelayMillis(playbackAnimationOrigin.elapsedNow().inWholeMilliseconds, interval.inWholeMilliseconds))
        onFrame(playbackAnimationOrigin.elapsedNow().inWholeMilliseconds)
    } else {
        withFrameMillis(onFrame)
    }
}

@Composable
internal fun repeatContentDescription(repeatMode: RepeatMode): String =
    stringResource(
        Res.string.repeat_mode_description,
        stringResource(
            when (repeatMode) {
                RepeatMode.OFF -> Res.string.menu_repeat_off
                RepeatMode.ONE -> Res.string.menu_repeat_one
                RepeatMode.ALL -> Res.string.menu_repeat_all
            },
        ),
    )

data class PlayerMenuAction(
    val icon: ImageVector,
    val title: String,
    val description: String? = null,
    val enabled: Boolean = true,
    val selected: Boolean? = null,
    val prominent: Boolean = false,
    val onLongClick: (() -> Unit)? = null,
    val isLoading: Boolean = false,
    val onClick: () -> Unit,
)

@Composable
fun PlayerMenuActionGroup(
    actions: List<PlayerMenuAction>,
    modifier: Modifier = Modifier,
) {
    if (actions.isEmpty()) return

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        actions.forEachIndexed { index, action ->
            val shape =
                when {
                    actions.size == 1 -> RoundedCornerShape(28.dp)
                    index == 0 -> RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp, bottomStart = 6.dp, bottomEnd = 6.dp)
                    index == actions.lastIndex -> RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp, bottomStart = 28.dp, bottomEnd = 28.dp)
                    else -> RoundedCornerShape(6.dp)
                }
            Card(
                onClick = action.onClick,
                enabled = action.enabled,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .animateContentSize()
                        .alpha(if (action.enabled) 1f else 0.6f)
                        .tvFocusHighlight(shape)
                        .navigationPopupSource(shape),
                shape = shape,
                colors =
                    CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PlayerMenuActionIcon(action, Modifier.size(24.dp))
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = action.title,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        action.description?.let { description ->
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = description,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PlayerMenuPrimaryActions(
    actions: List<PlayerMenuAction>,
    modifier: Modifier = Modifier,
) {
    if (actions.isEmpty()) return

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        actions.forEachIndexed { index, action ->
            val shape =
                when {
                    actions.size == 1 -> RoundedCornerShape(28.dp)
                    index == 0 -> RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp, topEnd = 6.dp, bottomEnd = 6.dp)
                    index == actions.lastIndex -> RoundedCornerShape(topStart = 6.dp, bottomStart = 6.dp, topEnd = 28.dp, bottomEnd = 28.dp)
                    else -> RoundedCornerShape(6.dp)
                }
            Surface(
                shape = shape,
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier =
                    Modifier
                        .weight(1f)
                        .height(86.dp)
                        .semantics { role = Role.Button }
                        .tvFocusHighlight(shape)
                        .navigationPopupSource(shape)
                        .clip(shape)
                        .then(
                            if (action.enabled) {
                                if (action.onLongClick != null) {
                                    Modifier.combinedClickable(
                                        onClick = action.onClick,
                                        onLongClick = {
                                            action.onLongClick.invoke()
                                        },
                                    )
                                } else {
                                    Modifier.clickable(onClick = action.onClick)
                                }
                            } else {
                                Modifier
                            },
                        ),
            ) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    PlayerMenuActionIcon(action, Modifier.size(28.dp))
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = action.title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
fun PlayerMenuActionIcon(
    action: PlayerMenuAction,
    modifier: Modifier = Modifier,
) {
    if (action.isLoading) {
        ContainedLoadingIndicator(modifier)
    } else {
        Icon(action.icon, contentDescription = null, modifier = modifier)
    }
}

@Composable
fun PlaylistCoverImage(
    playlist: PlaylistItem,
    modifier: Modifier = Modifier,
) {
    PlaylistCoverImage(
        url = libraryArtwork(playlist.id, playlist.thumbnail, playlist.customThumbnail),
        modifier = modifier,
    )
}

@Composable
fun PlaylistCoverImage(
    url: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    previewUrl: String? = null,
) {
    val placeholder = painterResource(Res.drawable.logo)
    val coverModifier = modifier.background(MaterialTheme.colorScheme.secondaryContainer)
    if (url.isAutoPlaylistIcon()) {
        AutoPlaylistThumbnail(url, coverModifier)
    } else if (!url.isNullOrBlank()) {
        AsyncImage(
            url = url,
            modifier = coverModifier,
            contentScale = contentScale,
            error = placeholder,
            previewUrl = previewUrl,
        )
    } else {
        Image(
            painter = placeholder,
            contentDescription = null,
            modifier = coverModifier,
            contentScale = contentScale,
        )
    }
}

class PlaylistDeleteConfirmation(
    private val scope: CoroutineScope,
) {
    class Request internal constructor(
        val playlist: PlaylistItem,
    ) {
        internal val key = if (playlist.isLocal) playlist.id else playlist.id.removePrefix("VL")
    }

    var request by mutableStateOf<Request?>(null)
        private set
    var failed by mutableStateOf(false)
        private set
    private var submissions by mutableStateOf<Map<String, Request>>(emptyMap())

    fun open(playlist: PlaylistItem) {
        val newRequest = Request(playlist)
        if (isSubmitting(newRequest)) return
        request = newRequest
        failed = false
    }

    fun dismiss(expected: Request) {
        if (request !== expected) return
        request = null
        failed = false
    }

    fun isSubmitting(expected: Request): Boolean = expected.key in submissions

    fun confirm(
        expected: Request,
        submit: (PlaylistItem, (Result<Unit>) -> Unit) -> Job,
        onFailure: () -> Unit = {},
    ) {
        if (!scope.isActive || request !== expected || isSubmitting(expected)) return
        submissions += expected.key to expected
        failed = false
        val job =
            submit(expected.playlist) { result ->
                if (clearSubmission(expected) && scope.isActive && request === expected) {
                    result.onSuccess { dismiss(expected) }
                    result.onFailure {
                        failed = true
                        onFailure()
                    }
                }
            }
        // A canceled mutation can finish without delivering a result.
        scope.launch {
            job.join()
            clearSubmission(expected)
        }
    }

    private fun clearSubmission(expected: Request): Boolean {
        if (submissions[expected.key] !== expected) return false
        submissions -= expected.key
        return true
    }
}

internal class PopupTransitionState {
    var targetVisible by mutableStateOf(false)
        private set
    var retained by mutableStateOf(false)
        private set
    var running by mutableStateOf(false)
        private set
    private var generation = 0

    val acceptsInput: Boolean get() = targetVisible && !running

    fun request(visible: Boolean): Boolean {
        if (targetVisible == visible) return false
        generation++
        targetVisible = visible
        running = true
        if (visible) retained = true
        return true
    }

    suspend fun animate(animation: suspend () -> Unit) {
        val request = generation
        try {
            animation()
        } finally {
            // An interrupted animation must not release a newer request's input guard.
            if (request == generation) {
                retained = targetVisible
                running = false
            }
        }
    }

    fun dispose() {
        generation++
        targetVisible = false
        retained = false
        running = false
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun RefreshIndicator(
    state: PullToRefreshState,
    isRefreshing: Boolean,
    modifier: Modifier = Modifier,
) {
    PullToRefreshDefaults.LoadingIndicator(
        state = state,
        isRefreshing = isRefreshing,
        modifier =
            modifier.then(
                if (!isRefreshing && state.distanceFraction == 0f) Modifier.clearAndSetSemantics {} else Modifier,
            ),
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SegmentedToggle(
    selectedIndex: Int,
    labels: List<String>,
    modifier: Modifier = Modifier,
    onSelected: (Int) -> Unit,
) {
    require(labels.size >= 2) { "SegmentedToggle requires at least 2 labels" }

    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.height(48.dp),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        ) {
            labels.forEachIndexed { index, label ->
                val shapes =
                    if (index == 0) {
                        ButtonGroupDefaults.connectedLeadingButtonShapes()
                    } else {
                        ButtonGroupDefaults.connectedTrailingButtonShapes()
                    }
                ToggleButton(
                    checked = selectedIndex == index,
                    onCheckedChange = { onSelected(index) },
                    modifier = Modifier.fillMaxHeight(),
                    shapes = shapes,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
        }
    }
}

/**
 * Selection top bar shown while selecting songs: close (X), "N selected", select-all checkbox and a
 * three-dots button that opens the dedicated selection menu ([songSelectionMenuModel]).
 */
@Composable
fun SongSelectionControls(
    selectedCount: Int,
    allSelected: Boolean,
    onDone: () -> Unit,
    onSelectAll: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onDownload: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onRemove: (() -> Unit)? = null,
    selectedSongs: List<SongItem> = emptyList(),
    onPlay: (() -> Unit)? = null,
    onShuffle: (() -> Unit)? = null,
    downloadState: MediaDownloadState = MediaDownloadState.NOT_DOWNLOADED,
    isGuest: Boolean = false,
    removeLabel: String? = null,
) {
    var menuOpen by remember { mutableStateOf(false) }
    // Back leaves selection mode first instead of leaving the screen.
    NavigationBackHandler(enabled = true, onBack = onDone)
    SelectionTopBar(
        count = selectedCount,
        allSelected = allSelected,
        onClose = onDone,
        onSelectAll = onSelectAll,
        onMore = { menuOpen = true },
    )
    if (menuOpen && selectedSongs.isNotEmpty()) {
        val dismiss = { menuOpen = false }
        SongSelectionMenuSheet(
            model =
                songSelectionMenuModel(
                    songs = selectedSongs,
                    onDismiss = dismiss,
                    isGuest = isGuest,
                    downloadState = downloadState,
                    onPlay = onPlay,
                    onShuffle = onShuffle,
                    onPlayNext = onPlayNext,
                    onAddToQueue = onAddToQueue,
                    onAddToPlaylist = {
                        dismiss()
                        onAddToPlaylist()
                    },
                    onDownload = onDownload,
                    onRemove = onRemove,
                    removeLabel = removeLabel,
                    onLikeAll = {
                        val allLiked = selectedSongs.all { SongLikeState.isLiked(it.id) }
                        if (allLiked) {
                            SongLikeState.removeLikes(selectedSongs.map { it.id })
                        } else {
                            SongLikeState.addLikes(selectedSongs)
                        }
                    },
                ),
            onDismiss = dismiss,
        )
    }
}

@Composable
fun SongLikeState.isLikedAsState(songId: String): Boolean {
    val ids = likedSongIds.collectAsState().value
    val preview = remotePreview.collectAsState().value
    return songId.isNotBlank() && (songId in ids || preview?.containsKey(songId) == true)
}

@Composable
fun SongLikeState.isDislikedAsState(songId: String): Boolean = songId.isNotBlank() && songId in dislikedSongIds.collectAsState().value

@Composable
fun SongLibraryState.isInLibraryAsState(song: SongItem): Boolean {
    val storedInLibrary = SongMetadataState.isInLibraryAsState(song)
    return LibraryBookmarkMutations.choice("song:${song.id}") ?: storedInLibrary
}

internal class SpeedDialRollSelection(
    item: YTItem,
) {
    val itemKey = canonicalHomeItemId(item)

    fun resolve(
        items: List<YTItem>,
        isItemEnabled: (YTItem) -> Boolean,
    ): YTItem? = items.firstOrNull { canonicalHomeItemId(it) == itemKey }?.takeIf(isItemEnabled)
}

internal class SpeedDialRollMotion(
    scheme: MotionScheme,
    private val enabled: Boolean,
) {
    val spatialSpec = if (enabled) scheme.fastSpatialSpec<Float>() else snap<Float>()
    val effectsSpec = scheme.fastEffectsSpec<Float>()

    fun frame(progress: Float): DiceRollFrame {
        if (!enabled) return DiceRollFrame()
        val stretch = sin(progress * 2 * PI).toFloat()
        return DiceRollFrame(
            rotation = progress * 360f,
            scaleX = 1f + stretch * 0.18f,
            scaleY = 1f - stretch * 0.14f,
            morph = sin(progress * PI).toFloat().coerceIn(0f, 1f),
        )
    }
}

internal data class DiceRollFrame(
    val rotation: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val morph: Float = 0f,
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun ToggleButtonShapes.withStaticCorners(): ToggleButtonShapes =
    copy(
        shape = shape.asStaticShape(),
        pressedShape = pressedShape.asStaticShape(),
        checkedShape = checkedShape.asStaticShape(),
    )

@Composable
internal fun SubscribeConfetti(
    successCount: Int,
    modifier: Modifier = Modifier,
) {
    val initialCount = remember { successCount }
    val progress = remember { Animatable(1f) }
    val velocities = remember { List(32) { Offset(Random.nextFloat() * 2f - 1f, -0.5f - Random.nextFloat()) } }
    val colors = listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary, MaterialTheme.colorScheme.tertiary)
    LaunchedEffect(successCount) {
        if (successCount > initialCount && (coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f) > 0f) {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(1000, easing = LinearEasing))
        }
    }
    Canvas(modifier) {
        val time = progress.value
        if (time >= 1f) return@Canvas
        velocities.forEachIndexed { index, velocity ->
            val position = center + Offset(velocity.x * 100.dp.toPx() * time, (velocity.y * time + time * time) * 120.dp.toPx())
            rotate(index * 23f + time * 360f, position) {
                drawRect(
                    color = colors[index % colors.size],
                    topLeft = position,
                    size = Size(4.dp.toPx(), 7.dp.toPx()),
                    alpha = 1f - time,
                )
            }
        }
    }
}

@Composable
fun SwipeBackLayout(
    enabled: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    edgeWidth: Dp = 32.dp,
    previousContent: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    if (!enabled) {
        Box(modifier = modifier.fillMaxSize()) {
            content()
        }
        return
    }

    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val isRtl = layoutDirection == LayoutDirection.Rtl
    val edgeWidthPx = with(density) { edgeWidth.toPx() }

    var dragOffset by remember { mutableFloatStateOf(0f) }
    var isDragging by remember { mutableStateOf(false) }
    val animatable = remember { Animatable(0f) }

    BoxWithConstraints(
        modifier =
            modifier
                .fillMaxSize()
                .clipToBounds()
                .pointerInput(enabled, isRtl, edgeWidthPx) {
                    val velocityTracker = VelocityTracker()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (animatable.isRunning) return@awaitEachGesture
                        val width = size.width.toFloat()
                        if (width <= 0f) return@awaitEachGesture

                        val touchX = down.position.x
                        val isValidStart =
                            if (!isRtl) {
                                touchX <= edgeWidthPx
                            } else {
                                touchX >= width - edgeWidthPx
                            }
                        if (!isValidStart) return@awaitEachGesture

                        velocityTracker.resetTracking()
                        velocityTracker.addPointerInputChange(down)

                        var dragStarted = false
                        var currentOffset = 0f

                        val drag =
                            awaitHorizontalTouchSlopOrCancellation(down.id) { change, overSlop ->
                                val validDirection = if (!isRtl) overSlop > 0f else overSlop < 0f
                                if (validDirection) {
                                    change.consume()
                                    velocityTracker.addPointerInputChange(change)
                                    dragStarted = true
                                    currentOffset = overSlop
                                }
                            }

                        if (dragStarted && drag != null) {
                            isDragging = true
                            dragOffset = currentOffset

                            val completed =
                                horizontalDrag(drag.id) { change ->
                                    velocityTracker.addPointerInputChange(change)
                                    val delta = change.positionChange().x
                                    val rawOffset = currentOffset + delta
                                    currentOffset =
                                        if (!isRtl) {
                                            rawOffset.coerceIn(0f, width)
                                        } else {
                                            rawOffset.coerceIn(-width, 0f)
                                        }
                                    dragOffset = currentOffset
                                    change.consume()
                                }

                            val velocityX = velocityTracker.calculateVelocity().x
                            val progress =
                                if (!isRtl) {
                                    currentOffset / width
                                } else {
                                    -currentOffset / width
                                }

                            val shouldDismiss =
                                if (!isRtl) {
                                    progress > 0.35f || velocityX > 800f
                                } else {
                                    progress > 0.35f || velocityX < -800f
                                }

                            scope.launch {
                                if (shouldDismiss && completed) {
                                    val target = if (!isRtl) width else -width
                                    animatable.snapTo(dragOffset)
                                    animatable.animateTo(
                                        targetValue = target,
                                        animationSpec =
                                            spring(
                                                dampingRatio = Spring.DampingRatioNoBouncy,
                                                stiffness = Spring.StiffnessMediumLow,
                                            ),
                                    ) {
                                        dragOffset = value
                                    }
                                    onBack()
                                    dragOffset = 0f
                                    isDragging = false
                                } else {
                                    animatable.snapTo(dragOffset)
                                    animatable.animateTo(
                                        targetValue = 0f,
                                        animationSpec =
                                            spring(
                                                dampingRatio = Spring.DampingRatioNoBouncy,
                                                stiffness = Spring.StiffnessMediumLow,
                                            ),
                                    ) {
                                        dragOffset = value
                                    }
                                    dragOffset = 0f
                                    isDragging = false
                                }
                            }
                        }
                    }
                },
    ) {
        val widthPx = constraints.maxWidth.toFloat()
        val isSwiping by remember { derivedStateOf { isDragging || dragOffset != 0f } }
        val progress = { if (widthPx > 0f) (abs(dragOffset) / widthPx).coerceIn(0f, 1f) else 0f }

        if (isSwiping && previousContent != null) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .blockInput(true)
                        .offset { IntOffset(((if (isRtl) 1f else -1f) * widthPx * 0.25f * (1f - progress())).roundToInt(), 0) },
            ) {
                previousContent()
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .drawBehind { drawRect(Color.Black.copy(alpha = 0.25f * (1f - progress()))) },
                )
            }
        }

        if (isSwiping) {
            val shadowWidth = 16.dp
            val shadowWidthPx = with(density) { shadowWidth.toPx() }
            if (!isRtl) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxHeight()
                            .width(shadowWidth)
                            .offset { IntOffset((dragOffset - shadowWidthPx).roundToInt(), 0) }
                            .drawBehind {
                                drawRect(
                                    Brush.horizontalGradient(
                                        colors =
                                            listOf(
                                                Color.Transparent,
                                                Color.Black.copy(alpha = 0.22f * (1f - progress() * 0.5f)),
                                            ),
                                    ),
                                )
                            },
                )
            } else {
                Box(
                    modifier =
                        Modifier
                            .fillMaxHeight()
                            .width(shadowWidth)
                            .offset { IntOffset((widthPx + dragOffset).roundToInt(), 0) }
                            .drawBehind {
                                drawRect(
                                    Brush.horizontalGradient(
                                        colors =
                                            listOf(
                                                Color.Black.copy(alpha = 0.22f * (1f - progress() * 0.5f)),
                                                Color.Transparent,
                                            ),
                                    ),
                                )
                            },
                )
            }
        }

        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .blockInput(animatable.isRunning)
                    .offset { IntOffset(dragOffset.roundToInt(), 0) }
                    .background(MaterialTheme.colorScheme.surface),
        ) {
            content()
        }
    }
}

@Composable
fun SwipeGestureHandler(
    onSwipeLeft: () -> Unit,
    onSwipeRight: () -> Unit,
    onFeedback: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    removeOnSwipeLeft: Boolean = false,
    enableSwipeRight: Boolean = true,
    shape: Shape = ComponentShapes.CardShape,
    content: @Composable () -> Unit,
) {
    if (!enabled) {
        Box(modifier) { content() }
        return
    }

    val inheritedFeedback = LocalHapticFeedback.current
    val haptics = rememberMetrolistHaptics()
    val thresholdHaptics =
        remember(haptics) {
            object : HapticFeedback {
                override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                    haptics.perform(HapticEvent.DRAG_SNAP)
                }
            }
        }
    val playNext = stringResource(Res.string.play_next)
    val leftAction = stringResource(if (removeOnSwipeLeft) Res.string.remove_from_playlist else Res.string.add_to_queue)

    val currentOnSwipeLeft by rememberUpdatedState(onSwipeLeft)
    val currentOnSwipeRight by rememberUpdatedState(onSwipeRight)
    val currentOnFeedback by rememberUpdatedState(onFeedback)

    fun commit(
        action: () -> Unit,
        label: String?,
    ) {
        action()
        haptics.perform(HapticEvent.CONFIRM)
        label?.let(currentOnFeedback)
    }

    val startBackground = MaterialTheme.colorScheme.primaryContainer
    val endBackground = MaterialTheme.colorScheme.secondaryContainer
    val startAction =
        remember(playNext, startBackground, haptics) {
            SwipeAction(
                onSwipe = { commit(currentOnSwipeRight, playNext) },
                icon = {
                    Icon(
                        MetrolistIcons.AutoMirrored.Filled.PlaylistPlay,
                        contentDescription = playNext,
                        modifier = Modifier.padding(16.dp),
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                },
                background = startBackground,
            )
        }
    val endAction =
        remember(leftAction, removeOnSwipeLeft, endBackground, haptics) {
            SwipeAction(
                onSwipe = { commit(currentOnSwipeLeft, if (removeOnSwipeLeft) null else leftAction) },
                icon = {
                    Icon(
                        if (removeOnSwipeLeft) MetrolistIcons.Outlined.Delete else MetrolistIcons.AutoMirrored.Filled.QueueMusic,
                        contentDescription = leftAction,
                        modifier = Modifier.padding(16.dp),
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                },
                background = endBackground,
            )
        }

    CompositionLocalProvider(LocalHapticFeedback provides thresholdHaptics) {
        SwipeableActionsBox(
            modifier = modifier.clip(shape),
            swipeThreshold = 64.dp,
            backgroundUntilSwipeThreshold = MaterialTheme.colorScheme.surfaceContainerHigh,
            startActions = if (enableSwipeRight) listOf(startAction) else emptyList(),
            endActions = listOf(endAction),
        ) {
            CompositionLocalProvider(LocalHapticFeedback provides inheritedFeedback) { content() }
        }
    }
}

@Composable
fun SongSwipeActions(
    song: SongItem,
    onFeedback: (String) -> Unit,
    enabled: Boolean = true,
    shape: Shape = ComponentShapes.CardShape,
    content: @Composable () -> Unit,
) {
    val playback = LocalPlaybackController.current
    SwipeGestureHandler(
        onSwipeLeft = { playback.addToQueue(listOf(song)) },
        onSwipeRight = { playback.playNext(listOf(song)) },
        onFeedback = onFeedback,
        enabled = enabled && Settings.shared.swipeToSong,
        shape = shape,
        content = content,
    )
}

@Composable
fun rememberTrackMarquee(
    trackId: String,
    enabled: Boolean,
    initialDelayMillis: Long,
): Modifier {
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = enabled && lifecycleState == Lifecycle.State.RESUMED
    var attempted by remember(trackId) { mutableStateOf(false) }
    var running by remember(trackId) { mutableStateOf(false) }
    LaunchedEffect(trackId, active) {
        if (!active) {
            running = false
        } else if (!attempted) {
            delay(initialDelayMillis)
            attempted = true
            running = true
        }
    }
    return if (active && running) {
        Modifier.playbackMarquee(iterations = 1, initialDelayMillis = 0, velocity = 30.dp)
    } else {
        Modifier
    }
}

fun Modifier.singleLineMarquee(): Modifier = playbackMarquee(iterations = 1, initialDelayMillis = 3000, velocity = 30.dp)

expect fun Modifier.playbackMarquee(
    iterations: Int = MarqueeDefaults.Iterations,
    initialDelayMillis: Int = MarqueeDefaults.RepeatDelayMillis,
    velocity: Dp = MarqueeDefaults.Velocity,
): Modifier

internal expect suspend fun Animatable<Float, AnimationVector1D>.animateMarquee(
    distance: Int,
    durationMillis: Int,
)

object UnavailableSongTaps {
    internal val taps = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    fun tapped() {
        taps.tryEmit(Unit)
    }
}

@Composable
fun UnavailableSongSnackbar(snackbarHostState: SnackbarHostState) {
    LaunchedEffect(snackbarHostState) {
        UnavailableSongTaps.taps.collectLatest {
            snackbarHostState.showSnackbar(getString(Res.string.playback_error_track_unavailable))
        }
    }
}
