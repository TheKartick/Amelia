package com.metrolist.shared.playback.ffmpeg

import com.metrolist.innertubex.sabr.SabrChunk
import com.metrolist.innertubex.sabr.SabrProtocolException
import com.metrolist.innertubex.sabr.findSabrProtocolException
import com.metrolist.shared.playback.SeekableMediaSource
import com.metrolist.shared.storage.AUDIO_RANGE_BYTES
import com.metrolist.shared.youtube.playback.PlaybackResource
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.net.SocketTimeoutException
import java.nio.channels.FileChannel
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.nextDown
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal object DirectMediaRedirectInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        var request = chain.request()
        repeat(6) {
            val url = request.url
            if (!isTrustedDirectMediaEndpoint(url)) {
                throw IOException("Direct media redirect is not a trusted HTTPS endpoint")
            }
            val response = chain.proceed(request)
            if (!response.isRedirect) return response
            val target = response.header("Location")?.let(url::resolve) ?: return response
            response.close()
            request = request.newBuilder().url(target).build()
        }
        throw IOException("Direct media exceeded the redirect limit")
    }
}

internal fun isTrustedDirectMediaEndpoint(url: HttpUrl): Boolean =
    url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty() &&
        (
            url.host == "googlevideo.com" || url.host.endsWith(".googlevideo.com") ||
                url.host == "youtube.com" || url.host.endsWith(".youtube.com")
        ) &&
        url.encodedPath == "/videoplayback"

object DirectPlaybackCache {
    private const val MAX_CAPTURES = 4
    private const val MAX_CAPTURE_BYTES = 512L * 1024 * 1024

    private data class Key(
        val videoId: String,
        val itag: Int?,
        val mimeType: String?,
        val codecs: String?,
        val size: Long,
    )

