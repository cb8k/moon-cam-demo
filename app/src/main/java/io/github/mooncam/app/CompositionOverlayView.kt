package io.github.mooncam.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

enum class CompositionGrid(val label: String) {
    OFF("关闭"),
    THIRDS("九宫格"),
    SQUARE("方格"),
    GOLDEN("黄金分割"),
    DIAGONALS("对角线"),
    CENTER("中心十字");

    companion object {
        fun fromSaved(value: String?, legacyEnabled: Boolean): CompositionGrid =
            values().firstOrNull { it.name == value }
                ?: if (legacyEnabled) THIRDS else OFF
    }
}

class CompositionOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {
    var grid: CompositionGrid = CompositionGrid.OFF
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var enabledOverlay: Boolean
        get() = grid != CompositionGrid.OFF
        set(value) {
            if (!value) grid = CompositionGrid.OFF
            else if (grid == CompositionGrid.OFF) grid = CompositionGrid.THIRDS
        }

    var previewAspect: Float? = null
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var previewBounds: RectF? = null
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(105, 255, 255, 255)
        strokeWidth = resources.displayMetrics.density * 0.7f
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (grid == CompositionGrid.OFF || width == 0 || height == 0) return

        val aspect = previewAspect?.takeIf { it.isFinite() && it > 0 }
        val explicit = previewBounds
        val innerWidth = explicit?.width() ?: if (aspect != null) minOf(width.toFloat(), height * aspect) else width.toFloat()
        val innerHeight = explicit?.height() ?: if (aspect != null) minOf(height.toFloat(), width / aspect) else height.toFloat()
        if (minOf(innerWidth, innerHeight) < 1f) return
        val left = explicit?.left ?: (width - innerWidth) / 2f
        val top = explicit?.top ?: (height - innerHeight) / 2f
        val right = left + innerWidth
        val bottom = top + innerHeight
        val restorePoint = canvas.save()
        canvas.clipRect(left, top, right, bottom)
        when (grid) {
            CompositionGrid.OFF -> Unit
            CompositionGrid.THIRDS, CompositionGrid.GOLDEN, CompositionGrid.CENTER -> {
                val first = when (grid) {
                    CompositionGrid.GOLDEN -> 0.381966f
                    CompositionGrid.CENTER -> 0.5f
                    else -> 1f / 3f
                }
                drawCross(canvas, left, top, right, bottom, first)
                if (first != 0.5f) drawCross(canvas, left, top, right, bottom, 1f - first)
            }
            CompositionGrid.SQUARE -> {
                val step = maxOf(minOf(innerWidth, innerHeight) / 4f, maxOf(innerWidth, innerHeight) / 24f)
                val centerX = (left + right) / 2f
                val centerY = (top + bottom) / 2f
                var x = centerX - ((innerWidth / 2f / step).toInt() - 1) * step
                var y = centerY - ((innerHeight / 2f / step).toInt() - 1) * step
                while (x < right - 0.5f) {
                    canvas.drawLine(x, top, x, bottom, gridPaint)
                    x += step
                }
                while (y < bottom - 0.5f) {
                    canvas.drawLine(left, y, right, y, gridPaint)
                    y += step
                }
            }
            CompositionGrid.DIAGONALS -> {
                canvas.drawLine(left, top, right, bottom, gridPaint)
                canvas.drawLine(right, top, left, bottom, gridPaint)
            }
        }
        canvas.restoreToCount(restorePoint)
    }

    private fun drawCross(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, fraction: Float) {
        val x = left + (right - left) * fraction
        val y = top + (bottom - top) * fraction
        canvas.drawLine(x, top, x, bottom, gridPaint)
        canvas.drawLine(left, y, right, y, gridPaint)
    }
}
