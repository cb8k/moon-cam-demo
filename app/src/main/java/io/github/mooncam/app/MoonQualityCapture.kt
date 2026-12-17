package io.github.mooncam.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.media.FaceDetector
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * On-device computational quality pack (no vendor-private algorithms):
 * multi-frame denoise merge, bracketed Mertens exposure fusion and
 * face-protected portrait background blur. All work is capped in size so a
 * 12 MP still never needs several full-size float buffers at once.
 */
internal object MoonQualityCapture {
    private const val MERGE_LONG_EDGE = 4096
    private const val FUSION_LONG_EDGE = 3072

    private fun decodeCapped(file: File, longEdge: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= longEdge) sample *= 2
        val decoded = BitmapFactory.decodeFile(file.absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val longest = max(decoded.width, decoded.height)
        if (longest <= longEdge) return decoded
        val scale = longEdge.toFloat() / longest
        val scaled = Bitmap.createScaledBitmap(decoded,
            (decoded.width * scale).roundToInt().coerceAtLeast(1),
            (decoded.height * scale).roundToInt().coerceAtLeast(1), true)
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    private fun writeJpeg(bitmap: Bitmap, out: File, quality: Int = 97): Boolean = runCatching {
        FileOutputStream(out).use { bitmap.compress(Bitmap.CompressFormat.JPEG, quality, it) }
        out.length() > 0
    }.getOrDefault(false)

    private fun grayThumb(bitmap: Bitmap, edge: Int = 192): Pair<IntArray, Pair<Int, Int>> {
        val scale = edge.toFloat() / max(bitmap.width, bitmap.height)
        val w = (bitmap.width * scale).roundToInt().coerceAtLeast(8)
        val h = (bitmap.height * scale).roundToInt().coerceAtLeast(8)
        val small = Bitmap.createScaledBitmap(bitmap, w, h, true)
        val pixels = IntArray(w * h)
        small.getPixels(pixels, 0, w, 0, 0, w, h)
        if (small !== bitmap) small.recycle()
        val gray = IntArray(w * h) { i ->
            val p = pixels[i]
            (77 * ((p shr 16) and 0xFF) + 150 * ((p shr 8) and 0xFF) + 29 * (p and 0xFF)) shr 8
        }
        return gray to (w to h)
    }

    /** Integer shift of [moving] relative to [reference], searched on thumbnails. */
    private fun estimateShift(reference: Bitmap, moving: Bitmap): Pair<Int, Int> {
        val (refGray, refSize) = grayThumb(reference)
        val (movGray, movSize) = grayThumb(moving)
        if (refSize != movSize) return 0 to 0
        val (w, h) = refSize
        val maxShift = 6
        var bestX = 0; var bestY = 0; var bestScore = Long.MAX_VALUE
        for (dy in -maxShift..maxShift) for (dx in -maxShift..maxShift) {
            var score = 0L; var count = 0
            var y = maxShift
            while (y < h - maxShift) {
                var x = maxShift
                while (x < w - maxShift) {
                    score += abs(refGray[y * w + x] - movGray[(y + dy) * w + (x + dx)])
                    count++; x += 2
                }
                y += 2
            }
            val normalized = if (count == 0) Long.MAX_VALUE else score * 1000 / count
            if (normalized < bestScore) { bestScore = normalized; bestX = dx; bestY = dy }
        }
        val scaleX = reference.width.toFloat() / w
        val scaleY = reference.height.toFloat() / h
        return (bestX * scaleX).roundToInt() to (bestY * scaleY).roundToInt()
    }

    /**
     * Robust multi-frame denoise: align each frame to the first, then a
     * trimmed mean per channel rejects moving subjects/ghosts. Writes the
     * merged still over [out]. Returns false (caller keeps frame 1) on any
     * failure or when frames disagree in size.
     */
    fun mergeDenoise(frames: List<File>, out: File): Boolean {
        if (frames.size < 2) return false
        val bitmaps = frames.mapNotNull { decodeCapped(it, MERGE_LONG_EDGE) }
        if (bitmaps.size < 2) { bitmaps.forEach { it.recycle() }; return false }
        return try {
            val base = bitmaps[0]
            val w = base.width; val h = base.height
            val usable = bitmaps.filter { it.width == w && it.height == h }
            if (usable.size < 2) return false
            val shifts = usable.mapIndexed { i, bmp -> if (i == 0) 0 to 0 else estimateShift(base, bmp) }
            val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val rows = Array(usable.size) { IntArray(w) }
            val outRow = IntArray(w)
            val values = IntArray(usable.size)
            for (y in 0 until h) {
                usable.forEachIndexed { i, bmp ->
                    val sy = (y + shifts[i].second).coerceIn(0, h - 1)
                    bmp.getPixels(rows[i], 0, w, 0, sy, w, 1)
                }
                for (x in 0 until w) {
                    var packed = 0xFF shl 24
                    for (shift in intArrayOf(16, 8, 0)) {
                        for (i in usable.indices) {
                            val sx = (x + shifts[i].first).coerceIn(0, w - 1)
                            values[i] = (rows[i][sx] shr shift) and 0xFF
                        }
                        values.sort(0, usable.size)
                        // Trim extremes when we have enough frames (ghost rejection).
                        val from = if (usable.size >= 4) 1 else 0
                        val to = if (usable.size >= 4) usable.size - 1 else usable.size
                        var sum = 0; for (i in from until to) sum += values[i]
                        packed = packed or ((sum / (to - from)) shl shift)
                    }
                    outRow[x] = packed
                }
                result.setPixels(outRow, 0, w, 0, y, w, 1)
            }
            val ok = writeJpeg(result, out)
            result.recycle()
            ok
        } catch (_: Throwable) {
            false
        } finally {
            bitmaps.forEach { if (!it.isRecycled) it.recycle() }
        }
    }

    /**
     * Mertens exposure fusion (single-scale with smoothed weight maps):
     * per-pixel weights from local contrast, saturation and well-exposedness,
     * box-blurred so transitions stay seamless. Bracket frames are aligned
     * to the middle (0 EV) frame first.
     */
    fun mergeMertens(frames: List<File>, out: File): Boolean {
        if (frames.size < 2) return false
        val bitmaps = frames.mapNotNull { decodeCapped(it, FUSION_LONG_EDGE) }
        if (bitmaps.size < 2) { bitmaps.forEach { it.recycle() }; return false }
        return try {
            val base = bitmaps[bitmaps.size / 2]
            val w = base.width; val h = base.height
            val usable = bitmaps.filter { it.width == w && it.height == h }
            if (usable.size < 2) return false
            val shifts = usable.map { if (it === base) 0 to 0 else estimateShift(base, it) }
            // Weight maps at quarter resolution, upsampled during fusion.
            val qw = max(1, w / 4); val qh = max(1, h / 4)
            val weightMaps = usable.mapIndexed { index, bmp ->
                val small = Bitmap.createScaledBitmap(bmp, qw, qh, true)
                val px = IntArray(qw * qh)
                small.getPixels(px, 0, qw, 0, 0, qw, qh)
                if (small !== bmp) small.recycle()
                val gray = FloatArray(qw * qh)
                val weight = FloatArray(qw * qh)
                for (i in px.indices) {
                    val r = ((px[i] shr 16) and 0xFF) / 255f
                    val g = ((px[i] shr 8) and 0xFF) / 255f
                    val b = (px[i] and 0xFF) / 255f
                    gray[i] = 0.299f * r + 0.587f * g + 0.114f * b
                    val mean = (r + g + b) / 3f
                    val saturation = sqrt(((r - mean) * (r - mean) + (g - mean) * (g - mean) +
                        (b - mean) * (b - mean)) / 3f)
                    val exposed = exp(-((gray[i] - 0.5f) * (gray[i] - 0.5f)) / (2f * 0.2f * 0.2f))
                    weight[i] = (0.02f + saturation) * (0.02f + exposed)
                    if (index == usable.size / 2) weight[i] *= 1.15f // favour the 0 EV frame slightly
                }
                // Contrast term: |Laplacian| of luma, folded in after the fact.
                for (y in 1 until qh - 1) for (x in 1 until qw - 1) {
                    val i = y * qw + x
                    val lap = abs(4f * gray[i] - gray[i - 1] - gray[i + 1] - gray[i - qw] - gray[i + qw])
                    weight[i] *= (0.02f + min(1f, lap * 4f))
                }
                boxBlur(weight, qw, qh, radius = 2)
                weight
            }
            val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val rows = Array(usable.size) { IntArray(w) }
            val outRow = IntArray(w)
            for (y in 0 until h) {
                usable.forEachIndexed { i, bmp ->
                    val sy = (y + shifts[i].second).coerceIn(0, h - 1)
                    bmp.getPixels(rows[i], 0, w, 0, sy, w, 1)
                }
                val qy = min(qh - 1, y / 4)
                for (x in 0 until w) {
                    val qi = qy * qw + min(qw - 1, x / 4)
                    var total = 0f
                    for (i in usable.indices) total += weightMaps[i][qi]
                    if (total <= 0f) total = 1f
                    var r = 0f; var g = 0f; var b = 0f
                    for (i in usable.indices) {
                        val sx = (x + shifts[i].first).coerceIn(0, w - 1)
                        val p = rows[i][sx]
                        val weight = weightMaps[i][qi] / total
                        r += weight * ((p shr 16) and 0xFF)
                        g += weight * ((p shr 8) and 0xFF)
                        b += weight * (p and 0xFF)
                    }
                    outRow[x] = (0xFF shl 24) or (r.roundToInt().coerceIn(0, 255) shl 16) or
                        (g.roundToInt().coerceIn(0, 255) shl 8) or b.roundToInt().coerceIn(0, 255)
                }
                result.setPixels(outRow, 0, w, 0, y, w, 1)
            }
            val ok = writeJpeg(result, out)
            result.recycle()
            ok
        } catch (_: Throwable) {
            false
        } finally {
            bitmaps.forEach { if (!it.isRecycled) it.recycle() }
        }
    }

    private fun boxBlur(data: FloatArray, w: Int, h: Int, radius: Int) {
        val tmp = FloatArray(data.size)
        for (y in 0 until h) for (x in 0 until w) {
            var sum = 0f; var count = 0
            for (dx in -radius..radius) {
                val sx = x + dx
                if (sx in 0 until w) { sum += data[y * w + sx]; count++ }
            }
            tmp[y * w + x] = sum / count
        }
        for (y in 0 until h) for (x in 0 until w) {
            var sum = 0f; var count = 0
            for (dy in -radius..radius) {
                val sy = y + dy
                if (sy in 0 until h) { sum += tmp[sy * w + x]; count++ }
            }
            data[y * w + x] = sum / count
        }
    }

    /**
     * Portrait fallback when the OEM BOKEH extension is unavailable: detect
     * faces, keep an feathered ellipse around the subject sharp and blur the
     * rest (downscale/upscale blur). No face -> gentle centre-subject blur.
     * This is subject-protected blur, not true depth segmentation.
     */
    fun portraitBlur(file: File): Boolean {
        val bitmap = decodeCapped(file, MERGE_LONG_EDGE) ?: return false
        return try {
            val w = bitmap.width; val h = bitmap.height
            val subject = detectSubject(bitmap) ?: RectF(
                w * 0.28f, h * 0.16f, w * 0.72f, h * 0.84f)
            val smallW = max(8, w / 24); val smallH = max(8, h / 24)
            val tiny = Bitmap.createScaledBitmap(bitmap, smallW, smallH, true)
            val blurred = Bitmap.createScaledBitmap(tiny, w, h, true)
            tiny.recycle()
            val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val maskCanvas = Canvas(mask)
            val feather = max(w, h) * 0.06f
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            // Concentric ellipses with falling alpha approximate a feathered mask.
            val steps = 10
            for (step in steps downTo 1) {
                val grow = feather * step / steps
                paint.color = android.graphics.Color.argb(
                    (255f * (steps - step + 1) / steps).roundToInt(), 255, 255, 255)
                maskCanvas.drawOval(RectF(subject.left - grow, subject.top - grow,
                    subject.right + grow, subject.bottom + grow), paint)
            }
            val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(result)
            canvas.drawBitmap(blurred, 0f, 0f, null)
            val layer = canvas.saveLayer(null, null)
            canvas.drawBitmap(bitmap, 0f, 0f, null)
            val maskPaint = Paint().apply {
                xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
            }
            canvas.drawBitmap(mask, 0f, 0f, maskPaint)
            canvas.restoreToCount(layer)
            val ok = writeJpeg(result, file)
            blurred.recycle(); mask.recycle(); result.recycle()
            ok
        } catch (_: Throwable) {
            false
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    private fun detectSubject(bitmap: Bitmap): RectF? {
        // FaceDetector needs RGB_565 and even width.
        val probeW = 640
        val scale = probeW.toFloat() / bitmap.width
        val probeH = (bitmap.height * scale).roundToInt().coerceAtLeast(16)
        val probe = Bitmap.createScaledBitmap(bitmap, probeW, probeH, true)
            .copy(Bitmap.Config.RGB_565, false) ?: return null
        return try {
            val faces = arrayOfNulls<FaceDetector.Face>(4)
            val count = FaceDetector(probeW, probeH, 4).findFaces(probe, faces)
            val face = faces.take(count).filterNotNull()
                .maxByOrNull { it.eyesDistance() } ?: return null
            val mid = android.graphics.PointF()
            face.getMidPoint(mid)
            val eyes = face.eyesDistance()
            if (eyes <= 0f) return null
            val inv = 1f / scale
            // Expand the face box to a head-and-shoulders subject ellipse.
            RectF(
                (mid.x - eyes * 1.7f) * inv,
                (mid.y - eyes * 1.9f) * inv,
                (mid.x + eyes * 1.7f) * inv,
                (mid.y + eyes * 3.4f) * inv
            )
        } catch (_: Throwable) {
            null
        } finally {
            probe.recycle()
        }
    }
}
