package com.metrolist.shared.playback

import androidx.compose.runtime.staticCompositionLocalOf
import com.metrolist.innertubex.extraction.StreamDiagnostics
import com.metrolist.innertubex.extraction.StreamResolveException
import com.metrolist.innertubex.extraction.strategy.PlaybackClientCatalog
import com.metrolist.innertubex.sabr.ExperimentalSabrApi
import com.metrolist.innertubex.sabr.SabrAudioStream
import com.metrolist.innertubex.sabr.SabrChunk
import com.metrolist.innertubex.sabr.SabrFailureKind
import com.metrolist.innertubex.sabr.SabrProtocolException
import com.metrolist.innertubex.sabr.SabrResponseDiagnostics
import com.metrolist.shared.cast.CastDevice
import com.metrolist.shared.cast.CastState
import com.metrolist.shared.db.entities.CachedAudioEntity
import com.metrolist.shared.model.RadioQueueChip
import com.metrolist.shared.model.RepeatMode
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.settings.LoudnessLevel
import com.metrolist.shared.settings.MusicVideoQuality
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.state.SongLikeState
import com.metrolist.shared.youtube.playback.PlaybackEventKind
import com.metrolist.shared.youtube.playback.PlaybackEventLog
import com.metrolist.shared.youtube.playback.PlaybackResource
import com.metrolist.shared.youtube.playback.WebPoTokenHealth
import com.metrolist.shared.youtube.playback.playbackFailureCategory
import io.ktor.client.HttpClient
import kotlin.math.abs
import kotlin.math.nextDown
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.tanh
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlin.uuid.Uuid
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.IOException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray

fun canReuseCachedAudio(
    resource: PlaybackResource,
    itag: Int?,
    mimeType: String?,
    codecs: String?,
    fileSize: Long,
): Boolean =
    resource.isDirectFile && resource.itag != null && resource.itag == itag &&
        resource.mimeType != null && resource.mimeType.substringBefore(';') == mimeType?.substringBefore(';') &&
        resource.codecs == codecs && fileSize >= 1024 && resource.contentLengthBytes == fileSize

internal fun hasSameStoredAudio(
    previous: CachedAudioEntity?,
    current: CachedAudioEntity?,
): Boolean =
    if (previous == null || current == null) {
        previous == current
    } else {
        previous.songId == current.songId && previous.filePath == current.filePath && previous.kind == current.kind &&
            previous.fileSize == current.fileSize && previous.mimeType == current.mimeType &&
            previous.cachedAt == current.cachedAt && previous.cacheLocation == current.cacheLocation
    }

data class PlaybackCrossfadeState<T>(
    val nextSong: T,
    val progress: Float,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val outgoingSong: T? = null,
)

class PlaybackCrossfadeController<T> {
    private val mutableState = MutableStateFlow<PlaybackCrossfadeState<T>?>(null)
    val state = mutableState.asStateFlow()

    fun start(
        nextSong: T,
        outgoingSong: T? = null,
        positionMs: Long = 0L,
        durationMs: Long = 0L,
    ) {
        mutableState.value =
            PlaybackCrossfadeState(
                nextSong = nextSong,
                progress = 0f,
                positionMs = positionMs.coerceAtLeast(0L),
                durationMs = durationMs.coerceAtLeast(0L),
                outgoingSong = outgoingSong,
            )
    }

    fun update(
        progress: Float,
        positionMs: Long? = null,
        durationMs: Long? = null,
    ) {
        val current = mutableState.value ?: return
        if (!progress.isFinite()) return
        mutableState.value =
            current.copy(
                progress = maxOf(current.progress, progress.coerceIn(0f, 1f)),
                positionMs = positionMs?.coerceAtLeast(current.positionMs) ?: current.positionMs,
                durationMs = durationMs?.takeIf { it > 0L } ?: current.durationMs,
            )
    }

    fun complete() {
        update(1f)
    }

    fun cancel() {
        mutableState.value = null
    }
}

internal fun playbackInstanceIdForCurrentPlayer(
    playbackInstanceId: Long,
    crossfadeOutgoingInstanceId: Long?,
): Long = crossfadeOutgoingInstanceId ?: playbackInstanceId

fun playbackCrossfadeProgress(
    startPositionMs: Long,
    endPositionMs: Long,
    currentPositionMs: Long,
    outgoingHasEnded: Boolean = false,
): Float {
    if (outgoingHasEnded || endPositionMs <= startPositionMs) return 1f
    return ((currentPositionMs - startPositionMs).toFloat() / (endPositionMs - startPositionMs)).coerceIn(0f, 1f)
}

fun shouldStartPlaybackCrossfade(
    currentPositionMs: Long,
    durationMs: Long,
    fadeDurationMs: Long,
    incomingIsRendering: Boolean,
): Boolean = incomingIsRendering && currentPositionMs > 0L && durationMs - currentPositionMs in 1L..fadeDurationMs

fun songsShareAlbum(
    first: SongItem?,
    second: SongItem?,
): Boolean {
    val firstAlbum = first?.album ?: return false
    val secondAlbum = second?.album ?: return false
    if (!firstAlbum.id.isNullOrBlank() || !secondAlbum.id.isNullOrBlank()) {
        return !firstAlbum.id.isNullOrBlank() && firstAlbum.id == secondAlbum.id
    }
    return firstAlbum.name.isNotBlank() && firstAlbum.name == secondAlbum.name &&
        first.artists.isNotEmpty() &&
        first.artists.map { it.id?.takeIf(String::isNotBlank) ?: it.name }.toSet() ==
        second.artists.map { it.id?.takeIf(String::isNotBlank) ?: it.name }.toSet()
}

fun playbackCrossfadeDurationMs(
    enabled: Boolean,
    preserveSameAlbumGapless: Boolean,
    sameAlbum: Boolean,
    configuredDurationMs: Long,
    outgoingDurationMs: Long,
    incomingDurationMs: Long,
): Long {
    if (!enabled || (preserveSameAlbumGapless && sameAlbum)) return 0L
    return minOf(configuredDurationMs.coerceIn(0L, 15_000L), outgoingDurationMs.coerceAtLeast(0L), incomingDurationMs.coerceAtLeast(0L))
}

fun playbackCrossfadeGains(progress: Float): Pair<Float, Float> {
    if (!progress.isFinite() || progress <= 0f) return 1f to 0f
    if (progress >= 1f) return 0f to 1f
    val t = progress.coerceIn(0f, 1f)
    val shaped = t * t * t * (t * (t * 6f - 15f) + 10f)
    return (1f - shaped).coerceAtLeast(0f) to shaped.coerceAtMost(1f.nextDown())
}

fun playbackNormalizationGain(
    loudnessDb: Double?,
    enabled: Boolean,
    level: LoudnessLevel = LoudnessLevel.BALANCED,
    perceptualLoudnessDb: Double? = null,
): Float {
    if (!enabled) return 1f
    val measuredLufs =
        perceptualLoudnessDb?.takeIf { it.isFinite() }
            ?: loudnessDb?.takeIf { it.isFinite() }?.let { it + LoudnessLevel.AGGRESSIVE.targetLufs }
            ?: return 1f
    val gainMb = ((level.targetLufs - measuredLufs) * 100.0).toInt().coerceIn(-1500, 300)
    return 10.0.pow(gainMb / 2000.0).toFloat()
}

fun playbackOutputGain(
    requestedVolume: Float,
    sleepTimerGain: Float,
    transitionGain: Float,
    normalizationGain: Float = 1f,
): Float =
    (requestedVolume.coerceIn(0f, 1f) * normalizationGain.coerceAtLeast(0f)).coerceAtMost(1f) *
        sleepTimerGain.coerceIn(0f, 1f) *
        transitionGain.coerceIn(0f, 1f)

class InstantSilenceDetector(
    private val sampleRate: Int,
) {
    private var silentFrames = 0L
    val isSilent: Boolean get() = silentFrames >= sampleRate * 2L

    fun frame(peak: Int) {
        silentFrames = if (peak < 256) silentFrames + 1 else 0
    }

    fun reset() {
        silentFrames = 0
    }
}

fun instantSilenceSeekTarget(
    positionMs: Long,
    durationMs: Long,
): Long? {
    if (durationMs <= 15_000L) return null
    return minOf(positionMs + 15_000L, durationMs - 500L).takeIf { it > positionMs }
}

internal fun canUseIosAudioProcessingTap(
    resource: PlaybackResource?,
    url: String,
): Boolean {
    if (resource != null) return resource.isDirectFile || resource.isSabr
    val path = url.substringBefore('?').lowercase()
    return !path.endsWith(".m3u8") && !path.endsWith(".mpd")
}

internal fun PlaybackResource.canRetireIosCaptureFor(
    replacement: PlaybackResource,
    failure: Throwable?,
): Boolean =
    PlaybackRecoveryPolicy.requiresFreshUrl(PlaybackFailureClassifier.fromThrowable(failure)) &&
        (networkUrl != replacement.networkUrl || headers != replacement.headers || sabrBootstrap != replacement.sabrBootstrap)

