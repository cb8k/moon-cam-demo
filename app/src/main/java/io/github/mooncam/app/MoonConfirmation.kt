package io.github.mooncam.app

import android.content.Context
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import kotlin.math.roundToInt

internal fun Context.retroPaletteOrNull(): MoonRetroPalette? =
    if (RetroCameraBody.available && getSharedPreferences(MoonUpgradeCompat.CAMERA_PREFS, Context.MODE_PRIVATE)
            .getBoolean("retro_chrome", false)) MoonRetroMaterial.palette(this) else null

/** Style only the app-owned confirmation. Preserve the platform dialog's button semantics and focus. */
internal fun AlertDialog.Builder.showMoonConfirmation(context: Context, destructive: Boolean = false, forceModern: Boolean = false): AlertDialog {
    val dialog = show()
    val retro = if (forceModern) null else context.retroPaletteOrNull()
    val ink = retro?.ink ?: context.getColor(R.color.chrome_fg)
    val muted = retro?.muted ?: context.getColor(R.color.muted_white)
    val surface = retro?.panel ?: context.getColor(R.color.chrome_bg)
    val dip = context.resources.displayMetrics.density
    fun dp(value: Int) = (value * dip).roundToInt()
    dialog.window?.setBackgroundDrawable(GradientDrawable().apply {
        cornerRadius = dp(20).toFloat()
        setColor(surface)
        setStroke(dp(1), retro?.outline ?: context.getColor(R.color.chrome_line))
    })
    dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)?.apply {
        textSize = 20f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(ink)
    }
    dialog.findViewById<TextView>(android.R.id.message)?.apply {
        textSize = 15f
        setTextColor(muted)
        setLineSpacing(dp(3).toFloat(), 1f)
    }
    for (which in listOf(DialogInterface.BUTTON_NEGATIVE, DialogInterface.BUTTON_NEUTRAL)) {
        dialog.getButton(which)?.apply { setTextColor(ink); isAllCaps = false }
    }
    dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.apply {
        isAllCaps = false
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        // Warm red only for irreversible actions; the label must still say exactly what occurs.
        val fill = if (destructive) 0xff8b392e.toInt() else ink
        setTextColor(if (destructive) 0xffffeee9.toInt() else surface)
        val ripple = if (destructive || MoonAppearance.isDay(context)) 0x33ffffff else 0x33000000
        background = RippleDrawable(ColorStateList.valueOf(ripple), GradientDrawable().apply {
            cornerRadius = dp(10).toFloat(); setColor(fill)
        }, null)
        minimumHeight = dp(48)
        setPadding(dp(12), paddingTop, dp(12), paddingBottom)
    }
    return dialog
}
