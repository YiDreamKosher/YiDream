package com.yidream.mdm

import android.os.Bundle
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
class ChromeFamilyDnsPolicyTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val dnsKeys = ChromeFamilyDnsPolicy.keys

    @Test fun familyRequiresTheExactSecureResolver() {
        val restrictions = Bundle().apply { putString("HomepageLocation", "https://example.org") }
        assertFalse(ChromeFamilyDnsPolicy.matches(restrictions))
        ChromeFamilyDnsPolicy.applyTo(restrictions)
        assertTrue(ChromeFamilyDnsPolicy.matches(restrictions))
        assertEquals("secure", restrictions.getString("DnsOverHttpsMode"))
        assertEquals("https://family.cloudflare-dns.com/dns-query", restrictions.getString("DnsOverHttpsTemplates"))
        assertEquals("https://example.org", restrictions.getString("HomepageLocation"))
        restrictions.putString("DnsOverHttpsMode", "automatic")
        assertFalse(ChromeFamilyDnsPolicy.matches(restrictions))
        restrictions.putString("DnsOverHttpsMode", "secure")
        restrictions.putString("DnsOverHttpsTemplates", "https://example.org/dns-query")
        assertFalse(ChromeFamilyDnsPolicy.matches(restrictions))
    }

    @Test fun leavingFamilyModeRestoresOnlyDnsAndRetainsOtherSnapshots() {
        val previousResolver = "https://example.org/dns-query{?dns}"
        val urlKeys = setOf("URLBlocklist")
        val original = Bundle().apply {
            putString("DnsOverHttpsTemplates", previousResolver)
            putString("URLBlocklist", "[\"old.example\"]")
        }
        ChromeRestrictionBaseline.capture(context, original, dnsKeys + urlKeys)
        val current = Bundle(original).apply {
            ChromeFamilyDnsPolicy.applyTo(this)
            putString("URLBlocklist", "[\"*\"]")
            putBoolean("UnrelatedPolicy", true)
        }
        ChromeRestrictionBaseline.capture(context, current, dnsKeys + urlKeys)
        ChromeRestrictionBaseline.restoreInto(context, current, dnsKeys)
        assertTrue(ChromeRestrictionBaseline.matchesOriginal(context, current, dnsKeys))
        assertFalse(current.containsKey("DnsOverHttpsMode"))
        assertEquals(previousResolver, current.getString("DnsOverHttpsTemplates"))
        assertEquals("[\"*\"]", current.getString("URLBlocklist"))
        assertTrue(current.getBoolean("UnrelatedPolicy"))
        ChromeRestrictionBaseline.forget(context, dnsKeys)
        assertEquals(urlKeys, ChromeRestrictionBaseline.trackedKeys(context))
        ChromeRestrictionBaseline.restoreInto(context, current, urlKeys)
        assertTrue(ChromeRestrictionBaseline.matchesOriginal(context, current, urlKeys))
        assertEquals("[\"old.example\"]", current.getString("URLBlocklist"))

        current.putString("DnsOverHttpsMode", "off")
        ChromeRestrictionBaseline.restoreInto(context, current, dnsKeys)
        assertEquals("off", current.getString("DnsOverHttpsMode"))
    }

    @Test fun restorationChecksPriorValueAndTypeIncludingAnEmptyList() {
        val keys = setOf("IncognitoModeAvailability", "ForceGoogleSafeSearch", "AlternativeList", "EmptyList")
        val original = Bundle().apply {
            putInt("IncognitoModeAvailability", 1)
            putBoolean("ForceGoogleSafeSearch", false)
            putStringArray("AlternativeList", arrayOf("a", "b"))
            putStringArray("EmptyList", emptyArray())
        }
        ChromeRestrictionBaseline.capture(context, original, keys)
        val current = Bundle()
        assertFalse(ChromeRestrictionBaseline.matchesOriginal(context, current, keys))
        ChromeRestrictionBaseline.restoreInto(context, current, keys)
        assertTrue(ChromeRestrictionBaseline.matchesOriginal(context, current, keys))
        assertArrayEquals(arrayOf("a", "b"), current.getStringArray("AlternativeList"))
        assertArrayEquals(emptyArray<String>(), current.getStringArray("EmptyList"))
        assertTrue(current.containsKey("ForceGoogleSafeSearch"))
    }

    @Test fun refusesToReplaceARestrictionThatCannotBeRestored() {
        val original = Bundle().apply {
            putString("DnsOverHttpsMode", "off")
            putBundle("UnexpectedPolicy", Bundle())
        }
        assertThrows(IllegalStateException::class.java) {
            ChromeRestrictionBaseline.capture(context, original, setOf("DnsOverHttpsMode", "UnexpectedPolicy"))
        }
        assertTrue(ChromeRestrictionBaseline.trackedKeys(context).isEmpty())
    }
}
