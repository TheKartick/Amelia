package com.metrolist.shared.ui.navigation

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Transition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.ProvidedValue
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSerializable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputEventHandler
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.savedstate.compose.serialization.serializers.MutableStateSerializer
import androidx.savedstate.compose.serialization.serializers.SnapshotStateListSerializer
import androidx.savedstate.serialization.SavedStateConfiguration
import com.metrolist.shared.utils.isDesktop
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.modules.SerializersModule
import kotlinx.serialization.modules.polymorphic
import kotlinx.serialization.modules.subclass

val LocalUseDesktopUi = staticCompositionLocalOf { isDesktop }

val DesktopContentMaxWidth = 1200.dp

fun AdaptiveLayout.withPointerInput(hasPointer: Boolean): AdaptiveLayout =
    if (hasPointer && formFactor == AdaptiveFormFactor.TOUCH && widthBreakpoint >= AdaptiveWidthBreakpoint.EXPANDED) {
        copy(formFactor = AdaptiveFormFactor.DESKTOP)
    } else {
        this
    }

class NavigationContainerState {
    val input = NavigationInputState()
    var change by mutableStateOf<NavigationChange?>(null)
        internal set
    internal var pendingPageOrigin: TransformOrigin? = null
    internal var pendingAlbumArtworkSource: String? = null
    private val pageOrigins = mutableMapOf<Screen, TransformOrigin>()
    internal val albumArtworkVisibility = mutableStateMapOf<String, Boolean>()
    internal var pendingPopup: NavigationPopupOrigin? = null

    internal fun takePopupSource(): NavigationPopupOrigin? = pendingPopup.also { pendingPopup = null }

    internal fun navigate(
        change: NavigationChange,
        reuseOrigin: Boolean = false,
    ) {
        input.reset()
        if (change.isPop) {
            val album = change.source as? Screen.Album
            album?.artworkSource?.let { albumArtworkVisibility.remove(albumArtworkKey(album.id, it)) }
        }
        if (!change.isPop && (!reuseOrigin || change.destination !in pageOrigins)) {
            pageOrigins[change.destination] = pendingPageOrigin ?: TransformOrigin.Center
        }
        pendingPageOrigin = null
        pendingAlbumArtworkSource = null
        pendingPopup = null
        this.change = change
    }

    fun pageOrigin(route: Screen?): TransformOrigin = pageOrigins[route] ?: TransformOrigin.Center

    fun pagePattern(
        source: Screen?,
        destination: Screen?,
    ): NavigationPattern = if (destination is Screen.Album) NavigationPattern.Default else navigationPattern(source, destination)

    internal val elementPattern: NavigationPattern
        get() {
            val edge = change ?: return NavigationPattern.Default
            val album = (if (edge.isPop) edge.source else edge.destination) as? Screen.Album ?: return edge.pattern
            val key = album.artworkSource?.let { albumArtworkKey(album.id, it) }
            return edge.pattern.takeIf { key != null && albumArtworkVisibility[key] == true } ?: NavigationPattern.Default
        }
}

val LocalNavigationContainerState = staticCompositionLocalOf<NavigationContainerState?> { null }
val LocalNavigationRoute = staticCompositionLocalOf<Screen?> { null }

@Composable
fun NavigationDestination(
    route: Screen,
    visibility: AnimatedVisibilityScope,
    content: @Composable () -> Unit,
) {
    val input = LocalNavigationContainerState.current?.input
    val settled = visibility.transition.acceptsInput(EnterExitState.Visible)
    CompositionLocalProvider(
        LocalNavVisibilityScope provides visibility,
        LocalNavigationRoute provides route,
        LocalAlbumArtworkSource provides (route as? Screen.Album)?.artworkSource,
    ) {
        Box(Modifier.fillMaxSize().blockInput(!(input?.acceptsInput(settled) ?: settled))) { content() }
    }
}

enum class NavigationPattern { Default, Expressive }

fun navigationPattern(
    source: Screen?,
    destination: Screen?,
): NavigationPattern =
    when {
        destination is Screen.Album && source != null &&
            source != Screen.Library && source != Screen.Downloads && source !is Screen.AutoPlaylist &&
            !(source is Screen.Playlist && source.id.startsWith("LP")) -> NavigationPattern.Expressive

        source is Screen.Artist && destination is Screen.AboutArtist && source.id == destination.id -> NavigationPattern.Expressive

        else -> NavigationPattern.Default
    }

data class NavigationChange(
    val source: Screen,
    val destination: Screen,
    val isPop: Boolean = false,
) {
    val pattern: NavigationPattern
        get() = if (isPop) navigationPattern(destination, source) else navigationPattern(source, destination)
}

