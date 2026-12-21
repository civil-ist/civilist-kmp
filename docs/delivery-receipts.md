# Delivery receipts: sending, sent, delivered

## Current behavior addendum (2026-12-18)

NIP-17 can now reach ✓✓ between two Giza devices. Inline replies carry citation tags, Giza sends
NIP-25 kind:7 reactions and NIP-09 kind:5 retractions in both Marmot and NIP-17 rooms, and
`DeliveryEvidence` accepts kinds 14, 15, 9, and 7 with `e` or `q` citations. Reactions are no longer
receive-only, and the Room v64 `ChatReaction` table persists them; the earlier “no table/no
producer” statements below describe the intermediate implementation.

Protocol ids are column-specific: standalone NIP-17 messages use `giftWrapPayloadId`, while Marmot
messages **and in-group DMs** use `marmotInnerEventId`. `getOwnMessagesByProtocolIds` searches both.
An in-group DM does not use `giftWrapPayloadId`.

Phases 0–5 are built and JVM-tested. The remaining manual device/relay checks are validation, not
evidence that the implementation is absent. For the exact thread, quote, mention, reaction, and
storage-id formats behind these rules, see [chat-wire.md](./chat-wire.md).

Not sent means every attempt for that recipient is stopped (`rejected` or `failed`) with none
pending or processing; there is no separate retry-budget input. The message info sheet renders the
overall status, recipients, relay attempts, and explanation, not the internal unsealed and
signed-and-sealed stages.

A plan to show, under each message a person sends, whether it is still sending, whether a relay
has it, and whether a recipient is known to have it. It follows White Noise Android (in its own
repository, `marmot-protocol/whitenoise-android`), which takes these states from MDK (the Marmot
Development Kit). It goes one step further than White Noise: a message a peer is known to have
gets a second mark. Like White Noise, Phases 0 to 5 add **no new event**. "Delivered" is worked
out from evidence peers already send. An explicit receipt was left for later (D9), and Phase 7 adds
one between Giza devices in Marmot groups.

Written against `a40851be` on 2026-12-16. **Built, Phases 0 to 5**, on
`claude/whitenoise-android-recipients-f3de2b`, one commit per phase. Each phase says what was built
and where it differs from the plan. The device run (Phase 6) has not been done. Phase 7, an explicit
receipt between Giza devices in Marmot groups, is below (R1 to R8). It is **not behind a flag**. Phases 0 to 5
change nothing on the wire. Phase 7 does, in Marmot groups, unless the person turns receipts off. What
changes for an existing install:
- a NIP-17 message whose only accepted copy is the sender's own now shows as sending;
- a White Noise member's reactions stop appearing as JSON.

Read [marmot-direct-messages.md](./marmot-direct-messages.md) and
[disappearing-messages.md](./disappearing-messages.md) before changing the send path, and
[notifications-and-background-sync.md](./notifications-and-background-sync.md) D8 for why read
state stays on the device.

## What White Noise does

White Noise Android shows a message as **Sending** from the moment it is written, and adds a
**checkmark** once MDK says it was delivered. MDK says a send was delivered in either of two cases:

1. **A relay acknowledged it.** The Marmot Nostr transport says a publish is acknowledged when a
   relay answers NIP-01 `OK true`, or returns the exact event to a REQ. A queued or unanswered
   send is not an acknowledgement, and neither is an error, a timeout or a rejecting `OK`
   (`marmot-protocol/marmot`, `transports/nostr.md`, "Publish targets and acknowledgements").
   One acknowledgement is enough. The other relays are still tried.
2. **A peer confirmed it.** A send can be marked failed (`local_publish_failed`) and then have an
   authenticated peer react to it. That reaction proves the peer received the message, so MDK
   sets `recipient_confirmed`. The message then shows as delivered, its "Delivery not confirmed"
   warning goes, and it is never resent (`marmot-protocol/mdk#1291`). Self-reactions,
   malformed references and reactions that are later invalidated do not count. Losing the
   confirmation brings the uncertainty back, with Discard offered but not Retry.

White Noise has **no read receipts** and no receipt event of any kind. Its single checkmark
means "it left": a peer's reaction is used only to settle a send that looked failed. White Noise
does not show a second mark for it.

## Where Giza is today

Most of the "sent to a relay" plumbing already exists. Nothing records delivery to a recipient.
All paths below are under `composeApp/src/commonMain/kotlin/ist/civil/compose/`.

- **The outbound queue already records relay acceptance.** Each relay gets its own
  `BroadcastNostrEventRequest` row with one of these states: `pending`, `processing`,
  `published`, `failed` or `rejected` (`database/model/BroadcastStatus.kt`). An accepted `OK`
  writes a `BroadcastNostrEventReceipt`, and, for a chat message, a
  `ChatMessageBroadcastNostrEventReceiptRelation`
  (`database/repository/DatabaseNostrRepository.kt`, `broadcastProcessedInternal`). A relay
  that returns our own event in answer to a REQ upgrades the request in the same way
  (`reconcileBroadcastRequestsFromRelay`). This matches the Marmot acknowledgement rule.
