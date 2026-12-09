package com.podlets.tgproxy.data.health.mtproxy

import com.podlets.tgproxy.data.health.ProxyCheckLog

/**
 * MTProxy auth + optional MTProto req_pq/resPQ through the tunnel (tgnet checkProxy path).
 */
internal object MtProtoTelegramCheck {
    private const val REQ_PQ_MULTI = 0xbe7e8ef1.toInt() // req_pq_multi#be7e8ef1
    private const val RES_PQ = 0x05162463

    fun verify(host: String, port: Int, secretHex: String, timeoutMs: Int): Boolean {
        val session = MtProxyConnection.openSession(host, port, secretHex, timeoutMs) ?: return false
        return try {
            verifyWithSession(session, timeoutMs, label = ProxyCheckLog.label(host, port))
        } finally {
            session.close()
        }
    }

    /**
     * MTProxy handshake succeeded; try req_pq/resPQ through this session.
     * [timeoutMs] is the budget for THIS attempt; callers (strict mode) split the
     * remaining time across attempts and may re-open the session between them.
     */
    fun verifyWithSession(session: MtProxySession, timeoutMs: Int, strict: Boolean = false, label: String? = null): Boolean {
        val budget = splitBudget(timeoutMs, if (strict) 2 else 1)
        if (tryResPq(session, budget[0], label)) return true
        if (strict) {
            if (label != null) ProxyCheckLog.progress(label, "STRICT: подтверждение DC не получено, повторная попытка (${budget[1]}ms, 2/2)")
            if (tryResPq(session, budget[1], label)) return true
            if (label != null) ProxyCheckLog.failure(label, "STRICT: отсев — req_pq/resPQ не подтверждён после 2 попыток")
            return false
        }
        return true // MTProxy obfuscated init already validated secret
    }

    /**
     * Splits [totalMs] across [attempts] attempts: the first gets half of the
     * budget (so a second attempt always has real time left), the rest share what
     * remains. Each attempt is never given less than the minimum viable budget.
     */
    fun splitBudget(totalMs: Int, attempts: Int, minBudgetMs: Int = 2000): List<Int> {
        val n = attempts.coerceIn(1, 8)
        if (n == 1) return listOf(totalMs.coerceAtLeast(minBudgetMs))
        val first = maxOf(minBudgetMs, totalMs / 2)
        val rest = maxOf(minBudgetMs, totalMs - first)
        return listOf(first, rest)
    }

    private fun tryResPq(session: MtProxySession, timeoutMs: Int, label: String?): Boolean {
        return try {
            val transport = MtProtoTransport(session, timeoutMs)
            val nonce = TlBuffer.randomInt128()
            val reqPq = TlBuffer().apply {
                writeInt(REQ_PQ_MULTI)
                writeInt128(nonce)
            }.bytes()
            transport.sendPlainMessage(reqPq)
            if (label != null) ProxyCheckLog.progress(label, "req_pq отправлен, жду resPQ")
            val resBody = receiveWithRetry(transport, 5) ?: run {
                if (label != null) ProxyCheckLog.failure(label, "DC не ответил на req_pq (таймаут после 5 попыток чтения)")
                return false
            }
            val reader = TlReader(resBody)
            if (reader.readInt() != RES_PQ) {
                if (label != null) ProxyCheckLog.failure(label, "неожиданный ответ DC (не resPQ)")
                return false
            }
            if (!reader.readInt128().contentEquals(nonce)) {
                if (label != null) ProxyCheckLog.failure(label, "nonce mismatch — ответ DC не соответствует запросу")
                return false
            }
            if (label != null) ProxyCheckLog.progress(label, "req_pq/resPQ подтверждён — живой Telegram DC за прокси")
            true
        } catch (e: Exception) {
            if (label != null) ProxyCheckLog.failure(label, "req_pq/resPQ ошибка: ${e.javaClass.simpleName}")
            false
        }
    }

    private fun receiveWithRetry(transport: MtProtoTransport, attempts: Int): ByteArray? {
        repeat(attempts) {
            transport.receivePlainMessage()?.let { return it }
        }
        return null
    }
}
