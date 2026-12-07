package com.bms.monitor

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

internal enum class MonitorMode { SINGLE, OBSERVE, RECORD }

internal data class MonitorState(
    val mode: MonitorMode? = null,
    val stopping: Boolean = false,
    val message: String = "Выберите режим чтения",
    val errorMessage: String = "",
    val snapshot: BmsSnapshot? = null,
    val history: List<TempPoint> = emptyList(),
    val receivedAtElapsedMs: Long = 0,
    val stale: Boolean = true,
    val incomplete: Boolean = false,
    val captureNotice: String = "",
    val staleAfterMs: Long = 20_000L,
    val recordingName: String? = null,
    val files: List<SavedCsv> = emptyList(),
    val archiveBusy: Boolean = false,
    val hostKeyRequest: HostKeyRequest? = null,
    val archiveMessage: String = ""
) {
    val idle: Boolean get() = mode == null && !archiveBusy
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val logger = CsvLogger(File(application.filesDir, "bms_eu_csv"))
    private val resolver = application.contentResolver
    private val mutableState = MutableLiveData(MonitorState())
    internal val state: LiveData<MonitorState> = mutableState
    private var operation: Job? = null
    private var startup: Job? = null
    internal var captureSnapshot: suspend (String, Int, SshTarget) -> BmsSnapshot = SshManager::capture
    private val history = TempHistory()

    init {
        viewModelScope.launch { refreshArchive() }
    }

    internal fun start(mode: MonitorMode, password: String, timing: CaptureTiming = CaptureTiming(), expectedSensors: Int = 18, target: SshTarget = SshTarget()) {
        if (!current.idle) return
        if (password.isEmpty()) {
            update { copy(message = "Введите пароль T-Box.") }
            return
        }
        require(expectedSensors in 1..SENSOR_PROTOCOL_SLOTS)
        history.markGap()
        update { copy(mode = mode, message = "Подключение…", archiveMessage = "", errorMessage = "", hostKeyRequest = null,
            staleAfterMs = if (mode == MonitorMode.SINGLE) 20_000L else timing.cycleFreshnessMs) }
        operation = viewModelScope.launch(start = CoroutineStart.LAZY) { runMonitor(mode, password, timing, expectedSensors, target) }
        operation?.start()
    }

    internal fun onOpen(action: StartupAction, password: String, timing: CaptureTiming = CaptureTiming(), expectedSensors: Int = 18, target: SshTarget = SshTarget()) {
        startup?.cancel()
        val mode = action.mode ?: return
        startup = viewModelScope.launch {
            // A previous foreground session may still be closing its SSH connection.
            operation?.join()
            start(mode, password, timing, expectedSensors, target)
        }
    }

    internal fun stop() {
        startup?.cancel()
        startup = null
        history.markGap()
        if (current.mode == null) {
            update { copy(stale = true) }
            return
        }
        if (current.stopping) return
        update { copy(stale = true, stopping = true, message = "Остановка…") }
        operation?.cancel()
        SshManager.close()
    }

    private suspend fun runMonitor(mode: MonitorMode, password: String, timing: CaptureTiming, expectedSensors: Int, target: SshTarget) {
        try {
            var recording: CsvLogger.Recording? = null
            do {
                update { copy(message = "Чтение · окно ${timing.windowSeconds} с…") }
                val captured = captureSnapshot(password, timing.windowSeconds, target)
                val batch = acceptSnapshot(captured, expectedSensors = expectedSensors, windowSeconds = timing.windowSeconds)
                if (mode == MonitorMode.RECORD) recording = saveBatch(recording, batch)
                if (mode == MonitorMode.SINGLE) {
                    update { copy(message = if (incomplete) "Завершено с пропусками" else "Чтение завершено") }
                    break
                }
                update { copy(message = "Пауза ${timing.pauseSeconds} с") }
                delay(timing.pauseSeconds * 1000L)
            } while (true)
        } catch (cancelled: CancellationException) {
            history.markGap()
            update { copy(message = "Остановлено", stale = true) }
            throw cancelled
        } catch (approval: HostKeyApprovalRequired) {
            history.markGap()
            update { copy(message = "Подтвердите SSH-ключ", errorMessage = "Подтвердите SSH-ключ T-Box, затем повторите чтение.",
                stale = true, hostKeyRequest = approval.request) }
        } catch (error: Exception) {
            history.markGap()
            val detail = error.message?.replace(password, "•••")?.trim()?.take(400)
            update { copy(message = "Ошибка чтения", errorMessage = detail?.takeIf(String::isNotEmpty) ?: "Ошибка чтения или записи BMS.", stale = true) }
        } finally {
            if (mode == MonitorMode.RECORD) withContext(NonCancellable) { refreshArchive() }
            operation = null
            update { copy(mode = null, stopping = false, recordingName = null) }
        }
    }

    internal fun acceptSnapshot(batch: BmsSnapshot, elapsedMs: Long = SystemClock.elapsedRealtime(),
                                expectedSensors: Int = 18, windowSeconds: Int = 6): BmsSnapshot {
        val quality = CaptureQuality.assess(batch, expectedSensors, windowSeconds)
        val assessed = if (quality.message.isEmpty()) batch else batch.copy(warnings = (batch.warnings + quality.message).distinct())
        history.addSnapshot(assessed, elapsedMs)
        val points = history.snapshot(elapsedMs)
        update {
            copy(snapshot = assessed, history = points, receivedAtElapsedMs = elapsedMs, stale = false,
                incomplete = quality.incomplete, captureNotice = quality.message)
        }
        return assessed
    }

    private suspend fun saveBatch(recording: CsvLogger.Recording?, batch: BmsSnapshot): CsvLogger.Recording {
        try {
            val saved = withContext(Dispatchers.IO) {
                if (recording == null) logger.start(batch) else recording.also { logger.append(it, batch) }
            }
            if (recording == null) update { copy(recordingName = saved.fileName) }
            return saved
        } catch (limit: CsvLimitException) {
            throw limit
        } catch (_: IOException) {
            throw IOException("Не удалось записать CSV. Запись остановлена.")
        }
    }

    internal fun export(name: String, destination: Uri) = archiveAction(
        success = "Копия CSV сохранена.",
        failure = "Не удалось сохранить копию CSV. Исходный файл сохранён в приложении."
    ) {
        val source = logger.savedFile(name)
        val out = resolver.openOutputStream(destination, "wt") ?: throw IOException("No output stream")
        out.use { output -> source.inputStream().use { it.copyTo(output) } }
    }

    internal fun delete(name: String) = archiveAction(
        success = "CSV удалён из приложения.",
        failure = "Не удалось удалить CSV."
    ) { logger.delete(name) }

    internal fun dismissHostKeyRequest(accepted: Boolean) = update {
        copy(hostKeyRequest = null, errorMessage = "", message = if (accepted) "SSH-ключ сохранён. Выберите режим чтения."
            else "Подключение отменено: SSH-ключ не подтверждён.")
    }

    internal fun archiveMessage(message: String) = update { copy(archiveMessage = message) }

    private fun archiveAction(success: String, failure: String, action: () -> Unit) {
        if (!current.idle) return
        update { copy(archiveBusy = true, archiveMessage = "Работа с файлом CSV…") }
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { action() }
                archiveMessage(success)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                archiveMessage(failure)
            } finally {
                update { copy(archiveBusy = false) }
            }
            refreshArchive()
        }
    }

    private suspend fun refreshArchive() {
        try {
            val files = withContext(Dispatchers.IO) { logger.list() }
            update { copy(files = files) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            archiveMessage("Не удалось прочитать список файлов CSV.")
        }
    }

    private val current: MonitorState get() = checkNotNull(mutableState.value)

    private fun update(transform: MonitorState.() -> MonitorState) {
        mutableState.value = current.transform()
    }

    override fun onCleared() {
        operation?.cancel()
        SshManager.close()
        super.onCleared()
    }

}
