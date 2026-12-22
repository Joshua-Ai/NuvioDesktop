package com.nuvio.app.features.updater

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AppUpdateAssetSelectionTest {
    @Test
    fun `selects current architecture installer before other installer assets`() {
        val selected = selectBestUpdateAsset(
            assets = listOf(
                asset("Nuvio-0.2.0-windows-arm64.msi"),
                asset("Nuvio-0.2.0-windows-x64.msi"),
                asset("Nuvio-0.2.0.exe"),
            ),
            selector = AppUpdateAssetSelector(
                fileExtensions = listOf(".msi", ".exe"),
                preferredNameFragments = listOf("x64", "windows"),
                fallbackNameFragments = listOf("universal", "all"),
            ),
        )

        assertEquals("Nuvio-0.2.0-windows-x64.msi", selected?.name)
    }

    @Test
    fun `ignores unrelated octet stream assets when desktop selector has no content types`() {
        val selected = selectBestUpdateAsset(
            assets = listOf(
                asset("checksums.txt", contentType = "application/octet-stream"),
                asset("Nuvio-0.2.0-windows-x64.zip", contentType = "application/octet-stream"),
                asset("Nuvio-0.2.0-windows-x64.msi", contentType = "application/octet-stream"),
            ),
            selector = AppUpdateAssetSelector(
                fileExtensions = listOf(".msi", ".exe"),
                preferredNameFragments = listOf("x64"),
            ),
        )

        assertEquals("Nuvio-0.2.0-windows-x64.msi", selected?.name)
    }

    @Test
    fun `falls back to universal installer when architecture is not present`() {
        val selected = selectBestUpdateAsset(
            assets = listOf(
                asset("Nuvio-0.2.0-universal.msi"),
                asset("Nuvio-0.2.0-arm64.msi"),
            ),
            selector = AppUpdateAssetSelector(
                fileExtensions = listOf(".msi"),
                preferredNameFragments = listOf("x64"),
                fallbackNameFragments = listOf("universal"),
            ),
        )

        assertEquals("Nuvio-0.2.0-universal.msi", selected?.name)
    }

    @Test
    fun `supports android apk content type when extension is missing`() {
        val selected = selectBestUpdateAsset(
            assets = listOf(
                asset("Nuvio-arm64", contentType = "application/vnd.android.package-archive"),
                asset("Nuvio-x86", contentType = "application/vnd.android.package-archive"),
            ),
            selector = AppUpdateAssetSelector(
                fileExtensions = listOf(".apk"),
                contentTypes = listOf("application/vnd.android.package-archive"),
                preferredNameFragments = listOf("x86"),
            ),
        )

        assertEquals("Nuvio-x86", selected?.name)
    }

    @Test
    fun `returns null when no asset matches the selector`() {
        val selected = selectBestUpdateAsset(
            assets = listOf(
                asset("Nuvio-0.2.0-windows-x64.zip"),
                asset("checksums.txt"),
            ),
            selector = AppUpdateAssetSelector(fileExtensions = listOf(".msi", ".exe")),
        )

        assertNull(selected)
    }

    @Test
    fun `fragment matching is token bounded`() {
        // "all" must not match "installer"; "win" must not match "darwin".
        val selected = selectBestUpdateAsset(
            assets = listOf(
                asset("Nuvio-installer.msi"),
                asset("Nuvio-all.msi"),
            ),
            selector = AppUpdateAssetSelector(
                fileExtensions = listOf(".msi"),
                fallbackNameFragments = listOf("all"),
            ),
        )
        assertEquals("Nuvio-all.msi", selected?.name)

        val windows = selectBestUpdateAsset(
            assets = listOf(
                asset("Nuvio-darwin-x64.exe"),
                asset("Nuvio-win-x64.exe"),
            ),
            selector = AppUpdateAssetSelector(
                fileExtensions = listOf(".exe"),
                preferredNameFragments = listOf("win"),
            ),
        )
        assertEquals("Nuvio-win-x64.exe", windows?.name)
    }

    @Test
    fun `extension priority beats api order for equal fragments`() {
        val selected = selectBestUpdateAsset(
            assets = listOf(
                asset("Nuvio-windows-x64.exe"),
                asset("Nuvio-windows-x64.msi"),
            ),
            selector = AppUpdateAssetSelector(
                fileExtensions = listOf(".msi", ".exe"),
                preferredNameFragments = listOf("x64", "windows"),
            ),
        )
        assertEquals("Nuvio-windows-x64.msi", selected?.name)
    }

    @Test
    fun `wrong os and wrong arch assets are excluded even when sole candidate`() {
        val windowsX64 = AppUpdateAssetSelector(
            fileExtensions = listOf(".msi"),
            preferredNameFragments = listOf("x64", "x86_64", "amd64"),
            fallbackNameFragments = listOf("windows", "win", "universal", "all"),
            excludedNameFragments = listOf("linux", "macos", "mac", "darwin"),
            excludedArchNameFragments = listOf("arm64", "aarch64", "x86", "i386", "i686"),
        )
        // Arch token must not let a Linux installer beat a Windows one.
        assertEquals(
            "Nuvio-windows-universal.msi",
            selectBestUpdateAsset(
                listOf(asset("Nuvio-linux-x64.msi"), asset("Nuvio-windows-universal.msi")),
                windowsX64,
            )?.name,
        )
        assertNull(selectBestUpdateAsset(listOf(asset("Nuvio-linux-x64.msi")), windowsX64))
        assertNull(selectBestUpdateAsset(listOf(asset("Nuvio-windows-arm64.msi")), windowsX64))
        // Fat binary naming a compatible arch stays eligible.
        assertEquals(
            "Nuvio-windows-x64-arm64.msi",
            selectBestUpdateAsset(listOf(asset("Nuvio-windows-x64-arm64.msi")), windowsX64)?.name,
        )
        // 32-bit x86 must not be offered the x86_64 build ("x86" token-matches it).
        val windowsX86 = windowsX64.copy(
            preferredNameFragments = listOf("x86", "i386", "i686"),
            excludedArchNameFragments = listOf("arm64", "aarch64", "x64", "x86_64", "amd64"),
        )
        assertNull(selectBestUpdateAsset(listOf(asset("Nuvio-windows-x86_64.msi")), windowsX86))
    }

    @Test
    fun `download call timeout is bounded and scales with size`() {
        assertEquals(5L * 60 * 1000, updateDownloadCallTimeoutMs(1024L))
        assertEquals(60L * 60 * 1000, updateDownloadCallTimeoutMs(maxUpdateDownloadBytes))
        val mid = updateDownloadCallTimeoutMs(150L * 1024 * 1024)
        assertEquals(true, mid in (5L * 60 * 1000)..(60L * 60 * 1000))
    }

    private fun asset(
        name: String,
        contentType: String? = null,
    ): AppUpdateAssetCandidate =
        AppUpdateAssetCandidate(
            name = name,
            downloadUrl = "https://example.test/$name",
            contentType = contentType,
        )
}