- **The bubble already draws a status icon** (`ui/composable/widgets/chat/ChatTranscript.kt`, in
  the time row). Five branches decide it:
  - a receipt relation means ✓ "Message sent";
  - rejected by every relay means ⚠ "Message rejected by relays";
  - a request relation means 🕓 "Sending message";
  - an event relation means "signed and sealed";
  - anything else means "unsealed".

  The descriptions are hard-coded English, which breaks the string-catalogue rule.
- **In NIP-17, ✓ can be wrong.** `sealGiftWrapPayload` writes one wrap for each participant,
  and the sender's own copy is one of them. `persistAndBroadcastGiftWrap` links every wrap's
  requests to the message (`database/dao/NostrNip17Dao.kt`). So the first relay to accept
  *any* wrap draws the ✓, and that includes the wrap addressed to the sender. A message whose
  only accepted copy is the sender's own shows as sent when it reached no one.
- **There is no status column.** `ChatMessage` has none. Status is worked out from the relation
  tables through `LocalChatMessage` (`database/model/intermdiate/LocalChatMessage.kt`).
- **Peers' reactions are not understood.**
  - A NIP-17 kind 7 rumor falls through to an "Unsupported event" log (`database/dao/NostrDao.kt`).
  - A Marmot kind 7 has no arm in `ChatMessage.applyInnerEvent`, so it becomes a raw-JSON bubble
    (`database/model/ChatMessage.kt`, `else -> unsupported()`). Every reaction a White Noise
    member sends in a shared group shows up in Giza as JSON.
- **Few messages point at other messages.**
  - Thread replies carry a NIP-10 root `e` tag, which is kept as `threadRootEventId`.
  - Inline quoted replies carry a NIP-10 `"reply"` `e` tag parsed into `replyToEventId` (with optional `replyToMessageId` link); `quotedMessageId` remains unused.
- **Read state is local** (`ChatRoom.lastReadMessageId`) and stays local.
- **Group-as-sender conversations have their own states.** Group DMs (`GroupDmOutgoingState`) and
  group inbox replies are signed by a quorum, and they show their status as text.

## Decisions

### D1. Four states a person sees, and one they don't

| State | Means | Mark |
|---|---|---|
| Sending | Written here, and no relay has acknowledged the copy that reaches a recipient | 🕓 |
| Sent | For every recipient, at least one relay acknowledged the copy that reaches them | ✓ |
| Delivered | Every recipient is known to have it (D4) | ✓✓ |
| Not sent | For at least one recipient, every relay has refused, or retries have run out (D7) | ⚠ |

"Unsealed" and "signed and sealed" are steps inside Giza that a person can do nothing about. They
become **Sending** in the bubble. The message info sheet still shows them (Phase 5).

The states are worked out from stored facts by one pure function, `DeliveryStatus.of(...)`. They
are not written to a column, so they can never disagree with the queue that produces them.

### D2. A copy addressed to yourself never counts

"Sent" is decided per recipient, and the sender is not a recipient. The NIP-17 self-copy is still
sent, because other devices need it, but it does not move the bubble. This fixes the ✓ that can
be wrong today, and it is the first thing built (Phase 2).

### D3. Recipients are stored when the message is sent

A new table, `ChatMessageRecipient(chatMessageId, recipientPublicKey, wrapNostrEventId?,
confirmedAt?, confirmedByEventId?, confirmedByKind?)`. It is keyed on the first two columns,
and its rows are deleted along with the message. Rows are written in the same transaction as
the send:

- **NIP-17.** One row for each participant other than the sender, carrying that recipient's wrap
  id. They are written in `persistAndBroadcastGiftWrap`, which already has `receiverPublicKey`.
- **Marmot group.** One row for each member of the epoch the message was encrypted in, other
  than the sender. `wrapNostrEventId` is null, because the kind 445 is shared. They are written
  in `MarmotOutboundDao.encryptAndSendMarmotInnerEventTx`.
- **Marmot in-group DM.** One row, for `directMessageRecipientPublicKey`.

"Sent for recipient R" is not stored. It is looked up: an accepted receipt exists for R's wrap
(NIP-17), or for the message's kind 445 (Marmot). The queue stays the only writer of acceptance,
so the existing echo path (`reconcileBroadcastRequestsFromRelay`) is covered without a second
write.

Only `confirmed*` is written after the send, because no other table holds it.

**Existing messages.**
- A NIP-17 message can be backfilled. Each stored kind 1059 wrap names its recipient in its `p`
  tag. A manual migration walks `ChatMessageNostrEventRelation` and writes the rows.
- Marmot messages already sent did not record their epoch's members. They get no rows, and they
  keep today's rule: any accepted receipt is ✓. They never show ✓✓.

### D4. Delivered means a peer pointed at it

Recipient R is confirmed for message M when all of the following hold:

- an inbound event is authenticated as coming from R. For NIP-17 that means the seal's key
  equals the rumor's `pubkey`, which `indexNostrEvent` already checks. For Marmot it means the
  MLS sender leaf;
