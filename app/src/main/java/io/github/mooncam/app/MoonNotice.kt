package io.github.mooncam.app

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.LinearLayout
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.roundToInt

/** App-owned, non-modal feedback. Errors that need a decision still use a real dialog. */
internal fun Activity.showMoonNotice(
    message: CharSequence,
    duration: Int = android.widget.Toast.LENGTH_SHORT,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
        runOnUiThread { showMoonNotice(message, duration, actionLabel, onAction) }
        return
    }
    if (isDestroyed || isFinishing || message.isBlank()) return
    val root = findViewById<FrameLayout>(android.R.id.content) ?: return
    if (!root.isAttachedToWindow) return
    val tag = "moon.app.status"
    root.findViewWithTag<View>(tag)?.let(root::removeView)
    val inSettings = findViewById<View>(R.id.settingsOverlay)?.visibility == View.VISIBLE
    val retro = if (inSettings) null else retroPaletteOrNull()
    val d = resources.displayMetrics.density
    fun px(n: Int) = (n * d).roundToInt()
    val banner = TextView(this).apply {
        text = MoonI18n.tr(this@showMoonNotice, message.toString())
        textSize = 13f
        gravity = Gravity.CENTER_VERTICAL
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(retro?.ink ?: getColor(R.color.chrome_fg))
        background = GradientDrawable().apply {
            cornerRadius = px(15).toFloat()
            setColor(retro?.panel ?: getColor(R.color.chrome_bg))
            setStroke(px(1), retro?.outline ?: getColor(R.color.chrome_line))
        }
        elevation = px(64).toFloat()
        maxWidth = px(340)
        setPadding(px(17), px(11), px(17), px(11))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    val actionable = !actionLabel.isNullOrBlank() && onAction != null
    val notice: View = if (!actionable) banner else LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = banner.background
        banner.background = null
        elevation = banner.elevation
        banner.elevation = 0f
        addView(banner, LinearLayout.LayoutParams(0, -2, 1f))
        val actionContainer = this
        addView(TextView(context).apply {
            text = actionLabel
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(retro?.ink ?: getColor(R.color.chrome_fg))
            gravity = Gravity.CENTER
            minWidth = px(56)
            minHeight = px(48)
            isFocusable = true
            setOnClickListener {
                if (actionContainer.parent === root) root.removeView(actionContainer)
                onAction?.invoke()
            }
        }, LinearLayout.LayoutParams(-2, -2))
    }
    notice.tag = tag
    val insets = ViewCompat.getRootWindowInsets(root)?.getInsets(
        WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
    )
    root.addView(notice, FrameLayout.LayoutParams(if (actionable) minOf(px(340), resources.displayMetrics.widthPixels - px(32)).coerceAtLeast(px(160)) else -2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
        topMargin = (insets?.top ?: 0) + px(54)
        marginStart = px(16)
        marginEnd = px(16)
    })
    val timeout = if (actionable && android.os.Build.VERSION.SDK_INT >= 29) getSystemService(AccessibilityManager::class.java)
        ?.getRecommendedTimeoutMillis(8000, AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS)
        ?.toLong() ?: 8_000L
    else if (actionable) 8_000L
    else if (duration == android.widget.Toast.LENGTH_LONG) 3600L else 2300L
    notice.postDelayed({
        if (notice.parent === root) root.removeView(notice)
    }, timeout)
}
