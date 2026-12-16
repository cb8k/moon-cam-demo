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
            // First stroke is the main guide; the rest support it. Thin and
            // translucent so the lines never cover the subject (1.3.7).
            if (strokeIndex == 0) drawPath(canvas, curve, 1.3f, 215) else drawPath(canvas, curve, 0.9f, 140)
        }
        // No traced body contour / fashion outline any more: the subject box
        // in the practical guides says where to stand. Skeleton joints remain
        // only when the user explicitly picks the skeleton guide style.
        if (jointsOnly) item.body?.let { drawBody(canvas, frame, it) }
        canvas.restoreToCount(save)
    }

    private fun drawPath(canvas: Canvas, path: Path, widthDp: Float, alpha: Int) {
        stroke.strokeWidth = (widthDp + 1.2f) * density
        stroke.color = Color.argb(150, 10, 15, 24)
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
        drawJoints(canvas, w, h, body.variant)
        canvas.restoreToCount(save)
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
