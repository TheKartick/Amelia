package com.metrolist.shared.api

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.InnerTubeHttpException
import com.metrolist.innertubex.bodyAsTextLimited
import com.metrolist.innertubex.extraction.PlaybackTrackingData
import com.metrolist.innertubex.extraction.generateClientPlaybackNonce
import com.metrolist.innertubex.models.YouTubeClient
import com.metrolist.innertubex.models.YouTubeDataPage
import com.metrolist.innertubex.models.response.BrowseResponse
import com.metrolist.innertubex.models.response.CreatePlaylistResponse
import com.metrolist.innertubex.models.response.PlayerResponse
import com.metrolist.shared.api.YouTubeHistoryParser.parseHistoryResponse
import com.metrolist.shared.api.YouTubeRepository.PlaybackTrackingSession
import com.metrolist.shared.api.YouTubeResponseParser.asArray
import com.metrolist.shared.api.YouTubeResponseParser.asObject
import com.metrolist.shared.api.YouTubeResponseParser.bestChannelThumbnailUrl
import com.metrolist.shared.api.YouTubeResponseParser.browseId
import com.metrolist.shared.api.YouTubeResponseParser.browseParams
import com.metrolist.shared.api.YouTubeResponseParser.cleanSubscriberCount
import com.metrolist.shared.api.YouTubeResponseParser.continuationToken
import com.metrolist.shared.api.YouTubeResponseParser.descriptionRunsToTextWithUrls
import com.metrolist.shared.api.YouTubeResponseParser.descriptionText
import com.metrolist.shared.api.YouTubeResponseParser.feedbackToken
import com.metrolist.shared.api.YouTubeResponseParser.findAllObjects
import com.metrolist.shared.api.YouTubeResponseParser.findFirstObject
import com.metrolist.shared.api.YouTubeResponseParser.pageTitle
import com.metrolist.shared.api.YouTubeResponseParser.parseBrowseResponse
import com.metrolist.shared.api.YouTubeResponseParser.parseItem
import com.metrolist.shared.api.YouTubeResponseParser.parseUploadedSongRenderer
import com.metrolist.shared.api.YouTubeResponseParser.primarySectionList
import com.metrolist.shared.api.YouTubeResponseParser.primitiveText
import com.metrolist.shared.api.YouTubeResponseParser.processShelfToSections
import com.metrolist.shared.api.YouTubeResponseParser.runText
import com.metrolist.shared.api.YouTubeResponseParser.secondarySectionList
import com.metrolist.shared.api.YouTubeResponseParser.sectionListRenderer
import com.metrolist.shared.api.YouTubeResponseParser.shelfNavigationEndpoint
import com.metrolist.shared.api.YouTubeResponseParser.tabSectionList
import com.metrolist.shared.api.YouTubeResponseParser.textContent
import com.metrolist.shared.api.YouTubeSearchParser.parseCardShelfItem
import com.metrolist.shared.api.YouTubeSearchParser.parseSearchResponse
import com.metrolist.shared.auth.YouTubeSyncState
import com.metrolist.shared.auth.isDelegationInstallationOf
import com.metrolist.shared.auth.isExpiredYouTubeSessionResponse
import com.metrolist.shared.auth.isVisitorPublicationOf
import com.metrolist.shared.auth.supportedYouTubeAuthCredential
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.model.AlbumItem
import com.metrolist.shared.model.AlbumPage
import com.metrolist.shared.model.AlbumTiny
import com.metrolist.shared.model.ArtistItem
import com.metrolist.shared.model.ArtistPageResult
import com.metrolist.shared.model.ArtistTiny
import com.metrolist.shared.model.BrowseItem
import com.metrolist.shared.model.BrowsePageData
import com.metrolist.shared.model.Chip
import com.metrolist.shared.model.EpisodeItem
import com.metrolist.shared.model.HomePageData
import com.metrolist.shared.model.HomeSection
import com.metrolist.shared.model.MUSIC_VIDEO_TYPE_OMV
import com.metrolist.shared.model.PlaylistItem
import com.metrolist.shared.model.PodcastItem
import com.metrolist.shared.model.PodcastPage
import com.metrolist.shared.model.RadioQueueChip
import com.metrolist.shared.model.RadioQueuePage
import com.metrolist.shared.model.SearchFilter
import com.metrolist.shared.model.SearchResultPage
import com.metrolist.shared.model.SearchSuggestions
import com.metrolist.shared.model.SearchSummary
import com.metrolist.shared.model.SearchSummaryPage
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.YTItem
import com.metrolist.shared.model.filterEpisodeSearchResults
import com.metrolist.shared.model.isEditablePlaylistId
import com.metrolist.shared.model.isPodcast
import com.metrolist.shared.model.isUploadedType
import com.metrolist.shared.model.isVideoSong
import com.metrolist.shared.model.parseDisplayCount
import com.metrolist.shared.model.toSongItem
import com.metrolist.shared.settings.BlockedContent
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.settings.SongBlockSnapshot
import com.metrolist.shared.state.SongLikeState
import com.metrolist.shared.ui.toYouTubeRequestError
import com.metrolist.shared.utils.Logger
import com.metrolist.shared.utils.monthlyListenersCount
import com.metrolist.shared.youtube.logging.YtLogger
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.isSuccess
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

internal suspend fun loadArtistSongs(
    page: ArtistPageResult,
    loadItems: suspend (String, String?) -> List<YTItem>,
): List<SongItem> {
    val section =
        page.topTracksSection
            ?: page.sections.entries
                .firstOrNull { (_, items) ->
                    items.filterIsInstance<SongItem>().any { !it.isVideoSong && !it.isPodcast && it.album != null }
                }?.key
            ?: page.sections.entries
                .firstOrNull { (_, items) ->
                    items.isNotEmpty() && items.all { it is SongItem && !it.isVideoSong && !it.isPodcast }
                }?.key
            ?: return emptyList()
    val loaded =
        page.sectionBrowseIds[section]
            ?.let { (id, params) ->
                id?.let { loadItems(it, params) }
            } ?: page.sections[section].orEmpty()
    val songs =
        loaded
            .filterIsInstance<SongItem>()
            .filterNot { it.isVideoSong || it.isPodcast }
            .distinctBy { it.id }
    return BlockedContent.filterSongs(songs)
}

/** Drops fan uploads that YouTube pads artist video shelves with; they credit only the uploader's channel. */
fun List<YTItem>.withoutUncreditedArtistVideos(artistId: String): List<YTItem> =
    filterNot { item ->
        item is SongItem &&
            item.isVideoSong &&
            item.artists.any { it.id != null } &&
            item.artists.none { it.id == artistId }
    }.let { if (it.size == size) this else it }

internal fun interface BrowseContinuationPageSource {
    suspend fun load(
        token: String,
        setLogin: Boolean,
    ): BrowseResponse
}

internal class BrowseContinuationPager<T>(
    private val pageSource: BrowseContinuationPageSource,
    private val itemParser: (JsonObject) -> T?,
) {
    suspend fun collect(
        initialToken: String?,
        maxPages: Int,
        setLogin: Boolean,
    ): List<T> = collectPage(initialToken, maxPages, setLogin).items

    suspend fun loadPage(
        token: String,
        setLogin: Boolean,
    ): ParsedPage<T> {
        val items = mutableListOf<T>()
        val next = parsePage(pageSource.load(token, setLogin), items).normalizedContinuation()
        return ParsedPage(items, next)
    }

    suspend fun collectPage(
        initialToken: String?,
        maxPages: Int,
        setLogin: Boolean,
    ): ParsedPage<T> {
        val items = mutableListOf<T>()
        var token = initialToken.normalizedContinuation()
        val seen = mutableSetOf<String>()
        var pages = 0
        while (token != null && pages < maxPages) {
            if (!seen.add(token)) return ParsedPage(items, null, continuationAmbiguous = true)
            val page =
                try {
                    loadPage(token, setLogin)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return ParsedPage(items, token)
                }
            items += page.items
            pages++
            token = page.continuation
        }
        if (token != null && token in seen) return ParsedPage(items, null, continuationAmbiguous = true)
        return ParsedPage(items, token)
    }

    private fun parsePage(
        response: BrowseResponse,
        items: MutableList<T>,
    ): String? {
        val pageItems = mutableListOf<T>()
        var next: String? = null
        response.continuationContents?.let { contents ->
            val shelf =
                contents.musicPlaylistShelfContinuation
                    ?: contents.musicShelfContinuation
                    ?: contents.gridContinuation
            if (shelf != null) {
                shelfItems(shelf).forEach { itemParser(it.jsonObject)?.let(pageItems::add) }
                next = shelf.nextContinuationToken()
            } else {
                next = contents.sectionListContinuation?.findContinuationToken()
            }
        }

        listOfNotNull(
            response.onResponseReceivedActions,
            response.onResponseReceivedCommands,
            response.onResponseReceivedEndpoints,
        ).forEach { actions ->
            actions.forEach { element ->
                val action = element.jsonObject
                val continuationItems =
                    action["appendContinuationItemsAction"]?.jsonObject?.get("continuationItems")?.jsonArray
                        ?: action["reloadContinuationItemsCommand"]?.jsonObject?.get("continuationItems")?.jsonArray
                        ?: action["appendContinuationItemsCommand"]?.jsonObject?.get("continuationItems")?.jsonArray
                if (continuationItems != null) {
                    continuationItems.forEach { itemParser(it.jsonObject)?.let(pageItems::add) }
                    next = continuationItems.findContinuationToken() ?: next
                }
            }
        }
        items += pageItems
        return next
    }

    private fun shelfItems(shelf: JsonObject): JsonArray =
        shelf["contents"]?.jsonArray ?: shelf["items"]?.jsonArray ?: JsonArray(emptyList())

    private fun JsonObject.nextContinuationToken(): String? =
        this["continuations"]
            ?.jsonArray
            ?.getOrNull(0)
            ?.jsonObject
            ?.get("nextContinuationData")
            ?.jsonObject
            ?.get("continuation")
            ?.jsonPrimitive
            ?.contentOrNull
}

suspend fun loadBrowsePage(
    current: BrowsePageData,
    seenTokens: Set<String>,
    loadSections: suspend (String) -> Pair<List<HomeSection>, String?>,
    loadShelf: suspend (String) -> YouTubeDataPage<YTItem>,
): BrowsePageData {
    val shelfIndex = current.sections.indexOfFirst { it.continuation != null }
    val token = if (shelfIndex >= 0) current.sections[shelfIndex].continuation!! else current.continuation ?: return current

    fun next(token: String?) =
        token?.takeUnless {
            it in seenTokens ||
                it == (if (shelfIndex >= 0) current.sections[shelfIndex].continuation else current.continuation)
        }
    return if (shelfIndex >= 0) {
        val page = loadShelf(token)
        current.copy(
            sections =
                current.sections.mapIndexed { index, section ->
                    if (index ==
                        shelfIndex
                    ) {
                        section.copy(items = section.items + page.items, continuation = next(page.continuation))
                    } else {
                        section
                    }
                },
        )
    } else {
        val (sections, nextToken) = loadSections(token)
        current.copy(sections = (current.sections + sections).take(1_000), continuation = next(nextToken))
    }
}

class PlaylistNotFoundException(
    val playlistId: String,
) : Exception()

internal class PlaylistContinuation(
    val visitorData: String? = null,
) {
    val mutex = Mutex()
    var delta: PlaylistPage? = null
}

@ConsistentCopyVisibility
data class PlaylistPage internal constructor(
    val sections: Map<String, List<YTItem>>,
    internal val pending: List<ContinuationBranch>,
    internal val seen: Set<String>,
    internal val session: InnerTube.SessionSnapshot,
    internal val album: AlbumItem? = null,
    val isOffline: Boolean = false,
    internal val continuation: PlaylistContinuation = PlaylistContinuation(),
    internal val membershipSnapshot: YouTubePlaylistMembership.Snapshot? = null,
) {
    val hasMore: Boolean get() = pending.isNotEmpty()
    val songs: List<SongItem> = sections.playlistSongs()
}

internal fun PlaylistPage.withAlbumMetadata(): PlaylistPage {
    val album = album ?: return this
    val albumTiny = AlbumTiny(album.id, album.title)
    val year = album.year?.toIntOrNull()
    var trackNumber = 0
    val total = songs.size.takeUnless { hasMore }
    return copy(
        sections =
            sections.mapValues { (_, items) ->
                items.map { item ->
                    if (item is SongItem) {
                        val track = ++trackNumber
                        if (item.album == albumTiny && item.trackNumber == track && item.totalTrackCount == total &&
                            (item.artists.isNotEmpty() || album.artists.isEmpty()) &&
                            (!item.thumbnail.isNullOrBlank() || album.thumbnail == null) &&
                            item.year == year
                        ) {
                            return@map item
                        }
                        item.copy(
                            album = albumTiny,
                            artists = item.artists.ifEmpty { album.artists },
                            thumbnail = item.thumbnail?.takeIf(String::isNotBlank) ?: album.thumbnail,
                            year = year,
                            trackNumber = track,
                            totalTrackCount = total,
                        )
                    } else {
                        item
                    }
                }
            },
    )
}

fun shouldLoadPlaylistPage(
    lastVisibleSongIndex: Int,
    loadedSongCount: Int,
): Boolean = loadedSongCount > 0 && lastVisibleSongIndex >= (loadedSongCount - minOf(25, loadedSongCount / 4)).coerceAtLeast(1) - 1

fun AlbumPage.playlistPageForPlayback(selectedOnly: Boolean): PlaylistPage? = playlistPage.takeUnless { selectedOnly }

class ScrobbleApiException(
    message: String,
    val disposition: ScrobbleFailureDisposition,
    val statusCode: Int? = null,
    val retryAfterMs: Long? = null,
    val apiErrorCode: Int? = null,
) : Exception(message) {
    val retryable: Boolean get() = disposition == ScrobbleFailureDisposition.RETRY

    constructor(message: String, retryable: Boolean) : this(
        message,
        if (retryable) ScrobbleFailureDisposition.RETRY else ScrobbleFailureDisposition.PERMANENT,
    )
}

enum class ScrobbleFailureDisposition { RETRY, PERMANENT, AUTHENTICATION }

@Serializable
internal enum class SongVote { LIKE, DISLIKE, INDIFFERENT }

internal object YouTubeAlbumParser {
    data class AlbumHeader(
        val item: AlbumItem,
        val description: String?,
    )

    fun parseAlbumHeader(
        response: BrowseResponse,
        albumId: String,
    ): AlbumHeader? {
        val urlCanonical =
            response.microformat
                ?.get(
                    "microformatDataRenderer",
                )?.jsonObject
                ?.get("urlCanonical")
                ?.jsonPrimitive
                ?.contentOrNull
        val playlistId =
            urlCanonical?.playlistIdFromCanonicalUrl()
                ?: response.header
                    ?.musicDetailHeaderRenderer
                    ?.get(
                        "menu",
                    )?.jsonObject
                    ?.get(
                        "menuRenderer",
                    )?.jsonObject
                    ?.get(
                        "topLevelButtons",
                    )?.jsonArray
                    ?.firstOrNull()
                    ?.jsonObject
                    ?.get(
                        "buttonRenderer",
                    )?.jsonObject
                    ?.get(
                        "navigationEndpoint",
                    )?.jsonObject
                    ?.get("watchPlaylistEndpoint")
                    ?.jsonObject
                    ?.get("playlistId")
                    ?.jsonPrimitive
                    ?.contentOrNull

        if (playlistId == null && !albumId.startsWith("FEmusic_library_privately_owned_release")) return null

        val header =
            response.contents
                ?.twoColumnBrowseResultsRenderer
                ?.tabSectionList()
                ?.get("contents")
                ?.jsonArray
                ?.getOrNull(0)
                ?.jsonObject
                ?.get("musicResponsiveHeaderRenderer")
                ?.jsonObject
                ?: response.header?.musicDetailHeaderRenderer
                ?: response.header?.musicResponsiveHeaderRenderer

        if (header == null && playlistId == null) return null

        val title =
            header
                ?.get(
                    "title",
                )?.jsonObject
                ?.get("runs")
                ?.jsonArray
                ?.getOrNull(0)
                ?.jsonObject
                ?.get("text")
                ?.jsonPrimitive
                ?.contentOrNull
                ?: header
                    ?.get("title")
                    ?.jsonObject
                    ?.get("simpleText")
                    ?.jsonPrimitive
                    ?.contentOrNull
                ?: ""

        val artists = mutableListOf<ArtistTiny>()
        val artistRuns =
            header
                ?.get("straplineTextOne")
                ?.jsonObject
                ?.get("runs")
                ?.jsonArray
        val subtitleRuns =
            header
                ?.get("subtitle")
                ?.jsonObject
                ?.get("runs")
                ?.jsonArray
        val parsedArtists = mutableListOf<Pair<String?, String>>()
        if (artistRuns != null) {
            artistRuns.forEachIndexed { index, run ->
                if (index % 2 == 0) {
                    val runObj = run.jsonObject
                    val name = runObj["text"]?.jsonPrimitive?.contentOrNull
                    val id =
                        runObj["navigationEndpoint"]
                            ?.jsonObject
                            ?.get(
                                "browseEndpoint",
                            )?.jsonObject
                            ?.get("browseId")
                            ?.jsonPrimitive
                            ?.contentOrNull
                    if (name != null &&
                        (id == null || id.startsWith("UC") || id.startsWith("FEmusic_library_privately_owned_artist"))
                    ) {
                        parsedArtists.add(Pair(id, name))
                    }
                }
            }
        } else if (subtitleRuns != null) {
            val artistRun =
                subtitleRuns.firstOrNull { run ->
                    val runObj = run.jsonObject
                    val id =
                        runObj["navigationEndpoint"]
                            ?.jsonObject
                            ?.get(
                                "browseEndpoint",
                            )?.jsonObject
                            ?.get("browseId")
                            ?.jsonPrimitive
                            ?.contentOrNull
                    id?.startsWith("UC") == true || id?.startsWith("FEmusic_library_privately_owned_artist") == true
                } ?: subtitleRuns.getOrNull(2)

            if (artistRun != null) {
                val runObj = artistRun.jsonObject
                val name = runObj["text"]?.jsonPrimitive?.contentOrNull
                val id =
                    runObj["navigationEndpoint"]
                        ?.jsonObject
                        ?.get(
                            "browseEndpoint",
                        )?.jsonObject
                        ?.get("browseId")
                        ?.jsonPrimitive
                        ?.contentOrNull
                if (name != null) {
                    val validId = id?.takeIf { it.startsWith("UC") || it.startsWith("FEmusic_library_privately_owned_artist") }
                    parsedArtists.add(Pair(validId, name))
                }
            }
        }

        for ((id, name) in parsedArtists) {
            var thumb: String? = null
            if (header != null) {
                val runs =
                    header["straplineTextOne"]
                        ?.jsonObject
                        ?.get("runs")
                        ?.jsonArray
                if (runs != null) {
                    val runObj = runs.firstOrNull { r -> r.jsonObject["text"]?.jsonPrimitive?.contentOrNull == name }?.jsonObject
                    thumb =
                        runObj
                            ?.get(
                                "thumbnail",
                            )?.jsonObject
                            ?.get("thumbnails")
                            ?.jsonArray
                            ?.lastOrNull()
                            ?.jsonObject
                            ?.get("url")
                            ?.jsonPrimitive
                            ?.contentOrNull
                }
            }
            artists.add(ArtistTiny(id, name, thumb))
        }

        val year =
            header
                ?.get(
                    "subtitle",
                )?.jsonObject
                ?.get("runs")
                ?.jsonArray
                ?.lastOrNull()
                ?.jsonObject
                ?.get("text")
                ?.jsonPrimitive
                ?.contentOrNull

        val thumbnail =
            (
                header
                    ?.get("thumbnail")
                    ?.jsonObject
                    ?.get("musicThumbnailRenderer")
                    ?.jsonObject
                    ?: header
                        ?.get("thumbnail")
                        ?.jsonObject
                        ?.get("croppedSquareThumbnailRenderer")
                        ?.jsonObject
            )?.get(
                "thumbnail",
            )?.jsonObject
                ?.get("thumbnails")
                ?.jsonArray
                ?.lastOrNull()
                ?.jsonObject
                ?.get("url")
                ?.jsonPrimitive
                ?.contentOrNull
                ?.replace(Regex("=w\\d+-h\\d+.*$"), "=s0")

        val description =
            header
                ?.get("description")
                ?.jsonObject
                ?.get("musicDescriptionShelfRenderer")
                ?.jsonObject
                ?.get("description")
                ?.jsonObject
                ?.get("runs")
                ?.jsonArray
                ?.descriptionRunsToTextWithUrls()

        val albumItem =
            AlbumItem(
                id = albumId,
                title = title,
                thumbnail = thumbnail,
                artists = artists,
                year = year,
                playlistId = playlistId,
                songCount =
                    header
                        ?.get("secondSubtitle")
                        ?.jsonObject
                        ?.get("runs")
                        ?.jsonArray
                        ?.firstOrNull()
                        ?.jsonObject
                        ?.get("text")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        ?.substringBefore(' ')
                        ?.toIntOrNull(),
            )

        return AlbumHeader(albumItem, description)
    }