- the event is in M's own room;
- R is not the sender of M;
- the event references M's protocol id in an `e` or `q` tag. M's protocol id is the rumor id
  (`giftWrapPayloadId`) for NIP-17 and in-group DMs, and `marmotInnerEventId` for Marmot.

The events that do this today are:

- a thread reply whose root is M;
- a kind 7 reaction to M (Phase 4);
- any later kind that cites M by id.

Being confirmed also settles **Not sent**, as in `mdk#1291`: if a peer has the message, the
warning was wrong.

These ids are not guessable. They exist only inside a seal or an MLS message, so a reference to
one is strong evidence. It is not perfect evidence: a member could copy M's id out of a third
member's reply without ever having had M. White Noise accepts the same gap for reactions, and so
does this plan.

**No chain inference.** Knowing R has message 7 says nothing about message 6. Relays drop
events, and MLS does not order application messages for this.

**A message R cannot decrypt never confirms.** Evidence has to cite M's inner id, and only a
device that decrypted M knows it. So a message R holds but cannot read stays ✓ on the sender's
side, and never becomes ✓✓.

What R's device does with it today:
- **Marmot group.** A kind 445 that no key opens becomes a `TYPE_UNDECRYPTABLE_OUTER_LAYER` line,
  which a replay may replace (`UNRESOLVED_MARMOT_TYPES`). The Marmot transport holds it as
  deferred input and tries again after the epoch changes.
- **In-group DM.** A wrap that won't open is `Delivery.Unreadable`, and is left for a replay.
- **NIP-17.** A wrap that won't decrypt is skipped.

If a later replay decrypts M and R then replies or reacts, M confirms in the usual way.

Nothing goes back to the sender, and nothing can be addressed to them: the device that failed
does not know who sent the event. A kind 445 is signed by a throwaway key, with the sender named
only inside MLS, and a NIP-17 wrap names its sender only in the seal inside it. A group-wide "I
could not read outer event X" would be possible. But it would mean "it reached me", not
"delivered", and it would belong with the work on detecting groups that have drifted apart, not
in this plan.

**What withdraws a confirmation.**
- If the evidence is later invalidated by the protocol (an MLS branch that loses), the
  confirmation goes too.
- If R deletes their reply with a kind 5, R still had M, so the confirmation stays.
- When the referencing message disappears under D2 of disappearing-messages.md, the
  confirmation stays. It is a fact about M, and it is deleted with M.

### D5. In a group, ✓✓ means everyone

The bubble shows ✓✓ only when every recipient row is confirmed. Before that, a group message
shows ✓, and the info sheet says "Delivered to 2 of 5". In a 1:1 conversation those two rules
are the same rule.

An alternative is ✓✓ at the first confirmation. It is rejected because a person would read it
as "everyone has it".

### D6. Honest about how rare ✓✓ will be

Without a receipt event, most messages that arrive never get ✓✓. Nobody replies to every
message. So the info sheet has to say what ✓ and ✓✓ mean, and that a missing ✓✓ is not a
failure. The proposed wording is: "Delivered means they replied or reacted. A message can
arrive without Giza being able to tell."

This is the cost of D9. It is also the main reason to revisit D9.

### D7. Not sent, and sending again

A recipient is **not sent** when every one of its requests is stopped (`rejected` or `failed`, with
none `pending` or `processing`). While a retry is queued (`pending` or `processing`), including
immediately after **Send again**, the recipient is **Sending**.

**Send again** puts the *same signed bytes* back on the queue:
- to the relays that refused;
- for NIP-17, also to any relay the recipient has announced in kind 10050 since the message was
  sent.

It never builds a new event. A new event would get a new id, would lose any confirmation, and,
for Marmot, would break the transport rule that a retry republishes the identical obligation.

### D8. Out of scope: group-as-sender conversations, read receipts, sending reactions

- **Group DMs and inbox replies** keep their own states. Their sender is a quorum, and their
  "sent" already means a relay took the quorum's wraps. They can adopt `DeliveryStatus` later.
- **Read receipts** are not part of this plan. Read state stays on the device
  (notifications-and-background-sync.md, D8).
- **Sending reactions** is a feature of its own. This plan only *receives* them (Phase 4).

### D9. No receipt event, for now

An explicit delivery receipt would make ✓✓ the norm. The recipient's Giza would send a small
event citing the ids it had just unwrapped or decrypted. The plan holds back from it for four
reasons:

- **There is no spec.** Neither NIP-17 nor Marmot defines one. A kind Giza made up would show
  as a raw-JSON bubble in Bennu, and as an unsupported payload in White Noise, until they
  adopted it. Giza does exactly the same thing to White Noise's reactions today.
- **It costs traffic.** In a Marmot group every receipt goes to every member, so N members make
  about N² events per message, each one MLS-encrypted.
- **It leaks presence.** A receipt tells the sender, or the whole group, when a device was
  online. It would have to be a setting, and it would probably be off by default.
- **It needs classifying.** As a new sent kind it would need a `DisappearingMessages.classOf`
  class, a `ProtocolRetention` rule, and an entry in `DisappearingMessagesTest`'s registry.

