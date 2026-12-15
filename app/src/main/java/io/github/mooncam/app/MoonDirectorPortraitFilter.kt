package io.github.mooncam.app

/** Editorial casting of template cover assets, not a restriction on who may use a pose.
 * Unknown, imported, and multi-person covers stay in their existing categories.
 */
internal object MoonDirectorPortraitFilter {
    const val MEN = "@portrait-men"
    const val WOMEN = "@portrait-women"

    private val casting = mapOf(
        "stance-center" to MEN,
        "doka-full-sline" to WOMEN,
        "doka-full-crossleg" to WOMEN,
        "doka-full-wall" to MEN,
        "doka-full-walking" to MEN,
        "selfie-shoulder-return" to MEN,
        "pilot-cafe-cheek-rest" to MEN,
        "pilot-street-look-back" to WOMEN,
        "pilot-selfie-hat-brim" to WOMEN,
        "pilot-pedestrian-stride" to MEN,
        "selfie-table-overhead" to MEN,
        "doka-full-mirror" to MEN,
        "selfie-environment-space" to WOMEN,
        "selfie-angle-window" to WOMEN,
    )

    fun matches(tab: String, id: String, lane: Int, aligned: Boolean): Boolean =
        aligned && lane in 0..1 && casting[id] == tab
}
