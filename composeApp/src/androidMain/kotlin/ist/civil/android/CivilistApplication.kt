package ist.civil.android

import android.app.Application
import androidx.work.WorkManager
import fr.acinq.phoenix.PhoenixGlobal
import fr.acinq.phoenix.utils.PlatformContext
import fr.acinq.phoenix.utils.preferences.GlobalPrefs
import ist.civil.app.CivilistApp
import ist.civil.app.CivilistHost
import mobi.giza.android.background.BackgroundSyncWorker
import mobi.giza.compose.AppLifecycle
import mobi.giza.compose.GizaGlobal
import mobi.giza.compose.GizaRuntime
import mobi.giza.compose.identity.AndroidGlobalPrefs
import mobi.giza.compose.identity.remote.Nip55AndroidBridge
import mobi.giza.compose.network.startPlatformNat64PrefixMonitoring

class CivilistApplication: Application() {
    private lateinit var phoenixGlobal: PhoenixGlobal

    /**
     * The process's runtime. Here rather than in `MainActivity` because a process can start with
     * no activity -- a background sync, a notification's action -- and every one of those has to
     * find the same database and relay pool the screens use. Nothing in it starts until it is read.
     * docs/notifications-and-background-sync.md, D4.
     */
    lateinit var runtime: GizaRuntime
        private set

    /** The runtime and what civil.ist adds beside it: its screens' extensions, its register of assets. */
    lateinit var civilist: CivilistApp
        private set

    override fun onCreate() {
        super.onCreate()

        // Nobody is looking until an activity says so. A process started for the background sync
        // has no activity at all, and the pass declines to run while the app is "visible".
        AppLifecycle.enteredBackground()
        Nip55AndroidBridge.init(applicationContext)
        val gizaPlatformContext = mobi.giza.compose.PlatformContext(
            applicationContext = applicationContext,
            notificationIcon = R.drawable.ic_launcher_monochrome,
        )
        startPlatformNat64PrefixMonitoring(gizaPlatformContext)

        phoenixGlobal = PhoenixGlobal(PlatformContext(applicationContext))

        civilist = CivilistApp.getOrCreate(
            platformContext = gizaPlatformContext,
            // The build's own extra DM relays (-Pcivilist.dmRelays or CIVILIST_DM_RELAYS at build time).
            host = CivilistHost.copy(dmRelayOverrides = BuildConfig.CIVILIST_DM_RELAYS),
        ) { phoenixGlobal }
        runtime = civilist.runtime

        // civil.ist before the library scheduled its own worker, ist.civil.android.background.
        // BackgroundSyncWorker, as this unique work. That class is gone, so an install upgraded from
        // 0.1.0 would keep a periodic request WorkManager can never run. The library's worker below
        // takes over; cancelling a name with no work is a no-op.
        WorkManager.getInstance(this).cancelUniqueWork(LEGACY_BACKGROUND_SYNC_WORK)

        // Every launch, so a schedule lost to a cleared app or a reinstall comes back. KEEP leaves
        // one already there alone. docs/notifications-and-background-sync.md, Phase 10.
        BackgroundSyncWorker.schedule(this)
    }

    fun getGlobalPrefs(): GlobalPrefs = AndroidGlobalPrefs.of(this)

    fun getPhoenixGlobal(): PhoenixGlobal {
        return phoenixGlobal
    }

    private companion object {
        /** The unique work civil.ist 0.1.0 scheduled its own background sync as. */
        const val LEGACY_BACKGROUND_SYNC_WORK = "civilist-background-sync"
    }
}
