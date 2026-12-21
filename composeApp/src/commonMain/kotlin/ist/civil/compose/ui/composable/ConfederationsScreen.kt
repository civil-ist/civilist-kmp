package ist.civil.compose.ui.composable

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import ist.civil.compose.nostr.confederation.ConfederationProposalState
import ist.civil.compose.repository.ChatRepository
import ist.civil.compose.repository.ConfederationRepository
import ist.civil.compose.resources.Res
import ist.civil.compose.resources.confederation_accepted
import ist.civil.compose.resources.confederation_expired
import ist.civil.compose.resources.confederation_formed
import ist.civil.compose.resources.confederation_groups_to_act
import ist.civil.compose.resources.confederation_open
import ist.civil.compose.resources.confederation_proposed_by
import ist.civil.compose.resources.confederation_rejected
import ist.civil.compose.resources.confederation_waiting_on_groups
import ist.civil.compose.resources.confederation_withdrawn
import ist.civil.compose.resources.confederations
import ist.civil.compose.resources.propose_a_confederation
import ist.civil.compose.resources.this_device_holds_no_confederation_proposals_for_this_group
import ist.civil.compose.ui.composable.navigation.routes.ConfederationProposalRoute
import ist.civil.compose.ui.composable.navigation.routes.ConfederationRoute
import ist.civil.compose.ui.composable.navigation.routes.ProposeConfederationRoute
import ist.civil.compose.ui.composable.navigation.routes.Route
import ist.civil.compose.ui.composable.widgets.Decorative
import ist.civil.compose.ui.composable.widgets.EmptyState
import ist.civil.compose.ui.composable.widgets.ErrorState
import ist.civil.compose.ui.composable.widgets.LoadingDataIndicator
import ist.civil.compose.ui.composable.widgets.LocalCanSign
import ist.civil.compose.ui.composable.widgets.LocalSnackbarHostState
import ist.civil.compose.ui.composable.widgets.NavigateBackButton
import ist.civil.compose.ui.composable.widgets.ScreenStateTransition
import ist.civil.compose.ui.composable.widgets.buttons.ExtendedFab
import ist.civil.compose.ui.theme.readableContent
import ist.civil.compose.ui.theme.spacing
import ist.civil.compose.ui.view.model.ConfederationsViewModel
import ist.civil.compose.ui.view.state.ConfederationsUIState
import org.jetbrains.compose.resources.stringResource
import ist.civil.compose.managers.ConfederationName

