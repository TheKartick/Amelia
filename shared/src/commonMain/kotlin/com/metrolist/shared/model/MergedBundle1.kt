package com.metrolist.shared.model

import androidx.compose.runtime.Stable
import com.metrolist.shared.api.PlaylistPage
import com.metrolist.shared.db.entities.PlaylistEntity
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.cached_playlist
import com.metrolist.shared.generated.resources.episodes_for_later
import com.metrolist.shared.generated.resources.filter_downloaded
import com.metrolist.shared.generated.resources.history
import com.metrolist.shared.generated.resources.history_playlist_monthly
import com.metrolist.shared.generated.resources.history_playlist_weekly
import com.metrolist.shared.generated.resources.liked_songs
import com.metrolist.shared.generated.resources.my_top_100
import com.metrolist.shared.generated.resources.new_episodes
import com.metrolist.shared.generated.resources.uploaded_playlist_name
import com.metrolist.shared.settings.ArtistNameAliases
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.state.SongMetadataState
import com.metrolist.shared.utils.formatDuration
import kotlin.random.Random
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.Month
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import org.jetbrains.compose.resources.StringResource

data class ArtistStat(
    val name: String,
    val playCount: Int,
)

data class SongStat(
    val title: String,
    val artist: String,
    val playCount: Int,
)

enum class BuiltinPlaylist(
    val id: String,
    val title: StringResource,
    val collectionType: String?,
    val icon: String,
) {
    LIKED("auto:liked", Res.string.liked_songs, "liked", "auto_playlist_icon_liked"),
    DOWNLOADED("auto:downloaded", Res.string.filter_downloaded, "downloaded", "auto_playlist_icon_downloaded"),
    TOP("auto:top100", Res.string.my_top_100, "top100", "auto_playlist_icon_top100"),
    CACHED("auto:cached", Res.string.cached_playlist, "cached", "auto_playlist_icon_cached"),
    UPLOADED("auto:uploaded", Res.string.uploaded_playlist_name, "uploaded", "auto_playlist_icon_uploaded"),
    NEW_EPISODES("auto:podcasts", Res.string.new_episodes, "podcasts", "auto_playlist_icon_podcasts"),
    SAVED_EPISODES("auto:SE", Res.string.episodes_for_later, "SE", "auto_playlist_icon_episodes"),
    HISTORY("auto:history", Res.string.history, "history", "auto_playlist_icon_history"),
    WEEKLY(PlaylistEntity.WEEKLY_MOST_PLAYLIST_ID, Res.string.history_playlist_weekly, null, "auto_playlist_icon_top100"),
    MONTHLY(PlaylistEntity.MONTHLY_MOST_PLAYLIST_ID, Res.string.history_playlist_monthly, null, "auto_playlist_icon_top100"),
    ;

    fun playlist(localizedTitle: String): PlaylistItem =
        PlaylistItem(id = id, title = localizedTitle, thumbnail = icon, isLocal = collectionType == null)

    fun resolve(
        playlist: PlaylistItem,
        localizedTitle: String,
    ): PlaylistItem =
        playlist.copy(
            title = localizedTitle,
            thumbnail = if (collectionType == null) playlist.thumbnail ?: icon else icon,
            isLocal = collectionType == null,
        )

    companion object {
        fun fromId(id: String): BuiltinPlaylist? =
            entries.firstOrNull { it.id == id || it.collectionType == id }
                ?: when {
                    (id == "LM" || id == "VLLM" || id.startsWith("LM:")) || id == PlaylistEntity.LIKED_PLAYLIST_ID -> LIKED
                    id == PlaylistEntity.DOWNLOADED_PLAYLIST_ID -> DOWNLOADED
                    id.removePrefix("VL") == "RDPN" -> NEW_EPISODES
                    id.removePrefix("VL") == "SE" -> SAVED_EPISODES
                    else -> null
                }
    }
}

fun speedDialItemId(id: String): String = BuiltinPlaylist.fromId(id)?.id ?: id

enum class CollectionSort {
    NEWEST,
    OLDEST,
    TITLE,
    ARTIST,
    SIZE,
    LAST_USED,
    MOST_PLAYED,
    MANUAL,
}

data class CollectionMeta(
    val timestamp: Long,
    val fileSize: Long,
    val lastAccessed: Long? = null,
    val playCount: Int = 0,
)

fun CollectionSort.allowsReordering(): Boolean = this == CollectionSort.MANUAL

fun CollectionSort.isReordering(
    locked: Boolean,
    editable: Boolean,
): Boolean = !locked && editable && allowsReordering()

fun reconcileCachedCustomOrder(
    currentIds: List<String>,
    savedOrder: List<String>,
): List<String> {
    val distinctCurrent = currentIds.distinct()
    if (savedOrder.isEmpty()) return distinctCurrent
    val currentSet = distinctCurrent.toHashSet()
    val retained =
        savedOrder
            .asSequence()
            .filter { it in currentSet }
            .distinct()
            .toList()
    val retainedSet = retained.toHashSet()
    val newIds = distinctCurrent.filterNot { it in retainedSet }
    return newIds + retained
}

fun moveCachedSong(
    order: List<String>,
    fromSongId: String,
    toSongId: String,
    selectedSongIds: Set<String> = emptySet(),
): List<String> {
    val fromIndex = order.indexOf(fromSongId)
    val toIndex = order.indexOf(toSongId)
    if (fromIndex < 0 || toIndex < 0 || fromIndex == toIndex) return order
    return order.moveSelection(
        fromIndex,
        toIndex,
        order.indices.filterTo(mutableSetOf()) { order[it] in selectedSongIds },
    )
}