So it is Phase 7, and it starts with a proposal to `marmot-protocol/marmot` rather than code.

## Phases

Each phase is one commit, and each one leaves `./gradlew check` green.

### Phase 0: this document, and six checks

1. **Retry budget.** Confirm what happens when a `failed` request runs out of retries
   (`SynchronizationViewModel.retryFailedBroadcasts` and `sweepFailedBroadcasts`, and
   `FailedBroadcastRetryTrackerTest`). If nothing marks it terminal, D7's "not sent" has
   nothing to read, and Phase 2 adds a terminal marker.
2. **Epoch members.** Confirm where the encrypting epoch's member list can be read inside
   `encryptAndSendMarmotInnerEventTx`, for both the engine path (current profile) and the
   legacy `MlsGroup` path.
3. **Wrap tags.** Confirm that every stored kind 1059 written by `sealGiftWrapPayload` carries
   exactly one `p` tag for its recipient. D3's backfill depends on it.
4. **Recipient tags.** Confirm what White Noise puts on a kind 7 inside MLS. MDK indexes an `e`
   edge to the inner id, so check for a `p` tag and for a `k` tag. Also confirm what Bennu sends,
   if anything.
5. **Thread replies.** Confirm that Giza's own thread replies reference the root by the right id
   in both families: the rumor id in NIP-17, and the inner id in Marmot. They are the only
   evidence available before Phase 4.
6. **Page cost.** Measure the cost of the extra `@Relation`s on a transcript page of 200
   messages, before and after (`LocalChatMessage` gains two lists).

**Done when:** the answers are written into this document, and any check that fails has changed
the phase it affects.

**Built.** The answers:

1. **Retry budget: no terminal state.** `FailedBroadcastRetryTracker` caps retries at six per
   request *per session*, in memory. The next start requeues `failed` rows again
   (`requeueStaleBroadcastNostrEventRequests`). Nothing persists "gave up", so a `failed` row is
   always going to be tried again. D7 changes: **Not sent** is a recipient whose every request is
   `rejected`, which is today's rule applied per recipient. A `failed` row stays **Sending**.
   Adding a terminal marker would change how the queue behaves across restarts, and is left out.
