package com.yidream.mdm

import android.app.admin.DeviceAdminService
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build

/** Android binds the device-owner service; package events require runtime registration on O+. */
class ManagedDeviceAdminService : DeviceAdminService() {
    private var packageChanges: ManagedPackageChangeReceiver? = null

    override fun onCreate() {
        super.onCreate()
        if (!DeviceOwnerManager(this).isDeviceOwner()) return
        val receiver = ManagedPackageChangeReceiver()
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else {
            // Both PACKAGE_* actions are protected system broadcasts. Ordinary apps
            // cannot forge them on Android 8-12, which predates NOT_EXPORTED.
            @Suppress("DEPRECATION")
            registerReceiver(receiver, filter)
        }
        packageChanges = receiver
        // Also catch a package installed while Android was restarting this process.
        ManagedPackageChangeReceiver.refresh(this)
    }

    override fun onDestroy() {
        packageChanges?.let { unregisterReceiver(it) }
        packageChanges = null
        super.onDestroy()
    }
}
