package ist.civil.compose.managers

import ist.civil.compose.CivilistGlobal
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.database.builder.PlatformProductDatabaseBuilder
import ist.civil.compose.database.builder.getProductRoomDatabase
import ist.civil.compose.security.DatabaseSecretKeySource

class ProductDatabaseManager(
    civilistGlobal: CivilistGlobal,
) {
    val productDatabase: CivilistProductDatabase by lazy {
        val config = PlatformProductDatabaseBuilder.getPersistentDatabaseConfig(civilistGlobal.platformContext)
        getProductRoomDatabase(
            builder = config.builder,
            secretKeySource = DatabaseSecretKeySource.PlatformKeyStore(config.keyDirectory),
        )
    }
}
