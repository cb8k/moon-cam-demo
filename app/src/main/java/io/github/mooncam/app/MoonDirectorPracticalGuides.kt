package io.github.mooncam.app

/**
 * Practical director guides (1.3.7 redo).
 *
 * Otto's feedback: most old lines were unusable. The old overlay drew traced
 * contours of the reference photo (faces, bodies, food outlines, skeletons,
 * decorative diagonals) — in a live scene there is nothing to align them to,
 * and they covered the subject.
 *
 * Rule now: every built-in template gets at most two lines, and each line is
 * something the photographer can actually align in the viewfinder:
 *  - a subject box (where the person / plate / product should sit),
 *  - an eye line (heads / eyes on one level),
 *  - a horizon / floor / table line,
 *  - a negative-space boundary,
 *  - one direction line (road, gaze, instrument, building edge).
 * Coordinates follow the subject position in each reference photo, in the
 * same reference space the template already used (square / 3:4 / full frame),
 * so the lines still match the reference image without tracing it.
 */
internal object MoonDirectorPracticalGuides {
    private fun line(vararg xy: Float) =
        DirectorStroke(xy.asList().chunked(2).map { DirectorPoint(it[0], it[1]) })

    /** Subject placement box. */
    private fun box(l: Float, t: Float, r: Float, b: Float) =
        DirectorStroke(
            listOf(DirectorPoint(l, t), DirectorPoint(r, t), DirectorPoint(r, b), DirectorPoint(l, b)),
            closed = true,
        )

    /** Horizontal align line: eye level, horizon, floor, table edge. */
    private fun h(y: Float, x1: Float = .06f, x2: Float = .94f) = line(x1, y, x2, y)

    /** Vertical align line: centre axis, negative-space boundary. */
    private fun v(x: Float, y1: Float = .06f, y2: Float = .94f) = line(x, y1, x, y2)

