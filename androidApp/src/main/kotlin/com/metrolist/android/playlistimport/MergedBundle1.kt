package com.metrolist.android.playlistimport

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.DialogProperties
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.metrolist.android.MainActivity
import com.metrolist.android.R
import com.metrolist.shared.amazonmusicimport.AmazonMusicImportManager
import com.metrolist.shared.amazonmusicimport.AmazonMusicMarketplacePicker
import com.metrolist.shared.deezerimport.DeezerImportManager
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.amazon_music_login_failed
import com.metrolist.shared.generated.resources.apple_music_login_failed
import com.metrolist.shared.generated.resources.apple_music_sign_in
import com.metrolist.shared.generated.resources.deezer_login_failed
import com.metrolist.shared.generated.resources.import_connect_amazon_music_account
import com.metrolist.shared.generated.resources.import_connect_deezer_account
import com.metrolist.shared.generated.resources.import_connect_tidal_account
import com.metrolist.shared.generated.resources.tidal_login_failed
import com.metrolist.shared.playlistimport.AppleMusicPlaylistImporter
import com.metrolist.shared.playlistimport.CsvColumnMapping
import com.metrolist.shared.playlistimport.ImportErrorKey
import com.metrolist.shared.playlistimport.ImportException
import com.metrolist.shared.playlistimport.ImportProgressState
import com.metrolist.shared.playlistimport.ImportSourceType
import com.metrolist.shared.playlistimport.ImportedPlaylistData
import com.metrolist.shared.playlistimport.PlaylistImportManager
import com.metrolist.shared.playlistimport.PlaylistImportStatusManager
import com.metrolist.shared.playlistimport.UnifiedPlaylistImporter
import com.metrolist.shared.playlistimport.UniversalPlaylistParser
import com.metrolist.shared.playlistimport.readPlaylistText
import com.metrolist.shared.spotifyimport.SpotifyImportManager
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.tidalimport.TidalImportManager
import com.metrolist.shared.ui.components.Dialog
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import timber.log.Timber

@Composable
@Suppress("FunctionName")
fun AmazonMusicLoginScreen(
    isAuthenticating: Boolean,
    authenticationError: String?,
    onClearAuthenticationError: () -> Unit,
    onSessionToken: (String, String) -> Unit,
    onNavigateBack: () -> Unit,
) {
    var marketplace by remember { mutableStateOf<String?>(null) }
    val host = marketplace
    if (host == null) {
        AmazonMusicMarketplacePicker(onSelect = { marketplace = it }, onDismiss = onNavigateBack)
        return
    }
    ProviderLoginShell(
        titleRes = Res.string.import_connect_amazon_music_account,
        loginErrorRes = Res.string.amazon_music_login_failed,
        cookieUrl = "https://$host",
        loginUrl = "https://$host",
        logTag = "AmazonMusicImport",
        credentialLogMessage = "Amazon Music WebView session cookie",
        extractCredentials = { AmazonMusicImportManager.extractSessionCookie(it) },
        credentialKey = { it },
        isAuthenticating = isAuthenticating,
        authenticationError = authenticationError,
        onClearAuthenticationError = onClearAuthenticationError,
        onCredentials = { onSessionToken(it, host) },
        onNavigateBack = onNavigateBack,
    )
}

object AndroidPlaylistImportNotifier {
    const val CHANNEL_ID = "playlist_import_progress"
    const val RESULT_CHANNEL_ID = "playlist_import"
    const val PROGRESS_NOTIFICATION_ID = 4101
    private const val RESULT_NOTIFICATION_ID = 4102

    private var lastProgressNotificationTime = 0L
    private const val NOTIFICATION_THROTTLE_MS = 300L

