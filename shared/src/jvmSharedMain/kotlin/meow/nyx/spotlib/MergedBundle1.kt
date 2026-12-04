package meow.nyx.spotlib

import com.metrolist.shared.network.TextResponse
import com.metrolist.shared.network.bodyAsTextLimited
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.request.preparePost
import io.ktor.client.statement.HttpStatement
import io.ktor.http.HttpHeaders
import io.ktor.http.Url
import java.net.CookieManager
import java.net.CookieStore
import java.net.HttpCookie
import java.net.URI
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

enum class LogLevel {
    NONE,

    BODIES,

    SUMMARY,
}

fun interface SpotifyLogger {
    fun log(
        level: LogLevel,
        message: String,
    )
}

internal object Log {
    private var logger: SpotifyLogger = SpotifyLogger { _, message -> println(message) }
    private var level: LogLevel = LogLevel.SUMMARY

    fun configure(
        logger: SpotifyLogger?,
        level: LogLevel,
    ) {
        if (logger != null) this.logger = logger
        this.level = level
    }

    fun debug(message: String) {
        if (level == LogLevel.BODIES) logger.log(level, message)
    }

    fun info(message: String) {
        if (level != LogLevel.NONE) logger.log(level, message)
    }
}

data class SpotifyConfig(
    val userAgent: String = "Mozilla/5.0 (X11; Linux x86_64; rv:153.0) Gecko/20100101 Firefox/153.0",
    val appVersion: String = "1.2.96.390.gd46a85db",
    val webClientId: String = "d8a5ed958d274c2e8ee717e6a4b0971d",
    val logLevel: LogLevel = LogLevel.SUMMARY,
    val logger: SpotifyLogger? = null,
    val engine: HttpClientEngine,
    val allowAnonymous: Boolean = false,
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
)

class SpotifyCookieJar {
    private val store: CookieStore = CookieManager().cookieStore
    private val cookieExemptHosts = setOf("api-partner.spotify.com", "clienttoken.spotify.com")

    fun requestCookies(url: Url): String? {
        if (url.host in cookieExemptHosts) return null
        return store
            .get(uri(url))
            .takeIf(List<HttpCookie>::isNotEmpty)
            ?.joinToString("; ") { "${it.name}=${it.value}" }
    }

    fun cookieValue(
        url: Url,
        name: String,
    ): String? = store.get(uri(url)).firstOrNull { it.name == name }?.value

    fun capture(
        url: Url,
        setCookieHeaders: List<String>,
    ) {
        for (raw in setCookieHeaders) {
            for (cookie in HttpCookie.parse(raw)) {
                if (cookie.path.isNullOrEmpty()) cookie.path = "/"
                if (cookie.domain.isNullOrBlank()) cookie.domain = url.host
                try {
                    store.add(uri(url), cookie)
                } catch (_: IllegalArgumentException) {
                }
            }
        }
    }

    fun store(
        url: Url,
        name: String,
        value: String,
    ) {
        val cookie = HttpCookie(name, value)
        cookie.path = "/"
        cookie.domain = url.host
        store.add(uri(url), cookie)
    }

    fun all(): List<HttpCookie> = store.cookies

    fun clear() = store.removeAll()

    private fun uri(url: Url): URI = URI("${url.protocol.name}://${url.host}")
}

internal class ApiHttp(
    private val client: HttpClient,
    private val jar: SpotifyCookieJar,
) {
    suspend fun get(
        url: String,
        maxBytes: Int = 256 * 1024,
        block: HttpRequestBuilder.() -> Unit = {},
    ): TextResponse = send(client.prepareGet(url) { applyCommon(url, block) }, maxBytes)

    suspend fun post(
        url: String,
        maxBytes: Int = 256 * 1024,
        block: HttpRequestBuilder.() -> Unit = {},
    ): TextResponse = send(client.preparePost(url) { applyCommon(url, block) }, maxBytes)

    private fun HttpRequestBuilder.applyCommon(
        url: String,
        block: HttpRequestBuilder.() -> Unit,
    ) {
        jar.requestCookies(Url(url))?.let { header(HttpHeaders.Cookie, it) }
        block()
    }

    private suspend fun send(
        statement: HttpStatement,
        maxBytes: Int,
    ): TextResponse =
        statement.execute { response ->
            response.headers.getAll(HttpHeaders.SetCookie)?.let { jar.capture(response.call.request.url, it) }
            val request = response.call.request
            Log.info("${request.method.value} ${request.url.host}${request.url.encodedPath} -> ${response.status.value}")
            TextResponse(response.status, response.headers, response.bodyAsTextLimited(maxBytes))
        }
}

internal object Totp {
    private const val SECRET = ",7/*F(\"rLJ2oxaKL^f+E1xvP@N"
    private const val VERSION = 61
    private const val PERIOD_SECONDS = 30L

    fun version(): Int = VERSION

    fun code(nowEpochMillis: Long = System.currentTimeMillis()): String {
        val bytes = SECRET.mapIndexed { index, character -> character.code xor (index % 33 + 9) }
        val raw = bytes.joinToString("").toByteArray(Charsets.UTF_8)
        val key = base32Decode(base32Encode(raw))
        return hotp(key, nowEpochMillis / 1000 / PERIOD_SECONDS)
    }

    private fun hotp(
        key: ByteArray,
        counter: Long,
    ): String {
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(key, "HmacSHA1"))
        val data = ByteArray(8)
        for (index in 0 until 8) data[7 - index] = ((counter shr (8 * index)) and 0xFF).toByte()
        val digest = mac.doFinal(data)
        val offset = digest[digest.size - 1].toInt() and 0x0F
        val binary =
            ((digest[offset].toInt() and 0x7F) shl 24) or
                ((digest[offset + 1].toInt() and 0xFF) shl 16) or
                ((digest[offset + 2].toInt() and 0xFF) shl 8) or
                (digest[offset + 3].toInt() and 0xFF)
        return (binary % 1_000_000).toString().padStart(6, '0')
    }

    private fun base32Encode(data: ByteArray): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val output = StringBuilder()
        var buffer = 0
        var bits = 0
        for (byte in data) {
            buffer = (buffer shl 8) or (byte.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                output.append(alphabet[(buffer shr (bits - 5)) and 0x1F])
                bits -= 5
            }
        }
        if (bits > 0) output.append(alphabet[(buffer shl (5 - bits)) and 0x1F])
        return output.toString()
    }

    private fun base32Decode(base32: String): ByteArray {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        var buffer = 0
        var bits = 0
        val output = ArrayList<Byte>()
        for (character in base32) {
            val value = alphabet.indexOf(character)
            if (value < 0) continue
            buffer = (buffer shl 5) or value
            bits += 5
            if (bits >= 8) {
                output.add(((buffer shr (bits - 8)) and 0xFF).toByte())
                bits -= 8
            }
        }
        return output.toByteArray()
    }
}
