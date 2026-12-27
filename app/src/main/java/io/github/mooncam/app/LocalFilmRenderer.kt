package io.github.mooncam.app

import android.content.Context
import android.graphics.Bitmap
import io.github.mooncam.app.MoonImageDecoder as ImageDecoder
import android.net.Uri
import android.os.Build
import android.util.Log
import java.io.File

internal object LocalFilmRenderer {
    const val PREVIEW_EDGE = 760
    // Deliberately never allocate a full 200 MP bitmap (800 MB at ARGB_8888).
    const val OUTPUT_EDGE = 4096

    data class OutputSize(val width: Int, val height: Int)

    fun decode(
        context: Context, source: Uri, edge: Int, onOutputSize: ((OutputSize) -> Unit)? = null
    ): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, source)) { d, info, _ ->
            onOutputSize?.invoke(outputSize(info.size.width, info.size.height))
            val (w, h) = OriginalCaptureProfile.previewDimensions(info.size.width, info.size.height, edge)
            d.setTargetSize(w, h)
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            d.isMutableRequired = true
            d.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
        }.also { bitmap ->
            // An SDR base alone is not enough: Android 14+ may preserve the JPEG Ultra HDR gainmap.
            if (Build.VERSION.SDK_INT >= 34) bitmap.setGainmap(null)
        }

    private fun outputSize(width: Int, height: Int): OutputSize =
        OriginalCaptureProfile.previewDimensions(width, height, OUTPUT_EDGE).let { (w, h) -> OutputSize(w, h) }

    fun apply(bitmap: Bitmap, film: LocalFilmRecipe, strength: Int, seed: Int) {
        val width = bitmap.width
        val height = bitmap.height
        val row = IntArray(width)
        for (y in 0 until height) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            bitmap.getPixels(row, 0, width, 0, y, width, 1)
            film.renderRow(row, y, width, height, strength, seed)
            bitmap.setPixels(row, 0, width, 0, y, width, 1)
        }
    }

    fun save(context: Context, source: Uri, film: LocalFilmRecipe, strength: Int, dateImprint: String? = null, overwriteUri: Uri? = null): Uri {
        val tmp = File.createTempFile("film_", ".jpg", context.cacheDir)
        try {
            val bitmap = decode(context, source, OUTPUT_EDGE)
            try {
                apply(bitmap, film, strength, source.toString().hashCode())
                if (dateImprint != null) {
                    val scale = minOf(bitmap.width, bitmap.height).toFloat()
                    val ink = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        textAlign=android.graphics.Paint.Align.RIGHT
                        typeface=android.graphics.Typeface.create("monospace",android.graphics.Typeface.BOLD)
                        color=0xffffc077.toInt()
                        textSize=(scale*.035f).coerceAtLeast(8f)
                        setShadowLayer(scale*.004f,0f,1f,android.graphics.Color.BLACK)
                    }
                    android.graphics.Canvas(bitmap).drawText(dateImprint,bitmap.width-scale*.055f,
                        bitmap.height-scale*.055f,ink)
                }
                tmp.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 96, it)) }
            } finally {
                bitmap.recycle()
            }
            // 修图覆盖原图：写回原文件；授权失效/格式不支持回退另存（返回新 Uri，调用方据此提示）。
            val uri = overwriteUri?.let { target ->
                // EXIF 白名单从原图复制（拍摄参数保留、GPS 等剥离），需要原图临时副本。
                val exifSource = runCatching {
                    File.createTempFile("film_exif_", ".jpg", context.cacheDir).also { copy ->
                        context.contentResolver.openInputStream(source)?.use { input ->
                            copy.outputStream().use { input.copyTo(it) }
                        } ?: error("Cannot read original for EXIF")
                    }
                }.getOrNull()
                try {
                    runCatching {
                        GallerySaver.overwriteEditedFile(context, target, tmp, exifSource ?: tmp,
                            preserveSourceCaptureTime = true)
                    }.onFailure { Log.w("MoonLocalFilm", "Overwrite original failed, saving a copy instead", it) }
                        .getOrNull()
                } finally {
                    exifSource?.delete()
                }
            } ?: GallerySaver.saveFile(context, tmp, "MOONCAM_LOCAL_${java.util.UUID.randomUUID()}.jpg")
            // The image is already in MediaStore. A failed app index must not surface as a
            // failed image save and prompt the user to create another identical copy.
            runCatching {
                ImportLinkStore(context).apply {
                    if (uri != source) check(link(uri, source))
                    check(recordResult(uri, film.label, System.currentTimeMillis(), inputUri = source.toString()))
                }
            }.onFailure { Log.w("MoonLocalFilm", "Saved photo could not be indexed") }
            return uri
        } finally {
            tmp.delete()
        }
    }
}
