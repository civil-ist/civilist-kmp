package ist.civil.app

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Inventory2
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import fr.acinq.phoenix.PhoenixGlobal
import ist.civil.app.resources.Res
import ist.civil.app.resources.assets
import ist.civil.app.resources.civilist_logo
import ist.civil.app.resources.goals
import ist.civil.app.theme.CivilistColorSchemes
import ist.civil.compose.assets.AssetAttestor
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.database.repository.DatabaseAssetRepository
import ist.civil.compose.database.repository.DatabaseGoalRepository
import ist.civil.compose.managers.ProductDatabaseManager
import ist.civil.compose.nostr.LocalOnlyKinds
import ist.civil.compose.ui.composable.AssetScreen
import ist.civil.compose.ui.composable.AssetsScreen
import ist.civil.compose.ui.composable.CategoriesScreen
import ist.civil.compose.ui.composable.EditAssetScreen
import ist.civil.compose.ui.composable.EditGoalScreen
import ist.civil.compose.ui.composable.GoalScreen
import ist.civil.compose.ui.composable.JournalEntryScreen
import ist.civil.compose.ui.composable.JournalScreen
import ist.civil.compose.ui.composable.MonthSheetScreen
import ist.civil.compose.ui.composable.TodayScreen
import ist.civil.compose.ui.composable.GoalsScreen
import ist.civil.compose.ui.composable.LabelsScreen
import ist.civil.compose.ui.composable.VerifyAttestationScreen
import ist.civil.compose.ui.composable.navigation.routes.AssetRoute
import ist.civil.compose.ui.composable.navigation.routes.AssetsRoute
import ist.civil.compose.ui.composable.navigation.routes.CategoriesRoute
import ist.civil.compose.ui.composable.navigation.routes.EditAssetRoute
import ist.civil.compose.ui.composable.navigation.routes.EditGoalRoute
import ist.civil.compose.ui.composable.navigation.routes.GoalRoute
import ist.civil.compose.ui.composable.navigation.routes.JournalEntryRoute
import ist.civil.compose.ui.composable.navigation.routes.JournalRoute
import ist.civil.compose.ui.composable.navigation.routes.MonthSheetRoute
import ist.civil.compose.ui.composable.navigation.routes.TodayRoute
import ist.civil.compose.ui.composable.navigation.routes.GoalsRoute
import ist.civil.compose.ui.composable.navigation.routes.LabelsRoute
import ist.civil.compose.ui.composable.navigation.routes.VerifyAttestationRoute
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import com.vitorpamplona.quartz.nip01Core.core.HexKey
import kotlinx.coroutines.flow.StateFlow
import mobi.giza.compose.GizaGlobal
import mobi.giza.compose.GizaHost
import mobi.giza.compose.GizaRuntime
import mobi.giza.compose.PlatformContext
import mobi.giza.compose.extension.GizaExtensions
import mobi.giza.compose.extension.HostLifecycleHooks
import mobi.giza.compose.identity.Identity
import mobi.giza.compose.identity.IdentityKind
import mobi.giza.compose.ui.extension.GizaUiExtensions
import mobi.giza.compose.ui.extension.HostProfileAction
import mobi.giza.compose.ui.extension.HostQrLogo
import mobi.giza.compose.ui.platform.ComposePresentationServices
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

/**
 * civil.ist in one process: the library's runtime, built with civil.ist's host and extensions, and
 * what civil.ist adds beside it -- the register of assets (docs/asset-management.md) and goals on a
 * profile (docs/harada-method.md), in a database of its own (giza-kmp's docs/giza-library.md, D4).
 *
 * One per process, like the runtime it holds: a background sync, a notification's action and the
 * screens all reach the same database. Each launcher builds it through [getOrCreate].
 */
class CivilistApp private constructor(
    val runtime: GizaRuntime,
    val assets: CivilistAssets,
) {
    /** What civil.ist adds to the library's screens. */
    val ui: GizaUiExtensions = GizaUiExtensions(
        colorSchemes = CivilistColorSchemes,
        destinations = { navController ->
            assetDestinations(navController, runtime, assets)
            goalDestinations(navController, assets)
        },
        profileActions = CivilistProfileActions,
        qrLogo = CivilistQrLogo,
    )

    @OptIn(ExperimentalAtomicApi::class)
    companion object {
        private val instance = AtomicReference<CivilistApp?>(null)

        /**
         * The process's civil.ist. [phoenixGlobal] is built by the launcher, whose platform knows how,
         * until giza-library Phase 1 takes it away.
         */
        fun getOrCreate(
            platformContext: PlatformContext,
            /** [CivilistHost], or a copy carrying the platform's build-time DM relays. */
            host: GizaHost = CivilistHost,
            phoenixGlobal: () -> PhoenixGlobal,
        ): CivilistApp {
            instance.load()?.let { return it }
            val gizaGlobal = GizaGlobal(platformContext = platformContext)
            lateinit var runtime: GizaRuntime
            val assets = CivilistAssets(gizaGlobal) { runtime.activeIdentity }
            runtime = GizaRuntime.getOrCreate {
                GizaRuntime(
                    gizaGlobal = gizaGlobal,
                    phoenixGlobal = phoenixGlobal(),
                    host = host,
                    presentation = ComposePresentationServices,
                    extensions = assets.extensions,
                )
            }
            val made = CivilistApp(runtime, assets)
            return if (instance.compareAndSet(null, made)) made else instance.load()!!
        }
    }
}