fun List<SongItem>.presentCollection(
    query: String,
    sort: CollectionSort,
    direction: SortDirection = sort.defaultDirection,
    customOrder: List<String> = emptyList(),
    artistAliases: Map<String, String> = if (sort == CollectionSort.ARTIST) ArtistNameAliases.aliases else emptyMap(),
    meta: (SongItem) -> CollectionMeta?,
): List<SongItem> {
    val normalized = query.trim()
    val filtered =
        if (normalized.isEmpty()) {
            this
        } else {
            filter { song ->
                song.matchesSongQuery(normalized)
            }
        }
    if (sort == CollectionSort.MANUAL) {
        val positions =
            reconcileCachedCustomOrder(filtered.map { it.id }, customOrder)
                .withIndex()
                .associate { it.value to it.index }
        return filtered.sortedBy { positions[it.id] ?: Int.MAX_VALUE }
    }
    val sorted =
        when (sort) {
            CollectionSort.NEWEST -> {
                filtered.sortedByDescending { meta(it)?.timestamp ?: 0L }
            }

            CollectionSort.OLDEST -> {
                filtered.sortedBy { meta(it)?.timestamp ?: Long.MAX_VALUE }
            }

            CollectionSort.TITLE -> {
                filtered.sortedBy { it.title.lowercase() }
            }

            CollectionSort.ARTIST -> {
                filtered.sortedBy { song ->
                    song.artists
                        .firstOrNull()
                        ?.let { ArtistNameAliases.resolve(artistAliases, it.id, it.name).lowercase() }
                        .orEmpty()
                }
            }

            CollectionSort.SIZE -> {
                filtered.sortedByDescending { meta(it)?.fileSize ?: 0L }
            }

            CollectionSort.MOST_PLAYED -> {
                filtered.sortedByDescending { meta(it)?.playCount ?: 0 }
            }

            CollectionSort.LAST_USED -> {
                filtered.sortedByDescending { meta(it)?.lastAccessed ?: 0L }
            }

            CollectionSort.MANUAL -> {
                filtered
            }
        }
    return if (direction == sort.defaultDirection) sorted else sorted.asReversed()
}

val CollectionSort.defaultDirection: SortDirection
    get() =
        if (this in
            setOf(CollectionSort.TITLE, CollectionSort.ARTIST, CollectionSort.OLDEST, CollectionSort.MANUAL)
        ) {
            SortDirection.ASCENDING
        } else {
            SortDirection.DESCENDING
        }

/** Presents a collection using [sort]/[direction] while merging external [playCounts] into [metadata]. */
fun List<SongItem>.presentCollectionWithPlayCounts(
    sort: CollectionSort,
    direction: SortDirection = sort.defaultDirection,
    customOrder: List<String> = emptyList(),
    metadata: Map<String, CollectionMeta> = emptyMap(),
    playCounts: Map<String, Int> = emptyMap(),
    artistAliases: Map<String, String> = if (sort == CollectionSort.ARTIST) ArtistNameAliases.aliases else emptyMap(),
): List<SongItem> =
    presentCollection(
        query = "",
        sort = sort,
        direction = direction,
        customOrder = if (sort == CollectionSort.MANUAL) customOrder else emptyList(),
        artistAliases = artistAliases,
    ) { song ->
        val meta = metadata[song.id]
        if (sort == CollectionSort.MOST_PLAYED) {
            meta?.let { it.copy(playCount = playCounts[song.id] ?: it.playCount) }
                ?: playCounts[song.id]?.let { CollectionMeta(0L, 0L, playCount = it) }
        } else {
            meta
        }
    }

val PlaylistItem.exactSongCount: Int?
    get() = parseDisplayCount(songCount)

internal fun parseDisplayCount(text: String?): Int? {
    val value = text?.trim() ?: return null
    val start = value.indexOfFirst(Char::isDigit).takeIf { it >= 0 } ?: return null
    val numeric = value.drop(start).takeWhile { it.isDigit() || it in ",. '\u00a0\u202f\u066c\u2019" }.trim()
    val suffix = value.drop(start + numeric.length)
    if (suffix.isNotEmpty() && !suffix.first().isWhitespace()) return null
    val unit = suffix.trimStart().takeWhile { !it.isWhitespace() }
    if (unit in setOf("K", "k", "M", "m", "B", "b") || unit.endsWith('.')) return null
    val groups = numeric.split(Regex("[,.'\u00a0\u202f\u066c\u2019 ]+")).filter(String::isNotEmpty)
    if (groups.size > 1) {
        val standard = groups.first().length in 1..3 && groups.drop(1).all { it.length == 3 }
        val indian = groups.first().length in 1..2 && groups.last().length == 3 && groups.drop(1).dropLast(1).all { it.length == 2 }
        if (!standard && !indian) return null
    }
    return numeric
        .filter(Char::isDigit)
        .map { it.digitToIntOrNull() ?: return null }
        .joinToString("")
        .toIntOrNull()
}

data class HistoryEntryUi(
    val id: String,
    val songId: String,
    val title: String,
    val artists: String,
    val album: String?,
    val thumbnailUrl: String?,
    val playedAt: Long,
    val remoteFeedbackToken: String?,
    val playTimeMs: Long? = null,
    val remoteDateLabel: String? = null,
    val remoteOrder: Int = 0,
    val hasEstimatedDate: Boolean = false,
)

fun <T> toggleDisplayedHistorySelection(
    selected: Set<T>,
    displayed: Set<T>,
): Set<T> = if (displayed.isNotEmpty() && selected.containsAll(displayed)) emptySet() else selected + displayed

enum class HistoryDateBucket {
    TODAY,
    YESTERDAY,
    THIS_WEEK,
    LAST_WEEK,
    MONTH,
}

fun historyDateBucket(
    playedAt: Long,
    nowMs: Long,
    timeZone: TimeZone = TimeZone.currentSystemDefault(),
): HistoryDateBucket {
    val date = Instant.fromEpochMilliseconds(playedAt).toLocalDateTime(timeZone).date
    val today = Instant.fromEpochMilliseconds(nowMs).toLocalDateTime(timeZone).date
    return when {
        date == today -> HistoryDateBucket.TODAY
        date == today.minus(DatePeriod(days = 1)) -> HistoryDateBucket.YESTERDAY
        date > today.minus(DatePeriod(days = 7)) -> HistoryDateBucket.THIS_WEEK
        date > today.minus(DatePeriod(days = 14)) -> HistoryDateBucket.LAST_WEEK
        else -> HistoryDateBucket.MONTH
    }
}

