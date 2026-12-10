# Changelog

## v1.0.0-beta.2 (unreleased)

### Fixed
- **Contacts showing as offline when both are online**, messages stuck with the clock icon and "offline" Nudges, after someone restarted the app, a computer slept, or the network changed. Dead links are now detected and replaced, reconnection is automatic and quick, and addresses are remembered across network changes.
- A failure in the reconnect loop or the listening socket could stop connections for the rest of the session.
- A slow peer could block a connection while both sent files at the same time.
- Messages sent just before a connection silently died stayed "sent" forever; unconfirmed messages are now sent again on reconnect (the other side skips duplicates).
- Messages from someone who added you were lost until you accepted them; they now arrive once you accept.
- Squeaker no longer advertises or dials Docker and virtual-machine bridge addresses (like 172.17.0.1), which only reach your own computer.
- A newer version sending something an older one doesn't understand no longer breaks the connection.

### Added
- Invite codes show a live countdown ("Valid for 23 h 12 min"), renew themselves near expiry or when your address changes, and say clearly when a code has expired and who should send a new one. **New code** button.
- **Reconnect** button on offline chats and in Settings, "last seen" times, and a connection log at `logs/network.log` in the data folder.
- Communities: invitations that people accept or decline; admins; transfer ownership; remove members; strikes (Minor, Major, Severe; 3 points = ban), bans and unbans; leave; a line in the chat for every change. Every app checks every change against the rules, so nobody can give themselves powers.
- Home screen with the Squeaker logo, a summary and links; click the logo at the top of the side bar to get there.
- **Delete contact** (right-click a contact, or the ⋯ menu in a chat), optionally with the chat history.
- **Contact requests** stay at the top of your contacts until you accept or decline, with a hint when the name matches someone you already have (for example after they reinstalled).
- **Profile pictures** (Settings → Your profile picture), sent only to contacts and community members.
- **Keep running in the tray** when the window is closed (on by default), so messages and files waiting for offline friends still go out.
- **Copy connection report** in Settings → Network, to troubleshoot connections.
- **Console** (Settings → Network → Show the console): live connections, messages, Nudges and files going in and out (who, type and size, never contents) and commands: `status`, `peers`, `ping`, `connect`, `probe`, `addrs`, `traffic`, `trace on`, `transfers`, `requests`, `accept`, `nudge`, `invite`, `report`, `log`.
- When only one person adds the other, the chat says so: "waiting for them to accept you", or why you're not connected yet.

### Changed
- Communities use a new format. **Communities created with beta 1 can't be opened by beta 2:** create them again. Chats, contacts and files are not affected.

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
