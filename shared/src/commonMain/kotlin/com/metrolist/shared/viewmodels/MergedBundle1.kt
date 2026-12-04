package com.metrolist.shared.viewmodels

import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.Color
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.annotation.ExperimentalCoilApi
import coil3.decode.BlackholeDecoder
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.innertubex.utils.YouTubeUrlParser
import com.metrolist.shared.api.PlaylistPage
import com.metrolist.shared.api.YouTubeRepository
import com.metrolist.shared.api.artistSectionsWithLatestRelease
import com.metrolist.shared.api.artwork.AnimatedArtworkService
import com.metrolist.shared.api.artwork.ArtistArtworkFetchResult
import com.metrolist.shared.api.artwork.CanvasArtworkState
import com.metrolist.shared.api.artwork.CanvasContentSource
import com.metrolist.shared.api.artwork.YouTubeCanvasClip
import com.metrolist.shared.api.artwork.isEnabled
import com.metrolist.shared.api.artwork.youtubeCanvasPlaybackClips
import com.metrolist.shared.api.isLiveLyricsVideo
import com.metrolist.shared.api.lastfm.LASTFM_PLACEHOLDER_HASH
import com.metrolist.shared.api.loadBrowsePage
import com.metrolist.shared.api.lyrics.LyricsTranslationFailure
import com.metrolist.shared.api.lyrics.LyricsUtils
import com.metrolist.shared.api.lyrics.MusicVideoLyricsRetimer
import com.metrolist.shared.api.lyrics.lyricsTimingKind
import com.metrolist.shared.api.musicvideo.CounterpartPositionMap
import com.metrolist.shared.api.musicvideo.MusicTrackResult
import com.metrolist.shared.api.musicvideo.MusicVideoResolver
import com.metrolist.shared.api.musicvideo.MusicVideoResult
import com.metrolist.shared.api.shouldLoadPlaylistPage
import com.metrolist.shared.api.withoutUncreditedArtistVideos
import com.metrolist.shared.auth.isDelegationInstallationOf
import com.metrolist.shared.auth.isVisitorPublicationOf
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.entities.PlaylistEntity
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.unknown
import com.metrolist.shared.model.AgentInfo
import com.metrolist.shared.model.AlbumItem
import com.metrolist.shared.model.AlbumPage
import com.metrolist.shared.model.AlbumTiny
import com.metrolist.shared.model.ArtistItem
import com.metrolist.shared.model.ArtistTiny
import com.metrolist.shared.model.BrowseItem
import com.metrolist.shared.model.BrowsePageData
import com.metrolist.shared.model.EpisodeItem
import com.metrolist.shared.model.HomeSection
import com.metrolist.shared.model.LyricsEntry
import com.metrolist.shared.model.LyricsProvider
import com.metrolist.shared.model.LyricsProviderResult
import com.metrolist.shared.model.LyricsTimingKind
import com.metrolist.shared.model.LyricsTranslationProgress
import com.metrolist.shared.model.LyricsWithProvider
import com.metrolist.shared.model.MlxDocument
import com.metrolist.shared.model.MlxMeta
import com.metrolist.shared.model.PodcastPage
import com.metrolist.shared.model.RadioQueueChip
import com.metrolist.shared.model.SearchFilter
import com.metrolist.shared.model.SearchResultPage
import com.metrolist.shared.model.SearchSuggestions
import com.metrolist.shared.model.SearchSummaryPage
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.SortDirection
import com.metrolist.shared.model.YTItem
import com.metrolist.shared.model.artworkExplicitness
import com.metrolist.shared.model.canSwitchToMusicVideo
import com.metrolist.shared.model.canonicalHomeItemId
import com.metrolist.shared.model.filterAvailableSearchFilters
import com.metrolist.shared.model.isLive
import com.metrolist.shared.model.isOfficialVideoType
import com.metrolist.shared.model.isPodcast
import com.metrolist.shared.model.isPodcastBrowseId
import com.metrolist.shared.model.isVideoSong
import com.metrolist.shared.model.lyricsProviderLabel
import com.metrolist.shared.model.mergeAndDeduplicateHomeSections
import com.metrolist.shared.model.previewAspectRatio
import com.metrolist.shared.model.previewThumbnailUrl
import com.metrolist.shared.playback.PlaybackSeekSource
import com.metrolist.shared.playback.PlayerSession
import com.metrolist.shared.playback.QueueRemoval
import com.metrolist.shared.playback.isRecommendedQueueSource
import com.metrolist.shared.repository.LyricsProviderSearch
import com.metrolist.shared.repository.LyricsRepository
import com.metrolist.shared.repository.USER_LYRICS_PROVIDER
import com.metrolist.shared.repository.isLocalLyricsProvider
import com.metrolist.shared.repository.prefersLyrics
import com.metrolist.shared.settings.AnimatedCoverResolution
import com.metrolist.shared.settings.BlockedContent
import com.metrolist.shared.settings.HiddenLibraryItemKey
import com.metrolist.shared.settings.MusicVideoQuality
import com.metrolist.shared.settings.PlayerBackgroundStyle
import com.metrolist.shared.settings.PlayerThumbnailStyle
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.settings.YouTubeCanvasMode
import com.metrolist.shared.settings.targetHeight
import com.metrolist.shared.state.GlobalInnerTube
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.state.SongLikeState
import com.metrolist.shared.state.SongMetadataState
import com.metrolist.shared.state.resolveArtistSubscribed
import com.metrolist.shared.state.setArtistSubscribed
import com.metrolist.shared.ui.localizedPageLoadError
import com.metrolist.shared.ui.screens.LibraryFilter
import com.metrolist.shared.ui.screens.LibrarySortType
import com.metrolist.shared.ui.screens.prepareLibraryItems
import com.metrolist.shared.ui.theme.DefaultThemeColor
import com.metrolist.shared.utils.Logger
import com.metrolist.shared.utils.ShareUrls
import com.metrolist.shared.utils.collectLatestWhileVisible
import com.metrolist.shared.viewmodels.ArtistViewModel.ArtistUiState
import com.metrolist.shared.youtube.playback.PlaybackEventKind
import com.metrolist.shared.youtube.playback.PlaybackEventLog
import com.metrolist.shared.youtube.playback.PlaybackNetworkStateStore
import com.metrolist.shared.youtube.playback.PlaybackResource
import io.ktor.client.HttpClient
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.compose.resources.getString

@Serializable
data class ArtistPhoto(
    val url: String,
    val pageUrl: String? = null,
)

@Serializable
data class LastFmArtistData(
    val photos: List<ArtistPhoto> = emptyList(),
    val tags: List<String> = emptyList(),
    val summary: String? = null,
    val listeners: String? = null,
    val scrobbles: String? = null,
    val similarArtists: List<String> = emptyList(),
)

internal fun mergeLastFmArtistPhotos(vararg sources: List<String>): List<String> =
    sources
        .asSequence()
        .flatten()
        .filter { it.isNotBlank() && !it.contains(LASTFM_PLACEHOLDER_HASH) }
        .distinct()
        .toList()

class AboutArtistViewModel(
    private val artistId: String,
    private val artistName: String,
    private val scope: CoroutineScope,
    private val client: HttpClient = GlobalInnerTube.client,
    private val cache: LastFmArtistCache = LastFmArtistCache.shared,
) {
    private val _uiState = MutableStateFlow(cache.get(artistId).let { AboutArtistUiState(lastFmData = it, isLoading = it == null) })
    val uiState: StateFlow<AboutArtistUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null
    private var loadLanguage: String? = null
    private var loadCatalogTitles: List<String>? = null

    init {
        scope.launch {
            cache.artist(artistId).filterNotNull().collect {
                _uiState.update { it.copy(lastFmData = cache.get(artistId), isLoading = false, hasError = false) }
            }
        }
    }

    fun load(catalogTitles: List<String>) {
        val language = cache.currentLanguage()
        if (loadJob?.isActive == true && loadLanguage == language && loadCatalogTitles == catalogTitles) return
        loadJob?.cancel()
        loadLanguage = language
        loadCatalogTitles = catalogTitles
        _uiState.update { AboutArtistUiState(lastFmData = cache.get(artistId), isLoading = true) }
        loadJob =
            scope.launch {
                Logger.d(TAG, "load start artistId=$artistId cached=${_uiState.value.lastFmData != null}")
                try {
                    cache.refresh(artistId, artistName, catalogTitles, client)
                    _uiState.update { it.copy(lastFmData = cache.get(artistId) ?: LastFmArtistData(), isLoading = false, hasError = false) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _uiState.update { it.copy(isLoading = false, hasError = it.lastFmData == null) }
                    Logger.w(TAG, "load failed artistId=$artistId type=${e::class.simpleName ?: "unknown"}", e)
                }
            }
    }

    data class AboutArtistUiState(
        val lastFmData: LastFmArtistData? = null,
        val isLoading: Boolean = true,
        val hasError: Boolean = false,
    )

    private companion object {
        const val TAG = "AboutArtistViewModel"
    }
}

class AlbumViewModel(
    albumId: String? = null,
    private val scope: CoroutineScope,
    private val repository: YouTubeRepository = GlobalYouTubeRepository.instance,
) {
    private val _selectedAlbumId = mutableStateOf(albumId)
    val selectedAlbumId: State<String?> = _selectedAlbumId

    private val _albumPage = mutableStateOf<AlbumPage?>(null)
    val albumPage: State<AlbumPage?> = _albumPage

    private var unfilteredAlbumPage: AlbumPage? = null

    private val _albumInfo = mutableStateOf<AlbumItem?>(null)
    val albumInfo: State<AlbumItem?> = _albumInfo

    private val _songs = mutableStateOf<List<SongItem>>(emptyList())
    val songs: State<List<SongItem>> = _songs

    private val _isLoading = mutableStateOf(false)
    val isLoading: State<Boolean> = _isLoading

    private val _errorMessage = mutableStateOf<String?>(null)
    val errorMessage: State<String?> = _errorMessage
    private var loadJob: Job? = null
    private var pageJob: Job? = null
    private val _isLoadingMore = mutableStateOf(false)
    val isLoadingMore: State<Boolean> = _isLoadingMore
    private var loadGeneration = 0L

    init {
        scope.launch {
            BlockedContent.version.drop(1).collect {
                applyBlockedContentFilter()
            }
        }
        loadAlbum()
    }

    fun loadAlbum(albumId: String? = _selectedAlbumId.value) {
        if (albumId == null) return
        val generation = ++loadGeneration
        _selectedAlbumId.value = albumId
        loadJob?.cancel()
        pageJob?.cancel()
        loadJob =
            scope.launch {
                _isLoading.value = true
                _errorMessage.value = null
                try {
                    repository
                        .getAlbumPages(albumId, loadAllPages = false, applyContentFilters = false)
                        .collect { albumPage ->
                            if (generation == loadGeneration) {
                                setAlbumPage(albumPage)
                                _isLoading.value = false
                            }
                        }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    if (generation == loadGeneration) {
                        if (unfilteredAlbumPage?.album?.id != albumId) setAlbumPage(null)
                        _errorMessage.value = t.message.orEmpty()
                    }
                } finally {
                    if (generation == loadGeneration) _isLoading.value = false
                }
            }
    }

    fun loadMore(lastVisibleSongIndex: Int) {
        val initial = unfilteredAlbumPage ?: return
        val cursor = initial.playlistPage ?: return
        if (!cursor.hasMore || loadJob?.isActive == true || pageJob?.isActive == true ||
            (_songs.value.isNotEmpty() && !shouldLoadPlaylistPage(lastVisibleSongIndex, _songs.value.size))
        ) {
            return
        }
        val generation = loadGeneration
        pageJob =
            scope.launch {
                _isLoadingMore.value = true
                _errorMessage.value = null
                try {
                    val next =
                        withContext(Dispatchers.Default) {
                            repository.continuePlaylistPage(cursor, applyContentFilters = false)
                        }
                    if (generation == loadGeneration) setAlbumPage(initial.copy(songs = next.songs, playlistPage = next))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (generation == loadGeneration) _errorMessage.value = e.message.orEmpty()
                } finally {
                    _isLoadingMore.value = false
                }
            }
    }

    suspend fun allSongs(): List<SongItem> {
        val initial = unfilteredAlbumPage ?: return emptyList()
        val cursor = initial.playlistPage ?: return BlockedContent.filterSongs(initial.songs)
        return withContext(Dispatchers.Default) {
            BlockedContent.filterSongs(repository.completePlaylistPage(cursor, applyContentFilters = false).songs)
        }
    }

    fun refresh() {
        loadAlbum()
    }

    private fun setAlbumPage(albumPage: AlbumPage?) {
        unfilteredAlbumPage = albumPage
        val filteredPage = albumPage?.let(BlockedContent::filterAlbumPage)
        _albumPage.value = filteredPage
        _albumInfo.value = filteredPage?.album
        _songs.value = filteredPage?.songs ?: emptyList()
    }

    private fun applyBlockedContentFilter() {
        val filteredPage = unfilteredAlbumPage?.let(BlockedContent::filterAlbumPage)
        _albumPage.value = filteredPage
        _albumInfo.value = filteredPage?.album
        _songs.value = filteredPage?.songs ?: emptyList()
    }
}

class ArtistSubscriptionState {
    var isSubscribed by mutableStateOf(false)
        private set
    var subscribeSuccessCount by mutableStateOf(0)
        private set
    var revision = 0L
        private set
    private var isUpdating = false

    fun toggle(
        scope: CoroutineScope,
        request: suspend (Boolean) -> Boolean,
        onError: suspend () -> Unit,
    ): Job? {
        val requested = beginToggle() ?: return null
        return scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (!requestToggle(requested, request)) onError()
        }
    }

    internal suspend fun requestToggle(
        requested: Boolean,
        request: suspend (Boolean) -> Boolean,
    ): Boolean {
        var succeeded = false
        try {
            succeeded = request(requested)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
        } finally {
            finishToggle(requested, succeeded)
        }
        return succeeded
    }

    fun applyBrowse(
        subscribed: Boolean,
        browseRevision: Long,
    ) {
        if (!isUpdating && browseRevision == revision) isSubscribed = subscribed
    }

    fun beginToggle(): Boolean? {
        if (isUpdating) return null
        isUpdating = true
        revision++
        isSubscribed = !isSubscribed
        return isSubscribed
    }

    fun finishToggle(
        requested: Boolean,
        succeeded: Boolean,
    ) {
        isSubscribed = if (succeeded) requested else !requested
        isUpdating = false
        if (succeeded && requested) subscribeSuccessCount++
        revision++
    }
}

