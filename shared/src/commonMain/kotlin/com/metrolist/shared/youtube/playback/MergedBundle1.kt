package com.metrolist.shared.youtube.playback

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.cipher.PlayerConfigRepository
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.innertubex.extraction.PlaybackTrackingData
import com.metrolist.innertubex.extraction.StreamDiagnostics
import com.metrolist.innertubex.extraction.StreamResolveException
import com.metrolist.innertubex.extraction.TokenProvider
import com.metrolist.innertubex.extraction.TokenProviderCapabilities
import com.metrolist.innertubex.extraction.generateClientPlaybackNonce
import com.metrolist.innertubex.extraction.replaceClientPlaybackNonce
import com.metrolist.innertubex.extraction.strategy.PlaybackClientCatalog
import com.metrolist.innertubex.extraction.strategy.PoTokenProviderKind
import com.metrolist.innertubex.sabr.SabrBootstrap
import com.metrolist.innertubex.sabr.SabrFailureKind
import com.metrolist.innertubex.sabr.SabrProtocolException
import com.metrolist.innertubex.sabr.findSabrProtocolException
import com.metrolist.shared.BuildConfig
import com.metrolist.shared.api.musicvideo.CounterpartPositionMap
import com.metrolist.shared.db.entities.FormatEntity
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.playback_error_age_restricted
import com.metrolist.shared.generated.resources.playback_error_explicit_sign_in
import com.metrolist.shared.generated.resources.playback_error_explicit_signed_in
import com.metrolist.shared.generated.resources.playback_error_network
import com.metrolist.shared.generated.resources.playback_error_no_music_video
import com.metrolist.shared.generated.resources.playback_error_no_playable_stream
import com.metrolist.shared.generated.resources.playback_error_sabr_attestation
import com.metrolist.shared.generated.resources.playback_error_track_unavailable
import com.metrolist.shared.generated.resources.playback_error_unknown
import com.metrolist.shared.generated.resources.playback_error_unknown_resolution
import com.metrolist.shared.model.MUSIC_VIDEO_TYPE_LIVE
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.isLive
import com.metrolist.shared.playback.PlaybackFailure
import com.metrolist.shared.playback.PlaybackFailureCategory
import com.metrolist.shared.playback.PlaybackHttpStatusCarrier
import com.metrolist.shared.playback.findPlaybackHttpStatusCode
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.state.GlobalYouTube
import com.metrolist.shared.utils.redactDiagnosticText
import com.metrolist.shared.youtube.strategy.ClientHealthTracker
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import org.jetbrains.compose.resources.StringResource

fun PlaybackResource.toCachedFormatEntity(
    id: String,
    mimeType: String?,
    contentLengthBytes: Long,
): FormatEntity? {
    val itag = itag ?: return null
    val storedMimeType = mimeType?.takeIf(String::isNotBlank) ?: return null
    val codecs = codecs?.takeIf(String::isNotBlank) ?: return null
    val bitrate = bitrate ?: return null
    return FormatEntity(
        id = id,
        itag = itag,
        mimeType = storedMimeType,
        codecs = codecs,
        bitrate = bitrate,
        sampleRate = sampleRate,
        contentLength = contentLengthBytes,
        loudnessDb = loudnessDb,
        perceptualLoudnessDb = perceptualLoudnessDb,
        playbackUrl = null,
    )
}

fun PlaybackResource.withCachedFormat(format: FormatEntity?): PlaybackResource =
    format?.let {
        copy(
            itag = it.itag,
            mimeType = it.mimeType,
            codecs = it.codecs,
            bitrate = it.bitrate,
            sampleRate = it.sampleRate,
            loudnessDb = it.loudnessDb,
            perceptualLoudnessDb = it.perceptualLoudnessDb,
            contentLengthBytes = it.contentLength,
        )
    } ?: this

fun interface LocalAudioSource {
    suspend fun resolve(
        videoId: String,
        song: SongItem?,
    ): PlaybackResource?
}

object MetrolistPlayerConfigRepository : PlayerConfigRepository {
    // Hints only load from the MetrolistGroup/faraday registry; the library rejects every other source.
    override val enabled: Boolean = true

    override val sourceUrl: String
        get() = Settings.shared.githubNTransformConfigUrl

    override val defaultSourceUrl: String
        get() = Settings.DEFAULT_FARADAY_PLAYER_CONFIG_URL

    override var cachedJson: String
        get() = Settings.shared.playerConfigRemoteJson
        set(value) {
            Settings.shared.playerConfigRemoteJson = value
        }

    override var cachedAtMs: Long
        get() = Settings.shared.playerConfigRemoteFetchedAt
        set(value) {
            Settings.shared.playerConfigRemoteFetchedAt = value
        }

    override var cachedSourceUrl: String
        get() = Settings.shared.playerConfigRemoteSourceUrl
        set(value) {
            Settings.shared.playerConfigRemoteSourceUrl = value
        }

    override var cachedEtag: String
        get() = Settings.shared.playerConfigRemoteEtag
        set(value) {
            Settings.shared.playerConfigRemoteEtag = value
        }
}

interface PageBoundPoTokenJavaScriptRuntime {
    val available: Boolean

    suspend fun evaluate(script: String): String

    suspend fun reset()
}

const val PAGE_BOUND_TOKEN_ORIGIN_URL = "https://www.youtube.com/robots.txt"

const val PAGE_BOUND_TOKEN_SCRIPT =
    """
    var bgVmFunctions = null;
    var poTokenMinter = null;
    function loadBotGuard(challengeData) {
      var bgVm = window[challengeData.globalName];
      bgVmFunctions = null;
      if (!bgVm || !bgVm.a) throw new Error("BotGuard VM is unavailable");
      var vmLoad = bgVm.a(challengeData.program, function(asyncSnapshotFunction, shutdownFunction, passEventFunction, checkCameraFunction) {
        bgVmFunctions = { asyncSnapshotFunction: asyncSnapshotFunction, shutdownFunction: shutdownFunction,
          passEventFunction: passEventFunction, checkCameraFunction: checkCameraFunction };
      }, true, undefined, function() {}, [[], []], undefined, false,
        [function() {}, function() {}, function() {}, function() {}, function() {}]);
      return Promise.resolve(vmLoad).then(function() {
        return new Promise(function(resolve, reject) {
          var attempts = 0;
          var interval = setInterval(function() {
            if (bgVmFunctions && bgVmFunctions.asyncSnapshotFunction) { clearInterval(interval); resolve(bgVmFunctions); }
            else if (++attempts >= 10000) { clearInterval(interval); reject(new Error("Timed out waiting for BotGuard snapshot")); }
          }, 1);
        });
      });
    }
    function snapshot(vmFunctions, webPoSignalOutput) {
      return new Promise(function(resolve, reject) {
        try { vmFunctions.asyncSnapshotFunction(function(response) { resolve(response); },
          [undefined, undefined, webPoSignalOutput, undefined]); } catch (error) { reject(error); }
      });
    }
    function runBotGuard(challengeData) {
      var interpreter = challengeData.interpreterJavascript.privateDoNotAccessOrElseSafeScriptWrappedValue;
      if (!interpreter) throw new Error("BotGuard interpreter is unavailable");
      new Function(interpreter)();
      var webPoSignalOutput = [];
      return loadBotGuard({ globalName: challengeData.globalName, program: challengeData.program })
        .then(function(vmFunctions) { return snapshot(vmFunctions, webPoSignalOutput); })
        .then(function(response) { return { webPoSignalOutput: webPoSignalOutput, botguardResponse: response }; });
    }
    async function createPoTokenMinter(webPoSignalOutput, integrityToken) {
      var getMinter = webPoSignalOutput[0];
      if (typeof getMinter !== "function") throw new Error("BotGuard minter factory is unavailable");
      poTokenMinter = await getMinter(integrityToken);
      if (typeof poTokenMinter !== "function") throw new Error("BotGuard minter is unavailable");
    }
    async function obtainPoToken(identifier) {
      if (!poTokenMinter) throw new Error("BotGuard minter has not been initialized");
      var result = await poTokenMinter(identifier);
      if (!(result instanceof Uint8Array)) throw new Error("BotGuard returned an invalid token");
      return result;
    }
    """

