# Keeping a register of assets on a profile

A plan for one person to keep a register of what they own on their own profile, on their own
device:

1. **An asset is a thing, what was paid for it, and what it is worth now.** A name and
   description; the manufacturer, model and serial number where it has them; custom fields
   for anything else (a title deed reference, a registration); how many there are; the
   purchase price and date; and an estimated value. The field set is Homebox's (see *What it
   is modelled on*).
2. **The person signs each asset with their nostr key, and the signature never leaves the
   device.** The signed event is a dated statement, in the person's own key, of what they
   claim to own and what they think it is worth. It is kept beside the asset and is never
   given to a relay, a group, a gift wrap or an agent.
3. **Assets are filed in categories, and tagged with labels.** Categories form a tree. A
   sub-category can be moved under another category, and an asset can be moved to another
   category, without signing again. Labels cut across the tree. Every category shows how many
   assets are in it.

**Built, Phases 0 to 8, on `CivilistProductDatabase` (v1) without a feature flag**, pending the device run (Phase 9). Originally drafted against `e1c1edc1` on 2026-12-21 at `CivilistDatabase` schema 65/66/69, then rebased onto `civilist` in `CivilistProductDatabase` (v1, `civilist-product.db`, `civilist-product-dek.enc`) with `ExperimentalFeatures.assets` removed so civil.ist product tables never collide with upstream protocol schema bumps.
The owner's decisions D5, D7 and D11 were built as this plan recommends them: a remote signer
allowed with its line of disclosure, ISO 4217 with the metals and no bitcoin denomination, and no
timestamping. *What the plan said, and what it turned out to be* records where the build chose
differently.

## Where it stands

| phase | commit | checked |
|---|---|---|
| 0 | `230ce2ae` | `AssetPremiseJvmTest` 4/4: kind 30450 free and spelled in no code, a protected 30450 signs and verifies, a remote signer returns the id computed before the request, a fixed field order gives the same bytes every time |
| 1 | `755326dc` (rebased) | `CivilistProductDatabase` v1 (`civilist-product.db`, `civilist-product-dek.enc`); `AssetDaoJvmTest`, `CivilistProductDatabaseJvmTest` |
| 2 | `52f21be0` | `MoneyTest` 5/5, `AssetDraftTest` 6/6, `CategoryTreeTest` 7/7, `DatabaseAssetRepositoryJvmTest` 5/5 |
| 3 | `9ae7390b` | `AssetContentTest` 5/5, `AssetAttestorJvmTest` 8/8, `AssetAttestationStaysHomeJvmTest` 5/5; `asset-audit.sh` in `check`; the whole `jvmTest` 2757/2757 |
| 4 | `d7419812` | `AssetScreensJvmTest` 5/5; `AssetAttestorJvmTest` 9/9 with the same-second fix |
| 5 | `cc206bef` | `CategoryScreensJvmTest` 4/4 |
| 6 | `6653898b` | `LabelScreensJvmTest` 3/3 |
| 7 | `0cec0289` | `AssetPaneJvmTest` 2/2 at 1200 and 400 wide, `ForgetRegisterJvmTest` 1/1; adaptive count 16 to 18 |
| 8 | `2d080532` | `AttestationVerifierJvmTest` 3/3 |
| 9 | not done | **No device run**: Android, desktop and iOS are not checked. Every screen is checked through its view model on a real database; only the pane is checked in a composition |

Every phase: `compileDebugKotlinAndroid`, the M3 audit at every budget, and the asset, wallet and
brand audits at 0. After Phase 8 the whole `jvmTest` is 2776/2776, 70 of them the register's.

