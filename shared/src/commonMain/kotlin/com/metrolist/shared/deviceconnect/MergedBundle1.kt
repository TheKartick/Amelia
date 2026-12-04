package com.metrolist.shared.deviceconnect

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.connect
import com.metrolist.shared.generated.resources.device_connect_device_type_and_model
import com.metrolist.shared.generated.resources.device_connect_device_type_android_auto
import com.metrolist.shared.generated.resources.device_connect_device_type_android_phone
import com.metrolist.shared.generated.resources.device_connect_device_type_desktop
import com.metrolist.shared.generated.resources.device_connect_device_type_ios
import com.metrolist.shared.generated.resources.device_connect_device_type_unknown
import com.metrolist.shared.generated.resources.device_connect_device_type_wear_os
import com.metrolist.shared.generated.resources.device_connect_direct_address
import com.metrolist.shared.generated.resources.device_connect_direct_failed
import com.metrolist.shared.generated.resources.device_connect_direct_hint
import com.metrolist.shared.generated.resources.device_connect_direct_title
import com.metrolist.shared.generated.resources.device_connect_sync_conflict
import com.metrolist.shared.generated.resources.device_connect_sync_stale_queue
import com.metrolist.shared.generated.resources.device_connect_sync_too_large
import com.metrolist.shared.generated.resources.device_connect_unshareable_queue
import com.metrolist.shared.generated.resources.listen_together_blocked_by_host
import com.metrolist.shared.generated.resources.listen_together_error
import com.metrolist.shared.generated.resources.unavailable
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.playback.MusicQueueSnapshot
import com.metrolist.shared.youtube.playback.PlaybackEventKind
import com.metrolist.shared.youtube.playback.PlaybackEventLog
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import org.jetbrains.compose.resources.stringResource

internal class DeviceConnectAutoConnectRetry {
    private data class Attempt(
        val intervalMs: Long = 0,
        val notBeforeMs: Long = 0,
        val inFlight: Boolean = false,
    )

    private val attempts = mutableMapOf<String, Attempt>()

    fun isDue(
        deviceId: String,
        nowMs: Long,
    ): Boolean = attempts[deviceId]?.let { !it.inFlight && nowMs >= it.notBeforeMs } ?: true

    fun begin(
        deviceId: String,
        nowMs: Long,
    ): Boolean {
        if (!isDue(deviceId, nowMs)) return false
        attempts[deviceId] = (attempts[deviceId] ?: Attempt()).copy(inFlight = true)
        return true
    }

    fun failed(
        deviceId: String,
        nowMs: Long,
    ): Boolean {
        val previous = attempts[deviceId] ?: Attempt()
        val interval = if (previous.intervalMs == 0L) 30_000L else (previous.intervalMs * 2).coerceAtMost(600_000L)
        attempts[deviceId] = Attempt(interval, nowMs + interval)
        return previous.intervalMs == 0L
    }

    fun cancel(deviceId: String) {
        attempts[deviceId]?.let { attempts[deviceId] = it.copy(inFlight = false) }
    }

    fun reset(deviceId: String) {
        attempts.remove(deviceId)
    }

    fun clear() {
        attempts.clear()
    }
}

