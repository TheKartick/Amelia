package com.metrolist.shared.db.daos

import androidx.room3.Dao
import androidx.room3.Delete
import androidx.room3.Embedded
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import androidx.room3.RawQuery
import androidx.room3.RoomRawQuery
import androidx.room3.RoomWarnings
import androidx.room3.Transaction
import androidx.room3.Upsert
import com.metrolist.shared.db.HistoryArtistCredit
import com.metrolist.shared.db.HistoryBucket
import com.metrolist.shared.db.HistoryCatalogNames
import com.metrolist.shared.db.HistoryOrderRow
import com.metrolist.shared.db.HistoryPlay
import com.metrolist.shared.db.HistorySnapshotCredit
import com.metrolist.shared.db.HistorySongCount
import com.metrolist.shared.db.HistoryStatGroup
import com.metrolist.shared.db.HistorySyncRow
import com.metrolist.shared.db.HistoryTotals
import com.metrolist.shared.db.entities.AlbumEntity
import com.metrolist.shared.db.entities.CachedAudioEntity
import com.metrolist.shared.db.entities.Event
import com.metrolist.shared.db.entities.EventWithSong
import com.metrolist.shared.db.entities.FormatEntity
import com.metrolist.shared.db.entities.HistoryProvenance
import com.metrolist.shared.db.entities.HistorySnapshot
import com.metrolist.shared.db.entities.HistoryStatExclusion
import com.metrolist.shared.db.entities.ImportTrackMatch
import com.metrolist.shared.db.entities.LyricsEntity
import com.metrolist.shared.db.entities.PlaylistEntity
import com.metrolist.shared.db.entities.PlaylistSongMap
import com.metrolist.shared.db.entities.RecognitionHistory
import com.metrolist.shared.db.entities.SearchHistory
import com.metrolist.shared.db.entities.SetVideoIdEntity
import com.metrolist.shared.db.entities.SongAlbumMap
import com.metrolist.shared.db.entities.SongEntity
import com.metrolist.shared.scrobble.PendingScrobble
import com.metrolist.shared.scrobble.ScrobbleProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.datetime.LocalDateTime

data class CachedAudioPath(
    val songId: String,
    val filePath: String,
)

@Dao
interface CacheDao {
    @Transaction
    @Query("SELECT * FROM format WHERE id = :id")
    fun format(id: String?): Flow<FormatEntity?>

    @Transaction
    @Query("SELECT * FROM lyrics WHERE id = :id")
    fun lyrics(id: String?): Flow<LyricsEntity?>

    @Query("SELECT * FROM lyrics WHERE id = :id")
    suspend fun cachedLyrics(id: String): LyricsEntity?

    @Query("SELECT id FROM lyrics WHERE id IN (:ids)")
    suspend fun cachedLyricsIds(ids: List<String>): List<String>

    @Transaction
    suspend fun cacheLyricsIfUnchanged(
        lyrics: LyricsEntity,
        expected: LyricsEntity?,
        allowLegacyOverwrite: Boolean = false,
    ): LyricsEntity? {
        val current = cachedLyrics(lyrics.id)
        if (current?.isLegacyProtected == true && !allowLegacyOverwrite &&
            (lyrics.lyrics != current.lyrics || lyrics.provider != current.provider)
        ) {
            return current
        }
        // An offset-only row may appear while the first lyrics fetch is in flight.
        val previous = expected ?: LyricsEntity(id = lyrics.id, lyrics = "")
        if (current != expected &&
            (
                current?.lyrics != previous.lyrics || current.provider != previous.provider ||
                    current.isUserSelected != previous.isUserSelected ||
                    current.missLookupKey != previous.missLookupKey || current.missExpiresAt != previous.missExpiresAt
            )
        ) {
            return current
        }
        val updated =
            lyrics.copy(
                offsetMs = current?.offsetMs ?: lyrics.offsetMs,
                isLegacyProtected = current?.isLegacyProtected == true && !allowLegacyOverwrite,
                userLyrics = current?.userLyrics,
                userLyricsDraft = current?.userLyricsDraft,
                stashedUserLyrics = current?.stashedUserLyrics,
                stashedUserLyricsDraft = current?.stashedUserLyricsDraft,
            )
        upsert(updated)
        return updated
    }

    @Query("SELECT offsetMs FROM lyrics WHERE id = :id")
    suspend fun lyricsOffset(id: String): Int?

