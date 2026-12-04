package com.metrolist.shared.settings

import com.metrolist.shared.constants.DelegatedSessionDataSyncIdKey
import com.metrolist.shared.constants.DelegatedSessionIdKey
import com.metrolist.shared.constants.DiscordPendingAuthSessionKey
import com.metrolist.shared.constants.LyricsOpenRouterOAuthKey
import com.metrolist.shared.constants.LyricsOpenRouterOAuthSessionKey
import com.metrolist.shared.db.entities.ArtistEntity
import com.metrolist.shared.model.AlbumItem
import com.metrolist.shared.model.ArtistItem
import com.metrolist.shared.model.ArtistTiny
import com.metrolist.shared.model.CollectionSort
import com.metrolist.shared.model.EpisodeItem
import com.metrolist.shared.model.HomeSection
import com.metrolist.shared.model.PlaylistItem
import com.metrolist.shared.model.PlaylistSongSort
import com.metrolist.shared.model.PodcastItem
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.SortDirection
import com.metrolist.shared.model.YTItem
import com.metrolist.shared.model.isPodcast
import com.metrolist.shared.state.GlobalYouTube
import com.metrolist.shared.utils.Logger
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlin.time.Clock
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.decodeFromJsonElement

object AiSlopBlocklist {
    const val CONTRIBUTION_URL = "https://github.com/Override92/AiSList"
    private const val SOURCE_URL = "https://raw.githubusercontent.com/Override92/AiSList/main/AiSList/aislist_blocklist.txt"
    private const val TAG = "AiSlopBlocklist"

    // The upstream list passed 1 MB in November 2026. The limit leaves room for growth and still bounds memory.
    internal const val MAX_RESPONSE_CHARACTERS = 8 * 1024 * 1024
    private const val REFRESH_INTERVAL_MS = 24L * 60L * 60L * 1_000L

    private val channelIdPattern = Regex("UC[A-Za-z0-9_-]{20,24}")

    private var entries: Set<String> = parse(Settings.shared.aiSlopBlocklistCache)

    suspend fun refresh(force: Boolean = false) {
        if (!Settings.shared.blockAiSlopArtists) return
        val now = Clock.System.now().toEpochMilliseconds()
        if (!force && entries.isNotEmpty() && now - Settings.shared.aiSlopBlocklistUpdatedAt < REFRESH_INTERVAL_MS) return
        try {
            val response = GlobalYouTube.client.get(SOURCE_URL)
            check(response.status.isSuccess()) { "AI blocklist request failed (${response.status.value})" }
            checkDeclaredSize(response.headers[HttpHeaders.ContentLength]?.toLongOrNull())
            val body = response.bodyAsText()
            val parsed = parseDownloaded(body)
            Settings.shared.aiSlopBlocklistCache = body
            Settings.shared.aiSlopBlocklistUpdatedAt = now
            entries = parsed
            BlockedContent.notifyChanged()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "AI blocklist refresh failed; keeping ${entries.size} cached entries", e)
        }
    }

    internal fun checkDeclaredSize(declaredSize: Long?) {
        check(declaredSize == null || declaredSize <= MAX_RESPONSE_CHARACTERS) {
            "AI blocklist declared size $declaredSize exceeds $MAX_RESPONSE_CHARACTERS"
        }
    }

    internal fun parseDownloaded(body: String): Set<String> {
        check(body.length <= MAX_RESPONSE_CHARACTERS) {
            "AI blocklist size ${body.length} exceeds $MAX_RESPONSE_CHARACTERS"
        }
        return parse(body).also { check(it.isNotEmpty()) { "AI blocklist contains no entries" } }
    }

    fun matches(item: YTItem): Boolean {
        if (!Settings.shared.blockAiSlopArtists || entries.isEmpty()) return false
        return when (item) {
            is SongItem -> item.artists.any { matches(it.id, it.name) }
            is AlbumItem -> item.artists.any { matches(it.id, it.name) }
            is ArtistItem -> matches(item.id, item.title)
            is EpisodeItem -> matches(item.author?.id, item.author?.name)
            is PlaylistItem -> matches(null, item.author)
            else -> false
        }
    }

    internal fun snapshot(): AiSlopBlockSnapshot =
        AiSlopBlockSnapshot(
            enabled = Settings.shared.blockAiSlopArtists,
            entries = entries,
        )

    private fun matches(
        channelId: String?,
        name: String?,
    ): Boolean = channelId?.lowercase() in entries || name?.trim()?.lowercase()?.let { "@$it" } in entries

    internal fun parse(text: String): Set<String> =
        text
            .lineSequence()
            .map(String::trim)
            .filter { it.startsWith("@") || it.matches(channelIdPattern) }
            .map(String::lowercase)
            .toSet()
}

