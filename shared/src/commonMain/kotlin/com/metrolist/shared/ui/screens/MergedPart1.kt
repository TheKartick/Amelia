package com.metrolist.shared.ui.screens

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.metrolist.shared.api.lastfm.LastFM
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.album
import com.metrolist.shared.generated.resources.albums
import com.metrolist.shared.generated.resources.artist
import com.metrolist.shared.generated.resources.artist_play_all
import com.metrolist.shared.generated.resources.artists
import com.metrolist.shared.generated.resources.back
import com.metrolist.shared.generated.resources.browse
import com.metrolist.shared.generated.resources.cached_playlist
import com.metrolist.shared.generated.resources.cancel
import com.metrolist.shared.generated.resources.clear
import com.metrolist.shared.generated.resources.clear_recent_from_searches_question
import com.metrolist.shared.generated.resources.clear_recent_searches_question
import com.metrolist.shared.generated.resources.clear_search_history
import com.metrolist.shared.generated.resources.clear_section
import com.metrolist.shared.generated.resources.collection_sort_most_played
import com.metrolist.shared.generated.resources.collection_sort_newest
import com.metrolist.shared.generated.resources.collection_sort_oldest
import com.metrolist.shared.generated.resources.delete
import com.metrolist.shared.generated.resources.delete_all_recent_from_searches_question
import com.metrolist.shared.generated.resources.delete_all_recent_searches_question
import com.metrolist.shared.generated.resources.duration
import com.metrolist.shared.generated.resources.episode
import com.metrolist.shared.generated.resources.file_size
import com.metrolist.shared.generated.resources.filter_all
import com.metrolist.shared.generated.resources.filter_community_playlists
import com.metrolist.shared.generated.resources.filter_downloaded
import com.metrolist.shared.generated.resources.filter_episodes
import com.metrolist.shared.generated.resources.filter_featured_playlists
import com.metrolist.shared.generated.resources.filter_videos
import com.metrolist.shared.generated.resources.forgotten_favorites
import com.metrolist.shared.generated.resources.grid_view
import com.metrolist.shared.generated.resources.history_sort_listening_time
import com.metrolist.shared.generated.resources.home_unavailable
import com.metrolist.shared.generated.resources.keep_listening
import com.metrolist.shared.generated.resources.library_cached_songs
import com.metrolist.shared.generated.resources.library_empty
import com.metrolist.shared.generated.resources.library_favorite_songs
import com.metrolist.shared.generated.resources.library_offline_songs
import com.metrolist.shared.generated.resources.library_sort_updated
import com.metrolist.shared.generated.resources.library_top_songs
import com.metrolist.shared.generated.resources.library_uploaded_songs
import com.metrolist.shared.generated.resources.liked
import com.metrolist.shared.generated.resources.list_view
import com.metrolist.shared.generated.resources.loading
import com.metrolist.shared.generated.resources.manual
import com.metrolist.shared.generated.resources.mix
import com.metrolist.shared.generated.resources.monthly_audience_short
import com.metrolist.shared.generated.resources.mood_and_genres
import com.metrolist.shared.generated.resources.more_options
import com.metrolist.shared.generated.resources.most_viewed_videos
import com.metrolist.shared.generated.resources.my_top_100
import com.metrolist.shared.generated.resources.n_track
import com.metrolist.shared.generated.resources.new_label
import com.metrolist.shared.generated.resources.new_releases
import com.metrolist.shared.generated.resources.other_versions
import com.metrolist.shared.generated.resources.play
import com.metrolist.shared.generated.resources.playlist
import com.metrolist.shared.generated.resources.playlist_direction_ascending
import com.metrolist.shared.generated.resources.playlist_direction_descending
import com.metrolist.shared.generated.resources.playlist_lock
import com.metrolist.shared.generated.resources.playlist_order_original
import com.metrolist.shared.generated.resources.playlist_reorder
import com.metrolist.shared.generated.resources.playlists
import com.metrolist.shared.generated.resources.podcast
import com.metrolist.shared.generated.resources.podcasts
import com.metrolist.shared.generated.resources.podcasts_for_you
import com.metrolist.shared.generated.resources.profiles
import com.metrolist.shared.generated.resources.quick_picks
import com.metrolist.shared.generated.resources.recap
import com.metrolist.shared.generated.resources.recent_from_searches
import com.metrolist.shared.generated.resources.recent_searches
import com.metrolist.shared.generated.resources.recognize_music
import com.metrolist.shared.generated.resources.recommended
import com.metrolist.shared.generated.resources.remove_from_recent_question
import com.metrolist.shared.generated.resources.remove_recent_search_action
import com.metrolist.shared.generated.resources.remove_recent_search_description
import com.metrolist.shared.generated.resources.remove_recent_search_item_action
import com.metrolist.shared.generated.resources.remove_recent_search_item_description
import com.metrolist.shared.generated.resources.remove_recent_search_question
import com.metrolist.shared.generated.resources.retry
import com.metrolist.shared.generated.resources.save
import com.metrolist.shared.generated.resources.saved_to_library
import com.metrolist.shared.generated.resources.search
import com.metrolist.shared.generated.resources.search_library
import com.metrolist.shared.generated.resources.search_no_results
import com.metrolist.shared.generated.resources.search_songs_artists_podcasts
import com.metrolist.shared.generated.resources.show_less
import com.metrolist.shared.generated.resources.show_more
import com.metrolist.shared.generated.resources.shuffle
import com.metrolist.shared.generated.resources.similar_to
import com.metrolist.shared.generated.resources.song_count
import com.metrolist.shared.generated.resources.songs
import com.metrolist.shared.generated.resources.sort_by_create_date
import com.metrolist.shared.generated.resources.sort_by_name
import com.metrolist.shared.generated.resources.sort_by_year
import com.metrolist.shared.generated.resources.sort_options
import com.metrolist.shared.generated.resources.speed_dial
import com.metrolist.shared.generated.resources.start_typing_to_search_music
import com.metrolist.shared.generated.resources.stored_search_songs
import com.metrolist.shared.generated.resources.stored_sort_last_used
import com.metrolist.shared.generated.resources.suggestions
import com.metrolist.shared.generated.resources.title
import com.metrolist.shared.generated.resources.top_results
import com.metrolist.shared.generated.resources.track
import com.metrolist.shared.generated.resources.tracks
import com.metrolist.shared.generated.resources.unable_to_load_podcast
import com.metrolist.shared.generated.resources.unable_to_update_podcast
import com.metrolist.shared.generated.resources.uploaded_playlist_name
import com.metrolist.shared.generated.resources.use_search_text
import com.metrolist.shared.generated.resources.use_suggestion
import com.metrolist.shared.generated.resources.verified_artists
import com.metrolist.shared.generated.resources.voice_search
import com.metrolist.shared.model.CollectionSort
import com.metrolist.shared.model.HomeSection
import com.metrolist.shared.model.PlaylistSongSort
import com.metrolist.shared.model.PodcastItem
import com.metrolist.shared.model.toSongItem
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.state.PodcastLibrary
import com.metrolist.shared.ui.components.CollectionFilterBarText
import com.metrolist.shared.ui.components.PlaylistOrderControlsText
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.playback.LocalPlaybackController
import com.metrolist.shared.utils.Logger
import com.metrolist.shared.viewmodels.ArtistPhoto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.mp.KoinPlatform