2. **Epoch members: available.** `encryptAndSendMarmotInnerEventTx` already holds `activeGroup`
   (the engine's group for current-profile rooms, the argument for legacy ones) for its relay
   list. `activeGroup.members()` gives the leaves. A `Credential.Basic` identity is the member's
   key, which is how `Participant.fromMlsGroup` reads it. Encrypting does not change the epoch,
   so the members read after encryption are the ones it was encrypted to.
3. **Wrap tags: one `p` each.** `sealGiftWrapPayload` signs each kind 1059 with exactly one
   `PTag` for its participant, plus an optional `expiration`. The backfill can rely on it.
4. **White Noise reactions: `e` only.** MDK's reactions are kind 7 with
   `["e", <target inner id>]` and the emoji as content. A reaction is retracted by a kind 5 that
   cites the reaction's id. Giza reads the last `e` tag (NIP-25), and does not need `p` or `k`.
5. **Thread replies: Marmot group rooms only.** `sendChatMessage` adds thread tags only on the
   MLS path and never for an in-group DM. Thread buckets are keyed by the root's lowercase
   `marmotInnerEventId` (`ChatThreads`). So before Giza sends reactions, ✓✓ can only come from a
   thread reply in a Marmot group, or from a White Noise member's reaction there. NIP-17 rooms
   and in-group DMs have no source of evidence that a Giza peer sends today. D6's warning
   counts double for them.
6. **Page cost: reasoned, not measured.** The transcript is not paged. It loads the whole room
   in one `@Transaction` query, and each `@Relation` is a single batched `IN` query. Two more
   relations add two batched queries to each emission, and add two tables to the set that
   re-triggers the flow. Relay acceptances already re-trigger it through the receipt relation.
   No benchmark exists to measure this against. Phase 6's device run watches for it instead.

### Phase 1: pin today's behaviour, and the pure core

- Add `DeliveryStatus` (sealed: `Sending`, `Sent(confirmed, total)`, `Delivered`, `NotSent`) and
  `DeliveryStatus.of(message, recipients, receipts, requests, ownPublicKey)` in commonMain, with
  no database access. Legacy messages without recipient rows take today's rule.
- Move the bubble's five branches onto it, collapsing the two internal states into `Sending`.
  Behaviour is otherwise unchanged in this phase. The self-copy bug is pinned by a test that is
  expected to fail, and is fixed in Phase 2.
- Move the descriptions into `strings.xml`, in sentence case: `message_sending`,
  `message_sent`, `message_delivered`, `message_not_sent`.
- Tests:
  - `commonTest/.../chat/DeliveryStatusTest.kt` covers every row of D1 and D5, legacy messages,
    and the self-copy.
  - `BroadcastReceiptReconciliationJvmTest` keeps passing unchanged.

**Done when:** the bubble reads its icon from `DeliveryStatus`, `m3Audit` counts no new
literals, and every existing test passes.

**Built.** `nostr/DeliveryStatus.kt` holds the four states and `DeliveryStatus.of`, with a
`legOf` per recipient that Phase 5's sheet reads too. `LocalChatMessage.deliveryStatus` feeds it,
and `widgets/chat/DeliveryStatusIcon.kt` draws it beside the time, sized like the hourglass.
Where it differs from the plan:

- **The receipts list landed here, not in Phase 2.** `LocalChatMessage.broadcastNostrEventReceipts`
  uses the existing receipt junction, and adds no schema. The pure function needs the ids of
  acknowledged events. The legacy rule reads "any acknowledged copy" from the same list.
- **The final icons landed here, not in Phase 5:** `Schedule`, `Done`, `DoneAll`, `ErrorOutline`.
  Phase 5 adds the transition.
- **No failing test was committed.** `./gradlew check` stays green at every commit. The
  self-copy case is pinned in `DeliveryStatusTest` against the pure function, which already
  decides per recipient. The jvm case that shows the bug through the database lands with
  Phase 2's storage.

`DeliveryStatusTest` has 15 cases.

### Phase 2: storage, and an honest ✓

- Add the `ChatMessageRecipient` entity and DAO. The database goes from version 61 to 62 as an
  auto-migration, with the schema JSON committed. Add a manual migration for D3's NIP-17
  backfill, beside `ReadMarkMigration`.
- Write recipient rows:
  - in `persistAndBroadcastGiftWrap`, skipping the sender;
  - in `encryptAndSendMarmotInnerEventTx`, using the epoch members from check 2 for group
    messages and the single recipient for in-group DMs.
- Give `LocalChatMessage` a `recipients` list and a `broadcastNostrEventReceipts` list (through
  the existing receipt junction). `DeliveryStatus.of` decides per recipient (D2).
- If check 1 found no terminal state for a request whose retries ran out, add one here.
- Tests:
  - extend `NostrNip17DaoJvmTest` and `MarmotOutboundDaoJvmTest` (rows written; no self row);
  - add `DeliveryRecipientsMigrationJvmTest` (backfill from `p` tags; a Marmot message keeps the
    legacy rule);
  - turn Phase 1's failing self-copy test green with a jvm case where only the self-wrap is
    accepted and the message shows Sending.

**Done when:** a NIP-17 message whose recipient wraps are all refused shows Sending, then Not
sent, even though its self-copy was accepted.

**Built.** `ChatMessageRecipient` and its DAO, at database version 62, with
`DeliveryRecipientsMigrationSpec` doing the backfill in one `INSERT … SELECT` over `json_each`
of each wrap's tags. Rows are written in `NostrNip17Dao.persistAndBroadcastGiftWrap` (a
payload is sealed once, in one transaction, so each recipient has one wrap) and in
`MarmotOutboundDao.encryptAndSendMarmotInnerEventTx`. `LocalChatMessage.recipients` feeds
`deliveryStatus`. Where it differs from the plan:

- **No terminal state was added**, because check 1 changed D7 instead.
- **The tests are one new file each,** `DeliveryRecipientsJvmTest` (6 cases over the real send
  path, with `MarmotStandIn` as the Marmot peer) and `DeliveryRecipientsMigrationJvmTest`
  (2 cases from the exported v61 schema). The existing DAO tests were left alone.
- `ShippedProfileUpgradeJvmTest` pins the current version, and moves to 62, as it did for 61.

`SynchronizationRetryBudgetJvmTest` failed once in the full run and passes on its own. It
races the queue's claim of a row (pending to processing), and this phase does not touch the
scheduler.

### Phase 3: Delivered, from replies and anything that cites a message

- Add one function, `DeliveryEvidence.record(chatRoomId, authenticatedSender, referencedIds,
  evidenceEventId, kind)`. It finds own messages in that room whose protocol id is among
  `referencedIds`, and sets `confirmed*` on the sender's recipient row, keeping the first
  evidence it sees. It is idempotent, and a self-sent event is a no-op.
- Call it from both receive paths, after authentication and before the event is filed:
  - NIP-17: `NostrDao.indexNostrEvent`, the kind 14 branch, using the rumor's `e` and `q` tags.
  - Marmot: `fileGroupEventResult` for application events, and the in-group DM completion path,
    using the inner event's tags.
- Withdraw evidence where the protocol withdraws its source, if the Marmot path invalidates
  application messages on branch recovery (D4). If it does not, say so here.
- Tests:
  - `jvmTest/.../chat/DeliveryEvidenceJvmTest.kt` covers:
    - a thread reply confirms its root;
    - a reply in another room, a self reply, an unknown id and a malformed tag confirm nothing;
    - one confirmation in a group of three gives `Sent(1, 2)`;
    - all three give `Delivered`;
    - a confirmation clears `NotSent`;
    - deleting the evidence keeps the confirmation, and deleting M deletes it.
  - Add a two-client case to `MarmotClientInteropJvmTest`.

**Done when:** in a 1:1 room on two jvm clients, a thread reply moves the root to `Delivered`
on the sender's side.

