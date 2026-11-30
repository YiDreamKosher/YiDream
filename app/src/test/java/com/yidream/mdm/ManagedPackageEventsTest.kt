package com.yidream.mdm

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 34])
class ManagedPackageEventsTest {
    @Test fun deviceOwnerReceivesPackageEventsAtRuntimeAndReleasesReceiverWhenServiceStops() {
        val app = RuntimeEnvironment.getApplication()
        val owner = DeviceOwnerManager(app)
        shadowOf(owner.dpm).setDeviceOwner(owner.adminComponent)
        val declaration = app.packageManager.getServiceInfo(ComponentName(app, ManagedDeviceAdminService::class.java), 0)
        assertEquals(Manifest.permission.BIND_DEVICE_ADMIN, declaration.permission)
        assertTrue(declaration.exported)
        val controller = Robolectric.buildService(ManagedDeviceAdminService::class.java).create()
        try {
            val wrapper = shadowOf(app).registeredReceivers.single { it.broadcastReceiver is ManagedPackageChangeReceiver }
            assertTrue(wrapper.intentFilter.hasAction(Intent.ACTION_PACKAGE_ADDED))
            assertTrue(wrapper.intentFilter.hasAction(Intent.ACTION_PACKAGE_REPLACED))
            assertTrue(wrapper.intentFilter.hasDataScheme("package"))
            if (Build.VERSION.SDK_INT >= 33) assertTrue(wrapper.flags and Context.RECEIVER_NOT_EXPORTED != 0)
        } finally { controller.destroy() }
        assertTrue(shadowOf(app).registeredReceivers.none { it.broadcastReceiver is ManagedPackageChangeReceiver })
    }

    @Test fun anUnmanagedInstallationDoesNotRunTheDeviceOwnerMonitor() {
        val app = RuntimeEnvironment.getApplication()
        val controller = Robolectric.buildService(ManagedDeviceAdminService::class.java).create()
        try {
            assertTrue(shadowOf(app).registeredReceivers.none { it.broadcastReceiver is ManagedPackageChangeReceiver })
        } finally { controller.destroy() }
    }
}
