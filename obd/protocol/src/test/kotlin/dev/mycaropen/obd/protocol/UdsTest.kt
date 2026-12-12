package dev.mycaropen.obd.protocol

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UdsTest {

    /**
     * A transmission fluid temperature definition, used here as a worked example.
     *
     * It carries no [UdsParam.verifiedOn] entries, which is the point: until somebody
     * confirms it on a named vehicle the app must present it as provisional.
     */
    private val fluidTemp = UdsParam(
        did = 0x1E1C,
        key = "vehicle.transTemp",
        nameEn = "Transmission fluid temperature",
        nameAr = "حرارة زيت الجير",
        unit = "°C",
        byteCount = 2,
        scale = 0.0625,
        offset = -40.0,
        min = -50.0,
        max = 200.0,
    )

    @Test
    fun `the request names the identifier`() {
        assertEquals("221E1C", fluidTemp.requestHex)
    }

    @Test
    fun `scale and offset are applied`() {
        // 0x0640 = 1600; 1600 * 0.0625 = 100; minus 40 = 60 degrees.
        assertEquals(60.0, fluidTemp.decode(intArrayOf(0x06, 0x40))!!, 1e-9)
    }

    @Test
    fun `a value outside the stated range is refused`() {
        assertNull(fluidTemp.decode(intArrayOf(0xFF, 0xFF)))
    }

    @Test
    fun `a short frame decodes to nothing`() {
        assertNull(fluidTemp.decode(intArrayOf(0x06)))
    }

    @Test
    fun `signed parameters use two's complement`() {
        val p = UdsParam(0x1234, "k", "n", "ن", "°C", 1, 1.0, signed = true)
        assertEquals(-1.0, p.decode(intArrayOf(0xFF)))
        assertEquals(-128.0, p.decode(intArrayOf(0x80)))
        assertEquals(127.0, p.decode(intArrayOf(0x7F)))
        assertEquals(0.0, p.decode(intArrayOf(0x00)))
    }

    @Test
    fun `an unverified definition says so`() {
        assertFalse(fluidTemp.isVerified)
        assertTrue(fluidTemp.copy(verifiedOn = listOf("Example Model 2018")).isVerified)
    }

    @Test
    fun `a reply is matched to its identifier`() {
        val reply = ElmParser.parse("62 1E 1C 06 40\r>")
        assertContentEquals(intArrayOf(0x06, 0x40), Uds.payload(reply, fluidTemp))
        assertEquals(60.0, Uds.decode(reply, fluidTemp)!!, 1e-9)
    }

    @Test
    fun `a reply for another identifier is refused`() {
        val reply = ElmParser.parse("62 1E 1D 06 40\r>")
        assertNull(Uds.payload(reply, fluidTemp))
        assertNull(Uds.decode(reply, fluidTemp))
    }

    @Test
    fun `a reply for another service is refused`() {
        assertNull(Uds.payload(ElmParser.parse("41 0C 1A F8\r>"), fluidTemp))
    }

    @Test
    fun `a negative reply is not data`() {
        val reply = ElmParser.parse("7F 22 31\r>")
        assertEquals(ReplyStatus.NEGATIVE, reply.status)
        assertNull(Uds.decode(reply, fluidTemp))
        assertEquals(Uds.NRC_REQUEST_OUT_OF_RANGE, reply.negativeCode)
    }

    @Test
    fun `only a pending response is worth retrying`() {
        assertTrue(Uds.isRetryable(Uds.NRC_RESPONSE_PENDING))
        assertFalse(Uds.isRetryable(Uds.NRC_REQUEST_OUT_OF_RANGE))
        assertFalse(Uds.isRetryable(Uds.NRC_SERVICE_NOT_SUPPORTED))
        assertFalse(Uds.isRetryable(Uds.NRC_SECURITY_ACCESS_DENIED))
    }

    @Test
    fun `every negative code has readable text`() {
        for (nrc in listOf(0x11, 0x12, 0x31, 0x33, 0x78, 0x99)) {
            assertTrue(Uds.nrcText(nrc).isNotBlank())
        }
        assertTrue(Uds.nrcText(0x99).contains("0x99"))
    }
}
