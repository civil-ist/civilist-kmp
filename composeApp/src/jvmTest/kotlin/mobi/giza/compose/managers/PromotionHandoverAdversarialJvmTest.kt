package mobi.giza.compose.managers

import androidx.room3.Room
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mobi.giza.compose.ExperimentalFeatures
import mobi.giza.compose.database.GizaDatabase
import mobi.giza.compose.database.builder.getRoomDatabase
import mobi.giza.compose.database.model.DkgSession
import mobi.giza.compose.database.model.KeyShareGeneration
import mobi.giza.compose.database.model.KeyShareMember
import mobi.giza.compose.database.model.MarmotInnerEvent
import mobi.giza.compose.database.model.intermdiate.LocalChatRoom
import mobi.giza.compose.database.model.types.DkgRitualStage
import mobi.giza.compose.database.model.types.ShareGenerationState
import mobi.giza.compose.database.model.types.ShareStanding
import mobi.giza.compose.extensions.toHex
import mobi.giza.compose.nostr.frost.GroupKeyStateEvent
import mobi.giza.compose.nostr.frost.PromotionEvents

class PromotionHandoverAdversarialJvmTest {
    private val db: GizaDatabase = getRoomDatabase(Room.inMemoryDatabaseBuilder<GizaDatabase>())
    private val adminKeys = KeyPair()
    private val nonAdminKeys = KeyPair()
    private val myKeys = KeyPair()
    private val memberKeys = List(3) { KeyPair() }
    private val material = GroupFixtures.keyMaterial("d317a")
    private val keyId = "d".repeat(64)
    private val admin = adminKeys.pubKey.toHexKey()
    private val nonAdmin = nonAdminKeys.pubKey.toHexKey()
    private val me = myKeys.pubKey.toHexKey()
    private val myHost = ChillDkgRitualManager.deriveHostPublicKey(myKeys.privKey!!).value.toHex()
    private val thresholdPublicKey = GroupFixtures.thresholdKeyOf(material)
    private val roomId = GroupFixtures.roomOf(material)
    private val extendedTable = PromotionManager.extended(material.publicShares, 2)
    private lateinit var room: LocalChatRoom
    private lateinit var establishedRoster: List<KeyShareMember>

    @BeforeTest
    fun setUp() = runBlocking {
        ExperimentalFeatures.shareRefreshOverride = true
        room = GroupFixtures.signingRoom(db, material, members = listOf(admin, me), holdsShare = false)
        db.dkgSessionDao().upsert(
            DkgSession(
                id = keyId,
                chatRoomId = roomId,
                coordinatorPublicKey = admin,
                userPublicKey = me,
                threshold = 2,
                participantCount = 3,
                stage = DkgRitualStage.COMPLETE,
                hostPublicKey = myHost,
                round1Random = "00".repeat(32),
                round2AuxRandom = "00".repeat(32),
                thresholdPublicKey = thresholdPublicKey,
            )
        )
        db.keyShareDao().upsert(
            KeyShareGeneration(
                dkgSessionId = keyId,
                generation = 1,
                secretShare = null,
                publicShares = material.publicShares.joinToString(",") { it.value.toHex() },
                state = ShareGenerationState.ACTIVE,
                activatedAt = Instant.fromEpochSeconds(10),
            )
        )
        db.keyShareDao().upsert(
            memberKeys.mapIndexed { id, keys ->
                KeyShareMember(
                    dkgSessionId = keyId,
                    generation = 1,
                    participantId = id,
                    memberPublicKey = keys.pubKey.toHexKey(),
                    hostPublicKey = ChillDkgRitualManager.deriveHostPublicKey(keys.privKey!!).value.toHex(),
                    standing = ShareStanding.LIVE,
                )
            }
        )
        establishedRoster = db.keyShareDao().getMembers(keyId, 1)
    }

    @AfterTest
    fun tearDown() {
        ExperimentalFeatures.shareRefreshOverride = null
        db.close()
    }

    private fun honestRoster(): List<KeyShareMember> = establishedRoster + KeyShareMember(
        dkgSessionId = keyId,
        generation = 1,
        participantId = 3,
        memberPublicKey = me,
        hostPublicKey = myHost,
        standing = ShareStanding.STALE,
    )

    private fun signedKeyState(): Event {
        val binding = GroupKeyStateEvent.MemberBinding(3, me, myHost)
        return GroupFixtures.signedAsRoom(
            material = material,
            kind = GroupKeyStateEvent.KIND,
            tags = GroupKeyStateEvent.assembleTags(
                chatRoomId = roomId,
                dkgSessionId = keyId,
                generation = GroupKeyStateEvent.ShareGenerationTags(
                    generation = 1,
                    publicSharesHash = ShareGenerations.publicSharesHash(extendedTable),
                    refreshId = null,
                    retiredIds = emptyList(),
                    bindings = listOf(binding),
                ),
            ),
            content = thresholdPublicKey,
        )
    }

