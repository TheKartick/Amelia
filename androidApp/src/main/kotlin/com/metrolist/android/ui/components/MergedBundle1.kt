package com.metrolist.android.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.metrolist.android.ui.player.CanvasCache
import com.metrolist.android.utils.launchSafely
import com.metrolist.android.utils.readPlaylistCover
import com.metrolist.shared.api.artwork.YouTubeCanvasClip
import com.metrolist.shared.auth.AuthManager
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.copied
import com.metrolist.shared.generated.resources.error_occurred
import com.metrolist.shared.playlist.storeCollectionCover
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.components.AccountPopupDialog
import com.metrolist.shared.ui.components.CollectionCoverDialog
import com.metrolist.shared.ui.theme.MdSpacing
import com.metrolist.shared.ui.tv.RequestTvFocus
import com.metrolist.shared.ui.tv.tvFocusHighlight
import com.metrolist.shared.youtube.playback.PlaybackResource
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

@Composable
fun AccountMenu(
    onClose: () -> Unit,
    onNavigateToLogin: () -> Unit,
    onNavigateToTokenLogin: () -> Unit,
    onNavigateToSwitchChannel: () -> Unit,
    onNavigateToStatistics: () -> Unit,
    onNavigateToIntegrations: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onLogout: () -> Unit,
) {
    val context = LocalContext.current
    val authManager = remember(context) { AuthManager() }
    val initialFocusRequester = remember { FocusRequester() }
    var logoutAfterClose by remember { mutableStateOf(false) }
    RequestTvFocus(initialFocusRequester)

    AccountPopupDialog(
        isSignedIn = authManager.isLoggedIn,
        accountName = authManager.accountName.takeIf { it.isNotBlank() },
        accountSubtitle =
            authManager.accountChannelHandle
                .ifBlank { authManager.accountEmail }
                .takeIf { it.isNotBlank() },
        accountImageUrl = authManager.accountThumbnail.takeIf { it.isNotBlank() },
        onDismiss = {
            onClose()
            if (logoutAfterClose) onLogout()
        },
        onSignIn = onNavigateToLogin,
        onTokenLogin = onNavigateToTokenLogin,
        onSwitchChannel = onNavigateToSwitchChannel,
        onNavigateToStatistics = onNavigateToStatistics,
        onNavigateToIntegrations = onNavigateToIntegrations,
        onNavigateToSettings = onNavigateToSettings,
        onLogout = { onSuccess ->
            logoutAfterClose = true
            onSuccess()
        },
        initialFocusRequester = initialFocusRequester,
        focusModifier = { shape -> Modifier.tvFocusHighlight(shape) },
    )
}

internal class CanvasFrameSampler(
    private val intervalMs: Long = 0L,
    private val maxSide: Int = 48,
) {
    private var lastSampleMs: Long? = null

    fun reset() {
        lastSampleMs = null
    }

    fun sampleSize(
        nowMs: Long,
        width: Int,
        height: Int,
    ): Pair<Int, Int>? {
        if (width <= 0 || height <= 0) return null
        if (lastSampleMs?.let { nowMs - it < intervalMs } == true) return null
        lastSampleMs = nowMs
        val longestSide = maxOf(width, height)
        val sampleSide = minOf(maxSide, longestSide).toLong()
        return (sampleSide * width / longestSide).toInt().coerceAtLeast(1) to
            (sampleSide * height / longestSide).toInt().coerceAtLeast(1)
    }

    fun detectLetterboxZoom(bitmap: Bitmap): Float {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h < 6) return 1f

        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return detectLetterboxZoom(pixels, w, h)
    }

    internal fun detectLetterboxZoom(
        pixels: IntArray,
        w: Int,
        h: Int,
    ): Float {
        if (w <= 0 || h < 6 || pixels.size < w * h) return 1f

        fun isRowBlack(y: Int): Boolean {
            var sumLum = 0
            val rowOffset = y * w
            val step = maxOf(1, w / 16)
            var count = 0
            for (x in 0 until w step step) {
                val color = pixels[rowOffset + x]
                val r = (color shr 16) and 0xFF
                val g = (color shr 8) and 0xFF
                val b = color and 0xFF
                sumLum += (r * 77 + g * 150 + b * 29) shr 8
                count++
            }
            return if (count > 0) (sumLum / count) < 24 else true
        }

        if (isRowBlack(h / 2)) return 1f

        var top = 0
        while (top < h / 3 && isRowBlack(top)) {
            top++
        }

        var bottom = h - 1
        while (bottom > (h * 2) / 3 && isRowBlack(bottom)) {
            bottom--
        }

        val minBlackRows = maxOf(1, h / 16)
        if (top >= minBlackRows && (h - 1 - bottom) >= minBlackRows) {
            val activeHeight = bottom - top + 1
            if (activeHeight in (h / 2) until h) {
                return (h.toFloat() / activeHeight.toFloat()).coerceIn(1.0f, 1.6f)
            }
        }
        return 1f
    }
}

