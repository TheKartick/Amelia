package com.metrolist.shared.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import coil3.Image
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Scale
import com.metrolist.shared.api.artwork.CanvasContentSource
import com.metrolist.shared.api.artwork.YouTubeCanvasClip
import com.metrolist.shared.api.artwork.animatedArtworkSource
import com.metrolist.shared.api.artwork.animatedCoverCacheQuality
import com.metrolist.shared.api.artwork.selectAnimatedCoverUrl
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.settings.PlayerThumbnailStyle
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.components.PlayerMenuAction
import com.metrolist.shared.ui.components.PrefetchPlayerArtwork
import com.metrolist.shared.ui.utils.configurePreparedArtwork
import com.metrolist.shared.ui.utils.toImageBitmap
import com.metrolist.shared.utils.bucketedArtworkUrl
import com.metrolist.shared.utils.videoArtworkFallbackUrl
import com.metrolist.shared.viewmodels.PlayerViewModel
import com.metrolist.shared.viewmodels.PlayerViewModel.MusicVideoCanvas
import com.metrolist.shared.viewmodels.PlayerViewModel.SongUiModel
import com.metrolist.shared.youtube.playback.PlaybackResource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext

internal const val CANVAS_CROSSFADE_DURATION_MS = 300

internal data class CanvasLayer(
    val songId: String,
    val url: String,
    val cacheKey: String?,
    val video: MusicVideoCanvas?,
    val source: CanvasContentSource,
    val tall: Boolean = false,
) {
    val key get() = (if (source == CanvasContentSource.APPLE_MUSIC) source.name else songId) to url
}

internal class CanvasLayers {
    var ready by mutableStateOf(emptySet<Pair<String, String>>())
    var failed by mutableStateOf(emptySet<Pair<String, String>>())
    private var active by mutableStateOf<CanvasLayer?>(null)
    private var outgoing by mutableStateOf<CanvasLayer?>(null)

    val isVisible: Boolean
        get() = active?.key in ready || outgoing?.key in ready

    fun hasPresented(layer: CanvasLayer?): Boolean =
        layer != null && layer.key !in failed && (layer.key in ready || active?.key == layer.key)

    fun shouldRender(
        current: CanvasLayer?,
        contentState: PlayerContentState,
    ): Boolean = contentState.isSettled || (contentState.isVisible && hasPresented(current))

    fun updateCurrent(current: CanvasLayer?) {
        if (active?.key != current?.key) {
            if (current == null || current.key in ready) {
                outgoing = active?.takeIf { it.key in ready }
                active = current
            } else if (active?.key?.first != current.key.first) {
                active = null
            }
        }
    }

    fun select(
        song: SongUiModel?,
        platform: PlayerPlatform,
        failedUrls: Set<String> = emptySet(),
        preferTall: Boolean = false,
    ): CanvasLayer? {
        song ?: return null
        val owners = setOf(song.id, CanvasContentSource.APPLE_MUSIC.name)
        val allFailedUrls = failedUrls + failed.filter { it.first in owners }.map { it.second }
        val appleUrl =
            song.appleMusicTallAnimatedCoverUrl?.takeIf { preferTall && it !in allFailedUrls } ?: song.appleMusicAnimatedCoverUrl
        val url =
            selectAnimatedCoverUrl(
                canvasUrl = song.spotifyAnimatedCoverUrl,
                musicVideoUrl = song.musicVideoCanvas?.url,
                animatedCoverUrl = appleUrl,
                canvasState = song.canvasState,
                pendingSources = song.pendingCanvasSources,
                canvasEnabled = Settings.shared.isCanvasEnabled,
                animatedCoversEnabled = Settings.shared.enableAnimatedCovers,
                failedUrls = allFailedUrls,
                contentOrder = CanvasContentSource.parseOrder(Settings.shared.canvasContentOrder),
                enabledSources =
                    CanvasContentSource.parseEnabled(Settings.shared.canvasEnabledSources).let {
                        if (Settings.shared.musicVideoPlaybackEnabled) it else it - CanvasContentSource.YOUTUBE_MUSIC_VIDEO
                    },
            ) ?: return null
        val video = song.musicVideoCanvas?.takeIf { it.url == url }
        val cacheKey =
            when (url) {
                video?.url -> {
                    video.cacheKey
                }

                song.spotifyAnimatedCoverUrl -> {
                    platform.canvasCacheKey(song.id, CanvasContentSource.SPOTIFY_CANVAS, "")
                }

                else -> {
                    platform.canvasCacheKey(
                        song.albumId ?: song.id,
                        CanvasContentSource.APPLE_MUSIC,
                        animatedCoverCacheQuality(Settings.shared.animatedCoverResolution, url == song.appleMusicTallAnimatedCoverUrl),
                    )
                }
            }
        val source = animatedArtworkSource(url, song.spotifyAnimatedCoverUrl, song.musicVideoCanvas?.url)
        return CanvasLayer(song.id, url, cacheKey, video, source, tall = url == song.appleMusicTallAnimatedCoverUrl)
    }