internal data class NavigationPopupOrigin(
    val source: NavigationPopupSource,
    val windowBounds: Rect,
    val screenBounds: Rect,
    val shape: Shape,
)

internal class NavigationPopupSource {
    var coordinates: LayoutCoordinates? = null
}

internal fun Modifier.resetPopupSource(state: NavigationContainerState?): Modifier =
    onPreviewKeyEvent {
        if (it.type == KeyEventType.KeyDown) {
            state?.pendingPopup = null
            state?.pendingPageOrigin = null
            state?.pendingAlbumArtworkSource = null
        }
        false
    }.pointerInput(state, block = PopupSourceResetHandler(state))

class PopupSourceResetHandler(
    private val state: NavigationContainerState?,
) : PointerInputEventHandler {
    override suspend fun PointerInputScope.invoke() {
        awaitPointerEventScope {
            while (true) {
                if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) {
                    state?.pendingPopup = null
                    state?.pendingPageOrigin = null
                    state?.pendingAlbumArtworkSource = null
                }
            }
        }
    }
}

@Composable
fun Modifier.navigationPopupSource(shape: Shape = CircleShape): Modifier {
    val state = LocalNavigationContainerState.current ?: return this
    val source = remember { NavigationPopupSource() }

    fun offer() {
        val coordinates = source.coordinates?.takeIf { it.isAttached } ?: return
        val size = coordinates.size.toSize()
        val end = Offset(size.width, size.height)
        val window = Rect(coordinates.localToWindow(Offset.Zero), coordinates.localToWindow(end))
        val screen = Rect(coordinates.localToScreen(Offset.Zero), coordinates.localToScreen(end))
        if (window.isUsable() && screen.isUsable()) state.pendingPopup = NavigationPopupOrigin(source, window, screen, shape)
    }
    return onGloballyPositioned { source.coordinates = it }
        .onPreviewKeyEvent {
            if (it.type == KeyEventType.KeyDown && (it.key == Key.Enter || it.key == Key.Spacebar || it.key == Key.DirectionCenter)) offer()
            false
        }.pointerInput(source, state, shape) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.type == PointerEventType.Press) offer()
                }
            }
        }
}

internal fun Rect.isUsable(): Boolean =
    left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite() && width.isFinite() && height.isFinite() && width > 0f &&
        height > 0f

internal val navigationSavedStateConfiguration =
    SavedStateConfiguration {
        val screenSerializer = Screen.serializer()
        val screenAsNavKeySerializer =
            object : KSerializer<NavKey> {
                override val descriptor = screenSerializer.descriptor

                override fun serialize(
                    encoder: Encoder,
                    value: NavKey,
                ) = screenSerializer.serialize(encoder, value as Screen)

                override fun deserialize(decoder: Decoder): NavKey = screenSerializer.deserialize(decoder)
            }
        serializersModule =
            SerializersModule {
                polymorphic(NavKey::class) {
                    subclass(Screen::class, screenSerializer)
                    subclass(Screen.Home::class, Screen.Home.serializer())
                    subclass(Screen.Library::class, Screen.Library.serializer())
                    subclass(Screen.Search::class, Screen.Search.serializer())
                    subclass(Screen.EasterEgg::class, Screen.EasterEgg.serializer())
                    subclass(Screen.Settings::class, Screen.Settings.serializer())
                    subclass(Screen.SettingsPage::class, Screen.SettingsPage.serializer())
                    subclass(Screen.Statistics::class, Screen.Statistics.serializer())
                    subclass(Screen.Wrapped::class, Screen.Wrapped.serializer())
                    subclass(Screen.StatisticsDetail::class, Screen.StatisticsDetail.serializer())
                    subclass(Screen.Recognition::class, Screen.Recognition.serializer())
                    subclass(Screen.RecognitionHistory::class, Screen.RecognitionHistory.serializer())
                    subclass(Screen.Login::class, Screen.Login.serializer())
                    subclass(Screen.TokenLogin::class, Screen.TokenLogin.serializer())
                    subclass(Screen.SwitchChannel::class, Screen.SwitchChannel.serializer())
                    subclass(Screen.Album::class, Screen.Album.serializer())
                    subclass(Screen.Artist::class, Screen.Artist.serializer())
                    subclass(Screen.AboutArtist::class, Screen.AboutArtist.serializer())
                    subclass(Screen.Playlist::class, Screen.Playlist.serializer())
                    subclass(Screen.Podcast::class, Screen.Podcast.serializer())
                    subclass(Screen.HomeSection::class, Screen.HomeSection.serializer())
                    subclass(Screen.Browse::class, Screen.Browse.serializer())
                    subclass(Screen.Integrations::class, Screen.Integrations.serializer())
                    subclass(Screen.Discord::class, Screen.Discord.serializer())
                    subclass(Screen.LastFm::class, Screen.LastFm.serializer())
                    subclass(Screen.ListenBrainz::class, Screen.ListenBrainz.serializer())
                    subclass(Screen.ListenTogether::class, Screen.ListenTogether.serializer())
                    subclass(Screen.ListenTogetherSettings::class, Screen.ListenTogetherSettings.serializer())
                    subclass(Screen.ListenTogetherServer::class, Screen.ListenTogetherServer.serializer())
                    subclass(Screen.ListenTogetherBlockedUsers::class, Screen.ListenTogetherBlockedUsers.serializer())
                    subclass(Screen.ListenTogetherLogs::class, Screen.ListenTogetherLogs.serializer())
                    subclass(Screen.History::class, Screen.History.serializer())
                    subclass(Screen.AndroidAuto::class, Screen.AndroidAuto.serializer())
                    subclass(Screen.Storage::class, Screen.Storage.serializer())
                    subclass(Screen.BackupRestore::class, Screen.BackupRestore.serializer())
                    subclass(Screen.Updates::class, Screen.Updates.serializer())
                    subclass(Screen.UpdateDetails::class, Screen.UpdateDetails.serializer())
                    subclass(Screen.About::class, Screen.About.serializer())
                    subclass(Screen.Devtools::class, Screen.Devtools.serializer())
                    subclass(Screen.PlaybackBenchmark::class, Screen.PlaybackBenchmark.serializer())
                    subclass(Screen.AutoPlaylist::class, Screen.AutoPlaylist.serializer())
                }
                polymorphicDefaultSerializer(NavKey::class) { route ->
                    if (route is Screen) screenAsNavKeySerializer else null
                }
                polymorphicDefaultDeserializer(NavKey::class) { _ ->
                    screenAsNavKeySerializer
                }
            }
    }

