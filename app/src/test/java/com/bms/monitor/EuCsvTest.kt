package com.bms.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class EuCsvTest {
    @Test
    fun `exports indexed readings without filling gaps and retains raw isolation`() {
        val batch = snapshot(1000L, 7100L, Reading(3678, 3.678, ReadingStatus.VALID))
        val csv = EuCsv.batch(7, batch)

        assertTrue(csv.contains("1,EU_EV_106_KWH,96,48,7,1000,7100,cell,9,,3678,3.678,V,valid,\r\n"))
        assertTrue(csv.contains(",cell,10,,65535,,V,invalid,\r\n"))
        assertTrue(csv.contains(",cell,11,,,,V,missing,\r\n"))
        assertTrue(csv.contains(",sensor,18,,45,5.0,degC,valid,\r\n"))
        assertTrue(csv.contains(",pack,,isolation,513,,,received,\r\n"))
        assertTrue(csv.contains(",cell_page,3,,,,,received,\r\n"))
        assertTrue(csv.contains(",warning,,,,,,warning,\"partial, data \"\"retained\"\"\"\r\n"))
    }

    @Test
    fun `exports one set of readings per window and identifies the next batch`() {
        val first = EuCsv.batch(1, snapshot(1000L, 7200L, Reading(3680, 3.68, ReadingStatus.VALID)))
        val second = EuCsv.batch(2, snapshot(17200L, 23400L, missing))

        assertEquals(1, first.lineSequence().count { it.contains(",cell,9,") })
        assertEquals(1, second.lineSequence().count { it.contains(",cell,9,") })
        assertTrue(second.contains(",2,17200,23400,cell,9,,,,V,missing,"))
        assertTrue(second.contains(",2,17200,23400,batch,,,,,,captured,"))
    }

    @Test
    fun decimalPointRemainsStableWithRussianLocale() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ru-RU"))
            val batch = snapshot(1000L, 7100L, Reading(3678, 3.678, ReadingStatus.VALID))
            assertTrue(EuCsv.batch(1, batch).contains(",3678,3.678,V,valid,"))
        } finally {
            Locale.setDefault(previous)
        }
    }

    private fun snapshot(start: Long, end: Long, cell9: Reading) = BmsSnapshot(
        startedAtMs = start,
        completedAtMs = end,
        cells = listOf(
            IndexedReading(9, cell9),
            IndexedReading(10, Reading(65535, null, ReadingStatus.INVALID)),
            IndexedReading(11, missing)
        ),
        sensors = listOf(IndexedReading(18, Reading(45, 5.0, ReadingStatus.VALID))),
        packTemps = List(5) { missing },
        soc = missing,
        soh = missing,
        soe = missing,
        isolationRaw = 513,
        cellPages = setOf(3),
        sensorPages = setOf(3),
        warnings = listOf("partial, data \"retained\"")
    )

    private companion object {
        val missing = Reading(null, null, ReadingStatus.MISSING)
    }
}
