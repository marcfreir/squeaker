package app.squeaker.ui.state

import app.squeaker.core.MessengerService
import app.squeaker.core.NudgeResult
import app.squeaker.core.ServiceEvent
import app.squeaker.core.model.ChatMessage
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import app.squeaker.core.model.FileRecord
import app.squeaker.core.model.Governance
import app.squeaker.core.model.MemberStatus
import app.squeaker.core.model.Role
import app.squeaker.core.model.StrikeLevel
import app.squeaker.core.model.Presence
import app.squeaker.core.net.TransferProgress
import app.squeaker.ui.nudge.Nudge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Adapts the real [MessengerService] to what the screens need. */
class LiveController(private val svc: MessengerService, private val dataDir: File) : AppController {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val convFlows = ConcurrentHashMap<String, MutableStateFlow<List<MessageUi>>>()
    private val communityFileFlows = ConcurrentHashMap<String, MutableStateFlow<List<FileUi>>>()
    private val tick = MutableStateFlow(0)
    private val _events = MutableSharedFlow<UiEvent>(extraBufferCapacity = 64)
    override val events: SharedFlow<UiEvent> = _events

    private val _settings = MutableStateFlow(readSettings())
    override val settings: StateFlow<SettingsUi> = _settings

    override val me: StateFlow<MeUi> = svc.me
        .map { MeUi(svc.myId, it.displayName, it.presence, it.personalMessage, svc.squeakId) }
        .stateIn(scope, SharingStarted.Eagerly, MeUi(svc.myId, svc.me.value.displayName, svc.me.value.presence, svc.me.value.personalMessage, svc.squeakId))

