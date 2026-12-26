package ist.civil.compose.database

import androidx.room3.RoomDatabaseConstructor

@Suppress("KotlinNoActualForExpect", "NO_ACTUAL_FOR_EXPECT")
expect object CivilistProductDatabaseConstructor : RoomDatabaseConstructor<CivilistProductDatabase> {

    override fun initialize(): CivilistProductDatabase
}