internal data class ArtistActionWidths(
    val subscribeWidth: Dp,
    val separation: Dp,
    val radioWidth: Dp,
    val shuffleWidth: Dp,
    val playWidth: Dp,
    val spacing: Dp,
    val labelRadio: Boolean,
)

internal fun Density.artistActionWidths(
    availableWidth: Int,
    subscribeLabelWidth: Int,
    radioLabelWidth: Int,
    showSubscribe: Boolean,
): ArtistActionWidths {
    // Budget whole pixels so independently rounded widths cannot trigger ButtonGroup overflow.
    val gapCount = if (showSubscribe) 4 else 2
    val spacing = minOf(4.dp.roundToPx(), availableWidth / gapCount)
    val contentWidth = availableWidth - spacing * gapCount
    val iconWidth = minOf(48.dp.roundToPx(), contentWidth / if (showSubscribe) 4 else 3)
    val minimumPlayWidth = minOf(64.dp.roundToPx(), contentWidth - iconWidth * if (showSubscribe) 3 else 2)
    val minimumPlaybackWidth = iconWidth * 2 + minimumPlayWidth
    val minimumSeparation = if (showSubscribe) 28.dp.roundToPx() else 0
    val subscribeWidth =
        if (showSubscribe) {
            minOf(
                subscribeLabelWidth + 24.dp.roundToPx(),
                (contentWidth - minimumPlaybackWidth - minimumSeparation).coerceAtLeast(iconWidth),
            )
        } else {
            0
        }
    val playbackWidth =
        contentWidth - subscribeWidth - minOf(minimumSeparation, contentWidth - subscribeWidth - minimumPlaybackWidth)
    val labeledRadioWidth = radioLabelWidth + 56.dp.roundToPx()
    val labelRadio = playbackWidth >= labeledRadioWidth * 2 + 16.dp.roundToPx() + iconWidth
    val radioWidth = if (labelRadio) labeledRadioWidth else iconWidth
    val playWidth = minOf(playbackWidth - radioWidth - iconWidth, maxOf(160.dp.roundToPx(), radioWidth + 16.dp.roundToPx()))
    val separation = if (showSubscribe) contentWidth - subscribeWidth - radioWidth - iconWidth - playWidth else 0
    return ArtistActionWidths(
        subscribeWidth = subscribeWidth.toDp(),
        separation = separation.toDp(),
        radioWidth = radioWidth.toDp(),
        shuffleWidth = iconWidth.toDp(),
        playWidth = playWidth.toDp(),
        spacing = spacing.toDp(),
        labelRadio = labelRadio,
    )
}

