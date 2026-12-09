package com.podlets.tgproxy.data.health.mtproxy

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Incremental parser of MTProto intermediate/padded-intermediate frames
 * (4-byte LE length prefix + payload; the payload is a self-delimiting
 * MTProto message, so trailing padding simply stays in the buffer).
 *
 * Handles the cases a per-record reader cannot: several frames packed into
 * one TLS record, or a frame split across multiple records.
 */
internal class IntermediateFrameParser(private val maxFrameSize: Int = 2 * 1024 * 1024) {
    private var buffer = ByteArray(0)
    private var offset = 0

    val bufferedBytes: Int get() = buffer.size - offset

    /** Appends raw (already decrypted) stream bytes. */
    fun feed(data: ByteArray) {
        if (data.isEmpty()) return
        buffer = if (offset > 0) {
            buffer.copyOfRange(offset, buffer.size) + data
        } else {
            buffer + data
        }
        offset = 0
    }

    /**
     * Returns the next complete frame payload, or null when more bytes are needed.
     */
    fun next(): ByteArray? {
        if (bufferedBytes < 4) return null
        val len = ByteBuffer.wrap(buffer, offset, 4).order(ByteOrder.LITTLE_ENDIAN).int and 0x7FFFFFFF
        if (len <= 0 || len > maxFrameSize) return null
        if (bufferedBytes < 4 + len) return null
        val frame = buffer.copyOfRange(offset + 4, offset + 4 + len)
        consume(4 + len)
        return frame
    }

    private fun consume(n: Int) {
        offset += n
        if (offset == buffer.size) {
            buffer = ByteArray(0)
            offset = 0
        } else if (offset > 8192) {
            buffer = buffer.copyOfRange(offset, buffer.size)
            offset = 0
        }
    }
}
