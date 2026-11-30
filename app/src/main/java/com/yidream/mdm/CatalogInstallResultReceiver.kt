package com.yidream.mdm

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

internal object CatalogInstallSessions {
    val pending = ConcurrentHashMap<Int, CompletableDeferred<SilentInstaller.Result>>()
}

class CatalogInstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val completion = CatalogInstallSessions.pending.remove(id)
        if (status != PackageInstaller.STATUS_SUCCESS) {
            completion?.complete(SilentInstaller.Result.Failure(
                intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Installation refusée par Android."))
            return
        }
        val expectedPackage = intent.getStringExtra(EXPECTED_PACKAGE)
        val pending = goAsync()
        scope.launch {
            try {
                // No success reaches YiDream's launch action before the installed package
                // has been checked again, including capabilities added by this new version.
                val enforced = try {
                    expectedPackage != null && confirmInstalledCatalogApp(context, expectedPackage)
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    false
                }
                completion?.complete(if (enforced) SilentInstaller.Result.Success else SilentInstaller.Result.Failure(
                    "L’application est installée mais reste verrouillée : ses règles n’ont pas pu être confirmées. Actualisez YiDream avant de l’ouvrir."))
            } finally { pending.finish() }
        }
    }

    companion object {
        internal const val EXPECTED_PACKAGE = "com.yidream.mdm.expected_package"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

internal suspend fun confirmInstalledCatalogApp(context: Context, packageName: String): Boolean {
    if (packageName == context.packageName) return true // The APK may restart its own process.
    if (!DevicePolicy.validPackageName(packageName)) return false
    val owner = DeviceOwnerManager(context)
    var confirmed = false
    try {
        val enforced = withTimeoutOrNull(8_000) {
            // A refused permission on another app is reported by the full policy sync;
            // it must not lock this otherwise permitted update after filtering completed.
            RemoteDevicePolicy.enforceLocal(context.applicationContext)
            true
        } == true
        val policy = RemoteDevicePolicy.current(context)
        confirmed = enforced && owner.isDeviceOwner() && policy != null && owner.isAppAllowedByPolicy(packageName, policy) &&
            !owner.isAppBlocked(packageName)
        return confirmed
    } finally {
        // Fail closed even if this callback follows a process restart without a readable session.
        if (!confirmed && owner.isDeviceOwner()) owner.setAppBlocked(packageName, true)
    }
}
