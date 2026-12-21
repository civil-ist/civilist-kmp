# Group NIP-46 bunker and remote signers

This note covers two related but distinct uses of remote signing at `27fb609e`, recorded on
2026-12-18:

1. a keyed Giza group acting as a NIP-46 **server** for an external Nostr application; and
2. a person signing into Giza with a NIP-46 or Android NIP-55 **remote signer**, rather than
   putting their personal nostr secret key on the device.

The two directions use separate identities and transports. A group bunker does not put the group's
threshold key into an external app, and a remote-signer login does not give Giza the person's raw
nostr private key.

## Group bunker

### Keys and RPC transport

`GroupBunkerManager` creates a fresh local transport keypair for each running group bunker. That
key handles **NIP-44 RPC wrapping for kind:24133**. It is not the group's FROST key and is not the
operator's personal identity key.

The NIP-46 `user-pubkey` advertised to the external app is the group's x-only signing key derived
at **`m/9420/0/0`**, which is also the keyed room id. Incoming `sign_event` requests become real
FROST signing sessions in that room. The external app receives a signature only after the group's
**explicit `t-of-n` admin approval** inside Giza; there is no coordinator auto-approval.

`CivilistRuntime` gives group bunkers and remote-signer sign-in their own clients, separate from the
DM/outbox relay pool. Starting a bunker requires an active signing identity and
`FrostSigningRepository.canSign(chatRoomId)`.

### Pairing and revocation

A new bunker URI contains a fresh 16-byte random pairing secret in hex. Pairing behavior is
fail-closed:

- a new client must present the current secret, checked in constant time;
- at most **eight clients** can be paired to one group bunker;
- after a successful new pairing, the secret rotates immediately and the visible bunker URI is
  rebuilt, so the old URI cannot pair another client;
- an already-paired client can reconnect with `ack` after the secret has rotated for new pairings;
- each `sign_event` request and its signed response is correlated with the client and its
  authorization generation; ordinary RPC responses do not all share that correlation rule.

Authorization is checked before a ceremony opens and again after quorum completion before any
signed response is released. Revocation, stopping the bunker, or changing authorization generation
aborts response release. `CivilistRuntime` stops all active group bunkers when the signing identity
switches or signs out, preventing a previous identity's listeners surviving under another account.

### Signing-only, fail-closed policy

`GroupBunkerAuthorizer` permits the ordinary connection methods and `sign_event`; it refuses all
NIP-04/NIP-44 encrypt/decrypt operations. `FrostGroupNostrSigner` is likewise signing-only: ECDH,
key derivation, PSBT signing, and zap-decryption paths fail closed.

`GroupBunkerPolicy` validates every proposed event before a FROST proposal is opened. It refuses:

- the internal protocol range **30300..30399**;
- governance, key-state, subgroup, DKG, FROST, stored-secret, confederation, Group DM, inbox, MLS,
  chat, gift-wrap, NIP-46, and PR-attestation kinds, including explicit MLS kinds **443, 444, 445**
  and PR attestation kinds **31980, 31981**;
- retired wallet and group-Lightning kinds;
- kinds outside **0..65535**, invalid timestamps, and events refused by group-statement policy.

Event bounds are **64 KiB content**, **256 tags**, **32 elements per tag**, **1,024 bytes per tag
element**, and **16 KiB total tag-element bytes**. A supplied `created_at` must be positive and no
more than **five minutes in the future** or **one hour in the past**. Passing this policy never
implies approval: it only permits the request to reach the admins' FROST proposal queue.

### Queue, freshness, and ceremony bounds

| Control | Current bound |
|---|---:|
| Bunker relay URLs | 5 |
| Incoming request queue (`MAX_QUEUE`) | 64 |
| Concurrent request handlers (`MAX_CONCURRENT_HANDLES`) | 16 |
| Maximum request age (`MAX_REQUEST_AGE_SECONDS`) | 60 seconds |
| Accepted `sign_event` requests per paired client | 10 per 60-second sliding window |
| In-flight external FROST ceremonies, total | 4 |
| In-flight external FROST ceremonies per client | 2 |
| External signing observation timeout | 5 minutes |
| Pending responses in `GroupBunkerResponseGate` | 64 |
| Unpaired requests per author / total | 10 / 100 per 60 seconds |
| Tracked unpaired authors / remembered unpaired event ids | 512 / 1,024 |

The five-minute timeout bounds the running process's `withTimeout` observation of a signing
session reaching `COMPLETE` or `FAILED`; it is not a durable cold-start expiry for stored FROST
sessions. The response gate admits only the exact correlated encrypted **`sign_event` response**
and uses one-time release state, so a late response after revocation or stop cannot be published as
though it were still authorized. The websocket layer also places a bounded application queue in
front of Ktor's bounded frame queue and rejects a full outgoing queue rather than growing without
limit.

### Relay validation and UI lifecycle

Bunker relays must normalize to secure **`wss://`** URLs. Outside the explicit local-test opt-in,
validation rejects embedded userinfo and hostnames or literals classified as local/private,
including localhost, `.local`, single-label hosts, obfuscated numeric hosts, and cloud-metadata
destinations. At least one valid relay and at most five are required.

Group-bunker and NIP-34 WebSocket connects add platform-specific destination guards. On JVM and
Android, connect-time validation resolves all addresses with `InetAddress`, fails closed on
resolution failure, an empty answer, or any local/private/non-public address, and supplies only the
validated addresses to CIO's `dnsResolver`, so the socket uses that same resolution result. The
original hostname remains the WebSocket URL host for TLS SNI and certificate hostname verification.
Empty or single-`DIRECT` system proxy selections are accepted; non-`DIRECT` or multi-entry selections
are rejected so they cannot bypass the pinned resolver. Darwin has no equivalent DNS-pinned TLS hook,
so only hosts in the non-pinned relay allowlist are accepted; Darwin does not receive connect-time
resolved-address validation or equivalent DNS-rebinding protection.

