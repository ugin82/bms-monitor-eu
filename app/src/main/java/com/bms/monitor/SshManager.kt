package com.bms.monitor

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong

object SshManager {
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val MAX_OUTPUT_BYTES = 2 * 1024 * 1024

    // Verified against the owner's BusyBox 1.29.3 and vnsMonitorCan on 2026-11-29.
    internal fun captureCommand(windowSeconds: Int): String {
        require(windowSeconds in 1..30)
        return "LD_LIBRARY_PATH=/mnt/hirain_app/usr/lib " +
            "/usr/bin/timeout -t $windowSeconds -s INT /mnt/hirain_app/usr/bin/vnsMonitorCan " +
            "-s:0x514,0x304,0x584,0x574,0x594"
    }

    private val mutex = Mutex()
    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val generation = AtomicLong()
    @Volatile private var session: Session? = null

    internal suspend fun capture(password: String, windowSeconds: Int = 6, target: SshTarget = SshTarget()): BmsSnapshot = withContext(Dispatchers.IO) {
        val timing = CaptureTiming(windowSeconds = windowSeconds)
        val requestedGeneration = generation.get()
        mutex.withLock {
            currentCoroutineContext().ensureActive()
            checkGeneration(requestedGeneration)
            require(password.isNotEmpty()) { "Введите пароль T-Box" }
            val keys = PinnedHostKeys(target)
            val connection = createSession(password, target, keys)
            var channel: ChannelExec? = null
            session = connection
            try {
                checkGeneration(requestedGeneration)
                try {
                    connection.connect(CONNECT_TIMEOUT_MS)
                } catch (error: Exception) {
                    keys.pending?.let { throw HostKeyApprovalRequired(it) }
                    throw error
                }
                connection.timeout = timing.readTimeoutMs.toInt()
                currentCoroutineContext().ensureActive()
                checkGeneration(requestedGeneration)
                val exec = connection.openChannel("exec") as ChannelExec
                channel = exec
                exec.setCommand(captureCommand(windowSeconds))
                exec.setInputStream(null)
                val stdout = exec.inputStream
                val stderr = exec.errStream
                val started = System.currentTimeMillis()
                currentCoroutineContext().ensureActive()
                checkGeneration(requestedGeneration)
                exec.connect(CONNECT_TIMEOUT_MS)
                currentCoroutineContext().ensureActive()
                checkGeneration(requestedGeneration)
                val output = readCapture(exec, stdout, stderr, requestedGeneration, timing.readTimeoutMs)
                val result = EuParser.parse(output, started, System.currentTimeMillis())
                if (result.cellPages.isEmpty() && result.sensorPages.isEmpty() &&
                    result.packTemps.all { it.status == ReadingStatus.MISSING } &&
                    result.soc.status == ReadingStatus.MISSING && result.isolationRaw == null) {
                    throw IOException("BMS не передал данные за $windowSeconds с. Увеличьте окно сбора в настройках; если это не помогает, проверьте доступность BMS. Чтение остановлено.")
                }
                result
            } finally {
                channel?.disconnect()
                connection.disconnect()
                if (session === connection) session = null
            }
        }
    }

    private fun createSession(password: String, target: SshTarget, keys: PinnedHostKeys): Session {
        val client = JSch()
        client.hostKeyRepository = keys
        return client.getSession(target.user, target.host, 22).apply {
            setConfig("StrictHostKeyChecking", "yes")
            setConfig("PreferredAuthentications", "password")
            setPassword(password)
            timeout = CONNECT_TIMEOUT_MS
        }
    }

    private suspend fun readCapture(
        channel: ChannelExec,
        stdout: InputStream,
        stderr: InputStream,
        requestedGeneration: Long,
        timeoutMs: Long
    ): String {
        val output = ByteArrayOutputStream()
        val errors = ByteArrayOutputStream()
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        val buffer = ByteArray(8192)
        while (true) {
            currentCoroutineContext().ensureActive()
            checkGeneration(requestedGeneration)
            if (System.nanoTime() >= deadline) throw IOException("Истекло время чтения BMS")
            drain(stdout, output, buffer)
            drain(stderr, errors, buffer)
            if (channel.isClosed && stdout.available() == 0 && stderr.available() == 0) break
            delay(25)
        }
        if (channel.exitStatus != 0) {
            throw IOException("Команда BMS завершилась с кодом ${channel.exitStatus}: " +
                errors.toString("UTF-8").take(400))
        }
        if (errors.size() != 0) throw IOException("T-Box сообщил ошибку: " + errors.toString("UTF-8").take(400))
        return output.toString("UTF-8")
    }

    private fun drain(input: InputStream, output: ByteArrayOutputStream, buffer: ByteArray) {
        // Bound each drain as well as the command so a noisy stream cannot starve cancellation.
        repeat(32) {
            if (input.available() == 0) return
            val count = input.read(buffer, 0, minOf(buffer.size, input.available()))
            if (count <= 0) return
            if (output.size() + count > MAX_OUTPUT_BYTES) throw IOException("Превышен предел данных BMS")
            output.write(buffer, 0, count)
        }
    }

    private fun checkGeneration(expected: Long) {
        if (generation.get() != expected) throw kotlinx.coroutines.CancellationException("Чтение остановлено")
    }

    fun close() {
        generation.incrementAndGet()
        val connection = session
        session = null
        // JSch disconnect can write to the socket; never perform it on the UI thread.
        if (connection != null) cleanupScope.launch { connection.disconnect() }
    }
}
