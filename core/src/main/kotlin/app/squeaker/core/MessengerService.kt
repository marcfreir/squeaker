package app.squeaker.core

import app.squeaker.core.crypto.ContactCard
import app.squeaker.core.crypto.Crypto
import app.squeaker.core.crypto.GroupEnvelope
import app.squeaker.core.crypto.Identity
import app.squeaker.core.crypto.PublicIdentity
import app.squeaker.core.crypto.ReceiverChain
import app.squeaker.core.crypto.SafetyNumber
import app.squeaker.core.crypto.SenderChain
import app.squeaker.core.db.Store
import app.squeaker.core.model.ChatMessage
import app.squeaker.core.model.CommunityDescriptor
import app.squeaker.core.model.CommunityPost
import app.squeaker.core.model.Contact
import app.squeaker.core.model.DeliveryState
import app.squeaker.core.model.FileRecord
import app.squeaker.core.model.Ban
import app.squeaker.core.model.Governance
import app.squeaker.core.model.Member
import app.squeaker.core.model.MemberStatus
import app.squeaker.core.model.Strike
import app.squeaker.core.model.StrikeLevel
import app.squeaker.core.model.MessageKind
import app.squeaker.core.model.Presence
import app.squeaker.core.model.Role
import app.squeaker.core.model.TransferStatus
import app.squeaker.core.net.FileSwarm
import app.squeaker.core.net.Frame
import app.squeaker.core.net.LanDiscovery
import app.squeaker.core.media.AvatarImage
import app.squeaker.core.net.NetLog
import app.squeaker.core.net.PeerConnection
import app.squeaker.core.net.PeerListener
import app.squeaker.core.net.PeerNode
import app.squeaker.core.net.TransferProgress
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class PeerStatus(
    val displayName: String,
    val presence: Presence = Presence.OFFLINE,
    val personalMessage: String = "",
    val typing: Boolean = false,
    val typingUntil: Long = 0,
    /** When we last had a live link to them (0 = not since the app started). */
    val lastSeen: Long = 0,
    /** Their app and version, e.g. "Squeaker 1.0.0-beta.2" ("" = an older build). */
    val client: String = "",
    val features: List<String> = emptyList(),
    /** They're connected but haven't accepted us as a contact yet (we added them; they still have to say yes). */
    val awaitingAcceptance: Boolean = false,
)

/** Someone who connected to us but isn't a contact yet. */
data class ContactRequestInfo(val identity: PublicIdentity, val displayName: String, val at: Long) {
    val id get() = identity.id
}

data class MyStatus(val displayName: String, val presence: Presence, val personalMessage: String)

sealed interface ServiceEvent {
    data class MessagesChanged(val conversationId: String) : ServiceEvent
    data class NudgeReceived(val contactId: String, val displayName: String) : ServiceEvent
    data class NudgeSent(val contactId: String) : ServiceEvent
    data class ContactRequest(val peerId: String, val displayName: String) : ServiceEvent
    data class Notice(val text: String) : ServiceEvent
    data class ContactRemoved(val contactId: String) : ServiceEvent
    data class CommunityInvite(val communityId: String, val name: String, val invitedBy: String) : ServiceEvent
}

enum class NudgeResult { SENT, TOO_SOON, OFFLINE }

/**
 * The heart of Squeaker: wires the encrypted local [Store], the P2P [PeerNode], the [FileSwarm]
 * and communities together, and exposes state as flows for the UI.
 */
