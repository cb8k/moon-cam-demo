package io.github.mooncam.app

/** UI-only material colors. Film recipes and the live CameraX buffer are never recolored. */
internal data class MoonRetroPalette(
    val day: Boolean,
    val ink: Int, val muted: Int, val accent: Int, val outline: Int, val panel: Int,
    val shellTop: Int, val shellMid: Int, val shellBottom: Int,
    val plateStart: Int, val plateEnd: Int, val selectedStart: Int, val selectedEnd: Int,
    val highlights: Int, val seam: Int, val record: Int,
) {
    fun shell(modelTone: Int) = intArrayOf(
        blend(shellTop, modelTone, if (day) 11 else 30),
        blend(shellMid, modelTone, if (day) 12 else 18),
        shellBottom
    )
    fun metal(modelTone: Int) = if (day) intArrayOf(
        highlights, blend(plateStart, modelTone, 12), plateEnd, plateStart
    ) else intArrayOf(highlights, blend(plateStart, modelTone, 35), plateEnd, plateStart)

    companion object {
        val Day = MoonRetroPalette(true,
            0xff302518.toInt(), 0xff574638.toInt(), 0xff593315.toInt(), 0xff8a735a.toInt(), 0xfff7eee1.toInt(),
            0xffdac6a5.toInt(), 0xffd3bb95.toInt(), 0xffbfa780.toInt(),
            0xfff0dfc5.toInt(), 0xffd8bf9a.toInt(), 0xffecd3a6.toInt(), 0xffdab77c.toInt(),
            0xfff7e9d2.toInt(), 0xff8d765b.toInt(), 0xff8d3026.toInt())
        val Night = MoonRetroPalette(false,
            0xffeee5d5.toInt(), 0xffc5b39f.toInt(), 0xffeeb66b.toInt(), 0xff7b6754.toInt(), 0xff322d29.toInt(),
            0xff302b28.toInt(), 0xff25211f.toInt(), 0xff1d1b19.toInt(),
            0xff413932.toInt(), 0xff26221f.toInt(), 0xff57452d.toInt(), 0xff32271d.toInt(),
            0xff60544b.toInt(), 0xff89735d.toInt(), 0xffff8a74.toInt())
        fun of(day: Boolean) = if (day) Day else Night
        private fun blend(base: Int, tint: Int, percent: Int): Int {
            fun channel(shift: Int) = (((base ushr shift) and 255) * (100 - percent) +
                ((tint ushr shift) and 255) * percent + 50) / 100
            return 0xff000000.toInt() or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
        }
    }
}