/**
 * Every confederation proposal naming a group, its own and the ones inviting it, newest first
 * (docs/confederation.md, Phase 6). Watched, so an answer a relay brings shows while the screen
 * is open. An admin holding a share finds the way into proposing one here.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfederationsScreen(
    activeUserPublicKey: HexKey,
    chatRoomId: String,
    initialConfederationsUIState: ConfederationsUIState = ConfederationsUIState.Loading,
    chatRepository: ChatRepository,
    confederationRepository: ConfederationRepository,
    onNavigateToRoute: (Route) -> Unit,
    onNavigateBack: () -> Unit,
) {
    val confederationsViewModel: ConfederationsViewModel = viewModel(
        factory = ConfederationsViewModel.factory(
            activeUserPublicKey = activeUserPublicKey,
            chatRoomId = chatRoomId,
            initialConfederationsUIState = initialConfederationsUIState,
            chatRepository = chatRepository,
            confederationRepository = confederationRepository,
        )
    )

    LaunchedEffect(true) {
        if (initialConfederationsUIState == ConfederationsUIState.Loading) {
            confederationsViewModel.initiate()
        }
    }

    val state = confederationsViewModel.confederationsUIState
    val canPropose = (state as? ConfederationsUIState.Loaded)?.canPropose == true && LocalCanSign.current

    Scaffold(
        snackbarHost = { SnackbarHost(LocalSnackbarHostState.current) },
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(Res.string.confederations), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { NavigateBackButton(onNavigateBack) }
            )
        },
        floatingActionButton = {
            if (canPropose) {
                ExtendedFab(
                    label = stringResource(Res.string.propose_a_confederation),
                    icon = { Icon(Icons.Default.Hub, contentDescription = Decorative) },
                    onClick = {
                        onNavigateToRoute(ProposeConfederationRoute(activeUserPublicKey = activeUserPublicKey, chatRoomId = chatRoomId))
                    }
                )
            }
        }
    ) { padding ->
        ScreenStateTransition(state) { uiState ->
            when (val current = uiState) {
                // Nothing to retry: the room came from a navigation argument.
                is ConfederationsUIState.Error -> ErrorState(modifier = Modifier.padding(padding), message = current.message, onRetry = null)

                ConfederationsUIState.Loading -> Column(
                    modifier = Modifier.fillMaxWidth().padding(padding).padding(MaterialTheme.spacing.screenMargin),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(modifier = Modifier.height(MaterialTheme.spacing.emphasisGap))
                    LoadingDataIndicator(fillScreen = false)
                }

                is ConfederationsUIState.Loaded -> LazyColumn(
                    modifier = Modifier.padding(padding).readableContent().fillMaxSize()
                        .padding(MaterialTheme.spacing.screenMargin),
                    verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.itemGap),
                ) {
                    if (current.proposals.isEmpty()) {
                        item {
                            EmptyState(
                                message = stringResource(Res.string.this_device_holds_no_confederation_proposals_for_this_group),
                                icon = Icons.Default.Hub,
                            )
                        }
                    } else {
                        items(items = current.proposals, key = { it.status.proposal.id }) { item ->
                            ConfederationProposalCard(
                                item = item,
                                onClick = {
                                    // A formed confederation opens itself rather than the vote that
                                    // made it: docs/confederation-profile.md, D1.
                                    onNavigateToRoute(
                                        item.confederationId?.let { confederationId ->
                                            ConfederationRoute(
                                                activeUserPublicKey = activeUserPublicKey,
                                                chatRoomId = chatRoomId,
                                                confederationId = confederationId,
                                            )
                                        } ?: ConfederationProposalRoute(
                                            activeUserPublicKey = activeUserPublicKey,
                                            chatRoomId = chatRoomId,
                                            proposalId = item.status.proposal.id,
                                        )
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** One proposal: what it is called, who made it, how many must act, and where it stands. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConfederationProposalCard(item: ConfederationsUIState.Item, onClick: () -> Unit) {
    val status = item.status
    val proposal = status.proposal
    val groups = proposal.groups.size
    Card(modifier = Modifier.fillMaxWidth(), onClick = onClick) {
        ListItem(
            leadingContent = { Icon(Icons.Default.Hub, contentDescription = Decorative) },
            trailingContent = { Icon(Icons.Default.ChevronRight, contentDescription = Decorative) },
            overlineContent = {
                Text(text = if (item.formed) stringResource(Res.string.confederation_formed) else stateLabel(status.state))
            },
            headlineContent = { Text(text = ConfederationName.display(proposal.name), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = {
                Column {
                    Text(text = stringResource(Res.string.confederation_proposed_by, item.proposerName))
                    Text(text = stringResource(Res.string.confederation_groups_to_act, proposal.threshold, groups))
                    if (status.state == ConfederationProposalState.OPEN) {
                        Text(text = stringResource(Res.string.confederation_waiting_on_groups, status.waitingOn.size, groups))
                    }
                }
            },
        )
    }
}

@Composable
internal fun stateLabel(state: ConfederationProposalState): String = stringResource(
    when (state) {
        ConfederationProposalState.OPEN -> Res.string.confederation_open
        ConfederationProposalState.ACCEPTED -> Res.string.confederation_accepted
        ConfederationProposalState.REJECTED -> Res.string.confederation_rejected
        ConfederationProposalState.EXPIRED -> Res.string.confederation_expired
        ConfederationProposalState.WITHDRAWN -> Res.string.confederation_withdrawn
    }
)
