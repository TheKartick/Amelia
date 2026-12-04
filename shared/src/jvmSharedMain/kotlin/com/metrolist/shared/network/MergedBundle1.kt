package com.metrolist.shared.network

import com.metrolist.shared.youtube.playback.ExtractionHttpCooldown
import com.metrolist.shared.youtube.playback.PlaybackEventKind
import com.metrolist.shared.youtube.playback.PlaybackEventLog
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.compression.ContentEncoding
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.serialization.kotlinx.json.json
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.OkHttpClient

object PublicArtworkDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> = artworkAddresses(hostname, Dns.SYSTEM.lookup(hostname))
}

internal fun artworkAddresses(
    hostname: String,
    addresses: List<InetAddress>,
): List<InetAddress> {
    val host = hostname.lowercase().removeSuffix(".")
    val isYouTubeArtworkHost = host.endsWith(".googleusercontent.com") || host.endsWith(".ggpht.com") || host.endsWith(".ytimg.com")
    // VPN DNS can map official CDN hosts to private addresses. HTTPS still verifies their certificates.
    if (addresses.isEmpty() ||
        (!isYouTubeArtworkHost && addresses.any { !it.isPublicArtworkAddress() })
    ) {
        throw UnknownHostException("Artwork host does not resolve exclusively to public addresses")
    }
    return addresses
}

internal fun InetAddress.isPublicArtworkAddress(): Boolean {
    if (isAnyLocalAddress || isLoopbackAddress || isLinkLocalAddress || isSiteLocalAddress || isMulticastAddress) {
        return false
    }
    val bytes = address.map(Byte::toInt).map { it and 0xff }
    return when (bytes.size) {
        4 -> {
            when {
                bytes[0] == 0 || bytes[0] == 10 || bytes[0] == 127 || bytes[0] >= 224 -> false
                bytes[0] == 100 && bytes[1] in 64..127 -> false
                bytes[0] == 169 && bytes[1] == 254 -> false
                bytes[0] == 172 && bytes[1] in 16..31 -> false
                bytes[0] == 192 && bytes[1] == 168 -> false
                (bytes[0] == 192 && bytes[1] == 0 && (bytes[2] == 0 || bytes[2] == 2)) -> false
                (bytes[0] == 198 && (bytes[1] in 18..19 || (bytes[1] == 51 && bytes[2] == 100))) -> false
                bytes[0] == 203 && bytes[1] == 0 && bytes[2] == 113 -> false
                else -> true
            }
        }

        16 -> {
            !(
                (bytes[0] and 0xfe == 0xfc) ||
                    (bytes[0] == 0x20 && bytes[1] == 0x01 && bytes[2] == 0x0d && bytes[3] == 0xb8)
            )
        }

        else -> {
            false
        }
    }
}

actual val sharedHttpTransportHandlesFailures = true

actual fun Throwable.isHttpTransportException(): Boolean = this is IOException

val sharedOkHttpClient: OkHttpClient by lazy {
    OkHttpClient
        .Builder()
        .connectionPool(ConnectionPool(10, 5, TimeUnit.MINUTES))
        .eventListenerFactory {
            object : EventListener() {
                override fun callFailed(
                    call: Call,
                    ioe: IOException,
                ) {
                    if (!shouldLogHttpCallFailure(call.isCanceled(), ioe)) return
                    PlaybackEventLog.error(
                        PlaybackEventKind.NETWORK,
                        "HttpClient",
                        "HTTP call failed for ${call.request().url.host}",
                        ioe,
                    )
                }
            }
        }.build()
}

internal fun shouldLogHttpCallFailure(
    callWasCanceled: Boolean,
    error: IOException,
): Boolean =
    !callWasCanceled ||
        error is SocketTimeoutException ||
        (error is InterruptedIOException && error.message == "timeout")

internal expect fun apiOkHttpClient(): OkHttpClient

/** Share the Ktor engine; closing a client-owned engine would shut down the shared OkHttp dispatcher. */
val sharedHttpEngine: HttpClientEngine by lazy {
    OkHttp.create { preconfigured = apiOkHttpClient() }
}

actual fun createHttpClient(): HttpClient =
    HttpClient(sharedHttpEngine) {
        install(HttpFailureLog) { transportHandledByEngine = true }
        install(ExtractionHttpCooldown)
        install(ContentNegotiation) {
            json(
                Json {
                    ignoreUnknownKeys = true
                    explicitNulls = false
                },
            )
        }
        install(WebSockets)
        install(ContentEncoding) {
            gzip(0.9F)
            deflate(0.8F)
        }
        install(HttpTimeout) {
            requestTimeoutMillis = 30_000
            connectTimeoutMillis = 15_000
            socketTimeoutMillis = 30_000
        }
        expectSuccess = false
    }
