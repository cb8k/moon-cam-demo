package io.github.mooncam.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import io.github.mooncam.app.MoonImageDecoder as ImageDecoder
import android.net.Uri
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

/** Local, explicitly initiated hand-off. No provider credentials or network calls. */
internal class AgentHandoff(private val c: Context) {
    data class Draft(val source: Uri, val title: String, val category: PresetCategory?, val prompt: String, val time: Long, val project: Uri = source, val id: String = java.util.UUID.randomUUID().toString(), val presetId: String? = null)
    private val p = c.getSharedPreferences("moon_agent_handoff", Context.MODE_PRIVATE)

    fun remember(draft: Draft) {
        val recent = (listOf(draft) + recent()).distinctBy { it.id }.take(8)
        val array = org.json.JSONArray()
        recent.forEach { array.put(encode(it)) }
        check(p.edit().putString("last", encode(draft).toString())
            .putString("recent", array.toString()).commit())
    }

    fun forget(id: String) {
        val keep = recent().filterNot { it.id == id }
        val rows = org.json.JSONArray()
        keep.forEach { rows.put(encode(it)) }
        val edit = p.edit().putString("recent", rows.toString())
        keep.firstOrNull()?.let { edit.putString("last", encode(it).toString()) } ?: edit.remove("last")
        edit.apply()
    }

    fun last(): Draft? = runCatching { decode(JSONObject(p.getString("last", null) ?: return null)) }.getOrNull()
        ?.takeIf { System.currentTimeMillis() - it.time in 0..DRAFT_AGE }

    fun recent(): List<Draft> = runCatching {
        val rows = org.json.JSONArray(p.getString("recent", "[]"))
        (0 until minOf(rows.length(), 8)).mapNotNull { index ->
            rows.optJSONObject(index)?.let { item -> runCatching { decode(item) }.getOrNull() }
        }
    }.getOrDefault(emptyList()).filter { System.currentTimeMillis() - it.time in 0..DRAFT_AGE }

    fun forSource(source: Uri, recipe: GradeRecipe, presetId: String? = null) =
        Draft(source, recipe.title, recipe.category, recipe.promptForDelivery(), System.currentTimeMillis(), presetId = presetId)

    fun encode(draft: Draft) = JSONObject().put("uri", draft.source.toString())
        .put("title", draft.title).put("category", draft.category?.id)
        .put("prompt", draft.prompt).put("time", draft.time).put("project", draft.project.toString()).put("id", draft.id).put("presetId", draft.presetId)

    fun decode(row: JSONObject): Draft {
        val uri = Uri.parse(row.getString("uri"))
        check(uri.scheme == "content")
        val project = Uri.parse(row.optString("project", uri.toString())).takeIf { it.scheme == "content" } ?: uri
        return Draft(uri, row.optString("title"), PresetCategory.byId(row.optString("category")),
            row.optString("prompt"), row.getLong("time"), project, row.optString("id").ifBlank { "legacy-" + row.getLong("time") }, row.optString("presetId").ifBlank { null })
    }

    /** JPEG copy without location metadata; only the recipient the user selects receives a URI grant. */
    fun prepareShare(draft: Draft): Intent = prepareShareCopy(draft.source, draft.prompt)

    fun preparePhotoShare(source: Uri): Intent = prepareShareCopy(source, null)

    private fun prepareShareCopy(source: Uri, prompt: String?): Intent {
        val dir = File(c.cacheDir, "agent-share").apply { mkdirs() }
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > SHARE_AGE }?.forEach { it.delete() }
        val file = File.createTempFile("MoonCam_", ".jpg", dir)
        try {
            val bitmap = image(source, 2560)
            try {
                file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 94, it)) }
            } finally { bitmap.recycle() }
            val uri = FileProvider.getUriForFile(c, c.packageName + ".agent.share", file)
            return Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, uri)
                if (prompt != null) putExtra(Intent.EXTRA_TEXT, prompt)
                clipData = ClipData.newUri(c.contentResolver, "Moon 照片副本", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }

    fun exists(source: Uri): Boolean = runCatching {
        c.contentResolver.openInputStream(source)?.use { it.read() >= 0 } == true
    }.getOrDefault(false)

    /** Bound attacker-controlled input before parsing; write the exact image bytes, not a preview. */
    fun archive(input: Uri, draft: Draft): Uri {
        check(input.scheme == "content" && input != draft.source && input != draft.project && (exists(draft.project) || exists(draft.source)))
        val temp = File.createTempFile("agent_result_", ".bin", c.cacheDir)
        try {
            c.contentResolver.openInputStream(input)?.use { stream ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = stream.read(buffer)
                        if (n < 0) break
                        total += n
                        check(total <= MAX_BYTES)
                        output.write(buffer, 0, n)
                    }
                }
            } ?: error("Missing result")
            val imageHeader = ByteArray(8).also { b -> java.io.DataInputStream(temp.inputStream()).use { it.readFully(b) } }
            val png = imageHeader.contentEquals(byteArrayOf(-119,80,78,71,13,10,26,10))
            val jpg = imageHeader.size >= 3 && imageHeader[0] == 0xff.toByte() &&
                imageHeader[1] == 0xd8.toByte() && imageHeader[2] == 0xff.toByte()
            check(png || jpg) { "Unsupported image" }
            decodeImage(ImageDecoder.createSource(temp), 440).recycle()
            val result = GallerySaver.saveFile(c, temp, "MOONCAM_AI_AGENT_${UUID.randomUUID()}.${if (png) "png" else "jpg"}")
            try {
                check(ImportLinkStore(c).recordAgentResult(result, draft))
                RecipeCoverStore(c).first(draft.presetId, result)
            } catch (e: Exception) {
                runCatching { GallerySaver.delete(c, result) }
                throw e
            }
            return result
        } finally { temp.delete() }
    }

    private fun image(source: Uri, edge: Int) =
        decodeImage(ImageDecoder.createSource(c.contentResolver, source), edge)

    private fun decodeImage(source: ImageDecoder.Source, limit: Int) =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            val longest = maxOf(info.size.width, info.size.height)
            check(longest in 1..24000 && !info.isAnimated)
            if (longest > limit) {
                val scale = limit.toFloat() / longest
                decoder.setTargetSize((info.size.width * scale).roundToInt().coerceAtLeast(1),
                    (info.size.height * scale).roundToInt().coerceAtLeast(1))
            }
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }

    private companion object {
        const val SHARE_AGE = 24L * 60 * 60 * 1000
        const val DRAFT_AGE = 7L * SHARE_AGE
        const val MAX_BYTES = 32L * 1024 * 1024
    }
}
