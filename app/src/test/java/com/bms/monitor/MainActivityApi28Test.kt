package com.bms.monitor

import android.app.Activity
import android.content.Intent
import android.content.Context
import android.os.Bundle
import android.widget.RadioGroup
import android.widget.RadioButton
import android.widget.CheckBox
import kotlinx.coroutines.awaitCancellation
import org.junit.Before
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatButton
import androidx.appcompat.widget.AppCompatEditText
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "w1024dp-h480dp-land")
@LooperMode(LooperMode.Mode.PAUSED)
class MainActivityApi28Test {
    @Before
    fun resetSettings() {
        RuntimeEnvironment.getApplication().getSharedPreferences("monitor_settings", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun voltageCardsUseOriginalGradientAndMeanWithoutShiftingMissingIndicesOrKeepingStaleColors() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val model = ViewModelProvider(activity)[MainViewModel::class.java]
        try {
            val snapshot = EuParser.parse("", 10, 16).let { empty ->
                empty.copy(cells = empty.cells.map { entry ->
                    entry.copy(reading = when (entry.index) {
                        1 -> Reading(3800, 3.8, ReadingStatus.VALID)
                        2 -> Reading(8191, null, ReadingStatus.INVALID)
                        3 -> Reading(4000, 4.0, ReadingStatus.VALID)
                        96 -> Reading(4200, 4.2, ReadingStatus.VALID)
                        else -> entry.reading
                    })
                })
            }
            fun card(index: Int) = activity.views().filterIsInstance<LinearLayout>()
                .single { it.tag == "voltage_cell_$index" }
            fun cardColor(index: Int) = checkNotNull((card(index).background as GradientDrawable).color).defaultColor
            fun texts(index: Int) = card(index).descendants().filterIsInstance<TextView>().map { it.text.toString() }.toList()
            val neutral = cardColor(1)
            model.acceptSnapshot(snapshot, SystemClock.elapsedRealtime())

            assertEquals(Color.rgb(230, 40, 40), cardColor(1))
            assertEquals(Color.rgb(40, 200, 70), cardColor(96))
            assertEquals(neutral, cardColor(2))
            assertEquals(neutral, cardColor(4))
            assertTrue(texts(1).contains("Δ -200.0 мВ"))
            assertTrue(texts(3).contains("Δ +0.0 мВ"))
            assertTrue(texts(96).contains("Δ +200.0 мВ"))
            assertTrue(texts(2).contains("НД 8191"))
            assertTrue(texts(4).contains("—"))
            card(1).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val detail = ShadowDialog.getLatestDialog() as AlertDialog
            assertTrue(detail.window!!.decorView.descendants().filterIsInstance<TextView>().any {
                it.text.contains("Напряжение: 3.800 В") && it.text.contains("Δ -200.0 мВ")
            })
            detail.dismiss()
            assertTrue(activity.views().filterIsInstance<TextView>().any { it.text.contains("Сред. 4.000 В") })

            ShadowSystemClock.advanceBy(Duration.ofSeconds(21))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(neutral, cardColor(1))
            assertEquals(neutral, cardColor(96))
            assertTrue(texts(1).contains("Δ —"))
            assertFalse(activity.views().filterIsInstance<TextView>().any { it.text.contains("Сред. 4.000 В") })

            model.acceptSnapshot(snapshot, SystemClock.elapsedRealtime())
            assertEquals(Color.rgb(230, 40, 40), cardColor(1))
            model.stop()
            assertEquals(neutral, cardColor(1))
            assertTrue(texts(1).contains("Δ —"))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun capturedEuSnapshotsFeedHistoryAndStoppingBreaksTheNextSegment() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val model = ViewModelProvider(activity)[MainViewModel::class.java]
        try {
            assertEquals(1, activity.views().filterIsInstance<TempGraphView>().count())
            val capture = checkNotNull(javaClass.getResourceAsStream("/eu_capture01.txt"))
                .bufferedReader().use { it.readText() }
            val snapshot = EuParser.parse(capture, 10, 16)
            model.acceptSnapshot(snapshot, 1000)
            model.acceptSnapshot(snapshot, 17000)
            val points = checkNotNull(model.state.value).history
            assertEquals(2, points.size)
            assertEquals(14.0, points.last().max)
            assertEquals(9.5, points.last().min)
            assertEquals(80.9, points.last().soc)
            assertFalse(points.last().breakBefore)

            model.stop()
            model.acceptSnapshot(snapshot, 33000)
            val resumed = checkNotNull(model.state.value).history
            assertEquals(3, resumed.size)
            assertTrue(resumed.last().breakBefore)
            assertEquals(1000L, resumed.first().timeMs)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun settingsPersistAcrossActivityLaunchesAndCancelDoesNotOverwriteThem() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        assertFalse(activity.views().any { it is AppCompatEditText })
        assertNull(ViewModelProvider(activity)[MainViewModel::class.java].state.value?.mode)
        activity.button("Настройки").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        var dialog = ShadowDialog.getLatestDialog() as AlertDialog
        var password = dialog.window!!.decorView.descendants().filterIsInstance<AppCompatEditText>().single { it.tag == null }
        assertEquals("oelinux123", password.text.toString())
        assertTrue(password.transformationMethod is android.text.method.PasswordTransformationMethod)
        dialog.window!!.decorView.descendants().filterIsInstance<CheckBox>().single().performClick()
        assertNull(password.transformationMethod)
        password.setText("")
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        assertTrue(dialog.isShowing)
        val countInput = dialog.window!!.decorView.descendants().filterIsInstance<AppCompatEditText>().single { it.tag == "sensor_count" }
        assertEquals("18", countInput.text.toString())
        password.setText("custom password with spaces ")
        val hostInput = dialog.window!!.decorView.descendants().filterIsInstance<AppCompatEditText>().single { it.tag == "ssh_host" }
        val userInput = dialog.window!!.decorView.descendants().filterIsInstance<AppCompatEditText>().single { it.tag == "ssh_user" }
        assertEquals("172.16.100.20", hostInput.text.toString())
        assertEquals("root", userInput.text.toString())
        hostInput.setText("bad host")
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        assertTrue(dialog.isShowing)
        hostInput.setText("192.168.10.25")
        userInput.setText("diagnostic")
        countInput.setText("49")
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        assertTrue(dialog.isShowing)
        countInput.setText("24")
        val pauseInput = dialog.window!!.decorView.descendants().filterIsInstance<AppCompatEditText>().single { it.tag == "pause_seconds" }
        val windowInput = dialog.window!!.decorView.descendants().filterIsInstance<AppCompatEditText>().single { it.tag == "window_seconds" }
        assertEquals("10", pauseInput.text.toString())
        assertEquals("6", windowInput.text.toString())
        pauseInput.setText("61")
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        assertTrue(dialog.isShowing)
        pauseInput.setText("2")
        windowInput.setText("0")
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        assertTrue(dialog.isShowing)
        windowInput.setText("3")
        val choices = dialog.window!!.decorView.descendants().filterIsInstance<RadioGroup>().single()
        choices.check(choices.descendants().filterIsInstance<RadioButton>().single { it.tag == StartupAction.READ }.id)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        assertEquals("custom password with spaces ", MonitorSettings(activity).password)
        assertEquals(StartupAction.READ, MonitorSettings(activity).startupAction)
        assertEquals(24, MonitorSettings(activity).sensorCount)
        assertEquals(CaptureTiming(2, 3), MonitorSettings(activity).timing)
        assertEquals("192.168.10.25", MonitorSettings(activity).target.host)
        assertEquals("diagnostic", MonitorSettings(activity).target.user)
        assertTrue(activity.views().filterIsInstance<TextView>().any { it.text == "Датчики температуры · 24" })
        // 96 voltage positions plus only 24 selected temperature positions.
        assertEquals(120, activity.views().filterIsInstance<TextView>().count { it.text.matches(Regex("#\\d+")) })
        controller.pause().stop().destroy()

        // Prevent actual capture while verifying a freshly created screen loads persisted settings.
        val next = Robolectric.buildActivity(MainActivity::class.java).create()
        val model = ViewModelProvider(next.get())[MainViewModel::class.java]
        var suppliedPassword: String? = null
        model.captureSnapshot = { passwordValue, window, target -> assertEquals(3, window); assertEquals("192.168.10.25", target.host); assertEquals("diagnostic", target.user); suppliedPassword = passwordValue; EuParser.parse("", 10, 16) }
        next.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("custom password with spaces ", suppliedPassword)
        next.get().button("Настройки").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        dialog = ShadowDialog.getLatestDialog() as AlertDialog
        password = dialog.window!!.decorView.descendants().filterIsInstance<AppCompatEditText>().single { it.tag == null }
        assertEquals("custom password with spaces ", password.text.toString())
        password.setText("discard me")
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        assertEquals("custom password with spaces ", MonitorSettings(next.get()).password)
        next.pause().stop().destroy()
    }

    @Test
    fun automaticObservationStopsInBackgroundAndRestartsOnReturnButNotAfterStop() {
        MonitorSettings(RuntimeEnvironment.getApplication()).save("saved-secret", StartupAction.OBSERVE)
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        val activity = controller.get()
        val model = ViewModelProvider(activity)[MainViewModel::class.java]
        var captures = 0
        model.captureSnapshot = { passwordValue, _, _ ->
            assertEquals("saved-secret", passwordValue)
            captures++
            awaitCancellation()
        }
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, captures)
        assertEquals(MonitorMode.OBSERVE, model.state.value?.mode)
        assertFalse(activity.button("Считать").isEnabled)
        activity.button("Стоп").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(model.state.value?.mode)
        assertEquals(1, captures)
        controller.pause().stop().start().resume()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, captures)
        controller.pause().stop()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(model.state.value?.mode)
        controller.destroy()
    }

    @Test
    fun restoredActivityDoesNotRepeatAutomaticRead() {
        MonitorSettings(RuntimeEnvironment.getApplication()).save("saved-secret", StartupAction.READ)
        val controller = Robolectric.buildActivity(MainActivity::class.java).create(Bundle())
        val model = ViewModelProvider(controller.get())[MainViewModel::class.java]
        var captures = 0
        model.captureSnapshot = { _, _, _ -> captures++; EuParser.parse("", 10, 16) }
        controller.start().resume()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, captures)
        controller.pause().stop().destroy()
    }

