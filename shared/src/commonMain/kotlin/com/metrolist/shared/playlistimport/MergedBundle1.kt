package com.metrolist.shared.playlistimport

import com.metrolist.shared.api.lyrics.parseXml
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.album
import com.metrolist.shared.generated.resources.import_default_imported_playlist_title
import com.metrolist.shared.generated.resources.import_error_album_tracks_unavailable
import com.metrolist.shared.generated.resources.import_error_empty_input
import com.metrolist.shared.generated.resources.import_error_empty_playlist
import com.metrolist.shared.generated.resources.import_error_file_read_failed
import com.metrolist.shared.generated.resources.import_error_generic
import com.metrolist.shared.generated.resources.import_error_incomplete_source
import com.metrolist.shared.generated.resources.import_error_local_files_require_local_playlist
import com.metrolist.shared.generated.resources.import_error_no_library_matches
import com.metrolist.shared.generated.resources.import_error_no_tracks_recognized
import com.metrolist.shared.generated.resources.import_error_no_tracks_to_import
import com.metrolist.shared.generated.resources.import_error_playlist_tracks_unavailable
import com.metrolist.shared.generated.resources.import_error_resolution_failed
import com.metrolist.shared.generated.resources.import_error_track_limit
import com.metrolist.shared.generated.resources.import_error_unsupported_link
import com.metrolist.shared.generated.resources.import_error_unsupported_playlist_entries
import com.metrolist.shared.generated.resources.import_error_youtube_dedicated_flow
import com.metrolist.shared.generated.resources.import_provider_amazon
import com.metrolist.shared.generated.resources.import_provider_tidal
import com.metrolist.shared.generated.resources.import_source_text_file
import com.metrolist.shared.generated.resources.playlist
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.network.ExpectedHttpFailureStatusCodes
import com.metrolist.shared.network.bodyAsTextLimited
import com.metrolist.shared.network.createHttpClient
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.state.GlobalYouTube
import com.metrolist.shared.utils.systemCountryCode
import com.metrolist.shared.youtube.playback.PlaybackEventKind
import com.metrolist.shared.youtube.playback.PlaybackEventLog
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import meow.nyx.spotlib.PlaylistMeta
import org.jetbrains.compose.resources.getString

object AmazonMusicPlaylistImporter {
    private const val UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
    val marketplaceHosts =
        setOf(
            "music.amazon.com",
            "music.amazon.co.uk",
            "music.amazon.de",
            "music.amazon.fr",
            "music.amazon.it",
            "music.amazon.es",
            "music.amazon.co.jp",
            "music.amazon.ca",
            "music.amazon.com.au",
            "music.amazon.com.br",
            "music.amazon.com.mx",
            "music.amazon.ie",
            "music.amazon.in",
            "music.amazon.nl",
            "music.amazon.se",
            "music.amazon.pl",
            "music.amazon.com.tr",
            "music.amazon.ae",
            "music.amazon.sa",
            "music.amazon.sg",
            "music.amazon.co.za",
            "music.amazon.com.be",
            "music.amazon.com.eg",
        )

    private val defaultHttpClient: HttpClient by lazy { createHttpClient() }
    internal var clientProvider: () -> HttpClient = { defaultHttpClient }
    private val httpClient: HttpClient get() = clientProvider()
    private val json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

    internal fun resetClientForTests(client: HttpClient? = null) {
        clientProvider =
            if (client != null) {
                { client }
            } else {
                { defaultHttpClient }
            }
    }

    fun canHandle(url: String): Boolean {
        val lower = url.lowercase().trim()
        return lower.contains("music.amazon.") || lower.matches(Regex("b0[a-z0-9]{8}"))
    }

