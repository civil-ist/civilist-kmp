package ist.civil.compose.managers

import ist.civil.compose.database.builder.PlatformDatabaseBuilder
import ist.civil.compose.database.builder.getRoomDatabase
import ist.civil.compose.security.DatabaseSecretKeySource

class AuxDatabaseManager(
    civilistGlobal: ist.civil.compose.CivilistGlobal
) {
    val auxDatabase by lazy {
        val config = PlatformDatabaseBuilder.getPersistentDatabaseConfig(civilistGlobal.platformContext)
        getRoomDatabase(
            builder = config.builder,
            secretKeySource = DatabaseSecretKeySource.PlatformKeyStore(config.keyDirectory),
        )
    }

    /**
     * Dynamic data like user feeds and the likes will be in a in-memory db.
     *
     * We may also decide to just use the normal DB and manage what's saved better...
     */
    val inMemoryAuxDatabase by lazy {
        getRoomDatabase(
            builder = PlatformDatabaseBuilder.getInMemoryDatabaseBuilder(civilistGlobal.platformContext),
            secretKeySource = DatabaseSecretKeySource.EphemeralForInMemory,
        )
    }
}