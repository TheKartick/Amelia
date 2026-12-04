package com.metrolist.shared.db

import androidx.room3.RoomDatabase
import androidx.room3.immediateTransaction
import androidx.room3.useWriterConnection
import androidx.room3.withWriteTransaction
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import com.metrolist.shared.api.PlaylistPage
import com.metrolist.shared.api.YouTubeRepository
import com.metrolist.shared.auth.YouTubeSyncState
import com.metrolist.shared.db.entities.AlbumArtistMap
import com.metrolist.shared.db.entities.AlbumEntity
import com.metrolist.shared.db.entities.ArtistEntity
import com.metrolist.shared.db.entities.PlaylistEntity
import com.metrolist.shared.db.entities.PlaylistSongMap
import com.metrolist.shared.db.entities.SongAlbumMap
import com.metrolist.shared.db.entities.SongArtistMap
import com.metrolist.shared.db.entities.SongEntity
import com.metrolist.shared.db.entities.toPlaylistItem
import com.metrolist.shared.db.entities.toSongItem
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.database_downgrade
import com.metrolist.shared.model.AlbumItem
import com.metrolist.shared.model.AlbumPage
import com.metrolist.shared.model.ArtistItem
import com.metrolist.shared.model.BrowseItem
import com.metrolist.shared.model.BuiltinPlaylist
import com.metrolist.shared.model.EpisodeItem
import com.metrolist.shared.model.PlaylistItem
import com.metrolist.shared.model.PodcastItem
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.YTItem
import com.metrolist.shared.model.artworkExplicitness
import com.metrolist.shared.model.canEdit
import com.metrolist.shared.model.isEditablePlaylistId
import com.metrolist.shared.model.isSyncablePlaylistId
import com.metrolist.shared.model.parseDisplayCount
import com.metrolist.shared.playlist.LibraryDeletionTracker
import com.metrolist.shared.playlist.PlaylistChanges
import com.metrolist.shared.utils.getCurrentTimeMillis
import com.metrolist.shared.youtube.logging.YtLogger
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jetbrains.compose.resources.getString

