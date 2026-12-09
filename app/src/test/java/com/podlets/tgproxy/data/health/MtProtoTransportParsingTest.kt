package com.podlets.tgproxy.data.health

import com.podlets.tgproxy.data.health.mtproxy.IntermediateFrameParser
import com.podlets.tgproxy.data.health.mtproxy.MtProtoMessageId
import com.podlets.tgproxy.data.health.mtproxy.MtProtoTelegramCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MtProtoTransportParsingTest {

    private fun frame(payload: ByteArray): ByteArray {
        val len = payload.size
        return byteArrayOf(
            (len and 0xFF).toByte(),
            ((len shr 8) and 0xFF).toByte(),
            ((len shr 16) and 0xFF).toByte(),
            ((len shr 24) and 0xFF).toByte()
        ) + payload
    }

    @Test
    fun parser_singleFrame() {
        val p = IntermediateFrameParser()
        assertNull(p.next())
        p.feed(frame(byteArrayOf(1, 2, 3, 4)))
        assertEquals(byteArrayOf(1, 2, 3, 4).toList(), p.next()!!.toList())
        assertNull(p.next())
    }

    @Test
    fun parser_frameSplitAcrossFeeds() {
        val p = IntermediateFrameParser()
        val whole = frame(ByteArray(10) { it.toByte() })
        p.feed(whole.copyOfRange(0, 3))
        assertNull(p.next())
        p.feed(whole.copyOfRange(3, 8))
        assertNull(p.next())
        p.feed(whole.copyOfRange(8, whole.size))
        val frame = p.next()
        assertEquals(10, frame!!.size)
        assertNull(p.next())
    }

    @Test
    fun parser_twoFramesInOneFeed() {
        val p = IntermediateFrameParser()
        p.feed(frame(ByteArray(4)) + frame(byteArrayOf(9, 9)))
        assertEquals(4, p.next()!!.size)
        assertEquals(byteArrayOf(9, 9).toList(), p.next()!!.toList())
        assertNull(p.next())
    }

    @Test
    fun parser_trailingPaddingRemainsInBuffer() {
        val p = IntermediateFrameParser()
        // Frame + 3 random padding bytes (padded intermediate).
        p.feed(frame(ByteArray(8)) + byteArrayOf(0x55, 0x66, 0x77))
        assertEquals(8, p.next()!!.size)
        assertNull(p.next()) // padding is not a frame
        assertEquals(3, p.bufferedBytes)
    }

    @Test
    fun splitBudget_leavesRealTimeForSecondAttempt() {
        val two = MtProtoTelegramCheck.splitBudget(10_000, 2)
        assertEquals(2, two.size)
        assertEquals(5_000, two[0])
        assertEquals(5_000, two[1])
        assertTrue(two.all { it >= 2_000 })

        // Small budgets: each attempt still gets the minimum viable budget.
        val small = MtProtoTelegramCheck.splitBudget(3_000, 2)
        assertTrue(small[0] >= 2_000 && small[1] >= 2_000)

        val single = MtProtoTelegramCheck.splitBudget(12_000, 1)
        assertEquals(12_000, single[0])
    }

    @Test
    fun msgId_isDivisibleByFourAndIncreasing() {
        val gen = MtProtoMessageId()
        val first = gen.next()
        val second = gen.next()
        assertTrue(first % 4 == 0L)
        assertTrue(second % 4 == 0L)
        assertTrue(second > first)
    }
}
