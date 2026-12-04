package com.metrolist.shared.discord

import androidx.compose.runtime.snapshotFlow
import com.metrolist.shared.api.isAlbumBrowseId
import com.metrolist.shared.deviceconnect.DeviceCrypto
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.utils.Logger
import com.metrolist.shared.utils.MetrolistClock
import com.metrolist.shared.utils.ShareUrls
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.parameters
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.time.TimeSource
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

expect fun openDiscordUrl(
    url: String,
    context: Any?,
)

@Serializable
data class DiscordActivity(
    val activityType: Int = 2,
    val name: String?,
    val state: String,
    val details: String?,
    val startTimestamp: Long,
    val endTimestamp: Long?,
    val largeImage: String?,
    val largeText: String?,
    val smallImage: String?,
    val smallText: String?,
    val button1Label: String?,
    val button1Url: String?,
    val button2Label: String?,
    val button2Url: String?,
) {
    companion object {
        const val TYPE_LISTENING = 2
    }
}

object DiscordActivityBuilder {
    fun build(
        song: SongItem,
        artistName: String,
        albumName: String?,
        artistThumbnail: String?,
        songTitle: String,
        startTimestamp: Long,
        endTimestamp: Long?,
        advancedMode: Boolean,
        activityType: Int = DiscordActivity.TYPE_LISTENING,
        activityName: String? = null,
        stateTemplate: String = DiscordDefaults.STATE_TEMPLATE,
        detailsTemplate: String = DiscordDefaults.DETAILS_TEMPLATE,
        btn1Enabled: Boolean = true,
        btn1Label: String = DiscordDefaults.BUTTON1_LABEL,
        btn1Url: String = DiscordDefaults.BUTTON1_URL_TEMPLATE,
        btn2Enabled: Boolean = true,
        btn2Label: String = DiscordDefaults.BUTTON2_LABEL,
        btn2Url: String = DiscordDefaults.BUTTON2_URL,
        basicBtn1Label: String = DiscordDefaults.BUTTON1_LABEL,
        basicBtn2Label: String = DiscordDefaults.BUTTON2_LABEL,
        unknownAlbum: String = "",
        albumTemplate: String = DiscordDefaults.ALBUM_TEMPLATE,
    ): DiscordActivity {
        val state: String
        val details: String?
        val renderedBtn1Label: String?
        val renderedBtn1Url: String?
        val renderedBtn2Label: String?
        val renderedBtn2Url: String?

        val artistId = song.artists.firstOrNull()?.id ?: ""
        val albumId = song.album?.id ?: ""

        if (advancedMode) {
            state =
                DiscordTemplateRenderer.render(
                    stateTemplate.ifEmpty { DiscordDefaults.STATE_TEMPLATE },
                    songTitle,
                    artistName,
                    albumName,
                    song.id,
                    artistId,
                    albumId,
                    unknownAlbum,
                )
            details =
                DiscordTemplateRenderer.render(
                    detailsTemplate.ifEmpty { DiscordDefaults.DETAILS_TEMPLATE },
                    songTitle,
                    artistName,
                    albumName,
                    song.id,
                    artistId,
                    albumId,
                    unknownAlbum,
                )
            renderedBtn1Label =
                if (btn1Enabled) {
                    DiscordTemplateRenderer.render(
                        btn1Label.ifEmpty { DiscordDefaults.BUTTON1_LABEL },
                        songTitle,
                        artistName,
                        albumName,
                        song.id,
                        artistId,
                        albumId,
                        unknownAlbum,
                    )
                } else {
                    null
                }
            renderedBtn1Url =
                if (btn1Enabled) {
                    DiscordTemplateRenderer.render(
                        btn1Url.ifEmpty { DiscordDefaults.BUTTON1_URL_TEMPLATE },
                        songTitle,
                        artistName,
                        albumName,
                        song.id,
                        artistId,
                        albumId,
                        unknownAlbum,
                    )
                } else {
                    null
                }
            renderedBtn2Label =
                if (btn2Enabled) {
                    DiscordTemplateRenderer.render(
                        btn2Label.ifEmpty { DiscordDefaults.BUTTON2_LABEL },
                        songTitle,
                        artistName,
                        albumName,
                        song.id,
                        artistId,
                        albumId,
                        unknownAlbum,
                    )
                } else {
                    null
                }
            renderedBtn2Url =
                if (btn2Enabled) {
                    DiscordTemplateRenderer.render(
                        btn2Url.ifEmpty { DiscordDefaults.BUTTON2_URL },
                        songTitle,
                        artistName,
                        albumName,
                        song.id,
                        artistId,
                        albumId,
                        unknownAlbum,
                    )
                } else {
                    null
                }
        } else {
            state = artistName
            details = songTitle
            renderedBtn1Label = basicBtn1Label
            renderedBtn1Url = "${DiscordDefaults.YOUTUBE_WATCH_URL}${song.id}"
            renderedBtn2Label = basicBtn2Label
            renderedBtn2Url = DiscordDefaults.BUTTON2_URL
        }

        val renderedName =
            if (advancedMode && !activityName.isNullOrEmpty()) {
                DiscordTemplateRenderer.render(
                    activityName,
                    songTitle,
                    artistName,
                    albumName,
                    song.id,
                    artistId,
                    albumId,
                    unknownAlbum,
                )
            } else {
                activityName?.takeIf { it.isNotEmpty() } ?: songTitle
            }

        return DiscordActivity(
            activityType = activityType,
            name = renderedName,
            state = state,
            details = details,
            startTimestamp = startTimestamp,
            endTimestamp = endTimestamp,
            largeImage = song.thumbnail,
            largeText =
                if (advancedMode) {
                    DiscordTemplateRenderer.render(
                        albumTemplate.ifEmpty { DiscordDefaults.ALBUM_TEMPLATE },
                        songTitle,
                        artistName,
                        albumName,
                        song.id,
                        artistId,
                        albumId,
                        unknownAlbum,
                    )
                } else {
                    albumName
                },
            smallImage = artistThumbnail,
            smallText = artistName,
            button1Label = renderedBtn1Label,
            button1Url = renderedBtn1Url,
            button2Label = renderedBtn2Label,
            button2Url = renderedBtn2Url,
        )
    }
}

