<p align="center"><img src="docs/brand/squeaker_logo.svg" width="360" alt="Squeaker"></p>

<p align="center"><b>Not just another social network.</b><br>Status: on-going</p>

**Squeaker** is one platform with two sides, written in Kotlin:

- a **private messenger** (peer to peer, end-to-end encrypted, with MSN Messenger's **Nudge** brought back), and
- a **simple social network** (squeaks, replies, likes, reposts, follows), carried by the open **Squeak protocol**.

One identity (an Ed25519 key you own) works on both sides. See [docs/PROTOCOL.md](docs/PROTOCOL.md) and [docs/ROADMAP.md](docs/ROADMAP.md).

### Messenger

- **No servers, no accounts, no phone number.** Your identity is a key pair made on your device.
- **End-to-end encrypted.** Every connection is authenticated and forward-secret. Community posts are encrypted with sender keys.
- **Your own database.** `SqueakDB` is an encrypted, append-only, log-structured store written for this app (no SQLite, no third-party engine).
- **Kazaa/ICQ-style file sharing.** Files move directly between peers in hash-verified pieces, from several peers at once, and resume after a restart.
- **Communities.** Channels, a shared file library and members. Posts are gossiped between members, so not everyone has to be online at the same time.
- **Nudge.** Click the vibrating icon above the text box. Your friend's chat window physically shakes on their desktop while a loud buzz plays (or your own sound: WAV, MP3, OGG, FLAC or AIFF).
- **Purple by default**, from the Squeaker bat logo, with a dark mode and other accent colors.

### Social (in progress, see the roadmap)
- Every public action is an **event signed by its author**, so hubs (the servers that relay posts) can't forge or alter anything.
- **Hubs are replaceable.** Your identity is your key, so you can move hubs or run your own and keep your followers.
- Private messages can wait at a hub for an offline friend, **sealed** so the hub can't see the sender or the content.

## Run it

Requires JDK 17+ and internet access on the first build (Gradle downloads Kotlin and Compose).

```bash
./gradlew :app:run          # the real app (data in ~/.squeaker)
./gradlew :app:runDemo      # the UI filled with sample chats, no network or database
./gradlew :app:screenshots  # renders every screen to app/build/screenshots/*.png
./gradlew :core:test        # database + crypto tests
./gradlew :protocol:jvmTest # Squeak protocol tests (signing, sealed mail, timeline rules)
./gradlew :app:packageDistributionForCurrentOS   # .dmg / .msi / .deb installer
```

To try two users on one computer, start a second profile on another port:

```bash
./gradlew :app:run --args="--data $HOME/.squeaker-2 --port 47801"
```

In profile 1, go to **Settings → Your identity**, copy the invite code and paste it in profile 2 under **Add contact** (and the other way round). Then send a Nudge.

## Share a test build

| You're on | Command | You get |
|---|---|---|
| Ubuntu / Debian | `./gradlew :app:packageDeb` | `app/build/compose/binaries/main/deb/squeaker_1.0.0-1_amd64.deb` (install: `sudo apt install ./squeaker_*.deb`) |
| Any Linux | `./gradlew :app:packageTarGz` | `app/build/release/Squeaker-linux.tar.gz` (unpack, run `Squeaker/bin/Squeaker`) |
| Windows | `gradlew.bat :app:packageMsi` | `app\build\compose\binaries\main\msi\Squeaker-1.0.0.msi` |
| macOS | `./gradlew :app:packageDmg` | `app/build/compose/binaries/main/dmg/Squeaker-1.0.0.dmg` |

Each installer bundles its own Java runtime and libsodium, so testers don't need to install anything else. Installers can only be built on their own OS. To get all three without owning three computers, push the project to GitHub and run **Actions → Build installers** (`.github/workflows/release.yml`); pushing a tag like `v1.0.0` also publishes them as a GitHub Release.

**Making a release:** run `./scripts/check.sh`, go through [docs/RELEASE_CHECKLIST.md](docs/RELEASE_CHECKLIST.md), then push a tag like `v1.0.0-beta.1`. GitHub builds everything and prepares a draft release for you to publish.

The builds aren't code-signed yet, so Windows shows "Windows protected your PC" (→ **More info → Run anyway**) and macOS asks you to right-click → **Open** the first time. Signing needs a code-signing certificate (Windows) and an Apple Developer account (macOS).

## Project layout

```
protocol/  Kotlin Multiplatform (commonMain only) + libsodium. Shared by every app and the future hub.
  Codec.kt       deterministic binary encoding, base32
  Sodium.kt      the only file that calls libsodium (Ed25519, BLAKE2b, sealed boxes)
  Identity.kt    SqueakId (sq1…) and SqueakKeys
  Event.kt       signed events, ids, validation, limits
  Kinds.kt       posts, replies, likes, reposts, follows, profiles, deletes, sealed DMs and Nudges
  Hub.kt         filters, app<->hub messages, hub login
  Timeline.kt    feed, threads, counts, followers: the same rules everywhere
core/   the messenger engine, Kotlin/JVM for now (moves to Multiplatform in step 3).
  codec/      Bin.kt               tiny binary encoder/decoder used everywhere
  crypto/     Crypto.kt            JDK primitives: X25519, Ed25519, HKDF, AES-256-GCM, PBKDF2
              Identity.kt          identities, signed contact cards, safety numbers
              SenderKeys.kt        group encryption for communities
  db/         SqueakDB.kt          the database engine
              Store.kt             typed collections (contacts, messages, communities, files…)
  net/        SecureChannel.kt     authenticated, encrypted link over TCP
              PeerNode.kt          listens and dials; each app is client and server at once
              Frames.kt            the wire protocol
              FileSwarm.kt         multi-source, resumable, hash-verified file transfer
              LanDiscovery.kt      optional discovery on the local network
  MessengerService.kt              glues it all together, exposes state as flows
app/    Compose Desktop UI
  ui/theme       purple design system
  ui/screens     unlock, chats, communities, transfers, settings
  ui/nudge       window shake + synthesized buzz
  ui/state       LiveController (real) and DemoController (sample data)
```

## How it works

### Identity & contacts
On first run you pick a display name and a passphrase. Squeaker generates an **X25519** key (key agreement) and an **Ed25519** key (signatures). Your Squeaker ID is a hash of the signing key.

There is no directory to look people up in, so you exchange **invite codes** (`squeak:…`). An invite code is a contact card holding your public keys and IP addresses, signed with your key. Compare **safety numbers** (60 digits, like Signal's) in person to rule out a man-in-the-middle.

### The secure channel (1:1 chats)
Peers connect directly over TCP. The handshake works like SIGMA / TLS 1.3 with self-issued keys:

1. Both sides make fresh ephemeral X25519 keys, so every connection has **forward secrecy**.
2. Both sides sign the whole handshake transcript with their Ed25519 identity key, which gives **mutual authentication**. The caller also checks that the other side is the contact it meant to reach.
3. HKDF turns the shared secret into two AES-256-GCM keys, one per direction, with counter nonces. Frames cannot be replayed, reordered or altered.

Messages sent while your friend is offline wait in your local database and go out when you're both online.

### Communities
A community is a **descriptor signed by its owner**: name, channels and members, with a version number. Every member keeps the newest valid copy.

Posts use **sender keys** (the scheme Signal and WhatsApp use for groups). Each member has a hash-ratchet chain per community and sends it to the other members over the pairwise secure channel. Each post is encrypted with a one-time key and **signed by its author**, so members can relay posts to each other (gossip) without being able to read them as outsiders or alter them. When someone is removed, everyone moves to a new key epoch.

### File transfer
Files are split into 256 KiB pieces, and each piece has a SHA-256 hash in the file's manifest. The file's id is the hash of the whole file. A download:

- asks every connected peer who may share the file ("who has it?"), and requests different pieces from up to 6 at a time per peer,
- checks every piece against its hash and drops bad pieces (and stops asking that peer for them),
- records progress as a bitmap in the database, so it resumes after a restart,
- serves pieces it already has to others while still downloading, like Kazaa or BitTorrent,
- checks the whole-file hash at the end.

### SqueakDB
```
[ 256-byte header ]  magic · version · key derivation (Argon2id) + parameters · salt · sealed key-check
[ record ]*          length · sequence · AES-256-GCM( batch of PUT / DELETE )
```
- **Encrypted at rest:** passphrase → Argon2id (libsodium, 3 passes over 256 MiB) → HKDF → record key. Argon2id needs a lot of memory per guess, which makes passphrase-guessing on GPUs slow and expensive. Without the passphrase the file looks like random bytes, and the passphrase is never stored. Older PBKDF2 databases are re-encrypted with Argon2id automatically the first time they're unlocked.
- **Tamper-evident:** each record's tag covers its sequence number and file offset.
- **Crash-safe:** appends are fsync'd. A half-written record at the end (power loss) is detected on open and cut off.
- **Atomic batches:** a batch is one record, so it is written completely or not at all.
- **Fast:** an in-memory sorted index (collection → key → offset). Keys are designed for range reads, e.g. `chatId|timestamp|msgId`.
- **Compaction** rewrites live data to a new file and swaps it in atomically. **Changing the passphrase** re-encrypts everything the same way.
- **Backup** copies the encrypted file, which still needs your passphrase to open.

### The Nudge
- Click the vibrating-phone **Nudge** button above the text box.
- Your window and your friend's window jiggle across the desktop for about a second (`java.awt.Window.setLocation`). If the window is maximized, the content shakes instead.
- A loud buzz plays on the receiving side. The classic buzz is generated in code from a sawtooth plus a square wave with a fast tremolo. In **Settings → Privacy & Nudges** you can pick your own sound instead (WAV, MP3, OGG, FLAC or AIFF, first 4 seconds); Squeaker keeps a copy in its data folder.
- As in MSN, there is a cooldown ("You cannot send a Nudge so often"). Receivers can turn Nudges off, and Nudges are muted while you're **Busy**.

## Honest limits (things to do next)
- **Reaching people across the internet:** peers connect by IP. That works on the same network, over a VPN between friends (Tailscale, WireGuard), or with a forwarded port. NAT hole-punching (STUN-style, still serverless) is the natural next step.
- **1:1 encryption** is forward-secret per connection, not per message. Adding a Double Ratchet would give per-message forward secrecy and post-compromise security.
- **IP addresses:** connecting directly means your contacts see your IP address, as in any P2P app.
- **Rollback:** the database detects edited or moved records but cannot detect someone restoring an older copy of the whole file.
- **Community roles:** only the owner can change membership in this version.
- **Audit:** this is new cryptographic code. Get it reviewed before trusting it with anything sensitive.

## License

Squeaker is free software under the [GNU Affero General Public License v3.0](LICENSE). The Squeaker name and logo are not covered by the license.

## Contact

If you have any question or tips, please send a message:

<a href="https://t.me/quarksdev"><img src="https://img.shields.io/badge/-Marc@Quarks%20Dev-6200e1?style=flat-square&logo=Telegram&logoColor=white&link=https://t.me/quarksdev" alt="https://t.me/quarksdev" /></a>
