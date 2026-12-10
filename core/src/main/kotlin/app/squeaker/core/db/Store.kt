package app.squeaker.core.db

import app.squeaker.core.crypto.Identity
import app.squeaker.core.crypto.ReceiverChain
import app.squeaker.core.crypto.SenderChain
import app.squeaker.core.model.ChatMessage
import app.squeaker.core.model.CommunityDescriptor
import app.squeaker.core.model.Contact
import app.squeaker.core.model.DeliveryState
import app.squeaker.core.model.MessageKind
import app.squeaker.core.model.FileRecord

/**
 * Typed collections on top of [SqueakDB]. Every key layout is chosen so the sorted
 * index answers the app's queries directly (e.g. messages are keyed by
 * conversation + zero-padded timestamp, so "latest 100 in this chat" is a range read).
 */
class Store(val db: SqueakDB) {

    private object C {
        const val META = "meta"
        const val CONTACTS = "contacts"
        const val MESSAGES = "messages"
        const val MESSAGE_KEYS = "message_keys"
        const val COMMUNITIES = "communities"
        const val COMMUNITY_LOG = "community_log"
        const val AVATARS = "avatars"
        const val ENVELOPES = "envelopes"
        const val PENDING = "pending_envelopes"
        const val REMOTE_DELETES = "remote_deletes"
        const val MY_CHAINS = "my_chains"
        const val PEER_CHAINS = "peer_chains"
        const val FILES = "files"
        const val SETTINGS = "settings"
    }

    // identity
    fun identity(): Identity? = db.get(C.META, "identity")?.let { Identity.decode(it) }
    fun saveIdentity(id: Identity) = db.put(C.META, "identity", id.encode())

    // settings
    fun setting(key: String): String? = db.get(C.SETTINGS, key)?.toString(Charsets.UTF_8)
    fun setSetting(key: String, value: String) = db.put(C.SETTINGS, key, value.toByteArray())

    // contacts
    fun contacts(): List<Contact> = db.scan(C.CONTACTS).map { Contact.decode(it.second) }
    fun contact(id: String): Contact? = db.get(C.CONTACTS, id)?.let { Contact.decode(it) }
    fun saveContact(c: Contact) = db.put(C.CONTACTS, c.id, c.encode())
    fun deleteContact(id: String) = db.delete(C.CONTACTS, id)

    // messages
    private fun messageKey(m: ChatMessage) = "${m.conversationId}|${"%016d".format(m.timestamp)}|${m.id}"

    fun saveMessage(m: ChatMessage) {
        val key = messageKey(m)
        db.batch {
            put(C.MESSAGES, key, m.encode())
            put(C.MESSAGE_KEYS, m.id, key.toByteArray())
        }
    }

    fun message(id: String): ChatMessage? {
        val key = db.get(C.MESSAGE_KEYS, id)?.toString(Charsets.UTF_8) ?: return null
        return db.get(C.MESSAGES, key)?.let { ChatMessage.decode(it) }
    }

    fun hasMessage(id: String) = db.contains(C.MESSAGE_KEYS, id)

    fun updateState(id: String, state: DeliveryState): ChatMessage? {
        val m = message(id) ?: return null
        if (m.state.ordinal >= state.ordinal && state != DeliveryState.FAILED) return m
        val updated = m.copy(state = state)
        db.put(C.MESSAGES, messageKey(updated), updated.encode())
        return updated
    }

    fun messages(conversationId: String, limit: Int = 200): List<ChatMessage> =
        db.scan(C.MESSAGES, "$conversationId|", limit, fromEnd = true).map { ChatMessage.decode(it.second) }

    fun queued(conversationId: String): List<ChatMessage> =
        messages(conversationId, Int.MAX_VALUE).filter { it.state == DeliveryState.QUEUED }

    /**
     * Our messages to [conversationId] since [since] that the other side hasn't confirmed: still queued, or sent
     * over a link that died before their "delivered" receipt came back. Safe to send again: receivers skip duplicates.
     */
    fun unconfirmed(conversationId: String, myId: String, since: Long): List<ChatMessage> =
        messages(conversationId, 2000).filter {
            it.authorId == myId && it.timestamp >= since &&
                (it.state == DeliveryState.QUEUED || it.state == DeliveryState.SENT) &&
                (it.kind == MessageKind.TEXT || it.kind == MessageKind.FILE)
        }

    /** Removes one message. Returns it, or null if it didn't exist. */
    fun deleteMessage(id: String): ChatMessage? {
        val key = db.get(C.MESSAGE_KEYS, id)?.toString(Charsets.UTF_8) ?: return null
        val m = db.get(C.MESSAGES, key)?.let { ChatMessage.decode(it) }
        db.batch {
            delete(C.MESSAGES, key)
            delete(C.MESSAGE_KEYS, id)
        }
        return m
    }

    /** "Delete for everyone" requests waiting for a contact who is offline. */
    fun queueRemoteDelete(contactId: String, messageId: String) = db.put(C.REMOTE_DELETES, "$contactId|$messageId", ByteArray(0))
    fun pendingRemoteDeletes(contactId: String): List<String> = db.keys(C.REMOTE_DELETES, "$contactId|").map { it.substringAfter('|') }
    fun clearRemoteDeletes(contactId: String, ids: List<String>) = db.batch { ids.forEach { delete(C.REMOTE_DELETES, "$contactId|$it") } }

