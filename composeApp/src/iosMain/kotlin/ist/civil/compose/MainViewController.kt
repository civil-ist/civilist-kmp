package ist.civil.compose

import ist.civil.app.CivilistHost
import ist.civil.app.CivilistUi
import mobi.giza.compose.GizaGlobal
import mobi.giza.compose.GizaRuntime
import mobi.giza.compose.PlatformContext

import mobi.giza.compose.ui.GizaApp
import androidx.compose.ui.window.ComposeUIViewController
import androidx.navigation.compose.rememberNavController
import fr.acinq.phoenix.PhoenixGlobal
import mobi.giza.compose.network.startPlatformNat64PrefixMonitoring
import mobi.giza.compose.security.IosStorageHardening

/**
 * The process's runtime on iOS. A background task reaches the same one through here, so a
 * refresh that runs while the app is in memory shares its database and relay pool with the UI
 * rather than opening a second of each. docs/notifications-and-background-sync.md, D4.
 */
fun civilistRuntime(): GizaRuntime = GizaRuntime.getOrCreate {
    IosStorageHardening.hardenLocalStorage()
    val platformContext = PlatformContext()
    startPlatformNat64PrefixMonitoring(platformContext)
    GizaRuntime(
        gizaGlobal = GizaGlobal(platformContext = platformContext),
        phoenixGlobal = PhoenixGlobal(ctx = fr.acinq.phoenix.utils.PlatformContext()),
        host = CivilistHost,
        presentation = mobi.giza.compose.ui.platform.ComposePresentationServices,
    )
}

fun MainViewController() = ComposeUIViewController {
    val navController = rememberNavController()

    GizaApp(
        navController = navController,
        runtime = civilistRuntime(),
        ui = CivilistUi,
    )
}
