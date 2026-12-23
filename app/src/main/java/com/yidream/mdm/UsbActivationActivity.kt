package com.yidream.mdm

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock

/** Android allows the authorized ADB shell to reach this entry point via DUMP. */
class UsbActivationActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val raw = runCatching { intent.getStringExtra(EXTRA) }.getOrNull()
        intent.removeExtra(EXTRA)
        val pinRequested = intent.hasExtra(PIN_EXTRA)
        val pin = runCatching { intent.getStringExtra(PIN_EXTRA) }.getOrNull()
        intent.removeExtra(PIN_EXTRA)
        val code = raw?.takeIf { it.length == 32 }
            ?.let { runCatching { AccountInput.administratorCode(it) }.getOrNull() }
        if (code != null && (!pinRequested || pin?.matches(Regex("[0-9]{6}")) == true) &&
            DeviceOwnerManager(this).isDeviceOwner()) {
            UsbActivation.offer(code, pin)
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        finish()
    }

    companion object {
        const val EXTRA = "yidream_activation_code"
        const val PIN_EXTRA = "yidream_activation_pin"
    }
}

/** The long server credential and optional PIN stay in process memory, never in view state. */
internal object UsbActivation {
    internal class Handoff(val code: String, val pin: String?, private val offeredAt: Long) {
        private var failures = 0
        fun expired(): Boolean = SystemClock.elapsedRealtime() - offeredAt >=
            (if (pin == null) 120_000L else 15 * 60_000L)
        fun match(input: String): Boolean {
            if (expired() || failures >= 5 || pin == null) return false
            if (pin == input) return true
            failures++
            return false
        }
        fun exhausted(): Boolean = failures >= 5
    }

    private var pending: Handoff? = null

    @Synchronized fun offer(code: String, pin: String? = null) {
        pending = Handoff(code, pin, SystemClock.elapsedRealtime())
    }

    @Synchronized fun take(): Handoff? {
        val handoff = pending ?: return null
        if (handoff.expired() || handoff.pin == null) pending = null
        return handoff.takeUnless { it.expired() }
    }

    @Synchronized fun finish(handoff: Handoff) {
        if (pending === handoff) pending = null
    }
}
