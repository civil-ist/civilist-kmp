package ist.civil.app

import androidx.room3.Room
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mobi.giza.compose.database.GizaDatabase
import mobi.giza.compose.database.builder.getRoomDatabase
import mobi.giza.compose.security.DatabaseSecretKeySource
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * An `aux.db` civil.ist wrote before it built on giza-kmp opens through the library's own migrations
 * (giza-kmp's docs/giza-library.md, Phase 7 step 4; docs/library/adopting.md, "Data").
 *
 * civil.ist 0.1.0 shipped at schema 65 under the Room class `CivilistDatabase`. Room reads neither the
 * class name nor the package -- only `user_version` and the identity hash in `room_master_table` -- so
 * the database is built here from civil.ist's own exported schema, `civilist-schemas/65.json`, exactly
 * as that Room would have created it, with rows in it. Then the library's `getRoomDatabase`, the one
 * every launcher reaches, opens the file. Room runs each migration from 65 up and validates every table
 * against `GizaDatabase`'s entities; a migration that left a table wrong would throw on open. The rows
 * have to come through.
 */
class CivilistDatabaseUpgradeJvmTest {

    private val dir: File = Files.createTempDirectory("civilist-upgrade-").toFile()
    private val dbFile = File(dir, "aux.db")

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun parse(text: String): JsonObject =
        Json.parseToJsonElement(text).jsonObject.getValue("database").jsonObject

    /** civil.ist's own exported schema, from before it built on the library. */
    private fun civilistSchema(version: Int): JsonObject = parse(
        requireNotNull(javaClass.getResource("/civilist-schemas/$version.json")) {
            "civilist-schemas/$version.json is missing from the test resources"
        }.readText()
    )

    /** The library's exported schemas, from the submodule this build compiles against. */
    private val librarySchemas: Map<Int, JsonObject> by lazy {
        val dir = File(requireNotNull(System.getProperty("civilist.librarySchemaDir")) {
            "civilist.librarySchemaDir is set by composeApp/build.gradle.kts"
        })
        dir.listFiles { file -> file.name.endsWith(".json") }.orEmpty()
            .associate { it.nameWithoutExtension.toInt() to parse(it.readText()) }
    }

    private fun SQLiteConnection.scalarInt(sql: String): Int =
        prepare(sql).use { statement ->
            check(statement.step()) { "no row for $sql" }
            statement.getLong(0).toInt()
        }

    private fun SQLiteConnection.scalarText(sql: String): String =
        prepare(sql).use { statement ->
            check(statement.step()) { "no row for $sql" }
            statement.getText(0)
        }

    /** A row of [table] with every NOT NULL column filled, the named ones set to [values]. */
    private fun SQLiteConnection.insert(database: JsonObject, table: String, values: Map<String, Any>) {
        val entity = database.getValue("entities").jsonArray.map { it.jsonObject }
            .single { it.getValue("tableName").jsonPrimitive.content == table }
        val columns = entity.getValue("fields").jsonArray.map { it.jsonObject }
            .filter { field ->
                val name = field.getValue("columnName").jsonPrimitive.content
                name in values || (field["notNull"]?.jsonPrimitive?.boolean == true && field["defaultValue"] == null)
            }
        val names = columns.map { it.getValue("columnName").jsonPrimitive.content }
        val literals = columns.map { field ->
            val name = field.getValue("columnName").jsonPrimitive.content
            when (val value = values[name]) {
                is String -> "'${value.replace("'", "''")}'"
                is Number -> value.toString()
                null -> when (field.getValue("affinity").jsonPrimitive.content) {
                    "INTEGER", "REAL" -> "0"
                    else -> "''"
                }
                else -> error("unsupported value $value")
            }
        }
        execSQL(
            "INSERT INTO `$table` (${names.joinToString { "`$it`" }}) VALUES (${literals.joinToString()})"
        )
    }

    /** civil.ist 0.1.0's database, as its Room created it, holding one profile and one room. */
    private fun createCivilistV65() = createCivilist(65)

    /**
     * civil.ist's database at [version], as its Room created it, holding one profile and one room,
     * and whatever [more] adds.
     */
    private fun createCivilist(version: Int, more: SQLiteConnection.() -> Unit = {}) {
        val database = civilistSchema(version)
        assertEquals(version, database.getValue("version").jsonPrimitive.int)
        val connection = BundledSQLiteDriver().open(dbFile.absolutePath)
        try {
            connection.execSQL("BEGIN")
            for (entity in database.getValue("entities").jsonArray.map { it.jsonObject }) {
                val table = entity.getValue("tableName").jsonPrimitive.content
                connection.execSQL(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                entity["indices"]?.jsonArray?.forEach { index ->
                    connection.execSQL(
                        index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table)
                    )
                }
            }
            database.getValue("setupQueries").jsonArray.forEach { connection.execSQL(it.jsonPrimitive.content) }

            connection.insert(database, "NostrEvent", mapOf("id" to PROFILE_EVENT, "pubKey" to ALICE, "kind" to 0))
            connection.insert(
                database,
                "Profile",
                mapOf("publicKey" to ALICE, "displayName" to "Alice", "nostrEventId" to PROFILE_EVENT),
            )
            connection.insert(
                database,
                "ChatRoom",
                mapOf("id" to ROOM, "userPublicKey" to ALICE, "subject" to "Neighbours"),
            )
            connection.more()
            connection.execSQL("PRAGMA user_version = $version")
            connection.execSQL("COMMIT")
        } finally {
            connection.close()
        }
    }

    @Test
    fun `civil_ist's v65 database migrates to the library's schema and keeps its rows`() {
        createCivilistV65()

        val database: GizaDatabase = getRoomDatabase(
            Room.databaseBuilder<GizaDatabase>(name = dbFile.absolutePath),
            DatabaseSecretKeySource.EphemeralForTest,
        )
        try {
            runBlocking {
                // The first query opens the file, which runs the migrations and Room's validation.
                val alice = database.profileDao().getProfileByPublicKey(ALICE)
                assertEquals(ALICE, alice?.publicKey)
            }
        } finally {
            database.close()
        }

        val latest = librarySchemas.keys.max()
        val current = librarySchemas.getValue(latest)
        val connection = BundledSQLiteDriver().open(dbFile.absolutePath)
        try {
            assertEquals(latest, connection.scalarInt("PRAGMA user_version"))
            assertEquals(
                current.getValue("identityHash").jsonPrimitive.content,
                connection.scalarText("SELECT identity_hash FROM room_master_table WHERE id = 42"),
            )
            assertEquals(1, connection.scalarInt("SELECT COUNT(*) FROM `Profile` WHERE `publicKey` = '$ALICE'"))
            assertEquals(1, connection.scalarInt("SELECT COUNT(*) FROM `ChatRoom` WHERE `id` = '$ROOM'"))
            assertEquals(0, connection.scalarInt("SELECT COUNT(*) FROM pragma_foreign_key_check"))
        } finally {
            connection.close()
        }
    }

    /**
     * The markers civil.ist wrote under its own owners -- a verified WAL scrub owed after an isolated
     * leave, a revoked link-preview broadcast -- come through the library's migrations where they
     * were, under civil.ist's owner, for `CivilistHost.legacyNames` to find (giza-kmp #183 reads them
     * in place and never moves them). The table arrived at 67, so a 0.1.0 install at 65 has none;
     * this is civil.ist's last standalone schema, 72.
     *
     * What the library does with them -- scrubs before clearing, keeps a revoked broadcast from being
     * rescheduled, registered or sent -- is giza-kmp's `HostLegacyMarkersJvmTest`, on a database
     * opened with the same names; those paths are internal to the library.
     */
    @Test
    fun `civil_ist's markers come through the migrations under its own owners`() {
        val walScrub = CivilistHost.legacyNames.walScrubMarkerOwners.single()
        val revoked = CivilistHost.legacyNames.revokedLinkPreviewOwners.single()
        createCivilist(72) {
            execSQL(
                "INSERT INTO `MarmotDeviceGroupBlob` (`ownerPublicKey`, `name`, `bytes`) VALUES " +
                    "('$walScrub', '$WAL_SCRUB_NAME', X'01'), ('$revoked', '$REVOKED_NAME', X'01')"
            )
        }

        val database: GizaDatabase = getRoomDatabase(
            Room.databaseBuilder<GizaDatabase>(name = dbFile.absolutePath),
            DatabaseSecretKeySource.EphemeralForTest,
        )
        try {
            runBlocking { assertEquals(ALICE, database.profileDao().getProfileByPublicKey(ALICE)?.publicKey) }
        } finally {
            database.close()
        }

        val connection = BundledSQLiteDriver().open(dbFile.absolutePath)
        try {
            assertEquals(librarySchemas.keys.max(), connection.scalarInt("PRAGMA user_version"))
            for ((owner, name) in listOf(walScrub to WAL_SCRUB_NAME, revoked to REVOKED_NAME)) {
                assertEquals(
                    1,
                    connection.scalarInt(
                        "SELECT COUNT(*) FROM `MarmotDeviceGroupBlob` WHERE `ownerPublicKey` = '$owner' AND `name` = '$name'"
                    ),
                    "$owner/$name",
                )
            }
        } finally {
            connection.close()
        }
    }

    /**
     * The last schema civil.ist shipped on its own is the library's schema of the same number, table
     * for table: the two were kept 1:1 (CLAUDE.md), so the library's migrations above it are civil.ist's.
     */
    @Test
    fun `civil_ist's last standalone schema is the library's of the same number`() {
        for (version in listOf(65, 72)) {
            assertEquals(
                librarySchemas.getValue(version).getValue("identityHash").jsonPrimitive.content,
                civilistSchema(version).getValue("identityHash").jsonPrimitive.content,
                "schema $version",
            )
        }
    }

    private companion object {
        const val ALICE = "a1ce000000000000000000000000000000000000000000000000000000000000"
        const val PROFILE_EVENT = "e0e0000000000000000000000000000000000000000000000000000000000000"
        const val ROOM = "0000000000000000000000000000000000000000000000000000000000000001"

        /** The names the library's MarmotEngine and LinkPreviewSettingsStore give these markers. */
        const val WAL_SCRUB_NAME = "pending_isolated_leave_wal_scrub"
        const val REVOKED_NAME = "link_preview_revoked:e1e1000000000000000000000000000000000000000000000000000000000000"
    }
}
