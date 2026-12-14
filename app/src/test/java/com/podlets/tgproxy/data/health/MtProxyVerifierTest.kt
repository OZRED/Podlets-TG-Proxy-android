package com.podlets.tgproxy.data.health

import com.podlets.tgproxy.data.health.mtproxy.MtProxyVerifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Offline checks of the verifier plumbing: secret validation and the strict-mode
 * contract. Network paths (real req_pq/resPQ) are exercised on-device, not in unit tests.
 */
class MtProxyVerifierTest {

    @Test
    fun measurePing_rejectsInvalidSecret() {
        assertNull(MtProxyVerifier.measurePing("example.org", 8443, "not-a-secret"))
        assertNull(MtProxyVerifier.measurePing("example.org", 8443, ""))
    }

    @Test
    fun measurePing_strictFlagIsOptional() {
        // Both signatures compile: non-strict (default) and strict modes are exposed.
        // measurePing(host, port, secretHex, timeoutMs, strict, strictAttempts).
        MtProxyVerifier::class.java.methods
            .filter { it.name == "measurePing" }
            .let { overloads ->
                assertEquals(1, overloads.size)
                val params = overloads[0].parameters
                assertEquals(6, params.size)
                assertEquals(Boolean::class.java, params[4].type)
                assertEquals(Int::class.java, params[5].type)
            }
    }

    @Test
    fun defaultCheckTimeout_matchesConstant() {
        assertEquals(12_000, MtProxyVerifier.DEFAULT_CHECK_TIMEOUT_MS)
        assertTrue(MtProxyVerifier.DEFAULT_CHECK_TIMEOUT_MS >= 2000)
    }
}