@Suppress("FunctionName")
expect fun PlatformTokenProvider(): TokenProvider

/** Estimates throughput in bits per second. */
object PlaybackBandwidthMeter : SynchronizedObject() {
    private const val DEFAULT_BROADBAND_BPS = 20 * 1_000_000L
    private const val DEFAULT_CELLULAR_BPS = 3 * 1_000_000L
    private const val MIN_SAMPLE_DURATION_MS = 20L
    private const val MIN_SAMPLE_BYTES = 8 * 1024L

    private const val ALPHA = 0.25

    private const val MAX_RECENT_SAMPLES = 64
    private const val MIN_RECENT_TRANSFER_MS = 1_000L

    private var currentEstimateBps: Long = DEFAULT_BROADBAND_BPS
    private var sampleCount: Int = 0
    private val recentSamples = ArrayDeque<RecentSample>()

    private class RecentSample(
        val at: TimeSource.Monotonic.ValueTimeMark,
        val bytes: Long,
        val durationMs: Long,
    )

    val estimatedBandwidthBps: Long
        get() =
            synchronized(this) {
                if (sampleCount == 0) {
                    val networkState = PlaybackNetworkStateStore.current
                    if (networkState.scope.contains("cell", ignoreCase = true) || !networkState.connected) {
                        DEFAULT_CELLULAR_BPS
                    } else {
                        DEFAULT_BROADBAND_BPS
                    }
                } else {
                    currentEstimateBps
                }
            }

    fun recordSample(
        bytes: Long,
        durationMs: Long,
    ) {
        if (bytes < MIN_SAMPLE_BYTES || durationMs < MIN_SAMPLE_DURATION_MS) return

        val instantBps = ((bytes * 8.0 * 1000.0) / durationMs).toLong().coerceAtLeast(100_000L)

        synchronized(this) {
            if (sampleCount == 0) {
                currentEstimateBps = instantBps
            } else {
                currentEstimateBps = ((ALPHA * instantBps) + ((1.0 - ALPHA) * currentEstimateBps)).toLong()
            }
            sampleCount++
            recentSamples.addLast(RecentSample(TimeSource.Monotonic.markNow(), bytes, durationMs))
            if (recentSamples.size > MAX_RECENT_SAMPLES) recentSamples.removeFirst()
        }
    }

    /** Returns null with less than one second of transfer time; unlike EMA, drops stale fast samples. */
    fun recentBandwidthBps(window: Duration = 30.seconds): Long? =
        synchronized(this) {
            val samples = recentSamples.filter { it.at.elapsedNow() <= window }
            val transferMs = samples.sumOf { it.durationMs }
            if (transferMs < MIN_RECENT_TRANSFER_MS) null else samples.sumOf { it.bytes } * 8_000L / transferMs
        }

    fun reset(initialEstimateBps: Long? = null) {
        synchronized(this) {
            sampleCount = if (initialEstimateBps != null) 1 else 0
            recentSamples.clear()
            currentEstimateBps = initialEstimateBps ?: DEFAULT_BROADBAND_BPS
        }
    }
}

internal fun presenceLabel(value: String?): String =
    if (value.isNullOrBlank()) {
        "missing"
    } else {
        "present:${value.length}chars"
    }

internal fun presenceLabel(bytes: ByteArray?): String =
    if (bytes == null) {
        "missing"
    } else {
        "present:${bytes.size}bytes"
    }

fun playbackEnvironmentSnapshot(): Map<String, String> =
    buildMap {
        putAll(playbackLogPlatformDetails())
        runCatching { put("appVersion", BuildConfig.APP_VERSION) }
            .onFailure { error -> put("appVersion", "unavailable: ${error::class.simpleName}") }
        runCatching { putAll(Settings.shared.toPlaybackLogDetails()) }
            .onFailure { error ->
                put("settingsSnapshot", "unavailable: ${error::class.simpleName ?: "unknown"}")
            }
        runCatching { putAll(GlobalYouTube.innerTube.toPlaybackSessionLogDetails()) }
            .onFailure { error ->
                put("sessionSnapshot", "unavailable: ${error::class.simpleName ?: "unknown"}")
            }
    }

fun Settings.toPlaybackLogDetails(): Map<String, String> =
    buildMap {
        put("audioQuality", audioQuality)
        put("playbackSpeed", playbackSpeed.toString())
        put("musicVideoQuality", musicVideoQuality.name)
        put("playVideosInMiniPlayer", playVideosInMiniPlayer.toString())
        put("videoViewerVisible", videoViewerVisible.toString())
        put("musicVideoPlaybackEnabled", musicVideoPlaybackEnabled.toString())
        put("youtubeCanvasMode", youtubeCanvasMode.name)
        put("canvasEnabledSources", canvasEnabledSources)
        put("devtoolsPlaybackClient", devtoolsPlaybackClient)
        put("autoSkipNextOnError", autoSkipNextOnError.toString())
        put("contentLanguage", contentLanguage)
        put("contentCountry", contentCountry)
        put("appLanguage", appLanguage)
        put("explicitOnly", explicitOnly.toString())
        put("seekDurationSeconds", seekDurationSeconds.toString())
        put("songCacheEnabled", songCacheEnabled.toString())
        put("maxSongCacheSize", maxSongCacheSize.toString())
        put("audioNormalization", audioNormalization.toString())
        put("skipSilence", skipSilence.toString())
        put("crossfadeEnabled", crossfadeEnabled.toString())
        put("crossfadeDuration", crossfadeDuration.toString())
        put("playerConfigRemoteEnabled", MetrolistPlayerConfigRepository.enabled.toString())
        put("playerConfigRemoteSourceUrl", presenceLabel(playerConfigRemoteSourceUrl))
        put("playerConfigRemoteFetchedAt", playerConfigRemoteFetchedAt.toString())
        put("volume", volume.toString())
        put("accountName", presenceLabel(accountName.takeIf { it.isNotBlank() }))
    }

