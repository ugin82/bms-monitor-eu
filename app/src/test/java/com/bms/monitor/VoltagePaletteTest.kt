package com.bms.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoltagePaletteTest {
    @Test
    fun summarizesSavedEuCapture() {
        val capture = checkNotNull(javaClass.getResourceAsStream("/eu_capture01.txt"))
            .bufferedReader().use { it.readText() }
        val snapshot = EuParser.parse(capture, 10, 16)
        val summary = checkNotNull(VoltagePalette.summarize(snapshot.cells))

        assertEquals(96, summary.count)
        assertEquals(4.069, summary.minimum, 1e-9)
        assertEquals(4.091, summary.maximum, 1e-9)
        assertEquals(4.085104166667, summary.average, 1e-9)
        assertEquals(0xFFE62828.toInt(), VoltagePalette.cellColor(summary.minimum, summary))
        assertEquals(0xFF28C846.toInt(), VoltagePalette.cellColor(summary.maximum, summary))
        assertEquals(0xFF907035.toInt(), VoltagePalette.imbalanceColor(summary.maximum - summary.minimum))
    }

    @Test
    fun computesSignedDeviationFromTheMeanOfValidReadings() {
        val summary = checkNotNull(VoltagePalette.summarize(listOf(
            cell(1, 4.000),
            cell(2, 4.005),
            cell(96, 4.040)
        ) + excludedReadings()))

        assertEquals(3, summary.count)
        assertEquals(4.000, summary.minimum, 1e-9)
        assertEquals(4.040, summary.maximum, 1e-9)
        assertEquals(4.015, summary.average, 1e-9)
        assertEquals(-15.0, VoltagePalette.deviationMv(4.000, summary), 1e-9)
        assertEquals(0.0, VoltagePalette.deviationMv(4.015, summary), 1e-9)
        assertEquals(25.0, VoltagePalette.deviationMv(4.040, summary), 1e-9)
    }

    @Test
    fun usesTheMidpointColorForEqualVoltages() {
        val summary = checkNotNull(VoltagePalette.summarize(listOf(cell(1, 4.1), cell(96, 4.1))))

        assertEquals(0xFF877837.toInt(), VoltagePalette.cellColor(4.1, summary))
        assertEquals(0.0, VoltagePalette.deviationMv(4.1, summary), 1e-9)
    }

    @Test
    fun interpolatesColorAcrossTheObservedRange() {
        val summary = checkNotNull(VoltagePalette.summarize(listOf(cell(1, 4.06), cell(96, 4.10))))

        assertEquals(0xFF877837.toInt(), VoltagePalette.cellColor(4.08, summary))
        assertEquals(0xFFB6502F.toInt(), VoltagePalette.cellColor(4.07, summary))
        assertEquals(0xFFE62828.toInt(), VoltagePalette.cellColor(4.05, summary))
        assertEquals(0xFF28C846.toInt(), VoltagePalette.cellColor(4.11, summary))
    }

    @Test
    fun colorsImbalanceFromGreenToRedAtFortyMillivolts() {
        assertEquals(0xFF28C846.toInt(), VoltagePalette.imbalanceColor(0.0))
        assertEquals(0xFF877837.toInt(), VoltagePalette.imbalanceColor(0.020))
        assertEquals(0xFFE62828.toInt(), VoltagePalette.imbalanceColor(0.040))
        assertEquals(0xFFE62828.toInt(), VoltagePalette.imbalanceColor(0.070))
    }

    @Test
    fun yieldsNoSummaryWithoutUsableVoltages() {
        assertNull(VoltagePalette.summarize(emptyList()))
        assertNull(VoltagePalette.summarize(excludedReadings()))
    }

    private fun excludedReadings() = listOf(
        IndexedReading(3, Reading(null, null, ReadingStatus.MISSING)),
        IndexedReading(4, Reading(8191, null, ReadingStatus.INVALID)),
        IndexedReading(5, Reading(0, 0.0, ReadingStatus.INVALID)),
        IndexedReading(6, Reading(5000, 5.0, ReadingStatus.INVALID)),
        IndexedReading(7, Reading(0, 0.0, ReadingStatus.VALID)),
        IndexedReading(8, Reading(null, null, ReadingStatus.VALID)),
        cell(9, Double.NaN),
        cell(10, Double.POSITIVE_INFINITY),
        cell(11, -0.1),
        cell(12, 5.001)
    )

    private fun cell(index: Int, value: Double) =
        IndexedReading(index, Reading(null, value, ReadingStatus.VALID))
}
