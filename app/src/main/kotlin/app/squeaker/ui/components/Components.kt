package app.squeaker.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.Image
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squeaker.core.model.Presence
import app.squeaker.ui.theme.SqueakerTheme
import app.squeaker.ui.theme.presenceColor
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import kotlin.math.absoluteValue

private val avatarGradients = listOf(
    listOf(Color(0xFFA78BFA), Color(0xFF7C3AED)),
    listOf(Color(0xFFF472B6), Color(0xFFDB2777)),
    listOf(Color(0xFF60A5FA), Color(0xFF4F46E5)),
    listOf(Color(0xFF34D399), Color(0xFF059669)),
    listOf(Color(0xFFFBBF24), Color(0xFFEA580C)),
    listOf(Color(0xFF22D3EE), Color(0xFF0E7490)),
    listOf(Color(0xFFE879F9), Color(0xFF9333EA)),
)

fun initials(name: String): String =
    name.split(' ').filter { it.isNotBlank() }.take(2).joinToString("") { it.first().uppercase() }.ifEmpty { "?" }

/** Round avatar with initials on a colorful gradient, plus an MSN-style presence ring. */
/** Profile pictures by Squeaker id; [Avatar] shows one when there is one for its seed. Provided by AppShell. */
val LocalAvatars = compositionLocalOf<Map<String, ImageBitmap>> { emptyMap() }

@Composable
fun Avatar(name: String, size: Dp = 40.dp, presence: Presence? = null, seed: String = name) {
    val colors = avatarGradients[seed.hashCode().absoluteValue % avatarGradients.size]
    val picture = LocalAvatars.current[seed]
    Box(Modifier.size(size)) {
        if (picture != null) {
            Image(picture, name, Modifier.size(size).clip(CircleShape), contentScale = ContentScale.Crop)
        } else {
            Box(
                Modifier.size(size).clip(CircleShape).background(Brush.linearGradient(colors)),
                contentAlignment = Alignment.Center,
            ) {
                Text(initials(name), color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.36f).sp)
            }
        }
        if (presence != null) {
            val dot = (size.value * 0.30f).dp
            Box(
                Modifier.align(Alignment.BottomEnd).size(dot).clip(CircleShape)
                    .background(SqueakerTheme.colors.surface).padding(2.dp).clip(CircleShape)
                    .background(presenceColor(presence)),
            )
        }
    }
}

@Composable
fun PresenceDot(presence: Presence, size: Dp = 9.dp) {
    Box(Modifier.size(size).clip(CircleShape).background(presenceColor(presence)))
}

@Composable
fun Pill(text: String, icon: ImageVector? = null, background: Color, content: Color, modifier: Modifier = Modifier) {
    Row(
        modifier.clip(RoundedCornerShape(50)).background(background).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = content, modifier = Modifier.size(13.dp))
            Spacer(Modifier.width(5.dp))
        }
        Text(text, color = content, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
fun Badge(count: Int) {
    if (count <= 0) return
    Box(
        Modifier.clip(RoundedCornerShape(50)).background(SqueakerTheme.colors.primary).padding(horizontal = 7.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(if (count > 99) "99+" else "$count", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

/** A flat, rounded icon button used in headers and the chat toolbar. */
@Composable
fun SoftIconButton(
    icon: ImageVector,
    contentDescription: String,
    modifier: Modifier = Modifier,
    tint: Color = SqueakerTheme.colors.textMuted,
    background: Color = Color.Transparent,
    label: String? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier.clip(RoundedCornerShape(10.dp)).background(background).clickable(onClick = onClick)
            .padding(horizontal = if (label != null) 10.dp else 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription, tint = tint, modifier = Modifier.size(19.dp))
        if (label != null) {
            Spacer(Modifier.width(6.dp))
            Text(label, color = tint, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
fun Card(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val c = SqueakerTheme.colors
    Box(
        modifier.clip(RoundedCornerShape(18.dp)).background(c.surface).border(1.dp, c.border, RoundedCornerShape(18.dp)).padding(18.dp),
    ) { content() }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(), modifier = modifier, color = SqueakerTheme.colors.textMuted,
        style = MaterialTheme.typography.labelSmall, letterSpacing = 1.sp,
    )
}

/** Runs [action] when Enter is pressed in a text field. */
fun Modifier.onEnter(action: () -> Unit): Modifier = onPreviewKeyEvent { e ->
    if (e.type == KeyEventType.KeyDown && e.key == Key.Enter) { action(); true } else false
}

// ---- formatting -------------------------------------------------------------------------------

fun formatBytes(b: Long): String = when {
    b >= 1_000_000_000 -> "%.1f GB".format(b / 1e9)
    b >= 1_000_000 -> "%.1f MB".format(b / 1e6)
    b >= 1_000 -> "%.0f KB".format(b / 1e3)
    else -> "$b B"
}

fun formatSpeed(bps: Long) = if (bps <= 0) "" else formatBytes(bps) + "/s"

fun formatTime(ts: Long): String {
    if (ts <= 0) return ""
    val now = Calendar.getInstance()
    val then = Calendar.getInstance().apply { timeInMillis = ts }
    val sameDay = now.get(Calendar.YEAR) == then.get(Calendar.YEAR) && now.get(Calendar.DAY_OF_YEAR) == then.get(Calendar.DAY_OF_YEAR)
    return SimpleDateFormat(if (sameDay) "HH:mm" else "dd MMM").format(Date(ts))
}

fun formatClock(ts: Long): String = SimpleDateFormat("HH:mm").format(Date(ts))
