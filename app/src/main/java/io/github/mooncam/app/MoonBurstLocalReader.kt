package io.github.mooncam.app

import android.content.ContentResolver
import io.github.mooncam.app.MoonImageDecoder as ImageDecoder
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import kotlin.math.roundToInt

/** Bounded, disk-read-only thumbnail sampling; no private pixels leave this device. */
internal object MoonBurstLocalReader {
    fun read(resolver: ContentResolver, uri: Uri): MoonBurstQuality.Frame? {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority != "media") return null
        return runCatching {
            val captureAt = resolver.openFileDescriptor(uri, "r")?.use { fd ->
                val exif = ExifInterface(fd.fileDescriptor)
                MoonBurstCaptureTime.parse(
                    exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL),
                    exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL),
                    exif.getAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL)
                )
            } ?: return null
            var width = 0
            var height = 0
            val preview = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { dec, header, _ ->
                width = header.size.width
                height = header.size.height
                require(header.mimeType == "image/jpeg" && width >= MoonBurstQuality.EDGE &&
                    height >= MoonBurstQuality.EDGE && width <= 18_000 && height <= 18_000 &&
                    width.toLong() * height <= 220_000_000L && maxOf(width, height) <= minOf(width, height) * 3)
                dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val scale = 288.0 / maxOf(width, height)
                dec.setTargetSize((width * scale).roundToInt(), (height * scale).roundToInt())
            }
            try {
                val edge = MoonBurstQuality.EDGE
                val pixels = IntArray(edge * edge)
                for (y in 0 until edge) for (x in 0 until edge) {
                    val xx = (x + 0.5) * preview.width / edge
                    val yy = (y + 0.5) * preview.height / edge
                    val c = preview.getPixel(xx.toInt().coerceAtMost(preview.width - 1), yy.toInt().coerceAtMost(preview.height - 1))
                    pixels[y * edge + x] = (54 * ((c shr 16) and 255) + 183 * ((c shr 8) and 255) + 19 * (c and 255)) shr 8
                }
                MoonBurstQuality.Frame(captureAt.epochMs, width, height, pixels, captureAt.offsetMinutes)
            } finally { preview.recycle() }
        }.getOrNull()
    }
}
