package io.github.mooncam.app

import android.content.Context
import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File

/** Debug instrumentation only. No user photos, cameras, API calls, or persistent test rows. */
internal object MoonPhotoSaveQa {
    fun run(context: Context): String {
        val resolver = context.contentResolver
        val outputRows = mutableListOf<Uri>()
        val files = mutableListOf<File>()
        try {
            for ((width, height) in listOf(640 to 360, 360 to 640)) {
                val prefix = "MOONCAM_AI_QA_" + java.util.UUID.randomUUID()
                val source = File.createTempFile("moon-qa-source", ".jpg", context.cacheDir).also(files::add)
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(0xff745bab.toInt())
                    source.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it)) }
                } finally { bitmap.recycle() }
                val rejectedName = "${prefix}_rejected.jpg"
                val rejected = runCatching {
                    GallerySaver.saveEditedFile(context, source, rejectedName, source,
                        verifyBeforePublish = { uri ->
                            outputRows.add(uri)
                            MoonAiDirectOutput.verifySaved(resolver, uri, 3840)
                        })
                }
                check(rejected.isFailure && GallerySaver.findCompleted(context, rejectedName) == null)
                val outputName = "${prefix}_4k.jpg"
                val result = MoonAiDirectOutput.withSizedResult(context.cacheDir, source, 3840) { resized ->
                    GallerySaver.saveEditedFile(context, resized, outputName, source,
                        verifyBeforePublish = { uri ->
                            outputRows.add(uri)
                            MoonAiDirectOutput.verifySaved(resolver, uri, 3840)
                        })
                }
                check(ContentUris.parseId(checkNotNull(GallerySaver.findCompleted(context, outputName))) == ContentUris.parseId(result))
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                checkNotNull(resolver.openInputStream(result)).use { BitmapFactory.decodeStream(it, null, bounds) }
                val expected = if (width > height) 3840 to 2160 else 2160 to 3840
                check(bounds.outWidth == expected.first && bounds.outHeight == expected.second)
                val sourceBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(source.absolutePath, sourceBounds)
                check(sourceBounds.outWidth == width && sourceBounds.outHeight == height)
            }
            return "PASS MediaStore 4K 3840x2160 / 2160x3840, invalid row not published, source unchanged."
        } finally {
            outputRows.forEach { runCatching { resolver.delete(it, null, null) } }
            files.forEach { it.delete() }
        }
    }
}
