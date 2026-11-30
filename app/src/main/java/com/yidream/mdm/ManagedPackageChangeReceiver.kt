package com.yidream.mdm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** System package events refresh restrictions and newly requested music permissions. */
class ManagedPackageChangeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REPLACED) ||
            intent.data?.scheme != "package" || intent.data?.schemeSpecificPart == context.packageName) return
        val owner = DeviceOwnerManager(context)
        // During USB preparation the exact acknowledged configuration owns this operation.
        if (!owner.isDeviceOwner() || !owner.isDebuggingBlocked()) return
        val pending = goAsync()
        scope.launch {
            try {
                withTimeoutOrNull(8_000) {
                    RemoteDevicePolicy.enforceLocal(context.applicationContext)
                    RemoteDevicePolicy.sync(context.applicationContext)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The persisted periodic job will retry; a package broadcast must not crash the app.
            } finally { pending.finish() }
        }
    }

    companion object { private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO) }
}