    fun deleteConversation(conversationId: String) {
        val keys = db.keys(C.MESSAGES, "$conversationId|")
        db.batch {
            keys.forEach { k ->
                delete(C.MESSAGES, k)
                delete(C.MESSAGE_KEYS, k.substringAfterLast('|'))
            }
        }
    }

    // profile pictures (ours under our own id)
    fun avatars(): Map<String, ByteArray> = db.scan(C.AVATARS).toMap()
    fun saveAvatar(id: String, image: ByteArray) = db.put(C.AVATARS, id, image)
    fun deleteAvatar(id: String) = db.delete(C.AVATARS, id)

    // communities
    /** Current version of every community. Beta-1 communities (older format) are skipped. */
    fun communities(): List<CommunityDescriptor> =
        db.scan(C.COMMUNITIES).mapNotNull { runCatching { CommunityDescriptor.decode(it.second) }.getOrNull() }

    fun community(id: String): CommunityDescriptor? =
        db.get(C.COMMUNITIES, id)?.let { runCatching { CommunityDescriptor.decode(it) }.getOrNull() }

    /** Stores [c] as the current version and adds it to the community's history, atomically. */
    fun saveCommunity(c: CommunityDescriptor) {
        val bytes = c.encode()
        db.batch {
            put(C.COMMUNITIES, c.id, bytes)
            put(C.COMMUNITY_LOG, logKey(c.id, c.version), bytes)
        }
    }

    /** Every stored version from [fromVersion] up, oldest first: what a new member needs to check the chain. */
    fun communityChain(id: String, fromVersion: Long = 1): List<CommunityDescriptor> =
        db.scan(C.COMMUNITY_LOG, "$id|").mapNotNull { runCatching { CommunityDescriptor.decode(it.second) }.getOrNull() }
            .filter { it.version >= fromVersion }

    fun communityVersion(id: String, version: Long): CommunityDescriptor? =
        db.get(C.COMMUNITY_LOG, logKey(id, version))?.let { runCatching { CommunityDescriptor.decode(it) }.getOrNull() }

    /** Forget a community completely (after leaving, declining, or being removed). Messages are kept. */
    fun deleteCommunity(id: String) {
        val logKeys = db.keys(C.COMMUNITY_LOG, "$id|")
        db.batch {
            delete(C.COMMUNITIES, id)
            logKeys.forEach { delete(C.COMMUNITY_LOG, it) }
            delete(C.MY_CHAINS, id)
        }
    }

    /**
     * Drops versions after [keepUpTo] and makes [keepUpTo] current again. Used when two admins changed a
     * community at the same moment: everyone keeps the same one of the two (see MessengerService).
     */
    fun rollbackCommunity(id: String, keepUpTo: Long) {
        val keep = communityVersion(id, keepUpTo) ?: return
        val drop = db.keys(C.COMMUNITY_LOG, "$id|").filter { it.substringAfter('|').toLong() > keepUpTo }
        db.batch {
            drop.forEach { delete(C.COMMUNITY_LOG, it) }
            put(C.COMMUNITIES, id, keep.encode())
        }
    }

    private fun logKey(id: String, version: Long) = "$id|${"%012d".format(version)}"

    /** Raw encrypted envelopes are kept so we can relay them to members who were offline (gossip). */
    fun saveEnvelope(communityId: String, envelopeId: String, bytes: ByteArray) = db.put(C.ENVELOPES, "$communityId|$envelopeId", bytes)
    fun envelopeIds(communityId: String): List<String> = db.keys(C.ENVELOPES, "$communityId|").map { it.substringAfter('|') }
    fun envelope(communityId: String, envelopeId: String) = db.get(C.ENVELOPES, "$communityId|$envelopeId")
    fun hasEnvelope(communityId: String, envelopeId: String) = db.contains(C.ENVELOPES, "$communityId|$envelopeId")

    /** Envelopes we could not decrypt yet (the author's sender key has not reached us). */
    fun markEnvelopePending(communityId: String, envelopeId: String, pending: Boolean) =
        if (pending) db.put(C.PENDING, "$communityId|$envelopeId", ByteArray(0)) else db.delete(C.PENDING, "$communityId|$envelopeId")
    fun pendingEnvelopeIds(communityId: String): List<String> = db.keys(C.PENDING, "$communityId|").map { it.substringAfter('|') }

    fun myChain(communityId: String): SenderChain? = db.get(C.MY_CHAINS, communityId)?.let { SenderChain.decode(it) }
    fun saveMyChain(communityId: String, chain: SenderChain) = db.put(C.MY_CHAINS, communityId, chain.encode())

    fun peerChain(communityId: String, authorId: String, epoch: Int): ReceiverChain? =
        db.get(C.PEER_CHAINS, "$communityId|$authorId|$epoch")?.let { ReceiverChain.decode(it) }

    fun savePeerChain(communityId: String, authorId: String, epoch: Int, chain: ReceiverChain) =
        db.put(C.PEER_CHAINS, "$communityId|$authorId|$epoch", chain.encode())

    // files
    fun files(): List<FileRecord> = db.scan(C.FILES).map { FileRecord.decode(it.second) }
    fun file(id: String): FileRecord? = db.get(C.FILES, id)?.let { FileRecord.decode(it) }
    fun saveFile(f: FileRecord) = db.put(C.FILES, f.fileId, f.encode())
    fun deleteFile(id: String) = db.delete(C.FILES, id)
}
