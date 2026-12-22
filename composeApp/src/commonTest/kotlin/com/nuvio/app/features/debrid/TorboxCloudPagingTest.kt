package com.nuvio.app.features.debrid

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

class TorboxCloudPagingTest {
    private fun page(ids: IntRange) = DebridApiResponse(
        status = 200,
        body = TorboxEnvelopeDto(
            success = true,
            data = ids.map { TorboxCloudItemDto(id = JsonPrimitive(it), name = "item$it") },
        ),
        rawBody = "",
    )

    @Test
    fun `a server ignoring offset stops at the repeated page`() = runTest {
        var fetches = 0
        val response = fetchTorboxCloudPages { _, _ ->
            fetches += 1
            page(0 until 100)
        }

        assertEquals(2, fetches)
        assertEquals(100, response.body?.data?.size)
    }

    @Test
    fun `distinct pages accumulate until a short page`() = runTest {
        val response = fetchTorboxCloudPages { offset, _ ->
            if (offset == 0) page(0 until 100) else page(100 until 130)
        }

        assertEquals(130, response.body?.data?.size)
    }
}
