package com.metrolist.shared.state

import com.metrolist.innertubex.models.YouTubeClient
import com.metrolist.shared.api.YouTubeRepository
import com.metrolist.shared.auth.YouTubeSyncState
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.entities.ArtistEntity
import com.metrolist.shared.db.entities.PodcastEntity
import com.metrolist.shared.db.entities.SetVideoIdEntity
import com.metrolist.shared.db.entities.Song
import com.metrolist.shared.db.entities.SongArtistMap
import com.metrolist.shared.db.entities.SongEntity
import com.metrolist.shared.db.entities.isEpisodeComplete
import com.metrolist.shared.db.syncRemoteLibraryItems
import com.metrolist.shared.db.withDatabaseTransaction
import com.metrolist.shared.model.EpisodeItem
import com.metrolist.shared.model.PodcastItem
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.isPodcast
import com.metrolist.shared.model.toSongItem
import com.metrolist.shared.playback.PLAYBACK_CHECKPOINT_INTERVAL_MS
import com.metrolist.shared.playlist.LibraryBookmarkMutations
import com.metrolist.shared.playlist.LibraryBookmarkSnapshot
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.youtube.logging.YtLogger
import io.ktor.http.isSuccess
import kotlin.time.Clock
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import org.koin.mp.KoinPlatform

val contentCountryCodes: Set<String> =
    setOf(
        "AE",
        "AM",
        "AR",
        "AT",
        "AU",
        "AZ",
        "BA",
        "BD",
        "BE",
        "BG",
        "BH",
        "BO",
        "BR",
        "BY",
        "CA",
        "CH",
        "CL",
        "CO",
        "CR",
        "CY",
        "CZ",
        "DE",
        "DK",
        "DO",
        "DZ",
        "EC",
        "EE",
        "EG",
        "ES",
        "FI",
        "FR",
        "GB",
        "GE",
        "GH",
        "GR",
        "GT",
        "HK",
        "HN",
        "HR",
        "HU",
        "ID",
        "IE",
        "IL",
        "IN",
        "IQ",
        "IS",
        "IT",
        "JM",
        "JO",
        "JP",
        "KE",
        "KH",
        "KR",
        "KW",
        "KZ",
        "LA",
        "LB",
        "LI",
        "LK",
        "LT",
        "LU",
        "LV",
        "LY",
        "MA",
        "MD",
        "ME",
        "MK",
        "MT",
        "MX",
        "MY",
        "NG",
        "NI",
        "NL",
        "NO",
        "NP",
        "NZ",
        "OM",
        "PA",
        "PE",
        "PG",
        "PH",
        "PK",
        "PL",
        "PR",
        "PT",
        "PY",
        "QA",
        "RO",
        "RS",
        "RU",
        "SA",
        "SE",
        "SG",
        "SI",
        "SK",
        "SN",
        "SV",
        "TH",
        "TN",
        "TR",
        "TW",
        "TZ",
        "UA",
        "UG",
        "US",
        "UY",
        "VE",
        "VN",
        "YE",
        "ZA",
        "ZW",
    )

