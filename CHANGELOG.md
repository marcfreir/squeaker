# Changelog

## v1.0.0-beta.1 (unreleased)

First public test build.

### Messenger
- Peer-to-peer, end-to-end encrypted chats (authenticated X25519 handshake, AES-256-GCM)
- MSN-style Nudge: window shake plus a buzz or your own sound (WAV, MP3, OGG, FLAC, AIFF)
- Presence (Online, Busy, Away, Be right back, Appear offline) and personal messages
- File transfer in verified pieces, from several peers at once, resumable
- Communities with channels, a shared file library and sender-key encryption
- Delete for me / delete for everyone, right-click menus, Open / Show in folder for files
- Safety numbers, invite codes, optional discovery on the local network

### Storage
- SqueakDB: Squeaker's own encrypted, append-only, crash-safe database
- Keys from your passphrase with Argon2id; older PBKDF2 test databases are upgraded automatically

### Platform
- Squeak protocol v0.1 draft and the `:protocol` Kotlin Multiplatform module (libsodium)
- Installers for Windows (.msi), macOS (.dmg), Debian/Ubuntu (.deb) and a portable Linux .tar.gz
