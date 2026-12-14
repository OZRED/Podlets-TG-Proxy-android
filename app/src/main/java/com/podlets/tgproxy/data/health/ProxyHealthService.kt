package com.podlets.tgproxy.data.health

import com.podlets.tgproxy.data.health.mtproxy.MtProxySecret
import com.podlets.tgproxy.data.health.mtproxy.MtProxyVerifier
import com.podlets.tgproxy.domain.ProxyEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive

data class ScanProgress(val completed: Int, val total: Int)

data class ProxyCheckResult(
    val entry: ProxyEntry,
    val isAvailable: Boolean,
    val pingMs: Int?
)

/**
 * Phase 1 — parallel availability (TCP).
 * Phase 2 / recheck — low-concurrency full check (MT + TCP RTT) for accurate ping.
 */
class ProxyHealthService(
    private val mtProxyTimeoutMs: Int = MtProxyVerifier.DEFAULT_CHECK_TIMEOUT_MS,
    private val tcpTimeoutMs: Int = 3500,
    private val availabilityConcurrency: Int = 12,
    private val refineConcurrency: Int = 2,
    private val strictMode: Boolean = false,
    private val strictAttempts: Int = 2
) {
    companion object {
        /**
         * In-flight checks keyed by `host:port:secret` — a manual 🔄 recheck, phase-2
         * refinement and background refresh never run two full checks of the same proxy
         * in parallel; the later caller awaits the running check's result.
         */
        private val inFlight =
            java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.CompletableDeferred<ProxyCheckResult>>()
    }

    private fun flightKey(proxy: ProxyEntry) = "${proxy.server}:${proxy.port}:${proxy.secret}"
    /** Parallel TCP availability; available proxies appear ASAP with provisional ping. */
    suspend fun scanAvailability(
        proxies: List<ProxyEntry>,
        onProgress: (ScanProgress) -> Unit = {},
        onChecked: (ProxyCheckResult) -> Unit = {}
    ) = runParallel(proxies, availabilityConcurrency, onProgress, onChecked) {
        checkAvailable(it)
    }

    /** Accurate ping pass — same measurement as manual refresh, low concurrency. */
    suspend fun refinePings(
        proxies: List<ProxyEntry>,
        onProgress: (ScanProgress) -> Unit = {},
        onChecking: (ProxyEntry) -> Unit = {},
        onChecked: (ProxyCheckResult) -> Unit = {}
    ) = runParallel(proxies, refineConcurrency, onProgress, onChecked, onChecking) {
        checkOne(it)
    }

    suspend fun checkOne(proxy: ProxyEntry): ProxyCheckResult = joinOrRunCheck(proxy) {
        withContext(Dispatchers.IO) {
            coroutineContext.ensureActive()
            val label = ProxyCheckLog.label(proxy.server, proxy.port)
            val mtPing = MtProxyVerifier.measurePing(
                host = proxy.server,
                port = proxy.port,
                secretHex = proxy.secret,
                timeoutMs = mtProxyTimeoutMs,
                strict = strictMode,
                strictAttempts = strictAttempts
            )
            val tcpPing = measureTcpPing(proxy.server, proxy.port, proxy.secret)
            if (mtPing == null && (tcpPing == null || strictMode)) {
                if (!strictMode) ProxyCheckLog.failure(label, "отбракован: MT-проверка и TCP недоступны")
                return@withContext ProxyCheckResult(proxy, isAvailable = false, pingMs = null)
            }
            ProxyCheckLog.verdict(
                label,
                ok = true,
                detail = "принят: mt=${mtPing ?: "-"}ms tcp=${tcpPing ?: "-"}ms${if (strictMode) " (strict: DC подтверждён)" else ""}"
            )
            ProxyCheckResult(
                entry = proxy,
                isAvailable = true,
                pingMs = tcpPing ?: mtPing
            )
        }
    }

    /** Lightweight TCP-only check for background refresh. */
    suspend fun checkLight(proxy: ProxyEntry): ProxyCheckResult = joinOrRunCheck(proxy) { checkAvailable(proxy) }

    /**
     * If a check of this proxy is already running anywhere in the app, await its
     * result instead of duplicating the network work; otherwise run [check].
     */
    private suspend fun joinOrRunCheck(
        proxy: ProxyEntry,
        check: suspend () -> ProxyCheckResult
    ): ProxyCheckResult {
        val key = flightKey(proxy)
        val existing = inFlight[key]
        if (existing != null) return existing.await()
        val deferred = kotlinx.coroutines.CompletableDeferred<ProxyCheckResult>()
        val race = inFlight.putIfAbsent(key, deferred)
        if (race != null) return race.await()
        try {
            val result = check()
            deferred.complete(result)
            return result
        } catch (e: kotlinx.coroutines.CancellationException) {
            deferred.cancel(e)
            throw e
        } catch (e: Exception) {
            deferred.completeExceptionally(e)
            throw e
        } finally {
            inFlight.remove(key, deferred)
        }
    }

    private suspend fun checkAvailable(proxy: ProxyEntry): ProxyCheckResult = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        val tcpPing = measureTcpPing(proxy.server, proxy.port, proxy.secret)
        if (tcpPing == null) {
            ProxyCheckLog.failure(ProxyCheckLog.label(proxy.server, proxy.port), "фаза 1: TCP недоступен")
            return@withContext ProxyCheckResult(proxy, isAvailable = false, pingMs = null)
        }
        ProxyCheckResult(proxy, isAvailable = true, pingMs = tcpPing)
    }

    private suspend fun runParallel(
        proxies: List<ProxyEntry>,
        concurrency: Int,
        onProgress: (ScanProgress) -> Unit,
        onChecked: (ProxyCheckResult) -> Unit,
        onChecking: (ProxyEntry) -> Unit = {},
        check: suspend (ProxyEntry) -> ProxyCheckResult
    ) = coroutineScope {
        if (proxies.isEmpty()) return@coroutineScope
        val total = proxies.size
        val completed = java.util.concurrent.atomic.AtomicInteger(0)
        val gate = Semaphore(concurrency.coerceAtLeast(1))

        proxies.map { proxy ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    try {
                        coroutineContext.ensureActive()
                        onChecking(proxy)
                        onChecked(check(proxy))
                    } finally {
                        onProgress(ScanProgress(completed.incrementAndGet(), total))
                    }
                }
            }
        }.awaitAll()
    }

    private fun measureTcpPing(host: String, port: Int, secret: String): Int? {
        if (MtProxySecret.parse(secret) == null) return null
        if (host.isBlank() || port !in 1..65535) return null
        // Resolve DNS once up front: Socket.connect(InetSocketAddress(host, ...)) would
        // resolve internally on every attempt, tripping on slow resolvers.
        val address = try {
            InetSocketAddress(java.net.InetAddress.getByName(host), port)
        } catch (_: Exception) {
            return null
        }
        val start = System.currentTimeMillis()
        return try {
            Socket().use { socket ->
                socket.connect(address, tcpTimeoutMs)
                if (socket.isConnected) {
                    maxOf(1, (System.currentTimeMillis() - start).toInt())
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }
}
