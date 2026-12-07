package app.squeaker.ui.nudge

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.awt.Frame
import java.awt.Window
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * MSN Messenger's Nudge, rebuilt:
 *  1. the chat window jumps around the desktop for about a second, and
 *  2. a loud, buzzy "brrrzz" plays.
 *
 * The sound is made in code (no audio file), so nothing extra ships with the app.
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

    /** Plays the buzz on a background thread. */
    fun buzz() {
        thread(name = "nudge-buzz", isDaemon = true) {
            runCatching {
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
        }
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