class MessengerService(
    val store: Store,
    initialIdentity: Identity,
    dataDir: File,
    port: Int = DEFAULT_PORT,
) : PeerListener {

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    var identity: Identity = initialIdentity
        private set
    val myId: String get() = identity.id

    /** Public Squeak protocol identity (`sq1…`), from the same key. Needs `Sodium.init()` first. */
    val squeakId: String by lazy { app.squeaker.protocol.SqueakKeys.fromSeed(identity.squeakSeed()).id.text }

    val node = PeerNode(identity, port, scope, this)
    val swarm = FileSwarm(
        store = store,
        downloadsDir = File(dataDir, "Downloads"),
        send = { peer, frame -> node.send(peer, frame) },
        isConnected = { node.isConnected(it) },
        mayFetch = ::mayFetch,
        onProgress = { p -> _transfers.update { it + (p.fileId to p) } },
    )
    private val lan = LanDiscovery(scope, ::myCard, ::onLanPeer)

    // ---- observable state ------------------------------------------------------------

    private val _me = MutableStateFlow(
        MyStatus(
            identity.displayName,
            store.setting("presence")?.let { runCatching { Presence.valueOf(it) }.getOrNull() } ?: Presence.ONLINE,
            store.setting("personal_message") ?: "",
        ),
    )
    val me: StateFlow<MyStatus> = _me

    private val _contacts = MutableStateFlow(store.contacts())
    val contacts: StateFlow<List<Contact>> = _contacts

    private val _status = MutableStateFlow<Map<String, PeerStatus>>(emptyMap())
    val status: StateFlow<Map<String, PeerStatus>> = _status

    private val _communities = MutableStateFlow(store.communities())
    val communities: StateFlow<List<CommunityDescriptor>> = _communities

    private val _transfers = MutableStateFlow(
        store.files().associate { r ->
            r.fileId to TransferProgress(
                r.fileId, r.manifest.name, r.manifest.size, r.chunksDone(), r.manifest.chunkCount,
                if (r.status == TransferStatus.ACTIVE) TransferStatus.PAUSED else r.status, r.direction, 0, 0,
            )
        },
    )
    val transfers: StateFlow<Map<String, TransferProgress>> = _transfers

    private val _nearby = MutableStateFlow<Map<String, ContactCard>>(emptyMap())
    val nearby: StateFlow<Map<String, ContactCard>> = _nearby

    private val _events = MutableSharedFlow<ServiceEvent>(extraBufferCapacity = 256)
    val events: SharedFlow<ServiceEvent> = _events

    private val requests = ConcurrentHashMap<String, PublicIdentity>()
    private val _requests = MutableStateFlow<List<ContactRequestInfo>>(emptyList())
    /** People waiting for us to accept them as contacts, newest first. */
    val contactRequests: StateFlow<List<ContactRequestInfo>> = _requests
    private val requestTimes = ConcurrentHashMap<String, Long>()

    private val _avatars = MutableStateFlow(store.avatars())
    /** Profile pictures by Squeaker id (ours too), as small JPEGs. */
    val avatars: StateFlow<Map<String, ByteArray>> = _avatars
    private val avatarAnnounced = ConcurrentHashMap.newKeySet<PeerConnection>()

    /** Shown to peers in our profile, e.g. "Squeaker 1.0.0-beta.2". Set by the app. */
    @Volatile var clientName: String = "Squeaker"
    private val lastNudgeSent = ConcurrentHashMap<String, Long>()
    private val lastNudgeReceived = ConcurrentHashMap<String, Long>()
    private val learnedEndpoints = ConcurrentHashMap<String, List<String>>()
    private val communityLock = Any()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var lastLocalEndpoints: List<String> = emptyList()
    @Volatile private var invite: ContactCard? = null

    init {
        NetLog.open(File(dataDir, "logs"))
        NetLog.names = { id -> if (id == myId) "me" else store.contact(id)?.shownName ?: _status.value[id]?.displayName }
    }

    // ---- lifecycle -----------------------------------------------------------------------

    fun start() {
        node.start()
        scope.launch { reconnectLoop() }
        scope.launch { while (isActive) { swarm.pump(); expireTyping(); delay(500) } }
        if (setting("lan_discovery", false)) lan.start()
    }

    fun stop() {
        lan.stop()
        node.stop()
        scope.cancel()
        // SqueakDB is append-only: deleted messages stay in the file (still encrypted) until it is
        // rewritten. Compacting on exit makes deletions real on disk.
        if (wipeOnExit) runCatching { store.db.compact() }
    }

    @Volatile private var wipeOnExit = false

    /**
     * Keeps trying to reach everyone we know who isn't connected: every [RECONNECT_INTERVAL_MS], and right
     * away when a link drops, our own address changes, or the user asks. An unexpected error is logged and
     * the loop carries on (it used to be able to die silently, leaving everyone "offline" for good).
     */
    private suspend fun reconnectLoop() {
        while (scope.isActive) {
            try {
                reconnectOnce()
            } catch (e: Exception) {
                NetLog.log("reconnect pass failed: ${e.javaClass.simpleName} ${e.message ?: ""}")
            }
            withTimeoutOrNull(RECONNECT_INTERVAL_MS) { wake.receive() }
        }
    }

    private fun reconnectOnce() {
        val local = node.localEndpoints()
        if (local != lastLocalEndpoints) {
            if (lastLocalEndpoints.isNotEmpty()) NetLog.log("my addresses changed: $lastLocalEndpoints -> $local")
            lastLocalEndpoints = local
            broadcastProfile() // tell everyone still connected where to find us now
        }
        val targets = HashMap<String, Pair<PublicIdentity, List<String>>>()
        for (c in _contacts.value) if (!c.blocked) targets[c.id] = c.identity to c.endpoints
        for (com in _communities.value) {
            val mine = com.member(myId) ?: continue
            // Until we accept an invitation, only talk to whoever invited us (don't reveal our address to everyone).
            val people = if (mine.isActive) com.members else com.members.filter { it.id == mine.invitedBy }
            for (m in people) if (m.id != myId && m.id !in targets) targets[m.id] = m.identity to m.endpoints
        }
        for ((id, t) in targets) {
            if (node.isConnected(id)) continue
            val endpoints = (learnedEndpoints[id].orEmpty() + t.second).distinct()
            if (endpoints.isNotEmpty()) launchConnect(t.first, endpoints)
        }
    }

    /** Dials one contact now, at every address we know for them (the console's `connect`). */
    fun dial(contactId: String): Boolean {
        val c = store.contact(contactId) ?: return false
        val endpoints = (learnedEndpoints[contactId].orEmpty() + c.endpoints).distinct()
        if (endpoints.isEmpty()) return false
        launchConnect(c.identity, endpoints)
        return true
    }

    /** Addresses we'd try for [id], newest first. */
    fun knownEndpoints(id: String): List<String> = (learnedEndpoints[id].orEmpty() + store.contact(id)?.endpoints.orEmpty()).distinct()

    /** Try to reach everyone again now (e.g. the "Reconnect" button). */
    fun reconnectNow() {
        NetLog.log("reconnect requested")
        wake.trySend(Unit)
    }

    private fun launchConnect(who: PublicIdentity, endpoints: List<String>) {
        scope.launch { node.connect(who, endpoints) }
    }

    // ---- settings ------------------------------------------------------------------------

    fun setting(key: String, default: Boolean) = store.setting(key)?.toBooleanStrictOrNull() ?: default

    fun setSetting(key: String, value: Boolean) {
        store.setSetting(key, value.toString())
        if (key == "lan_discovery") if (value) lan.start() else lan.stop()
    }

    // ---- me --------------------------------------------------------------------------------

    /** Where others can reach us: manual extras (e.g. a forwarded public address) plus every local interface. */
    fun myEndpoints(): List<String> {
        val extra = store.setting("extra_endpoints")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        return (extra + node.localEndpoints()).distinct()
    }

    /** A freshly signed card (used for LAN announcements). */
    fun myCard(): ContactCard = ContactCard.create(identity, myEndpoints())

    /**
     * The invite code to show and share. The same code is reused while it's valid, and replaced
     * automatically when it has less than an hour left or our addresses changed (a code with old
     * addresses would just fail to connect). [forceNew] makes a new one on request.
     */
    fun currentInvite(forceNew: Boolean = false): ContactCard {
        val now = System.currentTimeMillis()
        val endpoints = myEndpoints()
        val cur = invite
        val stale = cur == null || forceNew || cur.expiresAt - now < 60 * 60 * 1000L ||
            cur.endpoints.toSet() != endpoints.toSet() || cur.displayName != identity.displayName
        if (!stale) return cur!!
        return ContactCard.create(identity, endpoints, now = now).also { invite = it }
    }

    fun setPresence(p: Presence) {
        store.setSetting("presence", p.name)
        _me.update { it.copy(presence = p) }
        broadcastProfile()
    }

    fun setPersonalMessage(text: String) {
        val t = text.take(140)
        store.setSetting("personal_message", t)
        _me.update { it.copy(personalMessage = t) }
        broadcastProfile()
    }

    fun setDisplayName(name: String) {
        identity = identity.withName(name.take(64))
        store.saveIdentity(identity)
        _me.update { it.copy(displayName = identity.displayName) }
        broadcastProfile()
    }

    private fun profileFrame(): Frame.Profile {
        val m = _me.value
        return Frame.Profile(m.displayName, m.presence.visible(), m.personalMessage, myEndpoints(), clientName, FEATURES)
    }

    private fun broadcastProfile() {
        val f = profileFrame()
        node.connectedPeers().forEach { node.send(it, f) }
    }

    // ---- profile picture -------------------------------------------------------------------

    /** Sets (or with null, removes) our profile picture and tells everyone connected. */
    fun setMyAvatar(file: File?) {
        if (file == null) {
            store.deleteAvatar(myId)
            _avatars.update { it - myId }
        } else {
            val image = AvatarImage.prepare(file)
            store.saveAvatar(myId, image)
            _avatars.update { it + (myId to image) }
        }
        val info = Frame.AvatarInfo(myAvatarHash())
        for (peer in node.connectedPeers()) if ("avatar" in _status.value[peer]?.features.orEmpty()) node.send(peer, info)
    }

    private fun myAvatarHash(): String = _avatars.value[myId]?.let(::avatarHash) ?: ""

    private fun avatarHash(image: ByteArray): String = Crypto.hex(Crypto.sha256(image)).take(32)

    // ---- diagnostics -------------------------------------------------------------------------

    /**
     * A plain-text summary of why people are or aren't connected: our addresses and port, and for each
     * contact the addresses we try, their app version and the latest connection events. No messages.
     */
    fun connectionReport(): String = buildString {
        val now = System.currentTimeMillis()
        fun ago(t: Long) = if (t == 0L) "not since start" else "${(now - t) / 1000}s ago"
        appendLine("Squeaker connection report")
        appendLine("App: $clientName   Time: ${java.util.Date(now)}")
        appendLine("Me: ${NetLog.short(myId)}…  port ${node.port}  listening: ${if (node.isListening) "yes" else "NO"}")
        appendLine("My addresses (in my invite code): ${myEndpoints().ifEmpty { listOf("none found (no network?)") }.joinToString()}")
        appendLine("Nearby discovery: ${if (setting("lan_discovery", false)) "on" else "off"}")
        appendLine()
        val contacts = store.contacts()
        if (contacts.isEmpty()) appendLine("No contacts.")
        for (c in contacts) {
            val st = _status.value[c.id]
            appendLine("• ${c.shownName} (${NetLog.short(c.id)}…)${if (c.blocked) " [blocked]" else ""}")
            appendLine("    connected: ${if (node.isConnected(c.id)) "yes" else "no"}   last seen: ${ago(st?.lastSeen ?: 0)}   their app: ${st?.client?.ifEmpty { "older build (no version info)" } ?: "unknown (never connected)"}")
            appendLine("    addresses tried: ${(learnedEndpoints[c.id].orEmpty() + c.endpoints).distinct().joinToString().ifEmpty { "none" }}")
            appendLine("    waiting to be delivered: ${store.unconfirmed(c.id, myId, now - RESEND_WINDOW_MS).size}")
            NetLog.recent(NetLog.short(c.id), 5).forEach { appendLine("    $it") }
        }
        _requests.value.takeIf { it.isNotEmpty() }?.let { r ->
            appendLine()
            appendLine("Contact requests: " + r.joinToString { "${it.displayName} (${NetLog.short(it.id)}…)" })
        }
        appendLine()
        appendLine("Latest events:")
        NetLog.recent(null, 25).forEach { appendLine("  $it") }
    }

    // ---- contacts --------------------------------------------------------------------------

    fun addContact(cardText: String): Contact {
        val card = ContactCard.parse(cardText)
        require(card.identity.id != myId) { "That is your own card" }
        return addContact(card)
    }

    fun addContact(card: ContactCard): Contact {
        val existing = store.contact(card.identity.id)
        if (existing == null) {
            store.contacts().firstOrNull { it.displayName.equals(card.displayName, ignoreCase = true) && it.id != card.identity.id }?.let { twin ->
                _events.tryEmit(ServiceEvent.Notice(
                    "You already had a contact called ${twin.shownName} with a different key. If they reinstalled Squeaker " +
                        "or made a new profile, the old one will never come online again: right-click it and choose Delete contact.",
                ))
            }
        }
        val contact = existing?.copy(displayName = card.displayName, endpoints = card.endpoints)
            ?: Contact(card.identity, card.displayName, card.endpoints)
        store.saveContact(contact)
        dropRequest(contact.id)
        refreshContacts()
        learnedEndpoints[contact.id] = (card.endpoints + learnedEndpoints[contact.id].orEmpty()).distinct().take(MAX_ENDPOINTS)
        launchConnect(contact.identity, contact.endpoints)
        return contact
    }

    /** Someone we do not know connected to us; accept them as a contact. */
    fun acceptRequest(peerId: String) {
        val who = requests[peerId] ?: return
        dropRequest(peerId)
        val name = _status.value[peerId]?.displayName ?: _requests.value.firstOrNull { it.id == peerId }?.displayName ?: "New contact"
        store.saveContact(Contact(who, name, learnedEndpoints[peerId].orEmpty()))
        refreshContacts()
        // Start over with a fresh link, so both sides send what they have waiting (their messages
        // to us were ignored while they were a stranger).
        node.connection(peerId)?.close("accepted as a contact, reconnecting")
        learnedEndpoints[peerId]?.let { launchConnect(who, it) }
    }

    fun declineRequest(peerId: String) {
        dropRequest(peerId)
        node.connection(peerId)?.close("request declined")
    }

    private fun addRequest(who: PublicIdentity, name: String) {
        requests[who.id] = who
        val at = requestTimes.getOrPut(who.id) { System.currentTimeMillis() }
        _requests.update { list -> (list.filter { it.id != who.id } + ContactRequestInfo(who, name, at)).sortedByDescending { it.at } }
    }

    private fun dropRequest(id: String) {
        requests.remove(id)
        requestTimes.remove(id)
        _requests.update { list -> list.filter { it.id != id } }
    }

    fun setBlocked(contactId: String, blocked: Boolean) {
        val c = store.contact(contactId) ?: return
        store.saveContact(c.copy(blocked = blocked))
        if (blocked) node.connection(contactId)?.close()
        refreshContacts()
    }

    /**
     * Deletes a contact (and, with [deleteHistory], your chat with them). They aren't told. If they still have
     * you, their app may connect again: you'll then see them as a contact request, which you can decline.
     */
    fun removeContact(contactId: String, deleteHistory: Boolean) {
        store.deleteContact(contactId)
        if (deleteHistory) store.deleteConversation(contactId)
        store.deleteAvatar(contactId)
        learnedEndpoints.remove(contactId)
        dropRequest(contactId)
        _avatars.update { it - contactId }
        if (!sharesCommunity(contactId)) {
            node.connection(contactId)?.close("contact deleted")
            _status.update { it - contactId }
        }
        refreshContacts()
        _events.tryEmit(ServiceEvent.ContactRemoved(contactId))
        NetLog.log("deleted contact ${NetLog.short(contactId)}")
    }

    fun markVerified(contactId: String, verified: Boolean = true) {
        val c = store.contact(contactId) ?: return
        store.saveContact(c.copy(verified = verified))
        refreshContacts()
    }

    fun safetyNumber(contactId: String): String? = store.contact(contactId)?.let { SafetyNumber.of(identity.public, it.identity) }

    private fun refreshContacts() { _contacts.value = store.contacts() }

    private fun isContact(peerId: String) = store.contact(peerId)?.let { !it.blocked } ?: false

    private fun sharesCommunity(peerId: String) = _communities.value.any { it.member(peerId) != null }

    // ---- messages ----------------------------------------------------------------------------

    fun messages(conversationId: String, limit: Int = 200): List<ChatMessage> = store.messages(conversationId, limit)

    fun sendText(contactId: String, text: String): ChatMessage {
        val msg = ChatMessage(Crypto.newId(), contactId, myId, System.currentTimeMillis(), MessageKind.TEXT, text.trim())
        store.saveMessage(msg)
        val sent = node.send(contactId, Frame.Text(msg.id, msg.timestamp, msg.body))
        if (sent) store.updateState(msg.id, DeliveryState.SENT)
        NetLog.show("message → ${NetLog.who(contactId)}  ${msg.body.length} chars  ${if (sent) "sent" else "queued (not connected)"}")
        changed(contactId)
        return msg
    }

    /** Tells the other side which messages we have seen (read receipts). */
    fun markRead(contactId: String) {
        val unread = store.messages(contactId, 500).filter { it.authorId != myId && it.state == DeliveryState.DELIVERED }
        if (unread.isEmpty()) return
        val sendReceipts = setting("read_receipts", true)
        for (m in unread) {
            store.updateState(m.id, DeliveryState.READ)
            if (sendReceipts) node.send(contactId, Frame.Ack(m.id, DeliveryState.READ))
        }
        changed(contactId)
    }

    fun unreadCount(conversationId: String): Int =
        store.messages(conversationId, 500).count { it.authorId != myId && it.state == DeliveryState.DELIVERED }

    private var lastTypingSent = 0L

    fun typing(contactId: String, active: Boolean) {
        val now = System.currentTimeMillis()
        if (active && now - lastTypingSent < 3000) return
        lastTypingSent = if (active) now else 0
        node.send(contactId, Frame.Typing(active))
    }

    /**
     * MSN Messenger's Nudge. Shakes the other person's chat window and plays a buzz.
     * Like the original, you cannot nudge again for a few seconds.
     */
    fun sendNudge(contactId: String): NudgeResult {
        val now = System.currentTimeMillis()
        if (now - (lastNudgeSent[contactId] ?: 0) < NUDGE_COOLDOWN_MS) return NudgeResult.TOO_SOON
        if (!node.isConnected(contactId)) return NudgeResult.OFFLINE
        lastNudgeSent[contactId] = now
        val msg = ChatMessage(Crypto.newId(), contactId, myId, now, MessageKind.NUDGE, "You have just sent a Nudge!", state = DeliveryState.SENT)
        store.saveMessage(msg)
        node.send(contactId, Frame.Nudge(msg.id, now))
        NetLog.show("nudge → ${NetLog.who(contactId)}")
        changed(contactId)
        _events.tryEmit(ServiceEvent.NudgeSent(contactId))
        return NudgeResult.SENT
    }

    /**
     * Deletes a message on this device. With [forEveryone], also asks the other person's app to delete it
     * (only for your own messages in direct chats). If they're offline, the request waits and is sent when
     * they reconnect. A modified app could ignore it, as with any messenger's "delete for everyone".
     */
    fun deleteMessage(messageId: String, forEveryone: Boolean): Boolean {
        val m = store.message(messageId) ?: return false
        if (forEveryone) {
            require(!m.conversationId.startsWith("community/") && m.authorId == myId) {
                "Only your own messages in direct chats can be deleted for everyone"
            }
            val contactId = m.conversationId
            // A message that never left this device needs no remote delete.
            if (m.state != DeliveryState.QUEUED && !node.send(contactId, Frame.DeleteMessages(listOf(m.id)))) {
                store.queueRemoteDelete(contactId, m.id)
            }
            // Stop offering the file to them too.
            if (m.kind == MessageKind.FILE) m.fileId?.let { fid ->
                store.file(fid)?.let { rec -> store.saveFile(rec.copy(sharedWith = rec.sharedWith - contactId)) }
            }
        }
        store.deleteMessage(m.id)
        wipeOnExit = true
        changed(m.conversationId)
        return true
    }

    private fun onRemoteDelete(from: String, ids: List<String>) {
        var any = false
        for (id in ids) {
            val m = store.message(id) ?: continue
            // Only the author may delete, and only inside our chat with them.
            if (m.conversationId != from || m.authorId != from) continue
            store.deleteMessage(id)
            any = true
            if (m.kind == MessageKind.FILE) m.fileId?.let { fid ->
                val rec = store.file(fid)
                if (rec != null && rec.status != TransferStatus.COMPLETED && rec.status != TransferStatus.SEEDING) swarm.cancel(fid)
            }
        }
        if (any) {
            wipeOnExit = true
            changed(from)
        }
    }

    fun nudgeCooldownRemaining(contactId: String): Long =
        (NUDGE_COOLDOWN_MS - (System.currentTimeMillis() - (lastNudgeSent[contactId] ?: 0))).coerceAtLeast(0)

    // ---- files (direct) -----------------------------------------------------------------------

    fun sendFile(contactId: String, file: File): ChatMessage {
        val rec = swarm.share(file, setOf(contactId))
        val msg = ChatMessage(Crypto.newId(), contactId, myId, System.currentTimeMillis(), MessageKind.FILE, rec.manifest.name, rec.fileId)
        store.saveMessage(msg)
        val offered = node.send(contactId, Frame.FileOffer(msg.id, msg.timestamp, rec.manifest))
        if (offered) store.updateState(msg.id, DeliveryState.SENT)
        NetLog.show("file → ${NetLog.who(contactId)}  ${rec.manifest.name}  ${rec.manifest.size} B  ${if (offered) "offered" else "queued (not connected)"}")
        changed(contactId)
        return msg
    }

    fun acceptFile(fileId: String) {
        swarm.start(fileId)
        // Ask everyone: anyone who has the file and may share it with us becomes an extra source.
        node.connectedPeers().forEach { node.send(it, Frame.WhoHas(fileId)) }
    }

    fun declineFile(fileId: String, fromContact: String?) {
        swarm.cancel(fileId)
        if (fromContact != null) node.send(fromContact, Frame.FileDecline(fileId))
    }

    fun pauseFile(fileId: String) = swarm.pause(fileId)

    fun fileRecord(fileId: String): FileRecord? = store.file(fileId)

    private fun mayFetch(record: FileRecord, peerId: String): Boolean = record.sharedWith.any { scope ->
        scope == peerId || _communities.value.firstOrNull { it.id == scope }?.active(peerId) != null
    }

    // ---- communities ----------------------------------------------------------------------------
    //
    // A community is a chain of signed versions (see CommunityDescriptor and Governance). Every change
    // here makes the next version, signs it, checks it with the same rules everyone else uses, stores it
    // and sends it out. Received versions go through applyVersion(), which runs those rules again.

    fun createCommunity(name: String, description: String, channels: List<String> = listOf("general", "files", "off-topic")): CommunityDescriptor {
        val me = Member(identity.public, identity.displayName, Role.OWNER, myEndpoints())
        val genesis = CommunityDescriptor(
            id = CommunityDescriptor.newId(), name = name.trim().take(64), description = description.trim().take(500),
            version = 1, members = listOf(me), banned = emptyList(), channels = channels, createdAt = System.currentTimeMillis(),
            signer = identity.public,
        ).sign(identity)
        Governance.check(null, genesis)?.let { error(it) }
        store.saveCommunity(genesis)
        store.saveMyChain(genesis.id, SenderChain.fresh(epoch = 0))
        refreshCommunities()
        return genesis
    }

    /** Invites a contact. They get an invitation to accept or decline; nothing is shared with them until they accept. */
    fun inviteToCommunity(communityId: String, contactId: String) {
        val contact = store.contact(contactId) ?: error("Unknown contact")
        change(communityId) { c ->
            require(c.member(contactId) == null) { "${contact.shownName} is already in ${c.name}" }
            require(!c.isBanned(contactId)) { "${contact.shownName} is banned from ${c.name}. Unban them first." }
            c.copy(members = c.members + Member(contact.identity, contact.displayName, Role.MEMBER, contact.endpoints, MemberStatus.INVITED, myId))
        }
    }

    /** Invitations waiting for our answer. */
    fun invitations(): List<CommunityDescriptor> = _communities.value.filter { it.member(myId)?.status == MemberStatus.INVITED }

    fun acceptInvitation(communityId: String) {
        change(communityId) { c ->
            val mine = c.member(myId) ?: error("No invitation")
            c.copy(members = c.members.map { if (it.id == myId) mine.copy(status = MemberStatus.ACTIVE, displayName = identity.displayName, endpoints = myEndpoints()) else it })
        }
        if (store.myChain(communityId) == null) store.saveMyChain(communityId, SenderChain.fresh(0))
        store.community(communityId)?.let { c -> c.activeMembers.filter { it.id != myId }.forEach { m -> if (node.isConnected(m.id)) sendCommunityHello(c, m.id) } }
        wake.trySend(Unit)
    }

    fun declineInvitation(communityId: String) = leaveCommunity(communityId)

    /** Leave (or decline). The owner must hand over ownership first. */
    fun leaveCommunity(communityId: String) {
        val c = store.community(communityId) ?: return
        require(c.member(myId)?.role != Role.OWNER) { "Transfer ownership to someone else before leaving" }
        change(communityId) { it.copy(members = it.members.filter { m -> m.id != myId }) }
        forgetCommunity(communityId)
    }

    fun setAdmin(communityId: String, memberId: String, admin: Boolean) = change(communityId) { c ->
        c.copy(members = c.members.map { if (it.id == memberId) it.copy(role = if (admin) Role.ADMIN else Role.MEMBER) else it })
    }

    /** Hands the community to [memberId]; we stay on as an admin. */
    fun transferOwnership(communityId: String, memberId: String) = change(communityId) { c ->
        require(c.active(memberId) != null) { "Only members who have joined can become owner" }
        c.copy(members = c.members.map {
            when (it.id) {
                memberId -> it.copy(role = Role.OWNER)
                myId -> it.copy(role = Role.ADMIN)
                else -> it
            }
        })
    }

    data class StrikeOutcome(val points: Int, val banned: Boolean, val removed: Boolean)

    /**
     * Gives [memberId] a strike. Points add up: at [Governance.STRIKES_TO_BAN] they are banned automatically
     * (a Severe strike does that at once). With [remove], a lighter strike also removes them; they can be
     * invited back later, starting again with no strikes.
     */
    fun strike(communityId: String, memberId: String, level: StrikeLevel, reason: String, remove: Boolean = false): StrikeOutcome {
        var outcome = StrikeOutcome(0, false, false)
        change(communityId) { c ->
            val target = c.member(memberId) ?: error("Not a member")
            val s = Strike(Crypto.newId(), myId, level, reason.trim().take(Governance.MAX_REASON), System.currentTimeMillis())
            val struck = target.copy(strikes = target.strikes + s)
            val points = struck.strikePoints
            when {
                points >= Governance.STRIKES_TO_BAN -> {
                    outcome = StrikeOutcome(points, banned = true, removed = true)
                    val why = "${points} strike points" + (if (s.reason.isNotBlank()) ": ${s.reason}" else "")
                    c.copy(
                        members = c.members.filter { it.id != memberId },
                        banned = c.banned + Ban(target.identity, target.displayName, myId, why.take(Governance.MAX_REASON), s.at),
                    )
                }
                remove -> {
                    outcome = StrikeOutcome(points, banned = false, removed = true)
                    c.copy(members = c.members.filter { it.id != memberId })
                }
                else -> {
                    outcome = StrikeOutcome(points, banned = false, removed = false)
                    c.copy(members = c.members.map { if (it.id == memberId) struck else it })
                }
            }
        }
        return outcome
    }

    fun clearStrikes(communityId: String, memberId: String) = change(communityId) { c ->
        c.copy(members = c.members.map { if (it.id == memberId) it.copy(strikes = emptyList()) else it })
    }

    /** Removes someone (or cancels their invitation). They can be invited again. */
    fun removeFromCommunity(communityId: String, memberId: String) = change(communityId) { c ->
        require(c.member(memberId) != null) { "Not a member" }
        c.copy(members = c.members.filter { it.id != memberId })
    }

    /** Removes someone and keeps them out: invitations to them are refused until the owner unbans them. */
    fun ban(communityId: String, memberId: String, reason: String) = change(communityId) { c ->
        val target = c.member(memberId) ?: error("Not a member")
        c.copy(
            members = c.members.filter { it.id != memberId },
            banned = c.banned + Ban(target.identity, target.displayName, myId, reason.trim().take(Governance.MAX_REASON), System.currentTimeMillis()),
        )
    }

    fun unban(communityId: String, bannedId: String) = change(communityId) { c -> c.copy(banned = c.banned.filter { it.id != bannedId }) }

    fun editCommunity(communityId: String, name: String, description: String) = change(communityId) { c ->
        c.copy(name = name.trim().take(64), description = description.trim().take(500))
    }

    /**
     * Makes the next version with [edit], signs it, and refuses it (with the reason) if it breaks the rules,
     * exactly as everyone else's app would.
     */
    private fun change(communityId: String, edit: (CommunityDescriptor) -> CommunityDescriptor): CommunityDescriptor = synchronized(communityLock) {
        val prev = store.community(communityId) ?: error("Unknown community")
        val next = edit(prev).copy(version = prev.version + 1).sign(identity)
        Governance.check(prev, next)?.let { throw IllegalStateException(it) }
        store.saveCommunity(next)
        next
    }.also { next ->
        val prev = store.communityVersion(next.id, next.version - 1)
        afterVersionChange(prev, next, from = myId)
        publish(prev, next)
    }

    /** Sends a new version to everyone in it, and to anyone it just removed (so they find out). */
    private fun publish(prev: CommunityDescriptor?, d: CommunityDescriptor) {
        val frame = Frame.CommunityUpdate(d.encode())
        val audience = (d.members.map { it.identity } + prev?.members.orEmpty().filter { d.member(it.id) == null }.map { it.identity })
            .filter { it.id != myId }.distinctBy { it.id }
        for (who in audience) {
            if (!node.send(who.id, frame)) {
                val endpoints = learnedEndpoints[who.id].orEmpty() + store.contact(who.id)?.endpoints.orEmpty() + (prev?.member(who.id) ?: d.member(who.id))?.endpoints.orEmpty()
                if (endpoints.isNotEmpty()) launchConnect(who, endpoints.distinct())
            }
        }
    }

    private fun refreshCommunities() { _communities.value = store.communities() }

    private fun forgetCommunity(id: String) {
        store.deleteCommunity(id)
        refreshCommunities()
    }

    /** Everything that follows a new version, ours or someone else's: chat lines, notices, sender keys. */
    private fun afterVersionChange(prev: CommunityDescriptor?, next: CommunityDescriptor, from: String) {
        val mine = next.member(myId)
        val wasMine = prev?.member(myId)
        // System lines in the first channel, so everyone sees who changed what.
        if (prev != null && wasMine?.isActive == true) {
            val conv = ChatMessage.communityConversation(next.id, next.channels.first())
            for (line in describeChange(prev, next)) {
                store.saveMessage(ChatMessage(Crypto.newId(), conv, next.signer.id, System.currentTimeMillis(), MessageKind.SYSTEM, line, state = DeliveryState.DELIVERED))
            }
            changed(conv)
        }
        when {
            mine == null && wasMine != null -> {
                val how = when {
                    next.isBanned(myId) -> "You were banned from ${next.name}"
                    from == myId || next.signer.id == myId -> null
                    else -> "You were removed from ${next.name}"
                }
                how?.let { _events.tryEmit(ServiceEvent.Notice(it)) }
                forgetCommunity(next.id)
                return
            }
            mine?.status == MemberStatus.INVITED && wasMine == null -> {
                _events.tryEmit(ServiceEvent.CommunityInvite(next.id, next.name, nameOf(mine.invitedBy ?: next.signer.id)))
            }
            mine != null && wasMine != null && mine.strikes.size > wasMine.strikes.size -> {
                val s = mine.strikes.last()
                _events.tryEmit(ServiceEvent.Notice("You got a ${s.level.label.lowercase()} strike in ${next.name} (${mine.strikePoints}/${Governance.STRIKES_TO_BAN})" + if (s.reason.isNotBlank()) ": ${s.reason}" else ""))
            }
        }
        refreshCommunities()
        if (mine?.isActive != true) return
        if (store.myChain(next.id) == null) store.saveMyChain(next.id, SenderChain.fresh(0))
        // Someone who could read posts is gone: new sender keys, so they can't read what comes next.
        val lostReader = prev != null && prev.activeMembers.any { next.active(it.id) == null }
        if (lostReader) rotateChain(next)
        // Newly joined people get our sender key.
        val joined = next.activeMembers.filter { it.id != myId && prev?.active(it.id) == null }
        for (m in joined) if (node.isConnected(m.id)) sendCommunityHello(next, m.id)
        if (joined.isNotEmpty()) wake.trySend(Unit)
    }

    /** Human-readable lines for what changed between two versions. */
    fun describeChange(prev: CommunityDescriptor, next: CommunityDescriptor): List<String> {
        val by = nameOf(next.signer.id)
        val out = ArrayList<String>()
        fun n(m: Member) = if (m.id == myId) "you" else m.displayName
        for (m in next.members) {
            val old = prev.member(m.id)
            when {
                old == null -> out += "$by invited ${n(m)}"
                old.status == MemberStatus.INVITED && m.isActive -> out += "${n(m).replaceFirstChar { it.uppercase() }} joined"
                old.role != m.role && m.role == Role.OWNER -> out += "$by made ${n(m)} the owner"
                old.role != m.role && m.role == Role.ADMIN && old.role == Role.MEMBER -> out += "$by made ${n(m)} an admin"
                old.role == Role.ADMIN && m.role == Role.MEMBER -> out += "$by removed ${n(m)} as admin"
            }
            if (old != null && m.strikes.size > old.strikes.size) {
                val s = m.strikes.last()
                out += "$by gave ${n(m)} a ${s.level.label.lowercase()} strike (${m.strikePoints}/${Governance.STRIKES_TO_BAN})" + if (s.reason.isNotBlank()) ": ${s.reason}" else ""
            }
            if (old != null && old.strikes.isNotEmpty() && m.strikes.isEmpty()) out += "$by cleared ${n(m)}'s strikes"
        }
        for (old in prev.members) if (next.member(old.id) == null) {
            out += when {
                next.isBanned(old.id) -> "$by banned ${n(old)}" + (next.banned.first { it.id == old.id }.reason.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "")
                old.id == next.signer.id -> if (old.status == MemberStatus.INVITED) "${n(old)} declined the invitation" else "${n(old)} left"
                old.status == MemberStatus.INVITED -> "$by cancelled the invitation for ${n(old)}"
                else -> "$by removed ${n(old)}"
            }
        }
        for (b in next.banned) if (!prev.isBanned(b.id) && prev.member(b.id) == null) out += "$by banned ${b.displayName}"
        for (b in prev.banned) if (!next.isBanned(b.id)) out += "$by unbanned ${b.displayName}"
        if (prev.name != next.name) out += "$by renamed the community to ${next.name}"
        else if (prev.description != next.description) out += "$by changed the description"
        return out
    }

    /** Someone left or was removed: start a new sender-key epoch so they cannot read new posts. */
    private fun rotateChain(d: CommunityDescriptor) {
        val fresh = synchronized(communityLock) {
            val old = store.myChain(d.id)
            SenderChain.fresh((old?.epoch ?: -1) + 1).also { store.saveMyChain(d.id, it) }
        }
        d.activeMembers.filter { it.id != myId }.forEach { node.send(it.id, Frame.SenderKey(d.id, fresh.encode())) }
    }

    fun postToCommunity(communityId: String, channel: String, text: String, file: File? = null): ChatMessage? {
        val c = store.community(communityId) ?: return null
        if (c.active(myId) == null) return null
        val record = file?.let { swarm.share(it, setOf(communityId)) }
        val post = CommunityPost(
            id = Crypto.newId(), channel = channel, timestamp = System.currentTimeMillis(),
            kind = if (record != null) MessageKind.FILE else MessageKind.TEXT,
            body = record?.manifest?.name ?: text.trim(), file = record?.manifest,
        )
        val envelope = synchronized(communityLock) {
            val chain = store.myChain(c.id) ?: SenderChain.fresh(0)
            val (env, next) = GroupEnvelope.create(identity, c.id, chain, post.encode())
            store.saveMyChain(c.id, next)
            store.saveEnvelope(c.id, env.id, env.toBytes())
            env
        }
        val conv = ChatMessage.communityConversation(c.id, channel)
        val msg = ChatMessage(post.id, conv, myId, post.timestamp, post.kind, post.body, record?.fileId, DeliveryState.SENT)
        store.saveMessage(msg)
        val frame = Frame.GroupPost(envelope.toBytes())
        c.activeMembers.filter { it.id != myId }.forEach { node.send(it.id, frame) }
        changed(conv)
        return msg
    }

    fun communityFiles(communityId: String): List<FileRecord> = store.files().filter { communityId in it.sharedWith }

    private fun handleGroupPost(from: String, bytes: ByteArray) {
        val env = runCatching { GroupEnvelope.fromBytes(bytes) }.getOrNull() ?: return
        val c = store.community(env.communityId) ?: return
        if (c.active(myId) == null || c.active(from) == null || c.active(env.authorId) == null) return
        if (store.hasEnvelope(c.id, env.id)) return
        store.saveEnvelope(c.id, env.id, bytes)
        // Gossip: pass it on to members who may not have it yet.
        c.activeMembers.filter { it.id != myId && it.id != from && it.id != env.authorId }.forEach { node.send(it.id, Frame.GroupPost(bytes)) }
        if (!tryOpen(c, env)) store.markEnvelopePending(c.id, env.id, true)
    }

    private fun tryOpen(c: CommunityDescriptor, env: GroupEnvelope): Boolean = synchronized(communityLock) {
        // Authors who have since left can still be read: look them up in the history too.
        val author = c.member(env.authorId)?.identity
            ?: store.communityChain(c.id).asReversed().firstNotNullOfOrNull { it.member(env.authorId)?.identity }
            ?: return@synchronized false
        val chain = store.peerChain(c.id, env.authorId, env.epoch) ?: return@synchronized false
        val plain = try { GroupEnvelope.open(env, author, chain) } catch (e: Exception) { return@synchronized false }
        store.savePeerChain(c.id, env.authorId, env.epoch, chain)
        val post = runCatching { CommunityPost.decode(plain) }.getOrNull() ?: return@synchronized true
        val conv = ChatMessage.communityConversation(c.id, post.channel)
        if (!store.hasMessage(post.id)) {
            store.saveMessage(ChatMessage(post.id, conv, env.authorId, post.timestamp, post.kind, post.body, post.file?.fileId, DeliveryState.DELIVERED))
            post.file?.let { swarm.registerOffer(it, env.authorId, c.id) }
            changed(conv)
        }
        true
    }

    private fun retryPending(c: CommunityDescriptor) {
        for (id in store.pendingEnvelopeIds(c.id)) {
            val env = store.envelope(c.id, id)?.let { runCatching { GroupEnvelope.fromBytes(it) }.getOrNull() } ?: continue
            if (tryOpen(c, env)) store.markEnvelopePending(c.id, id, false)
        }
    }

    private fun handleCommunityUpdate(from: String, bytes: ByteArray) {
        val d = runCatching { CommunityDescriptor.decode(bytes) }.getOrNull() ?: return
        if (!d.isSignatureValid()) return
        val cur = store.community(d.id)
        when {
            // New to us: only interesting if it invites us. Ask for the whole history to check it from the start.
            cur == null -> if (d.member(myId) != null) node.send(from, Frame.CommunityChainRequest(d.id, 1))
            d.version == cur.version + 1 -> applyVersion(d, from)
            d.version > cur.version + 1 -> node.send(from, Frame.CommunityChainRequest(d.id, cur.version + 1))
            else -> resolveFork(d, from)
        }
    }

    private fun handleCommunityChain(from: String, f: Frame.CommunityChain) {
        val versions = f.versions.mapNotNull { runCatching { CommunityDescriptor.decode(it) }.getOrNull() }
            .filter { it.id == f.communityId }.sortedBy { it.version }
        if (versions.isEmpty()) return
        val cur = store.community(f.communityId)
        val more = f.versions.size >= CHAIN_BATCH
        if (cur == null) {
            // First contact with this community: check every step from the very first version.
            // Long histories arrive in several batches; keep the checked part in memory until the end.
            val sofar = partialChains[f.communityId].orEmpty()
            var prev: CommunityDescriptor? = sofar.lastOrNull()
            val fresh = versions.filter { it.version > (prev?.version ?: 0) }
            for (v in fresh) {
                Governance.check(prev, v)?.let {
                    NetLog.log("community ${NetLog.short(v.id)} v${v.version} rejected: $it")
                    partialChains.remove(f.communityId)
                    return
                }
                prev = v
            }
            val chain = sofar + fresh
            val last = chain.lastOrNull() ?: return
            if (more) {
                partialChains[f.communityId] = chain
                node.send(from, Frame.CommunityChainRequest(f.communityId, last.version + 1))
                return
            }
            partialChains.remove(f.communityId)
            if (last.member(myId) == null) return // not for us
            synchronized(communityLock) {
                if (store.community(f.communityId) != null) return
                chain.forEach { store.saveCommunity(it) }
            }
            afterVersionChange(null, last, from)
        } else {
            for (v in versions) {
                val now = store.community(f.communityId) ?: return
                when {
                    v.version == now.version + 1 -> if (!applyVersion(v, from, relay = false)) return
                    v.version <= now.version -> resolveFork(v, from)
                    else -> return
                }
            }
            if (more) store.community(f.communityId)?.let { node.send(from, Frame.CommunityChainRequest(it.id, it.version + 1)) }
        }
    }

    private val partialChains = ConcurrentHashMap<String, List<CommunityDescriptor>>()

    private fun answerChainRequest(conn: PeerConnection, req: Frame.CommunityChainRequest) {
        val c = store.community(req.communityId) ?: return
        val from = conn.peer.id
        // Members (invited too) may read the history; so may people removed in the latest version (to learn it).
        val prev = store.communityVersion(c.id, c.version - 1)
        if (c.member(from) == null && prev?.member(from) == null) return
        var bytes = 0
        val batch = store.communityChain(c.id, req.fromVersion.coerceAtLeast(1)).asSequence()
            .map { it.encode() }
            .takeWhile { bytes += it.size; bytes < 2 * 1024 * 1024 }
            .take(CHAIN_BATCH).toList()
        if (batch.isNotEmpty()) conn.send(Frame.CommunityChain(c.id, batch))
    }

    /** Checks and stores the next version. Returns false (and logs why) if it breaks the rules. */
    private fun applyVersion(d: CommunityDescriptor, from: String, relay: Boolean = true): Boolean {
        val prev = synchronized(communityLock) {
            val cur = store.community(d.id) ?: return false
            if (d.version != cur.version + 1) return false
            Governance.check(cur, d)?.let { NetLog.log("community ${NetLog.short(d.id)} v${d.version} from ${NetLog.short(from)} rejected: $it"); return false }
            store.saveCommunity(d)
            cur
        }
        afterVersionChange(prev, d, from)
        if (!relay) return true
        // Pass it on, so people who aren't connected to the signer get it too.
        val frame = Frame.CommunityUpdate(d.encode())
        (d.members.map { it.id } + prev.members.filter { d.member(it.id) == null }.map { it.id })
            .filter { it != myId && it != from && it != d.signer.id }.distinct()
            .forEach { node.send(it, frame) }
        return true
    }

    /**
     * Two valid versions with the same number: two admins changed the community at the same moment.
     * Everyone keeps the one with the smaller fingerprint, so all apps end up agreeing; the other change
     * is dropped and its author can simply make it again.
     */
    private fun resolveFork(d: CommunityDescriptor, from: String) {
        val mineAtThatVersion = store.communityVersion(d.id, d.version) ?: return
        if (mineAtThatVersion == d || d.hash >= mineAtThatVersion.hash) {
            // Ours wins (or it's the same): make sure the sender learns about it.
            if (mineAtThatVersion != d) store.communityChain(d.id, d.version).takeIf { it.isNotEmpty() }?.let { chain ->
                node.send(from, Frame.CommunityChain(d.id, chain.take(CHAIN_BATCH).map { it.encode() }))
            }
            return
        }
        val base = store.communityVersion(d.id, d.version - 1) ?: return
        if (Governance.check(base, d) != null) return
        val lostOurs = store.communityChain(d.id, d.version).any { it.signer.id == myId }
        synchronized(communityLock) {
            store.rollbackCommunity(d.id, d.version - 1)
            store.saveCommunity(d)
        }
        NetLog.log("community ${NetLog.short(d.id)}: kept ${nameOf(d.signer.id)}'s v${d.version} over a simultaneous change")
        if (lostOurs) _events.tryEmit(ServiceEvent.Notice("Someone changed ${d.name} at the same moment as you, and their change was kept. Please try yours again."))
        afterVersionChange(base, d, from)
        node.send(from, Frame.CommunityChainRequest(d.id, d.version + 1))
    }

    private fun sendCommunityHello(c: CommunityDescriptor, peerId: String) {
        node.send(peerId, Frame.CommunityUpdate(c.encode()))
        if (c.active(myId) == null || c.active(peerId) == null) return
        store.myChain(c.id)?.let { node.send(peerId, Frame.SenderKey(c.id, it.encode())) }
        node.send(peerId, Frame.SyncRequest(c.id, store.envelopeIds(c.id).takeLast(1000)))
    }

    // ---- PeerListener ----------------------------------------------------------------------

    override fun onConnected(conn: PeerConnection) {
        val peerId = conn.peer.id
        val known = isContact(peerId) || sharesCommunity(peerId)
        if (store.contact(peerId)?.blocked == true) { conn.close(); return }
        conn.send(profileFrame())
        if (!known) {
            addRequest(conn.peer, _status.value[peerId]?.displayName ?: "Someone")
            return
        }
        // Deliver what waited while they were offline, and anything sent over a link that died before
        // they confirmed it (the cause of messages stuck "sent" in beta 2). They skip duplicates.
        if (isContact(peerId)) {
            for (m in store.unconfirmed(peerId, myId, System.currentTimeMillis() - RESEND_WINDOW_MS)) {
                val ok = when (m.kind) {
                    MessageKind.TEXT -> conn.send(Frame.Text(m.id, m.timestamp, m.body))
                    MessageKind.FILE -> m.fileId?.let { store.file(it) }?.let { conn.send(Frame.FileOffer(m.id, m.timestamp, it.manifest)) } ?: false
                    else -> false
                }
                if (ok) store.updateState(m.id, DeliveryState.SENT)
            }
            val deletes = store.pendingRemoteDeletes(peerId)
            if (deletes.isNotEmpty() && conn.send(Frame.DeleteMessages(deletes))) store.clearRemoteDeletes(peerId, deletes)
            changed(peerId)
        }
        for (c in _communities.value) if (c.member(peerId) != null) sendCommunityHello(c, peerId)
        // Look for more sources for anything we are downloading.
        _transfers.value.values.filter { it.status == TransferStatus.ACTIVE || it.status == TransferStatus.WAITING_FOR_PEERS }
            .forEach { conn.send(Frame.WhoHas(it.fileId)) }
    }

    override fun onDisconnected(conn: PeerConnection) {
        val id = conn.peer.id
        val now = System.currentTimeMillis()
        _status.update { s -> s[id]?.let { s + (id to it.copy(presence = Presence.OFFLINE, typing = false, lastSeen = now, awaitingAcceptance = false)) } ?: s }
        swarm.onPeerDisconnected(id)
        avatarAnnounced.remove(conn)
        // Try again soon: if they only restarted the app or switched networks, we find them in seconds.
        scope.launch {
            delay(2_000)
            wake.trySend(Unit)
        }
    }

    override fun onFrame(conn: PeerConnection, frame: Frame) {
        val from = conn.peer.id
        if (frame is Frame.Profile) {
            onProfile(conn, frame)
            return
        }
        // Community versions check themselves (signatures + rules), so they're accepted from anyone we're
        // connected to: that's how an invitation from an admin who isn't our contact reaches us.
        when (frame) {
            is Frame.CommunityUpdate -> { handleCommunityUpdate(from, frame.descriptor); return }
            is Frame.CommunityChain -> { handleCommunityChain(from, frame); return }
            else -> Unit
        }
        val contact = isContact(from)
        val member = sharesCommunity(from)
        if (!contact && !member) return

        when (frame) {
            is Frame.Text -> if (contact) {
                if (!store.hasMessage(frame.id)) {
                    NetLog.show("message ← ${NetLog.who(from)}  ${frame.body.length} chars")
                    val ts = frame.timestamp.coerceAtMost(System.currentTimeMillis() + 60_000)
                    store.saveMessage(ChatMessage(frame.id, from, from, ts, MessageKind.TEXT, frame.body.take(MAX_TEXT), state = DeliveryState.DELIVERED))
                }
                conn.send(Frame.Ack(frame.id, DeliveryState.DELIVERED))
                _status.update { s -> s[from]?.let { s + (from to it.copy(typing = false)) } ?: s }
                changed(from)
            }
            is Frame.Ack -> {
                if (frame.state == DeliveryState.DELIVERED) NetLog.show("${NetLog.who(from)} confirmed delivery of ${NetLog.short(frame.messageId)}")
                val m = store.message(frame.messageId)
                if (m != null && m.authorId == myId && m.conversationId == from) {
                    store.updateState(m.id, frame.state)
                    changed(from)
                }
            }
            is Frame.Typing -> if (contact) {
                _status.update { s ->
                    val cur = s[from] ?: PeerStatus(store.contact(from)?.displayName ?: "")
                    s + (from to cur.copy(typing = frame.active, typingUntil = System.currentTimeMillis() + 6000))
                }
            }
            is Frame.Nudge -> if (contact) {
                NetLog.show("nudge ← ${NetLog.who(from)}")
                onNudge(from, frame)
            }
            is Frame.FileOffer -> if (contact) {
                NetLog.show("file offer ← ${NetLog.who(from)}  ${frame.manifest.name}  ${frame.manifest.size} B")
                swarm.registerOffer(frame.manifest, from, from)
                if (!store.hasMessage(frame.messageId)) {
                    store.saveMessage(
                        ChatMessage(frame.messageId, from, from, frame.timestamp, MessageKind.FILE, frame.manifest.name, frame.manifest.fileId, DeliveryState.DELIVERED),
                    )
                }
                conn.send(Frame.Ack(frame.messageId, DeliveryState.DELIVERED))
                changed(from)
            }
            is Frame.FileDecline -> _events.tryEmit(ServiceEvent.Notice("${nameOf(from)} declined the file"))
            is Frame.AvatarInfo -> when {
                frame.hash.isEmpty() -> if (_avatars.value.containsKey(from)) {
                    store.deleteAvatar(from)
                    _avatars.update { it - from }
                }
                frame.hash != _avatars.value[from]?.let(::avatarHash) -> conn.send(Frame.AvatarRequest(frame.hash))
                else -> Unit
            }
            is Frame.AvatarRequest -> {
                val mine = _avatars.value[myId]
                if (mine != null && avatarHash(mine) == frame.hash) conn.send(Frame.AvatarData(mine))
            }
            is Frame.AvatarData -> if (AvatarImage.isAcceptable(frame.image)) {
                store.saveAvatar(from, frame.image)
                _avatars.update { it + (from to frame.image) }
            }
            is Frame.Unknown -> Unit // from a newer version: ignore
            Frame.RequestPending -> {
                _status.update { s -> s[from]?.let { s + (from to it.copy(awaitingAcceptance = true)) } ?: s }
                NetLog.show("${NetLog.who(from)} is connected but hasn't accepted you as a contact yet")
            }
            is Frame.ChunkRequest -> swarm.onChunkRequest(from, frame)
            is Frame.ChunkData -> swarm.onChunkData(from, frame)
            is Frame.ChunkUnavailable -> swarm.onChunkUnavailable(from, frame)
            is Frame.Have -> swarm.addSource(frame.fileId, from)
            is Frame.WhoHas -> swarm.onWhoHas(from, frame.fileId)
            is Frame.CommunityUpdate, is Frame.CommunityChain -> Unit // handled above
            is Frame.CommunityChainRequest -> answerChainRequest(conn, frame)
            is Frame.SenderKey -> {
                val c = store.community(frame.communityId) ?: return
                if (c.active(from) == null || c.active(myId) == null) return
                val chain = runCatching { SenderChain.decode(frame.chain) }.getOrNull() ?: return
                synchronized(communityLock) {
                    // Keep the first copy we got for this epoch, so older posts still decrypt.
                    if (store.peerChain(c.id, from, chain.epoch) == null) {
                        store.savePeerChain(c.id, from, chain.epoch, ReceiverChain(chain))
                    }
                }
                retryPending(c)
            }
            is Frame.GroupPost -> handleGroupPost(from, frame.envelope)
            is Frame.SyncRequest -> {
                val c = store.community(frame.communityId) ?: return
                if (c.active(from) == null || c.active(myId) == null) return
                val known = frame.knownIds.toHashSet()
                store.envelopeIds(c.id).filter { it !in known }.takeLast(500).forEach { id ->
                    store.envelope(c.id, id)?.let { conn.send(Frame.GroupPost(it)) }
                }
            }
            is Frame.DeleteMessages -> if (contact) onRemoteDelete(from, frame.messageIds)
            is Frame.Profile, Frame.Ping, Frame.Pong -> Unit
        }
    }

    private fun onProfile(conn: PeerConnection, p: Frame.Profile) {
        val id = conn.peer.id
        // Newest addresses first, but remember older ones too: networks change back and forth (home, work, VPN).
        val port = p.endpoints.firstOrNull()?.substringAfterLast(':') ?: DEFAULT_PORT.toString()
        val fresh = p.endpoints + "${conn.channel.remoteAddress}:$port"
        val endpoints = (fresh + learnedEndpoints[id].orEmpty() + store.contact(id)?.endpoints.orEmpty()).distinct().take(MAX_ENDPOINTS)
        learnedEndpoints[id] = endpoints
        _status.update { s ->
            val cur = s[id]
            s + (id to PeerStatus(
                p.displayName.take(64), p.presence, p.personalMessage.take(140), cur?.typing ?: false, cur?.typingUntil ?: 0,
                System.currentTimeMillis(), p.client.take(64), p.features,
            ))
        }
        if ("avatar" in p.features && (isContact(id) || sharesCommunity(id)) && avatarAnnounced.add(conn)) {
            conn.send(Frame.AvatarInfo(myAvatarHash()))
        }
        store.contact(id)?.let { c ->
            if (c.displayName != p.displayName || c.endpoints != endpoints) {
                store.saveContact(c.copy(displayName = p.displayName.take(64), endpoints = endpoints))
                refreshContacts()
            }
        }
        if (requests.containsKey(id)) {
            val isNew = _requests.value.none { it.id == id && it.displayName == p.displayName.take(64) }
            addRequest(conn.peer, p.displayName.take(64))
            if (isNew) _events.tryEmit(ServiceEvent.ContactRequest(id, p.displayName))
            // Let them know why nothing they send shows up yet.
            if ("request-status" in p.features) conn.send(Frame.RequestPending)
            NetLog.show("${NetLog.who(id)} wants to add you (contact request)")
        }
    }

    private fun onNudge(from: String, n: Frame.Nudge) {
        val now = System.currentTimeMillis()
        if (now - (lastNudgeReceived[from] ?: 0) < NUDGE_COOLDOWN_MS / 2) return // anti-spam
        lastNudgeReceived[from] = now
        val name = nameOf(from)
        if (!store.hasMessage(n.id)) {
            store.saveMessage(ChatMessage(n.id, from, from, now, MessageKind.NUDGE, "$name just sent you a Nudge!", state = DeliveryState.DELIVERED))
        }
        changed(from)
        val busy = _me.value.presence == Presence.BUSY
        if (setting("allow_nudges", true) && !busy) _events.tryEmit(ServiceEvent.NudgeReceived(from, name))
    }

    private fun onLanPeer(card: ContactCard, address: String) {
        if (card.identity.id == myId) return
        _nearby.update { it + (card.identity.id to card) }
        val port = card.endpoints.firstOrNull()?.substringAfterLast(':') ?: DEFAULT_PORT.toString()
        val known = learnedEndpoints[card.identity.id].orEmpty()
        val fresh = (listOf("$address:$port") + card.endpoints + known).distinct().take(MAX_ENDPOINTS)
        if (fresh != known) {
            learnedEndpoints[card.identity.id] = fresh
            if (!node.isConnected(card.identity.id)) wake.trySend(Unit)
        }
    }

    private fun expireTyping() {
        val now = System.currentTimeMillis()
        if (_status.value.values.any { it.typing && it.typingUntil < now }) {
            _status.update { s -> s.mapValues { (_, v) -> if (v.typing && v.typingUntil < now) v.copy(typing = false) else v } }
        }
    }

    fun nameOf(id: String): String =
        store.contact(id)?.shownName
            ?: _status.value[id]?.displayName?.takeIf { it.isNotBlank() }
            ?: _communities.value.firstNotNullOfOrNull { it.member(id)?.displayName }
            ?: if (id == myId) identity.displayName else id.take(8)

    private fun changed(conversationId: String) {
        _events.tryEmit(ServiceEvent.MessagesChanged(conversationId))
    }

    companion object {
        const val DEFAULT_PORT = 47800
        const val RECONNECT_INTERVAL_MS = 10_000L
        const val MAX_ENDPOINTS = 10
        const val CHAIN_BATCH = 200
        /** What this version understands, sent in our profile so newer frames only go to apps that know them. */
        val FEATURES = listOf("avatar", "communities-v2", "unknown-frames-ok", "request-status")
        /** How far back unconfirmed messages are sent again after a reconnect. */
        const val RESEND_WINDOW_MS = 14L * 24 * 3600 * 1000
        const val NUDGE_COOLDOWN_MS = 10_000L
        const val MAX_TEXT = 16_000
    }
}