internal val MIGRATION_58_59_SQL =
    buildList {
        add("CREATE TEMP TABLE boolean_defaults_song AS SELECT * FROM `song`")
        add("CREATE TEMP TABLE boolean_defaults_artist AS SELECT * FROM `artist`")
        add("CREATE TEMP TABLE boolean_defaults_album AS SELECT * FROM `album`")
        add("CREATE TEMP TABLE boolean_defaults_playlist AS SELECT * FROM `playlist`")
        add("CREATE TEMP TABLE boolean_defaults_lyrics AS SELECT * FROM `lyrics`")
        add("CREATE TEMP TABLE boolean_defaults_event AS SELECT * FROM `event`")
        add("CREATE TEMP TABLE boolean_defaults_song_artist_map AS SELECT * FROM `song_artist_map`")
        add("CREATE TEMP TABLE boolean_defaults_song_album_map AS SELECT * FROM `song_album_map`")
        add("CREATE TEMP TABLE boolean_defaults_album_artist_map AS SELECT * FROM `album_artist_map`")
        add("CREATE TEMP TABLE boolean_defaults_playlist_song_map AS SELECT * FROM `playlist_song_map`")
        add("CREATE TEMP TABLE boolean_defaults_import_track_match AS SELECT * FROM `import_track_match`")
        add("CREATE TEMP TABLE boolean_defaults_related_song_map AS SELECT * FROM `related_song_map`")
        add("CREATE TEMP TABLE boolean_defaults_history_snapshot AS SELECT * FROM `history_snapshot`")
        add("CREATE TEMP TABLE boolean_defaults_history_provenance AS SELECT * FROM `history_provenance`")
        add("CREATE TEMP TABLE boolean_defaults_sequence AS SELECT * FROM sqlite_sequence WHERE name = 'event'")
        add("DELETE FROM `song_artist_map`")
        add("DELETE FROM `song_album_map`")
        add("DELETE FROM `album_artist_map`")
        add("DELETE FROM `playlist_song_map`")
        add("DELETE FROM `import_track_match`")
        add("DELETE FROM `related_song_map`")
        add("DELETE FROM `history_snapshot`")
        add("DELETE FROM `history_provenance`")
        add("DROP TABLE `song`")
        add(
            """CREATE TABLE IF NOT EXISTS `song` (`id` TEXT NOT NULL, `title` TEXT NOT NULL, `customTitle` TEXT DEFAULT NULL, `customArtist` TEXT DEFAULT NULL, `duration` INTEGER NOT NULL, `thumbnailUrl` TEXT, `albumId` TEXT, `albumName` TEXT, `explicit` INTEGER NOT NULL DEFAULT 0, `year` INTEGER, `date` INTEGER, `dateModified` INTEGER, `liked` INTEGER NOT NULL, `likedDate` INTEGER, `totalPlayTime` INTEGER NOT NULL, `inLibrary` INTEGER, `dateDownload` INTEGER, `isLocal` INTEGER NOT NULL DEFAULT 0, `libraryAddToken` TEXT, `libraryRemoveToken` TEXT, `lyricsOffset` INTEGER NOT NULL DEFAULT 0, `romanizeLyrics` INTEGER NOT NULL DEFAULT 1, `isDownloaded` INTEGER NOT NULL DEFAULT 0, `isUploaded` INTEGER NOT NULL DEFAULT 0, `isVideo` INTEGER NOT NULL DEFAULT 0, `isEpisode` INTEGER NOT NULL DEFAULT 0, `playbackPosition` INTEGER DEFAULT NULL, `uploadEntityId` TEXT DEFAULT NULL, `isCached` INTEGER NOT NULL DEFAULT 0, `explicitness` INTEGER DEFAULT NULL, PRIMARY KEY(`id`))""",
        )
        add(
            "INSERT INTO `song` (`id`, `title`, `customTitle`, `customArtist`, `duration`, `thumbnailUrl`, `albumId`, `albumName`, `explicit`, `year`, `date`, `dateModified`, `liked`, `likedDate`, `totalPlayTime`, `inLibrary`, `dateDownload`, `isLocal`, `libraryAddToken`, `libraryRemoveToken`, `lyricsOffset`, `romanizeLyrics`, `isDownloaded`, `isUploaded`, `isVideo`, `isEpisode`, `playbackPosition`, `uploadEntityId`, `isCached`, `explicitness`) SELECT `id`, `title`, `customTitle`, `customArtist`, `duration`, `thumbnailUrl`, `albumId`, `albumName`, CASE `explicit` WHEN 'true' THEN 1 WHEN 'false' THEN 0 ELSE `explicit` END, `year`, `date`, `dateModified`, `liked`, `likedDate`, `totalPlayTime`, `inLibrary`, `dateDownload`, CASE `isLocal` WHEN 'true' THEN 1 WHEN 'false' THEN 0 ELSE `isLocal` END, `libraryAddToken`, `libraryRemoveToken`, `lyricsOffset`, CASE `romanizeLyrics` WHEN 'true' THEN 1 WHEN 'false' THEN 0 ELSE `romanizeLyrics` END, CASE `isDownloaded` WHEN 'true' THEN 1 WHEN 'false' THEN 0 ELSE `isDownloaded` END, CASE `isUploaded` WHEN 'true' THEN 1 WHEN 'false' THEN 0 ELSE `isUploaded` END, CASE `isVideo` WHEN 'true' THEN 1 WHEN 'false' THEN 0 ELSE `isVideo` END, CASE `isEpisode` WHEN 'true' THEN 1 WHEN 'false' THEN 0 ELSE `isEpisode` END, `playbackPosition`, `uploadEntityId`, CASE `isCached` WHEN 'true' THEN 1 WHEN 'false' THEN 0 ELSE `isCached` END, `explicitness` FROM boolean_defaults_song",
        )
        add("""CREATE INDEX IF NOT EXISTS `index_song_albumId` ON `song` (`albumId`)""")
        add("DROP TABLE `artist`")
        add(
            """CREATE TABLE IF NOT EXISTS `artist` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `thumbnailUrl` TEXT, `channelId` TEXT, `lastUpdateTime` INTEGER NOT NULL, `bookmarkedAt` INTEGER, `isLocal` INTEGER NOT NULL DEFAULT 0, `isPodcastChannel` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))""",
        )
        add(
            "INSERT INTO `artist` (`id`, `name`, `thumbnailUrl`, `channelId`, `lastUpdateTime`, `bookmarkedAt`, `isLocal`, `isPodcastChannel`) SELECT `id`, `name`, `thumbnailUrl`, `channelId`, `lastUpdateTime`, `bookmarkedAt`, CASE `isLocal` WHEN 'true' THEN 1 WHEN 'false' THEN 0 ELSE `isLocal` END, CASE `isPodcastChannel` WHEN 'true' THEN 1 WHEN 'false' THEN 0 ELSE `isPodcastChannel` END FROM boolean_defaults_artist",
        )
        add("DROP TABLE `album`")
        add(
            """CREATE TABLE IF NOT EXISTS `album` (`id` TEXT NOT NULL, `playlistId` TEXT, `title` TEXT NOT NULL, `year` INTEGER, `thumbnailUrl` TEXT, `themeColor` INTEGER, `songCount` INTEGER NOT NULL, `duration` INTEGER NOT NULL, `explicit` INTEGER NOT NULL DEFAULT 0, `lastUpdateTime` INTEGER NOT NULL, `bookmarkedAt` INTEGER, `likedDate` INTEGER, `inLibrary` INTEGER, `isLocal` INTEGER NOT NULL DEFAULT 0, `isUploaded` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))""",
        )
        add(
            "INSERT INTO `album` (`id`, `playlistId`, `title`, `year`, `thumbnailUrl`, `themeColor`, `songCount`, `duration`, `explicit`, `lastUpdateTime`, `bookmarkedAt`, `likedDate`, `inLibrary`, `isLocal`, `isUploaded`) SELECT `id`, `playlistId`, `title`, `year`, `thumbnailUrl`, `themeColor`, `songCount`, `duration`, CASE `explicit` WHEN 'true' THEN 1 WHEN 'false' THEN 0 ELSE `explicit` END, `lastUpdateTime`, `bookmarkedAt`, `likedDate`, `inLibrary`, CASE `isLocal` WHEN 'true' THEN 1 WHEN 'false' THEN 0 ELSE `isLocal` END, CASE `isUploaded` WHEN 'true' THEN 1 WHEN 'false' THEN 0 ELSE `isUploaded` END FROM boolean_defaults_album",
        )
        add("DROP TABLE `playlist`")
        add(
            """CREATE TABLE IF NOT EXISTS `playlist` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `browseId` TEXT, `createdAt` INTEGER, `lastUpdateTime` INTEGER, `isEditable` INTEGER NOT NULL DEFAULT 1, `bookmarkedAt` INTEGER, `remoteSongCount` INTEGER, `playEndpointParams` TEXT, `thumbnailUrl` TEXT, `shuffleEndpointParams` TEXT, `radioEndpointParams` TEXT, `isLocal` INTEGER NOT NULL DEFAULT 0, `isAutoSync` INTEGER NOT NULL DEFAULT 0, `description` TEXT, `customThumbnailUrl` TEXT, PRIMARY KEY(`id`))""",
        )
        add(
            "INSERT INTO `playlist` (`id`, `name`, `browseId`, `createdAt`, `lastUpdateTime`, `isEditable`, `bookmarkedAt`, `remoteSongCount`, `playEndpointParams`, `thumbnailUrl`, `shuffleEndpointParams`, `radioEndpointParams`, `isLocal`, `isAutoSync`, `description`, `customThumbnailUrl`) SELECT `id`, `name`, `browseId`, `createdAt`, `lastUpdateTime`, CASE `isEditable` WHEN 'true' THEN 1 WHEN 'false' THEN 0 ELSE `isEditable` END, `bookmarkedAt`, `remoteSongCount`, `playEndpointParams`, `thumbnailUrl`, `shuffleEndpointParams`, `radioEndpointParams`, CASE `isLocal` WHEN 'true' THEN 1 WHEN 'false' THEN 0 ELSE `isLocal` END, CASE `isAutoSync` WHEN 'true' THEN 1 WHEN 'false' THEN 0 ELSE `isAutoSync` END, `description`, `customThumbnailUrl` FROM boolean_defaults_playlist",
        )
        add("""CREATE INDEX IF NOT EXISTS `index_playlist_browseId` ON `playlist` (`browseId`)""")
        add("DROP TABLE `lyrics`")
        add(
            """CREATE TABLE IF NOT EXISTS `lyrics` (`id` TEXT NOT NULL, `lyrics` TEXT NOT NULL, `provider` TEXT NOT NULL DEFAULT 'Unknown', `translatedLyrics` TEXT NOT NULL DEFAULT '', `translationLanguage` TEXT NOT NULL DEFAULT '', `translationMode` TEXT NOT NULL DEFAULT '', `translationSourceHash` TEXT NOT NULL DEFAULT '', `translationConfigKey` TEXT NOT NULL DEFAULT '', `translationNotNeeded` INTEGER NOT NULL DEFAULT 0, `offsetMs` INTEGER NOT NULL DEFAULT 0, `isUserSelected` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`id`))""",
        )
        add(
            "INSERT INTO `lyrics` (`id`, `lyrics`, `provider`, `translatedLyrics`, `translationLanguage`, `translationMode`, `translationSourceHash`, `translationConfigKey`, `translationNotNeeded`, `offsetMs`, `isUserSelected`) SELECT `id`, `lyrics`, `provider`, `translatedLyrics`, `translationLanguage`, `translationMode`, `translationSourceHash`, `translationConfigKey`, CASE `translationNotNeeded` WHEN 'true' THEN 1 WHEN 'false' THEN 0 ELSE `translationNotNeeded` END, `offsetMs`, CASE `isUserSelected` WHEN 'true' THEN 1 WHEN 'false' THEN 0 ELSE `isUserSelected` END FROM boolean_defaults_lyrics",
        )
        add("DROP TABLE `event`")
        add(
            """CREATE TABLE IF NOT EXISTS `event` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `songId` TEXT NOT NULL, `timestamp` INTEGER NOT NULL, `playTime` INTEGER NOT NULL, `playTimeKnown` INTEGER NOT NULL DEFAULT 1, `source` TEXT NOT NULL DEFAULT 'LOCAL', `remoteFeedbackToken` TEXT, `remoteSynced` INTEGER NOT NULL DEFAULT 0, FOREIGN KEY(`songId`) REFERENCES `song`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )""",
        )
        add(
            "INSERT INTO `event` (`id`, `songId`, `timestamp`, `playTime`, `playTimeKnown`, `source`, `remoteFeedbackToken`, `remoteSynced`) SELECT `id`, `songId`, `timestamp`, `playTime`, `playTimeKnown`, `source`, `remoteFeedbackToken`, CASE `remoteSynced` WHEN 'true' THEN 1 WHEN 'false' THEN 0 ELSE `remoteSynced` END FROM boolean_defaults_event",
        )
        add("""CREATE UNIQUE INDEX IF NOT EXISTS `index_event_remoteFeedbackToken` ON `event` (`remoteFeedbackToken`)""")
        add("""CREATE INDEX IF NOT EXISTS `index_event_timestamp` ON `event` (`timestamp`)""")
        add("""CREATE INDEX IF NOT EXISTS `index_event_songId` ON `event` (`songId`)""")
        add("UPDATE sqlite_sequence SET seq = MAX(seq, COALESCE((SELECT seq FROM boolean_defaults_sequence), seq)) WHERE name = 'event'")
        add("INSERT INTO `song_artist_map` SELECT * FROM boolean_defaults_song_artist_map")
        add("INSERT INTO `song_album_map` SELECT * FROM boolean_defaults_song_album_map")
        add("INSERT INTO `album_artist_map` SELECT * FROM boolean_defaults_album_artist_map")
        add("INSERT INTO `playlist_song_map` SELECT * FROM boolean_defaults_playlist_song_map")
        add("INSERT INTO `import_track_match` SELECT * FROM boolean_defaults_import_track_match")
        add("INSERT INTO `related_song_map` SELECT * FROM boolean_defaults_related_song_map")
        add("INSERT INTO `history_snapshot` SELECT * FROM boolean_defaults_history_snapshot")
        add("INSERT INTO `history_provenance` SELECT * FROM boolean_defaults_history_provenance")
        add("DROP TABLE boolean_defaults_song")
        add("DROP TABLE boolean_defaults_artist")
        add("DROP TABLE boolean_defaults_album")
        add("DROP TABLE boolean_defaults_playlist")
        add("DROP TABLE boolean_defaults_lyrics")
        add("DROP TABLE boolean_defaults_event")
        add("DROP TABLE boolean_defaults_song_artist_map")
        add("DROP TABLE boolean_defaults_song_album_map")
        add("DROP TABLE boolean_defaults_album_artist_map")
        add("DROP TABLE boolean_defaults_playlist_song_map")
        add("DROP TABLE boolean_defaults_import_track_match")
        add("DROP TABLE boolean_defaults_related_song_map")
        add("DROP TABLE boolean_defaults_history_snapshot")
        add("DROP TABLE boolean_defaults_history_provenance")
        add("DROP TABLE boolean_defaults_sequence")
    }