/**
 * civil.ist's braces in the middle of its QR codes, as before the adoption (the file was the standalone
 * app's `compose-multiplatform.xml`), on the brand pair's colour.
 */
val CivilistQrLogo: HostQrLogo = HostQrLogo(painter = { painterResource(Res.drawable.civilist_logo) })

/**
 * civil.ist's rows on the signed-in profile's screen. The register of assets needs a key that signs
 * (docs/asset-management.md, D4); goals sign nothing, so every profile has them
 * (docs/harada-method.md, D3).
 */
val CivilistProfileActions: List<HostProfileAction> = listOf(
    HostProfileAction(
        key = "assets",
        icon = Icons.Default.Inventory2,
        label = { stringResource(Res.string.assets) },
        requiresSigning = true,
        route = { activeUserPublicKey -> AssetsRoute(activeUserPublicKey = activeUserPublicKey) },
    ),
    HostProfileAction(
        key = "goals",
        icon = Icons.Default.Flag,
        label = { stringResource(Res.string.goals) },
        requiresSigning = false,
        route = { activeUserPublicKey -> GoalsRoute(activeUserPublicKey = activeUserPublicKey) },
    ),
)

/**
 * The register goes with a forgotten profile and a wiped device (docs/asset-management.md, Phase 7):
 * owed durably before the library deletes anything, erased after.
 */
class ProductLifecycleHooks(private val productDatabase: () -> CivilistProductDatabase) : HostLifecycleHooks {
    override suspend fun prepareForgetOwner(publicKey: HexKey) = productDatabase().prepareForgetOwner(publicKey)
    override suspend fun forgetOwner(publicKey: HexKey) = productDatabase().forgetOwner(publicKey)
    override suspend fun prepareWipeData() = productDatabase().prepareWipeData()
    override suspend fun wipeData() = productDatabase().wipeData()
}

/**
 * The register of assets: its database, the repository over it, the attestor that signs, and what
 * the library is told about it -- that kind 30450 never leaves the device, and that the register
 * goes with a forgotten profile or a wiped device.
 */
class CivilistAssets(
    gizaGlobal: GizaGlobal,
    private val activeIdentity: () -> StateFlow<Identity?>,
) {
    val productDatabaseManager: ProductDatabaseManager = ProductDatabaseManager(gizaGlobal)

    private val productDatabase: CivilistProductDatabase get() = productDatabaseManager.productDatabase

    val extensions: GizaExtensions = GizaExtensions(
        kinds = LocalOnlyKinds.HOST_KINDS,
        lifecycle = ProductLifecycleHooks { productDatabase },
    )

    val assetRepository: DatabaseAssetRepository by lazy {
        DatabaseAssetRepository(database = productDatabase, activeIdentity = activeIdentity())
    }

    /** A profile's goals, grids, ticks and journal (docs/harada-method.md). Given nothing that sends. */
    val goalRepository: DatabaseGoalRepository by lazy {
        DatabaseGoalRepository(database = productDatabase, activeIdentity = activeIdentity())
    }

    /** Signs an asset and keeps the signature on the device. Given nothing that sends. */
    val assetAttestor: AssetAttestor by lazy {
        AssetAttestor(database = productDatabase, activeIdentity = activeIdentity())
    }
}

/** The register's screens, in the library's graph (docs/asset-management.md, Phase 4). */
private fun NavGraphBuilder.assetDestinations(
    navController: NavHostController,
    runtime: GizaRuntime,
    assets: CivilistAssets,
) {
    composable<AssetsRoute> { backStackEntry ->
        val route = backStackEntry.toRoute<AssetsRoute>()
        AssetsScreen(
            activeUserPublicKey = route.activeUserPublicKey,
            assetRepository = assets.assetRepository,
            attestor = assets.assetAttestor,
            onNavigateToRoute = { next -> navController.navigate(route = next) },
            onNavigateBack = { navController.popBackStack() },
        )
    }
    composable<CategoriesRoute> {
        CategoriesScreen(
            assetRepository = assets.assetRepository,
            onNavigateBack = { navController.popBackStack() },
        )
    }
    composable<LabelsRoute> {
        LabelsScreen(
            assetRepository = assets.assetRepository,
            onNavigateBack = { navController.popBackStack() },
        )
    }
    composable<VerifyAttestationRoute> {
        VerifyAttestationScreen(onNavigateBack = { navController.popBackStack() })
    }
    composable<AssetRoute> { backStackEntry ->
        val route = backStackEntry.toRoute<AssetRoute>()
        AssetScreen(
            activeUserPublicKey = route.activeUserPublicKey,
            assetId = route.assetId,
            assetRepository = assets.assetRepository,
            attestor = assets.assetAttestor,
            onNavigateToRoute = { next -> navController.navigate(route = next) },
            onNavigateBack = { navController.popBackStack() },
        )
    }
    composable<EditAssetRoute> { backStackEntry ->
        val route = backStackEntry.toRoute<EditAssetRoute>()
        EditAssetScreen(
            assetId = route.assetId,
            assetRepository = assets.assetRepository,
            attestor = assets.assetAttestor,
            isRemoteSigner = { runtime.activeIdentity.value?.kind == IdentityKind.RemoteSigner },
            initialCategoryId = route.categoryId,
            onSaved = { id ->
                if (route.assetId == null) {
                    // Replace the form with the asset it made, so back returns to the list.
                    navController.navigate(route = AssetRoute(route.activeUserPublicKey, id)) {
                        popUpTo<EditAssetRoute> { inclusive = true }
                    }
                } else {
                    navController.popBackStack()
                }
            },
            onNavigateBack = { navController.popBackStack() },
        )
    }
}