// Language tags YouTube accepts as hl; InnerTube answers 400 for any other tag (#5150).
internal val youTubeLanguageTags: Set<String> =
    setOf(
        "af",
        "af-ZA",
        "am",
        "am-ET",
        "ar",
        "ar-EG",
        "as",
        "as-IN",
        "az",
        "be",
        "be-BY",
        "bg",
        "bg-BG",
        "bn",
        "bn-BD",
        "bs",
        "ca",
        "ca-ES",
        "cs",
        "cs-CZ",
        "da",
        "da-DK",
        "de",
        "de-DE",
        "el",
        "el-GR",
        "en",
        "en-AU",
        "en-GB",
        "en-IN",
        "en-US",
        "es",
        "es-419",
        "es-AR",
        "es-BO",
        "es-CL",
        "es-CO",
        "es-CR",
        "es-DO",
        "es-EC",
        "es-ES",
        "es-GT",
        "es-HN",
        "es-MX",
        "es-NI",
        "es-PA",
        "es-PE",
        "es-PR",
        "es-PY",
        "es-SV",
        "es-US",
        "es-UY",
        "es-VE",
        "et",
        "et-EE",
        "eu",
        "eu-ES",
        "fa",
        "fa-IR",
        "fi",
        "fi-FI",
        "fil",
        "fil-PH",
        "fr",
        "fr-CA",
        "fr-FR",
        "gl",
        "gl-ES",
        "gu",
        "gu-IN",
        "he",
        "he-IL",
        "hi",
        "hi-IN",
        "hr",
        "hr-HR",
        "hu",
        "hu-HU",
        "hy",
        "hy-AM",
        "id",
        "id-ID",
        "in",
        "is",
        "is-IS",
        "it",
        "it-IT",
        "iw",
        "ja",
        "ja-JP",
        "ka",
        "ka-GE",
        "kk",
        "kk-Cyrl-KZ",
        "kk-KZ",
        "km",
        "km-KH",
        "kn",
        "kn-IN",
        "ko",
        "ko-KR",
        "ky",
        "ky-KG",
        "lo",
        "lo-LA",
        "lt",
        "lt-LT",
        "lv",
        "lv-LV",
        "mk",
        "mk-MK",
        "ml",
        "ml-IN",
        "mn",
        "mn-MN",
        "mo",
        "mr",
        "mr-IN",
        "ms",
        "ms-MY",
        "my",
        "my-MM",
        "nb",
        "nb-NO",
        "ne",
        "ne-NP",
        "nl",
        "nl-NL",
        "no",
        "or",
        "or-IN",
        "pa",
        "pl",
        "pl-PL",
        "pt",
        "pt-BR",
        "pt-PT",
        "ro",
        "ro-RO",
        "ru",
        "ru-RU",
        "si",
        "si-LK",
        "sk",
        "sk-SK",
        "sl",
        "sl-SI",
        "sq",
        "sq-AL",
        "sr",
        "sr-Cyrl",
        "sr-Cyrl-RS",
        "sr-Latn",
        "sr-Latn-RS",
        "sv",
        "sv-SE",
        "sw",
        "sw-TZ",
        "ta",
        "ta-IN",
        "te",
        "te-IN",
        "th",
        "th-TH",
        "tl",
        "tr",
        "tr-TR",
        "uk",
        "uk-UA",
        "ur",
        "ur-PK",
        "uz",
        "vi",
        "vi-VN",
        "zh",
        "zh-CN",
        "zh-Hans",
        "zh-Hans-CN",
        "zh-Hant",
        "zh-Hant-HK",
        "zh-Hant-TW",
        "zh-HK",
        "zh-TW",
        "zu",
        "zu-ZA",
    )

internal expect val platformCountryCodes: Set<String>

internal expect val platformContentLanguageCodes: Set<String>

// Maps legacy codes such as iw to the tag the platform and bundled resources use.
internal expect fun canonicalLanguageTag(tag: String): String

object EpisodeListeningState {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val progress by lazy {
        KoinPlatform
            .getKoin()
            .get<MusicDatabase>()
            .dao()
            .episodeListeningProgress()
            .map { rows -> rows.filter { it.hasStarted }.associateBy { it.id } }
            .distinctUntilChanged()
            .stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptyMap())
    }
}

object PodcastLibrary {
    private val _libraryChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val libraryChanges: SharedFlow<Unit> = _libraryChanges.asSharedFlow()

    suspend fun resumePosition(
        database: MusicDatabase,
        song: SongItem,
        requestedPositionMs: Long? = null,
        durationMs: Long = song.duration?.times(1000L) ?: 0L,
    ): Long {
        if (requestedPositionMs != null || !song.isPodcast) return requestedPositionMs?.coerceAtLeast(0L) ?: 0L
        val stored = database.dao().getSongById(song.id)?.song
        return podcastResumePosition(
            song,
            savedPositionMs = stored?.playbackPosition,
            durationMs = durationMs.takeIf { it > 0L } ?: (stored?.duration?.toLong() ?: 0L) * 1000L,
        )
    }