    @Composable
    fun Render(
        current: CanvasLayer?,
        playing: Boolean,
        modifier: Modifier = Modifier,
        onFrame: ((ImageBitmap?) -> Unit)? = null,
        onError: (CanvasLayer) -> Unit = {},
    ) {
        updateCurrent(current)
        val fading = outgoing
        val retained = active?.takeUnless { it.key == current?.key || it.key == fading?.key }
        LaunchedEffect(fading?.key) {
            delay(CANVAS_CROSSFADE_DURATION_MS.toLong())
            outgoing = null
        }
        Box(modifier) {
            listOfNotNull(
                current,
                retained,
                fading,
            ).distinctBy { it.key }.forEach { layer ->
                key(layer.key) {
                    DisposableEffect(Unit) { onDispose { ready = ready - layer.key } }
                    val fade by animateFloatAsState(
                        if (layer.key in ready && (layer.key == current?.key || layer.key == retained?.key)) 1f else 0f,
                        tween(CANVAS_CROSSFADE_DURATION_MS),
                    )
                    AnimatedCoverVideo(
                        url = layer.url,
                        cacheKey = layer.cacheKey,
                        videoBytes = layer.video?.videoBytes,
                        clips = layer.video?.clips.orEmpty(),
                        playbackResource = layer.video?.resource,
                        headers =
                            layer.video
                                ?.resource
                                ?.headers
                                .orEmpty(),
                        playing = playing,
                        onFrame = if (layer.key == current?.key) onFrame else null,
                        onReadyChanged = {
                            ready = if (it) ready + layer.key else ready - layer.key
                            if (!it && layer.key == current?.key) onFrame?.invoke(null)
                        },
                        onError = {
                            failed = failed + layer.key
                            if (layer.key == current?.key) onFrame?.invoke(null)
                            onError(layer)
                        },
                        modifier = Modifier.fillMaxSize().graphicsLayer { alpha = fade },
                    )
                }
            }
        }
    }
}

internal class PlayerArtworkHandoff {
    var url by mutableStateOf<String?>(null)
        private set
    val artwork = MutableStateFlow<PlayerTrackArtwork?>(null)

    fun expect(url: String?) {
        if (this.url != url) {
            this.url = url
            artwork.value = null
        }
    }

    fun publish(artwork: PlayerTrackArtwork) {
        if (artwork.url == url) this.artwork.value = artwork
    }
}

internal val LocalPlayerArtworkHandoff = compositionLocalOf<PlayerArtworkHandoff?> { null }

@Composable
internal fun ShareMiniPlayerArtwork(
    url: String?,
    result: SuccessResult?,
) {
    val handoff = LocalPlayerArtworkHandoff.current ?: return
    val expectedUrl = handoff.url
    LaunchedEffect(handoff, url, result, expectedUrl) {
        if (url != null && url == expectedUrl && result != null && miniPlayerArtworkMatches(url, result.request.data as? String)) {
            val image = result.image
            val artwork = withContext(Dispatchers.IO) { PlayerTrackArtwork(url, image, image.toImageBitmap()) }
            handoff.publish(artwork)
        }
    }
}

