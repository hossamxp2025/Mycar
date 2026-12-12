package dev.mycaropen.obd.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class VehicleIdentityTest {

    private fun ascii(s: String) = s.map { it.code }.toIntArray()

    @Test
    fun `vin is read from a reassembled iso tp answer`() {
        val vin = VehicleIdentity.vin(
            "7E8 10 14 49 02 01 31 44 34\r" +
                "7E8 21 47 50 30 30 52 35 35\r" +
                "7E8 22 42 31 32 33 34 35 36\r\r>",
        )
        assertEquals("1D4GP00R55B123456", vin)
    }

    @Test
    fun `vin is read from numbered rows`() {
        val vin = VehicleIdentity.vin(
            "014\r0: 49 02 01 31 44 34 47\r1: 50 30 30 52 35 35 42\r2: 31 32 33 34 35 36 00\r\r>",
        )
        assertEquals("1D4GP00R55B123456", vin)
    }

    @Test
    fun `the count byte is optional`() {
        val withCount = intArrayOf(0x49, 0x02, 0x01) + ascii("1D4GP00R55B123456")
        val without = intArrayOf(0x49, 0x02) + ascii("1D4GP00R55B123456")
        assertEquals("1D4GP00R55B123456", VehicleIdentity.vinFrom(withCount))
        assertEquals("1D4GP00R55B123456", VehicleIdentity.vinFrom(without))
    }

    @Test
    fun `leading nul padding is dropped`() {
        val data = intArrayOf(0x49, 0x02, 0x01, 0x00, 0x00, 0x00) + ascii("1D4GP00R55B123456")
        assertEquals("1D4GP00R55B123456", VehicleIdentity.vinFrom(data))
    }

    @Test
    fun `a short answer is refused rather than padded out`() {
        val data = intArrayOf(0x49, 0x02, 0x01) + ascii("1D4GP00R55B12")
        assertNull(VehicleIdentity.vinFrom(data))
    }

    @Test
    fun `the characters iso 3779 forbids are refused`() {
        for (bad in listOf("1D4GP00R55BI23456", "1D4GP00R55BO23456", "1D4GP00R55BQ23456")) {
            assertNull(VehicleIdentity.vinFrom(intArrayOf(0x49, 0x02, 0x01) + ascii(bad)), bad)
        }
    }

    @Test
    fun `a reply to another service is not read as a vin`() {
        assertNull(VehicleIdentity.vinFrom(intArrayOf(0x41, 0x0C, 0x1A, 0xF8)))
        assertNull(VehicleIdentity.vinFrom(intArrayOf(0x49, 0x04) + ascii("1D4GP00R55B123456")))
    }

    @Test
    fun `no data gives no vin`() {
        assertNull(VehicleIdentity.vin("NO DATA\r\r>"))
        assertNull(VehicleIdentity.vin(""))
    }

    @Test
    fun `the first unit that answers with a real vin wins`() {
        val vin = VehicleIdentity.vin(
            "7E9 03 7F 09 12\r" +
                "7E8 10 14 49 02 01 31 44 34\r" +
                "7E8 21 47 50 30 30 52 35 35\r" +
                "7E8 22 42 31 32 33 34 35 36\r\r>",
        )
        assertEquals("1D4GP00R55B123456", vin)
    }
}