    fun ensureChannel(context: Context) {
        val nm = NotificationManagerCompat.from(context)
        nm.createNotificationChannel(
            NotificationChannelCompat
                .Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(context.getString(R.string.import_notification_progress_channel_name))
                .setDescription(context.getString(R.string.import_notification_channel_desc))
                .build(),
        )
        nm.createNotificationChannel(
            NotificationChannelCompat
                .Builder(RESULT_CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName(context.getString(R.string.import_notification_channel_name))
                .setDescription(context.getString(R.string.import_notification_channel_desc))
                .build(),
        )
    }

    fun showProgress(
        context: Context,
        requestId: String,
        playlistTitle: String,
        statusText: String,
        current: Int,
        total: Int?,
    ) {
        val now = System.currentTimeMillis()
        if (now - lastProgressNotificationTime < NOTIFICATION_THROTTLE_MS && current < (total ?: 0)) return
        lastProgressNotificationTime = now
        context.getSystemService(NotificationManager::class.java)?.notify(
            PROGRESS_NOTIFICATION_ID,
            progressNotification(context, requestId, playlistTitle, statusText, current, total),
        )
    }

    fun progressNotification(
        context: Context,
        requestId: String,
        playlistTitle: String,
        statusText: String,
        current: Int,
        total: Int?,
    ): Notification {
        ensureChannel(context)
        val pendingIntent =
            PendingIntent.getActivity(
                context,
                PROGRESS_NOTIFICATION_ID,
                Intent(context, MainActivity::class.java).setAction(MainActivity.ACTION_PLAYLIST_IMPORT),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val cancelIntent =
            Intent(context, AndroidPlaylistImportService::class.java).apply {
                action = AndroidPlaylistImportTransfer.ACTION_CANCEL
                putExtra(AndroidPlaylistImportTransfer.EXTRA_REQUEST_ID, requestId)
            }
        val cancelPendingIntent =
            PendingIntent.getService(
                context,
                requestId.hashCode(),
                cancelIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.import_notification_in_progress, playlistTitle))
                .setContentText(statusText)
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .addAction(0, context.getString(R.string.import_cancel), cancelPendingIntent)
        if (total != null && total > 0) builder.setProgress(total, current, false) else builder.setProgress(0, 0, true)
        return builder.build()
    }

    fun showSuccess(
        context: Context,
        playlistTitle: String,
        importedCount: Int,
        unimportedTracks: List<PlaylistImportManager.CsvTrack>,
    ) {
        ensureChannel(context)
        context.getSystemService(NotificationManager::class.java)?.cancel(PROGRESS_NOTIFICATION_ID)

        val text =
            if (unimportedTracks.isEmpty()) {
                context.getString(R.string.import_notification_success, importedCount, playlistTitle)
            } else {
                context.getString(R.string.import_notification_partial, importedCount, playlistTitle, unimportedTracks.size)
            }

        val builder =
            NotificationCompat
                .Builder(context, RESULT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.import_status_completed))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(resultPendingIntent(context, text))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)

        context.getSystemService(NotificationManager::class.java)?.notify(RESULT_NOTIFICATION_ID, builder.build())
    }

    fun showFailure(
        context: Context,
        playlistTitle: String,
        errorMessage: String,
    ) {
        ensureChannel(context)
        context.getSystemService(NotificationManager::class.java)?.cancel(PROGRESS_NOTIFICATION_ID)

        val text = context.getString(R.string.import_notification_failed, playlistTitle, errorMessage)

        val builder =
            NotificationCompat
                .Builder(context, RESULT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.import_status_failed))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(resultPendingIntent(context, text))
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)

        context.getSystemService(NotificationManager::class.java)?.notify(RESULT_NOTIFICATION_ID, builder.build())
    }

    fun showCancelled(
        context: Context,
        cancelled: ImportProgressState.Cancelled,
    ) {
        ensureChannel(context)
        cancelProgress(context)
        val message = context.getString(R.string.import_cancelled_partial, cancelled.saved, cancelled.destinationName)
        val notification =
            NotificationCompat
                .Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(cancelled.destinationName)
                .setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                .setContentIntent(resultPendingIntent(context, message))
                .setAutoCancel(true)
                .build()
        context.getSystemService(NotificationManager::class.java)?.notify(RESULT_NOTIFICATION_ID, notification)
    }

    private fun resultPendingIntent(
        context: Context,
        message: String,
    ): PendingIntent =
        PendingIntent.getActivity(
            context,
            RESULT_NOTIFICATION_ID,
            Intent(context, MainActivity::class.java)
                .setAction(MainActivity.ACTION_PLAYLIST_IMPORT)
                .putExtra(MainActivity.EXTRA_IMPORT_RESULT_MESSAGE, message),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    fun cancelProgress(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(PROGRESS_NOTIFICATION_ID)
    }
}

