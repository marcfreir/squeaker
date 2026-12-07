package app.squeaker.ui.nudge

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.awt.Frame
import java.awt.Window
import java.io.File
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * MSN Messenger's Nudge, rebuilt:
 *  1. the chat window jumps around the desktop for about a second, and
 *  2. a loud, buzzy "brrrzz" plays, or the user's own sound (WAV, MP3, OGG, FLAC, AIFF).
 *
 * The classic buzz is made in code (no audio file), so nothing extra ships with the app.
 */
object Nudge {

    /** The jiggle pattern, in pixels: quick and jittery, then settling, like the original. */
    private val pattern = listOf(
        -12 to -6, 12 to 6, -10 to 8, 10 to -8, -14 to 2, 14 to -2, -8 to -10, 8 to 10,
        -12 to 4, 12 to -4, -6 to 6, 6 to -6, -8 to 0, 8 to 0, -4 to 2, 4 to -2, -2 to 0, 0 to 0,
    )

    /**
     * Physically shakes the desktop window. If the window is maximized (it can't move),
     * the caller should also use [contentOffsets] to shake the content inside it.
     */
    suspend fun shakeWindow(window: Window) = withContext(Dispatchers.Main) {
        if (window is Frame && window.extendedState and Frame.MAXIMIZED_BOTH != 0) return@withContext
        if (window is Frame && window.state == Frame.ICONIFIED) window.state = Frame.NORMAL
        window.toFront()
        val origin = window.location
        try {
            for ((dx, dy) in pattern) {
                window.setLocation(origin.x + dx, origin.y + dy)
                delay(28)
            }
        } finally {
            window.setLocation(origin.x, origin.y)
        }
    }

    /** The same jiggle as offsets, for shaking the UI inside the window (and in screenshots). */
    val contentOffsets: List<Pair<Int, Int>> get() = pattern

    /** Formats a custom Nudge sound can be in. */
    val SOUND_EXTENSIONS = listOf("wav", "mp3", "ogg", "flac", "aiff", "aif", "au")
    const val MAX_SOUND_BYTES = 20L * 1024 * 1024

    /** Custom sounds are cut after this many seconds, like MSN's short Nudge. */
    private const val MAX_SECONDS = 4.0

    /**
     * Plays the Nudge sound on a background thread: the user's own file if they chose one
     * (and it still plays), otherwise the classic synthesized buzz.
     */
    fun buzz(customSound: String? = null) {
        thread(name = "nudge-sound", isDaemon = true) {
            val played = customSound != null && runCatching { playFile(File(customSound)) }.getOrDefault(false)
            if (!played) runCatching { playBuzz() }
        }
    }

    /** Returns null if Squeaker can play [file] as a Nudge sound, or a short reason why not. */
    fun checkSound(file: File): String? {
        if (!file.isFile) return "File not found"
        if (file.extension.lowercase() !in SOUND_EXTENSIONS) return "Use a WAV, MP3, OGG, FLAC or AIFF file"
        if (file.length() > MAX_SOUND_BYTES) return "That file is too big (max 20 MB)"
        return try {
            AudioSystem.getAudioInputStream(file).use { decodedPcm(it).use { pcm -> if (pcm.format.frameSize <= 0) "Unsupported audio" else null } }
        } catch (e: Exception) {
            "Can't read that file as audio (${e.message ?: e.javaClass.simpleName})"
        }
    }

    /** Converts any supported encoding (MP3, Vorbis, FLAC…) to 16-bit PCM the sound card can play. */
    private fun decodedPcm(source: AudioInputStream): AudioInputStream {
        val f = source.format
        if (f.encoding == AudioFormat.Encoding.PCM_SIGNED && f.sampleSizeInBits == 16) return source
        val rate = if (f.sampleRate > 0) f.sampleRate else 44_100f
        val channels = if (f.channels > 0) f.channels else 2
        val target = AudioFormat(AudioFormat.Encoding.PCM_SIGNED, rate, 16, channels, channels * 2, rate, false)
        return AudioSystem.getAudioInputStream(target, source)
    }

    private fun playFile(file: File): Boolean {
        if (checkSound(file) != null) return false
        AudioSystem.getAudioInputStream(file).use { source ->
            decodedPcm(source).use { pcm ->
                val format = pcm.format
                val line = AudioSystem.getSourceDataLine(format)
                line.open(format)
                line.start()
                val frameSize = format.frameSize
                val maxBytes = (format.frameRate * frameSize * MAX_SECONDS).toLong()
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (total < maxBytes) {
                    val n = pcm.read(buffer)
                    if (n <= 0) break
                    var count = minOf(n.toLong(), maxBytes - total).toInt()
                    count -= count % frameSize // the sound card only takes whole frames
                    if (count <= 0) break
                    line.write(buffer, 0, count)
                    total += count
                }
                line.drain()
                line.close()
            }
        }
        return true
    }

    private fun playBuzz() {
        val rate = 44_100f
        val pcm = synthesizeBuzz(rate)
        val format = AudioFormat(rate, 16, 1, true, false)
        val line = AudioSystem.getSourceDataLine(format)
        line.open(format)
        line.start()
        line.write(pcm, 0, pcm.size)
        line.drain()
        line.close()
    }

    /**
     * A rough buzzer: a low sawtooth plus a square wave an octave up, chopped by a fast
     * tremolo (that's what makes it "rattle"), with a short attack and release.
     */
    private fun synthesizeBuzz(rate: Float, seconds: Double = 0.85): ByteArray {
        val n = (rate * seconds).toInt()
        val out = ByteArray(n * 2)
        for (i in 0 until n) {
            val t = i / rate.toDouble()
            val saw = 2.0 * ((t * 98.0) % 1.0) - 1.0
            val square = if (sin(2 * PI * 196.0 * t) >= 0) 1.0 else -1.0
            val tremolo = 0.55 + 0.45 * (if (sin(2 * PI * 24.0 * t) >= 0) 1.0 else 0.2)
            val attack = (t / 0.015).coerceAtMost(1.0)
            val release = exp(-((t - seconds + 0.18).coerceAtLeast(0.0)) * 18)
            val sample = (0.55 * saw + 0.30 * square) * tremolo * attack * release * 0.75
            val v = (sample.coerceIn(-1.0, 1.0) * Short.MAX_VALUE).toInt()
            out[2 * i] = (v and 0xFF).toByte()
            out[2 * i + 1] = ((v shr 8) and 0xFF).toByte()
        }
        return out
    }
}