class ArtistTracksLoader(
    private val artistId: String?,
    private val scope: CoroutineScope,
    private val uiState: MutableStateFlow<ArtistUiState>,
    private val repository: () -> YouTubeRepository = { GlobalYouTubeRepository.instance },
) {
    private var loadGeneration = 0L

    private enum class MetadataRequest {
        INITIAL,
        RETRY_AVAILABLE,
        RETRY,
        FINISHED,
    }

    private val requestedMetadata = mutableMapOf<String, MetadataRequest>()
    private val metadataRequests = Semaphore(2)
    private val sectionTokens = mutableMapOf<String, MutableSet<String>>()

    fun reset(): Set<String> {
        loadGeneration++
        sectionTokens.clear()
        return requestedMetadata.keys.toSet().also { requestedMetadata.clear() }
    }

    fun loadSection(title: String) {
        val state = uiState.value
        if (state.isLoading || title in state.loadingSections || title !in state.loadableSections) return
        val (browseId, params) = state.sectionBrowseIds[title] ?: return
        if (browseId == null) return
        val generation = loadGeneration
        val continuation = state.sectionContinuations[title]
        uiState.update { it.copy(loadingSections = it.loadingSections + title, failedSections = it.failedSections - title) }
        scope.launch {
            try {
                val (sections, next) =
                    withContext(Dispatchers.Default) {
                        if (continuation == null) {
                            repository()
                                .getBrowsePageData(
                                    browseId,
                                    params,
                                    title,
                                ).let { it.sections to it.continuation }
                        } else {
                            repository().getHomeSectionsContinuation(continuation, isPersonal = true)
                        }
                    }
                if (generation != loadGeneration) return@launch
                val seen = sectionTokens.getOrPut(title) { mutableSetOf() }
                if (continuation != null) seen += continuation
                val additions =
                    sections
                        .flatMap { it.items }
                        .filterNot { it is BrowseItem }
                        .let { if (artistId == null) it else it.withoutUncreditedArtistVideos(artistId) }
                uiState.update { current ->
                    val unfiltered =
                        current.unfilteredSections +
                            (title to (current.unfilteredSections[title].orEmpty() + additions).distinctBy { it.id })
                    current.copy(
                        unfilteredSections = unfiltered,
                        sections = visibleArtistSections(unfiltered, artistId),
                        sectionContinuations = current.sectionContinuations + (title to next?.takeUnless { it in seen }),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (generation == loadGeneration) uiState.update { it.copy(failedSections = it.failedSections + title) }
            } finally {
                if (generation == loadGeneration) uiState.update { it.copy(loadingSections = it.loadingSections - title) }
            }
        }
    }

    fun loadItemMetadata(items: List<YTItem>) {
        val pending =
            items.mapNotNull { item ->
                if (item !is SongItem || item.duration != null) return@mapNotNull null
                val request =
                    when (requestedMetadata[item.id]) {
                        null -> MetadataRequest.INITIAL
                        MetadataRequest.RETRY_AVAILABLE -> MetadataRequest.RETRY
                        else -> return@mapNotNull null
                    }
                requestedMetadata[item.id] = request
                item.id
            }
        if (pending.isEmpty()) return
        val generation = loadGeneration
        scope.launch {
            val updates =
                withContext(Dispatchers.Default) {
                    metadataRequests.withPermit {
                        val repository = repository()
                        repository
                            .getSongsMetadata(pending)
                            .mapNotNull { song -> song.duration?.let { song.id to it } }
                            .toMap()
                    }
                }
            if (generation != loadGeneration) return@launch
            pending.forEach { id ->
                // Let a later visibility callback retry missing metadata once, without polling or duplicate in-flight requests.
                requestedMetadata[id] =
                    if (id !in updates && requestedMetadata[id] == MetadataRequest.INITIAL) {
                        MetadataRequest.RETRY_AVAILABLE
                    } else {
                        MetadataRequest.FINISHED
                    }
            }
            uiState.update { state ->
                val sections = updateArtistSongDurations(state.unfilteredSections, updates)
                if (sections ===
                    state.unfilteredSections
                ) {
                    state
                } else {
                    state.copy(unfilteredSections = sections, sections = visibleArtistSections(sections, artistId))
                }
            }
        }
    }
}

internal fun updateArtistSongDurations(
    sections: Map<String, List<YTItem>>,
    durations: Map<String, Long>,
): Map<String, List<YTItem>> {
    if (durations.isEmpty()) return sections
    var updated: MutableMap<String, List<YTItem>>? = null
    sections.forEach { (title, entries) ->
        if (entries.none { it is SongItem && durations[it.id]?.let { duration -> duration != it.duration } == true }) return@forEach
        val songs =
            entries.map { item ->
                val duration = durations[item.id]
                if (item is SongItem && duration != null && duration != item.duration) item.copy(duration = duration) else item
            }
        val target = updated ?: sections.toMutableMap().also { updated = it }
        target[title] = songs
    }
    return updated ?: sections
}

internal fun visibleArtistSections(
    sections: Map<String, List<YTItem>>,
    artistId: String?,
): Map<String, List<YTItem>> {
    val artistInfo =
        sections["header"]?.filterIsInstance<ArtistItem>()?.firstOrNull()?.copy(
            isBlocked = BlockedContent.isArtistBlocked(artistId),
        )
    return artistSectionsWithLatestRelease(BlockedContent.filterItemSections(sections)).toMutableMap().apply {
        artistInfo?.let { put("header", listOf(it)) }
    }
}

fun artistCatalogTitles(sections: Map<String, List<YTItem>>): List<String> =
    sections.values
        .flatten()
        .filter { it is SongItem || it is AlbumItem }
        .map(YTItem::title)

class ArtistViewModel(
    private val artistId: String?,
    private val scope: CoroutineScope,
    private val animatedArtworkService: AnimatedArtworkService,
    private val database: MusicDatabase,
    private val mutationScope: CoroutineScope = scope,
) {
    val subscription = ArtistSubscriptionState()
    private val _uiState = MutableStateFlow(ArtistUiState(isLoading = artistId != null))
    private var loadGeneration = 0L
    private val tracksLoader = ArtistTracksLoader(artistId, scope, _uiState)
    private var appleMusicArtworkRequestKey: String? = null
    private var lastFmCacheJob: Job? = null
    private var lastFmLanguage: String? = null
    private var appleMusicArtworkJob: Job? = null
    val uiState: StateFlow<ArtistUiState> = _uiState.asStateFlow()

    init {
        scope.launch {
            BlockedContent.version.drop(1).collect {
                applyBlockedContentFilter()
            }
        }
        combine(
            PlaybackNetworkStateStore.state,
            snapshotFlow { Settings.shared.disableAnimatedArtworkOnMobileData },
        ) { network, _ -> Settings.shared.isAnimatedArtworkAllowedOnNetwork(network) }
            .distinctUntilChanged()
            .drop(1)
            .onEach { refreshAppleMusicArtwork() }
            .launchIn(scope)
        loadArtist()
    }

    fun loadArtist(onComplete: () -> Unit = {}) {
        if (artistId == null) {
            onComplete()
            return
        }

        val subscriptionRevision = subscription.revision
        val generation = ++loadGeneration
        val metadataToReload = tracksLoader.reset()
        scope.launch {
            _uiState.update { it.copy(isLoading = true, errorMessage = null, loadingSections = emptySet(), failedSections = emptySet()) }
            try {
                val artistPage = withContext(Dispatchers.Default) { GlobalYouTubeRepository.instance.getArtist(artistId) }
                val filteredSections = visibleArtistSections(artistPage.sections, artistId)
                val artistInfo = filteredSections["header"]?.filterIsInstance<ArtistItem>()?.firstOrNull()
                val subscribed =
                    database.resolveArtistSubscribed(
                        GlobalYouTubeRepository.instance,
                        artistId,
                        artistInfo?.isSubscribed == true,
                    )
                if (generation != loadGeneration) return@launch
                subscription.applyBrowse(subscribed, subscriptionRevision)
                _uiState.update { state ->
                    state.copy(
                        unfilteredSections = artistPage.sections,
                        sections = filteredSections,
                        sectionBrowseIds = artistPage.sectionBrowseIds,
                        sectionContinuations = emptyMap(),
                        artistInfo = artistInfo,
                        isLoading = false,
                    )
                }
                loadItemMetadata(filteredSections.values.flatten().filter { it.id in metadataToReload })
                val artistName = artistInfo?.title
                if (artistName != null) {
                    fetchLastFmMetadata(artistInfo.id, artistName, artistCatalogTitles(artistPage.sections))
                    fetchAppleMusicArtwork(artistName)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                val message = t.localizedPageLoadError()
                if (generation == loadGeneration) _uiState.update { it.copy(errorMessage = message, isLoading = false) }
            } finally {
                onComplete()
            }
        }
    }

    fun loadSection(title: String) = tracksLoader.loadSection(title)

    fun loadItemMetadata(items: List<YTItem>) = tracksLoader.loadItemMetadata(items)

    fun toggleSubscription(onError: suspend () -> Unit) {
        val artist = _uiState.value.artistInfo ?: return
        val requested = subscription.beginToggle() ?: return
        val result =
            mutationScope.async(Dispatchers.Main.immediate) {
                subscription.requestToggle(requested) {
                    database.setArtistSubscribed(GlobalYouTubeRepository.instance, artist.id, artist.title, it, artist.thumbnail)
                }
            }
        scope.launch { if (!result.await()) onError() }
    }

    fun refresh(onComplete: () -> Unit) = loadArtist(onComplete)

    fun refreshAppleMusicArtwork() {
        _uiState.value.artistInfo
            ?.title
            ?.let(::fetchAppleMusicArtwork)
    }

    fun refreshLastFmForLanguage() {
        val state = _uiState.value
        val artist = state.artistInfo ?: return
        if (lastFmLanguage != LastFmArtistCache.shared.currentLanguage()) {
            fetchLastFmMetadata(artist.id, artist.title, artistCatalogTitles(state.unfilteredSections))
        }
    }

    private fun applyBlockedContentFilter() {
        _uiState.update { state ->
            val sections = visibleArtistSections(state.unfilteredSections, artistId)
            state.copy(
                sections = sections,
                artistInfo = sections["header"]?.filterIsInstance<ArtistItem>()?.firstOrNull(),
            )
        }
    }

    private fun fetchAppleMusicArtwork(artistName: String) {
        val requestKey =
            listOf(
                artistId,
                artistName,
                Settings.shared.enableAppleMusicArtistImages,
                Settings.shared.enableAppleMusicArtistVideos,
                Settings.shared.isAnimatedArtworkAllowedOnNetwork(),
                Settings.shared.appleMusicArtistVideoResolution,
                Settings.shared.lastResolvedContentCountry,
                Settings.shared.lastResolvedContentLanguage,
            ).joinToString("|")
        if (appleMusicArtworkRequestKey == requestKey) return
        appleMusicArtworkRequestKey = requestKey
        appleMusicArtworkJob?.cancel()
        val includeImage = Settings.shared.enableAppleMusicArtistImages
        _uiState.update {
            it.copy(
                appleMusicArtworkUrl = it.appleMusicArtworkUrl.takeIf { includeImage },
                appleMusicVideoUrl = null,
                isAppleMusicImageLookupComplete = !includeImage || it.appleMusicArtworkUrl != null,
            )
        }
        appleMusicArtworkJob =
            scope.launch {
                when (val result = animatedArtworkService.fetchArtistArtwork(artistName)) {
                    is ArtistArtworkFetchResult.Found -> {
                        if (appleMusicArtworkRequestKey != requestKey) return@launch
                        _uiState.update {
                            it.copy(
                                appleMusicArtworkUrl = result.artwork.imageUrl,
                                appleMusicVideoUrl = result.artwork.videoUrl,
                                isAppleMusicImageLookupComplete = true,
                            )
                        }
                    }

                    ArtistArtworkFetchResult.Missing -> {
                        if (appleMusicArtworkRequestKey != requestKey) return@launch
                        _uiState.update {
                            it.copy(
                                appleMusicArtworkUrl = null,
                                appleMusicVideoUrl = null,
                                isAppleMusicImageLookupComplete = true,
                            )
                        }
                    }

                    ArtistArtworkFetchResult.Unavailable -> {
                        if (appleMusicArtworkRequestKey == requestKey) {
                            appleMusicArtworkRequestKey = null
                            _uiState.update { it.copy(isAppleMusicImageLookupComplete = true) }
                        }
                    }
                }
            }
    }

    private fun fetchLastFmMetadata(
        cacheId: String,
        artistName: String,
        catalogTitles: List<String>,
    ) {
        val cache = LastFmArtistCache.shared
        lastFmLanguage = cache.currentLanguage()
        lastFmCacheJob?.cancel()
        lastFmCacheJob =
            scope.launch(Dispatchers.Default) {
                cache.artist(cacheId).filterNotNull().collect { data ->
                    _uiState.update {
                        it.copy(lastFmPhotoUrl = data.photos.firstOrNull()?.url ?: it.lastFmPhotoUrl, lastFmBio = data.summary)
                    }
                }
            }
        scope.launch(Dispatchers.Default) {
            Logger.d(TAG, "metadata load start artistId=$artistId")
            try {
                cache.refresh(cacheId, artistName, catalogTitles)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "metadata load failed artistId=$artistId type=${e::class.simpleName ?: "unknown"}", e)
            }
        }
    }

    data class ArtistUiState(
        val artistInfo: ArtistItem? = null,
        val unfilteredSections: Map<String, List<YTItem>> = emptyMap(),
        val sections: Map<String, List<YTItem>> = emptyMap(),
        val sectionBrowseIds: Map<String, Pair<String?, String?>> = emptyMap(),
        val sectionContinuations: Map<String, String?> = emptyMap(),
        val loadingSections: Set<String> = emptySet(),
        val failedSections: Set<String> = emptySet(),
        val isLoading: Boolean = false,
        val errorMessage: String? = null,
        val lastFmPhotoUrl: String? = null,
        val lastFmBio: String? = null,
        val appleMusicArtworkUrl: String? = null,
        val appleMusicVideoUrl: String? = null,
        val isAppleMusicImageLookupComplete: Boolean = false,
    ) {
        val loadableSections: Set<String> =
            sectionBrowseIds.keys.filterTo(mutableSetOf()) { title ->
                sectionBrowseIds[title]?.first != null && (title !in sectionContinuations || sectionContinuations[title] != null)
            }
    }

    private companion object {
        const val TAG = "ArtistViewModel"
    }
}

class BrowseViewModel(
    private val browseId: String?,
    private val params: String?,
    private val title: String?,
    private val scope: CoroutineScope,
    private val repository: YouTubeRepository = GlobalYouTubeRepository.instance,
    private val initialSection: HomeSection? = null,
    private val artistId: String? = null,
) {
    var page by mutableStateOf(BrowsePageData(title = title, sections = listOfNotNull(initialSection)))
        private set
    var isLoading by mutableStateOf(false)
        private set
    var isLoadingMore by mutableStateOf(false)
        private set
    var loadFailed by mutableStateOf(false)
        private set
    var loadMoreFailed by mutableStateOf(false)
        private set
    private var loadJob: Job? = null
    private var generation = 0L
    private var pageCount = 1
    private val seenTokens = mutableSetOf<String>()
    private val updatedSongs = mutableMapOf<String, SongItem>()
    private val excludedItemIds: Set<String> = initialSection?.excludedItemIds.orEmpty()
    private var setLogin = false
    val hasMore: Boolean get() =
        pageCount < 50 && page.sections.size < 1_000 &&
            (page.continuation != null || page.sections.any { it.continuation != null })

    init {
        load()
    }

    fun load() {
        val requestGeneration = ++generation
        loadJob?.cancel()
        pageCount = 1
        seenTokens.clear()
        setLogin = initialSection?.isPersonal == true || repository.browseUsesLogin(browseId)
        if (initialSection?.continuation != null || browseId == null) {
            page = applyPageTransforms(BrowsePageData(title = title, sections = listOfNotNull(initialSection)))
            isLoading = false
            isLoadingMore = false
            loadFailed = false
            loadMoreFailed = false
            loadMore()
            return
        }
        isLoading = true
        isLoadingMore = false
        loadFailed = false
        loadMoreFailed = false
        loadJob =
            scope.launch {
                try {
                    val loaded = repository.getBrowsePageData(browseId, params, title, loadAllPages = false)
                    if (generation == requestGeneration) page = applyPageTransforms(loaded)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    if (generation == requestGeneration) loadFailed = true
                } finally {
                    if (generation == requestGeneration) isLoading = false
                }
            }
    }

    fun updateSongMetadata(song: SongItem) {
        updatedSongs[song.id] = song
        page = applyPageTransforms(page)
    }

    fun loadMore() {
        if (isLoading || isLoadingMore || !hasMore) return
        val requestGeneration = generation
        val current = page
        val token = current.sections.firstOrNull { it.continuation != null }?.continuation ?: current.continuation ?: return
        val requestLogin = setLogin
        val visited = seenTokens.toSet()
        isLoadingMore = true
        loadMoreFailed = false
        loadJob =
            scope.launch {
                try {
                    val next =
                        loadBrowsePage(
                            current,
                            visited,
                            loadSections = { repository.getHomeSectionsContinuation(it, isPersonal = requestLogin, loadAllPages = false) },
                            loadShelf = { repository.getBrowseShelfContinuation(it, requestLogin) },
                        )
                    if (generation != requestGeneration) return@launch
                    seenTokens += token
                    pageCount++
                    page = applyPageTransforms(next)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    if (generation == requestGeneration) loadMoreFailed = true
                } finally {
                    if (generation == requestGeneration) isLoadingMore = false
                }
            }
    }

    private fun applyPageTransforms(page: BrowsePageData): BrowsePageData {
        if (excludedItemIds.isEmpty() && updatedSongs.isEmpty() && artistId == null) return page
        return page.copy(
            sections =
                page.sections.mapNotNull { section ->
                    val items =
                        section.items
                            .filterNot { canonicalHomeItemId(it) in excludedItemIds }
                            .let { if (artistId == null) it else it.withoutUncreditedArtistVideos(artistId) }
                            .map { item ->
                                if (item is SongItem) updatedSongs[item.id]?.let(item::withUpdatedMetadata) ?: item else item
                            }
                    if (items.isEmpty() && section.continuation == null) null else section.copy(items = items)
                },
        )
    }
}

internal fun CoroutineScope.launchCanvasFetch(block: suspend CoroutineScope.() -> Unit) =
    launch {
        try {
            block()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w("Canvas", "Canvas lookup failed", error)
        }
    }

internal suspend fun loadCanvasSources(
    spotify: suspend () -> String?,
    apple: suspend () -> String?,
    onResult: (CanvasContentSource, String?) -> Unit,
): Pair<String?, String?> =
    coroutineScope {
        suspend fun load(
            source: CanvasContentSource,
            block: suspend () -> String?,
        ): String? {
            val result =
                try {
                    block()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Logger.w("Canvas", "Artwork source lookup failed", error)
                    null
                }
            onResult(source, result)
            return result
        }
        val spotifyResult = async { load(CanvasContentSource.SPOTIFY_CANVAS, spotify) }
        val appleResult = async { load(CanvasContentSource.APPLE_MUSIC, apple) }
        spotifyResult.await() to appleResult.await()
    }

internal suspend fun <T : Any> retryCanvasLookup(load: suspend () -> T?): T? {
    repeat(3) { attempt ->
        if (attempt > 0) delay(30_000L)
        try {
            return load()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w("Canvas", "Canvas lookup failed", error)
        }
    }
    return null
}

internal class CanvasPlaybackRecovery {
    private var attempted = false

    fun reset() {
        attempted = false
    }

    suspend fun <T> recover(
        expired: Boolean = false,
        reportFailure: suspend () -> Unit,
        refresh: suspend () -> T?,
    ): T? {
        val refreshAllowed = !attempted
        attempted = true
        if (!expired) reportFailure()
        return if (refreshAllowed) refresh() else null
    }
}

internal class CanvasFetchRequest(
    private val scope: CoroutineScope,
) {
    private var visible = false
    private var key: String? = null
    private var job: Job? = null

    fun setVisible(value: Boolean) {
        visible = value
        if (!value && job?.isCompleted == false) invalidate()
    }

    fun launch(
        key: String,
        block: suspend CoroutineScope.() -> Unit,
    ) {
        if (!visible || this.key == key) return
        invalidate()
        this.key = key
        job = scope.launchCanvasFetch(block)
    }

    fun invalidate() {
        job?.cancel()
        job = null
        key = null
    }

    suspend fun join() {
        job?.join()
    }
}

internal class CanvasPreloader<T>(
    private val scope: CoroutineScope,
    private val load: suspend (SongItem) -> T,
) {
    val ready = MutableStateFlow<Map<String, T>>(emptyMap())
    private var currentId: String? = null
    private var targetIds = emptyList<String>()
    private var job: Job? = null
    private var generation = 0

    fun update(
        currentId: String?,
        next: SongItem?,
        previous: SongItem? = null,
        enabled: Boolean = true,
    ) {
        this.currentId = currentId
        val targets = listOfNotNull(next, previous).distinctBy { it.id }.filterNot { it.id == currentId }
        val ids = targets.map { it.id }
        ready.value = ready.value.filterKeys { it == currentId || it in ids }
        if (!enabled) {
            pause()
            return
        }
        if (targetIds == ids) return
        job?.cancel()
        val request = ++generation
        targetIds = ids
        job =
            scope.launchCanvasFetch {
                for (song in targets) {
                    if (song.id in ready.value) continue
                    launchCanvasFetch {
                        val result = load(song)
                        if (request == generation) ready.value = ready.value + (song.id to result)
                    }
                }
            }
    }

    fun pause() {
        generation++
        job?.cancel()
        targetIds = emptyList()
    }

    fun rememberCurrent(
        id: String,
        value: T,
    ) {
        if (id == currentId) ready.value = ready.value + (id to value)
    }

    fun forget(id: String) {
        ready.value -= id
    }

    fun clear() {
        generation++
        job?.cancel()
        currentId = null
        targetIds = emptyList()
        ready.value = emptyMap()
    }
}

internal fun PlaylistEntity.supportsDownloadPlaylistFilter(): Boolean {
    if (isLocal || browseId == null) return true
    val id = browseId.removePrefix("VL")
    return !id.equals("RDPN", true) && !id.equals("SE", true) && !id.startsWith("FE") && !id.isPodcastBrowseId()
}

data class DownloadPlaylistFilterState(
    val playlist: PlaylistEntity? = null,
    val exclude: Boolean = false,
    val songIds: Set<String>? = null,
    val failed: Boolean = false,
) {
    val loading: Boolean get() = playlist != null && songIds == null && !failed

    fun apply(songs: List<SongItem>): List<SongItem> {
        if (playlist == null) return songs
        val ids = songIds ?: return songs
        return songs.filter { (it.id in ids) != exclude }
    }
}

class DownloadPlaylistFilter(
    private val scope: CoroutineScope,
    private val localMembership: (String) -> Flow<Set<String>>,
    private val remoteMembership: suspend (String) -> Set<String>,
) {
    private val mutableState = MutableStateFlow(DownloadPlaylistFilterState())
    val state = mutableState.asStateFlow()
    private var loadJob: Job? = null
    private var revision = 0

    fun select(playlist: PlaylistEntity?) {
        loadJob?.cancel()
        val request = ++revision
        mutableState.value = DownloadPlaylistFilterState(playlist, exclude = state.value.exclude)
        if (playlist == null) return
        loadJob =
            scope.launch {
                try {
                    if (playlist.isLocal || playlist.browseId == null) {
                        localMembership(playlist.id).collect { ids ->
                            if (request == revision) mutableState.update { it.copy(songIds = ids) }
                        }
                    } else {
                        val ids = remoteMembership(playlist.browseId)
                        if (request == revision) mutableState.update { it.copy(songIds = ids) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (request == revision) mutableState.update { it.copy(songIds = null, failed = true) }
                }
            }
    }

    fun setExcluded(exclude: Boolean) {
        mutableState.update { it.copy(exclude = exclude) }
    }

    fun refresh() = select(state.value.playlist)
}

internal fun List<HomeSection>.needsHomeMoodsFallback(
    signedIn: Boolean,
    isFiltered: Boolean,
    continuation: String?,
): Boolean = signedIn && !isFiltered && continuation == null && none(HomeSection::isMoodAndGenresSection)

internal suspend fun List<HomeSection>.appendMissingHomeMoods(
    signedIn: Boolean,
    isFiltered: Boolean,
    continuation: String?,
    loadExplore: suspend () -> List<HomeSection>,
): List<HomeSection> {
    if (!needsHomeMoodsFallback(signedIn, isFiltered, continuation)) return this
    val moods =
        homeRequestResult(loadExplore)
            .getOrDefault(emptyList())
            .filter(HomeSection::isMoodAndGenresSection)
            .map { section -> section.copy(items = section.items.filterIsInstance<BrowseItem>()) }
    return if (moods.isEmpty()) this else this + mergeAndDeduplicateHomeSections(moods)
}

internal data class LibraryPresentationInput(
    val items: List<YTItem>,
    val filter: LibraryFilter?,
    val hiddenItemKeys: Set<HiddenLibraryItemKey>,
    val sortType: LibrarySortType,
    val sortDirection: SortDirection,
    val manualOrder: String,
    val contentFilterVersion: Int,
    val searchQuery: String,
    val contentMatchedSongs: List<SongItem>,
    val artistAliases: Map<String, String> = emptyMap(),
)

class LibraryPresentation(
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private var input: LibraryPresentationInput? = null
    private var items: List<YTItem>? = null

    internal fun cached(input: LibraryPresentationInput): List<YTItem>? = items.takeIf { this.input == input }

    internal suspend fun prepare(input: LibraryPresentationInput): List<YTItem> {
        cached(input)?.let { return it }
        val prepared =
            withContext(dispatcher) {
                val blockedContent = BlockedContent.snapshot()
                prepareLibraryItems(
                    BlockedContent.filterItems(input.items, blockedContent),
                    input.filter,
                    input.hiddenItemKeys,
                    input.sortType,
                    input.manualOrder,
                    input.sortDirection,
                    input.searchQuery,
                    BlockedContent.filterSongs(input.contentMatchedSongs, blockedContent),
                    input.artistAliases,
                )
            }
        this.input = input
        items = prepared
        return prepared
    }
}

data class LyricsUiState(
    val songId: String? = null,
    val lyrics: List<LyricsEntry> = emptyList(),
    val rawLyrics: String? = null,
    val songwriters: List<String> = emptyList(),
    val agents: Map<String, AgentInfo> = emptyMap(),
    val provider: String? = null,
    val queryTitle: String? = null,
    val queryArtist: String? = null,
    val timingOffsetMs: Int = 0,
    val isLoading: Boolean = false,
    val providerSearch: LyricsProviderSearch? = null,
    val manualAiTranslationEnabled: Boolean = false,
)

data class PlayerArtworkColors(
    val dominant: Color,
    val gradient: List<Color>,
)

interface PlayerPlatformServices {
    val supportsCanvasPreloading: Boolean get() = false

    val artworkVisible: Flow<Boolean> get() = flowOf(true)

    suspend fun extractArtworkColors(
        songId: String,
        thumbnailUrl: String,
    ): PlayerArtworkColors?

    fun onMemoryPressure(trim: () -> Unit) {}

    fun shareText(text: String)

    fun copyText(text: String): Boolean = false

    /** Returns null on platforms without a Spotify client. */
    suspend fun spotifyCanvas(
        title: String,
        artist: String,
        album: String?,
        durationMs: Long?,
        primaryArtist: String?,
    ): String?

    fun musicVideoCanvasHints(song: SongItem): ContentHints

    suspend fun cachedMusicVideoCanvas(
        songId: String,
        mode: YouTubeCanvasMode,
        quality: MusicVideoQuality,
    ): PlayerViewModel.MusicVideoCanvas? = null

    suspend fun prepareMusicVideoCanvas(
        songId: String,
        canvas: PlayerViewModel.MusicVideoCanvas,
        mode: YouTubeCanvasMode,
        quality: MusicVideoQuality,
        preload: Boolean,
    ): PlayerViewModel.MusicVideoCanvas = canvas

    suspend fun cachedAnimatedCover(
        songId: String,
        source: CanvasContentSource,
        resolution: AnimatedCoverResolution,
        tall: Boolean = false,
    ): String? = null

    suspend fun preloadAnimatedCover(
        songId: String,
        source: CanvasContentSource,
        url: String,
        tall: Boolean = false,
    ): String = url
}

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModel(
    private val playerConnection: PlayerSession,
    private val imageLoader: ImageLoader,
    private val platformContext: PlatformContext,
    private val platform: PlayerPlatformServices,
    private val lyricsRepository: LyricsRepository,
    private val animatedArtworkService: AnimatedArtworkService,
    private val musicVideoResolver: MusicVideoResolver,
    private val viewModelScope: CoroutineScope,
) {
    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()
    private val translationFailures = Channel<LyricsTranslationFailure>(Channel.BUFFERED)
    val lyricsTranslationFailures = translationFailures.receiveAsFlow()
    private var failedTranslationRequestId: Long? = null

    fun currentPositionMs(): Long = playerConnection.currentPositionMs()

    fun currentTrackKey(): String? = playerConnection.currentQueueEntry()?.let { "${it.song.id}#${it.key}" }

    val currentPosition: StateFlow<Long> = playerConnection.currentPosition
    val bufferedPosition: StateFlow<Long> = playerConnection.bufferedPosition
    val playbackSpeed: StateFlow<Float> = playerConnection.playbackSpeedFlow
    val isPlaybackLoading: StateFlow<Boolean> = playerConnection.isPlaybackLoading
    val wantsPlaybackState: StateFlow<Boolean> = playerConnection.wantsPlaybackState
    val progress: StateFlow<Float> = playerConnection.progress
    val bufferedProgress: StateFlow<Float> = playerConnection.bufferedProgress

    private val gradientColorsCache = linkedMapOf<String, PlayerArtworkColors>()
    private var lastProcessedSongId: String? = null
    private var lyricsFetchJob: Job? = null
    private val animatedCoverFetch = CanvasFetchRequest(viewModelScope)
    private val musicVideoCanvasFetch = CanvasFetchRequest(viewModelScope)
    private val canvasVisible = MutableStateFlow(false)
    private var counterpartFetchJob: Job? = null
    private var albumFetchJob: Job? = null
    private var retimeLyricsJob: Job? = null
    private var lyricsOffsetSaveJob: Job? = null
    private var lyricsRequestId = 0L
    private var lyricsRequestKey: String? = null
    private var lyricsRequestCacheOnly = false

    private val canvasPlaybackRecovery = CanvasPlaybackRecovery()
    private val canvasPreloader = CanvasPreloader(viewModelScope, ::preloadCanvas)

    init {
        platform.onMemoryPressure {
            gradientColorsCache.clear()
            canvasPreloader.clear()
        }
        combine(playerConnection.currentSong, SongMetadataState.revision) { song, _ ->
            song?.let(SongMetadataState::apply)
        }.onEach { song ->
            val isNewSong = song?.id != lastProcessedSongId
            if (isNewSong) {
                canvasPlaybackRecovery.reset()
                lastProcessedSongId = song?.id
                lyricsFetchJob?.cancel()
                _uiState.value.lyricsProviderSearch?.cancel()
                animatedCoverFetch.invalidate()
                musicVideoCanvasFetch.invalidate()
                counterpartFetchJob?.cancel()
                albumFetchJob?.cancel()
                retimeLyricsJob?.cancel()
                lyricsRequestId++
                lyricsRequestKey = null
            }

            val preloaded = canvasPreloader.ready.value[song?.id].takeIf { Settings.shared.isAnimatedArtworkAllowedOnNetwork() }
            val isSongLiked = song?.let { SongLikeState.isLiked(it.id) } ?: false
            val previousAlbumId = _uiState.value.currentSong?.albumId
            val newAlbumId = song?.album?.id
            val sameAlbum = isNewSong && newAlbumId != null && newAlbumId == previousAlbumId
            val previousAlbum = _uiState.value.currentSong?.album
            val previousSpotifyAnimatedCoverUrl =
                _uiState.value.currentSong
                    ?.spotifyAnimatedCoverUrl
                    .takeUnless { isNewSong }
            val previousAppleMusicAnimatedCoverUrl =
                _uiState.value.currentSong
                    ?.appleMusicAnimatedCoverUrl
                    .takeIf { !isNewSong || sameAlbum }
            val previousAppleMusicTallAnimatedCoverUrl =
                _uiState.value.currentSong
                    ?.appleMusicTallAnimatedCoverUrl
                    .takeIf { !isNewSong || sameAlbum }
            val previousMusicVideoCanvas =
                _uiState.value.currentSong
                    ?.musicVideoCanvas
                    .takeUnless { isNewSong }
            val previousCanvasState =
                _uiState.value.currentSong
                    ?.canvasState
                    .takeUnless { isNewSong } ?: CanvasArtworkState.NOT_REQUESTED
            _uiState.value =
                _uiState.value.copy(
                    isResourceLive = if (isNewSong) false else _uiState.value.isResourceLive,
                    isLiked = isSongLiked,
                    currentSong =
                        song?.let {
                            SongUiModel(
                                id = it.id,
                                title = it.title,
                                artists = it.artists,
                                thumbnail = it.thumbnail,
                                duration = it.duration.toDurationMillis(),
                                albumId = it.album?.id ?: previousAlbumId.takeUnless { isNewSong },
                                album = it.album?.name ?: previousAlbum.takeUnless { isNewSong },
                                isExplicit = it.isExplicit,
                                explicitness = it.artworkExplicitness,
                                isUploaded = it.isUploaded,
                                isLocal = it.isLocal,
                                isVideoSong = it.isVideoSong,
                                musicVideoType = it.musicVideoType,
                                isLiked = isSongLiked,
                                spotifyAnimatedCoverUrl = previousSpotifyAnimatedCoverUrl ?: preloaded?.spotifyAnimatedCoverUrl,
                                appleMusicAnimatedCoverUrl = previousAppleMusicAnimatedCoverUrl ?: preloaded?.appleMusicAnimatedCoverUrl,
                                appleMusicTallAnimatedCoverUrl =
                                    previousAppleMusicTallAnimatedCoverUrl ?: preloaded?.appleMusicTallAnimatedCoverUrl,
                                musicVideoCanvas = previousMusicVideoCanvas ?: preloaded?.musicVideoCanvas,
                                canvasState = preloaded?.canvasState ?: previousCanvasState,
                                pendingCanvasSources =
                                    if (isNewSong) {
                                        emptySet()
                                    } else {
                                        _uiState.value.currentSong
                                            ?.pendingCanvasSources
                                            .orEmpty()
                                    },
                            )
                        },
                    lyrics = if (isNewSong) emptyList() else _uiState.value.lyrics,
                    lyricsAgents = if (isNewSong) emptyMap() else _uiState.value.lyricsAgents,
                    lyricsSongwriters = if (isNewSong) emptyList() else _uiState.value.lyricsSongwriters,
                    lyricsMeta = if (isNewSong) null else _uiState.value.lyricsMeta,
                    rawLyrics = if (isNewSong) null else _uiState.value.rawLyrics,
                    rawLyricsProvider = if (isNewSong) null else _uiState.value.rawLyricsProvider,
                    lyricsUserSelected = !isNewSong && _uiState.value.lyricsUserSelected,
                    isLyricsLoading = if (isNewSong) false else _uiState.value.isLyricsLoading,
                    lyricsProvider = if (isNewSong) null else _uiState.value.lyricsProvider,
                    lyricsQueryTitle = if (isNewSong) null else _uiState.value.lyricsQueryTitle,
                    lyricsQueryArtist = if (isNewSong) null else _uiState.value.lyricsQueryArtist,
                    lyricsOffsetMs = if (isNewSong) 0 else _uiState.value.lyricsOffsetMs,
                    lyricsProviderSearch = if (isNewSong) null else _uiState.value.lyricsProviderSearch,
                    manualAiTranslationEnabled = if (isNewSong) false else _uiState.value.manualAiTranslationEnabled,
                    lyricsTranslationProgress = if (isNewSong) LyricsTranslationProgress() else _uiState.value.lyricsTranslationProgress,
                    mvVideoId = if (isNewSong) null else _uiState.value.mvVideoId,
                    mvPositionMap = if (isNewSong) null else _uiState.value.mvPositionMap,
                    mvLyricsRetimed = if (isNewSong) false else _uiState.value.mvLyricsRetimed,
                    counterpartTrackId = if (isNewSong) null else _uiState.value.counterpartTrackId,
                    isVideoAvailable =
                        if (isNewSong) {
                            song?.let {
                                it.isVideoSong || it.canSwitchToMusicVideo || it.isPodcast
                            } == true
                        } else {
                            _uiState.value.isVideoAvailable
                        },
                )
            if (isNewSong) {
                if (preloaded == null ||
                    (preloaded.spotifyAnimatedCoverUrl == null && preloaded.appleMusicAnimatedCoverUrl == null) ||
                    preloaded.canvasState == CanvasArtworkState.NOT_REQUESTED ||
                    preloaded.canvasState == CanvasArtworkState.LOADING ||
                    preloaded.pendingCanvasSources.any { it != CanvasContentSource.YOUTUBE_MUSIC_VIDEO }
                ) {
                    song?.let { fetchAnimatedCover(it, keepAppleCover = sameAlbum && previousAppleMusicAnimatedCoverUrl != null) }
                }
                if (preloaded?.musicVideoCanvas == null) song?.let { fetchMusicVideoCanvas(it) }
                song?.takeIf { it.isVideoSong }?.let { fetchCounterpart(it) }
                song?.takeIf { it.album?.id == null }?.let(::fetchAlbum)
            } else if (
                Settings.shared.isAnimatedArtworkOrCanvasEnabled &&
                previousSpotifyAnimatedCoverUrl == null &&
                previousAppleMusicAnimatedCoverUrl == null &&
                song != null
            ) {
                fetchAnimatedCover(song)
            }
        }.launchIn(viewModelScope)

        val likedIds =
            SongLikeState.likedSongIdsForDisplay
                .distinctUntilChanged()
                .flowOn(Dispatchers.Default)
                .shareIn(viewModelScope, SharingStarted.Eagerly, replay = 1)
        likedIds
            .onEach { ids ->
                val currentSong = _uiState.value.currentSong
                val liked = currentSong?.id in ids
                _uiState.value =
                    _uiState.value.copy(
                        isLiked = liked,
                        currentSong = currentSong?.takeIf { it.isLiked == liked } ?: currentSong?.copy(isLiked = liked),
                    )
            }.launchIn(viewModelScope)

        val artworkVisible = platform.artworkVisible.stateIn(viewModelScope, SharingStarted.Eagerly, false)
        viewModelScope.launch {
            combine(
                playerConnection.currentSong.map { it?.id to it?.thumbnail }.distinctUntilChanged(),
                snapshotFlow { Settings.shared.playerBackgroundStyle },
            ) { (id, thumbnail), style ->
                id to
                    thumbnail.takeIf {
                        style == PlayerBackgroundStyle.GRADIENT || style == PlayerBackgroundStyle.ANIMATED_GRADIENT
                    }
            }.distinctUntilChanged().collectLatestWhileVisible(artworkVisible) { (id, thumbnail) ->
                extractColors(id, thumbnail)
            }
        }
        viewModelScope.launch {
            combine(
                playerConnection.queueState,
                snapshotFlow { Settings.shared.maxImageCacheSize != 0 },
            ) { queue, cacheEnabled ->
                if (cacheEnabled && queue.currentIndex >= 0) {
                    queue.entries
                        .asSequence()
                        .drop(queue.currentIndex + 1)
                        .take(QUEUE_PRELOAD_COUNT)
                        .mapNotNull { it.song.thumbnail }
                        .toList()
                } else {
                    emptyList()
                }
            }.distinctUntilChanged().collectLatestWhileVisible(artworkVisible) { urls ->
                preloadUpcomingThumbnails(urls)
            }
        }

        playerConnection.isPlaying
            .onEach { isPlaying ->
                _uiState.value = _uiState.value.copy(isPlaying = isPlaying)
            }.launchIn(viewModelScope)

        playerConnection.duration
            .onEach { duration ->
                _uiState.value = _uiState.value.copy(duration = duration)
            }.launchIn(viewModelScope)

        playerConnection.canSkipNext
            .onEach { canSkipNext ->
                if (_uiState.value.canSkipNext != canSkipNext) {
                    _uiState.value = _uiState.value.copy(canSkipNext = canSkipNext)
                }
            }.launchIn(viewModelScope)

        playerConnection.currentPlaybackResource
            .onEach { resource ->
                val isLive = resource?.isLive == true
                if (_uiState.value.isResourceLive != isLive) {
                    _uiState.value = _uiState.value.copy(isResourceLive = isLive)
                }
            }.launchIn(viewModelScope)

        val queueItems =
            combine(
                playerConnection.queueState.map { it.entries }.distinctUntilChanged(),
                SongMetadataState.revision,
            ) { entries, _ -> entries }
                .mapLatest { entries ->
                    withContext(Dispatchers.Default) {
                        entries to
                            Triple(
                                entries.map { it.key },
                                entries.map { it.song.toQueueItemUiModel(isSuggested = false) },
                                entries.map { it.song.queueSourceTitle.isRecommendedQueueSource() },
                            )
                    }
                }.flowOn(Dispatchers.Default)
        var previousQueueItems: List<QueueItemUiModel>? = null
        combine(
            queueItems,
            playerConnection.queueState,
            likedIds,
        ) { (entries, presentation), state, ids ->
            if (entries != state.entries) return@combine
            val (keys, items, recommended) = presentation
            val index = state.currentIndex
            val previous = if (items === previousQueueItems) _uiState.value.queueItems else items
            val flagged = withContext(Dispatchers.Default) { updateQueueFlags(previous, recommended, index, ids) }
            previousQueueItems = items
            _uiState.value =
                _uiState.value.copy(
                    queueEntryKeys = keys,
                    queueItems = flagged,
                    currentQueueIndex = index,
                    playbackQueueSize = state.playbackQueueSize,
                    hasQueueContinuation = state.hasQueueContinuation,
                )
        }.launchIn(viewModelScope)

        var preloadOptions: List<Any>? = null
        combine(
            playerConnection.queueState,
            playerConnection.currentSong,
            playerConnection.repeatMode,
            canvasVisible,
            combine(
                snapshotFlow {
                    listOf(
                        Settings.shared.isCanvasEnabled,
                        Settings.shared.enableAnimatedCovers,
                        Settings.shared.canvasEnabledSources,
                        Settings.shared.musicVideoPlaybackEnabled,
                        Settings.shared.youtubeCanvasMode,
                        Settings.shared.youtubeCanvasQuality,
                        Settings.shared.animatedCoverResolution,
                        Settings.shared.playerThumbnailStyle == PlayerThumbnailStyle.FULLSCREEN,
                        Settings.shared.disableAnimatedArtworkOnMobileData,
                    )
                },
                PlaybackNetworkStateStore.state,
            ) { options, network -> options + Settings.shared.isAnimatedArtworkAllowedOnNetwork(network) },
        ) { queue, current, repeat, visible, options ->
            if (preloadOptions != options) {
                canvasPreloader.clear()
                preloadOptions = options
            }
            if (queue.entries
                    .getOrNull(queue.currentIndex)
                    ?.song
                    ?.id != current?.id
            ) {
                return@combine
            }
            val next =
                if (platform.supportsCanvasPreloading && Settings.shared.isAnimatedArtworkOrCanvasEnabled &&
                    Settings.shared.isAnimatedArtworkAllowedOnNetwork() && current != null
                ) {
                    queue.entries.getOrNull(queue.currentIndex + 1)?.song
                        ?: queue.entries
                            .firstOrNull()
                            ?.song
                            ?.takeIf { repeat == 2 }
                } else {
                    null
                }
            val previous =
                if (platform.supportsCanvasPreloading && Settings.shared.isAnimatedArtworkOrCanvasEnabled &&
                    Settings.shared.isAnimatedArtworkAllowedOnNetwork() && current != null
                ) {
                    queue.entries.getOrNull(queue.currentIndex - 1)?.song
                        ?: queue.entries
                            .lastOrNull()
                            ?.song
                            ?.takeIf { repeat == 2 }
                } else {
                    null
                }
            canvasPreloader.update(current?.id, next, previous, enabled = visible && repeat != 1)
            _uiState.value = _uiState.value.copy(nextCanvasSongId = next?.id, previousCanvasSongId = previous?.id)
            _uiState.value.currentSong
                ?.takeIf {
                    Settings.shared.isAnimatedArtworkAllowedOnNetwork() &&
                        (it.musicVideoCanvas != null || it.spotifyAnimatedCoverUrl != null || it.appleMusicAnimatedCoverUrl != null)
                }?.let { canvasPreloader.rememberCurrent(it.id, it) }
        }.launchIn(viewModelScope)
        _uiState
            .map { it.currentSong }
            .distinctUntilChanged()
            .onEach { song ->
                if (song != null && platform.supportsCanvasPreloading && Settings.shared.isAnimatedArtworkAllowedOnNetwork() &&
                    (song.musicVideoCanvas != null || song.spotifyAnimatedCoverUrl != null || song.appleMusicAnimatedCoverUrl != null)
                ) {
                    canvasPreloader.rememberCurrent(song.id, song)
                }
            }.launchIn(viewModelScope)
        canvasPreloader.ready
            .onEach { prepared ->
                _uiState.value = _uiState.value.copy(preloadedCanvases = prepared)
            }.launchIn(viewModelScope)

        playerConnection.isQueueLoading
            .onEach { isLoading ->
                _uiState.value = _uiState.value.copy(isQueueLoading = isLoading)
            }.launchIn(viewModelScope)

        playerConnection.queueTitle
            .onEach { queueTitle ->
                _uiState.value = _uiState.value.copy(queueTitle = queueTitle)
            }.launchIn(viewModelScope)

        playerConnection.queueChips
            .onEach { queueChips ->
                _uiState.value = _uiState.value.copy(queueChips = queueChips)
            }.launchIn(viewModelScope)

        playerConnection.repeatMode
            .onEach { repeatMode ->
                _uiState.value = _uiState.value.copy(repeatMode = repeatMode)
            }.launchIn(viewModelScope)

        playerConnection.shuffleModeEnabled
            .onEach { isShuffleOn ->
                _uiState.value = _uiState.value.copy(isShuffleOn = isShuffleOn)
            }.launchIn(viewModelScope)

        playerConnection.isVideoModeActive
            .onEach { isActive ->
                _uiState.value = _uiState.value.copy(isVideoModeActive = isActive)
                val currentSong = _uiState.value.currentSong
                if (currentSong != null) {
                    syncLyricsOffsetForVideoMode(currentSong.id, isActive)
                    retimeLyricsIfVideoModeActive(currentSong.id)
                }
            }.launchIn(viewModelScope)

        playerConnection.isVideoModeResolving
            .onEach { isResolving ->
                _uiState.value = _uiState.value.copy(isVideoModeResolving = isResolving)
            }.launchIn(viewModelScope)

        combine(
            snapshotFlow {
                listOf(
                    Settings.shared.isCanvasEnabled,
                    Settings.shared.enableAnimatedCovers,
                    Settings.shared.animatedCoverResolution,
                    Settings.shared.playerThumbnailStyle == PlayerThumbnailStyle.FULLSCREEN,
                    Settings.shared.canvasEnabledSources,
                    Settings.shared.musicVideoPlaybackEnabled,
                    Settings.shared.disableAnimatedArtworkOnMobileData,
                )
            },
            PlaybackNetworkStateStore.state,
        ) { options, network -> options to Settings.shared.isAnimatedArtworkAllowedOnNetwork(network) }
            .distinctUntilChanged()
            .onEach { (_, allowed) ->
                val current = _uiState.value.currentSong ?: return@onEach
                animatedCoverFetch.invalidate()
                musicVideoCanvasFetch.invalidate()
                _uiState.value =
                    _uiState.value.copy(
                        currentSong =
                            current.copy(
                                spotifyAnimatedCoverUrl = null,
                                appleMusicAnimatedCoverUrl = null,
                                appleMusicTallAnimatedCoverUrl = null,
                                musicVideoCanvas = null,
                                canvasState = CanvasArtworkState.NOT_REQUESTED,
                                pendingCanvasSources = emptySet(),
                            ),
                    )
                if (Settings.shared.isAnimatedArtworkOrCanvasEnabled && allowed) {
                    playerConnection.currentSong.value?.let(::fetchAnimatedCover)
                    playerConnection.currentSong.value?.let(::fetchMusicVideoCanvas)
                }
            }.launchIn(viewModelScope)

        snapshotFlow { Settings.shared.youtubeCanvasQuality to Settings.shared.youtubeCanvasMode }
            .distinctUntilChanged()
            .onEach {
                val current = _uiState.value.currentSong ?: return@onEach
                musicVideoCanvasFetch.invalidate()
                _uiState.value = _uiState.value.copy(currentSong = current.copy(musicVideoCanvas = null))
                playerConnection.currentSong.value?.let(::fetchMusicVideoCanvas)
            }.launchIn(viewModelScope)
    }

    private fun fetchAlbum(song: SongItem) {
        albumFetchJob =
            viewModelScope.launch {
                val album =
                    GlobalYouTubeRepository.instance.resolveSongAlbum(song)?.takeIf { !it.id.isNullOrBlank() }
                        ?: return@launch
                if (_uiState.value.currentSong?.id == song.id) {
                    _uiState.value =
                        _uiState.value.copy(
                            currentSong =
                                _uiState.value.currentSong?.copy(
                                    albumId = album.id,
                                    album = album.name,
                                ),
                        )
                    val enrichedSong = song.copy(album = album)
                    invalidateAnimatedCoverRequest(song.id)
                    fetchAnimatedCover(enrichedSong)
                }
            }
    }

    private fun fetchCounterpart(song: SongItem) {
        counterpartFetchJob?.cancel()
        counterpartFetchJob =
            viewModelScope.launch {
                if (song.isVideoSong) {
                    _uiState.value = _uiState.value.copy(isVideoAvailable = true)
                    val result = musicVideoResolver.resolveMusicTrack(song)
                    if (result is MusicTrackResult.Found && _uiState.value.currentSong?.id == song.id) {
                        val track = result.song
                        _uiState.value =
                            _uiState.value.copy(
                                counterpartTrackId = track.id,
                                mvVideoId = song.id,
                                mvPositionMap = result.positionMap?.reversed(),
                                currentSong =
                                    _uiState.value.currentSong?.copy(
                                        album = track.album?.name ?: _uiState.value.currentSong?.album,
                                        albumId = track.album?.id ?: _uiState.value.currentSong?.albumId,
                                    ),
                            )
                        val artworkSong = track.copy(id = song.id)
                        invalidateAnimatedCoverRequest(song.id)
                        fetchAnimatedCover(artworkSong)
                        if (!_uiState.value.isVideoModeActive) {
                            syncLyricsOffsetForVideoMode(song.id, false)
                        }
                    }
                    retimeLyricsIfVideoModeActive(song.id)
                }
            }
    }

    fun setCanvasVisible(visible: Boolean) {
        if (canvasVisible.value == visible) return
        canvasVisible.value = visible
        animatedCoverFetch.setVisible(visible)
        musicVideoCanvasFetch.setVisible(visible)
        if (!visible) canvasPreloader.pause()
        if (visible) {
            playerConnection.currentSong.value?.let { song ->
                fetchAnimatedCover(song)
                if (_uiState.value.currentSong?.musicVideoCanvas == null) fetchMusicVideoCanvas(song)
            }
        }
    }

    private fun invalidateAnimatedCoverRequest(songId: String) {
        if (_uiState.value.currentSong?.id != songId) return
        animatedCoverFetch.invalidate()
    }

    fun retryMusicVideoCanvas(
        songId: String,
        url: String,
    ) {
        if (!canvasVisible.value) return
        val current = _uiState.value.currentSong ?: return
        if (current.id != songId || current.musicVideoCanvas?.url != url) return
        val song = playerConnection.currentSong.value?.takeIf { it.id == songId } ?: return
        _uiState.value = _uiState.value.copy(currentSong = current.copy(musicVideoCanvas = null))
        canvasPreloader.forget(songId)
        fetchMusicVideoCanvas(song, failedResource = current.musicVideoCanvas.resource)
    }

    private fun fetchMusicVideoCanvas(
        song: SongItem,
        failedResource: PlaybackResource? = null,
    ) {
        if (!canvasVisible.value || !Settings.shared.isAnimatedArtworkAllowedOnNetwork()) return
        if (failedResource != null) musicVideoCanvasFetch.invalidate()
        musicVideoCanvasFetch
            .launch(song.id) {
                if (failedResource == null) canvasPlaybackRecovery.reset()
                _uiState.value =
                    _uiState.value.copy(
                        currentSong =
                            _uiState.value.currentSong?.let {
                                it.copy(pendingCanvasSources = it.pendingCanvasSources + CanvasContentSource.YOUTUBE_MUSIC_VIDEO)
                            },
                    )
                val canvas =
                    try {
                        if (failedResource == null) {
                            retryCanvasLookup { loadMusicVideoCanvas(song) }
                        } else {
                            canvasPlaybackRecovery.recover(
                                expired = failedResource.expiresAt?.let { it <= Clock.System.now() } == true,
                                reportFailure = {
                                    GlobalYouTubeRepository.streamResolver?.reportPlaybackFailure(
                                        videoId = failedResource.videoId,
                                        clientName = failedResource.clientName,
                                        responseCode = null,
                                        profileId = failedResource.profileId,
                                        hints = platform.musicVideoCanvasHints(song),
                                    )
                                },
                                refresh = {
                                    delay(5_000L)
                                    retryCanvasLookup { loadMusicVideoCanvas(song, refresh = true) }
                                },
                            )
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Logger.w("Canvas", "Music video Canvas lookup failed", error)
                        null
                    }
                if (_uiState.value.currentSong?.id == song.id) {
                    _uiState.value =
                        _uiState.value.copy(
                            currentSong =
                                _uiState.value.currentSong?.let {
                                    it.copy(
                                        musicVideoCanvas = canvas,
                                        pendingCanvasSources =
                                            it.pendingCanvasSources - CanvasContentSource.YOUTUBE_MUSIC_VIDEO,
                                    )
                                },
                        )
                }
            }
    }

    private suspend fun loadMusicVideoCanvas(
        song: SongItem,
        preload: Boolean = false,
        refresh: Boolean = false,
    ): MusicVideoCanvas? {
        if (!Settings.shared.isCanvasEnabled ||
            !Settings.shared.isAnimatedArtworkAllowedOnNetwork() ||
            !Settings.shared.musicVideoPlaybackEnabled ||
            CanvasContentSource.YOUTUBE_MUSIC_VIDEO !in CanvasContentSource.parseEnabled(Settings.shared.canvasEnabledSources)
        ) {
            return null
        }
        val songId = song.id
        val mode = Settings.shared.youtubeCanvasMode
        val quality = Settings.shared.youtubeCanvasQuality
        val cached = if (refresh) null else withContext(Dispatchers.IO) { platform.cachedMusicVideoCanvas(songId, mode, quality) }
        if (cached != null) return cached
        val resolved =
            withContext(Dispatchers.IO) {
                if (song.isVideoSong) {
                    MusicVideoResult.Found(
                        song.id,
                    )
                } else {
                    musicVideoResolver.resolveMusicVideo(song) as? MusicVideoResult.Found
                }
            } ?: return null
        val target =
            if (resolved.videoId == song.id) {
                song
            } else {
                withContext(Dispatchers.IO) { GlobalYouTubeRepository.instance.getSongMetadata(resolved.videoId) }
            } ?: return null
        PlaybackEventLog.info(
            PlaybackEventKind.RESOLVE,
            "Canvas resource requested.",
            videoId = target.id,
            details =
                mapOf(
                    "queueSongId" to songId,
                    "counterpartPositionMap" to (resolved.positionMap != null).toString(),
                    "canvasMode" to mode.name,
                    "refresh" to refresh.toString(),
                    "preload" to preload.toString(),
                ),
        )
        val resource =
            withContext(Dispatchers.IO) {
                val resolver = GlobalYouTubeRepository.streamResolver ?: return@withContext null
                val hints =
                    platform.musicVideoCanvasHints(target).let { hints ->
                        hints.copy(maxVideoHeight = quality.targetHeight ?: hints.maxVideoHeight)
                    }
                if (refresh) {
                    resolver.refresh(target.id, hints, AudioQuality.AUTO, sourceSong = target)
                } else {
                    resolver.resolve(target.id, hints, AudioQuality.AUTO, sourceSong = target)
                }
            }?.takeIf { it.hasVideo } ?: return null
        val canvas =
            withContext(Dispatchers.IO) {
                platform.prepareMusicVideoCanvas(
                    songId,
                    MusicVideoCanvas(
                        resource,
                        youtubeCanvasPlaybackClips(mode, resource),
                    ),
                    mode,
                    quality,
                    preload,
                )
            }
        return canvas
    }

    private fun fetchAnimatedCover(
        song: SongItem,
        keepAppleCover: Boolean = false,
    ) {
        if (!canvasVisible.value || !Settings.shared.isAnimatedArtworkAllowedOnNetwork()) return
        val enabledSources = activeCanvasSources().let { if (keepAppleCover) it - CanvasContentSource.APPLE_MUSIC else it }
        if (CanvasContentSource.SPOTIFY_CANVAS !in enabledSources && CanvasContentSource.APPLE_MUSIC !in enabledSources) return
        val artist = song.artists.joinToString(", ") { it.name }
        if (artist.isBlank()) return
        val requestKey =
            listOf(song.id, song.title, artist, song.album?.name, Settings.shared.animatedCoverResolution).joinToString("|")
        animatedCoverFetch
            .launch(requestKey) {
                val songId = song.id
                _uiState.value =
                    _uiState.value.copy(
                        currentSong =
                            _uiState.value.currentSong?.let {
                                it.copy(
                                    pendingCanvasSources =
                                        it.pendingCanvasSources + (enabledSources - CanvasContentSource.YOUTUBE_MUSIC_VIDEO),
                                    canvasState =
                                        if (it.spotifyAnimatedCoverUrl !=
                                            null
                                        ) {
                                            CanvasArtworkState.AVAILABLE
                                        } else {
                                            CanvasArtworkState.LOADING
                                        },
                                )
                            },
                    )

                loadAnimatedCovers(song, enabledSources) { source, url, tallUrl ->
                    val current = _uiState.value.currentSong?.takeIf { it.id == songId } ?: return@loadAnimatedCovers
                    if (source == CanvasContentSource.APPLE_MUSIC && keepAppleCover) return@loadAnimatedCovers
                    _uiState.value =
                        _uiState.value.copy(
                            currentSong =
                                current.copy(
                                    spotifyAnimatedCoverUrl =
                                        if (source ==
                                            CanvasContentSource.SPOTIFY_CANVAS
                                        ) {
                                            url
                                        } else {
                                            current.spotifyAnimatedCoverUrl
                                        },
                                    appleMusicAnimatedCoverUrl =
                                        if (source ==
                                            CanvasContentSource.APPLE_MUSIC
                                        ) {
                                            url
                                        } else {
                                            current.appleMusicAnimatedCoverUrl
                                        },
                                    appleMusicTallAnimatedCoverUrl =
                                        if (source == CanvasContentSource.APPLE_MUSIC) tallUrl else current.appleMusicTallAnimatedCoverUrl,
                                    canvasState =
                                        if (source == CanvasContentSource.SPOTIFY_CANVAS) {
                                            if (url != null) CanvasArtworkState.AVAILABLE else CanvasArtworkState.UNAVAILABLE
                                        } else {
                                            current.canvasState
                                        },
                                    pendingCanvasSources = current.pendingCanvasSources - source,
                                ),
                        )
                }
            }
    }

    private fun activeCanvasSources(): Set<CanvasContentSource> =
        CanvasContentSource.parseEnabled(Settings.shared.canvasEnabledSources).filterTo(mutableSetOf()) {
            it.isEnabled(Settings.shared.isCanvasEnabled, Settings.shared.enableAnimatedCovers)
        }

    private suspend fun loadAnimatedCovers(
        song: SongItem,
        enabledSources: Set<CanvasContentSource> = activeCanvasSources(),
        onResult: (CanvasContentSource, String?, String?) -> Unit = { _, _, _ -> },
    ): AnimatedCovers {
        if (!Settings.shared.isAnimatedArtworkAllowedOnNetwork()) return AnimatedCovers()
        val songId = song.id
        val artist = song.artists.joinToString(", ") { it.name }
        if (artist.isBlank()) return AnimatedCovers()
        val resolution = Settings.shared.animatedCoverResolution
        val appleId = appleCoverId(song)
        val wantsTall = Settings.shared.playerThumbnailStyle == PlayerThumbnailStyle.FULLSCREEN
        var appleTall: String? = null
        val (spotifyUrl, appleUrl) =
            loadCanvasSources(
                spotify = {
                    if (CanvasContentSource.SPOTIFY_CANVAS !in enabledSources) {
                        null
                    } else {
                        withContext(Dispatchers.IO) {
                            platform.cachedAnimatedCover(songId, CanvasContentSource.SPOTIFY_CANVAS, resolution)
                                ?: platform.spotifyCanvas(
                                    title = song.title,
                                    artist = artist,
                                    album = song.album?.name,
                                    durationMs = song.duration.toDurationMillis(),
                                    primaryArtist = song.artists.firstOrNull()?.name,
                                )
                        }
                    }
                },
                apple = {
                    if (CanvasContentSource.APPLE_MUSIC !in enabledSources) {
                        null
                    } else {
                        withContext(Dispatchers.IO) {
                            var square = platform.cachedAnimatedCover(appleId, CanvasContentSource.APPLE_MUSIC, resolution)
                            var tall =
                                if (wantsTall) {
                                    platform.cachedAnimatedCover(appleId, CanvasContentSource.APPLE_MUSIC, resolution, tall = true)
                                } else {
                                    null
                                }
                            if (square == null || (wantsTall && tall == null)) {
                                val fetched =
                                    animatedArtworkService.fetchAnimatedCover(
                                        song.title,
                                        artist,
                                        song.album?.name,
                                        song.artworkExplicitness,
                                    )
                                square = square ?: fetched?.url
                                tall = tall ?: fetched?.tallUrl.takeIf { wantsTall }
                            }
                            appleTall = tall
                            square
                        }
                    }
                },
                onResult = { source, url -> onResult(source, url, appleTall.takeIf { source == CanvasContentSource.APPLE_MUSIC }) },
            )
        return AnimatedCovers(spotifyUrl, appleUrl, appleTall)
    }

    private fun appleCoverId(song: SongItem): String = song.album?.id ?: song.id

    private class AnimatedCovers(
        val spotify: String? = null,
        val apple: String? = null,
        val appleTall: String? = null,
    )

    private suspend fun preloadCanvas(song: SongItem): SongUiModel {
        animatedCoverFetch.join()
        musicVideoCanvasFetch.join()
        val musicVideo =
            try {
                loadMusicVideoCanvas(song, preload = true)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Logger.w("Canvas", "Canvas preload failed", error)
                null
            }
        val covers = loadAnimatedCovers(song)
        val spotify =
            covers.spotify?.let {
                withContext(Dispatchers.IO) { platform.preloadAnimatedCover(song.id, CanvasContentSource.SPOTIFY_CANVAS, it) }
            }
        val apple =
            covers.apple?.let {
                withContext(Dispatchers.IO) { platform.preloadAnimatedCover(appleCoverId(song), CanvasContentSource.APPLE_MUSIC, it) }
            }
        val appleTall =
            covers.appleTall?.let {
                withContext(Dispatchers.IO) {
                    platform.preloadAnimatedCover(appleCoverId(song), CanvasContentSource.APPLE_MUSIC, it, tall = true)
                }
            }
        return SongUiModel(
            id = song.id,
            title = song.title,
            artists = song.artists,
            thumbnail = song.thumbnail,
            duration = song.duration.toDurationMillis(),
            isLocal = song.isLocal,
            spotifyAnimatedCoverUrl = spotify,
            appleMusicAnimatedCoverUrl = apple,
            appleMusicTallAnimatedCoverUrl = appleTall,
            musicVideoCanvas = musicVideo,
            canvasState = if (covers.spotify != null) CanvasArtworkState.AVAILABLE else CanvasArtworkState.UNAVAILABLE,
        )
    }

    @OptIn(ExperimentalCoilApi::class)
    private suspend fun preloadUpcomingThumbnails(urls: List<String>) =
        coroutineScope {
            urls
                .map { url ->
                    async {
                        val request =
                            ImageRequest
                                .Builder(platformContext)
                                .data(url)
                                .size(256)
                                .memoryCachePolicy(CachePolicy.DISABLED)
                                .decoderFactory(BlackholeDecoder.Factory())
                                .build()
                        imageLoader.execute(request)
                    }
                }.awaitAll()
        }

    private suspend fun extractColors(
        songId: String?,
        thumbnailUrl: String?,
    ) {
        if (songId == null || thumbnailUrl == null) {
            _uiState.value =
                _uiState.value.copy(
                    dominantColor = DefaultThemeColor,
                    gradientColors = createDefaultGradient(DefaultThemeColor),
                )
            return
        }

        val cached = gradientColorsCache.remove(thumbnailUrl)?.also { gradientColorsCache[thumbnailUrl] = it }
        val colors =
            cached ?: try {
                platform.extractArtworkColors(songId, thumbnailUrl)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
        currentCoroutineContext().ensureActive()
        if (colors != null) {
            gradientColorsCache[thumbnailUrl] = colors
            while (gradientColorsCache.size > 32) gradientColorsCache.remove(gradientColorsCache.keys.first())
        }
        if (playerConnection.currentSong.value?.let { it.id == songId && it.thumbnail == thumbnailUrl } != true) return
        _uiState.value =
            _uiState.value.copy(
                dominantColor = colors?.dominant ?: DefaultThemeColor,
                gradientColors = colors?.gradient ?: createDefaultGradient(DefaultThemeColor),
            )
    }

    private fun createDefaultGradient(color: Color): List<Color> =
        listOf(
            color,
            color.copy(
                red = (color.red * 0.6f).coerceAtLeast(0f),
                green = (color.green * 0.6f).coerceAtLeast(0f),
                blue = (color.blue * 0.6f).coerceAtLeast(0f),
            ),
            Color.Black,
        )

    fun togglePlayPause() {
        playerConnection.togglePlayPause()
    }

    fun next() {
        playerConnection.skipToNext()
    }

    fun previous() {
        playerConnection.skipToPrevious()
    }

    fun playQueueEntry(entryKey: Long) {
        playerConnection.skipToQueueEntry(entryKey)
    }

    fun seekTo(
        progress: Float,
        durationMs: Long,
        songId: String?,
    ): Boolean {
        if (!progress.isFinite() || durationMs <= 0L || durationMs != playerConnection.duration.value ||
            songId != playerConnection.currentSong.value?.id
        ) {
            return false
        }
        val position = (progress.coerceIn(0f, 1f).toDouble() * durationMs).toLong()
        playerConnection.seekTo(
            position,
            PlaybackSeekSource("seek_bar", mapOf("fraction" to progress.toString(), "durationMs" to durationMs.toString())),
        )
        return true
    }

    fun seekToPosition(positionMs: Long) = seekToPosition(positionMs, PlaybackSeekSource.Other)

    fun seekToPosition(
        positionMs: Long,
        source: PlaybackSeekSource,
    ) {
        playerConnection.seekTo(positionMs, source)
    }

    fun seekBy(deltaMs: Long) {
        val duration = _uiState.value.duration
        playerConnection.seekTo(
            computeSeekTarget(playerConnection.currentPositionMs(), duration, deltaMs),
            PlaybackSeekSource("player_skip", mapOf("deltaMs" to deltaMs.toString())),
        )
    }

    fun retry() {
        _uiState.value = _uiState.value.copy(error = null)
        if (!_uiState.value.isPlaying) {
            playerConnection.togglePlayPause()
        }
    }

    fun toggleLike() {
        val currentSong = playerConnection.currentSong.value ?: return
        val newIsLiked = SongLikeState.toggleLike(currentSong)

        _uiState.value =
            _uiState.value.copy(
                isLiked = newIsLiked,
                currentSong = _uiState.value.currentSong?.copy(isLiked = newIsLiked),
                queueItems =
                    _uiState.value.queueItems.map { item ->
                        if (item.id == currentSong.id) item.copy(isLiked = newIsLiked) else item
                    },
            )
    }

    fun toggleLikeQueueEntry(entryKey: Long) {
        toggleLikeQueueSong(playerConnection.queueSong(entryKey) ?: return)
    }

    private fun toggleLikeQueueSong(song: SongItem) {
        val liked = SongLikeState.toggleLike(song)
        _uiState.value =
            _uiState.value.copy(
                isLiked = if (_uiState.value.currentSong?.id == song.id) liked else _uiState.value.isLiked,
                currentSong =
                    _uiState.value.currentSong?.let { current ->
                        if (current.id == song.id) current.copy(isLiked = liked) else current
                    },
                queueItems =
                    _uiState.value.queueItems.map { item ->
                        if (item.id == song.id) item.copy(isLiked = liked) else item
                    },
            )
    }

    fun likeQueueEntries(entryKeys: Set<Long>) {
        likeQueueSongs(playerConnection.queueSongs(entryKeys))
    }

    private fun likeQueueSongs(songs: List<SongItem>) {
        val uniqueSongs = songs.distinctBy { it.id }
        SongLikeState.addLikes(uniqueSongs)
        val likedIds = uniqueSongs.mapTo(mutableSetOf()) { it.id }
        _uiState.value =
            _uiState.value.copy(
                isLiked =
                    _uiState.value.currentSong
                        ?.id
                        ?.let(SongLikeState::isLiked) == true,
                currentSong =
                    _uiState.value.currentSong?.let { current ->
                        if (current.id in likedIds) current.copy(isLiked = true) else current
                    },
                queueItems =
                    _uiState.value.queueItems.map { item ->
                        if (item.id in likedIds) item.copy(isLiked = true) else item
                    },
            )
    }

    fun startRadio(song: SongItem) {
        playerConnection.startRadio(song)
    }

    fun selectQueueChip(chipId: String) {
        playerConnection.selectQueueChip(chipId)
    }

    fun addToQueue(song: SongItem) {
        playerConnection.addToQueue(song)
    }

    fun addQueueEntry(entryKey: Long) {
        playerConnection.addQueueEntry(entryKey)
    }

    fun setLyricsExpanded(expanded: Boolean) {
        _uiState.value = _uiState.value.copy(isLyricsExpanded = expanded)
    }

    fun setLyricsVisible(visible: Boolean) {
        _uiState.value =
            _uiState.value.copy(
                isLyricsVisible = visible,
                isLyricsExpanded = if (visible) _uiState.value.isLyricsExpanded else false,
                isQueueVisible = if (visible) false else _uiState.value.isQueueVisible,
            )
    }

    fun setQueueVisible(visible: Boolean) {
        _uiState.value =
            _uiState.value.copy(
                isQueueVisible = visible,
                isLyricsVisible = if (visible) false else _uiState.value.isLyricsVisible,
                isLyricsExpanded = if (visible) false else _uiState.value.isLyricsExpanded,
            )
    }

    fun setSubtitleActive(active: Boolean) {
        _uiState.value = _uiState.value.copy(isSubtitleActive = active)
    }

    fun shareSong() {
        val song = _uiState.value.currentSong ?: return
        platform.shareText(ShareUrls.song(song.id))
    }

    fun shareSong(song: SongItem) {
        platform.shareText(ShareUrls.song(song.id))
    }

    fun copySongLink(): String? {
        val song = _uiState.value.currentSong ?: return null
        return copySongLink(song.id)
    }

    fun copySongLink(song: SongItem): String? = copySongLink(song.id)

    private fun copySongLink(songId: String): String? {
        val url = ShareUrls.song(songId)
        return url.takeIf { platform.copyText(it) }
    }

    fun toggleShuffle() {
        playerConnection.toggleShuffle()
    }

    fun changeMusicVideoResolution(quality: MusicVideoQuality) {
        playerConnection.changeMusicVideoResolution(quality)
    }

    fun toggleVideoMode() {
        playerConnection.toggleVideoMode()
    }

    fun setVideoMode(wantVideo: Boolean) {
        playerConnection.setVideoMode(wantVideo)
    }

    fun toggleFullscreen() {
        _uiState.value = _uiState.value.copy(isFullscreen = !_uiState.value.isFullscreen)
    }

    fun setFullscreen(isFullscreen: Boolean) {
        if (_uiState.value.isFullscreen != isFullscreen) {
            _uiState.value = _uiState.value.copy(isFullscreen = isFullscreen)
        }
    }

    fun toggleRepeat() {
        playerConnection.cycleRepeatMode()
    }

    fun removeQueueEntry(entryKey: Long) = playerConnection.removeQueueEntry(entryKey)

    fun removeQueueEntries(entryKeys: Set<Long>) = playerConnection.removeQueueEntries(entryKeys)

    fun pendingQueueRemovals(): List<QueueRemoval> = playerConnection.pendingQueueRemovals()

    fun discardQueueUndo(removals: List<QueueRemoval>) {
        playerConnection.discardQueueUndo(removals)
    }

    fun restoreQueueItems(removals: List<QueueRemoval>) {
        playerConnection.restoreQueueItems(removals)
    }

    fun moveQueueEntry(
        fromEntryKey: Long,
        toEntryKey: Long,
    ): Boolean = playerConnection.moveQueueEntry(fromEntryKey, toEntryKey)

    fun reorderQueueEntries(entryKeys: List<Long>): Boolean = playerConnection.reorderQueueEntries(entryKeys)

    fun playNextQueueEntry(entryKey: Long) {
        playerConnection.playNextQueueEntry(entryKey)
    }

    fun blockCurrentArtist() {
        val song = playerConnection.currentSong.value ?: return
        val artist = song.artists.firstOrNull { it.id != null } ?: return
        BlockedContent.blockArtist(artist)
        artist.id?.let(playerConnection::blockArtist)
    }

    fun toggleDislikeCurrentSong() {
        val song = playerConnection.currentSong.value ?: return
        playerConnection.toggleDislike(song)
        val isLiked = SongLikeState.isLiked(song.id)
        _uiState.value =
            _uiState.value.copy(
                isLiked = if (_uiState.value.currentSong?.id == song.id) isLiked else _uiState.value.isLiked,
                currentSong =
                    _uiState.value.currentSong?.let { current ->
                        if (current.id == song.id) current.copy(isLiked = isLiked) else current
                    },
                queueItems =
                    _uiState.value.queueItems.map { item ->
                        if (item.id == song.id) item.copy(isLiked = isLiked) else item
                    },
            )
    }

    fun getQueueSong(entryKey: Long): SongItem? = playerConnection.queueSong(entryKey)

    fun getQueueSongs(entryKeys: Set<Long>): List<SongItem> = playerConnection.queueSongs(entryKeys)

    suspend fun prefetchLyrics(song: QueueItemUiModel) {
        try {
            lyricsFetchJob?.join()
            lyricsRepository.getLyrics(
                videoId = song.id,
                title = song.title,
                artist = song.artists,
                duration = song.duration,
                preferVideoProviders = isLiveLyricsVideo(song.musicVideoType, song.title),
            )
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
        }
    }

    fun loadLyrics(
        song: SongUiModel,
        skipCache: Boolean = false,
        forceAiTranslation: Boolean = false,
        cacheOnly: Boolean = false,
    ) {
        loadLyrics(
            songId = song.id,
            title = song.title,
            artist = song.artists.joinToString { it.name },
            duration = song.duration,
            album = song.album,
            skipCache = skipCache,
            forceAiTranslation = forceAiTranslation,
            cacheOnly = cacheOnly,
            preferVideoProviders = isLiveLyricsVideo(song.musicVideoType, song.title),
        )
    }

    fun loadLyrics(
        songId: String,
        title: String,
        artist: String = "",
        duration: Long? = null,
        album: String? = null,
        skipCache: Boolean = false,
        forceAiTranslation: Boolean = false,
        preferVideoProviders: Boolean = false,
        isCustomQuery: Boolean = false,
        cacheOnly: Boolean = false,
    ) {
        val requestKey =
            "$songId\u0000$title\u0000$artist\u0000$isCustomQuery\u0000$forceAiTranslation\u0000" +
                "${Settings.shared.lyricsProviderOrder}\u0000${Settings.shared.lyricsEnabledProviders}\u0000" +
                "${Settings.shared.lyricsYoutubeCaptionsEnabled}\u0000${Settings.shared.preferWordSyncedLyrics}"
        if (!skipCache && lyricsRequestKey == requestKey && (cacheOnly || !lyricsRequestCacheOnly)) return
        lyricsRequestKey = requestKey
        lyricsRequestCacheOnly = cacheOnly
        val requestId = ++lyricsRequestId
        val previousFetchJob = lyricsFetchJob
        val previousRetimeJob = retimeLyricsJob
        previousFetchJob?.cancel()
        previousRetimeJob?.cancel()
        _uiState.value =
            _uiState.value.copy(
                lyricsQueryTitle = title,
                lyricsQueryArtist = artist,
                lyricsTranslationProgress = LyricsTranslationProgress(),
            )
        lyricsFetchJob =
            viewModelScope.launch {
                previousFetchJob?.join()
                previousRetimeJob?.join()
                if (!isCurrentLyricsRequest(songId, requestId)) return@launch
                _uiState.value = _uiState.value.copy(isLyricsLoading = skipCache || _uiState.value.lyrics.isEmpty())
                var loaded = false
                try {
                    val currentSong = _uiState.value.currentSong
                    val isVideo =
                        !isCustomQuery &&
                            (
                                currentSong?.isVideoSong == true ||
                                    (_uiState.value.isVideoModeActive && playerConnection.retimeLyricsOnVideoMode)
                            )
                    val resolvedDuration =
                        if (isCustomQuery) {
                            null
                        } else {
                            duration?.takeIf { it > 0L }
                                ?: _uiState.value
                                    .takeIf { it.currentSong?.id == songId }
                                    ?.duration
                                    ?.takeIf { it > 0L }
                        }
                    val resolvedAlbum = album.takeUnless { isCustomQuery }
                    val publicationContext = currentCoroutineContext()
                    val activeOffsetVideoId = resolveActiveLyricsOffsetVideoId(songId)
                    val lyricsOffsetMs = lyricsRepository.getLyricsOffset(activeOffsetVideoId)

                    var publishedResult: LyricsWithProvider? = null
                    var publishedDocument: MlxDocument? = null

                    suspend fun publishLyrics(result: LyricsWithProvider?): MlxDocument? {
                        if (result != null && result == publishedResult) return publishedDocument
                        if (!isCurrentLyricsRequest(songId, requestId)) return null
                        val rawLyrics = result?.lyrics
                        val (lyricsDoc, parsedLyrics) =
                            withContext(Dispatchers.Default) {
                                val doc = rawLyrics?.let(LyricsUtils::parseMlxDocument)
                                val lines = doc?.lines ?: rawLyrics?.let(LyricsUtils::parseLyrics).orEmpty()
                                doc to lines
                            }
                        if (skipCache && parsedLyrics.isEmpty() && _uiState.value.lyrics.isNotEmpty()) return null
                        var published = false

                        fun publishEntries(entries: List<LyricsEntry>) {
                            if (!isCurrentLyricsRequest(songId, requestId)) return
                            if (published) {
                                if (!_uiState.value.mvLyricsRetimed) _uiState.value = _uiState.value.copy(lyrics = entries)
                                return
                            }
                            published = true
                            publishedResult = result
                            publishedDocument = lyricsDoc
                            retimeLyricsJob?.cancel()
                            _uiState.value =
                                _uiState.value.copy(
                                    lyrics = entries,
                                    lyricsAgents = lyricsDoc?.agents ?: emptyMap(),
                                    lyricsSongwriters = lyricsDoc?.song?.songwriters.orEmpty(),
                                    lyricsMeta = lyricsDoc?.meta,
                                    rawLyrics = rawLyrics,
                                    rawLyricsProvider = result?.provider,
                                    lyricsUserSelected = result?.isUserSelected == true,
                                    lyricsProvider = lyricsProviderLabel(result?.provider, lyricsDoc),
                                    lyricsOffsetMs = if (loaded) _uiState.value.lyricsOffsetMs else lyricsOffsetMs,
                                    isLyricsLoading = skipCache || entries.isEmpty(),
                                    manualAiTranslationEnabled = forceAiTranslation,
                                    mvLyricsRetimed = false,
                                )
                            loaded = entries.isNotEmpty()
                        }
                        val enriched =
                            enrichLyrics(
                                songId,
                                parsedLyrics,
                                requestId,
                                forceAiTranslation,
                                allowRemoteTranslation = false,
                                onDictionaryPreparation = {
                                    if (!published && _uiState.value.lyrics.isEmpty()) publishEntries(parsedLyrics)
                                },
                            )
                        publishEntries(enriched)
                        return lyricsDoc
                    }
                    val onLyricsAvailable: suspend (LyricsWithProvider) -> Unit = { candidate ->
                        withContext(publicationContext) { publishLyrics(candidate) }
                    }
                    val result =
                        withContext(Dispatchers.Default) {
                            if (cacheOnly) {
                                lyricsRepository.getCachedLyrics(songId, isVideoContext = isVideo)
                            } else {
                                lyricsRepository.getLyrics(
                                    videoId = songId,
                                    title = title,
                                    artist = artist,
                                    duration = resolvedDuration,
                                    album = resolvedAlbum,
                                    skipCache = skipCache,
                                    onLyricsAvailable = onLyricsAvailable,
                                    isVideoContext = isVideo,
                                    preferVideoProviders =
                                        !isCustomQuery && (preferVideoProviders || isLiveLyricsVideo(currentSong?.musicVideoType, title)),
                                    ignoreVideoIdentity = isCustomQuery,
                                )
                            }
                        }
                    val lyricsDoc = publishLyrics(result)
                    if (cacheOnly) return@launch
                    val parsedLyrics =
                        lyricsDoc?.lines
                            ?: withContext(Dispatchers.Default) { result?.lyrics?.let(LyricsUtils::parseLyrics) }.orEmpty()
                    val mlxSongwriters = lyricsDoc?.song?.songwriters.orEmpty()
                    if (!isCurrentLyricsRequest(songId, requestId)) return@launch
                    if (mlxSongwriters.isEmpty()) {
                        launch {
                            val ytWriters = lyricsRepository.getSongwriters(songId)
                            if (isCurrentLyricsRequest(songId, requestId) && ytWriters.isNotEmpty()) {
                                _uiState.value = _uiState.value.copy(lyricsSongwriters = ytWriters)
                            }
                        }
                    }
                    if (parsedLyrics.isEmpty()) return@launch

                    val enrichedLyrics = enrichLyrics(songId, parsedLyrics, requestId, forceAiTranslation)
                    if (!isCurrentLyricsRequest(songId, requestId)) return@launch
                    if (enrichedLyrics != parsedLyrics && !_uiState.value.mvLyricsRetimed) {
                        _uiState.value =
                            _uiState.value.copy(
                                lyrics = enrichedLyrics,
                            )
                    }

                    retimeLyricsIfVideoModeActive(songId, forceAiTranslation, requestId, skipCache)
                } finally {
                    if (isCurrentLyricsRequest(songId, requestId)) {
                        if (!loaded) lyricsRequestKey = null
                        _uiState.value = _uiState.value.copy(isLyricsLoading = false)
                    }
                }
            }
    }

    fun setManualLyricsTranslation(enabled: Boolean) {
        val state = _uiState.value
        val songId = state.currentSong?.id ?: return
        if (state.lyrics.isEmpty()) return
        lyricsRequestCacheOnly = false
        val requestId = ++lyricsRequestId
        val previousFetchJob = lyricsFetchJob
        val previousRetimeJob = retimeLyricsJob
        previousFetchJob?.cancel()
        previousRetimeJob?.cancel()
        _uiState.value = state.copy(manualAiTranslationEnabled = enabled, lyricsTranslationProgress = LyricsTranslationProgress())
        lyricsFetchJob =
            viewModelScope.launch {
                previousFetchJob?.join()
                previousRetimeJob?.join()
                if (!isCurrentLyricsRequest(songId, requestId)) return@launch
                try {
                    val enriched = enrichLyrics(songId, state.lyrics, requestId, forceAiTranslation = enabled)
                    if (isCurrentLyricsRequest(songId, requestId)) {
                        _uiState.value = _uiState.value.copy(lyrics = enriched)
                    }
                } finally {
                    if (isCurrentLyricsRequest(songId, requestId)) _uiState.value = _uiState.value.copy(isLyricsLoading = false)
                }
            }
    }

    private fun isCurrentLyricsRequest(
        songId: String,
        requestId: Long,
    ): Boolean = requestId == lyricsRequestId && _uiState.value.currentSong?.id == songId

    private fun retimeLyricsIfVideoModeActive(
        songId: String,
        forceAiTranslation: Boolean = _uiState.value.manualAiTranslationEnabled,
        requestId: Long = lyricsRequestId,
        skipCache: Boolean = false,
    ) {
        if (lyricsRequestCacheOnly || !isCurrentLyricsRequest(songId, requestId)) return
        val currentSong = _uiState.value.currentSong ?: return
        val rawLyrics = _uiState.value.rawLyrics ?: return
        val isVideoContext = (_uiState.value.isVideoModeActive && playerConnection.retimeLyricsOnVideoMode) || currentSong.isVideoSong
        val isUserSelected = _uiState.value.lyricsUserSelected
        retimeLyricsJob?.cancel()
        if (isUserSelected && currentSong.isVideoSong) return

        Logger.d(
            TAG,
            "[LyricsRetimer] retimeLyricsIfVideoModeActive: songId=$songId, isVideoContext=$isVideoContext, " +
                "isVideoModeActive=${_uiState.value.isVideoModeActive}, isVideoSong=${currentSong.isVideoSong}, " +
                "alreadyRetimed=${_uiState.value.mvLyricsRetimed}",
        )

        if (!isVideoContext) {
            if (_uiState.value.mvLyricsRetimed && !currentSong.isVideoSong) {
                Logger.d(
                    TAG,
                    "[LyricsRetimer] restoring original studio lyrics timing for $songId",
                )
                retimeLyricsJob =
                    viewModelScope.launch {
                        val lyricsDoc =
                            withContext(Dispatchers.Default) {
                                LyricsUtils.parseMlxDocument(rawLyrics)
                            } ?: return@launch
                        val parsedLyrics = lyricsDoc.lines
                        val enrichedLyrics =
                            enrichLyrics(songId, parsedLyrics, requestId, forceAiTranslation)
                        currentCoroutineContext().ensureActive()
                        if (isCurrentLyricsRequest(songId, requestId)) {
                            _uiState.value =
                                _uiState.value.copy(
                                    lyrics = enrichedLyrics,
                                    lyricsProvider = lyricsProviderLabel(_uiState.value.rawLyricsProvider, lyricsDoc),
                                    lyricsMeta = lyricsDoc.meta,
                                    lyricsAgents = lyricsDoc.agents,
                                    lyricsSongwriters =
                                        lyricsDoc.song.songwriters.takeIf { it.isNotEmpty() } ?: _uiState.value.lyricsSongwriters,
                                    mvLyricsRetimed = false,
                                )
                        }
                    }
            }
            return
        }

        retimeLyricsJob =
            viewModelScope.launch {
                val lyricsDoc =
                    withContext(Dispatchers.Default) {
                        LyricsUtils.parseMlxDocument(rawLyrics)
                    } ?: return@launch
                if (lyricsDoc.meta.ignoreRetiming) {
                    Logger.d(TAG, "[LyricsRetimer] skipping retiming because ignoreRetiming is true")
                    return@launch
                }
                var positionMap = _uiState.value.mvPositionMap
                if (positionMap == null && _uiState.value.mvVideoId == null && !currentSong.isVideoSong) {
                    val resolved = runCatching { musicVideoResolver.resolveMusicVideo(currentSong.toSongItem()) }.getOrNull()
                    if (resolved is MusicVideoResult.Found) {
                        positionMap = resolved.positionMap
                        if (isCurrentLyricsRequest(songId, requestId)) {
                            _uiState.value =
                                _uiState.value.copy(
                                    mvVideoId = resolved.videoId,
                                    mvPositionMap = resolved.positionMap,
                                )
                            if (_uiState.value.isVideoModeActive) {
                                syncLyricsOffsetForVideoMode(songId, true)
                            }
                        }
                    }
                }

                val videoId =
                    if (currentSong.isVideoSong) {
                        currentSong.id
                    } else {
                        _uiState.value.mvVideoId ?: currentSong.id
                    }
                val videoLyrics =
                    if (isUserSelected) {
                        null
                    } else {
                        lyricsRepository.getVideoSpecificLyrics(
                            videoId = videoId,
                            title = currentSong.title,
                            artist = currentSong.artists.joinToString { it.name },
                            duration = currentSong.duration,
                            album = currentSong.album,
                            skipCache = skipCache,
                        )
                    }
                val videoLyricsDoc =
                    videoLyrics?.let { result ->
                        withContext(Dispatchers.Default) { LyricsUtils.parseMlxDocument(result.lyrics) }
                    }
                if (videoLyrics != null && videoLyricsDoc?.lines?.isNotEmpty() == true &&
                    (
                        videoLyrics.isUserSelected || isLocalLyricsProvider(videoLyrics.provider) ||
                            (videoLyrics.lyrics == rawLyrics && videoLyrics.provider == _uiState.value.rawLyricsProvider) ||
                            prefersLyrics(videoLyrics, LyricsWithProvider(rawLyrics, _uiState.value.rawLyricsProvider.orEmpty()))
                    )
                ) {
                    val enrichedVideoLyrics = enrichLyrics(songId, videoLyricsDoc.lines, requestId, forceAiTranslation)
                    currentCoroutineContext().ensureActive()
                    if (isCurrentLyricsRequest(songId, requestId)) {
                        _uiState.value =
                            _uiState.value.copy(
                                lyrics = enrichedVideoLyrics,
                                lyricsAgents = videoLyricsDoc.agents,
                                lyricsSongwriters =
                                    videoLyricsDoc.song.songwriters.takeIf { it.isNotEmpty() } ?: _uiState.value.lyricsSongwriters,
                                lyricsProvider = lyricsProviderLabel(videoLyrics.provider, videoLyricsDoc),
                                lyricsMeta = videoLyricsDoc.meta,
                                mvLyricsRetimed = true,
                            )
                    }
                    Logger.d(TAG, "[LyricsRetimer] using video-specific lyrics from ${videoLyrics.provider} for $videoId")
                    return@launch
                }

                if (lyricsTimingKind(lyricsDoc.lines) == LyricsTimingKind.UNSYNCED) return@launch

                val mapRetimedDoc =
                    positionMap?.let {
                        Logger.d(
                            TAG,
                            "[LyricsRetimer] applying CounterpartPositionMap",
                        )
                        withContext(Dispatchers.Default) {
                            MusicVideoLyricsRetimer.retimeLyricsWithPositionMap(lyricsDoc, it)
                        }
                    }

                if (mapRetimedDoc != null) {
                    applyRetimedLyrics(songId, requestId, forceAiTranslation, mapRetimedDoc)
                }

                val subtitleRetimedDoc =
                    lyricsRepository.getRetimedMvLyrics(
                        videoId = videoId,
                        richLyrics = lyricsDoc,
                        title = currentSong.title,
                        artist = currentSong.artists.joinToString { it.name },
                        duration = currentSong.duration,
                        album = currentSong.album,
                        minimumScore =
                            if (mapRetimedDoc != null) {
                                MusicVideoLyricsRetimer.SCORE_PRECISE_CONFIDENCE
                            } else {
                                MusicVideoLyricsRetimer.SCORE_MEDIUM_CONFIDENCE
                            },
                    )

                if (subtitleRetimedDoc != null) {
                    applyRetimedLyrics(songId, requestId, forceAiTranslation, subtitleRetimedDoc)
                } else if (mapRetimedDoc == null) {
                    Logger.d(
                        TAG,
                        "[LyricsRetimer] retimedDoc is null or song changed (currentSong=${_uiState.value.currentSong?.id})",
                    )
                }
            }
    }

    private suspend fun applyRetimedLyrics(
        songId: String,
        requestId: Long,
        forceAiTranslation: Boolean,
        retimedDoc: MlxDocument,
    ) {
        if (!isCurrentLyricsRequest(songId, requestId)) return
        Logger.d(
            TAG,
            "[LyricsRetimer] successfully retimed ${retimedDoc.lines.size} lines for $songId",
        )
        val enrichedRetimed = enrichLyrics(songId, retimedDoc.lines, requestId, forceAiTranslation)
        currentCoroutineContext().ensureActive()
        if (isCurrentLyricsRequest(songId, requestId)) {
            _uiState.value =
                _uiState.value.copy(
                    lyrics = enrichedRetimed,
                    lyricsAgents = retimedDoc.agents,
                    lyricsMeta = retimedDoc.meta,
                    lyricsSongwriters =
                        retimedDoc.song.songwriters.takeIf { it.isNotEmpty() } ?: _uiState.value.lyricsSongwriters,
                    mvLyricsRetimed = true,
                )
        }
    }

    fun loadLyricsProviderResults(
        songId: String,
        title: String,
        artist: String = "",
        duration: Long? = null,
        album: String? = null,
        providerOrder: String = Settings.shared.lyricsProviderOrder,
        isCustomQuery: Boolean = false,
    ) {
        _uiState.value.lyricsProviderSearch?.cancel()
        val resolvedDuration =
            if (isCustomQuery) {
                null
            } else {
                duration?.takeIf { it > 0L }
                    ?: _uiState.value
                        .takeIf { it.currentSong?.id == songId }
                        ?.duration
                        ?.takeIf { it > 0L }
            }
        val search =
            LyricsProviderSearch(viewModelScope, providerOrder) { provider ->
                lyricsRepository.getProviderResults(
                    videoId = songId.takeUnless { isCustomQuery && provider != LyricsProvider.USER },
                    title = title,
                    artist = artist,
                    duration = resolvedDuration,
                    album = album.takeUnless { isCustomQuery },
                    preferredProviders = listOf(provider),
                    failOnError = true,
                )
            }
        _uiState.value =
            _uiState.value.copy(
                lyricsQueryTitle = title,
                lyricsQueryArtist = artist,
                lyricsProviderSearch = search,
            )
    }

    fun selectLyricsProviderResult(
        songId: String,
        result: LyricsProviderResult,
    ) {
        lyricsRequestCacheOnly = false
        val requestId = ++lyricsRequestId
        val previousFetchJob = lyricsFetchJob
        val previousRetimeJob = retimeLyricsJob
        previousFetchJob?.cancel()
        previousRetimeJob?.cancel()
        _uiState.value.lyricsProviderSearch?.cancel()
        _uiState.value =
            _uiState.value.copy(
                isLyricsLoading = false,
                lyricsTranslationProgress = LyricsTranslationProgress(),
            )
        lyricsFetchJob =
            viewModelScope.launch {
                previousFetchJob?.join()
                previousRetimeJob?.join()
                if (!isCurrentLyricsRequest(songId, requestId)) return@launch
                val effectiveResult = lyricsRepository.selectProviderResult(songId, result)
                if (!isCurrentLyricsRequest(songId, requestId)) return@launch
                val document =
                    withContext(Dispatchers.Default) {
                        LyricsUtils.parseMlxDocument(effectiveResult.lyrics)
                    }
                val parsed =
                    document?.lines
                        ?: withContext(Dispatchers.Default) {
                            LyricsUtils.parseLyrics(effectiveResult.lyrics)
                        }
                val mlxSongwriters = document?.song?.songwriters.orEmpty()
                _uiState.value =
                    _uiState.value.copy(
                        lyrics = parsed,
                        lyricsAgents = document?.agents ?: emptyMap(),
                        lyricsSongwriters = mlxSongwriters,
                        lyricsMeta = document?.meta,
                        rawLyrics = effectiveResult.lyrics,
                        rawLyricsProvider = effectiveResult.providerName,
                        lyricsUserSelected = true,
                        lyricsProvider = lyricsProviderLabel(effectiveResult.providerName, document),
                        manualAiTranslationEnabled = false,
                        mvLyricsRetimed = false,
                    )
                if (mlxSongwriters.isEmpty()) {
                    launch {
                        val ytWriters = lyricsRepository.getSongwriters(songId)
                        if (isCurrentLyricsRequest(songId, requestId) && ytWriters.isNotEmpty()) {
                            _uiState.value = _uiState.value.copy(lyricsSongwriters = ytWriters)
                        }
                    }
                }
                val enriched = enrichLyrics(songId, parsed, requestId)
                if (!isCurrentLyricsRequest(songId, requestId)) return@launch
                if (enriched != parsed) {
                    _uiState.value = _uiState.value.copy(lyrics = enriched)
                }
                retimeLyricsIfVideoModeActive(songId, requestId = requestId)
            }
    }

    private suspend fun enrichLyrics(
        songId: String,
        entries: List<LyricsEntry>,
        requestId: Long,
        forceAiTranslation: Boolean = false,
        allowRemoteTranslation: Boolean = true,
        onDictionaryPreparation: suspend () -> Unit = {},
    ): List<LyricsEntry> {
        try {
            return lyricsRepository.enrichLyricsEntries(
                songId,
                entries,
                forceAiTranslation,
                allowRemoteTranslation && failedTranslationRequestId != requestId,
                onDictionaryPreparation,
                onTranslationProgress = { progress ->
                    if (isCurrentLyricsRequest(songId, requestId)) {
                        _uiState.value = _uiState.value.copy(lyricsTranslationProgress = progress)
                    }
                },
                onTranslationFailure = { failure ->
                    if (isCurrentLyricsRequest(songId, requestId)) {
                        failedTranslationRequestId = requestId
                        _uiState.value =
                            _uiState.value.copy(manualAiTranslationEnabled = false, lyricsTranslationProgress = LyricsTranslationProgress())
                        translationFailures.trySend(failure)
                    }
                },
            )
        } finally {
            if (isCurrentLyricsRequest(songId, requestId)) {
                _uiState.value = _uiState.value.copy(lyricsTranslationProgress = LyricsTranslationProgress())
            }
        }
    }

    private fun resolveActiveLyricsOffsetVideoId(songId: String): String {
        val currentSong = _uiState.value.currentSong
        val useCounterpart = _uiState.value.isVideoModeActive && playerConnection.retimeLyricsOnVideoMode
        return when {
            currentSong?.isVideoSong == true -> currentSong.id
            useCounterpart -> _uiState.value.mvVideoId ?: songId
            else -> songId
        }
    }

    private fun syncLyricsOffsetForVideoMode(
        songId: String,
        isVideoActive: Boolean,
    ) {
        viewModelScope.launch {
            val targetId = resolveActiveLyricsOffsetVideoId(songId)
            val offset = lyricsRepository.getLyricsOffset(targetId)
            if (_uiState.value.currentSong?.id == songId && _uiState.value.isVideoModeActive == isVideoActive) {
                _uiState.value = _uiState.value.copy(lyricsOffsetMs = offset)
            }
        }
    }

    fun setLyricsOffset(
        songId: String,
        offsetMs: Int,
    ) {
        val targetId = resolveActiveLyricsOffsetVideoId(songId)
        if (_uiState.value.currentSong?.id == songId) {
            _uiState.value = _uiState.value.copy(lyricsOffsetMs = offsetMs)
        }
        lyricsOffsetSaveJob?.cancel()
        lyricsOffsetSaveJob =
            viewModelScope.launch {
                delay(150.milliseconds)
                lyricsRepository.setLyricsOffset(targetId, offsetMs)
            }
    }

    fun refreshEditedLyrics(songId: String) {
        val song = _uiState.value.currentSong?.takeIf { it.id == songId } ?: return
        lyricsRequestKey = null
        loadLyrics(song)
    }

    fun saveCustomLyrics(
        songId: String,
        lyricsText: String,
    ) {
        lyricsRequestCacheOnly = false
        val requestId = ++lyricsRequestId
        val previousFetchJob = lyricsFetchJob
        val previousRetimeJob = retimeLyricsJob
        previousFetchJob?.cancel()
        previousRetimeJob?.cancel()
        _uiState.value = _uiState.value.copy(isLyricsLoading = false, lyricsTranslationProgress = LyricsTranslationProgress())
        lyricsFetchJob =
            viewModelScope.launch {
                previousFetchJob?.join()
                previousRetimeJob?.join()
                if (!isCurrentLyricsRequest(songId, requestId)) return@launch
                lyricsRepository.saveCustomLyrics(songId, lyricsText)
                if (!isCurrentLyricsRequest(songId, requestId)) return@launch
                val lyricsDoc =
                    withContext(Dispatchers.Default) {
                        LyricsUtils.parseMlxDocument(lyricsText)
                    }
                val parsed =
                    lyricsDoc?.lines
                        ?: withContext(Dispatchers.Default) {
                            LyricsUtils.parseLyrics(lyricsText)
                        }
                val mlxSongwriters = lyricsDoc?.song?.songwriters.orEmpty()
                _uiState.value =
                    _uiState.value.copy(
                        lyrics = parsed,
                        lyricsAgents = lyricsDoc?.agents ?: emptyMap(),
                        lyricsSongwriters = mlxSongwriters,
                        lyricsMeta = lyricsDoc?.meta,
                        rawLyrics = lyricsText,
                        rawLyricsProvider = USER_LYRICS_PROVIDER,
                        lyricsUserSelected = true,
                        lyricsProvider = USER_LYRICS_PROVIDER,
                        mvLyricsRetimed = false,
                    )
                if (mlxSongwriters.isEmpty()) {
                    launch {
                        val ytWriters = lyricsRepository.getSongwriters(songId)
                        if (isCurrentLyricsRequest(songId, requestId) && ytWriters.isNotEmpty()) {
                            _uiState.value = _uiState.value.copy(lyricsSongwriters = ytWriters)
                        }
                    }
                }
                val enriched = enrichLyrics(songId, parsed, requestId)
                if (!isCurrentLyricsRequest(songId, requestId)) return@launch
                if (enriched != parsed) {
                    _uiState.value = _uiState.value.copy(lyrics = enriched)
                }
                retimeLyricsIfVideoModeActive(songId, requestId = requestId)
            }
    }

    data class MusicVideoCanvas(
        val resource: PlaybackResource,
        val clips: List<YouTubeCanvasClip>,
        val cacheKey: String? = null,
        val videoBytes: ByteArray? = null,
        val cachedUrl: String? = null,
    ) {
        val url: String get() = cachedUrl ?: resource.videoUrl.orEmpty()
    }

    data class PlayerUiState(
        val nextCanvasSongId: String? = null,
        val previousCanvasSongId: String? = null,
        val preloadedCanvases: Map<String, SongUiModel> = emptyMap(),
        val currentSong: SongUiModel? = null,
        val isResourceLive: Boolean = false,
        val isPlaying: Boolean = false,
        val duration: Long = 0L,
        val error: String? = null,
        val lyrics: List<LyricsEntry> = emptyList(),
        val lyricsAgents: Map<String, AgentInfo> = emptyMap(),
        val lyricsSongwriters: List<String> = emptyList(),
        val lyricsMeta: MlxMeta? = null,
        val rawLyrics: String? = null,
        val rawLyricsProvider: String? = null,
        val lyricsUserSelected: Boolean = false,
        val isLyricsLoading: Boolean = false,
        val lyricsProvider: String? = null,
        val lyricsQueryTitle: String? = null,
        val lyricsQueryArtist: String? = null,
        val lyricsOffsetMs: Int = 0,
        val lyricsProviderSearch: LyricsProviderSearch? = null,
        val manualAiTranslationEnabled: Boolean = false,
        val lyricsTranslationProgress: LyricsTranslationProgress = LyricsTranslationProgress(),
        val isLyricsVisible: Boolean = false,
        val isLyricsExpanded: Boolean = false,
        val dominantColor: Color = DefaultThemeColor,
        val gradientColors: List<Color> =
            listOf(
                DefaultThemeColor,
                Color(
                    (DefaultThemeColor.red * 0.6f),
                    (DefaultThemeColor.green * 0.6f),
                    (DefaultThemeColor.blue * 0.6f),
                ),
                Color.Black,
            ),
        val isLiked: Boolean = false,
        val repeatMode: Int = 0,
        val isShuffleOn: Boolean = false,
        val queueItems: List<QueueItemUiModel> = emptyList(),
        val playbackQueueSize: Int = queueItems.size,
        val hasQueueContinuation: Boolean = false,
        val queueEntryKeys: List<Long> = emptyList(),
        val currentQueueIndex: Int = -1,
        val canSkipNext: Boolean = false,
        val isQueueLoading: Boolean = false,
        val queueTitle: String? = null,
        val queueChips: List<RadioQueueChip> = emptyList(),
        val isVideoModeActive: Boolean = false,
        val isVideoModeResolving: Boolean = false,
        val isFullscreen: Boolean = false,
        val isQueueVisible: Boolean = false,
        val isVideoAvailable: Boolean = false,
        val isSubtitleActive: Boolean = false,
        val mvVideoId: String? = null,
        val mvPositionMap: CounterpartPositionMap? = null,
        val counterpartTrackId: String? = null,
        val mvLyricsRetimed: Boolean = false,
    ) {
        val isLive: Boolean get() = isResourceLive || currentSong?.isLive == true
    }

    data class SongUiModel(
        val id: String,
        val title: String,
        val artists: List<ArtistTiny>,
        val thumbnail: String?,
        val duration: Long?,
        val albumId: String? = null,
        val album: String? = null,
        val isExplicit: Boolean = false,
        val explicitness: Boolean? = null,
        val isUploaded: Boolean = false,
        val isLocal: Boolean = false,
        val isVideoSong: Boolean = false,
        val musicVideoType: String? = null,
        val isLiked: Boolean = false,
        val isSaved: Boolean = false,
        val spotifyAnimatedCoverUrl: String? = null,
        val appleMusicAnimatedCoverUrl: String? = null,
        val appleMusicTallAnimatedCoverUrl: String? = null,
        val musicVideoCanvas: MusicVideoCanvas? = null,
        val canvasState: CanvasArtworkState = CanvasArtworkState.NOT_REQUESTED,
        val pendingCanvasSources: Set<CanvasContentSource> = emptySet(),
    ) {
        val displayThumbnail: String? get() = toSongItem().previewThumbnailUrl
        val isOfficialMusicVideo: Boolean
            get() = isOfficialVideoType(musicVideoType)
        val isLive: Boolean
            get() = toSongItem().isLive

        fun toSongItem(): SongItem =
            SongItem(
                id = id,
                title = title,
                thumbnail = thumbnail,
                artists = artists,
                album = album?.let { AlbumTiny(id = albumId, name = it) },
                duration = duration?.div(1000L),
                isExplicit = isExplicit,
                isUploaded = isUploaded,
                isLocal = isLocal,
                musicVideoType = musicVideoType,
                explicitness = explicitness,
            )
    }

    data class QueueItemUiModel(
        val id: String,
        val title: String,
        val artists: String,
        val thumbnail: String?,
        val duration: Long?,
        val isExplicit: Boolean = false,
        val isLiked: Boolean = false,
        val isSaved: Boolean = false,
        val isSuggested: Boolean = false,
        val thumbnailAspectRatio: Float = 1f,
        val musicVideoType: String? = null,
    )

    private suspend fun SongItem.toQueueItemUiModel(isSuggested: Boolean): QueueItemUiModel =
        with(SongMetadataState.apply(this)) {
            QueueItemUiModel(
                id = id,
                title = title,
                artists = artists.joinToString(", ") { it.name }.ifBlank { getString(Res.string.unknown) },
                thumbnail = thumbnail,
                duration = duration.toDurationMillis(),
                isExplicit = isExplicit,
                isLiked = false,
                isSaved = libraryRemoveToken != null,
                isSuggested = isSuggested,
                thumbnailAspectRatio = previewAspectRatio,
                musicVideoType = musicVideoType,
            )
        }

    private fun Long?.toDurationMillis(): Long? = this?.coerceAtLeast(0L)?.times(1000L)

    companion object {
        private const val QUEUE_PRELOAD_COUNT = 5
        private const val TAG = "PlayerViewModel"
    }
}

internal fun computeSeekTarget(
    currentMs: Long,
    durationMs: Long,
    deltaMs: Long,
): Long =
    if (durationMs > 0L) {
        (currentMs + deltaMs).coerceIn(0L, durationMs)
    } else {
        (currentMs + deltaMs).coerceAtLeast(0L)
    }

internal fun updateQueueFlags(
    items: List<PlayerViewModel.QueueItemUiModel>,
    recommended: List<Boolean>,
    currentIndex: Int,
    likedIds: Set<String>,
): List<PlayerViewModel.QueueItemUiModel> {
    var updated: MutableList<PlayerViewModel.QueueItemUiModel>? = null
    items.forEachIndexed { index, item ->
        val liked = item.id in likedIds
        val suggested = recommended[index] && index > currentIndex
        if (item.isLiked != liked || item.isSuggested != suggested) {
            val result = updated ?: items.toMutableList().also { updated = it }
            result[index] = item.copy(isLiked = liked, isSuggested = suggested)
        }
    }
    return updated ?: items
}

internal class PlaylistPageLoader(
    private val firstPage: suspend () -> PlaylistPage,
    private val nextPage: suspend (PlaylistPage) -> PlaylistPage,
) {
    constructor(repository: YouTubeRepository, playlistId: String) : this(
        { repository.getPlaylistPages(playlistId, applyContentFilters = false).first() },
        { repository.continuePlaylistPage(it, applyContentFilters = false) },
    )

    private val mutex = Mutex()
    private val _page = MutableStateFlow<PlaylistPage?>(null)
    val page = _page.asStateFlow()
    private val _loading = MutableStateFlow(false)
    val loading = _loading.asStateFlow()

    suspend fun loadFirst() = mutex.withLock { if (_page.value == null) _page.value = firstPage() }

    suspend fun loadMore() {
        val cursor = _page.value ?: return
        mutex.withLock {
            if (_page.value !== cursor || !cursor.hasMore) return
            _loading.value = true
            try {
                _page.value = nextPage(cursor)
            } finally {
                _loading.value = false
            }
        }
    }

    suspend fun complete(): PlaylistPage =
        mutex.withLock {
            _loading.value = true
            try {
                if (_page.value == null) _page.value = firstPage()
                while (_page.value!!.hasMore) _page.value = nextPage(_page.value!!)
                _page.value!!
            } finally {
                _loading.value = false
            }
        }
}

data class PodcastPagingState(
    val page: PodcastPage? = null,
    val isLoading: Boolean = false,
    val error: Throwable? = null,
)

class PodcastPager(
    private val scope: CoroutineScope,
    private val pages: (PodcastPage?) -> Flow<PodcastPage>,
) {
    private val mutableState = MutableStateFlow(PodcastPagingState())
    val state = mutableState.asStateFlow()
    private var job: Job? = null
    private var cancelled = false
    private val consumedTokens = mutableSetOf<String>()
    private var savedEpisodes: Map<String, EpisodeItem>? = null

    fun loadMore() {
        if (cancelled || state.value.isLoading || state.value.error != null) return
        load()
    }

    fun retry() {
        if (cancelled || state.value.isLoading) return
        load()
    }

    private fun load() {
        val initial = state.value.page
        if (initial != null && initial.continuation == null) return
        mutableState.update { it.copy(isLoading = true, error = null) }
        job =
            scope.launch {
                try {
                    val next = pages(initial).drop(if (initial == null) 0 else 1).firstOrNull()
                    initial?.continuation?.let(consumedTokens::add)
                    mutableState.update { current ->
                        val page =
                            next?.copy(
                                episodes = (current.page?.episodes.orEmpty() + next.episodes).distinctBy { it.id },
                                saved = current.page?.saved ?: next.saved,
                                continuations = next.continuations.filter { it.isNotBlank() && it !in consumedTokens },
                            ) ?: current.page?.copy(continuations = emptyList())
                        check(page != null) { "Podcast returned no first page" }
                        current.copy(page = applySaved(page), isLoading = false)
                    }
                } catch (failure: CancellationException) {
                    cancelled = true
                    throw failure
                } catch (failure: Exception) {
                    mutableState.update { it.copy(isLoading = false, error = failure) }
                } finally {
                    mutableState.update { it.copy(isLoading = false) }
                }
            }
    }

    fun updatePage(transform: (PodcastPage) -> PodcastPage) {
        mutableState.update { it.copy(page = it.page?.let(transform)) }
    }

    fun updateSavedEpisodes(episodes: List<EpisodeItem>) {
        savedEpisodes = episodes.associateBy { it.id }
        updatePage(::applySaved)
    }

    private fun applySaved(page: PodcastPage): PodcastPage {
        val saved = savedEpisodes ?: return page
        return page.copy(
            episodes =
                page.episodes.map { episode ->
                    episode.copy(
                        saved = episode.id in saved,
                        playlistSetVideoId =
                            saved[episode.id]?.playlistSetVideoId ?: episode.playlistSetVideoId,
                    )
                },
        )
    }

    fun cancel() {
        cancelled = true
        job?.cancel()
    }
}

class SearchViewModel(
    private val scope: CoroutineScope,
    private val repository: YouTubeRepository = GlobalYouTubeRepository.instance,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    private var sessionJob: Job? = null
    private var suggestionsJob: Job? = null
    private var searchJob: Job? = null
    private var filterJob: Job? = null
    private var loadMoreJob: Job? = null
    private var historySyncJob: Job? = null
    private var historyMutationJob: Job? = null
    private val historyMutationMutex = Mutex()
    private val searchHistoryRevisions = mutableMapOf<String, Long>()
    private val removedRemoteSearchQueries = mutableSetOf<String>()
    private var nextSearchHistoryRevision = 0L
    private var loadingContinuation: String? = null
    private var loadMoreGeneration = 0
    private val consumedContinuations = mutableSetOf<String>()
    private var unfilteredRecentSearchItems = emptyList<YTItem>()
    private var localSearchHistory = emptyList<String>()
    private var historySession = repository.sessionSnapshot()

    init {
        sessionJob =
            scope.launch {
                repository.sessionFlow.collect { resetRemoteHistoryIfSessionChanged() }
            }
        scope.launch {
            BlockedContent.version.drop(1).collect {
                _uiState.update { it.copy(recentSearchItems = BlockedContent.filterItems(unfilteredRecentSearchItems)) }
                val state = _uiState.value
                val hideVideoSongs = Settings.shared.hideVideoSongs
                val hidePodcasts = Settings.shared.hidePodcasts
                val updatedState = state.clearUnavailableSearchFilter(hideVideoSongs, hidePodcasts)
                if (updatedState.selectedFilter != state.selectedFilter) {
                    filterJob?.cancel()
                    cancelLoadMore()
                    _uiState.update { it.clearUnavailableSearchFilter(hideVideoSongs, hidePodcasts) }
                    search(recordSearchHistory = false)
                } else {
                    _uiState.update {
                        it.copy(
                            searchSummary = it.unfilteredSearchSummary?.withoutBlockedSongs(),
                            filteredResults = it.unfilteredResults?.withoutBlockedItems(),
                        )
                    }
                }
            }
        }
        val saved = Settings.shared.searchHistory
        val history = SearchHistoryCodec.decode(saved)
        localSearchHistory = history
        if (history.isNotEmpty()) {
            _uiState.update { it.copy(searchHistory = history) }
        }
        if (saved.isNotBlank() && !SearchHistoryCodec.isJson(saved)) persistSearchHistory(history)
        unfilteredRecentSearchItems = loadRecentPlayedSearchSongs().orEmpty()
        _uiState.update { it.copy(recentSearchItems = BlockedContent.filterItems(unfilteredRecentSearchItems)) }
    }

    private fun persistSearchHistory(history: List<String>) {
        localSearchHistory = history
        Settings.shared.searchHistory = SearchHistoryCodec.encode(history)
    }

    fun onQueryChange(newQuery: String) {
        suggestionsJob?.cancel()
        searchJob?.cancel()
        filterJob?.cancel()
        cancelLoadMore()
        _uiState.update { queryChangeState(it, newQuery) }
        if (newQuery.length >= 2) {
            suggestionsJob =
                scope.launch {
                    delay(300L.milliseconds)
                    val result = repository.getSearchSuggestions(newQuery) ?: return@launch
                    if (isCurrentSearchRequest(_uiState.value, newQuery, submitted = false)) {
                        _uiState.update { state ->
                            state.copy(
                                searchSuggestions =
                                    result.copy(
                                        recommendedItems = BlockedContent.filterItems(result.recommendedItems),
                                    ),
                            )
                        }
                    }
                }
        }
    }

    fun searchQuery(newQuery: String) {
        if (newQuery.isNotBlank()) {
            submitQuery(newQuery)
        } else if (newQuery.isEmpty()) {
            clearResults()
        }
    }

    private fun submitQuery(query: String) {
        suggestionsJob?.cancel()
        _uiState.update {
            it.copy(
                query = query,
                isQuerySubmitted = true,
                isSearching = true,
                searchFailed = false,
                searchSuggestions = null,
                searchSummary = null,
                unfilteredSearchSummary = null,
                selectedFilter = null,
                unfilteredResults = null,
                filteredResults = null,
            )
        }
        search(recordSearchHistory = !Settings.shared.pauseSearchHistory)
    }

    fun search(recordSearchHistory: Boolean = false) {
        val currentQuery = _uiState.value.query
        if (currentQuery.isEmpty()) return
        if (recordSearchHistory) addSearchHistory(currentQuery)
        val pendingHistoryMutation = historyMutationJob.takeIf { recordSearchHistory }

        searchJob?.cancel()
        filterJob?.cancel()
        cancelLoadMore()
        searchJob =
            scope.launch {
                pendingHistoryMutation?.join()
                _uiState.update {
                    it.copy(
                        isSearching = true,
                        searchFailed = false,
                        hasSearched = true,
                        selectedFilter = null,
                        unfilteredResults = null,
                        filteredResults = null,
                    )
                }

                try {
                    val summary =
                        repository.getSearchSummary(
                            currentQuery,
                            recordSearchHistory = recordSearchHistory,
                        )
                    if (isCurrentSearchRequest(_uiState.value, currentQuery, filter = null)) {
                        _uiState.update { state ->
                            state.copy(
                                unfilteredSearchSummary = summary,
                                searchSummary = summary.withoutBlockedSongs(),
                                searchFailed = summary.onlineSearchFailed,
                                isSearching = false,
                            )
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (isCurrentSearchRequest(_uiState.value, currentQuery, filter = null)) {
                        clearResults()
                        _uiState.update { it.copy(isSearching = false, searchFailed = true) }
                    }
                }
            }
    }

    fun searchFiltered(filter: SearchFilter) {
        val currentQuery = _uiState.value.query
        if (currentQuery.isEmpty()) return
        val recordSearchHistory = !Settings.shared.pauseSearchHistory
        if (recordSearchHistory) addSearchHistory(currentQuery)
        val pendingHistoryMutation = historyMutationJob.takeIf { recordSearchHistory }

        filterJob?.cancel()
        searchJob?.cancel()
        cancelLoadMore()
        filterJob =
            scope.launch {
                pendingHistoryMutation?.join()
                _uiState.update { it.copy(isSearching = true, selectedFilter = filter, searchFailed = false) }

                try {
                    val result =
                        repository.searchFiltered(
                            currentQuery,
                            filter,
                            recordSearchHistory = recordSearchHistory,
                        )
                    if (isCurrentSearchRequest(_uiState.value, currentQuery, filter)) {
                        _uiState.update { state ->
                            state.copy(
                                unfilteredResults = result,
                                filteredResults = result.withoutBlockedItems(),
                                searchFailed = result.onlineSearchFailed,
                                isSearching = false,
                            )
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (isCurrentSearchRequest(_uiState.value, currentQuery, filter)) {
                        val emptyResult = SearchResultPage(emptyList(), null)
                        _uiState.update {
                            it.copy(
                                unfilteredResults = emptyResult,
                                filteredResults = emptyResult,
                                searchFailed = true,
                                isSearching = false,
                            )
                        }
                    }
                }
            }
    }

    fun retryLoadMoreFilteredResults() {
        _uiState.update { it.copy(loadMoreFailed = false) }
        loadMoreFilteredResults()
    }

    fun loadMoreFilteredResults() {
        val state = _uiState.value
        val query = state.query
        val filter = state.selectedFilter ?: return
        val continuation = state.filteredResults?.continuation ?: return
        val submitted = state.isQuerySubmitted
        if (!canLoadMoreFilteredResults(state, loadingContinuation)) return
        val recordSearchHistory = !Settings.shared.pauseSearchHistory
        val pendingHistoryMutation = historyMutationJob.takeIf { recordSearchHistory }

        loadingContinuation = continuation
        val generation = ++loadMoreGeneration
        loadMoreJob =
            scope.launch {
                pendingHistoryMutation?.join()
                _uiState.update { it.copy(isLoadingMore = true, loadMoreFailed = false) }
                try {
                    val nextPage =
                        repository.searchFiltered(
                            query,
                            filter,
                            continuation,
                            recordSearchHistory = recordSearchHistory,
                        )
                    val latest = _uiState.value
                    if (loadMoreGeneration != generation || !isCurrentSearchRequest(latest, query, filter, submitted) ||
                        latest.filteredResults?.continuation != continuation
                    ) {
                        return@launch
                    }
                    consumedContinuations += continuation
                    _uiState.update { current ->
                        if (!isCurrentSearchRequest(current, query, filter, submitted) ||
                            current.filteredResults?.continuation != continuation
                        ) {
                            current
                        } else {
                            val merged =
                                appendSearchResultPage(
                                    current.unfilteredResults ?: current.filteredResults,
                                    nextPage,
                                    continuation,
                                    consumedContinuations,
                                )
                            current.copy(
                                unfilteredResults = merged,
                                filteredResults = merged.withoutBlockedItems(),
                            )
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (loadMoreGeneration == generation) {
                        _uiState.update { current ->
                            if (isCurrentSearchRequest(current, query, filter, submitted)) {
                                current.copy(loadMoreFailed = true)
                            } else {
                                current
                            }
                        }
                    }
                } finally {
                    if (loadMoreGeneration == generation) {
                        loadingContinuation = null
                        _uiState.update { it.copy(isLoadingMore = false) }
                    }
                }
            }
    }

    private fun cancelLoadMore() {
        loadMoreJob?.cancel()
        loadMoreJob = null
        loadMoreGeneration++
        consumedContinuations.clear()
        loadingContinuation = null
        _uiState.update { it.copy(isLoadingMore = false, loadMoreFailed = false) }
    }

    fun clearFilter() {
        cancelLoadMore()
        _uiState.update { it.copy(selectedFilter = null, unfilteredResults = null, filteredResults = null) }
        if (_uiState.value.query.isNotEmpty()) {
            search(recordSearchHistory = !Settings.shared.pauseSearchHistory)
        }
    }

    fun addSearchHistory(query: String) {
        if (!shouldAddSearchHistory(query, Settings.shared.pauseSearchHistory)) return
        historySyncJob?.cancel()
        removedRemoteSearchQueries.remove(query.lowercase())
        searchHistoryRevisions[query] = ++nextSearchHistoryRevision
        persistSearchHistory((listOf(query) + localSearchHistory.filterNot { it == query }).take(10))
        _uiState.update { state ->
            val currentHistory = state.searchHistory.toMutableList()
            currentHistory.remove(query)
            currentHistory.add(0, query)
            if (currentHistory.size > 10) {
                currentHistory.removeAt(currentHistory.size - 1)
            }
            state.copy(searchHistory = currentHistory)
        }
    }

    fun searchFromHistory(query: String) = searchQuery(query)

    fun refreshSearchHistory() {
        resetRemoteHistoryIfSessionChanged()
        historySyncJob?.cancel()
        val session = repository.sessionSnapshot()
        val pendingMutation = historyMutationJob
        historySyncJob =
            scope.launch {
                pendingMutation?.join()
                val remoteHistory = repository.getSearchHistory() ?: return@launch
                if (repository.sessionSnapshot() != session) return@launch
                val visibleRemoteHistory = remoteHistory.filterNot { it.query.lowercase() in removedRemoteSearchQueries }
                removedRemoteSearchQueries.retainAll(remoteHistory.map { it.query.lowercase() }.toSet())
                _uiState.update { state ->
                    val syncedHistory = (visibleRemoteHistory.map { it.query } + localSearchHistory).distinctBy(String::lowercase).take(10)
                    state.copy(
                        searchHistory = syncedHistory,
                        remoteSearchHistoryFeedbackTokens =
                            visibleRemoteHistory
                                .mapNotNull { entry ->
                                    entry.feedbackToken?.let { entry.query to it }
                                }.toMap(),
                    )
                }
            }
    }

    private fun resetRemoteHistoryIfSessionChanged() {
        val session = repository.sessionSnapshot()
        if (session.cookie == historySession.cookie && session.dataSyncId == historySession.dataSyncId &&
            session.authUser == historySession.authUser
        ) {
            return
        }
        historySession = session
        historySyncJob?.cancel()
        historyMutationJob?.cancel()
        removedRemoteSearchQueries.clear()
        _uiState.update {
            it.copy(
                searchHistory = localSearchHistory,
                remoteSearchHistoryFeedbackTokens = emptyMap(),
                searchHistoryClearGeneration = it.searchHistoryClearGeneration + 1,
                pendingSearchHistoryClears = 0,
            )
        }
    }

    fun removeSearchHistoryItem(query: String) {
        resetRemoteHistoryIfSessionChanged()
        historySyncJob?.cancel()
        val feedbackToken = _uiState.value.remoteSearchHistoryFeedbackTokens[query]
        if (feedbackToken == null && !repository.canManagePlaylists()) {
            removeLocalSearchHistory(setOf(query))
        } else {
            removeRemoteSearchHistory(mapOf(query to feedbackToken))
        }
    }

    fun clearSearchHistory() {
        if (!scope.isActive) return
        // Reset first so a pending clear from a previous account doesn't block this one.
        resetRemoteHistoryIfSessionChanged()
        // An overlapping clear would snapshot the already-hidden list, so a failed first clear could restore deleted entries.
        if (_uiState.value.isClearingSearchHistory) return
        historySyncJob?.cancel()
        val session = repository.sessionSnapshot()
        val state = _uiState.value

        fun isCurrentSession(): Boolean {
            val current = repository.sessionSnapshot()
            return current == session || current.isDelegationInstallationOf(session) || current.isVisitorPublicationOf(session)
        }
        val clearGeneration = state.searchHistoryClearGeneration
        val remoteTokens = state.remoteSearchHistoryFeedbackTokens.values.toList()
        val revisions =
            (state.searchHistory + localSearchHistory).distinct().associateWith { query ->
                searchHistoryRevisions.getOrPut(query) { ++nextSearchHistoryRevision }
            }
        val newlyRemovedQueries = revisions.keys.map(String::lowercase).toSet() - removedRemoteSearchQueries
        removedRemoteSearchQueries.addAll(newlyRemovedQueries)
        _uiState.update {
            it.copy(searchHistory = emptyList(), pendingSearchHistoryClears = it.pendingSearchHistoryClears + 1)
        }
        historyMutationJob =
            scope
                .launch {
                    historyMutationMutex.withLock {
                        try {
                            if (!isCurrentSession()) return@withLock
                            repository.clearSearchHistory(remoteTokens)
                            if (!isCurrentSession()) return@withLock
                            val unchangedQueries = revisions.filter { (query, revision) -> searchHistoryRevisions[query] == revision }.keys
                            removeLocalSearchHistory(unchangedQueries)
                            removedRemoteSearchQueries.addAll(unchangedQueries.map(String::lowercase))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            if (!isCurrentSession()) return@withLock
                            val unchangedQueries = revisions.filter { (query, revision) -> searchHistoryRevisions[query] == revision }.keys
                            removedRemoteSearchQueries.removeAll(
                                newlyRemovedQueries.intersect(unchangedQueries.map(String::lowercase).toSet()),
                            )
                            _uiState.update { current ->
                                current.copy(
                                    searchHistory =
                                        (current.searchHistory + state.searchHistory.filter(unchangedQueries::contains))
                                            .distinctBy(String::lowercase)
                                            .take(10),
                                    historyMutationFailures = current.historyMutationFailures + 1,
                                )
                            }
                        }
                    }
                }.also { job ->
                    job.invokeOnCompletion {
                        _uiState.update { current ->
                            if (current.searchHistoryClearGeneration == clearGeneration) {
                                current.copy(pendingSearchHistoryClears = current.pendingSearchHistoryClears - 1)
                            } else {
                                current
                            }
                        }
                    }
                }
    }

    private fun removeLocalSearchHistory(queries: Set<String>) {
        if (queries.isEmpty()) return
        queries.forEach(searchHistoryRevisions::remove)
        _uiState.update { state ->
            val updated = state.searchHistory.filterNot(queries::contains)
            persistSearchHistory(localSearchHistory.filterNot(queries::contains))
            state.copy(
                searchHistory = updated,
                remoteSearchHistoryFeedbackTokens = state.remoteSearchHistoryFeedbackTokens - queries,
            )
        }
    }

    private fun removeRemoteSearchHistory(items: Map<String, String?>) {
        val session = repository.sessionSnapshot()
        val versionedItems =
            items.mapValues { (query, feedbackToken) ->
                feedbackToken to searchHistoryRevisions.getOrPut(query) { ++nextSearchHistoryRevision }
            }
        historyMutationJob =
            scope.launch {
                historyMutationMutex.withLock {
                    try {
                        val remoteHistory =
                            if (items.values.any { it == null }) {
                                checkNotNull(repository.getSearchHistory(session)) { "Could not load search history" }
                            } else {
                                emptyList()
                            }
                        val currentItems = versionedItems.filter { (query, entry) -> searchHistoryRevisions[query] == entry.second }
                        val tokens =
                            currentItems.mapNotNull { (query, entry) ->
                                entry.first ?: remoteHistory.firstOrNull { it.query.equals(query, ignoreCase = true) }?.let {
                                    checkNotNull(it.feedbackToken) { "Search history entry has no removal token" }
                                }
                            }
                        repository.removeSearchHistoryItems(
                            tokens,
                            session,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        _uiState.update { it.copy(historyMutationFailures = it.historyMutationFailures + 1) }
                        return@withLock
                    }
                    val unchangedQueries =
                        versionedItems
                            .filter { (query, tokenAndRevision) ->
                                searchHistoryRevisions[query] == tokenAndRevision.second
                            }.keys
                    removeLocalSearchHistory(unchangedQueries)
                    if (unchangedQueries.isNotEmpty()) {
                        removedRemoteSearchQueries.addAll(unchangedQueries.map(String::lowercase))
                        refreshSearchHistory()
                    }
                }
            }
    }

    fun removeRecentPlayedSearchSong(song: YTItem) {
        updateRecentPlayedSearchSongs(unfilteredRecentSearchItems.filterNot { it.id == song.id })
    }

    fun clearRecentPlayedSearchSongs() {
        updateRecentPlayedSearchSongs(emptyList())
    }

    fun addPlayedSearchSong(song: SongItem) {
        val updated = listOf(song) + unfilteredRecentSearchItems.filterNot { it.id == song.id }
        updateRecentPlayedSearchSongs(updated.take(12))
    }

    private fun updateRecentPlayedSearchSongs(items: List<YTItem>) {
        unfilteredRecentSearchItems = items
        saveRecentPlayedSearchSongs(items)
        _uiState.update { it.copy(recentSearchItems = BlockedContent.filterItems(items)) }
    }

    private fun loadRecentPlayedSearchSongs(): List<YTItem>? {
        val saved = Settings.shared.recentPlayedSearchSongsJson
        if (saved.isBlank()) return null
        return try {
            json.decodeFromString<PersistedSearchItems>(saved).items
        } catch (_: Exception) {
            null
        }
    }

    private fun saveRecentPlayedSearchSongs(items: List<YTItem>) {
        try {
            Settings.shared.recentPlayedSearchSongsJson =
                if (items.isEmpty()) {
                    ""
                } else {
                    json.encodeToString(PersistedSearchItems(items))
                }
        } catch (_: Exception) {
        }
    }

    private fun SearchSummaryPage.withoutBlockedSongs(): SearchSummaryPage =
        copy(
            summaries =
                summaries.mapNotNull { summary ->
                    val items = BlockedContent.filterItems(summary.items)
                    if (items.isEmpty()) null else summary.copy(items = items)
                },
        )

    private fun SearchResultPage.withoutBlockedItems(): SearchResultPage = copy(items = BlockedContent.filterItems(items))

    @Serializable
    private data class PersistedSearchItems(
        val items: List<YTItem>,
    )

    fun resetSearch() {
        suggestionsJob?.cancel()
        searchJob?.cancel()
        filterJob?.cancel()
        cancelLoadMore()
        _uiState.update {
            it.copy(
                query = "",
                isQuerySubmitted = false,
                hasSearched = false,
                searchFailed = false,
                searchSummary = null,
                unfilteredSearchSummary = null,
                filteredResults = null,
                unfilteredResults = null,
                selectedFilter = null,
                searchSuggestions = null,
                loadMoreFailed = false,
                isSearching = false,
            )
        }
    }

    private fun clearResults() {
        _uiState.update {
            it.copy(
                searchSummary = null,
                unfilteredSearchSummary = null,
                filteredResults = null,
                unfilteredResults = null,
                selectedFilter = null,
            )
        }
    }

    fun close() {
        sessionJob?.cancel()
        suggestionsJob?.cancel()
        searchJob?.cancel()
        filterJob?.cancel()
        loadMoreJob?.cancel()
        historySyncJob?.cancel()
        historyMutationJob?.cancel()
    }

    data class SearchUiState(
        val query: String = "",
        val isSearching: Boolean = false,
        val isQuerySubmitted: Boolean = false,
        val unfilteredSearchSummary: SearchSummaryPage? = null,
        val searchSummary: SearchSummaryPage? = null,
        val unfilteredResults: SearchResultPage? = null,
        val filteredResults: SearchResultPage? = null,
        val selectedFilter: SearchFilter? = null,
        val searchHistory: List<String> = emptyList(),
        internal val searchHistoryClearGeneration: Long = 0L,
        internal val pendingSearchHistoryClears: Int = 0,
        val historyMutationFailures: Int = 0,
        val remoteSearchHistoryFeedbackTokens: Map<String, String> = emptyMap(),
        val recentSearchItems: List<YTItem> = emptyList(),
        val hasSearched: Boolean = false,
        val searchSuggestions: SearchSuggestions? = null,
        val isLoadingMore: Boolean = false,
        val searchFailed: Boolean = false,
        val loadMoreFailed: Boolean = false,
    ) {
        val isClearingSearchHistory: Boolean get() = pendingSearchHistoryClears > 0
    }
}

object SearchHistoryCodec {
    private val json = Json

    fun isJson(value: String): Boolean = value.trimStart().startsWith("[")

    fun decode(value: String): List<String> {
        if (value.isBlank()) return emptyList()
        if (isJson(value)) {
            return try {
                json.decodeFromString<List<String>>(value).filter { it.isNotBlank() }
            } catch (_: Exception) {
                emptyList()
            }
        }
        val delimiter = if ('|' in value) '|' else ','
        return value.split(delimiter).map(String::trim).filter(String::isNotBlank)
    }

    fun encode(history: List<String>): String = json.encodeToString(history)
}

enum class SearchPresentation {
    IDLE,
    SUGGESTIONS,
    RESULTS,
}

fun searchPresentation(
    query: String,
    isSubmitted: Boolean,
): SearchPresentation =
    when {
        isSubmitted -> SearchPresentation.RESULTS
        query.isNotEmpty() -> SearchPresentation.SUGGESTIONS
        else -> SearchPresentation.IDLE
    }

fun isCurrentSearchRequest(
    state: SearchViewModel.SearchUiState,
    query: String,
    filter: SearchFilter? = state.selectedFilter,
    submitted: Boolean = state.isQuerySubmitted,
): Boolean =
    state.query == query &&
        state.selectedFilter == filter &&
        state.isQuerySubmitted == submitted

fun queryChangeState(
    state: SearchViewModel.SearchUiState,
    query: String,
): SearchViewModel.SearchUiState =
    state.copy(
        query = query,
        isQuerySubmitted = false,
        isSearching = false,
        searchSuggestions = state.searchSuggestions.takeIf { query.length >= 2 },
        searchFailed = false,
        loadMoreFailed = false,
    )

internal fun SearchViewModel.SearchUiState.clearUnavailableSearchFilter(
    hideVideoSongs: Boolean,
    hidePodcasts: Boolean,
): SearchViewModel.SearchUiState =
    if (
        selectedFilter != null &&
        selectedFilter !in
        SearchFilter.entries.toList().filterAvailableSearchFilters(hideVideoSongs, hidePodcasts)
    ) {
        copy(selectedFilter = null, unfilteredResults = null, filteredResults = null)
    } else {
        this
    }

internal fun appendSearchResultPage(
    current: SearchResultPage?,
    next: SearchResultPage,
    requestedContinuation: String,
    consumedContinuations: Set<String> = emptySet(),
): SearchResultPage {
    val items = (current?.items.orEmpty() + next.items).distinctBy(YTItem::id)
    return SearchResultPage(
        items = items,
        continuation = next.continuation?.takeUnless { it == requestedContinuation || it in consumedContinuations },
    )
}

internal fun canLoadMoreFilteredResults(
    state: SearchViewModel.SearchUiState,
    loadingContinuation: String?,
): Boolean =
    state.selectedFilter != null &&
        state.filteredResults?.continuation != null &&
        !state.isSearching &&
        !state.isLoadingMore &&
        !state.loadMoreFailed &&
        loadingContinuation == null

internal fun shouldAddSearchHistory(
    query: String,
    paused: Boolean,
): Boolean = !paused && !YouTubeUrlParser.isYouTubeUrl(query)
