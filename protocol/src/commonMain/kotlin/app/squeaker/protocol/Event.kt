package app.squeaker.protocol

/**
 * Everything public on Squeaker (a post, a like, a reply, a follow list, a profile) and every
 * message passed through a hub is an [Event]: a small record signed by its author.
 *
 * ```
 *  id  = BLAKE2b-256( "squeak-event-v1" || 0x00 || canonical(version, author, createdAt, kind, tags, content) )
 *  sig = Ed25519( author's secret key, "squeak-sig-v1" || 0x00 || id )
 * ```
 *
 * Hubs, caches and other users can pass events along, but cannot change a single byte
 * without breaking the id and the signature. See docs/PROTOCOL.md.
 */
class Event private constructor(
    val version: Int,
    val author: SqueakId,
    val createdAt: Long,
    val kind: Int,
    val tags: List<Tag>,
    private val contentBytes: ByteArray,
    private val idBytes: ByteArray,
    private val sigBytes: ByteArray,
) {
    val content: ByteArray get() = contentBytes.copyOf()
    val text: String get() = contentBytes.decodeToString()
    val id: EventId = EventId(idBytes)
    val signature: ByteArray get() = sigBytes.copyOf()

    fun tag(name: String): Tag? = tags.firstOrNull { it.name == name }
    fun tagValues(name: String): List<String> = tags.filter { it.name == name }.mapNotNull { it.values.firstOrNull() }
    fun referencedEvents(): List<EventId> = tagValues(Tags.EVENT).mapNotNull { runCatching { EventId.parse(it) }.getOrNull() }
    fun referencedPeople(): List<SqueakId> = tagValues(Tags.PERSON).mapNotNull { runCatching { SqueakId.parse(it) }.getOrNull() }

    /** Full wire form: the signed fields plus the signature. The id is recomputed by readers. */
    fun encode(): ByteArray = squeakBytes {
        raw(unsignedBytes(version, author, createdAt, kind, tags, contentBytes))
        raw(sigBytes)
    }

    override fun equals(other: Any?) = other is Event && id == other.id
    override fun hashCode() = id.hashCode()
    override fun toString() = "Event(kind=$kind, id=${id.short}, author=${author.short})"

    companion object {
        const val VERSION = 1
        private const val ID_DOMAIN = "squeak-event-v1"
        private const val SIG_DOMAIN = "squeak-sig-v1"

        private fun unsignedBytes(version: Int, author: SqueakId, createdAt: Long, kind: Int, tags: List<Tag>, content: ByteArray) =
            squeakBytes {
                u8(version)
                author.write(this)
                i64(createdAt)
                u16(kind)
                list(tags) { it.write(this) }
                bytes(content)
            }

        private fun computeId(unsigned: ByteArray) = Sodium.hash(ID_DOMAIN, unsigned)

        private fun sigMessage(id: ByteArray) = SIG_DOMAIN.encodeToByteArray() + byteArrayOf(0) + id

        /** Creates and signs an event. [createdAt] is Unix time in milliseconds. */
        fun create(
            keys: SqueakKeys,
            kind: Int,
            content: ByteArray = ByteArray(0),
            tags: List<Tag> = emptyList(),
            createdAt: Long = Clock.nowMillis(),
        ): Event {
            Limits.check(kind, tags, content)
            val unsigned = unsignedBytes(VERSION, keys.id, createdAt, kind, tags, content)
            val id = computeId(unsigned)
            return Event(VERSION, keys.id, createdAt, kind, tags, content.copyOf(), id, keys.sign(sigMessage(id)))
        }

        /**
         * Parses AND verifies an event. Anything that comes from the network must go through here:
         * it rejects bad encodings, oversized events and invalid signatures.
         */
        fun decode(bytes: ByteArray, now: Long = Clock.nowMillis()): Event {
            if (bytes.size > Limits.MAX_EVENT_BYTES) throw InvalidEventException("Event too large")
            val r = SqueakReader(bytes)
            val version = r.u8()
            if (version != VERSION) throw InvalidEventException("Unsupported event version $version")
            val author = SqueakId.read(r)
            val createdAt = r.i64()
            val kind = r.u16()
            val tags = r.list(Limits.MAX_TAGS) { Tag.read(this) }
            val content = r.bytes(Limits.MAX_CONTENT_BYTES)
            val sig = r.raw(Sodium.SIGNATURE_BYTES)
            r.end()

            Limits.check(kind, tags, content)
            if (createdAt > now + Limits.MAX_CLOCK_SKEW_MS) throw InvalidEventException("Event is from the future")
            val unsigned = unsignedBytes(version, author, createdAt, kind, tags, content)
            val id = computeId(unsigned)
            if (!Sodium.verify(author.publicKey, sigMessage(id), sig)) throw InvalidEventException("Bad signature")
            return Event(version, author, createdAt, kind, tags, content, id, sig)
        }
    }
}

