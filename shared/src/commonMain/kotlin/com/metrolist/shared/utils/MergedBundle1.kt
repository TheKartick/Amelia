package com.metrolist.shared.utils

import androidx.compose.runtime.Composable
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.size.Precision
import com.metrolist.shared.BuildConfig
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.settings.SongShareLink
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

fun ImageRequest.Builder.artworkColors(url: String): ImageRequest.Builder {
    val source = artworkColorSourceUrl(url)
    // Palette sampling must not depend on which display sizes the image loader has already cached.
    return data(source)
        .size(128, 128)
        .precision(Precision.EXACT)
        .memoryCacheKey("artwork-colors:$source")
        .diskCacheKey(source)
}

class ArtworkPrefetchWindow<T>(
    private val enqueue: (String) -> T,
    private val dispose: (T) -> Unit,
) {
    private val requests = mutableMapOf<String, T>()

    fun update(urls: List<String>) {
        val wanted = urls.toSet()
        val departing = requests.keys.filterNot { it in wanted }
        departing.forEach { requests.remove(it)?.let(dispose) }
        urls.forEach { url -> requests.getOrPut(url) { enqueue(url) } }
    }

    fun clear() {
        requests.values.forEach(dispose)
        requests.clear()
    }
}

@Composable
expect fun BlockScreenshots()

fun isCrashReportingAvailable(appVersion: String = BuildConfig.APP_VERSION): Boolean = '+' !in appVersion

fun csvCell(value: String): String {
    val firstContent = value.indexOfFirst { !it.isWhitespace() }
    val dangerous =
        value.firstOrNull()?.let { it in "\t\r\n" } == true ||
            (firstContent >= 0 && value[firstContent] in "=+-@")
    val safeValue = if (dangerous) "'$value" else value
    return "\"${safeValue.replace("\"", "\"\"")}\""
}

internal expect fun localeDecimalSeparator(): Char

object LogBridge {
    var sink: (
        (level: String, tag: String, message: String, throwable: Throwable?) -> Unit
    )? = null
}

internal const val LOG_TEXT_CHUNK_CHARS = 2_048

internal fun logTextChunks(text: String): List<String> =
    buildList {
        var start = 0
        while (start < text.length) {
            var end = minOf(start + LOG_TEXT_CHUNK_CHARS, text.length)
            if (end < text.length) {
                var newline = end - 1
                while (newline >= start && text[newline] != '\n') newline--
                if (newline >= start) {
                    end = newline + 1
                } else if (text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) {
                    end--
                }
            }
            add(text.substring(start, end))
            start = end
        }
    }

expect object Logger {
    fun d(
        tag: String,
        message: String,
    )

    fun i(
        tag: String,
        message: String,
    )

    fun w(
        tag: String,
        message: String,
        throwable: Throwable? = null,
    )

    fun e(
        tag: String,
        message: String,
        throwable: Throwable? = null,
    )
}

object MetrolistClock {
    fun nowMs(): Long = Clock.System.now().toEpochMilliseconds()
}

expect fun md5Hex(input: String): String

expect fun restartApp()

expect fun getUrlHost(url: String): String?

expect fun getDeviceDisplayMaxVideoHeight(): Int

expect val isPullToRefreshSupported: Boolean

expect val isDesktop: Boolean

expect fun openUrl(url: String)

expect fun tryOpenUrl(
    url: String,
    onResult: (Boolean) -> Unit,
)

expect fun getSystemLanguage(): String

expect fun getAppArchitecture(): String

object ShareUrls {
    private const val MUSIC_DOMAIN = "https://music.youtube.com"

    /** Link for sharing a song in the format chosen in settings. song.link has no timestamps, so those stay on YouTube Music. */
    fun song(
        videoId: String,
        startSeconds: Long? = null,
    ): String =
        if (startSeconds == null && Settings.shared.songShareLink == SongShareLink.SONG_LINK.name) {
            "https://song.link/y/$videoId"
        } else {
            youtubeMusicSong(videoId, startSeconds)
        }

    fun youtubeMusicSong(
        videoId: String,
        startSeconds: Long? = null,
    ): String = "$MUSIC_DOMAIN/watch?v=$videoId" + (startSeconds?.let { "&t=${it.coerceAtLeast(0)}s" } ?: "")

    fun party(
        roomCode: String,
        usePartyParam: Boolean = true,
    ): String =
        if (usePartyParam) {
            "https://metrolist.cc/party?r=$roomCode"
        } else {
            "https://metrolist.cc/listen?code=$roomCode"
        }

    fun playlist(playlistId: String): String = "$MUSIC_DOMAIN/playlist?list=${playlistId.removePrefix("VL")}"

    fun album(albumId: String): String = "$MUSIC_DOMAIN/browse/$albumId"

    fun artist(artistId: String): String = "$MUSIC_DOMAIN/channel/$artistId"

    fun podcast(podcastId: String): String = "$MUSIC_DOMAIN/browse/$podcastId"
}

internal expect fun systemCountryCode(): String

internal fun parseTempoPitchInput(
    input: String,
    range: ClosedFloatingPointRange<Float>,
    decimalSeparator: Char = localeDecimalSeparator(),
): Float? {
    val normalized =
        buildString {
            for (character in input.trim()) {
                append(
                    when {
                        character == '.' || character == ',' || character == decimalSeparator -> '.'
                        character == '+' || character == '-' -> character
                        character.digitToIntOrNull() != null -> character.digitToInt()
                        else -> return null
                    },
                )
            }
        }
    val value = normalized.toDoubleOrNull() ?: return null
    if (!value.isFinite() || value < range.start.toDouble() || value > range.endInclusive.toDouble()) return null
    return value.toFloat()
}

internal fun stepTempoPitchValue(
    value: Float,
    delta: Float,
    range: ClosedFloatingPointRange<Float>,
): Float = ((value + delta) * 100).roundToInt().div(100f).coerceIn(range)

fun getCurrentTimeMillis(): Long = MetrolistClock.nowMs()

fun formatDuration(
    durationMs: Long,
    hideLeadingZeroUnits: Boolean = false,
): String {
    if (durationMs <= 0) return if (hideLeadingZeroUnits) "00" else "0:00"
    val totalSeconds = durationMs / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return when {
        hours > 0 -> "${hours.toString().padStart(
            if (hideLeadingZeroUnits) 2 else 1,
            '0',
        )}:${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"

        minutes > 0 -> "${minutes.toString().padStart(if (hideLeadingZeroUnits) 2 else 1, '0')}:${seconds.toString().padStart(2, '0')}"

        hideLeadingZeroUnits -> seconds.toString().padStart(2, '0')

        else -> "0:${seconds.toString().padStart(2, '0')}"
    }
}

fun formatQueueDuration(durationMs: Long?): String = durationMs?.takeIf { it > 0L }?.let(::formatDuration) ?: "--:--"

suspend fun Interceptor.Chain.withVideoArtworkFallback(result: ImageResult): ImageResult {
    if (result !is ErrorResult) return result
    val url = request.data as? String ?: return result
    val fallback = videoArtworkFallbackUrl(url) ?: return result
    return withRequest(
        request
            .newBuilder()
            .data(fallback)
            .memoryCacheKey(fallback)
            .diskCacheKey(fallback)
            .build(),
    ).proceed()
}

suspend fun <T> Flow<T>.collectLatestWhileVisible(
    visible: Flow<Boolean>,
    action: suspend (T) -> Unit,
) {
    visible.distinctUntilChanged().collectLatest { active ->
        if (active) collectLatest(action)
    }
}

expect suspend fun clearWebCookies()