internal enum class PlaylistImportPreparationType {
    IMPORT_DATA,
    ACCOUNT_PLAYLISTS,
    SPOTIFY_PLAYLISTS,
    SPOTIFY_TRACKS,
    APPLE_PLAYLISTS,
    APPLE_TRACKS,
}

internal data class PlaylistImportPreparationResult(
    val requestId: String,
    val type: PlaylistImportPreparationType,
    val result: Result<Any?>,
    val previous: PlaylistImportPreparationResult? = null,
    val csvMapping: CsvColumnMapping? = null,
) {
    fun close() {
        try {
            (result.getOrNull() as? AutoCloseable)?.close()
        } finally {
            previous?.close()
        }
    }
}

internal class PlaylistImportPreparationStore {
    private val _result = MutableStateFlow<PlaylistImportPreparationResult?>(null)
    val result: StateFlow<PlaylistImportPreparationResult?> = _result.asStateFlow()

    @Synchronized
    fun publish(result: PlaylistImportPreparationResult) {
        check(_result.value == null) { "A playlist import result is already waiting" }
        _result.value = result
    }

    fun current(requestId: String): PlaylistImportPreparationResult? = _result.value?.takeIf { it.requestId == requestId }

    @Synchronized
    fun clear(requestId: String? = null) {
        if (requestId == null || _result.value?.requestId == requestId) take()?.close()
    }

    @Synchronized
    fun take(): PlaylistImportPreparationResult? = _result.value.also { _result.value = null }

    @Synchronized
    fun restorePrevious(): Boolean {
        val previous = _result.value?.previous ?: return false
        _result.value = previous
        return true
    }

    @Synchronized
    fun replaceImportData(
        data: ImportedPlaylistData,
        csvMapping: CsvColumnMapping? = null,
    ) {
        val current = checkNotNull(_result.value) { "No playlist import result is waiting" }
        _result.value =
            current.copy(
                type = PlaylistImportPreparationType.IMPORT_DATA,
                result = Result.success(data),
                previous = if (csvMapping == null) current else current.copy(csvMapping = csvMapping),
                csvMapping = null,
            )
    }

    fun hasResult(): Boolean = _result.value != null
}

object AndroidPlaylistImportTransfer {
    private val requestCounter = AtomicLong()
    private val preparationStore = PlaylistImportPreparationStore()
    private var pending: PendingRequest? = null
    private var runningId: String? = null

    internal val preparationResult: StateFlow<PlaylistImportPreparationResult?> = preparationStore.result

    suspend fun <T> runForeground(
        context: Context,
        playlistTitle: String,
        source: String,
        completed: ((T) -> ImportProgressState.Completed)? = null,
        block: suspend ((ImportProgressState) -> Unit) -> T,
    ): Result<T> {
        val request =
            createRequest(
                context = context,
                playlistTitle = playlistTitle,
                source = source,
                preparationType = null,
                completed = completed,
                block = block,
            ).getOrElse { return Result.failure(it) }
        startService(context, request)
        @Suppress("UNCHECKED_CAST")
        return request.result.await().map { it as T }
    }

    internal fun <T> prepareForeground(
        context: Context,
        playlistTitle: String,
        source: String,
        type: PlaylistImportPreparationType,
        replaceRetainedResult: Boolean = false,
        block: suspend ((ImportProgressState) -> Unit) -> T,
    ): Result<String> {
        val request =
            createRequest(
                context,
                playlistTitle,
                source,
                type,
                completed = null,
                replaceRetainedResult = replaceRetainedResult,
                block = block,
            ).getOrElse { return Result.failure(it) }
        return startService(context, request).map { request.requestId }
    }

    suspend fun start(
        context: Context,
        manager: PlaylistImportManager,
        data: ImportedPlaylistData,
        title: String,
        destination: PlaylistImportManager.Destination,
    ): Result<ImportProgressState.Completed> =
        runForeground(
            context = context,
            playlistTitle = title,
            source = data.source,
            completed = { it },
        ) { update ->
            UnifiedPlaylistImporter
                .executeImport(
                    manager = manager,
                    title = title,
                    tracks = data.tracks,
                    destination = destination,
                    onStateUpdate = update,
                    provider = data.provider,
                    sourceYouTubePlaylistId = data.sourceYouTubePlaylistId,
                    coverUrl = data.coverUrl,
                ).getOrThrow()
        }

