package com.metrolist.shared.ui.mobile

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.metrolist.shared.api.PlaylistSongAlreadyPresentException
import com.metrolist.shared.api.YouTubeRepository
import com.metrolist.shared.api.artwork.YouTubeCanvasClip
import com.metrolist.shared.api.lyrics.LyricsUtils
import com.metrolist.shared.auth.AuthManager
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.StoredHistoryRow
import com.metrolist.shared.db.entities.KIND_DOWNLOAD
import com.metrolist.shared.db.entities.PlaylistEntity
import com.metrolist.shared.db.entities.PlaylistSongMap
import com.metrolist.shared.discord.DiscordAuthResult
import com.metrolist.shared.discord.DiscordAuthSession
import com.metrolist.shared.discord.DiscordRpcManager
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.listen_together
import com.metrolist.shared.generated.resources.playback_pitch
import com.metrolist.shared.generated.resources.playback_speed
import com.metrolist.shared.generated.resources.sleep_timer
import com.metrolist.shared.generated.resources.tempo_and_pitch
import com.metrolist.shared.generated.resources.unavailable
import com.metrolist.shared.listentogether.ListenTogetherManager
import com.metrolist.shared.listentogether.ListenTogetherRoomRole
import com.metrolist.shared.model.AlbumPage
import com.metrolist.shared.model.ArtistItem
import com.metrolist.shared.model.ArtistPageResult
import com.metrolist.shared.model.HistorySortMode
import com.metrolist.shared.model.HomeSection
import com.metrolist.shared.model.PlaylistItem
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.SortDirection
import com.metrolist.shared.model.moveSelection
import com.metrolist.shared.model.selectionReorderMoves
import com.metrolist.shared.playback.LocalPlayerSession
import com.metrolist.shared.playlist.PlaylistAddBatchResult
import com.metrolist.shared.playlist.addSongToStoredPlaylist
import com.metrolist.shared.playlist.addSongsToLocalPlaylist
import com.metrolist.shared.playlist.createStoredLocalPlaylist
import com.metrolist.shared.playlist.createStoredPlaylist
import com.metrolist.shared.playlist.setStoredPlaylistBookmarked
import com.metrolist.shared.settings.BlockedContent
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.state.SongLikeState
import com.metrolist.shared.state.resolveArtistSubscribed
import com.metrolist.shared.ui.components.AlertDialog
import com.metrolist.shared.ui.components.ModalBottomSheet
import com.metrolist.shared.ui.components.ModalSheetState
import com.metrolist.shared.ui.components.PlayerMenuAction
import com.metrolist.shared.ui.components.PopupVisibility
import com.metrolist.shared.ui.components.SleepTimerDialog
import com.metrolist.shared.ui.components.TempoPitchControls
import com.metrolist.shared.ui.components.isDislikedAsState
import com.metrolist.shared.ui.components.rememberModalSheetState
import com.metrolist.shared.ui.equalizer.EqualizerDialog
import com.metrolist.shared.ui.equalizer.MetroEqSheet
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.menu.LyricsMenu
import com.metrolist.shared.ui.menu.MediaDownloadState
import com.metrolist.shared.ui.menu.MediaMenuSheetContent
import com.metrolist.shared.ui.menu.SongDetailsContent
import com.metrolist.shared.ui.menu.equalizerMenuAction
import com.metrolist.shared.ui.menu.rememberDeleteUploadAction
import com.metrolist.shared.ui.menu.songMediaMenuModel
import com.metrolist.shared.ui.menu.tempoPitchMenuAction
import com.metrolist.shared.ui.playback.LocalPlaybackController
import com.metrolist.shared.ui.playback.PlaybackUiState
import com.metrolist.shared.ui.player.PlayerArtworkCrossfade
import com.metrolist.shared.ui.player.PlayerPlatform
import com.metrolist.shared.ui.theme.ComponentShapes
import com.metrolist.shared.viewmodels.ArtistSubscriptionState
import com.metrolist.shared.viewmodels.BrowseViewModel
import com.metrolist.shared.viewmodels.LyricsUiState
import com.metrolist.shared.viewmodels.PlayerViewModel
import com.metrolist.shared.youtube.playback.PlaybackResource
import io.ktor.http.Url
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import org.jetbrains.compose.resources.stringResource

