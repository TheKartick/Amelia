package com.metrolist.shared.ui.menu

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.DropdownMenuPopupPositionProvider
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.MenuItemShapes
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntRect
import com.metrolist.shared.api.playlistSongs
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.deleteUploadedSong
import com.metrolist.shared.db.entities.SpeedDialItem
import com.metrolist.shared.db.refreshStoredPlaylist
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.action_cannot_be_undone
import com.metrolist.shared.generated.resources.add_to_playlist
import com.metrolist.shared.generated.resources.adjust_audio_equalizer
import com.metrolist.shared.generated.resources.album_save_to_account
import com.metrolist.shared.generated.resources.album_saved_to_account
import com.metrolist.shared.generated.resources.allow_song_to_be_liked_again
import com.metrolist.shared.generated.resources.block_artist
import com.metrolist.shared.generated.resources.blocked_artists
import com.metrolist.shared.generated.resources.blocked_songs
import com.metrolist.shared.generated.resources.cancel
import com.metrolist.shared.generated.resources.content_undo_hint
import com.metrolist.shared.generated.resources.content_undo_path
import com.metrolist.shared.generated.resources.delete
import com.metrolist.shared.generated.resources.delete_failed
import com.metrolist.shared.generated.resources.delete_upload
import com.metrolist.shared.generated.resources.delete_upload_question
import com.metrolist.shared.generated.resources.dislike_song
import com.metrolist.shared.generated.resources.dislike_this_song_on_youtube_music
import com.metrolist.shared.generated.resources.equalizer
import com.metrolist.shared.generated.resources.error_occurred
import com.metrolist.shared.generated.resources.hidden_from_home
import com.metrolist.shared.generated.resources.hidden_home_items
import com.metrolist.shared.generated.resources.hidden_playlists
import com.metrolist.shared.generated.resources.listen_together
import com.metrolist.shared.generated.resources.listen_together_blocked_users
import com.metrolist.shared.generated.resources.ok
import com.metrolist.shared.generated.resources.playback_speed
import com.metrolist.shared.generated.resources.privacy_settings_title
import com.metrolist.shared.generated.resources.remove_dislike
import com.metrolist.shared.generated.resources.settings
import com.metrolist.shared.generated.resources.share
import com.metrolist.shared.generated.resources.shortcut_open_settings
import com.metrolist.shared.generated.resources.start_radio
import com.metrolist.shared.generated.resources.suggest_to_host
import com.metrolist.shared.generated.resources.sync_playlist
import com.metrolist.shared.generated.resources.tempo_and_pitch
import com.metrolist.shared.generated.resources.undo
import com.metrolist.shared.generated.resources.view_album
import com.metrolist.shared.generated.resources.view_podcast
import com.metrolist.shared.model.AlbumItem
import com.metrolist.shared.model.ArtistItem
import com.metrolist.shared.model.EpisodeItem
import com.metrolist.shared.model.PlaylistItem
import com.metrolist.shared.model.PodcastItem
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.YTItem
import com.metrolist.shared.model.isSyncablePlaylistId
import com.metrolist.shared.model.isUploadedType
import com.metrolist.shared.model.speedDialItemId
import com.metrolist.shared.model.toSongItem
import com.metrolist.shared.settings.ContentUndoHints
import com.metrolist.shared.settings.ContentUndoPage
import com.metrolist.shared.settings.HiddenHomeItems
import com.metrolist.shared.state.AlbumLikeState
import com.metrolist.shared.state.AlbumLikeToggleAlreadyInProgressException
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.state.saveBookmarkedAlbum
import com.metrolist.shared.ui.LocalIsTv
import com.metrolist.shared.ui.components.AlertDialog
import com.metrolist.shared.ui.components.PlayerMenuAction
import com.metrolist.shared.ui.components.PopupContent
import com.metrolist.shared.ui.components.PopupVisibility
import com.metrolist.shared.ui.components.Scrollbar
import com.metrolist.shared.ui.haptics.HapticEvent
import com.metrolist.shared.ui.haptics.rememberMetrolistHaptics
import com.metrolist.shared.ui.icons.MetrolistIcons
import com.metrolist.shared.ui.navigation.LocalNavigationContainerState
import com.metrolist.shared.ui.navigation.blockInput
import com.metrolist.shared.ui.navigation.navigationPopupSource
import com.metrolist.shared.ui.playback.PlaybackController
import com.metrolist.shared.ui.settings.SettingsPageId
import com.metrolist.shared.ui.theme.ComponentShapes
import com.metrolist.shared.ui.tv.RequestTvFocus
import com.metrolist.shared.ui.tv.tvFocusHighlight
import com.metrolist.shared.ui.utils.verticalScrollWithDrag
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import org.koin.mp.KoinPlatform

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun rememberAlbumSaveToAccountAction(albumId: String): PlayerMenuAction? {
    val bookmarked by remember(albumId) { AlbumLikeState.albumLiked(albumId) }.collectAsState(false)
    val repository = GlobalYouTubeRepository.instance
    val scope = rememberCoroutineScope()
    var saving by remember(albumId) { mutableStateOf(false) }
    var succeeded by remember(albumId) { mutableStateOf<Boolean?>(null) }
    val label = stringResource(Res.string.album_save_to_account)
    PopupContent(succeeded) { success ->
        AlertDialog(
            onDismissRequest = { succeeded = null },
            title = { Text(label) },
            text = { Text(stringResource(if (success) Res.string.album_saved_to_account else Res.string.error_occurred)) },
            confirmButton = {
                TextButton(onClick = { succeeded = null }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(Res.string.ok))
                }
            },
        )
    }
    if (!bookmarked || !repository.canManagePlaylists()) return null
    return PlayerMenuAction(
        icon = MetrolistIcons.Outlined.CloudUpload,
        title = label,
        isLoading = saving,
        enabled = !saving,
        onClick = {
            if (!saving) {
                saving = true
                scope.launch {
                    try {
                        KoinPlatform.getKoin().get<MusicDatabase>().saveBookmarkedAlbum(albumId, repository)
                        succeeded = true
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        succeeded = false
                    } finally {
                        saving = false
                    }
                }
            }
        },
    )
}

