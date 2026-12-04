package com.metrolist.shared.listentogether.network

import kotlin.math.max
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import okio.Buffer
import okio.GzipSink
import okio.GzipSource
import okio.buffer
import okio.use

class ListenTogetherEnvelope(
    val type: String,
    val payload: ByteArray,
    val requestId: Long = 0L,
)

interface ListenTogetherMessageCodec {
    var compressionEnabled: Boolean

    fun encode(
        msgType: String,
        payload: Any?,
        requestId: Long = 0L,
    ): ByteArray

    fun decodeEnvelope(data: ByteArray): ListenTogetherEnvelope

    fun decode(data: ByteArray): Pair<String, ByteArray> = decodeEnvelope(data).let { it.type to it.payload }

    fun decodePayload(
        msgType: String,
        payloadBytes: ByteArray,
    ): Any?
}

internal expect fun createListenTogetherMessageCodec(): ListenTogetherMessageCodec

internal fun compressListenTogetherPayload(data: ByteArray): ByteArray {
    val output = Buffer()
    GzipSink(output).buffer().use { it.write(data) }
    return output.readByteArray()
}

internal fun decompressListenTogetherPayload(
    data: ByteArray,
    limit: Int,
): ByteArray {
    try {
        return GzipSource(Buffer().write(data)).use { gzip ->
            val output = Buffer()
            while (true) {
                val count = gzip.read(output, minOf(8192L, limit - output.size + 1L))
                if (count == -1L) break
                require(output.size <= limit) { "Compressed Listen Together payload exceeds the size limit" }
            }
            output.readByteArray()
        }
    } catch (error: Exception) {
        throw IllegalArgumentException("Invalid compressed Listen Together payload", error)
    }
}

internal fun payloadMatchesMessageType(
    msgType: String,
    payload: Any?,
): Boolean =
    when (msgType) {
        MessageTypes.LEAVE_ROOM, MessageTypes.REQUEST_SYNC -> payload == null
        MessageTypes.CREATE_ROOM -> payload is CreateRoomPayload
        MessageTypes.JOIN_ROOM -> payload is JoinRoomPayload
        MessageTypes.APPROVE_JOIN -> payload is ApproveJoinPayload
        MessageTypes.REJECT_JOIN -> payload is RejectJoinPayload
        MessageTypes.PLAYBACK_ACTION, MessageTypes.SYNC_PLAYBACK -> payload is PlaybackActionPayload
        MessageTypes.BUFFER_READY -> payload is BufferReadyPayload
        MessageTypes.KICK_USER -> payload is KickUserPayload
        MessageTypes.TRANSFER_HOST -> payload is TransferHostPayload
        MessageTypes.PING -> payload is PingPayload
        MessageTypes.RECONNECT -> payload is ReconnectPayload
        MessageTypes.SUGGEST_TRACK -> payload is SuggestTrackPayload
        MessageTypes.APPROVE_SUGGESTION -> payload is ApproveSuggestionPayload
        MessageTypes.REJECT_SUGGESTION -> payload is RejectSuggestionPayload
        MessageTypes.CLIENT_CAPABILITIES -> payload is ClientCapabilities
        MessageTypes.ROOM_CREATED -> payload is RoomCreatedPayload
        MessageTypes.JOIN_REQUEST -> payload is JoinRequestPayload
        MessageTypes.JOIN_APPROVED -> payload is JoinApprovedPayload
        MessageTypes.JOIN_REJECTED -> payload is JoinRejectedPayload
        MessageTypes.USER_JOINED -> payload is UserJoinedPayload
        MessageTypes.USER_LEFT -> payload is UserLeftPayload
        MessageTypes.BUFFER_WAIT -> payload is BufferWaitPayload
        MessageTypes.BUFFER_COMPLETE -> payload is BufferCompletePayload
        MessageTypes.ERROR -> payload is ErrorPayload
        MessageTypes.PONG -> payload is PongPayload
        MessageTypes.HOST_CHANGED -> payload is HostChangedPayload
        MessageTypes.KICKED -> payload is KickedPayload
        MessageTypes.SYNC_STATE -> payload is SyncStatePayload
        MessageTypes.RECONNECTED -> payload is ReconnectedPayload
        MessageTypes.USER_RECONNECTED -> payload is UserReconnectedPayload
        MessageTypes.USER_DISCONNECTED -> payload is UserDisconnectedPayload
        MessageTypes.SUGGESTION_RECEIVED -> payload is SuggestionReceivedPayload
        MessageTypes.SUGGESTION_APPROVED -> payload is SuggestionApprovedPayload
        MessageTypes.SUGGESTION_REJECTED -> payload is SuggestionRejectedPayload
        MessageTypes.SERVER_CAPABILITIES -> payload is ServerCapabilities
        MessageTypes.ACK -> payload == null
        MessageTypes.SERVER_RESTARTING -> payload is ServerRestartingPayload
        MessageTypes.SUGGESTION_SUBMITTED -> payload is SuggestionSubmittedPayload
        else -> false
    }