    suspend fun loadPlaylist(
        urlOrId: String,
        fallbackTitles: PlaylistImportFallbackTitles? = null,
        onProgress: (loaded: Int, total: Int?) -> Unit = { _, _ -> },
    ): Result<ImportedPlaylistData> {
        return try {
            val parsed = parseUrl(urlOrId) ?: return Result.failure(IllegalArgumentException("Invalid Amazon Music URL"))

            when (parsed.type) {
                Type.PLAYLIST -> loadPlaylistTracks(parsed.url, fallbackTitles, onProgress)
                Type.ALBUM -> loadAlbumTracks(parsed.url, fallbackTitles, onProgress)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private enum class Type { PLAYLIST, ALBUM }

    private data class ParsedUrl(
        val type: Type,
        val url: String,
    )

    private fun parseUrl(input: String): ParsedUrl? {
        val trimmed = input.trim()
        if (trimmed.matches(Regex("""B0[A-Z0-9]{8}"""))) {
            return ParsedUrl(Type.ALBUM, "https://music.amazon.com/albums/$trimmed")
        }
        val absolute = if (trimmed.startsWith("music.amazon.", ignoreCase = true)) "https://$trimmed" else trimmed
        val url = runCatching { Url(absolute) }.getOrNull() ?: return null

        val host = url.host.lowercase()
        if (url.protocol.name != "https" || url.port != 443 || host !in marketplaceHosts) return null
        if (!url.user.isNullOrEmpty() || !url.password.isNullOrEmpty() || url.fragment.isNotEmpty()) return null

        val route =
            Regex("""/(user-playlists|userplaylists|playlists|albums)/([A-Z0-9]{10,}|[a-f0-9-]+)/?""", RegexOption.IGNORE_CASE)
                .matchEntire(url.encodedPath) ?: return null
        val routeName = route.groups[1]?.value ?: return null
        val id = route.groups[2]?.value ?: return null
        val type = if (routeName.equals("albums", ignoreCase = true)) Type.ALBUM else Type.PLAYLIST
        if (type == Type.ALBUM && !id.matches(Regex("""[A-Z0-9]{10,}""", RegexOption.IGNORE_CASE))) return null

        return ParsedUrl(type, "https://$host${url.encodedPath}")
    }

    private suspend fun loadPlaylistTracks(
        playlistUrl: String,
        fallbackTitles: PlaylistImportFallbackTitles?,
        onProgress: (loaded: Int, total: Int?) -> Unit,
    ): Result<ImportedPlaylistData> {
        val response =
            withImportRequestTimeout {
                httpClient.get(playlistUrl) {
                    header("User-Agent", UA)
                }
            }
        val html = response.bodyAsTextLimited(MAX_RESPONSE_BYTES)
        if (!response.status.isSuccess() || html.isNullOrBlank()) {
            return Result.failure(IllegalStateException("Amazon Music playlist not found (HTTP ${response.status.value})"))
        }

        val tracks = mutableListOf<PlaylistImportManager.CsvTrack>()

        val jsonLdMatch =
            Regex("""<script type="application/ld\+json">(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
                .find(html)
        if (jsonLdMatch != null) {
            val root = json.parseToJsonElement(jsonLdMatch.groupValues[1]).jsonObject
            val trackList =
                root["trackList"]
                    ?.jsonArray
                    ?: root["tracks"]
                        ?.jsonArray
                    ?: root["itemListElement"]
                        ?.jsonArray
                    ?: JsonArray(emptyList())

            val title = root["name"]?.jsonPrimitive?.content ?: fallbackTitles?.playlist ?: getString(Res.string.playlist)
            val coverUrl =
                root["image"]?.let { image ->
                    when (image) {
                        is JsonArray -> image.firstOrNull()?.jsonPrimitive?.contentOrNull
                        is JsonObject -> image["url"]?.jsonPrimitive?.contentOrNull
                        else -> image.jsonPrimitive.contentOrNull
                    }
                }

            for (item in trackList) {
                val obj = item.jsonObject
                val trackTitle = obj["name"]?.jsonPrimitive?.content?.trim() ?: continue
                val artistName =
                    obj["byArtist"]
                        ?.jsonObject
                        ?.get("name")
                        ?.jsonPrimitive
                        ?.content
                        ?.trim()
                        ?: obj["artist"]
                            ?.jsonPrimitive
                            ?.content
                            ?.trim()
                        ?: ""
                tracks += PlaylistImportManager.CsvTrack(trackTitle, artistName, null)
            }

            onProgress(tracks.size, tracks.size)

            if (tracks.isNotEmpty()) {
                return Result.success(
                    ImportedPlaylistData(
                        title = title,
                        tracks = tracks,
                        source = "Amazon Music",
                        coverUrl = coverUrl,
                    ),
                )
            }
        }

        return Result.failure(
            IllegalStateException(
                getString(Res.string.import_error_playlist_tracks_unavailable, getString(Res.string.import_provider_amazon)),
            ),
        )
    }

    private suspend fun loadAlbumTracks(
        albumUrl: String,
        fallbackTitles: PlaylistImportFallbackTitles?,
        onProgress: (loaded: Int, total: Int?) -> Unit,
    ): Result<ImportedPlaylistData> {
        val response =
            withImportRequestTimeout {
                httpClient.get(albumUrl) {
                    header("User-Agent", UA)
                }
            }
        val html = response.bodyAsTextLimited(MAX_RESPONSE_BYTES)
        if (!response.status.isSuccess() || html.isNullOrBlank()) {
            return Result.failure(IllegalStateException("Amazon Music album not found (HTTP ${response.status.value})"))
        }

        val tracks = mutableListOf<PlaylistImportManager.CsvTrack>()

        val jsonLdMatch =
            Regex("""<script type="application/ld\+json">(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
                .find(html)
        if (jsonLdMatch != null) {
            val root = json.parseToJsonElement(jsonLdMatch.groupValues[1]).jsonObject
            val title = root["name"]?.jsonPrimitive?.content ?: fallbackTitles?.album ?: getString(Res.string.album)
            val coverUrl =
                root["image"]?.let { image ->
                    when (image) {
                        is JsonArray -> image.firstOrNull()?.jsonPrimitive?.contentOrNull
                        is JsonObject -> image["url"]?.jsonPrimitive?.contentOrNull
                        else -> image.jsonPrimitive.contentOrNull
                    }
                }
            val albumArtist =
                root["byArtist"]
                    ?.jsonObject
                    ?.get("name")
                    ?.jsonPrimitive
                    ?.content
                    ?: ""

            val trackList =
                root["trackList"]
                    ?.jsonArray
                    ?: root["tracks"]
                        ?.jsonArray
                    ?: root["itemListElement"]
                        ?.jsonArray
                    ?: JsonArray(emptyList())

            for (item in trackList) {
                val obj = item.jsonObject
                val trackTitle = obj["name"]?.jsonPrimitive?.content?.trim() ?: continue
                val trackArtist =
                    obj["byArtist"]
                        ?.jsonObject
                        ?.get("name")
                        ?.jsonPrimitive
                        ?.content
                        ?.trim()
                        ?: albumArtist
                tracks += PlaylistImportManager.CsvTrack(trackTitle, trackArtist, null)
            }

            onProgress(tracks.size, tracks.size)

            if (tracks.isNotEmpty()) {
                return Result.success(
                    ImportedPlaylistData(
                        title = title,
                        tracks = tracks,
                        source = "Amazon Music",
                        coverUrl = coverUrl,
                    ),
                )
            }
        }

        return Result.failure(
            IllegalStateException(
                getString(Res.string.import_error_album_tracks_unavailable, getString(Res.string.import_provider_amazon)),
            ),
        )
    }
}

object AppleMusicPlaylistImporter {
    private const val UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    private const val MAX_HTML_RESPONSE_BYTES = 4 * 1024 * 1024
    private const val MAX_SCRIPT_RESPONSE_BYTES = 16 * 1024 * 1024
    private const val MAX_JSON_RESPONSE_BYTES = 8 * 1024 * 1024

    private val defaultHttpClient: HttpClient by lazy { createHttpClient() }
    internal var clientProvider: () -> HttpClient = { defaultHttpClient }
    private val httpClient: HttpClient get() = clientProvider()
    private val json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

    private var cachedToken: String? = null
    private var tokenExpiry: Long = 0L
    private val tokenMutex = Mutex()

    internal fun resetClientForTests(client: HttpClient? = null) {
        clientProvider =
            if (client != null) {
                { client }
            } else {
                { defaultHttpClient }
            }
        cachedToken = null
        tokenExpiry = 0L
    }

    @Serializable
    private data class TokenPayload(
        val exp: Long? = null,
    )

    fun extractAppleMusicUserToken(cookieHeader: String?): String? {
        if (cookieHeader.isNullOrBlank()) return null
        val match = Regex("""(?:^|;\s*)media-user-token=([^;]+)""").find(cookieHeader)
        return match
            ?.groupValues
            ?.get(1)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    suspend fun loadUserPlaylists(userToken: String): Result<List<PlaylistMeta>> {
        return try {
            val devToken = getDevToken() ?: return Result.failure(IllegalStateException("Failed to obtain Apple Music developer token"))
            val playlists = mutableListOf<PlaylistMeta>()
            var nextUrl: String? = "https://api.music.apple.com/v1/me/library/playlists?limit=100"

            while (nextUrl != null && playlists.size < 500) {
                val fullUrl = appleApiUrl(nextUrl)
                val response =
                    withImportRequestTimeout {
                        httpClient.get(fullUrl) {
                            header("Authorization", "Bearer $devToken")
                            header("Music-User-Token", userToken)
                            header("Origin", "https://music.apple.com")
                            header("User-Agent", UA)
                        }
                    }
                if (!response.status.isSuccess()) throw ImportException(ImportErrorKey.IncompleteSource)
                val body = response.bodyAsTextLimited(MAX_JSON_RESPONSE_BYTES) ?: throw ImportException(ImportErrorKey.IncompleteSource)

                val root = json.parseToJsonElement(body).jsonObject
                val dataArray = root["data"] as? JsonArray ?: throw ImportException(ImportErrorKey.IncompleteSource)
                for (item in dataArray) {
                    val id = item.jsonObject["id"]?.jsonPrimitive?.content ?: continue
                    val attrs = item.jsonObject["attributes"]?.jsonObject ?: continue
                    val name = attrs["name"]?.jsonPrimitive?.content ?: getString(Res.string.playlist)
                    val trackCount = attrs["trackCount"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                    val artworkObj = attrs["artwork"]?.jsonObject
                    val artworkRaw = artworkObj?.get("url")?.jsonPrimitive?.content
                    val artworkUrl = artworkRaw?.replace("{w}", "300")?.replace("{h}", "300")
                    playlists +=
                        PlaylistMeta(
                            uri = "apple:playlist:$id",
                            name = name,
                            owner = "Apple Music",
                            trackCount = trackCount,
                            image = artworkUrl,
                        )
                }
                nextUrl = root["next"]?.jsonPrimitive?.content
            }
            Result.success(playlists)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun loadUserPlaylistTracks(
        userToken: String,
        playlistUriOrId: String,
        playlistName: String = "",
        onProgress: (loaded: Int, total: Int?) -> Unit = { _, _ -> },
    ): Result<ImportedPlaylistData> {
        return try {
            val devToken = getDevToken() ?: return Result.failure(IllegalStateException("Failed to obtain Apple Music developer token"))
            val cleanId = playlistUriOrId.removePrefix("apple:playlist:")
            val tracks = mutableListOf<PlaylistImportManager.CsvTrack>()
            var nextUrl: String? = "https://api.music.apple.com/v1/me/library/playlists/$cleanId/tracks?limit=100"

            while (nextUrl != null && tracks.size < PlaylistImportManager.MAX_PLAYLIST_TRACKS) {
                val fullUrl = appleApiUrl(nextUrl)
                val response =
                    withImportRequestTimeout {
                        httpClient.get(fullUrl) {
                            header("Authorization", "Bearer $devToken")
                            header("Music-User-Token", userToken)
                            header("Origin", "https://music.apple.com")
                            header("User-Agent", UA)
                        }
                    }
                if (!response.status.isSuccess()) throw ImportException(ImportErrorKey.IncompleteSource)
                val body = response.bodyAsTextLimited(MAX_JSON_RESPONSE_BYTES) ?: throw ImportException(ImportErrorKey.IncompleteSource)

                val root = json.parseToJsonElement(body).jsonObject
                val dataArray = root["data"] as? JsonArray ?: throw ImportException(ImportErrorKey.IncompleteSource)
                for (trackItem in dataArray) {
                    val attrs = trackItem.jsonObject["attributes"]?.jsonObject ?: continue
                    val trackName = attrs["name"]?.jsonPrimitive?.content?.trim() ?: continue
                    val artistName = attrs["artistName"]?.jsonPrimitive?.content?.trim() ?: ""
                    tracks +=
                        PlaylistImportManager.CsvTrack(
                            title = trackName,
                            artist = artistName,
                            videoId = null,
                        )
                }
                onProgress(tracks.size, null)
                nextUrl = root["next"]?.jsonPrimitive?.content
            }

            if (tracks.isEmpty()) {
                return Result.failure(IllegalStateException("No tracks found in this playlist"))
            }

            Result.success(
                ImportedPlaylistData(
                    title = playlistName.ifBlank { getString(Res.string.playlist) },
                    tracks = tracks,
                    source = "Apple Music",
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun canHandle(url: String): Boolean {
        val lower = url.lowercase().trim()
        return lower.contains("music.apple.com") || lower.startsWith("pl.")
    }

    suspend fun loadPlaylist(
        urlOrId: String,
        defaultStorefront: String? = null,
        fallbackTitles: PlaylistImportFallbackTitles? = null,
        onProgress: (loaded: Int, total: Int?) -> Unit = { _, _ -> },
    ): Result<ImportedPlaylistData> {
        return try {
            val (explicitStorefront, id, isAlbum) =
                parseUrl(urlOrId)
                    ?: return Result.failure(IllegalArgumentException("Invalid Apple Music URL or identifier"))
            val storefront =
                (
                    explicitStorefront
                        ?: defaultStorefront
                        ?: Settings.shared.contentCountry.takeUnless { it == GlobalYouTube.SYSTEM }
                        ?: systemCountryCode()
                ).takeIf { it.isNotBlank() }
                    ?.lowercase()
                    ?: return Result.failure(ImportException(ImportErrorKey.Generic))

            val token =
                getDevToken()
                    ?: return Result.failure(IllegalStateException("Could not authenticate with Apple Music"))

            if (isAlbum) {
                loadAlbum(token, storefront, id, fallbackTitles, onProgress)
            } else {
                loadPlaylistTracks(token, storefront, id, fallbackTitles, onProgress)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun parseUrl(input: String): Triple<String?, String, Boolean>? {
        val trimmed = input.trim()
        if (trimmed.startsWith("pl.")) {
            return Triple(null, trimmed, false)
        }

        val playlistRegex = Regex("""music\.apple\.com(?:/([a-z]{2}))?/playlist/(?:[^/]+/)?(pl\.[a-zA-Z0-9_-]+)""", RegexOption.IGNORE_CASE)
        val albumRegex = Regex("""music\.apple\.com(?:/([a-z]{2}))?/album/(?:[^/]+/)?(\d+)""", RegexOption.IGNORE_CASE)

        playlistRegex.find(trimmed)?.let { match ->
            val storefront = match.groups[1]?.value?.lowercase()
            val id = match.groups[2]?.value ?: return null
            return Triple(storefront, id, false)
        }

        albumRegex.find(trimmed)?.let { match ->
            val storefront = match.groups[1]?.value?.lowercase()
            val id = match.groups[2]?.value ?: return null
            return Triple(storefront, id, true)
        }

        val directPl = Regex("""(pl\.[a-zA-Z0-9_-]+)""").find(trimmed)?.groupValues?.get(1)
        if (directPl != null) {
            return Triple(null, directPl, false)
        }

        return null
    }

    private suspend fun loadPlaylistTracks(
        token: String,
        storefront: String,
        playlistId: String,
        fallbackTitles: PlaylistImportFallbackTitles?,
        onProgress: (loaded: Int, total: Int?) -> Unit,
    ): Result<ImportedPlaylistData> {
        val metaUrl = "https://api.music.apple.com/v1/catalog/$storefront/playlists/$playlistId"
        val metaResponse =
            withImportRequestTimeout {
                httpClient.get(metaUrl) {
                    header("Authorization", "Bearer $token")
                    header("Origin", "https://music.apple.com")
                    header("User-Agent", UA)
                }
            }
        val metaBody = metaResponse.bodyAsTextLimited(MAX_JSON_RESPONSE_BYTES)
        if (!metaResponse.status.isSuccess() || metaBody.isNullOrBlank()) {
            return Result.failure(IllegalStateException("Apple Music playlist not found (HTTP ${metaResponse.status.value})"))
        }

        val metaRoot = json.parseToJsonElement(metaBody).jsonObject
        val playlistItem =
            metaRoot["data"]?.jsonArray?.firstOrNull()?.jsonObject
                ?: return Result.failure(IllegalStateException("Apple Music playlist data empty"))

        val title =
            playlistItem["attributes"]
                ?.jsonObject
                ?.get("name")
                ?.jsonPrimitive
                ?.content ?: fallbackTitles?.playlist ?: getString(Res.string.playlist)
        val totalReported =
            playlistItem["attributes"]
                ?.jsonObject
                ?.get("trackCount")
                ?.jsonPrimitive
                ?.content
                ?.toIntOrNull()
        val artwork =
            playlistItem["attributes"]
                ?.jsonObject
                ?.get("artwork")
                ?.jsonObject
        val coverUrl =
            artwork
                ?.get("url")
                ?.jsonPrimitive
                ?.contentOrNull
                ?.replace("{w}", "1000")
                ?.replace("{h}", "1000")

        val tracks = mutableListOf<PlaylistImportManager.CsvTrack>()
        var nextUrl: String? = "https://api.music.apple.com/v1/catalog/$storefront/playlists/$playlistId/tracks?limit=100"

        while (nextUrl != null && tracks.size < PlaylistImportManager.MAX_PLAYLIST_TRACKS) {
            val fullUrl = appleApiUrl(nextUrl)
            val response =
                withImportRequestTimeout {
                    httpClient.get(fullUrl) {
                        header("Authorization", "Bearer $token")
                        header("Origin", "https://music.apple.com")
                        header("User-Agent", UA)
                    }
                }
            if (!response.status.isSuccess()) throw ImportException(ImportErrorKey.IncompleteSource)
            val body = response.bodyAsTextLimited(MAX_JSON_RESPONSE_BYTES) ?: throw ImportException(ImportErrorKey.IncompleteSource)

            val root = json.parseToJsonElement(body).jsonObject
            val dataArray = root["data"] as? JsonArray ?: throw ImportException(ImportErrorKey.IncompleteSource)
            for (trackItem in dataArray) {
                val attrs = trackItem.jsonObject["attributes"]?.jsonObject ?: continue
                val trackName = attrs["name"]?.jsonPrimitive?.content?.trim() ?: continue
                val artistName = attrs["artistName"]?.jsonPrimitive?.content?.trim() ?: ""
                tracks +=
                    PlaylistImportManager.CsvTrack(
                        title = trackName,
                        artist = artistName,
                        videoId = null,
                    )
            }

            onProgress(tracks.size, totalReported ?: tracks.size)
            nextUrl = root["next"]?.jsonPrimitive?.content
        }

        if (tracks.isEmpty()) {
            return Result.failure(IllegalStateException("No tracks could be retrieved from this Apple Music playlist"))
        }

        return Result.success(
            ImportedPlaylistData(
                title = title,
                tracks = tracks,
                source = "Apple Music",
                coverUrl = coverUrl,
            ),
        )
    }

    private suspend fun loadAlbum(
        token: String,
        storefront: String,
        albumId: String,
        fallbackTitles: PlaylistImportFallbackTitles?,
        onProgress: (loaded: Int, total: Int?) -> Unit,
    ): Result<ImportedPlaylistData> {
        val metaUrl = "https://api.music.apple.com/v1/catalog/$storefront/albums/$albumId"
        val response =
            withImportRequestTimeout {
                httpClient.get(metaUrl) {
                    header("Authorization", "Bearer $token")
                    header("Origin", "https://music.apple.com")
                    header("User-Agent", UA)
                }
            }
        val body = response.bodyAsTextLimited(MAX_JSON_RESPONSE_BYTES)
        if (!response.status.isSuccess() || body.isNullOrBlank()) {
            return Result.failure(IllegalStateException("Apple Music album not found (HTTP ${response.status.value})"))
        }

        val root = json.parseToJsonElement(body).jsonObject
        val albumItem =
            root["data"]?.jsonArray?.firstOrNull()?.jsonObject
                ?: return Result.failure(IllegalStateException("Apple Music album data empty"))

        val attrs = albumItem["attributes"]?.jsonObject
        val title = attrs?.get("name")?.jsonPrimitive?.content ?: fallbackTitles?.album ?: getString(Res.string.album)
        val albumArtist = attrs?.get("artistName")?.jsonPrimitive?.content ?: ""

        val expectedCount =
            attrs
                ?.get("trackCount")
                ?.jsonPrimitive
                ?.contentOrNull
                ?.toIntOrNull()
        var page =
            albumItem["relationships"]
                ?.jsonObject
                ?.get("tracks")
                ?.jsonObject ?: throw ImportException(ImportErrorKey.IncompleteSource)
        val tracks = mutableListOf<PlaylistImportManager.CsvTrack>()
        val visited = mutableSetOf(Url(metaUrl).toString())
        while (true) {
            val items = page["data"] as? JsonArray ?: throw ImportException(ImportErrorKey.IncompleteSource)
            val next = page["next"]?.jsonPrimitive?.contentOrNull
            if (next?.isBlank() == true || items.size > PlaylistImportManager.MAX_PLAYLIST_TRACKS - tracks.size ||
                (items.isEmpty() && (next != null || tracks.isNotEmpty()))
            ) {
                throw ImportException(ImportErrorKey.IncompleteSource)
            }
            for (trackItem in items) {
                val trackAttrs =
                    trackItem.jsonObject["attributes"]?.jsonObject
                        ?: throw ImportException(ImportErrorKey.IncompleteSource)
                val trackName =
                    trackAttrs["name"]
                        ?.jsonPrimitive
                        ?.contentOrNull
                        ?.trim()
                        ?.takeIf(String::isNotEmpty)
                        ?: throw ImportException(ImportErrorKey.IncompleteSource)
                val trackArtist = trackAttrs["artistName"]?.jsonPrimitive?.contentOrNull?.trim() ?: albumArtist
                tracks += PlaylistImportManager.CsvTrack(trackName, trackArtist, null)
            }
            if (expectedCount != null && tracks.size > expectedCount) throw ImportException(ImportErrorKey.IncompleteSource)
            onProgress(tracks.size, expectedCount ?: tracks.size.takeIf { next == null })
            if (next == null) break
            if (tracks.size == PlaylistImportManager.MAX_PLAYLIST_TRACKS) throw ImportException(ImportErrorKey.IncompleteSource)
            val nextUrl = Url(appleApiUrl(next)).toString()
            if (!visited.add(nextUrl)) throw ImportException(ImportErrorKey.IncompleteSource)
            val nextResponse =
                withImportRequestTimeout {
                    httpClient.get(nextUrl) {
                        header("Authorization", "Bearer $token")
                        header("Origin", "https://music.apple.com")
                        header("User-Agent", UA)
                    }
                }
            if (!nextResponse.status.isSuccess()) throw ImportException(ImportErrorKey.IncompleteSource)
            val nextBody =
                nextResponse.bodyAsTextLimited(MAX_JSON_RESPONSE_BYTES)
                    ?: throw ImportException(ImportErrorKey.IncompleteSource)
            page = json.parseToJsonElement(nextBody).jsonObject
        }
        if (expectedCount != null && tracks.size != expectedCount) throw ImportException(ImportErrorKey.IncompleteSource)

        if (tracks.isEmpty()) {
            return Result.failure(IllegalStateException("No tracks found in this Apple Music album"))
        }

        return Result.success(
            ImportedPlaylistData(
                title = title,
                tracks = tracks,
                source = "Apple Music",
            ),
        )
    }

    private suspend fun getDevToken(): String? {
        val now = Clock.System.now().epochSeconds
        tokenMutex.withLock {
            cachedToken?.let { token ->
                if (tokenExpiry - now > 300) return token
            }
        }

        return try {
            val browseHtml =
                withImportRequestTimeout {
                    val response =
                        httpClient.get("https://music.apple.com/browse") {
                            header("User-Agent", UA)
                            header("Accept", "text/html")
                        }
                    response.takeIf { it.status.isSuccess() }?.bodyAsTextLimited(MAX_HTML_RESPONSE_BYTES)
                } ?: return null

            val bundlePath = Regex("""/assets/index[^"'\s]*\.js""").find(browseHtml)?.value ?: return null
            val jsUrl = "https://music.apple.com$bundlePath"

            val js =
                withImportRequestTimeout {
                    val response =
                        httpClient.get(jsUrl) {
                            header("User-Agent", UA)
                        }
                    response.takeIf { it.status.isSuccess() }?.bodyAsTextLimited(MAX_SCRIPT_RESPONSE_BYTES)
                } ?: return null

            val jwt = Regex("""eyJ[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+""").find(js)?.value ?: return null
            var exp = now + 86400
            runCatching {
                val parts = jwt.split('.')
                if (parts.size >= 2) {
                    val payload =
                        json.decodeFromString<TokenPayload>(
                            Base64.UrlSafe
                                .withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)
                                .decode(parts[1])
                                .decodeToString(),
                        )
                    exp = payload.exp ?: exp
                }
            }

            tokenMutex.withLock {
                cachedToken = jwt
                tokenExpiry = exp
            }
            jwt
        } catch (e: CancellationException) {
            throw e
        } catch (error: ImportException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    private fun appleApiUrl(path: String): String {
        if (path.startsWith('/')) return "https://api.music.apple.com$path"
        val url = Url(path)
        require(url.protocol.name == "https" && url.host == "api.music.apple.com")
        return path
    }
}

data class CsvColumnMapping(
    val hasHeader: Boolean,
    val title: Int,
    val artist: Int,
    val album: Int = -1,
    val url: Int = -1,
) {
    fun isValid(columnCount: Int): Boolean {
        val selected = listOf(title, artist, album, url).filter { it >= 0 }
        return (title >= 0 || url >= 0) &&
            listOf(title, artist, album, url).all { it in -1 until columnCount } &&
            selected.distinct().size == selected.size
    }
}

class CsvPlaylist(
    val rows: List<List<String>>,
) {
    val columnCount = rows.maxOfOrNull { it.size } ?: 0

    fun guessMapping(): CsvColumnMapping {
        val headers = rows.firstOrNull().orEmpty().map { it.trim().lowercase().replace(Regex("[_\\s]+"), " ") }

        fun column(vararg names: String) = headers.indexOfFirst { it in names }
        val title = column("title", "track", "track name", "track title", "song", "song title", "name")
        val artist = column("artist", "artists", "artist name", "artist names", "artist name(s)", "creator", "author")
        val album = column("album", "album name", "album title")
        val url =
            column("video id", "videoid", "youtube id", "youtube video id", "youtube url", "url", "uri", "link", "track uri", "track url")
        val hasHeader = listOf(title, artist, album, url).any { it >= 0 }
        return if (hasHeader) {
            CsvColumnMapping(true, title, artist, album, url)
        } else {
            CsvColumnMapping(false, if (columnCount > 0) 0 else -1, if (columnCount > 1) 1 else -1)
        }
    }

    fun tracks(
        mapping: CsvColumnMapping,
        resolveLocalReference: (String) -> String? = { null },
    ): List<PlaylistImportManager.CsvTrack> {
        if (!mapping.isValid(columnCount)) throw ImportException(ImportErrorKey.NoTracksRecognized)
        val trackLimit = PlaylistImportManager.MAX_PLAYLIST_TRACKS
        return rows
            .asSequence()
            .drop(if (mapping.hasHeader) 1 else 0)
            .mapNotNull { row ->
                fun cell(index: Int) = row.getOrNull(index)?.trim().orEmpty()
                val title = cell(mapping.title)
                val rawUrl = cell(mapping.url)
                val videoId = UniversalPlaylistParser.extractVideoId(rawUrl)
                val resolvedLocal = rawUrl.takeIf { it.isNotBlank() && videoId == null }?.let(resolveLocalReference)
                val reference = if (videoId == null) rawUrl.takeIf(UniversalPlaylistParser::looksLikeDirectReference) else null
                if (title.isBlank() && reference == null && resolvedLocal == null && videoId == null) return@mapNotNull null
                PlaylistImportManager.CsvTrack(
                    title = title,
                    artist = cell(mapping.artist),
                    videoId = videoId,
                    directReference = resolvedLocal ?: reference,
                    isResolvedLocalReference = resolvedLocal != null,
                    album = cell(mapping.album),
                    customTitle = title.takeIf(String::isNotBlank),
                )
            }.take(trackLimit + 1)
            .toList()
            .also { if (it.size > trackLimit) throw ImportException(ImportErrorKey.TooManyTracks) }
    }

    companion object {
        private val separatorDirective = Regex("""^sep=([,;\t])(?:\r\n|\r|\n)""", RegexOption.IGNORE_CASE)

        fun parse(text: String): CsvPlaylist = parse(text, preferTabs = false)

        internal fun parse(
            text: String,
            preferTabs: Boolean,
        ): CsvPlaylist {
            if (text.length > PlaylistImportManager.MAX_CSV_CHARACTERS) throw ImportException(ImportErrorKey.FileReadFailed)
            val input = text.removePrefix("\uFEFF")
            val directive = separatorDirective.find(input)
            val delimiter = directive?.groupValues?.get(1)?.single() ?: detectDelimiter(input, preferTabs)
            val rows = mutableListOf<List<String>>()
            var row = mutableListOf<String>()
            val cell = StringBuilder()
            var quoted = false
            var closedQuote = false
            var index = directive?.range?.last?.plus(1) ?: 0

            fun endCell() {
                row += cell.toString()
                cell.clear()
                closedQuote = false
            }

            fun endRow() {
                endCell()
                // Expose the same first nonblank row to header detection, preview and track mapping.
                if (rows.isNotEmpty() || row.any(String::isNotBlank)) rows += row
                row = mutableListOf()
            }

            while (index < input.length) {
                val char = input[index]
                when {
                    quoted -> {
                        if (char != '"') {
                            cell.append(char)
                        } else if (input.getOrNull(index + 1) == '"') {
                            cell.append('"')
                            index++
                        } else {
                            quoted = false
                            closedQuote = true
                        }
                    }

                    char == delimiter -> {
                        endCell()
                    }

                    char == '\r' || char == '\n' -> {
                        endRow()
                        if (char == '\r' && input.getOrNull(index + 1) == '\n') index++
                    }

                    char == '"' && cell.isEmpty() && !closedQuote -> {
                        quoted = true
                    }

                    char == '"' || closedQuote -> {
                        throw ImportException(ImportErrorKey.FileReadFailed)
                    }

                    else -> {
                        cell.append(char)
                    }
                }
                index++
            }
            if (quoted) throw ImportException(ImportErrorKey.FileReadFailed)
            if (cell.isNotEmpty() || row.isNotEmpty() || closedQuote) {
                endRow()
            }
            return CsvPlaylist(rows)
        }

        private fun detectDelimiter(
            text: String,
            preferTabs: Boolean,
        ): Char {
            val delimiters = listOf(',', ';', '\t')
            val counts = mutableListOf<IntArray>()
            var row = IntArray(delimiters.size)
            var quoted = false
            var index = 0
            while (index < text.length && counts.size < 20) {
                val char = text[index]
                if (char == '"') {
                    if (quoted && text.getOrNull(index + 1) == '"') index++ else quoted = !quoted
                } else if (!quoted) {
                    if (char == '\r' || char == '\n') {
                        if (row.any { it > 0 }) counts += row
                        row = IntArray(delimiters.size)
                        if (char == '\r' && text.getOrNull(index + 1) == '\n') index++
                    } else {
                        val delimiterIndex = delimiters.indexOf(char)
                        if (delimiterIndex >= 0) row[delimiterIndex]++
                    }
                }
                index++
            }
            if (row.any { it > 0 }) counts += row
            val tabIndex = delimiters.indexOf('\t')
            val best =
                delimiters.indices.maxWithOrNull(
                    compareBy<Int> { candidate ->
                        counts
                            .map { it[candidate] }
                            .filter { it > 0 }
                            .groupingBy { it }
                            .eachCount()
                            .values
                            .maxOrNull() ?: 0
                    }.thenBy { candidate ->
                        // When both delimiters look equally consistent, prefer the declared TSV format.
                        preferTabs && candidate == tabIndex && counts.any { it[tabIndex] > 0 }
                    }.thenBy { candidate -> counts.firstOrNull()?.get(candidate) ?: 0 },
                ) ?: 0
            return delimiters[best]
        }
    }
}

object DeezerPlaylistImporter {
    private const val UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    private const val MAX_JSON_RESPONSE_BYTES = 8 * 1024 * 1024

    private val defaultHttpClient: HttpClient by lazy { createHttpClient() }
    internal var clientProvider: () -> HttpClient = { defaultHttpClient }
    private val httpClient: HttpClient get() = clientProvider()
    private val json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

    fun canHandle(url: String): Boolean {
        val lower = url.lowercase().trim()
        return lower.contains("deezer.com") || lower.contains("deezer.page.link")
    }

    suspend fun loadPlaylist(
        urlOrId: String,
        fallbackTitles: PlaylistImportFallbackTitles? = null,
        onProgress: (loaded: Int, total: Int?) -> Unit = { _, _ -> },
    ): Result<ImportedPlaylistData> {
        return try {
            val (type, id) =
                parseUrl(urlOrId)
                    ?: return Result.failure(IllegalArgumentException("Invalid Deezer URL or identifier"))

            when (type) {
                Type.PLAYLIST -> loadPlaylistTracks(id, fallbackTitles, onProgress)
                Type.ALBUM -> loadAlbumTracks(id, fallbackTitles, onProgress)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private enum class Type { PLAYLIST, ALBUM }

    private suspend fun parseUrl(input: String): Pair<Type, String>? {
        var trimmed = input.trim()

        if (trimmed.contains("deezer.page.link")) {
            val url = runCatching { Url(trimmed) }.getOrNull() ?: return null
            if (url.protocol.name != "https" || url.host != "deezer.page.link" || url.user?.isNotEmpty() == true) return null
            val response =
                httpClient.get(trimmed) {
                    header("User-Agent", UA)
                }
            val redirected = response.call.request.url
            if (redirected.protocol.name != "https" ||
                (redirected.host != "deezer.com" && !redirected.host.endsWith(".deezer.com"))
            ) {
                return null
            }
            trimmed = redirected.toString()
        }

        val playlistRegex = Regex("""deezer\.com(?:/[a-z]{2})?/playlist/(\d+)""", RegexOption.IGNORE_CASE)
        playlistRegex.find(trimmed)?.let {
            return Type.PLAYLIST to it.groupValues[1]
        }

        val albumRegex = Regex("""deezer\.com(?:/[a-z]{2})?/album/(\d+)""", RegexOption.IGNORE_CASE)
        albumRegex.find(trimmed)?.let {
            return Type.ALBUM to it.groupValues[1]
        }

        if (trimmed.matches(Regex("""^\d+$"""))) {
            return Type.PLAYLIST to trimmed
        }

        return null
    }

    private suspend fun loadPlaylistTracks(
        playlistId: String,
        fallbackTitles: PlaylistImportFallbackTitles?,
        onProgress: (loaded: Int, total: Int?) -> Unit,
    ): Result<ImportedPlaylistData> {
        val url = "https://api.deezer.com/playlist/$playlistId"
        val response =
            withImportRequestTimeout {
                httpClient.get(url) {
                    header("User-Agent", UA)
                }
            }
        val body = response.bodyAsTextLimited(MAX_JSON_RESPONSE_BYTES)
        if (!response.status.isSuccess() || body.isNullOrBlank()) {
            return Result.failure(IllegalStateException("Deezer playlist not found (HTTP ${response.status.value})"))
        }

        val root = json.parseToJsonElement(body).jsonObject
        if (root.containsKey("error")) {
            val errMsg =
                root["error"]
                    ?.jsonObject
                    ?.get("message")
                    ?.jsonPrimitive
                    ?.content ?: "Deezer API error"
            return Result.failure(IllegalStateException(errMsg))
        }

        val title = root["title"]?.jsonPrimitive?.content ?: fallbackTitles?.playlist ?: getString(Res.string.playlist)
        val coverUrl = root["picture_xl"]?.jsonPrimitive?.contentOrNull
        val totalExpected = root["nb_tracks"]?.jsonPrimitive?.content?.toIntOrNull()

        val tracks = mutableListOf<PlaylistImportManager.CsvTrack>()
        val initialTracks = root["tracks"]?.jsonObject?.get("data")?.jsonArray
        if (initialTracks != null) {
            for (item in initialTracks) {
                val obj = item.jsonObject
                val trackTitle = obj["title"]?.jsonPrimitive?.content?.trim() ?: continue
                val artistName =
                    obj["artist"]
                        ?.jsonObject
                        ?.get("name")
                        ?.jsonPrimitive
                        ?.content
                        ?.trim() ?: ""
                tracks += PlaylistImportManager.CsvTrack(trackTitle, artistName, null)
            }
        }

        onProgress(tracks.size, totalExpected ?: tracks.size)

        var nextUrl =
            root["tracks"]
                ?.jsonObject
                ?.get("next")
                ?.jsonPrimitive
                ?.content
        while (nextUrl != null && tracks.size < PlaylistImportManager.MAX_PLAYLIST_TRACKS) {
            val urlToFetch = deezerApiUrl(nextUrl)
            val pageResponse =
                withImportRequestTimeout {
                    httpClient.get(urlToFetch) {
                        header("User-Agent", UA)
                    }
                }
            if (!pageResponse.status.isSuccess()) throw ImportException(ImportErrorKey.IncompleteSource)
            val pageBody =
                pageResponse.bodyAsTextLimited(MAX_JSON_RESPONSE_BYTES)
                    ?: throw ImportException(ImportErrorKey.IncompleteSource)
            val pageRoot = json.parseToJsonElement(pageBody).jsonObject
            if (pageRoot.containsKey("error")) throw ImportException(ImportErrorKey.IncompleteSource)
            val pageData = pageRoot["data"] as? JsonArray ?: throw ImportException(ImportErrorKey.IncompleteSource)
            for (item in pageData) {
                val obj = item.jsonObject
                val trackTitle = obj["title"]?.jsonPrimitive?.content?.trim() ?: continue
                val artistName =
                    obj["artist"]
                        ?.jsonObject
                        ?.get("name")
                        ?.jsonPrimitive
                        ?.content
                        ?.trim() ?: ""
                tracks += PlaylistImportManager.CsvTrack(trackTitle, artistName, null)
            }

            onProgress(tracks.size, totalExpected ?: tracks.size)
            nextUrl = pageRoot["next"]?.jsonPrimitive?.content
        }

        if (tracks.isEmpty()) {
            return Result.failure(ImportException(ImportErrorKey.NoTracksToImport))
        }

        return Result.success(
            ImportedPlaylistData(
                title = title,
                tracks = tracks,
                source = "Deezer",
                coverUrl = coverUrl,
            ),
        )
    }

    private suspend fun loadAlbumTracks(
        albumId: String,
        fallbackTitles: PlaylistImportFallbackTitles?,
        onProgress: (loaded: Int, total: Int?) -> Unit,
    ): Result<ImportedPlaylistData> {
        val url = "https://api.deezer.com/album/$albumId"
        val response =
            withImportRequestTimeout {
                httpClient.get(url) {
                    header("User-Agent", UA)
                }
            }
        val body = response.bodyAsTextLimited(MAX_JSON_RESPONSE_BYTES)
        if (!response.status.isSuccess() || body.isNullOrBlank()) {
            return Result.failure(IllegalStateException("Deezer album not found (HTTP ${response.status.value})"))
        }

        val root = json.parseToJsonElement(body).jsonObject
        if (root.containsKey("error")) {
            val errMsg =
                root["error"]
                    ?.jsonObject
                    ?.get("message")
                    ?.jsonPrimitive
                    ?.content ?: "Deezer API error"
            return Result.failure(IllegalStateException(errMsg))
        }

        val title = root["title"]?.jsonPrimitive?.content ?: fallbackTitles?.album ?: getString(Res.string.album)
        val albumArtist =
            root["artist"]
                ?.jsonObject
                ?.get("name")
                ?.jsonPrimitive
                ?.content ?: ""

        // Album details embed only a preview, without a continuation even when more tracks exist.
        val tracks = mutableListOf<PlaylistImportManager.CsvTrack>()
        var totalExpected = root["nb_tracks"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
        var nextUrl: String? = "https://api.deezer.com/album/$albumId/tracks"
        val visited = mutableSetOf<String>()
        while (nextUrl != null) {
            val pageUrl = deezerApiUrl(nextUrl)
            if (!visited.add(pageUrl)) throw ImportException(ImportErrorKey.IncompleteSource)
            val pageResponse =
                withImportRequestTimeout {
                    httpClient.get(pageUrl) {
                        header("User-Agent", UA)
                    }
                }
            if (!pageResponse.status.isSuccess()) throw ImportException(ImportErrorKey.IncompleteSource)
            val pageBody =
                pageResponse.bodyAsTextLimited(MAX_JSON_RESPONSE_BYTES)
                    ?: throw ImportException(ImportErrorKey.IncompleteSource)
            val pageRoot = json.parseToJsonElement(pageBody).jsonObject
            if (pageRoot.containsKey("error")) throw ImportException(ImportErrorKey.IncompleteSource)
            val pageData = pageRoot["data"] as? JsonArray ?: throw ImportException(ImportErrorKey.IncompleteSource)
            totalExpected = pageRoot["total"]?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: totalExpected
            val previousSize = tracks.size
            for (item in pageData) {
                val obj = item.jsonObject
                val trackTitle = obj["title"]?.jsonPrimitive?.contentOrNull?.trim() ?: continue
                val trackArtist =
                    obj["artist"]
                        ?.jsonObject
                        ?.get("name")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        ?.trim() ?: albumArtist
                tracks += PlaylistImportManager.CsvTrack(trackTitle, trackArtist, null)
                if (tracks.size > PlaylistImportManager.MAX_PLAYLIST_TRACKS) throw ImportException(ImportErrorKey.TooManyTracks)
            }
            onProgress(tracks.size, totalExpected)
            nextUrl = pageRoot["next"]?.jsonPrimitive?.contentOrNull
            if (nextUrl != null && tracks.size == previousSize) throw ImportException(ImportErrorKey.IncompleteSource)
        }
        if (totalExpected != null && tracks.size < totalExpected) throw ImportException(ImportErrorKey.IncompleteSource)

        if (tracks.isEmpty()) {
            return Result.failure(IllegalStateException("No tracks found in this Deezer album"))
        }

        return Result.success(
            ImportedPlaylistData(
                title = title,
                tracks = tracks,
                source = "Deezer",
            ),
        )
    }
}

internal fun deezerApiUrl(value: String): String {
    val url = Url(if (value.startsWith('/')) "https://api.deezer.com$value" else value)
    require(url.protocol.name == "https" && url.host == "api.deezer.com" && url.user?.isNotEmpty() != true)
    return url.toString()
}

/** Message for a failed import in the Android and desktop backup settings. */
suspend fun importErrorMessage(throwable: Throwable?): String {
    val key = (throwable as? ImportException)?.errorKey ?: (throwable?.cause as? ImportException)?.errorKey
    return when (key) {
        ImportErrorKey.EmptyInput -> getString(Res.string.import_error_empty_input)
        ImportErrorKey.YouTubeDedicatedFlow -> getString(Res.string.import_error_youtube_dedicated_flow)
        ImportErrorKey.InvalidYouTubeUrl -> getString(Res.string.import_error_empty_playlist)
        ImportErrorKey.NoTracksRecognized -> getString(Res.string.import_error_no_tracks_recognized)
        ImportErrorKey.NoTracksToImport -> getString(Res.string.import_error_no_tracks_to_import)
        ImportErrorKey.ResolutionFailed -> getString(Res.string.import_error_resolution_failed)
        ImportErrorKey.IncompleteSource -> getString(Res.string.import_error_incomplete_source)
        ImportErrorKey.NoLibraryMatches -> getString(Res.string.import_error_no_library_matches)
        ImportErrorKey.UnsupportedPlaylistEntries -> getString(Res.string.import_error_unsupported_playlist_entries)
        ImportErrorKey.LocalFilesRequireLocalPlaylist -> getString(Res.string.import_error_local_files_require_local_playlist)
        ImportErrorKey.FileReadFailed -> getString(Res.string.import_error_file_read_failed)
        ImportErrorKey.TooManyTracks -> getString(Res.string.import_error_track_limit, PlaylistImportManager.MAX_PLAYLIST_TRACKS)
        ImportErrorKey.Generic -> getString(Res.string.import_error_generic)
        null -> throwable?.message ?: getString(Res.string.import_error_unsupported_link)
    }
}

internal suspend fun <T> withImportRequestTimeout(block: suspend CoroutineScope.() -> T): T {
    // Keep successful nullable responses distinct from this request's deadline.
    val response =
        withTimeoutOrNull(15.seconds) { Result.success(block()) }
            ?: throw ImportException(ImportErrorKey.IncompleteSource)
    return response.getOrThrow()
}

data class ActivePlaylistImport(
    val id: String,
    val playlistTitle: String,
    val source: String,
    val state: ImportProgressState,
    val job: Job? = null,
) {
    val isRunning: Boolean
        get() = state !is ImportProgressState.Completed && state !is ImportProgressState.Failed && state !is ImportProgressState.Cancelled
}

object PlaylistImportStatusManager {
    private val lock = SynchronizedObject()
    private val _activeImport = MutableStateFlow<ActivePlaylistImport?>(null)
    val activeImport: StateFlow<ActivePlaylistImport?> = _activeImport.asStateFlow()
    private var idCounter = 0L

    fun startImport(
        playlistTitle: String,
        source: String,
        job: Job? = null,
    ): String =
        synchronized(lock) {
            val id = (++idCounter).toString()
            val previous = _activeImport.value
            _activeImport.value =
                ActivePlaylistImport(
                    id = id,
                    playlistTitle = playlistTitle,
                    source = source,
                    state = ImportProgressState.FetchingMetadata(source),
                    job = job,
                )
            if (previous?.job !== job) previous?.job?.cancel()
            id
        }

    fun attachJob(
        id: String,
        job: Job,
    ) = synchronized(lock) {
        val current = _activeImport.value
        if (current?.id == id && current.isRunning) {
            _activeImport.value = current.copy(job = job)
        } else {
            job.cancel()
        }
    }

    fun updateProgress(
        id: String,
        state: ImportProgressState,
    ): Unit =
        synchronized(lock) {
            val current = _activeImport.value ?: return@synchronized
            if (current.id == id && current.isRunning) _activeImport.value = current.copy(state = state)
        }

    fun complete(
        id: String,
        completed: ImportProgressState.Completed,
    ) {
        updateProgress(id, completed)
    }

    fun fail(
        id: String,
        failed: ImportProgressState.Failed,
    ) {
        updateProgress(id, failed)
    }

    fun cancel(id: String): Unit =
        synchronized(lock) {
            val current = _activeImport.value ?: return@synchronized
            if (current.id == id && current.isRunning) {
                if (current.state !is ImportProgressState.SavingToLibrary) _activeImport.value = null
                current.job?.cancel()
            }
        }

    fun finishCancellation(
        id: String,
        error: Throwable,
    ): Unit =
        synchronized(lock) {
            val current = _activeImport.value ?: return@synchronized
            if (current.id != id || current.state is ImportProgressState.Cancelled) return@synchronized
            val partial = error as? PlaylistImportManager.CancelledImportException
            _activeImport.value =
                partial?.let {
                    current.copy(state = ImportProgressState.Cancelled(it.importedSongCount, it.playlist.name), job = null)
                }
        }

    fun dismiss(id: String): Unit =
        synchronized(lock) {
            val current = _activeImport.value ?: return@synchronized
            if (current.id == id && !current.isRunning) _activeImport.value = null
        }

    fun clear(id: String) =
        synchronized(lock) {
            if (_activeImport.value?.id == id) _activeImport.value = null
        }
}

suspend fun <T : Any> awaitProviderCredentials(extract: suspend () -> T?): T {
    while (true) {
        currentCoroutineContext().ensureActive()
        val credentials = extract()
        if (credentials != null) return credentials
        delay(1_000)
    }
}

@OptIn(kotlin.uuid.ExperimentalUuidApi::class)
object SpotifyUrlPlaylistImporter {
    private const val UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    private const val MAX_EMBED_HTML_BYTES = 4 * 1024 * 1024
    private const val MAX_JSON_RESPONSE_BYTES = 4 * 1024 * 1024
    private const val CLIENT_TOKEN_URL = "https://clienttoken.spotify.com/v1/clienttoken"
    private const val PATHFINDER_URL = "https://api-partner.spotify.com/pathfinder/v2/query"
    private const val WEB_CLIENT_ID = "d8a5ed958d274c2e8ee717e6a4b0971d"
    private const val APP_VERSION = "1.2.96.390.gd46a85db"
    private const val PAGE_SIZE = 50
    private const val PLAYLIST_CONTENTS_HASH = "e4b2953f160e58e38ac025d79b5a9b3aceee5c4c716598e9830bfceb69faff5f"

    private val defaultHttpClient: HttpClient by lazy { createHttpClient() }
    internal var clientProvider: () -> HttpClient = { defaultHttpClient }
    private val httpClient: HttpClient get() = clientProvider()

    private val json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

    private val tokenMutex = Mutex()
    private var cachedClientToken: String? = null
    private var clientTokenExpiresAtMs: Long = 0L

    internal fun resetClientForTests(client: HttpClient? = null) {
        clientProvider =
            if (client != null) {
                { client }
            } else {
                { defaultHttpClient }
            }
        cachedClientToken = null
        clientTokenExpiresAtMs = 0L
    }

    fun canHandle(url: String): Boolean {
        val lower = url.lowercase().trim()
        return lower.contains("spotify.com") || lower.startsWith("spotify:playlist:") || lower.startsWith("spotify:album:") ||
            lower.matches(Regex("[a-zA-Z0-9]{22}"))
    }

    suspend fun loadPlaylist(
        urlOrUri: String,
        fallbackTitles: PlaylistImportFallbackTitles? = null,
        onProgress: (loaded: Int, total: Int?) -> Unit = { _, _ -> },
    ): Result<ImportedPlaylistData> {
        return try {
            val (type, id) =
                parseUrl(urlOrUri)
                    ?: return Result.failure(IllegalArgumentException("Invalid Spotify URL or URI"))

            loadFromEmbed(type, id, fallbackTitles, onProgress)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun parseUrl(input: String): Pair<String, String>? {
        val trimmed = input.trim()

        val playlistRegex = Regex("""spotify\.com/(?:[a-zA-Z0-9_-]+/)?playlist/([a-zA-Z0-9]+)""")
        playlistRegex.find(trimmed)?.let {
            return "playlist" to it.groupValues[1]
        }

        val albumRegex = Regex("""spotify\.com/(?:[a-zA-Z0-9_-]+/)?album/([a-zA-Z0-9]+)""")
        albumRegex.find(trimmed)?.let {
            return "album" to it.groupValues[1]
        }

        val uriRegex = Regex("""spotify:(playlist|album):([a-zA-Z0-9]+)""")
        uriRegex.find(trimmed)?.let {
            return it.groupValues[1] to it.groupValues[2]
        }

        if (trimmed.matches(Regex("""^[a-zA-Z0-9]{22}$"""))) {
            return "playlist" to trimmed
        }

        return null
    }

    private suspend fun getClientToken(): String? {
        tokenMutex.withLock {
            val now = Clock.System.now().toEpochMilliseconds()
            if (cachedClientToken != null && now < clientTokenExpiresAtMs) {
                return cachedClientToken
            }
            return try {
                val payload =
                    buildJsonObject {
                        put(
                            "client_data",
                            buildJsonObject {
                                put("client_version", APP_VERSION)
                                put("client_id", WEB_CLIENT_ID)
                                put(
                                    "js_sdk_data",
                                    buildJsonObject {
                                        put("device_brand", "unknown")
                                        put("device_model", "unknown")
                                        put("os", "android")
                                        put("os_version", "unknown")
                                        put("device_id", Uuid.random().toString())
                                        put("device_type", "computer")
                                    },
                                )
                            },
                        )
                    }

                val response =
                    withTimeoutOrNull(10_000.milliseconds) {
                        httpClient.post(CLIENT_TOKEN_URL) {
                            header(HttpHeaders.UserAgent, UA)
                            header(HttpHeaders.Accept, ContentType.Application.Json.toString())
                            header(HttpHeaders.Origin, "https://open.spotify.com")
                            header(HttpHeaders.Referrer, "https://open.spotify.com/")
                            contentType(ContentType.Application.Json)
                            setBody(json.encodeToString(JsonObject.serializer(), payload))
                        }
                    } ?: return null

                if (!response.status.isSuccess()) return null
                val body = response.bodyAsTextLimited(MAX_JSON_RESPONSE_BYTES) ?: return null
                val root = json.parseToJsonElement(body).jsonObject
                val grantedToken = root["granted_token"]?.jsonObject ?: return null
                val token = grantedToken["token"]?.jsonPrimitive?.contentOrNull ?: return null
                val expiresAfterSec =
                    grantedToken["expires_after_seconds"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 1209600L
                cachedClientToken = token
                clientTokenExpiresAtMs = now + (expiresAfterSec * 1000L) - 60_000L
                token
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
    }

    private suspend fun loadFromEmbed(
        type: String,
        id: String,
        fallbackTitles: PlaylistImportFallbackTitles?,
        onProgress: (loaded: Int, total: Int?) -> Unit,
    ): Result<ImportedPlaylistData> {
        val embedUrl = "https://open.spotify.com/embed/$type/$id"
        val response =
            withTimeoutOrNull(15_000.milliseconds) {
                httpClient.get(embedUrl) {
                    header(HttpHeaders.UserAgent, UA)
                    header(HttpHeaders.Accept, "text/html")
                }
            } ?: throw ImportException(ImportErrorKey.IncompleteSource)
        val html = response.bodyAsTextLimited(MAX_EMBED_HTML_BYTES)
        if (!response.status.isSuccess() || html.isNullOrBlank()) {
            return Result.failure(IllegalStateException("Spotify $type not found (HTTP ${response.status.value})"))
        }

        val scriptMatch =
            Regex("""<script id="__NEXT_DATA__"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL).find(html)
                ?: return Result.failure(IllegalStateException("Could not parse Spotify embed payload"))

        val nextData = scriptMatch.groupValues[1]
        val root = json.parseToJsonElement(nextData).jsonObject

        val entity =
            root["props"]
                ?.jsonObject
                ?.get("pageProps")
                ?.jsonObject
                ?.get("state")
                ?.jsonObject
                ?.get("data")
                ?.jsonObject
                ?.get("entity")
                ?.jsonObject
                ?: return Result.failure(IllegalStateException("Spotify metadata not found in embed"))

        val title =
            entity["name"]?.jsonPrimitive?.contentOrNull
                ?: entity["title"]?.jsonPrimitive?.contentOrNull
                ?: (if (type == "playlist") fallbackTitles?.playlist else fallbackTitles?.album)
                ?: getString(if (type == "playlist") Res.string.playlist else Res.string.album)
        val coverUrl =
            entity["coverArt"]
                ?.jsonObject
                ?.get("sources")
                ?.jsonArray
                ?.firstOrNull()
                ?.jsonObject
                ?.get("url")
                ?.jsonPrimitive
                ?.contentOrNull

        val trackList = entity["trackList"]?.jsonArray ?: JsonArray(emptyList())
        val tracks = mutableListOf<PlaylistImportManager.CsvTrack>()

        for (item in trackList) {
            val trackObj = item.jsonObject
            val trackTitle =
                trackObj["title"]
                    ?.jsonPrimitive
                    ?.contentOrNull
                    ?.trim()
                    ?.takeIf(String::isNotBlank) ?: continue
            val rawArtist =
                trackObj["subtitle"]
                    ?.jsonPrimitive
                    ?.contentOrNull
                    ?.trim()
                    .orEmpty()
            val artistName = rawArtist.replace('\u00A0', ' ')
            tracks += PlaylistImportManager.CsvTrack(trackTitle, artistName, null)
        }

        if (type == "playlist" && trackList.size >= 100) {
            val accessToken =
                root["props"]
                    ?.jsonObject
                    ?.get("pageProps")
                    ?.jsonObject
                    ?.get("state")
                    ?.jsonObject
                    ?.get("settings")
                    ?.jsonObject
                    ?.get("session")
                    ?.jsonObject
                    ?.get("accessToken")
                    ?.jsonPrimitive
                    ?.contentOrNull

            if (accessToken.isNullOrBlank()) throw ImportException(ImportErrorKey.IncompleteSource)
            paginatePlaylistTracks(id, accessToken, trackList.size, tracks, onProgress)
        }

        onProgress(tracks.size, tracks.size)

        if (tracks.isEmpty()) {
            return Result.failure(IllegalStateException("No playable tracks found in this Spotify $type"))
        }

        return Result.success(
            ImportedPlaylistData(
                title = title,
                tracks = tracks,
                source = "Spotify",
                coverUrl = coverUrl,
            ),
        )
    }

    private suspend fun paginatePlaylistTracks(
        playlistId: String,
        accessToken: String,
        initialOffset: Int,
        tracks: MutableList<PlaylistImportManager.CsvTrack>,
        onProgress: (loaded: Int, total: Int?) -> Unit,
    ) {
        val clientToken = getClientToken() ?: throw ImportException(ImportErrorKey.IncompleteSource)
        var offset = initialOffset
        var rateLimitRetries = 0

        while (tracks.size < PlaylistImportManager.MAX_PLAYLIST_TRACKS) {
            val variables =
                buildJsonObject {
                    put("uri", "spotify:playlist:$playlistId")
                    put("offset", offset)
                    put("limit", PAGE_SIZE)
                    put("includeEpisodeContentRatingsV2", true)
                }

            val requestBody =
                buildJsonObject {
                    put("operationName", "fetchPlaylistContents")
                    put("variables", variables)
                    put(
                        "extensions",
                        buildJsonObject {
                            put(
                                "persistedQuery",
                                buildJsonObject {
                                    put("version", 1)
                                    put("sha256Hash", PLAYLIST_CONTENTS_HASH)
                                },
                            )
                        },
                    )
                }

            val response =
                try {
                    withTimeoutOrNull(15_000.milliseconds) {
                        httpClient.post(PATHFINDER_URL) {
                            attributes.put(ExpectedHttpFailureStatusCodes, setOf(429))
                            header(HttpHeaders.Authorization, "Bearer $accessToken")
                            header("client-token", clientToken)
                            header(HttpHeaders.Accept, "application/json")
                            header(HttpHeaders.Origin, "https://open.spotify.com")
                            header(HttpHeaders.Referrer, "https://open.spotify.com/")
                            header("app-platform", "WebPlayer")
                            header("spotify-app-version", APP_VERSION)
                            header(HttpHeaders.UserAgent, UA)
                            contentType(ContentType.Application.Json)
                            setBody(json.encodeToString(JsonObject.serializer(), requestBody))
                        }
                    } ?: throw ImportException(ImportErrorKey.IncompleteSource)
                } catch (e: CancellationException) {
                    throw e
                } catch (error: Exception) {
                    throw ImportException(ImportErrorKey.IncompleteSource, error)
                }

            if (response.status.value == 429) {
                val retryAfter = response.headers[HttpHeaders.RetryAfter]?.toLongOrNull() ?: 2L
                if (retryAfter in 1..5 && rateLimitRetries++ < 2) {
                    delay((retryAfter * 1000L).milliseconds)
                    continue
                } else {
                    PlaybackEventLog.error(
                        PlaybackEventKind.IMPORT,
                        "SpotifyPlaylistImport",
                        "Spotify playlist request remained rate limited",
                        ImportException(ImportErrorKey.IncompleteSource),
                    )
                    throw ImportException(ImportErrorKey.IncompleteSource)
                }
            }
            rateLimitRetries = 0

            if (!response.status.isSuccess()) throw ImportException(ImportErrorKey.IncompleteSource)

            val body = response.bodyAsTextLimited(MAX_JSON_RESPONSE_BYTES) ?: throw ImportException(ImportErrorKey.IncompleteSource)
            val root =
                try {
                    json.parseToJsonElement(body).jsonObject
                } catch (error: Exception) {
                    throw ImportException(ImportErrorKey.IncompleteSource, error)
                }

            val content =
                root["data"]
                    ?.jsonObject
                    ?.get("playlistV2")
                    ?.jsonObject
                    ?.get("content")
                    ?.jsonObject
            val items = content?.get("items")?.jsonArray ?: throw ImportException(ImportErrorKey.IncompleteSource)
            val totalCount =
                content
                    .get("totalCount")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    ?.toIntOrNull() ?: throw ImportException(ImportErrorKey.IncompleteSource)

            if (offset >= totalCount) return
            if (items.isEmpty()) throw ImportException(ImportErrorKey.IncompleteSource)

            for (item in items) {
                val entry = item as? JsonObject ?: continue
                val wrapper = (entry["itemV2"] as? JsonObject) ?: (entry["track"] as? JsonObject) ?: entry
                val track = wrapper["data"] as? JsonObject ?: wrapper
                val trackTitle = (track["name"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
                val uri =
                    (track["uri"] as? JsonPrimitive)?.contentOrNull
                        ?: (wrapper["_uri"] as? JsonPrimitive)?.contentOrNull
                        ?: (wrapper["uri"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                if (uri.startsWith("spotify:local:") || trackTitle.isBlank()) continue
                val artistName =
                    ((track["artists"] as? JsonObject)?.get("items") as? JsonArray)
                        .orEmpty()
                        .mapNotNull { artist ->
                            val profile = (artist as? JsonObject)?.get("profile") as? JsonObject
                            (profile?.get("name") as? JsonPrimitive)?.contentOrNull
                        }.joinToString(", ")
                        .replace('\u00A0', ' ')
                tracks += PlaylistImportManager.CsvTrack(trackTitle, artistName, null)
                if (tracks.size >= PlaylistImportManager.MAX_PLAYLIST_TRACKS) break
            }

            onProgress(tracks.size, totalCount)

            offset += items.size
            if (offset >= totalCount) return
        }
        throw ImportException(ImportErrorKey.IncompleteSource)
    }
}

object TidalPlaylistImporter {
    private const val UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024

    // The public embed server caps collections at 50 without exposing the original total.
    private const val EMBED_TRACK_LIMIT = 50

    private val defaultHttpClient: HttpClient by lazy { createHttpClient() }
    internal var clientProvider: () -> HttpClient = { defaultHttpClient }
    private val httpClient: HttpClient get() = clientProvider()
    private val json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

    fun canHandle(url: String): Boolean {
        val lower = url.lowercase().trim()
        return lower.contains("tidal.com")
    }

    suspend fun loadPlaylist(
        urlOrId: String,
        fallbackTitles: PlaylistImportFallbackTitles? = null,
        onProgress: (loaded: Int, total: Int?) -> Unit = { _, _ -> },
    ): Result<ImportedPlaylistData> {
        return try {
            val (type, id) =
                parseUrl(urlOrId)
                    ?: return Result.failure(IllegalArgumentException("Invalid Tidal URL"))

            when (type) {
                Type.PLAYLIST -> loadPlaylistTracks(id, fallbackTitles, onProgress)
                Type.ALBUM -> loadAlbumTracks(id, fallbackTitles, onProgress)
                Type.TRACK -> loadSingleTrack(id, onProgress)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private enum class Type { PLAYLIST, ALBUM, TRACK }

    private fun parseUrl(input: String): Pair<Type, String>? {
        val trimmed = input.trim()

        val playlistRegex = Regex("""tidal\.com(?:/browse)?/playlist/([a-f0-9-]+)""", RegexOption.IGNORE_CASE)
        playlistRegex.find(trimmed)?.let {
            return Type.PLAYLIST to it.groupValues[1]
        }

        val albumRegex = Regex("""tidal\.com(?:/browse)?/album/(\d+)""", RegexOption.IGNORE_CASE)
        albumRegex.find(trimmed)?.let {
            return Type.ALBUM to it.groupValues[1]
        }

        val trackRegex = Regex("""tidal\.com(?:/browse)?/track/(\d+)""", RegexOption.IGNORE_CASE)
        trackRegex.find(trimmed)?.let {
            return Type.TRACK to it.groupValues[1]
        }

        if (trimmed.matches(Regex("""^\d{5,}$"""))) {
            return Type.TRACK to trimmed
        }

        return null
    }

    private suspend fun loadPlaylistTracks(
        playlistId: String,
        fallbackTitles: PlaylistImportFallbackTitles?,
        onProgress: (loaded: Int, total: Int?) -> Unit,
    ): Result<ImportedPlaylistData> {
        val embedUrl = "https://embed.tidal.com/playlists/$playlistId"
        val response =
            withImportRequestTimeout {
                httpClient.get(embedUrl) {
                    header("User-Agent", UA)
                }
            }
        val html = response.bodyAsTextLimited(MAX_RESPONSE_BYTES)
        if (!response.status.isSuccess() || html.isNullOrBlank()) {
            return Result.failure(IllegalStateException("Tidal playlist not found (HTTP ${response.status.value})"))
        }

        currentCollection(html)?.let { collection ->
            onProgress(collection.tracks.size, collection.tracks.size)
            return Result.success(collection)
        }

        val title =
            Regex("""<meta\s+property="og:title"\s+content="([^"]+)"""", RegexOption.IGNORE_CASE)
                .find(html)
                ?.groupValues
                ?.get(1)
                ?: Regex("""<title>([^<]+)</title>""", RegexOption.IGNORE_CASE)
                    .find(html)
                    ?.groupValues
                    ?.get(1)
                    ?.trim()
                    ?.replace(" | TIDAL", "")
                    ?.trim()
                ?: fallbackTitles?.playlist ?: getString(Res.string.playlist)
        val coverUrl =
            Regex("""<meta\s+property="og:image"\s+content="([^"]+)""", RegexOption.IGNORE_CASE)
                .find(html)
                ?.groupValues
                ?.get(1)

        val tracks = mutableListOf<PlaylistImportManager.CsvTrack>()

        val nextDataMatch =
            Regex("""<script id="__NEXT_DATA__"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
                .find(html)
        if (nextDataMatch != null) {
            val root = json.parseToJsonElement(nextDataMatch.groupValues[1]).jsonObject
            val trackList =
                root["props"]
                    ?.jsonObject
                    ?.get("pageProps")
                    ?.jsonObject
                    ?.get("playlist")
                    ?.jsonObject
                    ?.get("tracks")
                    ?.jsonArray
                    ?: root["props"]
                        ?.jsonObject
                        ?.get("pageProps")
                        ?.jsonObject
                        ?.get("tracks")
                        ?.jsonArray
                    ?: JsonArray(emptyList())

            for (item in trackList) {
                val obj = item.jsonObject
                val trackTitle = obj["title"]?.jsonPrimitive?.content?.trim() ?: continue
                val artistName =
                    obj["artists"]
                        ?.jsonArray
                        ?.firstOrNull()
                        ?.jsonObject
                        ?.get("name")
                        ?.jsonPrimitive
                        ?.content
                        ?.trim()
                        ?: obj["artist"]
                            ?.jsonObject
                            ?.get("name")
                            ?.jsonPrimitive
                            ?.content
                            ?.trim()
                        ?: ""
                tracks += PlaylistImportManager.CsvTrack(trackTitle, artistName, null)
            }
        }

        onProgress(tracks.size, tracks.size)

        if (tracks.isEmpty()) {
            return Result.failure(
                IllegalStateException(
                    getString(Res.string.import_error_playlist_tracks_unavailable, getString(Res.string.import_provider_tidal)),
                ),
            )
        }

        return Result.success(
            ImportedPlaylistData(
                title = title,
                tracks = tracks,
                source = "Tidal",
                coverUrl = coverUrl,
            ),
        )
    }

    private suspend fun loadAlbumTracks(
        albumId: String,
        fallbackTitles: PlaylistImportFallbackTitles?,
        onProgress: (loaded: Int, total: Int?) -> Unit,
    ): Result<ImportedPlaylistData> {
        val embedUrl = "https://embed.tidal.com/albums/$albumId"
        val response =
            withImportRequestTimeout {
                httpClient.get(embedUrl) {
                    header("User-Agent", UA)
                }
            }
        val html = response.bodyAsTextLimited(MAX_RESPONSE_BYTES)
        if (!response.status.isSuccess() || html.isNullOrBlank()) {
            return Result.failure(IllegalStateException("Tidal album not found (HTTP ${response.status.value})"))
        }

        currentCollection(html)?.let { collection ->
            onProgress(collection.tracks.size, collection.tracks.size)
            return Result.success(collection)
        }

        val title =
            Regex("""<meta\s+property="og:title"\s+content="([^"]+)"""", RegexOption.IGNORE_CASE)
                .find(html)
                ?.groupValues
                ?.get(1)
                ?: fallbackTitles?.album ?: getString(Res.string.album)

        val tracks = mutableListOf<PlaylistImportManager.CsvTrack>()

        val nextDataMatch =
            Regex("""<script id="__NEXT_DATA__"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
                .find(html)
        if (nextDataMatch != null) {
            val root = json.parseToJsonElement(nextDataMatch.groupValues[1]).jsonObject
            val trackList =
                root["props"]
                    ?.jsonObject
                    ?.get("pageProps")
                    ?.jsonObject
                    ?.get("album")
                    ?.jsonObject
                    ?.get("tracks")
                    ?.jsonArray
                    ?: root["props"]
                        ?.jsonObject
                        ?.get("pageProps")
                        ?.jsonObject
                        ?.get("tracks")
                        ?.jsonArray
                    ?: JsonArray(emptyList())

            for (item in trackList) {
                val obj = item.jsonObject
                val trackTitle = obj["title"]?.jsonPrimitive?.content?.trim() ?: continue
                val artistName =
                    obj["artists"]
                        ?.jsonArray
                        ?.firstOrNull()
                        ?.jsonObject
                        ?.get("name")
                        ?.jsonPrimitive
                        ?.content
                        ?.trim()
                        ?: ""
                tracks += PlaylistImportManager.CsvTrack(trackTitle, artistName, null)
            }
        }

        onProgress(tracks.size, tracks.size)

        if (tracks.isEmpty()) {
            return Result.failure(
                IllegalStateException(
                    getString(Res.string.import_error_album_tracks_unavailable, getString(Res.string.import_provider_tidal)),
                ),
            )
        }

        return Result.success(
            ImportedPlaylistData(
                title = title,
                tracks = tracks,
                source = "Tidal",
            ),
        )
    }

    private suspend fun loadSingleTrack(
        trackId: String,
        onProgress: (loaded: Int, total: Int?) -> Unit,
    ): Result<ImportedPlaylistData> {
        val embedUrl = "https://embed.tidal.com/tracks/$trackId"
        val response =
            withImportRequestTimeout {
                httpClient.get(embedUrl) {
                    header("User-Agent", UA)
                }
            }
        val html = response.bodyAsTextLimited(MAX_RESPONSE_BYTES)
        if (!response.status.isSuccess() || html.isNullOrBlank()) {
            return Result.failure(IllegalStateException("Tidal track not found (HTTP ${response.status.value})"))
        }

        val metadata = trackMetadata(html, trackId)
        val title =
            if (metadata != null) {
                (metadata["title"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            } else {
                Regex("""<meta\s+property="og:title"\s+content="([^"]+)"""", RegexOption.IGNORE_CASE)
                    .find(html)
                    ?.groupValues
                    ?.get(1)
            }?.trim()?.takeIf(String::isNotEmpty)
                ?: throw ImportException(ImportErrorKey.NoTracksRecognized)
        val artistName =
            if (metadata != null) {
                (metadata["artist"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            } else {
                Regex("""<meta\s+property="og:description"\s+content="([^"]+)"""", RegexOption.IGNORE_CASE)
                    .find(html)
                    ?.groupValues
                    ?.get(1)
            }.orEmpty().trim()
        val tracks = listOf(PlaylistImportManager.CsvTrack(title, artistName, null))
        onProgress(1, 1)

        return Result.success(
            ImportedPlaylistData(
                title = title,
                tracks = tracks,
                source = "Tidal",
            ),
        )
    }

    private fun trackMetadata(
        html: String,
        trackId: String,
    ): JsonObject? {
        val metadata = embedMetadata(html) ?: return null
        return metadata[trackId] as? JsonObject ?: throw ImportException(ImportErrorKey.NoTracksRecognized)
    }

    private fun currentCollection(html: String): ImportedPlaylistData? {
        val metadata = embedMetadata(html) ?: return null
        val list =
            Regex("""<media-item-list\b[^>]*>(.*?)</media-item-list\s*>""", RegexOption.DOT_MATCHES_ALL)
                .findAll(html)
                .singleOrNull()
                ?.groupValues
                ?.get(1)
                ?: throw ImportException(ImportErrorKey.NoTracksRecognized)
        val entries = Regex("""<list-item\b([^>]*)>""").findAll(list).toList()
        if (entries.size >= EMBED_TRACK_LIMIT) throw ImportException(ImportErrorKey.IncompleteSource)
        if (entries.isEmpty() || Regex("""</list-item\s*>""").findAll(list).count() != entries.size) {
            throw ImportException(ImportErrorKey.IncompleteSource)
        }
        val ids =
            entries.map { entry ->
                val attributes = parseXml("<entry ${entry.groupValues[1]}/>")
                if (attributes.getAttribute("product-type") != "track") {
                    throw ImportException(ImportErrorKey.UnsupportedPlaylistEntries)
                }
                attributes.getAttribute("product-id").takeIf { id -> id.isNotEmpty() && id.all(Char::isDigit) }
                    ?: throw ImportException(ImportErrorKey.IncompleteSource)
            }
        if (metadata.keys != ids.toSet()) throw ImportException(ImportErrorKey.IncompleteSource)
        val tracks =
            ids.map { id ->
                val item = metadata[id] as? JsonObject ?: throw ImportException(ImportErrorKey.IncompleteSource)
                val title =
                    (item["title"] as? JsonPrimitive)
                        ?.takeIf { it.isString }
                        ?.contentOrNull
                        ?.trim()
                        ?.takeIf(String::isNotEmpty)
                        ?: throw ImportException(ImportErrorKey.IncompleteSource)
                val artist =
                    (item["artist"] as? JsonPrimitive)
                        ?.takeIf { it.isString }
                        ?.contentOrNull
                        .orEmpty()
                        .trim()
                PlaylistImportManager.CsvTrack(title, artist, null)
            }
        val heading =
            Regex("""<h1\b[^>]*>.*?</h1\s*>""", RegexOption.DOT_MATCHES_ALL).findAll(html).singleOrNull()?.value
                ?: throw ImportException(ImportErrorKey.NoTracksRecognized)
        val title =
            parseXml(heading).textContent.trim().takeIf(String::isNotEmpty)
                ?: throw ImportException(ImportErrorKey.NoTracksRecognized)
        return ImportedPlaylistData(title = title, tracks = tracks, source = "Tidal")
    }

    private fun embedMetadata(html: String): JsonObject? {
        val assignment = Regex("""window\.tidalMediaSessionMetadata\s*=\s*""").find(html) ?: return null
        val start = assignment.range.last + 1
        if (html.getOrNull(start) != '{') throw ImportException(ImportErrorKey.NoTracksRecognized)
        var depth = 0
        var quoted = false
        var escaped = false
        // Read JSON only, never execute the embed's JavaScript. Braces inside titles are ordinary text.
        for (index in start until html.length) {
            val char = html[index]
            if (quoted) {
                when {
                    escaped -> escaped = false
                    char == '\\' -> escaped = true
                    char == '"' -> quoted = false
                }
            } else {
                when (char) {
                    '"' -> {
                        quoted = true
                    }

                    '{' -> {
                        depth++
                    }

                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return json.parseToJsonElement(html.substring(start, index + 1)).jsonObject
                        }
                    }
                }
            }
        }
        throw ImportException(ImportErrorKey.NoTracksRecognized)
    }
}

enum class ImportErrorKey {
    EmptyInput,
    YouTubeDedicatedFlow,
    InvalidYouTubeUrl,
    NoTracksRecognized,
    NoTracksToImport,
    NoLibraryMatches,
    ResolutionFailed,
    IncompleteSource,
    UnsupportedPlaylistEntries,
    LocalFilesRequireLocalPlaylist,
    FileReadFailed,
    TooManyTracks,
    Generic,
}

data class PlaylistImportFallbackTitles(
    val playlist: String,
    val importedPlaylist: String,
    val album: String,
    val track: String,
)

data class ImportedPlaylistData(
    val title: String,
    val tracks: List<PlaylistImportManager.CsvTrack>,
    val description: String? = null,
    val source: String,
    val provider: ImportSourceType? = null,
    val csv: CsvPlaylist? = null,
    val sourcePlaylistCount: Int = 1,
    val sourceYouTubePlaylistId: String? = null,
    val coverUrl: String? = null,
)

sealed interface ImportProgressState {
    data object Idle : ImportProgressState

    data class FetchingMetadata(
        val source: String,
    ) : ImportProgressState

    data class LoadingTracks(
        val source: String,
        val loaded: Int,
        val total: Int?,
    ) : ImportProgressState

    data class ResolvingTracks(
        val resolved: Int,
        val total: Int,
        val currentTrackTitle: String,
        val currentTrackArtist: String,
    ) : ImportProgressState

    data class SavingToLibrary(
        val saved: Int,
        val total: Int,
    ) : ImportProgressState

    data class Cancelled(
        val saved: Int,
        val destinationName: String,
    ) : ImportProgressState

    data class Completed(
        val playlistTitle: String,
        val totalSourceTracks: Int,
        val resolvedTracks: Int,
        val importedTracks: Int,
        val destinationName: String,
        val unresolvedTracks: List<PlaylistImportManager.CsvTrack> = emptyList(),
    ) : ImportProgressState

    data class Failed(
        val message: String,
        val cause: Throwable? = null,
        val errorKey: ImportErrorKey? = null,
    ) : ImportProgressState

    data class DuplicateDetected(
        val existingPlaylistName: String,
        val existingPlaylistId: String,
        val trackCount: Int,
    ) : ImportProgressState
}

enum class ImportSourceType(
    val displayName: String,
) {
    SPOTIFY("Spotify"),
    APPLE_MUSIC("Apple Music"),
    DEEZER("Deezer"),
    YOUTUBE("YouTube Music"),
    TIDAL("Tidal"),
    AMAZON("Amazon Music"),
    FILE_OR_TEXT("File / Text"),
    UNKNOWN("Link / Text"),
}

object UnifiedPlaylistImporter {
    private val bareYouTubePlaylistId =
        Regex("""(?:(?:VL)?(?:PL|UU|LL|FL|WL|HL|RD|TL)|OLAK5uy_)[A-Za-z0-9_-]{8,}""", RegexOption.IGNORE_CASE)

    fun detectSource(input: String): ImportSourceType {
        val trimmed = input.trim().lowercase()
        return when {
            SpotifyUrlPlaylistImporter.canHandle(trimmed) -> ImportSourceType.SPOTIFY
            trimmed.contains("music.apple.com") || trimmed.startsWith("pl.") -> ImportSourceType.APPLE_MUSIC
            DeezerPlaylistImporter.canHandle(trimmed) -> ImportSourceType.DEEZER
            trimmed.contains("youtube.com") || trimmed.contains("youtu.be") -> ImportSourceType.YOUTUBE
            trimmed.contains("tidal.com") -> ImportSourceType.TIDAL
            AmazonMusicPlaylistImporter.canHandle(trimmed) -> ImportSourceType.AMAZON
            else -> ImportSourceType.UNKNOWN
        }
    }

    fun isYouTubePlaylistInput(input: String): Boolean {
        val trimmed = input.trim()
        val source = detectSource(trimmed)
        return source == ImportSourceType.YOUTUBE ||
            (source == ImportSourceType.UNKNOWN && trimmed.matches(bareYouTubePlaylistId))
    }

    suspend fun parseFromInput(
        input: String,
        fallbackTitles: PlaylistImportFallbackTitles? = null,
        onProgress: (loaded: Int, total: Int?) -> Unit = { _, _ -> },
    ): Result<ImportedPlaylistData> {
        val trimmed = input.trim()
        if (trimmed.isBlank()) {
            return Result.failure(ImportException(ImportErrorKey.EmptyInput))
        }

        return try {
            val source = detectSource(trimmed)
            val parsed =
                when (source) {
                    ImportSourceType.SPOTIFY -> {
                        SpotifyUrlPlaylistImporter.loadPlaylist(trimmed, fallbackTitles, onProgress)
                    }

                    ImportSourceType.APPLE_MUSIC -> {
                        AppleMusicPlaylistImporter.loadPlaylist(trimmed, fallbackTitles = fallbackTitles, onProgress = onProgress)
                    }

                    ImportSourceType.DEEZER -> {
                        DeezerPlaylistImporter.loadPlaylist(trimmed, fallbackTitles, onProgress)
                    }

                    ImportSourceType.TIDAL -> {
                        if (TidalPlaylistImporter.canHandle(trimmed)) {
                            TidalPlaylistImporter.loadPlaylist(trimmed, fallbackTitles, onProgress)
                        } else {
                            fallbackTextImport(trimmed, source, fallbackTitles)
                        }
                    }

                    ImportSourceType.AMAZON -> {
                        if (AmazonMusicPlaylistImporter.canHandle(trimmed)) {
                            AmazonMusicPlaylistImporter.loadPlaylist(trimmed, fallbackTitles, onProgress)
                        } else {
                            fallbackTextImport(trimmed, source, fallbackTitles)
                        }
                    }

                    ImportSourceType.YOUTUBE -> {
                        val playlistId = PlaylistImportManager.parsePlaylistId(trimmed)
                        if (playlistId != null) {
                            Result.failure(ImportException(ImportErrorKey.YouTubeDedicatedFlow))
                        } else {
                            Result.failure(ImportException(ImportErrorKey.InvalidYouTubeUrl))
                        }
                    }

                    else -> {
                        fallbackTextImport(trimmed, source, fallbackTitles)
                    }
                }
            parsed.map {
                it.copy(
                    provider =
                        source.takeIf { provider ->
                            provider !in setOf(ImportSourceType.UNKNOWN, ImportSourceType.YOUTUBE) &&
                                (provider != ImportSourceType.TIDAL || TidalPlaylistImporter.canHandle(trimmed)) &&
                                (provider != ImportSourceType.AMAZON || AmazonMusicPlaylistImporter.canHandle(trimmed))
                        },
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun fallbackTextImport(
        text: String,
        source: ImportSourceType,
        fallbackTitles: PlaylistImportFallbackTitles?,
    ): Result<ImportedPlaylistData> {
        val tracks = UniversalPlaylistParser.parse(text)
        if (tracks.isEmpty()) {
            return Result.failure(ImportException(ImportErrorKey.NoTracksRecognized))
        }
        return Result.success(
            ImportedPlaylistData(
                title = fallbackTitles?.importedPlaylist ?: getString(Res.string.import_default_imported_playlist_title),
                tracks = tracks,
                source = if (source != ImportSourceType.UNKNOWN) source.displayName else getString(Res.string.import_source_text_file),
            ),
        )
    }

    suspend fun checkForDuplicate(
        database: MusicDatabase,
        title: String,
        destination: PlaylistImportManager.Destination,
    ): ImportProgressState.DuplicateDetected? {
        if (destination is PlaylistImportManager.Destination.EXISTING) return null
        if (destination == PlaylistImportManager.Destination.Favorites) return null
        val existing = database.dao().findPlaylistByName(title.trim()) ?: return null
        val songCount = database.dao().playlistSongMaps(existing.id, 0).size
        return ImportProgressState.DuplicateDetected(
            existingPlaylistName = existing.name,
            existingPlaylistId = existing.id,
            trackCount = songCount,
        )
    }

    suspend fun executeImport(
        manager: PlaylistImportManager,
        title: String,
        tracks: List<PlaylistImportManager.CsvTrack>,
        destination: PlaylistImportManager.Destination,
        provider: ImportSourceType? = null,
        sourceYouTubePlaylistId: String? = null,
        coverUrl: String? = null,
        onStateUpdate: (ImportProgressState) -> Unit,
    ): Result<ImportProgressState.Completed> {
        return try {
            if (tracks.isEmpty()) {
                val failure =
                    ImportProgressState.Failed(
                        message = "",
                        errorKey = ImportErrorKey.NoTracksToImport,
                    )
                onStateUpdate(failure)
                return Result.failure(ImportException(ImportErrorKey.NoTracksToImport))
            }

            onStateUpdate(
                ImportProgressState.ResolvingTracks(
                    resolved = 0,
                    total = tracks.size,
                    currentTrackTitle = tracks.firstOrNull()?.title.orEmpty(),
                    currentTrackArtist = tracks.firstOrNull()?.artist.orEmpty(),
                ),
            )

            val matches =
                manager.resolveImportTracks(tracks, destination, provider) { completed, total, currentTrack ->
                    onStateUpdate(
                        ImportProgressState.ResolvingTracks(
                            resolved = completed,
                            total = total,
                            currentTrackTitle = currentTrack?.title.orEmpty(),
                            currentTrackArtist = currentTrack?.artist.orEmpty(),
                        ),
                    )
                }

            val resolvedSongs = matches.map { it.second }

            val unresolvedTracks = unresolvedTracks(tracks, matches)

            if (resolvedSongs.isEmpty()) {
                val failure =
                    ImportProgressState.Failed(
                        message = "",
                        errorKey = ImportErrorKey.NoLibraryMatches,
                    )
                onStateUpdate(failure)
                return Result.failure(ImportException(ImportErrorKey.NoLibraryMatches))
            }

            onStateUpdate(ImportProgressState.SavingToLibrary(0, resolvedSongs.size))

            val importResult =
                manager.importResolvedTracks(
                    name = title,
                    matches = matches,
                    destination = destination,
                    provider = provider,
                    sourceYouTubePlaylistId = sourceYouTubePlaylistId,
                    coverUrl = coverUrl,
                ) { imported, total, _ ->
                    onStateUpdate(ImportProgressState.SavingToLibrary(imported, total))
                }

            val finalResult = importResult.getOrThrow()
            val destinationName =
                when (destination) {
                    is PlaylistImportManager.Destination.EXISTING -> destination.playlist.name
                    PlaylistImportManager.Destination.NewLocal -> title
                    PlaylistImportManager.Destination.NewSynced -> title
                    PlaylistImportManager.Destination.Favorites -> title
                }

            val completed =
                ImportProgressState.Completed(
                    playlistTitle = title,
                    totalSourceTracks = tracks.size,
                    resolvedTracks = resolvedSongs.size,
                    importedTracks = finalResult.importedSongCount,
                    destinationName = destinationName,
                    unresolvedTracks = unresolvedTracks,
                )
            onStateUpdate(completed)
            Result.success(completed)
        } catch (e: CancellationException) {
            (e as? PlaylistImportManager.CancelledImportException)?.let {
                onStateUpdate(ImportProgressState.Cancelled(it.importedSongCount, it.playlist.name))
            }
            throw e
        } catch (e: Exception) {
            val failure =
                ImportProgressState.Failed(
                    message = "",
                    cause = e,
                    errorKey = (e as? ImportException)?.errorKey ?: ImportErrorKey.Generic,
                )
            onStateUpdate(failure)
            Result.failure(e)
        }
    }

    fun unresolvedTracks(
        tracks: List<PlaylistImportManager.CsvTrack>,
        matches: List<Pair<PlaylistImportManager.CsvTrack, SongItem>>,
    ): List<PlaylistImportManager.CsvTrack> {
        val remainingMatches = matches.groupingBy { it.first }.eachCount().toMutableMap()
        return tracks.filter { track ->
            val remaining = remainingMatches[track] ?: 0
            if (remaining > 0) remainingMatches[track] = remaining - 1
            remaining == 0
        }
    }
}

class ImportException(
    val errorKey: ImportErrorKey,
    cause: Throwable? = null,
) : Exception(errorKey.name, cause)
