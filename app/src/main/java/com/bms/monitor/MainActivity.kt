package com.bms.monitor

import android.content.ActivityNotFoundException
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.CheckBox
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatButton
import androidx.appcompat.widget.AppCompatEditText
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {
    private val viewModel: MainViewModel by viewModels()
    private val clock = Handler(Looper.getMainLooper())
    private val captureTime = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private var screen = MonitorState()
    private var drawnSnapshot: BmsSnapshot? = null
    private var pendingExportName: String? = null

    private lateinit var settings: MonitorSettings
    private var skipNextAutoStart = false
    private lateinit var settingsButton: AppCompatButton
    private lateinit var activeMode: TextView
    private lateinit var read: AppCompatButton
    private lateinit var observe: AppCompatButton
    private lateinit var record: AppCompatButton
    private lateinit var stop: AppCompatButton
    private lateinit var archive: AppCompatButton
    private lateinit var freshness: TextView
    private lateinit var captureStatus: TextView
    private lateinit var captureNotice: TextView
    private lateinit var errorStatus: TextView
    private lateinit var archiveStatus: TextView
    private lateinit var recordingStatus: TextView
    private lateinit var warnings: TextView
    private lateinit var cellCounts: TextView
    private lateinit var sensorCounts: TextView
    private lateinit var cellSpread: TextView
    private lateinit var cellImbalance: TextView
    private lateinit var metrics: List<TextView>
    private lateinit var packTemps: List<TextView>
    private lateinit var cells: List<VoltageTile>
    private lateinit var sensors: List<TextView>
    private lateinit var sensorContainer: LinearLayout
    private lateinit var sensorTitle: TextView
    private lateinit var historyGraph: TempGraphView
    private var voltageSummary: VoltageSummary? = null
    private var coloredSnapshot: BmsSnapshot? = null
    private var cellsFresh: Boolean? = null
    private var shownHostKeyRequest: HostKeyRequest? = null

    private data class VoltageTile(
        val container: LinearLayout,
        val title: TextView,
        val value: TextView,
        val deviation: TextView
    )

    private val picker = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val fileName = pendingExportName
        pendingExportName = null
        renderControls()
        if (fileName != null) {
            if (uri != null) viewModel.export(fileName, uri)
            else viewModel.archiveMessage("Экспорт отменён. Файл сохранён в приложении.")
        }
    }

    private val updateAge = object : Runnable {
        override fun run() {
            renderFreshness()
            historyGraph.refresh()
            clock.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = MonitorSettings(this)
        skipNextAutoStart = savedInstanceState != null
        pendingExportName = savedInstanceState?.getString(EXPORT_NAME)
        setContentView(layout())
        renderSnapshot(null)
        viewModel.state.observe(this, ::render)
    }

    override fun onStart() {
        super.onStart()
        clock.post(updateAge)
        if (!skipNextAutoStart && pendingExportName == null) {
            viewModel.onOpen(settings.startupAction, settings.password, settings.timing, settings.sensorCount, settings.target)
        }
        skipNextAutoStart = false
    }

    override fun onStop() {
        clock.removeCallbacks(updateAge)
        viewModel.stop()
        if (pendingExportName != null) skipNextAutoStart = true
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(EXPORT_NAME, pendingExportName)
        super.onSaveInstanceState(outState)
    }

    private fun layout(): View = row().apply {
        setBackgroundColor(BACKGROUND)
        window.statusBarColor = BACKGROUND
        window.navigationBarColor = BACKGROUND
        addView(sidebar(), LinearLayout.LayoutParams(dp(SIDEBAR_WIDTH_DP), FILL))
        addView(stack().apply {
            addView(header())
            addView(ScrollView(this@MainActivity).apply {
                isFillViewport = true
                addView(content())
            }, LinearLayout.LayoutParams(FILL, 0, 1f))
        }, LinearLayout.LayoutParams(0, FILL, 1f))
    }

    private fun header() = stack().apply {
        setPadding(dp(20), dp(10), dp(20), dp(8))
        addView(row().apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(label("BMS Monitor EU", 23, bold = true))
            addView(row().apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(24), 0, dp(24), 0)
                freshness = label("", 15, MUTED).apply { setSingleLine(true) }
                captureStatus = label("", 15).apply {
                    setSingleLine(true)
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }
                addView(freshness)
                addView(label("·", 15, MUTED).apply { setPadding(dp(12), 0, dp(12), 0) })
                addView(captureStatus, LinearLayout.LayoutParams(0, WRAP, 1f))
            }, LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(label("EV · 106 кВт·ч", 16, MUTED, bold = true))
        })
        errorStatus = label("", 15, WARN).apply { setPadding(0, dp(5), 0, 0) }
        addView(errorStatus)
        captureNotice = label("", 15, WARN).apply { setPadding(0, dp(5), 0, 0) }
        addView(captureNotice)
        recordingStatus = label("", 14, ACCENT).apply {
            setSingleLine(true)
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }
        addView(recordingStatus)
        archiveStatus = label("", 14, MUTED)
        addView(archiveStatus)
    }

    private fun content() = stack().apply {
        setPadding(dp(20), dp(4), dp(20), dp(20))
        addView(section("Батарея"))
        metrics = tiles(this, listOf("SOC", "SOH", "SOE", "Изоляция (raw)"), 4)
        addView(section("Температура батареи"))
        packTemps = tiles(this, listOf("Макс.", "Мин.", "Средняя", "Вход ОЖ", "Выход ОЖ"), packColumns())
        warnings = label("", 15, WARN).apply { setPadding(0, dp(8), 0, 0) }
        addView(warnings)

        addView(blockHeading(
            label("История · последние 30 минут", 19, bold = true),
            label("Температуры и SOC · разрывы — паузы и пропуски", 14, MUTED)
        ).apply { tag = "history_section" })
        historyGraph = TempGraphView(this@MainActivity).apply {
            contentDescription = "График истории температур батареи и уровня заряда за 30 минут"
        }
        addView(historyGraph, LinearLayout.LayoutParams(FILL, dp((resources.configuration.screenHeightDp - 390).coerceIn(160, 280))).apply { topMargin = dp(8) })

        cellCounts = label("", 14, MUTED)
        addView(blockHeading(label("Напряжения, В · $CELL_PROTOCOL_SLOTS позиций", 19, bold = true), cellCounts)
            .apply { tag = "cell_section" })
        addView(row().apply {
            gravity = Gravity.CENTER_VERTICAL
            cellSpread = label("", 17, ACCENT, bold = true).apply { setPadding(0, dp(4), 0, dp(4)) }
            addView(cellSpread, LinearLayout.LayoutParams(0, WRAP, 1f))
            cellImbalance = label("", 16, MUTED, bold = true)
            addView(cellImbalance)
        })
        addView(label("Цвет: минимум → максимум, не уровень заряда. Нажмите ячейку для подробностей.", 14, MUTED))
        cells = voltageTiles(this)

        sensorTitle = label("Датчики температуры · ${settings.sensorCount}", 19, bold = true)
        sensorCounts = label("", 14, MUTED)
        addView(blockHeading(sensorTitle, sensorCounts).apply { tag = "sensor_section" })
        sensorContainer = stack()
        addView(sensorContainer)
        rebuildSensors()
    }

    private fun showSettings() {
        fun connectionInput(key: String, value: String) = AppCompatEditText(this).apply {
            tag = key
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setSingleLine(true)
            setTextColor(INK)
            textSize = 20f
            setText(value)
            setPadding(dp(14), 0, dp(14), 0)
            background = panel(BACKGROUND)
        }
        val host = connectionInput("ssh_host", settings.target.host)
        val user = connectionInput("ssh_user", settings.target.user)
        val password = AppCompatEditText(this).apply {
            hint = "Пароль SSH"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setSingleLine(true)
            transformationMethod = android.text.method.PasswordTransformationMethod.getInstance()
            setTextColor(INK)
            setHintTextColor(MUTED)
            textSize = 20f
            isSaveEnabled = false
            if (Build.VERSION.SDK_INT >= 26) {
                imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            }
            setText(settings.password)
            setPadding(dp(14), 0, dp(14), 0)
            background = panel(BACKGROUND)
        }
        val sensorCount = AppCompatEditText(this).apply {
            tag = "sensor_count"
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setSingleLine(true)
            setTextColor(INK)
            setText(settings.sensorCount.toString())
            textSize = 20f
            setPadding(dp(14), 0, dp(14), 0)
            background = panel(BACKGROUND)
        }
        fun secondsInput(key: String, value: Int) = AppCompatEditText(this).apply {
            tag = key
            inputType = InputType.TYPE_CLASS_NUMBER
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setSingleLine(true)
            setTextColor(INK)
            setText(value.toString())
            textSize = 20f
            setPadding(dp(14), 0, dp(14), 0)
            background = panel(BACKGROUND)
        }
        val pauseSeconds = secondsInput("pause_seconds", settings.timing.pauseSeconds)
        val windowSeconds = secondsInput("window_seconds", settings.timing.windowSeconds)
        val choices = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            StartupAction.values().forEach { action ->
                addView(RadioButton(this@MainActivity).apply {
                    id = View.generateViewId()
                    tag = action
                    text = action.title
                    textSize = 20f
                    setTextColor(INK)
                    minHeight = dp(48)
                })
            }
            check((0 until childCount).map { getChildAt(it) }
                .first { it.tag == settings.startupAction }.id)
        }
        val connectionSettings = stack().apply {
            addView(row().apply {
                listOf("Адрес T-Box" to host, "Пользователь SSH" to user).forEachIndexed { index, item ->
                    addView(stack().apply {
                        addView(label(item.first, 16, bold = true).apply { setPadding(0, 0, 0, dp(8)) })
                        addView(item.second, LinearLayout.LayoutParams(FILL, dp(52)))
                    }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { if (index == 0) marginEnd = dp(16) })
                }
            })
            addView(label("Пароль SSH", 17, bold = true).apply { setPadding(0, dp(16), 0, dp(8)) })
            addView(password, LinearLayout.LayoutParams(FILL, dp(52)))
            addView(CheckBox(this@MainActivity).apply {
                text = "Показать пароль"
                textSize = 18f
                setTextColor(INK)
                minHeight = dp(48)
                setOnCheckedChangeListener { _, checked ->
                    val cursor = password.selectionStart.coerceAtLeast(0)
                    password.transformationMethod = if (checked) null else android.text.method.PasswordTransformationMethod.getInstance()
                    password.setSelection(cursor.coerceAtMost(password.length()))
                }
            })
            addView(label("Пароль сохраняется на этом устройстве.", 14, MUTED))
            addView(section("Количество датчиков температуры"))
            addView(sensorCount, LinearLayout.LayoutParams(FILL, dp(52)))
            addView(label("От 1 до 48 · показаны датчики №1–N. Для этого авто — 18. На запись CSV не влияет.", 14, MUTED).apply {
                setPadding(0, dp(8), 0, 0)
            })
        }
        val startupSettings = stack().apply {
            addView(row().apply {
                listOf(Triple("Пауза, с · 0–60", pauseSeconds, "После каждого чтения"),
                    Triple("Окно сбора, с · 1–30", windowSeconds, "Длительность захвата")).forEachIndexed { index, item ->
                    addView(stack().apply {
                        addView(label(item.first, 16, bold = true).apply { setPadding(0, 0, 0, dp(8)) })
                        addView(item.second, LinearLayout.LayoutParams(FILL, dp(52)))
                        addView(label(item.third, 13, MUTED).apply { setPadding(0, dp(6), 0, 0) })
                    }, LinearLayout.LayoutParams(0, WRAP, 1f).apply { if (index == 0) marginEnd = dp(16) })
                }
            })
            addView(label("При открытии приложения", 19, bold = true).apply { setPadding(0, dp(20), 0, dp(8)) })
            addView(choices)
            addView(label("Срабатывает при открытии и возврате в приложение. При уходе чтение останавливается. Возврат из экспорта CSV не запускает чтение.", 14, MUTED).apply {
                setPadding(0, dp(12), 0, 0)
            })
        }
        val body = LinearLayout(this).apply {
            val wide = resources.configuration.screenWidthDp >= 900
            orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(8))
            if (wide) {
                addView(connectionSettings, LinearLayout.LayoutParams(0, WRAP, 1f))
                addView(startupSettings, LinearLayout.LayoutParams(0, WRAP, 1f).apply { marginStart = dp(32) })
            } else {
                addView(connectionSettings)
                addView(startupSettings, LinearLayout.LayoutParams(FILL, WRAP).apply { topMargin = dp(24) })
            }
            isFocusableInTouchMode = true
        }
        val dialog = AlertDialog.Builder(this).setTitle("Настройки")
            .setView(ScrollView(this).apply { addView(body) })
            .setPositiveButton("Сохранить", null)
            .setNegativeButton("Отмена", null).create()
        dialog.setOnShowListener {
            body.requestFocus()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val hostValue = host.text?.toString().orEmpty().trim().lowercase(Locale.ROOT)
                val userValue = user.text?.toString().orEmpty().trim()
                val secret = password.text?.toString().orEmpty()
                val count = sensorCount.text?.toString()?.toIntOrNull()
                val pause = pauseSeconds.text?.toString()?.toIntOrNull()
                val window = windowSeconds.text?.toString()?.toIntOrNull()
                if (!SshTarget.validHost(hostValue)) {
                    host.error = "Введите IP-адрес или имя узла без порта"
                    host.requestFocus()
                } else if (!SshTarget.validUser(userValue)) {
                    user.error = "Введите имя пользователя SSH"
                    user.requestFocus()
                } else if (secret.isEmpty()) {
                    password.error = "Введите пароль"
                    password.requestFocus()
                } else if (count == null || count !in 1..SENSOR_PROTOCOL_SLOTS) {
                    sensorCount.error = "Введите число от 1 до 48"
                    sensorCount.requestFocus()
                } else if (pause == null || pause !in 0..60) {
                    pauseSeconds.error = "Введите число от 0 до 60"
                    pauseSeconds.requestFocus()
                } else if (window == null || window !in 1..30) {
                    windowSeconds.error = "Введите число от 1 до 30"
                    windowSeconds.requestFocus()
                } else {
                    val action = choices.findViewById<RadioButton>(choices.checkedRadioButtonId).tag as StartupAction
                    settings.save(secret, action, count, CaptureTiming(pause, window), SshTarget(hostValue, userValue))
                    rebuildSensors()
                    renderSnapshot(screen.snapshot)
                    getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(password.windowToken, 0)
                    dialog.dismiss()
                }
            }
        }
        dialog.setOnDismissListener { password.text?.clear() }
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        dialog.show()
        dialog.window?.setBackgroundDrawable(panel(SURFACE))
    }

    private fun sidebar() = stack().apply {
        setBackgroundColor(SURFACE)
        setPadding(dp(8), dp(10), dp(8), dp(8))
        activeMode = label("Готов", 16, MUTED, bold = true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(10))
        }
        addView(activeMode)
        read = button("Считать", ACCENT, BACKGROUND) { start(MonitorMode.SINGLE) }
        observe = button("Наблюдать") { start(MonitorMode.OBSERVE) }
        record = button("Запись CSV") { start(MonitorMode.RECORD) }
        stop = button("Стоп", CONTROL, WARN) { viewModel.stop() }
        archive = button("Журнал CSV") { showArchive() }
        settingsButton = button("Настройки") { showSettings() }.apply {
            contentDescription = "Настройки подключения и запуска"
        }
        listOf(read, observe, record, stop).forEach { control ->
            addView(control, LinearLayout.LayoutParams(FILL, dp(56)).apply { bottomMargin = dp(4) })
        }
        addView(View(this@MainActivity), LinearLayout.LayoutParams(FILL, 0, 1f))
        listOf(archive, settingsButton).forEach { control ->
            addView(control, LinearLayout.LayoutParams(FILL, dp(56)).apply { topMargin = dp(4) })
        }
    }

    private fun start(mode: MonitorMode) {
        viewModel.start(mode, settings.password, settings.timing, settings.sensorCount, settings.target)
    }

    private fun render(state: MonitorState) {
        if (screen.history !== state.history) historyGraph.setPoints(state.history)
        screen = state
        captureStatus.text = state.message
        errorStatus.showText(state.errorMessage)
        captureNotice.showText(state.captureNotice)
        recordingStatus.showText(state.recordingName?.let { "Запись · $it" }.orEmpty())
        archiveStatus.showText(state.archiveMessage)
        if (drawnSnapshot !== state.snapshot) {
            drawnSnapshot = state.snapshot
            renderSnapshot(state.snapshot)
        }
        renderControls()
        renderFreshness()
        val request = state.hostKeyRequest
        if (request != null && state.idle && shownHostKeyRequest != request && !isFinishing) {
            shownHostKeyRequest = request
            showHostKeyApproval(request)
        }
        if (request == null) shownHostKeyRequest = null
    }

    private fun showHostKeyApproval(request: HostKeyRequest) {
        val changed = request.previousKey != null
        val message = buildString {
            append("Адрес: ${request.host}\n\n")
            if (changed) append("Ключ T-Box изменился. Подтверждайте замену, только если она ожидаема.\n\nБыло: ${request.previousFingerprint}\n\n")
            else append("Первое подключение к этому T-Box. Сверьте отпечаток ключа, если он вам известен.\n\n")
            append("Ключ: ${request.fingerprint}\n\nПосле подтверждения ключ сохранится для этого адреса. Повторите чтение.")
        }
        AlertDialog.Builder(this).setTitle(if (changed) "Изменился SSH-ключ" else "SSH-ключ T-Box")
            .setMessage(message)
            .setPositiveButton("Доверять") { _, _ ->
                settings.trustHostKey(request)
                viewModel.dismissHostKeyRequest(true)
            }
            .setNegativeButton("Отмена") { _, _ -> viewModel.dismissHostKeyRequest(false) }
            .setOnCancelListener { viewModel.dismissHostKeyRequest(false) }.show()
    }

    private fun renderControls() {
        val available = screen.idle && pendingExportName == null
        settingsButton.isEnabled = available
        val running = screen.mode != null
        stop.visibility = if (running) View.VISIBLE else View.INVISIBLE
        activeMode.showText(when (screen.mode) {
            MonitorMode.SINGLE -> "Чтение"
            MonitorMode.OBSERVE -> "Наблюдение"
            MonitorMode.RECORD -> "Запись CSV"
            null -> "Готов"
        })
        activeMode.setTextColor(if (running) ACCENT else MUTED)
        read.isEnabled = available
        observe.isEnabled = available
        record.isEnabled = available
        stop.isEnabled = screen.mode != null && !screen.stopping
        archive.isEnabled = available
    }

    private fun renderSnapshot(snapshot: BmsSnapshot?) {
        val summary = listOf(snapshot?.soc, snapshot?.soh, snapshot?.soe)
        summary.forEachIndexed { index, reading -> metrics[index].showReading(reading, "%", 1) }
        metrics[3].text = snapshot?.isolationRaw?.toString() ?: "—"
        metrics[3].setTextColor(if (snapshot?.isolationRaw == null) MUTED else INK)
        packTemps.forEachIndexed { index, text -> text.showReading(snapshot?.packTemps?.getOrNull(index), "°C", 1) }
        voltageSummary = VoltagePalette.summarize(snapshot?.cells.orEmpty())
        channelReadings(sensors, snapshot?.sensors.orEmpty(), "°C", 1)
        cellCounts.text = coverage(snapshot?.cells.orEmpty(), CELL_PROTOCOL_SLOTS, snapshot?.cellPages.orEmpty()).substringBefore("\n")
        val shownSensors = snapshot?.sensors.orEmpty().filter { it.index <= settings.sensorCount }
        sensorCounts.text = coverage(shownSensors, settings.sensorCount, snapshot?.sensorPages.orEmpty()).substringBefore("\n")
        warnings.showText(snapshot?.warnings?.filter { it != screen.captureNotice }?.joinToString("\n").orEmpty())
    }

    private fun rebuildSensors() {
        sensorTitle.text = "Датчики температуры · ${settings.sensorCount}"
        sensorContainer.removeAllViews()
        sensors = tiles(sensorContainer, (1..settings.sensorCount).map { "#$it" }, channelColumns())
    }

    private fun channelReadings(tiles: List<TextView>, readings: List<IndexedReading>, unit: String, digits: Int) {
        val indexed = readings.associate { it.index to it.reading }
        tiles.forEachIndexed { offset, tile -> tile.showReading(indexed[offset + 1], unit, digits) }
    }

    private fun coverage(readings: List<IndexedReading>, slots: Int, pages: Set<Int>): String {
        val counts = readings.groupingBy { it.reading.status }.eachCount()
        val valid = counts[ReadingStatus.VALID] ?: 0
        val invalid = counts[ReadingStatus.INVALID] ?: 0
        return "Действ. $valid  ·  Недейств. $invalid  ·  Нет данных ${slots - valid - invalid}\n" +
            "Страниц ${pages.size}  ·  ${pageRanges(pages)}"
    }

    private fun pageRanges(pages: Set<Int>): String {
        if (pages.isEmpty()) return "—"
        val ranges = mutableListOf<String>()
        val sorted = pages.sorted()
        var first = sorted.first()
        var last = first
        for (page in sorted.drop(1)) {
            if (page != last + 1) {
                ranges.add(rangeText(first, last))
                first = page
            }
            last = page
        }
        ranges.add(rangeText(first, last))
        return ranges.joinToString(", ")
    }

    private fun rangeText(first: Int, last: Int) = if (first == last) "$first" else "$first–$last"

    private fun renderFreshness() {
        val snapshot = screen.snapshot
        if (snapshot == null) {
            freshness.text = "○ Нет снимка"
            freshness.setTextColor(MUTED)
            cellSpread.text = EMPTY_SPREAD
            cellImbalance.text = "Разброс —"
            cellImbalance.setTextColor(MUTED)
            renderVoltageCells(null, false)
            return
        }
        val ageMs = (SystemClock.elapsedRealtime() - screen.receivedAtElapsedMs).coerceAtLeast(0)
        val fresh = !screen.stale && ageMs < screen.staleAfterMs
        val age = ageMs / 1000L
        val ageText = if (age < 60) "$age с" else "${age / 60} мин ${age % 60} с"
        val timeText = captureTime.format(Date(snapshot.completedAtMs))
        val status = if (!fresh) "○ Устарел" else if (screen.incomplete) "● Неполный" else "● Свежий"
        freshness.text = "$status  ·  $timeText  ·  $ageText"
        freshness.setTextColor(if (fresh && !screen.incomplete) ACCENT else WARN)
        val summary = voltageSummary.takeIf { fresh }
        cellSpread.text = summary?.let {
            "Мин. ${format(it.minimum, 3)} В  ·  Сред. ${format(it.average, 3)} В  ·  Макс. ${format(it.maximum, 3)} В"
        } ?: EMPTY_SPREAD
        if (summary != null && summary.count > 1) {
            val spread = summary.maximum - summary.minimum
            cellImbalance.text = "Разброс ${(spread * 1000).roundToInt()} мВ  ·  ${summary.count} знач."
            cellImbalance.setTextColor(VoltagePalette.imbalanceColor(spread))
        } else {
            cellImbalance.text = if (summary != null) "Разброс —  ·  Только один канал" else "Разброс —"
            cellImbalance.setTextColor(MUTED)
        }
        renderVoltageCells(snapshot, fresh)
    }

    private fun renderVoltageCells(snapshot: BmsSnapshot?, fresh: Boolean) {
        if (coloredSnapshot === snapshot && cellsFresh == fresh) return
        coloredSnapshot = snapshot
        cellsFresh = fresh
        val indexed = snapshot?.cells.orEmpty().associate { it.index to it.reading }
        val summary = voltageSummary.takeIf { fresh }
        cells.forEachIndexed { offset, tile ->
            val reading = indexed[offset + 1]
            tile.value.showReading(reading, "", 3)
            tile.value.text = tile.value.text.toString().trimEnd()
            val volts = reading?.value?.takeIf {
                reading.status == ReadingStatus.VALID && it.isFinite() && it > 0.0 && it <= 5.0
            }
            val comparable = summary != null && volts != null
            val color = if (comparable) VoltagePalette.cellColor(checkNotNull(volts), checkNotNull(summary)) else SURFACE
            (tile.container.background as GradientDrawable).setColor(color)
            tile.title.setTextColor(if (comparable) Color.BLACK else MUTED)
            tile.value.setTextColor(when {
                comparable -> Color.BLACK
                reading?.status == ReadingStatus.INVALID -> WARN
                else -> MUTED
            })
            tile.deviation.setTextColor(if (comparable) Color.BLACK else MUTED)
            tile.deviation.text = if (comparable) {
                val difference = VoltagePalette.deviationMv(checkNotNull(volts), checkNotNull(summary))
                val rounded = if (kotlin.math.abs(difference) < 0.05) 0.0 else difference
                "Δ ${String.format(Locale.US, "%+.1f", rounded)} мВ"
            } else "Δ —"
            tile.container.contentDescription = "Позиция ${offset + 1}: ${tile.value.text}, ${tile.deviation.text}"
        }
    }

    private fun TextView.showReading(reading: Reading?, unit: String, digits: Int) {
        val invalid = reading?.status == ReadingStatus.INVALID
        val value = reading?.value?.takeIf { reading.status == ReadingStatus.VALID }
        text = when {
            value != null -> "${format(value, digits)} $unit"
            invalid -> reading?.raw?.let { "НД $it" } ?: "НД"
            else -> "—"
        }
        setTextColor(when {
            invalid -> WARN
            value == null -> MUTED
            else -> INK
        })
    }

    private fun showArchive() {
        val files = screen.files
        if (files.isEmpty()) {
            AlertDialog.Builder(this).setTitle("Журнал CSV")
                .setMessage("Сохранённых файлов пока нет.")
                .setPositiveButton("Закрыть", null).show()
            return
        }
        val labels = files.map { "${it.fileName}\n${(it.sizeBytes + 1023) / 1024} КиБ" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Журнал CSV")
            .setItems(labels) { _, index -> fileActions(files[index].fileName) }
            .setNegativeButton("Закрыть", null).show()
    }

    private fun fileActions(fileName: String) {
        AlertDialog.Builder(this).setTitle(fileName)
            .setPositiveButton("Экспорт") { _, _ -> pickDestination(fileName) }
            .setNeutralButton("Удалить…") { _, _ -> confirmDelete(fileName) }
            .setNegativeButton("Отмена", null).show()
    }

    private fun confirmDelete(fileName: String) {
        AlertDialog.Builder(this).setTitle("Удалить CSV из приложения?")
            .setMessage(fileName)
            .setPositiveButton("Удалить") { _, _ -> viewModel.delete(fileName) }
            .setNegativeButton("Отмена", null).show()
    }

    private fun pickDestination(fileName: String) {
        pendingExportName = fileName
        renderControls()
        try {
            picker.launch(fileName)
        } catch (_: ActivityNotFoundException) {
            pendingExportName = null
            renderControls()
            viewModel.archiveMessage("На этом устройстве недоступен выбор места для CSV. Файл сохранён в приложении.")
        }
    }

    private fun voltageTiles(container: LinearLayout): List<VoltageTile> {
        val grid = GridLayout(this).apply { tag = "voltage_grid"; columnCount = 16 }
        val result = (1..CELL_PROTOCOL_SLOTS).map { index ->
            val title = label("#$index", 11, MUTED).apply { setSingleLine(true) }
            val value = label("—", 16, MUTED, bold = true).apply { setSingleLine(true) }
            val deviation = label("Δ —", 13, MUTED).apply { visibility = View.GONE }
            val tile = stack().apply {
                tag = "voltage_cell_$index"
                background = panel(SURFACE)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(3), dp(2), dp(3), dp(2))
                addView(title)
                addView(value)
                addView(deviation)
            }
            val entry = VoltageTile(tile, title, value, deviation)
            tile.isFocusable = true
            tile.setOnClickListener { showCellDetails(index, entry) }
            grid.addView(tile, cellLayout(index - 1, 16))
            entry
        }
        grid.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            val availableDp = (right - left) / resources.displayMetrics.density
            val columns = when {
                availableDp >= 960 -> 16
                availableDp >= 720 -> 12
                else -> 8
            }
            if (grid.columnCount != columns) {
                // Clear specs before shrinking columnCount: old specs may refer to a removed column.
                result.forEach { it.container.layoutParams = GridLayout.LayoutParams() }
                grid.columnCount = columns
                result.forEachIndexed { index, tile -> tile.container.layoutParams = cellLayout(index, columns) }
            }
        }
        container.addView(grid, LinearLayout.LayoutParams(FILL, WRAP))
        return result
    }

    private fun cellLayout(index: Int, columns: Int) = GridLayout.LayoutParams(
        GridLayout.spec(index / columns), GridLayout.spec(index % columns, 1f)
    ).apply {
        width = 0
        height = WRAP
        setMargins(0, dp(2), dp(2), 0)
    }

    private fun showCellDetails(index: Int, tile: VoltageTile) {
        renderFreshness()
        val reading = screen.snapshot?.cells?.firstOrNull { it.index == index }?.reading
        val value = tile.value.text.toString() + if (reading?.status == ReadingStatus.VALID) " В" else ""
        val message = "${freshness.text}\n\nНапряжение: $value\n${tile.deviation.text}\n" +
            "Raw: ${reading?.raw ?: "—"}\n\n${cellSpread.text}\n${cellImbalance.text}\n\nЗначения на момент открытия. Δ — отклонение от среднего."
        AlertDialog.Builder(this).setTitle("Позиция #$index").setMessage(message)
            .setPositiveButton("Закрыть", null).show()
    }

    private fun tiles(
        container: LinearLayout,
        titles: List<String>,
        columns: Int,
        onTileCreated: ((LinearLayout, TextView, TextView) -> Unit)? = null
    ): List<TextView> {
        val grid = GridLayout(this).apply { columnCount = columns }
        val values = titles.mapIndexed { index, title ->
            val value = label("—", 16, MUTED, bold = true)
            val titleView = label(title, 13, MUTED)
            val tile = stack().apply {
                background = panel(SURFACE)
                minimumHeight = dp(51)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(7), dp(6), dp(7), dp(6))
                addView(titleView)
                addView(value)
            }
            onTileCreated?.invoke(tile, titleView, value)
            grid.addView(tile, GridLayout.LayoutParams(
                GridLayout.spec(index / columns), GridLayout.spec(index % columns, 1f)
            ).apply {
                width = 0
                height = WRAP
                setMargins(0, dp(4), dp(4), 0)
            })
            value
        }
        container.addView(grid, LinearLayout.LayoutParams(FILL, WRAP))
        return values
    }

    private fun channelColumns() = when {
        resources.configuration.screenWidthDp - SIDEBAR_WIDTH_DP >= 850 -> 8
        resources.configuration.screenWidthDp - SIDEBAR_WIDTH_DP >= 620 -> 6
        else -> 4
    }

    private fun packColumns() = if (resources.configuration.screenWidthDp - SIDEBAR_WIDTH_DP >= 560) 5 else 3

    private fun blockHeading(title: TextView, detail: TextView) = row().apply {
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(20), 0, dp(5))
        title.setSingleLine(true)
        detail.setSingleLine(true)
        detail.ellipsize = android.text.TextUtils.TruncateAt.END
        detail.gravity = Gravity.END
        detail.setPadding(dp(16), 0, 0, 0)
        addView(title)
        addView(detail, LinearLayout.LayoutParams(0, WRAP, 1f))
    }

    private fun section(text: String) = label(text, 19, bold = true).apply {
        setPadding(0, dp(10), 0, dp(5))
    }

    private fun label(text: String, size: Int, color: Int = INK, bold: Boolean = false) =
        TextView(this).apply {
            this.text = text
            textSize = (if (size == 16) 20 else size + 3).toFloat()
            setTextColor(color)
            includeFontPadding = false
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun button(text: String, fill: Int = CONTROL, ink: Int = INK, action: () -> Unit) =
        AppCompatButton(this).apply {
            this.text = text
            setAllCaps(false)
            textSize = 19f
            minHeight = dp(52)
            minimumHeight = dp(52)
            maxLines = 2
            setPadding(dp(8), dp(6), dp(8), dp(6))
            backgroundTintList = ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(SURFACE, fill)
            )
            setTextColor(ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(MUTED, ink)
            ))
            setOnClickListener { action() }
        }

    private fun panel(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(8).toFloat()
    }

    private fun TextView.showText(value: String) {
        text = value
        visibility = if (value.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun stack() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private fun format(value: Double, digits: Int) = String.format(Locale.US, "%.${digits}f", value)

    private companion object {
        const val SIDEBAR_WIDTH_DP = 148
        const val EXPORT_NAME = "pending_export_name"
        const val EMPTY_SPREAD = "Мин. —  ·  Сред. —  ·  Макс. —"
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        const val FILL = ViewGroup.LayoutParams.MATCH_PARENT
        val BACKGROUND = Color.rgb(15, 23, 32)
        val SURFACE = Color.rgb(28, 42, 54)
        val CONTROL = Color.rgb(48, 69, 85)
        val INK = Color.rgb(238, 247, 250)
        val MUTED = Color.rgb(167, 190, 205)
        val ACCENT = Color.rgb(92, 221, 186)
        val WARN = Color.rgb(255, 193, 121)
    }
}
