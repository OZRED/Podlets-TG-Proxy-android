package com.podlets.tgproxy.data.feed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxyLinkParserTest {

    @Test
    fun parseFeed_extractsTgAndHttpsLinks_andDeduplicates() {
        val raw = """
            tg://proxy?server=1.2.3.4&port=443&secret=dd0123456789abcdef0123456789abcdef
            https://t.me/proxy?server=1.2.3.4&port=443&secret=dd0123456789abcdef0123456789abcdef
            https://t.me/proxy?server=example.org&port=8443&secret=ee0123456789abcdef0123456789abcdef676f6f676c652e636f6d
        """.trimIndent()

        val result = ProxyLinkParser.parse(raw)

        assertEquals(2, result.size)
        assertEquals("1.2.3.4", result[0].server)
        assertEquals(443, result[0].port)
        assertEquals("example.org", result[1].server)
        assertEquals(8443, result[1].port)
    }

    @Test
    fun parseFeed_extractsPlainTextServerPortSecret() {
        val text = "Server: 192.0.2.10 Port: 1443 Secret: dd00112233445566778899aabbccddeeff"

        val result = ProxyLinkParser.parse(text)

        assertEquals(1, result.size)
        assertEquals("192.0.2.10", result[0].server)
        assertEquals(1443, result[0].port)
        assertEquals("dd00112233445566778899aabbccddeeff", result[0].secret)
    }

    @Test
    fun looksLikeTelegramFeed_detectsMarkers() {
        assertTrue(ProxyLinkParser.looksLikeTelegramFeed("<div data-post=\"chan/1\"></div>"))
        assertFalse(ProxyLinkParser.looksLikeTelegramFeed("<html><body>Hello</body></html>"))
        assertFalse(ProxyLinkParser.looksLikeTelegramFeed(null))
    }
}
