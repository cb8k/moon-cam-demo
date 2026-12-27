package io.github.mooncam.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import io.github.mooncam.app.MoonImageDecoder as ImageDecoder
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Local-only Moon Director photo references. The incoming Uri is read once through the
 * system picker grant. Only a bounded, metadata-free thumbnail and its index are kept.
 * Run I/O methods off the UI thread. This never needs the network or media-list permission.
 */
class MoonDirectorReferenceStore(context: Context) {
    private val app = context.applicationContext
    private val directory by lazy { File(app.noBackupFilesDir, "moon_director_references") }

    data class Reference(
        val id: String,
        val title: String,
        val width: Int,
        val height: Int,
        val addedAtMillis: Long,
    ) {
        /** No landmark detector is implied: this creates static alignment and crop guides. */
        fun asTemplate(): MoonDirectorTemplate {
            val lines = if (width > height) {
                listOf(
                    stroke(.05f, 1f / 3f, .95f, 1f / 3f),
                    stroke(.05f, 2f / 3f, .95f, 2f / 3f),
                    stroke(.5f, .06f, .5f, .94f),
                )
            } else {
                listOf(
                    stroke(1f / 3f, .06f, 1f / 3f, .94f),
                    stroke(2f / 3f, .06f, 2f / 3f, .94f),
                    stroke(.06f, .5f, .94f, .5f),
                )
            }
            return MoonDirectorTemplate(
                id = id,
                title = title,
                category = "自定义",
                hint = "对照参考图调整画面",
                guides = lines,
            )
        }

        private fun stroke(x0: Float, y0: Float, x1: Float, y1: Float) =
            DirectorStroke(listOf(DirectorPoint(x0, y0), DirectorPoint(x1, y1)))
    }

    fun list(): List<Reference> = synchronized(LOCK) { listUnlocked() }

    fun find(id: String?): Reference? = synchronized(LOCK) {
        pathFor(id)?.let(::readReference)
    }

    fun loadBitmap(id: String?): Bitmap? = synchronized(LOCK) {
        val folder = pathFor(id) ?: return@synchronized null
        if (readReference(folder) == null) return@synchronized null
        BitmapFactory.decodeFile(File(folder, PHOTO).absolutePath)
    }

    internal data class Preview(val reference: Reference, val bitmap: Bitmap)

    /** Decode at most twice the requested longest edge without touching the original import. */
    internal fun loadPreview(id: String, targetSide: Int): Preview? = synchronized(LOCK) {
        val folder = pathFor(id) ?: return@synchronized null
        val reference = readReference(folder) ?: return@synchronized null
        val longest = max(reference.width, reference.height)
        val target = targetSide.coerceIn(64, MAX_SIDE)
        var sample = 1
        while (longest / (sample * 2) >= target) sample *= 2
        BitmapFactory.decodeFile(File(folder, PHOTO).absolutePath,
            BitmapFactory.Options().apply { inSampleSize = sample })?.let { Preview(reference, it) }
    }

    fun remove(id: String): Boolean = synchronized(LOCK) {
        val folder = pathFor(id) ?: return@synchronized false
        if (readReference(folder) == null) return@synchronized false
        // Atomically hide the entry first so a partial deletion is never shown as a valid card.
        val trash = File(directory, ".discard-${java.util.UUID.randomUUID()}")
        if (!folder.renameTo(trash)) return@synchronized false
        trash.deleteRecursively()
        true
    }

    fun importImage(uri: Uri, customTitle: String? = null): Reference? {
        // The provider is only the caller-supplied SAF URI, not a filesystem or network URL.
        if (uri.scheme != "content") return null
        if (!directory.isDirectory && !directory.mkdirs()) return null
        cleanupStaleWork()
        val pending = File(directory, ".import-${java.util.UUID.randomUUID()}")
        if (!pending.mkdir()) return null
        return try {
            val incoming = File(pending, "source")
            val digest = MessageDigest.getInstance("SHA-256")
            val reader = app.contentResolver.openInputStream(uri) ?: return null
            var bytes = 0L
            reader.use { input ->
                incoming.outputStream().buffered().use { out ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) throw java.io.IOException("Empty provider read")
                        bytes += read
                        if (bytes > MAX_INPUT_BYTES) throw java.io.IOException("Reference too large")
                        digest.update(buffer, 0, read)
                        out.write(buffer, 0, read)
                    }
                }
            }
            if (bytes == 0L) return null
            val id = "reference-" + digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
            val target = File(directory, id)
            synchronized(LOCK) {
                readReference(target)?.let { return it }
                if (target.exists() || listUnlocked().size >= MAX_REFERENCES) return null
            }

