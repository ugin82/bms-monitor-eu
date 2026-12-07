package com.bms.monitor

internal const val TEMP_HISTORY_MINUTES = 30
internal const val TEMP_HISTORY_WINDOW_MS = TEMP_HISTORY_MINUTES * 60_000L

/** One capture, timestamped with elapsed realtime. Missing values break individual series. */
data class TempPoint(
    val timeMs: Long,
    val min: Double?,
    val max: Double?,
    val inlet: Double?,
    val outlet: Double?,
    val soc: Double?,
    val breakBefore: Boolean = false
)

class TempHistory {
    private val points = ArrayDeque<TempPoint>()
    private var breakBeforeNext = false

    fun addSnapshot(snapshot: BmsSnapshot, elapsedMs: Long) {
        if (elapsedMs < (points.lastOrNull()?.timeMs ?: elapsedMs)) points.clear()
        points.addLast(TempPoint(
            timeMs = elapsedMs,
            min = snapshot.packTemps.getOrNull(1).trustedPackTemperature(),
            max = snapshot.packTemps.getOrNull(0).trustedPackTemperature(),
            inlet = snapshot.packTemps.getOrNull(3).trustedPackTemperature(),
            outlet = snapshot.packTemps.getOrNull(4).trustedPackTemperature(),
            soc = snapshot.soc.trustedValue()?.takeIf { it in 0.0..100.0 },
            breakBefore = breakBeforeNext
        ))
        breakBeforeNext = false

        val cutoff = elapsedMs - TEMP_HISTORY_WINDOW_MS
        while (points.size > MAX_POINTS || points.first().timeMs < cutoff) points.removeFirst()
    }

    fun markGap() {
        breakBeforeNext = true
    }

    fun snapshot(nowElapsedMs: Long): List<TempPoint> = points.inHistoryWindow(nowElapsedMs)

    private fun Reading?.trustedPackTemperature(): Double? {
        // The meaning of raw 510 in the EU pack temperature frame is unconfirmed.
        return if (this?.raw == 510) null else trustedValue()
    }

    private fun Reading?.trustedValue(): Double? =
        this?.value?.takeIf { status == ReadingStatus.VALID && it.isFinite() }

    private companion object {
        const val MAX_POINTS = 1_801
    }
}

internal fun Iterable<TempPoint>.inHistoryWindow(nowElapsedMs: Long): List<TempPoint> {
    val window = (nowElapsedMs - TEMP_HISTORY_WINDOW_MS)..nowElapsedMs
    return filter { it.timeMs in window }
}