    private fun handover(id: Char, sender: String, roster: List<KeyShareMember>): MarmotInnerEvent {
        val content = buildJsonObject {
            put("key", keyId)
            put("generation", 1)
            put("threshold", 2)
            put("thresholdPublicKey", thresholdPublicKey)
            put("publicShares", buildJsonArray { extendedTable.forEach { add(JsonPrimitive(it.value.toHex())) } })
            put("roster", JsonArray(roster.map { entry ->
                buildJsonArray {
                    add(JsonPrimitive(entry.participantId))
                    add(JsonPrimitive(entry.memberPublicKey))
                    add(JsonPrimitive(entry.hostPublicKey))
                    add(JsonPrimitive(entry.standing.name))
                }
            }))
            put("keyState", signedKeyState().toJson())
        }.toString()
        return MarmotInnerEvent(
            id = id.toString().repeat(64),
            publicKey = sender,
            kind = PromotionEvents.HANDOVER,
            createdAt = Instant.fromEpochSeconds(100),
            tags = PromotionEvents.handoverTags(roomId, me),
            content = content,
            chatRoomId = roomId,
        )
    }

    private suspend fun deliver(handover: MarmotInnerEvent) {
        db.marmotInnerEventDao().upsert(handover)
    }

    @Test
    fun `an extended handover never rewrites established roster rows`() = runBlocking {
        val attackerHost = ChillDkgRitualManager.deriveHostPublicKey(nonAdminKeys.privKey!!).value.toHex()
        val tampered = honestRoster().map { entry ->
            if (entry.participantId == 0) {
                entry.copy(memberPublicKey = nonAdmin, hostPublicKey = attackerHost, standing = ShareStanding.RETIRED)
            } else {
                entry
            }
        }
        val incoming = handover('a', admin, tampered)
        deliver(incoming)

        PromotionManager.takeHandover(db, room, me, myKeys.privKey!!, incoming)

        val stored = db.keyShareDao().getMembers(keyId, 1)
        assertEquals(establishedRoster, stored.filter { it.participantId < 3 })
        val added = assertNotNull(stored.singleOrNull { it.participantId == 3 })
        assertEquals(me, added.memberPublicKey)
        assertEquals(myHost, added.hostPublicKey)
        assertEquals(ShareStanding.STALE, added.standing)
        assertEquals(
            extendedTable.joinToString(",") { it.value.toHex() },
            db.keyShareDao().getGeneration(keyId, 1)?.publicShares,
        )
        assertEquals(1, db.shareRepairDao().getSessionsForKey(keyId).size)
        assertTrue(PromotionManager.handoversToMe(db, me).isEmpty())
    }

    @Test
    fun `a new roster entry must match its signed binding before an authentic retry succeeds`() = runBlocking {
        val wrongBinding = honestRoster().map { entry ->
            if (entry.participantId == 3) entry.copy(memberPublicKey = nonAdmin) else entry
        }
        val forged = handover('b', admin, wrongBinding)
        deliver(forged)

        PromotionManager.takeHandover(db, room, me, myKeys.privKey!!, forged)

        assertEquals(establishedRoster, db.keyShareDao().getMembers(keyId, 1))
        assertEquals(
            material.publicShares.joinToString(",") { it.value.toHex() },
            db.keyShareDao().getGeneration(keyId, 1)?.publicShares,
        )
        assertTrue(db.shareRepairDao().getSessionsForKey(keyId).isEmpty())

        val authentic = handover('c', admin, honestRoster())
        deliver(authentic)
        val retry = PromotionManager.handoversToMe(db, me).single { it.id == authentic.id }
        PromotionManager.takeHandover(db, room, me, myKeys.privKey!!, retry)

        val added = assertNotNull(db.keyShareDao().getMembers(keyId, 1).singleOrNull { it.participantId == 3 })
        assertEquals(me, added.memberPublicKey)
        assertEquals(myHost, added.hostPublicKey)
        assertEquals(ShareStanding.STALE, added.standing)
        assertEquals(1, db.shareRepairDao().getSessionsForKey(keyId).size)
    }

    @Test
    fun `a non-admin sender is ignored and a later current-admin handover succeeds`() = runBlocking {
        deliver(handover('d', nonAdmin, honestRoster()))
        assertTrue(PromotionManager.handoversToMe(db, me).isEmpty())
        assertEquals(establishedRoster, db.keyShareDao().getMembers(keyId, 1))

        val authentic = handover('e', admin, honestRoster())
        deliver(authentic)
        val pending = PromotionManager.handoversToMe(db, me)
        assertEquals(listOf(authentic.id), pending.map { it.id })

        PromotionManager.takeHandover(db, room, me, myKeys.privKey!!, pending.single())

        assertEquals(establishedRoster, db.keyShareDao().getMembers(keyId, 1).filter { it.participantId < 3 })
        assertNotNull(db.keyShareDao().getMembers(keyId, 1).singleOrNull { it.participantId == 3 })
        assertEquals(1, db.shareRepairDao().getSessionsForKey(keyId).size)
        assertTrue(PromotionManager.handoversToMe(db, me).isEmpty())
    }
}
