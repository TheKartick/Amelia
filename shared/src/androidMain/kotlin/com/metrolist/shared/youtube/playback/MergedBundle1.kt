package com.metrolist.shared.youtube.playback

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.SystemClock
import android.webkit.WebView
import com.metrolist.innertubex.extraction.PoTokenResult
import com.metrolist.innertubex.extraction.TokenProvider
import com.metrolist.innertubex.extraction.TokenProviderCapabilities
import com.metrolist.innertubex.extraction.potoken.PoTokenException
import com.metrolist.innertubex.extraction.strategy.PoTokenProviderKind
import com.metrolist.shared.youtube.logging.YtLogger
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

object AndroidContextProvider {
    lateinit var applicationContext: Context
}

class AndroidTokenProvider(
    context: Context,
) : TokenProvider {
    override val capabilities =
        TokenProviderCapabilities(
            providers = setOf(PoTokenProviderKind.WEB_BOTGUARD, PoTokenProviderKind.WEBPAGE_ATTESTATION),
            usesWebView = true,
        )

    private val mutex = Mutex()
    private val mintScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val pendingMints = mutableMapOf<MintKey, Deferred<PoTokenResult?>>()
    private val resultCache = mutableMapOf<String, CachedResult>()
    private val remote by lazy { RemotePoTokenMinter(context) }
    private var minterVisitorData: String? = null
    private var minterCookie: String? = null
    private var unavailableVisitorData: String? = null
    private var unavailableCookie: String? = null
    private var unavailableUntilMs = 0L

    suspend fun prewarm() {
        withContext(Dispatchers.Main.immediate) {
            try {
                remote.prewarm()
            } catch (error: Exception) {
                remote.close()
                YtLogger.d(TAG, "PoToken prewarm failed type=${error::class.simpleName}")
            }
        }
    }

    override suspend fun getPoToken(
        videoId: String,
        visitorData: String,
        cookie: String?,
    ): PoTokenResult? =
        withContext(Dispatchers.Main.immediate) {
            awaitPoToken(videoId, visitorData, cookie)
        }

    private suspend fun awaitPoToken(
        videoId: String,
        visitorData: String,
        cookie: String?,
    ): PoTokenResult? {
        val key = MintKey(videoId, visitorData, cookie)
        while (true) {
            cachedResult(videoId, visitorData, cookie)?.let { return it }
            val request =
                pendingMints[key] ?: mintScope
                    .async(start = CoroutineStart.LAZY) {
                        mintPoToken(videoId, visitorData, cookie)
                    }.also { request ->
                        pendingMints[key] = request
                        request.invokeOnCompletion {
                            if (pendingMints[key] === request) pendingMints.remove(key)
                        }
                    }
            try {
                return request.await()
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive()
            }
        }
    }

    private suspend fun mintPoToken(
        videoId: String,
        visitorData: String,
        cookie: String?,
    ): PoTokenResult? =
        mutex.withLock {
            val nowMs = System.currentTimeMillis()
            resultCache.entries.removeAll { nowMs >= it.value.expiresAtMs }
            val elapsedNowMs = SystemClock.elapsedRealtime()
            cachedResult(videoId, visitorData, cookie)?.let { return@withLock it }
            if (
                visitorData == unavailableVisitorData &&
                cookie == unavailableCookie &&
                elapsedNowMs < unavailableUntilMs
            ) {
                YtLogger.d(TAG, "getPoToken unavailable cooldown hit target=video")
                return@withLock null
            }

            try {
                if (minterVisitorData != null && (minterVisitorData != visitorData || minterCookie != cookie)) resetMinter()
                val minted = remote.mint(videoId, visitorData, cookie)
                minterVisitorData = visitorData
                minterCookie = cookie
                val result = minted.result
                clearFailureCooldown()
                resultCache[videoId] =
                    CachedResult(
                        visitorData = visitorData,
                        cookie = cookie,
                        result = result,
                        expiresAtMs = minOf(nowMs + TOKEN_CACHE_TTL_MS, minted.expiresAtMs),
                    )
                YtLogger.d(
                    TAG,
                    "getPoToken success target=video elapsed=${SystemClock.elapsedRealtime() - elapsedNowMs}ms",
                )
                result
            } catch (error: CancellationException) {
                resetMinter()
                throw error
            } catch (error: Exception) {
                YtLogger.w(
                    TAG,
                    "getPoToken failed target=video elapsed=${SystemClock.elapsedRealtime() - elapsedNowMs}ms type=${error::class.simpleName}",
                )
                resetMinter()
                unavailableVisitorData = visitorData
                unavailableCookie = cookie
                unavailableUntilMs = SystemClock.elapsedRealtime() + FAILURE_COOLDOWN_MS
                null
            }
        }

    override suspend fun close() {
        withContext(NonCancellable + Dispatchers.Main.immediate) {
            pendingMints.values.toList().forEach { it.cancel() }
            pendingMints.clear()
            mutex.withLock {
                resetMinter()
                clearFailureCooldown()
            }
        }
    }

    override suspend fun invalidateAttestation() = close()

    private fun cachedResult(
        videoId: String,
        visitorData: String,
        cookie: String?,
    ): PoTokenResult? =
        resultCache[videoId]
            ?.takeIf { it.visitorData == visitorData && it.cookie == cookie && System.currentTimeMillis() < it.expiresAtMs }
            ?.result
            ?.also { YtLogger.d(TAG, "getPoToken cache hit target=video") }

    private fun resetMinter() {
        remote.close()
        minterVisitorData = null
        minterCookie = null
        resultCache.clear()
    }

    private fun clearFailureCooldown() {
        unavailableVisitorData = null
        unavailableCookie = null
        unavailableUntilMs = 0L
    }

    private data class MintKey(
        val videoId: String,
        val visitorData: String,
        val cookie: String?,
    )

    private data class CachedResult(
        val visitorData: String,
        val cookie: String?,
        val result: PoTokenResult,
        val expiresAtMs: Long,
    )

    companion object {
        private const val TAG = "AndroidTokenProvider"
        private const val TOKEN_CACHE_TTL_MS = 10L * 60L * 1000L
        private const val FAILURE_COOLDOWN_MS = 30_000L
    }
}

