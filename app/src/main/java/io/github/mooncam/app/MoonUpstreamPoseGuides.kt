package io.github.mooncam.app

/** Coordinates adapted from the pinned MIT DokaCam source. See assets/director-reference-credits. */
internal object MoonUpstreamPoseGuides {
    const val source = "https://github.com/Wen-jh/DokaCam/blob/de69d83bf5a6fe313c5116eb9700dfae8e687c8d/app/src/main/java/com/dokacam/camera/data/model/PoseTemplates.kt"
    fun contains(id: String) = templates.any { it.id == id }
    private fun stroke(vararg xy: Float) = DirectorStroke(xy.asList().chunked(2).map { DirectorPoint(it[0],it[1]) })
    val templates = listOf(
        MoonDirectorTemplate("doka-full-sline","S 形站姿","人像","将脚尖、髋部和肩线与 S 形骨架对齐",guides=listOf(
           stroke(0.445653f,0.094795f,0.493606f,0.090000f,0.541559f,0.094795f),
           stroke(0.384912f,0.190702f,0.589513f,0.190702f),
           stroke(0.384912f,0.190702f,0.372125f,0.315380f,0.378519f,0.440058f),
           stroke(0.589513f,0.190702f,0.615088f,0.305789f,0.563938f,0.243450f),
           stroke(0.384912f,0.190702f,0.468031f,0.430468f),
           stroke(0.589513f,0.190702f,0.595906f,0.430468f),
           stroke(0.468031f,0.430468f,0.595906f,0.430468f),
           stroke(0.468031f,0.430468f,0.448850f,0.670234f,0.423275f,0.890819f,0.410487f,0.910000f),
           stroke(0.595906f,0.430468f,0.595906f,0.660643f,0.595906f,0.876433f,0.621481f,0.895614f),
        ),rule="DokaCam · full_sline",keywords=listOf("DokaCam","上游骨架")),
        MoonDirectorTemplate("doka-full-walking","行走站位","人像","先按步态摆位，让前脚与前摆手对上提示线",guides=listOf(
           stroke(0.452047f,0.094795f,0.500000f,0.090000f,0.547953f,0.094795f),
           stroke(0.404094f,0.190702f,0.595906f,0.190702f),
           stroke(0.404094f,0.190702f,0.372125f,0.305789f,0.359337f,0.416082f),
           stroke(0.595906f,0.190702f,0.608694f,0.296199f,0.563938f,0.200292f),
           stroke(0.404094f,0.190702f,0.436062f,0.430468f),
           stroke(0.595906f,0.190702f,0.563938f,0.430468f),
           stroke(0.436062f,0.430468f,0.563938f,0.430468f),
           stroke(0.436062f,0.430468f,0.410487f,0.655848f,0.372125f,0.876433f,0.346550f,0.890819f),
           stroke(0.563938f,0.430468f,0.621481f,0.603099f,0.666238f,0.828480f,0.691813f,0.847661f),
        ),rule="DokaCam · full_walking",keywords=listOf("DokaCam","上游骨架")),
        MoonDirectorTemplate("doka-full-crossleg","交叉腿站姿","人像","让一脚交叉在前，另一脚支撑身体",guides=listOf(
           stroke(0.451765f,0.094824f,0.500000f,0.090000f,0.548235f,0.094824f),
           stroke(0.403529f,0.191294f,0.596471f,0.191294f),
           stroke(0.403529f,0.191294f,0.384235f,0.316706f,0.390667f,0.442118f),
           stroke(0.596471f,0.191294f,0.615765f,0.311882f,0.609333f,0.427647f),
           stroke(0.403529f,0.191294f,0.435686f,0.432471f),
           stroke(0.596471f,0.191294f,0.564314f,0.432471f),
           stroke(0.435686f,0.432471f,0.564314f,0.432471f),
           stroke(0.435686f,0.432471f,0.467843f,0.673647f,0.525725f,0.890706f,0.545020f,0.910000f),
           stroke(0.564314f,0.432471f,0.532157f,0.668824f,0.461412f,0.871412f,0.480706f,0.890706f),
        ),rule="DokaCam · full_crossleg",keywords=listOf("DokaCam","上游骨架","人像")),
        MoonDirectorTemplate("doka-full-wall","靠墙屈膝","人像","轻靠墙面，一腿屈膝，另一腿支撑",guides=listOf(
           stroke(0.506586f,0.090000f,0.539518f,0.090000f,0.559277f,0.094940f),
           stroke(0.427550f,0.183855f,0.546104f,0.193735f),
           stroke(0.427550f,0.183855f,0.480241f,0.272771f,0.532932f,0.292530f),
           stroke(0.546104f,0.193735f,0.552691f,0.282651f,0.493414f,0.297470f),
           stroke(0.427550f,0.183855f,0.447309f,0.430843f),
           stroke(0.546104f,0.193735f,0.546104f,0.430843f),
           stroke(0.447309f,0.430843f,0.546104f,0.430843f),
           stroke(0.447309f,0.430843f,0.598795f,0.445663f,0.611968f,0.618554f,0.625141f,0.638313f),
           stroke(0.546104f,0.430843f,0.579036f,0.658072f,0.565863f,0.890241f,0.579036f,0.910000f),
        ),rule="DokaCam · full_wall",keywords=listOf("DokaCam","上游骨架","人像")),
        MoonDirectorTemplate("doka-full-mirror","对镜举机","自拍","一手举手机到脸侧，一手落在腰边，露出眼睛",guides=listOf(
           stroke(0.452047f,0.094795f,0.500000f,0.090000f,0.547953f,0.094795f),
           stroke(0.397700f,0.190702f,0.602300f,0.190702f),
           stroke(0.397700f,0.190702f,0.372125f,0.310585f,0.416881f,0.406491f),
           stroke(0.602300f,0.190702f,0.647057f,0.281813f,0.583119f,0.147544f),
           stroke(0.397700f,0.190702f,0.436062f,0.430468f),
           stroke(0.602300f,0.190702f,0.563938f,0.430468f),
           stroke(0.436062f,0.430468f,0.563938f,0.430468f),
           stroke(0.436062f,0.430468f,0.436062f,0.670234f,0.429669f,0.890819f,0.423275f,0.910000f),
           stroke(0.563938f,0.430468f,0.563938f,0.670234f,0.570331f,0.890819f,0.576725f,0.910000f),
        ),rule="DokaCam · full_mirror",keywords=listOf("DokaCam","上游骨架","自拍")),
    )
}
