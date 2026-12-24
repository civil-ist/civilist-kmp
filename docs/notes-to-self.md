# Notes to self

A plan to give each Giza profile a private place to write things down. Only that profile can read
what is written there. Every device signed in to the profile can read it too, and it comes back
when the profile is restored from its recovery code. On the wire a note to self is a NIP-17
message addressed to its own author, so it needs no new protocol. Most of the plan closes the gaps
that this case exposes in today's NIP-17 path. The rest covers keeping notes off the screen
when they should not be on it. Notes are stored on the device like every other chat.

Written against `c38186f6` on 2026-12-22. **Built, Phases 0 to 6**, on
`claude/secure-notes-to-self-321386`, one commit per phase, with each phase's record below it.
Phase 5 is partly built: Giza has no app lock to ask for yet. The device run (Phase 7) has not
been done. It is **not behind a flag.** One change reaches beyond notes: Phase 2 files your own
messages from another device in every NIP-17 conversation (D3).

Read [disappearing-messages.md](./disappearing-messages.md) and
[delivery-receipts.md](./delivery-receipts.md) first. This plan changes how both of them treat a
room with one member. [marmot-direct-messages.md](./marmot-direct-messages.md) explains the send
path, and [multiple-profiles.md](./multiple-profiles.md) and
[npub-sign-in.md](./npub-sign-in.md) explain which identities can read messages at all.

## Naming

The feature is called **Notes to self** everywhere a person reads it, and one entry is a **note
to self**. The word "note" never appears on its own, because Giza already uses "New note"
(`WriteNewNoteScreen`, `Res.string.new_note`) for a public kind 1 post. A person who confuses the
two could publish a private note to the world. The UI copy and the code names
(`NotesToSelf`, `isNotesToSelf`) both keep "to self" attached.

## Where Giza is today

A notes-to-self room already exists by accident. These facts come from the code at `c38186f6`:

- **The room.** `NostrNip17Dao.createNip17ChatRoom(user, participants = [])` makes a room whose
  member set is `{user}` and whose id is `ChatRoom.deriveChatRoomId({user})`. That id depends
  only on the public key, so every device with the profile derives the same room.
- **Its name.** `LocalChatRoom.RenderChatRoomTitleText` draws a one-member room as
  `"Note to Self (name)"`. That string is hardcoded, in title case, and outside the catalogue,
  so it breaks two of the CLAUDE.md rules. `NotificationContent.roomTitle` already uses the
  catalogue string `notification_note_to_self`.
- **How people reach it.** No screen creates the room on purpose. `SelectChatRoomMembersViewModel`
  requires `Quorum.MINIMUM_GROUP_SIZE - 1` other people. Phase 0 finds out whether any path
  reaches the room today.
- **Sending.** `DatabaseChatRepository.sendChatMessage` builds the rumor's `p` tags from every
  participant except the sender. That line carries the comment
  `// TODO: Allow this where it's notes to self...`. A note to self therefore goes out as a
  kind 14 with **no `p` tag at all**, which NIP-17 does not describe and other clients may refuse.
  `sealGiftWrapPayload` still seals one copy to the sender, so the note does leave the device.
- **A second device.** `NostrDao.persistInboundChatMessage` throws away any payload whose author
  is the active key ("our own message coming back"). Its own comment names the cost: *a second
  install of the same identity will not pick up messages sent from the first*. In a notes room
  every message has that author, so a second device files nothing.
