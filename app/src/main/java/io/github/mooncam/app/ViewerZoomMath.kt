package io.github.mooncam.app

import kotlin.math.min

internal const val VIEWER_REST_ZOOM = 1.05f
internal const val VIEWER_MAX_ZOOM = 5f
internal data class ViewerZoom(val scale: Float = 1f, val x: Float = 0f, val y: Float = 0f)

internal fun ViewerZoom.zoomAround(
    factor: Float, oldFocusX: Float, oldFocusY: Float, newFocusX: Float, newFocusY: Float,
    centerX: Float, centerY: Float
): ViewerZoom {
    if (!factor.isFinite() || factor <= 0f || scale <= 0f ||
        !oldFocusX.isFinite() || !oldFocusY.isFinite() || !newFocusX.isFinite() || !newFocusY.isFinite()) return this
    val next = (scale * factor).coerceIn(1f, VIEWER_MAX_ZOOM)
    if (next == 1f) return ViewerZoom()
    val ratio = next / scale
    return ViewerZoom(
        next,
        newFocusX - centerX - ratio * (oldFocusX - centerX - x),
        newFocusY - centerY - ratio * (oldFocusY - centerY - y)
    )
}

internal fun ViewerZoom.clamp(viewW: Float, viewH: Float, photoW: Float, photoH: Float): ViewerZoom {
    if (scale <= 1f || viewW <= 0f || viewH <= 0f || photoW <= 0f || photoH <= 0f) return copy(x = 0f, y = 0f)
    val fit = min(viewW / photoW, viewH / photoH)
    val limitX = ((photoW * fit * scale - viewW) / 2f).coerceAtLeast(0f)
    val limitY = ((photoH * fit * scale - viewH) / 2f).coerceAtLeast(0f)
    return copy(x = x.coerceIn(-limitX, limitX), y = y.coerceIn(-limitY, limitY))
}
