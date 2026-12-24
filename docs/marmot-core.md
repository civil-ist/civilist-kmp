# Giza Marmot core

`civilist-marmot-core` is the shared Kotlin Multiplatform module for the protocol and verification
rules that must mean the same thing in the interactive app and the headless agent bridge. This
note records its boundary at `27fb609e`, on 2026-12-18.

> **Repository ownership note:** The duplicated `:civilist-agent-bridge` Gradle module was
> removed from `civilist-kmp`. The canonical headless agent bridge (`:giza-agent-bridge`) lives
> only in `giza-kmp`, while `civilist-kmp` keeps `:civilist-marmot-core` (synced from `giza-kmp`)
> for `:composeApp`.

## Consumers and ownership

`settings.gradle.kts` in `civilist-kmp` includes `:civilist-marmot-core` alongside `:composeApp`:

- `composeApp/build.gradle.kts` uses `implementation(projects.civilistMarmotCore)` for the Android,
  iOS, and desktop app;
- `giza-agent-bridge/build.gradle.kts` in `giza-kmp` uses the corresponding `:giza-marmot-core`
  module for the JVM daemon.

The module exposes the pinned quartz, marmot-kmp, mls-kmp, and crypto-kmp APIs to those consumers.
It is not another Marmot engine, persistence layer, or UI package. `MlsGroupManager` and platform
stores remain with the consumer, while the rules below stay outside app-specific control flow so a
phone and a bridge reach identical accept/refuse decisions.

## `GovernanceGate`: the governed-commit boundary

A room is governed when `GovernanceMarker` and `KeyedRoomPathParser` recognize its recorded keyed
room path and floor. `GovernanceGate.minimumAdmins` exposes that floor; `isGoverned` tests whether
it exists.

For a governed room:

- `isBareCommit` identifies a commit sent without an envelope, and the inbound path drops it.
- `inspect` runs an inner commit on a throwaway copy of the group, records its complete proposal
  list and committer, and evaluates the resulting state rather than trusting the event's prose.
- Admission binds the envelope to the group's current epoch and state, so two devices do not apply
  different governance decisions from the same bytes.
- Framed-commit validation checks TLS shape and can bind exact prior/pending state through
  transcript-hash and confirmation-tag checks; it rejects contaminated `preCommitExporterSecret`
  blobs.

The wire forms are defined in `GovernanceEvents`:

| Kind | Role |
|---|---|
| **30370** | `GovernanceStatementEvent`: the room-signed statement of the governance change |
| **30371** | `OwnCommitEvent`: an exempt commit signed by its own committer |
| **30373** | `GovernanceCarrierEvent`: the member-carrier that transports a room-signed statement |
| **445** | the complete inner MLS group event carried by the envelope |

A 30373 carrier does not make its member-author authoritative. The nested 30370 statement is
verified on its own room signature, and the complete inner kind:445 is checked independently. See
[member-admin-promotion.md](./member-admin-promotion.md) for R2 and the self-remove/self-update
exemptions.

## Governance event and signature verification

`RoomSignatureCheck.isSignedByRoom` requires all three of:

1. `event.pubKey` equals the room id;
2. the event id matches its serialized fields through `EventHasher.hashIdCheck`; and
3. the 64-byte BIP-340 signature verifies against that id and public key.

`GovernanceEvents.innerCommitOf` separately requires the nested event to be kind:445 and verify.
Promotion handover similarly binds the share table and key state to what the group signed rather
than to the proposer's claim. `GovernanceChange.of` reconstructs adds, removals, admin-policy, and
component changes from the actual proposal list; malformed or unresolvable changes fail closed.

This is also why the canonical agent bridge in `giza-kmp` uses the shared core rather than
maintaining a second governance implementation.

## `KeyedRoomPathParser`: room type and derivation

`KeyedRoomPathParser` reads the exact marker **`Shared key path: `** from a room description and
parses decimal `m/…` segments. Every segment must be nonempty and in **0..0xFFFFFFFF**. Hardened,
negative, malformed, and out-of-range segments are rejected.

`isKeyedRoom` requires this recorded path, not a local `GroupKeyState`. Key state supplies key and
threshold binding when available; it is not the room-type marker. The parser is shared by
`SharedKeyDerivation`, `AdminGovernance`, and `GovernanceGate`, preventing app/bridge disagreement
about which rooms require governance.

## `MarmotRoomIdentity`: derived id versus routing address

Current-profile `nostr_group_id` is a random routing address, not the derived threshold-key room id
used by DKG, chronicles, and room signatures. `MarmotRoomIdentity` carries the latter as a separate
line in the room description:

```text
Room id: <64 hex>
```

`describe` adds that marker if it is absent. `parse` accepts 64 hexadecimal characters in either
case and normalizes the returned id to lowercase; it does not require lowercase input. The value
is a creator claim until the room's key state verifies the derivation, as
`GroupKeyStateManager.adopt` does. `MarmotRoomIdentity` does not replace routing ids or make a
random routing address authoritative for threshold signatures.

## `RetainedEpochAppGuard`: verified former epochs and current-context binding

Former-epoch application messages use mls-kmp's verified path, which checks the complete
`FramedContentTBS` against the epoch's own tree and GroupContext. marmot-kmp also binds the inner
author to the identity the sender leaf held in that epoch. Giza does not impose the older blanket
rejection on those verified messages.

`RetainedEpochAppGuard` handles the remaining current-epoch race: convergence could change the
canonical branch during inbound processing. It serializes per-group processing, settles due
convergence before taking a canonical snapshot, probes current-epoch private application frames
through non-mutating `MlsGroup.decrypt`, and rechecks the result against the same epoch, exporter
secret, tree hash, confirmed transcript hash, and verified sender leaf. Any unprobed or
context-changed current-epoch result fails closed. `COMMIT`, `PROPOSAL`, and candidate-branch
results continue through their own paths; a candidate-branch app message is not a delivery.
See [marmot-v2.md](./marmot-v2.md) and [mls-skipped-keys.md](./mls-skipped-keys.md).

## Rule for future code

If a change affects room identity, keyed-room recognition, governance authorization, event
signatures, or retained-epoch acceptance, decide first whether both `composeApp` and
`giza-agent-bridge` (in `giza-kmp`) need it. If both do, make the change in `giza-kmp`'s
`:giza-marmot-core` (synced here as `civilist-marmot-core`) with tests that run
against the shared implementation, not in a UI view model or an IPC adapter. Persistence,
presentation, transport, and user/agent approval remain in the consumer.
