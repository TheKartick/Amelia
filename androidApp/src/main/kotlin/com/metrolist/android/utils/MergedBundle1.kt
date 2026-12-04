package com.metrolist.android.utils

import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.metrolist.shared.crash.redactCrashReport
import com.metrolist.shared.network.sharedOkHttpClient
import com.metrolist.shared.viewmodels.ArtistPhoto
import com.metrolist.shared.viewmodels.downloadArtistPhoto
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import timber.log.Timber

suspend fun shareImage(
    context: Context,
    image: ImageBitmap,
    chooserTitle: String,
): Boolean {
    val uri =
        withContext(Dispatchers.IO) {
            val directory = File(context.cacheDir, "images").apply { mkdirs() }
            val file = File.createTempFile("image_", ".png", directory)
            try {
                file.outputStream().use { check(image.asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it)) }
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            } catch (e: Exception) {
                file.delete()
                throw e
            }
        }
    val intent =
        Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(context.contentResolver, chooserTitle, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    context.startActivity(Intent.createChooser(intent, chooserTitle).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    return true
}

object ArtistPhotoSaver {
    private const val RELATIVE_DIR = "Metrolist"

    val needsStoragePermission: Boolean get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q

    suspend fun save(
        context: Context,
        photo: ArtistPhoto,
        artistName: String,
    ) = withContext(Dispatchers.IO) {
        val download = downloadArtistPhoto(photo, artistName)
        val staged = File.createTempFile("artist-photo", ".${download.extension}", context.cacheDir)
        try {
            staged.writeBytes(download.bytes)
            if (download.mimeType == "image/jpeg") fillMissingExif(staged, artistName)
            publish(context, staged, "${download.baseName}.${download.extension}", download.mimeType)
        } finally {
            staged.delete()
        }
    }

    private fun fillMissingExif(
        file: File,
        artistName: String,
    ) {
        val exif = ExifInterface(file.absolutePath)
        if (exif.getAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION).isNullOrBlank()) {
            exif.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, artistName)
        }
        exif.saveAttributes()
    }

    private fun publish(
        context: Context,
        source: File,
        fileName: String,
        mimeType: String,
    ) {
        if (needsStoragePermission) {
            @Suppress("DEPRECATION")
            val directory = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), RELATIVE_DIR)
            directory.mkdirs()
            val target = File(directory, fileName)
            source.copyTo(target, overwrite = true)
            MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(mimeType), null)
            return
        }
        val values =
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, mimeType)
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$RELATIVE_DIR")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Could not create photo file")
        try {
            resolver.openOutputStream(uri, "w")?.use { output -> source.inputStream().use { it.copyTo(output) } }
                ?: error("Could not open photo file")
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }
}

fun artworkUiVisible(context: Context): Flow<Boolean> {
    val application = context.applicationContext
    val interactive =
        callbackFlow {
            val powerManager = requireNotNull(application.getSystemService(PowerManager::class.java))
            val receiver =
                object : BroadcastReceiver() {
                    override fun onReceive(
                        context: Context,
                        intent: Intent,
                    ) {
                        trySend(powerManager.isInteractive)
                    }
                }
            val filter =
                IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                }
            ContextCompat.registerReceiver(application, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            trySend(powerManager.isInteractive)
            awaitClose { application.unregisterReceiver(receiver) }
        }
    return combine(ProcessLifecycleOwner.get().lifecycle.currentStateFlow, interactive) { state, screenOn ->
        state.isAtLeast(Lifecycle.State.STARTED) && screenOn
    }.distinctUntilChanged()
}

internal fun BroadcastReceiver.launchAsync(block: suspend CoroutineScope.() -> Unit): Job {
    val pendingResult = goAsync()
    return CoroutineScope(Dispatchers.Main).launchAsyncBroadcast(finish = { pendingResult?.finish() }, block = block)
}

internal fun CoroutineScope.launchAsyncBroadcast(
    finish: () -> Unit,
    block: suspend CoroutineScope.() -> Unit,
): Job {
    val finished = AtomicBoolean()

    fun finishOnce() {
        if (!finished.compareAndSet(false, true)) return
        try {
            finish()
        } catch (error: IllegalStateException) {
            if (error.message != "Broadcast already finished") throw error
            // Android may have finished the broadcast before the async work completes.
            Timber.w(error, "Async broadcast was already finished")
        }
    }
    return try {
        launch {
            try {
                withTimeout(8_000L, block)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Timber.e(error, "Async broadcast failed")
            }
        }.also { job -> job.invokeOnCompletion { finishOnce() } }
    } catch (error: Throwable) {
        finishOnce()
        throw error
    }
}

internal fun InputStream.readBoundedText(maxBytes: Int): String? = readBoundedBytes(maxBytes)?.toString(Charsets.UTF_8)

internal fun InputStream.readBoundedBytes(maxBytes: Int): ByteArray? {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer, 0, minOf(buffer.size, maxBytes - output.size() + 1))
        if (count < 0) return output.toByteArray()
        if (output.size() + count > maxBytes) return null
        output.write(buffer, 0, count)
    }
}

internal fun Context.copyToClipboard(
    label: String,
    text: String,
    copiedMessage: String? = null,
) {
    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    copiedMessage?.let { Toast.makeText(this, it, Toast.LENGTH_SHORT).show() }
}

internal data class CrashPaste(
    val id: String,
    val url: String,
)

internal fun redactCrashLog(value: String): String = redactCrashReport(value)

internal class CrashLogUploader(
    private val client: OkHttpClient = sharedOkHttpClient,
    private val baseUrl: HttpUrl = PASTE_BASE_URL.toHttpUrl(),
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun upload(crashLog: String): CrashPaste =
        withContext(Dispatchers.IO) {
            val request =
                Request
                    .Builder()
                    .url(baseUrl.newBuilder().addPathSegments("api/v2/pastes").build())
                    .post(
                        json
                            .encodeToString(CreatePasteRequest(redactCrashLog(crashLog)))
                            .toRequestBody(JSON_MEDIA_TYPE),
                    ).build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("Crash log upload failed with HTTP ${response.code}")
                }

                val id =
                    runCatching {
                        json.decodeFromString<CreatePasteResponse>(response.body.string()).id
                    }.getOrElse { cause ->
                        throw IOException("Crash log upload returned an invalid response", cause)
                    }.takeIf(String::isNotBlank)
                        ?: throw IOException("Crash log upload returned an empty paste ID")

                CrashPaste(
                    id = id,
                    url =
                        baseUrl
                            .newBuilder()
                            .addPathSegment(id)
                            .build()
                            .toString(),
                )
            }
        }

    @Serializable
    private data class CreatePasteRequest(
        val content: String,
    )

    @Serializable
    private data class CreatePasteResponse(
        val id: String,
    )

    private companion object {
        const val PASTE_BASE_URL = "https://paste.crdroid.net/"
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
