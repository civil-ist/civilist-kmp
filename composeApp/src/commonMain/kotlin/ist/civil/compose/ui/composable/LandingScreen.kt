package ist.civil.compose.ui.composable

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import ist.civil.compose.ui.composable.widgets.UiTestTags
import ist.civil.compose.ui.theme.spacing
import ist.civil.compose.resources.Res
import org.jetbrains.compose.resources.stringResource
import ist.civil.compose.resources.create_profile
import ist.civil.compose.resources.if_you_are_new_to_torch_or_just_want_to
import ist.civil.compose.resources.keep_the_feed_alive
import ist.civil.compose.resources.learn_more
import ist.civil.compose.resources.civilist
import ist.civil.compose.resources.sign_in
import ist.civil.compose.resources.sign_in_with_a_recovery_phrase_an_nsec_or
import androidx.compose.material3.SnackbarHost
import ist.civil.compose.ui.composable.widgets.LocalSnackbarHostState
import ist.civil.compose.ui.theme.readableContent
import ist.civil.compose.ui.theme.ConformancePreviews

@Composable
fun LandingScreen(
    onNavigateToLearnMore: () -> Unit,
    onNavigateToSignIn: () -> Unit,
    onNavigateToCreateProfile: () -> Unit
) {
    Scaffold(snackbarHost = { SnackbarHost(LocalSnackbarHostState.current) }) { innerPadding ->
        Column(
            modifier = Modifier.padding(innerPadding)
            .readableContent()
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.space125),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = stringResource(Res.string.civilist),
                    style = MaterialTheme.typography.headlineLarge
                )

                Text(
                    text = stringResource(Res.string.keep_the_feed_alive)
                )

                TextButton(
                    onClick = onNavigateToLearnMore,
                    modifier = Modifier.testTag(UiTestTags.LANDING_LEARN_MORE),
                ) {
                    Text(
                        text = stringResource(Res.string.learn_more),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                Spacer(
                    modifier = Modifier.weight(1f)
                )

                Button(
                    onClick = onNavigateToSignIn,
                    modifier = Modifier.testTag(UiTestTags.LANDING_SIGN_IN),
                ) {

                    Text(
                        stringResource(Res.string.sign_in),
                        style = MaterialTheme.typography.bodyLarge
                    )
                }

                Text(
                    text = stringResource(Res.string.sign_in_with_a_recovery_phrase_an_nsec_or),
                    modifier = Modifier.padding(MaterialTheme.spacing.space125),
                    style = MaterialTheme.typography.labelSmall,
                    textAlign = TextAlign.Center
                )

                Spacer(
                    modifier = Modifier.height(MaterialTheme.spacing.space250)
                )

                Button(
                    onClick = onNavigateToCreateProfile,
                    modifier = Modifier.testTag(UiTestTags.LANDING_CREATE_PROFILE),
                ) {
                    Text(
                        stringResource(Res.string.create_profile),
                        style = MaterialTheme.typography.bodyLarge
                    )

                }
                Text(
                    text = stringResource(Res.string.if_you_are_new_to_torch_or_just_want_to),
                    modifier = Modifier.padding(MaterialTheme.spacing.space125),
                    style = MaterialTheme.typography.labelSmall,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

@ConformancePreviews
@Composable
private fun LandingScreenPreview() {
    ist.civil.compose.ui.theme.CivilistTheme {
        Surface(
            modifier = Modifier.fillMaxSize()
        ) {
            LandingScreen(
                onNavigateToSignIn = {},
                onNavigateToLearnMore = {},
                onNavigateToCreateProfile = {}
            )
        }
    }
}