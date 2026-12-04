package com.metrolist.android.playback

import android.Manifest
import android.annotation.SuppressLint
import android.app.ForegroundServiceStartNotAllowedException
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioDeviceInfo
import android.media.AudioRouting
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.util.LruCache
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.VideoSize
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutput
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioOutput
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaNotification
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import coil3.ImageLoader
import coil3.imageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.metrolist.android.App
import com.metrolist.android.MainActivity
import com.metrolist.android.R
import com.metrolist.android.constants.MediaSessionConstants
import com.metrolist.android.deviceconnect.AndroidDeviceConnect
import com.metrolist.android.deviceconnect.canUseDeviceConnectTrack
import com.metrolist.android.deviceconnect.requiresDeviceConnectTrackReload
import com.metrolist.android.deviceconnect.toDeviceConnectRepeatMode
import com.metrolist.android.deviceconnect.toPlayerRepeatMode
import com.metrolist.android.listentogether.AndroidListenTogetherManager
import com.metrolist.android.models.PersistPlayerState
import com.metrolist.android.models.PersistRadioQueueChip
import com.metrolist.android.models.PlaybackPersistenceWriter
import com.metrolist.android.models.decodePersistPlayerState
import com.metrolist.android.ui.player.CanvasCache
import com.metrolist.android.ui.player.canvasCacheIdentity
import com.metrolist.android.ui.player.prepareCanvasClips
import com.metrolist.android.ui.theme.PlayerColorExtractor
import com.metrolist.android.utils.artworkUiVisible
import com.metrolist.android.viewmodels.loadOrderedCachedSongs
import com.metrolist.android.widget.WidgetState
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.shared.api.PlaylistPage
import com.metrolist.shared.api.PlaylistSongAlreadyPresentException
import com.metrolist.shared.api.YouTubeRepository
import com.metrolist.shared.api.artwork.CanvasContentSource
import com.metrolist.shared.api.artwork.DirectCanvasProvider
import com.metrolist.shared.api.artwork.animatedCoverCacheQuality
import com.metrolist.shared.api.artwork.youtubeCanvasSeekPrerollMs
import com.metrolist.shared.api.musicvideo.CounterpartPositionMap
import com.metrolist.shared.api.musicvideo.MusicTrackResult
import com.metrolist.shared.api.musicvideo.MusicVideoResolver
import com.metrolist.shared.api.musicvideo.MusicVideoResult
import com.metrolist.shared.api.shouldLoadPlaylistPage
import com.metrolist.shared.auth.hasSupportedYouTubeAuthCookie
import com.metrolist.shared.cast.CastDevice
import com.metrolist.shared.cast.CastState
import com.metrolist.shared.cast.forQueueEntry
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.entities.CachedAudioEntity
import com.metrolist.shared.db.entities.KIND_DOWNLOAD
import com.metrolist.shared.db.entities.PlaylistEntity
import com.metrolist.shared.db.entities.toSongItem
import com.metrolist.shared.db.refreshHistoryPlaylist
import com.metrolist.shared.deviceconnect.DcLocalPlaybackState
import com.metrolist.shared.deviceconnect.DcPlaybackAction
import com.metrolist.shared.deviceconnect.DcPlaybackCommand
import com.metrolist.shared.deviceconnect.DcPlaybackSnapshot
import com.metrolist.shared.deviceconnect.DcRepeatMode
import com.metrolist.shared.deviceconnect.DcScrobbleSession
import com.metrolist.shared.deviceconnect.DcSyncError
import com.metrolist.shared.deviceconnect.DeviceConnectManager
import com.metrolist.shared.deviceconnect.DeviceConnectPlaybackPort
import com.metrolist.shared.discord.DiscordRpcManager
import com.metrolist.shared.equalizer.AudioSpectrumMeter
import com.metrolist.shared.equalizer.EqualizerConfiguration
import com.metrolist.shared.equalizer.EqualizerProfile
import com.metrolist.shared.equalizer.EqualizerProfiles
import com.metrolist.shared.equalizer.MAX_AUDIO_BOOST_DB
import com.metrolist.shared.equalizer.MIN_AUDIO_PREAMP_DB
import com.metrolist.shared.equalizer.ParametricEqualizer
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.error_unknown
import com.metrolist.shared.generated.resources.music_track_unavailable
import com.metrolist.shared.generated.resources.music_video_not_found
import com.metrolist.shared.generated.resources.music_video_unavailable
import com.metrolist.shared.generated.resources.playback_unable_to_play_queued_track
import com.metrolist.shared.generated.resources.playlist_unavailable
import com.metrolist.shared.listentogether.ListenTogetherConnectionState
import com.metrolist.shared.model.AlbumItem
import com.metrolist.shared.model.AlbumTiny
import com.metrolist.shared.model.ArtistItem
import com.metrolist.shared.model.ArtistTiny
import com.metrolist.shared.model.PlaylistItem
import com.metrolist.shared.model.RadioQueueChip
import com.metrolist.shared.model.RadioQueuePage
import com.metrolist.shared.model.RadioRecommendationHistory
import com.metrolist.shared.model.SearchFilter
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.YTItem
import com.metrolist.shared.model.buildRadioQueueRecommendations
import com.metrolist.shared.model.canSwitchToAudioTrack
import com.metrolist.shared.model.indexOfPlaylistOccurrence
import com.metrolist.shared.model.isLive
import com.metrolist.shared.model.isPodcast
import com.metrolist.shared.model.isVideoSong
import com.metrolist.shared.model.playlistOccurrenceIdentity
import com.metrolist.shared.model.selectRadioQueueChip
import com.metrolist.shared.playback.ListeningHistoryClock
import com.metrolist.shared.playback.MusicQueue
import com.metrolist.shared.playback.MusicQueueEntry
import com.metrolist.shared.playback.MusicQueueSnapshot
import com.metrolist.shared.playback.MusicQueueState
import com.metrolist.shared.playback.PlaybackCrossfadeController
import com.metrolist.shared.playback.PlaybackFailure
import com.metrolist.shared.playback.PlaybackFailureCategory
import com.metrolist.shared.playback.PlaybackRecoveryAction
import com.metrolist.shared.playback.PlaybackRecoveryBudget
import com.metrolist.shared.playback.PlaybackRecoveryPolicy
import com.metrolist.shared.playback.PlaybackSeekSource
import com.metrolist.shared.playback.PlayerSession
import com.metrolist.shared.playback.QUEUE_SOURCE_ADDED_MANUALLY
import com.metrolist.shared.playback.QUEUE_SOURCE_AUTO_MIX
import com.metrolist.shared.playback.QUEUE_SOURCE_RECOMMENDED
import com.metrolist.shared.playback.QueuePlaybackRequest
import com.metrolist.shared.playback.QueueRemoval
import com.metrolist.shared.playback.SeekableMediaSource
import com.metrolist.shared.playback.SleepTimerController
import com.metrolist.shared.playback.SleepTimerPlayer
import com.metrolist.shared.playback.SleepTimerState
import com.metrolist.shared.playback.ffmpeg.DirectPlaybackCache
import com.metrolist.shared.playback.ffmpeg.SabrInputStream
import com.metrolist.shared.playback.findPlaybackHttpStatusCode
import com.metrolist.shared.playback.isAutoMixQueueSource
import com.metrolist.shared.playback.isRecommendationGeneratedQueueSource
import com.metrolist.shared.playback.isRecommendedQueueSource
import com.metrolist.shared.playback.normalizationBoostPcm16
import com.metrolist.shared.playback.playbackCrossfadeDurationMs
import com.metrolist.shared.playback.playbackCrossfadeGains
import com.metrolist.shared.playback.playbackCrossfadeProgress
import com.metrolist.shared.playback.shouldPlayAfterSongChange
import com.metrolist.shared.playback.songsShareAlbum
import com.metrolist.shared.playlist.addSongToStoredPlaylist
import com.metrolist.shared.scrobble.ScrobbleManager
import com.metrolist.shared.settings.AnimatedCoverResolution
import com.metrolist.shared.settings.ArtistNameAliases
import com.metrolist.shared.settings.AutomotiveAutoPlaylist
import com.metrolist.shared.settings.AutomotivePinnedPlaylist
import com.metrolist.shared.settings.AutomotivePinnedPlaylistPlaybackMode
import com.metrolist.shared.settings.AutomotivePlaylistSource
import com.metrolist.shared.settings.AutomotiveSongPlaybackMode
import com.metrolist.shared.settings.BlockedContent
import com.metrolist.shared.settings.MusicVideoQuality
import com.metrolist.shared.settings.ResumeOnOpenMode
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.settings.SongBlockSnapshot
import com.metrolist.shared.settings.YouTubeCanvasMode
import com.metrolist.shared.settings.displayName
import com.metrolist.shared.settings.getAutomotivePinnedPlaylists
import com.metrolist.shared.state.GlobalYouTube
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.state.SongLikeState
import com.metrolist.shared.state.SongMetadataState
import com.metrolist.shared.ui.components.libraryArtwork
import com.metrolist.shared.ui.playback.PlaybackController
import com.metrolist.shared.ui.playback.PlaybackUiState
import com.metrolist.shared.ui.theme.DefaultThemeColor
import com.metrolist.shared.utils.Logger
import com.metrolist.shared.utils.canonicalArtworkUrl
import com.metrolist.shared.utils.normalizePlaybackTempo
import com.metrolist.shared.utils.retainedArtworkUrl
import com.metrolist.shared.utils.retainedArtworkUrlCandidates
import com.metrolist.shared.viewmodels.PlayerArtworkColors
import com.metrolist.shared.viewmodels.PlayerPlatformServices
import com.metrolist.shared.viewmodels.PlayerViewModel.MusicVideoCanvas
import com.metrolist.shared.youtube.extraction.models.automaticVideoMaxHeight
import com.metrolist.shared.youtube.playback.PlaybackBandwidthMeter
import com.metrolist.shared.youtube.playback.PlaybackEventKind
import com.metrolist.shared.youtube.playback.PlaybackEventLog
import com.metrolist.shared.youtube.playback.PlaybackNetworkStateStore
import com.metrolist.shared.youtube.playback.PlaybackResource
import com.metrolist.shared.youtube.playback.StreamResolver
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.text.Normalizer
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okio.ByteString.Companion.encodeUtf8
import org.jetbrains.compose.resources.getString
import org.koin.core.context.GlobalContext
import timber.log.Timber

internal fun shouldClearPersistedPlaybackForAppliedQueue(queue: MusicQueueSnapshot): Boolean = queue.displayedItems.isEmpty()

internal fun shouldClearPersistedPlaybackForControllerState(
    previous: DcLocalPlaybackState?,
    next: DcLocalPlaybackState?,
    provisional: Boolean,
    provisionalClearPending: Boolean,
): Boolean {
    if (next == null || provisional || next.queue.displayedItems.isNotEmpty()) return false
    // The first confirmed empty state can arrive without a provisional callback, such as when a port
    // reattaches to an already empty canonical queue and replaces the restored local queue.
    return provisionalClearPending || previous == null || previous.queue.displayedItems.isNotEmpty()
}

internal class AndroidDeviceConnectPlayback(
    private val player: AndroidPlaybackPlayer,
    private val queue: AndroidQueueCoordinator,
    private val video: AndroidVideoModeController,
    private val transitions: AndroidQueueTransitions,
    private val scrobbleManager: ScrobbleManager,
    private val history: AndroidListeningHistory,
    private val repeatMode: MutableStateFlow<Int>,
    private val shuffleModeEnabled: MutableStateFlow<Boolean>,
    private val fetchPlaybackResource: suspend (SongItem, Boolean) -> PlaybackResource?,
    private val isCasting: () -> Boolean,
    private val onSave: () -> Unit,
    private val onQueueCleared: () -> Unit,
    private val onDiscordUpdate: () -> Unit,
) {
    var playbackReleased = false
        private set
    var syncTargetLoaded = true
        private set

    fun onLocalTrackLoaded() {
        syncTargetLoaded = true
    }

    private var controllerPlayback: DcLocalPlaybackState? = null
    private var provisionalControllerClearPending = false
    private var appliedSyncSessionId: String? = null
    private var appliedSyncTrackRevision: Long? = null
    val port: DeviceConnectPlaybackPort =
        object : DeviceConnectPlaybackPort {
            @Volatile private var pendingExplicitRadioRequest = false
            private var explicitRadioBootstrapPending = false

            override fun onExplicitRadioRequest() {
                pendingExplicitRadioRequest = true
            }

            override val canStartDefaultPlayback: Boolean get() = !isCasting()

            override suspend fun snapshot(): DcLocalPlaybackState =
                withContext(Dispatchers.Main.immediate) {
                    check(!playbackReleased)
                    controllerPlayback?.let { return@withContext it.copy(positionMs = player.getRealtimePositionMs()) }
                    DcLocalPlaybackState(
                        queue = player.queueSnapshots.value,
                        title = queue.queueTitle.value,
                        repeatMode = repeatMode.value.toDeviceConnectRepeatMode(),
                        playing = player.wantsPlayback,
                        positionMs = player.getRealtimePositionMs(),
                        durationMs = player.duration.value,
                        speed = player.playbackSpeed(),
                        pitch = player.playbackPitch.value,
                        volume = player.volume.value,
                        ready =
                            player.isReady && syncTargetLoaded &&
                                player.currentSong.value?.id ==
                                player.songQueue.value
                                    .getOrNull(player.currentMediaItemIndex.value)
                                    ?.id,
                        finite = queue.isFiniteQueue,
                        explicitRadioQueue = queue.explicitRadioQueue,
                        recommendationsLocked = queue.recommendationsLocked,
                        scrobbleSession = scrobbleManager.session(),
                    )
                }

            override suspend fun apply(
                snapshot: DcPlaybackSnapshot,
                positionMs: Long,
                shouldCommit: () -> Boolean,
            ) = withContext(Dispatchers.Main.immediate) {
                if (playbackReleased || !shouldCommit()) return@withContext
                val desired = snapshot.playback
                val desiredQueue = desired.queue
                val song = desiredQueue.displayedItems.getOrNull(desiredQueue.currentIndex)
                val previousQueue = player.queueSnapshot()
                val trackChanged =
                    requiresDeviceConnectTrackReload(
                        currentSongId = player.currentSong.value?.id,
                        currentResourceId = player.currentPlaybackResource.value?.let { it.musicVideoId ?: it.videoId },
                        previousQueue = previousQueue,
                        snapshot = snapshot,
                        appliedSessionId = appliedSyncSessionId,
                        appliedTrackRevision = appliedSyncTrackRevision,
                        targetLoaded = syncTargetLoaded,
                    )
                if (trackChanged) syncTargetLoaded = false
                val startedAt = SystemClock.elapsedRealtime()

                fun targetPosition(): Long {
                    val elapsed = if (desired.playing) ((SystemClock.elapsedRealtime() - startedAt) * desired.speed).toLong() else 0L
                    val target = (positionMs + elapsed).coerceAtLeast(0L)
                    return desired.durationMs.takeIf { it > 0L }?.let { target.coerceAtMost(it) } ?: target
                }
                transitions.cancelNextTrackPreload()
                val seedId = desiredQueue.originalItems.firstOrNull()?.id
                val startsExplicitRadio =
                    desired.explicitRadioQueue && desiredQueue.displayedItems.size == 1 &&
                        (pendingExplicitRadioRequest || !queue.explicitRadioQueue || appliedSyncSessionId != snapshot.sessionId)
                pendingExplicitRadioRequest = false
                if (AndroidDeviceConnect.manager.remote.isFollowing || desired.finite != queue.isFiniteQueue ||
                    seedId != queue.recommendationSeedSongId || desired.explicitRadioQueue != queue.explicitRadioQueue ||
                    startsExplicitRadio
                ) {
                    queue.resetQueueSession(seedId, desired.title, desired.finite)
                    explicitRadioBootstrapPending = startsExplicitRadio
                }
                queue.setExplicitRadioQueue(desired.explicitRadioQueue)
                queue.setTitle(desired.title)
                queue.applyRemoteRecommendationLock(desired.recommendationsLocked)
                repeatMode.value = desired.repeatMode.toPlayerRepeatMode()
                if (trackChanged || previousQueue != desiredQueue) player.restoreQueue(desiredQueue, currentTrackChanged = trackChanged)
                shuffleModeEnabled.value = player.isShuffleEnabled
                player.setPlaybackSpeed(desired.speed)
                desired.pitch?.let(player::setPlaybackPitch)
                if (song != null && !canUseDeviceConnectTrack(song, AndroidDeviceConnect.manager.remote.isFollowing, trackChanged)) {
                    syncTargetLoaded = false
                    player.pause()
                    throw IOException(getString(Res.string.playback_unable_to_play_queued_track))
                }
                if (song == null) {
                    player.stop()
                } else if (trackChanged) {
                    video.clearVideoMode()
                    player.pause()
                    val wantVideo =
                        shouldRequestQueueVideo(
                            isVideoSong = song.isVideoSong,
                            videoPlaybackEnabled = Settings.shared.musicVideoPlaybackEnabled,
                        )
                    val started =
                        queue.withQueueLoading(isPlaybackLoading = true) {
                            val resource =
                                fetchPlaybackResource(song, wantVideo)
                                    ?: throw IOException(getString(Res.string.playback_unable_to_play_queued_track))
                            if (playbackReleased || !shouldCommit()) return@withQueueLoading false
                            player.prepareAndPlay(
                                song = song,
                                resource = resource,
                                positionMs = targetPosition(),
                                resumePlayback = desired.playing,
                                shouldCommit = { !playbackReleased && shouldCommit() },
                                // A paused source cannot catch a moving target; remote drift correction seeks after the swap.
                                playWhenReadyProvider = { desired.playing },
                            )
                        }
                    if (playbackReleased || !shouldCommit()) return@withContext
                    if (!started) throw IOException(getString(Res.string.playback_unable_to_play_queued_track))
                    if (desired.playing) player.resume() else player.pause()
                    val hasVideo =
                        shouldActivateQueueVideoMode(
                            videoRequested = wantVideo,
                            resolvedResourceHasVideo = player.currentPlaybackResource.value?.hasVideo == true,
                        )
                    video.onQueuePlaybackStarted(song, hasVideo, player.currentPlaybackResource.value)
                } else {
                    if (abs(player.getRealtimePositionMs() - targetPosition()) >
                        150L
                    ) {
                        player.seekTo(targetPosition(), PlaybackSeekSource("device_connect"))
                    }
                    if (desired.playing) player.resume() else player.pause()
                }
                if (playbackReleased || !shouldCommit()) return@withContext
                appliedSyncSessionId = snapshot.sessionId
                appliedSyncTrackRevision = snapshot.trackRevision
                syncTargetLoaded = true
                scrobbleManager.setReportingEnabled(
                    history.enabled,
                    song,
                    player.isPlaying.value,
                    desired.scrobbleSession,
                )
                if (!queue.isFiniteQueue && queue.recommendationBootstrapJob == null && song != null &&
                    (!desired.explicitRadioQueue || explicitRadioBootstrapPending)
                ) {
                    queue.bootstrapRecommendations(
                        queue.recommendationSeedSongId ?: song.id,
                        allowRepeatMode = desired.explicitRadioQueue,
                    )
                    explicitRadioBootstrapPending = queue.recommendationBootstrapJob == null
                }
                onSave()
                // A committed empty snapshot is an explicit clear even if the local queue was already empty.
                if (shouldClearPersistedPlaybackForAppliedQueue(desiredQueue)) onQueueCleared()
            }

            override suspend fun acknowledge(snapshot: DcPlaybackSnapshot) =
                withContext(Dispatchers.Main.immediate) {
                    if (!playbackReleased && syncTargetLoaded) {
                        appliedSyncSessionId = snapshot.sessionId
                        appliedSyncTrackRevision = snapshot.trackRevision
                    }
                }

            override suspend fun extendQueue(shouldCommit: () -> Boolean): DcLocalPlaybackState? =
                withContext(Dispatchers.Main.immediate) {
                    if (playbackReleased || !shouldCommit() || queue.isFiniteQueue ||
                        AndroidDeviceConnect.manager.remote.isFollowing
                    ) {
                        return@withContext null
                    }
                    queue.extendRadioQueue { !playbackReleased && shouldCommit() }
                    if (!playbackReleased && shouldCommit()) snapshot() else null
                }

            override suspend fun setControllerPlayback(
                playback: DcLocalPlaybackState?,
                provisional: Boolean,
            ) = withContext(Dispatchers.Main.immediate) {
                if (playbackReleased) return@withContext
                val wasController = controllerPlayback != null
                val clearsQueue =
                    shouldClearPersistedPlaybackForControllerState(
                        previous = controllerPlayback,
                        next = playback,
                        provisional = provisional,
                        provisionalClearPending = provisionalControllerClearPending,
                    )
                // A provisional empty state is meaningful even when the local queue is already empty:
                // persisted playback can still hold a queue from an earlier session.
                provisionalControllerClearPending =
                    provisional && playback?.queue?.displayedItems?.isEmpty() == true
                if (playback != null && controllerPlayback?.queue != playback.queue) {
                    transitions.cancelNextTrackPreload()
                    video.clearVideoMode()
                    queue.resetQueueSession(
                        playback.queue.originalItems
                            .firstOrNull()
                            ?.id,
                        playback.title,
                        playback.finite,
                    )
                    if (player.queueSnapshots.value != playback.queue) player.restoreQueue(playback.queue)
                    shuffleModeEnabled.value = playback.queue.isShuffled
                    syncTargetLoaded = false
                }
                if (playback != null) {
                    queue.setFiniteQueue(playback.finite)
                    queue.setExplicitRadioQueue(playback.explicitRadioQueue)
                    queue.applyRemoteRecommendationLock(playback.recommendationsLocked)
                    val seed =
                        playback.queue.displayedItems
                            .singleOrNull()
                            ?.id
                    if (seed != null && playback.explicitRadioQueue && !playback.finite && !playback.recommendationsLocked) {
                        queue.bootstrapRecommendations(seed, allowRepeatMode = true)
                    } else {
                        queue.clearPendingRadioBootstrapSeed()
                    }
                    queue.setTitle(playback.title)
                    repeatMode.value = playback.repeatMode.toPlayerRepeatMode()
                }
                controllerPlayback = playback
                player.setControllerPlayback(playback)
                if (clearsQueue) onQueueCleared()
                if (playback == null && wasController) queue.rearmAutoLoadMore()
                if (playback !=
                    null
                ) {
                    if (!provisional) onSave()
                    scrobbleManager.setReportingEnabled(false, player.currentSong.value, playback.playing, playback.scrobbleSession)
                }
            }

            override suspend fun setPlaying(playing: Boolean) =
                withContext(Dispatchers.Main.immediate) {
                    if (!playbackReleased) {
                        if (playing && syncTargetLoaded) player.resume() else player.pause()
                    }
                }

            override suspend fun setAudioOutputEnabled(enabled: Boolean) =
                withContext(Dispatchers.Main.immediate) {
                    if (!playbackReleased) player.setAudioOutputEnabled(enabled)
                }

            override suspend fun seekTo(positionMs: Long) =
                withContext(Dispatchers.Main.immediate) {
                    if (!playbackReleased) player.seekTo(positionMs, PlaybackSeekSource("device_connect"))
                }

            override suspend fun setVolume(volume: Float) =
                withContext(Dispatchers.Main.immediate) {
                    if (!playbackReleased) player.setVolume(volume)
                }

            override suspend fun setSpeed(speed: Float) =
                withContext(Dispatchers.Main.immediate) {
                    if (!playbackReleased) player.setPlaybackSpeed(speed)
                }

            override fun setExternalReportingEnabled(
                enabled: Boolean,
                session: DcScrobbleSession?,
            ) {
                val reportingChanged = history.enabled != enabled
                history.setEnabled(enabled)
                if (reportingChanged) Logger.i(REPORTING_TAG, "platform reporting enabled=$enabled")
                player.setExternalReportingEnabled(enabled)
                val song = player.currentSong.value
                scrobbleManager.setReportingEnabled(enabled, song, player.isPlaying.value, session)
                if (!enabled) DiscordRpcManager.clear() else onDiscordUpdate()
            }
        }

    fun release() {
        playbackReleased = true
    }
}

internal class AndroidListeningHistory(
    private val player: AndroidPlaybackPlayer,
    private val scope: CoroutineScope,
    private val recordPlay: suspend (SongItem, Long) -> Unit,
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
    private val writerScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private var pendingWrite: Job? = null
    private var listeningSongId: String? = null
    private var lastListeningSong: SongItem? = null
    private val listeningClock = ListeningHistoryClock(nowMs)
    private var listeningIsPlaying: Boolean = false

    private val reportingEnabledState = MutableStateFlow(true)
    val reportingEnabled = reportingEnabledState.asStateFlow()

    @Volatile
    var enabled = true
        private set

    fun setEnabled(value: Boolean) {
        if (enabled == value) return
        enabled = value
        reportingEnabledState.value = value
        if (!value) {
            listeningSongId = null
            lastListeningSong = null
            listeningClock.reset()
            listeningIsPlaying = false
        } else {
            val song = player.currentSong.value
            listeningSongId = song?.id
            lastListeningSong = song
            listeningClock.reset()
            listeningIsPlaying = player.isPlaying.value
            listeningClock.update(listeningIsPlaying, Settings.shared.pauseListenHistory)
        }
    }

    fun start() {
        scope.launch {
            snapshotFlow { Settings.shared.pauseListenHistory }.collect(::onHistoryPausedChanged)
        }
        scope.launch {
            observeAndroidScrobbles(player, ::onPlaybackState)
        }
    }

    internal fun onPlaybackState(
        song: SongItem?,
        playing: Boolean,
        newPlayback: Boolean,
    ) {
        if (!enabled) return
        if (newPlayback || song?.id != listeningSongId) {
            finishSession()
            lastListeningSong = song
            listeningSongId = song?.id
        }
        listeningIsPlaying = playing
        listeningClock.update(playing, Settings.shared.pauseListenHistory)
    }

    internal fun onHistoryPausedChanged(paused: Boolean) {
        listeningClock.update(enabled && listeningIsPlaying, paused)
    }

    private fun finishSession() {
        val song = lastListeningSong
        val playTime = listeningClock.elapsedMs()
        lastListeningSong = null
        listeningSongId = null
        listeningClock.reset()
        listeningIsPlaying = false
        if (song != null && enabled && !Settings.shared.pauseListenHistory && playTime >= Settings.shared.historyDuration * 1000L) {
            val previousWrite = pendingWrite
            pendingWrite =
                writerScope.launch {
                    previousWrite?.join()
                    recordLocalPlayIfQualified(song, playTime)
                }
        }
    }

    fun flush(): Job? {
        finishSession()
        val write = pendingWrite
        if (write == null) writerScope.cancel() else write.invokeOnCompletion { writerScope.cancel() }
        return write
    }

    private suspend fun recordLocalPlayIfQualified(
        song: SongItem,
        playTimeMs: Long,
    ) {
        Logger.i(REPORTING_TAG, "local-history attempt")
        try {
            withContext(Dispatchers.IO) {
                recordPlay(song, playTimeMs)
            }
            Logger.i(REPORTING_TAG, "local-history outcome=success")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w(REPORTING_TAG, "local-history outcome=failure type=${error::class.simpleName}")
        }
    }
}

class AndroidPlaybackController(
    private val connection: PlayerConnection,
    scope: CoroutineScope,
) : PlaybackController {
    override val playbackVolume = connection.volume
    override val playbackCommandGeneration: Long get() = connection.playbackCommandGeneration
    override val playbackCommands = connection.playbackCommands
    override val wrappedSoundtrackAllowed =
        combine(
            connection.castState,
            AndroidListenTogetherManager.playbackRequired,
            AndroidDeviceConnect.manager.remote.state,
        ) { cast, inRoom, remote -> !cast.isConnected && !inRoom && remote.sessionId == null }

    private val baseState =
        combine(
            connection.currentSong,
            connection.isPlaying,
            connection.currentPosition,
            connection.duration,
            connection.queueSongs,
        ) { song, isPlaying, position, duration, queue ->
            PlaybackUiState(song, isPlaying, position, duration, queue)
        }

    private val playbackState =
        combine(
            baseState,
            connection.currentMediaItemIndex,
            connection.sleepTimerState,
            connection.isVideoModeActive,
            connection.isVideoModeResolving,
        ) { state, index, sleepState, videoActive, videoResolving ->
            state.copy(
                currentQueueIndex = index,
                sleepTimerState = sleepState,
                isVideoModeActive = videoActive,
                isVideoResolving = videoResolving,
            )
        }

    override val state: StateFlow<PlaybackUiState> =
        combine(playbackState, connection.castState, connection.castDevices, connection.isPlaybackLoading) {
            state,
            castState,
            castDevices,
            isLoading,
            ->
            state.copy(castState = castState, castDevices = castDevices, isLoading = isLoading)
        }.combine(connection.isReconnecting) { state, reconnecting ->
            state.copy(isReconnecting = reconnecting)
        }.flowOn(Dispatchers.Default)
            .stateIn(scope, SharingStarted.WhileSubscribed(0), PlaybackUiState())

    override fun play(
        song: SongItem,
        queue: List<SongItem>,
        songsOnly: Boolean,
    ) {
        if (queue.isEmpty() && !songsOnly) return connection.playSong(song, "")
        val songs = queue.ifEmpty { listOf(song) }
        val index = songs.indexOfPlaylistOccurrence(song)
        connection.playQueue(songs, index.coerceAtLeast(0), songsOnly = songsOnly)
    }

    override fun shuffleQueue(
        songs: List<SongItem>,
        queueTitle: String?,
        songsOnly: Boolean,
    ) = connection.shuffleQueue(songs, queueTitle, songsOnly = songsOnly)

    override fun currentPositionMs(): Long = connection.currentPositionMs()

    override fun togglePlayPause() = connection.togglePlayPause()

    override fun seekTo(positionMs: Long) = connection.seekTo(positionMs)

    override fun seekTo(
        positionMs: Long,
        source: PlaybackSeekSource,
    ) = connection.seekTo(positionMs, source)

    override fun skipToNext() = connection.skipToNext()

    override fun skipToPrevious() = connection.skipToPrevious()

    override fun setPlaybackSpeed(speed: Float) = connection.setPlaybackSpeed(speed)

    override fun setPlaybackPitch(pitch: Float) = connection.setPlaybackPitch(pitch)

    override fun startRadio(song: SongItem) = connection.startRadio(song)

    override fun playNext(songs: List<SongItem>) {
        connection.addToQueue(songs, playNext = true)
    }

    override fun addToQueue(songs: List<SongItem>) {
        connection.addToQueue(songs)
    }

    override fun startSleepTimer(
        durationMs: Long,
        fadeOut: Boolean,
        finishCurrentSong: Boolean,
    ) {
        connection.startSleepTimer(durationMs, fadeOut, finishCurrentSong)
    }

    override fun stopSleepTimerAfterCurrentSong(fadeOut: Boolean) {
        connection.stopAfterCurrentSong(fadeOut)
    }

    override fun cancelSleepTimer() {
        connection.cancelSleepTimer()
    }

    override fun toggleVideoMode() {
        connection.toggleVideoMode()
    }

    override fun setVideoMode(wantVideo: Boolean) {
        connection.setVideoMode(wantVideo)
    }

    override fun startCastDiscovery() {
        connection.startCastDiscovery()
    }

    override fun stopCastDiscovery() {
        connection.stopCastDiscovery()
    }

    override fun castTo(device: CastDevice) {
        connection.castTo(device)
    }

    override fun disconnectCast() {
        connection.disconnectCast()
    }
}

data class AndroidPlaybackRecoveryRequest(
    val transitionId: Long,
    val failure: PlaybackFailure,
    val freshAudioSession: Boolean = false,
)

interface AndroidPlaybackPlayer {
    val currentSong: StateFlow<SongItem?>
    val isPlaying: StateFlow<Boolean>
    val wantsPlayback: Boolean
    val wantsPlaybackState: StateFlow<Boolean>
    val volume: StateFlow<Float>
    val playbackSpeed: StateFlow<Float>
    val playbackPitch: StateFlow<Float>
    val currentPosition: StateFlow<Long>
    val nextPlaybackPositionMs: Long
    val nextPlaybackDurationMs: Long
    val isNextPlaybackRendering: Boolean
    val bufferedPosition: StateFlow<Long>
    val duration: StateFlow<Long>
    val currentPlaybackResource: StateFlow<PlaybackResource?>
    val playbackStateFlow: StateFlow<Int>
    val playbackTransitionPending: StateFlow<Boolean>
    val songQueue: StateFlow<List<SongItem>>
    val queueSnapshots: StateFlow<MusicQueueSnapshot>
    val queueState: StateFlow<MusicQueueState>
    val currentMediaItemIndex: StateFlow<Int>
    val queuePlaybackRequests: SharedFlow<QueuePlaybackRequest>
    val latestQueuePlaybackRequestId: Long
    val onEOFPlaybackInstance: SharedFlow<Long>
    val streamFailure: SharedFlow<AndroidPlaybackRecoveryRequest>
    val shuffleEnabled: StateFlow<Boolean>
    val isShuffleEnabled: Boolean get() = shuffleEnabled.value
    val playbackInstanceId: StateFlow<Long>
    val currentPlaybackInstanceId: Long
    val loadError: StateFlow<String?>
    var videoEnabled: Boolean
    var videoFrameListener: ((Any) -> Unit)?

    fun play(
        song: SongItem,
        url: String,
        startPlaying: Boolean = true,
    )

    fun play(
        song: SongItem,
        resource: PlaybackResource,
        startPlaying: Boolean = true,
    )

    fun setControllerPlayback(playback: DcLocalPlaybackState?)

    fun pause()

    fun resume()

    fun stop()

    fun seekTo(position: Long)

    fun seekTo(
        position: Long,
        source: PlaybackSeekSource,
    ) {
        seekTo(position)
    }

    fun setVolume(level: Float)

    fun setSleepTimerGain(gain: Float)

    fun applyAudioPreferences()

    fun setTransitionVolume(level: Float)

    fun setNextVolume(level: Float)

    fun setCrossfadeVolumes(
        outgoingLevel: Float,
        incomingLevel: Float,
    ) {
        setTransitionVolume(outgoingLevel)
        setNextVolume(incomingLevel)
    }

    fun startNextPlayback(): Boolean

    fun holdNextPlaybackAtStart()

    fun resumeNextPlayback()

    fun isPreloadedPlaybackActive(token: PlaybackPreloadToken): Boolean

    fun setAudioOutputEnabled(enabled: Boolean)

    fun setExternalReportingEnabled(enabled: Boolean)

    fun playbackSpeed(): Float

    fun setPlaybackSpeed(speed: Float)

    fun setPlaybackPitch(pitch: Float)

    fun setTempoPitch(
        speed: Float,
        pitch: Float,
    ) {
        setPlaybackSpeed(speed)
        setPlaybackPitch(pitch)
    }

    fun setQueue(
        songs: List<SongItem>,
        startIndex: Int = 0,
        startPlaying: Boolean = false,
        startPositionMs: Long = 0L,
        preparePlayback: Boolean = startPlaying,
        recommendationsSongsOnly: Boolean = false,
    )

    fun insertQueueItems(
        index: Int,
        songs: List<SongItem>,
    )

    fun appendPlaylistSongs(songs: List<SongItem>)

    fun queueSnapshot(): MusicQueueSnapshot

    fun restoreQueue(
        snapshot: MusicQueueSnapshot,
        currentTrackChanged: Boolean = false,
    )

    val playbackState: Int

    val isReady: Boolean

    fun addToQueue(
        song: SongItem,
        playNext: Boolean = false,
    )

    fun addToQueue(
        songs: List<SongItem>,
        playNext: Boolean = false,
    )

    fun removeQueueItem(index: Int)

    fun removeQueueItems(indices: Set<Int>): QueueRemoval?

    fun restoreQueueItems(removal: QueueRemoval)

    fun moveQueueItem(
        fromIndex: Int,
        toIndex: Int,
        updatedItem: SongItem? = null,
    )

    fun reorderQueue(order: List<Int>)

    fun updateQueueItems(updates: Map<Int, SongItem>)

    fun replaceUpcomingQueue(songs: List<SongItem>)

    var onPreloadedPlaybackCommitted: ((SongItem, PlaybackResource) -> Unit)?
    var consumePreloadedNext: (() -> Boolean)?
    var startPreloadedNextAtEof: ((Long) -> Unit)?

    fun skipToNext(resumePlayback: Boolean = wantsPlayback)

    fun skipToPrevious(resumePlayback: Boolean = wantsPlayback)

    fun skipToQueueItem(
        index: Int,
        positionMs: Long = 0L,
        resumePlayback: Boolean = true,
        backward: Boolean = false,
    )

    fun toggleShuffle(preserveHistory: Boolean = true): Boolean

    fun restoreShuffleMode(enabled: Boolean)

    fun setPreferredDevice(device: Any?)

    fun getAudioSessionId(): Int

    fun getRealtimePositionMs(): Long

    fun setVideoSurface(surface: Any?)

    fun clearVideoSurface(surface: Any? = null)

    fun getVideoSize(): VideoSize

    fun addPlayerListener(listener: Player.Listener)

    fun removePlayerListener(listener: Player.Listener)

    fun release()

    fun retryPendingQueuePlayback(
        positionMs: Long = getRealtimePositionMs(),
        resumePlayback: Boolean = true,
    ): Boolean

    fun setPendingPlaybackIntent(
        requestId: Long,
        resumePlayback: Boolean,
    )

    fun finishPlaybackTransition(requestId: Long)

    fun cancelPendingQueuePlayback()

    fun finishPlaybackRecovery(transitionId: Long)

    fun finishInterruptedPlayback(
        playbackInstanceId: Long,
        positionMs: Long,
    )

    suspend fun prepareAndPlay(
        song: SongItem,
        resource: PlaybackResource,
        positionMs: Long = 0L,
        resumePlayback: Boolean = true,
        shouldCommit: () -> Boolean = { true },
        onPrepareFailure: (Throwable?) -> Unit = {},
        recoveryPlaybackInstanceId: Long? = null,
        replaceCurrentQueueItem: Boolean = false,
        positionMsProvider: (() -> Long)? = null,
        playWhenReadyProvider: (() -> Boolean)? = null,
        replaceInForeground: Boolean = false,
        freshAudioSession: Boolean = false,
        stageQueueReplacement: Boolean = false,
        seekSource: PlaybackSeekSource? = null,
    ): Boolean

    suspend fun prepareNextTrack(
        resource: PlaybackResource,
        expectedCurrentPlaybackInstanceId: Long = currentPlaybackInstanceId,
        expectedCurrentVideoId: String? = currentPlaybackResource.value?.videoId,
        startPaused: Boolean = false,
        queueSongId: String = resource.videoId,
        positionMs: Long = 0L,
        playbackSong: SongItem? = null,
        sourceSong: SongItem? = null,
        onFailure: (Throwable) -> Unit = {},
    ): PlaybackPreloadToken?

    fun swapToPreloadedQueueNext(
        token: PlaybackPreloadToken,
        resource: PlaybackResource,
        song: SongItem? = null,
        transitionGain: Float = 1f,
    ): Boolean

    fun cancelNext()

    fun invalidateActiveStreamForNetworkChange()

    suspend fun refreshPlaybackResource(wantVideo: Boolean): Boolean

    fun createSabrVideoSource(resource: PlaybackResource): SeekableMediaSource?

    data class PlaybackPreloadToken(
        val generation: Long,
        val playerInstanceId: Long,
        val videoId: String,
        val queueSongId: String = videoId,
    )
}

internal fun isPreloadedQueueTargetChanged(
    token: AndroidPlaybackPlayer.PlaybackPreloadToken?,
    queueSongId: String?,
): Boolean = token != null && token.queueSongId != queueSongId

class AndroidPlayerPlatformServices(
    private val context: Context,
    private val imageLoader: ImageLoader,
    private val directCanvasProvider: DirectCanvasProvider,
) : PlayerPlatformServices {
    override val supportsCanvasPreloading = true
    override val artworkVisible = artworkUiVisible(context)

    override fun onMemoryPressure(trim: () -> Unit) {
        context.registerComponentCallbacks(
            object : ComponentCallbacks2 {
                override fun onConfigurationChanged(newConfig: Configuration) = Unit

                @Deprecated("Required by ComponentCallbacks on Android versions before API 34")
                override fun onLowMemory() = trim()

                @Suppress("DEPRECATION")
                override fun onTrimMemory(level: Int) {
                    if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) trim()
                }
            },
        )
    }

    override suspend fun extractArtworkColors(
        songId: String,
        thumbnailUrl: String,
    ): PlayerArtworkColors? = PlayerColorExtractor.extractColors(context, imageLoader, thumbnailUrl, DefaultThemeColor)

    override fun shareText(text: String) {
        val intent =
            Intent().apply {
                action = Intent.ACTION_SEND
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
        context.startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun copyText(text: String): Boolean {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        return try {
            clipboard.setPrimaryClip(ClipData.newPlainText("Metrolist", text))
            true
        } catch (_: SecurityException) {
            Toast.makeText(context, R.string.clipboard_copy_failed, Toast.LENGTH_SHORT).show()
            false
        }
    }

    override suspend fun spotifyCanvas(
        title: String,
        artist: String,
        album: String?,
        durationMs: Long?,
        primaryArtist: String?,
    ): String? = directCanvasProvider.getSpotifyCanvas(title, artist, durationMs, album, primaryArtist)

    override fun musicVideoCanvasHints(song: SongItem): ContentHints =
        song
            .toAndroidContentHints(wantVideo = true)
            .copy(maxVideoHeight = androidVideoMaxHeight(MusicVideoQuality.AUTO, automaticVideoMaxHeight()))
            .withStreamCapabilities(allowHls = false, allowSabr = true, allowBoundedRange = true)

    override suspend fun cachedAnimatedCover(
        songId: String,
        source: CanvasContentSource,
        resolution: AnimatedCoverResolution,
        tall: Boolean,
    ): String? = CanvasCache.get(context).find(animatedCanvasKey(songId, source, resolution, tall))?.url

    private fun animatedCanvasKey(
        songId: String,
        source: CanvasContentSource,
        resolution: AnimatedCoverResolution,
        tall: Boolean,
    ): String =
        CanvasCache.key(
            songId,
            source.name,
            if (source == CanvasContentSource.APPLE_MUSIC) animatedCoverCacheQuality(resolution, tall) else "",
        )

    override suspend fun cachedMusicVideoCanvas(
        songId: String,
        mode: YouTubeCanvasMode,
        quality: MusicVideoQuality,
    ): MusicVideoCanvas? {
        val key = CanvasCache.key(songId, CanvasContentSource.YOUTUBE_MUSIC_VIDEO.name, "${quality.name}:${mode.name}")
        val entry = CanvasCache.get(context).find(key) ?: return null
        return localMusicVideoCanvas(songId, entry.url, entry.mimeType, entry.durationMs, key)
    }

    override suspend fun prepareMusicVideoCanvas(
        songId: String,
        canvas: MusicVideoCanvas,
        mode: YouTubeCanvasMode,
        quality: MusicVideoQuality,
        preload: Boolean,
    ): MusicVideoCanvas {
        if (preload) cachedMusicVideoCanvas(songId, mode, quality)?.let { return it }
        val cacheKey = CanvasCache.key(songId, CanvasContentSource.YOUTUBE_MUSIC_VIDEO.name, "${quality.name}:${mode.name}")
        val streamingKey =
            if (mode == YouTubeCanvasMode.SHORT_CLIPS) {
                CanvasCache.key(songId, CanvasContentSource.YOUTUBE_MUSIC_VIDEO.name, "${quality.name}:${mode.name}:stream")
            } else {
                cacheKey
            }
        if (!preload || Settings.shared.animatedArtworkCacheSize == 0) {
            return canvas.copy(cacheKey = streamingKey)
        }
        val resource = canvas.resource
        val videoUri = if (resource.hasSabrVideo) "metrolist://sabr-video/${resource.videoId}" else checkNotNull(resource.videoUrl)
        return coroutineScope {
            val sources = mutableListOf<SeekableMediaSource>()
            val factory =
                checkNotNull(
                    buildVideoDataSourceFactory(
                        context,
                        resource,
                        GlobalYouTube.client,
                        onVideoSourceOpened = sources::add,
                        sabrSeekPrerollMs = checkNotNull(youtubeCanvasSeekPrerollMs(canvas.clips, true)),
                        deferStart = true,
                    ),
                )
            val closeOnCancellation =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        awaitCancellation()
                    } finally {
                        sources.forEach(SeekableMediaSource::close)
                    }
                }
            try {
                if (mode != YouTubeCanvasMode.SHORT_CLIPS || canvas.clips.isEmpty() || resource.hasSabrVideo) {
                    val entry =
                        CanvasCache.get(context).preload(
                            cacheKey,
                            factory,
                            resource.canvasCacheIdentity(),
                            uri = videoUri,
                            mimeType = resource.videoMimeType,
                            durationMs = resource.durationSeconds?.times(1000),
                        )
                    return@coroutineScope if (entry !=
                        null
                    ) {
                        canvas.copy(cacheKey = cacheKey, cachedUrl = entry.url)
                    } else {
                        canvas.copy(cacheKey = cacheKey)
                    }
                }
                val prepared =
                    prepareCanvasClips(
                        factory = factory,
                        uri = videoUri,
                        clips = canvas.clips,
                        directory = context.cacheDir,
                        onSeek = { position -> sources.forEach { it.updatePlaybackPosition(position) } },
                        cache = CanvasCache.get(context),
                        cacheKey = cacheKey,
                    )
                prepared.temporaryFile?.delete()
                val cached = prepared.cached
                if (cached != null) {
                    canvas.copy(clips = prepared.clips, cacheKey = cacheKey, cachedUrl = cached.url)
                } else {
                    canvas.copy(clips = prepared.clips, cacheKey = streamingKey)
                }
            } finally {
                closeOnCancellation.cancel()
            }
        }
    }

    override suspend fun preloadAnimatedCover(
        songId: String,
        source: CanvasContentSource,
        url: String,
        tall: Boolean,
    ): String {
        if (CanvasCache.isCachedUrl(url)) return url
        val key = animatedCanvasKey(songId, source, Settings.shared.animatedCoverResolution, tall)
        return try {
            CanvasCache.get(context).preload(key, DefaultHttpDataSource.Factory(), url)?.url ?: url
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            url
        }
    }

    private fun localMusicVideoCanvas(
        songId: String,
        url: String,
        mimeType: String?,
        durationMs: Long?,
        cacheKey: String,
    ) = MusicVideoCanvas(
        resource =
            PlaybackResource(
                videoId = songId,
                url = url,
                videoUrl = url,
                headers = emptyMap(),
                loudnessDb = null,
                expiresAt = null,
                videoMimeType = mimeType,
                durationSeconds = durationMs?.div(1000),
            ),
        clips = emptyList(),
        cacheKey = cacheKey,
    )
}

internal class AndroidQueueCoordinator(
    private val context: Context,
    private val player: AndroidPlaybackPlayer,
    private val scope: CoroutineScope,
    private val _repeatMode: MutableStateFlow<Int>,
    private val _shuffleModeEnabled: MutableStateFlow<Boolean>,
    private val onSave: () -> Unit,
    private val onSessionReset: () -> Unit,
    private val onVideoSelected: (SongItem) -> Unit = {},
    private val castState: () -> CastState = { CastState() },
    private val onRemotePlay: () -> Unit = {},
) {
    companion object {
        private const val TAG = "MusicService"
        private const val MAX_RADIO_CONTINUATION_PAGES = 10
        private const val MAX_RADIO_BOOTSTRAP_ATTEMPTS = 3
        private const val RADIO_BOOTSTRAP_RETRY_DELAY_MS = 1_000L
    }

    lateinit var transitions: AndroidQueueTransitions
    val repeatMode: StateFlow<Int> = _repeatMode.asStateFlow()
    private val _isQueueLoading = MutableStateFlow(false)
    val isQueueLoading: StateFlow<Boolean> = _isQueueLoading.asStateFlow()
    private val queueLoadingOperations = AtomicInteger()
    private val _isPlaybackLoading = MutableStateFlow(false)
    val isPlaybackLoading: StateFlow<Boolean> = _isPlaybackLoading.asStateFlow()
    private val playbackLoadingOperations = AtomicInteger()

    private val queueTitleState = MutableStateFlow<String?>(null)
    val queueTitle: StateFlow<String?> = queueTitleState.asStateFlow()

    private val queueChipsState = MutableStateFlow<List<RadioQueueChip>>(emptyList())
    val queueChips: StateFlow<List<RadioQueueChip>> = queueChipsState.asStateFlow()

    var recommendationSeedSongId: String? = null
        private set
    private var radioQueueContinuation: String? = null
    private var radioQueueContinuationClassic: Boolean = Settings.shared.classicRecommendations
    private var radioQueueExplicitFeed = false
    private var radioQueuePlaylistId: String? = null
    private var radioQueueParams: String? = null
    private var isRadioQueue = false

    @Volatile
    private var isExplicitRadioQueue = false
    val explicitRadioQueue: Boolean get() = isExplicitRadioQueue
    private val queuedSongIds = linkedSetOf<String>()
    private val recommendationHistory = RadioRecommendationHistory()
    private val queueSessionLock = Any()

    @Volatile
    var isFiniteQueue = false
        private set
    private var recommendationRequestGeneration = 0L
    var recommendationBootstrapJob: Job? = null
        private set

    @Volatile private var pendingRadioBootstrapSeedId: String? = null
    private var autoLoadMoreJob: Job? = null
    private val _playlistPage = MutableStateFlow<PlaylistPage?>(null)
    val playlistPageState = _playlistPage.asStateFlow()
    var playlistPage: PlaylistPage?
        get() = _playlistPage.value
        private set(value) {
            _playlistPage.value = value
        }
    private var playlistPageJob: Job? = null
    private var playlistSkipJob: Job? = null
    private var playlistSkipEntryKey: Long? = null
    private var lastAutoLoadedSongId: String? = null

    @Volatile
    var queueSessionId = 0L
        private set
    private val pendingRestorePosition = PendingQueueRestorePosition()
    private var remoteLoadGeneration = 0L

    @Volatile
    var recommendationLockedSessionId: Long? = null

    @Volatile
    private var radioSeedLockedSessionId: Long? = null
    val recommendationsLocked: Boolean get() = recommendationLockedSessionId == queueSessionId

    fun lockRecommendationsForSelectedSong() {
        synchronized(queueSessionLock) {
            recommendationLockedSessionId = queueSessionId
        }
    }

    fun lockRecommendationsForRadioSeed() {
        synchronized(queueSessionLock) {
            radioSeedLockedSessionId = queueSessionId
        }
    }

    fun applyRemoteRecommendationLock(locked: Boolean) {
        val wasLocked =
            synchronized(queueSessionLock) {
                val wasLocked = recommendationLockedSessionId == queueSessionId
                recommendationLockedSessionId = queueSessionId.takeIf { locked }
                wasLocked
            }
        if (wasLocked && !locked && !AndroidDeviceConnect.manager.remote.isFollowing) rearmAutoLoadMore()
    }

    fun rearmAutoLoadMore() {
        lastAutoLoadedSongId = null
        scheduleAutoLoadMore(currentAutoLoadMoreTrigger())
    }

    private fun currentAutoLoadMoreTrigger(sessionId: Long = queueSessionId): AutoLoadMoreTrigger {
        val currentIndex = player.currentMediaItemIndex.value
        val queue = player.songQueue.value
        return AutoLoadMoreTrigger(
            sessionId = sessionId,
            currentIndex = currentIndex,
            queueSize = queue.size,
            currentSongId = queue.getOrNull(currentIndex)?.id,
            shouldLoadMore =
                shouldAutoLoadMore(
                    currentIndex = currentIndex,
                    queue = queue,
                    autoLoadMore = Settings.shared.autoLoadMore,
                    repeatMode = repeatMode.value,
                ),
        )
    }

    fun releaseRadioSeedLock(
        sessionId: Long? = null,
        rearmAutoLoad: Boolean = true,
    ) {
        val releasedSessionId =
            synchronized(queueSessionLock) {
                val lockedSessionId = radioSeedLockedSessionId
                if (lockedSessionId != null && (sessionId == null || lockedSessionId == sessionId)) {
                    radioSeedLockedSessionId = null
                    lockedSessionId
                } else {
                    null
                }
            } ?: return
        onSave()
        if (!rearmAutoLoad || releasedSessionId != queueSessionId) return
        lastAutoLoadedSongId = null
        scheduleAutoLoadMore(currentAutoLoadMoreTrigger(releasedSessionId))
    }

    fun releaseRadioSeedLockKeepingSeed() {
        val lockedSessionId =
            synchronized(queueSessionLock) {
                val locked = radioSeedLockedSessionId
                if (locked == queueSessionId) {
                    recommendationSeedSongId?.let { seed ->
                        pendingRadioBootstrapSeedId = seed
                        isRadioQueue = true
                        isExplicitRadioQueue = true
                        isFiniteQueue = false
                        _repeatMode.value = Player.REPEAT_MODE_OFF
                    }
                }
                locked
            }
        if (lockedSessionId != null) releaseRadioSeedLock(lockedSessionId)
    }

    fun clearPendingRadioBootstrapSeed() {
        synchronized(queueSessionLock) { pendingRadioBootstrapSeedId = null }
    }

    fun saveShuffleMode() {
        val queue = player.queueSnapshots.value
        if (queue.displayedItems.isNotEmpty()) Settings.shared.shuffleEnabled = queue.isShuffled
    }

    fun restoreShuffleMode() {
        _shuffleModeEnabled.value =
            restoredShuffleMode(Settings.shared.shuffleEnabled, Settings.shared.rememberShuffleAndRepeat)
    }

    fun buildPersistPlayerState(): PersistPlayerState? {
        if (!Settings.shared.persistentQueue) return null
        val queue = player.queueSnapshots.value
        if (queue.displayedItems.isEmpty()) return null
        val currentIndex = queue.currentIndex.coerceIn(queue.displayedItems.indices)
        val persistedQueue = queue.copy(currentIndex = currentIndex)
        val radioSeedPending = radioSeedLockedSessionId == queueSessionId

        val remote = castState().takeIf { it.isConnected }?.forQueueEntry(player.queueState.value)
        val playing = remote?.isPlaying ?: player.isPlaying.value
        return PersistPlayerState(
            playWhenReady = playing,
            currentMediaItemIndex = currentIndex,
            currentPosition = remote?.positionMs ?: player.getRealtimePositionMs(),
            queueSnapshot = persistedQueue,
            playbackState = if (playing) 3 else 1,
            repeatMode = if (radioSeedPending) Player.REPEAT_MODE_OFF else repeatMode.value,
            shuffleModeEnabled = persistedQueue.isShuffled,
            volume = 1.0f,
            queueTitle = queueTitleState.value,
            radioQueueSeedSongId = recommendationSeedSongId,
            radioQueueFinite = !radioSeedPending && isFiniteQueue,
            radioQueue = isRadioQueue || radioSeedPending,
            explicitRadioQueue = isExplicitRadioQueue || radioSeedPending,
            radioQueueBootstrapPending = pendingRadioBootstrapSeedId != null || radioSeedPending,
            queueSessionId = queueSessionId.takeIf { isRadioQueue || radioSeedPending },
            radioQueueChips =
                queueChipsState.value.map { chip ->
                    PersistRadioQueueChip(chip.id, chip.title, chip.playlistId, chip.params, chip.isSelected)
                },
            radioQueueSelectedChipId =
                queueChipsState.value
                    .firstOrNull { it.isSelected }
                    ?.id,
            radioQueueContinuation = radioQueueContinuation,
            radioQueuePlaylistId = radioQueuePlaylistId,
            radioQueueParams = radioQueueParams,
            radioQueueExplicitFeed = radioQueueExplicitFeed,
            recommendationLocked = recommendationsLocked,
        )
    }

    fun restorePersistedQueue(
        state: PersistPlayerState,
        restoredQueue: MusicQueueSnapshot,
        expectedQueueSessionId: Long,
        restoreModes: Boolean,
    ): Boolean =
        synchronized(queueSessionLock) {
            if (queueSessionId != expectedQueueSessionId || player.songQueue.value.isNotEmpty()) return@synchronized false
            val restoredSongs = restoredQueue.displayedItems
            val restoredSeed =
                restoredQueue.originalItems.firstOrNull { !it.queueSourceTitle.isRecommendationGeneratedQueueSource() }
                    ?: restoredSongs.getOrNull(restoredQueue.currentIndex)
            val restoredMix = restoredQueue.originalItems.any { it.queueSourceTitle.isAutoMixQueueSource() }
            resetQueueSession(
                seedSongId = state.radioQueueSeedSongId ?: restoredSeed?.id,
                queueTitle =
                    state.queueTitle
                        ?: restoredSeed?.title?.takeIf { restoredMix }?.let { context.getString(R.string.song_mix_title, it) },
                finite = state.radioQueueFinite ?: !restoredMix,
                sessionId = state.queueSessionId,
            )
            val restoredPosition = state.currentPosition
            recommendationLockedSessionId = queueSessionId.takeIf { state.recommendationLocked }
            isRadioQueue = state.radioQueue || restoredMix
            isExplicitRadioQueue = state.explicitRadioQueue ?: false
            if (
                state.radioQueueBootstrapPending &&
                recommendationSeedSongId != null &&
                restoredQueue.originalItems.none { it.queueSourceTitle.isRecommendationGeneratedQueueSource() }
            ) {
                pendingRadioBootstrapSeedId = recommendationSeedSongId
            }
            radioQueueContinuation = null
            // A persisted continuation's recommendations mode is not stored, so after a
            // restart its mode is unknown: discard it and let autoplay fetch a fresh page.
            radioQueuePlaylistId = state.radioQueuePlaylistId
            radioQueueParams = state.radioQueueParams
            radioQueueExplicitFeed = state.radioQueueExplicitFeed ?: (
                radioQueueParams != null ||
                    radioQueuePlaylistId?.let { it != "RDAMVM$recommendationSeedSongId" } == true
            )
            queueChipsState.value =
                state.radioQueueChips.map { chip ->
                    RadioQueueChip(
                        chip.id,
                        chip.title,
                        chip.playlistId,
                        chip.params,
                        state.radioQueueSelectedChipId?.let { it == chip.id } ?: chip.isSelected,
                    )
                }
            queuedSongIds.addAll(restoredSongs.map(SongItem::id))
            player.setQueue(
                songs = restoredSongs,
                startIndex = restoredQueue.currentIndex,
                startPlaying = false,
            )
            player.restoreQueue(restoredQueue)
            pendingRestorePosition.restore(currentQueueEntryKey(), restoredPosition)
            _shuffleModeEnabled.value = player.isShuffleEnabled
            _repeatMode.value = if (restoreModes) state.repeatMode else Player.REPEAT_MODE_OFF
            player.seekTo(restoredPosition, PlaybackSeekSource("queue_restore", mapOf("reason" to "saved_queue")))
            true
        }

    fun takeRestorePosition(requestedPositionMs: Long): Long = pendingRestorePosition.take(currentQueueEntryKey(), requestedPositionMs)

    private fun currentQueueEntryKey(): Long? = player.queueState.value.let { it.entries.getOrNull(it.currentIndex)?.key }

    fun setTitle(title: String?) {
        queueTitleState.value = title
    }

    fun resetQueueSession(
        seedSongId: String? = null,
        queueTitle: String? = null,
        finite: Boolean = false,
        sessionId: Long? = null,
    ) {
        if (sessionId == null) {
            pendingRestorePosition.clear()
            Settings.shared.pendingContinuePlayback = false
        }
        recommendationBootstrapJob?.cancel()
        recommendationBootstrapJob = null
        pendingRadioBootstrapSeedId = null
        playlistSkipJob?.cancel()
        playlistSkipJob = null
        playlistSkipEntryKey = null
        playlistPageJob?.cancel()
        playlistPageJob = null
        playlistPage = null
        autoLoadMoreJob?.cancel()
        autoLoadMoreJob = null
        lastAutoLoadedSongId = null
        transitions.cancelAndroidCrossfade()
        transitions.cancelNextTrackPreload()
        transitions.cancelSongCache()
        queueSessionId = sessionId ?: (queueSessionId + 1)
        recommendationRequestGeneration++
        recommendationSeedSongId = seedSongId
        queueTitleState.value = queueTitle
        queueChipsState.value = emptyList()
        isFiniteQueue = finite
        isRadioQueue = false
        isExplicitRadioQueue = false
        radioQueueContinuation = null
        radioQueueExplicitFeed = false
        radioQueuePlaylistId = null
        radioQueueParams = null
        queuedSongIds.clear()
        seedSongId?.let { queuedSongIds.add(it) }
        onSessionReset()
    }

    fun setExplicitRadioQueue(explicitRadio: Boolean) {
        synchronized(queueSessionLock) {
            isRadioQueue = explicitRadio
            isExplicitRadioQueue = explicitRadio
        }
    }

    fun setFiniteQueue(finite: Boolean) {
        synchronized(queueSessionLock) {
            isFiniteQueue = finite
        }
    }

    fun synchronizeMediaSessionQueue(replacesQueue: Boolean) {
        val songs = player.songQueue.value
        synchronized(queueSessionLock) {
            if (replacesQueue || songs.isEmpty()) {
                resetQueueSession(
                    seedSongId = songs.getOrNull(player.currentMediaItemIndex.value)?.id,
                    finite = true,
                )
            }
            queuedSongIds.clear()
            queuedSongIds.addAll(songs.map(SongItem::id))
        }
        onSave()
    }

    fun replaceQueueSession(
        songs: List<SongItem>,
        startIndex: Int,
        queueTitle: String?,
        finite: Boolean,
        playlistPage: PlaylistPage? = null,
        radioQueue: Boolean = false,
        replacement: () -> Unit,
    ) {
        val seed = songs.getOrNull(startIndex) ?: return
        synchronized(queueSessionLock) {
            resetQueueSession(seed.id, queueTitle, finite)
            isRadioQueue = radioQueue
            isExplicitRadioQueue = radioQueue
            this.playlistPage = playlistPage
            queuedSongIds.addAll(songs.map(SongItem::id))
            replacement()
        }
        onSave()
    }

    fun playQueue(
        songs: List<SongItem>,
        startIndex: Int = 0,
        queueTitle: String? = null,
        finite: Boolean? = null,
        fromRemote: Boolean = false,
        shuffleModeEnabled: Boolean? = null,
        playlistPage: PlaylistPage? = null,
        songsOnly: Boolean = false,
        startPositionMs: Long = 0L,
        startPlaying: Boolean = true,
        startVideo: Boolean = false,
        radioQueue: Boolean = false,
    ) {
        val (playableSongs, adjustedStartIndex) =
            filteredQueueSelection(songs, startIndex, BlockedContent.snapshot()::isBlocked) ?: return
        val shuffleEnabled =
            newQueueShuffleEnabled(
                requestedShuffle = shuffleModeEnabled,
                currentShuffle = if (player.songQueue.value.isEmpty()) _shuffleModeEnabled.value else player.isShuffleEnabled,
                persistentShuffle = Settings.shared.persistentShuffleAcrossQueues,
            )
        if (!fromRemote &&
            AndroidDeviceConnect.intercept(
                DcPlaybackCommand(
                    DcPlaybackAction.REPLACE_QUEUE,
                    songs = playableSongs,
                    index = adjustedStartIndex,
                    title = queueTitle,
                    finite = finite ?: true,
                    explicitRadioQueue = radioQueue,
                    enabled = shuffleEnabled,
                    preserveHistory = shuffleModeEnabled != true,
                    positionMs = startPositionMs,
                ),
            )
        ) {
            return
        }
        replaceQueueSession(playableSongs, adjustedStartIndex, queueTitle, finite ?: true, playlistPage, radioQueue) {
            if (startVideo && !fromRemote) onVideoSelected(playableSongs[adjustedStartIndex])
            player.setQueue(
                songs = playableSongs,
                startIndex = adjustedStartIndex,
                startPlaying = startPlaying,
                preparePlayback = true,
                startPositionMs = startPositionMs,
                recommendationsSongsOnly = songsOnly,
            )
            if (shuffleEnabled) player.toggleShuffle(preserveHistory = shuffleModeEnabled != true)
            _shuffleModeEnabled.value = player.isShuffleEnabled
        }
    }

    suspend fun playQueueFromRemote(
        songs: List<SongItem>,
        startIndex: Int,
        title: String?,
        prepare: suspend (SongItem, () -> Boolean) -> Boolean,
    ): Boolean {
        val (playableSongs, adjustedStartIndex) =
            filteredQueueSelection(songs, startIndex, BlockedContent.snapshot()::isBlocked) ?: return false
        val generation = ++remoteLoadGeneration
        val sessionId = queueSessionId
        val context = currentCoroutineContext()
        val isCurrent = { context.isActive && generation == remoteLoadGeneration && sessionId == queueSessionId }
        return withQueueLoading(isPlaybackLoading = true) {
            if (!prepare(playableSongs[adjustedStartIndex], isCurrent) || !isCurrent()) return@withQueueLoading false
            val shuffleEnabled =
                newQueueShuffleEnabled(
                    requestedShuffle = null,
                    currentShuffle = if (player.songQueue.value.isEmpty()) _shuffleModeEnabled.value else player.isShuffleEnabled,
                    persistentShuffle = Settings.shared.persistentShuffleAcrossQueues,
                )
            val preparedSongs = playableSongs.toMutableList()
            player.currentSong.value?.let {
                preparedSongs[adjustedStartIndex] = it
            }
            val preparedQueue =
                MusicQueue().apply {
                    setQueue(preparedSongs, adjustedStartIndex)
                    if (shuffleEnabled) toggleShuffle(legacyShuffle = Settings.shared.useLegacyShuffle)
                }
            replaceQueueSession(preparedSongs, adjustedStartIndex, title, finite = true) {
                player.restoreQueue(preparedQueue.snapshot())
                _shuffleModeEnabled.value = player.isShuffleEnabled
            }
            true
        }
    }

    fun extendPlaylistBeforeSkip(resumePlayback: Boolean? = null): Boolean {
        if (!PlaybackNetworkStateStore.current.connected) return false
        if (playlistPage?.hasMore != true || player.currentMediaItemIndex.value < player.songQueue.value.lastIndex) return false
        val entryKey = player.queueState.value.let { it.entries.getOrNull(it.currentIndex)?.key }
        if (playlistSkipJob?.isActive == true && playlistSkipEntryKey == entryKey) return true
        playlistSkipJob?.cancel()
        playlistSkipEntryKey = entryKey
        val sessionId = queueSessionId
        schedulePlaylistPage()
        playlistSkipJob =
            scope.launch {
                playlistPageJob?.join()
                if (sessionId == queueSessionId &&
                    player.queueState.value.let { it.entries.getOrNull(it.currentIndex)?.key } == entryKey &&
                    player.currentMediaItemIndex.value < player.songQueue.value.lastIndex
                ) {
                    player.skipToNext(resumePlayback ?: player.wantsPlayback)
                }
            }
        return true
    }

    private fun appendPlaylistSongs(songs: List<SongItem>) {
        player.appendPlaylistSongs(songs)
        queuedSongIds.addAll(songs.map(SongItem::id))
        onSave()
    }

    fun schedulePlaylistPage() {
        if (!PlaybackNetworkStateStore.current.connected) return
        if (playlistPageJob?.isActive == true || playlistPage?.hasMore != true) return
        val sessionId = queueSessionId
        playlistPageJob =
            scope.launch {
                try {
                    do {
                        val previous = playlistPage ?: break
                        val next =
                            withContext(Dispatchers.IO) {
                                GlobalYouTubeRepository.instance.continuePlaylistPage(previous, applyContentFilters = false)
                            }
                        if (!PlaybackNetworkStateStore.current.connected || sessionId != queueSessionId ||
                            AndroidListenTogetherManager.isGuestPlaybackLocked ||
                            AndroidDeviceConnect.manager.remote.isFollowing
                        ) {
                            return@launch
                        }
                        playlistPage = next
                        val additions = BlockedContent.filterPlayableSongs(next.songs.drop(previous.songs.size))
                        appendPlaylistSongs(additions)
                    } while (playlistPage?.hasMore == true &&
                        // Shuffle can only mix songs that are already loaded, so it loads the whole playlist.
                        (player.isShuffleEnabled || shouldLoadPlaylistPage(player.currentMediaItemIndex.value, player.songQueue.value.size))
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.tag(TAG).w("Playlist page failed type=%s", e::class.simpleName)
                }
            }
    }

    fun playMix(
        seed: SongItem,
        startPlaying: Boolean,
        remoteRepeatMode: DcRepeatMode? = null,
    ) {
        if (seed.isUnavailable || BlockedContent.isBlocked(seed)) return
        val title = context.getString(R.string.song_mix_title, seed.title)
        val current = player.currentSong.value?.takeIf { it.id == seed.id }
        val remote =
            castState()
                .takeIf { it.isConnected && it.queueEntry != null }
                ?.forQueueEntry(player.queueState.value)
        if (AndroidDeviceConnect.intercept(
                DcPlaybackCommand(
                    DcPlaybackAction.REPLACE_QUEUE,
                    songs = listOf(seed),
                    index = 0,
                    title = title,
                    finite = false,
                    explicitRadioQueue = true,
                    positionMs = if (current != null) remote?.positionMs ?: player.getRealtimePositionMs() else 0L,
                    preserveCurrentTrack = true,
                    repeatMode = remoteRepeatMode,
                ),
            )
        ) {
            // REPLACE_QUEUE may force playing=true; make the requested state explicit.
            AndroidDeviceConnect.intercept(DcPlaybackCommand(if (startPlaying) DcPlaybackAction.PLAY else DcPlaybackAction.PAUSE))
            if (remoteRepeatMode != null) {
                AndroidDeviceConnect.intercept(DcPlaybackCommand(DcPlaybackAction.REPEAT, repeatMode = remoteRepeatMode))
            }
            return
        }
        val preserveCurrent = current != null && (remote != null || player.isReady) && !player.playbackTransitionPending.value
        if (preserveCurrent) {
            replaceQueueSession(listOf(requireNotNull(current)), 0, title, finite = false, radioQueue = true) {
                if (remote != null) {
                    val state = player.queueState.value
                    player.removeQueueItems(state.entries.indices.filterTo(mutableSetOf()) { it != state.currentIndex })
                    if (!Settings.shared.persistentShuffleAcrossQueues && player.isShuffleEnabled) player.toggleShuffle()
                    if (startPlaying && !remote.isPlaying) onRemotePlay()
                } else {
                    val queue = MusicQueue().apply { setQueue(listOf(current)) }
                    if (Settings.shared.persistentShuffleAcrossQueues &&
                        player.isShuffleEnabled
                    ) {
                        queue.toggleShuffle(legacyShuffle = Settings.shared.useLegacyShuffle)
                    }
                    player.restoreQueue(queue.snapshot())
                    if (startPlaying && !castState().isConnected && !player.wantsPlayback) player.resume()
                }
                _shuffleModeEnabled.value = player.isShuffleEnabled
            }
        } else {
            playQueue(
                songs = listOf(seed),
                queueTitle = title,
                finite = false,
                fromRemote = true,
                startPlaying = startPlaying,
                radioQueue = true,
            )
        }
        radioQueuePlaylistId = "RDAMVM${seed.id}"
        radioQueueParams = null
        bootstrapRecommendations(seed.id, allowRepeatMode = true)
        onSave()
    }

    // A single song starts its own radio so repeat mode or the similar-songs setting cannot leave it alone in the queue.
    fun playSongRadio(
        song: SongItem,
        startPositionMs: Long,
        startPlaying: Boolean,
        startVideo: Boolean,
    ) {
        val previousSessionId = queueSessionId
        playQueue(
            songs = listOf(song),
            finite = false,
            startPositionMs = startPositionMs,
            startPlaying = startPlaying,
            startVideo = startVideo,
            radioQueue = true,
        )
        if (queueSessionId == previousSessionId) return
        radioQueuePlaylistId = "RDAMVM${song.id}"
        radioQueueParams = null
        bootstrapRecommendations(song.id, allowRepeatMode = true)
        onSave()
    }

    fun updatePendingRestorePosition(position: Long) {
        pendingRestorePosition.update(currentQueueEntryKey(), position)
    }

    fun bootstrapRecommendations(
        seedSongId: String,
        allowRepeatMode: Boolean = isExplicitRadioQueue,
    ) {
        if (isExplicitRadioQueue) pendingRadioBootstrapSeedId = seedSongId
        if (!PlaybackNetworkStateStore.current.connected) return
        if (!canBootstrapRecommendations()) return
        if (AndroidDeviceConnect.manager.remote.isFollowing || AndroidListenTogetherManager.isGuestPlaybackLocked) return
        val sessionId = queueSessionId
        val requestGeneration = ++recommendationRequestGeneration
        recommendationBootstrapJob?.cancel()
        recommendationBootstrapJob =
            scope
                .launch {
                    repeat(MAX_RADIO_BOOTSTRAP_ATTEMPTS) { attempt ->
                        val requestClassic = Settings.shared.classicRecommendations
                        try {
                            bootstrapRadioQueue(
                                loadPage = { continuation ->
                                    withQueueLoading {
                                        withContext(Dispatchers.IO) {
                                            if (continuation == null) {
                                                startCurrentRadioPage(seedSongId)
                                            } else {
                                                GlobalYouTubeRepository.instance.continueRadioQueue(continuation)
                                            }
                                        }
                                    }
                                },
                                isCurrent = {
                                    isCurrentRecommendationRequest(
                                        sessionId,
                                        requestGeneration,
                                        queueSessionId,
                                        recommendationRequestGeneration,
                                    ) && PlaybackNetworkStateStore.current.connected &&
                                        (allowRepeatMode || repeatMode.value == Player.REPEAT_MODE_OFF) &&
                                        canBootstrapRecommendations() &&
                                        !AndroidDeviceConnect.manager.remote.isFollowing &&
                                        !AndroidListenTogetherManager.isGuestPlaybackLocked
                                },
                                nextContinuation = { currentModeContinuation() },
                                applyPage = { page, initial ->
                                    applyMixPage(
                                        firstPage = page,
                                        expectedSessionId = sessionId,
                                        expectedRequestGeneration = requestGeneration,
                                        requestClassic = requestClassic,
                                        replaceGeneratedSongs = false,
                                        generatedQueueSourceTitle = if (initial) QUEUE_SOURCE_AUTO_MIX else QUEUE_SOURCE_RECOMMENDED,
                                        playlistId = radioQueuePlaylistId ?: "RDAMVM$seedSongId",
                                        params = radioQueueParams,
                                        allowRepeatMode = allowRepeatMode,
                                    )
                                },
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Timber.tag(TAG).e("Failed to load Mix recommendations type=%s", e::class.simpleName)
                        }

                        if (!isExplicitRadioQueue || pendingRadioBootstrapSeedId != seedSongId) return@launch
                        if (attempt == MAX_RADIO_BOOTSTRAP_ATTEMPTS - 1) return@launch

                        if (!PlaybackNetworkStateStore.current.connected ||
                            !canBootstrapRecommendations() ||
                            (!allowRepeatMode && repeatMode.value != Player.REPEAT_MODE_OFF) ||
                            AndroidDeviceConnect.manager.remote.isFollowing ||
                            AndroidListenTogetherManager.isGuestPlaybackLocked
                        ) {
                            return@launch
                        }

                        delay((RADIO_BOOTSTRAP_RETRY_DELAY_MS * (attempt + 1)).milliseconds)
                    }
                }
    }

    fun retryPendingRadioBootstrap() {
        val seed = pendingRadioBootstrapSeedId ?: return
        if (recommendationBootstrapJob?.isActive == true) return
        bootstrapRecommendations(seed)
    }

    // Continuations belong to the recommendations mode that fetched them.
    private suspend fun startCurrentRadioPage(seedSongId: String): RadioQueuePage =
        if (radioQueueExplicitFeed) {
            GlobalYouTubeRepository.instance.startRadioQueue(seedSongId, playlistId = radioQueuePlaylistId, params = radioQueueParams)
        } else {
            GlobalYouTubeRepository.instance.startRadioQueue(seedSongId)
        }

    private fun currentModeContinuation(): String? =
        radioQueueContinuation.takeIf {
            radioQueueExplicitFeed || radioQueueContinuationClassic == Settings.shared.classicRecommendations
        }

    private suspend fun freshRadioPage(
        page: RadioQueuePage,
        replaceGeneratedSongs: Boolean = false,
        isCurrent: () -> Boolean,
        requestClassic: Boolean = Settings.shared.classicRecommendations,
    ): RadioQueuePage? =
        recommendationHistory.select(
            firstPage = page,
            classic = requestClassic,
            filter = { songs ->
                val currentIndex = player.currentMediaItemIndex.value
                val retainedIds =
                    player.songQueue.value
                        .filterIndexed { index, song ->
                            !replaceGeneratedSongs || index == currentIndex || !song.queueSourceTitle.isRecommendationGeneratedQueueSource()
                        }.mapTo(mutableSetOf(), SongItem::id)
                songs.filter { song ->
                    song.id !in retainedIds && !isSongBlocked(song.id) &&
                        (!player.queueSnapshots.value.recommendationsSongsOnly || (!song.isVideoSong && !song.isPodcast))
                }
            },
            isCurrent = isCurrent,
            loadMore = { token ->
                withQueueLoading {
                    withContext(Dispatchers.IO) { GlobalYouTubeRepository.instance.continueRadioQueue(token) }
                }
            },
        )

    private fun canBootstrapRecommendations(): Boolean =
        recommendationLockedSessionId != queueSessionId &&
            radioSeedLockedSessionId != queueSessionId &&
            shouldBootstrapQueueRecommendations(isFiniteQueue, Settings.shared.autoLoadMore, playlistPage?.hasMore == true)

    fun selectQueueChip(chipId: String) {
        if (AndroidDeviceConnect.manager.remote.isFollowing || AndroidListenTogetherManager.isGuestPlaybackLocked) return
        val chip = queueChipsState.value.firstOrNull { it.id == chipId } ?: return
        if (chip.isSelected) return
        val currentSong = player.currentSong.value ?: return
        val sessionId = queueSessionId
        val requestGeneration = ++recommendationRequestGeneration
        val requestClassic = Settings.shared.classicRecommendations
        recommendationBootstrapJob?.cancel()
        recommendationBootstrapJob =
            scope.launch {
                try {
                    val page =
                        withQueueLoading {
                            withContext(Dispatchers.IO) {
                                GlobalYouTubeRepository.instance.startRadioQueue(
                                    videoId = recommendationSeedSongId ?: currentSong.id,
                                    playlistId = chip.playlistId,
                                    params = chip.params,
                                )
                            }
                        }
                    applyMixPage(
                        firstPage = page,
                        expectedSessionId = sessionId,
                        expectedRequestGeneration = requestGeneration,
                        requestClassic = requestClassic,
                        replaceGeneratedSongs = true,
                        generatedQueueSourceTitle = QUEUE_SOURCE_AUTO_MIX,
                        selectedChipId = chip.id,
                        playlistId = chip.playlistId,
                        params = chip.params,
                        allowRepeatMode = isExplicitRadioQueue,
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.tag(TAG).e("Failed to switch Mix recommendations type=%s", e::class.simpleName)
                }
            }
    }

    private suspend fun applyMixPage(
        firstPage: RadioQueuePage,
        expectedSessionId: Long,
        expectedRequestGeneration: Long,
        requestClassic: Boolean,
        replaceGeneratedSongs: Boolean,
        generatedQueueSourceTitle: String = QUEUE_SOURCE_RECOMMENDED,
        selectedChipId: String? = null,
        playlistId: String? = null,
        params: String? = null,
        limit: Int? = null,
        allowRepeatMode: Boolean = false,
    ): Boolean {
        fun isCurrent() =
            (selectedChipId != null || radioQueueExplicitFeed || requestClassic == Settings.shared.classicRecommendations) &&
                PlaybackNetworkStateStore.current.connected &&
                (allowRepeatMode || repeatMode.value == Player.REPEAT_MODE_OFF) &&
                !AndroidDeviceConnect.manager.remote.isFollowing &&
                !AndroidListenTogetherManager.isGuestPlaybackLocked &&
                isCurrentRecommendationRequest(
                    expectedSessionId,
                    expectedRequestGeneration,
                    queueSessionId,
                    recommendationRequestGeneration,
                ) && canBootstrapRecommendations()

        val page = freshRadioPage(firstPage, replaceGeneratedSongs, ::isCurrent, requestClassic) ?: return false

        val currentIndex = player.currentMediaItemIndex.value
        val currentQueue = player.songQueue.value
        val generatedIndices =
            if (replaceGeneratedSongs) {
                currentQueue.indices.filter { index ->
                    index != currentIndex && currentQueue[index].queueSourceTitle.isRecommendationGeneratedQueueSource()
                }
            } else {
                emptyList()
            }
        val generatedIndexSet = generatedIndices.toSet()
        val retainedIds =
            currentQueue
                .filterIndexed { index, _ -> index !in generatedIndexSet }
                .mapTo(linkedSetOf(), SongItem::id)
        val rawAdditions =
            buildRadioQueueRecommendations(
                songs = page.songs,
                queuedSongIds = retainedIds,
                generatedQueueSourceTitle = generatedQueueSourceTitle,
                isBlocked = { song -> isSongBlocked(song.id) },
                songsOnly = player.queueSnapshots.value.recommendationsSongsOnly,
            )
        val additions = if (limit != null && limit > 0) rawAdditions.take(limit) else rawAdditions

        val chips = page.chips.ifEmpty { queueChipsState.value }
        queueChipsState.value = selectedChipId?.let(chips::selectRadioQueueChip) ?: chips
        radioQueueContinuation = page.continuation
        radioQueueContinuationClassic = requestClassic
        if (selectedChipId != null) radioQueueExplicitFeed = true
        radioQueuePlaylistId = playlistId ?: radioQueuePlaylistId
        radioQueueParams = if (playlistId != null) params else radioQueueParams
        if (additions.isEmpty()) {
            onSave()
            return false
        }

        transitions.cancelNextTrackPreload()
        generatedIndices.asReversed().forEach(player::removeQueueItem)
        player.addToQueue(additions)
        recommendationHistory.remember(additions)
        queuedSongIds.clear()
        queuedSongIds.addAll(player.songQueue.value.map(SongItem::id))
        isFiniteQueue = false
        pendingRadioBootstrapSeedId = null
        onSave()

        return additions.isNotEmpty()
    }

    fun observeAutoLoadMore() {
        scope.launch {
            val followingFlow =
                combine(
                    AndroidDeviceConnect.manager.remote.state,
                    AndroidDeviceConnect.manager.state
                        .map { it.localDeviceId }
                        .distinctUntilChanged(),
                ) { remoteState, localId ->
                    remoteState.sessionId != null && remoteState.targetId != localId
                }.distinctUntilChanged()

            combine(repeatMode, player.songQueue, followingFlow) { mode, _, following ->
                mode to following
            }.collect { (mode, following) ->
                if (mode == Player.REPEAT_MODE_ALL && !following) {
                    autoLoadMoreJob?.cancel()
                    // Repeat All removes generated tracks; allow the same song to refill once repeat is off.
                    lastAutoLoadedSongId = null
                    transitions.cancelNextTrackPreload()
                    if (!isExplicitRadioQueue) {
                        recommendationBootstrapJob?.cancel()
                    }
                    generatedQueueIndicesToRemoveForRepeat(
                        player.songQueue.value,
                        player.currentMediaItemIndex.value,
                        preserveAutoMix = isExplicitRadioQueue,
                    ).asReversed()
                        .forEach(player::removeQueueItem)
                    queuedSongIds.clear()
                    queuedSongIds.addAll(player.songQueue.value.map(SongItem::id))
                    onSave()
                }
            }
        }
        scope.launch {
            player.shuffleEnabled.collect { if (it) schedulePlaylistPage() }
        }
        scope.launch {
            combine(
                player.currentMediaItemIndex,
                player.songQueue,
                repeatMode,
            ) { currentIndex, queue, repeatMode ->
                AutoLoadMoreTrigger(
                    sessionId = queueSessionId,
                    currentIndex = currentIndex,
                    queueSize = queue.size,
                    currentSongId = queue.getOrNull(currentIndex)?.id,
                    shouldLoadMore =
                        shouldAutoLoadMore(
                            currentIndex = currentIndex,
                            queue = queue,
                            autoLoadMore = Settings.shared.autoLoadMore,
                            repeatMode = repeatMode,
                        ),
                )
            }.distinctUntilChanged()
                .collectLatest { trigger ->
                    if (playlistPage?.hasMore == true) {
                        if (shouldLoadPlaylistPage(trigger.currentIndex, trigger.queueSize)) schedulePlaylistPage()
                    } else if (trigger.shouldLoadMore && trigger.currentSongId != null) {
                        scheduleAutoLoadMore(trigger)
                    }
                }
        }
    }

    fun scheduleAutoLoadMore(trigger: AutoLoadMoreTrigger) {
        if (!PlaybackNetworkStateStore.current.connected) return
        if (!trigger.shouldLoadMore) return
        val currentSongId = trigger.currentSongId ?: return
        if (lastAutoLoadedSongId == currentSongId) return
        if (autoLoadMoreJob?.isActive == true) return
        val sessionId = trigger.sessionId
        if (sessionId != queueSessionId) return

        autoLoadMoreJob =
            scope.launch {
                try {
                    lastAutoLoadedSongId = currentSongId
                    performAutoLoadMore(sessionId, currentSongId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Timber.tag(TAG).e(e, "Failed to auto-load recommendations")
                }
            }
    }

    private suspend fun performAutoLoadMore(
        sessionId: Long,
        seedSongId: String?,
    ): Boolean {
        if (!PlaybackNetworkStateStore.current.connected) return false
        recommendationBootstrapJob?.join()
        if (!PlaybackNetworkStateStore.current.connected || sessionId != queueSessionId) return false
        if (!Settings.shared.autoLoadMore || repeatMode.value != Player.REPEAT_MODE_OFF) return false
        if (recommendationLockedSessionId == sessionId || radioSeedLockedSessionId == sessionId) return false

        val currentQueue = player.songQueue.value
        val currentIndex = player.currentMediaItemIndex.value
        if (currentIndex !in currentQueue.indices || hasUpcomingQueuedTracks(currentQueue, currentIndex)) {
            lastAutoLoadedSongId = null
            return false
        }

        val suggestedIndices =
            currentQueue.indices.filter { index ->
                index > currentIndex && currentQueue[index].queueSourceTitle.isRecommendedQueueSource()
            }

        if (suggestedIndices.isNotEmpty()) {
            val indicesToPromote = suggestedIndices.take(QUEUE_AUTO_LOAD_LIMIT)
            val updates =
                indicesToPromote.associateWith { index ->
                    currentQueue[index].copy(queueSourceTitle = QUEUE_SOURCE_AUTO_MIX)
                }
            player.updateQueueItems(updates)
            queuedSongIds.addAll(updates.values.map(SongItem::id))
            isFiniteQueue = false
            pendingRadioBootstrapSeedId = null
            onSave()

            val remainingSuggested = suggestedIndices.size - indicesToPromote.size
            if (remainingSuggested < 10) {
                fetchMoreSuggestions(sessionId, seedSongId ?: player.currentSong.value?.id)
            }
            return true
        }

        val seedId = seedSongId ?: player.currentSong.value?.id ?: recommendationSeedSongId ?: return false
        return fetchInitialOrMoreRecommendations(sessionId, seedId, promoteFirst = true)
    }

    private fun fetchMoreSuggestions(
        sessionId: Long,
        seedSongId: String?,
    ) {
        if (!PlaybackNetworkStateStore.current.connected) return
        val continuation = currentModeContinuation()
        val requestClassic = Settings.shared.classicRecommendations
        val seedId = seedSongId ?: recommendationSeedSongId ?: return
        scope.launch {
            try {
                val requestGeneration = ++recommendationRequestGeneration
                val page =
                    withQueueLoading {
                        withContext(Dispatchers.IO) {
                            if (continuation != null) {
                                GlobalYouTubeRepository.instance.continueRadioQueue(continuation)
                            } else {
                                GlobalYouTubeRepository.instance.startRadioQueue(seedId)
                            }
                        }
                    }
                applyMixPage(
                    firstPage = page,
                    expectedSessionId = sessionId,
                    expectedRequestGeneration = requestGeneration,
                    requestClassic = requestClassic,
                    replaceGeneratedSongs = false,
                    playlistId = radioQueuePlaylistId ?: "RDAMVM$seedId",
                    params = radioQueueParams,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.tag(TAG).w("Failed to fetch more suggestions type=%s", e::class.simpleName)
            }
        }
    }

    private suspend fun fetchInitialOrMoreRecommendations(
        sessionId: Long,
        seedSongId: String,
        promoteFirst: Boolean,
    ): Boolean {
        val continuation = currentModeContinuation()
        val requestClassic = Settings.shared.classicRecommendations

        var page: RadioQueuePage? = null
        if (continuation != null) {
            val seenContinuations = mutableSetOf<String>()
            var currentContinuation: String = continuation
            while (
                seenContinuations.size < MAX_RADIO_CONTINUATION_PAGES &&
                seenContinuations.add(currentContinuation) &&
                sessionId == queueSessionId
            ) {
                val token = currentContinuation
                val fetched =
                    try {
                        withQueueLoading {
                            withContext(Dispatchers.IO) {
                                GlobalYouTubeRepository.instance.continueRadioQueue(token)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                if (fetched != null && fetched.songs.isNotEmpty()) {
                    page = fetched
                    break
                }
                currentContinuation = fetched?.continuation ?: break
            }
        }

        if (page == null && sessionId == queueSessionId) {
            page =
                try {
                    withQueueLoading {
                        withContext(Dispatchers.IO) {
                            startCurrentRadioPage(seedSongId)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
        }

        if (!PlaybackNetworkStateStore.current.connected || page == null || sessionId != queueSessionId ||
            repeatMode.value != Player.REPEAT_MODE_OFF
        ) {
            return false
        }

        page = freshRadioPage(page, isCurrent = {
            (radioQueueExplicitFeed || requestClassic == Settings.shared.classicRecommendations) &&
                PlaybackNetworkStateStore.current.connected && sessionId == queueSessionId &&
                repeatMode.value == Player.REPEAT_MODE_OFF && canBootstrapRecommendations() &&
                !AndroidDeviceConnect.manager.remote.isFollowing && !AndroidListenTogetherManager.isGuestPlaybackLocked
        }, requestClassic = requestClassic) ?: return false

        val currentQueue = player.songQueue.value
        val retainedIds = currentQueue.mapTo(linkedSetOf(), SongItem::id)
        val rawAdditions =
            buildRadioQueueRecommendations(
                songs = page.songs,
                queuedSongIds = retainedIds,
                generatedQueueSourceTitle = QUEUE_SOURCE_RECOMMENDED,
                isBlocked = { song -> isSongBlocked(song.id) },
                songsOnly = player.queueSnapshots.value.recommendationsSongsOnly,
            )

        if (rawAdditions.isEmpty()) return false

        radioQueueContinuation = page.continuation
        radioQueueContinuationClassic = requestClassic
        radioQueuePlaylistId = radioQueuePlaylistId ?: "RDAMVM$seedSongId"

        val (toQueue, toSuggest) =
            if (promoteFirst) {
                rawAdditions.take(QUEUE_AUTO_LOAD_LIMIT).map { it.copy(queueSourceTitle = QUEUE_SOURCE_AUTO_MIX) } to
                    rawAdditions.drop(QUEUE_AUTO_LOAD_LIMIT)
            } else {
                emptyList<SongItem>() to rawAdditions
            }

        transitions.cancelNextTrackPreload()
        player.addToQueue(toQueue + toSuggest)
        recommendationHistory.remember(rawAdditions)
        queuedSongIds.clear()
        queuedSongIds.addAll(player.songQueue.value.map(SongItem::id))
        isFiniteQueue = false
        pendingRadioBootstrapSeedId = null
        onSave()

        return true
    }

    fun tryStartPreloadedNextAtEof(completedPlaybackInstanceId: Long): Boolean {
        if (transitions.isCrossfading || AndroidDeviceConnect.manager.remote.isActive ||
            AndroidListenTogetherManager.isGuestPlaybackLocked
        ) {
            return false
        }
        if (
            repeatedQueueIndex(
                repeatMode = repeatMode.value,
                currentIndex = player.currentMediaItemIndex.value,
                lastIndex = player.songQueue.value.lastIndex,
                hasMore = playlistPage?.hasMore == true,
            ) != null
        ) {
            return false
        }
        return transitions.startPreloadedNextAtEof(completedPlaybackInstanceId)
    }

    suspend fun advanceQueueAfterCurrent(completedPlaybackInstanceId: Long? = null) {
        if (transitions.consumeCrossfadeCompletion(completedPlaybackInstanceId) || transitions.isCrossfading) return
        if (completedPlaybackInstanceId != null && completedPlaybackInstanceId != player.currentPlaybackInstanceId) return
        if (AndroidDeviceConnect.manager.remote.isActive) {
            AndroidDeviceConnect.manager.remote.playbackEnded()
            return
        }
        if (AndroidListenTogetherManager.isGuestPlaybackLocked) return
        repeatedQueueIndex(
            repeatMode = repeatMode.value,
            currentIndex = player.currentMediaItemIndex.value,
            lastIndex = player.songQueue.value.lastIndex,
            hasMore = playlistPage?.hasMore == true,
        )?.let { index ->
            transitions.cancelNextTrackPreload()
            player.skipToQueueItem(index)
            return
        }
        if (completedPlaybackInstanceId != null && transitions.consumePreloadedNext(completedPlaybackInstanceId)) return
        val sessionId = queueSessionId

        if (player.currentMediaItemIndex.value < player.songQueue.value.lastIndex) {
            player.skipToNext()
            return
        }

        if (playlistPage?.hasMore == true) {
            schedulePlaylistPage()
            playlistPageJob?.join()
            if (sessionId != queueSessionId) return
            if (player.currentMediaItemIndex.value < player.songQueue.value.lastIndex) {
                player.skipToNext()
                return
            }
        }

        repeatedQueueIndex(
            repeatMode.value,
            player.currentMediaItemIndex.value,
            player.songQueue.value.lastIndex,
            hasMore = playlistPage?.hasMore == true,
        )?.let { index ->
            player.skipToQueueItem(index)
            return
        }

        if (isFiniteQueue && !Settings.shared.autoLoadMore) {
            player.skipToNext()
            return
        }

        autoLoadMoreJob?.join()
        if (sessionId != queueSessionId) return
        if (player.currentMediaItemIndex.value < player.songQueue.value.lastIndex) {
            player.skipToNext()
            return
        }

        if (Settings.shared.autoLoadMore) {
            val loaded = performAutoLoadMore(sessionId, player.currentSong.value?.id)
            if (loaded && sessionId == queueSessionId && player.currentMediaItemIndex.value < player.songQueue.value.lastIndex) {
                player.skipToNext()
                return
            }
        }

        if (sessionId != queueSessionId) return
        player.skipToNext()
    }

    suspend fun extendRadioQueue(shouldCommit: () -> Boolean): Boolean {
        if (!PlaybackNetworkStateStore.current.connected) return false
        val sessionId = queueSessionId
        if (playlistPage?.hasMore == true && shouldCommit()) {
            schedulePlaylistPage()
            playlistPageJob?.join()
            return shouldCommit() && sessionId == queueSessionId &&
                player.currentMediaItemIndex.value < player.songQueue.value.lastIndex
        }

        fun isCurrent(): Boolean =
            PlaybackNetworkStateStore.current.connected && shouldCommit() && sessionId == queueSessionId && !isFiniteQueue &&
                !AndroidDeviceConnect.manager.remote.isFollowing && !AndroidListenTogetherManager.isGuestPlaybackLocked
        recommendationBootstrapJob?.join()
        if (!isCurrent()) return false
        if (player.currentMediaItemIndex.value < player.songQueue.value.lastIndex) return true
        if (!Settings.shared.autoLoadMore || repeatMode.value != Player.REPEAT_MODE_OFF) return false
        val requestGeneration = ++recommendationRequestGeneration
        val requestClassic = Settings.shared.classicRecommendations
        val seenContinuations = mutableSetOf<String>()
        var continuation = currentModeContinuation()
        while (isCurrent() && seenContinuations.size < MAX_RADIO_CONTINUATION_PAGES) {
            val nextContinuation = continuation
            if (nextContinuation != null && !seenContinuations.add(nextContinuation)) break
            val seedId = recommendationSeedSongId ?: player.currentSong.value?.id ?: return false
            val page =
                withQueueLoading {
                    withContext(Dispatchers.IO) {
                        if (nextContinuation == null) {
                            GlobalYouTubeRepository.instance.startRadioQueue(seedId)
                        } else {
                            GlobalYouTubeRepository.instance.continueRadioQueue(nextContinuation)
                        }
                    }
                }
            if (!isCurrent()) return false
            val appended =
                applyMixPage(
                    firstPage = page,
                    expectedSessionId = sessionId,
                    expectedRequestGeneration = requestGeneration,
                    requestClassic = requestClassic,
                    replaceGeneratedSongs = false,
                    playlistId = radioQueuePlaylistId ?: "RDAMVM$seedId",
                    params = radioQueueParams,
                )
            if (appended) return player.currentMediaItemIndex.value < player.songQueue.value.lastIndex
            continuation = currentModeContinuation() ?: break
        }
        return false
    }

    private fun isSongBlocked(id: String): Boolean = BlockedContent.isSongBlocked(id)

    suspend fun <T> withQueueLoading(
        isPlaybackLoading: Boolean = false,
        block: suspend () -> T,
    ): T {
        queueLoadingOperations.incrementAndGet()
        _isQueueLoading.value = true
        if (isPlaybackLoading) {
            playbackLoadingOperations.incrementAndGet()
            _isPlaybackLoading.value = true
        }
        return try {
            block()
        } finally {
            if (queueLoadingOperations.decrementAndGet() == 0) _isQueueLoading.value = false
            if (isPlaybackLoading && playbackLoadingOperations.decrementAndGet() == 0) {
                _isPlaybackLoading.value = false
            }
        }
    }
}

internal class AndroidQueueTransitions(
    private val player: AndroidPlaybackPlayer,
    private val scope: CoroutineScope,
    private val audioCacheManager: AudioCacheManager,
    private val musicVideoResolver: MusicVideoResolver,
    private val queue: AndroidQueueCoordinator,
    private val fetchPlaybackResource: suspend (SongItem, Boolean) -> PlaybackResource?,
    private val onPreloadFailure: suspend (PlaybackResource, SongItem, Boolean, Throwable) -> Unit,
    private val onAdvance: suspend () -> Unit,
    private val episodeResumePosition: suspend (SongItem, Long) -> Long,
) {
    companion object {
        private const val TAG = "MusicService"
        private const val NEXT_RENDER_WAIT_TIMEOUT_MS = 5_000L
    }

    private var nextTrackPreloadJob: Job? = null
    private var nextTrackPreloadToken: AndroidPlaybackPlayer.PlaybackPreloadToken? = null
    private val nextTrackPreloadResourceState = MutableStateFlow<PlaybackResource?>(null)
    private var nextTrackPreloadResource: PlaybackResource?
        get() = nextTrackPreloadResourceState.value
        set(value) {
            nextTrackPreloadResourceState.value = value
        }
    private var nextTrackPreloadSong: SongItem? = null
    private var nextTrackPreloadSourceSong: SongItem? = null
    private var nextTrackPreloadExpectedInstanceId = 0L
    private var nextTrackPreloadAttempt: NextTrackPreloadAttempt? = null
    private val nextTrackPreloadInvalidation = MutableStateFlow(0L)
    private var crossfadeJob: Job? = null
    var isCrossfading = false
        private set
    private val crossfadeCompletionGuard = CrossfadeCompletionGuard()
    private val crossfadeController = PlaybackCrossfadeController<SongItem>()
    val crossfadeState: StateFlow<AndroidCrossfadeState?> = crossfadeController.state
    private val queuePreCacheScheduler = QueuePreCacheScheduler(scope)
    private val deferredSabrCacheSongs = linkedMapOf<String, SongItem>()
    private val pendingAutomaticCacheSongs = linkedMapOf<String, SongItem>()
    private val cacheRetryPolicy = CacheRetryPolicy(SystemClock::elapsedRealtime)
    private var cacheQueueSessionId: Long? = null
    private var preCacheJob: Job? = null

    fun observe(sleepTimer: SleepTimerController) {
        player.consumePreloadedNext = { consumePreloadedNext(player.currentPlaybackInstanceId) }

        scope.launch {
            nextTrackPreloadTriggers(
                playbackPosition = player.currentPosition,
                currentMediaItemIndex = player.currentMediaItemIndex,
                songQueue = player.songQueue,
                repeatMode = queue.repeatMode,
                invalidation = nextTrackPreloadInvalidation,
                currentPlaybackInstanceId = { player.currentPlaybackInstanceId },
                hasMore = { queue.playlistPage?.hasMore == true },
                stopAfterCurrentSong = { sleepTimer.isStopAfterCurrentSong },
                isPreloadedTargetActive = { instanceId, nextVideoId ->
                    val token = nextTrackPreloadToken
                    token != null && token.queueSongId == nextVideoId &&
                        nextTrackPreloadExpectedInstanceId == instanceId &&
                        player.isPreloadedPlaybackActive(token)
                },
            ).collectLatest { trigger ->
                if (trigger.shouldPreload && trigger.nextVideoId != null) {
                    if (!trigger.hasValidPreload) {
                        while (isCrossfading) delay(CROSSFADE_UPDATE_INTERVAL_MS.milliseconds)
                        if (nextTrackPreloadToken != null) cancelNextTrackPreload(resetAttempt = false)
                        delay(NEXT_TRACK_PRELOAD_SETTLE_DELAY_MS.milliseconds)
                        scheduleNextTrackPreload(trigger)
                    }
                } else if (nextTrackPreloadToken != null || nextTrackPreloadJob?.isActive == true) {
                    cancelNextTrackPreload()
                }
            }
        }

        scope.launch {
            combine(
                player.currentPosition,
                player.duration,
                player.isPlaying,
            ) { position, duration, isPlaying ->
                Triple(position, duration, isPlaying)
            }.collect { (position, duration, isPlaying) ->
                val songs = player.songQueue.value
                val next =
                    nextQueuedIndex(
                        songs.size,
                        player.currentMediaItemIndex.value,
                        queue.repeatMode.value,
                        queue.playlistPage?.hasMore == true,
                    )?.let(songs::getOrNull)
                        ?: return@collect
                val current = player.currentSong.value
                val isGapless =
                    Settings.shared.crossfadeGapless && songsShareAlbum(current, next)
                val crossfadeDurationMs =
                    playbackCrossfadeDurationMs(
                        enabled = Settings.shared.crossfadeEnabled,
                        preserveSameAlbumGapless = Settings.shared.crossfadeGapless,
                        sameAlbum = isGapless,
                        configuredDurationMs = (Settings.shared.crossfadeDuration * 1_000f).toLong().coerceAtLeast(1_000L),
                        outgoingDurationMs = duration,
                        incomingDurationMs = next.duration?.times(1_000L) ?: duration,
                    )
                if (
                    shouldStartAndroidCrossfade(
                        playbackPositionMs = position,
                        durationMs = duration,
                        crossfadeDurationMs = crossfadeDurationMs,
                        isPlaying = isPlaying,
                        crossfadeEnabled = Settings.shared.crossfadeEnabled,
                        isCrossfading = isCrossfading,
                        repeatMode = queue.repeatMode.value,
                        isGapless = isGapless,
                        stopAfterCurrentSong = sleepTimer.isStopAfterCurrentSong,
                    )
                ) {
                    startAndroidCrossfade()
                }
            }
        }

        scope.launch {
            combine(
                player.currentMediaItemIndex,
                player.songQueue,
                player.currentPlaybackResource,
                player.playbackStateFlow,
                nextTrackPreloadResourceState,
            ) { currentIndex, queue, resource, playbackState, preloaded ->
                val currentSongId = queue.getOrNull(currentIndex)?.id
                listOf(resource?.videoId, currentSongId, playbackState, preloaded?.videoId)
            }.combine(queue.repeatMode) { targets, repeat -> targets to repeat }
                .distinctUntilChanged()
                .collect { scheduleQueuePreCache(queue.queueSessionId) }
        }

        scope.launch {
            combine(player.isPlaying, player.currentSong) { playing, song -> playing to song }
                .distinctUntilChanged()
                .collect { (playing, _) -> if (playing) scheduleQueuePreCache(queue.queueSessionId) }
        }

        scope.launch {
            snapshotFlow { Triple(Settings.shared.videoViewerVisible, Settings.shared.crossfadeEnabled, Settings.shared.crossfadeGapless) }
                .distinctUntilChanged()
                .collect { cancelNextTrackPreload() }
        }

        scope.launch {
            snapshotFlow { Settings.shared.maxSongCacheSize }
                .distinctUntilChanged()
                .collect { cacheSize ->
                    // Captures that fit the new limit stay, so the song that plays still fills and reaches the cache.
                    withContext(Dispatchers.IO) {
                        if (cacheSize == 0) {
                            DirectPlaybackCache.clear()
                        } else {
                            DirectPlaybackCache.retainWithin(playbackCaptureBudgetBytes(cacheSize))
                        }
                    }
                    audioCacheManager.sabrPlaybackCache.clear()
                    if (cacheSize == 0) {
                        preCacheJob?.cancel()
                        preCacheJob = null
                        deferredSabrCacheSongs.clear()
                        pendingAutomaticCacheSongs.clear()
                        cancelSongCache()
                    } else {
                        scheduleQueuePreCache(queue.queueSessionId)
                        nextTrackPreloadResource?.let { resource ->
                            preCacheJob?.cancel()
                            preCacheJob =
                                scope.launch(Dispatchers.IO) {
                                    audioCacheManager.prefetchPlayback(resource)
                                }
                        }
                    }
                }
        }

        // Fetches the rest of the current stream once it plays, so the song reaches the cache before it ends.
        scope.launch {
            combine(
                snapshotFlow { Settings.shared.cacheWholeSongWhilePlaying },
                player.currentPlaybackResource,
                PlaybackNetworkStateStore.state.map { it.connected },
            ) { enabled, resource, connected -> cacheableAudioResource(resource)?.takeIf { enabled && connected && it.isDirectFile } }
                .distinctUntilChanged()
                .collectLatest { resource ->
                    if (resource == null) return@collectLatest
                    // Waiting for playback keeps the extra requests from slowing the start of the song.
                    player.isPlaying.first { it }
                    withContext(Dispatchers.IO) { DirectPlaybackCache.complete(resource) }
                }
        }
    }

    fun scheduleNextTrackPreload(trigger: NextTrackPreloadTrigger) {
        if (trigger.invalidationGeneration != nextTrackPreloadInvalidation.value) return
        if (AndroidDeviceConnect.manager.remote.isActive || AndroidListenTogetherManager.isGuestPlaybackLocked) return
        val nextVideoId = trigger.nextVideoId ?: return
        val preloadToken = nextTrackPreloadToken
        if (
            preloadToken?.queueSongId == trigger.nextVideoId &&
            nextTrackPreloadExpectedInstanceId == trigger.currentPlaybackInstanceId &&
            player.isPreloadedPlaybackActive(preloadToken)
        ) {
            return
        }
        val sessionId = queue.queueSessionId
        val currentVideoId = player.currentPlaybackResource.value?.videoId ?: return
        val nextSong =
            player.songQueue.value
                .getOrNull(player.currentMediaItemIndex.value + 1)
                ?.takeIf { it.id == trigger.nextVideoId } ?: return
        val sourceSong = SongMetadataState.apply(nextSong)
        val wantNextVideo =
            shouldRequestQueueVideo(
                isVideoSong = nextSong.isVideoSong,
                isVideoModeActive = Settings.shared.videoViewerVisible,
                isLocal = nextSong.isLocal || nextSong.id.startsWith("local_"),
                isPodcast = nextSong.isPodcast,
                videoPlaybackEnabled = Settings.shared.musicVideoPlaybackEnabled,
            )
        val attempt = NextTrackPreloadAttempt(trigger.currentPlaybackInstanceId, nextSong.id, wantNextVideo)
        if (nextTrackPreloadAttempt == attempt) return
        cancelNextTrackPreload(resetAttempt = false)
        nextTrackPreloadAttempt = attempt
        nextTrackPreloadJob =
            scope.launch {
                if (!isCurrentPreloadTarget(sessionId, trigger, currentVideoId, nextSong, wantNextVideo)) return@launch
                val cachedAudio =
                    if (!wantNextVideo && nextSong.canSwitchToAudioTrack) {
                        audioCacheManager.getCachedPlaybackResource(sourceSong)
                    } else {
                        null
                    }
                val selection =
                    resolveAndroidAudioTrackSelection(
                        sourceSong = sourceSong,
                        positionMs = 0L,
                        wantVideo = wantNextVideo,
                        cachedAudio = cachedAudio,
                        sourceIsDownloaded = cachedAudio != null && audioCacheManager.isDownloaded(sourceSong.id),
                        allowCounterpartLookup =
                            canSwapToAudioCounterpart(
                                videoPlaybackEnabled = Settings.shared.musicVideoPlaybackEnabled,
                                networkConnected = PlaybackNetworkStateStore.current.connected,
                                remotePlaybackActive = AndroidDeviceConnect.manager.remote.isActive,
                                guestPlaybackLocked = AndroidListenTogetherManager.isGuestPlaybackLocked,
                            ),
                        isCounterpartAllowed = { !BlockedContent.isBlocked(it) },
                        resolveMusicTrack = musicVideoResolver::resolveMusicTrack,
                    )
                var playbackSong = selection.song
                var playbackPositionMs = selection.positionMs
                var resource = selection.cachedAudio ?: fetchPlaybackResource(playbackSong, wantNextVideo)
                if (resource == null && playbackSong.id != nextSong.id) {
                    playbackSong = sourceSong
                    playbackPositionMs = 0L
                    resource = cachedAudio ?: fetchPlaybackResource(playbackSong, wantNextVideo)
                }
                if (resource == null || !isCurrentPreloadTarget(sessionId, trigger, currentVideoId, nextSong, wantNextVideo)) {
                    return@launch
                }
                if (playbackSong.isPodcast && episodeResumePosition(playbackSong, resource.durationSeconds?.times(1000L) ?: 0L) > 0L) {
                    return@launch
                }
                var token =
                    withContext(Dispatchers.IO) {
                        player.prepareNextTrack(
                            resource = resource,
                            expectedCurrentPlaybackInstanceId = trigger.currentPlaybackInstanceId,
                            expectedCurrentVideoId = currentVideoId,
                            startPaused = true,
                            queueSongId = nextSong.id,
                            positionMs = playbackPositionMs,
                            playbackSong = playbackSong,
                            sourceSong = sourceSong,
                            onFailure = preloadFailureHandler(resource, playbackSong, wantNextVideo),
                        )
                    }
                if (token == null && playbackSong.id != nextSong.id) {
                    playbackSong = sourceSong
                    playbackPositionMs = 0L
                    resource = cachedAudio ?: fetchPlaybackResource(playbackSong, wantNextVideo) ?: return@launch
                    token =
                        withContext(Dispatchers.IO) {
                            player.prepareNextTrack(
                                resource = resource,
                                expectedCurrentPlaybackInstanceId = trigger.currentPlaybackInstanceId,
                                expectedCurrentVideoId = currentVideoId,
                                startPaused = true,
                                queueSongId = nextSong.id,
                                positionMs = playbackPositionMs,
                                playbackSong = playbackSong,
                                sourceSong = sourceSong,
                                onFailure = preloadFailureHandler(resource, playbackSong, wantNextVideo),
                            )
                        }
                }
                val preparedToken = token ?: return@launch
                if (!isCurrentPreloadTarget(sessionId, trigger, currentVideoId, nextSong, wantNextVideo)) {
                    if (player.isPreloadedPlaybackActive(preparedToken)) player.cancelNext()
                    return@launch
                }
                nextTrackPreloadToken = preparedToken
                nextTrackPreloadResource = resource
                nextTrackPreloadSong = playbackSong
                nextTrackPreloadSourceSong = sourceSong
                nextTrackPreloadExpectedInstanceId = trigger.currentPlaybackInstanceId
                preCacheJob?.cancel()
                preCacheJob =
                    scope.launch(Dispatchers.IO) {
                        audioCacheManager.prefetchPlayback(resource)
                    }
            }
    }

    private fun preloadFailureHandler(
        resource: PlaybackResource,
        song: SongItem,
        wantVideo: Boolean,
    ): (Throwable) -> Unit =
        { error ->
            scope.launch(Dispatchers.IO) { onPreloadFailure(resource, song, wantVideo, error) }
        }

    fun cancelNextTrackPreload(resetAttempt: Boolean = true) {
        preCacheJob?.cancel()
        preCacheJob = null
        nextTrackPreloadJob?.cancel()
        nextTrackPreloadJob = null
        nextTrackPreloadToken = null
        nextTrackPreloadResource = null
        nextTrackPreloadSong = null
        nextTrackPreloadSourceSong = null
        nextTrackPreloadExpectedInstanceId = 0L
        if (resetAttempt) {
            nextTrackPreloadAttempt = null
            nextTrackPreloadInvalidation.value++
        }
        player.cancelNext()
    }

    fun startAndroidCrossfade() {
        if (AndroidDeviceConnect.manager.remote.isActive || AndroidListenTogetherManager.isGuestPlaybackLocked) return
        val token = nextTrackPreloadToken ?: return
        val resource = nextTrackPreloadResource ?: return
        val expectedInstanceId = nextTrackPreloadExpectedInstanceId
        if (player.currentSong.value == null) return
        val nextSong = nextTrackPreloadSong ?: player.songQueue.value.firstOrNull { it.id == token.queueSongId } ?: return
        if (expectedInstanceId != player.currentPlaybackInstanceId) return
        if (!isPreloadedPlaybackModeCurrent()) {
            cancelNextTrackPreload()
            return
        }
        isCrossfading = true
        crossfadeCompletionGuard.arm(expectedInstanceId)
        crossfadeJob?.cancel()
        crossfadeJob =
            scope.launch {
                if (!isPreloadedPlaybackModeCurrent() || !player.startNextPlayback()) {
                    val advanceAfterAbort = crossfadeCompletionGuard.takeConsumedCompletion()
                    crossfadeCompletionGuard.clear()
                    cancelNextTrackPreload(resetAttempt = false)
                    isCrossfading = false
                    if (advanceAfterAbort) onAdvance()
                    return@launch
                }
                val endPositionMs = player.duration.value
                val renderWaitStartedAt = SystemClock.elapsedRealtime()
                while (
                    isActive && isPreloadedPlaybackModeCurrent() && player.isPreloadedPlaybackActive(token) &&
                    !player.isNextPlaybackRendering &&
                    SystemClock.elapsedRealtime() - renderWaitStartedAt < NEXT_RENDER_WAIT_TIMEOUT_MS
                ) {
                    delay(CROSSFADE_UPDATE_INTERVAL_MS.milliseconds)
                }
                if (!isPreloadedPlaybackModeCurrent() || !player.isPreloadedPlaybackActive(token) || !player.isNextPlaybackRendering) {
                    val advanceAfterAbort = crossfadeCompletionGuard.takeConsumedCompletion()
                    crossfadeCompletionGuard.clear()
                    cancelNextTrackPreload()
                    isCrossfading = false
                    crossfadeJob = null
                    if (advanceAfterAbort) onAdvance()
                    return@launch
                }
                val startPositionMs = player.getRealtimePositionMs()
                var progress = if (crossfadeCompletionGuard.hasConsumedCompletion) 1f else 0f
                crossfadeController.start(
                    nextSong = nextSong,
                    outgoingSong = player.currentSong.value,
                    positionMs = player.nextPlaybackPositionMs,
                    durationMs = player.nextPlaybackDurationMs,
                )
                val playbackActive =
                    combine(player.wantsPlaybackState, player.isPlaying, player.playbackStateFlow) { requested, playing, state ->
                        requested && (playing || state == Player.STATE_ENDED)
                    }
                runCrossfadeFrames(playbackActive) {
                    if (AndroidDeviceConnect.manager.remote.isActive || AndroidListenTogetherManager.isGuestPlaybackLocked) {
                        cancelAndroidCrossfade()
                        cancelNextTrackPreload()
                        return@launch
                    }
                    if (!isPreloadedPlaybackModeCurrent() || !player.isPreloadedPlaybackActive(token)) {
                        val advanceAfterAbort = crossfadeCompletionGuard.takeConsumedCompletion()
                        player.setTransitionVolume(100f)
                        crossfadeController.cancel()
                        crossfadeCompletionGuard.clear()
                        cancelNextTrackPreload()
                        isCrossfading = false
                        crossfadeJob = null
                        if (advanceAfterAbort) onAdvance()
                        return@launch
                    }
                    progress =
                        maxOf(
                            progress,
                            playbackCrossfadeProgress(
                                startPositionMs,
                                endPositionMs,
                                player.getRealtimePositionMs(),
                                outgoingHasEnded = crossfadeCompletionGuard.hasConsumedCompletion,
                            ),
                        )
                    val (outgoingGain, incomingGain) = playbackCrossfadeGains(progress)
                    player.setCrossfadeVolumes(outgoingGain * 100f, incomingGain * 100f)
                    crossfadeController.update(
                        progress = progress,
                        positionMs = player.nextPlaybackPositionMs,
                        durationMs = player.nextPlaybackDurationMs,
                    )
                    progress < 1f
                }
                crossfadeController.complete()
                var advanceAfterAbort = false
                if (
                    expectedInstanceId == player.currentPlaybackInstanceId && isPreloadedPlaybackModeCurrent() &&
                    player.swapToPreloadedQueueNext(token, resource, preloadedQueueSongForPromotion())
                ) {
                    crossfadeCompletionGuard.discardConsumedCompletion()
                    nextTrackPreloadJob = null
                    nextTrackPreloadToken = null
                    nextTrackPreloadResource = null
                    nextTrackPreloadSong = null
                    nextTrackPreloadSourceSong = null
                    nextTrackPreloadExpectedInstanceId = 0L
                    nextTrackPreloadAttempt = null
                } else {
                    crossfadeController.cancel()
                    advanceAfterAbort = crossfadeCompletionGuard.takeConsumedCompletion()
                    player.setCrossfadeVolumes(100f, 0f)
                    cancelNextTrackPreload(resetAttempt = false)
                    if (!advanceAfterAbort && expectedInstanceId == player.currentPlaybackInstanceId) player.skipToNext()
                }
                isCrossfading = false
                crossfadeJob = null
                if (advanceAfterAbort) onAdvance()
            }
    }

    fun cancelAndroidCrossfade() {
        crossfadeJob?.cancel()
        crossfadeJob = null
        crossfadeController.cancel()
        crossfadeCompletionGuard.clear()
        if (isCrossfading) {
            player.setCrossfadeVolumes(100f, 0f)
        }
        player.cancelNext()
        isCrossfading = false
    }

    fun cancelSongCache() {
        queuePreCacheScheduler.cancel()
    }

    private fun activeSabrCacheIds(): Set<String> =
        activeSabrCacheTargets(
            current = player.currentPlaybackResource.value,
            currentSongId = player.currentSong.value?.id,
            playbackState = player.playbackStateFlow.value,
            preloaded = nextTrackPreloadResource,
            preloadedSongId = nextTrackPreloadToken?.queueSongId,
        )

    fun scheduleQueuePreCache(sessionId: Long) {
        if (cacheQueueSessionId != sessionId) {
            cacheQueueSessionId = sessionId
            deferredSabrCacheSongs.clear()
            cacheRetryPolicy.reset()
        }
        if (Settings.shared.maxSongCacheSize == 0) {
            deferredSabrCacheSongs.clear()
            cancelSongCache()
            return
        }
        val currentResource = player.currentPlaybackResource.value
        val currentSong = player.currentSong.value
        pendingAutomaticCacheSongs.clear()
        automaticCacheTracks(currentSong, currentResource, player.isPlaying.value)
            .forEach { pendingAutomaticCacheSongs[it.id] = it }
        val targets = (deferredSabrCacheSongs.values + pendingAutomaticCacheSongs.values).distinctBy { it.id }
        if (targets.isEmpty()) return
        queuePreCacheScheduler.schedule {
            cacheQueueSequentially(
                targets = targets.filter { cacheRetryPolicy.canAttempt(it.id) },
                isCurrent = { sessionId == queue.queueSessionId },
                isCached = { id ->
                    audioCacheManager.isCached(id).also { cached ->
                        if (cached) {
                            audioCacheManager.sabrPlaybackCache.discard(id)
                            deferredSabrCacheSongs.remove(id)
                            pendingAutomaticCacheSongs.remove(id)
                            cacheRetryPolicy.succeeded(id)
                        }
                    }
                },
                cache = { song ->
                    if (!song.isLocal) {
                        cacheWhenSabrReleased(
                            song = song,
                            deferred = deferredSabrCacheSongs,
                            activeIds = ::activeSabrCacheIds,
                            resolve = {
                                val direct =
                                    player.currentPlaybackResource.value?.takeIf { it.videoId == song.id && !it.isSabr }
                                        ?: nextTrackPreloadResource?.takeIf { it.videoId == song.id && !it.isSabr }
                                val sabr = audioCacheManager.sabrPlaybackCache.candidate(song.id)
                                if (direct != null) {
                                    direct
                                } else if (sabr?.capture != null) {
                                    sabr.resource
                                } else if ((sabr != null || deferredSabrCacheSongs.containsKey(song.id)) &&
                                    sabr?.canDownload(Settings.shared.historyDuration) != true
                                ) {
                                    deferredSabrCacheSongs.remove(song.id)
                                    null
                                } else {
                                    fetchPlaybackResource(song, false).also { if (it == null) cacheRetryPolicy.failed(song.id) }
                                }
                            },
                            store = { resource ->
                                audioCacheManager.cacheSong(
                                    song = song,
                                    resource = resource,
                                    playbackInstanceId = player.currentPlaybackInstanceId,
                                    isCurrentSong = song.id == player.currentSong.value?.id,
                                )
                                audioCacheManager.isCached(resource.musicVideoId ?: song.id).also { cached ->
                                    if (cached) {
                                        pendingAutomaticCacheSongs.remove(song.id)
                                        cacheRetryPolicy.succeeded(song.id)
                                    } else if (resource.isSabr) {
                                        cacheRetryPolicy.failed(song.id)
                                    }
                                }
                            },
                        )
                    }
                },
                onFailure = { song, error ->
                    cacheRetryPolicy.failed(song.id)
                    Timber.tag(TAG).w(error, "Failed to cache song in queue: %s", song.id)
                },
            )
        }
    }

    fun consumeCrossfadeCompletion(completedPlaybackInstanceId: Long?): Boolean =
        crossfadeCompletionGuard.consume(completedPlaybackInstanceId)

    fun startPreloadedNextAtEof(completedPlaybackInstanceId: Long): Boolean {
        val token = nextTrackPreloadToken ?: return false
        if (!isPreloadedPlaybackModeCurrent()) {
            cancelNextTrackPreload()
            return false
        }
        if (nextTrackPreloadResource == null || nextTrackPreloadExpectedInstanceId != completedPlaybackInstanceId ||
            player.songQueue.value
                .getOrNull(player.currentMediaItemIndex.value + 1)
                ?.id != token.queueSongId ||
            !player.isPreloadedPlaybackActive(token)
        ) {
            return false
        }
        player.setNextVolume(100f)
        return player.startNextPlayback().also { if (!it) player.setNextVolume(0f) }
    }

    fun consumePreloadedNext(completedPlaybackInstanceId: Long): Boolean {
        val token = nextTrackPreloadToken ?: return false
        val resource = nextTrackPreloadResource ?: return false
        if (!isPreloadedPlaybackModeCurrent() || nextTrackPreloadExpectedInstanceId != completedPlaybackInstanceId ||
            AndroidDeviceConnect.manager.remote.isActive || AndroidListenTogetherManager.isGuestPlaybackLocked
        ) {
            cancelNextTrackPreload()
            return false
        }
        val swapped = player.swapToPreloadedQueueNext(token, resource, preloadedQueueSongForPromotion())
        nextTrackPreloadJob = null
        nextTrackPreloadToken = null
        nextTrackPreloadResource = null
        nextTrackPreloadSong = null
        nextTrackPreloadSourceSong = null
        nextTrackPreloadExpectedInstanceId = 0L
        nextTrackPreloadAttempt = null
        if (swapped) crossfadeController.cancel() else player.cancelNext()
        return swapped
    }

    private fun isPreloadedPlaybackModeCurrent(): Boolean {
        val sourceSong = nextTrackPreloadSourceSong ?: return false
        val attempt = nextTrackPreloadAttempt ?: return false
        return isQueuePlaybackModeCurrent(
            song = sourceSong,
            requestedWantVideo = attempt.wantVideo,
            currentVideoViewerVisible = Settings.shared.videoViewerVisible,
            videoPlaybackEnabled = Settings.shared.musicVideoPlaybackEnabled,
        )
    }

    private fun preloadedQueueSongForPromotion(): SongItem? {
        val sourceSong = nextTrackPreloadSourceSong ?: return nextTrackPreloadSong
        val selectedSong = nextTrackPreloadSong ?: return null
        val queueSong =
            player.songQueue.value
                .getOrNull(player.currentMediaItemIndex.value + 1)
                ?.takeIf { it.id == nextTrackPreloadToken?.queueSongId }
                ?.let(SongMetadataState::apply) ?: return selectedSong
        return mergeSelectedQueueSong(selectedSong, sourceSong, queueSong)
    }

    private fun isCurrentPreloadTarget(
        sessionId: Long,
        trigger: NextTrackPreloadTrigger,
        currentVideoId: String,
        nextSong: SongItem,
        wantVideo: Boolean,
    ): Boolean =
        !AndroidDeviceConnect.manager.remote.isActive &&
            !AndroidListenTogetherManager.isGuestPlaybackLocked &&
            sessionId == queue.queueSessionId &&
            trigger.invalidationGeneration == nextTrackPreloadInvalidation.value &&
            player.currentPlaybackInstanceId == trigger.currentPlaybackInstanceId &&
            player.currentPlaybackResource.value?.videoId == currentVideoId &&
            player.songQueue.value
                .getOrNull(player.currentMediaItemIndex.value + 1)
                ?.id == nextSong.id &&
            shouldRequestQueueVideo(
                isVideoSong = nextSong.isVideoSong,
                isVideoModeActive = Settings.shared.videoViewerVisible,
                isLocal = nextSong.isLocal || nextSong.id.startsWith("local_"),
                isPodcast = nextSong.isPodcast,
                videoPlaybackEnabled = Settings.shared.musicVideoPlaybackEnabled,
            ) == wantVideo

    internal data class NextTrackPreloadAttempt(
        val currentPlaybackInstanceId: Long,
        val nextVideoId: String,
        val wantVideo: Boolean,
    )
}

internal suspend fun cacheQueueSequentially(
    targets: List<SongItem>,
    isCurrent: () -> Boolean,
    isCached: suspend (String) -> Boolean,
    cache: suspend (SongItem) -> Unit,
    onFailure: (SongItem, Exception) -> Unit,
) {
    for (song in targets) {
        if (!isCurrent()) return
        try {
            if (!isCached(song.id)) cache(song)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            onFailure(song, error)
        }
    }
}

internal class AndroidVideoModeController(
    private val player: AndroidPlaybackPlayer,
    private val scope: CoroutineScope,
    private val musicVideoResolver: MusicVideoResolver,
    private val streamResolver: StreamResolver,
    private val withPlaybackLoading: suspend (suspend () -> PlaybackResource?) -> PlaybackResource?,
    private val fetchPlaybackResource: suspend (SongItem, Boolean) -> PlaybackResource?,
    private val onError: (String) -> Unit,
    private val isDownloaded: suspend (String) -> Boolean,
) {
    companion object {
        private const val MUSIC_VIDEO_TAG = "MusicVideo"
        private const val AUTO_QUALITY_POLL_MS = 2_000L
        private const val AUTO_QUALITY_COOLDOWN_MS = 15_000L
        private const val STALL_MS = 4_000L
        private const val UPSWITCH_BACKOFF_MS = 60_000L
        private const val MAX_UPSWITCH_BACKOFF_MS = 600_000L
        private const val SEEK_JUMP_MS = 5_000L
    }

    private val _isVideoModeActive = MutableStateFlow(false)
    val isVideoModeActive: StateFlow<Boolean> = _isVideoModeActive.asStateFlow()
    private val _isVideoModeResolving = MutableStateFlow(false)
    val isVideoModeResolving: StateFlow<Boolean> = _isVideoModeResolving.asStateFlow()
    private val _isVideoViewerVisible = MutableStateFlow(Settings.shared.videoViewerVisible)
    val isVideoViewerVisible: StateFlow<Boolean> = _isVideoViewerVisible.asStateFlow()
    private var videoModeJob: Job? = null
    private var videoModeGeneration = 0L
    private var videoModeSongId: String? = null
    private var videoModePositionMap: CounterpartPositionMap? = null
    private var videoModeOriginalAudioSong: SongItem? = null

    init {
        scope.launch { runSabrAutoQuality() }
    }

    private suspend fun runSabrAutoQuality() {
        var lastPositionMs = -1L
        var bufferingSinceMs: Long? = null
        var nextDecisionAtMs = 0L
        var upswitchBlockedUntilMs = 0L
        var upswitchBackoffMs = UPSWITCH_BACKOFF_MS
        // A downswitch that never commits keeps the old rung playing; descend from the attempted rung next time.
        var failedDownswitch: Pair<PlaybackResource, Int>? = null
        while (true) {
            combine(
                player.currentPlaybackResource,
                player.wantsPlaybackState,
                _isVideoModeActive,
                snapshotFlow { Settings.shared.musicVideoQuality },
            ) { resource, wantsPlayback, videoActive, quality ->
                wantsPlayback && videoActive && quality == MusicVideoQuality.AUTO &&
                    resource?.hasSabrVideo == true && resource.videoHeight != null &&
                    resource.sabrVideoBootstrap?.videoVariants?.isNotEmpty() == true
            }.first { eligible ->
                if (!eligible) {
                    bufferingSinceMs = null
                    lastPositionMs = -1L
                }
                eligible
            }
            delay(AUTO_QUALITY_POLL_MS)
            val resource = player.currentPlaybackResource.value
            val song = player.currentSong.value
            val variants = resource?.sabrVideoBootstrap?.videoVariants.orEmpty()
            val currentHeight = failedDownswitch?.takeIf { it.first === resource }?.second ?: resource?.videoHeight
            if (
                resource == null || song == null || !player.wantsPlayback || currentHeight == null || !resource.hasSabrVideo ||
                variants.isEmpty() ||
                !_isVideoModeActive.value || videoModeJob?.isActive == true ||
                Settings.shared.musicVideoQuality != MusicVideoQuality.AUTO
            ) {
                bufferingSinceMs = null
                continue
            }
            val now = SystemClock.elapsedRealtime()
            val positionMs = player.getRealtimePositionMs()
            val buffering = player.playbackStateFlow.value == Player.STATE_BUFFERING && player.wantsPlayback
            // A seek also buffers; restart the stall clock whenever the position jumps.
            bufferingSinceMs = if (buffering && abs(positionMs - lastPositionMs) < SEEK_JUMP_MS) bufferingSinceMs ?: now else null
            lastPositionMs = positionMs
            if (now < nextDecisionAtMs) continue
            val stalled = bufferingSinceMs?.let { now - it >= STALL_MS } == true
            val maxHeight =
                androidVideoMaxHeight(MusicVideoQuality.AUTO, automaticVideoMaxHeight(bandwidthBps = Long.MAX_VALUE)) ?: continue
            val bandwidthBps = PlaybackBandwidthMeter.recentBandwidthBps()
            val next =
                nextAutoSabrVideoVariant(
                    variants = variants,
                    currentHeight = currentHeight,
                    maxHeight = maxHeight,
                    bandwidthBps = bandwidthBps,
                    audioBitrate = resource.bitrate ?: 0,
                    stalled = stalled,
                    allowUpswitch = now >= upswitchBlockedUntilMs && player.isPlaying.value,
                ) ?: continue
            val upswitch = next.height > currentHeight
            val committed =
                player.prepareAndPlay(
                    seekSource = PlaybackSeekSource("replacement", mapOf("reason" to "video_mode")),
                    song = song,
                    resource = resource.withSabrVideoVariant(next),
                    positionMs = player.getRealtimePositionMs(),
                    resumePlayback = player.wantsPlayback,
                    shouldCommit = {
                        player.currentPlaybackResource.value === resource && _isVideoModeActive.value &&
                            Settings.shared.musicVideoQuality == MusicVideoQuality.AUTO
                    },
                    positionMsProvider = player::getRealtimePositionMs,
                    // A stalled player has nothing to keep playing; warming a second one would only split the bandwidth.
                    replaceInForeground = !upswitch,
                )
            nextDecisionAtMs = SystemClock.elapsedRealtime() + AUTO_QUALITY_COOLDOWN_MS
            bufferingSinceMs = null
            if (upswitch && committed) {
                upswitchBackoffMs = UPSWITCH_BACKOFF_MS
            } else {
                upswitchBlockedUntilMs = nextDecisionAtMs + upswitchBackoffMs
                if (upswitch) upswitchBackoffMs = (upswitchBackoffMs * 2).coerceAtMost(MAX_UPSWITCH_BACKOFF_MS)
            }
            failedDownswitch = if (committed || upswitch) null else resource to next.height
            PlaybackEventLog.info(
                PlaybackEventKind.PLAYER,
                "Auto quality ${if (committed) "switched" else "could not switch"} SABR video from ${currentHeight}p to " +
                    "${next.height}p (itag ${next.format.itag}).",
                videoId = resource.videoId,
                clientName = resource.clientName,
                profileId = resource.profileId,
                details = mapOf("bandwidthBps" to bandwidthBps.toString(), "stalled" to stalled.toString()),
            )
        }
    }

    fun markQueueTarget(songId: String) {
        if (songId != videoModeSongId) {
            videoModeOriginalAudioSong = null
            videoModePositionMap = null
        }
        videoModeSongId = songId
    }

    fun onSongChanged(song: SongItem?) {
        if ((_isVideoModeActive.value || _isVideoModeResolving.value) && song?.id != videoModeSongId) clearVideoMode()
    }

    fun selectVideoForQueue(song: SongItem) {
        if (!song.isVideoSong || song.isPodcast || !Settings.shared.musicVideoPlaybackEnabled || song.isLocal ||
            song.id.startsWith("local_")
        ) {
            return
        }
        clearVideoMode()
        setVideoViewerVisible(true)
    }

    fun onPreloadedPlaybackCommitted(
        song: SongItem,
        resource: PlaybackResource,
    ) {
        val hasVideo = shouldActivateQueueVideoMode(_isVideoViewerVisible.value, resource.hasVideo)
        onQueuePlaybackStarted(song, hasVideo, resource)
    }

    fun onQueuePlaybackStarted(
        song: SongItem,
        hasVideo: Boolean,
        resource: PlaybackResource? = null,
    ) {
        markQueueTarget(song.id)
        if (hasVideo && resource?.videoId == song.id && resource.musicVideoId != null) {
            videoModeOriginalAudioSong = null
            videoModePositionMap = resource.musicVideoPositionMap
        } else if (!hasVideo || !song.isVideoSong) {
            videoModeOriginalAudioSong = null
            videoModePositionMap = null
        }
        _isVideoModeActive.value = hasVideo
        videoModeSongId = song.id.takeIf { hasVideo }
    }

    fun toggleVideoMode() {
        if (!Settings.shared.musicVideoPlaybackEnabled || _isVideoModeResolving.value) return
        val sync = AndroidDeviceConnect.manager.remote
        if (AndroidListenTogetherManager.isGuestPlaybackLocked) {
            if (sync.isActive) sync.reportError(DcSyncError.NOT_ALLOWED)
            return
        }
        player.currentSong.value ?: return
        setVideoMode(!_isVideoViewerVisible.value)
    }

    fun setVideoMode(wantVideo: Boolean) {
        if (AndroidDeviceConnect.manager.remote.isFollowing) return
        if (wantVideo && !Settings.shared.musicVideoPlaybackEnabled) return
        if (!wantVideo && _isVideoModeResolving.value && !_isVideoModeActive.value) {
            clearVideoMode(resetViewerPreference = true)
        } else if (wantVideo && !_isVideoModeActive.value) {
            if (!_isVideoModeResolving.value) requestVideoMode(wantVideo = true)
        } else if (!wantVideo && _isVideoModeActive.value) {
            requestVideoMode(wantVideo = false)
        } else {
            setVideoViewerVisible(wantVideo)
        }
    }

    fun changeMusicVideoResolution(quality: MusicVideoQuality) {
        if (Settings.shared.musicVideoQuality == quality) return
        Settings.shared.musicVideoQuality = quality
        if (_isVideoModeActive.value) requestVideoMode(wantVideo = true)
    }

    private fun requestVideoMode(wantVideo: Boolean) {
        if (wantVideo && !Settings.shared.musicVideoPlaybackEnabled) return
        val sourceSong = player.currentSong.value ?: return
        val sync = AndroidDeviceConnect.manager.remote
        val syncSessionId = sync.state.value.sessionId
        val syncQueueRevision = sync.queueRevision
        val syncTrackRevision = sync.trackRevision
        val wasVideoModeActive = _isVideoModeActive.value
        if (sourceSong.id.startsWith("local_")) {
            Timber.tag(MUSIC_VIDEO_TAG).d(
                "mode request ignored videoId=%s wantVideo=%s local=%s",
                sourceSong.id,
                wantVideo,
                sourceSong.id.startsWith("local_"),
            )
            return
        }
        val isPodcastEpisode = sourceSong.isPodcast
        val target =
            PlaybackTarget(
                songId = sourceSong.id,
                playbackInstanceId = player.currentPlaybackInstanceId,
                queueRequestId = player.latestQueuePlaybackRequestId,
            )
        val generation = ++videoModeGeneration
        videoModeSongId = sourceSong.id

        videoModeJob?.cancel()
        _isVideoModeResolving.value = true
        Timber.tag(MUSIC_VIDEO_TAG).d(
            "mode request generation=%d sourceVideoId=%s wantVideo=%s sourceIsVideo=%s instance=%d queueRequest=%d positionMs=%d playing=%s playWhenReady=%s",
            generation,
            sourceSong.id,
            wantVideo,
            sourceSong.isVideoSong,
            target.playbackInstanceId,
            target.queueRequestId,
            player.getRealtimePositionMs(),
            player.isPlaying.value,
            player.wantsPlayback,
        )
        PlaybackEventLog.info(
            PlaybackEventKind.PLAYER,
            "Android video mode requested.",
            videoId = sourceSong.id,
            details =
                mapOf(
                    "wantVideo" to wantVideo.toString(),
                    "videoModeActive" to wasVideoModeActive.toString(),
                    "videoViewerVisible" to _isVideoViewerVisible.value.toString(),
                    "playbackInstanceId" to target.playbackInstanceId.toString(),
                    "queueRequestId" to target.queueRequestId.toString(),
                    "playbackPositionMs" to player.getRealtimePositionMs().toString(),
                ),
        )
        videoModeJob =
            scope.launch {
                try {
                    var playbackSong = sourceSong
                    var positionMap: CounterpartPositionMap? = null
                    val originalAudio = originalAudioForVideo(sourceSong.id, videoModeSongId, videoModeOriginalAudioSong)
                    if (wantVideo && !sourceSong.isVideoSong && !isPodcastEpisode) {
                        when (val result = musicVideoResolver.resolveMusicVideo(sourceSong)) {
                            is MusicVideoResult.Found -> {
                                Timber.tag(MUSIC_VIDEO_TAG).d(
                                    "counterpart video found generation=%d sourceVideoId=%s targetVideoId=%s mappedPosition=%s",
                                    generation,
                                    sourceSong.id,
                                    result.videoId,
                                    result.positionMap != null,
                                )
                                playbackSong = GlobalYouTubeRepository.instance.getSongMetadata(result.videoId)
                                    ?: throw IOException(getString(Res.string.music_video_unavailable))
                                positionMap = result.positionMap
                            }

                            MusicVideoResult.NotFound -> {
                                Timber.tag(MUSIC_VIDEO_TAG).w(
                                    "counterpart video not found generation=%d sourceVideoId=%s",
                                    generation,
                                    sourceSong.id,
                                )
                                if (isCurrentVideoModeTarget(target, generation)) {
                                    onError(getString(Res.string.music_video_not_found))
                                }
                                return@launch
                            }

                            MusicVideoResult.Error -> {
                                Timber.tag(MUSIC_VIDEO_TAG).w(
                                    "counterpart video lookup failed generation=%d sourceVideoId=%s",
                                    generation,
                                    sourceSong.id,
                                )
                                if (isCurrentVideoModeTarget(target, generation)) {
                                    onError(getString(Res.string.music_video_unavailable))
                                }
                                return@launch
                            }
                        }
                    } else if (!wantVideo && originalAudio != null) {
                        playbackSong = originalAudio
                        positionMap = videoModePositionMap?.reversed()
                    } else if (shouldResolveMusicTrackCounterpart(
                            sourceSong.isVideoSong,
                            wantVideo,
                            Settings.shared.musicVideoPlaybackEnabled,
                        )
                    ) {
                        if (!isDownloaded(sourceSong.id)) {
                            when (val result = musicVideoResolver.resolveMusicTrack(sourceSong)) {
                                is MusicTrackResult.Found -> {
                                    Timber.tag(MUSIC_VIDEO_TAG).d(
                                        "counterpart track found generation=%d sourceVideoId=%s targetVideoId=%s mappedPosition=%s",
                                        generation,
                                        sourceSong.id,
                                        result.song.id,
                                        result.positionMap != null,
                                    )
                                    playbackSong = result.song
                                    positionMap = result.positionMap
                                }

                                MusicTrackResult.NotFound, MusicTrackResult.Error -> {
                                    Timber.tag(MUSIC_VIDEO_TAG).w(
                                        "counterpart track unavailable generation=%d sourceVideoId=%s result=%s, falling back to audio stream",
                                        generation,
                                        sourceSong.id,
                                        result::class.simpleName,
                                    )
                                }
                            }
                        }
                    } else {
                        positionMap = videoModePositionMap?.reversed()
                    }

                    if (!isCurrentVideoModeTarget(target, generation)) return@launch
                    if (playbackSong.id != sourceSong.id) {
                        playbackSong =
                            playbackSong.copy(
                                originalQueueItemId = sourceSong.originalQueueItemId ?: sourceSong.id,
                                playlistOccurrenceId = sourceSong.playlistOccurrenceIdentity(),
                            )
                    }
                    if (playbackSong.id != sourceSong.id &&
                        sync.intercept(
                            DcPlaybackCommand(
                                DcPlaybackAction.REPLACE_CURRENT,
                                songs = listOf(playbackSong),
                                positionMs = positionMap?.mapPosition(player.getRealtimePositionMs()) ?: player.getRealtimePositionMs(),
                                expectedTrackRevision = syncTrackRevision,
                            ),
                            expectedQueueRevision = syncQueueRevision,
                            expectedSessionId = syncSessionId,
                        )
                    ) {
                        return@launch
                    }

                    fun canCommit(): Boolean =
                        (!wantVideo || Settings.shared.musicVideoPlaybackEnabled) &&
                            isCurrentVideoModeTarget(target, generation) &&
                            (playbackSong.id == sourceSong.id || (!sync.isActive && !AndroidListenTogetherManager.isGuestPlaybackLocked))

                    if (!canCommit()) return@launch
                    val result =
                        withPlaybackLoading { fetchPlaybackResource(playbackSong, wantVideo) }
                    if (!canCommit()) {
                        Timber.tag(MUSIC_VIDEO_TAG).d(
                            "mode result discarded generation=%d targetVideoId=%s reason=stale_target",
                            generation,
                            playbackSong.id,
                        )
                        return@launch
                    }
                    if (result == null || (wantVideo && !result.hasVideo)) {
                        Timber.tag(MUSIC_VIDEO_TAG).w(
                            "mode resource unusable generation=%d targetVideoId=%s wantVideo=%s resourcePresent=%s hasVideo=%s",
                            generation,
                            playbackSong.id,
                            wantVideo,
                            result != null,
                            result?.hasVideo,
                        )
                        onError(
                            getString(
                                if (wantVideo) {
                                    Res.string.music_video_unavailable
                                } else {
                                    Res.string.music_track_unavailable
                                },
                            ),
                        )
                        return@launch
                    }
                    var resource: PlaybackResource = result
                    val transitionPositionMap = positionMap.takeUnless { wantVideo && wasVideoModeActive }

                    fun targetPositionFor(sourcePositionMs: Long): Long {
                        val mappedPositionMs = transitionPositionMap?.mapPosition(sourcePositionMs) ?: sourcePositionMs
                        return if (wantVideo) {
                            mappedPositionMs.coerceAtLeast(0L)
                        } else {
                            clampToDuration(playbackSong, mappedPositionMs)
                        }
                    }
                    val currentPositionMs = player.getRealtimePositionMs()
                    val positionMs = transitionPositionMap?.mapPosition(currentPositionMs) ?: currentPositionMs
                    val resumePlayback = player.wantsPlayback
                    videoModeSongId = playbackSong.id
                    val targetPositionMs = targetPositionFor(currentPositionMs)
                    Timber.tag(MUSIC_VIDEO_TAG).d(
                        "mode prepare generation=%d targetVideoId=%s fromPositionMs=%d mappedPositionMs=%d targetPositionMs=%d resume=%s replaceQueueItem=%s",
                        generation,
                        playbackSong.id,
                        currentPositionMs,
                        positionMs,
                        targetPositionMs,
                        resumePlayback,
                        playbackSong.id != sourceSong.id,
                    )

                    var committed = false
                    var budget = PlaybackRecoveryBudget.starting(SystemClock.elapsedRealtime())
                    while (canCommit()) {
                        var prepareFailure: Throwable? = null
                        committed =
                            player.prepareAndPlay(
                                seekSource = PlaybackSeekSource("replacement", mapOf("reason" to "video_mode")),
                                song = playbackSong,
                                resource = resource,
                                positionMs = targetPositionFor(player.getRealtimePositionMs()),
                                resumePlayback = resumePlayback,
                                shouldCommit = ::canCommit,
                                onPrepareFailure = { prepareFailure = it },
                                replaceCurrentQueueItem = playbackSong.id != sourceSong.id,
                                positionMsProvider = { targetPositionFor(player.getRealtimePositionMs()) },
                            )
                        if (committed || !canCommit()) break
                        val failure = prepareFailure ?: break
                        val category = failure.media3PlaybackFailureCategory()
                        val decision =
                            PlaybackRecoveryPolicy.decide(
                                category = category,
                                budget = budget,
                                nowMs = SystemClock.elapsedRealtime(),
                                resource = resource,
                                positionMs = targetPositionFor(player.getRealtimePositionMs()),
                            )
                        budget = decision.budget
                        if (decision.action == PlaybackRecoveryAction.NONE) throw failure
                        val hints = playbackSong.toAndroidContentHints(wantVideo)
                        if (decision.action == PlaybackRecoveryAction.RETRY_CLIENT ||
                            category == PlaybackFailureCategory.CDN_FORBIDDEN ||
                            category == PlaybackFailureCategory.SABR_PROTOCOL ||
                            category == PlaybackFailureCategory.SABR_ATTESTATION
                        ) {
                            streamResolver.reportPlaybackFailure(
                                videoId = playbackSong.id,
                                clientName = resource.clientName,
                                responseCode = failure.findMedia3HttpStatusCode() ?: failure.findPlaybackHttpStatusCode(),
                                profileId = resource.profileId,
                                hints = hints,
                                category = category,
                            )
                        }
                        val recovery =
                            recoverPlaybackResource(
                                streamResolver = streamResolver,
                                retryNetworkResource = false,
                                now = Clock.System.now(),
                                action = decision.action,
                                currentResource = resource,
                                videoId = playbackSong.id,
                                hints = hints,
                                sourceSong = playbackSong,
                                budget = budget,
                                failure = failure,
                                positionMs = targetPositionFor(player.getRealtimePositionMs()),
                                category = category,
                            )
                        budget = recovery.budget
                        resource = recovery.resource?.takeIf { !wantVideo || it.hasVideo } ?: throw (recovery.failure ?: failure)
                    }
                    if (!committed) {
                        Timber.tag(MUSIC_VIDEO_TAG).d(
                            "mode prepare not committed generation=%d targetVideoId=%s",
                            generation,
                            playbackSong.id,
                        )
                        return@launch
                    }

                    videoModeSongId = playbackSong.id
                    videoModePositionMap =
                        when {
                            !wantVideo -> null
                            wasVideoModeActive -> videoModePositionMap
                            else -> positionMap
                        }
                    videoModeOriginalAudioSong =
                        when {
                            !wantVideo -> null
                            wasVideoModeActive -> videoModeOriginalAudioSong
                            sourceSong.id != playbackSong.id -> sourceSong
                            else -> null
                        }
                    _isVideoModeActive.value = wantVideo
                    setVideoViewerVisible(wantVideo)
                    PlaybackEventLog.info(
                        PlaybackEventKind.PLAYER,
                        "Android video mode committed.",
                        videoId = playbackSong.id,
                        details =
                            mapOf(
                                "sourceSongId" to sourceSong.id,
                                "wantVideo" to wantVideo.toString(),
                                "playbackInstanceId" to player.currentPlaybackInstanceId.toString(),
                                "queueRequestId" to target.queueRequestId.toString(),
                                "playbackPositionMs" to player.getRealtimePositionMs().toString(),
                            ),
                    )
                    Timber.tag(MUSIC_VIDEO_TAG).d(
                        "mode committed generation=%d videoId=%s enabled=%s viewerVisible=%s instance=%d",
                        generation,
                        playbackSong.id,
                        wantVideo,
                        _isVideoViewerVisible.value,
                        player.currentPlaybackInstanceId,
                    )
                } catch (error: CancellationException) {
                    Timber.tag(MUSIC_VIDEO_TAG).d(
                        "mode cancelled generation=%d sourceVideoId=%s wantVideo=%s",
                        generation,
                        sourceSong.id,
                        wantVideo,
                    )
                    throw error
                } catch (error: Exception) {
                    if (isCurrentVideoModeTarget(target, generation)) {
                        Timber.tag(MUSIC_VIDEO_TAG).w(
                            "mode failed generation=%d sourceVideoId=%s wantVideo=%s type=%s",
                            generation,
                            sourceSong.id,
                            wantVideo,
                            error::class.simpleName,
                        )
                        onError(
                            getString(
                                if (wantVideo) {
                                    Res.string.music_video_unavailable
                                } else {
                                    Res.string.music_track_unavailable
                                },
                            ),
                        )
                    }
                } finally {
                    if (generation == videoModeGeneration) _isVideoModeResolving.value = false
                    Timber.tag(MUSIC_VIDEO_TAG).d(
                        "mode finished generation=%d currentGeneration=%d resolving=%s",
                        generation,
                        videoModeGeneration,
                        _isVideoModeResolving.value,
                    )
                }
            }
    }

    private fun isCurrentVideoModeTarget(
        target: PlaybackTarget,
        generation: Long,
    ): Boolean =
        target.isCurrent(
            generation,
            videoModeGeneration,
            player.currentPlaybackInstanceId,
            player.latestQueuePlaybackRequestId,
            player.currentSong.value?.id,
        )

    private fun clampToDuration(
        song: SongItem,
        positionMs: Long,
    ): Long {
        val durationMs = song.duration?.times(1000L)?.takeIf { it > 0L } ?: return positionMs.coerceAtLeast(0L)
        return positionMs.coerceIn(0L, durationMs - 1L)
    }

    fun clearVideoMode(resetViewerPreference: Boolean = false) {
        videoModeGeneration++
        videoModeJob?.cancel()
        videoModeJob = null
        videoModeSongId = null
        videoModePositionMap = null
        videoModeOriginalAudioSong = null
        _isVideoModeActive.value = false
        _isVideoModeResolving.value = false
        if (resetViewerPreference) {
            setVideoViewerVisible(false)
        }
    }

    private fun setVideoViewerVisible(visible: Boolean) {
        Settings.shared.videoViewerVisible = visible
        _isVideoViewerVisible.value = visible
    }

    internal data class PlaybackTarget(
        val songId: String,
        val playbackInstanceId: Long,
        val queueRequestId: Long,
    ) {
        fun isCurrent(
            generation: Long,
            currentGeneration: Long,
            playbackInstanceId: Long,
            queueRequestId: Long,
            songId: String?,
        ): Boolean =
            generation == currentGeneration && this.playbackInstanceId == playbackInstanceId && this.queueRequestId == queueRequestId &&
                this.songId == songId
    }
}

internal fun originalAudioForVideo(
    videoId: String,
    currentVideoId: String?,
    originalAudio: SongItem?,
): SongItem? = originalAudio?.takeIf { videoId == currentVideoId }

internal fun createArtworkVideoLoadControl(): DefaultLoadControl =
    DefaultLoadControl
        .Builder()
        .setBufferDurationsMs(10_000, 30_000, 1_000, 2_000)
        // Artwork shares the heap with the audio player and image cache.
        .setTargetBufferBytes(8 * 1024 * 1024)
        .setPrioritizeTimeOverSizeThresholds(false)
        .build()

internal data class AudioOffloadEligibility(
    val equalizer: EqualizerConfiguration,
    val normalizationGain: Float,
    val skipSilence: Boolean,
    val speed: Float,
    val pitch: Float,
    val crossfade: Boolean,
    val meterActive: Boolean,
    val audioResourceAvailable: Boolean,
    val outputFailed: Boolean = false,
) {
    val canOffload: Boolean
        get() =
            audioResourceAvailable && !outputFailed &&
                equalizer.isIdentity &&
                normalizationGain == 1f &&
                !skipSilence &&
                speed == 1f && pitch == 1f &&
                !crossfade && !meterActive
}

internal class DiagnosticAudioOutput(
    output: AudioOutput,
    private val config: AudioOutputProvider.OutputConfig,
    private val onEvent: (String, Map<String, String>) -> Unit,
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
    private val onOutputSignal: (AudioOutputSignal) -> Unit = {},
) : ForwardingAudioOutput(output) {
    private val track = (output as? AudioTrackAudioOutput)?.audioTrack
    private val probe = AudioOutputProbe()
    private val stallProbe = PcmOutputStallProbe()
    private val timestamp = AudioTimestamp()
    private var playing = false
    private var volume = 1f
    private var lastSampleMs = Long.MIN_VALUE
    private var routedDeviceId: Int? = null
    private var preferredDevice: AudioDeviceInfo? = null
    private var peak = 0
    private var silentFrames = 0L
    private var writtenBytes = 0L
    private var sampledWrittenBytes = 0L
    private var probeAvailable = true
    private val bytesPerFrame = Integer.bitCount(config.channelMask) * 2
    private val pcm16 = config.encoding == C.ENCODING_PCM_16BIT

    init {
        record("created")
    }

    override fun write(
        buffer: ByteBuffer,
        encodedAccessUnitCount: Int,
        presentationTimeUs: Long,
    ): Boolean {
        val start = buffer.position()
        val handled = super.write(buffer, encodedAccessUnitCount, presentationTimeUs)
        writtenBytes += buffer.position() - start
        if (pcm16) {
            var offset = start
            while (offset + bytesPerFrame <= buffer.position()) {
                var framePeak = 0
                for (channel in 0 until bytesPerFrame / 2) {
                    framePeak = maxOf(framePeak, abs(buffer.getShort(offset + channel * 2).toInt()))
                }
                peak = maxOf(peak, framePeak)
                silentFrames = if (framePeak == 0) silentFrames + 1 else 0L
                offset += bytesPerFrame
            }
        }
        sample()
        return handled
    }

    override fun getPositionUs(): Long = super.getPositionUs().also { sample() }

    override fun play() {
        super.play()
        playing = true
        probe.reset()
        stallProbe.reset()
        record("play")
    }

    override fun pause() {
        super.pause()
        playing = false
        probe.reset()
        stallProbe.reset()
        record("pause")
    }

    override fun stop() {
        playing = false
        probe.reset()
        stallProbe.reset()
        record("stop")
        super.stop()
    }

    override fun flush() {
        super.flush()
        probe.reset()
        stallProbe.reset()
        writtenBytes = 0L
        sampledWrittenBytes = 0L
        silentFrames = 0L
        peak = 0
        record("flush")
    }

    override fun setVolume(volume: Float) {
        super.setVolume(volume)
        this.volume = volume
    }

    override fun setPreferredDevice(preferredDevice: AudioDeviceInfo?) {
        super.setPreferredDevice(preferredDevice)
        this.preferredDevice = preferredDevice
        record("preferred_device_changed")
    }

    override fun release() {
        record("release")
        super.release()
    }

    private fun sample() {
        val now = nowMs()
        if (lastSampleMs != Long.MIN_VALUE && now - lastSampleMs < 1_000L) return
        lastSampleMs = now
        if (track == null) return
        if (!probeAvailable) return
        try {
            sampleTrack(now)
        } catch (_: RuntimeException) {
            // A vendor diagnostic getter must not interrupt playback.
            probeAvailable = false
            record("probe_unavailable")
        }
    }

    private fun sampleTrack(now: Long) {
        val track = checkNotNull(track)
        val device = track.routedDevice
        if (device?.id != routedDeviceId) {
            routedDeviceId = device?.id
            record("route_changed")
        }
        if (pcm16) {
            probe
                .observe(
                    nowMs = now,
                    playbackHead = track.playbackHeadPosition.toLong() and 0xffffffffL,
                    writtenFrames = writtenBytes / bytesPerFrame,
                    silentFrames = silentFrames,
                    sampleRate = config.sampleRate,
                    expectProgress = playing && volume > 0f,
                )?.let(::record)
        }
        val stalled =
            pcm16 && !config.isOffload &&
                stallProbe.observe(
                    nowMs = now,
                    timestampFrame = if (track.getTimestamp(timestamp)) timestamp.framePosition else null,
                    writtenFrames = writtenBytes / bytesPerFrame,
                    expectProgress = playing && volume > 0f,
                )
        onOutputSignal(
            device.outputSignal(stalled).copy(
                pcmAccepted = pcm16 && !config.isOffload && playing && volume > 0f && writtenBytes > sampledWrittenBytes,
            ),
        )
        sampledWrittenBytes = writtenBytes
        record("sample")
        peak = 0
    }

    private fun record(event: String) {
        onEvent(
            event,
            buildMap {
                put("outputId", Integer.toHexString(System.identityHashCode(this@DiagnosticAudioOutput)))
                put("outputSampleElapsedMs", nowMs().toString())
                put("outputProbeAvailable", probeAvailable.toString())
                put("outputSessionId", config.audioSessionId.toString())
                put("outputPlaying", playing.toString())
                put("outputVolume", volume.toString())
                put("outputWrittenBytes", writtenBytes.toString())
                put("outputEncoding", config.encoding.toString())
                put("outputSampleRate", config.sampleRate.toString())
                put("outputChannelMask", config.channelMask.toString())
                put("outputOffload", config.isOffload.toString())
                put("outputHardwareParameters", config.usePlaybackParameters.toString())
                put("outputUsage", config.audioAttributes.usage.toString())
                put("outputContentType", config.audioAttributes.contentType.toString())
                put("outputPreferredDevice", preferredDevice.diagnosticId())
                if (pcm16) {
                    put("outputWrittenFrames", (writtenBytes / bytesPerFrame).toString())
                    put("outputPcmPeak", peak.toString())
                    put("outputSilentFrames", silentFrames.toString())
                }
                try {
                    put("outputSessionId", audioSessionId.toString())
                    val parameters = playbackParameters
                    put("outputSpeed", parameters.speed.toString())
                    put("outputPitch", parameters.pitch.toString())
                    track?.let {
                        put("outputRoutedDevice", it.routedDevice.diagnosticId())
                        put("outputPlaybackHeadFrames", (it.playbackHeadPosition.toLong() and 0xffffffffL).toString())
                        put("outputTrackState", it.state.toString())
                        put("outputTrackPlayState", it.playState.toString())
                        put("outputBufferFrames", it.bufferSizeInFrames.toString())
                        put("outputUnderruns", it.underrunCount.toString())
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            put("outputPerformanceMode", it.performanceMode.toString())
                        }
                    }
                } catch (error: RuntimeException) {
                    put("outputDiagnosticsError", error.javaClass.simpleName)
                }
            },
        )
    }
}

internal fun AudioDeviceInfo?.diagnosticId(): String = this?.let { "id=${it.id},type=${it.type}" } ?: "none"

// Device type IDs are inlined constants; older Android versions never return newer IDs.
@SuppressLint("InlinedApi")
internal fun AudioDeviceInfo?.outputSignal(stalled: Boolean = false): AudioOutputSignal =
    AudioOutputSignal(
        routeId = this?.id,
        bluetooth =
            this != null && type in
                setOf(
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    AudioDeviceInfo.TYPE_BLE_HEADSET,
                    AudioDeviceInfo.TYPE_BLE_SPEAKER,
                    AudioDeviceInfo.TYPE_BLE_BROADCAST,
                    AudioDeviceInfo.TYPE_HEARING_AID,
                ),
        stalled = stalled,
        a2dpAddress =
            if (this?.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
            ) {
                address
            } else {
                null
            },
    )

// These signals request diagnostics only. Neither proves that the endpoint is audible.
internal class AudioOutputProbe {
    private var previousHead = -1L
    private var unchangedSinceMs = 0L
    private var reported: String? = null
    private var hadPendingFrames = false

    fun reset() {
        previousHead = -1L
        reported = null
        hadPendingFrames = false
    }

    fun observe(
        nowMs: Long,
        playbackHead: Long,
        writtenFrames: Long,
        silentFrames: Long,
        sampleRate: Int,
        expectProgress: Boolean,
    ): String? {
        val pendingFrames = expectProgress && writtenFrames > playbackHead
        if (!pendingFrames || !hadPendingFrames || playbackHead != previousHead) {
            unchangedSinceMs = nowMs
        }
        hadPendingFrames = pendingFrames
        previousHead = playbackHead
        val reason =
            when {
                !expectProgress -> null
                pendingFrames && nowMs - unchangedSinceMs >= 2_000L -> "playback_head_stalled"
                silentFrames >= sampleRate * 2L -> "zero_pcm"
                else -> null
            }
        if (reason == reported) return null
        val previous = reported
        reported = reason
        return reason ?: previous?.takeIf { expectProgress }?.let { "${it}_cleared" }
    }
}

internal class AudioPlayoutTracker {
    internal class OutputProgress(
        val config: AudioOutputProvider.OutputConfig,
        val audioOutput: AudioOutput,
    ) {
        var writtenBytes = 0L

        @Volatile var positionUs = -1L

        fun writtenDurationUs(): Long? =
            if (Util.isEncodingLinearPcm(config.encoding)) {
                Util.sampleCountToDurationUs(
                    writtenBytes / Util.getPcmFrameSize(config.encoding, Integer.bitCount(config.channelMask)),
                    config.sampleRate,
                )
            } else {
                null
            }
    }

    internal class Checkpoint(
        val output: OutputProgress?,
        @Volatile var endUs: Long? = null,
    )

    @Volatile private var output: OutputProgress? = null
    private var processingParameters = PlaybackParameters.DEFAULT
    private var pendingCheckpoint: Checkpoint? = null

    fun checkpoint(parameters: PlaybackParameters): Checkpoint {
        val current = output
        return Checkpoint(current).also { checkpoint ->
            if (current?.config?.usePlaybackParameters == true || processingParameters == parameters) {
                checkpoint.endUs = current?.writtenDurationUs()
            } else {
                pendingCheckpoint = checkpoint
            }
        }
    }

    fun hasPlayed(checkpoint: Checkpoint): Boolean =
        checkpoint.output == null || checkpoint.output !== output ||
            checkpoint.endUs?.let { checkpoint.output.positionUs > it } == true

    fun wrap(processors: AudioProcessorChain): AudioProcessorChain =
        object : AudioProcessorChain by processors {
            override fun applyPlaybackParameters(playbackParameters: PlaybackParameters): PlaybackParameters =
                processors.applyPlaybackParameters(playbackParameters).also { applied ->
                    processingParameters = applied
                    // Media3 calls this only after writing the previous processors' tails to the output.
                    pendingCheckpoint?.let { checkpoint ->
                        checkpoint.endUs = output?.writtenDurationUs()
                        pendingCheckpoint = null
                    }
                }
        }

    fun wrap(provider: AudioOutputProvider): AudioOutputProvider =
        object : ForwardingAudioOutputProvider(provider) {
            override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
                val delegate = super.getAudioOutput(config)
                var progress = OutputProgress(config, delegate).also { output = it }
                return object : ForwardingAudioOutput(delegate) {
                    override fun write(
                        buffer: ByteBuffer,
                        encodedAccessUnitCount: Int,
                        presentationTimeUs: Long,
                    ): Boolean {
                        val before = buffer.position()
                        return super.write(buffer, encodedAccessUnitCount, presentationTimeUs).also {
                            progress.writtenBytes += buffer.position() - before
                        }
                    }

                    override fun getPositionUs(): Long = super.getPositionUs().also { progress.positionUs = it }

                    override fun flush() {
                        super.flush()
                        progress = OutputProgress(config, delegate).also { output = it }
                    }

                    override fun release() {
                        super.release()
                        if (output === progress) output = null
                    }
                }
            }
        }
}

internal class AudioPositionDiagnostics {
    @Volatile var details: Map<String, String> = emptyMap()
        private set

    @Volatile private var audioTrack: AudioTrack? = null

    fun playbackHeadPosition(): Long? =
        audioTrack?.let { track ->
            runCatching { Integer.toUnsignedLong(track.playbackHeadPosition) }.getOrNull()
        }

    // Diagnostic only. Hidden APIs can be absent or blocked on the current Android release.
    @SuppressLint("PrivateApi")
    private val latencyMethod = runCatching { AudioTrack::class.java.getMethod("getLatency") }.getOrNull()

    fun wrap(
        provider: AudioOutputProvider,
        onOutputEvent: ((String, Map<String, String>) -> Unit)? = null,
        onOutputSignal: (AudioOutputSignal) -> Unit = {},
    ): AudioOutputProvider =
        object : ForwardingAudioOutputProvider(provider) {
            override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput {
                val platformOutput = super.getAudioOutput(config)
                val track = (platformOutput as? AudioTrackAudioOutput)?.audioTrack ?: return platformOutput
                audioTrack = track
                val diagnosticOutput =
                    onOutputEvent?.let { DiagnosticAudioOutput(platformOutput, config, it, onOutputSignal = onOutputSignal) }
                        ?: platformOutput
                val output =
                    if (Util.isEncodingLinearPcm(config.encoding) && !config.isOffload && !config.isTunneling) {
                        TimestampAudioOutput(
                            diagnosticOutput,
                            Util.getPcmFrameSize(config.encoding, track.channelCount),
                            track::getTimestamp,
                            { track.routedDevice?.id },
                        )
                    } else {
                        diagnosticOutput
                    }
                details = emptyMap()
                return object : ForwardingAudioOutput(output) {
                    private var lastSampleNs = Long.MIN_VALUE
                    private val timestamp = AudioTimestamp()

                    @Volatile private var released = false
                    private val routingListener =
                        AudioRouting.OnRoutingChangedListener {
                            if (!released) {
                                try {
                                    onOutputSignal(track.routedDevice.outputSignal())
                                } catch (_: RuntimeException) {
                                    // A vendor routing getter must not interrupt playback.
                                }
                            }
                        }

                    init {
                        track.addOnRoutingChangedListener(routingListener, Handler(Looper.getMainLooper()))
                    }

                    override fun getPositionUs(): Long {
                        val positionUs = super.getPositionUs()
                        val nowNs = System.nanoTime()
                        if (lastSampleNs == Long.MIN_VALUE || nowNs - lastSampleNs >= 1_000_000_000L) {
                            lastSampleNs = nowNs
                            details =
                                runCatching { snapshot(track, config, timestamp, positionUs, nowNs, playbackParameters.speed) }
                                    .getOrElse { mapOf("audioPositionDiagnosticError" to it.javaClass.simpleName) }
                        }
                        return positionUs
                    }

                    override fun release() {
                        released = true
                        track.removeOnRoutingChangedListener(routingListener)
                        if (audioTrack === track) audioTrack = null
                        details = emptyMap()
                        super.release()
                    }
                }
            }
        }

    private fun snapshot(
        track: AudioTrack,
        config: AudioOutputProvider.OutputConfig,
        timestamp: AudioTimestamp,
        positionUs: Long,
        nowNs: Long,
        outputSpeed: Float,
    ): Map<String, String> {
        val hasTimestamp = track.getTimestamp(timestamp)
        val latencyMs = runCatching { latencyMethod?.invoke(track) as? Int }.getOrNull()
        val pcm = Util.isEncodingLinearPcm(config.encoding)
        val bufferDurationUs =
            if (pcm) {
                val frameSize = Util.getPcmFrameSize(config.encoding, track.channelCount)
                config.bufferSize.toLong() / frameSize * C.MICROS_PER_SECOND / config.sampleRate
            } else {
                null
            }
        return buildMap {
            put("audioPositionSampleNs", nowNs.toString())
            put("audioOutputPositionUs", positionUs.toString())
            put("audioOutputSpeed", outputSpeed.toString())
            put("audioPlaybackHeadFrames", Integer.toUnsignedLong(track.playbackHeadPosition).toString())
            put("audioSampleRate", config.sampleRate.toString())
            put("audioRouteType", track.routedDevice?.type.toString())
            put("audioRouteId", track.routedDevice?.id.toString())
            put("audioOutputOffload", config.isOffload.toString())
            put("audioBufferDurationUs", bufferDurationUs.toString())
            put("audioTrackLatencyMs", latencyMs.toString())
            put("audioPcmFallbackLatencyUs", pcmFallbackLatencyUs(latencyMs, bufferDurationUs).toString())
            put("audioTimestampAvailable", hasTimestamp.toString())
            if (hasTimestamp) {
                val timestampPositionUs =
                    timestamp.framePosition * C.MICROS_PER_SECOND / config.sampleRate +
                        ((nowNs - timestamp.nanoTime) / 1_000L * outputSpeed).toLong()
                put("audioTimestampFrames", timestamp.framePosition.toString())
                put("audioTimestampNs", timestamp.nanoTime.toString())
                put("audioTimestampAgeUs", ((nowNs - timestamp.nanoTime) / 1_000L).toString())
                put("audioTimestampPositionUs", timestampPositionUs.toString())
                put("audioOutputMinusTimestampUs", (positionUs - timestampPositionUs).toString())
            }
        }
    }
}

// Mirrors Media3 1.12's PCM fallback calculation, without changing its position or timestamp choice.
internal fun pcmFallbackLatencyUs(
    latencyMs: Int?,
    bufferDurationUs: Long?,
): Long? {
    if (latencyMs == null || bufferDurationUs == null) return null
    val latencyUs = (latencyMs * 1_000L - bufferDurationUs).coerceAtLeast(0L)
    return if (latencyUs > 10_000_000L) 0L else latencyUs
}

internal class AudioStorageLock {
    private val locks = List(32) { Mutex() }

    suspend fun <T> song(
        songId: String,
        block: suspend () -> T,
    ): T = locks[(songId.hashCode() and Int.MAX_VALUE) % locks.size].withLock { block() }

    suspend fun <T> all(block: suspend () -> T): T = lockRemaining(0, block)

    private suspend fun <T> lockRemaining(
        index: Int,
        block: suspend () -> T,
    ): T = if (index == locks.size) block() else locks[index].withLock { lockRemaining(index + 1, block) }
}

internal object AutomotiveMediaIds {
    const val ROOT = "auto:root"
    const val HOME = "auto:home"
    const val COLLECTIONS = "auto:collections"
    const val HISTORY = "auto:history"
    const val LIKED = "auto:liked"
    const val DOWNLOADS = "auto:downloads"
    const val TOP = "auto:top"
    const val CACHED = "auto:cached"
    const val UPLOADED = "auto:uploaded"
    const val SONGS = "auto:songs"
    const val ALBUMS = "auto:albums"
    const val ARTISTS = "auto:artists"
    const val PLAYLISTS = "auto:playlists"
    const val YOUTUBE_PLAYLISTS = "auto:youtube-playlists"
    const val PODCASTS = "auto:podcasts"
    const val PINNED_PLAYLISTS = "auto:pinned-playlists"

    private const val SHUFFLE_SUFFIX = "/__shuffle__"

    fun shuffle(parentId: String): String = parentId + SHUFFLE_SUFFIX

    fun shuffleParent(mediaId: String): String? =
        mediaId.takeIf { it.endsWith(SHUFFLE_SUFFIX) }?.removeSuffix(SHUFFLE_SUFFIX)?.takeIf(::supportsShuffle)

    fun supportsShuffle(parentId: String): Boolean =
        parentId == LIKED || parentId == DOWNLOADS ||
            albumId(parentId) != null || localPlaylistId(parentId) != null || youtubePlaylistId(parentId) != null

    private const val BROWSE_SONG_PREFIX = "auto:browse-song:"
    private const val SONG_PREFIX = "auto:song:"
    private const val ALBUM_PREFIX = "auto:album:"
    private const val ARTIST_PREFIX = "auto:artist:"
    private const val LOCAL_PLAYLIST_PREFIX = "auto:playlist:local:"
    private const val YOUTUBE_PLAYLIST_PREFIX = "auto:playlist:youtube:"
    private const val PINNED_LOCAL_PLAYLIST_PREFIX = "auto:pinned:local:"
    private const val PINNED_YOUTUBE_PLAYLIST_PREFIX = "auto:pinned:youtube:"
    private const val PINNED_AUTO_PLAYLIST_PREFIX = "auto:pinned:auto:"
    private const val QUEUE_SONG_PREFIX = "auto:queue:"

    data class QueueSong(
        val entryKey: Long,
        val songId: String,
    )

    fun song(id: String): String = SONG_PREFIX + encode(id)

    fun album(id: String): String = ALBUM_PREFIX + encode(id)

    fun artist(id: String): String = ARTIST_PREFIX + encode(id)

    fun localPlaylist(id: String): String = LOCAL_PLAYLIST_PREFIX + encode(id)

    fun youtubePlaylist(id: String): String = YOUTUBE_PLAYLIST_PREFIX + encode(id)

    fun pinnedLocalPlaylist(id: String): String = PINNED_LOCAL_PLAYLIST_PREFIX + encode(id)

    fun pinnedYoutubePlaylist(id: String): String = PINNED_YOUTUBE_PLAYLIST_PREFIX + encode(id)

    fun pinnedAutoPlaylist(id: String): String = PINNED_AUTO_PLAYLIST_PREFIX + encode(id)

    fun queueSong(
        entryKey: Long,
        songId: String,
    ): String = "$QUEUE_SONG_PREFIX$entryKey:${encode(songId)}"

    data class BrowseSong(
        val parentId: String,
        val index: Int,
        val songId: String,
    )

    fun browseSong(
        parentId: String,
        index: Int,
        songId: String,
    ): String = "$BROWSE_SONG_PREFIX${encode(parentId)}:$index:${encode(songId)}"

    fun browseSong(mediaId: String): BrowseSong? {
        if (!mediaId.startsWith(BROWSE_SONG_PREFIX)) return null
        val parts = mediaId.removePrefix(BROWSE_SONG_PREFIX).split(':')
        if (parts.size != 3) return null
        val parent = decode(parts[0])?.takeIf(String::isNotEmpty) ?: return null
        val index = parts[1].toIntOrNull()?.takeIf { it >= 0 } ?: return null
        val song = decode(parts[2])?.takeIf(String::isNotEmpty) ?: return null
        return BrowseSong(parent, index, song)
    }

    fun songId(mediaId: String): String? = browseSong(mediaId)?.songId ?: decodeAfterPrefix(mediaId, SONG_PREFIX)

    fun albumId(mediaId: String): String? = decodeAfterPrefix(mediaId, ALBUM_PREFIX)

    fun artistId(mediaId: String): String? = decodeAfterPrefix(mediaId, ARTIST_PREFIX)

    fun localPlaylistId(mediaId: String): String? = decodeAfterPrefix(mediaId, LOCAL_PLAYLIST_PREFIX)

    fun youtubePlaylistId(mediaId: String): String? = decodeAfterPrefix(mediaId, YOUTUBE_PLAYLIST_PREFIX)

    fun pinnedLocalPlaylistId(mediaId: String): String? = decodeAfterPrefix(mediaId, PINNED_LOCAL_PLAYLIST_PREFIX)

    fun pinnedYoutubePlaylistId(mediaId: String): String? = decodeAfterPrefix(mediaId, PINNED_YOUTUBE_PLAYLIST_PREFIX)

    fun pinnedAutoPlaylistId(mediaId: String): String? = decodeAfterPrefix(mediaId, PINNED_AUTO_PLAYLIST_PREFIX)

    fun queueSong(mediaId: String): QueueSong? {
        if (!mediaId.startsWith(QUEUE_SONG_PREFIX)) return null
        val parts = mediaId.removePrefix(QUEUE_SONG_PREFIX).split(':', limit = 2)
        val entryKey = parts.getOrNull(0)?.toLongOrNull()?.takeIf { it >= 0 } ?: return null
        val songId = parts.getOrNull(1)?.let(::decode)?.takeIf(String::isNotEmpty) ?: return null
        return QueueSong(entryKey, songId)
    }

    private fun encode(value: String): String =
        Base64
            .getUrlEncoder()
            .withoutPadding()
            .encodeToString(value.toByteArray(StandardCharsets.UTF_8))

    private fun decodeAfterPrefix(
        value: String,
        prefix: String,
    ): String? {
        if (!value.startsWith(prefix)) return null
        return decode(value.removePrefix(prefix))
    }

    private fun decode(value: String): String? =
        runCatching { String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8) }.getOrNull()
}

internal fun automotiveStoredPlaylistMediaId(playlist: PlaylistEntity): String =
    playlist.browseId
        ?.takeUnless { playlist.isLocal }
        ?.let(AutomotiveMediaIds::youtubePlaylist)
        ?: AutomotiveMediaIds.localPlaylist(playlist.id)

internal fun automotiveQueueIndex(
    mediaId: String,
    entries: List<MusicQueueEntry>,
): Int? {
    val queued = AutomotiveMediaIds.queueSong(mediaId) ?: return null
    return entries.indexOfFirst { it.key == queued.entryKey && it.song.id == queued.songId }.takeIf { it >= 0 }
}

internal object AutomotivePaging {
    fun <T> page(
        items: List<T>,
        page: Int,
        pageSize: Int,
    ): List<T> {
        if (page < 0 || pageSize <= 0) return emptyList()
        val from = page.toLong() * pageSize.toLong()
        if (from >= items.size || from > Int.MAX_VALUE) return emptyList()
        val start = from.toInt()
        val end = minOf(items.size.toLong(), from + pageSize.toLong()).toInt()
        return items.subList(start, end)
    }
}

internal data class AutomotivePinnedPlaylistQueue(
    val title: String,
    val songs: List<SongItem>,
    val shuffle: Boolean,
    val playlistPage: PlaylistPage? = null,
)

internal data class AutomotiveVoiceQueue(
    val songs: List<SongItem>,
    val playlistPage: PlaylistPage? = null,
)

internal data class AutomotiveSongQueue(
    val songs: List<SongItem>,
    val startIndex: Int,
    val playlistPage: PlaylistPage? = null,
    val shuffle: Boolean = false,
    val songPlaybackMode: AutomotiveSongPlaybackMode? = null,
)

internal suspend fun automotiveLikedSongs(
    liked: List<SongItem>,
    signedOut: Boolean,
    loadLegacy: suspend () -> List<SongItem>,
): List<SongItem> = liked.ifEmpty { if (signedOut) loadLegacy() else emptyList() }

internal data class AutomotiveLikedQueueSource(
    val likes: List<SongItem>,
    val account: String,
    val signedOut: Boolean,
)

@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<AutomotiveLikedQueueSource>.withLegacyLikes(loadLegacy: () -> Flow<List<SongItem>>): Flow<AutomotiveLikedQueueSource> =
    flatMapLatest { source ->
        if (source.likes.isEmpty() && source.signedOut) {
            loadLegacy().map { source.copy(likes = it) }
        } else {
            flowOf(source)
        }
    }

internal fun invalidateLikedQueueContexts(
    queues: MutableMap<String, AutomotiveSongQueue>,
    likedContexts: MutableMap<String, AutomotiveSongQueue>,
    previousSource: AutomotiveLikedQueueSource,
    source: AutomotiveLikedQueueSource,
): Boolean {
    if (previousSource == source) return false
    likedContexts.forEach { (id, queue) -> if (queues[id] === queue) queues.remove(id) }
    likedContexts.clear()
    return true
}

internal class AutomotiveLibraryPager(
    private val load: suspend (limit: Int, offset: Int) -> List<SongItem>,
) {
    private val mutex = Mutex()
    private val songs = mutableListOf<SongItem>()
    private var offset = 0
    private var complete = false
    private var identity: List<String>? = null
    private var blocked: SongBlockSnapshot? = null

    suspend fun page(
        page: Int,
        pageSize: Int,
        identity: List<String>,
        blocked: SongBlockSnapshot,
    ): List<SongItem> =
        mutex.withLock {
            if (page < 0 || pageSize <= 0 || page.toLong() * pageSize > Int.MAX_VALUE) return@withLock emptyList()
            if (page == 0 || this.identity != identity || this.blocked != blocked) {
                songs.clear()
                offset = 0
                complete = false
                this.identity = identity
                this.blocked = blocked
            }
            val required = ((page.toLong() + 1) * pageSize).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            while (!complete && songs.size < required) {
                val limit = maxOf(100, required - songs.size)
                val batch = load(limit, offset)
                songs += BlockedContent.filterPlayableSongs(batch, blocked)
                offset += batch.size
                complete = batch.size < limit
            }
            AutomotivePaging.page(songs, page, pageSize).toList()
        }
}

internal class AutomotiveMediaLibrary(
    private val context: Context,
    private val database: MusicDatabase,
    private val repository: YouTubeRepository = GlobalYouTubeRepository.instance,
    private val isNetworkConnected: () -> Boolean = { PlaybackNetworkStateStore.current.connected },
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val refreshLikes: suspend () -> Boolean = { SongLikeState.refreshLikesFromRemote(force = false) },
) {
    private data class RemotePlaylistState(
        val identity: List<String>,
        var page: PlaylistPage? = null,
    ) {
        val songs: List<SongItem> get() = page?.songs.orEmpty()
        val complete: Boolean get() = page?.hasMore == false
    }

    private val mediaItems =
        object : LruCache<String, MediaItem>(MAX_QUEUE_CONTEXT_SONGS) {
            override fun entryRemoved(
                evicted: Boolean,
                key: String,
                oldValue: MediaItem,
                newValue: MediaItem?,
            ) {
                if (newValue == null) {
                    songQueuesByMediaId.remove(key)
                    songQueueParents.remove(key)
                    likedQueueContexts.remove(key)
                }
            }
        }
    private val songQueuesByMediaId = ConcurrentHashMap<String, AutomotiveSongQueue>()
    private val remoteQueueParents = ConcurrentHashMap<String, AutomotiveSongQueue>()
    private val songQueueParents = ConcurrentHashMap<String, String>()
    private val likedQueueContexts = ConcurrentHashMap<String, AutomotiveSongQueue>()
    private val signedOutLocalLibrary: Boolean
        get() = Settings.shared.dataSyncId.isBlank() && !hasSupportedYouTubeAuthCookie(Settings.shared.innerTubeCookie)
    private var cachedLikeSource = likedQueueSource()
    private var cachedIdentity = currentHomeIdentity()

    private fun likedQueueSource() =
        AutomotiveLikedQueueSource(
            SongLikeState.likedSongsFlow.value,
            Settings.shared.likedSongsOrderAccount,
            signedOutLocalLibrary,
        )

    suspend fun refreshLikedSongs() {
        if (!signedOutLocalLibrary && isNetworkConnected()) {
            refreshLikes()
        }
    }

    suspend fun observeLikedSongs(onChanged: (Int) -> Unit) {
        combine(
            SongLikeState.likedSongsFlow,
            snapshotFlow { Settings.shared.likedSongsOrderAccount to signedOutLocalLibrary },
        ) { liked, identity -> AutomotiveLikedQueueSource(liked, identity.first, identity.second) }
            .withLegacyLikes {
                database.dao().likedSongsByCreateDateAsc().map { legacy -> legacy.map { it.toSongItem() } }
            }.map { source -> source.copy(likes = filterSongs(source.likes)) }
            .distinctUntilChanged()
            .collect { source ->
                invalidateChangedLikeQueues()
                onChanged(source.likes.size + if (source.likes.isNotEmpty()) 1 else 0)
            }
    }

    private fun invalidateChangedLikeQueues() {
        val identity = currentHomeIdentity()
        if (cachedIdentity != identity) {
            cachedIdentity = identity
            remotePlaylists.clear()
            remoteQueueParents.clear()
            songQueuesByMediaId.clear()
            songQueueParents.clear()
            likedQueueContexts.clear()
            mediaItems.evictAll()
            searchResults.clear()
        }
        val source = likedQueueSource()
        if (invalidateLikedQueueContexts(songQueuesByMediaId, likedQueueContexts, cachedLikeSource, source)) {
            cachedLikeSource = source
        }
    }

    private data class CachedSearch(
        val songs: List<SongItem>,
        val cachedAtMs: Long,
        val remoteSucceeded: Boolean,
    )

    private val searchResults = ConcurrentHashMap<String, CachedSearch>()
    private val remotePlaylists = ConcurrentHashMap<String, RemotePlaylistState>()
    private val remotePlaylistLocks = ConcurrentHashMap<String, Mutex>()
    private val homeLock = Mutex()
    private var homeIdentity: List<String>? = null
    private var homeItems = emptyList<YTItem>()
    private var homeLoadedAtMs = 0L

    private fun currentHomeIdentity() =
        listOf(Settings.shared.dataSyncId, Settings.shared.innerTubeCookie, Settings.shared.contentLanguage, Settings.shared.contentCountry)

    private suspend fun homeChildren(): List<MediaItem> =
        homeLock.withLock {
            val identity = currentHomeIdentity()
            if (homeIdentity != identity) {
                homeIdentity = identity
                homeItems = emptyList()
                homeLoadedAtMs = 0L
            }
            if (isNetworkConnected() && (homeItems.isEmpty() || nowMs() - homeLoadedAtMs >= SEARCH_CACHE_TTL_MS)) {
                try {
                    val items =
                        repository
                            .getHomePageData()
                            .sections
                            .flatMap { it.items }
                            .distinctBy { it.id }
                    if (identity != currentHomeIdentity()) return@withLock emptyList()
                    if (items.isNotEmpty()) {
                        homeItems = items
                        homeLoadedAtMs = nowMs()
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (homeItems.isEmpty()) throw error
                }
            }
            if (identity != currentHomeIdentity()) return@withLock emptyList()
            BlockedContent.filterItems(homeItems).mapNotNull { item ->
                when (item) {
                    is SongItem -> {
                        song(item)
                    }

                    is AlbumItem -> {
                        folder(
                            AutomotiveMediaIds.album(item.id),
                            item.title,
                            MediaMetadata.MEDIA_TYPE_ALBUM,
                            item.thumbnail,
                            item.artists.joinToString { it.displayName },
                        )
                    }

                    is ArtistItem -> {
                        folder(AutomotiveMediaIds.artist(item.id), item.title, MediaMetadata.MEDIA_TYPE_ARTIST, item.thumbnail)
                    }

                    is PlaylistItem -> {
                        folder(
                            AutomotiveMediaIds.youtubePlaylist(item.id),
                            item.title,
                            MediaMetadata.MEDIA_TYPE_PLAYLIST,
                            libraryArtwork(item.id, item.thumbnail, item.customThumbnail),
                            item.author,
                        )
                    }

                    else -> {
                        null
                    }
                }
            }
        }

    val rootItem: MediaItem =
        folder(
            mediaId = AutomotiveMediaIds.ROOT,
            title = context.getString(R.string.app_name),
            childPlayableStyle = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM,
            childBrowsableStyle = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_CATEGORY_LIST_ITEM,
        )

    fun rootChildren(
        browsableOnly: Boolean = true,
        childLimit: Int = 4,
    ): List<MediaItem> {
        val items = allRootChildren(browsableOnly)
        if (items.size <= childLimit) return items
        return items.take((childLimit - 1).coerceAtLeast(0)) +
            folder(AutomotiveMediaIds.COLLECTIONS, context.getString(R.string.library))
    }

    private fun allRootChildren(browsableOnly: Boolean): List<MediaItem> {
        val pins = Settings.shared.getAutomotivePinnedPlaylists()
        val pinnedItems =
            if (pins.isEmpty()) {
                emptyList()
            } else if (browsableOnly) {
                listOf(
                    folder(
                        mediaId = AutomotiveMediaIds.PINNED_PLAYLISTS,
                        title = context.getString(R.string.android_auto_driving_playlists),
                        mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
                        childPlayableStyle = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM,
                    ),
                )
            } else {
                pins.map(::pinnedPlaylist)
            }
        return pinnedItems +
            listOf(
                folder(AutomotiveMediaIds.HOME, context.getString(R.string.home)),
                folder(AutomotiveMediaIds.HISTORY, context.getString(R.string.history)),
                folder(AutomotiveMediaIds.LIKED, context.getString(R.string.liked_songs)),
                folder(AutomotiveMediaIds.DOWNLOADS, context.getString(R.string.downloads)),
                folder(AutomotiveMediaIds.TOP, context.getString(R.string.my_top_100)),
                folder(AutomotiveMediaIds.CACHED, context.getString(R.string.cached_playlist)),
                folder(AutomotiveMediaIds.UPLOADED, context.getString(R.string.uploaded_playlist_name)),
                folder(AutomotiveMediaIds.SONGS, context.getString(R.string.songs)),
                folder(AutomotiveMediaIds.ALBUMS, context.getString(R.string.albums), MediaMetadata.MEDIA_TYPE_FOLDER_ALBUMS),
                folder(AutomotiveMediaIds.ARTISTS, context.getString(R.string.artists), MediaMetadata.MEDIA_TYPE_FOLDER_ARTISTS),
                folder(AutomotiveMediaIds.PLAYLISTS, context.getString(R.string.playlists), MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS),
                folder(
                    AutomotiveMediaIds.YOUTUBE_PLAYLISTS,
                    context.getString(R.string.youtube_playlists),
                    MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
                ),
                folder(AutomotiveMediaIds.PODCASTS, context.getString(R.string.podcasts)),
            )
    }

    suspend fun children(
        parentId: String,
        page: Int,
        pageSize: Int,
        rootBrowsableOnly: Boolean = true,
        rootChildLimit: Int = 4,
    ): List<MediaItem> {
        invalidateChangedLikeQueues()
        if (page < 0 || pageSize <= 0) return emptyList()
        if (parentId == AutomotiveMediaIds.SONGS) {
            return librarySongChildren(page, pageSize)
        }
        if (parentId == AutomotiveMediaIds.ROOT) {
            return AutomotivePaging.page(rootChildren(rootBrowsableOnly, rootChildLimit), page, pageSize)
        }

        AutomotiveMediaIds.youtubePlaylistId(parentId)?.let { playlistId ->
            return remotePlaylistChildren(playlistId, page, pageSize).also { items ->
                items.forEach { item ->
                    synchronized(mediaItems) {
                        if (mediaItems[item.mediaId] != null) songQueueParents[item.mediaId] = parentId
                    }
                }
            }
        }

        val items =
            when (parentId) {
                AutomotiveMediaIds.COLLECTIONS -> {
                    allRootChildren(browsableOnly = true)
                }

                AutomotiveMediaIds.HOME -> {
                    homeChildren()
                }

                AutomotiveMediaIds.HISTORY -> {
                    database
                        .dao()
                        .events()
                        .first()
                        .distinctBy { it.song.id }
                        .map { it.song.toSongItem() }
                        .let(::filterSongs)
                        .map(::song)
                }

                AutomotiveMediaIds.LIKED -> {
                    autoPlaylistSongs(AutomotiveAutoPlaylist.LIKED).map(::song)
                }

                AutomotiveMediaIds.DOWNLOADS -> {
                    autoPlaylistSongs(AutomotiveAutoPlaylist.DOWNLOADED).map(::song)
                }

                AutomotiveMediaIds.TOP -> {
                    autoPlaylistSongs(AutomotiveAutoPlaylist.TOP).map(::song)
                }

                AutomotiveMediaIds.CACHED -> {
                    autoPlaylistSongs(AutomotiveAutoPlaylist.CACHED).map(::song)
                }

                AutomotiveMediaIds.UPLOADED -> {
                    autoPlaylistSongs(AutomotiveAutoPlaylist.UPLOADED).map(::song)
                }

                AutomotiveMediaIds.ALBUMS -> {
                    val blockedArtistIds = BlockedContent.artistIds()
                    database
                        .dao()
                        .albumsByNameAsc(includeBookmarked = true)
                        .first()
                        .filterNot { album -> album.artists.any { it.id.isNotBlank() && it.id in blockedArtistIds } }
                        .map { album ->
                            folder(
                                mediaId = AutomotiveMediaIds.album(album.id),
                                title = album.title,
                                mediaType = MediaMetadata.MEDIA_TYPE_ALBUM,
                                artwork = album.thumbnailUrl,
                                subtitle = album.artists.joinToString { it.displayName },
                            )
                        }
                }

                AutomotiveMediaIds.ARTISTS -> {
                    val blockedArtistIds = BlockedContent.artistIds()
                    database
                        .dao()
                        .artistsByNameAsc(includeBookmarked = true)
                        .first()
                        .filterNot { it.id.isNotBlank() && it.id in blockedArtistIds }
                        .map { artist ->
                            folder(
                                mediaId = AutomotiveMediaIds.artist(artist.id),
                                title = ArtistNameAliases.resolve(artist.id, artist.title),
                                mediaType = MediaMetadata.MEDIA_TYPE_ARTIST,
                                artwork = artist.thumbnailUrl,
                            )
                        }
                }

                AutomotiveMediaIds.PLAYLISTS -> {
                    database
                        .dao()
                        .playlistsByNameAsc()
                        .first()
                        .map { playlist ->
                            folder(
                                mediaId = automotiveStoredPlaylistMediaId(playlist.playlist),
                                title = playlist.title,
                                mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST,
                                artwork = libraryArtwork(playlist.id, playlist.thumbnailUrl, playlist.playlist.customThumbnailUrl),
                            )
                        }
                }

                AutomotiveMediaIds.YOUTUBE_PLAYLISTS -> {
                    youtubePlaylistFolders()
                }

                AutomotiveMediaIds.PODCASTS -> {
                    autoPlaylistSongs(AutomotiveAutoPlaylist.PODCASTS).map(::song)
                }

                AutomotiveMediaIds.PINNED_PLAYLISTS -> {
                    Settings.shared.getAutomotivePinnedPlaylists().map(::pinnedPlaylist)
                }

                else -> {
                    collectionChildren(
                        parentId,
                        requiredCount = ((page.toLong() + 1L) * pageSize).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                        refresh = page == 0,
                    )
                }
            }
        val contextualItems = cacheSongQueue(items, parentId, liked = parentId == AutomotiveMediaIds.LIKED)
        val children =
            if (contextualItems.isNotEmpty() && AutomotiveMediaIds.supportsShuffle(parentId)) {
                listOf(shuffleItem(parentId)) + contextualItems
            } else {
                contextualItems
            }
        return AutomotivePaging.page(children, page, pageSize)
    }

    private suspend fun youtubePlaylistFolders(): List<MediaItem> {
        if (isNetworkConnected()) {
            val result = repository.getUserPlaylistsResult()
            if (result.complete || result.items.isNotEmpty()) {
                return result.items.filterIsInstance<PlaylistItem>().map { playlist ->
                    folder(
                        mediaId = AutomotiveMediaIds.youtubePlaylist(playlist.id),
                        title = playlist.title,
                        mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST,
                        artwork = libraryArtwork(playlist.id, playlist.thumbnail, playlist.customThumbnail),
                        subtitle = playlist.author,
                    )
                }
            }
        }
        return database
            .dao()
            .playlistsByNameAsc()
            .first()
            .filter { !it.playlist.isLocal && !it.playlist.browseId.isNullOrBlank() }
            .map { playlist ->
                folder(
                    mediaId = automotiveStoredPlaylistMediaId(playlist.playlist),
                    title = playlist.title,
                    mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST,
                    artwork = libraryArtwork(playlist.id, playlist.thumbnailUrl, playlist.playlist.customThumbnailUrl),
                )
            }
    }

    private val libraryPager =
        AutomotiveLibraryPager { limit, offset ->
            database
                .dao()
                .songsByNameAsc(limit = limit, offset = offset)
                .first()
                .map { it.toSongItem() }
        }

    private suspend fun librarySongChildren(
        page: Int,
        pageSize: Int,
    ): List<MediaItem> =
        libraryPager.page(page, pageSize, currentHomeIdentity(), BlockedContent.snapshot()).mapIndexed { index, track ->
            val position = (page.toLong() * pageSize + index).toInt()
            val mediaId = AutomotiveMediaIds.browseSong(AutomotiveMediaIds.SONGS, position, track.id)
            song(track).buildUpon().setMediaId(mediaId).build()
        }

    suspend fun item(mediaId: String): MediaItem? {
        invalidateChangedLikeQueues()
        AutomotiveMediaIds.shuffleParent(mediaId)?.let { return shuffleItem(it) }
        if (mediaId == AutomotiveMediaIds.ROOT) return rootItem
        if (mediaId == AutomotiveMediaIds.COLLECTIONS) return folder(mediaId, context.getString(R.string.library))
        mediaItems[mediaId]?.let { item ->
            val artwork = mediaArtworkUri(context, item.mediaMetadata.artworkUri?.toString())
            return item
                .buildUpon()
                .setMediaMetadata(
                    item.mediaMetadata
                        .buildUpon()
                        .setArtworkUri(artwork)
                        .build(),
                ).build()
        }
        allRootChildren(browsableOnly = false).firstOrNull { it.mediaId == mediaId }?.let { return it }
        allRootChildren(browsableOnly = true).firstOrNull { it.mediaId == mediaId }?.let { return it }
        // Browsers can restore a subscription after the service's item cache has been lost.
        val parents =
            when {
                AutomotiveMediaIds.albumId(mediaId) != null -> {
                    listOf(AutomotiveMediaIds.ALBUMS)
                }

                AutomotiveMediaIds.artistId(mediaId) != null -> {
                    listOf(AutomotiveMediaIds.ARTISTS)
                }

                AutomotiveMediaIds.localPlaylistId(mediaId) != null -> {
                    listOf(AutomotiveMediaIds.PLAYLISTS)
                }

                AutomotiveMediaIds.youtubePlaylistId(mediaId) != null -> {
                    listOf(AutomotiveMediaIds.PLAYLISTS, AutomotiveMediaIds.YOUTUBE_PLAYLISTS)
                }

                else -> {
                    emptyList()
                }
            }
        for (parent in parents) {
            children(parent, 0, Int.MAX_VALUE).firstOrNull { it.mediaId == mediaId }?.let { return it }
        }
        return resolveSong(mediaId)?.let(::song)
    }

    suspend fun search(
        query: String,
        page: Int,
        pageSize: Int,
    ): List<MediaItem> = AutomotivePaging.page(cacheSongQueue(searchSongs(query).map(::song), "auto:search:$query"), page, pageSize)

    suspend fun searchSongs(query: String): List<SongItem> {
        invalidateChangedLikeQueues()
        val key = query.trim().lowercase()
        if (key.isBlank()) return emptyList()
        val connected = isNetworkConnected()
        searchResults[key]
            ?.takeIf { nowMs() - it.cachedAtMs < SEARCH_CACHE_TTL_MS && (!connected || it.remoteSucceeded) }
            ?.let { return filterSongs(it.songs) }

        val (songs, remoteSucceeded) =
            coroutineScope {
                val local =
                    async {
                        database
                            .dao()
                            .searchSongs(query.trim(), SEARCH_LIMIT)
                            .first()
                            .map { it.toSongItem() }
                    }
                val remote =
                    async {
                        if (!connected) return@async null
                        repository.searchFiltered(query.trim(), SearchFilter.SONG)
                    }
                val page = remote.await()
                val combined =
                    filterSongs(
                        local.await() + page?.items.orEmpty().filterIsInstance<SongItem>(),
                    ).distinctBy { it.id }.take(SEARCH_LIMIT)
                combined to (page?.onlineSearchFailed == false)
            }
        songs.forEach { song(it) }
        if (searchResults.size >= MAX_CACHED_SEARCHES) {
            searchResults.keys.firstOrNull()?.let(searchResults::remove)
        }
        searchResults[key] = CachedSearch(songs, nowMs(), remoteSucceeded)
        return songs
    }

    suspend fun resolveSong(mediaItem: MediaItem): SongItem? {
        val query = mediaItem.requestMetadata.searchQuery?.takeIf { it.isNotBlank() }
        if (query != null) return voiceSearchRequest(query, mediaItem.requestMetadata.extras).bestMatch(searchSongs(query))
        return resolveSong(mediaItem.mediaId)
    }

    suspend fun resolveVoiceSearch(request: VoiceSearchRequest): AutomotiveVoiceQueue {
        if (request.matchQuery.isBlank()) {
            return database
                .dao()
                .songsByNameAsc()
                .first()
                .map { it.toSongItem() }
                .let(::filterSongs)
                .shuffled()
                .let(::AutomotiveVoiceQueue)
        }
        if (request.focus == VoiceSearchFocus.ANY || request.focus == VoiceSearchFocus.PLAYLIST) {
            val collections =
                AutomotiveAutoPlaylist.entries.map { type ->
                    val title =
                        context.getString(
                            when (type) {
                                AutomotiveAutoPlaylist.LIKED -> R.string.liked_songs
                                AutomotiveAutoPlaylist.DOWNLOADED -> R.string.downloads
                                AutomotiveAutoPlaylist.TOP -> R.string.my_top_100
                                AutomotiveAutoPlaylist.CACHED -> R.string.cached_playlist
                                AutomotiveAutoPlaylist.UPLOADED -> R.string.uploaded_playlist_name
                                AutomotiveAutoPlaylist.PODCASTS -> R.string.podcasts
                            },
                        )
                    PlaylistItem(type.id, title, null)
                }
            request.bestMatch(collections)?.let { collection ->
                val songs = autoPlaylistSongs(checkNotNull(AutomotiveAutoPlaylist.fromId(collection.id)))
                if (songs.isNotEmpty()) return AutomotiveVoiceQueue(songs)
            }
            val playlists = database.dao().playlistsByNameAsc().first()
            val match = request.bestMatch(playlists.map { PlaylistItem(it.id, it.title, it.thumbnailUrl) })
            val local = playlists.firstOrNull { it.id == match?.id }
            if (local != null) {
                if (!local.playlist.isLocal && local.playlist.browseId != null) {
                    val queue = remoteVoicePlaylist(local.playlist.browseId!!)
                    if (queue.songs.isNotEmpty()) return queue
                }
                val songs =
                    if (local.playlist.isLocal || local.playlist.browseId == null) {
                        database.refreshHistoryPlaylist(local.id)
                        database
                            .dao()
                            .playlistSongs(local.id)
                            .first()
                            .map { it.song.toSongItem() }
                    } else {
                        emptyList()
                    }.let(::filterSongs)
                if (songs.isNotEmpty()) return AutomotiveVoiceQueue(songs)
            }
        }
        if (request.focus == VoiceSearchFocus.SONG || request.focus == VoiceSearchFocus.ANY) {
            val localSongs =
                database
                    .dao()
                    .songsByNameAsc()
                    .first()
                    .map { it.toSongItem() }
                    .let(::filterSongs)
            val candidates = filterSongs(localSongs + searchSongs(request.searchQuery)).distinctBy { it.id }
            request.bestMatch(candidates)?.let { return AutomotiveVoiceQueue(listOf(it)) }
            if (request.focus == VoiceSearchFocus.SONG) return AutomotiveVoiceQueue(emptyList())
        }
        if (request.focus == VoiceSearchFocus.ARTIST || request.focus == VoiceSearchFocus.ANY) {
            val blockedArtistIds = BlockedContent.artistIds()
            val artists =
                database
                    .dao()
                    .artistsByNameAsc(includeBookmarked = true)
                    .first()
                    .filterNot { it.id.isNotBlank() && it.id in blockedArtistIds }
                    .map { ArtistItem(it.id, it.title, it.thumbnailUrl) }
            request.bestMatch(artists)?.let { artist ->
                val songs =
                    collectionChildren(AutomotiveMediaIds.artist(artist.id), Int.MAX_VALUE, false)
                        .mapNotNull(::cachedOrTaggedSong)
                if (songs.isNotEmpty()) return AutomotiveVoiceQueue(songs)
            }
        }
        if (request.focus == VoiceSearchFocus.ALBUM || request.focus == VoiceSearchFocus.ANY) {
            val albums =
                database
                    .dao()
                    .albumsByNameAsc(includeBookmarked = true)
                    .first()
                    .map { AlbumItem(it.id, it.title, it.thumbnailUrl, it.artists.map { artist -> ArtistTiny(artist.id, artist.name) }) }
            request.bestMatch(albums)?.let { album ->
                val songs =
                    collectionChildren(AutomotiveMediaIds.album(album.id), Int.MAX_VALUE, false)
                        .mapNotNull(::cachedOrTaggedSong)
                if (songs.isNotEmpty()) return AutomotiveVoiceQueue(songs)
            }
        }
        if (!isNetworkConnected()) return AutomotiveVoiceQueue(emptyList())
        val filters =
            when (request.focus) {
                VoiceSearchFocus.ARTIST -> listOf(SearchFilter.ARTIST)
                VoiceSearchFocus.ALBUM -> listOf(SearchFilter.ALBUM)
                VoiceSearchFocus.PLAYLIST -> listOf(SearchFilter.FEATURED_PLAYLIST, SearchFilter.COMMUNITY_PLAYLIST)
                else -> listOf(SearchFilter.ARTIST, SearchFilter.ALBUM, SearchFilter.FEATURED_PLAYLIST, SearchFilter.COMMUNITY_PLAYLIST)
            }
        val candidates = filters.flatMap { repository.searchFiltered(request.searchQuery, it).items }
        return when (val match = request.bestMatch(candidates)) {
            is ArtistItem -> repository.startArtistRadio(match.id).ifEmpty { repository.getArtistSongs(match.id) }
            is AlbumItem -> repository.getAlbum(match.id)?.songs.orEmpty()
            is PlaylistItem -> return remoteVoicePlaylist(match.id)
            else -> emptyList()
        }.let(::filterSongs).let(::AutomotiveVoiceQueue)
    }

    private suspend fun remoteVoicePlaylist(id: String): AutomotiveVoiceQueue {
        if (!isNetworkConnected()) return AutomotiveVoiceQueue(playlistSongs(id, null).let(::filterSongs))
        val page = repository.getPlaylistPages(id, applyContentFilters = false).first { filterSongs(it.songs).isNotEmpty() || !it.hasMore }
        return AutomotiveVoiceQueue(filterSongs(page.songs), page)
    }

    suspend fun resolvePinnedPlaylist(mediaItem: MediaItem): AutomotivePinnedPlaylistQueue? {
        invalidateChangedLikeQueues()
        val sourceAndId =
            AutomotiveMediaIds.pinnedLocalPlaylistId(mediaItem.mediaId)?.let { AutomotivePlaylistSource.LOCAL to it }
                ?: AutomotiveMediaIds.pinnedYoutubePlaylistId(mediaItem.mediaId)?.let { AutomotivePlaylistSource.YOUTUBE to it }
                ?: AutomotiveMediaIds.pinnedAutoPlaylistId(mediaItem.mediaId)?.let { AutomotivePlaylistSource.AUTO to it }
                ?: return null
        val pinned =
            Settings.shared
                .getAutomotivePinnedPlaylists()
                .firstOrNull { it.source == sourceAndId.first && it.id == sourceAndId.second }
                ?: return null
        val shuffle = Settings.shared.androidAutoPinnedPlaylistPlaybackMode == AutomotivePinnedPlaylistPlaybackMode.SHUFFLE
        val songs =
            when (pinned.source) {
                AutomotivePlaylistSource.LOCAL -> {
                    storedPlaylistSongs(pinned.id, PINNED_PLAYLIST_INITIAL_SONGS, refresh = true)
                }

                AutomotivePlaylistSource.YOUTUBE -> {
                    playlistSongs(pinned.id, PINNED_PLAYLIST_INITIAL_SONGS, refresh = true)
                }

                AutomotivePlaylistSource.AUTO -> {
                    AutomotiveAutoPlaylist.fromId(pinned.id)?.let { autoPlaylistSongs(it) }.orEmpty()
                }
            }.let(::filterSongs)
        val remoteId =
            when (pinned.source) {
                AutomotivePlaylistSource.YOUTUBE -> {
                    pinned.id
                }

                AutomotivePlaylistSource.LOCAL -> {
                    database
                        .dao()
                        .playlist(pinned.id)
                        .first()
                        ?.playlist
                        ?.let(::automotiveStoredPlaylistMediaId)
                        ?.let(AutomotiveMediaIds::youtubePlaylistId)
                }

                AutomotivePlaylistSource.AUTO -> {
                    null
                }
            }
        return AutomotivePinnedPlaylistQueue(
            title = pinned.title,
            songs = songs,
            shuffle = shuffle,
            playlistPage =
                remoteId
                    ?.let { remotePlaylists[it.removePrefix("VL")] }
                    ?.takeIf { it.identity == currentHomeIdentity() }
                    ?.page
                    ?.takeIf { isNetworkConnected() && it.hasMore },
        )
    }

    suspend fun resolveAddition(mediaItem: MediaItem): List<SongItem> =
        resolvePinnedPlaylist(mediaItem)?.let { pinned ->
            var page = pinned.playlistPage
            while (page?.hasMore == true) page = repository.continuePlaylistPage(page, applyContentFilters = false)
            page?.songs?.let(::filterSongs) ?: pinned.songs
        } ?: listOfNotNull(resolveSong(mediaItem))

    fun playableItem(song: SongItem): MediaItem = song(song)

    suspend fun resolveSongQueue(
        mediaItem: MediaItem,
        random: Random = Random.Default,
    ): AutomotiveSongQueue? {
        invalidateChangedLikeQueues()
        AutomotiveMediaIds.shuffleParent(mediaItem.mediaId)?.let { parent ->
            val firstSong =
                children(parent, 0, PINNED_PLAYLIST_INITIAL_SONGS)
                    .firstOrNull { AutomotiveMediaIds.songId(it.mediaId) != null } ?: return null
            val queue = resolveSongQueue(firstSong, random) ?: return null
            return queue.copy(startIndex = random.nextInt(queue.songs.size), shuffle = true)
        }
        val selection = AutomotiveMediaIds.browseSong(mediaItem.mediaId)
        if (selection?.parentId == AutomotiveMediaIds.SONGS) {
            val songs =
                database
                    .dao()
                    .songsByNameAsc()
                    .first()
                    .map { it.toSongItem() }
                    .let(::filterSongs)
            val index = songs.indexOfFirst { it.id == selection.songId }.takeIf { it >= 0 } ?: return null
            return AutomotiveSongQueue(songs, index)
        }
        if (selection?.parentId?.startsWith("auto:search:") == true && songQueuesByMediaId[mediaItem.mediaId] == null) {
            val songs = searchSongs(selection.parentId.removePrefix("auto:search:"))
            val index =
                selection.index.takeIf { songs.getOrNull(it)?.id == selection.songId }
                    ?: songs.indexOfFirst { it.id == selection.songId }.takeIf { it >= 0 }
                    ?: return null
            return AutomotiveSongQueue(songs, index)
        }
        val parent = songQueueParents[mediaItem.mediaId] ?: selection?.parentId?.takeUnless { it.startsWith("auto:search:") }
        if (!isNetworkConnected() ||
            (songQueuesByMediaId[mediaItem.mediaId] == null && parent?.let(remoteQueueParents::get) == null)
        ) {
            parent?.let { parent ->
                val remotePlaylist = isNetworkConnected() && AutomotiveMediaIds.youtubePlaylistId(parent) != null
                val pageSize =
                    if (remotePlaylist) {
                        ((selection?.index ?: 0).toLong() + 2)
                            .coerceAtMost(
                                Int.MAX_VALUE.toLong(),
                            ).toInt()
                    } else {
                        Int.MAX_VALUE
                    }
                val selectedId = AutomotiveMediaIds.songId(mediaItem.mediaId)

                suspend fun load(limit: Int): Pair<AutomotiveSongQueue?, List<SongItem>> {
                    val items = children(parent, 0, limit)
                    val remoteQueue = remoteQueueParents[parent].takeIf { remotePlaylist }
                    return remoteQueue to (remoteQueue?.songs ?: items.mapNotNull(::cachedOrTaggedSong))
                }
                var (remoteQueue, songs) = load(pageSize)
                // A changed playlist may move the selected song beyond the original page.
                if (remotePlaylist && songs.none { it.id == selectedId }) {
                    load(Int.MAX_VALUE).let { (queue, loaded) ->
                        remoteQueue = queue
                        songs = loaded
                    }
                }
                if (songs.isEmpty()) return null
                val selectedIndex =
                    AutomotiveMediaIds
                        .browseSong(mediaItem.mediaId)
                        ?.index
                        ?.takeIf { songs.getOrNull(it)?.id == selectedId }
                        ?: songs.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 } ?: return null
                return AutomotiveSongQueue(songs, selectedIndex, remoteQueue?.playlistPage)
            }
        }
        parent?.let { parent ->
            remoteQueueParents[parent]?.let { queue ->
                val selection = AutomotiveMediaIds.browseSong(mediaItem.mediaId) ?: return null
                return queue
                    .takeIf { it.songs.getOrNull(selection.index)?.id == AutomotiveMediaIds.songId(mediaItem.mediaId) }
                    ?.copy(startIndex = selection.index)
            }
        }
        return songQueuesByMediaId[mediaItem.mediaId]
    }

    private fun cachedSong(mediaId: String): SongItem? = mediaItems[mediaId]?.localConfiguration?.tag as? SongItem

    fun resolveCachedSong(mediaItem: MediaItem): SongItem? {
        if (AutomotiveMediaIds.queueSong(mediaItem.mediaId) != null) return null
        val videoId = AutomotiveMediaIds.songId(mediaItem.mediaId) ?: mediaItem.mediaId
        // Resolved requests must survive eviction while another browse or search fills the cache.
        (mediaItem.localConfiguration?.tag as? SongItem)?.takeIf { it.id == videoId }?.let { return it }
        cachedSong(mediaItem.mediaId)?.let { return it }
        return cachedSong(AutomotiveMediaIds.song(videoId))
    }

    // Items built in this call retain their songs even when a large page exceeds the session cache.
    private fun cachedOrTaggedSong(item: MediaItem): SongItem? = item.localConfiguration?.tag as? SongItem ?: resolveCachedSong(item)

    private suspend fun resolveSong(mediaId: String): SongItem? {
        cachedSong(mediaId)?.let { return it }
        if (AutomotiveMediaIds.queueSong(mediaId) != null) return null
        val selection = AutomotiveMediaIds.browseSong(mediaId)
        val videoId =
            AutomotiveMediaIds.songId(mediaId)
                ?: mediaId.takeIf { !it.startsWith("auto:") }
                ?: return null
        cachedSong(AutomotiveMediaIds.song(videoId))?.let { return it }
        val local =
            database.dao().getSongById(videoId)?.toSongItem()
                ?: selection
                    ?.parentId
                    ?.takeIf { it.startsWith("auto:search:") }
                    ?.removePrefix("auto:search:")
                    ?.let { query -> searchSongs(query).firstOrNull { it.id == videoId } }
                ?: return null
        return local.takeUnless { it.isUnavailable || BlockedContent.isBlocked(it) }?.also { song(it) }
    }

    private suspend fun collectionChildren(
        parentId: String,
        requiredCount: Int,
        refresh: Boolean,
    ): List<MediaItem> {
        AutomotiveMediaIds.albumId(parentId)?.let { albumId ->
            val stored =
                database
                    .dao()
                    .storedAlbumSongs(albumId)
                    .first()
                    .map { it.toSongItem() }
            val remote =
                homeItems.any { it is AlbumItem && it.id == albumId } ||
                    database
                        .dao()
                        .album(albumId)
                        .first()
                        ?.album
                        ?.bookmarkedAt != null
            return collectionSongs(stored, remote) { repository.getAlbum(albumId)?.songs.orEmpty() }.map(::song)
        }
        AutomotiveMediaIds.artistId(parentId)?.let { artistId ->
            val bookmarked = database.dao().getArtistById(artistId)?.bookmarkedAt != null
            val stored =
                (if (bookmarked) database.dao().storedArtistSongs(artistId) else database.dao().artistSongsByNameAsc(artistId))
                    .first()
                    .map { it.toSongItem() }
            val remote = bookmarked || homeItems.any { it is ArtistItem && it.id == artistId }
            return collectionSongs(stored, remote) { repository.getArtistSongs(artistId) }.map(::song)
        }
        AutomotiveMediaIds.localPlaylistId(parentId)?.let { playlistId ->
            return storedPlaylistSongs(playlistId, requiredCount, refresh)
                .let(::filterSongs)
                .map(::song)
        }
        return emptyList()
    }

    private suspend fun collectionSongs(
        stored: List<SongItem>,
        remote: Boolean,
        load: suspend () -> List<SongItem>,
    ): List<SongItem> {
        if (!remote || !isNetworkConnected()) return filterSongs(stored)
        return try {
            filterSongs(load())
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (stored.isEmpty()) throw error
            filterSongs(stored)
        }
    }

    private suspend fun storedPlaylistSongs(
        playlistId: String,
        requiredCount: Int?,
        refresh: Boolean = false,
    ): List<SongItem> {
        database.refreshHistoryPlaylist(playlistId)
        val playlist =
            database
                .dao()
                .playlist(playlistId)
                .first()
                ?.playlist
        val remoteId = playlist?.let(::automotiveStoredPlaylistMediaId)?.let(AutomotiveMediaIds::youtubePlaylistId)
        val stored =
            database
                .dao()
                .playlistSongs(playlistId)
                .first()
                .map { it.song.toSongItem() }
        if (remoteId == null || !isNetworkConnected()) return stored
        return try {
            loadRemotePlaylistSongs(remoteId, requiredCount, refresh)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            remotePlaylists[remoteId.removePrefix("VL")]
                ?.takeIf { it.identity == currentHomeIdentity() }
                ?.songs
                ?.toList()
                .orEmpty()
                .ifEmpty { stored }
        }
    }

    private suspend fun autoPlaylistSongs(type: AutomotiveAutoPlaylist): List<SongItem> =
        when (type) {
            AutomotiveAutoPlaylist.LIKED -> {
                automotiveLikedSongs(
                    liked = SongLikeState.likedSongsFlow.first(),
                    signedOut = signedOutLocalLibrary,
                ) {
                    database
                        .dao()
                        .likedSongsByCreateDateAsc()
                        .first()
                        .map { it.toSongItem() }
                }
            }

            AutomotiveAutoPlaylist.DOWNLOADED -> {
                cachedSongs(KIND_DOWNLOAD)
            }

            AutomotiveAutoPlaylist.TOP -> {
                database
                    .dao()
                    .mostPlayedSongs(0L, limit = 100)
                    .first()
                    .map { it.toSongItem() }
            }

            AutomotiveAutoPlaylist.CACHED -> {
                loadOrderedCachedSongs(database) { entries ->
                    withContext(Dispatchers.IO) {
                        entries.filter(::isCachedAudioAvailable)
                    }
                }
            }

            AutomotiveAutoPlaylist.UPLOADED -> {
                val remote =
                    runCatching { repository.getLibraryUploadSongs(limit = 500) }
                        .getOrDefault(emptyList())
                remote.ifEmpty {
                    database
                        .dao()
                        .uploadedSongsByNameAsc()
                        .first()
                        .map { it.toSongItem() }
                }
            }

            AutomotiveAutoPlaylist.PODCASTS -> {
                database
                    .dao()
                    .savedPodcastEpisodesByCreateDateAsc()
                    .first()
                    .map { it.toSongItem() }
            }
        }.let(::filterSongs)

    private fun isCachedAudioAvailable(entry: CachedAudioEntity): Boolean {
        val legacy = LegacyAudioFile.fromPath(context, entry.filePath)
        return if (legacy != null) {
            runCatching { LegacyAudioFile.read(legacy).verify() }.isSuccess
        } else {
            File(entry.filePath).let { it.exists() && it.length() > 0L }
        }
    }

    private suspend fun cachedSongs(kind: String): List<SongItem> {
        val cached =
            database
                .dao()
                .cachedAudioByKind(kind)
                .first()
                .filter(::isCachedAudioAvailable)
        if (cached.isEmpty()) return emptyList()
        val localSongs = database.dao().getSongsByIds(cached.map { it.songId }).associateBy { it.id }
        return cached.map { entry ->
            localSongs[entry.songId]?.toSongItem()
                ?: SongItem(
                    id = entry.songId,
                    title = entry.title,
                    thumbnail = entry.thumbnailUrl,
                    artists =
                        entry.artist
                            .takeIf { it.isNotBlank() }
                            ?.let { listOf(ArtistTiny(null, it)) }
                            .orEmpty(),
                    album = entry.album?.let { AlbumTiny(null, it) },
                )
        }
    }

    private suspend fun remotePlaylistChildren(
        playlistId: String,
        page: Int,
        pageSize: Int,
    ): List<MediaItem> {
        if (page < 0 || pageSize <= 0) return emptyList()
        val requiredCount = ((page.toLong() + 1L) * pageSize - 1).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
        val songs = filterSongs(playlistSongs(playlistId, requiredCount, refresh = page == 0))
        val parent = AutomotiveMediaIds.youtubePlaylist(playlistId)
        val cursor = remotePlaylists[playlistId.removePrefix("VL")]?.page
        remoteQueueParents[parent] = AutomotiveSongQueue(songs, 0, cursor)
        if (songs.isEmpty()) return emptyList()
        val offset = (page.toLong() * pageSize - 1).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
        val shuffle = if (page == 0) listOf(shuffleItem(parent)) else emptyList()
        return shuffle +
            songs.drop(offset).take(pageSize - shuffle.size).mapIndexed { index, track ->
                val mediaId = AutomotiveMediaIds.browseSong(parent, offset + index, track.id)
                song(track)
                    .buildUpon()
                    .setMediaId(mediaId)
                    .build()
                    .also { cacheMediaItem(it) }
            }
    }

    private suspend fun playlistSongs(
        playlistId: String,
        requiredCount: Int?,
        refresh: Boolean = false,
    ): List<SongItem> {
        val stored = database.dao().findPlaylistEntity(playlistId)
        return if (stored !=
            null
        ) {
            storedPlaylistSongs(stored.id, requiredCount, refresh)
        } else {
            loadRemotePlaylistSongs(playlistId, requiredCount, refresh)
        }
    }

    private suspend fun loadRemotePlaylistSongs(
        playlistId: String,
        requiredCount: Int?,
        refresh: Boolean = false,
    ): List<SongItem> {
        val key = playlistId.removePrefix("VL")
        val lock = remotePlaylistLocks.getOrPut(key) { Mutex() }
        return lock.withLock {
            val identity = currentHomeIdentity()
            val previous = remotePlaylists[key]?.takeIf { it.identity == identity }
            if (!isNetworkConnected()) return@withLock previous?.songs.orEmpty()
            val state = if (refresh || previous == null) RemotePlaylistState(identity) else previous
            remotePlaylists[key] = state
            var requests = 0
            while ((requiredCount == null || filterSongs(state.songs).size < requiredCount) && !state.complete &&
                requests < MAX_REMOTE_PLAYLIST_PAGES
            ) {
                val next =
                    state.page?.let { repository.continuePlaylistPage(it, applyContentFilters = false) }
                        ?: repository.getPlaylistPageData(playlistId, applyContentFilters = false)
                if (identity != currentHomeIdentity()) return@withLock emptyList()
                state.page = next
                requests += 1
            }
            state.songs.toList()
        }
    }

    private fun filterSongs(songs: List<SongItem>): List<SongItem> = BlockedContent.filterPlayableSongs(songs)

    private fun cacheMediaItem(item: MediaItem) =
        synchronized(mediaItems) {
            mediaItems.put(item.mediaId, item)
        }

    private fun cacheSongQueue(
        items: List<MediaItem>,
        parentId: String,
        liked: Boolean = false,
    ): List<MediaItem> {
        val songs = items.mapNotNull(::cachedOrTaggedSong)
        if (songs.isEmpty()) return items
        var index = 0
        return items.map { item ->
            val song = cachedOrTaggedSong(item) ?: return@map item
            val mediaId = AutomotiveMediaIds.browseSong(parentId, index, song.id)
            val context = AutomotiveSongQueue(songs, index++)
            item
                .buildUpon()
                .setMediaId(mediaId)
                .build()
                .also { cached ->
                    synchronized(mediaItems) {
                        cacheMediaItem(cached)
                        songQueuesByMediaId[mediaId] = context
                        if (!parentId.startsWith("auto:search:")) songQueueParents[mediaId] = parentId
                        if (liked) likedQueueContexts[mediaId] = context else likedQueueContexts.remove(mediaId)
                    }
                }
        }
    }

    private fun shuffleItem(parentId: String): MediaItem =
        MediaItem
            .Builder()
            .setMediaId(AutomotiveMediaIds.shuffle(parentId))
            .setMediaMetadata(
                MediaMetadata
                    .Builder()
                    .setTitle(context.getString(R.string.shuffle))
                    .setArtworkUri("android.resource://${context.packageName}/${R.drawable.shuffle}".toUri())
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .build(),
            ).build()

    private fun song(song: SongItem): MediaItem {
        val mediaId = AutomotiveMediaIds.song(song.id)
        return MediaItem
            .Builder()
            .setMediaId(mediaId)
            .setUri("metrolist://${song.id}")
            .setTag(song)
            .setCustomCacheKey(song.id)
            .setMediaMetadata(
                MediaMetadata
                    .Builder()
                    .setTitle(song.title)
                    .setDisplayTitle(song.title)
                    .setSubtitle(song.artists.joinToString { it.displayName })
                    .setArtist(song.artists.joinToString { it.displayName })
                    .setAlbumTitle(song.album?.name)
                    .setArtworkUri(mediaArtworkUri(context, song.thumbnail))
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .setSupportedCommands(listOf(MediaSessionConstants.ACTION_ADD_TO_QUEUE))
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .build(),
            ).build()
            .also { cacheMediaItem(it) }
    }

    private fun pinnedPlaylist(playlist: AutomotivePinnedPlaylist): MediaItem {
        val mediaId =
            when (playlist.source) {
                AutomotivePlaylistSource.LOCAL -> AutomotiveMediaIds.pinnedLocalPlaylist(playlist.id)
                AutomotivePlaylistSource.YOUTUBE -> AutomotiveMediaIds.pinnedYoutubePlaylist(playlist.id)
                AutomotivePlaylistSource.AUTO -> AutomotiveMediaIds.pinnedAutoPlaylist(playlist.id)
            }
        val subtitle =
            when (Settings.shared.androidAutoPinnedPlaylistPlaybackMode) {
                AutomotivePinnedPlaylistPlaybackMode.IN_ORDER -> context.getString(R.string.android_auto_play_in_order)
                AutomotivePinnedPlaylistPlaybackMode.SHUFFLE -> context.getString(R.string.shuffle)
            }
        return MediaItem
            .Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(
                MediaMetadata
                    .Builder()
                    .setTitle(playlist.title)
                    .setDisplayTitle(playlist.title)
                    .setSubtitle(subtitle)
                    .setArtworkUri(
                        mediaArtworkUri(
                            context,
                            libraryArtwork(
                                playlist.id,
                                playlist.thumbnail,
                                playlist.thumbnail.takeIf {
                                    playlist.source ==
                                        AutomotivePlaylistSource.LOCAL
                                },
                            ),
                        ),
                    ).setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setExtras(
                        Bundle().apply {
                            putInt(
                                MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM,
                                MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM,
                            )
                            putString(
                                MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE,
                                context.getString(R.string.android_auto_driving_playlists),
                            )
                        },
                    ).build(),
            ).build()
    }

    private fun folder(
        mediaId: String,
        title: String,
        mediaType: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
        artwork: String? = null,
        subtitle: String? = null,
        childPlayableStyle: Int? = null,
        childBrowsableStyle: Int? = null,
    ): MediaItem =
        MediaItem
            .Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(
                MediaMetadata
                    .Builder()
                    .setTitle(title)
                    .setDisplayTitle(title)
                    .setSubtitle(subtitle)
                    .setArtworkUri(
                        mediaArtworkUri(
                            context,
                            artwork ?: libraryArtwork(
                                when (mediaId) {
                                    AutomotiveMediaIds.DOWNLOADS -> AutomotiveAutoPlaylist.DOWNLOADED.id
                                    AutomotiveMediaIds.TOP -> AutomotiveAutoPlaylist.TOP.id
                                    else -> mediaId
                                },
                            ).takeUnless { mediaId == AutomotiveMediaIds.HISTORY },
                        ),
                    ).setMediaType(mediaType)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setExtras(
                        Bundle().apply {
                            childPlayableStyle?.let {
                                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, it)
                            }
                            childBrowsableStyle?.let {
                                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, it)
                            }
                        },
                    ).build(),
            ).build()
            .also { cacheMediaItem(it) }

    private companion object {
        const val SEARCH_LIMIT = 100
        const val MAX_CACHED_SEARCHES = 32
        const val SEARCH_CACHE_TTL_MS = 2 * 60 * 1000L
        const val MAX_REMOTE_PLAYLIST_PAGES = 100
        const val MAX_QUEUE_CONTEXT_SONGS = 2_000
        const val PINNED_PLAYLIST_INITIAL_SONGS = 50
    }
}

internal suspend fun addAutomotiveSongToPlaylist(
    context: Context,
    database: MusicDatabase,
    repository: YouTubeRepository,
    playlistId: String,
    song: SongItem?,
): SessionResult {
    if (song == null) return SessionResult(SessionError(SessionError.ERROR_BAD_VALUE, context.getString(R.string.no_song_selected)))
    return try {
        val playlist = database.dao().findPlaylistEntity(playlistId)
        if (playlistId.isBlank() || playlist == null || !playlist.isEditable) {
            return SessionResult(
                SessionError(SessionError.ERROR_BAD_VALUE, context.getString(R.string.android_auto_quick_add_playlist_not_set)),
            )
        }
        addSongToStoredPlaylist(database, repository, playlistId, song).getOrThrow()
        SessionResult(SessionResult.RESULT_SUCCESS)
    } catch (error: CancellationException) {
        throw error
    } catch (error: PlaylistSongAlreadyPresentException) {
        SessionResult(SessionError(SessionError.ERROR_BAD_VALUE, context.getString(R.string.song_already_in_playlist, song.title)))
    } catch (error: Exception) {
        Timber.e(error, "Automotive playlist addition failed")
        SessionResult(SessionError(SessionError.ERROR_IO, context.getString(R.string.playlist_update_failed)))
    }
}

internal class BluetoothA2dpMonitor(
    private val context: Context,
    private val onChange: () -> Unit,
) {
    private var registered = false
    private var address: String? = null
    private var playingState: Boolean? = null

    // A missing broadcast or address is unknown, even when permission was granted.
    val playing: Boolean? get() = playingState.takeIf { registered && hasPermission() }

    private val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) {
                if (!registered || intent.action != BluetoothA2dp.ACTION_PLAYING_STATE_CHANGED || !hasPermission()) return
                val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
                if (address == null || !address.equals(device.address, ignoreCase = true)) return
                playingState =
                    when (intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)) {
                        BluetoothA2dp.STATE_PLAYING -> true
                        BluetoothA2dp.STATE_NOT_PLAYING -> false
                        else -> return
                    }
                onChange()
            }
        }

    init {
        // AudioDeviceInfo exposes the routed address only on API 28+.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && hasPermission()) {
            try {
                ContextCompat.registerReceiver(
                    context,
                    receiver,
                    IntentFilter(BluetoothA2dp.ACTION_PLAYING_STATE_CHANGED),
                    ContextCompat.RECEIVER_EXPORTED,
                )
                registered = true
            } catch (_: SecurityException) {
                registered = false
            }
        }
    }

    fun setRoute(a2dpAddress: String?) {
        val next = a2dpAddress?.takeIf { it.isNotBlank() }
        if (address.equals(next, ignoreCase = true)) return
        address = next
        playingState = null
    }

    fun close() {
        if (registered) context.unregisterReceiver(receiver)
        registered = false
        playingState = null
    }

    private fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Manifest.permission.BLUETOOTH_CONNECT else Manifest.permission.BLUETOOTH,
        ) == PackageManager.PERMISSION_GRANTED
}

internal class CacheRetryPolicy(
    private val now: () -> Long,
) {
    private data class Failure(
        val attempts: Int,
        val retryAt: Long,
    )

    private val failures = linkedMapOf<String, Failure>()

    fun canAttempt(id: String): Boolean = failures[id]?.let { it.attempts < 3 && now() >= it.retryAt } ?: true

    fun failed(id: String) {
        failures[id] = Failure((failures[id]?.attempts ?: 0) + 1, now() + 60_000L)
        while (failures.size > 64) failures.remove(failures.keys.first())
    }

    fun succeeded(id: String) {
        failures.remove(id)
    }

    fun reset() = failures.clear()
}

internal class CurrentSessionArtwork(
    private val authority: String?,
    private var connected: Boolean,
) {
    var revision = 0L
        private set

    fun updateConnectivity(connected: Boolean) {
        if (connected && !this.connected) revision++
        this.connected = connected
    }

    fun uriForMetadata(uri: Uri): Uri =
        if (revision > 0 && authority != null && uri.scheme == ContentResolver.SCHEME_CONTENT && uri.authority == authority) {
            // Media3 caches a failed bitmap request until its URI changes.
            uri.buildUpon().appendQueryParameter("reconnect", revision.toString()).build()
        } else {
            uri
        }
}

internal fun playbackActiveForDeviceMute(
    isPlaying: Boolean,
    wantsPlayback: Boolean,
    playbackState: Int,
    hasSong: Boolean,
    isLocalPlayback: () -> Boolean,
): Boolean = isPlaying || (wantsPlayback && playbackState == Player.STATE_BUFFERING && hasSong && isLocalPlayback())

internal class DownloadQueuePersistence(
    scope: CoroutineScope,
    private val write: (List<DownloadRequest>) -> Unit,
) {
    private val pending = AtomicReference<List<DownloadRequest>?>(null)
    private val changes = Channel<Unit>(Channel.CONFLATED)
    private val writer = Mutex()

    init {
        scope.launch {
            for (change in changes) {
                delay(250)
                try {
                    flush()
                } catch (e: Exception) {
                    Timber.w(e, "Failed to persist download queue")
                    delay(1_000)
                    changes.trySend(Unit)
                }
            }
        }
    }

    fun submit(requests: List<DownloadRequest>) {
        pending.set(requests)
        check(changes.trySend(Unit).isSuccess)
    }

    suspend fun flush() {
        writer.withLock {
            val snapshot = pending.getAndSet(null) ?: return
            try {
                write(snapshot)
            } catch (e: Exception) {
                pending.compareAndSet(null, snapshot)
                throw e
            }
        }
    }
}

class DownloadService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val manager: SongDownloadManager by lazy { GlobalContext.get().get() }
    private val drainLock = Any()
    private var drainJob: Job? = null
    private var drainRequested = false
    private var latestStartId = 0
    private var foregroundStarted = false

    override fun onCreate() {
        super.onCreate()
        if (!(application as App).infrastructureReady) stopSelf()
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        if (!(application as App).infrastructureReady) return START_NOT_STICKY
        // Every startForegroundService() call needs its own startForeground(), even while already in the foreground.
        if (enterForeground()) drainQueue(startId)
        return START_NOT_STICKY
    }

    private fun enterForeground(): Boolean {
        try {
            ServiceCompat.startForeground(
                this,
                SongDownloadManager.NOTIFICATION_ID,
                manager.aggregateNotification(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
            )
            foregroundStarted = true
        } catch (e: RuntimeException) {
            Timber.tag(TAG).w(e, "foreground download quota is unavailable")
            if (!foregroundStarted) {
                manager.onServiceUnavailable()
                stopSelf()
            }
        }
        return foregroundStarted
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTimeout(
        startId: Int,
        fgsType: Int,
    ) {
        manager.onServiceUnavailable()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun drainQueue(startId: Int) {
        synchronized(drainLock) {
            latestStartId = startId
            if (drainJob?.isActive == true) {
                drainRequested = true
                return
            }
            drainRequested = false
            drainJob =
                serviceScope.launch {
                    (application as App).startup.await()
                    manager.resetInterruptedDownloads()
                    var completedStartId = 0
                    do {
                        while (isActive && manager.processNext()) {
                        }
                    } while (
                        synchronized(drainLock) {
                            if (drainRequested) {
                                drainRequested = false
                                true
                            } else {
                                drainJob = null
                                completedStartId = latestStartId
                                false
                            }
                        }
                    )
                    manager.flushQueue()
                    if (!manager.hasRunnableDownloads()) {
                        if (stopSelfResult(completedStartId)) {
                            ServiceCompat.stopForeground(this@DownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        }
                    }
                }
        }
    }

    companion object {
        private const val TAG = "DownloadService"

        fun start(context: Context): Boolean =
            try {
                ContextCompat.startForegroundService(context, Intent(context, DownloadService::class.java))
                true
            } catch (e: RuntimeException) {
                Timber.tag(TAG).w(e, "foreground download service start deferred")
                GlobalContext.get().get<SongDownloadManager>().onServiceUnavailable()
                false
            }

        fun stop(context: Context) {
            context.stopService(Intent(context, DownloadService::class.java))
        }
    }
}

internal class DownloadedArtwork(
    private val context: Context,
) {
    private val directory = File(context.filesDir, "downloaded-artwork")

    fun file(url: String): File {
        val stable = keyedFile(retainedArtworkUrl(url))
        retainedArtworkUrlCandidates(url).forEach { candidate ->
            val existing = keyedFile(candidate)
            if (existing.length() == 0L) return@forEach
            if (existing == stable) return stable
            // Promote a pre-stability file so later URL variants find it under the stable key.
            try {
                val temporary = File.createTempFile("artwork-promote-", ".tmp", directory)
                try {
                    existing.inputStream().use { input ->
                        temporary.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (temporary.renameTo(stable)) return stable
                } finally {
                    temporary.delete()
                }
            } catch (_: IOException) {
                Timber.w("Could not promote retained artwork; using the existing cover")
            }
            return existing
        }
        return stable
    }

    private fun keyedFile(url: String): File = File(directory, url.encodeUtf8().sha256().hex() + ".png")

    suspend fun exportArtwork(url: String?): AudioExportArtwork? =
        withContext(Dispatchers.IO) {
            if (url.isNullOrBlank()) return@withContext null
            retain(url)
            try {
                val source = file(url).takeIf { it.length() > 0 } ?: return@withContext null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(source.absolutePath, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
                AudioExportArtwork(source.readBytes(), bounds.outWidth, bounds.outHeight)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Timber.w(error, "Could not read download artwork for export")
                null
            }
        }

    suspend fun retain(url: String?) =
        withContext(Dispatchers.IO) {
            if (url.isNullOrBlank()) return@withContext
            val destination = file(url)
            if (destination.length() > 0) return@withContext
            try {
                val retained =
                    withTimeoutOrNull(30_000) {
                        val result =
                            context.imageLoader.execute(
                                ImageRequest
                                    .Builder(context)
                                    .data(url)
                                    .size(544)
                                    .memoryCachePolicy(CachePolicy.DISABLED)
                                    .build(),
                            )
                        val image = (result as? SuccessResult)?.image ?: return@withTimeoutOrNull false
                        check(directory.mkdirs() || directory.isDirectory) { "Could not create download artwork directory" }
                        val temporary = File.createTempFile("artwork-", ".tmp", directory)
                        try {
                            temporary.outputStream().use { output ->
                                check(image.toBitmap().compress(Bitmap.CompressFormat.PNG, 100, output)) {
                                    "Could not encode download artwork"
                                }
                            }
                            check(temporary.renameTo(destination)) { "Could not publish download artwork" }
                            true
                        } finally {
                            temporary.delete()
                        }
                    }
                if (retained != true) Timber.w("Download artwork is missing; retrying when connectivity returns")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Timber.w(error, "Could not retain download artwork")
            }
        }

    // Call while audio storage is locked so an in-flight download cannot lose its cover.
    fun prune(urls: List<String>) {
        val retained =
            urls.flatMapTo(mutableSetOf()) { url ->
                retainedArtworkUrlCandidates(url).map { keyedFile(it).name }
            }
        directory.listFiles()?.filter { it.name !in retained }?.forEach {
            if (!it.delete()) Timber.w("Could not delete unused download artwork")
        }
    }
}

/** Bypasses non-16-bit PCM to avoid failing playback on unsupported formats. */
@OptIn(UnstableApi::class)
internal class EqualizerAudioProcessor(
    private val configuration: () -> EqualizerConfiguration = { EqualizerProfiles.configuration },
) : BaseAudioProcessor() {
    constructor(outputBoostDb: () -> Float, activeProfile: () -> EqualizerProfile?) :
        this({ EqualizerConfiguration(activeProfile(), outputBoostDb().toDouble()) })

    private var equalizer: ParametricEqualizer? = null
    private var samples = ShortArray(0)

    @Volatile private var configuredFormat = AudioProcessor.AudioFormat.NOT_SET

    @Volatile private var gainReductionDb = 0f

    fun diagnosticDetails(): Map<String, String> =
        mapOf(
            "eqSampleRate" to configuredFormat.sampleRate.toString(),
            "eqChannels" to configuredFormat.channelCount.toString(),
            "eqEncoding" to configuredFormat.encoding.toString(),
            "eqGainReductionDb" to gainReductionDb.toString(),
        )

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        configuredFormat = inputAudioFormat
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET
        equalizer = ParametricEqualizer(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        val output = replaceOutputBuffer(size)
        val eq = equalizer
        val current = configuration()
        eq?.update(current.profile)
        val boostDb = current.preampDb.coerceIn(MIN_AUDIO_PREAMP_DB, MAX_AUDIO_BOOST_DB)
        val count = size / 2
        if (samples.size < count) samples = ShortArray(count)
        // Media3 PCM buffers use native byte order, which the short views inherit.
        inputBuffer.asShortBuffer().get(samples, 0, count)
        inputBuffer.position(inputBuffer.limit())
        if (eq != null) {
            eq.processPcm16(samples, count, boostDb)
        }
        gainReductionDb = eq?.gainReductionDb?.toFloat() ?: 0f
        AudioSpectrumMeter.accept(
            samples,
            count,
            inputAudioFormat.channelCount,
            inputAudioFormat.sampleRate,
            eq?.gainReductionDb?.toFloat() ?: 0f,
        )
        output.asShortBuffer().put(samples, 0, count)
        output.position(count * 2)
        output.flip()
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        equalizer?.reset()
    }

    override fun onReset() {
        equalizer = null
        configuredFormat = AudioProcessor.AudioFormat.NOT_SET
        gainReductionDb = 0f
    }
}

internal class MusicSleepTimerPlayer(
    private val player: AndroidPlaybackPlayer,
    private val pausePlayback: () -> Unit,
    private val hasRemotePlaybackRoute: () -> Boolean = { false },
    private val cancelCrossfade: () -> Unit,
) : SleepTimerPlayer {
    override val isAvailable: Boolean
        get() = player.currentSong.value != null || hasRemotePlaybackRoute()
    override val currentPositionMs: Long
        get() = player.currentPosition.value
    override val durationMs: Long
        get() = player.duration.value
    override val playbackProgress = combine(player.currentPosition, player.duration) { position, duration -> position to duration }
    override var pauseAtEndOfMediaItems: Boolean
        get() = false
        set(value) {}

    override fun pause() = pausePlayback()

    override fun cancelCrossfadeTransition() = cancelCrossfade()

    override fun setSleepTimerGain(gain: Float) = player.setSleepTimerGain(gain)
}

internal data class NextTrackPreloadTrigger(
    val currentPlaybackInstanceId: Long,
    val nextVideoId: String?,
    val shouldPreload: Boolean,
    val hasValidPreload: Boolean,
    val invalidationGeneration: Long,
)

internal fun nextTrackPreloadTriggers(
    playbackPosition: Flow<Long>,
    currentMediaItemIndex: Flow<Int>,
    songQueue: Flow<List<SongItem>>,
    repeatMode: Flow<Int>,
    invalidation: Flow<Long>,
    currentPlaybackInstanceId: () -> Long,
    hasMore: () -> Boolean,
    stopAfterCurrentSong: () -> Boolean,
    isPreloadedTargetActive: (Long, String?) -> Boolean,
): Flow<NextTrackPreloadTrigger> =
    combine(
        playbackPosition,
        currentMediaItemIndex,
        songQueue,
        repeatMode,
        invalidation,
    ) { position, currentIndex, songs, mode, generation ->
        val instanceId = currentPlaybackInstanceId()
        val nextVideoId = nextQueuedIndex(songs.size, currentIndex, mode, hasMore())?.let { songs[it].id }
        NextTrackPreloadTrigger(
            currentPlaybackInstanceId = instanceId,
            nextVideoId = nextVideoId,
            shouldPreload = shouldPreloadNextTrack(position, nextVideoId, mode, stopAfterCurrentSong()),
            hasValidPreload = isPreloadedTargetActive(instanceId, nextVideoId),
            invalidationGeneration = generation,
        )
    }.distinctUntilChanged()

@OptIn(UnstableApi::class)
internal class NormalizationAudioProcessor(
    private val gain: (PlaybackResource?) -> Float,
) : BaseAudioProcessor() {
    var resource: PlaybackResource? = null
        @Synchronized set(value) {
            if (field === value) return
            field = value
            refreshGain()
        }

    @Volatile
    var normalizationGain: Float = 1f
        private set

    private var streamResource: PlaybackResource? = null

    @Volatile private var streamGain = 1f

    @Synchronized
    fun refreshGain() {
        normalizationGain = gain(resource)
        streamGain = if (streamResource == null || streamResource === resource) normalizationGain else gain(streamResource)
    }

    @Synchronized
    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        // The next item's PCM can reach the sink before the playlist transition reaches the app.
        val nextStreamResource =
            streamMetadata.periodUid?.takeUnless { streamMetadata.timeline.isEmpty }?.let { uid ->
                val windowIndex = streamMetadata.timeline.getPeriodByUid(uid, Timeline.Period()).windowIndex
                streamMetadata.timeline
                    .getWindow(windowIndex, Timeline.Window())
                    .mediaItem.localConfiguration
                    ?.tag as? PlaybackResource
            }
        if (streamResource !== nextStreamResource) {
            streamResource = nextStreamResource
            refreshGain()
        }
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        // Bypass non-PCM16 output instead of failing sink configuration.
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) return AudioProcessor.AudioFormat.NOT_SET
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        // An empty replaceOutputBuffer() can return the shared EMPTY_BUFFER that is also our input.
        if (!inputBuffer.hasRemaining()) return
        val output = replaceOutputBuffer(inputBuffer.remaining())
        val gain = streamGain
        if (gain == 1f) {
            output.put(inputBuffer)
        } else {
            while (inputBuffer.hasRemaining()) {
                val sample = inputBuffer.short
                output.putShort(if (gain < 1f) (sample * gain).toInt().toShort() else normalizationBoostPcm16(sample, gain))
            }
        }
        output.flip()
    }
}

internal class PendingPlaybackCommands {
    private val commands = ArrayDeque<() -> Unit>()
    var ready = false
        private set

    fun defer(command: () -> Unit): Boolean {
        if (ready) return false
        commands.addLast(command)
        return true
    }

    fun connected() {
        ready = true
        while (ready && commands.isNotEmpty()) commands.removeFirst().invoke()
    }

    fun disconnected() {
        ready = false
    }

    fun clear() = commands.clear()
}

/** The saved position belongs to one queue occurrence, not every copy of the same song. */
internal class PendingQueueRestorePosition {
    private var entryKey: Long? = null
    private var positionMs: Long? = null

    fun restore(
        selectedEntryKey: Long?,
        savedPositionMs: Long,
    ) {
        entryKey = selectedEntryKey
        positionMs = savedPositionMs.takeIf { it > 0L }
    }

    fun update(
        selectedEntryKey: Long?,
        requestedPositionMs: Long,
    ) {
        if (entryKey != null && selectedEntryKey == entryKey) positionMs = requestedPositionMs.coerceAtLeast(0L)
    }

    fun take(
        selectedEntryKey: Long?,
        requestedPositionMs: Long,
    ): Long {
        val saved = positionMs?.takeIf { entryKey != null && selectedEntryKey == entryKey }
        clear()
        return (saved ?: requestedPositionMs).coerceAtLeast(0L)
    }

    fun clear() {
        entryKey = null
        positionMs = null
    }
}

internal fun playbackAudioQuality(): AudioQuality =
    try {
        AudioQuality.valueOf(Settings.shared.audioQuality)
    } catch (_: IllegalArgumentException) {
        AudioQuality.AUTO
    }

internal suspend fun writePendingPlaybackCheckpoints(
    requests: ReceiveChannel<PlaybackPersistenceWriter.Request>,
    write: (PlaybackPersistenceWriter.Request) -> Unit,
    onFailure: (Exception) -> Unit,
) {
    requests.receiveAsFlow().collectLatest { request ->
        repeat(2) { attempt ->
            try {
                write(request)
                return@collectLatest
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                onFailure(error)
                // A paused position may not emit another checkpoint. A newer request cancels this delay.
                if (attempt == 0) delay(1_000L)
            }
        }
    }
}

internal fun shouldPersistPlaybackState(
    previous: PersistPlayerState?,
    current: PersistPlayerState?,
): Boolean {
    // An empty live queue is not a clear: it may be a transient state during restoration or teardown.
    if (current == null) return false
    if (previous == null) return true
    return (!current.playWhenReady && current.currentPosition != previous.currentPosition) ||
        abs(current.currentPosition - previous.currentPosition) >= 5_000 ||
        current.copy(currentPosition = previous.currentPosition) != previous
}

internal data class PlaybackCheckpointDecision(
    val request: PlaybackPersistenceWriter.Request?,
    val state: PersistPlayerState?,
)

internal fun decidePlaybackCheckpoint(
    writer: PlaybackPersistenceWriter,
    lifecycle: PlaybackPersistenceLifecycle,
    persistentQueue: Boolean,
    previous: PersistPlayerState?,
    state: () -> PersistPlayerState?,
): PlaybackCheckpointDecision {
    if (!lifecycle.canSave(persistentQueue)) return PlaybackCheckpointDecision(null, previous)
    if (!persistentQueue) return PlaybackCheckpointDecision(writer.requestClear(), null)
    val next = state() ?: return PlaybackCheckpointDecision(null, previous)
    if (!shouldPersistPlaybackState(previous, next)) return PlaybackCheckpointDecision(null, previous)
    return PlaybackCheckpointDecision(writer.request(next), next)
}

internal class PlaybackPersistenceLifecycle {
    var restoring = true
        private set

    suspend fun restore(restoreState: suspend () -> Unit) {
        restoreState()
        restoring = false
    }

    fun canSave(persistentQueue: Boolean): Boolean = !restoring || !persistentQueue
}

internal suspend fun awaitFinalPlaybackCheckpoints(vararg checkpoints: Job?) {
    withTimeoutOrNull(3_000L) { checkpoints.filterNotNull().joinAll() }
}

internal fun shouldSamplePlaybackProgress(
    isPlaying: Boolean,
    wantsPlayback: Boolean,
    playbackState: Int,
): Boolean = isPlaying || (wantsPlayback && playbackState == Player.STATE_BUFFERING)

internal suspend inline fun runCrossfadeFrames(
    playbackActive: Flow<Boolean>,
    frame: () -> Boolean,
) {
    val active = MutableStateFlow(false)
    val observer = CoroutineScope(currentCoroutineContext()).launch { playbackActive.collect { active.value = it } }
    try {
        while (currentCoroutineContext().isActive) {
            active.first { it }
            if (!frame()) return
            delay(CROSSFADE_UPDATE_INTERVAL_MS)
        }
    } finally {
        observer.cancel()
    }
}

internal fun shouldMonitorPlaybackProgress(
    playWhenReady: Boolean,
    suppressionReason: Int,
    playbackState: Int,
    transitionPending: Boolean,
    offloadRequested: Boolean,
): Boolean =
    playWhenReady && suppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE && !transitionPending &&
        (playbackState == Player.STATE_READY || (offloadRequested && playbackState == Player.STATE_BUFFERING))

internal fun playbackProgressPositionMs(
    isLive: Boolean,
    renderedPositionMs: Long,
    reportedPositionMs: Long,
): Long = if (isLive) renderedPositionMs.coerceAtLeast(0L) else reportedPositionMs.coerceAtLeast(0L)

internal class OffloadSleepStallTracker(
    private val timeoutMs: Long = 2_000L,
) {
    private var sleepingForOffload = false
    private var wasExpectingProgress = true
    private var lastProgressAtMs = 0L
    private var lastOutputPosition: Long? = null

    fun onSleepingForOffload(
        nowMs: Long,
        outputPosition: Long?,
    ) {
        if (sleepingForOffload) return
        sleepingForOffload = true
        lastProgressAtMs = nowMs
        lastOutputPosition = outputPosition
    }

    fun shouldDisableOffload(
        outputPosition: Long?,
        expectProgress: Boolean,
        nowMs: Long,
    ): Boolean {
        if (!sleepingForOffload) return false
        if (!expectProgress) {
            wasExpectingProgress = false
            lastProgressAtMs = nowMs
            return false
        }
        if (!wasExpectingProgress) {
            wasExpectingProgress = true
            lastProgressAtMs = nowMs
        }
        if (outputPosition == null || outputPosition != lastOutputPosition) {
            lastOutputPosition = outputPosition
            if (outputPosition != null) lastProgressAtMs = nowMs
            return false
        }
        if (nowMs - lastProgressAtMs < timeoutMs) return false
        reset()
        return true
    }

    fun reset() {
        sleepingForOffload = false
        wasExpectingProgress = true
        lastProgressAtMs = 0L
        lastOutputPosition = null
    }
}

internal fun playbackPollIntervalMs(
    fineProgressActive: Boolean,
    positionMs: Long,
    durationMs: Long,
    playbackSpeed: Float,
    crossfadeEnabled: Boolean,
    crossfadeDurationMs: Long,
): Long {
    if (fineProgressActive) return 100L
    if (!crossfadeEnabled || durationMs <= 0L) return 1_000L
    val untilCrossfadeMs = durationMs - positionMs - crossfadeDurationMs
    return if (untilCrossfadeMs <= 1_100L * playbackSpeed.coerceAtLeast(1f)) 100L else 1_000L
}

internal fun playbackDurationMs(
    backendDurationMs: Long,
    selectedSong: SongItem?,
    playbackPrepared: Boolean,
    isLive: Boolean = selectedSong?.isLive == true,
): Long =
    if (isLive) {
        0L
    } else {
        backendDurationMs.takeIf { playbackPrepared && it >= 0L }
            ?: selectedSong?.duration?.times(1_000L)?.coerceAtLeast(0L)
            ?: 0L
    }

internal fun roomNeedsPlaybackService(
    inRoom: Boolean,
    requestPending: Boolean,
    connection: ListenTogetherConnectionState,
): Boolean =
    inRoom || requestPending || connection == ListenTogetherConnectionState.CONNECTING ||
        connection == ListenTogetherConnectionState.RECONNECTING

internal fun shouldKeepPlaybackServiceInForeground(
    roomForegroundRequired: Boolean,
    startInForegroundRequired: Boolean,
): Boolean = roomForegroundRequired || startInForegroundRequired

internal enum class RoomForegroundAction { NONE, PROMOTE, RELEASE_AND_REFRESH, REFRESH }

/**
 * Tracks the foreground claim a Listen Together room holds outside Media3. Media3 cannot demote
 * a startForeground it never issued, so a direct promotion is released before Media3 refreshes
 * its notification when the room demand ends.
 */
internal class RoomForegroundOwner {
    private var demandActive = false
    private var directPromotionHeld = false

    fun onDemandChanged(required: Boolean): RoomForegroundAction {
        if (required == demandActive) return RoomForegroundAction.NONE
        demandActive = required
        if (required) return RoomForegroundAction.PROMOTE
        if (directPromotionHeld) {
            directPromotionHeld = false
            return RoomForegroundAction.RELEASE_AND_REFRESH
        }
        return RoomForegroundAction.REFRESH
    }

    fun onDirectPromotionStarted() {
        directPromotionHeld = true
    }

    fun onPromotionDenied() {
        directPromotionHeld = false
    }
}

internal suspend fun observePlaybackServiceLifetime(
    taskRemoved: Flow<Boolean>,
    playbackRequired: Flow<Boolean>,
    stopOnTaskClear: Flow<Boolean>,
    stop: suspend () -> Unit,
) {
    combine(taskRemoved, playbackRequired, stopOnTaskClear) { removed, required, stopOnClear ->
        (removed && (stopOnClear || !required)) to stopOnClear
    }.distinctUntilChanged().collectLatest { (shouldStop, stopOnClear) ->
        if (shouldStop) {
            // Allow focus recovery or a notification command to resume before releasing the player.
            if (!stopOnClear) delay(60_000)
            stop()
        }
    }
}

internal const val PLAYBACK_NOTIFICATION_CHANNEL_ID = "playback"

// Dismissing the paused notification sends a background stop; promoting it would post the notification again.
internal fun requiresPlaybackForegroundStart(intent: Intent?): Boolean =
    intent != null &&
        (intent.action == Intent.ACTION_MEDIA_BUTTON || intent.action == null) &&
        !intent.getBooleanExtra(MediaNotification.NOTIFICATION_DISMISSED_EVENT_KEY, false)

internal fun shouldReconcilePlaybackServiceStart(
    intent: Intent?,
    player: Player?,
): Boolean =
    player?.currentMediaItem == null || player.playbackState == Player.STATE_IDLE ||
        (intent?.action == Intent.ACTION_MEDIA_BUTTON && !player.playWhenReady)

internal fun isForegroundStartDenied(error: RuntimeException): Boolean =
    error is SecurityException ||
        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && error is ForegroundServiceStartNotAllowedException)

internal fun Service.promotePlaybackServiceStart(notification: MediaNotification?) {
    val startupNotification =
        notification ?: MediaNotification(
            DefaultMediaNotificationProvider.DEFAULT_NOTIFICATION_ID,
            NotificationCompat
                .Builder(this, PLAYBACK_NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.app_name))
                .setContentIntent(
                    PendingIntent.getActivity(
                        this,
                        0,
                        Intent(this, MainActivity::class.java)
                            .setAction(MusicService.ACTION_OPEN_PLAYER)
                            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                    ),
                ).setCategory(NotificationCompat.CATEGORY_TRANSPORT)
                .setOngoing(true)
                .setSilent(true)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .build(),
        )
    ServiceCompat.startForeground(
        this,
        startupNotification.notificationId,
        startupNotification.notification,
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0,
    )
}

object PlaybackSnackbarEvents {
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val messages = _messages.asSharedFlow()

    fun emit(message: String) {
        _messages.tryEmit(message)
    }
}

val LocalPlayerConnection = staticCompositionLocalOf<PlayerConnection?> { null }

data class ListenTogetherPlaybackRequest(
    val song: SongItem,
    val queue: List<SongItem> = emptyList(),
    val startIndex: Int = 0,
    val queueTitle: String? = null,
    val shuffleModeEnabled: Boolean? = null,
)

internal fun canSkipToNext(
    isServiceConnected: Boolean,
    isDeviceConnectActive: Boolean,
    queue: MusicQueueSnapshot,
    repeatMode: Int,
    isPlaybackLocked: Boolean,
    hasPlaylistContinuation: Boolean = false,
): Boolean =
    (isServiceConnected || isDeviceConnectActive) && !isPlaybackLocked &&
        queue.currentIndex in queue.displayedItems.indices &&
        (queue.currentIndex < queue.displayedItems.lastIndex || repeatMode == Player.REPEAT_MODE_ALL || hasPlaylistContinuation)

internal fun canSkipToPrevious(
    isServiceConnected: Boolean,
    isDeviceConnectActive: Boolean,
    queue: MusicQueueSnapshot,
    repeatMode: Int,
    isPlaybackLocked: Boolean,
    isLive: Boolean,
): Boolean {
    if ((!isServiceConnected && !isDeviceConnectActive) || isPlaybackLocked) return false
    if (isLive) {
        return queue.currentIndex in queue.displayedItems.indices &&
            (queue.currentIndex > 0 || (repeatMode == Player.REPEAT_MODE_ALL && queue.displayedItems.size > 1))
    }
    return true
}

internal fun preparePlayerDismissal(
    currentRequestId: () -> Long?,
    stop: () -> Unit,
): () -> Unit {
    val expectedRequestId = currentRequestId()
    return {
        if (expectedRequestId != null && expectedRequestId == currentRequestId()) stop()
    }
}

internal fun queueSelectionTargetIndex(
    index: Int,
    currentIndex: Int,
    isSuggested: Boolean,
): Int = if (isSuggested && index > currentIndex) currentIndex + 1 else index

internal fun queueEntryIndex(
    state: MusicQueueState,
    entryKey: Long,
): Int? = state.entries.indexOfFirst { it.key == entryKey }.takeIf { it >= 0 }

internal fun queueEntryIndices(
    state: MusicQueueState,
    entryKeys: Set<Long>,
): Set<Int>? {
    val indices =
        buildSet {
            state.entries.forEachIndexed { index, entry ->
                if (entry.key in entryKeys) add(index)
            }
        }
    return indices.takeIf { it.size == entryKeys.size }
}

internal data class QueueUndo(
    val removals: List<QueueRemoval>,
    val before: MusicQueueSnapshot,
    val after: MusicQueueSnapshot,
    val sessionId: String?,
    val queueRevision: Long?,
) {
    fun isCurrent(
        queue: MusicQueueSnapshot,
        sessionId: String?,
        queueRevision: Long?,
    ): Boolean =
        this.sessionId == sessionId && after.currentIndex == queue.currentIndex &&
            if (sessionId == null) after == queue else this.queueRevision == queueRevision

    fun originalRemovalIndices(): Set<Int> {
        val remaining = before.displayedItems.indices.toMutableList()
        return buildSet {
            removals.forEach { removal ->
                removal.items.sortedByDescending { it.index }.forEach { add(remaining.removeAt(it.index)) }
            }
        }
    }

    fun append(
        removal: QueueRemoval,
        before: MusicQueueSnapshot,
        after: MusicQueueSnapshot,
        sessionId: String?,
        currentRevision: Long?,
        resultingRevision: Long? = currentRevision,
    ): QueueUndo =
        if (isCurrent(before, sessionId, currentRevision)) {
            copy(removals = removals + removal, after = after, queueRevision = resultingRevision)
        } else {
            QueueUndo(listOf(removal), before, after, sessionId, resultingRevision)
        }
}

class PlayerConnection(
    private val context: Context,
    private val scope: CoroutineScope,
) : PlayerSession {
    internal fun playFromSearch(request: VoiceSearchRequest) {
        Settings.shared.pendingContinuePlayback = false
        if (deferUntilConnected { playFromSearch(request) }) return
        cancelPlaylistRequest()
        musicService?.playFromSearch(request)
    }

    private var musicService: MusicService? = null
    val playbackCommandGeneration: Long get() = musicService?.playbackCommandGeneration ?: 0L

    @OptIn(ExperimentalCoroutinesApi::class)
    val playbackCommands: Flow<Long> get() = _isConnected.flatMapLatest { musicService?.playbackCommands ?: flowOf(0L) }

    private var queueUndo: QueueUndo? = null
    private var playlistRequestGeneration = 0L
    private var playlistRequestJob: Job? = null

    private fun cancelPlaylistRequest() {
        playlistRequestGeneration++
        playlistRequestJob?.cancel()
        playlistRequestJob = null
    }

    private val readinessListener =
        object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                updatePlaybackState(playbackState)
            }

            override fun onEvents(
                player: Player,
                events: Player.Events,
            ) {
                updatePlaybackState(player.playbackState)
            }
        }

    private fun updatePlaybackState(state: Int) {
        _playbackState.value =
            when (state) {
                Player.STATE_READY -> PlaybackState.READY
                Player.STATE_BUFFERING -> PlaybackState.BUFFERING
                Player.STATE_ENDED -> PlaybackState.ENDED
                else -> PlaybackState.IDLE
            }
    }

    private val _isConnected = MutableStateFlow(false)
    override val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val playlistPageState: Flow<PlaylistPage?> =
        _isConnected.flatMapLatest { connected ->
            if (connected) musicService?.playlistPageState ?: flowOf(null) else flowOf(null)
        }

    private val _currentSong = MutableStateFlow<SongItem?>(null)
    override val currentSong: StateFlow<SongItem?> = _currentSong.asStateFlow()
    private val listenTogetherPlaybackRequestsState =
        MutableSharedFlow<ListenTogetherPlaybackRequest>(extraBufferCapacity = 1)
    val listenTogetherPlaybackRequests: SharedFlow<ListenTogetherPlaybackRequest> = listenTogetherPlaybackRequestsState

    private val _isPlaying = MutableStateFlow(false)
    override val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()
    private val wantsPlaybackMutableState = MutableStateFlow(false)
    override val wantsPlaybackState: StateFlow<Boolean> = wantsPlaybackMutableState.asStateFlow()

    private val _volume = MutableStateFlow(1f)
    override val volume: StateFlow<Float> = _volume.asStateFlow()

    private val _playbackSpeedFlow = MutableStateFlow(1f)
    override val playbackSpeedFlow: StateFlow<Float> = _playbackSpeedFlow.asStateFlow()
    private val _playbackPitchFlow = MutableStateFlow(1f)
    val playbackPitchFlow: StateFlow<Float> = _playbackPitchFlow.asStateFlow()

    private val _currentPosition = MutableStateFlow(0L)
    override val currentPosition: StateFlow<Long> = _currentPosition.asStateFlow()

    private val _bufferedPosition = MutableStateFlow(0L)
    override val bufferedPosition: StateFlow<Long> = _bufferedPosition.asStateFlow()

    // Kept with the resource it describes, so a new track never shows the stored share of the previous one.
    private var storedSong: Pair<PlaybackResource, Float>? = null

    private val _duration = MutableStateFlow(0L)
    override val duration: StateFlow<Long> = _duration.asStateFlow()

    private val _shuffleModeEnabled = MutableStateFlow(false)
    override val shuffleModeEnabled: StateFlow<Boolean> = _shuffleModeEnabled.asStateFlow()

    private val _repeatMode = MutableStateFlow(0)
    override val repeatMode: StateFlow<Int> = _repeatMode.asStateFlow()

    private val _progress = MutableStateFlow(0f)
    override val progress: StateFlow<Float> = _progress.asStateFlow()

    private val _bufferedProgress = MutableStateFlow(0f)
    override val bufferedProgress: StateFlow<Float> = _bufferedProgress.asStateFlow()

    private val _queueSongs = MutableStateFlow<List<SongItem>>(emptyList())
    override val queueSongs: StateFlow<List<SongItem>> = _queueSongs.asStateFlow()
    private val _queueSnapshot = MutableStateFlow(MusicQueueSnapshot())
    val queueSnapshot: StateFlow<MusicQueueSnapshot> = _queueSnapshot.asStateFlow()
    private val _queueState = MutableStateFlow(MusicQueueState())
    override val queueState: StateFlow<MusicQueueState> =
        combine(_queueState, playlistPageState) { queue, page ->
            queue.copy(hasQueueContinuation = page?.hasMore == true)
        }.stateIn(scope, SharingStarted.Eagerly, _queueState.value)

    private val _currentMediaItemIndex = MutableStateFlow(-1)
    override val currentMediaItemIndex: StateFlow<Int> = _currentMediaItemIndex.asStateFlow()

    private val _isQueueLoading = MutableStateFlow(false)
    override val isQueueLoading: StateFlow<Boolean> = _isQueueLoading.asStateFlow()

    private val _isReconnecting = MutableStateFlow(false)
    override val isReconnecting: StateFlow<Boolean> = _isReconnecting.asStateFlow()
    private val _isPlaybackLoading = MutableStateFlow(false)
    override val isPlaybackLoading: StateFlow<Boolean> = _isPlaybackLoading.asStateFlow()

    private val _queueTitle = MutableStateFlow<String?>(null)
    override val queueTitle: StateFlow<String?> = _queueTitle.asStateFlow()

    private val _queueChips = MutableStateFlow<List<RadioQueueChip>>(emptyList())
    override val queueChips: StateFlow<List<RadioQueueChip>> = _queueChips.asStateFlow()

    private val _isVideoModeActive = MutableStateFlow(false)
    override val isVideoModeActive: StateFlow<Boolean> = _isVideoModeActive.asStateFlow()

    private val _isVideoModeResolving = MutableStateFlow(false)
    override val isVideoModeResolving: StateFlow<Boolean> = _isVideoModeResolving.asStateFlow()

    private val _currentPlaybackResource = MutableStateFlow<PlaybackResource?>(null)
    override val currentPlaybackResource: StateFlow<PlaybackResource?> = _currentPlaybackResource.asStateFlow()
    override val videoPlaybackResource: StateFlow<PlaybackResource?> = currentPlaybackResource

    private val _loadError = MutableStateFlow<String?>(null)
    val loadError: StateFlow<String?> = _loadError.asStateFlow()

    private val crossfadeStateValue = MutableStateFlow<AndroidCrossfadeState?>(null)
    internal val crossfadeState: StateFlow<AndroidCrossfadeState?> = crossfadeStateValue.asStateFlow()

    private val _isVideoViewerVisible = MutableStateFlow(Settings.shared.videoViewerVisible)
    override val isVideoViewerVisible: StateFlow<Boolean> = _isVideoViewerVisible.asStateFlow()

    private val _sleepTimerState = MutableStateFlow(SleepTimerState())
    override val sleepTimerState: StateFlow<SleepTimerState> = _sleepTimerState.asStateFlow()

    private val _castDevices = MutableStateFlow<List<CastDevice>>(emptyList())
    override val castDevices: StateFlow<List<CastDevice>> = _castDevices.asStateFlow()

    private val _castState = MutableStateFlow(CastState())
    override val castState: StateFlow<CastState> = _castState.asStateFlow()

    val videoPlayer: Player?
        get() = musicService?.media3Player

    val audioSessionId: Int
        get() = musicService?.player?.getAudioSessionId() ?: 0

    val canSkipPrevious: StateFlow<Boolean> =
        combine(
            combine(
                _isConnected,
                AndroidDeviceConnect.manager.remote.state,
                _queueSnapshot,
            ) { isConnected, deviceConnectState, queue ->
                Triple(isConnected, deviceConnectState, queue)
            },
            _repeatMode,
            AndroidListenTogetherManager.isGuestPlaybackLockedFlow,
            _currentSong,
        ) { (isConnected, deviceConnectState, queue), repeatMode, isPlaybackLocked, song ->
            canSkipToPrevious(
                isConnected || queue.displayedItems.isNotEmpty(),
                deviceConnectState.sessionId != null,
                queue,
                repeatMode,
                isPlaybackLocked,
                song?.isLive == true || _currentPlaybackResource.value?.isLive == true,
            )
        }.stateIn(scope, SharingStarted.Eagerly, true)
    override val canSkipNext: StateFlow<Boolean> =
        combine(
            combine(
                _isConnected,
                AndroidDeviceConnect.manager.remote.state,
                _queueSnapshot,
            ) { isConnected, deviceConnectState, queue -> Triple(isConnected, deviceConnectState, queue) },
            _repeatMode,
            AndroidListenTogetherManager.isGuestPlaybackLockedFlow,
            playlistPageState,
        ) { (isConnected, deviceConnectState, queue), repeatMode, isPlaybackLocked, playlistPage ->
            canSkipToNext(
                isConnected || queue.displayedItems.isNotEmpty(),
                deviceConnectState.sessionId != null,
                queue,
                repeatMode,
                isPlaybackLocked,
                hasPlaylistContinuation = playlistPage?.hasMore == true,
            )
        }.stateIn(scope, SharingStarted.Eagerly, false)

    enum class PlaybackState {
        IDLE,
        BUFFERING,
        READY,
        ENDED,
    }

    private val _playbackState = MutableStateFlow(PlaybackState.IDLE)
    val playbackState: StateFlow<PlaybackState> = _playbackState.asStateFlow()

    private val pendingCommands = PendingPlaybackCommands()
    private var bindingRequested = false
    private var connectionJob: Job? = null
    private var previewJob: Job? = null
    private var previewWriterRevision: Long? = null
    private var previewStateRevision: String? = null
    private var pendingDismissContinuePlayback = false
    private var observationScope: CoroutineScope? = null

    private fun deferUntilConnected(command: () -> Unit): Boolean {
        if (!pendingCommands.defer(command)) return false
        ensureConnected()
        return true
    }

    suspend fun awaitConnected() {
        ensureConnected()
        withTimeout(5_000L) { isConnected.first { it } }
    }

    fun ensureConnected() {
        if (bindingRequested) return
        bindingRequested = true
        previewJob?.cancel()
        try {
            val intent = Intent(context, MusicService::class.java).putExtra("internal_bind", true)
            if (!context.bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)) bindingFailed()
        } catch (error: RuntimeException) {
            Timber.w(error, "Could not bind playback service")
            bindingFailed()
        }
    }

    private fun bindingFailed() {
        bindingRequested = false
        pendingCommands.clear()
        scope.launch { _loadError.value = getString(Res.string.error_unknown) }
    }

    private fun disconnect() {
        connectionJob?.cancel()
        observationScope?.cancel()
        observationScope = null
        musicService?.player?.removePlayerListener(readinessListener)
        musicService = null
        pendingCommands.disconnected()
        crossfadeStateValue.value = null
        updatePlaybackState(Player.STATE_IDLE)
        _isConnected.value = false
        _isPlaying.value = false
        wantsPlaybackMutableState.value = false
    }

    private val serviceConnection =
        object : ServiceConnection {
            override fun onServiceConnected(
                name: ComponentName?,
                service: IBinder?,
            ) {
                val binder = service as MusicService.MusicBinder
                val s = binder.getService()
                connectionJob?.cancel()
                connectionJob =
                    scope.launch {
                        s.awaitPlaybackRestore()
                        observationScope?.cancel()
                        musicService?.player?.removePlayerListener(readinessListener)
                        musicService = s
                        observationScope = CoroutineScope(scope.coroutineContext + Job(scope.coroutineContext[Job]))
                        observeService(s)
                        _isConnected.value = true
                        pendingCommands.connected()
                    }
            }

            override fun onServiceDisconnected(name: ComponentName?) = disconnect()

            override fun onBindingDied(name: ComponentName?) {
                disconnect()
                context.unbindService(this)
                bindingRequested = false
                ensureConnected()
            }

            override fun onNullBinding(name: ComponentName?) {
                context.unbindService(this)
                bindingFailed()
            }
        }

    init {
        scope.launch {
            AndroidDeviceConnect.manager.state.collect { state ->
                if (state.peers.any { it.state == DeviceConnectManager.PeerState.CONNECTED }) ensureConnected()
            }
        }
        scope.launch {
            MusicService.running.dropWhile { !it }.collect { running ->
                if (running) {
                    ensureConnected()
                } else if (bindingRequested) {
                    context.unbindService(serviceConnection)
                    bindingRequested = false
                    disconnect()
                }
            }
        }
        if (!MusicService.running.value) {
            Settings.shared.pendingContinuePlayback = false
        }
        refreshPersistedPreview()
    }

    fun refreshPersistedPreview() {
        if (bindingRequested || musicService != null || MusicService.running.value) return
        if (!Settings.shared.persistentQueue) {
            Settings.shared.pendingContinuePlayback = false
            return
        }
        if (previewJob?.isActive == true) return
        val writerRevision = MusicService.playbackPersistenceRevision()
        previewJob =
            scope.launch {
                val restored =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            val raw = Settings.shared.persistentPlaybackState
                            if (raw.isBlank()) return@runCatching null
                            decodePersistPlayerState(raw, Settings.shared.persistentPlaybackPosition)
                                .restoredPlaybackState(Settings.shared.rememberShuffleAndRepeat, BlockedContent.snapshot()::isBlocked)
                        }.onFailure { Timber.w(it, "Could not restore playback preview") }.getOrNull()
                    } ?: return@launch
                if (bindingRequested || musicService != null || MusicService.running.value) return@launch
                val (state, snapshot) = restored
                previewWriterRevision = writerRevision
                previewStateRevision = state.revision
                _queueSnapshot.value = snapshot
                _queueSongs.value = snapshot.displayedItems
                _currentMediaItemIndex.value = snapshot.currentIndex
                val song = snapshot.displayedItems.getOrNull(snapshot.currentIndex)
                _queueTitle.value = state.queueTitle
                _currentPosition.value = state.currentPosition
                _duration.value = (song?.duration ?: 0) * 1000L
                _shuffleModeEnabled.value = snapshot.isShuffled
                _repeatMode.value = if (Settings.shared.rememberShuffleAndRepeat) state.repeatMode else Player.REPEAT_MODE_OFF
                _volume.value = state.volume
                val resumeMode = Settings.shared.resumeOnOpenMode
                Settings.shared.pendingContinuePlayback =
                    resumeMode != ResumeOnOpenMode.NOTHING && state.playWhenReady && song != null
                if (resumeMode == ResumeOnOpenMode.NOTHING && state.playWhenReady) {
                    consumePersistedPlayWhenReady(writerRevision, state.revision)
                }
                updateProgress()
                _currentSong.value = song
            }
    }

    fun clearPendingContinuePlayback(consumePersistedState: Boolean = true) {
        Settings.shared.pendingContinuePlayback = false
        if (!consumePersistedState) {
            pendingDismissContinuePlayback = false
            return
        }
        val service = musicService
        if (service != null) {
            pendingDismissContinuePlayback = false
            service.savePlaybackState()
        } else if (bindingRequested || MusicService.running.value) {
            pendingDismissContinuePlayback = true
        } else {
            pendingDismissContinuePlayback = true
            val writerRevision = previewWriterRevision ?: return
            consumePersistedPlayWhenReady(writerRevision, previewStateRevision)
        }
    }

    private fun consumePersistedPlayWhenReady(
        expectedWriterRevision: Long,
        expectedStateRevision: String?,
    ) {
        scope.launch(Dispatchers.IO) {
            val consumed =
                MusicService.consumePersistedPlayWhenReady(
                    expectedWriterRevision = expectedWriterRevision,
                    expectedStateRevision = expectedStateRevision,
                    shouldCommit = { musicService == null && !bindingRequested },
                )
            if (consumed) {
                withContext(Dispatchers.Main) {
                    if (musicService == null && !bindingRequested && !MusicService.running.value) {
                        pendingDismissContinuePlayback = false
                    }
                }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeService(service: MusicService) {
        val scope = checkNotNull(observationScope)
        val player = service.player
        if (pendingDismissContinuePlayback) {
            pendingDismissContinuePlayback = false
            scope.launch {
                service.awaitPlaybackRestore()
                if (!player.wantsPlayback) {
                    Settings.shared.pendingContinuePlayback = false
                    service.savePlaybackState()
                }
            }
        }
        updatePlaybackState(player.playbackState)
        player.addPlayerListener(readinessListener)
        wantsPlaybackMutableState.value = player.wantsPlayback
        _shuffleModeEnabled.value = player.isShuffleEnabled
        _repeatMode.value = service.repeatMode.value
        scope.launch {
            player.isPlaying.collect {
                if (!_castState.value.isConnected) _isPlaying.value = it
            }
        }
        scope.launch {
            player.wantsPlaybackState.collect { wantsPlaybackMutableState.value = it }
        }
        scope.launch {
            player.volume.collect {
                if (!_castState.value.isConnected) _volume.value = it
            }
        }
        scope.launch {
            player.playbackSpeed.collect { _playbackSpeedFlow.value = it }
        }
        scope.launch {
            player.playbackPitch.collect { _playbackPitchFlow.value = it }
        }
        scope.launch {
            combine(player.currentSong, player.currentPosition, player.duration, player.bufferedPosition) { _, _, _, _ ->
                if (!_castState.value.isConnected) {
                    _currentSong.value = player.currentSong.value
                    _currentPosition.value = player.currentPosition.value
                    _duration.value = player.duration.value
                    _bufferedPosition.value = player.bufferedPosition.value
                    updateProgress()
                } else {
                    _currentSong.value = player.currentSong.value
                }
            }.collect {}
        }
        scope.launch {
            service.castManager.devices.collect { _castDevices.value = it }
        }
        scope.launch {
            service.castManager.state.collect { state ->
                _castState.value = state
                if (state.isConnected) {
                    _isPlaying.value = state.isPlaying
                    _volume.value = state.volume
                    _currentPosition.value = state.positionMs
                    _duration.value = state.durationMs
                    updateProgress()
                }
            }
        }
        scope.launch {
            player.queueState.collect { _queueState.value = it }
        }
        scope.launch {
            player.queueSnapshots.collect {
                _queueSnapshot.value = it
                _queueSongs.value = it.displayedItems
                _currentMediaItemIndex.value = it.currentIndex
                _shuffleModeEnabled.value = it.isShuffled
            }
        }
        scope.launch {
            service.repeatMode.collect { _repeatMode.value = it }
        }
        scope.launch {
            service.shuffleModeEnabled.collect { _shuffleModeEnabled.value = it }
        }
        scope.launch {
            player.playbackStateFlow.collect {
                _playbackState.value =
                    when (it) {
                        Player.STATE_BUFFERING -> PlaybackState.BUFFERING
                        Player.STATE_READY -> PlaybackState.READY
                        Player.STATE_ENDED -> PlaybackState.ENDED
                        else -> PlaybackState.IDLE
                    }
            }
        }
        scope.launch {
            service.isReconnecting.collect { _isReconnecting.value = it }
        }
        scope.launch {
            service.isQueueLoading.collect { _isQueueLoading.value = it }
        }
        scope.launch {
            combine(service.isPlaybackLoading, _playbackState, wantsPlaybackMutableState) { resolving, state, wantsPlayback ->
                resolving || (wantsPlayback && state == PlaybackState.BUFFERING)
            }.collect { _isPlaybackLoading.value = it }
        }
        scope.launch {
            service.queueTitle.collect { _queueTitle.value = it }
        }
        scope.launch {
            service.queueChips.collect { _queueChips.value = it }
        }
        scope.launch {
            player.currentPlaybackResource.collect {
                _currentPlaybackResource.value = it
                updateProgress()
            }
        }
        // A stored song can play to its end offline, so its buffered track runs past the player's own buffer.
        scope.launch {
            player.currentPlaybackResource
                .flatMapLatest { resource ->
                    when {
                        resource == null -> {
                            flowOf(0f)
                        }

                        resource.profileId == CACHED_AUDIO_PROFILE_ID -> {
                            flowOf(1f)
                        }

                        // A partial capture is neither contiguous nor measured in playback time, so only a complete one counts.
                        else -> {
                            cacheableAudioResource(resource)?.let(DirectPlaybackCache::coverage)?.map { if (it >= 1f) 1f else 0f }
                                ?: flowOf(0f)
                        }
                    }.map { fraction -> resource?.let { it to fraction } }
                }.distinctUntilChanged()
                .collect {
                    storedSong = it
                    updateProgress()
                }
        }
        scope.launch {
            player.loadError.collect { _loadError.value = it }
        }
        scope.launch {
            service.crossfadeState.collect { transition ->
                crossfadeStateValue.value = transition
            }
        }
        scope.launch {
            service.isVideoModeActive.collect {
                _isVideoModeActive.value = it
                updateProgress()
            }
        }
        scope.launch {
            service.isVideoModeResolving.collect { _isVideoModeResolving.value = it }
        }
        scope.launch {
            service.isVideoViewerVisible.collect {
                _isVideoViewerVisible.value = it
                updateProgress()
            }
        }
        scope.launch {
            service.sleepTimerController.state.collect { _sleepTimerState.value = it }
        }
    }

    private fun updateProgress() {
        val isLive = _currentSong.value?.isLive == true || _currentPlaybackResource.value?.isLive == true
        if (isLive) {
            _progress.value = 1f
            _bufferedProgress.value = 1f
            return
        }
        val dur = _duration.value
        if (dur > 0) {
            _progress.value = (_currentPosition.value.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
            val inVideoMode = _isVideoModeActive.value || _isVideoViewerVisible.value
            val buffered = (_bufferedPosition.value.toFloat() / dur.toFloat()).coerceIn(0f, 1f)
            _bufferedProgress.value =
                when {
                    inVideoMode -> buffered

                    // A cast receiver streams on its own, so this phone's buffer and stored audio say nothing about it.
                    _castState.value.isConnected -> 0f

                    // In audio mode the buffered track shows how far the song plays without the network: the player's buffer,
                    // or all of it once the song is stored.
                    else -> maxOf(buffered, storedSong?.takeIf { it.first === _currentPlaybackResource.value }?.second ?: 0f)
                }
        } else {
            _progress.value = 0f
            _bufferedProgress.value = 0f
        }
    }

    fun playSong(
        song: SongItem,
        url: String,
        startPositionMs: Long = 0L,
        startVideo: Boolean = false,
    ) {
        Settings.shared.pendingContinuePlayback = false
        if (song.isUnavailable) return
        cancelPlaylistRequest()
        if (AndroidListenTogetherManager.isGuestPlaybackLocked) {
            listenTogetherPlaybackRequestsState.tryEmit(ListenTogetherPlaybackRequest(song = song))
            return
        }
        if (AndroidDeviceConnect.intercept(
                DcPlaybackCommand(
                    DcPlaybackAction.REPLACE_QUEUE,
                    songs = listOf(song),
                    index = 0,
                    finite = !song.startsRadio,
                    explicitRadioQueue = song.startsRadio,
                    positionMs = startPositionMs,
                ),
            )
        ) {
            return
        }
        playSongInternal(song, url, startPositionMs, startVideo)
    }

    private fun localSongChangeStartsPlayback(): Boolean =
        _castState.value.isConnected ||
            shouldPlayAfterSongChange(
                keepPaused = Settings.shared.keepPausedOnSongChange,
                hasCurrentSong = _currentSong.value != null,
                playbackRequested = musicService?.player?.wantsPlayback == true,
            )

    private fun playSongInternal(
        song: SongItem,
        url: String,
        startPositionMs: Long = 0L,
        startVideo: Boolean = false,
    ) {
        if (deferUntilConnected { playSongInternal(song, url, startPositionMs, startVideo) }) return
        if (url.isBlank() && song.startsRadio) {
            musicService?.playSongRadio(
                song,
                startPositionMs = startPositionMs,
                startPlaying = localSongChangeStartsPlayback(),
                startVideo = startVideo,
            )
        } else if (url.isBlank()) {
            musicService?.playQueue(
                listOf(song),
                finite = true,
                startPositionMs = startPositionMs,
                startPlaying = localSongChangeStartsPlayback(),
                startVideo = startVideo,
            )
        } else {
            musicService?.player?.play(song, url, startPlaying = localSongChangeStartsPlayback())
        }
    }

    // Podcast episodes and local files have no YouTube radio to follow them.
    private val SongItem.startsRadio: Boolean get() = !isPodcast && !isLocal && !id.startsWith("local_")

    fun playNext(song: SongItem) {
        addToQueue(song, playNext = true)
    }

    fun playNext(
        index: Int,
        expectedQueue: MusicQueueSnapshot = _queueSnapshot.value,
    ) {
        val player = musicService?.player ?: return
        if (player.queueSnapshot() != expectedQueue) return
        val entryKey =
            player.queueState.value.entries
                .getOrNull(index)
                ?.key ?: return
        playNextQueueEntry(entryKey)
    }

    override fun playNextQueueEntry(entryKey: Long) {
        if (deferUntilConnected { playNextQueueEntry(entryKey) }) return
        val player = musicService?.player ?: return
        val state = player.queueState.value
        val index = queueEntryIndex(state, entryKey) ?: return
        val currentIndex = state.currentIndex.takeIf { it >= 0 } ?: return
        if (index == currentIndex) return
        val targetIndex = if (index < currentIndex) currentIndex else (currentIndex + 1).coerceAtMost(state.entries.lastIndex)
        val song = state.entries[index].song
        val updatedSong =
            song
                .copy(queueSourceTitle = QUEUE_SOURCE_ADDED_MANUALLY)
                .takeIf { song.queueSourceTitle.isRecommendedQueueSource() && index > currentIndex }
        if (index == targetIndex && updatedSong == null) return
        moveQueueEntry(entryKey, state.entries[targetIndex].key, updatedSong)
    }

    fun playPlaylist(
        playlistId: String,
        title: String,
        shuffle: Boolean = false,
    ) = playPagedCollection(title, shuffle) {
        GlobalYouTubeRepository.instance.run {
            val page = getPlaylistPlaybackPage(playlistId)
            if (shuffle) completePlaylistPage(page, applyContentFilters = false) else page
        }
    }

    fun playAlbum(
        albumId: String,
        title: String,
        shuffle: Boolean = false,
    ) = playPagedCollection(title, shuffle) { GlobalYouTubeRepository.instance.getAlbumPlaybackPage(albumId) }

    fun queuePlaylist(
        playlistId: String,
        playNext: Boolean,
    ) = queueCollection(playNext) {
        GlobalYouTubeRepository.instance.run {
            completePlaylistPage(getPlaylistPlaybackPage(playlistId), applyContentFilters = false).songs
        }
    }

    fun queueAlbum(
        albumId: String,
        playNext: Boolean,
    ) = queueCollection(playNext) {
        GlobalYouTubeRepository.instance
            .getAlbum(albumId)
            ?.songs
            .orEmpty()
    }

    private fun queueCollection(
        playNext: Boolean,
        load: suspend () -> List<SongItem>,
    ) {
        scope.launch {
            try {
                val songs = BlockedContent.filterPlayableSongs(withContext(Dispatchers.IO) { load() })
                if (songs.isEmpty()) {
                    Toast.makeText(context, getString(Res.string.playlist_unavailable), Toast.LENGTH_SHORT).show()
                } else {
                    addToQueue(songs, playNext)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(context, getString(Res.string.error_unknown), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun playPagedCollection(
        title: String,
        shuffle: Boolean,
        load: suspend () -> PlaylistPage?,
    ) {
        cancelPlaylistRequest()
        val generation = playlistRequestGeneration
        playlistRequestJob =
            scope.launch {
                try {
                    val page =
                        withContext(Dispatchers.IO) {
                            var loaded = load()
                            while (loaded != null && loaded.hasMore && BlockedContent.filterPlayableSongs(loaded.songs).isEmpty()) {
                                loaded = GlobalYouTubeRepository.instance.continuePlaylistPage(loaded, applyContentFilters = false)
                            }
                            loaded
                        }
                    if (generation != playlistRequestGeneration) return@launch
                    playlistRequestJob = null
                    val songs = page?.songs?.let(BlockedContent::filterPlayableSongs).orEmpty()
                    if (songs.isEmpty()) {
                        Toast.makeText(context, getString(Res.string.playlist_unavailable), Toast.LENGTH_SHORT).show()
                    } else if (shuffle) {
                        shuffleQueue(songs, title, finite = true, playlistPage = page)
                    } else {
                        playQueue(songs, queueTitle = title, finite = true, playlistPage = page, startVideo = false)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (generation ==
                        playlistRequestGeneration
                    ) {
                        Toast.makeText(context, getString(Res.string.error_unknown), Toast.LENGTH_SHORT).show()
                    }
                }
            }
    }

    fun shuffleQueue(
        songs: List<SongItem>,
        queueTitle: String? = null,
        finite: Boolean = false,
        playlistPage: PlaylistPage? = null,
        songsOnly: Boolean = false,
    ) {
        val playableSongs = BlockedContent.filterPlayableSongs(songs)
        if (playableSongs.isEmpty()) return
        playQueue(
            playableSongs,
            playableSongs.indices.random(),
            queueTitle,
            finite,
            shuffleModeEnabled = true,
            playlistPage = playlistPage,
            songsOnly = songsOnly,
            startVideo = false,
        )
    }

    fun playQueue(
        songs: List<SongItem>,
        startIndex: Int = 0,
        queueTitle: String? = null,
        finite: Boolean = false,
        shuffleModeEnabled: Boolean? = null,
        playlistPage: PlaylistPage? = null,
        songsOnly: Boolean = false,
        startVideo: Boolean = false,
    ) {
        Settings.shared.pendingContinuePlayback = false
        if (songs.any { it.isUnavailable }) {
            val queue = MusicQueue().apply { setQueue(songs, startIndex) }
            if (queue.items.value.isNotEmpty()) {
                playQueue(
                    queue.items.value,
                    queue.currentIndex.value,
                    queueTitle,
                    finite,
                    shuffleModeEnabled,
                    playlistPage,
                    songsOnly,
                    startVideo,
                )
            }
            return
        }
        if (deferUntilConnected {
                playQueue(songs, startIndex, queueTitle, finite, shuffleModeEnabled, playlistPage, songsOnly, startVideo)
            }
        ) {
            return
        }
        cancelPlaylistRequest()
        val generation = playlistRequestGeneration
        // Synced queue snapshots have no continuation cursor in the wire protocol.
        if (playlistPage?.hasMore == true &&
            (AndroidListenTogetherManager.isGuestPlaybackLocked || AndroidDeviceConnect.manager.remote.willStartRemotePlayback)
        ) {
            playlistRequestJob =
                scope.launch {
                    try {
                        val complete =
                            withContext(Dispatchers.IO) {
                                GlobalYouTubeRepository.instance.completePlaylistPage(
                                    playlistPage,
                                    applyContentFilters = false,
                                )
                            }
                        if (generation == playlistRequestGeneration) {
                            playlistRequestJob = null
                            val additions = BlockedContent.filterPlayableSongs(complete.songs.drop(playlistPage.songs.size))
                            playQueue(
                                songs + additions,
                                startIndex,
                                queueTitle,
                                finite,
                                shuffleModeEnabled,
                                songsOnly = songsOnly,
                                startVideo = startVideo,
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        if (generation ==
                            playlistRequestGeneration
                        ) {
                            Toast.makeText(context, getString(Res.string.error_unknown), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            return
        }
        if (AndroidListenTogetherManager.isGuestPlaybackLocked) {
            val selectedSong = songs.getOrElse(startIndex) { songs.firstOrNull() } ?: return
            listenTogetherPlaybackRequestsState.tryEmit(
                ListenTogetherPlaybackRequest(
                    song = selectedSong,
                    queue = songs,
                    startIndex = startIndex,
                    queueTitle = queueTitle,
                    shuffleModeEnabled = shuffleModeEnabled,
                ),
            )
            return
        }
        musicService?.playQueue(
            songs,
            startIndex,
            queueTitle = queueTitle,
            finite = finite,
            shuffleModeEnabled = shuffleModeEnabled,
            playlistPage = playlistPage,
            songsOnly = songsOnly,
            startPlaying = localSongChangeStartsPlayback(),
            startVideo = startVideo,
        )
    }

    private val widgetPlaybackMutex = Mutex()

    suspend fun togglePlayPauseFromWidget() {
        if (!_isConnected.value) {
            togglePlayPause()
            return
        }
        widgetPlaybackMutex.withLock {
            val service = musicService ?: return@withLock
            val requestId = service.player.latestQueuePlaybackRequestId
            val commandGeneration = service.playbackCommandGeneration
            val needsPromotion =
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
                    !AndroidListenTogetherManager.isGuestPlaybackLocked &&
                    !_castState.value.isConnected &&
                    !AndroidDeviceConnect.manager.remote.willStartRemotePlayback &&
                    !service.player.wantsPlayback &&
                    service.player.currentPlaybackResource.value != null &&
                    service.player.playbackStateFlow.value != Player.STATE_IDLE
            runWidgetPlaybackCommand(
                needsPromotion = needsPromotion,
                promote = service::promotePlaybackToForeground,
                isCurrent = {
                    musicService === service && service.player.latestQueuePlaybackRequestId == requestId &&
                        service.playbackCommandGeneration == commandGeneration &&
                        (
                            !needsPromotion || (
                                !service.player.wantsPlayback && !_castState.value.isConnected &&
                                    !AndroidDeviceConnect.manager.remote.willStartRemotePlayback
                            )
                        )
                },
                command = ::togglePlayPause,
            )
        }
    }

    fun play() {
        pendingDismissContinuePlayback = false
        Settings.shared.pendingContinuePlayback = false
        if (deferUntilConnected { play() }) return
        if (AndroidListenTogetherManager.isGuestPlaybackLocked) return
        if (AndroidDeviceConnect.intercept(DcPlaybackCommand(DcPlaybackAction.PLAY), expectedQueue = _queueSnapshot.value)) return
        val service = musicService ?: return
        if (_castState.value.isConnected) {
            if (!_castState.value.isPlaying) service.toggleCastPlayback()
        } else if (!service.player.wantsPlayback && !service.player.retryPendingQueuePlayback()) {
            service.player.resume()
        }
    }

    override fun togglePlayPause() {
        pendingDismissContinuePlayback = false
        Settings.shared.pendingContinuePlayback = false
        if (deferUntilConnected { togglePlayPause() }) return
        if (AndroidListenTogetherManager.isGuestPlaybackLocked) return
        val action =
            if (_castState.value.takeIf { it.isConnected }?.isPlaying
                ?: (musicService?.player?.wantsPlayback == true)
            ) {
                DcPlaybackAction.PAUSE
            } else {
                DcPlaybackAction.PLAY
            }
        if (AndroidDeviceConnect.intercept(DcPlaybackCommand(action), expectedQueue = _queueSnapshot.value)) return
        val service = musicService ?: return
        if (_castState.value.isConnected) {
            service.toggleCastPlayback()
        } else if (service.player.wantsPlayback) {
            service.player.pause()
        } else if (service.player.retryPendingQueuePlayback()) {
            return
        } else {
            service.player.resume()
        }
    }

    override fun seekTo(position: Long) = seekTo(position, PlaybackSeekSource.Other)

    override fun seekTo(
        position: Long,
        source: PlaybackSeekSource,
    ) {
        if (_currentSong.value?.isLive == true || _currentPlaybackResource.value?.isLive == true) return
        if (AndroidListenTogetherManager.isGuestPlaybackLocked) return
        if (AndroidDeviceConnect.intercept(DcPlaybackCommand(DcPlaybackAction.SEEK, positionMs = position))) return
        seekToInternal(position, publishToRoom = true, source = source)
    }

    private fun seekToInternal(
        position: Long,
        publishToRoom: Boolean = false,
        source: PlaybackSeekSource = PlaybackSeekSource.Other,
    ) {
        if (deferUntilConnected { seekToInternal(position, publishToRoom, source) }) return
        val service = musicService ?: return
        if (_castState.value.isConnected) {
            service.seekCastTo(position)
        } else {
            service.updatePendingRestorePosition(position)
            service.seekTo(position, source)
        }
        if (publishToRoom) AndroidListenTogetherManager.currentManager?.sendSeek(position)
    }

    override fun setVolume(volume: Float) {
        if (AndroidDeviceConnect.intercept(DcPlaybackCommand(DcPlaybackAction.VOLUME, volume = volume))) return
        if (deferUntilConnected { setVolume(volume) }) return
        val service = musicService ?: return
        if (_castState.value.isConnected) {
            service.setCastVolume(volume)
        } else {
            service.player.setVolume(volume)
            Settings.shared.volume = volume.coerceIn(0f, 1f)
        }
    }

    override fun startCastDiscovery() {
        if (deferUntilConnected { startCastDiscovery() }) return
        musicService?.startCastDiscovery()
    }

    override fun stopCastDiscovery() {
        if (bindingRequested && deferUntilConnected { stopCastDiscovery() }) return
        musicService?.stopCastDiscovery()
    }

    override fun castTo(device: CastDevice) {
        if (deferUntilConnected { castTo(device) }) return
        musicService?.castTo(device)
    }

    override fun disconnectCast() {
        if (bindingRequested && deferUntilConnected { disconnectCast() }) return
        musicService?.disconnectCast()
    }

    override fun skipToNext() = skipToNext(expectedSongId = null)

    private fun skipToNext(expectedSongId: String?) {
        if (AndroidListenTogetherManager.isGuestPlaybackLocked) return
        if (AndroidDeviceConnect.intercept(DcPlaybackCommand(DcPlaybackAction.NEXT))) return
        skipToNextInternal(local = true, expectedSongId = expectedSongId)
    }

    private fun skipToNextInternal(
        local: Boolean = false,
        expectedSongId: String? = null,
    ) {
        if (deferUntilConnected { skipToNextInternal(local, expectedSongId) }) return
        val player = musicService?.player ?: return
        if (expectedSongId != null && player.currentSong.value?.id != expectedSongId) return
        val resumePlayback = if (local && !_castState.value.isConnected) localSongChangeStartsPlayback() else player.wantsPlayback
        if (musicService?.extendPlaylistBeforeSkip(resumePlayback) == true) return
        val mode = _repeatMode.value
        val index = player.currentMediaItemIndex.value
        val lastIndex = player.songQueue.value.lastIndex
        if (mode == Player.REPEAT_MODE_ALL && index == lastIndex && lastIndex >= 0) {
            player.skipToQueueItem(0, resumePlayback = resumePlayback)
        } else {
            player.skipToNext(resumePlayback)
        }
    }

    override fun skipToPrevious() {
        if (AndroidListenTogetherManager.isGuestPlaybackLocked) return
        if (AndroidDeviceConnect.intercept(DcPlaybackCommand(DcPlaybackAction.PREVIOUS))) return
        skipToPreviousInternal(local = true)
    }

    private fun skipToPreviousInternal(local: Boolean = false) {
        if (deferUntilConnected { skipToPreviousInternal(local) }) return
        val player = musicService?.player ?: return
        player.skipToPrevious(
            repeatAll = _repeatMode.value == Player.REPEAT_MODE_ALL,
            resumePlayback = if (local && !_castState.value.isConnected) localSongChangeStartsPlayback() else player.wantsPlayback,
        )
    }

    fun skipToQueueItem(index: Int) {
        skipToQueueItem(index, _queueSnapshot.value)
    }

    fun skipToQueueItem(
        index: Int,
        expectedQueue: MusicQueueSnapshot = _queueSnapshot.value,
        toIndex: Int = -1,
    ) {
        if (deferUntilConnected { skipToQueueItem(index, expectedQueue, toIndex) }) return
        if (AndroidListenTogetherManager.isGuestPlaybackLocked) return
        val player = musicService?.player ?: return
        if (player.queueSnapshot() != expectedQueue) return
        if (AndroidDeviceConnect.intercept(
                DcPlaybackCommand(DcPlaybackAction.SELECT, index = index, toIndex = toIndex),
                expectedQueue = expectedQueue,
            )
        ) {
            return
        }
        if (toIndex >= 0 && toIndex != index) player.moveQueueItem(index, toIndex)
        player.skipToQueueItem(if (toIndex >= 0) toIndex else index, resumePlayback = localSongChangeStartsPlayback())
    }

    override fun skipToQueueEntry(entryKey: Long) {
        if (deferUntilConnected { skipToQueueEntry(entryKey) }) return
        if (AndroidListenTogetherManager.isGuestPlaybackLocked) return
        val player = musicService?.player ?: return
        val state = player.queueState.value
        val index = queueEntryIndex(state, entryKey) ?: return
        val targetIndex =
            queueSelectionTargetIndex(
                index = index,
                currentIndex = state.currentIndex,
                isSuggested =
                    state.entries[index]
                        .song.queueSourceTitle
                        .isRecommendedQueueSource(),
            )
        val expectedQueue = player.queueSnapshot()
        if (AndroidDeviceConnect.intercept(
                DcPlaybackCommand(DcPlaybackAction.SELECT, index = index, toIndex = targetIndex),
                expectedQueue = expectedQueue,
            )
        ) {
            return
        }
        if (targetIndex != index) player.moveQueueItem(index, targetIndex)
        player.skipToQueueItem(targetIndex, resumePlayback = localSongChangeStartsPlayback())
    }

    fun setPlaybackPitch(pitch: Float) {
        val normalizedPitch = normalizePlaybackTempo(pitch) ?: return
        if (AndroidDeviceConnect.manager.remote.intercept(DcPlaybackCommand(DcPlaybackAction.PITCH, pitch = normalizedPitch))) return
        Settings.shared.playbackPitch = normalizedPitch
        musicService?.player?.setPlaybackPitch(normalizedPitch)
    }

    override fun setPlaybackSpeed(speed: Float) {
        val normalizedSpeed = normalizePlaybackTempo(speed) ?: return
        if (AndroidDeviceConnect.intercept(DcPlaybackCommand(DcPlaybackAction.SPEED, speed = normalizedSpeed))) return
        Settings.shared.playbackSpeed = normalizedSpeed
        musicService?.player?.setPlaybackSpeed(normalizedSpeed)
    }

    fun setRepeatMode(mode: Int) {
        if (deferUntilConnected { setRepeatMode(mode) }) return
        if (AndroidDeviceConnect.intercept(
                DcPlaybackCommand(DcPlaybackAction.REPEAT, repeatMode = mode.toDeviceConnectRepeatMode()),
            )
        ) {
            return
        }
        musicService?.media3Player?.repeatMode = mode
        _repeatMode.value = mode
    }

    override fun cycleRepeatMode() {
        val nextMode = (_repeatMode.value + 1) % 3
        setRepeatMode(nextMode)
    }

    override fun toggleShuffle() {
        if (deferUntilConnected { toggleShuffle() }) return
        if (AndroidDeviceConnect.intercept(
                DcPlaybackCommand(
                    DcPlaybackAction.SHUFFLE,
                    enabled = !_shuffleModeEnabled.value,
                ),
            )
        ) {
            return
        }
        val service = musicService
        _shuffleModeEnabled.value =
            if (service != null) {
                val enabled = !service.player.isShuffleEnabled
                service.media3Player?.shuffleModeEnabled = enabled
                enabled
            } else {
                !_shuffleModeEnabled.value
            }
    }

    override fun startSleepTimer(
        durationMs: Long,
        fadeOut: Boolean,
        finishCurrentSong: Boolean,
    ) {
        if (deferUntilConnected { startSleepTimer(durationMs, fadeOut, finishCurrentSong) }) return
        musicService?.sleepTimerController?.start(durationMs, fadeOut, finishCurrentSong)
    }

    override fun stopAfterCurrentSong(fadeOut: Boolean) {
        if (deferUntilConnected { stopAfterCurrentSong(fadeOut) }) return
        musicService?.sleepTimerController?.stopAfterCurrentSong(fadeOut)
    }

    override fun cancelSleepTimer() {
        if (bindingRequested && deferUntilConnected { cancelSleepTimer() }) return
        musicService?.sleepTimerController?.cancel()
    }

    override fun startRadio(song: SongItem) {
        if (deferUntilConnected { startRadio(song) }) return
        if (song.isUnavailable) return
        cancelPlaylistRequest()
        if (AndroidListenTogetherManager.isGuestPlaybackLocked) {
            listenTogetherPlaybackRequestsState.tryEmit(ListenTogetherPlaybackRequest(song = song))
            return
        }
        musicService?.playMix(song, startPlaying = localSongChangeStartsPlayback())
    }

    override fun selectQueueChip(chipId: String) {
        if (deferUntilConnected { selectQueueChip(chipId) }) return
        musicService?.selectQueueChip(chipId)
    }

    fun addToQueue(index: Int) {
        val entryKey =
            _queueState.value.entries
                .getOrNull(index)
                ?.key ?: return
        addQueueEntry(entryKey)
    }

    override fun addQueueEntry(entryKey: Long) {
        if (deferUntilConnected { addQueueEntry(entryKey) }) return
        if (AndroidListenTogetherManager.isGuestPlaybackLocked) return
        val player = musicService?.player ?: return
        val state = player.queueState.value
        val index = queueEntryIndex(state, entryKey) ?: return
        val song = state.entries[index].song
        val isSuggested = song.queueSourceTitle.isRecommendedQueueSource() && index > state.currentIndex
        if (isSuggested) {
            val firstSuggestedIndex =
                state.entries.indices.firstOrNull {
                    it > state.currentIndex &&
                        state.entries[it]
                            .song.queueSourceTitle
                            .isRecommendedQueueSource()
                } ?: state.entries.size
            val targetIndex = firstSuggestedIndex.coerceAtMost(state.entries.lastIndex)
            moveQueueEntry(
                entryKey,
                state.entries[targetIndex].key,
                song.copy(queueSourceTitle = QUEUE_SOURCE_ADDED_MANUALLY),
            )
        } else {
            addToQueue(song)
        }
    }

    override fun addToQueue(
        song: SongItem,
        playNext: Boolean,
    ) = addToQueue(listOf(song), playNext)

    fun addDownloadedAlbumToQueue(
        songs: List<SongItem>,
        downloadedSongIds: Set<String>,
        playNext: Boolean = false,
    ) {
        if (deferUntilConnected { addDownloadedAlbumToQueue(songs, downloadedSongIds, playNext) }) return
        val remotePlayback =
            _castState.value.isConnected || AndroidListenTogetherManager.currentManager?.hasActiveOrPendingRoom == true ||
                AndroidDeviceConnect.manager.remote.willStartRemotePlayback
        addToQueue(downloadedAlbumQueueSongs(songs, downloadedSongIds, remotePlayback), playNext)
    }

    fun addToQueue(
        songs: List<SongItem>,
        playNext: Boolean = false,
    ) {
        if (AndroidListenTogetherManager.isGuestPlaybackLocked || songs.isEmpty()) return
        if (deferUntilConnected { addToQueue(songs, playNext) }) return
        val preparedSongs =
            BlockedContent.filterPlayableSongs(songs).map { song ->
                if (song.queueSourceTitle.isRecommendationGeneratedQueueSource()) {
                    song.copy(queueSourceTitle = QUEUE_SOURCE_ADDED_MANUALLY)
                } else {
                    song
                }
            }
        val action = if (playNext) DcPlaybackAction.PLAY_NEXT else DcPlaybackAction.ADD
        if (AndroidDeviceConnect.intercept(DcPlaybackCommand(action, songs = preparedSongs))) return
        val service = musicService
        if (service == null) return
        if (service.player.currentSong.value == null) {
            service.addToQueue(preparedSongs, playNext)
        } else {
            val state = service.player.queueState.value
            val recommendationIds =
                state.entries
                    .drop(state.currentIndex + 1)
                    .filter { it.song.queueSourceTitle.isRecommendedQueueSource() }
                    .mapTo(mutableSetOf()) { it.song.id }
            if (preparedSongs.none { it.id in recommendationIds }) {
                service.addToQueue(preparedSongs, playNext)
                return
            }
            (if (playNext) preparedSongs.asReversed() else preparedSongs).forEach { song ->
                val state = service.player.queueState.value
                val existingEntry =
                    state.entries
                        .withIndex()
                        .firstOrNull { (index, entry) ->
                            index > state.currentIndex && entry.song.id == song.id &&
                                entry.song.queueSourceTitle.isRecommendedQueueSource()
                        }?.value
                if (existingEntry != null) {
                    if (playNext) playNextQueueEntry(existingEntry.key) else addQueueEntry(existingEntry.key)
                } else {
                    service.addToQueue(listOf(song), playNext)
                }
            }
        }
    }

    private fun addToLocalQueue(
        song: SongItem,
        playNext: Boolean,
    ) {
        if (deferUntilConnected { addToLocalQueue(song, playNext) }) return
        val service = musicService
        if (service != null) {
            service.addToQueue(listOf(song), playNext)
        }
    }

    override fun removeQueueEntry(entryKey: Long): QueueRemoval? = removeQueueEntries(setOf(entryKey))

    override fun removeQueueEntries(entryKeys: Set<Long>): QueueRemoval? {
        val player = musicService?.player ?: return null
        val indices = queueEntryIndices(player.queueState.value, entryKeys) ?: return null
        return removeQueueItems(indices, player.queueSnapshot())
    }

    fun removeQueueItems(
        indices: Set<Int>,
        expectedQueue: MusicQueueSnapshot = _queueSnapshot.value,
    ): QueueRemoval? {
        val player = musicService?.player ?: return null
        val sync = AndroidDeviceConnect.manager.remote
        if (AndroidListenTogetherManager.isGuestPlaybackLocked || player.queueSnapshot() != expectedQueue) return null
        val previewQueue = MusicQueue().apply { restore(expectedQueue) }
        val removal = previewQueue.removeAt(indices) ?: return null
        val validIndices = removal.items.mapTo(mutableSetOf()) { it.index }
        val after = previewQueue.snapshot()
        if (AndroidDeviceConnect.intercept(
                DcPlaybackCommand(DcPlaybackAction.REMOVE, indices = validIndices),
                expectedQueue = expectedQueue,
            )
        ) {
            queueUndo =
                (
                    queueUndo ?: QueueUndo(
                        emptyList(),
                        expectedQueue,
                        expectedQueue,
                        sync.state.value.sessionId,
                        sync.queueRevision,
                    )
                ).append(
                    removal,
                    expectedQueue,
                    after,
                    sync.state.value.sessionId,
                    sync.queueRevision,
                    sync.queueRevision?.plus(1),
                )
            return removal
        }
        val localRemoval = player.removeQueueItems(validIndices) ?: return null
        if (player.queueSnapshot().displayedItems.isEmpty()) musicService?.clearPersistedPlaybackState()
        queueUndo =
            (queueUndo ?: QueueUndo(emptyList(), expectedQueue, expectedQueue, null, null))
                .append(localRemoval, expectedQueue, player.queueSnapshot(), null, null)
        return localRemoval
    }

    override fun pendingQueueRemovals(): List<QueueRemoval> = queueUndo?.removals.orEmpty()

    override fun discardQueueUndo(removals: List<QueueRemoval>) {
        if (queueUndo?.removals == removals) queueUndo = null
    }

    override fun restoreQueueItems(removals: List<QueueRemoval>) {
        val player = musicService?.player ?: return
        val sync = AndroidDeviceConnect.manager.remote
        val undo = queueUndo
        queueUndo = null
        if (undo == null || undo.removals != removals ||
            !undo.isCurrent(player.queueSnapshot(), sync.state.value.sessionId, sync.queueRevision)
        ) {
            sync.reportError(DcSyncError.STALE_QUEUE)
            return
        }
        if (sync.intercept(
                DcPlaybackCommand(
                    DcPlaybackAction.RESTORE_QUEUE,
                    queue = undo.before,
                    indices = undo.originalRemovalIndices(),
                ),
                expectedQueueRevision = undo.queueRevision,
            )
        ) {
            return
        }
        if (AndroidListenTogetherManager.isGuestPlaybackLocked) return
        removals.asReversed().forEach(player::restoreQueueItems)
    }

    fun moveQueueItem(
        from: Int,
        to: Int,
        expectedQueue: MusicQueueSnapshot = _queueSnapshot.value,
        updatedItem: SongItem? = null,
    ) {
        if (AndroidListenTogetherManager.isGuestPlaybackLocked) return
        val player = musicService?.player ?: return
        if (player.queueSnapshot() != expectedQueue) return
        if (AndroidDeviceConnect.intercept(
                DcPlaybackCommand(
                    DcPlaybackAction.MOVE,
                    songs = listOfNotNull(updatedItem),
                    index = from,
                    toIndex = to,
                ),
                expectedQueue = expectedQueue,
            )
        ) {
            return
        }
        player.moveQueueItem(from, to, updatedItem)
    }

    override fun moveQueueEntry(
        fromEntryKey: Long,
        toEntryKey: Long,
        updatedItem: SongItem?,
    ): Boolean {
        if (AndroidListenTogetherManager.isGuestPlaybackLocked) return false
        val player = musicService?.player ?: return false
        val state = player.queueState.value
        val from = queueEntryIndex(state, fromEntryKey) ?: return false
        val to = queueEntryIndex(state, toEntryKey) ?: return false
        val expectedQueue = player.queueSnapshot()
        if (AndroidDeviceConnect.intercept(
                DcPlaybackCommand(
                    DcPlaybackAction.MOVE,
                    songs = listOfNotNull(updatedItem),
                    index = from,
                    toIndex = to,
                ),
                expectedQueue = expectedQueue,
            )
        ) {
            return true
        }
        player.moveQueueItem(from, to, updatedItem)
        return true
    }

    override fun reorderQueueEntries(entryKeys: List<Long>): Boolean {
        if (AndroidListenTogetherManager.isGuestPlaybackLocked) return false
        val player = musicService?.player ?: return false
        val entries = player.queueState.value.entries
        if (entryKeys.size != entries.size || entryKeys.toSet() != entries.map { it.key }.toSet()) return false
        val indices = entries.withIndex().associate { it.value.key to it.index }
        val order = entryKeys.map(indices::getValue)
        val expectedQueue = player.queueSnapshot()
        if (!AndroidDeviceConnect.intercept(
                DcPlaybackCommand(DcPlaybackAction.REORDER, order = order),
                expectedQueue = expectedQueue,
            )
        ) {
            player.reorderQueue(order)
        }
        return true
    }

    override fun onSongDisliked(songId: String) {
        if (currentSong.value?.id == songId) skipToNext(expectedSongId = songId)
    }

    override fun blockArtist(artistId: String) {
    }

    fun getCurrentPlaybackResource(): PlaybackResource? = _currentPlaybackResource.value

    override fun changeMusicVideoResolution(quality: MusicVideoQuality) {
        if (deferUntilConnected { changeMusicVideoResolution(quality) }) return
        musicService?.changeMusicVideoResolution(quality)
    }

    override fun toggleVideoMode() {
        if (deferUntilConnected { toggleVideoMode() }) return
        musicService?.toggleVideoMode()
    }

    override fun setVideoMode(wantVideo: Boolean) {
        if (deferUntilConnected { setVideoMode(wantVideo) }) return
        musicService?.setVideoMode(wantVideo)
    }

    fun stop() {
        cancelPlaylistRequest()
        if (AndroidDeviceConnect.intercept(DcPlaybackCommand(DcPlaybackAction.CLEAR))) return
        if (musicService == null && !bindingRequested) {
            previewJob?.cancel()
            _currentSong.value = null
            _queueSongs.value = emptyList()
            _queueSnapshot.value = MusicQueueSnapshot()
            _currentMediaItemIndex.value = -1
            _currentPosition.value = 0L
            _duration.value = 0L
            Settings.shared.pendingContinuePlayback = false
            Settings.shared.persistentPlaybackState = ""
            Settings.shared.persistentPlaybackPosition = ""
            updateProgress()
            return
        }
        if (deferUntilConnected { stop() }) return
        musicService?.player?.stop()
    }

    fun prepareDismissal(): () -> Unit {
        if (musicService == null && !bindingRequested) {
            val expected = _queueSnapshot.value
            return { if (musicService == null && !bindingRequested && _queueSnapshot.value == expected) stop() }
        }
        val player = musicService?.player
        return preparePlayerDismissal(
            currentRequestId = { player?.takeIf { it === musicService?.player }?.latestQueuePlaybackRequestId },
            stop = { stop() },
        )
    }

    fun applyAudioPreferences() {
        musicService?.player?.applyAudioPreferences()
    }

    override fun currentPositionMs(): Long = musicService?.player?.getRealtimePositionMs() ?: _currentPosition.value

    override fun currentQueueEntry(): MusicQueueEntry? {
        val queue = musicService?.player?.queueState?.value ?: _queueState.value
        return queue.entries.getOrNull(queue.currentIndex)
    }

    fun currentQueueIndex(): Int? = _currentMediaItemIndex.value.takeIf { it >= 0 }

    fun currentQueueSnapshot(): MusicQueueSnapshot = musicService?.player?.queueSnapshot() ?: _queueSnapshot.value

    override fun queueSong(entryKey: Long): SongItem? {
        val state = _queueState.value
        return queueEntryIndex(state, entryKey)?.let { state.entries[it].song }
    }

    override fun queueSongs(entryKeys: Set<Long>): List<SongItem> {
        val state = _queueState.value
        val indices = queueEntryIndices(state, entryKeys) ?: return emptyList()
        return indices.sorted().map { state.entries[it].song }
    }

    fun playbackSpeed(): Float = _playbackSpeedFlow.value

    fun playbackInstanceId(): Long? = musicService?.player?.currentPlaybackInstanceId?.takeIf { it > 0L }

    suspend fun playQueueFromRemote(
        songs: List<SongItem>,
        startIndex: Int,
        title: String?,
    ): Boolean {
        awaitConnected()
        cancelPlaylistRequest()
        return musicService?.playQueueFromRemote(songs, startIndex, title) == true
    }

    fun setQueueTitleFromRemote(title: String?) {
        if (deferUntilConnected { setQueueTitleFromRemote(title) }) return
        musicService?.setQueueTitleFromRemote(title)
    }

    fun replaceUpcomingQueueFromRemote(songs: List<SongItem>) {
        if (deferUntilConnected { replaceUpcomingQueueFromRemote(songs) }) return
        musicService?.player?.let { player ->
            if (_currentSong.value == null) {
                player.setQueue(songs, startIndex = -1)
                if (player.queueSnapshot().displayedItems.isEmpty()) musicService?.clearPersistedPlaybackState()
            } else {
                player.replaceUpcomingQueue(songs)
            }
        }
    }

    fun addToQueueFromRemote(song: SongItem) {
        addToLocalQueue(song, playNext = false)
    }

    fun skipToNextFromRemote() {
        skipToNextInternal()
    }

    fun skipToPreviousFromRemote() {
        skipToPreviousInternal()
    }

    fun setPlayingFromRemote(playing: Boolean) {
        if (deferUntilConnected { setPlayingFromRemote(playing) }) return
        if (playing) musicService?.player?.resume() else musicService?.player?.pause()
    }

    fun seekToFromRemote(positionMs: Long) {
        seekToInternal(positionMs, source = PlaybackSeekSource("listen_together"))
    }

    fun setPlaybackSpeedFromRemote(speed: Float) {
        if (deferUntilConnected { setPlaybackSpeedFromRemote(speed) }) return
        val normalizedSpeed = normalizePlaybackTempo(speed) ?: return
        musicService?.player?.setPlaybackSpeed(normalizedSpeed)
    }

    fun setVolumeFromRemote(volume: Float) {
        if (deferUntilConnected { setVolumeFromRemote(volume) }) return
        musicService?.player?.setVolume(volume)
    }
}

internal fun enqueueSongs(
    queue: MusicQueue,
    songs: List<SongItem>,
    playNext: Boolean,
    preventDuplicates: Boolean,
) {
    val additions = if (preventDuplicates && !playNext) songs.asReversed().distinctBy { it.id }.asReversed() else songs
    val prepared =
        additions.map { song ->
            if (playNext && song.queueSourceTitle.isRecommendationGeneratedQueueSource()) {
                song.copy(queueSourceTitle = QUEUE_SOURCE_ADDED_MANUALLY)
            } else if (!playNext && !song.queueSourceTitle.isRecommendationGeneratedQueueSource()) {
                song.copy(queueSourceTitle = song.queueSourceTitle ?: QUEUE_SOURCE_ADDED_MANUALLY)
            } else {
                song
            }
        }
    if (playNext) {
        queue.playNext(prepared, preventDuplicates)
    } else {
        val (recommended, manual) = prepared.partition { it.queueSourceTitle.isRecommendationGeneratedQueueSource() }
        if (preventDuplicates) queue.removeSongs(prepared.mapTo(mutableSetOf()) { it.id }, keepCurrent = true)
        val insertIndex =
            queue.items.value.indices.firstOrNull {
                it > queue.currentIndex.value &&
                    queue.items.value[it]
                        .queueSourceTitle
                        .isRecommendationGeneratedQueueSource()
            }
        queue.addToQueue(manual, preventDuplicates, insertIndex)
        queue.addToQueue(recommended, preventDuplicates)
    }
}

internal suspend fun <T : Any> withQueuePlaybackResolveDeadline(
    deadlineAtMs: Long,
    nowMs: () -> Long,
    block: suspend () -> T,
): T? {
    val remainingMs = deadlineAtMs - nowMs()
    if (remainingMs <= 0L) return null
    return withTimeoutOrNull(remainingMs) { block() }
}

internal fun queuePlaybackResolveBudget(
    nowMs: Long,
    clientOverrideId: String?,
): PlaybackRecoveryBudget {
    val budget = PlaybackRecoveryBudget.starting(nowMs)
    // Samsung can spend 30 seconds waiting for pre-roll before preparation starts.
    return if (clientOverrideId == "TVHTML5_SAMSUNG") budget.copy(deadlineAtMs = nowMs + 55_000L) else budget
}

internal class QueuePreCacheScheduler(
    private val scope: CoroutineScope,
) {
    private var cacheJob: Job? = null
    private var cacheRequest: (suspend () -> Unit)? = null

    fun schedule(cache: suspend () -> Unit) {
        cacheRequest = cache
        if (cacheJob == null) startCache()
    }

    fun cancel() {
        cacheRequest = null
        cacheJob?.cancel()
    }

    private fun startCache() {
        val request = cacheRequest ?: return
        cacheRequest = null
        // Install ownership and cleanup even when cancellation happens before the worker starts.
        val job = scope.launch(start = CoroutineStart.LAZY) { request() }
        cacheJob = job
        job.invokeOnCompletion {
            if (cacheJob === job) {
                cacheJob = null
                startCache()
            }
        }
        job.start()
    }
}

internal suspend fun bootstrapRadioQueue(
    loadPage: suspend (String?) -> RadioQueuePage,
    isCurrent: () -> Boolean,
    applyPage: suspend (RadioQueuePage, initial: Boolean) -> Boolean,
    nextContinuation: (RadioQueuePage) -> String? = { it.continuation },
) {
    var continuation: String? = null
    val seenContinuations = mutableSetOf<String>()
    var initial = true
    repeat(10) {
        if (!isCurrent()) return
        val page = loadPage(continuation)
        if (!isCurrent()) return
        val appended = applyPage(page, initial)
        if (!isCurrent()) return
        if (appended) {
            if (!initial) return
            initial = false
        }
        continuation = nextContinuation(page)?.takeIf(seenContinuations::add) ?: return
    }
}

class SabrPlaybackCache internal constructor(
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
    private val budgetBytes: () -> Long = {
        val configured = Settings.shared.maxSongCacheSize.toLong() * 1024L * 1024L
        if (configured < 0L) MAX_CAPTURE_BYTES else minOf(configured, MAX_CAPTURE_BYTES)
    },
) {
    internal data class Candidate(
        val resource: PlaybackResource,
        val capture: SabrInputStream.CompleteCapture?,
        val playedMs: Long,
    ) {
        fun canDownload(historyDurationSeconds: Float): Boolean = playedMs >= historyDurationSeconds * 1000.0

        fun matches(other: PlaybackResource): Boolean =
            resource.videoId == other.videoId && resource.musicVideoId == other.musicVideoId &&
                resource.itag == other.itag && resource.mimeType == other.mimeType && resource.codecs == other.codecs &&
                resource.hasSameSabrAudio(other)
    }

    private data class Active(
        val songId: String,
        val resource: PlaybackResource,
        val source: SabrInputStream,
        var valid: Boolean = true,
    )

    private val released = linkedMapOf<String, Candidate>()
    private var active: Active? = null
    private var songId: String? = null
    private var accumulatedMs = 0L
    private var playingSinceMs: Long? = null

    @Volatile
    internal var generation = 0L
        private set

    @Synchronized
    internal fun start(
        songId: String,
        resource: PlaybackResource,
        source: SeekableMediaSource?,
        playing: Boolean,
        newPlayback: Boolean,
    ) {
        if (newPlayback || this.songId != songId) {
            accumulatedMs = 0L
            playingSinceMs = null
        }
        this.songId = songId
        if (source !is SabrInputStream) released.remove(songId)?.capture?.closeAsync()
        active = (source as? SabrInputStream)?.let { Active(songId, resource, it, budgetBytes() > 0L) }
        setPlaying(playing)
    }

    @Synchronized
    internal fun setPlaying(playing: Boolean) {
        val since = playingSinceMs
        if (playing && since == null) playingSinceMs = nowMs()
        if (!playing && since != null) {
            accumulatedMs += (nowMs() - since).coerceAtLeast(0L)
            playingSinceMs = null
        }
    }

    @Synchronized
    internal fun release(source: SeekableMediaSource?) {
        val current = active?.takeIf { it.source === source } ?: return
        setPlaying(false)
        snapshot(current)
        active = null
    }

    @Synchronized
    internal fun candidate(songId: String): Candidate? {
        active?.takeIf { it.songId == songId }?.let(::snapshot)
        return released[songId]
    }

    private fun snapshot(current: Active) {
        if (!current.valid || budgetBytes() <= 0L) return
        val size = current.source.mediaSize
        val previous = released.remove(current.songId)
        val capture =
            if (size != null && size in 1024L..budgetBytes() && current.resource.hasSameSabrAudio(current.resource)) {
                previous?.takeIf { it.matches(current.resource) }?.capture ?: current.source.retainCompleteCapture()
            } else {
                null
            }
        if (previous?.capture !== capture) previous?.capture?.closeAsync()
        val playedMs = accumulatedMs + (playingSinceMs?.let { (nowMs() - it).coerceAtLeast(0L) } ?: 0L)
        released[current.songId] = Candidate(current.resource, capture, playedMs)
        while (released.size > 32) discard(released.keys.first())
        while (released.values.count { it.capture != null } > 4 || released.values.sumOf { it.capture?.size ?: 0L } > budgetBytes()) {
            val oldest = released.entries.first { it.value.capture != null }
            oldest.value.capture?.closeAsync()
            released[oldest.key] = oldest.value.copy(capture = null)
        }
    }

    @Synchronized
    internal fun discard(songId: String) {
        active?.takeIf { it.songId == songId }?.valid = false
        released.remove(songId)?.capture?.closeAsync()
    }

    @Synchronized
    internal fun clear() {
        generation++
        active?.valid = false
        released.values.forEach { it.capture?.closeAsync() }
        released.clear()
    }

    private companion object {
        const val MAX_CAPTURE_BYTES = 512L * 1024 * 1024
    }
}

internal class TimestampAudioOutput(
    output: AudioOutput,
    private val bytesPerFrame: Int,
    readTimestamp: (AudioTimestamp) -> Boolean,
    private val routeId: () -> Int?,
    nanoTime: () -> Long = System::nanoTime,
) : ForwardingAudioOutput(output) {
    private val clock = AudioTimestampClock(output.sampleRate, readTimestamp, nanoTime)
    private var writtenBytes = 0L
    private var playing = false
    private var stopped = false
    private var pausedPositionUs: Long? = null
    private var currentRouteId = routeId()
    private var lastPositionUs = 0L

    override fun getPositionUs(): Long {
        val fallbackUs = super.getPositionUs()
        if (!playing) return pausedPositionUs ?: fallbackUs
        val route = routeId()
        if (route != currentRouteId) {
            currentRouteId = route
            clock.reset()
        }
        val positionUs = clock.positionUs(writtenBytes / bytesPerFrame, playbackParameters.speed, sampleTimestamp = !stopped) ?: fallbackUs
        lastPositionUs = maxOf(lastPositionUs, positionUs)
        return lastPositionUs
    }

    override fun write(
        buffer: ByteBuffer,
        encodedAccessUnitCount: Int,
        presentationTimeUs: Long,
    ): Boolean {
        val start = buffer.position()
        return super.write(buffer, encodedAccessUnitCount, presentationTimeUs).also {
            writtenBytes += buffer.position() - start
        }
    }

    override fun play() {
        clock.reset()
        pausedPositionUs = null
        super.play()
        playing = true
    }

    override fun pause() {
        if (playing) pausedPositionUs = positionUs
        super.pause()
        playing = false
        clock.reset()
    }

    override fun stop() {
        stopped = true
        super.stop()
    }

    override fun flush() {
        super.flush()
        writtenBytes = 0L
        stopped = false
        pausedPositionUs = null
        lastPositionUs = 0L
        clock.reset(resetFrames = true)
    }

    override fun setPlaybackParameters(playbackParams: PlaybackParameters) {
        super.setPlaybackParameters(playbackParams)
        clock.reset()
    }
}

internal class AudioTimestampClock(
    private val sampleRate: Int,
    private val readTimestamp: (AudioTimestamp) -> Boolean,
    private val nanoTime: () -> Long,
) {
    private val timestamp = AudioTimestamp()
    private var validFromNs = nanoTime()
    private var lastPollNs = Long.MIN_VALUE
    private var previousFrames = -1L
    private var previousTimeNs = Long.MIN_VALUE
    private var rawFrames = 0L
    private var wrapFrames = 0L
    private var advancing = false

    fun reset(resetFrames: Boolean = false) {
        validFromNs = nanoTime()
        lastPollNs = Long.MIN_VALUE
        previousFrames = -1L
        previousTimeNs = Long.MIN_VALUE
        advancing = false
        if (resetFrames) {
            rawFrames = 0L
            wrapFrames = 0L
        }
    }

    fun positionUs(
        writtenFrames: Long,
        speed: Float,
        sampleTimestamp: Boolean = true,
    ): Long? {
        val nowNs = nanoTime()
        val pollIntervalNs =
            if (advancing || (nowNs - validFromNs > 500_000_000L && previousFrames < 0L)) 10_000_000_000L else 10_000_000L
        if (sampleTimestamp && (lastPollNs == Long.MIN_VALUE || nowNs - lastPollNs >= pollIntervalNs)) {
            lastPollNs = nowNs
            val available =
                try {
                    readTimestamp(timestamp)
                } catch (_: RuntimeException) {
                    false
                }
            if (!available || timestamp.nanoTime < validFromNs || timestamp.framePosition < 0L) {
                advancing = false
                previousFrames = -1L
                return null
            }
            val raw = timestamp.framePosition
            val wrapped = rawFrames - raw >= (1L shl 31)
            val frames = raw + wrapFrames + if (wrapped) 1L shl 32 else 0L
            val projectedUs = timestampPositionUs(frames, timestamp.nanoTime, nowNs, speed)
            val writtenUs = Util.sampleCountToDurationUs(writtenFrames, sampleRate)
            if (frames > writtenFrames || (raw < rawFrames && !wrapped) || timestamp.nanoTime < previousTimeNs ||
                projectedUs !in 0L..writtenUs
            ) {
                advancing = false
                previousFrames = -1L
                return null
            }
            if (frames == previousFrames && timestamp.nanoTime > previousTimeNs) advancing = false
            if (frames > previousFrames && timestamp.nanoTime > previousTimeNs && previousFrames >= 0L) advancing = true
            rawFrames = raw
            if (wrapped) wrapFrames += 1L shl 32
            previousFrames = frames
            previousTimeNs = timestamp.nanoTime
        }
        if (!advancing) return null
        val positionUs = timestampPositionUs(previousFrames, previousTimeNs, nowNs, speed)
        val writtenUs = Util.sampleCountToDurationUs(writtenFrames, sampleRate)
        if (positionUs >= writtenUs) {
            // Underruns and drained streams need a fresh timestamp before extrapolating again.
            reset()
            return writtenUs
        }
        return positionUs.takeIf { it >= 0L }
    }

    private fun timestampPositionUs(
        frames: Long,
        timestampNs: Long,
        nowNs: Long,
        speed: Float,
    ): Long = Util.sampleCountToDurationUs(frames, sampleRate) + ((nowNs - timestampNs) / 1_000L * speed).toLong()
}

internal object VoiceSearchMatcher {
    const val STRONG_MATCH_THRESHOLD = 0.60
    private val PUNCTUATION_REGEX = Regex("[^\\p{L}\\p{N}\\s]")
    const val FUZZY_THRESHOLD = 0.85
    private const val UNORDERED_MATCH_SCORE = 0.99
    private const val MAX_FUZZY_MATCH_SCORE = 0.98

    fun score(
        query: String,
        title: String,
        artists: List<String> = emptyList(),
    ): Double {
        val queryLower = normalizedLowercase(query).trim()
        val queryWords = tokenize(queryLower)
        if (queryWords.isEmpty()) return 0.0
        val titleWords = tokenize(normalizedLowercase(title))
        if (titleWords == queryWords) return 1.0

        val queryTokens = queryWords.toSet()
        val titleTokens = titleWords.toSet()
        if (titleTokens == queryTokens) return UNORDERED_MATCH_SCORE
        val isTooGeneric = (queryTokens.size == 1 && queryTokens.first().length < 4) || queryLower.length < 5

        val remaining = stripArtistTokens(queryTokens, artists)

        if (remaining.isEmpty()) return 0.5
        if (titleTokens == remaining) return 0.95
        if (isTooGeneric) return 0.0

        return fuzzyScore(remaining, titleTokens).coerceAtMost(MAX_FUZZY_MATCH_SCORE)
    }

    private fun stripArtistTokens(
        queryTokens: Set<String>,
        artists: List<String>,
    ): Set<String> {
        val remaining = queryTokens.toMutableSet()
        artists.forEach { artist ->
            val artistTokens = tokenize(normalizedLowercase(artist))
            remaining.removeAll { queryToken ->
                if (queryToken.length < 4) {
                    artistTokens.contains(queryToken)
                } else {
                    artistTokens.any { artistToken -> jaroWinkler(queryToken, artistToken) >= 0.85 }
                }
            }
        }
        return remaining
    }

    private fun fuzzyScore(
        queryTokens: Set<String>,
        titleTokens: Set<String>,
    ): Double {
        if (queryTokens.isEmpty() || titleTokens.isEmpty()) return 0.0

        val matchedQuery =
            queryTokens.count { q ->
                titleTokens.any { t -> q == t || jaroWinkler(q, t) >= FUZZY_THRESHOLD }
            }
        val matchedTitle =
            titleTokens.count { t ->
                queryTokens.any { q -> q == t || jaroWinkler(q, t) >= FUZZY_THRESHOLD }
            }

        if (matchedQuery == 0 || matchedTitle == 0) return 0.0

        val titleCoverage = matchedTitle.toDouble() / titleTokens.size
        val queryCoverage = matchedQuery.toDouble() / queryTokens.size
        return if (titleCoverage + queryCoverage > 0) {
            (2.0 * titleCoverage * queryCoverage) / (titleCoverage + queryCoverage) // harmonic mean
        } else {
            0.0
        }
    }

    // Keep decomposed accents from being split off as punctuation.
    private fun normalizedLowercase(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFC).lowercase()

    private fun tokenize(text: String): List<String> =
        PUNCTUATION_REGEX
            .replace(text, " ")
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }

    /** Uses Jaro-Winkler distance for token similarity. */
    internal fun jaroWinkler(
        s1: String,
        s2: String,
    ): Double {
        if (s1 == s2) return 1.0
        if (s1.isEmpty() || s2.isEmpty()) return 0.0

        val maxDist = (maxOf(s1.length, s2.length) / 2) - 1
        if (maxDist < 0) return 0.0

        var matches = 0
        val s1Matches = BooleanArray(s1.length)
        val s2Matches = BooleanArray(s2.length)

        for (i in s1.indices) {
            val start = maxOf(0, i - maxDist)
            val end = minOf(s2.length - 1, i + maxDist)
            for (j in start..end) {
                if (!s2Matches[j] && s1[i] == s2[j]) {
                    s1Matches[i] = true
                    s2Matches[j] = true
                    matches++
                    break
                }
            }
        }
        if (matches == 0) return 0.0

        var transpositions = 0
        var k = 0
        for (i in s1.indices) {
            if (s1Matches[i]) {
                while (!s2Matches[k]) k++
                if (s1[i] != s2[k]) transpositions++
                k++
            }
        }

        val jaro =
            (
                matches.toDouble() / s1.length +
                    matches.toDouble() / s2.length +
                    (matches - transpositions / 2.0) / matches
            ) / 3.0

        val prefix = s1.commonPrefixWith(s2).length.coerceAtMost(4)
        val p = 0.1
        val boostThreshold = 0.7
        return if (jaro > boostThreshold) jaro + (prefix * p * (1.0 - jaro)) else jaro
    }
}

internal enum class VoiceSearchFocus { ANY, SONG, ARTIST, ALBUM, PLAYLIST }

internal data class VoiceSearchRequest(
    val query: String,
    val focus: VoiceSearchFocus = VoiceSearchFocus.ANY,
    val artist: String = "",
    val album: String = "",
    val title: String = "",
    val playlist: String = "",
) {
    val matchQuery: String
        get() =
            when (focus) {
                VoiceSearchFocus.SONG -> title
                VoiceSearchFocus.ARTIST -> artist
                VoiceSearchFocus.ALBUM -> album
                VoiceSearchFocus.PLAYLIST -> playlist
                VoiceSearchFocus.ANY -> ""
            }.ifBlank { query }.trim()

    val searchQuery: String
        get() =
            listOf(matchQuery, artist.takeIf { focus == VoiceSearchFocus.SONG || focus == VoiceSearchFocus.ALBUM }.orEmpty())
                .filter(String::isNotBlank)
                .distinct()
                .joinToString(" ")

    fun <T : YTItem> bestMatch(candidates: List<T>): T? =
        candidates
            .mapNotNull { candidate ->
                val artists =
                    when (candidate) {
                        is SongItem -> candidate.artists.map { it.name }
                        is AlbumItem -> candidate.artists.map { it.name }
                        else -> emptyList()
                    }
                val correctType =
                    when (focus) {
                        VoiceSearchFocus.ANY -> {
                            candidate is SongItem || candidate is ArtistItem || candidate is AlbumItem ||
                                candidate is PlaylistItem
                        }

                        VoiceSearchFocus.SONG -> {
                            candidate is SongItem
                        }

                        VoiceSearchFocus.ARTIST -> {
                            candidate is ArtistItem
                        }

                        VoiceSearchFocus.ALBUM -> {
                            candidate is AlbumItem
                        }

                        VoiceSearchFocus.PLAYLIST -> {
                            candidate is PlaylistItem
                        }
                    }
                if (!correctType) return@mapNotNull null
                if (artist.isNotBlank() && focus in listOf(VoiceSearchFocus.SONG, VoiceSearchFocus.ALBUM) &&
                    artists.none { VoiceSearchMatcher.score(artist, it) >= VoiceSearchMatcher.STRONG_MATCH_THRESHOLD }
                ) {
                    return@mapNotNull null
                }
                if (focus == VoiceSearchFocus.SONG && album.isNotBlank() && candidate is SongItem &&
                    VoiceSearchMatcher.score(album, candidate.album?.name.orEmpty()) < VoiceSearchMatcher.STRONG_MATCH_THRESHOLD
                ) {
                    return@mapNotNull null
                }
                candidate to VoiceSearchMatcher.score(matchQuery, candidate.title, artists)
            }.filter { it.second >= VoiceSearchMatcher.STRONG_MATCH_THRESHOLD }
            .maxByOrNull { it.second }
            ?.first
}

@Suppress("DEPRECATION")
internal fun voiceSearchRequest(
    query: String,
    extras: Bundle?,
): VoiceSearchRequest =
    VoiceSearchRequest(
        query = query.trim(),
        focus =
            when (extras?.getString(MediaStore.EXTRA_MEDIA_FOCUS)) {
                MediaStore.Audio.Artists.ENTRY_CONTENT_TYPE -> VoiceSearchFocus.ARTIST
                MediaStore.Audio.Albums.ENTRY_CONTENT_TYPE -> VoiceSearchFocus.ALBUM
                MediaStore.Audio.Playlists.ENTRY_CONTENT_TYPE -> VoiceSearchFocus.PLAYLIST
                MediaStore.Audio.Media.ENTRY_CONTENT_TYPE -> VoiceSearchFocus.SONG
                else -> VoiceSearchFocus.ANY
            },
        artist = extras?.getString(MediaStore.EXTRA_MEDIA_ARTIST).orEmpty().trim(),
        album = extras?.getString(MediaStore.EXTRA_MEDIA_ALBUM).orEmpty().trim(),
        title = extras?.getString(MediaStore.EXTRA_MEDIA_TITLE).orEmpty().trim(),
        playlist = extras?.getString(MediaStore.EXTRA_MEDIA_PLAYLIST).orEmpty().trim(),
    )

internal fun isVoiceSearchController(
    packageName: String,
    verified: Boolean,
    assistantPackages: Set<String>,
): Boolean = verified && packageName in assistantPackages

internal suspend fun runWidgetPlaybackCommand(
    needsPromotion: Boolean,
    promote: suspend () -> Boolean,
    isCurrent: () -> Boolean,
    command: () -> Unit,
) {
    if (needsPromotion && !promote()) return
    if (isCurrent()) command()
}

internal fun widgetSongState(
    currentSong: Flow<SongItem?>,
    likedSongs: Flow<List<SongItem>>,
): Flow<Pair<SongItem?, Boolean>> =
    combine(currentSong, likedSongs) { song, likes ->
        song to (song != null && likes.any { it.id == song.id })
    }.distinctUntilChanged()

internal fun widgetPlaybackRequested(
    wantsPlayback: Flow<Boolean>,
    castState: Flow<CastState>,
): Flow<Boolean> =
    combine(wantsPlayback, castState) { local, remote ->
        remote.takeIf { it.isConnected }?.isPlaying ?: local
    }.distinctUntilChanged()

internal fun playbackWidgetState(
    song: SongItem?,
    isPlaying: Boolean,
    isLiked: Boolean,
    duration: Long,
    currentPosition: Long,
    idleTitle: String,
    idleArtist: String,
    unknownArtist: String,
): WidgetState =
    WidgetState(
        title = song?.title ?: idleTitle,
        artist =
            song?.let {
                it.artists
                    .map(ArtistTiny::displayName)
                    .filter(String::isNotBlank)
                    .joinToString()
                    .ifEmpty { unknownArtist }
            }
                ?: idleArtist,
        artworkUri = song?.thumbnail,
        isPlaying = song != null && isPlaying,
        isLiked = song != null && isLiked,
        duration = if (song != null) duration else 0,
        currentPosition = if (song != null) currentPosition else 0,
    )
