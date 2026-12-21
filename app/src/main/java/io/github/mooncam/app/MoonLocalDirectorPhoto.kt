package io.github.mooncam.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Local-only previews, using the same photo-space projection as the live viewfinder. */
internal class MoonLocalDirectorPhoto(
    context: Context,
    private val id: String,
    private val targetSide: Int,
    private val packGuide: MoonDirectorTemplate? = null,
) : FrameLayout(context) {
    private val store = MoonDirectorReferenceStore(context)
    private data class Rendered(val width: Int, val height: Int, val bitmap: android.graphics.Bitmap,
                                val strokes: List<DirectorStroke>)
    private var preview: Rendered? = null
    private fun readPreview(): Rendered? {
        val template = packGuide
        if (template != null && template.usesPackPhoto) {
            val asset = MoonDirectorStaticPackStore(java.io.File(context.noBackupFilesDir, "moon_director_packs"))
                .reference(id) ?: return null
            val decoded = MoonDirectorPackImages.decode(asset, targetSide) ?: return null
            return Rendered(decoded.info.width, decoded.info.height, decoded.bitmap,
                MoonDirectorGuideGeometry.strokes(template))
        }
        val local = store.loadPreview(id, targetSide) ?: return null
        return Rendered(local.reference.width, local.reference.height, local.bitmap,
            MoonDirectorGuideGeometry.strokes(local.reference.asTemplate()))
    }
    var onReady: ((Boolean) -> Unit)? = null
        set(value) {
            field = value
            value?.invoke(preview != null)
        }
    private var lines = emptyList<DirectorStroke>()
    private var linesVisible = true
    private var load: Runnable? = null
    private val bounds = RectF()
    private val path = Path()
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val guide = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val density = resources.displayMetrics.density
    private val status = TextView(context).apply {
        textSize = 10.5f
        setTextColor(0xffd6d6d6.toInt())
        gravity = Gravity.CENTER
        text = context.getString(R.string.moon_local_ref_loading)
    }

    init {
        setWillNotDraw(false)
        setBackgroundColor(0xff212121.toInt())
        addView(status, LayoutParams(-1, -1))
    }

    fun showLines(visible: Boolean) {
        if (linesVisible == visible) return
        linesVisible = visible
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        status.text = context.getString(R.string.moon_local_ref_loading)
        status.visibility = VISIBLE
        val job = object : Runnable {
            override fun run() {
                val decoded = runCatching { readPreview() }.getOrNull()
                ui.post {
                    if (load !== this || !isAttachedToWindow) {
                        decoded?.bitmap?.recycle()
                        return@post
                    }
                    load = null
                    preview = decoded
                    onReady?.invoke(decoded != null)
                    lines = decoded?.strokes.orEmpty()
                    if (decoded == null) status.text = context.getString(R.string.moon_local_ref_unavailable)
                    else status.visibility = GONE
                    invalidate()
                }
            }
        }
        load = job
        try {
            worker.execute(job)
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            load = null
            status.text = context.getString(R.string.moon_local_ref_unavailable)
        }
    }

    override fun onDetachedFromWindow() {
        load?.let { worker.remove(it) }
        load = null
        preview = null
        onReady?.invoke(false)
        lines = emptyList()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val data = preview ?: return
        // Project from stored dimensions, not rounded dimensions of the sampled thumbnail.
        val area = MoonDirectorGuideGeometry.importedPhotoBounds(
            MoonDirectorGuideGeometry.Box(0f, 0f, width.toFloat(), height.toFloat()),
            data.width, data.height
        ) ?: return
        bounds.set(area.left, area.top, area.right, area.bottom)
        canvas.drawBitmap(data.bitmap, null, bounds, bitmapPaint)
        if (!linesVisible) return
        for (line in lines) {
            val first = line.points.firstOrNull() ?: continue
            path.rewind()
            path.moveTo(area.left + first.x * area.width, area.top + first.y * area.height)
            for (index in 1 until line.points.size) {
                val point = line.points[index]
                path.lineTo(area.left + point.x * area.width, area.top + point.y * area.height)
            }
            if (line.closed) path.close()
            guide.color = 0xb9192431.toInt()
            guide.strokeWidth = 2.4f * density
            canvas.drawPath(path, guide)
            guide.color = 0xe6f2f6ff.toInt()
            guide.strokeWidth = 1.1f * density
            canvas.drawPath(path, guide)
        }
    }

    private companion object {
        val ui = Handler(Looper.getMainLooper())
        // At most 24 saved photos, plus cards in the compact panel and one detail.
        val worker = ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS, LinkedBlockingQueue(48)).apply {
            allowCoreThreadTimeOut(true)
        }
    }
}
