package com.metrolist.shared.storage

import androidx.compose.runtime.snapshotFlow
import coil3.disk.DiskCache
import com.metrolist.shared.api.YouTubeRepository
import com.metrolist.shared.api.playlistSongs
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.entities.CachedAudioEntity
import com.metrolist.shared.db.entities.KIND_DOWNLOAD
import com.metrolist.shared.db.entities.PlaylistEntity
import com.metrolist.shared.db.entities.toSongItem
import com.metrolist.shared.db.loadAndCachePlaylistPage
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.playback.fetchSabrAudio
import com.metrolist.shared.playlist.PlaylistChanges
import com.metrolist.shared.settings.BlockedContent
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.state.SongLikeState
import com.metrolist.shared.utils.Logger
import com.metrolist.shared.youtube.playback.PlaybackResource
import io.ktor.client.HttpClient
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okio.Path

fun audioCacheBudget(
    configuredBytes: Long,
    cachedBytes: Long,
    usableBytes: Long,
    reserveBytes: Long,
    additionalTemporaryBytes: Long = 0L,
    completedTemporaryBytes: Long = 0L,
): Long =
    minOf(
        if (configuredBytes < 0L) Long.MAX_VALUE else configuredBytes,
        (cachedBytes + usableBytes + completedTemporaryBytes - reserveBytes - additionalTemporaryBytes).coerceAtLeast(0L),
    )

internal const val IOS_QUARANTINED_DOWNLOAD_LOCATION = "IOS_APPLICATION_SUPPORT_QUARANTINED"

internal fun quarantineAudioDownload(entry: CachedAudioEntity): CachedAudioEntity =
    entry.copy(cacheLocation = IOS_QUARANTINED_DOWNLOAD_LOCATION)

internal fun isQuarantinedDownload(entry: CachedAudioEntity): Boolean =
    entry.kind == KIND_DOWNLOAD && entry.cacheLocation == IOS_QUARANTINED_DOWNLOAD_LOCATION

internal fun isAvailableDownload(entry: CachedAudioEntity): Boolean = entry.kind == KIND_DOWNLOAD && !isQuarantinedDownload(entry)

internal fun isAvailableCachedAudio(entry: CachedAudioEntity): Boolean = !isQuarantinedDownload(entry)

internal fun canUseDownloadedAudio(
    entry: CachedAudioEntity,
    fileIsValid: Boolean,
): Boolean = isAvailableDownload(entry) && fileIsValid

internal fun rebasedAudioPath(
    filePath: String,
    directory: String,
): String? = filePath.takeUnless { it.startsWith("$directory/") }?.let { "$directory/${it.substringAfterLast('/')}" }

internal fun shouldRetainAudioFile(
    entry: CachedAudioEntity,
    fileIsValid: Boolean,
): Boolean = isQuarantinedDownload(entry) || fileIsValid

internal fun shouldKeepDownloadInsteadOfCache(
    entry: CachedAudioEntity,
    fileIsValid: Boolean,
): Boolean = entry.kind == KIND_DOWNLOAD && shouldRetainAudioFile(entry, fileIsValid)

internal fun matchesAudioFile(
    entry: CachedAudioEntity,
    filePath: String,
): Boolean = entry.filePath == filePath

internal suspend fun <T> replaceAudioAfterCommit(
    previousPath: String?,
    commit: suspend () -> Pair<String, T>,
    deleteFile: (String) -> Unit,
): T =
    withContext(NonCancellable) {
        val (publishedPath, result) = commit()
        if (previousPath != null && previousPath != publishedPath) deleteFile(previousPath)
        result
    }

internal suspend fun removeAudioAfterFileDeletion(
    entry: CachedAudioEntity,
    deleteFile: (String) -> Boolean,
    removeMetadata: suspend (CachedAudioEntity) -> Unit,
): Boolean {
    if (!deleteFile(entry.filePath)) return false
    removeMetadata(entry)
    return true
}

internal fun safeAudioFileId(id: String): String =
    id
        .replace(Regex("[^A-Za-z0-9._-]"), "_")
        .trim('.')
        .take(120)
        .ifBlank { "audio" }