class InvalidEventException(message: String) : IllegalArgumentException(message)

/** 32-byte event id; text form is base32 (52 characters). */
class EventId(bytes: ByteArray) {
    private val raw = bytes.copyOf()

    init { require(raw.size == Sodium.HASH_BYTES) }

    val bytes: ByteArray get() = raw.copyOf()
    val text: String by lazy { Base32.encode(raw) }
    val short: String get() = text.take(10)

    override fun equals(other: Any?) = other is EventId && raw.contentEquals(other.raw)
    override fun hashCode() = raw.contentHashCode()
    override fun toString() = text

    companion object {
        fun parse(text: String): EventId = EventId(Base32.decode(text))
    }
}

/** A tag is a name plus one or more values, e.g. `["e", <event id>, "reply"]` or `["t", "kotlin"]`. */
data class Tag(val name: String, val values: List<String>) {
    constructor(name: String, vararg values: String) : this(name, values.toList())

    fun write(w: SqueakWriter) { w.string(name); w.strings(values) }

    companion object {
        fun read(r: SqueakReader) = Tag(r.string(Limits.MAX_TAG_BYTES), r.strings(Limits.MAX_TAG_VALUES))
    }
}

/** Well-known tag names. */
object Tags {
    /** Refers to an event: values = [event id, role?] where role is "root" or "reply". */
    const val EVENT = "e"
    /** Refers to a person: values = [squeak id]. */
    const val PERSON = "p"
    /** Hashtag, lower-case, without '#'. */
    const val TOPIC = "t"
    /** Attached file: values = [file id (SHA-256 hex), name, size, mime]. Fetched P2P from the author or hubs. */
    const val FILE = "f"
    /** Content warning / spoiler text. */
    const val WARNING = "cw"
    /** Client that created the event (optional). */
    const val CLIENT = "client"
}

/** Size limits every implementation enforces, so nobody can flood hubs or apps with huge events. */
object Limits {
    const val MAX_EVENT_BYTES = 128 * 1024
    const val MAX_CONTENT_BYTES = 96 * 1024
    const val MAX_TAGS = 128
    const val MAX_TAG_VALUES = 8
    const val MAX_TAG_BYTES = 1024
    const val MAX_POST_CHARS = 1000
    const val MAX_CLOCK_SKEW_MS = 10 * 60 * 1000L

    fun check(kind: Int, tags: List<Tag>, content: ByteArray) {
        if (kind !in 0..0xFFFF) throw InvalidEventException("Bad kind")
        if (tags.size > MAX_TAGS) throw InvalidEventException("Too many tags")
        if (content.size > MAX_CONTENT_BYTES) throw InvalidEventException("Content too large")
        for (t in tags) {
            if (t.name.isEmpty() || t.values.size > MAX_TAG_VALUES) throw InvalidEventException("Bad tag")
            if (t.name.encodeToByteArray().size + t.values.sumOf { it.encodeToByteArray().size } > MAX_TAG_BYTES) {
                throw InvalidEventException("Tag too large")
            }
        }
        if (kind == Kinds.POST && content.decodeToString().length > MAX_POST_CHARS) {
            throw InvalidEventException("Squeaks are limited to $MAX_POST_CHARS characters")
        }
    }
}

/** Platform clock, overridable in tests. */
object Clock {
    var source: () -> Long = { currentTimeMillis() }
    fun nowMillis(): Long = source()
}

internal expect fun currentTimeMillis(): Long