- **Expiry.** `DisappearingSettingsStore.stamp` gives every note the identity's default policy,
  which is one day unless the person changed it. Notes are deleted from the device and the relay
  after a day, and the disappearing-messages D9 notice ("New messages you send here disappear
  after 1 day") shows in the room.
- **Ticks.** Delivery receipts D2 says a copy addressed to yourself never counts as sent. A note
  has no other recipient, so the ✓ has nothing to stand on.
- **Relays.** NIP-17 wraps go to `Relays.DefaultDMRelayList`, which is `ephemeral.mantra.press`
  unless `GIZA_DM_RELAYS` overrides it. Disappearing-messages Phase 0 found that this relay
  describes itself as `nak serve`, "a local relay for testing, debugging and development".
  Since then `persistAndBroadcastGiftWrap` sends each wrap to the union of those defaults and
  the recipient's verified kind 10050 relays (`DmRelayRouting`). Phase 0 found this.
- **On the device.** Message text is stored the same way for every chat, in `ChatMessage` and
  `GiftWrapPayload` in `aux.db`, inside the app's sandbox and under `IosStorageHardening` on
  iOS. Notes are stored exactly as other chats are, and this plan does not change that.
- **Locks.** `UserPrefs.getLockBiometricsEnabled` and `getLockPinEnabled` gate opening a profile
  at startup (`SovereignWalletStartupScreen`). Auto-lock after time in the background is written
  but commented out in `SovereignWalletViewModel`.
- **Notifications.** `NotificationClassifier` drops `isUserMessage` lines, so a note filed as the
  user's own message does not notify.
- **Deleting a message.** There is no way to delete a chat message by hand. Messages only leave
  through the disappearing-messages sweeper.
- **Read-only profiles.** An npub-only profile cannot read messages
  (`messages_need_the_secret_key_this_profile`), so it cannot have notes either.

## Decisions

### D1. A note to self is a NIP-17 message to yourself, not a new protocol

| Option | What the relay learns | Multi-device | Interop | Verdict |
|---|---|---|---|---|
| **NIP-17 room of one** (kind 14 rumor, sealed and wrapped to self) | a wrap for this pubkey, from a throwaway key, at a time fuzzed by up to 2 days | every device that holds the key | any NIP-17 client shows it as a chat with yourself; Bennu derives the same room | **chosen** |
| NIP-44 to self in a kind 30078 app-data event | the author's real pubkey, the real time, a `d` tag and the count of notes | yes, and the event can be replaced, so editing is free | Giza only | rejected: signed openly by the user, so it leaks more than a DM does |
| A Marmot group with one member per device | group traffic under an `h` tag | only devices that published key packages and were added | Marmot clients | rejected: every new device needs a commit, and a restore from a recovery code cannot rejoin |
| Kept on the device only | nothing | no | none | rejected as the default; listed under Out of scope as an option |

The room is the one that already exists: `deriveChatRoomId({user})`. Nothing about its identity
changes, so the incidental rooms people already have become their notes, history included.

### D2. The rumor addresses its author

A note's rumor carries `["p", <own pubkey>, <relay hint>]`. NIP-17 expects the receivers in `p`
tags, and the author is the receiver here. The room id is derived from `{sender} ∪ p-tags`, so the
id does not change (Phase 0, check 1). The rule is written in one place: `nip17ReceiverTags`
leaves the sender out *unless the sender is the room's only member*. That replaces the TODO.

### D3. Your other devices file your notes, matched on the rumor id

The check that drops "our own message coming back" exists because the device that sent a message
already filed it. It matches on the author because the outbound and inbound rows have different
ids. The rumor id, `GiftWrapPayload.rumorEventId()`, is the same on both sides. The fix is:

- When an inbound kind 14 (and later kind 5, D8) is authored by the active key, look up a
  `ChatMessage` whose payload has the same rumor id. If there is one, do nothing, because this
  device sent it. If there is none, file it with `isUserMessage = true`, because another device
  sent it.
- **This applies to every NIP-17 room, not just notes.** The comment on
  `persistInboundChatMessage` describes the gap as general: on a second install, your half of
  every conversation is missing. A rule that applied only to notes would be a special case
  sitting on a general bug. Fixing it for every room is the honest version, and the notes room
  is the case that cannot work without it.
- It never applies to protocol kinds. Ceremony rounds read back from `GiftWrapPayload`, not from
  `ChatMessage` (disappearing-messages Phase 0, check 6), and nothing here changes that.
- A line filed this way does not notify, because `NotificationClassifier` already drops
  `isUserMessage` lines.

### D4. Notes to self do not disappear unless you ask them to

The identity default (one day) would delete every note after a day. Nobody writes a note to self
expecting that. But the per-room override is a column on `ChatRoom`, which is local to each
device, so setting it on the device that created the room would not reach a second device. That
device would stand the room up from an inbound wrap with a `null` override and stamp its own notes
with one day.

So the default lives in the policy, not in a stored row:
`DisappearingSettingsStore.policyFor(room) = room.override ?: (if (isNotesToSelf(room)) OFF else identityDefault)`.
Every device computes the same answer with no sync.

- A person can still set an expiry on their notes through the same conversation setting. The
  setting is local, which matches how D4 of disappearing-messages already works for every room.
- The one-time disappearing-messages D9 notice is not shown in the notes room while its policy
  is Off.
- Notes sent before this ships keep the expiry they were stamped with. The expiry is part of the
  rumor id and cannot be changed. The room says nothing about this, because those notes were
  already going to disappear and showed an hourglass the whole time (disappearing-messages D12).
- "Off" means the wrap carries no `expiration`, so relays keep the ciphertext for as long as
  they keep anything. That is the point: it is how notes survive a lost phone.

### D5. Notes are stored on your relays, and the screen tells you how durable that is

A disappearing DM only has to outlive delivery. A note to self has to outlive the phone. That
puts the relay question from disappearing-messages D8 in a different light:

- A notes wrap goes to the profile's **own** kind 10050 DM relays when the profile has announced
  some, plus `DefaultDMRelayList`. This is the "send to the recipient's 10050 relays" item that
  disappearing-messages left out of scope, narrowed to the one recipient whose list Giza fully
  trusts: the profile itself. Only relays whose NIP-11 lists NIP-17/NIP-59 support and that pass
  `RelayUrlSecurity` are used.
- Phase 0 finds out whether Giza publishes a 10050 for the profile today. If it does not,
  publishing one is part of Phase 2. It is the same event `InboxAnnouncement` builds for groups.
- The notes room's empty state and its settings say plainly where notes live: *"Notes to self are
  encrypted so only you can read them. They're stored on this device and on your relays. If you
  lose this device, they come back when you sign in again, as long as your relays kept them."*
  The copy must not claim more than that.
- Durability against a relay losing data is not solved here. More than one relay is the
  mitigation. An export is listed under Out of scope.

### D6. The tick means "saved", and it counts the relay, not yourself

Delivery receipts D2 stays as it is: a copy to yourself does not make a message *delivered*. In
the notes room the four states are named differently, and the same `DeliveryStatusIcon` draws
them:

| State | Notes room meaning | Shown as |
|---|---|---|
| Sending | still queued | clock |
| Sent | at least one relay accepted the self-wrap | ✓, described as "Saved" |
| Delivered | never used in a notes room; there is nobody to confirm | — |
| Not sent | no relay accepted it | ⚠, which opens "Not saved", with **Send again** |

The difference is in the `contentDescription` and the message info sheet. No new state is
added. The sheet's `EmptyState` for "no recipients" (delivery-receipts Phase 5 already names "a
note to self" as its example) becomes the per-relay list. That list is the only thing a note's
info can say.

### D7. The room is a notebook, not a group

The notes room reuses `ChatRoomMessagingScreen`, but a room of one has nothing to govern:

- There is no member list, no "add people", no key ceremony, no stored secret, no subgroup and no
  group DM entry. `ChatRoomDetailScreen` for a notes room shows only the disappearing setting and
  the storage explanation (D5).
- Replies, reactions, mentions, in-room search (`InRoomSearchBar`) and the composer shortcuts all
  keep working. Replying to your own note is how a list grows. Reactions are harmless and can
  serve as a checkmark.
- **Adding a person never turns notes into a conversation.** The room id is derived from the
  member set, so adding someone makes a different room. The UI does not offer it at all, so that
  nobody thinks they are sharing their notes.

### D8. Deleting a note is a kind 5 to yourself, and it is remembered

Notes are meant to be kept, so a person needs a way to remove one.

- **Delete** in a note's menu writes a kind 5 rumor `["e", <rumor id>]` into the notes room;
  `DisappearingSettingsStore.stamp` forces `DisappearingMessages.OFF` for `DeletionRequestEvent.KIND`
  in Notes to self even when a finite room override is set, so deletion records never expire ahead
  of earlier permanent notes. The device deletes the note right away, the same hard delete the
  sweeper does (disappearing-messages D6).
- Every other device that receives the kind 5 does the same delete. A deletion that arrives
  before the note does leaves a tombstone, so the note is never filed when it arrives later. The
  same applies when a restored device syncs the wrap again. This reuses `ExpiredGiftWrap`, or a
  sibling keyed on the rumor id with no `dropAfter`, because a kept note's wrap never expires.
- **The ciphertext stays on the relay.** The wrap was signed by a throwaway key, so a NIP-09
  deletion cannot name it. The confirmation dialog says so: *"Delete this note from your devices?
  An encrypted copy may stay on your relays, but Giza won't show it again."*
- Only notes to self can be deleted this way. Deleting a message in a conversation with someone
  else is a different promise, and a separate plan.
- Editing is out of scope. Delete and write it again.

### D9. Opening notes can ask for the lock, and notes stay off other surfaces

- **Lock.** When a biometric or PIN lock is enabled for the profile, opening the notes room asks
  for it again if the app has been in the background since the last unlock. A setting, "Lock
  notes to self", is on by default when a lock exists and hidden when none does. Giza does not
  add a separate notes PIN. One secret for the profile is enough, and a second one is a secret
  people forget.
- **Screen capture.** While the notes room is on screen, Android sets `FLAG_SECURE`, and iOS
  covers the app-switcher snapshot. Desktop has no equivalent, and the plan does not claim one.
- **Clipboard.** Copying a note goes through `ClipboardExpiry`, marked sensitive where the
  platform supports it.
- **Chat list.** While "Lock notes to self" is on, the notes row's preview reads "Locked" instead
  of the latest note.
- **Notifications.** Notes never notify (D3), so no text reaches the notification shade.

### D10. Where Notes to self lives on screen

- **Messages list:** one row pinned above the conversations, titled "Notes to self" with the
  profile's avatar. It shows even before the room exists. Tapping it calls
  `createNip17ChatRoom(user, emptyList())`, which is idempotent, and pushes
  `ChatRoomMessagingRoute`. The row cannot be archived or left, because there is nothing to
  leave.
- **New chat FAB:** a "Notes to self" item, for people who look there first.
- **Two-pane layout:** the notes room opens in the detail pane like any room
  (`Breakpoint.Expanded`). In a pane the `NavigateBackButton` is absent, as for every room.
- **Read-only profiles** (npub sign-in) show no row, consistent with the rest of messaging.
- **Multiple profiles:** each profile has its own notes room, derived from its own key. A note
  never crosses profiles.

### D11. Saving into notes from elsewhere respects the sender's expiry

"Save to notes to self" in a message's menu copies its text into a new note, with a quote
reference to the original. It is offered:

- on your own messages, always;
- on someone else's message only if that message carries **no** `expiration`.

Copying a message its sender meant to disappear into a store that keeps it forever would undo the
sender's choice (disappearing-messages D1: the sender decides). The menu item is absent, not
disabled, on such a message. Disabling it would advertise a workaround (copy and paste) that the
app cannot prevent but does not have to invite. The system share sheet ("Share to Giza") is Out
of scope.

## Phases

### Phase 0: this document, and nine checks

1. **The room id.** Confirm that `GiftWrapPayload.participantPTags()` includes the sender, so
   that `deriveChatRoomId` over `{sender} ∪ {sender}` equals `deriveChatRoomId({sender})`. Pin
   it in a test before D2 changes the tags.
2. **Existing rooms.** Find every path that can make a one-member room today (member picker,
   ceremonies that drop to one member, `leaveChatRoom`, a NIP-17 room whose other members left).
   A one-member room that *used* to have other people is not a notes room. It keeps its title and
   must not suddenly show the notes UI. Decide the test for "is notes": member set `== {user}`
   *and* no subject, *and* no DKG session, mirroring `findDirectMessageRoom`.
3. **The rumor id on both sides.** Confirm that the inbound payload's `rumorEventId()` equals the
   outbound row's `giftWrapPayloadId` for a kind 14 sent by this device, including after the
   expiration stamp. List every kind that reaches `persistInboundChatMessage`.
4. **The 10050.** Does Giza publish a kind 10050 for the user's profile? Where does
   `getDmRelaysForPublicKey` read from? What does the sign-in sync (`SignInSync`) fetch?
5. **The relay's memory.** Does `ephemeral.mantra.press` keep events across restarts, and for
   how long without an `expiration`? If it is truly ephemeral, D5 needs at least one more default
   relay before notes can be promised to come back on a new device.
6. **History on a new device.** Does the inbound NIP-17 subscription or negentropy pass fetch
   wraps p-tagged to the user with no `since` bound? If restore only sees recent wraps, old notes
   never come back. See [long-running-sync.md](./long-running-sync.md).
7. **Bennu.** Does Bennu file a self p-tagged kind 14? Does it have the same "our own message
   coming back" drop? A Bennu install of the same key would then see an empty notes room, which
   is acceptable but should be written down.
8. **Other clients.** Check what Amethyst and 0xchat send for a chat with yourself (whether
   there is a self `p` tag, and whether there is a subject). Match their shape if it costs
   nothing.
9. **Remote signers.** Measure a note's round trip through NIP-46 (`RemoteSignerSession`) and
   NIP-55 (`Nip55ExternalSigner`): one NIP-44 encrypt to seal and one decrypt per note on read.
   If opening a long notes room asks the signer hundreds of times, Phase 2 decrypts lazily.

**Done when:** each answer is written under this phase, and D2, D4 and D5 are corrected if an answer
changes them.

**Done, 2026-12-22**, against `56fe18cc`, quartz 2.20.1, and Bennu's `bennu-kmp` at `2db6dde5`.

1. **The room id holds.** `participantPTags()` starts from the payload's author and adds every
   `p` tag. `aggregatedParticipantsPublicKey` then maps to `pubKey` and makes a set, so a self `p`
   tag with a different relay hint still collapses to `{user}`. One catch: the inbound path
   builds `Participant` rows from the `PTag` set, and `Participant` has an autogenerated key
   with no unique index. A self tag whose relay hint differs from the wrap's relay would make
   two rows for one person. Phase 2 dedupes participants by public key before it writes them.
2. **One-member rooms.** No screen makes a NIP-17 room of one. Both callers of
   `createNip17ChatRoom` (`SelectQuorumViewModel` and the repository) need other people.
   Participants are only ever removed in Marmot rooms (`MarmotInboundManager`), so a Marmot
   room can shrink to `{user}`, but a NIP-17 room cannot. The test for a note to self is
   therefore `mlsGroupState == null`, members `== {user}`, and no subject. A DKG session
   cannot exist in a room of one, so it needs no clause.
3. **The rumor id matches.** An outbound row's id *is* the rumor hash (`EventHasher.hashId` over
   the stamped tags). An inbound row's id is the seal's, but `rumorEventId()` recomputes the rumor
   hash from the same fields, and the seal carries no tags (disappearing-messages D5), so it is
   the same value. Only kind 14 reaches `persistInboundChatMessage`. Reactions, deletions and
   protocol kinds take other branches.
