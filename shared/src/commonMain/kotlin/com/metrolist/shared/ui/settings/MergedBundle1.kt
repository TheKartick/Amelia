package com.metrolist.shared.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.metrolist.shared.api.lyrics.OpenRouterAuth
import com.metrolist.shared.generated.resources.Res
import com.metrolist.shared.generated.resources.devtools_switch_description
import com.metrolist.shared.generated.resources.devtools_title
import com.metrolist.shared.generated.resources.queue
import com.metrolist.shared.generated.resources.settings_home_library
import com.metrolist.shared.generated.resources.settings_home_library_description
import com.metrolist.shared.generated.resources.settings_more_options
import com.metrolist.shared.generated.resources.settings_navigation_gestures
import com.metrolist.shared.generated.resources.settings_navigation_gestures_description
import com.metrolist.shared.generated.resources.settings_queue_description
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.ui.components.ExpressiveSwitch
import com.metrolist.shared.ui.haptics.rememberMetrolistHaptics
import com.metrolist.shared.utils.tryOpenUrl
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun DevtoolsEnabledSwitch(
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val haptics = rememberMetrolistHaptics()
    Surface(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier =
                Modifier
                    .toggleable(value = enabled, role = Role.Switch, onValueChange = {
                        haptics.toggle(it)
                        onEnabledChange(it)
                    })
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(Res.string.devtools_title), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(Res.string.devtools_switch_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            ExpressiveSwitch(checked = enabled, onCheckedChange = null)
        }
    }
}

class IosAppIconActions(
    val choices: List<SettingsChoice>,
    val select: (String) -> Unit,
)

@Composable
expect fun rememberIosAppIconActions(onError: () -> Unit): IosAppIconActions

@Composable
expect fun IosAppearanceProvider(content: @Composable () -> Unit)

@Composable
expect fun IosPlayerVisibilityEffect(
    expandedPlayerVisible: Boolean,
    lyricsVisible: Boolean,
    lyricsFullscreenVisible: Boolean,
    isPlaying: Boolean,
)

@Composable
expect fun rememberIosFontActions(
    chooseTitle: String,
    chooseDescription: String,
    resetTitle: String,
    resetDescription: String,
    onImportResult: (String?) -> Unit,
): List<SettingsHostAction>

@Composable
expect fun rememberIosLogExportAction(
    title: String,
    description: String,
): SettingsHostAction

expect fun applyIosAppLanguage(language: String)

internal class OpenRouterAuthController(
    private val settings: Settings,
    private val client: HttpClient,
    private val scope: CoroutineScope,
    private val openUrl: (String, (Boolean) -> Unit) -> Unit,
) {
    constructor(settings: Settings) : this(
        settings,
        HttpClient {
            followRedirects = false
            install(HttpTimeout) { requestTimeoutMillis = 15_000 }
        },
        CoroutineScope(SupervisorJob() + Dispatchers.Main),
        ::tryOpenUrl,
    )

    private val auth = OpenRouterAuth(client)
    var awaitingCode by mutableStateOf(settings.lyricsOpenRouterOAuthSession.takeIf(String::isNotBlank)?.let(auth::restore) == true)
        private set
    var busy by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    private var disposed = false

    init {
        if (!awaitingCode && settings.lyricsOpenRouterOAuthSession.isNotBlank()) settings.lyricsOpenRouterOAuthSession = ""
    }

    fun start() {
        if (disposed || busy) return
        busy = true
        try {
            val url = auth.start()
            settings.lyricsOpenRouterOAuthSession = checkNotNull(auth.pendingSession())
            openUrl(url, ::finishBrowserLaunch)
        } catch (_: Exception) {
            finishBrowserLaunch(false)
        }
    }

    private fun finishBrowserLaunch(opened: Boolean) {
        busy = false
        awaitingCode = opened
        failed = !opened
        if (!opened) {
            auth.cancel()
            settings.lyricsOpenRouterOAuthSession = ""
        }
        if (disposed) close()
    }

    fun exchange(code: String) {
        if (disposed || busy || !awaitingCode) return
        busy = true
        failed = false
        scope.launch {
            try {
                settings.lyricsOpenRouterOAuthSession = ""
                val key = auth.exchange(code.trim())
                settings.lyricsOpenRouterOAuthKey = key
                if (!disposed) awaitingCode = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!disposed) {
                    awaitingCode = false
                    failed = true
                }
            } finally {
                busy = false
                if (disposed) close()
            }
        }
    }

    fun cancel() {
        if (disposed || busy) return
        auth.cancel()
        settings.lyricsOpenRouterOAuthSession = ""
        awaitingCode = false
        failed = false
    }

    fun disconnect() {
        if (disposed || busy) return
        cancel()
        settings.lyricsOpenRouterOAuthKey = ""
    }

    fun dispose() {
        disposed = true
        if (!busy) close()
    }

    private fun close() {
        auth.cancel()
        scope.cancel()
        client.close()
    }
}