    suspend fun synchronize(
        database: MusicDatabase,
        podcasts: List<PodcastItem>,
        episodes: List<EpisodeItem>,
    ) {
        val now = Clock.System.now().toLocalDateTime(TimeZone.UTC)
        podcasts.chunked(100).forEach { batch ->
            database.withDatabaseTransaction {
                batch.forEach { podcast ->
                    val existing = database.dao().podcast(podcast.id).first()
                    val updated =
                        existing?.copy(
                            title = podcast.title,
                            author = podcast.author,
                            thumbnailUrl = podcast.thumbnail ?: existing.thumbnailUrl,
                            channelId = podcast.channelId ?: existing.channelId,
                            bookmarkedAt = existing.bookmarkedAt ?: now,
                        ) ?: PodcastEntity(
                            id = podcast.id,
                            title = podcast.title,
                            author = podcast.author,
                            thumbnailUrl = podcast.thumbnail,
                            channelId = podcast.channelId,
                            bookmarkedAt = now,
                        )
                    if (updated != existing) database.dao().upsert(updated)
                }
            }
        }
        episodes.chunked(100).forEach { batch ->
            database.withDatabaseTransaction {
                val existing = database.dao().getSongsByIds(batch.map { it.id }).associateBy { it.id }
                val authors =
                    existing.values
                        .flatMap { it.artists }
                        .associateBy { it.id }
                        .toMutableMap()
                batch.forEach { episode ->
                    upsertEpisode(database, episode.copy(saved = true), now, existing[episode.id], authors)
                }
            }
        }
    }

    suspend fun setEpisodeSaved(
        database: MusicDatabase,
        episode: EpisodeItem,
        saved: Boolean,
        repository: YouTubeRepository = GlobalYouTubeRepository.instance,
    ): Result<EpisodeItem> {
        val result =
            repository.setEpisodeSavedWithToken(
                episodeId = episode.id,
                saved = saved,
                playlistSetVideoId = episode.playlistSetVideoId,
            )
        if (result.isFailure) return Result.failure(result.exceptionOrNull()!!)

        val updated =
            episode.copy(
                saved = saved,
                playlistSetVideoId = if (saved) result.getOrNull() ?: episode.playlistSetVideoId else null,
            )
        val now = Clock.System.now().toLocalDateTime(TimeZone.UTC)
        database.withDatabaseTransaction {
            upsertEpisode(database, updated, if (saved) now else null, database.dao().getSongById(episode.id))
        }
        _libraryChanges.tryEmit(Unit)
        return Result.success(updated)
    }

    suspend fun setPodcastSaved(
        database: MusicDatabase,
        podcast: PodcastItem,
        saved: Boolean,
        repository: YouTubeRepository = GlobalYouTubeRepository.instance,
    ): Result<PodcastItem> {
        if (!repository.setPodcastSaved(podcast.id, saved)) {
            return Result.failure(IllegalStateException("Unable to update saved podcast"))
        }

        val existing = database.dao().podcast(podcast.id).first()
        val now = Clock.System.now().toLocalDateTime(TimeZone.UTC)
        if (existing != null) {
            database.dao().upsert(
                existing.copy(
                    title = podcast.title,
                    author = podcast.author,
                    thumbnailUrl = podcast.thumbnail ?: existing.thumbnailUrl,
                    channelId = podcast.channelId ?: existing.channelId,
                    bookmarkedAt = if (saved) existing.bookmarkedAt ?: now else null,
                    lastUpdateTime = now,
                ),
            )
        } else if (saved) {
            database.dao().upsert(
                PodcastEntity(
                    id = podcast.id,
                    title = podcast.title,
                    author = podcast.author,
                    thumbnailUrl = podcast.thumbnail,
                    channelId = podcast.channelId,
                    bookmarkedAt = now,
                ),
            )
        }
        _libraryChanges.tryEmit(Unit)
        return Result.success(podcast)
    }

