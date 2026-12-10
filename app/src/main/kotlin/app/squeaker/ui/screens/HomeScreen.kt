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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.squeaker.core.model.Presence
import app.squeaker.core.model.TransferStatus
import app.squeaker.ui.components.DesktopActions
import app.squeaker.ui.components.SectionLabel
import app.squeaker.ui.components.SqueakerLogo
import app.squeaker.ui.state.AppController
import app.squeaker.ui.theme.SqueakerTheme

const val REPO_URL = "https://github.com/marcfreir/squeaker"

/**
 * The home (splash) screen: the Squeaker logo, what's going on right now, and where to learn more.
 * Shown at start-up and whenever the logo at the top of the side bar is clicked.
 */
@Composable
fun HomeScreen(
    controller: AppController,
    onOpenChats: () -> Unit,
    onOpenCommunities: () -> Unit,
    onOpenTransfers: () -> Unit,
    onAddContact: () -> Unit,
    onToast: (String) -> Unit,
) {
    val c = SqueakerTheme.colors
    val me by controller.me.collectAsState()
    val contacts by controller.contacts.collectAsState()
    val communities by controller.communities.collectAsState()
    val transfers by controller.transfers.collectAsState()

    Box(Modifier.fillMaxSize().background(c.background), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 820.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 36.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            SqueakerLogo(Modifier.width(340.dp), onDark = c.dark)
            Spacer(Modifier.height(10.dp))
            Text(
                "Private messaging, straight from your computer to your friends'. With the Nudge.",
                color = c.textMuted, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text("Version ${appVersion()}", color = c.textMuted, style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.height(28.dp))

            val online = contacts.count { it.presence != Presence.OFFLINE }
            val invitations = communities.count { it.invited }
            val active = transfers.count { it.status == TransferStatus.ACTIVE }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Tile(Icons.Rounded.Forum, "$online of ${contacts.size}", "friends online", Modifier.weight(1f), onOpenChats)
                Tile(
                    Icons.Rounded.Groups, "${communities.size - invitations}",
                    if (invitations > 0) "communities · $invitations invitation${if (invitations > 1) "s" else ""}" else "communities",
                    Modifier.weight(1f), onOpenCommunities,
                )
                Tile(Icons.Rounded.SwapVert, "$active", "active transfers", Modifier.weight(1f), onOpenTransfers)
            }
            Spacer(Modifier.height(18.dp))

            HomeCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        SectionLabel("Signed in as")
                        Spacer(Modifier.height(4.dp))
                        Text(me.name, color = c.text, style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(2.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                me.squeakId.ifEmpty { me.id }, color = c.textMuted, fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Spacer(Modifier.width(6.dp))
                            Icon(Icons.Rounded.ContentCopy, "Copy", tint = c.accent.c600, modifier = Modifier.size(16.dp).clickable {
                                DesktopActions.copy(me.squeakId.ifEmpty { me.id })
                                onToast("Squeak ID copied")
                            })
                        }
                    }
                    Spacer(Modifier.width(16.dp))
                    PrimaryButton("Invite a friend", icon = Icons.Rounded.PersonAdd, onClick = onAddContact)
                }
            }
            Spacer(Modifier.height(18.dp))

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                HomeCard(Modifier.weight(1f)) {
                    SectionLabel("How Squeaker works")
                    Spacer(Modifier.height(10.dp))
                    Fact(Icons.Rounded.CloudOff, "No servers or accounts. Your computer talks directly to your friends'.")
                    Fact(Icons.Rounded.Lock, "Everything is end-to-end encrypted, and your history is stored only here, in an encrypted database.")
                    Fact(Icons.Rounded.Vibration, "Send a Nudge to shake your friend's window, just like the old days.")
                    Fact(Icons.Rounded.Storage, "Invite codes work for 24 hours. Use a VPN like Tailscale so friends find you even when your network changes.")
                }
                HomeCard(Modifier.weight(1f)) {
                    SectionLabel("New in this version")
                    Spacer(Modifier.height(10.dp))
                    Bullet("Reconnects by itself after sleep, restarts and network changes, plus a Reconnect button.")
                    Bullet("Invite codes show how long they're valid and renew themselves.")
                    Bullet("Community invitations you can accept or decline.")
                    Bullet("Admins, owner transfer, strikes and bans for communities.")
                    Bullet("This home screen: click the logo to come back.")
                }
            }
            Spacer(Modifier.height(18.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                LinkChip(Icons.Rounded.Code, "Source code") { open(REPO_URL, onToast) }
                LinkChip(Icons.Rounded.BugReport, "Report a problem") { open("$REPO_URL/issues", onToast) }
                LinkChip(Icons.Rounded.Gavel, "License: AGPL-3.0") { open("$REPO_URL/blob/main/LICENSE", onToast) }
            }
            Spacer(Modifier.height(14.dp))
            Text("Made with Kotlin and Compose. Free and open source.", color = c.textMuted, style = MaterialTheme.typography.labelSmall)
        }
    }
}

private fun open(url: String, onToast: (String) -> Unit) {
    if (!DesktopActions.browse(url)) {
        DesktopActions.copy(url)
        onToast("Couldn't open a browser, so the link was copied: $url")
    }
}

@Composable
private fun HomeCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val c = SqueakerTheme.colors
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.surface).border(1.dp, c.border, RoundedCornerShape(20.dp)).padding(20.dp),
    ) { content() }
}

@Composable
private fun Tile(icon: ImageVector, value: String, label: String, modifier: Modifier, onClick: () -> Unit) {
    val c = SqueakerTheme.colors
    Row(
        modifier.clip(RoundedCornerShape(18.dp)).background(c.surface).border(1.dp, c.border, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(c.tint), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = c.accent.c600, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column {
            Text(value, color = c.text, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(label, color = c.textMuted, style = MaterialTheme.typography.bodySmall, maxLines = 2)
        }
    }
}

@Composable
private fun Fact(icon: ImageVector, text: String) {
    val c = SqueakerTheme.colors
    Row(Modifier.padding(vertical = 5.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, null, tint = c.accent.c600, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, color = c.text, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun Bullet(text: String) {
    val c = SqueakerTheme.colors
    Row(Modifier.padding(vertical = 4.dp)) {
        Text("•", color = c.accent.c600, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(8.dp))
        Text(text, color = c.text, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun LinkChip(icon: ImageVector, label: String, onClick: () -> Unit) {
    val c = SqueakerTheme.colors
    Row(
        Modifier.clip(RoundedCornerShape(50)).background(c.surfaceAlt).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = c.accent.c600, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, color = c.text, style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.width(4.dp))
        Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, tint = c.textMuted, modifier = Modifier.size(14.dp))
    }
}
