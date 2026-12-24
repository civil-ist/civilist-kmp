# Files in chat, peer to peer over WebTorrent

A plan to let people send pictures and files in Giza's chats. The file is encrypted the way
Marmot's encrypted media already specifies, then shared as a torrent: the sender's device seeds
it, and the other members download it over WebRTC data channels. That combination is WebTorrent.
No public tracker and no DHT is used. Peers find each other through signalling messages that Giza
sends over Nostr, to the people in the chat and nobody else. A copy on a Blossom server is
optional, and each person chooses it for their own files, per chat, by choosing the server. When
there is one, it is also the torrent's web seed.

The engine is libtorrent 2.1, through the Kotlin Multiplatform bindings in `libtorrent-kmp`. It
runs in the app's process on every platform. libtorrent finds WebRTC peers only through WebSocket
trackers, so Giza runs one inside the app on loopback, and that tracker relays offers over Nostr.

Written against `c38186f6` on 2026-12-23, and since merged with `giza` at `7e2a1525`. **Built to
Phase 8**, on `claude/heuristic-bhaskara-f0f284` (civil-ist/giza-kmp#152): Phases 0 to 8, with
Phase 9's first device runs, on emulators and a phone on one Wi-Fi. Still open: Phase 0's checks
that need real relays or other networks, a device on another network, and White Noise. The
libtorrent-kmp work is on its `webtorrent-libtorrent-2.1` branch, pushed to
civil-ist/libtorrent-kmp, which `.gitmodules` tracks until it is merged. The section [after
review](#after-review) says what the first review round changed.
Phase 0 is a set of checks whose answers
can change the plan.

This is an alternative to the Holepunch plan (`p2p-media.md`, written on another branch). The
two plans make the same decisions about encryption, tags, lifetimes and the Blossom setting, and
differ in how bytes move and how peers are found. [The comparison](#against-the-holepunch-plan)
is at the end.

Read [marmot-v2.md](./marmot-v2.md) first, for the group media format, its policy component and
the group's retention. Read [disappearing-messages.md](./disappearing-messages.md), because a file
lasts as long as its message, and because D4 explains why the signalling sits outside its rule.
[long-running-sync.md](./long-running-sync.md) covers the subscriptions the signalling arrives on.
[notifications-and-background-sync.md](./notifications-and-background-sync.md) covers how
long a closed app can keep seeding.

## How White Noise does it, and where Giza differs

White Noise (`whitenoise-rs`, with MDK) sends media in three steps:

1. **Encrypt.** EXIF data is stripped and the plaintext is hashed. The key is HKDF-SHA256 over
   the group's exporter secret, with the scheme label, the hash, the media type and the filename
   as info. The cipher is ChaCha20-Poly1305 with a random 12-byte nonce.
2. **Upload** the ciphertext to a Blossom server (`PUT /upload`, BUD-02). The authorization is
   signed by a keypair generated for that one upload, so the server cannot link the upload to the
   person's npub. The hash the server returns must match the ciphertext's.
3. **Send** a kind-9 chat message whose content is the caption, with one `imeta` tag per file.

A receiver downloads the file, decrypts it with the secret of the epoch the message arrived in,
and checks that the plaintext hash matches.

Giza speaks the current Marmot profile, where the format is `encrypted-media` as written in the
Marmot spec (`features/encrypted-media.md` in marmot-protocol/marmot). marmot-kmp 2.3.0 implements it as
`EncryptedMediaV2`, `EncryptedMediaReferenceV2` and `EncryptedMediaPolicyV2`. Two things in it
make this plan possible:

- **A file's location is a list of locators.** Each is a `locator <kind> <value>` field.
  `blossom-v1` is the first kind, and the spec says further kinds need "component policy
  support and backend-specific upload/fetch rules".
- **The group decides which locator kinds count.** The policy component (`0x800b` in
  marmot-kmp) lists `allowed_locator_kinds`. A receiver skips a locator whose kind is not on that
  list, without rejecting the message.

The key comes from `MLS-Exporter("marmot", "encrypted-media", 32)` at the epoch the message was
sent in.

## Decisions

### D1. Encryption does not change; only how the ciphertext travels does

Every file is encrypted exactly as the group's media format says, by marmot-kmp's code. The
torrent is a torrent of the *ciphertext*. A piece hash catches a corrupt piece, but integrity
rests where it always has:

- the ciphertext hash;
- the AEAD tag;
- the plaintext hash, checked after decrypting.

The WebTorrent side is given ciphertext and returns ciphertext. It never sees a key that could
decrypt a file.

### D2. WebTorrent, and why WebRTC rather than plain BitTorrent

WebTorrent is the BitTorrent wire protocol carried over WebRTC data channels. It brings three
things that plain TCP or uTP BitTorrent would not:

- **NAT traversal.** WebRTC's ICE, with a STUN server, punches through most home and mobile NATs.
  Plain BitTorrent connects poorly between two phones that both sit behind NAT.
- **Signalling that can travel anywhere.** A WebRTC peer is connected by exchanging an offer and
  an answer, and nothing requires that exchange to go through a public server. Here, it goes over
  Nostr (D4).
- **Web seeds (BEP 19).** An HTTP URL can serve a torrent's bytes beside its peers, with range
  requests. A Blossom URL is exactly that (D5).

### D3. One torrent per file, named by its ciphertext

- **One single-file torrent per attachment.** The file inside it is the ciphertext.
- **The info dictionary's `name` is the ciphertext's SHA-256, in hex.** The real filename never
  enters the torrent.
- **It is not `private` (BEP 27).** A receiver starts from the magnet URI alone and needs the
  `info` dictionary from a peer (BEP 9), and libtorrent serves no metadata for a private torrent:
  the gate test (Phase 0, check 3) stalled at "downloading metadata" until the flag went. What the
  flag would guard against, the DHT, peer exchange and local discovery, is off in Giza's session
  (D11).
- **The piece length is chosen from the file's size,** so that a file has at most about a thousand
  pieces.
- **The locator is a magnet URI with the v1 infohash and nothing else:**

```
imeta  v encrypted-media-v2
       locator webtorrent-v1 magnet:?xt=urn:btih:<40-hex infohash>
       [locator blossom-v1 https://<server>/<ciphertext sha256>]
       ciphertext_sha256 …  plaintext_sha256 …  nonce …  m …  filename …  [dim …] [thumbhash …]
```

A magnet URI parses as a URL, which the spec requires of every locator value. It names no
tracker. Each device adds its own loopback tracker (D4) locally, and that tracker never leaves the
device. The receiver gets the info dictionary from the seeder over the wire (BEP 9).

The sender's Kotlin code builds the `.torrent` itself: it hashes the pieces, bencodes the info
dictionary, and hands the bytes to libtorrent with the ciphertext file. libtorrent-kmp does not
wrap `create_torrent`, and does not need to. The WebTorrent locator comes first. White Noise, and any other client that does not
know `webtorrent-v1`, skips it and fetches the Blossom locator, as the spec says it must.

One torrent per file means one lifetime per file (D9). It also means a removed member learns
nothing about files sent after they left.

### D4. No public tracker, no DHT: a loopback tracker relays signalling over Nostr

A WebTorrent client normally finds WebRTC peers through a public WebSocket tracker. That tracker
sees the infohash and every IP address that asks for it, which would tell its operator which
addresses are in the same chat.

libtorrent 2.1 has no public call for handing it an offer or an answer: its WebRTC signalling
(`aux_::rtc_signaling`) is internal, and only its WebSocket tracker client feeds it. So Giza gives
it a tracker to talk to: a small server inside the app that speaks the WebTorrent tracker
protocol, listening on `ws://127.0.0.1:<port>/announce`. The `/announce` path also satisfies
libtorrent's `ssrf_mitigation` rule for trackers on loopback. libtorrent stays unmodified; it
believes it is announcing to a tracker. This is how a receiver connects:

1. **The receiver's libtorrent announces the infohash** to the loopback tracker, with WebRTC
   offers it has generated (`max_webtorrent_offers` of them).
2. **The tracker sends one offer to the sender** as an *ephemeral* gift wrap (below), through the
   sender's DM relays (`DmRelayRouting`). It carries the infohash, the offer's id and the SDP.
3. **The sender's own loopback tracker hands the offer to its libtorrent.** It does this as a
   tracker would: as an offer from a peer, on the connection that libtorrent holds open for that
   infohash, which it holds because it is seeding.
4. **The sender's libtorrent answers.** Its tracker wraps the answer back to the receiver, and
   the receiver's tracker hands it to its libtorrent. The data channel opens, and the BitTorrent
   wire protocol runs over it.
5. **If no answer comes within a short wait,** the receiver's tracker sends its remaining offers
   to a few other members of the chat, chosen at random. A member who has the file answers, and
   one who does not stays silent.

So no tracker exists outside the two devices. The signalling is pairwise in both kinds of room.
In a Marmot group it does not travel as a group message, which would reach every member, White
Noise users included, with a kind they would not understand.

A relay cannot be the tracker itself. libtorrent speaks the WebTorrent tracker protocol and a
relay speaks NIP-01, so something on the device has to translate, and that is the loopback tracker.
Announcing infohashes to a relay as public events would make the relay a public tracker, which is
what this decision exists to avoid. Giza also does not need a tracker's other job, finding who has
a file: the peers are the chat's members, and the message names the sender.

The other way to do this is to expose `rtc_signaling` through libtorrent-kmp's C shim. That would
put an offer-and-answer API on `TorrentHandle` and remove the bridge, but it reaches into
libtorrent's internals, and every libtorrent upgrade would have to carry it. The bridge needs
nothing from libtorrent beyond its documented tracker protocol, so the plan starts there.

#### The signalling event: a gift wrap whose outer event is ephemeral

An offer is useful for a few seconds, and only to a peer who is online to answer it. So signalling
uses ephemeral events (kinds 20000–29999). Relays forward these to current subscribers and do not
store them. A stored NIP-17 wrap, by contrast, would sit on the relay for the sender's
disappearing-message policy, a day by default. Each one would carry, encrypted, the IP addresses in
its ICE candidates.

The layers follow NIP-59, with the outer kind changed:

- **The rumor** is unsigned, of a signalling kind, and carries the infohash, the offer's id and the
  SDP.
- **The seal** (kind 13) is signed by the sender's real key, and its content is the rumor encrypted
  with NIP-44. The recipient checks that the signer is a member of a chat the infohash was sent in,
  and drops the offer otherwise. A stranger who learned an infohash cannot get a connection out of
  it.
- **The outer event** is the new ephemeral kind. It is signed by a key generated for that one
  event, `p`-tagged to the recipient, with the seal encrypted with NIP-44 to the recipient as its
  content. It also carries an `expiration` a few minutes ahead (NIP-40), in case a relay stores it
  anyway.

The relay sees who the event is for, when it was sent and how big it is: the same as a NIP-17
wrap shows, and nothing it keeps.

- **The recipient has to be subscribed when the event arrives.** That costs nothing, because a
  device that is not online cannot answer an offer anyway. Giza's long-running subscriptions
  ([long-running-sync.md](./long-running-sync.md)) add one filter on its DM relays: the ephemeral
  kind, `#p` set to the identity, from the moment the subscription opens.
- **No delivery confirmation is needed.** libtorrent announces again on its own schedule, and the
  loopback tracker sends again with it.
- **Other projects already signal WebRTC this way.** Trystero signals WebRTC through public Nostr
  relays by default. hashtree uses ephemeral kind 25050, with addressed offers and answers
  gift-wrapped. Phase 0 chooses Giza's kind. Reusing one only makes sense if the payload is the
  same; otherwise two apps on one kind would misread each other.
- **The fallback is a stored gift wrap.** Some DM relays require sign-in (NIP-42), or accept only
  events addressed to their own users, and may refuse or rate-limit ephemeral kinds. When a
  recipient's relay refuses the ephemeral event, the tracker sends the same seal in an ordinary
  kind-1059 wrap. That wrap carries the same few-minutes `expiration`, and the recipient's existing
  gift-wrap subscription picks it up.

These events are not NIP-17 messages, so the rule that every NIP-17 wrap carries the sender's
disappearing-message expiry does not reach them. Their own expiry is minutes, not a day, and the
fallback wrap carries that short expiry too. The signalling kind is not a written kind, and nothing
about it is saved: the tracker keeps an offer in memory until it is answered or abandoned. If the
fallback is ever queued through `GiftWrapPayload`, it needs a class in `DisappearingMessages.classOf`
whose floor is the few minutes a connection attempt lasts.

### D5. A Blossom copy is also the torrent's web seed

When the sender has chosen a server for the chat (D8), the file is uploaded there as well. The
upload uses BUD-02, with an authorization signed by a throwaway key (quartz's
`BlossomAuthorizationEvent`), as White Noise does. The Blossom URL then appears twice:

- as the `blossom-v1` locator, for clients that do not speak WebTorrent;
- as the torrent's web seed, on the sender's own device, which uploaded it there. A receiver does
  not give libtorrent a peer-named URL as a web seed: libtorrent would fetch it natively, past the
  checks every other fetch of one goes through. A receiver fetches from peers first, and from the
  Blossom copy through those checks if no peer has it (after review).

libtorrent-kmp already wraps web seeds (`AddTorrentParams` and `TorrentHandle` both add a URL
seed). A web seed needs the server to honour HTTP range requests. libtorrent is a native client,
so the server does not need CORS headers. When a person chooses a server, Giza checks that it
honours range requests, that the URL is `https`, and that the server accepts an upload.

### D6. A Marmot group has to allow `webtorrent-v1`

Receivers skip a locator kind that the group's policy does not list, so this only works in a group
whose `allowed_locator_kinds` includes `webtorrent-v1`. That is the group's "Allow peer-to-peer
files" setting: signed group state in the MLS GroupContext, read the same way by every member,
never a column on one device.

- **On by default.** A new current-profile group carries the policy from epoch 0, with
  `webtorrent-v1` first and the spec's reference Blossom endpoint behind it. Epoch 0 then requires
  `0x800b`, so a joiner's KeyPackage has to advertise it; Giza's and marmot-kmp's do. marmot-kmp
  leaves the component out of epoch 0 by default, to match the reference implementation, so this
  is a deliberate difference.
- **Changed by a commit.** An `AppDataUpdate` to the policy component that adds or removes the
  kind and keeps everything else. In a governed room the commit is proposed for the group's
  signature, like every other change there. In any other room an admin commits it through the
  publish gate (`stageAppDataUpdate`). The policy's default endpoints stay Blossom ones.

In a group that has not allowed it, Giza sends the file to Blossom: to the sender's server for
that chat, and failing that, to the group's first default endpoint. The composer says so before
sending.

### D7. NIP-17 rooms use kind 15

A NIP-17 room has no MLS exporter. Its own file message, kind 15 (quartz's
`ChatMessageEncryptedFileHeaderEvent`), carries a random per-file key, the nonce and the hashes
in tags inside the gift wrap.

- **The content is the URL.** That is the Blossom URL when there is a copy there, and otherwise
  the magnet URI.
- **NIP-94's `magnet` and `i` tags carry the magnet URI and the infohash** whenever there is a
  torrent, so a Giza receiver still tries the torrent first when the content is a Blossom URL.
  quartz's kind-15 builder already writes both (`magnetUri`, `torrentInfoHash`), and other NIP-17
  clients that know NIP-94 can read them.
- **Disappearing messages already cover it.** Kind 15 is already in
  `DisappearingMessages.WRITTEN_KINDS`.

### D8. The Blossom server is chosen per chat, by each person, for their own files

- **The setting is a nullable `ChatRoom.blossomServerUrl`.** `null` means peer to peer only, and
  that is where every chat starts.
- **It is the sender's choice, kept on their device,** like the disappearing-messages override.
  Each message's tag says where its file is, so receivers never need anyone's setting.
- **It only affects files sent after the change.** Nothing is uploaded later.
- **The picker suggests the person's kind-10063 server list (BUD-03),** and accepts any URL that
  passes D5's checks.
- **If the upload fails at send time,** the message goes out without the Blossom locator, and the
  attachment shows that its backup copy failed. Nothing is retried.

### D9. A file lasts as long as its message, and seeding has an end

Each device seeds a torrent until the first of these:

- **The message expires.** In a NIP-17 room, that is the rumor's `expiration`. In a Marmot room,
  it is the group's retention (`MlsGroup.retentionSeconds()`).
- **The message is deleted** on this device.
- **A seeding cap is reached,** for messages that never expire. The proposed cap is 30 days.

When seeding ends, Giza removes the torrent and its pieces. When the message itself goes, Giza
also deletes the file. A Blossom copy is deleted when its message expires, with the upload key
stored for that file, on the server named in the message's locator.

### D10. Receivers fetch at once, and then seed

- **Giza fetches as soon as the message arrives,** without waiting for a tap. This applies up to
  a size limit, proposed at 25 MB; larger files wait for a tap.
- **A receiver that has the file answers offers for it** until D9 ends that.
- **The order of sources** is: peers through the torrent, with the web seed beside them when
  there is one, then a Blossom locator, then the group's default endpoints with the ciphertext
  hash.

### D11. The engine is libtorrent 2.1, through libtorrent-kmp

[libtorrent-kmp](https://github.com/civil-ist/libtorrent-kmp) is Kotlin Multiplatform bindings for
libtorrent. One hand-written C shim sits under a JNI bridge for JVM and Android and a cinterop
bridge for iOS.
The public API is written once, in `commonMain`. libtorrent, Boost's headers and OpenSSL are built
from source for every target, and nothing is downloaded at run time. Giza would use the same
library on every platform, in its own process, with no WebView and no second runtime.

It is not ready for this as it stands. Three things have to change in libtorrent-kmp first, as
that repository's own work:

1. **Move libtorrent from v2.0.12 to v2.1.1.** WebTorrent first shipped in 2.1, where it is on by
   default (`webtorrent`, built on libdatachannel). The `v2.1.1` tag is already in the submodule.
   The bump does three things:
   - it adds libdatachannel, with its ICE and SCTP dependencies, to every target's native build;
   - it moves the C shim to 2.1's API;
   - it reruns the library's tests.
2. **Build for Windows.** Giza ships an MSI, and libtorrent-kmp's JVM jar carries only Linux and
   macOS binaries.
3. **Close the review's findings that Giza would reach.** The library's `docs/REVIEW.md` records
   major findings. Its last commit fixed the release-blocking one, the OpenSSL version. Phase 0
   checks which of the rest are still open. Giza passes the library hex names and app-private
   paths, so the string-encoding finding (M1) matters less here than elsewhere.
4. **Match Giza's Kotlin and Android Gradle plugin versions.** libtorrent-kmp was on Kotlin 2.4.10
   and AGP 9.1.0; Giza is on 2.4.21 and 9.5.1. The JVM compiles across the difference, but
   Android dependency resolution does not: `AgpVersionCompatibilityRule` cannot compare 9.1.0
   with 9.5.1. Done on the libtorrent-kmp branch, with Gradle 9.9.2 as well.

On top of that, Giza wraps the session in a small interface of its own:

| Kotlin asks | `TorrentTransport` does, through libtorrent-kmp |
|---|---|
| `seed(torrentBytes, ciphertextPath, webSeed?) → infohash` | adds the torrent Kotlin built (D3) with the loopback tracker, adds the web seed, and seeds |
| `fetch(infohash, webSeed?) → progress…, path` | adds the magnet with the loopback tracker and the web seed, and waits for `TorrentFinished` |
| `stop(infohash)` | removes the torrent and deletes its files |
| `status() → [infohash, peers, bytes]` | a state update from the alert queue: the sender's peer count and the receiver's progress |

The loopback tracker (D4) sits beside the session, and libtorrent reaches it like any tracker.

The session is configured so that WebRTC through the loopback tracker is its only way to find
peers:

- the DHT, local peer discovery, UPnP and NAT-PMP are switched off;
- `webtorrent_stun_server` is set to the STUN server Giza chooses (D12);
- TCP and uTP listen on loopback only (`127.0.0.1:0`). libtorrent 2.x announces once per listen
  socket, so with none it never announces, and never makes an offer (Phase 0, check 3). On
  loopback the socket serves no other device.

Everything else stays in Kotlin: encryption, tags, signalling, storage and lifetimes.

Two engines were considered as alternatives, and are kept as fallbacks:

- **WebTorrent's JavaScript library in an off-screen WebView** on phones, with a Node sidecar or
  an embedded Chromium on desktop. It is less native work: WebTorrent accepts a WebRTC peer the
  app connected itself, so no bridge is needed. But its background life on Android depends on a
  WebView with no window. It is two engines, not one. And Giza has no WebView today.
- **A Kotlin wire protocol over each platform's WebRTC** would give the most control. It is the
  most work. The `TorrentTransport` interface is the shape it would have to fill, so it can
  replace libtorrent later without touching the rest.

### D12. The app is honest about what peer to peer costs

The chat's settings and the composer's first use say this, from the catalogue and in sentence
case:

- **The people you exchange files with can see your network addresses:** your public IP address,
  and your device's addresses on the networks it is on. ICE offers every address a device has,
  and the first device runs showed a desktop naming its LAN address and seven Docker bridges
  beside it (Phase 9). The STUN server that tells your device its public address sees that one.
- **Files may not arrive while you are offline.** That changes if someone else in the chat
  already has the file, or if you have chosen a server.

No tracker or DHT ever sees the file.

STUN is configurable, and no TURN relay is set by default. A TURN relay would connect the
devices that ICE cannot, but it is a server that sees both addresses and carries the ciphertext,
which is what the Blossom setting already offers more plainly.

### D13. What the sender and the receiver see

- **The sender** sees how many peers have downloaded the file. Peers are WebRTC connections, not
  verified members, so this is a count, not a list. They also see whether a Blossom copy exists,
  and whether it failed.
- **The receiver** sees a thumbhash preview at once, then progress. With no peer reachable and no
  web seed, the attachment says "Waiting for the sender to come online", not an error.

### D14. libtorrent-kmp is a submodule and an included build

Giza takes libtorrent-kmp the way it already takes `lightning-kmp-app`: as a git submodule,
included as a composite build. Its library is substituted for the coordinate the app declares:

```
[submodule "libtorrent-kmp"]
	path = libtorrent-kmp
	url = https://github.com/civil-ist/libtorrent-kmp.git
	branch = libtorrent-openssl-kmp-wrapper
```

```kotlin
includeBuild("libtorrent-kmp") {
    dependencySubstitution {
        substitute(module("ac.cinema.libtorrent:libtorrent-kmp")).using(project(":library"))
    }
}
```

Why a submodule and not a published artifact:

- **The library needs work before Giza can use it** (D11). With the submodule, that work is built
  against Giza as it is written, with no release in between.
- **Nothing has to be published first.** No release of libtorrent-kmp, on Maven Central or Magpie,
  has to exist before Giza can build against it.
- **The pointer is a commit.** Giza builds against exactly the native code it was tested with.

The library builds for every target Giza has: Android, JVM, `iosArm64` and `iosSimulatorArm64`.
Its own `:library` project sits beside `lightning-kmp-app`'s `:library` without conflict, because
each included build has its own project paths.

What the submodule brings into Giza's build:

- **Nested submodules.** libtorrent-kmp pins libtorrent as its own submodule, and libtorrent 2.1
  pins libdatachannel, which pins its own. A checkout needs
  `git submodule update --init --recursive`. That is one level deeper than the chain
  submodule-refresh.md walks today.
- **libtorrent's native build runs inside Giza's.** The JVM jar is filled by
  `:native:buildHost`, and the Android AAR by `:native:buildAndroid`. Both run the library's shell
  scripts, which build OpenSSL, Boost's headers and libtorrent from source.
  - **Tools.** Every machine that builds Giza, developer or CI, needs CMake, a C++17 compiler,
    Perl and Python, plus the NDK for Android.
  - **Time.** The library's README puts the first build at about fifteen minutes. After that,
    the native output is cached under the submodule's `native/` directory.
- **The jar carries the host's natives only.** A desktop build on Linux has the Linux library and
  one on macOS has the macOS library. That is how Giza's desktop packages are already built, one
  per OS. Windows has no native build yet (D11, item 2).
- **The iOS slices build only on macOS,** as Giza's own iOS build already does.

## Against the Holepunch plan

| | WebTorrent (this plan) | Holepunch |
|---|---|---|
| Finding peers | ephemeral gift-wrapped offers over Nostr, to members only, through a loopback tracker | the public HyperDHT, by the core's discovery key |
| Who learns which addresses share a file | the members, and a STUN server learns your address | the members, and DHT nodes near the key |
| NAT traversal | ICE with STUN; TURN possible, but it is a server | HyperDHT's hole punching |
| Blossom | the same URL is a web seed, used alongside peers | a separate fallback, tried after peers |
| What ships | libtorrent and libdatachannel, native, through libtorrent-kmp's Kotlin API | the Bare runtime and its JavaScript, on all three platforms |
| Work before Giza can start | libtorrent-kmp moves to libtorrent 2.1 and gains a Windows build | none in another repository |
| Cost per fetch | an offer and an answer through relays, so a connection takes relay round trips | a DHT lookup |
| Seeding in the background | native code in the Android service; the same iOS limit | a worklet in the Android service; the same iOS limit |
| Ecosystem | BitTorrent's, through BEP 9, 19 and 27 | Hypercore's, through blind peers |

The availability problem is the same in both: a phone that is asleep serves nothing. The
difference that matters most is who can see a file being shared. Here, only the people it was
sent to can.

## Phases

### Phase 0: this document, and the checks

1. **Which version string to send.** The spec calls the format `encrypted-media-v1`, and
   marmot-kmp 2.3.0 writes `encrypted-media-v2`. Find what White Noise sends and accepts in a
   current-profile group.
2. **libtorrent 2.1.1 in libtorrent-kmp.** Build it with WebTorrent on, for every target the
   library has (JVM on Linux and macOS, Android's four ABIs, iOS, linuxX64), and for Windows.
   Measure what libdatachannel adds to each binary. This check gates the plan: if it fails, the
   WebView engine in D11 becomes the engine.
3. **The loopback tracker.** Show two sessions in one `jvmTest` connecting over WebRTC through two
   loopback trackers that relay to each other in memory. Confirm that libtorrent accepts a
   `ws://127.0.0.1` tracker under `ssrf_mitigation`, and that WebRTC connects with TCP and uTP
   listening switched off.
4. **The review's open findings.** List which of `docs/REVIEW.md`'s major findings in
   libtorrent-kmp are still open, and which ones Giza's calls reach.
5. **The submodule as it is (D14).** Add it on a branch, before any libtorrent work, and align its
   Kotlin and AGP versions with Giza's. Then run `compileDebugKotlinAndroid`, `jvmTest` and
   `check` against it. Time the cold native build on a developer machine and on CI, and confirm
   that the Gradle inputs of `:native` rebuild when the submodule's pointer moves (the review's
   M7).
6. **Reachability with STUN only.** Measure it for phone to phone on cellular, phone to desktop,
   and behind carrier-grade NAT. This number decides how much the Blossom setting has to cover,
   and whether a TURN option is worth offering.
7. **Ephemeral events on DM relays.** On the DM relays people actually list (kind 10050), check
   three things:
   - whether they accept the ephemeral signalling kind from a throwaway key, `p`-tagged to one of
     their users;
   - whether they forward it to that user's live subscription, including after sign-in (NIP-42);
   - how they rate-limit it.

   Then time the round trip of an offer and an answer, both ephemeral and through the stored
   fallback, and choose D4's wait before asking other members.
8. **Blossom servers as web seeds.** Check range requests on the servers people are likely to
   pick.
9. **Group policy.** Check that White Noise does not refuse a policy that lists `webtorrent-v1`.
10. **The signalling kinds:** the ephemeral outer kind and the rumor's kind. Check that neither
   collides with a kind in use, including hashtree's 25050. Decide whether the stored fallback goes
   through `GiftWrapPayload`; if it does, its kind needs a class in `DisappearingMessages.classOf`
   with a floor of minutes.
11. **The seeding cap and the auto-fetch limit:** confirm the proposed 30 days and 25 MB, or
    replace them.

#### What Phase 0 found

Done on 2026-12-23, at the desk. The checks that need devices, relays or a build follow from the
phases that make them possible, and are marked as open here.

1. **The version string is `encrypted-media-v2`.** The current spec is in marmot-protocol/marmot
   (`features/encrypted-media.md`, last changed 2026-10-31). It names `encrypted-media-v2`, under
   the policy component `marmot.group.encrypted-media.v2` at `0x800b`, and freezes v1 at `0x8008`.
   marmot-kmp 2.3.0, marmot-ts and MDK all implement v2. The darkmatter repository and the clones
   of marmot-ts from June still say v1; they are older, not a disagreement. The key derivation,
   AAD and validation rules match what D1 and D3 assume, with `v2` as the label.
2. **libtorrent 2.1.1 builds with WebTorrent**, on branch `webtorrent-libtorrent-2.1` of
   libtorrent-kmp (`162ed26`, pushed on 2026-12-24). Built and tested here: JVM on Linux
   (31/31), linuxX64 (31/31), and the Android natives for all four ABIs (9 to 14 MB each, OpenSSL
   included). iOS needs a Mac and was not built; Windows has no build yet. The work:
   - the C shim moved to 2.1's API: a `.torrent`'s trackers, web seeds, comment, creator and
     date now come from `load_torrent_*`'s `add_torrent_params`; `files()` is `layout()`;
     `torrent_info` is const; a magnet is made from `add_torrent_params`; `peer_info::ip` is
     `remote_endpoint()`;
   - libdatachannel, libjuice and usrsctp are built for static-only builds too, and merged into
     the Kotlin/Native archive;
   - `merge-archives.sh` kept only the last of two archive members with the same name, and
     libdatachannel has seven; it now keeps each;
   - `isBuiltWithWebTorrent` fails on a build that lost it.
3. **Two sessions connect over WebRTC through loopback trackers** (`WebTorrentLoopbackJvmTest`):
   one seeds a 300 KB ciphertext, the other fetches it from the magnet alone, with every offer and
   answer passing through the two trackers' relay. It took 2.2 seconds. It needed two changes to
   the plan: libtorrent listens on loopback (D11), because with no listen socket it never
   announces; and the torrent is not `private` (D3), because libtorrent serves no metadata for one.
4. **The review's findings.** libtorrent-kmp's `fcbb4d94` fixed B1, M6, M7 and M8. M1 to M5 are
   open. Giza can stay clear of all five:
   - M1, modified UTF-8 in JNI strings: Giza passes only hex names and ASCII app-private paths.
   - M2, `announceInterval`: Giza never sets it.
   - M3, misleading defaults: Giza sets every flag it relies on explicitly.
   - M4, `createFromState`: Giza never restores session state.
   - M5, `renameFile`: Giza never renames files.
5. **The submodule builds as it is.** Added at `civil-ist/libtorrent-kmp`'s
   `libtorrent-openssl-kmp-wrapper`. `:composeApp:compileKotlinJvm` passed without aligning
   Kotlin or AGP, but `check` failed resolving the Android unit-test classpath until AGP matched
   (D11, item 4). The cold build, OpenSSL and libtorrent from source and Boost's download, took
   264 seconds here. A checkout without `local.properties` needs `ANDROID_HOME` for the
   existing `lightning-kmp-app` chain, as before.
6. **Partly done, on emulators and a phone (2026-12-24).** See Phase 9: a desktop to an emulator
   and to a phone connects, and an emulator to a phone; two emulators on one machine do not, for
   a reason that is the machine's and not the design's. Cross-network NAT is still to run.
7. **Open.** Relay behaviour needs events published to real DM relays, which waits for Phase 4's
   code and a person's go-ahead.
8. **Open.** Range requests need a Blossom server chosen for a test.
9. **A `webtorrent-v1` kind passes marmot-ts.** Its v2 policy decoder checks a locator kind's
   syntax only (`[a-z0-9-]`, at most 64 bytes), as marmot-kmp's does. MDK, which White Noise uses,
   is not yet checked.
10. **The kinds.** The outer event is kind **21059**, which the registry of kinds already lists as
    "Ephemeral Gift Wrap": an ephemeral kind-1059 that relays do not store. The rumor is kind
    **25100**, which the registry does not list. It sits apart from the call-signalling kinds
    (25050 to 25055), whose content also carries SDP but whose meaning is a call. The stored
    fallback is a kind-1059 wrap queued through `GiftWrapPayload`. So kind 25100 gets a class in
    `DisappearingMessages.classOf`, with a floor of five minutes.
11. **Open.** The seeding cap (30 days) and the auto-fetch limit (25 MB) wait for the owner's
    decision.

### Phase 1: the pure core

- **Locator types** for `webtorrent-v1`, on `EncryptedMediaReferenceV2`.
- **The `.torrent` and the infohash** (D3), built in Kotlin. A test checks that libtorrent-kmp's
  `TorrentInfo` reads it back with the same infohash, piece count and `private` flag.
- **The kind-15 content rule:** the Blossom URL when there is one, otherwise the magnet URI (D7).
- **The signalling rumor** and its parser.
- **The fetch order** (D10) and **the lifetime rule** (D9).
- **Tests:** round trips, and a White Noise-shaped tag with only `blossom-v1`.

### Phase 2: storage

Schema 71 (66 when it was built; `giza` took 66 to 70 for other work before this merged):

- **`ChatRoom.blossomServerUrl`** (D8).
- **An `Attachment` table,** keyed by message and position. It holds:
  - the hashes, the nonce and the infohash;
  - the Blossom URL and the upload key;
  - the local path;
  - the state;
  - the time seeding ends.
- **No table for media secrets.** `MarmotRetainedEpochSecret` already keeps each epoch's
  `exporterSecret`, encrypted at rest, and the media secret is
  `MLS-Exporter("marmot", "encrypted-media", 32)` over it, derived when a file is encrypted or
  decrypted. A file from an epoch whose secrets have been dropped can no longer be decrypted,
  which is the spec's own rule; Phase 6 checks that retention outlasts the seeding cap.

Built on 2026-12-23: schema 66, now 71, with `ChatAttachment` and `ChatAttachmentDao`, and
`ChatAttachmentMigrationJvmTest`. A NIP-17 attachment's key is not stored here: it is in the
kind-15 message it came in.

### Phase 3: the engine

This phase starts with work in libtorrent-kmp's own repository, released before Giza depends on
it:

- **The move to libtorrent 2.1.1,** with WebTorrent on.
- **The Windows build.**
- **The review findings** that Phase 0 found Giza would reach.

libtorrent-kmp then comes into Giza as a submodule and an included build (D14). Its work can be
done in the submodule, on a branch of civil-ist/libtorrent-kmp, and built against Giza
immediately, without a release in between. The pointer moves when that branch reaches the tracked
branch, the way [submodule-refresh.md](./submodule-refresh.md) moves `lightning-kmp-app`'s.

In Giza:

- **A `TorrentTransport` interface** with D11's calls, over libtorrent-kmp's `Session`. Its alert
  loop runs on one coroutine and turns alerts into state.
- **A fake** in `jvmTest` that moves bytes between two in-process peers, for the phases above it.
- **The real engine,** on JVM first, where libtorrent-kmp's tests already run. Then Android,
  inside `StayConnectedService` when that is on. Then iOS.

### Phase 4: the loopback tracker and signalling

Built on 2026-12-23 and 24: `LoopbackTracker`, `PeerSignalWraps`, `PeerSignalRouter` and
`NostrPeerSignalRelay`, with `WebTorrentOverNostrJvmTest` moving a file between two devices whose
signals are sealed, wrapped and carried by in-memory relays. Then the app's side of it:

- **`DmRelayWrapPublisher`** sends a wrap straight to the recipient's DM relays (Giza's defaults
  with their verified 10050) through `EventPublishTransport`, never the
  `BroadcastNostrEventRequest` queue, which would keep and retry a five-minute message. One
  relay's OK delivers it; ten seconds without one, or every relay refusing, sends the caller to
  the stored fallback.
- **`live-peer-signal`** is a live subscription on every DM relay, beside `live-giftwrap` and
  reconciled the same way, asking for kind 21059 `p`-tagged to the identity since the moment it
  opened. It runs only while `ExperimentalFeatures.peerToPeerMedia` is on: in development builds,
  off in release until the device run.
- **A stored fallback wrap is diverted in `NostrDao`**, after the seal check and the expiry check:
  a kind-25100 rumor is never filed as a message. Its signal goes to `PeerSignalInbox` and the
  wrap is dropped as an expired one is, tombstoned so a re-sync does not open it again. That
  filing applies whether the feature is on or not.
- **`PeerSignalInbox`** sits between the two places that hear signals and the engine that answers
  them: neither the subscription (which holds no signer for a remote identity) nor the database
  transaction should do the engine's work. Its buffers drop the oldest signal.

Not built: the engine that owns a session's `LibtorrentTransport`, `LoopbackTracker`,
`NostrPeerSignalRelay` and router, starts with the identity, and drains `PeerSignalInbox`. It
belongs with Phase 5, which is what first gives it torrents to register.

- **The tracker:** a WebSocket server on `127.0.0.1` on a random port, speaking the WebTorrent
  tracker protocol (announce, offers, answer) to this device's libtorrent only. It accepts only
  loopback connections and refuses any infohash this device has not added.
- **The ephemeral gift wrap:** the rumor, the seal signed by the identity, and the ephemeral outer
  event with a throwaway key and a few-minutes `expiration` (D4).
- **The relay:** each offer from libtorrent goes out as an ephemeral gift wrap through
  `DmRelayRouting`. If the recipient's relay refuses it, the same seal goes out in a stored
  kind-1059 wrap with the same expiry. Each offer or answer that comes in is checked against the
  chat's members, then handed to libtorrent on the connection it holds open for that infohash.
- **The subscription:** the ephemeral kind, `#p` set to the identity, added to the long-running
  subscription on the identity's DM relays, from the moment it opens.
- **The wait before asking other members.**
- **Dropping offers for a torrent this device does not have.**
- **A `jvmTest`** with two sessions whose trackers relay through an in-memory Nostr, end to end.

### Phase 5: sending

1. Picking a file.
2. Stripping EXIF.
3. Encrypting: marmot-kmp for Marmot rooms, a random key for NIP-17 rooms.
4. The optional Blossom upload.
5. `seed`, with the web seed when there is one.
6. The tags, through the existing `sendChatMessage` path.

In a Marmot group, D6 decides the locators.

Built on 2026-12-24. Picking a file and starting the engine with the identity came with Phase 8:

- **`MediaSanitizer`** drops JPEG's APP1 (Exif, XMP), APP13 (IPTC) and comment segments, and PNG's
  eXIf, text and time chunks, without touching the pixels. Anything it cannot parse is sent as it
  is. One Exif field survives: a JPEG's orientation. A phone stores a portrait photo sideways and
  says which way up it goes, so a JPEG whose Exif names a turn or a mirror gets a minimal Exif with
  that field alone in its place (fixed after Phase 8; it used to go with the rest, and the photo
  arrived on its side). Skia, which decodes on desktop and iOS, and Coil on Android turn it upright.
  `ImageHintsOf` makes the size and preview of the photo as it is shown: where the platform's
  decoder hands over the stored pixels, as Android's does, it turns them by the orientation
  itself. `PhotoOrientationJvmTest` checks all eight turns against Skia's.
- **HEIC, HEIF and AVIF are cleared too** (after Phase 8; before, they went with their metadata,
  and an iPhone's photos are HEIC). Their Exif and XMP are items, found through `iinf` and
  `iloc`, in `mdat` or in `idat`. An item cannot be cut out without moving every offset after it,
  so its bytes are overwritten where they lie, to the same length: an Exif with no fields, and
  XMP that is only whitespace. Nothing else in the file changes. The photo's turn is its `irot`
  property, not Exif, so it still stands as it did. A file whose boxes do not parse, or whose
  metadata sits somewhere this does not follow, goes as it is, as an unparseable JPEG does. Tried
  once on an iPhone 11 HEIC: its phone model, times and XMP went, its image bytes stayed. It was
  not decoded afterwards: there is no HEIC decoder here.
- **`AttachmentCrypto`** wraps marmot-kmp's encrypted-media-v2 for a Marmot room, canonicalizing
  the media type first, and an AES-GCM key made for one file for a NIP-17 room.
- **`MediaSecrets`** derives the media secret from the live group for the current epoch, and from
  a retained epoch's `exporterSecret` for an earlier one.
- **`BlossomUploader`** uploads with a throwaway BUD-02 key as `application/octet-stream`, checks
  the hash the server returns, and deletes with the same key.
- **`AttachmentPlans`** turns the group's policy and the chat's server into the locators (D6, D8).
  A group that allows only Blossom gets the chat's server, or the group's first default endpoint.
- **`MediaTransferEngine`** owns one identity's session, loopback tracker, relay and router, and
  drains `PeerSignalInbox`.
- **`AttachmentSender`** does the whole of a send and records the `ChatAttachment`, with the
  sender's own cleaned copy as its `localPath`. `ChatRepository.sendAttachmentMessage` queues
  the message with the attachment's tags, through the same code as `sendChatMessage`, and returns
  its id.

There was a race, now fixed at the source (after Phase 8). A Marmot message is queued, and
`MarmotOutboundDao` encrypts it later. Its attachment's key comes from the epoch the message is
sent in, so a commit landing between the two meant the receiver derived the next epoch's key and
the file did not open. Now:

- **The sender records the epoch** its file was encrypted under on its own `ChatAttachment`, and
  the message and that row are queued in one transaction, so a message never waits without it.
- **The message goes out in that epoch or not at all.** `MarmotOutboundDao` passes it to
  marmot-kmp's `buildGroupEventFromBytes(expectedEpoch = …)`, which checks it under the lock the
  manager encrypts and applies commits under, so nothing lands in between. In a legacy room, the
  group being encrypted with is checked directly. A message read before it was replaced is never
  sent.
- **When the group has moved,** the send stops with `AttachmentEpochMovedException` and says so
  through `AttachmentEpochs`, on every attempt. `AttachmentRekeyer`, run by `MediaRuntime`,
  encrypts the files again from the sender's own copy under the current epoch: a new torrent,
  seeded, and a new Blossom copy on the same server. It queues the message again with the new
  `imeta` tags, which gives it a new id, and moves its chat line and attachment rows to it in one
  transaction. Then it clears up the old ciphertext, torrent and Blossom copy. The new message is
  held to its epoch the same way.

The receiving side still tries the epoch before the message's when the first fails. It costs
nothing, and opens a file from a client that has this race.

### Phase 6: receiving

- **On a message with attachments:** record each one, then fetch in D10's order, check the hash,
  decrypt, store, and seed.
- **A reference with no locator Giza can use** shows as unavailable, not broken.

Built on 2026-12-24, but for the worker that drains pending rows into the fetcher:

- **`AttachmentRecords`** turns a Marmot message's `imeta` tags and a NIP-17 kind-15 message into
  pending `ChatAttachment` rows. A tag that does not parse is skipped, and the message still
  shows.
- **`NostrDao` records them as messages are filed**: a Marmot kind-9 message with its
  `ApplicationMessage.epoch`, now kept on `ChatAttachment.epoch`; a kind-15 payload once its
  room exists. Giza files no kind-15 room of its own yet, so until Phase 8 a kind-15 file in a
  new conversation is not recorded. `insertIfAbsent` keeps the row the sender's own device wrote
  when its message comes back.
- **`AttachmentFetcher`** tries D10's sources in order, skipping kinds the group does not allow;
  checks the ciphertext hash; decrypts, trying the message's epoch and then the one before, for
  the send-side race; stores the file; and seeds it. A file that came from Blossom is rebuilt into
  the same torrent and seeded when its infohash is the one the message named.

### Phase 7: lifetimes and group policy

- **The disappearing-messages sweeper** stops torrents and deletes files.
- **A pass for the seeding cap.**
- **Blossom copies are deleted** with their stored upload key.
- **An admin can turn on "Allow peer-to-peer files"** for a group, which proposes the policy
  component with `webtorrent-v1` added.

Built on 2026-12-24.

- **`ChatAttachment.messageExpiresAt`** keeps the carrying message's expiry: the rumor's in a
  NIP-17 room, the kind-445 event's (the group's retention) in a Marmot room, and the sender's own
  when it sends. The schema was regenerated again, still unshipped.
- **`AttachmentSweeper`** runs two passes. When the message has expired, everything goes: the
  torrent stops and its ciphertext is deleted, the decrypted file is deleted, a Blossom copy this
  device uploaded is deleted with its stored key on the server its URL names, and the row goes.
  When only the seeding cap has passed, the torrent stops and its ciphertext goes, and the file
  stays with its message. A copy someone else uploaded is theirs to delete.
- **It runs on the disappearing-messages clock**, through `DisappearingMessageSweeper.run`'s new
  `alongside`, so it wakes when a message falls due and every hour besides. Phase 8 gave it the
  engine's directory and torrents.

What a person deletes by hand is a room: Giza has no way to delete one message, and a kind-5
request only takes back a reaction. Deleting a room now takes its files with it (built after
Phase 8). Both delete paths hand the room's attachments to `AttachmentSweeper.remove`, in the
runtime's scope, so leaving the screen does not cancel it. **Delete group** keeps the room as a
hidden row, and the hard delete reads the rows before they cascade away. `remove` is the expiry
path: the torrent, the ciphertext, the decrypted file, this device's Blossom copy and the row. A
sweep pass finds attachments still in a deleted room, for a delete the app did not live to
finish. Expiry, deletion and the seeding cap now leave alone what another attachment still uses:
the same file sent in two chats shares its decrypted path, and a resend can share a torrent.

- **"Allow peer-to-peer files" is signed group state, on by default** (D6). `GroupMediaPolicy`
  reads and changes it: whether `webtorrent-v1` is on the group's `0x800b` policy.
  `MarmotGroupFactory` gives a new current-profile group `GroupMediaPolicy.NEW_GROUP` at epoch 0
  while the feature flag is on, and nothing, as before, while it is off.
- **`MarmotOutboundDao.setPeerToPeerFiles`** is the change, for an admin only. In a governed
  room it goes through `GovernanceManager.propose` with `GovernanceManager.peerToPeerFiles`, and
  the statement names component `0x800b` with the hash of the new policy, so a member's device
  declines a commit that sets a different one. In any other room it is a gated commit. The policy
  is read again from the state the commit is built on. A group with no policy gets the reference
  one the first time it is turned on.
- **The signing screen says it is about files.** `ProposedEvent` calls a change to `0x800b`
  "Changes how files are shared", and a statement that only changes settings "A change to this
  group's settings".
- **The group's screen has the switch** in its preferences, while the feature is on and the room
  is a current-profile one. Every member sees the group's answer; only an admin can change it. In
  a governed room it says the change needs the group's signature, and the snackbar says
  "Proposed" rather than "Sent".

### Phase 8: the screens

- **The composer's attach button.**
- **The attachment in a bubble,** with its states from D13.
- **The chat's settings:** the Blossom server picker, and the disclosure from D12.
- **The group's settings:** the switch from Phase 7 (built with Phase 7).
- **The house rules:** strings from the catalogue in sentence case, 48dp targets, the four screen
  states, and motion from the scheme.

Built on 2026-12-24, with what Phases 5 and 6 left for it: the engine started with the identity,
and a worker for pending attachments.

- **`MediaRuntime`** follows the active identity. For one that can sign, with the feature on, it
  starts a `MediaTransferEngine` over its DM relays, seeds again what was being seeded when the app
  stopped (the sender's kept `.torrent`, or one rebuilt from the ciphertext), and fetches each
  pending attachment as it is recorded. A file that found no source goes back to pending every ten
  minutes. A change of identity stops the engine before the next one starts. `GizaRuntime.files`
  runs it beside the other engines, and the sweeper now has its directory and stops its torrents.
- **Files live in the app's own storage,** under `media/` beside the database: ciphertext named by
  its hash, decrypted files under `files/`. One directory for every identity on the device, since
  only one runs at a time.
- **Giza sends nothing over 25 MB.** Encrypted-media-v2 references carry no size, so a receiver
  cannot hold a large file back before fetching it (D10). Capping what Giza sends at the auto-fetch
  limit keeps D10 true between Giza devices. A larger file from another client is still fetched
  automatically.
- **The composer** has an attach button beside send, through FileKit's picker on Android, iOS and
  desktop. The size is checked before the file is read. Until this person has sent a file in a
  chat, the button first says D12's two lines, and the picker opens from there. The text in the
  composer goes with the file as its caption.
- **The bubble** shows each file as it stands. An image, once here, is drawn inline, and every file
  can be saved elsewhere through FileKit's saver. While it is fetched, it says so, with progress
  when the torrent knows the size. With no source, it says "Waiting for the sender to come online",
  with a button to try again. A file that did not hash or decrypt to what was sent is never
  opened, and says so. The sender also sees how many peers are connected to its torrent now, a
  count and not a list, and whether its server copy is there or failed. The screen asks the
  engine every two seconds while something is moving or being served. An image whose message
  carried a `thumbhash` shows it while it is fetched, while it waits for its sender, and until the
  file is read off the disk: `ThumbHash` decodes it to at most 32 pixels, a port of the reference
  decoder pinned against its output, and the bubble scales it up smoothly, shaped by `dim` when
  there is one. The spec leaves the encoding open, so base64 (padded or not) and hex are read, and
  a hash that does not decode draws nothing. Giza sends both for its own pictures:
  `ImageHintsOf` decodes the cleaned bytes with Compose's shared decoder, scales them to fit
  100 by 100 with smoothing, and hashes them with `ThumbHash.encode`, a port of the reference
  encoder, pinned against it as the decoder is. They go in the `imeta` tag as `dim` and
  `thumbhash`, in a kind 15 as quartz's tags of the same names, and on the sender's own row. A
  file that is not a picture, or one the platform cannot decode, goes without them.
- **NIP-17 file messages are filed** as written ones are: a kind 15 creates its conversation, and
  its line has no words of its own, on either side, since its content is the file's URL.
- **The chat's settings** have a "File server" row, which opens a dialog. It says D12's two lines,
  what a server changes, and suggests the person's own kind-10063 servers. The list is asked for
  as the dialog opens, and at sign-in with the other lists the app reads
  (`BlossomServerListSync`): from the indexers and Giza's relay, and from the write relays the
  person's kind 10002 names. Suggestions follow it as it arrives, read from the newest list whose
  signature checks, `https` only. An address is saved only once `BlossomServerCheck` finds it usable: `https`, it
  answers, and BUD-06's `HEAD /upload` does not refuse an upload. Range requests still cannot be
  checked without a blob (Phase 0, check 8). Removing it goes back to peer to peer only.

Open after Phase 8:

- **iOS** builds the picker and the saver from FileKit, but nothing here was built for iOS.

### Phase 9: devices

Run each pair from Phase 0's reachability check:

- Giza to Giza, peer to peer.
- Giza to Giza, through the web seed alone.
- Giza to White Noise, with and without a server.
- A NIP-17 room.
- A file that outlives its sender being online.
- A message that expires.

#### First runs, on emulators (2026-12-24)

`P2pDeviceDriverJvmTest` drives them. It is skipped unless `GIZA_P2P_DEVICES` names devices by adb
serial, each with the debug app and its instrumentation installed. This machine runs a real Nostr
relay, quartz's `NostrServer` behind a WebSocket, which the devices reach through `adb reverse`,
so nothing is published anywhere else. Each device runs `P2pTransferDeviceRole`, which is
skipped unless the driver gives it a role. What is real: the `MediaTransferEngine`, libtorrent
and its WebRTC on each device, ICE through each device's own network, the STUN server, and
gift-wrapped offers and answers through a relay that forwards ephemeral events and stores the
rest. What is not: Giza's relay pool, its DM relays, and the screens. A file is 2 MB, made on
both sides from a shared seed.

- **This machine to an Android 36 x86_64 emulator: works.** The file arrived checked in 26
  seconds, including starting the instrumentation. Every offer and answer went as an ephemeral
  kind 21059, and none needed the stored fallback.
- **One emulator to another on the same machine: does not connect.** The signalling works: each
  side's offers and answers arrive. ICE finds no pair:
  - Each emulator offers its virtual NIC's addresses (`10.0.2.15`, the same on both, and
    `10.0.2.16` or `.17`) and an IPv6 site-local address. Each emulator's network is its own, so
    none of these reaches the other.
  - Each also offers a server-reflexive candidate, so STUN works from an emulator. Both have the
    same public address, so a pair between them needs the router to hairpin UDP, which this
    one does not.
  - Two phones on different networks behind ordinary NATs would pair on their server-reflexive
    candidates, and two on one Wi-Fi on their LAN addresses. What fails, without a TURN relay
    (D12), is a symmetric or carrier-grade NAT on both sides, and that is the web seed's to
    cover.
- **This machine to a phone (a moto g 5G 2024, Android 15, arm64) on the same Wi-Fi: works,** in
  9 seconds. They paired on their LAN addresses.
- **An emulator to that phone: works,** in 18 seconds. The emulator, behind its own NAT, reached
  the phone's LAN address, and the phone answered through the emulator's mapping: the shape of
  two phones on one Wi-Fi when one is behind a further NAT.
- **What a peer learns.** Host candidates are every address a device has: this machine's answer
  named its LAN address and seven Docker bridge addresses beside it. D12 said "your IP address";
  it is all of them, and the disclosure now says so.
- **Still to run:** a phone on another network, mobile data or another Wi-Fi, against a device
  here, which is the real cross-NAT case; the screens end to end; and White Noise.

The phone already had a Giza debug build with its owner's data, so the runs used a copy
alongside it: `-Pgiza.debugApplicationIdSuffix=.p2p` builds `mobi.giza.android.p2p`, with its own
storage, and `GIZA_P2P_TEST_PACKAGE=mobi.giza.android.p2p.test` points the driver at it. The copy
was uninstalled afterwards, and the existing build was not touched.

The emulators ran with `-read-only`, so nothing they were given outlives the run. `CLEARTEXT
communication to 127.0.0.1 not permitted` came first: the app's network security policy refuses
cleartext, rightly, so the role's relay client uses Ktor's CIO engine rather than the platform's
OkHttp. libtorrent's own loopback tracker is native and is not affected.

## What this does not do

- **No public torrent swarm.** No tracker, DHT or peer exchange is used, so an ordinary torrent
  client cannot join, even with the magnet URI.
- **No retroactive Blossom upload.** A file is never uploaded after its message was sent.
- **No streaming.** A video plays once it has fully downloaded.
- **No TURN by default** (D12).
- **Bennu peers are not covered.** They read a kind-15 message by its content URL, which they can
  only fetch when it is a Blossom one.

## Risks

- **Availability is the product.** If reachability with STUN alone is poor, or senders are mostly
  on iPhones, most files will need a server. The default in D8 is then the decision to revisit.
- **A C++ engine with a wide surface.** libtorrent's own 2.1 release notes warn that WebTorrent
  support "significantly widens the attack surface". Giza would ship it to every platform, and
  each libtorrent or OpenSSL advisory becomes a Giza release.
- **Work in another repository first.** Nothing in Giza can be tried on a device until
  libtorrent-kmp builds libtorrent 2.1 everywhere, Windows included.
- **A heavier build for everyone (D14).** Every Giza checkout gains a recursive submodule, a C++
  toolchain requirement, and a cold native build of about fifteen minutes. A stale native cache
  in the submodule could ship old native code; the review's M7 is about exactly that.
- **The loopback tracker depends on libtorrent's tracker behaviour.** If a libtorrent upgrade
  changes how it announces WebRTC offers, the bridge has to follow. The fallback is exposing
  `rtc_signaling` through the shim (D4).
- **Signalling through relays** makes the first connection slower than a DHT lookup. It also
  depends on the sender's DM relays being reachable, and on their forwarding ephemeral events. If
  most refuse them, signalling falls back to stored wraps, which relays keep for minutes rather
  than not at all.
- **IP exposure.** This is new for Giza. Some people will want peer to peer off; that would be a
  second per-chat setting.
- **Cellular data and battery,** for receivers who fetch at once and then seed.
- **The spec moves.** Phase 0 found two generations of the media format in clients that were
  months apart. A spec change after this is built means following it in marmot-kmp and here.

## After review

The first review round (three reviewers, all REQUEST_CHANGES, against `e5d1629c`) found these,
and this branch now does them. What each reviewer asked is in civil-ist/giza-kmp#152.

- **A peer-named URL is fetched safely.** Every Blossom fetch, upload and delete goes through
  `SafeRemoteMediaHttpClient.createBlossomClient()`: `https` to public hosts, DNS pinned, redirects
  checked, a byte ceiling at the auto-fetch limit and timeouts. A `blossom-v1` locator or kind-15
  URL that is not one is dropped as it is recorded. The server check uses the same client.
- **The 25 MB limit holds on receive.** A torrent's size is checked in libtorrent's alert pump,
  when its metadata arrives and again as it finishes; past the limit it is removed with what of it
  arrived. A Blossom copy is cut off at the limit by the client.
- **Torrent lifecycle.** A stopped fetch fails with `TorrentStoppedException` rather than a
  cancellation, which had ended `MediaRuntime`'s fetch loop. A torrent the fetcher gives up on, by
  timeout, error or size, is stopped before the next source, and any failure of the torrent falls
  back to Blossom. A fetch of a torrent already in the session waits on it rather than adding it
  twice.
- **ThumbHash.** A header whose layout nibble is 0 made a bitmap of no pixels; such a hash now
  decodes to nothing, and the preview draws nothing for a hint it cannot use.
- **Deletion.** A room deleted outright is hidden first, its files go while their rows still say
  where they are, and the room goes once none is left. A file that will not delete keeps its row
  for the next sweep, and a Blossom server that refuses a delete is asked again (a later round
  made this indefinite: see below). Files
  being written for an attachment not yet recorded are claimed (`MediaFileClaims`), so the sweeper
  does not take a file another chat shares under its writer, and files no row names are swept
  after an hour. A delete goes to the server the copy was uploaded to, kept as
  `ChatAttachment.blossomServer`, not the host a descriptor's URL names.
- **A file's message keeps its audience.** A reply and a thread carry to the file's message. A file
  cannot go privately to one member yet: it is keyed for the whole group, so the composer refuses
  rather than sending it to everyone.
- **Expiry follows the message.** A queued group message's files take the expiry it went out with,
  which a queue or a re-key can make later than when it was written.
- **A re-key obeys the policy as it stands.** The files encrypted again go where the group's policy
  now allows, and a file with nowhere to go is not sent with a locator the group refuses.
- **The signing summary says on or off.** With the group's current policy, the signing screen and
  the proposal lists say "Turns peer-to-peer files on" or "off".
- **Smaller ones.** Peer signals older than their lifetime are not acted on, and offers waiting for
  an answer are bounded. The loopback tracker caps its frames. The sanitizer reads a picture's
  container off its bytes rather than its stated type, and clears WebP's and GIF's metadata too.
  A release build shows a file it cannot fetch as such, not as fetching. Test names in common code
  no longer carry commas, for Kotlin/Native; `giza` has eight of its own.

A second review, against `e918c5ce`, found three more:

- **Who hears of a torrent is the chat as it is now.** A torrent's registration was a snapshot of
  the chat's members, so someone removed from a group afterwards still got offers, with this
  device's network addresses, and was still heard from. The relay now asks for the chat's members
  at each offer, answer and signal received, and writes to or hears from only those still in it.
  A participant a commit marked removed is no member, there or when a torrent is registered.
- **A fetch does not bring back what was deleted.** A fetch finishing after its attachment was
  deleted, or expired and swept, wrote the row back. It now updates only a row still there and not
  being removed; otherwise it stops seeding and leaves the files to the orphan sweep.
- **A redirect to another origin takes no credentials, and no upload.** The hardened client copied
  a request whole on a redirect. A redirect of anything but GET or HEAD to another origin now
  fails, and one of a GET drops the Authorization, Cookie and Proxy-Authorization headers.

A third review, also against `e918c5ce`, found nine more:

- **Failure-atomicity.** A Blossom copy is recorded in `MediaCleanup`, with the key that uploaded
  it, before the upload goes; the send or re-key lets the record go once the row naming the copy
  is committed, and the sweeper deletes the copy of any record no live row names. A send, re-key
  or fetch that fails part way stops the torrent it started and discards the copy it put up, under
  `NonCancellable`, so a cancelled one does too. A re-key encrypts everything first and claims every
  path before it writes one, and undoes the copies it made unless its swap commits. The files are
  left to the orphan sweep, since no row names them.
- **The sweeper and a writer on one file.** Claims are a lock now: writers share a path, the
  sweeper takes one alone or not at all (`MediaFileClaims.ifUnclaimed`), and it reads the rows and
  deletes within that. A writer arriving meanwhile waits, then writes the file again.
- **Queued expiry.** A group message's own files are not swept, by message expiry or seeding end,
  while the message is still queued: their times are provisional until it goes out, when the
  event that carries it sets them. They are seeded again after a restart while queued.
- **Cleanup is never abandoned.** A Blossom copy the server will not delete moves to `MediaCleanup`
  with its key, and the row goes with its files; it is asked again an hour later, doubling to a
  day, for as long as it takes. A 404 counts as deleted.
- **Redirects keep their deadline.** The hardened client builds the next hop with its execution
  context, as Ktor's own redirect plugin does, so the caller's timeout and cancellation hold.
- **Closing the session.** Every libtorrent call goes through a gate; closing shuts it, waits for
  calls already through, stops the alert coroutine, and fails every fetch still waiting with
  `TorrentStoppedException`, before the session closes.
- **Signalling state.** A torrent's offer rounds go when it stops, and stale rounds and offers are
  pruned on every signal, not only on the next offer.
- **Thread files.** The thread panel draws a message's files, as the transcript does.
- **One media proposal at a time.** In a governed room, a change to peer-to-peer files is refused
  while one at the same epoch still waits for signatures, and the setting ignores a tap while the
  last is on its way.

And three smaller ones: the composer takes a file's caption and clears it when the send starts, so
what is typed during an upload survives, and puts it back if the send fails; a NIP-17 file's
caption goes as the message after it, since kind 15 has nowhere for words; and a ThumbHash of hex
digits alone is read as hex, since every hex digit is a base64 character too. A file a receiver
fetched from Blossom and seeds again names no web seed either (D5).

Two reviews against `0c8f4c23` found seven more, and blank lines left at the end of nine files:

- **A removal and a signal crossing.** The relay read the roster, then sent or delivered, and a
  commit could land between the two. Every effect now runs through `MembershipFence`, by room and
  by the person it concerns: a wrap's publication, and a peer's signal handed to the tracker. The
  one place a commit's membership lands, `processGroupMembershipChanges`, tells the fence the room's
  members before it writes them. That call returns only once any effect for someone removed has been cancelled
  and has finished. No effect for them starts afterwards. The sibling-room materializer does the same.
- **A re-key's old copies.** The swap that deletes the old rows records their Blossom copies in
  `MediaCleanup`, with their keys, due at once, in the same transaction. A process that dies before
  the clean-up after it still leaves the sweeper what it needs.
- **The seeding cap.** A row's seeding end is cleared only once its torrent has stopped and its
  ciphertext is gone, or kept for another attachment. A stop or delete that fails, or a file a
  writer holds, leaves it set, and the next sweep tries again.
- **A torrent's stop.** The engine records each torrent it starts in `TorrentCleanup` and forgets it
  only once a stop succeeds. A send, fetch or re-key whose own stop fails, or is cancelled, leaves
  the record due; the sweeper stops any recorded torrent no live row wants running. A torrent does
  not outlive the process, so the record matters for one that is still running.
- **The size limit.** A sender may send 25 MiB of plaintext, and every fetch was capped at 25 MiB of
  ciphertext, which the cipher's 16-byte tag puts over. Fetches are capped at the plaintext limit
  plus that tag now.
- **HEIF items elsewhere.** An `iloc` entry with a nonzero `data_reference_index` is in another file,
  and its offsets mean nothing in this one. Such a file goes as it is, as does one whose metadata
  item lies outside `mdat` or `idat`, or overlaps another item's bytes.
- **A media proposal whose signing failed.** It will never be signed, so it no longer blocks
  another: the guard counts only proposals whose session is still going, and marks the rest stale.

Three reviews against `f665e56c` found these:

- **The fence came after the engine.** A commit was applied before the fence heard of it.
  `MembershipFence.changing` now wraps the engine's own step: an inbound commit in
  `NostrDao`, and our own in `MarmotEngine.confirmPublished` and `recoverRejectedCommit`.
  The members a commit removes are withdrawn before the engine moves the group, and anything
  running for them is cancelled and waited out. Once the engine is done, whether it applied the
  commit or refused it, the room's members are read back from the group. The relay's roster is now
  the participant rows *and* the live group's members, so a commit applied before its rows are
  written, or across a restart in between, counts at once.
- **A fetch cut off by the process.** Rows left `FETCHING` go back to `PENDING` as an engine starts.
- **Offer targets.** The relay asked the router for a whole round on every offer and took one
  entry, moving the turn on each time, so some members were asked twice and others never. The
  router now names one target per offer: the sender first, then the others in turn.
- **The router's map** is written only under the relay's lock, as it is read.
- **A signal for another profile.** Each signal the gift-wrap pipeline opens carries the identity
  it was opened for, and an engine takes only its own.
- **HEIF items built from items.** A file with any `construction_method` 2 extent is left as it is,
  since that item could be built from the metadata's bytes.
- **The schema.** v71 is back to what a device first ran. v72 adds the two `ChatAttachment` columns
  and the two cleanup tables, by a migration that adds only what is missing. It brings any of the
  v71s this branch regenerated in place to the same v72.
- **A received file seeded again after a restart** names no web seed; only this device's own copy
  does (D5). An oversize torrent is removed before its fetch hears of the failure.
- **libtorrent-kmp.** CMake's FindOpenSSL took the static dependencies from the host's `openssl.pc`,
  and the CI image's OpenSSL names jitterentropy and zstd, which the Android link cannot find. pkg-config
  now sees only the `.pc` files of the OpenSSL built for the target. On Windows, the native tasks are
  skipped with a warning instead of failing the build's configuration.
