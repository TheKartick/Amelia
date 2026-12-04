package com.metrolist.shared.playlist

import com.metrolist.innertubex.InnerTube
import com.metrolist.shared.api.YouTubeRepository
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.entities.PlaylistEntity
import com.metrolist.shared.model.YTItem
import com.metrolist.shared.model.librarySearchKey
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.state.GlobalInnerTube
import com.metrolist.shared.viewmodels.currentLibraryAccountKey
import kotlin.time.Clock
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal data class LibraryBookmarkSnapshot(
    val accountKey: String,
    val revision: Long,
    val session: InnerTube.SessionSnapshot,
)

internal object LibraryBookmarkMutations {
    private data class Choice(
        val revision: Long,
        val bookmarked: Boolean,
    )

    private val lock = SynchronizedObject()
    private val mutationMutex = Mutex()
    private var revision = 0L
    private var choicesSession: InnerTube.SessionSnapshot? = null
    private val choices = mutableMapOf<String, MutableMap<String, Choice>>()

    private fun currentSnapshot(): LibraryBookmarkSnapshot {
        val session = GlobalInnerTube.instance.sessionSnapshot()
        if (choicesSession != session) {
            choices.clear()
            choicesSession = session
        }
        return LibraryBookmarkSnapshot(currentLibraryAccountKey(), revision, session)
    }

    fun capture(): LibraryBookmarkSnapshot = synchronized(lock) { currentSnapshot() }

    fun choice(key: String): Boolean? =
        synchronized(lock) {
            choices[currentSnapshot().accountKey]?.get(key)?.bookmarked
        }

    fun record(
        accountKey: String,
        key: String,
        bookmarked: Boolean,
    ) = synchronized(lock) {
        if (currentSnapshot().accountKey == accountKey) {
            choices.getOrPut(accountKey) { mutableMapOf() }[key] = Choice(++revision, bookmarked)
        }
    }

    fun newerChoices(snapshot: LibraryBookmarkSnapshot): Map<String, Boolean> =
        synchronized(lock) {
            val current = currentSnapshot()
            if (snapshot.accountKey != current.accountKey || snapshot.session != current.session) return@synchronized emptyMap()
            choices[snapshot.accountKey].orEmpty().filterValues { it.revision > snapshot.revision }.mapValues { it.value.bookmarked }
        }

    fun filterRemoved(
        items: List<YTItem>,
        snapshot: LibraryBookmarkSnapshot,
    ): List<YTItem> {
        val newer = newerChoices(snapshot)
        return items.filterNot { newer[it.librarySearchKey()] == false }
    }

    suspend fun <T> withLock(block: suspend () -> T): T = mutationMutex.withLock { block() }
}

object LibraryDeletionTracker {
    private const val DELETION_SUPPRESSION_TIMEOUT_MILLIS = 10 * 60 * 1000L
    private val lock = SynchronizedObject()
    private val deletedKeysWithTimestamp = mutableMapOf<String, Long>()
    private var loaded = false

