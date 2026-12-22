package com.nuvio.app.features.trakt

import com.nuvio.app.features.addons.RawHttpResponse
import com.nuvio.app.features.tracking.TrackingScrobbleAction
import com.nuvio.app.features.tracking.TrackingScrobbleEvent
import com.nuvio.app.features.tracking.buildTrackingMediaReference
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

class TraktScrobbleRepositoryTest {
    @Test
    fun episodeMappingInput_preservesAddonCatalogIdentity() {
        val media = buildTrackingMediaReference(
            contentType = "anime",
            parentMetaId = "anime-addon:the-crow-girl",
            videoId = "tt33307200:1:3",
            title = "The Crow Girl",
            seasonNumber = 1,
            episodeNumber = 3,
            episodeTitle = "Episode 3",
        )

        val input = media.toTraktEpisodeMappingInput()

        assertEquals("anime-addon:the-crow-girl", input?.contentId)
        assertEquals("anime", input?.contentType)
        assertEquals("tt33307200:1:3", input?.videoId)
        assertEquals(1, input?.season)
        assertEquals(3, input?.episode)
    }

    private val sentUrls = mutableListOf<String>()
    private var defaultHttp = TraktScrobbleRepository.http
    private var defaultHeaders = TraktScrobbleRepository.authorizedHeaders

    @BeforeTest
    fun setUpScrobble() {
        sentUrls.clear()
        defaultHttp = TraktScrobbleRepository.http
        defaultHeaders = TraktScrobbleRepository.authorizedHeaders
        TraktScrobbleRepository.authorizedHeaders = { mapOf("Authorization" to "Bearer test") }
        TraktScrobbleRepository.http = TraktWriteHttp { _, url, _, _ ->
            sentUrls += url
            RawHttpResponse(
                status = 201,
                statusText = "Created",
                url = url,
                body = "{\"action\":\"scrobble\"}",
                headers = emptyMap(),
            )
        }
        // Isolate the receipt commit from real platform storage.
        resetTraktSyncRepository(authenticated = false)
    }

    @AfterTest
    fun tearDownScrobble() {
        TraktScrobbleRepository.http = defaultHttp
        TraktScrobbleRepository.authorizedHeaders = defaultHeaders
        resetTraktSyncRepository(authenticated = false)
    }

    private fun movieEvent(progressPercent: Double, playbackId: Long, imdb: String) =
        TrackingScrobbleEvent(
            media = buildTrackingMediaReference(
                contentType = "movie",
                parentMetaId = imdb,
                title = "Movie $imdb",
            ),
            progressPercent = progressPercent,
            playbackId = playbackId,
        )

    @Test
    fun startAtOrAboveCompletionBar_isSkipped() = runBlocking {
        TraktScrobbleRepository.scrobble(1, TrackingScrobbleAction.START, movieEvent(85.0, 9101L, "tt0009101"))
        TraktScrobbleRepository.scrobble(1, TrackingScrobbleAction.START, movieEvent(80.0, 9102L, "tt0009102"))
        assertEquals(emptyList(), sentUrls)

        TraktScrobbleRepository.scrobble(1, TrackingScrobbleAction.START, movieEvent(10.0, 9103L, "tt0009103"))
        assertEquals(listOf("https://api.trakt.tv/scrobble/start"), sentUrls)
    }

    @Test
    fun repeatStopCompletionForSamePlayback_isDropped() = runBlocking {
        val event = movieEvent(95.0, 9201L, "tt0009201")
        TraktScrobbleRepository.scrobble(1, TrackingScrobbleAction.STOP, event)
        // Resume above the bar and end again: same playback run, no second watch.
        TraktScrobbleRepository.scrobble(1, TrackingScrobbleAction.STOP, movieEvent(99.0, 9201L, "tt0009201"))
        assertEquals(listOf("https://api.trakt.tv/scrobble/stop"), sentUrls)

        // A later, separate viewing (new playback id) still records.
        TraktScrobbleRepository.scrobble(1, TrackingScrobbleAction.STOP, movieEvent(88.0, 9202L, "tt0009201"))
        assertEquals(2, sentUrls.size)
    }

    @Test
    fun stopBelowCompletionBar_isNotTreatedAsCompletion() = runBlocking {
        TraktScrobbleRepository.scrobble(1, TrackingScrobbleAction.STOP, movieEvent(50.0, 9301L, "tt0009301"))
        TraktScrobbleRepository.scrobble(1, TrackingScrobbleAction.STOP, movieEvent(55.0, 9301L, "tt0009301"))
        assertEquals(2, sentUrls.size)
    }
}