fun InnerTube.toPlaybackSessionLogDetails(): Map<String, String> {
    val session = sessionSnapshot()
    return buildMap {
        put("signedIn", hasSapCookieAuth(session).toString())
        put("hl", session.locale.hl)
        put("gl", session.locale.gl)
        put("visitorData", presenceLabel(session.visitorData))
        put("dataSyncId", presenceLabel(session.dataSyncId))
        put("authUser", presenceLabel(session.authUser))
        put("useLoginForBrowse", session.useLoginForBrowse.toString())
        put("regionOverrideActive", session.regionOverrideActive.toString())
        put("cookie", presenceLabel(session.cookie))
        put("sapisid", presenceLabel(session.sapisid))
    }
}

fun ContentHints.toPlaybackLogDetails(): Map<String, String> =
    buildMap {
        put("explicit", isExplicit?.toString() ?: "unknown")
        put("kids", isKidsContent?.toString() ?: "unknown")
        put("ageRestricted", isAgeRestricted?.toString() ?: "unknown")
        put("live", isLive?.toString() ?: "unknown")
        put("uploaded", isUploaded?.toString() ?: "unknown")
        put("local", isLocal?.toString() ?: "unknown")
        put("wantVideo", wantVideo.toString())
        put("sabrFirst", sabrFirst.toString())
        put("maxVideoHeight", maxVideoHeight?.toString() ?: "auto")
        playbackClientOverrideId?.takeIf { it.isNotBlank() }?.let { put("clientOverride", it) }
        put("endpointParams", presenceLabel(endpointParams))
    }

fun SongItem.toPlaybackLogDetails(): Map<String, String> =
    buildMap {
        put("songDurationSeconds", duration?.toString() ?: "unknown")
        put("songExplicit", isExplicit.toString())
        put(
            "songSource",
            when {
                isLocal -> {
                    "local"
                }

                isUploaded -> {
                    "upload"
                }

                else -> {
                    "youtube"
                }
            },
        )
        musicVideoType?.takeIf { it.isNotBlank() }?.let { put("musicVideoType", it) }
    }

fun PlaybackFailure.toPlaybackLogDetails(): Map<String, String> =
    buildMap {
        put("failureStage", stage)
        put("failureCategory", category.name)
        sourceName?.takeIf { it.isNotBlank() }?.let { put("failureSource", it) }
        code?.takeIf { it.isNotBlank() }?.let { put("failureCode", it) }
        httpStatusCode?.let { put("httpStatus", it.toString()) }
        playbackInstanceId?.let { put("playbackInstanceId", it.toString()) }
        put("playbackPositionMs", playbackPositionMs.toString())
        put("resumePlayback", resumePlayback.toString())
        put("mediaSourceFailure", isMediaSourceFailure.toString())
        put("excludePlaybackProfile", shouldExcludePlaybackProfile.toString())
        sabrFailureKind?.let { put("sabrFailureKind", it.name) }
    }

fun StreamDiagnostics.toPlaybackLogDetails(): Map<String, String> =
    buildMap {
        put("authenticatedWatchPage", usedAuthenticatedWatchPage.toString())
        if (attempts.isEmpty()) {
            put("streamAttempts", "none")
            put("userAgentsTried", "none")
            return@buildMap
        }
        put(
            "streamAttempts",
            attempts.joinToString(" -> ") { attempt ->
                "${attempt.clientName}[${attempt.profileId ?: "unknown"}]=${attempt.outcome}"
            },
        )
        put(
            "userAgentsTried",
            attempts
                .distinctBy { it.clientName to it.userAgent }
                .joinToString(" | ") { "${it.clientName}: ${it.userAgent}" },
        )
        attempts.forEachIndexed { index, attempt ->
            val prefix = "attempt.${index + 1}"
            put("$prefix.client", attempt.clientName)
            put("$prefix.profile", attempt.profileId ?: "unknown")
            put("$prefix.outcome", PlaybackErrorMessages.attemptOutcome(attempt.outcome))
            put("$prefix.userAgent", attempt.userAgent)
        }
    }

fun SabrBootstrap.toPlaybackLogDetails(): Map<String, String> =
    buildMap {
        put("sabrItag", audioFormat.itag.toString())
        put("sabrLastModified", audioFormat.lastModified.toString())
        audioFormat.xtags?.let { put("sabrXtags", it) }
        put("sabrDurationMs", durationMs.toString())
        contentLengthBytes?.let { put("sabrContentLength", it.toString()) }
        put("sabrMime", mimeType)
        put("sabrClientId", clientName.toString())
        put("sabrClientVersion", clientVersion)
        put("sabrDrc", isDrc.toString())
        put("sabrPoToken", presenceLabel(poToken))
        put("sabrUstreamerConfig", "${videoPlaybackUstreamerConfig.size}bytes")
        put("sabrDiscardVideoItag", discardVideoFormat.itag.toString())
        put("sabrDiscardVideoHeight", discardVideoHeight.toString())
        audioTrackId?.takeIf { it.isNotBlank() }?.let { put("sabrAudioTrackId", it) }
        requestUserAgent?.takeIf { it.isNotBlank() }?.let { put("sabrUserAgent", it) }
        requestOrigin?.takeIf { it.isNotBlank() }?.let { put("sabrOrigin", it) }
        put("sabrUrl", PlaybackUrlRedaction.redact(serverAbrStreamingUrl))
    }

fun TokenProviderCapabilities.toPlaybackLogDetails(): Map<String, String> =
    buildMap {
        put(
            "poTokenProviders",
            if (providers.isEmpty()) {
                "none"
            } else {
                providers.joinToString(",") { it.name }
            },
        )
        put("poTokenUsesWebView", usesWebView.toString())
    }

fun ClientHealthTracker.toPlaybackLogDetails(): Map<String, String> {
    val summary = diagnosticSummary()
    return if (summary.isBlank()) emptyMap() else mapOf("clientHealth" to summary)
}

fun throwableDiagnostics(error: Throwable?): Map<String, String> {
    if (error == null) return emptyMap()
    return buildMap {
        val chain = ArrayList<Throwable>(4)
        generateSequence(error) { current -> current.cause?.takeUnless { it === current } }.forEach(chain::add)
        put(
            "exceptionChain",
            chain.joinToString(" -> ") { current ->
                current::class.simpleName ?: current::class.qualifiedName ?: "Throwable"
            },
        )
        put(
            "exceptionTypes",
            chain.joinToString(",") { current ->
                current::class.simpleName ?: current::class.qualifiedName ?: "Throwable"
            },
        )
        if (error.suppressedExceptions.isNotEmpty()) {
            put(
                "suppressed",
                error.suppressedExceptions.joinToString(" | ") { current ->
                    current::class.simpleName ?: current::class.qualifiedName ?: "Throwable"
                },
            )
        }
        chain.forEach { current ->
            when (current) {
                is StreamResolveException -> {
                    put("resolveReason", current.reason.name)
                    current.diagnostics?.let { putAll(it.toPlaybackLogDetails()) }
                }

                is SabrProtocolException -> {
                    put("sabrKind", current.kind.name)
                }
            }
        }
        error.findPlaybackHttpStatusCode()?.let { put("httpStatus", it.toString()) }
    }
}