internal fun SettingsUiRegistry.settingsPageStack(pageId: SettingsPageId): List<String> {
    val path = mutableListOf<SettingsPageId>()
    var current: SettingsPageId? = pageId
    while (current != null && current !in path) {
        path += current
        if (rootGroups.any { current in it.pages }) break
        current =
            pages
                .firstOrNull { page ->
                    page.groups.any { group -> group.items.any { it.destination == current } }
                }?.id
    }
    return path.asReversed().map { it.name }
}

internal fun SettingsUiRegistry.settingsPageStackOnNavigate(
    pageStack: List<String>,
    pageId: SettingsPageId,
    parentPageId: SettingsPageId? = null,
    externalPages: Set<SettingsPageId> = emptySet(),
): List<String>? =
    if (pageId in externalPages) {
        null
    } else if (parentPageId == null) {
        settingsPageStack(pageId)
    } else {
        pageStack.ifEmpty { listOf(parentPageId.name) } + pageId.name
    }

internal fun canNavigateBackFromSettings(
    pageStack: List<String>,
    expanded: Boolean,
): Boolean = pageStack.size > if (expanded) 1 else 0

@Composable
internal fun organizeSettingsRegistry(registry: SettingsUiRegistry): SettingsUiRegistry {
    val moreSettings = stringResource(Res.string.settings_more_options)
    return registry
        .withSubpage(
            SettingsPageId.APPEARANCE,
            SettingsPageId.APPEARANCE_NAVIGATION,
            stringResource(Res.string.settings_navigation_gestures),
            stringResource(Res.string.settings_navigation_gestures_description),
            moreSettings,
            groupIds = setOf("tabs", "gestures", "misc"),
        ).withSubpage(
            SettingsPageId.PLAYER,
            SettingsPageId.PLAYER_QUEUE,
            stringResource(Res.string.queue),
            stringResource(Res.string.settings_queue_description),
            moreSettings,
            groupIds = setOf("queue"),
        ).withSubpage(
            SettingsPageId.CONTENT,
            SettingsPageId.CONTENT_HOME,
            stringResource(Res.string.settings_home_library),
            stringResource(Res.string.settings_home_library_description),
            moreSettings,
            groupIds = setOf("homeSections", "autoPlaylists"),
        )
}

internal fun SettingsUiRegistry.withSubpage(
    parentId: SettingsPageId,
    id: SettingsPageId,
    title: String,
    subtitle: String,
    navigationGroupTitle: String,
    groupIds: Set<String> = emptySet(),
    itemIds: Set<String> = emptySet(),
): SettingsUiRegistry {
    val parent = get(parentId) ?: return this
    val moved = mutableListOf<SettingsGroupRegistration>()
    val remaining = mutableListOf<SettingsGroupRegistration>()
    parent.groups.forEach { group ->
        val (selected, retained) = group.items.partition { group.id in groupIds || it.id in itemIds }
        if (selected.isNotEmpty()) moved += group.copy(items = selected)
        if (retained.isNotEmpty()) remaining += group.copy(items = retained)
    }
    if (moved.isEmpty()) return this
    require(get(id) == null) { "Settings page already registered: $id" }
    val navigation =
        SettingsItemRegistration(
            id = "subpage:$id",
            title = title,
            description = subtitle,
            control = SettingsControl.NAVIGATION,
            destination = id,
        )
    val navigationGroup = remaining.firstOrNull { it.id == "subpages" }
    remaining.removeAll { it.id == "subpages" }
    remaining +=
        SettingsGroupRegistration(
            id = "subpages",
            title = navigationGroupTitle,
            items = navigationGroup?.items.orEmpty() + navigation,
        )
    val subpage = SettingsPageRegistration(id, title, subtitle, parent.icon, parent.tone, moved)
    return copy(pages = pages.map { if (it.id == parentId) it.copy(groups = remaining) else it } + subpage)
}

fun ColorScheme.settingsRowContainerColor(pressed: Boolean = false): Color {
    val container = if (pressed) surfaceContainerHighest else surfaceContainerHigh
    // Pure black collapses container tokens; tonal elevation retains the theme's surface tint.
    return if (container == background) surfaceColorAtElevation(if (pressed) 12.dp else 6.dp) else container
}
