# Agent bridge and Hermes provisioning

The canonical headless agent bridge daemon (`:giza-agent-bridge`) lives in `giza-kmp` (the
duplicated `:civilist-agent-bridge` module was removed from `civilist-kmp`) and runs headless
Hermes agent profiles against the same Marmot and governance rules as civil.ist.
`HermesProvisioningClient` is the app's separate NIP-98 HTTPS client in `civilist-kmp` for
provisioning and managing those profiles. This note records the current operational boundary at
`27fb609e`, on 2026-12-18. It contains no profile secrets or credential material.

## Daemon entry point and CLI

`mobi.giza.bridge.MainKt` installs Quartz log redaction, constructs the transport and IPC server,
loads existing profiles, and shuts down in reverse order through a shutdown hook.

Defaults:

- profiles root: **`/var/lib/hermes-profiles`**
- IPC socket: **`/run/giza-agent-bridge/bridge.sock`**

Two explicit overrides are supported:

- `--profiles-root <path>`
- `--socket <path>`

Any other argument is rejected. Startup first calls `startServer`, then `loadExistingProfiles`.
Shutdown stops IPC, closes transport, and cancels the daemon scope.

## Profiles and reload

A loadable profile directory contains `profile.json` and its private `.env` configuration, has no
`.hermes-profiles-recreate.json` marker, declares `platform = "giza"`, and has a profile name equal
to its directory name. Unsupported platforms, missing files, invalid configuration, and mismatched
names are skipped or rejected without logging secret contents. Runtime state lives in that
profile's **`giza-bridge-state/`** directory.

Configuration enforces allowed users, allowed groups, valid relay URLs, and up to 64 validated
`pr_review_allowed_repos` entries. `requireMention` defaults true. Private key material is required
by the runtime but is redacted from `toString` and must never appear in documentation or logs.

At daemon startup, every loadable profile is registered and started. The JSON-lines IPC operation
**`reload_profile`** revalidates and replaces the engine when its configuration changes, while
**`profile_status`** exposes connection, key-package, and joined-room status. Replacing an engine
does not relax its allowlists or ceremony approval requirements.

## IPC

`BridgeIpcServer` multiplexes a **Unix-domain-socket JSON-lines** protocol for admin lifecycle
calls, streaming subscriptions, outbound sends, and ceremony operations. The request-line guard is
`line.length > 64 * 1024`: despite the constant's `MAX_LINE_BYTES` name, it limits UTF-16 code
units, not exact UTF-8 bytes. Request ids have a separate **256-byte UTF-8** bound. The operation
set includes:

- `reload_profile`, `profile_status`, `list_rooms`, `list_messages`;
- `send` and profile-filtered `subscribe`;
- `dkg_list`, `dkg_propose`, `dkg_approve`;
- `frost_list`, `frost_propose`, `frost_approve`, `frost_decline`;
- `publish_pr_review` for the separately allowlisted attestation path.

Subscriber queues are bounded, and slow or dead subscribers are disconnected rather than allowing
unbounded writes. The IPC socket itself is protected by an OS lock and best-effort owner-only
filesystem permissions; the `setPosixFilePermissions` calls run under `runCatching`, so platforms
without those POSIX operations are not forced to fail startup. Symlinked socket paths are refused.

## Durable state and locking

Two distinct exclusivity boundaries exist:

1. the **IPC socket lock**, preventing a second daemon from binding the same endpoint; and
2. each **profile state-directory lock**, preventing two engines from opening the same profile
   state, including two instances in one JVM.

`BridgeProcessLock` combines an intra-JVM canonical-path registry with `FileChannel.tryLock()`.
It refuses symlinked lock files and, for profile state, symlinked parent directories. The kernel
releases the lock on close or process death; lock files are deliberately not deleted, avoiding an
unlink/relock inode race.

`BridgeDurableFiles` writes MLS ratchets, group state, and FROST shares using mode-0600 temporary
files where POSIX permissions are supported (again best-effort, under `runCatching`), `fsync` of
the temporary file, atomic rename, and `fsync` of the containing directory.
Identity rotation has a separate crash-resumable quarantine journal: the journal is durable before
any file moves, each move is synced, and startup resumes an interrupted quarantine before stores
are loaded or migrated.