4. **The 10050 is already there.** `DatabaseNostrRepository` publishes a kind 10050 from
   `DefaultDMRelayList` when it creates a profile. `persistAndBroadcastGiftWrap` already sends
   each wrap to the defaults plus the recipient's verified 10050, which for the self-copy means
   the user's own relays. D5's relay half needs no code, only a test that pins it.
5. **The relay.** `ephemeral.mantra.press` answers NIP-11 as `nak serve` v0.20.6, "a local relay
   for testing, debugging and development", supporting NIPs 1, 9, 11, 40, 42, 45, 70, 77 and 86.
   Whether it keeps events across restarts cannot be seen from outside. Until someone who runs
   it says so, the D5 copy does not promise that notes come back. It says notes come back "as
   long as your relays kept them", which stays true either way.
6. **History is capped.** `Nip17Filters.inbox` has no `since`, but it carries `limit = 50`, and
   `SynchronizationViewModel` puts that limit on the negentropy request. The live subscription
   asks for 100. A new device therefore gets back roughly the newest 50 to 100 wraps per relay,
   counting every conversation. Older notes do not return. Phase 2 adds `Nip17Filters.history`,
   with a larger bound, queued when the notes room is opened.
7. **Bennu** has both gaps Giza has. It drops its own messages coming back
   (`NostrDao.kt:2021`), and it leaves the author out of the `p` tags
   (`DatabaseChatRepository.kt:595`). A Bennu install of the same key will not show notes
   written in Giza. A note written in Bennu reaches Giza with no `p` tag, and Giza already files
   it in the `{user}` room, because the room id comes from the author either way.
