package com.metrolist.shared.ui

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberCoroutineScope
import com.metrolist.innertubex.InnerTubeHttpException
import com.metrolist.shared.api.UploadFailure
import com.metrolist.shared.api.UploadSongResult
import com.metrolist.shared.auth.YouTubeSessionState
import com.metrolist.shared.auth.YouTubeSyncState
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.error_unknown
import com.metrolist.shared.generated.resources.page_load_failed_with_error
import com.metrolist.shared.generated.resources.try_again
import com.metrolist.shared.generated.resources.upload_already_exists
import com.metrolist.shared.generated.resources.upload_empty_file
import com.metrolist.shared.generated.resources.upload_failed
import com.metrolist.shared.generated.resources.upload_http_error
import com.metrolist.shared.generated.resources.upload_sign_in_required
import com.metrolist.shared.generated.resources.upload_too_large
import com.metrolist.shared.generated.resources.upload_unsupported_type
import com.metrolist.shared.generated.resources.youtube_request_failed
import com.metrolist.shared.generated.resources.youtube_request_failed_http
import com.metrolist.shared.generated.resources.youtube_sync_failed
import com.metrolist.shared.model.YouTubeRequestError
import com.metrolist.shared.youtube.playback.PlaybackNetworkStateStore
import io.ktor.client.plugins.HttpRequestTimeoutException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.io.IOException
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

suspend fun Throwable.localizedPageLoadError(): String =
    getString(
        Res.string.page_load_failed_with_error,
        (this as? InnerTubeHttpException)?.status?.toString() ?: this::class.simpleName ?: getString(Res.string.error_unknown),
    )

internal fun Throwable.toYouTubeRequestError(): YouTubeRequestError =
    when (this) {
        is InnerTubeHttpException -> YouTubeRequestError.Http(status.value)
        is IOException, is HttpRequestTimeoutException -> YouTubeRequestError.Network
        else -> YouTubeRequestError.Unknown
    }

@Composable
fun YouTubeRequestError.localizedYouTubeRequestError(networkError: StringResource): String =
    when (this) {
        is YouTubeRequestError.Http -> stringResource(Res.string.youtube_request_failed_http, status)
        YouTubeRequestError.Network -> stringResource(networkError)
        YouTubeRequestError.Unknown -> stringResource(Res.string.youtube_request_failed)
    }

val LocalIsTv: ProvidableCompositionLocal<Boolean> = compositionLocalOf { false }

val LocalIsInPipMode: ProvidableCompositionLocal<Boolean> = compositionLocalOf { false }

val LocalPlayerImmersiveMode: ProvidableCompositionLocal<Boolean> = compositionLocalOf { false }

suspend fun UploadSongResult.localizedErrorMessage(): String =
    when (failure) {
        UploadFailure.SIGN_IN_REQUIRED -> getString(Res.string.upload_sign_in_required)
        UploadFailure.UNSUPPORTED_TYPE -> getString(Res.string.upload_unsupported_type)
        UploadFailure.EMPTY_FILE -> getString(Res.string.upload_empty_file)
        UploadFailure.TOO_LARGE -> getString(Res.string.upload_too_large)
        UploadFailure.ALREADY_UPLOADED -> getString(Res.string.upload_already_exists)
        UploadFailure.HTTP -> httpStatus?.let { getString(Res.string.upload_http_error, it) } ?: getString(Res.string.upload_failed)
        else -> getString(Res.string.upload_failed)
    }

@Composable
fun YouTubeSyncSnackbar(snackbarHostState: SnackbarHostState) {
    val scope = rememberCoroutineScope()
    LaunchedEffect(snackbarHostState) {
        var dismissedFailure: YouTubeSyncState.Failure? = null
        YouTubeSyncState.failures
            .combine(PlaybackNetworkStateStore.state) { failures, network ->
                if (network.connected) failures.values.firstOrNull() else null
            }.distinctUntilChanged()
            .collectLatest { current ->
                val failure = current ?: return@collectLatest
                if (failure === dismissedFailure || YouTubeSessionState.showExpiredSessionNotice.value) return@collectLatest
                val result =
                    snackbarHostState.showSnackbar(
                        message = getString(Res.string.youtube_sync_failed),
                        actionLabel = getString(Res.string.try_again),
                        withDismissAction = true,
                        duration = SnackbarDuration.Long,
                    )
                when (result) {
                    SnackbarResult.Dismissed -> {
                        dismissedFailure = failure
                    }

                    SnackbarResult.ActionPerformed -> {
                        scope.launch {
                            YouTubeSyncState.succeeded(failure.operation)
                            failure.retry()
                        }
                    }
                }
            }
    }
}