internal class MobileAccountWorkflow(
    private val exchange: suspend (String, DiscordAuthSession) -> DiscordAuthResult = { code, session ->
        DiscordRpcManager.auth.exchangeCode(code, session.pkceVerifier, session.state, session.state)
    },
    private val connect: (DiscordAuthResult) -> Unit = { result ->
        DiscordRpcManager.storeAndConnect(result.accessToken, result.refreshToken, result.expiresInSec)
    },
    private val error: (String) -> Unit = { DiscordRpcManager.setError(it) },
) {
    val authManager by lazy { AuthManager().also(AuthManager::restorePersistedSession) }
    var pendingSession by mutableStateOf<DiscordAuthSession?>(null)
        private set
    var loginInProgress by mutableStateOf(false)
        private set
    private var generation = 0L

    suspend fun restoreSession() = authManager.restoreSession()

    suspend fun logout() = authManager.clearAllCredentials()

    fun startDiscordLogin(session: DiscordAuthSession) {
        generation++
        pendingSession = session
        loginInProgress = true
    }

    fun expire(session: DiscordAuthSession) {
        if (pendingSession !== session) return
        generation++
        pendingSession = null
        loginInProgress = false
        error("discord_error_timeout")
    }

    fun failDiscordLogin(session: DiscordAuthSession) {
        if (pendingSession !== session) return
        generation++
        pendingSession = null
        loginInProgress = false
        error("discord_error_no_browser")
    }

    suspend fun handleDiscordCallback(callback: String): Boolean {
        val session = pendingSession ?: return false
        if (callback.substringBefore('?').substringBefore('#') != session.redirectUri) return false
        val callbackGeneration = generation
        try {
            val parameters = Url(callback).parameters
            if (parameters["state"] != session.state) {
                error("discord_error_token_exchange_failed")
                return true
            }
            pendingSession = null
            val code = parameters["code"]
            when {
                parameters["error"] != null -> {
                    error("discord_error_denied")
                }

                code == null -> {
                    error("discord_error_token_exchange_failed")
                }

                else -> {
                    val result = exchange(code, session)
                    if (generation == callbackGeneration) connect(result)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (generation == callbackGeneration) {
                pendingSession = null
                error("discord_error_token_exchange_failed")
            }
        } finally {
            if (generation == callbackGeneration && pendingSession == null) loginInProgress = false
        }
        return true
    }
}

@Composable
internal expect fun MobileAnimatedCoverVideo(
    url: String,
    headers: Map<String, String>,
    playing: Boolean,
    onError: (() -> Unit)?,
    onReadyChanged: ((Boolean) -> Unit)?,
    modifier: Modifier,
)

internal class MobileRouteEntry(
    route: MobileRoute,
) {
    var route by mutableStateOf(route)
}

internal class MobileDetailStateStore(
    private val scope: CoroutineScope,
    private val repository: YouTubeRepository = GlobalYouTubeRepository.instance,
) {
    private val entries = mutableMapOf<MobileRouteEntry, MobileDetailState>()
    private val compositions = mutableMapOf<MobileRouteEntry, Int>()
    private var liveEntries = emptySet<MobileRouteEntry>()

    fun entry(key: MobileRouteEntry): MobileDetailState = entries.getOrPut(key) { MobileDetailState(scope, repository) }

    fun retain(keys: List<MobileRouteEntry>) {
        liveEntries = keys.toSet()
        discardAbandoned()
    }

    fun attach(key: MobileRouteEntry) {
        compositions[key] = (compositions[key] ?: 0) + 1
    }

    fun detach(key: MobileRouteEntry) {
        val remaining = (compositions[key] ?: 1) - 1
        if (remaining == 0) compositions.remove(key) else compositions[key] = remaining
        discardAbandoned()
    }

    private fun discardAbandoned() {
        entries.keys.filterNot { it in liveEntries || it in compositions }.forEach { entries.remove(it)?.close() }
    }

    fun close() {
        entries.values.forEach { it.close() }
        entries.clear()
        compositions.clear()
    }
}

internal class MobileDetailState(
    parentScope: CoroutineScope,
    private val repository: YouTubeRepository,
) {
    private val scope = CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]))
    val subscription = ArtistSubscriptionState()
    private var albumLoader: MobileDetailLoader<AlbumPage>? = null
    private var artistLoader: MobileDetailLoader<ArtistPageResult>? = null
    private var browseLoader: BrowseViewModel? = null

    fun album(id: String): MobileDetailLoader<AlbumPage> =
        albumLoader ?: MobileDetailLoader(scope) {
            repository.getAlbumPages(id)
        }.also { albumLoader = it }

    fun artist(
        id: String,
        database: MusicDatabase,
    ): MobileDetailLoader<ArtistPageResult> =
        artistLoader ?: MobileDetailLoader(scope) {
            flow {
                val revision = subscription.revision
                emit(
                    repository.getArtist(id).also { page ->
                        check(page.sections.isNotEmpty()) { "Artist load failed" }
                        val subscribed =
                            database.resolveArtistSubscribed(
                                repository,
                                id,
                                (page.sections["header"]?.firstOrNull() as? ArtistItem)?.isSubscribed == true,
                            )
                        subscription.applyBrowse(subscribed, revision)
                    },
                )
            }
        }.also { artistLoader = it }

    fun browse(destination: MobileBrowseDestination): BrowseViewModel =
        browseLoader ?: BrowseViewModel(
            destination.id,
            destination.params,
            destination.title,
            scope,
            repository,
            artistId = destination.artistId,
        ).also { browseLoader = it }

    fun shelf(section: HomeSection): BrowseViewModel =
        browseLoader ?: BrowseViewModel(
            section.browseId,
            section.params,
            section.title,
            scope,
            repository,
            initialSection = section,
        ).also { browseLoader = it }

    fun close() = scope.cancel()
}

