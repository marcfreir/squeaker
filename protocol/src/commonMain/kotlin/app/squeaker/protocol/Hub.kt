package app.squeaker.protocol

/**
 * A query against a hub (or a local store). All set fields must match; list fields match any value.
 * Example: "latest 50 posts from people I follow" = Filter(authors = following, kinds = setOf(POST), limit = 50).
 */
data class Filter(
    val ids: Set<EventId> = emptySet(),
    val authors: Set<SqueakId> = emptySet(),
    val kinds: Set<Int> = emptySet(),
    /** Tag name -> accepted first values, e.g. "t" -> {"kotlin"} or "p" -> {my id}. */
    val tags: Map<String, Set<String>> = emptyMap(),
    val since: Long? = null,
    val until: Long? = null,
    val limit: Int = 100,
) {
    fun matches(e: Event): Boolean {
        if (ids.isNotEmpty() && e.id !in ids) return false
        if (authors.isNotEmpty() && e.author !in authors) return false
        if (kinds.isNotEmpty() && e.kind !in kinds) return false
        if (since != null && e.createdAt < since) return false
        if (until != null && e.createdAt > until) return false
        for ((name, wanted) in tags) {
            if (e.tags.none { it.name == name && it.values.firstOrNull() in wanted }) return false
        }
        return true
    }

    fun write(w: SqueakWriter) {
        w.list(ids.toList()) { raw(it.bytes) }
        w.list(authors.toList()) { it.write(this) }
        w.list(kinds.toList()) { u16(it) }
        w.list(tags.entries.toList()) { string(it.key); strings(it.value.toList()) }
        w.i64(since ?: -1); w.i64(until ?: -1); w.u32(limit.coerceIn(0, MAX_LIMIT).toLong())
    }

    companion object {
        const val MAX_LIMIT = 500

        fun read(r: SqueakReader): Filter {
            val ids = r.list(MAX_LIMIT) { EventId(raw(Sodium.HASH_BYTES)) }.toSet()
            val authors = r.list(5000) { SqueakId.read(this) }.toSet()
            val kinds = r.list(64) { u16() }.toSet()
            val tags = r.list(16) { string(64) to strings(5000).toSet() }.toMap()
            val since = r.i64().takeIf { it >= 0 }
            val until = r.i64().takeIf { it >= 0 }
            val limit = r.u32().toInt().coerceIn(0, MAX_LIMIT)
            return Filter(ids, authors, kinds, tags, since, until, limit)
        }
    }
}

/**
 * Messages between an app and a hub, sent as binary WebSocket frames on `wss://<hub>/squeak/v1`.
 * One frame = one message = a type byte followed by its fields.
 */
sealed class HubMessage {
    // ---- app -> hub ----
    /** Store and forward this event. The hub answers with [Ok]. */
    class Publish(val event: Event) : HubMessage()
    /** Send matching stored events, then keep sending new ones until [Close]. */
    data class Subscribe(val subscriptionId: String, val filters: List<Filter>) : HubMessage()
    data class Close(val subscriptionId: String) : HubMessage()
    /** Proves which identity is connected (needed to read your own sealed mailbox). */
    class Auth(val event: Event) : HubMessage()

    // ---- hub -> app ----
    class Ok(val eventId: EventId, val accepted: Boolean, val message: String) : HubMessage()
    class EventMessage(val subscriptionId: String, val event: Event) : HubMessage()
    /** All stored events for this subscription were sent; what follows is live. */
    data class EndOfStored(val subscriptionId: String) : HubMessage()
    data class Challenge(val nonce: ByteArray) : HubMessage()
    data class Notice(val text: String) : HubMessage()

    fun encode(): ByteArray = squeakBytes {
        when (val m = this@HubMessage) {
            is Publish -> { u8(1); bytes(m.event.encode()) }
            is Subscribe -> { u8(2); string(m.subscriptionId); list(m.filters) { it.write(this) } }
            is Close -> { u8(3); string(m.subscriptionId) }
            is Auth -> { u8(4); bytes(m.event.encode()) }
            is Ok -> { u8(10); raw(m.eventId.bytes); bool(m.accepted); string(m.message) }
            is EventMessage -> { u8(11); string(m.subscriptionId); bytes(m.event.encode()) }
            is EndOfStored -> { u8(12); string(m.subscriptionId) }
            is Challenge -> { u8(13); bytes(m.nonce) }
            is Notice -> { u8(14); string(m.text) }
        }
    }

    companion object {
        fun decode(bytes: ByteArray): HubMessage {
            val r = SqueakReader(bytes)
            val m = when (val type = r.u8()) {
                1 -> Publish(Event.decode(r.bytes(Limits.MAX_EVENT_BYTES)))
                2 -> Subscribe(r.string(64), r.list(10) { Filter.read(this) })
                3 -> Close(r.string(64))
                4 -> Auth(Event.decode(r.bytes(Limits.MAX_EVENT_BYTES)))
                10 -> Ok(EventId(r.raw(Sodium.HASH_BYTES)), r.bool(), r.string(1024))
                11 -> EventMessage(r.string(64), Event.decode(r.bytes(Limits.MAX_EVENT_BYTES)))
                12 -> EndOfStored(r.string(64))
                13 -> Challenge(r.bytes(64))
                14 -> Notice(r.string(4096))
                else -> throw SqueakFormatException("Unknown hub message $type")
            }
            r.end()
            return m
        }
    }
}

/**
 * Hub login. The hub sends a random [HubMessage.Challenge]; the app answers with a short-lived
 * event signed by its key that names the hub and the nonce, so it can't be replayed elsewhere.
 */
object HubAuth {
    const val KIND = 22242
    private const val MAX_AGE_MS = 5 * 60 * 1000L

    fun respond(keys: SqueakKeys, hubUrl: String, nonce: ByteArray): Event =
        Event.create(keys, KIND, ByteArray(0), listOf(Tag("hub", hubUrl), Tag("challenge", Base32.encode(nonce))))

    /** Returns the authenticated identity, or null. */
    fun verify(auth: Event, hubUrl: String, nonce: ByteArray, now: Long = Clock.nowMillis()): SqueakId? {
        if (auth.kind != KIND) return null
        if (auth.tag("hub")?.values?.firstOrNull() != hubUrl) return null
        if (auth.tag("challenge")?.values?.firstOrNull() != Base32.encode(nonce)) return null
        if (kotlin.math.abs(now - auth.createdAt) > MAX_AGE_MS) return null
        return auth.author // signature was already checked by Event.decode
    }
}
