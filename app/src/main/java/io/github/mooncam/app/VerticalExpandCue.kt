package io.github.mooncam.app

import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs

internal enum class VerticalCueAction { TAP, EXPAND, COLLAPSE, NONE }

internal fun classifyVerticalCue(dx: Float, dy: Float, slop: Float): VerticalCueAction = when {
    abs(dx) <= slop && abs(dy) <= slop -> VerticalCueAction.TAP
    abs(dy) <= slop || abs(dy) < abs(dx) * 1.3f -> VerticalCueAction.NONE
    dy < 0f -> VerticalCueAction.EXPAND
    else -> VerticalCueAction.COLLAPSE
}

/** A preview is reversible when the release did not commit an upward motion. */
internal fun shouldCommitDirectorDrawer(dx: Float, dy: Float, slop: Float): Boolean =
    classifyVerticalCue(dx, dy, slop * 2.5f) == VerticalCueAction.EXPAND

/** Scope this to the handle only so list scrolling keeps its own vertical gestures. */
internal fun View.installVerticalExpandCue(
    onExpand: () -> Unit,
    onCollapse: () -> Unit,
    onUpwardDrag: ((Float) -> Unit)? = null,
    canStartUpwardDrag: () -> Boolean = { true },
    onUpwardDragEnd: ((Boolean) -> Unit)? = null
) {
    val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    var x = 0f
    var y = 0f
    var cancelled = false
    var dragging = false
    setOnTouchListener { v, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x = e.rawX
                y = e.rawY
                cancelled = false
                dragging = false
                v.isPressed = true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!cancelled && e.pointerCount == 1 && onUpwardDrag != null) {
                    val dy = e.rawY - y
                    val action = classifyVerticalCue(e.rawX - x, dy, slop)
                    if (dragging || action == VerticalCueAction.EXPAND && canStartUpwardDrag()) {
                        dragging = true
                        v.isPressed = false
                        onUpwardDrag((-dy - slop).coerceAtLeast(0f))
                    }
                }
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> {
                if (dragging) onUpwardDragEnd?.invoke(false)
                dragging = false
                cancelled = true
                v.isPressed = false
            }
            MotionEvent.ACTION_UP -> {
                v.isPressed = false
                val dx = e.rawX - x
                val dy = e.rawY - y
                if (dragging) {
                    val expand = !cancelled && shouldCommitDirectorDrawer(dx, dy, slop)
                    onUpwardDragEnd?.invoke(expand)
                    dragging = false
                    if (expand) onExpand()
                } else if (!cancelled) when (classifyVerticalCue(dx, dy, slop)) {
                    VerticalCueAction.TAP -> v.performClick()
                    VerticalCueAction.EXPAND -> onExpand()
                    VerticalCueAction.COLLAPSE -> onCollapse()
                    VerticalCueAction.NONE -> Unit
                }
            }
        }
        true
    }
}
