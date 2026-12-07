package app.squeaker.protocol

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProtocolTest {

    @Test fun codecRoundTrip() {
        val bytes = squeakBytes { u8(7); u16(65535); u32(4_000_000_000); i64(-42); string("olá 🦇"); strings(listOf("a", "b")) }
        val r = SqueakReader(bytes)
        assertEquals(7, r.u8()); assertEquals(65535, r.u16()); assertEquals(4_000_000_000, r.u32()); assertEquals(-42, r.i64())
        assertEquals("olá 🦇", r.string()); assertEquals(listOf("a", "b"), r.strings()); r.end()
    }

    @Test fun base32RoundTrip() {
        for (n in 0..40) {
            val data = ByteArray(n) { (it * 37 + n).toByte() }
            assertContentEquals(data, Base32.decode(Base32.encode(data)))
        }
    }

    @Test fun eventsAreSignedAndTamperProof() = runTest {
        Sodium.init()
        val ana = SqueakKeys.generate()
        val post = Squeaks.post(ana, "Hello Squeaker! #firstsqueak")
        assertEquals(listOf("firstsqueak"), post.tagValues(Tags.TOPIC))

        val decoded = Event.decode(post.encode())
        assertEquals(post.id, decoded.id)
        assertEquals(ana.id, decoded.author)
        assertEquals("Hello Squeaker! #firstsqueak", decoded.text)

        // Flip any single byte: decoding must fail (bad signature, bad format or wrong id).
        val wire = post.encode()
        for (i in wire.indices step 7) {
            val tampered = wire.copyOf().also { it[i] = (it[i].toInt() xor 0x01).toByte() }
            assertFailsWith<IllegalArgumentException> { Event.decode(tampered) }
        }
    }

    @Test fun idsRoundTripAsText() = runTest {
        Sodium.init()
        val keys = SqueakKeys.generate()
        assertEquals(keys.id, SqueakId.parse(keys.id.text))
        assertTrue(keys.id.text.startsWith("sq1"))
        val again = SqueakKeys.fromSeed(keys.exportSeed())
        assertEquals(keys.id, again.id)
    }

    @Test fun futureEventsAreRejected() = runTest {
        Sodium.init()
        val keys = SqueakKeys.generate()
        val e = Event.create(keys, Kinds.POST, "from the future".encodeToByteArray(), createdAt = Clock.nowMillis() + 3_600_000)
        assertFailsWith<InvalidEventException> { Event.decode(e.encode()) }
    }

    @Test fun sealedMessagesOnlyOpenForTheRecipient() = runTest {
        Sodium.init()
        val ana = SqueakKeys.generate()
        val bruno = SqueakKeys.generate()
        val eve = SqueakKeys.generate()

        val dm = Sealed.directMessage(ana, bruno.id, "Saturday at the beach? 🏖️")
        val envelope = Event.decode(Sealed.seal(dm, bruno.id).encode())

        assertEquals(Kinds.SEALED, envelope.kind)
        assertFalse(envelope.author == ana.id, "the hub must not learn the sender")
        assertEquals(listOf(bruno.id), envelope.referencedPeople())

        val opened = assertNotNull(Sealed.open(envelope, bruno))
        assertEquals(ana.id, opened.author)
        assertEquals("Saturday at the beach? 🏖️", opened.text)
        assertNull(Sealed.open(envelope, eve))
    }

    @Test fun timelineCountsLikesRepliesAndDeletes() = runTest {
        Sodium.init()
        val ana = SqueakKeys.generate()
        val bruno = SqueakKeys.generate()
        val camila = SqueakKeys.generate()
        val tl = Timeline(me = ana.id)

        tl.add(Squeaks.profile(bruno, Profile("Bruno Costa", "Photographer")))
        tl.add(Squeaks.follows(ana, listOf(bruno.id)))
        val post = Squeaks.post(bruno, "Sunset at Ilhabela")
        tl.add(post)
        tl.add(Squeaks.like(ana, post))
        tl.add(Squeaks.like(camila, post))
        tl.add(Squeaks.like(camila, post)) // second like by the same person doesn't count twice
        val reply = Squeaks.reply(camila, post, "Gorgeous!")
        tl.add(reply)
        tl.add(Squeaks.repost(ana, post))

        val feed = tl.feed()
        assertEquals(2, feed.size) // Bruno's post + Ana's repost of it
        val v = tl.view(post)
        assertEquals(2, v.likes); assertEquals(1, v.replies); assertEquals(1, v.reposts)
        assertTrue(v.likedByMe); assertTrue(v.repostedByMe)
        assertEquals("Bruno Costa", v.authorProfile?.name)
        assertEquals(setOf(ana.id), tl.followers(bruno.id))
        assertEquals(listOf(post.id, reply.id), tl.thread(post.id).map { it.event.id })

        // Only the author can delete; a forged delete is ignored.
        tl.add(Squeaks.delete(camila, post.id))
        assertEquals(2, tl.thread(post.id).size) // still there, with its reply
        tl.add(Squeaks.delete(bruno, post.id))
        assertTrue(tl.thread(post.id).isEmpty())
    }

    @Test fun earlyForgedDeleteDoesNotHideAPost() = runTest {
        Sodium.init()
        val bruno = SqueakKeys.generate()
        val mallory = SqueakKeys.generate()
        val tl = Timeline()
        val post = Squeaks.post(bruno, "hello")
        tl.add(Squeaks.delete(mallory, post.id)) // arrives first
        assertTrue(tl.add(post))
        tl.add(Squeaks.delete(SqueakKeys.generate(), post.id))
        assertEquals(1, tl.profilePosts(bruno.id).size)
    }

    @Test fun hubMessagesRoundTrip() = runTest {
        Sodium.init()
        val keys = SqueakKeys.generate()
        val post = Squeaks.post(keys, "via hub")
        val filter = Filter(authors = setOf(keys.id), kinds = setOf(Kinds.POST), tags = mapOf(Tags.TOPIC to setOf("kotlin")), since = 5, limit = 20)
        val sub = HubMessage.decode(HubMessage.Subscribe("home", listOf(filter)).encode()) as HubMessage.Subscribe
        assertEquals(filter, sub.filters.single())
        val pub = HubMessage.decode(HubMessage.Publish(post).encode()) as HubMessage.Publish
        assertEquals(post.id, pub.event.id)
        assertFalse(filter.matches(post)) // no #kotlin tag
        assertTrue(filter.copy(tags = emptyMap()).matches(post))
    }

    @Test fun hubAuthIsBoundToHubAndNonce() = runTest {
        Sodium.init()
        val keys = SqueakKeys.generate()
        val nonce = Sodium.random(32)
        val auth = Event.decode(HubAuth.respond(keys, "wss://hub.example", nonce).encode())
        assertEquals(keys.id, HubAuth.verify(auth, "wss://hub.example", nonce))
        assertNull(HubAuth.verify(auth, "wss://other.example", nonce))
        assertNull(HubAuth.verify(auth, "wss://hub.example", Sodium.random(32)))
    }
}