fun formatPlaybackLogDetails(details: Map<String, String>): String {
    if (details.isEmpty()) return ""
    return details.entries.joinToString("\n") { (key, value) ->
        if (value.contains('\n')) {
            buildString {
                append("  ")
                append(key)
                append('=')
                value.lineSequence().forEachIndexed { index, line ->
                    if (index == 0) {
                        append(line)
                    } else {
                        append('\n')
                        append("    ")
                        append(line)
                    }
                }
            }
        } else {
            "  $key=$value"
        }
    }
}

fun PlaybackResource.toPlaybackLogDetails(): Map<String, String> =
    buildMap {
        put("transport", if (isSabr) "SABR" else "Direct")
        put("client", clientName)
        put("profile", profileId)
        itag?.let { put("itag", it.toString()) }
        mimeType?.let { put("mime", it) }
        codecs?.let { put("codecs", it) }
        bitrate?.let { put("bitrate", it.toString()) }
        sampleRate?.let { put("sampleRate", it.toString()) }
        loudnessDb?.let { put("loudnessDb", it.toString()) }
        contentLengthBytes?.let { put("contentLength", it.toString()) }
        put("requireBoundedRange", requireBoundedRange.toString())
        put("useRangeChunks", useRangeChunks.toString())
        put("rangeChunkSizeBytes", rangeChunkSizeBytes.toString())
        put("url", PlaybackUrlRedaction.redact(url))
        PlaybackUrlRedaction.host(url)?.let { put("urlHost", it) }
        val headerNames = headers.keys.sorted()
        if (headerNames.isNotEmpty()) put("headerKeys", headerNames.joinToString(","))
        headers["User-Agent"]?.let { put("userAgent", it) }
        headers["Range"]?.let { put("range", it) }
        headers["Origin"]?.let { origin ->
            put("originPresent", "true")
            PlaybackUrlRedaction.host(origin)?.let { put("originHost", it) }
        }
        headers["Referer"]?.let { referer ->
            put("refererPresent", "true")
            PlaybackUrlRedaction.host(referer)?.let { put("refererHost", it) }
        }
        sabrBootstrap?.let { putAll(it.toPlaybackLogDetails()) }
        videoItag?.let { put("videoItag", it.toString()) }
        videoWidth?.let { put("videoWidth", it.toString()) }
        videoHeight?.let { put("videoHeight", it.toString()) }
        videoMimeType?.let { put("videoMime", it) }
        videoCodecs?.let { put("videoCodecs", it) }
        videoBitrate?.let { put("videoBitrate", it.toString()) }
        videoContentLengthBytes?.let { put("videoContentLength", it.toString()) }
        videoUrl?.let { put("videoUrl", PlaybackUrlRedaction.redact(it)) }
        if (availableVideoHeights.isNotEmpty()) {
            put("availableVideoHeights", availableVideoHeights.joinToString(","))
        }
        expiresAt?.let { put("expiresAt", it.toString()) }
        streamDiagnostics?.let { putAll(it.toPlaybackLogDetails()) }
    }

fun Throwable.playbackErrorResource(signedIn: Boolean): StringResource {
    if (findSabrProtocolException()?.kind == SabrFailureKind.ATTESTATION_REQUIRED) return Res.string.playback_error_sabr_attestation
    val failure =
        generateSequence(this) { it.cause?.takeUnless { cause -> cause === it } }
            .filterIsInstance<StreamResolveException>()
            .firstOrNull()
    return when (failure?.reason) {
        StreamResolveException.Reason.EXPLICIT_UNSUPPORTED -> {
            if (signedIn) Res.string.playback_error_explicit_signed_in else Res.string.playback_error_explicit_sign_in
        }

        StreamResolveException.Reason.NO_PLAYABLE_STREAM -> {
            Res.string.playback_error_no_playable_stream
        }

        StreamResolveException.Reason.UNAVAILABLE -> {
            Res.string.playback_error_track_unavailable
        }

        StreamResolveException.Reason.AGE_RESTRICTED -> {
            Res.string.playback_error_age_restricted
        }

        StreamResolveException.Reason.NO_MUSIC_VIDEO -> {
            Res.string.playback_error_no_music_video
        }

        StreamResolveException.Reason.NETWORK -> {
            Res.string.playback_error_network
        }

        StreamResolveException.Reason.UNKNOWN -> {
            Res.string.playback_error_unknown_resolution
        }

        null -> {
            Res.string.playback_error_unknown
        }
    }
}

object PlaybackErrorMessages {
    fun describe(error: Throwable?): String {
        if (error == null) return "Unknown playback error (no exception was attached)."
        val parts = ArrayList<String>(4)
        generateSequence(error) { current -> current.cause?.takeUnless { it === current } }
            .forEach { current ->
                describeOne(current)?.let(parts::add)
            }
        return parts.distinct().joinToString(" ").ifBlank {
            error::class.simpleName?.let { "$it was thrown." } ?: "Unknown playback error."
        }
    }

    fun httpStatus(code: Int): String =
        when (code) {
            403 -> {
                "HTTP 403 Forbidden: YouTube's CDN refused the media request. " +
                    "The URL likely expired, the poToken is missing/invalid, or this client is blocked for the video."
            }

            404 -> {
                "HTTP 404 Not Found: the media URL no longer exists."
            }

            410 -> {
                "HTTP 410 Gone: the media URL expired and must be resolved again."
            }

            416 -> {
                "HTTP 416 Range Not Satisfiable: the player requested a byte range the CDN does not have. " +
                    "This often means the range strategy does not match the stream."
            }

            429 -> {
                "HTTP 429 Too Many Requests: YouTube is rate-limiting media downloads."
            }

            in 500..599 -> {
                "HTTP $code: YouTube's media server failed while serving audio."
            }

            else -> {
                "HTTP $code: unexpected media-server status."
            }
        }

    fun playabilityStatus(status: String?): String {
        val normalized = status.orEmpty().uppercase()
        val meaning =
            when (normalized) {
                "OK" -> {
                    "YouTube marked the player response as playable."
                }

                "UNPLAYABLE" -> {
                    "YouTube marked this video unplayable for the attempted client."
                }

                "LOGIN_REQUIRED" -> {
                    "This client needs a signed-in YouTube session."
                }

                "AGE_CHECK_REQUIRED", "AGE_VERIFICATION_REQUIRED", "CONTENT_CHECK_REQUIRED" -> {
                    "YouTube requires age verification before this client can play the video."
                }

                "LIVE_STREAM_OFFLINE" -> {
                    "The live stream is currently offline."
                }

                "ERROR" -> {
                    "YouTube returned a generic player error for this client."
                }

                "VIDEO_UNAVAILABLE" -> {
                    "YouTube says this video is unavailable."
                }

                else -> {
                    if (normalized.isBlank()) {
                        "YouTube did not return a playability status."
                    } else {
                        "YouTube playability status $normalized."
                    }
                }
            }
        return meaning
    }

    fun sabrFailureKind(kind: SabrFailureKind?): String =
        when (kind) {
            SabrFailureKind.ATTESTATION_REQUIRED -> {
                "SABR attestation required: YouTube refused to send audio until a valid Proof-of-Origin token is attached."
            }

            SabrFailureKind.RELOAD_PLAYER -> {
                "SABR asked the player response to be reloaded before streaming can continue."
            }

            SabrFailureKind.PROTOCOL -> {
                "SABR protocol failure: the UMP stream did not make audio progress or returned an unrecoverable protocol error."
            }

            null -> {
                "SABR failure with no classified kind."
            }
        }