@Composable
fun rememberNavigationState(
    startRoute: Screen,
    topLevelRoutes: Set<Screen>,
    initialDestination: Screen = startRoute,
): NavigationState {
    val topLevelRoute =
        rememberSerializable(
            startRoute,
            topLevelRoutes,
            serializer = MutableStateSerializer(Screen.serializer()),
        ) {
            mutableStateOf(startRoute)
        }
    val backStacks =
        topLevelRoutes.associateWith { key ->
            rememberNavBackStack(
                navigationSavedStateConfiguration,
                *if (key == startRoute && initialDestination != key) arrayOf(key, initialDestination) else arrayOf(key),
            )
        }
    val forwardRoutes =
        rememberSerializable(startRoute, topLevelRoutes, serializer = SnapshotStateListSerializer(ForwardRoute.serializer())) {
            mutableStateListOf<ForwardRoute>()
        }

    return remember(startRoute, topLevelRoutes) {
        NavigationState(
            startRoute = startRoute,
            topLevelRoute = topLevelRoute,
            backStacks = backStacks,
            forwardRoutes = forwardRoutes,
        )
    }
}

@Serializable
data class ForwardRoute(
    val topLevelRoute: Screen,
    val route: Screen,
)

class NavigationState(
    startRoute: Screen,
    topLevelRoute: MutableState<Screen>,
    val backStacks: Map<Screen, NavBackStack<NavKey>>,
    internal val forwardRoutes: SnapshotStateList<ForwardRoute> = mutableStateListOf(),
) {
    val containers = NavigationContainerState()
    var startRoute: Screen by mutableStateOf(startRoute)
    var topLevelRoute: Screen by topLevelRoute

    val currentRoute: Screen
        get() = backStacks.getValue(topLevelRoute).last() as Screen

    val stacksInUse: List<Screen>
        get() = if (topLevelRoute == startRoute) listOf(startRoute) else listOf(startRoute, topLevelRoute)

    internal fun retainedRoutes(root: Screen): List<NavKey> {
        val stack = backStacks.getValue(root)
        return stack +
            forwardRoutes
                .asReversed()
                .filter { it.topLevelRoute == root }
                .map { it.route }
                .filter { it !in stack }
                .distinct()
    }
}

