package ist.civil.compose.ui.composable

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.material3.SnackbarHost
import ist.civil.compose.ui.composable.widgets.LocalSnackbarHostState
import ist.civil.compose.ui.theme.readableContent
import ist.civil.compose.ui.theme.ConformancePreviews

@Composable
fun LoadingScreen(
    text: String? = null
) {
    Scaffold(snackbarHost = { SnackbarHost(LocalSnackbarHostState.current) }) { innerPadding ->
        Column(
            modifier = Modifier.padding(innerPadding)
            .readableContent()
        ) {
            ist.civil.compose.ui.composable.widgets.LoadingDataIndicator(
                text = text
            )
        }
    }
}

@ConformancePreviews
@Composable
private fun LoadingScreenPreview() {
    ist.civil.compose.ui.theme.CivilistTheme {
        Surface(
            modifier = Modifier.fillMaxSize()
        ) {
            LoadingScreen(
                text = "Starting up"

            )
        }
    }
}