    internal suspend fun startBatch(
        context: Context,
        manager: PlaylistImportManager,
        playlists: List<ImportedPlaylistData>,
    ): Result<ImportProgressState.Completed> {
        val title = context.resources.getQuantityString(R.plurals.import_playlists, playlists.size)
        return runForeground(context, title, playlists.first().source, completed = { it }) { update ->
            val destination =
                if (GlobalYouTubeRepository.instance.canManagePlaylists()) {
                    PlaylistImportManager.Destination.NewSynced
                } else {
                    PlaylistImportManager.Destination.NewLocal
                }
            val result =
                executePlaylistBatch(playlists, title, update) { data, onStateUpdate ->
                    UnifiedPlaylistImporter.executeImport(
                        manager = manager,
                        title = data.title,
                        tracks = data.tracks,
                        destination = destination,
                        provider = data.provider,
                        coverUrl = data.coverUrl,
                        onStateUpdate = onStateUpdate,
                    )
                }
            if (result.failures.isNotEmpty()) {
                val summary =
                    context.getString(
                        R.string.spotify_import_imported_partial,
                        result.completed.size,
                        playlists.size,
                        result.importedTracks,
                        result.failures.size,
                    )
                throw IllegalStateException(
                    summary + "\n\n" +
                        result.failures.joinToString("\n") { (name, error) ->
                            "$name: ${error.message ?: context.getString(R.string.import_error_generic)}"
                        },
                )
            }
            ImportProgressState.Completed(
                playlistTitle = title,
                totalSourceTracks = playlists.sumOf { it.tracks.size },
                resolvedTracks = result.completed.sumOf { it.resolvedTracks },
                importedTracks = result.importedTracks,
                destinationName = title,
                unresolvedTracks = result.completed.flatMap { it.unresolvedTracks },
            )
        }
    }

    private fun <T> createRequest(
        context: Context,
        playlistTitle: String,
        source: String,
        preparationType: PlaylistImportPreparationType?,
        completed: ((T) -> ImportProgressState.Completed)?,
        replaceRetainedResult: Boolean = false,
        block: suspend ((ImportProgressState) -> Unit) -> T,
    ): Result<PendingRequest> =
        synchronized(this) {
            if (
                pending != null ||
                runningId != null ||
                PlaylistImportStatusManager.activeImport.value?.isRunning == true ||
                (preparationStore.hasResult() && !replaceRetainedResult)
            ) {
                return@synchronized Result.failure(IllegalStateException(context.getString(R.string.backup_restore_busy)))
            }
            val previous = if (replaceRetainedResult) preparationStore.take() else null
            val statusId = PlaylistImportStatusManager.startImport(playlistTitle, source)
            Result.success(
                PendingRequest(
                    requestId = requestCounter.incrementAndGet().toString(),
                    statusId = statusId,
                    playlistTitle = playlistTitle,
                    source = source,
                    preparationType = preparationType,
                    previousPreparation = previous,
                    result = CompletableDeferred(),
                    work = { update ->
                        val value = block(update)
                        TaskOutcome(value, completed?.invoke(value))
                    },
                ).also { pending = it },
            )
        }