class DeviceConnectControllerClock(
    val playback: DcLocalPlaybackState,
) {
    private val anchor = TimeSource.Monotonic.markNow()

    fun positionMs(): Long {
        val elapsed = if (playback.playing && playback.ready) anchor.elapsedNow().inWholeMilliseconds else 0L
        return (playback.positionMs + (elapsed * playback.speed).toLong()).coerceIn(
            0L,
            playback.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DeviceConnectDirectConnection(
    state: DeviceConnectManager.State,
    onConnect: (String) -> Unit,
) {
    if (!state.serverRunning) return
    var expanded by remember { mutableStateOf(false) }
    val address = remember { TextFieldState() }
    val endpoint = parseDeviceConnectEndpoint(address.text.toString())
    val connecting =
        state.peers.any {
            it.state == DeviceConnectManager.PeerState.CONNECTING || it.state == DeviceConnectManager.PeerState.HANDSHAKING
        }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { expanded = !expanded }, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(Res.string.device_connect_direct_title))
        }
        if (expanded) {
            Text(
                stringResource(Res.string.device_connect_direct_hint, state.serverPort),
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(
                state = address,
                label = { Text(stringResource(Res.string.device_connect_direct_address)) },
                lineLimits = TextFieldLineLimits.SingleLine,
                isError = address.text.isNotBlank() && endpoint == null,
                modifier = Modifier.fillMaxWidth(),
            )
            TextButton(
                onClick = { onConnect(address.text.toString()) },
                enabled = endpoint != null && !connecting && state.pairingRequests.isEmpty(),
                shapes = ButtonDefaults.shapes(),
            ) {
                Text(stringResource(Res.string.connect))
            }
        }
        if (state.directConnectionFailed) {
            Text(stringResource(Res.string.device_connect_direct_failed), color = MaterialTheme.colorScheme.error)
        }
    }
}

internal class DeviceConnectDiscoveryRetry {
    private var missingPeers = emptySet<String>()
    private var failed = false
    private var intervalMs = INITIAL_INTERVAL_MS
    private var lastRestartMs = 0L

    fun reset(nowMs: Long) {
        intervalMs = INITIAL_INTERVAL_MS
        lastRestartMs = nowMs
    }

    fun shouldRestart(
        nowMs: Long,
        missing: Set<String>,
        discoveryFailed: Boolean = false,
    ): Boolean {
        if (missing != missingPeers || discoveryFailed != failed) {
            failed = discoveryFailed
            missingPeers = missing
            reset(nowMs)
        }
        if ((missing.isEmpty() && !discoveryFailed) || nowMs - lastRestartMs < intervalMs) return false
        lastRestartMs = nowMs
        intervalMs = (intervalMs * 2).coerceAtMost(MAX_INTERVAL_MS)
        return true
    }

    private companion object {
        const val INITIAL_INTERVAL_MS = 30_000L
        const val MAX_INTERVAL_MS = 600_000L
    }
}

/** Discovery candidates are untrusted until the connection authenticates. Access under stateMutex. */
internal class DeviceConnectEndpoints {
    private val candidates = mutableMapOf<String, MutableList<DiscoveredDevice>>()
    private val authenticatedIds = mutableSetOf<String>()

    fun discover(device: DiscoveredDevice) {
        val endpoints = candidates.getOrPut(device.deviceId) { mutableListOf() }
        val index = endpoints.indexOfFirst { it.host == device.host && it.port == device.port }
        if (index >= 0) {
            endpoints[index] = device
        } else if (endpoints.size < 8) {
            // Prefer IPv4 on discovery: link-local IPv6 records can be unreachable without the right interface scope.
            // An authenticated endpoint keeps the head; failed() still rotates candidates afterwards.
            val firstIpv6 = endpoints.indexOfFirst { ':' in it.host }
            val minIndex = if (device.deviceId in authenticatedIds) 1 else 0
            if (':' !in device.host && firstIpv6 >= 0) {
                endpoints.add(maxOf(firstIpv6, minIndex).coerceAtMost(endpoints.size), device)
            } else {
                endpoints.add(device)
            }
        }
    }

    fun authenticated(peer: DeviceConnectManager.PeerDevice) {
        if (!hasAvailableDeviceConnectEndpoint(peer)) return
        val endpoints = candidates.getOrPut(peer.id) { mutableListOf() }
        endpoints.removeAll { it.host == peer.host && it.port == peer.port }
        endpoints.add(0, DiscoveredDevice(peer.serviceName, peer.id, peer.name, peer.host, peer.port, peer.deviceType))
        authenticatedIds += peer.id
        while (endpoints.size > 8) endpoints.removeAt(endpoints.lastIndex)
    }

    fun first(deviceId: String): DiscoveredDevice? = candidates[deviceId]?.firstOrNull()

    fun failed(
        deviceId: String,
        host: String,
        port: Int,
    ) {
        val endpoints = candidates[deviceId] ?: return
        val index = endpoints.indexOfFirst { it.host == host && it.port == port }
        if (index >= 0) endpoints.add(endpoints.removeAt(index))
    }

    fun lost(device: DiscoveredDevice) {
        candidates[device.deviceId]?.removeAll {
            it.host == device.host && it.port == device.port && it.serviceName == device.serviceName
        }
    }

    fun clear() {
        candidates.clear()
        authenticatedIds.clear()
    }
}

/** Accessed under the manager's state mutex; pending sockets cannot occupy every connection slot. */
internal class DeviceConnectIncomingAdmission {
    private val pendingByHost = mutableMapOf<String, Int>()

    fun tryAcquire(host: String): Boolean {
        val count = pendingByHost[host] ?: 0
        if (count >= 2 || pendingByHost.values.sum() >= 4) return false
        pendingByHost[host] = count + 1
        return true
    }

    fun release(host: String) {
        val count = pendingByHost[host] ?: return
        if (count == 1) pendingByHost.remove(host) else pendingByHost[host] = count - 1
    }
}

@Serializable
enum class DcRepeatMode { OFF, ALL, ONE }

@Serializable
enum class DcPlaybackAction {
    PLAY,
    PAUSE,
    SEEK,
    NEXT,
    PREVIOUS,
    SELECT,
    REPLACE_QUEUE,
    ADD,
    PLAY_NEXT,
    REMOVE,
    MOVE,
    REORDER,
    CLEAR,
    SHUFFLE,
    REPEAT,
    SPEED,
    PITCH,
    VOLUME,
    RESTORE_QUEUE,
    REPLACE_CURRENT,
}

@Serializable
data class DcPlaybackCommand(
    val action: DcPlaybackAction,
    val songs: List<SongItem> = emptyList(),
    val index: Int = -1,
    val toIndex: Int = -1,
    val positionMs: Long = 0L,
    val enabled: Boolean? = null,
    val preserveHistory: Boolean = true,
    val repeatMode: DcRepeatMode? = null,
    val speed: Float = 1f,
    val pitch: Float? = null,
    val title: String? = null,
    val finite: Boolean = true,
    val indices: Set<Int> = emptySet(),
    val queue: MusicQueueSnapshot? = null,
    val expectedTrackRevision: Long? = null,
    val order: List<Int> = emptyList(),
    val volume: Float? = null,
    val preserveCurrentTrack: Boolean = false,
    val explicitRadioQueue: Boolean = false,
    val startPlaying: Boolean? = null,
    val advanceCurrentToSuccessor: Boolean = false,
    val successorIndex: Int? = null,
    val recommendationsLocked: Boolean = false,
)

@Serializable
data class DcScrobbleSession(
    val songId: String,
    val startedAtTimestamp: Long,
    val accumulatedPlayedMs: Long,
    val completed: Boolean,
    val pending: Boolean,
)

@Serializable
data class DcLocalPlaybackState(
    val queue: MusicQueueSnapshot = MusicQueueSnapshot(),
    val title: String? = null,
    val repeatMode: DcRepeatMode = DcRepeatMode.OFF,
    val playing: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val speed: Float = 1f,
    val pitch: Float? = null,
    val ready: Boolean = false,
    val finite: Boolean = true,
    val scrobbleSession: DcScrobbleSession? = null,
    val volume: Float = 1f,
    val explicitRadioQueue: Boolean = false,
    val recommendationsLocked: Boolean = false,
)

/** The target device's playback at one instant; [playback] position is valid at [anchorTimeMs] on the target's clock. */
@Serializable
data class DcPlaybackSnapshot(
    val sessionId: String,
    val revision: Long,
    val queueRevision: Long,
    val trackRevision: Long,
    val playback: DcLocalPlaybackState,
    val anchorTimeMs: Long = 0L,
    val queueStateId: String = "",
)

@Serializable
enum class DcSyncError {
    CONFLICT,
    UNSHAREABLE_QUEUE,
    NOT_ALLOWED,
    STALE_QUEUE,
    UNAVAILABLE,
    TOO_LARGE,
    INVALID_MESSAGE,
}

data class DcSyncState(
    val sessionId: String? = null,
    val targetId: String? = null,
    val controllerIds: Set<String> = emptySet(),
    val playbackAvailable: Boolean = false,
    val error: DcSyncError? = null,
)

interface DeviceConnectPlaybackPort {
    fun onExplicitRadioRequest() = Unit

    val canStartDefaultPlayback: Boolean get() = true

    suspend fun snapshot(): DcLocalPlaybackState

    suspend fun apply(
        snapshot: DcPlaybackSnapshot,
        positionMs: Long,
        shouldCommit: () -> Boolean,
    )

    suspend fun setControllerPlayback(
        playback: DcLocalPlaybackState?,
        provisional: Boolean = false,
    )

    suspend fun setPlaying(playing: Boolean)

    suspend fun seekTo(positionMs: Long)

    suspend fun setSpeed(speed: Float)

    suspend fun setVolume(volume: Float)

    suspend fun setAudioOutputEnabled(enabled: Boolean)

    suspend fun extendQueue(shouldCommit: () -> Boolean): DcLocalPlaybackState? = null

    suspend fun acknowledge(snapshot: DcPlaybackSnapshot) = Unit

    fun setExternalReportingEnabled(
        enabled: Boolean,
        session: DcScrobbleSession?,
    ) = Unit
}

@Serializable
enum class DcSyncMessageType {
    ATTACH,

    TRANSFER,

    PULL,
    STATE,
    UPDATE,
    COMMAND,

    RELEASE,
    ERROR,
}

@Serializable
data class DcSyncMessage(
    val type: DcSyncMessageType,
    val sessionId: String? = null,
    val snapshot: DcPlaybackSnapshot? = null,
    val command: DcPlaybackCommand? = null,
    val revision: Long = 0L,
    val queueRevision: Long = 0L,
    val trackRevision: Long = 0L,
    val index: Int = -1,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playing: Boolean = false,
    val speed: Float = 1f,
    val pitch: Float? = null,
    val repeatMode: DcRepeatMode = DcRepeatMode.OFF,
    val seek: Boolean = false,
    val ready: Boolean = true,
    val scrobbleSession: DcScrobbleSession? = null,
    val volume: Float = 1f,
    val auto: Boolean = false,
    val pause: Boolean = false,
    val error: DcSyncError? = null,
    val queueStateId: String = "",
)

internal const val DEVICE_CONNECT_PLAYBACK_VERSION = 5
internal const val DEVICE_CONNECT_PLAYBACK_CHUNK_BYTES = 24 * 1024
internal const val DEVICE_CONNECT_MAX_PLAYBACK_BYTES = 8 * 1024 * 1024
internal const val DEVICE_CONNECT_PLAYBACK_TIMEOUT_MS = 10_000L

internal fun chunkDeviceConnectPlayback(bytes: ByteArray): Sequence<PlaybackChunkPayload> {
    require(bytes.isNotEmpty() && bytes.size <= DEVICE_CONNECT_MAX_PLAYBACK_BYTES)
    val messageId = DeviceCrypto.secureRandomBytes(16).toBase64()
    val count = (bytes.size + DEVICE_CONNECT_PLAYBACK_CHUNK_BYTES - 1) / DEVICE_CONNECT_PLAYBACK_CHUNK_BYTES
    return (0 until count).asSequence().map { index ->
        val start = index * DEVICE_CONNECT_PLAYBACK_CHUNK_BYTES
        PlaybackChunkPayload(
            messageId = messageId,
            index = index,
            count = count,
            totalBytes = bytes.size,
            data = bytes.copyOfRange(start, minOf(start + DEVICE_CONNECT_PLAYBACK_CHUNK_BYTES, bytes.size)).toBase64(),
        )
    }
}

internal class DeviceConnectPlaybackAssembler {
    private var first: PlaybackChunkPayload? = null
    private var bytes: ByteArray? = null
    private var nextIndex = 0
    private var deadlineMs = 0L

    val pending: Boolean get() = bytes != null

    fun clear() {
        first = null
        bytes = null
        nextIndex = 0
        deadlineMs = 0L
    }

    fun accept(
        chunk: PlaybackChunkPayload,
        nowMs: Long,
    ): ByteArray? =
        try {
            require(!pending || nowMs < deadlineMs) { "playback assembly timed out" }
            require(chunk.totalBytes in 1..DEVICE_CONNECT_MAX_PLAYBACK_BYTES)
            require(chunk.count == (chunk.totalBytes + DEVICE_CONNECT_PLAYBACK_CHUNK_BYTES - 1) / DEVICE_CONNECT_PLAYBACK_CHUNK_BYTES)
            require(chunk.index in 0 until chunk.count)
            require(chunk.messageId.length == 24 && chunk.messageId.fromBase64().size == 16)
            require(chunk.messageId.fromBase64().toBase64() == chunk.messageId)
            val expectedBytes =
                minOf(
                    DEVICE_CONNECT_PLAYBACK_CHUNK_BYTES,
                    chunk.totalBytes - chunk.index * DEVICE_CONNECT_PLAYBACK_CHUNK_BYTES,
                )
            require(chunk.data.length == (expectedBytes + 2) / 3 * 4)
            val decoded = chunk.data.fromBase64()
            require(decoded.size == expectedBytes && decoded.toBase64() == chunk.data)
            if (!pending) {
                require(chunk.index == 0)
                first = chunk.copy(data = "")
                bytes = ByteArray(chunk.totalBytes)
                deadlineMs = nowMs + DEVICE_CONNECT_PLAYBACK_TIMEOUT_MS
            }
            val header = checkNotNull(first)
            require(chunk.messageId == header.messageId && chunk.count == header.count && chunk.totalBytes == header.totalBytes)
            require(chunk.index == nextIndex) { "out-of-order playback chunk" }
            val target = checkNotNull(bytes)
            decoded.copyInto(target, chunk.index * DEVICE_CONNECT_PLAYBACK_CHUNK_BYTES)
            nextIndex++
            if (nextIndex == chunk.count) target.also { clear() } else null
        } catch (error: Exception) {
            clear()
            throw error
        }
}

internal class DeviceConnectPlaybackOutbox(
    scope: CoroutineScope,
    private val send: suspend (DcSyncMessage) -> Boolean,
    private val disconnect: () -> Unit,
    private val timeoutMs: Long = 5_000L,
) {
    private val mutex = Mutex()
    private val pending = ArrayDeque<DcSyncMessage>()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private val worker: Job =
        scope.launch {
            for (signal in wake) {
                while (true) {
                    val message = mutex.withLock { pending.removeFirstOrNull() } ?: break
                    val delivered =
                        try {
                            withTimeoutOrNull(timeoutMs) { send(message) } == true
                        } catch (cancelled: CancellationException) {
                            if (!worker.isActive) throw cancelled
                            false
                        } catch (_: Exception) {
                            false
                        }
                    if (!delivered) {
                        PlaybackEventLog.error(
                            PlaybackEventKind.SYNC,
                            "DeviceConnect",
                            "Playback message delivery failed",
                            IllegalStateException("Peer delivery failed or timed out"),
                        )
                        disconnect()
                        return@launch
                    }
                }
            }
        }

    suspend fun offer(message: DcSyncMessage): Boolean {
        val accepted =
            mutex.withLock {
                if (!worker.isActive) return@withLock false
                val last = pending.lastOrNull()
                if (last != null && message.type == DcSyncMessageType.UPDATE && last.type == message.type &&
                    !message.seek && !last.seek && message.sessionId == last.sessionId &&
                    message.revision == last.revision && message.queueRevision == last.queueRevision &&
                    message.trackRevision == last.trackRevision && message.index == last.index &&
                    message.playing == last.playing && message.ready == last.ready && message.speed == last.speed &&
                    message.pitch == last.pitch &&
                    message.volume == last.volume && message.repeatMode == last.repeatMode && message.queueStateId == last.queueStateId
                ) {
                    pending.removeLast()
                } else if (pending.size >= 16) {
                    return@withLock false
                }
                pending.addLast(message)
                true
            }
        if (accepted) wake.trySend(Unit) else disconnect()
        return accepted
    }

    fun close() {
        wake.close()
        worker.cancel()
    }
}

@Composable
fun deviceConnectDeviceMetadata(
    deviceType: DeviceConnectDeviceType,
    model: String = "",
): String {
    val type =
        stringResource(
            when (deviceType) {
                DeviceConnectDeviceType.ANDROID_PHONE -> Res.string.device_connect_device_type_android_phone
                DeviceConnectDeviceType.DESKTOP -> Res.string.device_connect_device_type_desktop
                DeviceConnectDeviceType.ANDROID_AUTO -> Res.string.device_connect_device_type_android_auto
                DeviceConnectDeviceType.WEAR_OS -> Res.string.device_connect_device_type_wear_os
                DeviceConnectDeviceType.IOS -> Res.string.device_connect_device_type_ios
                DeviceConnectDeviceType.UNKNOWN -> Res.string.device_connect_device_type_unknown
            },
        )
    return if (
        model.isBlank() ||
        deviceType == DeviceConnectDeviceType.DESKTOP ||
        model.equals(type, ignoreCase = true)
    ) {
        type
    } else {
        stringResource(Res.string.device_connect_device_type_and_model, type, model)
    }
}

@Composable
fun DeviceConnectPlaybackStatus(state: DcSyncState) {
    val resource =
        when (state.error) {
            DcSyncError.CONFLICT -> Res.string.device_connect_sync_conflict
            DcSyncError.UNSHAREABLE_QUEUE -> Res.string.device_connect_unshareable_queue
            DcSyncError.NOT_ALLOWED -> Res.string.listen_together_blocked_by_host
            DcSyncError.STALE_QUEUE -> Res.string.device_connect_sync_stale_queue
            DcSyncError.TOO_LARGE -> Res.string.device_connect_sync_too_large
            DcSyncError.UNAVAILABLE -> Res.string.unavailable
            DcSyncError.INVALID_MESSAGE -> Res.string.listen_together_error
            null -> if (state.sessionId != null && !state.playbackAvailable) Res.string.unavailable else return
        }
    Text(
        text = stringResource(resource),
        style = MaterialTheme.typography.bodySmall,
        color = if (state.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}
