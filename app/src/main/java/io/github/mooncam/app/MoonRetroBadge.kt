package io.github.mooncam.app

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable

/** Tiny original Moon markings, not manufacturer trademarks. */
internal class MoonRetroBadge(
    private val body: RetroCameraBody,
    private val side: Int,
    private val color: Int
) : Drawable() {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()
    override fun getIntrinsicWidth() = side
    override fun getIntrinsicHeight() = side

    override fun draw(c: Canvas) {
        if (bounds.isEmpty) return
        c.save()
        c.translate(bounds.left.toFloat(), bounds.top.toFloat())
        c.scale(bounds.width() / 16f, bounds.height() / 16f)
        ink.color = color
        ink.strokeWidth = 1.15f
        ink.strokeCap = Paint.Cap.ROUND
        ink.style = Paint.Style.STROKE
        when (body) {
            RetroCameraBody.CCD -> {
                rect.set(3f,3f,13f,13f); c.drawRoundRect(rect,2f,2f,ink)
                c.drawCircle(8f,8f,2.5f,ink)
            }
            RetroCameraBody.FILM_35 -> {
                c.drawCircle(8f,8f,5.5f,ink)
                c.drawCircle(8f,8f,2.5f,ink)
            }
            RetroCameraBody.MOVIE_8 -> {
                c.drawCircle(8f,5f,2.7f,ink); c.drawCircle(8f,11f,2.7f,ink)
            }
            RetroCameraBody.INSTANT -> {
                rect.set(3f,2.5f,13f,13.5f); c.drawRoundRect(rect,1.2f,1.2f,ink)
                c.drawLine(3f,10f,13f,10f,ink)
            }
            RetroCameraBody.DISPOSABLE -> {
                path.rewind(); path.moveTo(9f,2f); path.lineTo(4.5f,8f)
                path.lineTo(8f,8f); path.lineTo(7f,14f); path.lineTo(12f,7f)
                path.lineTo(8.5f,7f); path.close(); c.drawPath(path,ink)
            }
            RetroCameraBody.DAYLIGHT -> {
                c.drawCircle(8f,8f,2.6f,ink)
                c.drawLine(8f,1.7f,8f,3.8f,ink); c.drawLine(8f,12.2f,8f,14.3f,ink)
                c.drawLine(1.7f,8f,3.8f,8f,ink); c.drawLine(12.2f,8f,14.3f,8f,ink)
            }
            RetroCameraBody.NIGHTWALK -> {
                rect.set(2.5f,2.5f,13.5f,13.5f); c.drawArc(rect,52f,260f,false,ink)
                c.drawLine(12f,2.4f,12f,5.5f,ink); c.drawLine(10.5f,4f,13.5f,4f,ink)
            }
            RetroCameraBody.SILVER -> {
                c.drawCircle(8f,8f,5.4f,ink)
                c.drawLine(4.2f,11.8f,11.8f,4.2f,ink)
            }
        }
        c.restore()
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) = Unit
    @Deprecated("Deprecated in Drawable")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
