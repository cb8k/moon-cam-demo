package io.github.mooncam.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

enum class CompositionGrid(val label: String, val note: String) {
    OFF("关闭", "不显示构图线"),
    THIRDS("九宫格", "主体落在交点"),
    GOLDEN("黄金分割", "比九宫格更收"),
    SPIRAL("黄金螺旋", "视线随弧线进入"),
    DIAGONALS("对角线", "动势与纵深"),
    TRIANGLE("三角构图", "对角线与垂线"),
    CENTER("中心十字", "对称与居中"),
    SQUARE("方格", "水平与垂直校准");

    companion object {
        fun fromSaved(value: String?, legacyEnabled: Boolean): CompositionGrid =
            entries.firstOrNull { it.name == value }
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
            val old = field
            if (old === value) return
            if (old != null && value != null && old.left == value.left && old.top == value.top &&
                old.right == value.right && old.bottom == value.bottom) return
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val mainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 255, 255, 255)
        strokeWidth = density * 0.9f
        style = Paint.Style.STROKE
    }
    private val auxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(72, 255, 255, 255)
        strokeWidth = density * 0.6f
        style = Paint.Style.STROKE
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(80, 0, 0, 0)
        strokeWidth = density * 1.5f
        style = Paint.Style.STROKE
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(190, 255, 255, 255)
        style = Paint.Style.FILL
    }
    private val dotShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(90, 0, 0, 0)
        style = Paint.Style.FILL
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
            CompositionGrid.THIRDS -> drawDivisions(canvas, left, top, right, bottom, 1f / 3f)
            CompositionGrid.GOLDEN -> drawDivisions(canvas, left, top, right, bottom, 0.381966f)
            CompositionGrid.SPIRAL -> drawSpiral(canvas, left, top, right, bottom)
            CompositionGrid.DIAGONALS -> {
                line(canvas, left, top, right, bottom, mainPaint)
                line(canvas, right, top, left, bottom, mainPaint)
                val cx = (left + right) / 2f
                val cy = (top + bottom) / 2f
                val arm = min(innerWidth, innerHeight) * 0.035f
                line(canvas, cx - arm, cy, cx + arm, cy, auxPaint)
                line(canvas, cx, cy - arm, cx, cy + arm, auxPaint)
                dot(canvas, cx, cy)
            }
            CompositionGrid.TRIANGLE -> {
                line(canvas, left, top, right, bottom, mainPaint)
                // Perpendiculars from the other two corners onto the diagonal.
                val dx = innerWidth
                val dy = innerHeight
                val len2 = dx * dx + dy * dy
                for ((px, py) in listOf(right to top, left to bottom)) {
                    val t = ((px - left) * dx + (py - top) * dy) / len2
                    val fx = left + t * dx
                    val fy = top + t * dy
                    line(canvas, px, py, fx, fy, auxPaint)
                    dot(canvas, fx, fy)
                }
            }
            CompositionGrid.CENTER -> {
                val cx = (left + right) / 2f
                val cy = (top + bottom) / 2f
                line(canvas, cx, top, cx, bottom, mainPaint)
                line(canvas, left, cy, right, cy, mainPaint)
                val radius = min(innerWidth, innerHeight) / 4f
                arc(canvas, RectF(cx - radius, cy - radius, cx + radius, cy + radius), 0f, 360f, auxPaint)
                dot(canvas, cx, cy)
            }
            CompositionGrid.SQUARE -> {
                val step = maxOf(min(innerWidth, innerHeight) / 4f, maxOf(innerWidth, innerHeight) / 24f)
                val cx = (left + right) / 2f
                val cy = (top + bottom) / 2f
                var x = cx - ((innerWidth / 2f / step).toInt()) * step
                while (x < right - 0.5f) {
                    if (x > left + 0.5f) line(canvas, x, top, x, bottom, if (kotlin.math.abs(x - cx) < 0.5f) mainPaint else auxPaint)
                    x += step
                }
                var y = cy - ((innerHeight / 2f / step).toInt()) * step
                while (y < bottom - 0.5f) {
                    if (y > top + 0.5f) line(canvas, left, y, right, y, if (kotlin.math.abs(y - cy) < 0.5f) mainPaint else auxPaint)
                    y += step
                }
                dot(canvas, cx, cy)
            }
        }
        canvas.restoreToCount(restorePoint)
    }

    private fun drawDivisions(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, fraction: Float) {
        val xs = listOf(left + (right - left) * fraction, left + (right - left) * (1f - fraction))
        val ys = listOf(top + (bottom - top) * fraction, top + (bottom - top) * (1f - fraction))
        xs.forEach { line(canvas, it, top, it, bottom, mainPaint) }
        ys.forEach { line(canvas, left, it, right, it, mainPaint) }
        xs.forEach { x -> ys.forEach { y -> dot(canvas, x, y) } }
    }

    /** Golden rectangle fitted inside the frame, subdivided into squares; a quarter arc in each square forms the spiral. */
    private fun drawSpiral(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float) {
        val phi = 1.618034f
        val w = right - left
        val h = bottom - top
        val landscape = w >= h
        val gw = if (landscape) min(w, h * phi) else min(h, w * phi) / phi
        val gh = if (landscape) gw / phi else gw * phi
        var x = left + (w - gw) / 2f
        var y = top + (h - gh) / 2f
        var rw = gw
        var rh = gh
        // Outer frame as auxiliary reference.
        line(canvas, x, y, x + rw, y, auxPaint)
        line(canvas, x + rw, y, x + rw, y + rh, auxPaint)
        line(canvas, x + rw, y + rh, x, y + rh, auxPaint)
        line(canvas, x, y + rh, x, y, auxPaint)
        // Cut sides cycle so consecutive arcs join end to end.
        var side = if (landscape) 0 else 1 // 0 left, 1 top, 2 right, 3 bottom
        repeat(9) {
            if (min(rw, rh) < density * 6f) return
            when (side % 4) {
                0 -> { // square on the left, arc west -> north
                    val s = rh
                    arc(canvas, RectF(x, y, x + 2f * s, y + 2f * s), 180f, 90f, mainPaint)
                    line(canvas, x + s, y, x + s, y + rh, auxPaint)
                    x += s; rw -= s
                }
                1 -> { // square on top, arc north -> east
                    val s = rw
                    arc(canvas, RectF(x - s, y, x + s, y + 2f * s), 270f, 90f, mainPaint)
                    line(canvas, x, y + s, x + rw, y + s, auxPaint)
                    y += s; rh -= s
                }
                2 -> { // square on the right, arc east -> south
                    val s = rh
                    val sx = x + rw - s
                    arc(canvas, RectF(sx - s, y - s, sx + s, y + s), 0f, 90f, mainPaint)
                    line(canvas, sx, y, sx, y + rh, auxPaint)
                    rw -= s
                }
                else -> { // square at the bottom, arc south -> west
                    val s = rw
                    val sy = y + rh - s
                    arc(canvas, RectF(x + rw - s, sy - s, x + rw + s, sy + s), 90f, 90f, mainPaint)
                    line(canvas, x, sy, x + rw, sy, auxPaint)
                    rh -= s
                }
            }
            side++
        }
        dot(canvas, x + rw / 2f, y + rh / 2f)
    }

    private fun line(canvas: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, paint: Paint) {
        val o = density * 0.7f
        canvas.drawLine(x1 + o, y1 + o, x2 + o, y2 + o, shadowPaint)
        canvas.drawLine(x1, y1, x2, y2, paint)
    }

    private fun arc(canvas: Canvas, oval: RectF, start: Float, sweep: Float, paint: Paint) {
        val o = density * 0.7f
        canvas.drawArc(RectF(oval).apply { offset(o, o) }, start, sweep, false, shadowPaint)
        canvas.drawArc(oval, start, sweep, false, paint)
    }

    private fun dot(canvas: Canvas, x: Float, y: Float) {
        val r = density * 2.2f
        canvas.drawCircle(x + density * 0.7f, y + density * 0.7f, r, dotShadowPaint)
        canvas.drawCircle(x, y, r, dotPaint)
    }
}