These files can contain key shares and private protocol state. They are not documentation material
and must remain outside source control and log output.

## Relay and transport policy

Production relay URLs require **`wss://`**. Cleartext `ws://` is allowed only for strict loopback
hosts and only after explicit `GIZA_ALLOW_LOOPBACK_WS=1|true|yes` opt-in (or a test override).
URLs reject userinfo, fragments, control/whitespace characters, invalid ports, and length over
**2,048 characters**. A nonempty caller-supplied list whose entries are all rejected does not
silently fall back to another relay set.

Current bounds are:

| Control | Bound |
|---|---:|
| Relay URLs per room/profile | 16 |
| Relays per publish | 16 |
| Subscription relays | 64 |
| Publish concurrency | 8 |
| WebSocket frame | 2 MiB |
| Incoming / outgoing WebSocket channels | 256 / 256 |

Transport and IPC resource bounds are separate from the ceremony approval bounds: reaching a relay
never authorizes a commit, DKG round, or signature.

## Governance and FROST approval boundaries

`BridgeProfileEngine` consumes `GovernanceGate` from
[`:giza-marmot-core`](./marmot-core.md) (synced into `civilist-kmp` as `:civilist-marmot-core`). Bare commits in governed rooms are dropped. Room-signed
**30373 → 30370** commits and exempt **30371** commits advance through the same verification path as
the app.

Welcome inviters must always be in `allowedUsersHex`. The `allowedGroupsHex` check has two explicit
exceptions: a two-person DM containing this profile and another allowed user, and a room with a
completed DKG already in `frostStore`. A matching unconsumed key-package bundle and absence of an
active-room replay are still required; these are not blanket Welcome exceptions.

`BridgeFrostEngine` mirrors Giza's ceremony controls with important approval distinctions:

- local DKG and FROST proposals start approved by construction;
- an inbound initial group key-state proposal can be auto-vouched when no completed key state
  exists and `isSelfVerifiedGroupKeyState` verifies the event against the derived room;
- other inbound ceremonies wait for explicit **`approveDkg`** before host-key publication or
  **`approveFrostSigning`** before signing nonces;
- fail-closed rejection of unallowlisted coordinators and unauthorized approvals;
- local recomputation of unsigned event ids under the group's derived public key;
- write-once `signerIds` and `aggregatedNonce` to prevent nonce reuse;
- verification of the aggregate 64-byte BIP-340 signature before completion.

IPC calls expose these approvals; they do not bypass them. See
[member-admin-promotion.md](./member-admin-promotion.md) for the authorization model and
[marmot-core.md](./marmot-core.md) for the shared verification code.

## Relationship to the e2e harness

[e2e-harness.md](./e2e-harness.md) is the test and validation guide for this runtime. Its in-memory
and live-relay scenarios instantiate real `BridgeProfileEngine` objects with durable on-disk state,
including restart, convergence, DKG/FROST, and governed-commit cases. The harness is not a second
protocol implementation and does not replace device/operator validation of daemon deployment,
filesystem permissions, IPC ownership, or production relay policy.

## Hermes provisioning from the app

`CivilistRuntime` holds a non-secret `HermesEndpointStore` and a dedicated
`HermesProvisioningClient` for **`agents.civil.ist`**, separate from the DM/outbox relay pool. The
client uses **NIP-98 HTTPS** and supports provider/model catalogues, list, create, start, status,
and credential rotation. Create uses `platform = "giza"` and sends the configured relay,
allowed-user/group, mention, and model settings.

The provisioning client applies a **64 KiB** payload/response ceiling, sequential action timeout
budgets, API-key validation, and secret redaction. API keys and private profile configuration are
never part of this document.

`ExperimentalFeatures.hermesProfiles` is **on in development and off by default in release**.
Packaged JVM builds can explicitly opt in with **`-Dgiza.experimental=true`**. That default does
not mean Hermes provisioning is release-enabled or production-validated; it means the UI/client is
available for development evaluation. The bridge's independent daemon CLI, IPC, and profile
security boundaries still apply when the feature is enabled.
