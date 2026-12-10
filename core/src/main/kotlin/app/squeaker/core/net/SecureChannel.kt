package app.squeaker.core.net

import app.squeaker.core.codec.BinReader
import app.squeaker.core.codec.encodeBytes
import app.squeaker.core.crypto.Crypto
import app.squeaker.core.crypto.Identity
import app.squeaker.core.crypto.PublicIdentity
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.Socket
import java.security.GeneralSecurityException

class HandshakeException(message: String) : IOException(message)

/**
 * An end-to-end encrypted, mutually authenticated link between two peers, straight
 * over TCP with no server in between.
 *
 * Handshake (SIGMA-style, like TLS 1.3 with both sides holding certificates they made themselves):
 * ```
 *  I -> R : "SQK1", ephemeral_I, nonce_I
 *  R -> I : ephemeral_R, nonce_R, identity_R, Sign_R(transcript)
 *  I -> R : identity_I, Sign_I(transcript)
 *  keys    = HKDF( X25519(ephemeral_I, ephemeral_R), salt = hash(transcript) )
 * ```
 * - Fresh ephemeral keys for every connection give **forward secrecy**: stealing someone's
 *   long-term keys later does not decrypt recorded traffic.
 * - The signatures over the whole transcript **authenticate** both people and block
 *   man-in-the-middle attacks. The initiator also checks the responder is who it meant to call.
 * - After the handshake every frame is AES-256-GCM with a per-direction counter nonce, so
 *   frames cannot be replayed, reordered or dropped unnoticed.
 */
