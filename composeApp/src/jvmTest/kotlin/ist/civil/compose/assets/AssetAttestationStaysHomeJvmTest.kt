package ist.civil.compose.assets

import androidx.room3.Room
import com.vitorpamplona.quartz.nip01Core.core.Event
import ist.civil.compose.database.CivilistDatabase
import ist.civil.compose.database.CivilistProductDatabase
import ist.civil.compose.database.builder.getProductRoomDatabase
import ist.civil.compose.database.builder.getRoomDatabase
import ist.civil.compose.database.model.ChatRoom
import ist.civil.compose.database.model.NostrEvent
import ist.civil.compose.database.model.intermdiate.LocalChatRoom
import ist.civil.compose.database.repository.DatabaseAssetRepository
import ist.civil.compose.exceptions.LocalOnlyEventException
import ist.civil.compose.identity.Identity
import ist.civil.compose.managers.FrostSigningManager
import ist.civil.compose.nostr.MarmotDirectMessage
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerInternal
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerSync
import java.io.File
import kotlin.test.assertTrue
import ist.civil.compose.network.dto.RelayDTO
import ist.civil.compose.network.relays.RelayPool
import ist.civil.compose.network.sockets.NostrSocketClient
import ist.civil.compose.network.sockets.NostrSocketClientFactory
import ist.civil.compose.network.sockets.SocketConnectionClosedCallback
import ist.civil.compose.network.sockets.SocketConnectionOpenedCallback
import ist.civil.compose.network.sockets.SocketConnectionReopenedCallback
import ist.civil.compose.network.sockets.buildNostrEVENTMessage
import ist.civil.compose.repository.CachingImportRepository
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

/**
 * docs/asset-management.md, Phase 3: a real attestation, offered to every path that could send
 * it. Each refuses, out loud, and nothing reaches a socket.
 */
class AssetAttestationStaysHomeJvmTest {
    private val productDb: CivilistProductDatabase =
        getProductRoomDatabase(Room.inMemoryDatabaseBuilder<CivilistProductDatabase>())
    private val auxDb: CivilistDatabase =
        getRoomDatabase(Room.inMemoryDatabaseBuilder<CivilistDatabase>())

    @AfterTest
    fun closeDb() {
        productDb.close()
        auxDb.close()
    }

    private val me = AssetTestSupport.signingIdentity("stays-home")
    private val active = MutableStateFlow<Identity?>(me)
    private val repository = DatabaseAssetRepository(productDb, active)
    private val attestor = AssetAttestor(productDb, active)

    private fun signed(): Event = runBlocking {
        val now = Instant.fromEpochSeconds(1_797_811_200)
        val record = AssetDraft(name = "Gold coins", quantity = "10", estimateAmount = "1.0000", estimateCurrency = "XAU")
            .toRecord(repository.newId(), me.nostrPublicKey, now, now, LocalDate(2026, 12, 21))
        repository.saveAsset(record, emptySet())
        Event.fromJson(attestor.sign(record).signedEventJson)
    }

    @Test
    fun `an EVENT frame is never built for it`() {
        val event = signed()
        val json = Json.parseToJsonElement(event.toJson()).jsonObject
        val refused = assertFailsWith<LocalOnlyEventException> { json.buildNostrEVENTMessage() }
        assertEquals(30450, refused.kind)
    }

    @Test
    fun `the relay pool refuses it before it opens a socket`(): Unit = runBlocking {
        val sockets = mutableListOf<String>()
        val factory = object : NostrSocketClientFactory {
            override fun create(
                wssUrl: String,
                incomingCompressionEnabled: Boolean,
                onSocketConnectionOpened: SocketConnectionOpenedCallback?,
                onSocketConnectionClosed: SocketConnectionClosedCallback?,
                onSocketConnectionReopened: SocketConnectionReopenedCallback?,
            ): NostrSocketClient {
                sockets += wssUrl
                error("no socket is opened for a local-only event")
            }
        }
        val pool = RelayPool(
            nostrSocketClientFactory = factory,
            cachingImportRepository = CachingImportRepository.NO_OP_CACHING_IMPORT_REPOSITORY,
            scope = CoroutineScope(Dispatchers.Unconfined),
        )
        try {
            val row = NostrEvent.fromEvent(signed())!!
            assertFailsWith<LocalOnlyEventException> {
                pool.publishEvent(row, setOf(RelayDTO(url = "wss://relay.example", read = true, write = true)))
            }
            assertEquals(emptyList(), sockets)
        } finally {
            pool.closePool()
        }
    }

    @Test
    fun `it is never wrapped for a direct message`(): Unit = runBlocking {
        val event = signed()
        val recipient = AssetTestSupport.signingIdentity("recipient").nostrPublicKey
        val local = NostrSignerSync(KeyPair(privKey = AssetTestSupport.key("stays-home").value.toByteArray()))
        assertFailsWith<LocalOnlyEventException> {
            MarmotDirectMessage.wrap(local, recipient, event.kind, event.createdAt, event.tags, event.content)
        }
        assertFailsWith<LocalOnlyEventException> {
            MarmotDirectMessage.wrap(NostrSignerInternal(local.keyPair), recipient, event.kind, event.createdAt, event.tags, event.content)
        }
    }

    /**
     * The NIP-17 sender and the Marmot sender need a live room and group to call, so their refusal
     * is checked where it stands: if either line goes, this fails and says which.
     */
    @Test
    fun `the NIP-17 and Marmot senders refuse it first`() {
        val root = File("src/commonMain/kotlin/ist/civil/compose")
        for ((path, expected) in listOf(
            "database/repository/DatabaseChatRepository.kt" to """LocalOnlyKinds.refuse(current.kind, "a gift wrap")""",
            "database/dao/MarmotOutboundDao.kt" to """LocalOnlyKinds.refuse(marmotInnerEvent.kind, "a Marmot message")""",
        )) {
            val count = Regex(Regex.escape(expected)).findAll(root.resolve(path).readText()).count()
            assertTrue(count >= 1, "$path no longer refuses a local-only kind")
        }
    }

    @Test
    fun `a group is never asked to sign one`(): Unit = runBlocking {
        val event = signed()
        val room = LocalChatRoom(
            chatRoom = ChatRoom(id = "11".repeat(32), userPublicKey = me.nostrPublicKey, subject = null, description = null, mlsGroupState = null),
        )
        assertFailsWith<LocalOnlyEventException> {
            FrostSigningManager.proposeSigning(auxDb, room, me.nostrPublicKey, event.kind, event.tags, event.content)
        }
    }
}