internal class CanvasPlaybackRecovery(
    private val initialSource: CanvasPlaybackSource,
    private var fallback: CanvasPlaybackSource?,
    private var preparingClips: Boolean,
    private val prepareSource: (CanvasPlaybackSource) -> Boolean,
    private val stopPlayback: () -> Unit,
    private val onError: () -> Unit,
) {
    var failed = false
        private set

    private var waitingForClips = false

    val isPlaybackActive: Boolean
        get() = !failed && !waitingForClips

    fun start() = play(initialSource)

    fun onPlaybackError() {
        if (failed || waitingForClips) return
        stopPlayback()
        val recovery = fallback
        fallback = null
        when {
            recovery != null -> play(recovery)
            preparingClips -> waitingForClips = true
            else -> fail()
        }
    }

    fun onPreparationFinished(prepared: CanvasPlaybackSource?) {
        if (failed || !preparingClips) return
        preparingClips = false
        if (prepared != null) {
            fallback = initialSource.takeUnless { waitingForClips }
            waitingForClips = false
            play(prepared)
        } else if (waitingForClips) {
            fail()
        }
    }

    private fun play(source: CanvasPlaybackSource) {
        if (!prepareSource(source)) onPlaybackError()
    }

    private fun fail() {
        failed = true
        onError()
    }
}

internal data class CanvasPlaybackSource(
    val url: String,
    val cacheKey: String?,
    val clips: List<YouTubeCanvasClip>,
)

internal fun isPreparedCanvasUrl(url: String) = url.startsWith("file:")

internal fun canvasPlaybackSources(
    url: String,
    resource: PlaybackResource?,
    cacheKey: String?,
    clips: List<YouTubeCanvasClip>,
    cachedAvailable: Boolean,
    preparingClips: Boolean = false,
): Pair<CanvasPlaybackSource, CanvasPlaybackSource?> {
    // Keep SABR canvas at t=0; mid-video seeks under pending attestation return no media.
    val liveClips = if (resource?.hasSabrVideo == true) emptyList() else clips
    if (!CanvasCache.isCachedUrl(url) && !isPreparedCanvasUrl(url)) {
        return CanvasPlaybackSource(url, cacheKey.takeUnless { preparingClips }, liveClips) to null
    }
    val originalUrl =
        resource
            ?.let {
                if (it.hasSabrVideo) "metrolist://sabr-video/${it.videoId}" else it.videoUrl
            }?.takeUnless { CanvasCache.isCachedUrl(it) || it.isBlank() }
    // Prepared clips use a separate timeline and cache key from full-video streams.
    val recovery = originalUrl?.let { CanvasPlaybackSource(it, null, liveClips) }
    if (CanvasCache.isCachedUrl(url) && !cachedAvailable && recovery != null) return recovery to null
    return CanvasPlaybackSource(url, cacheKey.takeUnless { isPreparedCanvasUrl(url) }, emptyList()) to recovery
}

@Composable
fun CollectionCoverEditor(
    type: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember(type) { mutableStateOf(false) }
    var failed by remember(type) { mutableStateOf(false) }
    val directory = remember { File(context.filesDir, "playlist_covers") }

    suspend fun save(read: (() -> ByteArray)?) {
        busy = true
        failed = false
        try {
            storeCollectionCover(type, directory, read)
            onDismiss()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            failed = true
        } finally {
            busy = false
        }
    }

    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) {
                scope.launch { save { requireNotNull(context.contentResolver.openInputStream(uri)).use(::readPlaylistCover) } }
            }
        }
    CollectionCoverDialog(
        hasCover = Settings.shared.collectionCovers[type] != null,
        busy = busy,
        failed = failed,
        onChoose = { picker.launchSafely(context, "image/*") },
        onRemove = { scope.launch { save(null) } },
        onDismiss = onDismiss,
    )
}

@Composable
fun ErrorBox(error: String) {
    val copiedText = stringResource(Res.string.copied)

    val context = LocalContext.current
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    Column {
        Text(stringResource(Res.string.error_occurred))

        Spacer(Modifier.height(MdSpacing.xs))

        SelectionContainer(
            Modifier
                .background(
                    MaterialTheme.colorScheme.surfaceContainer,
                    MaterialTheme.shapes.extraSmall,
                ).padding(MdSpacing.sm)
                .horizontalScroll(rememberScrollState())
                .clickable(
                    onClick = {
                        cm.setPrimaryClip(ClipData.newPlainText("text", error))
                        Toast.makeText(context, copiedText, Toast.LENGTH_SHORT).show()
                    },
                ),
        ) {
            Text(
                text = error,
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(end = MdSpacing.xl),
            )
        }
    }
}

internal data class MiniPlayerInsets(
    val bottomOffset: Dp,
    val contentBottomInset: Dp,
)

internal fun calculateNavigationContentInset(
    availableHeight: Dp,
    navigationContentHeight: Dp,
): Dp = (availableHeight - navigationContentHeight).coerceAtLeast(0.dp)

internal fun calculateMiniPlayerInsets(
    systemBottomInset: Dp,
    navigationBottomInset: Dp,
    navigationConsumesSpace: Boolean,
    playerHeight: Dp,
    playerBottomSpacing: Dp,
): MiniPlayerInsets {
    val bottomOffset = maxOf(systemBottomInset, navigationBottomInset) + playerBottomSpacing
    val consumedInset = if (navigationConsumesSpace) navigationBottomInset else 0.dp
    return MiniPlayerInsets(
        bottomOffset = bottomOffset,
        contentBottomInset = (playerHeight + bottomOffset - consumedInset).coerceAtLeast(0.dp),
    )
}