inline fun historyEntryTimeText(
    entry: HistoryEntryUi,
    sortMode: HistorySortMode,
    formatRelativeTime: () -> String,
): String? =
    if (sortMode == HistorySortMode.PLAY_TIME && entry.playTimeMs != null) {
        formatDuration(entry.playTimeMs)
    } else if (entry.remoteDateLabel != null || entry.hasEstimatedDate) {
        entry.remoteDateLabel
    } else {
        formatRelativeTime()
    }

fun HistoryEntryUi.toSongItem(): SongItem =
    SongItem(
        id = songId,
        title = title,
        artists = artists.split(", ").filter(String::isNotBlank).map { ArtistTiny(null, it) },
        album = album?.let { AlbumTiny(null, it) },
        thumbnail = thumbnailUrl,
    )

internal fun groupHistory(
    entries: List<HistoryEntryUi>,
    nowMs: Long,
    bucketLabels: Map<HistoryDateBucket, String>,
    formatMonth: (Long) -> String,
    timeZone: TimeZone,
): Map<String, List<HistoryEntryUi>> {
    val groups = LinkedHashMap<String, MutableList<HistoryEntryUi>>()
    val months = mutableMapOf<Pair<Int, Month>, String>()
    entries.forEach { entry ->
        val bucket = historyDateBucket(entry.playedAt, nowMs, timeZone)
        val title =
            if (bucket == HistoryDateBucket.MONTH) {
                val date = Instant.fromEpochMilliseconds(entry.playedAt).toLocalDateTime(timeZone).date
                months.getOrPut(date.year to date.month) { formatMonth(entry.playedAt) }
            } else {
                bucketLabels.getValue(bucket)
            }
        groups.getOrPut(title) { mutableListOf() }.add(entry)
    }
    return groups
}

enum class HistorySortMode {
    NEWEST,
    OLDEST,
    TITLE,
    ARTIST,
    PLAY_TIME,
}

fun <T> List<T>.filterAndSortHistory(
    query: String,
    sortMode: HistorySortMode,
    extractTitle: (T) -> String,
    extractArtists: (T) -> String,
    extractAlbum: (T) -> String?,
    extractPlayedAt: (T) -> Long,
    extractPlayTimeMs: (T) -> Long?,
    checkCancelled: () -> Unit = {},
    direction: SortDirection = sortMode.defaultDirection,
    extractRemoteOrder: (T) -> Int = { 0 },
): List<T> {
    val normalized = query.trim()
    val filtered =
        if (normalized.isEmpty()) {
            this
        } else {
            filter { entry ->
                checkCancelled()
                extractTitle(entry).contains(normalized, ignoreCase = true) ||
                    extractArtists(entry).contains(normalized, ignoreCase = true) ||
                    extractAlbum(entry)?.contains(normalized, ignoreCase = true) == true
            }
        }
    val sorted =
        when (sortMode) {
            HistorySortMode.NEWEST -> {
                filtered.sortedWith(
                    compareByDescending<T> {
                        checkCancelled()
                        extractPlayedAt(it)
                    }.thenByDescending(extractRemoteOrder),
                )
            }

            HistorySortMode.OLDEST -> {
                filtered.sortedWith(
                    compareBy<T> {
                        checkCancelled()
                        extractPlayedAt(it)
                    }.thenBy(extractRemoteOrder),
                )
            }

            HistorySortMode.TITLE -> {
                filtered.sortedBy {
                    checkCancelled()
                    extractTitle(it).lowercase()
                }
            }

            HistorySortMode.ARTIST -> {
                filtered.sortedBy {
                    checkCancelled()
                    extractArtists(it).lowercase()
                }
            }

            HistorySortMode.PLAY_TIME -> {
                filtered.sortedByDescending {
                    checkCancelled()
                    extractPlayTimeMs(it) ?: 0L
                }
            }
        }
    return if (direction == sortMode.defaultDirection) sorted else sorted.asReversed()
}

val HistorySortMode.defaultDirection: SortDirection
    get() =
        if (this in
            setOf(HistorySortMode.TITLE, HistorySortMode.ARTIST, HistorySortMode.OLDEST)
        ) {
            SortDirection.ASCENDING
        } else {
            SortDirection.DESCENDING
        }

enum class HomeSectionLayout {
    GRID,
    VIDEOS,
    LIST,
}

fun List<YTItem>.homeSectionLayout(): HomeSectionLayout =
    when {
        isVideoShelf() -> HomeSectionLayout.VIDEOS
        isNotEmpty() && all { it is PlaylistItem || it is AlbumItem || it is PodcastItem || it is ArtistItem } -> HomeSectionLayout.GRID
        else -> HomeSectionLayout.LIST
    }

data class LyricsTranslationProgress(
    val lines: Set<Int> = emptySet(),
    val backgroundLines: Set<Int> = emptySet(),
) {
    val isTranslating: Boolean get() = lines.isNotEmpty() || backgroundLines.isNotEmpty()
}

@Serializable
sealed class YTItem {
    abstract val id: String
    abstract val title: String
    abstract val thumbnail: String?
    open val libraryAddedAt: Long? get() = null
    open val libraryUpdatedAt: Long? get() = null
    open val isUnavailable: Boolean get() = false
}

@Serializable
data class SongItem(
    override val id: String,
    override val title: String,
    override val thumbnail: String?,
    val artists: List<ArtistTiny>,
    val album: AlbumTiny?,
    val duration: Long? = null,
    val isExplicit: Boolean = false,
    val endpointParams: String? = null,
    val libraryAddToken: String? = null,
    val libraryRemoveToken: String? = null,
    val musicVideoType: String? = null,
    val isUploaded: Boolean = isUploadedType(musicVideoType),
    val isLocal: Boolean = false,
    val uploadEntityId: String? = null,
    val playlistSetVideoId: String? = null,
    val playlistAddedOrder: Int? = null,
    val podcastId: String? = null,
    val year: Int? = null,
    val trackNumber: Int? = null,
    val totalTrackCount: Int? = null,
    val genre: String? = null,
    val queueSourceTitle: String? = null,
    val playCountText: String? = null,
    val isNew: Boolean = false,
    val customTitle: String? = null,
    val customArtist: String? = null,
    val canonicalTitle: String? = null,
    val canonicalArtists: List<ArtistTiny>? = null,
    val originalQueueItemId: String? = null,
    val explicitness: Boolean? = null,
    override val libraryAddedAt: Long? = null,
    override val libraryUpdatedAt: Long? = null,
    val playlistLocalMappingId: Int? = null,
    val playlistOccurrenceId: String? = null,
    val playbackPositionMs: Long? = null,
    val playbackProgressPercent: Int? = null,
    override val isUnavailable: Boolean = false,
    val downloadedAt: Long? = null,
) : YTItem()

