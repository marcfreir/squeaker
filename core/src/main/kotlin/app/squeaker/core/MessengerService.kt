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
import app.squeaker.core.model.Member
import app.squeaker.core.model.MessageKind
import app.squeaker.core.model.Presence
import app.squeaker.core.model.Role
import app.squeaker.core.model.TransferStatus
import app.squeaker.core.net.FileSwarm
import app.squeaker.core.net.Frame
import app.squeaker.core.net.LanDiscovery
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class PeerStatus(
    val displayName: String,
    val presence: Presence = Presence.OFFLINE,
    val personalMessage: String = "",
    val typing: Boolean = false,
    val typingUntil: Long = 0,
)

data class MyStatus(val displayName: String, val presence: Presence, val personalMessage: String)

sealed interface ServiceEvent {
    data class MessagesChanged(val conversationId: String) : ServiceEvent
    data class NudgeReceived(val contactId: String, val displayName: String) : ServiceEvent
    data class NudgeSent(val contactId: String) : ServiceEvent
    data class ContactRequest(val peerId: String, val displayName: String) : ServiceEvent
    data class Notice(val text: String) : ServiceEvent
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
    private val lastNudgeSent = ConcurrentHashMap<String, Long>()
    private val lastNudgeReceived = ConcurrentHashMap<String, Long>()
    private val learnedEndpoints = ConcurrentHashMap<String, List<String>>()
    private val communityLock = Any()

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