@Serializable
data class DiscordAuthResult(
    val accessToken: String,
    val refreshToken: String,
    val expiresInSec: Long,
    val scope: String,
)

data class PkcePair(
    val verifier: String,
    val challenge: String,
)

@Serializable
data class DiscordAuthSession(
    val authorizeUrl: String,
    val redirectUri: String,
    val pkceVerifier: String,
    val state: String,
)

sealed class DiscordAuthException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    class NetworkFailure(
        cause: Throwable,
    ) : DiscordAuthException("Network failure: ${cause.message}", cause)

    class InvalidGrant(
        message: String = "Invalid or expired grant",
    ) : DiscordAuthException(message)

    class StateMismatch : DiscordAuthException("OAuth state mismatch")
}

class DiscordAuth(
    private val httpClient: HttpClient,
) {
    private val redirectUri: String = DISCORD_REDIRECT_URI

    fun createSession(): DiscordAuthSession {
        val pkce = generatePkcePair()
        val state = generateState()

        val authorizeUrl =
            URLBuilder(DISCORD_OAUTH_AUTHORIZE)
                .apply {
                    parameters.append("client_id", DISCORD_APP_ID.toString())
                    parameters.append("response_type", "code")
                    parameters.append("redirect_uri", redirectUri)
                    parameters.append("scope", DISCORD_SCOPES)
                    parameters.append("state", state)
                    parameters.append("code_challenge_method", "S256")
                    parameters.append("code_challenge", pkce.challenge)
                }.buildString()

        Logger.i(TAG, "createSession: url length=${authorizeUrl.length}, redirectUri=$redirectUri")

        return DiscordAuthSession(
            authorizeUrl = authorizeUrl,
            redirectUri = redirectUri,
            pkceVerifier = pkce.verifier,
            state = state,
        )
    }

    suspend fun exchangeCode(
        code: String,
        verifier: String,
        state: String,
        expectedState: String,
    ): DiscordAuthResult {
        if (state != expectedState) {
            Logger.w(TAG, "exchangeCode: state mismatch")
            throw DiscordAuthException.StateMismatch()
        }

        return performTokenExchange(
            grantType = "authorization_code",
            extraParams =
                mapOf(
                    "code" to code,
                    "redirect_uri" to redirectUri,
                    "code_verifier" to verifier,
                ),
        )
    }

    suspend fun refresh(refreshToken: String): DiscordAuthResult =
        performTokenExchange(
            grantType = "refresh_token",
            extraParams = mapOf("refresh_token" to refreshToken),
        )

    private suspend fun performTokenExchange(
        grantType: String,
        extraParams: Map<String, String>,
    ): DiscordAuthResult {
        try {
            val response: HttpResponse =
                httpClient.submitForm(
                    url = DISCORD_OAUTH_TOKEN,
                    formParameters =
                        parameters {
                            append("client_id", DISCORD_APP_ID.toString())
                            append("grant_type", grantType)
                            extraParams.forEach { (name, value) -> append(name, value) }
                        },
                )

            val body = response.bodyAsText()
            if (response.status.value in 200..299) {
                val json = Json.parseToJsonElement(body).jsonObject
                return DiscordAuthResult(
                    accessToken = json["access_token"]?.jsonPrimitive?.content ?: "",
                    refreshToken = json["refresh_token"]?.jsonPrimitive?.content ?: "",
                    expiresInSec = json["expires_in"]?.jsonPrimitive?.long ?: 0L,
                    scope = json["scope"]?.jsonPrimitive?.content ?: DISCORD_SCOPES,
                )
            }

            val errorCode =
                runCatching {
                    Json
                        .parseToJsonElement(body)
                        .jsonObject["error"]
                        ?.jsonPrimitive
                        ?.content
                }.getOrNull()
            if (response.status == HttpStatusCode.BadRequest && errorCode == "invalid_grant") {
                Logger.w(TAG, "token exchange: invalid_grant on $grantType")
                throw DiscordAuthException.InvalidGrant()
            }
            throw DiscordAuthException.NetworkFailure(Exception("HTTP ${response.status.value}: $body"))
        } catch (e: DiscordAuthException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw DiscordAuthException.NetworkFailure(e)
        }
    }

    companion object {
        private const val TAG = "DiscordSvc"
        private const val DISCORD_APP_ID = 1447278780795064401L
        private const val DISCORD_OAUTH_AUTHORIZE = "https://discord.com/oauth2/authorize"
        private const val DISCORD_OAUTH_TOKEN = "https://discord.com/api/v10/oauth2/token"
        private const val DISCORD_REDIRECT_URI = "metrolist-auth://discord/callback"
        private const val DISCORD_SCOPES = "openid sdk.social_layer_presence"

        fun generatePkcePair(): PkcePair {
            val bytes = DeviceCrypto.secureRandomBytes(64)
            val verifier = base64UrlEncode(bytes)
            val challenge = base64UrlEncode(DeviceCrypto.sha256(verifier.encodeToByteArray()))
            return PkcePair(verifier, challenge)
        }

        fun generateState(): String = base64UrlEncode(DeviceCrypto.secureRandomBytes(16))

        private fun base64UrlEncode(data: ByteArray): String = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(data)
    }
}

