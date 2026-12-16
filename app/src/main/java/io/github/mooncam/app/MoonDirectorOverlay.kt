package io.github.mooncam.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import kotlin.math.min

/** Preview-only illustration. Never attached to the camera renderer or capture request. */
class MoonDirectorOverlay(context: Context) : View(context) {
    private var template: MoonDirectorTemplate? = null
    private var bounds: RectF? = null
    private var mirror = false
    private var jointsOnly = false
    private var photo: android.graphics.Bitmap? = null
    private val photoPaint = Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = 64 }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val curve = Path()
    private val density = resources.displayMetrics.density

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun update(template: MoonDirectorTemplate?, previewBounds: RectF?, mirrored: Boolean, skeleton: Boolean, reference: android.graphics.Bitmap? = null) {
        if (this.template == template && bounds == previewBounds && mirror == mirrored && jointsOnly == skeleton && photo === reference) return
        this.template = template
        bounds = previewBounds?.let { if (it.width() > 0 && it.height() > 0) RectF(it) else null }
        photo = reference
        mirror = mirrored
        jointsOnly = skeleton
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val item = template ?: return
        if (width <= 0 || height <= 0) return
        val frame = bounds ?: RectF(0f, 0f, width.toFloat(), height.toFloat())
        if (frame.isEmpty || !MoonDirectorPortraitPilot.allowsViewfinder(item.id, frame.width(), frame.height())) return
        val importedPhoto = photo
        val area = MoonDirectorGuideGeometry.Box(frame.left,frame.top,frame.right,frame.bottom)
        val importedBounds = importedPhoto?.let { MoonDirectorGuideGeometry.importedPhotoBounds(area,it.width,it.height) }
        // Imported guides are authored in photo space, never in the letterboxed viewfinder space.
        if ((item.id.startsWith("reference-") || item.usesPackPhoto) && importedBounds == null) return
        val save = canvas.save()
        canvas.clipRect(frame)
        if (mirror) canvas.scale(-1f, 1f, frame.centerX(), frame.centerY())
        if (importedPhoto != null && importedBounds != null) {
            canvas.drawBitmap(importedPhoto, null, RectF(importedBounds.left,importedBounds.top,
                importedBounds.right,importedBounds.bottom), photoPaint)
        }
        val projected = importedBounds ?: (item.referenceAspect ?: MoonDirectorGuideGeometry.referenceAspect(item.id))
            ?.let { MoonDirectorGuideGeometry.fit(area,it) } ?: area
        // Pilot masters are portrait. Mark the fitted guide region rather than
        // stretching or center-cropping it on square, landscape, or tall previews.
        if (MoonDirectorPortraitPilot.contains(item.id) && projected != area) {
            curve.rewind()
            curve.addRect(projected.left + density, projected.top + density,
                projected.right - density, projected.bottom - density, Path.Direction.CW)
            drawPath(canvas, curve, .65f, 150)
        }
        for ((strokeIndex, line) in MoonDirectorGuideGeometry.strokes(item).withIndex()) {
            val head = line.points.firstOrNull() ?: continue
            curve.rewind()
            val first = projected.point(head)
            curve.moveTo(first.x, first.y)
            for (i in 1 until line.points.size) {
                val next = projected.point(line.points[i])
                curve.lineTo(next.x,next.y)
            }
            if (line.closed) curve.close()
            // First stroke is the main guide; the rest support it.
            if (strokeIndex == 0) drawPath(canvas, curve, 1.6f, 237) else drawPath(canvas, curve, 1.0f, 150)
            curve.rewind()
            curve.addCircle(first.x, first.y, 1.9f * density, Path.Direction.CW)
            drawPath(canvas, curve, 1.2f, 220)
        }
        val fashion = MoonDirectorFashion.art(item.id)
        if (fashion != null && !jointsOnly) {
            MoonDirectorFashion.paint(canvas, frame, fashion, density, stroke, curve)
        } else if (MoonDirectorGuideGeometry.calibratedSquare(item.id) == null) {
            // A licensed reference may already carry its measured contour.
            item.body?.let { drawBody(canvas, frame, it) }
        }
        canvas.restoreToCount(save)
    }

    private fun drawPath(canvas: Canvas, path: Path, widthDp: Float, alpha: Int) {
        stroke.strokeWidth = (widthDp + 2f) * density
        stroke.color = Color.argb(217, 10, 15, 24)
        canvas.drawPath(path, stroke)
        stroke.strokeWidth = widthDp * density
        stroke.color = Color.argb(alpha, 235, 240, 252)
        canvas.drawPath(path, stroke)
    }

    private fun drawBody(canvas: Canvas, frame: RectF, body: DirectorBody) {
        val save = canvas.save()
        canvas.translate(frame.left + body.centerX * frame.width(), frame.top + body.centerY * frame.height())
        val h = frame.height() * body.height
        // Reference proportions are fixed; landscape previews do not horizontally stretch the figure.
        val w = min(frame.width() * .72f, h * .46f)
        if (jointsOnly) drawJoints(canvas, w, h, body.variant)
        else drawContour(canvas, w, h, body.variant)
        canvas.restoreToCount(save)
    }

    private fun drawContour(canvas: Canvas, w: Float, h: Float, variant: DirectorBody.Variant) {
        val leaning = variant == DirectorBody.Variant.CONTRAPPOSTO
        val bust = variant == DirectorBody.Variant.PORTRAIT
        val sitting = variant == DirectorBody.Variant.SITTING
        val walking = variant == DirectorBody.Variant.WALKING
        curve.rewind()
        fun start(x: Float,y: Float) = curve.moveTo(x*w,y*h)
        fun q(x1: Float,y1: Float,x2: Float,y2: Float) = curve.quadTo(x1*w,y1*h,x2*w,y2*h)
        fun l(x: Float,y: Float) = curve.lineTo(x*w,y*h)
        if (bust) {
            start(-.22f,-.17f)
            q(-.30f,-.40f,-.16f,-.47f); q(.02f,-.54f,.18f,-.47f)
            q(.34f,-.38f,.23f,-.16f); q(.18f,-.05f,.09f,-.02f)
            q(.08f,.10f,.16f,.14f); q(.48f,.2f,.65f,.42f)
            q(.39f,.48f,0f,.48f); q(-.43f,.48f,-.61f,.42f)
            q(-.53f,.22f,-.18f,.15f); q(-.09f,.10f,-.11f,-.01f)
            q(-.20f,-.06f,-.22f,-.17f); curve.close()
        } else {
            start(-.13f,-.37f)
            q(-.18f,-.52f,-.03f,-.51f); q(.15f,-.52f,.17f,-.40f)
            q(.16f,-.33f,.08f,-.30f); q(.06f,-.27f,.13f,-.25f)
            q(.23f,-.24f,.28f,-.20f)
            if (leaning) {
                q(.38f,-.13f,.44f,-.05f); q(.36f,.01f,.22f,.05f)
                q(.16f,.05f,.14f,.01f); l(.31f,-.05f); l(.21f,-.13f)
            } else {
                q(.32f,-.08f,.34f,.08f); q(.39f,.16f,.33f,.19f)
                q(.25f,.19f,.25f,.10f); l(.21f,-.10f)
            }
            q(.16f,-.04f,.22f,.06f); q(.25f,.14f,.20f,.20f)
            if (sitting) {
                q(.30f,.16f,.42f,.24f); q(.44f,.34f,.34f,.44f)
                q(.28f,.50f,.16f,.50f); q(.10f,.42f,.02f,.30f)
                q(-.06f,.40f,-.16f,.46f); q(-.26f,.50f,-.34f,.48f)
                q(-.38f,.40f,-.26f,.28f); q(-.24f,.14f,-.21f,-.02f)
            } else if (walking) {
                q(.22f,.26f,.34f,.40f); q(.44f,.48f,.32f,.50f)
                q(.22f,.44f,.08f,.30f); q(-.02f,.36f,-.16f,.44f)
                q(-.28f,.50f,-.36f,.46f); q(-.30f,.32f,-.24f,.18f)
                q(-.26f,.06f,-.21f,-.02f)
            } else if (leaning) {
                q(.15f,.31f,.08f,.43f); q(.19f,.50f,.07f,.50f)
                q(-.02f,.50f,-.07f,.46f); q(-.10f,.39f,.01f,.12f)
                q(-.02f,.21f,-.12f,.32f); q(-.19f,.41f,-.15f,.47f)
                q(-.23f,.51f,-.34f,.49f); q(-.39f,.47f,-.33f,.43f); q(-.30f,.34f,-.24f,.23f)
            } else {
                q(.18f,.34f,.15f,.43f); q(.26f,.50f,.12f,.50f)
                q(.04f,.50f,.04f,.46f); q(.02f,.35f,0f,.12f)
                q(-.09f,.30f,-.13f,.44f); q(-.12f,.50f,-.22f,.50f)
                q(-.32f,.50f,-.29f,.46f); q(-.25f,.33f,-.22f,.23f)
            }
            q(-.30f,.12f,-.21f,-.02f); l(-.19f,-.15f)
            q(-.24f,-.02f,-.27f,.11f); q(-.29f,.20f,-.36f,.18f)
            q(-.40f,.15f,-.36f,.08f); q(-.34f,-.11f,-.29f,-.19f)
            q(-.23f,-.24f,-.11f,-.25f); q(-.05f,-.27f,-.06f,-.30f)
            q(-.12f,-.33f,-.13f,-.37f); curve.close()
        }
        drawPath(canvas, curve, 1.75f, 246)
    }

    private fun drawJoints(canvas: Canvas, w: Float, h: Float, variant: DirectorBody.Variant) {
        val cropped = variant == DirectorBody.Variant.PORTRAIT
        val hipShift = if (variant == DirectorBody.Variant.CONTRAPPOSTO) .07f else 0f
        val a = if (cropped) .26f else .22f
        val points = if (cropped) listOf(
            DirectorPoint(0f,-.31f),DirectorPoint(0f,.05f),DirectorPoint(-.45f,.27f),
            DirectorPoint(.45f,.27f),DirectorPoint(0f,.43f)
        ) else listOf(
            DirectorPoint(0f,-.40f),DirectorPoint(0f,-.24f),DirectorPoint(-a,-.18f),
            DirectorPoint(a,-.18f),DirectorPoint(-.29f,-.01f),
            DirectorPoint(if (hipShift > 0) .36f else .29f,-.02f),DirectorPoint(-.32f,.14f),
            DirectorPoint(if (hipShift > 0) .17f else .30f,if (hipShift > 0) .03f else .14f),
            DirectorPoint(hipShift,.08f),DirectorPoint(-.14f,.27f),DirectorPoint(.12f,.27f),
            DirectorPoint(if (hipShift > 0) -.27f else -.20f,.45f),DirectorPoint(.11f,.45f)
        )
        val paths = if (cropped) listOf(listOf(0,1,4),listOf(2,1,3))
            else listOf(listOf(0,1,8),listOf(6,4,2,1,3,5,7),listOf(11,9,8,10,12))
        for (branch in paths) {
            curve.rewind()
            branch.forEachIndexed { n,i ->
                val p=points[i]
                if (n==0) curve.moveTo(p.x*w,p.y*h) else curve.lineTo(p.x*w,p.y*h)
            }
            drawPath(canvas,curve,1.6f,235)
        }
        for (p in points) {
            curve.rewind()
            curve.addCircle(p.x*w,p.y*h,1.9f*density,Path.Direction.CW)
            drawPath(canvas,curve,1.75f,246)
        }
    }
}