val SongItem.artworkExplicitness: Boolean?
    get() = if (isExplicit) true else explicitness

fun SongItem.matchesSongQuery(term: String): Boolean {
    val displayed = SongMetadataState.apply(this)
    return displayed.title.contains(term, ignoreCase = true) ||
        displayed.artists.any { it.name.contains(term, ignoreCase = true) } ||
        displayed.canonicalTitle?.contains(term, ignoreCase = true) == true ||
        displayed.canonicalArtists?.any { it.name.contains(term, ignoreCase = true) } == true ||
        album?.name?.contains(term, ignoreCase = true) == true
}

@Serializable
data class AlbumItem(
    override val id: String,
    override val title: String,
    override val thumbnail: String?,
    val artists: List<ArtistTiny>,
    val year: String? = null,
    val playlistId: String? = null,
    val isExplicit: Boolean = false,
    val type: String? = null,
    val isNew: Boolean = false,
    val songCount: Int? = null,
    val duration: Long? = null,
    val playtime: Long? = null,
    override val libraryAddedAt: Long? = null,
    override val libraryUpdatedAt: Long? = null,
    val isDownloaded: Boolean = false,
) : YTItem()

fun albumTotalDuration(
    album: AlbumItem,
    songs: List<SongItem>,
): Long? =
    album.duration?.takeIf { it > 0 } ?: songs
        .takeIf { album.songCount != null && it.size == album.songCount && it.isNotEmpty() }
        ?.takeIf { it.all { song -> song.duration != null && song.duration > 0 } }
        ?.sumOf { requireNotNull(it.duration) }

@Serializable
data class ArtistItem(
    override val id: String,
    override val title: String,
    override val thumbnail: String?,
    val subscribers: String? = null,
    val banner: String? = null,
    val description: String? = null,
    val monthlyListeners: String? = null,
    val viewCount: String? = null,
    val radioEndpointParams: String? = null,
    val isSubscribed: Boolean = false,
    val songCount: Int? = null,
    val playtime: Long? = null,
    val isBlocked: Boolean = false,
    override val libraryAddedAt: Long? = null,
    override val libraryUpdatedAt: Long? = null,
    val channelId: String? = null,
) : YTItem()

fun ArtistItem.forArtistScreenMenu(): ArtistItem = copy(thumbnail = banner ?: thumbnail)

@Serializable
data class PlaylistItem(
    override val id: String,
    override val title: String,
    override val thumbnail: String?,
    val author: String? = null,
    val songCount: String? = null,
    val playEndpointParams: String? = null,
    val radioEndpointParams: String? = null,
    val isEditable: Boolean = false,
    val description: String? = null,
    val isLocal: Boolean = false,
    val artworkThumbnails: List<String> = emptyList(),
    val playtime: Long? = null,
    override val libraryAddedAt: Long? = null,
    override val libraryUpdatedAt: Long? = null,
    val isDownloaded: Boolean = false,
    val customThumbnail: String? = null,
    val authorId: String? = null,
    val authorThumbnail: String? = null,
    val viewCount: String? = null,
    val durationText: String? = null,
    val subtitle: String? = null,
) : YTItem()

fun PlaylistItem.withNavigationThumbnail(thumbnail: String?): PlaylistItem =
    if (isLocal || thumbnail.isNullOrBlank()) this else copy(thumbnail = thumbnail)

fun PlaylistItem.withLocalArtwork(songs: List<SongItem>): PlaylistItem =
    if (isLocal && customThumbnail.isNullOrBlank()) {
        copy(
            artworkThumbnails =
                songs
                    .asSequence()
                    .mapNotNull { it.thumbnail?.takeIf(String::isNotBlank) }
                    .distinct()
                    .take(4)
                    .toList(),
        )
    } else {
        this
    }

@Serializable
data class PodcastItem(
    override val id: String,
    override val title: String,
    override val thumbnail: String?,
    val author: String? = null,
    val episodeCount: String? = null,
    val channelId: String? = null,
    override val libraryAddedAt: Long? = null,
    override val libraryUpdatedAt: Long? = null,
) : YTItem()

@Serializable
data class EpisodeItem(
    override val id: String,
    override val title: String,
    override val thumbnail: String?,
    val author: ArtistTiny? = null,
    val publishDateText: String? = null,
    val viewCountText: String? = null,
    val duration: Long? = null,
    val description: String? = null,
    val podcastId: String? = null,
    val saved: Boolean = false,
    val playlistSetVideoId: String? = null,
    override val libraryAddedAt: Long? = null,
    override val libraryUpdatedAt: Long? = null,
    val subtitle: String? = null,
    val durationText: String? = null,
    val playbackProgressPercent: Int? = null,
    val playbackPositionMs: Long? = null,
    override val isUnavailable: Boolean = false,
) : YTItem()

fun YTItem.isAvailableOffline(cachedSongIds: Set<String>): Boolean =
    when (this) {
        is SongItem -> isLocal || id in cachedSongIds
        is EpisodeItem -> id in cachedSongIds
        else -> true
    }

// A downloaded copy plays without YouTube, so the account's regional unavailability does not apply to it.
fun List<SongItem>.withDownloadsPlayable(downloadedSongIds: Set<String>): List<SongItem> =
    map { if (it.isUnavailable && it.id in downloadedSongIds) it.copy(isUnavailable = false) else it }