class DatabaseDowngradeException(
    val databaseVersion: Int,
    val supportedVersion: Int,
) : IllegalStateException(runBlocking { getString(Res.string.database_downgrade) })

fun checkDatabaseVersion(version: Int) {
    if (version > DATABASE_VERSION) throw DatabaseDowngradeException(version, DATABASE_VERSION)
}

suspend fun <R> MusicDatabase.withDatabaseTransaction(block: suspend () -> R): R = withWriteTransaction { block() }

internal val PROTECT_LEGACY_LYRICS_SQL =
    """
    UPDATE lyrics SET isLegacyProtected = 1
    WHERE trim(lyrics) != '' AND lyrics NOT IN ('LYRICS_NOT_FOUND', 'LYRICS_NOT_FOUND_V2')
      AND provider NOT IN ('LYRICS_NOT_FOUND', 'LYRICS_NOT_FOUND_V2')
    """.trimIndent()

internal object LegacyUserLyricsRecovery : RoomDatabase.Callback() {
    override suspend fun onOpen(connection: SQLiteConnection) {
        connection.recoverLegacyUserLyrics()
    }
}

internal fun SQLiteConnection.recoverLegacyUserLyrics() {
    // Run on open too, because schema 65 installs can still contain v13 Manual rows.
    execSQL(
        """
        UPDATE lyrics
        SET userLyrics = lyrics, lyrics = '', provider = 'Unknown', isUserSelected = 0, isLegacyProtected = 0
        WHERE provider IN ('Manual', 'METROLIST_LOCAL', 'Local')
          AND userLyrics IS NULL AND stashedUserLyrics IS NULL
        """.trimIndent(),
    )
}

