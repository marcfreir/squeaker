package app.squeaker.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.squeaker.core.model.TransferDirection
import app.squeaker.core.model.TransferStatus
import app.squeaker.ui.components.Pill
import app.squeaker.ui.components.SectionLabel
import app.squeaker.ui.components.SoftIconButton
import app.squeaker.ui.components.formatBytes
import app.squeaker.ui.components.formatSpeed
import app.squeaker.ui.state.AppController
import app.squeaker.ui.state.FileUi
import app.squeaker.ui.theme.SqueakerTheme

@Composable
fun TransfersScreen(controller: AppController) {
    val c = SqueakerTheme.colors
    val transfers by controller.transfers.collectAsState()
    val down = transfers.filter { it.status == TransferStatus.ACTIVE && it.direction == TransferDirection.DOWNLOAD }.sumOf { it.bytesPerSecond }
    val up = transfers.filter { it.status == TransferStatus.SEEDING }.sumOf { it.bytesPerSecond }
    val active = transfers.filter { it.status in setOf(TransferStatus.ACTIVE, TransferStatus.WAITING_FOR_PEERS, TransferStatus.PAUSED, TransferStatus.OFFERED) }
    val done = transfers - active.toSet()

    Column(Modifier.fillMaxSize().background(c.background).verticalScroll(rememberScrollState()).padding(32.dp)) {
        Text("Transfers", color = c.text, style = MaterialTheme.typography.headlineMedium)
        Text(
            "Files move directly between devices, in pieces, from every peer who has them. Each piece is hash-checked.",
            color = c.textMuted, style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(22.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            StatTile("Download", formatSpeed(down).ifEmpty { "0 B/s" }, Icons.Rounded.ArrowDownward, Modifier.weight(1f))
            StatTile("Upload", formatSpeed(up).ifEmpty { "0 B/s" }, Icons.Rounded.ArrowUpward, Modifier.weight(1f))
            StatTile("Peers in swarm", "${active.maxOfOrNull { it.sources } ?: 0}", Icons.Rounded.Verified, Modifier.weight(1f))
        }
        Spacer(Modifier.height(26.dp))
        SectionLabel("In progress (${active.size})")
        Spacer(Modifier.height(10.dp))
        active.forEach { TransferRow(it, controller); Spacer(Modifier.height(10.dp)) }
        Spacer(Modifier.height(16.dp))
        SectionLabel("Finished & sharing (${done.size})")
        Spacer(Modifier.height(10.dp))
        done.forEach { TransferRow(it, controller); Spacer(Modifier.height(10.dp)) }
    }
}

@Composable
private fun StatTile(label: String, value: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier) {
    val c = SqueakerTheme.colors
    Row(
        modifier.clip(RoundedCornerShape(18.dp)).background(c.surface).border(1.dp, c.border, RoundedCornerShape(18.dp)).padding(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(c.heroBrush), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column {
            Text(value, color = c.text, style = MaterialTheme.typography.titleLarge)
            Text(label, color = c.textMuted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun TransferRow(f: FileUi, controller: AppController) {
    val c = SqueakerTheme.colors
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(c.surface).border(1.dp, c.border, RoundedCornerShape(18.dp)).padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(c.tint), contentAlignment = Alignment.Center) {
                Icon(fileIcon(f.name), null, tint = c.accent.c600, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(f.name, color = c.text, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Spacer(Modifier.width(8.dp))
                    val (label, bg, fg) = when (f.status) {
                        TransferStatus.ACTIVE -> Triple("Downloading", c.tint, c.accent.c700)
                        TransferStatus.WAITING_FOR_PEERS -> Triple("Waiting for peers", Color(0xFFFEF3C7), Color(0xFF92400E))
                        TransferStatus.PAUSED -> Triple("Paused", c.surfaceAlt, c.textMuted)
                        TransferStatus.OFFERED -> Triple("Offered", c.surfaceAlt, c.accent.c700)
                        TransferStatus.SEEDING -> Triple("Sharing", Color(0xFFDCFCE7), Color(0xFF166534))
                        TransferStatus.COMPLETED -> Triple("Done", Color(0xFFDCFCE7), Color(0xFF166534))
                        TransferStatus.FAILED -> Triple("Failed", Color(0xFFFEE2E2), Color(0xFF991B1B))
                        TransferStatus.CANCELLED -> Triple("Cancelled", c.surfaceAlt, c.textMuted)
                    }
                    Pill(label, null, bg, fg)
                }
                Text("${formatBytes(f.size)} · ${statusLabel(f)}", color = c.textMuted, style = MaterialTheme.typography.bodySmall, maxLines = 1)
            }
            Spacer(Modifier.width(10.dp))
            when (f.status) {
                TransferStatus.ACTIVE, TransferStatus.WAITING_FOR_PEERS -> SoftIconButton(Icons.Rounded.Pause, "Pause") { controller.pauseFile(f.fileId) }
                TransferStatus.PAUSED, TransferStatus.OFFERED -> SoftIconButton(Icons.Rounded.PlayArrow, "Start", tint = c.accent.c600) { controller.acceptFile(f.fileId) }
                else -> Unit
            }
            if (f.status != TransferStatus.COMPLETED && f.status != TransferStatus.SEEDING) {
                SoftIconButton(Icons.Rounded.Close, "Cancel") { controller.cancelFile(f.fileId) }
            }
        }
        if (f.status == TransferStatus.ACTIVE || f.status == TransferStatus.WAITING_FOR_PEERS || f.status == TransferStatus.PAUSED) {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                ProgressBar(f.progress, Modifier.weight(1f), height = 8)
                Spacer(Modifier.width(12.dp))
                Text("${(f.progress * 100).toInt()}%", color = c.text, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
            }
            if (f.sources > 0) {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    repeat(f.sources.coerceAtMost(8)) {
                        Box(Modifier.size(width = 18.dp, height = 6.dp).clip(RoundedCornerShape(3.dp)).background(c.accent.c300))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text("pulling pieces from ${f.sources} peers at once", color = c.textMuted, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}