    override val contacts: StateFlow<List<ContactUi>> = combine(svc.contacts, svc.status, tick) { list, status, _ ->
        list.filter { !it.blocked }.map { c ->
            val st = status[c.id]
            val last = svc.messages(c.id, 1).lastOrNull()
            ContactUi(
                id = c.id, name = c.shownName, presence = st?.presence ?: Presence.OFFLINE,
                personalMessage = st?.personalMessage ?: "", lastMessage = last?.let { preview(it) } ?: "",
                lastTime = last?.timestamp ?: 0, unread = svc.unreadCount(c.id), verified = c.verified, typing = st?.typing == true,
                lastSeen = st?.lastSeen ?: 0,
                awaitingAcceptance = st?.awaitingAcceptance == true,
            )
        }.sortedByDescending { it.lastTime }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    override val communities: StateFlow<List<CommunityUi>> = combine(svc.communities, svc.status, tick) { list, status, _ ->
        list.map { c ->
            val mine = c.member(svc.myId)
            fun name(id: String) = if (id == svc.myId) "You" else svc.nameOf(id)
            CommunityUi(
                id = c.id, name = c.name, description = c.description, channels = c.channels,
                members = c.members.sortedBy { (if (it.isActive) 0 else 10) + it.role.ordinal }.map { m ->
                    MemberUi(
                        m.id, if (m.id == svc.myId) svc.me.value.displayName else svc.nameOf(m.id), m.role,
                        if (m.id == svc.myId) svc.me.value.presence else status[m.id]?.presence ?: Presence.OFFLINE,
                        status = m.status,
                        strikes = m.strikes.map { StrikeUi(it.level, it.reason, name(it.by), it.at) },
                        actions = Governance.actionsFor(c, svc.myId, m.id),
                    )
                },
                isOwner = mine?.role == Role.OWNER,
                myRole = mine?.takeIf { it.isActive }?.role,
                invited = mine?.status == MemberStatus.INVITED,
                invitedBy = mine?.invitedBy?.let { svc.nameOf(it) } ?: "",
                banned = c.banned.map { BannedUi(it.id, it.displayName, it.reason, name(it.by), it.at) },
                canInvite = Governance.canInvite(c, svc.myId),
                canUnban = Governance.canUnban(c, svc.myId),
            )
        }.sortedByDescending { it.invited }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    override val transfers: StateFlow<List<FileUi>> = svc.transfers
        .map { m -> m.values.sortedByDescending { it.status.ordinal }.map { it.toUi() } }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    override val nearby: StateFlow<List<NearbyUi>> = svc.nearby
        .map { m -> m.values.map { NearbyUi(it.identity.id, it.displayName, it.endpoints.firstOrNull() ?: "") } }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    init {
        svc.clientName = "Squeaker ${app.squeaker.ui.screens.appVersion()}"
        scope.launch {
            svc.events.collect { e ->
                when (e) {
                    is ServiceEvent.MessagesChanged -> { reload(e.conversationId); tick.update { it + 1 } }
                    is ServiceEvent.NudgeReceived -> _events.emit(UiEvent.Nudge(e.contactId, e.displayName, incoming = true))
                    is ServiceEvent.NudgeSent -> _events.emit(UiEvent.Nudge(e.contactId, svc.me.value.displayName, incoming = false))
                    is ServiceEvent.ContactRequest -> _events.emit(UiEvent.ContactRequest(e.peerId, e.displayName))
                    is ServiceEvent.Notice -> _events.emit(UiEvent.Toast(e.text))
                    is ServiceEvent.CommunityInvite -> _events.emit(UiEvent.CommunityInvite(e.communityId, e.name, e.invitedBy))
                    is ServiceEvent.ContactRemoved -> { reload(e.contactId); tick.update { it + 1 } }
                }
            }
        }
        // File progress shows inside chat bubbles, so refresh open chats when transfers move.
        // StateFlow already keeps only the newest value; the delay caps refreshes at ~3 per second.
        scope.launch {
            svc.transfers.collect {
                convFlows.keys.forEach { reload(it) }
                communityFileFlows.keys.forEach { reloadCommunityFiles(it) }
                delay(300)
            }
        }
    }

    private fun preview(m: ChatMessage) = when (m.kind) {
        app.squeaker.core.model.MessageKind.FILE -> "📎 ${m.body}"
        app.squeaker.core.model.MessageKind.NUDGE -> "📳 Nudge"
        else -> m.body
    }

    private fun TransferProgress.toUi() = FileUi(fileId, name, size, fraction, status, direction, bytesPerSecond, sources)

    private fun FileRecord.toUi(): FileUi {
        val live = svc.transfers.value[fileId]
        val done = status == app.squeaker.core.model.TransferStatus.COMPLETED || status == app.squeaker.core.model.TransferStatus.SEEDING
        val path = localPath?.takeIf { done }
        return live?.toUi()?.copy(localPath = path) ?: FileUi(
            fileId, manifest.name, manifest.size, chunksDone().toFloat() / manifest.chunkCount.coerceAtLeast(1),
            status, direction, 0, svc.swarm.knownSources(fileId).size, localPath = path,
        )
    }

    private fun toUi(m: ChatMessage) = MessageUi(
        id = m.id, mine = m.authorId == svc.myId, authorId = m.authorId,
        authorName = if (m.authorId == svc.myId) svc.me.value.displayName else svc.nameOf(m.authorId),
        time = m.timestamp, kind = m.kind, text = m.body, state = m.state,
        file = m.fileId?.let { id -> svc.fileRecord(id)?.toUi() },
    )

    private fun reload(conversationId: String) {
        convFlows[conversationId]?.value = svc.messages(conversationId).map(::toUi)
    }

    private fun reloadCommunityFiles(communityId: String) {
        communityFileFlows[communityId]?.value = svc.communityFiles(communityId).map { it.toUi() }
    }

    override fun messages(conversationId: String): StateFlow<List<MessageUi>> =
        convFlows.getOrPut(conversationId) { MutableStateFlow(svc.messages(conversationId).map(::toUi)) }

    override fun typing(conversationId: String): StateFlow<Boolean> =
        svc.status.map { it[conversationId]?.typing == true }.stateIn(scope, SharingStarted.Eagerly, false)

    override fun sendText(conversationId: String, text: String) {
        if (text.isBlank()) return
        val t = Emoticons.apply(text)
        if (conversationId.startsWith("community/")) {
            val (_, cid, channel) = conversationId.split('/', limit = 3)
            svc.postToCommunity(cid, channel, t)
        } else {
            svc.sendText(conversationId, t)
            svc.typing(conversationId, false)
        }
    }

    override fun sendNudge(conversationId: String): NudgeResult = svc.sendNudge(conversationId)

    override fun sendFile(conversationId: String, file: File) {
        scope.launch {
            if (conversationId.startsWith("community/")) {
                val (_, cid, channel) = conversationId.split('/', limit = 3)
                svc.postToCommunity(cid, channel, "", file)
            } else {
                svc.sendFile(conversationId, file)
            }
        }
    }

    override fun deleteMessage(conversationId: String, messageId: String, forEveryone: Boolean) {
        scope.launch {
            runCatching { svc.deleteMessage(messageId, forEveryone) }
                .onFailure { _events.emit(UiEvent.Toast(it.message ?: "Couldn't delete the message")) }
        }
    }

    override fun notifyTyping(conversationId: String) {
        if (!conversationId.startsWith("community/")) svc.typing(conversationId, true)
    }

    override fun markRead(conversationId: String) { scope.launch { svc.markRead(conversationId) } }

    override fun acceptFile(fileId: String) = svc.acceptFile(fileId)
    override fun pauseFile(fileId: String) = svc.pauseFile(fileId)
    override fun cancelFile(fileId: String) = svc.declineFile(fileId, null)

    override fun setPresence(p: Presence) = svc.setPresence(p)
    override fun setPersonalMessage(text: String) = svc.setPersonalMessage(text)
    override fun setDisplayName(name: String) = svc.setDisplayName(name)

    override fun myInvite(forceNew: Boolean): InviteUi = svc.currentInvite(forceNew).let { InviteUi(it.toText(), it.expiresAt) }

    override fun reconnect() = svc.reconnectNow()

    override val requests: StateFlow<List<RequestUi>> = combine(svc.contactRequests, svc.contacts) { reqs, contacts ->
        reqs.map { r ->
            RequestUi(r.id, r.displayName, contacts.firstOrNull { it.displayName.equals(r.displayName, ignoreCase = true) }?.shownName)
        }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    /** Decoded once per picture and kept until it changes. */
    private val avatarCache = HashMap<String, Pair<ByteArray, ImageBitmap>>()
    override val avatars: StateFlow<Map<String, ImageBitmap>> = svc.avatars.map { raw ->
        synchronized(avatarCache) {
            avatarCache.keys.retainAll(raw.keys)
            raw.mapNotNull { (id, bytes) ->
                val cached = avatarCache[id]?.takeIf { it.first === bytes || it.first.contentEquals(bytes) }?.second
                val bitmap = cached ?: runCatching { org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()
                bitmap?.let { avatarCache[id] = bytes to it; id to it }
            }.toMap()
        }
    }.stateIn(scope, SharingStarted.Eagerly, emptyMap())

    override fun deleteContact(contactId: String, deleteHistory: Boolean) = svc.removeContact(contactId, deleteHistory)

    override fun setMyAvatar(file: File?): String? = runCatching { svc.setMyAvatar(file) }.exceptionOrNull()?.let { it.message ?: "Couldn't use that picture" }

    override fun connectionReport(): String = svc.connectionReport()

    private val console = app.squeaker.core.console.Console(svc)
    private val _console = MutableStateFlow(listOf("Squeaker console. Type help for commands. Message contents are never shown here."))
    override val consoleLines: StateFlow<List<String>> = _console

    init {
        scope.launch { app.squeaker.core.net.NetLog.feed.collect { line -> appendConsole(listOf(line)) } }
    }

    private fun appendConsole(lines: List<String>) = _console.update { (it + lines).takeLast(3000) }

    override fun runCommand(line: String) {
        val cmd = line.trim()
        if (cmd.equals("clear", ignoreCase = true)) { _console.value = emptyList(); return }
        appendConsole(listOf("> $cmd") + console.run(cmd))
    }

    override fun completeCommand(prefix: String): List<String> = console.complete(prefix)

    override fun addContact(code: String): Result<String> = runCatching { svc.addContact(code).shownName }

    override fun acceptRequest(peerId: String) = svc.acceptRequest(peerId)
    override fun declineRequest(peerId: String) = svc.declineRequest(peerId)

    override fun safetyNumber(contactId: String): String = svc.safetyNumber(contactId) ?: ""
    override fun setVerified(contactId: String, verified: Boolean) = svc.markVerified(contactId, verified)

    override fun createCommunity(name: String, description: String): String = svc.createCommunity(name, description).id
    /** Runs a community change and turns a refusal into a message for the user. */
    private fun govern(block: () -> Unit): String? = runCatching { block() }.exceptionOrNull()?.let { it.message ?: "That didn't work" }

    override fun invite(communityId: String, contactId: String) = govern { svc.inviteToCommunity(communityId, contactId) }
    override fun acceptInvitation(communityId: String) = govern { svc.acceptInvitation(communityId) }
    override fun declineInvitation(communityId: String) = govern { svc.declineInvitation(communityId) }
    override fun leaveCommunity(communityId: String) = govern { svc.leaveCommunity(communityId) }
    override fun setAdmin(communityId: String, memberId: String, admin: Boolean) = govern { svc.setAdmin(communityId, memberId, admin) }
    override fun transferOwnership(communityId: String, memberId: String) = govern { svc.transferOwnership(communityId, memberId) }
    override fun strike(communityId: String, memberId: String, level: StrikeLevel, reason: String, remove: Boolean) =
        govern { svc.strike(communityId, memberId, level, reason, remove) }
    override fun clearStrikes(communityId: String, memberId: String) = govern { svc.clearStrikes(communityId, memberId) }
    override fun removeMember(communityId: String, memberId: String) = govern { svc.removeFromCommunity(communityId, memberId) }
    override fun ban(communityId: String, memberId: String, reason: String) = govern { svc.ban(communityId, memberId, reason) }
    override fun unban(communityId: String, bannedId: String) = govern { svc.unban(communityId, bannedId) }
    override fun postToCommunity(communityId: String, channel: String, text: String) { svc.postToCommunity(communityId, channel, Emoticons.apply(text)) }
    override fun shareToCommunity(communityId: String, channel: String, file: File) { scope.launch { svc.postToCommunity(communityId, channel, "", file) } }

    override fun communityFiles(communityId: String): StateFlow<List<FileUi>> =
        communityFileFlows.getOrPut(communityId) { MutableStateFlow(svc.communityFiles(communityId).map { it.toUi() }) }

    private fun readSettings() = SettingsUi(
        readReceipts = svc.setting("read_receipts", true),
        allowNudges = svc.setting("allow_nudges", true),
        nudgeSound = svc.setting("nudge_sound", true),
        nudgeSoundFile = svc.store.setting("nudge_sound_file")?.takeIf { it.isNotEmpty() && File(it).isFile },
        nudgeSoundName = svc.store.setting("nudge_sound_name")?.takeIf { it.isNotEmpty() },
        lanDiscovery = svc.setting("lan_discovery", false),
        keepRunning = svc.setting("keep_running", true),
        showConsole = svc.setting("show_console", false),
        darkMode = svc.setting("dark_mode", false),
        accent = svc.store.setting("accent") ?: "SQUEAKER",
        port = svc.node.port,
        endpoints = svc.myEndpoints(),
    )

    override fun updateSetting(key: String, value: Boolean) {
        svc.setSetting(key, value)
        _settings.value = readSettings()
    }

    override fun setNudgeSound(file: File?): String? {
        val soundsDir = File(dataDir, "sounds").apply { mkdirs() }
        if (file == null) {
            soundsDir.listFiles()?.forEach { it.delete() }
            svc.store.setSetting("nudge_sound_file", "")
            svc.store.setSetting("nudge_sound_name", "")
        } else {
            Nudge.checkSound(file)?.let { return it }
            // Keep our own copy, so the sound survives the original being moved or deleted.
            soundsDir.listFiles()?.forEach { it.delete() }
            val copy = File(soundsDir, "nudge." + file.extension.lowercase())
            file.copyTo(copy, overwrite = true)
            svc.store.setSetting("nudge_sound_file", copy.absolutePath)
            svc.store.setSetting("nudge_sound_name", file.name)
        }
        _settings.value = readSettings()
        return null
    }

    override fun setAccent(name: String) {
        svc.store.setSetting("accent", name)
        _settings.value = readSettings()
    }

    override fun dbInfo(): DbUi {
        val s = svc.store.db.stats()
        return DbUi(File(dataDir, "squeaker.sdb").absolutePath, s.fileBytes, s.liveKeys, s.records, s.deadRecords, s.collections)
    }

    override fun compactDb() = svc.store.db.compact()
    override fun changePassphrase(newPassphrase: CharArray) = svc.store.db.changePassphrase(newPassphrase)
    override fun backupDb(target: File) = svc.store.db.backupTo(target)
}
