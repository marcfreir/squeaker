# The Squeak Protocol — v0.1 (draft)

Squeaker is one platform with two sides:

- **Messenger**: private chats, Nudges, communities and file sharing. These go **peer to peer** and are end-to-end encrypted.
- **Social**: public squeaks (posts), replies, likes, reposts, follows and profiles. These go through **hubs**: always-on servers that store and relay signed events.

Both sides use **one identity** (an Ed25519 key) and **one data unit** (the signed event). The reference implementation is the `:protocol` Kotlin Multiplatform module. Its tests are the executable version of this document.

> Status: draft. Anything may change until v1.0. After that, event kinds and encodings are permanent.

---

## 1. Design goals

1. **No one owns your identity.** You are your key, not an account on a server. You can switch hubs or run your own and keep your followers.
2. **Hubs can't lie.** Every public action is signed. A hub can refuse or delete events, but it can't forge or alter them.
3. **Private stays private.** Messenger content is end-to-end encrypted. When it passes through a hub (offline delivery), the hub can't see who sent it or what it is.
4. **Simple enough to re-implement.** One binary format, a handful of event kinds, one WebSocket API, and standard libsodium primitives.

## 2. Cryptography

| Use | Primitive (libsodium) |
|---|---|
| Identity, signatures | Ed25519 (`crypto_sign_detached`) |
| Event ids, hashes | BLAKE2b-256 (`crypto_generichash`), with a domain string |
| Encryption to a person | X25519 sealed box (`crypto_box_seal`), with the X25519 key derived from the Ed25519 key |
| Messenger links (P2P) | X25519 ephemeral handshake + AES-256-GCM, see `core/net/SecureChannel.kt` |
| Local database | Argon2id (`crypto_pwhash`) → HKDF → AES-256-GCM, see `core/db/SqueakDB.kt` |

Domain separation: every hash and signature is prefixed by a fixed ASCII label and a zero byte, e.g. `"squeak-event-v1" 0x00 …`. That way a signature made for one purpose can't be reused for another.

## 3. Identities

- **Squeak ID** = the 32-byte Ed25519 public key.
- Text form: `sq1` + RFC 4648 base32 (lowercase, no padding) → 55 characters.
  Example: `sq1qd7k2m4xvbn3ht5wpcz6arfy8eu2ljs9g4hn7tq3kz5wmc6pxa2b`
- The **short handle** (first 8 characters after `sq1`, shown as `@qd7k2m4x`) is only for display.
- The secret is a 32-byte **seed**. Apps store it only inside the encrypted SqueakDB, and may offer it as a backup phrase.
- The messenger's P2P identity uses the **same** Ed25519 key, so a person's chat contact and social profile are provably the same.

## 4. Binary encoding

Fixed-width big-endian integers (`u8`, `u16`, `u32`, `i64`), `bytes` = `u32` length + data, `string` = UTF-8 `bytes`, `list` = `u32` count + items. Readers must reject truncated input, oversize fields, invalid UTF-8 and trailing bytes. Every message therefore has exactly one valid encoding.

## 5. Events

```
event   = u8 version (=1)
          32  author            (Ed25519 public key)
          i64 created_at        (Unix time, milliseconds)
          u16 kind
          list<tag> tags
          bytes content
          64  signature

tag     = string name, list<string> values

id        = BLAKE2b-256( "squeak-event-v1" 0x00 || all fields above except the signature )
signature = Ed25519( "squeak-sig-v1" 0x00 || id )
```

The id is **not** sent. Receivers recompute it, so a sender can't attach a fake id.

**Validation (every app and hub):** version is 1; sizes are within limits; `created_at` is at most 10 minutes in the future; the signature is valid for the recomputed id. Then apply the per-kind rules below.

**Limits:** event ≤ 128 KiB, content ≤ 96 KiB, ≤ 128 tags, ≤ 8 values per tag, ≤ 1 KiB per tag, post text ≤ 1000 characters.

### 5.1 Tags