    @Query(
        """DELETE FROM lyrics WHERE offsetMs = 0 AND isUserSelected = 0 AND isLegacyProtected = 0
        AND userLyrics IS NULL AND userLyricsDraft IS NULL AND stashedUserLyrics IS NULL AND stashedUserLyricsDraft IS NULL""",
    )
    suspend fun deleteFetchedLyricsRows(): Int

    // Rows with a per-song offset keep it as an offset-only row, which the next fetch fills again.
    @Query(
        """UPDATE lyrics SET lyrics = '', provider = 'Unknown', translatedLyrics = '', translationLanguage = '',
        translationMode = '', translationSourceHash = '', translationConfigKey = '', translationNotNeeded = 0,
        missLookupKey = NULL, missExpiresAt = NULL
        WHERE offsetMs != 0 AND isUserSelected = 0 AND isLegacyProtected = 0
        AND userLyrics IS NULL AND userLyricsDraft IS NULL AND stashedUserLyrics IS NULL AND stashedUserLyricsDraft IS NULL""",
    )
    suspend fun resetFetchedLyricsWithOffset(): Int

    /** Drops lyrics fetched from providers so they are fetched again, keeping user lyrics, picks and offsets. */
    @Transaction
    suspend fun clearFetchedLyrics(): Int = deleteFetchedLyricsRows() + resetFetchedLyricsWithOffset()

    @Query("SELECT lyricsOffset FROM song WHERE id = :id")
    suspend fun legacyLyricsOffset(id: String): Int?

    @Query("UPDATE lyrics SET offsetMs = :offsetMs WHERE id = :id")
    suspend fun updateLyricsOffset(
        id: String,
        offsetMs: Int,
    ): Int

    @Transaction
    suspend fun saveLyrics(lyrics: LyricsEntity) {
        val offsetMs = lyricsOffset(lyrics.id) ?: legacyLyricsOffset(lyrics.id) ?: lyrics.offsetMs
        val current = cachedLyrics(lyrics.id)
        upsert(
            lyrics.copy(
                offsetMs = offsetMs,
                userLyrics = current?.userLyrics,
                userLyricsDraft = current?.userLyricsDraft,
                stashedUserLyrics = current?.stashedUserLyrics,
                stashedUserLyricsDraft = current?.stashedUserLyricsDraft,
            ),
        )
    }

    /** Sets the active User fork aside so an explicit provider choice can show, keeping it restorable. */
    @Transaction
    suspend fun stashUserLyrics(id: String) {
        val current = cachedLyrics(id) ?: return
        val lyrics = current.userLyrics ?: return
        upsert(
            current.copy(
                userLyrics = null,
                userLyricsDraft = null,
                stashedUserLyrics = lyrics,
                stashedUserLyricsDraft = current.userLyricsDraft,
            ),
        )
    }

    @Transaction
    suspend fun restoreStashedUserLyrics(id: String) {
        val current = cachedLyrics(id) ?: return
        val lyrics = current.stashedUserLyrics ?: return
        upsert(
            current.copy(
                userLyrics = lyrics,
                userLyricsDraft = current.stashedUserLyricsDraft,
                stashedUserLyrics = null,
                stashedUserLyricsDraft = null,
            ),
        )
    }

    @Transaction
    suspend fun setLyricsOffset(
        id: String,
        offsetMs: Int,
    ) {
        if (updateLyricsOffset(id, offsetMs) == 0) {
            upsert(LyricsEntity(id = id, lyrics = "", offsetMs = offsetMs))
        }
    }

    @Transaction
    suspend fun saveUserLyrics(
        id: String,
        lyrics: String?,
        draft: String?,
    ) {
        val current = cachedLyrics(id) ?: LyricsEntity(id = id, lyrics = "", offsetMs = legacyLyricsOffset(id) ?: 0)
        upsert(current.copy(userLyrics = lyrics, userLyricsDraft = draft))
    }