internal data class IosAudioCaptureFailure(
    val resource: PlaybackResource,
    val startPlaying: Boolean,
    val cause: Throwable? = null,
) {
    val category: PlaybackFailureCategory
        get() =
            PlaybackFailureClassifier.fromThrowable(cause).let {
                if (it == PlaybackFailureCategory.UNKNOWN && resource.isSabr) PlaybackFailureCategory.SABR_PROTOCOL else it
            }

    val shouldExcludeProfile: Boolean
        get() =
            category != PlaybackFailureCategory.URL_EXPIRED &&
                (resource.isSabr || category == PlaybackFailureCategory.CDN_FORBIDDEN)
}

internal class IosAudioRecovery {
    private var videoId: String? = null
    private var aac = false
    private val failedProfiles = mutableSetOf<String>()
    private var urlRefreshesRemaining = 2

    fun select(id: String) {
        if (videoId == id) return
        videoId = id
        aac = false
        failedProfiles.clear()
        urlRefreshesRemaining = 2
    }

    fun forceAac(id: String): Boolean = videoId == id && aac

    fun excludedProfiles(id: String): Set<String> = if (videoId == id) failedProfiles.toSet() else emptySet()

    fun retry(failure: IosAudioCaptureFailure): Boolean {
        if (videoId != failure.resource.videoId) return false
        return if (PlaybackRecoveryPolicy.requiresFreshUrl(failure.category) &&
            (!failure.resource.isSabr || failure.category == PlaybackFailureCategory.URL_EXPIRED)
        ) {
            if (urlRefreshesRemaining <= 0) return false
            if (failure.shouldExcludeProfile && !failedProfiles.add(failure.resource.profileId)) return false
            urlRefreshesRemaining--
            true
        } else if (failure.resource.isSabr) {
            failedProfiles.add(failure.resource.profileId)
        } else if (!aac) {
            aac = true
            true
        } else {
            false
        }
    }
}

internal fun iosPlaybackSampleIntervalMs(uiObserving: Boolean): Long = if (uiObserving) 100L else 1_000L

internal fun nextIosPlaybackBoundaryMs(
    positionMs: Long,
    durationMs: Long,
    fadeDurationMs: Long,
    silenceIntervals: List<SilenceInterval>,
    lastSilenceSkipEndMs: Long,
    preparationDurationMs: Long = durationMs,
): Long? {
    val transitionPoints =
        buildList {
            add(3_001L)
            if (durationMs > 0L) {
                add(durationMs)
                if (fadeDurationMs > 0L) add((durationMs - fadeDurationMs).coerceAtLeast(1L))
            }
            if (preparationDurationMs > 0L) add(minOf(15_000L, (preparationDurationMs - 30_000L).coerceAtLeast(1L)))
            silenceIntervals.forEach { if (it.endMs > lastSilenceSkipEndMs) add(it.startMs) }
        }
    return transitionPoints.filter { it > positionMs }.minOrNull()
}

class ListeningHistoryClock(
    private val nowMs: () -> Long,
) {
    private var startedAtMs: Long? = null
    private var accumulatedMs = 0L
    private var playing = false

    fun update(
        playing: Boolean,
        historyPaused: Boolean,
    ) {
        this.playing = playing
        val now = nowMs()
        startedAtMs?.let { accumulatedMs += (now - it).coerceAtLeast(0L) }
        startedAtMs = now.takeIf { playing && !historyPaused }
    }

    fun setHistoryPaused(paused: Boolean) = update(playing, paused)

    fun elapsedMs(): Long = accumulatedMs + (startedAtMs?.let { (nowMs() - it).coerceAtLeast(0L) } ?: 0L)

    fun reset() {
        startedAtMs = null
        accumulatedMs = 0L
        playing = false
    }
}

internal fun loadedPlaybackBufferEndMs(
    positionMs: Long,
    durationMs: Long,
    ranges: List<Pair<Long, Long>>,
): Long {
    val position = positionMs.coerceAtLeast(0L)
    val end =
        ranges.sortedBy { it.first }.fold(position) { buffered, (start, end) ->
            if (start <= buffered && end >= start) maxOf(buffered, end) else buffered
        }
    return end.coerceAtMost(maxOf(position, durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE))
}

internal class MusicVideoSeekLifecycle {
    var isForeground = false
        private set
    var seekInFlight = false
        private set
    var positionSynchronized = false
        private set
    private var generation = 0L

    fun setForeground(foreground: Boolean) {
        if (isForeground == foreground) return
        isForeground = foreground
        invalidateSeek()
    }

    fun markUnsynchronized() {
        positionSynchronized = false
    }

    fun markSynchronized() {
        positionSynchronized = true
    }

    fun beginSeek(): Long? {
        if (!isForeground || seekInFlight) return null
        seekInFlight = true
        positionSynchronized = false
        return ++generation
    }

    fun cancelSeek() {
        invalidateSeek()
    }

    fun completeSeek(
        completedGeneration: Long,
        finished: Boolean,
        synchronized: Boolean = finished,
    ): Boolean {
        if (completedGeneration != generation) return false
        seekInFlight = false
        if (!isForeground || !finished) return false
        positionSynchronized = synchronized
        return true
    }

    fun isCurrentSeek(completedGeneration: Long): Boolean = completedGeneration == generation

    private fun invalidateSeek() {
        generation++
        seekInFlight = false
        positionSynchronized = false
    }
}

internal fun isMaterialMusicVideoTargetChange(
    targetDeltaMs: Long,
    expectedPlaybackAdvanceMs: Long,
    toleranceMs: Long,
): Boolean = kotlin.math.abs(targetDeltaMs - expectedPlaybackAdvanceMs) > toleranceMs

internal class MusicVideoDriftRetryPolicy(
    private val slowSeekThresholdMs: Long,
    private val maximumSlowSeeks: Int,
) {
    private var consecutiveSlowSeeks = 0

    val exhausted: Boolean
        get() = consecutiveSlowSeeks >= maximumSlowSeeks

    fun recordSeek(
        durationMs: Long,
        succeeded: Boolean = true,
    ) {
        consecutiveSlowSeeks =
            when {
                !succeeded -> consecutiveSlowSeeks + 1
                durationMs > slowSeekThresholdMs -> consecutiveSlowSeeks + 1
                else -> 0
            }
    }

    fun shouldRetry(isUserSeek: Boolean): Boolean = isUserSeek || !exhausted

    fun reset() {
        consecutiveSlowSeeks = 0
    }
}

fun normalizationBoostPcm16(
    sample: Short,
    gain: Float,
): Short {
    if (gain <= 1f) return sample
    val boosted = sample / 32768.0 * gain
    val magnitude = abs(boosted)
    val limited = if (magnitude <= 0.9) boosted else sign(boosted) * (0.9 + 0.1 * tanh((magnitude - 0.9) / 0.1))
    return (limited * 32768.0).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
}

class PauseOnMuteController {
    private var wasMuted: Boolean? = null
    private val _isPausedByMute = MutableStateFlow(false)
    val isPausedByMute = _isPausedByMute.asStateFlow()

    fun reset(muted: Boolean? = null) {
        wasMuted = muted
        cancelResume()
    }

    fun cancelResume() {
        _isPausedByMute.value = false
    }

    fun onVolumeChanged(
        muted: Boolean,
        enabled: Boolean,
        playing: Boolean,
        pause: () -> Unit,
        resume: () -> Unit,
    ) {
        val previouslyMuted = wasMuted
        wasMuted = muted
        if (!enabled || playing) cancelResume()
        if (!enabled || previouslyMuted == null || previouslyMuted == muted) return

        if (muted && playing) {
            pause()
            _isPausedByMute.value = true
        } else if (!muted && _isPausedByMute.value) {
            cancelResume()
            resume()
        }
    }
}

data class PendingSeekPosition(
    val targetMs: Long,
    val previousPositionMs: Long,
) {
    fun isAcknowledged(
        positionMs: Long,
        renderedPositionMs: Long,
    ): Boolean {
        if (targetMs == previousPositionMs) return true
        return abs(positionMs - targetMs) < abs(positionMs - previousPositionMs) &&
            abs(renderedPositionMs - targetMs) < abs(renderedPositionMs - previousPositionMs)
    }
}

@Serializable
internal data class PendingYouTubePlaybackReport(
    val id: String,
    val accountKey: String,
    val videoId: String,
    val clientPlaybackNonce: String,
    val format: Int?,
    val pings: List<PendingYouTubePlaybackPing>,
    val lastAcknowledgedOffsetMs: Long = 0L,
    val attemptCount: Int = 0,
    val nextAttemptAtMs: Long = 0L,
)

@Serializable
internal sealed interface PendingYouTubePlaybackPing {
    val offsetMs: Long

    @Serializable
    data class Start(
        override val offsetMs: Long,
        val currentMediaTimeMs: Long,
    ) : PendingYouTubePlaybackPing

    @Serializable
    data class Watchtime(
        override val offsetMs: Long,
        val startSeconds: String,
        val endSeconds: String,
        val currentMediaTimeMs: Long,
        val realTimeMs: Long,
        val final: Boolean,
        val segments: List<Pair<Long, Long>>,
    ) : PendingYouTubePlaybackPing
}

internal object PendingYouTubePlaybackReportStore {
    private val json = Json { ignoreUnknownKeys = true }
    private val revision = MutableStateFlow(0L)
    internal val changes = revision.asStateFlow()
    private val lock = SynchronizedObject()
    private var currentGeneration = 0L

