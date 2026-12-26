package ist.civil.compose.managers

import mobi.giza.compose.GizaGlobal
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.database.builder.PlatformProductDatabaseBuilder
import ist.civil.compose.database.builder.getProductRoomDatabase
import mobi.giza.compose.security.DatabaseSecretKeySource

class ProductDatabaseManager(
    civilistGlobal: GizaGlobal,
) {
    val productDatabase: CivilistProductDatabase by lazy {
        val config = PlatformProductDatabaseBuilder.getPersistentDatabaseConfig(civilistGlobal.platformContext)
        getProductRoomDatabase(
            builder = config.builder,
            secretKeySource = DatabaseSecretKeySource.PlatformKeyStore(config.keyDirectory),
        )
    }
}
