# civil.ist on the Giza library

civil.ist's engine and screens are giza-kmp's, built as a library from the `giza-kmp` submodule
(giza-kmp's `docs/giza-library.md`, Phase 7; `docs/library/adopting.md`). This repository is the
app around them: who it is, what colour it is, how each platform starts it, and how it ships.
[docs/civilist-fork.md](docs/civilist-fork.md) records how civil.ist was forked and then adopted.

## What lives here, and what does not

`composeApp` holds only app code:

- `ist/civil/app/CivilistHost.kt` -- the `GizaHost`, and `CivilistUi`, the `GizaUiExtensions`;
- `ist/civil/app/theme/` -- the six blue schemes and the brand pair, as `GizaColorSchemes`;
- the launchers: `CivilistApplication` and `MainActivity`, the desktop `Main.kt`, iOS's
  `MainViewController.kt`;
- the manifest's application and activity, the icons, `app_name`, the desktop packaging and the
  release configuration.

Everything else -- a screen, a string in the catalogue, a repository, a migration, a protocol
rule -- is the library's. Change it in giza-kmp, on a branch from `giza`, and move the submodule
here once it has merged. Never copy library code into `composeApp` to change it: that is the
fork this layout ended. A sentence of the library's that reads wrong for civil.ist is a library
bug; the library takes the app's name from `GizaHost`, never spells one.

A library change that would break civil.ist fails giza-kmp's canary job, which builds this
repository against each giza-kmp PR, before civil.ist ever bumps.

## Who civil.ist is does not move

```kotlin
val CivilistHost = GizaHost(
    appName = "civil.ist",
    clientTag = "civil.ist",          // was UserAgent.CLIENT_NAME
    keyPackageClientName = "civilist", // was DatabaseMarmotRepository.CLIENT_NAME
    remoteSignerClientName = "civil.ist",
    remoteSignerClientUrl = "https://civil.ist",
    desktopDataDirName = "civilist",   // every desktop install lives here: never change it
)
```

Each value is the constant the standalone app shipped with, pinned in `CivilistHostJvmTest`. So are
`applicationId = "ist.civil.android"`, the iOS bundle id `ist.civil.ios`, the BGTask ids
`ist.civil.refresh`/`ist.civil.sync`, the desktop `bundleID`, Linux package name and Windows
`upgradeUuid`. Changing one strands installs or lets civil.ist open, replace or upgrade Giza.

Android backups stay off: `allowBackup="false"` and data-extraction rules that exclude everything.
`aux.db` holds FROST shares, and a copied share cannot be rotated away from.

## The database is the library's

civil.ist's `aux.db` is Giza's lineage: Room schema 65 at civil.ist 0.1.0, kept 1:1 with Giza's
through 72. Room reads neither the class name nor the package, and the file name and the at-rest
key aliases (`giza_db_*`) never changed, so the library's own migrations carry an install forward.
`CivilistDatabaseUpgradeJvmTest` builds a v65 `aux.db` from civil.ist's exported schema and opens it
through the library's `getRoomDatabase`; it migrates to whatever schema the submodule is at. Data
of civil.ist's own would go in a database of its own, never in the library's (D4).

## Names

A person reads `civil.ist`, lowercase even at the start of a sentence. Code says `Civilist`
(`CivilistHost`, `CivilistColorSchemes`); a package manager gets `Civilist` for a product bundle and
`civilist` for a slug. The packages are `ist.civil.*`.

Giza is the library's name, so `mobi.giza.*` imports and `GizaRuntime`, `GizaApp`, `GizaTheme` are
fine. A string a person could read never says Giza or Bennu:

```kotlin
GizaApp(navController, runtime, ui = CivilistUi)       // yes, the library's API
Window(title = CivilistHost.appName)                   // yes
Text("Open Giza")                                      // no
```

Where a Giza spelling is protocol -- a key the library reads, say -- mark it:

```xml
<!-- brand-exempt: the key giza-core's Platform.env reads -->
<key>GIZA_DM_RELAYS</key>
```

`./gradlew check` runs `docs/scripts/brand-audit.sh --check`: Bennu anywhere in civil.ist's code
but a comment, Giza in a Kotlin string, a resource, a plist, an Xcode project or Swift outside a
comment or a `brand-exempt:` block.

## Moving the library

```bash
git -C giza-kmp fetch origin giza && git -C giza-kmp checkout origin/giza
```

```bash
git -C giza-kmp submodule update --init --recursive
```

```bash
cp giza-kmp/gradle/magpie.lock giza-kmp/gradle/libs.versions.toml gradle/
```

The toolchain is the library's: Kotlin, Compose Multiplatform and AGP at its catalogue versions, a
Java 21 daemon, and quartz, marmot, mls and crypto at the versions it pins `strictly` through Magpie.
A klib built by one Kotlin does not link under another. `check` runs
`docs/scripts/library-sync-audit.sh --check`, which fails when the lock or the catalogue differs
from the submodule's.

## Engineering rules

- **No feature flags for implemented features.** Features ship always on; user-optional behaviour
  is a user preference, never a build flag.
- **No speculative modules.** `:composeApp` is the only module. The headless agent bridge is
  giza-kmp's `:giza-agent-bridge` and is not duplicated here.
- **Small, reviewable PRs.** A library change and the bump that adopts it are separate PRs in
  separate repositories.
- **Fast, parallel-safe tests.** No wall-clock `delay()`/`Thread.sleep()` in JVM tests; virtual
  time or injected clocks.
- **Concise docs.**

## Checking your work

```bash
./gradlew :composeApp:compileDebugKotlinAndroid :composeApp:jvmTest
```

```bash
./gradlew :giza-kmp:giza-core:jvmTest :giza-kmp:giza-ui:jvmTest
```

```bash
./gradlew :composeApp:assembleDebug check
```

Point Gradle at the SDK with `ANDROID_HOME`. The first build needs the network for Magpie and
compiles libtorrent's natives from source for every Android ABI.
