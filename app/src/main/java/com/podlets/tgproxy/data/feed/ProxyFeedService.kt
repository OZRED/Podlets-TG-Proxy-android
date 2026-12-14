package com.podlets.tgproxy.data.feed

import android.util.Log
import com.podlets.tgproxy.data.network.HttpDownloadHelper
import com.podlets.tgproxy.domain.ProxyEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** Загрузка MTProto прокси из источников (TGStat, каналы). */
class ProxyFeedService {
    suspend fun fetchToList(
        output: MutableList<ProxyEntry>,
        sources: List<String>? = null,
        log: ((String) -> Unit)? = null,
        progress: ((CollectProgress) -> Unit)? = null
    ) {
        val targetUrls = sources ?: TGSTAT_URLS
        if (targetUrls.isEmpty()) {
            return
        }
        val seen = linkedSetOf<String>()
        val startMsg = "Загрузка источников прокси (${targetUrls.size})…"
        log?.invoke(startMsg)
        Log.i("PodletsTGProxy", startMsg)
        progress?.invoke(CollectProgress(proxiesFound = 0))

        var loadedAny = false
        for (url in targetUrls) {
            coroutineContext.ensureActive()
            try {
                val feedMsg = "Лента: $url…"
                log?.invoke(feedMsg)
                Log.i("PodletsTGProxy", feedMsg)

                val html = HttpDownloadHelper.download(url, timeoutMs = 20_000L, maxAttempts = 2)
                var parsed = ProxyLinkParser.parseFeed(html)
                if (parsed.isEmpty() && !ProxyLinkParser.looksLikeTelegramFeed(html)) {
                    parsed = fetchApiFallback(html, url, seen, output, log)
                }
                if (parsed.isNotEmpty()) {
                    val added = emitNewProxies(parsed, seen, output)
                    val addedMsg = "Лента: $url, +$added прокси"
                    log?.invoke(addedMsg)
                    Log.i("PodletsTGProxy", addedMsg)
                    progress?.invoke(CollectProgress(proxiesFound = seen.size))
                    if (added > 0 || seen.isNotEmpty()) {
                        loadedAny = true
                    }
                } else {
                    val noPostsMsg = "Лента: ответ без постов, пробуем следующий URL…"
                    log?.invoke(noPostsMsg)
                    Log.w("PodletsTGProxy", noPostsMsg)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val errMsg = "Ошибка ленты $url: ${e.message}"
                log?.invoke(errMsg)
                Log.e("PodletsTGProxy", errMsg, e)
            }
        }

        if (!loadedAny && seen.isEmpty()) {
            throw IllegalStateException("Не удалось загрузить прокси из источников")
        }
        val doneMsg = "Сбор завершён: ${seen.size} прокси"
        log?.invoke(doneMsg)
        Log.i("PodletsTGProxy", doneMsg)
        progress?.invoke(CollectProgress(proxiesFound = seen.size))
    }

    private fun emitNewProxies(
        parsed: List<ProxyEntry>,
        seen: MutableSet<String>,
        output: MutableList<ProxyEntry>
    ): Int {
        var added = 0
        for (p in parsed) {
            if (!seen.add(p.key)) continue
            added++
            output.add(p)
        }
        return added
    }

    /**
     * SPA fallback: the page body has no proxy links of its own (the site renders
     * them via JS). Ask [FeedApiScanner] for same-origin API candidates, download
     * the promising ones (plus the page's JS bundles that may reveal more) and
     * parse whatever comes back with the regular parser.
     */
    private suspend fun fetchApiFallback(
        html: String,
        sourceUrl: String,
        seen: MutableSet<String>,
        output: MutableList<ProxyEntry>,
        log: ((String) -> Unit)?
    ): List<ProxyEntry> {
        val scanMsg = "Лента: ссылок в ответе нет, ищем API источника…"
        log?.invoke(scanMsg)
        Log.i("PodletsTGProxy", scanMsg)

        val candidates = LinkedHashSet(FeedApiScanner.findEndpoints(html, sourceUrl))
        if (candidates.size < FeedApiScanner.MAX_CANDIDATES) {
            for (asset in FeedApiScanner.findScriptAssets(html, sourceUrl)) {
                if (candidates.size >= FeedApiScanner.MAX_CANDIDATES) break
                coroutineContext.ensureActive()
                val js = runCatching {
                    HttpDownloadHelper.download(asset, timeoutMs = 10_000L, maxAttempts = 1)
                }.getOrNull() ?: continue
                FeedApiScanner.findEndpoints(js, sourceUrl).forEach { candidates.add(it) }
            }
        }
        if (candidates.isEmpty()) {
            val noneMsg = "Лента: API источника не найден, пробуем следующий URL…"
            log?.invoke(noneMsg)
            Log.i("PodletsTGProxy", noneMsg)
            return emptyList()
        }

        val result = mutableListOf<ProxyEntry>()
        for (candidate in candidates) {
            coroutineContext.ensureActive()
            val apiMsg = "Лента: пробуем API $candidate…"
            log?.invoke(apiMsg)
            Log.i("PodletsTGProxy", apiMsg)
            try {
                val body = HttpDownloadHelper.download(candidate, timeoutMs = 15_000L, maxAttempts = 1)
                val parsed = ProxyLinkParser.parseFeed(body)
                if (parsed.isNotEmpty()) {
                    val apiOkMsg = "Лента: API $candidate, +${parsed.size} прокси"
                    log?.invoke(apiOkMsg)
                    Log.i("PodletsTGProxy", apiOkMsg)
                    result.addAll(parsed)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val apiErrMsg = "Лента: API $candidate недоступен (${e.message})"
                log?.invoke(apiErrMsg)
                Log.w("PodletsTGProxy", apiErrMsg)
            }
            if (result.size >= 200) break
        }
        return result
    }

    companion object {
        private val TGSTAT_URLS = listOf(
            "https://tgstat.com/channel/@ProxyMTProto",
            "https://tgstat.ru/channel/@ProxyMTProto",
            "https://trustat.me/telegram/channels/proxymtproto"
        )
    }
}