    private suspend fun reconnectLoop() {
        while (scope.isActive) {
            val targets = HashMap<String, Pair<PublicIdentity, List<String>>>()
            for (c in _contacts.value) if (!c.blocked) targets[c.id] = c.identity to c.endpoints
            for (com in _communities.value) for (m in com.members) {
                if (m.id != myId && m.id !in targets) targets[m.id] = m.identity to m.endpoints
            }
            for ((id, t) in targets) {
                if (node.isConnected(id)) continue
                val endpoints = (learnedEndpoints[id].orEmpty() + t.second).distinct()
                if (endpoints.isNotEmpty()) launchConnect(t.first, endpoints)
            }
            delay(15_000)
        }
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

    fun myCard(): ContactCard {
        val extra = store.setting("extra_endpoints")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        return ContactCard.create(identity, extra + node.localEndpoints())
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
        return Frame.Profile(m.displayName, m.presence.visible(), m.personalMessage, myCard().endpoints)
    }

    private fun broadcastProfile() {
        val f = profileFrame()
        node.connectedPeers().forEach { node.send(it, f) }
    }

    // ---- contacts --------------------------------------------------------------------------

    fun addContact(cardText: String): Contact {
        val card = ContactCard.parse(cardText)
        require(card.identity.id != myId) { "That is your own card" }
        return addContact(card)
    }

    fun addContact(card: ContactCard): Contact {
        val existing = store.contact(card.identity.id)
        val contact = existing?.copy(displayName = card.displayName, endpoints = card.endpoints)
            ?: Contact(card.identity, card.displayName, card.endpoints)
        store.saveContact(contact)
        requests.remove(contact.id)
        refreshContacts()
        launchConnect(contact.identity, contact.endpoints)
        return contact
    }

    /** Someone we do not know connected to us; accept them as a contact. */
    fun acceptRequest(peerId: String) {
        val who = requests.remove(peerId) ?: return
        val name = _status.value[peerId]?.displayName ?: "New contact"
        store.saveContact(Contact(who, name, learnedEndpoints[peerId].orEmpty()))
        refreshContacts()
        node.connection(peerId)?.let { onConnected(it) }
    }

    fun declineRequest(peerId: String) {
        requests.remove(peerId)
        node.connection(peerId)?.close()
    }

    fun setBlocked(contactId: String, blocked: Boolean) {
        val c = store.contact(contactId) ?: return
        store.saveContact(c.copy(blocked = blocked))
        if (blocked) node.connection(contactId)?.close()
        refreshContacts()
    }

    fun removeContact(contactId: String, deleteHistory: Boolean) {
        store.deleteContact(contactId)
        if (deleteHistory) store.deleteConversation(contactId)
        node.connection(contactId)?.close()
        refreshContacts()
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
        if (node.send(contactId, Frame.Text(msg.id, msg.timestamp, msg.body))) store.updateState(msg.id, DeliveryState.SENT)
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
        if (node.send(contactId, Frame.FileOffer(msg.id, msg.timestamp, rec.manifest))) store.updateState(msg.id, DeliveryState.SENT)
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
        scope == peerId || _communities.value.firstOrNull { it.id == scope }?.member(peerId) != null
    }

    // ---- communities ----------------------------------------------------------------------------

    fun createCommunity(name: String, description: String, channels: List<String> = listOf("general", "files", "off-topic")): CommunityDescriptor {
        val me = Member(identity.public, identity.displayName, Role.OWNER, myCard().endpoints)
        val unsigned = CommunityDescriptor(
            id = CommunityDescriptor.newId(), name = name.trim(), description = description.trim(), owner = identity.public,
            version = 1, members = listOf(me), channels = channels, createdAt = System.currentTimeMillis(),
        )
        val signed = unsigned.copy(signature = identity.sign(unsigned.body()))
        store.saveCommunity(signed)
        store.saveMyChain(signed.id, SenderChain.fresh(epoch = 0))
        _communities.value = store.communities()
        return signed
    }

    /** Only the owner signs membership changes in this version. */
    fun inviteToCommunity(communityId: String, contactId: String) {
        val c = store.community(communityId) ?: return
        require(c.owner.id == myId) { "Only the owner can invite people" }
        val contact = store.contact(contactId) ?: return
        if (c.member(contactId) != null) return
        val updated = c.copy(
            version = c.version + 1,
            members = c.members + Member(contact.identity, contact.displayName, Role.MEMBER, contact.endpoints),
        )
        publishDescriptor(updated.copy(signature = identity.sign(updated.body())))
    }

    fun removeFromCommunity(communityId: String, memberId: String) {
        val c = store.community(communityId) ?: return
        require(c.owner.id == myId && memberId != myId)
        val updated = c.copy(version = c.version + 1, members = c.members.filter { it.id != memberId })
        val signed = updated.copy(signature = identity.sign(updated.body()))
        publishDescriptor(signed)
        rotateChain(signed)
    }

    private fun publishDescriptor(d: CommunityDescriptor) {
        store.saveCommunity(d)
        _communities.value = store.communities()
        val frame = Frame.CommunityUpdate(d.encode())
        d.members.filter { it.id != myId }.forEach { m ->
            if (!node.send(m.id, frame)) launchConnect(m.identity, m.endpoints)
        }
    }

    /** Someone left: start a new sender-key epoch so they cannot read new posts. */
    private fun rotateChain(d: CommunityDescriptor) {
        val old = store.myChain(d.id)
        val fresh = SenderChain.fresh((old?.epoch ?: -1) + 1)
        store.saveMyChain(d.id, fresh)
        d.members.filter { it.id != myId }.forEach { node.send(it.id, Frame.SenderKey(d.id, fresh.encode())) }
    }

    fun postToCommunity(communityId: String, channel: String, text: String, file: File? = null): ChatMessage? {
        val c = store.community(communityId) ?: return null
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
        c.members.filter { it.id != myId }.forEach { node.send(it.id, frame) }
        changed(conv)
        return msg
    }

    fun communityFiles(communityId: String): List<FileRecord> = store.files().filter { communityId in it.sharedWith }

    private fun handleGroupPost(from: String, bytes: ByteArray) {
        val env = runCatching { GroupEnvelope.fromBytes(bytes) }.getOrNull() ?: return
        val c = store.community(env.communityId) ?: return
        if (c.member(from) == null || c.member(env.authorId) == null) return
        if (store.hasEnvelope(c.id, env.id)) return
        store.saveEnvelope(c.id, env.id, bytes)
        // Gossip: pass it on to members who may not have it yet.
        c.members.filter { it.id != myId && it.id != from && it.id != env.authorId }.forEach { node.send(it.id, Frame.GroupPost(bytes)) }
        if (!tryOpen(c, env)) store.markEnvelopePending(c.id, env.id, true)
    }

    private fun tryOpen(c: CommunityDescriptor, env: GroupEnvelope): Boolean = synchronized(communityLock) {
        val author = c.member(env.authorId) ?: return@synchronized false
        val chain = store.peerChain(c.id, env.authorId, env.epoch) ?: return@synchronized false
        val plain = try { GroupEnvelope.open(env, author.identity, chain) } catch (e: Exception) { return@synchronized false }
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
        if (!d.isValid()) return
        val existing = store.community(d.id)
        if (existing != null && (existing.owner != d.owner || existing.version >= d.version)) return
        if (existing == null && d.member(myId) == null) return
        if (d.member(myId) == null) {
            // We were removed.
            _events.tryEmit(ServiceEvent.Notice("You were removed from ${d.name}"))
        }
        store.saveCommunity(d)
        if (store.myChain(d.id) == null) store.saveMyChain(d.id, SenderChain.fresh(0))
        val removedSomeone = existing != null && existing.members.any { old -> d.member(old.id) == null }
        _communities.value = store.communities()
        if (removedSomeone && d.member(myId) != null) rotateChain(d)
        // Send our sender key to every member we can reach.
        d.members.filter { it.id != myId }.forEach { m ->
            if (node.isConnected(m.id)) sendCommunityHello(d, m.id) else launchConnect(m.identity, m.endpoints)
        }
        _events.tryEmit(ServiceEvent.Notice("Community \"${d.name}\" updated"))
    }

    private fun sendCommunityHello(c: CommunityDescriptor, peerId: String) {
        node.send(peerId, Frame.CommunityUpdate(c.encode()))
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
            requests[peerId] = conn.peer
            return
        }
        // Deliver what was queued while they were offline.
        if (isContact(peerId)) {
            for (m in store.queued(peerId)) {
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
        _status.update { s -> s[id]?.let { s + (id to it.copy(presence = Presence.OFFLINE, typing = false)) } ?: s }
        swarm.onPeerDisconnected(id)
    }

    override fun onFrame(conn: PeerConnection, frame: Frame) {
        val from = conn.peer.id
        if (frame is Frame.Profile) {
            onProfile(conn, frame)
            return
        }
        val contact = isContact(from)
        val member = sharesCommunity(from)
        if (!contact && !member) return

        when (frame) {
            is Frame.Text -> if (contact) {
                if (!store.hasMessage(frame.id)) {
                    val ts = frame.timestamp.coerceAtMost(System.currentTimeMillis() + 60_000)
                    store.saveMessage(ChatMessage(frame.id, from, from, ts, MessageKind.TEXT, frame.body.take(MAX_TEXT), state = DeliveryState.DELIVERED))
                }
                conn.send(Frame.Ack(frame.id, DeliveryState.DELIVERED))
                _status.update { s -> s[from]?.let { s + (from to it.copy(typing = false)) } ?: s }
                changed(from)
            }
            is Frame.Ack -> {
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
            is Frame.Nudge -> if (contact) onNudge(from, frame)
            is Frame.FileOffer -> if (contact) {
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
            is Frame.ChunkRequest -> swarm.onChunkRequest(from, frame)
            is Frame.ChunkData -> swarm.onChunkData(from, frame)
            is Frame.ChunkUnavailable -> swarm.onChunkUnavailable(from, frame)
            is Frame.Have -> swarm.addSource(frame.fileId, from)
            is Frame.WhoHas -> swarm.onWhoHas(from, frame.fileId)
            is Frame.CommunityUpdate -> handleCommunityUpdate(from, frame.descriptor)
            is Frame.SenderKey -> {
                val c = store.community(frame.communityId) ?: return
                if (c.member(from) == null) return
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
                if (c.member(from) == null) return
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
        val endpoints = (p.endpoints + "${conn.channel.remoteAddress}:${p.endpoints.firstOrNull()?.substringAfterLast(':') ?: DEFAULT_PORT}").distinct().take(8)
        learnedEndpoints[id] = endpoints
        _status.update { s ->
            val cur = s[id]
            s + (id to PeerStatus(p.displayName.take(64), p.presence, p.personalMessage.take(140), cur?.typing ?: false, cur?.typingUntil ?: 0))
        }
        store.contact(id)?.let { c ->
            if (c.displayName != p.displayName || c.endpoints != endpoints) {
                store.saveContact(c.copy(displayName = p.displayName.take(64), endpoints = endpoints))
                refreshContacts()
            }
        }
        if (requests.containsKey(id)) _events.tryEmit(ServiceEvent.ContactRequest(id, p.displayName))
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
        learnedEndpoints[card.identity.id] = (listOf("$address:$port") + card.endpoints).distinct()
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
        const val NUDGE_COOLDOWN_MS = 10_000L
        const val MAX_TEXT = 16_000
    }
}
