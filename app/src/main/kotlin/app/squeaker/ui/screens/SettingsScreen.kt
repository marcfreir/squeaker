package app.squeaker.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.squeaker.ui.components.SectionLabel
import app.squeaker.ui.components.formatBytes
import app.squeaker.ui.nudge.Nudge
import app.squeaker.ui.state.AppController
import app.squeaker.ui.theme.Accent
import app.squeaker.ui.theme.SqueakerTheme
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

@Composable
fun SettingsScreen(controller: AppController, onChangePassphrase: () -> Unit, onToast: (String) -> Unit) {
    val c = SqueakerTheme.colors
    val s by controller.settings.collectAsState()
    val me by controller.me.collectAsState()
    var db by remember { mutableStateOf(controller.dbInfo()) }

    Column(Modifier.fillMaxSize().background(c.background).verticalScroll(rememberScrollState()).padding(32.dp)) {
        Text("Settings", color = c.text, style = MaterialTheme.typography.headlineMedium)
        Text("Everything here stays on this device.", color = c.textMuted, style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(22.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                SettingsCard("Your profile picture", Icons.Rounded.AccountCircle) {
                    ProfilePicturePicker(me.name, me.id, controller, onToast)
                }
                SettingsCard("Your identity", Icons.Rounded.VpnKey) {
                    Text("Share your invite code with friends so they can add you. It holds your public keys and current addresses, signed by you, and works for 24 hours.",
                        color = c.textMuted, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(10.dp))
                    app.squeaker.ui.components.InviteCodeBox(controller, onToast, compact = true)
                    Spacer(Modifier.height(10.dp))
                    KeyValue("Squeak ID", me.squeakId.ifEmpty { me.id })
                    KeyValue("Keys", "X25519 + Ed25519 (generated on this device)")
                }
                SettingsCard("Privacy & Nudges", Icons.Rounded.Shield) {
                    Toggle("Send read receipts", "Let people see when you've read their messages", s.readReceipts) { controller.updateSetting("read_receipts", it) }
                    Toggle("Allow Nudges", "Let contacts shake your window. Nudges are muted while you're Busy", s.allowNudges) { controller.updateSetting("allow_nudges", it) }
                    Toggle("Nudge sound", "Play a sound when a Nudge arrives", s.nudgeSound) { controller.updateSetting("nudge_sound", it) }
                    NudgeSoundPicker(s.nudgeSoundName, s.nudgeSoundFile, enabled = s.nudgeSound, controller, onToast)
                }
                SettingsCard("Network", Icons.Rounded.Wifi) {
                    Toggle("Discoverable on local network", "Announce your signed card on this Wi-Fi so nearby friends can add you", s.lanDiscovery) {
                        controller.updateSetting("lan_discovery", it)
                    }
                    KeyValue("Listening port", "TCP ${s.port}")
                    KeyValue("Reachable at", s.endpoints.joinToString("  ·  ").ifEmpty { "—" })
                    Text("To chat across the internet, forward this port on your router, or use a VPN like WireGuard or Tailscale between friends. " +
                        "Tailscale gives each computer an address that never changes, so contacts find each other even after Wi-Fi changes or a restart.",
                        color = c.textMuted, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(10.dp))
                    Toggle(
                        "Keep running when the window is closed",
                        "Squeaker stays in the tray (near the clock), so messages and files waiting for friends still go out when they come online",
                        s.keepRunning,
                    ) { controller.updateSetting("keep_running", it) }
                    Toggle(
                        "Show the console",
                        "A terminal-style tab with live connection, message and file activity (never contents) and commands like ping and probe",
                        s.showConsole,
                    ) { controller.updateSetting("show_console", it) }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        GhostButton("Reconnect now", Modifier.weight(1f)) {
                            controller.reconnect()
                            onToast("Reconnecting…")
                        }
                        GhostButton("Copy connection report", Modifier.weight(1f)) {
                            app.squeaker.ui.components.DesktopActions.copy(controller.connectionReport())
                            onToast("Report copied. Paste it in a message to whoever helps you (it has names, addresses and versions, no messages).")
                        }
                    }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                SettingsCard("Local database · SqueakDB", Icons.Rounded.Storage) {
                    Text("Squeaker's own encrypted, append-only database. No SQLite, no cloud. Every record is sealed with AES-256-GCM using a key derived from your passphrase.",
                        color = c.textMuted, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        MiniStat("Size", formatBytes(db.fileBytes), Modifier.weight(1f))
                        MiniStat("Live keys", "%,d".format(db.liveKeys), Modifier.weight(1f))
                        MiniStat("Reclaimable", "${if (db.records == 0L) 0 else db.deadRecords * 100 / db.records}%", Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(14.dp))
                    val max = (db.collections.values.maxOrNull() ?: 1).coerceAtLeast(1)
                    db.collections.forEach { (name, count) ->
                        Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(name, color = c.text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(120.dp))
                            ProgressBar(count.toFloat() / max, Modifier.weight(1f), height = 6)
                            Text("%,d".format(count), color = c.textMuted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.width(56.dp).padding(start = 10.dp))
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    KeyValue("File", db.path)
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        GhostButton("Compact", Modifier.weight(1f), icon = Icons.Rounded.CleaningServices) {
                            controller.compactDb(); db = controller.dbInfo(); onToast("Database compacted")
                        }
                        GhostButton("Passphrase", Modifier.weight(1f), icon = Icons.Rounded.VpnKey, onClick = onChangePassphrase)
                        GhostButton("Backup", Modifier.weight(1f), icon = Icons.Rounded.Backup) {
                            val dialog = java.awt.FileDialog(null as java.awt.Frame?, "Save encrypted backup", java.awt.FileDialog.SAVE)
                            dialog.file = "squeaker-backup.sdb"
                            dialog.isVisible = true
                            if (dialog.file != null) {
                                controller.backupDb(java.io.File(dialog.directory, dialog.file)); onToast("Encrypted backup saved")
                            }
                        }
                    }
                }
                SettingsCard("Appearance", Icons.Rounded.Palette) {
                    Text("Accent color", color = c.text, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Accent.entries.forEach { a ->
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(
                                    Modifier.size(40.dp).clip(CircleShape).background(Brush.linearGradient(listOf(a.c500, a.c700)))
                                        .clickable { controller.setAccent(a.name) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (s.accent == a.name) Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.size(20.dp))
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(a.label + if (a == Accent.SQUEAKER) " (default)" else "", color = c.textMuted, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Toggle("Dark mode", "Deep purple night theme", s.darkMode) { controller.updateSetting("dark_mode", it) }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
        Text(
            "Squeaker ${appVersion()} · beta · free software under the AGPL-3.0",
            color = c.textMuted, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
    }
}

@Composable
private fun SettingsCard(title: String, icon: ImageVector, content: @Composable () -> Unit) {
    val c = SqueakerTheme.colors
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.surface).border(1.dp, c.border, RoundedCornerShape(20.dp)).padding(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(34.dp).clip(RoundedCornerShape(10.dp)).background(c.tint), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = c.accent.c600, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(12.dp))
            Text(title, color = c.text, style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.height(14.dp))
        content()
    }
}

@Composable
private fun Toggle(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val c = SqueakerTheme.colors
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = c.text, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, color = c.textMuted, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked, onChange,
            colors = SwitchDefaults.colors(checkedTrackColor = c.primary, checkedThumbColor = Color.White, uncheckedTrackColor = c.surfaceAlt),
        )
    }
}

@Composable
private fun KeyValue(key: String, value: String) {
    val c = SqueakerTheme.colors
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(key, color = c.textMuted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(110.dp))
        Text(value, color = c.text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun MiniStat(label: String, value: String, modifier: Modifier) {
    val c = SqueakerTheme.colors
    Column(modifier.clip(RoundedCornerShape(14.dp)).background(c.surfaceAlt).padding(12.dp)) {
        Text(value, color = c.text, style = MaterialTheme.typography.titleMedium)
        SectionLabel(label)
    }
}

/** Pick the sound that plays when someone nudges you: the classic buzz or any WAV/MP3/OGG/FLAC/AIFF file. */
@Composable
private fun NudgeSoundPicker(name: String?, path: String?, enabled: Boolean, controller: AppController, onToast: (String) -> Unit) {
    val c = SqueakerTheme.colors
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp).clip(RoundedCornerShape(12.dp)).background(c.surfaceAlt).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.MusicNote, null, tint = if (enabled) c.accent.c600 else c.textMuted, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(name ?: "Classic buzz", color = c.text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("WAV, MP3, OGG, FLAC or AIFF · plays up to 4 s", color = c.textMuted, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.width(8.dp))
        GhostButton("Choose…") {
            val dialog = java.awt.FileDialog(null as java.awt.Frame?, "Choose a Nudge sound", java.awt.FileDialog.LOAD)
            dialog.setFilenameFilter { _, n -> n.substringAfterLast('.', "").lowercase() in Nudge.SOUND_EXTENSIONS }
            dialog.isVisible = true
            val picked = dialog.file?.let { java.io.File(dialog.directory, it) }
            if (picked != null) {
                val error = controller.setNudgeSound(picked)
                if (error != null) onToast(error) else { onToast("Nudge sound set to ${picked.name}"); Nudge.buzz(controller.settings.value.nudgeSoundFile) }
            }
        }
        Spacer(Modifier.width(6.dp))
        GhostButton("Test") { Nudge.buzz(path) }
        if (name != null) {
            Spacer(Modifier.width(6.dp))
            GhostButton("Classic") { controller.setNudgeSound(null); onToast("Back to the classic buzz") }
        }
    }
}

/** Installed builds get their version from jpackage; runs from Gradle say so. */
fun appVersion(): String = System.getProperty("jpackage.app-version") ?: "development build"

@Composable
private fun ProfilePicturePicker(name: String, id: String, controller: AppController, onToast: (String) -> Unit) {
    val c = SqueakerTheme.colors
    val avatars by controller.avatars.collectAsState()
    val has = avatars.containsKey(id)
    Row(verticalAlignment = Alignment.CenterVertically) {
        app.squeaker.ui.components.Avatar(name, 72.dp, seed = id)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text("Contacts see it next to your name. It's sent only to your contacts and community members.",
                color = c.textMuted, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PrimaryButton(if (has) "Change picture" else "Choose a picture") {
                    val dialog = java.awt.FileDialog(null as java.awt.Frame?, "Choose a profile picture", java.awt.FileDialog.LOAD)
                    dialog.setFilenameFilter { _, n -> n.substringAfterLast('.').lowercase() in app.squeaker.core.media.AvatarImage.EXTENSIONS }
                    dialog.isVisible = true
                    val file = dialog.file?.let { java.io.File(dialog.directory, it) } ?: return@PrimaryButton
                    onToast(controller.setMyAvatar(file) ?: "Profile picture updated")
                }
                if (has) GhostButton("Remove") { onToast(controller.setMyAvatar(null) ?: "Profile picture removed") }
            }
        }
    }
}
