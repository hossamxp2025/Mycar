package dev.mycaropen.obd.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BackoffTest {

    /** A clock the test moves by hand, so nothing here depends on wall time. */
    private class FakeClock(var now: Long = 0) {
        operator fun invoke(): Long = now
        fun advance(ms: Long) { now += ms }
    }

    private fun backoff(clock: FakeClock, threshold: Int = 3, cooldown: Long = 30_000) =
        Backoff(threshold, cooldown) { clock() }

    @Test
    fun `an untried parameter is ready`() {
        val b = Backoff()
        assertTrue(b.isReady("vehicle.rpm"))
        assertEquals(0, b.waitMs("vehicle.rpm"))
    }

    @Test
    fun `failures below the threshold do not rest the parameter`() {
        val c = FakeClock()
        val b = backoff(c)
        assertFalse(b.onFailure("x"))
        assertTrue(b.isReady("x"))
        assertFalse(b.onFailure("x"))
        assertTrue(b.isReady("x"))
    }

    @Test
    fun `the third consecutive failure rests the parameter`() {
        val c = FakeClock()
        val b = backoff(c)
        b.onFailure("x")
        b.onFailure("x")
        assertTrue(b.onFailure("x"))
        assertFalse(b.isReady("x"))
        assertEquals(30_000, b.waitMs("x"))
    }

    @Test
    fun `the parameter returns when the cooldown expires`() {
        val c = FakeClock()
        val b = backoff(c)
        repeat(3) { b.onFailure("x") }
        c.advance(29_999)
        assertFalse(b.isReady("x"))
        c.advance(1)
        assertTrue(b.isReady("x"))
        assertEquals(0, b.waitMs("x"))
    }

    @Test
    fun `a success in between clears the count`() {
        val c = FakeClock()
        val b = backoff(c)
        b.onFailure("x")
        b.onFailure("x")
        b.onSuccess("x")
        assertFalse(b.onFailure("x"))
        assertFalse(b.onFailure("x"))
        assertTrue(b.isReady("x"), "two failures after a success must not rest it")
    }

    @Test
    fun `a success after resting brings the parameter fully back`() {
        val c = FakeClock()
        val b = backoff(c)
        repeat(3) { b.onFailure("x") }
        c.advance(30_000)
        b.onSuccess("x")
        assertTrue(b.isReady("x"))
        assertTrue(b.resting().isEmpty())
    }

    @Test
    fun `a permanent failure rests the parameter for the whole connection`() {
        // The ECU has said the parameter does not exist. Asking again in thirty seconds
        // would spend a round trip on a certainty, over and over for the whole drive.
        val c = FakeClock()
        val b = backoff(c)
        b.onPermanentFailure("x")
        assertFalse(b.isReady("x"))
        assertEquals(Long.MAX_VALUE, b.waitMs("x"))

        c.advance(60 * 60 * 1000)
        assertFalse(b.isReady("x"), "an hour later it was asked again")
        assertTrue("x" in b.resting())
        assertTrue("x" in b.unsupported())
    }

    @Test
    fun `a new connection clears what the last car did not support`() {
        // A different car may well have the same identifier.
        val c = FakeClock()
        val b = backoff(c)
        b.onPermanentFailure("x")
        b.reset()
        assertTrue(b.isReady("x"))
        assertTrue(b.unsupported().isEmpty())
    }

    @Test
    fun `an ordinary cooldown is told apart from an unsupported parameter`() {
        val c = FakeClock()
        val b = backoff(c)
        repeat(3) { b.onFailure("slow") }
        b.onPermanentFailure("missing")
        assertEquals(setOf("missing"), b.unsupported())
        assertEquals(setOf("slow", "missing"), b.resting())
    }

    @Test
    fun `parameters are tracked separately`() {
        val c = FakeClock()
        val b = backoff(c)
        repeat(3) { b.onFailure("x") }
        assertFalse(b.isReady("x"))
        assertTrue(b.isReady("y"))
        assertEquals(setOf("x"), b.resting())
    }

    @Test
    fun `resting again after the cooldown needs another full run of failures`() {
        val c = FakeClock()
        val b = backoff(c)
        repeat(3) { b.onFailure("x") }
        c.advance(30_000)
        assertFalse(b.onFailure("x"))
        assertFalse(b.onFailure("x"))
        assertTrue(b.onFailure("x"))
    }

    @Test
    fun `reset forgets everything`() {
        val c = FakeClock()
        val b = backoff(c)
        repeat(3) { b.onFailure("x") }
        b.reset()
        assertTrue(b.isReady("x"))
        assertTrue(b.resting().isEmpty())
    }

    @Test
    fun `a threshold of one rests on the first failure`() {
        val c = FakeClock()
        val b = backoff(c, threshold = 1)
        assertTrue(b.onFailure("x"))
        assertFalse(b.isReady("x"))
    }

    @Test
    fun `nonsense settings are rejected at construction`() {
        assertFailsWith<IllegalArgumentException> { Backoff(threshold = 0) }
        assertFailsWith<IllegalArgumentException> { Backoff(cooldownMs = -1) }
    }

    @Test
    fun `the defaults are the documented ones`() {
        assertEquals(3, Backoff.DEFAULT_THRESHOLD)
        assertEquals(30_000L, Backoff.DEFAULT_COOLDOWN_MS)
    }
}
