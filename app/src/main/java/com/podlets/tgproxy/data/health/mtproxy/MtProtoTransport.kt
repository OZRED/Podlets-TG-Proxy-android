package com.podlets.tgproxy.data.health.mtproxy

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * MTProto intermediate protocol over an authenticated MTProxy tunnel (tgnet Connection::sendMessageData).
 *
 * Incoming bytes (TLS 0x17 record payloads or raw stream) are decrypted into a
 * shared queue; intermediate/padded-intermediate frames are parsed from that
 * queue — several frames per record or a frame split across records are fine.
 */
internal class MtProtoTransport(
    private val session: MtProxySession,
    private val timeoutMs: Int
) {
    private val encryptStream = session.sendCipher
    private val decryptStream = session.recvCipher
    private val tlsRecordHeader = byteArrayOf(0x17, 0x03, 0x03)
    private val messageIds = MtProtoMessageId()
    private val frames = IntermediateFrameParser()

    fun sendPlainMessage(body: ByteArray) {
        val inner = ByteArray(20 + body.size)
        ByteBuffer.wrap(inner).order(ByteOrder.LITTLE_ENDIAN).apply {
            putLong(0L)
            putLong(messageIds.next())
            putInt(body.size)
            put(body)
        }
        sendPacket(wrapIntermediate(inner))
    }

    /**
     * Next complete MTProto unencrypted message (TL payload), or null when the
     * connection closed / timed out before one arrived.
     */
    fun receivePlainMessage(): ByteArray? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val frame = frames.next()
            if (frame != null) {
                if (frame.size < 20) continue // transport error/ack frame — skip
                val bb = ByteBuffer.wrap(frame).order(ByteOrder.LITTLE_ENDIAN)
                bb.long // auth_key_id = 0
                bb.long // msg_id
                val len = bb.int
                if (len <= 0 || frame.size < 20 + len) continue
                return frame.copyOfRange(20, 20 + len)
            }
            if (!pumpMore(session.input, deadline)) return null
        }
    }

    private fun wrapIntermediate(inner: ByteArray): ByteArray {
        // Padded intermediate (tgnet ProtocolTypeDD/TLS): length prefix counts payload +
        // 0-15 random padding bytes appended after the (self-delimiting) MTProto message.
        val padLen = MtCrypto.randomBytes(4).let { (it[0].toInt() and 0x0F) }
        val total = inner.size + padLen
        val lenBytes = ByteArray(4)
        ByteBuffer.wrap(lenBytes).order(ByteOrder.LITTLE_ENDIAN).putInt(total)
        return encryptStream.process(lenBytes) +
            encryptStream.process(inner) +
            encryptStream.process(MtCrypto.randomBytes(padLen))
    }

    private fun sendPacket(payload: ByteArray) {
        if (session.tlsWrapped) {
            val frame = ByteArray(5 + payload.size)
            System.arraycopy(tlsRecordHeader, 0, frame, 0, 3)
            frame[3] = ((payload.size shr 8) and 0xFF).toByte()
            frame[4] = (payload.size and 0xFF).toByte()
            System.arraycopy(payload, 0, frame, 5, payload.size)
            session.output.write(frame)
        } else {
            session.output.write(payload)
        }
        session.output.flush()
    }

    /** Reads more socket bytes, decrypts them into the frame queue. False = EOF/timeout. */
    private fun pumpMore(input: InputStream, deadline: Long): Boolean {
        val chunk = if (session.tlsWrapped) readTlsRecord(input, deadline) else readRawChunk(input, deadline)
        chunk ?: return false
        if (chunk.isNotEmpty()) frames.feed(decryptStream.process(chunk))
        return true
    }

    /** One TLS 0x17 record payload, or null on EOF/timeout/non-0x17 record. */
    private fun readTlsRecord(input: InputStream, deadline: Long): ByteArray? {
        while (System.currentTimeMillis() < deadline) {
            val header = readExact(input, 5, deadline) ?: return null
            if (header[0] != 0x17.toByte() || header[1] != 0x03.toByte() || header[2] != 0x03.toByte()) {
                continue // CCS / other non-application records are skipped
            }
            val len = ((header[3].toInt() and 0xFF) shl 8) or (header[4].toInt() and 0xFF)
            if (len <= 0 || len > 64 * 1024) continue
            return readExact(input, len, deadline)
        }
        return null
    }

    /** Raw stream chunk for non-TLS tunnels (length prefixes live inside the encrypted stream). */
    private fun readRawChunk(input: InputStream, deadline: Long): ByteArray? {
        val buf = ByteArray(4096)
        while (System.currentTimeMillis() < deadline) {
            val read = input.read(buf)
            if (read < 0) return null
            if (read > 0) return buf.copyOf(read)
        }
        return null
    }

    private fun readExact(input: InputStream, length: Int, deadline: Long): ByteArray? {
        val buf = ByteArray(length)
        var off = 0
        while (off < length) {
            if (System.currentTimeMillis() > deadline) return null
            val read = input.read(buf, off, length - off)
            if (read < 0) return null
            if (read == 0) continue
            off += read
        }
        return buf
    }
}