    suspend fun updatePlaybackPosition(
        database: MusicDatabase,
        song: SongItem,
        positionMs: Long,
        durationMs: Long = song.duration?.times(1000L) ?: 0L,
        updateMetadata: Boolean = true,
    ) {
        if (!updateMetadata && database.dao().updatePlaybackPosition(song.id, positionMs) > 0) return
        database.withDatabaseTransaction {
            val existing = database.dao().getSongById(song.id)?.song
            database.dao().upsert(
                existing?.copy(
                    title = song.title,
                    duration = durationMs.takeIf { it > 0L }?.div(1000L)?.toInt() ?: existing.duration,
                    thumbnailUrl = song.thumbnail ?: existing.thumbnailUrl,
                    albumId = song.podcastId ?: song.album?.id ?: existing.albumId,
                    albumName = song.album?.name ?: existing.albumName,
                    isEpisode = true,
                    playbackPosition = positionMs,
                ) ?: SongEntity(
                    id = song.id,
                    title = song.title,
                    duration = durationMs.takeIf { it > 0L }?.div(1000L)?.toInt() ?: -1,
                    thumbnailUrl = song.thumbnail,
                    albumId = song.podcastId ?: song.album?.id,
                    albumName = song.album?.name,
                    isEpisode = true,
                    playbackPosition = positionMs,
                ),
            )
        }
    }

    private suspend fun upsertEpisode(
        database: MusicDatabase,
        episode: EpisodeItem,
        inLibrary: LocalDateTime?,
        existingSong: Song?,
        authors: MutableMap<String, ArtistEntity> = mutableMapOf(),
    ) {
        val existing = existingSong?.song
        val duration = episode.duration?.takeIf { it > 0L } ?: existing?.duration?.takeIf { it > 0 }?.toLong()
        val accountPosition =
            if (episode.playbackPositionMs != null || (episode.playbackProgressPercent != null && duration != null)) {
                podcastResumePosition(episode.toSongItem(), null, durationMs = (duration ?: 0L) * 1000L)
            } else {
                null
            }
        val song =
            existing?.copy(
                title = episode.title,
                duration = episode.duration?.toInt() ?: existing.duration,
                thumbnailUrl = episode.thumbnail ?: existing.thumbnailUrl,
                albumId = episode.podcastId ?: existing.albumId,
                albumName = episode.author?.name ?: existing.albumName,
                inLibrary = inLibrary?.let { existing.inLibrary ?: it },
                isEpisode = true,
                playbackPosition = existing.playbackPosition ?: accountPosition,
            ) ?: SongEntity(
                id = episode.id,
                title = episode.title,
                duration = episode.duration?.toInt() ?: -1,
                thumbnailUrl = episode.thumbnail,
                albumId = episode.podcastId,
                albumName = episode.author?.name,
                inLibrary = inLibrary,
                isEpisode = true,
                playbackPosition = accountPosition,
            )
        if (song != existing) database.dao().upsert(song)

        episode.author?.let { author ->
            val artistId = author.id ?: return@let
            val oldArtist = authors[artistId] ?: database.dao().getArtistById(artistId)
            val artist =
                oldArtist?.copy(
                    name = author.name,
                    thumbnailUrl = author.thumbnail ?: oldArtist.thumbnailUrl,
                    isPodcastChannel = true,
                ) ?: ArtistEntity(
                    id = artistId,
                    name = author.name,
                    thumbnailUrl = author.thumbnail,
                    channelId = artistId,
                    isPodcastChannel = true,
                )
            if (artist != oldArtist) database.dao().upsert(artist)
            authors[artistId] = artist
            val relation = SongArtistMap(episode.id, artistId, 0)
            if (existingSong?.artistMaps?.contains(relation) != true) database.dao().upsert(relation)
        }
        episode.playlistSetVideoId?.let { database.dao().insert(SetVideoIdEntity(episode.id, it)) }
    }
}