    fun attemptOutcome(outcome: String): String {
        val playabilityPrefix = "playability:"
        val requestPrefix = "request:"
        val selectionPrefix = "selection:"
        return when {
            outcome == "playable_response" -> {
                "returned a playable player response"
            }

            outcome == "no_playable_response" -> {
                "returned no playable player response"
            }

            outcome.startsWith(playabilityPrefix) -> {
                playabilityStatus(outcome.removePrefix(playabilityPrefix))
            }

            outcome.startsWith(requestPrefix) -> {
                "InnerTube player request failed (${outcome.removePrefix(requestPrefix)})."
            }

            outcome.startsWith(selectionPrefix) -> {
                "skipped during client selection: ${outcome.removePrefix(selectionPrefix).replace("+", ", ")}"
            }

            else -> {
                outcome
            }
        }
    }

    fun streamResolveReason(reason: StreamResolveException.Reason): String =
        when (reason) {
            StreamResolveException.Reason.NO_PLAYABLE_STREAM -> {
                "No playable audio stream was found after trying the available InnerTube clients."
            }

            StreamResolveException.Reason.EXPLICIT_UNSUPPORTED -> {
                "This explicit track is not playable with the current YouTube session or client set."
            }

            StreamResolveException.Reason.UNAVAILABLE -> {
                "YouTube reports this track as unavailable."
            }

            StreamResolveException.Reason.AGE_RESTRICTED -> {
                "YouTube reports this track as age-restricted."
            }

            StreamResolveException.Reason.NO_MUSIC_VIDEO -> {
                "No music video counterpart was found for this track."
            }

            StreamResolveException.Reason.NETWORK -> {
                "Could not reach YouTube to fetch stream data."
            }

            StreamResolveException.Reason.UNKNOWN -> {
                "Stream resolution failed for an unknown reason."
            }
        }

    private fun describeOne(error: Throwable): String? {
        if (error is CancellationException) return null
        return when (error) {
            is SabrProtocolException -> {
                sabrFailureKind(error.kind)
            }

            is StreamResolveException -> {
                buildString {
                    append(streamResolveReason(error.reason))
                    error.diagnostics?.attempts?.takeIf { it.isNotEmpty() }?.let { attempts ->
                        append(" Client attempts: ")
                        append(
                            attempts.joinToString("; ") { attempt ->
                                "${attempt.clientName}/${attempt.profileId ?: "no-profile"}: ${attemptOutcome(attempt.outcome)}"
                            },
                        )
                    }
                }
            }

            else -> {
                if (error is PlaybackHttpStatusCarrier) {
                    error.playbackHttpStatusCode?.let { return httpStatus(it) }
                }
                val name = error::class.simpleName.orEmpty()
                when (name) {
                    "UnknownHostException", "UnresolvedAddressException" -> {
                        "DNS lookup failed: the device could not resolve YouTube's host name."
                    }

                    "ConnectException", "NoRouteToHostException" -> {
                        "Network connect failed: the device could not open a connection to YouTube."
                    }

                    "SocketTimeoutException", "ConnectTimeoutException", "HttpRequestTimeoutException" -> {
                        "Network timeout while talking to YouTube or the media CDN."
                    }

                    "SSLHandshakeException", "SSLException" -> {
                        "TLS handshake failed while connecting to YouTube or the media CDN."
                    }

                    else -> {
                        name.takeIf { it.isNotBlank() }?.let { "$it was thrown." }
                    }
                }
            }
        }
    }
}

object PlaybackUrlRedaction {
    fun host(url: String): String? {
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return null
        val start = schemeEnd + 3
        val end =
            url.indexOfAny(charArrayOf('/', '?', '#'), start).let { index ->
                if (index < 0) url.length else index
            }
        return url.substring(start, end).takeIf { it.isNotBlank() }
    }

    fun redact(url: String): String = "<redacted-url:${url.length}chars>"
}

enum class PlaybackEventLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR,
}

enum class PlaybackEventKind {
    RESOLVE,
    CLIENT,
    STREAM,
    SABR,
    PLAYER,
    QUEUE,
    RECOVERY,
    TOKEN,
    CIPHER,
    TRACE,
    NETWORK,
    IMPORT,
    SYNC,
    OTHER,
}

data class PlaybackEvent(
    val id: Long,
    val timestampMs: Long,
    val level: PlaybackEventLevel,
    val kind: PlaybackEventKind,
    val message: String,
    val videoId: String? = null,
    val clientName: String? = null,
    val profileId: String? = null,
    val details: Map<String, String> = emptyMap(),
) {
    fun toLogLine(): String =
        buildString {
            append(Instant.fromEpochMilliseconds(timestampMs).toString())
            append(' ')
            append(level.name)
            append(' ')
            append(kind.name)
            videoId?.takeIf { it.isNotBlank() }?.let { append(" videoId=").append(it) }
            clientName?.takeIf { it.isNotBlank() }?.let { append(" client=").append(it) }
            profileId?.takeIf { it.isNotBlank() }?.let { append(" profile=").append(it) }
            append('\n')
            append("  ")
            append(message)
            if (details.isNotEmpty()) {
                append('\n')
                append(formatPlaybackLogDetails(details))
            }
        }
}

class PlaybackEventBuffer internal constructor(
    private val capacity: Int,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    init {
        require(capacity > 0)
    }

    private val lock = SynchronizedObject()
    private val entries = ArrayDeque<Lazy<PlaybackEvent>>(capacity)
    private val revision = MutableStateFlow(0L)
    private var nextId = 0L

    val value: List<PlaybackEvent>
        get() = synchronized(lock) { entries.toList() }.map { it.value }

    val updates: Flow<List<PlaybackEvent>> =
        flow {
            revision.collect {
                emit(value)
                delay(250)
            }
        }.flowOn(dispatcher)

    internal fun append(event: (Long) -> PlaybackEvent) {
        synchronized(lock) {
            val id = ++nextId
            if (entries.size == capacity) entries.removeFirst()
            entries.addLast(lazy { event(id) })
            revision.value++
        }
    }

    internal fun clear() {
        synchronized(lock) {
            entries.clear()
            revision.value++
        }
    }
}

object PlaybackEventLog {
    const val MAX_EVENTS = 500
    val events = PlaybackEventBuffer(MAX_EVENTS)
    private var lastStructuredFailure: StructuredFailure? = null

    fun debug(
        kind: PlaybackEventKind,
        message: String,
        videoId: String? = null,
        clientName: String? = null,
        profileId: String? = null,
        details: Map<String, String> = emptyMap(),
        error: Throwable? = null,
    ) = record(
        PlaybackEventLevel.DEBUG,
        kind,
        message,
        videoId,
        clientName,
        profileId,
        details,
        error,
    )

    fun info(
        kind: PlaybackEventKind,
        message: String,
        videoId: String? = null,
        clientName: String? = null,
        profileId: String? = null,
        details: Map<String, String> = emptyMap(),
    ) = record(PlaybackEventLevel.INFO, kind, message, videoId, clientName, profileId, details)