    @Test
    fun cancellingAndroidDocumentPickerRetainsPreviouslySavedRecording() {
        val directory = File(RuntimeEnvironment.getApplication().filesDir, "bms_eu_csv")
        val logger = CsvLogger(directory)
        val name = logger.start(EuParser.parse("", 1000L, 7000L)).fileName
        val source = logger.savedFile(name)
        val original = source.readBytes().toList()
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        try {
            val viewModel = ViewModelProvider(activity)[MainViewModel::class.java]
            waitFor { viewModel.state.value?.files?.any { it.fileName == name } == true }
            activity.button("Журнал CSV").performClick()
            val archive = ShadowDialog.getLatestDialog() as AlertDialog
            val list = requireNotNull(archive.listView)
            val item = (0 until list.count).first { list.adapter.getItem(it).toString().startsWith(name) }
            list.performItemClick(View(activity), item, item.toLong())
            (ShadowDialog.getLatestDialog() as AlertDialog)
                .getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            val request = shadowOf(activity).nextStartedActivityForResult
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, request.intent.action)
            assertEquals("text/csv", request.intent.type)
            assertEquals(name, request.intent.getStringExtra(Intent.EXTRA_TITLE))

            MonitorSettings(activity).save("saved-secret", StartupAction.OBSERVE)
            var captures = 0
            viewModel.captureSnapshot = { _, _, _ -> captures++; awaitCancellation() }
            controller.pause().stop().start().resume()
            shadowOf(activity).receiveResult(request.intent, Activity.RESULT_CANCELED, null)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(viewModel.state.value?.archiveMessage.orEmpty().contains("Экспорт отменён"))
            assertEquals(original, source.readBytes().toList())
            assertEquals(0, captures)
        } finally {
            controller.pause().stop().destroy()
            logger.delete(name)
        }
    }

    @Test
    fun observationUsesConfiguredPauseAndKeepsIncompleteWarningUntilFullCaptureArrives() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val model = ViewModelProvider(controller.get())[MainViewModel::class.java]
        val capture = checkNotNull(javaClass.getResourceAsStream("/eu_capture01.txt"))
            .bufferedReader().use { it.readText() }
        val full = EuParser.parse(capture, 1000, 7000)
        var calls = 0
        val captureTimes = mutableListOf<Long>()
        model.captureSnapshot = { _, window, _ ->
            assertEquals(2, window)
            captureTimes += SystemClock.uptimeMillis()
            calls++
            if (calls == 1) full.copy(isolationRaw = null) else full
        }
        try {
            model.start(MonitorMode.OBSERVE, "test", CaptureTiming(3, 2))
            val main = shadowOf(Looper.getMainLooper())
            main.idle()
            assertEquals(1, calls)
            assertTrue(model.state.value!!.incomplete)
            assertTrue(model.state.value!!.captureNotice.contains("Увеличьте окно сбора"))
            assertTrue(controller.get().views().filterIsInstance<TextView>().any {
                it.visibility == View.VISIBLE && it.text == model.state.value!!.captureNotice
            })
            assertTrue(EuCsv.batch(1, model.state.value!!.snapshot!!).contains("Увеличьте окно сбора"))
            // UI traversal can advance Robolectric's clock by a few milliseconds.
            main.idleFor(Duration.ofSeconds(2))
            assertEquals(1, calls)
            main.idleFor(Duration.ofMillis(1100))
            assertEquals(2, calls)
            assertTrue(captureTimes[1] - captureTimes[0] >= 3000L)
            assertFalse(model.state.value!!.incomplete)
            assertEquals("", model.state.value!!.captureNotice)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun unknownHostKeyRequiresExplicitApprovalBeforeRetryUsesIt() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val model = ViewModelProvider(activity)[MainViewModel::class.java]
        val key = "AAAAC3NzaC1lZDI1NTE5AAAAIIQJFnqMtPxrKQ56UR4jjhoyNPoA6dchA9n4bmDgyGgx"
        var attempts = 0
        model.captureSnapshot = { _, _, target ->
            attempts++
            if (target.trustedKey == null) throw HostKeyApprovalRequired(HostKeyRequest(target.host, key, null))
            assertEquals(key, target.trustedKey)
            EuParser.parse("", 10, 16)
        }
        try {
            activity.button("Считать").performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, attempts)
            assertNull(model.state.value!!.mode)
            assertNull(MonitorSettings(activity).target.trustedKey)
            val dialog = ShadowDialog.getLatestDialog() as AlertDialog
            assertTrue(dialog.isShowing)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(key, MonitorSettings(activity).target.trustedKey)
            assertEquals(1, attempts)
            activity.button("Считать").performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(2, attempts)
            assertNull(model.state.value!!.hostKeyRequest)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun waitFor(condition: () -> Boolean) {
        val main = shadowOf(Looper.getMainLooper())
        repeat(200) {
            main.idle()
            if (condition()) return
            Thread.sleep(5L)
        }
        assertTrue("CSV archive did not load", condition())
    }

    private fun Activity.button(text: String) =
        views().filterIsInstance<AppCompatButton>().single { it.text == text }

    private fun Activity.views(): Sequence<View> = window.decorView.descendants()

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (index in 0 until childCount) yieldAll(getChildAt(index).descendants())
        }
    }
}
