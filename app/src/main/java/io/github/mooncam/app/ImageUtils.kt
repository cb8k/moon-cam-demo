package io.github.mooncam.app

import android.content.Context
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import io.github.mooncam.app.MoonImageDecoder as ImageDecoder
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.roundToInt

data class PreparedImage(
    val file: File,
    val width: Int,
    val height: Int,
    val outputSize: String
)

object ImageUtils {
    fun copyUriToPending(context: Context, uri: Uri): File {
        val inputDir = File(context.filesDir, "pending").apply { mkdirs() }
        val output = File(inputDir, "import_${UUID.randomUUID()}.source")
        try {
            // Cap the copy: a mis-picked video/archive or a huge file must not
            // fill the device before the format check below ever runs.
            val maxBytes = 128L * 1024 * 1024
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(output).use { sink ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        require(total <= maxBytes) { "The selected photograph is too large (over 128 MB)" }
                        sink.write(buffer, 0, read)
                    }
                }
            } ?: error("Unable to open the selected photograph")
            require(output.length() > 0L) { "The selected photograph is empty" }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(output.absolutePath, bounds)
            require(bounds.outWidth > 0 && bounds.outHeight > 0) { "The photograph format is unsupported" }
            require(bounds.outWidth <= 32768 && bounds.outHeight <= 32768 &&
                bounds.outWidth.toLong() * bounds.outHeight <= 300_000_000L) {
                "The photograph dimensions are too large"
            }
            return output
        } catch (error: Exception) {
            output.delete()
            throw error
        }
    }

    internal data class OriginalInfo(val width: Int, val height: Int, val bytes: Long)

    internal fun readOriginalInfo(file: File): OriginalInfo? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) null else {
            val rotated = runCatching { ExifInterface(file.absolutePath).rotationDegrees % 180 != 0 }.getOrDefault(false)
            if (rotated) OriginalInfo(o.outHeight, o.outWidth, file.length())
            else OriginalInfo(o.outWidth, o.outHeight, file.length())
        }
    }.getOrNull()

    /**
     * Some still capture paths can return portrait EXIF while CameraX is targeting physical
     * landscape. Use CameraX/camera sensor direction plus the JPEG's displayed aspect as a
     * guard; adjust EXIF only, never decode or re-encode the full camera image.
     */
    internal fun correctLandscapeCaptureOrientation(
        file: File, targetQuarter: Int, requestedDegrees: Int?, uprightDegrees: Int?
    ) {
        if ((targetQuarter != 1 && targetQuarter != 3) || requestedDegrees == null || uprightDegrees == null) return
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            if (bounds.outMimeType != "image/jpeg") return
            val exif = ExifInterface(file.absolutePath)
            val correction = CameraOrientation.landscapeExifCorrection(
                targetQuarter, requestedDegrees, uprightDegrees, bounds.outWidth, bounds.outHeight, exif.rotationDegrees
            )
            if (correction != 0) {
                // EXIF editing rewrites the JPEG container. Do that on a sibling staging file
                // so an interrupted write cannot damage the only captured copy.
                val staging = File.createTempFile("moon_orientation_", ".jpg", file.parentFile)
                try {
                    file.copyTo(staging, overwrite = true)
                    ExifInterface(staging.absolutePath).apply {
                        // Explicit "undefined" orientation otherwise remains undefined under rotate().
                        if (getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) !in 1..8) {
                            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
                        }
                        rotate(correction)
                        saveAttributes()
                    }
                    android.system.Os.rename(staging.absolutePath, file.absolutePath)
                    android.util.Log.i("MoonStillOrientation", "Applied landscape JPEG EXIF correction $correction")
                } finally { staging.delete() }
            }
        } catch (_: Exception) {
            // Keep the already captured original; the fallback must not discard a photo.
            android.util.Log.w("MoonStillOrientation", "Unable to update the still orientation metadata")
        }
    }

    internal fun createMonochromePreview(source: File): File {
        // ImageDecoder applies EXIF rotation to the bounded preview. The original file stays untouched.
        val original = ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
            val (width, height) = OriginalCaptureProfile.previewDimensions(info.size.width, info.size.height, 1440)
            decoder.setTargetSize(width, height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        try {
            val monochrome = Bitmap.createBitmap(original.width, original.height, Bitmap.Config.ARGB_8888)
            try {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
                }
                Canvas(monochrome).drawBitmap(original, 0f, 0f, paint)
                val output = File(source.parentFile, "preview_mono_${UUID.randomUUID()}.jpg")
                try {
                    FileOutputStream(output).use { stream ->
                        check(monochrome.compress(Bitmap.CompressFormat.JPEG, 92, stream))
                    }
                    return output
                } catch (error: Exception) {
                    output.delete()
                    throw error
                }
            } finally {
                monochrome.recycle()
            }
        } finally {
            original.recycle()
        }
    }

    fun prepareForUpload(
        context: Context,
        source: File,
        quality: PhotoQuality
    ): PreparedImage {
        val uploadLongEdge = if (quality == PhotoQuality.MAX) 3072 else 2048
        // Decode to a bounded, upright image. ImageDecoder applies rotations and mirrored EXIF
        // once, and the resulting upload JPEG is written without the original EXIF transform.
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
            val (width, height) = OriginalCaptureProfile.previewDimensions(info.size.width, info.size.height, uploadLongEdge)
            decoder.setTargetSize(width, height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val uploadDir = File(context.cacheDir, "uploads").apply { mkdirs() }
        val uploadFile = File(uploadDir, "upload_${UUID.randomUUID()}.jpg")
        try {
            // 体积封顶（2026-12-24）：大文件直连上传易被中途重置，
            // 质量阶梯压到目标内再发；原片不动。MAX 档放宽到 2.5MB。
            val targetBytes = if (quality == PhotoQuality.MAX) 2_500_000 else 1_200_000
            var jpegQuality = 92
            while (true) {
                FileOutputStream(uploadFile).use { stream ->
                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, stream)) {
                        "Unable to prepare the photograph"
                    }
                }
                if (uploadFile.length() <= targetBytes || jpegQuality <= 68) break
                jpegQuality -= 8
            }
            val width = bitmap.width
            val height = bitmap.height
            return PreparedImage(uploadFile, width, height, chooseOutputSize(width, height, quality))
        } catch (error: Exception) {
            uploadFile.delete()
            throw error
        } finally {
            bitmap.recycle()
        }
    }

    private fun chooseOutputSize(width: Int, height: Int, quality: PhotoQuality): String {
        val longEdge = if (quality == PhotoQuality.MAX) 2560 else 1536
        val shortEdge = if (width >= height) {
            ((longEdge * height.toFloat() / width) / 16f).roundToInt() * 16
        } else {
            ((longEdge * width.toFloat() / height) / 16f).roundToInt() * 16
        }.coerceIn(640, longEdge)

        return if (width >= height) "${longEdge}x$shortEdge" else "${shortEdge}x$longEdge"
    }
}