8. **Other clients.** quartz's `NIP17Factory.createMessageNIP17` wraps to `groupMembers()`,
   which is the `p` tags plus the author. Amethyst, writing to yourself, puts your key in the
   `p` tag, which is what D2 does. quartz's `createDeletionNIP17` is a kind 5 wrapped to the
   same members, which is the shape D8 uses.
9. **Remote signers** cannot be measured without a device. This moves to the Phase 7 device
   run. Decryption is not made lazy in advance.

### Phase 1: pin today's behaviour, and the pure core

- Tests that pin today's behaviour, so the later phases show up as diffs:
  - `deriveChatRoomId({user})` is stable and equals the id of a room built from an inbound self
    wrap;
  - a one-member room's rumor has no `p` tag (the bug D2 fixes);
  - an inbound self-authored kind 14 is dropped (the bug D3 fixes).
- `NotesToSelf` (in `nostr/`) is pure, with no database access:
  - `roomIdFor(userPublicKey)`;
  - `isNotesToSelf(room)`, using the test from Phase 0 check 2;
  - `receiverTags(room)`, the D2 rule.
- `DisappearingMessages.policyFor(override, isNotesToSelf, identityDefault)`, the D4 rule, with
  a jvmTest for each combination.
- **Strings.** Replace the hardcoded `"Note to Self (…)"` in `LocalChatRoom` with
  `Res.string.notes_to_self` ("Notes to self"). Fold `notification_note_to_self` into the same
  wording. `./gradlew :composeApp:m3Audit` gains no title-case strings.

