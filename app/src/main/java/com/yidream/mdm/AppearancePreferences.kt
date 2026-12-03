package com.yidream.mdm

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

/** Only presentation preferences are stored here; account and device policy remain separate. */
internal object AppearancePreferences {
    private const val PREFERENCES = "yidream_appearance"
    private const val THEME = "theme_mode"

    fun selected(context: Context): Int = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        .getInt(THEME, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM)
        .takeIf { it in setOf(AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.MODE_NIGHT_YES,
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM) } ?: AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM

    fun applySaved(context: Context) {
        if (!context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).contains(THEME)) return
        val mode = selected(context)
        if (AppCompatDelegate.getDefaultNightMode() != mode) AppCompatDelegate.setDefaultNightMode(mode)
    }

    fun select(context: Context, mode: Int) {
        require(mode in setOf(AppCompatDelegate.MODE_NIGHT_NO, AppCompatDelegate.MODE_NIGHT_YES,
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM))
        context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).edit().putInt(THEME, mode).apply()
        AppCompatDelegate.setDefaultNightMode(mode)
    }
}
