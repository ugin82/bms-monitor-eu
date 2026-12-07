package com.bms.monitor

enum class ReadingStatus { VALID, INVALID, MISSING }

data class Reading(val raw: Int?, val value: Double?, val status: ReadingStatus)

data class IndexedReading(val index: Int, val reading: Reading)

/** Values collected within one capture window, in schema order. */
data class BmsSnapshot(
    val startedAtMs: Long,
    val completedAtMs: Long,
    val cells: List<IndexedReading>,
    val sensors: List<IndexedReading>,
    /** Maximum, minimum, average, coolant inlet, coolant outlet in °C. */
    val packTemps: List<Reading>,
    val soc: Reading,
    val soh: Reading,
    val soe: Reading,
    val isolationRaw: Int?,
    val cellPages: Set<Int>,
    val sensorPages: Set<Int>,
    val warnings: List<String>
)
