package com.metrolist.android.ui.screens

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.metrolist.android.LocalMiniPlayerBottomInset
import com.metrolist.android.playback.LocalPlayerConnection
import com.metrolist.android.playback.SongDownloadManager
import com.metrolist.android.ui.component.SwipeGestureHandler
import com.metrolist.android.ui.components.handleItemClick
import com.metrolist.android.ui.download.rememberDownloadPermissionGate
import com.metrolist.android.ui.menu.AlbumMenu
import com.metrolist.android.ui.menu.ArtistMenu
import com.metrolist.android.ui.menu.PlaylistMenu
import com.metrolist.android.ui.menu.PodcastMenu
import com.metrolist.android.ui.menu.SongMenu
import com.metrolist.android.utils.CrashHandler
import com.metrolist.android.utils.startActivitySafely
import com.metrolist.android.viewmodels.BrowseViewModel
import com.metrolist.android.viewmodels.HistoryError
import com.metrolist.android.viewmodels.HistoryViewModel
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.delete
import com.metrolist.shared.generated.resources.delete_failed
import com.metrolist.shared.generated.resources.edit
import com.metrolist.shared.generated.resources.error
import com.metrolist.shared.generated.resources.error_unknown
import com.metrolist.shared.generated.resources.removed_from_library
import com.metrolist.shared.generated.resources.saved_to_library
import com.metrolist.shared.generated.resources.share_album
import com.metrolist.shared.generated.resources.share_song
import com.metrolist.shared.generated.resources.unable_to_load_podcast
import com.metrolist.shared.generated.resources.unable_to_update_podcast
import com.metrolist.shared.model.AlbumItem
import com.metrolist.shared.model.ArtistItem
import com.metrolist.shared.model.BuiltinPlaylist
import com.metrolist.shared.model.EpisodeItem
import com.metrolist.shared.model.HistoryEntryUi
import com.metrolist.shared.model.PlaylistItem
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.toSongItem
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.state.PodcastLibrary
import com.metrolist.shared.state.SongLikeState
import com.metrolist.shared.ui.components.PlayerMenuAction
import com.metrolist.shared.ui.components.PopupContent
import com.metrolist.shared.ui.components.isLikedAsState
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.menu.BuiltinPlaylistMenuButton
import com.metrolist.shared.ui.screens.BrowseContent
import com.metrolist.shared.ui.screens.DeleteHistoryDialog
import com.metrolist.shared.ui.screens.EditHistoryDialog
import com.metrolist.shared.ui.screens.HistoryContent
import com.metrolist.shared.ui.screens.PodcastContent
import com.metrolist.shared.utils.Logger
import com.metrolist.shared.utils.ShareUrls
import com.metrolist.shared.utils.formatHistoryMonth
import com.metrolist.shared.viewmodels.PodcastPager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf

