package com.yidream.mdm

import android.app.admin.DeviceAdminService
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat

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
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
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
