package app.squeaker.ui.state

import app.squeaker.core.NudgeResult
import app.squeaker.core.model.DeliveryState
import app.squeaker.core.model.Governance.Action
import app.squeaker.core.model.MemberStatus
import app.squeaker.core.model.StrikeLevel
import app.squeaker.core.model.MessageKind
import app.squeaker.core.model.Presence
import app.squeaker.core.model.Role
import app.squeaker.core.model.TransferDirection
import app.squeaker.core.model.TransferStatus
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.Calendar

/** Sample data so the UI can be explored (and screenshotted) without peers or a database. */
class DemoController : AppController {

    private fun at(h: Int, m: Int): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m); set(Calendar.SECOND, 0)
    }.timeInMillis

    private val meId = "me"
    override val me = MutableStateFlow(MeUi(meId, "Eric Thompson", Presence.ONLINE, "♪ Listening to: Daft Punk – Digital Love", "sq1qd7k2m4xvbn3ht5wpcz6arfy8eu2ljs9g4hn7tq3kz5wmc6pxa2b"))

    override val contacts = MutableStateFlow(
        listOf(
            ContactUi("jimmy", "Jimmy Supremo", Presence.ONLINE, "Beach this weekend? 🏖️", "Haha you nudged me 😂", at(14, 32), 0, true, true),
            ContactUi("john", "John Carter", Presence.BUSY, "Deadline mode. Nudge at your own risk", "📎 trip-photos.zip", at(13, 5), 2, true, false),
            ContactUi("sophie", "Sophie Bennett", Presence.AWAY, "brb, coffee ☕", "See you at 8!", at(11, 47), 0, false, false),
            ContactUi("liam", "Liam Foster", Presence.ONLINE, "Building a synth 🎹", "Sent you the patch files", at(9, 20), 1, true, false),
            ContactUi("mia", "Mia Chen", Presence.BE_RIGHT_BACK, "", "Thanks!! 💜", at(8, 2), 0, false, false),
            ContactUi("noah", "Noah Reed", Presence.OFFLINE, "Off the grid until Monday", "ok 👍", at(7, 15), 0, true, false, lastSeen = System.currentTimeMillis() - 3 * 3600_000L),
            ContactUi("grace", "Grace Miller", Presence.OFFLINE, "", "Did you get the invite?", at(6, 40), 0, false, false),
        ),
    )

    private val tripFile = FileUi("f1", "trip-photos.zip", 248_000_000, 0.64f, TransferStatus.ACTIVE, TransferDirection.DOWNLOAD, 3_400_000, 3)
    private val synthFile = FileUi("f2", "analog-patches.syx", 1_200_000, 1f, TransferStatus.COMPLETED, TransferDirection.DOWNLOAD, 0, 1)
    private val mixFile = FileUi("f3", "summer-mix-2026.flac", 96_400_000, 1f, TransferStatus.SEEDING, TransferDirection.UPLOAD, 820_000, 2)

    private val chats = mutableMapOf(
        "jimmy" to MutableStateFlow(
            listOf(
                MessageUi("1", false, "jimmy", "Jimmy Supremo", at(14, 12), MessageKind.TEXT, "Ericcc are you there?", DeliveryState.READ),
                MessageUi("2", false, "jimmy", "Jimmy Supremo", at(14, 12), MessageKind.TEXT, "I found the old MSN emoticons pack 😂", DeliveryState.READ),
                MessageUi("3", true, meId, "Eric Thompson", at(14, 15), MessageKind.TEXT, "No wayyy 😄 send it!", DeliveryState.READ),
                MessageUi("4", false, "jimmy", "Jimmy Supremo", at(14, 16), MessageKind.FILE, "msn-emoticons.zip", DeliveryState.READ,
                    FileUi("f0", "msn-emoticons.zip", 3_800_000, 1f, TransferStatus.COMPLETED, TransferDirection.DOWNLOAD, 0, 1)),
                MessageUi("5", true, meId, "Eric Thompson", at(14, 21), MessageKind.TEXT, "This is pure 2005 nostalgia. And everything stays on our own computers now, no server in between 💜", DeliveryState.READ),
                MessageUi("6", false, "jimmy", "Jimmy Supremo", at(14, 24), MessageKind.TEXT, "Best part: the Nudge is back.", DeliveryState.READ),
                MessageUi("7", true, meId, "Eric Thompson", at(14, 30), MessageKind.NUDGE, "You have just sent a Nudge!", DeliveryState.READ),
                MessageUi("8", false, "jimmy", "Jimmy Supremo", at(14, 32), MessageKind.TEXT, "Haha you nudged me 😂 my whole window shook", DeliveryState.READ),
                MessageUi("9", false, "jimmy", "Jimmy Supremo", at(14, 32), MessageKind.NUDGE, "Jimmy Supremo just sent you a Nudge!", DeliveryState.READ),
                MessageUi("10", true, meId, "Eric Thompson", at(14, 33), MessageKind.TEXT, "Payback accepted 😎 Beach on Saturday?", DeliveryState.DELIVERED),
            ),
        ),
        "john" to MutableStateFlow(
            listOf(
                MessageUi("b1", false, "john", "John Carter", at(12, 58), MessageKind.TEXT, "Here are all the photos from Big Sur", DeliveryState.READ),
                MessageUi("b2", false, "john", "John Carter", at(13, 5), MessageKind.FILE, "trip-photos.zip", DeliveryState.DELIVERED, tripFile),
            ),
        ),
    )

    private fun ch(cid: String, channel: String) = "community/$cid/$channel"

    init {
        chats[ch("c1", "general")] = MutableStateFlow(
            listOf(
                MessageUi("p1", false, "liam", "Liam Foster", at(10, 2), MessageKind.TEXT, "Rehearsal moved to Thursday 7pm, same studio 🎸", DeliveryState.READ),
                MessageUi("p2", false, "sophie", "Sophie Bennett", at(10, 9), MessageKind.TEXT, "Works for me! Bringing the new pedal", DeliveryState.READ),
                MessageUi("p3", true, meId, "Eric Thompson", at(10, 14), MessageKind.TEXT, "Perfect. I uploaded the mix from Saturday, grab it in #files", DeliveryState.READ),
                MessageUi("p4", true, meId, "Eric Thompson", at(10, 14), MessageKind.FILE, "summer-mix-2026.flac", DeliveryState.READ, mixFile),
                MessageUi("p5", false, "jimmy", "Jimmy Supremo", at(10, 31), MessageKind.TEXT, "Downloading from 3 of you at once, this is so fast 😮", DeliveryState.READ),
                MessageUi("p6", false, "liam", "Liam Foster", at(11, 2), MessageKind.FILE, "setlist-final.pdf", DeliveryState.READ,
                    FileUi("f4", "setlist-final.pdf", 420_000, 0f, TransferStatus.OFFERED, TransferDirection.DOWNLOAD, 0, 4)),
            ),
        )
    }

    private val ownerOnMember = listOf(Action.MAKE_ADMIN, Action.TRANSFER_OWNERSHIP, Action.STRIKE, Action.REMOVE, Action.BAN)
    private val ownerOnAdmin = listOf(Action.REMOVE_ADMIN, Action.TRANSFER_OWNERSHIP, Action.STRIKE, Action.REMOVE, Action.BAN)

    override val communities = MutableStateFlow(
        listOf(
            CommunityUi(
                "c1", "Garage Band", "Rehearsals, setlists and recordings", listOf("general", "files", "gigs", "off-topic"),
                listOf(
                    MemberUi(meId, "Eric Thompson", Role.OWNER, Presence.ONLINE),
                    MemberUi("liam", "Liam Foster", Role.ADMIN, Presence.ONLINE, actions = ownerOnAdmin),
                    MemberUi("jimmy", "Jimmy Supremo", Role.MEMBER, Presence.ONLINE, actions = ownerOnMember),
                    MemberUi("sophie", "Sophie Bennett", Role.MEMBER, Presence.AWAY, actions = ownerOnMember),
                    MemberUi(
                        "noah", "Noah Reed", Role.MEMBER, Presence.OFFLINE, actions = ownerOnMember + Action.CLEAR_STRIKES,
                        strikes = listOf(StrikeUi(StrikeLevel.MINOR, "Spamming #gigs with ads", "Liam Foster", at(9, 12))),
                    ),
                    MemberUi("grace", "Grace Miller", Role.MEMBER, Presence.OFFLINE, status = MemberStatus.INVITED,
                        actions = listOf(Action.STRIKE, Action.REMOVE, Action.BAN)),
                ),
                isOwner = true, unread = 3,
                banned = listOf(BannedUi("spam", "Promo Bot 3000", "3 strike points: posting scam links", "Liam Foster", at(8, 3))),
            ),
            CommunityUi(
                "c4", "Retro Gamers", "LAN parties and speedruns", listOf("general", "files"),
                listOf(
                    MemberUi("mia", "Mia Chen", Role.OWNER, Presence.BE_RIGHT_BACK),
                    MemberUi(meId, "Eric Thompson", Role.MEMBER, Presence.ONLINE, status = MemberStatus.INVITED),
                ),
                isOwner = false, myRole = null, invited = true, invitedBy = "Mia Chen", canInvite = false, canUnban = false,
            ),
            CommunityUi("c2", "Photo Club", "Weekly photo walks", listOf("general", "files"), emptyList(), false, 0),
            CommunityUi("c3", "Family", "", listOf("general", "files"), emptyList(), false, 12),
        ),
    )

    override val transfers = MutableStateFlow(
        listOf(
            tripFile,
            FileUi("f5", "ubuntu-26.04-desktop.iso", 6_100_000_000, 0.31f, TransferStatus.ACTIVE, TransferDirection.DOWNLOAD, 7_800_000, 5),
            mixFile,
            FileUi("f6", "thesis-final-v7.docx", 2_400_000, 0.82f, TransferStatus.WAITING_FOR_PEERS, TransferDirection.DOWNLOAD, 0, 0),
            synthFile,
            FileUi("f4", "setlist-final.pdf", 420_000, 0f, TransferStatus.OFFERED, TransferDirection.DOWNLOAD, 0, 4),
        ),
    )

    override val settings = MutableStateFlow(SettingsUi(endpoints = listOf("192.168.0.42:47800", "10.8.0.3:47800")))
    override val nearby = MutableStateFlow(listOf(NearbyUi("x", "Oliver (Living room PC)", "192.168.0.17:47800")))
    private val _events = MutableSharedFlow<UiEvent>(extraBufferCapacity = 8)
    override val events: SharedFlow<UiEvent> = _events

    override fun messages(conversationId: String): StateFlow<List<MessageUi>> = chats.getOrPut(conversationId) { MutableStateFlow(emptyList()) }
    override fun typing(conversationId: String): StateFlow<Boolean> = MutableStateFlow(conversationId == "jimmy")

    override fun sendText(conversationId: String, text: String) {
        val m = MessageUi(System.nanoTime().toString(), true, meId, me.value.name, System.currentTimeMillis(), MessageKind.TEXT, Emoticons.apply(text), DeliveryState.SENT)
        (chats.getOrPut(conversationId) { MutableStateFlow(emptyList()) }).update { it + m }
    }

    override fun sendNudge(conversationId: String): NudgeResult {
        val m = MessageUi(System.nanoTime().toString(), true, meId, me.value.name, System.currentTimeMillis(), MessageKind.NUDGE, "You have just sent a Nudge!", DeliveryState.SENT)
        (chats.getOrPut(conversationId) { MutableStateFlow(emptyList()) }).update { it + m }
        _events.tryEmit(UiEvent.Nudge(conversationId, me.value.name, incoming = false))
        return NudgeResult.SENT
    }

    override fun sendFile(conversationId: String, file: File) {}
    override fun notifyTyping(conversationId: String) {}
    override fun deleteMessage(conversationId: String, messageId: String, forEveryone: Boolean) {
        chats[conversationId]?.update { list -> list.filterNot { it.id == messageId } }
    }
    override fun markRead(conversationId: String) {
        contacts.update { l -> l.map { if (it.id == conversationId) it.copy(unread = 0) else it } }
    }
    override fun acceptFile(fileId: String) {}
    override fun pauseFile(fileId: String) {}
    override fun cancelFile(fileId: String) {}
    override fun setPresence(p: Presence) { me.update { it.copy(presence = p) } }
    override fun setPersonalMessage(text: String) { me.update { it.copy(personalMessage = text) } }
    override fun setDisplayName(name: String) { me.update { it.copy(name = name) } }
    private var demoInvite = InviteUi("squeak:AAAADnNxdWVhay1jYXJkLXYyAAAADUVyaWMgVGhvbXBzb24…demo", System.currentTimeMillis() + 23 * 3600_000L + 12 * 60_000L)
    override fun myInvite(forceNew: Boolean): InviteUi {
        if (forceNew) demoInvite = demoInvite.copy(expiresAt = System.currentTimeMillis() + 24 * 3600_000L)
        return demoInvite
    }
    override val requests = MutableStateFlow(listOf(RequestUi("oliver2", "Oliver Brooks")))
    override val avatars = MutableStateFlow<Map<String, androidx.compose.ui.graphics.ImageBitmap>>(emptyMap())
    override fun deleteContact(contactId: String, deleteHistory: Boolean) {
        contacts.update { l -> l.filterNot { it.id == contactId } }
    }
    override fun setMyAvatar(file: File?): String? = null
    override fun connectionReport(): String = "Squeaker connection report (demo)\nMe: port 47800, listening: yes\n• Jimmy Supremo: connected"
    override val consoleLines = MutableStateFlow(listOf(
        "Squeaker console. Type help for commands. Message contents are never shown here.",
        "19:42:01.118  ---- Squeaker started ----",
        "19:42:01.402  dialed 7Hq2Lx at 192.168.0.23:47800",
        "19:42:01.415  link 7Hq2Lx up (out)",
        "19:42:03.990  message ← Jimmy Supremo (7Hq2Lx)  41 chars",
        "19:42:04.120  file → Sophie Bennett (Qm81aZ)  rehearsal-take3.mp3  8.4 MB  offered",
        "19:42:09.551  transfer upload: rehearsal-take3.mp3  active  (8.4 MB)",
        "> ping jimmy",
        "ping Jimmy Supremo…",
        "19:42:12.004  pong from Jimmy Supremo: 4 ms",
        "> traffic",
        "  peer                               in        out  frames in/out   rtt",
        "  Jimmy Supremo (7Hq2Lx)          18.2 KB     9.7 KB  212/198        4 ms",
        "  Sophie Bennett (Qm81aZ)          3.1 KB     6.2 MB  40/811         12 ms",
    ))
    override fun runCommand(line: String) { consoleLines.update { it + "> $line" + "(demo) commands run in the real app" } }
    override fun completeCommand(prefix: String) = listOf("help", "status", "peers", "ping", "probe").filter { it.startsWith(prefix) }
    override fun reconnect() { _events.tryEmit(UiEvent.Toast("Reconnecting…")) }
    override fun addContact(code: String): Result<String> = Result.failure(IllegalArgumentException("Demo mode"))
    override fun acceptRequest(peerId: String) { requests.update { l -> l.filterNot { it.id == peerId } } }
    override fun declineRequest(peerId: String) { requests.update { l -> l.filterNot { it.id == peerId } } }
    override fun safetyNumber(contactId: String) = "05123 88412 97310 44021 61937 20548 77310 02945 51862 39017 64420 18853"
    override fun setVerified(contactId: String, verified: Boolean) {}
    override fun createCommunity(name: String, description: String) = "c1"
    override fun invite(communityId: String, contactId: String): String? = null
    override fun acceptInvitation(communityId: String): String? {
        communities.update { l -> l.map { if (it.id == communityId) it.copy(invited = false, myRole = Role.MEMBER,
            members = it.members.map { m -> if (m.id == meId) m.copy(status = MemberStatus.ACTIVE) else m }) else it } }
        return null
    }
    override fun declineInvitation(communityId: String): String? { communities.update { l -> l.filterNot { it.id == communityId } }; return null }
    override fun leaveCommunity(communityId: String): String? = declineInvitation(communityId)
    override fun setAdmin(communityId: String, memberId: String, admin: Boolean): String? = null
    override fun transferOwnership(communityId: String, memberId: String): String? = null
    override fun strike(communityId: String, memberId: String, level: StrikeLevel, reason: String, remove: Boolean): String? = null
    override fun clearStrikes(communityId: String, memberId: String): String? = null
    override fun removeMember(communityId: String, memberId: String): String? = null
    override fun ban(communityId: String, memberId: String, reason: String): String? = null
    override fun unban(communityId: String, bannedId: String): String? = null
    override fun postToCommunity(communityId: String, channel: String, text: String) = sendText(ch(communityId, channel), text)
    override fun shareToCommunity(communityId: String, channel: String, file: File) {}
    override fun communityFiles(communityId: String): StateFlow<List<FileUi>> = MutableStateFlow(
        listOf(
            mixFile.copy(sharedBy = "Eric Thompson"),
            FileUi("f4", "setlist-final.pdf", 420_000, 0f, TransferStatus.OFFERED, TransferDirection.DOWNLOAD, 0, 4, "Liam Foster"),
            FileUi("f7", "rehearsal-0412.mp4", 1_340_000_000, 0.47f, TransferStatus.ACTIVE, TransferDirection.DOWNLOAD, 5_200_000, 3, "Sophie Bennett"),
            FileUi("f8", "logo-vector.svg", 88_000, 1f, TransferStatus.COMPLETED, TransferDirection.DOWNLOAD, 0, 2, "Jimmy Supremo"),
        ),
    )
    override fun updateSetting(key: String, value: Boolean) {
        settings.update {
            when (key) {
                "read_receipts" -> it.copy(readReceipts = value)
                "allow_nudges" -> it.copy(allowNudges = value)
                "nudge_sound" -> it.copy(nudgeSound = value)
                "lan_discovery" -> it.copy(lanDiscovery = value)
                "dark_mode" -> it.copy(darkMode = value)
                else -> it
            }
        }
    }
    override fun setAccent(name: String) { settings.update { it.copy(accent = name) } }
    override fun setNudgeSound(file: File?): String? {
        if (file != null) app.squeaker.ui.nudge.Nudge.checkSound(file)?.let { return it }
        settings.update { it.copy(nudgeSoundFile = file?.absolutePath, nudgeSoundName = file?.name) }
        return null
    }
    override fun dbInfo() = DbUi(
        "~/.squeaker/squeaker.sdb", 18_734_112, 4_812, 6_204, 1_392,
        linkedMapOf("messages" to 3_920, "message_keys" to 3_920, "contacts" to 7, "envelopes" to 611, "files" to 14, "communities" to 3, "settings" to 9),
    )
    override fun compactDb() {}
    override fun changePassphrase(newPassphrase: CharArray) {}
    override fun backupDb(target: File) {}
}
