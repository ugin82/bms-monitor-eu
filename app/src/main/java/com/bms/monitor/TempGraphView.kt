package com.bms.monitor

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** Battery temperature and SOC over a rolling 30-minute window. */
class TempGraphView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {
    private var points = emptyList<TempPoint>()
    private val density = resources.displayMetrics.density
    private val labelSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 16f, resources.displayMetrics)
    private val backgroundPaint = Paint().apply { color = Color.rgb(13, 15, 20) }
    private val gridPaint = Paint().apply {
        color = Color.rgb(35, 40, 51)
        strokeWidth = dp(1f)
    }
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(90, 100, 114)
        strokeWidth = dp(1.5f)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(167, 190, 205)
        textSize = labelSize
    }

    private inner class Series(val label: String, color: Int, private val reading: (TempPoint) -> Double?) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            strokeWidth = dp(2f)
            textSize = labelSize
        }

        fun value(point: TempPoint): Double? = reading(point)?.takeIf(Double::isFinite)
    }

    private val temperatureSeries = listOf(
        Series("Макс.", Color.rgb(255, 112, 67), TempPoint::max),
        Series("Мин.", Color.rgb(79, 195, 247), TempPoint::min),
        Series("Вход ОЖ", Color.rgb(77, 182, 172), TempPoint::inlet),
        Series("Выход ОЖ", Color.rgb(186, 104, 200), TempPoint::outlet)
    )
    private val socSeries = Series("SOC", Color.rgb(240, 98, 146)) { it.soc?.takeIf { value -> value in 0.0..100.0 } }
    private val series = temperatureSeries + socSeries

    init {
        contentDescription = "График температуры батареи и SOC за 30 минут"
    }

    fun setPoints(points: List<TempPoint>) {
        this.points = points.sortedBy(TempPoint::timeMs)
        refresh()
    }

    fun refresh() = invalidate()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), backgroundPaint)

        val legendBaseline = drawLegend(canvas)
        val plot = PlotArea(
            left = labelPaint.measureText("-000.0") + dp(12f),
            top = legendBaseline + labelSize + dp(13f),
            right = width - labelPaint.measureText("100.0") - dp(12f),
            bottom = height - labelSize - dp(12f)
        )
        if (plot.width <= 0f || plot.height <= 0f) return

        val now = SystemClock.elapsedRealtime()
        val visible = points.inHistoryWindow(now)
        val temperatures = range(visible, temperatureSeries)
        val soc = range(visible, listOf(socSeries))?.withinPercent()
        val temperatureAxis = temperatures ?: EMPTY_AXIS
        val socAxis = soc ?: EMPTY_AXIS
        drawGrid(canvas, plot, temperatureAxis, socAxis)

        if (temperatures == null && soc == null) {
            val message = "Нет данных"
            val x = plot.left + (plot.width - labelPaint.measureText(message)) / 2f
            canvas.drawText(message, x, plot.top + (plot.height + labelSize) / 2f, labelPaint)
            return
        }

        for (item in temperatureSeries) drawSeries(canvas, visible, item, plot, temperatureAxis, now)
        drawSeries(canvas, visible, socSeries, plot, socAxis, now)
    }

    private fun drawLegend(canvas: Canvas): Float {
        val inset = dp(6f)
        var x = inset
        var y = labelSize + dp(4f)
        for (item in series) {
            val labelWidth = item.paint.measureText(item.label)
            if (x > inset && x + labelWidth > width - inset) {
                x = inset
                y += labelSize + dp(5f)
            }
            canvas.drawText(item.label, x, y, item.paint)
            x += labelWidth + dp(14f)
        }
        return y
    }

    private fun drawGrid(canvas: Canvas, plot: PlotArea, temperature: Axis, soc: Axis) {
        val labelOffset = labelSize / 3f
        val leftLabel = dp(5f)
        val rightLabel = plot.right + dp(5f)
        val unitBaseline = plot.top - dp(5f)
        canvas.drawText("°C", leftLabel, unitBaseline, labelPaint)
        canvas.drawText("%", rightLabel, unitBaseline, labelPaint)

        val timeLabelWidth = max(labelPaint.measureText("−30 мин"), labelPaint.measureText("Сейчас")) + dp(5f)
        val increments = TIME_INTERVAL_COUNTS.firstOrNull { it * timeLabelWidth <= plot.width } ?: 1
        for (step in 0..increments) {
            val fraction = step.toFloat() / increments
            val x = plot.left + plot.width * fraction
            val minutes = TEMP_HISTORY_MINUTES - TEMP_HISTORY_MINUTES * step / increments
            val label = if (minutes == 0) "Сейчас" else "−$minutes мин"
            canvas.drawLine(x, plot.top, x, plot.bottom, gridPaint)
            canvas.drawText(label, x - labelPaint.measureText(label) / 2f, plot.bottom + labelSize + dp(3f), labelPaint)
        }
        val percentFormat = if (soc.span < 10) "%.1f" else "%.0f"
        val locale = Locale.getDefault()
        val valueIncrements = (plot.height / (labelSize + dp(4f))).toInt().coerceIn(1, 5)
        for (step in 0..valueIncrements) {
            val fraction = step.toDouble() / valueIncrements
            val y = (plot.bottom - plot.height * fraction).toFloat()
            canvas.drawLine(plot.left, y, plot.right, y, gridPaint)
            canvas.drawText(String.format(locale, "%.1f", temperature.at(fraction)), leftLabel, y + labelOffset, labelPaint)
            canvas.drawText(String.format(locale, percentFormat, soc.at(fraction)), rightLabel, y + labelOffset, labelPaint)
        }

        canvas.drawLine(plot.left, plot.top, plot.left, plot.bottom, axisPaint)
        canvas.drawLine(plot.right, plot.top, plot.right, plot.bottom, axisPaint)
        canvas.drawLine(plot.left, plot.bottom, plot.right, plot.bottom, axisPaint)
    }

    private fun drawSeries(canvas: Canvas, points: List<TempPoint>, series: Series, plot: PlotArea, axis: Axis, now: Long) {
        var previous: TempPoint? = null
        var previousX = 0f
        var previousY = 0f
        for (point in points) {
            val value = series.value(point)
            if (value == null) {
                previous = null
                continue
            }
            val x = (plot.right - (now - point.timeMs).toDouble() / TEMP_HISTORY_WINDOW_MS * plot.width).toFloat()
            val y = (plot.bottom - (value - axis.low) / axis.span * plot.height).toFloat()
            if (previous != null && !point.breakBefore && point.timeMs - previous.timeMs <= MAX_LINE_GAP_MS) {
                canvas.drawLine(previousX, previousY, x, y, series.paint)
            }
            canvas.drawCircle(x, y, dp(2.5f), series.paint)
            previous = point
            previousX = x
            previousY = y
        }
    }

    private fun range(points: List<TempPoint>, series: List<Series>): Axis? {
        var low = Double.POSITIVE_INFINITY
        var high = Double.NEGATIVE_INFINITY
        for (point in points) {
            for (item in series) {
                val value = item.value(point) ?: continue
                low = min(low, value)
                high = max(high, value)
            }
        }
        if (low > high) return null
        val span = max(high - low, 4.0) * 1.16
        return Axis((low + high - span) / 2.0, span)
    }

    private fun dp(value: Float): Float = value * density

    private data class Axis(val low: Double, val span: Double) {
        fun at(fraction: Double): Double = low + span * fraction

        fun withinPercent(): Axis {
            val width = min(span, 100.0)
            return Axis(low.coerceIn(0.0, 100.0 - width), width)
        }
    }

    private data class PlotArea(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
    }

    private companion object {
        val EMPTY_AXIS = Axis(0.0, 100.0)
        val TIME_INTERVAL_COUNTS = listOf(6, 3, 2)
        const val MAX_LINE_GAP_MS = 2 * 60_000L
    }
}
