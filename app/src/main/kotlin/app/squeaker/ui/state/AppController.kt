package app.squeaker.ui.state

import androidx.compose.ui.graphics.ImageBitmap
import app.squeaker.core.NudgeResult
import app.squeaker.core.model.DeliveryState
import app.squeaker.core.model.Governance
import app.squeaker.core.model.MemberStatus
import app.squeaker.core.model.MessageKind
import app.squeaker.core.model.Presence
import app.squeaker.core.model.Role
import app.squeaker.core.model.StrikeLevel
import app.squeaker.core.model.TransferDirection
import app.squeaker.core.model.TransferStatus
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

data class MeUi(val id: String, val name: String, val presence: Presence, val personalMessage: String, val squeakId: String = "")

data class ContactUi(
    val id: String,
    val name: String,
    val presence: Presence,
    val personalMessage: String,
    val lastMessage: String,
    val lastTime: Long,
    val unread: Int,
    val verified: Boolean,
    val typing: Boolean,
    /** When we last had a live link to them (0 = not since the app started). */
    val lastSeen: Long = 0,
    /** Connected, but they haven't accepted you as a contact yet. */
    val awaitingAcceptance: Boolean = false,
)

/** Someone who connected and wants to be your contact. [sameNameAs]: an existing contact with the same name (maybe their old profile). */
data class RequestUi(val id: String, val name: String, val sameNameAs: String? = null)

/** Your invite code and when it stops working. */
data class InviteUi(val code: String, val expiresAt: Long)

data class FileUi(
    val fileId: String,
    val name: String,
    val size: Long,
    val progress: Float,
    val status: TransferStatus,
    val direction: TransferDirection,
    val bytesPerSecond: Long,
    val sources: Int,
    val sharedBy: String = "",
    /** Where the file is on this computer (finished downloads and files you shared), if anywhere. */
    val localPath: String? = null,
)

data class MessageUi(
    val id: String,
    val mine: Boolean,
    val authorId: String,
    val authorName: String,
    val time: Long,
    val kind: MessageKind,
    val text: String,
    val state: DeliveryState,
    val file: FileUi? = null,
)

data class StrikeUi(val level: StrikeLevel, val reason: String, val byName: String, val at: Long)

data class MemberUi(
    val id: String,
    val name: String,
    val role: Role,
    val presence: Presence,
    val status: MemberStatus = MemberStatus.ACTIVE,
    val strikes: List<StrikeUi> = emptyList(),
    /** What you may do to this member (empty for yourself and when you have no rights over them). */
    val actions: List<Governance.Action> = emptyList(),
) {
    val strikePoints get() = strikes.sumOf { it.level.points }
}

data class BannedUi(val id: String, val name: String, val reason: String, val byName: String, val at: Long)

data class CommunityUi(
    val id: String,
    val name: String,
    val description: String,
    val channels: List<String>,
    val members: List<MemberUi>,
    val isOwner: Boolean,
    val unread: Int = 0,
    /** Your role, or null while you're only invited. */
    val myRole: Role? = if (isOwner) Role.OWNER else Role.MEMBER,
    /** You were invited and haven't answered yet. */
    val invited: Boolean = false,
    val invitedBy: String = "",
    val banned: List<BannedUi> = emptyList(),
    val canInvite: Boolean = isOwner,
    val canUnban: Boolean = isOwner,
) {
    val activeMembers get() = members.filter { it.status == MemberStatus.ACTIVE }
}

data class DbUi(
    val path: String,
    val fileBytes: Long,
    val liveKeys: Int,
    val records: Long,
    val deadRecords: Long,
    val collections: Map<String, Int>,
)

data class SettingsUi(
    val readReceipts: Boolean = true,
    val allowNudges: Boolean = true,
    val nudgeSound: Boolean = true,
    /** Path of the user's own Nudge sound, or null for the classic buzz. */
    val nudgeSoundFile: String? = null,
    /** Original file name of that sound, for display. */
    val nudgeSoundName: String? = null,
    val lanDiscovery: Boolean = false,
    /** Closing the window keeps Squeaker running in the tray, so waiting messages still go out. */
    val keepRunning: Boolean = true,
    /** Show the Console tab (network activity and commands). */
    val showConsole: Boolean = false,
    val darkMode: Boolean = false,
    val accent: String = "SQUEAKER",
    val port: Int = 47800,
    val endpoints: List<String> = emptyList(),
)

data class NearbyUi(val id: String, val name: String, val address: String)

sealed interface UiEvent {
    data class Nudge(val conversationId: String, val fromName: String, val incoming: Boolean) : UiEvent
    data class Toast(val text: String) : UiEvent
    data class ContactRequest(val peerId: String, val name: String) : UiEvent
    data class CommunityInvite(val communityId: String, val name: String, val invitedBy: String) : UiEvent
}

/**
 * Everything the UI needs. [LiveController] runs it on top of the real P2P service;
 * [DemoController] feeds sample data for screenshots and `runDemo`.
 */
