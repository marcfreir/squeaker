# Squeaker roadmap

## Step 1: Foundation ✅ (this version)
- [x] Violet renamed to **Squeaker** (packages, classes, database `SqueakDB`, invite codes `squeak:…`, data folder `~/.squeaker`)
- [x] Logo in the app: window icon, sidebar, unlock screen, empty states; colors taken from the logo
- [x] Squeak protocol spec, v0.1 draft: `docs/PROTOCOL.md`
- [x] `:protocol`, a Kotlin Multiplatform module on libsodium: identities, signed events, posts/replies/likes/reposts/follows/profiles/deletes, sealed-sender mail, hub messages and login, the timeline rules, plus tests
- [x] One identity: the messenger key is also the Squeak ID
- [x] Kotlin 2.4.21, Compose Multiplatform 1.12.2

## Step 2: Hub + social
- [ ] `:hub`: Ktor server on PostgreSQL. WebSocket API from §6, validation, rate limits, sealed mailbox, HTML pages for profiles and posts
- [ ] Social tab in the app: home feed, compose, threads, profiles, likes, reposts, follow / unfollow, hashtags
- [ ] Offline messenger delivery through hubs (sealed DMs and Nudges)
- [ ] Moderation basics: report, mute, block, hub policy page

## Step 3: Everywhere
- [ ] Move `:core` to Kotlin Multiplatform (replace `java.io`/`java.net`/JDK crypto with kotlinx-io, Ktor sockets and libsodium)
- [ ] Android and iOS apps (Compose Multiplatform), with push through hubs
- [ ] Public website served by hubs
- [ ] NAT hole-punching for P2P outside the local network

## Step 4: Bring off-campus users over
- [ ] One-time import: off-campus profile, posts and follows → signed Squeak events made with the user's new key at first login
- [ ] Retire the PHP site (or keep it read-only with redirects to the new profile pages)

## Before a public launch
- [ ] Independent security review of `:protocol` and `:core`. The libsodium Kotlin bindings are marked experimental by their author, so pin the version and follow its updates.
- [ ] Double Ratchet for 1:1 messenger chats (per-message forward secrecy)
