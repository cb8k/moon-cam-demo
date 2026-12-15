package io.github.mooncam.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/** Editorial printer's marks, never a touch target. No artwork can paint into the native page. */
class MoonIntroFrameView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frame = Path()
    private val impressions = Path()
    private val ink = Path()
    private var chapter = 0

    fun showChapter(index: Int) {
        if (chapter == index) return
        chapter = index
        prepare()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        prepare()
    }

    private fun prepare() {
        frame.reset()
        impressions.reset()
        ink.reset()
        val w = width.toFloat()
        val h = height.toFloat()
        val t = edgePixels(width).toFloat()
        if (t == 0f || h <= t * 2) return
        frame.fillType = Path.FillType.EVEN_ODD
        frame.addRect(0f, 0f, w, h, Path.Direction.CW)
        frame.addRect(t, t, w - t, h - t, Path.Direction.CW)
        val r = Random(249 + chapter)
        repeat(460) {
            val x = r.nextFloat() * w
            val y = r.nextFloat() * h
            if (x < t || y < t || x > w - t || y > h - t) {
                impressions.moveTo(x, y)
                impressions.rLineTo(t * (.025f + r.nextFloat() * .1f), t * .012f)
            }
        }
        fun line(x: Float, y: Float, xx: Float, yy: Float) {
            ink.moveTo(x, y)
            ink.lineTo(xx, yy)
        }
        fun dot(x: Float, y: Float, radius: Float) {
            ink.addCircle(x, y, radius, Path.Direction.CW)
        }
        val y1 = t * .52f
        val y2 = h - t * .48f
        when (chapter) {
            0 -> {
                line(t * .26f, h * .24f, t * .26f, y1)
                line(t * .26f, y1, w * .25f, y1)
                line(w - t * .28f, h * .77f, w - t * .28f, y2)
                line(w - t * .28f, y2, w * .72f, y2)
                for (i in 0..5) line(t * .47f, h * .54f + t * i / 4, t * (0.66f - .03f * i), h * .54f + t * (i + 1) / 4)
            }
            1 -> repeat(7) { i ->
                val x = w * .18f + t * .34f * i
                line(x, y1 + t * .13f * (i % 2), x + t * .23f, y1 + t * .13f * (i % 2))
                if (i % 2 == 0) dot(w - x, y2, t * .075f)
            }
            2 -> {
                line(t * .28f, t * .8f, t * .28f, h * .38f)
                line(t * .56f, t * 1.37f, t * .56f, h * .39f)
                repeat(7) { i -> line(w - t * .47f, h * .76f + t * i / 3, w - t * .24f, h * .76f + t * i / 3) }
            }
            3 -> {
                ink.moveTo(w * .57f, y1)
                ink.cubicTo(w * .68f, t * .12f, w * .86f, t * .88f, w - t * .37f, t * .44f)
                repeat(6) { i -> line(t * .21f, y2 + t * .05f * i, t * (1.45f + .17f * i), y2 + t * .03f * i) }
            }
            4 -> repeat(7) { i ->
                val y = h * .22f + t * .65f * i
                line(t * .43f, y, t * .51f, y + t * .65f)
                line(t * .43f, y, t * (if (i % 2 == 0) .17f else .8f), y - t * .37f)
            }
            5 -> {
                val x = w * .58f
                ink.moveTo(x, y2)
                repeat(16) { i -> ink.lineTo(x + t * .21f * i, y2 + t * (.05f + r.nextFloat() * .23f)) }
                line(x - t * .25f, y2 - t * .17f, x + t * 2.8f, y2 - t * .17f)
            }
            6 -> {
                repeat(14) { i ->
                    val y = h * .54f + t * .33f * i
                    ink.addRoundRect(w - t * .60f, y, w - t * .24f, y + t * .14f, t * .04f, t * .04f, Path.Direction.CW)
                }
                repeat(5) { i ->
                    val x = w * .2f + t * .36f * i
                    line(x, y1 + t * .12f, x + t * .18f, y1 - t * .14f)
                }
            }
            else -> {
                val cx = w * .20f
                for (i in 0..9) {
                    val a = -PI / 2 + PI * i / 5
                    val radius = t * (if (i % 2 == 0) .30f else .14f)
                    val x = cx + cos(a).toFloat() * radius
                    val y = y1 + sin(a).toFloat() * radius
                    if (i == 0) ink.moveTo(x, y) else ink.lineTo(x, y)
                }
                ink.close()
                repeat(6) { i -> dot(w - t * .47f, h * .66f + t * .42f * i, t * .06f) }
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val t = edgePixels(width).toFloat()
        if (t == 0f || height <= t * 2) return
        val saved = canvas.save()
        canvas.clipPath(frame)
        canvas.drawColor(0xff34151e.toInt())
        // Pull every inside edge down to the page's neutral dark tone without a visible keyline.
        val w = width.toFloat()
        val h = height.toFloat()
        shade(canvas, 0f, 0f, t, h, 0f, 0f, t, 0f)
        shade(canvas, w - t, 0f, w, h, w, 0f, w - t, 0f)
        shade(canvas, t, 0f, w - t, t, 0f, 0f, 0f, t)
        shade(canvas, t, h - t, w - t, h, 0f, h, 0f, h - t)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = (t * .025f).coerceAtLeast(1f)
        paint.color = 0x266f3e46
        canvas.drawPath(impressions, paint)
        paint.strokeWidth = (t * .045f).coerceAtLeast(1f)
        paint.color = 0x96633740.toInt()
        canvas.drawPath(ink, paint)
        canvas.restoreToCount(saved)
    }

    private fun shade(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, x: Float, y: Float, xx: Float, yy: Float) {
        paint.style = Paint.Style.FILL
        paint.color = Color.WHITE
        paint.shader = LinearGradient(x, y, xx, yy, 0xff34151e.toInt(), 0xff110d11.toInt(), Shader.TileMode.CLAMP)
        canvas.drawRect(left, top, right, bottom, paint)
        paint.shader = null
    }

    companion object {
        internal fun edgePixels(screenWidth: Int): Int = (screenWidth * .08f).roundToInt()
    }
}