internal val knownMessageTypes =
    setOf(
        MessageTypes.CREATE_ROOM,
        MessageTypes.JOIN_ROOM,
        MessageTypes.LEAVE_ROOM,
        MessageTypes.APPROVE_JOIN,
        MessageTypes.REJECT_JOIN,
        MessageTypes.PLAYBACK_ACTION,
        MessageTypes.BUFFER_READY,
        MessageTypes.KICK_USER,
        MessageTypes.TRANSFER_HOST,
        MessageTypes.PING,
        MessageTypes.REQUEST_SYNC,
        MessageTypes.RECONNECT,
        MessageTypes.SUGGEST_TRACK,
        MessageTypes.APPROVE_SUGGESTION,
        MessageTypes.REJECT_SUGGESTION,
        MessageTypes.ROOM_CREATED,
        MessageTypes.JOIN_REQUEST,
        MessageTypes.JOIN_APPROVED,
        MessageTypes.JOIN_REJECTED,
        MessageTypes.USER_JOINED,
        MessageTypes.USER_LEFT,
        MessageTypes.SYNC_PLAYBACK,
        MessageTypes.BUFFER_WAIT,
        MessageTypes.BUFFER_COMPLETE,
        MessageTypes.ERROR,
        MessageTypes.PONG,
        MessageTypes.HOST_CHANGED,
        MessageTypes.KICKED,
        MessageTypes.SYNC_STATE,
        MessageTypes.RECONNECTED,
        MessageTypes.USER_RECONNECTED,
        MessageTypes.USER_DISCONNECTED,
        MessageTypes.SUGGESTION_RECEIVED,
        MessageTypes.SUGGESTION_APPROVED,
        MessageTypes.SUGGESTION_REJECTED,
        MessageTypes.CLIENT_CAPABILITIES,
        MessageTypes.SERVER_CAPABILITIES,
        MessageTypes.ACK,
        MessageTypes.SERVER_RESTARTING,
        MessageTypes.SUGGESTION_SUBMITTED,
    )

internal val payloadlessMessageTypes = setOf(MessageTypes.LEAVE_ROOM, MessageTypes.REQUEST_SYNC, MessageTypes.ACK)

class ServerClock(
    private val elapsedRealtime: () -> Long,
) {
    private data class State(
        val offsetMs: Double? = null,
        val bestRoundTripMs: Long = Long.MAX_VALUE,
        val sampleCount: Int = 0,
    )

    private val state = MutableStateFlow(State())

    fun recordSample(
        clientTime: Long,
        serverReceiveTime: Long,
        serverSendTime: Long,
    ): Boolean {
        val receivedAt = elapsedRealtime()
        if (clientTime !in 0L..receivedAt || receivedAt - clientTime > MAX_SAMPLE_AGE_MS) return false
        if (serverReceiveTime !in 1..serverSendTime) return false

        val roundTrip = max(0L, (receivedAt - clientTime) - (serverSendTime - serverReceiveTime))
        if (roundTrip > MAX_ROUND_TRIP_MS) return false
        val currentState = state.value
        if (currentState.bestRoundTripMs != Long.MAX_VALUE && roundTrip > currentState.bestRoundTripMs + MAX_RTT_INCREASE_MS) {
            return false
        }
        val sampleOffset = serverSendTime + roundTrip / 2.0 - receivedAt
        var firstSample = false
        state.update { current ->
            firstSample = current.offsetMs == null
            val weight = if (roundTrip <= current.bestRoundTripMs + GOOD_SAMPLE_MARGIN_MS) 0.25 else 0.05
            State(
                offsetMs = current.offsetMs?.let { it + (sampleOffset - it) * weight } ?: sampleOffset,
                bestRoundTripMs = minOf(current.bestRoundTripMs, roundTrip),
                sampleCount = current.sampleCount + 1,
            )
        }
        return firstSample
    }

    fun serverTimeNow(): Long? = state.value.offsetMs?.let { (elapsedRealtime() + it).toLong() }

    fun sampleCount(): Int = state.value.sampleCount

    fun positionAt(
        position: Long,
        effectiveAtServerTime: Long?,
        isPlaying: Boolean,
        duration: Long? = null,
    ): Long {
        if (!isPlaying || effectiveAtServerTime == null || effectiveAtServerTime <= 0L) return clamp(position, duration)
        val serverNow = serverTimeNow() ?: return clamp(position, duration)
        return clamp(position + max(0L, serverNow - effectiveAtServerTime), duration)
    }

    fun reset() {
        state.value = State()
    }

    private fun clamp(
        position: Long,
        duration: Long?,
    ): Long = position.coerceIn(0L, duration?.takeIf { it > 0L } ?: Long.MAX_VALUE)

    private companion object {
        const val MAX_SAMPLE_AGE_MS = 5_000L
        const val MAX_ROUND_TRIP_MS = 2_000L
        const val MAX_RTT_INCREASE_MS = 500L
        const val GOOD_SAMPLE_MARGIN_MS = 50L
    }
}