    val generation: Long
        get() = synchronized(lock) { currentGeneration }

    fun all(): List<PendingYouTubePlaybackReport> = synchronized(lock) { read() }

    fun append(
        report: PendingYouTubePlaybackReport,
        ping: PendingYouTubePlaybackPing,
        expectedGeneration: Long = generation,
        replacedReportIds: Set<String> = emptySet(),
    ): Boolean =
        synchronized(lock) {
            if (expectedGeneration != currentGeneration) return@synchronized false
            val savedEntries = read()
            val entries =
                savedEntries.filterNot {
                    it.id != report.id && it.id in replacedReportIds && it.accountKey == report.accountKey
                }
            val existing = entries.firstOrNull { it.id == report.id }
            val updated =
                if (existing == null) {
                    if (entries.size >= MAX_PENDING_REPORTS || totalPings(entries) >= MAX_PENDING_PINGS) return@synchronized false
                    report.copy(pings = listOf(ping))
                } else {
                    if (ping in existing.pings) {
                        if (entries.size != savedEntries.size) write(entries)
                        return@synchronized true
                    }
                    if (totalPings(entries) >= MAX_PENDING_PINGS) return@synchronized false
                    existing.copy(pings = existing.pings + ping)
                }
            write(entries.filterNot { it.id == report.id } + updated)
            true
        }

    fun upsert(report: PendingYouTubePlaybackReport) =
        synchronized(lock) {
            val entries = read()
            if (entries.none { it.id == report.id } && entries.size >= MAX_PENDING_REPORTS) return@synchronized
            write(entries.filterNot { it.id == report.id } + report)
        }

    fun markRetry(
        id: String,
        nowMs: Long,
    ) = synchronized(lock) { write(read().map { if (it.id == id) it.nextAttempt(nowMs) else it }) }

    fun remove(
        id: String,
        expectedGeneration: Long = generation,
    ) = removeAll(setOf(id), expectedGeneration)

    fun removeAll(
        ids: Set<String>,
        expectedGeneration: Long = generation,
    ) = synchronized(lock) {
        if (ids.isNotEmpty() && expectedGeneration == currentGeneration) write(read().filterNot { it.id in ids })
    }

    fun removeIfEmpty(id: String) =
        synchronized(lock) {
            val entries = read()
            if (entries.any { it.id == id && it.pings.isEmpty() }) {
                write(entries.filterNot { it.id == id && it.pings.isEmpty() })
            }
        }

    fun removePing(
        id: String,
        ping: PendingYouTubePlaybackPing,
        retainEmpty: Boolean = false,
    ) = synchronized(lock) {
        val updated =
            read().mapNotNull { report ->
                if (report.id != id) return@mapNotNull report
                val pings = report.pings.toMutableList().also { it.remove(ping) }
                report.copy(pings = pings, lastAcknowledgedOffsetMs = ping.offsetMs).takeIf { pings.isNotEmpty() || retainEmpty }
            }
        write(updated)
    }

    fun clear() =
        synchronized(lock) {
            currentGeneration++
            write(emptyList())
        }

    private fun read(): List<PendingYouTubePlaybackReport> {
        val raw = Settings.shared.queuedYouTubeHistoryJson.ifBlank { "[]" }
        return runCatching {
            val elements = json.parseToJsonElement(raw).jsonArray
            val valid = elements.mapNotNull { runCatching { json.decodeFromJsonElement<PendingYouTubePlaybackReport>(it) }.getOrNull() }
            if (valid.size != elements.size) write(valid)
            valid
        }.getOrElse {
            write(emptyList())
            emptyList()
        }
    }

    private fun write(entries: List<PendingYouTubePlaybackReport>) {
        Settings.shared.queuedYouTubeHistoryJson = json.encodeToString(entries)
        revision.update { it + 1L }
    }

    private fun totalPings(entries: List<PendingYouTubePlaybackReport>): Int = entries.sumOf { it.pings.size }

    private fun PendingYouTubePlaybackReport.nextAttempt(nowMs: Long): PendingYouTubePlaybackReport {
        val attempts = attemptCount + 1
        val backoff = (BASE_RETRY_MS * (1L shl (attempts - 1).coerceIn(0, 6))).coerceAtMost(MAX_RETRY_MS)
        return copy(attemptCount = attempts, nextAttemptAtMs = nowMs + backoff)
    }

    internal const val MAX_PENDING_REPORTS = 1_000
    internal const val MAX_PENDING_PINGS = 50_000
    private const val BASE_RETRY_MS = 30_000L
    private const val MAX_RETRY_MS = 60L * 60L * 1000L
}

const val PLAYBACK_CHECKPOINT_INTERVAL_MS = 30_000L

suspend fun observePlaybackCheckpoints(
    playing: Flow<Boolean>,
    enabled: Flow<Boolean>,
    checkpoint: suspend () -> Unit,
) {
    combine(playing, enabled) { isPlaying, isEnabled -> isPlaying to isEnabled }
        .distinctUntilChanged()
        .collectLatest { (isPlaying, isEnabled) ->
            checkpoint()
            while (isPlaying && isEnabled) {
                delay(PLAYBACK_CHECKPOINT_INTERVAL_MS)
                checkpoint()
            }
        }
}

/**
 * Per-profile resolve and playback outcome counts, reported once every [REPORT_EVERY_LAUNCHES] launches.
 * Keys are catalog profile IDs only, so the stored map stays bounded and carries no media identifiers.
 */
object PlaybackClientStats {
    const val REPORT_EVERY_LAUNCHES = 5
    private val mutex = Mutex()

    suspend fun recordAttempts(diagnostics: StreamDiagnostics?) {
        val counters =
            diagnostics
                ?.attempts
                .orEmpty()
                .mapNotNull { attempt ->
                    val bucket = attemptBucket(attempt.outcome) ?: return@mapNotNull null
                    profileKey(attempt.profileId)?.let { it to "attempt.$bucket" }
                }
        if (counters.isNotEmpty()) update { stats -> counters.forEach { (profile, counter) -> stats.increment(profile, counter) } }
    }

    suspend fun recordPlayback(
        profileId: String?,
        failure: PlaybackFailureCategory? = null,
    ) {
        val profile = profileKey(profileId) ?: return
        update { it.increment(profile, failure?.let { category -> "play.fail.${category.name.lowercase()}" } ?: "play.ok") }
    }

    /** Counts this launch and, on every [REPORT_EVERY_LAUNCHES]th one, returns and clears the counts. */
    suspend fun takeReportOnLaunch(): Map<String, Map<String, Int>>? =
        mutex.withLock {
            val launches = Settings.shared.playbackClientStatsLaunches + 1
            if (launches < REPORT_EVERY_LAUNCHES) {
                Settings.shared.playbackClientStatsLaunches = launches
                return@withLock null
            }
            Settings.shared.playbackClientStatsLaunches = 0
            read().also { Settings.shared.playbackClientStatsJson = "{}" }.takeIf { it.isNotEmpty() }
        }

    private suspend fun update(block: (MutableMap<String, MutableMap<String, Int>>) -> Unit) =
        mutex.withLock {
            val stats = read().mapValuesTo(mutableMapOf()) { it.value.toMutableMap() }
            block(stats)
            Settings.shared.playbackClientStatsJson = Json.encodeToString(stats)
        }

    private fun read(): Map<String, Map<String, Int>> =
        runCatching { Json.decodeFromString<Map<String, Map<String, Int>>>(Settings.shared.playbackClientStatsJson) }
            .getOrDefault(emptyMap())

    private fun MutableMap<String, MutableMap<String, Int>>.increment(
        profile: String,
        counter: String,
    ) {
        val counts = getOrPut(profile) { mutableMapOf() }
        counts[counter] = (counts[counter] ?: 0) + 1
    }

    private fun profileKey(profileId: String?): String? {
        val manifestId = PlaybackClientCatalog.manifestIdFromProfileId(profileId) ?: return null
        return profileId?.takeIf { it.substringAfter("__", "") in TOKEN_SUFFIXES } ?: manifestId
    }

    // Selection rejections are logged for every unused client on each resolve, so they are not attempts.
    private fun attemptBucket(outcome: String): String? =
        when {
            outcome in PLAIN_OUTCOMES -> outcome
            outcome.startsWith("selection:") -> null
            outcome.startsWith("playability:") -> "playability"
            outcome.startsWith("request:") -> "request_failure"
            outcome.startsWith("transport:") -> "transport"
            else -> "other"
        }

    private val TOKEN_SUFFIXES = setOf("po", "nopo")
    private val PLAIN_OUTCOMES = setOf("playable_response", "no_playable_response", "po_token_unavailable", "request_budget_exhausted")
}

internal fun correctedNativeDurationMs(
    metadataDurationMs: Long,
    nativeDurationMs: Long,
): Long =
    if (metadataDurationMs in 1L..Long.MAX_VALUE / 2 && nativeDurationMs > 0L &&
        abs(nativeDurationMs - metadataDurationMs * 2) <= minOf(2_000L, metadataDurationMs / 100)
    ) {
        metadataDurationMs
    } else {
        nativeDurationMs
    }

