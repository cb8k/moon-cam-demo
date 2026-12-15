package io.github.mooncam.app

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Bitmap
import android.os.Bundle
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Optional device-only probe; the product APK neither contains nor starts this. */
class MoonPhotoPackDecodeProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val report = Bundle()
        val directory = Files.createTempDirectory(targetContext.cacheDir.toPath(), "moon-photo-pack-probe").toFile()
        try {
            val store = MoonDirectorStaticPackStore(File(directory, "dry-run-packs"))
            fun sample(w: Int, h: Int, format: Bitmap.CompressFormat): ByteArray {
                val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                return try {
                    bitmap.eraseColor(0xff8096a8.toInt())
                    ByteArrayOutputStream().also { check(bitmap.compress(format, 85, it)) }.toByteArray()
                } finally { bitmap.recycle() }
            }
            fun archive(id: String, assetName: String, image: ByteArray): MoonDirectorStaticPackStore.Preview {
                val sha = MessageDigest.getInstance("SHA-256").digest(image)
                    .joinToString("") { "%02x".format(it.toInt() and 255) }
                val manifest = """{"schema":1,"packId":"$id","version":1,"assets":{"$assetName":"$sha"},"templates":[
                    {"id":"probe","version":1,"title":"QA preview","category":"QA","hint":"QA","people":0,
                    "source":"Generated test input","license":"CC0","aspect":"3:4","reference":"$assetName",
                    "guides":[[[0,0],[1,1]]]}]}"""
                val zip = ByteArrayOutputStream().also { ba ->
                    ZipOutputStream(ba).use { out ->
                        fun write(name:String, bytes:ByteArray) {
                            out.putNextEntry(ZipEntry(name)); out.write(bytes); out.closeEntry()
                        }
                        write("manifest.json", manifest.toByteArray())
                        write(assetName, image)
                    }
                }.toByteArray()
                return MoonDirectorStaticPackStore.inspect(zip.inputStream())
            }

            val good = archive("device-ok", "assets/ref.png", sample(360,480,Bitmap.CompressFormat.PNG))
            check(store.install(good, MoonDirectorPackImages::probe) == MoonDirectorStaticPackStore.Result.INSTALLED)
            val data = checkNotNull(store.reference("pack:device-ok:probe"))
            val decoded = checkNotNull(MoonDirectorPackImages.decode(data, 160))
            try {
                check(decoded.info.width == 360 && decoded.info.height == 480)
                check(decoded.bitmap.width == 120 && decoded.bitmap.height == 160)
            } finally { decoded.bitmap.recycle() }

            val wrong = archive("device-wrong", "assets/ref.png", sample(480,360,Bitmap.CompressFormat.PNG))
            check(store.install(wrong, MoonDirectorPackImages::probe) == MoonDirectorStaticPackStore.Result.PHOTOS_UNSUPPORTED)
            val jpeg = File(directory, "rotate.jpg").apply { writeBytes(sample(360,480,Bitmap.CompressFormat.JPEG)) }
            ExifInterface(jpeg).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }
            val rotated = archive("device-rotated", "assets/ref.jpg", jpeg.readBytes())
            check(store.install(rotated, MoonDirectorPackImages::probe) == MoonDirectorStaticPackStore.Result.PHOTOS_UNSUPPORTED)
            check(store.guides().size == 1)
            report.putString("stream", "PASS: Android sampled canonical photo, wrong aspect and rotated EXIF rejected with one intact install.")
            finish(Activity.RESULT_OK, report)
        } catch (e: Throwable) {
            report.putString("stream", "FAIL: ${e.javaClass.simpleName}: ${e.message}")
            finish(Activity.RESULT_CANCELED, report)
        } finally {
            directory.deleteRecursively()
        }
    }
}
