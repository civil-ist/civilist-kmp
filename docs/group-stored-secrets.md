# Storing a secret with the group

## Current contract addendum (2026-12-18)

The merged protocol differs from the plan in these load-bearing details:

- **Blinding is part of the deal.** `SecretDealer.deal` sums deterministic deals of the secret,
  random `z`, and `-z`; no post-deal refresh follows. Consequently there is no generation-1 refresh
  example in the current flow.
- **Secret id:** `StoredSecretEvents.secretId` is
  `Crypto.taggedHash(UTF8(chatRoomId) ‖ compressedPointHex(X) ‖ rawDealNonce,
  "mantra/stored-secret/id/v1")`. It is not plain SHA-256 over a `giza/` domain string.
- **Statements:** a RECORD is versioned JSON with only `v`, `secret`, and `deal`, where `deal` is
  SHA-256 of the exact opened deal plaintext. Type, label, point, shares, threshold, holders, and
  capsule fields are committed transitively inside that sealed `StoredSecretDeal`. RETIRE omits
  `deal` and has no reason payload.
- **Tags versus sealed fields:** outer constants are `stored_secret`, `secret_request`,
  `secret_share`, `secret_proof`, `secret_host_key`, and `secret_to`. DEAL construction uses
  `stored_secret`, `frost_key`, `secret_host_key`, AdminSeal `slot`, and `secret_share`; type,
  recipients, threshold, and related data live in the sealed deal, not the unbuilt
  `secret_recipients`/`secret_withheld`/`secret_type` tags.
- **Timeouts and refusal:** neither deals nor recoveries currently fail on a one-week deadline.
  Recovery fails once `holders − declines < threshold`, i.e. after `n − t + 1` declines; the
  requester's own share counts as an approval. Transport expiry is not a state-machine timeout.
- **Authorization:** proposing as a stored nsec requires a current share of that dealt key, not
  merely any admin role. DECLINE carries `stored_secret` and a reason, not the planned bad-share
  evidence payload.
- **Memory:** immutable Kotlin `String`/`PrivateKey` values and the three deal share sets are not
  securely overwritten before return. No such guarantee should be inferred; they become eligible
  for garbage collection.
- **Schema:** delivery recipients took v62 and stored secrets arrived in **62→63**; HEAD is v68.
  Current fields include `dealerPublicKey`, `createdAt`, `recordSessionId`, `dealEventId`,
  `dealHash`, and WAL-scrub fields. States are `DEALING`, `AWAITING_RECORD`, `HELD`, `FAILED`, and
  `RETIRED`; there is no `REFRESHING` state.
- **Additional limits:** labels are at most 80 characters, encoded deal ciphertext at most 12,000
  characters, and recovery request/decline reasons at most 280 characters. The plaintext cap remains
  8 KiB.

For generation-CAS WAL cleanup, terminal DEAL replay fences, and verified physical scrubbing, see
[storage-security.md](./storage-security.md).

The proposal UI observes room session/tally flows and filters rows by `keyId`; it does not use the
planned `observeSessionsForKey` or `observeSignerTalliesForKey` methods. Current list/header and
recovery sections do not show the planned kind-0 profile identity, generation number, or “Store a
new version” action. Blinding also makes the generation-1 example inappropriate.

A plan for one member to hand a secret they already have to their group. The secret is
split by a trusted dealer so that no device ever holds it whole again:

1. **An nsec becomes a key the group signs with.** A member stores an existing nostr key
   with the group. From then on, any admin can propose an event signed by that key. It is
   signed once the group's threshold has approved it, by the same FROST signing sessions
   the group already uses for its own key. The stored key has its own page, which lists
   every proposal made in its name.
2. **Anything else becomes a secret the group can recover.** A password, a seed phrase, an
   API token or a note is split the same way. Nobody can read it until a threshold of the
   holders agree to recover it for the member who asks.

Both rest on one ceremony: the dealer splits a scalar with `Frost.trustedDealerKeygen`
(BIP 445), each holder checks the share they received against a public table, and the
group signs a record of what it now holds. They differ only in what the scalar is and what
the group may do with it afterwards.

