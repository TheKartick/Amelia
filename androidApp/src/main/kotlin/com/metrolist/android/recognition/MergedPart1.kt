package com.metrolist.android.recognition

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.metrolist.android.MainActivity
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.recognition_failed
import com.metrolist.shared.generated.resources.recognition_microphone_permission_not_granted
import com.metrolist.shared.generated.resources.recognition_network_error
import com.metrolist.shared.generated.resources.recognition_no_match_try_clearer_section
import com.metrolist.shared.recognition.NoRecognitionMatchException
import com.metrolist.shared.recognition.RecognitionAudio
import com.metrolist.shared.recognition.RecognitionResult
import com.metrolist.shared.recognition.RecognitionStatus
import com.metrolist.shared.recognition.RecognitionUserException
import com.metrolist.shared.recognition.ShazamRecognitionClient
import com.metrolist.shared.recognition.ShazamSignatureGenerator
import com.metrolist.shared.recognition.historyTrackId
import com.metrolist.shared.recognition.resolveYoutubeVideoId
import com.metrolist.shared.recognition.toRecognitionHistory
import com.metrolist.shared.state.SongLikeState
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.getString
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import timber.log.Timber

object MusicRecognitionService : KoinComponent {
    private const val LOG_TAG = "MusicRecognition"
    private const val INPUT_SAMPLE_RATE = 44_100
    private const val FINGERPRINT_SAMPLE_RATE = RecognitionAudio.FINGERPRINT_SAMPLE_RATE
    private const val RECORDING_DURATION_MS = RecognitionAudio.RECORDING_DURATION_MS
    private val _status = MutableStateFlow<RecognitionStatus>(RecognitionStatus.Ready)
    val status: StateFlow<RecognitionStatus> = _status.asStateFlow()
    private val _audioLevel = MutableStateFlow(0f)

    /** Microphone level normalized to 0..1. */
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()
    private val database: MusicDatabase by inject()
    private val mutex = Mutex()
    private val applicationScope: CoroutineScope by inject()

    @Volatile
    private var activeSession = Any()

    @Volatile
    private var cancelRequested = false

    fun hasRecordPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun reset() {
        cancelRequested = true
        activeSession = Any()
        _status.value = RecognitionStatus.Ready
    }

    @SuppressLint("MissingPermission")
    suspend fun recognize(context: Context): RecognitionStatus =
        withContext(Dispatchers.IO) {
            if (!hasRecordPermission(context)) {
                return@withContext RecognitionStatus
                    .Error(getString(Res.string.recognition_microphone_permission_not_granted))
                    .also { _status.value = it }
            }
            if (!mutex.tryLock()) {
                val current = _status.value
                if (current is RecognitionStatus.Listening || current is RecognitionStatus.Processing) {
                    return@withContext current
                }
                mutex.lock()
            }
            try {
                cancelRequested = false
                val session = Any()
                activeSession = session
                _status.value = RecognitionStatus.Listening
                val audio = recordAudio()
                if (cancelRequested) {
                    return@withContext RecognitionStatus.Ready.also { _status.value = it }
                }
                _status.value = RecognitionStatus.Processing
                val resampled = RecognitionAudio.resample16BitMono(audio, INPUT_SAMPLE_RATE, FINGERPRINT_SAMPLE_RATE)
                val signature = ShazamSignatureGenerator.fromI16(resampled)
                val sampleDurationMs = (resampled.size / 2) * 1000L / FINGERPRINT_SAMPLE_RATE
                val result = ShazamRecognitionClient.recognize(signature, sampleDurationMs).getOrThrow()
                if (cancelRequested) {
                    return@withContext RecognitionStatus.Ready.also { _status.value = it }
                }
                currentCoroutineContext().ensureActive()
                completeRecognition(
                    result = result,
                    save = { database.dao().insert(result.toRecognitionHistory()) },
                    resolve = { if (session === activeSession) resolveYoutubeVideoId(result) else null },
                    updateVideoId = { videoId ->
                        val trackId = result.historyTrackId
                        database.dao().updateRecognitionHistoryVideoId(trackId, videoId)
                        database.dao().updateRecognitionHistoryLikedByTrack(trackId, SongLikeState.isLiked(videoId))
                    },
                    publish = { updated ->
                        if (session === activeSession && !cancelRequested) _status.value = updated
                    },
                    enrichmentScope = applicationScope,
                )
            } catch (e: CancellationException) {
                _status.value = RecognitionStatus.Ready
                throw e
            } catch (e: Exception) {
                if (cancelRequested) {
                    RecognitionStatus.Ready
                } else if (e is NoRecognitionMatchException) {
                    RecognitionStatus.NoMatch(getString(Res.string.recognition_no_match_try_clearer_section))
                } else {
                    Timber.tag(LOG_TAG).e(e, "Music recognition failed")
                    RecognitionStatus.Error(userFacingMessage(e))
                }.also { _status.value = it }
            } finally {
                mutex.unlock()
            }
        }

