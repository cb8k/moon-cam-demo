package io.github.mooncam.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import java.io.ByteArrayOutputStream

/** Opt-in only. A deliberate `指定文案：…` line is data, not model-rendered text. */
internal object MoonExactTypography {
    private val field = Regex("(?m)^\\s*(?:【指定文案】|指定文案)\\s*[:：]\\s*([^\\r\\n]{1,140})$")
    private val prohibit = Regex("(明确无字|不要文字|禁止添加文字|不添加文字)")

    fun extract(direction: String): String? {
        val matching = field.findAll(direction).toList()
        if (matching.size != 1 || prohibit.containsMatchIn(direction)) return null
        var content = matching[0].groupValues[1].trim()
        if (content.startsWith("「") && content.endsWith("」")) content = content.substring(1, content.length - 1)
        if (content.isBlank() || content in setOf("[指定文案]", "无", "留空") ||
            content.any { it.isISOControl() } || content.codePointCount(0, content.length) > 64) return null
        return content
    }

    fun forBackground(base: String, specification: String, copy: String): String {
        val found = field.find(specification)?.value
        val withoutCopy = (if (found == null) base else base.replace(found, "")).replace(copy, "[本机排字]")
        // The cover/artwork is produced with a clean caption area, never by asking the model to spell the text.
        return withoutCopy + "\n\n【此单优先输出无新字底图】底部约 20% 预留安静、低细节的排字区。不要代排指定标题，不要用随机文字、占位符或水印填补。文字将在本机添加。"
    }

    fun render(jpeg: ByteArray, copy: String): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        require(bounds.outWidth > 0 && bounds.outHeight > 0 && bounds.outWidth.toLong() * bounds.outHeight < 20_000_000L) {
            "图片尺寸不适合本机排字"
        }
        val original = requireNotNull(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)) { "无法读取成片" }
        val mutable = try {
            requireNotNull(original.copy(Bitmap.Config.ARGB_8888, true)) { "无法打开排字图层" }
        } finally { original.recycle() }
        try {
            val w = mutable.width
            val h = mutable.height
            val pad = (w * .07f).toInt().coerceAtLeast(1)
            val usable = (w - pad * 2).coerceAtLeast(1)
            val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                typeface = Typeface.create("sans-serif", Typeface.BOLD)
                textSize = (w * .055f).coerceAtLeast(5f)
                setShadowLayer(w * .004f, 0f, w * .003f, Color.BLACK)
            }
            fun layout() = StaticLayout.Builder.obtain(copy, 0, copy.length, paint, usable)
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(true).build()
            var lines = layout()
            repeat(14) {
                if (lines.height > h * .16f || lines.lineCount > 3) {
                    paint.textSize *= .90f
                    lines = layout()
                }
            }
            check(lines.height <= h * .20f && lines.lineCount <= 3) { "文案太长，不能在成片底部清楚排版" }
            val canvas = Canvas(mutable)
            canvas.translate(pad.toFloat(), (h - lines.height - h * .055f).coerceAtLeast(0f))
            lines.draw(canvas)
            return ByteArrayOutputStream().use { out ->
                check(mutable.compress(Bitmap.CompressFormat.JPEG, 96, out))
                out.toByteArray()
            }
        } finally { mutable.recycle() }
    }
}