val ContentUndoPage.settingsPage: SettingsPageId?
    get() =
        when (this) {
            ContentUndoPage.HIDDEN_LIBRARY_ITEMS -> SettingsPageId.HIDDEN_LIBRARY_ITEMS
            ContentUndoPage.HIDDEN_HOME_ITEMS -> SettingsPageId.HIDDEN_HOME_ITEMS
            ContentUndoPage.BLOCKED_ARTISTS -> SettingsPageId.BLOCKED_ARTISTS
            ContentUndoPage.BLOCKED_SONGS -> SettingsPageId.BLOCKED_SONGS
            ContentUndoPage.BLOCKED_USERS -> null
        }

@Composable
fun ContentUndoHintsSnackbar(
    snackbarHostState: SnackbarHostState,
    onOpen: (ContentUndoPage) -> Unit,
) {
    val currentOnOpen = rememberUpdatedState(onOpen)
    val currentHint = snackbarHostState.currentSnackbarData?.visuals as? ContentUndoHintVisuals
    LaunchedEffect(currentHint) {
        currentHint?.let { ContentUndoHints.markShown(it.page) }
    }
    LaunchedEffect(snackbarHostState) {
        ContentUndoHints.pending.map { it.firstOrNull() }.distinctUntilChanged().collect { page ->
            if (page == null) return@collect
            val title =
                getString(
                    when (page) {
                        ContentUndoPage.HIDDEN_LIBRARY_ITEMS -> Res.string.hidden_playlists
                        ContentUndoPage.HIDDEN_HOME_ITEMS -> Res.string.hidden_home_items
                        ContentUndoPage.BLOCKED_ARTISTS -> Res.string.blocked_artists
                        ContentUndoPage.BLOCKED_SONGS -> Res.string.blocked_songs
                        ContentUndoPage.BLOCKED_USERS -> Res.string.listen_together_blocked_users
                    },
                )
            val path =
                getString(
                    Res.string.content_undo_path,
                    getString(if (page == ContentUndoPage.BLOCKED_USERS) Res.string.listen_together else Res.string.settings),
                    getString(if (page == ContentUndoPage.BLOCKED_USERS) Res.string.settings else Res.string.privacy_settings_title),
                    title,
                )
            val result =
                snackbarHostState.showSnackbar(
                    ContentUndoHintVisuals(
                        page = page,
                        message = getString(Res.string.content_undo_hint, path),
                        actionLabel = getString(Res.string.shortcut_open_settings),
                    ),
                )
            ContentUndoHints.markShown(page)
            if (result == SnackbarResult.ActionPerformed) currentOnOpen.value(page)
        }
    }
}

