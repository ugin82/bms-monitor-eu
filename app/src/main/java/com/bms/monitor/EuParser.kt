package com.bms.monitor

/** Decodes read-only vnsMonitorCan output using the EU H97 channel 1 schema. */
object EuParser {
    private const val CELL_PAGE_COUNT = 24
    private const val SENSOR_PAGE_COUNT = 8
    private const val CELLS_PER_PAGE = 4
    private const val SENSORS_PER_PAGE = 6

    private val header = Regex("""CAN\[(304|514|574|584|594)\] channel\[1\] data:[ \t]*""")
    private val payload = Regex(
        """[ \t]*((?:[0-9a-fA-F]{2}[ \t]+){7}[0-9a-fA-F]{2})(?:[ \t]+time [0-9]+[ \t]*,canCount[ \t]*=[ \t]*[0-9]+)?[ \t]*"""
    )
    private val byteSeparator = Regex("""[ \t]+""")
    private val missing = Reading(null, null, ReadingStatus.MISSING)

    fun parse(stdout: String, startedAtMs: Long, completedAtMs: Long): BmsSnapshot {
        val fixedFrames = mutableMapOf<String, Long>()
        val cellFrames = mutableMapOf<Int, Long>()
        val sensorFrames = mutableMapOf<Int, Long>()
        val warnings = linkedSetOf<String>()

        for ((headerLine, payloadLine) in stdout.lineSequence().zipWithNext()) {
            val id = header.matchEntire(headerLine)?.groupValues?.get(1) ?: continue
            val frame = decodeFrame(payloadLine) ?: continue
            when (id) {
                "594" -> storePage(id, frame, CELL_PAGE_COUNT, cellFrames, warnings)
                "584" -> storePage(id, frame, SENSOR_PAGE_COUNT, sensorFrames, warnings)
                else -> fixedFrames[id] = frame
            }
        }

        // Pack temperatures use the upstream 0x1FF sentinel. Unlike module temperatures,
        // the status of raw 0x1FE for the EU pack frame has not been confirmed.
        val packTemps = List(5) { position ->
            temperature(fixedFrames["304"], 1 + position * 9, validRange = 0..510)
        }
        if (packTemps.any { it.raw == 510 }) {
            warnings += "0x304: значение raw 510 требует проверки"
        }
        val metric = fixedFrames["514"]

        return BmsSnapshot(
            startedAtMs = startedAtMs,
            completedAtMs = completedAtMs,
            cells = List(CELL_PAGE_COUNT * CELLS_PER_PAGE) { position ->
                val frame = cellFrames[position / CELLS_PER_PAGE]
                val startBit = 9 + 13 * (position % CELLS_PER_PAGE)
                val value = reading(frame, startBit, 13, 1..5000) { it / 1000.0 }
                IndexedReading(position + 1, value)
            },
            sensors = List(SENSOR_PAGE_COUNT * SENSORS_PER_PAGE) { position ->
                val frame = sensorFrames[position / SENSORS_PER_PAGE]
                val startBit = 9 + 9 * (position % SENSORS_PER_PAGE)
                IndexedReading(position + 1, temperature(frame, startBit, validRange = 0..509))
            },
            packTemps = packTemps,
            soc = percent(metric, 1),
            soh = percent(metric, 11),
            soe = percent(metric, 21),
            isolationRaw = fixedFrames["574"]?.let { bits(it, 1, 16) },
            cellPages = cellFrames.keys.toSet(),
            sensorPages = sensorFrames.keys.toSet(),
            warnings = warnings.toList()
        )
    }

    private fun decodeFrame(line: String): Long? {
        val octets = payload.matchEntire(line)?.groupValues?.get(1) ?: return null
        var frame = 0L
        octets.split(byteSeparator).forEachIndexed { index, octet ->
            frame = frame or (octet.toLong(16) shl (index * 8))
        }
        return frame
    }

    private fun storePage(
        id: String,
        frame: Long,
        pageCount: Int,
        destination: MutableMap<Int, Long>,
        warnings: MutableSet<String>
    ) {
        val page = bits(frame, 1, 8)
        if (page < pageCount) {
            destination[page] = frame
        } else {
            warnings += "0x$id: страница $page за пределами схемы (0–${pageCount - 1})"
        }
    }

    private fun temperature(frame: Long?, startBit: Int, validRange: IntRange): Reading =
        reading(frame, startBit, 9, validRange) { it * 0.5 - 40 }

    private fun percent(frame: Long?, startBit: Int): Reading =
        reading(frame, startBit, 10, 0..1000) { it / 10.0 }

    private inline fun reading(
        frame: Long?,
        startBit: Int,
        bitLength: Int,
        validRange: IntRange,
        convert: (Int) -> Double
    ): Reading {
        val raw = frame?.let { bits(it, startBit, bitLength) } ?: return missing
        return if (raw in validRange) Reading(raw, convert(raw), ReadingStatus.VALID)
        else Reading(raw, null, ReadingStatus.INVALID)
    }

    // H97 numbers bits from 1; the first byte of a frame holds the least significant bits.
    private fun bits(frame: Long, startBit: Int, bitLength: Int): Int =
        ((frame ushr (startBit - 1)) and ((1L shl bitLength) - 1)).toInt()
}