**Done when:** jvmTest is green, and the pinning tests fail in exactly the places Phases 2 and 3
will change.

**Built**, in `58aa19c5`.

- `NotesToSelf` (`nostr/NotesToSelf.kt`) has `roomIdFor`, `roomIdOrNull`, `isNotesToSelf` and
  `receiverKeys`. `roomIdFor` caches the last answer, because the chat list asks once per row.
- **Different from the plan:** `isNotesToSelf` tests the room's id, not its member rows: a
  NIP-17 room with `id == deriveChatRoomId({user})`. That id already means the members are
  `{user}`, no participant rows are needed, and every device gets the same answer, including
  one that has not loaded the rows yet. A subject does not stop a room being notes, because a
  subject cannot add a member. A key that is not on the curve (seen in migration fixtures)
  answers no rather than throwing.
- `DisappearingMessages.policyFor` takes `isNotesToSelf`.
- `LocalChatRoom` draws the room as `Res.string.notes_to_self`. `notification_note_to_self` says
  the same.
- `NotesToSelfTest` (commonTest) covers the rules. `NotesToSelfJvmTest` uses two in-memory
  databases with one key and pins today's behaviour: no `p` tag, and nothing filed on the
  second device.

### Phase 2: send to yourself, and file what your other devices sent

- `sendChatMessage` uses `NotesToSelf.receiverTags` (D2).
- `DisappearingSettingsStore.stamp` uses `policyFor` (D4). The disappearing-messages D9 notice
  checks the effective policy, not the identity default.
- `persistInboundChatMessage` uses the rumor-id match (D3), for every NIP-17 room. Add a two-key
  jvmTest:
  - device A sends, device B (same key, separate database) files the line as its own;
  - A receives its own copy back and files nothing;
  - a redelivery files nothing.
- **Relays (D5).** Already done (Phase 0, check 4). A test pins that the self-copy's target
  relays are the defaults plus the user's own verified 10050.
- **History (D5).** `Nip17Filters.history(publicKey)`: the inbox filter with a larger bound,
  queued as a negentropy request on the user's DM relays when the notes room is opened
  (Phase 0, check 6).
- Inbound participants are deduplicated by public key (Phase 0, check 1).
- `DeliveryStatus` for a notes room counts relay acceptance (D6).

**Done when:** two installs of one profile see each other's notes, in both directions, on the
e2e harness ([e2e-harness.md](./e2e-harness.md)), and a fresh install from the recovery code sees
notes written before it existed.

**Built.** What was checked is two in-memory databases holding one key, exchanging the real wraps
each sealed through `NostrDao.storeNostrEvent`. That is everything but the relay. The e2e harness
and the restore are not run here. They move to the Phase 7 device run.

- `nip17ReceiverTags` is the one builder of a NIP-17 rumor's `p` tags. `sendChatMessage`'s copy of
  the loop and its TODO are gone, and reactions go through it too.
- `persistInboundChatMessage` files our own kind 14 unless a line already exists under its rumor
  id, for **every** NIP-17 room. Such a line is filed with `isUserMessage = true` and a
  `ChatMessageNostrEventRelation` to the wrap it came in.
- **Since merging `giza` (`5ef1a96c`):** `giza` had independently begun filing own-account
  messages from another device. Its version of `persistInboundChatMessage` is the one kept,
  because its checks are stronger: per-room lookups, the canonical rumor id, and a duplicate-wrap
  check, all pinned by `Nip17SelfHistoryReconciliationJvmTest`. What this plan adds on top is the
  optional `wrapEventId` and the link to the wrap. `LinkPreviewSendJvmTest` had asserted that a
  self-only rumor leaves its author out of the `p` tags. It now asserts the D2 rule, and the
  64 KiB wrap budget still holds with the tag included.
- `DeliveryStatus.of(…, arrivedFromRelay)` gives such a line `Sent`, because a relay held it. It
  applies only to NIP-17 lines. A Marmot line is also linked to its kind 445, and the migration
  test for delivery recipients caught that.