data class PlaybackErrorContext(
    val stage: String,
    val videoId: String? = null,
    val clientName: String? = null,
    val profileId: String? = null,
    val sourceName: String? = null,
    val code: String? = null,
    val recovered: Boolean? = null,
    val retryCount: Int? = null,
    val song: SongItem? = null,
    val resource: PlaybackResource? = null,
)

data class PlaybackFailure(
    val stage: String,
    val message: String,
    val cause: Throwable? = null,
    val sourceName: String? = null,
    val code: String? = null,
    val httpStatusCode: Int? = cause?.findPlaybackHttpStatusCode(),
    val isReportable: Boolean = true,
    val videoId: String? = null,
    val playbackInstanceId: Long? = null,
    val sabrFailureKind: SabrFailureKind? = null,
    val playbackPositionMs: Long = 0L,
    val resumePlayback: Boolean = true,
    val isMediaSourceFailure: Boolean = true,
    val shouldExcludePlaybackProfile: Boolean = false,
    val category: PlaybackFailureCategory = PlaybackFailureClassifier.fromThrowable(cause),
)

fun shouldSkipAfterPlaybackFailure(
    autoSkipNextOnError: Boolean,
    wantsPlayback: Boolean,
    networkConnected: Boolean,
    repeatOne: Boolean,
    category: PlaybackFailureCategory,
    originalCategory: PlaybackFailureCategory = category,
): Boolean =
    autoSkipNextOnError && wantsPlayback && networkConnected && !repeatOne &&
        !PlaybackNetworkRecovery.handles(category) && !PlaybackNetworkRecovery.handles(originalCategory)

class PlaybackFailureSkipBudget {
    private var consecutiveSkips = 0
    private var lastFailureId: Long? = null
    private var healthyRequestId: Long? = null
    private var progressRequestId: Long? = null
    private var progressStartMs = 0L

    fun tryAdvance(failureId: Long): Boolean {
        if (lastFailureId == failureId || consecutiveSkips >= 3) return false
        lastFailureId = failureId
        consecutiveSkips++
        return true
    }

    fun observeProgress(
        requestId: Long,
        positionMs: Long,
    ) {
        if (progressRequestId != requestId || positionMs < progressStartMs) {
            progressRequestId = requestId
            progressStartMs = positionMs
        }
        if (positionMs - progressStartMs >= 30_000L && healthyRequestId != requestId) {
            healthyRequestId = requestId
            consecutiveSkips = 0
        }
    }
}

enum class PlaybackFailureCategory {
    CDN_FORBIDDEN,
    TOKEN,
    URL_EXPIRED,
    DECODER,
    SABR_PROTOCOL,
    SABR_ATTESTATION,
    TIMEOUT,
    RATE_LIMIT,
    NETWORK,
    RENDERER,
    PLAYABILITY,
    UNAVAILABLE,
    UNKNOWN,
}

class PlaybackNetworkChangedException : Exception()

class PlaybackProgressTimeoutException : Exception()

interface PlaybackHttpStatusCarrier {
    val playbackHttpStatusCode: Int?
}

fun Throwable.findPlaybackHttpStatusCode(): Int? =
    generateSequence(this) { current -> current.cause?.takeUnless { it === current } }
        .mapNotNull { current ->
            when (current) {
                is PlaybackHttpStatusCarrier -> current.playbackHttpStatusCode
                is SabrProtocolException -> current.httpStatusCode
                else -> null
            }
        }.firstOrNull()

fun playbackFailureCategoryFromSabr(kind: SabrFailureKind?): PlaybackFailureCategory =
    when (kind) {
        SabrFailureKind.ATTESTATION_REQUIRED -> PlaybackFailureCategory.SABR_ATTESTATION
        SabrFailureKind.PROTOCOL, SabrFailureKind.RELOAD_PLAYER -> PlaybackFailureCategory.SABR_PROTOCOL
        null -> PlaybackFailureCategory.UNKNOWN
    }

object PlaybackFailureClassifier {
    fun fromHttpStatus(status: Int): PlaybackFailureCategory =
        when (status) {
            401, 407 -> PlaybackFailureCategory.TOKEN
            403 -> PlaybackFailureCategory.CDN_FORBIDDEN
            404, 410 -> PlaybackFailureCategory.URL_EXPIRED
            408 -> PlaybackFailureCategory.TIMEOUT
            425 -> PlaybackFailureCategory.NETWORK
            429 -> PlaybackFailureCategory.RATE_LIMIT
            else -> if (status in 500..599) PlaybackFailureCategory.NETWORK else PlaybackFailureCategory.UNKNOWN
        }

    fun fromThrowable(error: Throwable?): PlaybackFailureCategory {
        if (error == null) return PlaybackFailureCategory.UNKNOWN
        generateSequence(error) { it.cause?.takeUnless { cause -> cause === it } }.forEach { current ->
            val name = current::class.simpleName.orEmpty()
            when {
                current is StreamResolveException -> {
                    return current.playbackFailureCategory()
                }

                current is PlaybackHttpStatusCarrier && current.playbackHttpStatusCode != null -> {
                    return fromHttpStatus(current.playbackHttpStatusCode!!)
                }

                current is SabrProtocolException -> {
                    current.httpStatusCode?.let { return fromHttpStatus(it) }
                    return playbackFailureCategoryFromSabr(current.kind)
                }

                name.contains("Sabr", ignoreCase = true) -> {
                    return playbackFailureCategoryFromSabr(
                        (current as? SabrProtocolException)?.kind,
                    )
                }

                name.contains("Timeout", ignoreCase = true) -> {
                    return PlaybackFailureCategory.TIMEOUT
                }

                name.contains("Decoder", ignoreCase = true) -> {
                    return PlaybackFailureCategory.DECODER
                }

                name.contains("Renderer", ignoreCase = true) -> {
                    return PlaybackFailureCategory.RENDERER
                }

                name.contains("Network", ignoreCase = true) || name in NETWORK_ERRORS -> {
                    return PlaybackFailureCategory.NETWORK
                }
            }
        }
        return PlaybackFailureCategory.UNKNOWN
    }

    private val NETWORK_ERRORS =
        setOf("ConnectException", "SocketException", "UnknownHostException", "NoRouteToHostException", "UnresolvedAddressException")
}

object PlaybackNetworkRecovery {
    fun handles(category: PlaybackFailureCategory): Boolean =
        category == PlaybackFailureCategory.NETWORK || category == PlaybackFailureCategory.TIMEOUT

    fun handles(
        failure: PlaybackFailure,
        preparationCategory: PlaybackFailureCategory,
    ): Boolean = failure.isMediaSourceFailure && (handles(failure.category) || handles(preparationCategory))

    suspend fun recover(
        isCurrent: () -> Boolean,
        connected: () -> Boolean,
        wantsPlayback: () -> Boolean,
        positionMs: () -> Long,
        onReconnecting: (Boolean) -> Unit,
        stateChanges: Flow<Unit>,
        timeSource: TimeSource = TimeSource.Monotonic,
        retry: suspend () -> Boolean,
    ): Boolean =
        coroutineScope {
            val clock = timeSource.markNow()
            var previousTime = 0L
            var previousPosition = positionMs()
            var stalledMs = 0L
            var nextAttemptMs = 0L
            var backoffMs = 1_000L
            var attempt: Deferred<Boolean>? = null
            var recovered = false
            val revision = MutableStateFlow(0L)
            val observer = launch(start = CoroutineStart.UNDISPATCHED) { stateChanges.collect { revision.value++ } }
            var pausedAttemptRevision = -1L
            try {
                while (true) {
                    val now = clock.elapsedNow().inWholeMilliseconds
                    if (attempt?.isCompleted == true) {
                        if (attempt.await()) {
                            recovered = true
                            break
                        }
                        attempt = null
                        nextAttemptMs = now + backoffMs
                        backoffMs = (backoffMs * 2).coerceAtMost(10_000L)
                    }
                    if (!isCurrent()) break
                    if (!wantsPlayback()) {
                        stalledMs = 0L
                        onReconnecting(false)
                        if (attempt != null) {
                            if (attempt.await()) {
                                recovered = true
                                break
                            }
                            attempt = null
                            pausedAttemptRevision = revision.value
                        }
                        val pausedRevision = revision.value
                        if (!connected() || pausedAttemptRevision == pausedRevision) {
                            revision.first { it != pausedRevision }
                            previousTime = clock.elapsedNow().inWholeMilliseconds
                            previousPosition = positionMs()
                            nextAttemptMs = 0L
                            continue
                        }
                        pausedAttemptRevision = pausedRevision
                    }
                    val position = positionMs()
                    stalledMs = if (!wantsPlayback() || position != previousPosition) 0L else stalledMs + (now - previousTime)
                    previousTime = now
                    previousPosition = position
                    onReconnecting(stalledMs >= 1_000L)
                    if (stalledMs >= 120_000L) break
                    if (attempt == null && connected() && now >= nextAttemptMs) {
                        attempt =
                            async {
                                try {
                                    withTimeoutOrNull(30_000L) { retry() } == true
                                } catch (cancelled: CancellationException) {
                                    currentCoroutineContext().ensureActive()
                                    false
                                }
                            }
                    }
                    delay(250L)
                }
                recovered
            } finally {
                attempt?.cancel()
                observer.cancel()
                onReconnecting(false)
            }
        }
}