    private suspend fun userFacingMessage(error: Exception): String =
        when (error) {
            is RecognitionUserException -> error.message?.takeIf { it.isNotBlank() } ?: getString(Res.string.recognition_failed)
            is IOException -> getString(Res.string.recognition_network_error)
            else -> getString(Res.string.recognition_failed)
        }

    @SuppressLint("MissingPermission")
    private suspend fun recordAudio(): ByteArray =
        withContext(Dispatchers.IO) {
            val minBuffer = AudioRecord.getMinBufferSize(INPUT_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val bufferSize = minBuffer.coerceAtLeast(INPUT_SAMPLE_RATE / 2)
            val recorder =
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    INPUT_SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize,
                )
            val output = ByteArrayOutputStream(INPUT_SAMPLE_RATE * 2 * 12)
            val buffer = ByteArray(bufferSize)
            val started = SystemClock.elapsedRealtime()
            try {
                recorder.startRecording()
                while (SystemClock.elapsedRealtime() - started < RECORDING_DURATION_MS && coroutineContext.isActive && !cancelRequested) {
                    val read = recorder.read(buffer, 0, buffer.size)
                    check(read > 0) { "AudioRecord.read returned $read" }
                    output.write(buffer, 0, read)
                    _audioLevel.value = computeAudioLevel(buffer, read)
                }
            } finally {
                _audioLevel.value = 0f
                runCatching { recorder.stop() }
                recorder.release()
            }
            output.toByteArray()
        }

    private fun computeAudioLevel(
        buffer: ByteArray,
        read: Int,
    ): Float {
        val sampleCount = read / 2
        if (sampleCount == 0) return 0f
        val samples = ByteBuffer.wrap(buffer, 0, read).order(ByteOrder.LITTLE_ENDIAN)
        var sumSquares = 0.0
        repeat(sampleCount) {
            val sample = samples.short.toDouble()
            sumSquares += sample * sample
        }
        val rms = sqrt(sumSquares / sampleCount) / 32768.0
        return (sqrt(rms) * 1.6).coerceIn(0.0, 1.0).toFloat()
    }
}

internal suspend fun completeRecognition(
    result: RecognitionResult,
    save: suspend () -> Unit,
    resolve: suspend () -> String?,
    updateVideoId: suspend (String) -> Unit,
    publish: (RecognitionStatus.Success) -> Unit,
    enrichmentScope: CoroutineScope,
): RecognitionStatus.Success {
    var success = RecognitionStatus.Success(result)
    try {
        save()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Timber.e(error, "Failed to save recognized song")
        success = success.copy(historySaved = false)
    }
    publish(success)
    if (result.youtubeVideoId == null) {
        enrichmentScope.launch {
            try {
                val videoId = resolve() ?: return@launch
                val enriched = success.copy(result = result.copy(youtubeVideoId = videoId))
                publish(enriched)
                if (success.historySaved) updateVideoId(videoId)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Timber.w(error, "Failed to resolve recognized song playback")
            }
        }
    }
    return success
}

@SuppressLint("CustomSplashScreen")
class RecognitionLaunchActivity : Activity() {
    override fun onResume() {
        super.onResume()
        // Microphone foreground services must start while the activity is visible.
        if (MusicRecognitionService.hasRecordPermission(this)) {
            RecognitionWidgetService.start(
                this,
                if (intent.action == RecognitionWidgetService.ACTION_TOGGLE) {
                    RecognitionWidgetService.ACTION_TOGGLE
                } else {
                    RecognitionWidgetService.ACTION_START
                },
            )
        } else {
            MusicRecognitionService.reset()
        }
        startActivity(
            Intent(this, MainActivity::class.java)
                .setAction(MainActivity.ACTION_RECOGNITION)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }
}

internal class RecognitionSessionController(
    private val scope: CoroutineScope,
    private val recognize: suspend () -> Unit,
    private val finish: () -> Unit,
) {
    private var recognition: Job? = null
    private var stopping: Job? = null
    private var pendingStart = false

    fun start() {
        if (stopping?.isActive == true) {
            pendingStart = true
        } else if (recognition?.isActive != true) {
            recognition =
                scope.launch {
                    recognize()
                    finish()
                }
        }
    }

    fun toggle() {
        if (recognition?.isActive == true || stopping?.isActive == true) stop() else start()
    }

    fun stop() {
        pendingStart = false
        if (stopping?.isActive == true) return
        val running = recognition
        stopping =
            scope.launch {
                running?.cancelAndJoin()
                recognition = null
                stopping = null
                if (pendingStart) {
                    pendingStart = false
                    start()
                } else {
                    finish()
                }
            }
    }
}