    private fun startService(
        context: Context,
        request: PendingRequest,
    ): Result<Unit> {
        val intent =
            Intent(context, AndroidPlaylistImportService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_REQUEST_ID, request.requestId)
            }
        return try {
            ContextCompat.startForegroundService(context, intent)
            Result.success(Unit)
        } catch (error: Exception) {
            abandon(request.requestId, error)
            Result.failure(error)
        }
    }

    @Synchronized
    internal fun take(requestId: String): PendingRequest? {
        val request = pending?.takeIf { it.requestId == requestId } ?: return null
        pending = null
        runningId = requestId
        return request
    }

    @Synchronized
    internal fun complete(
        request: PendingRequest,
        result: Result<Any?>,
        replayPreparation: Boolean = true,
    ) {
        if (replayPreparation && request.preparationType != null) request.preparationResult = result
        request.result.complete(result)
    }

    @Synchronized
    internal fun finish(request: PendingRequest) {
        if (runningId == request.requestId) runningId = null
        if (pending?.requestId == request.requestId) pending = null
        val type = request.preparationType
        val result = request.preparationResult
        if (type != null && result != null) {
            preparationStore.publish(PlaylistImportPreparationResult(request.requestId, type, result, request.previousPreparation))
        } else {
            request.previousPreparation?.close()
        }
    }

    internal fun currentPreparationResult(requestId: String): PlaylistImportPreparationResult? = preparationStore.current(requestId)

    internal fun clearPreparationResult(requestId: String) = preparationStore.clear(requestId)

    internal fun replacePreparationResult(
        data: ImportedPlaylistData,
        csvMapping: CsvColumnMapping? = null,
    ) = preparationStore.replaceImportData(data, csvMapping)

    internal fun restorePreviousPreparation(): Boolean = preparationStore.restorePrevious()

    @Synchronized
    internal fun cancel(requestId: String): Boolean {
        val request = pending?.takeIf { it.requestId == requestId } ?: return false
        pending = null
        PlaylistImportStatusManager.cancel(request.statusId)
        complete(request, Result.failure(CancellationException()), replayPreparation = false)
        request.previousPreparation?.close()
        return true
    }

    @Synchronized
    private fun abandon(
        requestId: String,
        error: Throwable,
    ) {
        val request = pending?.takeIf { it.requestId == requestId } ?: return
        pending = null
        PlaylistImportStatusManager.fail(request.statusId, ImportProgressState.Failed(error.message.orEmpty(), error))
        request.result.complete(Result.failure(error))
        request.preparationType?.let { type ->
            preparationStore.publish(PlaylistImportPreparationResult(requestId, type, Result.failure(error), request.previousPreparation))
        }
    }

    internal data class PendingRequest(
        val requestId: String,
        val statusId: String,
        val playlistTitle: String,
        val source: String,
        val preparationType: PlaylistImportPreparationType?,
        val result: CompletableDeferred<Result<Any?>>,
        val work: suspend ((ImportProgressState) -> Unit) -> TaskOutcome,
        var preparationResult: Result<Any?>? = null,
        val previousPreparation: PlaylistImportPreparationResult? = null,
    )

    internal data class TaskOutcome(
        val value: Any?,
        val completed: ImportProgressState.Completed?,
    )

    const val ACTION_START = "com.metrolist.android.playlistimport.START"
    const val ACTION_CANCEL = "com.metrolist.android.playlistimport.CANCEL"
    const val EXTRA_REQUEST_ID = "request_id"
}