internal class MobileDetailLoader<T>(
    private val scope: CoroutineScope,
    private val fetch: () -> Flow<T>,
) {
    var page by mutableStateOf<T?>(null)
        private set
    var isLoading by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    private var job: Job? = null
    private var generation = 0L

    init {
        load()
    }

    fun load() {
        val requestGeneration = ++generation
        job?.cancel()
        isLoading = true
        failed = false
        job =
            scope.launch {
                try {
                    fetch().collect { loaded ->
                        if (generation == requestGeneration) {
                            page = loaded
                            isLoading = false
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    if (generation == requestGeneration) failed = true
                } finally {
                    if (generation == requestGeneration) isLoading = false
                }
            }
    }
}

internal class MobileHistoryLoader(
    private val read: suspend (Int, Int, String, HistorySortMode, SortDirection) -> List<StoredHistoryRow>,
) {
    var rows by mutableStateOf(emptyList<StoredHistoryRow>())
        private set
    var hasMore by mutableStateOf(false)
        private set
    var isLoading by mutableStateOf(true)
        private set
    var loadingPage by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    private var generation = 0L
    private var nextOffset = 0L
    private var filter = Triple("", HistorySortMode.NEWEST, SortDirection.DESCENDING)
    private var loadedFilter: Triple<String, HistorySortMode, SortDirection>? = null

    suspend fun refresh(
        query: String = "",
        sortMode: HistorySortMode = HistorySortMode.NEWEST,
        direction: SortDirection = SortDirection.DESCENDING,
    ): Boolean {
        val requestedFilter = Triple(query, sortMode, direction)
        val limit = if (requestedFilter == loadedFilter) maxOf(100, rows.size) else 100
        if (requestedFilter != loadedFilter) hasMore = false
        filter = requestedFilter
        val requestGeneration = ++generation
        loadingPage = false
        isLoading = true
        failed = false
        try {
            val refreshed = read(limit, 0, query, sortMode, direction)
            if (requestGeneration != generation) return false
            loadedFilter = requestedFilter
            nextOffset = refreshed.size.toLong()
            rows = refreshed.distinctBy(StoredHistoryRow::id)
            hasMore = refreshed.size == limit
            return true
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            if (requestGeneration == generation) failed = true
            return false
        } finally {
            if (requestGeneration == generation) isLoading = false
        }
    }

    suspend fun loadMore() {
        if (!hasMore || loadingPage || isLoading || filter != loadedFilter) return
        val (query, sortMode, direction) = filter
        val requestGeneration = generation
        loadingPage = true
        try {
            val seenIds = rows.mapTo(mutableSetOf(), StoredHistoryRow::id)
            while (requestGeneration == generation) {
                val page = read(100, nextOffset.toInt(), query, sortMode, direction)
                if (requestGeneration != generation) return
                // The database offset counts raw rows even when concurrent inserts make pages overlap.
                nextOffset += page.size
                hasMore = page.size == 100 && nextOffset <= Int.MAX_VALUE
                val newRows = page.filter { seenIds.add(it.id) }
                if (newRows.isNotEmpty() || !hasMore) {
                    rows = rows + newRows
                    failed = false
                    break
                }
                // The list cannot request another page until its displayed row count changes.
                yield()
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            if (requestGeneration == generation) failed = true
        } finally {
            if (requestGeneration == generation) loadingPage = false
        }
    }
}

@Composable
internal expect fun MobileMusicVideoSurface(
    modifier: Modifier,
    cornerRadius: Dp,
    fillContainer: Boolean,
    showControls: Boolean,
    onFullscreenClick: (() -> Unit)?,
)

@OptIn(ExperimentalMaterial3Api::class)
internal class MobilePlayerPlatform(
    private val database: MusicDatabase,
    private val onDownloadSongs: (List<SongItem>) -> Unit,
    private val onRemoveDownloads: (List<String>) -> Unit,
    private val onAddToPlaylist: (List<SongItem>) -> Unit,
    private val listenTogether: ListenTogetherManager,
    private val touchExplorationEnabled: Boolean,
    private val shareLyrics: @Composable (PlayerViewModel) -> ((String) -> Unit)?,
) : PlayerPlatform {
    @Composable
    override fun lyricsShareAction(viewModel: PlayerViewModel): ((String) -> Unit)? = shareLyrics(viewModel)

    override val supportsPictureInPicture = false
    override val supportsVideoPlayback = true
    override val supportsCasting = false

    @Composable
    override fun isListenTogetherGuest(): Boolean {
        val inRoom by listenTogether.isInRoom.collectAsState()
        val role by listenTogether.role.collectAsState()
        return inRoom && role == ListenTogetherRoomRole.GUEST
    }

    @Composable
    override fun isDeviceConnectActive() = false

    @Composable
    override fun isTouchExplorationEnabled() = touchExplorationEnabled

    @Composable
    override fun artworkCrossfade(currentSongId: String?) = PlayerArtworkCrossfade()

    @Composable
    override fun rememberCastDialogLauncher(onShowCastDialog: () -> Unit): () -> Unit = onShowCastDialog

    @Composable
    override fun PlayerWindowEffects(
        hideSystemBars: Boolean,
        lockLandscape: Boolean,
        lightStatusBars: Boolean?,
    ) = Unit

    override fun enterPictureInPicture(
        isPlaying: Boolean,
        hasVideo: Boolean,
    ) = Unit

    @Composable
    override fun MusicVideoSurface(
        modifier: Modifier,
        cornerRadius: Dp,
        fillContainer: Boolean,
        showControls: Boolean,
        useSurfaceView: Boolean,
        onFullscreenClick: (() -> Unit)?,
        onPiPClick: (() -> Unit)?,
    ) = MobileMusicVideoSurface(modifier, cornerRadius, fillContainer, showControls, onFullscreenClick)

    @Composable
    override fun AnimatedCoverVideo(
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
    ) {
        if (playbackResource != null || videoBytes != null || clips.isNotEmpty()) {
            LaunchedEffect(url) { onError?.invoke() }
            return
        }
        MobileAnimatedCoverVideo(
            url = url,
            headers = headers,
            playing = playing,
            onError = onError,
            onReadyChanged = onReadyChanged,
            modifier = modifier,
        )
    }

    @Composable
    override fun PlayerMenu(
        viewModel: PlayerViewModel,
        onDismiss: () -> Unit,
        onNavigateToAlbum: (String) -> Unit,
        onNavigateToArtist: (String) -> Unit,
        onNavigateToListenTogether: () -> Unit,
        onShowSongDetails: () -> Unit,
        extraActions: List<PlayerMenuAction>,
    ) {
        val uiState by viewModel.uiState.collectAsState()
        val song = uiState.currentSong?.toSongItem() ?: return onDismiss()
        val deleteUploadAction = rememberDeleteUploadAction(song, database, onDismiss)
        val isDownloaded = song.id in downloadedSongIds()
        val playerSession = LocalPlayerSession.current
        val isGuest = isListenTogetherGuest()
        val controller = LocalPlaybackController.current
        val playbackState by controller.state.collectAsState()
        val inRoom by listenTogether.isInRoom.collectAsState()
        val scope = rememberCoroutineScope()
        val menuSheetState = rememberModalSheetState()
        var showEqualizer by remember { mutableStateOf(false) }
        var showTempoPitch by remember { mutableStateOf(false) }
        if (showEqualizer) {
            EqualizerDialog(
                onDismiss = onDismiss,
                isAudioProcessingAvailable = playbackState.isAudioProcessingAvailable,
                metroEqContent = { close, searchAutoEq ->
                    MetroEqSheet(
                        onDismiss = close,
                        initialAutoEqSearch = searchAutoEq,
                        varispeed = Settings.shared.varispeed,
                        isAudioProcessingAvailable = playbackState.isAudioProcessingAvailable,
                    ) { onBack ->
                        Column {
                            if (!playbackState.isPitchProcessingAvailable) {
                                Text(stringResource(Res.string.playback_pitch))
                                Text(stringResource(Res.string.unavailable))
                            }
                            TempoPitchControls(
                                speed = playbackState.playbackSpeed,
                                pitch = playbackState.playbackPitch,
                                onSpeedChange = controller::setPlaybackSpeed,
                                onPitchChange = if (playbackState.isPitchProcessingAvailable) controller::setPlaybackPitch else null,
                                speedEnabled = !inRoom,
                                varispeed = Settings.shared.varispeed,
                                onDone = onBack,
                            )
                        }
                    }
                },
            )
            return
        }
        PopupVisibility(visible = showTempoPitch) {
            AlertDialog(
                onDismissRequest = {
                    showTempoPitch = false
                    onDismiss()
                },
                title = { Text(stringResource(if (Settings.shared.varispeed) Res.string.playback_speed else Res.string.tempo_and_pitch)) },
                text = {
                    Column {
                        if (!playbackState.isPitchProcessingAvailable) {
                            Text(stringResource(Res.string.playback_pitch))
                            Text(stringResource(Res.string.unavailable))
                        }
                        TempoPitchControls(
                            speed = playbackState.playbackSpeed,
                            pitch = playbackState.playbackPitch,
                            onSpeedChange = controller::setPlaybackSpeed,
                            onPitchChange = if (playbackState.isPitchProcessingAvailable) controller::setPlaybackPitch else null,
                            speedEnabled = !inRoom,
                            varispeed = Settings.shared.varispeed,
                            onDone = {
                                showTempoPitch = false
                                onDismiss()
                            },
                        )
                    }
                },
                confirmButton = {},
            )
        }
        var showSleepTimer by remember { mutableStateOf(false) }
        if (playerSession != null) {
            PopupVisibility(visible = showSleepTimer) {
                val timerState by playerSession.sleepTimerState.collectAsState()
                SleepTimerDialog(
                    state = timerState,
                    onDismiss = {
                        showSleepTimer = false
                        onDismiss()
                    },
                    onStart = playerSession::startSleepTimer,
                    onStopAfterCurrentSong = playerSession::stopAfterCurrentSong,
                    onCancelTimer = playerSession::cancelSleepTimer,
                )
            }
        }
        MenuSheet(onDismiss, sheetState = menuSheetState) {
            MediaMenuSheetContent(
                songMediaMenuModel(
                    song = song,
                    deleteUploadAction = deleteUploadAction,
                    isLiked = uiState.isLiked,
                    isDisliked = SongLikeState.isDislikedAsState(song.id),
                    isGuest = isGuest,
                    onSuggestToHost = { listenTogether.suggestTrack(song) },
                    onDismiss = onDismiss,
                    onLike = viewModel::toggleLike,
                    onDislike = playerSession?.let { { it.toggleDislike(song) } },
                    onBlockArtist =
                        song.artists.firstOrNull { it.id != null }?.let { artist ->
                            { BlockedContent.blockArtist(artist) }
                        },
                    onStartRadio = { viewModel.startRadio(song) },
                    onAddToPlaylist = { onAddToPlaylist(listOf(song)) },
                    downloadState = downloadState(isDownloaded),
                    onDownload = { if (isDownloaded) onRemoveDownloads(listOf(song.id)) else onDownloadSongs(listOf(song)) },
                    onGoToArtist = onNavigateToArtist,
                    onGoToAlbum = song.album?.id?.let { albumId -> { onNavigateToAlbum(albumId) } },
                    onShare = viewModel::shareSong,
                    onAltShare = { viewModel.copySongLink() },
                    isPlayerMenu = true,
                    onShowDetails = onShowSongDetails,
                    additionalActions =
                        extraActions +
                            listOfNotNull(
                                equalizerMenuAction(
                                    onOpen = {
                                        scope.launch {
                                            if (menuSheetState.hide()) showEqualizer = true
                                        }
                                    },
                                    showDescription = false,
                                ),
                                tempoPitchMenuAction(varispeed = Settings.shared.varispeed) { showTempoPitch = true },
                                playerSession?.takeUnless { isGuest }?.let {
                                    PlayerMenuAction(
                                        icon = MetrolistIcons.Outlined.Bedtime,
                                        title = stringResource(Res.string.sleep_timer),
                                        onClick = { showSleepTimer = true },
                                    )
                                },
                                PlayerMenuAction(
                                    icon = MetrolistIcons.Outlined.Group,
                                    title = stringResource(Res.string.listen_together),
                                    onClick = {
                                        onDismiss()
                                        onNavigateToListenTogether()
                                    },
                                ).takeIf { Settings.shared.listenTogetherEnabled },
                            ),
                ),
            )
        }
    }

    @Composable
    override fun SongDetailsSheet(
        viewModel: PlayerViewModel,
        onDismiss: () -> Unit,
    ) {
        val controller = LocalPlaybackController.current
        val state by controller.state.collectAsState()
        MobileSongDetailsSheet(state = state, database = database, onDismiss = onDismiss)
    }

    @Composable
    override fun LyricsMenu(
        viewModel: PlayerViewModel,
        onDismiss: () -> Unit,
        onShowLyricsOffset: () -> Unit,
    ) {
        val uiState by viewModel.uiState.collectAsState()
        val current = uiState.currentSong ?: return onDismiss()
        val song = current.toSongItem()
        val artist = current.artists.joinToString { it.name }
        LyricsMenu(
            song = song,
            lyricsUiState =
                LyricsUiState(
                    songId = current.id,
                    lyrics = uiState.lyrics,
                    rawLyrics = uiState.rawLyrics,
                    songwriters = uiState.lyricsSongwriters,
                    agents = uiState.lyricsAgents,
                    provider = uiState.lyricsProvider,
                    queryTitle = uiState.lyricsQueryTitle,
                    queryArtist = uiState.lyricsQueryArtist,
                    timingOffsetMs = uiState.lyricsOffsetMs,
                    isLoading = uiState.isLyricsLoading,
                    providerSearch = uiState.lyricsProviderSearch,
                    manualAiTranslationEnabled = uiState.manualAiTranslationEnabled,
                ),
            onDismiss = onDismiss,
            onRefetch = { customTitle, customArtist ->
                val resolvedTitle = customTitle?.takeIf { it.isNotBlank() } ?: current.title
                val resolvedArtist = customArtist?.trim() ?: artist
                val isCustomQuery =
                    (customTitle != null || customArtist != null) &&
                        LyricsUtils.isCustomLyricsQuery(resolvedTitle, resolvedArtist, current.title, artist)
                viewModel.loadLyrics(
                    songId = current.id,
                    title = resolvedTitle,
                    artist = resolvedArtist,
                    duration = current.duration,
                    album = current.album,
                    skipCache = true,
                    forceAiTranslation = uiState.manualAiTranslationEnabled,
                    isCustomQuery = isCustomQuery,
                )
            },
            onLoadProviders = { customTitle, customArtist ->
                val resolvedTitle = customTitle?.takeIf { it.isNotBlank() } ?: current.title
                val resolvedArtist = customArtist?.trim() ?: artist
                val isCustomQuery =
                    (customTitle != null || customArtist != null) &&
                        LyricsUtils.isCustomLyricsQuery(resolvedTitle, resolvedArtist, current.title, artist)
                viewModel.loadLyricsProviderResults(
                    songId = current.id,
                    title = resolvedTitle,
                    artist = resolvedArtist,
                    duration = current.duration,
                    album = current.album,
                    isCustomQuery = isCustomQuery,
                )
            },
            onSelectProvider = { result -> viewModel.selectLyricsProviderResult(current.id, result) },
            onShowLyricsOffset = onShowLyricsOffset,
            onLyricsChanged = { viewModel.refreshEditedLyrics(current.id) },
            onManualAiTranslationChange = viewModel::setManualLyricsTranslation,
        )
    }

    @Composable
    override fun DeviceConnectSheet(
        onDismiss: () -> Unit,
        onNavigateToIntegrations: () -> Unit,
    ) {
        LaunchedEffect(Unit) { onDismiss() }
    }

    @Composable
    override fun ModalSheet(
        onDismissRequest: () -> Unit,
        sheetMaxWidth: Dp,
        dragHandle: @Composable () -> Unit,
        content: @Composable ColumnScope.() -> Unit,
    ) = ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetMaxWidth = sheetMaxWidth,
        shape = ComponentShapes.BottomSheetShape,
        dragHandle = dragHandle,
        content = content,
    )

    @Composable
    override fun downloadedSongIds(): Set<String> {
        val downloaded by remember(database) { database.dao().cachedAudioByKind(KIND_DOWNLOAD) }.collectAsState(emptyList())
        return remember(downloaded) { downloaded.mapTo(mutableSetOf()) { it.songId } }
    }

    @Composable
    override fun rememberSongDownloader(): (List<SongItem>) -> Unit = onDownloadSongs

    @Composable
    override fun rememberPlaylistAdder(): (List<SongItem>) -> Unit = onAddToPlaylist

    @Composable
    override fun QueueMenu(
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
        onAltShare: (() -> Unit)?,
        onDownload: () -> Unit,
        onNavigateToListenTogether: () -> Unit,
    ) {
        val isDownloaded = song.id in downloadedSongIds()
        val playerSession = LocalPlayerSession.current
        val menuSheetState = rememberModalSheetState()
        val scope = rememberCoroutineScope()
        var showDetails by remember(song.id) { mutableStateOf(false) }
        if (showDetails) {
            val playbackState by LocalPlaybackController.current.state.collectAsState()
            MobileSongDetailsSheet(state = playbackState, song = song, database = database, onDismiss = onDismiss)
            return
        }
        MenuSheet(onDismiss, sheetState = menuSheetState) {
            MediaMenuSheetContent(
                songMediaMenuModel(
                    song = song,
                    deleteUploadAction = rememberDeleteUploadAction(song, database, onDismiss),
                    onDismiss = onDismiss,
                    isLiked = isLiked,
                    isGuest = isListenTogetherGuest(),
                    onSuggestToHost = { listenTogether.suggestTrack(song) },
                    isDisliked = SongLikeState.isDislikedAsState(song.id),
                    onLike = onLike,
                    onDislike = playerSession?.let { { it.toggleDislike(song) } },
                    onStartRadio = onStartRadio,
                    onShare = onShare,
                    onAltShare = onAltShare,
                    onPlayNext = onPlayNext,
                    onAddToQueue = onAddToQueue,
                    downloadState = downloadState(isDownloaded),
                    onDownload = { if (isDownloaded) onRemoveDownloads(listOf(song.id)) else onDownload() },
                    onShowDetails = {
                        scope.launch { if (menuSheetState.hide()) showDetails = true }
                    },
                    onRemove = onRemoveFromQueue,
                    onGoToArtist = onGoToArtist,
                    onGoToAlbum = onGoToAlbum,
                    onAddToPlaylist = {
                        onDismiss()
                        onAddToPlaylist(listOf(song))
                    },
                ),
            )
        }
    }

    private fun downloadState(isDownloaded: Boolean) =
        if (isDownloaded) MediaDownloadState.DOWNLOADED else MediaDownloadState.NOT_DOWNLOADED

    override fun prepareListenTogetherQueueImport(
        title: String,
        songs: List<SongItem>,
    ) = listenTogether.prepareQueueImport(title, songs)

    @Composable
    private fun MenuSheet(
        onDismiss: () -> Unit,
        sheetState: ModalSheetState = rememberModalSheetState(),
        content: @Composable ColumnScope.() -> Unit,
    ) = ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, shape = ComponentShapes.BottomSheetShape) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
            content = content,
        )
    }
}