interface AppController {
    val me: StateFlow<MeUi>
    val contacts: StateFlow<List<ContactUi>>
    val communities: StateFlow<List<CommunityUi>>
    val transfers: StateFlow<List<FileUi>>
    val settings: StateFlow<SettingsUi>
    val nearby: StateFlow<List<NearbyUi>>
    /** People who added you and are waiting for you to accept. */
    val requests: StateFlow<List<RequestUi>>
    /** Profile pictures by id (yours too). Used by [app.squeaker.ui.components.Avatar]. */
    val avatars: StateFlow<Map<String, ImageBitmap>>
    val events: SharedFlow<UiEvent>

    fun messages(conversationId: String): StateFlow<List<MessageUi>>
    fun typing(conversationId: String): StateFlow<Boolean>

    fun sendText(conversationId: String, text: String)
    fun sendNudge(conversationId: String): NudgeResult
    fun sendFile(conversationId: String, file: File)
    fun notifyTyping(conversationId: String)

    /** Deletes on this device; [forEveryone] also removes it from the other person's app (own messages, direct chats). */
    fun deleteMessage(conversationId: String, messageId: String, forEveryone: Boolean)
    fun markRead(conversationId: String)

    fun acceptFile(fileId: String)
    fun pauseFile(fileId: String)
    fun cancelFile(fileId: String)

    fun setPresence(p: Presence)
    fun setPersonalMessage(text: String)
    fun setDisplayName(name: String)

    /** Your current invite code; renewed automatically near expiry or when your addresses change. [forceNew] makes a new one now. */
    fun myInvite(forceNew: Boolean = false): InviteUi
    /** Try to reach everyone right now (after waking from sleep, changing Wi-Fi, …). */
    fun reconnect()
    fun addContact(code: String): Result<String>
    fun acceptRequest(peerId: String)
    fun declineRequest(peerId: String)
    /** Removes the contact (and with [deleteHistory], your chat with them) from this device. */
    fun deleteContact(contactId: String, deleteHistory: Boolean)
    /** Sets your profile picture (null removes it). Returns an error message, or null if it worked. */
    fun setMyAvatar(file: File?): String?
    /** A text you can copy and send when people can't connect: addresses, versions, recent connection events. */
    fun connectionReport(): String

    /** Console: everything shown so far (newest last), and running a command line. */
    val consoleLines: StateFlow<List<String>>
    fun runCommand(line: String)
    /** Command names starting with [prefix], for Tab completion. */
    fun completeCommand(prefix: String): List<String>
    fun safetyNumber(contactId: String): String
    fun setVerified(contactId: String, verified: Boolean)

    fun createCommunity(name: String, description: String): String
    /** Each returns an error message, or null when it worked. */
    fun invite(communityId: String, contactId: String): String?
    fun acceptInvitation(communityId: String): String?
    fun declineInvitation(communityId: String): String?
    fun leaveCommunity(communityId: String): String?
    fun setAdmin(communityId: String, memberId: String, admin: Boolean): String?
    fun transferOwnership(communityId: String, memberId: String): String?
    fun strike(communityId: String, memberId: String, level: StrikeLevel, reason: String, remove: Boolean): String?
    fun clearStrikes(communityId: String, memberId: String): String?
    fun removeMember(communityId: String, memberId: String): String?
    fun ban(communityId: String, memberId: String, reason: String): String?
    fun unban(communityId: String, bannedId: String): String?
    fun postToCommunity(communityId: String, channel: String, text: String)
    fun shareToCommunity(communityId: String, channel: String, file: File)
    fun communityFiles(communityId: String): StateFlow<List<FileUi>>

    fun updateSetting(key: String, value: Boolean)
    fun setAccent(name: String)

    /** Uses [file] as the Nudge sound (null = classic buzz). Returns an error message, or null if it worked. */
    fun setNudgeSound(file: File?): String?
    fun dbInfo(): DbUi
    fun compactDb()
    fun changePassphrase(newPassphrase: CharArray)
    fun backupDb(target: File)
}

/** MSN-style text emoticons are turned into emoji when sending. */
object Emoticons {
    val map = linkedMapOf(
        ":)" to "🙂", ":-)" to "🙂", ":D" to "😄", ";)" to "😉", ":(" to "🙁", ":P" to "😛", ":O" to "😮",
        "(H)" to "😎", ":@" to "😠", ":$" to "😳", ":S" to "😕", ":'(" to "😢", "(L)" to "💜", "(Y)" to "👍",
        "(N)" to "👎", "(K)" to "💋", "(F)" to "🌹", "(*)" to "⭐", "(8)" to "🎵", "(C)" to "☕", "(B)" to "🍺",
        "(^)" to "🎂", "(G)" to "🎁", "(I)" to "💡", "(Z)" to "🙋‍♂️", "(X)" to "🙋‍♀️", "(sn)" to "🐌", "(pi)" to "🍕",
    )

    val picker = listOf(
        "🙂", "😄", "😉", "😛", "😮", "😎", "😳", "😕", "🙁", "😢", "😠", "😂",
        "😍", "🥰", "🤔", "😴", "🤩", "😇", "🥳", "🤗", "💜", "👍", "👎", "👏",
        "🙏", "🔥", "✨", "⭐", "🎵", "☕", "🍕", "🎂", "🎁", "💡", "🌹", "🐌",
    )

    /** Whole words only, so links like "https://x.com/:D" are left alone. */
    fun apply(text: String): String = text.split(' ').joinToString(" ") { word -> map[word] ?: word }
}