fun interface OfflineSongAvailability {
    suspend fun songIds(): Set<String>
}

suspend fun MusicDatabase.preserveKnownPlaylistEditability(
    items: List<YTItem>,
    unresolvedPlaylistEditabilityIds: Set<String>,
): List<YTItem> {
    if (unresolvedPlaylistEditabilityIds.isEmpty()) return items
    val dao = dao()
    return items.map { item ->
        if (
            item is PlaylistItem &&
            item.id in unresolvedPlaylistEditabilityIds &&
            item.id.isEditablePlaylistId() &&
            dao.findPlaylistEntity(item.id)?.isEditable == true
        ) {
            item.copy(isEditable = true)
        } else {
            item
        }
    }
}

suspend fun MusicDatabase.syncRemotePlaylists(
    remotePlaylists: Iterable<PlaylistItem>,
    preserveBookmarkKeys: Set<String> = emptySet(),
) = withDatabaseTransaction {
    val dao = dao()
    val now = Clock.System.now().toLocalDateTime(TimeZone.UTC)
    remotePlaylists.forEach { item ->
        if (LibraryDeletionTracker.isDeleted(item)) return@forEach
        val existingPlaylists = dao.findRemotePlaylistEntities(item.id)
        for (existing in existingPlaylists.ifEmpty { listOf(null) }) {
            val bookmark =
                if ("playlist:${item.id.removePrefix("VL")}" in
                    preserveBookmarkKeys
                ) {
                    existing?.bookmarkedAt
                } else {
                    existing?.bookmarkedAt ?: now
                }
            dao.upsert(
                existing?.copy(
                    name = item.title,
                    browseId = item.id.removePrefix("VL"),
                    thumbnailUrl = item.thumbnail ?: existing.thumbnailUrl,
                    remoteSongCount = parseDisplayCount(item.songCount) ?: existing.remoteSongCount,
                    playEndpointParams = item.playEndpointParams ?: existing.playEndpointParams,
                    radioEndpointParams = item.radioEndpointParams ?: existing.radioEndpointParams,
                    isEditable = item.canEdit,
                    description = item.description ?: existing.description,
                    bookmarkedAt = bookmark,
                ) ?: PlaylistEntity(
                    name = item.title,
                    browseId = item.id.removePrefix("VL"),
                    thumbnailUrl = item.thumbnail,
                    remoteSongCount = parseDisplayCount(item.songCount),
                    playEndpointParams = item.playEndpointParams,
                    radioEndpointParams = item.radioEndpointParams,
                    isEditable = item.canEdit,
                    description = item.description,
                    bookmarkedAt = bookmark,
                ),
            )
        }
    }
}

