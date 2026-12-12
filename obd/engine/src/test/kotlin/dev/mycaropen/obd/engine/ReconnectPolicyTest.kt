package dev.mycaropen.obd.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReconnectPolicyTest {

    @Test
    fun `the delay grows and then stops growing`() {
        val p = ReconnectPolicy(firstDelayMs = 1_000, maxDelayMs = 30_000, factor = 2.0)
        assertEquals(1_000, p.delayFor(1))
        assertEquals(2_000, p.delayFor(2))
        assertEquals(4_000, p.delayFor(3))
        assertEquals(8_000, p.delayFor(4))
        assertEquals(16_000, p.delayFor(5))
        assertEquals(30_000, p.delayFor(6))
        assertEquals(30_000, p.delayFor(50))
    }

    @Test
    fun `the ceiling is reached quickly enough to notice a key turning`() {
        // The point of the cap: when the driver does start the car, the dashboard must
        // come back within a reasonable wait, not after the backoff has grown to minutes.
        val p = ReconnectPolicy()
        assertTrue(p.maxDelayMs <= 60_000, "a cap of ${p.maxDelayMs}ms is too long to wait")
    }

    @Test
    fun `a zero attempt is treated as the first`() {
        val p = ReconnectPolicy(firstDelayMs = 500)
        assertEquals(500, p.delayFor(0))
        assertEquals(500, p.delayFor(-3))
    }

    @Test
    fun `by default it never gives up`() {
        val p = ReconnectPolicy()
        assertTrue(p.shouldRetry(1))
        assertTrue(p.shouldRetry(10_000))
    }

    @Test
    fun `a limited policy gives up when it runs out`() {
        val p = ReconnectPolicy(maxAttempts = 3)
        assertTrue(p.shouldRetry(1))
        assertTrue(p.shouldRetry(2))
        assertFalse(p.shouldRetry(3))
    }

    @Test
    fun `the never policy allows one attempt and no retry`() {
        assertFalse(ReconnectPolicy.NEVER.shouldRetry(1))
    }

    @Test
    fun `nonsense settings are rejected`() {
        assertFailsWith<IllegalArgumentException> { ReconnectPolicy(firstDelayMs = -1) }
        assertFailsWith<IllegalArgumentException> { ReconnectPolicy(maxDelayMs = 100, firstDelayMs = 200) }
        // A factor below one would retry faster the longer it keeps failing.
        assertFailsWith<IllegalArgumentException> { ReconnectPolicy(factor = 0.5) }
        assertFailsWith<IllegalArgumentException> { ReconnectPolicy(maxAttempts = -1) }
    }

    @Test
    fun `stats report a success rate without dividing by zero`() {
        assertEquals(0.0, EngineStats().successRate)
        assertEquals(0.5, EngineStats(requests = 10, values = 5).successRate)
    }
}
