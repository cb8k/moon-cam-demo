package io.github.mooncam.app

import kotlin.math.roundToInt

/** Original looks. Channel offsets are in 8-bit units; strength interpolates from source. */
internal enum class LocalFilmRecipe(
    val label: String, val note: String,
    val saturation: Float, val contrast: Float, val red: Float, val green: Float, val blue: Float,
    private val fade: Float, private val vignette: Float, private val grain: Float
) {
    CCD("冷调 CCD", "偏冷、青蓝阴影、轻颗粒", 0.88f, 1.12f, -4f, 1f, 10f, 3f, .15f, 4f),
    WARM("暖调胶片", "暖高光、柔黑位、细颗粒", .83f, 1.04f, 10f, 3f, -8f, 6f, .14f, 6f),
    DISPOSABLE("一次性相机", "暖偏色、硬对比、轻暗角", .96f, 1.21f, 8f, 2f, -5f, 2f, .23f, 8f),
    INSTANT("奶油拍立得", "柔反差、奶白与淡暖色", .73f, .88f, 7f, 4f, 0f, 10f, .10f, 4f),
    DAY_SCENE("晴日风景", "清透青绿、冷蓝天空、保留暖光", 1.14f, 1.08f, -3f, 4f, 5f, 1f, .055f, 1f),
    NIGHT_SCENE("夜色街景", "青紫暗部、突出暖灯、轻微暗角", 1.08f, 1.05f, 4f, -3f, 10f, 2f, .12f, 4f),
    CINE8("8mm 琥珀影", "低饱和、琥珀高光、浓暗角和粗颗粒", .69f, 1.18f, 13f, 2f, -14f, 4f, .27f, 13f),
    MONO("黑白银盐", "中性黑白、清晰灰阶、银盐颗粒", 0f, 1.13f, 0f, 0f, 0f, 3f, .17f, 8f);

    fun renderRow(pixels: IntArray, y: Int, width: Int, height: Int, strength: Int, seed: Int) {
        val amount = strength.coerceIn(0, 100) / 100f
        if (amount == 0f) return
        val yy = (y + .5f) / height * 2 - 1
        for (x in 0 until width) {
            val px = pixels[x]
            val r = px shr 16 and 255
            val g = px shr 8 and 255
            val b = px and 255
            val luma = .2126f * r + .7152f * g + .0722f * b
            val xx = (x + .5f) / width * 2 - 1
            val falloff = ((xx * xx + yy * yy - .35f) / 1.65f).coerceIn(0f, 1f)
            var hash = seed xor ((x * 73856093) + y * 19349663)
            hash = (hash xor (hash ushr 16)) * 0x45d9f3b
            val noise = (((hash ushr 8) and 255) / 127.5f - 1f) * grain
            fun channel(value: Int, bias: Float): Int {
                val mixed = luma + (value - luma) * saturation
                val grade = ((mixed - 128) * contrast + 128 + bias + fade + noise) * (1f - falloff * vignette)
                return (value + (grade - value) * amount).roundToInt().coerceIn(0, 255)
            }
            pixels[x] = (px and 0xff000000.toInt()) or
                (channel(r, red) shl 16) or (channel(g, green) shl 8) or channel(b, blue)
        }
    }
}
