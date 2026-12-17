package mobi.giza.compose.managers

import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.relay.normalizer.NormalizedRelayUrl
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerSync
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import mobi.giza.compose.database.model.NostrEvent
import mobi.giza.compose.nostr.Relays
import mobi.giza.compose.nostr.confederation.ConfederationRitualEvents
import mobi.giza.compose.nostr.inbox.InboxAnnouncement

class ConfederationBridgeHardeningJvmTest {
    private val network = ConfederationPeople(
        adminsByGroup = listOf(listOf(11, 12), listOf(21, 22)),
        tag = 0x91,
    )
    private val target = 1

    @BeforeTest
    fun setUp() = runBlocking { network.setUp() }

    @AfterTest
    fun tearDown() = network.close()

    private fun relayList(relay: String, createdAt: Long): NostrEvent {
        val template = InboxAnnouncement.relaysTemplate(listOf(NormalizedRelayUrl(relay)), createdAt)
        val event = NostrSignerSync(KeyPair(network.groupKeys[target].value.toByteArray())).sign<Event>(
            template.createdAt, template.kind, template.tags, template.content,
        )
        return NostrEvent(
            id = event.id,
            pubKey = event.pubKey,
            kind = event.kind,
            tags = event.tags,
            content = event.content,
            sig = event.sig,
            createdAt = Instant.fromEpochSeconds(event.createdAt),
        )
    }

    private suspend fun store(event: NostrEvent) {
        network.device(11).db.nostrEventDao().upsert(event)
    }

    private suspend fun deliveryRelays(): List<String> {
        val device = network.device(11)
        val message = NostrSignerSync(KeyPair(device.nsec)).sign<Event>(
            Clock.System.now().epochSeconds,
            ConfederationRitualEvents.HOST_KEYS,
            arrayOf(arrayOf(ConfederationRitualEvents.PROPOSAL_TAG, network.proposalId)),
            "{}",
        )
        ConfederationBridge.heardInRoom(
            device.db,
            network.groups[0],
            ConfederationBridge.CarryScope.Ceremony(network.proposalId),
            listOf(message),
            device.person,
        )
        assertEquals(1, ConfederationBridge.sweep(device.db, device.person, device.nsec, Clock.System.now() + 10.minutes))
        return device.db.groupInboxDao().getPublicationsForRoom(network.groups[0])
            .single { it.recipientPublicKey == network.groups[target] }
            .relays
            .split(",")
    }

    @Test
    fun `an invalid stored 10050 cannot choose confederation delivery relays`() = runBlocking {
        store(relayList("wss://forged.example", Clock.System.now().epochSeconds).copy(sig = "0".repeat(128)))

        assertEquals(Relays.DefaultDMRelayList.map { it.url }, deliveryRelays())
    }

    @Test
    fun `a future-dated stored 10050 cannot choose confederation delivery relays`() = runBlocking {
        val future = Clock.System.now().epochSeconds + InboxAnnouncement.MAX_FUTURE_SKEW_SECONDS + 60
        store(relayList("wss://future.example", future))

        assertEquals(Relays.DefaultDMRelayList.map { it.url }, deliveryRelays())
    }

    @Test
    fun `a valid older 10050 still chooses relays beside rejected newer rows`() = runBlocking {
        val now = Clock.System.now().epochSeconds
        store(relayList("wss://older.example", now - 3600))
        store(relayList("wss://forged.example", now - 60).copy(sig = "0".repeat(128)))
        store(relayList("wss://future.example", now + InboxAnnouncement.MAX_FUTURE_SKEW_SECONDS + 60))

        assertEquals(listOf("wss://older.example/"), deliveryRelays())
    }
}