The group detail screen exposes **Start**, **Copy URI**, **Scan QR to connect**, **Paste connect link**, and **Stop** controls whenever the bunker manager exists and the identity can sign; there is no separate experimental-feature flag gate. Starting is idempotent for an already-running room. Copying uses the clipboard-expiry helper, and the displayed URI contains the current pairing secret, so it must be treated as sensitive even though logs redact it.

### Client-initiated pairing (`nostrconnect://`)

`GroupBunkerManager.connectNostrConnect` also supports client-initiated NIP-46 pairing on Android, iOS, and Desktop:

- **Entry points:** camera QR scanning (`QrCodeScanner` using `zxing-android-embedded` on Android and `AVFoundation` on iOS), clipboard/text pasting (`PasteNostrConnectDialog`), and OS `nostrconnect://` deep links (`NostrConnectDeepLinks` via `MainActivity` `ACTION_VIEW` on Android and `Info.plist` `CFBundleURLTypes` + `.onOpenURL` on iOS).
- **Fail-closed parsing (`GroupBunkerNostrConnectUri`):** enforces total URI and secret bounds, verifies `clientPubKey` is a valid secp256k1 x-only key, validates every relay with `validateBunkerRelays`, sanitizes `name` and `url` via `BunkerSanitizer`, discards `image` (no network fetch), and falls back to `"ack"` when `secret` is omitted or blank (matching Amber's `BunkerSingleEventViewModel`).
- **Explicit approval & group selection:** deep links route to `NostrConnectApprovalDialog`, which displays sanitized app details, flags unsupported encryption/protocol `perms`, and requires picking a keyed group (or uses the current room when launched from `GroupBunkerCard`). Nothing auto-approves signatures: every `sign_event` still requires `t-of-n` admin quorum approval in Giza.
- **Relay union & publish rollback:** connecting to an already-running bunker merges client relays into the active listener up to `MAX_BUNKER_RELAYS` (5) without rotating `transportPublicKey`, waits for `onListening` before sending the NIP-44 `kind:24133` confirmation response (`publishAndConfirm`), and revokes the pairing (stopping freshly started empty bunkers) if relay confirmation fails. Paired apps are listed individually in `GroupBunkerCard` with per-client **Revoke** (`GroupBunkerManager.revokeClient`).

## Signing into Giza with a remote signer

### NIP-46 pairing and transport isolation

`RemoteSignerPool` owns a dedicated NIP-46 `NostrClient` and supports both:

- pasting a **`bunker://` URI**, followed by `connect` and `get_public_key`; and
- client-initiated **`nostrconnect://` QR pairing**, with the same public-key resolution step.

Pairing creates a fresh local client key and a fresh **32-byte device host-key seed**. Only secure
relay URLs accepted by `RelayUrlSecurity` are used. Activation opens the remote subscription and
deactivation or identity switching closes it; the remote client remains separate from Giza's
DM/outbox sockets.

`Identity.signer` unifies local and remote signing for the notary and other write paths. A read-only
npub identity still has no signer, while a remote-signer identity can sign without
`nostrPrivateKey` being present locally.

### Persisted host-key seed

The device host-key seed is different from the remote personal signing key. It is used for local
ChillDKG, NIP-4E inbox DKG, and confederation role host-key derivation, operations for which a
remote signer protocol cannot supply raw key bytes.

`RemoteSignerStore` serializes the seed with the remote-signer configuration into encrypted
**`remote-signers.dat`**, beside `nostr-credentials.dat`, using the same keystore key and verified
atomic move. A local mnemonic/nsec identity instead **defaults** to deriving this seed from its raw
nostr private key. When a remote identity becomes local, `preserveRemoteHostSeed` first preserves
the existing seed in encrypted `host-key-seeds.dat`, and `hostKeySeedOverride` then takes
precedence over that default. `HostKeySeedStore` reloads the override at startup, while
`KeyRecoveryScreen` exposes the group host-key backup for remote and override-backed identities.
Backup and restoration therefore preserve host identity rather than deriving a replacement from
the new local key. A per-ceremony or per-role host secret derived from the seed is not itself
stored. See [confederation-upstream.md](./confederation-upstream.md) for that boundary.

The remote-signer file is an identity-store concern; it is not part of the Group DM GZE3 column
migration described in [storage-security.md](./storage-security.md).

### Android NIP-55

On Android, `Nip55AndroidBridge` connects Giza to Quartz's NIP-55 `ExternalSignerLogin` and
`NostrSignerExternal`. Background signing runs through `ContentResolver`; foreground interactive
approval uses the currently bound activity and rebinds across activity recreation without retaining
an old activity reference. The current signing-request timeout is **30 seconds**. NIP-55 remains an
Android-specific path, not an iOS or desktop implementation.

## Security boundaries to preserve

- Never log a bunker URI's pairing secret, a remote client private key, or a host-key seed.
- Never auto-approve an external group signing request; policy validation is only an admission
  check before explicit quorum approval.
- Never expose group ECDH through the bunker to bypass the threshold Group DM design.
- Never release a signed response after its client or authorization generation was revoked.
- Never treat a persisted remote host-key seed as the remote signer's personal private key or as a
  derived per-role host secret.
- Never enable insecure/local bunker relays outside the explicit test-only opt-in.
