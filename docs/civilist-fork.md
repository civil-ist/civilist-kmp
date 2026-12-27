# Forking Giza as civil.ist

civil.ist is a fork of Giza under a new name and a new reverse-DNS root, `ist.civil`. The Kotlin
packages move from `mobi.giza.{compose,android,desktop,bridge,marmot.core}` to
`ist.civil.{compose,android,desktop,bridge,marmot.core}`. The Android application id becomes
`ist.civil.android`, the iOS bundle id `ist.civil.ios`. Everything a person reads says
**civil.ist**, and the icon is a pair of white braces on blue — the same braces the app already
draws around a group's name ([group-name-braces.md](./group-name-braces.md)).

> **Superseded by the library (December 2026).** civil.ist no longer carries a renamed copy of
> Giza's code. Giza's code became giza-kmp's library, and civil.ist builds on it from the
> `giza-kmp` submodule ([Phase 10](#phase-10--civilist-on-the-giza-library)). This document is the
> record of the fork: the names it chose, and which of them were load-bearing, still hold, and
> `CivilistHost` carries them. The rename script and the per-fork audits are gone.

This is the fifth name the code has carried (Mantra, Curated, Curare, Bennu, Giza) and its second
fork. [giza-rebrand.md](./giza-rebrand.md) is the precedent, and this plan follows its shape on
purpose: most of what made that fork more than a find-and-replace applies again. Read it first.
What is *different* this time is the reason this plan is not a copy of it:

1. **No wallet.** Giza keeps none ([giza-wallet-removal.md](./giza-wallet-removal.md)), so the one
   way the Bennu fork could lose a user money -- one seed's Lightning node in two apps -- is gone.
   A profile moved between apps still costs what a new device costs, and the plan says so, but
   nothing is at stake beyond that.
2. **Giza has grown brand strings of its own on the wire.** `giza-approval*` and `giza-notice` are
   tag names other clients and the agent bridge read, and `platform: "giza"` is a value
   `agents.civil.ist` is sent and the profiles screen compares. They look like brand and are
   protocol, the way `mantra/` and the `bennu/` tags turned out to be in the last fork. They were
   found while writing this plan rather than while building it, which is the lesson the last fork
   recorded.
3. **Giza has at-rest crypto domains with its name in them** -- `giza-db-*`, `giza-aead-v1:`,
   `giza-frost-signing-state-v1` -- and key-store aliases spelled `giza_db_*`. They live in each
   app's own sandbox, so they can be renamed, and nothing requires it (D10).
4. **Two more modules and three more source sets.** `giza-agent-bridge` and `giza-marmot-core`
   did not exist at the last fork, and `giza-rename.sh` never listed `androidInstrumentedTest`,
   `androidUnitTest` or `iosTest`. The new rename script has to.
5. **The repository already lives with civil.ist.** `origin` is `github.com/civil-ist/giza-kmp`,
   Giza's PRs merge there (#96–#104), and `civilist-pr-quorum.yml` already gates them on a
   governed group's signature. The fork is a new repository beside it, not a move (D1).
6. **A new palette.** Giza's primary is black (`primaryLight = 0xFF000000`) with the sphinx's sand
   on the icon. civil.ist's icon is `#2563EB`, and a blue icon over a black app reads as two
   brands (D9).

**Built in this tree, but for what needs accounts, artwork, devices or a Mac** -- see
[where the build stands](#where-the-build-stands). Originally written against `c38186f6` on `civilist` (Giza's tip after #104), and caught up to **`7db57317`** (Giza PR `#142`: Wave 1–2 security hardening, Room schema v68, `GZE3`, Marmot 3.6.0, PQ Welcome, and device-group Phases 0–2). The working tree at the time held one uncommitted line in `nostr/Relays.kt` adding
`wss://relay.twentyone.ist`. It is not part of this plan: land it on Giza or drop it before
Phase 0 records the baseline, so the baseline is a commit.

### Where the build stands

Built on `civilist`, one commit per phase, against the Phase 0 baseline: `jvmTest` 2,706 run,
0 failed, 0 skipped; `:giza-agent-bridge:test` 114 run, 0 failed, 9 skipped; the `m3Audit`
report saved before any change; `brand-audit.sh` and `wallet-audit.sh` clean; `git grep -ic
giza` 14,139 lines.

| phase | state |
|---|---|
| 0 | `228291c7`: the baseline above, taken at `f5f24703`. The relay line was set aside in `git stash` (*relay.twentyone.ist line, set aside during the civil.ist fork*) and is put back at the end. **Not done:** the domain, repository, store reservations, signing key and the designer's vector, which are the owner's |
| 1 | `a95c3138`: CI on `civilist` in all three workflows, `Protect civilist`, the CI script fixtures on `civil-ist/civilist-kmp`, the README's fork line. **Not done:** creating that repository and its ruleset |
| 2 | `ce907a78`: desktop data in `civilist` (`AppDirJvmTest`), a new Windows `upgradeUuid` (`51b9ad52-…`), Linux package `civilist`, macOS `bundleID = "ist.civil.desktop"`, `applicationId = "ist.civil.android"`, iOS `ist.civil.ios` and `ist.civil.ios.uitests`. **Not done:** the side-by-side installs by hand |
| 3 | `9fad1f0b` (moves only: 1,412 renames — 1,345 Kotlin files in twelve directories, 65 schemas, the two module build files) and `e1b7a2bf` (contents: 1,416 files), both from `docs/scripts/civilist-rename.sh`, which a second run leaves clean. `rootProject.name = "Civilist"`; `namespace` and `applicationId` agree again. Tests at the baseline, the Android build compiles, and the `m3Audit` report matches Phase 0's but for the tree and the path. Three history sentences the identifier pattern rewrote were put back by hand (`GizaNavHost`, `GizaTheme`, `Clickable`'s package history). **Not done:** the iOS link and the Xcode build, which need a Mac |
| 4 | `4b02162b`: 34 strings reworded (`civil.ist`, lowercase; "ask them to open their app" where the other person may be on either app; the restore copy says groups see a new device); the string keys `civilist` and `civilist_will_delete_…`; Android `app_name`; the wire's display names (`client` tags `civil.ist`/`civilist`, NIP-46 `civil.ist` at `https://civil.ist`); the plain internal names; `HERMES_PLATFORM`, one constant for the five `"giza"` sites; the refusal reasons, which nothing parses; iOS `PRODUCT_NAME=Civilist`, `Civilist.app`, `CFBundleDisplayName = civil.ist`; desktop `packageName = "Civilist"`; `brand-exempt:` over every kept protocol string, the bridge's Hermes contract (`GIZA_PRIVATE_KEY`, `platform`, its state directory and client name) among them. The bridge's REQ subscription ids became `civilist:gw:`/`civilist:grp:`, and the test that checked them followed. Four tests that read text were updated. Tests at the baseline; `m3Audit` unchanged. Found while building: the emoji catalogue's `"giza"` under 🇪🇬 is the place, and stays, exempted |
| 5 | `ff7e4fb4`. **The master is a trace** (D13's fallback): `docs/scripts/trace-icon.py` follows the PNG's anti-aliased edge by marching squares and simplifies within 0.2 px, giving `docs/brand/civilist-braces.svg` (two outlines, 227 points); `--check` says whether it still matches. `app-icons.py` now writes Android too — foreground, monochrome, background colour and the legacy mipmaps — so every platform comes from the one path; reruns are byte-identical. Android draws the braces at 72/108, not 1:1: the adaptive canvas shows only its inner 72 dp, and 1:1 would fit the safe circle but look half again as large as everywhere else (the plan said 1:1; it compared against the wrong canvas). The iOS tinted icon needed a black plate of its own, since the blue in grayscale is a mid grey. iOS `AccentColor` is the brand blue, tone 80 in dark. D9: `docs/scripts/civilist-palette.py` re-seeds the primary family in all six schemes from `#2563EB` (Lab hue 292.8), by the method `Color.kt` already used — it reproduces `bluePillLight` byte for byte — with `primaryLight` the brand colour itself; tertiary keeps the old neutrals, secondary the gold, the pills their values. `ColorSchemeContrastTest` passes; `AppLogoDrawableJvmTest` samples the braces. **Not done:** the designer's vector, the icons on a phone, a `.dmg` and an `.msi`, a camera reading a QR code, and every screenshot in `docs/`, which shows the old palette |
| 6 | `ea5cbcd5`: `brand-audit.sh` gains the Giza rule — a comment, or a `brand-exempt:` block — and finds 0 for both names; it skips test source sets for Giza, since a test that checks a protocol string has to spell it. Gradle properties `civilist.dmRelays` and `civilist.upload.*`, env vars `CIVILIST_DM_RELAYS`, `CIVILIST_ALLOW_LOOPBACK_WS`, `CIVILIST_UPLOAD_*`, `CIVILIST_E2E_*` (the e2e identity pool's seed keeps its spelling: it derives identities a live relay may allowlist). README, `CLAUDE.md`, `docs/README.md`, a pointer on `giza-app-icon.md`, the Gradle task and the Gitea step. `./gradlew check` passes. A Phase 9 dry run (below) changed the procedure. **Not done:** a civil.ist relay, which does not exist yet; anyone's own `local.properties` or CI secrets that still say `giza.upload.*` |
| 7 | the build side, in the commit after `ea5cbcd5`: `versionCode = 1`, `versionName = "0.1.0"`, `MARKETING_VERSION=0.1.0`, `CURRENT_PROJECT_VERSION=1` (the restart Giza already made, kept: D6), desktop `packageVersion` `1.0.0`; the `upload` signing config reads `civilist.upload.*` or `CIVILIST_UPLOAD_*` and says never Giza's key. **Not done:** the store records, Play App Signing, provisioning under the D5 team, TestFlight, the installers on their own hosts, listings, the privacy policy at `civil.ist`, and the release notes, whose warning is in Phase 7 below |
| 8 | in this tree, `ForkCompatibilityTest` and `RecoveryCodeKeysTest` pass unchanged, so a Giza recovery code or phrase restored in civil.ist gives the same npub and profile id. **Not done:** every check in the table below that needs two builds, devices or a relay |
| 9 | the procedure is ready and was dry-run: a synthetic Giza commit adding a file under `mobi/giza` and changing `UserAgent.kt` came across with `-X find-renames=30%` and `civilist-rename.sh`, after which `brand-audit.sh` found nothing. Nothing has been taken from Giza yet |

The attached icon is committed as [brand/civilist-braces-1024.png](./brand/civilist-braces-1024.png):
1024 px, opaque, two colours -- `#2563EB` (37, 99, 235) and `#FFFFFF`. It is a raster; the
generator needs a vector master (D13).

## What carries the name today

Counted at `c38186f6`, outside `lightning-kmp-app/`:

| where | what | count |
|---|---|---|
| Kotlin packages | `mobi.giza.*` under `kotlin/mobi/giza/` | 1,345 files in twelve directories: composeApp's commonMain 839, jvmTest 288, commonTest 89, androidMain 24, iosMain 22, jvmMain 22, iosTest 5, androidUnitTest 5, androidInstrumentedTest 4; `giza-agent-bridge` main 14, test 21; `giza-marmot-core` commonMain 12 |
| References | `mobi.giza` or `mobi/giza` anywhere | 11,308 in 1,406 files |
| Compose resources | `mobi.giza.compose.resources`, pinned by `packageOfResClass` (Giza's D6) | 1,581 references |
| Room schemas | `composeApp/schemas/mobi.giza.compose.database.GizaDatabase/` | 65 JSON files; the directory is the database class's fully qualified name |
| Identifiers | `GizaDatabase` (1,169 refs), `GizaTheme` (215), `GizaRuntime`, `gizaRuntime`, `GizaApplication`, `GizaNavHost`, `NotYetOnGiza`, `GizaGlobal`, `gizaGlobal`, `GizaApp`, `GizaConverters`, `defaultGizaDir`, `GizaNavigationSuite`, `GizaDatabaseConstructor`, `GizaShapes`, `gizaPlatformContext`; tests `GizaDatabaseJvmTest`, `GizaRuntimeJvmTest`, `GizaBridgeIntegrationTest`; the log tag `GizaSecVal` | 19 names |
| Modules | `giza-agent-bridge` (`mainClass = "mobi.giza.bridge.MainKt"`), `giza-marmot-core` (`namespace = "mobi.giza.marmot.core"`), and the accessor `projects.gizaMarmotCore` | 2 modules |
| Android | `namespace`/`applicationId` `mobi.giza.android` (`.debug` on debug), `.GizaApplication`, three fully qualified components in the manifest, `app_name` in `res/values/strings.xml` | — |
| iOS | `PRODUCT_NAME=Giza`, `PRODUCT_BUNDLE_IDENTIFIER=mobi.giza.ios`, `mobi.giza.ios.uitests` twice and `Giza.app` three times in `project.pbxproj`, BGTask ids `mobi.giza.refresh`/`mobi.giza.sync` in `Info.plist` *and* `iOSApp.swift` | — |
| Desktop | `mainClass`, `packageName = "Giza"`, `linux { packageName = "giza" }`, `giza.{icns,png,ico}`, Windows `upgradeUuid = "43e5b023-…"`, `APP_DIR_NAME = "giza"`, `PlatformNotifier.appName = "Giza"`, the `giza.experimental` system property | — |
| Strings | 34 lines of `composeResources/values/strings.xml` name Giza; keys `giza` and `giza_will_delete_the_nsec_for_s_from_this` contain it | — |
| On the wire, display only | `UserAgent.APP_NAME`/`CLIENT_NAME` = `"Giza"` (the `client` tag on relay lists and notary events), `DatabaseMarmotRepository.CLIENT_NAME` = `"giza"` (kind:30443 key packages), `RemoteSignerSession.CLIENT_NAME = "Giza"` and `CLIENT_URL = "https://giza.mobi"` (NIP-46 metadata a signer shows) | 5 constants |
| Plain internal names | WorkManager `giza-background-sync`, preferences `giza_background`, the `giza-grace` background task, NIP-55 preference prefixes `giza-nip55-*`, notification intent actions and extras `mobi.giza.notification.*` | — |
| Build and CI | `rootProject.name = "Giza"`, gradle properties `giza.dmRelays` and `giza.upload.*`, env vars `GIZA_DM_RELAYS`, `GIZA_UPLOAD_*`, `GIZA_E2E_WOK_BIN`, `branches: [giza]` in `ci.yml`, `.gitea/…/material-design-conformance.yml` and `civilist-pr-quorum.yml`, the `m3Audit` `uiSources` path, `UI=` in the `docs/scripts` tools, `MASTER` in `app-icons.py`, `civil-ist/giza-kmp` in four `.github/scripts` test fixtures | — |
| Brand | `docs/brand/giza-sphinx.svg`, Android's three launcher drawables and five mipmap densities, iOS `AppIcon-{light,dark,tinted}.png`, `composeApp/desktop-icons/`, `compose-multiplatform.xml` (the in-app logo, drawn in every QR code) | — |
| Prose | `README.md`, `CLAUDE.md`, `docs/README.md`, 69 documents under `docs/` | — |

### What does not carry the name, and stays

Every name the Bennu fork kept stays kept, for the reasons it gave. This fork adds the Giza ones
that turned out to be protocol.

| name | why it stays |
|---|---|
| the ten `mantra/…` tags (`chilldkg/host-key`, `shared-key/tweak`, `inbox-key/host-key`, `threshold-ecdh/dleq{,-nonce}`, `confederation/{attestation,ceremony,session-seed,host-key}`, `stored-secret/id`) and `MARMOT_ADMIN_GROUP_PATH` | Hash inputs. Renaming one derives different keys from the same seed and cuts civil.ist off from every Giza and Bennu peer. `ForkCompatibilityTest` already pins them. |
| `giza-approval`, `giza-approval-{choices,reason,command,expires,reply}`, `giza-notice` (`AgentApprovals`, `AgentNotices`) | Tag names on events other clients and `giza-agent-bridge` write and read. A civil.ist member has to see a Giza member's agent approvals and answer a Giza-built bridge. Renaming them is a protocol change, which needs both apps and the bridge to read both spellings first. |
| Hermes `platform = "giza"` (`HermesProfileModels`, `HermesProvisioningClient`, three comparisons in `HermesProfilesScreen`) | It is sent to `agents.civil.ist` and compared for logic, not shown. Changing it is a change to that service first (D11). |
| at-rest domains: `giza-db-{dek,complete-anchor,state-epoch,secret,anchor}-…`, `giza-aead-v1:`, `giza-frost-signing-state-v1`; key-store aliases `giza_db_*` | Crypto domain separators over data in the app's own sandbox, pinned by tests. A fresh app could rename them, but a renamed domain is a cryptographic change and deserves its own review rather than a ride on a sed (D10). |
| nostr kinds, `RetiredKinds`, `WalletRefusal`, `d`-tag schemes, NIP-17 expiration classes | The protocol. A civil.ist member and a Giza member read each other's events, and a civil.ist member declines a Bennu wallet proposal out loud exactly as Giza does. |
| `wss://ephemeral.mantra.press` and the other relays in `Relays` | Running relays. A civil.ist relay goes beside them (Phase 6), never in their place. |
| Room schema versions and their migrations | civil.ist's history starts as Giza's. Squashing it would cut the fork off from Giza's future migrations (Phase 9). |
| every `bennu`/`Bennu` comment, `brand-audit.sh`'s Bennu rule, `giza-rename.sh` | A cherry-pick from Bennu now takes two hops, and the first still needs them. |
| `docs/giza-*.md` and every other document's history | A decision taken in Giza was taken in Giza. Only source paths and present-tense product statements change. |
| `lightning-kmp-app` | Still in `.gitmodules`. Another repository's names; untouched, as last time. |

## The constraints the plan follows

### 1. Two apps, one device

civil.ist will be installed beside Giza. On Android and iOS the new application and bundle ids
give it its own sandbox, its own key store and its own keychain access group. **The desktop shares
three things by name**, and each one is a way for civil.ist to open, replace or upgrade Giza:

- `APP_DIR_NAME = "giza"` names the directory holding the Room database, the Marmot state and the
  `JvmKeyStore`. Kept, civil.ist opens Giza's profiles with a schema that may differ.
- `windows { upgradeUuid }`. Kept, a civil.ist MSI *upgrades over* an installed Giza.
- `linux { packageName = "giza" }`. Kept, installing civil.ist's `.deb` replaces Giza's package.

The Bennu fork treated the installer names as wording (its Phase 4). Here they move in Phase 2,
with the data directory, because each is a data hazard and not a label.

### 2. A profile is an identity, and moving it is a new device

Moving from Giza means restoring the recovery code or phrase in civil.ist. The `mantra/` tags are
unchanged, so the restore gives the same npub, profile id and DKG host key -- `PhraseKeys` and
`RecoveryCodeKeys` are pinned in `ForkCompatibilityTest` and `RecoveryCodeKeysTest`, and the fork
touches neither. What a restore does not bring is what Giza stored rather than derived: Marmot
leaves, threshold shares, stored secrets, chat history. Groups see a returning device and the usual
re-joining and re-enrolment applies. Running one profile in both apps at once is two devices with
one identity, which the app supports as well as it supports two phones. Nothing here loses money;
the copy (Phase 4) and the release notes (Phase 7) still say it plainly.

### 3. civil.ist and Giza share a network

A group can hold members on both apps, and so can a confederation. Everything exchanged stays as
it is. The `client` tags and NIP-46 metadata change; nothing reads them for logic. The Hermes
`platform` value *is* read for logic and stays (D11). Strings that check something both apps do
-- "%1$s hasn't set up encrypted messaging yet. … ask them to open Giza." -- are worded so they are
true of a member on either app.

### 4. The rename is a script

civil.ist will want Giza's fixes (D1). Every Giza commit after the fork touches files that, in
civil.ist, live under another path, import another `Res` and name other classes. The mechanical
rename is a re-runnable script, `docs/scripts/civilist-rename.sh`, and a fix from Giza becomes
*cherry-pick, re-run, resolve what is left*. The commit in Phase 3 is the script's output.

### 5. No audit passes by accident

`m3Audit`'s `uiSources`, `UI=` in the `docs/scripts` tools, and `MASTER` in `app-icons.py` read
hard-coded paths. If a path moves and the reader does not, the M3 budgets count zero and pass,
and the icon generator renders the old mark. Each phase that moves files records the audit report
before and after; they must match line for line.

### 6. What stays spelled Giza is marked where it stands

Last time the kept names lived in an allowlist inside `brand-audit.sh`, and the list was wrong
twice before it was right. This time each kept `giza` string carries its reason on the line above,
the way a hardcoded colour does:

```kotlin
// brand-exempt: tag name Giza peers and giza-agent-bridge read (docs/civilist-fork.md)
const val TAG_APPROVAL = "giza-approval"
```

The guard (Phase 6) fails on `giza` outside a comment unless the line above says why. A merge
that brings a new Giza string in fails the build; a new protocol string is exempted on purpose,
in review, at the site.

## Decisions

| | decision | the plan assumes | if not |
|---|---|---|---|
| D1 | Does Giza carry on beside civil.ist? | **Yes.** Giza stays at `civil-ist/giza-kmp` (and `code.sigidli.com/giza.mobi/giza-kmp`); civil.ist is a new repository, `civil-ist/civilist-kmp`, created from Giza's full history, with a `giza` remote. It follows Giza by cherry-pick (Phase 9) | If civil.ist replaces Giza, rename the repository in place, drop Phase 9, and Giza users reinstall and restore (constraint 2) — no store moves an app id |
| D2 | One network? | **Yes**: the second table stays | A protocol fork is its own project with its own derivation tags |
| D3 | Reverse-DNS | **`ist.civil`**: `ist.civil.compose`, `.android`, `.desktop`, `.bridge`, `.marmot.core`; `Res` pinned at `ist.civil.compose.resources`; Android `ist.civil.android`; iOS exactly `ist.civil.ios` (and `ist.civil.ios.uitests`); desktop macOS `bundleID = "ist.civil.desktop"` | — |
| D4 | How the name is spelled where | **Three forms.** Read by a person: `civil.ist`, always lowercase, even at the start of a sentence — it is the brand's spelling, the way a proper noun keeps its capitals. In code: `Civilist` (`CivilistDatabase`, `CivilistTheme`). On a file system or a package manager: `Civilist` for product bundles (`Civilist.app`, `PRODUCT_NAME`, desktop `packageName`), `civilist` for slugs (data directory, Linux package, module directories, gradle properties). A display label is set separately where the platform allows: Android `app_name`, iOS `CFBundleDisplayName`, the desktop window title | Use `civil.ist` for bundle names too. macOS would then show `civil.ist.app`, and Finder with extensions hidden treats `.ist` as one: the dock reads `civil` |
| D5 | Apple team | **The team whose legal name should appear as seller.** The App Store shows it under the app. If civil.ist is to be its own seller, a new team, App IDs, provisioning and a new `TEAM_ID` in `Config.xcconfig` | The same team, `ZK3TQ662GB`: fewer steps, and the seller name is Giza's |
| D6 | Version numbers | **Restart**: `versionCode = 1`, `versionName = "0.1.0"`, `MARKETING_VERSION=0.1.0`, `CURRENT_PROJECT_VERSION=1`. Desktop `packageVersion` stays `1.0.0` (jpackage refuses major 0) | Continue Giza's numbers. Costs nothing, says nothing |
| D7 | Copyright | **Unchanged**, GPL-3.0-or-later as a derivative. civil.ist adds its own line for new work | — |
| D8 | Module directories | **Renamed**: `civilist-agent-bridge`, `civilist-marmot-core`, `projects.civilistMarmotCore`. They appear in every CI log and every build command | Keep the directories, rename only packages. Fewer paths to move in Phase 9, and a `giza-` directory in a civil.ist build forever |
| D9 | Palette | **Re-seed from `#2563EB`.** All six schemes regenerated; `bluePill` revisited, because a blue primary and a blue pill collide; `ColorSchemeContrastTest` decides | Keep Giza's black. Phase 5 becomes an asset drop, and the icon is the only blue in the app |
| D10 | At-rest domains and key-store aliases | **Keep**, each marked `brand-exempt` | Rename to `civilist-…` in their own commit, with the tests that pin them updated by hand and reviewed as crypto. Safe only because civil.ist has no install to read old data |
| D11 | Hermes `platform` | **Keep `"giza"`** until `agents.civil.ist` accepts `"civilist"`; then send `"civilist"` and compare against both | Change it now, and coordinate a server release with the app's first build |
| D12 | Plain internal names (worker, preferences, task names, NIP-55 prefixes, notification actions, the `.experimental` property) | **Rename.** They are names, not domains, there is no install to migrate, and each kept one would need an exemption. The notification actions move with the package anyway | Keep and exempt each |
| D13 | Icon master | **A vector from the designer**, committed as `docs/brand/civilist-braces.svg` | Trace the committed PNG (`potrace` on the white channel) and commit the trace. Two flat colours trace well, but the curves will not be the designer's |

## Phase 0 — accounts, names and a baseline

No code changes. This phase gathers what later phases would otherwise stop for.

1. **Domain.** `civil.ist` is in use already (`agents.civil.ist`). Confirm control of the apex for
   the privacy policy, `RemoteSignerSession.CLIENT_URL`, a relay, and any later App Links or
   associated domains.
2. **Repository** (D1). `civil-ist/civilist-kmp`, default branch `civilist`. Its ruleset mirrors
   `Protect giza` as `Protect civilist`, including `dismiss_stale_reviews_on_push`. Decide whether
   `CIVILIST_REVIEW_GROUP_PUBKEY` stays the same governed group — nothing in the fork stops it.
3. **Stores.** Reserve `ist.civil.android` in the Play Console. Register `ist.civil.ios` and
   `ist.civil.ios.uitests` under the D5 team, with Background Modes for the two BGTask ids.
   Create the App Store Connect record.
4. **Signing.** A new Android upload key, never Giza's (a shared key is how two Android apps are
   allowed to share data). Kept outside the repository.
5. **Artwork.** The vector master (D13), the two colours, and for D9 a yes or no on the palette.
   Measured from the committed PNG, for whoever composes the platforms:
   - the braces' bounding box is x 279–745, y 299–725: 466 × 426, centred exactly on (512, 512);
   - the farthest white pixel is 233 px from the centre — the horizontal points. Android's
     adaptive safe circle is 313 px in a 1024 canvas, so **the designer's 1:1 composition fits
     Android with 26% to spare**. Unlike the sphinx, one scale can serve every platform;
   - the art is white on an opaque `#2563EB` square. There is no transparency in the file.
6. **Baseline.** On the fork's first commit, record:
   - `./gradlew :composeApp:m3Audit`, the whole report;
   - `./gradlew :composeApp:jvmTest :giza-agent-bridge:test`, run/failed/skipped for each;
   - `docs/scripts/brand-audit.sh` and `docs/scripts/wallet-audit.sh`, both clean;
   - `git grep -ic giza`, the inventory Phase 6 reduces to exempt sites.

## Phase 1 — the fork

1. Create `civil-ist/civilist-kmp` from Giza's **full** history. The documents cite commits by
   hash, and blame across Phase 3 needs the history behind it.
2. Remotes: `origin` → civil.ist, `giza` → `civil-ist/giza-kmp` (Phase 9). `bennu` stays if a
   clone has it.
3. `civilist` at the fork commit, made default.
4. CI: `branches: [civilist]` in `ci.yml`, `.gitea/workflows/material-design-conformance.yml`,
   and `civilist-pr-quorum.yml` (its trigger, its `default_branch` checkouts and the comments
   that name `giza`). The four `.github/scripts` test fixtures that name `civil-ist/giza-kmp`
   name the new repository; `test_sync_pr_check.js`'s `base: { ref: 'giza' }` becomes `civilist`.
5. One line under the README's title: *civil.ist is a fork of
   [Giza](https://github.com/civil-ist/giza-kmp).* Phase 6 rewrites the rest.

**Done when** a fresh clone with submodules runs `./gradlew :composeApp:compileDebugKotlinAndroid`,
CI runs on `civilist`, and the quorum workflow passes a test PR.

## Phase 2 — civil.ist stops being able to open, replace or upgrade Giza

The smallest change that removes the largest hazard (constraint 1). Before any rename, so it is
tested alone.

1. **Desktop data.** `APP_DIR_NAME = "civilist"` in `PlatformContext.jvm.kt`, with its comment
   rewritten: the name differs *because* two apps exist, and changing it again is a migration.
   `AppDirJvmTest` asserts `civilist` on every OS branch.
2. **Desktop installers.** A new `windows { upgradeUuid }`, generated once and committed with the
   comment that it must never change; `linux { packageName = "civilist" }`; and an explicit
   `macOS { bundleID = "ist.civil.desktop" }`, so the two `.app`s never share preferences.
3. **Android.** `applicationId = "ist.civil.android"`. `namespace` waits for Phase 3, which moves
   `R` and `BuildConfig` with the sources; the comment says the two differ for one commit.
4. **iOS.** `PRODUCT_BUNDLE_IDENTIFIER=ist.civil.ios`, the UI-test target's to
   `ist.civil.ios.uitests`, and `TEAM_ID` per D5.

**Done when** `AppDirJvmTest` passes, and by hand: Giza and civil.ist installed side by side on one
Android phone and one desktop (the MSI and `.deb` included), each with its own profile, neither
showing or replacing the other.

## Phase 3 — the move: packages, modules, classes and `Res`

One script, `docs/scripts/civilist-rename.sh`, modelled on `giza-rename.sh`: idempotent, a no-op on
a renamed tree, and it never rewrites the documents that name the old spellings on purpose
(`docs/giza-*.md`, this one, `giza-rename.sh`, itself). Two commits.

**3a — paths only.** `git mv`:
- all twelve `kotlin/mobi/giza/` directories → `kotlin/ist/civil/` (list them from the inventory,
  not from `giza-rename.sh`, which knew six). The subdirectories keep their names:
  `ist.civil.compose`, `.android`, `.desktop`, `.bridge`, `.marmot.core`;
- the module directories (D8);
- the files named for an identifier (`GizaDatabase.kt` → `CivilistDatabase.kt`, …);
- `composeApp/schemas/mobi.giza.compose.database.GizaDatabase/` →
  `ist.civil.compose.database.CivilistDatabase/`, all 65, in the same commit as the class rename
  so the schemas move once.

It does not compile, and it is still worth its own commit: every file is a 100% rename, so blame
and `--follow` go through it, and review is "it only moves".

**3b — contents**, in this order:
1. `mobi.giza.` → `ist.civil.` and `mobi/giza/` → `ist/civil/` outside `lightning-kmp-app/` and
   the protected documents. This one pattern carries packages, imports, the `Res` package
   (1,581 references) and `packageOfResClass`, both `namespace`s, the manifest's components,
   `mainClass` in both apps, the notification actions and extras, `m3Audit`'s `uiSources`,
   `UI=` in `docs/scripts`, source links in `docs/*.md`, and the BGTask ids — **in `Info.plist`
   and `iOSApp.swift` together**, because iOS refuses to schedule a task id the plist does not
   list, and nothing on Linux would notice the mismatch.
2. The identifiers, whole words, longest first: `GizaDatabaseConstructor` and
   `GizaDatabaseJvmTest` before `GizaDatabase`; `GizaRuntimeJvmTest` before `GizaRuntime`;
   `gizaRuntime`, `gizaGlobal`, `gizaPlatformContext` separately from their capitalised forms;
   `NotYetOnGiza` → `NotYetOnCivilist`; `defaultGizaDir` → `defaultCivilistDir`; the log tags
   `"GizaConverters"`, `"GizaNavHost"`, `"GizaSecVal"` follow their classes.
3. `settings.gradle.kts`: `rootProject.name = "Civilist"` and the module includes;
   `projects.gizaMarmotCore` → `projects.civilistMarmotCore`; CI paths to the bridge module and
   its test report.
4. `namespace` and `applicationId` agree again, and the comment says so.

Never touched: string values (Phase 4), the second table's names, `bennu` anywhere, `fr.acinq.*`,
commit hashes quoted in documents.

**Done when:**
- `./gradlew :composeApp:compileDebugKotlinAndroid :composeApp:jvmTest :civilist-agent-bridge:test`
  passes at the Phase 0 counts, with `CivilistDatabaseJvmTest` and the migration tests that load the
  schema directory by class name among them;
- `./gradlew :composeApp:m3Audit` matches the Phase 0 report line for line;
- `git grep -n 'mobi\.giza\|mobi/giza'` finds only the protected documents;
- `git diff -M --stat <fork commit>` shows renames, not deletes and adds;
- on a Mac: `./gradlew :composeApp:linkDebugFrameworkIosSimulatorArm64` and an Xcode build.
  Linux compiles none of `iosMain` or `iosTest`.

Land it when no other branch is open against `civilist`. There are dozens of `claude/*` branches
in a working clone today; any one meant for civil.ist has to come across with the Phase 9
procedure.

## Phase 4 — what a person reads, and what goes on the wire

1. **Strings.** The 34 lines in `composeResources/values/strings.xml`: `app_name` and the brand
   key's value become `civil.ist`; the key `giza` becomes `civilist`;
   `giza_will_delete_the_nsec_for_s_from_this` becomes `civilist_will_…`. Read each sentence again
   with a lowercase name at its start (D4) — "civil.ist broadcasts what you publish…" — and
   reword where it reads as a typo. The two that tell a person to "open Giza" say what is true of
   either app. The header comment ("Both now say "Giza"") and Android's `res/values/strings.xml`
   follow. `StringCatalogueJvmTest` and the title-case audit are unaffected by lowercase; check
   both anyway.
2. **Moving-in copy.** Where a code or phrase is restored, one sentence for constraint 2: groups
   see a returning device, and the profile should be stopped in Giza or kept knowingly as two.
   New string, sentence case, in the catalogue.
3. **Desktop.** `PlatformNotifier.appName` from the catalogue; `nativeDistributions.packageName =
   "Civilist"` (D4); `giza.{icns,png,ico}` paths wait for Phase 5's files; `-Dgiza.experimental`
   → `-Dcivilist.experimental`.
4. **iOS.** `PRODUCT_NAME=Civilist`, `Giza.app` → `Civilist.app` in `project.pbxproj` (three
   places), and `CFBundleDisplayName = civil.ist` added to `Info.plist`, which has none today.
5. **The wire, display only.** `UserAgent.APP_NAME` and `CLIENT_NAME` → `"civil.ist"`;
   `DatabaseMarmotRepository.CLIENT_NAME` → `"civilist"` (lowercase, as Giza's and Bennu's are);
   `RemoteSignerSession.CLIENT_NAME` → `"civil.ist"` and `CLIENT_URL` → `"https://civil.ist"`.
6. **Plain internal names** (D12): `giza-background-sync`, `giza_background`, `giza-grace`,
   `giza-nip55-{login,sign}-` → their `civilist` forms.
7. **Exemptions** (constraint 6): a `brand-exempt:` comment over every name in the second table
   that keeps `giza` — `AgentApprovals`, `AgentNotices`, the Hermes `platform` sites, and per D10
   the domain and alias constants. The emoji catalogue's `"giza"` keyword for 🏛️ is brand, not
   architecture: replace it with `"civic"`.
8. **History comments.** The rebrand-history comments (`HomeScreen.kt:170` and the ones that guard
   `mantra/`) gain the fifth step, "…Bennu to Giza, and Giza to civil.ist, each as a fork". They
   exist to stop the next person renaming a tag, and only do while accurate.
9. **Tests that read text.** Found by running them, not by searching.

**Done when** `:composeApp:jvmTest` passes, `m3Audit` is unchanged, and `git grep -iw giza --
composeApp iosApp civilist-*` finds only comments and exempted lines.

## Phase 5 — brand assets

Can run beside Phases 3 and 4 once D13's master exists. Touches only icon files and, under D9,
`ui/theme/`.

1. **Master.** `docs/brand/civilist-braces.svg`, the braces alone, transparent elsewhere. Keep
   `civilist-braces-1024.png` as the reference composition. `giza-sphinx.svg` stays, for Giza's
   history.
2. **Generator.** `docs/scripts/app-icons.py` gets the master, `FOREGROUND = '#FFFFFF'` and
   `BACKGROUND = '#2563EB'` as its constants and writes `civilist.*`. Extend it to write Android's
   three layers from the same path, so all platforms come from one file — the sphinx's Android
   layers predate the generator and were hand-made. At 1:1 the braces sit inside the safe circle
   (Phase 0), so Android uses the designer's scale.
3. **Android.** `ic_launcher_foreground` (white braces), `ic_launcher_background` (`#2563EB`),
   `ic_launcher_monochrome` (the braces, for themed icons on 13+), and the `mipmap-*` densities.
4. **iOS.** Light: white braces on `#2563EB`, opaque, no alpha channel (iOS rejects one; see
   [giza-app-icon.md](./giza-app-icon.md)). Dark: the braces in the dark scheme's primary on
   transparent, so the icon stays recognisably blue. Tinted: grayscale braces on black.
5. **Desktop.** `.icns` on the Big Sur plate (824 px, radius 185, as `giza-app-icon.md` I3),
   `.ico`, `.png`, and the window icon.
6. **In-app logo.** `compose-multiplatform.xml` becomes the braces on a blue plate. It is drawn in
   the middle of every QR code (`QRCodeView`); a camera must still read the codes.
7. **Palette** (D9). A new seed, `#2563EB`, through the Material Theme Builder into all six
   schemes in `ui/theme/Color.kt`; `bluePill` and `redPill` re-chosen against the new primary in
   all six. `ColorSchemeContrastTest` passes, not the eye. Every screenshot in the documents is
   now stale; say so where it matters rather than retaking them all.

**Done when** launcher, home screen, app switcher, dock and installer show the braces on every
platform; `ColorSchemeContrastTest` passes; a phone camera reads a QR code from the app.

## Phase 6 — tooling, documents and the guard

1. **The guard.** `brand-audit.sh` gains a second rule beside Bennu's: `giza` in `composeApp`,
   `iosApp`, both modules and the gradle scripts fails unless it is in a comment or under a
   `brand-exempt:` line (constraint 6). Both rules run in `check` and in CI.
2. **The rename script.** `civilist-rename.sh` documented beside `giza-rename.sh`; a Bennu fix now
   runs both, in order.
3. **Build names.** `giza.dmRelays`, `giza.upload.*` → `civilist.*`; `GIZA_DM_RELAYS`,
   `GIZA_UPLOAD_*`, `GIZA_E2E_WOK_BIN` → `CIVILIST_*`, in `build.gradle.kts`, CI and anyone's
   `local.properties`.
4. **README.** What civil.ist is, the Phase 1 fork line, the licence with D7.
5. **`CLAUDE.md`.** "The app is Giza; Bennu is only protocol" becomes "The app is civil.ist; Giza
   and Bennu are only protocol", with the D4 spellings, the exempt marker and an example of a kept
   `giza-approval` tag. The sections on wallets and disappearing messages stand as they are.
6. **`docs/`.** `docs/README.md`'s title and introduction, and this document in its index.
   Present-tense statements naming the product ("Giza broadcasts…") change; history does not.
7. **A relay.** If `wss://relay.civil.ist` is stood up, it goes into `Relays` beside
   `ephemeral.mantra.press`. A group spanning both apps needs a relay they share.

## Phase 7 — release identity

1. **Android.** The `upload` signing config reads `civilist.upload.*`; enrol in Play App Signing;
   D6's versions.
2. **iOS.** Provisioning for both ids under the D5 team, BGTask capability, archive, TestFlight.
3. **Desktop.** `.dmg`, `.msi`, `.deb` on their own hosts; each installs beside Giza's.
4. **Listings.** Name, description, screenshots after Phase 5, privacy policy at `civil.ist`. The
   data-collection answers are Giza's.
5. **Release notes.** *Moving from Giza? Restore your recovery code in civil.ist. Your groups will
   see you return as a new device. Keep using Giza only if you mean to be in both.*

## Phase 8 — the two apps together

| check | how | passes when |
|---|---|---|
| side by side, mobile | Giza and civil.ist on one Android phone and one iPhone | each shows only its own profiles; Giza's notifications and background sync are unaffected by civil.ist's |
| side by side, desktop | both on Linux, macOS and Windows | two data directories (`giza`, `civilist`), two key stores, two installed packages; neither installer touched the other |
| a profile carried across | restore a Giza test recovery code in civil.ist | same npub and profile id; `ForkCompatibilityTest` and `RecoveryCodeKeysTest` already pin both through the derivation functions, and pass unchanged |
| a mixed group | a Giza and a civil.ist member create a group, chat, react, and run a key ceremony with a third on either app | the ceremony completes; FROST signs with signers on both; disappearing messages expire on both |
| a mixed confederation and stored secret | as above, one level up | proposals, attestations and secret shares cross apps both ways |
| agents | a Giza-built `giza-agent-bridge` sends a `giza-approval` to a civil.ist client, and a civil.ist bridge to Giza | each app shows and answers the other's approvals |
| Hermes | provision a profile from civil.ist against `agents.civil.ist` | provisioning and the bridge-connected badge behave as in Giza (D11) |
| the `client` tags | inspect a kind:30443 and a relay list | `["client","civilist"]` and `["client","civil.ist"]` |
| governance | a PR to `civilist` approved by the governed group, with members on either app | `civilist-pr-quorum` passes |

## Phase 9 — following Giza (superseded)

civil.ist followed Giza by cherry-pick and `civilist-rename.sh` until it adopted the library. It
added no Room schema version of its own while it did, which is why Phase 10 could open its
databases through the library's migrations: civil.ist's schemas 65 to 72 are Giza's, identity hash
for identity hash. A fix now goes into giza-kmp, and civil.ist takes it by moving the submodule.

## Phase 10 — civil.ist on the Giza library

giza-kmp's `docs/giza-library.md`, Phase 7, by the submodule route of its
`docs/library/adopting.md`.

1. **The library.** `giza-kmp` is a submodule pinned to a commit of its `giza` branch, with its
   own submodules (`lightning-kmp-app`, `libtorrent-kmp`); civil.ist's own copies of those two
   went. `settings.gradle.kts` keeps the Magpie block, unchanged, and `includeBuild("giza-kmp")`
   substitutes `mobi.giza:giza-core` and `mobi.giza:giza-ui` with its projects. `gradle/magpie.lock`
   and `gradle/libs.versions.toml` are the submodule's, checked by `library-sync-audit.sh`.
2. **What went.** All of `composeApp` the library owns -- about 1,560 Kotlin files and 356,000
   lines, the Room schemas, the string catalogue -- and `civilist-marmot-core`, which giza-kmp's
   `giza-marmot-core` replaces. `civilist-agent-bridge` had already gone (`49b34255`). Scripts:
   `civilist-rename.sh`, `giza-rename.sh`, the M3 audit and its tools, `wallet-audit.sh`,
   `marmot-kmp-imports.sh`, `magpie-lock-audit.sh`, `recovery-code-keys.py`; giza-kmp holds each.
3. **What stayed.** civil.ist's own feature, the register of assets (`docs/asset-management.md`),
   as host code -- below. The identicon avatars became the library's: giza-ui draws them for every
   host since #171, from the same generator byte for byte. The launchers, rebuilt on giza-kmp's own: `CivilistApplication`, `MainActivity`,
   the desktop `Main.kt`, iOS's `MainViewController.kt`; the manifest's application and activity
   (the engine's permissions, receiver and service merge in from giza-core's), the icons,
   `app_name`, backups off; the desktop icons and installers; the release configuration.
4. **`CivilistHost`.** The `GizaHost` with the constants of Phases 2 and 4: `civil.ist` as name,
   `client` tag and NIP-46 name, `civilist` as KeyPackage client and desktop directory,
   `https://civil.ist` as NIP-46 URL. Each launcher builds `CivilistApp`, which hands it to
   `GizaRuntime` with `ComposePresentationServices` and civil.ist's extensions; Android's
   `PlatformContext` carries `ic_launcher_monochrome`.
5. **The register of assets, as host code.** Its files keep their `ist.civil.compose.*` packages and
   `CivilistProductDatabase` (`civilist-product.db`, its own DEK) is unchanged. It reaches the library
   through giza-kmp's host seams, most from #171 (`e438efd5`):
   - `HostKind(localOnly = true)`: civil.ist declares kind 30450, and the library's own send paths --
     the EVENT frame builder, the relay pool, both gift-wrap senders, the NIP-17 and Marmot senders,
     a group signing proposal -- refuse it (`HostExtensions.current.refuseLocalOnly`). Before, those
     refusals were patched into civil.ist's copy.
   - `GizaExtensions(lifecycle = HostLifecycleHooks)`: the register is told, durably and in order,
     when a profile is forgotten or the device wiped (`ProductLifecycleHooks`).
   - `GizaUiExtensions(profileActions)`: the register's row on the profile screen, `requiresSigning`
     so only where the profile can sign; its routes go in through `destinations`.
   - `HostDatabaseKeyFiles`: the at-rest key-file primitives `aux.db`'s key uses, public, so the
     product DEK keeps exactly that protection without a copy of the code. It came in #174, which
     also has a host seal only under the library's wrapping key and refuses the library's file names;
     civil.ist seals under `KEY_NO_AUTH` and names its files `civilist-product-*`.
   - `GizaUiExtensions(qrLogo)` (#173): civil.ist's braces in the middle of its QR codes
     (`CivilistQrLogo`), as before the adoption.
   - `GizaHost(legacyNames)` (#183): the on-disk names 0.1.x spelled `civilist`, below.
   Its strings are civil.ist's own catalogue (`ist.civil.app.resources`), and `asset-audit.sh` is back,
   widened to the library's network packages.
   The submodule pins `giza` at `84ee204e`, the merge of #183.
6. **Colours.** Phase 5's six schemes, unchanged, as `CivilistColorSchemes`, passed to `GizaApp`
   through `GizaUiExtensions` and to the desktop passphrase gate's `GizaTheme`.
7. **The database.** `CivilistDatabaseUpgradeJvmTest` builds a v65 `aux.db` from civil.ist's own
   exported schema, opens it through the library's `getRoomDatabase` and checks it reaches the
   library's current schema with its rows; a second test pins civil.ist's 65 and 72 to the
   library's identity hashes.
8. **iOS.** The Swift side builds the runtime at launch (`civilistRuntime()`), as Giza's does.
9. **DM relays.** `CivilistHost.dmRelayEnvVar = "CIVILIST_DM_RELAYS"` (#171) keeps Phase 6's override:
   the environment on the desktop, the `Info.plist` key on iOS, and on Android the build's
   `-Pcivilist.dmRelays` / `CIVILIST_DM_RELAYS`, passed as `dmRelayOverrides` from `BuildConfig`.

**What moved on disk.** Phase 4 step 6 renamed internal names that the library spells Giza's way.
`CivilistHost.legacyNames` (`CivilistLegacyNames`, through giza-kmp #183's `HostLegacyNames`) names
0.1.x's spellings, and the library honours them on an install upgraded over 0.1.x:

- the desktop app takes 0.1.x's `.civilist-profile.lock` as well as `.giza-profile.lock`, so it and a
  0.1.x process still running on the directory exclude each other (`Main.kt` passes the names to
  `DesktopProfileLock.acquire`);
- `aux.db`'s `__civilist_wal_scrub__` marker counts as an owed scrub, cleared only after the
  verified scrub succeeds;
- `aux.db`'s `__civilist_revoked_link_preview__` tombstones keep their broadcasts from being
  rescheduled, registered or sent. They are read where they are, never moved or deleted;
- the stay-connected choice (`civilist_background` preferences) is copied once into the library's;
- the periodic sync re-registers as `giza-background-sync`, and `CivilistApplication` cancels the
  old `civilist-background-sync` entry, whose worker class no longer exists, at every launch.

The placeholder-profile anchor hashes `giza:` rather than `civilist:`, and is left so: profiles are
keyed by public key, so no duplicate placeholder can come of it, and the library re-anchors a stale
one. What is left is one unread synthetic event per owner. None of these loses a profile, a key or a
group. The `aux.db` markers live in `MarmotDeviceGroupBlob`, which arrived at schema 67, so only an
install of a civil.ist build at 67 to 72 can hold them; a 0.1.0 install at 65 has none.
`CivilistHostJvmTest` pins each name. The desktop app and the UI driver both lock through
`lockCivilistProfile`, and `DesktopLegacyLockJvmTest` runs a 0.1.x-style lock holder in a JVM of its
own and checks each refuses to start beside the other, in either order, on the driver's `--data-dir` too; `CivilistDatabaseUpgradeJvmTest`
carries both markers from a v72 `aux.db` through the library's migrations under civil.ist's owners.
What the library does with the markers is giza-kmp's `HostLegacyMarkersJvmTest`.

**iOS** was last built on a Mac at `ecefcc66` (giza-kmp `57223c5d`), before the bumps to `bc0b9563` and `84ee204e`, and not since: `linkDebugFrameworkIosArm64` and an
unsigned `xcodebuild` of `Civilist.app` both succeed. On a cold checkout with Xcode 26.5, link the
framework before `xcodebuild`, or the nested build of the crypto and secp256k1 natives crashes
`SWBBuildService`.

**Not verified here:** an Android install over civil.ist 0.1.0 with real profiles; a civil.ist and a
Giza member exchanging a file over WebTorrent.

## Order, and what can run in parallel

| phase | needs | can run beside |
|---|---|---|
| 0 | — | — |
| 1 | 0 | 5, 7's store work |
| 2 | 1 | 5, 7's store work |
| 3 | 2 | 5 (unless D9 re-seeds), 7's store work |
| 4 | 3 | 5 |
| 5 | 0's artwork | 1–4; after 3 if D9 re-seeds, since both touch `ui/theme/` |
| 6 | 4 | 5 |
| 7 | 0 for the stores; 5 and 6 for builds | — |
| 8 | 7's builds | — |
| 9 | 6 (the guard), then ongoing | everything after |

Phases 2, 3 and 4 land in order, one change each. Phase 3 conflicts with every open branch; land it
on a quiet day.

## What this does not do

- Move Giza users. No store can; they restore (constraint 2).
- Change the protocol. `mantra/`, `giza-approval*`, `giza-notice` and the kinds stay. A
  civil.ist-only network needs new tags and its own plan.
- Rename the at-rest domains (D10) or the Hermes platform (D11) by default.
- Touch `lightning-kmp-app`.
- Stand up a relay. Phase 6 says where one goes.

## Risks and open questions

- **A lowercase, dotted name.** `civil.ist` at the start of a sentence, as a file name, and in a
  screen reader ("civil dot ist"?). D4 keeps the dot out of file systems; the screen-reader
  pronunciation is worth a `contentDescription` decision before Phase 4 — it is the first thing
  TalkBack says on launch.
- **Protocol tags spelled `giza-`.** Every new agent feature in Giza will add more. If civil.ist
  becomes the main line, a neutral rename (`agent-approval`, read in both spellings for a release
  before writing the new one) is a protocol migration worth planning on its own.
- **Hermes coupling** (D11). The server's handling of `platform` is outside this repository; check
  it before Phase 4, not during Phase 8.
- **The palette** (D9) turns Phase 5 from an asset drop into a contrast exercise across six
  schemes, and dates every screenshot in `docs/`.
- **Open branches.** A clone of Giza holds dozens of `claude/*` branches. Any that should land in
  civil.ist rather than Giza should land in Giza first and come across by Phase 9.
- **iOS is unbuilt on Linux.** Every iOS statement here was read from `Config.xcconfig`,
  `project.pbxproj`, `Info.plist` and `iOSApp.swift`. Phase 3's Mac build is where it is checked,
  and the BGTask ids are the likeliest thing to be wrong.
- **Two-hop Bennu fixes.** A Bennu fix now crosses `giza-rename.sh` and then
  `civilist-rename.sh`. In practice it will be taken into Giza first; say so in Phase 6's
  documentation rather than supporting a direct path.