class AndroidPlaylistImportService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var latestStartId = 0

    @Volatile
    private var runningRequestId: String? = null

    @Volatile
    private var runningStatusId: String? = null

    @Volatile
    private var runningJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        AndroidPlaylistImportNotifier.ensureChannel(this)
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        latestStartId = startId
        val requestId = intent?.getStringExtra(AndroidPlaylistImportTransfer.EXTRA_REQUEST_ID)
        if (intent?.action == AndroidPlaylistImportTransfer.ACTION_CANCEL) {
            val cancelledRunning = requestId != null && requestId == runningRequestId
            if (cancelledRunning) {
                runningStatusId?.let(PlaylistImportStatusManager::cancel)
                runningJob?.cancel()
            }
            val cancelledPending = requestId != null && AndroidPlaylistImportTransfer.cancel(requestId)
            if (cancelledRunning || cancelledPending || runningRequestId == null) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelfResult(startId)
            }
            return START_NOT_STICKY
        }
        if (intent?.action != AndroidPlaylistImportTransfer.ACTION_START || requestId == null) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val request = AndroidPlaylistImportTransfer.take(requestId)
        if (request == null) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        runningRequestId = request.requestId
        runningStatusId = request.statusId
        ServiceCompat.startForeground(
            this,
            AndroidPlaylistImportNotifier.PROGRESS_NOTIFICATION_ID,
            AndroidPlaylistImportNotifier.progressNotification(
                context = this,
                requestId = request.requestId,
                playlistTitle = request.playlistTitle,
                statusText = getString(R.string.import_status_fetching_metadata),
                current = 0,
                total = null,
            ),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        if (PlaylistImportStatusManager.activeImport.value?.id != request.statusId) {
            AndroidPlaylistImportTransfer.complete(
                request,
                Result.failure(CancellationException()),
                replayPreparation = false,
            )
            finishRequest(request)
            return START_NOT_STICKY
        }

        val job =
            serviceScope.launch(start = CoroutineStart.LAZY) {
                try {
                    val outcome =
                        try {
                            withTimeout(IMPORT_TIMEOUT_MILLIS.milliseconds) {
                                request.work { state ->
                                    PlaylistImportStatusManager.updateProgress(request.statusId, state)
                                    showProgress(request, state)
                                }
                            }
                        } catch (_: TimeoutCancellationException) {
                            throw ImportTimeoutException()
                        }
                    outcome.completed?.let { completed ->
                        PlaylistImportStatusManager.complete(request.statusId, completed)
                        AndroidPlaylistImportNotifier.showSuccess(
                            this@AndroidPlaylistImportService,
                            completed.playlistTitle,
                            completed.importedTracks,
                            completed.unresolvedTracks,
                        )
                    } ?: run {
                        PlaylistImportStatusManager.clear(request.statusId)
                        AndroidPlaylistImportNotifier.cancelProgress(this@AndroidPlaylistImportService)
                    }
                    AndroidPlaylistImportTransfer.complete(request, Result.success(outcome.value))
                } catch (error: ImportTimeoutException) {
                    failRequest(request, error)
                } catch (error: CancellationException) {
                    PlaylistImportStatusManager.finishCancellation(request.statusId, error)
                    val cancelled =
                        PlaylistImportStatusManager.activeImport.value
                            ?.takeIf { it.id == request.statusId }
                            ?.state
                    if (cancelled is ImportProgressState.Cancelled) {
                        AndroidPlaylistImportNotifier.showCancelled(this@AndroidPlaylistImportService, cancelled)
                    } else {
                        AndroidPlaylistImportNotifier.cancelProgress(this@AndroidPlaylistImportService)
                    }
                    AndroidPlaylistImportTransfer.complete(
                        request,
                        Result.failure(error),
                        replayPreparation = false,
                    )
                } catch (error: Throwable) {
                    failRequest(request, error)
                }
            }
        runningJob = job
        job.invokeOnCompletion { cause ->
            try {
                if (cause != null && !request.result.isCompleted) {
                    if (cause is CancellationException && cause !is ImportTimeoutException) {
                        PlaylistImportStatusManager.finishCancellation(request.statusId, cause)
                        AndroidPlaylistImportTransfer.complete(request, Result.failure(cause), replayPreparation = false)
                    } else {
                        failRequest(request, cause)
                    }
                }
            } finally {
                finishRequest(request)
            }
        }
        PlaylistImportStatusManager.attachJob(request.statusId, job)
        job.start()
        return START_NOT_STICKY
    }

    override fun onTimeout(
        startId: Int,
        fgsType: Int,
    ) {
        runningJob?.cancel(ImportTimeoutException())
        super.onTimeout(startId, fgsType)
    }

    override fun onDestroy() {
        runningJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun failRequest(
        request: AndroidPlaylistImportTransfer.PendingRequest,
        error: Throwable,
    ) {
        val message = error.message ?: getString(R.string.import_error_generic)
        val failed = ImportProgressState.Failed(message, error)
        PlaylistImportStatusManager.fail(request.statusId, failed)
        AndroidPlaylistImportNotifier.showFailure(this, request.playlistTitle, message)
        AndroidPlaylistImportTransfer.complete(request, Result.failure(error))
    }

    private fun finishRequest(request: AndroidPlaylistImportTransfer.PendingRequest) {
        if (runningRequestId == request.requestId) {
            runningRequestId = null
            runningStatusId = null
            runningJob = null
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelfResult(latestStartId)
        }
        AndroidPlaylistImportTransfer.finish(request)
    }

    private fun showProgress(
        request: AndroidPlaylistImportTransfer.PendingRequest,
        state: ImportProgressState,
    ) {
        val (current, total) = state.progressCounts()
        AndroidPlaylistImportNotifier.showProgress(
            context = this,
            requestId = request.requestId,
            playlistTitle = request.playlistTitle,
            statusText = state.notificationText(),
            current = current,
            total = total,
        )
    }

    private fun ImportProgressState.progressCounts(): Pair<Int, Int?> =
        when (this) {
            is ImportProgressState.LoadingTracks -> loaded to total
            is ImportProgressState.ResolvingTracks -> resolved to total
            is ImportProgressState.SavingToLibrary -> saved to total
            else -> 0 to null
        }

    private fun ImportProgressState.notificationText(): String =
        when (this) {
            is ImportProgressState.FetchingMetadata -> {
                getString(R.string.import_status_fetching_metadata)
            }

            is ImportProgressState.LoadingTracks -> {
                getString(
                    R.string.import_status_fetching_tracks,
                    loaded,
                    total?.toString() ?: getString(R.string.unknown),
                )
            }

            is ImportProgressState.ResolvingTracks -> {
                getString(R.string.import_status_matching_tracks_short, resolved, total)
            }

            is ImportProgressState.SavingToLibrary -> {
                getString(R.string.import_status_saving_tracks, saved, total)
            }

            is ImportProgressState.Completed -> {
                getString(R.string.import_status_completed)
            }

            is ImportProgressState.Failed -> {
                message
            }

            else -> {
                getString(R.string.import_notifier_title)
            }
        }

    private class ImportTimeoutException : CancellationException()

    companion object {
        private const val IMPORT_TIMEOUT_MILLIS = 6L * 60L * 60L * 1000L
    }
}