internal data class AiSlopBlockSnapshot(
    private val enabled: Boolean,
    private val entries: Set<String>,
) {
    fun matches(song: SongItem): Boolean =
        enabled &&
            entries.isNotEmpty() &&
            song.artists.any { artist ->
                artist.id?.lowercase() in entries ||
                    artist.name
                        .trim()
                        .lowercase()
                        .let { "@$it" } in entries
            }
}

const val HINGLISH_LANGUAGE_TAG = "hi-Latn"

fun canonicalAppLanguageTag(tag: String): String = if (tag.equals("hin", ignoreCase = true)) HINGLISH_LANGUAGE_TAG else tag

object ArtistNameAliases {
    const val BACKUP_FILENAME = "artist_name_aliases.json"
    const val LEGACY_PREFERENCES_NAME = "artist_name_aliases"

    val aliases: Map<String, String> get() = Settings.shared.artistNameAliases

    fun deserialize(serialized: String): Map<String, String> = Json.decodeFromString(serialized)

    fun fromLegacyPreferences(values: Map<String, *>): Map<String, String> =
        values.mapNotNull { (key, value) -> (value as? String)?.let { key to it } }.toMap()

    fun resolve(
        artistId: String?,
        fallback: String,
    ): String = resolve(aliases, artistId, fallback)

    fun resolve(
        aliases: Map<String, String>,
        artistId: String?,
        fallback: String,
    ): String {
        var resolvedName = artistId?.let(aliases::get) ?: aliases[nameKey(fallback)] ?: fallback
        var nextName = aliases[nameKey(resolvedName)] ?: return resolvedName
        val visitedNames = mutableSetOf(resolvedName)
        while (visitedNames.add(nextName)) {
            resolvedName = nextName
            nextName = aliases[nameKey(resolvedName)] ?: return resolvedName
        }
        return resolvedName
    }

    fun renamed(
        aliases: Map<String, String>,
        artistId: String,
        channelId: String?,
        originalName: String,
        name: String,
    ): Map<String, String> {
        val keys =
            buildSet {
                add(artistId)
                channelId?.let(::add)
                add(nameKey(originalName))
                aliases.filterValues { it == originalName }.keys.forEach(::add)
            }
        return aliases + keys.associateWith { name }
    }

    fun cleared(
        aliases: Map<String, String>,
        artistId: String,
        channelId: String?,
        originalName: String,
    ): Map<String, String> {
        val keys = mutableSetOf(artistId, nameKey(originalName))
        channelId?.let(keys::add)
        val names = mutableSetOf(originalName)
        do {
            val previousSize = keys.size + names.size
            aliases.forEach { (key, value) ->
                if (key in keys || (key.startsWith("name:") && key.removePrefix("name:") in names) || value in names) {
                    keys.add(key)
                    names.add(value)
                    if (key.startsWith("name:")) names.add(key.removePrefix("name:"))
                }
            }
        } while (keys.size + names.size != previousSize)
        return aliases - keys
    }

    fun set(
        artistId: String,
        channelId: String?,
        originalName: String,
        name: String,
    ) {
        restore(renamed(aliases, artistId, channelId, originalName, name))
    }

    fun clear(
        artistId: String,
        channelId: String?,
        originalName: String,
    ) {
        restore(cleared(aliases, artistId, channelId, originalName))
    }

    fun restore(aliases: Map<String, String>) {
        Settings.shared.artistNameAliasesJson = Json.encodeToString(aliases)
    }

