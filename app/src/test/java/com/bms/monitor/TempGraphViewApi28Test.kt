package com.bms.monitor

import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w1024dp-h480dp-land-mdpi")
class TempGraphViewApi28Test {
    @Test
    fun drawsTheFourTemperatureSeriesAndSocWithTheirOwnYAxis() {
        ShadowSystemClock.advanceBy(Duration.ofMinutes(31))
        val now = SystemClock.elapsedRealtime()
        val canvas = draw(listOf(
            TempPoint(now - 30_000L, min = 8.0, max = 16.0, inlet = 26.0, outlet = 24.0, soc = 80.0),
            TempPoint(now, min = 10.0, max = 18.0, inlet = 24.0, outlet = 22.0, soc = 82.0)
        ))

        val series = listOf("Мин.", "Макс.", "Вход ОЖ", "Выход ОЖ", "SOC")
        val colors = series.map(canvas::colorOf)
        assertEquals(5, colors.toSet().size)
        for (color in colors) {
            assertEquals(2, canvas.dots.count { it.color == color })
            assertEquals(1, canvas.lines.count { it.color == color })
        }
        val percentLabel = canvas.labels.single { it.value == "%" }
        val temperatureLabel = canvas.labels.single { it.value == "°C" }
        assertTrue(percentLabel.x > temperatureLabel.x)
        val soc = canvas.lines.single { it.color == canvas.colorOf("SOC") }
        val min = canvas.lines.single { it.color == canvas.colorOf("Мин.") }
        assertEquals(min.startX, soc.startX, 0.01f)
        assertEquals(min.endX, soc.endX, 0.01f)
        assertTrue(soc.startY > soc.endY)
        assertTrue(soc.startY - soc.endY > min.startY - min.endY)
    }

    @Test
    fun aMissingSeriesValueOnlyBreaksItsLineAndAStopOrLongPauseBreaksAllLines() {
        ShadowSystemClock.advanceBy(Duration.ofMinutes(31))
        val now = SystemClock.elapsedRealtime()
        val canvas = draw(listOf(
            sample(now - 300_000L),
            sample(now - 290_000L).copy(min = null),
            sample(now - 280_000L),
            sample(now - 270_000L).copy(breakBefore = true),
            sample(now - 150_000L),
            sample(now - 10_000L)
        ))

        val minColor = canvas.colorOf("Мин.")
        val minDots = canvas.dots.filter { it.color == minColor }
        assertEquals(5, minDots.size)
        val minLine = canvas.lines.single { it.color == minColor }
        assertEquals(minDots[2].x, minLine.startX, 0.01f)
        assertEquals(minDots[3].x, minLine.endX, 0.01f)
        assertEquals(3, canvas.lines.count { it.color == canvas.colorOf("SOC") })
    }

    @Test
    fun onlyDrawsInWindowSamplesAndExpiresThemWhenRefreshed() {
        ShadowSystemClock.advanceBy(Duration.ofMinutes(31))
        val now = SystemClock.elapsedRealtime()
        val graph = createGraph(listOf(
            sample(now - 1_800_001L),
            sample(now - 1_800_000L),
            sample(now + 10_000L)
        ))

        val before = RecordingCanvas().also(graph::draw)
        assertEquals(1, before.dots.count { it.color == before.colorOf("SOC") })
        assertFalse(before.labels.any { it.value == "Нет данных" })

        ShadowSystemClock.advanceBy(Duration.ofMillis(1))
        graph.refresh()
        val after = RecordingCanvas().also(graph::draw)
        assertTrue(after.dots.isEmpty())
        assertTrue(after.labels.any { it.value == "Нет данных" })
    }

    private fun draw(points: List<TempPoint>): RecordingCanvas =
        RecordingCanvas().also(createGraph(points)::draw)

    private fun createGraph(points: List<TempPoint>): TempGraphView =
        TempGraphView(RuntimeEnvironment.getApplication()).apply {
            layout(0, 0, 720, 230)
            setPoints(points)
        }

    private fun sample(timeMs: Long) = TempPoint(timeMs, 9.5, 14.0, 29.5, 24.0, 80.9)

    private class RecordingCanvas : Canvas() {
        val lines = mutableListOf<Line>()
        val dots = mutableListOf<Dot>()
        val labels = mutableListOf<Label>()

        override fun drawLine(startX: Float, startY: Float, stopX: Float, stopY: Float, paint: Paint) {
            lines += Line(startX, startY, stopX, stopY, paint.color)
        }

        override fun drawCircle(cx: Float, cy: Float, radius: Float, paint: Paint) {
            dots += Dot(cx, paint.color)
        }

        override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
            labels += Label(text, x, paint.color)
        }

        fun colorOf(label: String): Int = labels.single { it.value == label }.color
    }

    private data class Line(val startX: Float, val startY: Float, val endX: Float, val endY: Float, val color: Int)
    private data class Dot(val x: Float, val color: Int)
    private data class Label(val value: String, val x: Float, val color: Int)
}
