package app.squeaker.core

import app.squeaker.core.crypto.ContactCard
import app.squeaker.core.crypto.GroupEnvelope
import app.squeaker.core.crypto.Identity
import app.squeaker.core.crypto.ReceiverChain
import app.squeaker.core.crypto.SafetyNumber
import app.squeaker.core.crypto.SenderChain
import app.squeaker.core.net.HandshakeException
import app.squeaker.core.net.SecureChannel
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CryptoTest {
    private val ana = Identity.create("Ana")
    private val bruno = Identity.create("Bruno")

    @Test fun `secure channel handshake and frames`() {
        ServerSocket(0).use { server ->
            var serverSide: SecureChannel? = null
            val t = thread { serverSide = SecureChannel.accept(server.accept(), bruno) }
            val client = SecureChannel.initiate(Socket("127.0.0.1", server.localPort), ana, bruno.public)
            t.join()
            val s = serverSide!!
            assertEquals(ana.public, s.peer)
            assertEquals(bruno.public, client.peer)
            client.send("oi Bruno!".toByteArray())
            assertEquals("oi Bruno!", s.receive().decodeToString())
            s.send("oi Ana!".toByteArray())
            assertEquals("oi Ana!", client.receive().decodeToString())
            client.close(); s.close()
        }
    }

    @Test fun `initiator rejects an impostor`() {
        val mallory = Identity.create("Mallory")
        ServerSocket(0).use { server ->
            val t = thread { runCatching { SecureChannel.accept(server.accept(), mallory) } }
            assertFailsWith<HandshakeException> {
                SecureChannel.initiate(Socket("127.0.0.1", server.localPort), ana, bruno.public)
            }
            t.join()
        }
    }

    @Test fun `contact card round trip and tamper detection`() {
        val card = ContactCard.create(ana, listOf("192.168.0.10:47800"))
        val parsed = ContactCard.parse(card.toText())
        assertEquals(ana.public, parsed.identity)
        val bytes = card.toBytes().also { it[20] = (it[20] + 1).toByte() }
        assertFailsWith<Exception> { ContactCard.fromBytes(bytes) }
    }

    @Test fun `invite codes expire`() {
        val day = 24 * 3600_000L
        val issued = System.currentTimeMillis() - 2 * day
        val old = ContactCard.create(ana, listOf("192.168.0.10:47800"), now = issued)
        assertTrue(old.isExpired())
        val e = assertFailsWith<app.squeaker.core.crypto.ExpiredInviteException> { ContactCard.parse(old.toText()) }
        assertTrue("Ana" in e.message!!)
        val fresh = ContactCard.create(ana, listOf("192.168.0.10:47800"))
        assertEquals(fresh.expiresAt - fresh.issuedAt, ContactCard.DEFAULT_TTL_MS)
        // Line breaks and spaces from chat apps don't matter.
        val wrapped = fresh.toText().chunked(40).joinToString("\n  ")
        assertEquals(ana.public, ContactCard.parse(wrapped).identity)
        // The expiry is signed: changing it breaks the signature.
        val stretched = ContactCard(fresh.displayName, fresh.identity, fresh.endpoints, fresh.issuedAt, fresh.expiresAt + day, fresh.signature)
        assertFailsWith<Exception> { ContactCard.fromBytes(stretched.toBytes()) }
    }

    @Test fun `safety numbers match on both sides`() {
        val a = SafetyNumber.of(ana.public, bruno.public)
        val b = SafetyNumber.of(bruno.public, ana.public)
        assertEquals(a, b)
        assertEquals(60 + 11, a.length)
    }

    @Test fun `messenger key and Squeak protocol key are the same identity`() = kotlinx.coroutines.runBlocking {
        app.squeaker.protocol.Sodium.init()
        val keys = app.squeaker.protocol.SqueakKeys.fromSeed(ana.squeakSeed())
        // JDK X.509 Ed25519 public key = 12-byte header + the 32 raw bytes libsodium uses.
        val jdkRaw = ana.public.signPublic.copyOfRange(12, 44)
        assertContentEquals(jdkRaw, keys.id.publicKey)
    }

    @Test fun `sender keys decrypt out of order and are forward secret`() {
        var chain = SenderChain.fresh(0)
        val receiver = ReceiverChain(SenderChain.decode(chain.encode()))
        val envelopes = (1..5).map { i ->
            val (env, next) = GroupEnvelope.create(ana, "com1", chain, "post $i".toByteArray())
            chain = next
            env
        }
        // Gossip delivers posts out of order.
        for (i in listOf(3, 0, 4, 1, 2)) {
            val plain = GroupEnvelope.open(envelopes[i], ana.public, receiver)
            assertContentEquals("post ${i + 1}".toByteArray(), plain)
        }
        // A replayed post cannot be opened twice.
        assertFailsWith<Exception> { GroupEnvelope.open(envelopes[0], ana.public, receiver) }
        // A forged author is rejected.
        assertFailsWith<Exception> { GroupEnvelope.open(envelopes[0], bruno.public, receiver) }
        assertTrue(true)
    }
}