internal fun miniPlayerArtworkMatches(
    url: String?,
    loadedUrl: String?,
): Boolean =
    url != null && loadedUrl != null &&
        bucketedArtworkUrl(videoArtworkFallbackUrl(url) ?: url, 1) == bucketedArtworkUrl(videoArtworkFallbackUrl(loadedUrl) ?: loadedUrl, 1)

internal fun Flow<PlayerTrackPresentation>.withMiniPlayerArtwork(previews: Flow<PlayerTrackArtwork?>): Flow<PlayerTrackPresentation> =
    combine(previews) { presentation, preview ->
        if (presentation.artwork.bitmap == null && presentation.artwork.image == null &&
            preview != null && preview.url == presentation.song?.displayThumbnail
        ) {
            presentation.copy(artwork = preview)
        } else {
            presentation
        }
    }

internal fun shouldEnableArtworkSwipe(
    enabled: Boolean,
    isTv: Boolean,
    touchExplorationEnabled: Boolean,
): Boolean = enabled && !isTv && !touchExplorationEnabled

internal fun artworkSwipeThresholdPx(
    widthPx: Float,
    sensitivity: Float,
): Float = widthPx * (0.42f - sensitivity.coerceIn(0f, 100f) * 0.0024f)

fun shouldShowMusicVideoSurface(
    isVideoModeActive: Boolean,
    isVideoViewerVisible: Boolean,
    hasVideo: Boolean,
    presentationAllowed: Boolean = true,
): Boolean = presentationAllowed && isVideoModeActive && isVideoViewerVisible && hasVideo

internal fun shouldShowPlayerLoadingScreen(
    isPlaybackLoading: Boolean,
    hasVisibleVideoTransitionIndicator: Boolean,
): Boolean = isPlaybackLoading && !hasVisibleVideoTransitionIndicator

internal sealed interface PlayerBackgroundTransition {
    data class Animate(
        val artworkUrl: String,
    ) : PlayerBackgroundTransition

    data class Snap(
        val artworkUrl: String,
    ) : PlayerBackgroundTransition

    data class Seek(
        val artworkUrl: String,
        val fraction: Float,
    ) : PlayerBackgroundTransition
}

internal fun playerBackgroundTransition(
    thumbnailUrl: String,
    targetUrl: String,
    crossfade: PlayerArtworkCrossfade,
): PlayerBackgroundTransition {
    val nextUrl = crossfade.nextArtworkUrl
    return when {
        nextUrl != null && nextUrl != thumbnailUrl -> PlayerBackgroundTransition.Seek(nextUrl, crossfade.progress.coerceIn(0f, 1f))
        thumbnailUrl == targetUrl -> PlayerBackgroundTransition.Snap(thumbnailUrl)
        else -> PlayerBackgroundTransition.Animate(thumbnailUrl)
    }
}

internal fun retainPlayerBackgroundArtwork(
    url: String,
    prepared: PlayerTrackArtwork?,
    retained: PlayerTrackArtwork?,
): PlayerTrackArtwork? = prepared?.takeIf { it.url == url } ?: retained?.takeIf { it.url == url }

internal data class PlayerContentState(
    val isVisible: Boolean,
    val isSettled: Boolean,
    val isActive: Boolean,
    val isPositionActive: Boolean,
)

internal fun resolvePlayerContentState(
    isContentVisible: Boolean,
    isSettledExpanded: Boolean,
    isScreenVisible: Boolean,
    isInPipMode: Boolean,
): PlayerContentState {
    val visible = isContentVisible && !isInPipMode
    val settled = visible && isSettledExpanded
    return PlayerContentState(visible, settled, settled && isScreenVisible, visible && isScreenVisible)
}

internal val LocalPlayerPositionActive = compositionLocalOf { true }
internal val LocalPlayerContentActive = compositionLocalOf { true }
internal val LocalPlayerBackgroundAnimating = compositionLocalOf { true }

