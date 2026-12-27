package io.github.mooncam.app

import android.graphics.Bitmap
import io.github.mooncam.app.MoonImageDecoder as ImageDecoder
import androidx.exifinterface.media.ExifInterface
import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.roundToInt

/** Android decoder; call on a worker. Decode uses the original photo orientation/pixel contract. */
internal object MoonDirectorPackImages {
    data class Decoded(val info: MoonPackPhotoInfo, val bitmap: Bitmap)

    fun probe(asset: MoonDirectorTemplatePack.Asset): MoonPackPhotoInfo? =
        decode(asset, 64)?.let { result ->
            result.bitmap.recycle()
            result.info
        }

    fun decode(asset: MoonDirectorTemplatePack.Asset, target: Int): Decoded? = runCatching {
        val orientation = ExifInterface(asset.bytes.inputStream()).getAttributeInt(
            ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
        var measured: MoonPackPhotoInfo? = null
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(asset.bytes))) { decoder, header, _ ->
            val info = MoonPackPhotoInfo(header.size.width, header.size.height, header.mimeType,
                header.isAnimated, orientation == ExifInterface.ORIENTATION_NORMAL || orientation == ExifInterface.ORIENTATION_UNDEFINED)
            require(MoonPackPhotoRules.accepted(asset.path, info))
            measured = info
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setOnPartialImageListener { false }
            val factor = (target.coerceIn(64, 2048).toFloat() / max(info.width, info.height)).coerceAtMost(1f)
            decoder.setTargetSize((info.width * factor).roundToInt().coerceAtLeast(1),
                (info.height * factor).roundToInt().coerceAtLeast(1))
        }
        Decoded(checkNotNull(measured), bitmap)
    }.getOrNull()
}