@Suppress("FunctionName")
actual fun PlatformTokenProvider(): TokenProvider = AndroidTokenProvider(AndroidContextProvider.applicationContext)

internal actual fun playbackLogPlatformDetails(): Map<String, String> =
    buildMap {
        put("platform", "android")
        put("sdk", Build.VERSION.SDK_INT.toString())
        put("release", Build.VERSION.RELEASE.orEmpty())
        put("securityPatch", Build.VERSION.SECURITY_PATCH.orEmpty())
        put("manufacturer", Build.MANUFACTURER.orEmpty())
        put("model", Build.MODEL.orEmpty())
        Build.SUPPORTED_ABIS?.takeIf { it.isNotEmpty() }?.let { put("abis", it.joinToString(",")) }
        runCatching {
            val context = AndroidContextProvider.applicationContext
            val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val capabilities = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
            put(
                "network",
                when {
                    capabilities == null -> {
                        "none"
                    }

                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> {
                        "wifi"
                    }

                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> {
                        "cellular"
                    }

                    capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> {
                        "ethernet"
                    }

                    else -> {
                        "other"
                    }
                },
            )
            capabilities?.let { caps ->
                put("networkValidated", caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED).toString())
            }
        }
    }

class PoTokenService : Service() {
    private val sessions = mutableMapOf<String, Session>()

    override fun onCreate() {
        super.onCreate()
        liveInstances++
    }

    override fun onBind(intent: Intent): IBinder = Session().also { sessions[requireNotNull(intent.action)] = it }.messenger.binder

    override fun onUnbind(intent: Intent): Boolean {
        sessions.remove(intent.action)?.close()
        return false
    }

    override fun onDestroy() {
        sessions.values.forEach(Session::close)
        sessions.clear()
        super.onDestroy()
        liveInstances--
        // Chromium cannot unload; exit this bound-only process instead of retaining roughly 130 MB idle.
        Handler(Looper.getMainLooper()).post { if (liveInstances == 0) Process.killProcess(Process.myPid()) }
    }

