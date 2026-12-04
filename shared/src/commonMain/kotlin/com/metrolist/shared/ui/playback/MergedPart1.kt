package com.metrolist.shared.ui.playback

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import com.metrolist.shared.api.musicvideo.CounterpartPositionMap
import com.metrolist.shared.cast.CastDevice
import com.metrolist.shared.cast.CastState
import com.metrolist.shared.model.RadioQueueChip
import com.metrolist.shared.model.RepeatMode
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.playlistOccurrenceIdentity
import com.metrolist.shared.playback.MusicQueueEntry
import com.metrolist.shared.playback.MusicQueueState
import com.metrolist.shared.playback.PlaybackSeekSource
import com.metrolist.shared.playback.PlayerSession
import com.metrolist.shared.playback.QUEUE_SOURCE_RECOMMENDED
import com.metrolist.shared.playback.QueueRemoval
import com.metrolist.shared.playback.SleepTimerState
import com.metrolist.shared.settings.MusicVideoQuality
import com.metrolist.shared.youtube.playback.PlaybackResource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

fun Flow<Long>.wholeSecondPosition(): Flow<Long> = map { it / 1_000L * 1_000L }.distinctUntilChanged()

data class PlaybackListState(
    val currentSongId: String?,
    val isPlaying: Boolean,
    val originalQueueItemId: String? = null,
    val currentSongOccurrenceKey: String? = null,
)

fun PlaybackUiState.listState(): PlaybackListState =
    PlaybackListState(
        currentSong?.id,
        isPlaying,
        originalQueueItemId = currentSong?.originalQueueItemId,
        currentSongOccurrenceKey = currentSong?.playlistOccurrenceIdentity(),
    )

fun Flow<PlaybackUiState>.listStates(): Flow<PlaybackListState> = map { it.listState() }.distinctUntilChanged()

enum class PlaybackError {
    STREAM_UNAVAILABLE,
}

data class PlaybackUiState(
    val currentSong: SongItem? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val queue: List<SongItem> = emptyList(),
    val currentQueueIndex: Int = -1,
    val isShuffled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val isLoading: Boolean = false,
    val isReconnecting: Boolean = false,
    val error: PlaybackError? = null,
    val queueTitle: String? = null,
    val queueChips: List<RadioQueueChip> = emptyList(),
    val isQueueLoading: Boolean = false,
    val suggestedTracks: List<SongItem> = emptyList(),
    val sleepTimerState: SleepTimerState = SleepTimerState(),
    val isVideoModeActive: Boolean = false,
    val retimeLyricsOnVideoMode: Boolean = true,
    val isVideoAvailable: Boolean = false,
    val isVideoResolving: Boolean = false,
    val videoPlaybackResource: PlaybackResource? = null,
    val videoPositionMap: CounterpartPositionMap? = null,
    val castState: CastState = CastState(),
    val castDevices: List<CastDevice> = emptyList(),
    val bufferedPositionMs: Long = 0L,
    val isAudioProcessingAvailable: Boolean = true,
    val playbackSpeed: Float = 1f,
    val playbackResource: PlaybackResource? = null,
    val playbackPitch: Float = 1f,
    val isPitchProcessingAvailable: Boolean = true,
) {
    val currentPlaybackResource: PlaybackResource?
        get() = playbackResource?.takeIf { it.videoId == currentSong?.id }

    fun canSkipNext(allowSuggestions: Boolean = true): Boolean =
        currentQueueIndex in queue.indices &&
            (currentQueueIndex < queue.lastIndex || repeatMode == RepeatMode.ALL || (allowSuggestions && suggestedTracks.isNotEmpty()))

    val canSkipPrevious: Boolean
        get() =
            currentQueueIndex in queue.indices &&
                (currentQueueIndex > 0 || positionMs > 3000L || repeatMode == RepeatMode.ALL)
}

interface PlaybackController {
    val state: StateFlow<PlaybackUiState>
    val presentationState: Flow<PlaybackUiState> get() = state
    val wrappedSoundtrackAllowed: Flow<Boolean> get() = flowOf(false)
    val playbackVolume: StateFlow<Float>? get() = null
    val playbackCommandGeneration: Long get() = 0L
    val playbackCommands: Flow<Long> get() = flowOf(0L)
    val listState: Flow<PlaybackListState> get() = state.listStates()
    val canSkipNext: Boolean get() = state.value.canSkipNext()
    val canSkipPrevious: Boolean get() = state.value.canSkipPrevious
    val supportsVideoPlayback: Boolean get() = true
    val supportsCasting: Boolean get() = true
    val explicitPlaybackGeneration: Long get() = 0L
    val playbackReplacementGeneration: Long get() = explicitPlaybackGeneration