**Built, Phases 0 to 11** (originally behind `ExperimentalFeatures.storedSecrets`, retired in PR #155 so it is now always on in all builds), but for rotating a stored key
on an admin change (D13) and the device run (Phase 12). *What the plan said, and what it turned
out to be* records where the build chose differently. Written against `1888f0b1` on 2026-12-15.

## Where it stands

| phase | commit | checked |
|---|---|---|
| 0 | `28f632b1`, `be9fb85b` | `StoredSecretPremiseJvmTest` 6/6: BIP 445's dealer is deterministic and independent of `n`, a dealt nsec signs as its npub in both parities with the empty path, a dealt key refreshes, the capsule opens through proved partials from every 3-subset, kinds 30420–30428 free, a 20-holder deal with an 8 KiB secret fits 64 KB |
| 1 | `c0028386` | `StoredSecretTodayJvmTest` 2/2 |
| 2 | `6f0c30f4` | `StoredSecretEventsTest` 7/7, `RetiredKindsTest`, `DisappearingMessagesTest` |
| 3 | `6749e10b` | schema 62; `StoredSecretKeyGuardJvmTest` (twelve ceremony lookups and `completedKey`, each with a newer dealt key beside the ceremony); `ShippedProfileUpgradeJvmTest` at 62; the v59 upgrade test strips v62's additions |
| 4 | `b79604f0` | `StoredSecretDealJvmTest` 6/6: four devices with real host keys, an nsec and another secret dealt and checked, the blinded shares sign as the npub and are not BIP 445's, a swapped share declined and every share wiped, a holder on a build without the flag declines, the dealer's own refusals, a member without a share cannot deal |
| 5 | `1e1778ea` | `StoredSecretRecordJvmTest` 2/2: the dealer proposes the record once, the room's key signs it, every holder holds; a record with another deal's hash is declined |
| 6 | folded into 4 | the blinded deal |
| 7 | `f1298044` | `StoredSecretSignJvmTest` 5/5: a kind 1 signed as the stored npub that quartz verifies and the room's `verifies()` does not; a non-holder hears nothing; the proposer is refused another kind or a secret that is not an nsec; a signer declines a reaction from a peer that did not check |
| 8, 9 | `73f6cace` | `StoredSecretScreensJvmTest` on real devices' databases: a stored key's proposal is on its page, on the room's list marked "Signs as", on the key-scoped list and on no other key's page; the list counts it. M3 audit at every budget. **Not seen on a device or a desktop window** |
| 10 | `e3e0e455` | `StoredSecretRecoveryJvmTest` 5/5: a holder asks, another approves, only the requester opens it and `forget` makes it unopenable; a forged partial opens nothing; enough declines and it never can; an nsec is never opened; a non-holder cannot ask. `StoredSecretSourceJvmTest` 2/2 |
| 11 | `3fc72788` | `StoredSecretRetireJvmTest` 2/2. **Rotation and enrollment on an admin change not built** (D13) |
| 12 | this commit | `compileDebugKotlinAndroid`, the whole `jvmTest` (2531/2531), the M3, brand and wallet audits. **No device run**: Android, desktop and iOS are not checked | Paths
starting `K/` are under `composeApp/src/commonMain/kotlin/mobi/giza/compose/`. Paths starting
`B/` are under bitcoin-kmp, at
`lightning-kmp-app/experimental/lightning-kmp/experimental/bitcoin-kmp/src/commonMain/kotlin/fr/acinq/bitcoin/`.

Read these first:

- [shared-key-ceremony.md](./shared-key-ceremony.md) for what a group key is.
- [frost-share-refresh.md](./frost-share-refresh.md) for share generations, refresh and
  repair. A stored secret is rotated and repaired with the same protocols, unchanged.
- [group-threshold-ecdh.md](./group-threshold-ecdh.md) for the partials and their DLEQ proofs.
  Recovering a non-nsec secret is that arithmetic pointed at a different point.
- [group-nostr-profile-and-posts.md](./group-nostr-profile-and-posts.md) for how a group
  proposes, signs and broadcasts an event in its own name. Signing as a stored nsec is the
  same path with another key.

---

## The headline: a trusted dealer is trusted once

In a ChillDKG ceremony nobody ever knows the group's key. Here, somebody does: the member
who stores it. That is the whole meaning of *trusted dealer*, and the plan cannot change it.
It can narrow it to one moment.

**What the dealer is trusted for, and only for:**

- **To forget.** The dealer had the secret before the deal and has it during the deal.
  Nothing any other device does can prove that the dealer deleted it afterwards. The app can
  refuse to persist it, wipe it from memory once the deal is sent, and tell the dealer
  plainly that the copy they started from is still theirs to destroy. That is all it can do.
- **That a non-nsec secret is what they say it is.** The holders can check that their shares
  are consistent and that the ciphertext was sealed to the key they share. They cannot check
  that the plaintext is the password the label claims, because only the dealer has ever
  seen it.

**What the dealer is not trusted for, because every holder checks it:**

- **That the shares are consistent.** Every holder receives the full table of public shares.
  `KeyMaterial.isValid()` (`B/crypto/frost/Frost.kt:38`, over
  `secp256k1_frost_threshold_info_validate`) confirms that they all lie on one polynomial
  of degree `t − 1` whose constant term is the threshold public key. Each holder also
  checks `sⱼ·G == Pⱼ` for their own share. A dealer who hands out inconsistent shares is
  caught before anything is stored, and named (D6).
- **For an nsec, that the key is the one claimed.** The threshold public key in the table has
  to be the npub's point. If it is not, the deal is refused. Once the table checks out, `t`
  holders can sign as that npub, and no smaller set can learn anything about its key.

So the UI copy says *the person who stores a secret could always keep a copy*. It never says
*nobody can see this secret*.

## The second headline: BIP 445's dealer is deterministic

`Frost.trustedDealerKeygen` takes no randomness. The coefficients of its polynomial are
`tagged_hash("BIP0445/trusted/keygen", sk ‖ i)`
(`secp256k1-zkp/src/modules/frost/keygen_impl.h`), so **the same secret, `n` and `t` always
give the same shares.** That has two consequences:

- **The same nsec stored with two groups puts both groups on one polynomial.** Member 2 of
  group A and member 2 of group B hold the *same* share. Members of A and B with different ids
  are different points on that polynomial, so any `t` of them across both groups reconstruct
  the key. That is a weaker threshold than either group agreed to.
- **Storing it again does not rotate anything.** If an nsec is re-dealt after a holder has
  left, the departed holder's old share is still a point on the polynomial the new deal used.

**The fix is a share refresh immediately after the deal** (D4). The zero-sum refresh in
[frost-share-refresh.md](./frost-share-refresh.md) moves every holder onto a polynomial that
nobody chose alone, with the same constant term. Generation 0, the dealer's polynomial, is
wiped once the new generation has signed. That protocol is built and tested, so the deal
spends one more round instead of new cryptography.

A non-nsec secret does not need the refresh for this reason. Its scalar is a fresh random
key that is dealt once and never reused (see the next section).

---

## The arithmetic

### An nsec

The nsec is the scalar `d`, and its npub is `x(d·G)`. The dealer runs:

```
KeyMaterial(X, [s₀ … sₙ₋₁], [P₀ … Pₙ₋₁], t) = Frost.trustedDealerKeygen(d, n, t)
```

`X = d·G` is a full point. It keeps its parity, which may be odd. Holder `j` gets `sⱼ` and
everyone gets `X` and every `Pⱼ`. Signing is today's FROST session with an **empty
derivation path**. `SharedKeyDerivation.derive(X, emptyList())` reads the x-only key back
out of a fresh `TweakCache` (`K/managers/SharedKeyDerivation.kt:156`), and the cache records
the parity of `X`. So the signature verifies against the npub whichever parity `X` has.
Phase 0 pins this for keys of both parities.

A stored nsec is **never derived from.** It is used as-is because the world already knows
its npub. Tweaking it would produce a key nobody follows. The rule in
[shared-key-derivation.md](./shared-key-derivation.md) still applies, in the other
direction: nothing may ever reconstruct `d` (D10).

### Any other secret: a key the group can only unlock together

Shamir-splitting the secret itself does not work, for two reasons:

- **Length.** FROST shares are scalars below the curve order `n`. A seed phrase, a long token
  or a note does not fit in 32 bytes.
- **Low entropy.** The public share table includes `secret·G`. For a password, anyone who
  sees the table can test guesses against it offline. That would turn the safeguard into
  the leak.

So the dealer splits a **fresh random key `k`** and uses it to seal the secret, as a key
encapsulation:

```
dealer:    k  ← random scalar,  K = k·G
           KeyMaterial(K, [sⱼ], [Pⱼ], t) = Frost.trustedDealerKeygen(k, n, t)
           r  ← random scalar,  R = r·G
           Z  = r·K                                  ( = k·R )
           dataKey    = HKDF-extract(salt = "nip44-v2", IKM = x(Z))    ThresholdEcdh.conversationKey
           ciphertext = NIP-44 v2 (plaintext, dataKey)
           erase k, r, Z, dataKey and the plaintext

recover:   each approving holder i:   Dᵢ = sᵢ·R,   πᵢ = DLEQ(Pᵢ = sᵢ·G, Dᵢ = sᵢ·R)
           the requester:             Z = Σ λᵢ·Dᵢ   over any t verified partials
                                      dataKey → plaintext
```

That is [group-threshold-ecdh.md](./group-threshold-ecdh.md)'s arithmetic. The point being
multiplied is `R` instead of a sender's key, and there is no tweak.
`EcdhPartial.compute`, `Dleq.prove`/`verify` and `ThresholdEcdh.combine` in
`K/cryptography/threshold/` already do every step. The rule that test enforces still holds:
no secret share leaves `ShareGenerations`, and `Lagrange.Coefficient` scales points and
never scalars.

Recovery never moves a share:

- **What a holder sends** is `sᵢ·R`, a Diffie-Hellman value. It reveals nothing about `sᵢ`.
- **What the requester learns** is `Z` for this one `R`. That opens this ciphertext and
  nothing else. The shares stay where they were and can be refreshed afterwards (D9).
- **The alternative,** sending raw shares to the requester, would hand them `k` itself
  forever. It would also need the scalar Lagrange arithmetic that this codebase has kept out
  of the app on purpose.

`k` is fresh, so the deterministic dealer is harmless here: no other deal will ever use the
same polynomial. `K` reveals nothing about the secret, because `k` is uniformly random.

---

## What Giza does today

As the code stands at `1888f0b1`. Phase 1 pins each row.

| question | today |
|---|---|
| Is there a trusted dealer? | `Frost.trustedDealerKeygen` (`B/crypto/frost/Frost.kt:313`), on JNI and native. The app only uses it in tests |
| Can a group hold a key other than its ceremony's? | No. `DkgSession`, `KeyShareGeneration`, `KeyShareMember`, `ShareGenerations`, `FrostSigningSession.dkgSessionId` and `GroupKeyState` are all keyed by a ChillDKG ceremony id. Generation 0's participant ids come from the ceremony's `HOST_KEY` messages (`K/managers/ShareGenerations.kt:193-221`) |
| Can signing use a key that is not the room's? | Partly. `proposeSigning(…, key: DkgSession?)` (`K/managers/FrostSigningManager.kt:279`) accepts one. But `signingPath` (`:2289`) always derives from the room, `GroupSignedEvent.verifies()` requires the author to be the room id, and `FrostSigningRepository` has no key parameter |
| What happens to a proposal for a key this device doesn't hold? | It is dropped silently (`FrostSigningManager.kt:627-643`), not declined. That is right for members who are not holders and must stay right |
| Is there a list of proposals per key? | No. `ProposalListViewModel` reads `observeSessionsForChatRoom`, and `FrostSigningSessionDao.getOpenSessionsForKey` (`:110`) has no UI |
| Is there any Shamir split of bytes? | No. The only primitives are FROST scalars, plus EcdhPartial, Dleq and ThresholdEcdh for points |
| A second key that no signing path can find? | The precedent is `InboxKey` (`K/database/model/InboxKeyCeremony.kt`), kept out of `DkgSession` on purpose |

---

## Decisions

Each comes with a recommendation. Decide them before Phase 2, because several of them
change the wire.

### D1. A stored secret is a dealt FROST key, with its own id

Each stored secret is one `DkgSession` row with a new column, `origin = DEALT` (ceremonies are
`CEREMONY`). Its id is `secretId = sha256("giza/stored-secret/id/v1" ‖ chatRoomId ‖ X ‖ dealNonce)`.
That id is also its `frost_key` tag.

**Why a `DkgSession` row and not a new table?** Signing, refresh, repair, resend, promotion's
enrollment, generations, wipe, the encrypted-column registry and `observeShareHolders` all
take a `DkgSession`. A parallel model would mean writing each of them a second time. The
inbox key was kept apart because it must *never* sign. A stored nsec must sign, but only when
it is named.

**The price** is a guard that every lookup of "the room's key" leaves `DEALT` rows out:
`completedKey`, `getKeyHoldingSessions`, `getOwnSessionsForChatRoom`, `GroupKeyStateManager`,
`canSign`, `GroupEcdhManager.contextFor`, the subgroup and confederation lookups. Phase 3
writes one test per lookup, and it fails if a dealt key is ever returned where the room's key
was asked for.

The guard runs the other way too. The dealer chooses the id, so a deal that names a key this
device already holds, above all the room's own, is ignored before anything is written.
Otherwise the upsert would replace that key's share. And a ChillDKG message that names a dealt
key, a `FAILURE` above all, applies to nothing. `StoredSecretResumeJvmTest` pins both.

*If decided otherwise:* a `StoredSecretKey` table, plus a `ThresholdKey` interface that
`ShareGenerations`, `FrostSigningManager`, `ShareRefreshManager` and `ShareRepairManager` are
rewritten against. That is cleaner to read, but roughly twice the work, and it touches every
protocol this group already depends on.

### D2. Two types, fixed at the deal: `NSEC` and `OPAQUE`

| | `NSEC` | `OPAQUE` |
|---|---|---|
| scalar dealt | the nsec `d` | a fresh `k` |
| public | the npub | `K`, `R`, the ciphertext |
| the group may | sign events as the npub (D8) | recover the plaintext for a member (D9) |
| the group may not | recover `d`, in this plan (see *Out of scope*) | sign anything. A proposal naming an `OPAQUE` key is declined |
| refresh after the deal | yes (D4) | no |

A type never changes. To change one, store the secret again and retire the old one.

### D3. The holders are the room's live share holders, at the room's threshold

The recipients are the admins who hold a live share of the room's key at its current
generation, and `t` is the room's. An admin is someone the group already trusts with its
signature. Giving the dealer a free choice of holders and threshold adds two screens. It
also opens a way to store a secret that a minority can open, without the rest of the group
seeing that it happened.

Two exceptions, both copied from refresh D2 and D3 so that the familiar rules hold:

- **The dealer may withhold an admin who is absent.** A withheld admin is `STALE` for this key
  and is repaired later by `FrostReducedEnrollment`, exactly as after a refresh.
- **The recipients must number at least `t`, and more than half of the live holders.**

**Who may store a secret:** any admin who can propose as the group (`canProposeAsGroup`).
The dealer is one of the recipients, and receives a share like everyone else.

### D4. An nsec is refreshed before it is held

The deterministic dealer is the reason (see *The second headline*). The sequence:

1. Every recipient acknowledges generation 0.
2. The dealer's device proposes a refresh to generation 1. This is `ShareRefreshManager`
   unchanged, keyed by the dealt `DkgSession`, and run as part of the deal: a recipient
   that has acknowledged is not asked again.
3. The dealt key signs its own key-state statement at generation 1 (D7).
4. Generation 0 is wiped (`ShareGenerations.wipeBefore`).

Until step 3 is done, the nsec is shown as *being stored* and nobody can propose with it.

*If decided otherwise:* a randomness argument added to secp256k1-zkp's dealer and carried up
through secp256k1-kmp and bitcoin-kmp, as `frost_refresh` was. That is cleaner on the wire,
but it means a five-repository chain and a divergence from BIP 445's vectors.

### D5. The deal travels in the room, sealed to holders

All of it is Marmot inner events in the room whose key decides. The parts that carry secrets
are encrypted inside, as follows:

- **Each share** is NIP-44 encrypted between the dealer's ChillDKG host key and the
  recipient's host key. This is `ShareRepairManager.seal`'s pattern.
- **The label, the type and, for `OPAQUE`, `R` and the ciphertext** are sealed once to every
  recipient with `AdminSeal` (`K/nostr/groupdm/AdminSeal.kt`).
- **Members who are not holders** see one transcript line: "Thandi stored a secret with the
  admins". They cannot see what was stored.

The public share table and the threshold public key are inside the `AdminSeal` too. For an
nsec, `X` would otherwise tell the room which npub the group now speaks for. Whether to say
so publicly is left to the group, through its posts.

### D6. Holders check the deal, and a bad deal is named

Each recipient checks, in this order. A failure answers `DECLINE` with the reason, and nothing
is stored:

1. `KeyMaterial(X, …, publicShares, t).isValid()`.
2. Its own share: `sⱼ·G == Pⱼ`.
3. `n`, `t` and the recipient list match D3 for this room and generation.
4. **`NSEC` only:** `x(X)` is the claimed npub, and that npub is not this room's id, not
   another stored key in the room, and not a profile on this device. On that last point,
   storing your own identity with a group is a different feature, with a different
   recovery story (see *Out of scope*).
5. **`OPAQUE` only:** the ciphertext is no longer than the cap (D11), and `R` is a valid point.

A share that fails check 2 is evidence against the dealer. The host-key seal proves who sent
it, the same way repair's evidence does. The transcript says "Thandi's secret could not be
stored: the share sent to Sipho didn't match", and the deal fails for everyone.

Passing all the checks writes the share at generation 0, in `PENDING`, and sends `ACK`. The
`ACK` carries a Schnorr signature by the share over the deal id. That is repair's proof of
possession (kind 30349), so no device marks a holder live without it.

### D7. The group decides by signing a record, and the key proves itself by signing too

There are two signatures, and they mean different things:

- **The record** (new kind, see D12) is signed by **the room's key**. Its content is the
  secretId, the type, a hash of the label, `X`, the public share table hash, `n` and `t`, the
  recipients, the dealer and, for `OPAQUE`, `R` and the ciphertext's hash. This is *the group's
  decision to hold this secret*, and it is the one approval anybody is asked for. Every signer
  checks the record against the deal it holds before signing, and declines one that does not
  match, through the refusal chain in `acceptProposal`. The dealer's device proposes the
  record once every recipient has sent `ACK`. Nobody else has to remember to.
- **A restart finishes what a crash cut short.** `StoredSecretManager.resume` runs with the
  other ceremony resumes. It processes a deal on file with no row, sends this holder's own
  `ACK` if it never went out, counts answers on file, has the dealer propose a record it
  missed, and applies a record or retirement whose session completed but whose effect never
  landed. Every step is idempotent.
- **Both are bound to the room that holds the secret.** The same admins sit in more than one
  group, so a record or retirement signed by another room's key is refused before signing and
  ignored if it is signed anyway. The same goes for an ack, a decline or a recovery message
  that arrives in another room. `StoredSecretCrossRoomJvmTest` pins it.
- **The key state** (one per generation) is signed by **the dealt key itself**, for `NSEC`
  only. It is the proof that `t` holders can sign with the new shares, which is
  [frost-share-refresh.md](./frost-share-refresh.md) D6's rule for wiping the previous
  generation. It is a rumor in the room and never published. Only a Giza holder would ever
  treat it as meaningful.

An `OPAQUE` key proves itself differently: the dealer's device opens the ciphertext with `k`
before erasing it, and refuses to send a deal that does not round-trip.

Once the record is signed, every holder moves the share from `PENDING` to `ACTIVE`. The
dealer's device then shows *"The group now holds 'Treasury npub'. Delete the copy you stored
it from. Giza has already forgotten it."*

### D8. Signing as a stored nsec: today's sessions, a named key, a short list of kinds

`proposeSigning` and `proposeSigningBatch` gain a `signAs: SecretId?` argument, which travels
in the existing `frost_key` tag. Three places change:

- **Signing path.** `signingPath` returns `emptyList()` for a `DEALT` key, without asking the
  room. The author is then `derive(X, emptyList()).hex`, which is the npub.
- **`acceptProposal`.** It resolves `frost_key` to a `DEALT` key exactly as it does a ceremony
  key, and still drops silently when this device holds none. It adds three refusals:
  - an `OPAQUE` key: "A stored secret doesn't sign";
  - a key that is not yet held (D7): "This key is still being stored";
  - a kind outside the allowed list.
  Everything that already refuses, `WalletRefusal` first, runs unchanged.
- **`GroupSignedEvent`.** It gains a `signerKeyId` column. `verifies()` checks the author
  against the dealt key's npub when that column is set, and against the room's id otherwise.

The allowed kinds start as `GroupEventProposal.ACCEPTED_KINDS` = {0, 1}: a profile and a
note, both of which the app can show a signer before they sign. Widening the list (3, 10002,
reactions, long-form) is a later decision, made one kind at a time and each with a renderer,
because a signer has to be able to read what they are approving
([group-threshold-ecdh.md](./group-threshold-ecdh.md) D13).

A signed event is broadcast the way a group post is: through
`BroadcastGroupSignedEventRoute` and `EventPublishTransport`, with no `NostrEvent` row. It goes
to the npub's own relay list if it has one (kind 10002, fetched from the finder relays), and
to the defaults otherwise.

### D9. Recovering an `OPAQUE` secret: the partials are the approvals

- **Who may ask.** Any member of the room, holder or not. The requester's device posts
  `RECOVERY_REQUEST`: the secretId, the requester's npub and host key, and a reason in the
  requester's own words.
- **Who is asked.** Every live holder: "Lerato asks to recover 'Office wifi'. Approve / Decline".
  This is the only question in the flow. **Approving** computes `Dᵢ = sᵢ·R` with its DLEQ
  proof, sealed to the requester's host key. **Declining** sends `RECOVERY_DECLINE`.
- **What the requester's device does.** It verifies each proof against `Pᵢ` from the record.
  Once `t` partials have verified it combines them, decrypts, and shows the plaintext on a
  reveal screen (D11). A partial that fails its proof is named, as in threshold ECDH D3.
- **Once `t` holders have declined,** or when a deadline passes, the request fails. The
  deadline is a week, the ceremony floor.
- **What everyone else sees.** The request, the approvals and the outcome go into the
  secret's history on every holder's device: "Recovered by Lerato, 15 Dec, approved by
  Sipho, Thandi". The plaintext and `Z` are never stored and never sent anywhere.

A recovered secret is no longer secret from the requester. The secret's page says so and
offers *Store a new version*. That is a new deal followed by *Retire* on the old one, because
the holders cannot re-encrypt something they cannot read.

Recovery is collusion-proof only up to `t`, as everything here is. Any `t` holders could
combine partials without posting a request. The request exists so that honest holders
leave a record. It cannot stop dishonest ones.

### D10. Nothing reconstructs a stored nsec

No code path combines scalar shares of a dealt key. That covers an export, a "reveal" screen,
a test helper outside `jvmTest` and a debugging convenience. The `ThresholdEcdhJvmTest`
source check (`:198-212`) is extended to the new package. Showing an `NSEC` holder its own
share is forbidden too.

### D11. Size, and the reveal screen

- **Size cap.** The plaintext of an `OPAQUE` secret is at most **8 KiB** of UTF-8 text: a
  password, a phrase, a token or a note. Phase 0 checks that a deal for 20 holders, with an
  8 KiB ciphertext, fits one MLS application message on the relays the app uses. Files, and
  anything larger, are out of scope.
- **The reveal screen.**
  - The secret is masked until it is pressed, and copying it puts it on the clipboard, which
    is cleared after 60 seconds.
  - Screenshots are blocked on Android (`FLAG_SECURE`) and the content is hidden in the iOS
    app switcher.
  - Navigating away drops the plaintext. Seeing it again means a new request.
  - As built: showing it deletes the partials that opened it and closes the request
    (`CLOSED`). A partial that arrives later is deleted on arrival. Hiding it, leaving or a
    killed process leaves nothing on disk that opens it again. The clipboard is cleared in a
    scope of its own, so leaving the screen doesn't cancel the clear.
  - Every one of these is a `m3-string`-clean sentence-case string, and every icon has a
    decided `contentDescription`.

### D12. Kinds: one family, checked free

The candidates are 30420–30428. Phase 0 checks them against the NIP README's table, quartz,
Bennu, Curare and `RetiredKinds`, as the inbox plan's Phase 0 did.

| kind | name | carries | signed by |
|---|---|---|---|
| 30420 | `DEAL` | AdminSeal(type, label, X, public shares, n, t, recipients, withheld, `OPAQUE`: R, ciphertext) and a host-key seal of the share per recipient | the dealer's rumor |
| 30421 | `ACK` | Schnorr signature by the share over the deal id | the recipient's rumor |
| 30422 | `DECLINE` | reason, and for D6.2 the evidence | the recipient's rumor |
| 30423 | `RECORD` | D7's record | **the room's key**, through a FROST session |
| 30424 | `KEY_STATE` | generation, public share table hash, roster | **the dealt key**, `NSEC` only |
| 30425 | `RECOVERY_REQUEST` | secretId, requester npub and host key, reason | the requester's rumor |
| 30426 | `RECOVERY_PARTIAL` | Dᵢ and πᵢ, sealed to the requester's host key | the holder's rumor |
| 30427 | `RECOVERY_DECLINE` | reason | the holder's rumor |
| 30428 | `RETIRE` | secretId, reason | **the room's key**, through a FROST session |

Retention follows `DisappearingMessages.classOf`, which gets one class with a reason for each
kind:

- **`DEAL`, `ACK`, `DECLINE` and the `RECOVERY_*` kinds** take the ceremony floor of 7 days.
- **`RECORD`, `KEY_STATE` and `RETIRE`** are kept as `GroupSignedEvent` rows once signed, the
  way the key state is.

`ProtocolRetention` keeps a deal's payloads until the deal is `HELD` or `FAILED`.

### D13. Admin changes carry every stored secret with them

- **A promotion.** The new admin is repaired into each `DEALT` key of the room, with
  `FrostReducedEnrollment` at `newId = n`, beside the room key's own enrollment
  (`K/managers/PromotionManager.kt`). The record is re-sent to them, because they were not
  in the room's `AdminSeal` when it was dealt.
- **A demotion or removal.** The rotation in [admin-change-rotation.md](./admin-change-rotation.md)
  rotates each `DEALT` key too. For an `NSEC`, the new generation signs its own key state
  (D7). For an `OPAQUE` key, the room key signs a record amendment with the new public
  share table.

What the removed admin already knew stays known, whatever the rotation does:

- **An `NSEC`:** they never had the key, so after the rotation they have nothing.
- **An `OPAQUE` secret:** if they took part in a recovery, they saw nothing beyond their own
  partial. If they *were* a requester, they have the plaintext, and the page's history
  says so.

### D14. Originally behind a flag (retired in PR #155)

Originally built behind `ExperimentalFeatures.storedSecrets`, off in release (where a disabled build
declined a `DEAL` out loud with `"This version of Giza can't hold stored secrets"`). PR #155 retired
`ExperimentalFeatures` and made stored secrets always on in all builds.

Bennu peers do not know the kinds and never reply. A deal that names one waits until its
deadline, then fails with that admin named. The dealer can deal again with that admin
withheld (D3).

---

## Who is asked what

| step | who | asked? |
|---|---|---|
| store a secret | any admin | the Store button and its confirmation |
| check the share and acknowledge it | every recipient | no (D6). A bad deal is declined automatically |
| sign the record | `t` holders | **yes: the group's decision to hold it** (D7) |
| refresh a stored nsec to generation 1, and sign its key state | every recipient, then `t` holders | no (D4). Part of the deal |
| propose an event as the stored nsec | any admin | the Send button |
| sign it | `t` holders | **yes: each event** (D8) |
| broadcast it | any member | the Broadcast button |
| ask to recover a secret | any member | the Recover button |
| send a partial | each holder | **yes: each request** (D9) |
| retire a secret | any admin proposes, `t` holders sign | **yes** |

---

## The screens

All of these follow [CLAUDE.md](../CLAUDE.md):

- spacing from `MaterialTheme.spacing`;
- colour from roles;
- sentence-case strings in `strings.xml`;
- `NavigateBackButton` on every pushed screen;
- `readableContent()`;
- the four states, under `ScreenStateTransition`;
- outcomes reported through `rememberNotifier`.

**The hub.** `ChatRoomDetailScreen` gains a *Stored secrets* row in `"section-governance"`,
after *Shares*. Its supporting text is "2 keys, 1 secret". It is shown only to a holder, with
the flag on, in a Marmot room. `NeedsAttentionBlock` gains *"Sipho asks to recover 'Office
wifi'"* and *"Confirm the group holds 'Treasury npub'"*. Notifications get the same two
through `NotificationClassifier`.

**`GroupSecretsRoute(activeUserPublicKey, chatRoomId)`: the list.**

- One card per secret: label, type chip, and state (*Being stored* / *Held* / *Retired* /
  *Failed*).
- For an `NSEC`, the card adds its npub (monospace), its avatar and name from its kind 0 if
  one is found, and the number of open proposals.
- The FAB is *Store a secret*.
- The empty state's message: "Nothing is stored with this group yet".

**`StoreGroupSecretRoute(activeUserPublicKey, chatRoomId)`: the composer.**

1. *What are you storing?* — a nostr key (nsec) or another secret.
2. The secret, in a masked field. For an nsec, the npub it opens is shown as soon as it parses
   (`CredentialParser`), along with whether a profile is found for it. For another secret, a
   counter against the 8 KiB cap.
3. A label, required. It is the only name the secret will ever have on screen.
4. The holders and the threshold, read-only: "Any 3 of these 5 admins can sign as this key"
   or "…can recover this secret". Absent admins can be withheld (D3).
5. One paragraph of what this does and does not protect against, from *The headline*. Then
   *Store*.

The composer replaces itself with the secret's detail page, as composers replace themselves
with `FrostSigningRoute` today.

**`GroupSecretRoute(activeUserPublicKey, chatRoomId, secretId)`: the detail page.** It is a
pushed screen, with two panes from `Breakpoint.Expanded` up, as the hub has.

*For an `NSEC`*, the page is the stored key's home:

- **Header.** Name and avatar from its kind 0, the npub with a copy button, the label, and
  "Stored by Thandi on 15 Dec · 3 of 5 · generation 1".
- **Actions.** *New post* (`AddGroupPostRoute` with `signAs`), *Edit profile*
  (`EditGroupNostrProfileRoute` with `signAs`) and *Propose event*
  (`ProposeGroupEventRoute` with `signAs`). Each composer already has a precedent for a
  second signer, in `confederationId`.
- **Proposals.** This is the list the request asks for: every `FrostSigningSession` whose
  `dkgSessionId` is this secret. It is `ProposalListScreen`'s cards, filters and *Ask again*,
  fed by a new `observeSessionsForKey(dkgSessionId)` in place of
  `observeSessionsForChatRoom`. A card opens `FrostSigningRoute` as usual.
- **Signed.** Every `GroupSignedEvent` with this `signerKeyId`, each with *Broadcast*.
- **Holders.** The `ShareMembersCard` from `GroupSharesScreen`, for this key.
- **Danger zone.** *Retire this key*, which is a `RETIRE` proposal.

*For an `OPAQUE` secret:*

- **Header.** The label, "Stored by Thandi on 15 Dec · any 3 of 5 can recover it", and its size.
- **Recover.** The primary action. It opens a short form for the reason, then a progress card
  ("2 of 3 holders have answered"), then the reveal screen (D11).
- **History.** Requests, who answered, outcomes, and *Store a new version* once it has been
  recovered.
- **Holders and danger zone,** as for an `NSEC`.

**The room's proposal list.** It keeps showing every session in the room, so a stored key's
proposals appear there too. Each such card carries a line *"Signs as Treasury npub"*, so that
nobody mistakes an event in the stored key's name for one in the group's.

---

## Phases

One commit per phase, in the repository's style (`feat: … (group-stored-secrets, Phase n)`).
Every phase leaves `./gradlew :composeApp:jvmTest` and `:composeApp:m3Audit` green, and
`check`'s brand and wallet audits at budget.

### Phase 0: this document, and seven checks (done)

`StoredSecretPremiseJvmTest` keeps them, 6/6. Check 3 is carried by Phase 4's deal test,
which signs through the real `FrostSigningManager`.

| check | result |
|---|---|
| 1. determinism | **holds, and is wider than the plan said.** The same nsec, `n` and `t` give identical shares, and so does the same nsec at another `n`: the coefficients do not depend on `n`. Shares at ids 0, 1 of one group and 4 of another sign as the nsec. D4 stands |
| 2. parity | holds. Forty nsecs, both parities of `X` met: `X` is the nsec's own point, `derive(X, emptyList())` is the npub, and a 2-of-3 signature verifies under it |
| 3. `ShareGenerations` | moved to Phase 4 |
| 4. refresh | holds. A dealt 3-of-4 refreshes through `FrostRefresh` and signs at generation 1 as the nsec; every share moved, and a generation-0 share mixed with generation 1 is refused by the library before a nonce is made |
| 5. encapsulation | **holds, with a simplification.** Every 3-subset of a 3-of-5 dealt `k` gives `x(r·K)` through `EcdhPartial`, `Dleq` and `ThresholdEcdh.combine` with `NpubTweak.of(K, emptyList())`, which is the identity. A forged partial fails its proof. The data key is `ThresholdEcdh.conversationKey(Z)` and the cipher NIP-44 v2, so the capsule reuses quartz rather than adding an AEAD: `R` is fresh per secret, so the key is too |
| 6. kinds | 30420–30428 are in neither retired range, nor used anywhere in the tree (the explorer's grep found no 3042x) |
| 7. size | a `DEAL` for 20 holders with an 8 KiB secret is a 32 KB rumor, about 44 KB as a 445: under 64 KB. D11's cap stands |

The original text of the checks:


This document and its row in [README.md](./README.md). Then, as scratch jvmTests, before any
code:

1. **Determinism.** `trustedDealerKeygen(d, n, t)` called twice gives identical shares, and
   two groups' shares of one `d` interpolate across groups. This pins *The second headline*. If
   it turns out not to be deterministic, D4 becomes optional, but stays recommended.
2. **Parity and the empty path.** Take forty nsecs that between them cover both parities of
   `X`. For each one, deal 2-of-3, sign with `derive(X, emptyList()).cache`, and check that
   quartz verifies the event under the npub. If this fails, stop: D8 needs another look.
3. **Shares fit `ShareGenerations`.** A `DkgSession` row built from a dealt `KeyMaterial`, with
   ids `0…n−1` and the evaluation point at `id + 1`, signs through the real
   `FrostSigningManager` harness (`SigningProposalHarness`).
4. **Refresh on a dealt key.** `FrostRefresh.params` and the rounds run over the dealt key's
   host keys and public shares. The result signs, the generation-0 shares mixed with the
   generation-1 shares sign nothing, and a removed holder's generation-0 share is useless
   once generation 0 is wiped.
5. **The encapsulation.** With `k` dealt 3-of-5, check that every 3-subset of
   `EcdhPartial`/`Dleq`/`ThresholdEcdh.combine` over `R` gives `x(r·K)`, and that the
   ciphertext opens. Check that a forged `Dᵢ` fails `Dleq.verify`. Check that
   `ThresholdEcdh.combine` accepts a zero tweak, or record what it needs instead.
6. **Kinds.** 30420–30428 are free. Record the result.
7. **Size.** A `DEAL` for 20 recipients, with an 8 KiB ciphertext, fits an MLS application
   message on the default relays. If it does not, lower D11's cap or move the ciphertext out of
   the per-recipient part.

### Phase 1: pin today

`StoredSecretTodayJvmTest`, written to pass now and to be flipped on purpose later:

- a proposal whose `frost_key` names no key this device holds is dropped silently (this must
  stay true);
- every room-key lookup returns the ceremony key (Phase 3 adds a `DEALT` row and asserts the
  same answers);
- `GroupSignedEvent.verifies()` is false for an event authored by a key that is not the room's
  (Phase 7 makes it true when `signerKeyId` names that key).

### Phase 2: the wire

- `K/nostr/storedsecret/StoredSecretEvents.kt`: the kinds, the tags (`stored_secret`,
  `frost_key`, `frost_generation`, `secret_recipients`, `secret_withheld`, `secret_type`),
  builders and parsers, and the `DEAL`, `ACK`, `RECOVERY_*` payload codecs, with round-trip
  tests.
- The kinds are added to `DisappearingMessages.classOf` with their reasons, to `ChatMessage`'s
  protocol-kind set and its transcript lines, to `RetiredKindsTest`'s live sets, and to the
  inbound dispatch in `NostrDao`, gated behind the flag except for declines.

### Phase 3: storage, schema 61 → 62

- **`DkgSession.origin`** (`CEREMONY` | `DEALT`, default `CEREMONY`), added by an AutoMigration.
- **`StoredSecret`**, keyed by `secretId` = the `DkgSession` id. Its columns are `chatRoomId`,
  `type`, `label`, `npub?`, `capsuleR?`, `ciphertext?`, `dealtBy`, `dealtAt`, `state`
  (`DEALING`, `REFRESHING`, `HELD`, `RETIRED`, `FAILED`), `recordEventId?` and
  `failureReason?`.
- **Generation 0's roster** for a dealt key is written to `DkgParticipantMessage` as
  synthesised `HOST_KEY` rows, so `ShareGenerations` derives the ids the same way it does for
  a ceremony.
- **`StoredSecretRecovery`**: request id, secretId, requester, reason, state and the
  timestamps. Partials live here only until they are combined.
- **Encrypted columns.** `DkgSession.secretShare` of a dealt key is already in the registry.
  `StoredSecret.label` and `ciphertext` are added to `TEXT_TABLE_SPECS`, with codec functions
  in `EncryptedDaos`. No column ever holds a plaintext, a `Z` or a data key.
- **The D1 guard.** One test per room-key lookup, each with a `DEALT` row present.
  `ShippedProfileUpgradeJvmTest` is moved to 62.

### Phase 4: dealing and checking (D3, D5, D6)

`K/managers/StoredSecretManager.kt`, with these functions:

- `deal(database, room, type, label, secret, withheld)` on the dealer's device. It generates
  `KeyMaterial`, builds the seals, persists the dealer's own share and the `StoredSecret` row,
  and broadcasts `DEAL`. The plaintext and `k` exist only in the call's frame, and they are
  overwritten before it returns. For `OPAQUE` it runs the round-trip check (D7) first.
- `accept(...)` on each recipient. It runs D6's checks, stores the share as `PENDING`, and
  sends `ACK` or `DECLINE`.
- `fail(...)`. A `DECLINE` from any recipient, or the deadline passing, fails the deal on every
  device and wipes its `PENDING` shares.
- Resume on activation, like `CeremonyFollowThrough`. A deal that was interrupted continues
  from the stored messages.

`StoredSecretDealJvmTest` covers three devices dealing an `NSEC` and an `OPAQUE` secret.
It also covers a dealer who corrupts one share and is named, a recipient on a build with the
flag off who declines out loud, and a withheld admin.

### Phase 5: the record (D7)

- When the last `ACK` arrives, the dealer's device proposes `RECORD` through
  `FrostSigningManager` with the room's key.
- A record-specific refusal goes into the `acceptProposal` chain
  (`StoredSecretRefusal.of(events)`). It checks every field against the deal this device
  holds, and declines anything that does not match.
- On signature, `PENDING` becomes `ACTIVE` for `OPAQUE`, and `REFRESHING` for `NSEC`.

The tests cover a record that names a different public share table, which is declined, and a
second record for the same deal, which hands back the first.

### Phase 6: refreshing a stored nsec (D4)

**Folded into Phase 4.** The dealer blinds the deal itself (see *What the plan said*), so there
is no refresh after it and nothing below was built. Kept as written for the record.


- `ShareRefreshManager` is run over the dealt key. Its `paramsFor` already reads host keys and
  public shares through `ShareGenerations`, so the change is confined to who proposes and
  when.
- `KEY_STATE` is signed by the dealt key at generation 1. Then `wipeBefore(1)` runs, and the
  state becomes `HELD`.

The tests cover the generation-1 key state verifying under the npub. They also cover
generation-0 shares mixed with generation-1 shares failing to sign, and a generation-0 session
left open failing with the existing "rotated before the session finished" message.

### Phase 7: signing as a stored nsec (D8)

- `signAs` is added to `FrostSigningRepository`, `DatabaseFrostSigningRepository` and the three
  composer view models.
- `signingPath` returns `emptyList()` for `DEALT`.
- `acceptProposal` gets D8's three refusals.
- `GroupSignedEvent.signerKeyId` is added, along with `verifies()`, `GroupPost.of` and
  `GroupNostrProfile.of` for that key.
- Broadcasting goes to the npub's 10002, with the defaults as fallback.
- **The tests:**
  - 2-of-3 holders sign a kind 1 as the npub, and quartz verifies it;
  - an `OPAQUE` key named as signer is declined;
  - a kind outside the list is declined;
  - a member who is not a holder drops it silently;
  - `WalletRefusal` still fires on a retired kind proposed as the stored key.

### Phase 8: the list, the composer and the hub row

`GroupSecretsRoute`, `StoreGroupSecretRoute`, the hub row and the needs-attention lines, all
behind the flag. Strings go in the catalogue. `ChatRoomDetailResponsiveLayoutJvmTest` is
extended with the new row.

### Phase 9: the nsec's page and its proposals

- `GroupSecretRoute` for `NSEC`: header, actions, proposals and signed events.
- `FrostSigningSessionDao.observeSessionsForKey` and `observeSignerTalliesForKey`.
- `ProposalListViewModel` takes a scope, either the room or a key, so that the cards and
  filters are one implementation.
- The "Signs as" line on the room's proposal cards.
- A JVM UI test checks that a proposal made from the stored key's page appears on that page
  and on the room's list, and on no other key's page.

### Phase 10: recovery (D9, D11)

- `RECOVERY_REQUEST`, approval through `EcdhPartial` and `Dleq` with a context of
  `secretId ‖ requestId ‖ generation`, combining, the reveal screen and the history.
- **The tests:**
  - 3-of-5 holders recover for a member who is not a holder;
  - a forged partial is named;
  - 3 declines fail the request;
  - the plaintext and `Z` appear in no table, which uses `SecretLoggingCanaryJvmTest`'s
    approach.

### Phase 11: admin changes and retiring (D13)

- Promotion enrolls the new admin into each `DEALT` key and re-sends the record.
- Removal rotates each `DEALT` key.
- `RETIRE` wipes every share of the key on every device, through `wipeBefore` and
  `scrubFreedPages`. The `StoredSecret` row is kept as a tombstone, so the page still says
  what was held and when it was retired.
- The tests cover a promoted admin who signs as the nsec and recovers a secret, and a removed
  admin's share that signs nothing after rotation.

### Phase 12: the record, and devices

- This document's *What the plan said* table.
- The README row is updated.
- A device run on Android, desktop and iOS, with three people and one group: store an nsec,
  post as it, edit its profile, store a password, recover it on a fourth member's phone,
  remove an admin, and repeat.

---

## What the plan said, and what it turned out to be

| what the plan said | what it turned out to be |
|---|---|
| D4: a share refresh right after an nsec is dealt, and the stored key signing its own key state (kind 30424) | **the dealer blinds the deal instead** (`SecretDealer.deal`). It deals the secret, a random `z` and `−z` with BIP 445's dealer and adds the three: the constant terms cancel to the secret, the other coefficients are hashes of a `z` nobody else ever holds. Same effect as the refresh, with no extra round, no key state for a key that is not the room's, and nothing new in the refresh manager. 30424 is left free. `StoredSecretDealJvmTest` checks that the shares are not BIP 445's bare ones and still sign as the npub |
| D3: the dealer may withhold an absent admin | not built: every live holder of the room's key is a recipient, and any one of them can fail the deal. A deal that waits on an absent admin is dealt again later |
| D6: a holder checks the public table with `KeyMaterial.isValid()` | `Secp256k1.frostThresholdInfoValidate` directly, since `KeyMaterial` insists on every secret share beside the table and a holder has one |
| D6: a deal that fails a check stores nothing | a holder that could read the deal keeps a `FAILED` row with the reason, so its page says why. It never keeps the share |
| D5: the share is sealed to the host key | as planned, and the plaintext is `share:secretId`, so a share sealed for one deal opens as nothing in another |
| Phase 3: `label` and `ciphertext` encrypted at rest | not encrypted: the ciphertext only opens under a point `t` holders compute together, and the label is no more secret than the room's own transcript, which is not encrypted at rest either. The share is, on the `DkgSession`, as every share is |
| D7: every signer checks the record against the deal, and that every holder has acknowledged | the deal and its hash, yes; the acknowledgements, no. The dealer proposes only once it has every one, but the others' acknowledgements can reach a signer after the proposal does, and a decline on arrival is final. A signer declines a record for a deal it never checked, one whose hash differs, one that failed or one already retired (`StoredSecretRefusal`), on arrival and again on approval |
| Phase 7: `verifies()` checks a stored key's row against its npub | a second method, `verifiesAsStoredKey(npub)`. `verifies()` keeps meaning "the room signed this", which `GroupPost.of` and `GroupNostrProfile.of` rely on, so a stored key's post can never be read as the group's. A stored key's signed event is also never applied to the transcript: the signing session's own "signed" line is all the room sees |
| D8: `signAs` on `proposeSigning` and `proposeSigningBatch` | on `FrostSigningRepository.proposeSigning`, which every composer uses. The manager already took a `key`; it now refuses to fall back to the room's key when a stored key is named, and runs the signers' refusals on the proposer's device before anybody is asked |
| D9: any member of the room may ask to open a secret | **only a holder.** A member who is not one never learns what was stored (D5), so has nothing to name in a request. The requester's own share counts as one of the `t`, answered on its own device and never sent |
| D9: partials live in a table until they are combined | they live where they arrived, as sealed inner events only the requester's host key opens. `StoredSecretRecoveryManager.open` recomputes the plaintext from them on demand and stores nothing; `forget` deletes them and scrubs the log, which is what the reveal screen calls on the way out |
| Phase 10, the DLEQ context: `secretId ‖ requestId ‖ generation` | `Dleq.context("stored-secret:" + requestId, generation, id)`: the request id is fresh per request, so it already names the secret, and the holder's id is bound as every partial's is |
| D10: `ThresholdEcdhJvmTest`'s source check extended to the new package | its own test, `StoredSecretSourceJvmTest`, since the dealer has to read the list of shares it hands out: no stored-secret source computes a Lagrange coefficient or does scalar arithmetic over ids, and nothing but the dealer reads a list of shares |
| D8: a stored key's event goes to its npub's own relay list (10002) | the broadcast screen every group-signed event already uses, where the member picks the relays. It looks the event up by id within the room and needs nothing new |
| *The screens*: *Edit profile* on a stored key's page, through `EditGroupNostrProfileRoute` | not built. *New post* (`AddGroupPostRoute`) and *Propose event* (`ProposeGroupEventRoute`, which takes a kind 0 as well as a kind 1) both take `signAs`; a profile for the stored key is a pasted kind 0 until the profile form learns to read a stored key's current profile |
| *The screens*: the hub row reads "2 keys, 1 secret", and needs-attention and notifications carry recovery requests | the row has no count: the room's detail state does not carry stored secrets, and the list is one tap away. Recovery requests are a transcript line in `NotificationClassifier.NEEDS_YOU`, so they notify; the needs-attention block is not extended |
| *The screens*: the detail page has two panes from `Breakpoint.Expanded` up | one column under `readableContent()`, as `GroupSharesScreen` is |
| D11: screenshots blocked on Android and the content hidden in the iOS app switcher | not built: the app has no secure-window hook anywhere yet, the nsec screen included. The plaintext is masked until asked for, held only in the view model, dropped on *Hide* and forgotten (partials deleted, log scrubbed) when the screen goes; the clipboard is cleared after a minute if it still holds it |
| Phase 9: `ProposalListViewModel` takes a scope, the room or a key | the same view model with an optional `keyId` filter, and `ProposalListRoute.keyId`; every row signed by a stored key carries "Signs as …" in the room's list |
| D13: a promotion enrolls the new admin into every stored key, and a removal rotates every stored key | **not built.** `ShareRefreshManager` and the repair beside it are bound to the room's own key throughout: `isKeysRoom`, the rotation holds, and the generation's key state (30326) the room signs before old shares are wiped. A stored key has none of those, and generalising them is a plan of its own. What is built: the secret's page compares its holders with the room key's live holders and says who is no longer an admin but still holds a share, and who is an admin without one, with the advice to retire it and store it again. Until rotation is built, **a removed admin keeps a share of every secret stored before the removal**, which with `t − 1` others still signs or opens it |
| Phase 11: retiring | as planned: any holder proposes `RETIRE`, the room's key signs it, signers decline one for a secret they do not hold as held, and on the signature every holder wipes its share (`wipeShare`, then `scrubFreedPages`) and keeps the row as `RETIRED` |
| Phase 3: `ProtocolRetention` keeps a deal's payloads | it reads NIP-17 payloads only, and a deal travels as Marmot inner events, which it never sweeps. Nothing to add |

## Risks

- **Admin changes do not carry stored secrets yet** (D13, as built). A removed admin keeps their
  share of every stored secret until it is retired; the secret's page says so.

- **The dealer keeps a copy.** This is inherent, and named in the UI (*The headline*).
- **D1's guard misses a lookup,** and a stored key is used as the room's key. Phase 3's test
  per lookup is the defence. A new lookup added later is the risk, so the guard should be a
  DAO query that takes `origin`, so that a new caller cannot forget it.
- **Unreviewed key handling.** The dealer and refresh modules are marked experimental upstream.
  This is the same gate as [frost-share-refresh.md](./frost-share-refresh.md) D4, which is the
  reason for the flag.
- **Message size.** A large group with a large secret may exceed an MLS message (Phase 0.7).
- **Holders going quiet.** A stored secret with fewer than `t` reachable holders is lost for
  good. The detail page shows how many holders are live, and the share-refresh screens'
  "stale" standing applies unchanged.

## Out of scope

- **Recovering a stored nsec.** That means handing the key back whole, perhaps to the dealer
  after losing a device. It needs scalar shares sent to one person, which this plan forbids
  (D10). It is worth its own plan if wanted.
- **Reading the stored npub's DMs.** Threshold ECDH works on a dealt key just as it does on the
  room's key, so the group could read and answer NIP-17 messages to the stored npub. That is
  [group-threshold-ecdh.md](./group-threshold-ecdh.md) with another key, and a natural
  follow-up.
- **Storing your own identity's nsec** for social recovery of a profile. It overlaps
  [multiple-profiles.md](./multiple-profiles.md) and [recovery-code-v3.md](./recovery-code-v3.md),
  and D6.4 refuses it here.
- **Changing `t` or the holder set by hand.** That is a reshare, as in refresh.
- **Files, and secrets over 8 KiB.**
- **Bennu peers as holders.**

## Order and size

| phases | size | depends on |
|---|---|---|
| 0, 1 | small | — |
| 2, 3 | medium: wire and a schema bump | 0 |
| 4, 5 | large: the deal and the record | 2, 3 |
| 6 | medium: refresh pointed at a new key | 5 |
| 7 | medium: signing with a named key | 6 |
| 8, 9 | large: three screens and a scoped proposal list | 5 (8), 7 (9) |
| 10 | large: recovery and the reveal screen | 5 |
| 11 | medium | 6, 10 |
| 12 | devices | all |

Phases 7–9 (the nsec) and Phase 10 (recovery) are independent once Phase 5 lands, and can be
built side by side.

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
