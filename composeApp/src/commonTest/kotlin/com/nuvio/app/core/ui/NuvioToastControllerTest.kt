package com.nuvio.app.core.ui

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NuvioToastControllerTest {
    @BeforeTest
    fun drainToasts() {
        while (NuvioToastController.currentToast.value != null) {
            NuvioToastController.dismiss()
        }
    }

    @AfterTest
    fun clearToasts() = drainToasts()

    @Test
    fun `duration scales with length and severity`() {
        assertEquals(2_500L, nuvioToastDurationMillis("Copied", 2_500L, NuvioToastSeverity.Info))
        assertEquals(4_500L, nuvioToastDurationMillis("Failed", 2_500L, NuvioToastSeverity.Error))
        val long = "x".repeat(200)
        assertTrue(nuvioToastDurationMillis(long, 2_500L, NuvioToastSeverity.Info) > 2_500L)
        assertTrue(nuvioToastDurationMillis("x".repeat(10_000), 2_500L, NuvioToastSeverity.Error) <= 9_000L)
        // An explicit longer request is still honoured.
        assertEquals(12_000L, nuvioToastDurationMillis("Copied", 12_000L, NuvioToastSeverity.Info))
    }

    @Test
    fun `toasts queue instead of overwriting the visible one`() {
        NuvioToastController.show("first")
        NuvioToastController.show("second")
        assertEquals("first", NuvioToastController.currentToast.value?.message)
        NuvioToastController.dismiss()
        assertEquals("second", NuvioToastController.currentToast.value?.message)
        NuvioToastController.dismiss()
        assertNull(NuvioToastController.currentToast.value)
    }

    @Test
    fun `errors jump ahead of queued info toasts`() {
        NuvioToastController.show("visible")
        NuvioToastController.show("info one")
        NuvioToastController.show("boom", severity = NuvioToastSeverity.Error)
        NuvioToastController.dismiss()
        assertEquals("boom", NuvioToastController.currentToast.value?.message)
        NuvioToastController.dismiss()
        assertEquals("info one", NuvioToastController.currentToast.value?.message)
    }

    @Test
    fun `duplicate visible toast restarts instead of queueing a copy`() {
        NuvioToastController.show("same")
        val firstId = NuvioToastController.currentToast.value?.id
        NuvioToastController.show("same")
        assertNotEquals(firstId, NuvioToastController.currentToast.value?.id)
        NuvioToastController.dismiss()
        assertNull(NuvioToastController.currentToast.value)
    }

    @Test
    fun `dismiss with a stale id does not clear the visible toast`() {
        NuvioToastController.show("keep me")
        NuvioToastController.dismiss(id = -1L)
        assertEquals("keep me", NuvioToastController.currentToast.value?.message)
    }
}