class Navigator(
    val state: NavigationState,
) {
    val canGoBack: Boolean
        get() = state.currentRoute != state.topLevelRoute || state.topLevelRoute != state.startRoute

    val previousRoute: Screen?
        get() {
            val stack = state.backStacks.getValue(state.topLevelRoute)
            return stack.getOrNull(stack.lastIndex - 1) as? Screen
                ?: if (state.topLevelRoute != state.startRoute) state.backStacks.getValue(state.startRoute).last() as Screen else null
        }

    val canGoForward: Boolean
        get() = state.forwardRoutes.isNotEmpty()

    fun navigate(route: Screen) {
        navigate(route, clearForwardRoutes = true)
    }

    fun navigateFrom(
        origin: Screen,
        route: Screen,
    ) {
        if (state.currentRoute == origin) navigate(route)
    }

    fun navigateToRoot(route: Screen) {
        val stack = state.backStacks.getValue(route)
        while (stack.size > 1) stack.removeLastOrNull()
        navigate(route)
    }

    fun goBack(): Boolean {
        if (!canGoBack) return false
        val previous = state.currentRoute
        val currentStack = state.backStacks.getValue(state.topLevelRoute)
        state.forwardRoutes.add(ForwardRoute(state.topLevelRoute, state.currentRoute))

        if (currentStack.last() == state.topLevelRoute) {
            state.topLevelRoute = state.startRoute
        } else {
            currentStack.removeLastOrNull()
        }
        state.containers.navigate(NavigationChange(previous, state.currentRoute, isPop = true))
        return true
    }

    fun goForward(): Boolean {
        val entry = state.forwardRoutes.removeLastOrNull() ?: return false
        navigate(entry.route, clearForwardRoutes = false)
        return true
    }

    private fun navigate(
        requestedRoute: Screen,
        clearForwardRoutes: Boolean,
    ) {
        val previous = state.currentRoute
        val route =
            if (requestedRoute is Screen.Album && navigationPattern(previous, requestedRoute) == NavigationPattern.Expressive) {
                requestedRoute.copy(artworkSource = requestedRoute.artworkSource ?: state.containers.pendingAlbumArtworkSource)
            } else {
                requestedRoute
            }
        if (clearForwardRoutes) state.forwardRoutes.clear()
        if (route in state.backStacks) {
            if (route == state.topLevelRoute) {
                val stack = state.backStacks.getValue(route)
                while (stack.size > 1) stack.removeLastOrNull()
            }
            state.topLevelRoute = route
        } else {
            val stack = state.backStacks[state.topLevelRoute] ?: return
            if (stack.lastOrNull() != route) stack.add(route)
        }
        state.containers.navigate(NavigationChange(previous, state.currentRoute), reuseOrigin = !clearForwardRoutes)
    }
}

val LocalNavigator = staticCompositionLocalOf<Navigator> { error("No Navigator provided") }

@Composable
fun NavigationState.toEntries(
    entryProvider: (NavKey) -> NavEntry<NavKey>,
    entryDecorators: @Composable () -> List<NavEntryDecorator<NavKey>> = { emptyList() },
): List<NavEntry<NavKey>> {
    val decoratedEntries =
        backStacks.mapValues { (root, stack) ->
            key(root) {
                rememberDecoratedNavEntries(
                    backStack = retainedRoutes(root),
                    entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator<NavKey>()) + entryDecorators(),
                    entryProvider = entryProvider,
                ).take(stack.size)
            }
        }

    return stacksInUse.flatMap { decoratedEntries[it].orEmpty() }
}

@OptIn(ExperimentalSharedTransitionApi::class)
val LocalNavSharedTransitionScope = staticCompositionLocalOf<SharedTransitionScope?> { null }

class NavOverlayCoordinates {
    var coordinates: LayoutCoordinates? = null
    var contentCoordinates: LayoutCoordinates? = null

    val radii = mutableStateMapOf<String, Dp>()
}

val LocalNavOverlayCoordinates = staticCompositionLocalOf<NavOverlayCoordinates?> { null }

val LocalNavVisibilityScope = staticCompositionLocalOf<AnimatedVisibilityScope?> { null }