    @Query(
        """
        SELECT 'playlist:' || COALESCE(p.browseId, p.id) FROM playlist p
        JOIN playlist_song_map m ON m.playlistId = p.id
        JOIN song s ON s.id = m.songId
        LEFT JOIN cached_audio c ON c.songId = m.songId AND c.kind = 'DOWNLOAD' AND c.fileSize > 0
        GROUP BY p.id
        HAVING COUNT(*) = SUM(s.isUnavailable OR c.songId IS NOT NULL) AND SUM(NOT s.isUnavailable) > 0
          AND (p.isLocal = 1 OR p.browseId IS NULL OR (p.remoteSongCount > 0 AND COUNT(*) >= p.remoteSongCount))
        UNION
        SELECT 'album:' || a.id FROM album a
        JOIN (
            SELECT albumId, songId FROM song_album_map
            UNION
            SELECT s.albumId, s.id AS songId FROM song s
            JOIN album a ON a.id = s.albumId
            WHERE (SELECT COUNT(*) FROM song_album_map WHERE albumId = a.id) < a.songCount
        ) tracks ON tracks.albumId = a.id
        JOIN song s ON s.id = tracks.songId
        LEFT JOIN cached_audio c ON c.songId = s.id AND c.kind = 'DOWNLOAD' AND c.fileSize > 0
        GROUP BY a.id
        HAVING a.songCount > 0 AND COUNT(*) >= a.songCount
            AND COUNT(*) = SUM(s.isUnavailable OR c.songId IS NOT NULL) AND SUM(NOT s.isUnavailable) > 0
        """,
    )
    fun downloadedCollectionKeys(): Flow<List<String>>

    @RawQuery(
        observedEntities = [PlaylistEntity::class, PlaylistSongMap::class, AlbumEntity::class, SongAlbumMap::class, SongEntity::class],
    )
    fun downloadedCollectionKeys(query: RoomRawQuery): Flow<List<String>>

    fun downloadedCollectionKeys(songIds: List<String>): Flow<List<String>> {
        if (songIds.isEmpty()) return flowOf(emptyList())
        // Hex literals keep external IDs out of SQL syntax without SQLite's bound-parameter limit.
        val available = songIds.joinToString(",") { "CAST(X'${it.encodeToByteArray().toHexString()}' AS TEXT)" }
        return downloadedCollectionKeys(
            RoomRawQuery(
                """
                SELECT 'playlist:' || COALESCE(p.browseId, p.id) FROM playlist p
                JOIN playlist_song_map m ON m.playlistId = p.id
                JOIN song s ON s.id = m.songId
                GROUP BY p.id
                HAVING COUNT(*) = SUM(s.isUnavailable OR m.songId IN ($available)) AND SUM(NOT s.isUnavailable) > 0
                  AND (p.isLocal = 1 OR p.browseId IS NULL OR (p.remoteSongCount > 0 AND COUNT(*) >= p.remoteSongCount))
                UNION
                SELECT 'album:' || a.id FROM album a
                JOIN (
                    SELECT albumId, songId FROM song_album_map
                    UNION
                    SELECT s.albumId, s.id AS songId FROM song s
                    JOIN album a ON a.id = s.albumId
                    WHERE (SELECT COUNT(*) FROM song_album_map WHERE albumId = a.id) < a.songCount
                ) tracks ON tracks.albumId = a.id
                JOIN song s ON s.id = tracks.songId
                GROUP BY a.id
                HAVING a.songCount > 0 AND COUNT(*) >= a.songCount AND COUNT(*) = SUM(s.isUnavailable OR s.id IN ($available)) AND SUM(NOT s.isUnavailable) > 0
                """.trimIndent(),
            ),
        )
    }

    @Query(
        """
        SELECT EXISTS(
            SELECT p.id FROM playlist p JOIN playlist_song_map m ON m.playlistId = p.id
            JOIN song s ON s.id = m.songId
            LEFT JOIN cached_audio c ON c.songId = m.songId AND c.kind = 'DOWNLOAD' AND c.fileSize > 0
            WHERE p.id = :id OR p.browseId = :id OR p.browseId = 'VL' || :id
            GROUP BY p.id
            HAVING COUNT(*) = SUM(s.isUnavailable OR c.songId IS NOT NULL) AND SUM(NOT s.isUnavailable) > 0
            AND (p.isLocal = 1 OR p.browseId IS NULL OR (p.remoteSongCount > 0 AND COUNT(*) >= p.remoteSongCount))
        )
        """,
    )
    fun isPlaylistDownloaded(id: String): Flow<Boolean>