internal data class ContentUndoHintVisuals(
    val page: ContentUndoPage,
    override val message: String,
    override val actionLabel: String,
) : SnackbarVisuals {
    override val duration = SnackbarDuration.Long
    override val withDismissAction = true
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun rememberDeleteUploadAction(
    song: SongItem,
    database: MusicDatabase,
    onDismiss: () -> Unit,
): PlayerMenuAction? {
    val stored by remember(database, song.id) { database.dao().song(song.id) }.collectAsState(null)
    val repository = GlobalYouTubeRepository.instance
    if (song.isLocal || stored?.song?.isLocal == true ||
        (
            !song.isUploaded && song.uploadEntityId == null && !isUploadedType(song.musicVideoType) &&
                stored?.song?.isUploaded != true && stored?.song?.uploadEntityId == null
        ) || !repository.canManagePlaylists()
    ) {
        return null
    }
    val scope = rememberCoroutineScope()
    var confirming by remember(song.id) { mutableStateOf(false) }
    var deleting by remember(song.id) { mutableStateOf(false) }
    var failed by remember(song.id) { mutableStateOf(false) }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { if (!deleting) confirming = false },
            title = { Text(stringResource(Res.string.delete_upload_question)) },
            text = { Text(stringResource(if (failed) Res.string.delete_failed else Res.string.action_cannot_be_undone)) },
            confirmButton = {
                TextButton(
                    enabled = !deleting,
                    shapes = ButtonDefaults.shapes(),
                    onClick = {
                        deleting = true
                        scope.launch {
                            try {
                                if (database.deleteUploadedSong(song, repository)) {
                                    confirming = false
                                    onDismiss()
                                } else {
                                    failed = true
                                }
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                failed = true
                            } finally {
                                deleting = false
                            }
                        }
                    },
                ) { Text(stringResource(Res.string.delete)) }
            },
            dismissButton = {
                TextButton(enabled = !deleting, onClick = { confirming = false }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(Res.string.cancel))
                }
            },
        )
    }
    return PlayerMenuAction(MetrolistIcons.Outlined.Delete, stringResource(Res.string.delete_upload)) {
        failed = false
        confirming = true
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun DesktopDropdownMenu(
    expanded: Boolean,
    offset: DpOffset,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sidePlacementWidth: Dp? = null,
    tonalElevation: Dp = MenuDefaults.TonalElevation,
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    val windowSize = LocalWindowInfo.current.containerSize
    val navigation = LocalNavigationContainerState.current
    val anchor = remember { DesktopMenuAnchor() }
    anchor.update(expanded, navigation?.pendingPopup?.windowBounds?.roundToIntRect())
    val cursor = with(density) { if (offset == DpOffset.Zero) null else IntOffset(offset.x.roundToPx(), offset.y.roundToPx()) }
    val gap = with(density) { 8.dp.roundToPx() }
    val sideWidth = with(density) { sidePlacementWidth?.roundToPx() }
    val position = remember(cursor, anchor.bounds, gap, sideWidth) { DesktopMenuPositionProvider(cursor, anchor.bounds, gap, sideWidth) }
    val availableHeight = with(density) { position.availableHeight(windowSize).toDp() }
    val maxHeight = if (sideWidth == null) availableHeight.coerceAtMost(720.dp) else availableHeight

    DropdownMenuPopup(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        popupPositionProvider = position,
    ) {
        Surface(
            shape = ComponentShapes.MenuExteriorShape,
            color = MenuDefaults.containerColor,
            tonalElevation = tonalElevation,
            shadowElevation = MenuDefaults.ShadowElevation,
        ) {
            Column(
                modifier =
                    modifier
                        .blockInput(!expanded)
                        .widthIn(min = 200.dp, max = 400.dp)
                        .heightIn(max = maxHeight)
                        .verticalScrollWithDrag(rememberScrollState())
                        .padding(vertical = 8.dp),
                content = content,
            )
        }
    }
}

internal class DesktopMenuAnchor {
    private var wasExpanded = false
    var bounds: IntRect? = null
        private set

    fun update(
        expanded: Boolean,
        source: IntRect?,
    ) {
        if (expanded && !wasExpanded) bounds = source
        wasExpanded = expanded
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal class DesktopMenuPositionProvider(
    private val cursor: IntOffset?,
    private val buttonBounds: IntRect?,
    private val gap: Int,
    private val sidePlacementWidth: Int? = null,
) : DropdownMenuPopupPositionProvider {
    override var transformOrigin by mutableStateOf(TransformOrigin.Center)
        private set

    fun availableHeight(windowSize: IntSize): Int =
        if (cursor == null && buttonBounds != null && !fitsBesideButton(windowSize, sidePlacementWidth)) {
            max(buttonBounds.top - gap, windowSize.height - buttonBounds.bottom - gap).coerceIn(0, windowSize.height)
        } else {
            windowSize.height
        }

    private fun fitsBesideButton(
        windowSize: IntSize,
        width: Int?,
    ): Boolean =
        cursor == null && buttonBounds != null && width != null &&
            (buttonBounds.right + gap + width <= windowSize.width || buttonBounds.left - gap - width >= 0)

    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val anchor = buttonBounds ?: anchorBounds
        val maxX = (windowSize.width - popupContentSize.width).coerceAtLeast(0)
        val maxY = (windowSize.height - popupContentSize.height).coerceAtLeast(0)
        val besideButton = sidePlacementWidth != null && fitsBesideButton(windowSize, popupContentSize.width)
        val x =
            (
                if (cursor != null) {
                    if (cursor.x + popupContentSize.width <= windowSize.width) cursor.x else cursor.x - popupContentSize.width
                } else if (besideButton) {
                    val right = anchor.right + gap
                    val left = anchor.left - gap - popupContentSize.width
                    if (layoutDirection == LayoutDirection.Ltr) {
                        if (right + popupContentSize.width <= windowSize.width) right else left
                    } else {
                        if (left >= 0) left else right
                    }
                } else if (layoutDirection == LayoutDirection.Ltr) {
                    anchor.right - popupContentSize.width
                } else {
                    anchor.left
                }
            ).coerceIn(0, maxX)
        val y =
            (
                if (cursor != null) {
                    if (cursor.y + popupContentSize.height <= windowSize.height) cursor.y else cursor.y - popupContentSize.height
                } else if (besideButton) {
                    anchor.top
                } else if (anchor.bottom + gap + popupContentSize.height <= windowSize.height) {
                    anchor.bottom + gap
                } else {
                    anchor.top - gap - popupContentSize.height
                }
            ).coerceIn(0, maxY)
        val pivot = cursor ?: anchor.center
        transformOrigin =
            TransformOrigin(
                if (popupContentSize.width == 0) 0f else ((pivot.x - x).toFloat() / popupContentSize.width).coerceIn(0f, 1f),
                if (popupContentSize.height == 0) 0f else ((pivot.y - y).toFloat() / popupContentSize.height).coerceIn(0f, 1f),
            )
        return IntOffset(x, y)
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun <T> BoxScope.ExpressiveSelectionMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    options: List<T>,
    selectedOption: T?,
    onOptionSelected: (T) -> Unit,
    optionLabel: @Composable (T) -> String,
    anchorOffset: IntOffset = IntOffset.Zero,
    optionIcon: (@Composable (T) -> Unit)? = null,
    optionSupportingText: (@Composable (T) -> String?)? = null,
    optionEnabled: (T) -> Boolean = { true },
) {
    val haptic = rememberMetrolistHaptics()
    Box(
        Modifier.matchParentSize().layout { measurable, constraints ->
            val placeable = measurable.measure(Constraints())
            layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(anchorOffset.x, anchorOffset.y) }
        },
    ) {
        DropdownMenuPopup(expanded = expanded, onDismissRequest = onDismissRequest) {
            val scrollState = rememberScrollState()
            Box {
                DropdownMenuGroup(
                    shapes = MenuDefaults.groupShape(0, 1),
                    modifier = Modifier.heightIn(max = 480.dp).verticalScrollWithDrag(scrollState),
                ) {
                    options.forEachIndexed { index, option ->
                        val shapes = groupedMenuItemShapes(index, options.size)
                        val onClick = {
                            haptic.perform(HapticEvent.PRESS)
                            onOptionSelected(option)
                            onDismissRequest()
                        }
                        val text: @Composable () -> Unit = { Text(optionLabel(option)) }
                        val leadingIcon: (@Composable () -> Unit)? = optionIcon?.let { { it(option) } }
                        val supportingText: (@Composable () -> Unit)? = optionSupportingText?.invoke(option)?.let { { Text(it) } }
                        val focusRequester = remember { FocusRequester() }
                        val initiallyFocused = if (selectedOption == null) index == 0 else option == selectedOption
                        if (initiallyFocused) RequestTvFocus(focusRequester)
                        val itemModifier =
                            Modifier.focusRequester(focusRequester).tvFocusHighlight(
                                shape = if (option == selectedOption) shapes.selectedShape else shapes.shape,
                                scale = 1f,
                            )
                        if (selectedOption == null) {
                            DropdownMenuItem(
                                onClick = onClick,
                                text = text,
                                shape = shapes.shape,
                                modifier = itemModifier,
                                leadingIcon = leadingIcon,
                                supportingText = supportingText,
                                enabled = optionEnabled(option),
                            )
                        } else {
                            SelectableDropdownMenuItem(
                                selected = option == selectedOption,
                                onClick = onClick,
                                text = text,
                                shapes = shapes,
                                modifier = itemModifier,
                                leadingIcon = leadingIcon,
                                supportingText = supportingText,
                                enabled = optionEnabled(option),
                                selectedLeadingIcon = {
                                    Icon(
                                        MetrolistIcons.Filled.Check,
                                        contentDescription = null,
                                        modifier = Modifier.size(MenuDefaults.LeadingIconSize),
                                    )
                                },
                            )
                        }
                    }
                }
                if (scrollState.maxValue in 1 until Int.MAX_VALUE) {
                    Box(Modifier.matchParentSize()) {
                        Scrollbar(
                            state = scrollState,
                            modifier = Modifier.align(Alignment.CenterEnd).padding(vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

fun Modifier.trackPressPosition(onPress: (Offset) -> Unit): Modifier =
    composed {
        val currentOnPress by rememberUpdatedState(onPress)
        navigationPopupSource().pointerInput(Unit) {
            awaitEachGesture {
                currentOnPress(awaitFirstDown(requireUnconsumed = false).position)
            }
        }
    }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun groupedMenuItemShapes(
    index: Int,
    count: Int,
    groupIndex: Int = 0,
    groupCount: Int = 1,
): MenuItemShapes {
    val shapes = MenuDefaults.itemShape(index, count)
    val group = MenuDefaults.groupShape(groupIndex, groupCount).shape
    return shapes.copy(shape = matchMenuGroupCorners(shapes.shape, group, index, count))
}

internal fun matchMenuGroupCorners(
    item: Shape,
    group: Shape,
    index: Int,
    count: Int,
): Shape {
    if (item !is CornerBasedShape || group !is CornerBasedShape) return item
    return item.copy(
        topStart = if (index == 0) group.topStart else item.topStart,
        topEnd = if (index == 0) group.topEnd else item.topEnd,
        bottomStart = if (index == count - 1) group.bottomStart else item.bottomStart,
        bottomEnd = if (index == count - 1) group.bottomEnd else item.bottomEnd,
    )
}

@Composable
fun HiddenHomeItemsSnackbar(snackbarHostState: SnackbarHostState) {
    LaunchedEffect(snackbarHostState) {
        HiddenHomeItems.hidden.collectLatest { item ->
            if (snackbarHostState.currentSnackbarData?.visuals !is ContentUndoHintVisuals) {
                snackbarHostState.currentSnackbarData?.dismiss()
            }
            val result =
                snackbarHostState.showSnackbar(
                    message = getString(Res.string.hidden_from_home, item.title),
                    actionLabel = getString(Res.string.undo),
                    duration = SnackbarDuration.Short,
                )
            if (result == SnackbarResult.ActionPerformed) HiddenHomeItems.restore(item.key)
        }
    }
}

suspend fun loadMediaItemSongs(item: YTItem): List<SongItem> {
    val repository = GlobalYouTubeRepository.instance
    return when (item) {
        is SongItem -> {
            listOf(item)
        }

        is EpisodeItem -> {
            listOf(item.toSongItem())
        }

        is AlbumItem -> {
            repository.getAlbum(item.id)?.songs.orEmpty()
        }

        is ArtistItem -> {
            repository.getArtistSongs(item.id)
        }

        is PlaylistItem -> {
            repository.getPlaylist(item.id).playlistSongs()
        }

        is PodcastItem -> {
            // Every page, so playback covers the whole podcast and can start from its first episode.
            buildList {
                repository.getPodcastPages(item.id).collect { page -> page.episodes.mapTo(this) { it.toSongItem(page.podcast.title) } }
            }
        }

        else -> {
            emptyList()
        }
    }
}

/** Adds [album] to the library or removes it; [onError] runs when the change fails. */
suspend fun toggleAlbumInLibrary(
    album: AlbumItem,
    inLibrary: Boolean,
    onError: () -> Unit,
) {
    val songs =
        try {
            // Removal keeps the stored album row, so only adding needs the tracklist.
            if (inLibrary) emptyList() else GlobalYouTubeRepository.instance.getAlbum(album.id)?.songs
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    if (songs == null) {
        onError()
        return
    }
    AlbumLikeState.toggleAlbumLike(album, songs) { result ->
        if (result.isFailure && result.exceptionOrNull() !is AlbumLikeToggleAlreadyInProgressException) onError()
    }
}

class MediaMenuPlaybackActions(
    private val item: YTItem,
    private val playback: PlaybackController,
    private val withSongs: ((List<SongItem>) -> Unit) -> Unit,
    private val resetArtistShuffle: Boolean = false,
) {
    fun play() = withSongs { songs -> play(songs.filterNot { it.isUnavailable }, shuffle = false) }

    fun shuffle() = withSongs { songs -> play(songs.filterNot { it.isUnavailable }, shuffle = true) }

    // Podcast episodes load newest first.
    fun playOldestFirst() = withSongs { songs -> play(songs.filterNot { it.isUnavailable }.asReversed(), shuffle = false) }

    fun playNext() = withSongs { songs -> songs.filterNot { it.isUnavailable }.takeIf { it.isNotEmpty() }?.let(playback::playNext) }

    fun addToQueue() = withSongs { songs -> songs.filterNot { it.isUnavailable }.takeIf { it.isNotEmpty() }?.let(playback::addToQueue) }

    private fun play(
        songs: List<SongItem>,
        shuffle: Boolean,
    ) {
        if (songs.isEmpty()) return
        val songsOnly = item is ArtistItem
        if (!shuffle && songsOnly && resetArtistShuffle && playback.state.value.isShuffled) playback.toggleShuffle()
        if (shuffle) {
            playback.shuffleQueue(songs, songsOnly = songsOnly)
        } else if (item is AlbumItem) {
            playback.playQueue(songs)
        } else {
            playback.play(songs.first(), songs, songsOnly = songsOnly)
        }
    }
}

internal suspend fun withMediaMenuSongs(
    resolveSongs: suspend () -> List<SongItem>,
    action: (List<SongItem>) -> Unit,
) {
    val songs =
        try {
            resolveSongs()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return
        }
    if (songs.isNotEmpty()) action(songs)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun rememberPlaylistSyncAction(
    playlist: PlaylistItem,
    onDismiss: () -> Unit,
): PlayerMenuAction? {
    if (playlist.isLocal || !playlist.id.isSyncablePlaylistId()) return null
    val scope = rememberCoroutineScope()
    var syncing by remember(playlist.id) { mutableStateOf(false) }
    var failed by remember(playlist.id) { mutableStateOf(false) }
    val label = stringResource(Res.string.sync_playlist)
    PopupVisibility(failed) {
        AlertDialog(
            onDismissRequest = { failed = false },
            title = { Text(label) },
            text = { Text(stringResource(Res.string.error_occurred)) },
            confirmButton = {
                TextButton(onClick = { failed = false }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(Res.string.ok))
                }
            },
        )
    }
    return PlayerMenuAction(
        icon = MetrolistIcons.Outlined.Sync,
        title = label,
        isLoading = syncing,
        enabled = !syncing,
        onClick = {
            if (!syncing) {
                syncing = true
                scope.launch {
                    try {
                        withContext(Dispatchers.Default) {
                            KoinPlatform.getKoin().get<MusicDatabase>().refreshStoredPlaylist(GlobalYouTubeRepository.instance, playlist.id)
                        }
                        onDismiss()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        failed = true
                    } finally {
                        syncing = false
                    }
                }
            }
        },
    )
}

@Composable
fun rememberSongWithAlbum(song: SongItem): SongItem {
    var album by remember(song.id, song.album) { mutableStateOf(song.album) }
    LaunchedEffect(song.id, song.album) {
        album = GlobalYouTubeRepository.instance.resolveSongAlbum(song)
    }
    return if (album == song.album) song else song.copy(album = album)
}

internal class SongEditor(
    private val scope: CoroutineScope,
    title: String,
    artist: String,
    private val save: suspend (String?, String?) -> Unit,
    private val onSaved: () -> Unit,
    private val onDismiss: () -> Unit,
    private val reset: (suspend () -> Unit)? = null,
) {
    private val initialTitle = title.trim()
    private val initialArtist = artist.trim()
    val title = TextFieldState(title)
    val artist = TextFieldState(artist)
    var busy by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    fun dismiss() {
        if (!busy) onDismiss()
    }

    fun confirm() {
        val requestedTitle = title.text.toString().trim()
        val requestedArtist = artist.text.toString().trim()
        if (busy || requestedTitle.isEmpty() || requestedArtist.isEmpty()) return
        val changedTitle = requestedTitle.takeUnless { it == initialTitle }
        val changedArtist = requestedArtist.takeUnless { it == initialArtist }
        submit {
            if (changedTitle != null || changedArtist != null) save(changedTitle, changedArtist)
        }
    }

    fun reset() {
        val action = reset ?: return
        if (!busy) submit(action)
    }

    private fun submit(action: suspend () -> Unit) {
        busy = true
        failed = false
        scope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                failed = true
                return@launch
            } finally {
                busy = false
            }
            onSaved()
        }
    }
}

@Composable
fun songPrimaryActions(
    onDismiss: () -> Unit,
    isGuest: Boolean = false,
    onStartRadio: (() -> Unit)? = null,
    onAddToPlaylist: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onAltShare: (() -> Unit)? = null,
    playbackEnabled: Boolean = true,
): List<PlayerMenuAction> =
    listOfNotNull(
        onStartRadio?.takeUnless { isGuest }?.let {
            action(MetrolistIcons.Outlined.Sensors, stringResource(Res.string.start_radio), onDismiss, it).copy(enabled = playbackEnabled)
        },
        onAddToPlaylist?.let {
            PlayerMenuAction(MetrolistIcons.AutoMirrored.Outlined.PlaylistAdd, stringResource(Res.string.add_to_playlist), onClick = it)
        },
        onShare?.takeUnless { LocalIsTv.current }?.let {
            action(MetrolistIcons.Outlined.Share, stringResource(Res.string.share), onDismiss, it, onLongClick = onAltShare)
        },
    )

@Composable
fun dislikeMenuAction(
    isDisliked: Boolean,
    onDismiss: () -> Unit,
    onDislike: (() -> Unit)?,
    showDescription: Boolean = false,
): PlayerMenuAction? =
    onDislike?.let {
        action(
            if (isDisliked) MetrolistIcons.Filled.ThumbDown else MetrolistIcons.Outlined.ThumbDown,
            stringResource(if (isDisliked) Res.string.remove_dislike else Res.string.dislike_song),
            onDismiss,
            it,
            description =
                if (showDescription) {
                    stringResource(
                        if (isDisliked) Res.string.allow_song_to_be_liked_again else Res.string.dislike_this_song_on_youtube_music,
                    )
                } else {
                    null
                },
        )
    }

@Composable
fun blockArtistMenuAction(
    onDismiss: () -> Unit,
    onBlockArtist: (() -> Unit)?,
    description: String? = null,
): PlayerMenuAction? =
    onBlockArtist?.let {
        action(MetrolistIcons.Outlined.Block, stringResource(Res.string.block_artist), onDismiss, it, description)
    }

@Composable
fun albumNavigationMenuAction(
    onDismiss: () -> Unit,
    onGoToAlbum: (() -> Unit)?,
    description: String? = null,
    isPodcast: Boolean = false,
): PlayerMenuAction? =
    onGoToAlbum?.let {
        action(
            MetrolistIcons.Outlined.Album,
            stringResource(if (isPodcast) Res.string.view_podcast else Res.string.view_album),
            onDismiss,
            it,
            description,
        )
    }

@Composable
fun suggestToHostMenuAction(
    onDismiss: () -> Unit,
    onSuggest: () -> Unit,
): PlayerMenuAction =
    action(MetrolistIcons.AutoMirrored.Outlined.QueueMusic, stringResource(Res.string.suggest_to_host), onDismiss, onSuggest)

@Composable
fun equalizerMenuAction(
    onOpen: () -> Unit,
    showDescription: Boolean = true,
): PlayerMenuAction =
    PlayerMenuAction(
        MetrolistIcons.Outlined.BarChart,
        stringResource(Res.string.equalizer),
        if (showDescription) stringResource(Res.string.adjust_audio_equalizer) else null,
        onClick = onOpen,
    )

@Composable
fun tempoPitchMenuAction(
    varispeed: Boolean,
    onOpen: () -> Unit,
): PlayerMenuAction =
    PlayerMenuAction(
        MetrolistIcons.Outlined.Tune,
        stringResource(if (varispeed) Res.string.playback_speed else Res.string.tempo_and_pitch),
        onClick = onOpen,
    )

class SpeedDialToggle(
    val isPinned: Boolean,
    scope: CoroutineScope,
    write: suspend () -> Unit,
) {
    val toggle: () -> Unit = {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) { write() }
        }
    }
}

@Composable
fun rememberSpeedDialToggle(
    item: YTItem,
    database: MusicDatabase,
): SpeedDialToggle {
    val dao = remember(database) { database.speedDialDao() }
    val pinnedItems by remember(dao) { dao.getAll() }.collectAsState(emptyList())
    val scope = rememberCoroutineScope()
    val isPinned = pinnedItems.any { speedDialItemId(it.id) == speedDialItemId(item.id) }
    return remember(item, isPinned, dao, scope) {
        SpeedDialToggle(isPinned, scope) {
            if (isPinned) dao.unpin(item.id) else dao.pin(SpeedDialItem.fromYTItem(item))
        }
    }
}