    private fun nameKey(name: String) = "name:$name"
}

val ArtistTiny.displayName: String get() = ArtistNameAliases.resolve(id, name)
val ArtistEntity.displayName: String get() = ArtistNameAliases.resolve(id, name)
val YTItem.displayTitle: String get() = if (this is ArtistItem) ArtistNameAliases.resolve(id, title) else title

/** Which color of the app's Material theme a car-light zone follows. */
enum class CarLightRole {
    OFF,
    PRIMARY,
    SECONDARY,
    TERTIARY,
}

enum class ContentUndoPage {
    HIDDEN_LIBRARY_ITEMS,
    HIDDEN_HOME_ITEMS,
    BLOCKED_ARTISTS,
    BLOCKED_SONGS,
    BLOCKED_USERS,
}

object ContentUndoHints {
    private val lock = SynchronizedObject()
    private val _pending = MutableStateFlow<List<ContentUndoPage>>(emptyList())
    val pending = _pending.asStateFlow()

    fun request(page: ContentUndoPage) {
        synchronized(lock) {
            val settings = Settings.shared
            val shown =
                when (page) {
                    ContentUndoPage.HIDDEN_LIBRARY_ITEMS -> settings.hiddenLibraryUndoHintShown
                    ContentUndoPage.HIDDEN_HOME_ITEMS -> settings.hiddenHomeUndoHintShown
                    ContentUndoPage.BLOCKED_ARTISTS -> settings.blockedArtistsUndoHintShown
                    ContentUndoPage.BLOCKED_SONGS -> settings.blockedSongsUndoHintShown
                    ContentUndoPage.BLOCKED_USERS -> settings.blockedUsersUndoHintShown
                }
            if (!shown && page !in _pending.value) _pending.value += page
        }
    }

    fun markShown(page: ContentUndoPage) {
        synchronized(lock) {
            val settings = Settings.shared
            when (page) {
                ContentUndoPage.HIDDEN_LIBRARY_ITEMS -> settings.hiddenLibraryUndoHintShown = true
                ContentUndoPage.HIDDEN_HOME_ITEMS -> settings.hiddenHomeUndoHintShown = true
                ContentUndoPage.BLOCKED_ARTISTS -> settings.blockedArtistsUndoHintShown = true
                ContentUndoPage.BLOCKED_SONGS -> settings.blockedSongsUndoHintShown = true
                ContentUndoPage.BLOCKED_USERS -> settings.blockedUsersUndoHintShown = true
            }
            _pending.value -= page
        }
    }
}

enum class ExpressiveMiniPlayerButton {
    PREVIOUS,
    PLAY_PAUSE,
    NEXT,
    PLAYLIST,
    SUBSCRIBE,
    LIKE,
}

val Settings.expressiveMiniPlayerButtons: List<ExpressiveMiniPlayerButton>
    get() =
        buildList {
            if (showExpressiveMiniPlayerPreviousButton) add(ExpressiveMiniPlayerButton.PREVIOUS)
            if (showExpressiveMiniPlayerPlayPauseButton) add(ExpressiveMiniPlayerButton.PLAY_PAUSE)
            if (showExpressiveMiniPlayerNextButton) add(ExpressiveMiniPlayerButton.NEXT)
            if (showExpressiveMiniPlayerPlaylistButton) add(ExpressiveMiniPlayerButton.PLAYLIST)
            if (showExpressiveMiniPlayerSubscribeButton) add(ExpressiveMiniPlayerButton.SUBSCRIBE)
            if (showExpressiveMiniPlayerLikeButton) add(ExpressiveMiniPlayerButton.LIKE)
        }

object HiddenHomeItems {
    private val store =
        HiddenLibraryItemStore(
            read = { Settings.shared.hiddenHomeItemsJson },
            write = { Settings.shared.hiddenHomeItemsJson = it },
        )
    private val _hidden = MutableSharedFlow<HiddenLibraryItem>(extraBufferCapacity = 1)
    val hidden = _hidden.asSharedFlow()

    fun all(): List<HiddenLibraryItem> = store.all()

