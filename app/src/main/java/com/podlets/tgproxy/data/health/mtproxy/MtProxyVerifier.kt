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
            val left = (timeoutMs - elapsed(start)).toInt().coerceAtLeast(500)
            // Strict mode: attempt 1 on this session with half the remaining budget;
            // on failure re-open a fresh session (new obfuscated init) for attempt 2.
            val firstBudget = if (strict) MtProtoTelegramCheck.splitBudget(left, 2)[0] else left
            var ok = MtProtoTelegramCheck.verifyWithSession(session, firstBudget, strict = false, label = label)
            if (!ok && strict) {
                session.close()
                val reLeft = (timeoutMs - elapsed(start)).toInt()
                if (reLeft >= 2000) {
                    ProxyCheckLog.progress(label, "STRICT: переоткрытие сессии (2/2, бюджет ${reLeft}ms)")
                    val session2 = MtProxyConnection.openSession(host, port, secretHex, reLeft)
                    if (session2 != null) {
                        try {
                            ok = MtProtoTelegramCheck.verifyWithSession(
                                session2,
                                MtProtoTelegramCheck.splitBudget(reLeft, 1)[0],
                                strict = false,
                                label = label
                            )
                        } finally {
                            session2.close()
                        }
                    }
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