fun resolveDiscordButtonLabel(
    configured: String,
    default: String,
    localized: String,
): String = if (configured.isEmpty() || configured == default) localized else configured

object DiscordDefaults {
    const val YOUTUBE_WATCH_URL = "https://music.youtube.com/watch?v="

    const val BUTTON1_LABEL = "Listen on YouTube Music"
    const val BUTTON1_URL_TEMPLATE = "{song.url}"

    const val BUTTON2_LABEL = "Visit Metrolist"
    const val BUTTON2_URL = "https://github.com/MetrolistGroup/Metrolist"

    const val STATE_TEMPLATE = "{artist.name}"
    const val DETAILS_TEMPLATE = "{song.name}"
    const val ALBUM_TEMPLATE = "{album.name}"

    const val DISCORD_OAUTH_AUTHORIZE = "https://discord.com/oauth2/authorize"
    const val DISCORD_OAUTH_TOKEN = "https://discord.com/api/v10/oauth2/token"
    const val DISCORD_REDIRECT_URI = "metrolist-auth://discord/callback"

    const val DISCORD_SCOPES = "openid sdk.social_layer_presence"
}

object DiscordExternalAssets {
    private val resolver = DiscordExternalAssetResolver()

    fun peekCache(imageUrl: String): String? = resolver.peekCache(imageUrl)

