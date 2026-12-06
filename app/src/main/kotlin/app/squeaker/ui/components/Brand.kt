package app.squeaker.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.Dp
import org.jetbrains.skia.Data
import org.jetbrains.skia.svg.SVGDOM
import org.jetbrains.skia.svg.SVGLength
import org.jetbrains.skia.svg.SVGLengthUnit
import org.jetbrains.skia.svg.SVGPreserveAspectRatio
import org.jetbrains.skia.svg.SVGPreserveAspectRatioAlign
import org.jetbrains.skia.svg.SVGPreserveAspectRatioScale

/**
 * Draws an SVG with Skia's own SVG renderer (already part of Compose Desktop), keeping
 * its proportions. Used for the Squeaker logo files in `resources/brand/`.
 */
class SvgPainter(bytes: ByteArray) : Painter() {
    private val dom = SVGDOM(Data.makeFromBytes(bytes))
    private val viewBox = dom.root?.viewBox

    override val intrinsicSize: Size =
        if (viewBox != null) Size(viewBox.width, viewBox.height) else Size.Unspecified

    override fun DrawScope.onDraw() {
        val root = dom.root ?: return
        root.width = SVGLength(size.width, SVGLengthUnit.PX)
        root.height = SVGLength(size.height, SVGLengthUnit.PX)
        root.preserveAspectRatio = SVGPreserveAspectRatio(SVGPreserveAspectRatioAlign.XMID_YMID, SVGPreserveAspectRatioScale.MEET)
        dom.setContainerSize(size.width, size.height)
        drawIntoCanvas { canvas -> dom.render(canvas.nativeCanvas) }
    }
}

/** The three logo files that ship with the app. */
enum class BrandArt(val file: String) {
    /** The bat with "Squeaker" in dark purple, for light backgrounds. */
    LOGO("squeaker_logo.svg"),

    /** Same, with the word in white, for dark backgrounds. */
    LOGO_ON_DARK("squeaker_logo_on_dark.svg"),

    /** Just the bat: app icon, sidebar, small places. */
    MARK("squeaker_mark.svg"),
}

fun brandPainter(art: BrandArt): Painter {
    val bytes = SvgPainter::class.java.getResourceAsStream("/brand/${art.file}")?.use { it.readBytes() }
        ?: error("Missing resource brand/${art.file}")
    return SvgPainter(bytes)
}

@Composable
fun rememberBrand(art: BrandArt): Painter = remember(art) { brandPainter(art) }

@Composable
fun SqueakerLogo(modifier: Modifier = Modifier, onDark: Boolean = false) {
    Image(rememberBrand(if (onDark) BrandArt.LOGO_ON_DARK else BrandArt.LOGO), "Squeaker", modifier)
}

/** The bat on a soft lilac tile, so its navy body stays visible on purple backgrounds. */
@Composable
fun SqueakerMarkTile(size: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier.size(size).clip(RoundedCornerShape(size * 0.3f)).background(Color(0xFFF3E8FF)),
        contentAlignment = Alignment.Center,
    ) {
        Image(rememberBrand(BrandArt.MARK), "Squeaker", Modifier.padding(size * 0.08f))
    }
}