- `GiftWrapPayload.participantPTags` keeps one tag per person.
- `DisappearingSettingsStore` decides notes by room id in `policyFor`, and adds `observePolicy`
  (the hourglass and the notice) and `observeRoomDefault` (the setting's "Use default" row, which
  reads Off in notes). The two screens no longer combine the flows themselves.
- `Nip17Filters.history` (limit 1,000) is queued as a negentropy request on the user's DM relays
  whenever the notes room is opened (`ChatMessageListViewModel.scheduleSynchronization`).
- Tests in `NotesToSelfJvmTest`:
  - the author is in the rumor's `p` tag, and the room id is unchanged;
  - a second device files the note as the user's own, and its tick says sent;
  - notes travel in both directions;
  - nothing is filed twice when a wrap comes back or is delivered again;
  - a conversation's own half reaches a second device;
  - notes are Off under an Hour identity default, and an override still applies;
  - a note's wrap goes to the defaults plus the user's own 10050.

  `DeliveryStatusTest` covers the arrived rule.

### Phase 3: the screens

- The pinned Messages row and the FAB item (D10). Strings come from the catalogue, in sentence
  case.
- The notes room's app bar: title "Notes to self", `NavigateBackButton` when pushed, and no
  member avatars.
- The empty state, with the D5 sentence as its required message. The room has all four states:
  `LoadingDataIndicator`, `EmptyState`, `ErrorState(onRetry = …)` and loaded, wrapped in
  `ScreenStateTransition`.
- `ChatRoomDetailScreen` for a notes room shows only the disappearing setting and the storage
  explanation (D7). Every group action is absent.
- Disappearing settings show "Off" as the room's default, with the same hourglass behaviour as
  any other room when a person turns it on.
- The message info sheet's per-relay list, and "Saved" / "Not saved" wording (D6).
- jvmTests for the view model's four states and for a notes room's detail-screen actions.

**Done when:** `./gradlew :composeApp:m3Audit` passes with no new budget used, every state can be
reached from a fixture, and the room works in the two-pane layout.

**Built.**

- **The list.** `ChatRoomListViewModel.initiate` stands the notes room up with
  `createNip17ChatRoom(user, [])`, which is local and idempotent, so the room is always in the
  list. `NotesToSelf.pinnedFirst` puts it on top with a stable sort. Its preview drops "You:",
  and while it is empty it reads "Only you can read these". **Different from the plan:** the
  row is a real room from the first launch, rather than a placeholder that creates the room on
  tap. One code path draws it, and a room is all a placeholder would have made anyway.
- **The sheet.** `NewChatBottomSheetDialog` has a "Notes to self" item. It opens the room
  through the home screen's `onOpenChatRoom`, so on a wide window it opens in the detail pane.
- **The room.** Its title comes from Phase 1. An empty notes room shows `EmptyState` with the D5
  sentence and a lock icon, in place of the generic "no messages" line.
- **Details.** `ChatRoomDetailScreen` returns early for a notes room into `NotesToSelfDetail`:
  the disappearing setting, a "Where notes are kept" row, and the D5 sentence. Nothing of a
  group is composed.
- **Ticks.** `DeliveryStatusIcon(…, isNotesToSelf)` and `MessageInfoSheetContent(…,
  isNotesToSelf)` say Saving, Saved and Not saved. The sheet leaves out the recipients section
  and keeps the relays, which list every attempt, because a note has no recipients. **Send
  again** is unchanged.
- **Not built:** a view-model test for each of the room's four states. The notes room uses the
  messaging screen's own states, which are already tested. Only the empty state is new, and
  `NotesToSelfScreensJvmTest` does not reach it, because the transcript needs a live view model.
- Tests: `NotesToSelfScreensJvmTest`, which checks that the details show the setting and storage
  and no members or leave action, and that the info sheet says Saved with no recipients.
  `NotesToSelfTest` covers the pinning. `m3-audit`, `brand-audit` and `wallet-audit` pass.

### Phase 4: delete a note

- `NotesToSelf.deletionTags(rumorId)`, and the kind 5 send through the normal path. Its expiry
  is forced to `Off` in the notes room even under a finite room override, so deletion records never
  expire ahead of earlier permanent notes.
- The receiver deletes the note through the sweeper's existing hard-delete routine, so every
  table D6 of disappearing-messages lists goes with it.
- A rumor-id tombstone stops a note from being filed again on a later sync or a restore. A
  deletion that arrives first is held, and the note is never filed (D8).
- A confirmation dialog with D8's sentence, and the outcome reported through `rememberNotifier`
  ("Note deleted").
- Tests:
  - delete on A removes it on B;
  - a deletion that arrives before the note means the note is never shown;
  - a restore that re-syncs both shows nothing;
  - a quoted reply to a deleted note shows "This note to self was deleted" and not the text.

**Done when:** the four tests pass, and no table still holds the text after a delete (a jvmTest
per table, as disappearing-messages did for the sweeper).

**Built.**

- **Different from the plan: no tombstone keyed on the rumor id.** `DisappearingSettingsStore.stamp`
  always stamps notes-room kind 5 records with `DisappearingMessages.OFF` even if a finite override
  is set on the room. Its row is the record that the note
  was deleted. `NotesToSelfDeletion.deletedRumorIds` reads it back, and a device restored from the
  recovery code fetches it with the notes. There is no new table and no migration.