    private val captures = LinkedHashMap<Key, Capture>()
    private val contentRangePattern = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)")
    private val initializedDirectories = mutableSetOf<File>()

    private fun keyOf(resource: PlaybackResource): Key =
        Key(
            videoId = resource.videoId,
            itag = resource.itag,
            mimeType =
                resource.mimeType
                    ?.substringBefore(';')
                    ?.trim()
                    ?.lowercase(),
            codecs = resource.codecs,
            size = resource.contentLengthBytes ?: 0L,
        )

    fun reconcileDirectory(directory: File) {
        synchronized(initializedDirectories) {
            if (!initializedDirectories.add(directory)) return
            directory.mkdirs()
            directory
                .listFiles()
                ?.filter { it.name.startsWith("playback-") && it.extension == "part" }
                ?.forEach { it.delete() }
        }
    }

    @Synchronized
    fun begin(
        resource: PlaybackResource,
        directory: File,
        budgetBytes: Long,
        prefetch: Boolean = false,
    ): Capture? {
        val size = resource.contentLengthBytes ?: return null
        if (!resource.isDirectFile || !resource.url.startsWith("https://") ||
            budgetBytes < 1024L || size !in 1024L..minOf(budgetBytes, MAX_CAPTURE_BYTES)
        ) {
            return null
        }
        val key = keyOf(resource)
        captures[key]?.let { existing ->
            if (existing.matches(size) && existing.attach(prefetch)) return existing
            captures.remove(key)
            existing.discard()
        }
        while (captures.size >= MAX_CAPTURES ||
            captures.values.sumOf { it.size } + size > budgetBytes
        ) {
            val oldest =
                captures.entries.firstOrNull { !it.value.isAttached() && !it.value.isComplete }
                    ?: captures.entries.firstOrNull { !it.value.isAttached() }
                    ?: return null
            captures.remove(oldest.key)
            oldest.value.discard()
        }
        return Capture(directory, size) { discarded ->
            synchronized(this@DirectPlaybackCache) { captures.remove(key, discarded) }
        }.also {
            captures[key] = it
            it.attach(prefetch)
        }
    }

    fun clear(directory: File? = null) {
        val snapshot = synchronized(this) { captures.values.toList().also { captures.clear() } }
        snapshot.forEach(Capture::discard)
        directory?.let(::reconcileDirectory)
    }

    // Keeps the captures that fit a new cache limit, so a limit change does not cut the song that plays off from the
    // cache. Captures no stream reads go first, and one that alone exceeds the limit goes as well.
    fun retainWithin(budgetBytes: Long) {
        val dropped = mutableListOf<Capture>()
        synchronized(this) {
            dropped += captures.values.filter { it.size > minOf(budgetBytes, MAX_CAPTURE_BYTES) }
            captures.values.removeAll(dropped)
            while (captures.values.sumOf { it.size } > budgetBytes) {
                val evicted = captures.entries.firstOrNull { !it.value.isAttached() } ?: captures.entries.first()
                captures.remove(evicted.key)
                dropped += evicted.value
            }
        }
        dropped.forEach(Capture::discard)
    }

    suspend fun awaitCompletion(
        resource: PlaybackResource,
        httpClient: OkHttpClient = directMediaHttpClient,
    ): Boolean = find(resource)?.awaitCompletion(resource, httpClient) == true

    suspend fun copyComplete(
        resource: PlaybackResource,
        destination: File,
    ): Boolean =
        withContext(Dispatchers.IO) {
            find(resource)?.copyTo(destination) == true
        }

    // Fetches only the ranges playback has not read yet, without waiting for the track to end.
    suspend fun complete(
        resource: PlaybackResource,
        httpClient: OkHttpClient = directMediaHttpClient,
        awaitReady: suspend () -> Unit = {},
    ): Boolean = resource.isDirectFile && find(resource)?.complete(resource, httpClient, awaitReady) == true

    // Share of the track's bytes captured so far, or null when no capture exists for the resource.
    fun coverage(resource: PlaybackResource): Flow<Float>? = find(resource)?.coverage()

    @Synchronized
    private fun find(resource: PlaybackResource): Capture? = resource.contentLengthBytes?.let { captures[keyOf(resource)] }

    class Capture internal constructor(
        private val directory: File,
        internal val size: Long,
        private val onDiscard: (Capture) -> Unit = {},
    ) {
        private val changes = MutableStateFlow(0L)
        private val fills = Mutex()
        private val ranges = mutableListOf<LongRange>()
        private var file: File? = null
        private var output: RandomAccessFile? = null
        private var attachments = 0
        private var playbackAttachments = 0
        private var playbackEnded = false
        private var playbackCompleted = false
        private var completing = false
        private var complete = false
        private var consumed = false
        private var discarded = false
        private var spaceRemaining = 0L

        internal fun matches(expectedSize: Long): Boolean = size == expectedSize && !discarded

        @Synchronized
        internal fun attach(prefetch: Boolean = false): Boolean {
            if (discarded) return false
            attachments++
            if (!prefetch) {
                playbackAttachments++
                playbackEnded = false
            }
            notifyChanged()
            return true
        }

        @Synchronized
        internal fun isAttached(): Boolean = (attachments > 0 || completing) && !discarded

        val isComplete: Boolean
            @Synchronized get() = complete && !discarded

        @Synchronized
        fun read(
            start: Long,
            length: Int,
        ): ByteArray? {
            if (discarded || ranges.isEmpty()) return null
            if (start < 0L || length <= 0 || start > size - length) return null
            val end = start + length - 1L
            if (ranges.none { it.first <= start && it.last >= end }) return null
            val source = file?.takeIf { it.isFile && it.length() >= start + length } ?: return null
            return try {
                RandomAccessFile(source, "r").use { input ->
                    input.seek(start)
                    ByteArray(length).also(input::readFully)
                }
            } catch (_: Exception) {
                null
            }
        }

        fun record(
            start: Long,
            bytes: ByteArray,
            totalSize: Long,
        ) {
            val invalid =
                synchronized(this) {
                    if (discarded || complete) return
                    if (bytes.isEmpty() || totalSize != size || start < 0 || bytes.size > size - start) {
                        true
                    } else {
                        try {
                            if (output == null) {
                                reconcileDirectory(directory)
                                file =
                                    file?.takeIf { it.isFile } ?: File.createTempFile("playback-", ".part", directory).also {
                                        file = it
                                    }
                                output = RandomAccessFile(file, "rw")
                            }
                            if (spaceRemaining < bytes.size) {
                                spaceRemaining = minOf(8L * 1024 * 1024, directory.usableSpace - 1024 * 1024)
                            }
                            check(spaceRemaining >= bytes.size)
                            output!!.seek(start)
                            output!!.write(bytes)
                            spaceRemaining -= bytes.size
                            var first = start
                            var last = start + bytes.size - 1L
                            val iterator = ranges.iterator()
                            while (iterator.hasNext()) {
                                val range = iterator.next()
                                if (range.first <= last + 1L && range.last + 1L >= first) {
                                    first = minOf(first, range.first)
                                    last = maxOf(last, range.last)
                                    iterator.remove()
                                }
                            }
                            ranges.add(first..last)
                            ranges.sortBy { it.first }
                            if (ranges.size == 1 && ranges[0].first == 0L && ranges[0].last == size - 1L) {
                                complete = true
                                output!!.close()
                                output = null
                            }
                            notifyChanged()
                            false
                        } catch (_: Exception) {
                            true
                        }
                    }
                }
            if (invalid) discard()
        }

        fun close(
            prefetch: Boolean = false,
            playbackCompleted: Boolean = false,
        ) {
            synchronized(this) {
                if (discarded) return
                if (attachments > 0) attachments--
                if (!prefetch) {
                    if (playbackCompleted) this.playbackCompleted = true
                    if (playbackAttachments > 0) playbackAttachments--
                    if (playbackAttachments == 0 && !complete) playbackEnded = true
                }
                if (attachments == 0) {
                    runCatching { output?.close() }
                    output = null
                }
            }
            if (consumed) discard() else notifyChanged()
        }

        internal fun missingRanges(): List<LongRange> =
            synchronized(this) {
                if (discarded || size <= 0L) return emptyList()
                if (ranges.isEmpty()) return listOf(0L until size)
                val gaps = mutableListOf<LongRange>()
                var cursor = 0L
                for (range in ranges) {
                    if (range.first > cursor) {
                        gaps.add(cursor until range.first)
                    }
                    cursor = maxOf(cursor, range.last + 1L)
                }
                if (cursor < size) {
                    gaps.add(cursor until size)
                }
                gaps
            }

        internal suspend fun awaitCompletion(
            resource: PlaybackResource? = null,
            httpClient: OkHttpClient = directMediaHttpClient,
        ): Boolean {
            changes.first {
                synchronized(this) { discarded || complete || playbackEnded }
            }
            if (synchronized(this) { complete && !discarded }) return true
            if (synchronized(this) { discarded || !playbackCompleted } || resource == null) return false
            return fillGaps(resource, httpClient)
        }

        internal suspend fun complete(
            resource: PlaybackResource,
            httpClient: OkHttpClient,
            awaitReady: suspend () -> Unit,
        ): Boolean = isComplete || fillGaps(resource, httpClient, awaitReady)

        internal fun coverage(): Flow<Float> =
            changes
                .map {
                    synchronized(this) {
                        when {
                            discarded -> 0f

                            complete -> 1f

                            // Float rounding can reach 1 for a large file with bytes still missing, so a partial capture stays below it.
                            else -> minOf((ranges.sumOf { it.last - it.first + 1L }.toDouble() / size).toFloat(), 1f.nextDown())
                        }
                    }
                }.distinctUntilChanged()

        // One fill at a time, so a caller that waited finds the ranges already fetched.
        private suspend fun fillGaps(
            resource: PlaybackResource,
            httpClient: OkHttpClient,
            awaitReady: suspend () -> Unit = {},
        ): Boolean = fills.withLock { fillMissingRanges(resource, httpClient, awaitReady) }

        private suspend fun fillMissingRanges(
            resource: PlaybackResource,
            httpClient: OkHttpClient,
            awaitReady: suspend () -> Unit,
        ): Boolean {
            synchronized(this) {
                if (discarded || complete) return isComplete
                completing = true
            }
            // Requests stay within the stream's range chunk, as playback's and downloads' do: some clients' streams only
            // take ranges of that size.
            val chunkSize = resource.rangeChunkSizeBytes.coerceIn(1L, AUDIO_RANGE_BYTES)
            try {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    // Looked up for each request, so what playback captured meanwhile is not fetched again.
                    val gap = missingRanges().firstOrNull() ?: return isComplete
                    if (!fetchRange(resource, gap.first, minOf(gap.last, gap.first + chunkSize - 1L), httpClient, awaitReady)) {
                        return isComplete
                    }
                }
            } finally {
                synchronized(this) {
                    completing = false
                    if (attachments == 0 && !complete) {
                        runCatching { output?.close() }
                        output = null
                    }
                }
            }
        }

        private suspend fun fetchRange(
            resource: PlaybackResource,
            start: Long,
            end: Long,
            httpClient: OkHttpClient,
            awaitReady: suspend () -> Unit,
        ): Boolean =
            withContext(Dispatchers.IO) {
                val request =
                    Request
                        .Builder()
                        .url(resource.url)
                        .apply { resource.headers.forEach { (name, value) -> header(name, value) } }
                        .header("Accept", "*/*")
                        .header("Accept-Encoding", "identity")
                        .header("Range", "bytes=$start-$end")
                        .build()
                val call = httpClient.newCall(request)
                // Cancelling the fill, playback completing the capture or clearing the cache must also stop a request that
                // is blocked on the network.
                val cancelCall =
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            changes.first { synchronized(this@Capture) { complete || discarded } }
                        } finally {
                            call.cancel()
                        }
                    }
                try {
                    call.execute().use { response ->
                        // Only the requested bytes of this exact file may fill the capture.
                        val matches =
                            when (response.code) {
                                206 -> {
                                    response
                                        .header("Content-Range")
                                        ?.trim()
                                        ?.let(contentRangePattern::matchEntire)
                                        ?.groupValues
                                        ?.let { (_, first, last, total) ->
                                            first.toLongOrNull() == start && last.toLongOrNull() == end && total.toLongOrNull() == size
                                        } == true
                                }

                                // Without a known length a full response cannot show that it is this file.
                                200 -> {
                                    start == 0L && response.body.contentLength() == size
                                }

                                else -> {
                                    false
                                }
                            }
                        if (!matches) return@withContext false
                        // A server that ignores the range sends the whole file. The fill keeps all of it, because the check
                        // above refuses a full response to its next request, which starts past byte 0.
                        val last = if (response.code == 200) size - 1L else end
                        val stream = response.body.byteStream()
                        val buffer = ByteArray(64 * 1024)
                        var current = start
                        while (current <= last) {
                            currentCoroutineContext().ensureActive()
                            awaitReady()
                            // Playback can complete the capture meanwhile, and clearing the cache discards it.
                            if (synchronized(this@Capture) { complete || discarded }) break
                            val toRead = minOf(buffer.size.toLong(), last - current + 1L).toInt()
                            val count = stream.read(buffer, 0, toRead)
                            if (count < 0) break
                            record(current, buffer.copyOf(count), size)
                            current += count
                        }
                        current > last
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                } finally {
                    cancelCall.cancel()
                }
            }

        internal fun copyTo(destination: File): Boolean {
            val copied =
                synchronized(this) {
                    if (!complete || consumed || discarded) return false
                    val source = file?.takeIf { it.length() == size } ?: return false
                    try {
                        source.copyTo(destination, overwrite = true)
                        consumed = true
                        true
                    } catch (_: Exception) {
                        destination.delete()
                        false
                    }
                }
            if (copied) {
                if (synchronized(this) { attachments == 0 }) discard()
            }
            return copied
        }

        fun discard() {
            synchronized(this) {
                if (discarded) return
                discarded = true
                complete = false
                runCatching { output?.close() }
                output = null
                file?.delete()
                file = null
                ranges.clear()
                notifyChanged()
            }
            onDiscard(this)
        }

        private fun notifyChanged() {
            changes.value++
        }
    }
}