/** Goals on a profile (docs/harada-method.md, Phases 3 to 6), in the library's graph. */
private fun NavGraphBuilder.goalDestinations(
    navController: NavHostController,
    assets: CivilistAssets,
) {
    composable<GoalsRoute> { backStackEntry ->
        val route = backStackEntry.toRoute<GoalsRoute>()
        GoalsScreen(
            activeUserPublicKey = route.activeUserPublicKey,
            repository = assets.goalRepository,
            onOpenGoal = { id -> navController.navigate(route = GoalRoute(route.activeUserPublicKey, id)) },
            onNavigateToRoute = { next -> navController.navigate(route = next) },
            onNavigateBack = { navController.popBackStack() },
            onOpenToday = { navController.navigate(route = TodayRoute(route.activeUserPublicKey)) },
            onOpenJournal = { navController.navigate(route = JournalRoute(route.activeUserPublicKey)) },
            onOpenTodayEntry = {
                navController.navigate(route = JournalEntryRoute(route.activeUserPublicKey, assets.goalRepository.today().toString()))
            },
            onEditGoal = { id -> navController.navigate(route = EditGoalRoute(route.activeUserPublicKey, id)) },
        )
    }
    composable<JournalRoute> { backStackEntry ->
        val route = backStackEntry.toRoute<JournalRoute>()
        JournalScreen(
            repository = assets.goalRepository,
            onOpenDay = { day -> navController.navigate(route = JournalEntryRoute(route.activeUserPublicKey, day.toString())) },
            onNavigateBack = { navController.popBackStack() },
        )
    }
    composable<JournalEntryRoute> { backStackEntry ->
        val route = backStackEntry.toRoute<JournalEntryRoute>()
        JournalEntryScreen(
            repository = assets.goalRepository,
            day = runCatching { kotlinx.datetime.LocalDate.parse(route.day) }.getOrElse { assets.goalRepository.today() },
            onNavigateBack = { navController.popBackStack() },
        )
    }
    composable<TodayRoute> { backStackEntry ->
        val route = backStackEntry.toRoute<TodayRoute>()
        TodayScreen(
            repository = assets.goalRepository,
            initialDay = route.day?.let { runCatching { kotlinx.datetime.LocalDate.parse(it) }.getOrNull() },
            onOpenMonth = { navController.navigate(route = MonthSheetRoute(route.activeUserPublicKey)) },
            onOpenJournal = { day -> navController.navigate(route = JournalEntryRoute(route.activeUserPublicKey, day.toString())) },
            onNavigateBack = { navController.popBackStack() },
        )
    }
    composable<MonthSheetRoute> {
        MonthSheetScreen(repository = assets.goalRepository, onNavigateBack = { navController.popBackStack() })
    }
    composable<EditGoalRoute> { backStackEntry ->
        val route = backStackEntry.toRoute<EditGoalRoute>()
        EditGoalScreen(
            repository = assets.goalRepository,
            goalId = route.goalId,
            onSaved = { id ->
                if (route.goalId == null) {
                    // A new goal goes straight to its empty grid: the grid is the method.
                    navController.navigate(route = GoalRoute(route.activeUserPublicKey, id)) {
                        popUpTo<EditGoalRoute> { inclusive = true }
                    }
                } else {
                    navController.popBackStack()
                }
            },
            onNavigateBack = { navController.popBackStack() },
        )
    }
    composable<GoalRoute> { backStackEntry ->
        val route = backStackEntry.toRoute<GoalRoute>()
        GoalScreen(
            goalId = route.goalId,
            repository = assets.goalRepository,
            onEditGoal = { navController.navigate(route = EditGoalRoute(route.activeUserPublicKey, route.goalId)) },
            onDeleted = { navController.popBackStack() },
            onNavigateBack = { navController.popBackStack() },
        )
    }
}
