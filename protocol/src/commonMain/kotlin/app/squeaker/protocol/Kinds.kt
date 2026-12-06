package app.squeaker.protocol

/**
 * Event kinds. Numbers are permanent once released.
 *
 *  0–999       social (public)
 *  1000–1999   messenger (private, normally inside a [Kinds.SEALED] wrapper)
 *  10000–19999 "replaceable": only the newest one per author counts
 */
object Kinds {
    /** A public post (a "squeak"). Text in content. Replies and quotes use tags. */
    const val POST = 1
    /** Repost of another event. Tags: e = target, p = target author. Optional content = quote text. */
    const val REPOST = 2
    /** Like / reaction. Tags: e = target, p = target author. Content = emoji (defaults to 💜). */
    const val LIKE = 3
    /** Retracts the author's own events. Tags: e = ids to delete. */
    const val DELETE = 5
    /** Report content to hub moderators. Tags: e and/or p, content = reason. */
    const val REPORT = 6

    /** Sealed envelope carrying a private event to one recipient through hubs (see [Sealed]). */
    const val SEALED = 1000
    /** Direct message (only ever inside SEALED). */
    const val DIRECT_MESSAGE = 1001
    /** The Nudge, when sent through a hub (only ever inside SEALED). Clients drop it if it's old. */
    const val NUDGE = 1002

    /** Profile: name, bio, avatar, links (replaceable). */
    const val PROFILE = 10000
    /** Full list of people this author follows (replaceable). */
    const val FOLLOWS = 10001
    /** Hubs this author publishes to, so others know where to find them (replaceable). */
    const val HUB_LIST = 10002

    fun isReplaceable(kind: Int) = kind in 10000..19999
}

/** Profile content, encoded with the Squeak binary format. */
data class Profile(
    val name: String,
    val bio: String = "",
    /** File id (SHA-256 hex) of the avatar image, fetched P2P or from a hub. */
    val avatar: String? = null,
    val website: String? = null,
    val location: String? = null,
) {
    fun encode(): ByteArray = squeakBytes {
        string(name.take(64)); string(bio.take(400))
        bool(avatar != null); avatar?.let { string(it) }
        bool(website != null); website?.let { string(it) }
        bool(location != null); location?.let { string(it) }
    }

    companion object {
        fun decode(b: ByteArray): Profile {
            val r = SqueakReader(b)
            val p = Profile(
                r.string(256), r.string(2048),
                if (r.bool()) r.string(256) else null,
                if (r.bool()) r.string(512) else null,
                if (r.bool()) r.string(256) else null,
            )
            r.end()
            return p
        }
    }
}

/** Builders for every social action, so apps never hand-assemble tags. */
object Squeaks {
    fun post(keys: SqueakKeys, text: String, topics: List<String> = hashtags(text), mentions: List<SqueakId> = emptyList()): Event =
        Event.create(
            keys, Kinds.POST, text.trim().encodeToByteArray(),
            topics.map { Tag(Tags.TOPIC, it) } + mentions.map { Tag(Tags.PERSON, it.text) },
        )

    /** A reply keeps both the thread root and the direct parent, so threads can be rebuilt from any hub. */
    fun reply(keys: SqueakKeys, parent: Event, text: String): Event {
        val root = parent.tags.firstOrNull { it.name == Tags.EVENT && it.values.getOrNull(1) == "root" }?.values?.first()
            ?: parent.id.text
        val people = (listOf(parent.author) + parent.referencedPeople()).distinct().filter { it != keys.id }
        val tags = listOf(Tag(Tags.EVENT, root, "root"), Tag(Tags.EVENT, parent.id.text, "reply")) +
            people.map { Tag(Tags.PERSON, it.text) } + hashtags(text).map { Tag(Tags.TOPIC, it) }
        return Event.create(keys, Kinds.POST, text.trim().encodeToByteArray(), tags)
    }

    fun like(keys: SqueakKeys, target: Event, reaction: String = "💜"): Event =
        Event.create(keys, Kinds.LIKE, reaction.encodeToByteArray(), listOf(Tag(Tags.EVENT, target.id.text), Tag(Tags.PERSON, target.author.text)))

