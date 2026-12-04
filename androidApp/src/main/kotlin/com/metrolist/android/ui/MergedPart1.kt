package com.metrolist.android.ui

import android.content.Context
import android.hardware.input.InputManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.DeadSystemException
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.ViewConfiguration
import android.widget.Toast
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.core.content.getSystemService
import androidx.core.view.ViewConfigurationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.metrolist.android.LocalPlayerExpandedOrExpanding
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.back_again_to_exit
import com.metrolist.shared.ui.LocalIsTv
import com.metrolist.shared.ui.navigation.NavigationBackHandler
import com.metrolist.shared.ui.utils.MouseScrollFactors
import com.metrolist.shared.youtube.playback.PlaybackNetworkState
import com.metrolist.shared.youtube.playback.PlaybackNetworkStateStore
import java.security.MessageDigest
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource
import timber.log.Timber

class GlobalPlaybackNetworkMonitor(
    context: Context,
) {
    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val state = DefaultPlaybackNetworkState<Network>()
    private var started = false
    private var httpProxy: String? = null
    private val callback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (state.network != network) httpProxy = null
                state.available(network)
            }

            override fun onCapabilitiesChanged(
                network: Network,
                capabilities: NetworkCapabilities,
            ) {
                if (state.capabilities(
                        network,
                        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
                    )
                ) {
                    publish()
                }
            }

            override fun onLinkPropertiesChanged(
                network: Network,
                linkProperties: LinkProperties,
            ) {
                if (state.network == network) {
                    httpProxy = linkProperties.httpProxy?.toString()
                    publish()
                }
            }

            override fun onBlockedStatusChanged(
                network: Network,
                blocked: Boolean,
            ) {
                if (state.blocked(network, blocked)) publish()
            }

            override fun onLost(network: Network) {
                if (state.lost(network)) {
                    httpProxy = null
                    publish()
                }
            }
        }

    // Before Android 8 there is no handler overload, so forward callbacks to the main thread ourselves.
    private val registeredCallback =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            callback
        } else {
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    mainHandler.post { callback.onAvailable(network) }
                }

                override fun onCapabilitiesChanged(
                    network: Network,
                    capabilities: NetworkCapabilities,
                ) {
                    mainHandler.post { callback.onCapabilitiesChanged(network, capabilities) }
                }

                override fun onLinkPropertiesChanged(
                    network: Network,
                    linkProperties: LinkProperties,
                ) {
                    mainHandler.post { callback.onLinkPropertiesChanged(network, linkProperties) }
                }

                override fun onLost(network: Network) {
                    mainHandler.post { callback.onLost(network) }
                }
            }
        }

    fun start() {
        if (started) return
        withLiveSystem {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                connectivityManager.registerDefaultNetworkCallback(callback, mainHandler)
            } else {
                connectivityManager.registerDefaultNetworkCallback(registeredCallback)
            }
            started = true
            refresh()
        }
    }

    fun stop() {
        if (!started) return
        started = false
        mainHandler.removeCallbacksAndMessages(null)
        withLiveSystem { connectivityManager.unregisterNetworkCallback(registeredCallback) }
    }

    fun refresh() =
        withLiveSystem {
            // activeNetwork may be null while background access is blocked. Only onLost retires a known network.
            connectivityManager.activeNetwork?.let { network ->
                state.available(network)
                state.blocked(network, false)
                httpProxy = connectivityManager.getLinkProperties(network)?.httpProxy?.toString()
                connectivityManager.getNetworkCapabilities(network)?.let { capabilities ->
                    state.capabilities(
                        network,
                        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR),
                    )
                }
            }
            publish()
        }

    private fun publish() =
        withLiveSystem {
            val network = state.network
            val scope =
                if (network == null) {
                    "offline"
                } else {
                    val fingerprint = "${network.networkHandle}|$httpProxy"
                    val digest =
                        MessageDigest
                            .getInstance("SHA-256")
                            .digest(fingerprint.encodeToByteArray())
                            .take(8)
                            .joinToString("") { byte -> "%02x".format(byte) }
                    "network-$digest"
                }
            PlaybackNetworkStateAdapter.publish(scope, state.connected, state.isCellular)
        }
}

internal class DefaultPlaybackNetworkState<T> {
    var network: T? = null
        private set
    private var internet = false
    private var blocked = false
    var isCellular = false
        private set
    val connected: Boolean get() = network != null && internet && !blocked

    fun available(value: T) {
        if (network == value) return
        network = value
        internet = false
        blocked = false
        isCellular = false
    }

    fun capabilities(
        value: T,
        hasInternet: Boolean,
        isCellular: Boolean = false,
    ): Boolean {
        if (network != value) return false
        // Android validation probes can fail even when YouTube is reachable.
        internet = hasInternet
        this.isCellular = isCellular
        return true
    }

    fun blocked(
        value: T,
        isBlocked: Boolean,
    ): Boolean {
        if (network != value) return false
        blocked = isBlocked
        return true
    }

    fun lost(value: T): Boolean {
        if (network != value) return false
        network = null
        internet = false
        blocked = false
        isCellular = false
        return true
    }
}

