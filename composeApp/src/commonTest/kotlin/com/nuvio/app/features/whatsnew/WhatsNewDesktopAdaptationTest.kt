package com.nuvio.app.features.whatsnew

import com.nuvio.app.features.updater.AppUpdateReleaseSource
import com.nuvio.app.features.updater.UpdateChannel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Desktop adaptation of What's New: Desktop's generated changelog
 * format, its single all-releases channel, release-source trust
 * checks, and the show-once-per-version policy.
 */
class WhatsNewDesktopAdaptationTest {
    private val desktopSource = AppUpdateReleaseSource(
        owner = "NuvioMedia",
        repo = "NuvioDesktop",
        channelBranch = null,
        includePrereleases = true,
        userAgent = "NuvioDesktop",
    )

    @Test
    fun cleanReleaseNotesParsesDesktopGeneratedLines() {
        // scripts/generate-release-notes.sh output: hash, subject,
        // optional PR reference, author credit, trailing spaces.
        val body = """
            a1b2c3d feat(player): add 3 second seek option (#123) @alice  
            9f8e7d6 fix(home): stop continue watching flicker @bob  
            0123abc Improve startup time on low-end hardware @carol  
        """.trimIndent()

        val cleaned = WhatsNewSnapshotBuilder.cleanReleaseNotes(body)

        assertEquals(
            listOf(
                "feat(player): add 3 second seek option (#123)",
                "fix(home): stop continue watching flicker",
                "Improve startup time on low-end hardware",
            ),
            cleaned.map(WhatsNewNote::text),
        )
        assertEquals(
            listOf(
                WhatsNewNoteCategory.FEATURES,
                WhatsNewNoteCategory.FIXES,
                WhatsNewNoteCategory.OTHER,
            ),
            cleaned.map(WhatsNewNote::category),
        )
        assertEquals(listOf("alice", "bob", "carol"), cleaned.map(WhatsNewNote::authorLogin))
    }

    @Test
    fun cleanReleaseNotesKeepsDesktopLinesUnderASectionHeading() {
        val body = """
            ## What's Changed
            a1b2c3d feat(tray): add system tray icon @alice
            Intro prose that is not a change entry.
        """.trimIndent()

        val cleaned = WhatsNewSnapshotBuilder.cleanReleaseNotes(body)

        assertEquals(listOf("feat(tray): add system tray icon"), cleaned.map(WhatsNewNote::text))
    }

    @Test
    fun cleanReleaseNotesDoesNotStripHexLookingWords() {
        val cleaned = WhatsNewSnapshotBuilder.cleanReleaseNotes(
            "Facaded settings rows now align @alice",
        )

        assertEquals(
            listOf("Facaded settings rows now align"),
            cleaned.map(WhatsNewNote::text),
        )
    }

    @Test
    fun allReleasesChannelKeepsPrereleasesAndDropsDrafts() {
        val releases = listOf(
            dto(tag = "1.4.0-beta.2", prerelease = true),
            dto(tag = "1.3.0"),
            dto(tag = "1.5.0", draft = true),
        )

        val eligible = WhatsNewRepository.eligibleReleases(
            releases,
            UpdateChannel.ALL_RELEASES,
        )

        assertEquals(listOf("1.4.0-beta.2", "1.3.0"), eligible.map { it.tagName })
    }

    @Test
    fun stableChannelHidesPrereleases() {
        val releases = listOf(
            dto(tag = "1.4.0-beta.2", prerelease = true),
            dto(tag = "1.3.0"),
        )

        val eligible = WhatsNewRepository.eligibleReleases(releases, UpdateChannel.STABLE)

        assertEquals(listOf("1.3.0"), eligible.map { it.tagName })
    }

    @Test
    fun decodeContentUsesDesktopVersionAndPublishedAt() {
        val body = """
            [
              {
                "tag_name": "1.4.0-beta.2",
                "name": "Beta 1.4.0 (2)",
                "body": "a1b2c3d feat(player): add seek option @alice",
                "draft": false,
                "prerelease": true,
                "html_url": "https://github.com/NuvioMedia/NuvioDesktop/releases/tag/1.4.0-beta.2",
                "published_at": "2026-12-20T10:00:00Z",
                "assets": [{"name": "nuvio.msi"}]
              },
              {
                "tag_name": "1.3.0",
                "name": "1.3.0",
                "body": "9f8e7d6 fix(home): flicker @bob",
                "draft": false,
                "prerelease": false,
                "html_url": "https://github.com/NuvioMedia/NuvioDesktop/releases/tag/1.3.0",
                "published_at": "2026-12-01T10:00:00Z"
              }
            ]
        """.trimIndent()

        val content = WhatsNewRepository.decodeContent(
            body = body,
            channel = UpdateChannel.ALL_RELEASES,
            currentVersion = "1.3.0",
            source = desktopSource,
            matchBaseVersion = false,
            fromCache = false,
            isStale = false,
            fetchedAtMillis = 0L,
        )

        val snapshot = content!!.snapshot
        assertEquals("1.3.0", snapshot.currentVersion)
        assertEquals(listOf("1.4.0-beta.2"), snapshot.sinceYourVersion.map { it.version })
        assertTrue(snapshot.hasCompleteSinceVersion)
        val latest = snapshot.releases.first()
        assertTrue(latest.isPrerelease)
        assertEquals("2026-12-20T10:00:00Z", latest.publishedAt)
        assertEquals(
            "https://github.com/NuvioMedia/NuvioDesktop/releases/tag/1.4.0-beta.2",
            latest.releaseUrl,
        )
        assertEquals("1.3.0", snapshot.currentRelease?.version)
    }