@Composable
fun BrowseScreen(
    browseId: String,
    params: String? = null,
    title: String? = null,
    startVideo: Boolean = false,
    artistId: String? = null,
    onBackClick: () -> Unit = {},
    onNavigateToAlbum: (String) -> Unit = {},
    onNavigateToArtist: (String) -> Unit = {},
    onNavigateToPlaylist: (String, String?) -> Unit = { _, _ -> },
    onNavigateToPodcast: (String) -> Unit = {},
    onNavigateToBrowse: (String, String?, String) -> Unit = { _, _, _ -> },
) {
    val shareAlbumText = stringResource(Res.string.share_album)
    val shareSongText = stringResource(Res.string.share_song)
    val viewModel: BrowseViewModel =
        koinViewModel(
            key = listOf(browseId, params, artistId).joinToString("|"),
            parameters = { parametersOf(browseId, params, title, artistId) },
        )
    val page = viewModel.shared.page

    var selectedMenuSong by remember { mutableStateOf<SongItem?>(null) }
    var selectedMenuAlbum by remember { mutableStateOf<AlbumItem?>(null) }
    var selectedMenuArtist by remember { mutableStateOf<ArtistItem?>(null) }
    var selectedMenuPlaylist by remember { mutableStateOf<PlaylistItem?>(null) }
    val playerConnection = LocalPlayerConnection.current
    val currentSong = playerConnection?.currentSong?.collectAsStateWithLifecycle() ?: remember { mutableStateOf(null) }
    val isPlaying = playerConnection?.isPlaying?.collectAsStateWithLifecycle() ?: remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val pageTitle = page.title ?: title
    val songs = page.sections.flatMap { it.items }.filterIsInstance<SongItem>()
    // Song-only pages get the same Play and Shuffle row as expanded Home shelves.
    val showSongActions = songs.isNotEmpty() && page.sections.all { section -> section.items.all { it is SongItem } }

    BrowseContent(
        page = page,
        hasMore = viewModel.shared.hasMore,
        browseId = browseId,
        title = pageTitle,
        isLoading = viewModel.shared.isLoading,
        isLoadingMore = viewModel.shared.isLoadingMore,
        error = stringResource(Res.string.error).takeIf { viewModel.shared.loadFailed },
        onRetry = viewModel.shared::load,
        onBackClick = onBackClick,
        onItemClick = { item, songs ->
            handleItemClick(
                item,
                onNavigateToAlbum,
                onNavigateToArtist,
                onNavigateToPlaylist,
                onNavigateToPodcast,
                playerConnection,
                scope,
                onNavigateToBrowse,
                songs,
                startVideo = startVideo,
            )
        },
        onItemLongClick = {
            if (it is SongItem) selectedMenuSong = it
            if (it is AlbumItem) selectedMenuAlbum = it
            if (it is ArtistItem) selectedMenuArtist = it
            if (it is PlaylistItem) selectedMenuPlaylist = it
        },
        loadMoreError = stringResource(Res.string.error).takeIf { viewModel.shared.loadMoreFailed },
        onLoadMore = viewModel.shared::loadMore,
        onLoadMoreRetry = viewModel.shared::loadMore,
        contentPadding = PaddingValues(bottom = LocalMiniPlayerBottomInset.current),
        currentSongId = remember(currentSong) { derivedStateOf { currentSong.value?.id } },
        isPlaying = isPlaying,
        songContainer = { song, content ->
            SwipeGestureHandler(
                onSwipeLeft = { playerConnection?.addToQueue(song) },
                onSwipeRight = { playerConnection?.addToQueue(song, playNext = true) },
                enabled = playerConnection != null && Settings.shared.swipeToSong,
                content = content,
            )
        },
        headerContent =
            if (showSongActions) {
                {
                    HomeSectionActions(
                        onPlayAll = { playerConnection?.playQueue(songs, queueTitle = pageTitle, startVideo = false) },
                        onShuffle = { playerConnection?.shuffleQueue(songs, queueTitle = pageTitle) },
                    )
                }
            } else {
                null
            },
    )

    val context = LocalContext.current

    fun withAlbumSongs(
        album: AlbumItem,
        action: (List<SongItem>) -> Unit,
    ) {
        scope.launch {
            GlobalYouTubeRepository.instance
                .getAlbum(album.id)
                ?.songs
                ?.takeIf { it.isNotEmpty() }
                ?.let(action)
        }
    }

    PopupContent(selectedMenuArtist) { artist ->
        ArtistMenu(
            artist = artist,
            onDismiss = { selectedMenuArtist = null },
            onShuffle = {
                scope.launch {
                    playerConnection?.shuffleQueue(
                        GlobalYouTubeRepository.instance.getArtistSongs(artist.id),
                        artist.title,
                        songsOnly = true,
                    )
                }
            },
        )
    }
    PopupContent(selectedMenuPlaylist) { playlist ->
        PlaylistMenu(
            playlist = playlist,
            onDismiss = { selectedMenuPlaylist = null },
            onPlay = { playerConnection?.playPlaylist(playlist.id, playlist.title) },
            onShuffle = { playerConnection?.playPlaylist(playlist.id, playlist.title, shuffle = true) },
        )
    }
    PopupContent(selectedMenuAlbum) { album ->
        AlbumMenu(
            album = album,
            onDismiss = { selectedMenuAlbum = null },
            onPlay = { playerConnection?.playAlbum(album.id, album.title) },
            onShuffle = { playerConnection?.playAlbum(album.id, album.title, shuffle = true) },
            onShare = {
                val chooser =
                    Intent
                        .createChooser(
                            Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, ShareUrls.album(album.id))
                            },
                            shareAlbumText,
                        ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                context.startActivitySafely(chooser)
            },
            onPlayNext = {
                withAlbumSongs(album) { songs -> playerConnection?.addToQueue(songs, playNext = true) }
            },
            onAddToQueue = { withAlbumSongs(album) { songs -> playerConnection?.addToQueue(songs) } },
            onGoToArtist = onNavigateToArtist,
        )
    }
    PopupContent(selectedMenuSong) { song ->
        SongMenu(
            song = song,
            isLiked = SongLikeState.isLikedAsState(song.id),
            onDismiss = { selectedMenuSong = null },
            onStartRadio = playerConnection?.let { connection -> { connection.startRadio(song) } },
            onPlayNext = { playerConnection?.addToQueue(song, playNext = true) },
            onAddToQueue = { playerConnection?.addToQueue(song) },
            onLike = { SongLikeState.toggleLike(song) },
            onShare = {
                val chooser =
                    Intent
                        .createChooser(
                            Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, ShareUrls.song(song.id))
                            },
                            shareSongText,
                        ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                context.startActivitySafely(chooser)
            },
            onGoToAlbum = { song.album?.id?.let(onNavigateToAlbum) },
            onGoToArtist = onNavigateToArtist,
        )
    }
}

class CrashLogsActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(CrashHandler.logsIntent(this))
        finish()
    }
}

@Composable
fun HistoryScreen(
    onNavigateBack: () -> Unit,
    viewModel: HistoryViewModel = koinViewModel(),
) {
    LaunchedEffect(
        Settings.shared.innerTubeCookie,
        Settings.shared.dataSyncId,
        Settings.shared.innerTubeAuthUser,
        Settings.shared.ytmSync,
        Settings.shared.pauseListenHistory,
    ) { viewModel.loadHistory() }
    val uiState by viewModel.uiState.collectAsState()
    val playerConnection = LocalPlayerConnection.current ?: return
    var menuEntry by remember { mutableStateOf<HistoryEntryUi?>(null) }
    var editEntry by remember { mutableStateOf<HistoryEntryUi?>(null) }
    var deleteEntry by remember { mutableStateOf<HistoryEntryUi?>(null) }
    val entries = uiState.uiEntries
    val displayedEntries = uiState.uiDisplayedEntries

    HistoryContent(
        headerActions = { BuiltinPlaylistMenuButton(BuiltinPlaylist.HISTORY, koinInject<MusicDatabase>()) },
        entries = entries,
        onLoadMore = if (uiState.hasMore) viewModel::loadMore else null,
        displayedEntries = displayedEntries,
        query = uiState.query,
        sortMode = uiState.sortMode,
        sortDirection = uiState.sortDirection,
        onSortDirectionChange = viewModel::setSortDirection,
        selectedIds = uiState.selectedIds.mapTo(mutableSetOf(), Long::toString),
        isLoading = uiState.isLoading,
        isDeleting = uiState.isDeleting,
        error =
            when (uiState.error) {
                HistoryError.DELETE -> stringResource(Res.string.delete_failed)
                HistoryError.LOAD -> stringResource(Res.string.error_unknown)
                null -> null
            },
        canDeleteRemote = uiState.canDeleteRemote,
        onQueryChange = viewModel::setQuery,
        onSortChange = viewModel::setSortMode,
        onRefresh = viewModel::retry,
        onPlay = { playerConnection.playSong(it.toSongItem(), url = "") },
        onSongMenu = { menuEntry = it },
        onToggleSelection = { viewModel.toggleSelection(it.toLong()) },
        onSelectAll = { viewModel.selectAll(it.mapTo(mutableSetOf(), String::toLong)) },
        onUpdate = { entry, title, artists, album ->
            viewModel.updateEntry(entry.id.toLong(), title, artists, album)
        },
        onDelete = { entry, alsoRemote ->
            viewModel.deleteEntry(entry.id.toLong(), deleteRemote = alsoRemote)
        },
        onDeleteSelected = { ids, alsoRemote ->
            viewModel.deleteEntries(ids.mapTo(mutableSetOf(), String::toLong), deleteRemote = alsoRemote)
        },
        formatMonth = { formatHistoryMonth(it) },
        onNavigateBack = onNavigateBack,
        showInlineEntryMenu = false,
        contentPadding = PaddingValues(bottom = LocalMiniPlayerBottomInset.current),
    )
    menuEntry?.let { entry ->
        val song = entry.toSongItem()
        SongMenu(
            song = song,
            isLiked = SongLikeState.isLikedAsState(song.id),
            onDismiss = { menuEntry = null },
            onStartRadio = { playerConnection.startRadio(song) },
            onPlayNext = { playerConnection.addToQueue(song, playNext = true) },
            onAddToQueue = { playerConnection.addToQueue(song) },
            onLike = { SongLikeState.toggleLike(song) },
            showEditAction = false,
            leadingPrimaryActions =
                listOf(
                    PlayerMenuAction(MetrolistIcons.Outlined.Edit, stringResource(Res.string.edit)) {
                        menuEntry = null
                        editEntry = entry
                    },
                ),
            trailingPrimaryActions =
                listOf(
                    PlayerMenuAction(MetrolistIcons.Outlined.Delete, stringResource(Res.string.delete)) {
                        menuEntry = null
                        deleteEntry = entry
                    },
                ),
        )
    }
    PopupContent(editEntry) { entry ->
        EditHistoryDialog(
            entry = entry,
            onDismiss = { editEntry = null },
            onSave = { title, artists, album ->
                viewModel.updateEntry(entry.id.toLong(), title, artists, album)
                editEntry = null
            },
        )
    }
    PopupContent(deleteEntry) { entry ->
        DeleteHistoryDialog(
            entry = entry,
            canDeleteRemote = uiState.canDeleteRemote && !entry.remoteFeedbackToken.isNullOrBlank(),
            onDismiss = { deleteEntry = null },
            onDelete = { alsoRemote ->
                viewModel.deleteEntry(entry.id.toLong(), deleteRemote = alsoRemote)
                deleteEntry = null
            },
        )
    }
}

