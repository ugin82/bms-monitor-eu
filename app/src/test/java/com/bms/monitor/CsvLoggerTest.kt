package com.bms.monitor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile

class CsvLoggerTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun writesFirstCaptureOnceAndRetainsBothIndependentBatchesAcrossLoggerRecreation() {
        val directory = folder.newFolder()
        val logger = CsvLogger(directory)
        val first = snapshot(1000L, 7000L, Reading(3678, 3.678, ReadingStatus.VALID))
        val second = snapshot(17000L, 23000L, Reading(null, null, ReadingStatus.MISSING))
        val recording = logger.start(first)
        logger.append(recording, second)

        val restarted = CsvLogger(directory)
        assertEquals(listOf(recording.fileName), restarted.list().map { it.fileName })
        val rows = restarted.savedFile(recording.fileName).readLines()
        assertEquals(1, rows.count { it.startsWith("schema_version,") })
        assertEquals(1, rows.count { it.contains(",1,1000,7000,batch,") })
        assertEquals(1, rows.count { it.contains(",2,17000,23000,batch,") })
        assertEquals(1, rows.count { it.contains(",1,1000,7000,cell,9,,3678,3.678,V,valid,") })
        assertEquals(1, rows.count { it.contains(",2,17000,23000,cell,9,,,,V,missing,") })
    }

    @Test
    fun stoppingAtFileSizeLimitPreservesAlreadyRecordedBytes() {
        val logger = CsvLogger(folder.newFolder())
        val snapshot = snapshot(1000L, 7000L, Reading(3678, 3.678, ReadingStatus.VALID))
        val recording = logger.start(snapshot)
        val file = logger.savedFile(recording.fileName)
        val firstBatch = file.readBytes()
        val limit = 20L * 1024L * 1024L
        RandomAccessFile(file, "rw").use { it.setLength(limit) }

        assertThrows(CsvLimitException::class.java) { logger.append(recording, snapshot) }
        assertEquals(limit, file.length())
        val prefix = ByteArray(firstBatch.size)
        RandomAccessFile(file, "r").use { it.readFully(prefix) }
        assertTrue(firstBatch.contentEquals(prefix))
    }

    private fun snapshot(start: Long, end: Long, cell9: Reading): BmsSnapshot {
        val empty = EuParser.parse("", start, end)
        return empty.copy(cells = empty.cells.map { if (it.index == 9) it.copy(reading = cell9) else it })
    }
}
