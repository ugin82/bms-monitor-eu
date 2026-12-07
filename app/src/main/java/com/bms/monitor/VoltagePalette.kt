package com.bms.monitor

data class VoltageSummary(
    val minimum: Double,
    val maximum: Double,
    val average: Double,
    val count: Int
)

object VoltagePalette {
    private const val RED = 0xE62828
    private const val GREEN = 0x28C846
    private const val OPAQUE_ALPHA = -0x1000000
    private const val RED_SPREAD_VOLTS = 0.040

    fun summarize(cells: List<IndexedReading>): VoltageSummary? {
        val voltages = cells.mapNotNull { (_, reading) ->
            reading.value?.takeIf { reading.status == ReadingStatus.VALID && it > 0.0 && it <= 5.0 }
        }
        val minimum = voltages.minOrNull() ?: return null
        val maximum = voltages.max()
        val average = voltages.average().coerceIn(minimum, maximum)
        return VoltageSummary(minimum, maximum, average, voltages.size)
    }

    fun cellColor(volts: Double, summary: VoltageSummary): Int {
        val spread = summary.maximum - summary.minimum
        val fraction = if (spread > 0.0) ((volts - summary.minimum) / spread).toFloat() else 0.5f
        return interpolate(RED, GREEN, fraction.coerceIn(0f, 1f))
    }

    fun imbalanceColor(spreadVolts: Double): Int {
        val fraction = (spreadVolts / RED_SPREAD_VOLTS).coerceIn(0.0, 1.0).toFloat()
        return interpolate(GREEN, RED, fraction)
    }

    fun deviationMv(volts: Double, summary: VoltageSummary): Double =
        (volts - summary.average) * 1000.0

    private fun interpolate(from: Int, to: Int, fraction: Float): Int {
        fun channel(shift: Int): Int {
            val start = (from shr shift) and 0xFF
            val end = (to shr shift) and 0xFF
            return (start + (end - start) * fraction).toInt() shl shift
        }
        return OPAQUE_ALPHA or channel(16) or channel(8) or channel(0)
    }
}
