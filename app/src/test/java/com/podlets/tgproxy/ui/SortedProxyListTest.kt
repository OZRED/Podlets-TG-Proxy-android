package com.podlets.tgproxy.ui

import com.podlets.tgproxy.domain.ProxyEntry
import com.podlets.tgproxy.domain.SortMode
import org.junit.Assert.assertEquals
import org.junit.Test

class SortedProxyListTest {

    @Test
    fun snapshot_sortsByPingAndRatingCorrectly() {
        val list = SortedProxyList()
        val slowHighRating = ProxyEntry(server = "a.example", port = 443, secret = "s1", reactionsCount = 50)
        val fastLowRating = ProxyEntry(server = "b.example", port = 443, secret = "s2", reactionsCount = 5)

        list.upsertAvailable(slowHighRating, pingMs = 120)
        list.upsertAvailable(fastLowRating, pingMs = 35)

        list.setSortMode(SortMode.Rating)
        val byRating = list.snapshot()
        assertEquals("a.example", byRating[0].server)

        list.setSortMode(SortMode.Ping)
        val byPing = list.snapshot()
        assertEquals("b.example", byPing[0].server)
    }
}
