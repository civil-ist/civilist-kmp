package ist.civil.compose

import ist.civil.app.CivilistApp
import mobi.giza.compose.GizaRuntime
import mobi.giza.compose.PlatformContext
import mobi.giza.compose.ui.GizaApp
import androidx.compose.runtime.remember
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
fun civilistRuntime(): GizaRuntime = civilistApp.runtime

/**
 * Built once per process: the storage hardening (file protection, Keychain migration) and the NAT64
 * monitor run before the first database opens and never again, as the library's own launcher does
 * inside `GizaRuntime.getOrCreate`. A top-level `lazy` is synchronized.
 */
private val civilistApp: CivilistApp by lazy {
    IosStorageHardening.hardenLocalStorage()
    val platformContext = PlatformContext()
    startPlatformNat64PrefixMonitoring(platformContext)
    CivilistApp.getOrCreate(platformContext) {
        PhoenixGlobal(ctx = fr.acinq.phoenix.utils.PlatformContext())
    }
}

fun MainViewController() = ComposeUIViewController {
    val navController = rememberNavController()
    val app = remember { civilistApp }

    GizaApp(
        navController = navController,
        runtime = app.runtime,
        ui = app.ui,
    )
}