    fun reserveExplicitPlaybackGeneration(): Long = 0L

    fun reserveQueueAdditionGeneration(): Long = explicitPlaybackGeneration

    fun currentPositionMs(): Long = state.value.positionMs

    // An empty queue marks a lone song, which Android follows with its radio.
    fun play(
        song: SongItem,
        queue: List<SongItem> = emptyList(),
        songsOnly: Boolean = false,
    )

    fun playAtGeneration(
        expectedGeneration: Long,
        song: SongItem,
        queue: List<SongItem> = emptyList(),
        songsOnly: Boolean = false,
    ) {
        if (explicitPlaybackGeneration == expectedGeneration) play(song, queue, songsOnly)
    }

    fun playQueue(
        songs: List<SongItem>,
        startIndex: Int = 0,
        queueTitle: String? = null,
    ) {
        val song = songs.getOrNull(startIndex) ?: return
        play(song, songs)
    }

    fun playQueueAtGeneration(
        expectedGeneration: Long,
        songs: List<SongItem>,
        startIndex: Int = 0,
        queueTitle: String? = null,
    ) {
        if (explicitPlaybackGeneration == expectedGeneration) playQueue(songs, startIndex, queueTitle)
    }

    fun shuffleQueue(
        songs: List<SongItem>,
        queueTitle: String? = null,
        songsOnly: Boolean = false,
    )

    fun shuffleQueueAtGeneration(
        expectedGeneration: Long,
        songs: List<SongItem>,
        queueTitle: String? = null,
        songsOnly: Boolean = false,
    ) {
        if (explicitPlaybackGeneration == expectedGeneration) shuffleQueue(songs, queueTitle, songsOnly)
    }

    fun togglePlayPause()

    fun seekTo(positionMs: Long)

    fun seekTo(
        positionMs: Long,
        source: PlaybackSeekSource,
    ) {
        source.record(currentPositionMs(), positionMs, state.value.currentSong?.id)
        seekTo(positionMs)
    }

    fun skipToNext()

    fun skipToPrevious()

    fun setPlaybackSpeed(speed: Float)

    fun setPlaybackPitch(pitch: Float) = Unit

    fun startRadio(song: SongItem)

    fun playNext(songs: List<SongItem>)

    fun playNextAtGeneration(
        expectedGeneration: Long,
        songs: List<SongItem>,
    ) {
        if (playbackReplacementGeneration == expectedGeneration) playNext(songs)
    }

    fun addToQueue(songs: List<SongItem>)

    fun addToQueueAtGeneration(
        expectedGeneration: Long,
        songs: List<SongItem>,
    ) {
        if (playbackReplacementGeneration == expectedGeneration) addToQueue(songs)
    }

    fun playQueueIndex(index: Int) {
        val snapshot = state.value
        snapshot.queue.getOrNull(index)?.let { play(it, snapshot.queue) }
    }

    fun playSuggestedTrack(song: SongItem) {
        play(song, state.value.queue + song)
    }

    fun removeQueueItem(index: Int) = Unit

    fun removeQueueItems(indices: Set<Int>): QueueRemoval? = null

    fun restoreQueueItems(removals: List<QueueRemoval>) = Unit

    fun moveQueueItem(
        from: Int,
        to: Int,
    ) = Unit

    fun reorderQueue(order: List<Int>): Boolean = false

    fun selectQueueChip(chipId: String) = Unit

    fun toggleShuffle() = Unit

    fun toggleRepeat() = Unit

    fun startSleepTimer(
        durationMs: Long,
        fadeOut: Boolean,
        finishCurrentSong: Boolean = false,
    ) = Unit

    fun stopSleepTimerAfterCurrentSong(fadeOut: Boolean) = Unit

    fun cancelSleepTimer() = Unit

    fun toggleVideoMode() = Unit

    fun setVideoMode(wantVideo: Boolean) = Unit

    fun reportVideoPlaybackFailure() = setVideoMode(false)

    fun startCastDiscovery() = Unit

    fun stopCastDiscovery() = Unit

    fun castTo(device: CastDevice) = Unit

    fun disconnectCast() = Unit
}

