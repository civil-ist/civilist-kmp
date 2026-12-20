package mobi.giza.compose.managers

import androidx.room3.Room
import com.vitorpamplona.crypto.xwing.XWing
import com.vitorpamplona.marmot.appComponents.CurrentProfileGroupFactory
import com.vitorpamplona.marmot.appComponents.NostrWelcomeWrapKeyV1
import com.vitorpamplona.marmot.features.deviceGroup.DeviceGroupTrust
import com.vitorpamplona.marmot.features.devicePairing.ConfirmedLink
import com.vitorpamplona.marmot.features.devicePairing.PairingMessage
import com.vitorpamplona.marmot.mip00KeyPackages.KeyPackageRotationManager
import com.vitorpamplona.marmot.mip00KeyPackages.KeyPackageUtils
import com.vitorpamplona.marmot.mip01Groups.MlsCiphersuite
import com.vitorpamplona.marmot.mip02Welcome.WelcomeGiftWrap
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import com.vitorpamplona.quartz.nip01Core.relay.normalizer.NormalizedRelayUrl
import com.vitorpamplona.quartz.nip01Core.signers.NostrSignerInternal
import com.vitorpamplona.quartz.nip01Core.tags.people.PTag
import com.vitorpamplona.quartz.nip17Dm.messages.ChatMessageEvent
import com.vitorpamplona.quartz.nip59Giftwrap.rumors.RumorAssembler
import com.vitorpamplona.quartz.nip59Giftwrap.seals.SealEvent
import com.vitorpamplona.quartz.nip59Giftwrap.wraps.GiftWrapEvent
import com.vitorpamplona.quartz.utils.TimeUtils
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import mobi.giza.compose.database.GizaDatabase
import mobi.giza.compose.database.builder.getRoomDatabase
import mobi.giza.compose.database.model.MarmotDeviceGroupState
import mobi.giza.compose.database.model.NostrEvent
import mobi.giza.compose.database.repository.DatabaseNostrRepository

class DeviceGroupRoutingGuardJvmTest {
    private val db = getRoomDatabase(Room.inMemoryDatabaseBuilder<GizaDatabase>())
    private val signer = NostrSignerInternal(KeyPair())

    @AfterTest
    fun close() = db.close()

    @Test
    fun confirmedLinkWrapsRemainHiddenWithoutAnEngine() = runBlocking<Unit> {
        val owner = signer.pubKey
        val groupId = "a".repeat(64)
        DeviceGroupStores(db, owner).trust.save(
            DeviceGroupTrust(
                ownSlot = "b".repeat(64),
                trustedGroupId = "c".repeat(64),
                trustedNostrGroupId = groupId,
            ),
        )
        val hidden = DeviceGroupDelivery.wrapWelcome(
            welcomeBytes = byteArrayOf(1),
            recipientPubKey = owner,
            keyPackageEventId = "d".repeat(64),
            relays = listOf(NormalizedRelayUrl("ws://127.0.0.1:8080")),
            nostrGroupId = groupId,
            signer = signer,
        ).giftWrapEvent
        val ordinary = DeviceGroupDelivery.wrapWelcome(
            welcomeBytes = byteArrayOf(2),
            recipientPubKey = owner,
            keyPackageEventId = "e".repeat(64),
            relays = listOf(NormalizedRelayUrl("ws://127.0.0.1:8080")),
            nostrGroupId = "f".repeat(64),
            signer = signer,
        ).giftWrapEvent

        assertTrue(DeviceGroupRoutingGuard.isHiddenGroup(db, owner, groupId))
        assertFalse(DeviceGroupRoutingGuard.isHiddenGroup(db, owner, "f".repeat(64)))
        assertTrue(DeviceGroupRoutingGuard.isHiddenWrap(db, owner, hidden, signer))
        assertFalse(DeviceGroupRoutingGuard.isHiddenWrap(db, owner, ordinary, signer))
        val pairing = DeviceGroupDelivery.wrapPairing(
            PairingMessage.Request("1".repeat(64), "2".repeat(64), "3".repeat(64), "4".repeat(64)),
            signer,
        )
        assertTrue(DeviceGroupRoutingGuard.isHiddenWrap(db, owner, pairing, signer))
    }