    suspend fun resolve(
        imageUrl: String,
        appId: String,
        token: String,
        httpClient: HttpClient,
    ): String? = resolveAll(listOf(imageUrl), appId, token, httpClient)[imageUrl]

    suspend fun resolveAll(
        imageUrls: List<String>,
        appId: String,
        token: String,
        httpClient: HttpClient,
    ): Map<String, String> = resolver.resolveAll(imageUrls, appId, token, httpClient)

    fun clearCache() = resolver.clearCache()
}

internal class DiscordExternalAssetResolver(
    private val nowMs: () -> Long =
        run {
            val origin = TimeSource.Monotonic.markNow()
            val clock: () -> Long = { origin.elapsedNow().inWholeMilliseconds }
            clock
        },
) {
    private val tag = "DiscordSvc"
    private val externalAssetsApi = "https://discord.com/api/v9/applications/%s/external-assets"

    private val json = Json { ignoreUnknownKeys = true }

    private data class Entry(
        val asset: String?,
        val attempts: Int = 0,
        val retryAtMs: Long = 0L,
    )

    @Volatile private var cache: Map<String, Entry> = emptyMap()
    private val requests = Mutex()
    private val cacheMaxSize = 128

    fun peekCache(imageUrl: String): String? {
        if (imageUrl.isBlank() || imageUrl.startsWith("mp:")) return imageUrl
        return cache[imageUrl]?.asset
    }

    suspend fun resolveAll(
        imageUrls: List<String>,
        appId: String,
        token: String,
        httpClient: HttpClient,
    ): Map<String, String> =
        requests.withLock {
            resolveLocked(imageUrls, appId, token, httpClient)
        }

    private suspend fun resolveLocked(
        imageUrls: List<String>,
        appId: String,
        token: String,
        httpClient: HttpClient,
    ): Map<String, String> {
        val resolved = mutableMapOf<String, String>()
        val missing = mutableListOf<String>()

        imageUrls
            .asSequence()
            .filter { it.isNotBlank() }
            .distinct()
            .forEach { imageUrl ->
                val cached = cache[imageUrl]
                when {
                    imageUrl.startsWith("mp:") -> resolved[imageUrl] = imageUrl
                    cached?.asset != null -> resolved[imageUrl] = cached.asset
                    cached != null && nowMs() < cached.retryAtMs -> Unit
                    else -> missing.add(imageUrl)
                }
            }

        if (missing.isEmpty()) return resolved

        Logger.d(tag, "resolve: ${missing.size} cache misses, calling API")

        var retryAfterMs = 0L
        try {
            val url = externalAssetsApi.replace("%s", appId)
            val response =
                httpClient.post(url) {
                    header("Authorization", token)
                    header("User-Agent", DiscordSuperProperties.USER_AGENT)
                    header("X-Super-Properties", DiscordSuperProperties.base64)
                    header("Content-Type", "application/json")
                    setBody(json.encodeToString(ExternalAssetRequest.serializer(), ExternalAssetRequest(missing)))
                }

            val responseBody = response.bodyAsText()
            val statusCode = response.status.value

            if (statusCode in 200..299 && responseBody.isNotBlank()) {
                val parsed = json.decodeFromString<List<ExternalAssetResponse>>(responseBody)
                parsed.forEachIndexed { index, item ->
                    val assetPath = item.externalAssetPath ?: return@forEachIndexed
                    val originalUrl = item.url?.takeIf { it.isNotBlank() } ?: missing.getOrNull(index)
                    if (originalUrl != null && originalUrl in missing && assetPath.isNotBlank()) {
                        val result = "mp:$assetPath"
                        cache = cache + (originalUrl to Entry(result))
                        resolved[originalUrl] = result
                    }
                }
            } else {
                retryAfterMs =
                    when (statusCode) {
                        429 -> {
                            val seconds =
                                response.headers["Retry-After"]?.toDoubleOrNull()
                                    ?: runCatching {
                                        json
                                            .parseToJsonElement(
                                                responseBody,
                                            ).jsonObject["retry_after"]
                                            ?.jsonPrimitive
                                            ?.doubleOrNull
                                    }.getOrNull()
                            seconds?.takeIf { it.isFinite() && it > 0 }?.let { (it * 1_000).toLong() } ?: 0L
                        }

                        in 400..499 -> {
                            30 * 60_000L
                        }

                        else -> {
                            0L
                        }
                    }
                Logger.w(tag, "external-assets: HTTP $statusCode for ${missing.size} urls")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Logger.w(tag, "external-assets: failed for ${missing.size} urls", e)
        }
        missing.filter { it !in resolved }.forEach { url ->
            val attempts = ((cache[url]?.attempts ?: 0) + 1).coerceAtMost(7)
            val backoffMs = (30_000L * (1L shl (attempts - 1))).coerceAtMost(30 * 60_000L)
            cache = cache + (url to Entry(null, attempts, nowMs() + maxOf(backoffMs, retryAfterMs)))
        }
        trimCache()
        return resolved
    }

    private fun trimCache() {
        if (cache.size > cacheMaxSize) {
            val toRemove = cache.size - cacheMaxSize
            cache = cache - cache.keys.take(toRemove).toSet()
        }
    }

    fun clearCache() {
        cache = emptyMap()
    }

    @Serializable
    private data class ExternalAssetRequest(
        val urls: List<String>,
    )

    @Serializable
    private data class ExternalAssetResponse(
        val url: String? = null,
        @SerialName("external_asset_path")
        val externalAssetPath: String? = null,
    )
}

suspend fun observeDiscordInitialization(initialize: () -> Unit) {
    snapshotFlow { Settings.shared.enableDiscordIntegration }
        .collect { needed -> if (needed) initialize() }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun discordGatewayConnectionAllowed(
    enabled: Flow<Boolean>,
    active: Flow<Boolean>,
    online: Flow<Boolean>,
    idleGraceMs: Long = 30_000L,
): Flow<Boolean> =
    enabled
        .distinctUntilChanged()
        .flatMapLatest { integrationEnabled ->
            if (!integrationEnabled) {
                flowOf(false)
            } else {
                active.distinctUntilChanged().transformLatest { inUse ->
                    emit(true)
                    if (!inUse) {
                        delay(idleGraceMs)
                        emit(false)
                    }
                }
            }
        }.combine(online) { wanted, connected -> wanted && connected }
        .distinctUntilChanged()

data class DiscordPlaybackTimestamps(
    val start: Long,
    val end: Long?,
)

fun discordPlaybackTimestamps(
    now: Long,
    positionMs: Long,
    durationMs: Long,
    speed: Float,
    playing: Boolean,
): DiscordPlaybackTimestamps {
    if (!playing || !speed.isFinite() || speed <= 0f) return DiscordPlaybackTimestamps(0, null)
    val start = now - (positionMs.coerceAtLeast(0) / speed.toDouble()).toLong()
    val end = durationMs.takeIf { it > 0 }?.let { now + ((it - positionMs).coerceAtLeast(0) / speed.toDouble()).toLong() }
    return DiscordPlaybackTimestamps(start, end)
}

@Serializable
enum class ActivityType(
    val code: Int,
) {
    @SerialName("0")
    Playing(0),

    @SerialName("1")
    Streaming(1),

    @SerialName("2")
    Listening(2),

    @SerialName("3")
    Watching(3),

    @SerialName("4")
    Custom(4),

    @SerialName("5")
    Competing(5),
}

@Serializable
enum class PresenceStatus(
    val wire: String,
) {
    @SerialName("online")
    Online("online"),

    @SerialName("idle")
    Idle("idle"),

    @SerialName("dnd")
    Dnd("dnd"),

    @SerialName("invisible")
    Invisible("invisible"),
}

@Serializable
data class ActivityPayload(
    val name: String = "",
    val type: Int,
    @SerialName("application_id") val applicationId: String? = null,
    val details: String? = null,
    val state: String? = null,
    val url: String? = null,
    @SerialName("large_image") val largeImage: String? = null,
    @SerialName("large_text") val largeText: String? = null,
    @SerialName("large_url") val largeUrl: String? = null,
    @SerialName("small_image") val smallImage: String? = null,
    @SerialName("small_text") val smallText: String? = null,
    @SerialName("small_url") val smallUrl: String? = null,
    @SerialName("invite_cover_image") val inviteCoverImage: String? = null,
    @SerialName("start_ms") val startMs: Long? = null,
    @SerialName("end_ms") val endMs: Long? = null,
    val buttons: List<Pair<String, String>> = emptyList(),
)

object DiscordPresence {
    private const val MAX_ACTIVITY_TEXT_CODE_UNITS = 128
    private const val MAX_ACTIVITY_URL_CODE_UNITS = 512
    private const val MAX_ASSET_IMAGE_CODE_UNITS = 313
    private const val MAX_ASSET_URL_CODE_UNITS = 256
    private const val MAX_BUTTON_LABEL_CODE_UNITS = 32
    private const val MAX_ACTIVITY_BUTTONS = 2

    private val json = Json { ignoreUnknownKeys = true }

    fun buildActivity(
        name: String = "",
        type: ActivityType,
        applicationId: String? = null,
        details: String? = null,
        state: String? = null,
        url: String? = null,
        largeImage: String? = null,
        largeText: String? = null,
        largeUrl: String? = null,
        smallImage: String? = null,
        smallText: String? = null,
        smallUrl: String? = null,
        inviteCoverImage: String? = null,
        startMs: Long? = null,
        endMs: Long? = null,
        buttons: List<Pair<String, String>> = emptyList(),
    ): ActivityPayload =
        ActivityPayload(
            name = name,
            type = type.code,
            applicationId = applicationId,
            details = details,
            state = state,
            url = url,
            largeImage = largeImage,
            largeText = largeText,
            largeUrl = largeUrl,
            smallImage = smallImage,
            smallText = smallText,
            smallUrl = smallUrl,
            inviteCoverImage = inviteCoverImage,
            startMs = startMs,
            endMs = endMs,
            buttons = buttons,
        )

    fun buildPresenceUpdate(
        status: PresenceStatus,
        afk: Boolean = false,
        since: Long = 0,
        activities: List<ActivityPayload>,
    ): String {
        val payload =
            buildJsonObject {
                put("since", since)
                putJsonArray("activities") {
                    activities.forEach { add(activityToJson(it)) }
                }
                put("status", status.wire)
                put("afk", afk)
            }

        return buildJsonObject {
            put("op", 3)
            put("d", payload)
        }.toString()
    }

    fun validatedButtons(buttons: List<Pair<String, String>>): List<Pair<String, String>> =
        buttons
            .take(MAX_ACTIVITY_BUTTONS)
            .mapNotNull { (label, url) ->
                url.takeIfWithinDiscordFieldLimit(MAX_ACTIVITY_URL_CODE_UNITS)?.let {
                    label.truncateDiscordField(MAX_BUTTON_LABEL_CODE_UNITS) to it
                }
            }

    private fun activityToJson(activity: ActivityPayload): JsonObject {
        val buttons = validatedButtons(activity.buttons)
        val activityUrl = activity.url.takeIfWithinDiscordFieldLimit(MAX_ACTIVITY_URL_CODE_UNITS)
        val largeImage = activity.largeImage.takeIfWithinDiscordFieldLimit(MAX_ASSET_IMAGE_CODE_UNITS)
        val largeUrl = activity.largeUrl.takeIfWithinDiscordFieldLimit(MAX_ASSET_URL_CODE_UNITS)
        val smallImage = activity.smallImage.takeIfWithinDiscordFieldLimit(MAX_ASSET_IMAGE_CODE_UNITS)
        val smallUrl = activity.smallUrl.takeIfWithinDiscordFieldLimit(MAX_ASSET_URL_CODE_UNITS)
        val inviteCoverImage = activity.inviteCoverImage.takeIfWithinDiscordFieldLimit(MAX_ASSET_IMAGE_CODE_UNITS)

        return buildJsonObject {
            put("name", activity.name.truncateDiscordField(MAX_ACTIVITY_TEXT_CODE_UNITS))
            put("type", activity.type)
            activity.applicationId?.let { put("application_id", it) }
            put("created_at", MetrolistClock.nowMs())
            activity.details?.let { put("details", it.truncateDiscordField(MAX_ACTIVITY_TEXT_CODE_UNITS)) }
            activity.state?.let { put("state", it.truncateDiscordField(MAX_ACTIVITY_TEXT_CODE_UNITS)) }
            activityUrl?.let { put("url", it) }

            if (activity.startMs != null || activity.endMs != null) {
                put(
                    "timestamps",
                    buildJsonObject {
                        activity.startMs?.let { put("start", it) }
                        activity.endMs?.let { put("end", it) }
                    },
                )
            }

            if (largeImage != null || smallImage != null) {
                put(
                    "assets",
                    buildJsonObject {
                        largeImage?.let { put("large_image", it) }
                        activity.largeText?.let { put("large_text", it.truncateDiscordField(MAX_ACTIVITY_TEXT_CODE_UNITS)) }
                        largeUrl?.let { put("large_url", it) }
                        smallImage?.let { put("small_image", it) }
                        activity.smallText?.let { put("small_text", it.truncateDiscordField(MAX_ACTIVITY_TEXT_CODE_UNITS)) }
                        smallUrl?.let { put("small_url", it) }
                        inviteCoverImage?.let { put("invite_cover_image", it) }
                    },
                )
            }

            if (buttons.isNotEmpty()) {
                putJsonArray("buttons") {
                    buttons.forEach { add(it.first) }
                }
                put(
                    "metadata",
                    buildJsonObject {
                        putJsonArray("button_urls") {
                            buttons.forEach { add(it.second) }
                        }
                    },
                )
            }
        }
    }

    private fun String?.takeIfWithinDiscordFieldLimit(maxCodeUnits: Int): String? = this?.takeIf { it.length <= maxCodeUnits }

    private fun String.truncateDiscordField(maxCodeUnits: Int): String {
        if (length <= maxCodeUnits) return this
        // Discord applies its limits to UTF-16 code units; do not leave a lone surrogate.
        val end = if (this[maxCodeUnits - 1] in '\uD800'..'\uDBFF') maxCodeUnits - 1 else maxCodeUnits
        return substring(0, end)
    }
}

sealed interface ReconnectAction {
    data class Resume(
        val sessionId: String,
        val seq: Int,
    ) : ReconnectAction

    data object ReIdentify : ReconnectAction

    data object RefreshAndReIdentify : ReconnectAction

    data object SurfaceFatal : ReconnectAction
}

internal class DiscordReconnectBackoff {
    private var attempt = 0

    fun nextDelayMs(rateLimited: Boolean): Long {
        attempt = (attempt + 1).coerceAtMost(MAX_ATTEMPT)
        return if (rateLimited) 60_000L else (1_000L * (1 shl (attempt - 1))).coerceAtMost(64_000L)
    }

    fun reset() {
        attempt = 0
    }

    private companion object {
        const val MAX_ATTEMPT = 7
    }
}

object DiscordReconnectStrategy {
    fun decide(
        closeCode: Int,
        hadSession: Boolean,
        seq: Int,
        sessionId: String?,
    ): ReconnectAction {
        val action =
            when (closeCode) {
                4000 -> {
                    if (hadSession && sessionId != null && seq > 0) {
                        ReconnectAction.Resume(sessionId, seq)
                    } else {
                        ReconnectAction.ReIdentify
                    }
                }

                4001, 4003, 4005, 4007, 4009 -> {
                    ReconnectAction.ReIdentify
                }

                4004 -> {
                    ReconnectAction.RefreshAndReIdentify
                }

                4010, 4011, 4012, 4013, 4014 -> {
                    ReconnectAction.SurfaceFatal
                }

                else -> {
                    ReconnectAction.ReIdentify
                }
            }
        return action
    }
}

expect fun getSystemLocale(): String

expect val platformOs: String
expect val platformBrowser: String
expect val platformDevice: String
expect val platformOsVersion: String
expect val platformOsSdkVersion: String
expect val platformUserAgent: String

object DiscordSuperProperties {
    private const val TAG = "DiscordSvc"
    private const val CLIENT_VERSION = "314.13 - Stable"
    private const val CLIENT_BUILD_NUMBER = 314013
    private const val RELEASE_CHANNEL = "googleRelease"

    val USER_AGENT: String
        get() = platformUserAgent

    @Volatile
    private var _superProperties: JsonObject? = null

    private fun buildSuperProperties(): JsonObject {
        val vendorId = DiscordTokenStore.getDeviceVendorId() ?: Uuid.random().toString()
        val clientUuid = DiscordTokenStore.getClientUuid() ?: Uuid.random().toString()

        Logger.d(TAG, "superProperties: building (vendorId=${vendorId.take(8)})")

        return buildJsonObject {
            put("os", platformOs)
            put("browser", platformBrowser)
            put("device", platformDevice)
            put("system_locale", getSystemLocale())
            put("client_version", CLIENT_VERSION)
            put("release_channel", RELEASE_CHANNEL)
            put("device_vendor_id", vendorId)
            put("client_uuid", clientUuid)
            put("client_launch_id", Uuid.random().toString())
            put("os_version", platformOsVersion)
            put("os_sdk_version", platformOsSdkVersion)
            put("client_build_number", CLIENT_BUILD_NUMBER)
            put("client_event_source", JsonNull)
            put("design_id", 0)
        }
    }

    val superProperties: JsonObject
        get() {
            if (_superProperties == null) {
                _superProperties = buildSuperProperties()
            }
            return _superProperties!!
        }

    @Volatile
    private var _base64: String? = null

    val base64: String
        @OptIn(ExperimentalEncodingApi::class)
        get() {
            if (_base64 == null) {
                _base64 = Base64.encode(superProperties.toString().encodeToByteArray())
                Logger.d(TAG, "superProperties: base64 encoded (length=${_base64!!.length})")
            }
            return _base64!!
        }

    fun reset() {
        _superProperties = null
        _base64 = null
    }
}

object DiscordTemplateRenderer {
    fun render(
        template: String,
        title: String,
        artist: String,
        album: String?,
        songId: String = "",
        artistId: String = "",
        albumId: String = "",
        unknownAlbum: String = "",
    ): String {
        val artistUrl = if (artistId.isNotEmpty()) "https://music.youtube.com/channel/$artistId" else ""
        val songUrl = if (songId.isNotEmpty()) "${DiscordDefaults.YOUTUBE_WATCH_URL}$songId" else ""
        val albumUrl =
            when {
                albumId.isAlbumBrowseId() -> ShareUrls.album(albumId)
                albumId.isNotEmpty() -> "https://music.youtube.com/playlist?list=$albumId"
                else -> songUrl
            }
        return template
            .replace("{song.name}", title)
            .replace("{song_name}", title)
            .replace("{song.title}", title)
            .replace("{song_title}", title)
            .replace("{song.url}", songUrl)
            .replace("{song_url}", songUrl)
            .replace("{artist.name}", artist)
            .replace("{artist_name}", artist)
            .replace("{artist.url}", artistUrl)
            .replace("{artist_url}", artistUrl)
            .replace("{album.name}", album ?: unknownAlbum)
            .replace("{album_name}", album ?: unknownAlbum)
            .replace("{album.url}", albumUrl)
            .replace("{album_url}", albumUrl)
            .replace("{video_id}", songId)
            .replace("{video.id}", songId)
            .replace("{song.id}", songId)
            .replace("{song_id}", songId)
    }
}

expect object DiscordTokenStore {
    fun storeFull(
        accessToken: String,
        refreshToken: String,
        expiresInSec: Long,
    )

    fun retrieve(): String?

    fun getRefreshToken(): String?

    fun getExpiresAt(): Long

    fun getDeviceVendorId(): String?

    fun getClientUuid(): String?

    fun clear()
}