internal inline fun withLiveSystem(action: () -> Unit) {
    try {
        action()
    } catch (error: Exception) {
        if (!generateSequence<Throwable>(error) { it.cause }.any { it is DeadSystemException }) throw error
        Timber.w(error, "Network monitor unavailable after system server death")
    }
}

object PlaybackNetworkStateAdapter {
    @Volatile
    var latest: PlaybackNetworkState = PlaybackNetworkState(scope = "", connected = true)
        private set

    fun publish(
        scope: String,
        connected: Boolean,
        isCellular: Boolean = false,
    ) {
        latest = PlaybackNetworkState(scope = scope, connected = connected, isCellular = isCellular)
        PlaybackNetworkStateStore.publish(latest)
    }
}

@Composable
internal fun rememberMouseScrollFactors(): MouseScrollFactors {
    val context = LocalContext.current
    return remember(context) {
        val configuration = ViewConfiguration.get(context)
        MouseScrollFactors(
            ViewConfigurationCompat.getScaledHorizontalScrollFactor(configuration, context),
            ViewConfigurationCompat.getScaledVerticalScrollFactor(configuration, context),
        )
    }
}

internal fun hasMousePointer(sources: Int): Boolean =
    sources and InputDevice.SOURCE_MOUSE == InputDevice.SOURCE_MOUSE &&
        sources and InputDevice.SOURCE_TOUCHPAD != InputDevice.SOURCE_TOUCHPAD

@Composable
internal fun rememberHasMouseDevice(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { requireNotNull(context.getSystemService<InputManager>()) }

    fun hasMouse() =
        manager.inputDeviceIds.any { id ->
            manager.getInputDevice(id)?.sources?.let(::hasMousePointer) == true
        }
    var present by remember(manager) { mutableStateOf(hasMouse()) }
    DisposableEffect(manager) {
        val listener =
            object : InputManager.InputDeviceListener {
                override fun onInputDeviceAdded(deviceId: Int) {
                    present = hasMouse()
                }

                override fun onInputDeviceRemoved(deviceId: Int) {
                    present = hasMouse()
                }

                override fun onInputDeviceChanged(deviceId: Int) {
                    present = hasMouse()
                }
            }
        manager.registerInputDeviceListener(listener, null)
        present = hasMouse()
        onDispose { manager.unregisterInputDeviceListener(listener) }
    }
    return present
}

@Composable
internal fun RootExitBackHandler(
    enabled: Boolean,
    onExit: () -> Unit,
) {
    val confirmation = remember(enabled) { BackExitConfirmation() }
    val context = LocalContext.current
    val message = stringResource(Res.string.back_again_to_exit)
    val toast = remember(context, message, confirmation) { Toast.makeText(context, message, Toast.LENGTH_SHORT) }
    LifecycleResumeEffect(confirmation, toast) {
        onPauseOrDispose {
            confirmation.reset()
            toast.cancel()
        }
    }
    NavigationBackHandler(enabled = enabled) {
        if (confirmation.onBack(SystemClock.uptimeMillis())) {
            toast.cancel()
            onExit()
        } else {
            toast.show()
        }
    }
}

internal class BackExitConfirmation {
    private var lastBackMillis: Long? = null

    fun onBack(nowMillis: Long): Boolean {
        val previous = lastBackMillis
        if (previous != null && nowMillis - previous in 0L until 2_000L) {
            reset()
            return true
        }
        lastBackMillis = nowMillis
        return false
    }

    fun reset() {
        lastBackMillis = null
    }
}

internal val LocalTvAppHasFocus = staticCompositionLocalOf<() -> Boolean> { { false } }

internal val LocalTvNavigationFocusFallback = staticCompositionLocalOf<() -> Boolean> { { false } }

@Composable
internal fun TvNavigationFocus(
    requestInitialFocus: Boolean,
    hasFocusableContent: Boolean = true,
    content: @Composable () -> Unit,
) {
    if (!LocalIsTv.current) {
        content()
        return
    }
    val focusRequester = remember { FocusRequester() }
    var initialFocusRequested by remember { mutableStateOf(false) }
    val appHasFocus = LocalTvAppHasFocus.current()
    val fallback = LocalTvNavigationFocusFallback.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = lifecycleState == Lifecycle.State.RESUMED && !LocalPlayerExpandedOrExpanding.current
    LaunchedEffect(active, requestInitialFocus, appHasFocus, windowFocused) {
        if (active && windowFocused && (!appHasFocus || (requestInitialFocus && !initialFocusRequested))) {
            val focused =
                hasFocusableContent && withTimeoutOrNull(1.seconds) {
                    do {
                        withFrameNanos { }
                    } while (!runCatching { focusRequester.requestFocus() }.getOrDefault(false))
                    true
                } == true
            initialFocusRequested = true
            if (!focused) {
                withFrameNanos { }
                fallback()
            }
        }
    }
    Box(
        Modifier
            .fillMaxSize()
            .focusRequester(focusRequester)
            .focusGroup(),
    ) {
        content()
    }
}
