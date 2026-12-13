package com.yidream.mdm

import android.content.res.ColorStateList
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/** The Home page summarizes this device; app launchers and requests stay in their own tabs. */
internal class HomeOverviewController(
    private val activity: AppCompatActivity,
    private val canComplete: () -> Boolean = { false },
    private val complete: () -> Unit = {}
) {
    private val owner = DeviceOwnerManager(activity)

    init {
        activity.findViewById<com.google.android.material.button.MaterialButton>(R.id.homeProtectionComplete)?.let { action ->
            MaterialUi.styleButton(action, MaterialUi.ButtonKind.PRIMARY)
            action.setOnClickListener { if (canComplete()) complete() }
        }
    }

    fun refresh(policy: DevicePolicy?) {
        val title = activity.findViewById<TextView>(R.id.homeProtectionTitle) ?: return
        val configured = owner.isDeviceOwner()
        val protected = configured && owner.hasUpdateCompatibleLockdown()
        val titleResource: Int
        val bodyResource: Int
        when {
            policy == null -> {
                titleResource = R.string.home_material_waiting_title
                bodyResource = R.string.home_material_waiting_body
            }
            !configured -> {
                titleResource = R.string.home_material_not_configured_title
                bodyResource = R.string.home_material_not_configured_body
            }
            !protected -> {
                titleResource = R.string.home_material_attention_title
                bodyResource = R.string.home_material_attention_body
            }
            else -> {
                titleResource = R.string.home_material_protected_title
                bodyResource = R.string.home_material_protected_body
            }
        }
        title.setText(titleResource)
        val explanation = if (configured && !protected && policy != null) {
            PolicyProtectionCheck.inspect(activity).firstOrNull()?.let(PolicyProtectionCheck::explanation)
        } else null
        activity.findViewById<TextView>(R.id.homeStatus).setText(explanation ?: bodyResource)
        activity.findViewById<View>(R.id.homeProtectionComplete)?.visibility =
            if (configured && !protected && canComplete()) View.VISIBLE else View.GONE

        val waiting = policy == null
        val positive = !waiting && protected
        val iconColor = activity.getColor(when {
            waiting -> R.color.on_secondary_container
            positive -> R.color.status_success_text
            else -> R.color.status_warning_text
        })
        val fillColor = activity.getColor(when {
            waiting -> R.color.secondary_container
            positive -> R.color.status_success_bg
            else -> R.color.status_warning_bg
        })
        activity.findViewById<View>(R.id.homeProtectionEmblem).backgroundTintList = ColorStateList.valueOf(fillColor)
        activity.findViewById<ImageView>(R.id.homeProtectionIcon).apply {
            setImageResource(if (positive) R.drawable.ic_shield else R.drawable.ic_home_material_waiting)
            imageTintList = ColorStateList.valueOf(iconColor)
        }

        val profile = when (policy?.deviceProfile) {
            "mp3" -> R.string.home_material_profile_mp3
            "qin" -> R.string.home_material_profile_qin
            "open" -> R.string.home_material_profile_open
            else -> null
        }
        activity.findViewById<View>(R.id.homeProfileCard).visibility = if (profile == null) View.GONE else View.VISIBLE
        activity.findViewById<TextView>(R.id.homeProfileName).apply {
            if (profile == null) text = "" else setText(profile)
        }
    }
}