fun interpolatePlaybackPosition(
    sampledPositionMs: Long,
    elapsedRealtimeMs: Long,
    playbackSpeed: Float,
    durationMs: Long,
): Long {
    val sampled = sampledPositionMs.coerceAtLeast(0L)
    if (durationMs <= 0L) return sampled
    val boundedSample = sampled.coerceAtMost(durationMs)
    val elapsed = elapsedRealtimeMs.coerceAtLeast(0L)
    val speed = playbackSpeed.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f
    val increment = (elapsed.toDouble() * speed).toLong()
    val remaining = durationMs - boundedSample
    return if (increment >= remaining) durationMs else boundedSample + increment
}

internal val WARM_REPLACEMENT_STALL = 1_500.milliseconds

class PlaybackProgressWatchdog(
    private val timeoutMs: Long = 12_000L,
    private val endToleranceMs: Long = 2_000L,
) {
    private var playbackInstanceId = 0L
    private var positionMs = -1L
    private var lastProgressAtMs = 0L
    private var reported = false
    private var expectingProgress = false

    fun observe(
        playbackInstanceId: Long,
        positionMs: Long,
        durationMs: Long,
        expectProgress: Boolean,
        nowMs: Long,
    ): Boolean {
        if (
            playbackInstanceId != this.playbackInstanceId ||
            positionMs != this.positionMs ||
            !expectProgress || !expectingProgress ||
            playbackInstanceId <= 0L ||
            (durationMs > 0L && durationMs - positionMs <= endToleranceMs)
        ) {
            this.playbackInstanceId = playbackInstanceId
            this.positionMs = positionMs
            lastProgressAtMs = nowMs
            reported = false
            expectingProgress = expectProgress
            return false
        }
        if (reported || nowMs - lastProgressAtMs < timeoutMs) return false
        reported = true
        return true
    }

    fun rearm(nowMs: Long) {
        lastProgressAtMs = nowMs
        reported = false
    }

    fun stalledForMs(nowMs: Long): Long = if (expectingProgress && playbackInstanceId > 0L) nowMs - lastProgressAtMs else 0L
}

enum class PlaybackRecoveryAction {
    NONE,
    RETRY_SAME_URL,
    REFRESH_URL,
    INVALIDATE_NETWORK,
    REFRESH_TOKEN,
    RETRY_CLIENT,
    RELOAD_PLAYER_CONFIG,
    REBUILD_RENDERER,
}

data class PlaybackRecoveryBudget(
    val requestsRemaining: Int,
    val attemptsRemaining: Int,
    val deadlineAtMs: Long,
    val lastFailurePositionMs: Long? = null,
    val sameUrlRetried: Boolean = false,
    val urlRefreshesRemaining: Int = 2,
) {
    fun canStart(nowMs: Long): Boolean = requestsRemaining > 0 && attemptsRemaining > 0 && nowMs < deadlineAtMs

    fun forPlaybackFailure(
        positionMs: Long,
        nowMs: Long,
        category: PlaybackFailureCategory = PlaybackFailureCategory.UNKNOWN,
    ): PlaybackRecoveryBudget {
        if (PlaybackRecoveryPolicy.requiresFreshUrl(category) && urlRefreshesRemaining > 0) {
            return copy(
                requestsRemaining = maxOf(requestsRemaining, urlRefreshesRemaining),
                attemptsRemaining = maxOf(attemptsRemaining, urlRefreshesRemaining),
                deadlineAtMs = nowMs + 30_000L,
                lastFailurePositionMs = positionMs,
            )
        }
        val progressed = lastFailurePositionMs?.let { positionMs - it >= 30_000L } == true
        return (if (progressed) starting(nowMs) else this).copy(
            lastFailurePositionMs = positionMs,
            urlRefreshesRemaining = urlRefreshesRemaining,
        )
    }

    fun consumeRequest(): PlaybackRecoveryBudget = copy(requestsRemaining = (requestsRemaining - 1).coerceAtLeast(0))

    fun consumeAttempt(): PlaybackRecoveryBudget = copy(attemptsRemaining = (attemptsRemaining - 1).coerceAtLeast(0))

    companion object {
        fun starting(nowMs: Long): PlaybackRecoveryBudget =
            PlaybackRecoveryBudget(
                requestsRemaining = 2,
                attemptsRemaining = 3,
                deadlineAtMs = nowMs + 30_000L,
            )
    }
}

data class PlaybackRecoveryDecision(
    val action: PlaybackRecoveryAction,
    val budget: PlaybackRecoveryBudget,
)

object PlaybackRecoveryPolicy {
    fun recoveryExclusions(
        category: PlaybackFailureCategory,
        resource: PlaybackResource?,
        positionMs: Long,
    ): Set<String> {
        if (category == PlaybackFailureCategory.URL_EXPIRED) return emptySet()
        return TokenlessStreamRenewal.recoveryExclusions(resource, positionMs) +
            setOfNotNull(resource?.profileId?.takeIf { category == PlaybackFailureCategory.CDN_FORBIDDEN })
    }

    fun requiresFreshUrl(category: PlaybackFailureCategory): Boolean =
        category == PlaybackFailureCategory.CDN_FORBIDDEN || category == PlaybackFailureCategory.URL_EXPIRED

    fun canRecover(failure: PlaybackFailure): Boolean =
        failure.isMediaSourceFailure ||
            failure.category == PlaybackFailureCategory.DECODER ||
            failure.category == PlaybackFailureCategory.RENDERER

    fun <T> retainCurrentResourceAfterFailedRefresh(
        action: PlaybackRecoveryAction,
        currentResource: T?,
    ): T? = currentResource.takeIf { action == PlaybackRecoveryAction.INVALIDATE_NETWORK }

    fun decide(
        category: PlaybackFailureCategory,
        budget: PlaybackRecoveryBudget,
        nowMs: Long,
        resource: PlaybackResource? = null,
        positionMs: Long = 0L,
    ): PlaybackRecoveryDecision {
        if (!budget.canStart(nowMs) || (requiresFreshUrl(category) && budget.urlRefreshesRemaining <= 0)) {
            return PlaybackRecoveryDecision(PlaybackRecoveryAction.NONE, budget)
        }
        val timeoutAction =
            if (budget.sameUrlRetried ||
                TokenlessStreamRenewal.recoveryExclusions(resource, positionMs).isNotEmpty()
            ) {
                PlaybackRecoveryAction.RETRY_CLIENT
            } else {
                PlaybackRecoveryAction.RETRY_SAME_URL
            }
        val action =
            when (category) {
                PlaybackFailureCategory.CDN_FORBIDDEN -> PlaybackRecoveryAction.REFRESH_URL
                PlaybackFailureCategory.TOKEN, PlaybackFailureCategory.SABR_ATTESTATION -> PlaybackRecoveryAction.REFRESH_TOKEN
                PlaybackFailureCategory.URL_EXPIRED -> PlaybackRecoveryAction.REFRESH_URL
                PlaybackFailureCategory.SABR_PROTOCOL -> PlaybackRecoveryAction.RETRY_CLIENT
                PlaybackFailureCategory.TIMEOUT -> timeoutAction
                PlaybackFailureCategory.NETWORK -> PlaybackRecoveryAction.INVALIDATE_NETWORK
                PlaybackFailureCategory.RATE_LIMIT -> PlaybackRecoveryAction.NONE
                PlaybackFailureCategory.DECODER, PlaybackFailureCategory.RENDERER -> PlaybackRecoveryAction.REBUILD_RENDERER
                PlaybackFailureCategory.PLAYABILITY, PlaybackFailureCategory.UNKNOWN -> PlaybackRecoveryAction.RETRY_CLIENT
                PlaybackFailureCategory.UNAVAILABLE -> PlaybackRecoveryAction.NONE
            }
        return PlaybackRecoveryDecision(
            action,
            budget.consumeAttempt().copy(
                sameUrlRetried = budget.sameUrlRetried || action == PlaybackRecoveryAction.RETRY_SAME_URL,
                urlRefreshesRemaining = budget.urlRefreshesRemaining - if (action == PlaybackRecoveryAction.REFRESH_URL) 1 else 0,
            ),
        )
    }
}

data class PlaybackSeekSource(
    val name: String,
    val details: Map<String, String> = emptyMap(),
) {
    val logDetails: Map<String, String> get() = details + ("seekSource" to name)

    fun record(
        fromPositionMs: Long,
        toPositionMs: Long,
        videoId: String?,
    ) {
        PlaybackEventLog.info(
            PlaybackEventKind.PLAYER,
            "Playback seek requested.",
            videoId = videoId,
            details = logDetails + mapOf("fromPositionMs" to fromPositionMs.toString(), "toPositionMs" to toPositionMs.toString()),
        )
    }

    companion object {
        val Other = PlaybackSeekSource("other")
    }
}

interface PlayerSession {
    val isConnected: StateFlow<Boolean>
    val currentSong: StateFlow<SongItem?>
    val isPlaying: StateFlow<Boolean>
    val wantsPlaybackState: StateFlow<Boolean> get() = isPlaying
    val isReconnecting: StateFlow<Boolean>
    val isPlaybackLoading: StateFlow<Boolean>
    val volume: StateFlow<Float>
    val playbackSpeedFlow: StateFlow<Float>
    val currentPosition: StateFlow<Long>
    val bufferedPosition: StateFlow<Long>
    val duration: StateFlow<Long>
    val progress: StateFlow<Float>
    val bufferedProgress: StateFlow<Float>
    val shuffleModeEnabled: StateFlow<Boolean>