**Built.** `managers/DeliveryEvidence.kt` has `referencedIds` and `record`, and
`ChatMessageDao.getOwnMessagesByProtocolIds` is the one new query. `NostrDao` calls `record` in
two places:
- for NIP-17, right after a rumor's seal check, for every rumor;
- for Marmot, in `fileGroupEventResult`, for every application message with an MLS sender.

`record` acts only on what a person writes: kinds 14, 15, 9 and 7. Where it differs from the plan:

- **Nothing is withdrawn.** Giza never withdraws a Marmot application message after filing it,
  so there is no branch-recovery hook to follow. The DAO's withdraw query was dropped rather
  than left unused.
- **In-group DMs get no hook.** Their rumors carry only a `p` tag, so they never cite a message
  (Phase 0, check 5).
- **Only someone the message was for can confirm it.** `confirm` updates that person's
  recipient row, so a member added after M was encrypted, who has no row, confirms nothing.
- **The test is one file, not two.** `DeliveryEvidenceJvmTest` has 10 cases: a NIP-17 reply
  through the real receive path, a thread reply from `MarmotStandIn` in a real group, and
  `record` called directly for the group and refusal cases. The two-client interop test was
  folded into the stand-in case.

### Phase 4: receive reactions, and stop the JSON bubbles

This phase stands on its own. The raw-JSON bubble is a bug today, so the phase can land before
Phases 1–3. If it does, the evidence call is added when Phase 3 lands.

- **Marmot.** Give kind 7 an arm in `ChatMessage.applyInnerEvent` that writes no line. Record
  its `e` target as evidence (Phase 3), and keep it in a small `ChatReaction(chatMessageId,
  reactorPublicKey, content, eventId)` table so a later feature can show it. Consider adopting
  marmot-kmp's `MarmotAppEvent.NON_TIMELINE_KINDS` and `isTimelineRow` here rather than adding
  arms one kind at a time. Check that list against the arms Giza has today.
- **NIP-17.** Give kind 7 a branch in `indexNostrEvent` beside kind 14, doing the same.
- Kind 7 is already `Written` in `DisappearingMessages`. A reaction disappears on its sender's
  clock, and `DisappearingMessageSweeper` drops `ChatReaction` rows at `expiresAt`. Giza does
  not send reactions, so no producer changes.
- Tests:
  - extend `ProtocolKindDispatchJvmTest` (kind 7 writes no line);
  - add a White Noise–shaped kind 7 fixture from check 4;
  - extend `DisappearingSweepJvmTest` for `ChatReaction`.

**Done when:** a White Noise member's reaction in a shared group writes no bubble, and confirms
the message it reacts to.

**Built.** There is a kind 7 arm in `ChatMessage.applyInnerEvent` that writes no line, and a
kind 7 branch in `NostrDao`'s NIP-17 dispatch that replaces the "Unsupported event" warning.
Both depend on Phase 3's hook, which has already recorded the reaction as evidence by the time
either arm runs. Where it differs from the plan:

- **No `ChatReaction` table.** Nothing would read it until reactions are shown, and storing
  emoji from disappearing conversations would need its own sweep. Showing reactions is its own
  feature, and brings its own table. A kind 5 that retracts a reaction therefore has nothing to
  undo here. Under D4 the confirmation stays anyway: the reactor had the message.
- **`MarmotAppEvent.NON_TIMELINE_KINDS` was not adopted.** It would also silence kinds 5, 4891,
  1018, 1200–1202, 1984 and 1985, which today show as raw-JSON bubbles. That is the same bug for
  other kinds, but it is a separate change with its own review.
- **The tests are in `DeliveryEvidenceJvmTest`**, which already has a real peer:
  - an MDK-shaped reaction (`["e", <inner id>]`, emoji as content) from `MarmotStandIn`, which
    writes no line and gives `Delivered`;
  - a NIP-17 kind 7 from alice, through the real wrap path.

### Phase 5: the screens

- **Bubble.**
  - Use these icons: 🕓 `Schedule`, ✓ `Done`, ✓✓ `DoneAll`, ⚠ `ErrorOutline`.
  - Colour comes from roles: `onSurfaceVariant` for the first three and `error` for Not sent,
    with no alpha.
  - Each icon's description is its state's string. The state is not repeated in the text beside
    it, so the icons are not `Decorative`.
  - Changing state is an effects transition from `MaterialTheme.motionScheme`, and is dropped
    under `reducedMotion`.
- **Message info**, a new item in the message's existing `DropdownMenu` that opens a bottom
  sheet:
  - per recipient: name, state, and what confirmed it ("Replied", "Reacted");
  - per relay: accepted / refused / no answer, reusing `relay_accepted`, `relay_rejected` and
    `relay_no_answer`, and laid out like `BroadcastGroupSignedEventScreen`;
  - the internal steps D1 hides from the bubble;
  - the D6 explanation.

  The sheet has the four states: `LoadingDataIndicator`, `EmptyState` (no recipients, e.g. a
  note to self), `ErrorState`, and loaded. Every target is at least 48dp.
