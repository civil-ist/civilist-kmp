package ist.civil.compose.database.repository

import androidx.room3.Room
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import ist.civil.compose.database.CivilistDatabase
import ist.civil.compose.database.builder.getRoomDatabase
import ist.civil.compose.database.model.ChatRoom
import ist.civil.compose.database.model.DkgParticipantMessage
import ist.civil.compose.database.model.DkgSession
import ist.civil.compose.database.model.FrostSignerMessage
import ist.civil.compose.database.model.FrostSigningSession
import ist.civil.compose.database.model.KeyShareGeneration
import ist.civil.compose.database.model.KeyShareMember
import ist.civil.compose.database.model.types.DkgRitualStage
import ist.civil.compose.database.model.types.FrostSigningStage
import ist.civil.compose.database.model.types.FrostSigningSubject
import ist.civil.compose.database.model.types.ShareGenerationState
import ist.civil.compose.database.model.types.ShareStanding
import ist.civil.compose.managers.MarmotStandIn
import ist.civil.compose.nostr.dkg.DkgRitualEvents
import ist.civil.compose.nostr.frost.FrostSigningEvents

class FrostSigningShareHoldersJvmTest {

    private val db: CivilistDatabase = getRoomDatabase(Room.inMemoryDatabaseBuilder<CivilistDatabase>())

    @AfterTest
    fun closeDb() = db.close()

    @Test
    fun `observeShareHolders and signerTallies include promoted LIVE KeyShareMembers on generation 1 and exclude STALE`() = runBlocking {
        val alice = MarmotStandIn()
        val bob = MarmotStandIn()
        val carol = MarmotStandIn()
        MarmotStandIn.seedProfile(db, alice.hex, "Alice")
        MarmotStandIn.seedProfile(db, bob.hex, "Bob")
        MarmotStandIn.seedProfile(db, carol.hex, "Carol")

        val roomId = alice.createGroup("governed")
        db.chatRoomDao().upsert(
            ChatRoom(
                id = roomId,
                userPublicKey = bob.hex,
                subject = "governed",
                description = null,
                mlsGroupState = null,
            )
        )

        val keyId = "k".repeat(64)
        val pk = "02" + "1".repeat(64)
        db.dkgSessionDao().upsert(
            DkgSession(
                id = keyId,
                chatRoomId = roomId,
                coordinatorPublicKey = alice.hex,
                userPublicKey = bob.hex,
                threshold = 2,
                participantCount = 2,
                stage = DkgRitualStage.COMPLETE,
                hostPublicKey = "02" + "9".repeat(64),
                round1Random = "00".repeat(32),
                round2AuxRandom = "00".repeat(32),
                thresholdPublicKey = pk,
            )
        )
        // Original DKG only had Alice (not Bob or Carol).
        db.dkgSessionDao().upsert(
            DkgParticipantMessage(
                sessionId = keyId,
                participantPublicKey = alice.hex,
                kind = DkgRitualEvents.HOST_KEY,
                payload = "02" + "2".repeat(64),
            )
        )

        // Generation 1: Alice (LIVE), Bob (promoted LIVE), Carol (STALE).
        db.keyShareDao().upsert(
            KeyShareGeneration(
                dkgSessionId = keyId,
                generation = 1,
                secretShare = null,
                publicShares = listOf(pk, pk, pk).joinToString(","),
                state = ShareGenerationState.ACTIVE,
                activatedAt = Instant.fromEpochSeconds(10L),
            )
        )
        db.keyShareDao().upsert(
            listOf(
                KeyShareMember(keyId, 1, 0, alice.hex, "02" + "2".repeat(64), ShareStanding.LIVE),
                KeyShareMember(keyId, 1, 1, bob.hex, "02" + "3".repeat(64), ShareStanding.LIVE),
                KeyShareMember(keyId, 1, 2, carol.hex, "02" + "4".repeat(64), ShareStanding.STALE),
            )
        )

        val repo = DatabaseFrostSigningRepository(db, CoroutineScope(Dispatchers.Unconfined))

        // Generation 0 / null still reads DkgParticipantMessage.
        assertEquals(setOf(alice.hex), repo.observeShareHolders(keyId, null).first())
        assertEquals(setOf(alice.hex), repo.observeShareHolders(keyId, 0).first())

        // Generation 1 reads LIVE KeyShareMember rows (Alice + Bob, not STALE Carol).
        assertEquals(setOf(alice.hex, bob.hex), repo.observeShareHolders(keyId, 1).first())

        // Signer tallies for generation 1 count Alice + Bob's nonces and exclude Carol's.
        val sessionId = "s".repeat(64)
        db.frostSigningSessionDao().upsert(
            FrostSigningSession(
                id = sessionId,
                chatRoomId = roomId,
                dkgSessionId = keyId,
                coordinatorPublicKey = alice.hex,
                userPublicKey = bob.hex,
                threshold = 2,
                participantCount = 3,
                signerId = 1,
                generation = 1,
                stage = FrostSigningStage.COLLECTING_NONCES,
                subject = FrostSigningSubject.EVENTS,
            )
        )
        db.frostSigningSessionDao().upsert(
            FrostSignerMessage(sessionId, alice.hex, FrostSigningEvents.NONCE, "n1")
        )
        db.frostSigningSessionDao().upsert(
            FrostSignerMessage(sessionId, bob.hex, FrostSigningEvents.NONCE, "n2")
        )
        db.frostSigningSessionDao().upsert(
            FrostSignerMessage(sessionId, carol.hex, FrostSigningEvents.NONCE, "n3")
        )

        val tallies = repo.observeSignerTalliesForChatRoom(roomId).first()
        val nonceTally = tallies.single { it.sessionId == sessionId && it.kind == FrostSigningEvents.NONCE }
        assertEquals(2, nonceTally.members)
    }
}
