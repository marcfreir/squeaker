package app.squeaker.core.crypto

import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * All cryptography comes from the JDK (17+), so there is no third-party crypto code.
 *
 *  - X25519        key agreement (identity + ephemeral keys)
 *  - Ed25519       signatures (identity, contact cards, community posts)
 *  - HKDF-SHA256   key derivation (RFC 5869)
 *  - AES-256-GCM   authenticated encryption (messages, frames, database records)
 *  - PBKDF2-SHA256 passphrase -> database master key
 */
object Crypto {
    const val NONCE_BYTES = 12
    const val TAG_BITS = 128
    const val KEY_BYTES = 32

    private val rng = SecureRandom()

    fun randomBytes(n: Int): ByteArray = ByteArray(n).also { rng.nextBytes(it) }

    // ---- keys -----------------------------------------------------------------

    fun generateDhKeyPair(): KeyPair = KeyPairGenerator.getInstance("X25519").generateKeyPair()
    fun generateSigningKeyPair(): KeyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()

    fun dhPublic(encoded: ByteArray): PublicKey =
        KeyFactory.getInstance("X25519").generatePublic(X509EncodedKeySpec(encoded))

    fun dhPrivate(encoded: ByteArray): PrivateKey =
        KeyFactory.getInstance("X25519").generatePrivate(PKCS8EncodedKeySpec(encoded))

    fun signPublic(encoded: ByteArray): PublicKey =
        KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(encoded))

    fun signPrivate(encoded: ByteArray): PrivateKey =
        KeyFactory.getInstance("Ed25519").generatePrivate(PKCS8EncodedKeySpec(encoded))

    fun dh(privateKey: PrivateKey, publicKey: PublicKey): ByteArray {
        val ka = KeyAgreement.getInstance("X25519")
        ka.init(privateKey)
        ka.doPhase(publicKey, true)
        val secret = ka.generateSecret()
        if (secret.all { it == 0.toByte() }) throw GeneralSecurityException("Low-order X25519 point")
        return secret
    }

    fun sign(privateKey: PrivateKey, data: ByteArray): ByteArray {
        val s = Signature.getInstance("Ed25519")
        s.initSign(privateKey)
        s.update(data)
        return s.sign()
    }

    fun verify(publicKey: PublicKey, data: ByteArray, signature: ByteArray): Boolean = try {
        val s = Signature.getInstance("Ed25519")
        s.initVerify(publicKey)
        s.update(data)
        s.verify(signature)
    } catch (e: GeneralSecurityException) {
        false
    }

    // ---- hashing / KDF --------------------------------------------------------

    fun sha256(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        parts.forEach { md.update(it) }
        return md.digest()
    }

    fun sha512(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-512")
        parts.forEach { md.update(it) }
        return md.digest()
    }

    fun hmac(key: ByteArray, vararg data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        data.forEach { mac.update(it) }
        return mac.doFinal()
    }

    /** RFC 5869 HKDF with SHA-256. */
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: String, length: Int = KEY_BYTES): ByteArray {
        require(length in 1..255 * 32)
        val prk = hmac(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
        val out = ByteArray(length)
        var previous = ByteArray(0)
        var produced = 0
        var counter = 1
        val infoBytes = info.toByteArray(Charsets.UTF_8)
        while (produced < length) {
            previous = hmac(prk, previous, infoBytes, byteArrayOf(counter.toByte()))
            val take = minOf(previous.size, length - produced)
            System.arraycopy(previous, 0, out, produced, take)
            produced += take
            counter++
        }
        return out
    }

    fun pbkdf2(passphrase: CharArray, salt: ByteArray, iterations: Int, length: Int = KEY_BYTES): ByteArray {
        val spec = PBEKeySpec(passphrase, salt, iterations, length * 8)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    // ---- AEAD -----------------------------------------------------------------

    /** AES-256-GCM with a random nonce. Output: nonce || ciphertext || tag. */
    fun seal(key: ByteArray, plaintext: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
        val nonce = randomBytes(NONCE_BYTES)
        val ct = sealWithNonce(key, nonce, plaintext, aad)
        return nonce + ct
    }

    /** Throws [javax.crypto.AEADBadTagException] when the data was tampered with or the key is wrong. */
    fun open(key: ByteArray, sealed: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
        if (sealed.size < NONCE_BYTES + TAG_BITS / 8) throw GeneralSecurityException("Ciphertext too short")
        val nonce = sealed.copyOfRange(0, NONCE_BYTES)
        return openWithNonce(key, nonce, sealed.copyOfRange(NONCE_BYTES, sealed.size), aad)
    }

    fun sealWithNonce(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        if (aad.isNotEmpty()) c.updateAAD(aad)
        return c.doFinal(plaintext)
    }

    fun openWithNonce(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        if (aad.isNotEmpty()) c.updateAAD(aad)
        return c.doFinal(ciphertext)
    }

    fun counterNonce(counter: Long): ByteArray {
        val n = ByteArray(NONCE_BYTES)
        for (i in 0 until 8) n[NONCE_BYTES - 1 - i] = (counter ushr (8 * i)).toByte()
        return n
    }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    // ---- encodings ------------------------------------------------------------

    fun b64url(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    fun unb64url(s: String): ByteArray = Base64.getUrlDecoder().decode(s.trim())
    fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }

    private const val B32 = "abcdefghijklmnopqrstuvwxyz234567"

    /** RFC 4648 base32, lowercase, unpadded. Used for short human-friendly ids. */
    fun base32(data: ByteArray): String {
        val sb = StringBuilder()
        var buffer = 0
        var bits = 0
        for (b in data) {
            buffer = (buffer shl 8) or (b.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                sb.append(B32[(buffer ushr (bits - 5)) and 31])
                bits -= 5
            }
        }
        if (bits > 0) sb.append(B32[(buffer shl (5 - bits)) and 31])
        return sb.toString()
    }

    /** Fresh random id for messages, posts, transfers. */
    fun newId(): String = base32(randomBytes(12))
}
