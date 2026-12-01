package com.yidream.mdm

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PolicyReportProtocolTest {
    private fun diagnostics() = JSONObject().put("failures", JSONArray())
    private fun credential() = JSONObject().put("device_token", "test-device-session")

    @Test fun diagnosticReportUsesV3AndPreservesTheActualFailureResult() = runBlocking {
        val calls = mutableListOf<Pair<String, JSONObject>>()
        PolicyReportProtocol.send(7, false, diagnostics(), ::credential) { route, body ->
            calls += route to body
            JSONArray().put(JSONObject().put("revision", 7))
        }
        assertEquals(1, calls.size)
        assertEquals("yd_report_device_policy_v3", calls.single().first)
        assertFalse(calls.single().second.getBoolean("applied"))
        assertEquals(7, calls.single().second.getInt("policy_revision"))
        assertTrue(calls.single().second.has("diagnostics"))
    }

    @Test fun missingNewEndpointFallsBackWithFreshCredentialsAndNoExtraLegacyArguments() = runBlocking {
        val calls = mutableListOf<Pair<String, JSONObject>>()
        var checked = 0
        PolicyReportProtocol.send(7, false, diagnostics(), { checked++; credential() }) { route, body ->
            calls += route to body
            if (route.endsWith("_v3")) error("SERVICE_NOT_READY")
            JSONArray()
        }
        assertEquals(2, checked)
        assertEquals(listOf("yd_report_device_policy_v3", "yd_report_device_policy_v2"), calls.map { it.first })
        assertFalse(calls.last().second.has("diagnostics"))
        assertFalse(calls.last().second.getBoolean("applied"))
    }

    @Test fun authorizationValidationAndServiceErrorsNeverTryAnOlderEndpoint() = runBlocking {
        for (message in listOf("APP_ACCESS_DENIED", "SERVICE_ERROR", "SERVICE_UNAVAILABLE", "SESSION_CHANGED")) {
            var requests = 0
            val failure = runCatching {
                PolicyReportProtocol.send(7, false, diagnostics(), ::credential) { _, _ ->
                    requests++; error(message)
                }
            }.exceptionOrNull()
            assertEquals(message, failure?.message)
            assertEquals(1, requests)
        }
    }

    @Test fun sessionChangedDuringCapabilityCheckCannotSendTheLegacyReport() = runBlocking {
        var active = true
        var requests = 0
        val failure = runCatching {
            PolicyReportProtocol.send(7, false, diagnostics(), {
                check(active) { "SESSION_CHANGED" }; credential()
            }) { _, _ ->
                requests++; active = false; error("SERVICE_NOT_READY")
            }
        }.exceptionOrNull()
        assertEquals("SESSION_CHANGED", failure?.message)
        assertEquals(1, requests)
    }

    @Test fun cancelledReportDoesNotRetryOrBecomeASuccess() = runBlocking {
        var requests = 0
        val failure = runCatching {
            PolicyReportProtocol.send(7, false, diagnostics(), ::credential) { _, _ ->
                requests++; throw CancellationException("cancelled")
            }
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(1, requests)
    }
}