fun EpisodeItem.toSongItem(podcastTitle: String? = null): SongItem =
    SongItem(
        id = id,
        title = title,
        thumbnail = thumbnail,
        artists = listOfNotNull(author),
        album = podcastId?.let { AlbumTiny(it, podcastTitle ?: author?.name.orEmpty()) },
        duration = duration,
        musicVideoType = "MUSIC_VIDEO_TYPE_PODCAST_EPISODE",
        playlistSetVideoId = playlistSetVideoId,
        podcastId = podcastId,
        libraryAddedAt = libraryAddedAt,
        libraryUpdatedAt = libraryUpdatedAt,
        playbackPositionMs = playbackPositionMs,
        playbackProgressPercent = playbackProgressPercent,
        isUnavailable = isUnavailable,
    )

@Serializable
data class BrowseItem(
    override val id: String,
    override val title: String,
    override val thumbnail: String? = null,
    val params: String? = null,
    val subtitle: String? = null,
) : YTItem()

@Serializable
data class ArtistTiny(
    val id: String?,
    val name: String,
    val thumbnail: String? = null,
)

@Serializable
data class AlbumTiny(
    val id: String?,
    val name: String,
)

@Serializable
data class HomeSection(
    val title: String,
    val items: List<YTItem>,
    val subtitle: String? = null,
    val browseId: String? = null,
    val params: String? = null,
    val isListStyle: Boolean = false,
    val isCategoryComponent: Boolean = false,
    val isMultiRow: Boolean = false,
    val continuation: String? = null,
    val hasTitle: Boolean = true,
    val isPersonal: Boolean = false,
    val thumbnail: String? = null,
    val headerBrowseId: String? = null,
    val numItemsPerColumn: Int? = null,
    val isResponsiveList: Boolean = false,
    val excludedItemIds: Set<String> = emptySet(),
)

@Serializable
data class AlbumPage(
    val album: AlbumItem,
    val songs: List<SongItem>,
    val otherVersions: List<AlbumItem> = emptyList(),
    val artistAlbums: List<AlbumItem> = emptyList(),
    val description: String? = null,
    @Transient val playlistPage: PlaylistPage? = null,
)

@Serializable
data class PodcastPage(
    val podcast: PodcastItem,
    val episodes: List<EpisodeItem>,
    val description: String? = null,
    val saved: Boolean = false,
    val continuations: List<String> = emptyList(),
    internal val consumedContinuations: Set<String> = emptySet(),
) {
    val continuation: String? get() = continuations.firstOrNull()
}

fun List<YTItem>.isVideoShelf(allowUntypedSongs: Boolean = false): Boolean =
    isNotEmpty() &&
        all {
            it is SongItem && !it.isUploaded &&
                (it.isVideoSong || (allowUntypedSongs && it.musicVideoType.isNullOrBlank()))
        }

data class ArtistPageResult(
    val sections: Map<String, List<YTItem>>,
    val sectionBrowseIds: Map<String, Pair<String?, String?>> = emptyMap(),
) {
    val librarySection: String?
        get() = sections.keys.firstOrNull { sectionBrowseIds[it]?.first?.startsWith("MPLA") == true }

    // These section hints include untyped items; isVideoShelf checks for mixed content before using a video-only layout.
    val videoSections: Set<String>
        get() =
            sections
                .filter { (title, items) ->
                    title != librarySection && title != topTracksSection && items.isNotEmpty() &&
                        items.all { it is SongItem } &&
                        (items.any { (it as SongItem).isVideoSong } || sectionBrowseIds[title]?.first?.startsWith("VLOL") == true)
                }.keys

    // Video shelves can use the same playlist browse-ID prefix as the primary track shelf.
    val topTracksSection: String?
        get() =
            sections.entries
                .firstOrNull { (title, items) ->
                    sectionBrowseIds[title]?.first?.startsWith("VLOL") == true &&
                        items.isNotEmpty() && items.all { it is SongItem && !it.isVideoSong }
                }?.key
}

@Serializable
data class Chip(
    val title: String,
    val params: String? = null,
    val browseId: String? = null,
)

fun String?.isPodcastBrowseId(): Boolean =
    this != null &&
        (startsWith("FEmusic_podcast") || startsWith("FEmusic_episode") || startsWith("MPSP"))

val Chip.isPodcastChip: Boolean
    get() = browseId.isPodcastBrowseId()

fun List<Chip>.filterPodcastChips(hidePodcasts: Boolean): List<Chip> = if (hidePodcasts) filterNot { it.isPodcastChip } else this

@Serializable
data class HomePageData(
    val chips: List<Chip> = emptyList(),
    val sections: List<HomeSection> = emptyList(),
    val continuation: String? = null,
)

@Serializable
data class BrowsePageData(
    val title: String? = null,
    val sections: List<HomeSection> = emptyList(),
    val continuation: String? = null,
)

@Serializable
data class SearchSummary(
    val title: String,
    val items: List<YTItem>,
    val isTopResult: Boolean = false,
)

sealed interface YouTubeRequestError {
    data class Http(
        val status: Int,
    ) : YouTubeRequestError

    data object Network : YouTubeRequestError

    data object Unknown : YouTubeRequestError
}

@Serializable
data class SearchSummaryPage(
    val summaries: List<SearchSummary>,
    val onlineSearchFailed: Boolean = false,
    @Transient val onlineSearchError: YouTubeRequestError? = null,
)

@Serializable
enum class SearchFilter(
    val value: String,
    val label: String,
) {
    SONG("EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D", "Songs"),
    VIDEO("EgWKAQIQAWoKEAkQChAFEAMQBA%3D%3D", "Videos"),
    ALBUM("EgWKAQIYAWoKEAkQChAFEAMQBA%3D%3D", "Albums"),
    ARTIST("EgWKAQIgAWoKEAkQChAFEAMQBA%3D%3D", "Artists"),
    FEATURED_PLAYLIST("EgeKAQQoADgBagwQDhAKEAMQBRAJEAQ%3D", "Playlists"),
    COMMUNITY_PLAYLIST("EgeKAQQoAEABagoQAxAEEAoQCRAF", "Community Playlists"),
    PODCAST("EgWKAQJQAWoKEAkQChAFEAMQBA%3D%3D", "Podcasts"),
    EPISODE("EgWKAQJIAWoKEAkQChAFEAMQBA%3D%3D", "Episodes"),
    PROFILE("EgWKAQJYAWoSEAUQCRADEAQQEBAVEAoQDhAR", "Profiles"),
}

