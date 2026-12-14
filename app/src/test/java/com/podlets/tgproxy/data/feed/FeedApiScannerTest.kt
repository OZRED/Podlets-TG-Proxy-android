package com.podlets.tgproxy.data.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedApiScannerTest {

    private val base = "https://proxy.example.com/"

    @Test
    fun findEndpoints_extractsFetchCalls_andDropsForeignHosts() {
        val html = """
            <html><body><script>
              fetch('index.php?action=list');
              fetch('/api/v2/data.json');
              fetch('https://other.example.org/api/list');
            </script></body></html>
        """.trimIndent()

        val endpoints = FeedApiScanner.findEndpoints(html, base)

        assertEquals(
            listOf(
                "https://proxy.example.com/index.php?action=list",
                "https://proxy.example.com/api/v2/data.json"
            ),
            endpoints
        )
    }

    @Test
    fun findEndpoints_findsMarkerPathsInMinifiedBundle() {
        val js = "var cfg={list:\"/index.php?action=list\"},f=()=>fetch(cfg.list);"

        val endpoints = FeedApiScanner.findEndpoints(js, base)

        assertTrue(endpoints.contains("https://proxy.example.com/index.php?action=list"))
    }

    @Test
    fun findEndpoints_capsCandidateCount() {
        val js = (1..6).joinToString(";") { "fetch('/api/source$it.json');" }

        val endpoints = FeedApiScanner.findEndpoints(js, base)

        assertEquals(FeedApiScanner.MAX_CANDIDATES, endpoints.size)
    }

    @Test
    fun findScriptAssets_keepsSameOriginOnly() {
        val html = """
            <script src="js/main.js?v=3.8"></script>
            <script src="https://cdn.other.example/app.js"></script>
            <script src="/assets/app.min.js?v=2"></script>
        """.trimIndent()

        val assets = FeedApiScanner.findScriptAssets(html, base)

        assertEquals(
            listOf(
                "https://proxy.example.com/js/main.js?v=3.8",
                "https://proxy.example.com/assets/app.min.js?v=2"
            ),
            assets
        )
    }
}