internal fun preferredPlaybackDurationMs(
    metadataSeconds: Long?,
    nativeDurationMs: Long,
): Long {
    metadataSeconds?.takeIf { it > 0L }?.let { return it * 1_000L }
    val milliseconds = nativeDurationMs.coerceAtLeast(0L)
    val remainder = milliseconds % 1_000L
    return if (remainder == 0L) milliseconds else milliseconds + minOf(1_000L - remainder, Long.MAX_VALUE - milliseconds)
}

internal fun isQualifiedLocalPlay(
    playTimeMs: Long,
    thresholdSeconds: Float,
    historyPaused: Boolean,
): Boolean = !historyPaused && playTimeMs >= (thresholdSeconds.coerceAtLeast(0f) * 1_000f).toLong()

val LocalPlaybackController = staticCompositionLocalOf<PlaybackController> { error("No PlaybackController provided") }

class PlaybackControllerPlayerSession(
    private val controller: PlaybackController,
    private val scope: CoroutineScope,
) : PlayerSession {
    private val fieldUpdates = mutableListOf<(PlaybackUiState) -> Unit>()

    private fun <T> derive(select: (PlaybackUiState) -> T): StateFlow<T> {
        val flow = MutableStateFlow(select(controller.state.value))
        fieldUpdates += { flow.value = select(it) }
        return flow.asStateFlow()
    }

    private var pendingRemovals = emptyList<QueueRemoval>()
    private var nextQueueKey = 0L
    private var queuedSongs = emptyList<SongItem>()
    private var queuedEntries = emptyList<MusicQueueEntry>()
    private var nextSuggestionKey = -1L
    private val suggestionKeys = mutableMapOf<String, Long>()

    private fun PlaybackUiState.queuedEntries(): List<MusicQueueEntry> {
        if (queue != queuedSongs) {
            // shortcut: Reordered duplicate songs may swap keys; use backend occurrence IDs to distinguish them.
            val previousKeys = queuedEntries.groupBy({ it.song.id }, { it.key }).mapValues { ArrayDeque(it.value) }
            queuedSongs = queue
            queuedEntries = queue.map { song -> MusicQueueEntry(previousKeys[song.id]?.removeFirstOrNull() ?: nextQueueKey++, song) }
        }
        return queuedEntries
    }

    private fun PlaybackUiState.queueEntries(): List<MusicQueueEntry> {
        val queuedIds = queue.mapTo(mutableSetOf()) { it.id } + listOfNotNull(currentSong?.id)
        val suggestions = suggestedTracks.filterNot { it.id in queuedIds }.distinctBy { it.id }
        suggestionKeys.keys.retainAll(suggestions.mapTo(mutableSetOf()) { it.id })
        return queuedEntries() +
            suggestions.map { song ->
                MusicQueueEntry(
                    suggestionKeys.getOrPut(song.id) { nextSuggestionKey-- },
                    song.copy(queueSourceTitle = QUEUE_SOURCE_RECOMMENDED),
                )
            }
    }

    override val isConnected: StateFlow<Boolean> = MutableStateFlow(true).asStateFlow()
    override val currentSong = derive { it.currentSong }
    override val isPlaying = derive { it.isPlaying }
    override val isReconnecting = derive { it.isReconnecting }
    override val isPlaybackLoading = derive { it.isLoading }
    override val volume: StateFlow<Float> = MutableStateFlow(1f).asStateFlow()
    override val playbackSpeedFlow = derive { it.playbackSpeed }
    override val currentPosition = derive { it.positionMs }
    override val bufferedPosition = derive { it.bufferedPositionMs }
    override val duration = derive { it.durationMs }
    override val progress = derive { if (it.durationMs > 0L) (it.positionMs.toFloat() / it.durationMs).coerceIn(0f, 1f) else 0f }
    override val bufferedProgress =
        derive {
            if (it.durationMs > 0L) {
                (it.bufferedPositionMs.toFloat() / it.durationMs).coerceIn(0f, 1f)
            } else {
                0f
            }
        }
    override val shuffleModeEnabled = derive { it.isShuffled }
    override val repeatMode =
        derive {
            when (it.repeatMode) {
                RepeatMode.OFF -> 0
                RepeatMode.ONE -> 1
                RepeatMode.ALL -> 2
            }
        }
    override val queueSongs = derive { it.queue }
    private var previousQueueState = controller.state.value
    private val mutableQueueState =
        MutableStateFlow(
            MusicQueueState(previousQueueState.queueEntries(), previousQueueState.currentQueueIndex, previousQueueState.queue.size),
        )
    override val queueState = mutableQueueState.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    override val canSkipNext =
        controller.state
            .flatMapLatest { snapshotFlow { controller.canSkipNext } }
            .stateIn(scope, SharingStarted.Eagerly, controller.canSkipNext)
    override val currentMediaItemIndex = derive { it.currentQueueIndex }
    override val isQueueLoading = derive { it.isQueueLoading }
    override val queueTitle = derive { it.queueTitle }
    override val queueChips: StateFlow<List<RadioQueueChip>> = derive { it.queueChips }
    override val isVideoModeActive = derive { it.isVideoModeActive }
    override val retimeLyricsOnVideoMode: Boolean get() = controller.state.value.retimeLyricsOnVideoMode
    override val isVideoModeResolving = derive { it.isVideoResolving }
    override val isVideoViewerVisible: StateFlow<Boolean> = MutableStateFlow(true).asStateFlow()
    override val currentPlaybackResource = derive { it.currentPlaybackResource }
    override val videoPlaybackResource = derive { it.videoPlaybackResource }
    override val sleepTimerState: StateFlow<SleepTimerState> = derive { it.sleepTimerState }
    override val castDevices: StateFlow<List<CastDevice>> = derive { it.castDevices }
    override val castState: StateFlow<CastState> = derive { it.castState }

    init {
        scope.launch {
            controller.state.collect { state ->
                fieldUpdates.forEach { it(state) }
                val previous = previousQueueState
                if (previous.queue != state.queue || previous.suggestedTracks != state.suggestedTracks ||
                    previous.currentSong?.id != state.currentSong?.id || previous.currentQueueIndex != state.currentQueueIndex
                ) {
                    mutableQueueState.value = MusicQueueState(state.queueEntries(), state.currentQueueIndex, state.queue.size)
                }
                previousQueueState = state
            }
        }
    }

    override fun currentPositionMs(): Long = controller.currentPositionMs()

    override fun currentQueueEntry(): MusicQueueEntry? = controller.state.value.let { it.queuedEntries().getOrNull(it.currentQueueIndex) }

    override fun togglePlayPause() = controller.togglePlayPause()

    override fun seekTo(position: Long) = controller.seekTo(position)

    override fun seekTo(
        position: Long,
        source: PlaybackSeekSource,
    ) = controller.seekTo(position, source)

    override fun setVolume(volume: Float) = Unit

    override fun setPlaybackSpeed(speed: Float) = controller.setPlaybackSpeed(speed)

    override fun skipToNext() = controller.skipToNext()

    override fun skipToPrevious() = controller.skipToPrevious()

    override fun skipToQueueEntry(entryKey: Long) {
        val song = queueSong(entryKey) ?: return
        if (entryKey < 0) {
            controller.playSuggestedTrack(song)
        } else {
            controller.playQueueIndex(
                controller.state.value
                    .queuedEntries()
                    .indexOfFirst { it.key == entryKey },
            )
        }
    }

    override fun cycleRepeatMode() = controller.toggleRepeat()

    override fun toggleShuffle() = controller.toggleShuffle()

    override fun startRadio(song: SongItem) = controller.startRadio(song)

    override fun selectQueueChip(chipId: String) = controller.selectQueueChip(chipId)

    override fun addQueueEntry(entryKey: Long) {
        queueSong(entryKey)?.let { controller.addToQueue(listOf(it)) }
    }

    override fun addToQueue(
        song: SongItem,
        playNext: Boolean,
    ) = if (playNext) controller.playNext(listOf(song)) else controller.addToQueue(listOf(song))

    override fun playNextQueueEntry(entryKey: Long) {
        queueSong(entryKey)?.let { controller.playNext(listOf(it)) }
    }

    override fun queueSong(entryKey: Long): SongItem? {
        val state = controller.state.value
        return if (entryKey < 0) {
            state.suggestedTracks.firstOrNull {
                suggestionKeys[it.id] == entryKey && it.id != state.currentSong?.id && state.queue.none { queued -> queued.id == it.id }
            }
        } else {
            state.queuedEntries().firstOrNull { it.key == entryKey }?.song
        }
    }

    override fun queueSongs(entryKeys: Set<Long>): List<SongItem> =
        controller.state.value.let { state ->
            val suggestions = state.suggestedTracks.associateBy { it.id }
            state.queueEntries().filter { it.key in entryKeys }.mapNotNull {
                if (it.key < 0) suggestions[it.song.id] else it.song
            }
        }

    override fun removeQueueEntry(entryKey: Long): QueueRemoval? = removeQueueEntries(setOf(entryKey))

    override fun removeQueueEntries(entryKeys: Set<Long>): QueueRemoval? {
        val indices =
            controller.state.value
                .queuedEntries()
                .withIndex()
                .filter { it.value.key in entryKeys }
                .mapTo(mutableSetOf()) { it.index }
        if (indices.isEmpty()) return null
        return controller.removeQueueItems(indices)?.also { pendingRemovals = pendingRemovals + it }
    }

    override fun pendingQueueRemovals(): List<QueueRemoval> = pendingRemovals

    override fun discardQueueUndo(removals: List<QueueRemoval>) {
        pendingRemovals = pendingRemovals - removals.toSet()
    }

    override fun restoreQueueItems(removals: List<QueueRemoval>) {
        discardQueueUndo(removals)
        controller.restoreQueueItems(removals)
    }

    override fun moveQueueEntry(
        fromEntryKey: Long,
        toEntryKey: Long,
        updatedItem: SongItem?,
    ): Boolean {
        val entries = controller.state.value.queuedEntries()
        val from = entries.indexOfFirst { it.key == fromEntryKey }
        val to = entries.indexOfFirst { it.key == toEntryKey }
        if (from < 0 || to < 0 || from == to) return false
        controller.moveQueueItem(from, to)
        return true
    }

    override fun reorderQueueEntries(entryKeys: List<Long>): Boolean {
        val entries = controller.state.value.queuedEntries()
        if (entryKeys.size != entries.size || entryKeys.toSet() != entries.map { it.key }.toSet()) return false
        val indices = entries.withIndex().associate { it.value.key to it.index }
        val order = entryKeys.map(indices::getValue)
        val currentIndex = controller.state.value.currentQueueIndex
        val suggestions =
            controller.state.value
                .queueEntries()
                .filter { it.key < 0 }
        queuedEntries = entryKeys.map { entries[indices.getValue(it)] }
        queuedSongs = queuedEntries.map { it.song }
        if (!controller.reorderQueue(order)) {
            queuedEntries = entries
            queuedSongs = entries.map { it.song }
            return false
        }
        mutableQueueState.value = MusicQueueState(queuedEntries + suggestions, order.indexOf(currentIndex), queuedEntries.size)
        return true
    }

    override fun onSongDisliked(songId: String) {
        val song = controller.state.value.currentSong
        if (song?.id == songId) skipToNext()
    }

    override fun blockArtist(artistId: String) = Unit

    override fun toggleVideoMode() = controller.toggleVideoMode()

    override fun setVideoMode(wantVideo: Boolean) = controller.setVideoMode(wantVideo)

    override fun changeMusicVideoResolution(quality: MusicVideoQuality) = Unit

    override fun startSleepTimer(
        durationMs: Long,
        fadeOut: Boolean,
        finishCurrentSong: Boolean,
    ) = controller.startSleepTimer(durationMs, fadeOut, finishCurrentSong)

    override fun stopAfterCurrentSong(fadeOut: Boolean) = controller.stopSleepTimerAfterCurrentSong(fadeOut)

    override fun cancelSleepTimer() = controller.cancelSleepTimer()

    override fun startCastDiscovery() = controller.startCastDiscovery()

    override fun stopCastDiscovery() = controller.stopCastDiscovery()

    override fun castTo(device: CastDevice) = controller.castTo(device)

    override fun disconnectCast() = controller.disconnectCast()
}

class PlaybackKeyFocus {
    private val focusedControls = mutableSetOf<Any>()
    private val textInputs = mutableSetOf<Any>()
    val textInputActive: Boolean get() = textInputs.isNotEmpty()
    var keyboardNavigation = false

    val retainsFocus: Boolean get() = textInputActive || focusedControls.isNotEmpty()

    fun setFocused(
        control: Any,
        focused: Boolean,
    ) {
        if (focused) focusedControls.add(control) else focusedControls.remove(control)
    }

    fun setTextInputActive(
        session: Any,
        active: Boolean,
    ) {
        if (active) textInputs.add(session) else textInputs.remove(session)
    }

    fun allowsMediaKeys(backgroundFocused: Boolean): Boolean = !retainsFocus && (backgroundFocused || !keyboardNavigation)
}

val LocalPlaybackKeyFocus = staticCompositionLocalOf<PlaybackKeyFocus?> { null }

@Composable
fun Modifier.retainPlaybackKeyFocus(): Modifier {
    val focus = LocalPlaybackKeyFocus.current ?: return this
    val control = remember { Any() }
    DisposableEffect(focus, control) {
        onDispose { focus.setFocused(control, false) }
    }
    return onFocusChanged { focus.setFocused(control, it.hasFocus) }
}