    fun parseAlbumRecommendations(secondaryContents: JsonArray): Pair<List<AlbumItem>, List<AlbumItem>> {
        var otherVersions = emptyList<AlbumItem>()
        var artistAlbums = emptyList<AlbumItem>()

        secondaryContents.forEach { section ->
            val shelf = section.jsonObject["musicCarouselShelfRenderer"]?.jsonObject
            val items =
                shelf?.get("contents")?.jsonArray?.mapNotNull {
                    parseItem(it.jsonObject["musicTwoRowItemRenderer"]?.jsonObject) as? AlbumItem
                } ?: emptyList()

            when (shelf?.get("itemSize")?.jsonPrimitive?.contentOrNull) {
                "COLLECTION_STYLE_ITEM_SIZE_MEDIUM" -> otherVersions = otherVersions + items
                "COLLECTION_STYLE_ITEM_SIZE_SMALL" -> artistAlbums = artistAlbums + items
            }
        }

        return otherVersions to artistAlbums
    }
}

internal object YouTubeArtistParser {
    fun parseArtistRadioEndpoint(response: BrowseResponse): JsonObject? {
        val button =
            artistHeader(response)
                ?.get("startRadioButton")
                ?.jsonObject
                ?.get("buttonRenderer")
                ?.jsonObject ?: return null
        if (button["isDisabled"]?.jsonPrimitive?.booleanOrNull == true) return null
        val navigation = button["navigationEndpoint"]?.jsonObject ?: return null
        return (navigation["watchEndpoint"] ?: navigation["watchPlaylistEndpoint"])?.jsonObject
    }

    private fun artistHeader(response: BrowseResponse): JsonObject? {
        val header = response.header
        val responsiveHeader =
            response.contents
                ?.twoColumnBrowseResultsRenderer
                ?.tabSectionList()
                ?.get("contents")
                ?.jsonArray
                ?.firstNotNullOfOrNull { section ->
                    section.jsonObject["musicResponsiveHeaderRenderer"]?.jsonObject
                }
        return header?.musicImmersiveHeaderRenderer
            ?: header?.musicVisualHeaderRenderer
            ?: header?.musicHeaderRenderer
            ?: header?.musicDetailHeaderRenderer
            ?: header?.musicResponsiveHeaderRenderer
            ?: responsiveHeader
    }

    internal fun parseSubscriberCount(header: JsonObject?): String? {
        val button =
            header
                ?.get("subscriptionButton")
                ?.jsonObject
                ?.get("subscribeButtonRenderer")
                ?.jsonObject
        return (
            button
                ?.get("subscriberCountText")
                ?.jsonObject
                .runText()
                ?.takeIf(String::isNotBlank)
                ?: button?.get("longSubscriberCountText")?.jsonObject.runText()
        ).cleanSubscriberCount()
    }

    internal fun parseMonthlyListenerCount(header: JsonObject?): String? =
        monthlyListenersCount(header?.get("monthlyListenerCount")?.jsonObject.runText())

    fun parseArtist(
        response: BrowseResponse,
        channelId: String,
    ): ArtistPageResult {
        val sectionBrowseIds = mutableMapOf<String, Pair<String?, String?>>()
        val parsed = parseBrowseResponse(response, sectionBrowseIds, untitledShelfTitle = null)

        val h = artistHeader(response)

        val banner =
            h
                ?.get(
                    "thumbnail",
                )?.jsonObject
                ?.get(
                    "musicThumbnailRenderer",
                )?.jsonObject
                ?.get(
                    "thumbnail",
                )?.jsonObject
                ?.get("thumbnails")
                ?.jsonArray
                ?.lastOrNull()
                ?.jsonObject
                ?.get("url")
                ?.jsonPrimitive
                ?.contentOrNull
                ?.replace(Regex("=w\\d+-h\\d+.*$"), "=s0")
                ?: h
                    ?.get(
                        "foregroundThumbnail",
                    )?.jsonObject
                    ?.get(
                        "musicThumbnailRenderer",
                    )?.jsonObject
                    ?.get(
                        "thumbnail",
                    )?.jsonObject
                    ?.get("thumbnails")
                    ?.jsonArray
                    ?.lastOrNull()
                    ?.jsonObject
                    ?.get("url")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    ?.replace(Regex("=w\\d+-h\\d+.*$"), "=s0")
                ?: h
                    ?.get(
                        "backgroundImage",
                    )?.jsonObject
                    ?.get(
                        "musicThumbnailRenderer",
                    )?.jsonObject
                    ?.get(
                        "thumbnail",
                    )?.jsonObject
                    ?.get("thumbnails")
                    ?.jsonArray
                    ?.lastOrNull()
                    ?.jsonObject
                    ?.get("url")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    ?.replace(Regex("=w\\d+-h\\d+.*$"), "=s0")

        val subscribers = parseSubscriberCount(h)

        val isSubscribed =
            h
                ?.get("subscriptionButton")
                ?.jsonObject
                ?.get("subscribeButtonRenderer")
                ?.jsonObject
                ?.get("subscribed")
                ?.jsonPrimitive
                ?.booleanOrNull ?: false

        val description =
            h
                ?.get("description")
                ?.jsonObject
                ?.get("runs")
                ?.jsonArray
                ?.descriptionRunsToTextWithUrls()

        val monthlyListeners = parseMonthlyListenerCount(h)

        val exactArtistItem =
            parsed.sections.values
                .asSequence()
                .flatten()
                .filterIsInstance<ArtistItem>()
                .firstOrNull { it.id == channelId }

        val exactSongArtist =
            parsed.sections.values
                .asSequence()
                .flatten()
                .filterIsInstance<SongItem>()
                .flatMap { it.artists }
                .firstOrNull { it.id == channelId }

        val exactAlbumArtist =
            parsed.sections.values
                .asSequence()
                .flatten()
                .filterIsInstance<AlbumItem>()
                .flatMap { it.artists }
                .firstOrNull { it.id == channelId }

        val exactTitle = exactArtistItem?.title ?: exactSongArtist?.name ?: exactAlbumArtist?.name
        val exactThumbnail = exactArtistItem?.thumbnail ?: exactSongArtist?.thumbnail ?: exactAlbumArtist?.thumbnail

        val headerTitle =
            h
                ?.get("title")
                ?.jsonObject
                ?.get("runs")
                ?.jsonArray
                ?.getOrNull(0)
                ?.jsonObject
                ?.get("text")
                ?.jsonPrimitive
                ?.contentOrNull
                ?: h
                    ?.get("title")
                    ?.jsonObject
                    ?.get("simpleText")
                    ?.jsonPrimitive
                    ?.contentOrNull
                ?: h?.get("title")?.jsonPrimitive?.contentOrNull

        val title =
            headerTitle
                ?: exactTitle
                ?: response.pageTitle()
                ?: channelId.takeUnless { it.startsWith("UC") }
                ?: ""

        val artistThumbnail = h.bestChannelThumbnailUrl() ?: exactThumbnail ?: banner

        val viewCount =
            response.contents
                ?.singleColumnBrowseResultsRenderer
                ?.tabSectionList()
                ?.get("contents")
                ?.jsonArray
                ?.firstNotNullOfOrNull { element ->
                    element.jsonObject["musicDescriptionShelfRenderer"]
                        ?.jsonObject
                        ?.get("subheader")
                        ?.jsonObject
                        ?.get("runs")
                        ?.jsonArray
                        ?.getOrNull(0)
                        ?.jsonObject
                        ?.get("text")
                        ?.jsonPrimitive
                        ?.contentOrNull
                }

        val artistInfo =
            ArtistItem(
                id = channelId,
                channelId = channelId,
                title = title,
                thumbnail = artistThumbnail,
                subscribers = subscribers,
                banner = banner,
                description = description,
                monthlyListeners = monthlyListeners,
                viewCount = viewCount,
                isSubscribed = isSubscribed,
            )

        val sections = parsed.sections.toMutableMap()
        sections["header"] = listOf(artistInfo)
        val albumArtists = if (title.isNotBlank()) listOf(ArtistTiny(channelId, title, artistThumbnail)) else emptyList()
        sections.forEach { (key, items) ->
            sections[key] =
                items.map { item ->
                    when (item) {
                        is SongItem -> {
                            item.copy(
                                artists =
                                    item.artists.map { artist ->
                                        if (artist.name == title && artist.thumbnail == null) {
                                            artist.copy(thumbnail = artistThumbnail)
                                        } else {
                                            artist
                                        }
                                    },
                            )
                        }

                        is AlbumItem -> {
                            item.copy(
                                artists =
                                    item.artists.ifEmpty { albumArtists }.map { artist ->
                                        if (artist.name == title && artist.thumbnail == null) {
                                            artist.copy(thumbnail = artistThumbnail)
                                        } else {
                                            artist
                                        }
                                    },
                            )
                        }

                        else -> {
                            item
                        }
                    }
                }
        }
        val videoSections = ArtistPageResult(sections, sectionBrowseIds).videoSections
        // An emptied shelf would hide its see-all link, so keep the unfiltered preview when nothing credited remains.
        videoSections.forEach { key ->
            sections
                .getValue(key)
                .withoutUncreditedArtistVideos(channelId)
                .takeIf { it.isNotEmpty() }
                ?.let { sections[key] = it }
        }
        return BlockedContent.filterArtistPage(ArtistPageResult(sections, sectionBrowseIds)).let { page ->
            page.copy(sections = artistSectionsWithLatestRelease(page.sections))
        }
    }
}