    @Query(
        """
        SELECT EXISTS(
            SELECT a.id FROM album a
            JOIN (
                SELECT albumId, songId FROM song_album_map
                UNION
                SELECT s.albumId, s.id AS songId FROM song s
                JOIN album a ON a.id = s.albumId
                WHERE (SELECT COUNT(*) FROM song_album_map WHERE albumId = a.id) < a.songCount
            ) tracks ON tracks.albumId = a.id
            JOIN song s ON s.id = tracks.songId
            LEFT JOIN cached_audio c ON c.songId = s.id AND c.kind = 'DOWNLOAD' AND c.fileSize > 0
            WHERE a.id = :id GROUP BY a.id
            HAVING a.songCount > 0 AND COUNT(*) >= a.songCount
            AND COUNT(*) = SUM(s.isUnavailable OR c.songId IS NOT NULL) AND SUM(NOT s.isUnavailable) > 0
        )
        """,
    )
    fun isAlbumDownloaded(id: String): Flow<Boolean>

    @Query(
        """
        SELECT DISTINCT c.songId FROM playlist p JOIN playlist_song_map m ON m.playlistId = p.id
        JOIN cached_audio c ON c.songId = m.songId AND c.kind = 'DOWNLOAD' AND c.fileSize > 0
        WHERE p.id = :id OR p.browseId = :id OR p.browseId = 'VL' || :id
        """,
    )
    suspend fun playlistDownloadIds(id: String): List<String>

    @Query(
        """
        SELECT c.songId FROM song s
        JOIN cached_audio c ON c.songId = s.id AND c.kind = 'DOWNLOAD' AND c.fileSize > 0
        WHERE s.id IN (
            SELECT songId FROM song_album_map WHERE albumId = :id
            UNION
            SELECT id FROM song WHERE albumId = :id
        )
        """,
    )
    suspend fun albumDownloadIds(id: String): List<String>

    @Query("SELECT EXISTS(SELECT 1 FROM cached_audio WHERE songId = :songId AND kind = 'DOWNLOAD' AND fileSize > 0)")
    fun isSongDownloaded(songId: String): Flow<Boolean>

    @Transaction
    @Query("SELECT * FROM cached_audio WHERE songId = :songId")
    suspend fun cachedAudio(songId: String): CachedAudioEntity?

    @Transaction
    @Query("SELECT * FROM cached_audio WHERE kind = :kind ORDER BY cachedAt DESC")
    fun cachedAudioByKind(kind: String): Flow<List<CachedAudioEntity>>

    @Query(
        """
        UPDATE cached_audio SET cachedAt = (SELECT dateDownload FROM song WHERE id = cached_audio.songId)
        WHERE kind = 'DOWNLOAD' AND EXISTS (
            SELECT 1 FROM song WHERE id = cached_audio.songId AND dateDownload < cached_audio.cachedAt
        )
        """,
    )
    suspend fun restoreDownloadDates()

    @Query("SELECT songId, filePath FROM cached_audio WHERE kind = :kind AND songId IN (:songIds)")
    suspend fun cachedAudioCandidates(
        songIds: List<String>,
        kind: String,
    ): List<CachedAudioPath>

    @Query("UPDATE cached_audio SET lastAccessedAt = :timestamp WHERE songId = :songId AND lastAccessedAt < :before")
    suspend fun touchCachedAudio(
        songId: String,
        timestamp: Long,
        before: Long,
    )

    @Query("SELECT songId FROM cached_audio WHERE kind = :kind ORDER BY songId")
    fun cachedAudioIdsByKind(kind: String): Flow<List<String>>

    @Query("SELECT songId FROM cached_audio")
    fun cachedAudioIds(): Flow<List<String>>

    @Transaction
    @Query("SELECT * FROM cached_audio ORDER BY cachedAt DESC")
    fun cachedAudio(): Flow<List<CachedAudioEntity>>

    @Transaction
    @Query("SELECT * FROM cached_audio WHERE kind = :kind ORDER BY lastAccessedAt ASC")
    suspend fun cachedAudioByLastAccessed(kind: String): List<CachedAudioEntity>

    @Query("SELECT COALESCE(SUM(fileSize), 0) FROM cached_audio WHERE kind = :kind")
    suspend fun cachedAudioSize(kind: String): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(setVideoIdEntity: SetVideoIdEntity)

    @Delete
    suspend fun delete(lyrics: LyricsEntity)

