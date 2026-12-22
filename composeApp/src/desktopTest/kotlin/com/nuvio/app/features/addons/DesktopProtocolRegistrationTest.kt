package com.nuvio.app.features.addons

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopProtocolRegistrationTest {
    @Test
    fun stremioSchemeIsNotStolenFromAnotherApp() {
        assertFalse(shouldClaimScheme("stremio", "\"C:\\Stremio\\Stremio.exe\" \"%1\"", "C:\\Nuvio\\Nuvio.exe"))
        assertTrue(shouldClaimScheme("stremio", null, "C:\\Nuvio\\Nuvio.exe"))
        assertTrue(shouldClaimScheme("stremio", "  ", "C:\\Nuvio\\Nuvio.exe"))
        assertTrue(shouldClaimScheme("stremio", "\"c:\\nuvio\\nuvio.exe\" \"%1\"", "C:\\Nuvio\\Nuvio.exe"))
    }

    @Test
    fun nuvioSchemeIsAlwaysClaimed() {
        assertTrue(shouldClaimScheme("nuvio", "\"C:\\Other\\Other.exe\" \"%1\"", "C:\\Nuvio\\Nuvio.exe"))
    }

    @Test
    fun devJavaProcessIsNotRegistered() {
        assertNull(packagedExecutablePath(command = "/usr/lib/jvm/bin/java", appImage = null))
        assertNull(packagedExecutablePath(command = "C:\\jdk\\bin\\javaw.exe", appImage = null))
        assertEquals("/opt/nuvio/bin/Nuvio", packagedExecutablePath("/opt/nuvio/bin/Nuvio", null))
        assertEquals(
            "/home/user/Nuvio.AppImage",
            packagedExecutablePath("/tmp/.mount_Nuvio/AppRun", "/home/user/Nuvio.AppImage"),
        )
    }

    @Test
    fun currentWindowsRegistrationIsRecognized() {
        val exe = "C:\\Program Files\\Nuvio\\Nuvio.exe"
        // Raw string: single backslashes, exactly as `reg query /s` prints.
        val dump = """
            HKEY_CURRENT_USER\Software\Classes\nuvio
                (Default)    REG_SZ    URL:Nuvio Protocol
                URL Protocol    REG_SZ
            HKEY_CURRENT_USER\Software\Classes\nuvio\DefaultIcon
                (Default)    REG_SZ    "$exe",0
            HKEY_CURRENT_USER\Software\Classes\nuvio\shell\open\command
                (Default)    REG_SZ    "$exe" "%1"
        """.trimIndent()
        assertTrue(windowsProtocolRegistrationCurrent(dump, exe))
        // Legacy unquoted DefaultIcon must be rewritten, not skipped.
        assertFalse(windowsProtocolRegistrationCurrent(dump.replace("\"$exe\",0", "$exe,0"), exe))
        assertFalse(windowsProtocolRegistrationCurrent(null, exe))
        // Missing "URL Protocol" value: scheme is not a handler, rewrite.
        assertFalse(
            windowsProtocolRegistrationCurrent(
                dump.replace("URL Protocol    REG_SZ", ""),
                exe,
            ),
        )
        assertFalse(windowsProtocolRegistrationCurrent(dump, "C:\\Other\\Nuvio.exe"))
    }

    @Test
    fun webView2RuntimeVersionDetection() {
        assertTrue(
            webView2RuntimeVersionPresent(
                "    pv    REG_SZ    131.0.2903.86",
            ),
        )
        assertFalse(webView2RuntimeVersionPresent("    pv    REG_SZ    0.0.0.0"))
        assertFalse(webView2RuntimeVersionPresent(null))
        assertFalse(webView2RuntimeVersionPresent("ERROR: The system was unable to find the specified registry key"))
    }

    @Test
    fun linuxDesktopEntryDeclaresBothSchemes() {
        val entry = linuxUrlHandlerDesktopEntry("/opt/my apps/Nuvio")
        assertTrue(entry.contains("Exec=\"/opt/my apps/Nuvio\" %u"))
        assertTrue(entry.contains("MimeType=x-scheme-handler/nuvio;x-scheme-handler/stremio;"))
    }
}
