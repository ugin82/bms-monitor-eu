package com.bms.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TempHistoryTest {
    @Test
    fun keepsTheFourMeasuredTemperaturesAndSocFromTheEuCapture() {
        val snapshot = EuParser.parse(
            checkNotNull(javaClass.getResourceAsStream("/eu_capture01.txt"))
                .bufferedReader().use { it.readText() },
            100_000L,
            106_000L
        )
        val history = TempHistory()

        history.addSnapshot(snapshot, 8_000L)

        assertEquals(
            TempPoint(8_000L, min = 9.5, max = 14.0, inlet = 29.5, outlet = 24.0, soc = 80.9),
            history.snapshot(8_000L).single()
        )
    }

    @Test
    fun omitsInvalidMissingUnconfirmedAndNonFiniteReadingsWithoutCarryingValuesForward() {
        val snapshot = EuParser.parse("CAN[304] channel[1] data:\nFE FF 03 40 93 06 00 00", 0, 0)
        assertEquals(510, snapshot.packTemps[0].raw)
        assertEquals(ReadingStatus.INVALID, snapshot.packTemps[1].status)
        assertEquals(ReadingStatus.MISSING, snapshot.soc.status)
        val inconsistentSnapshot = snapshot.copy(packTemps = snapshot.packTemps.toMutableList().apply {
            this[3] = Reading(104, Double.NaN, ReadingStatus.VALID)
        })
        val history = TempHistory()

        history.addSnapshot(sample, 1_000L)
        history.addSnapshot(inconsistentSnapshot, 2_000L)

        assertEquals(
            TempPoint(2_000L, min = null, max = null, inlet = null, outlet = 12.5, soc = null),
            history.snapshot(2_000L).last()
        )
    }

    @Test
    fun marksOnlyTheFirstSampleAfterAnInterruptedCapture() {
        val history = TempHistory()
        history.addSnapshot(sample, 1_000L)
        history.markGap()
        history.markGap()

        history.addSnapshot(sample, 2_000L)
        history.addSnapshot(sample, 3_000L)

        assertEquals(listOf(false, true, false), history.snapshot(3_000L).map { it.breakBefore })
    }

    @Test
    fun expiresHistoryAtTheRollingWindowAndClearsItOnAClockRollback() {
        val history = TempHistory()
        history.addSnapshot(sample, 10_000L)
        history.addSnapshot(sample, 20_000L)
        assertEquals(listOf(10_000L), history.snapshot(15_000L).map { it.timeMs })
        assertEquals(listOf(10_000L, 20_000L), history.snapshot(1_810_000L).map { it.timeMs })
        assertEquals(listOf(20_000L), history.snapshot(1_810_001L).map { it.timeMs })
        assertTrue(history.snapshot(1_820_001L).isEmpty())

        history.addSnapshot(sample, 15_000L)

        assertEquals(listOf(15_000L), history.snapshot(30_000L).map { it.timeMs })
    }

    @Test
    fun keepsTheLatestSamplesWhenManyAreCollectedWithinOneWindow() {
        val history = TempHistory()

        for (time in 1L..5_000L) history.addSnapshot(sample, time)

        val samples = history.snapshot(5_000L)
        assertEquals(1_801, samples.size)
        assertEquals(3_200L, samples.first().timeMs)
        assertEquals(5_000L, samples.last().timeMs)
        assertFalse(samples.last().breakBefore)
    }

    private val sample = EuParser.parse("CAN[514] channel[1] data:\nE8 FF 0F 00 00 00 00 00", 0, 0)
}