- A deleted note's wraps are added to the existing `ExpiredGiftWrap` until 9999-12-31
  (`REMEMBERED_UNTIL`), so a re-sync never opens them. Every device holds the same single wrap
  for a note, because a note is sealed only to its author.
- `DatabaseChatRepository.deleteNoteToSelf` queues the kind 5 first, and then forgets the note
  through `DisappearingDao.sweepPayload`. That is the sweeper's own hard delete: the payload, its
  wraps and seals, the line, and the reactions. The order means a crash in between leaves a note
  that the other devices still delete. It refuses any room that is not a note to self.
- Inbound, a kind 5 deletes a note only when it is the owner's own, in the owner's own notes
  room. A note whose deletion is already on file is dropped on arrival (`dropOnArrival`, until
  `REMEMBERED_UNTIL`) before its payload is stored.
- The message menu has **Delete** for notes only. An `AlertDialog` shows D8's sentence, and
  `rememberNotifier` reports "Note deleted" or "Couldn't delete the note".
- A reply quoting a deleted note shows the existing "Original message unavailable". Quotes are
  resolved from the live transcript, so the text has nowhere to come from. No new string was
  added.
- Tests in `NotesToSelfJvmTest`:
  - deleting on one device deletes on the other, and the tombstones hold;
  - a deletion that arrives first means the note is never filed;
  - a restore shows nothing, in either order;
  - the call refuses a conversation.

  After a delete, each test checks the chat line and the payload for the words.

### Phase 5: the lock and screen privacy

- The "Lock notes to self" setting, and re-authentication on opening the room (D9). This means
  finishing the background-time tracking that `SovereignWalletViewModel` has commented out, but
  only for this gate. App-wide auto-lock stays its own decision.
- Android `FLAG_SECURE` and the iOS app-switcher cover while the notes room is composed, removed
  when it leaves the composition. Tested by asserting on the window flag in an instrumented test
  where one exists, and by hand otherwise.
- `ClipboardExpiry` for "Copy" in the notes room.
- The "Locked" chat-list preview.

**Done when:** with a lock on, opening notes after the app was backgrounded asks for it, a
screenshot on Android is blocked, and the app switcher shows no note text on Android or iOS.

**Partly built.** The lock is not built, because Giza has no lock to ask for:

- `UserPrefs.getLockBiometricsEnabled` and `getLockPinEnabled` are read at startup and written
  nowhere.
- The startup screen's prompt is the placeholder "Lock prompt coming soon.", with the biometric
  code commented out.

A "Lock notes to self" setting that is hidden whenever no lock exists would never be seen, and
re-authenticating against nothing would be dead code. The lock and the "Locked" chat-list preview
wait on an app lock, which is a plan of its own. When that lands, this gate is a
`DisposableEffect` on the notes room and one row in its details.

What is built:

- `KeepOffScreenCaptures()` (expect/actual, in `ui/composable/widgets`):
  - Android sets `FLAG_SECURE` while the notes room is composed. It counts callers per activity,
    so overlapping screens never clear the flag early.
  - iOS is a no-op for now. The app-switcher cover needs a resign-active observer and a cover
    view, and this was written on Linux, where the iOS target cannot be compiled. Shipping
    untested iOS code would risk breaking the iOS build.
  - Desktop has nothing to call.
- Both message copy and fenced code-block copy go through `ClipboardExpiry.clearLater`
  (process-scoped, so it still clears after immediate navigation), and note bodies omit
  `SelectionContainer` so selection/keyboard copy cannot bypass expiry.
- Notes never notify (Phase 2), so no text reaches the notification shade.
- Checked: `compileDebugKotlinAndroid` and `compileKotlinJvm`. Blocking an Android screenshot is a
  device check and moves to Phase 7.

### Phase 6: save to notes to self

- The menu item in `ChatTranscript`'s message `DropdownMenu`, offered per D11. Its absence on an
  expiring message from someone else is pinned in a test.
- The new note quotes the original by reply tag, so the source shows. If the original
  disappears, the quote shows "This message has disappeared", per disappearing-messages D6.
- The outcome reported through `rememberNotifier` ("Saved to notes to self"), with an action
  that opens the room.

**Done when:** the rule in D11 is pinned for each of the three cases: your own message, a
non-expiring message, and an expiring one.

**Built.**

- `NotesToSelf.canSaveToNotes` is the D11 rule. It also requires a plain message
  (`ChatMessage.TYPE_MESSAGE`) with words, outside the notes room, so a ceremony's line is never
  offered. In a Marmot room, `expiresAt` is the group's retention, so the group's choice is kept
  the same way.
- **Different from the plan: the words only, with no reply tag to the original.** A reply tag
  would point at a message in another room. The notes room can never resolve it, so it would
  always show "Original message unavailable", which is noise and hides the note's own text.
  `ChatMessageListViewModel.saveToNotes` writes `formatChatMessageForClipboard`'s text as a new
  note, the same text Copy would give.
- The outcome is reported as "Saved to notes to self" or "Couldn't save to notes to self". The
  notifier has no action slot, so the snackbar does not open the room. The pinned row is one tap
  away.
