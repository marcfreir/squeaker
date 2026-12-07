package app.squeaker.protocol

/** A post as the social screens show it. */
data class PostView(
    val event: Event,
    val text: String,
    val author: SqueakId,
    val authorProfile: Profile?,
    val createdAt: Long,
    val likes: Int,
    val replies: Int,
    val reposts: Int,
    val likedByMe: Boolean,
    val repostedByMe: Boolean,
    val replyTo: EventId?,
    val threadRoot: EventId?,
    /** When this entry is in the feed because someone reposted it. */
    val repostedBy: SqueakId? = null,
)

/**
 * Turns a pile of verified events into feeds, threads, profiles and follower counts.
 * The same rules run in every app and in hubs, so everyone sees consistent counts:
 *
 *  - one like and one repost per person per post (the newest wins; deleting it undoes it)
 *  - DELETE only removes events by the same author
 *  - replaceable kinds (profile, follows, hubs): only the newest per author counts
 *
 * Not thread-safe; wrap it or confine it to one coroutine.
 */
class Timeline(private val me: SqueakId? = null) {
    private val events = HashMap<EventId, Event>()
    private val deleted = HashSet<EventId>()
    private val replaceable = HashMap<Pair<SqueakId, Int>, Event>()
    private val likes = HashMap<EventId, MutableMap<SqueakId, Event>>()
    private val reposts = HashMap<EventId, MutableMap<SqueakId, Event>>()
    private val replies = HashMap<EventId, MutableSet<EventId>>()

    val size: Int get() = events.size

    /** Adds an already-verified event (from [Event.decode] or [Event.create]). Returns false if ignored. */
    fun add(e: Event): Boolean {
        if (e.id in events || e.id in deleted) return false
        if (Kinds.isReplaceable(e.kind)) {
            val key = e.author to e.kind
            val current = replaceable[key]
            if (current != null && current.createdAt >= e.createdAt) return false
            replaceable[key] = e
            return true
        }
        when (e.kind) {
            Kinds.DELETE -> {
                for (target in e.referencedEvents()) {
                    val t = events[target]
                    if (t == null) {
                        // The target may arrive later. Remember who asked; only its author's request will count.
                        pendingDeletes.getOrPut(target) { HashSet() } += e.author
                    } else if (t.author == e.author) {
                        remove(t)
                    }
                }
                return true
            }
            Kinds.POST, Kinds.REPOST, Kinds.LIKE -> Unit
            else -> return false // sealed mail, reports, hub logins and unknown kinds are not part of timelines
        }
        // A delete that arrived before its target only applies if it came from the target's author.
        pendingDeletes.remove(e.id)?.let { authors ->
            if (e.author in authors) {
                deleted += e.id
                return false
            }
        }
        events[e.id] = e
        when (e.kind) {
            Kinds.LIKE -> e.referencedEvents().firstOrNull()?.let { target -> putNewest(likes, target, e) }
            Kinds.REPOST -> e.referencedEvents().firstOrNull()?.let { target -> putNewest(reposts, target, e) }
            Kinds.POST -> parentOf(e)?.let { parent -> replies.getOrPut(parent) { HashSet() } += e.id }
        }
        return true
    }

    private val pendingDeletes = HashMap<EventId, MutableSet<SqueakId>>()

    private fun putNewest(index: HashMap<EventId, MutableMap<SqueakId, Event>>, target: EventId, e: Event) {
        val byAuthor = index.getOrPut(target) { HashMap() }
        val old = byAuthor[e.author]
        if (old == null || old.createdAt < e.createdAt) byAuthor[e.author] = e
    }

    private fun remove(e: Event) {
        events.remove(e.id)
        deleted += e.id
        when (e.kind) {
            Kinds.LIKE -> e.referencedEvents().firstOrNull()?.let { likes[it]?.let { m -> if (m[e.author] == e) m.remove(e.author) } }
            Kinds.REPOST -> e.referencedEvents().firstOrNull()?.let { reposts[it]?.let { m -> if (m[e.author] == e) m.remove(e.author) } }
            Kinds.POST -> parentOf(e)?.let { replies[it]?.remove(e.id) }
        }
    }