            val image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(incoming)) { decoder, info, _ ->
                val w = info.size.width
                val h = info.size.height
                if (w <= 0 || h <= 0 || w > MAX_SOURCE_SIDE || h > MAX_SOURCE_SIDE ||
                    w.toLong() * h > MAX_SOURCE_PIXELS || info.isAnimated) {
                    throw IllegalArgumentException("Unsupported reference dimensions or animation")
                }
                val scale = minOf(1.0, MAX_SIDE.toDouble() / max(w, h))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                if (scale < 1.0) decoder.setTargetSize(
                    (w * scale).roundToInt().coerceAtLeast(1),
                    (h * scale).roundToInt().coerceAtLeast(1),
                )
            }
            val reference = try {
                val photoFile = File(pending, PHOTO)
                FileOutputStream(photoFile).use { out ->
                    if (!image.compress(Bitmap.CompressFormat.JPEG, 84, out)) {
                        throw java.io.IOException("Could not encode reference")
                    }
                    out.fd.sync()
                }
                if (photoFile.length() !in 1..MAX_PHOTO_BYTES) return null
                val suppliedTitle = sanitize(customTitle)
                val title = suppliedTitle.ifEmpty { sanitize(displayName(uri).substringBeforeLast('.')) }
                Reference(id, title.ifEmpty { "构图参考" }, image.width, image.height, System.currentTimeMillis())
            } finally {
                image.recycle()
            }
            // Do not retain provider bytes or source URI; the normalized JPEG has no EXIF.
            if (!incoming.delete()) return null
            val index = JSONObject()
                .put("schema", 1)
                .put("title", reference.title)
                .put("width", reference.width)
                .put("height", reference.height)
                .put("addedAt", reference.addedAtMillis)
                .toString()
            FileOutputStream(File(pending, INDEX)).use {
                it.write(index.toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            synchronized(LOCK) {
                readReference(target)?.let { return it }
                if (target.exists() || listUnlocked().size >= MAX_REFERENCES || !pending.renameTo(target)) return null
                reference
            }
        } catch (_: java.io.IOException) {
            null
        } catch (_: RuntimeException) {
            null
        } finally {
            pending.deleteRecursively()
        }
    }

    private fun listUnlocked(): List<Reference> =
        directory.listFiles()?.asSequence()
            ?.filter { ID.matches(it.name) }
            ?.mapNotNull(::readReference)
            ?.sortedByDescending(Reference::addedAtMillis)
            ?.toList()
            .orEmpty()

    private fun pathFor(id: String?): File? =
        id?.takeIf(ID::matches)?.let { File(directory, it) }

    private fun readReference(folder: File): Reference? {
        if (!folder.isDirectory || !ID.matches(folder.name)) return null
        val file = File(folder, INDEX)
        val photo = File(folder, PHOTO)
        if (file.length() !in 1..4096 || photo.length() !in 1..MAX_PHOTO_BYTES) return null
        return runCatching {
            val index = JSONObject(file.readText())
            if (index.getInt("schema") != 1) return@runCatching null
            val width = index.getInt("width")
            val height = index.getInt("height")
            if (width !in 1..MAX_SIDE || height !in 1..MAX_SIDE) return@runCatching null
            Reference(folder.name, sanitize(index.getString("title")).ifEmpty { "构图参考" },
                width, height, index.getLong("addedAt"))
        }.getOrNull()
    }

    private fun displayName(uri: Uri): String = runCatching {
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0).orEmpty() else ""
        }.orEmpty()
    }.getOrDefault("")

    private fun cleanupStaleWork() {
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1_000L
        directory.listFiles()?.forEach {
            if ((it.name.startsWith(".import-") || it.name.startsWith(".discard-")) &&
                it.lastModified() in 1 until cutoff) it.deleteRecursively()
        }
    }

    companion object {
        private val LOCK = Any()
        private val ID = Regex("reference-[a-f0-9]{64}")
        private const val PHOTO = "reference.jpg"
        private const val INDEX = "index.json"
        private const val MAX_REFERENCES = 24
        private const val MAX_INPUT_BYTES = 32L * 1024 * 1024
        private const val MAX_PHOTO_BYTES = 1L * 1024 * 1024
        private const val MAX_SOURCE_SIDE = 20_000
        private const val MAX_SOURCE_PIXELS = 120_000_000L
        private const val MAX_SIDE = 960

        internal fun isReferenceId(id: String) = ID.matches(id)

        internal fun sanitize(title: String?): String = title.orEmpty()
            .map { if (Character.isISOControl(it) || Character.getType(it) == Character.FORMAT.toInt()) ' ' else it }
            .joinToString("").trim().take(56).trim()
    }
}
