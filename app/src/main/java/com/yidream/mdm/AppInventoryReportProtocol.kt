package com.yidream.mdm

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

/** Inventory transport cannot turn a successful policy application into a protection failure. */
internal object AppInventoryReportProtocol {
    suspend fun sendBestEffort(
        revision: Long,
        inventory: suspend () -> JSONObject,
        credential: () -> JSONObject,
        request: suspend (String, JSONObject) -> JSONArray
    ): Boolean = try {
        currentCoroutineContext().ensureActive()
        credential()
        val snapshot = inventory()
        currentCoroutineContext().ensureActive()
        val body = credential().put("policy_revision", revision).put("inventory", snapshot)
        request("yd_report_device_apps", body)
        currentCoroutineContext().ensureActive()
        credential()
        true
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        if (error.message in setOf("SESSION_CHANGED", "APP_ACCESS_DENIED", "SESSION_EXPIRED", "SIGN_IN_REQUIRED")) throw error
        // A missing endpoint, rejected snapshot or transient upload failure keeps the last inventory.
        false
    }
}
