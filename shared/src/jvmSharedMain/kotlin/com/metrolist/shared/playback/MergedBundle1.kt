package com.metrolist.shared.playback

import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.innertubex.extraction.StreamDiagnostics
import com.metrolist.innertubex.extraction.StreamResolveException
import com.metrolist.innertubex.sabr.ExperimentalSabrApi
import com.metrolist.innertubex.sabr.SabrAudioStream
import com.metrolist.innertubex.sabr.SabrChunk
import com.metrolist.innertubex.sabr.findSabrProtocolException
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.playback.ffmpeg.DirectPlaybackCache
import com.metrolist.shared.playback.ffmpeg.HttpRangeInputStream
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.state.GlobalYouTube
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.utils.PLAYBACK_FAILURE_LOG_PREFIX
import com.metrolist.shared.utils.redactDiagnosticText
import com.metrolist.shared.youtube.logging.MetrolistInnerTubeLogger
import com.metrolist.shared.youtube.playback.PlaybackEventLog
import com.metrolist.shared.youtube.playback.PlaybackResource
import com.metrolist.shared.youtube.playback.playbackResolveSummary
import com.metrolist.shared.youtube.playback.shouldReportPlaybackFailure
import io.sentry.Breadcrumb
import io.sentry.Sentry
import io.sentry.SentryAttribute
import io.sentry.SentryAttributes
import io.sentry.SentryLevel
import io.sentry.SentryLogLevel
import io.sentry.logger.SentryLogParameters
import io.sentry.protocol.SentryId
import java.io.File
import java.io.IOException
import java.util.ArrayDeque
import java.util.Collections
import java.util.IdentityHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

fun Throwable.isMediaTransportFailure(): Boolean {
    if (findSabrProtocolException() != null) return true
    val visited = mutableSetOf<Throwable>()
    var current: Throwable? = this
    while (current != null && visited.add(current)) {
        if (current is IOException) return true
        current = current.cause
    }
    return false
}

const val PLAYBACK_PRE_CACHE_DELAY_MS = 5_000L
const val PLAYBACK_PRE_CACHE_BYTES = 1_048_576L

