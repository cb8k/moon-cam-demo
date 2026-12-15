package io.github.mooncam.app

/** Two local portrait candidates; the paths are registered to the uncropped AI masters. */
internal object MoonDirectorPortraitPilot {
    const val ASPECT = .75f
    private const val STREET = "pilot-street-look-back"
    private const val CAFE = "pilot-cafe-cheek-rest"

    val templates: List<MoonDirectorTemplate> get() = listOf(
        MoonDirectorTemplate(CAFE, "咖啡店托脸", "自拍", "掌根托住脸，保持另一手与杯子的接触",
            rule="手掌承住脸侧，不只碰脸颊", keywords=listOf("自拍", "咖啡", "室内", "托腮"), referenceAspect=ASPECT),
        MoonDirectorTemplate(STREET, "街角回眸", "他拍", "肩膀放松，视线转向街道留白",
            rule="人物靠一侧；视线朝画面留白，帽檐不与棚线相贴",
            keywords=listOf("他拍", "街拍", "侧身", "自然光"), referenceAspect=ASPECT),
        MoonDirectorTemplate("pilot-selfie-hat-brim", "帽檐轻抬", "自拍", "手机略高，手指轻抬帽檐，两眼都露出来", rule="扶帽檐的指尖与帽檐相接，帽檐不压眼", keywords=listOf("帽檐轻抬", "自拍"), referenceAspect=ASPECT),
        MoonDirectorTemplate("pilot-pedestrian-stride", "街口走拍", "他拍", "在人行区自然走两步，落脚前留出前方空间", rule="前脚向前、后脚脚跟抬起，两鞋完整入镜", keywords=listOf("街口走拍", "他拍"), referenceAspect=ASPECT),
        MoonDirectorTemplate("pilot-duo-walk-talk", "双人并肩走聊", "合影", "两人并肩慢走、自然交谈，不用迈同一步", rule="保留两人间距、视线与错开的自然步态", keywords=listOf("双人并肩走聊", "合影"), referenceAspect=ASPECT),
    )

    fun contains(id: String) = id == STREET || id == CAFE || id == "pilot-selfie-hat-brim" || id == "pilot-pedestrian-stride" || id == "pilot-duo-walk-talk"

    fun allowsViewfinder(id: String, width: Float, height: Float, deviceLandscape: Boolean = false): Boolean =
        !contains(id) || (!deviceLandscape && width > 0f && height > 0f && width <= height)

    private fun trace(w: Int, h: Int, vararg xy: Int): DirectorStroke {
        require(xy.size >= 4 && xy.size % 2 == 0)
        return DirectorStroke(xy.asList().chunked(2).map { DirectorPoint(it[0].toFloat()/w, it[1].toFloat()/h) })
    }

    private val street by lazy { listOf(
        trace(390,520,222,229,230,213,241,202,255,197,272,198,284,206,291,217,295,232,291,244),
        trace(390,520,223,232,233,237,253,239,274,240),
        trace(390,520,232,240,228,247,222,254,228,256,226,263,233,273,245,280),
        trace(390,520,210,253,186,253,166,252,146,252),
        trace(390,520,153,248,146,252,153,257),
        trace(390,520,224,304,237,290,249,287,259,286,277,295,303,315),
        trace(390,520,297,318,306,343,307,366,298,395,286,409,277,432,253,448),
        trace(390,520,194,417,183,440,170,457,160,478),
    ) }
    private val cafe by lazy { listOf(
        trace(450,600,250,122,262,100,285,83,312,72,344,73,366,85,382,103),
        trace(450,600,248,136,240,145,245,169,256,192,269,218,292,235,316,228,342,219),
        trace(450,600,303,137,322,137,346,150,369,149,384,155),
        trace(450,600,385,182,386,200,373,218,354,230,330,245,329,264),
        trace(450,600,330,264,321,292,322,331,321,364),
        trace(450,600,68,408,86,401,126,398,168,397,195,399,212,406,202,413,167,419,126,419,86,415,68,408),
        trace(450,600,18,498,36,479,58,477,84,489,107,509,133,516),
    ) }

    private val phase0 by lazy { listOf(
        trace(450,600,205,112,206,91,218,68,241,55,268,53,293,57,313,72,323,96,327,127),
        trace(450,600,199,140,216,122,240,116,268,119,293,130,317,138,327,127),
        trace(450,600,214,156,214,174,225,200,243,218,270,235,291,224,311,201,323,171),
        trace(450,600,228,151,244,148,262,150,277,149,295,151),
        trace(450,600,50,211,79,184,104,159,131,142,153,120,173,108,197,110,218,109),
        trace(450,600,138,144,163,148,190,138,203,119),
        trace(450,600,13,207,21,230,43,249,79,255,114,242,155,229,203,225),
        trace(450,600,291,236,313,241,338,253,364,272,385,299,401,344,415,395)
    ) }

    private val phase1 by lazy { listOf(
        trace(450,600,241,107,249,94,268,91,280,102,287,115,284,133,276,145,260,148,242,140,237,128,242,119,241,107),
        trace(450,600,249,147,231,166,222,203,220,252,227,299,235,309,283,314,308,303,301,243,299,190,280,160),
        trace(450,600,230,172,216,219,196,262,176,288,168,300,169,310),
        trace(450,600,286,168,307,198,325,245,330,271,337,303,337,326),
        trace(450,600,251,311,229,348,198,391,171,441,151,475,130,478,115,487,130,495,173,497),
        trace(450,600,285,308,290,346,318,390,349,427,366,456,378,451,382,460,362,482,341,490,335,486),
        trace(450,600,212,378,239,383,253,386),
        trace(450,600,302,398,325,396,340,395)
    ) }

    private val phase2 by lazy { listOf(
        trace(450,600,132,104,143,94,157,95,172,107,173,122,164,143,155,150),
        trace(450,600,143,148,128,155,98,173,83,220,76,258),
        trace(450,600,167,148,188,168,194,202,193,234,211,210,228,205),
        trace(450,600,83,260,78,291,77,310),
        trace(450,600,103,283,94,341,110,391,108,445,105,453,119,458),
        trace(450,600,143,290,149,339,144,406,152,477,158,497,173,503),
        trace(450,600,292,102,310,88,334,91,345,112,336,133,320,148,302,142),
        trace(450,600,306,149,272,164,253,209,250,257,246,304,250,323),
        trace(450,600,331,149,360,164,381,196,383,255,373,302,369,330),
        trace(450,600,283,298,273,342,280,400,281,484,284,506,302,511),
        trace(450,600,333,307,331,364,317,405,308,446,315,461,328,463)
    ) }

    fun strokes(id: String): List<DirectorStroke>? = when (id) {
        STREET -> street
        CAFE -> cafe
        "pilot-selfie-hat-brim" -> phase0
        "pilot-pedestrian-stride" -> phase1
        "pilot-duo-walk-talk" -> phase2
        else -> null
    }
}