fun List<SearchFilter>.filterAvailableSearchFilters(
    hideVideoSongs: Boolean,
    hidePodcasts: Boolean,
): List<SearchFilter> =
    filterNot {
        (hideVideoSongs && it == SearchFilter.VIDEO) ||
            (hidePodcasts && (it == SearchFilter.PODCAST || it == SearchFilter.EPISODE))
    }

fun List<YTItem>.filterEpisodeSearchResults(filter: SearchFilter): List<YTItem> =
    if (filter == SearchFilter.EPISODE) {
        filter { it is EpisodeItem || (it is SongItem && it.isPodcast) }
    } else {
        this
    }

@Serializable
data class SearchResultPage(
    val items: List<YTItem>,
    val continuation: String? = null,
    val onlineSearchFailed: Boolean = false,
    @Transient val onlineSearchError: YouTubeRequestError? = null,
)

@Serializable
data class SearchSuggestions(
    val queries: List<String>,
    val recommendedItems: List<YTItem>,
)

const val MUSIC_VIDEO_TYPE_OMV = "MUSIC_VIDEO_TYPE_OMV"
const val MUSIC_VIDEO_TYPE_UNSPECIFIED_VIDEO = "MUSIC_VIDEO_TYPE_UNSPECIFIED_VIDEO"
const val MUSIC_VIDEO_TYPE_VIDEO = "MUSIC_VIDEO_TYPE_VIDEO"
const val MUSIC_VIDEO_TYPE_LIVE = "MUSIC_VIDEO_TYPE_LIVE"

val SongItem.isVideoSong: Boolean
    get() = !isUploaded && isVideoType(musicVideoType)

val SongItem.isLive: Boolean
    get() = isLiveType(musicVideoType) && duration?.let { it > 0L } != true

val SongItem.isOfficialMusicVideo: Boolean
    get() = isOfficialVideoType(musicVideoType)

val SongItem.isNonMusicalVideo: Boolean
    get() =
        isVideoSong &&
            musicVideoType != MUSIC_VIDEO_TYPE_UNSPECIFIED_VIDEO &&
            !isOfficialMusicVideo

val SongItem.canSwitchToMusicVideo: Boolean
    get() =
        !isVideoSong &&
            !isUploaded &&
            !isUploadedType(musicVideoType) &&
            !isLocal &&
            !id.startsWith("local_") &&
            !isPodcast

val SongItem.canSwitchToAudioTrack: Boolean
    get() =
        isVideoSong &&
            !isUploaded &&
            !isUploadedType(musicVideoType) &&
            !isLocal &&
            !id.startsWith("local_") &&
            !isPodcast

val SongItem.previewThumbnailUrl: String?
    get() =
        if (isVideoSong && id.isNotBlank() && (thumbnail == null || thumbnail.contains("i.ytimg.com/vi/"))) {
            "https://i.ytimg.com/vi/$id/mqdefault.jpg"
        } else {
            thumbnail
        }

val SongItem.previewAspectRatio: Float
    get() = 1f

val YTItem.thumbnailAspectRatio: Float
    get() = (this as? SongItem)?.previewAspectRatio ?: 1f

val YTItem.displayThumbnailUrl: String?
    get() = (this as? SongItem)?.previewThumbnailUrl ?: thumbnail

val YTItem.isPodcast: Boolean
    get() =
        when (this) {
            is PodcastItem, is EpisodeItem -> {
                true
            }

            is BrowseItem -> {
                id.isPodcastBrowseId()
            }

            is PlaylistItem -> {
                id.isPodcastBrowseId()
            }

            is SongItem -> {
                !podcastId.isNullOrBlank() ||
                    parseMusicVideoType(musicVideoType) == MusicVideoType.PODCAST_EPISODE
            }

            else -> {
                false
            }
        }

fun List<YTItem>.filterPodcasts(hidePodcasts: Boolean): List<YTItem> = if (hidePodcasts) filterNot { it.isPodcast } else this

enum class LyricsProvider {
    AUTO,
    USER,
    LYPRIO,
    BETTERLYRICS,
    LRCRED,
    UNISON,
    SIMPMUSIC,
    LRCLIB,
    KUGOU,
    PAXSENIX,
    YOUTUBESUBTITLE,
    YOUTUBE,
    ;

