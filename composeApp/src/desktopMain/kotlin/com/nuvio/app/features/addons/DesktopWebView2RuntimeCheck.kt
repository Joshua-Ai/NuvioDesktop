package com.nuvio.app.features.addons

import co.touchlab.kermit.Logger
import com.nuvio.app.core.storage.DesktopStorage
import java.awt.Desktop
import java.net.URI
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import javax.swing.JOptionPane
import javax.swing.SwingUtilities

private val webView2Log = Logger.withTag("DesktopWebView2RuntimeCheck")

private const val WEBVIEW2_DOWNLOAD_URL =
    "https://developer.microsoft.com/en-us/microsoft-edge/webview2/"
private const val WEBVIEW2_WARNING_MARKER = "webview2-runtime-warning-shown"

// Evergreen WebView2 runtime registration (EdgeUpdate client GUID). The
// 32-bit (WOW6432Node) HKLM key is where the per-machine runtime registers
// on 64-bit Windows; HKCU covers per-user installs.
private val WEBVIEW2_REGISTRY_KEYS = listOf(
    "HKLM\\SOFTWARE\\WOW6432Node\\Microsoft\\EdgeUpdate\\Clients\\{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}",
    "HKLM\\SOFTWARE\\Microsoft\\EdgeUpdate\\Clients\\{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}",
    "HKCU\\Software\\Microsoft\\EdgeUpdate\\Clients\\{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}",
)

/**
 * True when a `reg query ... /v pv` dump reports an installed version.
 * The key can linger with pv = 0.0.0.0 after an uninstall. No minimum-
 * version floor: Evergreen runtime versions are Edge versions (131.x),
 * not SDK versions, so the bundled SDK number (1.0.4078.44) is not a
 * comparable floor; a real floor needs on-device verification.
 */
internal fun webView2RuntimeVersionPresent(registryDump: String?): Boolean {
    if (registryDump.isNullOrBlank()) return false
    val version = Regex("""\bpv\s+REG_SZ\s+(\S+)""").find(registryDump)?.groupValues?.get(1)
    return version != null && version != "0.0.0.0"
}

/**
 * The MSI bundles WebView2Loader.dll but not the Evergreen runtime itself
 * (it is normally preinstalled with Edge; debloated machines may lack it).
 * Without it the player-controls overlay silently never appears, so warn
 * once, with a download link, instead of failing invisibly. Runs on the
 * protocol-registration daemon thread; never blocks or fails startup.
 */
internal fun checkWindowsWebView2Runtime() {
    runCatching {
        val installed = WEBVIEW2_REGISTRY_KEYS.any { key ->
            webView2RuntimeVersionPresent(queryRegistryValue(key, "pv"))
        }
        if (installed) return
        val marker = DesktopStorage.rootDir.resolve(WEBVIEW2_WARNING_MARKER)
        if (Files.exists(marker)) return
        webView2Log.w { "WebView2 Evergreen runtime not found; player controls overlay will not work" }
        SwingUtilities.invokeLater {
            runCatching {
                val choice = JOptionPane.showOptionDialog(
                    null,
                    "Nuvio's player controls need the Microsoft Edge WebView2 runtime, " +
                        "which was not found on this PC. Playback still works, but the " +
                        "controls overlay will not appear until it is installed.",
                    "WebView2 runtime missing",
                    JOptionPane.DEFAULT_OPTION,
                    JOptionPane.WARNING_MESSAGE,
                    null,
                    arrayOf("Open download page", "Dismiss"),
                    "Open download page",
                )
                // Marker only after the dialog was actually shown and
                // answered: writing it first meant a failed/killed dialog
                // suppressed the warning forever.
                runCatching {
                    Files.createDirectories(marker.parent)
                    Files.write(marker, byteArrayOf())
                }
                if (choice == 0 && Desktop.isDesktopSupported()) {
                    Desktop.getDesktop().browse(URI(WEBVIEW2_DOWNLOAD_URL))
                }
            }.onFailure { webView2Log.w(it) { "WebView2 runtime warning dialog failed" } }
        }
    }.onFailure { webView2Log.w(it) { "WebView2 runtime check failed" } }
}

private fun queryRegistryValue(key: String, value: String): String? = runCatching {
    val process = ProcessBuilder(listOf("reg", "query", key, "/v", value))
        .redirectErrorStream(true)
        .start()
    // Drain on a side thread so waitFor's timeout can actually fire; a
    // blocking readText() first made the timeout dead code.
    var output = ""
    val reader = Thread {
        output = runCatching { process.inputStream.bufferedReader().readText() }
            .getOrDefault("")
    }.apply { isDaemon = true; start() }
    if (!process.waitFor(10, TimeUnit.SECONDS)) {
        process.destroyForcibly()
        reader.join(1_000)
        return@runCatching null
    }
    reader.join(1_000)
    output.takeIf { process.exitValue() == 0 }
}.getOrNull()
