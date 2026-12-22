package mobi.giza.compose.nostr.frost

import com.vitorpamplona.quartz.marmot.mip03GroupMessages.GroupEvent
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.core.toHexKey
import com.vitorpamplona.quartz.nip01Core.crypto.KeyPair
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GovernanceEventsTest {
    private val sender = KeyPair()
    private val roomId = KeyPair().pubKey.toHexKey()

    private fun innerCommit() = signedTestEvent(
        signer = sender,
        kind = GroupEvent.KIND,
        tags = arrayOf(arrayOf("h", roomId)),
        content = "encrypted-commit",
    )

    private fun envelope(content: String, kind: Int = OwnCommitEvent.KIND) = signedTestEvent(
        signer = sender,
        kind = kind,
        tags = OwnCommitEvent.assembleTags(roomId, 11),
        content = content,
    )

    @Test
    fun ownCommitTagsAndInnerCommitRoundTrip() {
        val inner = innerCommit()
        val envelope = envelope(inner.toJson())

        assertEquals(listOf(listOf("d", roomId), listOf("epoch", "11")), envelope.tags.map { it.toList() })
        assertEquals(roomId, GovernanceEvents.roomOf(envelope))
        assertEquals(11, GovernanceEvents.epochOf(envelope))
        val decoded = GovernanceEvents.innerCommitOf(envelope)
        assertEquals(inner.id, decoded?.id)
        assertEquals(inner.content, decoded?.content)
        assertTrue(GovernanceEvents.ALL.containsAll(setOf(OwnCommitEvent.KIND, GovernanceCarrierEvent.KIND)))
    }

    @Test
    fun malformedWrongKindAndTamperedInnerCommitAreRejected() {
        val inner = innerCommit()
        val invalid = listOf(
            "",
            "not json",
            "{}",
            signedTestEvent(sender, GovernanceStatementEvent.KIND).toJson(),
            copyEvent(inner, content = "changed").toJson(),
            copyEvent(inner, id = "0".repeat(64)).toJson(),
            copyEvent(inner, sig = "f".repeat(128)).toJson(),
        )

        invalid.forEach { assertNull(GovernanceEvents.innerCommitOf(envelope(it))) }
    }

    @Test
    fun carrierRoundTripsStatementAndRejectsOtherPayloads() {
        val statement = signedTestEvent(KeyPair(), GovernanceStatementEvent.KIND, content = "statement")
        val carrier = signedTestEvent(
            signer = sender,
            kind = GovernanceCarrierEvent.KIND,
            tags = GovernanceCarrierEvent.assembleTags(roomId),
            content = statement.toJson(),
        )

        assertEquals(statement.toJson(), GovernanceCarrierEvent.statementOf(carrier)?.toJson())
        assertNull(GovernanceCarrierEvent.statementOf(copyEvent(carrier, content = "not-json")))
        assertNull(GovernanceCarrierEvent.statementOf(copyEvent(carrier, content = innerCommit().toJson())))
    }

    @Test
    fun roomAndEpochReadersUseFirstCompleteTagAndRejectMalformedEpoch() {
        val event = signedTestEvent(
            sender,
            OwnCommitEvent.KIND,
            tags = arrayOf(arrayOf("d"), arrayOf("epoch", "bad"), arrayOf("d", roomId), arrayOf("epoch", "12")),
        )

        assertEquals(roomId, GovernanceEvents.roomOf(event))
        assertNull(GovernanceEvents.epochOf(event))
    }

    @Test
    fun promotionTagsPreserveRequiredAndOptionalBindings() {
        val target = "aa".repeat(32)
        val offerId = "bb".repeat(32)
        val host = "cc".repeat(32)

        assertEquals(
            listOf(listOf("d", roomId), listOf("target", target)),
            PromotionEvents.offerTags(roomId, target).map { it.toList() },
        )
        assertEquals(
            listOf(
                listOf("d", roomId), listOf("offer", offerId), listOf("host", host),
                listOf("member_incarnation", "incarnation-2"), listOf("offer_epoch", "9"),
            ),
            PromotionEvents.acceptTags(roomId, offerId, host, "incarnation-2", 9).map { it.toList() },
        )
        assertContentEquals(arrayOf("d", roomId), PromotionEvents.stepDownTags(roomId)[0])
        assertEquals("first", PromotionEvents.value(arrayOf(arrayOf("target", "first"), arrayOf("target", "second")), "target"))
    }

    @Test
    fun statementKindCheckIsExact() {
        assertTrue(GovernanceStatementEvent.isGovernanceStatementKind(GovernanceStatementEvent.KIND))
        assertEquals(false, GovernanceStatementEvent.isGovernanceStatementKind(OwnCommitEvent.KIND))
    }
}