internal fun canWriteAudioChunk(
    writtenBytes: Long,
    chunkBytes: Long,
    availableBytes: Long,
    reservedBytes: Long,
): Boolean {
    if (writtenBytes < 0L || chunkBytes <= 0L || availableBytes < 0L || reservedBytes < 0L) return false
    val writableBytes = (availableBytes - reservedBytes).coerceAtLeast(0L)
    return writtenBytes <= writableBytes && chunkBytes <= writableBytes - writtenBytes
}

internal fun isIosPlayableAudioMimeType(mimeType: String?): Boolean =
    mimeType?.substringBefore(';')?.lowercase()?.let {
        it in setOf("audio/mp4", "audio/aac", "audio/x-m4a", "audio/mpeg", "audio/mp3", "audio/wav", "audio/x-wav")
    } == true

internal fun isCompleteAudioDownload(
    downloadedBytes: Long,
    expectedBytes: Long?,
): Boolean = downloadedBytes >= MINIMUM_AUDIO_BYTES && (expectedBytes == null || expectedBytes == downloadedBytes)

internal fun recoverInterruptedAudioDownload(state: AudioDownloadState): AudioDownloadState =
    if (state == AudioDownloadState.RUNNING) AudioDownloadState.QUEUED else state

internal fun cancelAudioDownload(state: AudioDownloadState): AudioDownloadState =
    if (state == AudioDownloadState.QUEUED || state == AudioDownloadState.RUNNING || state == AudioDownloadState.PAUSED) {
        AudioDownloadState.CANCELLED
    } else {
        state
    }

internal fun shouldKeepTrackedPlaylistRequest(state: AudioDownloadState): Boolean =
    state == AudioDownloadState.PAUSED || state == AudioDownloadState.CANCELLED

internal fun isTrustedAudioDownloadUrl(value: String): Boolean {
    val url = runCatching { Url(value) }.getOrNull() ?: return false
    return url.protocol == URLProtocol.HTTPS && url.port == 443 && url.user == null && url.password == null &&
        (
            url.host == "googlevideo.com" || url.host.endsWith(".googlevideo.com") ||
                url.host == "youtube.com" || url.host.endsWith(".youtube.com")
        ) &&
        url.encodedPath == "/videoplayback"
}

internal fun canFollowAudioDownloadRedirect(
    redirectCount: Int,
    targetUrl: String,
): Boolean = redirectCount in 0 until MAX_AUDIO_DOWNLOAD_REDIRECTS && isTrustedAudioDownloadUrl(targetUrl)

@Serializable
internal enum class AudioDownloadState {
    QUEUED,
    RUNNING,
    PAUSED,
    FAILED,
    COMPLETED,
    CANCELLED,
}

internal const val MAX_AUDIO_DOWNLOAD_REDIRECTS = 5
internal const val MINIMUM_AUDIO_BYTES = 1_024L

internal fun totalAudioSize(sizes: Iterable<Long>): Long =
    sizes.fold(0L) { total, size ->
        val nonNegativeSize = size.coerceAtLeast(0L)
        if (Long.MAX_VALUE - total < nonNegativeSize) Long.MAX_VALUE else total + nonNegativeSize
    }

fun trackedDownloadPlaylistId(id: String): String? =
    when (val normalized = id.removePrefix("VL")) {
        "auto:liked", PlaylistEntity.LIKED_PLAYLIST_ID, "LM" -> "LM"
        PlaylistEntity.DOWNLOADED_PLAYLIST_ID, PlaylistEntity.WEEKLY_MOST_PLAYLIST_ID, PlaylistEntity.MONTHLY_MOST_PLAYLIST_ID -> null
        else -> normalized.takeIf { it.startsWith("PL") || it.startsWith("LP") }
    }

object DownloadedPlaylists {
    private val lock = SynchronizedObject()

    fun ids(): Set<String> =
        synchronized(lock) {
            runCatching { Json.decodeFromString<Set<String>>(Settings.shared.keepDownloadedPlaylistsJson) }
                .getOrDefault(emptySet())
                .mapNotNullTo(mutableSetOf(), ::trackedDownloadPlaylistId)
        }

    fun contains(id: String): Boolean = trackedDownloadPlaylistId(id) in ids()

    fun track(id: String) {
        val normalized = trackedDownloadPlaylistId(id) ?: return
        synchronized(lock) { Settings.shared.keepDownloadedPlaylistsJson = Json.encodeToString(ids() + normalized) }
    }