@Composable
internal fun <T> StateFlow<T>.collectWhilePlayerActive(active: Boolean = LocalPlayerContentActive.current): State<T> =
    key(this, active) {
        produceState(value) {
            if (active) collect { value = it }
        }
    }

fun interpolatePlayerGradientColor(
    start: Color,
    stop: Color,
    fraction: Float,
): Color =
    Color(
        red = start.red + fraction * (stop.red - start.red),
        green = start.green + fraction * (stop.green - start.green),
        blue = start.blue + fraction * (stop.blue - start.blue),
        alpha = start.alpha + fraction * (stop.alpha - start.alpha),
    )

internal enum class PlayerLayoutMode {
    PORTRAIT,
    LANDSCAPE,
}

internal fun playerLayoutMode(
    width: Dp,
    height: Dp,
): PlayerLayoutMode =
    if (width > height && width >= 600.dp && height >= 320.dp) {
        PlayerLayoutMode.LANDSCAPE
    } else {
        PlayerLayoutMode.PORTRAIT
    }

data class PlayerArtworkCrossfade(
    val nextArtworkUrl: String? = null,
    val progressProvider: () -> Float = { 0f },
) {
    val progress: Float get() = progressProvider()
}

@Stable
interface PlayerPlatform {
    val supportsPictureInPicture: Boolean
    val supportsVideoPlayback: Boolean
    val supportsCasting: Boolean

    fun canvasCacheKey(
        songId: String,
        source: CanvasContentSource,
        quality: String,
    ): String? = null

    @Composable
    fun isListenTogetherGuest(): Boolean

    @Composable
    fun isDeviceConnectActive(): Boolean

    @Composable
    fun isTouchExplorationEnabled(): Boolean

    @Composable
    fun artworkCrossfade(currentSongId: String?): PlayerArtworkCrossfade

    @Composable
    fun rememberCastDialogLauncher(onShowCastDialog: () -> Unit): () -> Unit

    @Composable
    fun PlayerWindowEffects(
        hideSystemBars: Boolean,
        lockLandscape: Boolean,
        lightStatusBars: Boolean?,
    )

    fun enterPictureInPicture(
        isPlaying: Boolean,
        hasVideo: Boolean,
    )

    @Composable
    fun MusicVideoSurface(
        modifier: Modifier,
        cornerRadius: Dp,
        fillContainer: Boolean,
        showControls: Boolean,
        useSurfaceView: Boolean,
        onFullscreenClick: (() -> Unit)?,
        onPiPClick: (() -> Unit)?,
    )

    @Composable
    fun AnimatedCoverVideo(
        url: String,
        headers: Map<String, String>,
        playbackResource: PlaybackResource?,
        cacheKey: String?,
        videoBytes: ByteArray?,
        clips: List<YouTubeCanvasClip>,
        playing: Boolean,
        onError: (() -> Unit)?,
        onReadyChanged: ((Boolean) -> Unit)?,
        onFrame: ((ImageBitmap?) -> Unit)?,
        modifier: Modifier,
    )

    @Composable
    fun PlayerMenu(
        viewModel: PlayerViewModel,
        onDismiss: () -> Unit,
        onNavigateToAlbum: (String) -> Unit,
        onNavigateToArtist: (String) -> Unit,
        onNavigateToListenTogether: () -> Unit,
        onShowSongDetails: () -> Unit,
        extraActions: List<PlayerMenuAction>,
    )

    @Composable
    fun SongDetailsSheet(
        viewModel: PlayerViewModel,
        onDismiss: () -> Unit,
    )

    @Composable
    fun lyricsShareAction(viewModel: PlayerViewModel): ((String) -> Unit)? = null

    @Composable
    fun LyricsMenu(
        viewModel: PlayerViewModel,
        onDismiss: () -> Unit,
        onShowLyricsOffset: () -> Unit,
    )

    @Composable
    fun DeviceConnectSheet(
        onDismiss: () -> Unit,
        onNavigateToIntegrations: () -> Unit,
    )

    @Composable
    fun ModalSheet(
        onDismissRequest: () -> Unit,
        sheetMaxWidth: Dp,
        dragHandle: @Composable () -> Unit,
        content: @Composable ColumnScope.() -> Unit,
    )