Paths starting `K/` are under `composeApp/src/commonMain/kotlin/ist/civil/compose/`. Since civil.ist
builds on the Giza library ([civilist-fork.md, Phase 10](./civilist-fork.md#phase-10--civilist-on-the-giza-library)),
the register is civil.ist's own code and the send paths are the library's, in
`giza-kmp/giza-core/src/commonMain/kotlin/mobi/giza/compose/`; line numbers below are from before.

Read these first:

- [multiple-profiles.md](./multiple-profiles.md) for why there is one database for every
  profile on the device, which is why every row here carries its owner.
- [npub-sign-in.md](./npub-sign-in.md) for the identity that cannot sign, which decides who
  sees this feature at all.
- [group-nostr-profile-and-posts.md](./group-nostr-profile-and-posts.md) for the one path that
  takes an event to a relay, and why a broadcast never writes a `NostrEvent` row.
- [material-design-conformance.md](./material-design-conformance.md) for the rules every new
  screen below follows. `CLAUDE.md` has the short version.

---

## The headline: a signature is a claim, not a title

A nostr signature proves one thing: the holder of this key produced these bytes. So an
attestation proves that *this profile's key* said "I own a 2014 Toyota Corolla, registration
CA 123-456, worth about R 95 000". It does not prove that the person owns the car, and it does
not prove when they said it. `created_at` is a number the signer chose.

That is still worth having. The statement is bound to the key, so nobody else can make it in
this profile's name. It cannot be edited after it is signed without the signature failing.
And it can be shown later to someone the person chooses (Phase 8), out of band, and checked
by anyone who knows their npub.

The screens say *signed by you*, never *verified* or *proven*. The plan does not try to prove
time. An OpenTimestamps anchor of the event's id ([NIP-03](https://github.com/nostr-protocol/nips/blob/master/03.md))
would, and it would publish nothing but a hash. That is an owner's decision (D11), not a
phase.

## Why the signed event must never be broadcast

A register of what a person owns and what it is worth is a list of what to steal and where to
look. On a relay it is public for good: relays copy each other, and a deletion request is a
request. Nothing about the feature needs a relay. The person is the audience, and Phase 8 lets
them choose any other audience by hand.

So the attestation is held to the device by four things, any one of which would do. Each
covers a way the others could be got wrong later:

1. **It is never a `NostrEvent` row.** Attestations live in their own table,
   `AssetAttestation`. `RelayPool.publishEvent` (`K/network/relays/RelayPool.kt:593`) takes
   a `NostrEvent` row, and so does every pump that feeds it. An attestation can only reach a
   relay if somebody writes code that turns one into the other.
2. **Every send path refuses the kind.** `LocalOnlyKinds` holds 30450, and civil.ist hands it to the
   library as `HostKind(30450, localOnly = true)`; the library's send paths call
   `HostExtensions.current.refuseLocalOnly`. The EVENT frame builder
   (`buildNostrEVENTMessage`, which every frame to a relay passes), `RelayPool.publishEvent`,
   both `MarmotDirectMessage.wrap`, the NIP-17 sealer in `DatabaseChatRepository`, the Marmot
   sender in `MarmotOutboundDao` and the group signing proposal in `FrostSigningManager` each
   refuse an event of a local-only kind, out loud: they throw `LocalOnlyEventException` and
   send nothing. This is the same shape as `RetiredKinds`.
3. **The event carries NIP-70's `["-"]` tag.** A relay that follows
   [NIP-70](https://github.com/nostr-protocol/nips/blob/master/70.md) rejects a protected
   event unless the author has authenticated. That is not a lock. It does mean an event that
   leaks through some path nobody foresaw is refused by honest relays rather than stored.
4. **An audit fails the build.** `docs/scripts/asset-audit.sh --check`, wired into `check`
   next to the wallet and brand audits, fails when a file under `K/assets/` imports anything
   from `K/network/`, `K/hermes/` or `K/bunker/`, or when `AssetAttestation` is named
   outside `K/assets/`, `K/database/` and the screens and view models that show it.

`AssetAttestationStaysHomeJvmTest` (Phase 3) builds a real attestation and offers it to every
outbound entry point in turn. Each must refuse, and nothing may reach a fake relay.

### The one crossing a remote signer makes

A profile signed in through a NIP-46 remote signer (`IdentityKind.RemoteSigner`) has no key
on the device. To sign, the app sends the unsigned event to the signer as a kind 24133
request, NIP-44 encrypted to the signer, through the signer's relay. The relay sees an
encrypted blob, not the asset. The signer app sees everything, and may keep a log.

That is a crossing, not a broadcast. The plan allows it, and the sign sheet says so in one
line for a remote-signer profile: *Your signer app will see everything about this asset.*
Refusing remote signers instead is D5.

## What it is modelled on

[Homebox](https://github.com/sysadminsmedia/homebox) is an open-source, self-hosted home
inventory, continued by the community after its original repository (`hay-kot/homebox`) was
archived. Its shape is very close to what this feature needs, and it is local-first like
civil.ist, so the register follows it where it can:

| Homebox | here | |
|---|---|---|
| Item | `Asset` | the same idea |
| Name, description, notes | name, description | Homebox's notes and description merge into one field. Nothing a person would sign depends on the difference |
| Manufacturer, model number, serial number | the same three, as fields of their own | the fields people most often want to prove. Fields of their own, rather than custom fields, make them searchable and give them a fixed place in the signed content (D3) |
| Custom fields (name and text) | custom fields | the same: a list of name and value pairs, for a title deed reference, a registration, a policy number |
| Quantity | quantity | D15 |
| Purchase price, purchase date, purchased from | purchase price, purchase date, purchased from | D14 |
| *(none)* | estimated value | Homebox records what was paid, not what a thing is worth now. The user asked for an estimate, so it is added beside the purchase price rather than in place of it (D14) |
| Location, a tree | category, a tree | D16 |
| Labels | labels | the same |
| Asset ID (a short printed number) | the asset's id | not shown. A printed sticker is for a warehouse |
| Sold price, sold date, sold to | *(left out)* | disposal, under *What this plan does not do* |
| Warranty, maintenance log, attachments | *(left out)* | under *What this plan does not do* |

Two other systems each lend one idea. hledger and GnuCash keep a tree of accounts whose totals
roll up into parent accounts, and report each currency separately rather than converting. That
is the model for D15's counts, and for value totals if they are ever wanted. Kubera keeps a
valuation history per holding; here the history of signatures is that history (*An asset's
page*, below).

## What a person sees

From their **Profile** screen (`ActiveProfileScreen`), a new row, **Assets**, under the
existing rows. It exists only where `LocalCanSign` is true. A read-only profile cannot sign,
so it gets no row (D4).

**Assets** opens a screen with three parts:

- At the top, the category tree. Each category shows two counts: assets filed directly in it,
  and assets in it and every sub-category below it. *Uncategorised* is always the last row and
  is not a real category.
- A filter row of label chips. Choosing labels narrows the list to assets carrying all of
  them.
- The assets in the chosen category (and below it), each with its name, its quantity when
  that is more than one (*Dining chair × 4*), its estimated value, its labels and an
  attestation badge: **Signed**, **Changed since signed**, or **Not signed**.

A floating action button adds an asset. The app bar has **Categories** and **Labels**, which
manage the tree and the label set.

**Adding an asset**, in three groups so the form is not a wall:

- *What it is*: name (required), quantity (1 unless changed), description, manufacturer,
  model, serial number, and **Add field** for custom fields.
- *What it is worth*: estimated value and currency (required to sign), and when it was
  estimated (today unless changed).
- *Where it came from*: purchase price and currency, purchase date, purchased from. All
  optional. Many things were inherited or given, or bought too long ago to remember.
- And outside the groups: category and labels.

**Save and sign** is the primary action. Save without signing is a text button,
because a draft is allowed, but the badge will say **Not signed** until it is signed.

**An asset's page**: its fields, its category path (*Vehicles › Cars*), its labels, and its
attestation history, newest first. Where a purchase price is known in the same currency as
the estimate, the page shows both side by side (*Paid R 210 000 in 2014 · Worth about
R 95 000*). In different currencies they are shown one under the other, and nothing is
converted. Each history entry shows the value it was signed at and when. A
revaluation is a new signature, so the history is the asset's valuation history at no extra
cost. Actions: **Edit**, **Move to category**, **Sign again**, **Delete**.

**Categories**: the tree, with **Add category**, and on each row **Add sub-category**,
**Rename**, **Move**, **Delete**. Move opens a picker of every category except this one and its
own descendants, plus *Top level*.

**Labels**: a flat list with a count beside each, with **Add**, **Rename** and **Delete**.

## Decisions

| | decision | why |
|---|---|---|
| D1 | The attestation is kind **30450**, addressable, `d` = the asset's id | No kind from 30300 to 30443 is free for long in this app, and 3045x is untouched (Phase 0 pins it). It is addressable so that "the newest attestation of this asset" means what it would on any relay, though none will see it. Every attestation is kept locally anyway, which gives the history |
| D2 | **What is signed**: everything that says what the asset is and what it is worth: name, description, manufacturer, model, serial number, custom fields, quantity, purchase price, date and seller, and the estimate with its date. **What is not**: its category and labels | Filing is how the person arranges their own register, not a claim about the world. Moving a car from *Vehicles* to *Insured* must not need a signature, and must not make the badge say *changed*. The user asked for categories to be reassignable, and this is what makes reassigning free |
| D3 | The content is canonical JSON, `v: 1`, keys in a fixed order, amounts as decimal strings, dates as ISO 8601 calendar dates. An empty optional field is left out, never written as `null` or `""`. Custom fields keep the order the person gave them | Two devices, or the same device a year later, must build the same bytes from the same asset. That is the only way to tell **Signed** from **Changed since signed** without storing a second copy of the fields. A field that is sometimes `null` and sometimes absent is two encodings of one asset. `AssetContentTest` pins the bytes |
| D4 | No assets for a read-only (npub) profile | It cannot sign, and an unsigned register is a spreadsheet. The row on the profile screen is gated on `LocalCanSign`, the way the screen's other signing rows already are |
| D5 | **Owner's decision.** A remote signer is allowed, with one line of disclosure | See *The one crossing a remote signer makes*. The alternative refuses `RemoteSigner` profiles, as D4 refuses read-only ones |
| D6 | Every amount (the estimate and the purchase price) is `amountMinor: Long` plus an ISO 4217 code. Never a `Double`. The two may be in different currencies | A float cannot hold R 95 000.10. Minor units sort and sum exactly, and an exponent table per currency (`ZAR` 2, `JPY` 0, `XAU` 4…) turns them back into the decimal string D3 signs. A thing bought abroad was paid for in one currency and is valued in another |
| D7 | **Owner's decision.** Currencies are ISO 4217, including the metals (`XAU`, `XAG`). No bitcoin denomination | civil.ist keeps no wallet ([giza-wallet-removal.md](./giza-wallet-removal.md)). Valuing a house in bitcoin is not a wallet, but `wallet-audit.sh` fails on "sats" in a string a person reads, and the line is easier to keep than to argue. Allowing `BTC` would need that audit to make an exception |
| D8 | An asset is in at most one category. `null` is *Uncategorised* | A tree with assets in several places has no single count per category: one car in two branches is counted twice in their common parent. Labels are the many-to-many tool, and the user asked for both |
| D9 | Categories nest to any depth in the data, and the UI indents up to five levels | Depth is not worth a rule in the schema. Past five levels the indent leaves no room for a name on a phone, so deeper levels show at the fifth level's indent with their path in the supporting text |
| D10 | Deleting a category never deletes an asset. Its sub-categories and assets move up to its parent (or *Uncategorised* / top level) | Losing a signed asset because its folder was tidied away is the one mistake this screen must not allow. The confirm dialog says where things will go: *3 assets and 1 sub-category will move to Vehicles* |
| D11 | **Owner's decision, not a phase.** Timestamping | See the headline. NIP-03 publishes the event's id to OpenTimestamps calendars. The id is a hash and reveals nothing, but it is a network call this plan otherwise never makes |
| D12 | Everything a person typed is encrypted at rest with `DatabaseSecretCipher`, bound to table, column and row id | Asset names, values, category names ("Gold in the safe") and label names are the sensitive part of the register. `CivilistProductDatabase` uses the same `DatabaseSecretCipher` (AEAD XChaCha20-Poly1305) with its own platform-KeyStore-wrapped DEK (`civilist-product-dek.enc`), and its associated data stops a ciphertext from being moved between rows. Row ids are generated on the device (32 random bytes, hex) before the insert, because the cipher needs the id to seal the row |
| D13 | Always on for signing profiles (no feature flag) | Shipped directly in `civilist-kmp` without an `ExperimentalFeatures` toggle |
| D14 | The purchase price and the estimate are two fields, and both are signed. Only the estimate is required to sign. The estimate carries the date it was made | They answer different questions: what was paid is a fact about the past that does not change, and what it is worth is an opinion that does. An insurer asks for the first and an heir for the second. Homebox has only the first; the user asked for the second. Dating the estimate lets an old signature say *worth about R 95 000 in December 2026* rather than leaving the reader to guess from `created_at` |
| D15 | **Quantity** is a whole number, at least 1, and the value is the value of all of them together. A category's counts count assets (rows), not units | *Dining chair × 4* is one line in a person's mind and in Homebox. Counting rows keeps the count the user asked for meaning *how many things have I recorded here*. Where a category holds any asset with a quantity above 1, its supporting text also gives units (*3 assets, 9 items*). The value is for the set because that is how a set is bought and how it is valued: a value per unit times four is a number nobody estimated |
| D16 | **One tree, and it is categories** (what a thing is), not Homebox's locations (where it is) | The user asked for categories. Two trees would double the moving, the counting and the pickers, for a question (*where is it?*) that a custom field or a label answers well enough in a personal register. A second tree is under *What this plan does not do* |
| D17 | Manufacturer, model and serial number are fields of their own. Everything else a person wants to record goes in custom fields | These three are on almost everything worth recording, and a serial number is the field most likely to be what proves a thing is this thing. Custom fields cover the rest without a schema change for every kind of asset: a vehicle's registration, a property's erf number, a policy number |

## The data

Stored in `CivilistProductDatabase` (`civilist-product.db`, version **1**): five tables kept completely
separate from `CivilistDatabase` (`aux.db`) so upstream schema bumps never collide. Every table has `ownerPubKey` (x-only hex) and an index on it, because one database holds every profile on the device ([multiple-profiles.md](./multiple-profiles.md)). Every query is scoped to the active identity's key.

```kotlin
@Entity(indices = [Index("ownerPubKey"), Index("categoryId")],
        foreignKeys = [ForeignKey(AssetCategory::class, ["id"], ["categoryId"], onDelete = SET_NULL)])
data class Asset(
    @PrimaryKey val id: String,              // 32 random bytes, hex; also the attestation's `d`
    val ownerPubKey: HexKey,
    // What it is. Every String below is encrypted (D12); a number or date is sealed as text.
    val name: String,
    val description: String?,
    val manufacturer: String?,               // D17
    val model: String?,
    val serialNumber: String?,
    val customFields: String?,               // JSON array of {name, value}, in the person's order
    val quantity: String,                    // an Int >= 1 as text (D15)
    // What it is worth (D14). Null until estimated; an asset without one cannot be signed.
    val estimateMinor: String?,              // a Long as text (D6)
    val estimateCurrency: String?,           // ISO 4217
    val estimatedOn: String?,                // ISO 8601 date
    // Where it came from (D14). All optional.
    val purchaseMinor: String?,
    val purchaseCurrency: String?,
    val purchasedOn: String?,
    val purchasedFrom: String?,
    // How it is filed. Not encrypted: ids only, and not signed (D2).
    val categoryId: String?,                 // null = Uncategorised (D8)
    val createdAt: Instant, val updatedAt: Instant,
)

@Entity(indices = [Index("ownerPubKey"), Index("parentId")],
        foreignKeys = [ForeignKey(AssetCategory::class, ["id"], ["parentId"], onDelete = NO_ACTION)])
data class AssetCategory(
    @PrimaryKey val id: String,
    val ownerPubKey: HexKey,
    val name: String,                        // encrypted
    val parentId: String?,                   // null = top level
    val position: Int,                       // order among siblings
    val createdAt: Instant, val updatedAt: Instant,
)

@Entity(indices = [Index("ownerPubKey")])
data class AssetLabel(
    @PrimaryKey val id: String,
    val ownerPubKey: HexKey,
    val name: String,                        // encrypted
    val createdAt: Instant,
)

@Entity(primaryKeys = ["assetId", "labelId"], indices = [Index("labelId")],
        foreignKeys = [ForeignKey(Asset::class, ["id"], ["assetId"], onDelete = CASCADE),
                       ForeignKey(AssetLabel::class, ["id"], ["labelId"], onDelete = CASCADE)])
data class AssetLabelRelation(val assetId: String, val labelId: String)

@Entity(indices = [Index("assetId"), Index("ownerPubKey")],
        foreignKeys = [ForeignKey(Asset::class, ["id"], ["assetId"], onDelete = CASCADE)])
data class AssetAttestation(
    @PrimaryKey val eventId: HexKey,         // the signed event's id
    val assetId: String,
    val ownerPubKey: HexKey,
    val signedEventJson: String,             // encrypted; the whole signed event, verbatim
    val signedAt: Instant,                   // the event's created_at
)
```

Notes on the shape:

- **`parentId` has no `ON DELETE` action, not `CASCADE`.** A cascade would delete a subtree in
  one statement, which D10 forbids. Deletion goes through the repository, which re-parents
  first. It is NO ACTION rather than RESTRICT because RESTRICT is checked row by row: forgetting
  a profile could not delete all its categories in one statement.
- **`categoryId` is `SET_NULL`.** If a category row ever disappears some other way, its assets
  fall to *Uncategorised* rather than vanishing.
- **Every field a person typed is encrypted, so SQL cannot sort, sum or search them.**
  Quantities, amounts and dates are sealed as text for the same reason as names: a column of
  values in the clear is most of what D12 protects. The register of one person is
  hundreds of rows, not millions. The DAO returns the owner's rows, the encrypted DAO wrapper
  opens them, and sorting and searching happen in Kotlin.
- **Counts are computed in Kotlin, not with a recursive CTE.** The whole tree is already in
  memory once decrypted, a pure function is testable without a database, and it keeps clear of
  Room's handling of `WITH RECURSIVE`.
- **The attestation is stored whole.** Verification re-reads exactly the bytes that were
  signed. Nothing is reconstructed from the asset row except the comparison D3 needs.

## The attestation

```json
{
  "kind": 30450,
  "pubkey": "<owner, x-only hex>",
  "created_at": 1797811200,
  "tags": [
    ["d", "<asset id>"],
    ["-"],
    ["alt", "A private record of an asset. Not meant for relays."]
  ],
  "content": "<the canonical JSON below, as one string>"
}
```

The content, shown here spread out. On the wire it is one line with no spaces, keys in this
order, and every empty optional key left out (D3):

```json
{
  "v": 1,
  "name": "2014 Toyota Corolla",
  "description": "Silver, 1.6",
  "manufacturer": "Toyota",
  "model": "Corolla 1.6 Prestige",
  "serialNumber": "AHTBB3JE500012345",
  "fields": [
    {"name": "Registration", "value": "CA 123-456"}
  ],
  "quantity": 1,
  "estimate": {"amount": "95000.00", "currency": "ZAR", "on": "2026-12-21"},
  "purchase": {"amount": "210000.00", "currency": "ZAR", "on": "2014-03-08", "from": "a dealer in Bellville"}
}
```

`estimate` is always present, because an asset without one cannot be signed (D14). `purchase`
is left out when nothing about the purchase is known, and inside it each of `amount` with
`currency`, `on` and `from` is left out on its own. An amount is never written without its
currency.

The `alt` tag ([NIP-31](https://github.com/nostr-protocol/nips/blob/master/31.md)) is there so
that a client shown the event in Phase 8 says what it is, rather than showing raw JSON.

**Status** is worked out each time the asset is shown, never stored:

| status | when |
|---|---|
| **Signed** | the newest attestation verifies (id, signature, `pubkey` = owner, kind 30450, `d` = asset id) *and* its content equals the canonical content of the asset as it is now |
| **Changed since signed** | it verifies, but anything D2 signs has been edited since: a new estimate, a corrected serial number, a quantity, a custom field. The page offers **Sign again** |
| **Not signed** | there is no attestation |
| **Signature does not match** | it fails to verify. This should never happen. If it does, the database was altered from outside the app, and the page says exactly that, with no repair offered |

A category move or a label change never changes the status (D2).

## Phases

Each phase ends with `./gradlew :composeApp:compileDebugKotlinAndroid :composeApp:jvmTest`
and `./gradlew :composeApp:m3Audit` green. The audits' budgets do not move: no `.dp`
literal in a spacing position, no hardcoded colour, no title-case string, no unguarded
`.clickable`, no untriaged `contentDescription = null`.

### Phase 0 — Premises

Tests only. Each one checks something the later phases assume, before any of them depends on it.

`AssetPremiseJvmTest`:

1. Kind 30450 is free: it is not in `RetiredKinds.WALLET`, `RetiredKinds.GROUP_LIGHTNING`,
   `ConfederationKinds` or any `Kind` constant in `K/`. This is the same check
   `StoredSecretPremiseJvmTest` makes for 30420 to 30428.
2. A 30450 built with the `["-"]` and `d` tags is signed by `NostrSignerInternal` and verifies
   with quartz's `verify()`.
3. The same event, signed through a fake NIP-46 signer standing in for `IdentityKind.RemoteSigner`,
   comes back with the same id. The id is computed before the request, so the signer cannot
   swap the content.
4. A `kotlinx.serialization` encoder with a fixed field order produces byte-identical JSON on
   two runs and after a decode and re-encode, including non-ASCII names (*Ōkuma table*,
   *Bakkie*), an empty description that is left out rather than written empty, a `purchase`
   with only a date, and custom fields in an order that is not alphabetical.

### Phase 1 — `CivilistProductDatabase` (v1)

- `K/database/model/`: `Asset`, `AssetCategory`, `AssetLabel`, `AssetLabelRelation`,
  `AssetAttestation`, as above.
- `K/database/dao/AssetDao.kt`: one DAO, with flows of the owner's rows and the suspend writes.
  Reads are scoped by `ownerPubKey` in every query. There is no unscoped read.
- `K/database/crypto/EncryptedAssetDao.kt`: `EncryptedAssetDao`, sealing and opening the columns
  marked *encrypted*, backed by `ProductDatabaseSecretCipherHolder` and `civilist-product-dek.enc`.
- `CivilistProductDatabase`: the five entities, `version = 1`, and the exported
  `schemas/ist.civil.compose.database.CivilistProductDatabase/1.json`. `CivilistDatabase` stays untouched.
- Tests: `CivilistProductDatabaseJvmTest` checks persistent file-backed encryption, fail-closed missing DEK handling, and `wipeData()`. `AssetDaoJvmTest` covers the owner
  scoping (a second profile's assets are invisible), the cascades (deleting an asset takes its
  labels' relations and its attestations), `SET_NULL` on `categoryId`, and NO ACTION on
  `parentId`, and checks that a name read straight from SQLite is
  ciphertext, and that a value moved to another row fails to open.

### Phase 2 — The register, without signing

`K/assets/`, all pure Kotlin except the repository:

- `Money.kt`: `Money(amountMinor: Long, currency: CurrencyCode)`. Parsing from what a person
  types, honouring the locale's decimal separator. Formatting for display and for D3's
  canonical string. The exponent table for the ISO 4217 list D7 settles on. Used for both the
  estimate and the purchase price.
- `AssetDraft.kt`: what the edit form holds, and its checks. Name is required; quantity is a
  whole number from 1; an amount has a currency; a purchase date is not in the future; an
  estimate is required before signing but not before saving. Custom fields with an empty name
  are dropped, and two with the same name are allowed (two registrations is a real case).
- `CategoryTree.kt`: built from the flat list of categories and assets.
  - `counts(): Map<CategoryId?, Count(direct, total, units)>`. `total` includes every
    descendant. `units` is the sum of quantities under the same rule, for D15's supporting
    text. The `null` key is *Uncategorised*.
  - `canMove(category, newParent)`: false when `newParent` is the category itself or one of
    its descendants, so a cycle is never offered and never written.
  - `pathOf(categoryId)`: the names from the root, for *Vehicles › Cars*.
  - `afterDelete(categoryId)`: the re-parenting D10 describes, as a list of writes.
- `AssetRepository` / `DatabaseAssetRepository`: create, edit, move, delete assets;
  create, rename, move, delete categories (moving inside one transaction, after `canMove`);
  create, rename, delete labels; tag and untag. Every write takes the owner's key from the
  active identity and never from an argument a screen passes.
- Tests: `CategoryTreeTest` (counts on a five-level tree, a move that would make a cycle is
  refused, deleting a middle category re-parents its children and assets and the totals above
  it do not change; four chairs in one row count 1 asset and 4 units). `MoneyTest`
  (`95 000,10` in `af-ZA` and `95,000.10` in `en-US` give the same value; `JPY` has no minor
  unit; no float anywhere). `AssetDraftTest` (each check above, and a draft with no estimate
  saves but cannot be signed). `DatabaseAssetRepositoryJvmTest`
  (the same scenarios against a real in-memory database).

### Phase 3 — The attestation, and the guards that keep it home

- `K/assets/AssetContent.kt`: the canonical content of D3, from an `Asset`.
- `K/assets/AssetAttestor.kt`: `sign(asset)` builds the unsigned 30450, signs it with
  `identity.signer`, checks the result verifies and carries the id it computed, and stores it.
  `status(asset, attestations)` returns one of the four statuses. It takes no relay pool,
  no notary, no bridge. Its constructor cannot be given one.
- `K/nostr/LocalOnlyKinds.kt`: `object LocalOnlyKinds { const val ASSET_ATTESTATION: Kind = 30450 }`,
  with `isLocalOnly(kind)`.
- The refusals: `RelayPool.handlePublishEventToRelays`, the Marmot outbound enqueue,
  `GiftWrapPayload` construction, and the group signing-proposal builder each check
  `LocalOnlyKinds.isLocalOnly` first and throw `LocalOnlyEventException`.
- `docs/scripts/asset-audit.sh` with `--check` and `--list`, and an `assetAudit` task wired
  into `check` beside `walletAudit`.
- Tests: `AssetAttestorJvmTest` (sign, then each status: unchanged, revalued, renamed,
  quantity changed, purchase date added, a custom field reordered (each **Changed since
  signed**), recategorised (still **Signed**), relabelled (still **Signed**), an asset with no
  estimate (refused before the signer is asked), and an attestation whose
  content byte was flipped in the database (**Signature does not match**)).
  `AssetAttestationStaysHomeJvmTest` (each outbound entry point refuses a 30450, and a fake
  relay sees no frames). `DisappearingMessagesTest` still passes. A 30450 is never wrapped, so
  it needs no class, and the test should say so in a comment rather than by omission.

### Phase 4 — The assets screen, adding and editing

- Routes in `K/ui/composable/navigation/routes/`: `AssetsRoute`, `AssetRoute(assetId)`,
  `EditAssetRoute(assetId: String?)` (null to add).
- `AssetsViewModel`, `AssetViewModel`, `EditAssetViewModel`, with `…UIState` sealed types
  carrying Loading, Empty, Error and Loaded, as every screen here does.
- `AssetsScreen`, `AssetScreen`, `EditAssetScreen`. Each is a pushed screen, so each has
  `NavigateBackButton` and takes `onNavigateBack`. Each wraps its `when` in
  `ScreenStateTransition` and its content root in `readableContent()`.
  - Empty: `EmptyState` with its own message, *Nothing here yet. Add the first thing you
    own.*, and the add button.
  - Error: `ErrorState(onRetry = viewModel::reload)`.
  - Saved and signed: reported through `rememberNotifier`, read above the handler, in the
    caller's scope, because the edit screen is leaving as it says so.
- `EditAssetScreen` lays the form out in the three groups under *What a person sees*, each
  with a `titleSmall` heading and `sectionGap` between them. *Where it came from* starts
  collapsed on a new asset and open on one that has a purchase recorded. Custom fields are
  rows of two text fields with a remove button (an `IconButton`, so 48dp without help), and
  **Add field** below them. Quantity uses a number keyboard; amounts use a decimal one; dates
  use the M3 `DatePickerDialog`.
- The estimate's date defaults to today and moves to today again whenever the estimate is
  changed, unless the person set it by hand in the same edit. An estimate re-typed in 2028
  that still says 2026 would make the signature lie.
- **Save and sign** asks the signer. A remote signer can take a while or be declined, so the
  button shows progress, and a refusal leaves the asset saved and **Not signed**, with the
  reason in the snackbar. Nothing is lost.
- The **Assets** row on `ActiveProfileScreen`, a `TextButton` like its neighbours, shown for
  signing profiles (`showsAssetsRow(canSign)`).
- Strings in `strings.xml`, sentence case, `%1$s` for interpolation: *Assets*, *Add asset*,
  *Save and sign*, *Signed by you*, *Changed since signed*, *Not signed*, *Sign again*,
  *What it is*, *What it is worth*, *Where it came from*, *Manufacturer*, *Model*,
  *Serial number*, *Add field*, *Quantity*, *Estimated value*, *Estimated on*,
  *Purchase price*, *Purchased on*, *Purchased from*, *%1$s × %2$d*,
  *Your signer app will see everything about this asset.*, and the rest. Counts with a number
  in them are plurals (`<plurals>`), not two strings.
- The badge's icon carries state the text beside it repeats, so its description is
  `Decorative`. The list row's whole surface is the target, so `.clickable` is followed by
  `minimumInteractiveComponentSize()`.
- Tests: `AssetScreensJvmTest` on a real database. Add an asset with every field, sign it, see
  **Signed**, and the stored event's content matches the example above. Edit its estimate, see
  **Changed since signed** and the estimate's date move to today. Sign again, and the history
  has two entries, newest first. Save one with no estimate, and **Save and sign** is disabled
  with the reason beside it. A set of four shows *× 4* in the list. A read-only identity has no
  row on the profile screen.

### Phase 5 — The categories screen

- `CategoriesRoute`, `CategoriesViewModel`, `CategoriesScreen`: the tree with indentation (D9),
  each row showing *direct · total* (for example *2 · 7*, with a content description of
  *2 assets here, 7 including sub-categories*). Where any asset below holds more than one
  unit, the supporting text adds the units too (D15).
- Add, rename, add sub-category: a dialog with one field.
- **Move**: a picker built from `CategoryTree.canMove`, so the category's own subtree is never
  listed. *Top level* is listed first.
- **Delete**: a confirm dialog that states D10's outcome in numbers before anything happens.
- On `AssetScreen`: **Move to category** opens the same picker. On `EditAssetScreen`: a category
  field that opens it.
- On `AssetsScreen`: the tree at the top with its counts. Choosing a category filters the list
  to it and everything below it.
- Tests: `CategoryScreensJvmTest`. Move *Cars* from *Vehicles* to *Insured*, and the counts on
  both parents change while the cars' badges stay **Signed**. Delete *Vehicles*, and its assets
  are in *Uncategorised* and none were deleted. The picker for *Vehicles* does not offer *Cars*.

### Phase 6 — Labels

- `LabelsRoute`, `LabelsViewModel`, `LabelsScreen`: add, rename, delete, each label with its
  count. Deleting a label removes it from assets, and only that: the confirm dialog says how
  many assets it is on.
- On `EditAssetScreen`: a chip field of the owner's labels, with *New label* inline.
- On `AssetsScreen`: the filter chip row. Several labels mean *all of them*, which narrows the
  list. The filter combines with the chosen category.
- Tests: `LabelScreensJvmTest`. Tag two assets *Insured*, filter, see two. Add a second label
  on one asset, filter on both, see one. Delete *Insured*, and both assets remain with no
  change in status.

### Phase 7 — Wide windows, and forgetting a profile

- From `Breakpoint.Expanded` up, `AssetsScreen` is two panes: the tree at `listPaneWidthFor`
  on the left, and the chosen category's assets on the right. `AssetScreen` becomes the right
  pane's detail where the window allows, as `ChatRoomMessagingScreen` does, so its
  `onNavigateBack` is nullable and the pane passes null. This adds to the audit's adaptive
  floor and never removes from it.
- When a profile is signed out of or forgotten, its assets, categories, labels and
  attestations go with it, in the same transaction as the rest of its rows. Nothing else on the
  device holds them, so this is the only copy, and the sign-out confirm dialog says how many
  assets it will remove when there are any.
- Tests: `AssetPaneJvmTest` at expanded width. `ForgetIdentityJvmTest` extended: the second
  profile's register survives forgetting the first.

### Phase 8 — Export and verify (optional)

The person decides who else sees an attestation. Only they can, and only by hand.

- On `AssetScreen`, each attestation has **Copy signed record**, which puts the signed event
  JSON on the clipboard with the app's existing `ClipboardExpiry`. A QR code of the same is
  possible, but an event with a long description will not fit in one code, so it is left out.
- `VerifyAttestationRoute` and its screen, reached from the Assets app bar: paste a 30450 and
  see whether it verifies, whose npub signed it, and the asset and value it states. This is
  so the person can check what someone else hands them, and so they can check their own export
  before sending it.
- Neither touches a relay. Both are covered by `asset-audit.sh`.

### Phase 9 — Device run

- Android, desktop and iOS: add, sign, revalue, move, label, filter, delete a category, sign
  out of a second profile. Desktop has no system back, so every pushed screen's back button is
  part of the run.
- A remote-signer profile signs through a real NIP-46 signer, and declining in the signer
  leaves the asset saved and **Not signed**.
- Update this document's status table once device-verified.

## What the plan said, and what it turned out to be

- **`parentId` has no `ON DELETE` action, not `RESTRICT`** (Phase 1). RESTRICT is checked row by
  row, so forgetting a profile could not delete all its categories in one statement. NO ACTION is
  checked at the end of the statement, which refuses deleting one category with children and
  allows deleting them all.
- **The refusals are in the send functions, not the payload entities** (Phase 3). The plan
  named "the gift-wrap payload builder". `GiftWrapPayload` and `MarmotInnerEvent` are also built
  on the way *in*, from what peers send, so a refusal in their constructors would let anyone crash
  the inbound path by sending a 30450. The refusals are where the app sends: listed under
  *Why the signed event must never be broadcast*. The NIP-17 and Marmot senders need a live room
  to call, so `AssetAttestationStaysHomeJvmTest` checks their refusal is in place by reading the
  source, and calls the other four.
- **A signature is always after the asset's last** (Phase 4). Two signatures in one second --
  a revaluation signed straight after the first -- shared a `created_at`, and the older could be
  read as the current one. `AssetAttestor.sign` now signs at `max(now, last + 1)`, and a frozen
  clock in `AssetAttestorJvmTest` holds it.
- **The sign-out dialog does not count the assets it removes** (Phase 7). Forgetting a profile
  deletes its register, through `DatabaseNostrRepository.forgetLocalAccount`, which both of
  `ForgetIdentity`'s exits call. The dialogs say nothing about assets yet.
- **The asset pane keys its view model on the asset** (Phase 7). `viewModel(key = "asset-…")`
  in `AssetScreen`, so the pane never shows the first asset opened when the list has moved on.
  The cost `HomeScreen` avoids with a store per room -- every asset opened keeps its view model
  in the register's back stack entry while the register is open -- is small for one person's
  register, and is left.
- **Homebox's fields are from memory** (*What it is modelled on*). The table has not been checked
  against Homebox's source at a pinned release, and does not say how Homebox behaves when a
  location is deleted, whether its counts include sub-locations, or whether its purchase price is
  per unit.

## What this plan does not do

- **Photos, receipts and other attachments.** Homebox keeps them; this plan does not. An
  image would have to live somewhere. Blossom is a server, and the device's storage is not
  covered by `DatabaseSecretCipher` today. Worth its own plan, and a signed attestation could
  then carry each attachment's hash.
- **Warranty and maintenance.** Homebox tracks a warranty's expiry and a log of repairs. Both
  are about looking after a thing rather than owning it, and a custom field holds a warranty's
  end date well enough until reminders are wanted.
- **A second tree for where things are.** D16. If it is wanted later, it is a second
  `CategoryTree` over a second table with the same moves and counts, and it is not signed.
- **Value totals.** The user asked for the number of assets per category, and that is what
  is built. A total value per category is easy within one currency and meaningless across
  several without exchange rates, which would be a network call. If it is wanted, the honest
  first version is hledger's: one total per currency, for the estimate and the purchase price
  separately.
- **Sharing a register with a group, or an heir.** A group could hold a register the way it
  holds a stored secret ([group-stored-secrets.md](./group-stored-secrets.md)). That changes
  who can read it, which is the whole question, and it belongs in its own plan.
- **Backup.** The register is in `civilist-product.db` and nowhere else. A lost device loses it, as it
  loses everything else in `aux.db`. A recovery code restores the key, not the database.
  The empty state should not promise otherwise.
- **Disposal.** Homebox's sold price, sold date and sold to. Marking an asset sold or given
  away, keeping its history and signing the disposal as a last attestation, is a small
  addition once the register exists. It is not needed to have one.