    private companion object {
        var liveInstances = 0
    }

    private inner class Session {
        private val scope = MainScope()
        private var prewarmedWebView =
            try {
                WebView(applicationContext)
            } catch (error: Exception) {
                YtLogger.d("PoTokenService", "WebView prewarm failed type=${error::class.simpleName}")
                null
            }
        private var minter: BotGuardPoTokenMinter? = null
        private var visitorData: String? = null
        private var cookie: String? = null
        private var playerRequestToken: String? = null
        private var busy = false
        val messenger = Messenger(Handler(Looper.getMainLooper(), ::handleMessage))

        private fun handleMessage(message: Message): Boolean {
            if (message.what != PoTokenIpc.MINT) return false
            val replyTo = message.replyTo ?: return true
            val requestId = message.arg1
            val data = message.data
            val requestedVisitor = data.getString(PoTokenIpc.VISITOR_DATA) ?: return true
            val videoId = data.getString(PoTokenIpc.VIDEO_ID) ?: return true
            if (busy) return true
            busy = true
            scope.launch {
                val response = Bundle()
                try {
                    val requestedCookie = data.getString(PoTokenIpc.COOKIE)
                    if (
                        minter?.let { it.isDead || it.isExpired } != false ||
                        visitorData != requestedVisitor || cookie != requestedCookie
                    ) {
                        minter?.close()
                        minter = null
                        playerRequestToken = null
                        visitorData = requestedVisitor
                        cookie = requestedCookie
                        val webView = prewarmedWebView
                        prewarmedWebView = null
                        minter = BotGuardPoTokenMinter.create(this@PoTokenService, requestedVisitor, requestedCookie, videoId, webView)
                    }
                    val activeMinter = requireNotNull(minter)
                    val sessionToken = playerRequestToken ?: activeMinter.generate(requestedVisitor).also { playerRequestToken = it }
                    val videoToken = activeMinter.generate(videoId)
                    response.putString(PoTokenIpc.PLAYER_TOKEN, sessionToken)
                    response.putString(PoTokenIpc.VIDEO_TOKEN, videoToken)
                    response.putString(PoTokenIpc.VISITOR_DATA, requestedVisitor)
                    response.putLong(PoTokenIpc.EXPIRES_AT, activeMinter.expiresAtMs)
                } catch (error: CancellationException) {
                    if (!scope.isActive) throw error
                    resetMinter()
                } catch (_: Exception) {
                    resetMinter()
                } finally {
                    busy = false
                }
                runCatching {
                    replyTo.send(Message.obtain(null, PoTokenIpc.MINT, requestId, 0).apply { this.data = response })
                }
            }
            return true
        }

        private fun resetMinter() {
            minter?.close()
            minter = null
            playerRequestToken = null
            visitorData = null
            cookie = null
        }

        fun close() {
            prewarmedWebView?.destroy()
            prewarmedWebView = null
            scope.cancel()
            resetMinter()
        }
    }
}

internal object PoTokenIpc {
    const val MINT = 1
    const val VIDEO_ID = "videoId"
    const val VISITOR_DATA = "visitorData"
    const val COOKIE = "cookie"
    const val PLAYER_TOKEN = "playerRequestToken"
    const val VIDEO_TOKEN = "streamingDataToken"
    const val EXPIRES_AT = "expiresAtMs"
}