@Composable
@Suppress("FunctionName")
fun AppleMusicLoginScreen(
    isAuthenticating: Boolean,
    authenticationError: String?,
    onClearAuthenticationError: () -> Unit,
    onSessionToken: (String) -> Unit,
    onNavigateBack: () -> Unit,
) {
    ProviderLoginShell(
        titleRes = Res.string.apple_music_sign_in,
        loginErrorRes = Res.string.apple_music_login_failed,
        cookieUrl = "https://music.apple.com",
        loginUrl = "https://music.apple.com",
        logTag = "AppleMusicImport",
        credentialLogMessage = "Apple Music WebView session token",
        extractCredentials = { AppleMusicPlaylistImporter.extractAppleMusicUserToken(it) },
        credentialKey = { it },
        isAuthenticating = isAuthenticating,
        authenticationError = authenticationError,
        onClearAuthenticationError = onClearAuthenticationError,
        onCredentials = onSessionToken,
        onNavigateBack = onNavigateBack,
        onWebViewError = { error, request ->
            Timber.tag("AppleMusicImport").w(
                "Apple Music WebView failed code=%d host=%s",
                error.errorCode,
                request.url.host,
            )
        },
        onWebViewDisposed = { Timber.tag("AppleMusicImport").d("Apple Music login WebView destroyed") },
    )
}

@Composable
@Suppress("FunctionName")
fun DeezerLoginScreen(
    isAuthenticating: Boolean,
    authenticationError: String?,
    onClearAuthenticationError: () -> Unit,
    onSessionToken: (String) -> Unit,
    onNavigateBack: () -> Unit,
) {
    ProviderLoginShell(
        titleRes = Res.string.import_connect_deezer_account,
        loginErrorRes = Res.string.deezer_login_failed,
        cookieUrl = "https://www.deezer.com",
        loginUrl = "https://www.deezer.com/",
        logTag = "DeezerImport",
        credentialLogMessage = "Deezer WebView session token",
        extractCredentials = { DeezerImportManager.extractArl(it) },
        credentialKey = { it },
        isAuthenticating = isAuthenticating,
        authenticationError = authenticationError,
        onClearAuthenticationError = onClearAuthenticationError,
        onCredentials = onSessionToken,
        onNavigateBack = onNavigateBack,
    )
}

internal fun preparePlaylistBatch(
    playlists: List<SpotifyImportManager.LoadedPlaylist>,
    source: String,
    provider: ImportSourceType,
): List<ImportedPlaylistData> =
    playlists.map { playlist ->
        ImportedPlaylistData(
            title = playlist.name,
            tracks =
                playlist.tracks.map {
                    PlaylistImportManager.CsvTrack(it.title, it.artist, null, album = it.album, durationSeconds = it.durationSeconds)
                },
            source = source,
            provider = provider,
            coverUrl = playlist.image,
        )
    }

internal fun preparePlaylistPreview(
    playlist: SpotifyImportManager.LoadedPlaylist?,
    fallbackTitle: String,
    source: String,
    provider: ImportSourceType,
): ImportedPlaylistData =
    if (playlist == null) {
        ImportedPlaylistData(fallbackTitle, emptyList(), source = source, provider = provider, sourcePlaylistCount = 0)
    } else {
        preparePlaylistBatch(listOf(playlist), source, provider).single()
    }

