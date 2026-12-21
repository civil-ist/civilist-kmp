package ist.civil.compose.bunker

import com.vitorpamplona.marmot.foundation.appEvents.MarmotAppEvent
import com.vitorpamplona.quartz.marmot.mip00KeyPackages.KeyPackageEvent
import com.vitorpamplona.quartz.nip01Core.core.Event
import com.vitorpamplona.quartz.nip01Core.core.Kind
import com.vitorpamplona.quartz.nip01Core.signers.EventTemplate
import com.vitorpamplona.quartz.nip46RemoteSigner.NostrConnectEvent
import com.vitorpamplona.quartz.nip59Giftwrap.wraps.GiftWrapEvent
import com.vitorpamplona.quartz.nipC7Chats.ChatEvent
import kotlin.time.Clock
import ist.civil.compose.managers.GroupStatementRefusal
import ist.civil.compose.nostr.RetiredKinds
import ist.civil.compose.nostr.storedsecret.StoredSecretEvents
import ist.civil.compose.nostr.confederation.ConfederationKinds
import ist.civil.compose.nostr.dkg.DkgRitualEvents
import ist.civil.compose.nostr.frost.FrostSigningEvents
import ist.civil.compose.nostr.frost.GovernanceStatementEvent
import ist.civil.compose.nostr.frost.GroupKeyStateEvent
import ist.civil.compose.nostr.groupdm.GroupEcdhEvents
import ist.civil.compose.nostr.inbox.InboxAnnouncement
import ist.civil.compose.nostr.inbox.InboxKeyRitualEvents
import ist.civil.compose.nostr.inbox.InboxSeal
import ist.civil.compose.nostr.subgroup.SubgroupBirthCertificateEvent

/**
 * Fail-closed security policy governing what an external NIP-46 client may ask a Giza
 * FROST threshold group to sign.
 *
 * Every allowed request still requires `t-of-n` human admins to explicitly approve the
 * resulting FROST signing proposal inside Giza (`autoApproveCoordinator = false`).
 * This policy exists as defense in depth so an external app can never smuggle internal
 * Giza governance, key-state, DKG, confederation, inbox, MLS, retired wallet kinds, or
 * timestamp-pinning replaceable events into the approval queue.
 */
object GroupBunkerPolicy {
    const val MAX_CONTENT_BYTES = 64 * 1024
    const val MAX_TAGS = 256
    const val MAX_TAG_ELEMENTS = 32

    /**
     * Bounds on client-requested `created_at` timestamps relative to wall-clock time.
     * Prevents far-future timestamp pinning attacks on replaceable/addressable events
     * (e.g. `kind:0`, `30617`, `30009`) while tolerating minor client clock skew.
     */
    const val MAX_FUTURE_DRIFT_SECONDS = 300L // 5 minutes
    const val MAX_PAST_DRIFT_SECONDS = 3600L // 1 hour

    private const val MLS_KEY_PACKAGE_KIND = 443
    private const val MLS_WELCOME_KIND = 444
    private const val MLS_GROUP_EVENT_KIND = 445
    private const val PR_QUORUM_ATTESTATION_KIND = 31980
    private const val PR_REVIEW_ATTESTATION_KIND = 31981

    private val INTERNAL_PROTOCOL_RANGE: IntRange = 30300..30399

    private val BLOCKED_EXPLICIT_KINDS: Set<Kind> = buildSet {
        add(GovernanceStatementEvent.KIND)
        add(GroupKeyStateEvent.KIND)
        add(SubgroupBirthCertificateEvent.KIND)
        addAll(DkgRitualEvents.ALL)
        addAll(FrostSigningEvents.ALL)
        // A stored secret's deal, answers, record and retirement: the group decides those in its
        // own room, and an outside app asking it to sign one is never the group deciding.
        addAll(StoredSecretEvents.ALL)
        addAll(ConfederationKinds.ALL)
        addAll(ConfederationKinds.CHANGE_KINDS)
        add(ConfederationKinds.VOUCHER)
        addAll(GroupEcdhEvents.ALL)
        addAll(InboxKeyRitualEvents.ALL)
        add(InboxAnnouncement.KEY_KIND)
        add(InboxAnnouncement.RELAYS_KIND)
        add(InboxSeal.KIND)
        add(ChatEvent.KIND)
        add(KeyPackageEvent.KIND)
        add(MarmotAppEvent.KIND_SYSTEM)
        add(MarmotAppEvent.KIND_EDIT)
        add(GiftWrapEvent.KIND)
        add(NostrConnectEvent.KIND)
        add(MLS_KEY_PACKAGE_KIND)
        add(MLS_WELCOME_KIND)
        add(MLS_GROUP_EVENT_KIND)
        add(PR_QUORUM_ATTESTATION_KIND)
        add(PR_REVIEW_ATTESTATION_KIND)
    }

    sealed interface Decision {
        data object Allowed : Decision
        data class Refused(val reason: String) : Decision
    }

    fun isBlockedKind(kind: Kind): Boolean =
        kind < 0 ||
            kind in BLOCKED_EXPLICIT_KINDS ||
            kind in INTERNAL_PROTOCOL_RANGE ||
            kind in RetiredKinds.WALLET ||
            kind in RetiredKinds.GROUP_LIGHTNING

    fun validate(
        template: EventTemplate<*>,
        nowEpochSeconds: Long = Clock.System.now().epochSeconds,
    ): Decision = validate(
        kind = template.kind,
        tags = template.tags,
        content = template.content,
        createdAt = template.createdAt,
        nowEpochSeconds = nowEpochSeconds,
    )

    fun validate(
        kind: Kind,
        tags: Array<Array<String>>,
        content: String,
        createdAt: Long? = null,
        nowEpochSeconds: Long = Clock.System.now().epochSeconds,
    ): Decision {
        if (isBlockedKind(kind)) {
            return Decision.Refused("Event kind $kind is reserved for the group's internal protocol use")
        }
        if (createdAt != null) {
            if (createdAt <= 0L) {
                return Decision.Refused("Event created_at timestamp must be positive")
            }
            if (createdAt > nowEpochSeconds + MAX_FUTURE_DRIFT_SECONDS) {
                return Decision.Refused(
                    "Event created_at is more than ${MAX_FUTURE_DRIFT_SECONDS}s in the future",
                )
            }
            if (createdAt < nowEpochSeconds - MAX_PAST_DRIFT_SECONDS) {
                return Decision.Refused(
                    "Event created_at is more than ${MAX_PAST_DRIFT_SECONDS}s in the past",
                )
            }
        }
        if (content.encodeToByteArray().size > MAX_CONTENT_BYTES) {
            return Decision.Refused("Event content exceeds ${MAX_CONTENT_BYTES} byte bunker limit")
        }
        if (tags.size > MAX_TAGS) {
            return Decision.Refused("Event exceeds $MAX_TAGS tag bunker limit")
        }
        if (tags.any { it.size > MAX_TAG_ELEMENTS }) {
            return Decision.Refused("Event tag exceeds $MAX_TAG_ELEMENTS element bunker limit")
        }
        val probe = Event(
            id = "",
            pubKey = "",
            createdAt = createdAt ?: 0L,
            kind = kind,
            tags = tags,
            content = content,
            sig = "",
        )
        GroupStatementRefusal.of(probe)?.let { why ->
            return Decision.Refused("Refused by group statement policy: $why")
        }
        return Decision.Allowed
    }
}