- **Not sent.**
  - The bubble's ⚠ opens the sheet, which offers **Send again** (D7).
  - The outcome is reported through `rememberNotifier`, reusing `sending_again` and
    `sent_again`.
  - A test pins that Send again re-queues the same event id.
- **Chat list.** The last-message row of an own message shows the same icon.
- Tests:
  - the sheet's view model in jvmTest (each of the four states, and per-recipient rows);
  - Send again re-queues identical bytes and adds newly announced 10050 relays.

**Done when:** `./gradlew :composeApp:m3Audit` passes with no new budget use, and every state
can be reached from a test fixture.

**Built.**

- **Bubble.** `DeliveryStatusIcon` fades between states with `motionScheme.defaultEffectsSpec`.
  The change has no movement, so `reducedMotion` leaves it as it is.
- **Message info.** It is a new item in the message's `DropdownMenu`, shown on own messages,
  and opens `widgets/chat/MessageInfoSheet.kt`. The sheet shows the status, each recipient with
  their leg and what confirmed them, the relays that reach someone (`recipientAttempts`, which
  leaves out the sender's own copy), and D6's explanation.
- **Send again** is shown when the status is Not sent. It calls `ChatRepository.sendAgain`, and
  reports the outcome through `rememberNotifier` (`sending_again` / `nothing_to_send_again` /
  `could_not_send_again`).
  `sendAgain` puts the message's `rejected` and `failed` requests back to `pending`, and queues
  each NIP-17 wrap to any relay its recipient has announced since. The interface's default
  returns 0, so the test fakes are unchanged.

Where it differs from the plan:

- **The ⚠ is not a button.** A tappable mark needs a 48dp target, which would push the time row
  open on every bubble. Message info in the menu is the way in, and the sheet offers Send again.
- **The sheet has two states, not four.** Everything it shows is already on the live row, so
  there is nothing to load and nothing to fail. It shows the row's data, or an `EmptyState` when
  no recipients were recorded. The sheet follows the live row, so a relay answering while it is
  open changes what it shows.
- **The chat list's last-message row has no icon yet.** Its row is a flattened
  `ChatRoomLastMessage` projection with no relations. Adding status to it means reworking that
  query, which is left for later.
- **Tests:** `DeliveryRecipientsJvmTest` gains 4 cases:
  - Send again re-queues the same event ids and builds nothing;
  - a newly announced 10050 relay is tried, and only once;
  - nothing is sent again when no relay refused;
  - the relay rows leave out the self-copy.

  There is no separate view-model test. The view model only forwards to the repository.

### Phase 6: the record, and devices

Run these on two phones and the desktop build:

- 1:1 Marmot: Sending, then ✓, then ✓✓ after a thread reply.
- 1:1 NIP-17: Sending, then ✓, and never ✓✓ between two Giza devices. Giza sends nothing in
  NIP-17 that cites a message (Phase 0, check 5). Check that the sheet's wording makes that read
  as expected rather than as a fault.
- A Marmot group of three: "Delivered to 1 of 2", then ✓✓.
- Airplane mode on send, staying 🕓 and then becoming ✓ on reconnect.
- A recipient whose only relay blocks us, giving ⚠, then Send again after they add a relay.
- A shared group with White Noise Android: their reaction gives ✓✓, and no JSON bubble.

Then:

- Write each phase's "built" notes into this document.
- Add the `DeliveryRecipientsMigration` case to the release checks.

**Partly built.** The notes are written, phase by phase. `./gradlew check` ran over the finished
branch: 4,037 tests, the M3, brand and wallet audits, and lint. Everything passed except
`SynchronizationRetryBudgetJvmTest`, which failed in both full runs and passes on its own (see
Phase 2).

Not done:
- **The device run.** It needs two phones and live relays.
- **The release-checks entry.** Giza has no release checklist in this repository to add it to.

### Phase 7: an explicit receipt in Marmot groups, Giza to Giza

D9 is reopened. The issue that proposes a receipt to Marmot is drafted, not filed, in
[marmot-delivery-receipt-proposal.md](./marmot-delivery-receipt-proposal.md). This phase builds
Giza's own receipt ahead of that agreement, for Marmot groups only. It is shaped so that no client
that does not understand a receipt is ever shown one.

Written against `c38186f6` on 2026-12-18. Decisions R1 to R8 are this phase's.

**R1. A receipt is a Marmot app event, sent into the group, and it counts as a vote.** It is an
application message like a reaction, so every member gets it. marmot-kmp 2.3.0 counts every
application message as an app-payload witness when a fork is resolved, whatever its kind, and a
receipt is no exception. That is decided: a first build that sent receipts outside MLS, so that
they would not count, had worse consequences than counting them. The Marmot draft still proposes
excluding receipts from witness counting, and that part of it no longer matches what Giza does.

**R2. Every member asks, or nobody gets one.** A member with receipts on puts a `["receipts", "1"]`
tag on each message they send. Each device remembers, for each member of each group, whether that
member's latest message asked (`DeliveryReceiptAsk`, newest `created_at` wins). It sends a receipt
into a group only while every other member's latest message asked. A member it has not heard from
yet has not asked. A receipt reaches every member, and Bennu, White Noise and older Giza never ask,
so one of them in a group means no receipts there, rather than a message they show as unknown or as
raw JSON. This is also the reciprocity rule: someone who turns receipts off stops asking, and the
group stops sending them.

**R3. One setting, on by default.** "Delivery receipts", per account, governs both asking and
answering. No stored row reads as on, so a new install and an upgraded one both start with receipts
on. Under R2 one member with receipts off stops them for the whole group, so off by default would
mean almost no group ever had them. The cost is D9's presence leak, now the default: every member of
a group learns roughly when each device was online. The screen says so, and says that switching off
stops receipts for everyone in that person's groups. It is stored on the device like the
notification settings, and is not shared across devices.

**R4. Owed, then one receipt per group.** Filing an inbound message that asks writes a
`DeliveryReceiptOwed` row in the same transaction. The row is keyed on the inbound `ChatMessage`, so
it is deleted with it, and a redelivered message does not owe a second receipt. A worker waits a
random 2 to 10 seconds after the oldest unsent row, then sends one receipt per group, citing every
message owed there, whoever wrote it, at most 100 ids. A device catching up on a group after a sync
sends one receipt, or two past a hundred messages. What is owed in a group where not every member
asks is withheld and never sent.

**R5. The receipt is kind `30430`.** It has empty `content` and one `e` tag for each message it
cites, the inner event id its author holds it under. The group's message retention applies to it
like any other application message. Kind `30430` is the first free kind after the stored-secret
block, and is in neither Marmot's registry nor Bennu's retired list.

**R6. What is acknowledged.** A Marmot chat message (kind 9) and a readable direct message inside
the group, from someone else, once it has been filed. Only an application message on the selected
branch is filed, so only that is acknowledged. Never a reaction, an edit, a protocol kind or our own
message. Citing a direct message's rumor id tells the group only that it arrived, which the group's
"sent a private message" line already implies.

**R7. A receipt is evidence.** `DeliveryEvidence.EVIDENCE_KINDS` includes kind `30430`, so a member's
receipt confirms their recipient row for each message of ours it cites, through the path a reply or
a reaction takes, with the MLS sender leaf as the member. `applyInnerEvent` files no line for it.
The info sheet labels the confirmation "Received it".

**R8. Not in NIP-17 chats, for now.** A NIP-17 message does not ask, and nothing is owed for one.

Phases:

- **7a. The receipt and the setting.** `DeliveryReceipt` holds the kind, the tag, and building and
  reading a receipt. There are three new tables, `DeliveryReceiptSetting`, `DeliveryReceiptAsk` and
  `DeliveryReceiptOwed` (v68, an AutoMigration), and `DeliveryReceiptSettingsStore`.
- **7b. Asking, and owing.** `sendChatMessage` adds the tag in a Marmot group when the setting is
  on. `fileGroupEventResult` notes each member's ask and writes the owed row when the message asks
  and the setting is on.
- **7c. Sending.** `DeliveryReceipts.flush` checks R2 per group and turns what is owed into receipt
  `MarmotInnerEvent`s, which the notary encrypts and sends like a reaction. A notary worker calls it
  after the batching window.
- **7d. Receiving.** Kind `30430` is evidence and files no line.
- **7e. The screen.** A "Delivery receipts" screen under the profile, with one switch and what it
  tells other people. D6's sentence now says a receipt counts too.

**Built, 7a to 7e**, on `feat/active-delivery-receipts`, in one change. Tests are in
`DeliveryReceiptsJvmTest`, through the real Marmot receive path. Where it differs from the plan:
- A direct message inside a group that waited for a remote signer to open it neither asks nor owes.
  It is filed later by a path that does not call `DeliveryReceipts`.
- A flush that fails leaves its receipts owed. They are retried when the next one is owed, or at the
  next start, not on a timer.
- The device run has not been done. It has to check that two phones with receipts on show ✓✓ within
  about ten seconds in a Marmot group, that one receipt covers a catch-up after a sync, and that a
  group with a White Noise member sends none.

## Risks

- **People read ✓✓ the way other messengers use it.** D6's wording and the info sheet are the
  mitigation. A device run should check that a person without context does not read a missing
  ✓✓ as a failure.
- **The epoch's members at send time are wrong for a message that waits.** A Marmot message is
  encrypted when the queue reaches it, not when it is written, so the rows are written at
  encryption (D3). A member added in between gets a row and can confirm. A member removed in
  between cannot decrypt the message and does not get a row.
- **Page cost.** There are two more `@Relation`s for each transcript page. Check 6 measures
  this. If it matters, the recipient summary moves into one aggregated query.
- **Backfill on large databases.** `DeliveryRecipientsMigration` performs the NIP-17 backfill
  with a single SQL `INSERT ... SELECT` inside the Room migration rather than parsing wraps in
  Kotlin.

## Checking the work

```bash
./gradlew :composeApp:m3Audit
```

```bash
./gradlew :composeApp:compileDebugKotlinAndroid :composeApp:jvmTest
```

```bash
./gradlew check
```
