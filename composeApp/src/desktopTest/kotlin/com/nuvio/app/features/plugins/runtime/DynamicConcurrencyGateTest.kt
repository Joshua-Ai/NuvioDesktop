package com.nuvio.app.features.plugins.runtime

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DynamicConcurrencyGateTest {
    @Test
    fun `never exceeds the dynamic limit`() = runBlocking {
        var limit = 2
        val gate = DynamicConcurrencyGate { limit }
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val jobs = (1..8).map {
            async(Dispatchers.Default) {
                gate.withPermit {
                    val now = active.incrementAndGet()
                    peak.updateAndGet { maxOf(it, now) }
                    delay(30)
                    active.decrementAndGet()
                }
            }
        }
        // Lowering the limit mid-flight must not admit additively.
        delay(10)
        limit = 1
        withTimeout(5_000) { jobs.awaitAll() }
        assertTrue(peak.get() <= 2, "peak=${peak.get()}")
        assertEquals(0, active.get())
    }

    @Test
    fun `cancelled waiter does not leak a slot`() = runBlocking {
        val gate = DynamicConcurrencyGate { 1 }
        val holder = async(Dispatchers.Default) { gate.withPermit { delay(100) } }
        delay(20)
        val waiter = async(Dispatchers.Default) { gate.withPermit { } }
        delay(20)
        waiter.cancel()
        withTimeout(5_000) {
            holder.await()
            // A leaked slot would hang here forever at limit 1.
            gate.withPermit { }
        }
    }
}