    fun hide(item: YTItem) {
        require(item is ArtistItem || item is PodcastItem)
        val hiddenItem = HiddenLibraryItem.from(item)
        store.hide(hiddenItem)
        _hidden.tryEmit(hiddenItem)
        ContentUndoHints.request(ContentUndoPage.HIDDEN_HOME_ITEMS)
    }

    fun restore(key: HiddenLibraryItemKey) {
        store.restore(key)
    }
}

class HomeContentFilter(
    items: List<HiddenLibraryItem>,
) {
    private val artists = items.filter { it.type == HiddenLibraryItemType.ARTIST }
    private val artistIds = artists.mapTo(mutableSetOf()) { it.id }
    private val artistNames = artists.mapTo(mutableSetOf()) { it.title.trim().lowercase() }
    private val podcastIds =
        items.filter { it.type == HiddenLibraryItemType.PODCAST }.mapTo(mutableSetOf()) { it.id.removePrefix("VL") }

    private fun hidesArtist(artist: ArtistTiny?): Boolean =
        artist != null &&
            if (artist.id.isNullOrBlank()) {
                artist.name.isNotBlank() && artist.name.trim().lowercase() in artistNames
            } else {
                artist.id in artistIds
            }

    private fun hidesPodcast(id: String?): Boolean = id != null && id.removePrefix("VL") in podcastIds

    fun hides(item: YTItem): Boolean =
        when (item) {
            is ArtistItem -> {
                item.id in artistIds || item.channelId in artistIds
            }

            is PodcastItem -> {
                hidesPodcast(item.id) || item.channelId in artistIds || hidesArtist(item.author?.let { ArtistTiny(item.channelId, it) })
            }

            is SongItem -> {
                hidesArtist((item.canonicalArtists?.takeIf { it.isNotEmpty() } ?: item.artists).firstOrNull()) ||
                    hidesPodcast(item.podcastId) ||
                    (item.isPodcast && (hidesPodcast(item.album?.id) || hidesPodcast(item.artists.firstOrNull()?.id)))
            }

            is AlbumItem -> {
                hidesArtist(item.artists.firstOrNull())
            }

            is EpisodeItem -> {
                hidesPodcast(item.podcastId) || hidesPodcast(item.author?.id) || hidesArtist(item.author)
            }

            else -> {
                false
            }
        }

    fun <T : YTItem> filterItems(items: List<T>): List<T> = items.filterNot(::hides)

    fun filterSections(sections: List<HomeSection>): List<HomeSection> =
        sections.mapNotNull { section ->
            if (section.browseId in artistIds || section.headerBrowseId in artistIds ||
                hidesPodcast(section.browseId) || hidesPodcast(section.headerBrowseId)
            ) {
                return@mapNotNull null
            }
            val items = filterItems(section.items)
            if (items.isEmpty() && section.continuation == null) null else section.copy(items = items)
        }
}

internal val LibraryGridColumnsRange = 2..5

internal class LibraryGridPinch(
    initialColumns: Int,
) {
    var columns = initialColumns.coerceIn(LibraryGridColumnsRange)
        private set

    private var zoom = 1f

    fun zoomBy(factor: Float): Int {
        if (!factor.isFinite() || factor <= 0f) return columns
        zoom *= factor
        while (zoom >= 1.25f) {
            if (columns == LibraryGridColumnsRange.first) {
                zoom = 1f
                break
            }
            columns--
            zoom /= 1.25f
        }
        while (zoom <= 0.8f) {
            if (columns == LibraryGridColumnsRange.last) {
                zoom = 1f
                break
            }
            columns++
            zoom /= 0.8f
        }
        return columns
    }
}

@Serializable
data class LibrarySorting(
    val sort: LibraryContentSort,
    val direction: SortDirection,
)

internal val LyricsTextSizeRange = 10f..40f

internal fun zoomedLyricsTextSize(
    size: Float,
    zoom: Float,
): Float = if (zoom.isFinite() && zoom > 0f) (size * zoom).coerceIn(LyricsTextSizeRange) else size

