package io.github.mooncam.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.appcompat.widget.AppCompatImageView

/** Show one native control outline over an unpainted Android capture. */
internal class MoonGuideImage(
    context: Context, private val target: RectF
) : AppCompatImageView(context) {
    private val density = resources.displayMetrics.density
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xffd9ae70.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2.75f * density
    }
    private val box = RectF()

    init {
        adjustViewBounds = true
        scaleType = ScaleType.FIT_CENTER
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val image = drawable ?: return
        if (image.intrinsicWidth <= 0 || image.intrinsicHeight <= 0 || width <= 0 || height <= 0) return
        val fit = minOf(width.toFloat() / image.intrinsicWidth, height.toFloat() / image.intrinsicHeight)
        val w = fit * image.intrinsicWidth
        val h = fit * image.intrinsicHeight
        val x = (width - w) / 2f
        val y = (height - h) / 2f
        val inset = ink.strokeWidth / 2f
        if (w <= 2 * inset || h <= 2 * inset) return
        box.set(
            (x + target.left * w).coerceAtLeast(x + inset),
            (y + target.top * h).coerceAtLeast(y + inset),
            (x + target.right * w).coerceAtMost(x + w - inset),
            (y + target.bottom * h).coerceAtMost(y + h - inset)
        )
        if (box.width() > 0 && box.height() > 0) {
            canvas.drawRoundRect(box, 9f * density, 9f * density, ink)
        }
    }
}