suspend fun MusicDatabase.cacheRemotePlaylist(
    requestedId: String,
    playlist: PlaylistItem,
    songs: List<SongItem>,
) = withDatabaseTransaction {
    val dao = dao()
    if (LibraryDeletionTracker.isDeleted(playlist) || LibraryDeletionTracker.isDeleted("playlist:${requestedId.removePrefix("VL")}")) {
        return@withDatabaseTransaction
    }
    val existing = dao.findPlaylistEntity(requestedId)
    if (existing != null && existing.browseId == null) return@withDatabaseTransaction
    val entity =
        (existing ?: PlaylistEntity(id = requestedId, name = playlist.title, bookmarkedAt = null)).copy(
            name = playlist.title,
            browseId = (existing?.browseId ?: requestedId).removePrefix("VL"),
            thumbnailUrl = playlist.thumbnail.takeUnless { it == playlist.customThumbnail } ?: existing?.thumbnailUrl,
            isEditable = playlist.canEdit,
            remoteSongCount = songs.size,
            description = playlist.description,
            playEndpointParams = playlist.playEndpointParams,
            radioEndpointParams = playlist.radioEndpointParams,
            remoteHeader = playlist,
            lastUpdateTime = Clock.System.now().toLocalDateTime(TimeZone.UTC),
            isAutoSync = true,
        )
    dao.upsert(entity)
    val existingMappings =
        dao
            .playlistSongs(entity.id)
            .first()
            .map { it.map }
            .toMutableList()
    dao.clearPlaylist(entity.id)
    val existingById = existingMappings.associateBy { it.id }
    val existingBySetVideoId = existingMappings.mapNotNull { m -> m.setVideoId?.let { it to m } }.toMap()
    val matches = mutableMapOf<Int, PlaylistSongMap>()
    val claimed = mutableSetOf<Int>()
    songs.forEachIndexed { index, song ->
        val mapping =
            song.playlistLocalMappingId?.let { id -> existingById[id] }
                ?: song.playlistSetVideoId?.let { token -> existingBySetVideoId[token] }
        if (mapping != null && claimed.add(mapping.id)) matches[index] = mapping
    }
    val unmatchedBySongId = existingMappings.filterNot { it.id in claimed }.groupBy { it.songId }
    songs.indices.filterNot(matches::containsKey).groupBy { songs[it].id }.forEach { (songId, indices) ->
        val old = unmatchedBySongId[songId].orEmpty()
        if (indices.size == old.size) {
            indices.zip(old).forEach { (index, mapping) ->
                val token = songs[index].playlistSetVideoId
                if (token == null || mapping.setVideoId == null || token == mapping.setVideoId) matches[index] = mapping
            }
        }
    }
    dao.upsertHistorySongs(songs)
    songs.forEachIndexed { index, song ->
        val existingMapping = matches[index]
        dao.insert(
            PlaylistSongMap(
                id = existingMapping?.id ?: 0,
                playlistId = entity.id,
                songId = song.id,
                position = index,
                setVideoId = song.playlistSetVideoId,
            ),
        )
    }
    // Adds still waiting to be resent stay listed after the snapshot unless it already contains them.
    val listed = songs.mapTo(HashSet()) { it.id }
    val pending = existingMappings.filter { it.pendingAccountKey != null && it.songId !in listed }
    pending.forEachIndexed { index, mapping -> dao.insert(mapping.copy(position = songs.size + index)) }
    if (pending.isNotEmpty()) dao.update(entity.copy(remoteSongCount = songs.size + pending.size))
}