enum class PlayerBottomButton(
    internal val id: String,
    // Queue and Lyrics have no other labelled entry point in the player. Cast and Video
    // visibility follows their own player settings.
    internal val hideable: Boolean = true,
) {
    QUEUE("queue", hideable = false),
    SLEEP_TIMER("sleepTimer"),
    SHUFFLE("shuffle"),
    LYRICS("lyrics", hideable = false),
    REPEAT("repeat"),
    CAST("cast", hideable = false),
    VIDEO("video", hideable = false),
}

data class PlayerBottomButtons(
    val order: List<PlayerBottomButton>,
    val hidden: Set<PlayerBottomButton>,
) {
    val visibleOrder: List<PlayerBottomButton> = order.filterNot(hidden::contains)

    internal fun encode(): String =
        order.joinToString(",") { button ->
            if (button in hidden) "-${button.id}" else button.id
        }

    companion object {
        val Default = PlayerBottomButtons(PlayerBottomButton.entries, emptySet())

        internal fun decode(value: String): PlayerBottomButtons {
            val buttons = PlayerBottomButton.entries.associateBy(PlayerBottomButton::id)
            val order = mutableListOf<PlayerBottomButton>()
            val hidden = mutableSetOf<PlayerBottomButton>()
            for (entry in value.split(',')) {
                val button = buttons[entry.removePrefix("-")] ?: continue
                if (button in order) continue
                order.add(button)
                if (entry.startsWith('-') && button.hideable) hidden.add(button)
            }
            return PlayerBottomButtons((order + Default.order).distinct(), hidden)
        }
    }
}

@Serializable
data class SavedPlaylistSongSorting(
    val sort: PlaylistSongSort,
    val direction: SortDirection,
)

@Serializable
data class SavedPlaylistCollectionSorting(
    val sort: CollectionSort,
    val direction: SortDirection,
)

internal val secureSettingsKeys =
    setOf(
        DiscordPendingAuthSessionKey,
        "innerTubeCookie",
        "visitorData",
        "dataSyncId",
        DelegatedSessionIdKey,
        DelegatedSessionDataSyncIdKey,
        "innerTubeAuthUser",
        "lastFmSession",
        "listenBrainzToken",
        "lyricsAiApiKey",
        "lyricsAiApiKeys",
        LyricsOpenRouterOAuthKey,
        LyricsOpenRouterOAuthSessionKey,
        "lyricsDeepLApiKey",
        "accountName",
        "accountEmail",
        "accountChannelHandle",
        "accountThumbnail",
        "discordAccessToken",
        "discordRefreshToken",
        "listenTogetherDesktopSession",
        "listenTogetherServerUrl",
        "listenTogetherCustomServers",
        "listenTogetherServerMetadata",
        "deviceConnectPairedDevices",
        "listenTogetherPairedRoomCode",
        "spotifySession",
    )

@Serializable
data class TempoPitchPreset(
    val id: String,
    val name: String,
    val speed: Float,
    val pitch: Float,
) {
    internal val isValid: Boolean
        get() = id.isNotBlank() && name.isNotBlank() && speed in 0.5f..2f && pitch in 0.5f..2f

    fun canApply(
        speedEnabled: Boolean,
        varispeed: Boolean,
        pitchEnabled: Boolean = true,
    ): Boolean = isValid && speedEnabled && (!varispeed || speed == pitch) && (pitchEnabled || pitch == 1f)

    fun apply(
        speedEnabled: Boolean,
        varispeed: Boolean,
        onSpeedChange: (Float) -> Unit,
        onPitchChange: ((Float) -> Unit)?,
    ) {
        if (!canApply(speedEnabled, varispeed, onPitchChange != null)) return
        onSpeedChange(speed)
        onPitchChange?.invoke(pitch)
    }

    companion object {
        internal fun decode(value: String): List<TempoPitchPreset> {
            val entries = runCatching { Json.parseToJsonElement(value) as? JsonArray }.getOrNull() ?: return emptyList()
            return entries
                .mapNotNull { entry ->
                    runCatching { Json.decodeFromJsonElement<TempoPitchPreset>(entry) }.getOrNull()?.takeIf { it.isValid }
                }.distinctBy { it.id }
        }
    }
}