/** All state is confined to Dispatchers.Main by AndroidTokenProvider. */
internal class RemotePoTokenMinter(
    context: Context,
) {
    private val context = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private var connection: Connection? = null
    private var pending: CompletableDeferred<Bundle>? = null
    private var requestId = 0
    private val idleUnbind = Runnable { close() }
    private val replies =
        Messenger(
            Handler(Looper.getMainLooper()) { message ->
                if (message.what == PoTokenIpc.MINT && message.arg1 == requestId) {
                    pending?.complete(message.data)
                }
                true
            },
        )

    suspend fun mint(
        videoId: String,
        visitorData: String,
        cookie: String?,
    ): MintedPoToken {
        handler.removeCallbacks(idleUnbind)
        var succeeded = false
        try {
            val minted =
                withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
                    val active = connect()
                    val service = active.ready.await()
                    val response = CompletableDeferred<Bundle>()
                    pending = response
                    service.send(
                        Message.obtain(null, PoTokenIpc.MINT, ++requestId, 0).apply {
                            replyTo = replies
                            data =
                                Bundle().apply {
                                    putString(PoTokenIpc.VIDEO_ID, videoId)
                                    putString(PoTokenIpc.VISITOR_DATA, visitorData)
                                    putString(PoTokenIpc.COOKIE, cookie)
                                }
                        },
                    )
                    val data = response.await()
                    MintedPoToken(
                        result =
                            PoTokenResult(
                                playerRequestToken = requireToken(data, PoTokenIpc.PLAYER_TOKEN),
                                streamingDataToken = requireToken(data, PoTokenIpc.VIDEO_TOKEN),
                                visitorData = requireToken(data, PoTokenIpc.VISITOR_DATA),
                            ),
                        expiresAtMs = data.getLong(PoTokenIpc.EXPIRES_AT),
                    )
                } ?: throw PoTokenException("PoToken service timed out")
            handler.postDelayed(idleUnbind, minOf(IDLE_TIMEOUT_MS, (minted.expiresAtMs - System.currentTimeMillis()).coerceAtLeast(0)))
            succeeded = true
            return minted
        } finally {
            pending = null
            if (!succeeded) close()
        }
    }

    fun prewarm() {
        if (connection != null) return
        connect()
        handler.removeCallbacks(idleUnbind)
        handler.postDelayed(idleUnbind, IDLE_TIMEOUT_MS)
    }

    private fun connect(): Connection =
        connection ?: Connection().also {
            connection = it
            val intent = Intent(context, PoTokenService::class.java).setAction(UUID.randomUUID().toString())
            it.bound = true
            if (!context.bindService(intent, it, Context.BIND_AUTO_CREATE)) {
                close()
                throw PoTokenException("PoToken service binding failed")
            }
        }

    private fun requireToken(
        data: Bundle,
        key: String,
    ): String = data.getString(key)?.takeIf { it.isNotBlank() } ?: throw PoTokenException("PoToken mint failed")

    fun close() {
        handler.removeCallbacks(idleUnbind)
        val old = connection
        connection = null
        val error = PoTokenException("PoToken service disconnected")
        pending?.completeExceptionally(error)
        old?.ready?.completeExceptionally(error)
        old?.binder?.let { runCatching { it.unlinkToDeath(old, 0) } }
        if (old?.bound == true) {
            old.bound = false
            try {
                context.unbindService(old)
            } catch (_: IllegalArgumentException) {
                // bindService can fail before Android registers the connection.
            }
        }
    }

    private inner class Connection :
        ServiceConnection,
        IBinder.DeathRecipient {
        val ready = CompletableDeferred<Messenger>()
        var bound = false
        var binder: IBinder? = null

        override fun onServiceConnected(
            name: ComponentName,
            service: IBinder,
        ) {
            if (connection !== this) return
            try {
                service.linkToDeath(this, 0)
                binder = service
                ready.complete(Messenger(service))
            } catch (_: Exception) {
                disconnected()
            }
        }

        override fun onServiceDisconnected(name: ComponentName) = disconnected()

        override fun onBindingDied(name: ComponentName) = disconnected()

        override fun onNullBinding(name: ComponentName) = disconnected()

        override fun binderDied() {
            handler.post { disconnected() }
        }

        private fun disconnected() {
            if (connection === this) close()
        }
    }

    companion object {
        // Includes process startup, the 17s attestation timeout and two 5s token requests.
        const val REQUEST_TIMEOUT_MS = 35_000L

        const val IDLE_TIMEOUT_MS = 6L * 60_000L
    }
}

internal data class MintedPoToken(
    val result: PoTokenResult,
    val expiresAtMs: Long,
)
