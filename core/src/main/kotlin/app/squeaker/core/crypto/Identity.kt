package app.squeaker.core.crypto

import app.squeaker.core.codec.BinReader
import app.squeaker.core.codec.BinWriter
import app.squeaker.core.codec.encodeBytes
import java.security.KeyPair
import java.security.PublicKey

/**
 * The public half of someone's identity: an X25519 key (for key agreement) and an
 * Ed25519 key (for signatures). The user id is derived from the signing key, so it
 * cannot be forged without the private key.
 */
class PublicIdentity(val dhPublic: ByteArray, val signPublic: ByteArray) {
    val id: String by lazy { idOf(signPublic) }

    val dhKey: PublicKey by lazy { Crypto.dhPublic(dhPublic) }
    val signKey: PublicKey by lazy { Crypto.signPublic(signPublic) }

    fun verify(data: ByteArray, signature: ByteArray): Boolean = Crypto.verify(signKey, data, signature)

    fun write(w: BinWriter) { w.bytes(dhPublic).bytes(signPublic) }

    override fun equals(other: Any?): Boolean =
        other is PublicIdentity && dhPublic.contentEquals(other.dhPublic) && signPublic.contentEquals(other.signPublic)

    override fun hashCode(): Int = signPublic.contentHashCode()

    companion object {
        fun read(r: BinReader) = PublicIdentity(r.bytes(), r.bytes())

        /** 20 base32 characters = 100 bits of the SHA-256 of the signing key. */
        fun idOf(signPublic: ByteArray): String = Crypto.base32(Crypto.sha256("squeak-id".toByteArray(), signPublic)).take(20)
    }
}

/** The user's own long-term identity. Only ever stored inside the encrypted local database. */
class Identity(val displayName: String, val dh: KeyPair, val signing: KeyPair) {
    val public = PublicIdentity(dh.public.encoded, signing.public.encoded)
    val id: String get() = public.id

    fun sign(data: ByteArray): ByteArray = Crypto.sign(signing.private, data)

    fun withName(name: String) = Identity(name, dh, signing)

    /**
     * The same Ed25519 signing key as a 32-byte seed, for the Squeak protocol
     * (`app.squeaker.protocol.SqueakKeys.fromSeed`). One key = one person, in the
     * messenger and on the social side.
     */
    fun squeakSeed(): ByteArray {
        val pkcs8 = signing.private.encoded
        // JDK Ed25519 PKCS#8: 16 bytes of ASN.1 header followed by the 32-byte seed.
        check(pkcs8.size == 48) { "Unexpected Ed25519 key encoding (${pkcs8.size} bytes)" }
        return pkcs8.copyOfRange(16, 48)
    }

    fun encode(): ByteArray = encodeBytes {
        string(displayName)
        bytes(dh.private.encoded); bytes(dh.public.encoded)
        bytes(signing.private.encoded); bytes(signing.public.encoded)
    }

    companion object {
        fun create(displayName: String) = Identity(displayName, Crypto.generateDhKeyPair(), Crypto.generateSigningKeyPair())

        fun decode(bytes: ByteArray): Identity {
            val r = BinReader(bytes)
            val name = r.string()
            val dhPriv = Crypto.dhPrivate(r.bytes()); val dhPub = Crypto.dhPublic(r.bytes())
            val sPriv = Crypto.signPrivate(r.bytes()); val sPub = Crypto.signPublic(r.bytes())
            return Identity(name, KeyPair(dhPub, dhPriv), KeyPair(sPub, sPriv))
        }
    }
}

/**
 * A safety number both people can compare in person or over a call, like Signal's.
 * 60 digits: 30 derived from each identity, ordered so both sides see the same string.
 */
object SafetyNumber {
    private const val ITERATIONS = 5200

    private fun half(identity: PublicIdentity): String {
        var hash = Crypto.sha512(byteArrayOf(0, 1), identity.signPublic, identity.dhPublic)
        repeat(ITERATIONS) { hash = Crypto.sha512(hash, identity.signPublic) }
        val sb = StringBuilder()
        for (i in 0 until 6) {
            // 5 bytes -> number mod 100000 -> 5 digits (same construction Signal uses)
            var chunk = 0L
            for (j in 0 until 5) chunk = (chunk shl 8) or (hash[i * 5 + j].toLong() and 0xFF)
            sb.append("%05d".format(chunk % 100_000))
        }
        return sb.toString()
    }