    fun repost(keys: SqueakKeys, target: Event, quote: String = ""): Event =
        Event.create(keys, Kinds.REPOST, quote.trim().encodeToByteArray(), listOf(Tag(Tags.EVENT, target.id.text), Tag(Tags.PERSON, target.author.text)))

    fun delete(keys: SqueakKeys, vararg ids: EventId, reason: String = ""): Event =
        Event.create(keys, Kinds.DELETE, reason.encodeToByteArray(), ids.map { Tag(Tags.EVENT, it.text) })

    fun follows(keys: SqueakKeys, people: Collection<SqueakId>): Event =
        Event.create(keys, Kinds.FOLLOWS, ByteArray(0), people.distinct().sorted().map { Tag(Tags.PERSON, it.text) })

    fun profile(keys: SqueakKeys, profile: Profile): Event = Event.create(keys, Kinds.PROFILE, profile.encode())

    fun hubs(keys: SqueakKeys, urls: List<String>): Event = Event.create(keys, Kinds.HUB_LIST, ByteArray(0), urls.map { Tag("hub", it) })

    fun report(keys: SqueakKeys, target: Event, reason: String): Event =
        Event.create(keys, Kinds.REPORT, reason.encodeToByteArray(), listOf(Tag(Tags.EVENT, target.id.text), Tag(Tags.PERSON, target.author.text)))

    private val hashtagRegex = Regex("(?<![\\w#])#([\\p{L}\\p{N}_]{1,64})")

    fun hashtags(text: String): List<String> = hashtagRegex.findAll(text).map { it.groupValues[1].lowercase() }.distinct().take(10).toList()
}

/**
 * Private events through hubs ("sealed sender").
 *
 * The real, signed event (e.g. a direct message from Ana to Bruno) is encrypted with a sealed box
 * to Bruno's key, then wrapped in an outer [Kinds.SEALED] event signed by a throwaway key made for
 * this one message. The hub only learns "someone sent Bruno something at about this time".
 * It cannot see the sender, the text, or even that it is a message rather than a Nudge.
 *
 * Messenger traffic still goes peer-to-peer when both people are online; hubs are only the
 * mailbox for when they are not.
 */
object Sealed {
    /** Hides the exact time a little (up to 2 minutes earlier) so hubs can't line up sender and recipient. */
    private const val TIME_FUZZ_MS = 120_000L

    fun seal(inner: Event, recipient: SqueakId): Event {
        require(inner.kind in 1000..1999) { "Only messenger kinds are sealed" }
        val ciphertext = Sodium.seal(recipient.publicKey, inner.encode())
        val throwaway = SqueakKeys.generate()
        try {
            val fuzz = (Sodium.random(2).let { ((it[0].toInt() and 0xFF) shl 8) or (it[1].toInt() and 0xFF) }.toLong() * TIME_FUZZ_MS) / 0xFFFF
            return Event.create(throwaway, Kinds.SEALED, ciphertext, listOf(Tag(Tags.PERSON, recipient.text)), Clock.nowMillis() - fuzz)
        } finally {
            throwaway.wipe()
        }
    }

    /** Returns the verified inner event, or null if it isn't for us or is invalid. */
    fun open(sealed: Event, me: SqueakKeys): Event? {
        if (sealed.kind != Kinds.SEALED) return null
        val plain = me.unseal(sealed.content) ?: return null
        val inner = runCatching { Event.decode(plain) }.getOrNull() ?: return null
        // The inner event must be addressed to us too, or a sealed copy could be re-sent to someone else.
        if (me.id !in inner.referencedPeople()) return null
        return inner
    }

    fun directMessage(keys: SqueakKeys, to: SqueakId, text: String): Event =
        Event.create(keys, Kinds.DIRECT_MESSAGE, text.encodeToByteArray(), listOf(Tag(Tags.PERSON, to.text)))

    fun nudge(keys: SqueakKeys, to: SqueakId): Event =
        Event.create(keys, Kinds.NUDGE, ByteArray(0), listOf(Tag(Tags.PERSON, to.text)))
}
