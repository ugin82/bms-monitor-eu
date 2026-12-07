package com.bms.monitor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatButton
import androidx.lifecycle.ViewModelProvider
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w1494dp-h568dp-land-190dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class MonitorLayoutApi28Test {
    @Test
    fun controlsFitShortLandscapeScreenAndRemainOutsideScrollingData() = checkLayout("190dpi")

    @Test
    @Config(qualifiers = "w1183dp-h450dp-land-hdpi")
    fun controlsAlsoFitWhenOwnerChooses240Dpi() = checkLayout("240dpi")

    private fun checkLayout(suffix: String) {
        RuntimeEnvironment.getApplication().getSharedPreferences("monitor_settings", Context.MODE_PRIVATE)
            .edit().clear().commit()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            val model = ViewModelProvider(activity)[MainViewModel::class.java]
            val capture = checkNotNull(javaClass.getResourceAsStream("/eu_capture01.txt"))
                .bufferedReader().use { it.readText() }
            val now = System.currentTimeMillis()
            model.acceptSnapshot(EuParser.parse(capture, now - 6000, now), SystemClock.elapsedRealtime())
            shadowOf(Looper.getMainLooper()).idle()
            val root = activity.window.decorView
            val buttons = root.descendants().filterIsInstance<AppCompatButton>().toList()
            val scroll = root.descendants().filterIsInstance<ScrollView>().single()
            val scrollPosition = IntArray(2).also { scroll.getLocationOnScreen(it) }
            for (button in buttons) {
                val position = IntArray(2).also { button.getLocationOnScreen(it) }
                assertTrue("Button outside screen: ${button.text}", position[1] >= 0 && position[1] + button.height <= root.height)
                assertTrue("Button overlaps data: ${button.text}", position[0] + button.width <= scrollPosition[0])
            }
            if (suffix == "190dpi") {
                val graph = root.descendants().filterIsInstance<TempGraphView>().single()
                val position = IntArray(2).also { graph.getLocationOnScreen(it) }
                assertTrue("History axis must fit at standard density", position[1] + graph.height <= root.height)
            }
            savePreview(root, "main-$suffix")
            val cellSection = root.descendants().single { it.tag == "cell_section" }
            scroll.scrollTo(0, cellSection.top)
            shadowOf(Looper.getMainLooper()).idle()
            val lastCell = root.descendants().single { it.tag == "voltage_cell_96" }
            val lastPosition = IntArray(2).also { lastCell.getLocationOnScreen(it) }
            assertTrue("All 96 cells should fit at $suffix", lastPosition[1] + lastCell.height <= root.height)
            savePreview(root, "cells-$suffix")
            scroll.scrollTo(0, 0)
            shadowOf(Looper.getMainLooper()).idle()
            buttons.single { it.text == "Настройки" }.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val dialog = ShadowDialog.getLatestDialog() as AlertDialog
            savePreview(dialog.window!!.decorView, "settings-$suffix")
            dialog.dismiss()
            val snapshot = model.state.value!!.snapshot!!
            model.acceptSnapshot(snapshot.copy(isolationRaw = null), windowSeconds = 1)
            shadowOf(Looper.getMainLooper()).idle()
            savePreview(root, "partial-$suffix")
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun savePreview(view: View, name: String) {
        assertTrue("Preview must be laid out", view.width > 0 && view.height > 0)
        val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(image))
        val output = File("build/ui-preview/$name.png")
        output.parentFile!!.mkdirs()
        output.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
        }
    }
}
