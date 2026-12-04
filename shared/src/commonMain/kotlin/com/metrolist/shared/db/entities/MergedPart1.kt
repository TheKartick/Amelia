package com.metrolist.shared.db.entities

import androidx.room3.Entity
import androidx.room3.ForeignKey
import androidx.room3.Index
import androidx.room3.PrimaryKey
import com.metrolist.shared.model.AlbumTiny
import com.metrolist.shared.model.ArtistTiny
import com.metrolist.shared.model.MUSIC_VIDEO_TYPE_UNSPECIFIED_VIDEO
import com.metrolist.shared.model.SongItem
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant

data class EpisodeListeningProgress(
    val id: String,
    val duration: Int,
    val playbackPosition: Long?,
    val played: Boolean,
) {
    val hasStarted: Boolean get() = played || (playbackPosition ?: 0) > 0

    fun isComplete(durationSeconds: Long? = null): Boolean =
        isEpisodeComplete(playbackPosition, (durationSeconds?.takeIf { it > 0 } ?: duration.toLong()) * 1000L)

    fun fraction(durationSeconds: Long? = null): Float? {
        val seconds = durationSeconds?.takeIf { it > 0 } ?: duration.toLong()
        val position = playbackPosition?.takeIf { it > 0 } ?: return null
        if (seconds <= 0) return null
        return (position.toDouble() / (seconds.toDouble() * 1000)).toFloat().coerceIn(0f, 1f)
    }
}

fun isEpisodeComplete(
    positionMs: Long?,
    durationMs: Long,
): Boolean =
    positionMs != null && positionMs > 0L && durationMs > 0L &&
        durationMs - positionMs < 30_000L

@Entity(
    tableName = "history_snapshot",
    foreignKeys = [ForeignKey(entity = Event::class, parentColumns = ["id"], childColumns = ["eventId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("eventId", unique = true), Index("remoteFeedbackToken")],
)
data class HistorySnapshot(
    @PrimaryKey val eventId: Long,
    val title: String,
    val artists: String,
    val album: String?,
    val duration: Long?,
    val thumbnailUrl: String?,
    val remoteFeedbackToken: String? = null,
    val artistNamesJson: String? = null,
    val albumId: String? = null,
)

@Entity(
    tableName = "history_provenance",
    primaryKeys = ["source", "legacyId"],
    foreignKeys = [ForeignKey(entity = Event::class, parentColumns = ["id"], childColumns = ["eventId"], onDelete = ForeignKey.SET_NULL)],
    indices = [Index("eventId"), Index("legacyId", "songId")],
)
data class HistoryProvenance(
    val source: String,
    val legacyId: Long,
    val songId: String,
    val playedAt: Long,
    val remoteFeedbackToken: String?,
    val eventId: Long?,
)

@Entity(tableName = "history_import_policy")
data class HistoryImportPolicy(
    @PrimaryKey val id: Int = 1,
    val enabled: Boolean = true,
)

@Entity(tableName = "history_stat_exclusion", primaryKeys = ["kind", "value"])
data class HistoryStatExclusion(
    val kind: String,
    val value: String,
    val encodedValue: String = value,
)

@Entity(
    tableName = "import_track_match",
    primaryKeys = ["playlistId", "provider", "trackKey"],
    foreignKeys = [
        ForeignKey(PlaylistEntity::class, ["id"], ["playlistId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(SongEntity::class, ["id"], ["songId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("songId")],
)
data class ImportTrackMatch(
    val playlistId: String,
    val provider: String,
    val trackKey: String,
    val songId: String,
)

fun Song.toSongItem(): SongItem {
    val canonicalArtists =
        orderedArtists.map { artist ->
            ArtistTiny(
                id = if (artist.isLocal) null else artist.id.withoutHistoryArtistPlaceholder(),
                name = artist.name,
                thumbnail = artist.thumbnailUrl,
            )
        }
    return SongItem(
        id = song.id,
        title = song.customTitle ?: song.title,
        customTitle = song.customTitle,
        customArtist = song.customArtist,
        canonicalTitle = song.title,
        canonicalArtists = canonicalArtists,
        thumbnail = thumbnailUrl,
        artists =
            song.customArtist?.takeIf(String::isNotBlank)?.let { name ->
                listOf(canonicalArtists.firstOrNull()?.copy(name = name) ?: ArtistTiny(null, name))
            } ?: canonicalArtists,
        album = song.albumName?.let { AlbumTiny(song.albumId, it) } ?: song.albumId?.let { AlbumTiny(it, "") },
        duration = song.duration.takeIf { it > 0 }?.toLong(),
        isExplicit = song.explicit,
        isUnavailable = song.isUnavailable,
        endpointParams = song.id.takeIf { song.isLocal && it.startsWith("file:") },
        libraryAddToken = song.libraryAddToken,
        libraryRemoveToken = song.libraryRemoveToken,
        isUploaded = song.isUploaded,
        isLocal = song.isLocal,
        year = song.year ?: album?.year,
        uploadEntityId = song.uploadEntityId,
        musicVideoType =
            when {
                song.isEpisode -> "MUSIC_VIDEO_TYPE_PODCAST_EPISODE"
                song.isVideo -> MUSIC_VIDEO_TYPE_UNSPECIFIED_VIDEO
                else -> null
            },
        podcastId = song.albumId.takeIf { song.isEpisode },
        explicitness = song.explicitness ?: song.explicit.takeIf { it },
        downloadedAt =
            song.dateDownload
                ?.takeIf { song.isDownloaded }
                ?.toInstant(TimeZone.UTC)
                ?.toEpochMilliseconds(),
    )
}

fun SongItem.withStoredDownloadMetadata(stored: Song?): SongItem =
    stored?.toSongItem()?.copy(thumbnail = thumbnail ?: stored.thumbnailUrl) ?: this

fun CachedAudioEntity.toSongItem(stored: Song?): SongItem =
    SongItem(
        id = songId,
        title = title,
        thumbnail = thumbnailUrl,
        artists =
            artist.split(",").mapNotNull { name ->
                name.trim().takeIf { it.isNotBlank() && it != "Unknown" }?.let { ArtistTiny(null, it) }
            },
        album = album?.let { AlbumTiny(null, it) },
    ).withStoredDownloadMetadata(stored)