object PlaybackPreCache {
    suspend fun prefetch(
        resource: PlaybackResource,
        directory: File,
        budgetBytes: Long,
    ) {
        if (!resource.isDirectFile || !resource.url.startsWith("https://")) return
        val mediaSize = resource.contentLengthBytes?.takeIf { it > 0L } ?: return
        val capture = DirectPlaybackCache.begin(resource, directory, budgetBytes, prefetch = true) ?: return
        val stream =
            try {
                HttpRangeInputStream(
                    url = resource.url,
                    requestHeaders = resource.headers,
                    mediaSize = mediaSize,
                    chunkSize = PLAYBACK_PRE_CACHE_BYTES.toInt(),
                    initialChunkSize = PLAYBACK_PRE_CACHE_BYTES.toInt(),
                    cacheCapture = capture,
                    cacheCapturePrefetch = true,
                )
            } catch (error: Exception) {
                capture.discard()
                throw error
            }
        try {
            val buffer = ByteArray(64 * 1024)
            var remaining = minOf(PLAYBACK_PRE_CACHE_BYTES, mediaSize)
            while (remaining > 0L) {
                currentCoroutineContext().ensureActive()
                val read = stream.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (read < 0) break
                remaining -= read
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
        } finally {
            stream.close()
        }
    }
}

@OptIn(ExperimentalSabrApi::class)
suspend fun downloadSabrAudio(
    resource: PlaybackResource,
    destination: File,
    awaitReady: suspend () -> Unit = {},
    onProgress: (Long, Long?) -> Unit = { _, _ -> },
    maxBytes: Long = 512L * 1024 * 1024,
) {
    val bootstrap = requireNotNull(resource.sabrBootstrap)
    val quality = runCatching { AudioQuality.valueOf(Settings.shared.audioQuality) }.getOrDefault(AudioQuality.AUTO)
    val chunks =
        renewingSabrDownload(
            resource,
            openStream = { current, positionMs ->
                SabrAudioStream(
                    GlobalYouTube.client,
                    checkNotNull(current.sabrBootstrap),
                    initialPlayerTimeMs = positionMs,
                    tokenSupplier = current.sabrTokenSupplier,
                    logger = MetrolistInnerTubeLogger,
                ).chunks()
            },
            renew = { current ->
                val resolver =
                    GlobalYouTubeRepository.streamResolver
                        ?: throw IncompleteAudioDownloadException("SABR download renewal is unavailable")
                resolver.resolveRemote(
                    current.videoId,
                    ContentHints(
                        wantVideo = false,
                        sabrFirst = true,
                        playbackClientOverrideId = current.profileId.removeSuffix("__nopo").removeSuffix("__po"),
                    ).withStreamCapabilities(allowHls = false, allowSabr = true, allowBoundedRange = true),
                    quality,
                    refresh = true,
                )
            },
        )
    writeSabrAudio(chunks, destination, bootstrap.contentLengthBytes ?: resource.contentLengthBytes, awaitReady, onProgress, maxBytes)
}

internal suspend fun writeSabrAudio(
    chunks: Flow<SabrChunk>,
    destination: File,
    contentLength: Long?,
    awaitReady: suspend () -> Unit = {},
    onProgress: (Long, Long?) -> Unit = { _, _ -> },
    maxBytes: Long = 512L * 1024 * 1024,
) {
    try {
        withContext(Dispatchers.IO) {
            destination.outputStream().buffered().use { output ->
                collectSabrAudio(chunks, contentLength, maxBytes, awaitReady = awaitReady, onProgress = onProgress) { _, bytes, length ->
                    if (destination.absoluteFile.parentFile!!.usableSpace <= length + 16L * 1024 * 1024) {
                        throw IOException("Insufficient space for audio download")
                    }
                    output.write(bytes, 0, length)
                }
            }
        }
    } catch (error: Throwable) {
        destination.delete()
        throw error
    }
}

object SentryPlaybackErrorReporter {
    private const val PLAYBACK_LOG_EVENTS = 200
    private const val PLAYBACK_LOG_CHARS = 64 * 1024
    private val resourceExtraKeys =
        listOf(
            "playback.selected_client",
            "playback.selected_profile",
            "playback.selected_user_agent",
            "playback.itag",
            "playback.mime_type",
            "playback.codecs",
            "playback.bitrate",
            "playback.sample_rate",
            "playback.stream_attempts",
            "playback.user_agents_tried",
            "playback.authenticated_watch_page",
        )
    private val songExtraKeys =
        listOf(
            "playback.song_duration_seconds",
            "playback.song_explicit",
            "playback.song_source",
        )

    fun setActivePlayback(
        song: SongItem,
        resource: PlaybackResource?,
        recordBreadcrumb: Boolean = true,
    ) {
        Sentry.setTag("playback.video_id", song.id)
        Sentry.setTag("playback.client", resource?.clientName ?: "local")
        Sentry.setTag("playback.profile", resource?.profileId ?: "device-file")
        setSongExtras(song, Sentry::setExtra)
        if (resource != null) {
            setResourceExtras(resource, Sentry::setExtra)
        } else {
            resourceExtraKeys.forEach(Sentry::removeExtra)
        }

        if (recordBreadcrumb) {
            Sentry.addBreadcrumb(
                Breadcrumb().apply {
                    category = "playback"
                    message = "Playback started"
                    level = SentryLevel.INFO
                    setData("video_id", song.id)
                    setData("client", resource?.clientName ?: "local")
                    setData("profile", resource?.profileId ?: "device-file")
                },
            )
        }
    }

    fun clearActivePlayback() {
        listOf("playback.video_id", "playback.client", "playback.profile").forEach(Sentry::removeTag)
        (songExtraKeys + resourceExtraKeys).forEach(Sentry::removeExtra)
    }