    private val byId: Map<String, List<DirectorStroke>> = mapOf(
        // ---- 人像 / 他拍：站位框 + 眼线或地面线 ----
        "street-third" to listOf(box(.28f, .14f, .66f, .96f), h(.96f, .16f, .84f)),
        "moon_director_selfie_hand" to listOf(box(.24f, .12f, .76f, .78f), h(.32f, .24f, .76f)),
        "stance-center" to listOf(box(.30f, .06f, .70f, .97f), h(.96f, .18f, .82f)),
        "negative-portrait" to listOf(box(.56f, .10f, .79f, .78f), v(.50f)),
        "half-portrait" to listOf(box(.18f, .12f, .82f, .94f), h(.33f, .18f, .82f)),
        "cafe-window" to listOf(box(.18f, .16f, .66f, .86f), h(.80f)),
        "sitting-steps" to listOf(box(.24f, .14f, .76f, .88f), h(.86f)),
        "walking-toward" to listOf(box(.30f, .08f, .70f, .96f), h(.96f, .18f, .82f)),
        "child-eye-level" to listOf(box(.28f, .28f, .72f, .94f), h(.42f, .28f, .72f)),
        "doka-full-sline" to listOf(box(.32f, .07f, .68f, .92f), h(.91f, .20f, .80f)),
        "doka-full-walking" to listOf(box(.30f, .07f, .72f, .92f), h(.90f, .18f, .84f)),
        "doka-full-crossleg" to listOf(box(.32f, .07f, .68f, .92f), h(.91f, .20f, .80f)),
        "doka-full-wall" to listOf(box(.36f, .07f, .68f, .92f), h(.91f, .24f, .80f)),
        "pilot-street-look-back" to listOf(box(.36f, .34f, .84f, .97f), line(.56f, .46f, .10f, .46f)),
        "pilot-cafe-cheek-rest" to listOf(box(.28f, .08f, .76f, .78f), h(.24f, .28f, .76f)),
        "pilot-selfie-hat-brim" to listOf(box(.18f, .08f, .74f, .88f), h(.25f, .18f, .74f)),
        "pilot-pedestrian-stride" to listOf(box(.26f, .12f, .74f, .88f), h(.86f, .14f, .86f)),

        // ---- 自拍：脸框 + 眼线 / 留白边界 ----
        "selfie-environment-space" to listOf(box(.50f, .16f, .92f, .72f), v(.40f)),
        "selfie-table-overhead" to listOf(box(.22f, .12f, .78f, .68f), h(.84f)),
        "selfie-angle-window" to listOf(box(.20f, .08f, .80f, .66f), h(.25f, .20f, .80f)),
        "selfie-shoulder-return" to listOf(box(.40f, .14f, .84f, .74f), h(.34f, .40f, .84f)),
        "doka-full-mirror" to listOf(box(.26f, .07f, .74f, .92f), h(.20f, .26f, .74f)),

        // ---- 双人 / 集体：一只大框 + 眼线或脚线，不再逐人描脸 ----
        "couple-offset-pair" to listOf(box(.08f, .08f, .90f, .72f), h(.34f, .08f, .90f)),
        "duo-side-by-side" to listOf(box(.12f, .16f, .88f, .68f), h(.37f, .12f, .88f)),
        "duo-back-to-back" to listOf(box(.30f, .05f, .70f, .93f), h(.91f, .18f, .82f)),
        "duo-facing-inward" to listOf(box(.10f, .32f, .90f, .64f), h(.44f, .10f, .90f)),
        "group-three-wedge" to listOf(box(.04f, .06f, .96f, .70f), h(.66f, .04f, .96f)),
        "group-four-single-row" to listOf(box(.05f, .07f, .95f, .87f), h(.85f, .05f, .95f)),
        "group-five-staggered" to listOf(box(.07f, .08f, .93f, .94f), h(.92f, .07f, .93f)),
        "pilot-duo-walk-talk" to listOf(box(.10f, .14f, .90f, .88f), h(.85f, .10f, .90f)),

        // ---- 建筑：中轴 / 消失点十字 / 框 / 两条边缘线 ----
        "architecture-axis" to listOf(v(.50f), h(.88f)),
        "architecture-depth" to listOf(v(.53f), h(.62f)),
        "architecture-frame" to listOf(box(.16f, .10f, .84f, .94f), box(.38f, .42f, .62f, .72f)),
        "architecture-rise" to listOf(line(.14f, .96f, .42f, .14f), line(.86f, .96f, .58f, .14f)),
        "architecture-rhythm" to listOf(h(.53f, .08f, .92f), v(.42f, .08f, .92f)),

        // ---- 风景：地平线 / 水线 / 一条引导方向 ----
        "landscape-horizon" to listOf(h(.67f, .04f, .96f)),
        "landscape-diagonal" to listOf(line(.08f, .96f, .68f, .34f)),
        "landscape-ground" to listOf(h(.33f, .04f, .96f)),
        "landscape-waterline" to listOf(h(.52f, .04f, .96f), v(.49f, .34f, .68f)),
        "landscape-leading-s" to listOf(line(.16f, .97f, .42f, .82f, .66f, .66f, .60f, .50f)),

        // ---- 美食 / 商品：主体框 + 留白边界 ----
        "food-table" to listOf(box(.16f, .16f, .84f, .84f)),
        "food-detail" to listOf(box(.16f, .22f, .84f, .84f)),
        "food-table-triangle" to listOf(
            DirectorStroke(
                listOf(DirectorPoint(.16f, .40f), DirectorPoint(.58f, .26f), DirectorPoint(.74f, .70f)),
                closed = true,
            ),
        ),
        "food-counter-space" to listOf(box(.08f, .42f, .60f, .88f), v(.68f)),
        "product-focus" to listOf(box(.16f, .20f, .84f, .84f)),
        "product-duo-balance" to listOf(box(.08f, .42f, .46f, .82f), box(.58f, .20f, .86f, .52f)),
        "product-copy-space" to listOf(h(.37f, .06f, .94f), box(.32f, .48f, .68f, .86f)),

        // ---- 现场：表演者框 + 舞台线 / 一条乐器方向 ----
        "stage-performer" to listOf(box(.14f, .30f, .58f, .76f), h(.78f)),
        "stage-instrument-detail" to listOf(line(.10f, .82f, .80f, .30f)),
        "stage-layers" to listOf(h(.26f, .05f, .95f), h(.76f, .05f, .95f)),

        // ---- 场景（1.2.5 新增，原线条已实用，只去掉人体轮廓）----
        "night-neon" to listOf(box(.20f, .12f, .52f, .97f), v(.68f)),
        "night-silhouette" to listOf(box(.30f, .18f, .70f, .92f)),
        "street-crossing" to listOf(box(.44f, .26f, .72f, .70f), line(.02f, .56f, .98f, .92f)),
        "street-waiting" to listOf(box(.08f, .14f, .42f, .96f), v(.52f)),
        "travel-landmark" to listOf(box(.18f, .64f, .42f, .90f), h(.70f)),
        "pet-low-angle" to listOf(box(.22f, .48f, .78f, .92f), h(.42f)),
    )

    fun contains(id: String): Boolean =
        MoonDirectorGuidePack.guidesOrNull()?.containsKey(id) == true || byId.containsKey(id)

    /**
     * Cloud pack first (server-editable, see MoonDirectorGuidePack), then the
     * built-in practical lines; custom/imported guides pass through.
     */
    fun strokes(template: MoonDirectorTemplate): List<DirectorStroke> =
        MoonDirectorGuidePack.guidesOrNull()?.get(template.id)
            ?: byId[template.id] ?: template.guides
}