    @Composable
    fun downloadedSongIds(): Set<String>

    @Composable
    fun rememberSongDownloader(): (List<SongItem>) -> Unit

    @Composable
    fun rememberPlaylistAdder(): (List<SongItem>) -> Unit

    @Composable
    fun QueueMenu(
        song: SongItem,
        durationText: String?,
        isLiked: Boolean,
        onDismiss: () -> Unit,
        onRemoveFromQueue: (() -> Unit)?,
        onPlayNext: () -> Unit,
        onStartRadio: () -> Unit,
        onAddToQueue: () -> Unit,
        onLike: () -> Unit,
        onGoToAlbum: (() -> Unit)?,
        onGoToArtist: (String) -> Unit,
        onShare: () -> Unit,
        onAltShare: (() -> Unit)? = null,
        onDownload: () -> Unit,
        onNavigateToListenTogether: () -> Unit,
    )

    fun prepareListenTogetherQueueImport(
        title: String,
        songs: List<SongItem>,
    )
}

val LocalPlayerPlatform = staticCompositionLocalOf<PlayerPlatform> { error("No PlayerPlatform provided") }

@Composable
internal fun AnimatedCoverVideo(
    url: String,
    modifier: Modifier = Modifier,
    headers: Map<String, String> = emptyMap(),
    playbackResource: PlaybackResource? = null,
    cacheKey: String? = null,
    videoBytes: ByteArray? = null,
    clips: List<YouTubeCanvasClip> = emptyList(),
    playing: Boolean = true,
    onError: (() -> Unit)? = null,
    onReadyChanged: ((Boolean) -> Unit)? = null,
    onFrame: ((ImageBitmap?) -> Unit)? = null,
) {
    LocalPlayerPlatform.current.AnimatedCoverVideo(
        url = url,
        headers = headers,
        playbackResource = playbackResource,
        cacheKey = cacheKey,
        videoBytes = videoBytes,
        clips = clips,
        playing = playing && LocalPlayerContentActive.current,
        onError = onError,
        onReadyChanged = onReadyChanged,
        onFrame = onFrame,
        modifier = modifier,
    )
}

internal data class PlayerTrackArtwork(
    val url: String?,
    val image: Image? = null,
    val bitmap: ImageBitmap? = null,
)

internal data class PlayerTrackPresentation(
    val song: SongUiModel? = null,
    val artwork: PlayerTrackArtwork = PlayerTrackArtwork(null),
    val isArtworkLoading: Boolean = false,
)

internal val LocalPlayerTrackArtwork = compositionLocalOf<PlayerTrackArtwork?> { null }

