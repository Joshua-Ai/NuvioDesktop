package com.nuvio.app.core.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NetworkStatusRepositoryTest {
    @Test
    fun `public probes require their expected status`() {
        assertTrue(isExpectedProbeStatus(NetworkProbeKind.PublicNoContent, 204))
        // Captive-portal login page / proxy block must not read as online.
        assertFalse(isExpectedProbeStatus(NetworkProbeKind.PublicNoContent, 200))
        assertFalse(isExpectedProbeStatus(NetworkProbeKind.PublicNoContent, 403))
        assertTrue(isExpectedProbeStatus(NetworkProbeKind.PublicTrace, 200))
        assertFalse(isExpectedProbeStatus(NetworkProbeKind.PublicTrace, 204))
        assertFalse(isExpectedProbeStatus(NetworkProbeKind.PublicTrace, 503))
    }

    @Test
    fun `backend probe accepts ok and unauthorized but not server errors`() {
        assertTrue(isExpectedProbeStatus(NetworkProbeKind.BackendRest, 200))
        assertTrue(isExpectedProbeStatus(NetworkProbeKind.BackendRest, 401))
        assertFalse(isExpectedProbeStatus(NetworkProbeKind.BackendRest, 403))
        assertFalse(isExpectedProbeStatus(NetworkProbeKind.BackendRest, 500))
        assertFalse(isExpectedProbeStatus(NetworkProbeKind.BackendRest, 502))
    }

    @Test
    fun `desktop re-probes periodically and faster while offline`() {
        val online = networkProbeIntervalMillis(NetworkCondition.Online, desktop = true)
        val offline = networkProbeIntervalMillis(NetworkCondition.NoInternet, desktop = true)
        val unreachable = networkProbeIntervalMillis(NetworkCondition.ServersUnreachable, desktop = true)
        assertEquals(45_000L, online)
        assertEquals(15_000L, offline)
        assertEquals(offline, unreachable)
        assertTrue(networkProbeIntervalMillis(NetworkCondition.Unknown, desktop = true) != null)
        assertTrue(networkProbeIntervalMillis(NetworkCondition.Checking, desktop = true) != null)
    }

    @Test
    fun `mobile does not run the periodic probe`() {
        for (condition in NetworkCondition.entries) {
            assertNull(networkProbeIntervalMillis(condition, desktop = false))
        }
    }
}
