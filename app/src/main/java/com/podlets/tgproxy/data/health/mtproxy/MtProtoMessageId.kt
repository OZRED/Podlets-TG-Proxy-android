package com.podlets.tgproxy.data.health.mtproxy

/**
 * Per-session MTProto msg_id generator (client-to-server: lower bit 2 cleared).
 * Session-local counter with a random start prevents collisions between
 * concurrent checks (the previous global counter was shared across sessions).
 */
internal class MtProtoMessageId {
    private var seq = MtCrypto.randomBytes(2).let { ((it[0].toInt() and 0xFF) shl 8) or (it[1].toInt() and 0xFF) }

    @Synchronized
    fun next(): Long {
        val now = System.currentTimeMillis() / 1000
        seq = (seq + 1) and 0xFFFF
        return (now shl 32) or ((seq * 4).toLong())
    }
}
