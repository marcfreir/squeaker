package app.squeaker.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.squeaker.ui.state.AppController
import app.squeaker.ui.theme.SqueakerTheme
import kotlinx.coroutines.delay

/**
 * Your invite code with a live countdown. Codes are signed with an expiry (24 h) so an old code
 * with out-of-date addresses can't linger around. When it runs out, a note says so and the code is
 * replaced (the app also renews it on its own when less than an hour is left).
 */
@Composable
fun InviteCodeBox(controller: AppController, onToast: (String) -> Unit, compact: Boolean = false) {
    val c = SqueakerTheme.colors
    var invite by remember { mutableStateOf(controller.myInvite()) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var expiredShown by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            now = System.currentTimeMillis()
            if (now >= invite.expiresAt) {
                expiredShown = invite.code
                invite = controller.myInvite(forceNew = true)
            } else if (now % 30_000 < 1_000) {
                // Picks up automatic renewals (e.g. your Wi-Fi changed and the code got new addresses).
                val fresh = controller.myInvite()
                if (fresh.code != invite.code) invite = fresh
            }
        }
    }

    val left = invite.expiresAt - now
    val warn = left < 60 * 60_000L

    Column {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.surfaceAlt)
                .border(1.dp, if (warn) Color(0xFFF59E0B) else c.border, RoundedCornerShape(12.dp)).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                invite.code, color = c.text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall,
                maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Rounded.ContentCopy, "Copy", tint = c.accent.c600, modifier = Modifier.size(18.dp).clickable {
                DesktopActions.copy(invite.code)
                onToast("Invite code copied. It works for ${formatDuration(left)}.")
            })
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Rounded.Schedule, null, tint = if (warn) Color(0xFFB45309) else c.textMuted, modifier = Modifier.size(16.dp))
            Text(
                "Valid for ${formatDuration(left)}", color = if (warn) Color(0xFFB45309) else c.textMuted,
                style = MaterialTheme.typography.labelMedium, fontWeight = if (warn) FontWeight.SemiBold else FontWeight.Normal,
                modifier = Modifier.weight(1f),
            )
            Row(
                Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                    invite = controller.myInvite(forceNew = true)
                    expiredShown = null
                    onToast("New invite code ready. Older codes still work until they expire.")
                }.padding(horizontal = 6.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Refresh, null, tint = c.accent.c600, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("New code", color = c.accent.c600, style = MaterialTheme.typography.labelMedium)
            }
        }
        if (expiredShown != null) {
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Color(0xFFFEF3C7)).padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.WarningAmber, null, tint = Color(0xFF92400E), modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    "Your previous code expired, so a new one was generated. Send this new code to anyone who hasn't added you yet.",
                    color = Color(0xFF92400E), style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

/** "23 h 12 min", "8 min 05 s", "Expired". */
fun formatDuration(ms: Long): String {
    if (ms <= 0) return "0 s (expired)"
    val s = ms / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    return when {
        h > 0 -> "$h h ${m} min"
        m > 0 -> "%d min %02d s".format(m, s % 60)
        else -> "${s} s"
    }
}

/** "just now", "5 min ago", "3 h ago", "yesterday 14:05". */
fun formatAgo(ts: Long, now: Long = System.currentTimeMillis()): String {
    val d = now - ts
    return when {
        d < 60_000 -> "just now"
        d < 3600_000 -> "${d / 60_000} min ago"
        d < 24 * 3600_000L -> "${d / 3600_000} h ago"
        else -> formatTime(ts)
    }
}