/** Called on the player thread; ordered writes may outlive the playback service. */
class PodcastPlaybackProgress(
    private val writerScope: CoroutineScope,
    private val save: suspend (SongItem, Long, Long, Boolean) -> Unit,
    private val onError: (Exception) -> Unit,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private data class Checkpoint(
        val song: SongItem,
        val position: Long,
        val duration: Long,
    )

    private class WriteAttempt(
        val checkpoint: Checkpoint,
    ) {
        val failed = MutableStateFlow(false)
    }

    private var current: Checkpoint? = null
    private var lastAttempt: WriteAttempt? = null
    private var lastWrite = timeSource.markNow()
    private var pendingWrite: Job? = null
    private var wasPlaying = false
    private var savedMetadata: Pair<SongItem, Long>? = null

    fun update(
        song: SongItem?,
        positionMs: Long,
        durationMs: Long,
        playing: Boolean,
    ) {
        if (current?.song?.id != song?.id) {
            flush()
            current = null
            lastAttempt = null
        }
        val previous = current
        current = song?.takeIf { it.isPodcast }?.let { Checkpoint(it, positionMs.coerceAtLeast(0L), durationMs) }
        val checkpoint = current
        val intervalElapsed = lastWrite.elapsedNow().inWholeMilliseconds >= PLAYBACK_CHECKPOINT_INTERVAL_MS
        val retryFailedCheckpoint = lastAttempt?.let { it.checkpoint == checkpoint && it.failed.value } == true
        if (checkpoint != null &&
            (checkpoint.position > 0L || (previous?.position ?: 0L) > 0L || retryFailedCheckpoint) &&
            (!playing || !wasPlaying || intervalElapsed) &&
            (checkpoint != lastAttempt?.checkpoint || intervalElapsed)
        ) {
            flush()
        }
        wasPlaying = playing
    }

    fun flush(force: Boolean = false): Job? {
        val checkpoint = current ?: return pendingWrite
        val previousAttempt = lastAttempt
        if (
            (checkpoint == previousAttempt?.checkpoint && !previousAttempt.failed.value) ||
            (!force && checkpoint.position == 0L && previousAttempt == null)
        ) {
            return pendingWrite
        }
        val attempt = WriteAttempt(checkpoint)
        lastAttempt = attempt
        lastWrite = timeSource.markNow()
        val previousWrite = pendingWrite
        pendingWrite =
            writerScope.launch {
                previousWrite?.join()
                try {
                    val metadata = checkpoint.song to checkpoint.duration
                    save(checkpoint.song, checkpoint.position, checkpoint.duration, metadata != savedMetadata)
                    savedMetadata = metadata
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    attempt.failed.value = true
                    onError(error)
                }
            }
        return pendingWrite
    }
}

fun podcastResumePosition(
    song: SongItem,
    savedPositionMs: Long?,
    durationMs: Long = song.duration?.times(1000L) ?: 0L,
    requestedPositionMs: Long? = null,
): Long {
    requestedPositionMs?.let { return it.coerceAtLeast(0L) }
    if (!song.isPodcast) return 0L
    val position =
        savedPositionMs?.takeIf { it >= 0L }
            ?: song.playbackPositionMs?.takeIf { it > 0L }
            ?: song.playbackProgressPercent?.takeIf { it in 0..100 && durationMs > 0L }?.let { durationMs * it / 100L }
            ?: 0L
    return if (isEpisodeComplete(position, durationMs)) 0L else position
}

object SongLibraryState {
    private const val TAG = "SongLibraryState"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val inFlight = MutableStateFlow<Set<String>>(emptySet())

    fun canToggle(song: SongItem): Boolean = !song.isLocal && !song.isUploaded && song.podcastId == null