    fun of(a: PublicIdentity, b: PublicIdentity): String {
        val ha = half(a)
        val hb = half(b)
        val joined = if (a.id < b.id) ha + hb else hb + ha
        return joined.chunked(5).joinToString(" ")
    }
}

/**
 * A signed "business card" exchanged out-of-band (QR, copy/paste, LAN discovery).
 * Since there is no server, this is how two people find and trust each other.
 */
class ContactCard(
    val displayName: String,
    val identity: PublicIdentity,
    val endpoints: List<String>,
    val issuedAt: Long,
    /** After this moment the code is refused, because the addresses inside it are probably out of date. */
    val expiresAt: Long,
    val signature: ByteArray,
    private val version: Int = 2,
) {
    private fun body(): ByteArray =
        if (version == 1) bodyV1(displayName, identity, endpoints, issuedAt) else bodyOf(displayName, identity, endpoints, issuedAt, expiresAt)

    fun isValid(): Boolean = identity.verify(body(), signature)

    fun isExpired(now: Long = System.currentTimeMillis()) = now > expiresAt

    fun toBytes(): ByteArray = encodeBytes { raw(body()); bytes(signature) }

    fun toText(): String = PREFIX + Crypto.b64url(toBytes())

    companion object {
        const val PREFIX = "squeak:"

        /** How long a new invite code works. Long enough to send it, short enough that its addresses are fresh. */
        const val DEFAULT_TTL_MS = 24 * 60 * 60 * 1000L

        private fun bodyOf(name: String, id: PublicIdentity, endpoints: List<String>, issuedAt: Long, expiresAt: Long) = encodeBytes {
            string("squeak-card-v2"); string(name); id.write(this); strings(endpoints); long(issuedAt); long(expiresAt)
        }

        private fun bodyV1(name: String, id: PublicIdentity, endpoints: List<String>, issuedAt: Long) = encodeBytes {
            string("squeak-card-v1"); string(name); id.write(this); strings(endpoints); long(issuedAt)
        }

        fun create(me: Identity, endpoints: List<String>, ttlMs: Long = DEFAULT_TTL_MS, now: Long = System.currentTimeMillis()): ContactCard {
            val expires = now + ttlMs
            val sig = me.sign(bodyOf(me.displayName, me.public, endpoints, now, expires))
            return ContactCard(me.displayName, me.public, endpoints, now, expires, sig)
        }

        /** Parses and verifies the signature. Does NOT check expiry: see [parse] for invite codes people paste. */
        fun fromBytes(bytes: ByteArray): ContactCard {
            val r = BinReader(bytes)
            val card = when (r.string()) {
                "squeak-card-v2" -> ContactCard(r.string(), PublicIdentity.read(r), r.strings(), r.long(), r.long(), r.bytes())
                // Codes made by beta 1 had no expiry; treat them as valid for a day after they were made.
                "squeak-card-v1" -> {
                    val name = r.string(); val id = PublicIdentity.read(r); val eps = r.strings(); val issued = r.long()
                    ContactCard(name, id, eps, issued, issued + DEFAULT_TTL_MS, r.bytes(), version = 1)
                }
                else -> throw IllegalArgumentException("Unknown invite code version")
            }
            require(card.isValid()) { "This invite code was changed or damaged" }
            return card
        }

        /**
         * Parses an invite code someone pasted: verifies it and refuses expired ones.
         * @throws ExpiredInviteException when it's too old, IllegalArgumentException when it's invalid.
         */
        fun parse(text: String, now: Long = System.currentTimeMillis()): ContactCard {
            val t = text.trim().replace(Regex("\\s+"), "")
            require(t.startsWith(PREFIX)) { "That's not a Squeaker invite code (they start with \"$PREFIX\")" }
            val card = try {
                fromBytes(Crypto.unb64url(t.removePrefix(PREFIX)))
            } catch (e: ExpiredInviteException) {
                throw e
            } catch (e: Exception) {
                throw IllegalArgumentException(e.message?.takeIf { it.startsWith("This invite") } ?: "That invite code is incomplete or damaged. Copy it again.")
            }
            if (card.isExpired(now)) throw ExpiredInviteException(card.displayName, card.expiresAt)
            return card
        }
    }
}

/** An invite code that's past its expiry. The person who sent it should create a new one. */
class ExpiredInviteException(val fromName: String, val expiredAt: Long) :
    IllegalArgumentException("This invite code from $fromName has expired. Ask $fromName for a new one.")