    fun warn(
        kind: PlaybackEventKind,
        message: String,
        videoId: String? = null,
        clientName: String? = null,
        profileId: String? = null,
        details: Map<String, String> = emptyMap(),
        error: Throwable? = null,
    ) = record(
        PlaybackEventLevel.WARN,
        kind,
        message,
        videoId,
        clientName,
        profileId,
        details,
        error,
    )

    fun error(
        kind: PlaybackEventKind,
        message: String,
        videoId: String? = null,
        clientName: String? = null,
        profileId: String? = null,
        details: Map<String, String> = emptyMap(),
        error: Throwable? = null,
    ) = record(
        PlaybackEventLevel.ERROR,
        kind,
        message,
        videoId,
        clientName,
        profileId,
        details,
        error,
    )

    fun record(
        level: PlaybackEventLevel,
        kind: PlaybackEventKind,
        message: String,
        videoId: String? = null,
        clientName: String? = null,
        profileId: String? = null,
        details: Map<String, String> = emptyMap(),
        error: Throwable? = null,
        describePlaybackError: Boolean = true,
    ) {
        val timestampMs = Clock.System.now().toEpochMilliseconds()
        val diagnosticMessage =
            redactDiagnosticText(
                when {
                    error == null -> message
                    describePlaybackError -> mergeMessage(message, error)
                    else -> "$message (${error::class.simpleName ?: "failure"})"
                },
            )
        val diagnosticDetails =
            (if (error == null) details else details + throwableDiagnostics(error))
                .mapValues { (_, value) -> redactDiagnosticText(value) }
        events.append { id ->
            PlaybackEvent(
                id = id,
                timestampMs = timestampMs,
                level = level,
                kind = kind,
                message = diagnosticMessage,
                videoId = videoId,
                clientName = clientName,
                profileId = profileId,
                details = diagnosticDetails,
            )
        }
    }

    fun error(
        kind: PlaybackEventKind,
        tag: String,
        message: String,
        error: Throwable,
    ) {
        val timestampMs = Clock.System.now().toEpochMilliseconds()
        lastStructuredFailure = StructuredFailure(tag, error::class.simpleName, error.hashCode(), timestampMs)
        val diagnosticMessage = redactDiagnosticText("[$tag] $message (${error::class.simpleName ?: "failure"})")
        val diagnosticDetails = throwableDiagnostics(error).mapValues { (_, value) -> redactDiagnosticText(value) }
        events.append { id ->
            PlaybackEvent(
                id = id,
                timestampMs = timestampMs,
                level = PlaybackEventLevel.ERROR,
                kind = kind,
                message = diagnosticMessage,
                details = diagnosticDetails,
            )
        }
    }

    fun captureYtLogger(
        level: PlaybackEventLevel,
        tag: String,
        message: String,
        error: Throwable? = null,
        videoId: String? = null,
        details: Map<String, String> = emptyMap(),
    ) {
        record(
            level = level,
            kind = kindForYtTag(tag),
            message = "[$tag] $message",
            videoId = videoId,
            clientName = details["client"],
            details = details,
            error = error,
        )
    }

    fun captureApplicationFailure(
        level: PlaybackEventLevel,
        tag: String,
        message: String,
        error: Throwable? = null,
    ) {
        if (level != PlaybackEventLevel.WARN && level != PlaybackEventLevel.ERROR) return
        val structuredFailure = lastStructuredFailure
        lastStructuredFailure = null
        if (error != null && structuredFailure?.matches(tag, error) == true) return
        val failureDetails = error?.let(::safeFailureDetails).orEmpty()
        record(
            level = level,
            kind = kindForYtTag(tag).takeUnless { it == PlaybackEventKind.TRACE } ?: PlaybackEventKind.OTHER,
            message = "[$tag] $message${failureDetails.takeIf { it.isNotEmpty() }?.let { " ($it)" }.orEmpty()}",
            describePlaybackError = false,
        )
    }

    private fun safeFailureDetails(error: Throwable): String {
        val causes =
            generateSequence(error) { current -> current.cause?.takeUnless { it === current } }
                .take(5)
                .mapNotNull { it::class.simpleName }
                .distinct()
                .toList()
        val status = error.findPlaybackHttpStatusCode()
        return (causes + listOfNotNull(status?.let { "HTTP $it" })).joinToString(" caused by ")
    }

    private data class StructuredFailure(
        val tag: String,
        val exceptionType: String?,
        val errorHashCode: Int,
        val timestampMs: Long,
    ) {
        fun matches(
            tag: String,
            error: Throwable,
        ): Boolean =
            this.tag == tag &&
                exceptionType == error::class.simpleName &&
                errorHashCode == error.hashCode() &&
                Clock.System.now().toEpochMilliseconds() - timestampMs in 0..1_000
    }

    fun clear() {
        lastStructuredFailure = null
        events.clear()
    }

    fun exportText(
        maxEvents: Int = MAX_EVENTS,
        maxChars: Int = Int.MAX_VALUE,
    ): String {
        val allEvents = events.value
        val snapshot = allEvents.takeLast(maxEvents.coerceAtLeast(0))
        val header =
            buildString {
                appendLine("Metrolist application event log")
                appendLine("Exported: ${Instant.fromEpochMilliseconds(Clock.System.now().toEpochMilliseconds())}")
                appendLine("Events: ${snapshot.size} of ${allEvents.size}")
                appendLine("Environment:")
                formatPlaybackLogDetails(playbackEnvironmentSnapshot()).lineSequence().forEach { line ->
                    appendLine(line)
                }
                appendLine("---")
            }
        if (header.length >= maxChars) return header.take(maxChars.coerceAtLeast(0))

        val availableChars = maxChars - header.length
        val lines = ArrayDeque<String>()
        var bodyLength = 0
        for (event in snapshot.asReversed()) {
            val line = "${event.toLogLine()}\n"
            if (line.length > availableChars - bodyLength) break
            lines.addFirst(line)
            bodyLength += line.length
        }
        if (lines.size == snapshot.size) return header + lines.joinToString("")

        val marker = "--- older events omitted ---\n"
        while (lines.isNotEmpty() && bodyLength + marker.length > availableChars) {
            bodyLength -= lines.removeFirst().length
        }
        return (header + marker + lines.joinToString("")).take(maxChars.coerceAtLeast(0))
    }

    private fun mergeMessage(
        message: String,
        error: Throwable?,
    ): String {
        if (error == null) return message
        val described = PlaybackErrorMessages.describe(error)
        return if (message.isBlank()) {
            described
        } else if (described.isBlank() || message.contains(described)) {
            message
        } else {
            "$message $described"
        }
    }

