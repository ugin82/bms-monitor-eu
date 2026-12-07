package com.bms.monitor

import org.junit.Assert.*
import org.junit.Test

class CaptureQualityTest {
    private fun complete() = EuParser.parse(checkNotNull(javaClass.getResourceAsStream("/eu_capture01.txt"))
        .bufferedReader().use { it.readText() }, 1000, 7000)

    @Test
    fun realEuCaptureIsCompleteFor18SensorsWithoutExpectingUnusedProtocolSlots() {
        val result = CaptureQuality.assess(complete(), 18, 6)
        assertFalse(result.incomplete)
        assertEquals("", result.message)
        val moreSensors = CaptureQuality.assess(complete(), 24, 2)
        assertTrue(moreSensors.incomplete)
        assertTrue(moreSensors.message.contains("18/24"))
        assertTrue(moreSensors.message.contains("число датчиков"))
    }

    @Test
    fun partialCaptureReportsCountsAndMissingFixedFieldsAndSuggestsLongerWindow() {
        val missing = Reading(null, null, ReadingStatus.MISSING)
        val partial = complete().let { it.copy(
            cells = it.cells.map { cell -> if (cell.index in 5..8) cell.copy(reading = missing) else cell },
            cellPages = it.cellPages - 1,
            soc = missing, soh = missing, soe = missing,
            isolationRaw = null
        ) }
        val result = CaptureQuality.assess(partial, 18, 1)
        assertTrue(result.incomplete)
        assertTrue(result.message.contains("за 1 с"))
        assertTrue(result.message.contains("92/96"))
        assertTrue(result.message.contains("SOC/SOH/SOE 0/3"))
        assertTrue(result.message.contains("нет изоляции"))
        assertTrue(result.message.contains("Увеличьте окно сбора"))
    }

    @Test
    fun invalidReceivedValueIsNotMisreportedAsMissingCapture() {
        val snapshot = complete().let { it.copy(cells = it.cells.map { cell ->
            if (cell.index == 2) cell.copy(reading = Reading(8191, null, ReadingStatus.INVALID)) else cell
        }) }
        val result = CaptureQuality.assess(snapshot, 18, 6)
        assertFalse(result.incomplete)
        assertTrue(result.message.contains("Недействительных значений BMS: 1"))
        assertFalse(result.message.contains("Увеличьте окно"))
    }

    @Test
    fun remoteTimeoutAndLocalDeadlineFollowValidatedWindow() {
        assertTrue(SshManager.captureCommand(1).contains("timeout -t 1 -s INT"))
        assertTrue(SshManager.captureCommand(30).contains("timeout -t 30 -s INT"))
        assertEquals(39_000L, CaptureTiming(windowSeconds = 30).readTimeoutMs)
        assertEquals(100_000L, CaptureTiming(60, 30).cycleFreshnessMs)
        for (window in listOf(0, 31, Int.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) { SshManager.captureCommand(window) }
        }
        assertThrows(IllegalArgumentException::class.java) { CaptureTiming(-1, 6) }
        assertThrows(IllegalArgumentException::class.java) { CaptureTiming(61, 6) }
    }
}
