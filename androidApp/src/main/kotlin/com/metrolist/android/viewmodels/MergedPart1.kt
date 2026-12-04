package com.metrolist.android.viewmodels

import android.app.Application
import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.metrolist.android.data.HistoryEntry
import com.metrolist.android.data.PlayHistoryRepository
import com.metrolist.android.playback.PlayerConnection
import com.metrolist.android.ui.theme.extractThemeColor
import com.metrolist.android.utils.artworkUiVisible
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.collectionPlayCounts
import com.metrolist.shared.db.entities.CachedAudioEntity
import com.metrolist.shared.db.entities.KIND_CACHE
import com.metrolist.shared.db.entities.Song
import com.metrolist.shared.db.entities.toSongItem
import com.metrolist.shared.model.CollectionMeta
import com.metrolist.shared.model.CollectionSort
import com.metrolist.shared.model.HistoryEntryUi
import com.metrolist.shared.model.HistorySortMode
import com.metrolist.shared.model.HomeSection
import com.metrolist.shared.model.PlaylistSongSort
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.SortDirection
import com.metrolist.shared.model.defaultDirection
import com.metrolist.shared.model.filterForPlaylistSearch
import com.metrolist.shared.model.isReordering
import com.metrolist.shared.model.presentCollection
import com.metrolist.shared.model.sortedForLikedPlaylist
import com.metrolist.shared.model.sortedForPlaylist
import com.metrolist.shared.model.sortedForTopPlaylist
import com.metrolist.shared.settings.ArtistNameAliases
import com.metrolist.shared.settings.SavedPlaylistCollectionSorting
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.utils.artworkColors
import com.metrolist.shared.utils.collectLatestWhileVisible
import com.metrolist.shared.utils.withArtworkCacheRevision
import com.metrolist.shared.viewmodels.BrowseViewModel
import com.metrolist.shared.viewmodels.DownloadPlaylistFilterState
import com.metrolist.shared.youtube.benchmark.PlaybackBenchmarkConfig
import com.metrolist.shared.youtube.benchmark.PlaybackBenchmarkProgress
import com.metrolist.shared.youtube.benchmark.PlaybackBenchmarkReport
import com.metrolist.shared.youtube.benchmark.PlaybackBenchmarkRunner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

internal data class AutoPlaylistPresentationInput(
    val type: String,
    val songs: List<SongItem>,
    val metadataRevision: Long,
    val collectionEntries: List<CachedAudioEntity>,
    val query: String,
    val collectionSort: CollectionSort,
    val collectionDirection: SortDirection,
    val playCounts: Map<String, Int>,
    val playlistSort: PlaylistSongSort,
    val playlistDirection: SortDirection,
    val topDirection: SortDirection,
    val reorder: Boolean = false,
    val likedSongRecency: List<String> = emptyList(),
    val listeningTimes: Map<String, Long> = emptyMap(),
    val downloadFilter: DownloadPlaylistFilterState = DownloadPlaylistFilterState(),
    val cachedCustomOrder: List<String> = emptyList(),
    val artistAliases: Map<String, String> =
        if ((type == "cached" || type == "downloaded") && collectionSort == CollectionSort.ARTIST) {
            ArtistNameAliases.aliases
        } else {
            emptyMap()
        },
)

internal fun AutoPlaylistPresentationInput.withSongSorting(
    locked: Boolean,
    listeningTimes: () -> Map<String, Long>,
): AutoPlaylistPresentationInput =
    copy(
        reorder =
            when (type) {
                "liked" -> playlistSort.isReordering(locked, true)
                "cached" -> collectionSort.isReordering(locked, true)
                else -> false
            },
        listeningTimes = if (playlistSort == PlaylistSongSort.LISTENING_TIME) listeningTimes() else emptyMap(),
    )

