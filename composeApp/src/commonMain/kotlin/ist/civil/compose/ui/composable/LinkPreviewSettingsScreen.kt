package ist.civil.compose.ui.composable

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch
import ist.civil.compose.database.model.ChatPreferences
import ist.civil.compose.database.repository.LinkPreviewSettingsStore
import ist.civil.compose.network.LinkPreviewFetcher
import ist.civil.compose.resources.Res
import ist.civil.compose.resources.generate_link_previews
import ist.civil.compose.resources.generate_link_previews_supporting
import ist.civil.compose.resources.link_previews
import ist.civil.compose.resources.link_previews_unavailable_platform
import ist.civil.compose.resources.link_previews_unavailable_proxy
import ist.civil.compose.ui.composable.widgets.LoadingDataIndicator
import ist.civil.compose.ui.composable.widgets.NavigateBackButton
import ist.civil.compose.ui.composable.widgets.ScreenStateTransition
import ist.civil.compose.ui.theme.readableContent
import org.jetbrains.compose.resources.stringResource

/** What the screen is showing: loading, or the switch. */
private sealed interface LinkPreviewSettingsUIState {
    data object Loading : LinkPreviewSettingsUIState
    data class Loaded(val preferences: ChatPreferences) : LinkPreviewSettingsUIState
}

/**
 * Whether this identity makes a preview of the first link in what it writes.
 * docs/link-previews.md, D7.
 *
 * On by default, as in Signal. Where this device cannot fetch a page safely, on iOS until
 * Phase 7 or behind a system proxy (D8), the switch is shown but cannot be turned on, and says
 * why. No error state of its own: the setting is one row in the local database, and a read that
 * fails there has failed for every screen in the app.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LinkPreviewSettingsScreen(
    activeUserPublicKey: String,
    store: LinkPreviewSettingsStore,
    onNavigateBack: () -> Unit,
) {
    val preferences by remember(activeUserPublicKey) { store.observe(activeUserPublicKey) }
        .collectAsState(initial = null)
    val uiState = preferences?.let { LinkPreviewSettingsUIState.Loaded(it) } ?: LinkPreviewSettingsUIState.Loading
    val availability = remember { LinkPreviewFetcher.availability() }
    val scope = rememberCoroutineScope()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(Res.string.link_previews)) },
                navigationIcon = { NavigateBackButton(onNavigateBack) },
            )
        },
    ) { innerPadding ->
        Column(modifier = Modifier.padding(innerPadding).readableContent()) {
            ScreenStateTransition(uiState) { state ->
                when (state) {
                    LinkPreviewSettingsUIState.Loading -> LoadingDataIndicator()
                    is LinkPreviewSettingsUIState.Loaded -> {
                        val available = availability == LinkPreviewFetcher.Availability.Available
                        SwitchRow(
                            headline = stringResource(Res.string.generate_link_previews),
                            supporting = when (availability) {
                                LinkPreviewFetcher.Availability.Available ->
                                    stringResource(Res.string.generate_link_previews_supporting)
                                LinkPreviewFetcher.Availability.BehindProxy ->
                                    stringResource(Res.string.link_previews_unavailable_proxy)
                                LinkPreviewFetcher.Availability.Unsupported ->
                                    stringResource(Res.string.link_previews_unavailable_platform)
                            },
                            checked = available && state.preferences.generateLinkPreviews,
                            enabled = available,
                        ) { on -> scope.launch { store.setGenerate(activeUserPublicKey, on) } }
                    }
                }
            }
        }
    }
}
