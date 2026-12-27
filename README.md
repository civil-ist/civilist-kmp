# civil.ist

civil.ist is a group chat app where the group can speak as one. Groups talk over
[nostr](https://github.com/nostr-protocol/nips) using the Marmot protocol's MLS encryption. A
group can also run a key ceremony that gives it a threshold key, which no single member holds.
The group uses that key to sign as one: what it decides, who it makes a subgroup of, what it
says about itself, each signed by a quorum of its members. civil.ist keeps no wallet
([docs/giza-wallet-removal.md](docs/giza-wallet-removal.md)).

It is a Kotlin Multiplatform app with a Compose Multiplatform UI, built for Android, iOS and
desktop (JVM). Its engine and screens are [giza-kmp](https://github.com/civil-ist/giza-kmp)'s,
built as a library from the `giza-kmp` submodule; this repository holds what makes the app
civil.ist: its name, its colours, its launchers and its release identity.

## civil.ist, Giza and Bennu

civil.ist began as a fork of [Giza](https://github.com/civil-ist/giza-kmp), which is a fork of
[Bennu](https://code.sigidli.com/machankura/bennu-kmp), and all three still speak the same
protocol. It no longer carries its own copy of Giza's code: Giza's code became a library
(giza-kmp's `docs/giza-library.md`), meant for Giza, civil.ist, Curare and Mantra alike, and
civil.ist is the first to adopt it. A group can have members on any of them, and a Giza or Bennu recovery code or phrase
restored in civil.ist opens the same profile; the groups see it as a new device. The apps
install side by side, each with its own data: civil.ist is `ist.civil.android`, `ist.civil.ios`
and, on the desktop, its own data directory and installers.

Bennu keeps wallets; Giza and civil.ist do not. A Bennu member who puts a wallet to a group
civil.ist is in sees civil.ist's members decline to sign for it.
[docs/civilist-fork.md](docs/civilist-fork.md) explains what this fork changed, what it left
alone and why, and [docs/giza-rebrand.md](docs/giza-rebrand.md) the fork before it.

## What it does

- **Group chat.** End-to-end encrypted groups on Marmot, with direct messages between members,
  inside a group or one to one.
- **A key for the group.** A ChillDKG ceremony, run in the chat, gives the group a threshold key.
  Members then approve and sign the group's events with FROST, several at a time if needed.
- **Subgroups.** A group can create subgroups, each with a key of its own, certified by its
  parent's quorum.
- **Profiles.** Create a profile from a recovery phrase, sign in with an existing nsec or a
  phrase, preview one from an npub, or keep several profiles on one device.

The reasoning behind each of these, including the protocol details and the failure modes, is in
[docs/](docs/README.md).

## Building

You need JDK 21 and the Android SDK. iOS builds also need Xcode on macOS.

Gradle's daemon has to run on Java 21. [gradle/gradle-daemon-jvm.properties](gradle/gradle-daemon-jvm.properties)
makes Gradle pick it whatever `java` is on the path. In Android Studio, set Settings → Build,
Execution, Deployment → Build Tools → Gradle → Gradle JDK to 21 as well.

Clone with submodules. The app builds against `giza-kmp` as a composite build, which brings its
own: `libtorrent-kmp`, and `lightning-kmp-app`, which nests builds down to `secp256k1-kmp`:

```bash
git clone --recursive https://github.com/civil-ist/civilist-kmp.git
```

In an existing clone, or in a git worktree, which does not get submodules automatically:

```bash
git submodule update --init --recursive
```

Point Gradle at the Android SDK. `ANDROID_HOME` covers every nested build at once:

```bash
export ANDROID_HOME=$HOME/Android/Sdk
```

The first build compiles libtorrent's natives, OpenSSL and Boost from source for every Android
ABI, and resolves quartz, marmot-kmp, mls-kmp and crypto-kmp through Magpie, so it needs the
network and takes a while.

Then build each target (on Windows, use `gradlew.bat`):

- **Android:** `./gradlew :composeApp:assembleDebug`
- **Desktop:** `./gradlew :composeApp:run`
- **iOS:** open [iosApp](./iosApp) in Xcode and run it from there.

[docs/jvm-target.md](docs/jvm-target.md) explains what the desktop target needed and how it is
packaged.

## Checking your work

```bash
./gradlew :composeApp:compileDebugKotlinAndroid :composeApp:jvmTest
```

```bash
./gradlew :giza-kmp:giza-core:jvmTest :giza-kmp:giza-ui:jvmTest
```

```bash
./gradlew check
```

`check` runs civil.ist's three audits: the brand audit over its own code; the asset audit, which
fails on any path an asset attestation could take off the device; and the library-sync audit, which
fails when `gradle/magpie.lock` or `gradle/libs.versions.toml` differs from the submodule's.
The Material Design, wallet, layer, Marmot-import and Magpie-lock audits belong to the library and
run in giza-kmp's `check`; its CI runs all of them but the Marmot-import audit.

## Layout

- [composeApp](./composeApp/src) is the app: `CivilistHost` (its name, client tags, NIP-46
  metadata and desktop data directory), `CivilistApp` (the runtime with civil.ist's extensions),
  `CivilistColorSchemes` (the six blue schemes), the register of assets with its own database
  ([docs/asset-management.md](docs/asset-management.md)), the Android
  `Application` and activity, the desktop `Main.kt` and iOS's `MainViewController.kt`, and the
  icons and release configuration.
- [giza-kmp](https://github.com/civil-ist/giza-kmp) is a submodule, pinned to a commit of its
  `giza` branch: `giza-core` is the engine, `giza-ui` the screens. Moving it is a commit here, and
  `gradle/magpie.lock` and `gradle/libs.versions.toml` move with it. Its CI builds civil.ist against
  each of its PRs.
- [iosApp](./iosApp) is the iOS entry point.
- [docs](docs/README.md) holds the design notes. Those that describe the engine and screens were
  written while the code lived here; the current ones are giza-kmp's.

## License

Copyright (C) 2026 Machankura

civil.ist is a derivative of Giza and Bennu, under the same licence.

This program is free software: you can redistribute it and/or modify it under the terms of the
GNU General Public License as published by the Free Software Foundation, either version 3 of the
License, or (at your option) any later version.

This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without
even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
[GNU General Public License](LICENSE) for more details.