    /** Media3 repeat mode constants: 0 = off, 1 = one, 2 = all. */
    val repeatMode: StateFlow<Int>
    val queueSongs: StateFlow<List<SongItem>>
    val queueState: StateFlow<MusicQueueState>
    val canSkipNext: StateFlow<Boolean>
    val currentMediaItemIndex: StateFlow<Int>
    val isQueueLoading: StateFlow<Boolean>
    val queueTitle: StateFlow<String?>
    val queueChips: StateFlow<List<RadioQueueChip>>
    val isVideoModeActive: StateFlow<Boolean>
    val retimeLyricsOnVideoMode: Boolean get() = true
    val isVideoModeResolving: StateFlow<Boolean>
    val isVideoViewerVisible: StateFlow<Boolean>
    val currentPlaybackResource: StateFlow<PlaybackResource?>
    val videoPlaybackResource: StateFlow<PlaybackResource?>
    val sleepTimerState: StateFlow<SleepTimerState>
    val castDevices: StateFlow<List<CastDevice>>
    val castState: StateFlow<CastState>

    fun currentPositionMs(): Long

    /** Reads playback identity without waiting for presentation flows to catch up. */
    fun currentQueueEntry(): MusicQueueEntry? = queueState.value.let { it.entries.getOrNull(it.currentIndex) }

    fun togglePlayPause()

    fun seekTo(position: Long)

    fun seekTo(
        position: Long,
        source: PlaybackSeekSource,
    ) {
        source.record(currentPositionMs(), position, currentSong.value?.id)
        seekTo(position)
    }

    fun setVolume(volume: Float)

    fun setPlaybackSpeed(speed: Float)

    fun skipToNext()

    fun skipToPrevious()

    fun skipToQueueEntry(entryKey: Long)

    fun cycleRepeatMode()

    fun toggleShuffle()

    fun startRadio(song: SongItem)

    fun selectQueueChip(chipId: String)

    fun addQueueEntry(entryKey: Long)

    fun addToQueue(
        song: SongItem,
        playNext: Boolean = false,
    )

    fun playNextQueueEntry(entryKey: Long)

    fun queueSong(entryKey: Long): SongItem?

    fun queueSongs(entryKeys: Set<Long>): List<SongItem>

    fun removeQueueEntry(entryKey: Long): QueueRemoval?

    fun removeQueueEntries(entryKeys: Set<Long>): QueueRemoval?

    fun pendingQueueRemovals(): List<QueueRemoval>

    fun discardQueueUndo(removals: List<QueueRemoval>)

    fun restoreQueueItems(removals: List<QueueRemoval>)

    fun moveQueueEntry(
        fromEntryKey: Long,
        toEntryKey: Long,
        updatedItem: SongItem? = null,
    ): Boolean

    fun reorderQueueEntries(entryKeys: List<Long>): Boolean

    fun onSongDisliked(songId: String)

    fun toggleDislike(song: SongItem): Boolean {
        val disliked = SongLikeState.toggleDislike(song)
        if (disliked) onSongDisliked(song.id)
        return disliked
    }

    fun blockArtist(artistId: String)

    fun toggleVideoMode()

    fun setVideoMode(wantVideo: Boolean)

    fun changeMusicVideoResolution(quality: MusicVideoQuality)

    fun startSleepTimer(
        durationMs: Long,
        fadeOut: Boolean,
        finishCurrentSong: Boolean = false,
    )

    fun stopAfterCurrentSong(fadeOut: Boolean)

    fun cancelSleepTimer()

    fun startCastDiscovery()

    fun stopCastDiscovery()

    fun castTo(device: CastDevice)

    fun disconnectCast()
}

val LocalPlayerSession = staticCompositionLocalOf<PlayerSession?> { null }

@Serializable
internal data class QueuePlaybackState(
    @Serializable(with = StoredQueueSnapshotSerializer::class)
    val queue: MusicQueueSnapshot,
    val positionMs: Long = 0L,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val queueTitle: String? = null,
    val radioSeedSongId: String? = null,
    val radioPlaylistId: String? = null,
    val radioParams: String? = null,
    val radioQueueFinite: Boolean = queue.displayedItems.size > 1,
    val revision: String? = null,
    val wasPlaying: Boolean = false,
)

@Serializable
internal data class QueuePositionCheckpoint(
    val revision: String,
    val positionMs: Long,
    val currentIndex: Int,
    val repeatMode: RepeatMode,
    val wasPlaying: Boolean = false,
)

internal class QueueCheckpointPersistence(
    private val writeQueue: (String) -> Unit,
    private val writePosition: (String) -> Unit,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private var lastState: QueuePlaybackState? = null
    private var lastPosition: QueuePositionCheckpoint? = null
    private var cleared = false

    fun persist(state: QueuePlaybackState?) {
        if (state == null) {
            if (cleared) return
            writeQueue("")
            writePosition("")
            lastState = null
            lastPosition = null
            cleared = true
            return
        }
        cleared = false
        val previous = lastState
        val unchanged =
            previous != null && previous.queue.hasSameStructure(state.queue) &&
                state.copy(
                    queue = previous.queue,
                    positionMs = previous.positionMs,
                    repeatMode = previous.repeatMode,
                    wasPlaying = previous.wasPlaying,
                    revision = previous.revision,
                ) ==
                previous
        val committed =
            if (unchanged) {
                checkNotNull(previous)
            } else {
                val next = state.copy(revision = Uuid.random().toString())
                writeQueue(json.encodeToString(QueuePlaybackState.serializer(), next))
                lastState = next
                next
            }
        val position =
            QueuePositionCheckpoint(
                checkNotNull(committed.revision),
                state.positionMs,
                state.queue.currentIndex,
                state.repeatMode,
                state.wasPlaying,
            )
        if (position != lastPosition) {
            writePosition(json.encodeToString(QueuePositionCheckpoint.serializer(), position))
            lastPosition = position
        }
    }
}

fun enqueueOrStartQueue(
    songs: List<SongItem>,
    currentSong: SongItem?,
    preventDuplicates: Boolean,
    startQueue: (List<SongItem>, Boolean) -> Unit,
    enqueue: (List<SongItem>) -> Unit,
) {
    if (songs.isEmpty()) return
    if (currentSong == null) {
        startQueue(if (preventDuplicates) songs.distinctBy { it.id } else songs, false)
    } else {
        enqueue(songs)
    }
}

data class QueuePlaybackRequest(
    val requestId: Long,
    val song: SongItem,
    val positionMs: Long = 0L,
    val resumePlayback: Boolean = true,
    // Set by Previous so a track that cannot play offline is skipped further back instead of forward again.
    val backward: Boolean = false,
)

const val QUEUE_SOURCE_ADDED_MANUALLY = "metrolist:queue-source:added-manually"
const val QUEUE_SOURCE_AUTO_MIX = "metrolist:queue-source:auto-mix"
const val QUEUE_SOURCE_RECOMMENDED = "metrolist:queue-source:recommended"

fun String?.isRecommendedQueueSource(): Boolean = this == QUEUE_SOURCE_RECOMMENDED || this == "Recommended"

fun String?.isAutoMixQueueSource(): Boolean = this == QUEUE_SOURCE_AUTO_MIX

fun String?.isRecommendationGeneratedQueueSource(): Boolean = isRecommendedQueueSource() || isAutoMixQueueSource()

fun SongItem.asManuallyAddedQueueItem(): SongItem =
    copy(
        queueSourceTitle =
            queueSourceTitle
                ?.takeUnless(String::isRecommendationGeneratedQueueSource)
                ?: QUEUE_SOURCE_ADDED_MANUALLY,
    )

@OptIn(ExperimentalSabrApi::class)
internal suspend fun fetchSabrAudio(
    client: HttpClient,
    resource: PlaybackResource,
    maxBytes: Long,
    onResponse: ((SabrResponseDiagnostics) -> Unit)? = null,
    write: suspend (Long, ByteArray, Int) -> Unit,
): Long {
    val bootstrap = requireNotNull(resource.sabrBootstrap)
    return withTimeoutOrNull(IOS_SABR_PREPARATION_TIMEOUT_MS) {
        collectSabrAudio(
            SabrAudioStream(
                client,
                bootstrap,
                maxRequestsWithoutProgress = 2,
                tokenSupplier = resource.sabrTokenSupplier,
                onResponse = onResponse,
            ).chunks(),
            bootstrap.contentLengthBytes ?: resource.contentLengthBytes,
            maxBytes,
            expectedDurationMs = bootstrap.durationMs,
            write = write,
        )
    } ?: throw IncompleteAudioDownloadException("SABR audio preparation timed out")
}