@Composable
fun PodcastScreen(
    podcastId: String,
    onNavigateBack: () -> Unit,
    onChannelClick: (String) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val playerConnection = LocalPlayerConnection.current
    val database: MusicDatabase = koinInject()
    val downloadManager: SongDownloadManager = koinInject()
    val requireDownloadPermission = rememberDownloadPermissionGate()
    val pager =
        remember(podcastId) {
            PodcastPager(scope, GlobalYouTubeRepository.instance.podcastPageLoader(podcastId))
        }
    val paging by pager.state.collectAsState()
    val page = paging.page
    var isSaving by remember(podcastId) { mutableStateOf(false) }
    var showPodcastMenu by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(pager) { pager.loadMore() }
    DisposableEffect(pager) { onDispose { pager.cancel() } }
    LaunchedEffect(pager, database) {
        try {
            database.dao().savedPodcastEpisodesByCreateDateAsc().collect { songs ->
                pager.updateSavedEpisodes(
                    songs.map {
                        EpisodeItem(id = it.id, title = it.title, thumbnail = it.thumbnailUrl, saved = true)
                    },
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Logger.w("PodcastScreen", "Saved episode membership loading failed", failure)
        }
    }

    fun withAllEpisodes(action: (List<SongItem>) -> Unit) {
        scope.launch {
            try {
                val songs = mutableListOf<SongItem>()
                GlobalYouTubeRepository.instance.getPodcastPages(podcastId, initialPage = page).collect { delta ->
                    songs += delta.episodes.map { it.toSongItem(delta.podcast.title) }
                }
                action(songs)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.w("PodcastScreen", "Podcast loading failed", failure)
                snackbarHostState.showSnackbar(getString(Res.string.unable_to_load_podcast))
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        val currentPage = page
        val currentSong by playerConnection?.currentSong?.collectAsState() ?: remember { mutableStateOf(null) }
        val isPlaying by playerConnection?.isPlaying?.collectAsState() ?: remember { mutableStateOf(false) }
        PodcastContent(
            page = currentPage,
            isLoading = paging.isLoading || (page == null && paging.error == null),
            isSaving = isSaving,
            error = paging.error?.let { stringResource(Res.string.unable_to_load_podcast) },
            onBackClick = onNavigateBack,
            onChannelClick = onChannelClick,
            onRetry = pager::retry,
            onLoadMore = pager::loadMore,
            currentEpisodeId = currentSong?.id,
            isPlaying = isPlaying,
            onPlay = { withAllEpisodes { playerConnection?.playQueue(it, queueTitle = currentPage?.podcast?.title, finite = true) } },
            onToggleSaved = {
                currentPage?.let { loaded ->
                    scope.launch {
                        val saved = !loaded.saved
                        isSaving = true
                        PodcastLibrary
                            .setPodcastSaved(database, loaded.podcast, saved)
                            .onSuccess {
                                pager.updatePage { it.copy(saved = saved) }
                                snackbarHostState.showSnackbar(
                                    getString(if (saved) Res.string.saved_to_library else Res.string.removed_from_library),
                                )
                            }.onFailure {
                                snackbarHostState.showSnackbar(
                                    it.message ?: getString(Res.string.unable_to_update_podcast),
                                )
                            }
                        isSaving = false
                    }
                }
            },
            onPodcastMenuClick = { showPodcastMenu = true },
            onEpisodeClick = { episode ->
                playerConnection?.playSong(episode.toSongItem(currentPage?.podcast?.title), "")
            },
            onToggleEpisodeSaved = { episode ->
                scope.launch {
                    PodcastLibrary.setEpisodeSaved(database, episode, !episode.saved).onSuccess { updated ->
                        pager.updatePage { latest ->
                            latest.copy(episodes = latest.episodes.map { if (it.id == updated.id) updated else it })
                        }
                    }
                }
            },
            onPlayNext = { playerConnection?.addToQueue(it.toSongItem(currentPage?.podcast?.title), playNext = true) },
            onAddToQueue = { playerConnection?.addToQueue(it.toSongItem(currentPage?.podcast?.title)) },
            onDownload = { episode ->
                requireDownloadPermission {
                    scope.launch { downloadManager.download(episode.toSongItem(currentPage?.podcast?.title)) }
                }
            },
            onShare = { episode ->
                context.startActivity(
                    Intent.createChooser(
                        Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, ShareUrls.youtubeMusicSong(episode.id))
                        },
                        null,
                    ),
                )
            },
            contentPadding = PaddingValues(bottom = LocalMiniPlayerBottomInset.current),
        )
        SnackbarHost(
            hostState = snackbarHostState,
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = LocalMiniPlayerBottomInset.current),
        )

        PopupContent(currentPage.takeIf { showPodcastMenu }) { currentPage ->
            PodcastMenu(
                podcast = currentPage.podcast,
                onDismiss = { showPodcastMenu = false },
                onPlay = { withAllEpisodes { playerConnection?.playQueue(it, queueTitle = currentPage.podcast.title, finite = true) } },
                onShuffle = { withAllEpisodes { playerConnection?.shuffleQueue(it, currentPage.podcast.title, finite = true) } },
                // Episodes load newest first.
                onPlayOldestFirst = {
                    withAllEpisodes { playerConnection?.playQueue(it.asReversed(), queueTitle = currentPage.podcast.title, finite = true) }
                },
                onPlayNext = { withAllEpisodes { playerConnection?.addToQueue(it, playNext = true) } },
                onAddToQueue = { withAllEpisodes { playerConnection?.addToQueue(it) } },
                onShare = {
                    context.startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, ShareUrls.podcast(currentPage.podcast.id))
                            },
                            null,
                        ),
                    )
                },
            )
        }
    }
}
