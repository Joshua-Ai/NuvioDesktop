package com.nuvio.app.features.home.components

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.unit.dp
import com.nuvio.app.features.settings.PerformanceMode
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals

class CollectionCardRemoteImageTest {
    @get:Rule
    val compose = createComposeRule()

    private var originalPerformanceMode: PerformanceMode? = null

    // In the app the caller resolves performance mode / animated-artwork
    // gating into animateIfPossible; these tests call the component
    // directly with animation enabled, so pin performance mode off (Auto
    // enables it on small CI/test VMs) and restore it afterwards, matching
    // AnimatedImagePlaybackTest and HomePrefetchTest. Without this the
    // ambient mode depends on which test class ran first.
    @Before
    fun disablePerformanceMode() {
        PerformanceSettingsRepository.ensureLoaded()
        originalPerformanceMode = PerformanceSettingsRepository.mode.value
        PerformanceSettingsRepository.setMode(PerformanceMode.Off)
    }

    @After
    fun restorePerformanceMode() {
        originalPerformanceMode?.let { PerformanceSettingsRepository.setMode(it) }
        originalPerformanceMode = null
    }

    @Test
    fun animatedWebpPlaysOnHoverAndRestoresCoverOnExit() = assertHoverPlayback("focus.webp", WEBP)

    @Test
    fun animatedGifStillPlaysOnHover() = assertHoverPlayback("focus.gif", GIF)

    @Test
    fun animatedImageDoesNotRequireAFileExtension() = assertHoverPlayback("focus", WEBP)

    @Test
    fun cardsRemovedMidDecodeDoNotTakeTheProcessDown() {
        val animation = largeGif()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.sendResponseHeaders(200, animation.size.toLong())
            exchange.responseBody.use { it.write(animation) }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            var visible by mutableStateOf(true)
            compose.mainClock.autoAdvance = false
            compose.setContent {
                Row {
                    if (visible) {
                        repeat(6) { index ->
                            CollectionCardRemoteImage(
                                imageUrl = "$baseUrl/$index.gif",
                                staticImageUrl = null,
                                contentDescription = "Collection preview",
                                modifier = Modifier.size(64.dp),
                                contentScale = ContentScale.Crop,
                                animateIfPossible = true,
                                animateOnHoverOnly = false,
                            )
                        }
                    }
                }
            }
            repeat(20) {
                compose.mainClock.advanceTimeBy(200)
                Thread.sleep(20)
            }
            repeat(200) { round ->
                compose.runOnIdle { visible = true }
                repeat(1 + round % 4) {
                    compose.mainClock.advanceTimeBy(150)
                    Thread.sleep((round % 7).toLong())
                }
                compose.runOnIdle { visible = false }
                compose.mainClock.advanceTimeByFrame()
            }
        } finally {
            server.stop(0)
        }
    }

    private fun largeGif(): ByteArray {
        val output = ByteArrayOutputStream()
        val writer = ImageIO.getImageWritersByFormatName("gif").next()
        ImageIO.createImageOutputStream(output).use { stream ->
            writer.output = stream
            writer.prepareWriteSequence(null)
            listOf(Color.RED, Color.GREEN, Color.BLUE, Color.WHITE).forEach { color ->
                val frame = BufferedImage(1000, 1000, BufferedImage.TYPE_INT_RGB)
                frame.createGraphics().apply {
                    this.color = color
                    fillRect(0, 0, 1000, 1000)
                    dispose()
                }
                writer.writeToSequence(IIOImage(frame, null, null), null)
            }
            writer.endWriteSequence()
        }
        writer.dispose()
        return output.toByteArray()
    }

    private fun assertHoverPlayback(path: String, encodedImage: String) {
        val requests = AtomicInteger()
        val cover = ByteArrayOutputStream().apply {
            ImageIO.write(BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB).apply {
                for (x in 0..1) for (y in 0..1) setRGB(x, y, 0x0000ff)
            }, "png", this)
        }.toByteArray()
        val animation = Base64.getDecoder().decode(encodedImage)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val isCover = exchange.requestURI.path == "/cover.png"
            if (!isCover) requests.incrementAndGet()
            val bytes = if (isCover) cover else animation
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            compose.setContent {
                CollectionCardRemoteImage(
                    imageUrl = "$baseUrl/$path",
                    staticImageUrl = "$baseUrl/cover.png",
                    contentDescription = "Collection preview",
                    modifier = Modifier.size(64.dp).testTag("card"),
                    contentScale = ContentScale.Crop,
                    animateIfPossible = true,
                    animateOnHoverOnly = false,
                )
            }
            val card = compose.onNodeWithTag("card")
            fun waitForColor(channel: Int) {
                try {
                    compose.waitUntil(timeoutMillis = 5_000) {
                        val color = card.captureToImage().toPixelMap()[16, 16]
                        when (channel) {
                            0 -> color.red > 0.8f && color.green < 0.1f
                            1 -> color.green > 0.4f && color.red < 0.1f
                            else -> color.blue > 0.8f && color.red < 0.1f
                        }
                    }
                } catch (error: AssertionError) {
                    // Surface how far the load got: 0 requests means the
                    // prefetch/hover load never ran, 1 with no frames means
                    // decode or the animator stalled after downloading.
                    throw AssertionError(
                        "Timed out waiting for channel $channel for /$path " +
                            "after ${requests.get()} animation request(s)",
                        error,
                    )
                }
            }
            waitForColor(2)
            card.performMouseInput { enter(center) }
            waitForColor(0)
            waitForColor(1)
            assertEquals(1, requests.get())
            card.performMouseInput { exit() }
            waitForColor(2)
        } finally {
            server.stop(0)
        }
    }

    private companion object {
        // Two solid 2x2 frames (red, green), 200 ms each, looping indefinitely.
        const val WEBP = "UklGRoQAAABXRUJQVlA4WAoAAAACAAAAAQAAAQAAQU5JTQYAAAAAAAAAAABBTk1GKAAAAAAAAAAAAAEAAAEAAMgAAAJWUDhMDwAAAC8BQAAABxD9j/4HIqL/AQBBTk1GKAAAAAAAAAAAAAEAAAEAAMgAAABWUDhMDwAAAC8BQAAAB1DAiP4HIqL/AQA="
        const val GIF = "R0lGODlhAgACAIEAAP8AAAAAAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQAFAAAACwAAAAAAgACAAAIBgABCAQQEAAh+QQBFAABACwAAAAAAgACAIEAgAAAAAAAAAAAAAAIBgABCAQQEAA7"
    }
}
