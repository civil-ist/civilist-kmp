package ist.civil.compose.ui.composable.navigation.routes

import kotlinx.serialization.Serializable
import mobi.giza.compose.ui.composable.navigation.routes.Route

/** A person's register of assets (docs/asset-management.md). */
@Serializable
data class AssetsRoute(
    val activeUserPublicKey: String,
): Route()

/** A person's categories, to arrange (docs/asset-management.md, Phase 5). */
@Serializable
data class CategoriesRoute(
    val activeUserPublicKey: String,
): Route()

/** A person's labels (docs/asset-management.md, Phase 6). */
@Serializable
data class LabelsRoute(
    val activeUserPublicKey: String,
): Route()

/** Checking a signed asset record pasted in by hand (docs/asset-management.md, Phase 8). */
@Serializable
data object VerifyAttestationRoute : Route()

/** One asset's page. */
@Serializable
data class AssetRoute(
    val activeUserPublicKey: String,
    val assetId: String,
): Route()

/** Adding an asset ([assetId] null), or editing one. [categoryId] files a new one to start with. */
@Serializable
data class EditAssetRoute(
    val activeUserPublicKey: String,
    val assetId: String? = null,
    val categoryId: String? = null,
): Route()
