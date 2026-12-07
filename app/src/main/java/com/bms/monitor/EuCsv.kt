package com.bms.monitor

internal const val CELL_PROTOCOL_SLOTS = 96
internal const val SENSOR_PROTOCOL_SLOTS = 48

internal object EuCsv {
    const val HEADER = "schema_version,vehicle_profile,cell_protocol_slots,sensor_protocol_slots," +
        "batch_id,started_at_epoch_ms,completed_at_epoch_ms,kind,index,field,raw,value,unit,status,detail\r\n"

    private val packFields = listOf("temp_max", "temp_min", "temp_avg", "coolant_inlet", "coolant_outlet")

    fun batch(batchId: Long, snapshot: BmsSnapshot): String = buildString {
        val prefix = "1,EU_EV_106_KWH,$CELL_PROTOCOL_SLOTS,$SENSOR_PROTOCOL_SLOTS," +
            "$batchId,${snapshot.startedAtMs},${snapshot.completedAtMs},"

        fun row(
            kind: String,
            index: Int? = null,
            field: String = "",
            raw: Int? = null,
            value: Double? = null,
            unit: String = "",
            status: String,
            detail: String = ""
        ) {
            append(prefix)
            append(listOf(kind, index ?: "", field, raw ?: "", value ?: "", unit, status, escape(detail))
                .joinToString(","))
            append("\r\n")
        }

        fun reading(kind: String, value: Reading, unit: String, index: Int? = null, field: String = "") {
            row(kind, index, field, value.raw, value.value.takeIf { value.status == ReadingStatus.VALID },
                unit, value.status.name.lowercase())
        }

        row("batch", status = "captured")
        snapshot.cells.forEach { reading("cell", it.reading, "V", index = it.index) }
        snapshot.sensors.forEach { reading("sensor", it.reading, "degC", index = it.index) }
        snapshot.packTemps.zip(packFields).forEach { (value, field) ->
            reading("pack", value, "degC", field = field)
        }
        reading("pack", snapshot.soc, "%", field = "soc")
        reading("pack", snapshot.soh, "%", field = "soh")
        reading("pack", snapshot.soe, "%", field = "soe")
        row("pack", field = "isolation", raw = snapshot.isolationRaw,
            status = if (snapshot.isolationRaw == null) "missing" else "received")
        snapshot.cellPages.sorted().forEach { row("cell_page", it, status = "received") }
        snapshot.sensorPages.sorted().forEach { row("sensor_page", it, status = "received") }
        snapshot.warnings.forEach { row("warning", status = "warning", detail = it) }
    }

    private fun escape(text: String): String {
        val safe = if (text.trimStart().firstOrNull() in listOf('=', '+', '-', '@')) "'$text" else text
        return if (safe.any { it in ",\"\r\n" }) "\"${safe.replace("\"", "\"\"")}\"" else safe
    }
}