internal fun artistGalleryPhotos(
    artistName: String,
    thumbnail: String?,
    photos: List<ArtistPhoto>,
): List<ArtistPhoto> =
    photos
        .ifEmpty { listOfNotNull(thumbnail?.takeIf(String::isNotBlank)?.let(::ArtistPhoto)) }
        .map { it.copy(pageUrl = it.pageUrl ?: LastFM.photoPageUrl(artistName, it.url)) }

internal fun artistPhotoIndex(
    photos: List<ArtistPhoto>,
    selectedUrl: String?,
    previousIndex: Int,
): Int? {
    if (photos.isEmpty()) return null
    return photos.indexOfFirst { it.url == selectedUrl }.takeIf { it >= 0 }
        ?: previousIndex.coerceIn(photos.indices)
}

val HomeShelf.pageKey: String
    get() =
        listOf(feedChip?.browseId ?: "FEmusic_home", feedChip?.params, key, browseId, params)
            .joinToString("") { value -> value?.let { "${it.length}:$it" } ?: "-1:" }

internal fun HomeShelf.headerNavigationAction(hasSectionPage: Boolean): HomeShelfHeaderAction =
    if (hasSectionPage && items.isNotEmpty() && style != HomeShelfStyle.MOOD_AND_GENRES) {
        HomeShelfHeaderAction.LOCAL
    } else {
        headerAction
    }

fun HomeShelf.toHomeSection(): HomeSection {
    val filteredFeed = feedChip?.let { it.params != null || (it.browseId != null && it.browseId != "FEmusic_home") } == true
    // Chip parameters belong to the feed and cannot be reused with an unrelated shelf endpoint.
    val pageBrowseId = browseId?.takeUnless { it.startsWith("UC") || (filteredFeed && params.isNullOrBlank() && continuation == null) }
    return HomeSection(
        title = title,
        items = items,
        browseId = pageBrowseId,
        params = params,
        continuation = continuation,
        isPersonal = isPersonal,
        excludedItemIds = excludedItemIds,
    )
}

internal class PodcastSearchActions(
    val play: () -> Unit,
    val save: () -> Unit,
    val isSaved: Boolean,
    val isSaving: Boolean,
    val isLoading: Boolean,
    val snackbar: SnackbarHostState,
)