    @Upsert
    suspend fun upsert(lyrics: LyricsEntity)

    @Upsert
    suspend fun upsert(format: FormatEntity)

    @Upsert
    suspend fun upsert(cachedAudio: CachedAudioEntity)

    @Query("UPDATE cached_audio SET lastAccessedAt = :timestamp WHERE songId = :songId")
    suspend fun updateCachedAudioLastAccessed(
        songId: String,
        timestamp: Long,
    )

    @Query("DELETE FROM cached_audio WHERE songId = :songId")
    suspend fun deleteCachedAudio(songId: String)

    @Query("DELETE FROM format WHERE id = :id")
    suspend fun deleteFormat(id: String)
}

@Dao
@Suppress(RoomWarnings.QUERY_MISMATCH)
interface DatabaseDao :
    SongDao,
    PlaylistDao,
    HistoryDao,
    CacheDao

@Dao
interface HistoryDao {
    @Query("SELECT encodedValue FROM history_stat_exclusion WHERE kind = 'prepared' AND value = 'scope'")
    suspend fun historyExclusionScope(): String?

    @Query("DELETE FROM history_stat_exclusion")
    suspend fun clearHistoryStatExclusions()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHistoryStatExclusions(entries: List<HistoryStatExclusion>)

    @RawQuery
    suspend fun historySyncRows(query: RoomRawQuery): List<HistorySyncRow>

    @RawQuery
    suspend fun historySongCounts(query: RoomRawQuery): List<HistorySongCount>

    @RawQuery
    suspend fun historyStatGroups(query: RoomRawQuery): List<HistoryStatGroup>

    @Query(
        "SELECT COUNT(*) AS playCount, COALESCE(SUM(CASE WHEN playTimeKnown THEN playTime ELSE 0 END), 0) AS playTimeMs FROM event WHERE songId = :songId",
    )
    fun songListeningTotals(songId: String): Flow<HistoryTotals>

    @RawQuery
    suspend fun historyStatBuckets(query: RoomRawQuery): List<HistoryBucket>

    @RawQuery
    suspend fun historyPlays(query: RoomRawQuery): List<HistoryPlay>

    @Query(
        "SELECT m.songId, a.id, a.name, a.thumbnailUrl FROM song_artist_map m JOIN artist a ON a.id = m.artistId WHERE m.songId IN (:songIds) ORDER BY m.songId, m.position",
    )
    suspend fun historyArtistCredits(songIds: List<String>): List<HistoryArtistCredit>

    @Query(
        "SELECT DISTINCT e.songId, h.artists, h.artistNamesJson FROM history_snapshot h JOIN event e ON e.id = h.eventId WHERE e.timestamp BETWEEN :sinceMs AND :untilMs",
    )
    suspend fun historySnapshotCredits(
        sinceMs: Long,
        untilMs: Long,
    ): List<HistorySnapshotCredit>

    @Query(
        "SELECT m.songId, a.id, a.name, a.thumbnailUrl FROM song_artist_map m JOIN artist a ON a.id = m.artistId WHERE m.artistId IN (:ids) AND EXISTS (SELECT 1 FROM event e WHERE e.songId = m.songId AND e.timestamp BETWEEN :sinceMs AND :untilMs)",
    )
    suspend fun historyBlockedArtistCredits(
        ids: List<String>,
        sinceMs: Long,
        untilMs: Long,
    ): List<HistoryArtistCredit>

    @Query(
        """
        SELECT DISTINCT e.songId, a.name AS artists FROM event e
        JOIN song_artist_map m ON m.songId = e.songId JOIN artist a ON a.id = m.artistId
        WHERE e.timestamp BETWEEN :sinceMs AND :untilMs
        AND NOT EXISTS (SELECT 1 FROM history_snapshot h WHERE h.eventId = e.id)
        """,
    )
    suspend fun historyCatalogNames(
        sinceMs: Long,
        untilMs: Long,
    ): List<HistoryCatalogNames>

    @Transaction
    @Query("SELECT * FROM event ORDER BY rowId DESC")
    fun events(): Flow<List<EventWithSong>>

    @Transaction
    @Query("SELECT * FROM event WHERE id IN (:ids)")
    suspend fun historyEventsById(ids: List<Long>): List<EventWithSong>

    @Query("SELECT COUNT(*) FROM event")
    fun eventCount(): Flow<Int>

