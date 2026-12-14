package com.podlets.tgproxy.data.health.mtproxy

import com.podlets.tgproxy.data.health.ProxyCheckLog

/**
 * Checks MTProxy like Telegram: Fake-TLS + obfuscated init; then MTProto to DC when possible.
 */
object MtProxyVerifier {
    const val DEFAULT_CHECK_TIMEOUT_MS = 12_000
    const val MAX_STRICT_ATTEMPTS = 3

    fun measurePing(
        host: String,
        port: Int,
        secretHex: String,
        timeoutMs: Int = DEFAULT_CHECK_TIMEOUT_MS,
        strict: Boolean = false,
        strictAttempts: Int = 2
    ): Int? {
        if (MtProxySecret.parse(secretHex) == null) return null
        val start = System.currentTimeMillis()
        val label = ProxyCheckLog.label(host, port)
        val session = MtProxyConnection.openSession(host, port, secretHex, timeoutMs) ?: return null
        return try {
            val left = (timeoutMs - elapsed(start)).toInt().coerceAtLeast(500)
            // Strict mode: the time budget is split across attempts; on each failure the
            // session is re-opened (new obfuscated init) while time remains.
            val attempts = if (strict) strictAttempts.coerceIn(1, MAX_STRICT_ATTEMPTS) else 1
            val firstBudget = if (attempts > 1) MtProtoTelegramCheck.splitBudget(left, attempts)[0] else left
            var ok = MtProtoTelegramCheck.verifyWithSession(session, firstBudget, strict = false, label = label)
            if (!ok && attempts > 1) {
                for (attempt in 2..attempts) {
                    session.close()
                    val reLeft = (timeoutMs - elapsed(start)).toInt()
                    if (reLeft < 2000) break
                    val remaining = attempts - attempt + 1
                    ProxyCheckLog.progress(label, "STRICT: переоткрытие сессии ($attempt/$attempts, бюджет ${reLeft}ms)")
                    val retrySession = MtProxyConnection.openSession(host, port, secretHex, reLeft)
                    if (retrySession == null) break
                    try {
                        ok = MtProtoTelegramCheck.verifyWithSession(
                            retrySession,
                            MtProtoTelegramCheck.splitBudget(reLeft, remaining)[0],
                            strict = false,
                            label = label
                        )
                    } finally {
                        retrySession.close()
                    }
                    if (ok) break
                }
            }
            if (ok) {
                val ping = maxOf(1, elapsed(start).toInt())
                ProxyCheckLog.verdict(label, ok = true, detail = "итог: OK, ${ping}ms${if (strict) " (strict)" else ""}")
                ping
            } else {
                ProxyCheckLog.verdict(label, ok = false, detail = "итог: FAIL")
                null
            }
        } finally {
            session.close()
        }
    }

    private fun elapsed(start: Long): Long = System.currentTimeMillis() - start
}
