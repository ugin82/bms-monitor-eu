package com.bms.monitor

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal data class SavedCsv(val fileName: String, val sizeBytes: Long)
internal class CsvLimitException(message: String) : IOException(message)

/** Accessed serially on the IO dispatcher. Each append closes the file before the next capture. */
internal class CsvLogger(private val directory: File) {
    class Recording internal constructor(internal val file: File) {
        val fileName: String get() = file.name
        internal var nextBatchId = 2L
    }

    fun list(): List<SavedCsv> = files().map { SavedCsv(it.name, it.length()) }

    fun start(snapshot: BmsSnapshot): Recording {
        val existing = files()
        if (existing.size >= MAX_FILES) {
            throw CsvLimitException("Достигнут предел в $MAX_FILES файлов. Освободите место в журнале CSV.")
        }
        val bytes = (EuCsv.HEADER + EuCsv.batch(1L, snapshot)).toByteArray(Charsets.UTF_8)
        checkTotalSize(existing, bytes.size)
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create CSV directory")
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        directory.listFiles { file -> PARTIAL_NAME.matches(file.name) }?.forEach { it.delete() }
        val pending = File.createTempFile("BMS_EU_${timestamp}_", ".partial", directory)
        val file = File(directory, pending.nameWithoutExtension + ".csv")
        try {
            pending.writeBytes(bytes)
            if (file.exists() || !pending.renameTo(file)) throw IOException("Cannot save initial CSV batch")
        } finally {
            pending.delete()
        }
        return Recording(file)
    }

    fun append(recording: Recording, snapshot: BmsSnapshot) {
        val bytes = EuCsv.batch(recording.nextBatchId, snapshot).toByteArray(Charsets.UTF_8)
        val size = recording.file.length()
        if (size + bytes.size > MAX_FILE_BYTES) {
            throw CsvLimitException("Достигнут предел 20 МиБ для этого файла. Запись остановлена.")
        }
        checkTotalSize(files(), bytes.size)
        RandomAccessFile(recording.file, "rw").use { file ->
            try {
                file.seek(size)
                file.write(bytes)
            } catch (failure: IOException) {
                try {
                    file.setLength(size)
                } catch (rollbackFailure: IOException) {
                    failure.addSuppressed(rollbackFailure)
                }
                throw failure
            }
        }
        recording.nextBatchId++
    }

    fun savedFile(name: String): File = files().firstOrNull { it.name == name }
        ?: throw IOException("CSV file is missing")

    fun delete(name: String) {
        if (!savedFile(name).delete()) throw IOException("Cannot remove CSV file")
    }

    private fun files(): List<File> {
        if (!directory.exists()) return emptyList()
        val found = directory.listFiles { file -> file.isFile && NAME.matches(file.name) }
            ?: throw IOException("Cannot read CSV directory")
        return found.sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })
    }

    private fun checkTotalSize(files: List<File>, bytesToWrite: Int) {
        if (files.sumOf(File::length) + bytesToWrite > MAX_TOTAL_BYTES) {
            throw CsvLimitException("Журналы занимают 100 МиБ. Освободите место в журнале CSV.")
        }
    }

    private companion object {
        const val MAX_FILES = 32
        const val MAX_FILE_BYTES = 20L * 1024L * 1024L
        const val MAX_TOTAL_BYTES = 100L * 1024L * 1024L
        val NAME = Regex("BMS_EU_\\d{8}_\\d{6}_-?\\d+\\.csv")
        val PARTIAL_NAME = Regex("BMS_EU_\\d{8}_\\d{6}_-?\\d+\\.partial")
    }
}
