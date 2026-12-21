package ist.civil.compose.ui.composable

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import ist.civil.compose.database.model.ConfederationCeremonyStage
import ist.civil.compose.repository.ConfederationRepository
import ist.civil.compose.resources.Res
import ist.civil.compose.resources.abandon_the_key_ceremony
import ist.civil.compose.resources.ceremony_step_authorizations
import ist.civil.compose.resources.ceremony_step_contributions
import ist.civil.compose.resources.ceremony_step_done
import ist.civil.compose.resources.ceremony_step_host_keys
import ist.civil.compose.resources.ceremony_step_shares_stored
import ist.civil.compose.resources.ceremony_waiting_on
import ist.civil.compose.resources.confederation_ritual_waiting_to_cross
import ist.civil.compose.resources.could_not_join_the_key_ceremony
import ist.civil.compose.resources.the_others_have_started_without_you
import ist.civil.compose.resources.confederation_groups
import ist.civil.compose.resources.confederation_groups_to_act
import ist.civil.compose.resources.group_signs_with
import ist.civil.compose.resources.join_the_key_ceremony
import ist.civil.compose.resources.try_the_key_ceremony_again
import ist.civil.compose.resources.joining_gives_you_a_share
import ist.civil.compose.resources.key_ceremony
import ist.civil.compose.resources.the_ceremony_ended
import ist.civil.compose.resources.the_confederations_key_is_made
import ist.civil.compose.resources.this_device_holds_no_key_ceremony
import ist.civil.compose.ui.composable.widgets.Decorative
import ist.civil.compose.ui.composable.widgets.EmptyState
import ist.civil.compose.ui.composable.widgets.LoadingDataIndicator
import ist.civil.compose.ui.composable.widgets.LocalCanSign
import ist.civil.compose.ui.composable.widgets.LocalSnackbarHostState
import ist.civil.compose.ui.composable.widgets.NavigateBackButton
import ist.civil.compose.ui.composable.widgets.ScreenStateTransition
import ist.civil.compose.ui.composable.widgets.rememberNotifier
import ist.civil.compose.ui.theme.readableContent
import ist.civil.compose.ui.theme.spacing
import ist.civil.compose.ui.view.model.ConfederationRitualViewModel
import ist.civil.compose.ui.view.state.ConfederationRitualUIState
import ist.civil.compose.ui.view.state.ConfederationRitualUIState.StepKind
import org.jetbrains.compose.resources.stringResource
import ist.civil.compose.managers.ConfederationName