    private fun parentOf(e: Event): EventId? = e.tags
        .firstOrNull { it.name == Tags.EVENT && it.values.getOrNull(1) == "reply" }
        ?.values?.first()?.let { runCatching { EventId.parse(it) }.getOrNull() }

    private fun rootOf(e: Event): EventId? = e.tags
        .firstOrNull { it.name == Tags.EVENT && it.values.getOrNull(1) == "root" }
        ?.values?.first()?.let { runCatching { EventId.parse(it) }.getOrNull() }

    fun profile(id: SqueakId): Profile? =
        replaceable[id to Kinds.PROFILE]?.let { runCatching { Profile.decode(it.content) }.getOrNull() }

    fun following(id: SqueakId): Set<SqueakId> = replaceable[id to Kinds.FOLLOWS]?.referencedPeople()?.toSet() ?: emptySet()

    fun followers(id: SqueakId): Set<SqueakId> =
        replaceable.filter { (k, e) -> k.second == Kinds.FOLLOWS && e.referencedPeople().contains(id) }.keys.map { it.first }.toSet()

    fun hubsOf(id: SqueakId): List<String> = replaceable[id to Kinds.HUB_LIST]?.tagValues("hub") ?: emptyList()

    fun view(e: Event, repostedBy: SqueakId? = null) = PostView(
        event = e, text = e.text, author = e.author, authorProfile = profile(e.author), createdAt = e.createdAt,
        likes = likes[e.id]?.size ?: 0, replies = replies[e.id]?.size ?: 0, reposts = reposts[e.id]?.size ?: 0,
        likedByMe = me != null && likes[e.id]?.containsKey(me) == true,
        repostedByMe = me != null && reposts[e.id]?.containsKey(me) == true,
        replyTo = parentOf(e), threadRoot = rootOf(e), repostedBy = repostedBy,
    )

    /**
     * Home feed: posts and reposts from [authors] (default: who [me] follows, plus me), newest first.
     * Replies are left out of the feed unless [includeReplies]; they show inside threads.
     */
    fun feed(authors: Set<SqueakId>? = null, limit: Int = 50, before: Long = Long.MAX_VALUE, includeReplies: Boolean = false): List<PostView> {
        val who = authors ?: (me?.let { following(it) + it } ?: emptySet())
        val items = ArrayList<Pair<Long, PostView>>()
        for (e in events.values) {
            if (e.author !in who || e.createdAt >= before) continue
            when (e.kind) {
                Kinds.POST -> if (includeReplies || parentOf(e) == null) items += e.createdAt to view(e)
                Kinds.REPOST -> {
                    val target = e.referencedEvents().firstOrNull()?.let { events[it] } ?: continue
                    if (e.text.isBlank()) items += e.createdAt to view(target, repostedBy = e.author)
                    else items += e.createdAt to view(e) // quote post
                }
            }
        }
        return items.sortedByDescending { it.first }.take(limit).map { it.second }
    }

    /** Posts with a hashtag, newest first. */
    fun topic(tag: String, limit: Int = 50): List<PostView> = events.values
        .filter { it.kind == Kinds.POST && it.tagValues(Tags.TOPIC).contains(tag.lowercase().removePrefix("#")) }
        .sortedByDescending { it.createdAt }.take(limit).map { view(it) }

    /** A post and its replies, in conversation order. */
    fun thread(id: EventId): List<PostView> {
        val root = events[id] ?: return emptyList()
        val out = ArrayList<PostView>()
        fun walk(e: Event) {
            out += view(e)
            replies[e.id].orEmpty().mapNotNull { events[it] }.sortedBy { it.createdAt }.forEach { walk(it) }
        }
        walk(root)
        return out
    }

    fun profilePosts(id: SqueakId, limit: Int = 50): List<PostView> = feed(setOf(id), limit, includeReplies = true)
}
