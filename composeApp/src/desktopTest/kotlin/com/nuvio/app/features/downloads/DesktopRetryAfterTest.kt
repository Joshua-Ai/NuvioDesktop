package com.nuvio.app.features.downloads

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DesktopRetryAfterTest {
    @Test
    fun delta_seconds_are_honoured_and_bounded() {
        assertEquals(5_000L, parseRetryAfterMs("5", nowEpochMs = 0L))
        assertEquals(0L, parseRetryAfterMs("0", nowEpochMs = 0L))
        // A hostile/broken server cannot park the queue slot for hours.
        assertEquals(120_000L, parseRetryAfterMs("86400", nowEpochMs = 0L))
    }

    @Test
    fun http_date_is_honoured_and_bounded() {
        // Wed, 21 Oct 2015 07:28:00 GMT == 1445412480000 epoch ms.
        assertEquals(
            60_000L,
            parseRetryAfterMs("Wed, 21 Oct 2015 07:28:00 GMT", nowEpochMs = 1_445_412_420_000L),
        )
        assertEquals(
            0L,
            parseRetryAfterMs("Wed, 21 Oct 2015 07:28:00 GMT", nowEpochMs = 1_445_412_540_000L),
        )
    }

    @Test
    fun absent_or_unparseable_header_falls_back() {
        assertNull(parseRetryAfterMs(null, nowEpochMs = 0L))
        assertNull(parseRetryAfterMs("", nowEpochMs = 0L))
        assertNull(parseRetryAfterMs("soon", nowEpochMs = 0L))
    }
}