    fun stop(id: String) {
        val normalized = trackedDownloadPlaylistId(id) ?: return
        synchronized(lock) { Settings.shared.keepDownloadedPlaylistsJson = Json.encodeToString(ids() - normalized) }
    }

    suspend fun songs(
        id: String,
        database: MusicDatabase,
        repository: YouTubeRepository = GlobalYouTubeRepository.instance,
    ): List<SongItem> {
        val normalized = trackedDownloadPlaylistId(id) ?: return emptyList()
        if (normalized == "LM") return SongLikeState.likedSongs.value
        val stored = database.dao().findPlaylistEntity(normalized)
        if (stored == null && normalized.startsWith("LP")) return emptyList()
        if (stored != null && (stored.isLocal || stored.browseId == null)) {
            return database
                .dao()
                .playlistSongs(stored.id)
                .first()
                .map { it.toSongItem() }
        }
        val page = database.loadAndCachePlaylistPage(repository, stored?.id ?: normalized)
        check(!page.isOffline) { "Playlist is only available offline" }
        return BlockedContent.filterItemSections(page.sections).playlistSongs()
    }

    fun observe(
        scope: CoroutineScope,
        database: MusicDatabase,
        enqueue: suspend (String, List<SongItem>) -> Unit,
    ) {
        scope.launch {
            observeDownloadedPlaylists(snapshotFlow { ids() }, { membership(database, it) }, enqueue)
        }
        scope.launch {
            PlaylistChanges.flow.collect { id ->
                if (contains(id)) reconcile(id, database, enqueue)
            }
        }
    }

    suspend fun sync(
        database: MusicDatabase,
        enqueue: suspend (String, List<SongItem>) -> Unit,
    ): Boolean {
        var success = true
        ids().forEach { if (!reconcile(it, database, enqueue)) success = false }
        return success
    }

