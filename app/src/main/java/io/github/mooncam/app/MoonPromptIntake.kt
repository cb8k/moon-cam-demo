package io.github.mooncam.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** Only explicit, bounded content is forwarded from the exported launcher. */
internal object MoonPromptIntake {
    private const val prefix = "io.github.mooncam.app.shortcut."
    private const val sharedText = "io.github.mooncam.app.prompt_text"
    const val MAX_TEXT = 12000

    enum class Route(val suffix: String) {
        PHOTO("PHOTO"), AI("AI"), WRITE("WRITE"), IMPORT("IMPORT"), SHARED("SHARED")
    }

    data class Incoming(val route: Route, val text: String? = null)
    data class Draft(val title: String, val text: String, val category: Int, val dirty: Boolean, val presetId: String? = null) {
        fun toBundle() = Bundle().apply {
            putString("title", title)
            putString("text", text)
            putInt("category", category)
            putBoolean("dirty", dirty)
            putString("preset_id", presetId)
        }
    }

    fun draft(bundle: Bundle?) = bundle?.let {
        Draft(it.getString("title").orEmpty(), it.getString("text").orEmpty(), it.getInt("category"), it.getBoolean("dirty"), it.getString("preset_id"))
    }

    fun launcher(intent: Intent): Incoming? {
        if (intent.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            // Deliberately do not read arbitrary shared URIs or coerce a URI into text.
            val text = runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() }.getOrNull()
            return Incoming(Route.SHARED, text?.takeIf { it.length <= MAX_TEXT })
        }
        val route = Route.entries.firstOrNull { it != Route.SHARED && prefix + it.suffix == intent.action }
        return route?.let { Incoming(it) }
    }

    fun forwarded(intent: Intent): Incoming? {
        val route = Route.entries.firstOrNull { prefix + it.suffix == intent.action } ?: return null
        return Incoming(route, if (route == Route.SHARED) intent.getStringExtra(sharedText) else null)
    }

    fun destination(context: Context, destination: Class<*>, incoming: Incoming?) =
        Intent(context, destination).apply {
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (incoming != null) {
                action = prefix + incoming.route.suffix
                incoming.text?.let { putExtra(sharedText, it) }
            }
        }

    fun checkedText(value: String?): String {
        val text = value.orEmpty().removePrefix("\uFEFF").trim()
        require(text.length in 1..MAX_TEXT && text.none { it.isISOControl() && it !in "\n\r\t" }) {
            "请选择 1–12000 字的纯文本提示词。"
        }
        return text
    }

    fun readText(input: InputStream): String {
        val limit = MAX_TEXT * 4 + 3
        val bytes = input.readNBytesCompat(limit + 1)
        require(bytes.size <= limit) { "提示词文件过大，最多 12000 字。" }
        val decoded = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        return checkedText(decoded)
    }

    private fun InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (out.size() < limit) {
            val n = read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (n < 0) break
            if (n == 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    fun titleFor(prompt: String, existing: Set<String>): String {
        val raw = prompt.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().filterNot(Char::isISOControl)
        var base = raw.trim().take(24).trimEnd()
        if (base.lastOrNull()?.isHighSurrogate() == true) base = base.dropLast(1)
        base = base.ifBlank { "我的提示词" }
        val names = existing.mapTo(hashSetOf()) { it.lowercase(java.util.Locale.ROOT) }
        if (base.lowercase(java.util.Locale.ROOT) !in names) return base
        return generateSequence(2) { it + 1 }.map { "$base $it" }.first {
            it.lowercase(java.util.Locale.ROOT) !in names
        }
    }
}
