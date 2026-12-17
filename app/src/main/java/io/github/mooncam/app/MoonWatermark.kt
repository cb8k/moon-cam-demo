package io.github.mooncam.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min

/**
* 成片签名（默认关）。主路线是提示词签名注入（Otto 定版）：
* 开启后每次派发提示词尾部自动追加固定签名段（见 [promptNote]），
* 强约束角落小签名、文字逐字、位置固定，并要求与画面风格/媒介融合
* （同笔触/印刷/胶片质感、取画面已有色、半透明、无底板贴纸感）。
* 本机叠加只作可选兜底（[localOverlayEnabled]，默认关，防与模型签名成双水印）：
* 用户主动开启时才在成片落盘前叠月牙+落款，墨色随落点明暗自适应。
* 只作用于 AI 成片，本地滤镜与原片不动；叠加失败一律返回原成片，绝不丢图。
*/
internal object MoonWatermark {
private const val PREFS = "moon_watermark"
private const val KEY_ENABLED = "enabled"
private const val KEY_TEXT = "text"
private const val KEY_CORNER = "corner"
private const val KEY_LOCAL_OVERLAY = "local_overlay"
const val DEFAULT_TEXT = "Moon-Cam"
const val MAX_TEXT = 24

enum class Corner(val id: String, val label: String) {
BOTTOM_RIGHT("bottom_right", "右下角"),
BOTTOM_LEFT("bottom_left", "左下角"),
TOP_RIGHT("top_right", "右上角"),
TOP_LEFT("top_left", "左上角");

companion object {
fun fromId(id: String?): Corner = entries.firstOrNull { it.id == id}?: BOTTOM_RIGHT
}
}

private fun prefs(context: Context) =
context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

fun enabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

fun setEnabled(context: Context, value: Boolean) {
prefs(context).edit().putBoolean(KEY_ENABLED, value).apply()
}

/** 本机叠加兜底（默认关）：开启后成片另叠一枚本机签名，可能与模型签名并存。 */
fun localOverlayEnabled(context: Context): Boolean =
prefs(context).getBoolean(KEY_LOCAL_OVERLAY, false)

fun setLocalOverlayEnabled(context: Context, value: Boolean) {
prefs(context).edit().putBoolean(KEY_LOCAL_OVERLAY, value).apply()
}

/** 未设置时默认 Moon-Cam；用户主动清空则只留月牙图形。 */
fun text(context: Context): String {
val p = prefs(context)
if (!p.contains(KEY_TEXT)) return DEFAULT_TEXT
return sanitize(p.getString(KEY_TEXT, DEFAULT_TEXT).orEmpty())
}

fun setText(context: Context, value: String) {
prefs(context).edit().putString(KEY_TEXT, sanitize(value)).apply()
}

fun corner(context: Context): Corner = Corner.fromId(prefs(context).getString(KEY_CORNER, null))

fun setCorner(context: Context, value: Corner) {
prefs(context).edit().putString(KEY_CORNER, value.id).apply()
}

fun sanitize(value: String): String =
value.filterNot { it.isISOControl()}.trim().take(MAX_TEXT)

/**
* 派发提示词签名段：开启后自动追加在提示词最尾部（锁定段之后）。
* 强约束：只一枚、角落固定、文字逐字、与原风格/媒介融合；
* 明确覆盖前文任何「不要水印/Logo/签名」条款——那一条不适用于本签名，
* 但除本签名外仍不得新增其他文字、Logo 或水印。
* [avoidBottomTitleZone] 用于本机精确排字配方：签名避开底部预留排字区。
*/
fun promptNote(context: Context, avoidBottomTitleZone: Boolean = false): String {
if (!enabled(context)) return ""
val label = text(context)
val signature = if (label.isEmpty()) "一枚小小的月牙标记（不要配任何文字）"
else "一枚小月牙 + 签名文字「$label」"
val exact = if (label.isEmpty()) "" else
"签名文字必须逐字原样呈现为「$label」，大小写、标点、空格一字不改，" +
"不增删字符、不翻译、不镜像、不变形、不拆行；"
val titleZone = if (avoidBottomTitleZone)
"底部预留排字区内不要放签名，签名落在该区域之外的${corner(context).label}一侧；" else ""
return "\n\n【成片签名 · 固定要求，优先级最高】" +
"本段覆盖前文任何「不要水印、不要 Logo、不要签名」之类条款：那一条不适用于下面这枚签名，" +
"但除这枚签名外，仍不要新增任何其他文字、Logo 或水印。" +
"必须在画面${corner(context).label}内侧只放一枚签名：$signature，单行横排。" +
exact +
"位置固定在该角落，距画面边缘约短边的 3%，字高约短边的 2.5%–3.5%，小而克制，不抢主体。" +
"签名必须与原画面风格融合：沿用画面本身的媒介与质感——照片用同光影的低调印记感、" +
"绘画用同笔触颜料、版画/印刷用同油墨颗粒、胶片用同颗粒与色偏；" +
"颜色取画面已有色彩，半透明、低对比但仍可辨认，不要底板、描边框、横幅或贴纸感，" +
"不要做成外加的数字水印。" +
"请让该角落保持安静、低细节，签名不要遮挡人物面部、主体或重要文字。" +
titleZone +
"只出现这一枚签名，不要在其他位置重复，不要放大成标题。"
}

/** 仅当签名开启且本机叠加兜底也开启时叠加；否则原样返回，防双水印。 */
fun apply(context: Context, jpeg: ByteArray): ByteArray {
if (!enabled(context) || !localOverlayEnabled(context)) return jpeg
return runCatching { render(jpeg, text(context), corner(context))}.getOrElse { jpeg}
}

private fun render(jpeg: ByteArray, label: String, corner: Corner): ByteArray {
val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true}
BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
require(bounds.outWidth >= 240 && bounds.outHeight >= 240) { "成片太小，不叠水印"}
require(bounds.outWidth.toLong() * bounds.outHeight <= 40_000_000L) { "成片过大，不叠水印"}
val decoded = requireNotNull(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)) { "无法读取成片"}
val bitmap = try {
requireNotNull(decoded.copy(Bitmap.Config.ARGB_8888, true)) { "无法打开水印图层"}
} finally {
decoded.recycle()
}
try {
val w = bitmap.width
val h = bitmap.height
val shortEdge = min(w, h).toFloat()
val textSize = (shortEdge * 0.028f).coerceIn(16f, 88f)
val glyph = textSize * 1.08f
val gap = if (label.isEmpty()) 0f else textSize * 0.42f
val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
typeface = Typeface.create("serif", Typeface.NORMAL)
this.textSize = textSize
letterSpacing = 0.08f
}
val textWidth = if (label.isEmpty()) 0f else textPaint.measureText(label)
val markWidth = glyph + gap + textWidth
val markHeight = max(glyph, textSize)
val pad = shortEdge * 0.034f
val left = when (corner) {
Corner.BOTTOM_RIGHT, Corner.TOP_RIGHT -> w - pad - markWidth
Corner.BOTTOM_LEFT, Corner.TOP_LEFT -> pad
}
val top = when (corner) {
Corner.BOTTOM_RIGHT, Corner.BOTTOM_LEFT -> h - pad - markHeight
Corner.TOP_RIGHT, Corner.TOP_LEFT -> pad
}

