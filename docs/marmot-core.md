# Giza Marmot core

`giza-marmot-core` is the shared Kotlin Multiplatform module for the protocol and verification
rules that must mean the same thing in the interactive app and the headless agent bridge. This
note records its boundary at `27fb609e`, on 2026-12-18.

## Consumers and ownership

`settings.gradle.kts` includes `:giza-marmot-core` alongside `:composeApp` and
`:giza-agent-bridge`. Both consumers declare it directly:

- `composeApp/build.gradle.kts` uses `implementation(projects.gizaMarmotCore)` for the Android,
  iOS, and desktop app;
- `giza-agent-bridge/build.gradle.kts` uses the same module for the JVM daemon.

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

This is also why `giza-agent-bridge` uses core rather than maintaining a second governance
implementation.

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

## `RetainedEpochAppGuard`: no unverified retained application decryption

`RetainedEpochAppGuard` protects inbound application messages when an outer layer opens only with
a retained exporter secret or when convergence could change the canonical branch during inbound
processing. Retained-epoch application decryption is rejected with:

> Prior-epoch application messages are disabled pending sender signature verification

The guard serializes per-group processing, settles due convergence before taking a canonical
snapshot, probes current-epoch private application frames through non-mutating `MlsGroup.decrypt`,
and rechecks the result against the same epoch, exporter secret, tree hash, confirmed transcript
hash, and verified sender leaf. Any unprobed or context-changed application result fails closed.

`COMMIT`, `PROPOSAL`, and convergence candidate-branch events continue through their full-verification
paths. Re-enabling retained application messages requires upstream past-group context and leaf
signature keys with complete `FramedContentTBS` verification; skipped-key persistence alone is not
that verification. See [marmot-v2.md](./marmot-v2.md) and [mls-skipped-keys.md](./mls-skipped-keys.md).

## Rule for future code

If a change affects room identity, keyed-room recognition, governance authorization, event
signatures, or retained-epoch acceptance, decide first whether both `composeApp` and
`giza-agent-bridge` need it. If both do, the rule belongs in `giza-marmot-core` with tests that run
against the shared implementation, not in a UI view model or an IPC adapter. Persistence,
presentation, transport, and user/agent approval remain in the consumer.
