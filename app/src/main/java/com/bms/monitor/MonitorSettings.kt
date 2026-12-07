package com.bms.monitor

import android.content.Context

internal enum class StartupAction(val title: String, val mode: MonitorMode?) {
    MANUAL("Ничего не начинать", null),
    READ("Считать один раз", MonitorMode.SINGLE),
    OBSERVE("Начать наблюдение", MonitorMode.OBSERVE)
}

internal data class CaptureTiming(val pauseSeconds: Int = 10, val windowSeconds: Int = 6) {
    init {
        require(pauseSeconds in 0..60)
        require(windowSeconds in 1..30)
    }
    val readTimeoutMs: Long get() = (windowSeconds + 9) * 1000L
    val cycleFreshnessMs: Long get() = maxOf(20_000L, (pauseSeconds + windowSeconds + 10) * 1000L)
}

internal class MonitorSettings(context: Context) {
    private val preferences = context.getSharedPreferences("monitor_settings", Context.MODE_PRIVATE)

    init {
        if (!preferences.contains("host_keys_initialized")) {
            val editor = preferences.edit().putBoolean("host_keys_initialized", true)
            // Existing 1.3/1.4 installs used this verified key. Fresh installs learn their own T-Box.
            if (preferences.contains("startup_action")) editor.putString("host_key:${SshTarget.DEFAULT_HOST}",
                "AAAAC3NzaC1lZDI1NTE5AAAAIIQJFnqMtPxrKQ56UR4jjhoyNPoA6dchA9n4bmDgyGgx")
            editor.apply()
        }
    }

    val target: SshTarget get() {
        val host = preferences.getString("ssh_host", null) ?: SshTarget.DEFAULT_HOST
        val user = preferences.getString("ssh_user", null) ?: "root"
        return SshTarget(host, user, preferences.getString("host_key:$host", null))
    }

    fun trustHostKey(request: HostKeyRequest) {
        require(SshTarget.validHost(request.host))
        preferences.edit().putString("host_key:${request.host}", request.key).apply()
    }

    val password: String get() = preferences.getString("ssh_password", null) ?: "oelinux123"
    val sensorCount: Int get() = preferences.getInt("sensor_count", 18).coerceIn(1, SENSOR_PROTOCOL_SLOTS)
    val timing: CaptureTiming get() = CaptureTiming(
        preferences.getInt("pause_seconds", 10).coerceIn(0, 60),
        preferences.getInt("window_seconds", 6).coerceIn(1, 30)
    )
    val startupAction: StartupAction get() = StartupAction.values().firstOrNull {
        it.name == preferences.getString("startup_action", null)
    } ?: StartupAction.MANUAL

    fun save(password: String, startupAction: StartupAction, sensorCount: Int = this.sensorCount,
             timing: CaptureTiming = this.timing, target: SshTarget = this.target) {
        require(password.isNotEmpty())
        require(sensorCount in 1..SENSOR_PROTOCOL_SLOTS)
        preferences.edit().putString("ssh_password", password)
            .putString("startup_action", startupAction.name).putInt("sensor_count", sensorCount)
            .putString("ssh_host", target.host).putString("ssh_user", target.user)
            .putInt("pause_seconds", timing.pauseSeconds).putInt("window_seconds", timing.windowSeconds).apply()
    }
}
