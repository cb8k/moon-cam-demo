package io.github.mooncam.app

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import kotlin.math.max

/** Just the album content, never the scrollable category rail or photo detail gestures. */
class MoonAlbumSwipeSurface @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {
    internal var enabledForTabSwipe: () -> Boolean = { false }
    internal var onTabSwipe: (Int) -> Unit = {}
    private val systemSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val density get() = resources.displayMetrics.density
    private var downX = 0f
    private var downY = 0f
    private var cancelled = true
    private var ownsGesture = false
    private var axis = AlbumSwipeMotion.Axis.UNDECIDED

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelled = !enabledForTabSwipe() ||
                    context.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
                downX = event.x; downY = event.y
                // Do not intercept Android's back gesture near either screen edge.
                if (downX < 24f * density || downX > width - 24f * density) cancelled = true
                axis = AlbumSwipeMotion.Axis.UNDECIDED
                ownsGesture = false
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> cancelled = true
            MotionEvent.ACTION_MOVE -> {
                if (cancelled || event.pointerCount != 1 || axis == AlbumSwipeMotion.Axis.VERTICAL) return false
                axis = AlbumSwipeMotion.lock(event.x - downX, event.y - downY, max(systemSlop.toFloat(), 14f * density))
                if (axis == AlbumSwipeMotion.Axis.HORIZONTAL) {
                    ownsGesture = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            // An empty grid/status label might not accept touch. Keep the swipe usable there.
            return !cancelled || super.onTouchEvent(event)
        }
        if (!ownsGesture && !cancelled && event.actionMasked == MotionEvent.ACTION_MOVE &&
            axis != AlbumSwipeMotion.Axis.VERTICAL && event.pointerCount == 1) {
            axis = AlbumSwipeMotion.lock(event.x - downX, event.y - downY, max(systemSlop.toFloat(), 14f * density))
            ownsGesture = axis == AlbumSwipeMotion.Axis.HORIZONTAL
        }
        if (!ownsGesture) {
            if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) cancelled = true
            return !cancelled || super.onTouchEvent(event)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> cancelled = true
            MotionEvent.ACTION_UP -> {
                if (!cancelled && event.pointerCount == 1 && enabledForTabSwipe()) {
                    val direction = AlbumSwipeMotion.direction(event.x - downX, event.y - downY, 54f * density)
                    if (direction != 0) onTabSwipe(direction)
                }
                ownsGesture = false
            }
        }
        return true
    }
}
