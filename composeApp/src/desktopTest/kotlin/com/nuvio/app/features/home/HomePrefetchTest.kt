package com.nuvio.app.features.home

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.concurrent.PlaybackWorkGate
import com.nuvio.app.core.ui.NuvioReorderableLazyColumn
import com.nuvio.app.features.settings.PerformanceMode
import com.nuvio.app.features.settings.PerformanceSettingsRepository
import org.junit.After
import org.junit.Before
import org.junit.Rule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HomePrefetchTest {
    @get:Rule val compose = createComposeRule()

    private var originalPerformanceMode: PerformanceMode? = null

    // Performance mode intentionally halves the prefetch cache window
    // (360dp -> 180dp ahead, HomePrefetch.desktop), and Auto mode enables
    // it on low-end machines -- including small CI/test VMs (<=8.5 GiB
    // RAM), where the 180dp window no longer reaches the next 350dp row.
    // This test verifies the normal window, so pin performance mode off
    // and restore the previous mode afterwards.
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
    fun preparesTheNextRowWithoutMeasuringTheWholeList() {
        val state = LazyListState()
        val measured = mutableSetOf<Int>()
        // The prefetch scheduler waits on withFrameNanos; make the frame
        // clock explicit instead of depending on the rule default.
        compose.mainClock.autoAdvance = true
        compose.setContent {
            ProvideHomePrefetch {
                NuvioReorderableLazyColumn(
                    state = state,
                    onReorder = null,
                    itemSpacing = 0.dp,
                    modifier = Modifier.size(600.dp, 500.dp),
                ) {
                    items(32) { index ->
                        Spacer(Modifier.size(600.dp, 350.dp).onSizeChanged { measured += index })
                    }
                }
            }
        }
        // Prefetch runs from a coroutine that waits for a frame, yields,
        // then executes the request, so a fixed clock advance can return
        // before that continuation is pumped and the row is measured
        // (measured stayed [0, 1] on loaded machines). Wait on the
        // condition itself; the timeout only bounds a genuinely broken
        // scheduler/window, and the message records the gate inputs that
        // select the cache window so a failure says which window applied.
        try {
            compose.waitUntil(timeoutMillis = 5_000) { 2 in measured }
        } catch (error: AssertionError) {
            throw AssertionError(
                "Next row was never prefetched. Measured rows: $measured, " +
                    "performanceMode=${PerformanceSettingsRepository.isEnabled}, " +
                    "playbackActive=${PlaybackWorkGate.isPlaybackActive}",
                error,
            )
        }
        // Give the scheduler further frames so an over-wide window would
        // have measured row 3 as well before asserting the bound.
        repeat(3) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        compose.runOnIdle {
            assertEquals(listOf(0, 1), state.layoutInfo.visibleItemsInfo.map { it.index })
            assertTrue(2 in measured, "Measured rows: $measured")
            assertTrue(measured.none { it > 2 }, "Measured rows: $measured")
        }
    }
}
