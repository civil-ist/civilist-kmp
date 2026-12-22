package mobi.giza.compose.database.repository

import androidx.room3.Room
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerSync
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mobi.giza.compose.database.GizaDatabase
import mobi.giza.compose.database.builder.getRoomDatabase
import mobi.giza.compose.database.model.GiftWrapPayload
import mobi.giza.compose.database.model.NostrEvent
import mobi.giza.compose.database.model.Profile
import mobi.giza.compose.database.model.intermdiate.LocalChatRoom
import mobi.giza.compose.nostr.NotesToSelf

/**
 * docs/notes-to-self.md: a note written on one device, and what a second device holding the same
 * key makes of it.
 *
 * Two in-memory databases stand in for two installs of one profile. The note travels as the real
 * wrap the first device sealed to itself, handed to the second through the same funnel a relay's
 * event takes.
 */
class NotesToSelfJvmTest {

    private val keys = KeyPair()
    private val user = keys.pubKey.toHexKey()
    private val relay = "wss://relay.example"

    private val deviceA: GizaDatabase = getRoomDatabase(Room.inMemoryDatabaseBuilder<GizaDatabase>())
    private val deviceB: GizaDatabase = getRoomDatabase(Room.inMemoryDatabaseBuilder<GizaDatabase>())

    @AfterTest
    fun close() {
        deviceA.close()
        deviceB.close()
    }

    private fun repository(db: GizaDatabase) = DatabaseChatRepository(database = db, scope = CoroutineScope(Dispatchers.Unconfined))

    private suspend fun seedProfile(db: GizaDatabase) {
        val nostrEventId = user.take(63) + "f"
        db.nostrEventDao().upsert(NostrEvent(id = nostrEventId, pubKey = user, kind = 0, tags = emptyArray(), content = "{}", sig = "0".repeat(128)))
        db.profileDao().upsert(Profile(publicKey = user, userName = "me", nostrEventId = nostrEventId))
    }

    private suspend fun notesRoom(db: GizaDatabase): LocalChatRoom {
        seedProfile(db)
        return assertNotNull(db.nostrNip17Dao().createNip17ChatRoom(user, emptyList()))
    }

    private suspend fun onlyNote(db: GizaDatabase, room: LocalChatRoom): GiftWrapPayload =
        db.giftWrapPayloadDao().getByChatRoomAndKinds(room.chatRoom.id, listOf(14)).single()

    /**
     * Writes [text] as [db]'s first note and returns the wraps it sealed, as a relay would hold
     * them. A seal does not name its payload, so this only works for a device's first note.
     */
    private suspend fun writeNote(db: GizaDatabase, text: String): List<NostrEvent> {
        val room = notesRoom(db)
        val repository = repository(db)
        repository.sendChatMessage(text = text, localChatRoom = room)
        val payload = onlyNote(db, room)
        repository.sealGiftWrapPayload(payload, NostrSignerSync(keys))
        return db.giftWrapSealDao().getAllGiftWrapSeals()
            .map { seal -> assertNotNull(db.nostrEventDao().getNostrEventById(assertNotNull(seal.giftWrapMessageId))) }
    }

    private suspend fun receive(db: GizaDatabase, wrap: NostrEvent) = db.nostrDao().storeNostrEvent(
        nostrEvent = wrap,
        relayURL = relay,
        synchronizationRelayURLs = listOf(relay),
        level = 0,
        activeKeyPair = keys,
    )

    @Test
    fun `the room of one is the notes room`() = runBlocking {
        val room = notesRoom(deviceA)
        assertEquals(NotesToSelf.roomIdFor(user), room.chatRoom.id)
        assertTrue(room.isNotesToSelf)
    }

    @Test
    fun `a note is sealed once, to its author`() = runBlocking {
        val wraps = writeNote(deviceA, "milk")
        assertEquals(1, wraps.size)
        assertEquals(listOf(user), wraps.single().tags.filter { it[0] == "p" }.map { it[1] })
    }

    // -- Pinned at Phase 1: today's behaviour, which Phase 2 changes. --

    @Test
    fun `today a note's rumor names nobody`() = runBlocking {
        writeNote(deviceA, "milk")
        val payload = onlyNote(deviceA, notesRoom(deviceA))
        assertTrue(payload.tags.none { it[0] == "p" }, "the rumor carries a p tag: ${payload.tags.map { it.toList() }}")
    }

    @Test
    fun `today a second device files nothing of what the first wrote`() = runBlocking {
        val wrap = writeNote(deviceA, "milk").single()
        seedProfile(deviceB)
        receive(deviceB, wrap)

        val room = assertNotNull(deviceB.chatRoomDao().findChatRoomById(NotesToSelf.roomIdFor(user)))
        assertTrue(deviceB.chatMessageDao().getChatMessagesByChatRoomId(room.chatRoom.id).isEmpty())
    }
}