internal suspend fun collectSabrAudio(
    chunks: Flow<SabrChunk>,
    contentLength: Long?,
    maxBytes: Long,
    expectedDurationMs: Long? = null,
    awaitReady: suspend () -> Unit = {},
    onProgress: (Long, Long?) -> Unit = { _, _ -> },
    write: suspend (Long, ByteArray, Int) -> Unit,
): Long {
    if (contentLength != null && contentLength !in 1..maxBytes) {
        throw IncompleteAudioDownloadException("Invalid SABR audio size")
    }
    var written = 0L
    var endMs = 0L
    chunks.collect { chunk ->
        currentCoroutineContext().ensureActive()
        awaitReady()
        if (chunk.startRange != written || chunk.endRangeExclusive > minOf(contentLength ?: maxBytes, maxBytes)) {
            throw IncompleteAudioDownloadException("SABR audio has an invalid byte range")
        }
        write(written, chunk.data, chunk.data.size)
        written = chunk.endRangeExclusive
        val start = chunk.startMs
        val duration = chunk.durationMs
        if (start != null && duration != null && start >= 0 && duration >= 0 && start <= Long.MAX_VALUE - duration) {
            endMs = maxOf(endMs, start + duration)
        }
        onProgress(written, contentLength)
    }
    currentCoroutineContext().ensureActive()
    awaitReady()
    if (written < 1024L || (contentLength != null && written != contentLength) ||
        (
            expectedDurationMs != null && (
                expectedDurationMs <= 0 || abs(
                    endMs - expectedDurationMs,
                ) > maxOf(2000L, expectedDurationMs / 100)
            )
        )
    ) {
        throw IncompleteAudioDownloadException("SABR audio ended before the complete track was downloaded")
    }
    return written
}

internal fun renewingSabrDownload(
    resource: PlaybackResource,
    openStream: (PlaybackResource, Long) -> Flow<SabrChunk>,
    renew: suspend (PlaybackResource) -> PlaybackResource,
): Flow<SabrChunk> =
    flow {
        var current = resource
        var written = 0L
        var positionMs = 0L
        var renewed = false
        while (true) {
            val sessionStartMs = positionMs
            var needsRenewal = false
            openStream(current, sessionStartMs)
                .transformWhile { chunk ->
                    if (chunk.startRange > written || (!renewed && chunk.startRange != written)) {
                        throw IncompleteAudioDownloadException("SABR download has a gap or overlapping bytes")
                    }
                    if (chunk.endRangeExclusive > written) {
                        // Renewed sessions repeat initialization and may repeat the boundary segment.
                        val overlap = (written - chunk.startRange).toInt()
                        val remaining =
                            if (overlap == 0) {
                                chunk
                            } else {
                                chunk.copy(
                                    data = chunk.data.copyOfRange(overlap, chunk.data.size),
                                    startRange = written,
                                )
                            }
                        emit(remaining)
                        written = chunk.endRangeExclusive
                        val start = chunk.startMs
                        val duration = chunk.durationMs
                        if (start != null && duration != null && start >= 0L && duration >= 0L && start <= Long.MAX_VALUE - duration) {
                            positionMs = maxOf(positionMs, start + duration)
                        }
                    }
                    val bootstrap = checkNotNull(current.sabrBootstrap)
                    needsRenewal = TokenlessStreamRenewal.needsRenewal(current) &&
                        positionMs - sessionStartMs >= TokenlessStreamRenewal.RENEW_AFTER_MEDIA_MS &&
                        positionMs < bootstrap.durationMs &&
                        written != (bootstrap.contentLengthBytes ?: current.contentLengthBytes)
                    !needsRenewal
                }.collect { emit(it) }
            if (!needsRenewal) break
            val fresh = renew(current)
            if (!current.hasSameSabrAudio(fresh)) {
                throw IncompleteAudioDownloadException("Renewed SABR download changed audio representation")
            }
            current = fresh
            renewed = true
        }
    }

class IncompleteAudioDownloadException(
    message: String,
) : IOException(message)

interface SeekableMediaSource {
    val mediaSize: Long?
    val mediaPosition: Long
    val bufferedBytePosition: Long get() = mediaPosition

    fun read(
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int

    fun readAtMediaPosition(
        position: Long,
        buffer: ByteArray,
        offset: Int,
        length: Int,
    ): Int

    fun seekToMediaPosition(position: Long): Long

    fun updatePlaybackPosition(positionMs: Long)

    fun close()
}

data class SilenceInterval(
    val startMs: Long,
    val endMs: Long,
)

fun detectSilenceIntervals(
    rmsWindows: List<Float>,
    windowDurationMs: Long = 100L,
    minimumSilenceMs: Long = 500L,
    thresholdDb: Float = -50f,
): List<SilenceInterval> {
    require(windowDurationMs > 0L)
    require(minimumSilenceMs > 0L)
    val threshold = 10.0.pow(thresholdDb.toDouble() / 20.0).toFloat()
    val minimumWindows = (minimumSilenceMs + windowDurationMs - 1L) / windowDurationMs
    val intervals = mutableListOf<SilenceInterval>()
    var start = -1
    rmsWindows.forEachIndexed { index, rms ->
        val silent = rms.isFinite() && rms >= 0f && rms <= threshold
        if (silent && start < 0) start = index
        if (!silent && start >= 0) {
            if (index - start >= minimumWindows) intervals += SilenceInterval(start * windowDurationMs, index * windowDurationMs)
            start = -1
        }
    }
    if (start >= 0 && rmsWindows.size - start >= minimumWindows) {
        intervals += SilenceInterval(start * windowDurationMs, rmsWindows.size * windowDurationMs)
    }
    return intervals
}

data class SleepTimerDefaults(
    val durationMinutes: Int = 15,
    val finishCurrentSong: Boolean = false,
    val fadeOut: Boolean = false,
)

fun shouldPlayAfterSongChange(
    keepPaused: Boolean,
    hasCurrentSong: Boolean,
    playbackRequested: Boolean,
): Boolean = !keepPaused || !hasCurrentSong || playbackRequested

object TokenlessStreamRenewal {
    const val RENEW_AFTER_MEDIA_MS = 45_000L
    internal const val BACKGROUND_RENEW_AFTER_MEDIA_MS = 20_000L
    internal const val RESOLVE_TIMEOUT_MS = 6_000L
    internal const val RETRY_DELAY_MS = 5_000L
    internal const val MAX_ATTEMPTS = 3

    // Renewing swaps to a tokenized stream; while web tokens are rejected, VISIONOS 0.1 is the stream that keeps playing.
    fun needsRenewal(resource: PlaybackResource): Boolean =
        resource.profileId.endsWith("__nopo") &&
            !(resource.profileId == WebPoTokenHealth.TOKENLESS_AUDIO_PROFILE && WebPoTokenHealth.tokensRejected()) &&
            resource.clientName != "local" && !resource.isLive

    private val tokenlessProfiles = PlaybackClientCatalog.manifests.map { "${it.id}__nopo" }.toSet()

    // Keep VISIONOS 0.1 reachable while web tokens are rejected: it is then the stream that plays through.
    private fun renewalExclusions(current: PlaybackResource): Set<String> =
        if (WebPoTokenHealth.tokensRejected()) {
            tokenlessProfiles - WebPoTokenHealth.TOKENLESS_AUDIO_PROFILE + current.profileId
        } else {
            tokenlessProfiles + current.profileId
        }

    fun recoveryExclusions(
        resource: PlaybackResource?,
        positionMs: Long,
    ): Set<String> =
        if (resource != null && needsRenewal(resource) && positionMs >= RENEW_AFTER_MEDIA_MS) {
            renewalExclusions(resource)
        } else {
            emptySet()
        }

    suspend fun observe(
        resources: StateFlow<PlaybackResource?>,
        positions: StateFlow<Long>,
        isActive: () -> Boolean,
        renew: suspend (PlaybackResource) -> Boolean,
    ) {
        resources.collectLatest { resource ->
            if (resource == null || !needsRenewal(resource)) return@collectLatest
            var previousPosition = positions.value
            var mediaProgress = 0L
            repeat(MAX_ATTEMPTS) { attempt ->
                positions.first { position ->
                    mediaProgress += (position - previousPosition).coerceAtLeast(0L)
                    previousPosition = position
                    val nearEnd = resource.durationSeconds?.takeIf { it > 0L }?.let { it * 1_000L - position <= 15_000L } == true
                    isActive() && !nearEnd &&
                        (mediaProgress >= BACKGROUND_RENEW_AFTER_MEDIA_MS || position >= BACKGROUND_RENEW_AFTER_MEDIA_MS)
                }
                if (renew(resource)) return@collectLatest
                if (attempt < MAX_ATTEMPTS - 1) delay(RETRY_DELAY_MS)
            }
        }
    }

