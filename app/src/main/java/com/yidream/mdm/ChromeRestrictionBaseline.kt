package com.yidream.mdm

import android.content.Context
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject

/** Remembers only keys that YiDream takes over. A retry must retain the original value. */
internal object ChromeRestrictionBaseline {
    private fun storage(context: Context) =
        context.getSharedPreferences("managed_chrome_original_restrictions", Context.MODE_PRIVATE)

    fun trackedKeys(context: Context): Set<String> = storage(context).all.keys.toSet()

    @Synchronized
    fun capture(context: Context, current: Bundle, keys: Set<String>) {
        val prefs = storage(context)
        val newKeys = keys.filterNot(prefs::contains)
        if (newKeys.isEmpty()) return
        val edit = prefs.edit()
        for (key in newKeys) edit.putString(key, encode(current, key))
        check(edit.commit()) { "Chrome restriction backup could not be saved" }
    }

    @Synchronized
    fun restoreInto(context: Context, target: Bundle, keys: Set<String>) {
        val prefs = storage(context)
        for (key in keys) {
            val saved = prefs.getString(key, null) ?: continue
            when (val value = JSONArray(saved).get(0)) {
                JSONObject.NULL -> target.remove(key)
                is String -> target.putString(key, value)
                is Boolean -> target.putBoolean(key, value)
                is Int -> target.putInt(key, value)
                is JSONArray -> target.putStringArray(key, Array(value.length()) { value.getString(it) })
                else -> error("Invalid Chrome restriction backup")
            }
        }
    }

    fun matchesOriginal(context: Context, current: Bundle, keys: Set<String>): Boolean {
        val prefs = storage(context)
        return keys.all { key ->
            val saved = prefs.getString(key, null)
            saved == null || saved == encode(current, key)
        }
    }

    /** Call only after Android has acknowledged all restored values. */
    @Synchronized
    fun forget(context: Context, keys: Set<String>) {
        val prefs = storage(context)
        if (keys.none(prefs::contains)) return
        val edit = prefs.edit()
        keys.forEach { edit.remove(it) }
        check(edit.commit()) { "Chrome restriction backup could not be released" }
    }

    @Suppress("DEPRECATION")
    private fun encode(bundle: Bundle, key: String): String {
        val value = when (val original = bundle.get(key)) {
            null -> {
                require(!bundle.containsKey(key)) { "Unexpected null Chrome restriction" }
                JSONObject.NULL
            }
            is String, is Int, is Boolean -> original
            is Array<*> -> JSONArray().apply {
                require(original.all { it is String }) { "Unsupported Chrome restriction array" }
                original.forEach { put(it) }
            }
            else -> error("Unsupported Chrome restriction type")
        }
        return JSONArray().put(value).toString()
    }
}