    companion object {
        val alwaysLastFallbacks: List<LyricsProvider> = listOf(YOUTUBESUBTITLE, YOUTUBE)

        val userConfigurable: List<LyricsProvider> =
            listOf(LYPRIO, BETTERLYRICS, LRCRED, UNISON, LRCLIB, KUGOU, PAXSENIX)

        private val legacyDefaultUserOrders =
            listOf(
                listOf("LYRICSPLUS", "BETTERLYRICS", "LRCLIB", "KUGOU"),
                listOf("BETTERLYRICS", "UNISON", "LRCLIB", "KUGOU", "PAXSENIX", "LYRICSPLUS", "ZEMER"),
                listOf("LYPRIO", "BETTERLYRICS", "UNISON", "LRCLIB", "KUGOU", "PAXSENIX", "LYRICSPLUS", "ZEMER"),
            )

        val afterUserLyricsFallbacks: List<LyricsProvider> = listOf(YOUTUBESUBTITLE, YOUTUBE)

        val lyprioFallbacks: List<LyricsProvider> = listOf(LRCRED, LRCLIB)

        fun automaticFetchOrder(providers: List<LyricsProvider>): List<LyricsProvider> =
            ((listOf(LYPRIO) + lyprioFallbacks).filter { it in providers } + providers).distinct()

        fun parseTokenFromSettings(token: String): LyricsProvider? {
            val t = token.trim()
            if (t.isEmpty()) return null
            entries.find { it.name == t }?.let { return it }
            return when (t) {
                "User" -> USER
                "Lyprio" -> LYPRIO
                "BetterLyrics" -> BETTERLYRICS
                "lrc.red" -> LRCRED
                "Unison" -> UNISON
                "LrcLib" -> LRCLIB
                "KuGou" -> KUGOU
                "Paxsenix" -> PAXSENIX
                "SimpMusic" -> SIMPMUSIC
                "YouTubeSubtitle", "YouTube Subtitle" -> YOUTUBESUBTITLE
                "YouTube Music", "YouTube" -> YOUTUBE
                else -> null
            }
        }

        fun parseUserOrderFromStoredCsv(csv: String): List<LyricsProvider> {
            val parsed =
                csv.split(",").mapNotNull { parseTokenFromSettings(it) }.filter { it != AUTO }
            if (parsed.isEmpty() || isLegacyDefaultUserOrder(csv, parsed)) {
                return userConfigurable
            }
            val withoutFallbacks = parsed.filter { it !in alwaysLastFallbacks }
            val seen = mutableSetOf<LyricsProvider>()
            for (p in withoutFallbacks) {
                if (p in userConfigurable) seen.add(p)
            }
            val ordered = seen.toMutableList()
            for (p in userConfigurable) {
                if (p !in ordered) ordered.add(p)
            }
            return ordered
        }

        fun parseEnabledFromStoredCsv(csv: String): Set<LyricsProvider> {
            val trimmed = csv.trim()
            if (trimmed.equals("NONE", ignoreCase = true)) return emptySet()
            if (trimmed.isBlank()) return userConfigurable.toSet()
            val parsed =
                trimmed.split(",").mapNotNull { parseTokenFromSettings(it) }.filter { it in userConfigurable }
            if (isLegacyDefaultUserOrder(csv, parsed)) {
                return userConfigurable.toSet()
            }
            return parsed.toSet()
        }

        private fun isLegacyDefaultUserOrder(
            csv: String,
            parsed: List<LyricsProvider>,
        ): Boolean =
            csv.split(",").mapNotNull {
                when (val token = it.trim()) {
                    "LyricsPlus", "LYRICSPLUS" -> "LYRICSPLUS"
                    "Zemer", "ZEMER" -> "ZEMER"
                    else -> parseTokenFromSettings(token)?.takeIf { provider -> provider in parsed }?.name
                }
            } in legacyDefaultUserOrders

        fun preferredProvidersForFetch(
            userOrder: List<LyricsProvider>,
            enabled: Set<LyricsProvider>,
            youtubeCaptionsEnabled: Boolean,
            preferVideoProviders: Boolean = false,
        ): List<LyricsProvider> {
            val userEnabled = userOrder.filter { it in enabled }
            val fallbacks = afterUserLyricsFallbacks.filter { it != YOUTUBESUBTITLE || youtubeCaptionsEnabled }
            if (userEnabled.isEmpty()) {
                return fallbacks
            }
            if (!preferVideoProviders) {
                return userEnabled + fallbacks
            }
            return (fallbacks + userEnabled).distinct()
        }
    }
}

enum class ArtistSource { YOUTUBE, ITUNES, LASTFM, CUSTOM }

fun playlistTotalDuration(
    songs: List<SongItem>,
    hasMoreSongs: Boolean,
    loadedSongCount: Int = songs.size,
): Long? =
    songs
        .takeIf { !hasMoreSongs && it.isNotEmpty() && it.size == loadedSongCount }
        ?.takeIf { it.all { song -> song.duration != null && song.duration > 0 } }
        ?.sumOf { requireNotNull(it.duration) }

fun String.isEditablePlaylistId(): Boolean {
    val id = removePrefix("VL")
    return id.isNotBlank() &&
        id !in setOf("LM", "SE", "liked", "downloaded") &&
        listOf("VL", "MPRE", "OLAK", "RD", "FE", "MPSP", "LP", "LM:").none { id.startsWith(it) }
}

val PlaylistItem.canEdit: Boolean
    get() = isEditable && (isLocal || id.isEditablePlaylistId())

data class PlaylistPresentationOptions(
    val sort: PlaylistSongSort = PlaylistSongSort.ORIGINAL,
    val direction: SortDirection = SortDirection.ASCENDING,
    val reorder: Boolean = false,
    val query: String = "",
    val listeningTimes: Map<String, Long> = emptyMap(),
)

data class PlaylistPresentation(
    val songs: List<SongItem> = emptyList(),
    val keys: List<String> = emptyList(),
    val indexByKey: Map<String, Int> = emptyMap(),
)

suspend fun preparePlaylistPresentation(
    songs: List<SongItem>,
    options: PlaylistPresentationOptions,
): PlaylistPresentation {
    val context = currentCoroutineContext()
    context.ensureActive()
    val ordered =
        if (options.reorder) {
            songs
        } else {
            songs.sortedForPlaylist(
                options.sort,
                options.direction,
                listeningTimes = options.listeningTimes,
            )
        }
    context.ensureActive()
    val displayed = ordered.filterForPlaylistSearch(options.query)
    context.ensureActive()
    val keys = displayed.playlistLazyItemKeys()
    context.ensureActive()
    return PlaylistPresentation(displayed, keys, keys.withIndex().associate { (index, key) -> key to index })
}

fun String.isSyncablePlaylistId(): Boolean {
    val id = removePrefix("VL")
    return !id.startsWith("auto:") && (id.isEditablePlaylistId() || id.startsWith("OLAK") || id.startsWith("RDCL"))
}

data class RadioQueuePage(
    val songs: List<SongItem>,
    val chips: List<RadioQueueChip>,
    val continuation: String? = null,
)

data class RadioQueueChip(
    val id: String,
    val title: String,
    val playlistId: String,
    val params: String?,
    val isSelected: Boolean,
)

fun List<RadioQueueChip>.selectRadioQueueChip(selectedChipId: String): List<RadioQueueChip> =
    map { chip -> chip.copy(isSelected = chip.id == selectedChipId) }

