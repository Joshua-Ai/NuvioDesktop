package com.nuvio.app.features.addons

import co.touchlab.kermit.Logger
import java.io.File
import java.util.concurrent.TimeUnit

private val log = Logger.withTag("DesktopProtocolRegistration")

internal val desktopUrlSchemes = listOf("nuvio", "stremio")
internal const val LINUX_URL_HANDLER_DESKTOP_FILE = "nuvio-url-handler.desktop"

/**
 * Registers the `nuvio://` and `stremio://` URL schemes on Windows and Linux
 * (macOS declares them in Info.plist), so a browser "Install" button on an
 * addon site can hand the manifest URL to the already-existing deep-link
 * handler in Main.kt.
 *
 * Done at runtime, per-user (HKCU / ~/.local/share/applications), because the
 * jpackage MSI/.deb/.rpm/AppImage installers have no URL-protocol association
 * knob, and this also covers portable/AppImage installs. Runs on a daemon
 * thread and never blocks or fails startup.
 *
 * `stremio://` is only claimed when no other app handles it (or we already
 * do): silently stealing it from an installed Stremio on every launch would
 * also undo a user's later manual reassignment. `nuvio://` is always ours.
 */
fun registerDesktopUrlProtocols() {
    val os = System.getProperty("os.name").orEmpty().lowercase()
    if (!os.contains("windows") && !os.contains("linux")) return
    Thread {
        runCatching {
            val executable = packagedExecutablePath() ?: return@runCatching
            if (os.contains("windows")) {
                checkWindowsWebView2Runtime()
                registerWindowsProtocols(executable)
            } else {
                registerLinuxProtocols(executable)
            }
        }.onFailure { log.w(it) { "URL protocol registration failed" } }
    }.apply {
        isDaemon = true
        name = "nuvio-protocol-registration"
        start()
    }
}

/** The packaged launcher, or null in dev runs where the process is plain java. */
internal fun packagedExecutablePath(
    command: String? = ProcessHandle.current().info().command().orElse(null),
    appImage: String? = System.getenv("APPIMAGE"),
): String? {
    // AppImage mounts at an ephemeral path; the .AppImage file itself is the
    // stable thing to re-invoke.
    appImage?.takeIf { it.isNotBlank() }?.let { return it }
    val path = command?.takeIf { it.isNotBlank() } ?: return null
    // Split on both separators: File.name only honours the host separator,
    // so a Windows path (C:\jdk\bin\javaw.exe) parsed on Linux/macOS
    // would keep the whole string and slip past the dev-process check.
    val name = path.trimEnd('/', '\\')
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .lowercase()
    if (name == "java" || name == "java.exe" || name == "javaw.exe") return null
    return path
}

internal fun shouldClaimScheme(scheme: String, existingHandler: String?, executable: String): Boolean =
    scheme == "nuvio" ||
        existingHandler.isNullOrBlank() ||
        existingHandler.contains(executable, ignoreCase = true)

/**
 * True when a recursive `reg query` dump already holds exactly the values
 * [registerWindowsProtocols] would write, so a launch can skip spawning
 * eight `reg add` processes for unchanged registration. A legacy unquoted
 * DefaultIcon does not match and gets rewritten quoted.
 */
internal fun windowsProtocolRegistrationCurrent(registryDump: String?, executable: String): Boolean {
    if (registryDump.isNullOrBlank()) return false
    // "URL Protocol" is the value that marks the scheme as a protocol
    // handler; without checking it, deleting just that value left browser
    // links broken while registration looked current.
    return registryDump.contains("URL:Nuvio Protocol") &&
        registryDump.contains("URL Protocol") &&
        registryDump.contains("\"$executable\",0") &&
        registryDump.contains("\"$executable\" \"%1\"")
}

private fun registerWindowsProtocols(executable: String) {
    desktopUrlSchemes.forEach { scheme ->
        val key = "HKCU\\Software\\Classes\\$scheme"
        val existing = runCommand(listOf("reg", "query", "$key\\shell\\open\\command", "/ve"))
        if (!shouldClaimScheme(scheme, existing, executable)) {
            log.i { "$scheme:// already handled by another app; leaving it alone" }
            return@forEach
        }
        if (windowsProtocolRegistrationCurrent(runCommand(listOf("reg", "query", key, "/s")), executable)) {
            return@forEach
        }
        runCommand(listOf("reg", "add", key, "/ve", "/d", "URL:Nuvio Protocol", "/f"))
        runCommand(listOf("reg", "add", key, "/v", "URL Protocol", "/d", "", "/f"))
        // Quoted: an install path with spaces otherwise misparses as icon file.
        runCommand(listOf("reg", "add", "$key\\DefaultIcon", "/ve", "/d", "\"$executable\",0", "/f"))
        runCommand(
            listOf("reg", "add", "$key\\shell\\open\\command", "/ve", "/d", "\"$executable\" \"%1\"", "/f"),
        )
    }
}

internal fun linuxUrlHandlerDesktopEntry(executable: String): String {
    val quoted = "\"" + executable
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("`", "\\`")
        .replace("$", "\\$") + "\""
    return """
        [Desktop Entry]
        Type=Application
        Name=Nuvio
        Exec=$quoted %u
        Terminal=false
        NoDisplay=true
        MimeType=${desktopUrlSchemes.joinToString(";") { "x-scheme-handler/$it" }};
        Categories=AudioVideo;
    """.trimIndent() + "\n"
}

private fun registerLinuxProtocols(executable: String) {
    val applicationsDir = File(
        System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
            ?: File(System.getProperty("user.home"), ".local/share").path,
        "applications",
    )
    if (!applicationsDir.isDirectory && !applicationsDir.mkdirs()) return
    val desktopFile = File(applicationsDir, LINUX_URL_HANDLER_DESKTOP_FILE)
    val entry = linuxUrlHandlerDesktopEntry(executable)
    val changed = runCatching { desktopFile.readText() }.getOrNull() != entry
    if (changed) {
        desktopFile.writeText(entry)
        runCommand(listOf("update-desktop-database", applicationsDir.path))
    }
    desktopUrlSchemes.forEach { scheme ->
        val mime = "x-scheme-handler/$scheme"
        val existing = runCommand(listOf("xdg-mime", "query", "default", mime))?.trim()
        if (!shouldClaimScheme(scheme, existing, LINUX_URL_HANDLER_DESKTOP_FILE)) {
            log.i { "$scheme:// already handled by $existing; leaving it alone" }
            return@forEach
        }
        runCommand(listOf("xdg-mime", "default", LINUX_URL_HANDLER_DESKTOP_FILE, mime))
    }
}

/**
 * Runs a short registration helper; returns stdout on success, null
 * otherwise. Output is drained on a side thread so the 10 s timeout is
 * actually enforced: reading stdout to EOF first (the old shape) blocked
 * forever on a hung helper and the timeout never fired.
 */
private fun runCommand(command: List<String>): String? = runCatching {
    val process = ProcessBuilder(command)
        .redirectErrorStream(true)
        .start()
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
