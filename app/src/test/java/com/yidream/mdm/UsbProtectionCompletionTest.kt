package com.yidream.mdm

import android.content.Context
import android.os.Bundle
import android.os.Looper
import android.os.UserManager
import android.view.View
import android.widget.Button
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], shadows = [SingleAdminRestrictionsShadow::class], qualifiers = "en-w360dp-h800dp-xhdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class UsbProtectionCompletionTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val owner get() = DeviceOwnerManager(app)
    private val users get() = requireNotNull(app.getSystemService(UserManager::class.java))
    private val configuration get() = File(app.getExternalFilesDir(null), "yidream_config.json")
    private val receipt get() = File(configuration.parentFile, "yidream_config_applied.json")
    private val key = "A".repeat(43) + "="
    private val nonce = "90c0e024-62e3-48ec-8c4a-6d148d3745c1"
    private val fake = FakeAppAccountClient(savedSession = true)
    private lateinit var controller: ActivityController<MainActivity>
    private val activity get() = controller.get()
    private val action get() = activity.findViewById<Button>(R.id.homeProtectionComplete)

    @Before fun setUp() {
        AppAccountDependencies.factory = { fake }
        AppUpdatesDependencies.factory = { OfflineAppUpdateFixture }
        for (name in listOf("yidream_unlock", "yidream_usb_app_profile", "yidream_device_portal",
            "yidream_account_session", "yidream_installation_lock", "yidream_app_visibility_restore")) {
            app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
        }
        configuration.delete()
        receipt.delete()
        shadowOf(owner.dpm).setDeviceOwner(owner.adminComponent)
    }

    @After fun tearDown() {
        if (::controller.isInitialized) controller.pause().stop().destroy()
        configuration.delete()
        receipt.delete()
        AppAccountDependencies.factory = { AppAccountService(it) }
        AppUpdatesDependencies.reset()
    }

    private fun launch(importProfile: Boolean = true) {
        if (importProfile) {
            configuration.parentFile?.mkdirs()
            configuration.writeText(JSONObject().put("app_profile", "qin")
                .put("allowed_packages", JSONArray()).put("profile_request_id", nonce)
                .put("unlock_intermediate_key", key).toString())
        }
        // These lifecycle/authorization tests need inflated views, not a rendered window.
        // Avoid Robolectric's platform audio/Bluetooth shadow initialization on window attach.
        controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume()
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test fun existingAccountKeepsReceiptReadableUntilExplicitCompletionThenReallyLocksDebugging() {
        launch()
        assertFalse(configuration.exists())
        assertEquals(nonce, JSONObject(receipt.readText()).getString("profile_request_id"))
        assertFalse("USB remains available for the exact preparation receipt", owner.isDebuggingBlocked())
        assertEquals(View.VISIBLE, action.visibility)
        assertEquals(1, fake.validations)

        action.performClick()
        idle()

        assertEquals("Completion must freshly validate the account", 2, fake.validations)
        assertTrue(owner.isDebuggingBlocked())
        assertTrue(users.hasUserRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES))
        assertFalse("Approved updates must remain installable", users.hasUserRestriction(UserManager.DISALLOW_INSTALL_APPS))
        assertTrue(owner.hasUpdateCompatibleLockdown())
        assertEquals(View.GONE, action.visibility)
        assertEquals(nonce, JSONObject(receipt.readText()).getString("profile_request_id"))
    }

    @Test fun appearanceRecreationPreservesUsbPreparationUntilFreshExplicitCompletion() {
        launch()
        activity.findViewById<View>(R.id.tabSettings).performClick()
        activity.findViewById<View>(R.id.settingsOpenAppearance).performClick()
        assertEquals(1, fake.validations)
        assertFalse(owner.isDebuggingBlocked())
        assertFalse(configuration.exists())

        // Theme and locale changes recreate the Activity after the USB input has
        // already been consumed, so the preparation state must survive in the Bundle.
        val state = Bundle()
        controller.saveInstanceState(state).pause().stop().destroy()
        controller = Robolectric.buildActivity(MainActivity::class.java).create(state).start().resume()
        idle()

        assertEquals("Recreated workspace still requires a fresh account validation", 2, fake.validations)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.settingsPageAppearance).visibility)
        assertFalse("Changing appearance must leave the preparation receipt readable over USB", owner.isDebuggingBlocked())
        assertEquals(nonce, JSONObject(receipt.readText()).getString("profile_request_id"))

        activity.findViewById<View>(R.id.tabHome).performClick()
        assertEquals(View.VISIBLE, action.visibility)
        action.performClick()
        idle()

        assertEquals("Explicit completion must revalidate again after recreation", 3, fake.validations)
        assertTrue(owner.isDebuggingBlocked())
        assertTrue(owner.hasUpdateCompatibleLockdown())
        assertEquals(View.GONE, action.visibility)
        assertEquals(nonce, JSONObject(receipt.readText()).getString("profile_request_id"))
    }

    @Test fun rejectedFreshValidationCannotFinishAndDoesNotLeaveADeferredCompletionRequest() {
        launch()
        fake.validationFailure = AccountRequestException(403, "APP_ACCESS_DENIED")
        action.performClick()
        idle()
        assertFalse(owner.isDebuggingBlocked())
        assertNull(activity.findViewById<View>(R.id.pageHome))

        fake.validationFailure = null
        controller.pause().resume()
        idle()
        assertFalse("A failed explicit request must not run on a later ordinary validation", owner.isDebuggingBlocked())
        assertEquals(View.VISIBLE, action.visibility)
    }

    @Test fun aCachedOfflineValidationCannotFinishProtection() {
        launch()
        fake.access = fake.access.copy(offline = true, offlineUntil = System.currentTimeMillis() + 60_000)
        action.performClick()
        idle()
        assertFalse(owner.isDebuggingBlocked())
        assertEquals(View.GONE, action.visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.offlineBanner).visibility)
    }

    @Test fun aChangedBoundDeviceCannotConsumeTheCompletionRequest() {
        launch()
        fake.access = fake.access.copy(deviceId = "90c0e024-62e3-48ec-8c4a-6d148d3745c2")
        action.performClick()
        idle()
        assertFalse(owner.isDebuggingBlocked())
    }

    @Test fun aFailedUsbImportCannotOfferOrRunCompletionEvenWithAValidStoredKey() {
        UnlockManager(app).storeIntermediateKey(key)
        configuration.parentFile?.mkdirs()
        configuration.writeText("""{"app_profile":"qin","allowed_packages":[],"profile_request_id":"$nonce"}""")
        launch(importProfile = false)
        assertTrue(configuration.exists())
        assertFalse(receipt.exists())
        assertFalse(owner.isDebuggingBlocked())
        assertEquals(View.GONE, action.visibility)
        val validations = fake.validations
        action.performClick()
        idle()
        assertEquals(validations, fake.validations)
        assertFalse(owner.isDebuggingBlocked())
    }

    @Test fun receiptFailureRemainsBlockedAfterConsumedConfigurationAndRecreation() {
        // A directory at the receipt destination makes the real atomic rename fail
        // after the valid configuration has already been applied and deleted.
        assertTrue(receipt.mkdirs())
        launch()
        assertFalse(configuration.exists())
        assertTrue(receipt.isDirectory)
        assertTrue("The imported maintenance key is valid despite the receipt failure",
            UnlockManager(app).hasKeyConfigured())
        assertEquals(activity.getString(R.string.lockdown_incomplete),
            ShadowToast.getTextOfLatestToast().toString())
        assertFalse(owner.isDebuggingBlocked())
        assertEquals(View.GONE, action.visibility)

        assertTrue(receipt.delete())
        val state = Bundle()
        controller.saveInstanceState(state).pause().stop().destroy()
        controller = Robolectric.buildActivity(MainActivity::class.java).create(state).start().resume()
        idle()

        assertFalse(configuration.exists())
        assertFalse(receipt.exists())
        assertTrue(UnlockManager(app).hasKeyConfigured())
        assertEquals(2, fake.validations)
        assertFalse("A missing input file after recreation must not erase the failed receipt state",
            owner.isDebuggingBlocked())
        assertEquals(View.GONE, action.visibility)
        action.performClick()
        idle()
        assertEquals("A failed preparation cannot request another validation to finish", 2, fake.validations)
        assertFalse(owner.isDebuggingBlocked())
    }

    @Test fun aMissingMaintenanceKeyOrUnboundAccountCannotOfferCompletion() {
        launch(importProfile = false)
        assertEquals(View.GONE, action.visibility)
        assertFalse(owner.isDebuggingBlocked())
        UnlockManager(app).storeIntermediateKey(key)
        fake.access = fake.access.copy(deviceId = null)
        controller.pause().resume()
        idle()
        assertEquals(View.GONE, action.visibility)
        assertFalse(owner.isDebuggingBlocked())
    }

    @Test fun aCancelledOlderValidationCannotClearTheReplacementCompletionRequest() {
        launch()
        val releaseCancelled = CompletableDeferred<Unit>()
        val releaseCurrent = CompletableDeferred<AppAccess>()
        var started = 0
        var completionPending = true
        var finished = 0
        val accepted = mutableListOf<AppAccess>()
        val delayedClient = object : AppAccountClient {
            override val hasSession = true
            override suspend fun validateSession(): AppAccess {
                started++
                return if (started == 1) {
                    try {
                        CompletableDeferred<AppAccess>().await()
                    } finally {
                        // Model transport cleanup which completes after a replacement starts.
                        withContext(NonCancellable) { releaseCancelled.await() }
                    }
                } else releaseCurrent.await()
            }
            override suspend fun activateCode(code: String): AppAccess = error("Not an activation test")
            override suspend fun logout() = Unit
        }
        val gate = AccountGateController(activity, delayedClient, { false }, {},
            authenticated = { access, _ -> accepted += access },
            validationFinished = { completionPending = false; finished++ })
        gate.showLogin()
        gate.resume(null)
        idle()
        assertEquals(1, started)
        gate.resume(null)
        idle()
        assertEquals(2, started)

        releaseCancelled.complete(Unit)
        idle()
        assertTrue("Older cancelled cleanup must leave the newer completion request intact", completionPending)
        assertEquals(0, finished)
        assertTrue(accepted.isEmpty())

        releaseCurrent.complete(fake.access)
        idle()
        assertFalse(completionPending)
        assertEquals(1, finished)
        assertEquals(listOf(fake.access), accepted)
        gate.pause()
    }
}