fun varyRadioRecommendations(
    songs: List<SongItem>,
    classic: Boolean,
    random: Random = Random.Default,
): List<SongItem> = if (classic) songs else songs.shuffled(random)

fun buildRadioQueueRecommendations(
    songs: List<SongItem>,
    queuedSongIds: Set<String>,
    generatedQueueSourceTitle: String,
    isBlocked: (SongItem) -> Boolean,
    songsOnly: Boolean = false,
): List<SongItem> =
    songs
        .asSequence()
        .filter { it.id.isNotBlank() }
        .filterNot { songsOnly && (it.isVideoSong || it.isPodcast) }
        .filterNot(isBlocked)
        .filterNot { it.id in queuedSongIds }
        .distinctBy(SongItem::id)
        .map { song ->
            if (song.queueSourceTitle == null) {
                song.copy(queueSourceTitle = generatedQueueSourceTitle)
            } else {
                song
            }
        }.toList()

class RadioRecommendationHistory {
    private val recentIds = MutableStateFlow<List<String>>(emptyList())

    fun remember(songs: List<SongItem>) {
        val ids = songs.map(SongItem::id).filter(String::isNotBlank).distinct()
        recentIds.update { previous -> (previous.filterNot { it in ids } + ids).takeLast(500) }
    }

    suspend fun select(
        firstPage: RadioQueuePage,
        classic: Boolean,
        filter: (List<SongItem>) -> List<SongItem>,
        isCurrent: () -> Boolean,
        loadMore: suspend (String) -> RadioQueuePage,
    ): RadioQueuePage? {
        if (classic) {
            // Classic (13.x) behaviour: keep YouTube's own order and don't skip songs recommended before.
            val seenContinuations = mutableSetOf<String>()
            var page = firstPage
            var continuation: String? = null
            for (pageIndex in 0 until 10) {
                currentCoroutineContext().ensureActive()
                if (!isCurrent()) return null
                val eligible = filter(page.songs).filter { it.id.isNotBlank() }.distinctBy(SongItem::id)
                continuation = page.continuation?.takeIf(seenContinuations::add)
                if (eligible.isNotEmpty()) {
                    return firstPage.copy(songs = eligible, continuation = continuation)
                }
                // Stop before fetching a page the loop can no longer inspect.
                if (pageIndex == 9) break
                val token = continuation ?: break
                page =
                    try {
                        loadMore(token)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        break
                    }
            }
            currentCoroutineContext().ensureActive()
            if (!isCurrent()) return null
            return firstPage.copy(songs = emptyList(), continuation = continuation)
        }
        val previous = recentIds.value.withIndex().associate { it.value to it.index }
        val seenContinuations = mutableSetOf<String>()
        var page = firstPage
        var fallback = emptyList<SongItem>()
        var continuation: String? = null
        var repeatedPages = 0
        for (pageIndex in 0 until 10) {
            currentCoroutineContext().ensureActive()
            if (!isCurrent()) return null
            val eligible = filter(page.songs).filter { it.id.isNotBlank() }.distinctBy(SongItem::id)
            val fresh = eligible.filterNot { it.id in previous }
            continuation = page.continuation?.takeIf(seenContinuations::add)
            if (fresh.isNotEmpty()) {
                return firstPage.copy(songs = varyRadioRecommendations(fresh, classic), continuation = continuation)
            }
            if (fallback.isEmpty()) fallback = eligible
            if (fallback.isNotEmpty()) repeatedPages++
            val token = continuation ?: break
            if (repeatedPages == 3 || pageIndex == 9) break
            page =
                try {
                    loadMore(token)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    break
                }
        }
        currentCoroutineContext().ensureActive()
        if (!isCurrent()) return null
        return firstPage.copy(
            songs = varyRadioRecommendations(filter(fallback), classic).sortedBy { previous[it.id] ?: -1 },
            continuation = continuation,
        )
    }
}

enum class RepeatMode { OFF, ALL, ONE }

fun <T> List<T>.moveSelection(
    from: Int,
    to: Int,
    selectedIndices: Set<Int>,
): List<T> {
    if (from !in indices || to !in indices || from == to) return this
    val moving = if (from in selectedIndices) selectedIndices.intersect(indices.toSet()) else setOf(from)
    if (to in moving) return this
    val remaining = indices.filterNot { it in moving }.toMutableList()
    val destination = remaining.indexOf(to) + if (from < to) 1 else 0
    remaining.addAll(destination, indices.filter { it in moving })
    return remaining.map(::get)
}

fun <T> selectionReorderMoves(
    original: List<T>,
    reordered: List<T>,
    moving: Set<T>,
): List<Pair<Int, Int>> {
    val current = original.toMutableList()
    val moves = mutableListOf<Pair<Int, Int>>()
    for (index in reordered.indices.reversed()) {
        val item = reordered[index]
        if (item !in moving) continue
        val from = current.indexOf(item)
        if (from < 0) return emptyList()
        current.removeAt(from)
        val to = reordered.getOrNull(index + 1)?.let(current::indexOf) ?: current.size
        if (to < 0) return emptyList()
        current.add(to, item)
        if (from != to) moves += from to to
    }
    return moves
}

enum class TopPlaylistPeriod(
    private val windowMillis: Long?,
) {
    ALL_TIME(null),
    PAST_24_HOURS(24.hours.inWholeMilliseconds),
    PAST_WEEK(7.days.inWholeMilliseconds),
    PAST_MONTH(30.days.inWholeMilliseconds),
    PAST_YEAR(365.days.inWholeMilliseconds),
    ;

    fun fromTimestamp(nowMillis: Long): Long = windowMillis?.let { (nowMillis - it).coerceAtLeast(0L) } ?: 0L
}

fun List<SongItem>.sortedForTopPlaylist(direction: SortDirection): List<SongItem> =
    if (direction == SortDirection.DESCENDING) this else asReversed()

@Stable
@Serializable
data class UserPlaylist(
    val id: String,
    val name: String,
    val thumbnailUrl: String?,
    val songCount: Int?,
    val author: String? = null,
    val isAutoPlaylist: Boolean = false,
)