internal fun playerArtworkRequestSize(
    windowSize: IntSize,
    thumbnailStyle: PlayerThumbnailStyle,
    isFullscreen: Boolean,
): IntSize {
    if (isFullscreen || thumbnailStyle != PlayerThumbnailStyle.COMPACT) return windowSize
    val edge = minOf(windowSize.width, windowSize.height)
    return IntSize(edge, edge)
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<SongUiModel?>.withPlayerTrackArtwork(
    initialArtwork: PlayerTrackArtwork = PlayerTrackArtwork(null),
    load: suspend (String) -> PlayerTrackArtwork,
): Flow<PlayerTrackPresentation> {
    var fallback: PlayerTrackArtwork? = initialArtwork
    val artwork =
        map { it?.displayThumbnail }.distinctUntilChanged().mapLatest { url ->
            if (url.isNullOrBlank()) {
                PlayerTrackArtwork(url)
            } else {
                try {
                    load(url)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    PlayerTrackArtwork(url)
                }
            }
        }
    return combine(this, artwork.onStart { emit(PlayerTrackArtwork(fallback?.url)) }) { song, loaded ->
        val replacement = loaded.takeIf { it.url == song?.displayThumbnail && (it.image != null || it.bitmap != null) }
        if (replacement != null || fallback?.url != song?.displayThumbnail) fallback = null
        val matchingArtwork =
            replacement
                ?: fallback
                ?: PlayerTrackArtwork(song?.displayThumbnail)
        PlayerTrackPresentation(song, matchingArtwork, isArtworkLoading = loaded.url != song?.displayThumbnail)
    }.distinctUntilChanged()
}

internal fun Flow<PlayerTrackPresentation>.retainWhileArtworkLoads(
    initialPresentation: PlayerTrackPresentation = PlayerTrackPresentation(),
): Flow<PlayerTrackPresentation> {
    var previous = initialPresentation
    return map { incoming ->
        val hasPreviousArtwork = previous.artwork.image != null || previous.artwork.bitmap != null
        val hasIncomingArtwork = incoming.artwork.image != null || incoming.artwork.bitmap != null
        if (incoming.song != null && incoming.isArtworkLoading && !hasIncomingArtwork && hasPreviousArtwork) {
            previous
        } else {
            incoming.also { previous = it }
        }
    }.distinctUntilChanged()
}

@Composable
internal fun rememberPlayerTrackPresentation(
    songs: Flow<SongUiModel?>,
    size: IntSize,
    adjacentArtworkUrls: List<String>,
    isScreenVisible: Boolean,
): PlayerTrackPresentation {
    val context = LocalPlatformContext.current
    val handoff = LocalPlayerArtworkHandoff.current
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = isScreenVisible && lifecycleState == Lifecycle.State.RESUMED
    val presentation by produceState(PlayerTrackPresentation(), songs, context, size, active, handoff) {
        if (active) {
            songs
                .withPlayerTrackArtwork(initialArtwork = value.artwork) { url ->
                    withContext(Dispatchers.IO) {
                        val request =
                            ImageRequest
                                .Builder(context)
                                .data(url)
                                .size(size.width.coerceAtLeast(1), size.height.coerceAtLeast(1))
                                .scale(Scale.FILL)
                                .configurePreparedArtwork()
                                .build()
                        val image = (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image
                        PlayerTrackArtwork(url, image, image?.toImageBitmap())
                    }
                }.onEach { handoff?.expect(it.song?.displayThumbnail) }
                .let { presentations -> if (handoff != null) presentations.withMiniPlayerArtwork(handoff.artwork) else presentations }
                .retainWhileArtworkLoads(initialPresentation = value)
                .collect { value = it }
        }
    }
    val request =
        remember(context, presentation.artwork.url, size) {
            ImageRequest
                .Builder(context)
                .data(presentation.artwork.url)
                .size(size.width.coerceAtLeast(1), size.height.coerceAtLeast(1))
                .scale(Scale.FILL)
                .configurePreparedArtwork()
                .build()
        }
    PrefetchPlayerArtwork(request, size, adjacentArtworkUrls.takeIf { active }.orEmpty())
    return presentation
}

internal fun clampSubtitleOffset(
    offset: IntOffset,
    viewport: IntSize,
    subtitle: IntSize,
): IntOffset {
    val horizontalSpace = (viewport.width - subtitle.width).coerceAtLeast(0)
    val verticalSpace = (viewport.height - subtitle.height).coerceAtLeast(0)
    return IntOffset(
        offset.x.coerceIn(-horizontalSpace / 2, horizontalSpace - horizontalSpace / 2),
        offset.y.coerceIn(-verticalSpace, 0),
    )
}

internal data class TvQueueMovement(
    val enabled: Boolean = false,
    val grabbedEntryKey: Long? = null,
) {
    fun grab(entryKey: Long) = TvQueueMovement(enabled = true, grabbedEntryKey = entryKey)

    fun place() = copy(grabbedEntryKey = null)

    fun reconcile(entryKeys: List<Long>): TvQueueMovement = if (grabbedEntryKey != null && grabbedEntryKey !in entryKeys) place() else this

    fun target(
        entryKeys: List<Long>,
        direction: Int,
    ): Long? {
        if (!enabled || grabbedEntryKey == null || (direction != -1 && direction != 1)) return null
        val index = entryKeys.indexOf(grabbedEntryKey)
        return if (index >= 0) entryKeys.getOrNull(index + direction) else null
    }
}