    @Test
    fun decodeContentDropsUntrustedReleaseUrls() {
        val body = """
            [{
              "tag_name": "1.3.0",
              "name": "1.3.0",
              "body": "notes",
              "html_url": "https://github.com/luqmanfadlli/NuvioMobile-Enhanced/releases/tag/1.3.0"
            }]
        """.trimIndent()

        val content = WhatsNewRepository.decodeContent(
            body = body,
            channel = UpdateChannel.ALL_RELEASES,
            currentVersion = "1.3.0",
            source = desktopSource,
            matchBaseVersion = false,
            fromCache = false,
            isStale = false,
            fetchedAtMillis = 0L,
        )

        assertNull(content!!.snapshot.releases.first().releaseUrl)
    }

    @Test
    fun trustedUrlsAreParameterisedByReleaseSource() {
        assertTrue(
            WhatsNewRepository.isTrustedApiResponseUrl(
                "https://api.github.com/repos/NuvioMedia/NuvioDesktop/releases?per_page=100&page=1",
                desktopSource,
            ),
        )
        assertFalse(
            WhatsNewRepository.isTrustedApiResponseUrl(
                "https://api.github.com/repos/luqmanfadlli/NuvioMobile-Enhanced/releases?per_page=100",
                desktopSource,
            ),
        )
        assertTrue(
            WhatsNewRepository.isTrustedReleaseUrl(
                "https://github.com/NuvioMedia/NuvioDesktop/releases/tag/1.3.0",
                desktopSource,
            ),
        )
        assertFalse(
            WhatsNewRepository.isTrustedReleaseUrl(
                "https://github.com/NuvioMedia/NuvioDesktop.evil.example/releases",
                desktopSource,
            ),
        )
    }

    @Test
    fun promptPolicySeedsFreshInstallSilently() {
        assertEquals(
            WhatsNewPromptDecision.SEED_SILENTLY,
            WhatsNewPromptPolicy.decide(lastSeenVersion = null, currentVersion = "1.3.0"),
        )
        assertEquals(
            WhatsNewPromptDecision.SEED_SILENTLY,
            WhatsNewPromptPolicy.decide(lastSeenVersion = "", currentVersion = "1.3.0"),
        )
    }

    @Test
    fun promptPolicyShowsOnceAfterUpdate() {
        assertEquals(
            WhatsNewPromptDecision.SHOW,
            WhatsNewPromptPolicy.decide(lastSeenVersion = "1.2.0", currentVersion = "1.3.0"),
        )
        assertEquals(
            WhatsNewPromptDecision.SHOW,
            WhatsNewPromptPolicy.decide(
                lastSeenVersion = "1.3.0-beta.1",
                currentVersion = "1.3.0",
            ),
        )
        // Already shown/seeded for this version.
        assertEquals(
            WhatsNewPromptDecision.SKIP,
            WhatsNewPromptPolicy.decide(lastSeenVersion = "1.3.0", currentVersion = "v1.3.0"),
        )
    }

    @Test
    fun promptPolicySkipsDowngradeAndUnparseableBuilds() {
        assertEquals(
            WhatsNewPromptDecision.SKIP,
            WhatsNewPromptPolicy.decide(lastSeenVersion = "1.3.0", currentVersion = "1.2.0"),
        )
        assertEquals(
            WhatsNewPromptDecision.SKIP,
            WhatsNewPromptPolicy.decide(lastSeenVersion = "1.2.0", currentVersion = "dev"),
        )
        assertEquals(
            WhatsNewPromptDecision.SEED_SILENTLY,
            WhatsNewPromptPolicy.decide(lastSeenVersion = "not-a-version", currentVersion = "1.3.0"),
        )
    }

    private fun dto(
        tag: String,
        draft: Boolean = false,
        prerelease: Boolean = false,
    ): WhatsNewReleaseDto = WhatsNewReleaseDto(
        tagName = tag,
        name = tag,
        body = "notes",
        draft = draft,
        prerelease = prerelease,
    )
}
