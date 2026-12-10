package app.squeaker.ui.screenshots

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import app.squeaker.ui.AppShell
import app.squeaker.ui.Overlay
import app.squeaker.ui.Tab
import app.squeaker.ui.screens.UnlockScreen
import app.squeaker.ui.state.DemoController
import app.squeaker.ui.theme.SqueakerTheme
import org.jetbrains.skia.EncodedImageFormat
import java.io.File

/**
 * Renders every screen with demo data straight to PNG, without opening a window.
 * Run with: ./gradlew :app:screenshots   (output: app/build/screenshots)
 */
@OptIn(ExperimentalComposeUiApi::class)
fun main(args: Array<String>) {
    val out = File(args.firstOrNull() ?: "screenshots").apply { mkdirs() }
    val scale = 2f // retina-quality images

    fun shot(name: String, width: Int = 1320, height: Int = 840, content: @Composable () -> Unit) {
        val scene = ImageComposeScene((width * scale).toInt(), (height * scale).toInt(), Density(scale), content = content)
        try {
            scene.render(0)
            val image = scene.render(600_000_000) // let entry animations settle
            File(out, "$name.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
            println("wrote ${File(out, "$name.png").absolutePath}")
        } finally {
            scene.close()
        }
    }

    shot("00-home") { AppShell(DemoController(), null, Tab.HOME) }
    shot("01-create-vault") { SqueakerTheme { UnlockScreen(firstRun = true, error = null, busy = false) { _, _ -> } } }
    shot("02-chat-nudge") { AppShell(DemoController(), null, Tab.CHATS, initialChat = "jimmy", initialNudgeBanner = "Jimmy Supremo just sent you a Nudge!") }
    shot("03-file-transfer-chat") { AppShell(DemoController(), null, Tab.CHATS, initialChat = "john") }
    shot("04-communities") { AppShell(DemoController(), null, Tab.COMMUNITIES, initialCommunity = "c1") }
    shot("04b-community-invitation") { AppShell(DemoController(), null, Tab.COMMUNITIES, initialCommunity = "c4") }
    shot("05-transfers") { AppShell(DemoController(), null, Tab.TRANSFERS) }
    shot("06-settings-database") { AppShell(DemoController(), null, Tab.SETTINGS) }
    shot("06b-console") { AppShell(DemoController(), null, Tab.CONSOLE) }
    shot("07-safety-number") { AppShell(DemoController(), null, Tab.CHATS, initialChat = "sophie", initialOverlay = Overlay.Safety("sophie")) }
    shot("08-dark-mode") {
        AppShell(DemoController().apply { updateSetting("dark_mode", true) }, null, Tab.CHATS, initialChat = "jimmy")
    }
}