    private fun kindForYtTag(tag: String): PlaybackEventKind =
        when {
            tag.contains("Sabr", ignoreCase = true) -> {
                PlaybackEventKind.SABR
            }

            tag.contains("Token", ignoreCase = true) || tag.contains("BotGuard", ignoreCase = true) -> {
                PlaybackEventKind.TOKEN
            }

            tag.contains("Cipher", ignoreCase = true) ||
                tag.contains("Ejs", ignoreCase = true) ||
                tag.contains("PlayerConfig", ignoreCase = true) -> {
                PlaybackEventKind.CIPHER
            }

            tag.contains("StreamResolver", ignoreCase = true) ||
                tag.contains("InnerTubeExtractor", ignoreCase = true) ||
                tag.contains("YtConfig", ignoreCase = true) -> {
                PlaybackEventKind.RESOLVE
            }

            tag.contains("PlayerClient", ignoreCase = true) || tag == "InnerTube" -> {
                PlaybackEventKind.CLIENT
            }

            tag.contains("MusicVideo", ignoreCase = true) || tag.contains("Player", ignoreCase = true) -> {
                PlaybackEventKind.PLAYER
            }

            else -> {
                PlaybackEventKind.TRACE
            }
        }
}

internal const val PLAYBACK_EVENT_PREVIEW_CHARS = 4_096

internal fun PlaybackEvent.previewText(formatTimestamp: (Long) -> String): String =
    buildString {
        var truncated = false

        fun appendPreview(value: String) {
            val count = minOf(value.length, PLAYBACK_EVENT_PREVIEW_CHARS - length)
            append(value, 0, count)
            if (count < value.length) truncated = true
        }

        appendPreview(formatTimestamp(timestampMs))
        appendPreview(" ${level.name} ${kind.name}")
        clientName?.takeIf(String::isNotBlank)?.let {
            appendPreview(" client=")
            appendPreview(it)
        }
        profileId?.takeIf(String::isNotBlank)?.let {
            appendPreview(" profile=")
            appendPreview(it)
        }
        videoId?.takeIf(String::isNotBlank)?.let {
            appendPreview(" videoId=")
            appendPreview(it)
        }
        appendPreview("\n  ")
        appendPreview(message)
        if (length == PLAYBACK_EVENT_PREVIEW_CHARS) {
            if (details.isNotEmpty()) truncated = true
        } else {
            for ((key, value) in details.entries.sortedBy { it.key }) {
                if (length == PLAYBACK_EVENT_PREVIEW_CHARS) {
                    truncated = true
                    break
                }
                appendPreview("\n  ")
                appendPreview(key)
                appendPreview("=")
                appendPreview(value)
            }
        }
        if (truncated) {
            setLength(length - if (this[length - 2].isHighSurrogate()) 2 else 1)
            append('…')
        }
    }

internal expect fun playbackLogPlatformDetails(): Map<String, String>

data class PlaybackNetworkState(
    val scope: String,
    val connected: Boolean = true,
    val isCellular: Boolean = false,
) {
    init {
        require(scope.length <= 128) { "Network scope is too long" }
        require(scope.none { it.isWhitespace() }) { "Network scope must be normalized" }
    }
}

object PlaybackNetworkStateStore {
    private val _state = MutableStateFlow(PlaybackNetworkState(scope = "", connected = true))
    val state: StateFlow<PlaybackNetworkState> = _state.asStateFlow()

    val current: PlaybackNetworkState
        get() = _state.value

    fun publish(state: PlaybackNetworkState) {
        _state.value = state
    }
}

data class PlaybackResource(
    val videoId: String,
    val url: String,
    val headers: Map<String, String>,
    val loudnessDb: Double?,
    val expiresAt: Instant?,
    val perceptualLoudnessDb: Double? = null,
    val contentLengthBytes: Long? = null,
    val itag: Int? = null,
    val mimeType: String? = null,
    val codecs: String? = null,
    val bitrate: Int? = null,
    val sampleRate: Int? = null,
    val durationSeconds: Long? = null,
    val clientName: String = "unknown",
    val profileId: String = "unknown",
    val requireBoundedRange: Boolean = true,
    val useRangeChunks: Boolean = false,
    val rangeChunkSizeBytes: Long = 1_048_576L,
    val playbackTracking: PlaybackTrackingData? = null,
    val streamDiagnostics: StreamDiagnostics? = null,
    val videoUrl: String? = null,
    val videoWidth: Int? = null,
    val videoHeight: Int? = null,
    val videoMimeType: String? = null,
    val videoCodecs: String? = null,
    val videoBitrate: Int? = null,
    val videoItag: Int? = null,
    val videoContentLengthBytes: Long? = null,
    val sabrBootstrap: SabrBootstrap? = null,
    val sabrVideoBootstrap: SabrBootstrap? = null,
    val availableVideoHeights: List<Int> = emptyList(),
    val counterpartSource: String? = null,
    val musicVideoId: String? = null,
    val musicVideoPositionMap: CounterpartPositionMap? = null,
    val allowPlaybackTrackingFallback: Boolean = false,
    val sabrTokenSupplier: (suspend () -> ByteArray?)? = null,
    val onSabrAttestationPending: (() -> Unit)? = null,
    val isLive: Boolean = false,
    val playbackTrackingSessionFingerprint: String? = null,
) {
    val networkUrl: String?
        get() =
            (sabrBootstrap?.serverAbrStreamingUrl ?: url).takeIf {
                it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
            }

    val isDirectFile: Boolean
        get() =
            !isSabr && !mimeType.orEmpty().contains("mpegurl", ignoreCase = true) &&
                !mimeType.orEmpty().contains("dash+xml", ignoreCase = true) &&
                !url.substringBefore('?').endsWith(".m3u8", ignoreCase = true) &&
                !url.substringBefore('?').endsWith(".mpd", ignoreCase = true)

    /** A muxed audio/video file played for its audio; too large and low quality to keep as cached audio. */
    val isMuxedProgressive: Boolean
        get() = isDirectFile && videoUrl == null && mimeType.orEmpty().startsWith("video/", ignoreCase = true)

    val hasDirectVideo: Boolean
        get() = !videoUrl.isNullOrBlank() && !videoUrl.startsWith("sabr-video://")

    val isSabr: Boolean
        get() = sabrBootstrap != null

    val hasSabrVideo: Boolean
        get() = sabrVideoBootstrap?.selectedVideoFormat != null

    val hasVideo: Boolean
        get() = hasDirectVideo || hasSabrVideo

    fun hasSameSabrAudio(other: PlaybackResource): Boolean {
        val first = sabrBootstrap ?: return false
        val second = other.sabrBootstrap ?: return false
        return first.videoId == second.videoId && first.audioFormat.lastModified > 0L &&
            first.audioFormat == second.audioFormat && first.audioTrackId == second.audioTrackId &&
            first.isDrc == second.isDrc && first.mimeType == second.mimeType && first.durationMs == second.durationMs &&
            (first.contentLengthBytes ?: contentLengthBytes) == (second.contentLengthBytes ?: other.contentLengthBytes)
    }
}

/** Keeps the queue's live state in step with the resolved stream; a recording gets its finite duration back. */
fun SongItem.matchingLiveState(resource: PlaybackResource): SongItem =
    when {
        resource.isLive && !isLive -> copy(musicVideoType = MUSIC_VIDEO_TYPE_LIVE, duration = null)
        !resource.isLive && isLive && (resource.durationSeconds ?: 0L) > 0L -> copy(duration = resource.durationSeconds)
        else -> this
    }

fun isLiveStreamUrl(url: String): Boolean =
    url.contains("yt_live_broadcast", ignoreCase = true) ||
        url.contains("/live/1", ignoreCase = true) ||
        url.contains("live=1", ignoreCase = true) ||
        url.contains("/hls_playlist/", ignoreCase = true) ||
        url.contains("/hls_variant/", ignoreCase = true)

