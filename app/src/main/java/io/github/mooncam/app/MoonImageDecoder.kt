package io.github.mooncam.app

import android.content.ContentResolver
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder as RealImageDecoder
import android.graphics.Matrix
import android.graphics.PostProcessor
import android.graphics.Rect
import android.util.Size
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer

/**
 * ImageDecoder 兼容层（minSdk 26）：API 28+ 走系统 ImageDecoder，
 * API 26/27 走 BitmapFactory + EXIF 方向校正。调用面与系统 API 对齐，
 * 业务代码只换 import。
 */
internal object MoonImageDecoder {
    const val ALLOCATOR_SOFTWARE = 1
    const val MEMORY_POLICY_LOW_RAM = 1

    class Source internal constructor(
        val file: File? = null,
        val resolver: ContentResolver? = null,
        val uri: Uri? = null,
        val resources: Resources? = null,
        val resId: Int = 0,
        val buffer: ByteBuffer? = null
    ) {
        internal fun bytes(): ByteArray = when {
            file != null -> file.readBytes()
            resolver != null && uri != null ->
                resolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: error("Cannot open $uri")
            resources != null -> resources.openRawResource(resId).use { it.readBytes() }
            buffer != null -> ByteArray(buffer.remaining()).also { buffer.duplicate().get(it) }
            else -> error("Empty image source")
        }

        @RequiresApi(28)
        internal fun real(): RealImageDecoder.Source = when {
            file != null -> RealImageDecoder.createSource(file)
            resolver != null && uri != null -> RealImageDecoder.createSource(resolver, uri)
            resources != null -> RealImageDecoder.createSource(resources, resId)
            buffer != null -> RealImageDecoder.createSource(buffer.duplicate())
            else -> error("Empty image source")
        }
    }

    fun createSource(file: File) = Source(file = file)
    fun createSource(resolver: ContentResolver, uri: Uri) = Source(resolver = resolver, uri = uri)
    fun createSource(resources: Resources, resId: Int) = Source(resources = resources, resId = resId)
    fun createSource(buffer: ByteBuffer) = Source(buffer = buffer)

    class ImageInfo internal constructor(
        val size: Size,
        val isAnimated: Boolean,
        val mimeType: String
    )

    class Decoder internal constructor() {
        var allocator: Int = 0
        var memorySizePolicy: Int = 0
        internal var targetWidth = 0
        internal var targetHeight = 0
        internal var postProcessor: PostProcessor? = null
        fun setTargetSize(width: Int, height: Int) { targetWidth = width; targetHeight = height }
        fun setPostProcessor(processor: PostProcessor?) { postProcessor = processor }
        var isMutableRequired: Boolean = false
        fun setTargetColorSpace(colorSpace: android.graphics.ColorSpace?) {}
        fun setOnPartialImageListener(listener: Any?) {}
    }

    fun interface OnHeaderDecodedListener {
        fun onHeaderDecoded(decoder: Decoder, info: ImageInfo, source: Source)
    }

    fun decodeBitmap(source: Source, listener: OnHeaderDecodedListener): Bitmap {
        if (Build.VERSION.SDK_INT >= 28) return decodeReal(source, listener)
        val bytes = source.bytes()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0) { "Cannot decode image" }
        val decoder = Decoder()
        val info = ImageInfo(
            Size(bounds.outWidth, bounds.outHeight),
            bounds.outMimeType == "image/gif",
            bounds.outMimeType ?: "image/jpeg"
        )
        listener.onHeaderDecoded(decoder, info, source)
        val options = BitmapFactory.Options().apply {
            inMutable = true
            if (decoder.targetWidth > 0 && decoder.targetHeight > 0) {
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= decoder.targetWidth &&
                    bounds.outHeight / (sample * 2) >= decoder.targetHeight) sample *= 2
                inSampleSize = sample
            }
        }
        var bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            ?: error("Cannot decode image")
        bitmap = applyExif(bytes, bitmap)
        if (decoder.targetWidth > 0 && decoder.targetHeight > 0 &&
            (bitmap.width != decoder.targetWidth || bitmap.height != decoder.targetHeight)) {
            val scaled = Bitmap.createScaledBitmap(
                bitmap, decoder.targetWidth, decoder.targetHeight, true)
            if (scaled !== bitmap) bitmap.recycle()
            bitmap = scaled
        }
        decoder.postProcessor?.let { processor ->
            val out = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            canvas.drawBitmap(bitmap, 0f, 0f, null)
            processor.onPostProcess(canvas)
            bitmap.recycle()
            bitmap = out
        }
        return bitmap
    }

    private fun applyExif(bytes: ByteArray, bitmap: Bitmap): Bitmap {
        val orientation = runCatching {
            ExifInterface(ByteArrayInputStream(bytes))
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.postScale(-1f, 1f) }
            else -> return bitmap
        }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    @RequiresApi(28)
    private fun decodeReal(source: Source, listener: OnHeaderDecodedListener): Bitmap =
        RealImageDecoder.decodeBitmap(source.real()) { realDecoder, realInfo, _ ->
            val decoder = Decoder()
            listener.onHeaderDecoded(
                decoder,
                ImageInfo(realInfo.size, realInfo.isAnimated, realInfo.mimeType),
                source
            )
            realDecoder.allocator = RealImageDecoder.ALLOCATOR_SOFTWARE
            if (decoder.memorySizePolicy == MEMORY_POLICY_LOW_RAM)
                realDecoder.memorySizePolicy = RealImageDecoder.MEMORY_POLICY_LOW_RAM
            if (decoder.targetWidth > 0 && decoder.targetHeight > 0)
                realDecoder.setTargetSize(decoder.targetWidth, decoder.targetHeight)
            decoder.postProcessor?.let { realDecoder.setPostProcessor(it) }
        }
}
