package com.yidream.mdm

import android.os.Bundle

/** Chrome for Android supports both mandatory settings from version 85. */
internal object ChromeFamilyDnsPolicy {
    private const val MODE = "DnsOverHttpsMode"
    private const val TEMPLATES = "DnsOverHttpsTemplates"
    private const val FAMILY_RESOLVER = "https://family.cloudflare-dns.com/dns-query"
    val keys = setOf(MODE, TEMPLATES)

    fun applyTo(restrictions: Bundle) {
        restrictions.putString(MODE, "secure")
        restrictions.putString(TEMPLATES, FAMILY_RESOLVER)
    }

    fun matches(restrictions: Bundle): Boolean =
        restrictions.getString(MODE) == "secure" && restrictions.getString(TEMPLATES) == FAMILY_RESOLVER
}
