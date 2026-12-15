package io.github.mooncam.app

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.Formatter
import androidx.exifinterface.media.ExifInterface
import java.text.NumberFormat
import kotlin.math.roundToInt

internal object MoonPhotoParameters {
    private const val MAX_HEADER_BYTES = 2 * 1024 * 1024

    fun read(context: Context, uri: Uri): String {
        val resolver = context.contentResolver
        val header = runCatching {
            resolver.openInputStream(uri)?.use { stream ->
                val buffer = ByteArray(MAX_HEADER_BYTES)
                var size = 0
                while (size < buffer.size) {
                    val count = stream.read(buffer, size, buffer.size - size)
                    if (count <= 0) break
                    size += count
                }
                if (size == buffer.size) buffer else buffer.copyOf(size)
            }
        }.getOrNull()
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        if (header != null && header.isNotEmpty()) runCatching { BitmapFactory.decodeByteArray(header, 0, header.size, options) }
        val exif = header?.let { runCatching { ExifInterface(it.inputStream()) }.getOrNull() }
        val orientation = exif?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
        val swap = orientation != null && orientation in 5..8
        val size = runCatching { resolver.openAssetFileDescriptor(uri, "r")?.use { it.length.takeIf { value -> value > 0L } } }.getOrNull()
            ?: runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
                    if (it.moveToFirst() && !it.isNull(0)) it.getLong(0).takeIf { value -> value > 0L } else null
                }
            }.getOrNull()
        val mime = options.outMimeType ?: runCatching { resolver.getType(uri) }.getOrNull()
        val number = NumberFormat.getNumberInstance(context.resources.configuration.locales[0]).apply { maximumFractionDigits = 3 }
        fun decimal(tag: String) = exif?.getAttributeDouble(tag, Double.NaN)?.takeIf { it.isFinite() && it > 0 }
        val fields = buildList {
            if (options.outWidth > 0 && options.outHeight > 0) {
                val width = if (swap) options.outHeight else options.outWidth
                val height = if (swap) options.outWidth else options.outHeight
                add(context.getString(R.string.moon_photo_param_dimensions, width, height))
            }
            mime?.takeIf { it.startsWith("image/") }?.let {
                add(context.getString(R.string.moon_photo_param_format, it.substringAfter('/').uppercase(java.util.Locale.ROOT)))
            }
            size?.let { add(context.getString(R.string.moon_photo_param_size, Formatter.formatFileSize(context, it))) }
            decimal(ExifInterface.TAG_EXPOSURE_TIME)?.let { seconds ->
                val value = if (seconds < 1 && 1.0 / seconds <= Int.MAX_VALUE) "1/" + (1 / seconds).roundToInt() else number.format(seconds)
                add(context.getString(R.string.moon_photo_param_shutter, value))
            }
            exif?.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0)?.takeIf { it > 0 }?.let {
                add(context.getString(R.string.moon_photo_param_iso, it))
            }
            decimal(ExifInterface.TAG_F_NUMBER)?.let { add(context.getString(R.string.moon_photo_param_aperture, number.format(it))) }
            decimal(ExifInterface.TAG_FOCAL_LENGTH)?.let { add(context.getString(R.string.moon_photo_param_focal, number.format(it))) }
            exif?.getAttribute(ExifInterface.TAG_LENS_MODEL)?.trim()?.takeIf { it.isNotEmpty() && it.length <= 96 && it.none(Char::isISOControl) }
                ?.let { add(context.getString(R.string.moon_photo_param_lens, it)) }
            exif?.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.takeIf { it.matches(Regex("[0-9]{4}:[0-9]{2}:[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}")) }
                ?.let { add(context.getString(R.string.moon_photo_param_date, it)) }
        }
        return fields.ifEmpty { listOf(context.getString(R.string.moon_photo_param_empty)) }.joinToString("\n")
    }
}
