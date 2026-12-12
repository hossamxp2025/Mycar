package dev.mycaropen.obd.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class CommandPolicyTest {

    private fun denial(command: String): Denial {
        val v = CommandPolicy.judge(command)
        assertIs<Verdict.Denied>(v, "expected $command to be refused")
        return v.reason
    }

    @Test
    fun `read services are allowed`() {
        for (c in listOf("0100", "010C", "0200", "03", "0600", "07", "0902", "0A")) {
            assertTrue(CommandPolicy.isAllowed(c), "$c should be allowed")
        }
    }

    @Test
    fun `clearing codes is refused`() {
        assertEquals(Denial.CLEARS_DIAGNOSTIC_DATA, denial("04"))
        assertEquals(Denial.CLEARS_DIAGNOSTIC_DATA, denial("0400"))
    }

    @Test
    fun `services that write to the vehicle are refused`() {
        // 2E write by identifier, 31 routine control, 11 ECU reset, 34 request download.
        assertEquals(Denial.WRITES_TO_VEHICLE, denial("2E1E1C00"))
        assertEquals(Denial.WRITES_TO_VEHICLE, denial("310101"))
        assertEquals(Denial.WRITES_TO_VEHICLE, denial("1101"))
        assertEquals(Denial.WRITES_TO_VEHICLE, denial("3400"))
        assertEquals(Denial.WRITES_TO_VEHICLE, denial("2F1E1C03"))
    }

    @Test
    fun `session and security services are refused`() {
        assertEquals(Denial.UNLOCKS_ECU, denial("1003"))
        assertEquals(Denial.UNLOCKS_ECU, denial("2701"))
        assertEquals(Denial.UNLOCKS_ECU, denial("3E00"))
        assertEquals(Denial.UNLOCKS_ECU, denial("2803"))
    }

    @Test
    fun `UDS read services are allowed`() {
        assertTrue(CommandPolicy.isAllowed("221E1C"))
        assertTrue(CommandPolicy.isAllowed("1902"))
        assertTrue(CommandPolicy.isAllowed("1A80"))
    }

    @Test
    fun `malformed input is refused rather than guessed at`() {
        assertEquals(Denial.MALFORMED, denial(""))
        assertEquals(Denial.MALFORMED, denial("   "))
        assertEquals(Denial.MALFORMED, denial("0"))
        assertEquals(Denial.MALFORMED, denial("010"))
        assertEquals(Denial.MALFORMED, denial("01ZZ"))
    }

    @Test
    fun `setup commands are allowed`() {
        for (c in listOf("ATZ", "ATE0", "ATL0", "ATS1", "ATH0", "ATH1", "ATAT1",
                         "ATI", "ATRV", "ATSP0", "ATSP6", "ATDPN", "ATDP", "ATCRA7E8")) {
            assertTrue(CommandPolicy.isAllowed(c), "$c should be allowed")
        }
    }

    @Test
    fun `adapter commands outside the allow list are refused`() {
        assertEquals(Denial.MALFORMED, denial("ATPP2COFF"))
        assertEquals(Denial.MALFORMED, denial("AT@3SOMETHING"))
        assertEquals(Denial.MALFORMED, denial("ATNONSENSE"))
    }

    @Test
    fun `whitespace and case do not change the verdict`() {
        assertTrue(CommandPolicy.isAllowed(" 01 0C "))
        assertTrue(CommandPolicy.isAllowed("atz"))
        assertFalse(CommandPolicy.isAllowed(" 04 "))
    }

    @Test
    fun `a refusal explains itself`() {
        val v = CommandPolicy.judge("04")
        assertIs<Verdict.Denied>(v)
        assertTrue(v.explain.isNotBlank())
        assertTrue(v.explain.contains("04"))
    }

    @Test
    fun `every command the handshake sends passes its own policy`() {
        for (step in AtCommands.handshake) {
            assertTrue(CommandPolicy.isAllowed(step.command), "${step.command} is in the handshake but refused")
        }
        assertTrue(CommandPolicy.isAllowed(AtCommands.HEADERS_ON))
        assertTrue(CommandPolicy.isAllowed(AtCommands.HEADERS_OFF))
    }

    @Test
    fun `every parameter request passes the policy`() {
        for (p in J1979.all) assertTrue(CommandPolicy.isAllowed(p.requestHex), p.requestHex)
        for (k in DtcKind.entries) assertTrue(CommandPolicy.isAllowed(k.requestHex), k.requestHex)
    }
}