- Tests: `NotesToSelfTest` covers the three cases and the lines that are never offered.
  `compileDebugKotlinAndroid` is clean and `m3-audit` passes.

### Phase 7: the record, and devices

A device run, written up under this phase as previous plans have done:

1. Write notes on an Android phone, open the same profile on desktop, and see them there.
2. Write on desktop, see the note on the phone.
3. Delete on the phone, see the note vanish on desktop.
4. Wipe the phone, restore from the recovery code, and see the surviving notes come back with
   the deleted one absent.
5. Turn on a one-hour expiry in the notes room, and see it honoured on both devices.
6. Use a remote signer (NIP-46) profile, and time opening a room of 200 notes.
7. Open the same key in Bennu and record what it shows (Phase 0 check 7).
8. Confirm the Android screenshot is blocked and the app switcher shows no note text.

**Done when:** each step's result is written down, and any failure has an issue or a follow-up
phase.

**Not done.** The run needs two phones and a desktop, and it was not available where Phases 0 to 6
were built. What stands in for it until then:

- Two-database tests in jvmTest (`NotesToSelfJvmTest`) cover what steps 1 to 4 exercise. Each
  database seals real wraps, which are handed to the other through `NostrDao.storeNostrEvent`.
  The tests cover both directions, a redelivery, deleting in either order, and a third device
  standing in for a restore. What they cannot cover is a relay: whether
  `ephemeral.mantra.press` keeps a note across its own restarts (Phase 0, check 5), and whether
  `Nip17Filters.history` reaches old notes on a real relay.
- At `6083d095`: `./gradlew :composeApp:compileDebugKotlinAndroid :composeApp:jvmTest
  :composeApp:m3Audit` is green, with 366 test classes and 2,728 tests. `brand-audit` and
  `wallet-audit` pass.
- Not compiled anywhere: the iOS target. The only iOS source added is a one-line no-op actual
  (`KeepOffScreenCaptures.ios.kt`).

Still to do on devices, in the order above:

- Steps 1 to 4 against the real relay.
- Step 5. The notes override is local to each device, so a one-hour expiry set on the phone does
  not reach the desktop. Each device follows its own setting, as disappearing-messages D4 does
  for every room.
- Step 6, with a remote signer.
- Step 7, in Bennu. Phase 0 predicts an empty notes room there.
- Step 8 on Android.

## What this does not do

- It does not make notes unreadable to someone who holds the profile's secret key or recovery
  code. That key is what they are encrypted to.
- It does not delete the ciphertext from relays (D8).
- It does not guarantee a relay keeps the notes (D5).
- It does not store notes on the device any differently from other chats.
- It does not stop screenshots on desktop or photos of the screen.

## Risks

- **Filing your own messages in every room (D3).** This changes what a second install shows in
  every NIP-17 conversation, not just notes. A wrong match would duplicate lines on the sending
  device. The rumor-id test in Phase 0 check 3 and the redelivery test in Phase 2 guard against
  it. If the rumor id ever differs, nothing is filed twice, because the match falls back to
  "already filed" by payload id.
- **A room that was a group becomes "notes".** If everyone else leaves a NIP-17 room, its member
  set can shrink to `{user}`. Phase 0 check 2 makes `isNotesToSelf` strict enough that such a
  room keeps its name and history.
- **Relays that forget.** The default DM relay describes itself as a development relay. Until
  Phase 0 check 5 is answered, the restore promise in D5 is not safe to print.
- **Old notes that were going to expire.** People who used the incidental room have notes
  stamped with one day. They disappear as stamped. The policy change only affects notes written
  afterwards (D4).
- **Remote signers.** A room of many notes may mean many signer prompts. Phase 0 check 9 decides
  whether decryption has to be lazy.

## Out of scope

- Editing a note. Delete and write it again (D8).
- Attachments and kind 15 file messages in notes.
- Notes kept on the device only, with no relay copy. This is a reasonable option for people who
  distrust relays, and it is a follow-up. It sends nothing, so it needs its own storage story.
- Folders, tags, pinning and full-text search across notes beyond `InRoomSearchBar`.
- Sharing a note with someone. Use "Forward" into a conversation, which already exists as
  copying text.
- The system share sheet ("Share to Giza").
- Encrypting note text on the device beyond how other chats are stored.
- An export of notes to a file.
- Deleting messages in conversations with other people (D8).

## Order and size

| Phase | Depends on | Size |
|---|---|---|
| 0 Checks | none | small |
| 1 Pin and pure core | 0 | small |
| 2 Send and file across devices | 1 | medium, and the largest risk (D3 touches every room) |
| 3 Screens | 1 (2 to be useful) | medium |
| 4 Delete | 2 | medium |
| 5 Lock and screen privacy | 3 | small to medium |
| 6 Save to notes | 3 | small |
| 7 Record and devices | all | small |

Phases 2 and 3 can be built in parallel once Phase 1 has landed. Phases 1–3 make a shippable first
version: notes that sync, don't disappear, and look like notes. Phase 4 adds deleting, and Phase 5
keeps notes off the lock screen, screenshots and the app switcher.

## Checking the work

```bash
./gradlew :composeApp:compileDebugKotlinAndroid :composeApp:jvmTest
```

```bash
./gradlew :composeApp:m3Audit
```

```bash
./gradlew check
```
