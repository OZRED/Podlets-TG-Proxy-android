package com.podlets.tgproxy.data.health.mtproxy

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

internal class TlBuffer(initial: Int = 64) {
    private val buf = ByteBuffer.allocate(initial).order(ByteOrder.LITTLE_ENDIAN)

    fun bytes(): ByteArray {
        val out = ByteArray(buf.position())
        buf.flip()
        buf.get(out)
        buf.clear()
        buf.order(ByteOrder.LITTLE_ENDIAN)
        return out
    }

    fun writeInt(value: Int) = buf.putInt(value)
    fun writeBytes(data: ByteArray) = buf.put(data)

    fun writeInt128(value: ByteArray) {
        require(value.size == 16)
        writeBytes(value)
    }

    companion object {
        fun randomInt128(): ByteArray = ByteArray(16).also { Random.Default.nextBytes(it) }
    }
}

internal class TlReader(data: ByteArray) {
    private val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)

    fun readInt(): Int = buf.int

    fun readInt128(): ByteArray {
        val out = ByteArray(16)
        buf.get(out)
        return out
    }
}
