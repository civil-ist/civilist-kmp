package mobi.giza.compose.managers

import androidx.room3.Room
import com.vitorpamplona.marmot.client.MarmotManager
import com.vitorpamplona.marmot.client.MarmotPublisher
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerInternal
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlinx.coroutines.runBlocking
import mobi.giza.compose.ExperimentalFeatures
import mobi.giza.compose.database.GizaDatabase
import mobi.giza.compose.database.builder.getRoomDatabase

class MarmotProfileLifecycleJvmTest {
    private val db = getRoomDatabase(Room.inMemoryDatabaseBuilder<GizaDatabase>())

    @AfterTest
    fun close() = db.close()

    private fun enable(owner: KeyPair, token: Any) {
        db.prepareMarmotEngineForIdentity(
            deviceGroupOwner = owner.pubKey.toHexKey(),
            identityToken = token,
            factory = { database ->
                val stores = DeviceGroupStores(database, owner.pubKey.toHexKey())
                MarmotEngine(
                    database = database,
                    deviceStores = stores,
                    managerFactory = { store, obligations ->
                        MarmotManager(
                            signer = NostrSignerInternal(owner),
                            store = store,
                            messageStore = null,
                            keyPackageStore = stores.keyPackageRotation,
                            publisher = MarmotPublisher { _, _ -> true },
                            publishObligationStore = obligations,
                            deviceGroupConfig = stores.config(listOf("wss://relay.invalid")),
                        )
                    },
                )
            },
        )
    }

    @Test
    fun deviceGroupsAreOffUnlessExplicitlyEnabled() {
        val previous = ExperimentalFeatures.deviceGroupsOverride
        try {
            ExperimentalFeatures.deviceGroupsOverride = null
            assertFalse(ExperimentalFeatures.deviceGroups)
            ExperimentalFeatures.deviceGroupsOverride = false
            assertFalse(ExperimentalFeatures.deviceGroups)
        } finally {
            ExperimentalFeatures.deviceGroupsOverride = previous
        }
    }

    @Test
    fun profileTransitionsRetireOnlyOwnerScopedEngines() = runBlocking<Unit> {
        val default = db.marmotEngine
        db.prepareMarmotEngineForIdentity()
        assertSame(default, db.marmotEngine)

        val a = KeyPair()
        val tokenA = Any()
        enable(a, tokenA)
        val enabledA = db.marmotEngine
        assertNotSame(default, enabledA)
        enabledA.ensureRestored()
        enable(a, tokenA)
        assertSame(enabledA, db.marmotEngine)

        enable(a, Any())
        val replacementA = db.marmotEngine
        assertNotSame(enabledA, replacementA)
        assertFailsWith<IllegalStateException> { enabledA.ensureRestored() }
        assertFailsWith<IllegalStateException> { enabledA.store.listGroups() }
        assertFailsWith<IllegalStateException> { enabledA.gate.restore() }

        val b = KeyPair()
        enable(b, Any())
        val enabledB = db.marmotEngine
        assertNotSame(replacementA, enabledB)
        assertFailsWith<IllegalStateException> { replacementA.store.listGroups() }

        db.prepareMarmotEngineForIdentity()
        val restoredDefault = db.marmotEngine
        assertNotSame(default, restoredDefault)
        assertNull(restoredDefault.manager)
        assertFailsWith<IllegalStateException> { enabledB.ensureRestored() }
    }
}