| Tag | Values | Meaning |
|---|---|---|
| `e` | event id, role? (`root` / `reply`) | refers to an event |
| `p` | squeak id | refers to a person (mention, recipient, target's author) |
| `t` | topic | hashtag, lowercase, no `#` |
| `f` | file id (SHA-256 hex), name, size, mime | attached file; fetched in pieces like messenger files |
| `cw` | text | content warning |
| `hub` | URL | used by hub lists and hub login |

### 5.2 Kinds

| Kind | Name | Content | Tags | Rules |
|---|---|---|---|---|
| 1 | POST (a squeak) | UTF-8 text | `t`, `p`, `f`; replies add `e root` + `e reply` | a reply keeps the thread root and its direct parent |
| 2 | REPOST | empty, or quote text | `e` target, `p` target author | one per person per target (newest wins) |
| 3 | LIKE | reaction emoji (default 💜) | `e` target, `p` target author | one per person per target (newest wins) |
| 5 | DELETE | optional reason | `e` ids | applies only to events by the same author; undoing a like or repost is deleting it |
| 6 | REPORT | reason | `e` and/or `p` | for hub moderators; never shown in timelines |
| 1000 | SEALED | sealed box | `p` recipient | envelope for private events (§7) |
| 1001 | DIRECT_MESSAGE | UTF-8 text | `p` recipient | only ever inside SEALED |
| 1002 | NUDGE | empty | `p` recipient | only inside SEALED; receivers drop Nudges older than ~1 minute |
| 10000 | PROFILE | encoded profile | | replaceable |
| 10001 | FOLLOWS | empty | `p` per followed person | replaceable; it's the full list |
| 10002 | HUB_LIST | empty | `hub` per URL | replaceable; where to find this author |
| 22242 | HUB_AUTH | empty | `hub`, `challenge` | login proof, never stored (§6.2) |

**Replaceable** (10000–19999): only the newest event per (author, kind) counts. Hubs may drop older ones.

**Profile encoding:** `string name (≤64 chars)`, `string bio (≤400)`, then three optional strings (each a `u8` present-flag): avatar file id, website, location.

### 5.3 Counting (so every app shows the same numbers)

- Likes and reposts: at most one per (person, target); the newest counts; a valid DELETE removes it.
- Replies: posts whose `e … reply` tag points at the target.
- A DELETE that arrives **before** its target is remembered. When the target arrives, the DELETE applies only if both have the same author. Forged early deletes are ignored.

The reference logic is `Timeline.kt`.

## 6. Hubs

A hub is a server that stores events and passes them on. Anyone can run one. Users publish to one or more hubs and list them in their HUB_LIST. Apps read from the hubs of the people they follow.

### 6.1 Transport

Binary WebSocket at `wss://<host>/squeak/v1`. One frame = one message = a `u8` type plus fields:

| Type | Direction | Fields |
|---|---|---|
| 1 PUBLISH | app → hub | bytes event |
| 2 SUBSCRIBE | app → hub | string sub_id, list<filter> |
| 3 CLOSE | app → hub | string sub_id |
| 4 AUTH | app → hub | bytes event (kind 22242) |
| 10 OK | hub → app | 32 event id, bool accepted, string message |
| 11 EVENT | hub → app | string sub_id, bytes event |
| 12 END_OF_STORED | hub → app | string sub_id |
| 13 CHALLENGE | hub → app | bytes nonce |
| 14 NOTICE | hub → app | string text |

```
filter = list<32> ids, list<32> authors, list<u16> kinds,
         list<(string name, list<string> values)> tags,
         i64 since (-1 = none), i64 until (-1 = none), u32 limit (≤500)
```

A filter matches when every non-empty field matches (any listed value is enough). Tag filters look at a tag's first value.

Public pages (profiles, posts, threads) are also served as plain HTML at `https://<host>/@<handle>` and `https://<host>/s/<event id>`, so links work in any browser and in search engines.

### 6.2 Login (needed only for your own sealed mailbox)

The hub sends CHALLENGE with 32 random bytes. The app answers with AUTH: a HUB_AUTH event naming the hub URL and the nonce, signed within the last 5 minutes. The hub then knows which Squeak ID is connected.

**Rule:** a hub only sends SEALED events tagged `p = X` to a connection logged in as X.

### 6.3 What hubs must do

- Validate every event (§5) before storing or relaying it, and answer OK with `accepted=false` and a reason when rejecting.
- Apply DELETE and replaceable rules.
- Rate-limit by connection and by author. Hubs may require proof-of-work, an invite or payment from new authors. That's their policy, not part of the protocol.
- Publish a policy page (`https://<host>/policy`) covering moderation, retention and the size of the sealed mailbox.

## 7. Private events through hubs ("sealed sender")

The messenger normally talks directly peer to peer. When the other person is offline, the app may leave the message at their hubs:

1. Build the real event (DIRECT_MESSAGE or NUDGE), signed by the sender and tagged `p = recipient`.
2. Encrypt its full encoding with `crypto_box_seal` to the recipient's X25519 key (derived from their Ed25519 Squeak ID).
3. Wrap it in a SEALED event signed by a **fresh throwaway key**, tagged `p = recipient`, with `created_at` moved up to 2 minutes earlier.

The hub sees only "someone left something for X, around this time". The recipient opens it, verifies the inner event's signature, and checks that the inner event is addressed to them. That check stops a sealed copy from being re-sent to someone else. Apps drop duplicate inner ids (replays).

## 8. Messenger (peer to peer)

Unchanged from the messenger design; summarized here for completeness:

- **Link:** SIGMA-style handshake with ephemeral X25519 and Ed25519 signatures over the transcript, then AES-256-GCM frames with counter nonces (`SecureChannel.kt`).
- **Frames:** profile and presence, text, delivery and read acks, typing, **Nudge**, file offers and pieces, community updates, sender keys, group posts, sync (`Frames.kt`).
- **Communities:** a chain of signed versions (below), plus sender-key group encryption with signed posts, relayed member to member (`SenderKeys.kt`).
- **Files:** 256 KiB pieces, each SHA-256 checked, downloaded from several peers at once, resumable (`FileSwarm.kt`).

### 8.1 Connections that stay up

- Each link sends a ping every 15 s. A link with no traffic for 50 s, or stuck writing for 20 s, is closed; reads time out after 75 s. This catches links that died silently (a laptop went to sleep, Wi-Fi changed, a router dropped the connection).
- When two links to the same person exist, the **newer one wins**, unless both were opened within 10 s of each other from opposite sides, in which case the link opened by the smaller identity id is kept. (Beta 1 kept the older link, which after a restart or sleep was usually the dead one, so everyone stayed "offline".)
- Apps redial everyone who isn't connected every 10 s, 2 s after a link drops, and at once when their own addresses change. Each side remembers up to 10 addresses per contact, newest first.
- Every link event is written to `logs/network.log` in the app's data folder (no message content).

### 8.2 Invite codes

`squeak-card-v2`: display name, identity, addresses, `issuedAt` and `expiresAt`, all signed. Apps refuse a code after `expiresAt` (default: 24 h after it was made) and show who should send a new one. Beta 1 codes (`squeak-card-v1`) are accepted for 24 h after they were made.

### 8.3 Community governance

A community is a chain of versions `squeak-community-v2`: id, name, description, version number, members (identity, name, role, status, who invited them, strikes), bans, channels, creation time, and the identity of the member who made and signed this version.

Every app checks every new version against the one before it (`Governance.check`) and ignores it if any rule is broken:

| Who signs | May |
|---|---|
| Owner | anything that keeps the rules below; hand over ownership (becomes admin) |
| Admin | invite; edit name, description, channels; strike, remove or ban **members** |
| Member | leave; update their own name and addresses |
| Invited | accept (status becomes active) or decline (remove themselves) |

Always: one active owner; versions go up by exactly one; nobody is added except as *invited*, and only the invited person can accept; banned people can't be members or be invited; new strikes and bans name the signer; reaching 3 strike points (Minor 1, Major 2, Severe 3) means the person is removed and banned in that same version; only the owner unbans or clears strikes.

New members ask for the whole chain (`CommunityChainRequest` / `CommunityChain`, up to 200 versions per frame) and check it from version 1. Invited people only talk to whoever invited them until they accept, and get no sender keys or posts. When an active member leaves or is removed, everyone starts a new sender-key epoch. If two admins make the same version number at once, every app keeps the one with the smaller SHA-256 of its encoding, so all apps agree; the other change is dropped and its author is told to try again.

The same file manifests are used for social `f` tags. An image attached to a public squeak is fetched in pieces from the author, hubs or anyone who already has it.

## 9. Versioning

- Event `version` byte, hub path `/squeak/v1`, and domain labels ending in `-v1`.
- Unknown kinds must be stored and relayed by hubs, and ignored by apps that don't understand them.
- New tags are allowed at any time. Apps ignore tags they don't know.

## 10. Prior art

Squeak's event model is close to Nostr's (signed events, relays, filters) and shares goals with Bluesky's AT Protocol (portable identity). It differs by using binary encoding, BLAKE2b ids with domain separation, a built-in sealed-sender mailbox, and a peer-to-peer messenger that doesn't depend on hubs at all. Bridges to both are possible later.