internal data class PlaylistImportBatchResult(
    val completed: List<ImportProgressState.Completed>,
    val failures: List<Pair<String, Throwable>>,
    val importedTracks: Int,
)

internal suspend fun executePlaylistBatch(
    playlists: List<ImportedPlaylistData>,
    title: String,
    onStateUpdate: (ImportProgressState) -> Unit,
    importPlaylist: suspend (ImportedPlaylistData, (ImportProgressState) -> Unit) -> Result<ImportProgressState.Completed>,
): PlaylistImportBatchResult {
    val completed = mutableListOf<ImportProgressState.Completed>()
    val failures = mutableListOf<Pair<String, Throwable>>()
    var importedTracks = 0
    for (playlist in playlists) {
        try {
            currentCoroutineContext().ensureActive()
            val result =
                importPlaylist(playlist) { state ->
                    // Keep the service request running until every playlist has been attempted.
                    if (state !is ImportProgressState.Completed && state !is ImportProgressState.Failed &&
                        state !is ImportProgressState.Cancelled
                    ) {
                        onStateUpdate(state)
                    }
                }.getOrThrow()
            completed += result
            importedTracks += result.importedTracks
        } catch (error: CancellationException) {
            val saved = importedTracks + ((error as? PlaylistImportManager.CancelledImportException)?.importedSongCount ?: 0)
            if (saved > 0) onStateUpdate(ImportProgressState.Cancelled(saved, title))
            throw error
        } catch (error: Exception) {
            importedTracks += (error as? PlaylistImportManager.IncompleteImportException)?.importedSongCount ?: 0
            failures += playlist.title to error
        }
    }
    return PlaylistImportBatchResult(completed, failures, importedTracks)
}

internal fun containsAndroidInaccessibleReference(tracks: List<PlaylistImportManager.CsvTrack>): Boolean =
    tracks.any {
        it.directReference?.let(PlaylistImportManager::isLocalReference) == true ||
            (it.directReference != null && (it.title.isBlank() || it.artist.isBlank()))
    }

suspend fun readPlaylistFile(
    context: Context,
    uri: Uri,
    fileName: String,
    title: String,
    source: String,
): Result<ImportedPlaylistData> =
    withContext(Dispatchers.IO) {
        try {
            val text =
                context.contentResolver.openInputStream(uri)?.use(::readPlaylistText)
                    ?: throw ImportException(ImportErrorKey.FileReadFailed)
            val data = UniversalPlaylistParser.prepareFile(text, fileName, title, source)
            if (containsAndroidInaccessibleReference(data.tracks)) {
                throw ImportException(ImportErrorKey.UnsupportedPlaylistEntries)
            }
            Result.success(data)
        } catch (error: CancellationException) {
            throw error
        } catch (error: ImportException) {
            Result.failure(error)
        } catch (_: Exception) {
            Result.failure(ImportException(ImportErrorKey.FileReadFailed))
        }
    }

@Composable
internal fun ProviderLoginWindow(
    onDismissRequest: () -> Unit,
    content: @Composable () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties =
            DialogProperties(
                usePlatformDefaultWidth = false,
                dismissOnClickOutside = false,
                decorFitsSystemWindows = false,
            ),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), content = content)
    }
}

@Composable
@Suppress("FunctionName")
fun TidalLoginScreen(
    isAuthenticating: Boolean,
    authenticationError: String?,
    onClearAuthenticationError: () -> Unit,
    onSessionAuthenticated: (sessionId: String, userId: String) -> Unit,
    onNavigateBack: () -> Unit,
) {
    ProviderLoginShell(
        titleRes = Res.string.import_connect_tidal_account,
        loginErrorRes = Res.string.tidal_login_failed,
        cookieUrl = "https://listen.tidal.com",
        loginUrl = "https://listen.tidal.com/login",
        logTag = "TidalImport",
        credentialLogMessage = "Tidal WebView session credentials",
        extractCredentials = { TidalImportManager.extractSessionCredentials(it) },
        credentialKey = { it.first },
        isAuthenticating = isAuthenticating,
        authenticationError = authenticationError,
        onClearAuthenticationError = onClearAuthenticationError,
        onCredentials = { (sessionId, userId) -> onSessionAuthenticated(sessionId, userId) },
        onNavigateBack = onNavigateBack,
    )
}
