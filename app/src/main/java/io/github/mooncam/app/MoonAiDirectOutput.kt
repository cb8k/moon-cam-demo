package io.github.mooncam.app

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlendMode
import android.graphics.Color
import io.github.mooncam.app.MoonImageDecoder as ImageDecoder
import android.graphics.PixelFormat
import android.net.Uri
import java.io.File
import java.io.IOException
import java.util.concurrent.locks.ReentrantLock

/** Resizes a durable provider result for the gallery without altering either source file. */
internal object MoonAiDirectOutput {
    const val DEFAULT_LONG_EDGE = 1024
    val LONG_EDGES = listOf(DEFAULT_LONG_EDGE, 2048, 3840)

    fun normalize(value: Int?): Int? = value?.takeIf { it in LONG_EDGES }

    fun saveNames(jobId: String, longEdge: Int?): List<String> {
        require(longEdge == null || normalize(longEdge) != null)
        val base = "MOONCAM_AI_$jobId"
        val primary = "$base.jpg"
        // Earlier builds may already have published an invalid row. Keep it untouched
        // and reuse a deterministic local-only replacement on every subsequent retry.
        return if (longEdge == null) listOf(primary) else listOf(primary, "${base}_${longEdge}.jpg")
    }

    data class Dimensions(val width: Int, val height: Int)

    /** ImageDecoder supplies oriented dimensions. Round the short edge to the nearest pixel. */
    fun target(width: Int, height: Int, longEdge: Int): Dimensions {
        require(width in 1..65_535 && height in 1..65_535 && normalize(longEdge) != null)
        val longer = maxOf(width, height)
        val shorter = minOf(width, height)
        val scaled = ((shorter * longEdge + longer / 2) / longer).coerceAtLeast(1)
        return if (width >= height) Dimensions(longEdge, scaled) else Dimensions(scaled, longEdge)
    }

    private val pixelLock = ReentrantLock(true)
    private class AlreadyExact : RuntimeException()

    // Maximum edge is invariant under EXIF rotation; read the MediaStore header, not pixels.
    fun verifySaved(resolver: ContentResolver, uri: Uri, longEdge: Int?) {
        // longEdge 为空（普通冲洗）也要验：已存在的同名行可能是空/坏文件，
        // 不验就当成片已保存并删临时文件，是假成功丢图。
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        try {
            val input = resolver.openInputStream(uri) ?: throw IOException("Cannot read saved AI result")
            input.use { BitmapFactory.decodeStream(it, null, options) }
        } catch (_: OutOfMemoryError) {
            throw IOException("Not enough memory to verify the AI result")
        }
        check(options.outWidth > 0 && options.outHeight > 0 && options.outMimeType == "image/jpeg" &&
            (longEdge == null || maxOf(options.outWidth, options.outHeight) == longEdge)) {
            "Saved AI result dimensions do not match the requested resolution"
        }
    }

    fun <T> withSizedResult(cacheDir: File, result: File, longEdge: Int?, save: (File) -> T): T {
        if (longEdge == null) return save(result)
        val staged = try {
            pixelLock.lockInterruptibly()
            try {
                prepare(cacheDir, result, longEdge)
            } finally {
                pixelLock.unlock()
            }
        } catch (_: OutOfMemoryError) {
            // Transform into an ordinary local-save failure, preserving the remote result.
            throw IOException("Not enough memory to size the AI result")
        }
        return try {
            save(staged ?: result)
        } finally {
            staged?.delete()
        }
    }

    private fun prepare(cacheDir: File, result: File, longEdge: Int): File? {
        var expected: Dimensions? = null
        val bitmap = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(result)) { decoder, info, _ ->
                check(!info.isAnimated)
                val width = info.size.width
                val height = info.size.height
                val dimensions = target(width, height, longEdge)
                if (info.mimeType.equals("image/jpeg", ignoreCase = true) &&
                    width == dimensions.width && height == dimensions.height) throw AlreadyExact()
                expected = dimensions
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_LOW_RAM
                decoder.setTargetSize(dimensions.width, dimensions.height)
                decoder.setPostProcessor { canvas ->
                    if (android.os.Build.VERSION.SDK_INT >= 29) canvas.drawColor(Color.WHITE, BlendMode.DST_OVER) else canvas.drawColor(Color.WHITE, android.graphics.PorterDuff.Mode.DST_OVER)
                    PixelFormat.OPAQUE
                }
            }
        } catch (_: AlreadyExact) {
            return null
        }
        try {
            val dimensions = checkNotNull(expected)
            check(bitmap.width == dimensions.width && bitmap.height == dimensions.height)
            val staged = File.createTempFile("moon_direct_output_", ".jpg", cacheDir)
            var ready = false
            try {
                staged.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 94, it)) }
                ready = true
                return staged
            } finally {
                if (!ready) staged.delete()
            }
        } finally {
            bitmap.recycle()
        }
    }
}