    fun isInLibrary(song: SongItem): Boolean = LibraryBookmarkMutations.choice("song:${song.id}") ?: SongMetadataState.isInLibrary(song)

    fun toggle(song: SongItem) {
        setInLibrary(song, !isInLibrary(song), LibraryBookmarkMutations.capture())
    }

    private fun setInLibrary(
        song: SongItem,
        saved: Boolean,
        snapshot: LibraryBookmarkSnapshot,
    ) {
        while (true) {
            val current = inFlight.value
            if (song.id in current) return
            if (inFlight.compareAndSet(current, current + song.id)) break
        }
        val innerTube = GlobalInnerTube.instance

        fun requireCurrentSession() {
            if (LibraryBookmarkMutations.capture().accountKey != snapshot.accountKey || innerTube.sessionSnapshot() != snapshot.session) {
                throw CancellationException("YouTube session changed")
            }
        }
        scope.launch {
            try {
                LibraryBookmarkMutations.withLock {
                    requireCurrentSession()
                    val token = if (saved) song.libraryAddToken else song.libraryRemoveToken
                    if (innerTube.hasSapCookieAuth(snapshot.session)) {
                        val response =
                            innerTube.feedback(
                                YouTubeClient.WEB_REMIX,
                                listOf(checkNotNull(token) { "Missing library feedback token" }),
                            )
                        check(response.status.isSuccess()) { "Library feedback failed with HTTP ${response.status.value}" }
                    }
                    requireCurrentSession()
                    val database = KoinPlatform.getKoin().get<MusicDatabase>()
                    database.withDatabaseTransaction {
                        requireCurrentSession()
                        database.setSongInLibrary(song, saved, Clock.System.now().toLocalDateTime(TimeZone.UTC))
                        requireCurrentSession()
                    }
                    requireCurrentSession()
                    LibraryBookmarkMutations.record(snapshot.accountKey, "song:${song.id}", saved)
                    YouTubeSyncState.succeeded("song-library:${song.id}")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                YtLogger.e(TAG, "Could not update the library", e)
                if (innerTube.sessionSnapshot() == snapshot.session) {
                    YouTubeSyncState.failed("song-library:${song.id}") {
                        requireCurrentSession()
                        setInLibrary(song, saved, snapshot)
                    }
                }
            } finally {
                inFlight.update { it - song.id }
            }
        }
    }
}

internal suspend fun MusicDatabase.setSongInLibrary(
    song: SongItem,
    saved: Boolean,
    now: LocalDateTime,
) {
    if (saved) syncRemoteLibraryItems(listOf(song), now) else dao().inLibrary(song.id, null)
}

object UploadNotificationState {
    private val _hasNewUploads = MutableStateFlow(Settings.shared.hasNewUploads)
    val hasNewUploads = _hasNewUploads.asStateFlow()

    suspend fun refreshOnAppOpen(repository: YouTubeRepository) {
        val accountKey =
            Settings.shared.accountChannelHandle
                .trim()
                .lowercase()
        if (accountKey.isBlank() || Settings.shared.innerTubeCookie.isBlank()) return
        val currentSongs = repository.getLibraryUploadSongsResult(limit = 500).getOrNull() ?: return
        val currentIds = currentSongs.map { it.id }.distinct()
        if (currentIds.isEmpty()) return
        val knownByAccount =
            runCatching { Json.decodeFromString<Map<String, List<String>>>(Settings.shared.knownUploadIdsJson) }
                .getOrDefault(emptyMap())
                .toMutableMap()
        val knownIds = knownByAccount[accountKey].orEmpty().toSet()
        if (knownIds.isNotEmpty() && currentIds.any { it !in knownIds }) {
            Settings.shared.hasNewUploads = true
            _hasNewUploads.value = true
        }
        knownByAccount[accountKey] = currentIds
        Settings.shared.knownUploadIdsJson = Json.encodeToString(knownByAccount)
    }

    fun markSeen() {
        Settings.shared.hasNewUploads = false
        _hasNewUploads.value = false
    }
}
