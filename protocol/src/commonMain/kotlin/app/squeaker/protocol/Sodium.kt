package app.squeaker.protocol

import com.ionspin.kotlin.crypto.LibsodiumInitializer
import com.ionspin.kotlin.crypto.box.Box
import com.ionspin.kotlin.crypto.generichash.GenericHash
import com.ionspin.kotlin.crypto.pwhash.PasswordHash
import com.ionspin.kotlin.crypto.pwhash.crypto_pwhash_argon2id_ALG_ARGON2ID13
import com.ionspin.kotlin.crypto.signature.Signature
import com.ionspin.kotlin.crypto.util.LibsodiumRandom

/**
 * The only place Squeaker touches libsodium. Everything else goes through these helpers,
 * so the protocol's cryptography can be reviewed in one short file.
 *
 *  - Ed25519            signatures (identities, events)
 *  - BLAKE2b-256        hashing (event ids)
 *  - X25519 sealed box  encryption to a recipient (direct messages through hubs)
 *  - Argon2id           passphrase -> key (the local database)
 *
 * Call [Sodium.init] once at startup (it is cheap to call again).
 */
object Sodium {
    const val PUBLIC_KEY_BYTES = 32
    const val SEED_BYTES = 32
    const val SIGNATURE_BYTES = 64
    const val HASH_BYTES = 32

    val isReady: Boolean get() = LibsodiumInitializer.isInitialized()

    suspend fun init() {
        if (!LibsodiumInitializer.isInitialized()) LibsodiumInitializer.initialize()
    }

    private fun check() = check(isReady) { "Call Sodium.init() before using the Squeak protocol" }

    fun random(n: Int): ByteArray { check(); return LibsodiumRandom.buf(n).asByteArray() }

    /** BLAKE2b with a 32-byte output. [domain] separates hashes used for different purposes. */
    fun hash(domain: String, data: ByteArray): ByteArray {
        check()
        val input = domain.encodeToByteArray() + byteArrayOf(0) + data
        return GenericHash.genericHash(input.asUByteArray(), HASH_BYTES).asByteArray()
    }

    /** Ed25519 key pair from a 32-byte seed: returns (publicKey 32, secretKey 64). */
    fun signKeyPair(seed: ByteArray): Pair<ByteArray, ByteArray> {
        check()
        require(seed.size == SEED_BYTES) { "Seed must be 32 bytes" }
        val kp = Signature.seedKeypair(seed.asUByteArray())
        return kp.publicKey.asByteArray() to kp.secretKey.asByteArray()
    }

    fun sign(secretKey: ByteArray, message: ByteArray): ByteArray {
        check()
        return Signature.detached(message.asUByteArray(), secretKey.asUByteArray()).asByteArray()
    }

    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        check()
        if (publicKey.size != PUBLIC_KEY_BYTES || signature.size != SIGNATURE_BYTES) return false
        return try {
            Signature.verifyDetached(signature.asUByteArray(), message.asUByteArray(), publicKey.asUByteArray())
            true
        } catch (e: Exception) {
            false
        }
    }

    /** The X25519 (encryption) key that belongs to an Ed25519 identity key. */
    fun encryptionPublicKey(ed25519PublicKey: ByteArray): ByteArray {
        check()
        return Signature.ed25519PkToCurve25519(ed25519PublicKey.asUByteArray()).asByteArray()
    }

    fun encryptionSecretKey(ed25519SecretKey: ByteArray): ByteArray {
        check()
        return Signature.ed25519SkToCurve25519(ed25519SecretKey.asUByteArray()).asByteArray()
    }

    /**
     * Argon2id key derivation from a passphrase (libsodium `crypto_pwhash`).
     * The bindings take the password as a String, which can't be wiped from memory afterwards;
     * the CharArray the caller passed in still can be, and should be.
     */
    fun argon2id(passphrase: CharArray, salt: ByteArray, opsLimit: Long, memLimitBytes: Int, length: Int = 32): ByteArray {
        check()
        require(salt.size == 16) { "Argon2id salt must be 16 bytes" }
        return PasswordHash.pwhash(
            length, passphrase.concatToString(), salt.asUByteArray(), opsLimit.toULong(), memLimitBytes,
            crypto_pwhash_argon2id_ALG_ARGON2ID13,
        ).asByteArray()
    }

    /** Anonymous encryption to a recipient: only they can open it, and it does not reveal the sender. */
    fun seal(recipientEd25519PublicKey: ByteArray, plaintext: ByteArray): ByteArray {
        check()
        val pk = encryptionPublicKey(recipientEd25519PublicKey)
        return Box.seal(plaintext.asUByteArray(), pk.asUByteArray()).asByteArray()
    }

    /** Returns null when the box is not for us or was tampered with. */
    fun unseal(myEd25519PublicKey: ByteArray, myEd25519SecretKey: ByteArray, sealed: ByteArray): ByteArray? {
        check()
        return try {
            val pk = encryptionPublicKey(myEd25519PublicKey)
            val sk = encryptionSecretKey(myEd25519SecretKey)
            Box.sealOpen(sealed.asUByteArray(), pk.asUByteArray(), sk.asUByteArray()).asByteArray()
        } catch (e: Exception) {
            null
        }
    }
}
