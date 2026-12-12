package dev.mycaropen.obd.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class J1979Test {

    private fun d(vararg b: Int) = b

    // ── scaling ────────────────────────────────────────────────────────────

    @Test
    fun `rpm is a quarter of the 16 bit value`() {
        // 0x1AF8 = 6904 -> 1726 rpm
        assertEquals(1726.0, J1979.RPM.decode(d(0x1A, 0xF8)))
        assertEquals(0.0, J1979.RPM.decode(d(0x00, 0x00)))
        assertEquals(16383.75, J1979.RPM.decode(d(0xFF, 0xFF)))
    }

    @Test
    fun `speed is the raw byte in km per hour`() {
        assertEquals(0.0, J1979.SPEED.decode(d(0x00)))
        assertEquals(100.0, J1979.SPEED.decode(d(0x64)))
        assertEquals(255.0, J1979.SPEED.decode(d(0xFF)))
    }

    @Test
    fun `temperatures are offset by forty degrees`() {
        assertEquals(-40.0, J1979.COOLANT_TEMP.decode(d(0x00)))
        assertEquals(0.0, J1979.COOLANT_TEMP.decode(d(40)))
        assertEquals(90.0, J1979.COOLANT_TEMP.decode(d(130)))
        assertEquals(-40.0, J1979.INTAKE_TEMP.decode(d(0x00)))
        assertEquals(175.0, J1979.AMBIENT_TEMP.decode(d(215)))
    }

    @Test
    fun `percentage parameters span zero to one hundred`() {
        assertEquals(0.0, J1979.ENGINE_LOAD.decode(d(0x00)))
        assertEquals(100.0, J1979.ENGINE_LOAD.decode(d(0xFF)))
        val half = J1979.THROTTLE.decode(d(128))
        assertNotNull(half)
        assertTrue(half in 50.0..50.5, "expected about 50%, got $half")
        assertEquals(100.0, J1979.FUEL_LEVEL.decode(d(0xFF)))
    }

    @Test
    fun `fuel trim is centred on one hundred and twenty eight`() {
        assertEquals(0.0, J1979.SHORT_FUEL_TRIM_B1.decode(d(128)))
        assertEquals(-100.0, J1979.SHORT_FUEL_TRIM_B1.decode(d(0)))
        val top = J1979.LONG_FUEL_TRIM_B1.decode(d(255))
        assertNotNull(top)
        assertTrue(top in 99.0..99.3, "expected about 99.2%, got $top")
    }

    @Test
    fun `timing advance is halved and offset`() {
        assertEquals(-64.0, J1979.TIMING_ADVANCE.decode(d(0)))
        assertEquals(0.0, J1979.TIMING_ADVANCE.decode(d(128)))
        assertEquals(63.5, J1979.TIMING_ADVANCE.decode(d(255)))
    }

    @Test
    fun `remaining scaling rules`() {
        assertEquals(765.0, J1979.FUEL_PRESSURE.decode(d(255)))       // A * 3
        assertEquals(101.0, J1979.BAROMETRIC.decode(d(101)))          // A
        assertEquals(655.35, J1979.MAF.decode(d(0xFF, 0xFF))!!, 1e-9) // word / 100
        assertEquals(14.2, J1979.CONTROL_MODULE_VOLTAGE.decode(d(0x37, 0x78))!!, 1e-9)
        assertEquals(3276.75, J1979.FUEL_RATE.decode(d(0xFF, 0xFF))!!, 1e-9)
        assertEquals(65535.0, J1979.RUN_TIME.decode(d(0xFF, 0xFF)))
    }

    // ── the not-available guard ────────────────────────────────────────────

    @Test
    fun `oxygen sensor reports nothing when the ECU sends 0xFF`() {
        // 0xFF is "not available". Decoding it as a number gives a believable 1.275 V,
        // which is exactly why it has to be rejected rather than scaled.
        assertNull(J1979.O2_B1S1.decode(d(0xFF, 0x00)))
        assertNull(J1979.O2_B1S2.decode(d(0xFF, 0xFF)))
    }

    @Test
    fun `oxygen sensor decodes a real reading`() {
        assertEquals(0.645, J1979.O2_B1S1.decode(d(129, 0x80))!!, 1e-9)
        assertEquals(0.0, J1979.O2_B1S1.decode(d(0, 0)))
    }

    // ── guards ─────────────────────────────────────────────────────────────

    @Test
    fun `a short frame decodes to nothing`() {
        assertNull(J1979.RPM.decode(d(0x1A)))
        assertNull(J1979.RPM.decode(intArrayOf()))
        assertNull(J1979.SPEED.decode(intArrayOf()))
    }

    @Test
    fun `extra trailing bytes are ignored`() {
        assertEquals(1726.0, J1979.RPM.decode(d(0x1A, 0xF8, 0x00, 0x00)))
    }

    // ── the table itself ───────────────────────────────────────────────────

    @Test
    fun `every parameter has a unique id and key`() {
        assertEquals(J1979.all.size, J1979.all.map { it.id }.toSet().size)
        assertEquals(J1979.all.size, J1979.all.map { it.key }.toSet().size)
    }

    @Test
    fun `every parameter decodes its whole input range without throwing`() {
        for (p in J1979.all) {
            val max = if (p.byteCount == 1) 0xFF else 0xFFFF
            var produced = 0
            for (raw in 0..max) {
                val bytes = if (p.byteCount == 1) {
                    intArrayOf(raw)
                } else {
                    intArrayOf((raw shr 8) and 0xFF, raw and 0xFF)
                }
                val v = p.decode(bytes)
                if (v != null) {
                    produced++
                    assertTrue(v >= p.min && v <= p.max, "${p.key} produced $v outside range")
                }
            }
            assertTrue(produced > 0, "${p.key} never produced a value")
        }
    }

    @Test
    fun `request text is the service and the pid`() {
        assertEquals("010C", J1979.RPM.requestHex)
        assertEquals("010D", J1979.SPEED.requestHex)
        assertEquals("0142", J1979.CONTROL_MODULE_VOLTAGE.requestHex)
    }

    @Test
    fun `lookup by id and key finds the same parameter`() {
        assertEquals(J1979.RPM, J1979[0x0C])
        assertEquals(J1979.RPM, J1979.byKey("vehicle.rpm"))
        assertNull(J1979[0xFE])
        assertNull(J1979.byKey("nope"))
    }

    @Test
    fun `core list only holds parameters the table knows`() {
        assertTrue(J1979.core.all { it in J1979.all })
        assertEquals(J1979.SPEED, J1979.core.first())
    }

    // ── supported-PID bitmask ──────────────────────────────────────────────

    @Test
    fun `supported mask reads the high bit as the first pid`() {
        // 0x80000000 -> only PID 0x01 supported
        assertEquals(setOf(0x01), J1979.supportedFrom(0x00, d(0x80, 0x00, 0x00, 0x00)))
        // 0x00000001 -> only PID 0x20
        assertEquals(setOf(0x20), J1979.supportedFrom(0x00, d(0x00, 0x00, 0x00, 0x01)))
    }

    @Test
    fun `supported mask offsets by the base pid`() {
        assertEquals(setOf(0x21), J1979.supportedFrom(0x20, d(0x80, 0x00, 0x00, 0x00)))
        assertEquals(setOf(0x40), J1979.supportedFrom(0x20, d(0x00, 0x00, 0x00, 0x01)))
    }

    @Test
    fun `a realistic mask lists several pids`() {
        // BE 1F A8 13 is a common reply to 0100.
        val s = J1979.supportedFrom(0x00, d(0xBE, 0x1F, 0xA8, 0x13))
        assertTrue(0x01 in s && 0x03 in s && 0x04 in s && 0x05 in s)
        assertTrue(0x0C in s && 0x0D in s)
        assertTrue(0x02 !in s)
        assertTrue(0x20 in s)
    }

    @Test
    fun `a short mask yields nothing rather than guessing`() {
        assertEquals(emptySet(), J1979.supportedFrom(0x00, d(0xBE, 0x1F)))
    }
}
