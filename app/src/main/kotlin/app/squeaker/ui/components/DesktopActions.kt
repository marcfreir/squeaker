package app.squeaker.ui.components

import java.awt.Desktop
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File

/** Small bridges to the operating system: clipboard, opening files, showing them in the file manager. */
object DesktopActions {
    private val os = System.getProperty("os.name").lowercase()
    private val isMac = "mac" in os
    private val isWindows = "win" in os

    fun copy(text: String) {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
    }

    /** Opens a file with its default app (image viewer, PDF reader…). Returns false if it couldn't. */
    fun open(path: String): Boolean {
        val file = File(path)
        if (!file.exists()) return false
        return runCatching {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(file)
            } else {
                launch(listOf(if (isMac) "open" else "xdg-open", file.absolutePath))
            }
            true
        }.getOrElse { runCatching { launch(listOf("xdg-open", file.absolutePath)); true }.getOrDefault(false) }
    }

    /** Opens the folder containing the file, with the file selected where the OS supports it. */
    fun showInFolder(path: String): Boolean {
        val file = File(path)
        if (!file.exists()) return false
        return runCatching {
            when {
                isMac -> launch(listOf("open", "-R", file.absolutePath))
                isWindows -> launch(listOf("explorer.exe", "/select,", file.absolutePath))
                else -> launch(listOf("xdg-open", file.parentFile.absolutePath))
            }
            true
        }.getOrDefault(false)
    }

    /** Opens a web page in the default browser. */
    fun browse(url: String): Boolean = runCatching {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            Desktop.getDesktop().browse(java.net.URI(url))
        } else {
            launch(listOf(if (isMac) "open" else if (isWindows) "explorer.exe" else "xdg-open", url))
        }
        true
    }.getOrDefault(false)

    private fun launch(command: List<String>) {
        ProcessBuilder(command).redirectErrorStream(true).start()
    }
}
