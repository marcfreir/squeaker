package app.squeaker.core.crypto

import app.squeaker.core.codec.BinReader
import app.squeaker.core.codec.encodeBytes
import java.security.GeneralSecurityException

/**
 * Group (community) encryption with "sender keys", the scheme Signal and WhatsApp use for groups.
 *
 * Every member owns a sending chain per community. They hand its starting state to each other
 * member over the pairwise end-to-end channel. Each post uses a one-time message key and the
 * chain moves forward with a one-way function, so a stolen chain key cannot decrypt older posts
 * (forward secrecy). When a member leaves, everyone starts a new epoch with fresh chains.
 *
 * Posts are also signed with the author's Ed25519 identity key, so members who relay a post
 * (gossip) cannot change it or pretend to be the author.
 */
class SenderChain(val epoch: Int, val iteration: Int, private val chainKey: ByteArray) {

    fun messageKey(): ByteArray = Crypto.hmac(chainKey, byteArrayOf(0x01))
    fun next(): SenderChain = SenderChain(epoch, iteration + 1, Crypto.hmac(chainKey, byteArrayOf(0x02)))

    fun encode(): ByteArray = encodeBytes { int(epoch); int(iteration); bytes(chainKey) }

    companion object {
        fun fresh(epoch: Int) = SenderChain(epoch, 0, Crypto.randomBytes(32))
        fun decode(b: ByteArray): SenderChain { val r = BinReader(b); return SenderChain(r.int(), r.int(), r.bytes()) }
    }
}

/** Receiving state for one author's chain; tolerates out-of-order delivery (gossip). */
class ReceiverChain(private var chain: SenderChain) {
    private val skipped = LinkedHashMap<Int, ByteArray>()

    val epoch get() = chain.epoch

    fun keyFor(iteration: Int): ByteArray {
        skipped.remove(iteration)?.let { return it }
        if (iteration < chain.iteration) throw GeneralSecurityException("Message key already used or too old")
        if (iteration - chain.iteration > MAX_SKIP) throw GeneralSecurityException("Too many skipped messages")
        while (chain.iteration < iteration) {
            skipped[chain.iteration] = chain.messageKey()
            chain = chain.next()
            if (skipped.size > MAX_SKIPPED_KEYS) skipped.remove(skipped.keys.first())
        }
        val key = chain.messageKey()
        chain = chain.next()
        return key
    }

    fun encode(): ByteArray = encodeBytes {
        bytes(chain.encode())
        list(skipped.entries.toList()) { int(it.key); bytes(it.value) }
    }

    companion object {
        const val MAX_SKIP = 2000
        const val MAX_SKIPPED_KEYS = 2000

        fun decode(b: ByteArray): ReceiverChain {
            val r = BinReader(b)
            val rc = ReceiverChain(SenderChain.decode(r.bytes()))
            r.list { rc.skipped[int()] = bytes() }
            return rc
        }
    }
}

/** An encrypted + signed community post as it travels between members. */
class GroupEnvelope(
    val communityId: String,
    val authorId: String,
    val epoch: Int,
    val iteration: Int,
    val ciphertext: ByteArray,
    val signature: ByteArray,
) {
    val id: String by lazy { Crypto.base32(Crypto.sha256(toBytes())).take(24) }

    fun signedPart(): ByteArray = signedPartOf(communityId, authorId, epoch, iteration, ciphertext)

    fun toBytes(): ByteArray = encodeBytes { raw(signedPart()); bytes(signature) }

    companion object {
        private fun signedPartOf(c: String, a: String, e: Int, i: Int, ct: ByteArray) = encodeBytes {
            string("squeak-group-v1"); string(c); string(a); int(e); int(i); bytes(ct)
        }

        fun fromBytes(b: ByteArray): GroupEnvelope {
            val r = BinReader(b)
            require(r.string() == "squeak-group-v1")
            return GroupEnvelope(r.string(), r.string(), r.int(), r.int(), r.bytes(), r.bytes())
        }

        /** Encrypts [plaintext] with the author's chain and returns the envelope plus the advanced chain. */
        fun create(author: Identity, communityId: String, chain: SenderChain, plaintext: ByteArray): Pair<GroupEnvelope, SenderChain> {
            val aad = encodeBytes { string(communityId); string(author.id); int(chain.epoch); int(chain.iteration) }
            val ct = Crypto.seal(chain.messageKey(), plaintext, aad)
            val sig = author.sign(signedPartOf(communityId, author.id, chain.epoch, chain.iteration, ct))
            return GroupEnvelope(communityId, author.id, chain.epoch, chain.iteration, ct, sig) to chain.next()
        }

        fun open(envelope: GroupEnvelope, author: PublicIdentity, receiver: ReceiverChain): ByteArray {
            if (author.id != envelope.authorId) throw GeneralSecurityException("Author mismatch")
            if (!author.verify(envelope.signedPart(), envelope.signature)) throw GeneralSecurityException("Bad signature")
            if (receiver.epoch != envelope.epoch) throw GeneralSecurityException("Unknown epoch ${envelope.epoch}")
            val aad = encodeBytes { string(envelope.communityId); string(envelope.authorId); int(envelope.epoch); int(envelope.iteration) }
            return Crypto.open(receiver.keyFor(envelope.iteration), envelope.ciphertext, aad)
        }
    }
}