    @Test
    fun missingActiveSignerDoesNotTreatAllWrapsAsHidden() = runBlocking<Unit> {
        val account = KeyPair()
        val owner = account.pubKey.toHexKey()
        db.marmotDeviceGroupStateDao().insertIfAbsent(MarmotDeviceGroupState(owner, "1".repeat(64)))

        val peerKeys = KeyPair()
        val peerSigner = NostrSignerInternal(peerKeys)
        val rumor = RumorAssembler.assembleRumor(
            pubKey = peerSigner.pubKey,
            ev = ChatMessageEvent.build(
                msg = "hello",
                to = listOf(PTag(owner)),
                createdAt = TimeUtils.now(),
            ),
        )
        val seal = SealEvent.create(event = rumor, encryptTo = owner, signer = peerSigner)
        val ordinaryWrap = GiftWrapEvent.create(seal, owner)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            // activeIdentity is null -> signerOf(account) == null while hidden state exists
            val repo = DatabaseNostrRepository(db, scope, MutableStateFlow(null))
            repo.saveNostrEvent(
                nostrEvent = NostrEvent(
                    id = ordinaryWrap.id,
                    pubKey = ordinaryWrap.pubKey,
                    kind = ordinaryWrap.kind,
                    tags = ordinaryWrap.tags,
                    content = ordinaryWrap.content,
                    sig = ordinaryWrap.sig,
                    createdAt = Instant.fromEpochSeconds(ordinaryWrap.createdAt),
                ),
                relayURL = "wss://relay.invalid",
                synchronizationRelayURLs = listOf("wss://relay.invalid"),
                level = 0,
                activeKeyPair = account,
            )
            assertNotNull(db.nostrEventDao().getNostrEventById(ordinaryWrap.id))

            val groupId = "a".repeat(64)
            DeviceGroupStores(db, owner).trust.save(
                DeviceGroupTrust(
                    ownSlot = "b".repeat(64),
                    trustedGroupId = "c".repeat(64),
                    trustedNostrGroupId = groupId,
                ),
            )
            val localSigner = NostrSignerInternal(account)
            val pairingWrap = DeviceGroupDelivery.wrapPairing(
                PairingMessage.Request("1".repeat(64), "2".repeat(64), "3".repeat(64), "4".repeat(64)),
                localSigner,
            )
            val hiddenWelcomeWrap = DeviceGroupDelivery.wrapWelcome(
                welcomeBytes = byteArrayOf(9, 9, 9),
                recipientPubKey = owner,
                keyPackageEventId = "d".repeat(64),
                relays = listOf(NormalizedRelayUrl("ws://127.0.0.1:8080")),
                nostrGroupId = groupId,
                signer = localSigner,
            ).giftWrapEvent

            listOf(pairingWrap, hiddenWelcomeWrap).forEach { hiddenWrap ->
                repo.saveNostrEvent(
                    nostrEvent = NostrEvent(
                        id = hiddenWrap.id,
                        pubKey = hiddenWrap.pubKey,
                        kind = hiddenWrap.kind,
                        tags = hiddenWrap.tags,
                        content = hiddenWrap.content,
                        sig = hiddenWrap.sig,
                        createdAt = Instant.fromEpochSeconds(hiddenWrap.createdAt),
                    ),
                    relayURL = "wss://relay.invalid",
                    synchronizationRelayURLs = listOf("wss://relay.invalid"),
                    level = 0,
                    activeKeyPair = account,
                )
                assertNull(db.nostrEventDao().getNostrEventById(hiddenWrap.id))
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun kind442WelcomeTargetingLinkOrPendingRefIsHiddenWithoutMutatingRotationStore() = runBlocking<Unit> {
        val owner = signer.pubKey
        val stores = DeviceGroupStores(db, owner)
        val rotation = KeyPackageRotationManager(stores.keyPackageRotation, CurrentProfileGroupFactory.DEVICE_GROUP_SUPPORTED_COMPONENTS)
        val linkBundle = rotation.generateCurrentProfileKeyPackage(signer)
        rotation.recordPublishedEventId(KeyPackageUtils.PRIMARY_SLOT, "2".repeat(64))
        val linkRefHex = linkBundle.keyPackage.reference().toHexKey()
        val otherBundle = CurrentProfileGroupFactory.createKeyPackage(
            signer = signer,
            lastResort = true,
            ciphersuite = MlsCiphersuite.DEFAULT,
            supportedComponents = CurrentProfileGroupFactory.SUPPORTED_COMPONENTS,
            joinsFromTreeReference = false,
            welcomeWrapKey = XWing.generateKeyPair(),
        ) { emptyList() }
        val inviter = NostrSignerInternal(KeyPair())
        val group = CurrentProfileGroupFactory.createGroup(
            signer = inviter,
            nostrGroupId = ByteArray(32) { 0x33 },
            relays = listOf("ws://127.0.0.1:8080"),
            supportedComponents = GIZA_ORDINARY_SUPPORTED_COMPONENTS,
        )
        val linkWelcomeBytes = checkNotNull(group.addMember(linkBundle.keyPackage.toTlsBytes()).welcomeBytes)
        val otherWelcomeBytes = checkNotNull(group.addMember(otherBundle.keyPackage.toTlsBytes()).welcomeBytes)

        val hiddenPqWrap = WelcomeGiftWrap.wrapPqForRecipient(
            mlsWelcome = linkWelcomeBytes,
            wrapKey = (NostrWelcomeWrapKeyV1.presenceIn(linkBundle.keyPackage) as NostrWelcomeWrapKeyV1.Presence.Present).key,
            keyPackageRef = linkBundle.keyPackage.reference(),
            recipientPubKey = owner,
        )
        val unrelatedPqWrap = WelcomeGiftWrap.wrapPqForRecipient(
            mlsWelcome = otherWelcomeBytes,
            wrapKey = (NostrWelcomeWrapKeyV1.presenceIn(otherBundle.keyPackage) as NostrWelcomeWrapKeyV1.Presence.Present).key,
            keyPackageRef = otherBundle.keyPackage.reference(),
            recipientPubKey = owner,
        )

        stores.trust.save(
            DeviceGroupTrust(
                ownSlot = "b".repeat(64),
                pendingLink = DeviceGroupTrust.PendingLink(
                    link = ConfirmedLink(
                        sessionId = "1".repeat(64),
                        keyPackageEventId = "2".repeat(64),
                        keyPackageRef = linkRefHex,
                        deviceGroupId = "3".repeat(32),
                        welcomeSenderKey = "4".repeat(64),
                        existingDeviceSlot = "5".repeat(64),
                    ),
                    waitUntil = TimeUtils.now() + 600,
                ),
            ),
        )

        val snapshotBefore = assertNotNull(stores.keyPackageRotation.load())
        assertTrue(DeviceGroupRoutingGuard.isHiddenWrap(db, owner, hiddenPqWrap, signer))
        assertFalse(DeviceGroupRoutingGuard.isHiddenWrap(db, owner, unrelatedPqWrap, signer))
        val snapshotAfter = assertNotNull(stores.keyPackageRotation.load())
        assertTrue(snapshotBefore.contentEquals(snapshotAfter), "Routing guard must be strictly read-only")
    }
}