internal class YouTubeBrowseOperations(
    private val innerTube: InnerTube,
    private val onAuthenticationRejected: suspend (InnerTube.SessionSnapshot) -> Unit,
) {
    private companion object {
        const val TAG = "YouTubeRepository"
        const val SHELF_CONCURRENCY = 3
    }

    suspend fun getHomePageData(
        params: String? = null,
        browseId: String = "FEmusic_home",
        setLogin: Boolean = innerTube.useLoginForBrowse,
    ): HomePageData =
        withContext(responseDecodeDispatcher) {
            val session = innerTube.sessionSnapshot()
            val revision = SongLikeState.voteObservationRevision()
            val httpResponse =
                innerTube.browse(
                    YouTubeClient.WEB_REMIX,
                    browseId = browseId,
                    params = params,
                    setLogin = setLogin,
                )
            check(httpResponse.status.isSuccess()) { "Home browse failed with HTTP ${httpResponse.status.value}" }
            val response =
                httpResponse.browseResponseWithVotes(
                    innerTube,
                    session,
                    revision,
                    setLogin || session.useLoginForBrowse,
                    allowVisitorBootstrap = true,
                    onAuthenticationRejected = onAuthenticationRejected,
                )
            val sectionList = response.sectionListRenderer()

            val chips = mutableListOf<Chip>()
            sectionList
                ?.get("header")
                ?.jsonObject
                ?.get("chipCloudRenderer")
                ?.jsonObject
                ?.get("chips")
                ?.jsonArray
                ?.forEach { chipElement ->
                    val chipRenderer = chipElement.jsonObject["chipCloudChipRenderer"]?.jsonObject
                    val text =
                        chipRenderer
                            ?.get(
                                "text",
                            )?.jsonObject
                            ?.get("runs")
                            ?.jsonArray
                            ?.getOrNull(0)
                            ?.jsonObject
                            ?.get("text")
                            ?.jsonPrimitive
                            ?.contentOrNull
                    val endpoint =
                        chipRenderer
                            ?.get("navigationEndpoint")
                            ?.jsonObject
                            ?.get("browseEndpoint")
                            ?.jsonObject
                    val p =
                        endpoint
                            ?.get("params")
                            ?.jsonPrimitive
                            ?.contentOrNull
                    val chipBrowseId = endpoint?.get("browseId")?.jsonPrimitive?.contentOrNull
                    if (text != null) {
                        chips.add(Chip(text, p, chipBrowseId))
                    }
                }

            val sections = mutableListOf<HomeSection>()
            sectionList?.get("contents")?.jsonArray?.forEach { sectionElement ->
                val shelfObj = sectionElement.jsonObject
                processShelfToSections(shelfObj, sections, isPersonal = browseId == "FEmusic_home")
            }

            val continuationToken = sectionList?.continuationToken()

            val categoryChips =
                sections
                    .filter { it.isCategoryComponent }
                    .flatMap { it.items }
                    .filterIsInstance<BrowseItem>()
                    .mapNotNull { item ->
                        if (item.params == null && item.id.isBlank()) null else Chip(item.title, item.params, item.id)
                    }
            YtLogger.w(
                TAG,
                "Home browse status=${httpResponse.status.value} loginRequested=${setLogin || session.useLoginForBrowse} " +
                    "hasCookieAuth=${innerTube.hasSapCookieAuth(session)} regionOverride=${session.regionOverrideActive} " +
                    "hasVisitorData=${!session.visitorData.isNullOrBlank()} sections=${sections.size} chips=${chips.size}",
            )
            return@withContext HomePageData(
                chips = (chips + categoryChips).distinctBy { it.title to it.params },
                sections = BlockedContent.filterSections(sections.filterNot { it.isCategoryComponent }),
                continuation = continuationToken,
            )
        }

    suspend fun getBrowsePageData(
        browseId: String,
        params: String? = null,
        title: String? = null,
        loadAllPages: Boolean = true,
    ): BrowsePageData =
        withContext(responseDecodeDispatcher) {
            try {
                val session = innerTube.sessionSnapshot()
                val revision = SongLikeState.voteObservationRevision()
                val setLogin =
                    browseId.startsWith("FEmusic_library") || browseId.startsWith("FEmusic_moods_and_genres") || browseId == "VLSE" ||
                        browseId == "VLRDPN"
                val httpResponse =
                    innerTube.browse(
                        YouTubeClient.WEB_REMIX,
                        browseId = browseId,
                        params = params,
                        setLogin = setLogin,
                    )
                check(httpResponse.status.isSuccess()) { "Browse failed with HTTP ${httpResponse.status.value}" }
                val response =
                    httpResponse.browseResponseWithVotes(
                        innerTube,
                        session,
                        revision,
                        setLogin || session.useLoginForBrowse,
                        onAuthenticationRejected = onAuthenticationRejected,
                    )

                val primarySectionList = response.primarySectionList()
                val secondarySectionList = response.secondarySectionList()
                val sections =
                    processBrowseSections(
                        listOfNotNull(primarySectionList, secondarySectionList)
                            .distinct()
                            .flatMap { it["contents"]?.jsonArray.orEmpty() }
                            .map { it.jsonObject },
                        isPersonal = true,
                        setLogin = setLogin,
                        loadAllPages = loadAllPages,
                    )

                BrowsePageData(
                    title = title ?: response.pageTitle(),
                    sections = BlockedContent.filterSections(sections),
                    continuation = primarySectionList?.continuationToken() ?: secondarySectionList?.continuationToken(),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                YtLogger.e(TAG, "getBrowsePageData failed type=${e::class.simpleName ?: "unknown"}")
                throw e
            }
        }

    private suspend fun processBrowseSections(
        elements: List<JsonObject>,
        isPersonal: Boolean,
        setLogin: Boolean,
        loadAllPages: Boolean,
        shelfRequests: Semaphore = Semaphore(SHELF_CONCURRENCY),
    ): List<HomeSection> =
        coroutineScope {
            elements
                .map { element ->
                    async {
                        val sections = mutableListOf<HomeSection>()
                        processBrowseSection(element, sections, isPersonal, setLogin, loadAllPages, shelfRequests)
                        sections
                    }
                }.awaitAll()
                .flatten()
        }

    /** List shelves can have empty first pages with tracks behind a continuation. */
    private suspend fun processBrowseSection(
        sectionElement: JsonObject,
        sections: MutableList<HomeSection>,
        isPersonal: Boolean = false,
        setLogin: Boolean = false,
        loadAllPages: Boolean,
        shelfRequests: Semaphore,
    ) {
        val itemSection = sectionElement["itemSectionRenderer"]?.jsonObject
        if (itemSection != null) {
            sections +=
                processBrowseSections(
                    itemSection["contents"]?.jsonArray.orEmpty().map { it.jsonObject },
                    isPersonal,
                    setLogin,
                    loadAllPages,
                    shelfRequests,
                )
            return
        }

        val isListStyle = sectionElement.containsKey("musicShelfRenderer") || sectionElement.containsKey("musicPlaylistShelfRenderer")
        if (!isListStyle) {
            processShelfToSections(sectionElement, sections, isPersonal)
            return
        }

        val shelf =
            sectionElement["musicShelfRenderer"]?.jsonObject
                ?: sectionElement["musicPlaylistShelfRenderer"]?.jsonObject
                ?: return

        val title = shelf["title"]?.jsonObject.runText()
        val subtitle =
            shelf["header"]
                ?.jsonObject
                ?.get("musicCarouselShelfBasicHeaderRenderer")
                ?.jsonObject
                ?.get("strapline")
                ?.jsonObject
                .runText()
        val endpoint = shelf.shelfNavigationEndpoint()
        val browseId = endpoint.browseId()
        val sectionParams = endpoint.browseParams()

        val initialSections = mutableListOf<HomeSection>()
        processShelfToSections(sectionElement, initialSections, isPersonal)
        val initialSection = initialSections.singleOrNull()
        val token = shelf.continuationToken() ?: (shelf["contents"] ?: shelf["items"]).findContinuationToken()
        val rest =
            shelfRequests.withPermit {
                shelfPager().collectPage(token, maxPages = if (loadAllPages) 50 else 0, setLogin = setLogin)
            }
        val items = initialSection?.items.orEmpty() + rest.items

        if (items.isNotEmpty() || rest.continuation != null) {
            sections.add(
                (
                    initialSection ?: HomeSection(
                        title.orEmpty(),
                        items,
                        subtitle,
                        browseId,
                        sectionParams,
                        isListStyle = true,
                        hasTitle = title != null,
                        isPersonal = isPersonal,
                        continuation = rest.continuation,
                    )
                ).copy(items = items, continuation = rest.continuation),
            )
        }
    }

    private fun shelfPager() =
        BrowseContinuationPager(
            pageSource = BrowseContinuationPageSource { token, setLogin -> browseContinuation(token, setLogin) },
            itemParser = ::parseItem,
        )

    suspend fun getBrowseShelfContinuation(
        token: String,
        setLogin: Boolean,
    ): YouTubeDataPage<YTItem> =
        withContext(responseDecodeDispatcher) {
            val page = shelfPager().loadPage(token, setLogin)
            return@withContext YouTubeDataPage(BlockedContent.filterItems(page.items), page.continuation)
        }

    private suspend fun browseContinuation(
        token: String,
        setLogin: Boolean,
    ): BrowseResponse {
        val session = innerTube.sessionSnapshot()
        val revision = SongLikeState.voteObservationRevision()
        val response = innerTube.browse(YouTubeClient.WEB_REMIX, continuation = token, setLogin = setLogin)
        check(response.status.isSuccess()) { "Browse continuation failed with HTTP ${response.status.value}" }
        return response.browseResponseWithVotes(
            innerTube,
            session,
            revision,
            setLogin || session.useLoginForBrowse,
            onAuthenticationRejected = onAuthenticationRejected,
        )
    }

    suspend fun getHomeSectionsContinuation(
        token: String,
        isPersonal: Boolean = false,
        loadAllPages: Boolean = true,
    ): Pair<List<HomeSection>, String?> =
        withContext(responseDecodeDispatcher) {
            val setLogin = isPersonal || innerTube.useLoginForBrowse
            val response = browseContinuation(token, setLogin)
            val cont = response.continuationContents?.sectionListContinuation
            val sections =
                processBrowseSections(
                    cont
                        ?.get("contents")
                        ?.jsonArray
                        .orEmpty()
                        .map { it.jsonObject },
                    isPersonal,
                    setLogin,
                    loadAllPages = false,
                )
            val next =
                cont
                    ?.get("continuations")
                    ?.jsonArray
                    ?.getOrNull(0)
                    ?.jsonObject
                    ?.get("nextContinuationData")
                    ?.jsonObject
                    ?.get("continuation")
                    ?.jsonPrimitive
                    ?.contentOrNull

            val filledSections =
                coroutineScope {
                    val shelfRequests = Semaphore(SHELF_CONCURRENCY)
                    sections
                        .map { section ->
                            async {
                                if (section.continuation != null) {
                                    val extra =
                                        shelfRequests.withPermit {
                                            shelfPager().collectPage(
                                                section.continuation,
                                                maxPages = if (loadAllPages) 4 else 0,
                                                setLogin = setLogin,
                                            )
                                        }
                                    section.copy(items = section.items + extra.items, continuation = extra.continuation)
                                } else {
                                    section
                                }
                            }
                        }.awaitAll()
                }
            return@withContext BlockedContent.filterSections(filledSections) to next
        }
}

internal class YouTubeHistoryOperations(
    private val innerTube: InnerTube,
    private val requireCurrentSession: (InnerTube.SessionSnapshot) -> Unit,
    private val readAccountBrowse: suspend (InnerTube.SessionSnapshot, String?, String?) -> BrowseResponse,
    private val retrySync: suspend () -> Unit,
) {
    fun isYouTubeHistoryAvailable(): Boolean = innerTube.hasSapCookieAuth()

    fun isHistorySyncEnabled(): Boolean = isYouTubeHistoryAvailable() && Settings.shared.ytmSync && !Settings.shared.pauseListenHistory

    suspend fun getHistory(): List<YouTubeHistoryEntry> = getHistoryResult().entries

    suspend fun getHistoryResult(): YouTubeHistoryResult {
        val requestSession = innerTube.sessionSnapshot()
        return try {
            if (!Settings.shared.ytmSync || Settings.shared.pauseListenHistory || !innerTube.hasSapCookieAuth(requestSession)) {
                return YouTubeHistoryResult(emptyList(), complete = true)
            }

            fun requireHistorySync() {
                requireCurrentSession(requestSession)
                if (!Settings.shared.ytmSync || Settings.shared.pauseListenHistory) {
                    throw CancellationException("History sync disabled")
                }
            }

            suspend fun loadPage(
                browseId: String? = null,
                continuation: String? = null,
            ): BrowseResponse {
                requireHistorySync()
                return readAccountBrowse(requestSession, browseId, continuation).also { requireHistorySync() }
            }

            val first = parseHistoryResponse(loadPage(browseId = "FEmusic_history"))
            val result =
                collectPageBranches(first, maxRequests = Int.MAX_VALUE) { branch ->
                    parseHistoryResponse(loadPage(continuation = branch.token), branch.sectionTitle)
                }
            requireHistorySync()
            if (result.complete) YouTubeSyncState.succeeded("history") else notifyFailure(requestSession)
            YouTubeHistoryResult(result.items, result.complete)
        } catch (e: CancellationException) {
            throw e
        } catch (error: Exception) {
            YtLogger.e("HistorySync", "Refresh failed type=${error::class.simpleName}")
            notifyFailure(requestSession)
            YouTubeHistoryResult(emptyList(), complete = false)
        }
    }

    private fun notifyFailure(session: InnerTube.SessionSnapshot) {
        if (!innerTube.hasSapCookieAuth(session) || innerTube.sessionSnapshot() != session) return
        YouTubeSyncState.failed("history") {
            if (innerTube.sessionSnapshot() == session) retrySync()
        }
    }

    suspend fun removeHistoryItems(feedbackTokens: List<String>) {
        val tokens = feedbackTokens.filter { it.isNotBlank() }
        if (tokens.isEmpty() || !isHistorySyncEnabled()) return
        val response = innerTube.feedback(YouTubeClient.WEB_REMIX, tokens)
        check(response.status.isSuccess()) { "History removal failed with HTTP ${response.status.value}" }
    }
}

internal object YouTubeHistoryParser {
    private fun JsonObject.historyFeedbackToken(): String? {
        val menuItems =
            this["menu"]
                ?.jsonObject
                ?.get("menuRenderer")
                ?.jsonObject
                ?.get("items")
                ?.jsonArray
                ?: return null

        for (item in menuItems) {
            val renderer =
                item.jsonObject["menuServiceItemRenderer"]?.jsonObject
                    ?: item.jsonObject["toggleMenuServiceItemRenderer"]?.jsonObject
                    ?: continue
            val iconType =
                renderer["icon"]
                    ?.jsonObject
                    ?.get("iconType")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    ?: renderer["defaultIcon"]
                        ?.jsonObject
                        ?.get("iconType")
                        ?.jsonPrimitive
                        ?.contentOrNull
            if (iconType != "REMOVE_FROM_HISTORY") continue

            return renderer["serviceEndpoint"]?.jsonObject.feedbackToken()
                ?: renderer["defaultServiceEndpoint"]?.jsonObject.feedbackToken()
                ?: renderer["toggledServiceEndpoint"]?.jsonObject.feedbackToken()
        }
        return null
    }

    private fun JsonObject.historyShelfTitle(): String? =
        this["title"]?.jsonObject.runText()
            ?: this["header"]
                ?.jsonObject
                ?.get("musicShelfBasicHeaderRenderer")
                ?.jsonObject
                ?.get("title")
                ?.jsonObject
                .runText()
            ?: this["header"]
                ?.jsonObject
                ?.get("musicCarouselShelfBasicHeaderRenderer")
                ?.jsonObject
                ?.get("title")
                ?.jsonObject
                .runText()
            ?: this["header"]
                ?.jsonObject
                ?.get("musicHeaderRenderer")
                ?.jsonObject
                ?.get("title")
                ?.jsonObject
                .runText()

    internal fun parseHistoryResponse(
        response: BrowseResponse,
        inheritedPlayedText: String? = null,
    ): BranchingParsedPage<YouTubeHistoryEntry> {
        val sectionList = response.sectionListRenderer()
        val shelfContinuation = response.continuationContents?.musicShelfContinuation
        val continuations = linkedSetOf<ContinuationBranch>()
        val items = mutableListOf<YouTubeHistoryEntry>()

        fun addItem(
            item: JsonObject,
            playedText: String?,
        ) {
            val renderer =
                item["musicResponsiveListItemRenderer"].asObject()
                    ?: item["musicTwoRowItemRenderer"].asObject()
                    ?: item
            val song = parseItem(renderer) as? SongItem ?: return
            items +=
                YouTubeHistoryEntry(
                    song = song,
                    playedText = playedText.orEmpty(),
                    feedbackToken = renderer.historyFeedbackToken(),
                )
        }

        fun addShelf(
            shelf: JsonObject,
            fallbackPlayedText: String?,
        ): String? {
            val playedText = shelf.historyShelfTitle() ?: fallbackPlayedText
            shelf.directHistoryContinuationTokens().forEach { token ->
                continuations += ContinuationBranch(token, playedText)
            }
            shelf["contents"].asArray().orEmpty().forEach { item ->
                item.asObject()?.let { addItem(it, playedText) }
            }
            return playedText
        }

        sectionList?.directHistoryContinuationTokens()?.forEach { continuations += ContinuationBranch(it) }
        sectionList?.findAllObjects("musicShelfRenderer").orEmpty().forEach { addShelf(it, null) }
        shelfContinuation?.let { addShelf(it, inheritedPlayedText) }

        listOfNotNull(
            response.onResponseReceivedActions,
            response.onResponseReceivedCommands,
            response.onResponseReceivedEndpoints,
        ).forEach { actions ->
            actions.forEach { element ->
                val action = element.asObject() ?: return@forEach
                val continuationItems =
                    action["appendContinuationItemsAction"].asObject()?.get("continuationItems").asArray()
                        ?: action["reloadContinuationItemsCommand"].asObject()?.get("continuationItems").asArray()
                        ?: action["appendContinuationItemsCommand"].asObject()?.get("continuationItems").asArray()
                        ?: return@forEach
                var playedText = inheritedPlayedText
                continuationItems.forEach { item ->
                    val itemObject = item.asObject() ?: return@forEach
                    itemObject["musicShelfRenderer"].asObject()?.let { shelf ->
                        playedText = addShelf(shelf, playedText)
                    } ?: run {
                        itemObject.directHistoryContinuationTokens().forEach { token ->
                            continuations += ContinuationBranch(token, playedText)
                        }
                        addItem(itemObject, playedText)
                    }
                }
            }
        }

        return BranchingParsedPage(items, continuations)
    }

    private fun JsonObject.directHistoryContinuationTokens(): Set<String> =
        buildSet {
            this@directHistoryContinuationTokens["continuations"].findContinuationTokens().forEach(::add)
            this@directHistoryContinuationTokens["continuationItemRenderer"].findContinuationTokens().forEach(::add)
            this@directHistoryContinuationTokens["contents"]
                .asArray()
                .orEmpty()
                .mapNotNull { it.asObject() }
                .mapNotNull { it["continuationItemRenderer"] }
                .flatMapTo(this) { it.findContinuationTokens() }
        }
}

internal object YouTubeItemParser {
    private val whitespaceRegex = Regex("\\s+")
    private val localizedCountRegex = Regex("""^\p{N}+[.,]\p{N}+\s+.+""")
    private val artworkSizeRegex = Regex("=w\\d+-h\\d+.*$")
    private val audienceRegex = Regex("(?i)\\b(?:views|plays|listeners|audience)\\b")
    private val yearRegex = Regex("\\d{4}")
    private val podcastDateRegex =
        Regex(
            "(?i)^(?:today|yesterday|just now|\\d+\\s*(?:minutes?|hours?|days?|weeks?|months?|years?|mo|[smhdwy])\\s+ago|(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|jun(?:e)?|jul(?:y)?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\\.?\\s+\\d{1,2}(?:,\\s*\\d{4})?|\\d{1,2}[/-]\\d{1,2}[/-]\\d{2,4})$",
        )

    private val textDurationRegex =
        Regex(
            """^(?:(\d+)\s*(?:hr|hrs|h|hours?))?\s*(?:(\d+)\s*(?:min|mins|m|minutes?))?\s*(?:(\d+)\s*(?:s|secs?|seconds?))?$""",
            RegexOption.IGNORE_CASE,
        )

    private fun parseTextDuration(text: String): Long? {
        val match = textDurationRegex.matchEntire(text.trim()) ?: return null
        val hours = match.groupValues[1].toLongOrNull()
        val minutes = match.groupValues[2].toLongOrNull()
        val seconds = match.groupValues[3].toLongOrNull()
        if (hours == null && minutes == null && seconds == null) return null
        return (hours ?: 0L) * 3600L + (minutes ?: 0L) * 60L + (seconds ?: 0L)
    }

    /** Episode rows list "views • date" in `subtitle` and the duration in `playbackProgress`; classify each piece by shape. */
    private fun episodeStats(item: JsonObject): Triple<String?, String?, Long?> {
        var views: String? = null
        var date: String? = null
        var duration: Long? = null
        val sources =
            listOf(
                item["subtitle"],
                item["playbackProgress"]
                    ?.jsonObject
                    ?.get("musicPlaybackProgressRenderer")
                    ?.jsonObject
                    ?.get("durationText"),
            )
        sources.forEach { source ->
            source.textContent()?.split('•', '·')?.forEach { raw ->
                val text = raw.trim()
                when {
                    text.contains("views", true) || text.contains("plays", true) -> views = views ?: text
                    text.isPodcastDateText() && !text.matches(yearRegex) -> date = date ?: text
                    else -> parseTextDuration(text)?.let { duration = duration ?: it }
                }
            }
        }
        return Triple(views, date, duration)
    }

    private fun String.isPodcastDateText(): Boolean =
        trim().replace(whitespaceRegex, " ").matches(podcastDateRegex) ||
            trim().matches(yearRegex)

    fun parseItem(item: JsonObject?): YTItem? {
        if (item == null) return null
        return try {
            item["musicCategoryListItemRenderer"]?.jsonObject?.let(::parseCategoryItem)
                ?: item["musicNavigationButtonRenderer"]?.jsonObject?.let(::parseCategoryItem)
                ?: item["musicMultiRowListItemRenderer"]?.jsonObject?.let(::parseMultiRow)
                ?: parseRenderer(unwrapRenderer(item))
        } catch (_: Exception) {
            null
        }
    }

    private fun parseRenderer(item: JsonObject): YTItem? {
        parseNavigationButton(item)?.let { return it }
        if (item["onTap"].asObject()?.watchEndpoint()?.string("videoId") != null &&
            item["title"] != null
        ) {
            parseMultiRow(item)?.let { return it }
        }
        if (item.containsKey("playbackProgress")) parseMultiRow(item)?.let { return it }
        if (item["flexColumns"] != null || item["playlistItemData"] != null) return parseResponsiveItem(item)
        return parseTwoRowItem(item)
    }

    private fun unwrapRenderer(item: JsonObject): JsonObject =
        item["musicResponsiveListItemRenderer"]?.jsonObject?.let(::unwrapRenderer)
            ?: item["musicTwoRowItemRenderer"]?.jsonObject?.let(::unwrapRenderer)
            ?: item["musicNavigationButtonRenderer"]?.jsonObject?.let(::unwrapRenderer)
            ?: item["musicMultiRowListItemRenderer"]?.jsonObject?.let(::unwrapRenderer)
            ?: item

    private fun parseNavigationButton(item: JsonObject): BrowseItem? {
        val title = item["buttonText"]?.jsonObject.runText() ?: item["text"]?.jsonObject.runText() ?: return null
        val endpoint = item["clickCommand"]?.jsonObject ?: item["navigationEndpoint"]?.jsonObject
        val browseId = endpoint.browseId() ?: return null
        return BrowseItem(browseId, title, params = endpoint.browseParams())
    }

    private fun parseCategoryItem(item: JsonObject): BrowseItem? {
        val title =
            item["buttonText"]?.jsonObject.runText()
                ?: item["text"]?.jsonObject.runText()
                ?: item["title"]?.jsonObject.runText()
                ?: return null
        val endpoint = item["clickCommand"]?.jsonObject ?: item["navigationEndpoint"]?.jsonObject ?: item["onTap"]?.jsonObject
        val browseId = endpoint.browseId() ?: return null
        return BrowseItem(browseId, title, params = endpoint.browseParams())
    }

    private fun parseMultiRow(item: JsonObject): YTItem? {
        val title =
            item["title"].firstRunText()
                ?: item["secondTitle"].firstRunText()
                ?: return null
        val endpoint =
            item["onTap"]?.jsonObject
                ?: item["navigationEndpoint"]?.jsonObject
                ?: item["playNavigationEndpoint"]?.jsonObject
                ?: item["overlay"]
                    ?.jsonObject
                    ?.get("musicItemThumbnailOverlayRenderer")
                    ?.jsonObject
                    ?.get("content")
                    ?.jsonObject
                    ?.get("musicPlayButtonRenderer")
                    ?.jsonObject
                    ?.get("playNavigationEndpoint")
                    ?.jsonObject
        val watchEndpoint = endpoint?.watchEndpoint()
        val videoId = watchEndpoint?.string("videoId") ?: return null
        val playlistSetVideoId = watchEndpoint.string("playlistSetVideoId")
        val playbackProgress =
            item["playbackProgress"]
                ?.jsonObject
                ?.get("musicPlaybackProgressRenderer")
                ?.jsonObject
        val durationText = playbackProgress?.get("durationText")
        val durationDisplayText =
            durationText.textContent()?.trim { it.isWhitespace() || it == '•' || it == '·' }?.takeIf(
                String::isNotBlank,
            )
        val duration =
            durationText.runs()?.firstNotNullOfOrNull { parseDurationSeconds(it.jsonObject.string("text")) }
                ?: parseDurationSeconds(durationDisplayText)
                ?: item.fixedColumnDuration()
        val metadataRuns =
            item["secondSubtitle"].runs()?.takeIf { it.isNotEmpty() }
                ?: item["secondarySubtitle"].runs()?.takeIf { it.isNotEmpty() }
                ?: item["secondTitle"].runs()
        val metadata = extractMetadata(metadataRuns)
        val artists = metadata.artists
        val thumbnail = item.musicThumbnail()
        val flags = item.rendererFlags()
        return if (flags.podcastEpisode) {
            val (views, date, textDuration) = episodeStats(item)
            EpisodeItem(
                videoId,
                title,
                thumbnail,
                artists.firstOrNull(),
                podcastId = metadata.podcastId,
                publishDateText = date,
                duration = duration ?: textDuration ?: metadata.duration,
                viewCountText = views,
                description = item["description"]?.jsonObject.runText()?.trim(),
                playlistSetVideoId = playlistSetVideoId,
                subtitle = item["subtitle"].textContent()?.trim()?.takeIf(String::isNotBlank),
                durationText = durationDisplayText,
                playbackProgressPercent = playbackProgress?.get("playbackProgressPercentage")?.jsonPrimitive?.intOrNull,
                playbackPositionMs = watchEndpoint["startTimeSeconds"]?.jsonPrimitive?.longOrNull?.times(1000L),
                isUnavailable = isUnavailable(item, title, duration ?: textDuration ?: metadata.duration),
            )
        } else {
            val isExplicit = flags.explicit
            SongItem(
                videoId,
                title,
                thumbnail,
                artists,
                album = metadata.album,
                duration = duration ?: metadata.duration,
                isExplicit = isExplicit,
                playlistSetVideoId = playlistSetVideoId,
                explicitness = isExplicit,
                musicVideoType = item.musicVideoType() ?: title.inferredMusicVideoType(item.hasVideoThumbnail()),
                playCountText = metadata.playCountText,
                isNew = flags.newRelease,
                isUnavailable = isUnavailable(item, title, duration ?: metadata.duration),
            )
        }
    }

    private fun parseResponsiveItem(item: JsonObject): YTItem? {
        if (isUploadedType(item.musicVideoType()) || item.findFirstObject("musicDeletePrivatelyOwnedEntityCommand") != null) {
            return parseUploadedSongRenderer(item)
        }
        val flexColumns = item["flexColumns"].asArray().orEmpty()
        val title =
            flexColumns
                .getOrNull(0)
                .asObject()
                ?.get("musicResponsiveListItemFlexColumnRenderer")
                .asObject()
                ?.get("text")
                .firstRunText()
                ?: if (item["playlistItemData"] != null) "" else return null
        val endpoint = item["navigationEndpoint"].asObject() ?: item["onTap"].asObject()
        val browseId = endpoint.browseId()
        val pageType = endpoint.browsePageType()
        val videoId =
            item["playlistItemData"]?.jsonObject.string("videoId")
                ?: endpoint.watchEndpoint()?.string("videoId")
                ?: item["overlay"]
                    ?.jsonObject
                    ?.get("musicItemThumbnailOverlayRenderer")
                    ?.jsonObject
                    ?.get("content")
                    ?.jsonObject
                    ?.get("musicPlayButtonRenderer")
                    ?.jsonObject
                    ?.get("playNavigationEndpoint")
                    ?.jsonObject
                    .watchEndpoint()
                    ?.string("videoId")
                ?: flexColumns
                    .getOrNull(0)
                    .flexColumnRuns()
                    ?.firstOrNull()
                    ?.jsonObject
                    ?.get("navigationEndpoint")
                    ?.jsonObject
                    .watchEndpoint()
                    ?.string("videoId")
        val playlistSetVideoId =
            item["playlistItemData"]?.jsonObject.string("playlistSetVideoId")
                ?: item.string("playlistSetVideoId")
                ?: endpoint.watchEndpoint()?.string("playlistSetVideoId")
        val thumbnail = item.musicThumbnail()

        val isAlbum = browseId != null && (pageType.isAlbumPageType() || browseId.isAlbumBrowseId())
        if (videoId != null && !isAlbum) {
            val metadataRuns = flexColumns.drop(1).flatMap { it.flexColumnRuns().orEmpty() }
            val metadata = extractMetadata(JsonArray(metadataRuns))
            val artists = metadata.artists
            val album = metadata.album
            val duration = metadata.duration ?: item.fixedColumnDuration()
            return playableItem(
                item,
                videoId,
                title,
                thumbnail,
                artists,
                album,
                duration,
                playlistSetVideoId,
                metadata.playCountText,
                metadata.podcastId,
            )
        }

        if (browseId != null) {
            val subtitleRuns =
                item["subtitle"].runs()?.takeIf { it.isNotEmpty() }
                    ?: flexColumns.getOrNull(1).flexColumnRuns()
            val metadata = extractMetadata(subtitleRuns)
            val subtitle = subtitleRuns.subtitleText()
            val flags = item.rendererFlags()
            return browseItem(
                browseId,
                title,
                thumbnail,
                pageType,
                endpoint.browseParams(),
                metadata.artists,
                subtitle,
                flags.editable,
                subtitleRuns.extractYear(),
                metadata.type,
                isExplicit = flags.explicit,
                isNew = flags.newRelease,
                countText = subtitleRuns.collectionCountText(),
                duration = metadata.duration,
                isUnavailable = isUnavailable(item, title, metadata.duration),
                podcastId = metadata.podcastId,
            )
        }
        return null
    }

    private fun parseTwoRowItem(item: JsonObject): YTItem? {
        val title =
            item["title"].firstRunText()
                ?: (item["title"] as? JsonPrimitive)?.contentOrNull
                ?: return null
        val endpoint =
            item["navigationEndpoint"]?.jsonObject
                ?: item["onTap"]?.jsonObject
                ?: item["playNavigationEndpoint"]?.jsonObject
        val browseId = endpoint.browseId()
        val videoId = endpoint.watchEndpoint()?.string("videoId")
        val playlistSetVideoId = endpoint.watchEndpoint()?.string("playlistSetVideoId")
        val subtitleRuns = item["subtitle"].runs()
        val metadata = extractMetadata(subtitleRuns)
        val thumbnail = item.musicThumbnail()
        if (videoId != null) {
            return playableItem(
                item,
                videoId,
                title,
                thumbnail,
                metadata.artists,
                metadata.album,
                metadata.duration,
                playlistSetVideoId,
                metadata.playCountText,
                metadata.podcastId,
            )
        }
        return browseId?.let {
            val flags = item.rendererFlags()
            browseItem(
                it,
                title,
                thumbnail,
                endpoint.browsePageType(),
                endpoint.browseParams(),
                metadata.artists,
                subtitleRuns.subtitleText(),
                flags.editable,
                subtitleRuns.extractYear(),
                metadata.type,
                isExplicit = flags.explicit,
                isNew = flags.newRelease,
                countText = subtitleRuns.collectionCountText(),
                duration = metadata.duration,
                isUnavailable = isUnavailable(item, title, metadata.duration),
                podcastId = metadata.podcastId,
            )
        }
    }

    private fun playableItem(
        renderer: JsonObject,
        videoId: String,
        title: String,
        thumbnail: String?,
        artists: List<ArtistTiny>,
        album: AlbumTiny?,
        duration: Long?,
        playlistSetVideoId: String?,
        playCountText: String?,
        podcastId: String?,
    ): YTItem {
        val flags = renderer.rendererFlags()
        if (flags.podcastEpisode) {
            return EpisodeItem(
                videoId,
                title,
                thumbnail,
                artists.firstOrNull(),
                duration = duration,
                podcastId = podcastId,
                isUnavailable = isUnavailable(renderer, title, duration),
                playlistSetVideoId = playlistSetVideoId,
                playbackPositionMs =
                    (renderer["onTap"]?.jsonObject ?: renderer["navigationEndpoint"]?.jsonObject)
                        .watchEndpoint()
                        ?.get("startTimeSeconds")
                        ?.jsonPrimitive
                        ?.longOrNull
                        ?.times(1000L),
                playbackProgressPercent =
                    renderer["playbackProgress"]
                        ?.jsonObject
                        ?.get("musicPlaybackProgressRenderer")
                        ?.jsonObject
                        ?.get("playbackProgressPercentage")
                        ?.jsonPrimitive
                        ?.intOrNull,
            )
        }
        val isExplicit = flags.explicit
        return SongItem(
            videoId,
            title,
            thumbnail,
            artists,
            album,
            duration,
            isExplicit = isExplicit,
            playlistSetVideoId = playlistSetVideoId,
            explicitness = isExplicit,
            musicVideoType = renderer.musicVideoType() ?: title.inferredMusicVideoType(renderer.hasVideoThumbnail()),
            playCountText = playCountText,
            isNew = flags.newRelease,
            isUnavailable = isUnavailable(renderer, title, duration),
        )
    }

    internal fun isUnavailable(
        renderer: JsonObject,
        title: String,
        duration: Long?,
    ): Boolean {
        if (renderer.string("musicItemRendererDisplayPolicy") != "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT") return false
        if (title.isBlank()) return true
        // Browse restrictions belong to that client; playback may succeed with another one.
        if ((duration ?: 0L) > 0L) return false
        val titleEndpoint =
            renderer["flexColumns"]
                .asArray()
                ?.getOrNull(0)
                .flexColumnRuns()
                ?.firstOrNull()
                .asObject()
                ?.get("navigationEndpoint")
        val endpoints =
            listOf(
                renderer["onTap"],
                renderer["navigationEndpoint"],
                renderer["playNavigationEndpoint"],
                renderer["overlay"].asObject()?.findFirstObject("musicPlayButtonRenderer"),
                titleEndpoint,
            )
        return endpoints.none {
            !it
                .asObject()
                .watchEndpoint()
                ?.string("videoId")
                .isNullOrBlank()
        }
    }

    private fun browseItem(
        browseId: String,
        title: String,
        thumbnail: String?,
        pageType: String?,
        params: String?,
        artists: List<ArtistTiny>,
        subtitle: String?,
        isEditable: Boolean,
        year: String?,
        type: String? = null,
        isExplicit: Boolean = false,
        isNew: Boolean = false,
        countText: String? = null,
        duration: Long? = null,
        isUnavailable: Boolean = false,
        podcastId: String? = null,
    ): YTItem =
        when {
            browseId.startsWith("MPED") ||
                pageType == "MUSIC_PAGE_TYPE_NON_MUSIC_AUDIO_TRACK_PAGE" ||
                pageType?.contains("PODCAST_EPISODE") == true -> {
                EpisodeItem(
                    id = browseId.removePrefix("MPED"),
                    title = title,
                    thumbnail = thumbnail,
                    author = artists.firstOrNull(),
                    podcastId = podcastId,
                    duration = duration,
                    isUnavailable = isUnavailable,
                )
            }

            pageType.isPodcastPageType() || browseId.startsWith("MPSP") -> {
                PodcastItem(
                    browseId,
                    title,
                    thumbnail,
                    author = subtitle,
                    channelId = artists.firstOrNull { it.id?.startsWith("UC") == true }?.id,
                )
            }

            pageType.isArtistPageType() || browseId.startsWith("UC") -> {
                ArtistItem(browseId, title, thumbnail)
            }

            pageType.isAlbumPageType() || browseId.startsWith("MPREb") || browseId.contains("release_detail") -> {
                AlbumItem(
                    browseId,
                    title,
                    thumbnail,
                    artists,
                    year = year,
                    type = type,
                    songCount = parseDisplayCount(countText),
                    isExplicit = isExplicit,
                    isNew = isNew,
                )
            }

            pageType.isPlaylistPageType() || browseId.isPlaylistBrowseId() -> {
                PlaylistItem(
                    browseId,
                    title,
                    thumbnail,
                    author = artists.firstOrNull()?.name?.takeUnless { browseId.isMixPlaylistId() },
                    songCount = countText,
                    isEditable = isEditable,
                    subtitle = subtitle,
                )
            }

            else -> {
                BrowseItem(browseId, title, thumbnail, params, subtitle)
            }
        }

    private class MetadataCollector {
        val artists = mutableListOf<ArtistTiny>()
        val ambiguousLinks = mutableListOf<Pair<String, String>>()
        val unlinked = mutableListOf<String>()
        var album: AlbumTiny? = null
        var duration: Long? = null
        var playCountText: String? = null
        var type: String? = null

        fun classify(
            text: String,
            endpoint: JsonObject?,
        ) {
            if (text.isBlank()) return
            val browseId = endpoint.browseId()
            if (browseId != null && (endpoint.browsePageType().isAlbumPageType() || browseId.isAlbumBrowseId())) {
                album = AlbumTiny(browseId, text)
                return
            }
            if (browseId != null && (endpoint.browsePageType().isArtistPageType() || browseId.startsWith("UC"))) {
                artists += ArtistTiny(browseId, text)
                return
            }
            if (browseId != null) {
                ambiguousLinks += browseId to text
                return
            }
            val lower = text.lowercase()
            when {
                lower in setOf("song", "video", "album", "single", "ep", "playlist") -> type = text

                lower.contains("views") ||
                    lower.contains("plays") ||
                    lower.contains("listeners") ||
                    lower.contains("audience") -> playCountText = text

                parseDurationSeconds(text) != null -> duration = parseDurationSeconds(text)

                text.firstOrNull()?.isDigit() == true &&
                    (
                        artists.isNotEmpty() || ambiguousLinks.isNotEmpty() || unlinked.isNotEmpty() ||
                            localizedCountRegex.matches(text)
                    ) -> playCountText = text

                else -> unlinked += text
            }
        }
    }

    internal fun extractMetadata(runs: JsonArray?): Metadata {
        val collector = MetadataCollector()
        runs?.forEach { element ->
            val run = element.jsonObject
            val text = run.string("text")?.trim().orEmpty()
            if (text.isBlank() || text in setOf("•", "&", ",")) return@forEach
            val endpoint = run["navigationEndpoint"]?.jsonObject
            if (endpoint.browseId() == null && text.isPodcastDateText()) return@forEach
            if (endpoint?.browseId() == null && " • " in text) {
                text.split(" • ").forEach { collector.classify(it.trim(), null) }
            } else {
                collector.classify(text, endpoint)
            }
        }
        val artists = collector.artists
        val ambiguousLinks = collector.ambiguousLinks
        val unlinked = collector.unlinked
        var album = collector.album
        val duration = collector.duration
        val playCountText = collector.playCountText
        val type = collector.type
        val names =
            unlinked.filterNot {
                it.matches(yearRegex)
            }

        if (artists.isEmpty()) {
            if (ambiguousLinks.isNotEmpty() && names.isEmpty()) {
                val candidate =
                    ambiguousLinks.firstOrNull { (id, _) -> id.startsWith("UC") || id.startsWith("FEmusic_library_privately_owned_artist") }
                        ?: ambiguousLinks[0]
                val artistId = candidate.first.takeUnless { it.isAlbumBrowseId() }
                artists += ArtistTiny(artistId, candidate.second)
            } else if (names.isNotEmpty()) {
                artists += ArtistTiny(null, names[0])
            }
        }

        if (album == null) {
            val usedAmbiguousForArtist = artists.any { it.name == ambiguousLinks.firstOrNull()?.second }
            val albumCandidate =
                if (usedAmbiguousForArtist) {
                    ambiguousLinks.getOrNull(1)
                } else {
                    ambiguousLinks.firstOrNull()
                }
            if (albumCandidate != null) {
                album = AlbumTiny(albumCandidate.first, albumCandidate.second)
            } else {
                // Digit-prefixed unlinked album candidates are often localized play counts, unlike linked artists such as 2Pac.
                names
                    .filterNot { name -> name.firstOrNull()?.isDigit() == true || artists.any { it.name == name } }
                    .firstOrNull()
                    ?.let { album = AlbumTiny(null, it) }
            }
        }

        val podcastId =
            runs?.firstNotNullOfOrNull { element ->
                val endpoint = element.jsonObject["navigationEndpoint"]?.jsonObject
                endpoint.browseId()?.takeIf { id ->
                    id.startsWith("MPSP") || endpoint.browsePageType() == "MUSIC_PAGE_TYPE_PODCAST_SHOW_DETAIL_PAGE"
                }
            }
        return Metadata(artists, album, duration, playCountText, type, podcastId)
    }

    private fun JsonObject.musicThumbnail(): String? {
        val thumbnailContainer = this["thumbnailRenderer"].asObject() ?: this["thumbnail"].asObject()
        return thumbnailContainer
            ?.get("musicThumbnailRenderer")
            .asObject()
            ?.get("thumbnail")
            .asObject()
            ?.get("thumbnails")
            .asArray()
            .largestThumbnailUrl()
            ?.replace(artworkSizeRegex, "=s0")
    }

    private fun JsonArray?.largestThumbnailUrl(): String? {
        var largestUrl: String? = null
        var largestSize = -1L
        this?.forEach { thumbnail ->
            val value = thumbnail.jsonObject
            val url = value.string("url") ?: return@forEach
            val width = value.string("width")?.toLongOrNull() ?: 0L
            val height = value.string("height")?.toLongOrNull() ?: 0L
            val size = if (width > 0L && height > 0L) width * height else maxOf(width, height)
            if (size >= largestSize) {
                largestUrl = url
                largestSize = size
            }
        }
        return largestUrl
    }

    private fun JsonObject?.watchEndpoint(): JsonObject? {
        val value = this ?: return null
        value["watchEndpoint"]?.jsonObject?.let { return it }
        listOf("innertubeCommand", "playNavigationEndpoint", "navigationEndpoint", "command")
            .firstNotNullOfOrNull { key -> value[key]?.jsonObject?.watchEndpoint() }
            ?.let { return it }
        return null
    }

    private fun JsonObject?.browseEndpoint(): JsonObject? = this?.get("browseEndpoint")?.jsonObject

    private fun JsonObject?.browseId(): String? = browseEndpoint()?.string("browseId")

    private fun JsonObject?.browseParams(): String? = browseEndpoint()?.string("params")

    private fun JsonObject?.browsePageType(): String? =
        browseEndpoint()
            ?.get("browseEndpointContextSupportedConfigs")
            ?.jsonObject
            ?.get("browseEndpointContextMusicConfig")
            ?.jsonObject
            ?.string("pageType")

    private fun JsonObject?.string(key: String): String? = this?.get(key)?.jsonPrimitive?.contentOrNull

    private fun JsonElement?.runs(): JsonArray? = asObject()?.get("runs").asArray()

    private fun JsonObject.fixedColumnDuration(): Long? =
        parseDurationSeconds(
            this["fixedColumns"]
                .asArray()
                ?.getOrNull(0)
                .asObject()
                ?.get("musicResponsiveListItemFixedColumnRenderer")
                .asObject()
                ?.get("text")
                .textContent(),
        )

    private fun JsonElement?.firstRunText(): String? = runs().firstText() ?: (this as? JsonObject)?.string("simpleText")

    private fun JsonElement?.flexColumnRuns(): JsonArray? =
        asObject()
            ?.get("musicResponsiveListItemFlexColumnRenderer")
            .asObject()
            ?.get("text")
            .asObject()
            ?.get("runs")
            .asArray()

    private fun JsonArray?.firstText(): String? = this?.getOrNull(0)?.jsonObject?.string("text")

    private fun JsonArray?.subtitleText(): String? =
        this
            ?.joinToString("") { it.jsonObject.string("text").orEmpty() }
            ?.trim()
            ?.replace(" • ", " •\u00a0")
            ?.replace(" · ", " ·\u00a0")
            ?.takeIf(String::isNotEmpty)

    private fun JsonArray?.collectionCountText(): String? {
        val last = this?.lastOrNull()?.jsonObject ?: return null
        if (last["navigationEndpoint"] != null) return null
        return last
            .string("text")
            ?.substringAfterLast(" • ")
            ?.trim()
            ?.takeIf { text ->
                text.firstOrNull()?.isDigit() == true && text.any(Char::isWhitespace) && text.any(Char::isLetter) &&
                    !text.contains(audienceRegex)
            }
    }

    private fun JsonArray?.extractYear(): String? =
        this?.firstNotNullOfOrNull {
            it.jsonObject
                .string("text")
                ?.trim()
                ?.takeIf(yearRegex::matches)
        }

    private fun JsonObject?.runText(): String? =
        this
            ?.get("runs")
            ?.jsonArray
            ?.joinToString("") { it.jsonObject.string("text").orEmpty() }
            ?.takeIf(String::isNotBlank)

    private fun String?.isPlaylistPageType(): Boolean = this?.contains("PLAYLIST") == true

    private fun String?.isAlbumPageType(): Boolean = this?.contains("ALBUM") == true

    private fun String?.isArtistPageType(): Boolean = this?.contains("ARTIST") == true || this?.contains("USER_CHANNEL") == true

    private fun String?.isPodcastPageType(): Boolean = this?.contains("PODCAST") == true

    private fun String.isAlbumBrowseId(): Boolean =
        startsWith("MPREb") || contains("release_detail") || startsWith("FEmusic_release_detail")

    private fun String.isPlaylistBrowseId(): Boolean =
        startsWith("FEmusic_library_") || startsWith("VL") || startsWith("PL") || startsWith("RD") || startsWith("LM:")

    internal data class Metadata(
        val artists: List<ArtistTiny>,
        val album: AlbumTiny?,
        val duration: Long?,
        val playCountText: String? = null,
        val type: String? = null,
        val podcastId: String? = null,
    )
}

internal fun parseDurationSeconds(text: String?): Long? {
    // Some locales (e.g. Indonesian) format durations as 3.42 instead of 3:42.
    val parts = text?.trim()?.split(':', '.') ?: return null
    if (parts.size !in 2..3 || parts.drop(1).any { it.length != 2 }) return null
    val values = parts.map { it.toLongOrNull() ?: return null }
    if (values.any { it < 0L } || values.drop(1).any { it > 59L }) return null
    return values.fold(0L) { total, value -> total * 60L + value }
}

internal fun String.playlistIdFromCanonicalUrl(): String? =
    substringAfter('?', missingDelimiterValue = "")
        .substringBefore('#')
        .split('&')
        .firstNotNullOfOrNull { parameter ->
            val name = parameter.substringBefore('=', missingDelimiterValue = "")
            val value = parameter.substringAfter('=', missingDelimiterValue = "").trim()
            value.takeIf { name == "list" && it.isNotEmpty() }
        }

internal class YouTubePlaybackTracking(
    private val innerTube: InnerTube,
) {
    suspend fun getPlaybackTrackingUrl(
        videoId: String,
        playlistId: String? = null,
    ): String? =
        fetchPlaybackTracking(
            videoId = videoId,
            playlistId = playlistId,
            clientPlaybackNonce = generateClientPlaybackNonce(),
            playbackSession = null,
        )?.playbackUrl

    fun playbackTrackingSession(): PlaybackTrackingSession = PlaybackTrackingSession(innerTube.sessionSnapshot())

    fun isPlaybackTrackingSessionCurrent(playbackSession: PlaybackTrackingSession): Boolean =
        innerTube.sessionSnapshot() == playbackSession.snapshot

    internal fun playbackReportingAccountKey(playbackSession: PlaybackTrackingSession = playbackTrackingSession()): String? {
        val session = playbackSession.snapshot
        supportedYouTubeAuthCredential(session.cookie.orEmpty()) ?: return null
        val identity = session.dataSyncId?.takeIf { it.isNotBlank() } ?: return null
        return "datasync:$identity:${session.authUser}"
    }

    internal suspend fun getPlaybackTracking(
        videoId: String,
        clientPlaybackNonce: String,
        playbackSession: PlaybackTrackingSession,
    ): PlaybackTrackingData? =
        fetchPlaybackTracking(
            videoId = videoId,
            playlistId = null,
            clientPlaybackNonce = clientPlaybackNonce,
            playbackSession = playbackSession,
        )

    private suspend fun fetchPlaybackTracking(
        videoId: String,
        playlistId: String?,
        clientPlaybackNonce: String,
        playbackSession: PlaybackTrackingSession?,
    ): PlaybackTrackingData? =
        try {
            val httpResponse =
                if (playbackSession == null) {
                    innerTube.player(
                        client = YouTubeClient.WEB_REMIX,
                        videoId = videoId,
                        playlistId = playlistId,
                    )
                } else {
                    innerTube.playerWithSessionBound(
                        client = YouTubeClient.WEB_REMIX,
                        videoId = videoId,
                        playlistId = playlistId,
                        signatureTimestamp = null,
                        poToken = null,
                        requestVisitorData = null,
                        requestSession = playbackSession.snapshot,
                    )
                }
            YtLogger.w("HistorySync", "Tracking status=${httpResponse.status.value}")
            val response = httpResponse.bodyLimited<PlayerResponse>(PLAYER_NEXT_RESPONSE_LIMIT)
            response.playbackTracking?.let { tracking ->
                PlaybackTrackingData(
                    clientPlaybackNonce = clientPlaybackNonce,
                    playbackUrl = tracking.videostatsPlaybackUrl?.baseUrl,
                    watchtimeUrl = tracking.videostatsWatchtimeUrl?.baseUrl,
                    scheduledFlushWalltimeSeconds = tracking.videostatsScheduledFlushWalltimeSeconds,
                    defaultFlushIntervalSeconds = tracking.videostatsDefaultFlushIntervalSeconds,
                    resolvedAtEpochMs =
                        kotlin.time.Clock.System
                            .now()
                            .toEpochMilliseconds(),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (error: Exception) {
            YtLogger.e("HistorySync", "Tracking failed type=${error::class.simpleName}")
            null
        }

    internal fun isPlaybackReportingEnabled(): Boolean =
        innerTube.hasSapCookieAuth() && Settings.shared.ytmSync && !Settings.shared.pauseListenHistory

    internal suspend fun registerPlayback(
        playbackTrackingUrl: String,
        clientPlaybackNonce: String,
        currentMediaTime: String,
        format: Int?,
        playbackSession: PlaybackTrackingSession,
    ): Boolean {
        if (!isPlaybackReportingEnabled() || !isPlaybackTrackingSessionCurrent(playbackSession)) return false
        val playbackUrl = normalizePlaybackStatsUrl(playbackTrackingUrl) ?: return false
        val response =
            innerTube.registerPlaybackWithSession(
                client = YouTubeClient.WEB_REMIX,
                url = playbackUrl,
                cpn = clientPlaybackNonce,
                playlistId = null,
                requestSession = playbackSession.snapshot,
                currentMediaTime = currentMediaTime,
                final = false,
                format = format,
            )
        if (!response.status.isSuccess()) YtLogger.w("HistorySync", "Playback report status=${response.status.value}")
        return response.status.isSuccess()
    }

    internal suspend fun registerWatchtime(
        watchtimeTrackingUrl: String,
        clientPlaybackNonce: String,
        startTimes: String,
        endTimes: String,
        currentMediaTime: String,
        realTime: String,
        final: Boolean,
        format: Int?,
        playbackSession: PlaybackTrackingSession,
    ): Boolean {
        if (!isPlaybackReportingEnabled() || !isPlaybackTrackingSessionCurrent(playbackSession)) return false
        val watchtimeUrl = normalizePlaybackStatsUrl(watchtimeTrackingUrl) ?: return false
        val response =
            innerTube.registerWatchtimeWithSession(
                client = YouTubeClient.WEB_REMIX,
                url = watchtimeUrl,
                cpn = clientPlaybackNonce,
                startTimes = startTimes,
                endTimes = endTimes,
                currentMediaTime = currentMediaTime,
                realTime = realTime,
                final = final,
                format = format,
                requestSession = playbackSession.snapshot,
            )
        if (!response.status.isSuccess()) YtLogger.w("HistorySync", "Watchtime report status=${response.status.value}")
        return response.status.isSuccess()
    }

    private fun normalizePlaybackStatsUrl(value: String): String? {
        val parsed = runCatching { Url(value) }.getOrNull() ?: return null
        if (parsed.protocol != URLProtocol.HTTPS || parsed.port != 443 || parsed.user != null || parsed.password != null) return null
        if (parsed.encodedPath !in setOf("/api/stats/playback", "/api/stats/watchtime")) return null
        return when (parsed.host) {
            "music.youtube.com", "s.youtube.com" -> value
            else -> null
        }
    }
}

internal fun JsonObject.isLivePlayerResponse(fallbackDurationSeconds: Long? = null): Boolean {
    val details = this["videoDetails"].asObject()
    val duration =
        details
            ?.get("lengthSeconds")
            .primitiveText()
            ?.toLongOrNull()
            ?.takeIf { it > 0L }
            ?: fallbackDurationSeconds?.takeIf { it > 0L }
    val liveFlags =
        listOf(
            details?.get("isLive"),
            details?.get("isLiveNow"),
            findFirstObject("liveBroadcastDetails")?.get("isLiveNow"),
        ).mapNotNull { it?.jsonPrimitive?.booleanOrNull }
    val streamingData = this["streamingData"].asObject()
    val hlsOnly =
        streamingData?.get("hlsManifestUrl").primitiveText()?.isNotBlank() == true &&
            streamingData?.get("formats").asArray().isNullOrEmpty() &&
            streamingData?.get("adaptiveFormats").asArray().isNullOrEmpty()
    // isLiveContent also marks recordings and premieres; only current stream evidence counts.
    return true in liveFlags || (false !in liveFlags && duration == null && hlsOnly)
}

internal class YouTubePlaylistEdits(
    private val innerTube: InnerTube,
    private val invalidateExpiredSession: (InnerTube.SessionSnapshot) -> Unit,
    private val playlistContainsSong: suspend (String, String) -> Boolean,
    private val onPlaylistNotFound: suspend (String) -> Unit = {},
    private val onSongAdded: (InnerTube.SessionSnapshot, String, String) -> Unit = { _, _, _ -> },
) {
    private companion object {
        const val PLAYLIST_EDIT_THROTTLE_MS = 500L
    }

    private val playlistEditMutex = Mutex()
    private var lastPlaylistEditAtMs = 0L

    private suspend fun currentEditSession(previous: InnerTube.SessionSnapshot): InnerTube.SessionSnapshot {
        currentCoroutineContext().ensureActive()
        val current = innerTube.sessionSnapshot()
        if (current != previous && !current.isDelegationInstallationOf(previous) && !current.isVisitorPublicationOf(previous)) {
            throw CancellationException("InnerTube session changed")
        }
        return current
    }

    internal suspend fun runQueuedPlaylistEdit(block: suspend () -> Unit) {
        playlistEditMutex.withLock {
            val elapsed =
                kotlin.time.Clock.System
                    .now()
                    .toEpochMilliseconds() - lastPlaylistEditAtMs
            if (elapsed in 0L until PLAYLIST_EDIT_THROTTLE_MS) {
                delay((PLAYLIST_EDIT_THROTTLE_MS - elapsed).milliseconds)
            }
            try {
                block()
            } finally {
                lastPlaylistEditAtMs =
                    kotlin.time.Clock.System
                        .now()
                        .toEpochMilliseconds()
            }
        }
    }

    internal suspend fun runSessionPlaylistEdit(
        playlistId: String,
        requireEditableId: Boolean = true,
        reconcileNotFound: Boolean = true,
        session: InnerTube.SessionSnapshot = innerTube.sessionSnapshot(),
        block: suspend (InnerTube, String, InnerTube.SessionSnapshot) -> Unit,
    ) {
        val requestTube = innerTube.createIsolatedSession(true)
        requestTube.replaceSession(
            session.cookie,
            session.visitorData,
            session.dataSyncId,
            session.authUser,
            session.useLoginForBrowse,
            session.delegatedSessionId,
        )
        try {
            require(innerTube.hasSapCookieAuth(session))
            val id = playlistId.removePrefix("VL")
            if (requireEditableId) require(id.isEditablePlaylistId())
            runQueuedPlaylistEdit {
                currentEditSession(session)
                try {
                    block(requestTube, id, session)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    // Expiry handling already checked and invalidated the captured account.
                    if (error is YouTubeSessionExpiredException) throw error
                    currentEditSession(session)
                    if (reconcileNotFound && id.isEditablePlaylistId() &&
                        (error is PlaylistNotFoundException || (error is InnerTubeHttpException && error.status.value == 404))
                    ) {
                        onPlaylistNotFound(id)
                        throw PlaylistNotFoundException(id)
                    }
                    throw error
                }
                currentEditSession(session)
            }
        } finally {
            requestTube.close()
        }
    }

    fun canManagePlaylists(): Boolean = innerTube.hasSapCookieAuth()

    suspend fun setPlaylistSaved(
        playlistId: String,
        saved: Boolean,
    ): Result<Unit> =
        try {
            runSessionPlaylistEdit(playlistId, requireEditableId = false) { requestTube, id, _ ->
                val response =
                    if (saved) {
                        requestTube.likePlaylist(YouTubeClient.WEB_REMIX, id)
                    } else {
                        requestTube.unlikePlaylist(YouTubeClient.WEB_REMIX, id)
                    }
                check(response.status.isSuccess())
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }

    suspend fun createPlaylist(title: String): Result<String> =
        try {
            require(canManagePlaylists()) { "YouTube Music sign-in is required" }
            val normalizedTitle = title.trim()
            require(normalizedTitle.isNotEmpty()) { "Playlist name cannot be empty" }
            val response = innerTube.createPlaylist(YouTubeClient.WEB_REMIX, normalizedTitle)
            check(response.status.isSuccess()) { "Create playlist failed with HTTP ${response.status.value}" }
            Result.success(response.bodyLimited<CreatePlaylistResponse>(SMALL_RESPONSE_LIMIT).playlistId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }

    suspend fun renamePlaylist(
        playlistId: String,
        title: String,
    ): Result<Unit> =
        try {
            require(canManagePlaylists()) { "YouTube Music sign-in is required" }
            val normalizedTitle = title.trim()
            require(normalizedTitle.isNotEmpty()) { "Playlist name cannot be empty" }
            runSessionPlaylistEdit(playlistId) { requestTube, id, _ ->
                val response = requestTube.renamePlaylist(YouTubeClient.WEB_REMIX, id, normalizedTitle)
                if (response.status.value == 404) throw PlaylistNotFoundException(id)
                check(response.status.isSuccess()) { "Rename playlist failed with HTTP ${response.status.value}" }
                check(response.bodyLimited<JsonObject>(SMALL_RESPONSE_LIMIT)["status"]?.jsonPrimitive?.contentOrNull == "STATUS_SUCCEEDED")
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }

    suspend fun setPlaylistDescription(
        playlistId: String,
        description: String,
    ): Result<Unit> =
        try {
            require(canManagePlaylists()) { "YouTube Music sign-in is required" }
            val normalizedDescription = description.trim()
            runSessionPlaylistEdit(playlistId) { requestTube, id, _ ->
                val response = requestTube.setPlaylistDescription(YouTubeClient.WEB_REMIX, id, normalizedDescription)
                if (response.status.value == 404) throw PlaylistNotFoundException(id)
                check(response.status.isSuccess()) { "Set playlist description failed with HTTP ${response.status.value}" }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }

    suspend fun setPlaylistThumbnail(
        playlistId: String,
        image: ByteArray,
    ): Result<String?> =
        try {
            require(canManagePlaylists()) { "YouTube Music sign-in is required" }
            require(image.isNotEmpty()) { "Playlist cover image must not be empty" }
            var thumbnail: String? = null
            runSessionPlaylistEdit(playlistId, reconcileNotFound = false) { requestTube, id, _ ->
                val response = requestTube.setPlaylistThumbnail(YouTubeClient.WEB_REMIX, id, image)
                check(response.status.isSuccess()) { "Set playlist cover failed with HTTP ${response.status.value}" }
                thumbnail = parseEditPlaylistThumbnail(response.bodyAsTextLimited(FEED_RESPONSE_LIMIT))
            }
            Result.success(thumbnail)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }

    suspend fun removePlaylistThumbnail(playlistId: String): Result<String?> =
        try {
            require(canManagePlaylists()) { "YouTube Music sign-in is required" }
            var thumbnail: String? = null
            runSessionPlaylistEdit(playlistId, reconcileNotFound = false) { requestTube, id, _ ->
                val response = requestTube.removePlaylistThumbnail(YouTubeClient.WEB_REMIX, id)
                check(response.status.isSuccess()) { "Remove playlist cover failed with HTTP ${response.status.value}" }
                thumbnail =
                    parseEditPlaylistThumbnail(
                        response.bodyAsTextLimited(FEED_RESPONSE_LIMIT),
                        validateRemovalStatus = true,
                    )
            }
            Result.success(thumbnail)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }

    private fun parseEditPlaylistThumbnail(
        body: String,
        validateRemovalStatus: Boolean = false,
    ): String? {
        val root =
            try {
                Json.parseToJsonElement(body).jsonObject
            } catch (_: Exception) {
                return null
            }
        // Header-only edits can succeed, but an explicit rejection must not be treated as a missing image.
        if (validateRemovalStatus && "status" in root) {
            check(root["status"]?.jsonPrimitive?.contentOrNull == "STATUS_SUCCEEDED") { "Remove playlist cover was rejected" }
        }
        return try {
            val candidates =
                listOfNotNull(
                    root["newHeader"]?.jsonObject,
                    root["header"]?.jsonObject,
                    root,
                )
            candidates.firstNotNullOfOrNull(::largestThumbnailInTree)
        } catch (_: Exception) {
            null
        }
    }

    private fun largestThumbnailInTree(element: JsonObject): String? {
        var bestUrl: String? = null
        var bestWidth = -1

        fun visitThumbnails(thumbnails: JsonArray) {
            thumbnails.forEach { item ->
                val obj = item.jsonObject
                val url = obj["url"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                val width = obj["width"]?.jsonPrimitive?.intOrNull ?: 0
                if (width >= bestWidth) {
                    bestWidth = width
                    bestUrl = url
                }
            }
        }

        fun visit(node: kotlinx.serialization.json.JsonElement) {
            when (node) {
                is JsonObject -> {
                    node["thumbnails"]?.jsonArray?.let(::visitThumbnails)
                    node.values.forEach(::visit)
                }

                is JsonArray -> {
                    node.forEach(::visit)
                }

                else -> {
                }
            }
        }
        visit(element)
        return bestUrl
    }

    suspend fun deletePlaylist(playlistId: String): Result<Unit> =
        try {
            runSessionPlaylistEdit(playlistId, requireEditableId = false, reconcileNotFound = false) { requestTube, _, requestSession ->
                currentEditSession(requestSession)
                require(innerTube.hasSapCookieAuth(requestSession)) { "YouTube Music sign-in is required" }
                val ownershipResponse =
                    try {
                        requestTube.browse(
                            YouTubeClient.WEB_REMIX,
                            browseId = playlistId.toPlaylistBrowseId(),
                            setLogin = true,
                        )
                    } catch (e: InnerTubeHttpException) {
                        currentEditSession(requestSession)
                        if (
                            isExpiredYouTubeSessionResponse(
                                e.status.value,
                                hasAuthenticatedSession = true,
                            )
                        ) {
                            invalidateExpiredSession(currentEditSession(requestSession))
                            throw YouTubeSessionExpiredException()
                        }
                        if (e.status.value == 404) {
                            return@runSessionPlaylistEdit
                        }
                        throw e
                    }
                currentEditSession(requestSession)
                if (
                    isExpiredYouTubeSessionResponse(
                        ownershipResponse.status.value,
                        hasAuthenticatedSession = true,
                    )
                ) {
                    invalidateExpiredSession(currentEditSession(requestSession))
                    throw YouTubeSessionExpiredException()
                }
                if (ownershipResponse.status.value == 404) {
                    return@runSessionPlaylistEdit
                }
                check(ownershipResponse.status.isSuccess()) {
                    "Resolve playlist ownership failed with HTTP ${ownershipResponse.status.value}"
                }
                val ownershipBody = ownershipResponse.bodyAsTextLimited(FEED_RESPONSE_LIMIT)
                repositoryJson.decodeFromString<BrowseResponse>(ownershipBody)
                val owned =
                    ownershipBody.contains("deletePlaylistEndpoint") ||
                        ownershipBody.contains("musicPlaylistEditHeaderRenderer")
                deleteRemotePlaylist(requestTube, owned, playlistId, requestSession)
                currentEditSession(requestSession)
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }

    private suspend fun deleteRemotePlaylist(
        requestTube: InnerTube,
        owned: Boolean,
        playlistId: String,
        requestSession: InnerTube.SessionSnapshot,
    ) {
        suspend fun runEndpoint(isDelete: Boolean): HttpResponse =
            if (isDelete) {
                requestTube.deletePlaylist(YouTubeClient.WEB_REMIX, playlistId, requestTube.sessionSnapshot())
            } else {
                requestTube.unlikePlaylist(YouTubeClient.WEB_REMIX, playlistId, requestTube.sessionSnapshot())
            }

        fun failRemoval(
            isDelete: Boolean,
            status: Int,
        ): Nothing =
            if (isDelete) {
                error("Delete playlist failed with HTTP $status")
            } else {
                throw PlaylistRemovalFailedException()
            }

        var isDelete = owned
        repeat(2) { attempt ->
            currentEditSession(requestSession)
            val response =
                try {
                    runEndpoint(isDelete)
                } catch (e: InnerTubeHttpException) {
                    currentEditSession(requestSession)
                    if (
                        isExpiredYouTubeSessionResponse(
                            e.status.value,
                            hasAuthenticatedSession = true,
                        )
                    ) {
                        invalidateExpiredSession(currentEditSession(requestSession))
                        throw YouTubeSessionExpiredException()
                    }
                    if (e.status.value == 404) return
                    if (attempt == 0 && e.status.value in 400..499) {
                        isDelete = !isDelete
                        return@repeat
                    }
                    failRemoval(isDelete, e.status.value)
                }
            currentEditSession(requestSession)
            if (
                isExpiredYouTubeSessionResponse(
                    response.status.value,
                    hasAuthenticatedSession = true,
                )
            ) {
                invalidateExpiredSession(currentEditSession(requestSession))
                throw YouTubeSessionExpiredException()
            }
            if (response.status.value == 404) return
            if (response.status.isSuccess()) return
            if (attempt == 0 && response.status.value in 400..499) {
                isDelete = !isDelete
            } else {
                failRemoval(isDelete, response.status.value)
            }
        }
    }

    suspend fun addPlaylistToPlaylist(
        playlistId: String,
        sourcePlaylistId: String,
    ): Result<Unit> =
        try {
            val destination = playlistId.removePrefix("VL")
            val source = sourcePlaylistId.removePrefix("VL")
            require(source.isNotBlank() && destination.isNotBlank() && source != destination)
            runSessionPlaylistEdit(destination, reconcileNotFound = false) { requestTube, id, _ ->
                val response = requestTube.addPlaylistToPlaylist(YouTubeClient.WEB_REMIX, id, source)
                check(response.status.isSuccess()) { "Copy playlist failed with HTTP ${response.status.value}" }
                check(response.bodyLimited<JsonObject>(SMALL_RESPONSE_LIMIT)["status"]?.jsonPrimitive?.contentOrNull == "STATUS_SUCCEEDED")
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }

    suspend fun addToPlaylist(
        playlistId: String,
        videoId: String,
        allowDuplicate: Boolean = true,
        session: InnerTube.SessionSnapshot = innerTube.sessionSnapshot(),
    ): Result<Unit> =
        try {
            runSessionPlaylistEdit(playlistId, session = session) { requestTube, id, requestSession ->
                require(innerTube.hasSapCookieAuth(requestSession))
                currentEditSession(requestSession)
                val alreadyPresent = !allowDuplicate && playlistContainsSong(playlistId, videoId)
                currentEditSession(requestSession)
                if (alreadyPresent) throw PlaylistSongAlreadyPresentException()
                val response = requestTube.addToPlaylist(YouTubeClient.WEB_REMIX, id, videoId)
                if (response.status.value == 404) throw PlaylistNotFoundException(id)
                check(response.status.isSuccess()) { "Add song failed with HTTP ${response.status.value}" }
                val status = response.bodyLimited<JsonObject>(SMALL_RESPONSE_LIMIT)["status"]?.jsonPrimitive?.contentOrNull
                check(status == "STATUS_SUCCEEDED") { "Add song failed with status ${status ?: "missing"}" }
                onSongAdded(currentEditSession(requestSession), id, videoId)
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }

    suspend fun movePlaylistSong(
        playlistId: String,
        setVideoId: String,
        successorSetVideoId: String?,
    ): Result<Unit> =
        try {
            runSessionPlaylistEdit(playlistId) { requestTube, id, _ ->
                val response = requestTube.movePlaylistSong(YouTubeClient.WEB_REMIX, id, setVideoId, successorSetVideoId)
                if (response.status.value == 404) throw PlaylistNotFoundException(id)
                if (!response.status.isSuccess()) {
                    val text = response.bodyAsTextLimited(1024)
                    Logger.e(
                        "PlaylistEdits",
                        "movePlaylistSong failed HTTP ${response.status.value} (playlist=$playlistId, set=$setVideoId, succ=$successorSetVideoId): $text",
                    )
                    error("Move song failed with HTTP ${response.status.value}: $text")
                }
                check(response.bodyLimited<JsonObject>(SMALL_RESPONSE_LIMIT)["status"]?.jsonPrimitive?.contentOrNull == "STATUS_SUCCEEDED")
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e("PlaylistEdits", "movePlaylistSong exception", e)
            Result.failure(e)
        }

    suspend fun removePlaylistSong(
        playlistId: String,
        setVideoId: String,
        videoId: String,
    ): Result<Unit> =
        try {
            runSessionPlaylistEdit(playlistId) { requestTube, id, _ ->
                val response = requestTube.removePlaylistSong(YouTubeClient.WEB_REMIX, id, setVideoId, videoId)
                if (response.status.value == 404) throw PlaylistNotFoundException(id)
                check(response.status.isSuccess()) { "Remove song failed with HTTP ${response.status.value}" }
                check(response.bodyLimited<JsonObject>(SMALL_RESPONSE_LIMIT)["status"]?.jsonPrimitive?.contentOrNull == "STATUS_SUCCEEDED")
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }

    suspend fun removePlaylistSongs(
        playlistId: String,
        songs: List<Pair<String, String>>,
    ): Result<Unit> =
        try {
            if (songs.isEmpty()) return Result.success(Unit)
            runSessionPlaylistEdit(playlistId) { requestTube, id, _ ->
                val response = requestTube.removePlaylistSongs(YouTubeClient.WEB_REMIX, id, songs)
                if (response.status.value == 404) throw PlaylistNotFoundException(id)
                check(response.status.isSuccess()) { "Remove songs failed with HTTP ${response.status.value}" }
                check(response.bodyLimited<JsonObject>(SMALL_RESPONSE_LIMIT)["status"]?.jsonPrimitive?.contentOrNull == "STATUS_SUCCEEDED")
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
}

internal data class PlaylistMembership(
    val ids: Set<String>,
    val complete: Boolean,
    val online: Boolean,
)

internal class YouTubePlaylistMembership(
    private val nowMs: () -> Long,
) {
    internal class Entry {
        val mutex = Mutex()
        var readers = 0
        var revision = 0L
        var observedAt = 0L
        var membership: PlaylistMembership? = null
    }

    internal data class Snapshot(
        val entry: Entry,
        val revision: Long,
        val observedAt: Long,
    )

    private val lock = SynchronizedObject()
    private val entries = linkedMapOf<Pair<InnerTube.SessionSnapshot, String>, Entry>()

    private fun entry(
        session: InnerTube.SessionSnapshot,
        playlistId: String,
        acquire: Boolean = false,
    ): Entry =
        synchronized(lock) {
            entries.keys.removeAll { it.first != session }
            entries.getOrPut(session to playlistId.removePrefix("VL")) { Entry() }.also {
                if (acquire) it.readers++
                while (entries.size > 64) {
                    val removable = entries.entries.firstOrNull { it.value.readers == 0 } ?: break
                    entries.remove(removable.key)
                }
            }
        }

    fun snapshot(
        session: InnerTube.SessionSnapshot,
        playlistId: String,
    ): Snapshot = synchronized(lock) { entry(session, playlistId).let { Snapshot(it, it.revision, nowMs()) } }

    fun remember(
        snapshot: Snapshot,
        membership: PlaylistMembership,
    ) = synchronized(lock) {
        if (snapshot.entry.revision == snapshot.revision && membership.online && snapshot.observedAt >= snapshot.entry.observedAt) {
            snapshot.entry.membership = membership
            snapshot.entry.observedAt = snapshot.observedAt
        }
    }

    private fun fresh(entry: Entry): PlaylistMembership? = entry.membership.takeIf { nowMs() - entry.observedAt in 0 until 5 * 60_000L }

    suspend fun get(
        session: InnerTube.SessionSnapshot,
        playlistId: String,
        songId: String?,
        load: suspend () -> PlaylistMembership,
    ): PlaylistMembership {
        val entry = entry(session, playlistId, acquire = true)
        return try {
            entry.mutex.withLock {
                var result: PlaylistMembership? = null
                while (result == null) {
                    val snapshot =
                        synchronized(lock) {
                            fresh(entry)?.let { if (it.complete || (songId != null && songId in it.ids)) return@withLock it }
                            Snapshot(entry, entry.revision, nowMs())
                        }
                    val loaded = load()
                    synchronized(lock) {
                        if (entry.revision == snapshot.revision) {
                            remember(snapshot, loaded)
                            result = loaded
                        }
                    }
                }
                result
            }
        } finally {
            synchronized(lock) { entry.readers-- }
        }
    }

    fun added(
        session: InnerTube.SessionSnapshot,
        playlistId: String,
        songId: String,
    ) = synchronized(lock) {
        val entry = entry(session, playlistId)
        val previous = fresh(entry)
        entry.revision++
        entry.membership = PlaylistMembership(previous?.ids.orEmpty() + songId, previous?.complete == true, online = true)
        if (previous == null) entry.observedAt = nowMs()
    }

    fun invalidate(
        session: InnerTube.SessionSnapshot,
        playlistId: String,
    ) = synchronized(lock) {
        val entry = entry(session, playlistId)
        entry.revision++
        entry.membership = null
    }
}

internal object YouTubePlaylistParser {
    fun parsePlaylistSections(
        response: BrowseResponse,
        parsed: YouTubeResponseParser.ParsedBrowse,
        playlistId: String,
    ): Map<String, List<YTItem>> {
        val header = response.header
        val editable = header?.musicEditablePlaylistDetailHeaderRenderer
        val detailHeaders =
            listOfNotNull(
                header?.musicDetailHeaderRenderer,
                editable
                    ?.get("header")
                    .asObject()
                    ?.get("musicDetailHeaderRenderer")
                    .asObject(),
            )
        val headers =
            detailHeaders +
                listOfNotNull(
                    editable
                        ?.get("header")
                        .asObject()
                        ?.get("musicResponsiveHeaderRenderer")
                        .asObject(),
                    header?.musicResponsiveHeaderRenderer,
                ) +
                listOfNotNull(
                    response.contents?.singleColumnBrowseResultsRenderer,
                    response.contents?.twoColumnBrowseResultsRenderer,
                ).flatMap { it.findAllObjects("musicResponsiveHeaderRenderer") }
        val microformat = response.microformat?.get("microformatDataRenderer").asObject()
        val title = headers.firstNotNullOfOrNull { it["title"].textContent() } ?: microformat?.get("title").primitiveText()
        val thumbnail =
            headers.firstNotNullOfOrNull { it["thumbnail"].thumbnailUrl() }
                ?: editable?.get("thumbnail").thumbnailUrl()
                ?: microformat?.get("thumbnail").thumbnailUrl()
        val description =
            headers.firstNotNullOfOrNull { it["description"].descriptionText() }
                ?: editable?.get("description").descriptionText()
                ?: microformat?.get("description").descriptionText()
        val author = headers.firstNotNullOfOrNull { author(it, it in detailHeaders) }.takeUnless { playlistId.isMixPlaylistId() }
        val statistics = headers.map { statistics(it, author?.name) }.maxByOrNull { it.size }.orEmpty()

        if (title == null && parsed.sections.values.all(List<YTItem>::isEmpty) && parsed.continuationBranches.isEmpty()) {
            return emptyMap()
        }

        val playlistInfo =
            PlaylistItem(
                id = playlistId,
                title = title ?: "Playlist",
                thumbnail = thumbnail,
                author = author?.name,
                authorId = author?.browseId,
                authorThumbnail = author?.thumbnail,
                viewCount = statistics.getOrNull(statistics.size - 3),
                songCount = statistics.getOrNull(if (statistics.size > 1) statistics.size - 2 else 0),
                durationText = statistics.lastOrNull()?.takeIf { statistics.size > 1 },
                isEditable = playlistId.isEditablePlaylistId() && (editable != null || response.hasPlaylistEditControls()),
                description = description,
            )

        return parsed.sections + ("header" to listOf(playlistInfo))
    }

    private data class Author(
        val name: String,
        val browseId: String?,
        val thumbnail: String?,
    )

    private fun author(
        header: JsonObject,
        isDetailHeader: Boolean,
    ): Author? {
        val facepile = header["facepile"].asObject()?.get("avatarStackViewModel").asObject()
        val strapline = header["straplineTextOne"].asObject()
        val subtitle = header["subtitle"].asObject()
        val linkedAuthor = subtitle?.get("runs").asArray()?.firstOrNull { it.asObject()?.findFirstObject("browseEndpoint") != null }
        val name =
            facepile?.get("text").textContent()
                ?: strapline.textContent()
                ?: linkedAuthor?.asObject()?.get("text").primitiveText()
                ?: subtitle.metadataParts().let { parts ->
                    // Legacy detail headers put the creator between the type and year, or in the only run.
                    if (!isDetailHeader) {
                        null
                    } else {
                        (if (parts.size > 1) parts.getOrNull(1) else parts.firstOrNull())?.takeUnless { it.all(Char::isDigit) }
                    }
                }
        return name?.takeIf(String::isNotBlank)?.let {
            val source = facepile ?: strapline ?: linkedAuthor.asObject()
            Author(
                name = it,
                browseId = source?.findFirstObject("browseEndpoint")?.get("browseId").primitiveText(),
                thumbnail = facepile?.bestChannelThumbnailUrl() ?: header["straplineThumbnail"].asObject()?.bestChannelThumbnailUrl(),
            )
        }
    }

    private fun statistics(
        header: JsonObject,
        authorName: String?,
    ): List<String> {
        val subtitle =
            (
                header["subtitle"]
                    .asObject()
                    ?.get("runs")
                    .asArray()
                    ?.filter { it.asObject()?.findFirstObject("browseEndpoint") == null }
                    ?.joinToString("") {
                        it
                            .asObject()
                            ?.get("text")
                            .primitiveText()
                            .orEmpty()
                    }?.let { JsonPrimitive(it) } ?: header["subtitle"]
            ).metadataParts().filter { part ->
                part != authorName && part.any(Char::isDigit) && !part.all(Char::isDigit)
            }
        // Both header versions order statistics as optional views, track count, then duration.
        return (subtitle + header["secondSubtitle"].metadataParts()).filter { it != authorName }
    }

    private fun JsonElement?.thumbnailUrl(): String? {
        val obj = asObject() ?: return null
        val thumbnails = obj["thumbnails"].asArray() ?: obj.findFirstObject("thumbnail")?.get("thumbnails").asArray()
        return thumbnails
            ?.lastOrNull()
            .asObject()
            ?.get("url")
            .primitiveText()
    }

    private fun JsonElement?.metadataParts(): List<String> =
        textContent()
            ?.split('•', '·')
            ?.map(String::trim)
            ?.filter(String::isNotEmpty)
            .orEmpty()
}

internal object YouTubePodcastEpisodeParser {
    internal fun parseNewPodcastEpisodes(response: JsonObject): List<SongItem> {
        val episodes = mutableListOf<SongItem>()

        fun runText(element: JsonElement?): String? =
            (element as? JsonObject)
                ?.get("runs")
                ?.let { runsElement ->
                    (runsElement as? JsonArray)
                        ?.joinToString("") { run ->
                            (run as? JsonObject)
                                ?.get("text")
                                ?.let { textElement ->
                                    (textElement as? JsonPrimitive)?.contentOrNull
                                }.orEmpty()
                        }?.takeIf { it.isNotBlank() }
                }
                ?: (element as? JsonObject)
                    ?.get("simpleText")
                    ?.let { (it as? JsonPrimitive)?.contentOrNull }

        fun stringValue(element: JsonElement?): String? = (element as? JsonPrimitive)?.contentOrNull

        fun watchEndpoint(renderer: JsonObject): JsonObject? {
            fun findEndpoint(candidate: JsonElement?): JsonObject? {
                val candidateObject = candidate as? JsonObject ?: return null
                val direct = candidateObject["watchEndpoint"]?.jsonObject
                if (direct?.get("videoId") != null) return direct
                val command = candidateObject["innertubeCommand"]?.jsonObject
                val commandEndpoint = command?.get("watchEndpoint")?.jsonObject
                if (commandEndpoint?.get("videoId") != null) return commandEndpoint
                val commandMetadata = candidateObject["commandMetadata"]?.jsonObject
                val nestedCommand = commandMetadata?.get("webCommandMetadata")?.jsonObject
                if (nestedCommand?.get("url") != null) {
                    val url = nestedCommand["url"]?.jsonPrimitive?.contentOrNull
                    val videoId = url?.substringAfter("watch?v=", "")?.substringBefore('&')
                    if (!videoId.isNullOrBlank()) {
                        return buildJsonObject { put("videoId", JsonPrimitive(videoId)) }
                    }
                }
                return null
            }

            listOf(
                renderer["onTap"],
                renderer["navigationEndpoint"],
                renderer["playNavigationEndpoint"],
                renderer["playlistItemData"],
            ).forEach { candidate ->
                findEndpoint(candidate)?.let { return it }
            }
            return null
        }

        fun thumbnailUrl(renderer: JsonObject): String? {
            val thumbnailContainer = renderer["thumbnailRenderer"]?.jsonObject ?: renderer["thumbnail"]?.jsonObject
            val thumbnails =
                thumbnailContainer
                    ?.get("musicThumbnailRenderer")
                    ?.jsonObject
                    ?.get("thumbnail")
                    ?.jsonObject
                    ?.get("thumbnails")
                    ?.jsonArray
                    ?: thumbnailContainer?.get("thumbnails")?.jsonArray
            return thumbnails
                ?.lastOrNull()
                ?.jsonObject
                ?.get("url")
                ?.let { stringValue(it) }
                ?.replace(Regex("=w\\d+-h\\d+.*$"), "=s0")
        }

        fun fallbackRdpnItem(element: JsonObject): SongItem? {
            val renderer =
                element["musicMultiRowListItemRenderer"]?.jsonObject
                    ?: element["musicResponsiveListItemRenderer"]?.jsonObject
                    ?: element["musicTwoRowItemRenderer"]?.jsonObject
                    ?: return null
            val playlistItemData = renderer["playlistItemData"]?.jsonObject
            val endpoint = watchEndpoint(renderer)
            val videoId =
                endpoint?.get("videoId")?.let(::stringValue)
                    ?: playlistItemData?.get("videoId")?.let(::stringValue)
                    ?: renderer["videoId"]?.let(::stringValue)
                    ?: return null
            val title =
                runText(renderer["title"])
                    ?: runText(renderer["secondTitle"])
                    ?: renderer["flexColumns"]
                        ?.jsonArray
                        ?.firstOrNull()
                        ?.jsonObject
                        ?.get("musicResponsiveListItemFlexColumnRenderer")
                        ?.jsonObject
                        ?.get("text")
                        ?.let(::runText)
                    ?: return null
            val subtitleRuns =
                renderer["secondSubtitle"]?.jsonObject?.get("runs")?.jsonArray
                    ?: renderer["secondarySubtitle"]?.jsonObject?.get("runs")?.jsonArray
                    ?: renderer["secondTitle"]?.jsonObject?.get("runs")?.jsonArray
            val artists =
                subtitleRuns
                    ?.mapNotNull { run ->
                        val runObject = run as? JsonObject ?: return@mapNotNull null
                        val name = runObject["text"]?.let(::stringValue)?.trim().orEmpty()
                        val isDate =
                            name.matches(
                                Regex(
                                    "(?i)^(?:today|yesterday|just now|\\d+\\s+(?:minute|minutes|hour|hours|day|days|week|weeks|month|months|year|years)\\s+ago|(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\s+\\d{1,2}(?:,\\s*\\d{4})?|\\d{1,2}[/-]\\d{1,2}[/-]\\d{2,4})$",
                                ),
                            ) || name.matches(Regex("\\d{4}"))
                        if (name.isBlank() || name == "•" || name == "|" || isDate) return@mapNotNull null
                        ArtistTiny(
                            runObject["navigationEndpoint"]
                                ?.jsonObject
                                ?.get("browseEndpoint")
                                ?.jsonObject
                                ?.get("browseId")
                                ?.let(::stringValue),
                            name,
                        )
                    }.orEmpty()
            val durationText =
                renderer["fixedColumns"]
                    ?.jsonArray
                    ?.firstOrNull()
                    ?.jsonObject
                    ?.get("musicResponsiveListItemFixedColumnRenderer")
                    ?.jsonObject
                    ?.get("text")
                    ?.let(::runText)
                    ?: renderer["playbackProgress"]
                        ?.jsonObject
                        ?.get("musicPlaybackProgressRenderer")
                        ?.jsonObject
                        ?.get("durationText")
                        ?.let(::runText)
            val duration = parseDurationSeconds(durationText)
            return SongItem(
                id = videoId,
                title = title,
                thumbnail = thumbnailUrl(renderer),
                artists = artists,
                album = null,
                duration = duration,
                playlistSetVideoId =
                    endpoint?.get("playlistSetVideoId")?.let(::stringValue)
                        ?: playlistItemData?.get("playlistSetVideoId")?.let(::stringValue),
                musicVideoType = "MUSIC_VIDEO_TYPE_PODCAST_EPISODE",
                isUnavailable = YouTubeItemParser.isUnavailable(renderer, title, duration),
                playbackPositionMs =
                    endpoint
                        ?.get("startTimeSeconds")
                        ?.jsonPrimitive
                        ?.longOrNull
                        ?.times(1000L),
                playbackProgressPercent =
                    renderer["playbackProgress"]
                        ?.jsonObject
                        ?.get("musicPlaybackProgressRenderer")
                        ?.jsonObject
                        ?.get("playbackProgressPercentage")
                        ?.jsonPrimitive
                        ?.intOrNull,
            )
        }

        fun processItem(element: JsonObject) {
            val parsed = parseItem(element)
            when (parsed) {
                is EpisodeItem -> episodes += parsed.toSongItem()
                is SongItem -> episodes += parsed.copy(musicVideoType = "MUSIC_VIDEO_TYPE_PODCAST_EPISODE")
                else -> fallbackRdpnItem(element)?.let { episodes += it }
            }
        }

        fun processShelf(section: JsonObject) {
            listOf("musicShelfRenderer", "musicCarouselShelfRenderer", "musicPlaylistShelfRenderer")
                .forEach { rendererKey ->
                    section[rendererKey]
                        ?.jsonObject
                        ?.get("contents")
                        ?.jsonArray
                        ?.forEach { item ->
                            val itemObject = item as? JsonObject ?: return@forEach
                            processItem(itemObject)
                        }
                }
        }

        fun addSectionContents(
            contents: JsonArray?,
            target: MutableList<JsonObject>,
        ) {
            contents?.forEach { section ->
                (section as? JsonObject)?.let(target::add)
            }
        }

        val allSections = mutableListOf<JsonObject>()
        val contents = response["contents"] as? JsonObject
        val twoColumn = contents?.get("twoColumnBrowseResultsRenderer") as? JsonObject

        val tabSectionContents =
            (
                (twoColumn?.get("tabs") as? JsonArray)
                    ?.firstOrNull() as? JsonObject
            )?.get("tabRenderer")
                ?.let { it as? JsonObject }
                ?.get("content")
                ?.let { it as? JsonObject }
                ?.get("sectionListRenderer")
                ?.let { it as? JsonObject }
                ?.get("contents")
                ?.let { it as? JsonArray }
        addSectionContents(tabSectionContents, allSections)

        val secondarySectionContents =
            (twoColumn?.get("secondaryContents") as? JsonObject)
                ?.get("sectionListRenderer")
                ?.let { it as? JsonObject }
                ?.get("contents")
                ?.let { it as? JsonArray }
        addSectionContents(secondarySectionContents, allSections)

        val singleColumn = contents?.get("singleColumnBrowseResultsRenderer") as? JsonObject
        val singleColumnSectionContents =
            (
                (singleColumn?.get("tabs") as? JsonArray)
                    ?.firstOrNull() as? JsonObject
            )?.get("tabRenderer")
                ?.let { it as? JsonObject }
                ?.get("content")
                ?.let { it as? JsonObject }
                ?.get("sectionListRenderer")
                ?.let { it as? JsonObject }
                ?.get("contents")
                ?.let { it as? JsonArray }
        addSectionContents(singleColumnSectionContents, allSections)

        allSections.forEach(::processShelf)

        if (episodes.isEmpty()) {
            fun visit(element: JsonElement) {
                when (element) {
                    is JsonObject -> {
                        if (
                            element.containsKey("musicMultiRowListItemRenderer") ||
                            element.containsKey("musicResponsiveListItemRenderer") ||
                            element.containsKey("musicTwoRowItemRenderer")
                        ) {
                            processItem(element)
                        }
                        element.values.forEach(::visit)
                    }

                    is JsonArray -> {
                        element.forEach(::visit)
                    }

                    else -> {}
                }
            }
            visit(response)
        }
        return episodes.distinctBy { it.id }
    }
}

internal object YouTubePodcastParser {
    fun pages(
        initial: PodcastPage,
        savedEpisodes: List<EpisodeItem>,
        load: suspend (String) -> BrowseResponse,
    ): Flow<PodcastPage> =
        flow {
            val savedById = savedEpisodes.associateBy { it.id }
            val author = initial.podcast.author?.let { ArtistTiny(initial.podcast.channelId, it, initial.podcast.thumbnail) }
            val seenTokens = initial.consumedContinuations.toMutableSet()
            val pending = initial.continuations.mapNotNull { it.normalizedContinuation() }.toMutableSet()
            pending.removeAll(seenTokens)
            val seenEpisodes = initial.episodes.mapTo(mutableSetOf()) { it.id }
            var page = initial
            emit(page)
            while (true) {
                val token = pending.firstOrNull() ?: break
                val response = load(token)
                page =
                    withContext(responseDecodeDispatcher) {
                        val parsed = parseBrowseResponse(response)
                        val episodes =
                            buildList {
                                for (items in parsed.sections.values) {
                                    for (item in items) {
                                        val episode =
                                            when (item) {
                                                is EpisodeItem -> item.copy(author = item.author ?: author, podcastId = initial.podcast.id)
                                                is SongItem -> item.toEpisodeItem(author = author, podcastId = initial.podcast.id)
                                                else -> continue
                                            }
                                        if (!seenEpisodes.add(episode.id)) continue
                                        add(
                                            savedById[episode.id]?.let {
                                                episode.copy(
                                                    saved = true,
                                                    playlistSetVideoId = it.playlistSetVideoId,
                                                )
                                            }
                                                ?: episode,
                                        )
                                    }
                                }
                            }
                        seenTokens.add(token)
                        pending.remove(token)
                        parsed.continuationBranches.forEach { branch ->
                            branch.token
                                .normalizedContinuation()
                                ?.takeUnless { it in seenTokens }
                                ?.let(pending::add)
                        }
                        initial.copy(
                            podcast = initial.podcast.copy(episodeCount = seenEpisodes.size.toString()),
                            episodes = episodes,
                            continuations = pending.toList(),
                            consumedContinuations = seenTokens.toSet(),
                        )
                    }
                emit(page)
            }
        }

    fun parsePodcast(
        response: BrowseResponse,
        podcastId: String,
        savedEpisodes: List<EpisodeItem>,
    ): PodcastPage {
        val parsed = parseBrowseResponse(response)
        val header = response.header
        val responsiveHeader =
            response.contents
                ?.twoColumnBrowseResultsRenderer
                ?.get("tabs")
                ?.jsonArray
                ?.getOrNull(0)
                ?.jsonObject
                ?.get("tabRenderer")
                ?.jsonObject
                ?.get("content")
                ?.jsonObject
                ?.get("sectionListRenderer")
                ?.jsonObject
                ?.get("contents")
                ?.jsonArray
                ?.firstNotNullOfOrNull { section ->
                    section.jsonObject["musicResponsiveHeaderRenderer"]?.jsonObject
                }
        val headerCandidates =
            listOfNotNull(
                responsiveHeader,
                header?.musicResponsiveHeaderRenderer,
                header?.musicDetailHeaderRenderer,
                header?.musicVisualHeaderRenderer,
                header?.musicImmersiveHeaderRenderer,
                header?.musicHeaderRenderer,
            )
        val headerObj = headerCandidates.firstOrNull()

        val title =
            headerObj?.get("title")?.jsonObject.runText()
                ?: response.pageTitle()
                ?: parsed.sections.values
                    .flatten()
                    .filterIsInstance<PodcastItem>()
                    .firstOrNull()
                    ?.title
                ?: "Podcast"
        val thumbnail =
            headerCandidates
                .firstNotNullOfOrNull { candidate ->
                    listOf("thumbnail", "straplineThumbnail").firstNotNullOfOrNull { field ->
                        candidate[field]
                            ?.jsonObject
                            ?.let { thumb ->
                                thumb["musicThumbnailRenderer"]?.jsonObject
                                    ?: thumb["croppedSquareThumbnailRenderer"]?.jsonObject
                            }?.get("thumbnail")
                            ?.jsonObject
                            ?.get("thumbnails")
                            ?.jsonArray
                            ?.lastOrNull()
                            ?.jsonObject
                            ?.get("url")
                            ?.jsonPrimitive
                            ?.contentOrNull
                    }
                }?.replace(Regex("=w\\d+-h\\d+.*$"), "=w1000-h1000")
        val authorRun =
            headerCandidates.firstNotNullOfOrNull { candidate ->
                candidate["straplineTextOne"]
                    ?.jsonObject
                    ?.get("runs")
                    ?.jsonArray
                    ?.firstOrNull()
                    ?.jsonObject
            }
        val podcastAuthor =
            authorRun
                ?.get("text")
                ?.jsonPrimitive
                ?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?.let { name ->
                    ArtistTiny(
                        authorRun["navigationEndpoint"]?.jsonObject.browseId(),
                        name,
                        thumbnail = thumbnail,
                    )
                }
        val author = podcastAuthor?.name
        val description =
            headerObj?.get("description")?.jsonObject.runText()
                ?: headerObj
                    ?.get("description")
                    ?.jsonObject
                    ?.get("musicDescriptionShelfRenderer")
                    ?.jsonObject
                    ?.get("description")
                    ?.jsonObject
                    .runText()
        val saved =
            headerObj
                ?.get("buttons")
                ?.jsonArray
                ?.firstNotNullOfOrNull { button ->
                    button.jsonObject["toggleButtonRenderer"]
                        ?.jsonObject
                        ?.get("isToggled")
                        ?.jsonPrimitive
                        ?.booleanOrNull
                }
                ?: (
                    headerObj
                        ?.get("menu")
                        ?.jsonObject
                        ?.get("menuRenderer")
                        ?.jsonObject
                        ?.toString()
                        ?.contains("MUSIC_LIBRARY_STATUS_IN_LIBRARY") == true
                )

        val savedEpisodesById = savedEpisodes.associateBy { it.id }
        val episodes =
            parsed.sections.values
                .flatten()
                .mapNotNull { item ->
                    when (item) {
                        is EpisodeItem -> item.copy(author = item.author ?: podcastAuthor, podcastId = podcastId)
                        is SongItem -> item.toEpisodeItem(author = podcastAuthor, podcastId = podcastId)
                        else -> null
                    }
                }.distinctBy { it.id }
                .map { episode ->
                    savedEpisodesById[episode.id]?.let { savedEpisode ->
                        episode.copy(saved = true, playlistSetVideoId = savedEpisode.playlistSetVideoId)
                    } ?: episode
                }

        return PodcastPage(
            podcast =
                PodcastItem(
                    podcastId,
                    title,
                    thumbnail,
                    author = author,
                    channelId = podcastAuthor?.id?.takeIf { it.startsWith("UC") },
                    episodeCount = episodes.size.takeIf { it > 0 }?.toString(),
                ),
            episodes = episodes,
            description = description,
            saved = saved,
            continuations = parsed.continuationBranches.map { it.token },
        )
    }
}

internal fun SongItem.toEpisodeItem(
    author: ArtistTiny? = null,
    podcastId: String? = null,
): EpisodeItem =
    EpisodeItem(
        id = id,
        title = title,
        thumbnail = thumbnail,
        author = artists.firstOrNull() ?: author,
        duration = duration,
        podcastId = podcastId,
        playlistSetVideoId = playlistSetVideoId,
        playbackPositionMs = playbackPositionMs,
        playbackProgressPercent = playbackProgressPercent,
        isUnavailable = isUnavailable,
    )

internal object YouTubeRadioParser {
    internal fun parseRadioQueueResponse(response: JsonObject): RadioQueuePage {
        val tabs =
            response["contents"]
                ?.jsonObject
                ?.get("singleColumnMusicWatchNextResultsRenderer")
                ?.jsonObject
                ?.get("tabbedRenderer")
                ?.jsonObject
                ?.get("watchNextTabbedResultsRenderer")
                ?.jsonObject
                ?.get("tabs")
                ?.jsonArray

        val queueRenderer =
            tabs
                ?.getOrNull(0)
                ?.jsonObject
                ?.get("tabRenderer")
                ?.jsonObject
                ?.get("content")
                ?.jsonObject
                ?.get("musicQueueRenderer")
                ?.jsonObject

        val panelRenderer =
            queueRenderer
                ?.get("content")
                ?.jsonObject
                ?.get("playlistPanelRenderer")
                ?.jsonObject

        val queuePanel =
            panelRenderer
                ?: response["continuationContents"]
                    ?.jsonObject
                    ?.get("playlistPanelContinuation")
                    ?.jsonObject
        val queueContents = queuePanel?.get("contents")?.jsonArray

        val songs =
            queueContents
                ?.mapNotNull { item -> runCatching { parsePlaylistPanelItem(item.jsonObject) }.getOrNull() }
                .orEmpty()
        val continuations = queuePanel?.get("continuations")
        val continuation =
            continuations
                ?.jsonArray
                ?.firstNotNullOfOrNull {
                    it.jsonObject["nextRadioContinuationData"]
                        ?.jsonObject
                        ?.get("continuation")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        ?.takeIf(String::isNotBlank)
                }
                ?: continuations.findContinuationToken()
                ?: queueContents.findContinuationToken()
        val chips =
            queueRenderer
                ?.get("subHeaderChipCloud")
                ?.jsonObject
                ?.get("chipCloudRenderer")
                ?.jsonObject
                ?.get("chips")
                ?.jsonArray
                ?.mapNotNull(::parseRadioQueueChip)
                .orEmpty()
        return RadioQueuePage(songs = songs, chips = chips, continuation = continuation)
    }

    internal fun parseRadioResponse(response: JsonObject): List<SongItem> = parseRadioQueueResponse(response).songs

    private fun parseRadioQueueChip(element: JsonElement): RadioQueueChip? {
        val renderer = element.jsonObject["chipCloudChipRenderer"]?.jsonObject ?: return null
        val title =
            renderer["text"]
                ?.jsonObject
                ?.get("runs")
                ?.jsonArray
                ?.firstOrNull()
                ?.jsonObject
                ?.get("text")
                ?.jsonPrimitive
                ?.contentOrNull ?: return null
        val watchEndpoint =
            renderer["navigationEndpoint"]
                ?.jsonObject
                ?.get("queueUpdateCommand")
                ?.jsonObject
                ?.get("fetchContentsCommand")
                ?.jsonObject
                ?.get("watchEndpoint")
                ?.jsonObject ?: return null
        val playlistId = watchEndpoint["playlistId"]?.jsonPrimitive?.contentOrNull ?: return null
        val params = watchEndpoint["params"]?.jsonPrimitive?.contentOrNull
        val id = renderer["uniqueId"]?.jsonPrimitive?.contentOrNull ?: "$playlistId:${params.orEmpty()}"
        return RadioQueueChip(
            id = id,
            title = title,
            playlistId = playlistId,
            params = params,
            isSelected = renderer["isSelected"]?.jsonPrimitive?.booleanOrNull == true,
        )
    }

    internal fun parsePlaylistPanelItem(item: JsonObject): SongItem? {
        val renderer =
            item["playlistPanelVideoRenderer"]?.jsonObject
                ?: item["playlistPanelVideoWrapperRenderer"]
                    ?.jsonObject
                    ?.get("primaryRenderer")
                    ?.jsonObject
                    ?.get("playlistPanelVideoRenderer")
                    ?.jsonObject
                ?: return null
        val videoId = renderer["videoId"]?.jsonPrimitive?.contentOrNull ?: return null
        val title =
            renderer["title"]
                ?.jsonObject
                ?.get("runs")
                ?.jsonArray
                ?.getOrNull(0)
                ?.jsonObject
                ?.get("text")
                ?.jsonPrimitive
                ?.contentOrNull ?: return null
        val thumbnail =
            renderer["thumbnail"]
                ?.jsonObject
                ?.get("thumbnails")
                ?.jsonArray
                ?.lastOrNull()
                ?.jsonObject
                ?.get("url")
                ?.jsonPrimitive
                ?.contentOrNull
        val longBylineRuns =
            renderer["longBylineText"]
                ?.jsonObject
                ?.get("runs")
                ?.jsonArray
        val metadata = YouTubeItemParser.extractMetadata(longBylineRuns)
        val artists = metadata.artists.toMutableList()
        var album = metadata.album
        if (artists.isEmpty()) {
            val shortMetadata =
                renderer["shortBylineText"]
                    ?.jsonObject
                    ?.get("runs")
                    ?.jsonArray
                    ?.let { YouTubeItemParser.extractMetadata(it) }
            if (shortMetadata != null) {
                artists.addAll(shortMetadata.artists)
                if (album == null) album = shortMetadata.album
            }
        }
        val durationText =
            renderer["lengthText"]
                ?.jsonObject
                ?.get("runs")
                ?.jsonArray
                ?.getOrNull(0)
                ?.jsonObject
                ?.get("text")
                ?.jsonPrimitive
                ?.contentOrNull
        val durationSec = parseDurationSeconds(durationText)
        return SongItem(
            id = videoId,
            title = title,
            thumbnail = thumbnail,
            artists = artists,
            album = album,
            duration = durationSec,
            isExplicit = renderer.hasExplicitBadge(),
            musicVideoType =
                renderer.musicVideoType() ?: item.musicVideoType() ?: title.inferredMusicVideoType(renderer.hasVideoThumbnail()),
            explicitness = renderer.hasExplicitBadge(),
        )
    }
}

internal class YouTubeSearchOperations(
    private val innerTube: InnerTube,
) {
    private companion object {
        const val MAX_SEARCH_HISTORY_CLEAR_PAGES = 100
        const val MAX_STALE_SEARCH_HISTORY_READS = 5
    }

    suspend fun search(
        query: String,
        recordSearchHistory: Boolean,
    ): List<YTItem>? =
        withContext(responseDecodeDispatcher) {
            try {
                val response =
                    innerTube
                        .search(YouTubeClient.WEB_REMIX, query = query, setLogin = recordSearchHistory)
                        .also { check(it.status.isSuccess()) { "Search failed with HTTP ${it.status.value}" } }
                        .bodyLimited<JsonObject>(FEED_RESPONSE_LIMIT)
                BlockedContent.filterItems(parseSearchResponse(response))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }

    suspend fun getSearchSummary(
        query: String,
        recordSearchHistory: Boolean,
    ): SearchSummaryPage? =
        withContext(responseDecodeDispatcher) {
            try {
                val response =
                    innerTube
                        .search(YouTubeClient.WEB_REMIX, query = query, setLogin = recordSearchHistory)
                        .also { check(it.status.isSuccess()) { "Search failed with HTTP ${it.status.value}" } }
                        .bodyLimited<JsonObject>(FEED_RESPONSE_LIMIT)
                // Merge inferred and API shelves by title to avoid duplicate LazyColumn header keys.
                val blockSnapshot = lazy { BlockedContent.snapshot() }
                val summaries = LinkedHashMap<String, MutableList<YTItem>>()

                val sectionList =
                    response["contents"]
                        ?.jsonObject
                        ?.get("tabbedSearchResultsRenderer")
                        ?.jsonObject
                        ?.get("tabs")
                        ?.jsonArray
                        ?.getOrNull(0)
                        ?.jsonObject
                        ?.get("tabRenderer")
                        ?.jsonObject
                        ?.get("content")
                        ?.jsonObject
                        ?.get("sectionListRenderer")
                        ?.jsonObject
                        ?.get("contents")
                        ?.jsonArray
                        ?: response["contents"]
                            ?.jsonObject
                            ?.get("sectionListRenderer")
                            ?.jsonObject
                            ?.get("contents")
                            ?.jsonArray

                val allItems = mutableListOf<Pair<YTItem, String?>>()
                val shelfSummaries = mutableListOf<Pair<String, List<YTItem>>>()

                sectionList?.forEach { sectionElement ->
                    val sectionObj = sectionElement.jsonObject

                    val cardShelf = sectionObj["musicCardShelfRenderer"]?.jsonObject
                    if (cardShelf != null) {
                        val cardItem = parseCardShelfItem(cardShelf)
                        if (cardItem != null) {
                            allItems.add(cardItem to "Top result")
                        }
                        cardShelf["contents"]?.jsonArray?.forEach { item ->
                            val itemObj = item.jsonObject
                            val ytItem =
                                parseItem(
                                    itemObj["musicResponsiveListItemRenderer"]?.jsonObject
                                        ?: itemObj["musicTwoRowItemRenderer"]?.jsonObject
                                        ?: itemObj,
                                )
                            if (ytItem is SongItem && ytItem.artists.isEmpty() && cardItem is ArtistItem) {
                                allItems.add(
                                    ytItem.copy(
                                        artists =
                                            listOf(
                                                ArtistTiny(
                                                    id = cardItem.id,
                                                    name = cardItem.title,
                                                    thumbnail = cardItem.thumbnail,
                                                ),
                                            ),
                                    ) to "Top result related",
                                )
                            } else if (ytItem != null) {
                                allItems.add(ytItem to "Top result related")
                            }
                        }
                        return@forEach
                    }

                    val itemSection = sectionObj["itemSectionRenderer"]?.jsonObject
                    val actualContents =
                        itemSection?.get("contents")?.jsonArray
                            ?: JsonArray(listOf(sectionElement))

                    actualContents.forEach { contentElement ->
                        val contentObj = contentElement.jsonObject

                        val oldShelf = contentObj["musicShelfRenderer"]?.jsonObject
                        if (oldShelf != null) {
                            val title =
                                oldShelf["title"]
                                    ?.jsonObject
                                    ?.get("runs")
                                    ?.jsonArray
                                    ?.getOrNull(0)
                                    ?.jsonObject
                                    ?.get("text")
                                    ?.jsonPrimitive
                                    ?.contentOrNull
                                    ?: ""
                            val items = mutableListOf<YTItem>()
                            oldShelf["contents"]?.jsonArray?.forEach { item ->
                                val itemObj = item.jsonObject
                                parseItem(
                                    itemObj["musicResponsiveListItemRenderer"]?.jsonObject
                                        ?: itemObj["musicTwoRowItemRenderer"]?.jsonObject
                                        ?: itemObj,
                                )?.let { items.add(it) }
                            }
                            if (items.isNotEmpty() && !title.equals("Profiles", ignoreCase = true)) {
                                shelfSummaries.add(title to items)
                            }
                            return@forEach
                        }

                        val typeLabel =
                            contentObj["musicResponsiveListItemRenderer"]
                                ?.jsonObject
                                ?.get("flexColumns")
                                ?.jsonArray
                                ?.getOrNull(1)
                                ?.jsonObject
                                ?.get("musicResponsiveListItemFlexColumnRenderer")
                                ?.jsonObject
                                ?.get("text")
                                ?.jsonObject
                                ?.get("runs")
                                ?.jsonArray
                                ?.getOrNull(0)
                                ?.jsonObject
                                ?.get("text")
                                ?.jsonPrimitive
                                ?.contentOrNull

                        val ytItem =
                            parseItem(
                                contentObj["musicResponsiveListItemRenderer"]?.jsonObject
                                    ?: contentObj["musicTwoRowItemRenderer"]?.jsonObject
                                    ?: contentObj,
                            )
                        if (ytItem != null) {
                            if (typeLabel != "Profile") {
                                allItems.add(ytItem to typeLabel)
                            }
                        }
                    }
                }

                val topItems = mutableListOf<YTItem>()
                val unlabeledItems = mutableListOf<YTItem>()
                val categoryItems = mutableMapOf<String, MutableList<YTItem>>()
                for ((item, label) in allItems) {
                    when (label) {
                        "Top result", "Top result related" -> topItems.add(item)
                        "Single" -> categoryItems.getOrPut("Album") { mutableListOf() }.add(item)
                        null -> unlabeledItems.add(item)
                        else -> categoryItems.getOrPut(label) { mutableListOf() }.add(item)
                    }
                }

                if (topItems.isNotEmpty()) {
                    mergeSummary(blockSnapshot, summaries, "", topItems)
                }

                shelfSummaries.forEach { (title, items) ->
                    mergeSummary(blockSnapshot, summaries, title, items)
                }

                if (unlabeledItems.isNotEmpty()) {
                    groupItemsByType(unlabeledItems).forEach { mergeSummary(blockSnapshot, summaries, it.title, it.items) }
                }
                val categoryOrder = listOf("Song", "Video", "Album", "Artist", "Playlist", "Podcast", "Episode")
                val categoryTitles =
                    mapOf(
                        "Song" to "Songs",
                        "Video" to "Videos",
                        "Album" to "Albums",
                        "Artist" to "Artists",
                        "Playlist" to "Playlists",
                        "Podcast" to "Podcasts",
                        "Episode" to "Episodes",
                    )
                for (type in categoryOrder) {
                    val items = categoryItems.remove(type)
                    if (items != null) {
                        mergeSummary(blockSnapshot, summaries, categoryTitles[type] ?: type, items)
                    }
                }
                categoryItems.forEach { (label, items) ->
                    mergeSummary(blockSnapshot, summaries, label, items)
                }

                SearchSummaryPage(
                    summaries.map { (title, items) ->
                        SearchSummary(title, items.toList(), isTopResult = title.isEmpty() && topItems.isNotEmpty())
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.e("YouTubeSearch", "Search summary failed", e)
                SearchSummaryPage(
                    emptyList(),
                    onlineSearchFailed = true,
                    onlineSearchError = e.toYouTubeRequestError(),
                )
            }
        }

    private fun mergeSummary(
        blockSnapshot: Lazy<SongBlockSnapshot>,
        summaries: LinkedHashMap<String, MutableList<YTItem>>,
        title: String,
        items: List<YTItem>,
    ) {
        if (items.isEmpty()) return
        val visibleItems = BlockedContent.filterItems(items, blockSnapshot.value)
        if (visibleItems.isEmpty()) return
        val bucket = summaries.getOrPut(title) { mutableListOf() }
        val seen = HashSet<String>(bucket.size + visibleItems.size).apply { addAll(bucket.map { it.id }) }
        for (item in visibleItems) {
            if (seen.add(item.id)) bucket.add(item)
        }
    }

    private fun groupItemsByType(items: List<YTItem>): List<SearchSummary> {
        val grouped =
            items.groupBy { item ->
                when (item) {
                    is EpisodeItem -> {
                        "Episodes"
                    }

                    is PodcastItem -> {
                        "Podcasts"
                    }

                    is AlbumItem -> {
                        "Albums"
                    }

                    is ArtistItem -> {
                        if (item.subscribers != null && item.subscribers.contains("Verified")) "Verified Artists" else "Artists"
                    }

                    is PlaylistItem -> {
                        "Playlists"
                    }

                    is BrowseItem -> {
                        "Browse"
                    }

                    is SongItem -> {
                        when {
                            item.isVideoSong -> "Videos"
                            else -> "Songs"
                        }
                    }
                }
            }
        val sectionOrder =
            listOf(
                "Songs",
                "Videos",
                "Albums",
                "Artists",
                "Verified Artists",
                "Playlists",
                "Podcasts",
                "Episodes",
                "Browse",
            )
        return sectionOrder.mapNotNull { sectionName ->
            grouped[sectionName]?.takeIf { it.isNotEmpty() }?.let { groupItems ->
                SearchSummary(title = sectionName, items = groupItems)
            }
        }
    }

    suspend fun getSearchSuggestions(query: String): SearchSuggestions? =
        try {
            val response =
                innerTube
                    .getSearchSuggestions(YouTubeClient.WEB_REMIX, query, setLogin = false)
                    .bodyLimited<JsonObject>(SMALL_RESPONSE_LIMIT)
            val contents = response["contents"]?.jsonArray

            val queries =
                contents
                    ?.getOrNull(0)
                    ?.jsonObject
                    ?.get("searchSuggestionsSectionRenderer")
                    ?.jsonObject
                    ?.get("contents")
                    ?.jsonArray
                    ?.mapNotNull { content ->
                        content.jsonObject["searchSuggestionRenderer"]
                            ?.jsonObject
                            ?.get("suggestion")
                            ?.jsonObject
                            ?.get("runs")
                            ?.jsonArray
                            ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull ?: "" }
                    }.orEmpty()

            val items =
                contents
                    ?.getOrNull(1)
                    ?.jsonObject
                    ?.get("searchSuggestionsSectionRenderer")
                    ?.jsonObject
                    ?.get("contents")
                    ?.jsonArray
                    ?.mapNotNull { content ->
                        parseItem(content.jsonObject["musicResponsiveListItemRenderer"]?.jsonObject)
                    }.orEmpty()

            SearchSuggestions(queries = queries, recommendedItems = BlockedContent.filterItems(items))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    suspend fun getSearchHistory(): List<YouTubeSearchHistoryEntry>? {
        if (!innerTube.hasSapCookieAuth()) return null
        return try {
            val response =
                innerTube
                    .getSearchSuggestions(YouTubeClient.WEB_REMIX, input = "", setLogin = true)
                    .also { check(it.status.isSuccess()) { "Search history read failed with HTTP ${it.status.value}" } }
                    .bodyLimited<JsonObject>(SMALL_RESPONSE_LIMIT)
            val currentRenderers = response.findAllObjects("historySuggestionRenderer").map { it to true }
            val legacyRenderers = response.findAllObjects("searchSuggestionRenderer").map { it to false }
            (currentRenderers + legacyRenderers)
                .mapNotNull { (renderer, isHistoryRenderer) ->
                    val feedbackToken =
                        renderer["serviceEndpoint"]?.jsonObject.feedbackToken()
                            ?: renderer["defaultServiceEndpoint"]?.jsonObject.feedbackToken()
                            ?: renderer["toggledServiceEndpoint"]?.jsonObject.feedbackToken()
                            ?: renderer
                                .findFirstObject("feedbackEndpoint")
                                ?.get("feedbackToken")
                                ?.jsonPrimitive
                                ?.contentOrNull
                    val iconType =
                        renderer["icon"]
                            ?.jsonObject
                            ?.get("iconType")
                            ?.jsonPrimitive
                            ?.contentOrNull
                    if (!isHistoryRenderer && iconType != "HISTORY" && iconType != "SEARCH_HISTORY" && feedbackToken == null) {
                        return@mapNotNull null
                    }
                    val query =
                        renderer["suggestion"]?.jsonObject.runText()
                            ?: renderer["navigationEndpoint"]
                                ?.jsonObject
                                ?.get("searchEndpoint")
                                ?.jsonObject
                                ?.get("query")
                                ?.jsonPrimitive
                                ?.contentOrNull
                    query
                        ?.trim()
                        ?.takeIf(String::isNotEmpty)
                        ?.let { YouTubeSearchHistoryEntry(it, feedbackToken) }
                }.distinctBy { it.query.lowercase() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    suspend fun removeSearchHistoryItems(feedbackTokens: List<String>) {
        val tokens = feedbackTokens.filter(String::isNotBlank).distinct()
        if (tokens.isEmpty()) return
        val response = innerTube.feedback(YouTubeClient.WEB_REMIX, tokens)
        check(response.status.isSuccess()) { "Search history removal failed with HTTP ${response.status.value}" }
    }

    suspend fun clearSearchHistory(initialFeedbackTokens: List<String>) {
        val session = innerTube.sessionSnapshot()
        if (!innerTube.hasSapCookieAuth(session)) return
        val requestTube = innerTube.createIsolatedSession(true)
        requestTube.replaceSession(
            session.cookie,
            session.visitorData,
            session.dataSyncId,
            session.authUser,
            session.useLoginForBrowse,
            session.delegatedSessionId,
        )

        suspend fun ensureSession() {
            currentCoroutineContext().ensureActive()
            val current = innerTube.sessionSnapshot()
            if (current != session && !current.isDelegationInstallationOf(session) && !current.isVisitorPublicationOf(session)) {
                throw CancellationException("InnerTube session changed")
            }
        }
        try {
            val requestOperations = YouTubeSearchOperations(requestTube)
            var tokens = initialFeedbackTokens.filter(String::isNotBlank).distinct()
            val removedTokens = mutableSetOf<String>()
            var staleReads = 0
            repeat(MAX_SEARCH_HISTORY_CLEAR_PAGES) {
                ensureSession()
                if (tokens.isEmpty()) {
                    tokens =
                        checkNotNull(requestOperations.getSearchHistory().also { ensureSession() }) { "Could not load search history" }
                            .mapNotNull(YouTubeSearchHistoryEntry::feedbackToken)
                    if (tokens.isEmpty()) return
                }
                val pending = tokens.filterNot(removedTokens::contains)
                if (pending.isEmpty()) {
                    if (++staleReads >= MAX_STALE_SEARCH_HISTORY_READS) error("Search history removal made no progress")
                } else {
                    ensureSession()
                    requestOperations.removeSearchHistoryItems(pending)
                    ensureSession()
                    removedTokens += pending
                    staleReads = 0
                }
                tokens = emptyList()
                delay(200.milliseconds)
            }
            error("Search history exceeds the clear limit")
        } finally {
            requestTube.close()
        }
    }

    suspend fun searchFiltered(
        query: String,
        filter: SearchFilter,
        continuation: String?,
        recordSearchHistory: Boolean,
        throwOnFailure: Boolean = false,
    ): SearchResultPage? =
        withContext(responseDecodeDispatcher) {
            searchFilteredOnCaller(query, filter, continuation, recordSearchHistory, throwOnFailure)
        }

    private suspend fun searchFilteredOnCaller(
        query: String,
        filter: SearchFilter,
        continuation: String?,
        recordSearchHistory: Boolean,
        throwOnFailure: Boolean = false,
    ): SearchResultPage? =
        try {
            val response =
                if (continuation != null) {
                    innerTube
                        .search(
                            YouTubeClient.WEB_REMIX,
                            continuation = continuation,
                            setLogin = recordSearchHistory,
                        ).also { check(it.status.isSuccess()) { "Search failed with HTTP ${it.status.value}" } }
                        .bodyLimited<JsonObject>(FEED_RESPONSE_LIMIT)
                } else {
                    innerTube
                        .search(
                            YouTubeClient.WEB_REMIX,
                            query = query,
                            params = filter.value,
                            setLogin = recordSearchHistory,
                        ).also { check(it.status.isSuccess()) { "Search failed with HTTP ${it.status.value}" } }
                        .bodyLimited<JsonObject>(FEED_RESPONSE_LIMIT)
                }

            val items = mutableListOf<YTItem>()

            val continuationShelf = response.searchContinuationShelf()
            continuationShelf?.items?.forEach { item ->
                parseItem(item)?.let(items::add)
            }

            val contents =
                response["contents"]
                    ?.jsonObject
                    ?.get("tabbedSearchResultsRenderer")
                    ?.jsonObject
                    ?.get("tabs")
                    ?.jsonArray
                    ?.getOrNull(0)
                    ?.jsonObject
                    ?.get("tabRenderer")
                    ?.jsonObject
                    ?.get("content")
                    ?.jsonObject
                    ?.get("sectionListRenderer")
                    ?.jsonObject
                    ?.get("contents")
                    ?.jsonArray
                    ?: response["contents"]
                        ?.jsonObject
                        ?.get("sectionListRenderer")
                        ?.jsonObject
                        ?.get("contents")
                        ?.jsonArray

            val shelves =
                contents
                    ?.flatMap { section ->
                        val sectionObj = section.jsonObject
                        buildList {
                            sectionObj["musicShelfRenderer"]?.jsonObject?.let(::add)
                            sectionObj["musicPlaylistShelfRenderer"]?.jsonObject?.let(::add)
                            sectionObj["musicCarouselShelfRenderer"]?.jsonObject?.let(::add)
                            sectionObj["itemSectionRenderer"]
                                ?.jsonObject
                                ?.get("contents")
                                ?.jsonArray
                                ?.forEach { nested ->
                                    val nestedObj = nested.jsonObject
                                    nestedObj["musicShelfRenderer"]?.jsonObject?.let(::add)
                                    nestedObj["musicPlaylistShelfRenderer"]?.jsonObject?.let(::add)
                                    nestedObj["musicCarouselShelfRenderer"]?.jsonObject?.let(::add)
                                }
                        }
                    }?.distinct()
                    .orEmpty()

            shelves.forEach { shelf ->
                shelf["contents"]?.jsonArray?.forEach { item ->
                    parseItem(item.jsonObject)?.let { items.add(it) }
                }
            }

            if (shelves.isEmpty()) {
                contents?.forEach { section ->
                    val sectionObj = section.jsonObject
                    sectionObj["itemSectionRenderer"]
                        ?.jsonObject
                        ?.get("contents")
                        ?.jsonArray
                        ?.forEach { item ->
                            parseItem(item.jsonObject)?.let(items::add)
                        }
                }
            }

            // Profiles and Podcasts can nest result renderers under extra itemSection or carousel wrappers.
            if (items.isEmpty() || filter in setOf(SearchFilter.PODCAST, SearchFilter.EPISODE, SearchFilter.PROFILE)) {
                fun collectNested(element: JsonElement) {
                    when (element) {
                        is JsonObject -> {
                            if (element.keys.any { it.endsWith("Renderer") }) {
                                parseItem(element)?.let(items::add)
                            }
                            element.values.forEach(::collectNested)
                        }

                        is JsonArray -> {
                            element.forEach(::collectNested)
                        }

                        else -> {}
                    }
                }
                collectNested(response)
            }

            val nextContinuation =
                continuationShelf?.continuation
                    ?: shelves
                        .lastOrNull()
                        ?.get("continuations")
                        ?.jsonArray
                        ?.getOrNull(0)
                        ?.jsonObject
                        ?.get("nextContinuationData")
                        ?.jsonObject
                        ?.get("continuation")
                        ?.jsonPrimitive
                        ?.contentOrNull
                    ?: response["continuationContents"]
                        ?.jsonObject
                        ?.get("musicShelfContinuation")
                        ?.jsonObject
                        ?.get("continuations")
                        ?.jsonArray
                        ?.getOrNull(0)
                        ?.jsonObject
                        ?.get("nextContinuationData")
                        ?.jsonObject
                        ?.get("continuation")
                        ?.jsonPrimitive
                        ?.contentOrNull

            SearchResultPage(
                BlockedContent.filterItems(items.distinctBy { it.id }.filterEpisodeSearchResults(filter)),
                nextContinuation,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (error: Exception) {
            if (throwOnFailure) throw error
            SearchResultPage(
                emptyList(),
                onlineSearchFailed = true,
                onlineSearchError = error.toYouTubeRequestError(),
            )
        }
}

internal object YouTubeSearchParser {
    internal fun parseCardShelfItem(cardShelf: JsonObject): YTItem? =
        parseItem(
            buildJsonObject {
                cardShelf["title"]?.jsonObject?.let { put("title", it) }
                val nav =
                    cardShelf["onTap"]?.jsonObject
                        ?: cardShelf["title"]
                            ?.jsonObject
                            ?.get("runs")
                            ?.jsonArray
                            ?.getOrNull(0)
                            ?.jsonObject
                            ?.get("navigationEndpoint")
                            ?.jsonObject
                if (nav != null) put("navigationEndpoint", nav)
                cardShelf["thumbnail"]?.jsonObject?.let { put("thumbnail", it) }
                cardShelf["subtitle"]?.jsonObject?.let {
                    put("subtitle", if (nav?.findFirstObject("watchEndpoint") != null) it.withoutCardTypeLabel() else it)
                }
                cardShelf["badges"]?.let { put("badges", it) }
                cardShelf["subtitleBadges"]?.let { put("subtitleBadges", it) }
            },
        )

    private fun JsonObject.withoutCardTypeLabel(): JsonObject {
        val runs = get("runs")?.jsonArray ?: return this
        val separator =
            runs.indexOfFirst {
                it.jsonObject["text"]
                    ?.jsonPrimitive
                    ?.contentOrNull
                    ?.contains('•') == true
            }
        val typeRuns = if (separator < 0) runs else runs.take(separator + 1)
        if (typeRuns.any { it.jsonObject["navigationEndpoint"] != null }) return this
        if (separator < 0) return JsonObject(this + ("runs" to JsonArray(emptyList())))
        // Card subtitles start with a localized row type before the first bullet.
        val boundary = runs[separator].jsonObject
        val remainingText =
            boundary["text"]
                ?.jsonPrimitive
                ?.contentOrNull
                .orEmpty()
                .substringAfter('•')
                .trimStart()
        val metadataRuns =
            buildList {
                if (remainingText.isNotBlank()) add(JsonObject(boundary + ("text" to JsonPrimitive(remainingText))))
                addAll(runs.drop(separator + 1))
            }
        return JsonObject(this + ("runs" to JsonArray(metadataRuns)))
    }

    internal fun parseSearchResponse(response: JsonObject): List<YTItem> {
        val items = mutableListOf<YTItem>()
        val contents =
            response["contents"]
                ?.jsonObject
                ?.get("tabbedSearchResultsRenderer")
                ?.jsonObject
                ?.get("tabs")
                ?.jsonArray
                ?.getOrNull(0)
                ?.jsonObject
                ?.get("tabRenderer")
                ?.jsonObject
                ?.get("content")
                ?.jsonObject
                ?.get("sectionListRenderer")
                ?.jsonObject
                ?.get("contents")
                ?.jsonArray
                ?: response["contents"]
                    ?.jsonObject
                    ?.get("sectionListRenderer")
                    ?.jsonObject
                    ?.get("contents")
                    ?.jsonArray

        contents?.forEach { section ->
            val sectionObj = section.jsonObject

            val cardShelf = sectionObj["musicCardShelfRenderer"]?.jsonObject
            if (cardShelf != null) {
                val cardItem = parseCardShelfItem(cardShelf)
                if (cardItem != null) items.add(cardItem)

                cardShelf["contents"]?.jsonArray?.forEach { item ->
                    val ytItem = parseItem(item.jsonObject)
                    if (ytItem != null) items.add(ytItem)
                }
                return@forEach
            }

            val shelf = sectionObj["musicShelfRenderer"]?.jsonObject
            if (shelf != null) {
                shelf["contents"]?.jsonArray?.forEach { item ->
                    val ytItem = parseItem(item.jsonObject)
                    if (ytItem != null) items.add(ytItem)
                }
            } else {
                val itemSection = sectionObj["itemSectionRenderer"]?.jsonObject
                itemSection?.get("contents")?.jsonArray?.forEach { item ->
                    val itemObj = item.jsonObject
                    val ytItem =
                        parseItem(
                            itemObj["musicResponsiveListItemRenderer"]?.jsonObject
                                ?: itemObj["musicTwoRowItemRenderer"]?.jsonObject
                                ?: itemObj["musicNavigationButtonRenderer"]?.jsonObject
                                ?: itemObj,
                        )
                    if (ytItem != null) items.add(ytItem)
                }
            }
        }
        return items
    }
}
