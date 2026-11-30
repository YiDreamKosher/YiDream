package com.yidream.mdm

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.view.View
import com.google.android.material.button.MaterialButton

/** Shared native Material 3 controls; business actions stay in their existing controllers. */
internal object MaterialUi {
    enum class ButtonKind { PRIMARY, TONAL, TEXT, DANGER }

    fun button(context: Context, kind: ButtonKind = ButtonKind.TONAL): MaterialButton =
        MaterialButton(context).also { styleButton(it, kind) }

    fun styleButton(button: MaterialButton, kind: ButtonKind = ButtonKind.TONAL) {
        val context = button.context
        fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
        val fill = context.getColor(when (kind) {
            ButtonKind.PRIMARY -> R.color.accent_blue
            ButtonKind.TONAL -> R.color.secondary_container
            ButtonKind.TEXT -> android.R.color.transparent
            ButtonKind.DANGER -> R.color.error_container
        })
        val ink = context.getColor(when (kind) {
            ButtonKind.PRIMARY -> R.color.on_primary
            ButtonKind.TONAL -> R.color.on_secondary_container
            ButtonKind.TEXT -> R.color.accent_blue
            ButtonKind.DANGER -> R.color.on_error_container
        })
        val states = arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf())
        button.apply {
            isAllCaps = false
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            minHeight = dp(48)
            minimumHeight = dp(48)
            minWidth = 0
            minimumWidth = 0
            insetTop = 0
            insetBottom = 0
            cornerRadius = dp(24)
            strokeWidth = 0
            backgroundTintList = ColorStateList(states, intArrayOf(context.getColor(R.color.disabled_container), fill))
            setTextColor(ColorStateList(states, intArrayOf(context.getColor(R.color.disabled_content), ink)))
            iconTint = textColors
            iconPadding = dp(8)
            rippleColor = ColorStateList.valueOf(context.getColor(R.color.material_ripple))
            setPadding(dp(20), dp(10), dp(20), dp(10))
            stateListAnimator = null
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        }
    }
}
