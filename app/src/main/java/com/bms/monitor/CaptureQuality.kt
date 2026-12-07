package com.bms.monitor

internal data class CaptureQuality(val incomplete: Boolean, val message: String) {
    companion object {
        fun assess(snapshot: BmsSnapshot, expectedSensors: Int, windowSeconds: Int): CaptureQuality {
            require(expectedSensors in 1..SENSOR_PROTOCOL_SLOTS)
            val missing = mutableListOf<String>()
            fun received(readings: List<Reading>) = readings.count { it.status != ReadingStatus.MISSING }
            val cells = (1..CELL_PROTOCOL_SLOTS).map { index -> snapshot.cells.firstOrNull { it.index == index }?.reading }
            val sensors = (1..expectedSensors).map { index -> snapshot.sensors.firstOrNull { it.index == index }?.reading }
            val receivedCells = cells.count { it != null && it.status != ReadingStatus.MISSING }
            val receivedSensors = sensors.count { it != null && it.status != ReadingStatus.MISSING }
            if (receivedCells < CELL_PROTOCOL_SLOTS) missing += "напряжения $receivedCells/$CELL_PROTOCOL_SLOTS"
            if (receivedSensors < expectedSensors) missing += "датчики температуры $receivedSensors/$expectedSensors"
            if (received(snapshot.packTemps) < 5) missing += "температуры батареи ${received(snapshot.packTemps)}/5"
            val metrics = listOf(snapshot.soc, snapshot.soh, snapshot.soe)
            if (received(metrics) < 3) missing += "SOC/SOH/SOE ${received(metrics)}/3"
            if (snapshot.isolationRaw == null) missing += "нет изоляции"
            val invalid = (cells.filterNotNull() + sensors.filterNotNull() + snapshot.packTemps + metrics)
                .count { it.status == ReadingStatus.INVALID }
            val parts = mutableListOf<String>()
            if (missing.isNotEmpty()) {
                parts += "Неполный снимок за $windowSeconds с: ${missing.joinToString("; ")}. " +
                    "Увеличьте окно сбора в настройках. Если пропуски сохраняются, проверьте доступность данных и число датчиков."
            }
            if (invalid > 0) parts += "Недействительных значений BMS: $invalid. Они получены; увеличение окна не гарантирует их исправления."
            return CaptureQuality(missing.isNotEmpty(), parts.joinToString("\n"))
        }
    }
}