internal fun PlaybackResource.withFreshClientPlaybackNonce(): PlaybackResource = withClientPlaybackNonce(generateClientPlaybackNonce())

fun PlaybackResource.withClientPlaybackNonce(clientPlaybackNonce: String): PlaybackResource {
    val tracking = playbackTracking ?: return this
    return copy(
        url = replaceClientPlaybackNonce(url, clientPlaybackNonce),
        videoUrl = videoUrl?.let { replaceClientPlaybackNonce(it, clientPlaybackNonce) },
        playbackTracking = tracking.copy(clientPlaybackNonce = clientPlaybackNonce),
        sabrBootstrap =
            sabrBootstrap?.copy(
                serverAbrStreamingUrl = replaceClientPlaybackNonce(sabrBootstrap.serverAbrStreamingUrl, clientPlaybackNonce),
            ),
    )
}

internal fun sabrStreamingTokenSupplier(
    bootstrap: SabrBootstrap,
    profileId: String,
    innerTube: InnerTube,
    provider: TokenProvider?,
): (suspend () -> ByteArray?)? {
    if (bootstrap.poToken != null || provider == null) return null
    val manifest = PlaybackClientCatalog.findManifest(profileId.substringBefore("__")) ?: return null
    // Native tokenless profiles have no declared web-token rule; try page attestation and let rejection recover.
    val kinds =
        manifest.poTokens.gvs.providers
            .ifEmpty { setOf(PoTokenProviderKind.WEBPAGE_ATTESTATION) }
    if (kinds.none { it in provider.capabilities.providers }) return null
    val session = innerTube.sessionSnapshot()
    return supplier@{
        if (innerTube.sessionSnapshot().generation != session.generation || kinds.none { it in provider.capabilities.providers }) {
            return@supplier null
        }
        val visitor =
            bootstrap.tokenVisitorData?.takeIf(String::isNotBlank)
                ?: session.visitorData?.takeIf(String::isNotBlank)
                ?: innerTube.fetchFreshVisitorData(session)
                ?: return@supplier null

        fun isCurrent(): Boolean =
            innerTube.sessionSnapshot().generation == session.generation ||
                (session.visitorData.isNullOrBlank() && innerTube.sessionSnapshotWithVisitorData(session, visitor) != null)
        if (!isCurrent()) return@supplier null
        val result = provider.getPoToken(bootstrap.videoId, visitor, session.cookie.takeIf { manifest.request.cookies })
        if (!isCurrent() || result?.visitorData != visitor) return@supplier null
        val token = result.streamingDataToken
        if (token.isBlank() || token.length > 21848) return@supplier null
        val standard = token.replace('-', '+').replace('_', '/')
        Base64
            .decode(standard.padEnd(standard.length + (4 - standard.length % 4) % 4, '='))
            .takeIf { it.isNotEmpty() && it.size <= 16 * 1024 }
    }
}

interface StreamResolver {
    suspend fun resolve(
        videoId: String,
        hints: ContentHints = ContentHints(),
        audioQuality: AudioQuality = AudioQuality.AUTO,
        sourceSong: SongItem? = null,
    ): PlaybackResource

    suspend fun refresh(
        videoId: String,
        hints: ContentHints = ContentHints(),
        audioQuality: AudioQuality = AudioQuality.AUTO,
        sourceSong: SongItem? = null,
    ): PlaybackResource

    suspend fun resolveRemote(
        videoId: String,
        hints: ContentHints,
        audioQuality: AudioQuality,
        sourceSong: SongItem? = null,
        refresh: Boolean = false,
        excludedProfiles: Set<String> = emptySet(),
    ): PlaybackResource =
        if (refresh) refresh(videoId, hints, audioQuality, sourceSong) else resolve(videoId, hints, audioQuality, sourceSong)

    suspend fun prewarm() {}

    suspend fun clearPlaybackFailures(videoId: String) {}

    suspend fun invalidateNetworkScope(state: PlaybackNetworkState) {}

    /** Drops outage backoff tripped while the platform restricted background network access. */
    suspend fun resetExtractionBackoff() {}

    suspend fun invalidateAttestation() {}

    suspend fun refreshPlayerConfigAfterStreamRejection(): Boolean = false

    suspend fun close() {}

    suspend fun reportPlaybackFailure(
        videoId: String,
        clientName: String?,
        responseCode: Int?,
        profileId: String? = null,
        hints: ContentHints = ContentHints(),
        category: PlaybackFailureCategory = PlaybackFailureCategory.UNKNOWN,
    ) {}

    suspend fun reportPlaybackSuccess(
        profileId: String?,
        hints: ContentHints = ContentHints(),
    ) {}
}

/** Access under the token provider's mutex. Cancellation is never recorded as a failure. */
internal class TokenFailureCooldown(
    private val elapsedMs: () -> Long = ::playbackElapsedMs,
    private val networkState: () -> PlaybackNetworkState = { PlaybackNetworkStateStore.current },
) {
    private data class Scope(
        val visitorData: String?,
        val cookie: String?,
        val network: PlaybackNetworkState,
    )

    private var scope: Scope? = null
    private var untilMs = 0L
    private var backoffMs = 30_000L

    fun isCoolingDown(
        visitorData: String?,
        cookie: String?,
    ): Boolean {
        val current = Scope(visitorData, cookie, networkState())
        val previous = scope
        if (previous == null || previous.cookie != cookie || previous.network != current.network ||
            (visitorData != null && previous.visitorData != null && previous.visitorData != visitorData)
        ) {
            reset()
        }
        scope = current.copy(visitorData = visitorData ?: scope?.visitorData)
        return elapsedMs() < untilMs
    }

    fun recordFailure(
        visitorData: String?,
        cookie: String?,
    ) {
        if (scope?.network?.let { it != networkState() } == true) {
            reset()
            return
        }
        isCoolingDown(visitorData, cookie)
        untilMs = elapsedMs() + backoffMs
        backoffMs = (backoffMs * 2).coerceAtMost(120_000L)
    }

    fun reset() {
        scope = null
        untilMs = 0L
        backoffMs = 30_000L
    }
}

/**
 * Remembers that YouTube recently rejected web PO tokens (SABR stuck in attestation pending, or 403 on a tokenized
 * direct URL). While set, playback prefers the tokenless VISIONOS 0.1 client, which keeps playing without a token.
 */
object WebPoTokenHealth {
    const val TOKENLESS_AUDIO_CLIENT = "VISIONOS_0_1"
    const val TOKENLESS_AUDIO_PROFILE = "VISIONOS_0_1__nopo"
    private const val REJECTION_TTL_MS = 30 * 60_000L

    @Volatile
    private var rejectedUntilMs = 0L

    fun recordRejection(nowMs: Long = Clock.System.now().toEpochMilliseconds()) {
        rejectedUntilMs = nowMs + REJECTION_TTL_MS
    }

    fun tokensRejected(nowMs: Long = Clock.System.now().toEpochMilliseconds()): Boolean = nowMs < rejectedUntilMs

    internal fun reset() {
        rejectedUntilMs = 0L
    }
}