internal interface SeekableMediaInput : SeekableMediaSource

internal interface PlaybackPositionInput {
    val streamFailure: Throwable?

    fun updatePlaybackPosition(positionMs: Long)

    fun beginPlaybackSeek(positionMs: Long) = updatePlaybackPosition(positionMs)

    fun endPlaybackSeek(positionMs: Long) = updatePlaybackPosition(positionMs)
}

@Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
class SabrInputStream(
    override val mediaSize: Long?,
    private val streamFactory: (initialPlayerTimeMs: Long, playbackPositionMs: () -> Long) -> Flow<SabrChunk>,
    private val expectedDurationMs: Long? = null,
    private val startupTimeoutMs: Long = DEFAULT_STARTUP_TIMEOUT_MS,
    private val readTimeoutMs: Long = DEFAULT_READ_TIMEOUT_MS,
    private val seekPrerollMs: Long = DEFAULT_SEEK_PREROLL_MS,
    startImmediately: Boolean = true,
    tempDirectory: File = File(checkNotNull(System.getProperty("java.io.tmpdir")) { "JVM temporary directory is unavailable" }),
) : InputStream(),
    SeekableMediaInput,
    PlaybackPositionInput {
    private val stateLock = Object()
    private val playbackPositionLock = Object()
    private val cacheCommitLock = Any()
    private var backing = CacheBacking(tempDirectory, mediaSize)
    private val cacheLock get() = backing
    private val cacheFile get() = backing.data
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var playbackPositionMs = 0L
    private var playbackSeekInProgress = false

    @Volatile
    private var closed = false

    @Volatile
    private var failure: Throwable? = null

    private val cachedRanges = mutableListOf<LongRange>()
    private val cachedChunkEndTimes = mutableMapOf<Long, Long>()
    private var readPosition = 0L
    private var completed = false
    private var receivedMedia = false

    @Volatile
    private var producerGeneration = 0L
    private var producer: Job? = null
    private var producerSuspended = false
    private var producerInitialPlayerTimeMs = 0L
    private var startupDeadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(startupTimeoutMs)

    init {
        require(mediaSize == null || mediaSize >= 0L) { "SABR media size must not be negative" }
        require(expectedDurationMs == null || expectedDurationMs >= 0L) { "SABR duration must not be negative" }
        require(startupTimeoutMs > 0L) { "SABR startup timeout must be positive" }
        require(readTimeoutMs > 0L) { "SABR read timeout must be positive" }
        require(seekPrerollMs >= 0L) { "SABR seek preroll must not be negative" }
        if (startImmediately) startProducer(0L)
    }

    fun shareCachedDataFrom(source: SabrInputStream) {
        if (source === this || mediaSize != source.mediaSize) return
        // Only unopened replacements can acquire backing; no replacement-to-source lock nesting.
        val snapshot =
            synchronized(source.stateLock) {
                if (source.closed || source.failure != null) return
                source.backing.retain()
                CacheSnapshot(source.backing, source.cachedRanges.toList(), source.cachedChunkEndTimes.toMap(), source.completed)
            }
        try {
            synchronized(stateLock) {
                check(producer == null && !closed && cachedRanges.isEmpty())
                backing.release()
                backing = snapshot.backing
                cachedRanges.addAll(snapshot.ranges)
                cachedChunkEndTimes.putAll(snapshot.times)
                receivedMedia = cachedRanges.isNotEmpty()
                completed = isFullyCached() || (snapshot.completed && cachedRanges.singleOrNull()?.first == 0L)
            }
        } catch (error: Throwable) {
            snapshot.backing.release()
            throw error
        }
    }

    fun suspendProducer() {
        synchronized(stateLock) {
            if (closed || producerSuspended) return
            producerSuspended = true
            producerGeneration++
            producer?.cancel()
            producer = null
            stateLock.notifyAll()
        }
    }

    fun resumeProducer(positionMs: Long) {
        updatePlaybackPosition(positionMs)
        synchronized(stateLock) {
            if (closed || !producerSuspended) return
            producerSuspended = false
            startIfNeeded(readPosition)
            stateLock.notifyAll()
        }
    }

    private fun startIfNeeded(position: Long) {
        if (producer != null || completed || closed || producerSuspended || failure != null) return
        val target = synchronized(playbackPositionLock) { (playbackPositionMs - seekPrerollMs).coerceAtLeast(0L) }
        val prefixEnd = cachedEndAt(0L)
        startProducer(if (position == 0L && prefixEnd == null) 0L else maxOf(target, cachedChunkEndTimes[prefixEnd] ?: 0L))
    }

    private fun startProducer(initialPlayerTimeMs: Long) {
        val generation =
            synchronized(stateLock) {
                synchronized(cacheCommitLock) {
                    producerGeneration++
                    failure = null
                    completed = false
                    producerInitialPlayerTimeMs = initialPlayerTimeMs
                    if (!receivedMedia) {
                        startupDeadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(startupTimeoutMs)
                    }
                    producerGeneration
                }
            }
        producer?.cancel()
        producer =
            scope.launch {
                try {
                    streamFactory(initialPlayerTimeMs) { synchronized(playbackPositionLock) { playbackPositionMs } }
                        .collect { append(generation, it) }
                    synchronized(stateLock) {
                        if (closed || producerGeneration != generation) return@launch
                        val lastMediaEndMs = cachedChunkEndTimes.values.maxOrNull()
                        val minimumCompleteEndMs = expectedDurationMs?.minus(EARLY_END_TOLERANCE_MS)?.coerceAtLeast(0L)
                        if (minimumCompleteEndMs != null && lastMediaEndMs != null && lastMediaEndMs < minimumCompleteEndMs) {
                            failure =
                                IOException(
                                    "SABR stream ended at $lastMediaEndMs ms before expected duration $expectedDurationMs ms",
                                )
                        }
                        completed = true
                        stateLock.notifyAll()
                    }
                } catch (cancelled: CancellationException) {
                    recordFailure(generation, cancelled)
                } catch (error: Throwable) {
                    recordFailure(generation, error)
                }
            }
    }

    override val mediaPosition: Long
        get() = synchronized(stateLock) { readPosition }

    override val bufferedBytePosition: Long
        get() = synchronized(stateLock) { cachedEndAt(readPosition) ?: readPosition }

    override val streamFailure: Throwable?
        get() = failure

    override fun read(): Int {
        val byte = ByteArray(1)
        return if (read(byte, 0, 1) < 0) -1 else byte[0].toInt() and 0xff
    }

    override fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        checkBounds(buffer, offset, length)
        if (length == 0) return 0
        val position = synchronized(stateLock) { readPosition }
        val count = readAtMediaPosition(position, buffer, offset, length)
        if (count > 0) {
            synchronized(stateLock) {
                if (readPosition == position) readPosition += count
            }
        }
        return count
    }

    override fun readAtMediaPosition(
        position: Long,
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        checkBounds(buffer, offset, length)
        require(position >= 0L) { "SABR read position must not be negative" }
        if (length == 0) return 0
        mediaSize?.let {
            require(position <= it) { "SABR read position exceeds media size" }
            if (position == it) return -1
        }

        val count: Int
        synchronized(stateLock) {
            startIfNeeded(position)
            var availableEnd = cachedEndAt(position)
            var readDeadlineNanos =
                if (receivedMedia) {
                    System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(readTimeoutMs)
                } else {
                    startupDeadlineNanos
                }
            while (!closed && failure == null && !completed && availableEnd == null) {
                try {
                    if (producerSuspended) {
                        stateLock.wait()
                        readDeadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(readTimeoutMs)
                        availableEnd = cachedEndAt(position)
                        continue
                    }
                    val remainingNanos = readDeadlineNanos - System.nanoTime()
                    if (remainingNanos <= 0L) {
                        failure =
                            SocketTimeoutException(
                                if (receivedMedia) {
                                    "SABR stream stalled while waiting for media"
                                } else {
                                    "SABR stream produced no media before the startup deadline"
                                },
                            )
                        completed = true
                        break
                    }
                    val remainingMillis =
                        TimeUnit.NANOSECONDS
                            .toMillis(remainingNanos)
                            .coerceAtLeast(1L)
                    stateLock.wait(remainingMillis)
                } catch (error: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("SABR read interrupted").apply { initCause(error) }
                }
                availableEnd = cachedEndAt(position)
            }
            if (availableEnd == null) {
                if (!closed && completed && failure == null && (mediaSize != null || cachedRanges.any { it.first > position })) {
                    failure = IOException("SABR stream ended before media byte $position")
                }
                failure?.let { error ->
                    throw IOException("SABR stream failed", error)
                }
            }
            if (closed || availableEnd == null) return -1

            count = minOf(length.toLong(), availableEnd - position).toInt()
        }

        synchronized(cacheLock) {
            if (closed) return -1
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("SABR read interrupted")
            // Media3 interrupts cancelled loads. FileChannel would close the shared cache on interruption.
            cacheFile.seek(position)
            cacheFile.readFully(buffer, offset, count)
        }
        return count
    }

    override fun seekToMediaPosition(position: Long): Long {
        require(position >= 0L) { "SABR seek position must not be negative" }
        mediaSize?.let { require(position <= it) { "SABR seek position exceeds media size" } }
        synchronized(stateLock) {
            check(!closed) { "SABR stream is closed" }
            readPosition = position
            if (failure?.findSabrProtocolException() != null) return position
            if (producerSuspended) return position
            if (producer == null) {
                if (position < (mediaSize ?: Long.MAX_VALUE)) startIfNeeded(position)
                return position
            }
            if (position < (mediaSize ?: Long.MAX_VALUE) && !isFullyCached()) {
                val uncached = cachedEndAt(position) == null
                val targetTimeMs =
                    synchronized(playbackPositionLock) {
                        if (position == 0L && uncached) 0L else (playbackPositionMs - seekPrerollMs).coerceAtLeast(0L)
                    }
                val shouldRestart =
                    (
                        targetTimeMs < producerInitialPlayerTimeMs &&
                            (cachedChunkEndTimes[cachedEndAt(position)] ?: Long.MIN_VALUE) < producerInitialPlayerTimeMs
                    ) ||
                        (
                            uncached && (
                                completed || producer?.isActive != true ||
                                    (producerInitialPlayerTimeMs == 0L && targetTimeMs > 0L) ||
                                    (targetTimeMs - producerInitialPlayerTimeMs) >= SEEK_RESTART_THRESHOLD_MS
                            )
                        )
                if (shouldRestart) {
                    startProducer(targetTimeMs)
                }
            }
        }
        return position
    }

    override fun updatePlaybackPosition(positionMs: Long) {
        synchronized(playbackPositionLock) {
            if (!playbackSeekInProgress) {
                playbackPositionMs = positionMs.coerceAtLeast(0L)
            }
        }
    }

    override fun beginPlaybackSeek(positionMs: Long) {
        synchronized(playbackPositionLock) {
            playbackSeekInProgress = true
            playbackPositionMs = positionMs.coerceAtLeast(0L)
        }
    }

    override fun endPlaybackSeek(positionMs: Long) {
        synchronized(playbackPositionLock) {
            playbackPositionMs = positionMs.coerceAtLeast(0L)
            playbackSeekInProgress = false
        }
    }

    private fun cancelStream(): Boolean {
        synchronized(stateLock) {
            if (closed) return false
            closed = true
            stateLock.notifyAll()
        }
        scope.cancel()
        return true
    }

    override fun close() {
        if (cancelStream()) backing.release()
    }

    fun closeAsync(): Job {
        val dispose = cancelStream()
        return CoroutineScope(Dispatchers.IO).launch { if (dispose) backing.release() }
    }

    fun retainCompleteCapture(): CompleteCapture? =
        synchronized(stateLock) {
            val size = mediaSize ?: return null
            if (closed || failure != null || size <= 0L || cachedRanges.singleOrNull() != 0L until size) return null
            backing.retain()
            CompleteCapture(backing, size)
        }

    class CompleteCapture internal constructor(
        private val backing: CacheBacking,
        val size: Long,
    ) : AutoCloseable {
        private var closed = false

        suspend fun copyTo(destination: File): Boolean =
            withContext(Dispatchers.IO) {
                synchronized(this@CompleteCapture) {
                    if (closed) return@withContext false
                    backing.retain()
                }
                try {
                    synchronized(backing) {
                        if (backing.data.length() != size) return@withContext false
                    }
                    destination.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var position = 0L
                        while (position < size) {
                            currentCoroutineContext().ensureActive()
                            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("SABR copy interrupted")
                            val count = minOf(buffer.size.toLong(), size - position).toInt()
                            synchronized(backing) {
                                backing.data.seek(position)
                                backing.data.readFully(buffer, 0, count)
                            }
                            output.write(buffer, 0, count)
                            position += count
                        }
                    }
                    true
                } catch (error: Throwable) {
                    destination.delete()
                    throw error
                } finally {
                    backing.release()
                }
            }

        @Synchronized
        override fun close() {
            if (closed) return
            closed = true
            backing.release()
        }

        fun closeAsync(): Job = CoroutineScope(Dispatchers.IO).launch { close() }
    }

    private data class CacheSnapshot(
        val backing: CacheBacking,
        val ranges: List<LongRange>,
        val times: Map<Long, Long>,
        val completed: Boolean,
    )

    internal class CacheBacking(
        private val directory: File,
        private val size: Long?,
    ) {
        private val references = AtomicInteger(1)
        private var cache: Pair<File, RandomAccessFile>? = null
        val cachedRanges = mutableListOf<LongRange>()
        val data: RandomAccessFile get() = open().second
        val file: File get() = open().first

        private fun open(): Pair<File, RandomAccessFile> {
            cache?.let { return it }
            check(references.get() > 0)
            return createCache(directory, size).also { cache = it }
        }

        fun retain() {
            check(references.getAndIncrement() > 0)
        }

        fun release() {
            val remaining = references.decrementAndGet()
            check(remaining >= 0)
            if (remaining != 0) return
            synchronized(this) {
                cache?.let { (file, data) ->
                    runCatching { data.close() }
                    runCatching { file.delete() }
                }
                cache = null
            }
        }
    }

    private fun append(
        generation: Long,
        chunk: SabrChunk,
    ) {
        if (chunk.data.isEmpty()) return
        val endRangeExclusive = chunk.endRangeExclusive
        if (mediaSize != null && endRangeExclusive > mediaSize) {
            throw IOException("SABR stream exceeded its declared media size")
        }
        synchronized(cacheCommitLock) {
            val cache = backing
            synchronized(cache) {
                if (closed || producerGeneration != generation || backing !== cache) return
                cache.cachedRanges.forEach { cachedRange ->
                    val overlapStart = maxOf(chunk.startRange, cachedRange.first)
                    val overlapEndExclusive = minOf(endRangeExclusive, cachedRange.last + 1L)
                    if (overlapStart < overlapEndExclusive) {
                        val comparisonBuffer = ByteArray(minOf(8_192L, overlapEndExclusive - overlapStart).toInt())
                        var compared = overlapStart
                        while (compared < overlapEndExclusive) {
                            val count = minOf(comparisonBuffer.size.toLong(), overlapEndExclusive - compared).toInt()
                            cache.data.seek(compared)
                            cache.data.readFully(comparisonBuffer, 0, count)
                            val chunkOffset = (compared - chunk.startRange).toInt()
                            for (index in 0 until count) {
                                if (chunk.data[chunkOffset + index] != comparisonBuffer[index]) {
                                    throw SabrProtocolException(
                                        "SABR audio chunk ${chunk.sequenceNumber ?: "unknown"} differs from cached byte " +
                                            (compared + index),
                                    )
                                }
                            }
                            compared += count
                        }
                    }
                }
                cache.data.seek(chunk.startRange)
                cache.data.write(chunk.data)
                cache.cachedRanges.addMergedRange(chunk.startRange until endRangeExclusive)
            }
        }
        synchronized(stateLock) {
            if (closed || producerGeneration != generation) return
            receivedMedia = true
            cachedRanges.addMergedRange(chunk.startRange until endRangeExclusive)
            val startMs = chunk.startMs
            val durationMs = chunk.durationMs
            if (!chunk.isInitialization && startMs != null && durationMs != null &&
                startMs >= 0L && durationMs > 0L && startMs <= Long.MAX_VALUE - durationMs
            ) {
                cachedChunkEndTimes[endRangeExclusive] = startMs + durationMs
            }
            cachedChunkEndTimes.keys.retainAll(cachedRanges.map { it.last + 1L }.toSet())
            if (mediaSize != null && isFullyCached()) {
                completed = true
            }
            stateLock.notifyAll()
        }
    }

    private fun isFullyCached(): Boolean {
        val size = mediaSize ?: return false
        return (cachedEndAt(0L) ?: 0L) >= size
    }

    private fun cachedEndAt(position: Long): Long? = cachedRanges.firstOrNull { position in it }?.let { it.last + 1L }

    private fun recordFailure(
        generation: Long,
        error: Throwable,
    ) {
        synchronized(stateLock) {
            if (closed || producerGeneration != generation) return
            failure = error
            completed = true
            stateLock.notifyAll()
        }
    }

    companion object {
        const val DEFAULT_SEEK_PREROLL_MS = 10_000L
        private const val SEEK_RESTART_THRESHOLD_MS = 15_000L
        private const val DEFAULT_STARTUP_TIMEOUT_MS = 15_000L
        private const val EARLY_END_TOLERANCE_MS = 2_000L

        private const val DEFAULT_READ_TIMEOUT_MS = 90_000L

        fun createCache(
            tempDirectory: File,
            mediaSize: Long?,
        ): Pair<File, RandomAccessFile> {
            require(mediaSize == null || mediaSize >= 0L) { "SABR media size must not be negative" }
            val file = File.createTempFile("metrolist-sabr-", ".media", tempDirectory)
            return try {
                val data = RandomAccessFile(file, "rw")
                runCatching { file.delete() }
                file to data
            } catch (error: Throwable) {
                runCatching { file.delete() }
                throw error
            }
        }
    }
}

/** Inserts [range] and merges it with overlapping or adjacent ranges, keeping the list sorted. */
internal fun MutableList<LongRange>.addMergedRange(range: LongRange) {
    if (range.isEmpty()) return
    this += range
    sortBy(LongRange::first)
    val merged = mutableListOf<LongRange>()
    forEach { current ->
        val previous = merged.lastOrNull()
        if (previous != null && current.first <= previous.last + 1L) {
            merged[merged.lastIndex] = previous.first..maxOf(previous.last, current.last)
        } else {
            merged += current
        }
    }
    clear()
    this += merged
}