    @Transaction
    @Query("DELETE FROM search_history")
    suspend fun clearSearchHistory()

    @Transaction
    @Query("SELECT * FROM recognition_history ORDER BY recognizedAt DESC")
    fun recognitionHistory(): Flow<List<RecognitionHistory>>

    @Transaction
    @Query(
        """
        SELECT * FROM recognition_history
        WHERE instr(lower(title), lower(:query)) > 0 OR instr(lower(artist), lower(:query)) > 0
        ORDER BY recognizedAt DESC
        """,
    )
    fun searchRecognitionHistory(query: String): Flow<List<RecognitionHistory>>

    @Transaction
    @Query("DELETE FROM recognition_history")
    suspend fun clearRecognitionHistory()

    @Transaction
    @Query("DELETE FROM recognition_history WHERE id = :id")
    suspend fun deleteRecognitionHistoryById(id: Long)

    @Transaction
    @Query(
        "UPDATE recognition_history SET liked = :liked WHERE trackId = :trackId OR (youtubeVideoId IS NOT NULL AND youtubeVideoId = :trackId)",
    )
    suspend fun updateRecognitionHistoryLikedByTrack(
        trackId: String,
        liked: Boolean,
    )

    @Transaction
    @Query(
        "UPDATE recognition_history SET youtubeVideoId = :youtubeVideoId WHERE trackId = :trackId AND (youtubeVideoId IS NULL OR youtubeVideoId = '')",
    )
    suspend fun updateRecognitionHistoryVideoId(
        trackId: String,
        youtubeVideoId: String,
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(recognitionHistory: RecognitionHistory): Long

    @Delete
    suspend fun delete(recognitionHistory: RecognitionHistory)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(event: Event): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(snapshot: HistorySnapshot)

    @Insert
    suspend fun insert(provenance: HistoryProvenance)

    @Query("SELECT * FROM history_provenance WHERE source = :source AND legacyId = :id")
    suspend fun historyProvenance(
        source: String,
        id: Long,
    ): HistoryProvenance?

    @Query(
        "SELECT * FROM history_provenance WHERE source != :source AND legacyId = :id AND songId = :songId AND remoteFeedbackToken IS :token AND (playedAt = :playedAt OR (:token IS NOT NULL AND :token != '')) LIMIT 1",
    )
    suspend fun copiedHistoryProvenance(
        source: String,
        id: Long,
        songId: String,
        playedAt: Long,
        token: String?,
    ): HistoryProvenance?

    @Query(
        "SELECT COALESCE(h.remoteFeedbackToken, e.remoteFeedbackToken) FROM event e LEFT JOIN history_snapshot h ON h.eventId = e.id " +
            "WHERE e.id IN (:ids) AND COALESCE(h.remoteFeedbackToken, e.remoteFeedbackToken) IS NOT NULL",
    )
    suspend fun historyTokens(ids: List<Long>): List<String>

    @Query("SELECT id FROM event WHERE remoteFeedbackToken = :token LIMIT 1")
    suspend fun eventIdForToken(token: String): Long?

    @Query("SELECT eventId FROM history_snapshot WHERE remoteFeedbackToken = :token LIMIT 1")
    suspend fun snapshotEventIdForToken(token: String): Long?

    @Query("SELECT enabled FROM history_import_policy WHERE id = 1")
    suspend fun historyImportEnabled(): Boolean?

    @Query("INSERT OR REPLACE INTO history_import_policy (id, enabled) VALUES (1, 0)")
    suspend fun finishLegacyHistoryImport()

    @Query(
        "SELECT e.*, s.title AS title, s.albumName AS album, s.duration AS duration, s.thumbnailUrl AS thumbnailUrl, (SELECT GROUP_CONCAT(a.name, ', ') FROM song_artist_map m JOIN artist a ON a.id = m.artistId WHERE m.songId = e.songId ORDER BY m.position) AS artists, h.eventId AS snapshotEventId, h.title AS snapshotTitle, h.artists AS snapshotArtists, h.album AS snapshotAlbum, h.duration AS snapshotDuration, h.thumbnailUrl AS snapshotThumbnailUrl, h.remoteFeedbackToken AS snapshotToken, h.artistNamesJson AS snapshotArtistNamesJson, h.albumId AS snapshotAlbumId, s.albumId AS catalogAlbumId FROM event e JOIN song s ON s.id = e.songId LEFT JOIN history_snapshot h ON h.eventId = e.id ORDER BY e.timestamp DESC, e.remoteOrder DESC, e.id DESC",
    )
    suspend fun historyRows(): List<HistoryRow>

    @RawQuery
    suspend fun historyRowsPage(query: RoomRawQuery): List<HistoryRow>

    @RawQuery
    suspend fun historyOrderRows(query: RoomRawQuery): List<HistoryOrderRow>

    @RawQuery
    suspend fun historyIds(query: RoomRawQuery): List<Long>

    @Query("DELETE FROM event WHERE id IN (:ids)")
    suspend fun deleteHistoryIds(ids: List<Long>)

    @Query("SELECT songId FROM event WHERE id = :id")
    suspend fun historySongId(id: Long): String?

    @Query(
        "UPDATE history_snapshot SET title = :title, artists = :artists, artistNamesJson = :artistNamesJson, albumId = CASE WHEN album IS :album THEN albumId ELSE NULL END, album = :album WHERE eventId = :id",
    )
    suspend fun updateHistorySnapshot(
        id: Long,
        title: String,
        artists: String,
        album: String?,
        artistNamesJson: String,
    ): Int

    @Query("UPDATE event SET timestamp = :timestamp, source = :source, remoteSynced = :remoteSynced WHERE id = :id")
    suspend fun updateCopiedHistoryEvent(
        id: Long,
        timestamp: LocalDateTime,
        source: String,
        remoteSynced: Boolean,
    )

    @Query(
        "UPDATE event SET timestamp = :timestamp, remoteDateLabel = :label, remoteOrder = :remoteOrder, remoteSynced = 1, remoteAccountKey = :accountKey WHERE id = :id",
    )
    suspend fun updateHistoryTimestamp(
        id: Long,
        timestamp: LocalDateTime,
        label: String,
        remoteOrder: Int,
        accountKey: String?,
    )

    @Query("UPDATE event SET remoteFeedbackToken = :token WHERE id = :id")
    suspend fun updateHistoryEventToken(
        id: Long,
        token: String?,
    )

    @Query("UPDATE history_snapshot SET remoteFeedbackToken = :token WHERE eventId = :id")
    suspend fun updateHistorySnapshotToken(
        id: Long,
        token: String?,
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(searchHistory: SearchHistory)

    @Delete
    suspend fun delete(searchHistory: SearchHistory)

    @Delete
    suspend fun delete(event: Event)
}

data class HistoryRow(
    @Embedded val event: Event,
    val title: String,
    val artists: String?,
    val album: String?,
    val duration: Long?,
    val thumbnailUrl: String?,
    val snapshotEventId: Long?,
    val snapshotTitle: String?,
    val snapshotArtists: String?,
    val snapshotAlbum: String?,
    val snapshotDuration: Long?,
    val snapshotThumbnailUrl: String?,
    val snapshotToken: String?,
    val snapshotArtistNamesJson: String?,
    val snapshotAlbumId: String?,
    val catalogAlbumId: String?,
)

@Dao
interface ImportTrackMatchDao {
    @Query(
        "SELECT DISTINCT import_track_match.* FROM import_track_match JOIN playlist_song_map ON playlist_song_map.playlistId = import_track_match.playlistId AND playlist_song_map.songId = import_track_match.songId WHERE import_track_match.playlistId = :playlistId AND provider = :provider",
    )
    suspend fun importTrackMatches(
        playlistId: String,
        provider: String,
    ): List<ImportTrackMatch>

    @Upsert
    suspend fun upsert(matches: List<ImportTrackMatch>)
}

@Dao
interface PendingScrobbleDao {
    @Query("SELECT * FROM pending_scrobble ORDER BY rowid")
    suspend fun all(): List<PendingScrobble>

    @Query("SELECT * FROM pending_scrobble WHERE id = :id")
    suspend fun get(id: String): PendingScrobble?

    @Upsert
    suspend fun upsert(scrobbles: List<PendingScrobble>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun importLegacy(scrobbles: List<PendingScrobble>)

    @Query("DELETE FROM pending_scrobble WHERE id = :id")
    suspend fun remove(id: String)

    @Query("DELETE FROM pending_scrobble WHERE provider = :provider")
    suspend fun clear(provider: ScrobbleProvider)
}
