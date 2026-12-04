package com.podlets.tgproxy.data

import com.podlets.tgproxy.domain.ProxyEntry
import org.junit.Assert.assertEquals
import org.junit.Test

class TelegramLinkBuilderTest {

    @Test
    fun buildTg_and_buildHttps_preserveParamsAndTrimWhitespace() {
        val entry = ProxyEntry(
            server = " 127.0.0.1 ",
            port = 1443,
            secret = " dd00112233445566778899aabbccddeeff "
        )

        assertEquals(
            "tg://proxy?server=127.0.0.1&port=1443&secret=dd00112233445566778899aabbccddeeff",
            TelegramLinkBuilder.buildTg(entry)
        )
        assertEquals(
            "https://t.me?server=127.0.0.1&port=1443&secret=dd00112233445566778899aabbccddeeff",
            TelegramLinkBuilder.buildHttps(entry)
        )
    }
}