class SecureChannel private constructor(
    private val socket: Socket,
    private val input: DataInputStream,
    private val output: DataOutputStream,
    private val sendKey: ByteArray,
    private val recvKey: ByteArray,
    val peer: PublicIdentity,
) : Closeable {

    private var sendCounter = 0L
    private var recvCounter = 0L
    private val sendLock = Any()

    val remoteAddress: String get() = socket.inetAddress.hostAddress

    fun send(plaintext: ByteArray) = synchronized(sendLock) {
        val ct = Crypto.sealWithNonce(sendKey, Crypto.counterNonce(sendCounter++), plaintext, AAD)
        output.writeInt(ct.size)
        output.write(ct)
        output.flush()
    }

    /** Blocks until the next frame arrives. Throws on tampering or when the connection closes. */
    fun receive(): ByteArray {
        val len = input.readInt()
        if (len <= 0 || len > MAX_FRAME) throw IOException("Bad frame length $len")
        val ct = ByteArray(len)
        input.readFully(ct)
        return try {
            Crypto.openWithNonce(recvKey, Crypto.counterNonce(recvCounter++), ct, AAD)
        } catch (e: GeneralSecurityException) {
            throw IOException("Frame authentication failed", e)
        }
    }

    override fun close() {
        runCatching { socket.close() }
        sendKey.fill(0)
        recvKey.fill(0)
    }

    companion object {
        const val MAX_FRAME = 4 * 1024 * 1024
        private val MAGIC = "SQK1".toByteArray()
        private val AAD = "squeak-frame-v1".toByteArray()
        private const val HANDSHAKE_TIMEOUT_MS = 10_000
        const val READ_TIMEOUT_MS = 75_000

        private fun DataOutputStream.writeBlob(b: ByteArray) { writeInt(b.size); write(b); flush() }

        private fun DataInputStream.readBlob(max: Int = 64 * 1024): ByteArray {
            val n = readInt()
            if (n < 0 || n > max) throw HandshakeException("Bad handshake length")
            return ByteArray(n).also { readFully(it) }
        }

        /** Connects to someone we already know. Fails if the other side is not [expected]. */
        fun initiate(socket: Socket, me: Identity, expected: PublicIdentity?): SecureChannel =
            closingOnFailure(socket) { doInitiate(socket, me, expected) }

        /** Accepts an incoming connection. The caller decides whether it trusts [SecureChannel.peer]. */
        fun accept(socket: Socket, me: Identity): SecureChannel =
            closingOnFailure(socket) { doAccept(socket, me) }

        private inline fun closingOnFailure(socket: Socket, block: () -> SecureChannel): SecureChannel = try {
            block()
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw e
        }

        private fun doInitiate(socket: Socket, me: Identity, expected: PublicIdentity?): SecureChannel {
            socket.soTimeout = HANDSHAKE_TIMEOUT_MS
            val input = DataInputStream(socket.getInputStream().buffered())
            val output = DataOutputStream(socket.getOutputStream().buffered())

            val eph = Crypto.generateDhKeyPair()
            val nonceI = Crypto.randomBytes(32)
            val msg1 = encodeBytes { raw(MAGIC); bytes(eph.public.encoded); bytes(nonceI) }
            output.writeBlob(msg1)

            val msg2 = input.readBlob()
            val r2 = BinReader(msg2)
            val ephR = r2.bytes(); val nonceR = r2.bytes()
            val responder = PublicIdentity.read(r2)
            val sigR = r2.bytes()
            val th1 = Crypto.sha256("squeak-hs-v1".toByteArray(), msg1, ephR, nonceR, responder.dhPublic, responder.signPublic)
            if (!responder.verify(th1, sigR)) throw HandshakeException("Responder signature invalid")
            if (expected != null && responder != expected) throw HandshakeException("Peer is not who we expected (possible MITM)")

            val myId = encodeBytes { me.public.write(this) }
            val th2 = Crypto.sha256(th1, sigR, myId)
            output.writeBlob(encodeBytes { raw(myId); bytes(me.sign(th2)) })

            val shared = Crypto.dh(eph.private, Crypto.dhPublic(ephR))
            val okm = Crypto.hkdf(shared, th2, "squeak-channel-v1", 64)
            shared.fill(0)
            socket.soTimeout = READ_TIMEOUT_MS // peers ping every 15 s; silence this long means the link is dead
            return SecureChannel(socket, input, output, okm.copyOfRange(0, 32), okm.copyOfRange(32, 64), responder)
        }

        private fun doAccept(socket: Socket, me: Identity): SecureChannel {
            socket.soTimeout = HANDSHAKE_TIMEOUT_MS
            val input = DataInputStream(socket.getInputStream().buffered())
            val output = DataOutputStream(socket.getOutputStream().buffered())

            val msg1 = input.readBlob()
            val r1 = BinReader(msg1)
            if (!r1.raw(MAGIC.size).contentEquals(MAGIC)) throw HandshakeException("Not a Squeaker peer")
            val ephI = r1.bytes()
            r1.bytes() // nonce_I, covered by the transcript hash through msg1

            val eph = Crypto.generateDhKeyPair()
            val nonceR = Crypto.randomBytes(32)
            val th1 = Crypto.sha256("squeak-hs-v1".toByteArray(), msg1, eph.public.encoded, nonceR, me.public.dhPublic, me.public.signPublic)
            val sigR = me.sign(th1)
            output.writeBlob(encodeBytes { bytes(eph.public.encoded); bytes(nonceR); me.public.write(this); bytes(sigR) })

            val msg3 = input.readBlob()
            val r3 = BinReader(msg3)
            val initiator = PublicIdentity.read(r3)
            val sigI = r3.bytes()
            val myIdBytes = encodeBytes { initiator.write(this) }
            val th2 = Crypto.sha256(th1, sigR, myIdBytes)
            if (!initiator.verify(th2, sigI)) throw HandshakeException("Initiator signature invalid")

            val shared = Crypto.dh(eph.private, Crypto.dhPublic(ephI))
            val okm = Crypto.hkdf(shared, th2, "squeak-channel-v1", 64)
            shared.fill(0)
            socket.soTimeout = READ_TIMEOUT_MS // peers ping every 15 s; silence this long means the link is dead
            // Keys are swapped relative to the initiator.
            return SecureChannel(socket, input, output, okm.copyOfRange(32, 64), okm.copyOfRange(0, 32), initiator)
        }
    }
}