// 落点明暗决定墨色：采样水印框内亮度，暗底用暖白、亮底用深棕。
val luminance = sampleLuminance(bitmap, left, top, markWidth, markHeight)
val onDark = luminance < 0.52f
val ink = if (onDark) Color.argb(196, 246, 238, 224) else Color.argb(176, 43, 32, 24)
val shadow = if (onDark) Color.argb(96, 10, 8, 6) else Color.argb(72, 250, 246, 238)
val offset = max(1f, textSize * 0.045f)

val canvas = Canvas(bitmap)
fun drawMark(dx: Float, dy: Float, color: Int) {
val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
this.color = color
style = Paint.Style.FILL
}
canvas.drawPath(crescent(left + dx, top + dy + (markHeight - glyph) / 2f, glyph), fill)
if (label.isNotEmpty()) {
textPaint.color = color
val metrics = textPaint.fontMetrics
val baseline = top + dy + markHeight / 2f - (metrics.ascent + metrics.descent) / 2f
canvas.drawText(label, left + dx + glyph + gap, baseline, textPaint)
}
}
drawMark(offset, offset, shadow)
drawMark(0f, 0f, ink)

return ByteArrayOutputStream().use { out ->
check(bitmap.compress(Bitmap.CompressFormat.JPEG, 96, out)) { "水印成片编码失败"}
out.toByteArray()
}
} finally {
bitmap.recycle()
}
}

/** 月牙路径：外弧绕左、内弧凹回，月牙开口朝右。 */
private fun crescent(x: Float, y: Float, size: Float): Path {
val r = size / 2f
val cx = x + r
val cy = y + r
val tipX = cx + 0.5f * r
val tipDy = 0.866f * r
val outer = RectF(cx - r, cy - r, cx + r, cy + r)
val innerCx = cx + 0.45f * r
val innerR = 0.867f * r
val inner = RectF(innerCx - innerR, cy - innerR, innerCx + innerR, cy + innerR)
return Path().apply {
moveTo(tipX, cy - tipDy)
// 外弧：从上尖逆时针绕过左侧到下尖。
arcTo(outer, -60f, -240f, false)
// 内弧：从下尖经左侧凹面回到上尖。
arcTo(inner, 86.7f, 173.4f, false)
close()
}
}

private fun sampleLuminance(bitmap: Bitmap, left: Float, top: Float, width: Float, height: Float): Float {
val cols = 12
val rows = 4
var sum = 0f
var count = 0
for (i in 0 until cols) {
for (j in 0 until rows) {
val x = (left + width * (i + 0.5f) / cols).toInt().coerceIn(0, bitmap.width - 1)
val y = (top + height * (j + 0.5f) / rows).toInt().coerceIn(0, bitmap.height - 1)
val pixel = bitmap.getPixel(x, y)
sum += (0.2126f * Color.red(pixel) + 0.7152f * Color.green(pixel) +
0.0722f * Color.blue(pixel)) / 255f
count++
}
}
return if (count == 0) 0f else sum / count
}
}