@Immutable
class NavigationMotion internal constructor(
    private val scheme: MotionScheme,
    val enabled: Boolean = true,
) {
    internal val effectsSpec = scheme.fastEffectsSpec<Float>()
    internal val spatialSpec = scheme.fastSpatialSpec<Float>()

    val popupEnter: EnterTransition
        get() = if (enabled) fadeIn(effectsSpec) + scaleIn(spatialSpec, initialScale = 0.8f) else EnterTransition.None
    val popupExit: ExitTransition
        get() = if (enabled) fadeOut(effectsSpec) else ExitTransition.None

    fun transition(
        pattern: NavigationPattern = NavigationPattern.Default,
        isPop: Boolean = false,
        origin: TransformOrigin = TransformOrigin.Center,
    ): ContentTransform =
        if (enabled) {
            val spatial =
                if (pattern ==
                    NavigationPattern.Expressive
                ) {
                    MotionScheme.expressive().defaultSpatialSpec<Float>()
                } else {
                    spatialSpec
                }
            val enterScale = if (pattern == NavigationPattern.Expressive && !isPop) 0.8f else 0.96f
            val exitScale = if (pattern == NavigationPattern.Expressive && isPop) 0.8f else 0.96f
            val pivot = if (pattern == NavigationPattern.Expressive) origin else TransformOrigin.Center
            (scaleIn(spatial, initialScale = enterScale, transformOrigin = pivot) + fadeIn(effectsSpec))
                .togetherWith(scaleOut(spatial, targetScale = exitScale, transformOrigin = pivot) + fadeOut(effectsSpec))
        } else {
            EnterTransition.None togetherWith ExitTransition.None
        }

    fun predictiveBackTransition(
        pattern: NavigationPattern = NavigationPattern.Default,
        origin: TransformOrigin = TransformOrigin.Center,
    ): ContentTransform = transition(pattern, isPop = true, origin = origin)
}

@Composable
fun rememberNavigationMotion(): NavigationMotion {
    val scheme = MaterialTheme.motionScheme
    val scale = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
    return remember(scheme, scale) { NavigationMotion(scheme, scale > 0f) }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun NavSharedTransitionLayout(
    modifier: Modifier = Modifier,
    contentAlignment: Alignment = Alignment.TopStart,
    content: @Composable () -> Unit,
) {
    val parent = LocalNavSharedTransitionScope.current
    val parentOverlay = LocalNavOverlayCoordinates.current
    if (parent != null) {
        Box(modifier.onPlaced { parentOverlay?.contentCoordinates = it }, contentAlignment = contentAlignment) { content() }
        return
    }
    val overlay = remember { NavOverlayCoordinates() }
    SharedTransitionLayout(modifier) {
        CompositionLocalProvider(
            LocalNavSharedTransitionScope provides this,
            LocalNavOverlayCoordinates provides overlay,
        ) {
            Box(
                Modifier.fillMaxSize().resetPopupSource(LocalNavigationContainerState.current).onPlaced { overlay.coordinates = it },
                contentAlignment = contentAlignment,
            ) { content() }
        }
    }
}

@Composable
fun NavigationTransition(
    route: Screen,
    content: @Composable (Screen) -> Unit,
) {
    val savedState = rememberSaveableStateHolder()
    val containers = LocalNavigationContainerState.current
    val navigator = LocalNavigator.current
    NavSharedTransitionLayout {
        PredictiveNavigationContent(
            targetState = route,
            previousState = navigator.previousRoute ?: route,
            backEnabled = navigator.canGoBack,
            onBack = { navigator.goBack() },
            modifier = Modifier.fillMaxSize(),
            isPop = containers?.change?.isPop == true,
            pattern = { source, destination -> containers?.pagePattern(source, destination) ?: navigationPattern(source, destination) },
            origin = { containers?.pageOrigin(it) ?: TransformOrigin.Center },
        ) { destination ->
            NavigationDestination(destination, this) {
                savedState.SaveableStateProvider(destination.toString()) { content(destination) }
            }
        }
    }
}

@Composable
fun NavigationContentProvider(
    vararg values: ProvidedValue<*>,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(*values) { NavSharedTransitionLayout(content = content) }
}

val LocalRootContentActive = compositionLocalOf { true }

val LocalContentObscured = compositionLocalOf { false }

class NavigationInputState {
    private var backInProgress by mutableStateOf(false)

    fun reset() {
        backInProgress = false
    }

    fun beginBack() {
        backInProgress = true
    }

    fun cancelBack() = reset()

    fun acceptsInput(transitionSettled: Boolean): Boolean = !backInProgress && transitionSettled
}

internal fun <T> transitionAcceptsInput(
    current: T,
    target: T,
    visible: T,
    running: Boolean,
    parentSettled: Boolean? = null,
): Boolean = target == visible && (parentSettled ?: (current == visible && !running))

fun <T> Transition<T>.acceptsInput(visible: T): Boolean {
    var parent = parentTransition
    while (parent?.parentTransition != null) parent = parent.parentTransition
    val parentSettled = parent?.let { it.currentState == it.targetState && !it.isSeeking }
    return transitionAcceptsInput(currentState, targetState, visible, isRunning, parentSettled)
}

fun Modifier.blockInput(blocked: Boolean): Modifier =
    then(if (blocked) Modifier.clearAndSetSemantics {} else Modifier)
        .onPreviewKeyEvent { blocked }
        .pointerInput(blocked) {
            if (blocked) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }
        }
