package com.metrolist.shared.ui.utils

import android.content.ClipData
import android.graphics.Bitmap
import android.os.Build
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.unit.Dp
import coil3.Image
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import com.metrolist.shared.crash.FileCrashStore
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.diagnostics_android
import com.metrolist.shared.youtube.playback.AndroidContextProvider
import java.io.File
import org.jetbrains.compose.resources.getString

internal actual suspend fun diagnosticDeviceInfo(): DiagnosticDeviceInfo =
    DiagnosticDeviceInfo(
        platform = getString(Res.string.diagnostics_android),
        version = "${Build.VERSION.RELEASE} (${Build.ID})",
        device = Build.MODEL,
        crashes =
            runCatching {
                FileCrashStore(File(AndroidContextProvider.applicationContext.filesDir, "crashes")).count()
            }.getOrNull(),
    )

actual fun Modifier.artworkBlur(
    radius: Dp,
    backgroundColor: Color,
): Modifier = blur(radius)

@OptIn(ExperimentalComposeUiApi::class)
internal actual fun textClipEntry(text: String): ClipEntry = ClipEntry(ClipData.newPlainText(null, text))

internal actual fun ImageRequest.Builder.configurePreparedArtwork(): ImageRequest.Builder = allowHardware(false)

actual fun Image.toImageBitmap(): ImageBitmap {
    val bitmap = toBitmap()
    // Software canvases used by image export cannot draw hardware-backed bitmaps.
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && bitmap.config == Bitmap.Config.HARDWARE) {
        checkNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, false)).asImageBitmap()
    } else {
        bitmap.asImageBitmap()
    }
}

internal actual fun ImageBitmap.markPixelsImmutable() = Unit

internal actual fun pixelsToImageBitmap(
    pixels: IntArray,
    width: Int,
    height: Int,
): ImageBitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).asImageBitmap()