/**
 * A confederation's key ceremony (docs/confederation.md, Phase 11): the groups and who holds a role
 * for each, the one thing a member is asked -- to join -- and then each step, naming whom it is
 * still waiting on. Any participant can abandon a running ceremony; it ends for everybody, and any
 * participant can then try it again (docs/confederation-without-coordinator.md, D10).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfederationRitualScreen(
    activeUserPublicKey: HexKey,
    proposalId: HexKey,
    initialConfederationRitualUIState: ConfederationRitualUIState = ConfederationRitualUIState.Loading,
    confederationRepository: ConfederationRepository,
    onNavigateBack: () -> Unit,
) {
    val viewModel: ConfederationRitualViewModel = viewModel(
        factory = ConfederationRitualViewModel.factory(
            activeUserPublicKey = activeUserPublicKey,
            proposalId = proposalId,
            initialConfederationRitualUIState = initialConfederationRitualUIState,
            confederationRepository = confederationRepository,
        )
    )
    LaunchedEffect(true) {
        if (initialConfederationRitualUIState == ConfederationRitualUIState.Loading) viewModel.initiate()
    }
    val state by viewModel.uiState.collectAsState()
    val identityCanSign = LocalCanSign.current
    val notify = rememberNotifier(rememberCoroutineScope())
    val couldNotJoin = stringResource(Res.string.could_not_join_the_key_ceremony)

    Scaffold(
        snackbarHost = { SnackbarHost(LocalSnackbarHostState.current) },
        topBar = {
            TopAppBar(
                title = { Text(text = stringResource(Res.string.key_ceremony), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { NavigateBackButton(onNavigateBack) },
            )
        },
    ) { padding ->
        ScreenStateTransition(state) { uiState ->
            when (val current = uiState) {
                ConfederationRitualUIState.Loading -> LoadingDataIndicator(modifier = Modifier.padding(padding))

                ConfederationRitualUIState.NotHeld -> EmptyState(
                    modifier = Modifier.padding(padding),
                    message = stringResource(Res.string.this_device_holds_no_key_ceremony),
                )

                // A device that heard the others start without it: nothing is made here until its
                // owner joins, so this is the join, offered where they came looking for it.
                is ConfederationRitualUIState.Joinable -> Column(
                    modifier = Modifier.padding(padding).readableContent().fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(MaterialTheme.spacing.screenMargin),
                    verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.itemGap),
                ) {
                    Text(text = ConfederationName.display(current.name), style = MaterialTheme.typography.headlineSmall)
                    Text(text = stringResource(Res.string.confederation_groups_to_act, current.threshold, current.groups.size))
                    Text(text = stringResource(Res.string.the_others_have_started_without_you))
                    if (identityCanSign) {
                        Text(
                            text = stringResource(Res.string.joining_gives_you_a_share),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !current.isActing,
                            onClick = { viewModel.joinFirst(onFailure = { notify(couldNotJoin) }) },
                        ) {
                            Text(stringResource(Res.string.join_the_key_ceremony))
                        }
                    }
                    HorizontalDivider()
                    GroupRolesList(current.groups)
                }

                is ConfederationRitualUIState.Loaded -> Column(
                    modifier = Modifier.padding(padding).readableContent().fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(MaterialTheme.spacing.screenMargin),
                    verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.itemGap),
                ) {
                    val ceremony = current.ceremony
                    Text(text = ConfederationName.display(current.name), style = MaterialTheme.typography.headlineSmall)
                    Text(text = stringResource(Res.string.confederation_groups_to_act, current.threshold, current.groups.size))

                    when (ceremony.stage) {
                        ConfederationCeremonyStage.COMPLETE -> Text(
                            text = stringResource(Res.string.the_confederations_key_is_made),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        ConfederationCeremonyStage.FAILED -> {
                            Text(
                                text = stringResource(Res.string.the_ceremony_ended, ceremony.failureReason.orEmpty()),
                                color = MaterialTheme.colorScheme.error,
                            )
                            // Anyone may try again: their join is the next attempt's first message
                            // (docs/confederation-without-coordinator.md, D10).
                            if (identityCanSign) {
                                OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !current.isActing, onClick = viewModel::join) {
                                    Text(stringResource(Res.string.try_the_key_ceremony_again))
                                }
                            }
                        }
                        else -> Unit
                    }

                    if (current.awaitingJoin && identityCanSign) {
                        Text(
                            text = stringResource(Res.string.joining_gives_you_a_share),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(modifier = Modifier.fillMaxWidth(), enabled = !current.isActing, onClick = viewModel::join) {
                            Text(stringResource(Res.string.join_the_key_ceremony))
                        }
                    }

                    HorizontalDivider()
                    GroupRolesList(current.groups)

                    if (ceremony.isRunning) {
                        HorizontalDivider()
                        current.steps.forEach { step ->
                            val done = step.waitingOn.isEmpty()
                            ListItem(
                                leadingContent = {
                                    Icon(if (done) Icons.Default.CheckCircle else Icons.Default.HourglassEmpty, contentDescription = Decorative)
                                },
                                headlineContent = { Text(stepLabel(step.kind)) },
                                supportingContent = {
                                    Column {
                                        Text(
                                            if (done) stringResource(Res.string.ceremony_step_done)
                                            else stringResource(Res.string.ceremony_waiting_on, step.waitingOn.joinToString())
                                        )
                                        // What this device's own groups have yet to carry to the others
                                        // (docs/confederation-dkg-inboxes.md, Phase 6).
                                        if (step.waitingToCross.isNotEmpty()) {
                                            Text(stringResource(Res.string.confederation_ritual_waiting_to_cross, step.waitingToCross.joinToString()))
                                        }
                                    }
                                },
                            )
                        }
                        OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = !current.isActing, onClick = viewModel::abandon) {
                            Text(stringResource(Res.string.abandon_the_key_ceremony))
                        }
                    }
                }
            }
        }
    }
}

/** Each group, its threshold, and the admins who hold a role for it. */
@Composable
private fun GroupRolesList(groups: List<ConfederationRitualUIState.GroupRoles>) {
    Text(text = stringResource(Res.string.confederation_groups), style = MaterialTheme.typography.titleSmall)
    groups.forEach { group ->
        ListItem(
            headlineContent = { Text(stringResource(Res.string.group_signs_with, group.name, group.threshold, group.admins.size)) },
            supportingContent = { Text(group.admins.joinToString()) },
        )
    }
}

@Composable
private fun stepLabel(kind: StepKind): String = stringResource(
    when (kind) {
        StepKind.HOST_KEYS -> Res.string.ceremony_step_host_keys
        StepKind.CONTRIBUTIONS -> Res.string.ceremony_step_contributions
        StepKind.AUTHORIZATIONS -> Res.string.ceremony_step_authorizations
        StepKind.SHARES_STORED -> Res.string.ceremony_step_shares_stored
    }
)