internal suspend fun prepareAutoPlaylistSongs(
    input: AutoPlaylistPresentationInput,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
): List<SongItem> =
    withContext(dispatcher) {
        with(input) {
            when (type) {
                "downloaded", "cached" -> {
                    val entries = collectionEntries.associateBy(CachedAudioEntity::songId)
                    val filtered = if (type == "downloaded") downloadFilter.apply(songs) else songs
                    val effectiveSort =
                        if (type == "cached") {
                            collectionSort
                        } else {
                            collectionSort.takeUnless { it == CollectionSort.MANUAL } ?: CollectionSort.NEWEST
                        }
                    filtered.presentCollection(
                        query,
                        effectiveSort,
                        collectionDirection,
                        customOrder = if (type == "cached") cachedCustomOrder else emptyList(),
                        artistAliases = artistAliases,
                    ) { song ->
                        entries[song.id]?.let { entry ->
                            CollectionMeta(
                                timestamp = entry.cachedAt,
                                fileSize = entry.fileSize,
                                lastAccessed = entry.lastAccessedAt,
                                playCount = playCounts[song.id] ?: 0,
                            )
                        }
                    }
                }

                "top100" -> {
                    songs.sortedForTopPlaylist(topDirection).filterForPlaylistSearch(query)
                }

                "liked" -> {
                    val ordered =
                        if (reorder) {
                            songs
                        } else {
                            songs.sortedForLikedPlaylist(
                                playlistSort,
                                playlistDirection,
                                likedSongRecency,
                                listeningTimes,
                            )
                        }
                    ordered.filterForPlaylistSearch(query)
                }

                "uploaded" -> {
                    songs.sortedForPlaylist(playlistSort, playlistDirection, listeningTimes = listeningTimes).filterForPlaylistSearch(query)
                }

                else -> {
                    songs.filterForPlaylistSearch(query)
                }
            }
        }
    }

internal suspend fun prepareCachedCollectionSongs(
    entries: List<CachedAudioEntity>,
    storedSongs: Map<String, Song>,
    playCounts: Map<String, Int>,
    sorting: SavedPlaylistCollectionSorting,
    customOrder: List<String>,
    artistAliases: Map<String, String> = if (sorting.sort == CollectionSort.ARTIST) ArtistNameAliases.aliases else emptyMap(),
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
): List<SongItem> {
    if (entries.isEmpty()) return emptyList()
    val rawSongs =
        withContext(dispatcher) {
            entries.map { entry -> entry.toSongItem(storedSongs[entry.songId]) }
        }
    return prepareAutoPlaylistSongs(
        AutoPlaylistPresentationInput(
            type = "cached",
            songs = rawSongs,
            metadataRevision = 0L,
            collectionEntries = entries,
            query = "",
            collectionSort = sorting.sort,
            collectionDirection = sorting.direction,
            playCounts = playCounts,
            playlistSort = PlaylistSongSort.ORIGINAL,
            playlistDirection = SortDirection.ASCENDING,
            topDirection = SortDirection.DESCENDING,
            cachedCustomOrder = customOrder,
            artistAliases = artistAliases,
        ),
        dispatcher = dispatcher,
    )
}

internal suspend fun loadOrderedCachedSongs(
    database: MusicDatabase,
    settings: Settings = Settings.shared,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    filterEntries: suspend (List<CachedAudioEntity>) -> List<CachedAudioEntity> = { it },
): List<SongItem> {
    val sorting =
        settings.playlistCollectionSorting(
            "special:cached",
            settings.cachedCollectionSort,
            settings.cachedCollectionSortDirection,
        )
    val customOrder = if (sorting.sort == CollectionSort.MANUAL) settings.cachedSongsOrder() else emptyList()
    val cachedEntries = filterEntries(database.dao().cachedAudioByKind(KIND_CACHE).first())
    if (cachedEntries.isEmpty()) return emptyList()
    val storedSongs =
        withContext(Dispatchers.IO) {
            database.dao().getSongsByIds(cachedEntries.map { it.songId }).associateBy { it.id }
        }
    val playCounts =
        if (sorting.sort == CollectionSort.MOST_PLAYED) {
            database.collectionPlayCounts(cachedEntries.map { it.songId }).first()
        } else {
            emptyMap()
        }
    return prepareCachedCollectionSongs(
        entries = cachedEntries,
        storedSongs = storedSongs,
        playCounts = playCounts,
        sorting = sorting,
        customOrder = customOrder,
        artistAliases = if (sorting.sort == CollectionSort.ARTIST) settings.artistNameAliases else emptyMap(),
        dispatcher = dispatcher,
    )
}

