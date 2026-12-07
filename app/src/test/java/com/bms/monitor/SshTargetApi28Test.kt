package com.bms.monitor

import android.content.Context
import android.util.Base64
import com.jcraft.jsch.HostKeyRepository
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class SshTargetApi28Test {
    private val context get() = RuntimeEnvironment.getApplication()
    private val key = "AAAAC3NzaC1lZDI1NTE5AAAAIIQJFnqMtPxrKQ56UR4jjhoyNPoA6dchA9n4bmDgyGgx"

    @Before fun reset() {
        context.getSharedPreferences("monitor_settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun validatesAddressesAndUsersWithoutAcceptingUrlsPortsOrShellText() {
        for (host in listOf("172.16.100.20", "tbox.local", "localhost")) assertTrue(SshTarget.validHost(host))
        for (host in listOf("", "256.1.1.1", "192.168.1", "ssh://tbox", "host:22", "host name", "host;id", ".host")) {
            assertFalse(host, SshTarget.validHost(host))
        }
        assertTrue(SshTarget.validUser("root"))
        assertTrue(SshTarget.validUser("diagnostic-user"))
        assertFalse(SshTarget.validUser("root@host"))
        assertFalse(SshTarget.validUser("root\n"))
    }

    @Test fun freshInstallLearnsOnlyExplicitlyAcceptedKeyAndScopesItByHost() {
        val settings = MonitorSettings(context)
        assertNull(settings.target.trustedKey)
        val bytes = Base64.decode(key, Base64.NO_WRAP)
        val repo = PinnedHostKeys(settings.target)
        assertEquals(HostKeyRepository.NOT_INCLUDED, repo.check(settings.target.host, bytes))
        val request = repo.pending!!
        assertTrue(request.fingerprint.startsWith("SHA256:"))
        assertNull(MonitorSettings(context).target.trustedKey)
        settings.trustHostKey(request)
        assertEquals(HostKeyRepository.OK, PinnedHostKeys(MonitorSettings(context).target).check(settings.target.host, bytes))
        settings.save("password", StartupAction.MANUAL, target = SshTarget("192.168.1.20", "diagnostic"))
        assertNull(MonitorSettings(context).target.trustedKey)
        assertEquals("diagnostic", MonitorSettings(context).target.user)
    }

    @Test fun changedKeyIsRejectedWithoutReplacingSavedKey() {
        val settings = MonitorSettings(context)
        settings.trustHostKey(HostKeyRequest(SshTarget.DEFAULT_HOST, key, null))
        val other = Base64.decode(key, Base64.NO_WRAP).apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
        val repo = PinnedHostKeys(settings.target)
        assertEquals(HostKeyRepository.CHANGED, repo.check(settings.target.host, other))
        assertEquals(key, repo.pending!!.previousKey)
        assertNotEquals(repo.pending!!.fingerprint, repo.pending!!.previousFingerprint)
        assertEquals(key, MonitorSettings(context).target.trustedKey)
    }

    @Test fun upgradeFromOwnerBuildPreservesPreviouslyPinnedKey() {
        context.getSharedPreferences("monitor_settings", Context.MODE_PRIVATE).edit()
            .putString("startup_action", "MANUAL").putString("ssh_password", "custom-password").commit()
        val settings = MonitorSettings(context)
        assertEquals(key, settings.target.trustedKey)
        assertEquals("custom-password", settings.password)
    }
}
