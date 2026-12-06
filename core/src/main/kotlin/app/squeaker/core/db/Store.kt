package app.squeaker.core.db

import app.squeaker.core.crypto.Identity
import app.squeaker.core.crypto.ReceiverChain
import app.squeaker.core.crypto.SenderChain
import app.squeaker.core.model.ChatMessage
import app.squeaker.core.model.CommunityDescriptor
import app.squeaker.core.model.Contact
import app.squeaker.core.model.DeliveryState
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

    // communities
    fun communities(): List<CommunityDescriptor> = db.scan(C.COMMUNITIES).map { CommunityDescriptor.decode(it.second) }
    fun community(id: String) = db.get(C.COMMUNITIES, id)?.let { CommunityDescriptor.decode(it) }
    fun saveCommunity(c: CommunityDescriptor) = db.put(C.COMMUNITIES, c.id, c.encode())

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