data class HistoryUiState(
    val entries: List<HistoryEntry> = emptyList(),
    val displayedEntries: List<HistoryEntry> = emptyList(),
    val uiEntries: List<HistoryEntryUi> = emptyList(),
    val uiDisplayedEntries: List<HistoryEntryUi> = emptyList(),
    val query: String = "",
    val sortMode: HistorySortMode = HistorySortMode.NEWEST,
    val sortDirection: SortDirection = SortDirection.DESCENDING,
    val selectedIds: Set<Long> = emptySet(),
    val isLoading: Boolean = true,
    val hasMore: Boolean = false,
    val isDeleting: Boolean = false,
    val canDeleteRemote: Boolean = false,
    val error: HistoryError? = null,
)

enum class HistoryError { LOAD, DELETE }

class HistoryViewModel internal constructor(
    private val readPage: suspend (Int, Int, String, HistorySortMode, SortDirection) -> List<HistoryEntry>,
    private val readIds: suspend (String) -> Set<Long>,
    private val delete: suspend (Set<Long>, Boolean) -> Unit,
    private val update: suspend (Long, String, String, String?) -> Unit,
    private val sync: suspend () -> Boolean,
    private val canDeleteRemote: () -> Boolean,
    private val applicationScope: CoroutineScope,
) : ViewModel() {
    constructor(repository: PlayHistoryRepository, applicationScope: CoroutineScope) : this(
        repository::getHistoryPage,
        repository::getHistoryIds,
        repository::deleteHistoryEntries,
        repository::updateHistoryEntry,
        repository::syncFromYouTubeHistory,
        { GlobalYouTubeRepository.instance.isHistorySyncEnabled() },
        applicationScope,
    )

    private val _uiState = MutableStateFlow(HistoryUiState())
    val uiState: StateFlow<HistoryUiState> = _uiState.asStateFlow()
    private var loadJob: Job? = null
    private var pageJob: Job? = null
    private var selectionJob: Job? = null
    private val pageSize = 100
    private var failedDeletion: Pair<Set<Long>, Boolean>? = null

    init {
        loadHistory()
    }

    fun loadHistory() = reload(syncRemote = true)

    private suspend fun page(
        state: HistoryUiState,
        offset: Int = 0,
    ) = readPage(pageSize, offset, state.query, state.sortMode, state.sortDirection)

    private suspend fun publish(
        entries: List<HistoryEntry>,
        hasMore: Boolean,
    ) {
        // Offset pages can overlap when playback inserts a newer history row.
        val uniqueEntries = entries.distinctBy(HistoryEntry::id)
        val rows =
            withContext(Dispatchers.Default) {
                uniqueEntries.map { entry ->
                    HistoryEntryUi(
                        entry.id.toString(),
                        entry.songId,
                        entry.title,
                        entry.artists,
                        entry.album,
                        entry.thumbnailUrl,
                        entry.playedAt,
                        entry.remoteFeedbackToken,
                        entry.playTimeMs,
                        entry.remoteDateLabel,
                        entry.remoteOrder,
                        hasEstimatedDate = entry.source == "YOUTUBE" && entry.playTimeMs == null,
                    )
                }
            }
        _uiState.value =
            _uiState.value.copy(
                entries = uniqueEntries,
                displayedEntries = uniqueEntries,
                uiEntries = rows,
                uiDisplayedEntries = rows,
                hasMore = hasMore,
                isLoading = false,
            )
    }

    private fun reload(syncRemote: Boolean = false) {
        loadJob?.cancel()
        pageJob?.cancel()
        selectionJob?.cancel()
        _uiState.value = _uiState.value.copy(isLoading = true, error = null)
        val state = _uiState.value
        loadJob =
            viewModelScope.launch {
                try {
                    val local = page(state)
                    publish(local, local.size == pageSize)
                    _uiState.value = _uiState.value.copy(canDeleteRemote = canDeleteRemote())
                    if (syncRemote) {
                        val synced =
                            try {
                                sync()
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                false
                            }
                        if (synced) {
                            pageJob?.cancel()
                            val refreshed = page(state)
                            publish(refreshed, refreshed.size == pageSize)
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    _uiState.value = _uiState.value.copy(isLoading = false, error = HistoryError.LOAD)
                }
            }
    }

    fun retry() {
        val failed = failedDeletion
        if (_uiState.value.error == HistoryError.DELETE && failed != null) {
            deleteEntries(failed.first, failed.second)
        } else {
            loadHistory()
        }
    }

    fun setQuery(query: String) {
        if (_uiState.value.query == query) return
        _uiState.value = _uiState.value.copy(query = query, selectedIds = emptySet())
        reload()
    }

    fun setSortMode(sortMode: HistorySortMode) {
        if (_uiState.value.sortMode == sortMode) return
        _uiState.value = _uiState.value.copy(sortMode = sortMode, sortDirection = sortMode.defaultDirection, selectedIds = emptySet())
        reload()
    }

    fun setSortDirection(direction: SortDirection) {
        if (_uiState.value.sortDirection == direction) return
        _uiState.value = _uiState.value.copy(sortDirection = direction)
        reload()
    }

    fun toggleSelection(id: Long) {
        selectionJob?.cancel()
        val selected = _uiState.value.selectedIds
        _uiState.value = _uiState.value.copy(selectedIds = if (id in selected) selected - id else selected + id)
    }

    fun selectAll(ids: Set<Long>) {
        selectionJob?.cancel()
        if (ids.isEmpty() || !_uiState.value.hasMore) {
            _uiState.value = _uiState.value.copy(selectedIds = ids)
            return
        }
        val query = _uiState.value.query
        selectionJob =
            viewModelScope.launch {
                try {
                    val selected = readIds(query)
                    _uiState.value = _uiState.value.copy(selectedIds = selected)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    _uiState.value = _uiState.value.copy(error = HistoryError.LOAD)
                }
            }
    }

    fun loadMore() {
        if (!_uiState.value.hasMore || _uiState.value.isLoading || pageJob?.isActive == true || _uiState.value.isDeleting) return
        val state = _uiState.value
        pageJob =
            viewModelScope.launch {
                try {
                    val next = page(state, state.entries.size)
                    publish(state.entries + next, next.size == pageSize)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    _uiState.value = _uiState.value.copy(error = HistoryError.LOAD)
                }
            }
    }

    fun deleteEntry(
        id: Long,
        deleteRemote: Boolean,
    ) = deleteEntries(setOf(id), deleteRemote)

    fun deleteEntries(
        ids: Set<Long>,
        deleteRemote: Boolean,
    ) {
        if (ids.isEmpty() || _uiState.value.isDeleting) return
        pageJob?.cancel()
        selectionJob?.cancel()
        loadJob?.cancel()
        _uiState.value = _uiState.value.copy(isDeleting = true, isLoading = false, error = null)
        val result = applicationScope.async(Dispatchers.Main.immediate) { delete(ids, deleteRemote) }
        viewModelScope.launch {
            try {
                result.await()
                failedDeletion = null
                _uiState.value = _uiState.value.copy(selectedIds = emptySet())
                val state = _uiState.value
                val limit = maxOf(pageSize, state.entries.size)
                try {
                    val refreshed = readPage(limit, 0, state.query, state.sortMode, state.sortDirection)
                    publish(refreshed, refreshed.size == limit)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    publish(state.entries.filterNot { it.id in ids }, state.hasMore)
                    _uiState.value = _uiState.value.copy(error = HistoryError.LOAD)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                failedDeletion = ids to deleteRemote
                _uiState.value = _uiState.value.copy(error = HistoryError.DELETE)
            } finally {
                _uiState.value = _uiState.value.copy(isDeleting = false)
            }
        }
    }

    fun updateEntry(
        id: Long,
        title: String,
        artists: String,
        album: String?,
    ) {
        val result = applicationScope.async(Dispatchers.Main.immediate) { update(id, title, artists, album) }
        viewModelScope.launch {
            result.await()
            reload()
        }
    }
}

class HomeSectionViewModel(
    section: HomeSection,
) : ViewModel() {
    val shared = BrowseViewModel(section.browseId, section.params, section.title, viewModelScope, initialSection = section)
    private var artworkCacheRevision = System.nanoTime()

    fun updateSongMetadata(song: SongItem) {
        shared.updateSongMetadata(song.copy(thumbnail = song.thumbnail.withArtworkCacheRevision(++artworkCacheRevision)))
    }
}

class PlaybackBenchmarkViewModel(
    private val runner: PlaybackBenchmarkRunner,
    context: Context,
) : ViewModel() {
    val progress: StateFlow<PlaybackBenchmarkProgress> = runner.progress
    private val _report = MutableStateFlow<PlaybackBenchmarkReport?>(null)
    val report: StateFlow<PlaybackBenchmarkReport?> = _report.asStateFlow()
    private var runJob: Job? = null
    private val wakeLock =
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Metrolist:PlaybackBenchmark")
            .apply { setReferenceCounted(false) }

    fun run(
        config: PlaybackBenchmarkConfig,
        onFinished: (PlaybackBenchmarkReport) -> Unit = {},
    ) {
        val previous = runJob
        previous?.cancel()
        _report.value = null
        runJob =
            viewModelScope.launch {
                previous?.cancelAndJoin()
                val caseBudgetMs =
                    config.playbackWindowPerCaseMs +
                        2 * config.seekSettleTimeoutMs +
                        60_000L
                wakeLock.acquire((caseBudgetMs * config.samples.size * config.selectedProfiles.size) + 60_000L)
                try {
                    runner.run(config).also { report ->
                        _report.value = report
                        onFinished(report)
                    }
                } finally {
                    if (wakeLock.isHeld) wakeLock.release()
                }
            }
    }

    fun cancel() {
        runJob?.cancel()
    }

    override fun onCleared() {
        cancel()
        if (wakeLock.isHeld) wakeLock.release()
    }
}

@UnstableApi
class PlaybackViewModel(
    application: Application,
    private val imageLoader: ImageLoader,
    val playerConnection: PlayerConnection,
) : AndroidViewModel(application) {
    companion object {
        private const val TAG = "PlaybackViewModel"
    }

    private val initStartTime: Long = SystemClock.elapsedRealtime()

    init {
        Timber.tag(TAG).d("PlayerConnection ready elapsed=%dms", SystemClock.elapsedRealtime() - initStartTime)
    }

    val isPlaying: StateFlow<Boolean> = playerConnection.isPlaying
    val currentSong: StateFlow<SongItem?> = playerConnection.currentSong
    val currentPosition: StateFlow<Long> = playerConnection.currentPosition
    val duration: StateFlow<Long> = playerConnection.duration
    val progress: StateFlow<Float> = playerConnection.progress

    val canSkipPrevious: StateFlow<Boolean> = playerConnection.canSkipPrevious
    val canSkipNext: StateFlow<Boolean> = playerConnection.canSkipNext

    val repeatMode: StateFlow<Int> = playerConnection.repeatMode
    val shuffleModeEnabled: StateFlow<Boolean> = playerConnection.shuffleModeEnabled

    val playbackState: StateFlow<PlayerConnection.PlaybackState> = playerConnection.playbackState

    private val _seedColor = MutableStateFlow<Color?>(null)
    val seedColor: StateFlow<Color?> = _seedColor.asStateFlow()
    private var seedArtworkUrl: String? = null

    val hasMedia: StateFlow<Boolean> =
        currentSong
            .map { it != null }
            .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    init {
        viewModelScope.launch {
            combine(
                currentSong.map { it?.thumbnail }.distinctUntilChanged(),
                snapshotFlow { Settings.shared.materialYouEnabled && Settings.shared.dynamicTheme },
            ) { thumbnail, enabled -> thumbnail.takeIf { enabled } }
                .distinctUntilChanged()
                .collectLatestWhileVisible(artworkUiVisible(application)) { url ->
                    if (url != null) {
                        extractColor(url)
                    } else {
                        seedArtworkUrl = null
                        _seedColor.value = null
                    }
                }
        }
    }

    private suspend fun extractColor(url: String) {
        if (seedArtworkUrl == url) return
        try {
            val request =
                ImageRequest
                    .Builder(getApplication())
                    .artworkColors(url)
                    .allowHardware(false)
                    .build()
            val result = imageLoader.execute(request)
            _seedColor.value =
                if (result is SuccessResult) {
                    val bitmap = result.image.toBitmap()
                    withContext(Dispatchers.Default) { bitmap.extractThemeColor() }
                } else {
                    null
                }
            seedArtworkUrl = url.takeIf { result is SuccessResult }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            seedArtworkUrl = null
            _seedColor.value = null
        }
    }

    fun togglePlayPause() = playerConnection.togglePlayPause()

    fun seekTo(position: Long) = playerConnection.seekTo(position)

    fun skipToNext() = playerConnection.skipToNext()

    fun skipToPrevious() = playerConnection.skipToPrevious()

    fun setRepeatMode(mode: Int) = playerConnection.setRepeatMode(mode)

    fun toggleShuffle() = playerConnection.toggleShuffle()

    fun cycleRepeatMode() {
        val nextMode =
            when (repeatMode.value) {
                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_OFF
                else -> Player.REPEAT_MODE_OFF
            }
        setRepeatMode(nextMode)
    }
}
