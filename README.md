# civil.ist

civil.ist is a group chat app where the group can speak as one. Groups talk over
[nostr](https://github.com/nostr-protocol/nips) using the Marmot protocol's MLS encryption. A
group can also run a key ceremony that gives it a threshold key, which no single member holds.
The group uses that key to sign as one: what it decides, who it makes a subgroup of, what it
says about itself, each signed by a quorum of its members. civil.ist keeps no wallet
([docs/giza-wallet-removal.md](docs/giza-wallet-removal.md)).

It is a Kotlin Multiplatform app with a Compose Multiplatform UI, built for Android, iOS and
desktop (JVM).

## civil.ist, Giza and Bennu

civil.ist is a fork of [Giza](https://github.com/civil-ist/giza-kmp), which is a fork of
[Bennu](https://code.sigidli.com/machankura/bennu-kmp), and all three still speak the same
protocol. A group can have members on any of them, and a Giza or Bennu recovery code or phrase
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

Clone with submodules. The app builds against `lightning-kmp-app` as a composite build, and that
repository nests its own builds down to `secp256k1-kmp`:

```bash
git clone --recursive https://github.com/civil-ist/civilist-kmp.git
```

In an existing clone, or in a git worktree, which does not get submodules automatically:

```bash
git submodule update --init --recursive
```

Each of the five nested Gradle builds needs a `local.properties` that points at the Android SDK.
The file is gitignored, so create it in each one:

```bash
for d in . lightning-kmp-app \
         lightning-kmp-app/experimental/lightning-kmp \
         lightning-kmp-app/experimental/lightning-kmp/experimental/bitcoin-kmp \
         lightning-kmp-app/experimental/lightning-kmp/experimental/bitcoin-kmp/experimental/secp256k1-kmp; do
  echo "sdk.dir=$HOME/Android/Sdk" > "$d/local.properties"
done
```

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
./gradlew check
```

`check` also runs the Material Design 3 audit, `docs/scripts/m3-audit.sh`. It fails a build that
adds hardcoded spacing or colours, title-case strings, or touch targets under 48dp. [CLAUDE.md](CLAUDE.md)
lists the UI conventions the audit enforces. It runs the brand audit too, which fails on Giza or
Bennu named in the code outside a comment, unless the line is protocol and says so.

## Layout

- [composeApp](./composeApp/src) is the shared app. `commonMain` holds most of the code, and
  `androidMain`, `iosMain` and `jvmMain` hold each platform's own parts.
- [civilist-marmot-core](./civilist-marmot-core/src) is the shared Marmot protocol and verification
  module used by both the app and the bridge: governed commits, room identity, keyed-room paths,
  and retained-epoch checks. See [its module note](docs/marmot-core.md).
- [civilist-agent-bridge](./civilist-agent-bridge/src) is the JVM daemon for headless Hermes profiles,
  with Unix-socket IPC and durable profile state. See [the bridge and Hermes operations note](docs/agent-bridge-and-hermes.md).
- [iosApp](./iosApp) is the iOS entry point.
- [civilist-agent-bridge](./civilist-agent-bridge) runs agents as group members, and
  [civilist-marmot-core](./civilist-marmot-core) is the Marmot engine it shares with the app.
- [lightning-kmp-app](https://github.com/kngako/lightning-kmp-app) is a submodule. civil.ist takes
  only its key and preference storage from it, and the threshold crypto (FROST, ChillDKG) from
  the bitcoin-kmp fork it carries.
- [docs](docs/README.md) holds the design notes.

## License

Copyright (C) 2026 Machankura

civil.ist is a derivative of Giza and Bennu, under the same licence.

This program is free software: you can redistribute it and/or modify it under the terms of the
GNU General Public License as published by the Free Software Foundation, either version 3 of the
License, or (at your option) any later version.

This program is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without
even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
[GNU General Public License](LICENSE) for more details.
