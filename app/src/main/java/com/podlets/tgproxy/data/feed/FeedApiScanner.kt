package com.podlets.tgproxy.data.feed

import java.net.URI

/**
 * Finds candidate JSON/API endpoints for SPA-style proxy hubs.
 *
 * Some feed sources render their proxy list via JavaScript: the raw HTML the app
 * downloads contains no proxy links at all, only inline scripts or bundled .js
 * assets that fetch a backend endpoint. This scanner extracts relative/same-origin
 * endpoint candidates from such bodies; the feed service downloads the candidates
 * and parses them as a fallback when the first body yields zero proxies.
 *
 * Pure text processing — no network access here, so it stays unit-testable.
 */
object FeedApiScanner {
    /** Inline fetch-style calls: fetch('…'), axios.get("…"), $.getJSON('…'). */
    private val callRegex = Regex(
        """(?:fetch|axios(?:\.\w+)?|\$\.(?:get|getJSON|ajax))\s*\(\s*['"]([^'"]+)['"]""",
        RegexOption.IGNORE_CASE
    )

    /** open('GET', 'url') / open("POST", "url") — XHR form. */
    private val xhrOpenRegex = Regex(
        """open\s*\(\s*['"](?:GET|POST)['"]\s*,\s*['"]([^'"]+)['"]""",
        RegexOption.IGNORE_CASE
    )

    /** Quoted path-like strings carrying typical data-endpoint markers (incl. minified bundles). */
    private val markerPathRegex = Regex(
        """['"](/[A-Za-z0-9_./?=-]*(?:api|action=|\.json|list)[A-Za-z0-9_./?=&-]*)['"]""",
        RegexOption.IGNORE_CASE
    )

    /** <script src="…"> assets of the same origin, for secondary scanning. */
    private val scriptSrcRegex = Regex(
        """<script[^>]+src=["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )

    const val MAX_CANDIDATES = 3
    const val MAX_SCRIPT_ASSETS = 4

    /**
     * Endpoint candidates found in [body] (the first downloaded page or a JS bundle),
     * resolved against [sourceUrl], same origin only, at most [MAX_CANDIDATES].
     */
    fun findEndpoints(body: String, sourceUrl: String): List<String> {
        val base = runCatching { URI(sourceUrl) }.getOrNull() ?: return emptyList()
        val origin = originOf(base)

        val found = linkedSetOf<String>()
        for (regex in listOf(callRegex, xhrOpenRegex, markerPathRegex)) {
            for (match in regex.findAll(body)) {
                addCandidate(match.groupValues[1], base, origin, found)
            }
        }
        return found.take(MAX_CANDIDATES)
    }

    /** Same-origin <script src> asset URLs worth scanning for endpoints. */
    fun findScriptAssets(html: String, sourceUrl: String): List<String> {
        val base = runCatching { URI(sourceUrl) }.getOrNull() ?: return emptyList()
        val origin = originOf(base)
        val out = linkedSetOf<String>()
        for (match in scriptSrcRegex.findAll(html)) {
            val absolute = resolveAgainst(match.groupValues[1], base) ?: continue
            if (absolute.startsWith(origin)) out.add(absolute)
            if (out.size >= MAX_SCRIPT_ASSETS) break
        }
        return out.toList()
    }

    private fun addCandidate(raw: String, base: URI, origin: String, out: MutableSet<String>) {
        val cleaned = raw.trim().takeIf { it.length in 4..200 } ?: return
        val absolute = resolveAgainst(cleaned, base) ?: return
        if (!absolute.startsWith(origin)) return
        if (!looksLikeFeedEndpoint(absolute)) return
        out.add(absolute)
    }

    private fun looksLikeFeedEndpoint(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("api") ||
            lower.contains("action=") ||
            lower.contains(".json") ||
            lower.substringAfterLast('/').contains("list")
    }

    private fun resolveAgainst(raw: String, base: URI): String? {
        if (raw.startsWith("http://") || raw.startsWith("https://")) return raw
        if (raw.startsWith("//")) return "https:$raw"
        if (raw.startsWith("?") || raw.startsWith("/") || raw.startsWith(".")) {
            return runCatching { base.resolve(raw).toString() }.getOrNull()
        }
        // Relative path without leading slash (e.g. "index.php?action=list").
        return runCatching { base.resolve(raw).toString() }.getOrNull()
    }

    private fun originOf(base: URI): String =
        "${base.scheme}://${base.host}${if (base.port > 0) ":${base.port}" else ""}"
}