    fun report(
        error: Throwable,
        context: PlaybackErrorContext,
        tags: Map<String, String> = emptyMap(),
        extras: Map<String, String> = emptyMap(),
    ) {
        if (!error.shouldReportPlaybackFailure(context)) return
        val eventId =
            Sentry.captureException(error) { scope ->
                scope.level = SentryLevel.ERROR
                scope.setTag("error.domain", "playback")
                scope.setTag("playback.stage", context.stage)
                tags.forEach(scope::setTag)
                extras.forEach(scope::setExtra)
                context.videoId?.let {
                    scope.setTag("playback.video_id", it)
                    scope.setExtra("playback.video_id", it)
                }
                context.clientName?.let { scope.setTag("playback.client", it) }
                context.profileId?.let { scope.setTag("playback.profile", it) }
                context.code?.let { scope.setTag("playback.error_code", it) }
                context.recovered?.let { scope.setTag("playback.recovered", it.toString()) }
                context.song?.let { song -> setSongExtras(song, scope::setExtra) }
                if (context.song != null && context.resource == null) {
                    resourceExtraKeys.forEach(scope::removeExtra)
                    if (context.clientName == null) scope.removeTag("playback.client")
                    if (context.profileId == null) scope.removeTag("playback.profile")
                }
                context.resource?.let { resource -> setResourceExtras(resource, scope::setExtra) }
                val diagnostics = error.streamDiagnostics() ?: context.resource?.streamDiagnostics
                diagnostics?.let { setDiagnosticsExtras(it, scope::setExtra) }
                playbackResolveSummary(PlaybackEventLog.events.value, context.videoId)?.let { summary ->
                    summary.tags.forEach(scope::setTag)
                    summary.extras.forEach { (key, value) -> scope.setExtra(key, redactDiagnosticText(value)) }
                }
            }
        if (eventId != SentryId.EMPTY_ID) {
            Sentry.logger().log(
                SentryLogLevel.ERROR,
                SentryLogParameters.create(
                    SentryAttributes.of(
                        SentryAttribute.stringAttribute("playback.event_id", eventId.toString()),
                        SentryAttribute.stringAttribute("playback.stage", context.stage),
                    ),
                ),
                "$PLAYBACK_FAILURE_LOG_PREFIX%s",
                redactDiagnosticText(PlaybackEventLog.exportText(PLAYBACK_LOG_EVENTS, PLAYBACK_LOG_CHARS)),
            )
        }
    }

    private fun Throwable.streamDiagnostics(): StreamDiagnostics? {
        val pending = ArrayDeque<Throwable>().apply { add(this@streamDiagnostics) }
        val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        while (pending.isNotEmpty()) {
            val current = pending.removeFirst()
            if (!seen.add(current)) continue
            if (current is StreamResolveException && current.diagnostics != null) return current.diagnostics
            current.cause?.let(pending::addLast)
            current.suppressed.forEach(pending::addLast)
        }
        return null
    }

    private fun setSongExtras(
        song: SongItem,
        setExtra: (String, String) -> Unit,
    ) {
        setExtra("playback.song_duration_seconds", song.duration?.toString() ?: "unknown")
        setExtra("playback.song_explicit", song.isExplicit.toString())
        setExtra(
            "playback.song_source",
            if (song.isLocal) {
                "local"
            } else if (song.isUploaded) {
                "upload"
            } else {
                "youtube"
            },
        )
    }

    private fun setResourceExtras(
        resource: PlaybackResource,
        setExtra: (String, String) -> Unit,
    ) {
        setExtra("playback.selected_client", resource.clientName)
        setExtra("playback.selected_profile", resource.profileId)
        setExtra("playback.selected_user_agent", resource.headers["User-Agent"] ?: "none")
        setExtra("playback.itag", resource.itag?.toString() ?: "unknown")
        setExtra("playback.mime_type", resource.mimeType ?: "unknown")
        setExtra("playback.codecs", resource.codecs ?: "unknown")
        setExtra("playback.bitrate", resource.bitrate?.toString() ?: "unknown")
        setExtra("playback.sample_rate", resource.sampleRate?.toString() ?: "unknown")
        resource.streamDiagnostics?.let { setDiagnosticsExtras(it, setExtra) }
            ?: run {
                setExtra("playback.stream_attempts", "none")
                setExtra("playback.user_agents_tried", "none")
                setExtra("playback.authenticated_watch_page", "false")
            }
    }

    private fun setDiagnosticsExtras(
        diagnostics: StreamDiagnostics,
        setExtra: (String, String) -> Unit,
    ) {
        setExtra(
            "playback.stream_attempts",
            diagnostics.attempts.joinToString(" -> ") { attempt ->
                "${attempt.clientName}[${attempt.profileId ?: "unknown"}]=${attempt.outcome}"
            },
        )
        setExtra(
            "playback.user_agents_tried",
            diagnostics.attempts
                .distinctBy { it.clientName to it.userAgent }
                .joinToString("\n") { "${it.clientName}: ${it.userAgent}" },
        )
        setExtra("playback.authenticated_watch_page", diagnostics.usedAuthenticatedWatchPage.toString())
    }
}
