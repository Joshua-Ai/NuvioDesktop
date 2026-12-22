package com.nuvio.app.features.updater

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AppUpdaterRepositoryTest {
    @Test
    fun channelsUseTheSameReleaseEndpointsAsTv() {
        assertEquals("releases/latest", AppUpdaterRepository.releasePath(UpdateChannel.STABLE))
        assertEquals("releases?per_page=30", AppUpdaterRepository.releasePath(UpdateChannel.BETA))
        assertEquals("releases?per_page=5", AppUpdaterRepository.releasePath(UpdateChannel.ALL_RELEASES))
    }

    @Test
    fun stableAcceptsReleasesFromAnyBranch() {
        listOf("main", "master", "cmp-rewrite", "1234567").forEach { branch ->
            val response = """{
                "tag_name": "v1.1.0", "target_commitish": "$branch",
                "assets": [{"name": "app.apk", "browser_download_url": "https://github.com/NuvioMedia/NuvioDesktop/releases/download/v1/app.apk"}]
            }"""
            assertEquals("v1.1.0", select(response, UpdateChannel.STABLE)?.tag)
        }
    }

    @Test
    fun stableRejectsLegacyBetaNamesEvenIfGithubMarksThemStable() {
        val response = """{
            "tag_name": "1.1.0", "name": "Beta 1.1.0 Hotfix",
            "assets": [{"name": "app.apk", "browser_download_url": "https://github.com/NuvioMedia/NuvioDesktop/releases/download/v1/app.apk"}]
        }"""
        assertNull(select(response, UpdateChannel.STABLE))
    }

    @Test
    fun betaSkipsReleasesWithoutAnApkAndSortsByVersion() {
        val response = """[
            {"tag_name": "1.1.0-beta.9", "assets": [
                {"name": "app.apk", "browser_download_url": "https://github.com/NuvioMedia/NuvioDesktop/releases/download/v1/beta9.apk"}]},
            {"tag_name": "1.2.0", "assets": [
                {"name": "app.ipa", "browser_download_url": "https://github.com/NuvioMedia/NuvioDesktop/releases/download/v1/app.ipa"}]},
            {"tag_name": "1.1.0-beta.10", "assets": [
                {"name": "app.apk", "browser_download_url": "https://github.com/NuvioMedia/NuvioDesktop/releases/download/v1/beta10.apk"}]}
        ]"""
        assertEquals("1.1.0-beta.10", select(response, UpdateChannel.BETA)?.tag)
    }

    @Test
    fun betaReceivesFinalPromotion() {
        val response = """[
            {"tag_name": "1.1.0-beta.10", "prerelease": true, "assets": [
                {"name": "app.apk", "browser_download_url": "https://github.com/NuvioMedia/NuvioDesktop/releases/download/v1/beta.apk"}]},
            {"tag_name": "1.1.0", "assets": [
                {"name": "app.apk", "browser_download_url": "https://github.com/NuvioMedia/NuvioDesktop/releases/download/v1/stable.apk"}]}
        ]"""
        assertEquals("1.1.0", select(response, UpdateChannel.BETA)?.tag)
    }

    @Test
    fun desktopSelectsFirstPublishedReleaseInGithubOrderWithoutChannelOrSemverFiltering() {
        val response = """[
            {"tag_name": "desktop-preview", "name": "Desktop Preview", "prerelease": true, "assets": [
                {"name": "Nuvio.dmg", "browser_download_url": "https://github.com/NuvioMedia/NuvioDesktop/releases/download/v1/preview.dmg"}]},
            {"tag_name": "2.0.0", "assets": [
                {"name": "Nuvio.dmg", "browser_download_url": "https://github.com/NuvioMedia/NuvioDesktop/releases/download/v1/stable.dmg"}]}
        ]"""

        val update = AppUpdaterRepository.selectUpdate(
            responseBody = response,
            channel = UpdateChannel.ALL_RELEASES,
            supportedAbis = emptyList(),
            selector = AppUpdateAssetSelector(fileExtensions = listOf(".dmg")),
            source = source,
        )

        assertEquals("desktop-preview", update?.tag)
        assertEquals("https://github.com/NuvioMedia/NuvioDesktop/releases/download/v1/preview.dmg", update?.assetUrl)
    }

    @Test
    fun untrustedDownloadUrlsAreRefused() {
        listOf(
            "http://github.com/NuvioMedia/NuvioDesktop/releases/download/v1/app.apk",
            "https://example.com/app.apk",
            "https://github.com.evil.example/app.apk",
            "https://user@github.com/app.apk",
            "https://github.com:8443/app.apk",
            // Host-only is not enough: another repo's release, a non-release
            // path in the right repo, and a dot-segment escape are refused.
            "https://github.com/attacker/NuvioDesktop/releases/download/v1/app.apk",
            "https://github.com/NuvioMedia/other/releases/download/v1/app.apk",
            "https://github.com/NuvioMedia/NuvioDesktop/archive/v1/app.apk",
            "https://github.com/NuvioMedia/NuvioDesktop/releases/download/../../app.apk",
            // Percent-encoded dot segments canonicalize in OkHttp and
            // would escape the repo pin (updater-final2 C1).
            "https://github.com/NuvioMedia/NuvioDesktop/releases/download/%2e%2e/%2e%2e/attacker/repo/releases/download/v1/app.apk",
            "https://github.com/NuvioMedia/NuvioDesktop/releases/download/.%2e/.%2e/app.apk",
            "https://github.com/NuvioMedia/NuvioDesktop/releases/download/%2E./%2E./app.apk",
            "https://github.com/%4euvioMedia/NuvioDesktop/releases/download/v1/app.apk",
        ).forEach { url ->
            val response = """{
                "tag_name": "1.1.0",
                "assets": [{"name": "app.apk", "browser_download_url": "$url"}]
            }"""
            assertNull(select(response, UpdateChannel.STABLE), url)
        }
    }

    @Test
    fun assetDigestIsParsedAndMalformedDigestFailsClosed() {
        val hex = "a".repeat(64)
        val good = """{
            "tag_name": "1.1.0",
            "assets": [{"name": "app.apk", "size": 123,
                "browser_download_url": "https://github.com/NuvioMedia/NuvioDesktop/releases/download/v1/app.apk",
                "digest": "sha256:$hex"}]
        }"""
        val update = select(good, UpdateChannel.STABLE)
        assertEquals(hex, update?.assetDigestSha256)
        assertEquals(123L, update?.assetSizeBytes)

        val malformed = good.replace("sha256:$hex", "sha256:not-hex")
        // "" marks a malformed published digest; downloaders refuse it.
        assertEquals("", select(malformed, UpdateChannel.STABLE)?.assetDigestSha256)
    }

    @Test
    fun desktopScansPastNewestReleaseWithoutPlatformAsset() {
        val response = """[
            {"tag_name": "2.0.0", "assets": [
                {"name": "notes.txt", "browser_download_url": "https://github.com/NuvioMedia/NuvioDesktop/releases/download/v2/notes.txt"}]},
            {"tag_name": "1.9.0", "assets": [
                {"name": "Nuvio.dmg", "browser_download_url": "https://github.com/NuvioMedia/NuvioDesktop/releases/download/v1/Nuvio.dmg"}]}
        ]"""
        val update = AppUpdaterRepository.selectUpdate(
            responseBody = response,
            channel = UpdateChannel.ALL_RELEASES,
            supportedAbis = emptyList(),
            selector = AppUpdateAssetSelector(fileExtensions = listOf(".dmg")),
            source = source,
        )
        assertEquals("1.9.0", update?.tag)
    }

    @Test
    fun apkSelectionPreservesDeviceAbiPreference() {
        val response = """{
            "tag_name": "1.1.0", "assets": [
                {"name": "app-universal.apk", "browser_download_url": "https://github.com/NuvioMedia/NuvioDesktop/releases/download/v1/universal.apk"},
                {"name": "app-arm64-v8a.apk", "browser_download_url": "https://github.com/NuvioMedia/NuvioDesktop/releases/download/v1/arm64.apk"},
                {"name": "app-x86_64.apk", "browser_download_url": "https://github.com/NuvioMedia/NuvioDesktop/releases/download/v1/x86.apk"}
            ]
        }"""
        assertEquals("app-arm64-v8a.apk", select(response, UpdateChannel.STABLE)?.assetName)
        assertEquals(
            "app-universal.apk",
            AppUpdaterRepository.selectUpdate(response, UpdateChannel.STABLE, listOf("armeabi-v7a"), source = source)?.assetName,
        )
    }

    private val source = AppUpdateReleaseSource(
        owner = "NuvioMedia", repo = "NuvioDesktop", userAgent = "test",
    )

    private fun select(response: String, channel: UpdateChannel): AppUpdate? =
        AppUpdaterRepository.selectUpdate(response, channel, listOf("arm64-v8a"), source = source)
}
