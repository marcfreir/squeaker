package app.squeaker.core.media

import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam

/**
 * Profile pictures: any PNG, JPEG, GIF or BMP is cropped to a centred square, scaled to
 * [SIZE]×[SIZE] and saved as a small JPEG, so it's quick to send to every contact.
 */
object AvatarImage {
    const val SIZE = 256
    const val MAX_BYTES = 200 * 1024
    val EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "bmp")

    /** @throws IllegalArgumentException if the file isn't an image Squeaker can read. */
    fun prepare(file: File): ByteArray {
        require(file.length() < 50L * 1024 * 1024) { "That picture is too big (over 50 MB)" }
        val src = runCatching { ImageIO.read(file) }.getOrNull()
            ?: throw IllegalArgumentException("Squeaker can't read that picture. Try a PNG or JPEG.")
        val side = minOf(src.width, src.height)
        val square = src.getSubimage((src.width - side) / 2, (src.height - side) / 2, side, side)
        val out = BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.color = Color.WHITE // transparent PNGs get a white background
            g.fillRect(0, 0, SIZE, SIZE)
            g.drawImage(square, 0, 0, SIZE, SIZE, null)
        } finally {
            g.dispose()
        }
        var quality = 0.88f
        while (true) {
            val bytes = jpeg(out, quality)
            if (bytes.size <= MAX_BYTES || quality < 0.4f) return bytes
            quality -= 0.15f
        }
    }

    /** Checks a picture received from someone else before it is stored or shown. */
    fun isAcceptable(bytes: ByteArray): Boolean {
        if (bytes.isEmpty() || bytes.size > MAX_BYTES) return false
        val img = runCatching { ImageIO.read(ByteArrayInputStream(bytes)) }.getOrNull() ?: return false
        return img.width in 1..1024 && img.height in 1..1024
    }

    private fun jpeg(img: BufferedImage, quality: Float): ByteArray {
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        val buf = ByteArrayOutputStream()
        ImageIO.createImageOutputStream(buf).use { ios ->
            writer.output = ios
            val p = writer.defaultWriteParam.apply {
                compressionMode = ImageWriteParam.MODE_EXPLICIT
                compressionQuality = quality
            }
            writer.write(null, IIOImage(img, null, null), p)
            writer.dispose()
        }
        return buf.toByteArray()
    }
}
