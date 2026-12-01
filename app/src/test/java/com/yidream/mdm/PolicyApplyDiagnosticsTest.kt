package com.yidream.mdm

import android.os.Build
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 34])
class PolicyApplyDiagnosticsTest {
    @Test fun reportsVersionsAndAtMostTwelveDistinctIdentifierOnlyFailures() {
        val diagnostics = PolicyApplyDiagnostics()
        repeat(30) {
            val issue = PolicyApplyIssue("permission_grant_refused", "com.example.app$it", "android.permission.RECORD_AUDIO")
            diagnostics.record(issue)
            diagnostics.record(issue)
        }
        val report = diagnostics.toJson()
        assertEquals(BuildConfig.VERSION_NAME, report.getString("app_version"))
        assertEquals(BuildConfig.VERSION_CODE, report.getInt("app_version_code"))
        assertEquals(Build.VERSION.SDK_INT, report.getInt("android_sdk"))
        val failures = report.getJSONArray("failures")
        assertEquals(12, failures.length())
        assertEquals("com.example.app0", failures.getJSONObject(0).getString("package_name"))
        assertEquals("com.example.app11", failures.getJSONObject(11).getString("package_name"))
        assertEquals(setOf("code", "package_name", "permission"), failures.getJSONObject(0).keys().asSequence().toSet())
    }

    @Test fun rejectsUnknownFailureCategoriesAndOmitsNonIdentifiers() {
        assertTrue(runCatching { PolicyApplyIssue("private exception message") }.isFailure)
        val diagnostics = PolicyApplyDiagnostics()
        diagnostics.record(PolicyApplyIssue("local_cache_failed", "private token value", "stack\ntrace"))
        diagnostics.record(PolicyApplyIssue("local_cache_failed"))
        val failures = diagnostics.toJson().getJSONArray("failures")
        assertEquals(1, failures.length())
        assertEquals(setOf("code"), failures.getJSONObject(0).keys().asSequence().toSet())
    }

    @Test fun aDeviceWithoutOwnerAuthorityStillFailsAndReportsWhy() = runBlocking {
        val diagnostics = PolicyApplyDiagnostics()
        val owner = DeviceOwnerManager(RuntimeEnvironment.getApplication())
        assertFalse(owner.applyRemoteAppPolicy(DevicePolicy(1, emptyMap(), emptyMap()), diagnostics::record) {})
        assertEquals("not_device_owner", diagnostics.toJson().getJSONArray("failures").getJSONObject(0).getString("code"))
    }

    @Test fun diagnosticIdentifiersAcceptTwoHundredCharactersAndOmitLongerValues() {
        val accepted = "com." + "a".repeat(196)
        val tooLong = accepted + "a"
        assertTrue(DevicePolicy.validPackageName(tooLong))
        val diagnostics = PolicyApplyDiagnostics()
        diagnostics.record(PolicyApplyIssue("permission_grant_refused", accepted, accepted))
        diagnostics.record(PolicyApplyIssue("permission_grant_refused", tooLong, tooLong))
        val failures = diagnostics.toJson().getJSONArray("failures")
        assertEquals(accepted, failures.getJSONObject(0).getString("package_name"))
        assertEquals(accepted, failures.getJSONObject(0).getString("permission"))
        assertEquals(setOf("code"), failures.getJSONObject(1).keys().asSequence().toSet())
    }
}
