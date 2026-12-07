package com.bms.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EuParserTest {
    @Test
    fun keepsCellIndicesAcrossGapsAndIgnoresOtherChannels() {
        val stdout = listOf(
            frame("594", "17 FD CF FF FD 3F 00 08", channel = 1),
            frame("594", "00 A0 EF FF 8B 3E 00 00", channel = 1),
            frame("594", "17 5C B2 4B 7A C9 2F 09", channel = 2),
            frame("594", "18 A0 2F F4 89 BE D1 07", channel = 1)
        ).joinToString("\r\n")

        val snapshot = EuParser.parse(stdout, 10, 16)

        assertEquals((1..96).toList(), snapshot.cells.map { it.index })
        assertEquals(setOf(0, 23), snapshot.cellPages)
        assertEquals(listOf(4.0, null, 4.002, null), snapshot.cells.take(4).map { it.reading.value })
        assertInvalid(snapshot.cells[1].reading, 8191)
        assertInvalid(snapshot.cells[3].reading, 0)
        assertTrue(snapshot.cells.slice(4..91).all { it.reading.status == ReadingStatus.MISSING })
        assertEquals(listOf(4093, 4094, 4095, 4096), snapshot.cells.takeLast(4).map { it.reading.raw })
        assertTrue(snapshot.warnings.any { it.contains("24") })
    }

    @Test
    fun keepsSensorSlotsAndClassifiesSentinelsByFrameType() {
        val stdout = listOf(
            frame("584", "02 64 00 F8 FF 8F 27 0F"),
            frame("584", "07 64 CA 98 39 83 26 0D"),
            frame("304", "FE FF 03 40 93 06 00 00"),
            frame("514", "E8 FF 0F 00 00 00 00 00"),
            frame("574", "34 34 03 08 00 18 4A 00")
        ).joinToString("\n")

        val snapshot = EuParser.parse(stdout, 10, 16)

        assertEquals((1..48).toList(), snapshot.sensors.map { it.index })
        assertEquals(setOf(2, 7), snapshot.sensorPages)
        assertEquals(listOf(10.0, -40.0, null, null, 20.0, 20.5), snapshot.sensors.slice(12..17).map { it.reading.value })
        assertInvalid(snapshot.sensors[14].reading, 510)
        assertInvalid(snapshot.sensors[15].reading, 511)
        assertEquals(listOf(10.0, 10.5, 11.0, 11.5, 12.0, 12.5), snapshot.sensors.takeLast(6).map { it.reading.value })
        assertEquals(510, snapshot.packTemps[0].raw)
        assertEquals(215.0, snapshot.packTemps[0].value)
        assertTrue(snapshot.warnings.any { it.contains("510") })
        assertInvalid(snapshot.packTemps[1], 511)
        assertEquals(-40.0, snapshot.packTemps[2].value)
        assertEquals(100.0, snapshot.soc.value)
        assertInvalid(snapshot.soh, 1023)
        assertEquals(0.0, snapshot.soe.value)
        assertEquals(13364, snapshot.isolationRaw)
    }

    @Test
    fun distinguishesConservativeLimitsFromMissingData() {
        val stdout = listOf(
            frame("594", "00 01 00 71 26 4E 00 00"),
            frame("514", "E8 A7 EF 3F 00 00 00 00"),
            frame("584", "08 64 CA 98 39 83 26 0D")
        ).joinToString("\n")

        val snapshot = EuParser.parse(stdout, 10, 16)

        assertEquals(0.001, snapshot.cells[0].reading.value)
        assertEquals(5.0, snapshot.cells[1].reading.value)
        assertInvalid(snapshot.cells[2].reading, 5001)
        assertEquals(100.0, snapshot.soc.value)
        assertInvalid(snapshot.soh, 1001)
        assertInvalid(snapshot.soe, 1022)
        assertTrue(snapshot.sensorPages.isEmpty())
        assertTrue(snapshot.sensors.all { it.reading.status == ReadingStatus.MISSING })
        assertTrue(snapshot.warnings.any { it.contains("страница 8") })
        assertNull(snapshot.isolationRaw)
    }

    @Test
    fun onlyAcceptsExactPayloadAndUsesTheLastFrameInTheCurrentWindow() {
        val stdout = listOf(
            frame("514", "AA E6 6E E2 3F 64 BE 00"),
            frame("594", "00 A0 EF FF 8B 3E 00 00"),
            frame("594", "00 D7 6F FA 55 3F EB 07 time 1795947474 ,canCount = 10"),
            frame("594", "00 A0 EF FF 8B 3E 00 00 0F"),
            frame("594", "00 A0 EF FF 8B 3E 00\n00"),
            frame("594", "00 A0 EF FF 8B 3E 00 00 extraneous")
        ).joinToString("\n")

        val snapshot = EuParser.parse(stdout, 10, 16)
        val nextSnapshot = EuParser.parse(frame("594", "17 FD CF FF FD 3F 00 08"), 20, 26)

        assertEquals(listOf(4055, 4051, 4053, 4054), snapshot.cells.take(4).map { it.reading.raw })
        assertEquals(10L, snapshot.startedAtMs)
        assertEquals(16L, snapshot.completedAtMs)
        assertEquals(ReadingStatus.MISSING, nextSnapshot.cells[0].reading.status)
        assertNull(nextSnapshot.cells[0].reading.raw)
        assertEquals(setOf(23), nextSnapshot.cellPages)
        assertEquals(ReadingStatus.MISSING, nextSnapshot.soc.status)
        assertEquals(20L, nextSnapshot.startedAtMs)
        assertEquals(26L, nextSnapshot.completedAtMs)
    }

    @Test
    fun decodesSavedEuCapture() {
        val stdout = checkNotNull(javaClass.getResourceAsStream("/eu_capture01.txt"))
            .bufferedReader().use { it.readText() }

        val snapshot = EuParser.parse(stdout, 10, 16)

        assertEquals((0..23).toSet(), snapshot.cellPages)
        assertEquals(setOf(0, 1, 2), snapshot.sensorPages)
        assertTrue(snapshot.cells.all { it.reading.status == ReadingStatus.VALID })
        assertEquals(4069, snapshot.cells.mapNotNull { it.reading.raw }.min())
        assertEquals(4091, snapshot.cells.mapNotNull { it.reading.raw }.max())
        assertEquals(18, snapshot.sensors.count { it.reading.status == ReadingStatus.VALID })
        assertEquals(30, snapshot.sensors.count { it.reading.status == ReadingStatus.MISSING })
        assertEquals(listOf(14.0, 9.5, 12.0, 29.5, 24.0), snapshot.packTemps.map { it.value })
        assertEquals(809, snapshot.soc.raw)
        assertEquals(951, snapshot.soh.raw)
        assertEquals(680, snapshot.soe.raw)
        assertEquals(58623, snapshot.isolationRaw)
        assertTrue(snapshot.warnings.isEmpty())
    }

    private fun assertInvalid(reading: Reading, raw: Int) {
        assertEquals(ReadingStatus.INVALID, reading.status)
        assertEquals(raw, reading.raw)
        assertNull(reading.value)
    }

    private fun frame(id: String, payload: String, channel: Int = 1): String =
        "CAN[$id] channel[$channel] data:\n$payload"
}
