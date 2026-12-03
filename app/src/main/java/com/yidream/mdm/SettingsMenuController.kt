package com.yidream.mdm

import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton

/** One settings destination at a time; all navigation stays behind MainActivity's account gate. */
internal class SettingsMenuController(private val activity: AppCompatActivity, private val onUpdatesOpened: () -> Unit) {
    private data class Destination(val row: Int, val page: Int, val title: Int)
    private val destinations = linkedMapOf(
        "account" to Destination(R.id.settingsOpenAccount, R.id.settingsPageAccount, R.string.account_settings_title),
        "appearance" to Destination(R.id.settingsOpenAppearance, R.id.settingsPageAppearance, R.string.preview_appearance_title),
        "language" to Destination(R.id.settingsOpenLanguage, R.id.settingsPageLanguage, R.string.preview_choose_language),
        "support" to Destination(R.id.settingsOpenSupport, R.id.settingsPageSupport, R.string.settings_tools_title),
        "updates" to Destination(R.id.rowUpdates, R.id.settingsPageUpdates, R.string.settings_menu_updates),
        "filter" to Destination(R.id.settingsOpenFilter, R.id.settingsPageFilter, R.string.settings_filter_section),
        "contact" to Destination(R.id.settingsOpenContact, R.id.settingsPageContact, R.string.preview_support_contact),
        "about" to Destination(R.id.settingsOpenAbout, R.id.settingsPageAbout, R.string.preview_about)
    )
    var selected: String? = null
        private set

    fun bind(restored: String? = null) {
        destinations.forEach { (key, destination) -> activity.findViewById<View>(destination.row).setOnClickListener { open(key) } }
        activity.findViewById<MaterialButton>(R.id.settingsBack).apply {
            MaterialUi.styleButton(this, MaterialUi.ButtonKind.TEXT)
            setOnClickListener { back() }
        }
        open(restored)
    }

    fun open(key: String?) {
        selected = key?.takeIf { it in destinations }
        activity.findViewById<View>(R.id.settingsMenu).visibility = if (selected == null) View.VISIBLE else View.GONE
        activity.findViewById<View>(R.id.settingsSubpage).visibility = if (selected == null) View.GONE else View.VISIBLE
        destinations.forEach { (name, destination) -> activity.findViewById<View>(destination.page).visibility = if (name == selected) View.VISIBLE else View.GONE }
        selected?.let { activity.findViewById<TextView>(R.id.settingsPageTitle).setText(destinations.getValue(it).title) }
        activity.findViewById<View>(R.id.settingsPageTitle).visibility = if (selected == "account") View.GONE else View.VISIBLE
        activity.findViewById<MaterialButton>(R.id.settingsBack).setText(
            if (selected in setOf("updates", "filter", "contact", "about")) R.string.preview_back_support
            else R.string.settings_menu_back)
        activity.findViewById<ScrollView>(R.id.pageSettings).scrollTo(0, 0)
        if (selected == "updates") onUpdatesOpened()
    }

    fun back(): Boolean {
        if (selected == null) return false
        open(if (selected in setOf("updates", "filter", "contact", "about")) "support" else null)
        return true
    }

    fun setUpdateAvailable(available: Boolean) {
        activity.findViewById<View>(R.id.settingsUpdateBadge).visibility = if (available) View.VISIBLE else View.GONE
        activity.findViewById<View>(R.id.settingsToolsUpdateBadge).visibility = if (available) View.VISIBLE else View.GONE
    }
}