    suspend fun renew(
        current: PlaybackResource,
        positionMs: () -> Long,
        isCurrent: () -> Boolean,
        resolve: suspend (Set<String>) -> PlaybackResource,
        replace: suspend (PlaybackResource) -> Boolean,
    ): Boolean {
        val excluded = renewalExclusions(current)
        if (!needsRenewal(current) || !isCurrent()) return false
        PlaybackEventLog.info(
            PlaybackEventKind.RECOVERY,
            "Proactive tokenless stream re-resolution started.",
            videoId = current.videoId,
            clientName = current.clientName,
            profileId = current.profileId,
            details = mapOf("positionMs" to positionMs().toString(), "selection" to "automatic"),
        )
        try {
            val fresh =
                supervisorScope {
                    val pending =
                        async {
                            val tokenResource =
                                try {
                                    withTimeoutOrNull(RESOLVE_TIMEOUT_MS) { resolve(excluded) }
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    null
                                }
                            tokenResource?.takeIf { it.videoId == current.videoId && !needsRenewal(it) }
                        }
                    val cancellation =
                        launch {
                            while (isCurrent()) delay(100L)
                            pending.cancel()
                        }
                    try {
                        pending.await()
                    } catch (cancelled: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        if (isCurrent()) throw cancelled
                        null
                    } finally {
                        cancellation.cancel()
                    }
                }
            if (!isCurrent()) return false
            if (fresh != null) {
                PlaybackEventLog.info(
                    PlaybackEventKind.RECOVERY,
                    "Proactive stream renewal resolved a replacement.",
                    videoId = fresh.videoId,
                    clientName = fresh.clientName,
                    profileId = fresh.profileId,
                    details = mapOf("positionMs" to positionMs().toString(), "previousProfile" to current.profileId),
                )
            }
            if (fresh != null && !needsRenewal(fresh) && replace(fresh)) {
                PlaybackEventLog.info(
                    PlaybackEventKind.RECOVERY,
                    "Proactive stream renewal committed at the current position.",
                    videoId = fresh.videoId,
                    clientName = fresh.clientName,
                    profileId = fresh.profileId,
                    details = mapOf("positionMs" to positionMs().toString(), "previousProfile" to current.profileId),
                )
                return true
            }
            PlaybackEventLog.warn(
                PlaybackEventKind.RECOVERY,
                "Proactive stream renewal did not prepare a replacement; retaining current playback.",
                videoId = current.videoId,
                clientName = fresh?.clientName ?: current.clientName,
                profileId = fresh?.profileId ?: current.profileId,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            PlaybackEventLog.warn(
                PlaybackEventKind.RECOVERY,
                "Proactive stream renewal failed; retaining current playback.",
                videoId = current.videoId,
                clientName = current.clientName,
                profileId = current.profileId,
                error = error,
            )
        }
        return false
    }
}

data class VideoPlayerStats(
    val videoId: String = "",
    val cpn: String = "",
    val videoCodec: String = "",
    val audioCodec: String = "",
    val containerFormat: String = "",
    val videoResolution: String = "",
    val optimalResolution: String = "",
    val viewportResolution: String = "",
    val fps: Double = 0.0,
    val targetFps: Double = 0.0,
    val videoBitrateKbps: Long = 0L,
    val audioBitrateKbps: Long = 0L,
    val audioSampleRate: Int = 0,
    val audioChannels: Int = 0,
    val pixelFormat: String = "",
    val colorSpace: String = "",
    val colorConversion: String = "",
    val decodedFrames: Long = 0L,
    val renderedFrames: Long = 0L,
    val droppedFrames: Long = 0L,
    val videoPtsMs: Long = 0L,
    val audioClockMs: Long = 0L,
    val avSyncOffsetMs: Long = 0L,
    val renderDurationMs: Double = 0.0,
    val streamSource: String = "",
    val mediaSizeBytes: Long = 0L,
    val streamPositionBytes: Long = 0L,
    val bufferHealthMs: Long = 0L,
    val volume: Float = 1.0f,
    val isPaused: Boolean = false,
    val isResolving: Boolean = false,
    val counterpartSource: String = "",
)

expect class VideoFrame

expect class VideoPlayer(
    onFrame: (VideoFrame) -> Unit,
    onEnded: () -> Unit = {},
    onSeekLanded: ((Long) -> Unit)? = null,
    onVideoSizeChanged: (width: Int, height: Int) -> Unit = { _, _ -> },
    onRenderedFirstFrame: () -> Unit = {},
    looping: Boolean = false,
) {
    val hasOwnAudio: Boolean

    /** Optional provider for the master audio stream's broadcast PTS in milliseconds (for live streams). */
    var audioPtsProvider: (() -> Long?)?

    fun getStats(): VideoPlayerStats

    /** The master position provider returns milliseconds; true means the stream is prepared. */
    fun load(
        url: String,
        headers: Map<String, String> = emptyMap(),
        positionProvider: () -> Long,
    ): Boolean

    fun load(
        source: SeekableMediaSource,
        positionProvider: () -> Long,
    ): Boolean

    /** startPaused still decodes the first frame before pausing. */
    fun play(startPaused: Boolean = false)

    fun pause()

    fun resume()

    fun seekTo(positionMs: Long)

    fun setVolume(volume: Float)

    fun close()
}

internal class WatchTimeSchedule(
    scheduledSeconds: List<Int>?,
    defaultIntervalSeconds: Int?,
) {
    private val scheduledOffsetsMs =
        scheduledSeconds
            .orEmpty()
            .asSequence()
            .filter { it > 0 }
            .distinct()
            .sorted()
            .map { it.toLong() * 1000L }
            .toList()
    private val defaultIntervalMs = defaultIntervalSeconds?.takeIf { it > 0 }?.toLong()?.times(1000L)

    fun flushOffsetMs(index: Int): Long? {
        require(index >= 0) { "Flush index cannot be negative" }
        if (index < scheduledOffsetsMs.size) return scheduledOffsetsMs[index]
        val interval = defaultIntervalMs ?: return null
        val base = scheduledOffsetsMs.lastOrNull() ?: 0L
        return base + (index - scheduledOffsetsMs.size + 1L) * interval
    }
}

internal class WatchTimeSegments {
    data class Drained(
        val startSeconds: String,
        val endSeconds: String,
        val segments: List<Pair<Long, Long>>,
    )

    private val pending = mutableListOf<Pair<Long, Long>>()
    private val reported = mutableListOf<Pair<Long, Long>>()
    private var openStartMs: Long? = null
    private var lastPositionMs = 0L

    val isOpen: Boolean
        get() = openStartMs != null

    fun lastKnownPositionMs(): Long = lastPositionMs

    fun onPlay(positionMs: Long) {
        val position = positionMs.coerceAtLeast(0L)
        if (openStartMs == null) openStartMs = position
        lastPositionMs = position
    }

    fun onProgress(positionMs: Long) {
        if (openStartMs == null) return
        val position = positionMs.coerceAtLeast(0L)
        if (position < lastPositionMs) return
        lastPositionMs = position
    }

    fun onPause(positionMs: Long) {
        closeAt(positionMs)
    }

    fun onSeek(
        fromPositionMs: Long,
        toPositionMs: Long,
        continuePlaying: Boolean,
    ) {
        closeAt(fromPositionMs)
        val target = toPositionMs.coerceAtLeast(0L)
        if (continuePlaying) openStartMs = target
        lastPositionMs = target
    }

    fun drain(
        currentPositionMs: Long,
        continuePlaying: Boolean,
    ): Drained? {
        if (openStartMs != null) closeAt(maxOf(currentPositionMs, lastPositionMs))
        val emitted =
            merge(pending)
                .flatMap(::subtractReported)
                .filter { (start, end) -> end - start >= MIN_SEGMENT_MS }
        pending.clear()
        if (continuePlaying) {
            val position = currentPositionMs.coerceAtLeast(0L)
            openStartMs = position
            lastPositionMs = position
        }
        if (emitted.isEmpty()) return null
        val updatedReported = merge(reported + emitted)
        reported.clear()
        reported += updatedReported
        return Drained(
            startSeconds = emitted.joinToString(",") { formatSeconds(it.first) },
            endSeconds = emitted.joinToString(",") { formatSeconds(it.second) },
            segments = emitted,
        )
    }

    private fun subtractReported(segment: Pair<Long, Long>): List<Pair<Long, Long>> {
        var remaining = listOf(segment)
        reported.forEach { covered ->
            remaining =
                remaining.flatMap { candidate ->
                    when {
                        covered.second <= candidate.first || covered.first >= candidate.second -> listOf(candidate)
                        covered.first <= candidate.first && covered.second >= candidate.second -> emptyList()
                        covered.first <= candidate.first -> listOf(covered.second to candidate.second)
                        covered.second >= candidate.second -> listOf(candidate.first to covered.first)
                        else -> listOf(candidate.first to covered.first, covered.second to candidate.second)
                    }
                }
        }
        return remaining
    }

    private fun merge(segments: List<Pair<Long, Long>>): List<Pair<Long, Long>> {
        val sorted = segments.filter { it.second > it.first }.sortedBy { it.first }
        if (sorted.isEmpty()) return emptyList()
        val merged = mutableListOf(sorted.first())
        sorted.drop(1).forEach { segment ->
            val previous = merged.last()
            if (segment.first <= previous.second) {
                merged[merged.lastIndex] = previous.first to maxOf(previous.second, segment.second)
            } else {
                merged += segment
            }
        }
        return merged
    }

    private fun closeAt(positionMs: Long) {
        val start = openStartMs ?: return
        val end = maxOf(positionMs, start)
        if (end > start) pending += start to end
        openStartMs = null
        lastPositionMs = end
    }

    companion object {
        const val MIN_SEGMENT_MS = 500L

        fun formatSeconds(milliseconds: Long): String {
            val tenths = (milliseconds.coerceAtLeast(0L) + 50L) / 100L
            return "${tenths / 10L}.${tenths % 10L}"
        }
    }
}
