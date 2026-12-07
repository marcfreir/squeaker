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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squeaker.ui.components.SqueakerLogo
import app.squeaker.ui.components.SqueakerMarkTile
import app.squeaker.ui.components.onEnter
import app.squeaker.ui.theme.SqueakerTheme

/**
 * First screen. Creates the local encrypted vault on first run, or unlocks it.
 * There is no account and no sign-up: your identity is a key pair made on this device.
 */
@Composable
fun UnlockScreen(firstRun: Boolean, error: String?, busy: Boolean, onSubmit: (name: String, passphrase: CharArray) -> Unit) {
    val c = SqueakerTheme.colors
    var name by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    val canSubmit = !busy && pass.length >= 8 && (!firstRun || (name.isNotBlank() && pass == confirm))
    val submit = { if (canSubmit) onSubmit(name.trim(), pass.toCharArray()) }

    Box(
        Modifier.fillMaxSize().background(Brush.linearGradient(listOf(Color(0xFF1E0B3D), c.accent.c900, c.accent.c700, c.accent.c500))),
        contentAlignment = Alignment.Center,
    ) {
        // soft glowing blobs
        Box(Modifier.size(420.dp).offset((-380).dp, (-220).dp).blur(120.dp).clip(CircleShape).background(Color(0xFFE879F9).copy(alpha = 0.35f)))
        Box(Modifier.size(360.dp).offset(420.dp, 240.dp).blur(120.dp).clip(CircleShape).background(Color(0xFF818CF8).copy(alpha = 0.35f)))

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(64.dp)) {
            Column(Modifier.width(400.dp)) {
                SqueakerLogo(Modifier.width(330.dp), onDark = true)
                Spacer(Modifier.height(18.dp))
                Text("Chat, share and squeak. On your devices, not someone's server.", color = Color.White.copy(alpha = 0.85f), fontSize = 19.sp)
                Spacer(Modifier.height(28.dp))
                Feature(Icons.Rounded.CloudOff, "No servers, no accounts, no phone number")
                Feature(Icons.Rounded.Lock, "End-to-end encrypted, peer to peer")
                Feature(Icons.Rounded.Storage, "Your own encrypted database, on this device only")
                Feature(Icons.Rounded.Vibration, "And yes… the Nudge is back")
            }
            Column(
                Modifier.width(380.dp).clip(RoundedCornerShape(26.dp)).background(Color.White.copy(alpha = 0.12f))
                    .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(26.dp)).padding(28.dp),
            ) {
                Text(if (firstRun) "Create your vault" else "Welcome back", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (firstRun) "Pick a passphrase. It encrypts everything on disk and is never stored. If you lose it, nobody can recover your data, including us."
                    else "Enter your passphrase to decrypt your local database.",
                    color = Color.White.copy(alpha = 0.78f), style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(20.dp))
                if (firstRun) {
                    GlassField(name, { name = it }, "Display name", Icons.Rounded.Person, secret = false, onEnter = submit)
                    Spacer(Modifier.height(10.dp))
                }
                GlassField(pass, { pass = it }, "Passphrase (8+ characters)", Icons.Rounded.Lock, secret = true, onEnter = submit)
                if (firstRun) {
                    Spacer(Modifier.height(10.dp))
                    GlassField(confirm, { confirm = it }, "Repeat passphrase", Icons.Rounded.Lock, secret = true, onEnter = submit)
                }
                if (error != null) {
                    Spacer(Modifier.height(10.dp))
                    Text(error, color = Color(0xFFFECACA), style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(20.dp))
                Box(
                    Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(14.dp))
                        .background(if (canSubmit) Color.White else Color.White.copy(alpha = 0.4f))
                        .clickable(enabled = canSubmit) { submit() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        when { busy -> "Deriving keys…"; firstRun -> "Create vault"; else -> "Unlock" },
                        color = c.accent.c700, fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

/** The small square app mark (the Squeaker bat). */
@Composable
fun Logo(size: Int) = SqueakerMarkTile(size.dp)

@Composable
private fun Feature(icon: ImageVector, text: String) {
    Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(32.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(17.dp))
        }
        Spacer(Modifier.width(12.dp))
        Text(text, color = Color.White.copy(alpha = 0.92f), fontSize = 15.sp)
    }
}

@Composable
private fun GlassField(value: String, onChange: (String) -> Unit, hint: String, icon: ImageVector, secret: Boolean, onEnter: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Color.White.copy(alpha = 0.14f))
            .border(1.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = Color.White.copy(alpha = 0.8f), modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Text(hint, color = Color.White.copy(alpha = 0.6f), style = MaterialTheme.typography.bodyMedium)
            BasicTextField(
                value, onChange, singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = Color.White),
                cursorBrush = SolidColor(Color.White),
                visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                modifier = Modifier.fillMaxWidth().onEnter(onEnter),
            )
        }
    }
}