    private suspend fun reconcile(
        id: String,
        database: MusicDatabase,
        enqueue: suspend (String, List<SongItem>) -> Unit,
    ): Boolean =
        try {
            val refreshed = trackedDownloadPlaylistId(id) != "LM" || SongLikeState.refreshLikesFromRemote(force = true)
            val songs = songs(id, database)
            if (contains(id)) enqueue(id, songs)
            refreshed
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w("DownloadedPlaylists", "Could not reconcile downloaded playlist", error)
            false
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun membership(
        database: MusicDatabase,
        id: String,
    ): Flow<List<SongItem>> {
        if (id == "LM") return SongLikeState.likedSongsFlow
        val dao = database.dao()
        return combine(dao.playlist(id), dao.playlistByBrowseId(id)) { local, remote -> (local ?: remote)?.id }
            .distinctUntilChanged()
            .flatMapLatest { storedId ->
                if (storedId == null) {
                    flowOf(emptyList())
                } else {
                    dao
                        .playlistDownloadMembers(storedId)
                        .map { rows -> rows.filterNot { it.isLocal }.map { it.songId }.distinct() }
                        .distinctUntilChanged()
                        .map { ids ->
                            val songs = dao.getSongsByIds(ids).associateBy { it.id }
                            ids.mapNotNull { songs[it]?.toSongItem() }
                        }
                }
            }
    }
}

internal suspend fun observeDownloadedPlaylists(
    ids: Flow<Set<String>>,
    membership: (String) -> Flow<List<SongItem>>,
    enqueue: suspend (String, List<SongItem>) -> Unit,
) {
    ids.collectLatest { tracked ->
        coroutineScope {
            tracked.forEach { id ->
                launch {
                    membership(id)
                        .map { songs -> songs.filterNot(SongItem::isLocal).distinctBy(SongItem::id) }
                        .distinctUntilChanged { old, new -> old.map(SongItem::id) == new.map(SongItem::id) }
                        .collect { songs ->
                            try {
                                enqueue(id, songs)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Exception) {
                                Logger.w("DownloadedPlaylists", "Could not enqueue playlist additions", error)
                            }
                        }
                }
            }
        }
    }
}

/** Access is serialized by the download manager's queue mutex. */
internal class IosDownloadQueue(
    encoded: String,
) {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    private val requests = linkedMapOf<String, IosDownloadQueueRequest>()

    init {
        replace(
            runCatching {
                if (encoded.isBlank()) emptyList() else json.decodeFromString<List<IosDownloadQueueRequest>>(encoded)
            }.getOrDefault(emptyList()).map { it.copy(state = recoverInterruptedAudioDownload(it.state)) },
        )
    }

    fun snapshot(): Map<String, IosDownloadQueueRequest> = requests.toMap()

    fun values(): List<IosDownloadQueueRequest> = requests.values.toList()

    fun replace(queue: List<IosDownloadQueueRequest>) {
        requests.clear()
        queue.filterNot { it.state == AudioDownloadState.COMPLETED }.associateByTo(requests) { it.song.id }
    }

    fun update(
        songId: String,
        transform: (IosDownloadQueueRequest) -> IosDownloadQueueRequest,
    ): Boolean {
        val previous = requests[songId] ?: return false
        val next = transform(previous)
        if (previous == next) return false
        if (next.state == AudioDownloadState.COMPLETED) requests.remove(songId) else requests[songId] = next
        return true
    }

    fun cancelRemovedDownload(
        song: SongItem,
        now: Long,
    ) {
        requests[song.id] = IosDownloadQueueRequest(song, AudioDownloadState.CANCELLED, now)
    }

    fun enqueue(
        songs: List<SongItem>,
        downloaded: Set<String>,
        observed: Map<String, IosDownloadQueueRequest>,
        preserveBlockedRequests: Boolean,
        now: Long,
    ): Int {
        var added = 0
        for (song in songs) {
            if (song.isUnavailable) continue
            val current = requests[song.id]
            if (current != observed[song.id] || song.id in downloaded) continue
            if (current?.state == AudioDownloadState.RUNNING || current?.state == AudioDownloadState.QUEUED) continue
            if (preserveBlockedRequests && current?.let { shouldKeepTrackedPlaylistRequest(it.state) } == true) continue
            requests.remove(song.id)
            requests[song.id] = IosDownloadQueueRequest(song = song, enqueuedAt = now)
            added++
        }
        return added
    }

    fun encode(): String = if (requests.isEmpty()) "" else json.encodeToString(requests.values.toList())
}

@Serializable
internal data class IosDownloadQueueRequest(
    val song: SongItem,
    val state: AudioDownloadState = AudioDownloadState.QUEUED,
    val enqueuedAt: Long,
    val updatedAt: Long = enqueuedAt,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long? = null,
    val attemptCount: Int = 0,
    val lastError: String? = null,
)

internal class ReadThroughAudio(
    private val client: HttpClient,
    private val resource: PlaybackResource,
    private val maxBytes: Long,
    scope: CoroutineScope,
    private val write: (Long, ByteArray, Int) -> Unit,
    private val read: (Long, Int) -> ByteArray,
    private val resourceForRequest: () -> PlaybackResource = { resource },
    private val onRequestFinished: () -> Unit = {},
) {
    private val job = SupervisorJob(scope.coroutineContext[Job])
    private val fetchScope = CoroutineScope(scope.coroutineContext + job)
    private val lock = SynchronizedObject()
    private val slots = Semaphore(4)
    private val requests = mutableMapOf<Long, Request>()
    private val writtenEnds = mutableMapOf<Long, Long>()
    private val changes = MutableStateFlow(0L)
    private val chunkSize = resource.rangeChunkSizeBytes.coerceIn(1L, AUDIO_RANGE_BYTES)
    private var total = resource.contentLengthBytes?.takeIf { it > 0L }
    private var mimeType = resource.mimeType
    private var wholeResponse = resource.isSabr
    private var closed = false
    private var acceptingRequests = true

    val reservation: Long get() = synchronized(lock) { if (closed) 0L else total ?: maxBytes }

    val pendingBytes: Long
        get() =
            synchronized(lock) {
                var end = 0L
                var written = 0L
                for ((start, rangeEnd) in writtenEnds.toList().sortedBy { it.first }) {
                    written += (rangeEnd - maxOf(start, end)).coerceAtLeast(0L)
                    end = maxOf(end, rangeEnd)
                }
                (reservation - written).coerceAtLeast(0L)
            }

    private class Request(
        val start: Long,
    ) {
        val metadata = CompletableDeferred<Pair<String?, Long>>()
        lateinit var result: Deferred<Unit>
        var availableEnd = start
        var failure: Throwable? = null
    }

    suspend fun information(): Pair<String?, Long> = request(0L).metadata.await()

    suspend fun readAt(
        offset: Long,
        length: Int,
    ): ByteArray {
        require(offset >= 0L && length > 0)
        val size = information().second
        if (offset >= size) return ByteArray(0)
        val request = request(offset / chunkSize * chunkSize)
        while (true) {
            val revision = changes.value
            val bytes =
                synchronized(lock) {
                    check(!closed)
                    request.failure?.let { throw it }
                    val count = minOf(length.toLong(), size - offset, request.availableEnd - offset)
                    if (count <= 0L) {
                        null
                    } else {
                        read(offset, count.toInt()).also {
                            check(it.size == count.toInt()) { "Captured audio is incomplete" }
                        }
                    }
                }
            if (bytes != null) return bytes
            changes.first { it != revision }
        }
    }

    suspend fun copyComplete(
        mayContinue: () -> Boolean = { true },
        copy: (String?, Long) -> Unit,
    ) {
        check(mayContinue()) { "Playback cache publication was invalidated" }
        val size = information().second
        var offset = 0L
        while (offset < size) {
            check(mayContinue()) { "Playback cache publication was invalidated" }
            request(offset).result.await()
            offset += if (wholeResponse) size - offset else minOf(chunkSize, size - offset)
        }
        val type =
            synchronized(lock) {
                check(!closed && mayContinue()) { "Playback cache publication was invalidated" }
                check(isCompleteAudioDownload(size, resource.contentLengthBytes?.takeIf { it > 0L }))
                mimeType
            }
        copy(type, size)
    }

    fun cancelPendingRequests() =
        synchronized(lock) {
            acceptingRequests = false
            requests.values.forEach {
                if (!it.result.isCompleted) {
                    it.result.cancel()
                    it.metadata.cancel()
                }
            }
        }

    fun resumeRequests() = synchronized(lock) { acceptingRequests = true }

    fun close(closeFile: () -> Unit) =
        synchronized(lock) {
            if (closed) return@synchronized
            closed = true
            acceptingRequests = false
            job.cancel()
            requests.values.forEach { it.metadata.cancel() }
            changes.value++
            // All file access holds this lock, so eviction can reclaim disk space synchronously.
            closeFile()
        }

    private suspend fun request(offset: Long): Request {
        val context = currentCoroutineContext()
        return synchronized(lock) {
            context.ensureActive()
            check(job.isActive && acceptingRequests) { "Playback capture is closed or unused" }
            val start = if (wholeResponse) 0L else offset
            requests[start]?.takeUnless { it.result.isCancelled }?.let { return@synchronized it }
            val request = Request(start)
            request.result =
                fetchScope.async(start = CoroutineStart.LAZY) {
                    try {
                        slots.withPermit {
                            val expected = synchronized(lock) { total }
                            val currentResource = resourceForRequest().copy(rangeChunkSizeBytes = chunkSize)
                            val writeBytes: suspend (Long, ByteArray, Int) -> Unit = { position, bytes, length ->
                                val context = currentCoroutineContext()
                                synchronized(lock) {
                                    context.ensureActive()
                                    check(!closed)
                                    write(position, bytes, length)
                                    writtenEnds[start] = maxOf(writtenEnds[start] ?: start, position + length)
                                    request.availableEnd = position + length
                                    changes.value++
                                }
                            }
                            val result =
                                if (currentResource.isSabr) {
                                    // shortcut: prepare the whole SABR file, use progressive fragments when startup latency requires it.
                                    val size = fetchSabrAudio(client, currentResource, maxBytes, write = writeBytes)
                                    AudioRangeResult(currentResource.mimeType, size, size, partial = false)
                                } else {
                                    fetchAudioRange(
                                        client,
                                        currentResource,
                                        start,
                                        expected,
                                        maxBytes,
                                        onResponse = { mime, size, partial ->
                                            // AVFoundation needs a length before decoding; leave unbounded streams to native HTTPS.
                                            checkNotNull(size) { "Playback capture requires an audio length" }
                                            val context = currentCoroutineContext()
                                            synchronized(lock) {
                                                context.ensureActive()
                                                check(!closed)
                                                if (start == 0L) wholeResponse = !partial
                                                mimeType = mime ?: mimeType
                                                total = size
                                                request.metadata.complete(mimeType to size)
                                            }
                                        },
                                        write = writeBytes,
                                    )
                                }
                            synchronized(lock) {
                                check(isCompleteAudioDownload(result.total, total)) { "Captured audio length does not match" }
                                total = result.total
                                mimeType = result.mimeType ?: mimeType
                                request.metadata.complete(mimeType to result.total)
                            }
                        }
                    } catch (error: Throwable) {
                        synchronized(lock) {
                            request.failure = error
                            request.metadata.completeExceptionally(error)
                            changes.value++
                        }
                        throw error
                    } finally {
                        onRequestFinished()
                    }
                }
            requests[start] = request
            request.result.start()
            request
        }
    }
}

class ResizableImageDiskCache(
    override val directory: Path,
    maxSizeBytes: Long,
) : DiskCache {
    private val lock = SynchronizedObject()
    private var requestedSize = maxSizeBytes.also { require(it >= 0) }
    private var activeHandles = 0
    private var closed = false
    private var delegate = createCache()

    private fun createCache(): DiskCache {
        val builder = DiskCache.Builder().directory(directory).maxSizeBytes(requestedSize.coerceAtLeast(1))
        val cache = builder.build()
        if (requestedSize == 0L) {
            cache.clear()
        } else if (cache.size > requestedSize) {
            // Coil trims a loaded journal on shutdown, not when it first reads the smaller budget.
            cache.shutdown()
            return builder.build()
        }
        return cache
    }

    override val fileSystem get() = synchronized(lock) { delegate.fileSystem }
    override val size get() = synchronized(lock) { delegate.size }
    override val maxSize get() = synchronized(lock) { requestedSize }

    fun resize(maxSizeBytes: Long) =
        synchronized(lock) {
            require(maxSizeBytes >= 0)
            check(!closed)
            requestedSize = maxSizeBytes
            applyPendingSize()
        }

    private fun applyPendingSize() {
        // Open Coil snapshots/editors own files; never reopen their directory until they finish.
        if (!closed && activeHandles == 0 && delegate.maxSize != requestedSize.coerceAtLeast(1)) {
            delegate.shutdown()
            delegate = createCache()
        }
        if (!closed && activeHandles == 0 && requestedSize == 0L) delegate.clear()
    }

    private fun canOpen() = !closed && requestedSize > 0 && delegate.maxSize == requestedSize

    override fun openSnapshot(key: String): DiskCache.Snapshot? =
        synchronized(lock) {
            if (canOpen()) delegate.openSnapshot(key)?.let(::Snapshot) else null
        }

    override fun openEditor(key: String): DiskCache.Editor? =
        synchronized(lock) {
            if (canOpen()) delegate.openEditor(key)?.let(::Editor) else null
        }

    override fun remove(key: String): Boolean = synchronized(lock) { !closed && delegate.remove(key) }

    override fun clear() =
        synchronized(lock) {
            check(!closed)
            delegate.clear()
        }

    override fun shutdown() =
        synchronized(lock) {
            if (!closed) {
                closed = true
                delegate.shutdown()
            }
        }

    private inner class Snapshot(
        private val snapshot: DiskCache.Snapshot,
    ) : DiskCache.Snapshot {
        private var finished = false

        init {
            activeHandles++
        }

        override val metadata get() = snapshot.metadata
        override val data get() = snapshot.data

        override fun close() =
            synchronized(lock) {
                if (!finished) {
                    finished = true
                    try {
                        snapshot.close()
                    } finally {
                        activeHandles--
                        applyPendingSize()
                    }
                }
            }

        override fun closeAndOpenEditor(): DiskCache.Editor? =
            synchronized(lock) {
                if (finished) return@synchronized null
                finished = true
                try {
                    snapshot.closeAndOpenEditor()?.let(::Editor)
                } finally {
                    activeHandles--
                    applyPendingSize()
                }
            }
    }

    private inner class Editor(
        private val editor: DiskCache.Editor,
    ) : DiskCache.Editor {
        private var finished = false

        init {
            activeHandles++
        }

        override val metadata get() = editor.metadata
        override val data get() = editor.data

        private fun <T> finish(block: () -> T): T =
            synchronized(lock) {
                check(!finished)
                finished = true
                try {
                    block()
                } finally {
                    activeHandles--
                    applyPendingSize()
                }
            }

        override fun commit() = finish { editor.commit() }

        override fun abort() = finish { editor.abort() }

        override fun commitAndOpenSnapshot(): DiskCache.Snapshot? = finish { editor.commitAndOpenSnapshot()?.let(::Snapshot) }
    }
}
