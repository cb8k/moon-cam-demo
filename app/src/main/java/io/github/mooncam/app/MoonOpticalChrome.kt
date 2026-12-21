package io.github.mooncam.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.ImageView
import kotlin.math.roundToInt

/** Decorative material only. No live blur and no effect on photos or the camera preview. */
internal class MoonOpticalChrome(private val context: Context) {
    val day = MoonAppearance.isDay(context)
    val ink = if (day) 0xff171717.toInt() else 0xffe6e6e6.toInt()
    val quiet = if (day) 0xff4a4a4a.toInt() else 0xffb5b5b5.toInt()
    val base = if (day) 0xffe6e6e6.toInt() else 0xff0d0d0d.toInt()
    val edge = if (day) 0x33111111 else 0x40ffffff
    val surface = if (day) 0x9af5f5f5.toInt() else 0xb51c1c1c.toInt()
    val track = if (day) 0x55f5f5f5 else 0x44222222
    val selection = if (day) 0xff333333.toInt() else 0xff2e2e2e.toInt()
    val selectedInk = 0xfffafafa.toInt()
    val type: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    val heading: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    fun dp(v: Int) = (context.resources.displayMetrics.density * v).roundToInt()
    fun surface(fill: Int = surface, radius: Int = 18, stroke: Int? = edge) =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radius).toFloat()
            if (stroke != null) setStroke(dp(1).coerceAtLeast(1), stroke)
        }
    fun art(): ImageView = ImageView(context).apply {
        setImageResource(if (day) R.drawable.moon_optical_day else R.drawable.moon_optical_night)
        scaleType = ImageView.ScaleType.CENTER_CROP
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    fun reveal(art: View, quietPage: Boolean, animate: Boolean) {
        art.animate().cancel()
        val target = if (quietPage) (if (day) .72f else .78f) else 1f
        if (!animate || !ValueAnimator.areAnimatorsEnabled() || !art.isShown) {
            art.alpha = target
            art.translationX = 0f
        } else {
            art.translationX = dp(4).toFloat()
            art.animate().alpha(target).translationX(0f).setDuration(190L).start()
        }
    }
}
