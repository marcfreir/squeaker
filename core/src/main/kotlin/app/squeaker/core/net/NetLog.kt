package app.squeaker.core.net

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date

/**
 * Two things:
 *  - a small connection log (`<data folder>/logs/network.log`) to understand problems like
 *    "we were both online but couldn't reach each other". It records connection events only:
 *    short peer ids, addresses and reasons. Never message contents, names or file names.
 *    The file is capped at about 1 MB (the previous part is kept as network.log.1).
 *  - a live [feed] for the in-app console, which also gets [show] lines (activity with names,
 *    still never message contents) and, while [trace] is on, one line per frame sent or received.
 */
object NetLog {
    private const val MAX_BYTES = 512 * 1024L
    private var file: File? = null
    private val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS")
    private val clock = SimpleDateFormat("HH:mm:ss.SSS")

    /** Log every frame sent and received (type and size only) to the console. Off by default. */
    @Volatile var trace = false

    /** Looks up a display name for a peer id, for console lines. Set by the messenger. */
    @Volatile var names: (String) -> String? = { null }

    private val _feed = MutableSharedFlow<String>(extraBufferCapacity = 2048, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    /** Every console line as it happens ("HH:mm:ss.SSS  text"). */
    val feed: SharedFlow<String> = _feed

    fun open(dir: File) {
        dir.mkdirs()
        file = File(dir, "network.log")
        log("---- Squeaker started ----")
    }

    private val recentLines = ArrayDeque<String>()

    /** A connection event: written to network.log and shown in the console. Use short ids, no names. */
    @Synchronized
    fun log(message: String) {
        val now = Date()
        val line = "${time.format(now)}  $message"
        recentLines.addLast(line)
        while (recentLines.size > 400) recentLines.removeFirst()
        _feed.tryEmit("${clock.format(now)}  $message")
        val f = file ?: return
        runCatching {
            if (f.length() > MAX_BYTES) {
                val old = File(f.parentFile, "network.log.1")
                old.delete()
                f.renameTo(old)
            }
            f.appendText(line + "\n")
        }
    }

    /** Activity for the console only (may contain names; never written to disk). */
    fun show(message: String) {
        _feed.tryEmit("${clock.format(Date())}  $message")
    }

    /** The latest lines of this session that contain [filter] (all of them when null), oldest first. */
    @Synchronized
    fun recent(filter: String? = null, max: Int = 12): List<String> =
        recentLines.filter { filter == null || filter in it }.takeLast(max)

    /** First characters of a peer id: enough to tell people apart in the log. */
    fun short(id: String) = id.take(6)

    /** "Jimmy (a1b2c3)" for console lines, or just the short id when we don't know the name. */
    fun who(id: String): String = names(id)?.let { "$it (${short(id)})" } ?: short(id)
}
