package com.yidream.mdm

import org.json.JSONArray
import org.json.JSONObject

/** An older server may lack diagnostics; authorization or validation errors never downgrade. */
internal object PolicyReportProtocol {
    suspend fun send(
        revision: Long,
        applied: Boolean,
        diagnostics: JSONObject?,
        credential: () -> JSONObject,
        request: suspend (String, JSONObject) -> JSONArray
    ): JSONArray {
        fun body() = credential().put("policy_revision", revision).put("applied", applied)
        if (diagnostics != null) {
            try {
                return request("yd_report_device_policy_v3", body()
                    .put("diagnostics", JSONObject(diagnostics.toString())))
            } catch (error: IllegalStateException) {
                if (error.message != "SERVICE_NOT_READY") throw error
            }
        }
        return request("yd_report_device_policy_v2", body())
    }
}
