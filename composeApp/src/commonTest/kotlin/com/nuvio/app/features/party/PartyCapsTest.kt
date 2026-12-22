package com.nuvio.app.features.party

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PartyCapsTest {
    @Test
    fun takeCodePointsNeverSplitsSurrogatePair() {
        val emoji = "a\uD83D\uDE00b" // a + grinning face + b
        assertEquals("a", emoji.takeCodePoints(1))
        assertEquals("a\uD83D\uDE00", emoji.takeCodePoints(2))
        assertEquals(emoji, emoji.takeCodePoints(3))
        assertEquals(emoji, emoji.takeCodePoints(99))
        assertEquals("", emoji.takeCodePoints(0))
    }

    @Test
    fun inboundMembersAreCapped() {
        val members = (0 until 100).map { index ->
            PartyMember(
                id = "member-$index",
                displayName = "x".repeat(200),
                avatarUrl = "https://example.com/" + "y".repeat(600),
                avatarColor = "#12345678901234567890",
            )
        }
        val capped = members.cappedPartyMembers()
        assertEquals(PARTY_MAX_MEMBERS_CAP, capped.size)
        assertEquals(PARTY_NAME_MAX, capped.first().displayName.length)
        assertNull(capped.first().avatarUrl)
        assertNull(capped.first().avatarColor)
        // Only plain #RRGGBB colours survive capping.
        assertEquals("#a1B2c3", "#a1B2c3".cappedAvatarColor())
        assertNull("red;}</style><script>".cappedAvatarColor())
        assertNull("#12345".cappedAvatarColor())
        assertNull(null.cappedAvatarColor())
    }

    @Test
    fun inboundPreviewMediaStreamAndPlaybackAreCapped() {
        val preview = PartyPreview(
            media = PartyMedia(type = "live", metaId = "x".repeat(500), metaType = "live", title = "t".repeat(500)),
            host = PartyMember(id = "h", displayName = "n".repeat(100)),
            members = 999,
            maxMembers = 999,
        ).capped()
        assertEquals(PARTY_MAX_MEMBERS_CAP, preview.members)
        assertEquals(PARTY_MAX_MEMBERS_CAP, preview.maxMembers)
        assertEquals(200, preview.media!!.title.length)
        assertTrue(preview.media!!.isLive)
        assertEquals(PARTY_NAME_MAX, preview.host!!.displayName.length)

        val stream = PartyStream(
            mediaKey = "k",
            url = "https://cdn.example.com/v.mkv",
            headers = (0 until 100).associate { "h$it" to "v".repeat(5000) },
            name = "n".repeat(500),
            clearKeys = "c".repeat(5000),
        ).capped()
        assertEquals(32, stream.headers.size)
        assertTrue(stream.headers.values.all { it.length <= 2048 })
        assertEquals(200, stream.name!!.length)
        assertNull(stream.clearKeys)

        assertEquals(
            0L,
            PartyPlayback(seq = -9, paused = false, positionMs = 0, at = 0).sanitized().seq,
        )
        val playback = PartyPlayback(
            seq = 1, memberId = "m", paused = false,
            positionMs = -5, rate = Float.NaN, at = 0,
        ).sanitized()
        assertEquals(0L, playback.positionMs)
        assertEquals(1f, playback.rate)
        assertEquals(
            4f,
            PartyPlayback(seq = 2, paused = false, positionMs = 0, rate = 1e30f, at = 0).sanitized().rate,
        )
    }
}
