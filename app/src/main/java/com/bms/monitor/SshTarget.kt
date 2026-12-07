package com.bms.monitor

import android.util.Base64
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.UserInfo
import java.io.IOException
import java.security.MessageDigest

internal data class SshTarget(val host: String = DEFAULT_HOST, val user: String = "root", val trustedKey: String? = null) {
    init {
        require(validHost(host)) { "Введите IP-адрес или имя узла без порта" }
        require(validUser(user)) { "Введите имя пользователя SSH" }
    }
    companion object {
        const val DEFAULT_HOST = "172.16.100.20"
        fun validHost(host: String): Boolean {
            if (host.length !in 1..253 || !host.matches(Regex("[a-zA-Z0-9.-]+"))) return false
            if (host.all { it.isDigit() || it == '.' } && '.' in host) {
                val parts = host.split('.')
                return parts.size == 4 && parts.all { part -> part.toIntOrNull()?.let { it in 0..255 } == true }
            }
            return host.split('.').all { it.length in 1..63 && it.first().isLetterOrDigit() && it.last().isLetterOrDigit() }
        }
        fun validUser(user: String) = user.matches(Regex("[a-zA-Z0-9_.-]{1,64}[$]?"))
    }
}

internal data class HostKeyRequest(val host: String, val key: String, val previousKey: String?) {
    val fingerprint: String get() = fingerprint(key)
    val previousFingerprint: String? get() = previousKey?.let(::fingerprint)
    private fun fingerprint(value: String): String = "SHA256:" + Base64.encodeToString(
        MessageDigest.getInstance("SHA-256").digest(Base64.decode(value, Base64.NO_WRAP)),
        Base64.NO_WRAP or Base64.NO_PADDING
    )
}

internal class HostKeyApprovalRequired(val request: HostKeyRequest) : IOException("Требуется подтверждение SSH-ключа T-Box.")

/** Refuse an unknown/changed key before authentication; the UI can explicitly save it and retry. */
internal class PinnedHostKeys(private val target: SshTarget) : HostKeyRepository {
    var pending: HostKeyRequest? = null
        private set
    private val known = target.trustedKey?.let { HostKey(target.host, Base64.decode(it, Base64.NO_WRAP)) }

    override fun check(host: String, key: ByteArray): Int {
        if (host != target.host) return HostKeyRepository.NOT_INCLUDED
        val encoded = Base64.encodeToString(key, Base64.NO_WRAP)
        if (encoded == target.trustedKey) return HostKeyRepository.OK
        pending = HostKeyRequest(target.host, encoded, target.trustedKey)
        return if (known == null) HostKeyRepository.NOT_INCLUDED else HostKeyRepository.CHANGED
    }
    override fun add(hostkey: HostKey?, ui: UserInfo?) = Unit
    override fun remove(host: String?, type: String?) = Unit
    override fun remove(host: String?, type: String?, key: ByteArray?) = Unit
    override fun getKnownHostsRepositoryID() = "BMS Monitor EU"
    override fun getHostKey(): Array<HostKey> = listOfNotNull(known).toTypedArray()
    override fun getHostKey(host: String?, type: String?): Array<HostKey> =
        getHostKey().filter { (host == null || it.host == host) && (type == null || it.type == type) }.toTypedArray()
}
