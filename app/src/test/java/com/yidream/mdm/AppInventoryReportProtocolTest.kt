package com.yidream.mdm

import java.io.IOException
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
class AppInventoryReportProtocolTest {
    private fun inventory() = JSONObject().put("schema_version", 1).put("total_installed", 0)
        .put("truncated", false).put("apps", JSONArray())
    private fun credential() = JSONObject().put("device_token", "scoped-test-token")

    @Test fun inventoryUsesItsOwnEndpointAndCannotAlterThePolicyApplicationResult() = runBlocking {
        var checks = 0
        val sent = mutableListOf<Pair<String, JSONObject>>()
        val successful = AppInventoryReportProtocol.sendBestEffort(9, { inventory() },
            credential = { checks++; credential() }) { route, body ->
            sent += route to body
            JSONArray().put(JSONObject().put("stored", true))
        }
        assertTrue(successful)
        assertEquals(3, checks)
        assertEquals("yd_report_device_apps", sent.single().first)
        assertEquals(9, sent.single().second.getInt("policy_revision"))
        assertEquals(setOf("device_token", "policy_revision", "inventory"), sent.single().second.keys().asSequence().toSet())
        assertFalse(sent.single().second.has("applied"))
    }

    @Test fun inventoryUploadAndCollectionFailuresAreBestEffortWithoutEndpointFallback() = runBlocking {
        for (problem in listOf(IOException("offline"), IllegalStateException("SERVICE_NOT_READY"),
            IllegalStateException("SERVICE_ERROR"))) {
            var calls = 0
            val result = AppInventoryReportProtocol.sendBestEffort(9, { inventory() }, ::credential) { _, _ ->
                calls++; throw problem
            }
            assertFalse(result)
            assertEquals(1, calls)
        }
        var calls = 0
        assertFalse(AppInventoryReportProtocol.sendBestEffort(9, { error("inventory unavailable") }, ::credential) { _, _ ->
            calls++; JSONArray()
        })
        assertEquals(0, calls)
    }

    @Test fun aReplacedSessionBeforeOrDuringCollectionCannotUploadAnyAppMetadata() = runBlocking {
        for (replaceDuringCollection in listOf(false, true)) {
            var current = replaceDuringCollection
            var calls = 0
            val error = runCatching {
                AppInventoryReportProtocol.sendBestEffort(9, { current = false; inventory() },
                    credential = { check(current) { "SESSION_CHANGED" }; credential() }) { _, _ ->
                    calls++; JSONArray()
                }
            }.exceptionOrNull()
            assertEquals("SESSION_CHANGED", error?.message)
            assertEquals(0, calls)
        }
    }

    @Test fun authorizationLossAndCancellationNeverBecomeAnOptionalUploadFailure() = runBlocking {
        for (problem in listOf(IllegalStateException("APP_ACCESS_DENIED"), IllegalStateException("SESSION_CHANGED"),
            CancellationException("cancelled"))) {
            val error = runCatching {
                AppInventoryReportProtocol.sendBestEffort(9, { inventory() }, ::credential) { _, _ -> throw problem }
            }.exceptionOrNull()
            assertSame(problem, error)
        }
    }
}
