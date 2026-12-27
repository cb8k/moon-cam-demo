package io.github.mooncam.app

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs

/**
 * 玻璃滑动开关：半透明磨砂胶囊轨道 + 白色玻璃滑块，取景画面透过来，
 * 与取景页其他半透明控件同一视觉语言。支持点按与拖动，无文字。
 * 开/关靠滑块位置与轨道明暗区分，不用彩色。
 */
class MoonGlassSwitch @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    /** 用户拨动后的回调（程序同步 setChecked 不触发）。 */
    var onToggle: ((Boolean) -> Unit)? = null

    var isChecked: Boolean = false
        private set

    // 滑块位置 0=关 1=开，动画与拖动都改它。
    private var fraction = 0f
    private var animator: ValueAnimator? = null
    private var downX = 0f
    private var downFraction = 0f
    private var dragging = false

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.75f)
        color = 0x33FFFFFF
    }
    private val specularPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCCFFFFFF.toInt()
    }

    init {
        isClickable = true
        isFocusable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    /** 程序同步状态：animate=false 直接到位，不触发 onToggle。 */
    fun setChecked(checked: Boolean, animate: Boolean = true) {
        isChecked = checked
        val target = if (checked) 1f else 0f
        if (animate) animateTo(target) else {
            animator?.cancel()
            fraction = target
            invalidate()
        }
        sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    }

    private fun animateTo(target: Float) {
        animator?.cancel()
        if (fraction == target) { invalidate(); return }
        animator = ValueAnimator.ofFloat(fraction, target).apply {
            duration = 220
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener {
                fraction = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // 触摸热区 64x48dp 不缩水，视觉胶囊居中 40x23dp（Otto：按钮不用那么大）。
        setMeasuredDimension(
            resolveSize(dp(64f).toInt(), widthMeasureSpec),
            resolveSize(dp(48f).toInt(), heightMeasureSpec)
        )
    }

    private fun trackRect(): RectF {
        val w = dp(40f); val h = dp(23f)
        val left = (width - w) / 2f; val top = (height - h) / 2f
        return RectF(left, top, left + w, top + h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val track = trackRect()
        val radius = track.height() / 2f
        val f = fraction.coerceIn(0f, 1f)

        // 轨道：半透明玻璃，开时更亮更实，关时更透更暗。
        val topAlpha = (0x2E + (0x59 - 0x2E) * f).toInt()
        val bottomAlpha = (0x1A + (0x40 - 0x1A) * f).toInt()
        trackPaint.shader = LinearGradient(
            0f, track.top, 0f, track.bottom,
            Color.argb(topAlpha, 255, 255, 255),
            Color.argb(bottomAlpha, 255, 255, 255),
            Shader.TileMode.CLAMP
        )
        // 柔和外阴影，让胶囊从画面上轻轻浮起。
        trackPaint.setShadowLayer(dp(4f), 0f, dp(1.5f), 0x40000000)
        canvas.drawRoundRect(track, radius, radius, trackPaint)
        trackPaint.clearShadowLayer()
        trackPaint.shader = null

        // 细描边 + 顶部内高光（玻璃边缘反光）。
        strokePaint.color = Color.argb((0x59 + (0x8C - 0x59) * f).toInt(), 255, 255, 255)
        val inset = strokePaint.strokeWidth / 2f
        canvas.drawRoundRect(
            RectF(track.left + inset, track.top + inset, track.right - inset, track.bottom - inset),
            radius, radius, strokePaint
        )
        highlightPaint.shader = LinearGradient(
            0f, track.top, 0f, track.top + track.height() * 0.55f,
            0x38FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP
        )
        canvas.save()
        canvas.clipRect(track.left, track.top, track.right, track.top + track.height() * 0.55f)
        canvas.drawRoundRect(track, radius, radius, highlightPaint)
        canvas.restore()
        highlightPaint.shader = null

        // 滑块：白色玻璃圆，渐变 + 柔影 + 左上高光点。
        val thumbR = dp(9f)
        val travel = track.width() - dp(5f) - thumbR * 2f
        val cx = track.left + dp(2.5f) + thumbR + travel * f
        val cy = track.centerY()
        thumbPaint.shader = LinearGradient(
            cx - thumbR, cy - thumbR, cx + thumbR, cy + thumbR,
            0xFFFFFFFF.toInt(), 0xFFD9DDE2.toInt(), Shader.TileMode.CLAMP
        )
        thumbPaint.setShadowLayer(dp(3.5f), 0f, dp(1.5f), 0x59000000)
        canvas.drawCircle(cx, cy, thumbR, thumbPaint)
        thumbPaint.clearShadowLayer()
        thumbPaint.shader = null
        canvas.drawCircle(cx, cy, thumbR - dp(0.4f), thumbStrokePaint)
        canvas.drawCircle(cx - thumbR * 0.36f, cy - thumbR * 0.42f, thumbR * 0.30f, specularPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        val track = trackRect()
        val travel = (track.width() - dp(5f) - dp(18f)).coerceAtLeast(1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                animator?.cancel()
                downX = event.x
                downFraction = fraction
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downX
                if (abs(dx) > dp(4f)) dragging = true
                if (dragging) {
                    fraction = (downFraction + dx / travel).coerceIn(0f, 1f)
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                val target = if (dragging) fraction >= 0.5f else !isChecked
                performClick()
                if (target != isChecked) {
                    isChecked = target
                    animateTo(if (target) 1f else 0f)
                    onToggle?.invoke(target)
                } else {
                    animateTo(if (isChecked) 1f else 0f)
                }
                dragging = false
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                animateTo(if (isChecked) 1f else 0f)
                dragging = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Switch"
        info.isCheckable = true
        info.isChecked = isChecked
    }

    override fun onDetachedFromWindow() {
        animator?.cancel()
        super.onDetachedFromWindow()
    }
}
