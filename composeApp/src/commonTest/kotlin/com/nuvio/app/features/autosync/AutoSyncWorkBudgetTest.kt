package com.nuvio.app.features.autosync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutoSyncWorkBudgetTest {
    @Test
    fun performanceModeForcesPassiveSingleCoreBudget() {
        // Even a user who opted into aggressive search gets the lean budget
        // in performance mode: one matching thread, two downloads.
        val budget = AutoSyncWorkBudget.resolve(performanceMode = true, aggressiveMode = true)
        assertFalse(budget.aggressiveMode)
        assertEquals(1, budget.cpuParallelism)
        assertEquals(1, budget.maxParallelMatches)
        assertEquals(1, budget.maxParallelParses)
        assertEquals(2, budget.maxParallelDownloads)
    }

    @Test
    fun normalModeKeepsUserAggressiveChoiceAndFullFanOut() {
        val aggressive = AutoSyncWorkBudget.resolve(performanceMode = false, aggressiveMode = true)
        assertTrue(aggressive.aggressiveMode)
        assertEquals(2, aggressive.cpuParallelism)
        assertEquals(6, aggressive.maxParallelDownloads)

        val passive = AutoSyncWorkBudget.resolve(performanceMode = false, aggressiveMode = false)
        assertFalse(passive.aggressiveMode)
    }

    @Test
    fun capsHalveInPerformanceMode() {
        val perf = AutoSyncWorkBudget.resolve(performanceMode = true, aggressiveMode = true)
        assertEquals(6, perf.maxCandidates)
        assertEquals(30_000L, perf.searchDeadlineMs)
        assertEquals(12L * 1024L * 1024L, perf.containerMaxBytes)
        assertEquals(8, perf.containerMaxRequests)
        assertEquals(1 * 1024 * 1024, perf.containerTailProbeBytes)

        val normal = AutoSyncWorkBudget.resolve(performanceMode = false, aggressiveMode = false)
        assertEquals(12, normal.maxCandidates)
        assertEquals(60_000L, normal.searchDeadlineMs)
        assertEquals(24L * 1024L * 1024L, normal.containerMaxBytes)
        assertEquals(16, normal.containerMaxRequests)
        assertEquals(4 * 1024 * 1024, normal.containerTailProbeBytes)
    }

    @Test
    fun aggressiveSearchDefaultsOff() {
        // Lean default: a fresh profile must not start in thorough mode.
        assertFalse(AutoSyncPreferencesRepository.aggressiveMode.value)
    }
}