@Composable
internal fun rememberPodcastSearchActions(podcast: PodcastItem): PodcastSearchActions {
    val database = remember { KoinPlatform.getKoin().get<MusicDatabase>() }
    val savedPodcast by remember(database, podcast.id) { database.dao().podcast(podcast.id) }.collectAsState(null)
    val playback = LocalPlaybackController.current
    val scope = rememberCoroutineScope()
    val snackbar = remember(podcast.id) { SnackbarHostState() }
    var isSaving by remember(podcast.id) { mutableStateOf(false) }
    var isLoading by remember(podcast.id) { mutableStateOf(false) }
    val isSaved = savedPodcast?.bookmarkedAt != null

    return PodcastSearchActions(
        play = {
            if (!isLoading) {
                isLoading = true
                scope.launch {
                    try {
                        val episode = GlobalYouTubeRepository.instance.getLatestPodcastEpisode(podcast.id)
                        if (episode != null) {
                            playback.play(episode.toSongItem(podcast.title))
                        } else {
                            snackbar.showSnackbar(getString(Res.string.unable_to_load_podcast))
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        Logger.w("Search", "Podcast playback loading failed", failure)
                        snackbar.showSnackbar(getString(Res.string.unable_to_load_podcast))
                    } finally {
                        isLoading = false
                    }
                }
            }
        },
        save = {
            if (!isSaving && !isSaved) {
                isSaving = true
                scope.launch {
                    try {
                        PodcastLibrary.setPodcastSaved(database, podcast, true).getOrThrow()
                        snackbar.showSnackbar(getString(Res.string.saved_to_library))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        Logger.w("Search", "Podcast saving failed", failure)
                        snackbar.showSnackbar(getString(Res.string.unable_to_update_podcast))
                    } finally {
                        isSaving = false
                    }
                }
            }
        },
        isSaved = isSaved,
        isSaving = isSaving,
        isLoading = isLoading,
        snackbar = snackbar,
    )
}

@Composable
fun albumContentText() =
    AlbumContentText(
        play = stringResource(Res.string.artist_play_all),
        shuffle = stringResource(Res.string.shuffle),
        songs = stringResource(Res.string.songs),
        otherVersions = stringResource(Res.string.other_versions),
        showMore = stringResource(Res.string.show_more),
        showLess = stringResource(Res.string.show_less),
    )

@Composable
fun homeContentText() =
    HomeContentText(
        moodsAndGenres = stringResource(Res.string.mood_and_genres),
        speedDial = stringResource(Res.string.speed_dial),
        newReleases = stringResource(Res.string.new_releases),
        similarTo = stringResource(Res.string.similar_to),
        podcastsForYou = stringResource(Res.string.podcasts_for_you),
        charts = stringResource(Res.string.most_viewed_videos),
        albumCharts = stringResource(Res.string.albums),
        editorialPlaylists = stringResource(Res.string.filter_featured_playlists),
        recapPlaylists = stringResource(Res.string.recap),
        shuffle = stringResource(Res.string.shuffle),
        playAll = stringResource(Res.string.play),
        keepListening = stringResource(Res.string.keep_listening),
        quickPicks = stringResource(Res.string.quick_picks),
        forgottenFavorites = stringResource(Res.string.forgotten_favorites),
        loading = stringResource(Res.string.loading),
        tryAgain = stringResource(Res.string.retry),
        homeUnavailable = stringResource(Res.string.home_unavailable),
    )

@Composable
fun libraryContentText() =
    LibraryContentText(
        filterLabels =
            mapOf(
                LibraryFilter.TRACKS to stringResource(Res.string.tracks),
                LibraryFilter.PLAYLISTS to stringResource(Res.string.playlists),
                LibraryFilter.ARTISTS to stringResource(Res.string.artists),
                LibraryFilter.ALBUMS to stringResource(Res.string.albums),
                LibraryFilter.PODCASTS to stringResource(Res.string.podcasts),
            ),
        sortLabels =
            mapOf(
                LibrarySortType.DOWNLOADED to stringResource(Res.string.filter_downloaded),
                LibrarySortType.RECENTLY_ADDED to stringResource(Res.string.sort_by_create_date),
                LibrarySortType.NAME to stringResource(Res.string.sort_by_name),
                LibrarySortType.LAST_UPDATED to stringResource(Res.string.library_sort_updated),
                LibrarySortType.ARTIST to stringResource(Res.string.artist),
                LibrarySortType.YEAR to stringResource(Res.string.sort_by_year),
                LibrarySortType.SONG_COUNT to stringResource(Res.string.songs),
                LibrarySortType.LENGTH to stringResource(Res.string.duration),
                LibrarySortType.PLAYTIME to stringResource(Res.string.history_sort_listening_time),
                LibrarySortType.MANUAL to stringResource(Res.string.manual),
            ),
        empty = stringResource(Res.string.library_empty),
        sortOptions = stringResource(Res.string.sort_options),
        grid = stringResource(Res.string.grid_view),
        list = stringResource(Res.string.list_view),
        artist = stringResource(Res.string.artist),
        loading = stringResource(Res.string.loading),
        search = stringResource(Res.string.search),
        searchPlaceholder = stringResource(Res.string.search_library),
        searchNoResults = stringResource(Res.string.search_no_results),
    )

@Composable
fun libraryAutoPlaylists(hasNewUploads: Boolean = false): List<LibraryAutoPlaylist> {
    val newLabel = stringResource(Res.string.new_label)
    val playlists =
        buildList {
            if (Settings.shared.showLikedPlaylist) {
                add(
                    LibraryAutoPlaylist(
                        "liked",
                        stringResource(Res.string.liked),
                        stringResource(Res.string.library_favorite_songs),
                        MetrolistIcons.Rounded.FavoriteBorder,
                    ),
                )
            }
            if (Settings.shared.showDownloadedPlaylist) {
                add(
                    LibraryAutoPlaylist(
                        "downloaded",
                        stringResource(Res.string.filter_downloaded),
                        stringResource(Res.string.library_offline_songs),
                        MetrolistIcons.Outlined.Download,
                    ),
                )
            }
            if (Settings.shared.showTopPlaylist) {
                add(
                    LibraryAutoPlaylist(
                        "top100",
                        stringResource(Res.string.my_top_100),
                        stringResource(Res.string.library_top_songs),
                        MetrolistIcons.AutoMirrored.Outlined.TrendingUp,
                    ),
                )
            }
            if (Settings.shared.showCachedPlaylist) {
                add(
                    LibraryAutoPlaylist(
                        "cached",
                        stringResource(Res.string.cached_playlist),
                        stringResource(Res.string.library_cached_songs),
                        MetrolistIcons.Outlined.Cached,
                    ),
                )
            }
            if (Settings.shared.showUploadedPlaylist) {
                add(
                    LibraryAutoPlaylist(
                        "uploaded",
                        stringResource(Res.string.uploaded_playlist_name),
                        stringResource(Res.string.library_uploaded_songs),
                        MetrolistIcons.Outlined.CloudUpload,
                        badge = newLabel.takeIf { hasNewUploads },
                    ),
                )
            }
        }
    return remember(playlists) { playlists }
}

@Composable
fun collectionFilterBarText(
    includeClear: Boolean = false,
    includeManual: Boolean = false,
) = CollectionFilterBarText(
    searchLabel = stringResource(Res.string.stored_search_songs),
    sortLabels =
        buildMap {
            put(CollectionSort.NEWEST, stringResource(Res.string.sort_by_create_date))
            put(CollectionSort.TITLE, stringResource(Res.string.title))
            put(CollectionSort.ARTIST, stringResource(Res.string.artist))
            put(CollectionSort.SIZE, stringResource(Res.string.file_size))
            put(CollectionSort.LAST_USED, stringResource(Res.string.stored_sort_last_used))
            put(CollectionSort.MOST_PLAYED, stringResource(Res.string.collection_sort_most_played))
            if (includeManual) {
                put(CollectionSort.MANUAL, stringResource(Res.string.manual))
            }
        },
    sortOptions = stringResource(Res.string.sort_options),
    clear = stringResource(Res.string.clear).takeIf { includeClear },
    reorder = if (includeManual) stringResource(Res.string.playlist_reorder) else "",
    lock = if (includeManual) stringResource(Res.string.playlist_lock) else "",
)

@Composable
fun playlistContentText(useTrackCount: Boolean = false) =
    PlaylistContentText(
        play = stringResource(Res.string.artist_play_all),
        shuffle = stringResource(Res.string.shuffle),
        songCount = { count ->
            pluralStringResource(if (useTrackCount) Res.plurals.n_track else Res.plurals.song_count, count, count)
        },
        suggestions = stringResource(Res.string.suggestions),
    )

@Composable
fun playlistOrderControlsText() =
    PlaylistOrderControlsText(
        sortLabels =
            mapOf(
                PlaylistSongSort.ORIGINAL to stringResource(Res.string.playlist_order_original),
                PlaylistSongSort.DATE_ADDED to stringResource(Res.string.sort_by_create_date),
                PlaylistSongSort.TITLE to stringResource(Res.string.title),
                PlaylistSongSort.ARTIST to stringResource(Res.string.artist),
                PlaylistSongSort.ALBUM to stringResource(Res.string.album),
                PlaylistSongSort.DURATION to stringResource(Res.string.duration),
                PlaylistSongSort.YEAR to stringResource(Res.string.sort_by_year),
                PlaylistSongSort.LISTENING_TIME to stringResource(Res.string.history_sort_listening_time),
            ),
        sortOptions = stringResource(Res.string.sort_options),
        ascending = stringResource(Res.string.playlist_direction_ascending),
        descending = stringResource(Res.string.playlist_direction_descending),
        reorder = stringResource(Res.string.playlist_reorder),
        lock = stringResource(Res.string.playlist_lock),
    )

@Composable
fun searchContentText() =
    SearchContentText(
        search = stringResource(Res.string.search),
        suggestions = stringResource(Res.string.suggestions),
        recommended = stringResource(Res.string.recommended),
        recentSearches = stringResource(Res.string.recent_searches),
        recentFromSearches = stringResource(Res.string.recent_from_searches),
        clear = stringResource(Res.string.clear),
        clearHistory = stringResource(Res.string.clear_search_history),
        useSearchText = stringResource(Res.string.use_search_text),
        startTypingToSearch = stringResource(Res.string.start_typing_to_search_music),
        noResultsFound = stringResource(Res.string.search_no_results),
        filterAll = stringResource(Res.string.filter_all),
        filterSongs = stringResource(Res.string.tracks),
        filterAlbums = stringResource(Res.string.albums),
        filterArtists = stringResource(Res.string.artists),
        filterPlaylists = stringResource(Res.string.playlists),
        filterVideos = stringResource(Res.string.filter_videos),
        filterPodcasts = stringResource(Res.string.podcasts),
        browse = stringResource(Res.string.browse),
        verifiedArtists = stringResource(Res.string.verified_artists),
        filterEpisodes = stringResource(Res.string.filter_episodes),
        filterFeaturedPlaylists = stringResource(Res.string.filter_featured_playlists),
        filterCommunityPlaylists = stringResource(Res.string.filter_community_playlists),
        filterProfiles = stringResource(Res.string.profiles),
        topResults = stringResource(Res.string.top_results),
        moreOptions = stringResource(Res.string.more_options),
        clearSection = { title -> stringResource(Res.string.clear_section, title) },
        removeRecentSearchQuestion = stringResource(Res.string.remove_recent_search_question),
        removeRecentSearchDescription = { item -> stringResource(Res.string.remove_recent_search_description, item) },
        removeFromRecentQuestion = stringResource(Res.string.remove_from_recent_question),
        removeRecentItemDescription = { title -> stringResource(Res.string.remove_recent_search_item_description, title) },
        clearRecentSearchesQuestion = stringResource(Res.string.clear_recent_searches_question),
        deleteAllRecentSearchesQuestion = stringResource(Res.string.delete_all_recent_searches_question),
        clearRecentFromSearchesQuestion = stringResource(Res.string.clear_recent_from_searches_question),
        deleteAllRecentFromSearchesQuestion = stringResource(Res.string.delete_all_recent_from_searches_question),
        removeRecentSearchAction = stringResource(Res.string.remove_recent_search_action),
        removeRecentSearchItemAction = stringResource(Res.string.remove_recent_search_item_action),
        delete = stringResource(Res.string.delete),
        cancel = stringResource(Res.string.cancel),
        useSuggestion = stringResource(Res.string.use_suggestion),
        shuffle = stringResource(Res.string.shuffle),
        mix = stringResource(Res.string.mix),
        track = stringResource(Res.string.track),
        album = stringResource(Res.string.album),
        artist = stringResource(Res.string.artist),
        playlist = stringResource(Res.string.playlist),
        podcast = stringResource(Res.string.podcast),
        episode = stringResource(Res.string.episode),
        monthlyAudienceShort = stringResource(Res.string.monthly_audience_short),
        play = stringResource(Res.string.play),
        save = stringResource(Res.string.save),
    )

@Composable
fun searchScreenText() =
    SearchScreenText(
        contentText = searchContentText(),
        searchPlaceholder = stringResource(Res.string.search_songs_artists_podcasts),
        back = stringResource(Res.string.back),
        clear = stringResource(Res.string.clear),
        microphoneContentDescription =
            stringResource(
                if (Settings.shared.voiceSearchEnabled) Res.string.voice_search else Res.string.recognize_music,
            ),
    )