internal class MobilePlaylistReorder(
    private val scope: CoroutineScope,
    private val persist: suspend (Int, Int?) -> Result<Unit>,
    private val reload: suspend () -> List<Pair<SongItem, PlaylistSongMap>>,
) {
    var entries by mutableStateOf<List<Pair<SongItem, PlaylistSongMap>>>(emptyList())
        private set
    private var sourceEntries = entries
    private var pendingMove: List<Pair<Int, Int?>>? = null
    private var originalEntries = entries
    private var movingIds = emptySet<Int>()
    private var saving = 0
    private val saveMutex = Mutex()

    fun update(entries: List<Pair<SongItem, PlaylistSongMap>>) {
        sourceEntries = entries
        if (pendingMove == null && saving == 0) this.entries = entries
    }

    fun move(
        fromMappingId: Int,
        toMappingId: Int,
        selectedMappingIds: Set<Int> = emptySet(),
    ) {
        val from = entries.indexOfFirst { it.second.id == fromMappingId }
        val to = entries.indexOfFirst { it.second.id == toMappingId }
        if (from < 0 || to < 0 || from == to) return
        val selected = entries.indices.filterTo(mutableSetOf()) { entries[it].second.id in selectedMappingIds }
        val reordered = entries.moveSelection(from, to, selected)
        if (reordered == entries) return
        if (pendingMove == null) originalEntries = entries
        movingIds = movingIds + if (fromMappingId in selectedMappingIds) selectedMappingIds else setOf(fromMappingId)
        val originalIds = originalEntries.map { it.second.id }
        val moves = selectionReorderMoves(originalIds, reordered.map { it.second.id }, movingIds)
        val preview = originalIds.toMutableList()
        pendingMove =
            moves.map { (source, destination) ->
                val id = preview.removeAt(source)
                preview.add(destination, id)
                id to preview.getOrNull(destination + 1)
            }
        entries = reordered
    }

    fun commit(onFailure: () -> Unit) {
        val move = pendingMove ?: return
        pendingMove = null
        movingIds = emptySet()
        saving++
        scope.launch {
            try {
                saveMutex.withLock {
                    move.forEach { (id, successor) -> persist(id, successor).getOrThrow() }
                    sourceEntries = reload()
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (_: Exception) {
                if (move.size > 1) {
                    try {
                        sourceEntries = reload()
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                    }
                }
                onFailure()
            } finally {
                saving--
                if (pendingMove == null && saving == 0) entries = sourceEntries
            }
        }
    }
}

data class PlaylistAddCompletion(
    val playlistName: String,
    val count: Int,
)

internal class MobilePlaylistWorkflow(
    private val scope: CoroutineScope,
    private val create: suspend (String, Boolean) -> Result<PlaylistEntity>,
    private val canCreateRemote: () -> Boolean = { false },
    private val addLocalBatch: (suspend (PlaylistEntity, List<SongItem>, Boolean) -> PlaylistAddBatchResult)? = null,
    private val add: suspend (PlaylistEntity, SongItem, Boolean) -> Result<Unit>,
) {
    private var batch by mutableStateOf<List<SongItem>>(emptyList())
    private var nextIndex by mutableIntStateOf(0)
    val songs: List<SongItem> get() = batch.subList(nextIndex, batch.size)
    val song: SongItem? get() = batch.getOrNull(nextIndex)
    var creating by mutableStateOf(false)
        private set
    val name = TextFieldState()
    var createLocally by mutableStateOf(true)
    val remoteCreationAvailable: Boolean get() = canCreateRemote()
    var busy by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var duplicate by mutableStateOf<PlaylistEntity?>(null)
        private set
    private var completions by mutableStateOf<List<PlaylistAddCompletion>>(emptyList())
    val completion: PlaylistAddCompletion? get() = completions.firstOrNull()
    var selectedPlaylists by mutableStateOf<List<PlaylistEntity>>(emptyList())
        private set
    var completedIds by mutableStateOf<Set<String>>(emptySet())
        private set
    var failedIds by mutableStateOf<Set<String>>(emptySet())
        private set
    private val progress = mutableMapOf<String, Int>()
    private val addedCounts = mutableMapOf<String, Int>()

    var completionIndex by mutableIntStateOf(0)
        private set

    fun consumeCompletion() {
        completionIndex++
        completions = completions.drop(1)
    }

    fun select(song: SongItem) = select(listOf(song))

    fun select(songs: List<SongItem>) {
        if (busy) return
        batch = songs.toList()
        nextIndex = 0
        selectedPlaylists = emptyList()
        completedIds = emptySet()
        failedIds = emptySet()
        progress.clear()
        addedCounts.clear()
        failed = false
        duplicate = null
    }

    fun dismissSong() {
        if (!busy) {
            batch = emptyList()
            nextIndex = 0
            duplicate = null
            failed = false
        }
    }

    fun showCreate() {
        if (busy) return
        creating = true
        createLocally = !canCreateRemote()
        failed = false
    }

    fun dismissCreate() {
        if (busy) return
        creating = false
        name.clearText()
    }

    fun togglePlaylist(playlist: PlaylistEntity) {
        if (busy || duplicate != null || playlist.id in completedIds) return
        selectedPlaylists =
            if (selectedPlaylists.any { it.id == playlist.id }) {
                selectedPlaylists.filterNot { it.id == playlist.id }
            } else {
                selectedPlaylists + playlist
            }
        failedIds = failedIds - playlist.id
        failed = failedIds.isNotEmpty()
    }

    fun skipDuplicate() {
        val playlist = duplicate ?: return
        if (busy) return
        progress[playlist.id] = nextIndex + 1
        launchAdd()
    }

    fun confirmDuplicate() {
        val playlist = duplicate ?: return
        launchAdd(allowDuplicateIn = playlist.id)
    }

    fun addSelected() = launchAdd(retryFailed = true)

    private fun launchAdd(
        allowDuplicateIn: String? = null,
        retryFailed: Boolean = false,
    ) {
        if (busy || batch.isEmpty() || selectedPlaylists.none { it.id !in completedIds }) return
        busy = true
        if (retryFailed) failedIds = emptySet()
        failed = failedIds.isNotEmpty()
        duplicate = null
        scope.launch {
            try {
                finishSelected(allowDuplicateIn)
            } finally {
                busy = false
            }
        }
    }

    fun createPlaylist() {
        if (busy || name.text.isBlank()) return
        val requestedName = name.text.toString().trim()
        val hasSongs = songs.isNotEmpty()
        val local = createLocally
        busy = true
        failed = false
        scope.launch {
            try {
                val playlist = create(requestedName, local).getOrNull()
                if (playlist == null) {
                    failed = true
                    return@launch
                }
                creating = false
                name.clearText()
                if (hasSongs) {
                    failedIds = emptySet()
                    selectedPlaylists = selectedPlaylists + playlist
                    finishSelected()
                }
            } finally {
                busy = false
            }
        }
    }

    private suspend fun finishSelected(allowDuplicateIn: String? = null) {
        for (playlist in selectedPlaylists) {
            if (playlist.id in completedIds || playlist.id in failedIds) continue
            nextIndex = progress[playlist.id] ?: 0
            finishAdd(playlist, allowDuplicate = playlist.id == allowDuplicateIn)
            if (duplicate != null) return
        }
        if (selectedPlaylists.all { it.id in completedIds }) {
            batch = emptyList()
            nextIndex = 0
        } else {
            nextIndex = progress[selectedPlaylists.first { it.id !in completedIds }.id] ?: 0
        }
    }

    private suspend fun finishAdd(
        playlist: PlaylistEntity,
        allowDuplicate: Boolean,
    ) {
        var allowCurrentDuplicate = allowDuplicate
        while (songs.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val result =
                if ((playlist.isLocal || playlist.browseId == null) && addLocalBatch != null) {
                    addLocalBatch(playlist, songs, allowCurrentDuplicate)
                } else {
                    val single = add(playlist, songs.first(), allowCurrentDuplicate)
                    PlaylistAddBatchResult(if (single.isSuccess) 1 else 0, single.exceptionOrNull())
                }
            nextIndex += result.addedCount
            progress[playlist.id] = nextIndex
            addedCounts[playlist.id] = (addedCounts[playlist.id] ?: 0) + result.addedCount
            if (result.addedCount > 0) allowCurrentDuplicate = false
            when (result.failure) {
                null -> {}

                is PlaylistSongAlreadyPresentException -> {
                    duplicate = playlist
                    return
                }

                else -> {
                    failedIds = failedIds + playlist.id
                    failed = true
                    return
                }
            }
        }
        completedIds = completedIds + playlist.id
        val added = addedCounts[playlist.id] ?: 0
        if (added > 0) completions = completions + PlaylistAddCompletion(playlist.name, added)
    }
}

@Composable
internal fun rememberMobilePlaylistWorkflow(
    database: MusicDatabase,
    scope: CoroutineScope,
): MobilePlaylistWorkflow =
    remember(database, scope) {
        MobilePlaylistWorkflow(
            scope = scope,
            canCreateRemote = { GlobalYouTubeRepository.instance.canManagePlaylists() },
            create = { name, local ->
                val repository = GlobalYouTubeRepository.instance
                when {
                    local -> {
                        createStoredLocalPlaylist(database, name)
                    }

                    !repository.canManagePlaylists() -> {
                        Result.failure(IllegalStateException("Playlist authentication required"))
                    }

                    else -> {
                        createStoredPlaylist(database, repository, name)
                            .mapCatching { id ->
                                checkNotNull(database.dao().findPlaylistEntity(id))
                            }.onFailure { if (it is CancellationException) throw it }
                    }
                }
            },
            addLocalBatch = { playlist, songs, allowDuplicate ->
                addSongsToLocalPlaylist(database, playlist.id, songs, allowDuplicate)
            },
            add = { playlist, song, allowDuplicate ->
                addSongToStoredPlaylist(database, GlobalYouTubeRepository.instance, playlist.id, song, allowDuplicate)
            },
        )
    }

@Composable
fun rememberSongsPlaylistAdder(
    database: MusicDatabase,
    onAdded: (suspend (PlaylistAddCompletion) -> Unit)? = null,
): (List<SongItem>) -> Unit {
    val workflow = rememberMobilePlaylistWorkflow(database, rememberCoroutineScope())
    if (workflow.song != null || workflow.creating || workflow.duplicate != null) {
        MobilePlaylistActions(workflow, database)
    }
    val currentOnAdded by rememberUpdatedState(onAdded)
    val completion = workflow.completion
    LaunchedEffect(completion, workflow.completionIndex) {
        if (completion != null) {
            currentOnAdded?.invoke(completion)
            workflow.consumeCompletion()
        }
    }
    return remember(workflow) { workflow::select }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MobileSongDetailsSheet(
    state: PlaybackUiState,
    database: MusicDatabase,
    onDismiss: () -> Unit,
    song: SongItem? = state.currentSong,
) {
    ModalBottomSheet(onDismissRequest = onDismiss, shape = ComponentShapes.BottomSheetShape) {
        SongDetailsContent(
            song = song,
            database = database,
            playbackResource = state.currentPlaybackResource,
            durationMs = state.durationMs.takeIf { it > 0 && state.currentSong?.id == song?.id },
        )
    }
}

internal class MobileVideoLookup(
    private val scope: CoroutineScope,
    private val resolveAndPlay: suspend (String) -> Boolean,
    private val onPlaying: () -> Unit,
) {
    var failedVideoId by mutableStateOf<String?>(null)
        private set
    private var job: Job? = null
    private var generation = 0L

    fun cancel() {
        generation++
        job?.cancel()
        job = null
        failedVideoId = null
    }

    fun dismissFailure() {
        failedVideoId = null
    }

    fun play(videoId: String) {
        cancel()
        val request = generation
        job =
            scope.launch {
                val played = resolveAndPlay(videoId)
                if (request != generation) return@launch
                if (played) onPlaying() else failedVideoId = videoId
            }
    }
}

internal data class PlaylistBookmark(
    val isBookmarked: Boolean,
    val toggle: (() -> Unit)?,
)

@Composable
internal fun rememberPlaylistBookmark(
    playlist: PlaylistItem,
    database: MusicDatabase,
    scope: CoroutineScope,
    onError: () -> Unit,
): PlaylistBookmark {
    val stored by remember(database, playlist.id) {
        combine(database.dao().playlist(playlist.id), database.dao().playlistByBrowseId(playlist.id.removePrefix("VL"))) { local, remote ->
            local ?: remote
        }
    }.collectAsState(null)
    var saving by remember(playlist.id) { mutableStateOf(false) }
    val bookmarked = stored?.playlist?.bookmarkedAt != null
    return PlaylistBookmark(
        isBookmarked = bookmarked,
        toggle =
            if (playlist.isLocal || playlist.isEditable || playlist.id == "LM") {
                null
            } else {
                {
                    if (!saving) {
                        saving = true
                        scope.launch {
                            try {
                                setStoredPlaylistBookmarked(
                                    database,
                                    GlobalYouTubeRepository.instance,
                                    playlist.id,
                                    playlist,
                                    !bookmarked,
                                    playlist.songCount?.toIntOrNull(),
                                ).onFailure { onError() }
                            } finally {
                                saving = false
                            }
                        }
                    }
                }
            },
    )
}
