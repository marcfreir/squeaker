package app.squeaker.core

import app.squeaker.core.crypto.Identity
import app.squeaker.core.db.SqueakDB
import app.squeaker.core.db.Store
import app.squeaker.core.model.DeliveryState
import app.squeaker.core.model.Role
import app.squeaker.core.model.StrikeLevel
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Three real peers on localhost: invite codes, messages, a restart (the beta 1 "offline" bug),
 * Nudges, and a community going through invitations, admin rights, strikes, a ban and a new owner.
 */
class NetworkScenarioTest {

    private class Peer(val name: String, val dir: File, val port: Int) {
        lateinit var svc: MessengerService
        val id get() = svc.myId

        fun start(): Peer {
            val db = SqueakDB.open(dir, "test".toCharArray(), SqueakDB.Options(kdf = SqueakDB.Kdf.Pbkdf2(1000)))
            val store = Store(db)
            val identity = store.identity() ?: Identity.create(name).also { store.saveIdentity(it) }
            svc = MessengerService(store, identity, dir, port).also { it.start() }
            return this
        }

        fun stop() { svc.stop(); svc.store.db.close() }
    }

    private fun freePort() = ServerSocket(0).use { it.localPort }

    private fun waitFor(what: String, timeoutMs: Long = 20_000, cond: () -> Boolean) {
        val t0 = System.currentTimeMillis()
        while (!cond()) {
            if (System.currentTimeMillis() - t0 > timeoutMs) throw AssertionError("Timed out waiting for: $what")
            Thread.sleep(50)
        }
    }

    private fun linked(a: Peer, b: Peer) = a.svc.node.isConnected(b.id) && b.svc.node.isConnected(a.id)

