package io.github.mooncam.app

import android.content.ContentValues
import android.content.Context
import android.graphics.BlendMode
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import io.github.mooncam.app.MoonImageDecoder as ImageDecoder
import android.graphics.PixelFormat
import android.net.Uri
import android.provider.MediaStore
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Offline derivative export. Call from a worker; source is never written to. */
internal object MoonAi4kExport {
    sealed interface Result {
        data class Saved(val uri: Uri, val width: Int, val height: Int) : Result
        data object AlreadyAtLeast4k : Result
        data object FolderGrantMissing : Result
        data object Failed : Result
    }

    private val active = AtomicBoolean()
    private class AlreadyEnough : RuntimeException()

    fun export(context: Context, source: Uri): Result {
        if (source.scheme != "content" || !active.compareAndSet(false, true)) return Result.Failed
        val resolver = context.contentResolver
        val table = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        var staged: Uri? = null
        var bitmap: Bitmap? = null
        try {
            // 自定义文件夹授权失效要明说，不能混在通用「导出失败」里。
            if (MoonPhotoDestination.activeGrantMissing(context)) return Result.FolderGrantMissing
            val destination = MoonPhotoDestination.writePath(context, GalleryPaths.Kind.AI)
            lateinit var target: MoonAi4kGeometry.Dimensions
            val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, source)) { decoder, info, _ ->
                require(!info.isAnimated)
                target = MoonAi4kGeometry.target(info.size.width, info.size.height) ?: throw AlreadyEnough()
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_LOW_RAM
                decoder.setTargetSize(target.width, target.height)
                decoder.setPostProcessor { canvas ->
                    if (android.os.Build.VERSION.SDK_INT >= 29) canvas.drawColor(Color.WHITE, BlendMode.DST_OVER) else canvas.drawColor(Color.WHITE, android.graphics.PorterDuff.Mode.DST_OVER)
                    PixelFormat.OPAQUE
                }
            }
            bitmap = decoded
            check(decoded.width == target.width && decoded.height == target.height)
            val uri = checkNotNull(resolver.insert(table, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "MOONCAM_AI_4K_${UUID.randomUUID()}.jpg")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, destination)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
            staged = uri
            checkNotNull(resolver.openOutputStream(uri, "w")).use { output ->
                check(decoded.compress(Bitmap.CompressFormat.JPEG, 94, output))
            }
            val savedBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            checkNotNull(resolver.openInputStream(uri)).use { BitmapFactory.decodeStream(it, null, savedBounds) }
            check(savedBounds.outWidth == target.width && savedBounds.outHeight == target.height)
            check(resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }, null, null) == 1)
            staged = null
            return Result.Saved(uri, target.width, target.height)
        } catch (_: AlreadyEnough) {
            return Result.AlreadyAtLeast4k
        } catch (_: Exception) {
            return Result.Failed
        } catch (_: OutOfMemoryError) {
            return Result.Failed
        } finally {
            try {
                bitmap?.recycle()
                staged?.let { runCatching { resolver.delete(it, null, null) } }
            } finally {
                active.set(false)
            }
        }
    }
}

internal object MoonAi4kGeometry {
    const val LONG_EDGE = 3840
    data class Dimensions(val width: Int, val height: Int)

    fun target(width: Int, height: Int): Dimensions? {
        require(width > 0 && height > 0)
        val longest = maxOf(width, height)
        if (longest >= LONG_EDGE) return null
        fun scale(n: Int) = ((n.toLong() * LONG_EDGE + longest / 2L) / longest).toInt().coerceAtLeast(1)
        return Dimensions(scale(width), scale(height))
    }
}