    private fun ensureLoaded() {
        if (!loaded) {
            loaded = true
            try {
                val json = Settings.shared.deletedPlaylistIdsJson
                if (json.isNotBlank() && json != "[]" && json != "{}") {
                    val parsed: Map<String, Long> =
                        try {
                            Json.decodeFromString<Map<String, Long>>(json)
                        } catch (_: Exception) {
                            try {
                                Json.decodeFromString<List<String>>(json).associateWith { 0L }
                            } catch (_: Exception) {
                                emptyMap()
                            }
                        }
                    val now = Clock.System.now().toEpochMilliseconds()
                    parsed.forEach { (key, timestamp) ->
                        if (now - timestamp <= DELETION_SUPPRESSION_TIMEOUT_MILLIS && timestamp > 0L) {
                            deletedKeysWithTimestamp[key] = timestamp
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun persist() {
        try {
            Settings.shared.deletedPlaylistIdsJson = Json.encodeToString(deletedKeysWithTimestamp)
        } catch (_: Exception) {
        }
    }

    fun trackDeletedPlaylist(
        id: String,
        timestamp: Long = Clock.System.now().toEpochMilliseconds(),
    ) = synchronized(lock) {
        ensureLoaded()
        deletedKeysWithTimestamp["playlist:${id.removePrefix("VL")}"] = timestamp
        persist()
    }

    fun trackDeletedSong(id: String) =
        synchronized(lock) {
            ensureLoaded()
            deletedKeysWithTimestamp["song:$id"] = Clock.System.now().toEpochMilliseconds()
            persist()
        }

    fun isDeleted(
        key: String,
        now: Long = Clock.System.now().toEpochMilliseconds(),
    ): Boolean =
        synchronized(lock) {
            ensureLoaded()
            val timestamp = deletedKeysWithTimestamp[key] ?: return@synchronized false
            if (now - timestamp > DELETION_SUPPRESSION_TIMEOUT_MILLIS) {
                deletedKeysWithTimestamp.remove(key)
                persist()
                return@synchronized false
            }
            true
        }

    fun isDeleted(
        item: YTItem,
        now: Long = Clock.System.now().toEpochMilliseconds(),
    ): Boolean = isDeleted(item.librarySearchKey(), now)

    fun filterDeleted(
        items: List<YTItem>,
        now: Long = Clock.System.now().toEpochMilliseconds(),
    ): List<YTItem> =
        synchronized(lock) {
            ensureLoaded()
            items.filterNot { isDeleted(it, now) }
        }

    fun reconcile(currentRemoteKeys: Set<String>) =
        synchronized(lock) {
            ensureLoaded()
            if (deletedKeysWithTimestamp.isEmpty()) return@synchronized
            val iterator = deletedKeysWithTimestamp.entries.iterator()
            var changed = false
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.key !in currentRemoteKeys) {
                    iterator.remove()
                    changed = true
                }
            }
            if (changed) {
                persist()
            }
        }

    fun clear() =
        synchronized(lock) {
            ensureLoaded()
            deletedKeysWithTimestamp.clear()
            persist()
        }
}

object PlaylistChanges {
    private val changes = MutableSharedFlow<String>(extraBufferCapacity = 64)
    val flow = changes.asSharedFlow()

    suspend fun notifyChanged(id: String) {
        changes.emit(id.removePrefix("VL"))
    }
}

internal fun storedPlaylistMembership(
    database: MusicDatabase,
    repository: YouTubeRepository,
    playlists: List<PlaylistEntity>,
    songIds: Set<String>,
): Flow<Set<String>> =
    channelFlow {
        if (songIds.isEmpty()) return@channelFlow
        val localPlaylistIds = playlists.filter { remotePlaylistId(it, it.id) == null }.map { it.id }
        val localMembership =
            try {
                database
                    .dao()
                    .playlistSongMembership(localPlaylistIds, songIds.toList())
                    .groupBy({ it.playlistId }, { it.songId })
                    .filterValues { it.toSet().containsAll(songIds) }
                    .keys
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                emptySet()
            }
        val permits = Semaphore(4)
        playlists.forEach { playlist ->
            launch {
                val containsSongs =
                    try {
                        val remoteId = remotePlaylistId(playlist, playlist.id)
                        when {
                            remoteId == null -> {
                                playlist.id in localMembership
                            }

                            else -> {
                                permits.withPermit {
                                    if (songIds.size == 1) {
                                        repository.playlistContainsSong(remoteId, songIds.single())
                                    } else {
                                        repository.playlistSongIds(remoteId).containsAll(songIds)
                                    }
                                }
                            }
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        false
                    }
                if (containsSongs) send(playlist.id)
            }
        }
    }.runningFold(emptySet()) { membership, playlistId -> membership + playlistId }