    @Test fun `peers reconnect after a restart and communities follow the rules`() {
        val root = Files.createTempDirectory("squeaker-net").toFile()
        val a = Peer("Eric", File(root, "a"), freePort()).start()
        var b = Peer("Jimmy", File(root, "b"), freePort()).start()
        val c = Peer("Sophie", File(root, "c"), freePort()).start()
        try {
            b.svc.addContact(a.svc.currentInvite().toText())
            a.svc.addContact(b.svc.currentInvite().toText())
            c.svc.addContact(a.svc.currentInvite().toText())
            a.svc.addContact(c.svc.currentInvite().toText())
            waitFor("A and B connected") { linked(a, b) }
            waitFor("A and C connected") { linked(a, c) }

            val hi = a.svc.sendText(b.id, "hi")
            waitFor("delivered") { a.svc.store.message(hi.id)?.state == DeliveryState.DELIVERED }

            // B quits and comes back: A must find B again by itself, deliver what waited, and Nudge.
            b.stop()
            waitFor("A sees B gone") { !a.svc.node.isConnected(b.id) }
            val queued = a.svc.sendText(b.id, "still there?")
            b = Peer("Jimmy", File(root, "b"), b.port).start()
            waitFor("reconnected after restart") { linked(a, b) }
            waitFor("queued message delivered") { b.svc.messages(a.id).any { it.id == queued.id } }
            assertEquals(NudgeResult.SENT, b.svc.sendNudge(a.id))

            // Profile pictures travel to contacts, and both sides know each other's app version.
            val png = File(root, "me.png")
            val img = java.awt.image.BufferedImage(600, 400, java.awt.image.BufferedImage.TYPE_INT_ARGB)
            javax.imageio.ImageIO.write(img, "png", png)
            a.svc.setMyAvatar(png)
            waitFor("B got A's picture") { b.svc.avatars.value[a.id]?.contentEquals(a.svc.avatars.value[a.id]) == true }
            assertTrue("avatar" in b.svc.status.value[a.id]!!.features)
            a.svc.setMyAvatar(null)
            waitFor("B dropped A's picture") { b.svc.avatars.value[a.id] == null }

            // Community: invitation → accept → admin → moderation.
            val com = a.svc.createCommunity("Garage Band", "")
            a.svc.inviteToCommunity(com.id, b.id)
            waitFor("B invited") { b.svc.invitations().any { it.id == com.id } }
            b.svc.acceptInvitation(com.id)
            waitFor("B joined") { a.svc.store.community(com.id)?.active(b.id) != null }
            a.svc.setAdmin(com.id, b.id, true)
            waitFor("B is admin") { b.svc.store.community(com.id)?.member(b.id)?.role == Role.ADMIN }
            a.svc.inviteToCommunity(com.id, c.id)
            waitFor("C invited") { c.svc.invitations().any { it.id == com.id } }
            c.svc.acceptInvitation(com.id)
            waitFor("B sees C") { b.svc.store.community(com.id)?.active(c.id) != null }

            val post = a.svc.postToCommunity(com.id, "general", "rehearsal at 7")!!
            waitFor("B reads post") { b.svc.store.hasMessage(post.id) }
            waitFor("C reads post") { c.svc.store.hasMessage(post.id) }

            assertFailsWith<IllegalStateException> { b.svc.removeFromCommunity(com.id, a.id) } // admin vs owner
            b.svc.strike(com.id, c.id, StrikeLevel.MINOR, "spam")
            assertTrue(b.svc.strike(com.id, c.id, StrikeLevel.MAJOR, "again").banned)
            waitFor("C is out") { c.svc.store.community(com.id) == null }
            waitFor("A sees the ban") { a.svc.store.community(com.id)?.isBanned(c.id) == true }

            a.svc.transferOwnership(com.id, b.id)
            waitFor("B owns it") { b.svc.store.community(com.id)?.member(b.id)?.role == Role.OWNER }

            // Deleting a contact who still has us: they show up as a request, which we can accept again.
            c.svc.removeContact(a.id, deleteHistory = true)
            assertTrue(c.svc.contacts.value.none { it.id == a.id })
            a.svc.sendText(c.id, "hello?")
            waitFor("A reconnects and C sees a request", 30_000) { c.svc.contactRequests.value.any { it.id == a.id } }
            c.svc.acceptRequest(a.id)
            waitFor("C has A again") { c.svc.contacts.value.any { it.id == a.id } }
            waitFor("the waiting message arrives") { c.svc.messages(a.id).any { it.body == "hello?" } }
            assertTrue(c.svc.connectionReport().contains("Eric"))
        } finally {
            runCatching { a.stop() }; runCatching { b.stop() }; runCatching { c.stop() }
            root.deleteRecursively()
        }
    }

    @Test fun `only one side needs to add the other`() {
        val root = Files.createTempDirectory("squeaker-oneway").toFile()
        val a = Peer("Eric", File(root, "a"), freePort()).start()
        val b = Peer("Jimmy", File(root, "b"), freePort()).start()
        try {
            val jimmy = a.svc.addContact(b.svc.currentInvite().toText())
            waitFor("Jimmy gets a request") { b.svc.contactRequests.value.any { it.id == a.id } }
            waitFor("Eric sees he's waiting") { a.svc.status.value[jimmy.id]?.awaitingAcceptance == true }
            a.svc.sendText(jimmy.id, "hi, it's Eric")
            b.svc.acceptRequest(a.id)
            waitFor("message arrives after accepting") { b.svc.messages(a.id).any { it.body == "hi, it's Eric" } }
            waitFor("no longer waiting") { a.svc.status.value[jimmy.id]?.awaitingAcceptance == false && linked(a, b) }
            val console = app.squeaker.core.console.Console(a.svc)
            assertTrue(console.run("peers").any { "CONNECTED" in it })
            assertTrue(console.run("bogus").single().startsWith("Unknown command"))
        } finally {
            runCatching { a.stop() }; runCatching { b.stop() }
            root.deleteRecursively()
        }
    }
}
