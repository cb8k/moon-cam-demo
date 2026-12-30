package io.github.mooncam.app

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import io.github.mooncam.app.MoonImageDecoder as ImageDecoder
import android.net.Uri
import android.util.LruCache
import android.util.Size
import android.widget.ImageView
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Decode small, cancellable-by-view previews without blocking UI or CameraX work. */
internal class PhotoPreviewLoader(context: Context) {
    private val resolver = context.applicationContext.contentResolver
    private val thumbs = Executors.newFixedThreadPool(2)
    private val details = Executors.newFixedThreadPool(2) // 导入预览不再排在查看页大图解码后
    private val cache = object : LruCache<Key, Bitmap>(20 * 1024 * 1024) {
        override fun sizeOf(key: Key, value: Bitmap): Int = value.allocationByteCount
    }

    data class Key(val uri: Uri, val edge: Int, val thumbnail: Boolean, val topSquare: Boolean = false)
    private class Request(val key: Key, var listener: ((Boolean) -> Unit)?) {
        var loaded: Boolean? = null
        @Volatile var current = true
    }

    fun clear(view: ImageView) {
        (view.tag as? Request)?.current = false
        view.tag = null
        view.setImageDrawable(null)
    }

    fun show(view: ImageView, uri: Uri, edge: Int, thumbnail: Boolean, onResult: ((Boolean) -> Unit)? = null) {
        show(view, Key(uri, edge, thumbnail), onResult)
    }

    fun showRecipeCover(view: ImageView, uri: Uri, edge: Int, onResult: (Boolean) -> Unit) {
        clear(view)
        show(view, Key(uri, edge, thumbnail = true, topSquare = true), onResult)
    }

    fun invalidateRecipeCovers() {
        cache.snapshot().keys.filter { it.topSquare }.forEach { cache.remove(it) }
    }

    private fun show(view: ImageView, key: Key, onResult: ((Boolean) -> Unit)?) {
        val active = view.tag as? Request
        if (active?.key == key && active.loaded != false) {
            active.listener = onResult
            if (active.loaded == true) onResult?.invoke(true)
            return
        }
        clear(view)
        val request = Request(key, onResult)
        view.tag = request
        cache.get(key)?.let {
            view.setImageBitmap(it)
            request.loaded = true
            request.listener?.invoke(true)
            return
        }
        val executor = if (key.thumbnail) thumbs else details
        if (executor.isShutdown) return
        executor.execute {
            // 后台线程未捕获异常（含超大封面解码 OOM 这类 Error）会直接杀进程，
            // 必须在这里兜住 Throwable，失败只回退占位图。
            try {
                if (!request.current) return@execute
                val bitmap = cache.get(key) ?: decode(key)?.also { cache.put(key, it) }
                if (!request.current) return@execute
                view.post {
                    try {
                        if (view.tag === request) {
                            if (bitmap != null) view.setImageBitmap(bitmap)
                            request.loaded = bitmap != null
                            request.listener?.invoke(bitmap != null)
                        }
                    } catch (t: Throwable) { request.loaded = false }
                }
            } catch (t: Throwable) {
                request.loaded = false
                view.post { try { request.listener?.invoke(false) } catch (ignored: Throwable) {} }
            }
        }
    }

    private fun decode(key: Key): Bitmap? {
        if (key.thumbnail && !key.topSquare && key.uri.scheme == ContentResolver.SCHEME_CONTENT) {
            try { if (android.os.Build.VERSION.SDK_INT >= 29) resolver.loadThumbnail(key.uri, Size(key.edge, key.edge), null) else null }
                catch (t: Throwable) { null }?.let { return it }
        }
        return try {
            val source = if (key.uri.scheme == ContentResolver.SCHEME_FILE) {
                ImageDecoder.createSource(File(requireNotNull(key.uri.path)))
            } else ImageDecoder.createSource(resolver, key.uri)
            ImageDecoder.decodeBitmap(source) { decoder, image, _ ->
                val longest = maxOf(image.size.width, image.size.height)
                if (longest > key.edge) {
                    val ratio = key.edge.toFloat() / longest
                    decoder.setTargetSize(
                        (image.size.width * ratio).roundToInt().coerceAtLeast(1),
                        (image.size.height * ratio).roundToInt().coerceAtLeast(1)
                    )
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }.let { bmp ->
                if (!key.topSquare) bmp else {
                    val edge = minOf(bmp.width, bmp.height)
                    Bitmap.createBitmap(bmp, (bmp.width - edge) / 2, 0, edge, edge).also {
                        if (it !== bmp) bmp.recycle()
                    }
                }
            }
        } catch (t: Throwable) { null }
    }

    fun close() {
        thumbs.shutdownNow()
        details.shutdownNow()
        cache.evictAll()
    }
}