internal suspend fun MusicDatabase.repairRemotePlaylistMembership(
    repository: YouTubeRepository,
    playlists: List<PlaylistItem>,
    isCurrent: () -> Boolean,
) {
    val dao = dao()
    var complete = true
    for (playlist in playlists.distinctBy { it.id.removePrefix("VL") }) {
        if (!isCurrent()) return
        if (playlist.isLocal || LibraryDeletionTracker.isDeleted(playlist)) continue
        val entity = dao.findPlaylistEntity(playlist.id) ?: continue
        if (entity.isLocal || entity.browseId == null) continue
        val count = dao.localPlaylistSongCount(entity.id)
        val expectedCount = entity.remoteSongCount
        if (expectedCount != null && expectedCount > 0 && count >= expectedCount) continue
        if (expectedCount == 0 && count == 0 && entity.isAutoSync) continue
        try {
            val firstPage = repository.getPlaylistPageData(entity.browseId, applyContentFilters = false)
            val page = repository.completePlaylistPage(firstPage, applyContentFilters = false)
            if (!isCurrent()) return
            if (page.isOffline) continue
            val header = page.sections["header"]?.firstOrNull() as? PlaylistItem ?: continue
            withDatabaseTransaction {
                if (isCurrent() && dao.findPlaylistEntity(entity.id) != null) {
                    cacheRemotePlaylist(entity.id, header, page.songs)
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            complete = false
            YtLogger.e("LibrarySync", "Playlist membership repair failed type=${error::class.simpleName}")
            if (isCurrent()) {
                YouTubeSyncState.failed("playlist-membership") {
                    if (isCurrent()) repairRemotePlaylistMembership(repository, playlists, isCurrent)
                }
            }
        }
    }
    if (complete && isCurrent()) YouTubeSyncState.succeeded("playlist-membership")
}

fun PlaylistEntity.hasCompleteStoredSongs(songs: List<SongItem>): Boolean =
    isLocal || browseId == null ||
        (
            remoteHeader != null && browseId.isSyncablePlaylistId() &&
                remoteSongCount?.let { songs.size >= it && (it > 0 || isAutoSync) } == true &&
                (!isEditable || songs.all { !it.playlistSetVideoId.isNullOrBlank() })
        )

suspend fun MusicDatabase.cachedRemotePlaylistSections(id: String): Map<String, List<YTItem>>? {
    val entity = dao().findPlaylistEntity(id) ?: return null
    if (entity.browseId == null) return null
    val rows = dao().playlistSongs(entity.id).first()
    val songs = rows.map { it.song.toSongItem().copy(playlistSetVideoId = it.map.setVideoId) }
    if (!entity.hasCompleteStoredSongs(songs)) return null
    val header = entity.toPlaylistItem(entity.remoteSongCount ?: songs.size)
    return mapOf("header" to listOf(header), "Tracks" to songs)
}

suspend fun MusicDatabase.refreshStoredPlaylist(
    repository: YouTubeRepository,
    id: String,
) {
    val remoteId = dao().findPlaylistEntity(id)?.browseId ?: id
    val page = loadAndCachePlaylistPage(repository, id)
    check(!page.isOffline) { "Playlist sync requires a connection" }
    PlaylistChanges.notifyChanged(remoteId)
}

suspend fun MusicDatabase.loadAndCachePlaylist(
    repository: YouTubeRepository,
    id: String,
    onFirstPage: suspend (PlaylistPage) -> Unit = {},
): Map<String, List<YTItem>> = loadAndCachePlaylistPage(repository, id, onFirstPage).sections

suspend fun MusicDatabase.loadAndCachePlaylistPage(
    repository: YouTubeRepository,
    id: String,
    onFirstPage: suspend (PlaylistPage) -> Unit = {},
): PlaylistPage {
    val remoteId = dao().findPlaylistEntity(id)?.browseId ?: id
    val firstPage = repository.getPlaylistPageData(remoteId, applyContentFilters = false)
    onFirstPage(firstPage)
    val page = repository.completePlaylistPage(firstPage, applyContentFilters = false)
    val header = checkNotNull(page.sections["header"]?.firstOrNull() as? PlaylistItem)
    if (!page.isOffline) cacheRemotePlaylist(id, header, page.songs)
    return page.copy(sections = page.sections + ("header" to listOf(header)))
}

suspend fun MusicDatabase.removeUnavailableRemotePlaylist(remoteId: String) {
    val normalizedId = remoteId.removePrefix("VL")
    val removed =
        withDatabaseTransaction {
            val dao = dao()
            val matches =
                dao.allPlaylists().first().filter {
                    !it.isLocal && it.browseId?.removePrefix("VL") == normalizedId
                }
            LibraryDeletionTracker.trackDeletedPlaylist(normalizedId)
            matches.forEach {
                dao.clearPlaylist(it.id)
                dao.delete(it)
            }
            matches.isNotEmpty()
        }
    if (removed) PlaylistChanges.notifyChanged(normalizedId)
}

internal suspend fun MusicDatabase.syncRemoteLibraryItems(
    items: List<YTItem>,
    now: LocalDateTime,
    preserveBookmarkKeys: Set<String> = emptySet(),
) {
    useWriterConnection { connection ->
        connection.immediateTransaction {
            val dao = dao()
            val songIds = items.filterIsInstance<SongItem>().map { it.id }.distinct()
            val albumItems = items.filterIsInstance<AlbumItem>()
            val artistIds =
                buildSet {
                    items.filterIsInstance<ArtistItem>().forEach { add(it.id) }
                    items.filterIsInstance<SongItem>().forEach { song ->
                        (song.canonicalArtists ?: song.artists).mapNotNullTo(this) { it.id }
                    }
                    albumItems.forEach { album ->
                        album.artists.forEachIndexed { index, artist ->
                            add(artist.id?.takeIf(String::isNotBlank) ?: "LA:${album.id}:$index")
                        }
                    }
                }
            val songs =
                songIds
                    .chunked(999)
                    .flatMap { dao.songEntitiesByIds(it) }
                    .associateBy { it.id }
                    .toMutableMap()
            val artists =
                artistIds
                    .chunked(999)
                    .flatMap { dao.artistEntitiesByIds(it) }
                    .associateBy { it.id }
                    .toMutableMap()
            val albums =
                albumItems
                    .map { it.id }
                    .distinct()
                    .chunked(999)
                    .flatMap { dao.albumEntitiesByIds(it) }
                    .associateBy { it.id }
                    .toMutableMap()
            val songArtists = mutableListOf<SongArtistMap>()
            val albumArtists = mutableListOf<AlbumArtistMap>()
            for (item in items) {
                when (item) {
                    is PlaylistItem -> {
                        continue
                    }

                    is SongItem -> {
                        val existing = songs[item.id]
                        val bookmark = if ("song:${item.id}" in preserveBookmarkKeys) existing?.inLibrary else existing?.inLibrary ?: now
                        songs[item.id] =
                            existing?.copy(
                                title = item.canonicalTitle ?: item.title,
                                duration = item.duration?.toInt() ?: existing.duration,
                                thumbnailUrl = item.thumbnail ?: existing.thumbnailUrl,
                                albumId = item.album?.id ?: existing.albumId,
                                albumName = item.album?.name ?: existing.albumName,
                                explicit = item.isExplicit,
                                explicitness = item.artworkExplicitness,
                                inLibrary = bookmark,
                                libraryAddToken = item.libraryAddToken,
                                libraryRemoveToken = item.libraryRemoveToken,
                                isUploaded = existing.isUploaded || item.isUploaded,
                                isLocal = item.isLocal,
                                uploadEntityId = item.uploadEntityId ?: existing.uploadEntityId,
                            ) ?: SongEntity(
                                id = item.id,
                                title = item.canonicalTitle ?: item.title,
                                duration = item.duration?.toInt() ?: -1,
                                thumbnailUrl = item.thumbnail,
                                albumId = item.album?.id,
                                albumName = item.album?.name,
                                explicit = item.isExplicit,
                                explicitness = item.artworkExplicitness,
                                inLibrary = bookmark,
                                libraryAddToken = item.libraryAddToken,
                                libraryRemoveToken = item.libraryRemoveToken,
                                isUploaded = item.isUploaded,
                                isLocal = item.isLocal,
                                uploadEntityId = item.uploadEntityId,
                            )
                        (item.canonicalArtists ?: item.artists).forEachIndexed { index, artist ->
                            val artistId = artist.id ?: return@forEachIndexed
                            val old = artists[artistId]
                            artists[artistId] =
                                old?.copy(name = artist.name, thumbnailUrl = artist.thumbnail ?: old.thumbnailUrl)
                                    ?: ArtistEntity(artistId, artist.name, artist.thumbnail)
                            songArtists += SongArtistMap(item.id, artistId, index)
                        }
                    }

                    is ArtistItem -> {
                        val old = artists[item.id]
                        artists[item.id] =
                            old?.copy(
                                name = item.title,
                                thumbnailUrl = item.thumbnail ?: old.thumbnailUrl,
                                bookmarkedAt =
                                    old.bookmarkedAt ?: now,
                            )
                                ?: ArtistEntity(item.id, item.title, item.thumbnail, bookmarkedAt = now)
                    }

                    is AlbumItem -> {
                        val old = albums[item.id]
                        val bookmark = if ("album:${item.id}" in preserveBookmarkKeys) old?.bookmarkedAt else old?.bookmarkedAt ?: now
                        albums[item.id] =
                            old?.copy(
                                playlistId = item.playlistId ?: old.playlistId,
                                title = item.title,
                                year = item.year?.toIntOrNull() ?: old.year,
                                thumbnailUrl = item.thumbnail ?: old.thumbnailUrl,
                                explicit = item.isExplicit,
                                bookmarkedAt = bookmark,
                            ) ?: AlbumEntity(
                                id = item.id,
                                playlistId = item.playlistId,
                                title = item.title,
                                year = item.year?.toIntOrNull(),
                                thumbnailUrl = item.thumbnail,
                                songCount = 0,
                                duration = 0,
                                explicit = item.isExplicit,
                                bookmarkedAt = bookmark,
                            )
                        item.artists.forEachIndexed { index, artist ->
                            val artistId = artist.id?.takeIf(String::isNotBlank) ?: "LA:${item.id}:$index"
                            val existingArtist = artists[artistId]
                            artists[artistId] =
                                existingArtist?.copy(name = artist.name, thumbnailUrl = artist.thumbnail ?: existingArtist.thumbnailUrl)
                                    ?: ArtistEntity(artistId, artist.name, artist.thumbnail, isLocal = artist.id.isNullOrBlank())
                            albumArtists += AlbumArtistMap(item.id, artistId, index)
                        }
                    }

                    is PodcastItem, is EpisodeItem, is BrowseItem -> {}
                }
            }

            dao.upsertSongEntities(songs.values.toList())
            dao.upsertArtistEntities(artists.values.toList())
            dao.upsertAlbumEntities(albums.values.toList())
            items
                .filterIsInstance<SongItem>()
                .filter { song ->
                    val credits = song.canonicalArtists ?: song.artists
                    credits.isNotEmpty() && credits.all { !it.id.isNullOrBlank() }
                }.map { it.id }
                .distinct()
                .chunked(999)
                .forEach { dao.clearSongArtists(it) }
            albumItems.filter { it.artists.isNotEmpty() }.forEach { dao.clearAlbumArtists(it.id) }
            dao.upsertSongArtists(songArtists)
            dao.upsertAlbumArtists(albumArtists)
        }
    }
}

internal suspend fun MusicDatabase.refreshSpeedDialArtwork(
    knownThumbnails: Map<String, String> = emptyMap(),
    refreshedAt: MutableMap<String, Long> = mutableMapOf(),
    now: Long = getCurrentTimeMillis(),
    loadPlaylist: suspend (String) -> PlaylistItem?,
) {
    val dao = speedDialDao()
    val pins = dao.getAllOnce().filter { it.type == "PLAYLIST" && !it.id.startsWith("MPSP") && BuiltinPlaylist.fromId(it.id) == null }
    refreshedAt.keys.retainAll(pins.mapTo(mutableSetOf()) { it.id })
    pins.forEach { pin ->
        try {
            val known = knownThumbnails[pin.id.removePrefix("VL")]?.takeIf(String::isNotBlank)
            val fresh = refreshedAt[pin.id]?.let { now - it in 0 until 86_400_000L } == true
            if (known == null && !pin.thumbnailUrl.isNullOrBlank() && fresh) return@forEach
            val thumbnail = known ?: loadPlaylist(pin.id)?.thumbnail?.takeIf(String::isNotBlank)
            if (thumbnail != null) {
                if (thumbnail != pin.thumbnailUrl) dao.updatePlaylistThumbnail(pin.id, thumbnail)
                refreshedAt[pin.id] = now
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
        }
    }
}

suspend fun MusicDatabase.storeAlbumPage(
    page: AlbumPage,
    incrementalSongs: List<SongItem>? = null,
    hasHeaderMetadata: Boolean = false,
) {
    withDatabaseTransaction {
        val dao = dao()
        val album = page.album
        val existing = dao.album(album.id).first()?.album
        val complete = page.playlistPage?.hasMore != true
        val songCount =
            if (complete) {
                page.songs.size
            } else {
                album.songCount?.takeIf { it > 0 } ?: existing?.songCount?.takeIf { it > 0 } ?: 0
            }
        val duration =
            album.duration
                ?: if (complete) {
                    page.songs.sumOf { it.duration ?: 0L }
                } else {
                    existing
                        ?.duration
                        ?.takeIf { it > 0 }
                        ?.toLong() ?: 0L
                }
        dao.upsert(
            (existing ?: AlbumEntity(id = album.id, title = album.title, songCount = 0, duration = 0)).copy(
                title = album.title,
                thumbnailUrl = album.thumbnail ?: existing?.thumbnailUrl,
                playlistId = album.playlistId ?: existing?.playlistId,
                year = album.year?.toIntOrNull() ?: existing?.year,
                explicit = album.isExplicit,
                songCount = songCount,
                duration = duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                // Continuation pages carry no header; keep what the last album browse stored.
                description = if (hasHeaderMetadata) page.description else existing?.description,
                otherVersions = if (hasHeaderMetadata) page.otherVersions else existing?.otherVersions,
                tracksComplete = complete,
            ),
        )
        val savedPositions = if (complete) emptyMap() else dao.albumSongMaps(album.id).associate { it.songId to it.index }
        var nextPosition = (savedPositions.values.maxOrNull() ?: -1) + 1
        if (complete) dao.clearAlbumSongs(album.id)
        (if (complete) page.songs else incrementalSongs ?: page.songs).forEachIndexed { index, song ->
            dao.upsertHistorySong(song)
            val position = if (complete) index else savedPositions[song.id] ?: nextPosition++
            dao.upsert(SongAlbumMap(song.id, album.id, position))
        }
        storeAlbumArtists(album)
    }
}

internal suspend fun MusicDatabase.storeAlbumArtists(album: AlbumItem) {
    val dao = dao()
    if (album.artists.isNotEmpty()) {
        dao.clearAlbumArtists(album.id)
        album.artists.forEachIndexed { index, artist ->
            val artistId = artist.id?.takeIf(String::isNotBlank) ?: "LA:${album.id}:$index"
            val storedArtist = dao.getArtistById(artistId)
            dao.upsert(
                storedArtist?.copy(name = artist.name, thumbnailUrl = artist.thumbnail ?: storedArtist.thumbnailUrl)
                    ?: ArtistEntity(
                        id = artistId,
                        name = artist.name,
                        thumbnailUrl = artist.thumbnail,
                        isLocal = artist.id.isNullOrBlank(),
                    ),
            )
            dao.upsert(AlbumArtistMap(album.id, artistId, index))
        }
    }
}

suspend fun MusicDatabase.refreshUploadedSongs(
    repository: YouTubeRepository,
    force: Boolean = false,
): List<SongItem> {
    check(repository.canManagePlaylists()) { "Upload refresh requires a signed-in account" }
    val songs = repository.getLibraryUploadSongsResult(limit = null, force = force).getOrThrow()
    synchronizeUploadedSongs(songs)
    return dao().uploadedSongsByNameAsc().first().map { it.toSongItem() }
}

suspend fun MusicDatabase.synchronizeUploadedSongs(songs: List<SongItem>) {
    val current = songs.filterNot { LibraryDeletionTracker.isDeleted(it) }
    val currentIds = current.mapTo(mutableSetOf()) { it.id }
    withDatabaseTransaction {
        syncRemoteLibraryItems(current, Clock.System.now().toLocalDateTime(TimeZone.UTC))
        dao().uploadedSongsByNameAsc().first().forEach { stored ->
            if (!stored.song.isLocal && stored.id !in currentIds) {
                dao().inLibrary(stored.id, null)
            }
        }
    }
}

suspend fun MusicDatabase.deleteUploadedSong(
    song: SongItem,
    repository: YouTubeRepository,
): Boolean {
    val stored = dao().getSongById(song.id)?.song
    if (song.isLocal || stored?.isLocal == true || !repository.canManagePlaylists()) return false
    val entityId =
        song.uploadEntityId ?: stored?.uploadEntityId ?: run {
            val uploads = repository.getLibraryUploadSongsResult(limit = null).getOrThrow()
            synchronizeUploadedSongs(uploads)
            val upload = uploads.firstOrNull { it.id == song.id }
            if (upload == null) {
                LibraryDeletionTracker.trackDeletedSong(song.id)
                dao().inLibrary(song.id, null)
                return true
            }
            upload.uploadEntityId ?: return false
        }
    if (!repository.deleteUploadedSong(entityId)) return false
    LibraryDeletionTracker.trackDeletedSong(song.id)
    dao().inLibrary(song.id, null)
    return true
}
