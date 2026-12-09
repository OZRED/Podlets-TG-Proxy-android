package com.podlets.tgproxy.data.health.mtproxy

import com.podlets.tgproxy.data.health.ProxyCheckLog

/**
 * Checks MTProxy like Telegram: Fake-TLS + obfuscated init; then MTProto to DC when possible.
 */
object MtProxyVerifier {
    const val DEFAULT_CHECK_TIMEOUT_MS = 12_000

    fun measurePing(
        host: String,
        port: Int,
        secretHex: String,
        timeoutMs: Int = DEFAULT_CHECK_TIMEOUT_MS,
        strict: Boolean = false
    ): Int? {
        if (MtProxySecret.parse(secretHex) == null) return null
        val start = System.currentTimeMillis()
        val label = ProxyCheckLog.label(host, port)
        val session = MtProxyConnection.openSession(host, port, secretHex, timeoutMs) ?: return null
        return try {
            val left = (timeoutMs - (System.currentTimeMillis() - start)).toInt().coerceAtLeast(500)
            if (MtProtoTelegramCheck.verifyWithSession(session, left, strict, label)) {
                val ping = maxOf(1, (System.currentTimeMillis() - start).toInt())
                ProxyCheckLog.progress(label, "итог: OK, ${ping}ms${if (strict) " (strict)" else ""}")
                ping
            } else {
                ProxyCheckLog.failure(label, "итог: FAIL")
                null
            }
        } finally {
            session.close()
        }
    }
}
