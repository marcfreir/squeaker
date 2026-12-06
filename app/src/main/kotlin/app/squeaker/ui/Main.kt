package app.squeaker.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.squeaker.core.MessengerService
import app.squeaker.core.crypto.Identity
import app.squeaker.core.db.Store
import app.squeaker.core.db.SqueakDB
import app.squeaker.core.db.WrongPassphraseException
import app.squeaker.protocol.Sodium
import app.squeaker.ui.components.BrandArt
import app.squeaker.ui.components.rememberBrand
import app.squeaker.ui.screens.UnlockScreen
import app.squeaker.ui.state.AppController
import app.squeaker.ui.state.DemoController
import app.squeaker.ui.state.LiveController
import app.squeaker.ui.theme.SqueakerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Dimension
import java.io.File
import java.net.BindException

/**
 * Usage:
 *   squeaker                         normal start, data in ~/.squeaker
 *   squeaker --data DIR --port N     run a second profile (e.g. to test two users on one machine)
 *   squeaker --demo                  sample data, no network, no database
 */
fun main(args: Array<String>) {
    fun arg(name: String) = args.indexOf(name).takeIf { it >= 0 }?.let { args.getOrNull(it + 1) }
    val demo = "--demo" in args
    val dataDir = File(arg("--data") ?: File(System.getProperty("user.home"), ".squeaker").path)
    val port = arg("--port")?.toIntOrNull() ?: MessengerService.DEFAULT_PORT

    application {
        val state = rememberWindowState(size = DpSize(1320.dp, 840.dp), position = WindowPosition(Alignment.Center))
        var controller by remember { mutableStateOf<AppController?>(if (demo) DemoController() else null) }
        var service by remember { mutableStateOf<MessengerService?>(null) }

        Window(
            onCloseRequest = {
                service?.stop()
                runCatching { service?.store?.db?.close() }
                exitApplication()
            },
            state = state,
            title = "Squeaker",
            icon = rememberBrand(BrandArt.MARK),
        ) {
            window.minimumSize = Dimension(1100, 700)
            val ctrl = controller
            if (ctrl == null) {
                UnlockFlow(dataDir, port) { c, s -> service = s; controller = c }
            } else {
                AppShell(ctrl, window)
            }
        }
    }
}

@Composable
private fun UnlockFlow(dataDir: File, port: Int, onReady: (AppController, MessengerService) -> Unit) {
    val scope = rememberCoroutineScope()
    val firstRun = remember { !SqueakDB.exists(dataDir) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    SqueakerTheme {
        UnlockScreen(firstRun, error, busy) { name, passphrase ->
            busy = true
            error = null
            scope.launch {
                try {
                    Sodium.init() // libsodium, for the Squeak protocol
                    val (controller, svc) = withContext(Dispatchers.IO) {
                        val db = SqueakDB.open(dataDir, passphrase)
                        try {
                            val store = Store(db)
                            val identity = store.identity() ?: Identity.create(name).also { store.saveIdentity(it) }
                            val svc = MessengerService(store, identity, dataDir, port)
                            svc.start()
                            LiveController(svc, dataDir) to svc
                        } catch (t: Throwable) {
                            db.close()
                            throw t
                        }
                    }
                    onReady(controller, svc)
                } catch (e: WrongPassphraseException) {
                    error = "That passphrase doesn't unlock this database."
                } catch (e: BindException) {
                    error = "Port $port is busy. Is Squeaker already running? Start a second profile with --port and --data."
                } catch (e: Exception) {
                    error = e.message ?: e.toString()
                } finally {
                    passphrase.fill(' ')
                    busy = false
                }
            }
        }
    }
}
