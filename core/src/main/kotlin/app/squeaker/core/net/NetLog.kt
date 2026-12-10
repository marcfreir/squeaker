package app.squeaker.core.net

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date

/**
 * A small connection log (`<data folder>/logs/network.log`) to understand problems like
 * "we were both online but couldn't reach each other". It records connection events only:
 * short peer ids, addresses and reasons. Never message contents, names or file names.
 * The file is capped at about 1 MB (the previous part is kept as network.log.1).
 */
object NetLog {
    private const val MAX_BYTES = 512 * 1024L
    private var file: File? = null
    private val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS")

    fun open(dir: File) {
        dir.mkdirs()
        file = File(dir, "network.log")
        log("---- Squeaker started ----")
    }

    private val recentLines = ArrayDeque<String>()

    @Synchronized
    fun log(message: String) {
        val line = "${time.format(Date())}  $message"
        recentLines.addLast(line)
        while (recentLines.size > 400) recentLines.removeFirst()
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

    /** The latest lines of this session that contain [filter] (all of them when null), oldest first. */
    @Synchronized
    fun recent(filter: String? = null, max: Int = 12): List<String> =
        recentLines.filter { filter == null || filter in it }.takeLast(max)

    /** First characters of a peer id: enough to tell people apart in the log. */
    fun short(id: String) = id.take(6)
}
